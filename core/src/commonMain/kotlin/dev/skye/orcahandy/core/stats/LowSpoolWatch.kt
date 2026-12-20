package dev.skye.orcahandy.core.stats

/**
 * When to say a spool is running low (issue #16, its second half): once, as OrcaHandy's estimate of a
 * loaded spool goes under the owner's threshold, and again only after it has been well above it (a new
 * or refilled spool), so an estimate hovering around the line doesn't warn each time it wobbles.
 * [warned] holds the spools already warned about (by [SpoolLedger.keyOf]); the app keeps it between runs.
 */
class LowSpoolWatch(private val warned: MutableSet<String> = HashSet()) {
    /** The spools warned about now, to keep. */
    val remembered: Set<String> get() = warned.toSet()

    /**
     * [loaded]: each loaded spool's key and estimate in grams (spools without one left out). Returns the
     * keys newly under [threshold] grams, in the order given; nothing when [threshold] is null (off).
     */
    fun check(loaded: Map<String, Double>, threshold: Int?): List<String> {
        if (threshold == null || threshold <= 0) return emptyList()
        val rearm = threshold + maxOf(REARM_MIN_GRAMS, threshold / 5)
        loaded.forEach { (key, grams) -> if (grams >= rearm) warned -= key }
        return loaded.filter { (key, grams) -> grams < threshold && warned.add(key) }.keys.toList()
    }

    companion object {
        /** Back over the line by this much (or a fifth of it) and the spool can warn again. */
        const val REARM_MIN_GRAMS = 25

        /** The choices in Settings; null is off. */
        val CHOICES = listOf(50, 100, 200)
        const val DEFAULT_GRAMS = 100
    }
}
