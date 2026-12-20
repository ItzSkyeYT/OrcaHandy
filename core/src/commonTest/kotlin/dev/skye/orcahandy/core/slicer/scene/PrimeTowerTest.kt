package dev.skye.orcahandy.core.slicer.scene

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The prime tower as OrcaSlicer 2.5.3 estimates it (WipeTowerEstimate.cpp, WipeTower.cpp) and places it (PartPlate.cpp),
 * for a P2S: the "0.20mm Standard @BBL P2S" preset's prime_tower_width 35 and brim 3, Orca's defaults for the rest
 * (rib wall, prime volume 45, infill gap 150 %, rib width 8), Bambu PLA (prime volume 45, adhesiveness category 100).
 * The expected numbers are worked through Orca's formulas by hand.
 */
class PrimeTowerTest {
    private val p2s = PrimeTower.Settings(width = 35f, brimWidth = 3f)
    private val pla = PrimeTower.Filament(primeVolume = 45f, category = 100)
    private val petg = PrimeTower.Filament(primeVolume = 45f, category = 300)

    @Test
    fun heightGivesTheLeastDepth() {
        assertEquals(5f, PrimeTower.limitDepthByHeight(0f), 1e-4f)
        assertEquals(5f + 45f / 95f * 15f, PrimeTower.limitDepthByHeight(50f), 1e-4f)
        assertEquals(20f, PrimeTower.limitDepthByHeight(100f), 1e-4f)
        assertEquals(30f, PrimeTower.limitDepthByHeight(175f), 1e-4f)
        assertEquals(60f, PrimeTower.limitDepthByHeight(400f), 1e-4f)
    }

    @Test
    fun theBrimIsLaidInWholeLoops() {
        // Line spacing 0.5 - 0.2 × (1 - π/4) = 0.45708: 7 loops for 3 mm, and half a spacing more on a Bambu (Type1) tower.
        assertEquals(3.4281f, PrimeTower.brimRealWidth(3f, 0.4f, 0.2f, type2 = false), 1e-3f)
        assertEquals(3.1996f, PrimeTower.brimRealWidth(3f, 0.4f, 0.2f, type2 = true), 1e-3f)
        // "Auto" (-1): 8 mm for 100 mm and up, less below.
        assertEquals(4f, PrimeTower.autoBrimByHeight(50f), 1e-4f)
        assertEquals(8f, PrimeTower.autoBrimByHeight(180f), 1e-4f)
        assertEquals(0f, PrimeTower.brimRealWidth(0f, 0.4f, 0.2f, type2 = false), 0f)
    }

    @Test
    fun twoColoursOfPlaOnAP2s() {
        // Purges of 45 mm³ in 34 mm lines: 15 lines of 0.75 mm, one block (one category), the worst layer has one purge:
        // 11.75 deep at 35 wide, squared to 20.5 (20 deep), then the ribs: 26.16 mm square.
        val f = PrimeTower.footprint(p2s, listOf(pla, pla), layerHeight = 0.2f, maxHeight = 50f)
        assertEquals(26.157f, f.width, 1e-2f)
        assertEquals(26.157f, f.depth, 1e-2f)
        assertEquals(50f, f.height, 0f)
        assertEquals(3.428f, f.brim, 1e-2f)
        assertTrue(f.exists)
    }

    @Test
    fun sevenColoursMakeABiggerTower() {
        // A 7-colour kit: six purges a layer, squared to 49 × 50, 55.66 mm with the ribs.
        val f = PrimeTower.footprint(p2s, List(7) { pla }, layerHeight = 0.2f, maxHeight = 50f)
        assertEquals(55.657f, f.width, 1e-2f)
        assertEquals(55.657f, f.depth, 1e-2f)
    }

    @Test
    fun eachKindOfFilamentHasItsOwnBlock() {
        // PLA and PETG don't share a block, so both purge in full: 23 deep at 35, 28.5 square, 34.16 with the ribs.
        val f = PrimeTower.footprint(p2s, listOf(pla, petg), layerHeight = 0.2f, maxHeight = 50f)
        assertEquals(34.157f, f.width, 1e-2f)
        assertEquals(23f, PrimeTower.blocksDepth(listOf(pla, petg), 35f, 0.2f, 0.4f, 1.5f), 1e-3f)
    }

