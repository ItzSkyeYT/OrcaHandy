package dev.skye.orcahandy.core.slicer

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A model from MakerWorld beside other things on the plates (taken beside another plate's part, it printed with the
 * owner's settings, not its designer's): the designer's settings go on its own objects.
 */
class DesignerOnObjectsTest {
    private val standardName = "0.20mm Standard @BBL P2S"

    /** A bit of the bundled 0.20mm Standard, with settings of both kinds and a preset's own fields. */
    private val standard = mapOf(
        "name" to standardName, "inherits" to "fdm_process_single_0.20", "layer_height" to "0.2", "wall_loops" to "2",
        "sparse_infill_density" to "15%", "enable_prime_tower" to "1", "print_sequence" to "by layer", "brim_type" to "auto_brim",
    )
    private val fine = standard + mapOf("name" to "0.16mm Standard @BBL P2S", "layer_height" to "0.16")

    private fun mine(changes: Map<String, String> = emptyMap(), preset: Map<String, String> = standard): (String) -> String? =
        { key -> changes[key] ?: preset[key] }

    @Test
    fun designersChangesGoOnItsObjects() {
        val plan = DesignerPlan(standardName, mapOf("wall_loops" to "3", "sparse_infill_density" to "40%"))
        val on = DesignerSettings.onObjects(plan, standard, standardName, emptyMap(), mine())
        assertEquals(mapOf("wall_loops" to "3", "sparse_infill_density" to "40%"), on.settings)
        assertTrue(on.plateOnly.isEmpty())
    }

    @Test
    fun aWholePlatesSettingStaysTheProjectsAndIsNamed() {
        val plan = DesignerPlan(standardName, mapOf("enable_prime_tower" to "0", "print_sequence" to "by object", "wall_loops" to "3"))
        val on = DesignerSettings.onObjects(plan, standard, standardName, emptyMap(), mine())
        assertEquals(mapOf("wall_loops" to "3"), on.settings)
        assertEquals(listOf("enable_prime_tower", "print_sequence"), on.plateOnly)
    }

    @Test
    fun ourChangeTheDesignerDidNotMakeIsTheirsOnTheirObjects() {
        // 30 % for the whole project; the designer's file kept the preset's 15 %.
        val on = DesignerSettings.onObjects(DesignerPlan(standardName, emptyMap()), standard, standardName, mapOf("sparse_infill_density" to "30%"),
            mine(mapOf("sparse_infill_density" to "30%")))
        assertEquals(mapOf("sparse_infill_density" to "15%"), on.settings)
    }

    @Test
    fun theirPresetBringsItsOwnLayerHeight() {
        val on = DesignerSettings.onObjects(DesignerPlan("0.16mm Standard @BBL P2S", emptyMap()), fine, standardName, emptyMap(), mine())
        assertEquals(mapOf("layer_height" to "0.16"), on.settings)
        // A preset's own fields (its name, what it inherits) are no settings, and nothing the designer changed is left out.
        assertTrue(on.plateOnly.isEmpty())
    }

    @Test
    fun theSameValueWrittenAnotherWayIsNoChange() {
        val on = DesignerSettings.onObjects(DesignerPlan(standardName, mapOf("sparse_infill_density" to "15 %", "layer_height" to "0.20")), standard,
            standardName, emptyMap(), mine())
        assertTrue(on.settings.isEmpty())
        assertTrue(on.plateOnly.isEmpty())
    }

    @Test
    fun theEnginesObjectSettingsAreTheOnesTold() {
        // The engine refuses any other on an object ("is not a setting an object can have of its own").
        assertTrue("sparse_infill_density" in ObjectSettings.keys && "wall_loops" in ObjectSettings.keys && "layer_height" in ObjectSettings.keys)
        assertTrue("enable_prime_tower" !in ObjectSettings.keys && "print_sequence" !in ObjectSettings.keys && "skirt_loops" !in ObjectSettings.keys)
    }
}
