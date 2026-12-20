package dev.skye.orcahandy.app.ui.makerworld

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlin.time.TimeSource
import kotlin.time.Duration.Companion.milliseconds
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.add
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridScope
import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridState
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridItemSpan
import androidx.compose.foundation.lazy.staggeredgrid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedIconButton
import androidx.compose.material3.SecondaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.skye.orcahandy.app.makerworld.LocalPictures
import dev.skye.orcahandy.app.makerworld.MakerWorldBrowser
import dev.skye.orcahandy.app.makerworld.MakerWorldBrowser.Screen
import dev.skye.orcahandy.app.makerworld.MakerWorldDesigners
import dev.skye.orcahandy.app.makerworld.DesignerTab
import dev.skye.orcahandy.app.makerworld.MwProblem
import dev.skye.orcahandy.app.makerworld.rememberPicture
import dev.skye.orcahandy.app.ui.LocalTabBarSpace
import dev.skye.orcahandy.app.ui.LocalTabRailSpace
import dev.skye.orcahandy.app.ui.OrcaIcons
import dev.skye.orcahandy.app.ui.rememberWindowShape
import dev.skye.orcahandy.core.log.logFailure
import dev.skye.orcahandy.core.sources.makerworld.MwBadge
import dev.skye.orcahandy.core.sources.makerworld.MwCard
import dev.skye.orcahandy.core.sources.makerworld.MwPinned
import dev.skye.orcahandy.core.sources.makerworld.MwPost
import dev.skye.orcahandy.core.sources.makerworld.MwPublicCollection
import kotlinx.coroutines.launch

/** What can be done on a designer's page; a null one has no button. */
class DesignerActions(
    val onBack: () -> Unit,
    val onTab: (DesignerTab) -> Unit,
    val onModel: (MwCard) -> Unit,
    val onCollection: (MwPublicCollection) -> Unit,
    val onFollow: (() -> Unit)? = null,
    val onShare: (() -> Unit)? = null,
    val onLink: (String) -> Unit = {},
    val onMoreModels: () -> Unit = {},
    val onMorePosts: () -> Unit = {},
    val onRefresh: (() -> Unit)? = null,
    val onRetry: () -> Unit = {},
    val onRetryCollections: () -> Unit = {},
    val menu: CardMenu? = null,
)

/** A designer's page from the browser's state: their profile, then Models, Collections and Posts. */
@Composable
internal fun DesignerScreen(browser: MakerWorldBrowser, screen: Screen.Designer, grids: (String) -> LazyStaggeredGridState, savePicture: SavePicture?) {
    val designers = browser.designers
    val all by designers.all.collectAsState()
    val listings by browser.listings.collectAsState()
    val context = LocalContext.current
    val key = "designer:${screen.uid}"
    val listing = listings[key]
    val d = all[screen.uid]
    LaunchedEffect(designers) { designers.notes.collect { android.widget.Toast.makeText(context, it, android.widget.Toast.LENGTH_SHORT).show() } }
    // Their collections are their page on the site's: shown only when it can be read, and they have some.
    val siteReadable = designers.canReadSite()
    val tabs = listOfNotNull(DesignerTab.MODELS, DesignerTab.COLLECTIONS.takeIf { siteReadable && (d?.profile?.collections ?: 1) > 0 }, DesignerTab.POSTS)
    LaunchedEffect(tabs, d?.tab) { d?.tab?.let { t -> if (t !in tabs) designers.pickTab(screen.uid, DesignerTab.MODELS) } }
    val handle = d?.profile?.handle
    DesignerPage(
        name = screen.name, avatar = screen.avatar, designer = d,
        models = listing?.cards.orEmpty(), modelsFooter = footerOf(listing) { browser.refresh(key) },
        tabs = tabs,
        grid = { t -> grids(if (t == DesignerTab.MODELS) key else "designer-${t.name.lowercase()}:${screen.uid}") },
        // On its side the list starts with the cards (no profile, no tabs): a kept place of its own.
        paneGrid = { t -> grids("designer-pane-${t.name.lowercase()}:${screen.uid}") },
        refreshing = (d?.loading == true && d.profile != null) || listing?.refreshing == true || d?.postsRefreshing == true ||
            (d?.collectionsLoading == true && d.collections != null),
        savePicture = savePicture,
        actions = DesignerActions(
            onBack = { browser.back() },
            onTab = { t -> designers.pickTab(screen.uid, t) },
            onModel = { c -> browser.open(Screen.Model(c.id, c)) },
            onCollection = { c -> browser.open(Screen.TheirCollection(c.id, c.title)) },
            // Through the signed-in page, as likes: no account page, no button.
            onFollow = if (browser.account != null) ({ designers.follow(screen.uid) }) else null,
            onShare = if (handle != null) ({ shareDesigner(context, handle, d.profile?.name ?: screen.name) }) else null,
            // Their own site or shop: the phone's browser.
            onLink = { url ->
                if (url.startsWith("https://") || url.startsWith("http://")) {
                    runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))) }
                        .logFailure("OrcaMakerWorld", "opening a designer's link")
                }
            },
            onMoreModels = { browser.more(key) },
            onMorePosts = { designers.morePosts(screen.uid) },
            onRefresh = { designers.refresh(screen.uid); if ((d?.tab ?: DesignerTab.MODELS) == DesignerTab.MODELS) browser.refresh(key) },
            // The profile's Try again: their models too, which failed with it when offline.
            onRetry = { designers.refresh(screen.uid); if ((d?.tab ?: DesignerTab.MODELS) == DesignerTab.MODELS) browser.refresh(key) },
            onRetryCollections = { designers.collections(screen.uid, again = true) },
            menu = cardMenu(browser, listing) { null },
        ),
    )
}

