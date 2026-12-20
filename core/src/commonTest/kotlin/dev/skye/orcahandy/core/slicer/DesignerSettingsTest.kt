package dev.skye.orcahandy.core.slicer

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The designer's settings. The projects are cut down from three MakerWorld projects (the
 * carabiner, the whippet, the maze box), their values as Bambu Studio 2.8 wrote them; the X1C and user-preset ones are made up.
 */
class DesignerSettingsTest {
    private fun preset(name: String, height: Double) = SlicerPreset(name, "process/$name.json", height)

    private val p2s = SlicerMachine(
        name = "Bambu Lab P2S 0.4 nozzle", file = "machine/Bambu Lab P2S 0.4 nozzle.json", printerModel = "Bambu Lab P2S",
        nozzleDiameter = "0.4", bedWidth = 256.0, bedDepth = 256.0, maxHeight = 256.0,
        processes = listOf(
            preset("0.08mm High Quality @BBL P2S", 0.08), preset("0.12mm High Quality @BBL P2S", 0.12),
            preset("0.16mm High Quality @BBL P2S", 0.16), preset("0.16mm Standard @BBL P2S", 0.16),
            preset("0.20mm High Quality @BBL P2S", 0.2), preset("0.20mm Standard @BBL P2S", 0.2), preset("0.24mm Standard @BBL P2S", 0.24),
        ),
        filaments = listOf(SlicerFilament("Bambu PLA Basic @BBL P2S", "filament/x.json", "OFoiVqVM", "GFA00", "PLA", "Bambu Lab", "")),
        defaultProcessName = "0.20mm Standard @BBL P2S", defaultFilamentName = "Bambu PLA Basic @BBL P2S",
    )

    /** The bundled 0.20mm Standard's own values, the ones these files changed (from the APK's preset). */
    private val standard = DesignerSettings.presetValues(
        """{"name": "0.20mm Standard @BBL P2S", "bottom_shell_layers": "3", "brim_type": "no_brim", "ironing_type": "no ironing",
            "seam_position": "aligned", "sparse_infill_density": "15%", "wall_loops": "2", "bridge_flow": "1", "enable_support": "0",
            "support_interface_top_layers": "2", "support_top_z_distance": "0.2", "tree_support_branch_diameter": "2",
            "bottom_surface_pattern": "monotonic", "elefant_foot_compensation": "0.15", "initial_layer_line_width": "0.5",
            "layer_height": "0.2", "outer_wall_speed": ["200", "500", "500"], "print_extruder_id": ["1", "1", "1"]}""",
    )
    private val presets: (SlicerPreset) -> Map<String, String> = { if (it.name == "0.20mm Standard @BBL P2S") standard else emptyMap() }

    private fun project(changed: String, values: String, printer: String = "Bambu Lab P2S", nozzle: String = "0.4", process: String = "0.20mm Standard @BBL P2S", layer: String = "0.2") =
        """{"print_settings_id": "$process", "printer_settings_id": "$printer $nozzle nozzle", "printer_model": "$printer",
            "nozzle_diameter": ["$nozzle"], "layer_height": "$layer",
            "different_settings_to_system": ["$changed", "", "", "", "", ""], $values "name": "project_settings", "from": "project"}"""

    private val carabiner = project(
        "bottom_shell_layers;brim_type;ironing_type;seam_position;sparse_infill_density;wall_loops",
        """"bottom_shell_layers": "6", "brim_type": "outer_only", "ironing_type": "topmost", "seam_position": "random",
           "sparse_infill_density": "40%", "wall_loops": "5", """,
    )

    @Test
    fun theCarabinerKeepsItsDesignersSixChanges() {
        val file = ProjectSettings.read(carabiner)!!
        assertEquals("0.20mm Standard @BBL P2S", file.processPreset)
        assertEquals("Bambu Lab P2S", file.printerModel)
        assertEquals("0.4", file.nozzle)
        assertEquals(0.2, file.layerHeight)
        val plan = DesignerSettings.plan(file, p2s, presets)
        assertEquals("0.20mm Standard @BBL P2S", plan.process)
        assertTrue(plan.samePrinter)
        assertEquals(
            mapOf(
                "bottom_shell_layers" to "6", "brim_type" to "outer_only", "ironing_type" to "topmost", "seam_position" to "random",
                "sparse_infill_density" to "40%", "wall_loops" to "5",
            ),
            plan.overrides,
        )
        assertEquals(emptyMap(), plan.leftOut)
    }

