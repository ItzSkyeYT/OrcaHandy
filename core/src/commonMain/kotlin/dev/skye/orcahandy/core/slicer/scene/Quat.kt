package dev.skye.orcahandy.core.slicer.scene

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * A rotation as a unit quaternion (x, y, z vector part, w scalar part). `a * b` rotates by `b`
 * first, then by `a`, like matrices.
 */
data class Quat(val x: Float, val y: Float, val z: Float, val w: Float) {
    operator fun times(o: Quat): Quat = Quat(
        w * o.x + x * o.w + y * o.z - z * o.y,
        w * o.y - x * o.z + y * o.w + z * o.x,
        w * o.z + x * o.y - y * o.x + z * o.w,
        w * o.w - x * o.x - y * o.y - z * o.z,
    )

    /** [v] turned by this rotation. */
    fun rotate(v: Vec3): Vec3 {
        // v + 2w (u × v) + 2 u × (u × v), with u the vector part.
        val tx = 2f * (y * v.z - z * v.y)
        val ty = 2f * (z * v.x - x * v.z)
        val tz = 2f * (x * v.y - y * v.x)
        return Vec3(
            v.x + w * tx + (y * tz - z * ty),
            v.y + w * ty + (z * tx - x * tz),
            v.z + w * tz + (x * ty - y * tx),
        )
    }

    fun length(): Float = sqrt(x * x + y * y + z * z + w * w)

    /** This with length 1; a zero quaternion becomes [IDENTITY]. */
    fun normalized(): Quat {
        val l = length()
        return if (l > 0f && l.isFinite()) Quat(x / l, y / l, z / l, w / l) else IDENTITY
    }

    /** The opposite rotation. */
    fun inverse(): Quat {
        val n = x * x + y * y + z * z + w * w
        return if (n > 0f) Quat(-x / n, -y / n, -z / n, w / n) else IDENTITY
    }

    fun dot(o: Quat): Float = x * o.x + y * o.y + z * o.z + w * o.w

    /** The same rotation as [o] within [eps] (q and -q are the same rotation). */
    fun sameRotation(o: Quat, eps: Float = 1e-5f): Boolean = 1f - abs(normalized().dot(o.normalized())) <= eps

    /**
     * Orca's Euler angles in degrees: the rotation is X first, then Y, then Z about the fixed axes
     * (R = Rz·Ry·Rx), as Orca's rotation panel shows them. Near ±90° about Y, X takes the rest.
     */
    fun toEulerDeg(): Vec3 {
        val n = normalized()
        val qx = n.x.toDouble(); val qy = n.y.toDouble(); val qz = n.z.toDouble(); val qw = n.w.toDouble()
        val r00 = 1 - 2 * (qy * qy + qz * qz)
        val r01 = 2 * (qx * qy - qw * qz)
        val r02 = 2 * (qx * qz + qw * qy)
        val r10 = 2 * (qx * qy + qw * qz)
        val r20 = 2 * (qx * qz - qw * qy)
        val r21 = 2 * (qy * qz + qw * qx)
        val r22 = 1 - 2 * (qx * qx + qy * qy)
        // Two candidate solutions (Slabaugh), and Orca's choice between them: the one whose
        // smallest angle is smaller, else the shorter one.
        val a1: DoubleArray
        val a2: DoubleArray
        if (abs(abs(r20) - 1.0) < 1e-5) {
            a1 = if (r20 < 0) {
                doubleArrayOf(atan2(r01, r02), PI / 2, 0.0)
            } else {
                doubleArrayOf(atan2(-r01, -r02), -PI / 2, 0.0)
            }
            a2 = a1
        } else {
            val y1 = -asin(max(-1.0, min(1.0, r20)))
            val c1 = 1.0 / cos(y1)
            a1 = doubleArrayOf(atan2(r21 * c1, r22 * c1), y1, atan2(r10 * c1, r00 * c1))
            val y2 = PI - y1
            val c2 = 1.0 / cos(y2)
            a2 = doubleArrayOf(atan2(r21 * c2, r22 * c2), y2, atan2(r10 * c2, r00 * c2))
        }
        val min1 = a1.minOf { abs(it) }
        val min2 = a2.minOf { abs(it) }
        val norm1 = sqrt(a1.sumOf { it * it })
        val norm2 = sqrt(a2.sumOf { it * it })
        val use1 = min1 < min2 || (abs(min1 - min2) < 1e-9 && norm1 <= norm2)
        val a = if (use1) a1 else a2
        return Vec3(dev.skye.orcahandy.core.toDegrees(a[0]).toFloat(), dev.skye.orcahandy.core.toDegrees(a[1]).toFloat(), dev.skye.orcahandy.core.toDegrees(a[2]).toFloat())
    }

    companion object {
        val IDENTITY = Quat(0f, 0f, 0f, 1f)

        /** A turn of [radians] about [axis] (any length; a zero axis gives [IDENTITY]). */
        fun axisAngle(axis: Vec3, radians: Float): Quat {
            val a = axis.normalized()
            if (a == Vec3.ZERO) return IDENTITY
            val h = radians.toDouble() / 2.0
            val s = sin(h).toFloat()
            return Quat(a.x * s, a.y * s, a.z * s, cos(h).toFloat())
        }

        /** Orca's Euler angles in degrees (see [toEulerDeg]): X first, then Y, then Z, fixed axes. */
        fun fromEulerDeg(x: Float, y: Float, z: Float): Quat {
            val qx = axisAngle(Vec3.X, dev.skye.orcahandy.core.toRadians(x.toDouble()).toFloat())
            val qy = axisAngle(Vec3.Y, dev.skye.orcahandy.core.toRadians(y.toDouble()).toFloat())
            val qz = axisAngle(Vec3.Z, dev.skye.orcahandy.core.toRadians(z.toDouble()).toFloat())
            return (qz * qy * qx).normalized()
        }

        /** The shortest rotation taking direction [from] to direction [to] (normalised here). */
        fun between(from: Vec3, to: Vec3): Quat {
            val f = from.normalized()
            val t = to.normalized()
            if (f == Vec3.ZERO || t == Vec3.ZERO) return IDENTITY
            val d = f.dot(t)
            if (d >= 1f - 1e-7f) return IDENTITY
            if (d <= -1f + 1e-6f) {
                // Opposite: half a turn about any axis square to `from`.
                var axis = Vec3.X.cross(f)
                if (axis.length() < 1e-3f) axis = Vec3.Y.cross(f)
                return axisAngle(axis, PI.toFloat())
            }
            val c = f.cross(t)
            return Quat(c.x, c.y, c.z, 1f + d).normalized()
        }
    }
}
