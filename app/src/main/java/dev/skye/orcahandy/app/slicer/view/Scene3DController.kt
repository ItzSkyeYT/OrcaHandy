package dev.skye.orcahandy.app.slicer.view

import dev.skye.orcahandy.core.slicer.scene.PictureFrame
import dev.skye.orcahandy.core.slicer.scene.Mat4
import dev.skye.orcahandy.core.slicer.scene.Flight
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.skye.orcahandy.app.slicer.PlateEditor
import dev.skye.orcahandy.app.slicer.TowerPlan
import dev.skye.orcahandy.core.slicer.scene.BedShape
import dev.skye.orcahandy.core.slicer.scene.PrimeTower
import dev.skye.orcahandy.core.slicer.scene.Box3
import dev.skye.orcahandy.core.slicer.scene.FlatFace
import dev.skye.orcahandy.core.slicer.scene.LayFlat
import dev.skye.orcahandy.core.slicer.scene.Mesh
import dev.skye.orcahandy.core.slicer.scene.PickHit
import dev.skye.orcahandy.core.slicer.scene.Picking
import dev.skye.orcahandy.core.slicer.scene.Placement
import dev.skye.orcahandy.core.slicer.scene.PlateObject
import dev.skye.orcahandy.core.slicer.scene.PlateProject
import dev.skye.orcahandy.core.slicer.scene.Quat
import dev.skye.orcahandy.core.slicer.scene.Vec2
import dev.skye.orcahandy.core.slicer.scene.Vec3
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

/** Small vibrations: on select, on snaps, and a buzz when an object goes over the edge. */
enum class Haptic { SELECT, SNAP, EDGE }

/**
 * The 3D view's behaviour, apart from drawing and touch plumbing: the camera, the tool, what a tap or a
 * drag does to the plate, Orca's snaps, and the frame to draw.
 */
class Scene3DController(private val editor: PlateEditor, private val haptic: (Haptic) -> Unit) {
    var camera by mutableStateOf(OrbitCamera())
    var tool by mutableStateOf(Tool.SELECT)
    var activeHandle by mutableStateOf<Handle?>(null)
        private set
    /** Set while a drag runs: the numbers the panel shows live ("X 12.0 mm", "45°", "120 %"). */
    var dragLabel by mutableStateOf<String?>(null)
        private set

    var width = 1f
    var height = 1f
    var density = 1f
    /**
     * A slice is on the screen, not the plate: fingers only look around. Otherwise a drag that began on a picked model
     * (every model is, right after it's added) would move it on the plate underneath, and the slice would be gone.
     */
    var looking = false

    /** What's known to be on the plates already; a thing that isn't is left out until it has set off. Null: nothing new. */
    var known: Set<Long>? = null

    /** Things on their way to their places: the view flies them by itself. */
    var flights by mutableStateOf<Flights?>(null)

    /** On its way from a file's picture to [camera]. */
    var glide by mutableStateOf<CameraGlide?>(null)
    /** Nothing's shown yet: a file's picture is over the view, waiting for where it belongs. */
    var blank by mutableStateOf(false)

    /**
     * Sets the view to look at [frame] as its picture does, whose middle is at ([x], [y]) in the window, [pictured] pixels to a mm:
     * the same side, as big as it is there or as fits, in the middle of what's free. The [glide] it gives begins exactly at the picture.
     */
    fun lookAsPictured(frame: PictureFrame, x: Float, y: Float, pictured: Float, slowed: Float, ofLayers: Boolean): CameraGlide {
        val w = max(width, 1f)
        val h = max(height, 1f)
        val fits = minOf((w * visibleWidth() - 112f * density) / max(frame.width, 1f), (h * visibleHeight() - 190f * density) / max(frame.height, 1f))
        val scale = minOf(pictured, max(fits, 0.2f))
        val distance = h / 2f / (scale * kotlin.math.tan(Math.toRadians(35.0 / 2)).toFloat())
        camera = camera.copy(
            target = frame.anchor, azimuth = frame.side.azimuth, elevation = frame.side.elevation, fovDeg = 35f,
            distance = distance.coerceIn(OrbitCamera.MIN_DISTANCE, OrbitCamera.MAX_DISTANCE),
        )
        cameraFitted = true
        return CameraGlide(frame, x - originX, y - originY, pictured, slowed, ofLayers).also { glide = it }
    }

