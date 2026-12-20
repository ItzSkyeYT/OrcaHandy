package dev.skye.orcahandy.core.slicer.scene

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Arrange with OrcaSlicer 2.5.3's spacing (Arrange.cpp, ModelArrange.cpp, ArrangeJob.cpp) on a P2S: a 256 mm plate,
 * extruder_clearance_radius 72, extruder_clearance_height_to_rod 32.5, extruder_clearance_height_to_lid 141.5,
 * nozzle_height 4.2, no skirt.
 */
class ArrangeSpacingTest {
    private val bed = BedShape.rectangle(256f, 256f, 256f)
    private val byLayer = ArrangePrint(byObject = false, clearanceRadius = 72f, heightToRod = 32.5f, heightToLid = 141.5f, nozzleHeight = 4.2f)
    private val byObject = byLayer.copy(byObject = true)

    private fun square(half: Float) = listOf(Vec2(-half, -half), Vec2(half, -half), Vec2(half, half), Vec2(-half, half))

    private fun placed(r: ArrangeResult, footprint: List<Vec2>) = Polygons.translate(Polygons.rotate(footprint, r.rotationZDeg), r.position)

    private fun arrange(items: List<ArrangeItem>, settings: ArrangeSettings, print: ArrangePrint, keepOuts: List<List<Vec2>> = emptyList()): List<ArrangeResult> =
        Arrange.arrange(items, bed, ArrangeSpacing.layout(items, bed, settings, print, keepOuts), settings.rotate)

    private fun minGap(polys: List<List<Vec2>>): Float {
        var gap = Float.POSITIVE_INFINITY
        for (i in polys.indices) for (j in i + 1 until polys.size) gap = minOf(gap, Polygons.convexGap(polys[i], polys[j]))
        return gap
    }

    /** How close to the plate's edges any of them comes. */
    private fun edge(polys: List<List<Vec2>>): Float {
        val b = Polygons.bounds(polys.flatten())
        return minOf(b[0], b[1], 256f - b[2], 256f - b[3])
    }

    @Test
    fun automaticSpacingByLayerIsTwoMillimetres() {
        // Each object grown by its 1 mm arrange brim: 2 mm between two, and 1 + 1 mm from the edges.
        val items = (1L..6L).map { ArrangeItem(it, square(15f), height = 20f) }
        val layout = ArrangeSpacing.layout(items, bed, ArrangeSettings(), byLayer)
        items.forEach { assertEquals(1f, layout.inflationOf(it), 0f) }
        assertEquals(1f, layout.binInsetX, 1e-3f)
        val polys = arrange(items, ArrangeSettings(), byLayer).map { placed(it, square(15f)) }
        val gap = minGap(polys)
        assertTrue(gap >= 2f - 1e-3f && gap < 3f, "gap $gap")
    }

    @Test
    fun aSpacingSetByHandIsTheGap() {
        val items = (1L..6L).map { ArrangeItem(it, square(15f), height = 20f) }
        val polys = arrange(items, ArrangeSettings(distance = 10f), byLayer).map { placed(it, square(15f)) }
        val gap = minGap(polys)
        assertTrue(gap >= 10f - 1e-3f && gap < 11f, "gap $gap")
        // Still 2 mm from the edges at most: the bed grows by the spacing beyond the brims.
        val layout = ArrangeSpacing.layout(items, bed, ArrangeSettings(distance = 10f), byLayer)
        assertEquals(5f, layout.inflationOf(items[0]), 0f)
        assertEquals(1f - 4f, layout.binInsetX, 1e-3f)
    }

    @Test
    fun supportsWidenTheGap() {
        val (normal, _) = ArrangeSpacing.brimOf(enableSupport = true, supportType = "normal(auto)")
        val (tree, isTree) = ArrangeSpacing.brimOf(enableSupport = true, supportType = "tree(auto)")
        assertEquals(6f, normal, 0f)
        assertEquals(24f, tree, 0f)
        assertTrue(isTree)
        assertEquals(1f to false, ArrangeSpacing.brimOf(enableSupport = false, supportType = "tree(auto)"))
        // One object with tree supports: every object gets half the 24 mm, 24 mm between any two.
        val items = listOf(ArrangeItem(1, square(15f), brim = 24f, tree = true), ArrangeItem(2, square(15f)), ArrangeItem(3, square(15f)))
        val layout = ArrangeSpacing.layout(items, bed, ArrangeSettings(), byLayer)
        items.forEach { assertEquals(12f, layout.inflationOf(it), 0f) }
        val polys = arrange(items, ArrangeSettings(), byLayer).map { placed(it, square(15f)) }
        assertTrue(minGap(polys) >= 24f - 1e-3f)
        assertTrue(edge(polys) >= 13f - 1e-3f, "edge ${edge(polys)}")
    }

    @Test
    fun anAlmostPlateSizedObjectStillFits() {
        // 254 mm: Orca gives up the margin and most of the growth rather than say it doesn't fit.
        val big = ArrangeItem(1, square(127f), height = 10f)
        val r = arrange(listOf(big), ArrangeSettings(), byLayer).single()
        assertEquals(0, r.plate)
        assertEquals(Placement.INSIDE, bed.placement(placed(r, square(127f)), 10f))
    }

