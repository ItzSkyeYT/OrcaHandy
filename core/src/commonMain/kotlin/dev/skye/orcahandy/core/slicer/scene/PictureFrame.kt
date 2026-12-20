package dev.skye.orcahandy.core.slicer.scene

import dev.skye.orcahandy.core.slicer.preview.Preview
import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** Where a picture is taken from, as the 3D view's camera says it: degrees round Z from +X, and over the plate. */
class PictureSide(val azimuth: Float, val elevation: Float) {
    private val a = azimuth * PI / 180.0
    private val e = elevation * PI / 180.0
    /** Towards the eye, and the picture's right and up, in the plate's own directions. */
    val back = Vec3((cos(e) * cos(a)).toFloat(), (cos(e) * sin(a)).toFloat(), sin(e).toFloat())
    val right = Vec3((-sin(a)).toFloat(), cos(a).toFloat(), 0f)
    val up = Vec3((-sin(e) * cos(a)).toFloat(), (-sin(e) * sin(a)).toFloat(), cos(e).toFloat())

    companion object {
        /** This app's own pictures ([MeshPicture]). */
        val OURS = MeshPicture.VIEW_DIR.let { PictureSide(((atan2(it.y.toDouble(), it.x.toDouble()) * 180.0 / PI + 360.0) % 360.0).toFloat(), (asin(it.z.toDouble()) * 180.0 / PI).toFloat()) }
        /** Those OrcaSlicer and Bambu Studio put in a file: their "iso" view (Camera::set_default_orientation), without perspective. */
        val ORCA = PictureSide(225f, 45f)
    }
}

/**
 * What a picture shows, in the plate's own places: [anchor] is in the very middle of what's in it, which is [width] by [height]
 * mm seen from [side]. With it the 3D view can be set to show the same thing at the same size from the same side,
 * exactly like the picture.
 */
class PictureFrame(val anchor: Vec3, val width: Float, val height: Float, val side: PictureSide = PictureSide.OURS) {
    /** Pixels to a mm in one of this app's own square pictures [side] wide. */
    fun scale(side: Float): Float = side * (1f - 2f * MeshPicture.MARGIN) / max(max(width, height), 0.1f)

    /** Pixels to a mm where it's [across] by [tall] pixels. */
    fun scale(across: Float, tall: Float): Float = if (width >= height) across / max(width, 0.1f) else tall / max(height, 0.1f)

    companion object {
        private class Ends { var low = Float.MAX_VALUE; var high = -Float.MAX_VALUE; fun add(a: Float, b: Float) { if (a < low) low = a; if (b > high) high = b } }

        private fun frame(x: Ends, y: Ends, z: Ends, side: PictureSide): PictureFrame? {
            if (x.high < x.low) return null
            val middle = side.right * ((x.low + x.high) / 2f) + side.up * ((y.low + y.high) / 2f) + side.back * ((z.low + z.high) / 2f)
            return PictureFrame(middle, x.high - x.low, y.high - y.low, side)
        }

        fun of(things: List<Pair<Mesh, Mat4>>, side: PictureSide = PictureSide.OURS): PictureFrame? {
            val x = Ends(); val y = Ends(); val z = Ends()
            for ((mesh, at) in things) {
                // Its hull reaches as far as it does, with far fewer corners.
                val p = mesh.convexHull().let { if (it.triangleCount > 0) it else mesh }.positions
                for (i in p.indices step 3) {
                    val v = at.transformPoint(Vec3(p[i], p[i + 1], p[i + 2]))
                    v.dot(side.right).let { x.add(it, it) }
                    v.dot(side.up).let { y.add(it, it) }
                    v.dot(side.back).let { z.add(it, it) }
                }
            }
            return frame(x, y, z, side)
        }

        /** Of a slice: the model in it, without skirt, brim, supports, tower and what the machine does before and after. */
        fun of(p: Preview, side: PictureSide = PictureSide.OURS): PictureFrame? {
            val counts = modelRoles(p)
            val x = Ends(); val y = Ends(); val z = Ends()
            val right = side.right; val up = side.up; val back = side.back
            val upAcross = sqrt(up.x * up.x + up.y * up.y)
            val backAcross = sqrt(back.x * back.x + back.y * back.y)
            for (i in 1 until p.moveCount) {
                if (!p.isExtrusion(i) || !counts[p.roleOf(i)]) continue
                val r = p.widthOf(i) / 2f
                val h = p.heightOf(i)
                for (e in i - 1..i) {
                    // A line's middle, as wide as it is all round, from its top down.
                    val px = p.xyz[e * 3]; val py = p.xyz[e * 3 + 1]; val pz = p.xyz[e * 3 + 2]
                    val a = px * right.x + py * right.y
                    x.add(a - r, a + r)
                    val b = px * up.x + py * up.y + pz * up.z
                    y.add(b - r * upAcross - h * up.z, b + r * upAcross)
                    val c = px * back.x + py * back.y + pz * back.z
                    z.add(c - r * backAcross - h * back.z, c + r * backAcross)
                }
            }
            return frame(x, y, z, side)
        }

        private val SKIN = setOf(2, 3, 6, 7, 8, 15)
        private val NOT_THE_MODEL = setOf(10, 11, 12, 13, 14, 17, 18)

        /** The line types that are the model's outside; of a file without those, all that can be the model. */
        internal fun modelRoles(p: Preview): BooleanArray {
            val has = BooleanArray(256)
            for (i in 1 until p.moveCount) if (p.isExtrusion(i)) has[p.roleOf(i)] = true
            val skin = SKIN.any { has[it] }
            return BooleanArray(256) { if (skin) it in SKIN else it !in NOT_THE_MODEL }
        }
    }
}

