package dev.skye.orcahandy.app.slicer.view

import dev.skye.orcahandy.core.slicer.preview.Preview
import dev.skye.orcahandy.core.slicer.scene.Flight
import dev.skye.orcahandy.core.slicer.scene.Mat4
import dev.skye.orcahandy.core.slicer.scene.Mesh
import dev.skye.orcahandy.core.slicer.scene.Vec2
import dev.skye.orcahandy.core.slicer.scene.Vec3
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Everything one frame of the 3D view shows. Built on the main thread, drawn on the GL thread. */
class SceneFrame(
    val camera: OrbitCamera,
    val dark: Boolean,
    val bed: BedLook,
    val objects: List<DrawObject>,
    /** Drawn with the scene's depth: lay-flat faces, the prime tower, excluded-area hatching. */
    val inScene: Overlay = Overlay.EMPTY,
    /** Drawn over everything: the handles. */
    val onTop: Overlay = Overlay.EMPTY,
    val preview: PreviewView? = null,
    val flights: Flights? = null,
    /** The camera is on its way here from a file's picture. */
    val glide: CameraGlide? = null,
    /** Nothing but the ground: a file's picture is over it and where it belongs isn't known yet. */
    val blank: Boolean = false,
    /** The purge tower on the plate, drawn as Orca draws it ([TowerLook]); null: none. */
    val tower: TowerLook? = null,
) {
    /** As it is this moment, in a view of [width] by [height]. */
    fun now(width: Float, height: Float): SceneFrame =
        if (glide == null) this else SceneFrame(glide.at(camera, width, height), dark, bed, objects, inScene, onTop, preview, flights, glide, blank, tower)
}

/**
 * The purge tower as OrcaSlicer draws it on the plate before slicing (GLVolumeCollection::load_wipe_tower_preview,
 * 3DScene.cpp): its box cut front to back into one band per filament it primes, each in that filament's colour, all
 * see-through (alpha 0.66, "Orca: make it transparent"), on its brim: a 0.2 mm slab as wide as the printed brim, in the
 * first filament's colour. Lit like the objects.
 */
class TowerLook(val pieces: List<Piece>) {
    /** A box from [min] to [max], 0xAARRGGBB. */
    class Piece(val min: Vec3, val max: Vec3, val argb: Int)

    companion object {
        /** Orca's tower alpha. */
        const val ALPHA = 0.66f

        /** Orca's brim slab height ("one first layer, visual only"). */
        const val BRIM_HEIGHT = 0.2f

        fun of(t: dev.skye.orcahandy.app.slicer.TowerPlan, colourOf: (Int) -> Int): TowerLook? {
            val f = t.footprint
            if (!f.exists || t.extruders.isEmpty()) return null
            val x = t.position.x
            val y = t.position.y
            val h = f.height.coerceAtLeast(0.1f)
            val colours = t.extruders.map { forTower(colourOf(it)) }
            val n = colours.size
            val pieces = ArrayList<Piece>(n + 1)
            if (f.brim > 0f) {
                pieces += Piece(Vec3(x - f.brim, y - f.brim, 0f), Vec3(x + f.width + f.brim, y + f.depth + f.brim, BRIM_HEIGHT), colours.first())
            }
            for ((i, c) in colours.withIndex()) {
                pieces += Piece(Vec3(x, y + f.depth * i / n, 0f), Vec3(x + f.width, y + f.depth * (i + 1) / n, h), c)
            }
            return TowerLook(pieces)
        }

        /**
         * Orca's adjust_color_for_rendering at the tower's alpha: a colour as it is, a black one (every channel under 0.2)
         * lifted to a grey that still shows its shading, the more the clearer it is.
         */
        fun forTower(argb: Int): Int {
            val r = ((argb shr 16) and 0xFF) / 255f
            val g = ((argb shr 8) and 0xFF) / 255f
            val b = (argb and 0xFF) / 255f
            return if (r < 0.2f && g < 0.2f && b < 0.2f) {
                val grey = 0.2f + 0.3f * (1f - ALPHA)
                OrcaLook.argb(ALPHA, grey, grey, grey)
            } else OrcaLook.argb(ALPHA, r, g, b)
        }
    }
}

