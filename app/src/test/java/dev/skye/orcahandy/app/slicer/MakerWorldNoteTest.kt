package dev.skye.orcahandy.app.slicer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** The note kept beside a model taken from MakerWorld (Files' way back to its page, and its designer and licence). */
class MakerWorldNoteTest {
    private fun modelIn(note: String?): String {
        val dir = Files.createTempDirectory("mwnote").toFile()
        val model = File(dir, "AMS 2 Pro Assembly.3mf").apply { writeText("not a real 3mf") }
        note?.let { File(dir, "makerworld.txt").writeText(it) }
        return model.path
    }

    @Test
    fun readsTheNumberDesignerAndLicence() {
        val note = Slicer.makerWorldOf(modelIn("1283144\nMaker 05\nBY-NC-SA"))!!
        assertEquals(1283144L, note.id)
        assertEquals("From MakerWorld · by Maker 05 · BY-NC-SA", note.line)
        assertEquals(1283144L, Slicer.makerWorldIdOf(modelIn("1283144\nMaker 05\nBY-NC-SA")))
    }

    @Test
    fun aNoteFromTheMorningBuildHasOnlyTheNumber() {
        val note = Slicer.makerWorldOf(modelIn("1283144"))!!
        assertEquals(1283144L, note.id)
        assertEquals("From MakerWorld", note.line)
    }

    @Test
    fun noNoteMeansNotFromMakerWorld() {
        assertNull(Slicer.makerWorldOf(modelIn(null)))
        assertNull(Slicer.makerWorldIdOf(modelIn(null)))
    }

    @Test
    fun aDesignerWithoutANumberStillSaysWhereItCameFrom() {
        val note = Slicer.makerWorldOf(modelIn("\nSomeone\n"))!!
        assertNull(note.id)
        assertEquals("From MakerWorld · by Someone", note.line)
    }
}
