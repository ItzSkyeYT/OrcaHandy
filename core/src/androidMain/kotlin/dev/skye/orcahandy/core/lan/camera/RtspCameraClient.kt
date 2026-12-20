package dev.skye.orcahandy.core.lan.camera

import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.core.lan.LanPrinterConfig
import dev.skye.orcahandy.core.lan.PrinterTls
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.SecureRandom
import java.util.ArrayDeque
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket

/**
 * Opens the camera's connection. Implementations pass the raw TCP socket to
 * [onSocket] as soon as it exists, before connecting, so that
 * [RtspCameraClient.close] can abort a connect or handshake that hangs, and
 * call [onTcpConnected] once the TCP connection is up (before any TLS
 * handshake), for the camera log.
 */
fun interface CameraSocketFactory {
    fun open(onSocket: (Socket) -> Unit, onTcpConnected: () -> Unit): Socket
}

/** Socket factories for printer cameras. */
object CameraSockets {
    /** Printers answer TLS 1.2 only (see [PrinterTls]). */
    private const val PROTOCOL = "TLSv1.2"

    /**
     * TLS to [host]:[port] with the same checks as the printer's MQTT
     * connection: the certificate must name [expectedSerial] and, once
     * pinned, match [pinnedSha256].
     */
    fun printerTls(
        host: String,
        port: Int,
        pinnedSha256: String?,
        expectedSerial: String?,
        timeoutMs: Int,
        /** The TCP connect alone: a printer on the local network answers in milliseconds or not at all. */
        connectTimeoutMs: Int = timeoutMs,
    ): CameraSocketFactory =
        CameraSocketFactory { onSocket, onTcpConnected ->
            val context = PrinterTls.context(pinnedSha256, expectedSerial)
            val plain = Socket()
            onSocket(plain)
            try {
                plain.connect(InetSocketAddress(host, port), connectTimeoutMs)
                onTcpConnected()
                plain.soTimeout = timeoutMs
                plain.tcpNoDelay = true
                val tls = context.socketFactory.createSocket(plain, host, port, true) as SSLSocket
                tls.enabledProtocols = arrayOf(PROTOCOL)
                tls.startHandshake()
                tls
            } catch (error: Exception) {
                try {
                    plain.close()
                } catch (ignored: IOException) {
                    // Already failing.
                }
                throw error
            }
        }
}

/**
 * RTSP over TLS ("RTSPS") client for a printer's live camera: H.264 over
 * RTP/AVP/TCP, interleaved on the RTSP connection (RFC 2326 section 10.12).
 *
 * The session runs on one reader thread started by [start]: OPTIONS,
 * DESCRIBE (answering the printer's Digest challenge), SETUP, PLAY, then
 * interleaved frames until [close] or a failure. While playing it sends RTCP
 * receiver reports (the printer's live555 RTP sink expects them) and an RTSP
 * keep-alive well inside the session timeout. Events go to [listener] on that
 * thread.
 *
 * Every read has a deadline, every buffer has a cap, and [close] returns
 * within about [Settings.closeGraceMs] twice over even if the printer stops
 * reading: it sends TEARDOWN when it can, then closes the TCP socket under the
 * TLS layer, which aborts anything still blocked.
 *
 * The password is only used to answer challenges. It never appears in an
 * exception, a log line, or [toString].
 */
