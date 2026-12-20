package dev.skye.orcahandy.core.lan

import dev.skye.orcahandy.core.Axis
import dev.skye.orcahandy.core.JsonValue
import dev.skye.orcahandy.core.StrictJsonParser
import dev.skye.orcahandy.core.render
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BambuMotionTest {
    private fun fields(json: String) = (StrictJsonParser.parse(json, 16) as JsonValue.Obj).fields

    @Test
    fun theP2sFunFlagsSayItHasItsOwnMoveAndHomeCommands() {
        // The P2S's real flags (C3): bits 32 and 38 set.
        val p2s = BambuMotion.support(fields("""{"fun":"64039FD1B3FF9CB7"}"""))
        assertTrue(p2s.printerMoves)
        assertTrue(p2s.printerHoming)
        val old = BambuMotion.support(fields("""{"fun":"193FF9CB7"}"""))
        assertFalse(old.printerMoves)
        assertTrue(old.printerHoming)
        assertEquals(BambuMotion.Support(), BambuMotion.support(fields("""{"fun":"not hex"}""")))
        assertEquals(BambuMotion.Support(), BambuMotion.support(fields("""{}""")))
    }

    @Test
    fun theNewReportFormatTakesTheExtrusionCommandForTheWorkingExtruder() {
        val np = BambuMotion.support(fields("""{"cfg":"1","fun":"0","aux":"0","stat":"0","device":{"extruder":{"state":16}}}"""))
        assertTrue(np.extrusionCommand)
        assertEquals(1, np.extruder)
        assertFalse(BambuMotion.support(fields("""{"fun":"0","aux":"0","stat":"0"}""")).extrusionCommand)
        assertEquals(0, BambuMotion.support(fields("""{"device":{"extruder":{"state":240}}}""")).extruder, "15 means none: the first")
    }

    @Test
    fun homeFlagBitsZeroToTwoAreTheHomedAxes() {
        assertEquals(setOf(Axis.X, Axis.Y, Axis.Z), BambuMotion.homedAxes(JsonValue.Num("7")))
        assertEquals(setOf(Axis.Y, Axis.Z), BambuMotion.homedAxes(JsonValue.Num("6")))
        assertEquals(emptySet<Axis>(), BambuMotion.homedAxes(JsonValue.Num("328")), "other bits only: nothing homed")
        // A negative (bit 31 set) flag still reads its low bits.
        assertEquals(setOf(Axis.X, Axis.Y, Axis.Z), BambuMotion.homedAxes(JsonValue.Num("-1063209")))
        assertNull(BambuMotion.homedAxes(JsonValue.Num("0")), "zero says nothing")
        assertNull(BambuMotion.homedAxes(null))
    }

    @Test
    fun movesAreTheFirmwaresOwnCommandWhereItHasOne() {
        val support = BambuMotion.Support(printerMoves = true)
        assertEquals("""{"command":"xyz_ctrl","axis":"X","dir":1,"mode":1}""", BambuMotion.moveBody(Axis.X, 10, support).render())
        assertEquals("""{"command":"xyz_ctrl","axis":"Z","dir":-1,"mode":0}""", BambuMotion.moveBody(Axis.Z, -1, support).render())
    }

    @Test
    fun otherwiseStudiosRelativeGcodeWithSoftLimits() {
        assertEquals("M211 S \nM211 X1 Y1 Z1\nM1002 push_ref_mode\nG91 \nG1 Y-10.0 F3000\nM1002 pop_ref_mode\nM211 R\n", gcode(BambuMotion.moveBody(Axis.Y, -10, BambuMotion.Support())))
        assertEquals("M211 S \nM211 X1 Y1 Z1\nM1002 push_ref_mode\nG91 \nG1 Z1.0 F900\nM1002 pop_ref_mode\nM211 R\n", gcode(BambuMotion.moveBody(Axis.Z, 1, BambuMotion.Support())))
    }

    @Test
    fun aMoveOfAnyOtherLengthIsNeverBuilt() {
        kotlin.test.assertFailsWith<IllegalArgumentException> { BambuMotion.moveBody(Axis.X, 50, BambuMotion.Support()) }
    }

    @Test
    fun homingAndTheExtruder() {
        assertEquals("""{"command":"back_to_center"}""", BambuMotion.homeBody(BambuMotion.Support(printerHoming = true), paused = false).render())
        assertEquals("G28 \n", gcode(BambuMotion.homeBody(BambuMotion.Support(), paused = false)))
        assertEquals("G28 X\n", gcode(BambuMotion.homeBody(BambuMotion.Support(), paused = true)), "only X while paused, as Studio does")
        assertEquals("""{"command":"set_extrusion_length","extruder_index":0,"length":-10}""", BambuMotion.extrudeBody(-10, BambuMotion.Support(extrusionCommand = true)).render())
        assertEquals("M83 \nG0 E10.0 F900\n", gcode(BambuMotion.extrudeBody(10, BambuMotion.Support())))
    }

    @Test
    fun bedSlingersFlipYAndZ() {
        assertTrue(BambuMotion.isBedSlinger("03900A000000000"))
        assertTrue(BambuMotion.isBedSlinger("03000A000000000"))
        assertFalse(BambuMotion.isBedSlinger("22E00TEST000001"))
        assertTrue(BambuMotion.isBedSlinger(null, "Bambu Lab A1 mini"))
        assertFalse(BambuMotion.isBedSlinger(null, "Bambu Lab P2S"))
        assertFalse(BambuMotion.isBedSlinger(null, null))
        assertEquals(-10, BambuMotion.printerMillimetres(Axis.Z, 10, bedSlinger = true))
        assertEquals(-1, BambuMotion.printerMillimetres(Axis.Y, 1, bedSlinger = true))
        assertEquals(10, BambuMotion.printerMillimetres(Axis.X, 10, bedSlinger = true))
        assertEquals(10, BambuMotion.printerMillimetres(Axis.Z, 10, bedSlinger = false))
    }

    private fun gcode(body: JsonValue.Obj): String {
        assertEquals(JsonValue.Str("gcode_line"), body.fields["command"])
        return (body.fields["param"] as JsonValue.Str).value
    }
}
