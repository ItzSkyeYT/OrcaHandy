package dev.skye.orcahandy.core.lan.camera

import dev.skye.orcahandy.core.lan.camera.H264Samples.hex
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.fail

/**
 * SPS vectors were produced by libx264 (via FFmpeg) for test patterns of the
 * stated size and frame rate, and their sizes cross-checked with ffprobe.
 */
class H264Test {
    @Test
    fun highProfile1080pWithCroppingAndTiming() {
        // 1920x1088 coded, cropped to 1080; VUI timing for 30 fps.
        val sps = H264.parseSps(hex("67640028acd940780227e5c044000003000400000300f03c60c658"))
        assertEquals(100, sps.profileIdc)
        assertEquals(40, sps.levelIdc)
        assertEquals(1920, sps.width)
        assertEquals(1080, sps.height)
        assertEquals(30.0, sps.frameRate!!, 0.001)
        assertEquals(1f, sps.pixelAspectRatio)
    }

    @Test
    fun mainProfileOddSizeLikeX1Cameras() {
        val sps = H264.parseSps(hex("674d401feca02482dd80880000030008000003019078c18cb0"))
        assertEquals(77, sps.profileIdc)
        assertEquals(1168, sps.width)
        assertEquals(720, sps.height)
        assertEquals(25.0, sps.frameRate!!, 0.001)
    }

    @Test
    fun baselineProfileWithVerticalCrop() {
        val sps = H264.parseSps(hex("6742c016d900a02ff970110000030001000003001e0f162e48"))
        assertEquals(66, sps.profileIdc)
        assertEquals(640, sps.width)
        assertEquals(360, sps.height)
        assertEquals(15.0, sps.frameRate!!, 0.001)
    }

    @Test
    fun malformedSpsIsRejected() {
        val good = hex("67640028acd940780227e5c044000003000400000300f03c60c658")
        for (bad in listOf(good.copyOf(6), hex("68ebe3cb22c0"), byteArrayOf(0x67, 0, 0, 0, 0, 0, 0, 0))) {
            try {
                H264.parseSps(bad)
                fail("accepted a malformed SPS")
            } catch (expected: IllegalArgumentException) {
                // Rejected.
            }
        }
    }

    @Test
    fun emulationPreventionBytesAreRemoved() {
        // 00 00 03 01 -> 00 00 01 and 00 00 03 00 -> 00 00 00; a lone 03 elsewhere stays.
        assertContentEquals(byteArrayOf(0, 0, 1, 0, 0, 0, 5, 3), H264.unescapeRbsp(byteArrayOf(0x67, 0, 0, 3, 1, 0, 0, 3, 0, 5, 3), 1))
    }

    @Test
    fun firstMacroblockOfSlices() {
        assertEquals(0, H264.firstMbInSlice(TestPackets.idr(4)))
        assertEquals(0, H264.firstMbInSlice(TestPackets.pSlice()))
        // ue(v) "010" = 1, "011" = 2: 0x41 then 0b0100_0000 / 0b0110_0000.
        assertEquals(1, H264.firstMbInSlice(byteArrayOf(0x41, 0x40)))
        assertEquals(2, H264.firstMbInSlice(byteArrayOf(0x41, 0x60)))
        assertNull(H264.firstMbInSlice(byteArrayOf(0x67, 0x80.toByte())), "not a slice")
        assertNull(H264.firstMbInSlice(byteArrayOf(0x41, 0x00)), "truncated")
    }

    @Test
    fun exponentialGolombCodes() {
        // Bits: 1 | 010 | 011 | 00100 | 00101 -> ue 0, 1, 2, 3, then se of code 4 = -2.
        val reader = BitReader(byteArrayOf(0b1010_0110.toByte(), 0b0100_0010.toByte(), 0b1000_0000.toByte()))
        assertEquals(0, reader.ue())
        assertEquals(1, reader.ue())
        assertEquals(2, reader.ue())
        assertEquals(3, reader.ue())
        assertEquals(-2, reader.se())
    }
}
