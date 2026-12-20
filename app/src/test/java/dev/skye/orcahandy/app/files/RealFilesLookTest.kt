package dev.skye.orcahandy.app.files

import dev.skye.orcahandy.core.slicer.gcode.GcodeBytes
import dev.skye.orcahandy.core.slicer.gcode.GcodeMoves
import dev.skye.orcahandy.core.slicer.gcode.GcodePreview
import dev.skye.orcahandy.core.slicer.gcode.GcodeShape
import dev.skye.orcahandy.core.slicer.scene.Mat4
import dev.skye.orcahandy.core.slicer.scene.MeshPicture
import dev.skye.orcahandy.core.slicer.scene.PicturePart
import dev.skye.orcahandy.core.slicer.scene.ThreeMfPlates
import dev.skye.orcahandy.core.slicer.scene.ThreeMfReader
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.File
import java.util.zip.ZipFile
import javax.imageio.ImageIO

/** Pictures of real files put in app/src/test/look (never committed) to app/build/look-*.png, to look at by eye. */
class RealFilesLookTest {
    private val dir = File("src/test/look")

    private fun save(parts: List<PicturePart>, name: String) {
        val size = 480
        val began = System.nanoTime()
        val pixels = MeshPicture.render(parts, size)
        println("$name: ${parts.sumOf { it.mesh.triangleCount }} triangles drawn in ${(System.nanoTime() - began) / 1_000_000} ms")
        val image = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB)
        image.setRGB(0, 0, size, size, pixels, 0, size)
        File("build/look-$name.png").also { it.parentFile.mkdirs(); ImageIO.write(image, "png", it) }
    }

    @Test
    fun drawsTheGcodeOfRealSlices() {
        val files = dir.listFiles { f -> f.name.endsWith(".gcode.3mf") }.orEmpty()
        assumeTrue(files.isNotEmpty())
        val colours = listOf(0xFF00AE42.toInt(), 0xFF000000.toInt(), 0xFFF2754E.toInt())
        files.sorted().forEachIndexed { i, file ->
            ZipFile(file).use { zip ->
                val entry = zip.entries().asSequence().first { it.name.endsWith(".gcode") }
                fun read(sink: GcodeMoves.Sink) = zip.getInputStream(entry).use { input ->
                    val bytes = GcodeBytes(GcodeMoves(sink))
                    val buffer = ByteArray(65_536)
                    while (true) { val n = input.read(buffer); if (n < 0) break; bytes.write(buffer, 0, n) }
                    bytes.flush()
                }
                val began = System.nanoTime()
                val shape = GcodeShape().also(::read)
                println("${file.name}: ${entry.size / 1_000_000.0} MB of G-code read in ${(System.nanoTime() - began) / 1_000_000} ms")
                assertTrue(!shape.isEmpty)
                save(listOf(PicturePart(shape.toMesh(), Mat4.identity(), colours[i % 3])), file.name.substringBefore('.'))
                val preview = GcodePreview().also(::read).build(3600)
                println("${file.name}: ${preview.layers.size} layers, ${preview.moveCount} moves, z ${preview.layers.first().z} to ${preview.layers.last().z}, ${preview.rolesUsed()}")
                assertTrue(preview.layers.size > 1)
            }
        }
    }

    @Test
    fun drawsTheMeshesOfReal3mfs() {
        val files = dir.listFiles { f -> f.name.endsWith(".3mf") && !f.name.endsWith(".gcode.3mf") }.orEmpty()
        assumeTrue(files.isNotEmpty())
        for (file in files) ZipFile(file).use { zip ->
            val objects = ThreeMfReader.read { name -> zip.getEntry(name)?.let { e -> zip.getInputStream(e).use { it.readBytes() } } }
            println("${file.name}: " + objects.map { "${it.name} (plate ${it.plate}, ${it.mesh.triangleCount} triangles, ${it.mesh.bounds.size})" })
            println("${file.name}: " + ThreeMfPlates.of(objects).parts.map { "${it.name} mesh ${it.mesh} at ${it.dx}, ${it.dy} on ${it.plate}" })
            save(objects.map { PicturePart(it.mesh, it.transform, 0xFF2F6FDE.toInt()) }, file.name.substringBefore('.'))
        }
    }
}
