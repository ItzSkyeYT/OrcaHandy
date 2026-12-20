package dev.skye.orcahandy.camcore

import dev.skye.orcahandy.camcore.remote.SignalMessage
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import dev.skye.orcahandy.camcore.remote.RemoteRoom
import org.junit.Assert.assertNull
import org.junit.Test

class SignalAlertsTest {
    @Test
    fun alertsAndMotionGoThroughTheSignal() {
        val alerts = SignalMessage("alerts", "viewer", "alerts-12345678", 1_000L, printing = true, sensitivity = "high")
        assertEquals(alerts, SignalMessage.decode(alerts.encode()))
        val power = SignalMessage("power", "cam", "power-12345678", 3_000L, problem = "falling", battery = 59)
        assertEquals(power, SignalMessage.decode(power.encode()))
        assertNull(SignalMessage.decode(power.copy(problem = "on fire").encode()))
        // A sensitivity this Cam doesn't know is dropped (normal), not the whole message.
        assertEquals(null, SignalMessage.decode(alerts.copy(sensitivity = "extreme").encode())!!.sensitivity)
        val off = SignalMessage("alerts_off", "viewer", "alerts-12345678", 1_500L)
        assertEquals(off, SignalMessage.decode(off.encode()))
        val motion = SignalMessage("motion", "cam", "motion-12345678", 2_000L, picture = "/9j/4AAQ")
        assertEquals(motion, SignalMessage.decode(motion.encode()))
        // The timelapse away from home: a job id that is a valid folder name, and the count back.
        val frame = SignalMessage("timelapse_frame", "viewer", "tl-12345678", 4_000L, job = "oh1abc-lz9x2k")
        assertEquals(frame, SignalMessage.decode(frame.encode()))
        val count = SignalMessage("timelapse_count", "cam", "tl-12345678", 4_100L, job = "oh1abc-lz9x2k", count = 42)
        assertEquals(count, SignalMessage.decode(count.encode()))
        assertNull(SignalMessage.decode(SignalMessage("timelapse_frame", "viewer", "tl-12345678", 4_000L, job = "../x").encode()))
        // The older messages carry neither.
        val hello = SignalMessage.decode(SignalMessage("hello", "viewer", "hello-12345678", 3_000L).encode())!!
        assertNull(hello.picture)
        assertNull(hello.printing)
    }
}

/** Motion alerts through a relay (#45): a phone's wish reaches the Cam, the Cam's picture reaches the phone. */
class MotionAlertRelayTest {
    @Test
    fun aWishOneWayAndAPictureTheOther() {
        val relay = FakeRelay()
        val room = RemoteRoom("test-pair-ASDFGH-1234")
        val atCam = java.util.concurrent.LinkedBlockingQueue<SignalMessage>()
        val atPhone = java.util.concurrent.LinkedBlockingQueue<SignalMessage>()
        val cam = dev.skye.orcahandy.camcore.remote.NostrSignal(room, "cam", { atCam.put(it) }, listOf("wss://a"), relay)
        val phone = dev.skye.orcahandy.camcore.remote.NostrSignal(room, "viewer", { atPhone.put(it) }, listOf("wss://a"), relay)
        cam.start()
        phone.start()
        try {
            phone.send(SignalMessage("alerts", "viewer", "alerts-12345678", System.currentTimeMillis(), printing = false))
            val wish = atCam.poll(2, java.util.concurrent.TimeUnit.SECONDS)!!
            assertEquals("alerts", wish.type)
            assertEquals(false, wish.printing)
            // A picture the size the Cam sends (320 wide, up to 24 KB): it gets through sealed, unchanged.
            val jpeg = ByteArray(24_000) { (it * 7).toByte() }
            val picture = java.util.Base64.getEncoder().encodeToString(jpeg)
            cam.send(SignalMessage("motion", "cam", java.util.UUID.randomUUID().toString(), System.currentTimeMillis(), picture = picture))
            val alert = atPhone.poll(2, java.util.concurrent.TimeUnit.SECONDS)!!
            assertEquals("motion", alert.type)
            assertArrayEquals(jpeg, java.util.Base64.getDecoder().decode(alert.picture))
            // What the relays carry stays under the size public relays take (64 KB is a common limit).
            assertTrue(relay.events.maxOf { it.length } < 64_000)
            phone.send(SignalMessage("alerts_off", "viewer", "alerts-12345678", System.currentTimeMillis()))
            assertEquals("alerts_off", atCam.poll(2, java.util.concurrent.TimeUnit.SECONDS)!!.type)
        } finally {
            cam.close()
            phone.close()
        }
    }
}
