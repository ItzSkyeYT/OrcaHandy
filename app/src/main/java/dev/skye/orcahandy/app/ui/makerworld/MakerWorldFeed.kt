package dev.skye.orcahandy.app.ui.makerworld

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridState
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridItemSpan
import androidx.compose.foundation.lazy.staggeredgrid.items
import androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SecondaryScrollableTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRowDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.foundation.combinedClickable
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.skye.orcahandy.app.makerworld.LocalPictures
import dev.skye.orcahandy.app.makerworld.rememberPicture
import dev.skye.orcahandy.app.ui.LocalTabBarSpace
import dev.skye.orcahandy.app.ui.LocalTabRailSpace
import dev.skye.orcahandy.app.ui.OrcaIcons
import dev.skye.orcahandy.app.ui.rememberWindowShape
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity

/** A model as a card in the feed: picture, title, designer, likes. Pictures are addresses, loaded as the card shows. */
data class FeedCard(
    val id: Long,
    val title: String,
    val designer: String,
    val avatar: String?,
    val likes: Int,
    val picture: String?,
    /** The picture is MakerWorld's 3:4 portrait cover; else its own shape once loaded. */
    val portrait: Boolean,
)

/** A card's long-press menu (§6.9): only what's set is shown. */
class CardMenu(
    val why: ((FeedCard) -> Unit)? = null,
    /** Save or unsave, with whether it's saved now. */
    val save: ((FeedCard) -> Unit)? = null,
    val isSaved: (FeedCard) -> Boolean = { false },
    val notInterested: ((FeedCard) -> Unit)? = null,
    val fewerFromDesigner: ((FeedCard) -> Unit)? = null,
)

/** Under the cards: more coming, the end, or why not. */
sealed interface FeedFooter {
    data object Loading : FeedFooter
    data object End : FeedFooter
    data object None : FeedFooter
    data class Problem(val text: String, val action: String, val onAction: () -> Unit) : FeedFooter
}

/**
 * Our own MakerWorld tab (route B), after Bambu Handy's: a search field and the bell on top, the
 * tabs, and a two-column grid of cards as tall as their pictures, with only what's needed under each.
 */
@Composable
fun MakerWorldFeed(
    tabs: List<String>,
    selected: Int,
    cards: List<FeedCard>,
    footer: FeedFooter,
    unread: Int,
    onSearch: () -> Unit,
    /** Null until MakerWorld's notifications are in: no bell that does nothing. */
    onBell: (() -> Unit)?,
    onTab: (Int) -> Unit,
    onMore: () -> Unit,
    onCard: (FeedCard) -> Unit,
    onEnd: () -> Unit,
    grid: LazyStaggeredGridState = rememberLazyStaggeredGridState(),
    refreshing: Boolean = false,
    onRefresh: (() -> Unit)? = null,
    menu: CardMenu? = null,
    onSeen: ((List<Pair<Long, Int>>) -> Unit)? = null,
    /** The saved models; null: no button. */
    onSaved: (() -> Unit)? = null,
    /** Above the first cards, the whole width (For you's fresh start); null: none. */
    header: (@Composable () -> Unit)? = null,
) {
    val room = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal).add(WindowInsets(left = LocalTabRailSpace.current))
    // On a phone on its side the height is what's short: the search and the tabs slide away as the grid goes
    // down and come back as it comes up. Held upright they stay put.
    val window = rememberWindowShape()
    val sliding = window.width > window.height
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface).windowInsetsPadding(room)) {
        if (!sliding) {
            Top(tabs, selected, unread, onSearch, onBell, onTab, onMore, onSaved, Modifier)
            CardGrid(cards, footer, onCard, onEnd, grid, Modifier.fillMaxSize(), refreshing, onRefresh, menu, onSeen, header = header)
        } else {
            val density = LocalDensity.current
            // Started at their usual height (the search's 56 dp and the tabs' 48), so the first frame doesn't jump once
            // they're measured.
            val hider = remember { Hider(with(density) { 104.dp.toPx() }) }
            SideEffect { hider.grid = grid }
            // Another tab's list: its search and tabs shown again.
            LaunchedEffect(grid) { hider.hidden = 0f }
            val surface = MaterialTheme.colorScheme.surface
            val top = with(density) { hider.height.toDp() }
            // The grid runs under the search and tabs, starting below them; they're drawn over it and only moved (no new
            // layout as they go), and cut off at the status bar.
            Box(Modifier.fillMaxSize().clipToBounds().nestedScroll(hider)) {
                CardGrid(cards, footer, onCard, onEnd, grid, Modifier.fillMaxSize(), refreshing, onRefresh, menu, onSeen, top = top, header = header)
                Top(
                    tabs, selected, unread, onSearch, onBell, onTab, onMore, onSaved,
                    Modifier.fillMaxWidth()
                        .onSizeChanged { hider.height = it.height.toFloat() }
                        .graphicsLayer { translationY = -hider.offset() }
                        .background(surface),
                )
            }
        }
    }
}

