package dev.skye.orcahandy.core.stats

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WeeklySummaryTest {
    private val now = 1_765_000_000_000L
    private val hour = 3_600_000L

    private fun print(id: String, endedHoursAgo: Long?, lastedHours: Double, result: PrintResult = PrintResult.FINISHED, grams: Double? = null) =
        PrintRecord(
            id = id,
            source = PrintSource.THIS_PHONE,
            printerId = "p",
            printerName = "Workshop P2S",
            jobName = id,
            startedAtEpochMs = now - ((endedHoursAgo ?: 0) * hour) - (lastedHours * hour).toLong(),
            endedAtEpochMs = endedHoursAgo?.let { now - it * hour },
            result = result,
            weightGrams = grams,
        )

    @Test
    fun aMixedWeek() {
        val prints = listOf(
            print("a", 2, 3.0, grams = 120.0),
            print("b", 30, 5.5, grams = 300.0),
            print("c", 50, 1.0, PrintResult.FAILED, grams = 10.0),
            print("old", 24 * 9, 4.0, grams = 500.0),
        )
        assertEquals("3 prints (2 finished, 1 failed), 9.5 h of printing, 430 g of filament.", weeklySummary(prints, emptyList(), now - 7 * 24 * hour, now))
    }

    @Test
    fun allFinishedSaysSoOnce() {
        assertEquals("1 print, 45 min of printing, 2.0 kg of filament.", weeklySummary(listOf(print("a", 1, 0.75, grams = 2000.0)), emptyList(), now - 7 * 24 * hour, now))
    }

    @Test
    fun stoppedPrintsAreCounted() {
        val prints = listOf(print("a", 2, 1.0), print("b", 3, 0.5, PrintResult.UNKNOWN))
        assertEquals("2 prints (1 finished, 1 stopped), 1.5 h of printing.", weeklySummary(prints, emptyList(), now - 7 * 24 * hour, now))
    }

    @Test
    fun theWeekIsMondayToMonday() {
        val zone = java.time.ZoneId.of("Europe/Paris")
        // Monday 14 Dec 2026, 10:30: the week is Monday 7 Dec 00:00 to Monday 14 Dec 00:00.
        val (from, to) = previousWeek(java.time.ZonedDateTime.of(2026, 12, 14, 10, 30, 0, 0, zone))
        assertEquals(java.time.ZonedDateTime.of(2026, 12, 7, 0, 0, 0, 0, zone).toInstant().toEpochMilli(), from)
        assertEquals(java.time.ZonedDateTime.of(2026, 12, 14, 0, 0, 0, 0, zone).toInstant().toEpochMilli(), to)
        // Thursday the 17th still means the week before the 14th.
        assertEquals(from to to, previousWeek(java.time.ZonedDateTime.of(2026, 12, 17, 8, 0, 0, 0, zone)))
        assertEquals("midnight Monday is already the new week", from to to, previousWeek(java.time.ZonedDateTime.of(2026, 12, 14, 0, 0, 0, 0, zone)))
        assertEquals("2026-W51", weekKey(java.time.LocalDate.of(2026, 12, 14)))
        assertEquals("2026-W53", weekKey(java.time.LocalDate.of(2026, 12, 31)))
    }

    @Test
    fun aQuietWeekSaysNothing() {
        assertNull(weeklySummary(emptyList(), emptyList(), now - 7 * 24 * hour, now))
        assertNull("still running", weeklySummary(listOf(print("running", null, 2.0)), emptyList(), now - 7 * 24 * hour, now))
        assertNull("ended before the week", weeklySummary(listOf(print("old", 24 * 8, 2.0)), emptyList(), now - 7 * 24 * hour, now))
    }
}
