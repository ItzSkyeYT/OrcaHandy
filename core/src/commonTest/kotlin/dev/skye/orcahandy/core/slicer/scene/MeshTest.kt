package dev.skye.orcahandy.core.slicer.scene

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

class MeshTest {
    private fun assertFormatError(block: () -> Unit) {
        try {
            block()
            fail("expected a MeshFormatException")
        } catch (e: MeshFormatException) {
            assertTrue(e.message!!.isNotBlank())
        }
    }

    @Test
    fun binaryStlIsReadEvenWhenItsHeaderSaysSolid() {
        val cube = TestMeshes.cube(20f)
        for (header in listOf("binary from somewhere", "solid exported by a tool that lies")) {
            val mesh = StlReader.read(TestMeshes.binaryStl(cube, header))
            assertEquals(12, mesh.triangleCount)
            assertEquals(Box3(Vec3.ZERO, Vec3(20f, 20f, 20f)), mesh.bounds)
            assertTrue(cube.positions.contentEquals(mesh.positions))
        }
    }

    @Test
    fun asciiStlIsRead() {
        val tet = TestMeshes.regularTetrahedron(10f)
        val mesh = StlReader.read(TestMeshes.asciiStl(tet).encodeToByteArray())
        assertEquals(4, mesh.triangleCount)
        assertEquals(Box3(Vec3(-10f, -10f, -10f), Vec3(10f, 10f, 10f)), mesh.bounds)
    }

    @Test
    fun degenerateTrianglesAreDropped() {
        val text = TestMeshes.asciiStl(TestMeshes.cube(10f)).replace(
            "endsolid test",
            """facet normal 0 0 0
                 outer loop
                   vertex 1 1 1
                   vertex 1 1 1
                   vertex 2 2 2
                 endloop
               endfacet
               facet normal 0 0 0
                 outer loop
                   vertex 0 0 0
                   vertex 1 1 1
                   vertex 2 2 2
                 endloop
               endfacet
               endsolid test""",
        )
        assertEquals(12, StlReader.read(text.encodeToByteArray()).triangleCount)
    }

    @Test
    fun garbageIsNotAnStl() {
        assertFormatError { StlReader.read(ByteArray(0)) }
        assertFormatError { StlReader.read("hello there, not a model".encodeToByteArray()) }
        assertFormatError { StlReader.read(Random(7).nextBytes(1000).also { it[80] = 0x7f; it[83] = 0x7f }) }
        assertFormatError { StlReader.read("solid empty\nendsolid empty\n".encodeToByteArray()) }
        // A binary file that says it has no triangles.
        assertFormatError { StlReader.read(ByteArray(84)) }
    }

    @Test
    fun objPolygonsAndNegativeIndicesAreRead() {
        val obj = """
            # a 10 mm cube made of quads
            o cube
            v 0 0 0
            v 10 0 0
            v 10 10 0
            v 0 10 0
            v 0 0 10
            v 10 0 10
            v 10 10 10
            v 0 10 10
            vt 0 0
            vn 0 0 1
            f 1 4 3 2
            f 5/1/1 6/1/1 7/1/1 8/1/1
            f 1//1 2//1 6//1 5//1
            f -5 -1 -2 -6
            f 1/1 5/1 8/1 4/1
            f 2 3 7 6
        """.trimIndent()
        val mesh = ObjReader.read(obj)
        assertEquals(12, mesh.triangleCount)
        assertEquals(Box3(Vec3.ZERO, Vec3(10f, 10f, 10f)), mesh.bounds)
        assertEquals(1000f, mesh.volume, 1e-3f)
    }

    @Test
    fun objMistakesAreReported() {
        assertFormatError { ObjReader.read("v 0 0 0\nv 1 0 0\nf 1 2 3\n") }
        assertFormatError { ObjReader.read("v 0 0 0\n") }
        assertFormatError { ObjReader.read("v 0 0 zero\n") }
        assertEquals(1, ModelReader.read("tri.OBJ", "v 0 0 0\nv 1 0 0\nv 0 1 0\nf 1 2 3\n".encodeToByteArray()).triangleCount)
    }

