package dev.skye.orcahandy.app.media

import dev.skye.orcahandy.app.TimelapseMode
import dev.skye.orcahandy.app.media.TimelapsePlanner.Decision.CAPTURE
import dev.skye.orcahandy.app.media.TimelapsePlanner.Decision.FINISH
import dev.skye.orcahandy.app.media.TimelapsePlanner.Decision.WAIT
import dev.skye.orcahandy.core.PrinterState
import org.junit.Assert.assertEquals
import org.junit.Test

class TimelapsePlannerTest {
    @Test
    fun everyLayerTakesOnePicturePerNewLayer() {
        val plan = TimelapsePlanner()
        val mode = TimelapseMode.EVERY_LAYER
        assertEquals(WAIT, plan.next(mode, 30, PrinterState.PREPARING, layer = 0, nowMs = 0))
        assertEquals("the first printing report starts it", CAPTURE, plan.next(mode, 30, PrinterState.PRINTING, layer = 1, nowMs = 1_000))
        assertEquals(WAIT, plan.next(mode, 30, PrinterState.PRINTING, layer = 1, nowMs = 2_000))
        assertEquals(CAPTURE, plan.next(mode, 30, PrinterState.PRINTING, layer = 2, nowMs = 3_000))
        assertEquals("a report with no layer changes nothing", WAIT, plan.next(mode, 30, PrinterState.PRINTING, layer = null, nowMs = 4_000))
        assertEquals("a pause keeps it going", WAIT, plan.next(mode, 30, PrinterState.PAUSED, layer = 2, nowMs = 5_000))
        assertEquals(CAPTURE, plan.next(mode, 30, PrinterState.PRINTING, layer = 3, nowMs = 6_000))
        assertEquals(FINISH, plan.next(mode, 30, PrinterState.FINISHED, layer = 3, nowMs = 7_000))
        assertEquals("only once", WAIT, plan.next(mode, 30, PrinterState.FINISHED, layer = 3, nowMs = 8_000))
    }

    @Test
    fun everyIntervalTakesAPictureWhenTheTimeIsUp() {
        val plan = TimelapsePlanner()
        val mode = TimelapseMode.EVERY_INTERVAL
        assertEquals(CAPTURE, plan.next(mode, 10, PrinterState.PRINTING, layer = 1, nowMs = 0))
        assertEquals(WAIT, plan.next(mode, 10, PrinterState.PRINTING, layer = 5, nowMs = 9_999))
        assertEquals(CAPTURE, plan.next(mode, 10, PrinterState.PRINTING, layer = 5, nowMs = 10_000))
        assertEquals(FINISH, plan.next(mode, 10, PrinterState.FAILED, layer = 5, nowMs = 12_000))
    }

    @Test
    fun switchingItOffMidPrintFinishesWhatThereIs() {
        val plan = TimelapsePlanner()
        assertEquals(CAPTURE, plan.next(TimelapseMode.EVERY_LAYER, 30, PrinterState.PRINTING, layer = 1, nowMs = 0))
        assertEquals(FINISH, plan.next(TimelapseMode.OFF, 30, PrinterState.PRINTING, layer = 2, nowMs = 1_000))
        assertEquals(WAIT, plan.next(TimelapseMode.OFF, 30, PrinterState.PRINTING, layer = 3, nowMs = 2_000))
    }

    @Test
    fun offOrIdleDoesNothing() {
        val plan = TimelapsePlanner()
        assertEquals(WAIT, plan.next(TimelapseMode.OFF, 30, PrinterState.PRINTING, layer = 1, nowMs = 0))
        assertEquals(WAIT, plan.next(TimelapseMode.EVERY_LAYER, 30, PrinterState.IDLE, layer = 0, nowMs = 1_000))
        assertEquals("a print that ends before it started leaves nothing to finish", WAIT,
            plan.next(TimelapseMode.EVERY_LAYER, 30, PrinterState.FINISHED, layer = 0, nowMs = 2_000))
    }
}
