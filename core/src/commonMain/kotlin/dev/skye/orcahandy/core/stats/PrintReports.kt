package dev.skye.orcahandy.core.stats

/**
 * Reading a printer's reports around a print's start, for the spools. A P2S gives no start time, so a
 * print is known by "0|name", which repeats, and a print's first reports can still carry the last print's name, layer
 * and percent. Taking those for a new print planned the ended one again, and a stale layer took a new print's whole plan
 * off at once (what's taken off is never given back).
 */
object PrintReports {
    /** A report showing a print's first layers or percents (or none at all): a print that has just begun. */
    fun fresh(layer: Int?, percent: Int?): Boolean = (layer ?: 0) <= 1 || (percent ?: 0) <= 1

    /**
     * A printing report under the key of the print that just ended, repeating a layer and percent it ended on ([endedAt]:
     * its last printing report's and its ending report's, which differ: 90 % then 100 % at layer 82 of one print): that
     * print's tail. The same file printed again shows its own (a reprint first seen mid-way was ignored for its whole run
     * by an older rule; a timer counted from the start of a long preparation).
     */
    fun tailOfEnded(job: String, ended: String?, layer: Int?, percent: Int?, endedAt: List<Pair<Int?, Int?>>): Boolean =
        job == ended && !fresh(layer, percent) && endedAt.any { (l, p) -> l == layer && p == percent }

    /**
     * After a print's file couldn't be read from the printer for the [tries]-th time, how long until it's asked again, or
     * null when that was the last try. A P2S can refuse a print's file in its first minutes ("result 2", read without
     * trouble 47 minutes later), and nothing asked again: the print went without its use by layer.
     */
    fun fileRetryAfterMs(tries: Int): Long? = when (tries) {
        1 -> 3 * 60_000L
        2 -> 9 * 60_000L
        3 -> 27 * 60_000L
        else -> null
    }

    /** A print's progress may come off its spools: a fresh report came for it, or [waitMs] passed since it was first seen. */
    fun progressAllowed(freshSeen: Boolean, firstSeenMs: Long, nowMs: Long, waitMs: Long): Boolean = freshSeen || nowMs - firstSeenMs >= waitMs
}