    @Test
    fun theTowerIsKeptClearOf() {
        val tower = listOf(Vec2(165f, 190f), Vec2(225f, 190f), Vec2(225f, 250f), Vec2(165f, 250f))
        val items = (1L..12L).map { ArrangeItem(it, square(20f), height = 20f) }
        val results = arrange(items, ArrangeSettings(), byLayer, keepOuts = listOf(tower))
        for (r in results.filter { it.plate == 0 }) {
            // The object's 1 mm and the tower's 1 mm.
            assertTrue(Polygons.convexGap(placed(r, square(20f)), tower) >= 2f - 1e-3f)
        }
    }

    @Test
    fun printingByObjectKeepsThePrintHeadsReach() {
        val items = (1L..3L).map { ArrangeItem(it, square(15f), height = 20f) }
        val layout = ArrangeSpacing.layout(items, bed, ArrangeSettings(), byObject)
        assertEquals(72.001f, layout.distance, 1e-3f)
        val results = arrange(items, ArrangeSettings(), byObject)
        results.forEach { assertEquals(0, it.plate) }
        val polys = results.map { placed(it, square(15f)) }
        // Orca's check grows each by 36 mm less a tenth: 71.8 mm between them is enough, arrange keeps 72.
        assertTrue(minGap(polys) >= 72f, "gap ${minGap(polys)}")
        assertTrue(edge(polys) >= 5f - 1e-3f, "edge ${edge(polys)}")
        // A spacing set by hand that's wider wins.
        assertEquals(80f, ArrangeSpacing.layout(items, bed, ArrangeSettings(distance = 80f), byObject).distance, 1e-3f)
    }

    @Test
    fun flatThingsByObjectOnlyClearTheNozzle() {
        // All under the nozzle's 4.2 mm: 4 mm between them is enough.
        val items = (1L..4L).map { ArrangeItem(it, square(15f), height = 3f) }
        assertEquals(4.001f, ArrangeSpacing.layout(items, bed, ArrangeSettings(), byObject).distance, 1e-3f)
        val polys = arrange(items, ArrangeSettings(), byObject).map { placed(it, square(15f)) }
        assertTrue(minGap(polys) >= 4f, "gap ${minGap(polys)}")
    }

    @Test
    fun tallObjectsPrintLastAndOutOfTheGantrysWay() {
        val short = (1L..2L).map { ArrangeItem(it, square(15f), height = 10f) }
        val tall = ArrangeItem(3, square(15f), height = 60f)
        val items = listOf(tall) + short
        val results = arrange(items, ArrangeSettings(), byObject)
        results.forEach { assertEquals(0, it.plate) }
        val byId = results.associateBy { it.id }
        // The shortest first: the tall one prints last.
        assertEquals(2, byId.getValue(3).order)
        val t = Polygons.bounds(placed(byId.getValue(3), square(15f)))
        for (id in 1L..2L) {
            val s = Polygons.bounds(placed(byId.getValue(id), square(15f)))
            // Grown by 36 mm, as Orca compares them: the tall one isn't in front of a short one…
            val grow = 36.0005f
            assertFalse(t[3] + grow < s[1] - grow, "the tall one is in front of $id")
            // …and in the same row it's to the right.
            val overlap = minOf(t[3], s[3]) - maxOf(t[1], s[1]) + 2 * grow
            if (overlap > 0f) assertTrue(t[0] > s[0], "the tall one is left of $id in their row")
        }
    }

    @Test
    fun onlyOneObjectTallerThanTheHeadGoesOnAPlate() {
        val items = (1L..2L).map { ArrangeItem(it, square(15f), height = 150f) }
        val results = arrange(items, ArrangeSettings(), byObject)
        assertEquals(setOf(0, 1), results.map { it.plate }.toSet())
    }

    @Test
    fun objectsThatStayCountForTheGantryToo() {
        // A tall object stays where it is, at the front: a short one may go behind it, never in its row to its right.
        val fixed = ArrangeItem(1, square(15f), fixed = true, position = Vec2(60f, 40f), height = 60f)
        val other = ArrangeItem(2, square(15f), height = 10f)
        val results = arrange(listOf(fixed, other), ArrangeSettings(), byObject)
        val r = results[1]
        assertEquals(0, r.plate)
        val s = Polygons.bounds(placed(r, square(15f)))
        val f = Polygons.bounds(Polygons.translate(square(15f), fixed.position))
        assertTrue(Polygons.convexGap(placed(r, square(15f)), Polygons.translate(square(15f), fixed.position)) >= 72f)
        val grow = 36.0005f
        val sameRow = minOf(f[3], s[3]) - maxOf(f[1], s[1]) + 2 * grow > 0f
        assertFalse(sameRow && f[0] < s[0], "in the tall one's row, to its right")
    }

    @Test
    fun byLayerTheyGoInFilamentOrder() {
        // Orca packs by filament first, then the biggest: the small one of filament 1 goes before the big one of filament 2.
        val items = listOf(ArrangeItem(1, square(40f), filament = 2), ArrangeItem(2, square(10f), filament = 1))
        val results = arrange(items, ArrangeSettings(), byLayer)
        assertEquals(0, results[1].order)
        assertEquals(1, results[0].order)
    }
}
