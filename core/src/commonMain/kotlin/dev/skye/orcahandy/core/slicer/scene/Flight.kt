package dev.skye.orcahandy.core.slicer.scene

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * A model on its way from its [MeshPicture] to its place on the plate, sliding in from the preview into the slicer. It
 * isn't the picture that flies: at the start the 3D model itself hangs before the camera, as big and at the same angle as
 * in the picture, and as flat ([pressed]), so one can take the other's place unseen. From there to the plate it's one
 * movement, slow off the mark and slow to its rest (one that stopped and then hopped wasn't smooth enough).
 *
 * [plate]: where it goes ([PlateObject.transform]). [centreX], [centreY], [side]: the square picture on the screen, in
 * pixels of the 3D view; [view] and [fovDeg] its camera, [height] its height, [ray] the direction from the eye through the
 * picture's middle.
 */
class Flight private constructor(
    private val anchor: Vec3,
    private val from: Vec3,
    private val to: Vec3,
    private val turn: Quat,
    private val scale: Float,
    private val linear: Mat4,
    private val lift: Float,
    private val ray: Vec3?,
) {
    /** How far along it is at [t], 0 to 1 of [SECONDS]. */
    fun along(t: Float): Float = ease(t.coerceIn(0f, 1f))

    /** Where it is at [t]. At 1 it's exactly where it belongs. */
    fun at(t: Float): Mat4 {
        val end = Mat4.translation(to) * linear * Mat4.translation(-anchor.x, -anchor.y, -anchor.z)
        if (t >= 1f) return end
        val fly = along(t)
        val place = place(fly)
        val size = scale + (1f - scale) * fly
        return Mat4.translation(place) * Mat4.rotation(between(turn, Quat.IDENTITY, fly)) * Mat4.scale(size, size, size) * linear *
            Mat4.translation(-anchor.x, -anchor.y, -anchor.z)
    }

    private fun place(fly: Float): Vec3 {
        val p = from + (to - from) * fly
        // Over its place a little before it's down, so it comes from above and not through its neighbours.
        return Vec3(p.x, p.y, p.z + lift * 4f * fly * (1f - fly))
    }

    /**
     * What to put over [at] when it's drawn: squeezed flat along the line of sight, as a picture is. The camera sees
     * perspective and the picture has none, so without it the model's near side would jump out when it takes over.
     */
    fun pressed(t: Float): Mat4? {
        val sight = ray ?: return null
        val fly = along(t)
        // Round again by a third of the way, long before it's near anything.
        val depth = (fly / 0.35f).coerceIn(0f, 1f).let { it * it * (3f - 2f * it) }
        if (depth >= 1f) return null
        val c = place(fly)
        val k = (1f - depth) * 0.96f
        val x = sight.x; val y = sight.y; val z = sight.z
        // p - k (p - c)·r r
        val flat = Mat4(floatArrayOf(1f - k * x * x, -k * y * x, -k * z * x, 0f, -k * x * y, 1f - k * y * y, -k * z * y, 0f, -k * x * z, -k * y * z, 1f - k * z * z, 0f, 0f, 0f, 0f, 1f))
        return Mat4.translation(c) * flat * Mat4.translation(-c.x, -c.y, -c.z)
    }

    companion object {
        const val SECONDS = 0.8f
        /** When it's down, to the eye: the rest of the time it only settles. */
        const val LANDS = 0.82f

        /** Still at both ends, with most of the way behind it at half time: no jolt where it takes over, none where it stops. */
        fun ease(t: Float): Float {
            // Smootherstep over a clock that runs ahead a little.
            val k = 1f - (1f - t) * (1f - t * 0.45f)
            return (k * k * k * (k * (k * 6f - 15f) + 10f)).coerceIn(0f, 1f)
        }

        fun fromPicture(
            mesh: Mesh, rotation: Quat, plate: Mat4, centreX: Float, centreY: Float, side: Float,
            view: Mat4, eye: Vec3, ray: Vec3, fovDeg: Float, height: Float, distance: Float,
        ): Flight {
            val picture = Mat4.lookAt(MeshPicture.VIEW_DIR, Vec3.ZERO, Vec3.Z)
            val box = mesh.convexHull().let { if (it.triangleCount > 0) it else mesh }.transformedBounds(picture)
            val extent = max(box.size.x, box.size.y).takeIf { it > 0f } ?: 1f
            val toPicture = quatOf(picture)
            // The point of the model that's in the middle of the picture.
            val anchor = toPicture.inverse().rotate(box.center)
            val pxPerMm = side * (1f - 2f * MeshPicture.MARGIN) / extent
            // Near the camera, before everything else.
            val depth = distance * 0.42f
            val fromView = quatOf(view).inverse()
            val ahead = fromView.rotate(Vec3(0f, 0f, -1f))
            val from = eye + ray * (depth / max(ray.dot(ahead), 0.2f))
            val mmPerPxThere = 2f * depth * tan(fovDeg * PI.toFloat() / 360f) / max(height, 1f)
            // Off the middle of the view a thing is seen a little from the side: turned back by as much.
            val turn = (Quat.between(ahead, ray) * fromView * toPicture * rotation.inverse()).normalized()
            val linear = Mat4(plate.m.copyOf().also { it[12] = 0f; it[13] = 0f; it[14] = 0f })
            return Flight(anchor, from, plate.transformPoint(anchor), turn, pxPerMm * mmPerPxThere, linear, lift(plate, mesh), ray.normalized())
        }

        /** Staying where it is, for a model that's already seen as in its picture: only its light and colour change. */
        fun still(mesh: Mesh, plate: Mat4): Flight {
            val anchor = mesh.bounds.center
            val at = plate.transformPoint(anchor)
            return Flight(anchor, at, at, Quat.IDENTITY, 1f, Mat4(plate.m.copyOf().also { it[12] = 0f; it[13] = 0f; it[14] = 0f }), 0f, null)
        }

        /** With no picture to come from: out of nothing a little above its place, and down onto it. */
        fun drop(mesh: Mesh, plate: Mat4): Flight {
            val anchor = mesh.bounds.center
            val to = plate.transformPoint(anchor)
            val linear = Mat4(plate.m.copyOf().also { it[12] = 0f; it[13] = 0f; it[14] = 0f })
            val lift = lift(plate, mesh)
            return Flight(anchor, to + Vec3(0f, 0f, lift * 1.4f), to, Quat.IDENTITY, 0.02f, linear, lift * 0.2f, null)
        }

        private fun lift(plate: Mat4, mesh: Mesh): Float {
            val size = mesh.transformedBounds(plate).size
            return min(max(size.length() * 0.35f, 14f), 60f)
        }

        private fun tan(a: Float) = sin(a) / cos(a)

        /** The rotation in the upper left of [m] (no scale in it). */
        internal fun quatOf(m: Mat4): Quat {
            val a = m.m
            val r00 = a[0]; val r11 = a[5]; val r22 = a[10]
            val trace = r00 + r11 + r22
            return when {
                trace > 0f -> { val s = sqrt(trace + 1f) * 2f; Quat((a[6] - a[9]) / s, (a[8] - a[2]) / s, (a[1] - a[4]) / s, s / 4f) }
                r00 > r11 && r00 > r22 -> { val s = sqrt(1f + r00 - r11 - r22) * 2f; Quat(s / 4f, (a[4] + a[1]) / s, (a[8] + a[2]) / s, (a[6] - a[9]) / s) }
                r11 > r22 -> { val s = sqrt(1f + r11 - r00 - r22) * 2f; Quat((a[4] + a[1]) / s, s / 4f, (a[9] + a[6]) / s, (a[8] - a[2]) / s) }
                else -> { val s = sqrt(1f + r22 - r00 - r11) * 2f; Quat((a[8] + a[2]) / s, (a[9] + a[6]) / s, s / 4f, (a[1] - a[4]) / s) }
            }.normalized()
        }

        /** From [a] to [b] the short way round, evenly. */
        internal fun between(a: Quat, b: Quat, t: Float): Quat {
            val d0 = a.dot(b)
            val e = if (d0 < 0f) Quat(-b.x, -b.y, -b.z, -b.w) else b
            val d = abs(d0).coerceAtMost(1f)
            val (p, q) = if (d > 0.9995f) (1f - t) to t else {
                val angle = kotlin.math.acos(d)
                val s = sin(angle)
                sin((1f - t) * angle) / s to sin(t * angle) / s
            }
            return Quat(a.x * p + e.x * q, a.y * p + e.y * q, a.z * p + e.z * q, a.w * p + e.w * q).normalized()
        }
    }
}
