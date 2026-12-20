package dev.skye.orcahandy.app.ui

import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.core.log.logFailure
import dev.skye.orcahandy.app.media.TextureVideo
import androidx.compose.animation.fadeOut
import androidx.compose.animation.fadeIn
import androidx.compose.animation.AnimatedVisibility
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * What a notification's tap asks the app to open: its related page. Set by MainActivity from
 * [dev.skye.orcahandy.app.EXTRA_OPEN]; the app consumes each once.
 */
internal object OpenRequests {
    const val MOTION_ALERTS = "motion_alerts"
    const val WALL = "wall"
    const val PRINTS = "prints"
    const val SPOOLS = "spools"
    const val TIMELAPSE = "timelapse"
    /** A print's timelapses to pick from; [video] holds the group's id (TimelapseChoices). */
    const val TIMELAPSE_CHOICE = "timelapse_choice"

    val page = MutableStateFlow<String?>(null)

    /** With [TIMELAPSE]: the video (a content URI); with [TIMELAPSE_CHOICE], the group's id. */
    val video = MutableStateFlow<String?>(null)

    /** The camera wall opens its motion alerts sheet (once). */
    val alertsSheet = MutableStateFlow(false)

    /** A makerworld.com link from another app: the MakerWorld tab, which opens [makerWorldLink]. */
    const val MAKERWORLD = "makerworld"

    /** The link itself; the MakerWorld tab takes it (once) when it shows. */
    val makerWorldLink = MutableStateFlow<String?>(null)
}

/** A 4K timelapse from a phone camera has that much to show. */
private const val MAX_ZOOM = 8f
private const val CONTROLS_MS = 2_500L

/**
 * "Timelapse ready" plays the video in OrcaHandy. Fullscreen and looping: a tap pauses or plays,
 * the bar seeks, and the video can be shared or deleted from the phone's videos.
 */
