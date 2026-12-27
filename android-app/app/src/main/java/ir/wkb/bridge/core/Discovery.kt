package ir.wkb.bridge.core

import android.content.Context
import android.net.wifi.WifiManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.SocketTimeoutException

data class DiscoveredServer(
    val name: String,
    val host: String,
    val port: Int,
    val fingerprint: String,
    val lastSeen: Long,
)

/**
 * Listens for the UDP beacons that the Fedora server broadcasts on the local
 * network (port 45789) so the phone can find the laptop automatically.
 */
class DiscoveryManager(context: Context) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _servers = MutableStateFlow<List<DiscoveredServer>>(emptyList())
    val servers: StateFlow<List<DiscoveredServer>> = _servers.asStateFlow()
    private var job: Job? = null
    private var multicastLock: WifiManager.MulticastLock? = null

    fun start() {
        if (job?.isActive == true) return
        val wifi = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        try {
            multicastLock = wifi?.createMulticastLock("wkb-discovery")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (_: Exception) {
        }
        job = scope.launch {
            var socket: DatagramSocket? = null
            try {
                socket = DatagramSocket(null).apply {
                    reuseAddress = true
                    broadcast = true
                    soTimeout = 800
                    bind(InetSocketAddress(Protocol.DISCOVERY_PORT))
                }
                val buffer = ByteArray(2048)
                val found = HashMap<String, DiscoveredServer>()
                while (isActive) {
                    try {
                        val packet = DatagramPacket(buffer, buffer.size)
                        socket.receive(packet)
                        val text = String(packet.data, 0, packet.length, Charsets.UTF_8)
                        val obj = try {
                            JSONObject(text)
                        } catch (_: Exception) {
                            null
                        }
                        if (obj != null && obj.optString("t") == "wkb") {
                            val host = packet.address?.hostAddress ?: continue
                            val entry = DiscoveredServer(
                                name = obj.optString("name", host),
                                host = host,
                                port = obj.optInt("port", Protocol.DEFAULT_PORT),
                                fingerprint = obj.optString("fp", ""),
                                lastSeen = System.currentTimeMillis(),
                            )
                            found[entry.host] = entry
                        }
                    } catch (_: SocketTimeoutException) {
                    }
                    val now = System.currentTimeMillis()
                    found.entries.removeAll { now - it.value.lastSeen > 8_000 }
                    _servers.value = found.values.sortedBy { it.name }
                }
            } catch (_: Exception) {
                // Port unavailable or socket error: discovery simply stays empty;
                // QR scanning and manual IP still work.
            } finally {
                try {
                    socket?.close()
                } catch (_: Exception) {
                }
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        try {
            multicastLock?.release()
        } catch (_: Exception) {
        }
        multicastLock = null
        _servers.value = emptyList()
    }
}
