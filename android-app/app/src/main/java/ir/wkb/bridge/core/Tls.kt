package ir.wkb.bridge.core

import java.net.InetSocketAddress
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

/** TLS with certificate pinning: the phone only talks to the laptop whose
 *  certificate fingerprint was delivered by the QR code (or pinned on pairing). */
object PinnedTls {
    const val READ_TIMEOUT_MS = 12_000

    fun open(host: String, port: Int, fingerprint: String?, connectTimeoutMs: Int = 6000): SSLSocket {
        val context = SSLContext.getInstance("TLS")
        val trust = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit

            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                val leaf = chain?.firstOrNull() ?: throw CertificateException("no certificate")
                if (fingerprint != null) {
                    val actual = sha256Hex(leaf.encoded)
                    if (!MessageDigest.isEqual(actual.toByteArray(), fingerprint.lowercase().toByteArray())) {
                        throw CertificateException("certificate fingerprint mismatch")
                    }
                }
            }

            override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
        }
        context.init(null, arrayOf(trust), SecureRandom())
        val socket = context.socketFactory.createSocket() as SSLSocket
        socket.connect(InetSocketAddress(host, port), connectTimeoutMs)
        socket.soTimeout = READ_TIMEOUT_MS
        socket.tcpNoDelay = true
        val preferred = socket.supportedProtocols.filter { it == "TLSv1.3" || it == "TLSv1.2" }
        if (preferred.isNotEmpty()) socket.enabledProtocols = preferred.toTypedArray()
        socket.startHandshake()
        return socket
    }

    /** SHA-256 fingerprint of the server certificate currently in use. */
    fun peerFingerprint(socket: SSLSocket): String {
        val der = socket.session.peerCertificates.first().encoded
        return sha256Hex(der)
    }

    private fun sha256Hex(data: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
}