@Composable
internal fun TimelapsePlayer(uri: String, onClose: () -> Unit, onDeleted: (Boolean) -> Unit) {
    val context = LocalContext.current
    var view by remember { mutableStateOf<TextureVideo?>(null) }
    var failed by remember { mutableStateOf(false) }
    var playing by remember { mutableStateOf(true) }
    var position by remember { mutableFloatStateOf(0f) }
    var seeking by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    // On its side, or zoomed in, the picture has the whole screen: the controls go by themselves while it plays and
    // come back with a tap.
    var controls by remember { mutableStateOf(true) }
    val configuration = androidx.compose.ui.platform.LocalConfiguration.current
    val landscape = configuration.screenWidthDp > configuration.screenHeightDp
    val currentLandscape by rememberUpdatedState(landscape)
    val scrub = remember { Scrubber() }
    // Whether it played before the finger came down on the bar.
    var playAfter by remember { mutableStateOf(false) }
    val zoom = rememberCameraZoom().also { it.maxScale = MAX_ZOOM }
    val mayHide = (landscape || zoom.scale > 1.05f) && playing && !seeking && !confirmDelete && !failed
    LaunchedEffect(mayHide, controls) {
        if (!mayHide) controls = true
        else if (controls) {
            delay(CONTROLS_MS)
            controls = false
        }
    }
    // The bar follows the video five times a second (it has no position callback).
    LaunchedEffect(view) {
        while (true) {
            val v = view
            if (v != null && !seeking && v.duration > 0) position = v.currentPosition.toFloat() / v.duration
            delay(200)
        }
    }
    // Closed, it's still playing while it goes back to where it came from.
    PageDialog(onClose, dark = true, leaves = PageLeaves.RUNNING) {
        val window = (androidx.compose.ui.platform.LocalView.current.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window
        LaunchedEffect(window, landscape && !controls) {
            val bars = window?.let { androidx.core.view.WindowCompat.getInsetsController(it, it.decorView) } ?: return@LaunchedEffect
            bars.systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (landscape && !controls) bars.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars()) else bars.show(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        }
        Box(
            // Pinch, drag and double tap as on the live camera.
            Modifier.fillMaxSize().background(Color.Black).cameraZoomGestures(zoom, onTapBeside = { controls = !controls }) {
                { _, _, _ ->
                    // Where the controls come and go, a tap is theirs and never pauses; else it's play and pause.
                    if (currentLandscape || zoom.scale > 1.05f) controls = !controls
                    else view?.let { v ->
                        if (v.isPlaying) v.pause() else v.start()
                        playing = v.isPlaying
                    }
                }
            },
        ) {
            if (failed) {
                Text("This timelapse can't be played anymore.", color = Color.White, modifier = Modifier.align(Alignment.Center).padding(24.dp))
            } else {
                // The video sizes itself to the video's shape inside the screen, centred (forcing its width
                // shifted and cut the picture).
                AndroidView(
                    factory = { ctx ->
                        android.widget.FrameLayout(ctx).apply {
                            val video = TextureVideo(ctx).apply {
                                onReady = { player ->
                                    scrub.attach(player)
                                    start()
                                }
                                onFailed = { failed = true }
                                open(Uri.parse(uri))
                            }
                            addView(
                                video,
                                android.widget.FrameLayout.LayoutParams(
                                    android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                                    android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                                    android.view.Gravity.CENTER,
                                ),
                            )
                            video.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ -> zoom.picture = androidx.compose.ui.unit.IntSize(v.width, v.height) }
                            view = video
                        }
                    },
                    update = { frame ->
                        frame.getChildAt(0)?.let { video ->
                            video.scaleX = zoom.scale
                            video.scaleY = zoom.scale
                            video.translationX = zoom.offset.x
                            video.translationY = zoom.offset.y
                        }
                    },
                    onRelease = { scrub.detach(); view?.stopPlayback() },
                    modifier = Modifier.fillMaxSize(),
                )
            }
            AnimatedVisibility(controls, Modifier.align(Alignment.TopStart), enter = fadeIn(), exit = fadeOut()) {
                Row(Modifier.fillMaxWidth().statusBarsPadding().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Named("Close") { IconButton(onClick = onClose) { Icon(OrcaIcons.Close, contentDescription = "Close", tint = Color.White) } }
                    Text("Timelapse", color = Color.White, style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.weight(1f))
                    Named("Share") { IconButton(onClick = {
                        runCatching {
                            context.startActivity(
                                Intent.createChooser(
                                    Intent(Intent.ACTION_SEND).setType("video/mp4").putExtra(Intent.EXTRA_STREAM, Uri.parse(uri))
                                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                                    "Share the timelapse",
                                ),
                            )
                        }.logFailure("OrcaTimelapse", "sharing a timelapse")
                    }) { Icon(OrcaIcons.Share, contentDescription = "Share", tint = Color.White) } }
                    // A copy of a printer's own video isn't one of the phone's: it's deleted from its page in Files.
                    if (Uri.parse(uri).authority != "${context.packageName}.files") {
                        Named("Delete") { IconButton(onClick = { confirmDelete = true }) { Icon(OrcaIcons.Delete, contentDescription = "Delete", tint = Color.White) } }
                    }
                }
            }
            AnimatedVisibility(controls && !failed, Modifier.align(Alignment.BottomCenter), enter = fadeIn(), exit = fadeOut()) {
                Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Named(if (playing) "Pause" else "Play") { IconButton(onClick = {
                            val v = view ?: return@IconButton
                            if (v.isPlaying) v.pause() else v.start()
                            playing = v.isPlaying
                        }) { Icon(if (playing) OrcaIcons.Pause else OrcaIcons.Play, contentDescription = if (playing) "Pause" else "Play", tint = Color.White) } }
                        Slider(
                            value = position,
                            // The picture follows the finger.
                            onValueChange = {
                                view?.let { v ->
                                    if (!seeking) {
                                        playAfter = v.isPlaying
                                        v.pause()
                                    }
                                    seeking = true
                                    position = it
                                    if (v.duration > 0) scrub.to((it * v.duration).toInt())
                                }
                            },
                            onValueChangeFinished = {
                                if (playAfter) view?.start()
                                seeking = false
                            },
                            colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = Color.White),
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
    }
    if (confirmDelete) {
        AppDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete this timelapse?") },
            text = { Text("It leaves the phone's videos.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    view?.stopPlayback()
                    val gone = runCatching { context.contentResolver.delete(Uri.parse(uri), null, null) > 0 }.logFailure("OrcaTimelapse", "deleting a timelapse").getOrDefault(false)
                    OrcaLog.i("OrcaTimelapse", "timelapse deleted from the phone: $gone")
                    onDeleted(gone)
                }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Keep") } },
        )
    }
}

/**
 * Shows the frame under the finger while it drags: the very frame, not the nearest key frame,
 * and one at a time, so a fast drag skips frames rather than fall behind. Main thread only.
 */
private class Scrubber {
    private var player: android.media.MediaPlayer? = null
    private var wanted: Int? = null
    private var underWay = false

    fun attach(to: android.media.MediaPlayer) {
        player = to
        underWay = false
        to.setOnSeekCompleteListener {
            underWay = false
            wanted?.let(::to)
        }
    }

    fun detach() {
        player = null
        wanted = null
    }

    fun to(ms: Int) {
        wanted = ms
        val p = player ?: return
        if (underWay) return
        wanted = null
        underWay = runCatching { p.seekTo(ms.toLong(), android.media.MediaPlayer.SEEK_CLOSEST) }.isSuccess
    }
}
