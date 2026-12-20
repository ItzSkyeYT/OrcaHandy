package dev.skye.orcahandy.app.ui

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.roundToInt

/** "2 h 05 min", "12 min", "<1 min". Never negative. */
fun formatDuration(seconds: Long): String {
    val total = seconds.coerceAtLeast(0)
    val minutes = (total + 59) / 60
    return when {
        total == 0L -> "0 min"
        total < 60 -> "<1 min"
        minutes < 60 -> "$minutes min"
        minutes < 24 * 60 -> "${minutes / 60} h ${(minutes % 60).toString().padStart(2, '0')} min"
        else -> "${minutes / (24 * 60)} d ${(minutes % (24 * 60)) / 60} h"
    }
}

/** "just now", "12 s ago", "3 min ago", "2 h ago", "4 d ago". */
/**
 * The wall clock, ticking once a second (the view model's `now`), for the few lines that really change every
 * second. For smoothness, the app's top level only follows it every [PRESENT_EVERY_MS], so the whole
 * screen no longer recomposes each second; a line reading this recomposes alone.
 */
val LocalNow = androidx.compose.runtime.staticCompositionLocalOf<androidx.compose.runtime.State<Long>> {
    androidx.compose.runtime.mutableLongStateOf(System.currentTimeMillis())
}

/** How often the printers' presentation (staleness, "Done 14:32") is rebuilt from the clock alone. */
const val PRESENT_EVERY_MS = 5_000L

/** "Updated 3 s ago", ticking by itself, or null before any report. */
@androidx.compose.runtime.Composable
fun updatedAgo(atMs: Long?): String? = atMs?.let { "Updated ${formatAgo(LocalNow.current.value - it)}" }

fun formatAgo(elapsedMs: Long): String {
    val seconds = elapsedMs.coerceAtLeast(0) / 1000
    return when {
        seconds < 5 -> "just now"
        seconds < 60 -> "$seconds s ago"
        seconds < 3600 -> "${seconds / 60} min ago"
        seconds < 86_400 -> "${seconds / 3600} h ago"
        else -> "${seconds / 86_400} d ago"
    }
}

/** Local finish time: "14:32", "tomorrow 06:10", or "Mon 09:00" further out. */
fun formatEta(nowMs: Long, remainingSeconds: Long, zone: ZoneId, locale: Locale): String {
    val now = Instant.ofEpochMilli(nowMs).atZone(zone)
    val end = now.plusSeconds(remainingSeconds.coerceAtLeast(0))
    val time = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale).format(end)
    return when (ChronoUnit.DAYS.between(now.toLocalDate(), end.toLocalDate())) {
        0L -> time
        1L -> "tomorrow $time"
        else -> "${end.dayOfWeek.getDisplayName(TextStyle.SHORT, locale)} $time"
    }
}

/** Whole degrees: "219°". */
fun formatCelsius(value: Double): String = "${value.roundToInt()}°"

/** "410 KB", "1.2 MB". */
fun formatSize(bytes: Long, locale: Locale = Locale.getDefault()): String = when {
    bytes < 1_000 -> "$bytes B"
    bytes < 1_000_000 -> "${(bytes + 500) / 1_000} KB"
    else -> String.format(locale, "%.1f MB", bytes / 1_000_000.0)
}
