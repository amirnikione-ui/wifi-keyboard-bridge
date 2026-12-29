package ir.wkb.bridge.core

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Base64
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream

/** Result of one recording: the recognized text, or a short error reason. */
data class Transcript(val text: String, val error: String = "")

/**
 * Records the phone microphone (16 kHz mono 16-bit PCM).
 *
 * When the on-device tinyasr engine is loaded the audio stays on the phone and
 * is transcribed offline; otherwise it is streamed to the laptop, which runs
 * its own tinyasr copy and types the transcript there.
 */
class VoiceInput(
    private val context: Context,
    private val client: BridgeClient?,
    private val engine: TinyAsr?,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private var recorder: AudioRecord? = null
    private val buffer = ByteArrayOutputStream()
    private var local = false

    private val _active = MutableStateFlow(false)
    val active: StateFlow<Boolean> = _active.asStateFlow()

    private val _result = MutableStateFlow<Transcript?>(null)

    /** Last offline transcript; null once consumed. */
    val result: StateFlow<Transcript?> = _result.asStateFlow()

    fun hasPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    /** True when transcription runs on the phone without any connection. */
    val offline: Boolean get() = engine?.ready == true

    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        if (_active.value || !hasPermission()) return false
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
            return false
        }
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            rec.release()
            return false
        }
        try {
            rec.startRecording()
        } catch (_: Exception) {
            rec.release()
            return false
        }
        buffer.reset()
        local = engine?.ready == true
        recorder = rec
        _active.value = true
        _result.value = null
        if (!local) client?.sendVoiceStart()
        val target = rec
        job = scope.launch {
            val chunk = ByteArray(CHUNK_BYTES)
            try {
                while (isActive) {
                    val read = target.read(chunk, 0, chunk.size)
                    if (read <= 0) continue
                    if (local) {
                        buffer.write(chunk, 0, read)
                    } else {
                        val slice = if (read == chunk.size) chunk else chunk.copyOf(read)
                        client?.sendVoiceChunk(Base64.encodeToString(slice, Base64.NO_WRAP))
                    }
                }
            } finally {
                runCatching { target.release() }
                if (recorder === target) recorder = null
                _active.value = false
            }
        }
        return true
    }

    fun stop() {
        if (!_active.value) return
        _active.value = false
        val rec = recorder
        job?.cancel()
        job = null
        if (rec != null) {
            runCatching { rec.stop() }
        }
        if (local) {
            val pcm = buffer.toByteArray()
            buffer.reset()
            scope.launch {
                val text = engine?.transcribe(pcm).orEmpty()
                val error = if (text.isEmpty()) (engine?.error?.ifEmpty { null } ?: "empty") else ""
                _result.value = Transcript(text, error)
            }
        } else {
            client?.sendVoiceStop()
        }
    }

    fun toggle(): Boolean {
        if (_active.value) {
            stop()
            return false
        }
        return start()
    }

    fun clearResult() {
        _result.value = null
    }

    companion object {
        const val SAMPLE_RATE = 16000
        const val CHUNK_BYTES = 3200
    }
}