    /** A finger takes over: from where the view is this moment. */
    private fun takeOver() {
        val on = glide ?: return
        camera = on.at(camera, width, height).let { if (it.fovDeg < 30f) camera else it.copy(fovDeg = 35f) }
        glide = null
    }

    /** The view has drawn its first picture. */
    var ready by mutableStateOf(false)
    /** The view's corner in the window. */
    var originX = 0f
    var originY = 0f

    /** [id] where it is, for while it goes over from its picture's light and colour to its own. */
    fun stillFlight(id: Long): Flight? {
        val o = state.plate.objects.firstOrNull { it.id == id } ?: return null
        val mesh = state.meshOf(o) ?: return null
        return Flight.still(mesh, o.transform(mesh))
    }

    /** [id]'s model and where it is. */
    fun placeOf(id: Long): Pair<Mesh, dev.skye.orcahandy.core.slicer.scene.Mat4>? {
        val o = state.plate.objects.firstOrNull { it.id == id } ?: return null
        val mesh = state.meshOf(o) ?: return null
        return mesh to o.transform(mesh)
    }

    /** [id] coming down from a little above its place. */
    fun flightFromAbove(id: Long): Flight? {
        val o = state.plate.objects.firstOrNull { it.id == id } ?: return null
        val mesh = state.meshOf(o) ?: return null
        return Flight.drop(mesh, o.transform(mesh))
    }

    /** Asks the view for a picture now: set by it. */
    var rerun: () -> Unit = {}

    /** It touches the plate: felt as well as seen. */
    fun touchedDown() = haptic(Haptic.SNAP)
    var bed: BedShape = BedShape(listOf(Vec2(0f, 0f), Vec2(256f, 0f), Vec2(256f, 256f), Vec2(0f, 256f)), emptyList(), 256f)
    private var cameraFitted = false

    /**
     * The purge (prime) tower Orca shows on a plate, its size and place worked out from the presets ([Slicer.towerPlan]);
     * null: the plate has none. Set by the screen.
     */
    var towerOf: (dev.skye.orcahandy.core.slicer.scene.Plate) -> TowerPlan? = { null }

    /** A word about what was just tapped (the purge tower), shown for a moment. */
    var note by mutableStateOf<String?>(null)


    private val state get() = editor.state.value

    // --- What's where -------------------------------------------------------------------------

    private fun objectsWithMeshes(): List<Pair<PlateObject, Mesh>> =
        state.plate.objects.mapNotNull { o -> state.meshOf(o)?.let { o to it } }

    fun pick(x: Float, y: Float): PickHit? = Picking.pick(camera.ray(x, y, width, height), objectsWithMeshes())

    /** The bounding box of the selection on the plate, or null. */
    fun selectionBox(): Box3? {
        val boxes = state.selected.mapNotNull { o -> state.meshOf(o)?.let { m -> m.transformedBounds(o.transform(m)) } }
        if (boxes.isEmpty()) return null
        return Box3(
            Vec3(boxes.minOf { it.min.x }, boxes.minOf { it.min.y }, boxes.minOf { it.min.z }),
            Vec3(boxes.maxOf { it.max.x }, boxes.maxOf { it.max.y }, boxes.maxOf { it.max.z }),
        )
    }

    fun handles(): HandleSet? {
        if (looking || tool == Tool.SELECT || tool == Tool.LAY_FLAT) return null
        val box = selectionBox() ?: return null
        // Big enough to grab: the box's reach, and at least ~70 dp on screen.
        val reach = max(box.size.x, box.size.y) * 0.5f + 6f
        val minimum = camera.worldPerPixel(height) * 70f * density
        return HandleSet(tool, box, max(reach, minimum))
    }

