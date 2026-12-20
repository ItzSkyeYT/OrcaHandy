package dev.skye.orcahandy.app.slicer

import android.util.Log
import dev.skye.orcahandy.core.slicer.DesignerSettings
import dev.skye.orcahandy.core.slicer.SliceProblems
import dev.skye.orcahandy.core.slicer.SlicerMachine
import dev.skye.orcahandy.core.slicer.scene.ArrangeItem
import dev.skye.orcahandy.core.slicer.scene.ArrangeLayout
import dev.skye.orcahandy.core.slicer.scene.ArrangePrint
import dev.skye.orcahandy.core.slicer.scene.ArrangeSettings
import dev.skye.orcahandy.core.slicer.scene.ArrangeSpacing
import dev.skye.orcahandy.core.slicer.scene.BedShape
import dev.skye.orcahandy.core.slicer.scene.Mesh
import dev.skye.orcahandy.core.slicer.scene.Plate
import dev.skye.orcahandy.core.slicer.scene.PlateObject
import dev.skye.orcahandy.core.slicer.scene.Polygons
import dev.skye.orcahandy.core.slicer.scene.PrimeTower
import dev.skye.orcahandy.core.slicer.scene.Vec2
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/**
 * The purge tower on a plate as Orca shows it: its size ([footprint]), its body's front left corner ([position], what the
 * engine gets as wipe_tower x and y), the spools it primes ([extruders], 1-based, one coloured band each, as Orca draws
 * it) and prime_tower_brim_width as set (Orca's arrange keeps clear of twice it more).
 */
data class TowerPlan(
    val footprint: PrimeTower.Footprint,
    val position: Vec2,
    val extruders: List<Int>,
    val brimSetting: Float,
    /** The objects its body is on (Orca warns: "Prime tower is too close to others…"), by name. */
    val overlapping: List<String> = emptyList(),
    /** When it's on objects: the clear spot nearest it, if the plate has one. */
    val clear: Vec2? = null,
) {
    /** Orca's arrange keeps clear of this ([PrimeTower.arrangeOutline]). */
    val keepOut: List<Vec2> get() = PrimeTower.arrangeOutline(position, footprint, brimSetting)
}

/**
 * The plate's own rules with the presets in use: the machine's, the process's (with the changes made here) and each
 * spool's filament preset, read from the flattened presets once each. What Orca would show as the purge tower, how far
 * Arrange keeps things apart, and the print head's room for the engine's refusals.
 */
class PlateRules(private val profilesDir: File) {
    private val files = ConcurrentHashMap<String, Map<String, String>>()

    /** A flattened preset's values, as OrcaSlicer's text (a list's items joined with commas). */
    fun preset(file: String): Map<String, String> = files.getOrPut(file) {
        runCatching { DesignerSettings.presetValues(File(profilesDir, file).readText()) }
            .onFailure { Log.w(TAG, "preset $file", it) }.getOrDefault(emptyMap())
    }

    /** The setting [key] as the plate slices it: changed here, else the process preset's, else the machine's. */
    private class Values(val machine: Map<String, String>, val process: Map<String, String>, val overrides: Map<String, String>) {
        fun text(key: String): String? = overrides[key] ?: process[key] ?: machine[key]
        fun float(key: String, default: Float): Float = text(key)?.substringBefore(',')?.trim()?.removeSuffix("%")?.toFloatOrNull() ?: default
        fun bool(key: String, default: Boolean): Boolean = text(key)?.substringBefore(',')?.trim()?.let { it == "1" || it == "true" } ?: default
    }

    private fun values(machine: SlicerMachine, state: SlicerState): Values {
        val process = machine.process(state.processName) ?: machine.defaultProcess
        return Values(preset(machine.file), preset(process.file), state.overrides)
    }

    /** print_sequence "by object" for the plate. */
    fun byObject(state: SlicerState): Boolean = state.value("print_sequence") == BY_OBJECT

    /** The prime tower's settings, OrcaSlicer's defaults (PrintConfig.cpp) where the presets set nothing. */
    private fun towerSettings(v: Values): PrimeTower.Settings {
        val bambu = v.machine["printer_model"]?.startsWith("Bambu Lab") == true
        return PrimeTower.Settings(
            // resolve_wipe_tower_type: Bambu printers always get Type1, others wipe_tower_type (Orca's default type2).
            planner = if (bambu || v.text("wipe_tower_type") == "type1") PrimeTower.Planner.TYPE1 else PrimeTower.Planner.TYPE2,
            enabled = v.bool("enable_prime_tower", false),
            width = v.float("prime_tower_width", 60f),
            brimWidth = v.float("prime_tower_brim_width", 3f),
            primeVolume = v.float("prime_volume", 45f),
            infillGap = v.float("prime_tower_infill_gap", 150f),
            extraSpacing = v.float("wipe_tower_extra_spacing", 100f),
            wall = when (v.text("wipe_tower_wall_type")) {
                "rectangle" -> PrimeTower.Wall.RECTANGLE
                "cone" -> PrimeTower.Wall.CONE
                else -> PrimeTower.Wall.RIB
            },
            ribWidth = v.float("wipe_tower_rib_width", 8f),
            extraRibLength = v.float("wipe_tower_extra_rib_length", 0f),
            nozzleDiameter = v.float("nozzle_diameter", 0.4f),
            firstLayerHeight = v.float("initial_layer_print_height", 0.2f),
            smoothTimelapse = v.text("timelapse_type") == "1",
            wrappingDetection = v.bool("enable_wrapping_detection", false),
            savingPrimeVolume = v.text("prime_volume_mode") == "Saving",
            towerFilament = v.float("wipe_tower_filament", 0f).toInt(),
        )
    }

