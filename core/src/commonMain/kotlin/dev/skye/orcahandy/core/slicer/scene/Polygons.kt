package dev.skye.orcahandy.core.slicer.scene

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Plane polygon helpers shared by the bed, arrange and lay flat. Polygons are lists of corners, not closed. */
object Polygons {
    /** Signed area, positive for counter-clockwise. */
    fun signedArea(poly: List<Vec2>): Float {
        var a = 0.0
        for (i in poly.indices) {
            val p = poly[i]
            val q = poly[(i + 1) % poly.size]
            a += p.x.toDouble() * q.y - q.x.toDouble() * p.y
        }
        return (a / 2.0).toFloat()
    }

    fun area(poly: List<Vec2>): Float = abs(signedArea(poly))

    fun counterClockwise(poly: List<Vec2>): List<Vec2> = if (signedArea(poly) < 0f) poly.reversed() else poly

    fun bounds(poly: List<Vec2>): FloatArray {
        var x0 = Float.POSITIVE_INFINITY; var y0 = Float.POSITIVE_INFINITY
        var x1 = Float.NEGATIVE_INFINITY; var y1 = Float.NEGATIVE_INFINITY
        for (p in poly) {
            x0 = min(x0, p.x); y0 = min(y0, p.y); x1 = max(x1, p.x); y1 = max(y1, p.y)
        }
        return floatArrayOf(x0, y0, x1, y1)
    }

    fun translate(poly: List<Vec2>, by: Vec2): List<Vec2> = poly.map { it + by }

    fun rotate(poly: List<Vec2>, degrees: Float): List<Vec2> = if (degrees == 0f) poly else poly.map { it.rotated(degrees) }

    /** Convex hull, counter-clockwise, without collinear corners. */
    fun convexHull(points: List<Vec2>): List<Vec2> {
        val xs = FloatArray(points.size) { points[it].x }
        val ys = FloatArray(points.size) { points[it].y }
        return convexHull(xs, ys, points.size)
    }

    /** Convex hull of the first [n] points (xs[i], ys[i]), counter-clockwise, without collinear corners. */
    fun convexHull(xs: FloatArray, ys: FloatArray, n: Int): List<Vec2> {
        if (n == 0) return emptyList()
        val candidates = if (n > 64) dropInterior(xs, ys, n) else IntArray(n) { it }
        // Sorted by x then y through one primitive sort: both packed, order-preserving, in a Long.
        val m = candidates.size
        val keys = LongArray(m)
        for (k in 0 until m) {
            val i = candidates[k]
            keys[k] = (sortable(xs[i]).toLong() shl 32) or ((sortable(ys[i]) xor Int.MIN_VALUE).toLong() and 0xffffffffL)
        }
        keys.sort()
        val px = FloatArray(m) { unsortable((keys[it] shr 32).toInt()) }
        val py = FloatArray(m) { unsortable(keys[it].toInt() xor Int.MIN_VALUE) }
        if (m < 3) return (0 until m).map { Vec2(px[it], py[it]) }.distinct()
        val hull = IntArray(m * 2)
        var k = 0
        fun cross(o: Int, a: Int, b: Int): Double =
            (px[a].toDouble() - px[o]) * (py[b].toDouble() - py[o]) - (py[a].toDouble() - py[o]) * (px[b].toDouble() - px[o])
        for (i in 0 until m) {
            while (k >= 2 && cross(hull[k - 2], hull[k - 1], i) <= 0.0) k--
            hull[k++] = i
        }
        val lower = k + 1
        for (i in m - 2 downTo 0) {
            while (k >= lower && cross(hull[k - 2], hull[k - 1], i) <= 0.0) k--
            hull[k++] = i
        }
        val result = (0 until k - 1).map { Vec2(px[hull[it]], py[hull[it]]) }
        return if (result.size < 3) result.distinct() else result
    }

