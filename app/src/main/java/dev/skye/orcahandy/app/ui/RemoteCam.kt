package dev.skye.orcahandy.app.ui

import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.core.log.logFailure
import dev.skye.orcahandy.core.log.Redact
import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import android.graphics.SurfaceTexture
import android.view.TextureView
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.viewinterop.AndroidView
import dev.skye.orcahandy.camcore.CamPairing
import dev.skye.orcahandy.camcore.CamStatus
import dev.skye.orcahandy.camcore.Pairing
import dev.skye.orcahandy.camcore.remote.Json
import dev.skye.orcahandy.camcore.remote.NostrSignal
import dev.skye.orcahandy.camcore.remote.RemoteControl
import dev.skye.orcahandy.camcore.remote.RemoteRoom
import dev.skye.orcahandy.camcore.remote.SignalMessage
import dev.skye.orcahandy.core.camera.CustomCamera
import java.io.Closeable
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.MediaStreamTrack
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.EglRenderer
import org.webrtc.GlRectDrawer
import org.webrtc.VideoTrack

/** One WebRTC set-up for the whole app: the GL context the pictures are drawn with, and the factory. */
internal object RemoteVideo {
    val egl: EglBase by lazy { EglBase.create() }
    private var factory: PeerConnectionFactory? = null

    @Synchronized
    fun factory(context: Context): PeerConnectionFactory = factory ?: run {
        PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(context.applicationContext).createInitializationOptions())
        PeerConnectionFactory.builder()
            .setVideoEncoderFactory(DefaultVideoEncoderFactory(egl.eglBaseContext, true, true))
            .setVideoDecoderFactory(DefaultVideoDecoderFactory(egl.eglBaseContext))
            .createPeerConnectionFactory()
            .also { factory = it }
    }

    /**
     * Public STUN to find the way out of each network, and the Cam's own TURN relay when its pairing
     * code gave one (both ends can then relay through it where no direct link can be made).
     */
    fun iceServers(pairing: Pairing?, own: dev.skye.orcahandy.core.camera.TurnRelay? = null): List<PeerConnection.IceServer> = listOfNotNull(
        PeerConnection.IceServer.builder(listOf("stun:stun.l.google.com:19302", "stun:stun.cloudflare.com:3478")).createIceServer(),
        // OrcaHandy's own relay (Settings > Cameras), then the Cam's, when it differs.
        own?.let { PeerConnection.IceServer.builder(it.url).setUsername(it.user).setPassword(it.password).createIceServer() },
        pairing?.turnUrl?.takeIf { it.isNotEmpty() && it != own?.url }?.let { url ->
            PeerConnection.IceServer.builder(url).setUsername(pairing.turnUser).setPassword(pairing.turnPassword).createIceServer()
        },
    )
}

private class Sdp(private val ok: (SessionDescription?) -> Unit, private val failed: (String) -> Unit) : SdpObserver {
    override fun onCreateSuccess(description: SessionDescription) = ok(description)
    override fun onSetSuccess() = ok(null)
    override fun onCreateFailure(error: String?) = failed(error.orEmpty())
    override fun onSetFailure(error: String?) = failed(error.orEmpty())
}

/**
 * Watching and steering an OrcaHandy Cam from anywhere (peer to peer and relays, no
 * self-hosting): it finds the Cam in its Nostr room (sealed with the pairing secret, the camera's
 * password here), offers a WebRTC link, and gets the video, the controls and snapshots over it.
 */
