package dev.skye.orcahandy.core.slicer.scene

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Orca's auto-orient (libslic3r Orient.cpp, OrcaSlicer 2.5.3), ported: it tries the directions of
 * the biggest groups of faces of the model and of its convex hull plus 18 fixed directions, and
 * scores each "this side down" by overhang area against bottom area, with Orca's own weights.
 * Deterministic (ties keep the order the directions were tried in, the current one first).
 */
object AutoOrient {
    // Orca's OrientParams defaults.
    private const val TAR_C = 0.24308070476924726
    private const val TAR_D = 0.6284515508160871
    private const val RELATIVE_F = 6.610621027964314
    private const val CONTOUR_F = 0.23228623269775997
    private const val BOTTOM_F = 1.167152017941474
    private const val BOTTOM_HULL_F = 0.1
    private const val TAR_LAF = 0.01
    private const val FIRST_LAY_H = 0.2
    private const val LAF_MAX = 0.999
    private const val LAF_MIN = 0.9703
    private const val BOTTOM_MIN = 0.1
    private const val EPSILON = 1e-4 // libslic3r's EPSILON

    private val SUPPLEMENTS = run {
        val h = 0.70710678f
        listOf(
            Vec3(0f, 0f, -1f), Vec3(h, 0f, -h), Vec3(0f, h, -h), Vec3(-h, 0f, -h), Vec3(0f, -h, -h),
            Vec3(1f, 0f, 0f), Vec3(h, h, 0f), Vec3(0f, 1f, 0f), Vec3(-h, h, 0f),
            Vec3(-1f, 0f, 0f), Vec3(-h, -h, 0f), Vec3(0f, -1f, 0f), Vec3(h, -h, 0f),
            Vec3(h, 0f, h), Vec3(0f, h, h), Vec3(-h, 0f, h), Vec3(0f, -h, h), Vec3(0f, 0f, 1f),
        )
    }

    /**
     * The rotation that gives [mesh], scaled by [scale], the fewest overhangs and the biggest
     * steady bottom, starting from [current] (unchanged when the current way up is as good).
     * [overhangAngleDeg] is Orca's support threshold angle (faces closer than that to facing
     * straight down count as overhangs); Orca takes it from the process, 30° on Bambu presets.
     */
    fun best(mesh: Mesh, current: Quat, scale: Vec3, overhangAngleDeg: Float = 30f): Quat {
        if (mesh.triangleCount == 0) return current
        val linear = Mat4.rotation(current) * Mat4.scale(scale.x, scale.y, scale.z)
        val model = Faces.of(mesh.positions, linear)
        val hull = mesh.hull
        val hullFaces = Faces.of(hull.toMesh().positions, linear)
        val ascent = cos(PI - overhangAngleDeg * PI / 180.0)

        val candidates = ArrayList<Vec3>()
        candidates.add(Vec3(0f, 0f, -1f)) // the way it is now
        candidates.addAll(model.biggestDirections(10))
        candidates.addAll(hullFaces.biggestDirections(14))
        candidates.addAll(SUPPLEMENTS)
        val directions = dedupe(candidates)

        // Each candidate is a face normal to put down: the side that goes up is its opposite.
        val scored = directions.map { down ->
            val up = -down
            up to cost(model, hullFaces, up, ascent)
        }
        val sorted = scored.sortedBy { it.second } // stable: ties keep the order tried
        var bestUp = sorted[0].first
        val z = Vec3.Z
        // Like Orca: if the current way up scores the same as the best, keep it.
        if (abs(bestUp.dot(z) - 1f) > EPSILON) {
            for (i in 1 until sorted.size - 1) {
                if (abs(sorted[i].second - sorted[0].second) < EPSILON) {
                    if (abs(sorted[i].first.dot(z) - 1f) < EPSILON * EPSILON) {
                        bestUp = z
                        break
                    }
                } else {
                    break
                }
            }
        }
        return (Quat.between(bestUp, z) * current).normalized()
    }

    /** Orca's target function for one "up" direction (lower is better). */
    private fun cost(model: Faces, hull: Faces, up: Vec3, ascent: Double): Double {
        val ux = up.x.toDouble(); val uy = up.y.toDouble(); val uz = up.z.toDouble()
        val n = model.count
        val zMax = DoubleArray(n)
        var minZ = Double.POSITIVE_INFINITY
        for (i in 0 until n) {
            val o = i * 9
            val p = model.points
            val z0 = p[o] * ux + p[o + 1] * uy + p[o + 2] * uz
            val z1 = p[o + 3] * ux + p[o + 4] * uy + p[o + 5] * uz
            val z2 = p[o + 6] * ux + p[o + 7] * uy + p[o + 8] * uz
            zMax[i] = max(z0, max(z1, z2))
            minZ = min(minZ, min(z0, min(z1, z2)))
        }
        val firstLayer = minZ + FIRST_LAY_H - EPSILON
        val halfLayer = minZ + FIRST_LAY_H / 2.0 - EPSILON
        var bottom1 = 0.0
        var bottom2 = 0.0
        var overhang = 0.0
        var laf = 0.0
        for (i in 0 until n) {
            val a = model.areas[i]
            val inFirst = zMax[i] < firstLayer
            val inHalf = zMax[i] < halfLayer
            if (inFirst) bottom1 += a
            if (inHalf) bottom2 += a
            val np = model.normals[i * 3] * ux + model.normals[i * 3 + 1] * uy + model.normals[i * 3 + 2] * uz
            if (np < ascent && !inHalf) overhang += a
            val absNp = abs(np)
            if (absNp < LAF_MAX && absNp > LAF_MIN && zMax[i] > minZ + FIRST_LAY_H) laf += a
        }
        val bottom = bottom1 * 0.5 + bottom2
        var bottomHull = 0.0
        for (i in 0 until hull.count) {
            val o = i * 9
            val p = hull.points
            val zm = max(p[o] * ux + p[o + 1] * uy + p[o + 2] * uz, max(p[o + 3] * ux + p[o + 4] * uy + p[o + 5] * uz, p[o + 6] * ux + p[o + 7] * uy + p[o + 8] * uz))
            if (zm < firstLayer) bottomHull += hull.areas[i]
        }
        val contour = 4.0 * sqrt(bottom)
        var cost = RELATIVE_F * (overhang * TAR_C + TAR_D + TAR_LAF * laf) /
            (TAR_D + CONTOUR_F * contour + BOTTOM_F * bottom + BOTTOM_HULL_F * bottomHull)
        if (bottom < BOTTOM_MIN) cost += 100.0
        return cost
    }

