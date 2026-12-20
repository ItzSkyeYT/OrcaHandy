package dev.skye.orcahandy.core.lan.camera

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SessionMeterTest {
    private val ms = 1_000_000L

    private fun unit(key: Boolean, size: Int = 1000) = AccessUnit(ByteArray(size), 0, key)

    @Test
    fun saysWhenTheFirstPacketPictureAndKeyframeCame() {
        val meter = SessionMeter()
        meter.begin(0)
        assertEquals("first video packet 40 ms after PLAY", meter.rtp(100, 1400, 40 * ms))
        assertTrue(meter.picture(unit(key = false), 50 * ms)!!.startsWith("first picture 50 ms after PLAY (1000 bytes, not a keyframe"))
        assertNull(meter.picture(unit(key = false), 83 * ms))
        val key = meter.picture(unit(key = true), 900 * ms)!!
        assertTrue(key.contains("first keyframe 900 ms after PLAY, after 2 pictures"), key)
    }

    @Test
    fun countsMissingPacketsAndIgnoresARestart() {
        val meter = SessionMeter()
        meter.begin(0)
        meter.rtp(10, 1000, 1 * ms)
        val line = meter.rtp(14, 1000, 2 * ms)!!
        assertTrue(line.startsWith("3 packets missing (sequence 10 to 14)"), line)
        // Wrapping around 65535 is no loss; a jump of thousands is a restarted sequence, not counted.
        meter.rtp(65535, 1000, 3 * ms)
        assertNull(meter.rtp(0, 1000, 4 * ms))
        val summary = meter.summary(10_000 * ms, final = true)!!
        assertTrue(summary.contains(", 3 packets lost"), summary)
    }

    @Test
    fun aSilenceGetsALineAndSoDoesItsEnd() {
        val meter = SessionMeter()
        meter.begin(0)
        assertNull(meter.quiet(1_000 * ms))
        assertEquals("nothing from the camera for 1600 ms", meter.quiet(1_600 * ms))
        assertNull(meter.quiet(1_900 * ms), "said once")
        assertEquals("data again after 2500 ms of silence", meter.data(2_500 * ms))
        assertNull(meter.data(2_510 * ms))
    }

    @Test
    fun summarisesEveryTenSeconds() {
        val meter = SessionMeter()
        meter.begin(0)
        var t = 0L
        for (n in 0 until 300) {
            t = n * 33 * ms
            meter.rtp(n, 1000, t)
            meter.picture(unit(key = n % 30 == 0), t)
        }
        assertNull(meter.summary(5_000 * ms))
        val line = meter.summary(10_000 * ms)!!
        assertTrue(line.startsWith("last 10.0 s: 300 pictures (30.0 fps), a keyframe every 990 ms, 0.30 MB (0.24 Mbit/s), 0 packets lost"), line)
        // The next period starts empty.
        assertTrue(meter.summary(20_000 * ms)!!.contains(": 0 pictures"))
    }
}
