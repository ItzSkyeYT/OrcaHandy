package dev.skye.orcahandy.camcore

import dev.skye.orcahandy.camcore.remote.NostrSignal
import dev.skye.orcahandy.camcore.remote.RemoteRoom
import dev.skye.orcahandy.camcore.remote.SignalMessage
import java.awt.Color
import java.awt.Font
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.imageio.ImageIO
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Not a test: a stand-in Cam for trying OrcaHandy's motion alerts on a real phone through the real relays
 * (11 Dec). With a test pairing password in `.fakecam/secret` at the checkout's root (never committed), it
 * joins that room, waits up to 4 minutes for a phone's "alerts" wish, then sends one motion alert with a
 * drawn test picture, and reports what it saw. Only with `.fakecam/nostr` there too (an empty file): the password
 * alone stays for pairing test Cams, and a full test run must not send alerts to a phone listening for them.
 */
class FakeCamLiveCheck {
    @Test
    fun oneMotionAlert() {
        val dir = listOf(File("../.fakecam"), File(".fakecam")).firstOrNull { File(it, "nostr").isFile && File(it, "secret").isFile }
        assumeTrue(dir != null)
        val file = File(dir, "secret")
        val secret = file!!.readText().trim()
        val heard = LinkedBlockingQueue<SignalMessage>()
        NostrSignal(RemoteRoom(secret), "cam", { heard.put(it) }).use { cam ->
            cam.start()
            println("FAKECAM listening")
            val deadline = System.currentTimeMillis() + 240_000
            var wish: SignalMessage? = null
            while (wish == null && System.currentTimeMillis() < deadline) {
                wish = heard.poll(5, TimeUnit.SECONDS)?.takeIf { it.type == "alerts" }
            }
            println("FAKECAM wish: ${wish?.let { "alerts, printing=${it.printing}" } ?: "none within 4 minutes"} (relays connected: ${cam.connected})")
            if (wish == null) return
            val picture = BufferedImage(320, 180, BufferedImage.TYPE_INT_RGB).apply {
                createGraphics().apply {
                    color = Color(30, 40, 60)
                    fillRect(0, 0, 320, 180)
                    color = Color(240, 160, 60)
                    fillOval(120, 40, 80, 100)
                    color = Color.WHITE
                    font = Font(Font.SANS_SERIF, Font.BOLD, 22)
                    drawString("Test motion alert", 70, 170)
                    dispose()
                }
            }
            val jpeg = ByteArrayOutputStream().also { ImageIO.write(picture, "jpg", it) }.toByteArray()
            Thread.sleep(2_000)
            val sent = cam.send(SignalMessage("motion", "cam", java.util.UUID.randomUUID().toString(), System.currentTimeMillis(), picture = java.util.Base64.getEncoder().encodeToString(jpeg)))
            println("FAKECAM motion sent=$sent (${jpeg.size} bytes)")
            // And a power problem, as a Cam on a weak charger sends it.
            Thread.sleep(3_000)
            val power = cam.send(SignalMessage("power", "cam", java.util.UUID.randomUUID().toString(), System.currentTimeMillis(), problem = "falling", battery = 59))
            println("FAKECAM power sent=$power")
            // Then waits up to 3 minutes for "Send a test" on the phone, and answers it like a Cam.
            val until = System.currentTimeMillis() + 180_000
            var asked: SignalMessage? = null
            while (asked == null && System.currentTimeMillis() < until) {
                asked = heard.poll(5, TimeUnit.SECONDS)?.takeIf { it.type == "alerts_test" }
            }
            if (asked != null) {
                val answered = cam.send(SignalMessage("motion_test", "cam", java.util.UUID.randomUUID().toString(), System.currentTimeMillis(), picture = java.util.Base64.getEncoder().encodeToString(jpeg)))
                println("FAKECAM test asked, answered=$answered")
            } else {
                println("FAKECAM no test asked within 3 minutes")
            }
            Thread.sleep(15_000) // the outbox reaches relays that open late
        }
    }
}
