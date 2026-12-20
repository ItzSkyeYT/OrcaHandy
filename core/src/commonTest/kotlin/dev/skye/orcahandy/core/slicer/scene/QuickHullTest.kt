package dev.skye.orcahandy.core.slicer.scene

import dev.skye.orcahandy.core.JavaRandom
import kotlin.math.max
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class QuickHullTest {
    /**
     * [count] points on the sides of a 64 × 32 × 48 mm box, each pushed out or in by up to
     * [rough] steps of 1/16384 mm (32 steps is 2 µm), like the rounding in a real STL. Coordinates
     * are whole steps, so they're exact in floats and every run sees the same points.
     */
    private fun roughBox(count: Int, seed: Long, rough: Int): FloatArray {
        val size = intArrayOf(64 * 16384, 32 * 16384, 48 * 16384)
        val r = JavaRandom(seed)
        val points = (count + 2) / 3 * 3
        val out = FloatArray(points * 3)
        for (k in 0 until count) {
            val axis = r.nextInt(4) % 3
            val far = r.nextInt(2) == 1
            val c = IntArray(3) { r.nextInt(1 shl 20) % size[it] }
            val d = r.nextInt(2 * rough + 1) - rough
            c[axis] = if (far) size[axis] + d else -d
            for (a in 0 until 3) out[k * 3 + a] = c[a] / 16384f
        }
        // Make up whole triangles with copies of the first point.
        for (k in count until points) for (a in 0 until 3) out[k * 3 + a] = out[a]
        return out
    }

    /** Closed, V − E + F = 2, outward, and no point of [positions] above any face by more than [tol]. */
    private fun assertProperHull(positions: FloatArray, hull: HullData, tol: Double) {
        val tris = hull.triangles
        val f = hull.triangleCount
        assertTrue(f >= 4, "no triangles")
        val edges = HashSet<Long>()
        for (t in 0 until f) for (e in 0 until 3) {
            val a = tris[t * 3 + e].toLong(); val b = tris[t * 3 + (e + 1) % 3].toLong()
            assertTrue(edges.add((a shl 32) or b), "edge $a -> $b twice")
        }
        for (key in edges) {
            val a = key ushr 32; val b = key and 0xffffffffL
            assertTrue((b shl 32) or a in edges, "edge $a -> $b has no twin")
        }
        val v = tris.toSet().size
        assertEquals(2, v - edges.size / 2 + f, "V - E + F")
        val p = hull.points
        val pts = QuickHull.uniquePoints(positions)
        val n = pts.size / 3
        for (t in 0 until f) {
            val a = tris[t * 3]; val b = tris[t * 3 + 1]; val c = tris[t * 3 + 2]
            val ax = p[a * 3].toDouble(); val ay = p[a * 3 + 1].toDouble(); val az = p[a * 3 + 2].toDouble()
            val ux = p[b * 3] - ax; val uy = p[b * 3 + 1] - ay; val uz = p[b * 3 + 2] - az
            val wx = p[c * 3] - ax; val wy = p[c * 3 + 1] - ay; val wz = p[c * 3 + 2] - az
            var nx = uy * wz - uz * wy; var ny = uz * wx - ux * wz; var nz = ux * wy - uy * wx
            val l = sqrt(nx * nx + ny * ny + nz * nz)
            if (l == 0.0) continue
            nx /= l; ny /= l; nz /= l
            var worst = Double.NEGATIVE_INFINITY
            for (i in 0 until n) {
                val h = nx * (pts[i * 3] - ax) + ny * (pts[i * 3 + 1] - ay) + nz * (pts[i * 3 + 2] - az)
                worst = max(worst, h)
            }
            assertTrue(worst <= tol, "a point is $worst above face $t")
        }
    }

    @Test
    fun aBoxWithRoughSidesGetsAWholeHull() {
        // These used to come out empty: every float tolerance tried let the hull fold over itself.
        for ((count, seed) in listOf(3000 to 7L, 3000 to 8L, 5000 to 1L, 5000 to 3L, 5000 to 7L)) {
            val positions = roughBox(count, seed, 32)
            val hull = QuickHull.build(positions)
            assertProperHull(positions, hull, 1e-3)
            // About the box: 64 × 32 × 48 mm (random points miss a little of its corners).
            assertEquals(98304f, hull.toMesh().volume, 98304f * 1e-3f)
            val again = QuickHull.build(positions)
            assertContentEquals(hull.points, again.points)
            assertContentEquals(hull.triangles, again.triangles)
        }
    }

    @Test
    fun theHullKeepsARoughBoxsExtremes() {
        val mesh = Mesh(roughBox(5000, 1L, 32))
        val before = mesh.transformedBounds(Mat4.identity())
        assertTrue(mesh.convexHull().triangleCount > 0)
        // Now from the hull's corners only.
        val after = mesh.transformedBounds(Mat4.identity())
        assertTrue(TestMeshes.near(before.min, after.min, 1e-4f) && TestMeshes.near(before.max, after.max, 1e-4f), "$before vs $after")
    }

    @Test
    fun aTiltedFlatMeshStaysFlat() {
        // A plane through the origin, tilted on two axes, cut into 40 × 40 squares: rounding to
        // floats (and to the hull's grid) must not make it a solid.
        val out = ArrayList<Float>()
        fun corner(i: Int, j: Int) {
            val x = 100f + i * 1.37f; val y = 50f + j * 0.91f
            out.add(x); out.add(y); out.add(0.3f * x + 0.7f * y)
        }
        for (i in 0 until 40) for (j in 0 until 40) {
            corner(i, j); corner(i + 1, j); corner(i + 1, j + 1)
            corner(i, j); corner(i + 1, j + 1); corner(i, j + 1)
        }
        val mesh = Mesh(out.toFloatArray())
        assertEquals(0, mesh.convexHull().triangleCount)
        assertEquals(41 * 41, mesh.hull.points.size / 3)
    }

    @Test
    fun manyPointsOnACurvedSurfaceAllStayInside() {
        // Every point of a sphere is a corner of its hull.
        val sphere = TestMeshes.sphere(40f, 128, 64)
        val hull = QuickHull.build(sphere.positions)
        assertProperHull(sphere.positions, hull, 1e-3)
        assertEquals(sphere.volume, hull.toMesh().volume, sphere.volume * 1e-3f)
    }
}
