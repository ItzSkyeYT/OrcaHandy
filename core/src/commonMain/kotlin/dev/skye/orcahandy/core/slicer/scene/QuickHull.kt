package dev.skye.orcahandy.core.slicer.scene

import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToLong
import kotlin.math.max
import kotlin.math.sqrt

/**
 * A convex hull: its corner points (x, y, z each) and its triangles as indices into them,
 * counter-clockwise seen from outside. A flat or tiny input has no triangles and keeps all of its
 * distinct points.
 */
internal class HullData(val points: FloatArray, val triangles: IntArray) {
    val triangleCount: Int get() = triangles.size / 3

    fun toMesh(): Mesh {
        val out = FloatArray(triangles.size * 3)
        for (t in triangles.indices) {
            val v = triangles[t]
            out[t * 3] = points[v * 3]
            out[t * 3 + 1] = points[v * 3 + 1]
            out[t * 3 + 2] = points[v * 3 + 2]
        }
        return Mesh(out)
    }
}

/**
 * Quickhull in 3D (Barber, Dobkin and Huhdanpaa), with triangles for faces, flat sides coming out
 * as several coplanar triangles (lay flat merges them again).
 *
 * Every "is this point above that face" test is exact. The points are first put on a grid of
 * about a million steps across the model's largest size (a power of two in mm: 1/16384 mm for
 * Benchy), where their coordinates are integers small enough for each test to be a few Long
 * multiplications that can't overflow; the hull's corners are those grid points, which floats
 * hold exactly, so the hull is exactly convex as stored and every point of the model is within
 * a grid step of it. Floating-point tests with a tolerance (this used to be built that way) let
 * the hull fold: a point just within the tolerance of a face counted as on it, a long thin
 * triangle magnified that hundreds of times, and a later point's visible faces touched at a
 * single corner, so the build gave up; on Benchy every tolerance tried did, and the hull was empty.
 */
internal object QuickHull {
    /**
     * At most this many grid steps across the largest size, so coordinates stay within ±2^19,
     * edges within 2^20, a face's (unnormalised) normal within 2^41 and a point's height over a
     * face within 1.5 × 2^62: exact in a Long.
     */
    private const val STEPS = ((1 shl 20) - 4).toDouble()

    /** Thinner than this many grid steps (about 4 millionths of the size) counts as flat. */
    private const val FLAT = 4.0

    fun build(positions: FloatArray): HullData {
        val pts = uniquePoints(positions)
        val n = pts.size / 3
        if (n < 4) return HullData(pts, IntArray(0))
        val lo = DoubleArray(3) { Double.POSITIVE_INFINITY }
        val hi = DoubleArray(3) { Double.NEGATIVE_INFINITY }
        for (i in 0 until n) for (a in 0 until 3) {
            val v = pts[i * 3 + a].toDouble()
            if (v < lo[a]) lo[a] = v
            if (v > hi[a]) hi[a] = v
        }
        var maxRange = 0.0
        var maxAbs = 0.0
        for (a in 0 until 3) {
            maxRange = max(maxRange, hi[a] - lo[a])
            maxAbs = max(maxAbs, max(abs(lo[a]), abs(hi[a])))
        }
        if (!(maxRange > 0.0 && maxRange.isFinite())) return HullData(pts, IntArray(0))
        val step = gridStep(maxRange, maxAbs)
        // Grid point X of axis a is at mid[a] + X * step (mid on the grid too).
        val mid = DoubleArray(3) { ((lo[it] + hi[it]) / 2.0 / step).roundToLong() * step }
        val grid = LongArray(n * 3)
        for (i in 0 until n) for (a in 0 until 3) grid[i * 3 + a] = ((pts[i * 3 + a] - mid[a]) / step).roundToLong()
        val (corners, tris) = Builder(grid, n).run()
            // Can't happen with exact tests; a box still holds every point, never an empty hull.
            ?: return box(lo, hi)
        if (tris.isEmpty()) return HullData(pts, IntArray(0))
        // Only the corners, renumbered, where the grid put them.
        val map = HashMap<Int, Int>(corners.size * 2)
        val out = FloatArray(corners.size * 3)
        corners.forEachIndexed { k, v ->
            map[v] = k
            for (a in 0 until 3) out[k * 3 + a] = (mid[a] + grid[v * 3 + a] * step).toFloat()
        }
        return HullData(out, IntArray(tris.size) { map.getValue(tris[it]) })
    }

