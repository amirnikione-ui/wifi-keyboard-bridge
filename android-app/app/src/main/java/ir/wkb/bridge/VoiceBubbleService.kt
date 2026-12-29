package ir.wkb.bridge

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import ir.wkb.bridge.core.LiveVoice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * The floating mic bubble: a small draggable button that stays on top of other
 * apps. Tap it, speak, and the words are typed live into whatever field is
 * focused in the app underneath (offline, via the accessibility service).
 */
class VoiceBubbleService : Service() {
    private lateinit var windowManager: WindowManager
    private var bubble: TextView? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private lateinit var live: LiveVoice
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        live = (application as WkbApplication).liveVoice
        instance = this
        runningState.value = true
        startForeground(NOTIFICATION_ID, buildNotification())
        addBubble()
        scope.launch {
            kotlinx.coroutines.flow.combine(live.text, live.partial) { committed, partial -> committed to partial }
                .collect { (committed, partial) ->
                    if (committed.isNotEmpty() || partial.isNotEmpty()) {
                        TouchService.applyVoiceText(committed, partial)
                    }
                }
        }
        scope.launch {
            live.active.collect { on ->
                if (!on) TouchService.endVoiceTyping()
            }
        }
        scope.launch {
            live.active.collect { paint(it) }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        live.stop()
        bubble?.let { runCatching { windowManager.removeView(it) } }
        bubble = null
        instance = null
        runningState.value = false
        scope.cancel()
        super.onDestroy()
    }

    private fun buildNotification(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && manager.getNotificationChannel(CHANNEL_ID) == null) {
            val channel = NotificationChannel(CHANNEL_ID, getString(R.string.app_name), NotificationManager.IMPORTANCE_LOW)
            channel.description = getString(R.string.bubble_notification_channel)
            manager.createNotificationChannel(channel)
        }
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(getString(R.string.bubble_notification_title))
            .setContentText(getString(R.string.bubble_notification_text))
            .setContentIntent(open)
            .setOngoing(true)
            .build()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun addBubble() {
        val size = (56 * resources.displayMetrics.density).toInt()
        val view = TextView(this).apply {
            text = "🎤"
            textSize = 24f
            gravity = Gravity.CENTER
            background = circle(0xFF4F46E5.toInt())
            elevation = 8f
            contentDescription = getString(R.string.bubble_content_description)
        }
        val params = WindowManager.LayoutParams(
            size,
            size,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = resources.displayMetrics.widthPixels - size - 24
            y = resources.displayMetrics.heightPixels / 2
        }
        view.setOnTouchListener(BubbleTouch(view, params))
        windowManager.addView(view, params)
        bubble = view
        layoutParams = params
    }

    private fun circle(color: Int): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(color)
        setStroke((2 * resources.displayMetrics.density).toInt(), Color.WHITE)
    }

    private fun paint(listening: Boolean) {
        bubble?.background = circle(if (listening) 0xFFDC2626.toInt() else 0xFF4F46E5.toInt())
        bubble?.text = if (listening) "⏹" else "🎤"
    }

    private inner class BubbleTouch(private val view: View, private val params: WindowManager.LayoutParams) :
        View.OnTouchListener {
        private var downX = 0f
        private var downY = 0f
        private var startX = 0
        private var startY = 0
        private var moved = false

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouch(v: View, event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    startX = params.x
                    startY = params.y
                    moved = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (kotlin.math.abs(dx) > 12f || kotlin.math.abs(dy) > 12f) moved = true
                    params.x = (startX + dx).toInt()
                    params.y = (startY + dy).toInt()
                    windowManager.updateViewLayout(view, params)
                }
                MotionEvent.ACTION_UP -> if (!moved) toggleListening()
            }
            return true
        }
    }

    private fun toggleListening() {
        if (live.active.value) {
            live.stop()
            return
        }
        if (!live.hasPermission()) {
            Toast.makeText(this, R.string.bubble_need_mic, Toast.LENGTH_LONG).show()
            return
        }
        if (!TouchService.enabled) {
            Toast.makeText(this, R.string.voiceTypeNeedService, Toast.LENGTH_LONG).show()
            return
        }
        TouchService.beginVoiceTyping()
        if (!live.start()) {
            Toast.makeText(this, R.string.bubble_need_model, Toast.LENGTH_LONG).show()
        }
    }

    companion object {
        private const val CHANNEL_ID = "wkb-bubble"
        private const val NOTIFICATION_ID = 4242

        @Volatile
        var instance: VoiceBubbleService? = null
            private set

        val running: Boolean get() = instance != null

        /** Observed by the app UI to show whether the bubble is on. */
        val runningState = kotlinx.coroutines.flow.MutableStateFlow(false)

        fun canDraw(context: Context): Boolean = Settings.canDrawOverlays(context)

        fun start(context: Context): Boolean {
            if (!canDraw(context)) return false
            val intent = Intent(context, VoiceBubbleService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
            return true
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, VoiceBubbleService::class.java))
        }
    }
}
