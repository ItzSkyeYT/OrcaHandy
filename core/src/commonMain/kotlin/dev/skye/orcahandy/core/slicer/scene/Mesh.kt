package dev.skye.orcahandy.core.slicer.scene

import kotlin.math.sqrt

/**
 * A model's triangles exactly as read from its file: unindexed, 9 floats (3 corners × x, y, z)
 * per triangle, counter-clockwise seen from outside. Never changed; the plate moves it with a
 * transform.
 *
 * The convex hull ([convexHull]) is computed once and kept. Until it exists, [lowestZ],
 * [transformedBounds] and [footprint] go over every vertex; after it, over the hull's few
 * corners (same answers, much faster), so call [convexHull] once off the main thread after
 * loading a big model. Thread-safe: every cache is built under a lock.
 */
class Mesh(val positions: FloatArray) {
    init {
        require(positions.size % 9 == 0) { "A mesh needs 9 numbers per triangle, got ${positions.size}" }
    }

    val triangleCount: Int = positions.size / 9

    /** One face normal per triangle, repeated for its 3 corners (9 floats per triangle). */
    val normals: FloatArray by lazy { faceNormals(positions) }

    /** The box around every vertex, in the file's coordinates. */
    val bounds: Box3 by lazy {
        val b = Bounds()
        var i = 0
        while (i < positions.size) {
            b.add(positions[i], positions[i + 1], positions[i + 2])
            i += 3
        }
        b.toBox()
    }

    /** The same triangles over corners that are there once: a model's are shared by six triangles or so. */
    class Welded(val corners: FloatArray, val triangles: IntArray)

    val welded: Welded by lazy { weld(positions) }

    /** The shape by a number of its own: the same file opened twice has the same one. */
    val print: Long by lazy {
        var h = -0x340d631b7bdddcdbL xor positions.size.toLong()
        for (v in positions) {
            h = (h xor (v + 0f).toRawBits().toLong()) * 0x100000001b3L
            h = h xor (h ushr 29)
        }
        h
    }

    private val hullLazy = lazy { QuickHull.build(positions) }
    internal val hull: HullData by hullLazy
    private val hullMesh: Mesh by lazy { hull.toMesh() }

    /** Bounding volume hierarchy for picking, built on the first pick. */
    internal val bvh: Bvh by lazy { Bvh(positions) }

    /** Signed volume (mm³, positive for a closed outward-facing mesh). */
    val volume: Float by lazy { volumeAndCentroid().first }

    /** The centre of mass of a closed mesh (the surface's centre if it doesn't enclose a volume). */
    val centroid: Vec3 by lazy { volumeAndCentroid().second }

    /** The 3D convex hull (quickhull), kept after the first call. Empty for a flat or empty mesh. */
    fun convexHull(): Mesh = hullMesh

    /**
     * Builds every cache now (shared corners, bounds, hull, centre of mass, picking hierarchy), so a
     * big model's first drag, pick or lay-flat doesn't stall. Call it off the main thread after
     * loading.
     */
    fun prepare(): Mesh {
        welded
        print
        bounds
        hullMesh
        centroid
        bvh
        return this
    }

    /** The box around every vertex moved by [m] (exact, not the box of the moved box). */
    fun transformedBounds(m: Mat4): Box3 {
        val p = extremePoints()
        val b = Bounds()
        val a = m.m
        var i = 0
        while (i < p.size) {
            val x = p[i]; val y = p[i + 1]; val z = p[i + 2]
            b.add(
                a[0] * x + a[4] * y + a[8] * z + a[12],
                a[1] * x + a[5] * y + a[9] * z + a[13],
                a[2] * x + a[6] * y + a[10] * z + a[14],
            )
            i += 3
        }
        return b.toBox()
    }

    /** The lowest z of any vertex moved by [m] (0 for an empty mesh). */
    fun lowestZ(m: Mat4): Float {
        val p = extremePoints()
        if (p.isEmpty()) return 0f
        val a = m.m
        var low = Float.POSITIVE_INFINITY
        var i = 0
        while (i < p.size) {
            val z = a[2] * p[i] + a[6] * p[i + 1] + a[10] * p[i + 2] + a[14]
            if (z < low) low = z
            i += 3
        }
        return low
    }

    /** The outline on the plate: convex hull of the moved vertices seen from above, counter-clockwise. */
    fun footprint(m: Mat4): List<Vec2> {
        val p = extremePoints()
        val n = p.size / 3
        val xs = FloatArray(n)
        val ys = FloatArray(n)
        val a = m.m
        for (i in 0 until n) {
            val x = p[i * 3]; val y = p[i * 3 + 1]; val z = p[i * 3 + 2]
            xs[i] = a[0] * x + a[4] * y + a[8] * z + a[12]
            ys[i] = a[1] * x + a[5] * y + a[9] * z + a[13]
        }
        return Polygons.convexHull(xs, ys, n)
    }

    /** The hull's corners once it exists, else every vertex: the extremes are the same. */
    private fun extremePoints(): FloatArray =
        if (hullLazy.isInitialized() && hull.points.isNotEmpty()) hull.points else positions

