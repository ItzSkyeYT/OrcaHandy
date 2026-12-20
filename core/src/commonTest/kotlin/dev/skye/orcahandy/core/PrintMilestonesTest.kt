package dev.skye.orcahandy.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PrintMilestonesTest {
    private fun status(state: PrinterState, printer: String = "p") = PrinterStatus(
        printerId = PrinterId(printer),
        connection = ConnectionState.CONNECTED,
        state = state,
        observedAtEpochMs = 0,
    )

    @Test
    fun finishingOrFailingAnActivePrintIsAMilestone() {
        assertEquals(PrintMilestone.FINISHED, printMilestone(status(PrinterState.PRINTING), status(PrinterState.FINISHED)))
        assertEquals(PrintMilestone.FAILED, printMilestone(status(PrinterState.PRINTING), status(PrinterState.FAILED)))
        assertEquals(PrintMilestone.FAILED, printMilestone(status(PrinterState.PAUSED), status(PrinterState.FAILED)))
        assertEquals(PrintMilestone.FINISHED, printMilestone(status(PrinterState.PREPARING), status(PrinterState.FINISHED)))
    }

    @Test
    fun nothingElseIsAMilestone() {
        assertNull(printMilestone(null, status(PrinterState.FINISHED)), "first sighting of a finished printer")
        assertNull(printMilestone(status(PrinterState.FINISHED), status(PrinterState.FINISHED)), "already finished")
        assertNull(printMilestone(status(PrinterState.PRINTING), status(PrinterState.IDLE)), "user stop returns to idle")
        assertNull(printMilestone(status(PrinterState.PRINTING), status(PrinterState.PRINTING)), "still printing")
        assertNull(printMilestone(status(PrinterState.PRINTING, "a"), status(PrinterState.FINISHED, "b")), "different printer")
        assertNull(printMilestone(status(PrinterState.IDLE), status(PrinterState.FINISHED)), "idle to finished is not a print we watched")
    }
}
