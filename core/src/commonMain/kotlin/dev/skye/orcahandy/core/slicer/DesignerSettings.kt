package dev.skye.orcahandy.core.slicer

import dev.skye.orcahandy.core.JsonValue
import dev.skye.orcahandy.core.StrictJsonParser

/**
 * The settings a project file was saved with (`Metadata/project_settings.config` in a 3MF from Bambu Studio or OrcaSlicer):
 * the presets it started from, and the process settings its designer changed from them, with their values
 * ("The designer's settings", step 1).
 */
data class ProjectSettings(
    /** The system process preset the changes are counted from: "0.20mm Standard @BBL P2S". */
    val processPreset: String?,
    val printerPreset: String?,
    /** "Bambu Lab P2S". */
    val printerModel: String?,
    /** "0.4". */
    val nozzle: String?,
    val layerHeight: Double?,
    /** The process settings the designer changed (`different_settings_to_system`'s first part), in the file's order. */
    val changed: List<String>,
    /** Those settings' values, as OrcaSlicer's text ("40%", "outer_only"; a list's items joined with commas). */
    val values: Map<String, String>,
    /** Which of [values] were lists in the file: one value per kind of hotend, so they belong to that printer. */
    val lists: Set<String> = emptySet(),
) {
    companion object {
        /** Null when [text] isn't such a file; a file without changes reads with none. */
        fun read(text: String): ProjectSettings? {
            val all = runCatching { StrictJsonParser.parse(text, 16) as? JsonValue.Obj }.getOrNull()?.fields ?: return null
            fun first(value: JsonValue?): String? = when (value) {
                is JsonValue.Str -> value.value
                is JsonValue.Arr -> (value.items.firstOrNull() as? JsonValue.Str)?.value
                else -> null
            }?.trim()?.takeIf { it.isNotEmpty() }
            val changed = first(all["different_settings_to_system"])?.split(';')?.map { it.trim() }?.filter { it.isNotEmpty() }?.distinct().orEmpty()
            val values = HashMap<String, String>()
            val lists = HashSet<String>()
            for (key in changed) {
                when (val v = all[key]) {
                    is JsonValue.Str -> values[key] = v.value
                    is JsonValue.Arr -> {
                        val items = v.items.map { (it as? JsonValue.Str)?.value ?: return@map null }
                        if (items.isNotEmpty() && items.all { it != null }) {
                            values[key] = items.joinToString(",")
                            lists += key
                        }
                    }
                    else -> Unit
                }
            }
            val layer = first(all["layer_height"])?.toDoubleOrNull()
            // A user preset's changes are counted from the system preset it inherits (Bambu Studio's inherits_group).
            val process = first(all["inherits_group"]) ?: first(all["print_settings_id"])
            return ProjectSettings(
                processPreset = process, printerPreset = first(all["printer_settings_id"]), printerModel = first(all["printer_model"]),
                nozzle = first(all["nozzle_diameter"]), layerHeight = layer, changed = changed, values = values, lists = lists,
            )
        }
    }
}

/**
 * Opening a project in the Slicer with its designer's settings (§5.2 step 2): the bundled preset to start from, and the
 * designer's changes to put over it as the Slicer's own changes. [leftOut] says why each other changed setting isn't used.
 */
data class DesignerPlan(
    val process: String,
    val overrides: Map<String, String>,
    val leftOut: Map<String, String> = emptyMap(),
    /** The file was made for this printer and nozzle: its speeds and other printer-tied settings came along. */
    val samePrinter: Boolean = true,
)

/**
 * The designer's settings for one model beside other things on the plates: [settings] go on its own objects as Orca's
 * object settings; [plateOnly] are the designer's changes only a whole plate can have, which stay the project's.
 */
data class DesignerOnObjects(val settings: Map<String, String>, val plateOnly: List<String>)

object DesignerSettings {
    /** Why a designer's setting isn't used. */
    const val NOT_A_PROCESS_SETTING = "not one of OrcaSlicer's process settings"
    const val NEVER = "never taken from a file"
    const val OTHER_PRINTER = "tied to the printer it was made for"
    const val SAME_AS_PRESET = "the preset's own value already"

