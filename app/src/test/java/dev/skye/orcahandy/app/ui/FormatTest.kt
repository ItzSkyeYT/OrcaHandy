package dev.skye.orcahandy.app.ui

import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class FormatTest {
    private val paris = ZoneId.of("Europe/Paris")

    private fun epochMs(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long =
        LocalDateTime.of(year, month, day, hour, minute).atZone(paris).toInstant().toEpochMilli()

    @Test
    fun durationsRoundUpToWholeMinutes() {
        assertEquals("0 min", formatDuration(0))
        assertEquals("<1 min", formatDuration(59))
        assertEquals("1 min", formatDuration(60))
        assertEquals("2 min", formatDuration(61))
        assertEquals("59 min", formatDuration(59 * 60))
        assertEquals("1 h 00 min", formatDuration(3600))
        assertEquals("2 h 05 min", formatDuration(2 * 3600 + 5 * 60))
        assertEquals("1 d 3 h", formatDuration(27 * 3600))
        assertEquals("0 min", formatDuration(-5))
    }

    @Test
    fun agoIsCoarseAndNeverNegative() {
        assertEquals("just now", formatAgo(0))
        assertEquals("just now", formatAgo(-2_000))
        assertEquals("12 s ago", formatAgo(12_400))
        assertEquals("3 min ago", formatAgo(3 * 60_000 + 10))
        assertEquals("2 h ago", formatAgo(2 * 3_600_000L))
        assertEquals("4 d ago", formatAgo(4 * 86_400_000L))
    }

    @Test
    fun etaUsesLocalTimeAndNamesLaterDays() {
        val now = epochMs(2026, 12, 6, 13, 0)

        assertEquals("14:32", formatEta(now, 92 * 60, paris, Locale.UK))
        assertEquals("tomorrow 06:10", formatEta(now, (17 * 60 + 10) * 60L, paris, Locale.UK))
        assertEquals("Tue 13:00", formatEta(now, 2 * 86_400L, paris, Locale.UK))
    }

    @Test
    fun sizesAndTemperatures() {
        assertEquals("999 B", formatSize(999, Locale.UK))
        assertEquals("410 KB", formatSize(410_000, Locale.UK))
        assertEquals("1.2 MB", formatSize(1_240_000, Locale.UK))
        assertEquals("1,2 MB", formatSize(1_240_000, Locale.FRANCE))
        assertEquals("220°", formatCelsius(219.6))
        assertEquals("24°", formatCelsius(24.0))
    }
}
