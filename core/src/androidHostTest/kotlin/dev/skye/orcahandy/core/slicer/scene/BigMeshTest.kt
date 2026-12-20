package dev.skye.orcahandy.core.slicer.scene

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A model the size of a detailed print (about 300 000 triangles): everything stays quick. */
class BigMeshTest {
    private inline fun <T> timed(label: String, block: () -> T): T {
        val start = System.nanoTime()
        val result = block()
        println("$label: ${(System.nanoTime() - start) / 1_000_000} ms")
        return result
    }

    @Test
    fun aThreeHundredThousandTriangleModelStaysQuick() {
        val start = System.nanoTime()
        val sphere = TestMeshes.sphere(40f, 600, 256)
        assertTrue(sphere.triangleCount > 300_000)
        val o = PlateObject(1, "ball", "ball.stl", Vec2(128f, 128f), Quat.fromEulerDeg(10f, 20f, 30f))
        timed("transform before the hull") { o.transform(sphere) }
        timed("footprint before the hull") { sphere.footprint(o.transform(sphere)) }
        val hull = timed("hull") { sphere.convexHull() }
        // Every corner of a sphere is on its hull: the hardest case for quickhull.
        assertEquals(sphere.volume, hull.volume, sphere.volume * 1e-3f)
        timed("footprint after the hull") { sphere.footprint(o.transform(sphere)) }
        timed("picking hierarchy") { sphere.prepare() }
        var hits = 0
        timed("1000 picks") {
            for (k in 0 until 1000) {
                val y = 128f - 39f + k * 0.078f
                if (Picking.pick(Ray(Vec3(0f, y, 40f), Vec3(1f, 0f, 0f)), listOf(o to sphere)) != null) hits++
            }
        }
        assertEquals(1000, hits)
        timed("lay flat") { LayFlat.faces(sphere, o.transform(sphere)) }
        timed("auto-orient") { AutoOrient.best(sphere, o.rotation, o.scale) }
        val seconds = (System.nanoTime() - start) / 1e9
        println("all: $seconds s")
        // Generous: only something gone quadratic would come near this.
        assertTrue("took $seconds s", seconds < 60.0)
    }
}
