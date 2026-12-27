package ir.wkb.bridge.core

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import javax.net.ssl.SSLSocket

sealed interface ConnectionState {
    data object Disconnected : ConnectionState
    data class Connecting(val target: String) : ConnectionState
    data class Connected(val serverName: String, val host: String, val port: Int) : ConnectionState
    data class Reconnecting(val attempt: Int) : ConnectionState
}

data class LinkStats(
    val latencyMs: Int = 0,
    val charsSent: Long = 0,
    val keysSent: Long = 0,
    val connectedSince: Long = 0,
)

sealed interface PairResult {
    data class Success(val device: PairedDevice) : PairResult
    data class Failure(val reason: String) : PairResult
}

/**
 * Owns the TLS connection to the Fedora server: pairing, authenticated sessions,
 * automatic reconnection (Wi-Fi drops) and latency measurement.
 */
class BridgeClient(private val context: Context) {
    private val store = DeviceStore(context)
    private val prefs = context.applicationContext.getSharedPreferences("wkb_settings", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _state = MutableStateFlow<ConnectionState>(ConnectionState.Disconnected)
    val state: StateFlow<ConnectionState> = _state.asStateFlow()

    private val _stats = MutableStateFlow(LinkStats())
    val stats: StateFlow<LinkStats> = _stats.asStateFlow()

    @Volatile
    private var socket: SSLSocket? = null

    @Volatile
    private var writer: BufferedWriter? = null

    private val writeLock = Any()

    @Volatile
    private var target: PairedDevice? = null

    @Volatile
    private var running = false
    private var loopJob: Job? = null
    private var pingJob: Job? = null

    @Volatile
    private var pingSentAt = 0L

    @Volatile
    private var lastPongAt = 0L

    val devices: List<PairedDevice>
        get() = store.all()

    /** Text delivery mode on the laptop: auto / ctrl+v / ctrl+shift+v / keystrokes. */
    var inputMode: String
        get() = prefs.getString("input_mode", "auto") ?: "auto"
        set(value) {
            prefs.edit().putString("input_mode", value).apply()
            writeRaw(Protocol.setting("input_mode", value))
        }

    // ---------------------------------------------------------------- pairing

    /** Pair using a QR payload. The certificate is strictly pinned to the QR fingerprint. */
    suspend fun pairWithPayload(payload: PairingPayload, deviceName: String): PairResult =
        withContext(Dispatchers.IO) {
            try {
                PinnedTls.open(payload.host, payload.port, payload.fingerprint).use { sock ->
                    return@use exchangePair(
                        sock = sock,
                        host = payload.host,
                        port = payload.port,
                        code = payload.code,
                        deviceName = deviceName,
                        pinnedFingerprint = payload.fingerprint,
                        allowFirstUse = false,
                    )
                }
            } catch (e: Exception) {
                PairResult.Failure(e.message ?: e.javaClass.simpleName)
            }
        }

    /** Manual pairing by IP: the certificate is trust-on-first-use and pinned afterwards. */
    suspend fun pairManual(host: String, port: Int, code: String, deviceName: String): PairResult =
        withContext(Dispatchers.IO) {
            try {
                PinnedTls.open(host, port, null).use { sock ->
                    return@use exchangePair(
                        sock = sock,
                        host = host,
                        port = port,
                        code = code,
                        deviceName = deviceName,
                        pinnedFingerprint = null,
                        allowFirstUse = true,
                    )
                }
            } catch (e: Exception) {
                PairResult.Failure(e.message ?: e.javaClass.simpleName)
            }
        }

    private fun exchangePair(
        sock: SSLSocket,
        host: String,
        port: Int,
        code: String,
        deviceName: String,
        pinnedFingerprint: String?,
        allowFirstUse: Boolean,
    ): PairResult {
        val actualFp = PinnedTls.peerFingerprint(sock)
        val challenge = readMessage(sock) as? ServerMessage.Challenge
            ?: return PairResult.Failure("handshake")
        writeLine(sock, Protocol.pair(code, deviceName))
        return when (val reply = readMessage(sock)) {
            is ServerMessage.Paired -> {
                val serverFp = reply.fp?.lowercase() ?: actualFp
                if (serverFp != actualFp) return PairResult.Failure("fingerprint_mismatch")
                if (!allowFirstUse && pinnedFingerprint != null && actualFp != pinnedFingerprint) {
                    return PairResult.Failure("fingerprint_mismatch")
                }
                val device = PairedDevice(
                    id = reply.id,
                    name = reply.name.ifEmpty { deviceName },
                    host = host,
                    port = port,
                    fingerprint = actualFp,
                    key = reply.key,
                    serverName = reply.server,
                    lastUsed = System.currentTimeMillis(),
                )
                store.upsert(device)
                PairResult.Success(device)
            }
            is ServerMessage.Error -> PairResult.Failure(reply.code)
            else -> PairResult.Failure("unexpected_reply")
        }
    }

    // -------------------------------------------------------------- connection

    fun connect(device: PairedDevice) {
        stopJobs()
        target = device
        running = true
        store.touch(device.id)
        loopJob = scope.launch { sessionLoop(device) }
        pingJob = scope.launch { pingLoop() }
    }

    fun disconnect() {
        running = false
        target = null
        stopJobs()
        closeSocket()
        _state.value = ConnectionState.Disconnected
        _stats.value = LinkStats()
    }

    fun forget(deviceId: String) {
        if (target?.id == deviceId) disconnect()
        store.remove(deviceId)
    }

    private fun stopJobs() {
        loopJob?.cancel()
        loopJob = null
        pingJob?.cancel()
        pingJob = null
    }

    private suspend fun sessionLoop(device: PairedDevice) {
        var attempt = 0
        while (running && target?.id == device.id) {
            _state.value = if (attempt == 0) {
                ConnectionState.Connecting(device.serverName.ifEmpty { device.name })
            } else {
                ConnectionState.Reconnecting(attempt)
            }
            var authenticated = false
            try {
                val sock = PinnedTls.open(device.host, device.port, device.fingerprint)
                socket = sock
                val reader = BufferedReader(InputStreamReader(sock.inputStream, Charsets.UTF_8))
                val out = BufferedWriter(OutputStreamWriter(sock.outputStream, Charsets.UTF_8))
                synchronized(writeLock) { writer = out }

                val challenge = readMessage(reader) as? ServerMessage.Challenge
                    ?: throw IllegalStateException("handshake")
                writeRaw(Protocol.auth(device.id, Protocol.hmacProof(device.key, challenge.nonce)))
                when (val reply = readMessage(reader)) {
                    is ServerMessage.Ok -> {
                        authenticated = true
                        attempt = 0
                        lastPongAt = System.currentTimeMillis()
                        _stats.update { it.copy(connectedSince = System.currentTimeMillis()) }
                        writeRaw(Protocol.setting("input_mode", inputMode))
                        _state.value = ConnectionState.Connected(
                            serverName = reply.server.ifEmpty { device.serverName.ifEmpty { device.name } },
                            host = device.host,
                            port = device.port,
                        )
                    }
                    is ServerMessage.Error -> {
                        if (reply.code == "auth_failed") {
                            // The laptop no longer trusts this phone (forgotten/revoked).
                            store.remove(device.id)
                            running = false
                            target = null
                            _state.value = ConnectionState.Disconnected
                            closeSocket()
                            return
                        }
                        throw IllegalStateException("auth_error_${reply.code}")
                    }
                    else -> throw IllegalStateException("unexpected_handshake")
                }

                while (running && currentCoroutineContext().isActive) {
                    val line = reader.readLine() ?: break
                    handleServerLine(line)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // connection problem: fall through and retry with backoff
            }
            closeSocket()
            if (!running || target?.id != device.id) break
            if (!authenticated) {
                // connection failed before authentication
            }
            attempt += 1
            _state.value = ConnectionState.Reconnecting(attempt)
            delay(minOf(400L * attempt, 4000L))
        }
    }

    private suspend fun pingLoop() {
        while (currentCoroutineContext().isActive) {
            delay(4000)
            if (_state.value is ConnectionState.Connected) {
                if (System.currentTimeMillis() - lastPongAt > 12_000) {
                    closeSocket() // stale link: force a reconnect
                    continue
                }
                pingSentAt = System.currentTimeMillis()
                writeRaw(Protocol.ping())
            }
        }
    }

    private fun handleServerLine(line: String) {
        when (val message = Protocol.parseServerMessage(line)) {
            ServerMessage.Pong -> {
                val now = System.currentTimeMillis()
                lastPongAt = now
                val latency = if (pingSentAt > 0) (now - pingSentAt).toInt().coerceIn(0, 9999) else 0
                _stats.update { it.copy(latencyMs = latency) }
            }
            else -> Unit
        }
    }

    private fun closeSocket() {
        val s = socket
        socket = null
        synchronized(writeLock) { writer = null }
        try {
            s?.close()
        } catch (_: Exception) {
        }
    }

    private fun writeRaw(line: String): Boolean {
        val out = writer ?: return false
        return try {
            synchronized(writeLock) {
                out.write(line)
                out.newLine()
                out.flush()
            }
            true
        } catch (e: Exception) {
            closeSocket()
            false
        }
    }

    // ------------------------------------------------------------------ input

    fun sendText(text: String): Boolean {
        if (text.isEmpty()) return false
        var ok = true
        for (chunk in Protocol.chunkText(text)) {
            ok = writeRaw(Protocol.text(chunk)) && ok
        }
        if (ok) _stats.update { it.copy(charsSent = it.charsSent + text.length) }
        return ok
    }

    fun sendBackspace(count: Int = 1): Boolean {
        val ok = writeRaw(Protocol.back(count))
        if (ok) _stats.update { it.copy(keysSent = it.keysSent + count) }
        return ok
    }

    fun sendKey(key: String, mods: List<String> = emptyList()): Boolean {
        val ok = writeRaw(Protocol.key(key, mods))
        if (ok) _stats.update { it.copy(keysSent = it.keysSent + 1) }
        return ok
    }

    // ------------------------------------------------------------- handshake io

    private fun readMessage(reader: BufferedReader): ServerMessage? {
        val line = reader.readLine() ?: return null
        return Protocol.parseServerMessage(line)
    }

    private fun readMessage(sock: SSLSocket): ServerMessage? {
        val reader = BufferedReader(InputStreamReader(sock.inputStream, Charsets.UTF_8))
        return readMessage(reader)
    }

    private fun writeLine(sock: SSLSocket, line: String) {
        val out = BufferedWriter(OutputStreamWriter(sock.outputStream, Charsets.UTF_8))
        out.write(line)
        out.newLine()
        out.flush()
    }

    // ------------------------------------------------------------- persistence

    fun rememberDevice(device: PairedDevice) = store.upsert(device)

    fun pairedDevices(): List<PairedDevice> = store.all()

    fun findPaired(host: String, port: Int): PairedDevice? = store.findForServer(host, port)
}
