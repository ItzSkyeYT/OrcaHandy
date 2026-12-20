package dev.skye.orcahandy.core.stats

import kotlin.test.Test
import kotlin.test.assertEquals

class GcodeUsageTest {
    private val gcode = """
        ; HEADER_BLOCK_START
        ; total layer number: 3
        ; filament_density: 1.24,1.27
        ; filament_diameter: 1.75,1.75
        ; filament: 1,2
        ; HEADER_BLOCK_END
        G1 E5 F300 ; a purge line, in the first layer's share
        M83
        ; CHANGE_LAYER
        G1 X10 Y10 E10.5
        G1 E-0.8 ; retract
        G1 E0.8  ; and back
        ; CHANGE_LAYER
        G1 X20 E20
        M620 S1A
        T1
        M621 S1A
        G1 X30 E7
        ; CHANGE_LAYER
        G2 X40 Y40 I1 J1 E3 ; arcs extrude too
        T255
    """.trimIndent()

    @Test
    fun aCutOffGcodeIsNotComplete() {
        assertEquals(true, GcodeUsage.read(gcode.lineSequence()).complete)
        // The stream stopped in the second layer: fewer layers than the header says.
        val cut = gcode.lineSequence().takeWhile { !it.startsWith("G1 X30") }
        assertEquals(false, GcodeUsage.read(cut).complete)
        // No header: nothing to compare with.
        assertEquals(true, GcodeUsage.read(sequenceOf("; CHANGE_LAYER", "G1 E1")).complete)
    }

    @Test
    fun eachFilamentByLayer() {
        val usage = GcodeUsage.read(gcode.lineSequence())
        assertEquals(3, usage.layers)
        // Absolute E5 before M83, then 10.5 in layer 1; layer 2 adds 20 on filament 0 and 7 on filament 1; layer 3 adds 3 on 1.
        assertEquals(mapOf(0 to 15.5), usage.millimetresAfter(1))
        assertEquals(mapOf(0 to 35.5, 1 to 7.0), usage.millimetresAfter(2))
        assertEquals(mapOf(0 to 35.5, 1 to 10.0), usage.millimetresAfter(3))
        assertEquals(mapOf(0 to 35.5, 1 to 10.0), usage.millimetresAfter(99))
        assertEquals(emptyMap<Int, Double>(), usage.millimetresAfter(0))
        // 35.5 mm of 1.75 mm PLA at 1.24 g/cm³: about 0.106 g.
        assertEquals(0.1059, usage.gramsAfter(3).getValue(0), 0.0005)
    }
}
