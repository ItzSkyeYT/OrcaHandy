package dev.skye.orcahandy.core.slicer.scene

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** A point or direction on the plate, millimetres. */
data class Vec2(val x: Float, val y: Float) {
    operator fun plus(o: Vec2): Vec2 = Vec2(x + o.x, y + o.y)
    operator fun minus(o: Vec2): Vec2 = Vec2(x - o.x, y - o.y)
    operator fun times(s: Float): Vec2 = Vec2(x * s, y * s)
    operator fun unaryMinus(): Vec2 = Vec2(-x, -y)
    fun dot(o: Vec2): Float = x * o.x + y * o.y

    /** The z of the 3D cross product: positive when [o] is counter-clockwise from this. */
    fun cross(o: Vec2): Float = x * o.y - y * o.x
    fun length(): Float = sqrt(x * x + y * y)

    /** This turned by [degrees] counter-clockwise about the origin. */
    fun rotated(degrees: Float): Vec2 {
        val r = dev.skye.orcahandy.core.toRadians(degrees.toDouble())
        val c = kotlin.math.cos(r).toFloat()
        val s = kotlin.math.sin(r).toFloat()
        return Vec2(x * c - y * s, x * s + y * c)
    }

    companion object {
        val ZERO = Vec2(0f, 0f)
    }
}

/** A point or direction in the scene, millimetres, Z up. */
data class Vec3(val x: Float, val y: Float, val z: Float) {
    operator fun plus(o: Vec3): Vec3 = Vec3(x + o.x, y + o.y, z + o.z)
    operator fun minus(o: Vec3): Vec3 = Vec3(x - o.x, y - o.y, z - o.z)
    operator fun times(s: Float): Vec3 = Vec3(x * s, y * s, z * s)
    operator fun unaryMinus(): Vec3 = Vec3(-x, -y, -z)
    fun dot(o: Vec3): Float = x * o.x + y * o.y + z * o.z
    fun cross(o: Vec3): Vec3 = Vec3(y * o.z - z * o.y, z * o.x - x * o.z, x * o.y - y * o.x)
    fun length(): Float = sqrt(x * x + y * y + z * z)

    /** This with length 1; the zero vector stays zero. */
    fun normalized(): Vec3 {
        val l = length()
        return if (l > 0f) Vec3(x / l, y / l, z / l) else ZERO
    }

    /** Component-wise product. */
    fun scaledBy(o: Vec3): Vec3 = Vec3(x * o.x, y * o.y, z * o.z)
    fun xy(): Vec2 = Vec2(x, y)

    fun isFinite(): Boolean = x.isFinite() && y.isFinite() && z.isFinite()

    companion object {
        val ZERO = Vec3(0f, 0f, 0f)
        val X = Vec3(1f, 0f, 0f)
        val Y = Vec3(0f, 1f, 0f)
        val Z = Vec3(0f, 0f, 1f)
    }
}

/** An axis-aligned box. [EMPTY] has min above max and contains nothing. */
data class Box3(val min: Vec3, val max: Vec3) {
    val size: Vec3 get() = if (isEmpty) Vec3.ZERO else max - min
    val center: Vec3 get() = if (isEmpty) Vec3.ZERO else Vec3((min.x + max.x) * 0.5f, (min.y + max.y) * 0.5f, (min.z + max.z) * 0.5f)
    val isEmpty: Boolean get() = min.x > max.x || min.y > max.y || min.z > max.z

    /** The box around the 8 corners of this one, moved by [m]. */
    fun transformed(m: Mat4): Box3 {
        if (isEmpty) return EMPTY
        val b = Bounds()
        for (i in 0 until 8) {
            b.add(
                m.transformPoint(
                    Vec3(
                        if (i and 1 == 0) min.x else max.x,
                        if (i and 2 == 0) min.y else max.y,
                        if (i and 4 == 0) min.z else max.z,
                    ),
                ),
            )
        }
        return b.toBox()
    }

    fun union(o: Box3): Box3 = when {
        isEmpty -> o
        o.isEmpty -> this
        else -> Box3(
            Vec3(min(min.x, o.min.x), min(min.y, o.min.y), min(min.z, o.min.z)),
            Vec3(max(max.x, o.max.x), max(max.y, o.max.y), max(max.z, o.max.z)),
        )
    }

    fun contains(p: Vec3): Boolean =
        p.x >= min.x && p.x <= max.x && p.y >= min.y && p.y <= max.y && p.z >= min.z && p.z <= max.z

    /** The ray's entry distance into this box, or null when it misses (0 when it starts inside). */
    fun intersect(ray: Ray): Float? {
        if (isEmpty) return null
        var tMin = 0f
        var tMax = Float.POSITIVE_INFINITY
        val o = floatArrayOf(ray.origin.x, ray.origin.y, ray.origin.z)
        val d = floatArrayOf(ray.dir.x, ray.dir.y, ray.dir.z)
        val lo = floatArrayOf(min.x, min.y, min.z)
        val hi = floatArrayOf(max.x, max.y, max.z)
        for (a in 0 until 3) {
            if (abs(d[a]) < 1e-12f) {
                if (o[a] < lo[a] || o[a] > hi[a]) return null
            } else {
                val inv = 1f / d[a]
                var t0 = (lo[a] - o[a]) * inv
                var t1 = (hi[a] - o[a]) * inv
                if (t0 > t1) { val t = t0; t0 = t1; t1 = t }
                if (t0 > tMin) tMin = t0
                if (t1 < tMax) tMax = t1
                if (tMin > tMax) return null
            }
        }
        return tMin
    }

    companion object {
        val EMPTY = Box3(
            Vec3(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY),
            Vec3(Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY),
        )

        fun of(points: Iterable<Vec3>): Box3 {
            val b = Bounds()
            points.forEach { b.add(it) }
            return b.toBox()
        }
    }
}

/** A half line from [origin] along [dir] (any length; distances along it are in units of |dir|). */
data class Ray(val origin: Vec3, val dir: Vec3) {
    fun at(t: Float): Vec3 = origin + dir * t
}

/** Growing min/max without allocating a box per point. */
internal class Bounds {
    var minX = Float.POSITIVE_INFINITY
    var minY = Float.POSITIVE_INFINITY
    var minZ = Float.POSITIVE_INFINITY
    var maxX = Float.NEGATIVE_INFINITY
    var maxY = Float.NEGATIVE_INFINITY
    var maxZ = Float.NEGATIVE_INFINITY

    fun add(x: Float, y: Float, z: Float) {
        if (x < minX) minX = x
        if (y < minY) minY = y
        if (z < minZ) minZ = z
        if (x > maxX) maxX = x
        if (y > maxY) maxY = y
        if (z > maxZ) maxZ = z
    }

    fun add(p: Vec3) = add(p.x, p.y, p.z)

    fun toBox(): Box3 = if (minX > maxX) Box3.EMPTY else Box3(Vec3(minX, minY, minZ), Vec3(maxX, maxY, maxZ))
}
