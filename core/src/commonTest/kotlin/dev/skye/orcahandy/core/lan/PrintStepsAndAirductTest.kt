package dev.skye.orcahandy.core.lan

import dev.skye.orcahandy.core.JsonValue
import dev.skye.orcahandy.core.PrintStep
import dev.skye.orcahandy.core.PrinterCommand
import dev.skye.orcahandy.core.PrinterId
import dev.skye.orcahandy.core.cloud.toCloudCommand
import dev.skye.orcahandy.core.StrictJsonParser
import dev.skye.orcahandy.core.render
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A print's steps before it prints and the air duct's modes, read from a P2S-like report. */
class PrintStepsAndAirductTest {
    private fun report(json: String) = BambuReport.read(StrictJsonParser.parse(json, 16) as JsonValue.Obj)

    @Test
    fun theStepsBeforeAPrintAreReadInOrder() {
        // Bed levelling and preheating done, vibration compensation under way, then the filament change.
        val r = report("""{"gcode_state":"PREPARE","stg":[1,2,3,4],"stg_cur":3,"device":{"airduct":{"modeCur":1,"subMode":-1,"modeList":[{"modeId":0},{"modeId":1},{"modeId":2}],"parts":[]}}}""")
        assertEquals(listOf(1, 2, 3, 4), r.stagePlan)
        assertEquals(3, r.stageNow)
        val steps = BambuReport.steps(r.stagePlan, r.stageNow)
        assertEquals(listOf("Auto bed levelling", "Heatbed preheating", "Vibration compensation", "Changing filament"), steps.map { it.name })
        assertEquals(listOf(PrintStep.State.DONE, PrintStep.State.DONE, PrintStep.State.NOW, PrintStep.State.NEXT), steps.map { it.state })
        // Printing (0) and nothing (-1, 255): no list.
        assertTrue(BambuReport.steps(listOf(1, 2), 0).isEmpty())
        assertTrue(BambuReport.steps(listOf(1, 2), 255).isEmpty())
        // A step outside the plan still shows, ahead of the plan.
        assertEquals("Changing filament", BambuReport.steps(listOf(1, 2), 4).first().name)
    }

    @Test
    fun theAirDuctsModesAndItsSwitch() {
        val r = report("""{"gcode_state":"IDLE","device":{"airduct":{"modeCur":0,"subMode":-1,"modeList":[{"modeId":0},{"modeId":1},{"modeId":2}],"parts":[]}}}""")
        // The exhaust mode is left out, as Bambu Studio does.
        assertEquals(listOf(0, 1), r.airductModes)
        assertEquals("""{"command":"set_airduct","modeId":1,"submode":-1}""", BambuReport.airductCommand(1).render())
        assertEquals(listOf(0, 1), (BambuReport.fanFields(r)["airduct_modes"] as JsonValue.Arr).items.map { (it as JsonValue.Num).literal.toInt() })
    }

    @Test
    fun theModeGoesThroughBambuCloudToo() {
        // plugin-host's set_airduct takes the mode id (the -17-airduct stage); the cloud path must carry it.
        val cloud = PrinterCommand.SetAirduct(PrinterId("p"), 1).toCloudCommand()
        assertEquals("set_airduct", cloud.type)
        assertEquals(1, cloud.mode)
    }
}