/** Their page's address on makerworld.com, through the phone's own share sheet. */
private fun shareDesigner(context: android.content.Context, handle: String, name: String) {
    val send = android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain")
        .putExtra(android.content.Intent.EXTRA_TEXT, "https://makerworld.com/en/@$handle")
        .putExtra(android.content.Intent.EXTRA_SUBJECT, name)
    runCatching { context.startActivity(android.content.Intent.createChooser(send, null)) }.logFailure("OrcaMakerWorld", "sharing a designer's page")
}

/**
 * A designer's page (after Bambu Handy's, in OrcaHandy's own look): their banner with the avatar over its
 * edge, the counts, name, handle, bio, links, badges and Follow, scrolling away with the page; then Models (pinned ones
 * first), Collections and Posts. Upright, the header is the first item of the list and the tabs stay at the top once it has
 * gone; on its side, the profile is a pane of its own beside the list.
 */
@Composable
fun DesignerPage(
    name: String,
    avatar: String?,
    designer: MakerWorldDesigners.Designer?,
    models: List<MwCard>,
    modelsFooter: FeedFooter,
    tabs: List<DesignerTab>,
    grid: (DesignerTab) -> LazyStaggeredGridState,
    actions: DesignerActions,
    refreshing: Boolean = false,
    savePicture: SavePicture? = null,
    paneGrid: (DesignerTab) -> LazyStaggeredGridState = grid,
) {
    val tab = designer?.tab?.takeIf { it in tabs } ?: DesignerTab.MODELS
    val (pinned, rest) = remember(designer?.profile?.pinned, designer?.pinned, models) {
        MwPinned.split(designer?.profile?.pinned.orEmpty(), designer?.pinned, models)
    }
    // A post's pictures full screen: its own pictures and the one tapped.
    var viewing by remember { mutableStateOf<Pair<List<String>, Int>?>(null) }
    val window = rememberWindowShape()
    val panes = window.isWide && window.width > window.height
    val content = DesignerContent(
        tab = tab, pinned = pinned, rest = rest, modelsFooter = modelsFooter, designer = designer, actions = actions,
        onPictures = { pictures, i -> viewing = pictures to i },
        // Beside the profile the list is narrower: three columns rather than two big ones.
        cardWidth = if (panes) 136.dp else 160.dp,
    )
    val side = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal).add(WindowInsets(left = LocalTabRailSpace.current))
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface).windowInsetsPadding(side)) {
        if (panes) Panes(name, avatar, designer, tabs, tab, paneGrid(tab), actions, content, refreshing)
        else Upright(name, avatar, designer, tabs, tab, grid, actions, content, refreshing)
    }
    viewing?.let { (pictures, start) -> PictureViewer(pictures, start, null, savePicture) { viewing = null } }
}

