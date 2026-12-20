package dev.skye.orcahandy.core.cloud

/** The gateway ids of account printers (shared core, 12 Dec; CloudTransport's companion hands these on). */
object CloudIds {
    private const val ID_PREFIX = "bambu-cloud:"

    /** The opaque gateway id of an account printer. */
    fun printerId(serial: String): String = ID_PREFIX + serial

    /** The serial behind an account printer's id, or null for any other printer. */
    fun serialOf(printerId: String): String? = printerId.takeIf { it.startsWith(ID_PREFIX) }?.removePrefix(ID_PREFIX)
}
