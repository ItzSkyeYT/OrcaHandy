package dev.skye.orcahandy.core.slicer.scene

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.TimeSource

/**
 * PETG on a plate of two big round spool halves froze a phone (6 s a tap, then "not responding"). The tower's
 * search tried each spot against every edge of the spools' outlines, walking every corner of them for each edge.
 */
class TowerSpeedTest {
    /** The gap as it was worked out before (each edge against every corner of both), to check the quick one by. */
    private fun referenceGap(a: List<Vec2>, b: List<Vec2>): Float = max(along(a, b), along(b, a))

    private fun along(a: List<Vec2>, b: List<Vec2>): Float {
        if (a.size == 1) return Float.NEGATIVE_INFINITY
        var best = Float.NEGATIVE_INFINITY
        val ccw = Polygons.signedArea(a) >= 0f
        for (i in a.indices) {
            val p = a[i]
            val q = a[(i + 1) % a.size]
            var nx = q.y - p.y
            var ny = -(q.x - p.x)
            if (!ccw) { nx = -nx; ny = -ny }
            val l = sqrt(nx * nx + ny * ny)
            if (l == 0f) continue
            nx /= l; ny /= l
            var maxA = Float.NEGATIVE_INFINITY
            for (v in a) maxA = max(maxA, v.x * nx + v.y * ny)
            var minB = Float.POSITIVE_INFINITY
            for (v in b) minB = min(minB, v.x * nx + v.y * ny)
            best = max(best, minB - maxA)
        }
        return best
    }

    private fun circle(cx: Float, cy: Float, r: Float, n: Int): List<Vec2> =
        List(n) { k -> val a = 2.0 * PI * k / n; Vec2(cx + r * cos(a).toFloat(), cy + r * sin(a).toFloat()) }

    @Test
    fun gapIsTheOneWorkedOutCornerByCorner() {
        val random = Random(18)
        var compared = 0
        repeat(400) {
            val a = Polygons.convexHull(List(random.nextInt(3, 40)) { Vec2(random.nextFloat() * 60f, random.nextFloat() * 60f) })
            val dx = random.nextFloat() * 120f - 30f
            val dy = random.nextFloat() * 120f - 30f
            val b = Polygons.convexHull(List(random.nextInt(3, 40)) { Vec2(dx + random.nextFloat() * 50f, dy + random.nextFloat() * 50f) })
            if (a.size < 3 || b.size < 3) return@repeat
            assertEquals(referenceGap(a, b), Polygons.convexGap(a, b), 1e-3f)
            compared++
        }
        assertTrue(compared > 300)
    }

    @Test
    fun towerByTwoBigRoundSpoolsIsPlacedAtOnce() {
        // Two spool halves, 3000 corners round each (a fine model's outline); the tower comes in from beyond the plate's
        // back edge, onto the big one, so it has to look for the nearest clear spot.
        val spools = listOf(circle(90f, 128f, 80f, 3000), circle(200f, 128f, 50f, 3000))
        val tower = PrimeTower.Footprint(35f, 35f, 20f, 3f)
        val started = TimeSource.Monotonic.markNow()
        val placed = PrimeTower.place(Vec2(90f, 250f), 256f, 256f, tower, spools)
        val took = started.elapsedNow()
        assertTrue(placed.moved)
        assertFalse(placed.overObjects)
        val at = placed.position
        val withBrim = listOf(Vec2(at.x - 3f, at.y - 3f), Vec2(at.x + 38f, at.y - 3f), Vec2(at.x + 38f, at.y + 38f), Vec2(at.x - 3f, at.y + 38f))
        spools.forEach { assertTrue(referenceGap(withBrim, Polygons.convexHull(it)) > 0f, "on a spool at $at") }
        // Before: minutes (3000 edges times 3000 corners for each spot tried). Now a few dozen ms; 2 s for a slow machine.
        assertTrue(took.inWholeMilliseconds < 2000, "took $took")
    }

    @Test
    fun spotClearByTheBoxesAloneIsClear() {
        // Far from both, the boxes say so without the gap: the answer is the same as the gap's.
        val spools = listOf(circle(60f, 60f, 40f, 3000))
        val tower = PrimeTower.Footprint(35f, 35f, 20f, 3f)
        val placed = PrimeTower.place(Vec2(200f, 250f), 256f, 256f, tower, spools)
        assertTrue(placed.moved)
        assertFalse(placed.overObjects)
    }
}
