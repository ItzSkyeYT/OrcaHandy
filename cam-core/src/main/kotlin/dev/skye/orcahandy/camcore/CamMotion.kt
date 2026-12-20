package dev.skye.orcahandy.camcore

import kotlin.math.abs

/**
 * Movement near an idle printer (#45: only while it is idle, every time, after a short
 * pause). Fed a small grid of brightness values (0 to 255, one per cell of the picture) a couple of
 * times a second, it compares each with the one before, so a step that then stays (the printer's
 * screen going dark, a light switched on) is no movement: something has to keep changing for
 * [confirmChecks] checks in a row. Most of the picture changing at once is the light, never movement.
 * After an alert it stays quiet until nothing has moved for [quietMs].
 */
class CamMotion(
    /**
     * How much a cell's brightness must change between two checks, in a lit scene. A dark one needs less:
     * a third of its brightness, at least [darkDelta] (a phone in a dark printer, brightness 17 of 255, saw
     * cells change by 3 at most while nothing moved).
     */
    private val cellDelta: Int = 18,
    private val darkDelta: Int = 7,
    /** The share of cells that must change, and at least [minCells] of them. */
    private val share: Float = 0.01f,
    private val minCells: Int = 5,
    /** More than this share changing at once is the light (or the camera's exposure), not movement. */
    private val lightShare: Float = 0.5f,
    private val confirmChecks: Int = 2,
    private val quietMs: Long = 30_000,
) {
    private var previous: IntArray? = null
    private var moving = 0
    private var lastMovementAt = 0L
    /** Starts unarmed: the first [quietMs] without movement arm it (no alert as the camera starts). */
    private var armed = false
    private var started = false

    /** How many cells changed at the last check (for tuning on a real phone). */
    var lastChanged = 0
        private set

    /** The largest change of one cell at the last check (for tuning). */
    var lastLargest = 0
        private set

    /** True when this check starts a movement worth an alert. */
    fun offer(grid: IntArray, nowMs: Long): Boolean {
        if (!started) {
            started = true
            lastMovementAt = nowMs
        }
        val before = previous
        previous = grid.copyOf()
        if (before == null || before.size != grid.size) return false
        var changed = 0
        var largest = 0
        val delta = (grid.average() * 0.35).toInt().coerceIn(darkDelta, cellDelta)
        for (i in grid.indices) {
            val change = abs(grid[i] - before[i])
            if (change > delta) changed++
            if (change > largest) largest = change
        }
        lastChanged = changed
        lastLargest = largest
        // Most of the picture changing is the light (or the exposure) only when one brightness factor explains it:
        // a hand in front of the lens replaces the room with something else (waving gave nothing).
        val light = changed > grid.size * lightShare && sameShift(before, grid, delta)
        val movement = !light && changed >= minCells && changed >= grid.size * share
        if (!movement) {
            moving = 0
            if (!armed && nowMs - lastMovementAt >= quietMs) armed = true
            return false
        }
        moving++
        lastMovementAt = nowMs
        if (armed && moving >= confirmChecks) {
            armed = false
            return true
        }
        return false
    }

    /**
     * Whether [after] is [before] made brighter or darker as a whole: the median of the cells' brightness ratios
     * predicts all but a quarter of them within [delta]. The light coming on does; a hand over most of the
     * picture doesn't (its cells were all kinds of brightness, now they are all the hand's).
     */
    private fun sameShift(before: IntArray, after: IntArray, delta: Int): Boolean {
        val ratios = FloatArray(after.size) { (after[it] + 4f) / (before[it] + 4f) }
        val median = ratios.sortedArray()[ratios.size / 2]
        var unexplained = 0
        for (i in after.indices) {
            if (abs(after[i] - ((before[i] + 4f) * median - 4f)) > delta) unexplained++
        }
        return unexplained < after.size / 4
    }

    /** Forget the pictures seen (the lens or the camera changed): the next one starts afresh, unarmed. */
    fun reset() {
        previous = null
        moving = 0
        armed = false
        started = false
    }

    companion object {
        const val COLUMNS = 32
        const val ROWS = 18

        /**
         * The detector for a sensitivity the phone asked for ("low", "normal" or "high"; anything else is
         * normal). Normal is what a test phone was tuned with (no false movement in daylight or the dark);
         * low wants bigger changes over more of the picture for longer (a pet, a lamp flickering), high
         * catches a hand in a corner.
         */
        fun forSensitivity(level: String?): CamMotion = when (level) {
            "low" -> CamMotion(cellDelta = 27, darkDelta = 10, share = 0.03f, minCells = 12, confirmChecks = 3)
            "high" -> CamMotion(cellDelta = 12, darkDelta = 5, share = 0.005f, minCells = 3, confirmChecks = 2)
            else -> CamMotion()
        }
    }
}