    /** The filament preset printing with spool [extruder] (1-based). */
    private fun filamentPreset(machine: SlicerMachine, state: SlicerState, extruder: Int): Map<String, String> {
        val name = (state.filaments.getOrNull(extruder - 1) ?: state.filament)?.preset
        val preset = name?.let { machine.filament(it) } ?: machine.defaultFilament
        return preset(preset.file)
    }

    /**
     * The purge tower Orca shows on [plate] (GLCanvas3D::reload_scene, PartPlate::estimate_wipe_tower_footprint and
     * estimate_wipe_tower_polygon), or null when it has none: two or more spools on it, the prime tower on, and printing by
     * object only with one object.
     */
    fun tower(plate: Plate, meshes: (PlateObject) -> Mesh?, state: SlicerState, machine: SlicerMachine, bed: BedShape): TowerPlan? {
        val v = values(machine, state)
        val settings = towerSettings(v)
        if (!settings.enabled) return null
        val printable = plate.objects.filter { it.printable }
        if (printable.isEmpty()) return null
        val used = printable.map { it.extruder }.distinct().sorted()
        // The tower's own filament is primed too when there is a tower (PartPlate::estimate_wipe_tower_footprint); it isn't
        // one of the plate's colours (load_wipe_tower_preview draws the plate's).
        val primed = if (used.size > 1 && settings.towerFilament > 0 && settings.towerFilament !in used) used + settings.towerFilament else used
        val filaments = primed.map { e ->
            val f = filamentPreset(machine, state, e)
            PrimeTower.Filament(
                primeVolume = f["filament_prime_volume"]?.substringBefore(',')?.toFloatOrNull() ?: settings.primeVolume,
                category = f["filament_adhesiveness_category"]?.substringBefore(',')?.toIntOrNull() ?: 0,
                diameter = f["filament_diameter"]?.substringBefore(',')?.toFloatOrNull() ?: 1.75f,
            )
        }
        // The thinnest layer the objects are sliced at (an object's own, else the plate's) and the tallest object.
        val plateLayer = v.float("layer_height", 0.2f)
        val layer = printable.minOf { it.overrides["layer_height"]?.toFloatOrNull() ?: plateLayer }
        val height = printable.maxOfOrNull { o -> meshes(o)?.let { o.height(it) } ?: 0f } ?: 0f
        val footprint = PrimeTower.footprint(settings, filaments, layer, height)
        if (!PrimeTower.shown(settings, byObject(state), printable.size, footprint)) return null
        val bedBox = bed.box
        val width = bedBox[2] - bedBox[0]
        val depth = bedBox[3] - bedBox[1]
        // A plate's first tower: where Orca puts one on a new plate (sized for its first two filaments on an empty plate).
        val saved = plate.wipeTower ?: run {
            val first = PrimeTower.footprint(settings, filaments.take(2).let { if (it.size < 2) it + it else it }, layer, 0f)
            PrimeTower.defaultPosition(width, depth, first, i3 = v.machine["printer_structure"] == "i3")
        }
        val outlines = printable.mapNotNull { o -> meshes(o)?.let { o to o.footprint(it) } }
        val obstacles = outlines.map { (o, outline) ->
            val brim = if ((o.overrides["brim_type"] ?: v.text("brim_type")) == "no_brim") 0f else
                o.overrides["brim_width"]?.toFloatOrNull() ?: v.float("brim_width", 0f)
            grown(outline, brim + PrimeTower.MARGIN)
        }
        val placed = PrimeTower.place(saved, width, depth, footprint, obstacles)
        val on = PrimeTower.overlapping(placed.position, footprint, outlines.map { (o, outline) -> o.name to outline })
        val clear = if (on.isEmpty()) null else PrimeTower.clearNear(placed.position, width, depth, footprint, obstacles)
        return TowerPlan(footprint, placed.position, used, settings.brimWidth, on, clear)
    }

