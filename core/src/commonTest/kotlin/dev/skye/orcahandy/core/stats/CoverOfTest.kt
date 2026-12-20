package dev.skye.orcahandy.core.stats

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CoverOfTest {
    private fun print(name: String, started: Long, cover: String?) = PrintRecord(
        id = "$name$started", source = PrintSource.BAMBU_CLOUD, printerId = null, printerName = null,
        jobName = name, startedAtEpochMs = started, coverUrl = cover,
    )

    @Test
    fun theLatestPrintOfThatVeryFile() {
        val prints = listOf(
            print("Carabiner", 1, "https://x/old"), print("carabiner", 5, "https://x/new"),
            print("Carabiner v2", 9, "https://x/other"), print("Carabiner", 7, null),
        )
        assertEquals("https://x/new", prints.coverOf("Carabiner.gcode.3mf"))
        assertEquals("https://x/other", prints.coverOf("Carabiner_v2.3mf"))
        assertNull(prints.coverOf("Carabiner lid.3mf"))
        assertNull(prints.coverOf(".3mf"))
    }

    @Test
    fun finishedPrintsWithoutGramsGetTheirFiles() {
        val maze = print("Maze_Puzzle_Box_-_Honeycomb_design", 1, null).copy(printerId = "p2s", result = PrintResult.FINISHED)
        val prints = listOf(
            maze, maze.copy(id = "stopped", result = PrintResult.FAILED), maze.copy(id = "known", weightGrams = 5.0),
            maze.copy(id = "elsewhere", printerId = "other"), maze.copy(id = "another", jobName = "Maze"),
        )
        val used = listOf("Maze_Puzzle_Box_-_Honeycomb_design.gcode.3mf" to listOf(FilamentUse("PLA", "#000000FF", 70.0), FilamentUse("PETG", null, 9.3)))
        val changed = prints.withGramsFrom("p2s", used)
        assertEquals(listOf(maze.id), changed.map { it.id })
        assertEquals(79.3, changed.single().weightGrams)
        assertEquals(listOf("PLA", "PETG"), changed.single().filaments.map { it.type })
        // Once given, they stay: nothing left to change.
        assertEquals(emptyList(), changed.withGramsFrom("p2s", used))
    }
}
