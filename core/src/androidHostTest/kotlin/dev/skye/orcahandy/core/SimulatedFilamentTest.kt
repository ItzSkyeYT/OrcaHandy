package dev.skye.orcahandy.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SimulatedFilamentTest {
    private val printer = PrinterId("demo-studio")

    @Test
    fun aDemoLoadGoesThroughThePrintersSteps() {
        val ams = SimulatedFilament.demo()
        val result = ams.apply(FilamentCommand.Load(printer, SlotRef(0, 1)), PrinterState.IDLE)
        assertTrue(result.accepted)
        assertEquals(FilamentChange(loading = true, target = SlotRef(0, 1), step = FilamentStep.HEATING), ams.status.change)
        val steps = mutableListOf(ams.status.change!!.step)
        repeat(10) {
            ams.advance(SimulatedFilament.STEP_SECONDS)
            ams.status.change?.let { steps += it.step }
        }
        assertEquals(listOf(FilamentStep.HEATING, FilamentStep.PUSHING, FilamentStep.PURGING, FilamentStep.CHECKING), steps)
        assertNull(ams.status.change)
        assertEquals(SlotRef(0, 1), ams.status.loaded)
    }

    @Test
    fun theDemoKeepsBambusRules() {
        val ams = SimulatedFilament.demo(loaded = SlotRef(0, 0))
        assertFalse(ams.apply(FilamentCommand.Load(printer, SlotRef(0, 1)), PrinterState.PRINTING).accepted)
        assertFalse(ams.apply(
            FilamentCommand.SetSlot(printer, SlotRef(0, 1), FilamentSetting("GFL99", "", "PLA", "FF0000FF", 190, 230)),
            PrinterState.IDLE,
        ).accepted, "a Bambu spool can't be retyped")
        assertTrue(ams.apply(FilamentCommand.Unload(printer), PrinterState.IDLE).accepted)
        repeat(5) { ams.advance(SimulatedFilament.STEP_SECONDS) }
        assertNull(ams.status.loaded)
    }

    @Test
    fun theDemoDries() {
        val ams = SimulatedFilament.demo()
        assertTrue(ams.apply(FilamentCommand.StartDrying(printer, 0, 55, 2, "PLA", 45), PrinterState.IDLE).accepted)
        assertEquals(120, ams.status.units.single().dryingMinutesLeft)
        ams.advance(30 * 60.0)
        assertEquals(90, ams.status.units.single().dryingMinutesLeft)
        assertTrue(ams.apply(FilamentCommand.StopDrying(printer, 0), PrinterState.IDLE).accepted)
        assertFalse(ams.status.units.single().isDrying)
    }

    @Test
    fun theDemoPrinterReportsItsAmsOverTheProtocol() {
        val runner = ManualRunner()
        val adapter = SimulatedPrinterAdapter({ 0L }, 1, runner)
        val gateway = BridgePrinterGateway(adapter)
        val statuses = mutableListOf<PrinterStatus>()
        gateway.observe { if (it is GatewayEvent.StatusChanged) statuses += it.status }
        gateway.start()
        runner.runAll()
        val studio = statuses.last { it.printerId.value == "demo-studio" }
        assertEquals(4, studio.filament!!.units.single().slots.size)
        assertEquals(SlotRef(0, 1), statuses.last { it.printerId.value == "demo-workshop" }.filament!!.loaded)
        gateway.close()
    }

    private class ManualRunner : SimulatedPrinterAdapter.Runner {
        private val tasks = ArrayDeque<() -> Unit>()
        override fun execute(task: () -> Unit) {
            tasks += task
        }
        override fun every(periodMs: Long, task: () -> Unit) = Unit
        override fun shutdown() = Unit
        fun runAll() {
            while (tasks.isNotEmpty()) tasks.removeFirst()()
        }
    }
}
