package dev.skye.orcahandy.core.lan.camera

import dev.skye.orcahandy.core.lan.LanPrinterConfig
import dev.skye.orcahandy.core.lan.PrinterTls
import dev.skye.orcahandy.core.lan.camera.FakeRtspsServer.Companion.PPS
import dev.skye.orcahandy.core.lan.camera.FakeRtspsServer.Companion.SPS
import dev.skye.orcahandy.core.lan.camera.FakeRtspsServer.Companion.SSRC
import dev.skye.orcahandy.core.lan.camera.FakeRtspsServer.Companion.bye
import dev.skye.orcahandy.core.lan.camera.FakeRtspsServer.Companion.interleaved
import dev.skye.orcahandy.core.lan.camera.FakeRtspsServer.Companion.rtp
import dev.skye.orcahandy.core.lan.camera.FakeRtspsServer.Companion.senderReport
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** RtspCameraClientTest's cases, run against the shared RtspClient over SocketConnection (OrcaHandy on iOS). */
class RtspClientTest {
    private val closeables = mutableListOf<AutoCloseable>()

    @After
    fun cleanUp() {
        closeables.reversed().forEach { runCatching { it.close() } }
    }

    private fun <T : AutoCloseable> track(value: T): T = value.also { closeables += it }

    private class Recorder : CameraListener {
        val events = LinkedBlockingQueue<Any>()
        val pauseRefusals = java.util.concurrent.atomic.AtomicInteger()

        override fun onPauseRefused() {
            pauseRefusals.incrementAndGet()
        }

        override fun onStateChanged(state: CameraState) = events.put(state)
        override fun onFormat(format: VideoFormat) = events.put(format)
        override fun onAccessUnit(unit: AccessUnit) = events.put(unit)
        override fun onError(error: CameraException) = events.put(error)

        /** The next event of type [T], skipping others; fails after [timeoutMs]. */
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

    private val fast = RtspClient.Settings(
        controlTimeoutMs = 3_000,
        dataTimeoutMs = 3_000,
        receiverReportIntervalMs = 100,
        keepAliveIntervalMs = 200,
        closeGraceMs = 500,
    )

    private fun client(
        server: FakeRtspsServer,
        recorder: CameraListener,
        password: String = "testcode1",
        pin: String? = null,
        settings: RtspClient.Settings = fast,
    ): RtspClient = track(
        RtspClient(
            url = "rtsps://127.0.0.1:${server.port}/streaming/live/1",
            username = "bblp",
            password = password,
            open = { dev.skye.orcahandy.core.net.SocketConnection(CameraSockets.printerTls("127.0.0.1", server.port, pin, TestCertificate.SERIAL, 5_000).open({}, {})) },
            listener = recorder,
            settings = settings,
        ),
    )

    /**
     * Streams a keyframe and a P frame, then P frames every 40 ms until the connection goes. Each
     * PLAY (a first one, or one after a pause) starts again at a keyframe, numbering on from the last
     * packet sent, as a real camera does.
     */
    private fun streamOnPlay(server: FakeRtspsServer) {
        val base = 90_000L * 1000
        val sequence = java.util.concurrent.atomic.AtomicInteger(1001)
        val timestamp = java.util.concurrent.atomic.AtomicLong(base)
        var streaming = false
        server.frameBeforePlayAnswer = interleaved(0, rtp(1000, base, false, TestPackets.stapA(SPS, PPS)))
        server.onPlay = { s ->
            val at = timestamp.getAndAdd(3000)
            TestPackets.fuA(TestPackets.idr(), 3).forEachIndexed { i, piece ->
                s.sendInterleaved(0, rtp(sequence.getAndIncrement(), at, i == 2, piece))
            }
            s.sendInterleaved(1, senderReport(0x0000ABCDL, 0x12340000L))
            s.sendInterleaved(0, rtp(sequence.getAndIncrement(), timestamp.getAndAdd(3000), true, TestPackets.pSlice()))
            if (!streaming) {
                streaming = true
                Thread {
                    try {
                        while (true) {
                            Thread.sleep(40)
                            s.sendInterleaved(0, rtp(sequence.getAndIncrement(), timestamp.getAndAdd(3000), true, TestPackets.pSlice()))
                        }
                    } catch (gone: Exception) {
                        // The client closed.
                    }
                }.apply { isDaemon = true }.start()
            }
        }
    }