class RemoteCamSession(
    context: Context,
    camera: CustomCamera,
    /** False: a link for the Cam's timelapses only, no picture asked for, so the Cam sends none. */
    private val video: Boolean = true,
) : Closeable {
    enum class State { FINDING, CONNECTING, CONNECTED, FAILED }

    private val appContext = context.applicationContext
    private val id = buildString { val r = SecureRandom(); repeat(16) { append("0123456789abcdef"[r.nextInt(16)]) } }
    private val room = RemoteRoom(camera.password)
    /** The Cam's whole pairing code, when it was kept: its relays and TURN relay. */
    private val pairing: Pairing? = camera.pairing.takeIf { it.isNotEmpty() }?.let(CamPairing::parse)?.takeIf { it.password == camera.password }
    // The Cam's own relays first, then the shared defaults: a message on any relay it listens to is enough.
    private val signal = NostrSignal(room, "viewer", ::onSignal, relays = (pairing?.relays.orEmpty() + NostrSignal.DEFAULT_RELAYS).distinct())
    private val worker = Executors.newSingleThreadScheduledExecutor { Thread(it, "remote-cam").apply { isDaemon = true } }
    private var peer: PeerConnection? = null
    private var channel: DataChannel? = null

    /**
     * The control channel opens a moment after the link reports connected. A request sent before then
     * failed at once (the printer relay went straight to Bambu Cloud, the Cam never asked).
     */
    private val channelOpen = MutableStateFlow(false)

    private suspend fun awaitChannel(): Boolean =
        withTimeoutOrNull(CHANNEL_OPEN_WITHIN_MS) { channelOpen.first { it } } != null
    private var offer: String? = null
    @Volatile private var answered = false
    /** Worker thread: the Cam's candidates that came before its answer was set (relays don't keep order). */
    private var remoteSet = false
    private val pendingIce = ArrayList<IceCandidate>()
    @Volatile private var closed = false
    private val startedAt = System.currentTimeMillis()

    private val stateFlow = MutableStateFlow(State.FINDING)
    private val trackFlow = MutableStateFlow<VideoTrack?>(null)
    val state: StateFlow<State> = stateFlow
    val track: StateFlow<VideoTrack?> = trackFlow

    private val nextRequest = AtomicInteger(1)
    private val waiting = ConcurrentHashMap<Int, CompletableDeferred<Map<*, *>>>()
    private val pictures = ConcurrentHashMap<Int, CompletableDeferred<ByteArray>>()
    private val assembler = RemoteControl.Assembler()

    fun start() {
        Log.i(TAG, "remote Cam: looking for it through ${(pairing?.relays.orEmpty() + NostrSignal.DEFAULT_RELAYS).distinct().size} relays (pairing code kept: ${pairing != null}, TURN relay: ${!pairing?.turnUrl.isNullOrEmpty()})")
        signal.start()
        worker.execute(::createPeer)
    }

    private fun createPeer() {
        val ownRelay = runCatching { (appContext as dev.skye.orcahandy.app.OrcaHandyApplication).container.cameraStore.config.value.turnRelay }
            .logFailure(CAM_TAG, "remote Cam: reading the TURN relay setting").getOrNull()
        OrcaLog.i(
            CAM_TAG,
            "remote Cam: link set up (STUN, own TURN ${ownRelay?.url?.let { Redact.path(it) } ?: "none"}, " +
                "the Cam's TURN ${pairing?.turnUrl?.takeIf { it.isNotEmpty() }?.let { Redact.path(it) } ?: "none"})",
        )
        val config = PeerConnection.RTCConfiguration(RemoteVideo.iceServers(pairing, ownRelay)).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
        }
        val pc = RemoteVideo.factory(appContext).createPeerConnection(config, observer) ?: return fail("no WebRTC")
        peer = pc
        if (video) {
            val transceiver = pc.addTransceiver(MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO, RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.RECV_ONLY))
            // H.264 first: on a Galaxy S10+ Cam the hardware VP8 encoder dropped pictures ("no input buffers"),
            // about 10 a second. A Cam without H.264 answers with the next codec on the list.
            runCatching {
                val codecs = RemoteVideo.factory(appContext).getRtpReceiverCapabilities(MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO).codecs
                transceiver.setCodecPreferences(codecs.sortedBy { if (it.name.equals("H264", ignoreCase = true)) 0 else 1 })
            }.onFailure { Log.w(TAG, "remote Cam: codec order not set: ${it.message}") }
        }
        channel = pc.createDataChannel("control", DataChannel.Init()).also { it.registerObserver(channelObserver) }
        pc.createOffer(Sdp({ description ->
            description ?: return@Sdp
            pc.setLocalDescription(Sdp({
                offer = description.description
                worker.execute(::sendOffer)
            }, ::fail), description)
        }, ::fail), MediaConstraints())
    }

    /** The offer goes again every few seconds until the Cam answers (relays may still be connecting). */
    private fun sendOffer() {
        if (closed || answered) return
        if (System.currentTimeMillis() - startedAt > FIND_FOR_MS) return fail("not found")
        offer?.let { signal.send(SignalMessage("offer", "viewer", id, System.currentTimeMillis(), sdp = it)) }
        worker.schedule(::sendOffer, resendEveryMs, TimeUnit.MILLISECONDS)
    }

    private fun onSignal(message: SignalMessage) {
        if (message.session != id || closed) return
        worker.execute {
            val pc = peer ?: return@execute
            when (message.type) {
                "answer" -> if (!answered) {
                    answered = true
                    Log.i(TAG, "remote Cam: answered after ${System.currentTimeMillis() - startedAt} ms")
                    stateFlow.value = State.CONNECTING
                    pc.setRemoteDescription(Sdp({
                        worker.execute {
                            remoteSet = true
                            pendingIce.forEach { pc.addIceCandidate(it) }
                            pendingIce.clear()
                        }
                    }, ::fail), SessionDescription(SessionDescription.Type.ANSWER, message.sdp ?: return@execute))
                }
                "ice" -> message.candidate?.let {
                    val candidate = IceCandidate(message.sdpMid, message.sdpMLineIndex ?: 0, it)
                    if (remoteSet) pc.addIceCandidate(candidate) else if (pendingIce.size < 40) pendingIce += candidate
                }
                "bye" -> fail("the Cam stopped")
            }
        }
    }

    private fun fail(why: String) {
        if (closed) return
        Log.w(TAG, "remote Cam: $why")
        stateFlow.value = State.FAILED
    }

    private val observer = object : PeerConnection.Observer {
        override fun onIceCandidate(candidate: IceCandidate) {
            signal.send(SignalMessage("ice", "viewer", id, System.currentTimeMillis(), candidate = candidate.sdp, sdpMid = candidate.sdpMid, sdpMLineIndex = candidate.sdpMLineIndex))
        }

        override fun onConnectionChange(state: PeerConnection.PeerConnectionState) {
            Log.i(TAG, "remote Cam: link ${state.name.lowercase()} after ${System.currentTimeMillis() - startedAt} ms")
            when (state) {
                PeerConnection.PeerConnectionState.CONNECTED -> stateFlow.value = State.CONNECTED
                PeerConnection.PeerConnectionState.FAILED -> fail("the link failed")
                else -> Unit
            }
        }

        override fun onTrack(transceiver: RtpTransceiver) {
            (transceiver.receiver.track() as? VideoTrack)?.let { trackFlow.value = it }
        }

        override fun onSignalingChange(state: PeerConnection.SignalingState) = Unit
        override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) = Unit
        override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit
        override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) = Unit
        override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>) = Unit
        override fun onAddStream(stream: MediaStream) = Unit
        override fun onRemoveStream(stream: MediaStream) = Unit
        override fun onDataChannel(dataChannel: DataChannel) = Unit
        override fun onRenegotiationNeeded() = Unit
        override fun onAddTrack(receiver: RtpReceiver, streams: Array<out MediaStream>) = Unit
    }

    private val channelObserver = object : DataChannel.Observer {
        override fun onBufferedAmountChange(previousAmount: Long) = Unit
        override fun onStateChange() {
            val open = runCatching { channel?.state() == DataChannel.State.OPEN }.logFailure(CAM_TAG, "remote Cam: reading the control channel").getOrDefault(false)
            if (open != channelOpen.value) OrcaLog.i(CAM_TAG, "remote Cam: control channel ${if (open) "open" else "closed"} after ${System.currentTimeMillis() - startedAt} ms")
            channelOpen.value = open
        }
        override fun onMessage(buffer: DataChannel.Buffer) {
            val bytes = ByteArray(buffer.data.remaining()).also { buffer.data.get(it) }
            if (buffer.binary) {
                assembler.add(bytes)?.let { (requestId, jpeg) -> pictures.remove(requestId)?.complete(jpeg) }
                return
            }
            val reply = runCatching { Json.parse(String(bytes, Charsets.UTF_8)) as Map<*, *> }.logFailure(CAM_TAG, "remote Cam: reading a message from the Cam").getOrNull() ?: return
            // Unasked news from the Cam (the printer relay stopped): no id, an "event".
            if (reply["event"] != null) {
                eventFlow.tryEmit(reply)
                return
            }
            val requestId = (reply["id"] as? Number)?.toInt() ?: return
            waiting.remove(requestId)?.complete(reply)
            if (reply["ok"] == false) pictures.remove(requestId)?.completeExceptionally(IllegalStateException("no picture"))
        }
    }

    private val eventFlow = kotlinx.coroutines.flow.MutableSharedFlow<Map<*, *>>(extraBufferCapacity = 8)

    /** What the Cam says unasked, e.g. `{"event":"relay_stopped","reason":"..."}`. */
    val events: kotlinx.coroutines.flow.SharedFlow<Map<*, *>> = eventFlow

    /**
     * Option 2: asks the Cam to send the printer's camera on this link instead of its own,
     * reading it at home with [printer]'s address, serial, access code and pinned certificate. The code
     * travels only here, over the link's encryption, and the Cam keeps it only while it relays.
     * Null when the printer's picture is on; otherwise why not.
     */
    suspend fun relayPrinter(printer: dev.skye.orcahandy.core.lan.LanPrinterConfig): String? {
        val answer = request(
            "relay",
            "source" to "printer",
            "host" to printer.host,
            "serial" to printer.serial,
            "code" to printer.accessCode,
            "pin" to printer.certificateSha256,
            timeoutMs = RELAY_TIMEOUT_MS,
        ) ?: return "The Cam didn't answer".also { OrcaLog.w(CAM_TAG, "remote Cam: printer relay asked, no answer in ${RELAY_TIMEOUT_MS / 1000} s") }
        OrcaLog.i(CAM_TAG, "remote Cam: printer relay asked, ${if (answer["ok"] == true) "the Cam took it" else "refused: ${answer["reason"]}"}")
        return if (answer["ok"] == true) null else (answer["reason"] as? String ?: "The Cam couldn't relay the printer")
    }

    /** Sends a control ([RemoteControl]'s ops) and waits for its answer; null when there is none in time. */
    suspend fun request(op: String, vararg fields: Pair<String, Any?>): Map<*, *>? = request(op, *fields, timeoutMs = REQUEST_TIMEOUT_MS)

    private suspend fun request(op: String, vararg fields: Pair<String, Any?>, timeoutMs: Long): Map<*, *>? {
        if (!awaitChannel()) return null
        val requestId = nextRequest.getAndIncrement()
        val answer = CompletableDeferred<Map<*, *>>()
        waiting[requestId] = answer
        val sent = channel?.send(DataChannel.Buffer(ByteBuffer.wrap(RemoteControl.request(requestId, op, *fields).toByteArray()), false)) == true
        if (!sent) {
            waiting.remove(requestId)
            return null
        }
        return withTimeoutOrNull(timeoutMs) { answer.await() }.also { waiting.remove(requestId) }
    }

    suspend fun status(): CamStatus? = (request("status")?.get("status") as? Map<*, *>)?.let(RemoteControl::statusFrom)

    /** A fresh picture from the Cam (for the wall), or null. */
    suspend fun snapshot(): ByteArray? {
        if (!awaitChannel()) return null
        val requestId = nextRequest.getAndIncrement()
        val picture = CompletableDeferred<ByteArray>()
        pictures[requestId] = picture
        val sent = channel?.send(DataChannel.Buffer(ByteBuffer.wrap(RemoteControl.request(requestId, "snapshot").toByteArray()), false)) == true
        if (!sent) return null.also { pictures.remove(requestId) }
        return withTimeoutOrNull(REQUEST_TIMEOUT_MS) { runCatching { picture.await() }.logFailure(CAM_TAG, "remote Cam: waiting for a picture").getOrNull() }.also { pictures.remove(requestId) }
    }

    /**
     * One of the Cam's timelapse addresses over the link, as [camGet] at home, so a timelapse comes without being on the
     * same network: a video comes [length] bytes from [offset]. Null: no answer (an older Cam
     * says "unknown"), or the piece didn't come in time.
     */
    suspend fun getPart(path: String, offset: Long = 0, length: Int = RemoteControl.CHUNK_BYTES): RemotePart? {
        if (!awaitChannel()) return null
        val requestId = nextRequest.getAndIncrement()
        val answer = CompletableDeferred<Map<*, *>>()
        val piece = CompletableDeferred<ByteArray>()
        waiting[requestId] = answer
        pictures[requestId] = piece
        try {
            val asked = RemoteControl.request(requestId, "get", "path" to path, "offset" to offset, "length" to length)
            if (channel?.send(DataChannel.Buffer(ByteBuffer.wrap(asked.toByteArray()), false)) != true) return null
            val reply = withTimeoutOrNull(GET_TIMEOUT_MS) { answer.await() } ?: return null
            if (reply["ok"] != true) return null.also { OrcaLog.w(CAM_TAG, "remote Cam: \"${path.substringBefore('?')}\" refused (${reply["reason"]})") }
            val status = (reply["status"] as? Number)?.toInt() ?: 200
            val parts = (reply["parts"] as? Number)?.toInt() ?: return RemotePart(status, reply["body"] as? String, ByteArray(0), -1)
            val size = (reply["size"] as? Number)?.toLong() ?: -1
            if (parts == 0) return RemotePart(status, null, ByteArray(0), size)
            val bytes = withTimeoutOrNull(PIECE_TIMEOUT_MS) { runCatching { piece.await() }.getOrNull() } ?: return null
            return RemotePart(status, null, bytes, size)
        } finally {
            waiting.remove(requestId)
            pictures.remove(requestId)
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        OrcaLog.i(CAM_TAG, "remote Cam: link closed after ${System.currentTimeMillis() - startedAt} ms (${stateFlow.value.name.lowercase()})")
        runCatching { signal.send(SignalMessage("bye", "viewer", id, System.currentTimeMillis())) }
        worker.execute {
            runCatching { channel?.close() }
            runCatching { peer?.close() }
            runCatching { peer?.dispose() }
            peer = null
            signal.close()
        }
        worker.shutdown()
    }

    companion object {
        /** How often the offer goes again until answered; a debug test shortens it to stand in for slow relays. */
        @Volatile var resendEveryMs = 4_000L
        private const val TAG = "RemoteCam"
        private const val FIND_FOR_MS = 45_000L
        private const val REQUEST_TIMEOUT_MS = 8_000L
        /** A timelapse answer (the Cam reads its folders), and a video's piece of a megabyte through a slow relay. */
        private const val GET_TIMEOUT_MS = 20_000L
        private const val PIECE_TIMEOUT_MS = 90_000L
        private const val CHANNEL_OPEN_WITHIN_MS = 8_000L
        /** The relay: finding the printer (up to 8 s), its camera's setup and first picture (up to 20 s). */
        private const val RELAY_TIMEOUT_MS = 35_000L
    }
}

