package dev.skye.orcahandy.cam

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CamQualityTest {
    private val minute = 60_000L

    @Test
    fun `a charger that can't keep up is seen from the trend`() {
        val trend = BatteryTrend()
        // A phone on a computer's USB port: 68 % to 61 % in under two hours, "charging" all along.
        assertEquals(false, trend.offer(0, 68, plugged = true))
        assertEquals(false, trend.offer(14 * minute, 67, plugged = true))
        assertEquals(true, trend.offer(28 * minute, 66, plugged = true))
        assertEquals(true, trend.offer(42 * minute, 65, plugged = true))
        // The same level again (Android sends the battery's state often): still falling.
        assertEquals(true, trend.offer(43 * minute, 65, plugged = true))
        // Climbing again (a better charger, fewer viewers): charging.
        assertEquals(false, trend.offer(50 * minute, 66, plugged = true))
    }

    @Test
    fun `one point down, a slow drift or off the charger is not falling`() {
        val trend = BatteryTrend()
        assertEquals(false, trend.offer(0, 80, plugged = true))
        assertEquals(false, trend.offer(10 * minute, 79, plugged = true))
        // Two points, but over more than an hour: within any hour only one.
        val slow = BatteryTrend()
        slow.offer(0, 80, plugged = true)
        slow.offer(50 * minute, 79, plugged = true)
        assertEquals(false, slow.offer(120 * minute, 78, plugged = true))
        // Off the charger it is simply not charging; back on, it starts over.
        assertEquals(false, trend.offer(20 * minute, 70, plugged = false))
        assertEquals(false, trend.offer(21 * minute, 69, plugged = true))
        assertEquals(false, trend.offer(22 * minute, null, plugged = true))
    }

    @Test
    fun `falling on the charger lets the battery soften the picture`() {
        // CamService passes charging = plugged && !falling: a low battery counts again.
        assertEquals(0.5f, bitrateShare(QualityInputs(batteryPercent = 18, charging = false, falling = true)), 0f)
    }

    @Test
    fun `a cool charging phone with one viewer on Wi-Fi gets everything`() {
        val q = QualityInputs(thermalStatus = 0, batteryPercent = 50, charging = true, onMobileData = false, viewers = 1)
        assertEquals(1f, bitrateShare(q), 0f)
        assertNull(qualityReason(q))
    }

    @Test
    fun `the battery only counts off the charger`() {
        assertEquals(1f, batteryShare(5, charging = true), 0f)
        assertEquals(0.3f, batteryShare(10, charging = false), 0f)
        assertEquals(0.5f, batteryShare(18, charging = false), 0f)
        assertEquals(0.75f, batteryShare(35, charging = false), 0f)
        assertEquals(1f, batteryShare(36, charging = false), 0f)
        assertEquals(1f, batteryShare(null, charging = false), 0f)
    }

    @Test
    fun `the lowest limit wins, not their product`() {
        val q = QualityInputs(thermalStatus = 2, batteryPercent = 18, charging = false, onMobileData = false, viewers = 5)
        assertEquals(0.5f, bitrateShare(q), 0f) // moderate heat 0.6, battery 0.5, five viewers 0.5
        val hot = q.copy(thermalStatus = 3)
        assertEquals(0.35f, bitrateShare(hot), 0f)
        assertEquals("hot (thermal 3)", qualityReason(hot))
    }

    @Test
    fun `the frame rate halves only once the picture is this soft`() {
        assertNull(frameRateCap(QualityInputs()))
        assertNull(frameRateCap(QualityInputs(thermalStatus = 2))) // moderate heat: 0.6, full frame rate
        assertEquals(LOW_FRAME_RATE, frameRateCap(QualityInputs(onMobileData = true)))
        assertEquals(LOW_FRAME_RATE, frameRateCap(QualityInputs(batteryPercent = 9, charging = false)))
        assertEquals(LOW_FRAME_RATE, frameRateCap(QualityInputs(thermalStatus = 4)))
        assertNull(frameRateCap(QualityInputs(viewers = 9))) // many viewers: half the bitrate, all the frames
    }

    @Test
    fun `mobile data and many viewers lower it`() {
        assertEquals(MOBILE_DATA_SHARE, bitrateShare(QualityInputs(onMobileData = true)), 0f)
        assertEquals("mobile data", qualityReason(QualityInputs(onMobileData = true)))
        assertEquals(1f, viewerShare(2), 0f)
        assertEquals(0.75f, viewerShare(3), 0f)
        assertEquals(0.5f, viewerShare(9), 0f)
        assertEquals("3 viewers", qualityReason(QualityInputs(viewers = 3)))
    }
}
