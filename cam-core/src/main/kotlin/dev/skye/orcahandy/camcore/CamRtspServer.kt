package dev.skye.orcahandy.camcore

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * OrcaHandy Cam's RTSP server: live H.264 for OrcaHandy and any RTSP player, over TCP-interleaved
 * RTP with Digest authentication. Feed it the encoder's output: [setFormat] once the encoder knows
 * its SPS and PPS, then every access unit with [publish].
 *
 * The public signatures here are the contract the Cam app codes against; keep them as they are.
 *
 * - RTSP 1.0 over TCP: OPTIONS (no password), DESCRIBE, SETUP (TCP interleaving only: 461 for
 *   UDP), PLAY, PAUSE, GET_PARAMETER and SET_PARAMETER (keep-alives), TEARDOWN.
 * - Digest authentication with the pairing password, never Basic: plain RTSP would carry it in the
 *   clear. With [CamAccess.open] no password is asked.
 * - A viewer starts at once: it first gets the frames since the last keyframe, then live ones.
 * - A slow viewer never holds up the others: each has its own queue, and a full one drops that
 *   viewer's frames until the next keyframe.
 * - PAUSE stops sending and keeps the session (OrcaHandy pauses the cameras it keeps ready).
 */
class CamRtspServer(
    private val access: CamAccess,
    private val port: Int = CAM_RTSP_PORT,
    private val path: String = CAM_RTSP_PATH,
    private val bind: InetAddress? = null,
) : Closeable {
    private val closed = AtomicBoolean(false)
    private val random = SecureRandom()
    private val ssrc = random.nextInt().toLong() and 0xFFFFFFFFL
    private val connections = CopyOnWriteArrayList<Viewer>()
    private val sessionVersion = System.currentTimeMillis() / 1000
    private var server: ServerSocket? = null

    @Volatile private var sps: ByteArray? = null
    @Volatile private var pps: ByteArray? = null

    /** The frames since the last keyframe, for a viewer that starts now. Guarded by itself. */
    private val group = ArrayList<Frame>()
    private var groupBytes = 0
    private var groupComplete = false

    /** Starts listening; returns the port (the one picked when [port] is 0). */
    fun start(): Int {
        check(!closed.get()) { "closed" }
        val socket = ServerSocket()
        socket.reuseAddress = true
        socket.bind(InetSocketAddress(bind, port), BACKLOG)
        server = socket
        Thread({ acceptLoop(socket) }, "cam-rtsp-accept").apply { isDaemon = true }.start()
        return socket.localPort
    }

    /** The encoder's SPS and PPS, NAL units without start codes. Viewers asking before this get 503. */
    fun setFormat(sps: ByteArray, pps: ByteArray) {
        this.sps = sps.copyOf()
        this.pps = pps.copyOf()
    }

    /** One access unit from the encoder in Annex-B form (with start codes); time in microseconds. */
    fun publish(annexB: ByteArray, presentationTimeUs: Long, keyFrame: Boolean) {
        if (closed.get()) return
        val nals = splitAnnexB(annexB).toMutableList()
        if (nals.isEmpty()) return
        // Parameter sets sent in-band are kept for DESCRIBE too.
        nals.forEach { nal ->
            when (nalType(nal)) {
                NAL_SPS -> sps = nal
                NAL_PPS -> pps = nal
            }
        }
        // Players that join on a keyframe need the parameter sets in-band as well as in the SDP.
        if (keyFrame && nals.none { nalType(it) == NAL_SPS }) {
            val p = pps
            val s = sps
            if (s != null && p != null) {
                nals.add(0, p)
                nals.add(0, s)
            }
        }
        val frame = Frame(nals, presentationTimeUs, keyFrame)
        synchronized(group) {
            if (keyFrame) {
                group.clear()
                groupBytes = 0
                groupComplete = true
            }
            if (groupComplete) {
                group += frame
                groupBytes += frame.size
                // Too long a group to replay: wait for the next keyframe instead.
                if (groupBytes > MAX_GROUP_BYTES || group.size > MAX_GROUP_FRAMES) {
                    group.clear()
                    groupBytes = 0
                    groupComplete = false
                }
            }
            // Under the same lock as a viewer starting, so no frame falls between its replay and the live ones.
            connections.forEach { it.offer(frame) }
        }
    }

    /** Viewers playing now. */
    val viewers: Int get() = connections.count { it.playing && !it.paused }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { server?.close() }
        connections.forEach { it.close() }
        connections.clear()
    }

    override fun toString(): String = "CamRtspServer(port=$port, path=$path, access=$access)"

    private fun acceptLoop(socket: ServerSocket) {
        while (!closed.get()) {
            val client = try {
                socket.accept()
            } catch (error: IOException) {
                break
            }
            if (!CamPeers.allowed(client.inetAddress, client.localAddress)) {
                runCatching { client.close() }
                continue
            }
            if (connections.size >= MAX_CONNECTIONS) {
                runCatching { client.close() }
                continue
            }
            val viewer = Viewer(client)
            connections += viewer
            viewer.start()
        }
    }

    private class Frame(val nals: List<ByteArray>, val presentationTimeUs: Long, val keyFrame: Boolean) {
        val size: Int = nals.sumOf { it.size }
    }

    private class Request(val method: String, val uri: String, val headers: Map<String, String>) {
        fun header(name: String): String? = headers[name.lowercase(Locale.ROOT)]
    }

    /** One connection: a reader thread for requests and the viewer's RTCP, a writer thread for answers and video. */
    private inner class Viewer(private val socket: Socket) {
        private val input = BufferedInputStream(socket.getInputStream())
        private val output = BufferedOutputStream(socket.getOutputStream(), 64 * 1024)
        private val outbox = LinkedBlockingDeque<Any>()
        private val queuedFrames = AtomicInteger(0)
        private val nonce = hex(ByteArray(16).also(random::nextBytes))
        private val closedHere = AtomicBoolean(false)

        @Volatile var playing = false
        @Volatile var paused = false
        @Volatile private var needKeyFrame = true
        @Volatile private var lastHeard = System.nanoTime()
        private var session: String? = null
        private var rtpChannel = 0
        private var sequence = random.nextInt(0x10000)
        private val timestampOffset = random.nextInt().toLong() and 0xFFFFFFFFL

        fun start() {
            socket.tcpNoDelay = true
            socket.soTimeout = READ_TICK_MS
            Thread({ readLoop() }, "cam-rtsp-read").apply { isDaemon = true }.start()
            Thread({ writeLoop() }, "cam-rtsp-write").apply { isDaemon = true }.start()
        }

        /** From the publisher's thread: never blocks; a full queue drops frames until the next keyframe. */
        fun offer(frame: Frame) {
            if (!playing || paused || closedHere.get()) return
            if (needKeyFrame) {
                if (!frame.keyFrame) return
                needKeyFrame = false
            }
            if (queuedFrames.get() >= MAX_QUEUED_FRAMES) {
                dropFrames()
                needKeyFrame = true
                return
            }
            queuedFrames.incrementAndGet()
            outbox.offerLast(frame)
        }

        private fun dropFrames() {
            val iterator = outbox.iterator()
            while (iterator.hasNext()) {
                if (iterator.next() is Frame) {
                    iterator.remove()
                    queuedFrames.decrementAndGet()
                }
            }
        }

        fun close() {
            if (!closedHere.compareAndSet(false, true)) return
            playing = false
            outbox.offerFirst(STOP)
            runCatching { socket.close() }
            connections.remove(this)
        }

        private fun writeLoop() {
            try {
                while (!closedHere.get()) {
                    when (val item = outbox.take()) {
                        STOP -> break
                        is ByteArray -> {
                            output.write(item)
                            output.flush()
                        }
                        is Frame -> {
                            queuedFrames.decrementAndGet()
                            writeFrame(item)
                            if (outbox.peekFirst() !is Frame) output.flush()
                        }
                    }
                }
            } catch (error: Exception) {
                // The viewer went away or the server closed.
            } finally {
                close()
            }
        }

        private fun writeFrame(frame: Frame) {
            val timestamp = (frame.presentationTimeUs * 90 / 1000 + timestampOffset) and 0xFFFFFFFFL
            frame.nals.forEachIndexed { index, nal ->
                val lastNal = index == frame.nals.lastIndex
                if (nal.size <= MAX_PAYLOAD) {
                    writeRtp(nal, 0, nal.size, null, timestamp, marker = lastNal)
                } else {
                    // FU-A: the NAL header split into an indicator and a fragment header.
                    val indicator = (nal[0].toInt() and 0xE0) or FU_A
                    val type = nal[0].toInt() and 0x1F
                    var offset = 1
                    while (offset < nal.size) {
                        val length = minOf(MAX_PAYLOAD - 2, nal.size - offset)
                        val first = offset == 1
                        val last = offset + length == nal.size
                        val fuHeader = type or (if (first) 0x80 else 0) or (if (last) 0x40 else 0)
                        writeRtp(nal, offset, length, byteArrayOf(indicator.toByte(), fuHeader.toByte()), timestamp, marker = lastNal && last)
                        offset += length
                    }
                }
            }
        }

        private fun writeRtp(data: ByteArray, offset: Int, length: Int, prefix: ByteArray?, timestamp: Long, marker: Boolean) {
            val payload = (prefix?.size ?: 0) + length
            val packet = RTP_HEADER + payload
            output.write('$'.code)
            output.write(rtpChannel)
            output.write(packet ushr 8)
            output.write(packet and 0xFF)
            output.write(0x80)
            output.write((if (marker) 0x80 else 0) or PAYLOAD_TYPE)
            sequence = (sequence + 1) and 0xFFFF
            output.write(sequence ushr 8)
            output.write(sequence and 0xFF)
            for (shift in intArrayOf(24, 16, 8, 0)) output.write(((timestamp ushr shift) and 0xFF).toInt())
            for (shift in intArrayOf(24, 16, 8, 0)) output.write(((ssrc ushr shift) and 0xFF).toInt())
            if (prefix != null) output.write(prefix)
            output.write(data, offset, length)
        }

        private fun readLoop() {
            try {
                while (!closedHere.get() && !closed.get()) {
                    val first = try {
                        input.read()
                    } catch (tick: SocketTimeoutException) {
                        if (System.nanoTime() - lastHeard > IDLE_TIMEOUT_NANOS) break
                        continue
                    }
                    if (first < 0) break
                    lastHeard = System.nanoTime()
                    if (first == '$'.code) {
                        skipInterleaved() // the viewer's RTCP reports: they only show it is still there
                        continue
                    }
                    val request = readRequest(first) ?: break
                    if (!answer(request)) break
                }
            } catch (error: Exception) {
                // The viewer went away.
            } finally {
                close()
            }
        }

        private fun skipInterleaved() {
            readFully(1)
            val size = readFully(2).let { ((it[0].toInt() and 0xFF) shl 8) or (it[1].toInt() and 0xFF) }
            readFully(size)
        }

        private fun readFully(count: Int): ByteArray {
            val bytes = ByteArray(count)
            var read = 0
            val deadline = System.nanoTime() + IDLE_TIMEOUT_NANOS
            while (read < count) {
                val n = try {
                    input.read(bytes, read, count - read)
                } catch (tick: SocketTimeoutException) {
                    if (System.nanoTime() > deadline) throw IOException("viewer stalled")
                    continue
                }
                if (n < 0) throw IOException("viewer gone")
                read += n
            }
            return bytes
        }

        private fun readLine(firstByte: Int?): String? {
            val line = ByteArrayOutputStream()
            if (firstByte != null) line.write(firstByte)
            while (true) {
                val b = try {
                    input.read()
                } catch (tick: SocketTimeoutException) {
                    if (System.nanoTime() - lastHeard > IDLE_TIMEOUT_NANOS) return null
                    continue
                }
                if (b < 0) return null
                if (b == '\n'.code) break
                if (line.size() > MAX_LINE) return null
                line.write(b)
            }
            return line.toString(Charsets.ISO_8859_1.name()).trimEnd('\r')
        }

        private fun readRequest(firstByte: Int): Request? {
            val requestLine = readLine(firstByte) ?: return null
            val parts = requestLine.split(' ')
            if (parts.size < 3 || !parts[2].startsWith("RTSP/")) return null
            val headers = HashMap<String, String>()
            while (true) {
                val line = readLine(null) ?: return null
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0 && headers.size < MAX_HEADERS) headers[line.substring(0, colon).trim().lowercase(Locale.ROOT)] = line.substring(colon + 1).trim()
            }
            val length = headers["content-length"]?.toIntOrNull() ?: 0
            if (length in 1..MAX_BODY) readFully(length) else if (length > MAX_BODY) return null
            return Request(parts[0].uppercase(Locale.ROOT), parts[1], headers)
        }

        private fun reply(request: Request, status: String, headers: List<Pair<String, String>> = emptyList(), body: ByteArray? = null) {
            val text = StringBuilder("RTSP/1.0 ").append(status).append("\r\n")
            text.append("CSeq: ").append(request.header("CSeq") ?: "0").append("\r\n")
            text.append("Server: OrcaHandy Cam\r\n")
            headers.forEach { (name, value) -> text.append(name).append(": ").append(value).append("\r\n") }
            if (body != null) text.append("Content-Length: ").append(body.size).append("\r\n")
            text.append("\r\n")
            val bytes = text.toString().toByteArray(Charsets.ISO_8859_1)
            // In order with everything else: a reply never overtakes an earlier one.
            outbox.offerLast(if (body == null) bytes else bytes + body)
        }

        /** Answers one request; false closes the connection. */
        private fun answer(request: Request): Boolean {
            if (request.method == "OPTIONS") {
                reply(request, "200 OK", listOf("Public" to "OPTIONS, DESCRIBE, SETUP, PLAY, PAUSE, TEARDOWN, GET_PARAMETER, SET_PARAMETER"))
                return true
            }
            if (!access.open && !authorized(request)) {
                reply(request, "401 Unauthorized", listOf("WWW-Authenticate" to "Digest realm=\"$REALM\", nonce=\"$nonce\", algorithm=MD5"))
                return true
            }
            if (!pathMatches(request.uri)) {
                reply(request, "404 Not Found")
                return true
            }
            when (request.method) {
                "DESCRIBE" -> {
                    val sdp = describe() ?: run {
                        reply(request, "503 Service Unavailable", listOf("Retry-After" to "1"))
                        return true
                    }
                    val base = request.uri.substringBefore('?').trimEnd('/') + "/"
                    reply(request, "200 OK", listOf("Content-Base" to base, "Content-Type" to "application/sdp"), sdp.toByteArray(Charsets.UTF_8))
                }
                "SETUP" -> {
                    val transport = request.header("Transport").orEmpty()
                    if (!transport.contains("TCP", ignoreCase = true) || !transport.contains("interleaved", ignoreCase = true)) {
                        reply(request, "461 Unsupported Transport")
                        return true
                    }
                    val channels = Regex("interleaved=(\\d+)(?:-(\\d+))?").find(transport)
                    rtpChannel = channels?.groupValues?.get(1)?.toIntOrNull()?.coerceIn(0, 254) ?: 0
                    val rtcpChannel = channels?.groupValues?.get(2)?.toIntOrNull() ?: (rtpChannel + 1)
                    val id = session ?: hex(ByteArray(8).also(random::nextBytes)).also { session = it }
                    reply(
                        request,
                        "200 OK",
                        listOf(
                            "Transport" to "RTP/AVP/TCP;unicast;interleaved=$rtpChannel-$rtcpChannel;ssrc=%08X".format(Locale.ROOT, ssrc),
                            "Session" to "$id;timeout=$SESSION_TIMEOUT_S",
                        ),
                    )
                }
                "PLAY" -> {
                    val id = session
                    if (id == null || request.header("Session")?.substringBefore(';')?.trim() != id) {
                        reply(request, "454 Session Not Found")
                        return true
                    }
                    if (!playing && viewers >= MAX_VIEWERS) {
                        reply(request, "453 Not Enough Bandwidth")
                        return true
                    }
                    reply(request, "200 OK", listOf("Session" to id, "Range" to "npt=0.000-"))
                    startPlaying()
                }
                "PAUSE" -> {
                    paused = true
                    dropFrames()
                    reply(request, "200 OK", listOfNotNull(session?.let { "Session" to it }))
                }
                "GET_PARAMETER", "SET_PARAMETER" -> reply(request, "200 OK", listOfNotNull(session?.let { "Session" to it }))
                "TEARDOWN" -> {
                    playing = false
                    reply(request, "200 OK")
                    outbox.offerLast(STOP)
                    return false
                }
                else -> reply(request, "405 Method Not Allowed", listOf("Allow" to "OPTIONS, DESCRIBE, SETUP, PLAY, PAUSE, TEARDOWN, GET_PARAMETER, SET_PARAMETER"))
            }
            return true
        }

        /** PLAY, the first time or after PAUSE: the frames since the last keyframe at once, then live ones. */
        private fun startPlaying() = synchronized(group) {
            dropFrames()
            val replay = if (groupComplete && group.isNotEmpty()) group.toList() else null
            replay?.forEach { frame ->
                queuedFrames.incrementAndGet()
                outbox.offerLast(frame)
            }
            needKeyFrame = replay == null
            paused = false
            playing = true
        }

        private fun pathMatches(uri: String): Boolean {
            val withoutQuery = uri.substringBefore('?')
            val pathPart = if (withoutQuery.startsWith("rtsp://", ignoreCase = true)) {
                withoutQuery.substring(7).let { rest -> rest.indexOf('/').let { if (it < 0) "/" else rest.substring(it) } }
            } else {
                withoutQuery
            }
            return pathPart == path || pathPart.startsWith("$path/") || pathPart == "*"
        }

        private fun authorized(request: Request): Boolean {
            val header = request.header("Authorization") ?: return false
            if (!header.startsWith("Digest ", ignoreCase = true)) return false
            val fields = HashMap<String, String>()
            Regex("(\\w+)=(?:\"([^\"]*)\"|([^,\\s]+))").findAll(header.substring(7)).forEach { m ->
                fields[m.groupValues[1].lowercase(Locale.ROOT)] = m.groupValues[2].ifEmpty { m.groupValues[3] }
            }
            if (fields["username"] != access.username || fields["realm"] != REALM || fields["nonce"] != nonce) return false
            val uri = fields["uri"] ?: return false
            val ha1 = md5("${access.username}:$REALM:${access.password}")
            val ha2 = md5("${request.method}:$uri")
            val qop = fields["qop"]
            val expected = if (qop != null) {
                md5("$ha1:$nonce:${fields["nc"].orEmpty()}:${fields["cnonce"].orEmpty()}:$qop:$ha2")
            } else {
                md5("$ha1:$nonce:$ha2")
            }
            return MessageDigest.isEqual(expected.toByteArray(), fields["response"].orEmpty().lowercase(Locale.ROOT).toByteArray())
        }
    }

    /** The session description, or null before the encoder's parameter sets are known. */
    private fun describe(): String? {
        val s = sps ?: return null
        val p = pps ?: return null
        val profile = if (s.size >= 4) "%02x%02x%02x".format(Locale.ROOT, s[1], s[2], s[3]) else "42e01f"
        return listOf(
            "v=0",
            "o=- $sessionVersion 1 IN IP4 0.0.0.0",
            "s=OrcaHandy Cam",
            "t=0 0",
            "a=control:*",
            "a=range:npt=0-",
            "m=video 0 RTP/AVP $PAYLOAD_TYPE",
            "c=IN IP4 0.0.0.0",
            "a=rtpmap:$PAYLOAD_TYPE H264/90000",
            "a=fmtp:$PAYLOAD_TYPE packetization-mode=1;profile-level-id=$profile;sprop-parameter-sets=${base64(s)},${base64(p)}",
            "a=control:track1",
            "",
        ).joinToString("\r\n")
    }

    internal companion object {
        const val REALM = "OrcaHandy Cam"
        const val PAYLOAD_TYPE = 96
        const val SESSION_TIMEOUT_S = 60
        const val MAX_VIEWERS = 8
        const val MAX_CONNECTIONS = 16
        const val BACKLOG = 16

        /** RTP payload per packet: fits an Ethernet or Wi-Fi frame with the headers. */
        const val MAX_PAYLOAD = 1400
        const val RTP_HEADER = 12
        const val FU_A = 28
        const val NAL_SPS = 7
        const val NAL_PPS = 8

        /** The group replayed to a new viewer, at most; past it the viewer waits for a keyframe. */
        const val MAX_GROUP_BYTES = 4 * 1024 * 1024
        const val MAX_GROUP_FRAMES = 120

        /** Frames queued for one viewer, at most (about 2 s at 30 fps). */
        const val MAX_QUEUED_FRAMES = 60
        const val READ_TICK_MS = 1_000
        val IDLE_TIMEOUT_NANOS = 65_000_000_000L
        const val MAX_LINE = 4_096
        const val MAX_HEADERS = 64
        const val MAX_BODY = 64 * 1024

        private val STOP = Any()

        fun nalType(nal: ByteArray): Int = if (nal.isEmpty()) -1 else nal[0].toInt() and 0x1F

        /** The NAL units of an Annex-B access unit, without their start codes. */
        fun splitAnnexB(data: ByteArray): List<ByteArray> {
            val starts = ArrayList<Int>() // index of the first byte after each start code
            var i = 0
            while (i + 2 < data.size) {
                if (data[i].toInt() == 0 && data[i + 1].toInt() == 0) {
                    if (data[i + 2].toInt() == 1) {
                        starts += i + 3
                        i += 3
                        continue
                    }
                    if (i + 3 < data.size && data[i + 2].toInt() == 0 && data[i + 3].toInt() == 1) {
                        starts += i + 4
                        i += 4
                        continue
                    }
                }
                i++
            }
            if (starts.isEmpty()) return if (data.isNotEmpty()) listOf(data.copyOf()) else emptyList()
            val nals = ArrayList<ByteArray>(starts.size)
            for (k in starts.indices) {
                var end = if (k + 1 < starts.size) starts[k + 1] - 3 else data.size
                // A 4-byte start code leaves one more zero behind; trailing zeros are never NAL data.
                while (end > starts[k] && data[end - 1].toInt() == 0) end--
                if (end > starts[k]) nals += data.copyOfRange(starts[k], end)
            }
            return nals
        }

        fun md5(text: String): String = hex(MessageDigest.getInstance("MD5").digest(text.toByteArray(Charsets.UTF_8)))

        fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(Locale.ROOT, it) }

        /** Standard Base64 (java.util.Base64 needs Android 8; Cam runs on older phones). */
        fun base64(bytes: ByteArray): String {
            val table = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
            val out = StringBuilder((bytes.size + 2) / 3 * 4)
            var i = 0
            while (i < bytes.size) {
                val b0 = bytes[i].toInt() and 0xFF
                val b1 = if (i + 1 < bytes.size) bytes[i + 1].toInt() and 0xFF else 0
                val b2 = if (i + 2 < bytes.size) bytes[i + 2].toInt() and 0xFF else 0
                out.append(table[b0 ushr 2])
                out.append(table[((b0 and 3) shl 4) or (b1 ushr 4)])
                out.append(if (i + 1 < bytes.size) table[((b1 and 15) shl 2) or (b2 ushr 6)] else '=')
                out.append(if (i + 2 < bytes.size) table[b2 and 63] else '=')
                i += 3
            }
            return out.toString()
        }
    }
}
