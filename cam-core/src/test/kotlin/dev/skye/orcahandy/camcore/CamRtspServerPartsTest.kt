package dev.skye.orcahandy.camcore

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CamRtspServerPartsTest {
    @Test
    fun base64MatchesTheStandardOne() {
        val random = java.util.Random(7)
        for (size in 0..40) {
            val bytes = ByteArray(size).also(random::nextBytes)
            assertEquals(java.util.Base64.getEncoder().encodeToString(bytes), CamRtspServer.base64(bytes))
        }
    }

    @Test
    fun annexBSplitsOnThreeAndFourByteStartCodes() {
        val sps = byteArrayOf(0x67, 0x64, 0x00, 0x28)
        val pps = byteArrayOf(0x68, 0xEE.toByte(), 0x3C)
        val idr = byteArrayOf(0x65, 0x00, 0x01, 0x02, 0x00)
        val data = byteArrayOf(0, 0, 0, 1) + sps + byteArrayOf(0, 0, 1) + pps + byteArrayOf(0, 0, 0, 1) + idr
        val nals = CamRtspServer.splitAnnexB(data)
        assertEquals(3, nals.size)
        assertArrayEquals(sps, nals[0])
        assertArrayEquals(pps, nals[1])
        // A NAL may not end in a zero byte in Annex-B: trailing zeros belong to the next start code.
        assertArrayEquals(byteArrayOf(0x65, 0x00, 0x01, 0x02), nals[2])
        assertEquals(7, CamRtspServer.nalType(sps))
    }

    @Test
    fun aBareNalWithoutStartCodeIsTakenWhole() {
        val nal = byteArrayOf(0x41, 0x01, 0x02)
        assertArrayEquals(nal, CamRtspServer.splitAnnexB(nal).single())
        assertTrue(CamRtspServer.splitAnnexB(ByteArray(0)).isEmpty())
    }

    @Test
    fun thePasswordNeverShowsInToString() {
        val access = CamAccess("a-long-pairing-password")
        assertFalse(access.toString().contains("a-long-pairing-password"))
        assertFalse(CamRtspServer(access, port = 0).toString().contains("a-long-pairing-password"))
    }
}
