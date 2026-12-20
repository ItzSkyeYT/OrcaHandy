package dev.skye.orcahandy.core.slicer.scene

import kotlin.math.abs
import kotlin.math.tan

/**
 * A 4×4 matrix, column major in OpenGL's order: element (row r, column c) is `m[c * 4 + r]`,
 * so [m] goes to `glUniformMatrix4fv(..., false, m, 0)` as it is. Points are columns: `a * b`
 * applies `b` first.
 */
class Mat4(val m: FloatArray) {
    init {
        require(m.size == 16) { "A 4×4 matrix needs 16 numbers, not ${m.size}" }
    }

    operator fun get(row: Int, col: Int): Float = m[col * 4 + row]

    operator fun times(o: Mat4): Mat4 {
        val r = FloatArray(16)
        val a = m
        val b = o.m
        for (c in 0 until 4) {
            for (row in 0 until 4) {
                r[c * 4 + row] = a[row] * b[c * 4] + a[4 + row] * b[c * 4 + 1] + a[8 + row] * b[c * 4 + 2] + a[12 + row] * b[c * 4 + 3]
            }
        }
        return Mat4(r)
    }

    /** [p] as a point (w = 1); divided by the result's w when that isn't 1 (projections). */
    fun transformPoint(p: Vec3): Vec3 {
        val x = m[0] * p.x + m[4] * p.y + m[8] * p.z + m[12]
        val y = m[1] * p.x + m[5] * p.y + m[9] * p.z + m[13]
        val z = m[2] * p.x + m[6] * p.y + m[10] * p.z + m[14]
        val w = m[3] * p.x + m[7] * p.y + m[11] * p.z + m[15]
        return if (w == 1f || w == 0f) Vec3(x, y, z) else Vec3(x / w, y / w, z / w)
    }

    /** [d] as a direction (w = 0): the upper 3×3 only, not normalised. */
    fun transformDir(d: Vec3): Vec3 = Vec3(
        m[0] * d.x + m[4] * d.y + m[8] * d.z,
        m[1] * d.x + m[5] * d.y + m[9] * d.z,
        m[2] * d.x + m[6] * d.y + m[10] * d.z,
    )

    /** Where this matrix moves the origin. */
    fun translationPart(): Vec3 = Vec3(m[12], m[13], m[14])

    /** Determinant of the upper 3×3; negative for a mirroring transform. */
    fun determinant3(): Float =
        m[0] * (m[5] * m[10] - m[9] * m[6]) - m[4] * (m[1] * m[10] - m[9] * m[2]) + m[8] * (m[1] * m[6] - m[5] * m[2])

