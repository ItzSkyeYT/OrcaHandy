package dev.skye.orcahandy.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PrintHeadsUpsTest {
    private fun status(
        state: PrinterState,
        layer: Int? = null,
        remaining: Long? = null,
        bed: Double? = null,
        job: String? = "Benchy",
        printer: String = "p",
    ) = PrinterStatus(
        printerId = PrinterId(printer),
        connection = ConnectionState.CONNECTED,
        state = state,
        jobName = job,
        layer = layer,
        remainingSeconds = remaining,
        bedCelsius = bed,
        observedAtEpochMs = 0,
    )

    @Test
    fun pausingARunningPrint() {
        assertEquals(setOf(PrintHeadsUp.PAUSED), printHeadsUps(status(PrinterState.PRINTING), status(PrinterState.PAUSED)))
        assertEquals(setOf(PrintHeadsUp.PAUSED), printHeadsUps(status(PrinterState.PREPARING), status(PrinterState.PAUSED)))
        assertEquals(emptySet<PrintHeadsUp>(), printHeadsUps(status(PrinterState.PAUSED), status(PrinterState.PAUSED)), "already paused")
        assertEquals(emptySet<PrintHeadsUp>(), printHeadsUps(null, status(PrinterState.PAUSED)), "first sighting")
    }

    @Test
    fun firstLayerOnlyWhenSeenEnding() {
        assertEquals(setOf(PrintHeadsUp.FIRST_LAYER), printHeadsUps(status(PrinterState.PRINTING, layer = 1), status(PrinterState.PRINTING, layer = 2)))
        assertEquals(setOf(PrintHeadsUp.FIRST_LAYER), printHeadsUps(status(PrinterState.PRINTING, layer = 1), status(PrinterState.PRINTING, layer = 3)), "jumped past between reports")
        assertEquals(setOf(PrintHeadsUp.FIRST_LAYER), printHeadsUps(status(PrinterState.PRINTING, layer = 0), status(PrinterState.PRINTING, layer = 2)), "layer 1 never reported")
        assertEquals(emptySet<PrintHeadsUp>(), printHeadsUps(status(PrinterState.PRINTING), status(PrinterState.PRINTING, layer = 2)), "layer unknown before")
        assertEquals(emptySet<PrintHeadsUp>(), printHeadsUps(status(PrinterState.PRINTING, layer = 40), status(PrinterState.PRINTING, layer = 41)), "opened at layer 40")
        assertEquals(emptySet<PrintHeadsUp>(), printHeadsUps(status(PrinterState.PRINTING, layer = 1), status(PrinterState.PRINTING, layer = 1)), "still layer 1")
        assertEquals(emptySet<PrintHeadsUp>(), printHeadsUps(status(PrinterState.PRINTING, layer = 1, job = "A"), status(PrinterState.PRINTING, layer = 2, job = "B")), "another job")
    }

    @Test
    fun almostDoneCrossesTheLimitOnce() {
        val before = status(PrinterState.PRINTING, remaining = 6 * 60)
        assertEquals(setOf(PrintHeadsUp.ALMOST_DONE), printHeadsUps(before, status(PrinterState.PRINTING, remaining = 5 * 60)))
        assertEquals(emptySet<PrintHeadsUp>(), printHeadsUps(status(PrinterState.PRINTING, remaining = 4 * 60), status(PrinterState.PRINTING, remaining = 3 * 60)), "already under")
        assertEquals(emptySet<PrintHeadsUp>(), printHeadsUps(before, status(PrinterState.PRINTING, remaining = 0)), "finished, not almost")
        assertEquals(setOf(PrintHeadsUp.ALMOST_DONE), printHeadsUps(status(PrinterState.PRINTING, remaining = 11 * 60), status(PrinterState.PRINTING, remaining = 9 * 60), almostDoneMinutes = 10), "10 minutes chosen")
        assertEquals(emptySet<PrintHeadsUp>(), printHeadsUps(status(PrinterState.PAUSED, remaining = 6 * 60), status(PrinterState.PRINTING, remaining = 4 * 60)), "a resume isn't a crossing")
        assertEquals(emptySet<PrintHeadsUp>(), printHeadsUps(status(PrinterState.PRINTING), status(PrinterState.PRINTING, remaining = 60)), "unknown time")
    }

    @Test
    fun bedCooledOnceAfterAFinish() {
        val watch = BedCoolWatch()
        assertFalse(watch.update(PrintMilestone.FINISHED, status(PrinterState.FINISHED, bed = 60.0)))
        assertFalse(watch.update(null, status(PrinterState.FINISHED, bed = 45.0)))
        assertTrue(watch.update(null, status(PrinterState.FINISHED, bed = 34.5)))
        assertFalse(watch.update(null, status(PrinterState.FINISHED, bed = 30.0)), "only once")
    }

    @Test
    fun bedCooledNeedsAFinishAndForgetsANewPrint() {
        val watch = BedCoolWatch()
        assertFalse(watch.update(null, status(PrinterState.IDLE, bed = 25.0)), "never finished here")
        assertFalse(watch.update(PrintMilestone.FAILED, status(PrinterState.FAILED, bed = 25.0)), "failed prints don't count")
        assertFalse(watch.update(PrintMilestone.FINISHED, status(PrinterState.FINISHED, bed = 60.0)))
        assertFalse(watch.update(null, status(PrinterState.PREPARING, bed = 30.0)), "a new print started")
        assertFalse(watch.update(null, status(PrinterState.IDLE, bed = 25.0)))
    }

    @Test
    fun bedCooledForgetsAPrinterOutOfTouchOrHoursLater() {
        val watch = BedCoolWatch()
        assertFalse(watch.update(PrintMilestone.FINISHED, status(PrinterState.FINISHED, bed = 60.0)))
        assertFalse(watch.update(null, status(PrinterState.FINISHED, bed = 50.0).copy(connection = ConnectionState.DISCONNECTED)), "lost")
        assertFalse(watch.update(null, status(PrinterState.FINISHED, bed = 22.0)), "back, cold, but forgotten")

        val later = BedCoolWatch()
        assertFalse(later.update(PrintMilestone.FINISHED, status(PrinterState.FINISHED, bed = 60.0)))
        assertFalse(later.update(null, status(PrinterState.FINISHED, bed = 22.0).copy(observedAtEpochMs = 3 * 3600 * 1000L)), "three hours on")
    }

    @Test
    fun aBedAlreadyCoolAtTheFinishSaysNothing() {
        val watch = BedCoolWatch()
        assertFalse(watch.update(PrintMilestone.FINISHED, status(PrinterState.FINISHED, bed = 24.0)))
        assertFalse(watch.update(null, status(PrinterState.FINISHED, bed = 60.0)))
        assertFalse(watch.update(null, status(PrinterState.FINISHED, bed = 30.0)), "disarmed at the first cool report")
    }

    private fun withSpool(status: PrinterStatus, remain: Int?, slotId: Int = 1): PrinterStatus {
        val ref = SlotRef(0, slotId)
        val unit = AmsUnit(id = 0, kind = AmsKind.AMS, slots = listOf(FilamentSlot(SlotRef(0, 0), remainPercent = 80), FilamentSlot(SlotRef(0, 1), remainPercent = remain)))
        return status.copy(filament = FilamentStatus(units = listOf(unit), loaded = ref))
    }

    @Test
    fun aSpoolRunningLowIsNotAPrintMoment() {
        // Since 11 Dec the spool estimate says it (LowSpoolWatch), once per spool: never twice from here too.
        val printing = status(PrinterState.PRINTING)
        assertEquals(emptySet<PrintHeadsUp>(), printHeadsUps(withSpool(printing, 11), withSpool(printing, 10)))
    }

    @Test
    fun quietHoursCrossMidnight() {
        val night = QuietHours(22, 7)
        assertTrue(night.contains(22))
        assertTrue(night.contains(3))
        assertFalse(night.contains(7))
        assertFalse(night.contains(12))
        val early = QuietHours(0, 8)
        assertTrue(early.contains(0))
        assertFalse(early.contains(23))
        assertEquals(night, QuietHours.fromKey(night.key))
        assertEquals(null, QuietHours.fromKey("7-7"))
        assertEquals(null, QuietHours.fromKey("rubbish"))
        assertEquals("22:00 to 07:00", night.words)
    }

    @Test
    fun eachHeadsUpOncePerPrint() {
        val memory = HeadsUpMemory()
        val printing = status(PrinterState.PRINTING)
        assertEquals(setOf(PrintHeadsUp.ALMOST_DONE), memory.firstTimes(printing, setOf(PrintHeadsUp.ALMOST_DONE)))
        assertEquals(emptySet<PrintHeadsUp>(), memory.firstTimes(printing, setOf(PrintHeadsUp.ALMOST_DONE)), "the estimate bounced")
        assertEquals(setOf(PrintHeadsUp.PAUSED), memory.firstTimes(printing, setOf(PrintHeadsUp.PAUSED)), "pauses are news each time")
        assertEquals(setOf(PrintHeadsUp.PAUSED), memory.firstTimes(printing, setOf(PrintHeadsUp.PAUSED)))
        assertEquals(setOf(PrintHeadsUp.ALMOST_DONE), memory.firstTimes(printing.copy(jobName = "Other"), setOf(PrintHeadsUp.ALMOST_DONE)), "another job")
        memory.newPrint(printing.printerId)
        assertEquals(setOf(PrintHeadsUp.ALMOST_DONE), memory.firstTimes(printing.copy(jobName = "Other"), setOf(PrintHeadsUp.ALMOST_DONE)), "the same file again")
    }

    @Test
    fun aLowSpoolOncePerSlot() {
        val memory = HeadsUpMemory()
        val a2 = withSpool(status(PrinterState.PRINTING), 9, slotId = 1)
        val a1 = withSpool(status(PrinterState.PRINTING), 9, slotId = 0)
        assertEquals(setOf(PrintHeadsUp.LOW_SPOOL), memory.firstTimes(a2, setOf(PrintHeadsUp.LOW_SPOOL)))
        assertEquals(emptySet<PrintHeadsUp>(), memory.firstTimes(a2, setOf(PrintHeadsUp.LOW_SPOOL)))
        assertEquals(setOf(PrintHeadsUp.LOW_SPOOL), memory.firstTimes(a1, setOf(PrintHeadsUp.LOW_SPOOL)), "the next spool")
    }

    @Test
    fun keysRoundTrip() {
        PrintHeadsUp.entries.forEach { assertEquals(it, PrintHeadsUp.fromKey(it.key)) }
    }
}
