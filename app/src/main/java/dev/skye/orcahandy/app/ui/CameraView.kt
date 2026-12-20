@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package dev.skye.orcahandy.app.ui

import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.core.log.logFailure
import dev.skye.orcahandy.core.log.Redact
import android.graphics.SurfaceTexture
import dev.skye.orcahandy.core.cloud.CloudCameraFeed
import dev.skye.orcahandy.app.cloud.BambuCloud
import java.io.File
import dev.skye.orcahandy.app.media.ClipRecorder
import dev.skye.orcahandy.app.media.CameraShare
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.foundation.gestures.detectTapGestures
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Surface
import android.view.TextureView
import android.view.View
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleStartEffect
import dev.skye.orcahandy.core.camera.CameraKind
import dev.skye.orcahandy.core.camera.CustomCamera
import dev.skye.orcahandy.core.camera.CustomRtsp
import dev.skye.orcahandy.core.lan.LanPrinterConfig
import dev.skye.orcahandy.core.lan.camera.AccessUnit
import dev.skye.orcahandy.core.lan.camera.CameraException
import dev.skye.orcahandy.core.lan.camera.CameraListener
import dev.skye.orcahandy.core.lan.camera.RtspCameraClient
import dev.skye.orcahandy.core.lan.camera.VideoFormat
import java.nio.ByteBuffer
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The printer's live camera, pulled straight from the printer on the local
 * network (RTSPS on port 322, H.264, decoded by the phone's hardware decoder).
 *
 * The stream runs only while this is composed, the screen is started and the
 * video surface exists: it stops when the view leaves composition or the app
 * goes to the background, and starts again (a fresh session) when it returns.
 * The box keeps the video's aspect ratio (16:9 until the stream says
 * otherwise) inside whatever space [modifier] gives it.
 */
/** Where a camera view gets its pictures. */
sealed interface CameraSource {
    /** Straight from the printer on the local network (RTSPS on port 322). */
    data class Local(val config: LanPrinterConfig) : CameraSource

    /** Through Bambu Cloud: Bambu's own camera library, under the emulator (BambuCloud.openCamera). */
    data class Cloud(val serial: String, val firmware: String?, val cloud: BambuCloud) : CameraSource

    /** A camera the user added (RTSP, MJPEG, a snapshot address or HLS). */
    data class Custom(val camera: CustomCamera) : CameraSource

    /**
     * Away from home (Option 2): the printer's own camera relayed by an OrcaHandy Cam at
     * home ([cam]), which reads it with [config]; through Bambu Cloud ([cloud], when allowed) if the Cam
     * can't. Shown by [PrinterRelayView], which keeps no background connection of its own.
     */
    data class Relay(val config: LanPrinterConfig, val cam: CustomCamera, val cloud: Cloud?) : CameraSource
}

/**
 * The camera's state pill (Live, Connecting), and where the picture comes from beside it in small,
 * dim type (the path is a footnote, not the centrepiece of the picture).
 */
@Composable
internal fun CameraBadge(label: String, tone: StatusTone, via: String?, modifier: Modifier = Modifier) {
    androidx.compose.foundation.layout.Row(
        modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(6.dp),
    ) {
        StatusPill(label, tone)
        if (via != null) {
            Text(
                via,
                modifier = Modifier.widthIn(max = 160.dp),
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                style = MaterialTheme.typography.labelSmall.copy(
                    shadow = androidx.compose.ui.graphics.Shadow(androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.7f), blurRadius = 6f),
                ),
                color = androidx.compose.ui.graphics.Color.White.copy(alpha = 0.7f),
                maxLines = 1,
            )
        }
    }
}

/** The camera behind a source, for remembering its last picture: the printer's serial, or the custom camera's id. */
internal val CameraSource.printerKey: String
    get() = when (this) {
        is CameraSource.Local -> config.serial.uppercase()
        is CameraSource.Cloud -> serial.uppercase()
        is CameraSource.Custom -> "custom:" + camera.id
        is CameraSource.Relay -> config.serial.uppercase()
    }

/**
 * How the camera log names this camera: a printer by the end of its serial number, a camera of
 * the user's own by its name and kind. Never an address with a password in it.
 */
internal val CameraSource.logName: String
    get() = when (this) {
        is CameraSource.Local -> "printer ${config.serial.takeLast(4)}"
        is CameraSource.Cloud -> "cloud printer ${serial.takeLast(4)}"
        is CameraSource.Custom -> "${camera.name.ifBlank { "camera" }.take(24)} (${camera.kind.name.lowercase()})"
        is CameraSource.Relay -> "relayed printer ${config.serial.takeLast(4)}"
    }

/** The kind of camera, for the log: the path it is reached by. */
internal val CameraSource.kindWords: String
    get() = when (this) {
        is CameraSource.Local -> "the printer's own camera, home network"
        is CameraSource.Cloud -> "Bambu Cloud"
        is CameraSource.Custom -> if (camera.isOrcaHandyCam) "an OrcaHandy Cam" else "an ${camera.kind.name.lowercase()} camera"
        is CameraSource.Relay -> "the printer's camera relayed by a Cam"
    }

/** Clips can be recorded from H.264 streams only. */
val CameraSource.canRecord: Boolean
    get() = when (this) {
        is CameraSource.Custom -> camera.canRecord
        else -> true
    }

/** One running connection to a camera, whichever the source. */
private interface CameraConnection {
    fun start()

    /** Ends it. [reusable] false: it failed (a stall, an error), so a shared RTSP connection is closed, not kept (CameraPool). */
    fun close(reusable: Boolean = false)

    /** Pauses (false) or plays again (true) where the camera can; the others ignore it. */
    fun setPlaying(playing: Boolean) = Unit
}

/** An RTSP camera: the printer's own on the local network, or an RTSP camera of the user's own. */
internal val CameraSource.isRtsp: Boolean
    get() = when (this) {
        is CameraSource.Local -> true
        is CameraSource.Custom -> camera.kind == CameraKind.RTSP
        is CameraSource.Cloud -> false
        is CameraSource.Relay -> false
    }

/** A new RTSP client for this source (the printer's camera, or an RTSP camera of the user's own), not started. */
internal fun CameraSource.newRtspClient(listener: CameraListener): RtspCameraClient? = when (this) {
    is CameraSource.Local -> RtspCameraClient.forPrinter(config, listener)
    // A Cam plays from whichever of its addresses answered here last (#45: Tailscale when home's doesn't).
    is CameraSource.Custom -> if (camera.kind == CameraKind.RTSP) {
        CustomRtsp.client(if (camera.isOrcaHandyCam) camHereCached(camera) ?: camera else camera, listener)
    } else {
        null
    }
    is CameraSource.Cloud -> null
    is CameraSource.Relay -> null
}

/** A share of the app's one RTSP connection to this camera (CameraPool). */
private fun CameraSource.pooledRtsp(listener: CameraListener): CameraConnection {
    val lease = CameraPool.lease(this, listener) { newRtspClient(it) ?: throw IllegalArgumentException("not an RTSP camera") }
    return object : CameraConnection {
        override fun start() = lease.begin()
        override fun close(reusable: Boolean) = lease.release(reusable)
        override fun setPlaying(playing: Boolean) = lease.setPlaying(playing)
    }
}

private fun CameraSource.connect(listener: CameraListener): CameraConnection = when (this) {
    // The relay has its own view (PrinterRelayView) and no controller of its own; one made for it anyway
    // (a screen that doesn't know the relay) gets what the relay falls back to.
    is CameraSource.Relay -> cloud?.connect(listener) ?: object : CameraConnection {
        override fun start() = listener.onError(CameraException("The printer's camera is relayed by the Cam here.", CameraException.Reason.NOT_AVAILABLE))
        override fun close(reusable: Boolean) = Unit
    }
    is CameraSource.Local -> pooledRtsp(listener)
    is CameraSource.Custom -> pooledRtsp(listener)
    is CameraSource.Cloud -> object : CameraConnection {
        private val feed = CloudCameraFeed(listener)
        private var session: java.io.Closeable? = null

        override fun start() {
            session = cloud.openCamera(serial, firmwareHint = firmware, sink = object : BambuCloud.CameraSink {
                override fun onSample(data: ByteArray, presentationTimeUs: Long, keyFrame: Boolean) =
                    feed.onSample(data, presentationTimeUs, keyFrame)

                override fun onStopped(message: String, retryable: Boolean, retryInMs: Long) =
                    listener.onError(
                        CameraException(
                            message,
                            if (retryable) CameraException.Reason.STREAM_ENDED else CameraException.Reason.NOT_AVAILABLE,
                            retryInMs = retryInMs,
                        ),
                    )
            })
        }

        override fun close(reusable: Boolean) {
            session?.close()
            session = null
        }
    }
}

/** What a screen can ask of a camera view (snapshot, clip). Main thread only. */
interface CameraHandle {
    /** A picture is being drawn. */
    val isLive: Boolean
    val isRecording: Boolean

    /** False when this kind of camera cannot be recorded (not an H.264 stream). */
    val canRecord: Boolean get() = true

    /** Seconds in the clip being recorded. */
    val recordedSeconds: Long

    /** The picture as it is on screen right now (zoomed area only), or null before the first one. */
    fun snapshot(): Bitmap?

    /** The whole picture as the camera sends it (not zoomed), or null before the first one. */
    fun fullPicture(): Bitmap? = null

    /** When the last picture was drawn (SystemClock.uptimeMillis), 0 before the first. */
    val lastPictureTime: Long get() = 0

    /** Starts recording the stream into [file] (from the next keyframe). */
    fun startRecording(file: File)

    /** Ends the clip; true when it holds at least one picture. */
    fun stopRecording(): Boolean
}

/**
 * A camera's connection held above the page layout, so rebuilding the layout
 * (rotating the phone switches the printer page between one and two columns,
 * fullscreen opens its own window) moves the live picture to the new view
 * instead of reconnecting. Pass it to every [PrinterCameraView] of that camera.
 */
class CameraKeeper internal constructor(internal val controller: CameraController)

