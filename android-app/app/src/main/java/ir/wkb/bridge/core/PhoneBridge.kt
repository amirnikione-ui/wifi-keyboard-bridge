package ir.wkb.bridge.core

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.MediaStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream

/**
 * What the laptop can see of this phone: its hardware info and the media files
 * it can pull (the "wireless USB" side of the bridge).
 */
class PhoneBridge(private val context: Context) {

    fun deviceName(): String = "${Build.MANUFACTURER} ${Build.MODEL}".trim()

    fun infoMessage(deviceId: String): String {
        val manager = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
        val battery = manager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
        val charging = manager?.isCharging ?: false
        val stat = StatFs(Environment.getDataDirectory().path)
        return Protocol.info(
            id = deviceId,
            model = deviceName(),
            android = Build.VERSION.RELEASE ?: "",
            battery = battery,
            charging = charging,
            free = stat.availableBytes,
            total = stat.totalBytes,
        )
    }

    /** Lists pictures, videos or downloads from the phone's media library. */
    fun listFiles(kind: String, limit: Int = 300): JSONArray {
        val collection: Uri = when (kind) {
            "videos" -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            "downloads" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                MediaStore.Downloads.EXTERNAL_CONTENT_URI
            } else {
                MediaStore.Files.getContentUri("external")
            }
            else -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        }
        val projection = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.MIME_TYPE,
            MediaStore.MediaColumns.DATE_MODIFIED,
        )
        val files = JSONArray()
        context.contentResolver.query(
            collection,
            projection,
            null,
            null,
            "${MediaStore.MediaColumns.DATE_MODIFIED} DESC",
        )?.use { cursor ->
            val idCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
            val nameCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
            val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
            val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.MIME_TYPE)
            val dateCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED)
            var count = 0
            while (cursor.moveToNext() && count < limit) {
                val uri = ContentUris.withAppendedId(collection, cursor.getLong(idCol))
                files.put(
                    JSONObject()
                        .put("name", cursor.getString(nameCol) ?: "file")
                        .put("size", cursor.getLong(sizeCol))
                        .put("mime", cursor.getString(mimeCol) ?: "")
                        .put("mod", cursor.getLong(dateCol) * 1000)
                        .put("key", uri.toString()),
                )
                count += 1
            }
        }
        return files
    }

    fun open(key: String): InputStream? =
        runCatching { context.contentResolver.openInputStream(Uri.parse(key)) }.getOrNull()
}