/**
 * One link per Cam, shared by its live view and the wall's pictures, and kept 60 s after the last
 * one lets go (a swipe away and back, or a quick look elsewhere, doesn't start over). A failed link is replaced on the next use,
 * even while others still hold it: they see it failed and ask again, and their release of the old
 * link no longer counts against the new one.
 */
/** A failed link is tried again after 5 s three times, then less and less often, every 2 minutes at most. */
internal fun retryDelayMs(attempt: Int): Long = when {
    attempt < 3 -> 5_000L
    else -> minOf(120_000L, 15_000L shl minOf(attempt - 3, 3))
}

object RemoteCams {
    @Volatile var appContext: Context? = null
    private class Entry(val session: RemoteCamSession) {
        var users = 0
        var closing: java.util.concurrent.ScheduledFuture<*>? = null
    }

    private val entries = HashMap<String, Entry>()
    private val timer = Executors.newSingleThreadScheduledExecutor { Thread(it, "remote-cams").apply { isDaemon = true } }

    /**
     * One link per Cam and [purpose]: the printer relay ("printer:<serial>") gets a link of its own, as the
     * Cam switches a link's whole video to the printer.
     */
    private fun key(camera: CustomCamera, purpose: String = "") = camera.id + ":" + camera.url + ":" + camera.password.hashCode() + ":" + purpose

