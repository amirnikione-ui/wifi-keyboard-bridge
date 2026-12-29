package ir.wkb.bridge.core

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Live (streaming) voice-to-text on the phone: audio goes to a tinyasr session
 * while you speak, so final words arrive every few hundred milliseconds and the
 * caller can type them immediately. Everything stays on the device.
 */
class LiveVoice(private val context: Context, private val engine: TinyAsr) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private var recorder: AudioRecord? = null

    private val _active = MutableStateFlow(false)
    val active: StateFlow<Boolean> = _active.asStateFlow()

    private val _partial = MutableStateFlow("")
    /** Words the engine is still unsure about (shown greyed, replaced as they firm up). */
    val partial: StateFlow<String> = _partial.asStateFlow()

    private val _committed = MutableSharedFlow<String>(extraBufferCapacity = 64)
    /** Final text chunks, in order, as they become final. */
    val committed: SharedFlow<String> = _committed.asSharedFlow()

    private val _text = MutableStateFlow("")
    /** All final words of the current recording, joined. */
    val text: StateFlow<String> = _text.asStateFlow()

    private val _error = MutableStateFlow("")
    val error: StateFlow<String> = _error.asStateFlow()

    fun hasPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    fun start(lang: String = TinyAsr.DEFAULT_LANG): Boolean {
        if (_active.value) return false
        if (!hasPermission()) return false
        val session = engine.sessionStart(lang)
        if (session == 0L) {
            _error.value = engine.error.ifEmpty { "speech model failed to load" }
            return false
        }
        val min = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(min, CHUNK_BYTES * 4),
            )
        } catch (_: Exception) {
            engine.sessionFree(session)
            return false
        }
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            rec.release()
            engine.sessionFree(session)
            return false
        }
        try {
            rec.startRecording()
        } catch (_: Exception) {
            rec.release()
            engine.sessionFree(session)
            return false
        }
        _error.value = ""
        _partial.value = ""
        _text.value = ""
        recorder = rec
        _active.value = true
        job = scope.launch {
            val chunk = ByteArray(CHUNK_BYTES)
            try {
                while (isActive) {
                    val read = targetRead(rec, chunk)
                    if (read < 0) break
                    if (read == 0) continue
                    val data = if (read == chunk.size) chunk else chunk.copyOf(read)
                    handle(engine.sessionPush(session, data))
                }
            } finally {
                handle(engine.sessionFinish(session))
                engine.sessionFree(session)
                runCatching { rec.release() }
                if (recorder === rec) recorder = null
                _active.value = false
                _partial.value = ""
            }
        }
        return true
    }

    private fun targetRead(rec: AudioRecord, buffer: ByteArray): Int = try {
        rec.read(buffer, 0, buffer.size)
    } catch (_: Exception) {
        -1
    }

    private fun handle(events: String?) {
        val parsed = TinyAsr.parseEvents(events)
        if (parsed.commit.isNotEmpty()) {
            _committed.tryEmit(parsed.commit)
            _text.value = if (_text.value.isEmpty()) parsed.commit else "${_text.value} ${parsed.commit}"
        }
        _partial.value = parsed.partial
    }

    fun stop() {
        if (!_active.value) return
        _active.value = false
        val rec = recorder
        if (rec != null) runCatching { rec.stop() }
    }

    fun toggle(lang: String = TinyAsr.DEFAULT_LANG): Boolean {
        if (_active.value) {
            stop()
            return false
        }
        return start(lang)
    }

    companion object {
        const val SAMPLE_RATE = 16000
        const val CHUNK_BYTES = 3200
    }
}
