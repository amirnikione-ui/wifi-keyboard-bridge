package ir.wkb.bridge.core

import android.content.Context
import android.content.res.AssetManager

/**
 * On-device Persian speech recognition: the tinyasr engine (compiled for
 * Android) plus the bundled fa model, so voice typing works fully offline.
 */
class TinyAsr(context: Context) {
    private val assets: AssetManager = context.applicationContext.assets
    private val lock = Any()
    private var handle = 0L
    private var lastError = ""

    val ready: Boolean
        get() = synchronized(lock) { handle != 0L }

    val error: String
        get() = synchronized(lock) { lastError }

    /** Loads the bundled model; safe to call repeatedly (no-op once loaded). */
    fun load(): Boolean = synchronized(lock) {
        if (handle != 0L) return true
        try {
            val asr = assets.open(MODEL_PATH).use { it.readBytes() }
            val vad = assets.open(VAD_PATH).use { it.readBytes() }
            handle = nativeLoad(asr, vad)
            lastError = ""
        } catch (e: Throwable) {
            lastError = e.message ?: e.javaClass.simpleName
            handle = 0L
        }
        handle != 0L
    }

    /** Transcribes 16 kHz mono s16le PCM to plain text ("" when nothing was heard). */
    fun transcribe(pcm16: ByteArray, lang: String = DEFAULT_LANG): String {
        if (pcm16.size < 3200) return ""
        if (!load()) return ""
        val samples = FloatArray(pcm16.size / 2)
        for (i in samples.indices) {
            val lo = pcm16[2 * i].toInt() and 0xFF
            val hi = pcm16[2 * i + 1].toInt()
            samples[i] = ((hi shl 8) or lo).toFloat() / 32768f
        }
        val raw = try {
            synchronized(lock) { nativeTranscribe(handle, lang, samples) }
        } catch (e: Throwable) {
            lastError = e.message ?: e.javaClass.simpleName
            ""
        } ?: ""
        return parsePieces(raw)
    }

    fun release() = synchronized(lock) {
        if (handle != 0L) {
            nativeFree(handle)
            handle = 0L
        }
    }

    companion object {
        const val DEFAULT_LANG = "fa"
        private const val MODEL_PATH = "models/fa.tzf"
        private const val VAD_PATH = "models/silero_vad.onnx"

        init {
            try {
                System.loadLibrary("tinyasr_jni")
            } catch (_: Throwable) {
                // Not available in plain JVM unit tests; the device always has it.
            }
        }

        private val TEXT_FIELD = Regex("\"text\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"")

        /** Turns the engine's JSON piece lines into one spaced string. */
        fun parsePieces(raw: String): String {
            val parts = ArrayList<String>()
            for (match in TEXT_FIELD.findAll(raw)) {
                val text = unescape(match.groupValues[1]).trim()
                if (text.isNotEmpty()) parts.add(text)
            }
            return parts.joinToString(" ").trim()
        }

        private fun unescape(value: String): String {
            if (!value.contains('\\')) return value
            val out = StringBuilder(value.length)
            var i = 0
            while (i < value.length) {
                val c = value[i]
                if (c != '\\' || i + 1 >= value.length) {
                    out.append(c)
                    i++
                    continue
                }
                when (val next = value[i + 1]) {
                    'n' -> { out.append('\n'); i += 2 }
                    't' -> { out.append('\t'); i += 2 }
                    'r' -> { out.append('\r'); i += 2 }
                    'b' -> { out.append('\b'); i += 2 }
                    'f' -> { out.append('\u000C'); i += 2 }
                    'u' -> {
                        val hex = value.substring(i + 2, minOf(i + 6, value.length))
                        val code = hex.toIntOrNull(16)
                        if (code != null && hex.length == 4) {
                            out.append(code.toChar())
                            i += 6
                        } else {
                            out.append(next)
                            i += 2
                        }
                    }
                    else -> { out.append(next); i += 2 }
                }
            }
            return out.toString()
        }

        @JvmStatic
        private external fun nativeLoad(asr: ByteArray, vad: ByteArray): Long

        @JvmStatic
        private external fun nativeTranscribe(handle: Long, lang: String, pcm: FloatArray): String?

        @JvmStatic
        private external fun nativeFree(handle: Long)
    }
}
