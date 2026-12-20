package dev.skye.orcahandy.core.slicer

import dev.skye.orcahandy.core.slicer.gcode.GcodeBytes
import dev.skye.orcahandy.core.slicer.gcode.GcodeMoves
import dev.skye.orcahandy.core.slicer.gcode.GcodeSolid
import dev.skye.orcahandy.core.slicer.scene.StlWriter
import dev.skye.orcahandy.core.slicer.scene.ThreeMfReader
import org.junit.Test
import java.io.File
import java.util.zip.ZipFile

/** Takes the models back out of real sliced files and says how near they are to the ones inside, where there are any. */
class RebuildLookTest {
    @Test
    fun rebuild() {
        val folder = File(System.getProperty("rebuild") ?: return)
        for (file in folder.listFiles().orEmpty().filter { it.name.endsWith(".3mf") }.sorted()) {
            val name = file.name.removeSuffix(".3mf").removeSuffix(".gcode")
            val zip = ZipFile(file)
            val from = System.nanoTime()
            val solid = GcodeSolid()
            val bytes = GcodeBytes(GcodeMoves(solid))
            val entry = zip.entries().asSequence().first { it.name.matches(Regex("Metadata/plate_\\d+\\.gcode")) }
            zip.getInputStream(entry).use { input ->
                val buffer = ByteArray(65_536)
                while (true) { val n = input.read(buffer); if (n < 0) break; bytes.write(buffer, 0, n) }
            }
            bytes.flush()
            val parts = solid.build()
            println("REBUILD $name: ${parts.size} parts in ${(System.nanoTime() - from) / 1_000_000} ms")
            for ((i, p) in parts.withIndex()) {
                val b = p.mesh.bounds
                println("REBUILD   ${p.name}: ${p.mesh.triangleCount} triangles, %.2f x %.2f x %.2f mm, %.1f mm3".format(b.size.x, b.size.y, b.size.z, p.mesh.volume))
                File(folder, "$name-$i.stl").writeBytes(StlWriter.write(p.mesh))
            }
            for (o in ThreeMfReader.read { n -> zip.getEntry(n)?.let { e -> zip.getInputStream(e).use { it.readBytes() } } }) {
                val b = o.mesh.transformedBounds(o.transform)
                println("REBUILD   was ${o.name}: ${o.mesh.triangleCount} triangles, %.2f x %.2f x %.2f mm, %.1f mm3".format(b.size.x, b.size.y, b.size.z, o.mesh.volume))
            }
        }
    }
}