    /**
     * [project] on [machine]: the preset of the same name when it's bundled, else the nearest by layer height (the same kind,
     * "Standard" or "High Quality", first); then exactly the designer's changed process settings, with the file's values.
     * Speeds and other printer-tied settings only when the file was made for this printer and nozzle; never a machine's
     * settings (they aren't process settings), never a script, a file name or a filament number. [presetValues] gives a
     * bundled preset's own values, so a change that is already the preset's isn't counted as one.
     */
    fun plan(project: ProjectSettings, machine: SlicerMachine, presetValues: (SlicerPreset) -> Map<String, String>): DesignerPlan {
        val preset = presetFor(project, machine)
        val own = presetValues(preset)
        val same = samePrinter(project, machine)
        val overrides = LinkedHashMap<String, String>()
        val leftOut = LinkedHashMap<String, String>()
        for (key in project.changed) {
            val value = project.values[key] ?: continue
            val why = when {
                key !in PROCESS_KEYS -> NOT_A_PROCESS_SETTING
                isNever(key) -> NEVER
                !same && (key in project.lists || isPrinterTied(key)) -> OTHER_PRINTER
                own[key]?.let { sameValue(it, value) } == true -> SAME_AS_PRESET
                else -> null
            }
            if (why == null) overrides[key] = value.trim() else leftOut[key] = why
        }
        return DesignerPlan(preset.name, overrides, leftOut, same)
    }

    /** The bundled preset [project] started from, or the nearest one to it. */
    fun presetFor(project: ProjectSettings, machine: SlicerMachine): SlicerPreset {
        project.processPreset?.let { name -> machine.process(name)?.let { return it } }
        // "0.20mm Standard @BBL X1C": its layer height and its kind, from the name; else the file's layer height.
        val name = project.processPreset?.let(SlicerProfiles::shortName).orEmpty()
        val height = Regex("""^(\d+(?:\.\d+)?)\s*mm""").find(name)?.groupValues?.get(1)?.toDoubleOrNull() ?: project.layerHeight
            ?: return machine.defaultProcess
        val kind = kindOf(name)
        val nearest = machine.processes.minOf { kotlin.math.abs(it.layerHeight - height) }
        val candidates = machine.processes.filter { kotlin.math.abs(it.layerHeight - height) - nearest < 1e-6 }
        return candidates.firstOrNull { kind.isNotEmpty() && kindOf(SlicerProfiles.shortName(it.name)) == kind }
            ?: candidates.firstOrNull { it.name == machine.defaultProcess.name }
            ?: candidates.first()
    }

    /** The file was made for [machine]: the same printer model (and nozzle, when the file says). */
    fun samePrinter(project: ProjectSettings, machine: SlicerMachine): Boolean {
        val model = project.printerModel?.takeIf { it.isNotBlank() }
        val sameModel = when {
            model != null -> model.equals(machine.printerModel, ignoreCase = true)
            project.printerPreset != null -> project.printerPreset.equals(machine.name, ignoreCase = true)
            else -> false
        }
        val nozzle = project.nozzle?.toDoubleOrNull() ?: project.printerPreset?.let { Regex("""(\d+(?:\.\d+)?) nozzle""").find(it)?.groupValues?.get(1)?.toDoubleOrNull() }
        val ours = machine.nozzleDiameter.toDoubleOrNull()
        return sameModel && (nozzle == null || ours == null || kotlin.math.abs(nozzle - ours) < 1e-6)
    }

    /** A flattened preset's values (tools/slicer/flatten_profiles.py's JSON) as OrcaSlicer's text, a list's items joined with commas. */
    fun presetValues(json: String): Map<String, String> {
        val all = runCatching { StrictJsonParser.parse(json, 16) as? JsonValue.Obj }.getOrNull()?.fields ?: return emptyMap()
        return all.mapNotNull { (key, v) ->
            when (v) {
                is JsonValue.Str -> key to v.value
                is JsonValue.Arr -> v.items.map { (it as? JsonValue.Str)?.value ?: return@mapNotNull null }.joinToString(",").let { key to it }
                else -> null
            }
        }.toMap()
    }

