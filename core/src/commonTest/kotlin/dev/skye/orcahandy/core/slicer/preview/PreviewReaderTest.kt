package dev.skye.orcahandy.core.slicer.preview

import dev.skye.orcahandy.core.ByteSink
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

class PreviewReaderTest {
    private class Move(
        val type: Int, val role: Int, val extruder: Int, val flags: Int,
        val x: Float, val y: Float, val z: Float,
        val width: Float, val height: Float, val feedrate: Float, val time: Float,
    )

    /** A preview.bin as SLICER-3D.md describes it. */
    private fun file(
        moves: List<Move>,
        layers: List<Triple<Float, Int, Int>>,
        extruders: Int = 1,
        magic: String = "OHPV",
        version: Int = 1,
    ): ByteArray {
        val bb = LittleEndianWriter(32 + layers.size * 12 + moves.size * 32)
        bb.put(magic.encodeToByteArray())
        bb.putInt(version)
        bb.putInt(moves.size)
        bb.putInt(layers.size)
        bb.putInt(extruders)
        repeat(3) { bb.putFloat(0f) }
        for ((z, first, count) in layers) {
            bb.putFloat(z); bb.putInt(first); bb.putInt(count)
        }
        for (m in moves) {
            bb.put(m.type.toByte()); bb.put(m.role.toByte()); bb.put(m.extruder.toByte()); bb.put(m.flags.toByte())
            bb.putFloat(m.x); bb.putFloat(m.y); bb.putFloat(m.z)
            bb.putFloat(m.width); bb.putFloat(m.height); bb.putFloat(m.feedrate); bb.putFloat(m.time)
        }
        return bb.array()
    }

    private val moves = listOf(
        Move(PreviewMoveTypes.TRAVEL, 0, 0, 0, 10f, 10f, 0.2f, 0f, 0f, 250f, 0.5f),
        Move(PreviewMoveTypes.EXTRUDE, 2, 0, 0, 50f, 10f, 0.2f, 0.42f, 0.2f, 60f, 1.2f),
        Move(PreviewMoveTypes.EXTRUDE, 1, 0, 1, 50f, 50f, 0.2f, 0.45f, 0.2f, 120f, 1.6f),
        Move(PreviewMoveTypes.TOOL_CHANGE, 0, 1, 0, 50f, 50f, 0.4f, 0f, 0f, 0f, 30f),
        Move(PreviewMoveTypes.EXTRUDE, 13, 1, 0, 200f, 220f, 0.4f, 0.5f, 0.2f, 90f, 32.5f),
    )
    private val layers = listOf(Triple(0.2f, 0, 3), Triple(0.4f, 3, 2))

    @Test
    fun aPreviewRoundTrips() {
        val p = PreviewReader.read(file(moves, layers, extruders = 2))
        assertEquals(5, p.moveCount)
        assertEquals(2, p.extruderCount)
        assertEquals(listOf(PreviewLayer(0.2f, 0, 3), PreviewLayer(0.4f, 3, 2)), p.layers)
        for ((i, m) in moves.withIndex()) {
            assertEquals(m.type, p.typeOf(i))
            assertEquals(m.role, p.roleOf(i))
            assertEquals(m.extruder, p.extruderOf(i))
            assertEquals(m.x, p.xyz[i * 3], 0f)
            assertEquals(m.y, p.xyz[i * 3 + 1], 0f)
            assertEquals(m.z, p.xyz[i * 3 + 2], 0f)
            assertEquals(m.width, p.widthOf(i), 0f)
            assertEquals(m.height, p.heightOf(i), 0f)
        }
        assertTrue(p.isExtrusion(1))
        assertEquals(1, p.layerOf(4))
        assertEquals(0, p.layerOf(0))
        assertEquals(32.5f, p.totalSeconds, 0f)
        assertEquals(listOf(1, 2, 13), p.rolesUsed())
        assertEquals("Prime tower", PreviewRoles.names[13])
    }

