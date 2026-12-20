package dev.skye.orcahandy.core.slicer.scene

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MeshPictureTest {
    private fun alpha(p: Int) = p ushr 24
    private fun red(p: Int) = (p shr 16) and 0xFF
    private fun green(p: Int) = (p shr 8) and 0xFF
    private fun blue(p: Int) = p and 0xFF

    private fun cube(colour: Int = 0xFF00AE42.toInt()) = PicturePart(TestMeshes.cube(20f), Mat4.identity(), colour)

    @Test
    fun nothingToDrawIsAllTransparent() {
        val pixels = MeshPicture.render(emptyList(), 32)
        assertEquals(32 * 32, pixels.size)
        assertTrue(pixels.all { it == 0 })
    }

    @Test
    fun aCubeFillsTheMiddleAndLeavesTheCornersClear() {
        val size = 64
        val pixels = MeshPicture.render(listOf(cube()), size)
        assertEquals(255, alpha(pixels[size / 2 * size + size / 2]))
        assertEquals(0, alpha(pixels[0]))
        assertEquals(0, alpha(pixels[size * size - 1]))
        // Fitted: the way it's longest, it reaches close to both sides (the margin is 6%).
        val columns = (0 until size).filter { x -> (0 until size).any { y -> alpha(pixels[y * size + x]) > 0 } }
        val rows = (0 until size).filter { y -> (0 until size).any { x -> alpha(pixels[y * size + x]) > 0 } }
        val longest = if (columns.size >= rows.size) columns else rows
        assertTrue(longest.first() <= 6, "starts at ${longest.first()}")
        assertTrue(longest.last() >= size - 7, "ends at ${longest.last()}")
    }

    @Test
    fun threeFacesShowInThreeShades() {
        val size = 96
        val pixels = MeshPicture.render(listOf(cube()), size, supersample = 1)
        val shades = pixels.filter { alpha(it) == 255 }.groupingBy { it }.eachCount().filterValues { it > 40 }
        assertTrue(shades.size >= 3, "shades: ${shades.size}")
    }

    @Test
    fun theColourIsKept() {
        val pixels = MeshPicture.render(listOf(cube(0xFFE03030.toInt())), 48)
        val solid = pixels.filter { alpha(it) == 255 }
        assertTrue(solid.isNotEmpty())
        assertTrue(solid.all { red(it) > green(it) && red(it) > blue(it) })
    }

    @Test
    fun flippedTrianglesLookTheSame() {
        val mesh = TestMeshes.cube(20f)
        val p = mesh.positions
        val flipped = FloatArray(p.size)
        for (t in 0 until mesh.triangleCount) {
            val o = t * 9
            // Corners a, c, b: the other winding.
            for (k in 0 until 3) {
                flipped[o + k] = p[o + k]
                flipped[o + 3 + k] = p[o + 6 + k]
                flipped[o + 6 + k] = p[o + 3 + k]
            }
        }
        val a = MeshPicture.render(listOf(PicturePart(mesh, Mat4.identity(), -1)), 40)
        val b = MeshPicture.render(listOf(PicturePart(Mesh(flipped), Mat4.identity(), -1)), 40)
        // The same picture, give or take an edge pixel rounded the other way.
        val differ = a.indices.count { a[it] != b[it] }
        assertTrue(differ < a.size / 50, "$differ pixels differ")
    }

    @Test
    fun twoObjectsOnAPlateBothShow() {
        val left = PicturePart(TestMeshes.cube(10f), Mat4.translation(-30f, 0f, 0f), 0xFFFF0000.toInt())
        val right = PicturePart(TestMeshes.cube(10f), Mat4.translation(30f, 0f, 0f), 0xFF0000FF.toInt())
        val pixels = MeshPicture.render(listOf(left, right), 64).filter { alpha(it) == 255 }
        assertTrue(pixels.any { red(it) > 0 && blue(it) == 0 })
        assertTrue(pixels.any { blue(it) > 0 && red(it) == 0 })
    }
}
