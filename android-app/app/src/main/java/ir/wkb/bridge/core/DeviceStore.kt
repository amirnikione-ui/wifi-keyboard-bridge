package ir.wkb.bridge.core

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** A paired Fedora server (laptop) with its long-term secret. */
data class PairedDevice(
    val id: String,
    val name: String,
    val host: String,
    val port: Int,
    val fingerprint: String,
    val key: String,
    val serverName: String = "",
    val lastUsed: Long = 0L,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("name", name)
        .put("host", host)
        .put("port", port)
        .put("fp", fingerprint)
        .put("key", key)
        .put("server", serverName)
        .put("lastUsed", lastUsed)

    companion object {
        fun fromJson(o: JSONObject): PairedDevice? {
            val id = o.optString("id")
            val key = o.optString("key")
            val host = o.optString("host")
            val fp = o.optString("fp")
            if (id.isEmpty() || key.isEmpty() || host.isEmpty() || fp.isEmpty()) return null
            return PairedDevice(
                id = id,
                name = o.optString("name", host),
                host = host,
                port = o.optInt("port", Protocol.DEFAULT_PORT),
                fingerprint = fp,
                key = key,
                serverName = o.optString("server", ""),
                lastUsed = o.optLong("lastUsed", 0L),
            )
        }
    }
}

/** Paired devices persisted in private app storage. */
class DeviceStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("wkb_devices", Context.MODE_PRIVATE)

    fun all(): List<PairedDevice> {
        val raw = prefs.getString("devices", "[]") ?: "[]"
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { PairedDevice.fromJson(arr.getJSONObject(it)) }
                .sortedByDescending { it.lastUsed }
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun findForServer(host: String, port: Int): PairedDevice? =
        all().firstOrNull { it.host == host && it.port == port }

    fun findById(id: String): PairedDevice? = all().firstOrNull { it.id == id }

    fun upsert(device: PairedDevice) {
        val list = all().filterNot { it.id == device.id }.toMutableList()
        list.add(0, device)
        save(list)
    }

    fun touch(id: String) {
        val list = all().map { if (it.id == id) it.copy(lastUsed = System.currentTimeMillis()) else it }
        save(list)
    }

    fun remove(id: String) {
        save(all().filterNot { it.id == id })
    }

    private fun save(list: List<PairedDevice>) {
        val arr = JSONArray()
        list.forEach { arr.put(it.toJson()) }
        prefs.edit().putString("devices", arr.toString()).apply()
    }
}
