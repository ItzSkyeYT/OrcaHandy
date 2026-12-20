package dev.skye.orcahandy.app.slicer

import dev.skye.orcahandy.core.slicer.SliceEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.InputStream
import java.io.InterruptedIOException

/**
 * Stop showed "Slicing didn't work: read interrupted by close() on another thread", with only Try again,
 * so no plate could be picked. Stop kills the engine and Android closes its output under the reader: that's the stop.
 */
class SliceStopTest {
    /** The engine's output as the phone gives it: [lines], then the read that Android's close() interrupts. */
    private class Output(lines: List<String>, private val closedUnder: Boolean = true) : InputStream() {
        private val bytes = lines.joinToString("") { "$it\n" }.toByteArray()
        private var at = 0
        override fun read(): Int = when {
            at < bytes.size -> bytes[at++].toInt() and 0xff
            closedUnder -> throw InterruptedIOException("read interrupted by close() on another thread")
            else -> -1
        }
    }

    private val progress10 = """{"event":"progress","percent":10,"text":"Slicing"}"""
    private val progress40 = """{"event":"progress","percent":40,"text":"Generating supports"}"""
    private val done = """{"event":"done","ok":true,"gcode":"/w/plate_1.gcode","layers":500}"""

    private fun read(output: InputStream, stopped: Boolean, seen: MutableList<Int> = ArrayList()): SliceEvent? =
        readEngineOutput(output, stopped = { stopped }, onProgress = { seen += it.percent }, other = {})

    @Test
    fun `a stop that closes the output is no failure`() {
        val seen = ArrayList<Int>()
        assertNull(read(Output(listOf(progress10, "engine chatter", progress40)), stopped = true, seen))
        assertEquals(listOf(10, 40), seen)
    }

    @Test
    fun `without a stop a broken read is still an error`() {
        try {
            read(Output(listOf(progress10)), stopped = false)
            fail("a read that broke without a stop has to be said")
        } catch (e: InterruptedIOException) {
            assertTrue(e.message.orEmpty().contains("interrupted"))
        }
    }

    @Test
    fun `what the engine finished before the stop is kept`() {
        val event = read(Output(listOf(progress10, done)), stopped = true)
        assertTrue(event is SliceEvent.Done)
        assertEquals(500, (event as SliceEvent.Done).result.layers)
    }

    @Test
    fun `an engine that ends by itself gives its last word`() {
        val failed = """{"event":"done","ok":false,"stage":"config","error":"bad value"}"""
        assertEquals(SliceEvent.Failed("config", "bad value"), read(Output(listOf(progress10, failed), closedUnder = false), stopped = false))
    }

    private val record = SliceRecord(
        id = "a", modelName = "Spool", file3mf = "", gcode = "", printSeconds = 60, weightGrams = 1.0, filamentMm = 1.0, layers = 1,
        process = "0.20", filament = "PLA", filamentColour = null, bedType = "", createdAt = 0L,
    )

    @Test
    fun `stopped halfway through Slice all, the bar is back to Slice`() {
        // Plate 1 of 3 sliced, Stop during plate 2: plate 2 gives Idle.
        assertEquals(SliceJob.Idle, barAfter(SliceJob.Idle, sliced = 1, asked = 3, stopped = true))
        // Stop between two plates: plate 1's slice was the last thing done, and the next isn't begun.
        assertEquals(SliceJob.Idle, barAfter(SliceJob.Done(record, 3.3), sliced = 1, asked = 3, stopped = true))
    }

    @Test
    fun `a stop that came after the last plate finished shows the slice`() {
        val last = SliceJob.Done(record, 3.3)
        assertEquals(last, barAfter(last, sliced = 2, asked = 2, stopped = true))
    }

    @Test
    fun `a real failure still says why`() {
        val failed = SliceJob.Failed("plate", "Purge tower overlaps Spool. Move it.")
        assertEquals(failed, barAfter(failed, sliced = 0, asked = 1, stopped = false))
    }

    @Test
    fun `another plate on screen shows its own slice or Slice`() {
        val plate1 = record.copy(key = "k1", took = 3.3)
        // Plate 1 sliced, plate 2 on screen with nothing of its own: Slice, with its plate menu.
        assertEquals(SliceJob.Idle, plateBar(SliceJob.Done(plate1, 3.3), kept = null, keyNow = "k2"))
        // Back on plate 1, as it was sliced: its slice.
        assertEquals(SliceJob.Done(plate1, 3.3), plateBar(SliceJob.Idle, kept = plate1, keyNow = "k1"))
        // After a stop or a failure, the same.
        assertEquals(SliceJob.Done(plate1, 3.3), plateBar(SliceJob.Failed("engine", "x"), kept = plate1, keyNow = "k1"))
    }

    @Test
    fun `a slice kept under a plate number that now holds something else is not shown`() {
        // Plate 1 deleted: plate 2 is now number 1, and plate 1's old slice mustn't be printed for it.
        assertEquals(SliceJob.Idle, plateBar(SliceJob.Idle, kept = record.copy(key = "old"), keyNow = "new"))
        assertEquals(SliceJob.Idle, plateBar(SliceJob.Idle, kept = record.copy(key = null), keyNow = null))
    }

    @Test
    fun `while slicing, switching plates leaves the bar alone`() {
        assertNull(plateBar(SliceJob.Running(40, "Slicing", 0L, plate = 1, plateNumber = 2, plateCount = 3), kept = null, keyNow = "k"))
    }

    @Test
    fun `a slice of what is no longer on the plate is not shown`() {
        assertEquals(SliceJob.Idle, barAfter(SliceJob.Done(record, 3.3, current = false), sliced = 1, asked = 1, stopped = false))
    }
}
