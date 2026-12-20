package dev.skye.orcahandy.app.slicer

import android.content.SharedPreferences
import android.util.Log
import dev.skye.orcahandy.core.slicer.scene.Arrange
import dev.skye.orcahandy.core.slicer.scene.ArrangeItem
import dev.skye.orcahandy.core.slicer.scene.ArrangeLayout
import dev.skye.orcahandy.core.slicer.scene.ArrangeResult
import dev.skye.orcahandy.core.slicer.scene.ArrangeSettings
import dev.skye.orcahandy.core.slicer.scene.BedShape
import dev.skye.orcahandy.core.slicer.scene.Mesh
import dev.skye.orcahandy.core.slicer.scene.Plate
import dev.skye.orcahandy.core.slicer.scene.PlateObject
import dev.skye.orcahandy.core.slicer.scene.Quat
import dev.skye.orcahandy.core.slicer.scene.Vec2
import dev.skye.orcahandy.core.slicer.scene.Vec3

/**
 * Arrange's options, one set for printing by layer and one for by object, as OrcaSlicer keeps them in its app config
 * ("min_object_distance_fff", "min_object_distance_fff_seq_print", "enable_rotation_…"): Orca's defaults are automatic
 * spacing (0) and no turning.
 */
data class ArrangeChoices(val byLayer: ArrangeSettings = BY_LAYER, val byObject: ArrangeSettings = BY_OBJECT) {
    fun of(byObject: Boolean): ArrangeSettings = if (byObject) this.byObject else byLayer

    fun with(byObject: Boolean, settings: ArrangeSettings): ArrangeChoices = if (byObject) copy(byObject = settings) else copy(byLayer = settings)

    fun write(prefs: SharedPreferences) {
        prefs.edit()
            .putFloat(KEY_DISTANCE_LAYER, byLayer.distance).putBoolean(KEY_ROTATE_LAYER, byLayer.rotate)
            .putFloat(KEY_DISTANCE_OBJECT, byObject.distance).putBoolean(KEY_ROTATE_OBJECT, byObject.rotate)
            .apply()
    }

    companion object {
        private const val KEY_DISTANCE_LAYER = "arrange_distance_fff"
        private const val KEY_ROTATE_LAYER = "arrange_rotate_fff"
        private const val KEY_DISTANCE_OBJECT = "arrange_distance_fff_seq_print"
        private const val KEY_ROTATE_OBJECT = "arrange_rotate_fff_seq_print"

        /**
         * Where Arrange starts: 6 mm between objects layer by layer, wider than Orca's automatic 2 mm; one object at a
         * time, Orca's own (the print head's reach).
         */
        val BY_LAYER = ArrangeSettings(distance = 6f)
        val BY_OBJECT = ArrangeSettings()

        /** Where [byObject]'s Arrange starts, and where "Back to the defaults" goes. */
        fun defaults(byObject: Boolean): ArrangeSettings = if (byObject) BY_OBJECT else BY_LAYER

        fun read(prefs: SharedPreferences) = ArrangeChoices(
            byLayer = ArrangeSettings(prefs.getFloat(KEY_DISTANCE_LAYER, BY_LAYER.distance).coerceIn(0f, ArrangeSettings.MAX_DISTANCE), prefs.getBoolean(KEY_ROTATE_LAYER, false)),
            byObject = ArrangeSettings(prefs.getFloat(KEY_DISTANCE_OBJECT, 0f).coerceIn(0f, ArrangeSettings.MAX_DISTANCE), prefs.getBoolean(KEY_ROTATE_OBJECT, false)),
        )
    }
}

/** What an arrange did: how many objects it moved, how many went to new plates, the gap it kept, and whether by object. */
data class ArrangeOutcome(val arranged: Int, val toNewPlates: Int, val gap: Float, val byObject: Boolean)

/**
 * The gap Arrange keeps between two of the plate's objects with [settings] ([byObject]: printing one at a time), as Orca
 * works it out: the spacing when set, else what the objects' brims and supports ask (2 mm for plain ones), and printing by
 * object never less than the print head's reach. Null when there's nothing to say it about.
 */
fun Slicer.arrangeGap(byObject: Boolean, settings: ArrangeSettings): Float? {
    val s = state.value
    val machine = s.machine ?: return null
    val editor = plates.state.value
    val items = editor.plate.objects.mapNotNull { o -> editor.meshOf(o)?.let { rules.arrangeItem(o, it, s, fixed = false) } }
    val print = rules.arrangePrint(s, machine).copy(byObject = byObject)
    // An empty plate: what it would be for a plain 20 mm block.
    val some = items.ifEmpty { listOf(ArrangeItem(0, listOf(Vec2(-10f, -10f), Vec2(10f, -10f), Vec2(10f, 10f), Vec2(-10f, 10f)), height = 20f)) }
    return gapOf(rules.layout(some, bedShape(), settings, print, null))
}