    /** The lay-flat tool's faces on the one selected object. */
    fun flatFaces(): List<FlatFace> {
        if (tool != Tool.LAY_FLAT) return emptyList()
        val o = state.selected.singleOrNull() ?: return emptyList()
        val m = state.meshOf(o) ?: return emptyList()
        return faceCache.getOrPut(o) {
            val found = foundFaces?.takeIf { it.first === m && it.second == o.scale } ?: Triple(m, o.scale, LayFlat.faces(m, o.scale)).also { foundFaces = it }
            LayFlat.placed(found.third, m, o)
        }
    }
    /** The last model's faces before it's turned, so laying it down again and again doesn't look for them again. */
    private var foundFaces: Triple<Mesh, Vec3, List<FlatFace>>? = null
    private val faceCache = object : LinkedHashMap<PlateObject, List<FlatFace>>(4, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<PlateObject, List<FlatFace>>?) = size > 4
    }

    fun placementOf(o: PlateObject): Placement {
        val m = state.meshOf(o) ?: return Placement.INSIDE
        val t = o.transform(m)
        return bed.placement(m.footprint(t), m.transformedBounds(t).max.z)
    }

    /** The tower on the plate shown, as Orca has it: there when the plate uses two or more spools (and not by object). */
    fun tower(): TowerPlan? = towerOf(state.plate)

    /** What a finger can take the tower by: its body and its brim. */
    private fun towerGrip(t: TowerPlan): Box3 {
        val b = PrimeTower.body(t.position, t.footprint)
        val brim = t.footprint.brim.coerceAtLeast(0f)
        return Box3(Vec3(b.min.x - brim, b.min.y - brim, 0f), Vec3(b.max.x + brim, b.max.y + brim, b.max.z))
    }

    /** The tower under ([x], [y]), nearer than any object there. */
    private fun towerHit(x: Float, y: Float): Pair<TowerPlan, Vec3>? {
        val t = tower() ?: return null
        val at = hitBox(x, y, towerGrip(t)) ?: return null
        val objectHit = pick(x, y)
        if (objectHit != null && objectHit.distance <= (at - camera.eye).length()) return null
        return t to at
    }

    /** Where a ray enters [box], or null (the slab test). */
    private fun hitBox(x: Float, y: Float, box: Box3): Vec3? {
        val ray = camera.ray(x, y, width, height)
        var tMin = 0f
        var tMax = Float.MAX_VALUE
        val o = floatArrayOf(ray.origin.x, ray.origin.y, ray.origin.z)
        val d = floatArrayOf(ray.dir.x, ray.dir.y, ray.dir.z)
        val lo = floatArrayOf(box.min.x, box.min.y, box.min.z)
        val hi = floatArrayOf(box.max.x, box.max.y, box.max.z)
        for (i in 0..2) {
            if (abs(d[i]) < 1e-8f) {
                if (o[i] < lo[i] || o[i] > hi[i]) return null
            } else {
                var t1 = (lo[i] - o[i]) / d[i]
                var t2 = (hi[i] - o[i]) / d[i]
                if (t1 > t2) { val s = t1; t1 = t2; t2 = s }
                tMin = max(tMin, t1)
                tMax = minOf(tMax, t2)
                if (tMin > tMax) return null
            }
        }
        return ray.origin + ray.dir * tMin
    }

    // --- Taps ---------------------------------------------------------------------------------

    /** Tap: select the object under the finger, or clear. In lay-flat, a tap on a face lays it down. */
    fun tap(x: Float, y: Float) {
        if (looking) return
        if (tool == Tool.LAY_FLAT && layFace(x, y)) return
        // The purge tower isn't an object to pick: it says what it is.
        towerHit(x, y)?.let { (t, _) ->
            editor.select(emptySet())
            note = towerWords(t)
            haptic(Haptic.SELECT)
            return
        }
        val hit = pick(x, y)
        // On the model but on none of its patches: it can't stand on that. It stays picked, with its patches.
        if (tool == Tool.LAY_FLAT && hit != null && hit.objectId in state.selection) return
        if (hit == null) {
            editor.select(emptySet())
        } else {
            if (state.selection != setOf(hit.objectId)) haptic(Haptic.SELECT)
            editor.select(setOf(hit.objectId))
        }
    }

    /** Long-press: add the object to the selection (or take it out). */
    fun longPress(x: Float, y: Float) {
        if (looking) return
        val hit = pick(x, y) ?: return
        editor.toggle(hit.objectId)
        haptic(Haptic.SELECT)
    }

    /** The patch nearest to a tap just beside it: they're small on a small model, with gaps between them. */
    private fun faceBeside(x: Float, y: Float): FlatFace? {
        var best: FlatFace? = null
        var near = 18f * density
        for (face in flatFaces()) {
            if (face.normal.dot(camera.eye - face.outline[0]) <= 0f) continue
            val at = face.outline.map { camera.project(it, width, height) ?: return@map null }
            for (i in at.indices) {
                val (ax, ay) = at[i] ?: continue
                val (bx, by) = at[(i + 1) % at.size] ?: continue
                val ex = bx - ax
                val ey = by - ay
                val t = (((x - ax) * ex + (y - ay) * ey) / max(ex * ex + ey * ey, 1e-6f)).coerceIn(0f, 1f)
                val d = kotlin.math.hypot(x - ax - ex * t, y - ay - ey * t)
                if (d < near) { near = d; best = face }
            }
        }
        return best
    }

    private fun layFace(x: Float, y: Float): Boolean {
        val o = state.selected.singleOrNull() ?: return false
        // The patch under the finger itself. Over a hollow it hangs free, and the model behind it faces any way: asking the
        // model for its side there, as this did, a tap on a patch did nothing or took another.
        val face = LayFlat.hit(camera.ray(x, y, width, height), flatFaces()) ?: faceBeside(x, y)
            ?: pick(x, y)?.takeIf { it.objectId == o.id }?.let { hit -> flatFaces().maxByOrNull { it.normal.dot(hit.normal) }?.takeIf { it.normal.dot(hit.normal) > 0.97f } }
            ?: return false
        val rotation = LayFlat.rotationToLay(face, o.rotation)
        // Laid on a face it's laid on the plate, also when it was held over it.
        editor.edit { p -> p.withObject(o.copy(rotation = rotation, raised = 0f)) }
        haptic(Haptic.SNAP)
        return true
    }

    // --- Camera -------------------------------------------------------------------------------

    fun orbit(dx: Float, dy: Float) { takeOver(); camera = camera.orbit(dx, dy, kotlin.math.min(width, height)) }

    // Every zoom goes into the centre of the view, wherever the fingers are. Two fingers
    // still pan: the pan moves the centre, the pinch only brings it nearer or further.

    /** Two fingers: the plate follows the fingers, and the pinch zooms into the centre of the view. */
    fun panZoom(dx: Float, dy: Float, zoom: Float) {
        takeOver()
        var c = camera.pan(dx, dy, height)
        if (abs(zoom - 1f) > 1e-4f) c = c.zoom(zoom)
        camera = c
    }

    /** Google Maps' one-finger zoom: double tap, hold, drag down to zoom in, up to zoom out. */
    fun mapsZoom(dy: Float) {
        camera = camera.zoom(Math.pow(1.006, dy.toDouble()).toFloat())
    }

    /** A plain double tap: zoom in a step. */
    fun zoomStep() { takeOver(); camera = camera.zoom(1.6f) }

    fun view(v: CameraView) { glide = null; camera = camera.withView(v) }

    /** Orca's zoom to fit: the selection if any, else the plate and its objects. */
    fun zoomToFit() {
        val target = selectionBox() ?: plateBox()
        camera = camera.fit(target, width / max(height, 1f), visibleWidth(), visibleHeight())
    }

    /** Frames the plate the first time the view has a size. */
    fun fitOnce() {
        if (cameraFitted || width < 2f) return
        cameraFitted = true
        camera = camera.fit(plateBox(), width / max(height, 1f), visibleWidth(), visibleHeight())
    }

    /** The part of the view nothing covers, in pixels: the settings sheet below it, the side panel left of it. */
    private var coverLeft = 0f
    private var coverBottom = Float.NaN

    /** The sheet's top or the panel's edge moved: the view's centre follows the part still visible. */
    fun cover(left: Float, bottom: Float) {
        coverLeft = left
        coverBottom = bottom
        val w = max(width, 1f)
        val h = max(height, 1f)
        val b = if (bottom.isNaN()) h else bottom.coerceIn(h * 0.2f, h)
        val l = left.coerceIn(0f, w * 0.8f)
        camera = camera.copy(centreX = l / w, centreY = 1f - b / h)
    }

    /** Frames the whole plate again in what is visible (after the phone turns). */
    fun refit() {
        if (width < 2f) return
        camera = camera.fit(plateBox(), width / max(height, 1f), visibleWidth(), visibleHeight())
    }

    /** The view's new size (a turn of the phone): the centre and the first framing follow. */
    fun resized(w: Float, h: Float) {
        width = w
        height = h
        cover(coverLeft, coverBottom)
        fitOnce()
    }

    private fun visibleWidth(): Float = 1f - coverLeft.coerceIn(0f, width * 0.8f) / max(width, 1f)
    private fun visibleHeight(): Float = if (coverBottom.isNaN()) 1f else coverBottom.coerceIn(height * 0.2f, height) / max(height, 1f)

    private fun plateBox(): Box3 {
        var box = Box3(Vec3(0f, 0f, 0f), Vec3(bed.outline.maxOf { it.x }, bed.outline.maxOf { it.y }, 20f))
        for ((o, m) in objectsWithMeshes()) {
            val b = m.transformedBounds(o.transform(m))
            box = Box3(
                Vec3(minOf(box.min.x, b.min.x), minOf(box.min.y, b.min.y), 0f),
                Vec3(maxOf(box.max.x, b.max.x), maxOf(box.max.y, b.max.y), maxOf(box.max.z, b.max.z)),
            )
        }
        return box
    }

    // --- Dragging objects and handles ---------------------------------------------------------

    private sealed interface Drag
    private class MoveDrag(val start: Vec3, val z: Float, val objects: List<PlateObject>, var axis: Vec3? = null) : Drag
    private class RotateDrag(val handle: Handle, val centre: Vec3, val startAngle: Float, val towardCamera: Boolean, val objects: List<PlateObject>, var snapped: Int? = null) : Drag
    private class TowerDrag(val start: Vec3, val from: Vec2, val footprint: PrimeTower.Footprint) : Drag
    private class ScaleDrag(val handle: Handle, val centre: Vec3, val startX: Float, val startY: Float, val objects: List<PlateObject>, val dir: Pair<Float, Float>?, var snapped: Boolean = false) : Drag

    private var drag: Drag? = null
    private var dragStarted = false
    private var outsideBefore: Set<Long> = emptySet()

    /** A finger went down at ([x], [y]): does it grab a handle or a selected object? */
    fun grab(x: Float, y: Float): Boolean {
        if (looking) return false
        val slop = 28f * density
        handles()?.let { set ->
            val h = set.hit(camera, width, height, x, y, slop)
            if (h != null) {
                activeHandle = h
                drag = startHandleDrag(set, h, x, y)
                return drag != null
            }
        }
        towerHit(x, y)?.let { (t, at) ->
            drag = TowerDrag(Vec3(at.x, at.y, at.z), t.position, t.footprint)
            dragStarted = false
            outsideBefore = emptySet()
            return true
        }
        val hit = pick(x, y) ?: return false
        if (hit.objectId !in state.selection) return false
        val objects = state.selected
        drag = MoveDrag(hit.point, hit.point.z, objects)
        dragStarted = false
        outsideBefore = state.plate.objects.filter { placementOf(it) != Placement.INSIDE }.map { it.id }.toSet()
        return true
    }

    private fun startHandleDrag(set: HandleSet, h: Handle, x: Float, y: Float): Drag? {
        dragStarted = false
        outsideBefore = state.plate.objects.filter { placementOf(it) != Placement.INSIDE }.map { it.id }.toSet()
        val objects = state.selected
        return when (h) {
            Handle.MOVE_X, Handle.MOVE_Y -> {
                val ray = camera.ray(x, y, width, height)
                val p = Picking.intersectPlane(ray, set.centre.z) ?: set.centre
                MoveDrag(p, set.centre.z, objects, axis = h.axis)
            }
            Handle.ROT_X, Handle.ROT_Y, Handle.ROT_Z -> {
                val c = camera.project(set.centre, width, height) ?: return null
                val toward = h.axis!!.dot(camera.eye - set.centre) > 0f
                RotateDrag(h, set.centre, atan2(y - c.second, x - c.first), toward, objects)
            }
            else -> {
                val c = camera.project(set.centre, width, height) ?: return null
                val dir = h.axis?.let { a ->
                    val e = camera.project(set.centre + a * set.size, width, height) ?: return null
                    val dx = e.first - c.first
                    val dy = e.second - c.second
                    val len = hypot(dx, dy).coerceAtLeast(1f)
                    dx / len to dy / len
                }
                ScaleDrag(h, set.centre, x - c.first, y - c.second, objects, dir)
            }
        }
    }

    fun dragTo(x: Float, y: Float) {
        val d = drag ?: return
        val change: (PlateProject) -> PlateProject = when (d) {
            is MoveDrag -> moveChange(d, x, y) ?: return
            is RotateDrag -> rotateChange(d, x, y) ?: return
            is ScaleDrag -> scaleChange(d, x, y) ?: return
            is TowerDrag -> towerChange(d, x, y) ?: return
        }
        editor.drag(started = !dragStarted, change)
        dragStarted = true
        val outsideNow = state.plate.objects.filter { placementOf(it) != Placement.INSIDE }.map { it.id }.toSet()
        if ((outsideNow - outsideBefore).isNotEmpty()) haptic(Haptic.EDGE)
        outsideBefore = outsideNow
    }

    fun endDrag() {
        if (drag != null && dragStarted) editor.endDrag()
        drag = null
        activeHandle = null
        dragLabel = null
        faceCache.clear()
        foundFaces = null
    }

    private fun moveChange(d: MoveDrag, x: Float, y: Float): ((PlateProject) -> PlateProject)? {
        val p = Picking.intersectPlane(camera.ray(x, y, width, height), d.z) ?: return null
        var delta = p - d.start
        d.axis?.let { a -> delta = a * delta.dot(a) }
        // Orca snaps nothing on a free move; the plate's centre is a handy magnet on a phone.
        if (d.objects.size == 1) {
            val o = d.objects[0]
            val centre = Vec2(bed.outline.map { it.x }.average().toFloat(), bed.outline.map { it.y }.average().toFloat())
            val nx = o.position.x + delta.x
            val ny = o.position.y + delta.y
            if (hypot(nx - centre.x, ny - centre.y) < 1.5f) {
                if (dragLabel?.startsWith("Centre") != true) haptic(Haptic.SNAP)
                delta = Vec3(centre.x - o.position.x, centre.y - o.position.y, 0f)
                dragLabel = "Centre of the plate"
                return applyToObjects(d.objects) { it.copy(position = Vec2(it.position.x + delta.x, it.position.y + delta.y)) }
            }
        }
        dragLabel = "X %.1f  Y %.1f mm".format(delta.x, delta.y)
        return applyToObjects(d.objects) { it.copy(position = Vec2(it.position.x + delta.x, it.position.y + delta.y)) }
    }

    private fun rotateChange(d: RotateDrag, x: Float, y: Float): ((PlateProject) -> PlateProject)? {
        val c = camera.project(d.centre, width, height) ?: return null
        var angle = Math.toDegrees((atan2(y - c.second, x - c.first) - d.startAngle).toDouble()).toFloat()
        // Screen y points down: a turn that looks anticlockwise is negative here.
        if (d.towardCamera) angle = -angle
        angle = ((angle + 540f) % 360f) - 180f
        // Orca snaps to 15° steps; here within 3° of one, with a tick.
        val step = (angle / 15f).roundToInt()
        if (abs(angle - step * 15f) < 3f) {
            angle = step * 15f
            if (d.snapped != step) { haptic(Haptic.SNAP); d.snapped = step }
        } else d.snapped = null
        dragLabel = "%s %+.0f°".format(d.handle.name.last(), angle)
        val q = Quat.axisAngle(d.handle.axis!!, Math.toRadians(angle.toDouble()).toFloat())
        return applyToObjects(d.objects) { o ->
            val pos = if (d.handle == Handle.ROT_Z && d.objects.size > 1) {
                val r = q.rotate(Vec3(o.position.x - d.centre.x, o.position.y - d.centre.y, 0f))
                Vec2(d.centre.x + r.x, d.centre.y + r.y)
            } else o.position
            o.copy(rotation = (q * o.rotation).normalized(), position = pos)
        }
    }

    private fun scaleChange(d: ScaleDrag, x: Float, y: Float): ((PlateProject) -> PlateProject)? {
        val c = camera.project(d.centre, width, height) ?: return null
        val nowX = x - c.first
        val nowY = y - c.second
        var factor = if (d.dir == null) {
            hypot(nowX, nowY) / hypot(d.startX, d.startY).coerceAtLeast(1f)
        } else {
            val start = d.startX * d.dir.first + d.startY * d.dir.second
            val now = nowX * d.dir.first + nowY * d.dir.second
            if (abs(start) < 1f) 1f else now / start
        }
        factor = factor.coerceIn(0.01f, 50f)
        // 100 % is sticky, with a tick.
        val total = d.objects.firstOrNull()?.let { o -> axisScale(o, d.handle) * factor } ?: factor
        if (abs(total - 1f) < 0.03f) {
            factor /= total
            if (!d.snapped) { haptic(Haptic.SNAP); d.snapped = true }
        } else d.snapped = false
        dragLabel = "%.0f %%".format((d.objects.firstOrNull()?.let { axisScale(it, d.handle) } ?: 1f) * factor * 100f)
        return applyToObjects(d.objects) { o ->
            val s = o.scale
            o.copy(
                scale = when (d.handle) {
                    Handle.SCALE_X -> Vec3(s.x * factor, s.y, s.z)
                    Handle.SCALE_Y -> Vec3(s.x, s.y * factor, s.z)
                    Handle.SCALE_Z -> Vec3(s.x, s.y, s.z * factor)
                    else -> s * factor
                },
            )
        }
    }

    private fun towerChange(d: TowerDrag, x: Float, y: Float): ((PlateProject) -> PlateProject)? {
        val p = Picking.intersectPlane(camera.ray(x, y, width, height), d.start.z) ?: return null
        val w = bed.outline.maxOf { it.x }
        val dpt = bed.outline.maxOf { it.y }
        // Orca's drag clamp: the tower and its brim stay 1 mm inside the plate.
        val at = PrimeTower.dragClamp(Vec2(d.from.x + p.x - d.start.x, d.from.y + p.y - d.start.y), w, dpt, d.footprint)
        dragLabel = "Purge tower X %.0f  Y %.0f".format(at.x, at.y)
        return { pr -> pr.withPlate(pr.current, pr.currentPlate().copy(wipeTower = at)) }
    }

    /** "Purge tower · 26 × 26 mm": what it is, how big, and that it moves. */
    private fun towerWords(t: TowerPlan): String =
        "Purge tower · %.0f × %.0f mm".format(t.footprint.width, t.footprint.depth)

    private fun axisScale(o: PlateObject, h: Handle): Float = when (h) {
        Handle.SCALE_X -> o.scale.x
        Handle.SCALE_Y -> o.scale.y
        Handle.SCALE_Z -> o.scale.z
        else -> o.scale.x
    }

    /** Applies [f] to [objects] as they were when the drag began (so a drag never compounds). */
    private fun applyToObjects(objects: List<PlateObject>, f: (PlateObject) -> PlateObject): (PlateProject) -> PlateProject = { p ->
        objects.fold(p) { acc, o -> acc.withObject(f(o)) }
    }

    // --- The frame ----------------------------------------------------------------------------

    fun frame(dark: Boolean, bedLook: BedLook, colourOf: (Int) -> Int, preview: PreviewView?, missing: (Int) -> Boolean = { false }): SceneFrame {
        val s = state
        val objects = s.plate.objects.mapNotNull { o ->
            val m = s.meshOf(o) ?: return@mapNotNull null
            val flying = flights?.each?.containsKey(o.id) == true
            if (!flying && known?.contains(o.id) == false) return@mapNotNull null
            DrawObject(
                id = o.id, mesh = m, transform = o.transform(m), argb = colourOf(o.extruder),
                selected = o.id in s.selection, outside = !flying && (placementOf(o) != Placement.INSIDE || !o.printable),
                missing = missing(o.extruder),
            )
        }
        val faces = flatFaces()
        val inScene = if (faces.isEmpty()) Overlay.EMPTY else OverlayBuilder().apply {
            for (f in faces) polygon(f.outline, OrcaLook.FLATTEN)
        }.build()
        val onTop = preview?.let { toolMarker(it) } ?: handles()?.overlay(activeHandle) ?: Overlay.EMPTY
        // The plate's tower, not over a slice's layers (those show the real one).
        val tower = if (preview == null) tower()?.let { TowerLook.of(it, colourOf) } else null
        return SceneFrame(camera, dark, bedLook, objects, inScene, onTop, preview, flights, glide, blank, tower)
    }

    /**
     * Orca's tool marker, so the tool head shows when scrubbing: a small cone whose
     * tip sits where the last move shown ends, about the same size on screen at any zoom.
     */
    private fun toolMarker(v: PreviewView): Overlay? {
        val p = v.preview
        val layer = p.layers.getOrNull(v.maxLayer) ?: return null
        val shown = if (v.movesInTopLayer < 0) layer.moveCount else v.movesInTopLayer.coerceIn(0, layer.moveCount)
        val last = (layer.firstMove + shown - 1).coerceIn(0, p.moveCount - 1)
        // The nozzle on the last line printed, not on a travel or lift to the park position after it.
        var move = last
        while (move > layer.firstMove && !p.isExtrusion(move)) move--
        if (!p.isExtrusion(move)) move = last
        if (p.xyz.size < (move + 1) * 3) return null
        val tip = Vec3(p.xyz[move * 3], p.xyz[move * 3 + 1], p.xyz[move * 3 + 2])
        val h = camera.worldPerPixel(height) * 24f * density
        val r = h * 0.4f
        val top = Vec3(tip.x, tip.y, tip.z + h)
        val b = OverlayBuilder()
        val sides = 20
        for (i in 0 until sides) {
            val a0 = (i * 2.0 * Math.PI / sides).toFloat()
            val a1 = ((i + 1) * 2.0 * Math.PI / sides).toFloat()
            val p0 = Vec3(top.x + kotlin.math.cos(a0) * r, top.y + kotlin.math.sin(a0) * r, top.z)
            val p1 = Vec3(top.x + kotlin.math.cos(a1) * r, top.y + kotlin.math.sin(a1) * r, top.z)
            // A little shading round the cone, so it reads as 3D.
            val shade = 0.62f + 0.38f * (0.5f + 0.5f * kotlin.math.cos(a0 - 0.8f))
            val g = (255 * shade).toInt().coerceIn(0, 255)
            b.triangle(tip, p0, p1, (0xF0 shl 24) or (g shl 16) or (g shl 8) or g)
            b.triangle(top, p1, p0, 0xF0D8D8D8.toInt())
        }
        return b.build()
    }
}