    @Test
    fun authenticatesPlaysAndDeliversAccessUnits() {
        val server = track(FakeRtspsServer())
        streamOnPlay(server)
        val recorder = Recorder()
        val camera = client(server, recorder)
        camera.start()

        assertEquals(CameraState.CONNECTING, recorder.await<CameraState>())
        assertEquals(CameraState.PLAYING, recorder.await<CameraState>())
        val format = recorder.await<VideoFormat>()
        assertEquals(1920, format.width)
        assertEquals(1080, format.height)
        assertArrayEquals(SPS, format.sps)
        assertArrayEquals(PPS, format.pps)

        val key = recorder.await<AccessUnit>()
        assertTrue(key.isKeyFrame)
        assertEquals(0L, key.presentationTimeUs)
        assertArrayEquals(TestPackets.annexB(SPS, PPS, TestPackets.idr()), key.data)
        val next = recorder.await<AccessUnit>()
        assertFalse(next.isKeyFrame)
        assertEquals(33_333L, next.presentationTimeUs)
        assertArrayEquals(TestPackets.annexB(TestPackets.pSlice()), next.data)

        // OPTIONS needs no auth; DESCRIBE is challenged once, then everything carries Digest.
        val requests = drain(server, until = "PLAY")
        assertEquals(listOf("OPTIONS", "DESCRIBE", "DESCRIBE", "SETUP", "PLAY"), requests.map { it.method })
        assertNull(requests[0].header("Authorization"))
        assertNull(requests[1].header("Authorization"))
        assertTrue(requests[2].header("Authorization").orEmpty().startsWith("Digest username=\"bblp\""))
        assertEquals("rtsps://127.0.0.1:${server.port}/streaming/live/1/track1", requests[3].uri)
        assertEquals("RTP/AVP/TCP;unicast;interleaved=0-1", requests[3].header("Transport"))
        assertEquals("5E551077", requests[4].header("Session"))
        assertEquals("rtsps://127.0.0.1:${server.port}/streaming/live/1", requests[4].uri)
        assertEquals(1, server.authFailures.get())

        // Receiver reports on channel 1 echo the sender report and name the printer's source.
        val report = awaitRtcp(server) { RtpPacket.u32(it, 24) == 0xABCD1234L }
        assertEquals(RtpReceiverStats.PT_RR, report[1].toInt() and 0xFF)
        assertEquals(SSRC, RtpPacket.u32(report, 8))
        assertEquals(RtpReceiverStats.PT_SDES, report[33].toInt() and 0xFF)

        // A keep-alive goes out within the session, authenticated.
        val keepAlive = awaitRequest(server, "GET_PARAMETER")
        assertEquals("5E551077", keepAlive.header("Session"))
        assertNotNull(keepAlive.header("Authorization"))

        val started = System.nanoTime()
        camera.close()
        val closeMs = (System.nanoTime() - started) / 1_000_000
        assertTrue("close took ${closeMs}ms", closeMs < 2_000)
        val teardown = awaitRequest(server, "TEARDOWN")
        assertEquals("5E551077", teardown.header("Session"))
        assertNotNull(teardown.header("Authorization"))
        Thread.sleep(200)
        assertTrue(
            "no errors or end after close()",
            recorder.events.none { it is CameraException || it == CameraState.ENDED },
        )
    }