    /** Drops repeats (Orca: equal within 1e-7 relative) and zero vectors; the first is always kept. */
    private fun dedupe(list: List<Vec3>): List<Vec3> {
        val out = ArrayList<Vec3>()
        for ((i, v) in list.withIndex()) {
            if (i > 0) {
                if (v.x == 0f && v.y == 0f && v.z == 0f) continue
                val vl2 = v.dot(v).toDouble()
                val dup = out.any { o ->
                    val d = o - v
                    d.dot(d).toDouble() <= 1e-14 * min(vl2, o.dot(o).toDouble())
                }
                if (dup) continue
            }
            out.add(v)
        }
        return out
    }

    /** A triangle soup moved by a linear map: corners (9 per face), unit normals and areas, in doubles. */
    private class Faces(val count: Int, val points: DoubleArray, val normals: DoubleArray, val areas: DoubleArray) {
        /**
         * Orca's area_cumulation_accurate: normals rounded down to 0.001 group the faces; the
         * [k] groups with the most area give their biggest face's exact normal.
         */
        fun biggestDirections(k: Int): List<Vec3> {
            if (count == 0) return emptyList()
            val keys = LongArray(count)
            for (i in 0 until count) {
                // In floats, as Orca rounds them.
                val qx = floor(normals[i * 3].toFloat() * 1000f).toLong() + 1000
                val qy = floor(normals[i * 3 + 1].toFloat() * 1000f).toLong() + 1000
                val qz = floor(normals[i * 3 + 2].toFloat() * 1000f).toLong() + 1000
                val key = (qx * 2001 + qy) * 2001 + qz
                keys[i] = (key shl 24) or i.toLong()
            }
            keys.sort()
            // Each group: total area, and its biggest face.
            val groupKey = ArrayList<Long>()
            val groupArea = ArrayList<Double>()
            val groupFace = ArrayList<Int>()
            var i = 0
            while (i < count) {
                val key = keys[i] ushr 24
                var total = 0.0
                var bestFace = -1
                var bestArea = 0.0
                while (i < count && (keys[i] ushr 24) == key) {
                    val f = (keys[i] and 0xffffff).toInt()
                    total += areas[f]
                    if (areas[f] > bestArea) { bestArea = areas[f]; bestFace = f }
                    i++
                }
                groupKey.add(key); groupArea.add(total); groupFace.add(bestFace)
            }
            val order = groupArea.indices.sortedWith(compareByDescending<Int> { groupArea[it] }.thenBy { groupKey[it] })
            return order.take(k).map { g ->
                val f = groupFace[g]
                if (f < 0) Vec3.ZERO else Vec3(normals[f * 3].toFloat(), normals[f * 3 + 1].toFloat(), normals[f * 3 + 2].toFloat())
            }
        }

        companion object {
            fun of(positions: FloatArray, m: Mat4): Faces {
                val n = positions.size / 9
                require(n < (1 shl 24)) { "Too many triangles to orient ($n)" }
                val a = m.m
                val pts = DoubleArray(n * 9)
                for (v in 0 until n * 3) {
                    val x = positions[v * 3].toDouble(); val y = positions[v * 3 + 1].toDouble(); val z = positions[v * 3 + 2].toDouble()
                    pts[v * 3] = a[0] * x + a[4] * y + a[8] * z
                    pts[v * 3 + 1] = a[1] * x + a[5] * y + a[9] * z
                    pts[v * 3 + 2] = a[2] * x + a[6] * y + a[10] * z
                }
                val flip = if (m.determinant3() < 0f) -1.0 else 1.0
                val normals = DoubleArray(n * 3)
                val areas = DoubleArray(n)
                for (i in 0 until n) {
                    val o = i * 9
                    val ux = pts[o + 3] - pts[o]; val uy = pts[o + 4] - pts[o + 1]; val uz = pts[o + 5] - pts[o + 2]
                    val wx = pts[o + 6] - pts[o]; val wy = pts[o + 7] - pts[o + 1]; val wz = pts[o + 8] - pts[o + 2]
                    val nx = uy * wz - uz * wy; val ny = uz * wx - ux * wz; val nz = ux * wy - uy * wx
                    val l = sqrt(nx * nx + ny * ny + nz * nz)
                    areas[i] = l / 2.0
                    if (l > 0.0) {
                        normals[i * 3] = flip * nx / l; normals[i * 3 + 1] = flip * ny / l; normals[i * 3 + 2] = flip * nz / l
                    }
                }
                return Faces(n, pts, normals, areas)
            }
        }
    }
}
