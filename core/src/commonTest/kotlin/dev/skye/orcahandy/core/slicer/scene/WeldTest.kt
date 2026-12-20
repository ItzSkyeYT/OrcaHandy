package dev.skye.orcahandy.core.slicer.scene

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class WeldTest {
    private fun back(w: Mesh.Welded) = FloatArray(w.triangles.size * 3) { w.corners[w.triangles[it / 3] * 3 + it % 3] }

    @Test
    fun aShapeKeepsItsTrianglesAndLosesItsCopies() {
        for (shape in Shape.entries) {
            val m = shape.mesh()
            val w = m.welded
            assertTrue(back(w).contentEquals(FloatArray(m.positions.size) { m.positions[it] + 0f }), "$shape")
            assertEquals(w.corners.size / 3, w.corners.toList().chunked(3).distinct().size, "$shape: no corner twice")
            assertTrue(w.corners.size < m.positions.size / 2, "$shape")
        }
    }

    @Test
    fun looseTrianglesComeThroughToo() {
        val r = Random(4)
        val loose = FloatArray(9 * 5000) { r.nextFloat() * 100f }
        assertTrue(back(Mesh(loose).welded).contentEquals(loose))
        assertEquals(0, Mesh(FloatArray(0)).welded.triangles.size)
    }
}