    @Test
    fun theWhippetsAndTheMazeBoxsToo() {
        val whippet = ProjectSettings.read(
            project(
                "bridge_angle;bridge_flow;brim_type;enable_support;support_interface_top_layers;support_top_z_distance;thick_bridges;tree_support_branch_diameter;wall_loops",
                """"bridge_angle": "45", "bridge_flow": "0.8", "brim_type": "brim_ears", "enable_support": "1", "support_interface_top_layers": "3",
                   "support_top_z_distance": "0.3", "thick_bridges": "1", "tree_support_branch_diameter": "4", "wall_loops": "4", """,
            ),
        )!!
        val plan = DesignerSettings.plan(whippet, p2s, presets)
        // bridge_angle and thick_bridges aren't in the P2S preset at all: still the designer's changes.
        assertEquals(9, plan.overrides.size)
        assertEquals("45", plan.overrides["bridge_angle"])
        assertEquals("brim_ears", plan.overrides["brim_type"])
        assertEquals("1", plan.overrides["enable_support"])

        val maze = ProjectSettings.read(
            project(
                "bottom_surface_pattern;elefant_foot_compensation;initial_layer_line_width",
                """"bottom_surface_pattern": "concentric", "elefant_foot_compensation": "0.2", "initial_layer_line_width": "0.55", """,
            ),
        )!!
        assertEquals(
            mapOf("bottom_surface_pattern" to "concentric", "elefant_foot_compensation" to "0.2", "initial_layer_line_width" to "0.55"),
            DesignerSettings.plan(maze, p2s, presets).overrides,
        )
    }

    @Test
    fun anotherPrintersProfileKeepsAllButWhatsTiedToThatPrinter() {
        val x1c = ProjectSettings.read(
            project(
                "initial_layer_line_width;layer_height;outer_wall_speed;sparse_infill_density;top_solid_infill_flow_ratio;wall_loops",
                """"initial_layer_line_width": "0.5", "outer_wall_speed": ["250"], "sparse_infill_density": "25%",
                   "top_solid_infill_flow_ratio": ["0.97"], "wall_loops": "3", """,
                printer = "Bambu Lab X1 Carbon", process = "0.20mm Standard @BBL X1C", layer = "0.16",
            ),
        )!!
        val plan = DesignerSettings.plan(x1c, p2s, presets)
        assertFalse(plan.samePrinter)
        // No X1C preset here: the P2S one of the same height and kind.
        assertEquals("0.20mm Standard @BBL P2S", plan.process)
        // The designer's own layer height still comes along (after the preset, which would drop it).
        assertEquals(mapOf("layer_height" to "0.16", "sparse_infill_density" to "25%", "wall_loops" to "3"), plan.overrides)
        assertEquals(DesignerSettings.OTHER_PRINTER, plan.leftOut["outer_wall_speed"])
        assertEquals(DesignerSettings.OTHER_PRINTER, plan.leftOut["initial_layer_line_width"])
        // A value per kind of hotend belongs to that printer's hotends.
        assertEquals(DesignerSettings.OTHER_PRINTER, plan.leftOut["top_solid_infill_flow_ratio"])
    }

    @Test
    fun theSamePrinterTakesItsSpeedsAsLists() {
        val fast = ProjectSettings.read(project("outer_wall_speed", """"outer_wall_speed": ["300", "500", "500"], """))!!
        assertTrue("outer_wall_speed" in fast.lists)
        assertEquals(mapOf("outer_wall_speed" to "300,500,500"), DesignerSettings.plan(fast, p2s, presets).overrides)
        // A 0.6 nozzle's profile on the 0.4: a different hotend, so not its speeds.
        val wide = ProjectSettings.read(project("outer_wall_speed", """"outer_wall_speed": ["300", "500", "500"], """, nozzle = "0.6"))!!
        assertTrue(DesignerSettings.plan(wide, p2s, presets).overrides.isEmpty())
    }

