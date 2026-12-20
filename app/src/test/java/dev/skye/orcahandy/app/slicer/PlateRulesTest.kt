package dev.skye.orcahandy.app.slicer

import dev.skye.orcahandy.core.slicer.SlicerProfiles
import dev.skye.orcahandy.core.slicer.scene.BedShape
import dev.skye.orcahandy.core.slicer.scene.Plate
import dev.skye.orcahandy.core.slicer.scene.PlateObject
import dev.skye.orcahandy.core.slicer.scene.Shape
import dev.skye.orcahandy.core.slicer.scene.Vec2
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The plate's rules read from the presets the app ships (src/main/assets/slicer/profiles): a P2S, "0.20mm Standard
 * @BBL P2S" (prime_tower_width 35, brim 3, no wall type set: Orca's rib), Bambu PLA Basic (prime volume 30 mm³).
 */
class PlateRulesTest {
    private val profiles = File("src/main/assets/slicer/profiles")
    private val machine = SlicerProfiles.parse(File(profiles, "index.json").readText()).machines.first()
    private val rules = PlateRules(profiles)
    private val bed = BedShape.rectangle(256f, 256f, 256f)
    private val block = Shape.BLOCK.mesh(20f)
    private val pla = "Bambu PLA Basic @BBL P2S"

    private fun state(overrides: Map<String, String> = emptyMap()) = SlicerState(
        machine = machine,
        processName = "0.20mm Standard @BBL P2S",
        defaults = mapOf("print_sequence" to "by layer", "enable_support" to "0", "support_type" to "tree(auto)"),
        overrides = overrides,
        filaments = listOf(FilamentChoice(pla, "#FFFFFF", "A1"), FilamentChoice(pla, "#000000", "A2")),
    )

    private fun plate(vararg at: Pair<Vec2, Int>) =
        Plate(objects = at.mapIndexed { i, (p, e) -> PlateObject(i + 1L, "Block ${i + 1}", "block", p, extruder = e) })

    private fun tower(plate: Plate, overrides: Map<String, String> = emptyMap()) = rules.tower(plate, { block }, state(overrides), machine, bed)

    @Test
    fun twoColoursOfPlaBasicOnAP2s() {
        val t = tower(plate(Vec2(60f, 60f) to 1, Vec2(110f, 60f) to 2))
        assertNotNull(t)
        // Purges of 30 mm³: 8 mm deep at the preset's 35 mm, squared to 17 (16.25 deep), 22.66 mm with the ribs.
        assertEquals(22.657f, t!!.footprint.width, 0.01f)
        assertEquals(22.657f, t.footprint.depth, 0.01f)
        assertEquals(20f, t.footprint.height, 0.01f)
        assertEquals(3.428f, t.footprint.brim, 0.01f)
        // Orca's place for a new plate's tower.
        assertEquals(165f, t.position.x, 0.01f)
        assertEquals(214.915f, t.position.y, 0.05f)
        assertEquals(listOf(1, 2), t.extruders)
        assertTrue(t.overlapping.isEmpty())
    }

    @Test
    fun oneColourHasNoTowerAndNeitherHasOneObjectAtATime() {
        assertNull(tower(plate(Vec2(60f, 60f) to 1, Vec2(110f, 60f) to 1)))
        // Two objects printed one after the other change filament between them: Orca prints no tower then.
        assertNull(tower(plate(Vec2(60f, 60f) to 1, Vec2(110f, 60f) to 2), mapOf("print_sequence" to "by object")))
        // An object that isn't printed doesn't count.
        val p = plate(Vec2(60f, 60f) to 1, Vec2(110f, 60f) to 2)
        assertNull(tower(p.copy(objects = p.objects.map { if (it.extruder == 2) it.copy(printable = false) else it })))
    }

    @Test
    fun theWidthIsTheSettingInForce() {
        // A designer's (or the owner's) prime_tower_width and wall: a 50 mm rectangle, as deep as a 20 mm tall plate needs.
        val t = tower(plate(Vec2(60f, 60f) to 1, Vec2(110f, 60f) to 2), mapOf("prime_tower_width" to "50", "wipe_tower_wall_type" to "rectangle"))!!
        assertEquals(50f, t.footprint.width, 0.001f)
        assertEquals(5f + 15f / 95f * 15f + 0.5f, t.footprint.depth, 0.01f)
    }

    @Test
    fun aTowerDraggedOntoAnObjectIsSaid() {
        val p = plate(Vec2(60f, 60f) to 1, Vec2(170f, 220f) to 2).copy(wipeTower = Vec2(165f, 214f))
        assertEquals(listOf("Block 2"), tower(p)!!.overlapping)
    }

    @Test
    fun thePrintHeadsRoom() {
        val print = rules.arrangePrint(state(mapOf("print_sequence" to "by object")), machine)
        assertTrue(print.byObject)
        assertEquals(72f, print.clearanceRadius, 0f)
        assertEquals(32.5f, print.heightToRod, 0f)
        assertEquals(141.5f, print.heightToLid, 0f)
        assertEquals(4.2f, print.nozzleHeight, 0.001f)
        // The P2S presets have no skirt.
        assertEquals(0f, print.skirtDistance, 0f)
        assertTrue(rules.excludedAreas(machine).isEmpty())
    }
}
