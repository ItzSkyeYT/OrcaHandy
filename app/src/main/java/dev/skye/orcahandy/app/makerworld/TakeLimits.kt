package dev.skye.orcahandy.app.makerworld

/**
 * The limits OrcaHandy keeps on MakerWorld, apart from the website object so they're tested on
 * the PC: the pause switch's word on signed-in calls and files; at most one file every 10 seconds and 20 in any hour;
 * after MakerWorld refuses (418, 429), no signed-in call for 24 hours, kept across restarts through [readRest]/[writeRest].
 */
class TakeLimits(
    private val clock: () -> Long = System::currentTimeMillis,
    private val readRest: () -> Long = { 0L },
    private val writeRest: (Long) -> Unit = {},
) {
    @Volatile var allowSignedIn = true
    @Volatile var allowDownloads = true
    @Volatile private var restMemory = 0L
    private val takenAt = ArrayDeque<Long>()

    /** Until when signed-in calls rest after a refusal (0: not resting). */
    fun restingUntil(): Long = maxOf(restMemory, readRest())

    fun signedInAllowed(): Boolean = allowSignedIn && clock() >= restingUntil()

    /** An answer's [status]: a 418 or 429 starts the 24-hour rest. True when it did. */
    fun refused(status: Int): Boolean {
        if (status != 418 && status != 429) return false
        val until = clock() + REST_MS
        restMemory = until
        writeRest(until)
        return true
    }

    /** A file may be taken now (counted when true): at most one every 10 seconds and [PER_HOUR] in any hour. */
    @Synchronized
    fun takeAllowedNow(): Boolean {
        val now = clock()
        while (takenAt.isNotEmpty() && now - takenAt.first() > HOUR_MS) takenAt.removeFirst()
        if ((takenAt.lastOrNull()?.let { now - it < GAP_MS } == true) || takenAt.size >= PER_HOUR) return false
        takenAt.addLast(now)
        return true
    }

    /** When the last counted file was asked for (null: none in the last hour). */
    @Synchronized
    fun lastTake(): Long? = takenAt.lastOrNull()

    private val writesAt = ArrayDeque<Long>()

    /**
     * A write (a like, a comment, a report…) takes its turn: how long to wait before sending it, at least [WRITE_GAP_MS]
     * after the one before (its turn is kept, so writes asked at once go one after another), or null when [WRITES_PER_HOUR]
     * already went in the last hour.
     */
    @Synchronized
    fun writeSlot(): Long? {
        val now = clock()
        while (writesAt.isNotEmpty() && now - writesAt.first() >= HOUR_MS) writesAt.removeFirst()
        if (writesAt.size >= WRITES_PER_HOUR) return null
        val at = writesAt.lastOrNull()?.let { maxOf(now, it + WRITE_GAP_MS) } ?: now
        writesAt.addLast(at)
        return at - now
    }

    companion object {
        /** One write at most every 3 seconds… */
        const val WRITE_GAP_MS = 3_000L
        /** …and this many in any hour. */
        const val WRITES_PER_HOUR = 30
        /** One file at most every 10 seconds. */
        const val GAP_MS = 10_000L
        /** And at most this many in any hour. */
        const val PER_HOUR = 20
        const val HOUR_MS = 60 * 60_000L
        /** After a refusal, signed-in calls rest this long. */
        const val REST_MS = 24 * 60 * 60_000L
    }
}