    @Test
    fun neverScriptsFilamentsOrWhatOrcaDoesntHave() {
        val file = ProjectSettings.read(
            project(
                "post_process;filename_format;wall_filament;sparse_infill_filament;support_filament;timelapse_type;print_extruder_id;some_bambu_only_key;wall_loops;sparse_infill_density",
                """"post_process": "rm -rf /", "filename_format": "x.gcode", "wall_filament": "2", "sparse_infill_filament": "3",
                   "support_filament": "2", "timelapse_type": "1", "print_extruder_id": ["2"], "some_bambu_only_key": "1", "wall_loops": "2",
                   "sparse_infill_density": "15 %", """,
            ),
        )!!
        val plan = DesignerSettings.plan(file, p2s, presets)
        assertEquals(emptyMap(), plan.overrides)
        assertEquals(DesignerSettings.NEVER, plan.leftOut["post_process"])
        assertEquals(DesignerSettings.NEVER, plan.leftOut["filename_format"])
        assertEquals(DesignerSettings.NEVER, plan.leftOut["support_filament"])
        assertEquals(DesignerSettings.NEVER, plan.leftOut["timelapse_type"])
        assertEquals(DesignerSettings.NOT_A_PROCESS_SETTING, plan.leftOut["some_bambu_only_key"])
        // Changed in its own file, but what the preset here has anyway: no change here.
        assertEquals(DesignerSettings.SAME_AS_PRESET, plan.leftOut["wall_loops"])
        assertEquals(DesignerSettings.SAME_AS_PRESET, plan.leftOut["sparse_infill_density"])
    }

    @Test
    fun theNearestPresetByLayerHeightAndKind() {
        fun from(process: String, layer: String = "0.2") =
            DesignerSettings.presetFor(ProjectSettings.read("""{"print_settings_id": "$process", "layer_height": "$layer"}""")!!, p2s).name
        assertEquals("0.16mm High Quality @BBL P2S", from("0.16mm High Quality @BBL X1C"))
        assertEquals("0.16mm Standard @BBL P2S", from("0.16mm Standard @BBL A1"))
        assertEquals("0.20mm Standard @BBL P2S", from("0.20mm Strength @BBL X1C"))
        assertEquals("0.24mm Standard @BBL P2S", from("0.28mm Extra Draft @BBL X1C"))
        assertEquals("0.08mm High Quality @BBL P2S", from("0.06mm Fine @BBL X1C"))
        // A name without a height: the file's layer height.
        assertEquals("0.12mm High Quality @BBL P2S", from("My favourite", layer = "0.12"))
        // A user preset counts from the system one it inherits.
        val user = ProjectSettings.read(
            """{"print_settings_id": "0.20mm Standard @BBL P2S - mine", "inherits_group": ["0.16mm Standard @BBL P2S", "", ""], "layer_height": "0.2"}""",
        )!!
        assertEquals("0.16mm Standard @BBL P2S", DesignerSettings.presetFor(user, p2s).name)
    }

    @Test
    fun notAProjectFile() {
        assertNull(ProjectSettings.read("not json"))
        assertNull(ProjectSettings.read("[1, 2]"))
        val bare = ProjectSettings.read("{}")!!
        assertEquals(emptyList(), bare.changed)
        // Nothing to go by: the default preset, no changes.
        val plan = DesignerSettings.plan(bare, p2s) { emptyMap() }
        assertEquals("0.20mm Standard @BBL P2S", plan.process)
        assertTrue(plan.overrides.isEmpty())
        assertFalse(plan.samePrinter)
    }

    @Test
    fun valuesThatAreTheSame() {
        assertTrue(DesignerSettings.sameValue("15%", "15 %"))
        assertTrue(DesignerSettings.sameValue("0.2", "0.20"))
        assertTrue(DesignerSettings.sameValue("1,1,1", "1, 1, 1"))
        assertFalse(DesignerSettings.sameValue("15%", "15"))
        assertFalse(DesignerSettings.sameValue("200,500", "200,500,500"))
        assertFalse(DesignerSettings.sameValue("aligned", "random"))
        // A preset's list, as the engine takes it.
        assertEquals("200,500,500", standard["outer_wall_speed"])
    }

    @Test
    fun theSettingTheEngineRefused() {
        assertEquals("bridge_angle", DesignerSettings.refused("Could not use bridge_angle = x: invalid value"))
        assertNull(DesignerSettings.refused("Plate 1 has nothing to print"))
        assertTrue("wall_loops" in DesignerSettings.PROCESS_KEYS)
        assertFalse("nozzle_diameter" in DesignerSettings.PROCESS_KEYS)
    }
}