/** The search field with Saved and the bell, and the tabs with the categories' ▾ under it. */
@Composable
private fun Top(
    tabs: List<String>, selected: Int, unread: Int, onSearch: () -> Unit, onBell: (() -> Unit)?, onTab: (Int) -> Unit, onMore: () -> Unit,
    onSaved: (() -> Unit)?, modifier: Modifier,
) {
    Column(modifier) {
        Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Surface(
                onClick = onSearch, shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier.weight(1f).height(48.dp),
            ) {
                Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(OrcaIcons.Search, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(22.dp))
                    Spacer(Modifier.width(12.dp))
                    Text("Search MakerWorld", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            onSaved?.let { IconButton(onClick = it) { Icon(OrcaIcons.Bookmark, contentDescription = "Saved") } }
            if (onBell != null) IconButton(onClick = onBell) {
                BadgedBox(badge = { if (unread > 0) Badge { Text("$unread") } }) {
                    Icon(OrcaIcons.NotificationsNone, contentDescription = "Notifications")
                }
            } else if (onSaved == null) Spacer(Modifier.width(8.dp))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            SecondaryScrollableTabRow(
                selectedTabIndex = selected, edgePadding = 4.dp, divider = {},
                containerColor = Color.Transparent, modifier = Modifier.weight(1f),
                indicator = {
                    TabRowDefaults.SecondaryIndicator(Modifier.tabIndicatorOffset(selected, matchContentSize = true).clip(RoundedCornerShape(2.dp)), height = 3.dp)
                },
            ) {
                tabs.forEachIndexed { i, label ->
                    Tab(
                        selected = i == selected, onClick = { onTab(i) },
                        text = { Text(label, style = MaterialTheme.typography.titleSmall, maxLines = 1) },
                        selectedContentColor = MaterialTheme.colorScheme.primary, unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            IconButton(onClick = onMore) { Icon(OrcaIcons.ExpandMore, contentDescription = "Categories") }
        }
    }
}

/**
 * How far the search and tabs have slid up. They follow what the grid really scrolled, so they move with the cards, never on
 * their own; let go half way, they finish the move. Never drawn higher than the grid is from its top, so no gap ever opens
 * over the first cards (a jump to the top, a fresh list).
 */
private class Hider(start: Float) : NestedScrollConnection {
    var grid: LazyStaggeredGridState? = null
    var height by mutableFloatStateOf(start)
    var hidden by mutableFloatStateOf(0f)
    /** Goes up with each touch, so a finishing slide stops as soon as the grid moves again. */
    private var turn = 0

    /** How far the grid is from its very top, as far as it matters here. */
    private fun room(): Float {
        val g = grid ?: return Float.MAX_VALUE
        return if (g.firstVisibleItemIndex == 0) g.firstVisibleItemScrollOffset.toFloat() else Float.MAX_VALUE
    }

    fun offset(): Float = minOf(hidden, room(), height).coerceAtLeast(0f)

    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        turn++
        return Offset.Zero
    }

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        // Down the grid (cards moving up) hides them, up shows them, by the same amount.
        hidden = (hidden - consumed.y).coerceIn(0f, height)
        return Offset.Zero
    }

    override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
        val now = offset()
        if (now > 0f && now < height) {
            val mine = ++turn
            val to = if (now > height / 2 && room() >= height) height else 0f
            hidden = now
            animate(now, to, animationSpec = tween(180)) { v, _ -> if (turn == mine) hidden = v }
        }
        return Velocity.Zero
    }
}

/** The two-column grid of cards, asking for more near its end. Also the search's results. */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun CardGrid(
    cards: List<FeedCard>, footer: FeedFooter, onCard: (FeedCard) -> Unit, onEnd: () -> Unit, grid: LazyStaggeredGridState, modifier: Modifier,
    refreshing: Boolean = false,
    /** Pull down to ask for the list anew; null: no pulling. */
    onRefresh: (() -> Unit)? = null,
    menu: CardMenu? = null,
    /** Cards that stayed on screen a second (id, place), each told once: For you learns what you pass over. */
    onSeen: ((List<Pair<Long, Int>>) -> Unit)? = null,
    /** Room over the first cards for what's drawn over the grid (the search and tabs, on a phone on its side). */
    top: Dp = 0.dp,
    /** Above the first cards, the whole width; null: none. */
    header: (@Composable () -> Unit)? = null,
) {
    if (onRefresh == null) { Grid(cards, footer, onCard, onEnd, grid, modifier, menu, onSeen, top, header); return }
    val pull = rememberPullToRefreshState()
    PullToRefreshBox(
        isRefreshing = refreshing, onRefresh = onRefresh, modifier = modifier, state = pull,
        // Comes down from under whatever is drawn over the grid.
        indicator = { PullToRefreshDefaults.Indicator(state = pull, isRefreshing = refreshing, modifier = Modifier.align(Alignment.TopCenter).padding(top = top)) },
    ) {
        Grid(cards, footer, onCard, onEnd, grid, Modifier.fillMaxSize(), menu, onSeen, top, header)
    }
}

@Composable
private fun Grid(
    cards: List<FeedCard>, footer: FeedFooter, onCard: (FeedCard) -> Unit, onEnd: () -> Unit, grid: LazyStaggeredGridState, modifier: Modifier,
    menu: CardMenu?, onSeen: ((List<Pair<Long, Int>>) -> Unit)?, top: Dp, header: (@Composable () -> Unit)? = null,
) {
    // The pictures of cards not on screen yet start loading as soon as their page has come: scrolling finds them there.
    val pictures = LocalPictures.current
    val prefetchScope = androidx.compose.runtime.rememberCoroutineScope()
    val cardPx = with(LocalDensity.current) { 200.dp.roundToPx() }
    LaunchedEffect(cards.size) { pictures?.prefetch(prefetchScope, cards.takeLast(24).mapNotNull { it.picture }, cardPx) }
    if (onSeen != null) {
        val told = remember(grid) { HashSet<Long>() }
        LaunchedEffect(grid, onSeen) {
            // Only cards mostly on screen (60%), with the grid at rest a second: a card flung past says nothing.
            snapshotFlow {
                val info = grid.layoutInfo
                val top = info.viewportStartOffset
                val bottom = info.viewportEndOffset
                info.visibleItemsInfo.mapNotNull { v ->
                    val id = v.key as? Long ?: return@mapNotNull null
                    val shown = (minOf(bottom, v.offset.y + v.size.height) - maxOf(top, v.offset.y)).toFloat() / v.size.height.coerceAtLeast(1)
                    // A card's place among the cards: a header above them isn't one.
                    if (shown >= 0.6f) id to (v.index - if (header != null) 1 else 0) else null
                }
            }
                .distinctUntilChanged()
                .collectLatest { visible ->
                    delay(1000)
                    val fresh = visible.filter { told.add(it.first) }
                    if (fresh.isNotEmpty()) onSeen(fresh)
                }
        }
    }
    val nearEnd by remember(grid) {
        derivedStateOf {
            val last = grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
            val total = grid.layoutInfo.totalItemsCount
            total > 0 && last >= total - 8
        }
    }
    LaunchedEffect(nearEnd, cards.size) { if (nearEnd || cards.isEmpty()) onEnd() }
    LazyVerticalStaggeredGrid(
        columns = StaggeredGridCells.Adaptive(160.dp),
        state = grid,
        verticalItemSpacing = 8.dp,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(
            start = 8.dp, end = 8.dp, top = 4.dp + top,
            bottom = 8.dp + LocalTabBarSpace.current + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding(),
        ),
        modifier = modifier,
    ) {
        header?.let { h -> item(key = "header", span = StaggeredGridItemSpan.FullLine) { h() } }
        items(cards, key = { it.id }) { card -> ModelCard(card, menu) { onCard(card) } }
        if (footer != FeedFooter.None) item(key = "footer", span = StaggeredGridItemSpan.FullLine) { Footer(footer, cards.isEmpty()) }
    }
}

/** Under a list: the spinner, "That's all" (or "Nothing here" when it's empty), or why not with what helps. */
@Composable
internal fun Footer(footer: FeedFooter, empty: Boolean) {
    Box(Modifier.fillMaxWidth().padding(vertical = if (empty) 96.dp else 20.dp), contentAlignment = Alignment.Center) {
        when (footer) {
            FeedFooter.Loading -> CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 3.dp)
            FeedFooter.End -> if (!empty) Text("That's all", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                else Text("Nothing here", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            is FeedFooter.Problem -> Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(horizontal = 32.dp)) {
                Text(footer.text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
                TextButton(onClick = footer.onAction) { Text(footer.action) }
            }
            FeedFooter.None -> Unit
        }
    }
}

/** A model as a card in a grid: picture, title, designer, likes; long press for [menu]. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
internal fun ModelCard(card: FeedCard, menu: CardMenu?, onClick: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    val pictures = LocalPictures.current
    val width = with(LocalDensity.current) { 200.dp.roundToPx() }
    val picture by rememberPicture(pictures, card.picture, width)
    val aspect = when {
        card.portrait -> 0.75f
        picture != null -> (picture!!.width.toFloat() / picture!!.height).coerceIn(0.75f, 1.34f)
        else -> 1f
    }
    Column(
        Modifier.clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceContainerLow)
            .combinedClickable(onClick = onClick, onLongClick = if (menu != null) ({ open = true }) else null),
    ) {
        if (menu != null) DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            menu.why?.let { f -> DropdownMenuItem(text = { Text("Why this?") }, onClick = { open = false; f(card) }) }
            menu.save?.let { f -> DropdownMenuItem(text = { Text("Save to…") }, onClick = { open = false; f(card) }) }
            menu.notInterested?.let { f -> DropdownMenuItem(text = { Text("Not interested") }, onClick = { open = false; f(card) }) }
            if (card.designer.isNotBlank()) menu.fewerFromDesigner?.let { f ->
                DropdownMenuItem(text = { Text("Fewer from ${card.designer}") }, onClick = { open = false; f(card) })
            }
        }
        Box(Modifier.fillMaxWidth().aspectRatio(aspect).background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
            picture?.let { Image(it.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
        }
        Text(
            card.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 10.dp, end = 10.dp, top = 8.dp),
        )
        Row(Modifier.padding(start = 10.dp, end = 10.dp, top = 6.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Avatar(card.avatar, card.designer, 20)
            Spacer(Modifier.width(6.dp))
            Text(
                card.designer, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
            )
            Icon(OrcaIcons.ThumbUp, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(14.dp))
            Spacer(Modifier.width(4.dp))
            Text(count(card.likes), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** A designer's round picture, or their first letter while it comes (or when there's none). */
@Composable
fun Avatar(url: String?, name: String, sizeDp: Int) {
    val px = with(LocalDensity.current) { sizeDp.dp.roundToPx() }
    val picture by rememberPicture(LocalPictures.current, url, px)
    Box(Modifier.size(sizeDp.dp).clip(CircleShape).background(MaterialTheme.colorScheme.secondaryContainer), contentAlignment = Alignment.Center) {
        picture?.let { Image(it.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
            ?: Text(name.take(1).uppercase(), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSecondaryContainer)
    }
}

/** 5446 → "5.4K", as MakerWorld and Handy write them. */
fun count(n: Int): String = when {
    n >= 1_000_000 -> String.format(java.util.Locale.ROOT, "%.1fM", n / 1e6).replace(".0M", "M")
    n >= 1_000 -> String.format(java.util.Locale.ROOT, "%.1fK", n / 1e3).replace(".0K", "K")
    else -> "$n"
}
