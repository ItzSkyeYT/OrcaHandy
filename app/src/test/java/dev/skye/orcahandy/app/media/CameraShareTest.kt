package dev.skye.orcahandy.app.media

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraShareTest {
    private val live = byteArrayOf(1, 2, 3)
    private val connected = byteArrayOf(9)

    @Test
    fun withTheLiveViewOnScreenAGrabNeverConnects() {
        val key = "LIVE-ON-SCREEN"
        val connects = AtomicInteger()
        val handle = CameraShare.register(key) { live }
        try {
            val picture = CameraShare.grab(key) {
                connects.incrementAndGet()
                connected
            }
            assertArrayEquals(live, picture)
            assertEquals(0, connects.get())
        } finally {
            handle.close()
        }
    }

    @Test
    fun aLiveViewWithNoPictureGivesNothingRatherThanASecondConnection() {
        val key = "LIVE-NO-PICTURE"
        val handle = CameraShare.register(key) { null }
        try {
            assertNull(CameraShare.grab(key) { connected })
        } finally {
            handle.close()
        }
    }

    @Test
    fun withoutALiveViewTheGrabConnectsAndMarksTheCameraBusy() {
        val key = "NO-LIVE"
        var busyDuring = false
        val picture = CameraShare.grab(key) {
            busyDuring = CameraShare.grabbing(key)
            connected
        }
        assertArrayEquals(connected, picture)
        assertTrue(busyDuring)
        assertFalse(CameraShare.grabbing(key))
    }

    @Test
    fun aLiveViewStartingDuringAGrabWaitsForItToEnd() {
        val key = "WAIT-FOR-GRAB"
        val inside = CountDownLatch(1)
        val release = CountDownLatch(1)
        val grab = Thread {
            CameraShare.grab(key) {
                inside.countDown()
                release.await(5, TimeUnit.SECONDS)
                connected
            }
        }.apply { start() }
        assertTrue(inside.await(5, TimeUnit.SECONDS))

        val started = CountDownLatch(1)
        val ranAtOnce = CameraShare.whenFree(key) { started.countDown() }
        assertFalse(ranAtOnce)
        assertEquals(1L, started.count) // still waiting while the grab is connected

        release.countDown()
        assertTrue(started.await(5, TimeUnit.SECONDS))
        grab.join(5_000)
        assertFalse(CameraShare.grabbing(key))
    }

    @Test
    fun withNoGrabTheLiveViewStartsAtOnce() {
        var ran = false
        assertTrue(CameraShare.whenFree("FREE") { ran = true })
        assertTrue(ran)
    }

    @Test
    fun aFailedGrabStillFreesTheCamera() {
        val key = "FAILING-GRAB"
        runCatching { CameraShare.grab(key) { error("camera gone") } }
        assertFalse(CameraShare.grabbing(key))
        var ran = false
        assertTrue(CameraShare.whenFree(key) { ran = true })
        assertTrue(ran)
    }

    @Test
    fun anOldViewClosingDoesNotRemoveTheNewOne() {
        val key = "TWO-VIEWS"
        val old = CameraShare.register(key) { byteArrayOf(0) }
        val new = CameraShare.register(key) { live }
        old.close()
        try {
            assertArrayEquals(live, CameraShare.grab(key) { connected })
        } finally {
            new.close()
        }
        assertArrayEquals(connected, CameraShare.grab(key) { connected })
    }
}
