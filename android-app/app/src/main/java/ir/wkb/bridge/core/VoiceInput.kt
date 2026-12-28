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

/**
 * Streams the phone microphone to the laptop while the mic button is held:
 * 16 kHz mono 16-bit PCM in 100 ms chunks, so the server can run tinyasr and
 * type the Persian transcript into whatever is focused there.
 */
class VoiceInput(private val context: Context, private val client: BridgeClient) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private var recorder: AudioRecord? = null

    private val _active = MutableStateFlow(false)
    val active: StateFlow<Boolean> = _active.asStateFlow()

    fun hasPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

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
        recorder = rec
        _active.value = true
        client.sendVoiceStart()
        val target = rec
        job = scope.launch {
            val buffer = ByteArray(CHUNK_BYTES)
            try {
                while (isActive) {
                    val read = target.read(buffer, 0, buffer.size)
                    if (read <= 0) continue
                    val chunk = if (read == buffer.size) buffer else buffer.copyOf(read)
                    client.sendVoiceChunk(Base64.encodeToString(chunk, Base64.NO_WRAP))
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
        client.sendVoiceStop()
    }

    fun toggle(): Boolean {
        if (_active.value) {
            stop()
            return false
        }
        return start()
    }

    companion object {
        const val SAMPLE_RATE = 16000
        const val CHUNK_BYTES = 3200
    }
}
