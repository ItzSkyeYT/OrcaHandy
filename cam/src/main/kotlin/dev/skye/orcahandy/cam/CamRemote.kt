package dev.skye.orcahandy.cam

import android.content.Context
import dev.skye.orcahandy.camcore.remote.Json
import android.media.Image
import android.util.Log
import dev.skye.orcahandy.camcore.CamControls
import dev.skye.orcahandy.camcore.remote.NostrSignal
import dev.skye.orcahandy.camcore.remote.RemoteControl
import dev.skye.orcahandy.camcore.remote.RemoteRoom
import dev.skye.orcahandy.camcore.remote.SignalMessage
import java.io.Closeable
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.JavaI420Buffer
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.VideoFrame
import org.webrtc.VideoSource
import org.webrtc.VideoTrack

/** The ICE servers: public STUN to find the way out, and a TURN relay when one is set. */
internal fun iceServers(turnUrl: String, turnUser: String, turnPassword: String): List<PeerConnection.IceServer> =
    listOfNotNull(
        PeerConnection.IceServer.builder(listOf("stun:stun.l.google.com:19302", "stun:stun.cloudflare.com:3478")).createIceServer(),
        turnUrl.takeIf { it.startsWith("turn:") || it.startsWith("turns:") }?.let { url ->
            PeerConnection.IceServer.builder(url).setUsername(turnUser).setPassword(turnPassword).createIceServer()
        },
    )

/** An SdpObserver that only cares about success, or about the failure's words. */
private open class Sdp(private val ok: (SessionDescription?) -> Unit, private val failed: (String) -> Unit) : SdpObserver {
    override fun onCreateSuccess(description: SessionDescription) = ok(description)
    override fun onSetSuccess() = ok(null)
    override fun onCreateFailure(error: String?) = failed(error.orEmpty())
    override fun onSetFailure(error: String?) = failed(error.orEmpty())
}

/**
 * Cam reachable away from home (peer to peer and relays, no self-hosting needed): it waits in
 * its Nostr room ([NostrSignal], sealed with the pairing secret) and answers each paired viewer's
 * WebRTC offer. Its pictures (the pipeline's YUV frames, up to 20 a second) go to WebRTC, which
 * encodes them and adapts to the link; the data channel takes the same controls as the HTTP API
 * ([RemoteControl]). At most [MAX_VIEWERS] at once; the pictures only flow while one is connected.
 */