    @Synchronized
    fun acquire(camera: CustomCamera, purpose: String = ""): RemoteCamSession? {
        val context = appContext ?: return null
        val key = key(camera, purpose)
        var entry = entries[key]
        if (entry != null && entry.session.state.value == RemoteCamSession.State.FAILED) {
            entry.closing?.cancel(false)
            entry.session.close()
            entries.remove(key)
            entry = null
        }
        val live = entry ?: Entry(RemoteCamSession(context, camera, video = purpose != TIMELAPSES).also { it.start() }).also {
            entries[key] = it
            OrcaLog.i(CAM_TAG, "remote Cam: link opened for ${camera.name.take(24)}${if (purpose.isEmpty()) "" else " ($purpose)"}")
            // Kept awake while the link lives (watched or kept ready), or Android freezes it off screen.
            dev.skye.orcahandy.app.CameraKeepAlive.hold(context, keepAliveName(camera, purpose))
        }
        live.closing?.cancel(false)
        live.closing = null
        live.users++
        return live.session
    }

    @Synchronized
    fun release(camera: CustomCamera, session: RemoteCamSession, purpose: String = "") {
        val key = key(camera, purpose)
        val entry = entries[key] ?: return
        if (entry.session !== session) return // an older link, already replaced and closed
        entry.users--
        if (entry.users > 0) return
        entry.closing = timer.schedule({
            synchronized(this) {
                if (entry.users <= 0 && entries[key] === entry) {
                    entries.remove(key)
                    OrcaLog.i(CAM_TAG, "remote Cam: link for ${camera.name.take(24)} idle, closed")
                    entry.session.close()
                    appContext?.let { dev.skye.orcahandy.app.CameraKeepAlive.release(it, keepAliveName(camera, purpose)) }
                }
            }
        }, if (purpose.startsWith("printer:")) RELAY_LINGER_S else LINGER_S, TimeUnit.SECONDS)
    }

