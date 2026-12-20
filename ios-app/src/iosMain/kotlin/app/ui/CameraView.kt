// iOS version of CameraView.kt (Android decodes H.264 with MediaCodec into a TextureView): the same types and
// composables, so Android's printer page compiles unchanged, with the printer's own camera played through the shared
// RtspClient and VideoToolbox (H264Decoder). (OrcaHandy on iOS.)
package dev.skye.orcahandy.app.ui

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.skye.orcahandy.app.cloud.BambuCloud
import dev.skye.orcahandy.core.camera.CustomCamera
import dev.skye.orcahandy.core.lan.LanPrinterConfig
import java.io.File

/** Where a camera view gets its pictures (as on Android). */
sealed interface CameraSource {
    data class Local(val config: LanPrinterConfig) : CameraSource
    data class Cloud(val serial: String, val firmware: String?, val cloud: BambuCloud) : CameraSource
    data class Custom(val camera: CustomCamera) : CameraSource
    data class Relay(val config: LanPrinterConfig, val cam: CustomCamera, val cloud: Cloud?) : CameraSource
}

internal val CameraSource.printerKey: String
    get() = when (this) {
        is CameraSource.Local -> config.serial.uppercase()
        is CameraSource.Cloud -> serial.uppercase()
        is CameraSource.Custom -> "custom:" + camera.id
        is CameraSource.Relay -> config.serial.uppercase()
    }

internal val CameraSource.logName: String
    get() = when (this) {
        is CameraSource.Local -> "printer ${config.serial.takeLast(4)}"
        is CameraSource.Cloud -> "cloud printer ${serial.takeLast(4)}"
        is CameraSource.Custom -> "${camera.name.ifBlank { "camera" }.take(24)} (${camera.kind.name.lowercase()})"
        is CameraSource.Relay -> "relayed printer ${config.serial.takeLast(4)}"
    }

val CameraSource.canRecord: Boolean
    get() = when (this) {
        is CameraSource.Custom -> camera.canRecord
        else -> true
    }

/** What a screen can ask of a camera view (snapshot, clip). */
interface CameraHandle {
    val isLive: Boolean
    val isRecording: Boolean
    val canRecord: Boolean get() = true
    val recordedSeconds: Long
    fun snapshot(): Bitmap?
    fun fullPicture(): Bitmap? = null
    val lastPictureTime: Long get() = 0
    fun startRecording(file: File)
    fun stopRecording(): Boolean
}

/**
 * One camera's connection, held above the layout. A printer added by IP plays its own camera (RTSPS on 322) through
 * the shared RtspClient and Apple's VideoToolbox; the newest picture is shown, older ones dropped if the screen is
 * slower than the camera. Other sources (Bambu Cloud, Cams, custom cameras) aren't on iOS yet.
 */
internal class CameraController(val source: CameraSource) {
    var lastFrame: ImageBitmap? by mutableStateOf(null)
    var aspectRatio by mutableFloatStateOf(16f / 9f)
    var onScreen by mutableStateOf(false)
    var live by mutableStateOf(false)
    var problem: String? by mutableStateOf(null)

    private var client: dev.skye.orcahandy.core.lan.camera.RtspClient? = null
    private var decoder: dev.skye.orcahandy.ios.H264Decoder? = null
    private var retry: kotlinx.coroutines.Job? = null
    private var disposed = false
    private val pending = java.util.concurrent.atomic.AtomicReference<ImageBitmap?>(null)

    fun start() {
        val config = (source as? CameraSource.Local)?.config ?: return
        if (disposed || client != null) return
        problem = null
        val decoder = dev.skye.orcahandy.ios.H264Decoder { frame ->
            // Only the newest picture waits for the main thread; an older one still waiting is replaced.
            if (pending.getAndSet(frame) == null) {
                kotlinx.coroutines.GlobalScope.launch(kotlinx.coroutines.Dispatchers.Main) {
                    val shown = pending.getAndSet(null) ?: return@launch
                    if (disposed) return@launch
                    lastFrame = shown
                    aspectRatio = shown.width.toFloat() / shown.height.coerceAtLeast(1)
                    live = true
                }
            }
        }
        this.decoder = decoder
        val listener = object : dev.skye.orcahandy.core.lan.camera.CameraListener {
            override fun onFormat(format: dev.skye.orcahandy.core.lan.camera.VideoFormat) = decoder.configure(format)
            override fun onAccessUnit(unit: dev.skye.orcahandy.core.lan.camera.AccessUnit) = decoder.decode(unit)
            override fun onLog(line: String) {
                android.util.Log.i("Camera", "[${source.logName}] $line")
            }
            override fun onError(error: dev.skye.orcahandy.core.lan.camera.CameraException) {
                kotlinx.coroutines.GlobalScope.launch(kotlinx.coroutines.Dispatchers.Main) {
                    live = false
                    problem = error.message
                    stopClient()
                    // Retryable failures try again by themselves, as on Android.
                    if (error.isRetryable && !disposed) {
                        retry = kotlinx.coroutines.GlobalScope.launch(kotlinx.coroutines.Dispatchers.Main) {
                            kotlinx.coroutines.delay(3_000)
                            start()
                        }
                    }
                }
            }
        }
        val port = dev.skye.orcahandy.ios.IosTesting.cameraPort
        client = dev.skye.orcahandy.core.lan.camera.RtspClient(
            dev.skye.orcahandy.core.lan.camera.RtspClient.urlFor(config.host, port),
            dev.skye.orcahandy.core.lan.camera.RtspClient.USERNAME,
            config.accessCode,
            {
                dev.skye.orcahandy.core.net.AppleNetworkConnection.open(
                    config.host, port, 4_000,
                    dev.skye.orcahandy.core.net.PrinterTlsCheck(config.certificateSha256, config.serial),
                )
            },
            listener,
        ).also {
            it.setPlaying(onScreen)
            it.start()
        }
    }

