package ir.wkb.bridge.core

import java.net.URLDecoder

/**
 * The QR code on the laptop contains:
 *   wkb://pair?h=<host>&p=<port>&c=<6-digit code>&f=<sha256 certificate fingerprint>
 */
data class PairingPayload(
    val host: String,
    val port: Int,
    val code: String,
    val fingerprint: String,
) {
    companion object {
        fun parse(raw: String): PairingPayload? {
            val trimmed = raw.trim()
            if (!trimmed.startsWith("wkb://pair")) return null
            val query = trimmed.substringAfter('?', "")
            val params = HashMap<String, String>()
            for (part in query.split('&')) {
                if (part.isEmpty()) continue
                val idx = part.indexOf('=')
                if (idx <= 0) continue
                val key = part.substring(0, idx)
                val value = try {
                    URLDecoder.decode(part.substring(idx + 1), "UTF-8")
                } catch (e: Exception) {
                    continue
                }
                params[key] = value
            }
            val host = params["h"]?.takeIf { it.isNotBlank() } ?: return null
            val port = params["p"]?.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
            val code = params["c"]?.takeIf { it.length == 6 && it.all(Char::isDigit) } ?: return null
            val fp = params["f"]?.lowercase()?.takeIf { it.length == 64 && it.all { ch -> ch in "0123456789abcdef" } }
                ?: return null
            return PairingPayload(host, port, code, fp)
        }
    }
}
