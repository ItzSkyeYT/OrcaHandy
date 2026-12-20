package dev.skye.orcahandy.app

import dev.skye.orcahandy.core.PrinterState
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Issue #27: the few characters of a running print's status bar chip (Android 16 Live Updates): "42%",
 * "1h20" / "35m", or "14:05", as chosen in Appearance. A paused print says so; with nothing to show,
 * null (the chip shows the app's icon). The chosen value falls back to the percentage when unknown.
 */
internal fun chipText(
    choice: ChipText,
    state: PrinterState,
    percent: Int?,
    remainingSeconds: Long?,
    nowMs: Long,
    zone: ZoneId,
    use24Hour: Boolean = true,
): String? {
    if (state == PrinterState.PAUSED) return "Paused"
    val left = remainingSeconds?.takeIf { it > 0 }
    val chosen = when (choice) {
        ChipText.PERCENT -> null
        ChipText.TIME_LEFT -> left?.let(::shortDuration)
        ChipText.FINISH_TIME -> left?.let {
            val pattern = if (use24Hour) "HH:mm" else "h:mma"
            DateTimeFormatter.ofPattern(pattern, Locale.ROOT).format(Instant.ofEpochMilli(nowMs + it * 1000).atZone(zone))
        }
    }
    return chosen ?: percent?.let { "$it%" }
}

/** "1h20", "35m", at least "1m". */
internal fun shortDuration(seconds: Long): String {
    val minutes = ((seconds + 59) / 60).coerceAtLeast(1)
    return if (minutes >= 60) "%dh%02d".format(Locale.ROOT, minutes / 60, minutes % 60) else "${minutes}m"
}
