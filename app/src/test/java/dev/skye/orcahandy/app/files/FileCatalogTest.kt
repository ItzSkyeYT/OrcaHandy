package dev.skye.orcahandy.app.files

import dev.skye.orcahandy.app.slicer.SliceRecord
import dev.skye.orcahandy.app.slicer.SlicerModel
import dev.skye.orcahandy.core.JobFile
import dev.skye.orcahandy.core.JobSource
import org.junit.Assert.assertEquals
import org.junit.Test

class FileCatalogTest {
    private fun slice(id: String, name: String, at: Long, seconds: Long) = SliceRecord(
        id = id, modelName = name, file3mf = "/s/$id/$name.gcode.3mf", gcode = "/s/$id/plate_1.gcode",
        printSeconds = seconds, weightGrams = 10.0, filamentMm = 1000.0, layers = 100, process = "p", filament = "f",
        filamentColour = null, bedType = "Textured PEI Plate", createdAt = at,
    )

    private val items = FileCatalog.build(
        slices = listOf(slice("a", "Benchy", 300, 4000), slice("b", "Clip x4", 100, 2000)),
        models = listOf(SlicerModel("m", "Phone stand.stl", "/m/stand.stl", 2_000_000, 200)),
        timelapses = listOf(Timelapse("content://v/1", "Bénchy timelapse.mp4", 400, 5_000_000, 24_000)),
        printers = listOf(
            Triple("p2s", "P2S", listOf(JobFile("/hook.gcode.3mf", "hook.gcode.3mf", 900_000, JobSource.PRINTER_STORAGE))),
            Triple("a1", "A1 mini", null),
        ),
    )

    private fun titles(list: List<FileItem>) = list.map { it.title }

    @Test
    fun theTitleDropsTheFileEnding() {
        assertEquals("3DBenchy", shortTitle("3DBenchy.gcode.3mf"))
        assertEquals("stand", shortTitle("/sdcard/stand.STL"))
        assertEquals(".gcode", shortTitle(".gcode"))
        assertEquals("notes.txt", shortTitle("notes.txt"))
    }

    @Test
    fun aPrintersFilesAreSortedIntoKindsByName() {
        assertEquals(FileKind.SLICE, kindOfName("hook.gcode.3mf"))
        assertEquals(FileKind.SLICE, kindOfName("old.GCODE"))
        assertEquals(FileKind.TIMELAPSE, kindOfName("video_2026-12-13.mp4"))
        assertEquals(FileKind.MODEL, kindOfName("part.stl"))
        assertEquals(FileKind.OTHER, kindOfName("log.txt"))
    }

    @Test
    fun theSlicesCategoryHoldsThePhonesAndThePrintersSlices() {
        val all = FileCatalog.select(items, FileKind.SLICE, PLACE_ALL, "", FileSort.NEWEST)
        // Newest first; the printer's file has no date, so it goes last.
        assertEquals(listOf("Benchy", "Clip x4", "hook"), titles(all))
        assertEquals(listOf("Benchy", "Clip x4"), titles(FileCatalog.select(items, FileKind.SLICE, PLACE_PHONE, "", FileSort.NEWEST)))
        assertEquals(listOf("hook"), titles(FileCatalog.select(items, FileKind.SLICE, "p2s", "", FileSort.NEWEST)))
    }

    @Test
    fun aPrintersCardShowsEveryKindOnIt() {
        assertEquals(listOf("hook"), titles(FileCatalog.select(items, null, "p2s", "", FileSort.NEWEST)))
        assertEquals(emptyList<String>(), titles(FileCatalog.select(items, null, "a1", "", FileSort.NEWEST)))
    }

    @Test
    fun searchNeedsEveryWordInAnyCaseWithoutAccents() {
        assertEquals(listOf("Bénchy timelapse", "Benchy"), titles(FileCatalog.select(items, null, PLACE_ALL, "benchy", FileSort.NEWEST)))
        assertEquals(listOf("Bénchy timelapse"), titles(FileCatalog.select(items, null, PLACE_ALL, "TIMELAPSE bench", FileSort.NEWEST)))
        assertEquals(listOf("Clip x4"), titles(FileCatalog.select(items, null, PLACE_ALL, "  clip  ", FileSort.NEWEST)))
    }

    @Test
    fun sortsPutWhatIsUnknownLast() {
        assertEquals(
            listOf("Bénchy timelapse", "Phone stand", "hook", "Benchy", "Clip x4"),
            titles(FileCatalog.select(items, null, PLACE_ALL, "", FileSort.SIZE)),
        )
        assertEquals(
            listOf("Benchy", "Clip x4", "Bénchy timelapse", "Phone stand", "hook"),
            titles(FileCatalog.select(items, null, PLACE_ALL, "", FileSort.PRINT_TIME)),
        )
        assertEquals(
            listOf("Benchy", "Bénchy timelapse", "Clip x4", "hook", "Phone stand"),
            titles(FileCatalog.select(items, null, PLACE_ALL, "", FileSort.NAME)),
        )
    }
}
