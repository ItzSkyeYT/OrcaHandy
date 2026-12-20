package dev.skye.orcahandy.app.ui

import dev.skye.orcahandy.core.log.OrcaLog
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.runtime.produceState
import androidx.compose.foundation.background
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.skye.orcahandy.app.media.CameraShare
import dev.skye.orcahandy.app.media.FrameGrabber
import dev.skye.orcahandy.core.camera.CameraKind
import dev.skye.orcahandy.core.camera.CameraUrl
import dev.skye.orcahandy.core.camera.CustomCamera
import dev.skye.orcahandy.core.camera.CustomRtsp
import dev.skye.orcahandy.core.camera.HttpCameraClient
import dev.skye.orcahandy.core.camera.MjpegStream
import dev.skye.orcahandy.core.lan.camera.CameraException
import dev.skye.orcahandy.core.lan.camera.DigestAuth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.runInterruptible

/** The result of asking a camera for one still picture. */
sealed interface PreviewResult {
    data class Frame(val bitmap: Bitmap) : PreviewResult
    data class Failed(val message: String) : PreviewResult

    /** This source cannot give a quick still (a camera through Bambu Cloud, or an HLS stream the phone cannot sample). */
    data object Unsupported : PreviewResult
}

/**
 * Low-frame-rate previews: one picture now and then, never live video. A few
 * run at a time, and the last picture of each camera is kept so a screen opens
 * with something to show. Camera passwords are used here only to sign in.
 */
object CameraPreviews {
    private val gate = Semaphore(2)
    private val cache = LruCache<String, Bitmap>(32)

    fun cached(key: String): Bitmap? = cache.get(key)

    suspend fun grab(key: String, source: CameraSource): PreviewResult = gate.withPermit {
        // Interruptible: leaving the screen stops a grab at once (the printer's own camera is closed in
        // FrameGrabber's finally) instead of holding the printer's camera, and a preview slot, for up to 15 s.
        runInterruptible(Dispatchers.IO) {
            val result = try {
                fetch(source)
            } catch (interrupted: InterruptedException) {
                throw interrupted
            } catch (error: CameraException) {
                OrcaLog.w(TAG, "[${source.logName}] preview: ${error.message} (${error.reason})")
                PreviewResult.Failed(if (source is CameraSource.Custom && source.camera.kind == CameraKind.RTSP) customCameraMessage(error) else error.message.orEmpty())
            } catch (error: Exception) {
                OrcaLog.failed(TAG, "[${source.logName}] getting a preview picture", error)
                PreviewResult.Failed("No picture this time.")
            }
            if (result is PreviewResult.Frame) cache.put(key, result.bitmap)
            result
        }
    }

    private fun fetch(source: CameraSource): PreviewResult = when (source) {
        is CameraSource.Cloud, is CameraSource.Relay -> PreviewResult.Unsupported
        is CameraSource.Local -> jpeg(FrameGrabber.grabJpeg(source.config))
        is CameraSource.Custom -> when (source.camera.kind) {
            // A Cam: its own snapshot at the first of its addresses that answers here (Tailscale included),
            // else a picture through the internet (the remote link); its video only if the snapshot fails.
            CameraKind.RTSP -> if (source.camera.isOrcaHandyCam) {
                val host = camHostHere(source.camera)
                when {
                    host == null -> jpeg(RemoteCams.snapshotBlocking(source.camera))
                    else -> jpeg(
                        camSnapshot(source.camera, host)
                            ?: CameraShare.grab(source.printerKey) { FrameGrabber.grabShared(CameraSource.Custom(source.camera.atHost(host))) },
                    )
                }
            } else {
                jpeg(
                    CameraShare.grab(source.printerKey) { FrameGrabber.grabShared(source) },
                )
            }
            CameraKind.SNAPSHOT -> HttpCameraClient(source.camera).use { jpeg(it.snapshot()) }
            CameraKind.MJPEG -> HttpCameraClient(source.camera).use { client ->
                client.get().use { response ->
                    jpeg(MjpegStream(response.body, boundaryHint = MjpegStream.boundaryFrom(response.header("content-type"))).nextFrame())
                }
            }
            CameraKind.HLS -> hls(source.camera)
        }
    }

