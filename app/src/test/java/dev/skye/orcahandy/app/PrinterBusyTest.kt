package dev.skye.orcahandy.app

import dev.skye.orcahandy.core.ConnectionState
import dev.skye.orcahandy.core.PrinterId
import dev.skye.orcahandy.core.PrinterState
import dev.skye.orcahandy.core.PrinterStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrinterBusyTest {
    private val start = 1_000_000L

    private fun status(state: PrinterState, at: Long, connection: ConnectionState = ConnectionState.CONNECTED) =
        PrinterStatus(PrinterId("p1"), connection, state, observedAtEpochMs = at)

    @Test
    fun printingIsBusyAndIdleIsNot() {
        assertEquals(true, printerBusy(status(PrinterState.PRINTING, start + 5_000), true, start + 6_000, start))
        assertEquals(false, printerBusy(status(PrinterState.IDLE, start + 5_000), true, start + 6_000, start))
    }

    @Test
    fun beforeTheFirstReportItIsNotKnownForAMinute() {
        // Right after a restart, a movement alert came during a print.
        assertEquals(null, printerBusy(null, true, start + 2_000, start))
        assertEquals(null, printerBusy(status(PrinterState.PRINTING, start - 10 * 60_000), true, start + 2_000, start))
        // A first report without the print's state yet says nothing either.
        assertEquals(null, printerBusy(status(PrinterState.UNKNOWN, start + 1_000), true, start + 2_000, start))
        // Still no report after a minute (the printer is off): idle, so alerts aren't silenced for good.
        assertEquals(false, printerBusy(null, true, start + 61_000, start))
        assertEquals(false, printerBusy(status(PrinterState.PRINTING, start - 10 * 60_000), true, start + 61_000, start))
    }

    @Test
    fun aCamWithoutAPrinterIsNeverBusy() {
        assertEquals(false, printerBusy(null, false, start + 1_000, start))
    }

    @Test
    fun theLightSwitchingIsNoMovement() {
        // The Cam's alert as the printer's light came on. Its report reaches the phone a moment after.
        val switched = 1_000_000L
        assertTrue(motionExplainedByLight(switched, switched - 3_000)) // the Cam was quicker than the report
        assertTrue(motionExplainedByLight(switched, switched + 10_000)) // the Cam's exposure settling
        assertFalse(motionExplainedByLight(switched, switched + 60_000)) // someone walking up a minute later
        assertFalse(motionExplainedByLight(switched, switched - 20_000))
        assertFalse(motionExplainedByLight(null, switched))
    }
}
