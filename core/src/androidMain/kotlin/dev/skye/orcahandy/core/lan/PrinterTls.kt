package dev.skye.orcahandy.core.lan

import dev.skye.orcahandy.core.log.LogWords
import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.core.log.Redact
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

/**
 * TLS to a printer on the local network.
 *
 * Printers present a self-signed certificate and are reached by IP address,
 * so neither public CAs nor hostname checks apply. Instead the app pins the
 * printer certificate's SHA-256 fingerprint, like SSH known-hosts: the first
 * successful connection (while the user is adding the printer) records it,
 * and every later connection must present the same certificate.
 */
object PrinterTls {
    /** Prefix of the error message when a pinned printer presents a different certificate (shared: PrinterIdentity). */
    const val IDENTITY_CHANGED = PrinterIdentity.IDENTITY_CHANGED

    /** Prefix of the error message when the certificate names a different serial number. */
    const val SERIAL_MISMATCH = PrinterIdentity.SERIAL_MISMATCH

    /** Printers answer TLS 1.2 only: P2S firmware 01.02 never replies to a TLS 1.3 hello. */
    private const val PROTOCOL = "TLSv1.2"

    /**
     * Opens a TLS socket to [host]:[port].
     *
     * @param pinnedSha256 hex fingerprint to require, or null on first use.
     * @param expectedSerial when set, the certificate's common name must be this
     *   serial number (Bambu printers present `CN=<serial>`), which also catches a
     *   mistyped serial before any login is attempted.
     * @param seen receives the fingerprint actually presented (to store on first use).
     */
    fun open(
        host: String,
        port: Int,
        pinnedSha256: String?,
        timeoutMs: Int,
        expectedSerial: String? = null,
        seen: (String) -> Unit = {},
    ): SSLSocket = open(context(pinnedSha256, expectedSerial, seen), host, port, timeoutMs)

    /** A TLS context that checks the pin and serial; reuse one per printer so FTPS data channels can resume its session. */
    fun context(pinnedSha256: String?, expectedSerial: String?, seen: (String) -> Unit = {}): SSLContext =
        SSLContext.getInstance(PROTOCOL).apply {
            init(null, arrayOf(PinningTrustManager(pinnedSha256, expectedSerial, seen)), SecureRandom())
        }

    fun open(context: SSLContext, host: String, port: Int, timeoutMs: Int): SSLSocket {
        val plain = Socket()
        try {
            plain.connect(InetSocketAddress(host, port), timeoutMs)
            plain.soTimeout = timeoutMs
            val tls = context.socketFactory.createSocket(plain, host, port, true) as SSLSocket
            tls.enabledProtocols = arrayOf(PROTOCOL)
            tls.startHandshake()
            return tls
        } catch (error: Exception) {
            OrcaLog.d(LogWords.PRINTER, "TLS: $host:$port failed after handshake start: ${OrcaLog.describe(error)}")
            try {
                plain.close()
            } catch (ignored: Exception) {
                // Already failing.
            }
            throw error
        }
    }

    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    /** Groups a hex fingerprint for display: "ab12 cd34 …". */
    fun displayFingerprint(hex: String): String = hex.chunked(4).joinToString(" ")

    /** The subject's common name from an RFC 2253 principal such as "CN=01P00A123,O=BBL Technologies". */
    fun commonName(principal: String): String? =
        principal.split(',').map { it.trim() }.firstOrNull { it.startsWith("CN=", ignoreCase = true) }?.substring(3)

    private class PinningTrustManager(
        private val pinnedSha256: String?,
        private val expectedSerial: String?,
        private val seen: (String) -> Unit,
    ) : X509TrustManager {
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            val leaf = chain?.firstOrNull() ?: throw CertificateException("The printer sent no certificate.")
            val principal = leaf.subjectX500Principal.name
            // The same checks, in the same words, as iOS (shared: PrinterIdentity).
            val refusal = PrinterIdentity.refusal(leaf.encoded, commonName(principal), principal, pinnedSha256, expectedSerial, seen)
            if (refusal != null) {
                OrcaLog.w(LogWords.PRINTER, "TLS: certificate refused for printer ${Redact.serial(expectedSerial)} (pin ${if (pinnedSha256 == null) "none yet" else "set"}): $refusal")
                throw CertificateException(refusal)
            }
        }

        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) =
            throw CertificateException("Client certificates are not accepted.")

        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }
}
