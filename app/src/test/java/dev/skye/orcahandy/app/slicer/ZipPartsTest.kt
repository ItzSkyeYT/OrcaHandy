package dev.skye.orcahandy.app.slicer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** What a zip of models gives the Slicer (Slicer.openZip), checked without a phone. */
class ZipPartsTest {
    private fun zipOf(vararg entries: Pair<String, String>): File {
        val f = Files.createTempFile("parts", ".zip").toFile()
        ZipOutputStream(f.outputStream()).use { z ->
            entries.forEach { (name, text) -> z.putNextEntry(ZipEntry(name)); z.write(text.toByteArray()); z.closeEntry() }
        }
        return f
    }

    @Test
    fun takesModelsByTheirBareNamesAndCountsStepFiles() {
        val zip = zipOf(
            "cube_a.stl" to "solid a", "parts/cube_b.STL" to "solid b", "parts/sub/lid.3mf" to "pk", "box.obj" to "v 0 0 0",
            "parts/cad.step" to "ISO", "parts/cad2.STP" to "ISO", "readme.txt" to "hi", "parts/" to "",
            "__MACOSX/parts/._cube_b.stl" to "junk", ".hidden.stl" to "x", "parts/__MACOSX/x.stl" to "junk",
        )
        val (entries, steps) = ZipFile(zip).use { Slicer.zipModelEntries(it) }
        assertEquals(listOf("cube_a.stl", "cube_b.STL", "lid.3mf", "box.obj"), entries.map { it.second })
        assertEquals(2, steps)
    }

    @Test
    fun nothingLandsOutsideItsOwnFolder() {
        val zip = zipOf("../../evil.stl" to "solid e", "..\\..\\win.stl" to "solid w", "/abs/path/root.stl" to "solid r", "a/../../up.stl" to "solid u")
        val names = ZipFile(zip).use { Slicer.zipModelEntries(it).first.map { e -> e.second } }
        assertEquals(listOf("evil.stl", "win.stl", "root.stl", "up.stl"), names)
        assertTrue(names.none { '/' in it || '\\' in it || it.startsWith(".") })
    }

    @Test
    fun theCopyStopsPastItsCap() {
        val out = ByteArrayOutputStream()
        assertEquals(10L, Slicer.copyCapped(ByteArrayInputStream(ByteArray(10)), out, 0L, 10L) { "too big" })
        val e = assertThrows(IllegalStateException::class.java) {
            Slicer.copyCapped(ByteArrayInputStream(ByteArray(11)), ByteArrayOutputStream(), 0L, 10L) { "too big" }
        }
        assertEquals("too big", e.message)
        // Counting goes on across parts: what came before counts against the same cap.
        assertThrows(IllegalStateException::class.java) { Slicer.copyCapped(ByteArrayInputStream(ByteArray(5)), ByteArrayOutputStream(), 8L, 10L) { "too big" } }
    }
}
