package dev.skye.orcahandy.app.ui.makerworld

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.add
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.skye.orcahandy.app.makerworld.LocalPictures
import dev.skye.orcahandy.app.makerworld.MakerWorldAccount
import dev.skye.orcahandy.app.makerworld.MineStore
import dev.skye.orcahandy.app.makerworld.rememberPicture
import dev.skye.orcahandy.app.ui.LocalTabRailSpace
import dev.skye.orcahandy.app.ui.OrcaIcons
import dev.skye.orcahandy.core.sources.makerworld.MwCard
import kotlinx.coroutines.flow.MutableStateFlow

/** Which of your lists: one from your account, or Printed (from your print history). */
sealed interface MineKind {
    val title: String
    data class Account(val list: MakerWorldAccount.Mine) : MineKind { override val title get() = list.title }
    data object Printed : MineKind { override val title get() = "Printed" }
    data object History : MineKind { override val title get() = "History" }
}

/**
 * Your lists as cards like the Files tab's and your collections': Liked, Downloaded,
 * Printed, My models, each with its first pictures. Read when shown; a list that can't be read says so in its card.
 */
@Composable
fun MineCards(mine: MineStore, history: dev.skye.orcahandy.app.makerworld.ViewHistory?, onOpen: (MineKind) -> Unit) {
    val lists by mine.lists.collectAsState()
    val printed by mine.printed.collectAsState()
    val seen by (history?.cards ?: MutableStateFlow(emptyList())).collectAsState()
    LaunchedEffect(mine) { MakerWorldAccount.Mine.entries.forEach { if (lists[it]?.cards == null) mine.more(it) } }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        for (kind in listOfNotNull(
            MineKind.History.takeIf { history != null },
            MineKind.Account(MakerWorldAccount.Mine.LIKED), MineKind.Account(MakerWorldAccount.Mine.DOWNLOADED), MineKind.Printed,
            MineKind.Account(MakerWorldAccount.Mine.PUBLISHED),
        )) {
            val (cards, note) = when (kind) {
                is MineKind.Account -> lists[kind.list].let { l ->
                    l?.cards to when {
                        l == null || (l.loading && l.cards == null) -> null
                        l.failed && l.cards.isNullOrEmpty() -> "Couldn't load. Signed in?"
                        l.cards.isNullOrEmpty() -> "Nothing yet"
                        else -> null
                    }
                }
                MineKind.Printed -> printed to if (printed.isEmpty()) "MakerWorld models you print show here" else null
                MineKind.History -> seen to if (seen.isEmpty()) "Models you open show here. Only on this phone." else "Only on this phone"
            }
            ShelfCard(
                icon = iconOf(kind), title = kind.title,
                count = cards?.size?.let { n -> if (kind is MineKind.Account && lists[kind.list]?.end == false) "$n+" else "$n" },
                first = cards, note = note, onClick = { onOpen(kind) },
            )
        }
    }
}

private fun iconOf(kind: MineKind): ImageVector = when (kind) {
    MineKind.Printed -> OrcaIcons.Printer
    MineKind.History -> OrcaIcons.Schedule
    is MineKind.Account -> when (kind.list) {
        MakerWorldAccount.Mine.LIKED -> OrcaIcons.ThumbUp
        MakerWorldAccount.Mine.DOWNLOADED -> OrcaIcons.Download
        MakerWorldAccount.Mine.PUBLISHED -> OrcaIcons.MakerWorld
    }
}

/** One of your lists opened: its models in the usual grid, more as you scroll. */
@Composable
fun MineListScreen(
    mine: MineStore, kind: MineKind, grid: LazyStaggeredGridState, onBack: () -> Unit, onCard: (MwCard) -> Unit,
    history: dev.skye.orcahandy.app.makerworld.ViewHistory? = null,
) {
    val lists by mine.lists.collectAsState()
    val printed by mine.printed.collectAsState()
    val seen by (history?.cards ?: MutableStateFlow(emptyList())).collectAsState()
    var clearing by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
    val list = (kind as? MineKind.Account)?.let { lists[it.list] }
    val cards = when (kind) { is MineKind.Account -> list?.cards; MineKind.Printed -> printed; MineKind.History -> seen }
    LaunchedEffect(kind) { if (kind is MineKind.Account && list?.cards == null) mine.more(kind.list) }
    val room = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal).add(WindowInsets(left = LocalTabRailSpace.current))
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface).windowInsetsPadding(room)) {
        Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 12.dp, top = 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(OrcaIcons.ArrowBack, contentDescription = "Back") }
            Text(kind.title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            if (kind == MineKind.History && seen.isNotEmpty()) androidx.compose.material3.TextButton(onClick = { clearing = true }) { Text("Clear") }
        }
        if (clearing) dev.skye.orcahandy.app.ui.AppDialog(
            onDismissRequest = { clearing = false },
            title = { Text("Clear your history?") },
            text = { Text("For you keeps what it learned.") },
            confirmButton = { androidx.compose.material3.TextButton(onClick = { clearing = false; history?.clear() }) { Text("Clear") } },
            dismissButton = { androidx.compose.material3.TextButton(onClick = { clearing = false }) { Text("Keep") } },
        )
        CardGrid(
            cards = cards.orEmpty().map(::feedCard),
            footer = when {
                kind is MineKind.Account && (list == null || list.loading) -> FeedFooter.Loading
                kind is MineKind.Account && list?.failed == true && cards.isNullOrEmpty() ->
                    FeedFooter.Problem("Couldn't reach MakerWorld. Signed in?", "Try again") { mine.more(kind.list, fresh = true) }
                else -> FeedFooter.End
            },
            onCard = { c -> cards?.firstOrNull { it.id == c.id }?.let(onCard) },
            onEnd = { if (kind is MineKind.Account) mine.more(kind.list) },
            grid = grid,
            modifier = Modifier.fillMaxSize(),
            refreshing = list?.loading == true && !list.cards.isNullOrEmpty(),
            onRefresh = if (kind is MineKind.Account) ({ mine.more(kind.list, fresh = true) }) else null,
        )
    }
}

/** A card like the Files tab's: icon, title and count, four pictures (the last with "+N"), a note under it. */
@Composable
fun ShelfCard(icon: ImageVector, title: String, count: String?, first: List<MwCard>?, note: String?, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(10.dp))
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                    Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    count?.let {
                        Spacer(Modifier.width(8.dp))
                        Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                    }
                }
                Icon(OrcaIcons.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.outline)
            }
            val shown = first.orEmpty().take(4)
            if (first == null || shown.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (k in 0 until 4) {
                    Box(Modifier.weight(1f).aspectRatio(1f)) {
                        if (first == null || k < shown.size) {
                            val px = with(LocalDensity.current) { 120.dp.roundToPx() }
                            val picture by rememberPicture(LocalPictures.current, shown.getOrNull(k)?.picture, px)
                            Box(Modifier.fillMaxSize().clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
                                picture?.let { Image(it.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
                            }
                            val more = first.orEmpty().size - shown.size
                            if (k == shown.lastIndex && more > 0) {
                                Box(Modifier.fillMaxSize().clip(RoundedCornerShape(12.dp)).background(Color.Black.copy(alpha = 0.55f)), contentAlignment = Alignment.Center) {
                                    Text("+$more", style = MaterialTheme.typography.titleMedium, color = Color.White)
                                }
                            }
                        }
                    }
                }
            }
            note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}
