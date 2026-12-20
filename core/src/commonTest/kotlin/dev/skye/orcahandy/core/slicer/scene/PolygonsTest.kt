package dev.skye.orcahandy.core.slicer.scene

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PolygonsTest {
    @Test
    fun theHullIsCounterClockwiseWithoutInnerOrInLinePoints() {
        val pts = listOf(
            Vec2(-5f, -5f), Vec2(5f, -5f), Vec2(5f, 5f), Vec2(-5f, 5f), // corners
            Vec2(0f, 0f), Vec2(-1.5f, 2f), Vec2(-0f, -0f), // inside, and -0
            Vec2(0f, -5f), Vec2(-5f, 0f), // on edges
            Vec2(5f, 5f), Vec2(-5f, -5f), // repeats
        )
        val hull = Polygons.convexHull(pts)
        assertEquals(4, hull.size)
        assertEquals(setOf(Vec2(-5f, -5f), Vec2(5f, -5f), Vec2(5f, 5f), Vec2(-5f, 5f)), hull.toSet())
        assertEquals(100f, Polygons.signedArea(hull), 1e-4f)
    }

    @Test
    fun manyPointsGiveTheSameHullAsFew() {
        // Points in a disc of radius 50 around (-20, 30), plus a known outer ring.
        val rnd = Random(3)
        val ring = (0 until 12).map { Vec2(-20f + 50f * kotlin.math.cos(it * kotlin.math.PI / 6).toFloat(), 30f + 50f * kotlin.math.sin(it * kotlin.math.PI / 6).toFloat()) }
        val inside = (0 until 5000).map {
            val r = 40f * kotlin.math.sqrt(rnd.nextFloat())
            val a = rnd.nextDouble() * 2 * kotlin.math.PI
            Vec2(-20f + r * kotlin.math.cos(a).toFloat(), 30f + r * kotlin.math.sin(a).toFloat())
        }
        val hull = Polygons.convexHull((inside + ring).shuffled(rnd))
        assertEquals(12, hull.size)
        assertEquals(ring.toSet(), hull.toSet())
        assertTrue(Polygons.signedArea(hull) > 0f)
    }

    @Test
    fun gapsBetweenConvexShapes() {
        val a = listOf(Vec2(0f, 0f), Vec2(10f, 0f), Vec2(10f, 10f), Vec2(0f, 10f))
        val b = Polygons.translate(a, Vec2(16f, 0f))
        assertEquals(6f, Polygons.convexGap(a, b), 1e-5f)
        assertTrue(Polygons.convexGap(a, Polygons.translate(a, Vec2(5f, 5f))) < 0f)
        assertTrue(Polygons.touch(a, Polygons.translate(a, Vec2(10f, 0f))))
        assertTrue(!Polygons.touch(a, b))
        assertTrue(Polygons.contains(a, Vec2(10f, 5f)))
        assertTrue(!Polygons.strictlyContains(a, Vec2(10f, 5f)))
    }
}