/** Keeps [source]'s connection for as long as the calling screen is shown and started. */
@Composable
fun rememberCameraKeeper(source: CameraSource, autoStart: Boolean): CameraKeeper {
    val context = LocalContext.current.applicationContext
    val framesDir = File(context.cacheDir, LAST_FRAMES_DIR)
    val keeper = remember(source) {
        OrcaLog.i(CAMERA_TAG, "[${source.logName}] camera kept for this screen")
        CameraKeeper(CameraController(source, autoStart, framesDir, context))
    }
    DisposableEffect(keeper) {
        onDispose {
            OrcaLog.i(CAMERA_TAG, "[${source.logName}] screen left, camera let go")
            keeper.controller.dispose()
        }
    }
    LifecycleStartEffect(keeper) {
        keeper.controller.setStarted(true)
        onStopOrDispose { keeper.controller.setStarted(false) }
    }
    if (source is CameraSource.Custom && source.camera.isOrcaHandyCam) {
        val reach = rememberCamReach(source.camera)
        // While still checking, only connect when an address is already known: the pooled stream keeps the address
        // it was made with, and the home one may be the dead one (#45).
        androidx.compose.runtime.SideEffect {
            keeper.controller.setReachableHere(reach == CamReach.LOCAL || (reach == CamReach.CHECKING && camHereCached(source.camera) != null))
        }
    }
    return keeper
}

/**
 * Keepers for a screen with several cameras: [active] is the one on screen, the
 * others are kept ready next to it so showing them is quick (issue #44). A
 * camera that stays in [sources] keeps its connection as the list changes; one
 * that leaves it is let go.
 */
@Composable
fun rememberCameraKeepers(sources: List<CameraSource>, active: CameraSource?, autoStart: Boolean): Map<CameraSource, CameraKeeper> {
    val keepers = LinkedHashMap<CameraSource, CameraKeeper>()
    // The printer relay keeps no background connection: its view has its own link (and one kept here
    // would ask Bambu Cloud for the camera, the very thing the relay avoids).
    sources.distinct().filter { it !is CameraSource.Relay }.forEach { source ->
        key(source) { keepers[source] = rememberCameraKeeper(source, autoStart) }
    }
    SideEffect {
        keepers.forEach { (source, keeper) -> keeper.controller.putOnScreen(source == active) }
    }
    return keepers
}

@Composable
fun PrinterCameraView(
    source: CameraSource,
    modifier: Modifier = Modifier,
    /** False waits for a tap before connecting (the camera auto-start setting). */
    autoStart: Boolean = true,
    /** Pinch, drag and double-tap to zoom (fullscreen). */
    zoomable: Boolean = false,
    /** Where the Live / Connecting badge sits in the top-left corner (moved aside where a button is there). */
    badgePadding: PaddingValues = PaddingValues(12.dp),
    /** Changes on pull-to-refresh: a failed or waiting camera tries again at once. */
    retryKey: Int = 0,
    /** The connection kept above the layout ([rememberCameraKeeper]); without one the view keeps its own. */
    keeper: CameraKeeper? = null,
    /**
     * Zoomable only: a single tap, as fractions (0..1) of the whole picture the camera sends, and
     * where it was in this view (pixels), for a focus ring.
     */
    onTapPicture: ((Float, Float, Offset) -> Unit)? = null,
    /** The zoom, when the screen drives it too (the IP camera's lens buttons); otherwise the view keeps its own. */
    zoom: CameraZoom? = null,
    /** Where the picture comes from, small and dim beside the Live badge ("via Bambu Cloud"); null: nothing. */
    via: String? = null,
    /** Buttons drawn on the picture (light, fullscreen, record), clipped to its rounded corners. */
    overlay: @Composable BoxScope.(CameraHandle) -> Unit = {},
) {
    // The printer's camera relayed by a Cam at home (Option 2): its own view, which falls back to the cloud.
    if (source is CameraSource.Relay) {
        PrinterRelayView(source, modifier, badgePadding, autoStart, zoomable, zoom, onTapPicture, overlay)
        return
    }
    // OrcaHandy Cam away from home (peer to peer, no self-hosting): when it doesn't answer on
    // this network, it is watched through the internet instead.
    if (source is CameraSource.Custom && source.camera.isOrcaHandyCam) {
        if (rememberCamReach(source.camera, retryKey) == CamReach.REMOTE) {
            RemoteCamView(source.camera, modifier, badgePadding, zoomable = zoomable, zoom = zoom, onTapPicture = onTapPicture, overlay = overlay, rememberAs = source.printerKey)
            return
        }
    }
    val controller = keeper?.controller ?: rememberCameraKeeper(source, autoStart).controller
    androidx.compose.runtime.LaunchedEffect(controller, retryKey) { controller.onRetryKey(retryKey) }

    // An OrcaHandy Cam's picture turned upright, as the Cam says from how it sits in its mount.
    val cam = (source as? CameraSource.Custom)?.camera?.takeIf { it.isOrcaHandyCam }
    val turn = cam?.let { CamTurns.of(it.id) } ?: 0
    if (cam != null) {
        androidx.compose.runtime.LaunchedEffect(cam.id) {
            // Asked once here at home: the full screen's controls keep it up to date, and away it's the last one known.
            val said = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { camHere(cam)?.let { dev.skye.orcahandy.core.camera.IpCameraControl.detect(it) }?.status()?.health?.rotation }.getOrNull()
            }
            said?.let { CamTurns.note(cam.id, it) }
        }
    }
    val handle = remember(controller, turn) { if (turn == 0) controller else TurnedHandle(controller, turn) }

    // The gesture handler outlives recompositions; it reads the latest tap callback through this.
    val turnedTap = onTapPicture?.let { tap -> { x: Float, y: Float, at: Offset -> CamTurns.untap(x, y, turn).let { (ix, iy) -> tap(ix, iy, at) } } }
    val currentOnTap by androidx.compose.runtime.rememberUpdatedState(turnedTap)
    // One zoom for the view's whole life: the gesture handlers below hold on to it, so it must not be
    // replaced when the camera changes (that froze the zoom after a switch). It is reset instead.
    val z = zoom ?: rememberCameraZoom()
    androidx.compose.runtime.LaunchedEffect(source) {
        // A different camera (switched in fullscreen) starts unzoomed.
        z.reset()
    }
    // Snapshots save what is on screen, so the controller keeps the current zoom and what it is seen through.
    SideEffect {
        controller.zoom = z.scale
        // Upside down on show, the part seen is the mirror one in the camera's own picture.
        controller.pan = if (turn == 180) -z.offset else z.offset
        controller.recordTurn = turn
        controller.viewport = if (zoomable && z.viewport != IntSize.Zero) z.viewport else z.picture
    }
    // Fullscreen: a zoomed picture grows past its own box to fill the screen (no black bars), and the
    // gestures work anywhere on the screen. The pan stops at the picture's edges.
    val gestures = if (zoomable) Modifier.cameraZoomGestures(z) { currentOnTap } else Modifier
    // The same zoom for the live picture and the still one under it; the live one can be hidden
    // under a held frame while the IP camera changes lens.
    val zoomLayer = Modifier.graphicsLayer {
        scaleX = z.scale
        scaleY = z.scale
        translationX = z.offset.x
        translationY = z.offset.y
        with(CamTurns) { turnPicture(turn) }
    }
    val liveLayer = Modifier.graphicsLayer {
        scaleX = z.scale
        scaleY = z.scale
        translationX = z.offset.x
        translationY = z.offset.y
        alpha = z.liveAlpha
        with(CamTurns) { turnPicture(turn) }
    }
    val still = controller.lastFrame
    val ui = controller.ui
    // Off screen (a neighbour in the pager): just the picture, no badge, spinner or buttons.
    val shown = controller.active
    val waiting = ui == CameraUi.Connecting || ui == CameraUi.Reconnecting

    // The Live / Connecting badge: on the picture inline, on the screen in fullscreen.
    val badge: @Composable BoxScope.() -> Unit = {
        if (shown) when {
            waiting && controller.allowed && still != null -> CameraBadge(
                label = if (ui == CameraUi.Reconnecting) "Reconnecting" else "Connecting",
                tone = StatusTone.OFFLINE,
                via = via,
                modifier = Modifier.align(Alignment.TopStart).padding(badgePadding),
            )
            ui == CameraUi.Live -> CameraBadge(
                label = "Live",
                tone = StatusTone.ACTIVE,
                via = via,
                modifier = Modifier.align(Alignment.TopStart).padding(badgePadding),
            )
        }
    }

    // The picture itself: the video, the last picture while waiting, and what to do when it fails.
    val pictureContent: @Composable BoxScope.() -> Unit = {
        // A new TextureView per controller, so a changed printer gets its own surface callbacks.
        key(controller, controller.viewGeneration) {
            AndroidView(
                factory = { context ->
                    TextureView(context).also(controller::bind)
                },
                modifier = Modifier.fillMaxSize().then(liveLayer),
            )
        }
        // As in Bambu Handy: until live pictures arrive (opening, or reconnecting after the
        // stream stalled), the last picture stays up instead of an empty box.
        if (still != null && (ui != CameraUi.Live || controller.awaitingFresh)) {
            Image(
                still,
                contentDescription = null,
                contentScale = ContentScale.FillBounds,
                modifier = Modifier.fillMaxSize().then(zoomLayer),
            )
        }
        // A frozen frame over the live picture (the old lens's last one while the IP camera changes lens).
        z.held?.let { held ->
            Image(
                held.bitmap,
                contentDescription = null,
                contentScale = ContentScale.FillBounds,
                modifier = Modifier.fillMaxSize().graphicsLayer {
                    val (heldScale, heldOffset) = held.place(z.scale, z.offset)
                    scaleX = heldScale
                    scaleY = heldScale
                    translationX = heldOffset.x
                    translationY = heldOffset.y
                    alpha = held.alpha
                    with(CamTurns) { turnPicture(turn) }
                },
            )
        }
        when {
            !shown -> if (still == null && ui != CameraUi.Live) {
                Icon(OrcaIcons.Videocam, contentDescription = null, tint = MaterialTheme.colorScheme.outline)
            }
            waiting && !controller.allowed ->
                FilledTonalButton(onClick = controller::requestStart, shapes = ButtonDefaults.shapes()) {
                    Icon(OrcaIcons.Play, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Start the camera")
                }
            waiting && still != null -> Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(horizontal = 24.dp)) {
                Surface(
                    shape = androidx.compose.foundation.shape.CircleShape,
                    color = MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.7f),
                ) {
                    LoadingIndicator(Modifier.padding(4.dp).size(44.dp))
                }
                // A long wait with a reason (the cloud camera's busy printer) says so over the last picture.
                controller.waitNote?.let { note ->
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.85f), contentColor = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(top = 8.dp),
                    ) {
                        Text(
                            note,
                            style = MaterialTheme.typography.bodyMedium,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        )
                    }
                }
            }
            waiting -> Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(horizontal = 24.dp)) {
                LoadingIndicator(Modifier.size(48.dp))
                Text(
                    controller.waitNote ?: if (ui == CameraUi.Reconnecting) "Reconnecting to the camera…" else "Connecting to the camera…",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            ui is CameraUi.Failed -> CameraProblem(ui.message, overPicture = still != null, onRetry = controller::retry)
        }
    }

    Box(modifier.then(gestures), contentAlignment = Alignment.Center) {
        if (zoomable) {
            // No rounded clip in fullscreen: the zoomed picture may spill over its box.
            Box(
                Modifier
                    .aspectRatio(controller.aspectRatio)
                    .onSizeChanged { z.picture = it }
                    .semantics { contentDescription = "Printer camera" },
                contentAlignment = Alignment.Center,
                content = pictureContent,
            )
            badge()
            overlay(handle)
        } else {
            Surface(
                modifier = Modifier
                    .aspectRatio(controller.aspectRatio)
                    .onSizeChanged { z.picture = it }
                    .semantics { contentDescription = "Printer camera" },
                shape = MaterialTheme.shapes.extraLarge,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
            ) {
                Box(contentAlignment = Alignment.Center) {
                    pictureContent()
                    badge()
                    overlay(handle)
                }
            }
        }
    }
}