    /**
     * [plan] for one model's objects in a project on [ourPreset], with [ourChanges] over it and [ours] its value of a
     * setting (so a model taken beside another plate's part prints with its designer's settings, not the owner's).
     * Every setting an object can have ([objectKeys]) where the designer's value (their change, else [planPreset]'s) isn't
     * the project's: with another preset than ours all of its settings count, with the same only the changes either side
     * made. The designer's changes no object can have are named in [DesignerOnObjects.plateOnly].
     */
    fun onObjects(
        plan: DesignerPlan,
        planPreset: Map<String, String>,
        ourPreset: String,
        ourChanges: Map<String, String>,
        ours: (String) -> String?,
        objectKeys: Set<String> = ObjectSettings.keys,
    ): DesignerOnObjects {
        val keys = LinkedHashSet<String>()
        keys += plan.overrides.keys
        keys += ourChanges.keys
        if (plan.process != ourPreset) keys += planPreset.keys
        val settings = LinkedHashMap<String, String>()
        val plateOnly = ArrayList<String>()
        for (key in keys) {
            val theirs = plan.overrides[key] ?: planPreset[key] ?: continue
            val mine = ours(key)
            if (mine != null && sameValue(theirs, mine)) continue
            when {
                key in objectKeys -> settings[key] = theirs
                key in plan.overrides -> plateOnly += key
            }
        }
        return DesignerOnObjects(settings, plateOnly)
    }

    /** "15%" and "15 %", "0.2" and "0.20", "1,1,1" and "1, 1, 1": the same. */
    fun sameValue(a: String, b: String): Boolean {
        val x = a.split(',').map { it.trim() }
        val y = b.split(',').map { it.trim() }
        if (x.size != y.size) return false
        return x.indices.all { i ->
            val p = x[i]
            val q = y[i]
            p == q || p.endsWith('%') == q.endsWith('%') && p.removeSuffix("%").trim().toDoubleOrNull()?.let { it == q.removeSuffix("%").trim().toDoubleOrNull() } == true
        }
    }

    /** "Standard", "High Quality", "Strength": what kind of preset, after its layer height. */
    private fun kindOf(shortName: String): String = shortName.replace(Regex("""^\d+(?:\.\d+)?\s*mm\s*"""), "").trim().lowercase()

    /**
     * Never from a file someone else made: what isn't a setting (presets' bookkeeping), what runs or names something on the
     * phone (scripts, plug-ins, file names), G-code of its own, which filament prints what (the spools are yours, and the
     * Slicer maps them), the timelapse (chosen in the print setup), and an IDEX printer's modes.
     */
    private fun isNever(key: String): Boolean =
        key in NEVER_KEYS || key.endsWith("_filament") || key.endsWith("_filament_id") || key.endsWith("_gcode") || key.startsWith("imex_")

    private val NEVER_KEYS = setOf(
        "inherits", "compatible_printers", "compatible_printers_condition", "print_extruder_id", "print_extruder_variant", "notes",
        "post_process", "plugins", "slicing_pipeline_plugin", "print_plugin_config_overrides", "filename_format",
        "wiping_volumes_extruders", "timelapse_type",
    )

    /** What a printer's motion and hotend decide: speeds, accelerations, jerk, line widths (the nozzle's), travel, slowing down. */
    private fun isPrinterTied(key: String): Boolean =
        PRINTER_TIED.any { it in key }

    private val PRINTER_TIED = listOf(
        "speed", "acceleration", "jerk", "junction_deviation", "accel_to_decel", "volumetric", "line_width", "travel", "slowdown",
        "preheat",
    )

