package dev.skye.orcahandy.core.cam

import dev.skye.orcahandy.camcore.CAM_USERNAME
import dev.skye.orcahandy.camcore.CamAccess
import dev.skye.orcahandy.camcore.CamRtspServer
import dev.skye.orcahandy.core.camera.CameraKind
import dev.skye.orcahandy.core.camera.CustomCamera
import dev.skye.orcahandy.core.camera.CustomRtsp
import dev.skye.orcahandy.core.lan.camera.AccessUnit
import dev.skye.orcahandy.core.lan.camera.AnnexB
import dev.skye.orcahandy.core.lan.camera.CameraException
import dev.skye.orcahandy.core.lan.camera.CameraListener
import dev.skye.orcahandy.core.lan.camera.FakeRtspsServer
import dev.skye.orcahandy.core.lan.camera.RtspCameraClient
import dev.skye.orcahandy.core.lan.camera.VideoFormat
import java.io.Closeable
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** OrcaHandy Cam's RTSP server, watched with OrcaHandy's own RTSP client, as the app will watch a Cam. */
class CamRtspServerTest {
    private val password = "pair-1234-ABCD-wxyz"
    private val closeables = mutableListOf<Closeable>()

    @After
    fun cleanUp() {
        closeables.reversed().forEach { runCatching { it.close() } }
    }

    private fun <T : Closeable> track(thing: T): T = thing.also { closeables += it }

    private class Recorder : CameraListener {
        val formats = LinkedBlockingQueue<VideoFormat>()
        val units = LinkedBlockingQueue<AccessUnit>()
        val errors = LinkedBlockingQueue<CameraException>()
        override fun onFormat(format: VideoFormat) = formats.put(format)
        override fun onAccessUnit(unit: AccessUnit) = units.put(unit)
        override fun onError(error: CameraException) = errors.put(error)
    }

    private val fast = RtspCameraClient.Settings(controlTimeoutMs = 3_000, dataTimeoutMs = 4_000, keepAliveIntervalMs = 500, closeGraceMs = 300)

    private fun server(open: Boolean = false): Pair<CamRtspServer, Int> {
        val server = track(CamRtspServer(CamAccess(password, open = open), port = 0, bind = InetAddress.getLoopbackAddress()))
        server.setFormat(FakeRtspsServer.SPS, FakeRtspsServer.PPS)
        return server to server.start()
    }

    private fun client(port: Int, recorder: Recorder, pass: String = password, settings: RtspCameraClient.Settings = fast): RtspCameraClient {
        val camera = CustomCamera("cam", "Cam", CameraKind.RTSP, "rtsp://127.0.0.1:$port/live", username = CAM_USERNAME, password = pass)
        return track(CustomRtsp.client(camera, recorder, settings))
    }

    private fun annexB(vararg nals: ByteArray): ByteArray = nals.fold(ByteArray(0)) { all, nal -> all + byteArrayOf(0, 0, 0, 1) + nal }

    private val idr = byteArrayOf(0x65, 0x11, 0x22, 0x33, 0x44)
    private fun p(n: Int) = byteArrayOf(0x41, n.toByte(), 0x5A, 0x5B)

    /** Publishes 30 fps video (a keyframe every 30 frames) until closed. */
    private fun camera(server: CamRtspServer, keyEvery: Int = 30): Closeable {
        val running = AtomicBoolean(true)
        val thread = Thread {
            var n = 0
            while (running.get()) {
                val key = n % keyEvery == 0
                server.publish(if (key) annexB(idr) else annexB(p(n)), n * 33_333L, key)
                n++
                Thread.sleep(33)
            }
        }.apply { isDaemon = true; start() }
        return track(Closeable { running.set(false); thread.join(1_000) })
    }

    @Test
    fun aViewerGetsTheFormatAndTheFramesIntact() {
        val (server, port) = server()
        camera(server)
        val recorder = Recorder()
        client(port, recorder).start()

        val format = checkNotNull(recorder.formats.poll(5, TimeUnit.SECONDS))
        assertArrayEquals(FakeRtspsServer.SPS, format.sps)
        assertArrayEquals(FakeRtspsServer.PPS, format.pps)
        val first = checkNotNull(recorder.units.poll(5, TimeUnit.SECONDS))
        assertTrue("the first picture is a keyframe", first.isKeyFrame)
        assertTrue(AnnexB.nals(first.data).any { it.contentEquals(idr) })
        // The following pictures are the published ones, whole.
        val next = checkNotNull(recorder.units.poll(5, TimeUnit.SECONDS))
        val nal = AnnexB.nals(next.data).single()
        assertEquals(0x41, nal[0].toInt())
        assertEquals(4, nal.size)
        assertTrue(recorder.errors.isEmpty())
        assertEquals(1, server.viewers)
    }