@Composable
private fun CameraProblem(message: String, overPicture: Boolean, onRetry: () -> Unit) {
    // Opaque enough to read; over the last picture a little of it shows through.
    val alpha = if (overPicture) 0.8f else 0.94f
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = alpha), modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier.padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
        ) {
            Icon(OrcaIcons.Videocam, contentDescription = null, tint = MaterialTheme.colorScheme.error)
            Text(
                message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )
            FilledTonalButton(onClick = onRetry, shapes = ButtonDefaults.shapes()) {
                Icon(OrcaIcons.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Try again")
            }
        }
    }
}

internal sealed interface CameraUi {
    data object Connecting : CameraUi

    /** The first picture has been drawn. */
    data object Live : CameraUi

    /** The stream dropped or stalled; a new one is on its way (the last picture stays up meanwhile). */
    data object Reconnecting : CameraUi

    data class Failed(val message: String) : CameraUi
}

/**
 * Decides when a [CameraSession] runs: only while started (lifecycle), not
 * disposed, with a surface, and not showing an error. At most one session
 * runs, and a new one waits until the previous one has released the decoder,
 * because two decoders cannot draw into one surface. Main thread only.
 *
 * Like Bambu Handy it keeps the camera's last picture (in memory and in the
 * app's cache, per printer) and shows it while the stream connects. When
 * pictures stop coming for [STALL_MS], or the stream drops, it reconnects by
 * itself, quietly at first; only a run of failures (or one that retrying
 * cannot fix, such as a wrong access code) shows the problem.
 *
 * A camera next to the one on screen (issue #44) is kept [active] = false:
 * an RTSP camera then stays connected but paused (it draws its first picture,
 * into a surface of its own when no view has it, then asks the camera to
 * pause), so showing it is a PLAY away instead of a whole new connection.
 * Other cameras, and RTSP cameras that refuse to pause, are not run at all
 * while not shown; their last picture stands in.
 */