    /** One keep-awake per link: a live view's and the timelapse fetch's of the same Cam let go of their own only. */
    private fun keepAliveName(camera: CustomCamera, purpose: String) = "cam link ${camera.id}" + if (purpose.isEmpty()) "" else " ($purpose)"

    /**
     * How long a link no view uses stays open: through a rotation or a switch to fullscreen. The printer
     * relay's is short, as the Cam holds the printer's access code only while it is watched.
     */
    private const val LINGER_S = 60L
    private const val RELAY_LINGER_S = 10L

    /** The link for a Cam's timelapses, away from home: no video on it. */
    private const val TIMELAPSES = "timelapses"
    private const val TIMELAPSES_CONNECT_MS = 45_000L

    /**
     * [block] with the Cam's timelapses through the internet, answered as [camGet] answers at home: a link of its
     * own, without video, held while [block] runs. Null when the Cam isn't reached in [TIMELAPSES_CONNECT_MS]. Blocking.
     */
    fun <T> withTimelapses(camera: CustomCamera, block: (get: (String) -> dev.skye.orcahandy.core.camera.HttpCameraClient.Response) -> T): T? {
        val session = acquire(camera, TIMELAPSES) ?: return null
        try {
            val connected = kotlinx.coroutines.runBlocking {
                withTimeoutOrNull(TIMELAPSES_CONNECT_MS) {
                    while (session.state.value != RemoteCamSession.State.CONNECTED) {
                        if (session.state.value == RemoteCamSession.State.FAILED) return@withTimeoutOrNull false
                        delay(250)
                    }
                    true
                }
            }
            if (connected != true) return null.also { OrcaLog.i(CAM_TAG, "remote Cam: ${camera.name.take(24)} not reached for its timelapses") }
            return block { path -> remoteResponse(session, path) }
        } finally {
            release(camera, session, TIMELAPSES)
        }
    }

    /** [path]'s answer over [session], as an HTTP one: a video's bytes come a piece at a time as they're read. */
    private fun remoteResponse(session: RemoteCamSession, path: String): dev.skye.orcahandy.core.camera.HttpCameraClient.Response =
        remoteResponse(kotlinx.coroutines.runBlocking { session.getPart(path) }) { offset -> kotlinx.coroutines.runBlocking { session.getPart(path, offset) } }

    /** A picture through the internet, for the wall (blocks: call it off the main thread). */
    fun snapshotBlocking(camera: CustomCamera): ByteArray? {
        val session = acquire(camera) ?: return null
        return try {
            kotlinx.coroutines.runBlocking {
                withTimeoutOrNull(20_000) {
                    while (session.state.value != RemoteCamSession.State.CONNECTED) {
                        if (session.state.value == RemoteCamSession.State.FAILED) return@withTimeoutOrNull null
                        delay(250)
                    }
                    session.snapshot()
                }
            }
        } finally {
            release(camera, session)
        }
    }
}

/**
 * True when any of [camera]'s addresses answers from this phone (the one it was added with, Tailscale,
 * IPv6...), within 1.5 s. Blocks (the answer is kept a minute, [camHostHere]). Code that then talks to
 * the Cam uses [camHere], so it talks to the address that answered.
 */
fun camReachableHere(camera: CustomCamera): Boolean = camHostHere(camera) != null

/** [camera] with its address moved to [host], the rest kept; itself when it is already there. */
fun CustomCamera.atHost(host: String): CustomCamera = runCatching {
    val uri = URI(url)
    if (uri.host?.removePrefix("[")?.removeSuffix("]") == host) return this
    // The decoded parts: this constructor quotes what needs it (raw ones would be quoted twice, %20 to %2520).
    copy(url = URI(uri.scheme, uri.userInfo, host, uri.port, uri.path, uri.query, uri.fragment).toString())
}.onFailure { OrcaLog.w(CAM_TAG, "a Cam's address could not be moved to $host (${it.javaClass.simpleName})") }.getOrDefault(this)

/**
 * The Cam as reached from here (#45: its second address when the first doesn't answer): at the first of its
 * addresses that answers, or null when none does. Blocks the first time a minute; see [camHereCached].
 */
fun camHere(camera: CustomCamera, fresh: Boolean = false): CustomCamera? = camHostHere(camera, fresh)?.let(camera::atHost)

/** As [camHere], from the last look only (never waits): null when none answered or nobody looked yet. */
fun camHereCached(camera: CustomCamera): CustomCamera? = camHostCache[camera.id]?.first?.let(camera::atHost)

/**
 * A Cam's addresses: the one it was added with, then every one its pairing code lists (the home network
 * first, then Tailscale and IPv6), brackets off.
 */
fun camHosts(camera: CustomCamera): List<String> {
    val own = runCatching { URI(camera.url).host }.getOrNull()
    val paired = camera.pairing.takeIf { it.isNotEmpty() }?.let { CamPairing.parse(it) }?.hosts.orEmpty()
    return (listOfNotNull(own) + paired).map { it.removePrefix("[").removeSuffix("]") }.filter { it.isNotEmpty() }.distinct()
}

/**
 * The first of a Cam's addresses that answers from this phone (its RTSP port), or null. Blocks, 1.5 s at most (all tried at once)
 * at most, so the answer is kept for [CAM_HOST_KEEP_MS] per camera: previews refresh every few seconds.
 */
