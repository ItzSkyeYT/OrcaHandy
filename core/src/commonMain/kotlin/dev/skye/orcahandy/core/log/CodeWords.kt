package dev.skye.orcahandy.core.log

import dev.skye.orcahandy.core.PrinterAlert
import kotlin.concurrent.Volatile

/**
 * Bambu's own words for a printer's codes, for log lines written where the codes arrive (the transports, in the shared
 * core): the app points these at the lists it keeps on the phone (HmsTexts) as it starts. Null when the list for that
 * printer type isn't on the phone yet, or nothing was set (unit tests, iOS for now): the code is logged either way.
 */
object CodeWords {
    /** Bambu's words for a print error (`print_error`) on the printer with this serial. */
    @Volatile
    var printErrors: ((serial: String, code: Long) -> String?)? = null

    /** Bambu's words for a health message (HMS) on the printer with this serial. */
    @Volatile
    var alerts: ((serial: String, alert: PrinterAlert) -> String?)? = null

    fun printError(serial: String?, code: Long): String? =
        serial?.let { s -> runCatching { printErrors?.invoke(s, code) }.getOrNull() }

    fun alert(serial: String?, alert: PrinterAlert): String? =
        serial?.let { s -> runCatching { alerts?.invoke(s, alert) }.getOrNull() }

    /** A print error as Bambu's apps write it, "0700_8011", from the report's number. */
    fun printErrorCode(code: Long): String {
        val hex = (code and 0xFFFFFFFFL).toString(16).uppercase().padStart(8, '0')
        return hex.take(4) + "_" + hex.drop(4)
    }

    /** "print_error 0700_8011: Failed to get AMS mapping table", or the code alone when its words aren't known. */
    fun describePrintError(serial: String?, code: Long): String =
        "print_error ${printErrorCode(code)}" + (printError(serial, code)?.let { ": $it" } ?: "")
}