internal class CameraController(
    private val source: CameraSource,
    autoStart: Boolean,
    private val framesDir: File,
    private val context: android.content.Context,
) : CameraHandle {
    var ui: CameraUi by mutableStateOf(CameraUi.Connecting)

    /** Why it is still waiting, when that takes a while and has a reason (the cloud camera's busy printer); else null. */
    var waitNote: String? by mutableStateOf(null)
        private set

    /** False until the user taps "Start the camera" (when it must not start by itself). */
    var allowed by mutableStateOf(autoStart)
        private set

    /** The last picture seen from this printer's camera, shown while there is no live one. */
    var lastFrame: ImageBitmap? by mutableStateOf(null)
        private set

    /**
     * The picture just moved to another view (fullscreen in or out, a pager page brought back) and that view hasn't
     * drawn a frame yet: its TextureView is black until the next one, so the last picture stays on top till then
     * (otherwise black under "Live" after switching cameras).
     */
    var awaitingFresh by mutableStateOf(false)
        private set

    /** Bumped to replace the picture's TextureView by a new one: the decoder drew pictures the view never showed. */
    var viewGeneration by mutableIntStateOf(0)
        private set

    /** How many times this session's view was replaced (once is enough; a second time, it's the camera). */
    private var viewResets = 0

    /** The view holding the picture has shown one since it got it: only then is it worth copying as the last picture. */
    private var viewShowsPicture = false

    /** On screen. False: kept ready next to the camera on screen (see the class notes). */
    var active by mutableStateOf(true)
        private set

    /** The newest view bound to this camera (see [bind]). */
    private var view: TextureView? = null

    private var recorder: ClipRecorder? = null
    private var recordingNow by mutableStateOf(false)

    override val canRecord: Boolean get() = source.canRecord
    override val isLive: Boolean get() = ui == CameraUi.Live && active
    override val isRecording: Boolean get() = recordingNow
    override val recordedSeconds: Long get() = recorder?.seconds ?: 0

    /** The zoom on screen (1 = whole picture) and its pan in view pixels, for snapshots. */
    var zoom = 1f
    var pan = Offset.Zero

    /** What the picture is seen through: its own box inline, the whole screen in fullscreen. */
    var viewport = IntSize.Zero

    override fun fullPicture(): Bitmap? = (holder ?: view)?.takeIf { isLive }?.bitmap

    override val lastPictureTime: Long get() = lastPictureAt

    override fun snapshot(): Bitmap? {
        val full = (holder ?: view)?.takeIf { isLive }?.bitmap ?: return null
        if (zoom <= 1.01f) return full
        // What the screen shows: the picture scaled about its centre and moved by the pan, seen through
        // the viewport (the picture's own box inline, the whole screen in fullscreen). The bitmap has
        // the view's size, so view pixels and bitmap pixels are the same.
        val seenWidth = if (viewport.width > 0) viewport.width.toFloat() else full.width.toFloat()
        val seenHeight = if (viewport.height > 0) viewport.height.toFloat() else full.height.toFloat()
        val width = minOf(full.width.toFloat(), seenWidth / zoom)
        val height = minOf(full.height.toFloat(), seenHeight / zoom)
        val left = (full.width / 2f - pan.x / zoom - width / 2f).coerceIn(0f, full.width - width)
        val top = (full.height / 2f - pan.y / zoom - height / 2f).coerceIn(0f, full.height - height)
        return Bitmap.createBitmap(full, left.toInt(), top.toInt(), width.toInt().coerceAtLeast(1), height.toInt().coerceAtLeast(1))
    }

    /** How far the picture is turned on show (an OrcaHandy Cam in its mount): a clip says so to its players. */
    @Volatile var recordTurn = 0

    override fun startRecording(file: File) {
        if (recorder != null) return
        val next = ClipRecorder(file, orientation = recordTurn)
        recorder = next
        recordingNow = true
        session?.attach(next)
    }

    override fun stopRecording(): Boolean {
        val current = recorder ?: return false
        recorder = null
        recordingNow = false
        session?.attach(null)
        return current.finish()
    }

    fun requestStart() {
        allowed = true
        update()
    }

    /**
     * False while an OrcaHandy Cam answers only through the internet: the internet link shows it
     * then, and its own address is left alone instead of being dialled every few seconds to keep a
     * neighbour ready.
     */
    private var reachableHere = true

    fun setReachableHere(value: Boolean) {
        if (reachableHere == value) return
        reachableHere = value
        log(if (value) "answers on this network again" else "only reachable through the internet: its own address left alone")
        update()
    }
    var aspectRatio by mutableFloatStateOf(DEFAULT_ASPECT_RATIO)
        private set

    private val main = Handler(Looper.getMainLooper())
    private val key = source.printerKey

    // The camera log (adb logcat -s OrcaCamera): every line names the camera, and each connection gets a number.
    private val logName = source.logName
    private var sessionNumber = 0
    private var firstPictureLogged = true

    private fun log(text: String) {
        OrcaLog.i(CAMERA_TAG, "[$logName] $text")
    }
    private var started = false
    private var disposed = false
    private var texture: SurfaceTexture? = null
    private var session: Playback? = null
    private var stopping: Playback? = null

    /** No new picture for this long means the stream stalled; slow snapshot and MJPEG cameras get longer. */
    private val stallMs = when {
        source is CameraSource.Custom && source.camera.kind == CameraKind.SNAPSHOT -> 20_000L
        source is CameraSource.Custom && source.camera.kind == CameraKind.MJPEG -> 12_000L
        else -> STALL_MS
    }
    private var liveSince = 0L

    /** Only RTSP sessions can pause; a camera that refused to is not kept running off screen. */
    private val canWarm = source is CameraSource.Local || (source is CameraSource.Custom && source.camera.kind == CameraKind.RTSP)
    private var pauseRefused = false
    private val keepsWarm: Boolean get() = canWarm && !pauseRefused

    /** The current session has drawn its first picture (a warm one pauses after it). */
    private var warmedUp = false

    /**
     * RTSP cameras (the printer's, and RTSP cameras of the user's own) take one viewer at a time
     * well: while this view is on screen, the timelapse and the previews take its picture instead
     * of connecting, and it waits for a grab that is already connected (CameraShare).
     */
    private val sharesCamera = canWarm
    private var shareHandle: java.io.Closeable? = null
    private val liveTap = CameraShare.LiveTap { timeoutMs -> liveJpeg(timeoutMs) }

    /** When the camera was last put on screen (uptime ms), until its first new picture is logged. */
    private var shownAt = 0L

    /** When the current session started, and when the last picture was drawn (uptime ms). */
    private var sessionStartedAt = 0L
    private var lastPictureAt = 0L
    private var lastCaptureAt = 0L

    /** Failures in a row since the last picture, and when the next attempt may start. */
    private var failures = 0
    private var retryNotBefore = 0L
    private val connectTimeoutMs = if (source is CameraSource.Cloud) CLOUD_CONNECT_TIMEOUT_MS else CONNECT_TIMEOUT_MS
    private val retry = Runnable { update() }

    private val watchdog = object : Runnable {
        override fun run() {
            if (disposed) return
            check()
            main.postDelayed(this, WATCHDOG_MS)
        }
    }

    init {
        LastFrames.cached(key)?.let(::showStill) ?: LastFrames.load(framesDir, key) { picture ->
            if (lastFrame == null && !disposed) showStill(picture)
        }
        main.postDelayed(watchdog, WATCHDOG_MS)
    }

    /** The view our picture is drawn in now, or null while it has none. */
    private var holder: TextureView? = null

    /** Our picture's view went away; the stream carries on for a moment in case a new view takes it over. */
    private var homeless = false

    /** A new view that appeared while the old one still showed the picture: it gets it when the old one lets go. */
    private var waitingView: TextureView? = null
    // A camera kept warm off screen holds on to its surface; one on screen, or not kept warm, lets it go.
    private val teardown = Runnable { if (active || disposed || !keepsWarm) dropTexture() }

    /**
     * Hooks up a TextureView for the picture. When the stream is already
     * running (the layout was rebuilt, or fullscreen opened), the new view
     * takes over the same surface, so the picture carries on instead of
     * reconnecting. The old view lets go of the surface without releasing it.
     */
    fun bind(textureView: TextureView) {
        log("new view for the picture (${if (texture != null) "stream running" else "no stream yet"})")
        view = textureView
        // Another view still shows the picture: this one stays hidden until it's handed over, so it never draws a
        // surface of its own. A SurfaceTexture moved into a TextureView that already drew one shows no frame at all
        // (closing a camera's fullscreen: black under "Live", then "Reconnecting" for good).
        if (texture != null && !homeless) textureView.visibility = View.INVISIBLE
        textureView.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            // Before the view makes a surface of its own, if ours is free.
            override fun onViewAttachedToWindow(v: View) = takeOver(textureView)
            override fun onViewDetachedFromWindow(v: View) = Unit
        })
        textureView.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                val kept = texture
                if (kept == null || kept === surface) {
                    texture = surface
                    holder = textureView
                    viewShowsPicture = false
                    update()
                } else {
                    // A fresh surface while ours lives on: show ours here instead.
                    takeOver(textureView)
                }
            }

            override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) = Unit

            override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                if (surface !== texture) return true // a fresh one we never used
                log("view let go of the picture (${if (waitingView != null) "a new view is waiting" else "keeping it 2 s"})")
                // A view that showed nothing (a broken one) would be copied as a black picture.
                if (viewShowsPicture) capture(save = true, from = textureView)
                if (holder === textureView) holder = null
                homeless = true
                val next = waitingView
                if (next != null && next !== textureView) {
                    waitingView = null
                    main.post { takeOver(next) }
                } else {
                    main.removeCallbacks(teardown)
                    main.postDelayed(teardown, KEEP_PICTURE_MS)
                }
                return false // kept: the stream still draws into it
            }

            override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {
                if (surface === texture) onPicture()
            }
        }
    }

    private fun takeOver(target: TextureView) {
        val kept = texture ?: return
        if (target === holder) return
        // A view that is already gone again (two quick rebuilds) would hold the picture where nothing
        // ever lets go of it; leave it to the next view, or to the teardown.
        if (!target.isAttachedToWindow) {
            if (waitingView === target) waitingView = null
            if (homeless) {
                main.removeCallbacks(teardown)
                main.postDelayed(teardown, KEEP_PICTURE_MS)
            }
            return
        }
        if (!homeless) {
            waitingView = target // the old view still shows it
            // Hidden until it's handed over (see bind); if the old view never lets go, it shows anyway after a while.
            if (target.surfaceTexture == null && target.visibility == View.VISIBLE) target.visibility = View.INVISIBLE
            main.postDelayed({
                if (waitingView === target && target.visibility != View.VISIBLE) {
                    log("the old view kept the picture: the new one shows its own")
                    target.visibility = View.VISIBLE
                }
            }, WAIT_FOR_PICTURE_MS)
            return
        }
        val own = target.surfaceTexture
        if (own != null && own !== kept) {
            // It drew a surface of its own already: moved into it, ours would show nothing. The stream starts over on
            // the view's own surface instead, with the last picture up meanwhile.
            log("the new view has its own surface: the stream starts over there")
            dropTexture()
            texture = own
            holder = target
            viewShowsPicture = false
            target.visibility = View.VISIBLE
            awaitingFresh = true
            update()
            return
        }
        homeless = false
        main.removeCallbacks(teardown)
        val moved = runCatching { target.setSurfaceTexture(kept) }.logFailure(CAMERA_TAG, "[$logName] moving the picture to a new view").isSuccess
        target.visibility = View.VISIBLE
        if (moved) {
            holder = target
            viewShowsPicture = false
            awaitingFresh = true
            log("picture moved to a new view, stream kept")
        } else {
            log("could not move the picture, reconnecting")
            // Could not move it: start over on the new view's own surface.
            homeless = true
            dropTexture()
            target.surfaceTexture?.let { fresh ->
                texture = fresh
                holder = target
                update()
            }
        }
    }

    /** The picture's view is gone for good: stop the stream and free its surface. */
    private fun dropTexture() {
        if (!homeless) return
        homeless = false
        // A hidden view waiting for the picture shows now, and makes a surface of its own.
        waitingView?.let { if (it.visibility != View.VISIBLE) it.visibility = View.VISIBLE }
        waitingView = null
        val kept = texture ?: return
        log("no view took the picture, stream stopped")
        texture = null
        holder = null
        session?.let { stop(it) }
        // The decoder may still be drawing into it: then the session frees it when it is done.
        val owner = stopping
        if (!(owner != null && owner.releaseTextureWhenDone(kept))) kept.release()
    }

    private fun onPicture() {
        if (session == null) return
        if (awaitingFresh) awaitingFresh = false
        viewShowsPicture = true
        val now = SystemClock.uptimeMillis()
        lastPictureAt = now
        if (!firstPictureLogged) {
            firstPictureLogged = true
            log("session #$sessionNumber: first picture on screen ${now - sessionStartedAt} ms after it started${if (failures > 0) " (after $failures failed tries)" else ""}")
        }
        if (ui != CameraUi.Live) {
            ui = CameraUi.Live
            liveSince = now
            waitNote = null
        }
        // Failures are forgiven only once the stream has stayed up a while, so one that gives a
        // picture and stalls again still reaches the error instead of reconnecting forever.
        if (failures > 0 && now - liveSince > STABLE_MS) failures = 0
        // Keep a recent picture for the next time the stream drops or the screen opens.
        if (now - lastCaptureAt >= CAPTURE_EVERY_MS) capture(save = false)
    }

    /** On screen (true) or kept ready next to it (false); see the class notes. */
    fun putOnScreen(value: Boolean) {
        if (active == value) return
        if (!value && viewShowsPicture) capture(save = true)
        active = value
        log(if (value) "camera shown" else "camera kept ready off screen")
        if (value) {
            // Shown again: a paused stream plays on, and the watchdog gives it the full grace. Its view may need a
            // fresh frame before it shows anything: the last picture stays up till then.
            awaitingFresh = true
            val now = SystemClock.uptimeMillis()
            lastPictureAt = now
            sessionStartedAt = now
            shownAt = now
            session?.setPlaying(true)
            if (ui is CameraUi.Failed) {
                ui = CameraUi.Connecting
                failures = 0
                retryNotBefore = 0
            }
            // Its own surface, if no view takes it over soon, goes as it would for any view that left.
            if (homeless) {
                main.removeCallbacks(teardown)
                main.postDelayed(teardown, KEEP_PICTURE_MS)
            }
        } else if (warmedUp) {
            session?.setPlaying(false)
        }
        update()
    }

    private fun onRendered(from: Playback) {
        if (from !== session) return
        if (active && shownAt > 0) {
            log("new picture ${SystemClock.uptimeMillis() - shownAt} ms after the camera was shown (${if (warmedUp) "kept ready" else "new connection"})")
            shownAt = 0
        }
        warmedUp = true
        if (!active) from.setPlaying(false)
    }

    private fun onCannotPause(from: Playback) {
        if (from !== session || pauseRefused) return
        log("camera can't pause, not kept running off screen")
        pauseRefused = true
        update()
    }

    fun setStarted(value: Boolean) {
        if (!value && viewShowsPicture) capture(save = true)
        started = value
        // Coming back to the screen is a fresh attempt, whatever went wrong before.
        if (value && ui is CameraUi.Failed) {
            ui = CameraUi.Connecting
            failures = 0
            retryNotBefore = 0
        }
        update()
    }

    fun retry() {
        if (ui !is CameraUi.Failed) return
        // A tap on Try again asks Bambu Cloud again, even right after it refused.
        (source as? CameraSource.Cloud)?.cloud?.forgetCameraRefusal()
        ui = CameraUi.Connecting
        failures = 0
        retryNotBefore = 0
        update()
    }

    /** The last pull-to-refresh count seen, -1 before the first: only a new pull acts, not the view coming back. */
    private var seenRetryKey = -1

    /**
     * The page's pull-to-refresh count. Acts only when it changed since this controller last saw it: the view
     * comes back on screen (a rotation, fullscreen closing) with the same count, and that is no pull.
     */
    fun onRetryKey(key: Int) {
        val first = seenRetryKey < 0
        if (key == seenRetryKey) return
        seenRetryKey = key
        if (!first) tryNow()
    }

    /** Pull to refresh: a failed camera starts over, one waiting to retry stops waiting. A live one is left alone. */
    fun tryNow() {
        if (ui is CameraUi.Failed) {
            retry()
            return
        }
        // A pull while Bambu Cloud waits between asks asks now, like Try again.
        if (waitNote != null) (source as? CameraSource.Cloud)?.cloud?.forgetCameraRefusal()
        failures = 0
        retryNotBefore = 0
        main.removeCallbacks(retry)
        update()
    }

    fun dispose() {
        if (viewShowsPicture) capture(save = true)
        disposed = true
        main.removeCallbacks(watchdog)
        main.removeCallbacks(retry)
        main.removeCallbacks(teardown)
        dropTexture()
        update()
    }

    private fun showStill(picture: Bitmap) {
        lastFrame = picture.asImageBitmap()
        // Until the stream says otherwise, the box takes the remembered picture's shape.
        if (ui != CameraUi.Live && picture.height > 0) aspectRatio = (picture.width.toFloat() / picture.height).coerceIn(0.25f, 4f)
    }

    /** Copies the picture on screen (scaled down) as the last frame; [save] also writes it to the cache. */
    private fun capture(save: Boolean, from: TextureView? = holder ?: view) {
        val textureView = from ?: return
        // Off screen, the view may not have drawn the newest picture: it must not replace a good one.
        if (!active) return
        if (ui != CameraUi.Live || !textureView.isAvailable || textureView.width <= 0 || textureView.height <= 0) return
        val width = minOf(textureView.width, STILL_MAX_WIDTH)
        val height = (width * textureView.height.toFloat() / textureView.width).toInt().coerceAtLeast(1)
        val picture = runCatching { textureView.getBitmap(width, height) }.logFailure(CAMERA_TAG, "[$logName] copying the picture off the view").getOrNull()?.takeUnless { it.isEmptyCopy() }
        if (picture == null) {
            // A view letting go of its surface has nothing left to copy: save the last good picture instead.
            if (save) LastFrames.cached(key)?.let { LastFrames.save(framesDir, key, it) }
            return
        }
        lastCaptureAt = SystemClock.uptimeMillis()
        lastFrame = picture.asImageBitmap()
        LastFrames.remember(key, picture)
        if (save) LastFrames.save(framesDir, key, picture)
    }

    /** Once a second: a live stream with no new picture, or a connection that never gets one, starts over. */
    private fun check() {
        // A paused camera sends nothing, by design; it is watched again once shown.
        if (!active) return
        val current = session ?: return
        val now = SystemClock.uptimeMillis()
        val stalled = ui == CameraUi.Live && now - lastPictureAt > stallMs
        val silent = ui != CameraUi.Live && ui !is CameraUi.Failed && now - sessionStartedAt > connectTimeoutMs
        // The decoder still draws, but the view shows none of it: the view is broken, not the camera (thirty
        // pictures a second went into a view that showed nothing, and each new connection into the same view). A new
        // view takes the picture instead of a new connection; once per session, then it's the camera after all.
        val drawn = current.lastDrawnAt
        if ((stalled || silent) && viewResets == 0 && drawn > maxOf(lastPictureAt, sessionStartedAt) && now - drawn < VIEW_CHECK_MS) {
            viewResets++
            log("session #$sessionNumber: the decoder draws but the view shows nothing: a new view for the picture")
            lastPictureAt = now
            sessionStartedAt = now
            awaitingFresh = true
            viewShowsPicture = false
            viewGeneration++
            return
        }
        when {
            // A stall counts as a failure: same back-off, and after a run of them the problem shows.
            ui == CameraUi.Live && now - lastPictureAt > stallMs -> {
                log("session #$sessionNumber: no new picture for ${now - lastPictureAt} ms (limit $stallMs ms): starting over")
                failed(current, "The camera stopped sending pictures.", retryable = true)
            }
            ui != CameraUi.Live && ui !is CameraUi.Failed && now - sessionStartedAt > connectTimeoutMs -> {
                log("session #$sessionNumber: still no picture ${now - sessionStartedAt} ms after it started (limit $connectTimeoutMs ms): starting over")
                failed(current, "The camera isn’t answering.", retryable = true)
            }
        }
    }

    private fun failed(from: Playback, message: String, retryable: Boolean, retryInMs: Long = 0L) {
        if (from !== session) return
        from.markBroken()
        if (ui == CameraUi.Live && viewShowsPicture) capture(save = true)
        if (retryable && retryInMs > 0) {
            // The source paces itself (Bambu Cloud after a refusal) and will ask again by itself: wait as long
            // as it says, without spending a quiet retry, and look again at least every 15 s so its words
            // ("again in 40 s…") stay current. Otherwise a wait of minutes ran out the six quiet retries and
            // left a "trying again" message over a camera that had given up.
            ui = if (lastFrame != null || ui == CameraUi.Live || ui == CameraUi.Reconnecting) CameraUi.Reconnecting else CameraUi.Connecting
            val delay = retryInMs.coerceIn(1_000L, CLOUD_WAIT_LOOK_EVERY_MS)
            retryNotBefore = SystemClock.uptimeMillis() + delay
            waitNote = message
            log("session #$sessionNumber: the source asks again in $retryInMs ms (\"$message\"): looking again in $delay ms")
            stop(from)
            return
        }
        failures++
        if (retryable && failures <= QUIET_RETRIES) {
            // Quietly, with the last picture up: most drops are over in a second or two.
            ui = if (lastFrame != null || ui == CameraUi.Live || ui == CameraUi.Reconnecting) CameraUi.Reconnecting else CameraUi.Connecting
            // The cloud camera's printer stays busy for up to about two minutes after a remote viewer leaves.
            val delays = if (source is CameraSource.Cloud) CLOUD_RETRY_DELAYS_MS else RETRY_DELAYS_MS
            val delay = delays[(failures - 1).coerceAtMost(delays.lastIndex)]
            retryNotBefore = SystemClock.uptimeMillis() + delay
            waitNote = if (source is CameraSource.Cloud) message else null
            log("session #$sessionNumber failed: \"$message\" (failure $failures in a row): trying again in $delay ms, quietly")
        } else {
            ui = CameraUi.Failed(message)
            waitNote = null
            log("session #$sessionNumber failed: \"$message\" (failure $failures in a row${if (!retryable) ", retrying cannot fix it" else ""}): showing the problem")
        }
        stop(from)
    }

    private fun update() {
        updateSession()
        syncShare()
    }

    /** Offers this view's picture to grabs while it is on screen with a session (see [sharesCamera]). */
    private fun syncShare() {
        val offer = sharesCamera && active && !disposed && session != null
        if (offer && shareHandle == null) shareHandle = CameraShare.register(key, liveTap)
        if (!offer) {
            shareHandle?.close()
            shareHandle = null
        }
    }

    /**
     * Off the main thread: the live picture as a JPEG at the stream's own size, waiting up to
     * [timeoutMs] for the first one (the view may still be connecting); null if none comes.
     */
    private fun liveJpeg(timeoutMs: Long): ByteArray? {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            val result = java.util.concurrent.atomic.AtomicReference<Bitmap?>()
            val done = java.util.concurrent.CountDownLatch(1)
            main.post {
                result.set(liveBitmap())
                done.countDown()
            }
            if (!done.await(1, java.util.concurrent.TimeUnit.SECONDS)) return null
            result.get()?.let { picture ->
                val out = java.io.ByteArrayOutputStream()
                picture.compress(Bitmap.CompressFormat.JPEG, SHARED_JPEG_QUALITY, out)
                picture.recycle()
                return out.toByteArray()
            }
            Thread.sleep(250)
        }
        return null
    }

    /** Main thread: the picture on screen now, at full size, or null while there is no live one. */
    private fun liveBitmap(): Bitmap? {
        if (disposed || !active || ui != CameraUi.Live) return null
        val textureView = holder ?: return null
        if (!textureView.isAvailable) return null
        val width = SHARED_FRAME_WIDTH
        val height = (width / aspectRatio).toInt().coerceAtLeast(1)
        return runCatching { textureView.getBitmap(width, height) }.logFailure(CAMERA_TAG, "[$logName] copying the picture off the view").getOrNull()?.takeUnless { it.isEmptyCopy() }
    }

    private fun updateSession() {
        val wanted = started && !disposed && allowed && reachableHere && ui !is CameraUi.Failed && (active || keepsWarm)
        if (wanted && texture == null && !active) {
            // Kept warm with no view: the stream draws into a surface of its own until a view takes it over.
            texture = SurfaceTexture(false)
            homeless = true
        }
        val surfaceTexture = texture
        session?.let { if (!wanted || surfaceTexture == null) stop(it) }
        if (!wanted || surfaceTexture == null || session != null || stopping != null) return
        val wait = retryNotBefore - SystemClock.uptimeMillis()
        if (wait > 0) {
            main.removeCallbacks(retry)
            main.postDelayed(retry, wait)
            return
        }
        // RTSP cameras need not wait for a one-picture grab (the timelapse, a preview): both share the
        // app's one connection to the camera (CameraPool), so neither cuts the other off.
        val surface = Surface(surfaceTexture)
        sessionNumber++
        val next = try {
            createPlayback(
                source = source,
                context = context,
                surface = surface,
                logPrefix = "[$logName #$sessionNumber]",
                onVideoSize = { from, ratio -> if (from === session) aspectRatio = ratio.coerceIn(0.25f, 4f) },
                onFailure = { from, message, retryable, retryInMs -> failed(from, message, retryable, retryInMs) },
                onRendered = ::onRendered,
                onCannotPause = ::onCannotPause,
            )
        } catch (error: IllegalArgumentException) {
            // Only an unusable printer address gets here.
            log("address not valid (${error.javaClass.simpleName}), nothing opened")
            surface.release()
            ui = CameraUi.Failed(
                if (source is CameraSource.Custom) "Camera address not valid. Check its settings." else "Printer address not valid. Check its settings.",
            )
            return
        }
        session = next
        warmedUp = false
        firstPictureLogged = false
        viewResets = 0
        log("session #$sessionNumber connecting (${source.kindWords})${if (active) "" else " off screen, to keep it ready"}${if (failures > 0) ", try ${failures + 1}" else ""}")
        sessionStartedAt = SystemClock.uptimeMillis()
        if (ui !is CameraUi.Reconnecting) ui = CameraUi.Connecting
        recorder?.let { next.attach(it) }
        next.start()
    }

    private fun stop(target: Playback) {
        if (session === target) session = null
        stopping = target
        val stoppingAt = SystemClock.uptimeMillis()
        target.stop {
            log("a session stopped (closing took ${SystemClock.uptimeMillis() - stoppingAt} ms)")
            main.post {
                if (stopping === target) stopping = null
                update()
            }
        }
    }
}

