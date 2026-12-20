package dev.skye.orcahandy.core.slicer.scene

import kotlin.math.abs

/** Where a ray met an object: its id, the world point, the distance along the ray and the triangle's outward world normal. */
data class PickHit(val objectId: Long, val point: Vec3, val distance: Float, val normal: Vec3)

object Picking {
    /**
     * The nearest hit of [ray] (world) on any of [objects], or null. Each mesh's box is tried
     * first, then its triangles through a bounding volume hierarchy built on the first pick and
     * kept with the mesh. Both sides of a triangle count. [PickHit.distance] is in world units
     * (the length of `ray.dir` doesn't matter).
     */
    fun pick(ray: Ray, objects: List<Pair<PlateObject, Mesh>>): PickHit? {
        var best: PickHit? = null
        var bestT = Float.POSITIVE_INFINITY
        val dirLen = ray.dir.length()
        if (dirLen == 0f) return null
        for ((obj, mesh) in objects) {
            if (mesh.triangleCount == 0) continue
            val m = obj.transform(mesh)
            val inv = m.inverse()
            val local = Ray(inv.transformPoint(ray.origin), inv.transformDir(ray.dir))
            // The local ray is the world ray mapped through the inverse, so its parameter t is the world one.
            val enter = mesh.bounds.intersect(local) ?: continue
            if (enter > bestT) continue
            val hit = mesh.bvh.intersect(local, bestT) ?: continue
            if (hit.t < bestT) {
                bestT = hit.t
                val point = ray.at(hit.t)
                val nm = m.normalMatrix3()
                val n = Vec3(
                    nm[0] * hit.nx + nm[3] * hit.ny + nm[6] * hit.nz,
                    nm[1] * hit.nx + nm[4] * hit.ny + nm[7] * hit.nz,
                    nm[2] * hit.nx + nm[5] * hit.ny + nm[8] * hit.nz,
                ).normalized()
                best = PickHit(obj.id, point, hit.t * dirLen, n)
            }
        }
        return best
    }

    /** Where [ray] crosses the horizontal plane at height [z] in front of its origin, or null. */
    fun intersectPlane(ray: Ray, z: Float): Vec3? {
        if (abs(ray.dir.z) < 1e-12f) return null
        val t = (z - ray.origin.z) / ray.dir.z
        if (t < 0f || !t.isFinite()) return null
        val p = ray.at(t)
        return Vec3(p.x, p.y, z)
    }
}

/** A triangle hit in a mesh's own coordinates: ray parameter and the triangle's unit normal. */
internal class BvhHit(val t: Float, val triangle: Int, val nx: Float, val ny: Float, val nz: Float)

/**
 * A bounding volume hierarchy over a triangle soup: binary, split at the middle of the longest
 * axis of the triangle centres, at most [LEAF] triangles per leaf, kept in flat arrays.
 */
internal class Bvh(private val p: FloatArray) {
    private val count = p.size / 9
    private val order = IntArray(count) { it }
    private var boxes = FloatArray(0) // 6 per node: min xyz, max xyz
    private var left = IntArray(0) // first child (the second is left + 1), or -1 for a leaf
    private var start = IntArray(0)
    private var size = IntArray(0)
    private var nodes = 0

    init {
        if (count > 0) build()
    }

