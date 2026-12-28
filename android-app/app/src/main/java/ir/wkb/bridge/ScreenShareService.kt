package ir.wkb.bridge

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.util.Base64
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.ByteArrayOutputStream
import kotlin.math.min

/**
 * Shares the phone's screen with the laptop while running: every frame is
 * scaled down, JPEG-encoded and sent over the bridge's TLS connection.
 */
class ScreenShareService : Service() {

    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var lastFrameAt = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSharing()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START -> {
                startForegroundCompat()
                val code = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
                val data: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(EXTRA_RESULT_DATA)
                }
                if (data != null) startProjection(code, data)
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        stopSharing()
        super.onDestroy()
    }

    private fun startForegroundCompat() {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, "Screen sharing", NotificationManager.IMPORTANCE_LOW)
            manager?.createNotificationChannel(channel)
        }
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        val notification = builder
            .setContentTitle("WiFi Keyboard Bridge")
            .setContentText("اشتراک صفحه با لپ‌تاپ فعال است")
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    private fun startProjection(resultCode: Int, data: Intent) {
        if (projection != null) return
        val manager = getSystemService(MediaProjectionManager::class.java) ?: return
        val mediaProjection = try {
            manager.getMediaProjection(resultCode, data)
        } catch (_: Exception) {
            null
        }
        if (mediaProjection == null) {
            stopSelf()
            return
        }
        projection = mediaProjection
        thread = HandlerThread("wkb-screen").also { it.start() }
        handler = Handler(thread!!.looper)
        mediaProjection.registerCallback(
            object : MediaProjection.Callback() {
                override fun onStop() {
                    stopSharing()
                    stopSelf()
                }
            },
            handler,
        )
        val metrics = resources.displayMetrics
        val scale = min(1f, MAX_WIDTH / metrics.widthPixels.toFloat())
        val width = maxOf(240, (metrics.widthPixels * scale).toInt())
        val height = maxOf(240, (metrics.heightPixels * scale).toInt())
        val imageReader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        reader = imageReader
        imageReader.setOnImageAvailableListener({ r -> onFrame(r) }, handler)
        virtualDisplay = mediaProjection.createVirtualDisplay(
            "wkb-screen",
            width,
            height,
            metrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader.surface,
            null,
            handler,
        )
        running.value = true
    }

    private fun onFrame(source: ImageReader) {
        val image: Image = try {
            source.acquireLatestImage()
        } catch (_: Exception) {
            null
        } ?: return
        try {
            val now = System.currentTimeMillis()
            if (now - lastFrameAt < FRAME_INTERVAL_MS) return
            val plane = image.planes[0]
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val bufferWidth = rowStride / pixelStride
            var bitmap = Bitmap.createBitmap(bufferWidth, image.height, Bitmap.Config.ARGB_8888)
            bitmap.copyPixelsFromBuffer(plane.buffer)
            if (bufferWidth != image.width) {
                val cropped = Bitmap.createBitmap(bitmap, 0, 0, image.width, image.height)
                bitmap.recycle()
                bitmap = cropped
            }
            val out = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
            val width = bitmap.width
            val height = bitmap.height
            bitmap.recycle()
            val encoded = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
            val client = (application as WkbApplication).client
            if (client.sendScreen(width, height, encoded)) {
                lastFrameAt = now
            }
        } catch (_: Exception) {
            // a bad frame must never stop the share
        } finally {
            image.close()
        }
    }

    private fun stopSharing() {
        running.value = false
        try {
            virtualDisplay?.release()
        } catch (_: Exception) {
        }
        virtualDisplay = null
        try {
            reader?.close()
        } catch (_: Exception) {
        }
        reader = null
        try {
            projection?.stop()
        } catch (_: Exception) {
        }
        projection = null
        try {
            thread?.quitSafely()
        } catch (_: Exception) {
        }
        thread = null
        handler = null
    }

    companion object {
        const val ACTION_START = "ir.wkb.bridge.screen.START"
        const val ACTION_STOP = "ir.wkb.bridge.screen.STOP"
        private const val EXTRA_RESULT_CODE = "result_code"
        private const val EXTRA_RESULT_DATA = "result_data"
        private const val CHANNEL_ID = "wkb_screen"
        private const val NOTIF_ID = 42
        private const val MAX_WIDTH = 480f
        private const val JPEG_QUALITY = 55
        private const val FRAME_INTERVAL_MS = 250L

        val running = MutableStateFlow(false)

        fun start(context: Context, resultCode: Int, data: Intent) {
            val intent = Intent(context, ScreenShareService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_RESULT_DATA, data)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, ScreenShareService::class.java).apply { action = ACTION_STOP })
            running.value = false
        }
    }
}