    /**
     * The grid step: the smallest power of two that is at least [range] / [STEPS] and twice the
     * spacing of floats near [maxAbs]. Then every grid point the hull can use (within half a step
     * of a point of the model) is a float exactly.
     */
    private fun gridStep(range: Double, maxAbs: Double): Double {
        val need = max(range / STEPS, 2.0 * floatUlp(maxAbs.toFloat()).toDouble())
        var step = 2.0.pow(((need.toRawBits() ushr 52) and 0x7FF).toInt() - 1023)
        if (step < need) step *= 2.0
        return step
    }

    /** The bounding box as a hull (12 triangles, counter-clockwise seen from outside). */
    private fun box(lo: DoubleArray, hi: DoubleArray): HullData {
        val pts = FloatArray(24)
        for (k in 0 until 8) {
            pts[k * 3] = (if (k and 1 == 0) lo[0] else hi[0]).toFloat()
            pts[k * 3 + 1] = (if (k and 2 == 0) lo[1] else hi[1]).toFloat()
            pts[k * 3 + 2] = (if (k and 4 == 0) lo[2] else hi[2]).toFloat()
        }
        val tris = intArrayOf(
            0, 2, 3, 0, 3, 1, // bottom
            4, 5, 7, 4, 7, 6, // top
            0, 1, 5, 0, 5, 4, // front (low y)
            2, 6, 7, 2, 7, 3, // back (high y)
            0, 4, 6, 0, 6, 2, // left (low x)
            1, 3, 7, 1, 7, 5, // right (high x)
        )
        return HullData(pts, tris)
    }

    /** The distinct points of a triangle soup (corners shared by triangles are listed once). */
    internal fun uniquePoints(pos: FloatArray): FloatArray {
        val n = pos.size / 3
        var cap = 16
        while (cap < n * 2) cap = cap shl 1
        val table = IntArray(cap) { -1 }
        val out = FloatArray(pos.size)
        var count = 0
        for (i in 0 until n) {
            // + 0f turns -0 into 0 so both hash alike.
            val x = pos[i * 3] + 0f; val y = pos[i * 3 + 1] + 0f; val z = pos[i * 3 + 2] + 0f
            var h = (x.toRawBits() * 73856093) xor (y.toRawBits() * 19349663) xor (z.toRawBits() * 83492791)
            h = (h xor (h ushr 16)) and (cap - 1)
            while (true) {
                val e = table[h]
                if (e == -1) {
                    table[h] = count
                    out[count * 3] = x; out[count * 3 + 1] = y; out[count * 3 + 2] = z
                    count++
                    break
                }
                if (out[e * 3] == x && out[e * 3 + 1] == y && out[e * 3 + 2] == z) break
                h = (h + 1) and (cap - 1)
            }
        }
        return out.copyOf(count * 3)
    }

    private class IntList(initial: Int = 8) {
        var data = IntArray(initial)
        var size = 0
        fun add(v: Int) {
            if (size == data.size) data = data.copyOf(size * 2)
            data[size++] = v
        }
    }

    /** A triangle on the grid; [dist] is exact: > 0 above it, 0 on its plane, < 0 below. */
    private class Face(val v0: Int, val v1: Int, val v2: Int, g: LongArray) {
        // Not normalised: (v1 - v0) × (v2 - v0), each part within 2^41.
        val nx: Long
        val ny: Long
        val nz: Long
        val off: Long
        val nb = arrayOfNulls<Face>(3) // nb[i] is across the edge vert(i) -> vert(i + 1)
        var outside: IntList? = null
        var alive = true
        var mark = 0

        init {
            val ax = g[v0 * 3]; val ay = g[v0 * 3 + 1]; val az = g[v0 * 3 + 2]
            val ux = g[v1 * 3] - ax; val uy = g[v1 * 3 + 1] - ay; val uz = g[v1 * 3 + 2] - az
            val wx = g[v2 * 3] - ax; val wy = g[v2 * 3 + 1] - ay; val wz = g[v2 * 3 + 2] - az
            nx = uy * wz - uz * wy
            ny = uz * wx - ux * wz
            nz = ux * wy - uy * wx
            off = nx * ax + ny * ay + nz * az
        }