    private fun build() {
        val cap = count * 2
        boxes = FloatArray(cap * 6)
        left = IntArray(cap)
        start = IntArray(cap)
        size = IntArray(cap)
        val cx = FloatArray(count)
        val cy = FloatArray(count)
        val cz = FloatArray(count)
        for (t in 0 until count) {
            val o = t * 9
            cx[t] = (p[o] + p[o + 3] + p[o + 6]) / 3f
            cy[t] = (p[o + 1] + p[o + 4] + p[o + 7]) / 3f
            cz[t] = (p[o + 2] + p[o + 5] + p[o + 8]) / 3f
        }
        nodes = 1
        start[0] = 0
        size[0] = count
        var stack = IntArray(64)
        var sp = 0
        stack[sp++] = 0
        while (sp > 0) {
            val node = stack[--sp]
            val s = start[node]
            val n = size[node]
            // Node box over the triangles' corners; centre box for the split.
            var x0 = Float.POSITIVE_INFINITY; var y0 = x0; var z0 = x0
            var x1 = Float.NEGATIVE_INFINITY; var y1 = x1; var z1 = x1
            var cx0 = Float.POSITIVE_INFINITY; var cy0 = cx0; var cz0 = cx0
            var cx1 = Float.NEGATIVE_INFINITY; var cy1 = cx1; var cz1 = cx1
            for (k in s until s + n) {
                val t = order[k]
                val o = t * 9
                for (c in 0 until 3) {
                    val x = p[o + c * 3]; val y = p[o + c * 3 + 1]; val z = p[o + c * 3 + 2]
                    if (x < x0) x0 = x; if (x > x1) x1 = x
                    if (y < y0) y0 = y; if (y > y1) y1 = y
                    if (z < z0) z0 = z; if (z > z1) z1 = z
                }
                if (cx[t] < cx0) cx0 = cx[t]; if (cx[t] > cx1) cx1 = cx[t]
                if (cy[t] < cy0) cy0 = cy[t]; if (cy[t] > cy1) cy1 = cy[t]
                if (cz[t] < cz0) cz0 = cz[t]; if (cz[t] > cz1) cz1 = cz[t]
            }
            val b = node * 6
            boxes[b] = x0; boxes[b + 1] = y0; boxes[b + 2] = z0
            boxes[b + 3] = x1; boxes[b + 4] = y1; boxes[b + 5] = z1
            left[node] = -1
            if (n <= LEAF) continue
            val ex = cx1 - cx0; val ey = cy1 - cy0; val ez = cz1 - cz0
            val axis = if (ex >= ey && ex >= ez) cx else if (ey >= ez) cy else cz
            val lo = if (axis === cx) cx0 else if (axis === cy) cy0 else cz0
            val extent = maxOf(ex, ey, ez)
            if (extent <= 0f) continue // every centre in one spot: keep as a (big) leaf
            val mid = lo + extent / 2f
            var i = s
            var j = s + n - 1
            while (i <= j) {
                if (axis[order[i]] < mid) i++ else {
                    val tmp = order[i]; order[i] = order[j]; order[j] = tmp; j--
                }
            }
            var split = i - s
            if (split == 0 || split == n) split = n / 2
            val l = nodes
            nodes += 2
            left[node] = l
            start[l] = s; size[l] = split
            start[l + 1] = s + split; size[l + 1] = n - split
            if (sp + 2 > stack.size) stack = stack.copyOf(stack.size * 2)
            stack[sp++] = l
            stack[sp++] = l + 1
        }
    }

    /** The nearest hit with 0 <= t < [maxT], or null. */
    fun intersect(ray: Ray, maxT: Float = Float.POSITIVE_INFINITY): BvhHit? {
        if (count == 0) return null
        val ox = ray.origin.x; val oy = ray.origin.y; val oz = ray.origin.z
        val dx = ray.dir.x; val dy = ray.dir.y; val dz = ray.dir.z
        val ix = 1f / dx; val iy = 1f / dy; val iz = 1f / dz
        var bestT = maxT
        var bestTri = -1
        var stack = IntArray(64)
        var sp = 0
        stack[sp++] = 0
        while (sp > 0) {
            val node = stack[--sp]
            if (slab(node, ox, oy, oz, ix, iy, iz) >= bestT) continue
            val l = left[node]
            if (l < 0) {
                for (k in start[node] until start[node] + size[node]) {
                    val t = order[k]
                    val h = triangle(t, ox, oy, oz, dx, dy, dz)
                    if (h >= 0f && h < bestT) { bestT = h; bestTri = t }
                }
            } else {
                val dl = slab(l, ox, oy, oz, ix, iy, iz)
                val dr = slab(l + 1, ox, oy, oz, ix, iy, iz)
                if (sp + 2 > stack.size) stack = stack.copyOf(stack.size * 2)
                // Nearer child on top so it is visited first.
                if (dl < dr) {
                    if (dr < bestT) stack[sp++] = l + 1
                    if (dl < bestT) stack[sp++] = l
                } else {
                    if (dl < bestT) stack[sp++] = l
                    if (dr < bestT) stack[sp++] = l + 1
                }
            }
        }
        if (bestTri < 0) return null
        val o = bestTri * 9
        val ux = p[o + 3] - p[o]; val uy = p[o + 4] - p[o + 1]; val uz = p[o + 5] - p[o + 2]
        val wx = p[o + 6] - p[o]; val wy = p[o + 7] - p[o + 1]; val wz = p[o + 8] - p[o + 2]
        val n = Vec3(uy * wz - uz * wy, uz * wx - ux * wz, ux * wy - uy * wx).normalized()
        return BvhHit(bestT, bestTri, n.x, n.y, n.z)
    }

