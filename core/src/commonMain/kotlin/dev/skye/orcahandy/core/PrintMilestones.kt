package dev.skye.orcahandy.core

/** Moments worth telling the user about even when the app is not on screen. */
enum class PrintMilestone {
    FINISHED,
    FAILED,
}

private val ACTIVE_STATES = setOf(PrinterState.PREPARING, PrinterState.PRINTING, PrinterState.PAUSED)

/**
 * Returns the milestone reached between two consecutive statuses of the same
 * printer, or null.
 *
 * Only a transition out of an active print counts, so opening the app on a
 * printer that finished hours ago, or a user stopping a print (which returns
 * the printer to IDLE), never produces a notification.
 */
fun printMilestone(previous: PrinterStatus?, next: PrinterStatus): PrintMilestone? {
    if (previous == null || previous.printerId != next.printerId) return null
    if (previous.state !in ACTIVE_STATES) return null
    return when (next.state) {
        PrinterState.FINISHED -> PrintMilestone.FINISHED
        PrinterState.FAILED -> PrintMilestone.FAILED
        else -> null
    }
}
