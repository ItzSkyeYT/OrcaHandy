package dev.skye.orcahandy.core.lan

import dev.skye.orcahandy.core.lan.PrinterFile
import kotlin.test.Test
import kotlin.test.assertEquals

class PrinterFileCopiesTest {
    @Test
    fun theSamePrintInSeveralFoldersShowsOnceAsTheNewest() {
        // A P2S with three of the same file in the list.
        val files = listOf(
            PrinterFile("/Laying_Whippet_Statue.gcode.3mf", "Laying_Whippet_Statue.gcode.3mf", 6_600_000, 1_765_400_000),
            PrinterFile("/cache/Laying_Whippet_Statue.3mf", "Laying_Whippet_Statue.3mf", 6_600_120, 1_765_450_000),
            PrinterFile("/model/Laying Whippet Statue.gcode.3mf", "Laying Whippet Statue.gcode.3mf", 6_600_000, 1_765_300_000),
            PrinterFile("/Carabiner.gcode.3mf", "Carabiner.gcode.3mf", 530_000, 1_765_200_000),
        )
        assertEquals(listOf("/cache/Laying_Whippet_Statue.3mf", "/Carabiner.gcode.3mf"), BambuFileFrames.distinctCopies(files).map { it.path })
    }

    @Test
    fun aReSliceOfTheSameNameStays() {
        val files = listOf(
            PrinterFile("/Cube.gcode.3mf", "Cube.gcode.3mf", 1_200_000, 2),
            PrinterFile("/cache/Cube.3mf", "Cube.3mf", 2_900_000, 3),
        )
        assertEquals(2, BambuFileFrames.distinctCopies(files).size)
    }

    @Test
    fun differentNamesStay() {
        val files = listOf(
            PrinterFile("/Cube.gcode.3mf", "Cube.gcode.3mf", 1, 2),
            PrinterFile("/Cube_v2.gcode.3mf", "Cube_v2.gcode.3mf", 1, 1),
        )
        assertEquals(2, BambuFileFrames.distinctCopies(files).size)
    }
}
