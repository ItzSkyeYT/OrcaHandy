package dev.skye.orcahandy.app.ui

import androidx.compose.ui.graphics.Color
import dev.skye.orcahandy.core.stats.PrintRecord
import dev.skye.orcahandy.core.stats.PrintSource
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StatsFormatTest {
    @Test
    fun durationsAndWeightsReadPlainly() {
        assertEquals("under a minute", duration(30))
        assertEquals("45 min", duration(45 * 60))
        assertEquals("3 h", duration(3 * 3600))
        assertEquals("3 h 25 min", duration(3 * 3600 + 25 * 60))
        assertEquals("–", grams(0.0))
        assertEquals("820 g", grams(820.4))
        assertEquals("1.4 kg", grams(1_420.0))
    }

    @Test
    fun bambusColoursBecomeColours() {
        assertEquals(Color(0xFF1A2B3C), filamentColor("1A2B3CFF"))
        assertEquals(Color(0xFF1A2B3C), filamentColor("#1A2B3C"))
        assertNull(filamentColor("nope"))
        assertNull(filamentColor(null))
    }

    @Test
    fun datesSayTodayAndYesterday() {
        val zone = ZoneId.of("Europe/Paris")
        val today = LocalDate.of(2026, 12, 7)
        fun at(day: Int, hour: Int) = ZonedDateTime.of(2026, 12, day, hour, 5, 0, 0, zone).toInstant().toEpochMilli()
        assertEquals("Today 14:05", whenText(at(7, 14), zone, today))
        assertEquals("Yesterday 09:05", whenText(at(6, 9), zone, today))
    }

    @Test
    fun aPrintsDetailsKeepTheClockOnOlderDays() {
        val zone = ZoneId.of("Europe/Paris")
        val today = LocalDate.of(2026, 12, 20)
        fun at(day: Int, hour: Int, minute: Int) = ZonedDateTime.of(2026, 12, day, hour, minute, 0, 0, zone).toInstant().toEpochMilli()
        assertEquals("Today 14:05", whenTextWithClock(at(20, 14, 5), zone, today))
        assertEquals("Yesterday 09:02", whenTextWithClock(at(19, 9, 2), zone, today))
        // The month's name follows the phone's language: only the day and the clock are checked.
        val older = whenTextWithClock(at(18, 12, 26), zone, today)
        assertTrue(older, older.startsWith("18 ") && older.endsWith(", 12:26"))
    }

    @Test
    fun periodsKeepRecentPrints() {
        val now = 100L * 86_400_000L
        val old = PrintRecord("a", PrintSource.THIS_PHONE, "p", null, "Old", now - 40L * 86_400_000L)
        val recent = PrintRecord("b", PrintSource.THIS_PHONE, "p", null, "New", now - 2L * 86_400_000L)
        assertEquals(listOf("New"), listOf(old, recent).within(StatsPeriod.MONTH, now).map { it.jobName })
        assertEquals(2, listOf(old, recent).within(StatsPeriod.ALL, now).size)
    }
}