    /** The inverse; a singular matrix (a zero scale) gives back the identity rather than NaNs. */
    fun inverse(): Mat4 {
        val a = DoubleArray(16) { m[it].toDouble() }
        val inv = DoubleArray(16)
        inv[0] = a[5] * a[10] * a[15] - a[5] * a[11] * a[14] - a[9] * a[6] * a[15] + a[9] * a[7] * a[14] + a[13] * a[6] * a[11] - a[13] * a[7] * a[10]
        inv[4] = -a[4] * a[10] * a[15] + a[4] * a[11] * a[14] + a[8] * a[6] * a[15] - a[8] * a[7] * a[14] - a[12] * a[6] * a[11] + a[12] * a[7] * a[10]
        inv[8] = a[4] * a[9] * a[15] - a[4] * a[11] * a[13] - a[8] * a[5] * a[15] + a[8] * a[7] * a[13] + a[12] * a[5] * a[11] - a[12] * a[7] * a[9]
        inv[12] = -a[4] * a[9] * a[14] + a[4] * a[10] * a[13] + a[8] * a[5] * a[14] - a[8] * a[6] * a[13] - a[12] * a[5] * a[10] + a[12] * a[6] * a[9]
        inv[1] = -a[1] * a[10] * a[15] + a[1] * a[11] * a[14] + a[9] * a[2] * a[15] - a[9] * a[3] * a[14] - a[13] * a[2] * a[11] + a[13] * a[3] * a[10]
        inv[5] = a[0] * a[10] * a[15] - a[0] * a[11] * a[14] - a[8] * a[2] * a[15] + a[8] * a[3] * a[14] + a[12] * a[2] * a[11] - a[12] * a[3] * a[10]
        inv[9] = -a[0] * a[9] * a[15] + a[0] * a[11] * a[13] + a[8] * a[1] * a[15] - a[8] * a[3] * a[13] - a[12] * a[1] * a[11] + a[12] * a[3] * a[9]
        inv[13] = a[0] * a[9] * a[14] - a[0] * a[10] * a[13] - a[8] * a[1] * a[14] + a[8] * a[2] * a[13] + a[12] * a[1] * a[10] - a[12] * a[2] * a[9]
        inv[2] = a[1] * a[6] * a[15] - a[1] * a[7] * a[14] - a[5] * a[2] * a[15] + a[5] * a[3] * a[14] + a[13] * a[2] * a[7] - a[13] * a[3] * a[6]
        inv[6] = -a[0] * a[6] * a[15] + a[0] * a[7] * a[14] + a[4] * a[2] * a[15] - a[4] * a[3] * a[14] - a[12] * a[2] * a[7] + a[12] * a[3] * a[6]
        inv[10] = a[0] * a[5] * a[15] - a[0] * a[7] * a[13] - a[4] * a[1] * a[15] + a[4] * a[3] * a[13] + a[12] * a[1] * a[7] - a[12] * a[3] * a[5]
        inv[14] = -a[0] * a[5] * a[14] + a[0] * a[6] * a[13] + a[4] * a[1] * a[14] - a[4] * a[2] * a[13] - a[12] * a[1] * a[6] + a[12] * a[2] * a[5]
        inv[3] = -a[1] * a[6] * a[11] + a[1] * a[7] * a[10] + a[5] * a[2] * a[11] - a[5] * a[3] * a[10] - a[9] * a[2] * a[7] + a[9] * a[3] * a[6]
        inv[7] = a[0] * a[6] * a[11] - a[0] * a[7] * a[10] - a[4] * a[2] * a[11] + a[4] * a[3] * a[10] + a[8] * a[2] * a[7] - a[8] * a[3] * a[6]
        inv[11] = -a[0] * a[5] * a[11] + a[0] * a[7] * a[9] + a[4] * a[1] * a[11] - a[4] * a[3] * a[9] - a[8] * a[1] * a[7] + a[8] * a[3] * a[5]
        inv[15] = a[0] * a[5] * a[10] - a[0] * a[6] * a[9] - a[4] * a[1] * a[10] + a[4] * a[2] * a[9] + a[8] * a[1] * a[6] - a[8] * a[2] * a[5]
        val det = a[0] * inv[0] + a[1] * inv[4] + a[2] * inv[8] + a[3] * inv[12]
        if (det == 0.0 || !det.isFinite()) return identity()
        val s = 1.0 / det
        return Mat4(FloatArray(16) { (inv[it] * s).toFloat() })
    }

