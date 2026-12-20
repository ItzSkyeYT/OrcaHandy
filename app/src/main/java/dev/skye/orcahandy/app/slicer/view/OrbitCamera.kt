package dev.skye.orcahandy.app.slicer.view

import dev.skye.orcahandy.core.slicer.scene.Box3
import dev.skye.orcahandy.core.slicer.scene.Mat4
import dev.skye.orcahandy.core.slicer.scene.Ray
import dev.skye.orcahandy.core.slicer.scene.Vec3
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/** OrcaSlicer's standard views, with its angles (Camera::select_view): Iso looks from the front left, 45° up. */
enum class CameraView(val label: String, val azimuth: Float, val elevation: Float) {
    ISO("Iso", 225f, 45f),
    TOP("Top", 270f, 90f),
    BOTTOM("Bottom", 270f, -90f),
    FRONT("Front", 270f, 0f),
    REAR("Rear", 90f, 0f),
    LEFT("Left", 180f, 0f),
    RIGHT("Right", 0f, 0f),
}

/**
 * The 3D view's camera: it circles [target] at [distance], [azimuth] degrees around Z from +X and
 * [elevation] degrees above the plate. Immutable, so a gesture makes a new one.
 */
data class OrbitCamera(
    val target: Vec3 = Vec3(128f, 128f, 0f),
    val distance: Float = 520f,
    val azimuth: Float = CameraView.ISO.azimuth,
    val elevation: Float = CameraView.ISO.elevation,
    val fovDeg: Float = 35f,
    /**
     * Where the view's centre sits, in clip space (-1 to 1 each way): the middle of the part of the
     * screen nothing covers, so with the settings sheet half open the plate sits above it, not under it.
     */
    val centreX: Float = 0f,
    val centreY: Float = 0f,
) {
    private fun rad(deg: Float) = Math.toRadians(deg.toDouble()).toFloat()

    val eye: Vec3
        get() {
            val az = rad(azimuth)
            val el = rad(elevation)
            return Vec3(
                target.x + distance * cos(el) * cos(az),
                target.y + distance * cos(el) * sin(az),
                target.z + distance * sin(el),
            )
        }

    /** The camera's up, so looking straight down or up still has one (Top's up is +Y, as in Orca). */
    val up: Vec3
        get() {
            val az = rad(azimuth)
            val el = rad(elevation)
            return Vec3(-sin(el) * cos(az), -sin(el) * sin(az), cos(el))
        }

    fun view(): Mat4 = Mat4.lookAt(eye, target, up)

    fun projection(aspect: Float): Mat4 {
        val near = max(1f, distance * 0.02f)
        val far = distance * 4f + 2000f
        val p = Mat4.perspective(fovDeg, aspect, near, far)
        if (centreX == 0f && centreY == 0f) return p
        // A lens shift: every point moves by the same amount on screen, so the view's centre moves.
        val m = p.m.copyOf()
        for (col in 0 until 4) {
            m[col * 4] += centreX * m[col * 4 + 3]
            m[col * 4 + 1] += centreY * m[col * 4 + 3]
        }
        return Mat4(m)
    }

    /**
     * One finger: around the target. Right turns the plate right; down looks more from above. A swipe
     * across [spanPx] (the view's shorter side) turns it 330°: faster than before (looking around felt slow
     * once the view filled the screen and the old rate went by its height).
     */
    fun orbit(dxPx: Float, dyPx: Float, spanPx: Float): OrbitCamera {
        val degPerPx = 330f / max(spanPx, 1f)
        val az = ((azimuth - dxPx * degPerPx) % 360f + 360f) % 360f
        val el = (elevation + dyPx * degPerPx).coerceIn(-90f, 90f)
        return copy(azimuth = az, elevation = el)
    }

    /** Two fingers: the plate follows the fingers. */
    fun pan(dxPx: Float, dyPx: Float, heightPx: Float): OrbitCamera {
        val worldPerPx = 2f * distance * tan(rad(fovDeg) / 2f) / max(heightPx, 1f)
        val forward = (target - eye).normalized()
        val right = forward.cross(up).normalized()
        val shift = right * (-dxPx * worldPerPx) + up * (dyPx * worldPerPx)
        return copy(target = clampTarget(target + shift))
    }

    /**
     * [factor] > 1 zooms in. Always into the centre of the view: only the distance to [target]
     * changes, never where the fingers are (zooming towards the fingers made it complicated).
     */
    fun zoom(factor: Float): OrbitCamera =
        copy(distance = (distance / factor).coerceIn(MIN_DISTANCE, MAX_DISTANCE))

    fun withView(view: CameraView): OrbitCamera = copy(azimuth = view.azimuth, elevation = view.elevation)

    /**
     * Frames [box] like Orca's zoom to fit (margin 1.025), in the part of the view nothing covers:
     * [visibleWidth] and [visibleHeight] are its share of the view (1 = all of it).
     */
    fun fit(box: Box3, aspect: Float, visibleWidth: Float = 1f, visibleHeight: Float = 1f): OrbitCamera {
        if (box == Box3.EMPTY) return this
        val radius = max(box.size.length() / 2f, 5f)
        val t = tan(rad(fovDeg) / 2f)
        val vfov = 2f * kotlin.math.atan(t * visibleHeight.coerceIn(0.2f, 1f))
        val hfov = 2f * kotlin.math.atan(t * aspect * visibleWidth.coerceIn(0.2f, 1f))
        val half = min(vfov, hfov) / 2f
        val d = radius / sin(half) * 1.025f
        return copy(target = box.center, distance = d.coerceIn(MIN_DISTANCE, MAX_DISTANCE))
    }

    /** The ray under a screen point, from the camera into the scene. */
    fun ray(x: Float, y: Float, width: Float, height: Float): Ray {
        val inv = (projection(width / max(height, 1f)) * view()).inverse().m
        val nx = 2f * x / max(width, 1f) - 1f
        val ny = 1f - 2f * y / max(height, 1f)
        val near = unproject(inv, nx, ny, -1f)
        val far = unproject(inv, nx, ny, 1f)
        return Ray(near, (far - near).normalized())
    }

    /** Where a world point lands on screen, in pixels, or null behind the camera. */
    fun project(p: Vec3, width: Float, height: Float): Pair<Float, Float>? {
        val m = (projection(width / max(height, 1f)) * view()).m
        val cx = m[0] * p.x + m[4] * p.y + m[8] * p.z + m[12]
        val cy = m[1] * p.x + m[5] * p.y + m[9] * p.z + m[13]
        val cw = m[3] * p.x + m[7] * p.y + m[11] * p.z + m[15]
        if (cw <= 1e-4f) return null
        return ((cx / cw + 1f) / 2f * width) to ((1f - cy / cw) / 2f * height)
    }

    /** Millimetres per pixel at the target's depth: how far a finger moves things. */
    fun worldPerPixel(heightPx: Float): Float = 2f * distance * tan(rad(fovDeg) / 2f) / max(heightPx, 1f)

    private fun unproject(inv: FloatArray, x: Float, y: Float, z: Float): Vec3 {
        val ox = inv[0] * x + inv[4] * y + inv[8] * z + inv[12]
        val oy = inv[1] * x + inv[5] * y + inv[9] * z + inv[13]
        val oz = inv[2] * x + inv[6] * y + inv[10] * z + inv[14]
        val ow = inv[3] * x + inv[7] * y + inv[11] * z + inv[15]
        val w = if (kotlin.math.abs(ow) < 1e-9f) 1f else ow
        return Vec3(ox / w, oy / w, oz / w)
    }

    /** Keeps the target near the plate, so a wild pan can't lose it (Orca's validate_target, roughly). */
    private fun clampTarget(t: Vec3): Vec3 = Vec3(t.x.coerceIn(-400f, 656f), t.y.coerceIn(-400f, 656f), t.z.coerceIn(-200f, 500f))

    companion object {
        const val MIN_DISTANCE = 15f
        const val MAX_DISTANCE = 3000f

        /** The view rotation only (for the view cube). */
        fun rotationOnly(camera: OrbitCamera): Mat4 = OrbitCamera(Vec3.ZERO, 1f, camera.azimuth, camera.elevation).view()

        fun lengthOf(x: Float, y: Float) = sqrt(x * x + y * y)
    }
}