/** What goes under the tabs, for the tab that's chosen. */
private class DesignerContent(
    val tab: DesignerTab,
    val pinned: List<MwCard>,
    val rest: List<MwCard>,
    val modelsFooter: FeedFooter,
    val designer: MakerWorldDesigners.Designer?,
    val actions: DesignerActions,
    val onPictures: (List<String>, Int) -> Unit,
    val cardWidth: Dp,
) {
    val columns: StaggeredGridCells get() = if (tab == DesignerTab.POSTS) StaggeredGridCells.Adaptive(320.dp) else StaggeredGridCells.Adaptive(cardWidth)
    /** How many things are in the list, so its end coming on screen asks for more only once per page. */
    val size: Int get() = when (tab) { DesignerTab.MODELS -> pinned.size + rest.size; DesignerTab.COLLECTIONS -> designer?.collections?.size ?: 0; DesignerTab.POSTS -> designer?.posts?.size ?: 0 }

    /**
     * Where the list's loading is: 0 idle with more to come, 1 loading, 2 at its end, 3 a problem. A page that added
     * nothing to show (all mature, or posts with nothing in them) still moves this, so the end asks for the next one.
     */
    val progress: Int get() = when (tab) {
        DesignerTab.MODELS -> when (modelsFooter) { FeedFooter.None -> 0; FeedFooter.Loading -> 1; FeedFooter.End -> 2; is FeedFooter.Problem -> 3 }
        DesignerTab.POSTS -> designer.let { d -> when { d == null -> 1; d.postsLoading -> 1; d.postsProblem != null -> 3; d.postsEnd -> 2; else -> 0 } }
        DesignerTab.COLLECTIONS -> 2
    }

    fun more() = when (tab) { DesignerTab.MODELS -> actions.onMoreModels(); DesignerTab.POSTS -> actions.onMorePosts(); DesignerTab.COLLECTIONS -> Unit }

    fun fill(scope: LazyStaggeredGridScope) {
        when (tab) {
            DesignerTab.MODELS -> scope.models()
            DesignerTab.COLLECTIONS -> scope.collections()
            DesignerTab.POSTS -> scope.posts()
        }
    }

    private fun LazyStaggeredGridScope.models() {
        if (pinned.isNotEmpty()) {
            item(key = "pinned-label", span = StaggeredGridItemSpan.FullLine) { Label("Pinned", PinIcon) }
            items(pinned, key = { it.id }) { c -> ModelCard(feedCard(c), actions.menu) { actions.onModel(c) } }
            if (rest.isNotEmpty()) item(key = "rest-label", span = StaggeredGridItemSpan.FullLine) { Label("Newest", null) }
        }
        items(rest, key = { it.id }) { c -> ModelCard(feedCard(c), actions.menu) { actions.onModel(c) } }
        if (modelsFooter != FeedFooter.None) item(key = "footer", span = StaggeredGridItemSpan.FullLine) { Footer(modelsFooter, pinned.isEmpty() && rest.isEmpty()) }
    }

    private fun LazyStaggeredGridScope.collections() {
        val list = designer?.collections
        if (list != null) {
            items(list, key = { "c${it.id}" }) { c -> CollectionTile(c) { actions.onCollection(c) } }
            if (list.isEmpty()) item(key = "none", span = StaggeredGridItemSpan.FullLine) { Quiet("No collections") }
        } else if (designer?.collectionsFailed == true) {
            item(key = "failed", span = StaggeredGridItemSpan.FullLine) { Footer(FeedFooter.Problem("Couldn't load collections.", "Try again", actions.onRetryCollections), true) }
        } else {
            item(key = "loading", span = StaggeredGridItemSpan.FullLine) { Footer(FeedFooter.Loading, true) }
        }
    }

    private fun LazyStaggeredGridScope.posts() {
        val d = designer
        val posts = d?.posts.orEmpty()
        items(posts, key = { "post${it.id}" }) { p -> PostCard(p, actions.onModel, onPictures) }
        val footer: FeedFooter? = when {
            d == null || d.postsLoading -> FeedFooter.Loading
            d.postsProblem == MwProblem.SLOW_DOWN -> FeedFooter.Problem("MakerWorld says slow down. Wait a minute.", "Try again", actions.onMorePosts)
            d.postsProblem == MwProblem.OFFLINE -> FeedFooter.Problem(if (posts.isEmpty()) "MakerWorld needs the internet." else "Couldn't load more.", "Try again", actions.onMorePosts)
            d.postsEnd && posts.isEmpty() -> null
            d.postsEnd -> FeedFooter.End
            else -> FeedFooter.None
        }
        if (footer == null) item(key = "none", span = StaggeredGridItemSpan.FullLine) { Quiet("No posts") }
        else if (footer != FeedFooter.None) item(key = "footer", span = StaggeredGridItemSpan.FullLine) { Footer(footer, posts.isEmpty()) }
    }
}

/** The room after each list, by its kept state (the browser keeps those): back from a model, a short list's place holds. */
private val keptRoom = java.util.WeakHashMap<LazyStaggeredGridState, Int>()

/** Between the list's items (the profile, the tabs, the cards). */
private val ITEM_GAP = 8.dp