    /**
     * OrcaSlicer 2.5.3's process settings (`s_Preset_print_options`, src/libslic3r/Preset.cpp), the only ones the engine
     * takes as a process change. Bambu Studio has some of its own; those are left out rather than refused by the engine.
     */
    val PROCESS_KEYS: Set<String> = """
        accel_to_decel_enable accel_to_decel_factor adaptive_infill_gradient adaptive_infill_interior_density adaptive_infill_mode
        adaptive_layer_height align_infill_direction_to_model alternate_extra_wall belt_purge_tower_object belt_purge_tower_width
        bottom_color_penetration_layers bottom_layer_direction bottom_shell_layers bottom_shell_thickness bottom_solid_infill_flow_ratio
        bottom_surface_density bottom_surface_filament_id bottom_surface_fill_order bottom_surface_pattern bridge_acceleration
        bridge_angle bridge_density bridge_flow bridge_line_width bridge_no_support bridge_speed brim_ears_detection_length
        brim_ears_max_angle brim_ears_outer_only brim_flow_ratio brim_object_gap brim_type brim_use_efc_outline brim_width
        calib_flowrate_topinfill_special_order center_of_surface_pattern combine_brims compatible_printers
        compatible_printers_condition counterbore_hole_bridging default_acceleration default_jerk default_junction_deviation
        detect_narrow_internal_solid_infill detect_overhang_wall detect_thin_wall dont_filter_internal_bridges draft_shield
        elefant_foot_compensation elefant_foot_compensation_layers elefant_foot_layers_density enable_arc_fitting
        enable_extra_bridge_layer enable_mixed_color_sublayer enable_overhang_speed enable_prime_tower enable_support
        enable_tower_interface_cooldown_during_tower enable_tower_interface_features enable_wrapping_detection enforce_support_layers
        ensure_vertical_shell_thickness exclude_object exclude_object_tolerance extra_brim_width extra_perimeters_on_overhangs
        extra_solid_infills extrusion_rate_smoothing_external_perimeter_only filename_format fill_multiline filter_out_gap_fill
        first_layer_flow_ratio flush_into_infill flush_into_objects flush_into_support fuzzy_skin fuzzy_skin_first_layer
        fuzzy_skin_layers_between_ripple_offset fuzzy_skin_mode fuzzy_skin_noise_type fuzzy_skin_octaves fuzzy_skin_persistence
        fuzzy_skin_point_distance fuzzy_skin_ripple_offset fuzzy_skin_ripples_per_layer fuzzy_skin_scale fuzzy_skin_thickness
        gap_fill_flow_ratio gap_fill_target gap_infill_speed gcode_add_line_number gcode_comments gcode_label_objects
        gyroid_optimized high_precision_gcode hole_to_polyhole hole_to_polyhole_max_edges hole_to_polyhole_threshold
        hole_to_polyhole_twisted imex_head_filament_map imex_parallel_mode independent_support_layer_height infill_anchor
        infill_anchor_max infill_combination infill_combination_max_layer_height infill_complete_top infill_direction infill_jerk
        infill_lock_depth infill_overhang_angle infill_shift_step infill_wall_overlap inherits initial_layer_acceleration
        initial_layer_infill_speed initial_layer_jerk initial_layer_line_width initial_layer_min_bead_width
        initial_layer_print_height initial_layer_speed initial_layer_travel_acceleration initial_layer_travel_jerk
        initial_layer_travel_speed inner_wall_acceleration inner_wall_filament_id inner_wall_flow_ratio inner_wall_jerk
        inner_wall_line_width inner_wall_speed interface_shells interlocking_beam interlocking_beam_layer_count
        interlocking_beam_width interlocking_boundary_avoidance interlocking_depth interlocking_orientation internal_bridge_angle
        internal_bridge_density internal_bridge_flow internal_bridge_speed internal_solid_filament_id
        internal_solid_infill_acceleration internal_solid_infill_flow_ratio internal_solid_infill_line_width
        internal_solid_infill_pattern internal_solid_infill_speed ironing_angle ironing_angle_fixed ironing_expansion ironing_flow
        ironing_inset ironing_pattern ironing_spacing ironing_speed ironing_type is_infill_first lateral_lattice_angle_1
        lateral_lattice_angle_2 layer_height leading_brim_length lightning_overhang_angle lightning_prune_angle
        lightning_straightening_angle line_width make_overhang_printable make_overhang_printable_angle
        make_overhang_printable_hole_size max_bridge_length max_travel_detour_distance max_volumetric_extrusion_rate_slope
        max_volumetric_extrusion_rate_slope_segment_length min_bead_width min_feature_size minimum_sparse_infill_area
        min_length_factor min_skirt_length min_width_top_surface mmu_segmented_region_interlocking_depth
        mmu_segmented_region_max_width notes only_one_wall_first_layer only_one_wall_top ooze_prevention outer_wall_acceleration
        outer_wall_filament_id outer_wall_flow_ratio outer_wall_jerk outer_wall_line_width outer_wall_speed overhang_1_4_speed
        overhang_2_4_speed overhang_3_4_speed overhang_4_4_speed overhang_flow_ratio overhang_reverse
        overhang_reverse_internal_only overhang_reverse_threshold plugins post_process precise_outer_wall precise_z_height
        preheat_steps preheat_time prime_tower_brim_width prime_tower_enable_framework prime_tower_flat_ironing
        prime_tower_infill_gap prime_tower_skip_points prime_tower_width prime_volume print_extruder_id print_extruder_variant
        print_flow_ratio print_order print_plugin_config_overrides print_sequence process_change_extrusion_role_gcode
        raft_contact_distance raft_expansion raft_first_layer_density raft_first_layer_expansion raft_layers reduce_crossing_wall
        reduce_infill_retraction relative_bridge_angle resolution role_based_wipe_speed scarf_angle_threshold
        scarf_joint_flow_ratio scarf_joint_speed scarf_overhang_threshold seam_gap seam_position seam_slope_conditional
        seam_slope_entire_loop seam_slope_inner_walls seam_slope_min_length seam_slope_start_height seam_slope_steps
        seam_slope_type separated_infills set_other_flow_ratios single_extruder_multi_material_priming single_loop_draft_shield
        skeleton_infill_density skeleton_infill_line_width skin_infill_density skin_infill_depth skin_infill_line_width
        skirt_distance skirt_height skirt_loops skirt_speed skirt_start_angle skirt_type slice_closing_radius slicing_mode
        slicing_pipeline_plugin slowdown_for_curled_perimeters slow_down_layers small_area_infill_flow_compensation
        small_area_infill_flow_compensation_model small_perimeter_speed small_perimeter_threshold small_support_perimeter_speed
        small_support_perimeter_threshold solid_infill_direction solid_infill_rotate_template sparse_infill_acceleration
        sparse_infill_density sparse_infill_filament_id sparse_infill_flow_ratio sparse_infill_line_width sparse_infill_pattern
        sparse_infill_rotate_template sparse_infill_smooth_factor sparse_infill_speed spiral_finishing_flow_ratio spiral_mode
        spiral_mode_max_xy_smoothing spiral_mode_smooth spiral_starting_flow_ratio staggered_inner_seams
        standby_temperature_delta support_angle support_base_pattern support_base_pattern_spacing support_bottom_interface_spacing
        support_bottom_z_distance support_critical_regions_only support_expansion support_filament support_flow_ratio
        support_interface_bottom_layers support_interface_filament support_interface_flow_ratio support_interface_loop_pattern
        support_interface_not_for_body support_interface_pattern support_interface_spacing support_interface_speed
        support_interface_top_layers support_ironing support_ironing_flow support_ironing_pattern support_ironing_spacing
        support_line_width support_object_first_layer_gap support_object_xy_distance support_on_build_plate_only
        support_remove_small_overhang support_speed support_style support_threshold_angle support_threshold_overlap
        support_top_z_distance support_type symmetric_infill_y_axis thick_bridges thick_internal_bridges timelapse_type
        toolchange_cyclic_first_layer toolchange_cyclic_order toolchange_ordering top_bottom_infill_wall_overlap
        top_color_penetration_layers top_layer_direction top_shell_layers top_shell_thickness top_solid_infill_flow_ratio
        top_surface_acceleration top_surface_density top_surface_expansion top_surface_expansion_direction
        top_surface_expansion_margin top_surface_filament_id top_surface_fill_order top_surface_jerk top_surface_line_width
        top_surface_pattern top_surface_speed travel_acceleration travel_jerk travel_speed travel_speed_z tree_support_angle_slow
        tree_support_auto_brim tree_support_branch_angle tree_support_branch_angle_organic tree_support_branch_diameter
        tree_support_branch_diameter_angle tree_support_branch_diameter_organic tree_support_branch_distance
        tree_support_branch_distance_organic tree_support_brim_width tree_support_tip_diameter tree_support_top_rate
        tree_support_wall_count unsupported_wall_last wall_direction wall_distribution_count wall_generator wall_loops
        wall_maximum_deviation wall_maximum_resolution wall_sequence wall_transition_angle wall_transition_filter_deviation
        wall_transition_length wipe_before_external_loop wipe_inward wipe_inward_distance wipe_on_loops wipe_speed
        wipe_tower_bridging wipe_tower_cone_angle wipe_tower_extra_flow wipe_tower_extra_rib_length wipe_tower_extra_spacing
        wipe_tower_filament wipe_tower_fillet_wall wipe_tower_max_purge_speed wipe_tower_no_sparse_layers wipe_tower_rib_width
        wipe_tower_rotation_angle wipe_tower_sparse_layers_combination wipe_tower_wall_type wiping_volumes_extruders
        xy_contour_compensation xy_hole_compensation zaa_dont_alternate_fill_direction zaa_enabled zaa_minimize_perimeter_height
        zaa_min_z
    """.trim().split(Regex("\\s+")).toSet()

    /** The engine's words when it won't take a setting ("Could not use bridge_angle = x: …"): which one. */
    fun refused(error: String): String? =
        error.substringAfter("Could not use ", "").substringBefore(" = ", "").trim().takeIf { it.isNotEmpty() && ' ' !in it }
}
