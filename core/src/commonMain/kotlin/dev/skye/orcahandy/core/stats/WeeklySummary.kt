package dev.skye.orcahandy.core.stats

import dev.skye.orcahandy.core.fixed
import kotlin.math.roundToLong

/**
 * Issue #21: the week in one notification. The prints that ended from [fromEpochMs] (inclusive) to
 * [toEpochMs] (exclusive): last Monday 00:00 to this Monday 00:00, so each print counts in exactly one
 * week whenever the summary is delivered. Both sources merged; null when there were none.
 */
fun weeklySummary(local: List<PrintRecord>, cloud: List<PrintRecord>, fromEpochMs: Long, toEpochMs: Long): String? {
    val week = mergePrints(local, cloud).filter { record ->
        val ended = record.endedAtEpochMs ?: return@filter false
        ended >= fromEpochMs && ended < toEpochMs
    }
    val stats = PrintStats.of(week)
    if (stats.prints == 0) return null
    val counts = buildString {
        append(if (stats.prints == 1) "1 print" else "${stats.prints} prints")
        val other = stats.prints - stats.finished - stats.failed
        val parts = listOfNotNull(
            stats.finished.takeIf { it > 0 }?.let { "$it finished" },
            stats.failed.takeIf { it > 0 }?.let { "$it failed" },
            other.takeIf { it > 0 }?.let { "$it stopped" },
        )
        // "3 prints (3 finished)" says nothing new: only when it's a mix, or some ended unknown.
        if (parts.isNotEmpty() && !(stats.finished == stats.prints)) append(" (").append(parts.joinToString(", ")).append(')')
    }
    val hours = stats.seconds / 3600.0
    val time = when {
        stats.seconds <= 0 -> null
        hours < 1 -> "${(stats.seconds + 59) / 60} min of printing"
        hours < 10 -> "${hours.fixed(1)} h of printing"
        else -> "${hours.roundToLong()} h of printing"
    }
    val grams = stats.grams.takeIf { it >= 1 }?.let { g ->
        if (g >= 1000) "${(g / 1000).fixed(1)} kg of filament" else "${g.roundToLong()} g of filament"
    }
    return listOfNotNull(counts, time, grams).joinToString(", ") + "."
}
