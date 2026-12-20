package dev.skye.orcahandy.app.files

import dev.skye.orcahandy.core.slicer.scene.Mat4
import dev.skye.orcahandy.core.slicer.scene.Mesh
import dev.skye.orcahandy.core.slicer.scene.MeshPicture
import dev.skye.orcahandy.core.slicer.scene.PicturePart
import dev.skye.orcahandy.core.slicer.scene.StlReader
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.cos
import kotlin.math.sin

/**
 * Draws a few models to app/build/mesh-picture-*.png, to look at by eye (the pictures on the Files tab's
 * cards). The checks here only make sure something was drawn; MeshPictureTest (core) checks the rules.
 */
class MeshPictureLookTest {
    private fun torus(big: Float, small: Float, n: Int = 48, m: Int = 24): Mesh {
        val out = ArrayList<Float>()
        fun p(i: Int, j: Int): FloatArray {
            val u = 2 * Math.PI * i / n
            val v = 2 * Math.PI * j / m
            val r = big + small * cos(v)
            return floatArrayOf((r * cos(u)).toFloat(), (r * sin(u)).toFloat(), (small * sin(v) + small).toFloat())
        }
        for (i in 0 until n) for (j in 0 until m) {
            val a = p(i, j); val b = p(i + 1, j); val c = p(i + 1, j + 1); val d = p(i, j + 1)
            listOf(a, b, c, a, c, d).forEach { q -> q.forEach { out.add(it) } }
        }
        return Mesh(out.toFloatArray())
    }

    private fun save(pixels: IntArray, size: Int, name: String): File {
        val image = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB)
        image.setRGB(0, 0, size, size, pixels, 0, size)
        return File("build/mesh-picture-$name.png").also { it.parentFile.mkdirs(); ImageIO.write(image, "png", it) }
    }

    @Test
    fun drawsATorusAndTheBedModel() {
        val size = 256
        val torus = MeshPicture.render(listOf(PicturePart(torus(30f, 10f), Mat4.identity(), 0xFF00AE42.toInt())), size)
        assertTrue(save(torus, size, "torus").length() > 1000)
        val bed = StlReader.read(File("src/main/assets/slicer/bed/bbl-3dp-X1.stl").readBytes())
        val plate = MeshPicture.render(
            listOf(
                PicturePart(bed, Mat4.identity(), 0xFF9AA0A6.toInt()),
                PicturePart(torus(25f, 8f), Mat4.translation(128f, 128f, 0f), 0xFFF2754E.toInt()),
            ),
            size,
        )
        assertTrue(save(plate, size, "plate").length() > 1000)
    }
}
