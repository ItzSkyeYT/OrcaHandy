package dev.skye.orcahandy.app.slicer

import dev.skye.orcahandy.app.files.FileFacts
import dev.skye.orcahandy.app.files.FileItem
import dev.skye.orcahandy.app.files.PrintedFile
import dev.skye.orcahandy.app.files.PrinterFilesMemory
import dev.skye.orcahandy.app.files.PrinterVideos
import dev.skye.orcahandy.app.files.PrinterFileReader
import dev.skye.orcahandy.core.JobFile
import dev.skye.orcahandy.core.JobSource
import dev.skye.orcahandy.core.slicer.gcode.GcodePreview
import dev.skye.orcahandy.core.slicer.scene.StlReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class OpenFilesTest {
    @get:Rule val folder = TemporaryFolder()

    private fun mesh(id: Int, size: Int) = """<object id="$id" type="model"><mesh><vertices>
        <vertex x="0" y="0" z="0"/><vertex x="$size" y="0" z="0"/><vertex x="0" y="$size" z="0"/><vertex x="0" y="0" z="$size"/></vertices>
        <triangles><triangle v1="0" v2="2" v3="1"/><triangle v1="0" v2="1" v3="3"/><triangle v1="0" v2="3" v3="2"/><triangle v1="1" v2="2" v3="3"/></triangles></mesh></object>"""

    /** Two objects on a plate, each in its own file, as Bambu Studio saves them; with its G-code when [sliced]. */
    private fun project(sliced: Boolean) = buildMap {
        put("3D/3dmodel.model", """<model><resources>
            <object id="2"><components><component p:path="/3D/Objects/Box &amp; lid.model" objectid="1"/></components></object>
            <object id="4"><components><component p:path="/3D/Objects/b.model" objectid="3"/></components></object></resources>
            <build><item objectid="2" transform="1 0 0 0 1 0 0 0 1 80 100 0"/><item objectid="4" transform="1 0 0 0 1 0 0 0 1 120 100 0"/></build></model>""")
        put("3D/Objects/Box & lid.model", "<model><resources>${mesh(1, 10)}</resources></model>")
        put("3D/Objects/b.model", "<model><resources>${mesh(3, 10)}</resources></model>")
        put("Metadata/model_settings.config", """<config><object id="2"><metadata key="name" value="Box.stl"/></object></config>""")
        if (sliced) {
            put("Metadata/plate_2.gcode", "M83\n;LAYER_CHANGE\nG1 X0 Y0 Z0.2 F600\n;TYPE:Outer wall\nG1 X10 E1\n;LAYER_CHANGE\nG1 Z0.4\nG1 X0 E1\n")
            put("Metadata/slice_info.config", """<config><plate><metadata key="index" value="2"/><metadata key="prediction" value="3600"/><metadata key="weight" value="12.5"/><filament id="1" type="PETG" color="#FF0000" used_g="12.5"/></plate></config>""")
        }
    }

    private fun zip(name: String, files: Map<String, String>): File = folder.newFolder().resolve(name).also { file ->
        ZipOutputStream(file.outputStream()).use { z -> files.forEach { (n, text) -> z.putNextEntry(ZipEntry(n)); z.write(text.toByteArray()); z.closeEntry() } }
    }

    private fun model(file: File) = SlicerModel("m1", file.name.substringBeforeLast('.'), file.path, file.length(), 0)

    @Test
    fun a3mfsObjectsBecomeStlsNextToIt() {
        val m = model(zip("thing.3mf", project(sliced = false)))
        val parts = ModelParts.of(m)
        assertEquals(listOf("Box", "thing"), parts.map { it.name })
        assertEquals(listOf("m1#1", "m1#2"), parts.map { it.source })
        assertEquals(listOf(-20f, 20f), parts.map { it.offset!!.x })
        for (p in parts) assertEquals(4, StlReader.read(File(ModelParts.path(m.path, p.source)).readBytes()).triangleCount)
        // Opened again, it's read from what was kept.
        assertEquals(parts, ModelParts.of(m))
    }

    @Test
    fun anStlIsItself() {
        val m = SlicerModel("m2", "cube", "/x/cube.stl", 1, 0)
        assertEquals(listOf(ModelPart("m2", "cube")), ModelParts.of(m))
        assertEquals("/x/cube.stl", ModelParts.path(m.path, "m2"))
    }

    @Test
    fun a3mfWithNothingToSliceSaysSo() {
        val m = model(zip("empty.3mf", mapOf("3D/3dmodel.model" to "<model><resources/><build/></model>")))
        assertEquals("empty has no 3D model in it.", assertThrows(IllegalStateException::class.java) { ModelParts.of(m) }.message)
        assertFalse(ModelParts.hasModel(File(m.path)))
    }

    /** A 20 mm square, 1 mm high, under the number Bambu Studio gives it; no model in the file. */
    private fun layersOnly() = mapOf(
        "3D/3dmodel.model" to """<model><metadata name="DesignModelId">US775714379ed30</metadata><metadata name="Title">Lid &amp; box</metadata>
            <metadata name="Designer">Oak & Nozzle</metadata><resources/><build/></model>""",
        "Metadata/slice_info.config" to """<config><plate><metadata key="index" value="1"/><object identify_id="45" name="lid.stl" skipped="false" /></plate></config>""",
        "Metadata/plate_1.gcode" to buildString {
            append("M83\nG90\n; FEATURE: Custom\nG1 X5 Y5 E9\n")
            for (n in 1..5) append(
                "; CHANGE_LAYER\n; LAYER_HEIGHT: 0.2\nG1 Z${n * 0.2f}\n; start printing object, unique label id: 45\nG1 X90.21 Y90.21\n; FEATURE: Outer wall\n; LINE_WIDTH: 0.42\n" +
                    "G1 X109.79 Y90.21 E1\nG1 X109.79 Y109.79 E1\nG1 X90.21 Y109.79 E1\nG1 X90.21 Y90.3 E1\n; stop printing object, unique label id: 45\n",
            )
        },
    )

    @Test
    fun aSlicedFileWithoutAModelGetsOneFromItsLayers() {
        val file = zip("lid.gcode.3mf", layersOnly())
        assertFalse(ModelParts.hasModel(file))
        val m = model(file)
        val part = ModelParts.of(m).single()
        assertEquals("lid", part.name)
        val box = StlReader.read(File(ModelParts.path(m.path, part.source)).readBytes()).bounds
        assertEquals(20f, box.size.x, 0.02f)
        assertEquals(1f, box.size.z, 0.001f)
        assertEquals(ModelParts.Design("Lid & box", "Oak & Nozzle"), ModelParts.design(file))
        assertNull(ModelParts.design(zip("a.3mf", project(sliced = false))))
    }

    @Test
    fun aPlainGcodeFileGetsAModelToo() {
        val gcode = folder.newFolder().resolve("lid.gcode").also { it.writeText(layersOnly().getValue("Metadata/plate_1.gcode")) }
        val packed = folder.newFolder().resolve("lid.3mf").also { SliceFiles.as3mf(gcode, it) }
        // The number alone is no name: the file's own is used.
        assertEquals(listOf(packed.nameWithoutExtension), ModelParts.of(model(packed)).map { it.name })
    }

    @Test
    fun slicedFilesAreToldApart() {
        assertEquals(listOf(2), ModelParts.slicedPlates(zip("a.gcode.3mf", project(sliced = true))))
        assertTrue(ModelParts.slicedPlates(zip("a.3mf", project(sliced = false))).isEmpty())
        assertTrue(ModelParts.slicedPlates(folder.newFile("broken.3mf")).isEmpty())
        assertEquals(Slicer.Companion.Kind.MODEL, Slicer.kindOf("Maze.3MF"))
        assertEquals(Slicer.Companion.Kind.GCODE, Slicer.kindOf("plate.gcode"))
        assertNull(Slicer.kindOf("holiday.jpg"))
    }

    @Test
    fun theSameFileIsKnownAgain() {
        fun file(name: String, text: String) = folder.newFolder().resolve(name).apply { writeText(text) }
        val kept = file("Ring.stl", "solid ring")
        assertTrue(sameFile(kept, file("Ring.stl", "solid ring")))
        assertFalse("other contents, as long", sameFile(kept, file("Ring.stl", "solid rind")))
        assertFalse("another name", sameFile(kept, file("Rim.stl", "solid ring")))
        assertFalse("gone", sameFile(File(kept.parentFile, "gone.stl"), kept))
    }

    @Test
    fun aLongNameKeepsItsEnding() {
        val long = "Honeycomb Maze Puzzle Box with a secret compartment and a lid that only opens the right way round"
        assertTrue(Slicer.safeName("$long.3mf").endsWith(".3mf"))
        assertTrue(Slicer.safeName("$long.gcode.3mf").endsWith(".gcode.3mf"))
        assertEquals(80, Slicer.safeName("$long.gcode.3mf").length)
        assertEquals("a_b.stl", Slicer.safeName("a/b.stl"))
    }

    private val onPrinter = FileItem.OnPrinter("p", "Workshop P2S", JobFile("/cache/a.gcode.3mf", "a.gcode.3mf", 5_000, JobSource.PRINTER_STORAGE))

    private fun reader(files: Map<String, String>, asked: MutableList<String>, whole: File?) = PrinterFileReader(
        pieces = { _, _, inner -> asked += inner; inner.mapNotNull { n -> files[n]?.let { n to it.toByteArray() } }.toMap() },
        gcodePiece = { _, _, plate, out -> asked += "gcode $plate"; files["Metadata/plate_$plate.gcode"]?.toByteArray()?.let { out.write(it); it.size.toLong() } ?: 0 },
        whole = { _, _, out -> asked += "whole"; whole?.readBytes()?.let { out.write(it); it.size.toLong() } ?: throw java.io.IOException("refused") },
        dir = folder.newFolder(), learn = { item, facts -> learned += item.file.name to facts }, keepBytes = 1, minAgeMs = -1,
    )

    private val learned = ArrayList<Pair<String, FileFacts>>()

    @Test
    fun aFileOnAPrinterIsFetchedOnceAndReadHere() {
        val asked = ArrayList<String>()
        val reader = reader(project(sliced = true), asked, zip("a.gcode.3mf", project(sliced = true)))
        val peek = reader.peek(onPrinter)
        assertEquals(2, peek.plate!!.index)
        assertEquals(3600L, peek.plate!!.predictionSeconds)
        assertNull(peek.picture)
        assertEquals(listOf("Metadata/plate_1.png", "Metadata/slice_info.config", "Metadata/plate_2.png"), asked)
        assertEquals(listOf("a.gcode.3mf" to FileFacts(3600, listOf(FileFacts.Filament("PETG", 12.5, "FF0000FF")))), learned)
        asked.clear()
        repeat(2) {
            lateinit var moves: GcodePreview
            assertTrue(reader.gcode(onPrinter, 2) { GcodePreview().also { moves = it } })
            assertEquals(2, moves.build().layers.size)
        }
        assertEquals("fetched once", listOf("whole"), asked)
        // Its model is in the same copy, and opens like any 3MF.
        val copy = reader.copied(onPrinter)!!
        assertTrue(ModelParts.hasModel(copy))
        assertEquals(listOf("Box", "a"), ModelParts.of(SlicerModel("m", "a", copy.path, 1, 0)).map { it.name })
    }

    /** The printer off: a model opened before was cached, so it still opens. */
    @Test
    fun whatWasOpenedBeforeOpensWithThePrinterOff() {
        val files = project(sliced = true)
        val dir = folder.newFolder()
        var on = true
        var asked = 0
        fun reader() = PrinterFileReader(
            pieces = { _, _, _ -> asked++; throw java.io.IOException("off") },
            gcodePiece = { _, _, _, _ -> asked++; throw java.io.IOException("off") },
            whole = { _, _, out -> asked++; if (!on) throw java.io.IOException("off"); zip("w.gcode.3mf", files).readBytes().let { out.write(it); it.size.toLong() } },
            dir = dir,
        )
        assertFalse(reader().isHere(onPrinter))
        assertTrue(reader().gcode(onPrinter, 2) { GcodePreview() })
        on = false
        asked = 0
        // After a restart of the app too.
        val later = reader()
        assertTrue(later.isHere(onPrinter))
        assertEquals(2, later.peek(onPrinter).plate!!.index)
        assertTrue(later.gcode(onPrinter, 2) { GcodePreview() })
        assertTrue(ModelParts.hasModel(later.copy(onPrinter)))
        assertEquals("the printer isn't asked for anything", 0, asked)
        // Another file of that name, changed since, isn't that one.
        assertFalse(later.isHere(onPrinter.copy(file = onPrinter.file.copy(sizeBytes = 6_000))))
    }

    @Test
    fun whenThePrinterKeepsTheFileItsGcodeIsAskedForAlone() {
        val asked = ArrayList<String>()
        val reader = reader(project(sliced = true), asked, whole = null)
        assertTrue(reader.gcode(onPrinter, 2) { GcodePreview() })
        assertEquals(listOf("whole", "gcode 2"), asked)
        assertNull(reader.copied(onPrinter))
        assertThrows(java.io.IOException::class.java) { reader(emptyMap(), asked, whole = null).gcode(onPrinter, 2) { GcodePreview() } }
    }

    @Test
    fun onlyTheLatestCopiesAreKept() {
        val reader = reader(emptyMap(), ArrayList(), zip("a.gcode.3mf", project(sliced = true)))
        val first = reader.copy(onPrinter)
        val other = onPrinter.copy(file = onPrinter.file.copy(id = "/cache/b.gcode.3mf"))
        val second = reader.copy(other)
        assertFalse(first.isFile)
        assertTrue(second.isFile)
    }

    /** 100 mm of 1.75 mm filament at 1.24 g/cm³ is 0.298 g. */
    private val bare = "; filament_density: 1.24,1.27\n; filament_diameter: 1.75,1.75\n; filament: 1,2\nM83\n; CHANGE_LAYER\nT0\nG1 X1 E100\n; CHANGE_LAYER\nT1\nG1 X2 E50\nG1 E-1\nG1 E1\n"

    @Test
    fun aFileWithoutTheSlicersFiguresIsAddedUpFromItsGcode() {
        val file = zip("cli.gcode.3mf", mapOf("Metadata/plate_1.gcode" to bare))
        val facts = PrintedFile.facts(file)!!
        assertNull(facts.seconds)
        assertEquals(listOf(0.298, 0.153), facts.filaments.map { Math.round(it.grams * 1000) / 1000.0 })
        assertEquals("Filament 1 0.3 g, Filament 2 0.2 g", facts.perFilament()!!.replace(',', '.').replace(". F", ", F"))
        // Stopped after its first layer, only the first filament was used.
        assertEquals(setOf(0), PrintedFile.usage(file, 1)!!.gramsAfter(1).keys)
        assertNull(PrintedFile.facts(zip("model.3mf", project(sliced = false))))
    }

    @Test
    fun aPrintersFilesAreRememberedForNextTime() {
        val dir = folder.newFolder()
        val facts = FileFacts(3600, listOf(FileFacts.Filament("PLA", 12.5, "FF0000FF"), FileFacts.Filament("PETG", 3.0, null)))
        PrinterFilesMemory(dir).apply {
            assertNull(list("p", PrinterFilesMemory.PRINTS))
            remember("p", PrinterFilesMemory.PRINTS, listOf(onPrinter.file))
            remember("p", PrinterFilesMemory.VIDEOS, listOf(onPrinter.file.copy(id = "/v/x.mp4", name = "x\ty.mp4", sizeBytes = null)))
            learn(onPrinter, facts)
        }
        PrinterFilesMemory(dir).apply {
            assertEquals(listOf(onPrinter.file), list("p", PrinterFilesMemory.PRINTS))
            assertEquals("x y.mp4", list("p", PrinterFilesMemory.VIDEOS)!!.single().name)
            assertEquals(facts, this.facts.value[PrinterFilesMemory.keyOf(onPrinter)])
        }
    }

    @Test
    fun aPrintersTimelapseIsMatchedToItsPrint() {
        fun at(text: String) = java.time.LocalDateTime.parse(text).atZone(java.time.ZoneId.of("Europe/Paris")).toInstant().toEpochMilli()
        val names = listOf("video_2026-12-13_18-23-54.mp4", "video_2026-12-13_02-49-04.mp4", "video_2026-12-11_19-35-22.mp4", "odd.mp4")
        // A print from 11:14, Paris time.
        assertEquals(names[0], PrinterVideos.of(at("2026-12-13T11:14:00"), at("2026-12-13T14:50:00"), names))
        // Its second print, at 15:06, left none.
        assertNull(PrinterVideos.of(at("2026-12-13T15:06:00"), at("2026-12-13T18:41:00"), names))
        // Two that fit: neither is taken.
        assertNull(PrinterVideos.of(at("2026-12-13T11:14:00"), null, names + "video_2026-12-13_18-30-00.mp4"))
        assertNull(PrinterVideos.beganAt("video_2026-13-45_99-00-00.mp4"))
    }

    @Test
    fun knownFiguresAreFoundByFileName() {
        val memory = PrinterFilesMemory(folder.newFolder())
        memory.learn(onPrinter.copy(printer = "lan:1"), FileFacts(1, listOf(FileFacts.Filament("PLA", 1.0, null))))
        memory.learn(onPrinter.copy(printer = "lan:1", file = onPrinter.file.copy(id = "bare.3mf", name = "bare.3mf")), FileFacts(1, listOf(FileFacts.Filament("PLA", 2.0, null))))
        assertEquals(setOf("a.gcode.3mf", "bare.3mf"), memory.known("lan:1").map { it.first }.toSet())
        assertTrue(memory.known("lan:2").isEmpty())
    }
}