    @Test
    fun aLargePictureArrivesWholeThroughFragmentation() {
        val (server, port) = server()
        val recorder = Recorder()
        client(port, recorder).start()
        val big = ByteArray(100_000) { (it * 7 + 1).toByte() }.also { it[0] = 0x65 }
        // Publish until the viewer is playing and has the big keyframe.
        val deadline = System.currentTimeMillis() + 5_000
        var got: AccessUnit? = null
        var n = 0
        while (got == null && System.currentTimeMillis() < deadline) {
            server.publish(annexB(big), n++ * 33_333L, keyFrame = true)
            got = recorder.units.poll(200, TimeUnit.MILLISECONDS)
        }
        assertNotNull("no picture arrived", got)
        assertTrue(AnnexB.nals(got!!.data).any { it.contentEquals(big) })
    }

    @Test
    fun aViewerJoiningMidGroupStartsAtAKeyframe() {
        val (server, port) = server()
        camera(server, keyEvery = 60)
        Thread.sleep(700) // well inside a group of pictures
        val recorder = Recorder()
        client(port, recorder).start()
        val first = checkNotNull(recorder.units.poll(5, TimeUnit.SECONDS))
        assertTrue("a viewer starts at the group's keyframe", first.isKeyFrame)
        // And quickly: the group since the keyframe is replayed rather than waiting up to 2 s for the next one.
        assertNotNull(recorder.units.poll(1, TimeUnit.SECONDS))
    }

    private fun watched(server: CamRtspServer, by: Int) {
        val end = System.currentTimeMillis() + 10_000
        while (server.viewers != by && System.currentTimeMillis() < end) Thread.sleep(20)
        assertEquals(by, server.viewers)
    }

    /** Several phones watch one Cam, each with its own pictures; one that leaves or stops takes nobody along. */
    @Test
    fun eightPhonesWatchAtOnceAndANinthIsToldItIsBusy() {
        val (server, port) = server()
        camera(server, keyEvery = 15)
        // A busy machine may take a while over eight: none should give up meanwhile.
        val patient = fast.copy(controlTimeoutMs = 15_000, dataTimeoutMs = 20_000)
        val phones = List(8) { Recorder().let { it to client(port, it, settings = patient).also(RtspCameraClient::start) } }
        for ((i, phone) in phones.withIndex()) {
            assertTrue("phone ${i + 1} starts at a keyframe", checkNotNull(phone.first.units.poll(10, TimeUnit.SECONDS)) { "phone ${i + 1} sees nothing" }.isKeyFrame)
        }
        // Counted as watching a moment after its first picture has gone out.
        watched(server, by = 8)

        val ninth = Recorder()
        client(port, ninth).start()
        assertEquals(CameraException.Reason.BUSY, checkNotNull(ninth.errors.poll(5, TimeUnit.SECONDS)).reason)

        // One leaves and one pauses: the others go on, and there's room again.
        phones[0].second.close()
        phones[1].second.setPlaying(false)
        watched(server, by = 6)
        phones.forEach { it.first.units.clear() }
        for (i in 2 until 8) assertNotNull("phone ${i + 1} still sees it", phones[i].first.units.poll(3, TimeUnit.SECONDS))
        val late = Recorder()
        client(port, late, settings = patient).start()
        assertNotNull("the place that came free", late.units.poll(5, TimeUnit.SECONDS))
        assertTrue(phones.drop(1).all { it.first.errors.isEmpty() })
    }

    @Test
    fun aWrongPasswordGivesAnErrorAndNoPictures() {
        val (server, port) = server()
        camera(server)
        val recorder = Recorder()
        client(port, recorder, pass = "not-the-right-one").start()
        val error = checkNotNull(recorder.errors.poll(5, TimeUnit.SECONDS))
        assertEquals(CameraException.Reason.WRONG_ACCESS_CODE, error.reason)
        assertTrue(recorder.units.isEmpty())
        assertEquals(0, server.viewers)
    }

    @Test
    fun openAccessNeedsNoPassword() {
        val (server, port) = server(open = true)
        camera(server)
        val recorder = Recorder()
        client(port, recorder, pass = "").start()
        assertNotNull(recorder.units.poll(5, TimeUnit.SECONDS))
    }

    @Test
    fun pauseStopsThePicturesAndPlayResumesAtAKeyframe() {
        val (server, port) = server()
        camera(server, keyEvery = 15)
        val recorder = Recorder()
        val viewer = client(port, recorder)
        viewer.start()
        assertNotNull(recorder.units.poll(5, TimeUnit.SECONDS))

        viewer.setPlaying(false)
        Thread.sleep(800) // PAUSE goes out on the client's next tick
        recorder.units.clear()
        Thread.sleep(600)
        assertTrue("nothing arrives while paused", recorder.units.isEmpty())
        assertEquals(0, server.viewers)

        viewer.setPlaying(true)
        val first = checkNotNull(recorder.units.poll(5, TimeUnit.SECONDS))
        assertTrue(first.isKeyFrame)
        assertTrue(recorder.errors.isEmpty())
    }

