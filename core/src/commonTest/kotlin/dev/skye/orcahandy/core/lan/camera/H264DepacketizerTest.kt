package dev.skye.orcahandy.core.lan.camera

import dev.skye.orcahandy.core.lan.camera.H264Samples.PPS
import dev.skye.orcahandy.core.lan.camera.H264Samples.SPS
import dev.skye.orcahandy.core.lan.camera.H264Samples.hex
import dev.skye.orcahandy.core.lan.camera.H264Samples.rtp
import dev.skye.orcahandy.core.lan.camera.TestPackets.annexB
import dev.skye.orcahandy.core.lan.camera.TestPackets.fuA
import dev.skye.orcahandy.core.lan.camera.TestPackets.idr
import dev.skye.orcahandy.core.lan.camera.TestPackets.pSlice
import dev.skye.orcahandy.core.lan.camera.TestPackets.stapA
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class H264DepacketizerTest {
    private val formats = ArrayList<VideoFormat>()
    private val units = ArrayList<AccessUnit>()
    private val output = object : H264Depacketizer.Output {
        override fun onFormat(format: VideoFormat) {
            formats += format
        }

        override fun onAccessUnit(unit: AccessUnit) {
            units += unit
        }
    }

    private fun depacketizer(sps: ByteArray? = SPS, pps: ByteArray? = PPS, max: Int = H264Depacketizer.DEFAULT_MAX_ACCESS_UNIT_BYTES) =
        H264Depacketizer(output, 90_000, sps, pps, max)

    private fun H264Depacketizer.feed(sequence: Int, timestamp: Long, marker: Boolean, payload: ByteArray) {
        val bytes = rtp(sequence, timestamp, marker, payload)
        push(checkNotNull(RtpPacket.parse(bytes, bytes.size)))
    }

    @Test
    fun singleNalUnitsMakeAccessUnits() {
        val d = depacketizer()
        val key = idr(50)
        d.feed(1, 1000, true, key)
        d.feed(2, 4000, true, pSlice())

        assertEquals(2, units.size)
        assertTrue(units[0].isKeyFrame)
        // The keyframe gets the SDP's parameter sets in front of it.
        assertContentEquals(annexB(SPS, PPS, key), units[0].data)
        assertEquals(0L, units[0].presentationTimeUs)
        assertFalse(units[1].isKeyFrame)
        assertContentEquals(annexB(pSlice()), units[1].data)
        assertEquals(33_333L, units[1].presentationTimeUs)
        assertEquals(1, formats.size)
        assertEquals(1920, formats[0].width)
    }

    @Test
    fun stapAAggregatesAreSplit() {
        val d = depacketizer(sps = null, pps = null)
        val key = idr(20)
        d.feed(7, 0, true, stapA(SPS, PPS, key))

        assertEquals(1, units.size)
        assertContentEquals(annexB(SPS, PPS, key), units[0].data)
        assertEquals(1, formats.size)
        assertContentEquals(SPS, formats[0].sps)
    }

    @Test
    fun fuAFragmentsAreReassembled() {
        val d = depacketizer()
        val key = idr(5000)
        fuA(key, 4).forEachIndexed { i, piece -> d.feed(100 + i, 9000, i == 3, piece) }

        assertEquals(1, units.size)
        assertContentEquals(annexB(SPS, PPS, key), units[0].data)
    }

    @Test
    fun theStreamStartsAtTheFirstKeyframe() {
        val d = depacketizer()
        d.feed(1, 0, true, pSlice(1))
        d.feed(2, 3000, true, pSlice(2))
        d.feed(3, 6000, true, idr(10))
        d.feed(4, 9000, true, pSlice(3))

        assertEquals(listOf(true, false), units.map { it.isKeyFrame })
        assertEquals(2L, d.droppedAccessUnits)
        // Times still count from the first picture seen.
        assertEquals(66_666L, units[0].presentationTimeUs)
    }

    @Test
    fun aLostFragmentDropsPicturesUntilTheNextKeyframe() {
        val d = depacketizer()
        d.feed(1, 0, true, idr(10))
        val pieces = fuA(pSlice() + ByteArray(3000) { 7 }, 3)
        d.feed(2, 3000, false, pieces[0])
        // pieces[1] (sequence 3) is lost.
        d.feed(4, 3000, true, pieces[2])
        d.feed(5, 6000, true, pSlice(4))
        d.feed(6, 9000, true, idr(10))
        d.feed(7, 12000, true, pSlice(5))

        assertEquals(listOf(true, true, false), units.map { it.isKeyFrame })
        assertEquals(1L, d.lostPackets)
        assertEquals(2L, d.droppedAccessUnits)
    }

    @Test
    fun aKeyframeWhoseStartWasLostIsNotTrusted() {
        val d = depacketizer()
        d.feed(1, 0, true, idr(10))
        // A second slice of an IDR picture (first_mb_in_slice = 1) right after a gap.
        d.feed(5, 3000, true, byteArrayOf(0x65, 0x40, 0x11))
        d.feed(6, 6000, true, pSlice())
        d.feed(7, 9000, true, idr(10))

        assertEquals(listOf(true, true), units.map { it.isKeyFrame })
        assertEquals(100_000L, units[1].presentationTimeUs)
        assertEquals(3L, d.lostPackets)
    }

    @Test
    fun duplicatesAndLatePacketsAreIgnored() {
        val d = depacketizer()
        d.feed(10, 0, true, idr(10))
        d.feed(10, 0, true, idr(10))
        d.feed(11, 3000, true, pSlice())
        d.feed(9, 0, true, idr(10))
        d.feed(12, 6000, true, pSlice())

        assertEquals(3, units.size)
        assertEquals(0L, d.lostPackets)
    }

    @Test
    fun sequenceNumbersWrap() {
        val d = depacketizer()
        d.feed(65535, 0, true, idr(10))
        d.feed(0, 3000, true, pSlice())

        assertEquals(2, units.size)
        assertEquals(0L, d.lostPackets)
    }

    @Test
    fun rtpTimestampsWrap() {
        val d = depacketizer()
        d.feed(1, 0xFFFFF000L, true, idr(10))
        d.feed(2, 0x00000BB8L, true, pSlice()) // 4096 ticks to the wrap, then 3000 more

        assertEquals(2, units.size)
        assertEquals((0x1000L + 0xBB8L) * 1_000_000L / 90_000L, units[1].presentationTimeUs)
    }

    @Test
    fun aMissingMarkerEndsThePictureWhenTheTimestampChanges() {
        val d = depacketizer()
        d.feed(1, 0, false, idr(10))
        d.feed(2, 3000, true, pSlice())

        assertEquals(listOf(true, false), units.map { it.isKeyFrame })
    }

    @Test
    fun inBandParameterSetsReplaceTheSdpOnesAndAreAnnounced() {
        val d = depacketizer()
        d.announceFormat()
        val otherSps = hex("6742c016d900a02ff970110000030001000003001e0f162e48")
        val otherPps = hex("68cb83cb20")
        d.feed(1, 0, true, stapA(otherSps, otherPps, idr(10)))

        assertEquals(2, formats.size)
        assertEquals(640, formats[1].width)
        assertEquals(360, formats[1].height)
        assertEquals(1, units.size)
        // Later keyframes without parameter sets get the new ones.
        d.feed(2, 3000, true, idr(10))
        assertContentEquals(annexB(otherSps, otherPps, idr(10)), units[1].data)
    }

    @Test
    fun aKeyframeWithoutAnyParameterSetsCannotStartTheStream() {
        val d = depacketizer(sps = null, pps = null)
        d.feed(1, 0, true, idr(10))
        d.feed(2, 3000, true, stapA(SPS, PPS, idr(10)))

        assertEquals(1, units.size)
        assertEquals(1L, d.droppedAccessUnits)
    }

    @Test
    fun overlongPicturesAreDroppedAndMemoryStaysBounded() {
        val d = depacketizer(max = 4096)
        fuA(idr(10_000), 10).forEachIndexed { i, piece -> d.feed(1 + i, 0, i == 9, piece) }
        d.feed(11, 3000, true, idr(100))

        assertEquals(1, units.size)
        assertEquals(3000L * 1_000_000L / 90_000L, units[0].presentationTimeUs)
    }

    @Test
    fun brokenAggregatesAndFragmentsAreRejected() {
        val d = depacketizer()
        // STAP-A whose size field runs past the packet.
        d.feed(1, 0, true, byteArrayOf(24, 0, 50, 0x65, 0x88.toByte()))
        // FU-A end piece without a start.
        d.feed(2, 3000, true, byteArrayOf(0x7C, 0x45, 1, 2, 3))
        // Interleaved-mode packet types.
        d.feed(3, 6000, true, byteArrayOf(25, 0, 0))
        d.feed(4, 9000, true, idr(10))

        assertEquals(1, units.size)
        assertTrue(units[0].isKeyFrame)
    }

    @Test
    fun rtpHeadersWithCsrcsExtensionsAndPaddingParse() {
        val payload = byteArrayOf(0x41, 1, 2, 3)
        val packet = byteArrayOf(
            0xB1.toByte(), 0xE0.toByte(), 0x00, 0x05, // V=2, P=1, X=1, CC=1; M=1, PT=96; seq 5
            0, 0, 0x0B, 0xB8.toByte(), // timestamp 3000
            0x12, 0x34, 0x56, 0x78, // SSRC
            0, 0, 0, 1, // one CSRC
            0xBE.toByte(), 0xDE.toByte(), 0, 1, 9, 9, 9, 9, // extension with one word
        ) + payload + byteArrayOf(0, 0, 3) // three bytes of padding
        val rtp = checkNotNull(RtpPacket.parse(packet, packet.size))
        assertTrue(rtp.marker)
        assertEquals(96, rtp.payloadType)
        assertEquals(5, rtp.sequenceNumber)
        assertEquals(3000L, rtp.timestamp)
        assertEquals(0x12345678L, rtp.ssrc)
        assertContentEquals(payload, packet.copyOfRange(rtp.payloadOffset, rtp.payloadOffset + rtp.payloadLength))

        assertNull(RtpPacket.parse(packet, 11), "too short")
        assertNull(RtpPacket.parse(byteArrayOf(0x40) + packet.copyOfRange(1, packet.size), packet.size), "version 1")
        val badPadding = packet.copyOf().also { it[it.size - 1] = 100 }
        assertNull(RtpPacket.parse(badPadding, badPadding.size), "padding longer than the payload")
    }
}
