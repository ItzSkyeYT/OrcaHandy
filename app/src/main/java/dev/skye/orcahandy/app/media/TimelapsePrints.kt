package dev.skye.orcahandy.app.media

import android.content.Context

/**
 * Which print a printer's timelapse pictures belong to, told once for all its cameras. Videos could hold two prints:
 * the first was stopped and the same file started again, OrcaHandy missed the end of the first, and the P2S
 * doesn't say when a print started, so name and start time looked the same. A print that is suddenly behind where it
 * was is a new one, whatever its name.
 */
internal data class PrintSeen(
    val jobName: String?,
    /** Its start: the printer's, or when OrcaHandy first saw it. Stays as it is for the whole print. */
    val startedAt: Long,
    /** The start the printer itself gave, when it does. */
    val reportedStart: Long?,
    val layer: Int?,
    val percent: Int?,
) {
    fun encode(): String = listOf(jobName.orEmpty(), startedAt, reportedStart ?: "", layer ?: "", percent ?: "").joinToString("\u0001")

    companion object {
        fun decode(text: String?): PrintSeen? = text?.split('\u0001')?.takeIf { it.size == 5 }?.let {
            PrintSeen(it[0].ifEmpty { null }, it[1].toLongOrNull() ?: return null, it[2].toLongOrNull(), it[3].toIntOrNull(), it[4].toIntOrNull())
        }

        /** The print on now, after [before] (the last one seen on this printer whose end wasn't seen; null: none). */
        fun next(before: PrintSeen?, jobName: String?, reportedStart: Long?, layer: Int?, percent: Int?, nowMs: Long): PrintSeen {
            if (before == null || !same(before, jobName, reportedStart, layer, percent)) return PrintSeen(jobName, reportedStart ?: nowMs, reportedStart, layer, percent)
            // The name and the printer's own start can come a report late, and a report can leave things out.
            return before.copy(
                jobName = before.jobName ?: jobName,
                reportedStart = before.reportedStart ?: reportedStart,
                layer = layer ?: before.layer,
                percent = percent ?: before.percent,
            )
        }

        private fun same(before: PrintSeen, jobName: String?, reportedStart: Long?, layer: Int?, percent: Int?): Boolean = when {
            before.jobName != null && jobName != null && before.jobName != jobName -> false
            before.reportedStart != null && reportedStart != null && before.reportedStart != reportedStart -> false
            else -> !startedOver(before, layer, percent)
        }

        /**
         * Behind where it was. By its percentage: the layer alone can go back within one print (one object at a time), so
         * it only counts at the very start, for a print stopped within its first percents.
         */
        private fun startedOver(before: PrintSeen, layer: Int?, percent: Int?): Boolean {
            if (before.percent == null || percent == null) return false
            if (percent < before.percent - SLACK_PERCENT) return true
            return percent <= 1 && percent <= before.percent && layer != null && before.layer != null && layer <= 1 && before.layer > 2
        }

        private const val SLACK_PERCENT = 2
    }
}

/** [PrintSeen] per printer, kept across restarts of the app (an update mid-print ends its process). */
internal class TimelapsePrints(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("timelapse_prints", Context.MODE_PRIVATE)

    fun seen(printerId: String, jobName: String?, reportedStart: Long?, layer: Int?, percent: Int?, nowMs: Long): PrintSeen =
        PrintSeen.next(PrintSeen.decode(prefs.getString(printerId, null)), jobName, reportedStart, layer, percent, nowMs)
            .also { prefs.edit().putString(printerId, it.encode()).apply() }

    /** The print on now as last seen, unchanged; null: none. */
    fun current(printerId: String): PrintSeen? = PrintSeen.decode(prefs.getString(printerId, null))

    /** Its end was seen: whatever comes next is another print. When it ended is kept ([lastEnd]). */
    fun over(printerId: String, nowMs: Long = System.currentTimeMillis()) =
        prefs.edit().remove(printerId).putLong(ENDED + printerId, nowMs).apply()

    /** When the printer's last print seen here ended; null: none seen. */
    fun lastEnd(printerId: String): Long? = prefs.getLong(ENDED + printerId, 0L).takeIf { it > 0L }

    private companion object {
        const val ENDED = "ended:"
    }
}