private fun gapOf(layout: ArrangeLayout): Float =
    if (layout.distance > 0f) layout.distance else 2f * (layout.inflation.values.minOrNull() ?: 0f)

/**
 * OrcaSlicer's arrange on the plate on screen: the selection if any (else everything), spaced as Orca spaces them for
 * printing by layer or by object ([PlateRules.layout]), clear of the purge tower, the plate's edges and its excluded
 * areas; what doesn't fit goes to new plates. Printing by object, the plate's objects then print in the order Arrange
 * placed them, as Orca sorts its object list after arranging (PartPlateList::rebuild_plates_after_arrangement).
 */
fun Slicer.arrangePlate(): ArrangeOutcome? {
    val s = state.value
    val machine = s.machine ?: return null
    val editor = plates.state.value
    val plate = editor.plate
    val moving = if (editor.selection.isNotEmpty()) editor.selection else plate.objects.map { it.id }.toSet()
    val items = plate.objects.mapNotNull { o ->
        val m = editor.meshOf(o) ?: return@mapNotNull null
        rules.arrangeItem(o, m, s, fixed = o.id !in moving)
    }
    if (items.none { !it.fixed }) return null
    val print = rules.arrangePrint(s, machine)
    val settings = arrangeChoices.value.of(print.byObject)
    val bed = bedShape()
    val layout = rules.layout(items, bed, settings, print, towerPlan(plate))
    val results = runCatching { Arrange.arrange(items, bed, layout, settings.rotate) }.onFailure { Log.w("OrcaSlicer", "arrange", it) }.getOrNull() ?: return null
    val byId = results.associateBy { it.id }
    plates.edit { p0 ->
        var p = p0
        val overflow = results.filter { it.plate > 0 }
        for (r in results.filter { it.plate == 0 }) {
            val o = p.currentPlate().objects.firstOrNull { it.id == r.id } ?: continue
            // Set apart, nothing is under it any more.
            p = p.withObject(placedAt(o, r, raised = if (r.id in moving) 0f else o.raised))
        }
        if (overflow.isNotEmpty()) {
            val extra = overflow.groupBy { it.plate }.toSortedMap().values.map { group ->
                Plate(objects = group.sortedBy { it.order }.mapNotNull { r -> p.currentPlate().objects.firstOrNull { it.id == r.id }?.let { placedAt(it, r, raised = 0f) } })
            }
            val ids = overflow.map { it.id }.toSet()
            p = p.withPlate(p.current, p.currentPlate().copy(objects = p.currentPlate().objects.filterNot { it.id in ids }))
            p = p.copy(plates = p.plates + extra)
        }
        // By object the list is the order they print in: those that stayed, then the arranged ones as placed.
        if (print.byObject) {
            val now = p.currentPlate().objects
            val (stayed, placed) = now.partition { (byId[it.id]?.order ?: -1) < 0 }
            p = p.withPlate(p.current, p.currentPlate().copy(objects = stayed + placed.sortedBy { byId.getValue(it.id).order }))
        }
        p
    }
    return ArrangeOutcome(results.count { it.id in moving }, results.count { it.plate > 0 }, gapOf(layout), print.byObject)
}

/** [o] where [r] puts it, turned as it says. */
private fun placedAt(o: PlateObject, r: ArrangeResult, raised: Float): PlateObject {
    val turned = if (r.rotationZDeg == 0f) o.rotation else (Quat.axisAngle(Vec3.Z, Math.toRadians(r.rotationZDeg.toDouble()).toFloat()) * o.rotation).normalized()
    return o.copy(position = r.position, rotation = turned, raised = raised)
}

/**
 * A free spot for a new object [obj] next to the plate's objects, which stay where they are: Arrange's spacing, clear of
 * the purge tower the plate will have with it. [PlateEditor.add] asks this.
 */
internal fun Slicer.placeNew(obj: PlateObject, mesh: Mesh, plate: Plate, meshes: Map<String, Mesh>, bed: BedShape): PlateObject? {
    val s = state.value
    val machine = s.machine ?: return null
    val items = plate.objects.mapNotNull { o -> meshes[o.source]?.let { rules.arrangeItem(o, it, s, fixed = true) } } +
        rules.arrangeItem(obj, mesh, s, fixed = false)
    val print = rules.arrangePrint(s, machine)
    val settings = arrangeChoices.value.of(print.byObject)
    val tower = runCatching { rules.tower(plate.copy(objects = plate.objects + obj), { meshes[it.source] }, s, machine, bed) }.getOrNull()
    val layout = rules.layout(items, bed, settings, print, tower)
    val r = runCatching { Arrange.arrange(items, bed, layout, settings.rotate) }.getOrNull()?.firstOrNull { it.id == obj.id } ?: return null
    return if (r.plate == 0) placedAt(obj, r, raised = obj.raised) else obj
}