fun camHostHere(camera: CustomCamera, fresh: Boolean = false): String? {
    val now = System.currentTimeMillis()
    if (!fresh) camHostCache[camera.id]?.let { (host, at) -> if (now - at < CAM_HOST_KEEP_MS) return host }
    val port = runCatching { URI(camera.url).port }.getOrNull()?.takeIf { it > 0 } ?: dev.skye.orcahandy.camcore.CAM_RTSP_PORT
    // All at once, so trying three addresses takes 1.5 s, not 4.5; the first in the pairing's order wins.
    val hosts = camHosts(camera)
    val answers = hosts.map { host -> camProbes.submit<Boolean> { hostAnswers(host, port, 1_500) } }
    val host = hosts.indices.firstOrNull { i -> runCatching { answers[i].get(3, java.util.concurrent.TimeUnit.SECONDS) }.getOrDefault(false) }
        ?.let { hosts[it] }
    val before = camHostCache.put(camera.id, host to now)?.first
    if (before != host) OrcaLog.i(CAM_TAG, "Cam ${camera.name.take(24)}: ${if (host != null) "answers at $host" else "not answering at any of ${hosts.size} address(es)"}")
    return host
}

private val camProbes = java.util.concurrent.Executors.newCachedThreadPool { Thread(it, "cam-probe").apply { isDaemon = true } }

private val camHostCache = java.util.concurrent.ConcurrentHashMap<String, Pair<String?, Long>>()
private const val CAM_HOST_KEEP_MS = 60_000L
private const val CAM_TAG = "OrcaCam"

/**
 * A picture straight from a Cam at [host]: its own `/snapshot.jpg` on its web port (from the pairing code,
 * else Cam's default), one request instead of opening its video. Null when it doesn't give one. Blocks.
 */
fun camSnapshot(camera: CustomCamera, host: String): ByteArray? = runCatching {
    val port = camera.pairing.takeIf { it.isNotEmpty() }?.let { CamPairing.parse(it) }?.httpPort ?: dev.skye.orcahandy.camcore.CAM_HTTP_PORT
    val bracketed = if (':' in host) "[$host]" else host
    val snapshot = camera.copy(kind = dev.skye.orcahandy.core.camera.CameraKind.SNAPSHOT, url = "http://$bracketed:$port/snapshot.jpg")
    dev.skye.orcahandy.core.camera.HttpCameraClient(snapshot, timeoutMs = 5_000).use { it.snapshot() }
}.onFailure { Log.i("RemoteCam", "Cam snapshot: ${it.javaClass.simpleName}") }.getOrNull()

/**
 * One request to a Cam's web port at [host] ([pathAndQuery] starts with "/"), signed in with its pairing
 * password. Throws [dev.skye.orcahandy.core.camera.CameraException] when it can't be reached or says no.
 * Blocks; close the answer.
 */
fun camGet(camera: CustomCamera, host: String, pathAndQuery: String, timeoutMs: Int = 15_000): dev.skye.orcahandy.core.camera.HttpCameraClient.Response {
    val port = camera.pairing.takeIf { it.isNotEmpty() }?.let { CamPairing.parse(it) }?.httpPort ?: dev.skye.orcahandy.camcore.CAM_HTTP_PORT
    val bracketed = if (':' in host) "[$host]" else host
    val target = camera.copy(kind = dev.skye.orcahandy.core.camera.CameraKind.SNAPSHOT, url = "http://$bracketed:$port$pathAndQuery")
    return dev.skye.orcahandy.core.camera.HttpCameraClient(target, timeoutMs = timeoutMs).get()
}

/** Whether [host] takes a connection on [port] from this phone within [timeoutMs]. Blocks. */
fun hostAnswers(host: String, port: Int, timeoutMs: Int): Boolean = runCatching {
    Socket().use { it.connect(InetSocketAddress(host, port), timeoutMs) }
    true
}.getOrDefault(false)

/**
 * Whether a printer added by IP address answers at home now (a 1 s connection to its MQTT port), the
 * way the Cam's camera decides (the same method everywhere). Asked again when the phone's
 * network changes, and every [RECHECK_MS] (the printer switched on, the phone walking out of Wi-Fi it is
 * still joined to). Before, a 20 s timer and the account's printer list decided, and a plugin restart
 * emptying that list sent the camera back to the home address for another 20 s.
 * A [host] of null (a printer only on the account) is LOCAL: its camera is Bambu Cloud's anyway.
 */
@Composable
fun rememberPrinterReach(host: String?): CamReach {
    val context = LocalContext.current.applicationContext
    val network = rememberNetworkChanges()
    val reach by produceState(CamReach.CHECKING, host, network) {
        while (true) {
            value = when {
                host == null -> CamReach.LOCAL
                !onAnyLocalNetwork(context) -> CamReach.REMOTE
                withContext(Dispatchers.IO) { hostAnswers(host, PRINTER_MQTT_PORT, 1_000) } -> CamReach.LOCAL
                else -> CamReach.REMOTE
            }
            if (host == null) break
            delay(PRINTER_RECHECK_MS)
        }
    }
    return reach
}

private const val PRINTER_MQTT_PORT = 8883
private const val PRINTER_RECHECK_MS = 15_000L

/** Whether a Cam answers on this network (its RTSP port), or only through the internet. */
enum class CamReach { CHECKING, LOCAL, REMOTE }

/**
 * A quick connection to the Cam's own address, asked again on [retryKey] and whenever the phone's
 * network changes (walking out of the Wi-Fi with the camera open moves it to the internet link).
 */