private fun createPlayback(
    source: CameraSource,
    context: android.content.Context,
    surface: Surface,
    /** "[printer 1234 #3]": how this connection's lines start in the camera log. */
    logPrefix: String,
    onVideoSize: (Playback, Float) -> Unit,
    /** Message, and whether trying again could help. */
    onFailure: (Playback, String, Boolean, Long) -> Unit,
    onRendered: (Playback) -> Unit,
    onCannotPause: (Playback) -> Unit,
): Playback = when {
    // HLS, MJPEG and snapshot cameras: a dropped stream is worth another try.
    source is CameraSource.Custom && source.camera.kind == CameraKind.HLS ->
        HlsPlayback(source.camera, context, surface, onVideoSize) { from, message -> onFailure(from, message, true, 0L) }
    source is CameraSource.Custom && source.camera.kind != CameraKind.RTSP ->
        StillPlayback(source.camera, surface, onVideoSize) { from, message -> onFailure(from, message, true, 0L) }
    else -> CameraSession(source, surface, logPrefix, onVideoSize, onFailure, onRendered, onCannotPause)
}

/**
 * The last picture of each printer's camera: in memory for this run of the
 * app, and as a small JPEG in the app's cache for the next one. Keyed by the
 * printer; the file name is a hash, not the serial.
 */