    @Test
    fun twoViewersAtOnce() {
        val (server, port) = server()
        camera(server)
        val a = Recorder()
        val b = Recorder()
        client(port, a).start()
        client(port, b).start()
        assertNotNull(a.units.poll(5, TimeUnit.SECONDS))
        assertNotNull(b.units.poll(5, TimeUnit.SECONDS))
        // Both counted, within a moment: on a busy machine (during a full test run) the count read
        // 1 right after both had pictures, and 2 every time the test ran alone. A viewer really dropped still fails.
        val deadline = System.nanoTime() + 3_000_000_000L
        while (server.viewers < 2 && System.nanoTime() < deadline) Thread.sleep(50)
        assertEquals(2, server.viewers)
    }

    @Test
    fun aViewerThatNeverReadsDoesNotHoldUpAnother() {
        val (server, port) = server(open = true)
        camera(server)
        // A raw viewer that asks to play and then never reads a byte.
        val stuck = track(Socket(InetAddress.getLoopbackAddress(), port))
        val out = stuck.getOutputStream()
        val url = "rtsp://127.0.0.1:$port/live"
        out.write("SETUP $url/track1 RTSP/1.0\r\nCSeq: 1\r\nTransport: RTP/AVP/TCP;unicast;interleaved=0-1\r\n\r\n".toByteArray())
        out.flush()
        Thread.sleep(300)
        val session = Regex("Session: (\\w+)").find(String(stuck.getInputStream().readNBytes(stuck.getInputStream().available())))?.groupValues?.get(1)
        out.write("PLAY $url RTSP/1.0\r\nCSeq: 2\r\nSession: $session\r\n\r\n".toByteArray())
        out.flush()

        Thread.sleep(2_000) // its queue fills
        val recorder = Recorder()
        client(port, recorder, pass = "").start()
        val deadline = System.currentTimeMillis() + 3_000
        var count = 0
        while (System.currentTimeMillis() < deadline) if (recorder.units.poll(100, TimeUnit.MILLISECONDS) != null) count++
        assertTrue("the normal viewer kept getting pictures ($count)", count > 30)
    }

    @Test
    fun udpIsRefusedAndThePasswordNeverCrossesTheWire() {
        val (_, port) = server()
        val socket = track(Socket(InetAddress.getLoopbackAddress(), port))
        socket.soTimeout = 3_000
        val out = socket.getOutputStream()
        val url = "rtsp://127.0.0.1:$port/live"
        out.write("OPTIONS $url RTSP/1.0\r\nCSeq: 1\r\n\r\nDESCRIBE $url RTSP/1.0\r\nCSeq: 2\r\n\r\n".toByteArray())
        out.flush()
        Thread.sleep(400)
        val answers = String(socket.getInputStream().readNBytes(socket.getInputStream().available()))
        assertTrue(answers, answers.contains("RTSP/1.0 200 OK") && answers.contains("RTSP/1.0 401 Unauthorized"))
        assertTrue(answers.contains("WWW-Authenticate: Digest"))
        assertFalse("the password must never be sent", answers.contains(password))

        val (_, openPort) = server(open = true)
        val udp = track(Socket(InetAddress.getLoopbackAddress(), openPort))
        udp.getOutputStream().apply {
            write("SETUP rtsp://127.0.0.1:$openPort/live/track1 RTSP/1.0\r\nCSeq: 1\r\nTransport: RTP/AVP;unicast;client_port=5000-5001\r\n\r\n".toByteArray())
            flush()
        }
        Thread.sleep(300)
        assertTrue(String(udp.getInputStream().readNBytes(udp.getInputStream().available())).startsWith("RTSP/1.0 461"))
    }

    @Test
    fun beforeTheEncoderKnowsItsFormatDescribeSaysTryLater() {
        val server = track(CamRtspServer(CamAccess(password, open = true), port = 0, bind = InetAddress.getLoopbackAddress()))
        val port = server.start()
        val socket = track(Socket(InetAddress.getLoopbackAddress(), port))
        socket.getOutputStream().apply {
            write("DESCRIBE rtsp://127.0.0.1:$port/live RTSP/1.0\r\nCSeq: 1\r\n\r\n".toByteArray())
            flush()
        }
        Thread.sleep(300)
        assertTrue(String(socket.getInputStream().readNBytes(socket.getInputStream().available())).startsWith("RTSP/1.0 503"))
    }
}