/** Upright: one list, the profile its first item; a solid bar with the name (and the tabs) once it has scrolled away. */
@Composable
private fun Upright(
    name: String, avatar: String?, designer: MakerWorldDesigners.Designer?, tabs: List<DesignerTab>, tab: DesignerTab, grid: (DesignerTab) -> LazyStaggeredGridState,
    actions: DesignerActions, content: DesignerContent, refreshing: Boolean,
) {
    val density = LocalDensity.current
    val state = grid(tab)
    val statusPx = WindowInsets.statusBars.getTop(density)
    val barPx = statusPx + with(density) { TOP_ROW.roundToPx() }
    var headerPx by remember { mutableIntStateOf(0) }
    // The list's gap between items, also between the profile and the tabs: their top is the profile's height plus this.
    val gapPx = with(density) { ITEM_GAP.roundToPx() }
    val bannerPx = with(density) { (screenWidth() / BANNER_RATIO).roundToPx() }
    // Solid once the banner and the avatar have gone under the bar; the tabs join it when theirs reach it.
    val solid by remember(state, bannerPx, barPx) { derivedStateOf { state.firstVisibleItemIndex > 0 || state.firstVisibleItemScrollOffset > bannerPx + with(density) { 40.dp.roundToPx() } - barPx } }
    val tabsUp by remember(state, barPx) {
        derivedStateOf {
            val t = state.layoutInfo.visibleItemsInfo.firstOrNull { it.key == "tabs" }
            if (t == null) state.firstVisibleItemIndex > 1 else t.offset.y < barPx
        }
    }
    // After a short list, room so its tabs can still reach the bar (without it they stopped just under the bar, a strip
    // of the profile showing between). Measured once the tabs and the list's end are both in view; none for long lists.
    val fills = remember { mutableStateMapOf<DesignerTab, Int>().apply { DesignerTab.entries.forEach { t -> keptRoom[grid(t)]?.let { put(t, it) } } } }
    // A scroll a new tab's list was too short for until its room was added: made again then, if it's recent.
    val pending = remember { mutableStateMapOf<DesignerTab, Pair<Int, TimeSource.Monotonic.ValueTimeMark>>() }
    LaunchedEffect(tab, state, barPx) {
        snapshotFlow {
            val info = state.layoutInfo
            val tabsAt = info.visibleItemsInfo.firstOrNull { it.key == "tabs" }?.offset?.y
            val endAt = info.visibleItemsInfo.firstOrNull { it.key == "fill" }?.offset?.y
            if (tabsAt == null || endAt == null) null
            else (info.viewportSize.height - info.afterContentPadding - barPx - (endAt - tabsAt) + 1).coerceAtLeast(0)
        }.filterNotNull().distinctUntilChanged().collect { need ->
            // A switch's scroll is looked at once, on the new list's first measure: left waiting, it could pull the list
            // back down later, under the finger of someone scrolling up.
            val asked = pending.remove(tab)?.takeIf { it.second.elapsedNow() < 1500.milliseconds }?.first
            val before = fills[tab] ?: 0
            if (before == need) return@collect
            // Held at the end of a list too short for its tabs, under the solid bar (a switch of tabs, or coming back
            // to a kept place): once the room is there, go on to where the tabs meet the bar.
            val stuck = need > before && solid && !tabsUp && !state.canScrollForward
            fills[tab] = need
            keptRoom[state] = need
            if (!stuck && asked == null) return@collect
            withFrameNanos { }
            val to = asked ?: (headerPx + gapPx - barPx)
            if (state.firstVisibleItemIndex == 0 && state.firstVisibleItemScrollOffset < to) state.scrollToItem(0, to)
        }
    }
    // Another tab: the profile stays where it was, or (scrolled past it) the new list starts with its tabs at the bar.
    val pick: (DesignerTab) -> Unit = { t ->
        if (t != tab) {
            val from = state
            val to = grid(t)
            val upTo = (headerPx + gapPx - barPx).coerceAtLeast(0)
            val shown = if (from.firstVisibleItemIndex == 0) from.firstVisibleItemScrollOffset.coerceAtMost(upTo) else upTo
            val toShown = if (to.firstVisibleItemIndex == 0) to.firstVisibleItemScrollOffset else Int.MAX_VALUE
            // Only while some of the profile shows on one side: a list scrolled past it keeps its place.
            if (shown < upTo || toShown < upTo) {
                pending[t] = shown to TimeSource.Monotonic.markNow()
                // Asked for, not waited on: a list never shown yet has no layout, and scrollToItem waits for its
                // first one, which only comes once the tab has switched (the tabs used to do nothing at all).
                to.requestScrollToItem(0, shown)
            }
            actions.onTab(t)
        }
    }
    MoreAtTheEnd(state, content)
    // A list of its own for each tab (each keeps its place).
    key(tab) { Refreshable(actions.onRefresh, refreshing, Modifier.fillMaxSize(), indicatorTop = with(density) { statusPx.toDp() }) {
        LazyVerticalStaggeredGrid(
            columns = content.columns, state = state,
            verticalItemSpacing = ITEM_GAP, horizontalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(start = 8.dp, end = 8.dp, bottom = 8.dp + LocalTabBarSpace.current + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()),
            modifier = Modifier.fillMaxSize(),
        ) {
            item(key = "header", span = StaggeredGridItemSpan.FullLine) {
                // The banner runs across the whole width, past the list's own side margins.
                Box(Modifier.edgeToEdge(8.dp).onSizeChanged { headerPx = it.height }) {
                    Header(name, avatar, designer, actions)
                }
            }
            item(key = "tabs", span = StaggeredGridItemSpan.FullLine) { Box(Modifier.edgeToEdge(8.dp)) { Tabs(tabs, tab, pick) } }
            content.fill(this)
            item(key = "fill", span = StaggeredGridItemSpan.FullLine) { Spacer(Modifier.height(with(density) { (fills[tab] ?: 0).toDp() })) }
        }
    } }
    // A plain box, not a Surface: touches on the clear part go through to the list.
    Box(Modifier.fillMaxWidth().background(if (solid) MaterialTheme.colorScheme.surfaceContainer else Color.Transparent)) {
        Column {
            Row(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.statusBars).height(TOP_ROW).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (solid) {
                    IconButton(onClick = actions.onBack) { Icon(OrcaIcons.ArrowBack, contentDescription = "Back") }
                    Avatar(designer?.profile?.avatar ?: avatar, designer?.profile?.name ?: name, 32)
                    Spacer(Modifier.width(10.dp))
                    Text(designer?.profile?.name ?: name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                } else RoundButton(actions.onBack) { Icon(OrcaIcons.ArrowBack, contentDescription = "Back") }
            }
            if (tabsUp) Tabs(tabs, tab, pick)
        }
    }
}

/** On its side: the profile on the left, scrolling on its own; the tabs and the list beside it. */
@Composable
private fun Panes(
    name: String, avatar: String?, designer: MakerWorldDesigners.Designer?, tabs: List<DesignerTab>, tab: DesignerTab, state: LazyStaggeredGridState,
    actions: DesignerActions, content: DesignerContent, refreshing: Boolean,
) {
    Row(Modifier.fillMaxSize()) {
        Box(Modifier.width(PANE).fillMaxHeight()) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                // The height is what's short on its side: a lower banner (still clear of the back button over it).
                Header(name, avatar, designer, actions, bannerRatio = 2.6f)
                Spacer(Modifier.height(16.dp))
                Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars))
                Spacer(Modifier.height(LocalTabBarSpace.current))
            }
            Row(Modifier.windowInsetsPadding(WindowInsets.statusBars).padding(8.dp)) {
                RoundButton(actions.onBack) { Icon(OrcaIcons.ArrowBack, contentDescription = "Back") }
            }
        }
        Column(Modifier.weight(1f).fillMaxHeight().windowInsetsPadding(WindowInsets.statusBars)) {
            Tabs(tabs, tab, actions.onTab)
            MoreAtTheEnd(state, content)
            key(tab) { Refreshable(actions.onRefresh, refreshing, Modifier.fillMaxSize(), indicatorTop = 0.dp) {
                LazyVerticalStaggeredGrid(
                    columns = content.columns, state = state,
                    verticalItemSpacing = 8.dp, horizontalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(start = 8.dp, end = 8.dp, top = 8.dp, bottom = 8.dp + LocalTabBarSpace.current + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()),
                    modifier = Modifier.fillMaxSize(),
                ) { content.fill(this) }
            } }
        }
    }
}