/** The latest picture this run of the app has of [source]'s camera (the share card, issue #28), or null. */
internal fun latestCameraPicture(source: CameraSource): Bitmap? = LastFrames.cached(source.printerKey)

/** Keeps [picture] as [key]'s latest, for views that draw without a controller (the remote and relay views). */
internal fun rememberCameraPicture(key: String, picture: Bitmap) = LastFrames.remember(key, picture)

private object LastFrames {
    private val memory = ConcurrentHashMap<String, Bitmap>()
    private val io = Executors.newSingleThreadExecutor { task -> Thread(task, "camera-last-frame").apply { isDaemon = true } }
    private val main = Handler(Looper.getMainLooper())

    fun cached(key: String): Bitmap? = memory[key]

    fun remember(key: String, picture: Bitmap) {
        memory[key] = picture
    }

    /** Reads [key]'s picture from [dir] in the background; [done] runs on the main thread, only if there is one. */
    fun load(dir: File, key: String, done: (Bitmap) -> Unit) {
        io.execute {
            val picture = memory[key] ?: runCatching { BitmapFactory.decodeFile(File(dir, fileName(key)).path) }.logFailure(CAMERA_TAG, "reading a kept camera picture").getOrNull()
            if (picture != null) {
                memory.putIfAbsent(key, picture)
                main.post { done(picture) }
            }
        }
    }

    fun save(dir: File, key: String, picture: Bitmap) {
        memory[key] = picture
        io.execute {
            runCatching {
                dir.mkdirs()
                val file = File(dir, fileName(key))
                val partial = File(dir, fileName(key) + ".part")
                partial.outputStream().use { picture.compress(Bitmap.CompressFormat.JPEG, STILL_JPEG_QUALITY, it) }
                partial.renameTo(file)
            }.logFailure(CAMERA_TAG, "keeping a camera picture")
        }
    }

    private fun fileName(key: String): String = "%08x.jpg".format(key.hashCode())
}

/**
 * TextureView.getBitmap returns the new bitmap untouched, fully transparent, when the view has no
 * layer to copy from: in onSurfaceTextureDestroyed the layer is already gone. Saved as a JPEG that is
 * pure black, and every printer's saved picture was. A decoded video
 * picture is opaque everywhere, so a few transparent sample points mean an empty copy.
 */
private fun Bitmap.isEmptyCopy(): Boolean {
    if (width <= 0 || height <= 0) return true
    for (fy in 1..3) for (fx in 1..3) {
        if (android.graphics.Color.alpha(getPixel(width * fx / 4, height * fy / 4)) != 0) return false
    }
    return true
}

/**
 * One RTSP session and one decoder. The RTSP client's thread hands access
 * units over a small bounded queue to a decoder thread, which feeds MediaCodec
 * and renders each picture to [surface] as soon as it is decoded (live view,
 * not smooth playback). If the decoder falls behind, the queue is emptied and
 * decoding resumes at the next keyframe instead of building up delay.
 */
