package dev.skye.orcahandy.app

import dev.skye.orcahandy.core.ConnectionState
import dev.skye.orcahandy.core.PrinterId
import dev.skye.orcahandy.core.PrinterState
import dev.skye.orcahandy.core.PrinterStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PrinterWidgetTest {
    private fun status(state: PrinterState, connection: ConnectionState = ConnectionState.CONNECTED) = PrinterStatus(
        printerId = PrinterId("p"), connection = connection, state = state, jobName = "Benchy",
        progressPercent = 42, remainingSeconds = 4_800, observedAtEpochMs = 0,
    )

    @Test
    fun aRunningPrintShowsItsProgress() {
        val content = widgetContent("Workshop P2S", "p", status(PrinterState.PRINTING)) { "Done 14:05" }
        assertEquals("Benchy", content.title)
        assertEquals("Workshop P2S", content.status)
        assertEquals(42, content.percent)
        assertEquals("1 h 20 min left\nDone 14:05", content.time)
    }

    @Test
    fun idleOfflineAndNothing() {
        assertNull(widgetContent("Workshop P2S", "p", status(PrinterState.IDLE)) { null }.percent)
        assertEquals("Ready", widgetContent("Workshop P2S", "p", status(PrinterState.IDLE)) { null }.status)
        assertEquals("Offline", widgetContent("Workshop P2S", "p", status(PrinterState.IDLE, ConnectionState.DISCONNECTED)) { null }.status)
        assertEquals("Paused", widgetContent("Workshop P2S", "p", status(PrinterState.PAUSED)) { null }.time)
        assertEquals("No printer yet", widgetContent(null, null, null) { null }.status)
    }
}
