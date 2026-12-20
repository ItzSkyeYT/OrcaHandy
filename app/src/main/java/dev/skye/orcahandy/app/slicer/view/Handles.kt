package dev.skye.orcahandy.app.slicer.view

import dev.skye.orcahandy.core.slicer.scene.Box3
import dev.skye.orcahandy.core.slicer.scene.Vec3
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** The 3D view's tools: Orca's gizmo bar. SELECT is no tool (tap, drag to move, long-press to add). */
enum class Tool(val label: String) { SELECT("Select"), MOVE("Move"), ROTATE("Rotate"), SCALE("Scale"), LAY_FLAT("Lay on face") }

enum class Handle(val axis: Vec3?) {
    MOVE_X(Vec3.X), MOVE_Y(Vec3.Y),
    ROT_X(Vec3.X), ROT_Y(Vec3.Y), ROT_Z(Vec3.Z),
    SCALE_X(Vec3.X), SCALE_Y(Vec3.Y), SCALE_Z(Vec3.Z), SCALE_ALL(null),
}

/**
 * Where a tool's handles are for the selection: around [box]'s centre, [size] mm across. Like Orca's
 * gizmos: X red, Y green, Z blue, white grabbers that turn orange-red while held.
 */
class HandleSet(val tool: Tool, val box: Box3, val size: Float) {
    val centre: Vec3 get() = box.center

    private fun axisColour(a: Vec3): Int = when {
        a.x > 0.5f -> OrcaLook.AXIS_X
        a.y > 0.5f -> OrcaLook.AXIS_Y
        else -> OrcaLook.AXIS_Z
    }

    fun overlay(active: Handle?): Overlay {
        val b = OverlayBuilder()
        when (tool) {
            Tool.MOVE -> for (h in listOf(Handle.MOVE_X, Handle.MOVE_Y)) {
                val a = h.axis!!
                val c = if (h == active) OrcaLook.GRABBER_HOVER else axisColour(a)
                val start = centre + a * (size * 0.15f)
                val neck = centre + a * size
                b.tube(start, neck, size * 0.025f, c)
                b.cone(neck, neck + a * (size * 0.22f), size * 0.075f, c)
            }
            Tool.ROTATE -> for (h in listOf(Handle.ROT_X, Handle.ROT_Y, Handle.ROT_Z)) {
                val a = h.axis!!
                b.ring(centre, a, size, size * if (h == active) 0.07f else 0.04f, if (h == active) OrcaLook.GRABBER_HOVER else axisColour(a))
            }
            Tool.SCALE -> {
                val half = box.size * 0.5f
                for (h in listOf(Handle.SCALE_X, Handle.SCALE_Y, Handle.SCALE_Z)) {
                    val a = h.axis!!
                    val p = grabber(h)
                    b.tube(centre, p, size * 0.012f, axisColour(a))
                    val r = size * 0.07f
                    b.box(p - Vec3(r, r, r), p + Vec3(r, r, r), if (h == active) OrcaLook.GRABBER_HOVER else OrcaLook.GRABBER)
                }
                val p = grabber(Handle.SCALE_ALL)
                val r = size * 0.085f
                b.box(p - Vec3(r, r, r), p + Vec3(r, r, r), if (active == Handle.SCALE_ALL) OrcaLook.GRABBER_HOVER else OrcaLook.UNIFORM)
                // The box being scaled, as thin lines (Orca draws the selection's bounding box).
                val lo = centre - half
                val hi = centre + half
                val corners = listOf(
                    Vec3(lo.x, lo.y, lo.z), Vec3(hi.x, lo.y, lo.z), Vec3(hi.x, hi.y, lo.z), Vec3(lo.x, hi.y, lo.z),
                    Vec3(lo.x, lo.y, hi.z), Vec3(hi.x, lo.y, hi.z), Vec3(hi.x, hi.y, hi.z), Vec3(lo.x, hi.y, hi.z),
                )
                val edges = listOf(0 to 1, 1 to 2, 2 to 3, 3 to 0, 4 to 5, 5 to 6, 6 to 7, 7 to 4, 0 to 4, 1 to 5, 2 to 6, 3 to 7)
                for ((i, j) in edges) b.line(corners[i], corners[j], OrcaLook.UNIFORM)
            }
            Tool.SELECT, Tool.LAY_FLAT -> Unit
        }
        return b.build()
    }

    /** A scale grabber's position: just outside the box on its axis, or the top corner for uniform scale. */
    fun grabber(h: Handle): Vec3 {
        val half = box.size * 0.5f
        val gap = size * 0.18f
        return when (h) {
            Handle.SCALE_X -> centre + Vec3(half.x + gap, 0f, 0f)
            Handle.SCALE_Y -> centre + Vec3(0f, half.y + gap, 0f)
            Handle.SCALE_Z -> centre + Vec3(0f, 0f, half.z + gap)
            else -> centre + half + Vec3(gap * 0.7f, gap * 0.7f, gap * 0.7f)
        }
    }

    /** The handle under a finger at ([x], [y]) px, within [slop] px, nearest first. */
    fun hit(camera: OrbitCamera, w: Float, h: Float, x: Float, y: Float, slop: Float): Handle? {
        fun screen(p: Vec3) = camera.project(p, w, h)
        var best: Handle? = null
        var bestD = slop
        fun consider(handle: Handle, d: Float) { if (d < bestD) { bestD = d; best = handle } }
        when (tool) {
            Tool.MOVE -> for (handle in listOf(Handle.MOVE_X, Handle.MOVE_Y)) {
                val a = screen(centre + handle.axis!! * (size * 0.15f)) ?: continue
                val bpt = screen(centre + handle.axis * (size * 1.22f)) ?: continue
                consider(handle, segmentDistance(x, y, a, bpt))
            }
            Tool.ROTATE -> for (handle in listOf(Handle.ROT_X, Handle.ROT_Y, Handle.ROT_Z)) {
                val (u, v) = OverlayBuilder.basis(handle.axis!!)
                var prev: Pair<Float, Float>? = null
                for (i in 0..48) {
                    val t = 2.0 * PI * i / 48
                    val p = screen(centre + u * (cos(t).toFloat() * size) + v * (sin(t).toFloat() * size))
                    if (p != null && prev != null) consider(handle, segmentDistance(x, y, prev, p))
                    prev = p
                }
            }
            Tool.SCALE -> for (handle in listOf(Handle.SCALE_X, Handle.SCALE_Y, Handle.SCALE_Z, Handle.SCALE_ALL)) {
                val p = screen(grabber(handle)) ?: continue
                consider(handle, hypot(x - p.first, y - p.second) * 0.85f)
            }
            Tool.SELECT, Tool.LAY_FLAT -> Unit
        }
        return best
    }

    companion object {
        fun segmentDistance(x: Float, y: Float, a: Pair<Float, Float>, b: Pair<Float, Float>): Float {
            val dx = b.first - a.first
            val dy = b.second - a.second
            val len2 = dx * dx + dy * dy
            val t = if (len2 < 1e-6f) 0f else (((x - a.first) * dx + (y - a.second) * dy) / len2).coerceIn(0f, 1f)
            return hypot(x - (a.first + t * dx), y - (a.second + t * dy))
        }
    }
}
