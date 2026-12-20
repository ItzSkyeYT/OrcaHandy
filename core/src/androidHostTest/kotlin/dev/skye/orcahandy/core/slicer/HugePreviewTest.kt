package dev.skye.orcahandy.core.slicer

import dev.skye.orcahandy.core.slicer.preview.PreviewMoveTypes
import dev.skye.orcahandy.core.slicer.preview.PreviewPaths
import dev.skye.orcahandy.core.slicer.preview.PreviewReader
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * A big slice can have 5.03 million moves, and a phone's 512 MB weren't enough to read its layers. One as long is read,
 * packed and sorted here in a test's own 512 MB; it's made up as it's read.
 */
class HugePreviewTest {
    private val layers = 1000
    private val perLayer = 5100

    private val size = 32L + layers * 12L + layers.toLong() * perLayer * 32

    /** Three walls of 400 pieces and 3,899 of infill a layer, as a file. */
    private fun source(): (ByteArray, Int, Int) -> Int {
        var block = header()
        var at = 0
        var layer = -1
        return { into, from, most ->
            if (at == block.size) { layer++; at = 0; if (layer < layers) block = layer(layer) }
            if (layer >= layers) -1 else {
                val n = minOf(most, block.size - at)
                block.copyInto(into, from, at, at + n)
                at += n
                n
            }
        }
    }

    private fun header(): ByteArray = ByteBuffer.allocate(32 + layers * 12).order(ByteOrder.LITTLE_ENDIAN).apply {
        put("OHPV".toByteArray()); putInt(1); putInt(layers * perLayer); putInt(layers); putInt(1)
        position(32)
        for (l in 0 until layers) { putFloat(0.2f * (l + 1)); putInt(l * perLayer); putInt(perLayer) }
    }.array()

    private fun layer(l: Int): ByteArray = ByteBuffer.allocate(perLayer * 32).order(ByteOrder.LITTLE_ENDIAN).apply {
        val z = 0.2f * (l + 1)
        fun move(type: Int, role: Int, x: Float, y: Float) {
            put(type.toByte()); put(role.toByte()); put(0); put(0)
            putFloat(x); putFloat(y); putFloat(z); putFloat(if (type == PreviewMoveTypes.EXTRUDE) 0.42f else 0f); putFloat(0.2f); putFloat(100f); putFloat(l * 60f)
        }
        move(PreviewMoveTypes.TRAVEL, 0, 10f, 10f)
        for (ring in 0 until 3) {
            val a = 10f + ring * 0.4f
            val b = 190f - ring * 0.4f
            for (k in 0 until 400) {
                val t = (k % 100 + 1) / 100f
                when (k / 100) {
                    0 -> move(PreviewMoveTypes.EXTRUDE, if (ring == 0) 2 else 1, a + (b - a) * t, a)
                    1 -> move(PreviewMoveTypes.EXTRUDE, if (ring == 0) 2 else 1, b, a + (b - a) * t)
                    2 -> move(PreviewMoveTypes.EXTRUDE, if (ring == 0) 2 else 1, b - (b - a) * t, b)
                    else -> move(PreviewMoveTypes.EXTRUDE, if (ring == 0) 2 else 1, a, b - (b - a) * t)
                }
            }
        }
        // Infill in short pieces, as gyroid is.
        for (k in 0 until perLayer - 1201) move(PreviewMoveTypes.EXTRUDE, 4, 12f + (k % 100) * 1.76f, 12f + (k / 100) * 4.4f + (if (k % 2 == 0) 1f else 0f))
    }.array()

    @Test
    fun itIsReadPackedAndSortedWithinAPhonesMemory() {
        assertTrue("as little as the phone has: ${Runtime.getRuntime().maxMemory() shr 20} MB", Runtime.getRuntime().maxMemory() <= 540L shl 20)
        val from = System.nanoTime()
        val p = PreviewReader.read(size, 5_900_000, source())
        assertEquals(layers * perLayer, p.moveCount)
        assertEquals(0, p.outsideOnlyOf)
        val paths = PreviewPaths.of(p)
        paths.handedOver()
        val split = runBlocking { paths.split(p) }
        assertNotNull(split)
        val seen = split!!.shell.from.last()
        // It has no top, so nearly all of it can be looked at: as much to hold as there can be.
        assertTrue("$seen of ${paths.lineCount}", seen in 4_000_000..paths.lineCount)
        println("HUGE ${paths.lineCount} lines, $seen seen, in ${(System.nanoTime() - from) / 1_000_000} ms")
    }

    @Test
    fun oneThatIsStillTooLongComesWithItsOutside() {
        val p = PreviewReader.read(size, 2_000_000, source())
        assertEquals(layers * (perLayer - 1), p.outsideOnlyOf)
        assertEquals(layers * 400, (0 until p.moveCount).count { p.isExtrusion(it) })
    }
}
