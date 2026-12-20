package dev.skye.orcahandy.core.slicer.scene

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PickingAndBedTest {
    private val cube = TestMeshes.cube(20f)
    private val near = PlateObject(1, "near", "cube.stl", Vec2(50f, 50f))
    private val far = PlateObject(2, "far", "cube.stl", Vec2(100f, 50f))
    private val scene = listOf(near to cube, far to cube)

    @Test
    fun theNearerOfTwoCubesIsPicked() {
        val hit = Picking.pick(Ray(Vec3(0f, 50f, 10f), Vec3(1f, 0f, 0f)), scene)
        assertNotNull(hit)
        hit!!
        assertEquals(1L, hit.objectId)
        assertEquals(40f, hit.point.x, 1e-3f)
        assertEquals(40f, hit.distance, 1e-3f)
        assertTrue(TestMeshes.near(Vec3(-1f, 0f, 0f), hit.normal, 1e-4f))
        // From the other side the other cube is nearer; the ray's length doesn't change distances.
        val back = Picking.pick(Ray(Vec3(200f, 50f, 10f), Vec3(-3f, 0f, 0f)), scene)!!
        assertEquals(2L, back.objectId)
        assertEquals(110f, back.point.x, 1e-3f)
        assertEquals(90f, back.distance, 1e-3f)
        assertTrue(TestMeshes.near(Vec3(1f, 0f, 0f), back.normal, 1e-4f))
    }

    @Test
    fun raysThatMissPickNothing() {
        assertNull(Picking.pick(Ray(Vec3(0f, 200f, 10f), Vec3(1f, 0f, 0f)), scene))
        assertNull(Picking.pick(Ray(Vec3(0f, 50f, 10f), Vec3(-1f, 0f, 0f)), scene)) // pointing away
        assertNull(Picking.pick(Ray(Vec3(0f, 50f, 30f), Vec3(1f, 0f, 0f)), scene)) // over the tops
    }

    @Test
    fun aFromAboveHitOnATurnedObjectHasAWorldNormal() {
        val turned = near.copy(rotation = Quat.fromEulerDeg(0f, 0f, 30f), scale = Vec3(2f, 1f, 1f))
        val hit = Picking.pick(Ray(Vec3(50f, 50f, 100f), Vec3(0f, 0f, -1f)), listOf(turned to cube))!!
        assertEquals(20f, hit.point.z, 1e-3f)
        assertTrue(TestMeshes.near(Vec3.Z, hit.normal, 1e-4f))
    }

    @Test
    fun aFineSphereIsPickedThroughItsHierarchy() {
        val sphere = TestMeshes.sphere(30f, 256, 128) // about 65 000 triangles
        val o = PlateObject(7, "ball", "ball.stl", Vec2(128f, 128f))
        val list = listOf(o to sphere)
        var hits = 0
        for (k in 0 until 50) {
            val y = 128f - 20f + k * 0.8f
            val hit = Picking.pick(Ray(Vec3(0f, y, 30f), Vec3(1f, 0f, 0f)), list) ?: continue
            hits++
            val r = (hit.point - Vec3(128f, 128f, 30f)).length()
            assertEquals(30f, r, 0.05f)
        }
        assertEquals(50, hits)
    }

    @Test
    fun raysMeetTheBed() {
        assertEquals(Vec3(10f, 0f, 0f), Picking.intersectPlane(Ray(Vec3(0f, 0f, 10f), Vec3(1f, 0f, -1f)), 0f))
        assertNull(Picking.intersectPlane(Ray(Vec3(0f, 0f, 10f), Vec3(1f, 0f, 0f)), 0f))
        assertNull(Picking.intersectPlane(Ray(Vec3(0f, 0f, 10f), Vec3(0f, 0f, 1f)), 0f))
    }

    private val bed = BedShape.rectangle(
        256f, 256f, 250f,
        excluded = listOf(listOf(Vec2(0f, 0f), Vec2(20f, 0f), Vec2(20f, 20f), Vec2(0f, 20f))),
    )

    private fun square(cx: Float, cy: Float, half: Float) =
        listOf(Vec2(cx - half, cy - half), Vec2(cx + half, cy - half), Vec2(cx + half, cy + half), Vec2(cx - half, cy + half))

    @Test
    fun objectsAreOnOffOrHalfOnTheBed() {
        assertEquals(Placement.INSIDE, bed.placement(square(128f, 128f, 10f), 20f))
        assertEquals(Placement.INSIDE, bed.placement(square(246f, 246f, 10f), 20f)) // touching the edge
        assertEquals(Placement.PARTLY_OUTSIDE, bed.placement(square(250f, 128f, 10f), 20f))
        assertEquals(Placement.OUTSIDE, bed.placement(square(300f, 128f, 10f), 20f))
        assertEquals(Placement.PARTLY_OUTSIDE, bed.placement(square(128f, 128f, 10f), 251f)) // too tall
        assertEquals(Placement.PARTLY_OUTSIDE, bed.placement(square(128f, 128f, 400f), 20f)) // the bed fits inside it
        // The excluded corner: touching it or in it.
        assertEquals(Placement.PARTLY_OUTSIDE, bed.placement(square(30f, 10f, 10f), 20f))
        assertEquals(Placement.PARTLY_OUTSIDE, bed.placement(square(10f, 10f, 5f), 20f))
        assertEquals(Placement.INSIDE, bed.placement(square(31f, 10f, 10f), 20f))
    }
}