        fun vert(i: Int): Int = when (i) { 0 -> v0; 1 -> v1; else -> v2 }
        fun dist(g: LongArray, i: Int): Long = nx * g[i * 3] + ny * g[i * 3 + 1] + nz * g[i * 3 + 2] - off
        fun edgeIndex(a: Int, b: Int): Int {
            for (i in 0 until 3) if (vert(i) == a && vert((i + 1) % 3) == b) return i
            return -1
        }
    }

    private class Builder(val g: LongArray, val n: Int) {
        private val faces = ArrayList<Face>()
        private var markCounter = 0

        /** (corner indices, triangles), empty triangles for a flat input; null if the build failed. */
        fun run(): Pair<IntArray, IntArray>? {
            val simplex = initialSimplex() ?: return IntArray(0) to IntArray(0)
            val (i0, i1, i2, i3) = simplex
            val base = if (Face(i0, i1, i2, g).dist(g, i3) > 0L) intArrayOf(i0, i2, i1) else intArrayOf(i0, i1, i2)
            val a = base[0]; val b = base[1]; val c = base[2]
            val start = listOf(Face(a, b, c, g), Face(b, a, i3, g), Face(c, b, i3, g), Face(a, c, i3, g))
            if (!link(start)) return null
            faces.addAll(start)
            for (i in 0 until n) {
                if (i == i0 || i == i1 || i == i2 || i == i3) continue
                for (f in start) {
                    if (f.dist(g, i) > 0L) {
                        (f.outside ?: IntList().also { f.outside = it }).add(i)
                        break
                    }
                }
            }
            val stack = ArrayDeque<Face>()
            start.filter { it.outside != null }.forEach { stack.addLast(it) }
            var steps = 0
            while (stack.isNotEmpty()) {
                val f = stack.removeLast()
                val out = f.outside
                if (!f.alive || out == null || out.size == 0) continue
                // Each step puts one more point on the hull, so there can't be more than n.
                if (++steps > n) return null
                var eye = -1
                var best = 0L
                for (k in 0 until out.size) {
                    val dd = f.dist(g, out.data[k])
                    if (dd > best) { best = dd; eye = out.data[k] }
                }
                val newFaces = addPoint(f, eye) ?: return null
                newFaces.filter { it.outside != null }.forEach { stack.addLast(it) }
            }
            val alive = faces.filter { it.alive }
            val tris = IntArray(alive.size * 3)
            val used = LinkedHashSet<Int>()
            alive.forEachIndexed { k, f ->
                tris[k * 3] = f.v0; tris[k * 3 + 1] = f.v1; tris[k * 3 + 2] = f.v2
                used.add(f.v0); used.add(f.v1); used.add(f.v2)
            }
            // A closed triangulated sphere has V = F / 2 + 2.
            if (used.size != alive.size / 2 + 2) return null
            return used.toIntArray() to tris
        }

        /**
         * Replaces the faces [eye] is strictly above with a cone from [eye] to their horizon. The
         * hull is exactly convex, so those faces form one patch and the horizon is a single loop;
         * a face [eye] is level with stays, and its new neighbour is coplanar with it.
         */
        private fun addPoint(start: Face, eye: Int): List<Face>? {
            val mark = ++markCounter
            val visible = ArrayList<Face>()
            val horizon = ArrayList<Triple<Int, Int, Face>>() // (a, b, the hidden face across a -> b)
            start.mark = mark
            val todo = ArrayDeque<Face>()
            todo.addLast(start)
            while (todo.isNotEmpty()) {
                val f = todo.removeLast()
                visible.add(f)
                for (i in 0 until 3) {
                    val h = f.nb[i] ?: return null
                    if (h.mark == mark) continue
                    if (h.dist(g, eye) > 0L) {
                        h.mark = mark
                        todo.addLast(h)
                    } else {
                        horizon.add(Triple(f.vert(i), f.vert((i + 1) % 3), h))
                    }
                }
            }
            // Sanity checks: each horizon corner starts exactly one edge and the edges close up.
            val byStart = HashMap<Int, Face>(horizon.size * 2)
            val created = ArrayList<Face>(horizon.size)
            for ((a, b, hidden) in horizon) {
                val nf = Face(a, b, eye, g)
                val j = hidden.edgeIndex(b, a)
                if (j < 0) return null
                hidden.nb[j] = nf
                nf.nb[0] = hidden
                if (byStart.put(a, nf) != null) return null
                created.add(nf)
            }
            for (nf in created) {
                val next = byStart[nf.v1] ?: return null
                nf.nb[1] = next
                next.nb[2] = nf
            }
            for (f in visible) f.alive = false
            // A point above a removed face is either above one of the new ones or inside the hull now.
            for (f in visible) {
                val out = f.outside ?: continue
                f.outside = null
                for (k in 0 until out.size) {
                    val q = out.data[k]
                    if (q == eye) continue
                    for (nf in created) {
                        if (nf.dist(g, q) > 0L) {
                            (nf.outside ?: IntList().also { nf.outside = it }).add(q)
                            break
                        }
                    }
                }
            }
            faces.addAll(created)
            return created
        }

