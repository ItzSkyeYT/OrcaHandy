package dev.skye.orcahandy.core.slicer.scene

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PlateToolsTest {
    private fun hasNormal(faces: List<FlatFace>, n: Vec3): Boolean = faces.any { TestMeshes.near(it.normal, n, 1e-3f) }

    @Test
    fun aCubeHasSixFacesToLayOn() {
        val cube = TestMeshes.cube(20f)
        val o = PlateObject(1, "cube", "cube.stl", Vec2(100f, 100f))
        val faces = LayFlat.faces(cube, o.transform(cube))
        assertEquals(6, faces.size)
        for (n in listOf(Vec3.X, Vec3.Y, Vec3.Z, -Vec3.X, -Vec3.Y, -Vec3.Z)) assertTrue(hasNormal(faces, n), "no face facing $n")
        faces.forEach { assertEquals(400f, it.area, 1e-2f) }
        // The outline is drawn just off the face, inside its edges.
        val top = faces.first { TestMeshes.near(it.normal, Vec3.Z, 1e-3f) }
        top.outline.forEach {
            assertEquals(20.1f, it.z, 1e-3f)
            assertTrue(it.x > 90f && it.x < 110f && it.y > 90f && it.y < 110f)
        }
    }

    @Test
    fun aTetrahedronHasFour() {
        val tet = TestMeshes.regularTetrahedron(10f)
        val o = PlateObject(1, "tet", "tet.stl", Vec2(50f, 50f), Quat.fromEulerDeg(10f, 20f, 30f))
        val faces = LayFlat.faces(tet, o.transform(tet))
        assertEquals(4, faces.size)
        val areas = faces.map { it.area }
        assertEquals(areas.max(), areas.min(), 1e-2f)
    }

    @Test
    fun aFaceItMightTipOffCountsAsInOrca() {
        // A wedge leaning far out over its small base: its centre of mass isn't over the base. It can be printed on it all the same.
        val leaning = TestMeshes.tetrahedron(Vec3(0f, 0f, 0f), Vec3(10f, 0f, 0f), Vec3(0f, 10f, 0f), Vec3(40f, 40f, 30f))
        val faces = LayFlat.faces(leaning, Mat4.identity())
        assertTrue(hasNormal(faces, Vec3(0f, 0f, -1f)))
    }

    /** Orca's every face over 5 mm² is far too many options to lay a model on. */
    @Test
    fun aRoundedModelHasAHandful() {
        // A ball of 24 by 12 facets, 60 mm across: Orca's rules give all of its 264.
        val points = (0..12).map { r -> (0 until 24).map { c ->
            val up = kotlin.math.PI * r / 12; val round = 2 * kotlin.math.PI * c / 24
            Vec3((30 * kotlin.math.sin(up) * kotlin.math.cos(round)).toFloat(), (30 * kotlin.math.sin(up) * kotlin.math.sin(round)).toFloat(), (30 * kotlin.math.cos(up)).toFloat())
        } }
        val corners = ArrayList<Float>()
        fun tri(a: Vec3, b: Vec3, c: Vec3) { for (p in listOf(a, b, c)) { corners += p.x; corners += p.y; corners += p.z } }
        for (r in 0 until 12) for (c in 0 until 24) {
            val n = (c + 1) % 24
            if (r < 11) tri(points[r][c], points[r + 1][c], points[r + 1][n])
            if (r > 0) tri(points[r][c], points[r + 1][n], points[r][n])
        }
        val ball = Mesh(corners.toFloatArray())
        val faces = LayFlat.faces(ball, Mat4.identity())
        assertTrue(faces.size in 6..16, "${faces.size} faces")
        for (a in faces) for (b in faces) if (a !== b) assertTrue(a.normal.dot(b.normal) < 0.87f, "two that are the same choice")
    }

    @Test
    fun layingOnAFacePutsItDown() {
        val tet = TestMeshes.regularTetrahedron(10f)
        val start = Quat.fromEulerDeg(10f, 20f, 30f)
        val o = PlateObject(1, "tet", "tet.stl", Vec2(50f, 50f), start)
        val faces = LayFlat.faces(tet, o.transform(tet))
        for (face in faces) {
            val laid = o.copy(rotation = LayFlat.rotationToLay(face, start))
            val after = LayFlat.faces(tet, laid.transform(tet))
            val bottom = after.firstOrNull { TestMeshes.near(it.normal, Vec3(0f, 0f, -1f), 1e-3f) }
            assertTrue(bottom != null, "face ${face.normal} isn't down")
            assertEquals(face.area, bottom!!.area, 1e-2f)
            // Resting on it: three corners at z = 0.
            val m = laid.transform(tet)
            val zs = (0 until tet.positions.size / 3).map { m.transformPoint(Vec3(tet.positions[it * 3], tet.positions[it * 3 + 1], tet.positions[it * 3 + 2])).z }
            assertTrue(zs.count { kotlin.math.abs(it) < 1e-3f } >= 3)
        }
    }

    @Test
    fun autoOrientLaysATiltedBoxFlat() {
        val box = TestMeshes.box(0f, 0f, 0f, 30f, 20f, 4f)
        val tilted = Quat.fromEulerDeg(25f, 35f, 10f)
        val best = AutoOrient.best(box, tilted, Vec3(1f, 1f, 1f))
        val o = PlateObject(1, "box", "box.stl", Vec2(100f, 100f), best)
        // Its biggest side down: 4 mm tall.
        assertEquals(4f, o.height(box), 1e-3f)
        // Deterministic.
        assertEquals(best, AutoOrient.best(box, tilted, Vec3(1f, 1f, 1f)))
    }

    @Test
    fun autoOrientLeavesAFlatBoxAlone() {
        val box = TestMeshes.box(0f, 0f, 0f, 30f, 20f, 4f)
        assertTrue(AutoOrient.best(box, Quat.IDENTITY, Vec3(1f, 1f, 1f)).sameRotation(Quat.IDENTITY))
        // Standing on its end, it goes down on its biggest side.
        val standing = Quat.fromEulerDeg(0f, 90f, 0f)
        val o = PlateObject(1, "box", "box.stl", Vec2.ZERO, AutoOrient.best(box, standing, Vec3(1f, 1f, 1f)))
        assertEquals(4f, o.height(box), 1e-3f)
    }

    @Test
    fun autoOrientTurnsAMushroomOntoItsCap() {
        // A wide flat cap on a thin stalk, cap up: upside down there's nothing overhanging.
        val stalk = TestMeshes.box(-2f, -2f, 0f, 2f, 2f, 20f)
        val cap = TestMeshes.box(-15f, -15f, 20f, 15f, 15f, 24f)
        val mushroom = Mesh(stalk.positions + cap.positions)
        val best = AutoOrient.best(mushroom, Quat.IDENTITY, Vec3(1f, 1f, 1f))
        val up = best.rotate(Vec3.Z)
        assertTrue(TestMeshes.near(up, -Vec3.Z, 1e-3f), "cap should go down, up is now $up")
    }

    private val bed = BedShape.rectangle(256f, 256f, 250f)

    private fun square(half: Float) = listOf(Vec2(-half, -half), Vec2(half, -half), Vec2(half, half), Vec2(-half, half))

    private fun placed(r: ArrangeResult, footprint: List<Vec2>) = Polygons.translate(Polygons.rotate(footprint, r.rotationZDeg), r.position)

    @Test
    fun fourCubesDontOverlapAndStayOnTheBed() {
        val items = (1L..4L).map { ArrangeItem(it, square(10f), position = Vec2(128f, 128f)) }
        val results = Arrange.arrange(items, bed, spacing = 6f)
        assertEquals(items.map { it.id }, results.map { it.id })
        val polys = results.map { placed(it, square(10f)) }
        results.forEach { assertEquals(0, it.plate) }
        polys.forEach { assertEquals(Placement.INSIDE, bed.placement(it, 10f)) }
        for (i in polys.indices) for (j in i + 1 until polys.size) {
            assertTrue(Polygons.convexGap(polys[i], polys[j]) >= 6f - 1e-3f, "items $i and $j are too close")
        }
        // Packed tightly around the middle of the bed.
        val all = Polygons.bounds(polys.flatten())
        assertTrue(all[2] - all[0] <= 46.5f && all[3] - all[1] <= 46.5f)
        assertEquals(128f, (all[0] + all[2]) / 2f, 1f)
        assertEquals(128f, (all[1] + all[3]) / 2f, 1f)
    }

    @Test
    fun whatDoesntFitGoesToTheNextPlate() {
        // 100 mm squares with 6 mm between them: four fit on a 256 mm bed.
        val items = (1L..5L).map { ArrangeItem(it, square(50f)) }
        val results = Arrange.arrange(items, bed, spacing = 6f)
        assertEquals(4, results.count { it.plate == 0 })
        assertEquals(1, results.count { it.plate == 1 })
        val first = results.filter { it.plate == 0 }.map { placed(it, square(50f)) }
        first.forEach { assertEquals(Placement.INSIDE, bed.placement(it, 10f)) }
        for (i in first.indices) for (j in i + 1 until first.size) assertTrue(Polygons.convexGap(first[i], first[j]) >= 6f - 1e-3f)
        // Too big for any plate: a plate of its own.
        val huge = Arrange.arrange(listOf(ArrangeItem(9, square(200f)), ArrangeItem(10, square(10f))), bed)
        assertTrue(huge[0].plate != huge[1].plate)
    }

    @Test
    fun fixedItemsStayAndOthersKeepClear() {
        val fixed = ArrangeItem(1, square(20f), fixed = true, position = Vec2(128f, 128f))
        val others = (2L..6L).map { ArrangeItem(it, square(15f)) }
        val tower = listOf(Vec2(200f, 200f), Vec2(235f, 200f), Vec2(235f, 235f), Vec2(200f, 235f))
        val results = Arrange.arrange(listOf(fixed) + others, bed, spacing = 6f, avoid = listOf(tower))
        assertEquals(ArrangeResult(1, 0, Vec2(128f, 128f)), results[0])
        val fixedPoly = Polygons.translate(square(20f), Vec2(128f, 128f))
        for (r in results.drop(1)) {
            val p = placed(r, square(15f))
            assertEquals(0, r.plate)
            assertTrue(Polygons.convexGap(p, fixedPoly) >= 6f - 1e-3f)
            assertTrue(Polygons.convexGap(p, tower) >= 6f - 1e-3f)
        }
    }

    @Test
    fun excludedAreasAreAvoided() {
        val withCorner = BedShape.rectangle(256f, 256f, 250f, excluded = listOf(listOf(Vec2(0f, 0f), Vec2(60f, 0f), Vec2(60f, 60f), Vec2(0f, 60f))))
        val items = (1L..12L).map { ArrangeItem(it, square(25f)) }
        val results = Arrange.arrange(items, withCorner, spacing = 4f)
        for (r in results.filter { it.plate == 0 }) {
            assertEquals(Placement.INSIDE, withCorner.placement(placed(r, square(25f)), 10f))
        }
    }

    @Test
    fun turnedItemsStayOnTheBed() {
        // Long thin bars, allowed to turn: wherever they end up, turned as the results say, they're on the bed.
        val bar = listOf(Vec2(-120f, -10f), Vec2(120f, -10f), Vec2(120f, 10f), Vec2(-120f, 10f))
        val results = Arrange.arrange((1L..3L).map { ArrangeItem(it, bar) }, bed, allowRotation = true)
        results.forEach { r ->
            assertEquals(0, r.plate)
            assertEquals(Placement.INSIDE, bed.placement(placed(r, bar), 1f))
        }
    }

    @Test
    fun flushingFollowsOrcasColourFormula() {
        val m = FlushVolumes.auto(listOf("#FFFFFF", "#000000", "#00AE42"))
        for (i in 0 until 3) assertEquals(0f, m[i][i], 0f)
        // Black into white needs far more purging than white into black, as in Orca.
        assertTrue(m[1][0] > m[0][1])
        // Worked through Orca's formula by hand: white to black 80 + 107, black to white 560 + 107.
        assertEquals(187f, m[0][1], 0f)
        assertEquals(667f, m[1][0], 0f)
        val doubled = FlushVolumes.auto(listOf("#FFFFFF", "#000000"), multiplier = 2f)
        assertEquals(374f, doubled[0][1], 0f)
        // Capped, and a transparent spool counts as white.
        assertEquals(300f, FlushVolumes.auto(listOf("#000000", "#FFFFFF"), maxFlush = 300)[0][1], 0f)
        assertEquals(m[1][0], FlushVolumes.auto(listOf("000000FF", "#12345600"))[0][1], 0f)
    }
}
