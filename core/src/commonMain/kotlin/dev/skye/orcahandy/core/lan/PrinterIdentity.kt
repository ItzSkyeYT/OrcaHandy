package dev.skye.orcahandy.core.lan

import dev.skye.orcahandy.core.Digests
import dev.skye.orcahandy.core.hexString

/**
 * Whether a TLS certificate is the printer's, for every platform (shared core, 12 Dec): the checks PrinterTls's
 * trust manager makes on Android, in the same words. Printers present a self-signed certificate and are reached by
 * IP address, so the app pins its SHA-256 fingerprint like SSH's known hosts, and checks that it names the serial.
 */
object PrinterIdentity {
    /** Prefix of the refusal when a pinned printer presents a different certificate. */
    const val IDENTITY_CHANGED = "Printer identity changed"

    /** Prefix of the refusal when the certificate names a different serial number. */
    const val SERIAL_MISMATCH = "Serial number mismatch"

    /**
     * Null when the certificate ([leafDer], its [commonName] and its [subject] text) is the printer's; otherwise why
     * not. [seen] receives the fingerprint presented (to store on first use, when [pinnedSha256] is null).
     */
    fun refusal(
        leafDer: ByteArray,
        commonName: String?,
        subject: String?,
        pinnedSha256: String?,
        expectedSerial: String?,
        seen: (String) -> Unit = {},
    ): String? {
        if (expectedSerial != null) {
            val named = commonName?.equals(expectedSerial, ignoreCase = true) == true ||
                subject?.contains(expectedSerial, ignoreCase = true) == true
            if (!named) return "$SERIAL_MISMATCH: the printer's certificate names a different serial."
        }
        val fingerprint = Digests.sha256(leafDer).hexString()
        seen(fingerprint)
        if (pinnedSha256 != null && !pinnedSha256.equals(fingerprint, ignoreCase = true)) {
            return "$IDENTITY_CHANGED: its certificate is not the one saved for this printer."
        }
        return null
    }
}