class RtspCameraClient(
    private val url: String,
    private val username: String,
    password: String,
    private val sockets: CameraSocketFactory,
    listener: CameraListener,
    private val settings: Settings = Settings(),
) : Closeable {
    data class Settings(
        /**
         * The TLS handshake, and each RTSP answer during setup. A printer's whole setup takes under
         * a second (its TLS handshake about half of it), so a step this slow has hung.
         */
        val controlTimeoutMs: Int = 6_000,
        /** The TCP connect alone: on the local network it takes milliseconds, or never happens. */
        val connectTimeoutMs: Int = 4_000,
        /** Longest silence (and longest time without video) once playing. A printer sends 30 pictures a second. */
        val dataTimeoutMs: Int = 5_000,
        /** RTCP receiver report interval. live555 treats a receiver that never reports as gone. */
        val receiverReportIntervalMs: Long = 2_000,
        /** RTSP keep-alive interval; null derives it from the session timeout (half of it, between 5 and 30 s). */
        val keepAliveIntervalMs: Long? = null,
        val maxAccessUnitBytes: Int = H264Depacketizer.DEFAULT_MAX_ACCESS_UNIT_BYTES,
        /** Frames the printer may send before its PLAY answer (live555 can), kept until PLAY is confirmed. */
        val maxEarlyFrames: Int = 256,
        /** How long close() waits for TEARDOWN to be written and answered, and for the reader to stop. */
        val closeGraceMs: Long = 1_000,
        val userAgent: String = "OrcaHandy",
        /** False closes by dropping the connection without a TEARDOWN (for testing how a camera takes each). */
        val sendTeardown: Boolean = true,
        /**
         * Playing but no video for this long: PAUSE and PLAY again. A Bambu printer stops sending to
         * every viewer when any one leaves (seen on a P2S), and playing again brings it back
         * without a new connection. 0 turns it off.
         */
        val reviveAfterMs: Long = 800,
    )

    /** Who hears the session's events; [handOver] passes a running session to a new one. */
    @Volatile private var listener: CameraListener = listener

    /** The session's thread has ended (failed, ended or closed). */
    @Volatile var isFinished = false
        private set

    /** The stream plays (or is paused) after a successful setup. */
    @Volatile var isStreaming = false
        private set

    /** The camera refused PAUSE once: it cannot be kept open unseen without streaming on. */
    val canPause: Boolean get() = !pauseRefused

    /**
     * A listener given by [handOver], taken over by the session's own thread at its next turn, so
     * the format reaches it before any picture does.
     */
    @Volatile private var nextListener: CameraListener? = null

    // Keyframe requests (see sendKeyFrameRequest).
    @Volatile private var keyFrameWanted: String? = null
    private var lastKeyFrameRequest = 0L
    private var keyFrameAskedAt = 0L
    private var firSequence = 0
    private var lastRevive = 0L

    private val authenticator = RtspAuthenticator(username, password)
    private val closed = AtomicBoolean(false)
    private val started = AtomicBoolean(false)
    private val cseq = AtomicInteger(0)
    private val writeLock = ReentrantLock()
    private val random = SecureRandom()
    private val ourSsrc = random.nextInt().toLong() and 0xFFFFFFFFL

    @Volatile private var rawSocket: Socket? = null
    @Volatile private var socket: Socket? = null
    @Volatile private var output: OutputStream? = null
    @Volatile private var reader: Thread? = null
    @Volatile private var session: RtspSession? = null
    @Volatile private var aggregateUrl: String = url
    @Volatile private var teardownCseq = -1
    @Volatile private var goodbyeFinished = false
    private val teardownAnswered = CountDownLatch(1)

    // Reader-thread state.
    private lateinit var input: RtspReader
    private var track: SdpVideoTrack? = null
    private var depacketizer: H264Depacketizer? = null
    private var stats: RtpReceiverStats? = null
    private var rtpChannel = 0
    private var rtcpChannel = 1
    private var playing = false
    private val earlyFrames = ArrayDeque<ByteArray>()
    private var earlyBytes = 0
    private val frame = ByteArray(MAX_INTERLEAVED_FRAME)
    private var keepAliveMethod = "GET_PARAMETER"

    /** Asked for from any thread: false pauses the stream (RTSP PAUSE), true plays it again. */
    @Volatile private var wantPlaying = true

    // The camera log (see CameraListener.onLog).
    @Volatile private var startedNanos = System.nanoTime()

    /** What the session is doing now, for the log line of a failure ("TCP connect", "DESCRIBE", "streaming"). */
    @Volatile private var step = "starting"
    private val meter = SessionMeter()
    private var keepAliveSentNanos = 0L
    private var pauseSentNanos = 0L

    // Reader-thread state for pausing.
    private var paused = false
    private var pauseCseq = -1
    @Volatile private var pauseRefused = false
    private var keepAliveCseq = -1
    private var keepAliveRetried = false

    /** Starts the session on its own thread. Call once. */
    fun start() {
        check(started.compareAndSet(false, true)) { "already started" }
        startedNanos = System.nanoTime()
        reader = Thread({ run() }, "rtsp-camera").apply {
            isDaemon = true
            start()
        }
    }

    /**
     * Ends the session: TEARDOWN if one is open, then the connection closes.
     * Safe from any thread, more than once, and from inside a listener call.
     * Bounded: returns within about twice [Settings.closeGraceMs].
     */
    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        log("closing (was: $step)")
        val goodbye = Thread({ sayGoodbye() }, "rtsp-camera-close").apply { isDaemon = true }
        goodbye.start()
        goodbye.join(settings.closeGraceMs)
        abort()
        val thread = reader
        if (thread != null && thread !== Thread.currentThread()) thread.join(settings.closeGraceMs)
    }

    override fun toString(): String = "RtspCameraClient(closed=${closed.get()})"

    /**
     * Pauses (false) or plays again (true), for a camera kept ready but not shown: paused, the
     * session costs no bandwidth and stays open with its keep-alive; played again, the camera
     * sends a keyframe at once (0.04 s from OrcaHandy Cam on a phone). A camera that refuses PAUSE just keeps
     * streaming, and the listener hears of it once ([CameraListener.onPauseRefused]). Safe from any thread.
     */
    fun setPlaying(playing: Boolean) {
        wantPlaying = playing
    }

    /**
     * Passes this running session to [next] (a new viewer of the same camera): it hears every
     * event from now on, starting with the video format, so it can decode the next keyframe.
     * Keeps the session's play or pause state; call [setPlaying] for that. Safe from any thread.
     */
    fun handOver(next: CameraListener) {
        nextListener = next
    }


    /** Session thread: a listener given by [handOver] takes over, hearing the format first. */
    private fun takeOverListener(announce: Boolean) {
        val next = nextListener ?: return
        nextListener = null
        listener = next
        log("handed over to a new viewer")
        if (announce) depacketizer?.announceFormatAgain()
    }

    /** One line for the camera log, with the time since [start]. */
    private fun log(text: String) {
        val ms = (System.nanoTime() - startedNanos) / 1_000_000
        try {
            listener.onLog("+$ms ms $text")
        } catch (ignored: RuntimeException) {
            // The log must never break the stream.
        }
    }

    private fun msSince(nanos: Long) = (System.nanoTime() - nanos) / 1_000_000

    private fun run() {
        var failure: CameraException? = null
        try {
            emitState(CameraState.CONNECTING)
            log("connecting to ${logAddress(url)} (timeouts: ${settings.controlTimeoutMs} ms per step, ${settings.dataTimeoutMs} ms without video)")
            connect()
            handshake()
            step = "streaming"
            isStreaming = true
            stream()
        } catch (error: Throwable) {
            // A viewer waiting to take over hears the failure too.
            takeOverListener(announce = false)
            if (!closed.get()) {
                failure = describe(error)
                log("FAILED during $step: ${causes(error)} -> shown as \"${failure.message}\" (${failure.reason})")
                meter.summary(System.nanoTime(), final = true)?.let(::log)
            } else {
                log("closed during $step")
            }
        } finally {
            isStreaming = false
            isFinished = true
            abort()
            teardownAnswered.countDown()
        }
        if (!closed.get()) {
            listener.onError(failure ?: CameraException("The camera stream stopped.", CameraException.Reason.STREAM_ENDED))
            if (!closed.get()) listener.onStateChanged(CameraState.ENDED)
        }
    }

    private fun connect() {
        step = "TCP connect"
        val began = System.nanoTime()
        var tcpAt = 0L
        val s = sockets.open({ raw ->
            rawSocket = raw
            if (closed.get()) raw.close()
        }, {
            tcpAt = System.nanoTime()
            log("TCP connected in ${msSince(began)} ms")
            if (url.startsWith("rtsps", ignoreCase = true)) step = "TLS handshake"
        })
        socket = s
        if (s is SSLSocket) {
            val tls = s.session
            log("TLS ready in ${if (tcpAt != 0L) msSince(tcpAt) else msSince(began)} ms (${tls.protocol}, ${tls.cipherSuite})")
        }
        if (closed.get()) throw IOException("closed")
        s.soTimeout = settings.controlTimeoutMs
        input = RtspReader(BufferedInputStream(s.getInputStream(), 64 * 1024))
        output = BufferedOutputStream(s.getOutputStream(), 8 * 1024)
    }

    private fun handshake() {
        val options = exchange("OPTIONS", url)
        val methods = options.header("Public").orEmpty()
        if (methods.isNotEmpty() && !methods.contains("GET_PARAMETER", ignoreCase = true)) keepAliveMethod = "OPTIONS"

        val describe = exchange("DESCRIBE", url, listOf("Accept" to "application/sdp"))
        val description = try {
            Sdp.parse(String(describe.body, Charsets.UTF_8))
        } catch (malformed: IllegalArgumentException) {
            throw CameraException("The printer described its camera in a way this app cannot read.", CameraException.Reason.PROTOCOL)
        }
        val video = description.video
            ?: throw CameraException("The printer’s camera offers no H.264 video.", CameraException.Reason.NOT_AVAILABLE)
        if (video.packetizationMode > 1) {
            throw CameraException("The printer’s camera video format isn't supported.", CameraException.Reason.NOT_AVAILABLE)
        }
        track = video
        log(
            "video: H.264, payload ${video.payloadType}, clock ${video.clockRate} Hz, packetization ${video.packetizationMode}, " +
                "profile ${video.profileLevelId ?: "not given"}, frame rate ${video.frameRate ?: "not given"}, " +
                "parameter sets ${if (video.sps != null && video.pps != null) "in the description" else "not given (waiting for them in the stream)"}",
        )
        val base = safeUrl(describe.header("Content-Base") ?: describe.header("Content-Location")) ?: url
        val setupUrl = safeUrl(Sdp.resolveControl(base, video.control))
            ?: throw CameraException("The printer described its camera in a way this app cannot read.", CameraException.Reason.PROTOCOL)
        // Aggregate requests (PLAY, keep-alive, TEARDOWN) go to the session's control URL when it names one,
        // otherwise to the URL this client was given, as the printer firmware has been seen to accept.
        aggregateUrl = description.sessionControl?.takeIf { it.isNotEmpty() && it != "*" }
            ?.let { safeUrl(Sdp.resolveControl(base, it)) } ?: url

        val setup = exchange("SETUP", setupUrl, listOf("Transport" to "RTP/AVP/TCP;unicast;interleaved=0-1"))
        val sessionHeader = setup.header("Session")
            ?: throw CameraException("The printer did not open a camera session.", CameraException.Reason.PROTOCOL)
        session = RtspSession.parse(sessionHeader)
        val transport = setup.header("Transport")
        if (transport != null && !transport.contains("TCP", ignoreCase = true)) {
            throw CameraException("The printer would not stream the camera over this connection.", CameraException.Reason.NOT_AVAILABLE)
        }
        val (rtp, rtcp) = interleavedChannels(transport)
        rtpChannel = rtp
        rtcpChannel = rtcp
        log(
            "session open: timeout ${session?.timeoutSeconds} s, keep-alive $keepAliveMethod every ${keepAliveIntervalMs()} ms, " +
                "channels $rtp-$rtcp, transport ${transport ?: "not stated"}",
        )

        stats = RtpReceiverStats(video.clockRate)
        depacketizer = H264Depacketizer(
            output = object : H264Depacketizer.Output {
                override fun onFormat(format: VideoFormat) {
                    log("format: ${format.width ?: "?"}x${format.height ?: "?"}, ${format.frameRate?.let { "%.1f fps".format(it) } ?: "frame rate not stated"}, SPS ${format.sps.size} bytes, PPS ${format.pps.size} bytes")
                    if (!closed.get()) listener.onFormat(format)
                }

                override fun onAccessUnit(unit: AccessUnit) {
                    val now = System.nanoTime()
                    if (unit.isKeyFrame && keyFrameAskedAt != 0L) {
                        log("keyframe ${(now - keyFrameAskedAt) / 1_000_000} ms after asking for one")
                        keyFrameAskedAt = 0L
                    }
                    meter.picture(unit, now)?.let(::log)
                    if (!closed.get()) listener.onAccessUnit(unit)
                }
            },
            clockRate = video.clockRate,
            initialSps = video.sps,
            initialPps = video.pps,
            maxAccessUnitBytes = settings.maxAccessUnitBytes,
        )

        exchange("PLAY", aggregateUrl, listOf("Range" to "npt=0.000-"))
        playing = true
        if (closed.get()) return
        log("playing; ${earlyFrames.size} packets (${earlyBytes} bytes) came before PLAY's answer, handed on now")
        meter.begin(System.nanoTime())
        emitState(CameraState.PLAYING)
        depacketizer?.announceFormat()
        while (earlyFrames.isNotEmpty()) {
            val early = earlyFrames.removeFirst()
            handleFrame(early[0].toInt() and 0xFF, early, 1, early.size - 1)
        }
    }

    private fun stream() {
        // Short reads so a paused session (no data at all) still sends its keep-alive on time.
        socket?.soTimeout = minOf(settings.dataTimeoutMs, POLL_MS)
        val dataTimeoutNanos = settings.dataTimeoutMs * 1_000_000L
        val reportEvery = settings.receiverReportIntervalMs * 1_000_000L
        val keepAliveEvery = keepAliveIntervalMs() * 1_000_000L
        var lastVideo = System.nanoTime()
        var nextReport = lastVideo + reportEvery
        var nextKeepAlive = lastVideo + keepAliveEvery
        // After close() the loop keeps reading until TEARDOWN is answered (or close() gives up and aborts).
        while (!closed.get() || !goodbyeFinished) {
            takeOverListener(announce = true)
            val first = try {
                input.readByte()
            } catch (tick: java.net.SocketTimeoutException) {
                IDLE
            }
            val now = System.nanoTime()
            if (first == IDLE) {
                if (!paused) meter.quiet(now)?.let(::log)
            } else {
                meter.data(now)?.let(::log)
            }
            when {
                first == IDLE -> Unit // Nothing this tick (paused, or a quiet moment).
                first < 0 -> throw EOFException("the camera closed the connection")
                first == '$'.code -> {
                    if (readFrame(now + dataTimeoutNanos)) lastVideo = System.nanoTime()
                }
                first == '\r'.code || first == '\n'.code -> Unit // Stray line breaks between messages.
                first in 'A'.code..'Z'.code -> handleMessage(input.readMessage(first, now + dataTimeoutNanos))
                else -> throw RtspProtocolException("lost framing")
            }
            if (closed.get()) continue // Only waiting for the TEARDOWN answer now.
            val after = System.nanoTime()
            if (!pauseRefused && wantPlaying == paused) {
                val id = session?.id
                if (id != null) {
                    if (wantPlaying) {
                        // Resume: video should flow again, so the timeout starts over.
                        send("PLAY", aggregateUrl, listOf("Session" to id))
                        log("PLAY again (shown)")
                        // The camera encoded on while paused: pictures resume at a keyframe, never smeared.
                        depacketizer?.waitForKeyFrame()
                        meter.begin(after)
                        paused = false
                        lastVideo = after
                        keyFrameWanted = "playing again after a pause"
                    } else {
                        pauseCseq = send("PAUSE", aggregateUrl, listOf("Session" to id))
                        pauseSentNanos = after
                        log("PAUSE sent (kept ready off screen)")
                        paused = true
                    }
                }
            }
            if (!paused && settings.reviveAfterMs > 0 && after - lastVideo > settings.reviveAfterMs * 1_000_000L &&
                after - lastRevive > REVIVE_EVERY_NANOS && pauseCseq < 0
            ) {
                session?.id?.let { id ->
                    lastRevive = after
                    log(
                        "no video for ${(after - lastVideo) / 1_000_000} ms while playing (the printer stops every stream " +
                            "when another viewer leaves): PAUSE and PLAY again",
                    )
                    send("PAUSE", aggregateUrl, listOf("Session" to id))
                    send("PLAY", aggregateUrl, listOf("Session" to id))
                    // The printer encoded on while it sent nothing: the last clean picture stays until a keyframe.
                    depacketizer?.waitForKeyFrame()
                    keyFrameWanted = "the stream was revived"
                    meter.begin(after)
                }
            }
            if (!paused && after - lastVideo > dataTimeoutNanos) {
                log("no video for ${(after - lastVideo) / 1_000_000} ms (limit ${settings.dataTimeoutMs} ms)")
                throw CameraException("The camera stopped sending video.", CameraException.Reason.TIMEOUT)
            }
            if (!paused) meter.summary(after)?.let(::log)
            keyFrameWanted?.let { why ->
                if (!paused) {
                    keyFrameWanted = null
                    sendKeyFrameRequest(after, why)
                }
            }
            if (!paused && after - nextReport >= 0) {
                sendReceiverReport(after)
                nextReport = after + reportEvery
            }
            if (after - nextKeepAlive >= 0) {
                sendKeepAlive()
                nextKeepAlive = after + keepAliveEvery
            }
        }
    }

    private fun keepAliveIntervalMs(): Long =
        settings.keepAliveIntervalMs ?: ((session?.timeoutSeconds ?: RtspSession.DEFAULT_TIMEOUT_SECONDS) * 1_000L / 2)
            .coerceIn(MIN_KEEP_ALIVE_MS, MAX_KEEP_ALIVE_MS)

    /** Reads one interleaved frame after its `$`. Returns true when it carried video RTP. */
    private fun readFrame(deadline: Long): Boolean {
        input.readFully(frame, 0, 3, deadline)
        val channel = frame[0].toInt() and 0xFF
        val length = RtpPacket.u16(frame, 1)
        input.readFully(frame, 0, length, deadline)
        if (!playing) {
            // live555 may send the first frames before its PLAY answer: keep a bounded amount for later.
            // Anything beyond it shows up as a sequence gap, which the depacketizer recovers from.
            if (earlyFrames.size < settings.maxEarlyFrames && earlyBytes + length <= settings.maxAccessUnitBytes) {
                earlyBytes += length
                earlyFrames.addLast(ByteArray(length + 1).also {
                    it[0] = channel.toByte()
                    System.arraycopy(frame, 0, it, 1, length)
                })
            }
            return false
        }
        return handleFrame(channel, frame, 0, length)
    }

    private fun handleFrame(channel: Int, buffer: ByteArray, offset: Int, length: Int): Boolean {
        val data = if (offset == 0) buffer else buffer.copyOfRange(offset, offset + length)
        when (channel) {
            rtpChannel -> {
                val packet = RtpPacket.parse(data, length) ?: return false
                val video = track ?: return false
                if (packet.payloadType != video.payloadType) return false
                meter.rtp(packet.sequenceNumber, length, System.nanoTime())?.let(::log)
                // The picture now waits for a keyframe: ask for one rather than wait up to a second.
                if (meter.lostJustNow) keyFrameWanted = "packets went missing"
                stats?.onRtp(packet.sequenceNumber, packet.timestamp, packet.ssrc, System.nanoTime())
                depacketizer?.push(packet)
                return true
            }
            rtcpChannel -> {
                val summary = RtcpReader.read(data, length)
                summary.senderReportNtpMiddle?.let { stats?.onSenderReport(it, System.nanoTime()) }
                if (summary.bye && !closed.get()) {
                    log("the camera sent RTCP BYE (it ended the stream)")
                    throw CameraException("The printer ended the camera stream.", CameraException.Reason.STREAM_ENDED)
                }
            }
        }
        return false
    }

    private fun handleMessage(message: RtspMessage) {
        if (!message.isResponse) {
            // live555 sends no requests to clients; answer anything else politely and move on.
            write(RtspRequests.notImplemented(message.cseq))
            return
        }
        val code = message.statusCode
        val id = message.cseq ?: return
        if (id <= 0) return
        when (id) {
            teardownCseq -> teardownAnswered.countDown()
            pauseCseq -> {
                pauseCseq = -1
                log("PAUSE answered $code in ${msSince(pauseSentNanos)} ms")
                // A camera that will not pause keeps streaming; stop asking it to.
                if (code !in 200..299) {
                    pauseRefused = true
                    paused = false
                    if (!closed.get()) listener.onPauseRefused()
                }
            }
            keepAliveCseq -> {
                keepAliveCseq = -1
                log("keep-alive answered $code in ${msSince(keepAliveSentNanos)} ms")
                when {
                    code in 200..299 -> keepAliveRetried = false
                    code == 401 && !keepAliveRetried && authenticator.adopt(message.headers("WWW-Authenticate")) -> {
                        keepAliveRetried = true
                        sendKeepAlive()
                    }
                    code == 401 -> throw CameraException("Wrong access code.", CameraException.Reason.WRONG_ACCESS_CODE)
                    code == 454 -> throw CameraException("The printer ended the camera session.", CameraException.Reason.STREAM_ENDED)
                    (code == 405 || code == 501) && keepAliveMethod != "OPTIONS" -> keepAliveMethod = "OPTIONS"
                }
            }
        }
    }

    private fun sendKeepAlive() {
        val id = session?.id ?: return
        keepAliveSentNanos = System.nanoTime()
        keepAliveCseq = send(keepAliveMethod, aggregateUrl, listOf("Session" to id))
    }

    /** Asks for a keyframe at the session's next turn (a viewer that cannot wait for the regular one). Any thread. */
    fun requestKeyFrame(why: String) {
        keyFrameWanted = why
    }

    /**
     * Session thread: a receiver report with a keyframe request (PLI and FIR) after it, at most
     * once per [KEY_FRAME_REQUEST_EVERY_NANOS]. A printer sends a keyframe only once a second, so
     * a viewer coming back, or one that lost packets, would otherwise wait up to that long.
     */
    private fun sendKeyFrameRequest(now: Long, why: String) {
        val current = stats ?: return
        if (!current.hasData || (lastKeyFrameRequest != 0L && now - lastKeyFrameRequest < KEY_FRAME_REQUEST_EVERY_NANOS)) return
        val report = current.receiverReport(ourSsrc, CNAME, now) ?: return
        lastKeyFrameRequest = now
        val request = keyFrameRequest(ourSsrc, current.mediaSsrc, ++firSequence)
        val framed = ByteArray(report.size + request.size + 4)
        framed[0] = '$'.code.toByte()
        framed[1] = rtcpChannel.toByte()
        framed[2] = ((report.size + request.size) ushr 8).toByte()
        framed[3] = (report.size + request.size).toByte()
        System.arraycopy(report, 0, framed, 4, report.size)
        System.arraycopy(request, 0, framed, 4 + report.size, request.size)
        write(framed)
        keyFrameAskedAt = now
        log("asked the camera for a keyframe (PLI and FIR): $why")
    }

    private fun sendReceiverReport(now: Long) {
        val report = stats?.receiverReport(ourSsrc, CNAME, now) ?: return
        val framed = ByteArray(report.size + 4)
        framed[0] = '$'.code.toByte()
        framed[1] = rtcpChannel.toByte()
        framed[2] = (report.size ushr 8).toByte()
        framed[3] = report.size.toByte()
        System.arraycopy(report, 0, framed, 4, report.size)
        write(framed)
    }

    /**
     * Sends a request and waits for its answer, answering one authentication
     * challenge (and one more if the printer says the nonce went stale).
     */
    private fun exchange(method: String, uri: String, headers: List<Pair<String, String>> = emptyList()): RtspMessage {
        var staleRetries = 0
        var challenged = false
        step = method
        while (true) {
            if (closed.get()) throw IOException("closed")
            val sentWithCredentials = authenticator.hasChallenge
            val sentAt = System.nanoTime()
            val id = send(method, uri, headers)
            val answer = awaitAnswer(id)
            val code = answer.statusCode
            log(
                "$method -> $code in ${msSince(sentAt)} ms" + when {
                    code == 401 && !sentWithCredentials -> " (asks to sign in: answering)"
                    code == 401 -> " (sign-in refused)"
                    else -> ""
                },
            )
            if (code == 401) {
                if (!authenticator.adopt(answer.headers("WWW-Authenticate"))) {
                    throw CameraException(
                        "The printer’s camera asks for a sign-in this app does not support.",
                        CameraException.Reason.PROTOCOL,
                    )
                }
                if (!sentWithCredentials && !challenged) {
                    challenged = true
                    continue
                }
                if (authenticator.isStale && staleRetries++ < 1) continue
                throw CameraException("Wrong access code.", CameraException.Reason.WRONG_ACCESS_CODE)
            }
            if (code !in 200..299) throw statusFailure(code)
            return answer
        }
    }

    private fun awaitAnswer(id: Int): RtspMessage {
        val deadline = System.nanoTime() + settings.controlTimeoutMs * 1_000_000L
        while (true) {
            val first = input.readByte()
            when {
                first < 0 -> throw EOFException("stream ended")
                first == '$'.code -> readFrame(deadline)
                first == '\r'.code || first == '\n'.code -> Unit
                first in 'A'.code..'Z'.code -> {
                    val message = input.readMessage(first, deadline)
                    when {
                        !message.isResponse -> write(RtspRequests.notImplemented(message.cseq))
                        message.cseq == id -> return message
                        message.cseq == teardownCseq -> teardownAnswered.countDown()
                        // Answers to anything else (there should be none) are ignored.
                    }
                }
                else -> throw RtspProtocolException("lost framing")
            }
            if (System.nanoTime() - deadline > 0) throw SocketTimeoutException("no answer")
        }
    }

    /** Sends a request with the usual headers and returns its CSeq. */
    private fun send(method: String, uri: String, headers: List<Pair<String, String>>): Int {
        val id = cseq.incrementAndGet()
        val all = ArrayList<Pair<String, String>>(headers.size + 3)
        all += "User-Agent" to settings.userAgent
        authenticator.authorization(method, uri)?.let { all += "Authorization" to it }
        val current = session
        if (current != null && headers.none { it.first.equals("Session", ignoreCase = true) }) all += "Session" to current.id
        all += headers
        write(RtspRequests.encode(method, uri, id, all))
        return id
    }

    private fun write(bytes: ByteArray) {
        val stream = output ?: throw IOException("not connected")
        writeLock.lock()
        try {
            stream.write(bytes)
            stream.flush()
        } finally {
            writeLock.unlock()
        }
    }

    /** Runs on its own short-lived thread during close(): TEARDOWN, then a short wait for its answer. */
    private fun sayGoodbye() {
        try {
            if (!settings.sendTeardown) {
                log("closing without TEARDOWN (dropping the connection)")
                return
            }
            val current = session ?: return
            val stream = output ?: return
            if (!writeLock.tryLock(settings.closeGraceMs / 3, TimeUnit.MILLISECONDS)) return
            try {
                val id = cseq.incrementAndGet()
                val headers = ArrayList<Pair<String, String>>()
                headers += "User-Agent" to settings.userAgent
                authenticator.authorization("TEARDOWN", aggregateUrl)?.let { headers += "Authorization" to it }
                headers += "Session" to current.id
                teardownCseq = id
                stream.write(RtspRequests.encode("TEARDOWN", aggregateUrl, id, headers))
                stream.flush()
            } finally {
                writeLock.unlock()
            }
            val sentAt = System.nanoTime()
            val answered = teardownAnswered.await(settings.closeGraceMs / 2, TimeUnit.MILLISECONDS)
            log(if (answered) "TEARDOWN answered in ${msSince(sentAt)} ms" else "TEARDOWN sent, no answer within ${settings.closeGraceMs / 2} ms")
        } catch (ignored: Exception) {
            // Closing anyway.
            log("TEARDOWN failed: ${ignored.javaClass.simpleName}")
        } finally {
            teardownCseq = -1
            goodbyeFinished = true
        }
    }

    /** Closes the TCP socket under TLS: unblocks any read or write at once, without a TLS goodbye. */
    private fun abort() {
        listOfNotNull(rawSocket, socket).forEach {
            try {
                it.close()
            } catch (ignored: IOException) {
                // Nothing left to do.
            }
        }
    }

    private fun emitState(state: CameraState) {
        if (!closed.get()) listener.onStateChanged(state)
    }

    /** Request URLs from the printer are echoed in request lines: only plain RTSP URLs are accepted. */
    private fun safeUrl(value: String?): String? {
        val text = value?.trim() ?: return null
        if (text.length > 1024 || text.any { it <= ' ' || it.code == 127 }) return null
        if (!text.startsWith("rtsp://", ignoreCase = true) && !text.startsWith("rtsps://", ignoreCase = true)) return null
        return text
    }

    private fun statusFailure(code: Int): CameraException = when (code) {
        403 -> CameraException("The printer refused to share its camera.", CameraException.Reason.NOT_AVAILABLE)
        404 -> CameraException("The printer has no camera stream at the usual address.", CameraException.Reason.NOT_AVAILABLE)
        453, 503 -> CameraException(
            "The camera is busy. Close other apps showing it.",
            CameraException.Reason.BUSY,
        )
        461 -> CameraException("The printer would not stream the camera over this connection.", CameraException.Reason.NOT_AVAILABLE)
        else -> CameraException("The printer’s camera refused the request (RTSP $code).", CameraException.Reason.PROTOCOL)
    }

    companion object {
        /**
         * A read never blocks longer than this, so a paused session keeps its keep-alive on time and
         * plays again within this long of being asked (a parked connection shown again).
         */
        private const val POLL_MS = 50

        /** readByte's answer for "nothing arrived this tick". */
        private const val IDLE = -2

        /** RTSPS port on X1, P1S, P2S and H-series printers. */
        const val PORT = 322
        const val PATH = "/streaming/live/1"

        /** Printers accept LAN services as this user, with the access code as the password. */
        const val USERNAME = "bblp"
        private const val CNAME = "orca-mobile"
        private const val MAX_INTERLEAVED_FRAME = 0xFFFF
        private const val MIN_KEEP_ALIVE_MS = 5_000L

        /** A frozen stream is revived at most this often (then the data timeout ends it). */
        private const val REVIVE_EVERY_NANOS = 2_500_000_000L

        /** Keyframe requests at most this often (a burst of losses asks once). */
        private const val KEY_FRAME_REQUEST_EVERY_NANOS = 500_000_000L
        private const val MAX_KEEP_ALIVE_MS = 30_000L

        /** An address for the log: scheme, host, port and path only (no user name, password or query). */
        internal fun logAddress(url: String): String = try {
            val uri = java.net.URI(url)
            "${uri.scheme}://${uri.host}${if (uri.port >= 0) ":${uri.port}" else ""}${uri.rawPath.orEmpty()}"
        } catch (malformed: Exception) {
            "(an address that does not parse)"
        }

        /** An error and its causes, for the log: "SocketTimeoutException: Read timed out <- ...". */
        fun causes(error: Throwable): String =
            generateSequence(error) { it.cause }.take(4).joinToString(" <- ") { "${it.javaClass.simpleName}: ${it.message ?: "(no message)"}" }

        /** `rtsps://<host>:322/streaming/live/1`, with IPv6 literals in brackets. */
        fun urlFor(host: String): String {
            val trimmed = host.trim()
            require(trimmed.isNotEmpty() && trimmed.none { it <= ' ' || it == '/' || it == '@' || it == '?' || it == '#' }) {
                "not a host name or address"
            }
            val authority = if (trimmed.contains(':') && !trimmed.startsWith("[")) "[$trimmed]" else trimmed
            return "rtsps://$authority:$PORT$PATH"
        }

        /**
         * A client for [config]'s camera: user `bblp`, the access code as the
         * password, and TLS checked like the MQTT connection (certificate names
         * the serial number; pinned fingerprint when one is saved).
         */
        fun forPrinter(config: LanPrinterConfig, listener: CameraListener, settings: Settings = Settings()): RtspCameraClient =
            RtspCameraClient(
                url = urlFor(config.host),
                username = USERNAME,
                password = config.accessCode,
                sockets = CameraSockets.printerTls(config.host, PORT, config.certificateSha256, config.serial, settings.controlTimeoutMs, settings.connectTimeoutMs),
                listener = listener,
                settings = settings,
            )

        /** A user-facing failure for anything the session threw. Never includes credentials or server text. */
        fun describe(error: Throwable): CameraException {
            if (error is CameraException) return error
            val messages = generateSequence(error) { it.cause }.mapNotNull { it.message }.toList()
            if (messages.any { it.contains(PrinterTls.IDENTITY_CHANGED) }) {
                return CameraException(
                    "${PrinterTls.IDENTITY_CHANGED}. Its certificate is new.",
                    CameraException.Reason.PRINTER_IDENTITY,
                    error,
                )
            }
            if (messages.any { it.contains(PrinterTls.SERIAL_MISMATCH) }) {
                return CameraException(
                    "Certificate is for another serial. Check the serial number.",
                    CameraException.Reason.PRINTER_IDENTITY,
                    error,
                )
            }
            return when (error) {
                is SocketTimeoutException -> CameraException("The printer’s camera did not answer in time.", CameraException.Reason.TIMEOUT, error)
                is java.net.ConnectException -> if (messages.any { it.contains("refused", ignoreCase = true) }) {
                    CameraException(
                        "Camera refused. Turn on “LAN Only Liveview” on the printer.",
                        CameraException.Reason.REFUSED,
                        error,
                    )
                } else {
                    CameraException("Could not reach the printer. Is it on, on this network?", CameraException.Reason.UNREACHABLE, error)
                }
                is java.net.NoRouteToHostException -> CameraException("No route to the printer. Is the phone on the same network?", CameraException.Reason.UNREACHABLE, error)
                is java.net.UnknownHostException -> CameraException("That printer address could not be found.", CameraException.Reason.UNREACHABLE, error)
                is SSLException -> CameraException("The secure connection to the printer’s camera failed.", CameraException.Reason.PROTOCOL, error)
                is RtspProtocolException -> CameraException("The printer’s camera sent something this app cannot read.", CameraException.Reason.PROTOCOL, error)
                is EOFException, is java.net.SocketException ->
                    CameraException("The camera stream stopped.", CameraException.Reason.STREAM_ENDED, error)
                else -> CameraException("Could not open the printer’s camera.", CameraException.Reason.PROTOCOL, error)
            }
        }
    }
}
