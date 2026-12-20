// iOS versions of the MakerWorld pieces the shared screens name (the print setup's SentForPrint.kt).
package dev.skye.orcahandy.app.makerworld

/** The phone's copy of a file it sent to a printer: the iPhone app doesn't send files yet, so there's none. */
object SentForPrint {
    fun of(printerId: String, printerPath: String): java.io.File? = null
}