/**
 * Things on their way to the plate, flown by the view's own thread: whatever the screen is busy with, they don't stutter (the
 * page around them is being built just then). They hang where they start until [go].
 */
class Flights(
    val each: Map<Long, One>,
    /** Android's own animation speed, for filming it slower. */
    val slowed: Float = 1f,
) {
    /** [after]: seconds after the first one. [was]: its colour in its picture, with the picture's light; null when it has none. */
    class One(val flight: Flight, val after: Float, val was: Int?)

    /** When they set off, by System.nanoTime(); 0: not yet. */
    @Volatile var since = 0L
        private set
    /** Told from the view's thread once the first picture with them in it has been drawn. */
    @Volatile var onShown: (() -> Unit)? = null

    fun go() { since = System.nanoTime() }

    val seconds: Float get() = if (since == 0L) 0f else (System.nanoTime() - since) / 1e9f / slowed.coerceAtLeast(0.01f)
    /** From 0 to 1 of [one]'s flight. */
    fun timeOf(one: One): Float = ((seconds - one.after) / Flight.SECONDS).coerceIn(0f, 1f)
    /** How long all of it takes, with the outline coming up after it. */
    val length: Float get() = (each.values.maxOfOrNull { it.after } ?: 0f) + Flight.SECONDS + OUTLINE

    companion object {
        /** Seconds the outline of what's picked takes to come up round what has landed. */
        const val OUTLINE = 0.25f
    }
}

/** The plate: Orca's bed model under a [width] × [depth] printable area from (0, 0). */
class BedLook(val model: Mesh?, val width: Float, val depth: Float, val excluded: List<List<Vec2>> = emptyList())

class DrawObject(
    val id: Long,
    val mesh: Mesh,
    val transform: Mat4,
    /** 0xAARRGGBB, the spool's colour. */
    val argb: Int,
    val selected: Boolean,
    /** Over the plate's edge or in an excluded area: drawn with Orca's warning tint. */
    val outside: Boolean,
    /** Faded (another plate's objects aren't drawn at all; this is for the layer preview's context). */
    val faded: Boolean = false,
    /** Its colour isn't loaded in the printer: a bit see-through until a spool is picked for it. */
    val missing: Boolean = false,
)

/** The layer preview: which moves show. Layers and moves are the slider positions. */
class PreviewView(
    val preview: Preview,
    val minLayer: Int,
    val maxLayer: Int,
    /** How many moves of [maxLayer] show (Orca's horizontal slider); -1 = all. */
    val movesInTopLayer: Int,
    val showTravel: Boolean,
    /** Role numbers hidden from the legend. */
    val hiddenRoles: Set<Int> = emptySet(),
)

/** Coloured triangles and lines in plate coordinates: x, y, z, r, g, b, a per vertex. */
class Overlay(val triangles: FloatArray, val lines: FloatArray) {
    val isEmpty: Boolean get() = triangles.isEmpty() && lines.isEmpty()

    companion object {
        val EMPTY = Overlay(FloatArray(0), FloatArray(0))
    }
}

/** Builds an [Overlay] piece by piece. */
class OverlayBuilder {
    private var tris = FloatArray(1024)
    private var triSize = 0
    private var lines = FloatArray(256)
    private var lineSize = 0

    fun build() = Overlay(tris.copyOf(triSize), lines.copyOf(lineSize))

    private fun pushTri(p: Vec3, c: Int) {
        if (triSize + 7 > tris.size) tris = tris.copyOf(tris.size * 2)
        put(tris, triSize, p, c); triSize += 7
    }

    private fun pushLine(p: Vec3, c: Int) {
        if (lineSize + 7 > lines.size) lines = lines.copyOf(lines.size * 2)
        put(lines, lineSize, p, c); lineSize += 7
    }

