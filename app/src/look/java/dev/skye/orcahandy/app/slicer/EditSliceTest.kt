package dev.skye.orcahandy.app.slicer

import android.os.Looper
import dev.skye.orcahandy.app.OrcaHandyApplication
import dev.skye.orcahandy.app.ui.ScreensLookTest
import dev.skye.orcahandy.core.slicer.scene.Vec2
import dev.skye.orcahandy.core.slicer.scene.Vec3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Edit on a slice, in the app itself: back to its plate, or to a model made from its layers. With the drawn screens, as it needs the same pretend Android. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = OrcaHandyApplication::class)
class EditSliceTest {
    private val slicer get() = (RuntimeEnvironment.getApplication() as OrcaHandyApplication).container.slicer
    private val objects get() = slicer.plates.state.value.plate.objects
    private val notes = ArrayList<String>()

    private fun await(what: String, until: () -> Boolean) {
        // 30 s: on a build machine under load these steps took over 10 s now and then, a different one each run.
        val end = System.currentTimeMillis() + 30_000
        while (!until()) {
            check(System.currentTimeMillis() < end) { "never: $what" }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
    }

    @Before
    fun started() = await("the presets") { slicer.state.value.machine != null && slicer.state.value.processName.isNotEmpty() }

    private fun record(id: String, gcode: String): SliceRecord {
        val dir = File(RuntimeEnvironment.getApplication().filesDir, "slicer/slices/$id").apply { mkdirs() }
        val file = File(dir, "Ring.gcode.3mf")
        ZipOutputStream(file.outputStream()).use { z -> z.putNextEntry(ZipEntry("Metadata/plate_1.gcode")); z.write(gcode.toByteArray()) }
        return SliceRecord(id, "Ring", file.path, "", 60, 1.0, 1.0, 5, "0.16mm Standard @BBL P2S", "Bambu PLA Basic @BBL P2S", null, "Textured PEI Plate", 1)
    }

    private val box = buildString {
        append("M83\nG90\n; FEATURE: Custom\nG1 X5 Y5 E9\n")
        for (n in 1..5) append(
            "; CHANGE_LAYER\n; LAYER_HEIGHT: 0.2\nG1 Z${n * 0.2f}\nG1 X90.21 Y90.21\n; FEATURE: Outer wall\n; LINE_WIDTH: 0.42\n" +
                "G1 X109.79 Y90.21 E1\nG1 X109.79 Y109.79 E1\nG1 X90.21 Y109.79 E1\nG1 X90.21 Y90.3 E1\n",
        )
    }

    @Test
    fun aShapePutToAModelBecomesPartOfIt() {
        slicer.openModel("Ring.stl", from = "a ring to join") { it.writeBytes(ScreensLookTest.ring()) }
        await("the ring on the plate") { objects.size == 1 }
        val ring = objects.single()
        slicer.addShape(dev.skye.orcahandy.core.slicer.scene.Shape.BLOCK)
        await("the block beside it") { objects.size == 2 }
        val block = objects.last()
        assertEquals("Block", block.name)
        assertTrue("beside it, not in it", block.position != ring.position)
        slicer.plates.edit { p -> p.withObject(block.copy(position = ring.position, raised = 5f)) }
        assertEquals("kept with the project", 5f, PlateEditor.parse(PlateEditor.toJson(slicer.plates.state.value.project)).currentPlate().objects.last().raised)

        slicer.join(objects.map { it.id }.toSet())
        await("one object") { objects.size == 1 }
        val one = objects.single()
        assertEquals("goes by the model's name", "Ring", one.name)
        val mesh = slicer.plates.state.value.meshOf(one)!!
        assertEquals("the block's top", 25f, one.bounds(mesh).max.z, 0.01f)
        assertEquals("on the bed, as the ring was", 0f, one.raised)

        slicer.plates.undo()
        await("apart again") { objects.size == 2 }

        // Joined again, and the file it came from deleted: no undo step brings back what can't be sliced.
        slicer.plates.redo()
        val from = slicer.state.value.recent.single { it.id == ring.source }
        assertTrue("deleted, as it's on no plate", slicer.forgetModel(from))
        slicer.plates.undo()
        assertTrue("the ring is in no step", slicer.plates.state.value.project.plates.none { p -> p.objects.any { it.source == ring.source } })
        slicer.plates.edit { p -> p.copy(plates = listOf(dev.skye.orcahandy.core.slicer.scene.Plate()), current = 0) }
    }

    @Test
    fun aSliceOfOursOpensItsPlateAsItWas() {
        slicer.openModel("Ring.stl", from = "a test") { it.writeBytes(ScreensLookTest.ring()) }
        await("the ring on the plate") { objects.size == 1 }
        val ring = objects.single().copy(position = Vec2(90f, 140f), scale = Vec3(2f, 2f, 1f), extruder = 3)
        val record = record("ours", box)
        SlicedPlate(
            slicer.plates.state.value.plate.copy(objects = listOf(ring)), "0.16mm Standard @BBL P2S", "Smooth PEI Plate / High Temp Plate", mapOf("wall_loops" to "4"),
            mapOf(3 to FilamentChoice("Bambu PETG Basic @BBL P2S", "#C12E1F", "A3")),
        ).keep(File(record.file3mf).parentFile!!)
        slicer.closeModel()
        await("an empty plate") { objects.isEmpty() }
        slicer.useAmsDefault(listOf(AmsChoice("Workshop P2S", "A1", "PLA Basic", "Bambu PLA Basic @BBL P2S", "#161616", true), AmsChoice("Workshop P2S", "A3", "PETG Basic", "Bambu PETG Basic @BBL P2S", "#C12E1F", false)))

        slicer.openSlice(record)
        await("what it can be edited from") { slicer.state.value.opened?.edit != null }
        assertEquals(EditFrom.PLATE, slicer.state.value.opened?.edit)
        slicer.editModelOf(record) { notes += it }
        await("its plate") { objects.size == 1 && slicer.state.value.overrides.isNotEmpty() }
        assertEquals(ring.position, objects.single().position)
        assertEquals(ring.scale, objects.single().scale)
        // The same spool, which is the second now that A2 is empty.
        assertEquals(2, objects.single().extruder)
        assertEquals("0.16mm Standard @BBL P2S", slicer.state.value.processName)
        assertEquals(mapOf("wall_loops" to "4"), slicer.state.value.overrides)
        assertEquals(null, slicer.state.value.opened)
        assertEquals(emptyList<String>(), notes)

        // Once more: that plate is still there.
        slicer.openSlice(record)
        slicer.editModelOf(record) { notes += it }
        await("the plate it already has") { slicer.state.value.opened == null }
        assertEquals(1, slicer.plates.state.value.project.plates.size)

        // A2 filled again: the ring stays on A3.
        slicer.useAmsDefault(
            listOf("A1" to "#161616", "A2" to "#FFFFFF").map { (slot, colour) -> AmsChoice("Workshop P2S", slot, "PLA Basic", "Bambu PLA Basic @BBL P2S", colour, slot == "A1") } +
                AmsChoice("Workshop P2S", "A3", "PETG Basic", "Bambu PETG Basic @BBL P2S", "#C12E1F", false),
        )
        assertEquals(3, objects.single().extruder)
        // And A3 taken out: what it prints in is kept, marked as loaded nowhere (see-through, since 16 Dec).
        slicer.useAmsDefault(listOf(AmsChoice("Workshop P2S", "A1", "PLA Basic", "Bambu PLA Basic @BBL P2S", "#161616", true)))
        assertEquals(FilamentChoice("Bambu PETG Basic @BBL P2S", "#C12E1F", null, missing = true), slicer.state.value.filaments[objects.single().extruder - 1])
    }

    private fun ams(vararg slots: Pair<String, String>) = slots.map { (slot, colour) -> AmsChoice("Workshop P2S", slot, "PLA Basic", "Bambu PLA Basic @BBL P2S", colour, slot == "A1") }

    @Test
    fun undoKeepsThingsOnTheirSpoolWhenTheAmsChangedSince() {
        slicer.openModel("Ring.stl", from = "undo") { it.writeBytes(ScreensLookTest.ring()) }
        await("the ring on the plate") { objects.size == 1 }
        slicer.useAmsDefault(ams("A1" to "#161616", "A3" to "#C12E1F"))
        slicer.setExtruder(setOf(objects.single().id), 2)
        slicer.plates.edit { p -> p.withObject(p.currentPlate().objects.single().copy(position = Vec2(50f, 50f))) }
        slicer.useAmsDefault(ams("A1" to "#161616", "A2" to "#FFFFFF", "A3" to "#C12E1F"))
        assertEquals(3, objects.single().extruder)
        slicer.plates.undo()
        assertEquals("still the red one", "A3", slicer.state.value.filaments[objects.single().extruder - 1].slot)
    }

    @Test
    fun aPlateInTwoColoursStaysInTwo() {
        slicer.openModel("Ring.stl", from = "two colours") { it.writeBytes(ScreensLookTest.ring()) }
        await("the ring on the plate") { objects.size == 1 }
        val ring = objects.single()
        val record = record("two", box)
        val white = FilamentChoice("Bambu PLA Basic @BBL P2S", "#FFFFFF", "A1")
        SlicedPlate(
            slicer.plates.state.value.plate.copy(objects = listOf(ring.copy(extruder = 1), ring.copy(id = 99, extruder = 2, position = Vec2(60f, 60f)))),
            "0.20mm Standard @BBL P2S", "Textured PEI Plate", emptyMap(), mapOf(1 to white, 2 to white.copy(colour = "#C12E1F", slot = "A2")),
        ).keep(File(record.file3mf).parentFile!!)
        slicer.closeModel()
        // Only the white one is still in the AMS, beside a blue one.
        slicer.useAmsDefault(ams("A1" to "#0A2989", "A4" to "#FFFFFF"))
        slicer.editModelOf(record) { notes += it }
        await("its plate") { objects.size == 2 }
        val colours = objects.map { slicer.state.value.filaments[it.extruder - 1].colour }
        assertEquals(listOf("#FFFFFF", "#C12E1F"), colours)
        // The note on the colour no spool has comes a moment after the plate: waited for (it raced).
        await("its note") { notes.size == 1 }
        assertEquals(1, notes.size)
    }

    @Test
    fun aFileInTwoColoursGoesOnTheSpoolsLikeThem() {
        slicer.useAmsDefault(ams("A1" to "#161616", "A2" to "#F5F5F5", "A3" to "#C0301F"))
        val square = { cx: Int -> "G1 X${cx - 9} Y91 F9000\n; FEATURE: Outer wall\n; LINE_WIDTH: 0.42\nG1 X${cx + 9} Y91 E1\nG1 X${cx + 9} Y109 E1\nG1 X${cx - 9} Y109 E1\nG1 X${cx - 9} Y91.1 E1\n" }
        val gcode = buildString {
            append("; filament: 2,3\n; filament_colour = #0A2989;#FFFFFF;#C12E1F\n; filament_type = PLA;PLA;PLA\nM83\nG90\n; FEATURE: Custom\nG1 X5 Y5 E9\n")
            for (n in 1..3) append("; CHANGE_LAYER\n; LAYER_HEIGHT: 0.2\nG1 Z${n * 0.2f}\n; printing object rear.stl id:0 copy 0\n${square(60)}; stop printing object rear.stl id:0 copy 0\n")
            append("T2\n")
            for (n in 1..3) append("; CHANGE_LAYER\n; LAYER_HEIGHT: 0.2\nG1 Z${n * 0.2f}\n; printing object front.stl id:1 copy 0\n${square(120)}; stop printing object front.stl id:1 copy 0\n")
        }
        slicer.editModelOf(record("colours", gcode)) { notes += it }
        await("both things") { objects.size == 2 }
        assertEquals(listOf("rear" to 2, "front" to 3), objects.map { it.name to it.extruder })
    }

    @Test
    fun aSliceWithoutAModelGetsOneOnce() {
        val record = record("elsewhere", box)
        slicer.openSlice(record)
        await("what it can be edited from") { slicer.state.value.opened?.edit != null }
        assertEquals(EditFrom.LAYERS, slicer.state.value.opened?.edit)
        slicer.editModelOf(record) { notes += it }
        await("the model made from it") { objects.size == 1 }
        val size = slicer.plates.state.value.meshOf(objects.single())!!.bounds.size
        assertEquals(20f, size.x, 0.02f)
        assertEquals(1f, size.z, 0.001f)
        val models = slicer.state.value.recent.size
        slicer.closeModel()
        slicer.editModelOf(record) { notes += it }
        await("the same one again") { objects.size == 1 }
        assertEquals(models, slicer.state.value.recent.size)
        assertEquals(emptyList<String>(), notes)
    }

    @Test
    fun aFileNothingCanBeMadeOfLeavesNothingBehind() {
        val before = slicer.state.value.recent.size
        slicer.editModelOf(record("empty", "G28\nG1 X5 Y5 F600\n")) { notes += it }
        await("why not") { slicer.plates.state.value.problem != null }
        assertTrue(slicer.plates.state.value.problem!!, slicer.plates.state.value.problem!!.contains("none could be made from its layers"))
        await("no dead model") { slicer.state.value.recent.size == before }
    }
}