/** What's in a picture with nothing behind it: where, in its own pixels, and its outline on a coarse grid. */
class PictureOutline private constructor(val left: Float, val top: Float, val right: Float, val bottom: Float, private val cells: Cells) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top

    /**
     * What this is a picture of, when [things] (or a slice's lines) look like it from one of the sides pictures are taken from;
     * null for a picture from somewhere else, or of something else.
     */
    fun match(things: List<Pair<Mesh, Mat4>>): PictureFrame? = best(things)?.let { PictureFrame.of(things, it) }
    fun match(p: Preview): PictureFrame? = best(p)?.let { PictureFrame.of(p, it) }

    private fun best(things: List<Pair<Mesh, Mat4>>) = SIDES.map { it to likeness(things, it) }.maxBy { it.second }.takeIf { it.second >= ALIKE }?.first
    private fun best(p: Preview) = PictureFrame.modelRoles(p).let { roles -> SIDES.map { it to likeness(p, it, roles) } }.maxBy { it.second }.takeIf { it.second >= ALIKE }?.first

    /** 0 to 1: how much of either outline is in the other, a cell's difference at the edge allowed. */
    fun likeness(things: List<Pair<Mesh, Mat4>>, side: PictureSide): Float {
        val points = Points(side)
        for ((mesh, at) in things) {
            val p = mesh.positions
            val size = max(mesh.transformedBounds(at).size.length(), 1e-3f)
            val skip = max(1, mesh.triangleCount / MOST)
            for (t in 0 until mesh.triangleCount step skip) {
                val i = t * 9
                val a = at.transformPoint(Vec3(p[i], p[i + 1], p[i + 2]))
                val b = at.transformPoint(Vec3(p[i + 3], p[i + 4], p[i + 5])) - a
                val c = at.transformPoint(Vec3(p[i + 6], p[i + 7], p[i + 8])) - a
                val n = ceil(max(b.length(), max(c.length(), (c - b).length())) / size * N * 1.5f).toInt().coerceIn(1, 2 * N)
                for (u in 0..n) for (v in 0..n - u) points.add(a + b * (u / n.toFloat()) + c * (v / n.toFloat()))
            }
        }
        return points.cells()?.likeness(cells) ?: 0f
    }

    fun likeness(p: Preview, side: PictureSide, roles: BooleanArray = PictureFrame.modelRoles(p)): Float {
        val points = Points(side)
        var reach = 1f
        for (pass in 0..1) {
            val skip = max(1, p.moveCount / (if (pass == 0) 2_000 else MOST))
            for (i in 1 until p.moveCount step skip) {
                if (!p.isExtrusion(i) || !roles[p.roleOf(i)]) continue
                val a = Vec3(p.xyz[i * 3 - 3], p.xyz[i * 3 - 2], p.xyz[i * 3 - 1])
                val b = Vec3(p.xyz[i * 3], p.xyz[i * 3 + 1], p.xyz[i * 3 + 2])
                // First how big it is, roughly, to know how finely to go along a line.
                val n = if (pass == 0) 1 else ceil((b - a).length() / reach * N * 1.5f).toInt().coerceIn(1, 2 * N)
                for (u in 0..n) points.add(a + (b - a) * (u / n.toFloat()))
            }
            if (pass == 0) { reach = max(points.reach, 1f); points.clear() }
        }
        return points.cells()?.likeness(cells) ?: 0f
    }

    /** Seen points, gathered until it's known how far they reach. */
    private class Points(private val side: PictureSide) {
        private var at = FloatArray(8192)
        private var n = 0
        private var minX = Float.MAX_VALUE; private var maxX = -Float.MAX_VALUE
        private var minY = Float.MAX_VALUE; private var maxY = -Float.MAX_VALUE
        val reach: Float get() = max(maxX - minX, maxY - minY)
        fun clear() { n = 0 }
        fun add(p: Vec3) {
            if (n + 2 > at.size) at = at.copyOf(at.size * 2)
            val x = p.dot(side.right); val y = -p.dot(side.up)
            at[n++] = x; at[n++] = y
            if (x < minX) minX = x; if (x > maxX) maxX = x
            if (y < minY) minY = y; if (y > maxY) maxY = y
        }
        fun cells(): Cells? {
            if (n == 0 || reach <= 0f) return null
            val out = Cells(minX, minY, maxX, maxY)
            for (i in 0 until n step 2) out.mark(at[i], at[i + 1])
            return out
        }
    }

    /** A box's middle on a grid's middle, its longer side the grid's. */
    private class Cells(minX: Float, minY: Float, maxX: Float, maxY: Float) {
        private val on = BooleanArray(N * N)
        private val k = (N - 2) / max(max(maxX - minX, maxY - minY), 1e-3f)
        private val midX = (minX + maxX) / 2; private val midY = (minY + maxY) / 2
        fun mark(x: Float, y: Float) {
            val c = ((x - midX) * k + N / 2f).toInt(); val r = ((y - midY) * k + N / 2f).toInt()
            if (c in 0 until N && r in 0 until N) on[r * N + c] = true
        }
        private fun near(r: Int, c: Int): Boolean {
            for (y in max(0, r - 1)..min(N - 1, r + 1)) for (x in max(0, c - 1)..min(N - 1, c + 1)) if (on[y * N + x]) return true
            return false
        }
        fun likeness(o: Cells): Float {
            var all = 0; var same = 0
            for (r in 0 until N) for (c in 0 until N) {
                if (on[r * N + c]) { all++; if (o.near(r, c)) same++ }
                if (o.on[r * N + c]) { all++; if (near(r, c)) same++ }
            }
            return if (all == 0) 0f else same / all.toFloat()
        }
    }

    companion object {
        private const val N = 64
        /** Triangles, or lines, looked at: enough for an outline this coarse. */
        private const val MOST = 60_000
        private const val ALIKE = 0.93f
        private val SIDES = listOf(PictureSide.OURS, PictureSide.ORCA)

        /** Of [argb], [w] by [h]; null when it has no nothing around what's in it (a photo), or nothing in it. */
        fun of(argb: IntArray, w: Int, h: Int): PictureOutline? {
            var minX = w; var maxX = -1; var minY = h; var maxY = -1
            var clear = 0
            for (y in 0 until h) for (x in 0 until w) {
                if (argb[y * w + x] ushr 24 < 128) { clear++; continue }
                if (x < minX) minX = x; if (x > maxX) maxX = x
                if (y < minY) minY = y; if (y > maxY) maxY = y
            }
            if (maxX < 0 || clear < argb.size / 20) return null
            val cells = Cells(minX.toFloat(), minY.toFloat(), maxX + 1f, maxY + 1f)
            for (y in minY..maxY) for (x in minX..maxX) if (argb[y * w + x] ushr 24 >= 128) cells.mark(x + 0.5f, y + 0.5f)
            return PictureOutline(minX.toFloat(), minY.toFloat(), maxX + 1f, maxY + 1f, cells)
        }
    }
}
