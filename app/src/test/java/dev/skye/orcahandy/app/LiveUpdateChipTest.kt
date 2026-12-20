package dev.skye.orcahandy.app

import dev.skye.orcahandy.core.PrinterState
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LiveUpdateChipTest {
    private val paris = ZoneId.of("Europe/Paris")
    private val noon = java.time.ZonedDateTime.of(2026, 12, 10, 12, 0, 0, 0, paris).toInstant().toEpochMilli()

    @Test
    fun theChipShowsWhatWasChosen() {
        assertEquals("42%", chipText(ChipText.PERCENT, PrinterState.PRINTING, 42, 4_800, noon, paris))
        assertEquals("1h20", chipText(ChipText.TIME_LEFT, PrinterState.PRINTING, 42, 4_800, noon, paris))
        assertEquals("13:20", chipText(ChipText.FINISH_TIME, PrinterState.PRINTING, 42, 4_800, noon, paris))
        assertEquals("1:20PM", chipText(ChipText.FINISH_TIME, PrinterState.PRINTING, 42, 4_800, noon, paris, use24Hour = false))
    }

    @Test
    fun pausedUnknownAndShort() {
        assertEquals("Paused", chipText(ChipText.TIME_LEFT, PrinterState.PAUSED, 42, 4_800, noon, paris))
        assertEquals("no time: the percentage", "42%", chipText(ChipText.TIME_LEFT, PrinterState.PRINTING, 42, null, noon, paris))
        assertNull(chipText(ChipText.PERCENT, PrinterState.PREPARING, null, null, noon, paris))
        assertEquals("35m", shortDuration(35 * 60))
        assertEquals("1m", shortDuration(5))
    }
}