    @Test
    fun aPausedSessionStaysOpenWithItsKeepAliveAndPlaysAgain() {
        // #44: neighbour cameras wait paused (no bandwidth) and play again in an instant.
        val server = track(FakeRtspsServer())
        streamOnPlay(server)
        val recorder = Recorder()
        // A short data timeout: a pause longer than it must not count as a dead stream.
        val camera = client(server, recorder, settings = fast.copy(dataTimeoutMs = 1_000))
        camera.start()
        recorder.await<AccessUnit>()
        drain(server, until = "PLAY")

        camera.setPlaying(false)
        val pause = awaitRequest(server, "PAUSE")
        assertEquals("5E551077", pause.header("Session"))
        // Paused for longer than the data timeout: keep-alives go on, and no error comes.
        awaitRequest(server, "GET_PARAMETER")
        Thread.sleep(1_800)
        assertTrue("no error while paused", recorder.events.none { it is CameraException })

        camera.setPlaying(true)
        val play = awaitRequest(server, "PLAY")
        assertEquals("5E551077", play.header("Session"))
    }

    @Test
    fun aRunningSessionPassesToANewViewerWithItsFormatFirst() {
        // A printer's TLS handshake costs half a second, so a connection a viewer lets go
        // is kept (paused) and handed to the next viewer of that camera, who must hear the format first.
        val server = track(FakeRtspsServer())
        streamOnPlay(server)
        val first = Recorder()
        val lines = java.util.concurrent.CopyOnWriteArrayList<String>()
        val camera = client(server, object : CameraListener by first {
            override fun onLog(line: String) {
                lines += line
            }
        })
        camera.start()
        first.await<AccessUnit>()
        assertTrue(camera.isStreaming)
        assertTrue(camera.canPause)
        camera.setPlaying(false)
        awaitRequest(server, "PAUSE")

        val second = Recorder()
        camera.handOver(object : CameraListener by second {
            override fun onLog(line: String) {
                lines += line
            }
        })
        camera.setPlaying(true)
        awaitRequest(server, "PLAY")
        // The format comes before any picture, then the pictures follow, all to the new viewer.
        val event = second.events.poll(5, TimeUnit.SECONDS)
        assertTrue("first event is the format, was $event", event is VideoFormat)
        second.await<AccessUnit>()
        assertTrue(camera.isStreaming)
        assertTrue(lines.any { it.contains("handed over to a new viewer") })
        // The log names every step, and never the access code.
        assertTrue(lines.any { it.contains("TLS ready in") })
        assertTrue(lines.any { it.contains("DESCRIBE -> 200") })
        assertTrue(lines.none { it.contains("testcode1") })
    }

    @Test
    fun aCameraThatRefusesToPauseKeepsStreaming() {
        val server = track(FakeRtspsServer())
        streamOnPlay(server)
        server.override = { request ->
            if (request.method == "PAUSE") "RTSP/1.0 405 Method Not Allowed\r\nCSeq: ${request.header("CSeq")}\r\n\r\n" else null
        }
        val recorder = Recorder()
        val camera = client(server, recorder)
        camera.start()
        recorder.await<AccessUnit>()
        camera.setPlaying(false)
        awaitRequest(server, "PAUSE")
        // It goes on delivering pictures and asks only once.
        recorder.events.clear()
        recorder.await<AccessUnit>(timeoutMs = 3_000)
        Thread.sleep(500)
        assertTrue(server.requests.none { it.method == "PAUSE" })
        assertTrue(recorder.events.none { it is CameraException })
        assertEquals(1, recorder.pauseRefusals.get())
    }

    @Test
    fun wrongAccessCodeIsReportedWithoutLeakingIt() {
        val server = track(FakeRtspsServer())
        val recorder = Recorder()
        client(server, recorder, password = "wrongcode9").start()

        val error = recorder.await<CameraException>()
        assertEquals(CameraException.Reason.WRONG_ACCESS_CODE, error.reason)
        assertEquals("Wrong access code.", error.message)
        assertFalse(error.isRetryable)
        assertEquals(CameraState.ENDED, recorder.await<CameraState>())
        val sent = synchronized(server.rawFromClient) { server.rawFromClient.toString(Charsets.ISO_8859_1.name()) }
        assertFalse("the access code must never travel in the clear", sent.contains("wrongcode9"))
        assertFalse(generateSequence<Throwable>(error) { it.cause }.any { it.message.orEmpty().contains("wrongcode9") })
        assertEquals(2, server.authFailures.get())
    }

