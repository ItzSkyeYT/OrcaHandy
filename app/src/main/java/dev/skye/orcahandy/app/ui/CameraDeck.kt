package dev.skye.orcahandy.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import kotlinx.coroutines.flow.drop
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.skye.orcahandy.core.camera.CameraConfig

/** One page of a printer's camera pager. A null [source] is a camera that cannot be shown now; [unavailable] says why. */
data class CameraPage(
    val id: String,
    val title: String,
    /** The shared group the camera comes from, when it comes from one. */
    val group: String?,
    val source: CameraSource?,
    val unavailable: String?,
)

/**
 * What the printer page's camera card swipes through, and where it is. The
 * pages follow the printer's built-in camera, its own cameras and its groups'
 * cameras; the card opens on the printer's default one and then remembers
 * where the user swiped to for as long as the page is open.
 */
@Stable
class CameraDeckState {
    var pages by mutableStateOf<List<CameraPage>>(emptyList())
        private set
    private var defaultId by mutableStateOf(CameraConfig.BUILT_IN)
    private var chosenId by mutableStateOf<String?>(null)

    val selectedIndex: Int get() = pages.indexOfFirst { it.id == (chosenId ?: defaultId) }.coerceAtLeast(0)
    val selectedPage: CameraPage? get() = pages.getOrNull(selectedIndex)

    fun choose(id: String?) {
        chosenId = id
    }

    fun update(pages: List<CameraPage>, defaultId: String) {
        this.pages = pages
        this.defaultId = defaultId
    }
}

/**
 * The cameras of a deck to keep connected while [selected] is on screen: that
 * one, the pages either side of it in the pager, and the next one the
 * fullscreen switch goes to (it skips pages without a camera and wraps
 * around). At most three, so a page of cameras never streams them all at once;
 * the ones not shown are paused (issue #44).
 */
internal fun keptCameraSources(pages: List<CameraPage>, selected: Int): List<CameraSource> {
    if (pages.isEmpty()) return emptyList()
    val here = selected.coerceIn(pages.indices)
    val nextSwitch = (1 until pages.size).map { pages[(here + it) % pages.size] }.firstOrNull { it.source != null }
    return listOfNotNull(pages[here].source, pages.getOrNull(here + 1)?.source, pages.getOrNull(here - 1)?.source, nextSwitch?.source)
        .distinct()
        .take(3)
}

/**
 * The deck for [printerId], or null when the printer has only its own camera
 * (then the page keeps its single, ordinary camera card).
 */
@Composable
fun rememberCameraDeck(config: CameraConfig, printerId: String, builtIn: Pair<CameraSource?, String?>): CameraDeckState? {
    val state = remember(printerId) { CameraDeckState() }
    val deck = config.deckFor(printerId)
    val pages = deck.entries.map { entry ->
        val camera = entry.camera
        if (camera == null) {
            CameraPage(entry.id, "Printer camera", null, builtIn.first, builtIn.second)
        } else {
            CameraPage(entry.id, camera.name, entry.groupName, CameraSource.Custom(camera), null)
        }
    }
    state.update(pages, deck.entries[deck.startIndex].id)
    return if (pages.size > 1) state else null
}

/**
 * A horizontal pager over a printer's cameras with the camera's name and small
 * page dots under it. The pages either side are drawn too, so the cameras kept
 * ready there (issue #44) already show their picture while the swipe brings
 * them in. [page] draws each page: the camera, a note, or [CameraPagePlaceholder].
 */
@Composable
fun CameraPager(
    deck: CameraDeckState,
    /** The shape of the camera on screen: the pager takes it, and the pages either side fit into it. */
    aspectRatio: Float = 16f / 9f,
    page: @Composable (CameraPage) -> Unit,
) {
    val pages = deck.pages
    // Without this the pager grows to the tallest page it has drawn (a 4:3 neighbour under a 16:9 picture).
    val shape by androidx.compose.animation.core.animateFloatAsState(aspectRatio.coerceIn(0.25f, 4f), label = "camera shape")
    val pager = rememberPagerState(initialPage = deck.selectedIndex) { deck.pages.size }
    // Swipes choose the camera. The first page is the deck's own choice already: dropped, or it would undo a
    // choice made from outside just before (a motion alert's Cam, on a cold start).
    LaunchedEffect(pager) {
        snapshotFlow { pager.settledPage }.drop(1).collect { deck.choose(deck.pages.getOrNull(it)?.id) }
    }
    // And a choice made from outside (a motion alert, the fullscreen switch) moves the pager.
    LaunchedEffect(pager, deck.selectedIndex) {
        if (pager.currentPage != deck.selectedIndex && deck.selectedIndex in deck.pages.indices) pager.scrollToPage(deck.selectedIndex)
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        HorizontalPager(
            pager,
            modifier = Modifier.fillMaxWidth().aspectRatio(shape),
            pageSpacing = 12.dp,
            verticalAlignment = Alignment.Top,
            beyondViewportPageCount = 1,
        ) { index ->
            val current = pages.getOrNull(index)
            if (current != null) key(current.id) { page(current) }
        }
        val shown = pages.getOrNull(pager.currentPage)
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                listOfNotNull(shown?.title, shown?.group).joinToString(" · "),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                pages.indices.forEach { index ->
                    val on = index == pager.currentPage
                    Box(
                        Modifier
                            .size(if (on) 8.dp else 6.dp)
                            .clip(CircleShape)
                            .background(if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant),
                    )
                }
            }
        }
    }
}

/** A page whose camera is not kept ready: its icon and name. */
@Composable
fun CameraPagePlaceholder(page: CameraPage) {
    Surface(
        modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f),
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Box(contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(OrcaIcons.Videocam, contentDescription = null, tint = MaterialTheme.colorScheme.outline)
                Text(page.title, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