    private fun stopClient() {
        client?.close()
        client = null
        decoder?.close()
        decoder = null
    }

    fun putOnScreen(value: Boolean) {
        onScreen = value
        client?.setPlaying(value)
    }

    fun onRetryKey(key: Int) {
        if (key != 0 && client == null) {
            retry?.cancel()
            start()
        }
    }

    fun dispose() {
        disposed = true
        retry?.cancel()
        stopClient()
    }
}

class CameraKeeper internal constructor(internal val controller: CameraController)

@Composable
fun rememberCameraKeeper(source: CameraSource, @Suppress("UNUSED_PARAMETER") autoStart: Boolean): CameraKeeper {
    val keeper = remember(source) { CameraKeeper(CameraController(source)) }
    DisposableEffect(keeper) {
        keeper.controller.start()
        onDispose { keeper.controller.dispose() }
    }
    return keeper
}

@Composable
fun rememberCameraKeepers(sources: List<CameraSource>, active: CameraSource?, autoStart: Boolean): Map<CameraSource, CameraKeeper> {
    val keepers = LinkedHashMap<CameraSource, CameraKeeper>()
    sources.distinct().filter { it !is CameraSource.Relay }.forEach { source ->
        key(source) { keepers[source] = rememberCameraKeeper(source, autoStart) }
    }
    SideEffect { keepers.forEach { (source, keeper) -> keeper.controller.putOnScreen(source == active) } }
    return keepers
}

/** The last picture seen from a camera, for sharing a print's progress. None on iOS yet. */
internal fun latestCameraPicture(@Suppress("UNUSED_PARAMETER") source: CameraSource): Bitmap? = null

/**
 * The printer's camera. On iOS for now: the camera's frame with a note, in the same place and size as Android's
 * picture, with the screen's own buttons drawn over it as on Android.
 */
@Composable
fun PrinterCameraView(
    source: CameraSource,
    modifier: Modifier = Modifier,
    autoStart: Boolean = true,
    zoomable: Boolean = false,
    badgePadding: PaddingValues = PaddingValues(12.dp),
    retryKey: Int = 0,
    keeper: CameraKeeper? = null,
    onTapPicture: ((Float, Float, Offset) -> Unit)? = null,
    zoom: CameraZoom? = null,
    via: String? = null,
    overlay: @Composable BoxScope.(CameraHandle) -> Unit = {},
) {
    val controller = keeper?.controller ?: rememberCameraKeeper(source, autoStart).controller
    if (keeper == null) SideEffect { controller.putOnScreen(true) }
    androidx.compose.runtime.LaunchedEffect(controller, retryKey) { controller.onRetryKey(retryKey) }
    val frame = controller.lastFrame
    val handle = remember(controller) { ControllerHandle(controller) }
    Box(
        modifier
            .fillMaxWidth()
            .aspectRatio(controller.aspectRatio)
            .clip(RoundedCornerShape(16.dp))
            .background(Color(0xFF101214)),
        contentAlignment = Alignment.Center,
    ) {
        if (frame != null) {
            androidx.compose.foundation.Image(
                frame,
                contentDescription = "The printer's camera",
                contentScale = androidx.compose.ui.layout.ContentScale.Fit,
                modifier = Modifier.matchParentSize(),
            )
        } else {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(24.dp)) {
                Text(
                    when (source) {
                        is CameraSource.Local -> controller.problem ?: "Connecting to the camera…"
                        is CameraSource.Cloud -> "Bambu Cloud's camera needs Bambu's plugin, which can't run on iOS."
                        is CameraSource.Custom -> "Your own cameras aren't on iOS yet."
                        is CameraSource.Relay -> "The camera through your OrcaHandy Cam isn't on iOS yet."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.75f),
                    textAlign = TextAlign.Center,
                )
            }
        }
        Row(Modifier.align(Alignment.TopStart).padding(badgePadding)) {
            val (label, tone) = when {
                controller.live && frame != null -> "Live" to StatusTone.ACTIVE
                controller.problem != null -> "Offline" to StatusTone.OFFLINE
                source is CameraSource.Local -> "Connecting" to StatusTone.IDLE
                else -> "Not on iOS yet" to StatusTone.IDLE
            }
            CameraBadge(label, tone, via)
        }
        overlay(handle)
    }
}

/** What the screen's buttons ask of the picture (snapshot); clips aren't recorded on iOS yet. */
private class ControllerHandle(private val controller: CameraController) : CameraHandle {
    override val isLive: Boolean get() = controller.live && controller.lastFrame != null
    override val isRecording = false
    override val canRecord = false
    override val recordedSeconds = 0L
    override fun snapshot(): Bitmap? = controller.lastFrame?.let { Bitmap(it) }
    override fun fullPicture(): Bitmap? = snapshot()
    override fun startRecording(file: File) = Unit
    override fun stopRecording(): Boolean = false
}

/** The camera's state pill and where the picture comes from (as on Android). */
@Composable
internal fun CameraBadge(label: String, tone: StatusTone, via: String?, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(
            Modifier
                .clip(RoundedCornerShape(50))
                .background(Color.Black.copy(alpha = 0.55f))
                .padding(horizontal = 10.dp, vertical = 4.dp),
        ) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = Color.White)
        }
        via?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = Color.White.copy(alpha = 0.6f), maxLines = 1) }
    }
}