private class CameraSession(
    private val source: CameraSource,
    private val surface: Surface,
    /** How this connection's lines start in the camera log. */
    private val logPrefix: String,
    private val onVideoSize: (Playback, Float) -> Unit,
    /** Message, and whether trying again could help (false for a wrong access code, say). */
    private val onFailure: (Playback, String, Boolean, Long) -> Unit,
    /** The first picture was drawn after the start or after playing again (main thread). */
    private val onRendered: (Playback) -> Unit,
    /** The camera refused to pause, so it would stream on unseen (main thread). */
    private val onCannotPause: (Playback) -> Unit,
) : CameraListener, Playback {
    private val main = Handler(Looper.getMainLooper())
    private val queue = LinkedBlockingQueue<Any>(QUEUE_CAPACITY)
    private val stopped = AtomicBoolean(false)
    private val client = source.connect(this)
    private val decoder = Thread({ decodeLoop() }, "camera-decoder").apply { isDaemon = true }
    private val lock = Any()
    private var finished = false
    private var textureToRelease: SurfaceTexture? = null

    @Volatile private var waitingForKeyFrame = false
    @Volatile private var latestFormat: VideoFormat? = null

    /** Something went wrong (the connection or the decoder): the connection is not worth keeping. */
    @Volatile private var broken = false

    /** At least one picture was drawn: the connection works. */
    @Volatile private var drewOnce = false

    @Volatile override var lastDrawnAt = 0L
        private set
    @Volatile private var recorder: ClipRecorder? = null

    /** False while kept ready off screen: the camera is asked to pause, and nothing is decoded meanwhile. */
    @Volatile private var playing = true
    private val renderPending = AtomicBoolean(true)

    // The camera log: the decoder's side (see CameraListener.onLog for the connection's).
    @Volatile private var startedAt = 0L
    @Volatile private var clipFailureLogged = false
    private val stats = DecoderStats()

    private fun log(text: String) {
        OrcaLog.i(CAMERA_TAG, "$logPrefix $text")
    }

    override fun onLog(line: String) = log("rtsp $line")

    override fun setPlaying(playing: Boolean) {
        if (this.playing == playing) return
        this.playing = playing
        if (playing) {
            // The picture carries on from the next keyframe (the camera sends one on PLAY).
            waitingForKeyFrame = true
            renderPending.set(true)
        } else {
            // What is still queued would only be drawn where nobody looks.
            queue.clear()
        }
        client.setPlaying(playing)
    }

    override fun onPauseRefused() {
        post { if (!stopped.get()) onCannotPause(this) }
    }

    /** Starts (or with null stops) feeding a clip recorder; it gets the current format at once. */
    override fun attach(next: ClipRecorder?) {
        clipFailureLogged = false
        next?.let { clip -> latestFormat?.let { runCatching { clip.onFormat(it) }.logFailure(CAMERA_TAG, "$logPrefix giving the clip its format") } }
        recorder = next
    }

    override fun start() {
        startedAt = SystemClock.uptimeMillis()
        decoder.start()
        client.start()
    }

    /** Stops in the background (closing the connection can take a moment), then calls [onStopped] on some thread. */
    override fun stop(onStopped: () -> Unit) {
        if (!stopped.compareAndSet(false, true)) return
        Thread({
            // The connection is shared and kept for later (CameraPool), unless it failed.
            client.close(reusable = !broken)
            decoder.join(DECODER_STOP_MS)
            onStopped()
        }, "camera-stop").apply { isDaemon = true }.start()
    }

    /** Hands over [texture] to release after the decoder is gone; false if it is gone already. */
    override fun releaseTextureWhenDone(texture: SurfaceTexture): Boolean = synchronized(lock) {
        if (finished) {
            false
        } else {
            textureToRelease = texture
            true
        }
    }

    // CameraListener: called on the RTSP client's thread.

    override fun onFormat(format: VideoFormat) {
        latestFormat = format
        recorder?.let { clip -> runCatching { clip.onFormat(format) }.logFailure(CAMERA_TAG, "$logPrefix giving the clip its format") }
        enqueue(format)
        format.displayAspectRatio?.let { ratio -> post { onVideoSize(this, ratio) } }
    }

    override fun onAccessUnit(unit: AccessUnit) {
        // The clip gets every picture, even ones the screen skips to catch up.
        recorder?.let { clip ->
            runCatching { clip.onAccessUnit(unit) }.onFailure {
                // Once per clip: this runs for every picture.
                if (!clipFailureLogged) {
                    clipFailureLogged = true
                    log("clip: a picture was not recorded (${it.javaClass.simpleName})")
                }
            }
        }
        // Paused: what still arrives (the camera has yet to take the PAUSE in) is not decoded.
        if (!playing) return
        stats.arrived(unit.presentationTimeUs)
        if (waitingForKeyFrame) {
            if (!unit.isKeyFrame) {
                stats.skipped++
                return
            }
            waitingForKeyFrame = false
            latestFormat?.let { queue.offer(it) }
        }
        enqueue(unit)
    }

    override fun markBroken() {
        broken = true
    }

    override fun onError(error: CameraException) {
        broken = true
        val retryable = when (error.reason) {
            CameraException.Reason.WRONG_ACCESS_CODE,
            CameraException.Reason.PRINTER_IDENTITY,
            CameraException.Reason.REFUSED,
            CameraException.Reason.NOT_AVAILABLE -> false
            else -> true
        }
        // The client's own words talk about the printer; a camera of the user's own gets its own.
        fail(if (source is CameraSource.Custom) customCameraMessage(error) else error.message ?: "The camera stopped.", retryable, error.retryInMs)
    }

    private fun enqueue(item: Any) {
        if (!queue.offer(item)) {
            queue.clear()
            waitingForKeyFrame = true
            stats.overflows++
            log("decoder fell behind (${QUEUE_CAPACITY} pictures waiting): dropped them, carrying on from the next keyframe")
        }
    }

    private fun fail(message: String, retryable: Boolean, retryInMs: Long = 0L) {
        broken = true
        if (!stopped.get()) post { onFailure(this, message, retryable, retryInMs) }
    }

    private fun post(action: () -> Unit) {
        main.post(action)
    }

    // Decoder thread.

    private fun decodeLoop() {
        var codec: MediaCodec? = null
        var configured: VideoFormat? = null
        var needKeyFrame = true
        val info = MediaCodec.BufferInfo()
        try {
            while (!stopped.get()) {
                when (val item = queue.poll(POLL_MS, TimeUnit.MILLISECONDS)) {
                    is VideoFormat -> if (!item.hasSameParameterSets(configured)) {
                        codec?.let { releaseQuietly(it) }
                        codec = null
                        val began = SystemClock.uptimeMillis()
                        codec = createDecoder(item)
                        log(
                            "decoder ${codec.name} ready for ${item.width ?: "?"}x${item.height ?: "?"} in ${SystemClock.uptimeMillis() - began} ms" +
                                (if (configured != null) " (new parameter sets)" else "") + (if (lowLatency) ", low-latency mode" else ""),
                        )
                        configured = item
                        needKeyFrame = true
                    }
                    is AccessUnit -> {
                        val current = codec
                        if (current != null && (!needKeyFrame || item.isKeyFrame)) {
                            val queued = queueInput(current, item, info)
                            if (!queued) {
                                stats.skipped++
                                log("decoder had no free input in time: skipping to the next keyframe")
                            }
                            needKeyFrame = !queued
                        } else if (current != null) {
                            stats.skipped++
                        }
                    }
                }
                codec?.let { drainOutput(it, info) }
                stats.summary(SystemClock.uptimeMillis())?.let(::log)
            }
        } catch (error: Exception) {
            // Usually a hiccup (a codec reset); a phone that truly can't decode it fails every retry.
            log("decoder FAILED: ${dev.skye.orcahandy.core.lan.camera.RtspCameraClient.causes(error)}")
            fail("Can't decode the camera’s video.", retryable = true)
        } finally {
            codec?.let { releaseQuietly(it) }
            surface.release()
            val texture = synchronized(lock) {
                finished = true
                textureToRelease.also { textureToRelease = null }
            }
            texture?.release()
        }
    }

    private fun createDecoder(format: VideoFormat): MediaCodec {
        val mediaFormat = MediaFormat.createVideoFormat(MIME, format.width ?: FALLBACK_WIDTH, format.height ?: FALLBACK_HEIGHT).apply {
            setByteBuffer("csd-0", ByteBuffer.wrap(format.csd0()))
            setByteBuffer("csd-1", ByteBuffer.wrap(format.csd1()))
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, MAX_INPUT_BYTES)
        }
        val codec = MediaCodec.createDecoderByType(MIME)
        try {
            lowLatency = false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                codec.codecInfo.getCapabilitiesForType(MIME).isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_LowLatency)
            ) {
                mediaFormat.setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
                lowLatency = true
            }
            codec.configure(mediaFormat, surface, null, 0)
            codec.start()
            return codec
        } catch (error: Exception) {
            codec.release()
            throw error
        }
    }

    /** Returns false when the unit had to be dropped (the decoder must then restart at a keyframe). */
    private fun queueInput(codec: MediaCodec, unit: AccessUnit, info: MediaCodec.BufferInfo): Boolean {
        var index = -1
        for (attempt in 0 until INPUT_ATTEMPTS) {
            if (stopped.get()) return false
            index = codec.dequeueInputBuffer(INPUT_TIMEOUT_US)
            if (index >= 0) break
            drainOutput(codec, info)
        }
        if (index < 0) return false
        val buffer = codec.getInputBuffer(index)
        if (buffer == null || unit.data.size > buffer.capacity()) {
            codec.queueInputBuffer(index, 0, 0, unit.presentationTimeUs, 0)
            return false
        }
        buffer.clear()
        buffer.put(unit.data)
        if (unit.hidden) {
            if (hiddenPictures.size > MAX_HIDDEN_TRACKED) hiddenPictures.clear()
            hiddenPictures += unit.presentationTimeUs
        }
        val flags = if (unit.isKeyFrame) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
        codec.queueInputBuffer(index, 0, unit.data.size, unit.presentationTimeUs, flags)
        return true
    }

    private fun drainOutput(codec: MediaCodec, info: MediaCodec.BufferInfo) {
        repeat(MAX_OUTPUTS_PER_DRAIN) {
            if (stopped.get()) return
            when (val index = codec.dequeueOutputBuffer(info, 0)) {
                MediaCodec.INFO_TRY_AGAIN_LATER -> return
                MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> outputAspectRatio(codec.outputFormat)?.let { ratio ->
                    post { onVideoSize(this, ratio) }
                }
                else -> if (index >= 0) {
                    if (hiddenPictures.remove(info.presentationTimeUs)) {
                        // An older picture, decoded only for the ones after it.
                        codec.releaseOutputBuffer(index, false)
                        stats.hidden++
                        return@repeat
                    }
                    // Live view, paced: shown at its own rhythm, at most a fraction of a second behind.
                    codec.releaseOutputBuffer(index, showAt(info.presentationTimeUs))
                    drewOnce = true
                    lastDrawnAt = SystemClock.uptimeMillis()
                    stats.drawn(info.presentationTimeUs)?.let { delay ->
                        log("first picture shown ${SystemClock.uptimeMillis() - startedAt} ms after this view started ($delay ms from arriving to decoded)")
                    }
                    if (renderPending.compareAndSet(true, false)) post { if (!stopped.get()) onRendered(this) }
                }
            }
        }
    }

    /** Whether the decoder was asked for its low-latency mode (decoder thread). */
    private var lowLatency = false

    /** Presentation times of pictures to decode but not show (decoder thread). */
    private val hiddenPictures = HashSet<Long>()

    /**
     * Pacing (decoder thread): a picture shows at its presentation time plus this offset (System.nanoTime
     * base) plus [PACING_DELAY_NS], so pictures that arrive unevenly show evenly; re-anchored when one
     * comes late, or when they pile up (then they show at once: the delay never creeps up).
     */
    private var paceAnchorNs = Long.MIN_VALUE

    /** When a picture decoded at [presentationTimeUs] should show (System.nanoTime). */
    private fun showAt(presentationTimeUs: Long): Long {
        val now = System.nanoTime()
        val pts = presentationTimeUs * 1_000
        if (paceAnchorNs == Long.MIN_VALUE) {
            paceAnchorNs = now - pts
            return now
        }
        val target = pts + paceAnchorNs + PACING_DELAY_NS
        if (target < now || target > now + PACING_DELAY_NS + PACING_SLACK_NS) {
            // Late (the network held it up), piled up after a hiccup, or a jump in time: show it now.
            paceAnchorNs = now - pts - PACING_DELAY_NS
            stats.reanchored++
            return now
        }
        return target
    }

    /** The decoder's own idea of the picture, used when the SPS could not be parsed. */
    private fun outputAspectRatio(format: MediaFormat): Float? {
        if (latestFormat?.displayAspectRatio != null) return null
        val width = if (format.containsKey(KEY_CROP_RIGHT) && format.containsKey(KEY_CROP_LEFT)) {
            format.getInteger(KEY_CROP_RIGHT) - format.getInteger(KEY_CROP_LEFT) + 1
        } else {
            format.getInteger(MediaFormat.KEY_WIDTH)
        }
        val height = if (format.containsKey(KEY_CROP_BOTTOM) && format.containsKey(KEY_CROP_TOP)) {
            format.getInteger(KEY_CROP_BOTTOM) - format.getInteger(KEY_CROP_TOP) + 1
        } else {
            format.getInteger(MediaFormat.KEY_HEIGHT)
        }
        return if (width > 0 && height > 0) width.toFloat() / height else null
    }

    private fun releaseQuietly(codec: MediaCodec) {
        try {
            codec.stop()
        } catch (ignored: Exception) {
            // Already stopped or broken.
        }
        try {
            codec.release()
        } catch (ignored: Exception) {
            // Nothing left to do.
        }
    }
}

/**
 * The decoder's numbers for the camera log: how long each picture takes from arriving off the
 * network to being drawn, how many were drawn and skipped, every [SUMMARY_EVERY_MS].
 */
private class DecoderStats {
    /** When each picture arrived (uptime ms), by its presentation time; written on the client thread. */
    private val arrivals = ConcurrentHashMap<Long, Long>()
    @Volatile var skipped = 0
    @Volatile var overflows = 0

    /** Pictures decoded but not shown (a joining viewer's older ones), and pacing re-anchors (late or piled up). */
    var hidden = 0
    var reanchored = 0
    private var drawnCount = 0
    private var delaySum = 0L
    private var delayMax = 0L
    private var periodStart = 0L
    private var firstDrawn = true

