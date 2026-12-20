package dev.skye.orcahandy.app.ui.makerworld

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.add
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.skye.orcahandy.app.ui.LocalTabBarSpace
import dev.skye.orcahandy.app.ui.LocalTabRailSpace
import dev.skye.orcahandy.app.ui.OrcaIcons

/** Until the tab is built. */
@Composable
fun MakerWorldComing() {
    Box(Modifier.fillMaxSize().statusBarsPadding().padding(32.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(OrcaIcons.MakerWorld, contentDescription = null, modifier = Modifier.size(48.dp), tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.height(12.dp))
            Text("MakerWorld is on its way.", style = MaterialTheme.typography.titleMedium)
        }
    }
}

/** What the tab shows over the site: its page, whether it can go back or forward, how far it has loaded, what was taken. */
data class SiteState(
    val title: String,
    val host: String = "makerworld.com",
    val canBack: Boolean = true,
    val canForward: Boolean = false,
    /** 0 to 1 while a page loads, null when it has. */
    val loading: Float? = null,
    val taken: Int = 0,
)

/**
 * The MakerWorld tab: the real site ([site]) under the status bar and clear of the tab bar, and OrcaHandy's pill with Back,
 * Forward and Taken, a thin line on top while a page loads.
 *
 * The pill has a slim row of its own under the site rather than floating over it: on a phone, MakerWorld's model pages keep
 * their own bar at the bottom ("Open in Bambu Handy ▾", whose menu holds "Download 3MF"), and a floating pill sat on it
 * (seen on the emulator).
 */
@Composable
fun MakerWorldTab(
    state: SiteState,
    onBack: () -> Unit,
    onForward: () -> Unit,
    onTaken: () -> Unit,
    site: @Composable (Modifier) -> Unit,
) {
    // Clear of the status bar, the camera hole, and the tab bar: under it on a phone held upright, beside it on its side.
    val room = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
        .add(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom))
        .add(WindowInsets(left = LocalTabRailSpace.current, bottom = LocalTabBarSpace.current))
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(room)) {
            Box(Modifier.weight(1f).fillMaxWidth()) {
                site(Modifier.fillMaxSize())
                state.loading?.let { LinearProgressIndicator(progress = { it }, modifier = Modifier.fillMaxWidth().height(2.dp).align(Alignment.TopCenter)) }
            }
            Box(Modifier.fillMaxWidth().padding(start = 12.dp, top = 8.dp, bottom = 8.dp)) {
                Pill(state, onBack, onForward, onTaken, Modifier.align(Alignment.CenterStart))
            }
        }
    }
}

@Composable
private fun Pill(state: SiteState, onBack: () -> Unit, onForward: () -> Unit, onTaken: () -> Unit, modifier: Modifier) {
    Surface(
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.secondaryContainer, contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        modifier = modifier,
    ) {
        Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack, enabled = state.canBack) { Icon(OrcaIcons.ArrowBack, contentDescription = "Back") }
            IconButton(onClick = onForward, enabled = state.canForward) {
                Icon(OrcaIcons.ArrowBack, contentDescription = "Forward", modifier = Modifier.graphicsLayer { scaleX = -1f })
            }
            Box(Modifier.width(1.dp).height(24.dp).background(MaterialTheme.colorScheme.outlineVariant))
            Taken(state.taken, onTaken)
        }
    }
}

/** What was taken from MakerWorld (it's in Files), with how many. */
@Composable
private fun Taken(count: Int, onClick: () -> Unit) {
    TextButton(onClick = onClick) {
        BadgedBox(badge = { if (count > 0) Badge { Text("$count") } }) {
            Icon(OrcaIcons.Download, contentDescription = null, modifier = Modifier.size(20.dp))
        }
        Spacer(Modifier.width(10.dp))
        Text("Taken")
    }
}

