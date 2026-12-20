package dev.skye.orcahandy.core.slicer.scene

import kotlin.math.PI
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ShapesTest {
    /** What it encloses: positive when it's closed and faces out. */
    private fun volume(mesh: Mesh): Float {
        var v = 0.0
        val p = mesh.positions
        for (t in 0 until mesh.triangleCount) {
            fun at(k: Int) = Vec3(p[t * 9 + k * 3], p[t * 9 + k * 3 + 1], p[t * 9 + k * 3 + 2])
            v += at(0).dot(at(1).cross(at(2))) / 6.0
        }
        return v.toFloat()
    }

    /** Every edge is used once each way round: nothing open, nothing double. */
    private fun assertClosed(name: String, mesh: Mesh) {
        val edges = HashMap<Pair<Vec3, Vec3>, Int>()
        val p = mesh.positions
        for (t in 0 until mesh.triangleCount) {
            val c = (0..2).map { k -> Vec3(p[t * 9 + k * 3], p[t * 9 + k * 3 + 1], p[t * 9 + k * 3 + 2]) }
            for (k in 0..2) {
                val edge = c[k] to c[(k + 1) % 3]
                assertTrue(edge.first != edge.second, "$name: a triangle with no length")
                edges[edge] = (edges[edge] ?: 0) + 1
            }
        }
        for ((edge, n) in edges) assertEquals(n, edges[edge.second to edge.first], "$name: the edge $edge")
    }

    @Test
    fun eachIsClosedOnTheBedAndAsBigAsAsked() {
        val whole = mapOf(Shape.BLOCK to 8000f, Shape.CYLINDER to (PI * 2000).toFloat(), Shape.BALL to (PI * 4000 / 3).toFloat(), Shape.CONE to (PI * 2000 / 3).toFloat())
        for (shape in Shape.entries) {
            val mesh = shape.mesh(20f)
            assertClosed(shape.label, mesh)
            assertEquals(0f, mesh.bounds.min.z, 1e-4f, shape.label)
            assertEquals(20f, mesh.bounds.max.z, 1e-4f, shape.label)
            assertEquals(20f, mesh.bounds.size.x, 0.02f, shape.label)
            // Round ones are many-sided: a hair less than the true one.
            assertEquals(whole.getValue(shape), volume(mesh), whole.getValue(shape) * 0.003f, shape.label)
        }
    }

    @Test
    fun joinedTheyStayWhereTheyWere() {
        val block = Shape.BLOCK.mesh(20f)
        val under = PlateObject(1, "Box", "a", Vec2(100f, 100f))
        val over = PlateObject(2, "Block", "b", Vec2(110f, 100f), scale = Vec3(0.5f, 0.5f, 0.5f), raised = 18f)
        assertEquals(18f, over.bounds(block).min.z, 1e-4f)
        val one = joined(listOf(block to under.transform(block), block to over.transform(block)))
        assertEquals(24, one.triangleCount)
        assertEquals(Vec3(90f, 90f, 0f), one.bounds.min)
        assertEquals(Vec3(115f, 110f, 28f), one.bounds.max)
        assertEquals(9000f, volume(one), 1f)
        // The object made of it stands in the same place.
        val box = one.bounds
        val placed = PlateObject(3, "Box", "c", Vec2(box.center.x, box.center.y)).bounds(one)
        assertTrue((placed.min - box.min).length() < 1e-3f && (placed.max - box.max).length() < 1e-3f)
    }

    @Test
    fun aMirroredOneStillFacesOut() {
        val cone = Shape.CONE.mesh(20f)
        val one = joined(listOf(cone to Mat4.scale(-1f, 1f, 1f)))
        assertEquals(volume(cone), volume(one), 0.5f)
    }
}