internal class CamRemote(
    private val context: Context,
    private val settings: CamSettings,
    private val controls: CamControls,
    /** Turns the pipeline's picture hook on (a function) or off (null). */
    private val setFrameTap: (((Image) -> Unit)?) -> Unit,
    /** How many viewers are connected through the internet now. */
    private val onViewers: (Int) -> Unit,
    /** Cam's own timelapses, asked for through the relays when the phone is away from home. */
    private val timelapse: dev.skye.orcahandy.camcore.CamTimelapse? = null,
) : Closeable {
    private val room = RemoteRoom(settings.password)
    /** Timelapse pictures take up to 10 s each: their own thread, so signalling never waits behind one. */
    private val timelapseWork = Executors.newSingleThreadExecutor { Thread(it, "cam-remote-timelapse").apply { isDaemon = true } }
    private val signal = NostrSignal(room, "cam", ::onSignal)
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "cam-remote").apply { isDaemon = true } }
    private val egl: EglBase = EglBase.create()
    private val factory: PeerConnectionFactory
    private val source: VideoSource
    private val track: VideoTrack
    /** The printer relay's pictures (Option 2), a track of their own; each viewer gets one track or the other. */
    private val relaySource: VideoSource
    private val relayTrack: VideoTrack
    /** Worker thread: the running printer relay, if any viewer asked for it, and whether it has a picture yet. */
    private var relay: CamPrinterRelay? = null
    private var relayReady = false
    /** Worker thread: relay requests waiting for its first picture (or its failure): the session and request id. */
    private val relayWaiting = ArrayList<Pair<Session, Int>>()
    private val sessions = ConcurrentHashMap<String, Session>()
    /** Worker thread: candidates for links not made yet (their offer still on its way). */
    private val earlyIce = HashMap<String, ArrayList<IceCandidate>>()
    @Volatile private var latestJpeg: ByteArray? = null
    private var lastJpegAt = 0L

    init {
        PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(context.applicationContext).createInitializationOptions())
        factory = PeerConnectionFactory.builder()
            .setVideoEncoderFactory(DefaultVideoEncoderFactory(egl.eglBaseContext, true, true))
            .setVideoDecoderFactory(DefaultVideoDecoderFactory(egl.eglBaseContext))
            .createPeerConnectionFactory()
        source = factory.createVideoSource(false)
        track = factory.createVideoTrack("cam", source)
        source.capturerObserver.onCapturerStarted(true)
        relaySource = factory.createVideoSource(false)
        relayTrack = factory.createVideoTrack("printer", relaySource)
        relaySource.capturerObserver.onCapturerStarted(true)
    }

    /** Viewers connected through the internet now. */
    val viewers: Int get() = sessions.values.count { it.connected && it.wantsVideo }

    /** Motion alerts (#45): until when a paired phone wants them, and whether it says the printer is printing. */
    @Volatile private var alertsUntil = 0L
    @Volatile private var printerPrinting = false

    /** How sensitive the motion check is, as the last phone that asked for alerts wants it. */
    @Volatile var alertSensitivity: String = "normal"
        private set

    /** A paired phone asked for motion alerts lately, and the printer isn't printing. */
    val alertsWanted: Boolean get() = System.currentTimeMillis() < alertsUntil && !printerPrinting

    /** A phone asked for a test alert: the next picture goes to it as one ([sendMotion] with test = true). */
    @Volatile var testAlertWanted = false

    /** Sends a motion alert with its picture to the paired phones, through the relays ("motion_test" for a test). */
    fun sendMotion(jpeg: ByteArray, test: Boolean = false) {
        worker.execute {
            val message = SignalMessage(if (test) "motion_test" else "motion", "cam", java.util.UUID.randomUUID().toString(), System.currentTimeMillis(), picture = android.util.Base64.encodeToString(jpeg, android.util.Base64.NO_WRAP))
            val sent = signal.send(message)
            Log.i(TAG, "motion alert (${jpeg.size} bytes) ${if (sent) "sent" else "waiting for a relay"}")
        }
    }

    fun start() = signal.start()

    /** The power problem to tell the phones about (null: none), and whether a phone has heard it. */
    private var power: SignalMessage? = null
    private var powerSent = false

    /**
     * The Cam's power went wrong (or right again): told once per problem to the phones that want alerts,
     * printing or not; with no phone listening now, to the next one that asks.
     */
    fun reportPower(problem: String?, battery: Int?) {
        worker.execute {
            if (problem == power?.problem) return@execute
            power = problem?.let { SignalMessage("power", "cam", java.util.UUID.randomUUID().toString(), System.currentTimeMillis(), problem = it, battery = battery) }
            powerSent = false
            Log.i(TAG, "power: ${problem ?: "fine"}${battery?.let { ", battery $it %" } ?: ""}")
            sendPower()
        }
    }

    /** Worker thread. */
    private fun sendPower() {
        val message = power ?: return
        if (powerSent || System.currentTimeMillis() >= alertsUntil) return
        powerSent = signal.send(message)
        if (powerSent) Log.i(TAG, "power alert sent: ${message.problem}")
    }

    private fun onSignal(message: SignalMessage) {
        worker.execute { handleSignal(message) }
    }

    private fun handleSignal(message: SignalMessage) {
        when (message.type) {
            // A viewer asks whether this Cam is there: say so, it then sends its offer.
            "hello" -> signal.send(SignalMessage("hello", "cam", message.session, System.currentTimeMillis()))
            "offer" -> message.sdp?.let { offer ->
                val existing = sessions[message.session]
                if (existing != null && existing.offerSdp == offer) {
                    // The viewer sends its offer again until the answer reaches it. Over slow relays (mobile
                    // data, 8 Dec: 4.5 s) it came again first, and a new link replaced the one already
                    // answered, so the two ends never matched. The same offer gets the same answer.
                    existing.answerSdp?.let { signal.send(SignalMessage("answer", "cam", message.session, System.currentTimeMillis(), sdp = it)) }
                } else {
                    answer(message.session, offer)
                }
            }
            "ice" -> message.candidate?.let { text ->
                val candidate = IceCandidate(message.sdpMid, message.sdpMLineIndex ?: 0, text)
                val session = sessions[message.session]
                when {
                    session == null -> {
                        // Relays don't keep order: a candidate can come before its offer. Kept for it.
                        if (earlyIce.size > 8) earlyIce.clear()
                        earlyIce.getOrPut(message.session) { ArrayList() }.let { if (it.size < MAX_PENDING_ICE) it += candidate }
                    }
                    session.remoteSet -> session.peer?.addIceCandidate(candidate)
                    session.pendingIce.size < MAX_PENDING_ICE -> session.pendingIce += candidate
                }
            }
            "bye" -> dropSession(message.session)
            // A phone wants motion alerts for a while; it says so again every few minutes.
            "alerts" -> {
                alertsUntil = System.currentTimeMillis() + ALERTS_LEASE_MS
                if (printerPrinting != (message.printing == true)) Log.i(TAG, "motion alerts: the printer is ${if (message.printing == true) "printing" else "idle"}")
                printerPrinting = message.printing == true
                message.sensitivity?.let { alertSensitivity = it }
                // The open power problem goes with each wish: a phone offline when it was first sent hears it now
                // (phones drop repeats by the message's own send time).
                powerSent = false
                sendPower()
            }
            // The phone is away from home and its print wants a timelapse picture: taken here, the count goes back.
            "timelapse_frame" -> message.job?.let { job ->
                val store = timelapse ?: return@let
                timelapseWork.execute {
                    val taken = store.frames(job)
                    val count = store.status().firstOrNull { it.id == job }?.pictures ?: 0
                    Log.i(TAG, "timelapse picture through the relays: ${if (taken) "taken" else "not taken"}, $count")
                    signal.send(SignalMessage("timelapse_count", "cam", message.session, System.currentTimeMillis(), job = job, count = count))
                }
            }
            // The print ended while the phone was away: the video is made now, ready when it is home.
            "timelapse_finish" -> message.job?.let { job ->
                val store = timelapse ?: return@let
                timelapseWork.execute { store.finish(job) }
            }
            // A phone tries its alerts: the picture of now comes back as a test alert.
            "alerts_test" -> {
                testAlertWanted = true
                Log.i(TAG, "motion alerts: a test asked for")
            }
            // A phone turned its alerts off: stop looking now (another phone's next wish starts it again).
            "alerts_off" -> {
                alertsUntil = 0L
                Log.i(TAG, "motion alerts: turned off by a phone")
            }
        }
    }

    private fun answer(sessionId: String, offer: String) {
        dropSession(sessionId)
        dropDeadSessions()
        // Every viewer here holds the pairing secret: when all places are taken, the newest asker wins
        // over the oldest link (before 8 Dec, three dead links locked everyone out until Cam restarted).
        while (sessions.size >= MAX_VIEWERS) {
            val oldest = sessions.values.minByOrNull { it.startedAt } ?: break
            Log.i(TAG, "remote viewer ${oldest.id.take(6)} let go for a new one ($MAX_VIEWERS places)")
            dropSession(oldest.id)
        }
        val session = Session(sessionId, offer)
        earlyIce.remove(sessionId)?.let { session.pendingIce += it }
        val config = PeerConnection.RTCConfiguration(iceServers(settings.turnUrl, settings.turnUser, settings.turnPassword)).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
        }
        val peer = factory.createPeerConnection(config, session) ?: return
        session.peer = peer
        // Start from a sharper guess than WebRTC's own (320x180 for the first seconds, 1280x720 only after
        // about 20 s, 8 Dec); it still comes down on a slow network within a second or two.
        runCatching { peer.setBitrate(START_MIN_BPS, START_BPS, START_MAX_BPS) }.onFailure { Log.w(TAG, "start bitrate not set: ${it.message}") }
        sessions[sessionId] = session
        // A link for the timelapses alone asks for no picture (20 Dec): none is sent, and the camera isn't woken for it.
        if (session.wantsVideo) session.sender = peer.addTrack(track, listOf("cam"))
        peer.setRemoteDescription(
            Sdp({
                // Candidates that came early can only be added now that the offer is set.
                worker.execute {
                    session.remoteSet = true
                    session.pendingIce.forEach { peer.addIceCandidate(it) }
                    session.pendingIce.clear()
                }
                peer.createAnswer(
                    Sdp({ description ->
                        description ?: return@Sdp
                        peer.setLocalDescription(Sdp({
                            session.answerSdp = description.description
                            signal.send(SignalMessage("answer", "cam", sessionId, System.currentTimeMillis(), sdp = description.description))
                        }, { Log.w(TAG, "answer not set: $it") }), description)
                    }, { Log.w(TAG, "no answer: $it") }),
                    MediaConstraints(),
                )
            }, { Log.w(TAG, "offer refused: $it") }),
            SessionDescription(SessionDescription.Type.OFFER, offer),
        )
        updateTap()
    }

    /**
     * Links that will never carry a picture: never connected within [CONNECT_WITHIN_MS] (the viewer
     * left, or no network path was found), or dropped for longer than [DROPPED_FOR_MS]. WebRTC does
     * not always end such a link by itself, and each one held a viewer's place.
     */
    private fun dropDeadSessions() {
        val now = System.currentTimeMillis()
        val dead = sessions.values.filter { s ->
            if (s.connected) false
            else if (s.everConnected) now - s.lastChangeAt > DROPPED_FOR_MS
            else now - s.startedAt > CONNECT_WITHIN_MS
        }
        for (s in dead) {
            Log.i(TAG, "remote viewer ${s.id.take(6)} dropped: ${if (s.everConnected) "gone" else "never connected"}")
            dropSession(s.id)
        }
        if (dead.isNotEmpty()) updateTap()
    }

    private fun updateTap() {
        // The camera only while someone watches it: a viewer on the printer relay doesn't need it.
        setFrameTap(if (sessions.values.none { !it.onRelay && it.wantsVideo }) null else ::feed)
        onViewers(viewers)
    }

    // ------------------------------------------------------------------ the printer relay (Option 2)

    /**
     * Worker thread. A viewer's `{"id":n,"op":"relay","source":"printer","host":..,"serial":..,"code":..,
     * "pin":..}` switches its video to the printer's camera, relayed from here; `"source":"camera"` back to
     * the Cam's own. Answered once the relay has a picture (or with its reason when it can't); a relay that
     * stops later says so to its viewers (`{"event":"relay_stopped","reason":..}`), who get the Cam's own
     * picture meanwhile. The code is held only while the relay runs.
     */
    private fun handleRelay(session: Session, request: Map<*, *>) {
        val id = (request["id"] as? Number)?.toInt() ?: return
        fun reply(ok: Boolean, reason: String? = null) =
            session.sendText(Json.write(linkedMapOf<String, Any?>("id" to id, "ok" to ok) + (reason?.let { mapOf("reason" to it) } ?: emptyMap())))
        when (request["source"]) {
            "camera" -> {
                leaveRelay(session)
                reply(true)
            }
            "printer" -> {
                val host = (request["host"] as? String)?.trim().orEmpty()
                val serial = (request["serial"] as? String)?.trim().orEmpty()
                val code = (request["code"] as? String).orEmpty()
                if (host.isEmpty() || serial.isEmpty() || code.isEmpty()) return reply(false, "missing printer details")
                if (!CamPrinterRelay.available) return reply(false, "Android too old to relay the printer's camera")
                val target = RelayTarget(host, serial, code, (request["pin"] as? String)?.takeIf { it.isNotBlank() })
                val running = relay
                if (running == null || running.target != target) {
                    // The asker isn't told its old relay stopped: it is the one starting the new one.
                    session.onRelay = false
                    running?.let { stopRelay("another printer was asked for") }
                    relayReady = false
                    relay = CamPrinterRelay(
                        context,
                        egl.eglBaseContext,
                        relaySource.capturerObserver,
                        target,
                        onFirstPicture = { worker.execute { onRelayPicture() } },
                        onStopped = { reason -> worker.execute { if (relay?.target == target) stopRelay(reason) } },
                    ).also { it.start() }
                }
                session.onRelay = true
                session.sender?.setTrack(relayTrack, false)
                if (relayReady) reply(true) else relayWaiting += session to id
                updateTap()
            }
            else -> reply(false, "unknown source")
        }
    }

    private fun onRelayPicture() {
        relayReady = true
        relayWaiting.forEach { (session, id) -> session.sendText(Json.write(linkedMapOf<String, Any?>("id" to id, "ok" to true))) }
        relayWaiting.clear()
    }

    /** Worker thread: the relay ended (failed, or for another printer): its viewers back on the Cam's own picture. */
    private fun stopRelay(reason: String) {
        relay?.close()
        relay = null
        relayReady = false
        relayWaiting.forEach { (session, id) ->
            session.sendText(Json.write(linkedMapOf<String, Any?>("id" to id, "ok" to false, "reason" to reason)))
        }
        relayWaiting.clear()
        sessions.values.filter { it.onRelay }.forEach { session ->
            session.onRelay = false
            // The news first: the viewer leaves for Bambu Cloud before any of this phone's own picture reaches it.
            session.sendText(Json.write(linkedMapOf<String, Any?>("event" to "relay_stopped", "reason" to reason)))
            session.sender?.setTrack(track, false)
        }
        updateTap()
    }

    /** Worker thread: a viewer's session ends; off the relay first, so the relay's code goes with its last viewer. */
    private fun dropSession(id: String) {
        val session = sessions[id] ?: return
        leaveRelay(session)
        sessions.remove(id)?.close()
    }

    /** Worker thread: one viewer off the relay; the relay (and the code it holds) ends with its last viewer. */
    private fun leaveRelay(session: Session) {
        if (!session.onRelay) return
        session.onRelay = false
        session.sender?.setTrack(track, false)
        relayWaiting.removeAll { it.first === session }
        if (sessions.values.none { it.onRelay }) {
            relay?.close()
            relay = null
            relayReady = false
        }
        updateTap()
    }

    /** One picture from the pipeline (camera thread): copied into WebRTC's I420, and now and then kept as a JPEG for snapshots. */
    // How the pictures reach the link, logged every 10 s while someone watches (camera thread).
    private var fedSince = 0L
    private var fedCount = 0
    private var fedNanos = 0L

    private fun feed(image: Image) {
        val began = System.nanoTime()
        if (fedSince == 0L) fedSince = began
        val width = image.width and 1.inv()
        val height = image.height and 1.inv()
        val buffer = pooledI420(width, height)
        val planes = image.planes
        copyPlane(planes[0].buffer, planes[0].rowStride, planes[0].pixelStride, buffer.dataY, buffer.strideY, width, height)
        copyPlane(planes[1].buffer, planes[1].rowStride, planes[1].pixelStride, buffer.dataU, buffer.strideU, width / 2, height / 2)
        copyPlane(planes[2].buffer, planes[2].rowStride, planes[2].pixelStride, buffer.dataV, buffer.strideV, width / 2, height / 2)
        val frame = VideoFrame(buffer, 0, System.nanoTime())
        source.capturerObserver.onFrameCaptured(frame)
        frame.release()
        val now = System.nanoTime()
        if (now - lastJpegAt > SNAPSHOT_EVERY_NS) {
            lastJpegAt = now
            // The copy here, the compression off the camera thread (as the pipeline's own JPEGs, 9 Dec).
            val width = image.width
            val height = image.height
            CamPipeline.toNv21(image)?.let { nv21 -> worker.execute { CamPipeline.compressNv21(nv21, width, height)?.let { latestJpeg = it } } }
        }
        fedCount++
        fedNanos += System.nanoTime() - began
        if (now - fedSince >= 10_000_000_000L) {
            Log.i(TAG, "remote link: ${fedCount * 10 / 100.0} pictures/s fed at ${width}x$height, ${fedNanos / fedCount / 1_000_000} ms each")
            fedSince = now
            fedCount = 0
            fedNanos = 0
        }
    }

    /**
     * I420 pictures from a few reused direct buffers: a fresh 1.4 MB buffer per 1280x720 picture was
     * a good part of the 30 ms each one took. WebRTC hands a buffer back once it is done with it.
     */
    private val i420Pool = java.util.concurrent.ConcurrentLinkedQueue<ByteBuffer>()

    private fun pooledI420(width: Int, height: Int): JavaI420Buffer {
        val chromaWidth = (width + 1) / 2
        val chromaHeight = (height + 1) / 2
        val lumaSize = width * height
        val chromaSize = chromaWidth * chromaHeight
        val size = lumaSize + 2 * chromaSize
        var backing = i420Pool.poll()
        while (backing != null && backing.capacity() != size) backing = i420Pool.poll()
        val whole = backing ?: ByteBuffer.allocateDirect(size)
        fun slice(from: Int, length: Int): ByteBuffer {
            val view = whole.duplicate()
            view.clear()
            view.position(from)
            view.limit(from + length)
            return view.slice()
        }
        return JavaI420Buffer.wrap(
            width, height,
            slice(0, lumaSize), width,
            slice(lumaSize, chromaSize), chromaWidth,
            slice(lumaSize + chromaSize, chromaSize), chromaWidth,
        ) { if (i420Pool.size < 4) i420Pool.offer(whole) }
    }

    // Kept between pictures (camera thread only): a new array per row and a ByteBuffer.put per byte
    // held the remote link to 6 to 10 pictures a second at 1280x720 (measured 8 Dec).
    private var rowBuffer = ByteArray(0)
    private var packedBuffer = ByteArray(0)

    private fun copyPlane(from: ByteBuffer, rowStride: Int, pixelStride: Int, to: ByteBuffer, toStride: Int, width: Int, height: Int) {
        if (rowBuffer.size < rowStride) rowBuffer = ByteArray(rowStride)
        if (packedBuffer.size < width) packedBuffer = ByteArray(width)
        val row = rowBuffer
        val packed = packedBuffer
        for (y in 0 until height) {
            from.position(y * rowStride)
            val length = minOf(rowStride, from.remaining())
            from.get(row, 0, length)
            to.position(y * toStride)
            if (pixelStride == 1) {
                to.put(row, 0, width)
            } else {
                // The last row of an interleaved plane can stop short of a full stride.
                val count = minOf(width, (length + pixelStride - 1) / pixelStride)
                for (x in 0 until count) packed[x] = row[x * pixelStride]
                to.put(packed, 0, count)
            }
        }
    }

    /** One viewer's link: its peer connection, its control channel, and its state. */
    private inner class Session(val id: String, val offerSdp: String) : PeerConnection.Observer {
        var peer: PeerConnection? = null
        @Volatile var answerSdp: String? = null
        /** Worker thread: candidates from the viewer, kept until the offer is set. */
        var remoteSet = false
        val pendingIce = ArrayList<IceCandidate>()
        @Volatile var connected = false
        @Volatile var everConnected = false
        val startedAt = System.currentTimeMillis()
        @Volatile var lastChangeAt = startedAt
        private var channel: DataChannel? = null
        /** Its video sender: the Cam's own track, or the printer relay's. */
        var sender: org.webrtc.RtpSender? = null
        /** Watching the printer relay (worker thread). */
        @Volatile var onRelay = false
        /**
         * Asks for a picture: its offer has video. OrcaHandy's link for fetching timelapses away from home has none
         * (20 Dec), so it isn't counted as a viewer and doesn't keep the camera on while it waits for a video.
         */
        val wantsVideo = "m=video" in offerSdp

        fun sendText(text: String) {
            runCatching { channel?.send(DataChannel.Buffer(ByteBuffer.wrap(text.toByteArray()), false)) }
        }

        override fun onIceCandidate(candidate: IceCandidate) {
            signal.send(
                SignalMessage("ice", "cam", id, System.currentTimeMillis(), candidate = candidate.sdp, sdpMid = candidate.sdpMid, sdpMLineIndex = candidate.sdpMLineIndex),
            )
        }

        override fun onConnectionChange(state: PeerConnection.PeerConnectionState) {
            lastChangeAt = System.currentTimeMillis()
            Log.i(TAG, "remote viewer ${id.take(6)}: ${state.name.lowercase()}")
            when (state) {
                PeerConnection.PeerConnectionState.CONNECTED -> {
                    connected = true
                    everConnected = true
                }
                PeerConnection.PeerConnectionState.FAILED, PeerConnection.PeerConnectionState.CLOSED,
                PeerConnection.PeerConnectionState.DISCONNECTED -> {
                    connected = false
                    if (state != PeerConnection.PeerConnectionState.DISCONNECTED) {
                        worker.execute { dropSession(id) }
                    }
                }
                else -> Unit
            }
            worker.execute { updateTap() }
        }

        override fun onDataChannel(dataChannel: DataChannel) {
            channel = dataChannel
            dataChannel.registerObserver(object : DataChannel.Observer {
                override fun onBufferedAmountChange(previousAmount: Long) = Unit
                override fun onStateChange() = Unit
                override fun onMessage(buffer: DataChannel.Buffer) {
                    if (buffer.binary) return
                    val bytes = ByteArray(buffer.data.remaining()).also { buffer.data.get(it) }
                    val text = String(bytes, Charsets.UTF_8)
                    worker.execute {
                        // The printer relay needs this viewer's own video sender: handled here, not by RemoteControl.
                        val parsed = runCatching { Json.parse(text) as? Map<*, *> }.getOrNull()
                        if (parsed?.get("op") == "relay") return@execute handleRelay(this@Session, parsed)
                        RemoteControl.handle(
                            text,
                            controls,
                            snapshot = { latestJpeg },
                            sendText = { answer -> dataChannel.send(DataChannel.Buffer(ByteBuffer.wrap(answer.toByteArray()), false)) },
                            sendPart = { part -> dataChannel.send(DataChannel.Buffer(ByteBuffer.wrap(part), true)) },
                            // Its timelapses' videos, away from home (19 Dec).
                            timelapse = timelapse,
                        )
                    }
                }
            })
        }

        override fun onSignalingChange(state: PeerConnection.SignalingState) = Unit
        override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) = Unit
        override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit
        override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) = Unit
        override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>) = Unit
        override fun onAddStream(stream: MediaStream) = Unit
        override fun onRemoveStream(stream: MediaStream) = Unit
        override fun onRenegotiationNeeded() = Unit
        override fun onAddTrack(receiver: RtpReceiver, streams: Array<out MediaStream>) = Unit

        fun close() {
            connected = false
            runCatching { channel?.close() }
            runCatching { peer?.close() }
            runCatching { peer?.dispose() }
            peer = null
        }
    }

    override fun close() {
        signal.close()
        timelapseWork.shutdown()
        worker.execute {
            relay?.close()
            relay = null
            sessions.values.forEach { it.close() }
            sessions.clear()
            setFrameTap(null)
            runCatching { relaySource.capturerObserver.onCapturerStopped() }
            runCatching { relayTrack.dispose() }
            runCatching { relaySource.dispose() }
            runCatching { source.capturerObserver.onCapturerStopped() }
            runCatching { track.dispose() }
            runCatching { source.dispose() }
            runCatching { factory.dispose() }
            runCatching { egl.release() }
        }
        worker.shutdown()
    }

    private companion object {
        const val TAG = "CamRemote"
        const val MAX_VIEWERS = 3

        /** A phone's wish for motion alerts lasts this long; it says it again every 10 minutes. */
        const val ALERTS_LEASE_MS = 30 * 60 * 1000L
        const val MAX_PENDING_ICE = 40
        const val START_MIN_BPS = 150_000
        const val START_BPS = 2_000_000
        const val START_MAX_BPS = 6_000_000
        const val SNAPSHOT_EVERY_NS = 2_000_000_000L
        /** A viewer's offer is resent for 45 s; a link not up well after that never will be. */
        const val CONNECT_WITHIN_MS = 60_000L
        const val DROPPED_FOR_MS = 30_000L
    }
}
