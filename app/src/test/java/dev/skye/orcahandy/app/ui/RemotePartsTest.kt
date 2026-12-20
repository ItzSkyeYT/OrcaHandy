package dev.skye.orcahandy.app.ui

import java.io.IOException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** A Cam's timelapse read over its link (20 Dec, away from home): words whole, a video a megabyte at a time. */
class RemotePartsTest {
    private val mb = 1_048_576
    private val video = ByteArray(2 * mb + 500_000) { (it * 31 + 7).toByte() }

    /** The Cam's answers for [video] from an offset, a megabyte at most; [fails] offsets give no answer that many times. */
    private fun cam(asked: MutableList<Long>, fails: MutableMap<Long, Int> = mutableMapOf()): (Long) -> RemotePart? = { offset ->
        asked += offset
        val left = fails[offset] ?: 0
        if (left > 0) {
            fails[offset] = left - 1
            null
        } else {
            val end = minOf(video.size.toLong(), offset + mb).toInt()
            RemotePart(200, null, video.copyOfRange(offset.toInt(), end), video.size.toLong())
        }
    }

    @Test
    fun wordsComeWholeWithTheirStatus() {
        val response = remoteResponse(RemotePart(404, "No video yet.\n", ByteArray(0), -1)) { error("no pieces for words") }
        assertEquals(404, response.status)
        assertEquals("No video yet.\n", String(response.body.readBytes()))
    }

    @Test
    fun aVideoComesWholeAPieceAtATime() {
        val asked = mutableListOf<Long>()
        val next = cam(asked)
        val response = remoteResponse(next(0)) { offset -> next(offset) }
        assertArrayEquals(video, response.body.readBytes())
        // Each piece asked once the last is in, and none past the end.
        assertEquals(listOf(0L, mb.toLong(), 2L * mb), asked)
    }

    @Test
    fun aPieceThatDidntComeIsAskedAgain() {
        val asked = mutableListOf<Long>()
        val next = cam(asked, mutableMapOf(mb.toLong() to 2))
        val response = remoteResponse(next(0)) { offset -> next(offset) }
        assertArrayEquals(video, response.body.readBytes())
        assertEquals(listOf(0L, mb.toLong(), mb.toLong(), mb.toLong(), 2L * mb), asked)
    }

    @Test
    fun aPieceThatNeverComesEndsTheReadWithAnError() {
        val asked = mutableListOf<Long>()
        val next = cam(asked, mutableMapOf(mb.toLong() to 3))
        val response = remoteResponse(next(0)) { offset -> next(offset) }
        assertThrows(IOException::class.java) { response.body.readBytes() }
        assertEquals(3, asked.count { it == mb.toLong() })
    }

    @Test
    fun noAnswerAtAllIsAnError() {
        assertThrows(IOException::class.java) { remoteResponse(null) { null } }
    }

    @Test
    fun aVideoOfWholeMegabytesStopsAtItsEnd() {
        val two = ByteArray(2 * mb) { it.toByte() }
        val asked = mutableListOf<Long>()
        val next: (Long) -> RemotePart? = { offset ->
            asked += offset
            RemotePart(200, null, two.copyOfRange(offset.toInt(), minOf(two.size, offset.toInt() + mb)), two.size.toLong())
        }
        assertArrayEquals(two, remoteResponse(next(0)) { offset -> next(offset) }.body.readBytes())
        assertEquals(listOf(0L, mb.toLong()), asked)
    }

    @Test
    fun anEmptyVideoReadsEmpty() {
        val response = remoteResponse(RemotePart(200, null, ByteArray(0), 0)) { error("nothing more to ask") }
        assertEquals(0, response.body.readBytes().size)
    }
}
