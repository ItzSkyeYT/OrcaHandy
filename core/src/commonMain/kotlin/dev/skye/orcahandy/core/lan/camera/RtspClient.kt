@file:OptIn(kotlin.concurrent.atomics.ExperimentalAtomicApi::class)

package dev.skye.orcahandy.core.lan.camera

import dev.skye.orcahandy.core.lan.LanPrinterConfig
import dev.skye.orcahandy.core.lan.PrinterIdentity
import dev.skye.orcahandy.core.monotonicNanos
import dev.skye.orcahandy.core.net.ByteConnection
import dev.skye.orcahandy.core.net.ConnectionReader
import dev.skye.orcahandy.core.net.NetworkException
import dev.skye.orcahandy.core.secureRandomBytes
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.io.EOFException
import kotlinx.io.IOException
import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.incrementAndFetch

/**
 * RtspCameraClient's shared successor (OrcaHandy on iOS): RTSP over TLS ("RTSPS") for a printer's
 * live camera, H.264 over RTP/AVP/TCP interleaved on the RTSP connection, over a [ByteConnection] and coroutines so
 * iOS has the printer's camera too. The same steps and words as RtspCameraClient (OPTIONS, DESCRIBE answering the
 * printer's Digest challenge, SETUP, PLAY, then frames; RTCP receiver reports, keep-alives, PAUSE while hidden, the
 * revive when a printer stops sending, keyframe requests), from the same shared pieces (RtspProtocol, Sdp,
 * H264Depacketizer, Rtcp). Android keeps RtspCameraClient until this one has run against a printer.
 *
 * The password is only used to answer challenges; it never appears in an exception, a log line or [toString].
 */