    private fun volumeAndCentroid(): Pair<Float, Vec3> {
        var vol = 0.0
        var cx = 0.0; var cy = 0.0; var cz = 0.0
        var area = 0.0
        var ax = 0.0; var ay = 0.0; var az = 0.0
        val p = positions
        var i = 0
        while (i < p.size) {
            val x0 = p[i].toDouble(); val y0 = p[i + 1].toDouble(); val z0 = p[i + 2].toDouble()
            val x1 = p[i + 3].toDouble(); val y1 = p[i + 4].toDouble(); val z1 = p[i + 5].toDouble()
            val x2 = p[i + 6].toDouble(); val y2 = p[i + 7].toDouble(); val z2 = p[i + 8].toDouble()
            // Signed tetrahedron with the origin.
            val v = (x0 * (y1 * z2 - z1 * y2) - y0 * (x1 * z2 - z1 * x2) + z0 * (x1 * y2 - y1 * x2)) / 6.0
            vol += v
            cx += v * (x0 + x1 + x2) / 4.0
            cy += v * (y0 + y1 + y2) / 4.0
            cz += v * (z0 + z1 + z2) / 4.0
            val ux = x1 - x0; val uy = y1 - y0; val uz = z1 - z0
            val wx = x2 - x0; val wy = y2 - y0; val wz = z2 - z0
            val nx = uy * wz - uz * wy; val ny = uz * wx - ux * wz; val nz = ux * wy - uy * wx
            val tri = 0.5 * sqrt(nx * nx + ny * ny + nz * nz)
            area += tri
            ax += tri * (x0 + x1 + x2) / 3.0
            ay += tri * (y0 + y1 + y2) / 3.0
            az += tri * (z0 + z1 + z2) / 3.0
            i += 9
        }
        val size = bounds.size
        val scale = maxOf(size.x, size.y, size.z).toDouble()
        val centroid = when {
            // A volume that is more than rounding noise against the box: a closed solid.
            kotlin.math.abs(vol) > 1e-9 * scale * scale * scale && kotlin.math.abs(vol) > 0.0 ->
                Vec3((cx / vol).toFloat(), (cy / vol).toFloat(), (cz / vol).toFloat())
            area > 0.0 -> Vec3((ax / area).toFloat(), (ay / area).toFloat(), (az / area).toFloat())
            else -> bounds.center
        }
        return vol.toFloat() to centroid
    }

    companion object {
        /** Corners at exactly the same place become one; the triangles keep their order. */
        internal fun weld(p: FloatArray): Welded {
            val n = p.size / 3
            var slots = 16
            while (slots < n) slots = slots shl 1
            val table = IntArray(slots) { -1 } // a closed model has a sixth as many corners as [n]: it stays roomy
            var corners = FloatArray(maxOf(n / 5, 4) * 3)
            var count = 0
            val triangles = IntArray(n)
            for (i in 0 until n) {
                // + 0f: -0 and 0 are the same place.
                val x = p[i * 3] + 0f; val y = p[i * 3 + 1] + 0f; val z = p[i * 3 + 2] + 0f
                var h = (x.toRawBits() * 31 + y.toRawBits()) * 31 + z.toRawBits()
                h = h xor (h ushr 16); h *= -0x7a143595; h = h xor (h ushr 13)
                var slot = h and (slots - 1)
                while (true) {
                    val at = table[slot]
                    if (at < 0) {
                        if (count * 2 >= slots) { slot = -1; break }
                        table[slot] = count
                        break
                    }
                    if (corners[at * 3] == x && corners[at * 3 + 1] == y && corners[at * 3 + 2] == z) break
                    slot = (slot + 1) and (slots - 1)
                }
                // A soup of loose triangles fills the table: the rest of its corners go in as they come.
                val known = if (slot >= 0) table[slot] else count
                if (known == count) {
                    if (count * 3 + 3 > corners.size) corners = corners.copyOf(corners.size * 2)
                    corners[count * 3] = x; corners[count * 3 + 1] = y; corners[count * 3 + 2] = z
                    count++
                }
                triangles[i] = known
            }
            return Welded(corners.copyOf(count * 3), triangles)
        }

        internal fun faceNormals(p: FloatArray): FloatArray {
            val out = FloatArray(p.size)
            var i = 0
            while (i < p.size) {
                val ux = p[i + 3] - p[i]; val uy = p[i + 4] - p[i + 1]; val uz = p[i + 5] - p[i + 2]
                val wx = p[i + 6] - p[i]; val wy = p[i + 7] - p[i + 1]; val wz = p[i + 8] - p[i + 2]
                var nx = uy * wz - uz * wy
                var ny = uz * wx - ux * wz
                var nz = ux * wy - uy * wx
                val l = sqrt(nx * nx + ny * ny + nz * nz)
                if (l > 0f) { nx /= l; ny /= l; nz /= l }
                for (k in 0 until 3) {
                    out[i + k * 3] = nx
                    out[i + k * 3 + 1] = ny
                    out[i + k * 3 + 2] = nz
                }
                i += 9
            }
            return out
        }
    }
}

class MeshFormatException(message: String) : Exception(message)