    private fun jpeg(bytes: ByteArray?): PreviewResult {
        if (bytes == null) return PreviewResult.Failed("No picture this time.")
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= TARGET_WIDTH) sample *= 2
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
        return if (bitmap != null) PreviewResult.Frame(bitmap) else PreviewResult.Failed("Can't read the camera's picture.")
    }

    /** The phone's own frame grabber can sample some HLS streams; where it cannot, there is no preview. */
    private fun hls(camera: CustomCamera): PreviewResult {
        val address = (CameraUrl.parse(camera.url, CameraKind.HLS) as? CameraUrl.Result.Ok)?.url ?: return PreviewResult.Unsupported
        val user = camera.username.ifEmpty { address.username.orEmpty() }
        val password = if (camera.username.isNotEmpty()) camera.password else address.password ?: camera.password
        val headers = HashMap<String, String>()
        if (user.isNotEmpty()) headers["Authorization"] = DigestAuth.basic(user, password)
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(address.withoutUserInfo(), headers)
            retriever.getFrameAtTime(-1, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)?.let { PreviewResult.Frame(it) } ?: PreviewResult.Unsupported
        } catch (error: Exception) {
            OrcaLog.failed(TAG, "sampling an HLS stream for a preview", error)
            PreviewResult.Unsupported
        } finally {
            runCatching { retriever.release() }
        }
    }

    private const val TARGET_WIDTH = 640
    private const val TAG = "OrcaCamera"
}

/**
 * A preview picture that refreshes every [intervalMs] while the screen is
 * shown, and not at all while it is not. Fills its parent.
 */
@Composable
fun CameraPreviewImage(
    key: String,
    source: CameraSource?,
    modifier: Modifier = Modifier,
    /** Shown when there is no [source]. */
    unavailable: String? = null,
    intervalMs: Long = 6_000,
    /** False holds the refreshing (for example while a live view of the same camera is open). */
    active: Boolean = true,
    /**
     * The wall: say how old the picture is, and when the camera stops answering, dim the last
     * picture and say since when (offline cameras handled well, no picture that looks live).
     */
    showAge: Boolean = false,
) {
    var shown by remember(key) { mutableStateOf(CameraPreviews.cached(key)) }
    var note by remember(key) { mutableStateOf<String?>(null) }
    var lastOkAt by remember(key) { mutableStateOf(0L) }
    var failing by remember(key) { mutableStateOf(false) }
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(key, source, active) {
        if (source == null || !active) return@LaunchedEffect
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                when (val result = CameraPreviews.grab(key, source)) {
                    is PreviewResult.Frame -> {
                        shown = result.bitmap
                        note = null
                        lastOkAt = System.currentTimeMillis()
                        failing = false
                    }
                    is PreviewResult.Failed -> {
                        note = result.message
                        failing = true
                    }
                    PreviewResult.Unsupported -> {
                        note = "Open it to see it live."
                        if (shown == null) return@repeatOnLifecycle
                    }
                }
                delay(intervalMs)
            }
        }
    }
    val now by produceState(System.currentTimeMillis(), showAge) {
        while (showAge) {
            delay(5_000)
            value = System.currentTimeMillis()
        }
    }
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val offline = showAge && failing && shown != null
        shown?.let {
            Image(
                it.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize().graphicsLayer { alpha = if (offline) 0.45f else 1f },
            )
        }
        if (showAge && shown != null && lastOkAt > 0) {
            Text(
                if (offline) "Not answering · seen ${age(now - lastOkAt)}" else "Updated ${age(now - lastOkAt)}",
                style = MaterialTheme.typography.labelSmall,
                color = if (offline) MaterialTheme.colorScheme.onErrorContainer else Color.White,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(8.dp)
                    .background(if (offline) MaterialTheme.colorScheme.errorContainer else Color.Black.copy(alpha = 0.5f), MaterialTheme.shapes.small)
                    .padding(horizontal = 8.dp, vertical = 3.dp),
            )
        }
        val words = if (source == null) unavailable ?: "Not available right now." else if (shown == null) note ?: "Waiting for a picture…" else null
        if (words != null) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(12.dp)) {
                Icon(OrcaIcons.Videocam, contentDescription = null, tint = MaterialTheme.colorScheme.outline, modifier = Modifier.size(24.dp))
                Text(
                    words,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
    }
}

/** "just now", "40 s ago", "3 min ago", "2 h ago". */
internal fun age(ms: Long): String {
    val seconds = (ms / 1000).coerceAtLeast(0)
    return when {
        seconds < 10 -> "just now"
        seconds < 60 -> "$seconds s ago"
        seconds < 3_600 -> "${seconds / 60} min ago"
        else -> "${seconds / 3_600} h ago"
    }
}