    /** Entry t of the ray into a node's box, or +∞ when it misses. */
    private fun slab(node: Int, ox: Float, oy: Float, oz: Float, ix: Float, iy: Float, iz: Float): Float {
        val b = node * 6
        var t0 = (boxes[b] - ox) * ix
        var t1 = (boxes[b + 3] - ox) * ix
        if (t0.isNaN()) t0 = Float.NEGATIVE_INFINITY
        if (t1.isNaN()) t1 = Float.POSITIVE_INFINITY
        var tMin = minOf(t0, t1)
        var tMax = maxOf(t0, t1)
        var u0 = (boxes[b + 1] - oy) * iy
        var u1 = (boxes[b + 4] - oy) * iy
        if (u0.isNaN()) u0 = Float.NEGATIVE_INFINITY
        if (u1.isNaN()) u1 = Float.POSITIVE_INFINITY
        tMin = maxOf(tMin, minOf(u0, u1))
        tMax = minOf(tMax, maxOf(u0, u1))
        var v0 = (boxes[b + 2] - oz) * iz
        var v1 = (boxes[b + 5] - oz) * iz
        if (v0.isNaN()) v0 = Float.NEGATIVE_INFINITY
        if (v1.isNaN()) v1 = Float.POSITIVE_INFINITY
        tMin = maxOf(tMin, minOf(v0, v1))
        tMax = minOf(tMax, maxOf(v0, v1))
        if (tMax < maxOf(tMin, 0f)) return Float.POSITIVE_INFINITY
        return maxOf(tMin, 0f)
    }

    /** Möller–Trumbore, both sides; the hit's t or -1. */
    private fun triangle(t: Int, ox: Float, oy: Float, oz: Float, dx: Float, dy: Float, dz: Float): Float {
        val o = t * 9
        val ax = p[o]; val ay = p[o + 1]; val az = p[o + 2]
        val e1x = p[o + 3] - ax; val e1y = p[o + 4] - ay; val e1z = p[o + 5] - az
        val e2x = p[o + 6] - ax; val e2y = p[o + 7] - ay; val e2z = p[o + 8] - az
        val px = dy * e2z - dz * e2y
        val py = dz * e2x - dx * e2z
        val pz = dx * e2y - dy * e2x
        val det = e1x * px + e1y * py + e1z * pz
        if (abs(det) < 1e-12f) return -1f
        val inv = 1f / det
        val sx = ox - ax; val sy = oy - ay; val sz = oz - az
        val u = (sx * px + sy * py + sz * pz) * inv
        if (u < -1e-6f || u > 1f + 1e-6f) return -1f
        val qx = sy * e1z - sz * e1y
        val qy = sz * e1x - sx * e1z
        val qz = sx * e1y - sy * e1x
        val v = (dx * qx + dy * qy + dz * qz) * inv
        if (v < -1e-6f || u + v > 1f + 1e-6f) return -1f
        val hit = (e2x * qx + e2y * qy + e2z * qz) * inv
        return if (hit >= 0f) hit else -1f
    }

    companion object {
        private const val LEAF = 4
    }
}