    private fun put(a: FloatArray, at: Int, p: Vec3, c: Int) {
        a[at] = p.x; a[at + 1] = p.y; a[at + 2] = p.z
        a[at + 3] = ((c shr 16) and 0xFF) / 255f
        a[at + 4] = ((c shr 8) and 0xFF) / 255f
        a[at + 5] = (c and 0xFF) / 255f
        a[at + 6] = ((c ushr 24) and 0xFF) / 255f
    }

    fun line(a: Vec3, b: Vec3, argb: Int) { pushLine(a, argb); pushLine(b, argb) }

    fun triangle(a: Vec3, b: Vec3, c: Vec3, argb: Int) { pushTri(a, argb); pushTri(b, argb); pushTri(c, argb) }

    fun quad(a: Vec3, b: Vec3, c: Vec3, d: Vec3, argb: Int) { triangle(a, b, c, argb); triangle(a, c, d, argb) }

    /** A convex polygon, as a fan. */
    fun polygon(points: List<Vec3>, argb: Int) {
        for (i in 1 until points.size - 1) triangle(points[0], points[i], points[i + 1], argb)
    }

    /** A box between [min] and [max]. */
    fun box(min: Vec3, max: Vec3, argb: Int) {
        val (x0, y0, z0) = Triple(min.x, min.y, min.z)
        val (x1, y1, z1) = Triple(max.x, max.y, max.z)
        val p = arrayOf(Vec3(x0, y0, z0), Vec3(x1, y0, z0), Vec3(x1, y1, z0), Vec3(x0, y1, z0), Vec3(x0, y0, z1), Vec3(x1, y0, z1), Vec3(x1, y1, z1), Vec3(x0, y1, z1))
        quad(p[0], p[1], p[2], p[3], argb); quad(p[4], p[5], p[6], p[7], argb)
        quad(p[0], p[1], p[5], p[4], argb); quad(p[1], p[2], p[6], p[5], argb)
        quad(p[2], p[3], p[7], p[6], argb); quad(p[3], p[0], p[4], p[7], argb)
    }

    /** A tube from [a] to [b] of [radius], [sides] sided. */
    fun tube(a: Vec3, b: Vec3, radius: Float, argb: Int, sides: Int = 10) {
        val (u, v) = basis((b - a).normalized())
        for (i in 0 until sides) {
            val t0 = 2.0 * PI * i / sides
            val t1 = 2.0 * PI * (i + 1) / sides
            val o0 = u * (cos(t0).toFloat() * radius) + v * (sin(t0).toFloat() * radius)
            val o1 = u * (cos(t1).toFloat() * radius) + v * (sin(t1).toFloat() * radius)
            quad(a + o0, a + o1, b + o1, b + o0, argb)
        }
    }

    /** A cone with its base at [base] and its tip at [tip]. */
    fun cone(base: Vec3, tip: Vec3, radius: Float, argb: Int, sides: Int = 14) {
        val (u, v) = basis((tip - base).normalized())
        for (i in 0 until sides) {
            val t0 = 2.0 * PI * i / sides
            val t1 = 2.0 * PI * (i + 1) / sides
            val p0 = base + u * (cos(t0).toFloat() * radius) + v * (sin(t0).toFloat() * radius)
            val p1 = base + u * (cos(t1).toFloat() * radius) + v * (sin(t1).toFloat() * radius)
            triangle(p0, p1, tip, argb)
            triangle(p1, p0, base, argb)
        }
    }

    /** A flat ring of [radius] around [centre] in the plane with [normal], [width] wide. */
    fun ring(centre: Vec3, normal: Vec3, radius: Float, width: Float, argb: Int, segments: Int = 72) {
        val (u, v) = basis(normal.normalized())
        for (i in 0 until segments) {
            val t0 = 2.0 * PI * i / segments
            val t1 = 2.0 * PI * (i + 1) / segments
            val d0 = u * cos(t0).toFloat() + v * sin(t0).toFloat()
            val d1 = u * cos(t1).toFloat() + v * sin(t1).toFloat()
            val r0 = radius - width / 2f
            val r1 = radius + width / 2f
            quad(centre + d0 * r0, centre + d1 * r0, centre + d1 * r1, centre + d0 * r1, argb)
        }
    }

