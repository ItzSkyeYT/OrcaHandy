package dev.skye.orcahandy.core.slicer

import dev.skye.orcahandy.core.slicer.preview.PreviewPaths
import dev.skye.orcahandy.core.slicer.preview.PreviewReader
import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.io.File

/** How many lines of real slices' preview.bin files can be seen, and how long it takes to know (-Porcahandy.rebuild=<folder>). */
class ShellLookTest {
    @Test
    fun count() {
        for (file in File(System.getProperty("rebuild") ?: return).listFiles().orEmpty().filter { it.name.endsWith(".bin") }) {
            val p = PreviewReader.read(file.readBytes())
            repeat(3) {
                val paths = PreviewPaths.of(p)
                val from = System.nanoTime()
                val split = runBlocking { paths.split(p) }
                println("SHELL ${file.name}: ${split?.shell?.from?.last()} of ${paths.lineCount}, inside ${split?.inside?.from?.last()}, ${(System.nanoTime() - from) / 1_000_000} ms")
            }
        }
    }
}