    /** An outline grown by [by] all round (a 16-sided circle round each corner, a hair outside the true round). */
    private fun grown(outline: List<Vec2>, by: Float): List<Vec2> {
        if (by <= 0f) return outline
        val r = by / cos(PI / 16).toFloat()
        val points = ArrayList<Vec2>(outline.size * 16)
        for (p in outline) for (k in 0 until 16) {
            val a = 2.0 * PI * k / 16
            points += Vec2(p.x + r * cos(a).toFloat(), p.y + r * sin(a).toFloat())
        }
        return Polygons.convexHull(points)
    }

    /** What Orca's arrange reads from the printer and the print settings (init_arrange_params, get_real_skirt_dist). */
    fun arrangePrint(state: SlicerState, machine: SlicerMachine): ArrangePrint {
        val v = values(machine, state)
        val nozzle = v.float("nozzle_diameter", 0.4f)
        val loops = v.float("skirt_loops", 0f).toInt()
        val shield = v.text("draft_shield")?.let { it != "disabled" } == true
        val hasSkirt = (v.float("skirt_height", 1f) > 0f && loops > 0) || shield
        fun width(key: String): Float = v.text(key)?.trim()?.let { t ->
            if (t.endsWith('%')) t.removeSuffix("%").toFloatOrNull()?.let { it / 100f * nozzle } else t.toFloatOrNull()
        } ?: 0f
        val line = width("initial_layer_line_width").takeIf { it > 0f } ?: width("line_width").takeIf { it > 0f } ?: nozzle
        val skirt = if (!hasSkirt) 0f else v.float("skirt_distance", 2f) + max(loops, if (shield) 1 else 0) * line
        val radius = v.float("extruder_clearance_radius", 40f)
        val nozzleHeight = v.float("nozzle_height", 2.5f)
        // Print::object_skirt_offset: only a skirt round each object reaches past the print head's own clearance.
        val perObject = loops > 0 && v.text("skirt_type") == "perobject"
        val skirtWidth = loops * line
        val objectSkirt = when {
            !perObject -> 0f
            shield -> v.float("skirt_distance", 2f) + line
            v.float("skirt_distance", 2f) + skirtWidth > radius / 2f -> v.float("skirt_distance", 2f) + skirtWidth - radius / 2f
            else -> 0f
        }
        return ArrangePrint(
            byObject = byObject(state),
            clearanceRadius = radius,
            heightToRod = v.float("extruder_clearance_height_to_rod", 40f),
            heightToLid = v.float("extruder_clearance_height_to_lid", 120f),
            nozzleHeight = nozzleHeight,
            skirtDistance = skirt,
            objectSkirtOffset = objectSkirt,
        )
    }

    /** The print head's room, for saying why the engine won't print a plate one object at a time. */
    fun clearance(state: SlicerState, machine: SlicerMachine): SliceProblems.Clearance {
        val p = arrangePrint(state, machine)
        return SliceProblems.Clearance(p.clearanceRadius, p.heightToRod, p.heightToLid)
    }

    /** [o]'s item for arranging: its outline (relative to its place), height, filament and arrange brim (its supports). */
    fun arrangeItem(o: PlateObject, mesh: Mesh, state: SlicerState, fixed: Boolean): ArrangeItem {
        val support = (o.overrides["enable_support"] ?: state.value("enable_support")) == "1"
        val type = o.overrides["support_type"] ?: state.value("support_type")
        val (brim, tree) = ArrangeSpacing.brimOf(support, type)
        val footprint = o.footprint(mesh).map { Vec2(it.x - o.position.x, it.y - o.position.y) }
        return ArrangeItem(o.id, footprint, fixed = fixed, position = o.position, height = o.height(mesh), filament = o.extruder, brim = brim, tree = tree)
    }

    /** How far Arrange keeps [items] apart on a plate whose purge tower is [tower], with [settings]. */
    fun layout(items: List<ArrangeItem>, bed: BedShape, settings: ArrangeSettings, print: ArrangePrint, tower: TowerPlan?): ArrangeLayout =
        ArrangeSpacing.layout(items, bed, settings, print, listOfNotNull(tower?.keepOut))

    /** The bed's excluded areas from the machine preset (bed_exclude_area, one polygon), for printers that have one. */
    fun excludedAreas(machine: SlicerMachine): List<List<Vec2>> {
        val points = preset(machine.file)["bed_exclude_area"].orEmpty().split(',')
            .mapNotNull { p -> p.trim().split('x').takeIf { it.size == 2 }?.let { (x, y) -> x.toFloatOrNull()?.let { a -> y.toFloatOrNull()?.let { b -> Vec2(a, b) } } } }
        return if (points.size >= 3 && Polygons.area(points) > 1e-3f) listOf(points) else emptyList()
    }

    companion object {
        private const val TAG = "OrcaSlicer"
        const val BY_OBJECT = "by object"
        const val BY_LAYER = "by layer"
    }
}