    @Test
    fun normalsFaceOutwards() {
        val cube = TestMeshes.cube(10f)
        val n = cube.normals
        // Triangle 0 is on the bottom, triangle 2 on the top.
        assertEquals(Vec3(0f, 0f, -1f), Vec3(n[0], n[1], n[2]))
        assertEquals(Vec3(0f, 0f, 1f), Vec3(n[18], n[19], n[20]))
        assertEquals(1000f, cube.volume, 1e-3f)
        assertTrue(TestMeshes.near(Vec3(5f, 5f, 5f), cube.centroid))
    }

    @Test
    fun theHullOfACubeIsTheCube() {
        val hull = TestMeshes.cube(20f).convexHull()
        assertEquals(12, hull.triangleCount)
        assertEquals(8000f, hull.volume, 1e-2f)
    }

    @Test
    fun theHullHoldsEveryPoint() {
        val rnd = Random(42)
        val soup = FloatArray(9 * 400) { rnd.nextFloat() * 50f - 25f }
        val mesh = Mesh(soup)
        val hull = mesh.convexHull()
        assertTrue(hull.triangleCount >= 4)
        assertTrue(hull.volume > 0f)
        val hn = hull.normals
        for (t in 0 until hull.triangleCount) {
            val n = Vec3(hn[t * 9], hn[t * 9 + 1], hn[t * 9 + 2])
            val a = Vec3(hull.positions[t * 9], hull.positions[t * 9 + 1], hull.positions[t * 9 + 2])
            for (v in 0 until soup.size / 3) {
                val p = Vec3(soup[v * 3], soup[v * 3 + 1], soup[v * 3 + 2])
                assertTrue(n.dot(p - a) <= 1e-3f, "point $v is outside face $t")
            }
        }
        // A sphere's hull is closed and about its volume.
        val sphere = TestMeshes.sphere(10f, 32, 16)
        val sh = sphere.convexHull()
        assertEquals(sphere.volume, sh.volume, sphere.volume * 1e-3f)
    }

    @Test
    fun aFlatMeshHasNoHullButStillAFootprint() {
        val flat = Mesh(floatArrayOf(0f, 0f, 0f, 10f, 0f, 0f, 0f, 10f, 0f, 10f, 0f, 0f, 10f, 10f, 0f, 0f, 10f, 0f))
        assertEquals(0, flat.convexHull().triangleCount)
        assertEquals(100f, Polygons.area(flat.footprint(Mat4.identity())), 1e-4f)
    }

    @Test
    fun theTransformKeepsTheLowestPointOnTheBed() {
        val mesh = TestMeshes.box(5f, 5f, 5f, 35f, 25f, 9f)
        for (rotation in listOf(Quat.IDENTITY, Quat.fromEulerDeg(30f, 45f, 10f), Quat.fromEulerDeg(-80f, 0f, 200f), Quat.fromEulerDeg(180f, 0f, 0f))) {
            val o = PlateObject(1, "box", "box.stl", Vec2(128f, 100f), rotation, Vec3(1.5f, 1f, 2f))
            val m = o.transform(mesh)
            val b = mesh.transformedBounds(m)
            assertEquals(0f, b.min.z, 1e-4f)
            assertEquals(0f, mesh.lowestZ(m), 1e-4f)
            // A box turned about its centre keeps that centre over the position.
            assertEquals(128f, b.center.x, 1e-3f)
            assertEquals(100f, b.center.y, 1e-3f)
            // Same answers once the hull is there.
            mesh.convexHull()
            assertEquals(b, mesh.transformedBounds(m))
        }
    }

    @Test
    fun theFootprintIsTheOutlineFromAbove() {
        val mesh = TestMeshes.box(0f, 0f, 0f, 30f, 10f, 5f)
        val o = PlateObject(1, "box", "box.stl", Vec2(100f, 100f))
        val fp = o.footprint(mesh)
        assertEquals(4, fp.size)
        assertEquals(300f, Polygons.signedArea(fp), 1e-3f) // counter-clockwise
        val turned = o.copy(rotation = Quat.axisAngle(Vec3.Z, (kotlin.math.PI / 2).toFloat())).footprint(mesh)
        val b = Polygons.bounds(turned)
        assertEquals(10f, b[2] - b[0], 1e-3f)
        assertEquals(30f, b[3] - b[1], 1e-3f)
    }
}