    /** A float's bits as an Int that sorts like the float. */
    private fun sortable(f: Float): Int {
        val b = f.toRawBits()
        return if (b < 0) b xor 0x7fffffff else b
    }

    private fun unsortable(s: Int): Float = Float.fromBits(if (s < 0) s xor 0x7fffffff else s)

    /** Akl–Toussaint: drops the points strictly inside the octagon of extreme points. */
    private fun dropInterior(xs: FloatArray, ys: FloatArray, n: Int): IntArray {
        // Extremes in 8 directions, counter-clockwise from the bottom.
        val dirs = arrayOf(
            floatArrayOf(0f, -1f), floatArrayOf(1f, -1f), floatArrayOf(1f, 0f), floatArrayOf(1f, 1f),
            floatArrayOf(0f, 1f), floatArrayOf(-1f, 1f), floatArrayOf(-1f, 0f), floatArrayOf(-1f, -1f),
        )
        val ext = IntArray(8)
        val best = FloatArray(8) { Float.NEGATIVE_INFINITY }
        for (i in 0 until n) {
            for (d in 0 until 8) {
                val v = xs[i] * dirs[d][0] + ys[i] * dirs[d][1]
                if (v > best[d]) { best[d] = v; ext[d] = i }
            }
        }
        val ring = ArrayList<Int>(8)
        for (e in ext) if (ring.isEmpty() || (ring.last() != e && ring.first() != e)) ring.add(e)
        if (ring.size < 3) return IntArray(n) { it }
        val keep = IntArray(n)
        var count = 0
        for (i in 0 until n) {
            var inside = true
            for (r in ring.indices) {
                val a = ring[r]
                val b = ring[(r + 1) % ring.size]
                val c = (xs[b].toDouble() - xs[a]) * (ys[i].toDouble() - ys[a]) - (ys[b].toDouble() - ys[a]) * (xs[i].toDouble() - xs[a])
                if (c <= 0.0) { inside = false; break }
            }
            if (!inside) keep[count++] = i
        }
        return keep.copyOf(count)
    }

    /** Whether [p] is inside [poly] or within [eps] of its edge (any simple polygon). */
    fun contains(poly: List<Vec2>, p: Vec2, eps: Float = 1e-4f): Boolean {
        if (poly.size < 3) return false
        var inside = false
        var j = poly.size - 1
        for (i in poly.indices) {
            val a = poly[i]
            val b = poly[j]
            if (distanceToSegment(p, a, b) <= eps) return true
            if ((a.y > p.y) != (b.y > p.y)) {
                val x = (b.x - a.x) * (p.y - a.y) / (b.y - a.y) + a.x
                if (p.x < x) inside = !inside
            }
            j = i
        }
        return inside
    }

    /** Whether [p] is strictly inside [poly], more than [eps] from its edge. */
    fun strictlyContains(poly: List<Vec2>, p: Vec2, eps: Float = 1e-4f): Boolean {
        if (poly.size < 3) return false
        for (i in poly.indices) if (distanceToSegment(p, poly[i], poly[(i + 1) % poly.size]) <= eps) return false
        return contains(poly, p, 0f)
    }

    fun distanceToSegment(p: Vec2, a: Vec2, b: Vec2): Float {
        val abx = b.x - a.x; val aby = b.y - a.y
        val l2 = abx * abx + aby * aby
        var t = if (l2 > 0f) ((p.x - a.x) * abx + (p.y - a.y) * aby) / l2 else 0f
        t = t.coerceIn(0f, 1f)
        val dx = a.x + abx * t - p.x
        val dy = a.y + aby * t - p.y
        return sqrt(dx * dx + dy * dy)
    }

