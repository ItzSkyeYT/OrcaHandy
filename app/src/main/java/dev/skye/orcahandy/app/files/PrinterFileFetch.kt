package dev.skye.orcahandy.app.files

import dev.skye.orcahandy.core.lan.FileServiceException
import java.io.IOException
import java.io.OutputStream

/**
 * A whole file from a printer's storage: over the home network first, else through Bambu's tunnel for a printer that
 * is on the signed-in account (one added on the home network included, when the phone is away from it).
 *
 * The tunnel is only tried when the home attempt wrote nothing: after a partial download the copy would come out
 * as two halves glued together, so the home network's error stands then. A refusal from the printer itself
 * ([FileServiceException]) is the answer on either path: the other isn't asked. When the printer's home link has
 * already failed ([homeDown]), the tunnel goes first instead of after the home network's connect timeout, and the
 * home network is still tried if the tunnel can't open.
 */
internal object PrinterFileFetch {
    /**
     * [home] writes the file into its stream and returns the bytes written, or null for a printer the home network
     * doesn't know (one reached through the account); it throws when the printer can't be reached.
     * [tunnelSerial] is the account serial to try the tunnel with, or null when the printer isn't on the account.
     * [tunnel] writes the file through the tunnel and returns the bytes, or null when the tunnel can't open; [why] says
     * why it can't in a few words, which then is what's thrown ([NotNow]).
     */
    fun fetch(
        out: OutputStream,
        home: (OutputStream) -> Long?,
        tunnelSerial: () -> String?,
        tunnel: (serial: String, OutputStream) -> Long?,
        homeDown: () -> Boolean = { false },
        why: (serial: String) -> String? = { null },
        log: (String) -> Unit = {},
    ): Long {
        val counted = Counting(out)
        fun notNow(serial: String?): IOException? = serial?.let(why)?.let(::NotNow)
        val tunnelFirst = homeDown()
        var tunnelError: Throwable? = null
        if (tunnelFirst) {
            tunnelSerial()?.let { serial ->
                val tried = runCatching { tunnel(serial, counted) }
                tried.getOrNull()?.let { bytes ->
                    log("printer file: $bytes bytes through Bambu Cloud first (the home link is down)")
                    return bytes
                }
                val failed = tried.exceptionOrNull()
                failed?.let { log("printer file: through Bambu Cloud failed (${it.javaClass.simpleName})") }
                if (counted.written > 0) throw IOException(CUT_SHORT)
                if (failed is FileServiceException) throw failed
                tunnelError = failed
            }
        }
        val atHome = runCatching { home(counted) }
        atHome.getOrNull()?.let { return it }
        val homeError = atHome.exceptionOrNull()
        if (homeError != null && counted.written > 0) {
            log("printer file: the home network stopped after ${counted.written} bytes; not tried through Bambu Cloud")
            throw homeError
        }
        if (homeError is FileServiceException) throw homeError
        if (tunnelFirst) throw (if (tunnelError == null) notNow(tunnelSerial()) else null) ?: homeError ?: tunnelError ?: IOException(UNREACHABLE)
        val serial = tunnelSerial() ?: throw homeError ?: IOException(UNREACHABLE)
        val tried = runCatching { tunnel(serial, counted) }
        tried.getOrNull()?.let { bytes ->
            log("printer file: $bytes bytes through Bambu Cloud" + (homeError?.let { " (the home network: ${it.javaClass.simpleName})" } ?: ""))
            return bytes
        }
        val failed = tried.exceptionOrNull()
        failed?.let { log("printer file: through Bambu Cloud failed too (${it.javaClass.simpleName})") }
        if (failed is FileServiceException) throw failed
        throw (if (failed == null) notNow(serial) else null) ?: homeError ?: failed ?: IOException(UNREACHABLE)
    }

    /** The printer's files can't be had for now, and the message says why: it's for the screen as it is. */
    class NotNow(message: String) : IOException(message)

    const val UNREACHABLE = "The printer isn't reachable."
    const val CUT_SHORT = "The download through Bambu Cloud stopped halfway."

    private class Counting(private val inner: OutputStream) : OutputStream() {
        var written = 0L
            private set

        override fun write(b: Int) {
            inner.write(b)
            written++
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            inner.write(b, off, len)
            written += len
        }

        override fun flush() = inner.flush()
    }
}