    @Test
    fun aChangedCertificateIsRefusedBeforeAnyRequest() {
        val server = track(FakeRtspsServer())
        val recorder = Recorder()
        client(server, recorder, pin = "0".repeat(64)).start()

        val error = recorder.await<CameraException>()
        assertEquals(CameraException.Reason.PRINTER_IDENTITY, error.reason)
        assertTrue(error.message.orEmpty(), error.message.orEmpty().startsWith(PrinterTls.IDENTITY_CHANGED))
        Thread.sleep(100)
        assertTrue("no RTSP request may reach an unverified printer", server.requests.isEmpty())
    }

    @Test
    fun aPrinterThatNeverAnswersTimesOut() {
        val server = track(FakeRtspsServer())
        server.silent = true
        val recorder = Recorder()
        client(server, recorder, settings = fast.copy(controlTimeoutMs = 600)).start()

        val error = recorder.await<CameraException>(timeoutMs = 4_000)
        assertEquals(CameraException.Reason.TIMEOUT, error.reason)
    }

    @Test
    fun closeDuringAHangingHandshakeReturnsPromptlyAndQuietly() {
        val server = track(FakeRtspsServer())
        server.silent = true
        val recorder = Recorder()
        val camera = client(server, recorder, settings = fast.copy(controlTimeoutMs = 30_000))
        camera.start()
        assertTrue(server.accepted.await(5, TimeUnit.SECONDS))
        Thread.sleep(100)

        val started = System.nanoTime()
        camera.close()
        val closeMs = (System.nanoTime() - started) / 1_000_000
        assertTrue("close took ${closeMs}ms", closeMs < 1_500)
        Thread.sleep(300)
        assertTrue(recorder.events.none { it is CameraException || it == CameraState.ENDED })
    }

    @Test
    fun closeIsBoundedWhenTheTeardownIsNeverAnswered() {
        val server = track(FakeRtspsServer())
        streamOnPlay(server)
        server.ignoreTeardown = true
        val recorder = Recorder()
        val camera = client(server, recorder)
        camera.start()
        recorder.await<AccessUnit>()

        val started = System.nanoTime()
        camera.close()
        val closeMs = (System.nanoTime() - started) / 1_000_000
        assertTrue("close took ${closeMs}ms", closeMs < 2_000)
        assertEquals("TEARDOWN", awaitRequest(server, "TEARDOWN").method)
    }

    /** The reading side sees the goodbye at once while pictures stream in: it mustn't hang up before it is said. */
    @Test
    fun theGoodbyeIsAlwaysSaid() {
        repeat(25) { round ->
            val server = track(FakeRtspsServer())
            streamOnPlay(server)
            val recorder = Recorder()
            val camera = client(server, recorder)
            camera.start()
            recorder.await<AccessUnit>()
            camera.close()
            assertEquals("round $round", "TEARDOWN", awaitRequest(server, "TEARDOWN").method)
        }
    }

    @Test
    fun aByeFromThePrinterEndsTheStream() {
        val server = track(FakeRtspsServer())
        server.onPlay = { s ->
            s.sendInterleaved(0, rtp(1, 0, true, TestPackets.stapA(SPS, PPS, TestPackets.idr(100))))
            s.sendInterleaved(1, bye())
        }
        val recorder = Recorder()
        client(server, recorder).start()

        assertTrue(recorder.await<AccessUnit>().isKeyFrame)
        val error = recorder.await<CameraException>()
        assertEquals(CameraException.Reason.STREAM_ENDED, error.reason)
        assertEquals("The printer ended the camera stream.", error.message)
        assertEquals(CameraState.ENDED, recorder.await<CameraState>())
    }

    @Test
    fun anOversizedAnswerIsRejected() {
        val server = track(FakeRtspsServer())
        server.override = { request ->
            if (request.method == "DESCRIBE") {
                "RTSP/1.0 200 OK\r\nCSeq: ${request.header("CSeq")}\r\nContent-Length: 100000000\r\n\r\n"
            } else {
                null
            }
        }
        val recorder = Recorder()
        client(server, recorder).start()

        assertEquals(CameraException.Reason.PROTOCOL, recorder.await<CameraException>().reason)
    }

