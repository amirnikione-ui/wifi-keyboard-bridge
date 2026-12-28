package ir.wkb.bridge.core

import org.json.JSONArray
import org.json.JSONObject
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** Messages the server can send to the phone. */
sealed interface ServerMessage {
    data class Challenge(val nonce: String) : ServerMessage
    data class Paired(val id: String, val key: String, val name: String, val server: String, val fp: String?) : ServerMessage
    data class Ok(val server: String) : ServerMessage
    data object Pong : ServerMessage
    data class Error(val code: String, val message: String) : ServerMessage
    data class Request(
        val id: String,
        val what: String,
        val kind: String,
        val key: String,
        val x: Float = 0f,
        val y: Float = 0f,
        val x2: Float = 0f,
        val y2: Float = 0f,
        val ms: Int = 300,
    ) : ServerMessage
    data class Heard(val text: String, val error: String) : ServerMessage
    data class Unknown(val type: String) : ServerMessage
}

/**
 * Wire protocol: newline-delimited JSON over a pinned TLS connection.
 * Kept free of Android framework types so it can be unit tested on the JVM.
 */
object Protocol {
    const val VERSION = 1
    const val DEFAULT_PORT = 45790
    const val DISCOVERY_PORT = 45789
    const val MAX_TEXT_CHUNK = 4000

    fun text(s: String): String = JSONObject().put("t", "text").put("s", s).toString()

    fun back(n: Int = 1): String = JSONObject().put("t", "back").put("n", n).toString()

    fun key(key: String, mods: List<String> = emptyList()): String {
        val o = JSONObject().put("t", "key").put("k", key)
        if (mods.isNotEmpty()) o.put("m", JSONArray(mods))
        return o.toString()
    }

    fun setting(key: String, value: String): String =
        JSONObject().put("t", "setting").put("key", key).put("value", value).toString()

    fun ping(): String = JSONObject().put("t", "ping").toString()

    fun move(dx: Int, dy: Int): String =
        JSONObject().put("t", "move").put("dx", dx).put("dy", dy).toString()

    fun scroll(dy: Int, dx: Int = 0): String =
        JSONObject().put("t", "scroll").put("dy", dy).put("dx", dx).toString()

    fun click(button: String = "left"): String =
        JSONObject().put("t", "click").put("b", button).toString()

    fun button(button: String, down: Boolean): String =
        JSONObject().put("t", "button").put("b", button).put("down", down).toString()

    fun fileStart(name: String, mime: String, size: Int): String =
        JSONObject().put("t", "file").put("n", name).put("m", mime).put("s", size).toString()

    fun fileChunk(base64: String): String =
        JSONObject().put("t", "fchunk").put("d", base64).toString()

    fun fileEnd(): String = JSONObject().put("t", "fend").toString()

    fun screen(w: Int, h: Int, jpegBase64: String): String =
        JSONObject().put("t", "screen").put("w", w).put("h", h).put("d", jpegBase64).toString()

    fun info(
        id: String,
        model: String,
        android: String,
        battery: Int,
        charging: Boolean,
        free: Long,
        total: Long,
    ): String = JSONObject()
        .put("t", "info")
        .put("id", id)
        .put("model", model)
        .put("android", android)
        .put("battery", battery)
        .put("charging", charging)
        .put("free", free)
        .put("total", total)
        .toString()

    fun listReply(id: String, files: JSONArray): String =
        JSONObject().put("t", "res").put("id", id).put("files", files).toString()

    fun fileData(id: String, base64: String): String =
        JSONObject().put("t", "fdata").put("id", id).put("d", base64).toString()

    fun fileDone(id: String): String = JSONObject().put("t", "rend").put("id", id).toString()

    fun touchReply(id: String, ok: Boolean, reason: String = ""): String =
        JSONObject().put("t", "res").put("id", id).put("ok", ok).put("reason", reason).toString()

    fun voiceStart(): String = JSONObject().put("t", "voice").put("state", "start").toString()

    fun voiceChunk(base64: String): String = JSONObject().put("t", "vpcm").put("d", base64).toString()

    fun voiceStop(): String = JSONObject().put("t", "voice").put("state", "stop").toString()

    fun pair(code: String, deviceName: String): String =
        JSONObject().put("t", "pair").put("code", code).put("name", deviceName).toString()

    fun auth(id: String, proof: String): String =
        JSONObject().put("t", "auth").put("id", id).put("proof", proof).toString()

    fun parseServerMessage(line: String): ServerMessage {
        val o = try {
            JSONObject(line)
        } catch (e: Exception) {
            return ServerMessage.Unknown("invalid")
        }
        return when (o.optString("t")) {
            "challenge" -> ServerMessage.Challenge(o.optString("nonce"))
            "paired" -> ServerMessage.Paired(
                id = o.optString("id"),
                key = o.optString("key"),
                name = o.optString("name"),
                server = o.optString("server"),
                fp = o.optString("fp").ifEmpty { null },
            )
            "ok" -> ServerMessage.Ok(o.optString("name"))
            "pong" -> ServerMessage.Pong
            "heard" -> ServerMessage.Heard(o.optString("text"), o.optString("error"))
            "error" -> ServerMessage.Error(o.optString("code"), o.optString("msg"))
            "req" -> ServerMessage.Request(
                id = o.optString("id"),
                what = o.optString("what"),
                kind = o.optString("kind"),
                key = o.optString("key"),
                x = o.optDouble("x", 0.0).toFloat(),
                y = o.optDouble("y", 0.0).toFloat(),
                x2 = o.optDouble("x2", 0.0).toFloat(),
                y2 = o.optDouble("y2", 0.0).toFloat(),
                ms = o.optInt("ms", 300),
            )
            else -> ServerMessage.Unknown(o.optString("t"))
        }
    }

    /** HMAC-SHA256(key, nonce) as lowercase hex — the authentication proof. */
    fun hmacProof(keyBase64: String, nonceBase64: String): String {
        val key = Base64.getDecoder().decode(keyBase64)
        val nonce = Base64.getDecoder().decode(nonceBase64)
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(nonce).joinToString("") { "%02x".format(it) }
    }

    /** Splits a long text into protocol-sized chunks that preserve order. */
    fun chunkText(text: String, maxChunk: Int = MAX_TEXT_CHUNK): List<String> {
        if (text.length <= maxChunk) return listOf(text)
        val out = ArrayList<String>()
        var i = 0
        while (i < text.length) {
            var end = minOf(i + maxChunk, text.length)
            // never split a surrogate pair
            if (end < text.length && Character.isHighSurrogate(text[end - 1])) end -= 1
            if (end == i) end = minOf(i + 2, text.length)
            out.add(text.substring(i, end))
            i = end
        }
        return out
    }
}