/** The list's end on screen: the next page of the tab's list, once per page. */
@Composable
private fun MoreAtTheEnd(state: LazyStaggeredGridState, content: DesignerContent) {
    val nearEnd by remember(state) {
        derivedStateOf {
            val last = state.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
            val total = state.layoutInfo.totalItemsCount
            total > 0 && last >= total - 6
        }
    }
    LaunchedEffect(nearEnd, content.tab, content.size, content.progress) { if (nearEnd && content.progress == 0) content.more() }
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun Refreshable(onRefresh: (() -> Unit)?, refreshing: Boolean, modifier: Modifier, indicatorTop: Dp, content: @Composable () -> Unit) {
    if (onRefresh == null) { Box(modifier) { content() }; return }
    val pull = rememberPullToRefreshState()
    PullToRefreshBox(
        isRefreshing = refreshing, onRefresh = onRefresh, modifier = modifier, state = pull,
        indicator = { PullToRefreshDefaults.Indicator(state = pull, isRefreshing = refreshing, modifier = Modifier.align(Alignment.TopCenter).padding(top = indicatorTop)) },
    ) { content() }
}

@Composable
private fun Tabs(tabs: List<DesignerTab>, selected: DesignerTab, onTab: (DesignerTab) -> Unit) {
    SecondaryTabRow(selectedTabIndex = tabs.indexOf(selected).coerceAtLeast(0), containerColor = MaterialTheme.colorScheme.surface) {
        tabs.forEach { t ->
            Tab(
                selected = t == selected, onClick = { onTab(t) },
                text = { Text(t.label, style = MaterialTheme.typography.titleSmall, maxLines = 1) },
                selectedContentColor = MaterialTheme.colorScheme.primary, unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * The profile: banner, the round avatar over its lower edge with the level under it, the counts beside it, then name, handle,
 * bio (one line, ⌄ for all of it), links, badges and Follow.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Header(name: String, avatar: String?, designer: MakerWorldDesigners.Designer?, actions: DesignerActions, bannerRatio: Float = BANNER_RATIO) {
    val profile = designer?.profile
    val scheme = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth()) {
        Banner(profile?.banner, bannerRatio)
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.Bottom) {
            // Half over the banner, as on Handy.
            Box(Modifier.lift(AVATAR / 2), contentAlignment = Alignment.BottomCenter) {
                Box(Modifier.padding(bottom = 8.dp).size(AVATAR).clip(CircleShape).background(scheme.surface), contentAlignment = Alignment.Center) {
                    Avatar(profile?.avatar ?: avatar, profile?.name ?: name, (AVATAR.value - 6).toInt())
                }
                profile?.level?.let { lv ->
                    Surface(shape = RoundedCornerShape(6.dp), color = scheme.tertiaryContainer, contentColor = scheme.onTertiaryContainer) {
                        Text("LV $lv", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp))
                    }
                }
            }
            Spacer(Modifier.width(12.dp))
            if (profile != null) Row(Modifier.weight(1f).padding(bottom = 8.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                Count(profile.following, "Following")
                Count(designer.followers ?: profile.followers, "Followers")
                Count(profile.likes, "Likes")
            }
        }
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(profile?.name ?: name, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                if (profile?.certified == true) {
                    Spacer(Modifier.width(6.dp))
                    Icon(OrcaIcons.CheckCircle, contentDescription = "Verified", tint = scheme.primary, modifier = Modifier.size(20.dp))
                }
            }
            profile?.handle?.let { Text("@$it", style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant) }
            val problem = designer?.problem
            when {
                designer != null && profile != null -> {
                    if (profile.bio.isNotBlank()) Bio(profile.bio)
                    if (profile.links.isNotEmpty()) Links(profile.links, actions.onLink)
                    if (profile.badges.isNotEmpty()) FlowRow(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        profile.badges.forEach { BadgeChip(it) }
                    }
                    FollowRow(designer, actions)
                }
                problem != null -> Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(problemText(problem), style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant, modifier = Modifier.weight(1f, fill = false))
                    TextButton(onClick = actions.onRetry) { Text("Try again") }
                }
                else -> Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp) }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

/** Their banner (MakerWorld's default stands for none: then a quiet colour), darker at the top for the bar's buttons. */
@Composable
private fun Banner(url: String?, ratio: Float) {
    val scheme = MaterialTheme.colorScheme
    val px = with(LocalDensity.current) { screenWidth().roundToPx() }
    val picture by rememberPicture(LocalPictures.current, url, px)
    Box(
        Modifier.fillMaxWidth().aspectRatio(ratio)
            .background(Brush.linearGradient(listOf(scheme.secondaryContainer, scheme.surfaceContainerHighest))),
    ) {
        picture?.let { Image(it.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
        Box(Modifier.fillMaxWidth().height(88.dp).background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.45f), Color.Transparent))))
    }
}

@Composable
private fun Count(n: Int, label: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(count(n), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** One line of it, ⌄ for the rest. */
@Composable
private fun Bio(text: String) {
    var open by rememberSaveable(text) { mutableStateOf(false) }
    var more by remember(text) { mutableStateOf(false) }
    Row(
        Modifier.padding(top = 8.dp).let { if (more || open) it.clickable { open = !open } else it },
        verticalAlignment = if (open) Alignment.Top else Alignment.CenterVertically,
    ) {
        Text(
            text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = if (open) Int.MAX_VALUE else 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false),
            onTextLayout = { if (!open) more = it.hasVisualOverflow },
        )
        if (more || open) Icon(
            OrcaIcons.ExpandMore, contentDescription = if (open) "Less" else "More", tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp).graphicsLayer { rotationZ = if (open) 180f else 0f },
        )
    }
}

/** The first link, "+N" for the others; a tap opens it, or the list of them. */
@Composable
private fun Links(links: List<String>, onLink: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box(Modifier.padding(top = 8.dp)) {
        Row(
            Modifier.clip(RoundedCornerShape(8.dp)).clickable { if (links.size == 1) onLink(links.first()) else open = true }.padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(LinkIcon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(shortLink(links.first()), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            if (links.size > 1) Text("  +${links.size - 1}", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            links.forEach { l -> DropdownMenuItem(text = { Text(shortLink(l), maxLines = 1, overflow = TextOverflow.Ellipsis) }, onClick = { open = false; onLink(l) }, leadingIcon = { Icon(LinkIcon, contentDescription = null) }) }
        }
    }
}

/** "https://www.instagram.com/maker01/" → "instagram.com/maker01". */
internal fun shortLink(url: String): String =
    url.substringAfter("://").removePrefix("www.").substringBefore('?').substringBefore('#').trimEnd('/')

/** A badge as a chip: its picture and title; a tap says what it's for. */
@Composable
private fun BadgeChip(b: MwBadge) {
    var open by remember { mutableStateOf(false) }
    Box {
        // A plain row, not a Surface: no 48 dp touch box around each, so the rows of chips sit close as on Handy.
        Row(
            Modifier.clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh)
                .clickable(enabled = b.about != null) { open = true }.padding(start = 8.dp, end = 10.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val px = with(LocalDensity.current) { 20.dp.roundToPx() }
            val icon by rememberPicture(LocalPictures.current, b.icon, px)
            Box(Modifier.size(20.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
                icon?.let { Image(it.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
            }
            Spacer(Modifier.width(6.dp))
            Text(b.title, style = MaterialTheme.typography.labelLarge, maxLines = 1)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            Text(b.about.orEmpty(), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).width(240.dp))
        }
    }
}

/** Follow (or Following, tap to stop) and Share. No Follow on your own page or without the account's page. */
@Composable
private fun FollowRow(designer: MakerWorldDesigners.Designer, actions: DesignerActions) {
    val follow = actions.onFollow?.takeIf { !designer.self }
    if (follow == null && actions.onShare == null) return
    Row(Modifier.fillMaxWidth().padding(top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        if (follow != null) {
            // Until their page on the site has said, the state isn't known: a tap could do the opposite of what it says.
            val known = designer.followed != null || designer.siteFailed
            val busy = designer.following || (!known && designer.siteReading)
            val modifier = Modifier.weight(1f).height(44.dp)
            if (designer.followed == true) FilledTonalButton(onClick = follow, enabled = !busy, modifier = modifier) {
                Icon(CheckIcon, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Following")
            } else Button(onClick = follow, enabled = !busy && known, modifier = modifier) {
                if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.6f))
                else Icon(PersonAddIcon, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Follow")
            }
        } else Spacer(Modifier.weight(1f))
        actions.onShare?.let { share ->
            Spacer(Modifier.width(8.dp))
            OutlinedIconButton(onClick = share, modifier = Modifier.size(44.dp)) { Icon(OrcaIcons.Share, contentDescription = "Share", modifier = Modifier.size(20.dp)) }
        }
    }
}

@Composable
private fun Label(text: String, icon: ImageVector?) {
    Row(Modifier.padding(start = 4.dp, top = 8.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        icon?.let { Icon(it, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(16.dp)); Spacer(Modifier.width(6.dp)) }
        Text(text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun Quiet(text: String) {
    Box(Modifier.fillMaxWidth().padding(vertical = 64.dp), contentAlignment = Alignment.Center) {
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** A collection as Handy shows one: its big picture, three small ones under it, the name, models and likes. */
@Composable
private fun CollectionTile(c: MwPublicCollection, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val pictures = LocalPictures.current
    Column(Modifier.clip(RoundedCornerShape(12.dp)).background(scheme.surfaceContainerLow).clickable(onClick = onClick)) {
        val bigPx = with(LocalDensity.current) { 200.dp.roundToPx() }
        val big by rememberPicture(pictures, c.picture, bigPx)
        Box(Modifier.fillMaxWidth().aspectRatio(1f).background(scheme.surfaceContainerHighest)) {
            big?.let { Image(it.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
        }
        val small = (if (c.cover != null) c.pictures else c.pictures.drop(1)).take(3)
        Row(Modifier.padding(start = 6.dp, end = 6.dp, top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (k in 0 until 3) {
                val px = with(LocalDensity.current) { 64.dp.roundToPx() }
                val picture by rememberPicture(pictures, small.getOrNull(k), px)
                Box(Modifier.weight(1f).aspectRatio(1f).clip(RoundedCornerShape(6.dp)).background(scheme.surfaceContainerHighest)) {
                    picture?.let { Image(it.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
                }
            }
        }
        Text(c.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 10.dp, end = 10.dp, top = 8.dp))
        Row(Modifier.padding(start = 10.dp, end = 10.dp, top = 4.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(if (c.models == 1) "1 model" else "${count(c.models)} models", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, modifier = Modifier.weight(1f))
            Icon(OrcaIcons.ThumbUp, contentDescription = null, tint = scheme.onSurfaceVariant, modifier = Modifier.size(14.dp))
            Spacer(Modifier.width(4.dp))
            Text(count(c.likes), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
        }
    }
}

/** A post: who and when, the words (6 lines, More), the pictures, the model it's about, likes and comments. */
@Composable
private fun PostCard(p: MwPost, onModel: (MwCard) -> Unit, onPictures: (List<String>, Int) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Surface(shape = RoundedCornerShape(16.dp), color = scheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Avatar(p.avatar, p.name, 36)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(p.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val time = remember(p.time) { commentWhen(p.time, System.currentTimeMillis()) }
                    time?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant) }
                }
            }
            if (p.text.isNotBlank()) PostText(p.text)
            if (p.pictures.isNotEmpty()) PostPictures(p.pictures) { i -> onPictures(p.pictures, i) }
            if (p.videos > 0 && p.pictures.isEmpty()) Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(OrcaIcons.Videocam, contentDescription = null, tint = scheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(if (p.videos == 1) "Video" else "${p.videos} videos", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
            }
            p.model?.let { m -> PostModel(m) { onModel(m) } }
            Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(OrcaIcons.ThumbUp, contentDescription = "Likes", tint = scheme.onSurfaceVariant, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(count(p.likes), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                Spacer(Modifier.width(20.dp))
                Icon(CommentIcon, contentDescription = "Comments", tint = scheme.onSurfaceVariant, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(count(p.comments), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun PostText(text: String) {
    var open by rememberSaveable(text) { mutableStateOf(false) }
    var more by remember(text) { mutableStateOf(false) }
    Column(Modifier.padding(top = 10.dp)) {
        Text(
            text, style = MaterialTheme.typography.bodyMedium, maxLines = if (open) Int.MAX_VALUE else 6, overflow = TextOverflow.Ellipsis,
            onTextLayout = { if (!open) more = it.hasVisualOverflow },
            modifier = Modifier.let { if (more || open) it.clickable { open = !open } else it },
        )
        if (more && !open) Text("More", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 4.dp).clickable { open = true })
    }
}

/** One picture at its own shape; several as a row of three squares, "+N" on the last. A tap opens them full screen. */
@Composable
private fun PostPictures(urls: List<String>, onOpen: (Int) -> Unit) {
    val source = LocalPictures.current
    val scheme = MaterialTheme.colorScheme
    if (urls.size == 1) {
        val px = with(LocalDensity.current) { 400.dp.roundToPx() }
        val picture by rememberPicture(source, urls.first(), px)
        val aspect = picture?.let { (it.width.toFloat() / it.height).coerceIn(0.8f, 1.8f) } ?: (4f / 3f)
        Box(Modifier.padding(top = 10.dp).fillMaxWidth().aspectRatio(aspect).clip(RoundedCornerShape(12.dp)).background(scheme.surfaceContainerHighest).clickable { onOpen(0) }) {
            picture?.let { Image(it.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
        }
        return
    }
    Row(Modifier.padding(top = 10.dp).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        val shown = urls.take(3)
        for (k in 0 until 3) {
            Box(Modifier.weight(1f).aspectRatio(1f)) {
                shown.getOrNull(k)?.let { url ->
                    val px = with(LocalDensity.current) { 200.dp.roundToPx() }
                    val picture by rememberPicture(source, url, px)
                    Box(Modifier.fillMaxSize().clip(RoundedCornerShape(10.dp)).background(scheme.surfaceContainerHighest).clickable { onOpen(k) }) {
                        picture?.let { Image(it.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
                        if (k == 2 && urls.size > 3) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.55f)), contentAlignment = Alignment.Center) {
                            Text("+${urls.size - 3}", style = MaterialTheme.typography.titleMedium, color = Color.White)
                        }
                    }
                }
            }
        }
    }
}

/** The model a post is about: its picture and name; a tap opens its page. */
@Composable
private fun PostModel(m: MwCard, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Surface(onClick = onClick, shape = RoundedCornerShape(12.dp), color = scheme.surfaceContainerHigh, modifier = Modifier.padding(top = 10.dp).fillMaxWidth()) {
        Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            val px = with(LocalDensity.current) { 64.dp.roundToPx() }
            val picture by rememberPicture(LocalPictures.current, m.picture, px)
            Box(Modifier.size(56.dp).clip(RoundedCornerShape(8.dp)).background(scheme.surfaceContainerHighest)) {
                picture?.let { Image(it.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(m.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Row(Modifier.padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(OrcaIcons.ThumbUp, contentDescription = null, tint = scheme.onSurfaceVariant, modifier = Modifier.size(12.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(count(m.likes), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                }
            }
            Icon(OrcaIcons.ChevronRight, contentDescription = null, tint = scheme.outline)
        }
    }
}

/** One of a designer's public collections: its models, read signed out. */
@Composable
internal fun TheirCollectionModels(browser: MakerWorldBrowser, screen: Screen.TheirCollection, grids: (String) -> LazyStaggeredGridState) {
    val listings by browser.listings.collectAsState()
    val key = "favorites:${screen.id}"
    val listing = listings[key]
    val room = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal).add(WindowInsets(left = LocalTabRailSpace.current))
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface).windowInsetsPadding(room)) {
        Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 12.dp, top = 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { browser.back() }) { Icon(OrcaIcons.ArrowBack, contentDescription = "Back") }
            Text(screen.title, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        CardGrid(
            cards = listing?.cards.orEmpty().map(::feedCard),
            footer = footerOf(listing) { browser.refresh(key) },
            onCard = { c -> browser.open(Screen.Model(c.id, listing?.cards?.firstOrNull { it.id == c.id })) },
            onEnd = { browser.more(key) },
            grid = grids(key),
            modifier = Modifier.fillMaxSize(),
            refreshing = listing?.refreshing == true,
            onRefresh = { browser.refresh(key) },
            menu = cardMenu(browser, listing) { null },
        )
    }
}

@Composable
private fun RoundButton(onClick: () -> Unit, content: @Composable () -> Unit) {
    Surface(shape = CircleShape, color = Color.Black.copy(alpha = 0.45f), contentColor = Color.White) {
        IconButton(onClick = onClick) { content() }
    }
}

/** Drawn [dy] higher than its place, and that much shorter there: the avatar half over the banner. */
private fun Modifier.lift(dy: Dp): Modifier = layout { measurable, constraints ->
    val p = measurable.measure(constraints)
    val up = dy.roundToPx().coerceAtMost(p.height)
    layout(p.width, p.height - up) { p.placeRelative(0, -up) }
}

/** As wide as the list itself, past its side margins of [margin] each (the banner and the tabs run across). */
private fun Modifier.edgeToEdge(margin: Dp): Modifier = layout { measurable, constraints ->
    val extra = (margin * 2).roundToPx()
    val wide = constraints.copy(minWidth = constraints.minWidth + extra, maxWidth = constraints.maxWidth + extra)
    val p = measurable.measure(wide)
    layout(constraints.maxWidth, p.height) { p.placeRelative(-margin.roundToPx(), 0) }
}

/** The window's width (the banner's, upright). */
@Composable
private fun screenWidth(): Dp = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp.dp

private val AVATAR = 88.dp
/** Banner width to height, as MakerWorld's banners are cut on a phone. */
private const val BANNER_RATIO = 2.4f
private val TOP_ROW = 64.dp
/** The profile's pane on a phone on its side. */
private val PANE = 340.dp

private fun icon(name: String, path: String): ImageVector = ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
    .addPath(pathData = addPathNodes(path), fill = SolidColor(Color.Black)).build()

// Material Icons' glyphs (Apache License 2.0), as OrcaIcons draws its own; kept here so the iPhone's shared icon file stays as is.
private val LinkIcon = icon(
    "Link",
    "M3.9,12c0,-1.71 1.39,-3.1 3.1,-3.1h4V7H7c-2.76,0 -5,2.24 -5,5s2.24,5 5,5h4v-1.9H7c-1.71,0 -3.1,-1.39 -3.1,-3.1z" +
        "M8,13h8v-2H8v2zM17,7h-4v1.9h4c1.71,0 3.1,1.39 3.1,3.1s-1.39,3.1 -3.1,3.1h-4V17h4c2.76,0 5,-2.24 5,-5s-2.24,-5 -5,-5z",
)
private val CheckIcon = icon("Check", "M9,16.17L4.83,12l-1.42,1.41L9,19 21,7l-1.41,-1.41z")
private val PersonAddIcon = icon(
    "PersonAdd",
    "M15,12c2.21,0 4,-1.79 4,-4s-1.79,-4 -4,-4 -4,1.79 -4,4 1.79,4 4,4zM6,10V7H4v3H1v2h3v3h2v-3h3v-2H6z" +
        "M15,14c-2.67,0 -8,1.34 -8,4v2h16v-2c0,-2.66 -5.33,-4 -8,-4z",
)
private val CommentIcon = icon("ChatBubbleOutline", "M20,2H4c-1.1,0 -2,0.9 -2,2v18l4,-4h14c1.1,0 2,-0.9 2,-2V4c0,-1.1 -0.9,-2 -2,-2zM20,16H6l-2,2V4h16v12z")
private val PinIcon = icon(
    "PushPin",
    "M16,9V4l1,0c0.55,0 1,-0.45 1,-1v0c0,-0.55 -0.45,-1 -1,-1H7C6.45,2 6,2.45 6,3v0c0,0.55 0.45,1 1,1l1,0v5c0,1.66 -1.34,3 -3,3h0v2" +
        "h5.97v7l1,1l1,-1v-7H19v-2h0C17.34,12 16,10.66 16,9z",
)