    @Test
    fun anEndlessHeaderLineIsRejected() {
        val server = track(FakeRtspsServer())
        server.override = { request ->
            if (request.method == "OPTIONS") "RTSP/1.0 200 OK\r\nX-Junk: " + "a".repeat(20_000) + "\r\n\r\n" else null
        }
        val recorder = Recorder()
        client(server, recorder).start()

        assertEquals(CameraException.Reason.PROTOCOL, recorder.await<CameraException>().reason)
    }

    @Test
    fun anUnsupportedChallengeIsAProtocolError() {
        val server = track(FakeRtspsServer())
        server.override = { request ->
            if (request.method == "DESCRIBE") {
                "RTSP/1.0 401 Unauthorized\r\nCSeq: ${request.header("CSeq")}\r\nWWW-Authenticate: NTLM\r\n\r\n"
            } else {
                null
            }
        }
        val recorder = Recorder()
        client(server, recorder).start()

        val error = recorder.await<CameraException>()
        assertEquals(CameraException.Reason.PROTOCOL, error.reason)
        assertEquals("The printer’s camera asks for a sign-in this app does not support.", error.message)
    }

    @Test
    fun aClosedCameraPortSuggestsTurningOnLanLiveView() {
        val unused = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
        val port = unused.localPort
        unused.close()
        val recorder = Recorder()
        track(
            RtspClient(
                url = "rtsps://127.0.0.1:$port/streaming/live/1",
                username = "bblp",
                password = "testcode1",
                open = { dev.skye.orcahandy.core.net.SocketConnection(CameraSockets.printerTls("127.0.0.1", port, null, TestCertificate.SERIAL, 2_000).open({}, {})) },
                listener = recorder,
                settings = fast,
            ),
        ).start()

        val error = recorder.await<CameraException>()
        assertEquals(CameraException.Reason.REFUSED, error.reason)
        assertTrue(error.message.orEmpty(), error.message.orEmpty().contains("LAN Only Liveview"))
    }

    @Test
    fun printerUrlsUseTheCameraPortAndPath() {
        assertEquals("rtsps://192.0.2.10:322/streaming/live/1", RtspClient.urlFor("192.0.2.10"))
        assertEquals("rtsps://[2001:db8::10]:322/streaming/live/1", RtspClient.urlFor("2001:db8::10"))
        for (bad in listOf("", "a b", "user@192.0.2.10", "192.0.2.10/x", "host\r\nX: y")) {
            try {
                RtspClient.urlFor(bad)
                fail("accepted a bad host")
            } catch (expected: IllegalArgumentException) {
                // Refused.
            }
        }
        val config = LanPrinterConfig("id", "P2S", "192.0.2.10", TestCertificate.SERIAL, "testcode1")
        val camera = RtspClient.forPrinter(config, object : CameraListener {}, { error("not opened in this test") })
        assertFalse(camera.toString().contains("testcode1"))
        camera.close()
    }

    private fun drain(server: FakeRtspsServer, until: String): List<FakeRtspsServer.Request> {
        val seen = ArrayList<FakeRtspsServer.Request>()
        while (true) {
            val request = server.requests.poll(5, TimeUnit.SECONDS) ?: throw AssertionError("no $until request")
            seen += request
            if (request.method == until) return seen
        }
    }

    private fun awaitRequest(server: FakeRtspsServer, method: String): FakeRtspsServer.Request {
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline) {
            val request = server.requests.poll(100, TimeUnit.MILLISECONDS) ?: continue
            if (request.method == method) return request
        }
        throw AssertionError("no $method request")
    }

    private fun awaitRtcp(server: FakeRtspsServer, match: (ByteArray) -> Boolean): ByteArray {
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline) {
            val packet = server.clientRtcp.poll(100, TimeUnit.MILLISECONDS) ?: continue
            if (packet.size >= 32 && match(packet)) return packet
        }
        throw AssertionError("no matching receiver report")
    }
}