    @Test
    fun aRectangleWallKeepsTheWidthAndStandsUp() {
        val rect = p2s.copy(wall = PrimeTower.Wall.RECTANGLE)
        val f = PrimeTower.footprint(rect, listOf(pla, pla), layerHeight = 0.2f, maxHeight = 50f)
        assertEquals(35f, f.width, 0f)
        // The purges need 11.75 mm, the height's minimum (12.1) and one line more win.
        assertEquals(12.605f, f.depth, 1e-2f)
    }

    @Test
    fun oneFilamentHasNoTowerUnlessSomethingAsksForOne() {
        assertFalse(PrimeTower.footprint(p2s, listOf(pla), 0.2f, 50f).exists)
        assertFalse(PrimeTower.footprint(p2s, emptyList(), 0.2f, 50f).exists)
        // Wrapping detection: a 10 mm tower with ribs lengthened to the height's minimum.
        val wrapping = PrimeTower.footprint(p2s.copy(wrappingDetection = true), listOf(pla), 0.2f, 50f)
        assertEquals(15.641f, wrapping.width, 1e-2f)
    }

    @Test
    fun printingByObjectOnlyOneObjectGetsATower() {
        val f = PrimeTower.footprint(p2s, listOf(pla, pla), 0.2f, 50f)
        assertTrue(PrimeTower.shown(p2s, byObject = false, printableObjects = 3, footprint = f))
        assertFalse(PrimeTower.shown(p2s, byObject = true, printableObjects = 3, footprint = f))
        assertTrue(PrimeTower.shown(p2s, byObject = true, printableObjects = 1, footprint = f))
        assertFalse(PrimeTower.shown(p2s.copy(enabled = false), byObject = false, printableObjects = 3, footprint = f))
    }

    @Test
    fun aNewPlatesTowerGoesToOrcasCorner() {
        // Orca's (165, 250), kept 15 mm and the brim inside a 256 mm plate.
        val f = PrimeTower.footprint(p2s, listOf(pla, pla), 0.2f, 0f)
        val at = PrimeTower.defaultPosition(256f, 256f, f)
        assertEquals(165f, at.x, 1e-3f)
        assertEquals(211.415f, at.y, 1e-2f)
        // A bed slinger's starts at the left.
        assertEquals(18.428f, PrimeTower.defaultPosition(256f, 256f, f, i3 = true).x, 1e-2f)
    }

    @Test
    fun aTowerThatGrewIsPlacedAgain() {
        val seven = PrimeTower.footprint(p2s, List(7) { pla }, 0.2f, 50f)
        // Far off the plate now that it's bigger: put back with Orca's 15 mm room.
        val placed = PrimeTower.place(Vec2(165f, 250f), 256f, 256f, seven)
        assertTrue(placed.moved)
        assertEquals(165f, placed.position.x, 1e-3f)
        assertEquals(181.915f, placed.position.y, 1e-2f)
        // A little off is only pulled in, to 1 mm and the brim from the edge.
        val near = PrimeTower.place(Vec2(165f, 198f), 256f, 256f, seven)
        assertFalse(near.moved)
        assertEquals(195.915f, near.position.y, 1e-2f)
        // Inside: where it was.
        assertEquals(Vec2(40f, 40f), PrimeTower.place(Vec2(40f, 40f), 256f, 256f, seven).position)
    }