        /** Joins faces that share an edge (each edge a -> b with its b -> a). */
        private fun link(list: List<Face>): Boolean {
            val edges = HashMap<Long, Pair<Face, Int>>()
            for (f in list) for (i in 0 until 3) edges[key(f.vert(i), f.vert((i + 1) % 3))] = f to i
            for (f in list) for (i in 0 until 3) {
                val other = edges[key(f.vert((i + 1) % 3), f.vert(i))] ?: return false
                f.nb[i] = other.first
            }
            return true
        }

        private fun key(a: Int, b: Int): Long = (a.toLong() shl 32) or (b.toLong() and 0xffffffffL)

        /** Four points spanning a real volume, or null when everything is within [FLAT] steps of a plane. */
        private fun initialSimplex(): IntArray? {
            val ext = IntArray(6)
            for (a in 0 until 3) {
                var lo = 0; var hi = 0
                for (i in 1 until n) {
                    if (g[i * 3 + a] < g[lo * 3 + a]) lo = i
                    if (g[i * 3 + a] > g[hi * 3 + a]) hi = i
                }
                ext[a * 2] = lo; ext[a * 2 + 1] = hi
            }
            var i0 = 0; var i1 = 0; var far = -1L
            for (x in 0 until 6) for (y in x + 1 until 6) {
                val dd = dist2(ext[x], ext[y])
                if (dd > far) { far = dd; i0 = ext[x]; i1 = ext[y] }
            }
            if (far <= FLAT * FLAT) return null
            // Farthest from the line i0-i1 (|d × e|² in doubles is plenty to choose by).
            val dx = g[i1 * 3] - g[i0 * 3]; val dy = g[i1 * 3 + 1] - g[i0 * 3 + 1]; val dz = g[i1 * 3 + 2] - g[i0 * 3 + 2]
            var i2 = -1; var best = -1.0
            for (i in 0 until n) {
                val ex = g[i * 3] - g[i0 * 3]; val ey = g[i * 3 + 1] - g[i0 * 3 + 1]; val ez = g[i * 3 + 2] - g[i0 * 3 + 2]
                val cx = (ey * dz - ez * dy).toDouble(); val cy = (ez * dx - ex * dz).toDouble(); val cz = (ex * dy - ey * dx).toDouble()
                val dd = cx * cx + cy * cy + cz * cz
                if (dd > best) { best = dd; i2 = i }
            }
            if (sqrt(best) <= FLAT * sqrt(far.toDouble())) return null
            // Farthest from the plane i0-i1-i2, exactly.
            val plane = Face(i0, i1, i2, g)
            var i3 = -1; var bestH = -1L
            for (i in 0 until n) {
                val h = abs(plane.dist(g, i))
                if (h > bestH) { bestH = h; i3 = i }
            }
            val nl = sqrt(plane.nx.toDouble() * plane.nx + plane.ny.toDouble() * plane.ny + plane.nz.toDouble() * plane.nz)
            if (bestH <= FLAT * nl) return null
            return intArrayOf(i0, i1, i2, i3)
        }

        private fun dist2(a: Int, b: Int): Long {
            val x = g[a * 3] - g[b * 3]; val y = g[a * 3 + 1] - g[b * 3 + 1]; val z = g[a * 3 + 2] - g[b * 3 + 2]
            return x * x + y * y + z * z
        }
    }
}

/** Math.ulp(Float): the gap to the next float up (exactly Java's value for every finite float we see). */
private fun floatUlp(f: Float): Float {
    val a = abs(f)
    return Float.fromBits(a.toRawBits() + 1) - a
}