    @Test
    fun oneWithTooManyMovesComesWithItsOutside() {
        // Two layers: an outer wall, infill and an inner wall, an outer wall again, a top.
        val z = listOf(0.2f, 0.4f)
        val all = z.flatMap { h ->
            listOf(
                Move(PreviewMoveTypes.TRAVEL, 0, 0, 0, 10f, 10f, h, 0f, 0f, 250f, 1f), Move(PreviewMoveTypes.EXTRUDE, 2, 0, 0, 50f, 10f, h, 0.42f, 0.2f, 60f, 2f),
                Move(PreviewMoveTypes.EXTRUDE, 4, 0, 0, 50f, 40f, h, 0.45f, 0.2f, 60f, 3f), Move(PreviewMoveTypes.EXTRUDE, 1, 0, 0, 45f, 40f, h, 0.45f, 0.2f, 60f, 4f),
                Move(PreviewMoveTypes.EXTRUDE, 2, 0, 0, 10f, 40f, h, 0.42f, 0.2f, 60f, 5f), Move(PreviewMoveTypes.EXTRUDE, 6, 0, 0, 12f, 20f, h, 0.42f, 0.2f, 60f, 6f),
            )
        }
        val bytes = file(all, listOf(Triple(0.2f, 0, 6), Triple(0.4f, 6, 6)))
        var at = 0
        // In small pieces, as a file may give them.
        val p = PreviewReader.read(bytes.size.toLong(), 11) { into, from, most ->
            val n = minOf(most, 7, bytes.size - at)
            bytes.copyInto(into, from, at, at + n); at += n; n
        }
        assertEquals(10, p.outsideOnlyOf)
        assertEquals(listOf(2, 6), p.rolesUsed())
        assertEquals(6, (0 until p.moveCount).count { p.isExtrusion(it) })
        for (i in 1 until p.moveCount) if (p.isExtrusion(i)) {
            val from = p.xyz[i * 3 - 3] to p.xyz[i * 3 - 2]
            val to = p.xyz[i * 3] to p.xyz[i * 3 + 1]
            val was = all.indexOfFirst { it.x == to.first && it.y == to.second && it.role == p.roleOf(i) }
            assertEquals(all[was - 1].x to all[was - 1].y, from, "line $i starts where it did")
        }
        assertEquals(listOf(0.2f, 0.4f), p.layers.map { it.z })
        assertEquals(p.moveCount, p.layers.sumOf { it.moveCount })
        for (l in p.layers) for (i in l.firstMove until l.firstMove + l.moveCount) if (p.isExtrusion(i)) assertEquals(l.z, p.xyz[i * 3 + 2])
        assertEquals(6f, p.totalSeconds)
    }

    @Test
    fun anEmptyPreviewIsFine() {
        val p = PreviewReader.read(file(emptyList(), emptyList()))
        assertEquals(0, p.moveCount)
        assertTrue(p.layers.isEmpty())
    }

    private fun assertRejected(bytes: ByteArray, words: String) {
        try {
            PreviewReader.read(bytes)
            fail("expected a PreviewFormatException")
        } catch (e: PreviewFormatException) {
            assertTrue(e.message!!.contains(words), "\"${e.message}\" should mention $words")
        }
    }

    @Test
    fun badFilesAreRejectedWithAPlainReason() {
        assertRejected(file(moves, layers, magic = "GCOD"), "OHPV")
        assertRejected(file(moves, layers, version = 2), "version 2")
        assertRejected(ByteArray(10), "too short")
        assertRejected(file(moves, layers).copyOf(32 + 24 + 5 * 32 - 1), "size")
        assertRejected(file(moves, listOf(Triple(0.2f, 3, 9))), "past the end")
        val badRole = moves.toMutableList().also { it[1] = Move(10, 40, 0, 0, 0f, 0f, 0f, 0f, 0f, 0f, 0f) }
        assertRejected(file(badRole, layers), "line type")
    }

    @Test
    fun orcasColoursAreHere() {
        assertEquals(20, PreviewRoles.names.size)
        assertEquals(20, PreviewRoles.colours.size)
        assertEquals(0xFFFFE64D.toInt(), PreviewRoles.colours[1]) // inner wall 255 230 77
        assertEquals(0xFF38489B.toInt(), PreviewRoles.TRAVEL_COLOUR)
    }
}

/** ByteBuffer.allocate(size) in little-endian order, with the few puts the fixture uses (shared tests, 12 Dec). */
private class LittleEndianWriter(private val size: Int) {
    private val out = ByteSink(size)
    fun put(b: Byte) = out.write(b.toInt())
    fun put(bytes: ByteArray) = out.write(bytes)
    fun putInt(v: Int) { for (i in 0 until 4) out.write(v ushr (8 * i)) }
    fun putFloat(v: Float) = putInt(v.toRawBits())
    fun array(): ByteArray {
        check(out.size() <= size) { "more than the buffer holds" }
        return out.toByteArray().copyOf(size)
    }
}