    @Test
    fun aTowerPlacedAgainKeepsOffTheObjects() {
        val seven = PrimeTower.footprint(p2s, List(7) { pla }, 0.2f, 50f)
        // An object right where the tower would go back to.
        val obstacle = listOf(Vec2(150f, 150f), Vec2(240f, 150f), Vec2(240f, 245f), Vec2(150f, 245f))
        val placed = PrimeTower.place(Vec2(165f, 250f), 256f, 256f, seven, listOf(obstacle))
        assertTrue(placed.moved)
        assertFalse(placed.overObjects)
        val p = placed.position
        val tower = listOf(Vec2(p.x - seven.brim, p.y - seven.brim), Vec2(p.x + seven.width + seven.brim, p.y - seven.brim),
            Vec2(p.x + seven.width + seven.brim, p.y + seven.depth + seven.brim), Vec2(p.x - seven.brim, p.y + seven.depth + seven.brim))
        assertTrue(Polygons.convexGap(tower, obstacle) > 0f)
    }

    @Test
    fun aTowerOnAnObjectIsSaid() {
        val f = PrimeTower.footprint(p2s, listOf(pla, pla), 0.2f, 50f)
        val cube = listOf(Vec2(100f, 100f), Vec2(130f, 100f), Vec2(130f, 130f), Vec2(100f, 130f))
        val far = listOf(Vec2(10f, 10f), Vec2(30f, 10f), Vec2(30f, 30f), Vec2(10f, 30f))
        assertEquals(listOf("Cube"), PrimeTower.overlapping(Vec2(120f, 120f), f, listOf("Cube" to cube, "Far" to far)))
        // Only the body counts, as in Orca: its brim may touch.
        assertEquals(emptyList<String>(), PrimeTower.overlapping(Vec2(131f, 100f), f, listOf("Cube" to cube)))
    }

    @Test
    fun aDraggedTowerStaysOnThePlate() {
        val f = PrimeTower.footprint(p2s, listOf(pla, pla), 0.2f, 50f)
        val at = PrimeTower.dragClamp(Vec2(-50f, 300f), 256f, 256f, f)
        assertEquals(1f + f.brim, at.x, 1e-3f)
        assertEquals(256f - f.depth - 1f - f.brim, at.y, 1e-3f)
    }

    @Test
    fun arrangeKeepsClearOfTheTowerAndTwiceItsBrimSetting() {
        // GLCanvas3D::get_wipe_tower_info grows the tower's box (brim included) by prime_tower_brim_width twice.
        val f = PrimeTower.footprint(p2s, listOf(pla, pla), 0.2f, 50f)
        val box = Polygons.bounds(PrimeTower.arrangeOutline(Vec2(100f, 100f), f, 3f))
        assertEquals(100f - f.brim - 6f, box[0], 1e-3f)
        assertEquals(100f + f.width + f.brim + 6f, box[2], 1e-3f)
    }

    @Test
    fun aFilesTowerOnItsPartsMovesToTheNearestClearSpot() {
        // A MakerWorld kit: Orca's 34 mm square tower at the file's corner (150, 180) stood on its red bar, laid
        // out by its designer round Bambu Studio's narrow tower.
        val tower = PrimeTower.Footprint(34.16f, 34.16f, 9.6f, 3.43f)
        val red = listOf(Vec2(164.5f, 188.4f), Vec2(228.5f, 188.4f), Vec2(228.5f, 204.4f), Vec2(164.5f, 204.4f))
        val at = Vec2(150f, 180f)
        assertEquals(listOf("Red"), PrimeTower.overlapping(at, tower, listOf("Red" to red)))
        val clear = assertNotNull(PrimeTower.clearNear(at, 256f, 256f, tower, listOf(red)))
        assertTrue(PrimeTower.overlapping(clear, tower, listOf("Red" to red)).isEmpty(), "off the bar: $clear")
        // Still on the plate, brim and margin inside, and near where the designer had it.
        assertTrue(clear.x >= tower.brim + PrimeTower.MARGIN - 0.01f && clear.x + tower.width + tower.brim <= 256f - PrimeTower.MARGIN + 0.01f, "$clear")
        assertTrue(clear.y >= tower.brim + PrimeTower.MARGIN - 0.01f && clear.y + tower.depth + tower.brim <= 256f - PrimeTower.MARGIN + 0.01f, "$clear")
        assertTrue(kotlin.math.hypot(clear.x - at.x, clear.y - at.y) < 60f, "near the file's spot: $clear")
    }
}