    /**
     * The matrix for normals: the inverse transpose of the upper 3×3, 9 floats column major
     * (for `glUniformMatrix3fv`). A singular 3×3 gives the identity.
     */
    fun normalMatrix3(): FloatArray {
        val a00 = m[0].toDouble(); val a10 = m[1].toDouble(); val a20 = m[2].toDouble()
        val a01 = m[4].toDouble(); val a11 = m[5].toDouble(); val a21 = m[6].toDouble()
        val a02 = m[8].toDouble(); val a12 = m[9].toDouble(); val a22 = m[10].toDouble()
        // Cofactors: inverse = adj / det, and the transpose of adj is the cofactor matrix.
        val c00 = a11 * a22 - a12 * a21
        val c01 = -(a10 * a22 - a12 * a20)
        val c02 = a10 * a21 - a11 * a20
        val c10 = -(a01 * a22 - a02 * a21)
        val c11 = a00 * a22 - a02 * a20
        val c12 = -(a00 * a21 - a01 * a20)
        val c20 = a01 * a12 - a02 * a11
        val c21 = -(a00 * a12 - a02 * a10)
        val c22 = a00 * a11 - a01 * a10
        val det = a00 * c00 + a01 * c01 + a02 * c02
        if (det == 0.0 || !det.isFinite()) return floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)
        val s = 1.0 / det
        // (A^-1)^T (r, c) = cofactor(r, c) / det; column major: index c * 3 + r.
        return floatArrayOf(
            (c00 * s).toFloat(), (c10 * s).toFloat(), (c20 * s).toFloat(),
            (c01 * s).toFloat(), (c11 * s).toFloat(), (c21 * s).toFloat(),
            (c02 * s).toFloat(), (c12 * s).toFloat(), (c22 * s).toFloat(),
        )
    }

    /** Same numbers within [eps]. */
    fun approxEquals(o: Mat4, eps: Float = 1e-5f): Boolean = (0 until 16).all { abs(m[it] - o.m[it]) <= eps }

    override fun equals(other: Any?): Boolean = other is Mat4 && m.contentEquals(other.m)
    override fun hashCode(): Int = m.contentHashCode()
    override fun toString(): String = (0 until 4).joinToString(prefix = "Mat4[", postfix = "]", separator = "; ") { r ->
        (0 until 4).joinToString(" ") { c -> this[r, c].toString() }
    }

    companion object {
        fun identity(): Mat4 = Mat4(floatArrayOf(1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f))

        fun translation(x: Float, y: Float, z: Float): Mat4 =
            Mat4(floatArrayOf(1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f, 0f, x, y, z, 1f))

        fun translation(v: Vec3): Mat4 = translation(v.x, v.y, v.z)

        fun scale(x: Float, y: Float, z: Float): Mat4 =
            Mat4(floatArrayOf(x, 0f, 0f, 0f, 0f, y, 0f, 0f, 0f, 0f, z, 0f, 0f, 0f, 0f, 1f))

        fun rotation(q: Quat): Mat4 {
            val n = q.normalized()
            val x = n.x; val y = n.y; val z = n.z; val w = n.w
            val xx = x * x; val yy = y * y; val zz = z * z
            val xy = x * y; val xz = x * z; val yz = y * z
            val wx = w * x; val wy = w * y; val wz = w * z
            return Mat4(
                floatArrayOf(
                    1f - 2f * (yy + zz), 2f * (xy + wz), 2f * (xz - wy), 0f,
                    2f * (xy - wz), 1f - 2f * (xx + zz), 2f * (yz + wx), 0f,
                    2f * (xz + wy), 2f * (yz - wx), 1f - 2f * (xx + yy), 0f,
                    0f, 0f, 0f, 1f,
                ),
            )
        }

        /** OpenGL's perspective projection (gluPerspective): camera looks down -Z, depth to -1..1. */
        fun perspective(fovYDeg: Float, aspect: Float, near: Float, far: Float): Mat4 {
            val f = (1.0 / tan(dev.skye.orcahandy.core.toRadians(fovYDeg.toDouble()) / 2.0)).toFloat()
            val r = FloatArray(16)
            r[0] = f / aspect
            r[5] = f
            r[10] = (far + near) / (near - far)
            r[11] = -1f
            r[14] = 2f * far * near / (near - far)
            return Mat4(r)
        }

        /** OpenGL's orthographic projection (glOrtho). */
        fun ortho(left: Float, right: Float, bottom: Float, top: Float, near: Float, far: Float): Mat4 {
            val r = FloatArray(16)
            r[0] = 2f / (right - left)
            r[5] = 2f / (top - bottom)
            r[10] = -2f / (far - near)
            r[12] = -(right + left) / (right - left)
            r[13] = -(top + bottom) / (top - bottom)
            r[14] = -(far + near) / (far - near)
            r[15] = 1f
            return Mat4(r)
        }

        /** A view matrix (gluLookAt): the camera at [eye] looking at [target], [up] roughly up. */
        fun lookAt(eye: Vec3, target: Vec3, up: Vec3): Mat4 {
            val f = (target - eye).normalized()
            var s = f.cross(up).normalized()
            if (s == Vec3.ZERO) {
                // Looking straight along `up`: any sideways axis will do.
                s = f.cross(if (abs(f.z) < 0.9f) Vec3.Z else Vec3.Y).normalized()
            }
            val u = s.cross(f)
            return Mat4(
                floatArrayOf(
                    s.x, u.x, -f.x, 0f,
                    s.y, u.y, -f.y, 0f,
                    s.z, u.z, -f.z, 0f,
                    -s.dot(eye), -u.dot(eye), f.dot(eye), 1f,
                ),
            )
        }
    }
}