@Composable
fun rememberCamReach(camera: CustomCamera, retryKey: Int = 0): CamReach {
    val network = rememberNetworkChanges()
    val context = LocalContext.current.applicationContext
    val reach by produceState(CamReach.CHECKING, camera.url, retryKey, network) {
        // No Wi-Fi (and no VPN such as Tailscale): the Cam at home can't answer, so no 1.5 s wait for its address.
        value = if (!onAnyLocalNetwork(context)) {
            CamReach.REMOTE
        } else {
            // Asked afresh (the last answer may be from the network the phone just left); the old answer stays
            // for the others until this one replaces it, so a stream starting meanwhile isn't sent home blindly.
            if (withContext(Dispatchers.IO) { camHostHere(camera, fresh = true) } != null) CamReach.LOCAL else CamReach.REMOTE
        }
    }
    return reach
}

/** Whether the phone is on any Wi-Fi or wired network (on mobile data alone, a camera at home can't be reached). */
@Suppress("DEPRECATION") // allNetworks: every network, not only the default one
internal fun onAnyLocalNetwork(context: Context): Boolean {
    val connectivity = context.getSystemService(android.net.ConnectivityManager::class.java) ?: return true
    return connectivity.allNetworks.any { network ->
        connectivity.getNetworkCapabilities(network)?.let {
            it.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) || it.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET) ||
                // Tailscale on mobile data reaches the Cam's Tailscale address (#45).
                it.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)
        } == true
    }
}

/** Counts changes of the phone's default network (Wi-Fi, mobile data, none). */
@Composable
internal fun rememberNetworkChanges(): Int {
    val context = LocalContext.current.applicationContext
    var changes by remember { mutableStateOf(0) }
    DisposableEffect(context) {
        val connectivity = context.getSystemService(android.net.ConnectivityManager::class.java)
        val callback = object : android.net.ConnectivityManager.NetworkCallback() {
            private var current: android.net.Network? = null
            override fun onAvailable(network: android.net.Network) {
                if (current != null && current != network) changes++
                current = network
            }
            override fun onLost(network: android.net.Network) {
                if (network == current) {
                    current = null
                    changes++
                }
            }
        }
        runCatching { connectivity?.registerDefaultNetworkCallback(callback) }
        onDispose { runCatching { connectivity?.unregisterNetworkCallback(callback) } }
    }
    return changes
}