/** A file the site handed over, while it comes in and once it's here (the take sheet). */
data class TakeOffer(
    val title: String,
    val designer: String,
    val licence: String,
    /** The profile's own name, e.g. "0.2mm layer, 4 walls, 40% infill"; null for a design's raw files. */
    val profile: String?,
    /** The 3MF's plate picture, when it has come. */
    val picture: Bitmap?,
    /** Short facts: "Made for your P2S", "1 h 12 min", "46 g · PLA". The first is marked when it's about your printer. */
    val facts: List<String>,
    val madeForYours: Boolean,
    /** Bytes in so far and in all; null once it's here. */
    val coming: Pair<Long, Long>?,
    /** A design's raw files: the ones in the zip, which the Slicer can open or not. */
    val files: List<TakeFile> = emptyList(),
    /** Made for another printer than yours: what printing it here means, said over Set up a print…. */
    val printNote: String? = null,
)

data class TakeFile(val name: String, val bytes: Long, val opens: Boolean, val picked: Boolean)

/** The sheet that rises when a model is taken from the site: what it is, then Open in Slicer, Set up a print… or Keep in Files. */
@Composable
fun TakeSheetContent(
    offer: TakeOffer,
    onOpen: () -> Unit,
    /** A profile printed as published: sliced on the phone with its designer's settings, then the print setup. */
    onPrint: (() -> Unit)?,
    onKeep: () -> Unit,
    onPick: (TakeFile) -> Unit = {},
    problem: String? = null,
) {
    Column(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 24.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(96.dp).clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest),
                contentAlignment = Alignment.Center,
            ) {
                if (offer.picture != null) Image(offer.picture.asImageBitmap(), contentDescription = null, modifier = Modifier.fillMaxSize().padding(6.dp))
                else Icon(OrcaIcons.MakerWorld, contentDescription = null, modifier = Modifier.size(36.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(offer.title, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(
                    "by ${offer.designer} · ${offer.licence}",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                offer.profile?.let { Text(it, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp)) }
            }
        }
        if (offer.facts.isNotEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 16.dp)) {
                offer.facts.forEachIndexed { i, fact -> Fact(fact, marked = i == 0 && offer.madeForYours) }
            }
        }
        offer.coming?.let { (done, all) ->
            Column(Modifier.padding(top = 20.dp)) {
                Text(
                    "Taking it from MakerWorld… %.1f of %.1f MB".format(done / 1e6, all / 1e6),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                LinearProgressIndicator(progress = { if (all > 0) done.toFloat() / all else 0f }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
            }
        }
        if (offer.files.isNotEmpty()) {
            Text("In this download", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 20.dp, bottom = 4.dp))
            offer.files.forEach { f ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = f.picked && f.opens, onCheckedChange = { onPick(f) }, enabled = f.opens)
                    Column(Modifier.weight(1f)) {
                        Text(f.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            "%.1f MB".format(f.bytes / 1e6) + if (f.opens) "" else " · can't slice yet, kept in Files",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            HorizontalDivider(Modifier.padding(top = 8.dp))
        }
        val ready = offer.coming == null && problem == null
        val opening = offer.files.count { it.opens && it.picked }
        Button(onClick = onOpen, enabled = ready && (offer.files.isEmpty() || opening > 0), modifier = Modifier.fillMaxWidth().padding(top = 20.dp)) {
            Icon(OrcaIcons.Layers, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(if (offer.files.isEmpty()) "Open in Slicer" else "Open $opening in Slicer")
        }
        problem?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 16.dp)) }
        if (offer.profile != null && onPrint != null) {
            offer.printNote?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 12.dp)) }
            OutlinedButton(onClick = onPrint, enabled = ready, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) { Text("Set up a print…") }
        }
        TextButton(onClick = onKeep, enabled = ready, modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) {
            Text(if (offer.files.isEmpty()) "Keep in Files" else "Keep all in Files")
        }
    }
}

@Composable
private fun Fact(text: String, marked: Boolean) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = if (marked) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = if (marked) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
    ) {
        Text(text, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp))
    }
}