/**
 * The view as it starts when a file is opened from its picture: the same thing from the same side, as big and in the same
 * place, and without perspective, which the picture hasn't either. From there it moves the little way to where it stays: the
 * same side and size, in the middle of what's free, with the view's own perspective. Worked out for each picture by the
 * view's own thread, so nothing the screen is busy with makes it stutter.
 *
 * [x], [y]: in the view, in pixels, the middle of what's in the picture; [scale]: its pixels to a mm. It waits at its start until [go].
 */
class CameraGlide(val frame: dev.skye.orcahandy.core.slicer.scene.PictureFrame, private val x: Float, private val y: Float, private val scale: Float, private val slowed: Float = 1f, /** Of a slice's layers, not of a model. */ val ofLayers: Boolean = false) {
    @Volatile private var since = 0L
    /** Told from the view's thread once the first picture with it has been drawn. */
    @Volatile var onShown: (() -> Unit)? = null
    fun go() { since = System.nanoTime() }

    val seconds: Float get() = if (since == 0L) 0f else (System.nanoTime() - since) / 1e9f / slowed.coerceAtLeast(0.01f)
    val arrived: Boolean get() = seconds >= SECONDS
    /** How much of the plate is there: it comes up under the model. */
    val plate: Float get() = (seconds / 0.35f).coerceIn(0f, 1f)

    /** The camera now, on its way to [rest], in a view of [width] by [height]. */
    fun at(rest: OrbitCamera, width: Float, height: Float, seconds: Float = this.seconds): OrbitCamera {
        val t = (seconds / SECONDS).coerceIn(0f, 1f)
        if (t >= 1f) return rest
        val e = t * t * t * (t * (t * 6f - 15f) + 10f)
        val h = max(height, 1f)
        fun tanHalf(deg: Float) = tan(Math.toRadians(deg / 2.0)).toFloat()
        // As big as in the picture, going over in equal ratios; and from hardly any perspective to the view's own.
        val from = scale
        val to = h / 2f / (rest.distance * tanHalf(rest.fovDeg))
        val now = Math.exp(Math.log(from.toDouble()) + (Math.log(to.toDouble()) - Math.log(from.toDouble())) * e).toFloat()
        val open = tanHalf(FLAT) + (tanHalf(rest.fovDeg) - tanHalf(FLAT)) * e
        // The middle of the picture, from where it is to where the resting view has it.
        val middleX = (rest.centreX + 1f) / 2f * width
        val middleY = (1f - rest.centreY) / 2f * height
        val end = rest.project(frame.anchor, width, height) ?: (middleX to middleY)
        val sx = x + (end.first - x) * e
        val sy = y + (end.second - y) * e
        val forward = (rest.target - rest.eye).normalized()
        val right = forward.cross(rest.up).normalized()
        return rest.copy(
            target = frame.anchor - right * ((sx - middleX) / now) + rest.up * ((sy - middleY) / now),
            distance = h / 2f / (now * open),
            fovDeg = Math.toDegrees(2.0 * Math.atan(open.toDouble())).toFloat(),
        )
    }

    companion object {
        const val SECONDS = 0.7f
        /** Degrees: next to no perspective. */
        private const val FLAT = 2f
    }
}