    /** Whether segments ab and cd meet (touching counts). */
    fun segmentsTouch(a: Vec2, b: Vec2, c: Vec2, d: Vec2, eps: Float = 1e-5f): Boolean {
        val d1 = orient(c, d, a)
        val d2 = orient(c, d, b)
        val d3 = orient(a, b, c)
        val d4 = orient(a, b, d)
        if (((d1 > 0 && d2 < 0) || (d1 < 0 && d2 > 0)) && ((d3 > 0 && d4 < 0) || (d3 < 0 && d4 > 0))) return true
        return distanceToSegment(a, c, d) <= eps || distanceToSegment(b, c, d) <= eps ||
            distanceToSegment(c, a, b) <= eps || distanceToSegment(d, a, b) <= eps
    }

    /** Whether segments ab and cd cross properly (each one's ends strictly on both sides of the other). */
    fun segmentsCross(a: Vec2, b: Vec2, c: Vec2, d: Vec2): Boolean {
        val d1 = orient(c, d, a)
        val d2 = orient(c, d, b)
        val d3 = orient(a, b, c)
        val d4 = orient(a, b, d)
        return ((d1 > 0 && d2 < 0) || (d1 < 0 && d2 > 0)) && ((d3 > 0 && d4 < 0) || (d3 < 0 && d4 > 0))
    }

    private fun orient(a: Vec2, b: Vec2, c: Vec2): Double =
        (b.x.toDouble() - a.x) * (c.y.toDouble() - a.y) - (b.y.toDouble() - a.y) * (c.x.toDouble() - a.x)

    /** Whether two simple polygons share any point (touching counts). */
    fun touch(a: List<Vec2>, b: List<Vec2>, eps: Float = 1e-5f): Boolean {
        if (a.isEmpty() || b.isEmpty()) return false
        val ba = bounds(a)
        val bb = bounds(b)
        if (ba[0] > bb[2] + eps || bb[0] > ba[2] + eps || ba[1] > bb[3] + eps || bb[1] > ba[3] + eps) return false
        for (i in a.indices) {
            val p = a[i]; val q = a[(i + 1) % a.size]
            for (j in b.indices) if (segmentsTouch(p, q, b[j], b[(j + 1) % b.size], eps)) return true
        }
        return contains(b, a[0], eps) || contains(a, b[0], eps)
    }

    /**
     * The gap between two convex polygons along the best separating edge normal: positive when
     * they are apart by at least that much, zero or negative when they touch or overlap. The real
     * distance is never smaller, so `gap >= spacing` is a safe test.
     */
    fun convexGap(a: List<Vec2>, b: List<Vec2>): Float {
        if (a.isEmpty() || b.isEmpty()) return Float.POSITIVE_INFINITY
        var best = Float.NEGATIVE_INFINITY
        best = max(best, gapAlongEdges(a, b))
        if (best >= Float.POSITIVE_INFINITY) return best
        best = max(best, gapAlongEdges(b, a))
        return best
    }

    private fun gapAlongEdges(a: List<Vec2>, b: List<Vec2>): Float {
        var best = Float.NEGATIVE_INFINITY
        val ccw = signedArea(a) >= 0f
        val m = a.size
        if (m == 1) {
            // A point against the other polygon's edges is handled from the other side; here only distance to its corners.
            return Float.NEGATIVE_INFINITY
        }
        for (i in 0 until m) {
            val p = a[i]
            val q = a[(i + 1) % m]
            var nx = q.y - p.y
            var ny = -(q.x - p.x)
            if (!ccw) { nx = -nx; ny = -ny }
            val l = sqrt(nx * nx + ny * ny)
            if (l == 0f) continue
            nx /= l; ny /= l
            // [a] is convex: none of it lies past its own edge, so its reach along the edge's normal is the edge's. Walking
            // every corner for each edge made a round part's 3000-cornered outline 9 million steps a spot (enough to
            // freeze a phone placing a purge tower).
            val maxA = max(p.x * nx + p.y * ny, q.x * nx + q.y * ny)
            var minB = Float.POSITIVE_INFINITY
            for (v in b) minB = min(minB, v.x * nx + v.y * ny)
            best = max(best, minB - maxA)
        }
        return best
    }
}
