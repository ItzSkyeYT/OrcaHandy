package dev.skye.orcahandy.core.camera

import dev.skye.orcahandy.core.lan.camera.AccessUnit
import dev.skye.orcahandy.core.lan.camera.CameraException
import dev.skye.orcahandy.core.lan.camera.CameraListener
import dev.skye.orcahandy.core.lan.camera.CameraState
import dev.skye.orcahandy.core.lan.camera.FakeRtspsServer
import dev.skye.orcahandy.core.lan.camera.FakeRtspsServer.Companion.PPS
import dev.skye.orcahandy.core.lan.camera.FakeRtspsServer.Companion.SPS
import dev.skye.orcahandy.core.lan.camera.FakeRtspsServer.Companion.rtp
import dev.skye.orcahandy.core.lan.camera.RtspCameraClient
import dev.skye.orcahandy.core.lan.camera.TestPackets
import dev.skye.orcahandy.core.lan.camera.VideoFormat
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Custom RTSP and RTSPS cameras against the fake camera server (user "bblp" is just the fake's user name). */
class CustomRtspTest {
    private val closeables = mutableListOf<AutoCloseable>()

    @After
    fun cleanUp() {
        closeables.reversed().forEach { runCatching { it.close() } }
    }

    private class Recorder : CameraListener {
        val events = LinkedBlockingQueue<Any>()
        override fun onStateChanged(state: CameraState) = events.put(state)
        override fun onFormat(format: VideoFormat) = events.put(format)
        override fun onAccessUnit(unit: AccessUnit) = events.put(unit)
        override fun onError(error: CameraException) = events.put(error)

        inline fun <reified T> await(timeoutMs: Long = 5_000): T {
            val deadline = System.currentTimeMillis() + timeoutMs
            while (true) {
                val left = deadline - System.currentTimeMillis()
                if (left <= 0) throw AssertionError("no ${T::class.java.simpleName} within ${timeoutMs}ms")
                val event = events.poll(left, TimeUnit.MILLISECONDS) ?: continue
                if (event is T) return event
            }
        }
    }

    private val fast = RtspCameraClient.Settings(controlTimeoutMs = 3_000, dataTimeoutMs = 3_000, receiverReportIntervalMs = 100, keepAliveIntervalMs = 200, closeGraceMs = 500)

    private fun streamOnPlay(server: FakeRtspsServer) {
        val base = 90_000L * 1000
        server.onPlay = { s ->
            s.sendInterleaved(0, rtp(1000, base, false, TestPackets.stapA(SPS, PPS)))
            TestPackets.fuA(TestPackets.idr(), 3).forEachIndexed { i, piece -> s.sendInterleaved(0, rtp(1001 + i, base, i == 2, piece)) }
            Thread {
                var sequence = 1004
                var timestamp = base + 3000
                try {
                    while (true) {
                        Thread.sleep(40)
                        s.sendInterleaved(0, rtp(sequence++, timestamp, true, TestPackets.pSlice()))
                        timestamp += 3000
                    }
                } catch (gone: Exception) {
                    // The client closed.
                }
            }.apply { isDaemon = true }.start()
        }
    }

    private fun camera(url: String, user: String = "bblp", password: String = "camerapw1", trust: Boolean = false) =
        CustomCamera("c", "Door", CameraKind.RTSP, url, username = user, password = password, trustSelfSigned = trust)

    @Test
    fun playsAPlainRtspCameraWithDigestSignIn() {
        val server = FakeRtspsServer(password = "camerapw1", tls = false).also { closeables += it }
        streamOnPlay(server)
        val recorder = Recorder()
        val client = CustomRtsp.client(camera("rtsp://127.0.0.1:${server.port}/streaming/live/1"), recorder, fast).also { closeables += it }
        client.start()
        assertEquals(CameraState.CONNECTING, recorder.await<CameraState>())
        assertEquals(CameraState.PLAYING, recorder.await<CameraState>())
        assertTrue(recorder.await<AccessUnit>().isKeyFrame)
        // The password never travels in the clear: it only answers the challenge.
        assertFalse(String(server.rawFromClient.toByteArray(), Charsets.ISO_8859_1).contains("camerapw1"))
    }

    @Test
    fun credentialsTypedInTheAddressWorkAndAreNotSentInTheRequestLine() {
        val server = FakeRtspsServer(password = "camerapw1", tls = false).also { closeables += it }
        streamOnPlay(server)
        val recorder = Recorder()
        val camera = CustomCamera("c", "Door", CameraKind.RTSP, "rtsp://bblp:camerapw1@127.0.0.1:${server.port}/streaming/live/1")
        CustomRtsp.client(camera, recorder, fast).also { closeables += it }.start()
        assertEquals(CameraState.PLAYING, recorder.await<CameraState>().let { recorder.await<CameraState>() })
        val sent = String(server.rawFromClient.toByteArray(), Charsets.ISO_8859_1)
        assertFalse(sent.contains("camerapw1"))
        assertFalse(sent.contains("bblp:camerapw1@"))
    }

    @Test
    fun aWrongPasswordIsReportedWithoutEchoingIt() {
        val server = FakeRtspsServer(password = "camerapw1", tls = false).also { closeables += it }
        val recorder = Recorder()
        CustomRtsp.client(camera("rtsp://127.0.0.1:${server.port}/s", password = "nope-nope"), recorder, fast).also { closeables += it }.start()
        val error = recorder.await<CameraException>()
        assertEquals(CameraException.Reason.WRONG_ACCESS_CODE, error.reason)
        assertFalse(error.message.orEmpty().contains("nope-nope"))
    }

    @Test
    fun rtspsWithTheCamerasOwnCertificateNeedsTheUsersTrust() {
        val server = FakeRtspsServer(password = "camerapw1", tls = true).also { closeables += it }
        streamOnPlay(server)

        val refused = Recorder()
        CustomRtsp.client(camera("rtsps://127.0.0.1:${server.port}/s"), refused, fast).also { closeables += it }.start()
        assertEquals(CameraException.Reason.PROTOCOL, refused.await<CameraException>().reason)

        val trusted = Recorder()
        CustomRtsp.client(camera("rtsps://127.0.0.1:${server.port}/s", trust = true), trusted, fast).also { closeables += it }.start()
        assertEquals(CameraState.CONNECTING, trusted.await<CameraState>())
        assertEquals(CameraState.PLAYING, trusted.await<CameraState>())
        assertTrue(trusted.await<AccessUnit>().isKeyFrame)
    }

    @Test(expected = IllegalArgumentException::class)
    fun anAddressThatIsNotRtspIsRefused() {
        CustomRtsp.client(camera("http://127.0.0.1/s"), Recorder())
    }

    @Test
    fun theClientDoesNotPrintTheAddress() {
        val client = CustomRtsp.client(camera("rtsp://127.0.0.1:1/token-abc"), Recorder())
        assertFalse(client.toString().contains("token-abc"))
    }
}