/** A Cam watched through the internet, drawn like the other cameras, with the screen's buttons on top. */
@Composable
fun RemoteCamView(
    camera: CustomCamera,
    modifier: Modifier = Modifier,
    badgePadding: PaddingValues = PaddingValues(12.dp),
    /** Pinch, drag and double tap to zoom (fullscreen), as the camera view at home. */
    zoomable: Boolean = false,
    /** The zoom, when the screen drives it too (the lens buttons); otherwise the view keeps its own. */
    zoom: CameraZoom? = null,
    onTapPicture: ((Float, Float, Offset) -> Unit)? = null,
    overlay: @Composable BoxScope.(CameraHandle) -> Unit = {},
    /** A link of its own for this purpose ([RemoteCams.acquire]); "" shares the Cam's usual link. */
    purpose: String = "",
    /** Beside the badge instead of "through the internet" (the printer relay: "via <Cam>"). */
    label: String? = null,
    /** False keeps the picture hidden (the relay until the printer's picture is on), with [waitingWords]. */
    showVideo: Boolean = true,
    waitingWords: String? = null,
    /** Runs while the view has its link (the relay asks for the printer here). */
    onSession: suspend (RemoteCamSession) -> Unit = {},
    /** Keeps the latest picture under this camera key too (the progress card, issue #28). */
    rememberAs: String? = null,
    /**
     * The picture is the Cam's own, turned upright as it sits in its mount. Not the printer's camera it relays: that one is
     * upright already (turned by the Cam's own 180° too, the printer's camera showed upside down).
     */
    ownPicture: Boolean = true,
) {
    val context = LocalContext.current
    if (RemoteCams.appContext == null) RemoteCams.appContext = context.applicationContext
    // A failed link (the Cam restarting, the relays slow, the network changing) is tried again on its own.
    var attempt by remember { mutableStateOf(0) }
    val session = remember(camera.id, camera.url, camera.password, attempt, purpose) { RemoteCams.acquire(camera, purpose) } ?: return
    DisposableEffect(session) {
        onDispose { RemoteCams.release(camera, session, purpose) }
    }
    val currentOnSession by androidx.compose.runtime.rememberUpdatedState(onSession)
    LaunchedEffect(session) { currentOnSession(session) }
    val state by session.state.collectAsState()
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(session, state) {
        if (state == RemoteCamSession.State.FAILED) {
            delay(retryDelayMs(attempt))
            // Not while OrcaHandy is out of sight: a Cam that can't be found was looked for again every
            // minute in the background, each search signing and checking hundreds of relay messages (a
            // whole CPU core on a test phone). It is looked for again when OrcaHandy comes back.
            lifecycle.currentStateFlow.first { it.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED) }
            attempt++
        }
    }
    val track by session.track.collectAsState()
    // Drawn into a TextureView (through WebRTC's EglRenderer) rather than WebRTC's SurfaceView, which
    // ignores the zoom's scale and offset: the picture zooms like the home camera's.
    var renderer by remember { mutableStateOf<EglRenderer?>(null) }
    val z = zoom ?: rememberCameraZoom()
    // The Cam's picture turned upright, as it says from how it sits in its mount.
    val turn = if (ownPicture) CamTurns.of(camera.id) else 0
    val turnNow by androidx.compose.runtime.rememberUpdatedState(turn)
    LaunchedEffect(state) {
        if (state == RemoteCamSession.State.CONNECTED) session.status()?.let { CamTurns.note(camera.id, it.rotation) }
    }
    val turnedTap = onTapPicture?.let { tap -> { x: Float, y: Float, at: Offset -> CamTurns.untap(x, y, turn).let { (ix, iy) -> tap(ix, iy, at) } } }
    val currentOnTap by androidx.compose.runtime.rememberUpdatedState(turnedTap)
    var lastPicture by remember { mutableStateOf<Bitmap?>(null) }
    var lastPictureAt by remember { mutableStateOf(0L) }

    DisposableEffect(track, renderer, showVideo) {
        val sink = renderer
        val video = track?.takeIf { showVideo }
        if (sink != null && video != null) video.addSink(sink)
        onDispose { if (sink != null && video != null) runCatching { video.removeSink(sink) } }
    }
    // Keeps the latest picture now and then, for snapshots from the screen's buttons.
    LaunchedEffect(renderer, track) {
        val view = renderer ?: return@LaunchedEffect
        if (track == null) return@LaunchedEffect
        while (true) {
            view.addFrameListener({ bitmap ->
                lastPicture = bitmap
                rememberAs?.let { key -> rememberCameraPicture(key, bitmap) }
                lastPictureAt = android.os.SystemClock.uptimeMillis()
            }, 1f)
            delay(2_000)
        }
    }

    val handle = remember(session) {
        object : CameraHandle {
            override val isLive: Boolean get() = state == RemoteCamSession.State.CONNECTED && lastPicture != null
            override val isRecording = false
            override val canRecord = false
            override val recordedSeconds = 0L
            override fun snapshot(): Bitmap? = with(CamTurns) { lastPicture?.turned(turnNow) }
            override fun fullPicture(): Bitmap? = with(CamTurns) { lastPicture?.turned(turnNow) }
            override val lastPictureTime: Long get() = lastPictureAt
            override fun startRecording(file: File) = Unit
            override fun stopRecording() = false
        }
    }

    // As the home camera view does: the frame takes the place it is given (the whole screen in fullscreen)
    // and the 16:9 picture fits inside it; the badge and buttons sit on the frame. Before, the frame
    // itself was made 16:9, which on a wide screen ran taller than the screen and pushed the buttons off it.
    val gestures = if (zoomable) Modifier.cameraZoomGestures(z) { currentOnTap } else Modifier
    Box(modifier.then(gestures), contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .aspectRatio(16f / 9f)
                .onSizeChanged { z.picture = it }
                .background(Color.Black),
            contentAlignment = Alignment.Center,
        ) {
            AndroidView(
                modifier = Modifier.fillMaxSize().graphicsLayer {
                    scaleX = z.scale
                    scaleY = z.scale
                    translationX = z.offset.x
                    translationY = z.offset.y
                    with(CamTurns) { turnPicture(turn) }
                },
                factory = { viewContext ->
                    val eglRenderer = EglRenderer("remote-cam").apply {
                        init(RemoteVideo.egl.eglBaseContext, EglBase.CONFIG_PLAIN, GlRectDrawer())
                    }
                    TextureView(viewContext).apply {
                        tag = eglRenderer
                        surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                            override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                                eglRenderer.createEglSurface(surface)
                            }

                            override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) = Unit

                            override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                                val done = java.util.concurrent.CountDownLatch(1)
                                eglRenderer.releaseEglSurface(done::countDown)
                                done.await(1, TimeUnit.SECONDS)
                                return true
                            }

                            override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
                        }
                        renderer = eglRenderer
                    }
                },
                onRelease = { view ->
                    renderer = null
                    (view.tag as? EglRenderer)?.release()
                },
            )
            val words = if (!showVideo && state == RemoteCamSession.State.CONNECTED) waitingWords else when (state) {
                RemoteCamSession.State.FINDING -> "Finding the Cam through the internet…"
                RemoteCamSession.State.CONNECTING -> "Connecting…"
                RemoteCamSession.State.CONNECTED -> if (lastPicture == null && track == null) "Waiting for the picture…" else null
                RemoteCamSession.State.FAILED -> "Can't reach the Cam. Retrying… Is \"Reachable away from home\" on?"
            }
            if (words != null) {
                Text(words, color = Color.White, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(24.dp))
            }
        }
        // The same pill as the printer's own camera, with the path in small type beside it.
        val live = state == RemoteCamSession.State.CONNECTED && showVideo
        CameraBadge(
            label = if (live) "Live" else "Connecting",
            tone = if (live) StatusTone.ACTIVE else StatusTone.OFFLINE,
            via = label ?: "through the internet",
            modifier = Modifier.align(Alignment.TopStart).padding(badgePadding),
        )
        overlay(handle)
    }
}

/** Hands [relay] (null: none) to [camera], an OrcaHandy Cam, when it answers here. Blocks; true when it took it. */
fun handTurnRelay(camera: CustomCamera, relay: dev.skye.orcahandy.core.camera.TurnRelay?): Boolean = runCatching {
    val here = camHere(camera) ?: return@runCatching false
    val control = dev.skye.orcahandy.core.camera.IpCameraControl.detect(here) ?: return@runCatching false
    control.setTurnRelay(relay?.url.orEmpty(), relay?.user.orEmpty(), relay?.password.orEmpty())
    OrcaLog.i(CAM_TAG, "TURN relay ${relay?.url?.let { Redact.path(it) } ?: "cleared"} handed to ${camera.name.take(24)}")
    true
}.onFailure { Log.w("RemoteCam", "TURN relay not handed to a Cam: ${it.javaClass.simpleName}: ${it.stackTrace.filter { f -> f.className.startsWith("dev.skye") }.take(5).joinToString(" < ") { f -> f.className.substringAfterLast('.') + "." + f.methodName + ":" + f.lineNumber }}") }.getOrDefault(false)
