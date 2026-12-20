package dev.skye.orcahandy.camcore

import java.awt.Color
import java.awt.Font
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import javax.imageio.ImageIO
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Not a test: a stand-in Cam's web server on this computer's loopback, for trying OrcaHandy's Cam timelapse
 * end to end on a phone through `adb reverse` (11 Dec), with only the camera faked. The real CamHttpServer
 * and CamTimelapseStore on CAM_HTTP_PORT, numbered drawn pictures, and a bare listener on CAM_RTSP_PORT (the
 * port OrcaHandy checks to decide the Cam is here). Runs for the minutes in `.fakecam/http` with the pairing
 * password in `.fakecam/secret`, logging to `.fakecam/http.log`. Skipped without those files.
 */
class FakeCamHttpLiveCheck {
    @Test
    fun serveATimelapse() {
        val dir = listOf(File("../.fakecam"), File(".fakecam")).firstOrNull { File(it, "http").isFile && File(it, "secret").isFile }
        assumeTrue(dir != null)
        val minutes = File(dir, "http").readText().trim().toLongOrNull() ?: 8
        val log = File(dir, "http.log").apply { writeText("") }
        fun say(text: String) = log.appendText("${java.time.LocalTime.now().withNano(0)} $text\n")
        var shots = 0
        fun picture(): ByteArray {
            shots++
            val image = BufferedImage(640, 360, BufferedImage.TYPE_INT_RGB).apply {
                createGraphics().apply {
                    color = Color(20, 30, 50)
                    fillRect(0, 0, 640, 360)
                    color = Color(240, 160, 60)
                    font = Font(Font.SANS_SERIF, Font.BOLD, 64)
                    drawString("Picture $shots", 140, 200)
                    dispose()
                }
            }
            return ByteArrayOutputStream().also { ImageIO.write(image, "jpg", it) }.toByteArray()
        }
        val root = Files.createTempDirectory("fakecam-timelapse").toFile()
        val store = CamTimelapseStore(
            root,
            takePicture = { picture().also { say("picture ${shots} taken") } },
            makeVideo = { frames, out ->
                say("video asked: ${frames.size} pictures")
                // Not a real video: the pictures one after the other, so its size says they all arrived.
                out.outputStream().use { o -> frames.forEach { f -> o.write(f.readBytes()) } }
                true
            },
        )
        val loopback = InetAddress.getLoopbackAddress()
        val rtspPort = ServerSocket(CAM_RTSP_PORT, 8, loopback)
        Thread {
            while (!rtspPort.isClosed) runCatching { rtspPort.accept().close() }
        }.apply { isDaemon = true }.start()
        val server = CamHttpServer(
            CamAccess(File(dir, "secret").readText().trim()),
            CamHttpServerTest.FakeControls(),
            port = CAM_HTTP_PORT,
            bind = loopback,
            log = { say(it) },
            timelapse = object : CamTimelapse by store {
                override fun frame(job: String) = store.frame(job).also { say("frame $job: $it") }
                override fun finish(job: String) = store.finish(job).also { say("finish $job: $it") }
                override fun video(job: String) = store.video(job).also { say("video $job: ${it?.length()} bytes") }
                override fun delete(job: String) = store.delete(job).also { say("delete $job: $it") }
            },
        )
        server.start()
        say("listening on $CAM_HTTP_PORT and $CAM_RTSP_PORT for $minutes min")
        // The Cam's room on the real relays too, for the phone away from home (as CamRemote does).
        val secret = File(dir, "secret").readText().trim()
        lateinit var room: dev.skye.orcahandy.camcore.remote.NostrSignal
        room = dev.skye.orcahandy.camcore.remote.NostrSignal(dev.skye.orcahandy.camcore.remote.RemoteRoom(secret), "cam", { message ->
            val job = message.job
            when (message.type) {
                "timelapse_frame" -> if (job != null) Thread {
                    val taken = store.frame(job)
                    val count = store.status().firstOrNull { it.id == job }?.pictures ?: 0
                    say("relay frame $job: $taken, $count")
                    room.send(dev.skye.orcahandy.camcore.remote.SignalMessage("timelapse_count", "cam", message.session, System.currentTimeMillis(), job = job, count = count))
                }.start()
                "timelapse_finish" -> if (job != null) say("relay finish $job: ${store.finish(job)}")
                else -> say("relay ${message.type}")
            }
        })
        room.start()
        Thread.sleep(minutes * 60_000)
        room.close()
        server.close()
        rtspPort.close()
        say("done; left on the stand-in: ${store.status()}")
        root.deleteRecursively()
    }
}
