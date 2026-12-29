package ir.wkb.bridge.core

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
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
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale
import org.json.JSONArray
import java.util.concurrent.atomic.AtomicInteger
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
 *
 * Every connection attempt owns its own [Session] object. Only the session that
 * is still current may clear/close the shared reference, so an old, cancelled
 * loop can never tear down the socket of a newer connection.
 */
class BridgeClient(private val context: Context) {
    private val store = DeviceStore(context)
    private val prefs = context.applicationContext.getSharedPreferences("wkb_settings", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val outbox = Channel<String>(Channel.UNLIMITED)
    private val screenPending = AtomicInteger(0)
    private var lastInfoAt = 0L

    /** Hardware info and media files the laptop may request (set by the app). */
    var phone: PhoneBridge? = null

    init {
        scope.launch { outboxLoop() }
    }

    private class Session(val socket: SSLSocket, val writer: BufferedWriter)

    private val _state = MutableStateFlow<ConnectionState>(ConnectionState.Disconnected)
    val state: StateFlow<ConnectionState> = _state.asStateFlow()

    private val _stats = MutableStateFlow(LinkStats())
    val stats: StateFlow<LinkStats> = _stats.asStateFlow()

    private val _log = MutableStateFlow<List<String>>(emptyList())
    val connectionLog: StateFlow<List<String>> = _log.asStateFlow()

    private val _heard = MutableStateFlow<ServerMessage.Heard?>(null)

    /** Last transcript (or failure) the laptop produced for the recorded voice. */
    val heard: StateFlow<ServerMessage.Heard?> = _heard.asStateFlow()

    /** On-device speech engine (offline voice typing); set by the Application. */
    var voiceEngine: TinyAsr? = null

    /** Streams the microphone while the mic button is held. */
    val voice: VoiceInput by lazy { VoiceInput(context.applicationContext, this, voiceEngine) }

    @Volatile
    private var session: Session? = null

    @Volatile
    private var target: PairedDevice? = null

    @Volatile
    private var running = false

    /** Cleared by a user-initiated disconnect so discovery does not immediately reconnect. */
    @Volatile
    private var autoConnectAllowed = true

    private var loopJob: Job? = null
    private var pingJob: Job? = null

    @Volatile
    private var pingSentAt = 0L

    @Volatile
    private var lastPongAt = 0L

    val devices: List<PairedDevice>
        get() = store.all()

    private fun log(message: String) {
        val stamp = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        val line = "$stamp $message"
        Log.i(TAG, line)
        _log.update { (it + line).takeLast(60) }
    }

    private fun logError(where: String, error: Throwable) {
        log("$where: ${error.javaClass.simpleName}${error.message?.let { ": $it" } ?: ""}")
    }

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
                logError("pairing failed", e)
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
                logError("manual pairing failed", e)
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
        val reader = BufferedReader(InputStreamReader(sock.inputStream, Charsets.UTF_8))
        val writer = BufferedWriter(OutputStreamWriter(sock.outputStream, Charsets.UTF_8))
        val challenge = readMessage(reader) as? ServerMessage.Challenge
            ?: return PairResult.Failure("handshake")
        writeLine(writer, Protocol.pair(code, deviceName))
        return when (val reply = readMessage(reader)) {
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
                log("paired with ${reply.server.ifEmpty { host }} as ${device.name}")
                PairResult.Success(device)
            }
            is ServerMessage.Error -> {
                log("pairing rejected: ${reply.code}")
                PairResult.Failure(reply.code)
            }
            else -> PairResult.Failure("unexpected_reply")
        }
    }

    // -------------------------------------------------------------- connection

    fun connect(device: PairedDevice) {
        stopJobs()
        closeCurrentSession()
        log("connecting to ${device.host}:${device.port} (${device.serverName.ifEmpty { device.name }})")
        target = device
        running = true
        autoConnectAllowed = true
        store.touch(device.id)
        loopJob = scope.launch { sessionLoop(device) }
        pingJob = scope.launch { pingLoop() }
    }

    /**
     * Reconnects to a paired laptop by itself: matches the pairing fingerprint of
     * the UDP beacons the server broadcasts on the local network, so the phone
     * finds the laptop again when both join the same Wi-Fi (or the laptop joins
     * the phone's hotspot) even if the IP address changed.
     */
    fun autoConnect(servers: List<DiscoveredServer>) {
        if (!autoConnectAllowed || servers.isEmpty()) return
        val paired = store.all()
        for (server in servers) {
            val device = paired.firstOrNull {
                it.fingerprint.equals(server.fingerprint, ignoreCase = true) ||
                    (it.host == server.host && it.port == server.port)
            } ?: continue
            val current = target
            val sameAddress = current != null && current.id == device.id &&
                current.host == server.host && current.port == server.port
            if (running && sameAddress) return
            val updated = device.copy(
                host = server.host,
                port = server.port,
                serverName = server.name.ifEmpty { device.serverName },
            )
            if (updated != device) store.upsert(updated)
            connect(updated)
            return
        }
    }

    /** Connects to the most recently used laptop when the app opens. */
    fun autoConnectLast() {
        if (!autoConnectAllowed || running) return
        store.all().firstOrNull()?.let { connect(it) }
    }

    fun disconnect() {
        log("disconnected by user")
        running = false
        target = null
        autoConnectAllowed = false
        stopJobs()
        closeCurrentSession()
        while (outbox.tryReceive().isSuccess) {
            // drop anything still queued for the closed session
        }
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

    private fun closeCurrentSession() {
        val current = session
        session = null
        try {
            current?.socket?.close()
        } catch (_: Exception) {
        }
    }

    private suspend fun sessionLoop(device: PairedDevice) {
        var attempt = 0
        while (running && target?.id == device.id) {
            _state.value = if (attempt == 0) {
                ConnectionState.Connecting(device.serverName.ifEmpty { device.name })
            } else {
                ConnectionState.Reconnecting(attempt)
            }
            var conn: Session? = null
            try {
                val sock = PinnedTls.open(device.host, device.port, device.fingerprint)
                val reader = BufferedReader(InputStreamReader(sock.inputStream, Charsets.UTF_8))
                val out = BufferedWriter(OutputStreamWriter(sock.outputStream, Charsets.UTF_8))
                conn = Session(sock, out)
                if (!running || target?.id != device.id) {
                    return
                }
                session = conn
                log("TLS connected to ${device.host}:${device.port}")

                val challenge = readMessage(reader) as? ServerMessage.Challenge
                    ?: throw IllegalStateException("handshake")
                synchronized(conn) {
                    writeLine(out, Protocol.auth(device.id, Protocol.hmacProof(device.key, challenge.nonce)))
                }
                when (val reply = readMessage(reader)) {
                    is ServerMessage.Ok -> {
                        attempt = 0
                        lastPongAt = System.currentTimeMillis()
                        _stats.update { it.copy(connectedSince = System.currentTimeMillis()) }
                        synchronized(conn) {
                            writeLine(out, Protocol.setting("input_mode", inputMode))
                        }
                        _state.value = ConnectionState.Connected(
                            serverName = reply.server.ifEmpty { device.serverName.ifEmpty { device.name } },
                            host = device.host,
                            port = device.port,
                        )
                        log("authenticated (${reply.server.ifEmpty { device.name }})")
                    }
                    is ServerMessage.Error -> {
                        log("authentication rejected: ${reply.code}")
                        if (reply.code == "auth_failed") {
                            // The laptop no longer trusts this phone (forgotten/revoked).
                            store.remove(device.id)
                            running = false
                            target = null
                            _state.value = ConnectionState.Disconnected
                        }
                        throw IllegalStateException("auth_error_${reply.code}")
                    }
                    else -> throw IllegalStateException("unexpected_handshake")
                }

                while (running && target?.id == device.id) {
                    val line = reader.readLine() ?: break
                    handleServerLine(line)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logError("connection failed", e)
            } finally {
                if (session === conn) session = null
                try {
                    conn?.socket?.close()
                } catch (_: Exception) {
                }
            }
            if (!running || target?.id != device.id) break
            attempt += 1
            _state.value = ConnectionState.Reconnecting(attempt)
            delay(minOf(500L * attempt, 3000L))
        }
    }

    private suspend fun pingLoop() {
        while (currentCoroutineContext().isActive) {
            delay(3000)
            if (_state.value is ConnectionState.Connected) {
                val now = System.currentTimeMillis()
                if (now - lastPongAt > 15_000) {
                    log("link stale: no pong for 15s, reconnecting")
                    closeCurrentSession()
                    continue
                }
                pingSentAt = now
                writeRaw(Protocol.ping())
                if (now - lastInfoAt > 30_000) {
                    lastInfoAt = now
                    sendInfo()
                }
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
            is ServerMessage.Heard -> _heard.value = message
            is ServerMessage.Error -> log("server error: ${message.code} ${message.message}")
            is ServerMessage.Request -> scope.launch { handlePhoneRequest(message) }
            else -> Unit
        }
    }

    private fun handlePhoneRequest(request: ServerMessage.Request) {
        val bridge = phone ?: return
        when (request.what) {
            "ls" -> {
                val files = runCatching { bridge.listFiles(request.kind) }.getOrElse { JSONArray() }
                writeRaw(Protocol.listReply(request.id, files))
            }
            "tap" -> replyTouch(request.id, ir.wkb.bridge.TouchService.tap(request.x, request.y))
            "swipe" -> replyTouch(
                request.id,
                ir.wkb.bridge.TouchService.swipe(request.x, request.y, request.x2, request.y2, request.ms.toLong()),
            )
            "get" -> {
                val input = bridge.open(request.key)
                if (input == null) {
                    writeRaw(Protocol.fileDone(request.id))
                    return
                }
                input.use { stream ->
                    val buffer = ByteArray(32 * 1024)
                    while (true) {
                        val read = try {
                            stream.read(buffer)
                        } catch (_: Exception) {
                            -1
                        }
                        if (read < 0) break
                        val encoded = Base64.getEncoder().encodeToString(buffer.copyOf(read))
                        if (!writeRaw(Protocol.fileData(request.id, encoded))) break
                    }
                }
                writeRaw(Protocol.fileDone(request.id))
            }
        }
    }

    private fun replyTouch(id: String, ok: Boolean) {
        writeRaw(Protocol.touchReply(id, ok, if (ok) "" else "accessibility service is off"))
    }

    fun clearHeard() {
        _heard.value = null
    }

    fun sendVoiceStart(): Boolean = writeRaw(Protocol.voiceStart())

    /** Queues one PCM chunk; dropped instead of buffering when the link is down. */
    fun sendVoiceChunk(base64: String): Boolean {
        if (session == null) return false
        return outbox.trySend(Protocol.voiceChunk(base64)).isSuccess
    }

    fun sendVoiceStop(): Boolean = writeRaw(Protocol.voiceStop())

    /** Sends the phone's hardware info (shown in the laptop panel). */
    fun sendInfo(): Boolean {
        val bridge = phone ?: return false
        val id = target?.id ?: ""
        return writeRaw(bridge.infoMessage(id))
    }

    /** Sends one screen frame (JPEG); dropped when the queue is already behind. */
    fun sendScreen(w: Int, h: Int, jpegBase64: String): Boolean {
        if (session == null || screenPending.get() > 2) return false
        screenPending.incrementAndGet()
        val ok = outbox.trySend(Protocol.screen(w, h, jpegBase64)).isSuccess
        if (!ok) screenPending.decrementAndGet()
        return ok
    }

    /**
     * Queues one protocol line for the socket writer. Callers run on the UI
     * thread (typing callbacks), and Android forbids network I/O there
     * (NetworkOnMainThreadException), so the actual write happens on [outbox].
     */
    private fun writeRaw(line: String): Boolean {
        if (session == null) return false
        return outbox.trySend(line).isSuccess
    }

    /** Runs on the IO dispatcher: owns every socket write after the handshake. */
    private suspend fun outboxLoop() {
        for (line in outbox) {
            if (line.contains("\"t\":\"screen\"")) screenPending.decrementAndGet()
            writeNow(line)
        }
    }

    private fun writeNow(line: String) {
        val current = session ?: return
        try {
            synchronized(current) {
                current.writer.write(line)
                current.writer.newLine()
                current.writer.flush()
            }
        } catch (e: Exception) {
            logError("write failed", e)
            if (session === current) {
                session = null
                try {
                    current.socket.close()
                } catch (_: Exception) {
                }
            }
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

    fun sendMove(dx: Int, dy: Int): Boolean {
        if (dx == 0 && dy == 0) return false
        return writeRaw(Protocol.move(dx.coerceIn(-3000, 3000), dy.coerceIn(-3000, 3000)))
    }

    fun sendScroll(dy: Int, dx: Int = 0): Boolean {
        if (dx == 0 && dy == 0) return false
        return writeRaw(Protocol.scroll(dy.coerceIn(-50, 50), dx.coerceIn(-50, 50)))
    }

    fun sendClick(button: String = "left"): Boolean = writeRaw(Protocol.click(button))

    fun sendButton(button: String, down: Boolean): Boolean = writeRaw(Protocol.button(button, down))

    /** Uploads a photo/file; the laptop puts it on the clipboard and pastes it. */
    fun sendFile(name: String, mime: String, data: ByteArray): Boolean {
        if (data.isEmpty() || data.size > MAX_FILE_BYTES || session == null) return false
        val chunks = ArrayList<String>((data.size / FILE_CHUNK_BYTES) + 3)
        chunks.add(Protocol.fileStart(name.ifBlank { "file" }, mime.ifBlank { "application/octet-stream" }, data.size))
        var offset = 0
        while (offset < data.size) {
            val end = minOf(offset + FILE_CHUNK_BYTES, data.size)
            chunks.add(Protocol.fileChunk(Base64.getEncoder().encodeToString(data.copyOfRange(offset, end))))
            offset = end
        }
        chunks.add(Protocol.fileEnd())
        var ok = true
        for (line in chunks) ok = outbox.trySend(line).isSuccess && ok
        if (ok) _stats.update { it.copy(keysSent = it.keysSent + 1) }
        return ok
    }

    // ------------------------------------------------------------- handshake io

    private fun readMessage(reader: BufferedReader): ServerMessage? {
        val line = reader.readLine() ?: return null
        return Protocol.parseServerMessage(line)
    }

    private fun writeLine(writer: BufferedWriter, line: String) {
        writer.write(line)
        writer.newLine()
        writer.flush()
    }

    // ------------------------------------------------------------- persistence

    fun rememberDevice(device: PairedDevice) = store.upsert(device)

    fun pairedDevices(): List<PairedDevice> = store.all()

    fun findPaired(host: String, port: Int): PairedDevice? = store.findForServer(host, port)

    companion object {
        private const val TAG = "WkbClient"
        const val MAX_FILE_BYTES = 8 * 1024 * 1024
        private const val FILE_CHUNK_BYTES = 32 * 1024
    }
}
