package dev.skye.orcahandy.core.cloud

import dev.skye.orcahandy.core.lan.camera.AccessUnit
import dev.skye.orcahandy.core.lan.camera.AnnexB
import dev.skye.orcahandy.core.lan.camera.CameraListener
import dev.skye.orcahandy.core.lan.camera.VideoFormat
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CloudCameraFeedTest {
    private fun hex(text: String) = ByteArray(text.length / 2) { text.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    // libx264's 1920x1080 30 fps SPS (as in H264Test), a synthetic PPS and slices.
    private val sps = hex("67640028acd940780227e5c044000003000400000300f03c60c658")
    private val pps = hex("68ebe3cb22c0")
    private val idr = hex("6588840067c51d")
    private val slice = hex("419a2211")
    private fun au(vararg nals: ByteArray) = nals.fold(ByteArray(0)) { acc, nal -> acc + byteArrayOf(0, 0, 0, 1) + nal }

    private val formats = mutableListOf<VideoFormat>()
    private val units = mutableListOf<AccessUnit>()
    private val feed = CloudCameraFeed(object : CameraListener {
        override fun onFormat(format: VideoFormat) {
            formats += format
        }

        override fun onAccessUnit(unit: AccessUnit) {
            units += unit
        }
    })

    @Test
    fun annexBSplitsAndReadsTheParameterSets() {
        val keyframe = au(sps, pps, idr)
        assertEquals(3, AnnexB.nals(keyframe).size)
        assertTrue(AnnexB.isKeyFrame(keyframe))
        assertFalse(AnnexB.isKeyFrame(au(slice)))
        val format = AnnexB.formatOf(keyframe)!!
        assertEquals(1920, format.width)
        assertEquals(1080, format.height)
        // Three-byte start codes too.
        assertEquals(2, AnnexB.nals(byteArrayOf(0, 0, 1) + sps + byteArrayOf(0, 0, 1) + pps).size)
    }

    @Test
    fun theFeedStartsAtTheFirstKeyframeWithItsFormat() {
        feed.onSample(au(slice), 0, keyFrame = false) // joined mid-stream: nothing to decode yet
        feed.onSample(au(sps, pps, idr), 33_333, keyFrame = true)
        feed.onSample(au(slice), 66_666, keyFrame = false)
        feed.onSample(au(sps, pps, idr), 99_999, keyFrame = true) // same parameter sets: no new format

        assertEquals(1, formats.size)
        assertEquals(1920, formats.single().width)
        assertEquals(listOf(33_333L, 66_666L, 99_999L), units.map { it.presentationTimeUs })
        assertEquals(listOf(true, false, true), units.map { it.isKeyFrame })
    }

    @Test
    fun anUnflaggedIdrStillCountsAsAKeyframe() {
        // Bambu's library flags only some keyframes; the IDR NAL unit says it too.
        feed.onSample(au(sps, pps, idr), 0, keyFrame = false)
        assertEquals(1, units.size)
        assertTrue(units.single().isKeyFrame)
    }
}
