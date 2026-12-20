package dev.skye.orcahandy.core.slicer.scene

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A patch can hang over a hollow; a tap on it must still take it. */
class LayFlatHitTest {
    private fun block(x0: Float, y0: Float, z0: Float, x1: Float, y1: Float, z1: Float): FloatArray {
        val m = Shape.BLOCK.mesh(1f)
        val b = m.bounds
        return FloatArray(m.positions.size) { i ->
            val k = i % 3
            val low = floatArrayOf(b.min.x, b.min.y, b.min.z)[k]
            val span = floatArrayOf(b.size.x, b.size.y, b.size.z)[k]
            val a = floatArrayOf(x0, y0, z0)[k]
            a + (m.positions[i] - low) / span * (floatArrayOf(x1, y1, z1)[k] - a)
        }
    }

    /** A U lying open to the front (−Y): two arms and a back, so its front patch hangs over nothing but the back, 30 mm behind. */
    private val u = Mesh(block(0f, 0f, 0f, 10f, 40f, 20f) + block(50f, 0f, 0f, 60f, 40f, 20f) + block(10f, 30f, 0f, 50f, 40f, 20f))
    private val o = PlateObject(1, "U", "u", Vec2(100f, 100f))

    @Test
    fun aPatchOverAHollowIsTaken() {
        val faces = LayFlat.faces(u, o.transform(u))
        val box = o.bounds(u)
        // Straight at the middle of the front, where there's no model until the back wall.
        val eye = Vec3(box.center.x, box.min.y - 200f, box.center.z)
        val hit = LayFlat.hit(Ray(eye, Vec3(0f, 1f, 0f)), faces)
        assertNotNull(hit)
        assertEquals(-1f, hit.normal.y, 1e-3f)
        // From above and aslant, into the hollow: the floor of it is nothing; what's there is the patch on top.
        val down = LayFlat.hit(Ray(Vec3(box.center.x, box.center.y - 5f, 200f), Vec3(0f, 0.02f, -1f).normalized()), faces)
        assertNotNull(down)
        assertTrue(down.normal.z > 0.99f)
    }

    @Test
    fun theNearestOneFromTheFrontIsTaken() {
        val mesh = Shape.BLOCK.mesh()
        val at = PlateObject(1, "b", "b", Vec2(50f, 50f))
        val faces = LayFlat.faces(mesh, at.transform(mesh))
        assertEquals(6, faces.size)
        for (from in listOf(Vec3(1f, 0f, 0f), Vec3(-1f, 0f, 0f), Vec3(0f, 1f, 0f), Vec3(0f, -1f, 0f), Vec3(0f, 0f, 1f))) {
            val c = at.bounds(mesh).center
            val hit = LayFlat.hit(Ray(c + from * 100f, -from), faces)
            assertTrue(hit != null && hit.normal.dot(from) > 0.999f, "from $from: ${hit?.normal}")
            // Laid on it, that side is down.
            val laid = at.copy(rotation = LayFlat.rotationToLay(hit, at.rotation))
            assertTrue(abs(laid.rotation.rotate(from).z + 1f) < 1e-3f)
        }
        assertNull(LayFlat.hit(Ray(Vec3(200f, 200f, 10f), Vec3(1f, 0f, 0f)), faces))
    }

    @Test
    fun turnedAlongTheyAreTheSameFaces() {
        // Mirrored, stretched, turned and away from the middle.
        val at = PlateObject(1, "U", "u", Vec2(140f, 80f), Quat.fromEulerDeg(25f, -40f, 110f), Vec3(-1.5f, 1f, 2f), raised = 3f)
        val afresh = LayFlat.faces(u, at.transform(u)).sortedByDescending { it.area }
        val along = LayFlat.placed(LayFlat.faces(u, at.scale), u, at)
        assertEquals(afresh.size, along.size)
        for (f in afresh) {
            val same = along.maxBy { it.normal.dot(f.normal) }
            assertTrue(same.normal.dot(f.normal) > 0.9999f)
            assertEquals(f.area, same.area, f.area * 1e-3f)
            assertEquals(f.outline[0].dot(f.normal), same.outline[0].dot(f.normal), 1e-2f)
        }
    }
}
