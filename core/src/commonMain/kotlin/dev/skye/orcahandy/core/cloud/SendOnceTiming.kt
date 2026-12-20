package dev.skye.orcahandy.core.cloud

/**
 * When a move, homing or extrusion ([CloudCommand.sendOnce]) may still go
 * through Bambu's plugin, and how long it waits. It goes now or not at all:
 *
 * - Nothing is sent that waited longer than [LATE_MS] for the plugin's worker
 *   (the camera can hold it for seconds), or for its turn after the report
 *   wait. By then whoever asked may have been told "not confirmed" and
 *   tapped again, and the first one would move the head a second time.
 * - A printer with no report in [FRESH_REPORT_MS] is asked for one first, and
 *   the move waits up to [REPORT_WAIT_MS] for it, so "not while printing" is
 *   checked on fresh news (plugin-host refuses on a report older than 30 s).
 * - The printer's answer is awaited until [ANSWER_MS] after the tap (at least
 *   [MIN_ANSWER_MS] after sending), under CloudTransport's 9 s and the signed
 *   router's 15 s, so the plugin's own answer always arrives first.
 *
 * The case it guards against: a move held on the worker that went out after
 * the screen had already said "not confirmed".
 */
object SendOnceTiming {
    const val LATE_MS = 1_500L
    const val FRESH_REPORT_MS = 20_000L
    const val REPORT_WAIT_MS = 3_000L

    /** How long plugin-host may take to say it sent the command; past this it may still send it ("not confirmed"). */
    const val REQUEST_MS = 3_000L
    const val ANSWER_MS = 8_000L
    const val MIN_ANSWER_MS = 1_000L

    /** True when a command that became ready at [readyAt] must not be sent at [now] any more. */
    fun tooLate(readyAt: Long, now: Long): Boolean = now - readyAt > LATE_MS

    /** True when the printer's last report ([lastReportAt], 0 for none) is too old to trust at [now]. */
    fun needsFreshReport(lastReportAt: Long, now: Long): Boolean = now - lastReportAt > FRESH_REPORT_MS

    /** How long to wait at [now] for the printer's answer to a command tapped at [tappedAt]. */
    fun answerWaitMs(tappedAt: Long, now: Long): Long = (tappedAt + ANSWER_MS - now).coerceAtLeast(MIN_ANSWER_MS)
}