    companion object {
        /** Two unit vectors at right angles to [n] and to each other. */
        fun basis(n: Vec3): Pair<Vec3, Vec3> {
            val helper = if (kotlin.math.abs(n.z) < 0.9f) Vec3.Z else Vec3.X
            val u = n.cross(helper).normalized()
            return u to n.cross(u).normalized()
        }
    }
}

/** Orca's scene colours (GLCanvas3D, 3DBed, PartPlate, GLGizmoBase), as 0xAARRGGBB. */
object OrcaLook {
    fun background(dark: Boolean) = if (dark) rgb(0.329f, 0.329f, 0.353f) else rgb(0.906f, 0.906f, 0.906f)
    fun bedModel(dark: Boolean) = if (dark) rgb(0.255f, 0.255f, 0.283f) else rgb(0.3255f, 0.337f, 0.337f)
    val PLATE = rgb(0.2666f, 0.2784f, 0.2784f)
    fun gridLine(dark: Boolean) = if (dark) rgb(0.431f, 0.431f, 0.463f) else rgb(0.89f, 0.89f, 0.89f)
    val AXIS_X = 0xFFFF0000.toInt()
    val AXIS_Y = 0xFF00FF00.toInt()
    val AXIS_Z = 0xFF0000FF.toInt()
    val GRABBER = 0xFFFFFFFF.toInt()
    val GRABBER_HOVER = rgb(0.863f, 0.125f, 0.063f)
    val UNIFORM = 0xFF00FFFF.toInt()
    /** Bambu green: the selection outline. */
    val OUTLINE = 0xFF00AE42.toInt()
    val FLATTEN = argb(0.5f, 0.96f, 0.93f, 0.93f)
    val FLATTEN_HOVER = argb(0.75f, 1f, 1f, 1f)
    /** Over the edge: Orca's error red. */
    val OUTSIDE = rgb(0.753f, 0.192f, 0.039f)
    val EXCLUDED = argb(0.6f, 0.75f, 0.75f, 0.75f)

    fun rgb(r: Float, g: Float, b: Float) = argb(1f, r, g, b)
    fun argb(a: Float, r: Float, g: Float, b: Float): Int =
        ((a * 255f + 0.5f).toInt() shl 24) or ((r * 255f + 0.5f).toInt() shl 16) or ((g * 255f + 0.5f).toInt() shl 8) or (b * 255f + 0.5f).toInt()

    /** True when green dominates, so a green outline would be lost against it. */
    fun isGreenish(argb: Int): Boolean {
        val r = (argb shr 16) and 0xFF
        val g = (argb shr 8) and 0xFF
        val b = argb and 0xFF
        return g > 90 && g > r * 1.3f && g > b * 1.3f
    }

    /** Orca's brighten_color(c, 1.25) for selected objects. */
    /** From [a] to [b]. */
    fun between(a: Int, b: Int, t: Float): Int {
        val k = t.coerceIn(0f, 1f)
        fun ch(shift: Int) = (((a shr shift) and 0xFF) + (((b shr shift) and 0xFF) - ((a shr shift) and 0xFF)) * k).toInt() shl shift
        return (0xFF shl 24) or ch(16) or ch(8) or ch(0)
    }

    fun brighten(argb: Int, factor: Float = 1.25f): Int {
        fun ch(shift: Int) = (((argb shr shift) and 0xFF) * factor).toInt().coerceAtMost(255)
        return (argb and 0xFF000000.toInt()) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    /** Orca's adjust_color_for_rendering: very dark spools are lifted so the shading still shows. */
    fun forRendering(argb: Int): Int {
        val r = (argb shr 16) and 0xFF
        val g = (argb shr 8) and 0xFF
        val b = argb and 0xFF
        val luminance = 0.299f * r + 0.587f * g + 0.114f * b
        if (luminance >= 40f) return argb
        val lift = 40 - luminance.toInt()
        return (argb and 0xFF000000.toInt()) or ((r + lift).coerceAtMost(255) shl 16) or ((g + lift).coerceAtMost(255) shl 8) or (b + lift).coerceAtMost(255)
    }
}