class RtspClient(
    private val url: String,
    username: String,
    password: String,
    private val open: () -> ByteConnection,
    listener: CameraListener,
    private val settings: Settings = Settings(),
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) : AutoCloseable {
    data class Settings(
        val controlTimeoutMs: Int = 6_000,
        val dataTimeoutMs: Int = 5_000,
        val receiverReportIntervalMs: Long = 2_000,
        /** RTSP keep-alive interval; null derives it from the session timeout (half of it, between 5 and 30 s). */
        val keepAliveIntervalMs: Long? = null,
        val maxAccessUnitBytes: Int = H264Depacketizer.DEFAULT_MAX_ACCESS_UNIT_BYTES,
        val maxEarlyFrames: Int = 256,
        val userAgent: String = "OrcaHandy",
        val reviveAfterMs: Long = 800,
        /** How long close() lets TEARDOWN leave before the connection goes. */
        val closeGraceMs: Long = 150,
    )

    @Volatile private var listener: CameraListener = listener

    @Volatile var isFinished = false
        private set

    @Volatile var isStreaming = false
        private set

    /** The camera refused PAUSE once: it cannot be kept open unseen without streaming on. */
    val canPause: Boolean get() = !pauseRefused

    /** A listener given by [handOver], taken over by the session at its next turn, so the format reaches it first. */
    @Volatile private var nextListener: CameraListener? = null

    /** Passes this running session to [next] (a new viewer of the same camera), as RtspCameraClient.handOver. */
    fun handOver(next: CameraListener) {
        nextListener = next
    }

    private fun takeOverListener(announce: Boolean) {
        val next = nextListener ?: return
        nextListener = null
        listener = next
        log("handed over to a new viewer")
        if (announce) depacketizer?.announceFormatAgain()
    }

    private val authenticator = RtspAuthenticator(username, password)
    private val closed = AtomicBoolean(false)
    private val goodbyeSaid = AtomicBoolean(false)
    private val started = AtomicBoolean(false)
    private val cseq = AtomicInt(0)
    private val writeLock = SynchronizedObject()
    private val ourSsrc = secureRandomBytes(4).fold(0L) { acc, b -> (acc shl 8) or (b.toLong() and 0xFF) }

    @Volatile private var connection: ByteConnection? = null
    private lateinit var input: ConnectionReader
    @Volatile private var session: RtspSession? = null
    @Volatile private var aggregateUrl: String = url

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

    @Volatile private var wantPlaying = true
    @Volatile private var keyFrameWanted: String? = null
    private var lastKeyFrameRequest = 0L
    private var firSequence = 0
    private var lastRevive = 0L
    private var paused = false
    private var pauseCseq = -1
    @Volatile private var pauseRefused = false
    private var keepAliveCseq = -1
    private var keepAliveRetried = false
    private val startedNanos = monotonicNanos()

    @Volatile private var step = "starting"

    /** Starts the session on its own coroutine. Call once. */
    fun start() {
        check(started.compareAndSet(false, true)) { "already started" }
        CoroutineScope(SupervisorJob() + dispatcher).launch { run() }
    }

    /** Ends the session: TEARDOWN if one is open, then the connection closes. Safe from any thread, more than once. */
    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        log("closing (was: $step)")
        sayGoodbye()
        hangUpSoon(connection)
    }

    /** TEARDOWN, once, when there's a session to end. */
    private fun sayGoodbye() {
        val current = session ?: return
        val link = connection ?: return
        if (!goodbyeSaid.compareAndSet(false, true)) return
        runCatching {
            synchronized(writeLock) {
                val headers = ArrayList<Pair<String, String>>()
                headers += "User-Agent" to settings.userAgent
                authenticator.authorization("TEARDOWN", aggregateUrl)?.let { headers += "Authorization" to it }
                headers += "Session" to current.id
                link.write(RtspRequests.encode("TEARDOWN", aggregateUrl, cseq.incrementAndFetch(), headers))
                link.flush()
            }
        }
    }

    /** A moment for TEARDOWN to leave, then the connection goes (which also ends a waiting read). Twice is fine. */
    private fun hangUpSoon(link: ByteConnection?) {
        link ?: return
        CoroutineScope(SupervisorJob() + dispatcher).launch {
            delay(settings.closeGraceMs)
            runCatching { link.close() }
        }
    }

    override fun toString(): String = "RtspClient(closed=${closed.load()})"

    /** Pauses (false) or plays again (true), as RtspCameraClient.setPlaying. Safe from any thread. */
    fun setPlaying(playing: Boolean) {
        wantPlaying = playing
    }

    /** Asks for a keyframe at the session's next turn. Any thread. */
    fun requestKeyFrame(why: String) {
        keyFrameWanted = why
    }

    private fun log(text: String) {
        val ms = (monotonicNanos() - startedNanos) / 1_000_000
        runCatching { listener.onLog("+$ms ms $text") }
    }

    private fun run() {
        var failure: CameraException? = null
        try {
            emitState(CameraState.CONNECTING)
            step = if (url.startsWith("rtsps", ignoreCase = true)) "TCP connect and TLS handshake" else "TCP connect"
            val openedAt = monotonicNanos()
            val link = open()
            connection = link
            if (closed.load()) throw IOException("closed")
            link.readTimeoutMs = settings.controlTimeoutMs
            input = ConnectionReader(link, 64 * 1024)
            log(if (url.startsWith("rtsps", ignoreCase = true)) "TLS ready in ${(monotonicNanos() - openedAt) / 1_000_000} ms" else "connected")
            handshake()
            step = "streaming"
            isStreaming = true
            stream()
        } catch (error: Throwable) {
            takeOverListener(announce = false)
            if (!closed.load()) {
                failure = describe(error)
                log("FAILED during $step: ${error::class.simpleName}: ${error.message} -> \"${failure.message}\"")
            }
        } finally {
            isStreaming = false
            isFinished = true
            // Closed by us: not before TEARDOWN has gone. This side often noticed first and hung up on it, and the
            // printer then held the camera for a viewer who had left (until it timed out, 65 s; found 14 Dec).
            if (closed.load()) {
                // Closed while it was still connecting: the session came after close() had looked for one.
                sayGoodbye()
                hangUpSoon(connection)
            } else {
                runCatching { connection?.close() }
            }
        }
        if (!closed.load()) {
            listener.onError(failure ?: CameraException("The camera stream stopped.", CameraException.Reason.STREAM_ENDED))
            if (!closed.load()) listener.onStateChanged(CameraState.ENDED)
        }
    }

    private fun handshake() {
        val options = exchange("OPTIONS", url)
        val methods = options.header("Public").orEmpty()
        if (methods.isNotEmpty() && !methods.contains("GET_PARAMETER", ignoreCase = true)) keepAliveMethod = "OPTIONS"

        val describe = exchange("DESCRIBE", url, listOf("Accept" to "application/sdp"))
        val description = try {
            Sdp.parse(describe.body.decodeToString())
        } catch (malformed: IllegalArgumentException) {
            throw CameraException("The printer described its camera in a way this app cannot read.", CameraException.Reason.PROTOCOL)
        }
        val video = description.video ?: throw CameraException("The printer’s camera offers no H.264 video.", CameraException.Reason.NOT_AVAILABLE)
        if (video.packetizationMode > 1) {
            throw CameraException("The printer’s camera video format isn't supported.", CameraException.Reason.NOT_AVAILABLE)
        }
        track = video
        val base = safeUrl(describe.header("Content-Base") ?: describe.header("Content-Location")) ?: url
        val setupUrl = safeUrl(Sdp.resolveControl(base, video.control))
            ?: throw CameraException("The printer described its camera in a way this app cannot read.", CameraException.Reason.PROTOCOL)
        aggregateUrl = description.sessionControl?.takeIf { it.isNotEmpty() && it != "*" }?.let { safeUrl(Sdp.resolveControl(base, it)) } ?: url

        val setup = exchange("SETUP", setupUrl, listOf("Transport" to "RTP/AVP/TCP;unicast;interleaved=0-1"))
        val sessionHeader = setup.header("Session") ?: throw CameraException("The printer did not open a camera session.", CameraException.Reason.PROTOCOL)
        session = RtspSession.parse(sessionHeader)
        val transport = setup.header("Transport")
        if (transport != null && !transport.contains("TCP", ignoreCase = true)) {
            throw CameraException("The printer would not stream the camera over this connection.", CameraException.Reason.NOT_AVAILABLE)
        }
        val (rtp, rtcp) = interleavedChannels(transport)
        rtpChannel = rtp
        rtcpChannel = rtcp
        log("session open: channels $rtp-$rtcp, keep-alive $keepAliveMethod every ${keepAliveIntervalMs()} ms")

        stats = RtpReceiverStats(video.clockRate)
        depacketizer = H264Depacketizer(
            output = object : H264Depacketizer.Output {
                override fun onFormat(format: VideoFormat) {
                    log("format: ${format.width ?: "?"}x${format.height ?: "?"}, SPS ${format.sps.size} bytes, PPS ${format.pps.size} bytes")
                    if (!closed.load()) listener.onFormat(format)
                }

                override fun onAccessUnit(unit: AccessUnit) {
                    if (!closed.load()) listener.onAccessUnit(unit)
                }
            },
            clockRate = video.clockRate,
            initialSps = video.sps,
            initialPps = video.pps,
            maxAccessUnitBytes = settings.maxAccessUnitBytes,
        )

        exchange("PLAY", aggregateUrl, listOf("Range" to "npt=0.000-"))
        playing = true
        if (closed.load()) return
        log("playing; ${earlyFrames.size} packets came before PLAY's answer")
        emitState(CameraState.PLAYING)
        depacketizer?.announceFormat()
        while (earlyFrames.isNotEmpty()) {
            val early = earlyFrames.removeFirst()
            handleFrame(early[0].toInt() and 0xFF, early.copyOfRange(1, early.size), early.size - 1)
        }
    }

    private fun stream() {
        connection?.readTimeoutMs = minOf(settings.dataTimeoutMs, POLL_MS)
        val dataTimeoutNanos = settings.dataTimeoutMs * 1_000_000L
        val reportEvery = settings.receiverReportIntervalMs * 1_000_000L
        val keepAliveEvery = keepAliveIntervalMs() * 1_000_000L
        var lastVideo = monotonicNanos()
        var nextReport = lastVideo + reportEvery
        var nextKeepAlive = lastVideo + keepAliveEvery
        while (!closed.load()) {
            takeOverListener(announce = true)
            val first = readByteOrIdle()
            val now = monotonicNanos()
            when {
                first == IDLE -> Unit
                first == '$'.code -> if (readFrame(now + dataTimeoutNanos)) lastVideo = monotonicNanos()
                first == '\r'.code || first == '\n'.code -> Unit
                first in 'A'.code..'Z'.code -> handleMessage(readMessage(first, now + dataTimeoutNanos))
                else -> throw RtspProtocolException("lost framing")
            }
            if (closed.load()) break
            val after = monotonicNanos()
            if (!pauseRefused && wantPlaying == paused) {
                session?.id?.let { id ->
                    if (wantPlaying) {
                        send("PLAY", aggregateUrl, listOf("Session" to id))
                        log("PLAY again (shown)")
                        depacketizer?.waitForKeyFrame()
                        paused = false
                        lastVideo = after
                        keyFrameWanted = "playing again after a pause"
                    } else {
                        pauseCseq = send("PAUSE", aggregateUrl, listOf("Session" to id))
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
                    log("no video for ${(after - lastVideo) / 1_000_000} ms while playing: PAUSE and PLAY again")
                    send("PAUSE", aggregateUrl, listOf("Session" to id))
                    send("PLAY", aggregateUrl, listOf("Session" to id))
                    depacketizer?.waitForKeyFrame()
                    keyFrameWanted = "the stream was revived"
                }
            }
            if (!paused && after - lastVideo > dataTimeoutNanos) {
                throw CameraException("The camera stopped sending video.", CameraException.Reason.TIMEOUT)
            }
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

    private fun keepAliveIntervalMs(): Long = settings.keepAliveIntervalMs ?:
        ((session?.timeoutSeconds ?: RtspSession.DEFAULT_TIMEOUT_SECONDS) * 1_000L / 2).coerceIn(MIN_KEEP_ALIVE_MS, MAX_KEEP_ALIVE_MS)

    // ---------------------------------------------------------------- reading

    /** The next byte, [IDLE] when nothing came within the poll interval, or -1 at the end. */
    private fun readByteOrIdle(): Int = try {
        input.readUnsignedByte()
    } catch (end: EOFException) {
        -1
    } catch (error: IOException) {
        if (isReadTimeout(error)) IDLE else throw error
    }.also { if (it == -1) throw EOFException("the camera closed the connection") }

    /** One byte, waiting through poll timeouts until [deadline]; checked only when a read waits, so it stays cheap. */
    private fun readOne(deadline: Long): Int {
        while (true) {
            try {
                return input.readUnsignedByte()
            } catch (error: IOException) {
                if (error is EOFException || !isReadTimeout(error)) throw error
                checkDeadline(deadline)
            }
        }
    }

    /** Byte by byte (from ConnectionReader's buffer), so a poll timeout never leaves half a frame read. */
    private fun readFully(target: ByteArray, length: Int, deadline: Long) {
        for (i in 0 until length) target[i] = readOne(deadline).toByte()
    }

    private fun readLine(firstByte: Int, deadline: Long): String {
        val line = ByteArray(MAX_LINE_BYTES)
        var size = 0
        var next = if (firstByte >= 0) firstByte else readOne(deadline)
        while (next != '\n'.code) {
            if (size >= MAX_LINE_BYTES) throw RtspProtocolException("line too long")
            line[size++] = next.toByte()
            next = readOne(deadline)
        }
        if (size > 0 && line[size - 1] == '\r'.code.toByte()) size--
        return line.decodeToString(0, size)
    }

    private fun readMessage(firstByte: Int, deadline: Long): RtspMessage {
        val startLine = readLine(firstByte, deadline)
        if (startLine.isEmpty()) throw RtspProtocolException("empty start line")
        val headers = ArrayList<Pair<String, String>>()
        var headerBytes = startLine.length
        while (true) {
            val text = readLine(-1, deadline)
            if (text.isEmpty()) break
            headerBytes += text.length
            if (headerBytes > MAX_HEADER_BYTES || headers.size >= MAX_HEADERS) throw RtspProtocolException("headers too large")
            if ((text[0] == ' ' || text[0] == '\t') && headers.isNotEmpty()) {
                val (name, value) = headers.removeAt(headers.size - 1)
                headers += name to (value + " " + text.trim())
                continue
            }
            val colon = text.indexOf(':')
            if (colon <= 0) throw RtspProtocolException("malformed header")
            headers += text.substring(0, colon).trim() to text.substring(colon + 1).trim()
        }
        val length = headers.firstOrNull { it.first.equals("Content-Length", ignoreCase = true) }?.second
            ?.let { it.toIntOrNull() ?: throw RtspProtocolException("bad Content-Length") } ?: 0
        if (length < 0 || length > MAX_BODY_BYTES) throw RtspProtocolException("body too large")
        val body = ByteArray(length)
        if (length > 0) readFully(body, length, deadline)
        return RtspMessage(startLine, headers, body)
    }

    private fun checkDeadline(deadline: Long) {
        if (monotonicNanos() - deadline > 0) throw NetworkException(NetworkException.Kind.TIMEOUT, "deadline passed")
    }

    /** Reads one interleaved frame after its `$`. True when it carried video RTP. */
    private fun readFrame(deadline: Long): Boolean {
        readFully(frame, 3, deadline)
        val channel = frame[0].toInt() and 0xFF
        val length = RtpPacket.u16(frame, 1)
        val data = ByteArray(length)
        readFully(data, length, deadline)
        if (!playing) {
            if (earlyFrames.size < settings.maxEarlyFrames && earlyBytes + length <= settings.maxAccessUnitBytes) {
                earlyBytes += length
                earlyFrames.addLast(ByteArray(length + 1).also {
                    it[0] = channel.toByte()
                    data.copyInto(it, 1)
                })
            }
            return false
        }
        return handleFrame(channel, data, length)
    }

    private fun handleFrame(channel: Int, data: ByteArray, length: Int): Boolean {
        when (channel) {
            rtpChannel -> {
                val packet = RtpPacket.parse(data, length) ?: return false
                val video = track ?: return false
                if (packet.payloadType != video.payloadType) return false
                stats?.onRtp(packet.sequenceNumber, packet.timestamp, packet.ssrc, monotonicNanos())
                depacketizer?.push(packet)
                return true
            }
            rtcpChannel -> {
                val summary = RtcpReader.read(data, length)
                summary.senderReportNtpMiddle?.let { stats?.onSenderReport(it, monotonicNanos()) }
                if (summary.bye && !closed.load()) throw CameraException("The printer ended the camera stream.", CameraException.Reason.STREAM_ENDED)
            }
        }
        return false
    }

    private fun handleMessage(message: RtspMessage) {
        if (!message.isResponse) {
            write(RtspRequests.notImplemented(message.cseq))
            return
        }
        val code = message.statusCode
        val id = message.cseq ?: return
        when (id) {
            pauseCseq -> {
                pauseCseq = -1
                if (code !in 200..299) {
                    pauseRefused = true
                    paused = false
                    if (!closed.load()) listener.onPauseRefused()
                }
            }
            keepAliveCseq -> {
                keepAliveCseq = -1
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

    // ---------------------------------------------------------------- writing

    private fun sendKeepAlive() {
        val id = session?.id ?: return
        keepAliveCseq = send(keepAliveMethod, aggregateUrl, listOf("Session" to id))
    }

    private fun sendKeyFrameRequest(now: Long, why: String) {
        val current = stats ?: return
        if (!current.hasData || (lastKeyFrameRequest != 0L && now - lastKeyFrameRequest < KEY_FRAME_REQUEST_EVERY_NANOS)) return
        val report = current.receiverReport(ourSsrc, CNAME, now) ?: return
        lastKeyFrameRequest = now
        val request = keyFrameRequest(ourSsrc, current.mediaSsrc, ++firSequence)
        write(interleaved(rtcpChannel, report + request))
        log("asked the camera for a keyframe (PLI and FIR): $why")
    }

    private fun sendReceiverReport(now: Long) {
        val report = stats?.receiverReport(ourSsrc, CNAME, now) ?: return
        write(interleaved(rtcpChannel, report))
    }

    private fun interleaved(channel: Int, payload: ByteArray): ByteArray {
        val framed = ByteArray(payload.size + 4)
        framed[0] = '$'.code.toByte()
        framed[1] = channel.toByte()
        framed[2] = (payload.size ushr 8).toByte()
        framed[3] = payload.size.toByte()
        payload.copyInto(framed, 4)
        return framed
    }

    private fun exchange(method: String, uri: String, headers: List<Pair<String, String>> = emptyList()): RtspMessage {
        var staleRetries = 0
        var challenged = false
        step = method
        while (true) {
            if (closed.load()) throw IOException("closed")
            val sentWithCredentials = authenticator.hasChallenge
            val id = send(method, uri, headers)
            val answer = awaitAnswer(id)
            val code = answer.statusCode
            log("$method -> $code")
            if (code == 401) {
                if (!authenticator.adopt(answer.headers("WWW-Authenticate"))) {
                    throw CameraException("The printer’s camera asks for a sign-in this app does not support.", CameraException.Reason.PROTOCOL)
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
        val deadline = monotonicNanos() + settings.controlTimeoutMs * 1_000_000L
        while (true) {
            val first = readOne(deadline)
            when {
                first == '$'.code -> readFrame(deadline)
                first == '\r'.code || first == '\n'.code -> Unit
                first in 'A'.code..'Z'.code -> {
                    val message = readMessage(first, deadline)
                    when {
                        !message.isResponse -> write(RtspRequests.notImplemented(message.cseq))
                        message.cseq == id -> return message
                    }
                }
                else -> throw RtspProtocolException("lost framing")
            }
        }
    }

    private fun send(method: String, uri: String, headers: List<Pair<String, String>>): Int {
        val id = cseq.incrementAndFetch()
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
        val link = connection ?: throw IOException("not connected")
        synchronized(writeLock) {
            link.write(bytes)
            link.flush()
        }
    }

    private fun emitState(state: CameraState) {
        if (!closed.load()) listener.onStateChanged(state)
    }

    private fun safeUrl(value: String?): String? {
        val text = value?.trim() ?: return null
        if (text.length > 1024 || text.any { it <= ' ' || it.code == 127 }) return null
        if (!text.startsWith("rtsp://", ignoreCase = true) && !text.startsWith("rtsps://", ignoreCase = true)) return null
        return text
    }

    private fun statusFailure(code: Int): CameraException = when (code) {
        403 -> CameraException("The printer refused to share its camera.", CameraException.Reason.NOT_AVAILABLE)
        404 -> CameraException("The printer has no camera stream at the usual address.", CameraException.Reason.NOT_AVAILABLE)
        453, 503 -> CameraException("The camera is busy. Close other apps showing it.", CameraException.Reason.BUSY)
        461 -> CameraException("The printer would not stream the camera over this connection.", CameraException.Reason.NOT_AVAILABLE)
        else -> CameraException("The printer’s camera refused the request (RTSP $code).", CameraException.Reason.PROTOCOL)
    }

    companion object {
        private const val POLL_MS = 100
        private const val IDLE = -2
        const val PORT = 322
        const val PATH = "/streaming/live/1"
        const val USERNAME = "bblp"
        private const val CNAME = "orca-mobile"
        private const val MAX_INTERLEAVED_FRAME = 0xFFFF
        private const val MIN_KEEP_ALIVE_MS = 5_000L
        private const val MAX_KEEP_ALIVE_MS = 30_000L
        private const val REVIVE_EVERY_NANOS = 2_500_000_000L
        private const val KEY_FRAME_REQUEST_EVERY_NANOS = 500_000_000L
        private const val MAX_LINE_BYTES = 4096
        private const val MAX_HEADER_BYTES = 16 * 1024
        private const val MAX_HEADERS = 64
        private const val MAX_BODY_BYTES = 64 * 1024

        /** `rtsps://<host>:322/streaming/live/1`, with IPv6 literals in brackets. */
        fun urlFor(host: String, port: Int = PORT): String {
            val trimmed = host.trim()
            require(trimmed.isNotEmpty() && trimmed.none { it <= ' ' || it == '/' || it == '@' || it == '?' || it == '#' }) { "not a host name or address" }
            val authority = if (trimmed.contains(':') && !trimmed.startsWith("[")) "[$trimmed]" else trimmed
            return "rtsps://$authority:$port$PATH"
        }

        /** A client for [config]'s camera: user `bblp`, the access code as the password, TLS made by [openTls]. */
        fun forPrinter(config: LanPrinterConfig, listener: CameraListener, openTls: () -> ByteConnection, settings: Settings = Settings()): RtspClient =
            RtspClient(urlFor(config.host), USERNAME, config.accessCode, openTls, listener, settings)

        /** True for a read that only timed out (iOS's NetworkException, the JVM's SocketTimeoutException). */
        internal fun isReadTimeout(error: Throwable): Boolean =
            (error as? NetworkException)?.kind == NetworkException.Kind.TIMEOUT || error::class.simpleName == "SocketTimeoutException"

        /** The JVM's socket exceptions by name (Android's SocketConnection, the tests), as NetworkException kinds. */
        private fun jvmKind(error: Throwable, messages: List<String>): NetworkException.Kind? =
            when (generateSequence(error) { it.cause }.map { it::class.simpleName }.firstOrNull { it != null && it != "CameraException" }) {
                "SocketTimeoutException" -> NetworkException.Kind.TIMEOUT
                "ConnectException" -> if (messages.any { it.contains("refused", ignoreCase = true) }) NetworkException.Kind.REFUSED else NetworkException.Kind.UNREACHABLE
                "NoRouteToHostException" -> NetworkException.Kind.UNREACHABLE
                "UnknownHostException" -> NetworkException.Kind.UNKNOWN_HOST
                "SSLException", "SSLHandshakeException", "SSLProtocolException" -> NetworkException.Kind.TLS
                "SocketException" -> NetworkException.Kind.CLOSED
                else -> null
            }

        /** A user-facing failure, in RtspCameraClient's words. Never includes credentials or server text. */
        fun describe(error: Throwable): CameraException {
            if (error is CameraException) return error
            val messages = generateSequence(error) { it.cause }.mapNotNull { it.message }.toList()
            if (messages.any { it.contains(PrinterIdentity.IDENTITY_CHANGED) }) {
                return CameraException(
                    "${PrinterIdentity.IDENTITY_CHANGED}. Its certificate is new.",
                    CameraException.Reason.PRINTER_IDENTITY,
                    error,
                )
            }
            if (messages.any { it.contains(PrinterIdentity.SERIAL_MISMATCH) }) {
                return CameraException(
                    "Certificate is for another serial. Check the serial number.",
                    CameraException.Reason.PRINTER_IDENTITY,
                    error,
                )
            }
            val kind = generateSequence(error) { it.cause }.filterIsInstance<NetworkException>().firstOrNull()?.kind ?: jvmKind(error, messages)
            return when {
                kind == NetworkException.Kind.TIMEOUT || isReadTimeout(error) ->
                    CameraException("The printer’s camera did not answer in time.", CameraException.Reason.TIMEOUT, error)
                kind == NetworkException.Kind.REFUSED -> CameraException(
                    "Camera refused. Turn on “LAN Only Liveview” on the printer.",
                    CameraException.Reason.REFUSED,
                    error,
                )
                kind == NetworkException.Kind.UNREACHABLE -> CameraException("Could not reach the printer. Is it on, on this network?", CameraException.Reason.UNREACHABLE, error)
                kind == NetworkException.Kind.UNKNOWN_HOST -> CameraException("That printer address could not be found.", CameraException.Reason.UNREACHABLE, error)
                kind == NetworkException.Kind.TLS -> CameraException("The secure connection to the printer’s camera failed.", CameraException.Reason.PROTOCOL, error)
                error is RtspProtocolException -> CameraException("The printer’s camera sent something this app cannot read.", CameraException.Reason.PROTOCOL, error)
                error is EOFException || kind == NetworkException.Kind.CLOSED ->
                    CameraException("The camera stream stopped.", CameraException.Reason.STREAM_ENDED, error)
                else -> CameraException("Could not open the printer’s camera.", CameraException.Reason.PROTOCOL, error)
            }
        }
    }
}