    fun arrived(presentationTimeUs: Long) {
        // Bounded: entries go when drawn; skipped pictures would otherwise pile up.
        if (arrivals.size > MAX_TRACKED) arrivals.clear()
        arrivals[presentationTimeUs] = SystemClock.uptimeMillis()
    }

    /** A picture was drawn. Returns its delay (ms) when it is the first one, so that gets a line. */
    fun drawn(presentationTimeUs: Long): Long? {
        val now = SystemClock.uptimeMillis()
        if (periodStart == 0L) periodStart = now
        val delay = arrivals.remove(presentationTimeUs)?.let { now - it }
        drawnCount++
        if (delay != null) {
            delaySum += delay
            if (delay > delayMax) delayMax = delay
        }
        if (!firstDrawn) return null
        firstDrawn = false
        return delay ?: -1
    }

    /** Every [SUMMARY_EVERY_MS], a line on the decoder's side; null in between. Decoder thread. */
    fun summary(now: Long): String? {
        if (periodStart == 0L || now - periodStart < SUMMARY_EVERY_MS) return null
        val seconds = (now - periodStart) / 1000.0
        val line = ("decoder, last %.1f s: drew %d pictures (%.1f fps), %s, %d decoded unseen (joined mid-stream), " +
            "pacing reset %d times (late or piled up), skipped %d waiting for a keyframe, fell behind %d times").format(
            java.util.Locale.ROOT,
            seconds,
            drawnCount,
            drawnCount / seconds,
            if (drawnCount > 0) "arriving to decoded %d ms on average, %d ms at most".format(java.util.Locale.ROOT, delaySum / drawnCount, delayMax) else "nothing drawn",
            hidden,
            reanchored,
            skipped,
            overflows,
        )
        periodStart = now
        drawnCount = 0
        delaySum = 0
        delayMax = 0
        skipped = 0
        overflows = 0
        hidden = 0
        reanchored = 0
        return line
    }

    private companion object {
        const val SUMMARY_EVERY_MS = 10_000L
        const val MAX_TRACKED = 240
    }
}

private const val DEFAULT_ASPECT_RATIO = 16f / 9f

/** A picture handed to the timelapse or a preview from the live view: the stream's full width (1080p printers). */
private const val SHARED_FRAME_WIDTH = 1920
private const val SHARED_JPEG_QUALITY = 88
private const val CAMERA_TAG = "OrcaCamera"

/** How long a running picture waits for a new view after its view went away (a rotation takes a frame or two). */
private const val KEEP_PICTURE_MS = 2_000L

/** How long a new view waits, hidden, for the old one to hand over the picture before it shows its own. */
private const val WAIT_FOR_PICTURE_MS = 1_000L

/** A decoder that drew a picture this recently is still drawing (the view-broken check). */
private const val VIEW_CHECK_MS = 2_000L

/** The cache folder holding each printer's last camera picture. */
private const val LAST_FRAMES_DIR = "camera-last"

/** The last picture is kept at most this wide, refreshed this often while live. */
private const val STILL_MAX_WIDTH = 1280
private const val STILL_JPEG_QUALITY = 85
private const val CAPTURE_EVERY_MS = 3_000L

/** No new picture for this long means the stream stalled: start a new one. */
private const val STALL_MS = 5_000L

/** A stream must stay up this long before earlier failures are forgiven. */
private const val STABLE_MS = 30_000L

/** A connection with no picture after this long is given up and tried again. */
private const val CONNECT_TIMEOUT_MS = 10_000L

/**
 * The cloud camera's: Bambu's address lookup alone may take its full 20 s, then TUTK a few more; giving
 * up at 10 s queued a second try behind the first instead of waiting for its answer.
 */
private const val CLOUD_CONNECT_TIMEOUT_MS = 30_000L
private const val WATCHDOG_MS = 1_000L

/** Failures in a row retried without a word, and the pauses before each try. */
private const val QUIET_RETRIES = 6
private val RETRY_DELAYS_MS = longArrayOf(500, 1_000, 2_000, 3_000, 5_000, 8_000)

/** The cloud camera's: its printer can stay busy for about a minute and a half after a remote viewer leaves. */
private val CLOUD_RETRY_DELAYS_MS = longArrayOf(10_000, 15_000, 20_000, 25_000, 30_000, 30_000)

/** While Bambu Cloud paces its own asks, how often the view looks again (its words count down). */
private const val CLOUD_WAIT_LOOK_EVERY_MS = 15_000L
/**
 * Fullscreen zoom for a camera picture: pinch about the fingers, drag, double tap to zoom in or back,
 * and a single tap reported as fractions of the picture ([onTap] gives the current callback). Shared by
 * the camera view at home and the OrcaHandy Cam's internet view. The picture itself takes [CameraZoom]'s scale
 * and offset in a graphicsLayer.
 */
internal fun Modifier.cameraZoomGestures(z: CameraZoom, onTapBeside: () -> Unit = {}, onTap: () -> ((Float, Float, Offset) -> Unit)?): Modifier =
    this
        .clipToBounds()
        .onSizeChanged { z.viewport = it }
        .pointerInput(Unit) {
            detectTapGestures(
                onTap = { tap ->
                    // Undo the zoom and pan, then the picture's place in the viewport.
                    val picture = z.picture
                    if (picture.width > 0 && picture.height > 0) {
                        val centre = Offset(z.viewport.width / 2f, z.viewport.height / 2f)
                        val local = (tap - centre - z.offset) / z.scale + Offset(picture.width / 2f, picture.height / 2f)
                        val fx = local.x / picture.width
                        val fy = local.y / picture.height
                        if (fx in 0f..1f && fy in 0f..1f) onTap()?.invoke(fx, fy, tap) else onTapBeside()
                    }
                },
                onDoubleTap = { tap ->
                    // Glides: back to the whole picture, or in towards the tap.
                    if (z.scale > 1.01f) z.fit() else z.zoomBy(DOUBLE_TAP_ZOOM, tap, CameraZoom.FIT_GLIDE_MS)
                },
            )
        }
        .pointerInput(Unit) {
            // In the wall's fullscreen the zoom took every drag, so no swipe reached the next camera. At the
            // whole picture one finger is left to whatever holds the view (a pager); two fingers, or a picture
            // zoomed in, are the zoom's.
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false)
                var zooming = false
                var zoomSoFar = 1f
                var panSoFar = Offset.Zero
                val slop = viewConfiguration.touchSlop
                do {
                    val event = awaitPointerEvent()
                    if (event.changes.any { it.isConsumed }) break // the pager has it
                    val fingers = event.changes.count { it.pressed }
                    // Not with the last finger gone: the middle of no fingers is nowhere, and that's where the picture went.
                    if (fingers >= 2 || fingers == 1 && z.scale > 1.01f) {
                        val gesture = event.calculateZoom()
                        val pan = event.calculatePan()
                        if (!zooming) {
                            zoomSoFar *= gesture
                            panSoFar += pan
                            val span = event.calculateCentroidSize(useCurrent = false)
                            zooming = kotlin.math.abs(1f - zoomSoFar) * span > slop || panSoFar.getDistance() > slop
                        }
                        if (zooming) {
                            z.stop()
                            // Zoom about the point between the fingers: what is under them stays under them.
                            val centroid = event.calculateCentroid(useCurrent = false).takeIf { it.isSpecified } ?: Offset(z.viewport.width / 2f, z.viewport.height / 2f)
                            val next = (z.scale * gesture).coerceIn(1f, z.maxScale)
                            val change = next / z.scale
                            val centre = Offset(z.viewport.width / 2f, z.viewport.height / 2f)
                            z.offset = z.clamp((centroid - centre) * (1f - change) + z.offset * change + pan, next)
                            z.scale = next
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                        }
                    }
                } while (event.changes.any { it.pressed })
            }
        }

private const val DOUBLE_TAP_ZOOM = 2.5f

private const val MIME = MediaFormat.MIMETYPE_VIDEO_AVC
private const val FALLBACK_WIDTH = 1920
private const val FALLBACK_HEIGHT = 1080

/**
 * Room for a large keyframe: printer cameras send a few hundred KB, but an IP camera at a high
 * bitrate (about 40 Mbit/s) can send well over 1 MB. Matches the depacketizer's cap.
 */
private const val MAX_INPUT_BYTES = 4 * 1024 * 1024

/** About one second of video at 30 fps. */
private const val QUEUE_CAPACITY = 120

/** How far behind arrival pictures show, to even out uneven arrival (a Wi-Fi burst). */
private const val PACING_DELAY_NS = 60_000_000L

/** Pictures ahead of their slot by more than this (piled up after a hiccup) show at once instead. */
private const val PACING_SLACK_NS = 80_000_000L
private const val MAX_HIDDEN_TRACKED = 240
private const val POLL_MS = 10L
private const val INPUT_TIMEOUT_US = 10_000L
private const val INPUT_ATTEMPTS = 20
private const val MAX_OUTPUTS_PER_DRAIN = 16
private const val DECODER_STOP_MS = 3_000L

// MediaFormat.KEY_CROP_* are API 33 constants; the keys themselves exist on older releases.
private const val KEY_CROP_LEFT = "crop-left"
private const val KEY_CROP_RIGHT = "crop-right"
private const val KEY_CROP_TOP = "crop-top"
private const val KEY_CROP_BOTTOM = "crop-bottom"

/**
 * A camera's handle for a picture turned on show ([CamTurns]): its snapshots come out the right way up too. A quarter
 * turn gives the whole picture (the zoomed part's place isn't worked out for it).
 */
private class TurnedHandle(private val inner: CameraHandle, private val turn: Int) : CameraHandle by inner {
    override fun snapshot(): android.graphics.Bitmap? =
        with(CamTurns) { (if (turn % 180 != 0) inner.fullPicture() else inner.snapshot())?.turned(turn) }

    override fun fullPicture(): android.graphics.Bitmap? = with(CamTurns) { inner.fullPicture()?.turned(turn) }
}
