package dev.skye.orcahandy.app.ui

import dev.skye.orcahandy.app.media.TextureVideo
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.horizontalScroll
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import dev.skye.orcahandy.app.media.TimelapseChoices

/**
 * A print's timelapses, one from each camera (the printer's own, each Cam lens, other cameras facing
 * the bed), stacked and looping together, labelled, with Keep under each and "Keep all" at the bottom. Keeping one
 * deletes the others (the caller gives a few seconds of Undo first).
 */
@Composable
internal fun TimelapseChoicePage(
    group: TimelapseChoices.Group,
    onKeep: (TimelapseChoices.Video) -> Unit,
    onKeepAll: () -> Unit,
    onClose: () -> Unit,
) {
    // Every video starts once all are ready, so they play side by side in step.
    // The phone turned: the videos are laid out anew and start over, together.
    val side = rememberWindowShape().hasTwoColumns
    val views = remember(group.id, side) { mutableStateMapOf<String, TextureVideo>() }
    val ready = remember(group.id, side) { mutableStateMapOf<String, Boolean>() }
    var started by remember(group.id, side) { mutableIntStateOf(0) }
    fun startAllWhenReady() {
        if (ready.size < group.videos.size || started > 0) return
        started = 1
        views.values.forEach { v ->
            v.seekTo(0)
            v.start()
        }
    }
    PageDialog(onClose) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            val card: @Composable (TimelapseChoices.Video, Modifier, Boolean) -> Unit = { video, modifier, fills ->
                Card(modifier) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(video.label, style = MaterialTheme.typography.titleSmall, modifier = Modifier.fillMaxWidth())
                        ChoiceVideo(
                            uri = video.uri,
                            onView = { views[video.uri] = it },
                            onReady = {
                                ready[video.uri] = true
                                startAllWhenReady()
                            },
                            modifier = if (fills) Modifier.weight(1f, fill = false).aspectRatio(16f / 9f) else Modifier.aspectRatio(16f / 9f),
                        )
                        Button(onClick = { onKeep(video) }, modifier = Modifier.fillMaxWidth()) { Text("Keep this one") }
                    }
                }
            }
            val warning = "Keeping one deletes the others from your videos."
            Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                Row(Modifier.fillMaxWidth().padding(start = 4.dp, top = 4.dp, bottom = 4.dp, end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Named("Close") { IconButton(onClick = onClose) { Icon(OrcaIcons.Close, contentDescription = "Close") } }
                    Column(Modifier.weight(1f)) {
                        Text("Pick a timelapse", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "${group.jobName ?: "The print"} on ${group.printerName}" + if (side) ". $warning" else "",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (side) OutlinedButton(onClick = onKeepAll) { Text("Keep all") }
                }
                if (side) {
                    // On its side: every video beside the others, its button under it, nothing to scroll to.
                    val many = group.videos.size > 3
                    Row(
                        Modifier.weight(1f).fillMaxWidth().then(if (many) Modifier.horizontalScroll(rememberScrollState()) else Modifier).padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
                    ) {
                        group.videos.forEach { card(it, if (many) Modifier.width(300.dp) else Modifier.weight(1f), true) }
                    }
                } else {
                    Column(
                        Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        group.videos.forEach { card(it, Modifier.fillMaxWidth().widthIn(max = 720.dp), false) }
                        Spacer(Modifier.height(4.dp))
                    }
                    Column(Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        OutlinedButton(onClick = onKeepAll, modifier = Modifier.fillMaxWidth().widthIn(max = 720.dp)) { Text("Keep all") }
                        Text(
                            warning,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 6.dp),
                        )
                    }
                }
            }
        }
    }
}

/** One video, looping, whole within [modifier]'s shape; [onReady] once it can play (or can't: it doesn't hold the others back). */
@Composable
private fun ChoiceVideo(uri: String, onView: (TextureVideo) -> Unit, onReady: () -> Unit, modifier: Modifier) {
    var failed by remember(uri) { mutableStateOf(false) }
    val view = remember(uri) { arrayOfNulls<TextureVideo>(1) }
    DisposableEffect(uri) { onDispose { view[0]?.stopPlayback() } }
    Box(modifier.clip(RoundedCornerShape(12.dp)).background(Color.Black), contentAlignment = Alignment.Center) {
        if (failed) {
            Text("This one can't be played anymore.", color = Color.White, modifier = Modifier.padding(16.dp))
        } else {
            AndroidView(
                factory = { ctx ->
                    android.widget.FrameLayout(ctx).apply {
                        val video = TextureVideo(ctx).apply {
                            this.onReady = { player ->
                                player.setVolume(0f, 0f)
                                onReady()
                            }
                            onFailed = {
                                failed = true
                                onReady()
                            }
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
                        view[0] = video
                        onView(video)
                    }
                },
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}
