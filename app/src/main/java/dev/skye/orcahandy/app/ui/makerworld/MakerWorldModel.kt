package dev.skye.orcahandy.app.ui.makerworld

import dev.skye.orcahandy.core.log.logFailure
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import dev.skye.orcahandy.app.makerworld.LocalPictures
import dev.skye.orcahandy.app.makerworld.MakerWorldBrowser.CommentsState
import dev.skye.orcahandy.app.makerworld.PageAttention
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilterChip
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.delay
import dev.skye.orcahandy.app.makerworld.rememberPicture
import dev.skye.orcahandy.app.makerworld.rememberPictureOrFail
import dev.skye.orcahandy.app.ui.LocalTabBarSpace
import dev.skye.orcahandy.app.ui.LocalTabRailSpace
import dev.skye.orcahandy.app.ui.OrcaIcons
import dev.skye.orcahandy.app.ui.rememberWindowShape
import dev.skye.orcahandy.core.sources.makerworld.MwCard
import dev.skye.orcahandy.core.sources.makerworld.MwComment
import dev.skye.orcahandy.core.sources.makerworld.MwModel
import dev.skye.orcahandy.core.sources.makerworld.MwProfile

/** Why the file didn't come, said plainly, with the one thing that helps. */
data class TakeTrouble(val text: String, val action: String?, val onAction: () -> Unit)

/**
 * A model on our own screens (route B), after Handy's: its pictures, title and designer, the print
 * profiles (those for your printer first), the description, what people said, and one button that takes the chosen profile
 * into OrcaHandy. [card] shows at once while [model] comes.
 */
@Composable
fun MakerWorldModelPage(
    card: MwCard?,
    model: MwModel?,
    loading: Boolean,
    problem: String?,
    printerCode: String?,
    taking: Boolean,
    trouble: TakeTrouble?,
    onBack: () -> Unit,
    onWebsite: (profileId: Long?) -> Unit,
    onRetry: () -> Unit,
    onTake: (MwProfile) -> Unit,
    /** Notes the little things you do here, for For you (null in previews). */
    attention: PageAttention? = null,
    /** Shares the model's address (the phone's own share sheet); null: no button. */
    onShare: (() -> Unit)? = null,
    /** Liked on MakerWorld (null: not known, or no account); null [onLike]: no button. */
    liked: Boolean? = null,
    onLike: (() -> Unit)? = null,
    saved: Boolean = false,
    onSave: (() -> Unit)? = null,
    /** The model's comments as far as they've come (they're asked for when the page opens); null: none asked. */
    comments: CommentsState? = null,
    /** The next comments from MakerWorld, once "Show more" runs past those already here. */
    onMoreComments: () -> Unit = {},
    /** Where the page is scrolled to; the look tests start it further down. */
    list: LazyListState = rememberLazyListState(),
    /** The profile chosen when the page opens (a link's); null: the first, the best for your printer. */
    startProfile: Long? = null,
    /** A tap on the designer: their models. */
    onDesigner: ((dev.skye.orcahandy.core.sources.makerworld.MwDesigner) -> Unit)? = null,
    /** What can be done with the comments (like, reply, write…); null: shown only. */
    commentActions: CommentActions? = null,
    /** Saves a picture shown full screen to the phone's Gallery; null: no Save button. */
    savePicture: SavePicture? = null,
    /** A link tapped in the description (a MakerWorld model's opens here); null: links do nothing (previews). */
    onLink: ((String) -> Unit)? = null,
    /** A tag tapped under the description: a search for it; null: tags shown only. */
    onTag: ((String) -> Unit)? = null,
) {
    val shown = model?.card ?: card
    if (model != null) SideEffect { attention?.loaded = true }
    // All of a model's pictures start loading when its page comes, not only the one on screen.
    val pictures = LocalPictures.current
    val prefetchScope = rememberCoroutineScope()
    val pagePx = with(LocalDensity.current) { LocalConfiguration.current.screenWidthDp.dp.roundToPx() }
    LaunchedEffect(model?.pictures) { model?.pictures?.let { pictures?.prefetch(prefetchScope, it, pagePx) } }
    var viewing by rememberSaveable { mutableStateOf<Int?>(null) }
    // A comment's pictures full screen: its own pictures, and the one tapped.
    var commentPictures by remember { mutableStateOf<Pair<List<String>, Int>?>(null) }
    // Scrolled down to the profiles: reading on.
    LaunchedEffect(list, attention) {
        snapshotFlow { list.layoutInfo.visibleItemsInfo.any { it.key == "profiles-title" } }.collect { if (it) attention?.reachedProfiles = true }
    }
    val profiles = remember(model, printerCode) { model?.profiles.orEmpty().sortedWith(profileOrder(printerCode)) }
    var picked by rememberSaveable(model?.card?.id) { mutableStateOf(startProfile) }
    var showOthers by rememberSaveable(model?.card?.id) { mutableStateOf(false) }
    val chosen = profiles.firstOrNull { it.id == picked } ?: profiles.firstOrNull()
    val side = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal).add(WindowInsets(left = LocalTabRailSpace.current))
    val urls = model?.pictures ?: listOfNotNull(shown?.picture)
    // Held here rather than in the pictures, so the picture you're on stays when the phone turns.
    val pager = rememberPagerState { urls.size.coerceAtLeast(1) }
    // A phone on its side: the 4:3 pictures across the whole width were taller than the screen and only grey
    // showed. Wider than tall, with room for two: the pictures whole on the left, the rest scrolling on the right.
    val window = rememberWindowShape()
    val twoPanes = window.isWide && window.width > window.height
    // Beside the details the picture is always there, so it counts as looked at only while the page is at its top.
    val atTop by remember(list) { derivedStateOf { list.firstVisibleItemIndex == 0 } }
    val open: (Int) -> Unit = { i ->
        attention?.openedViewer = true
        viewing = i
    }
    val toWebsite = { attention?.website = true; onWebsite(chosen?.id) }
    // Three comments at first, ten more on each "Show more"; MakerWorld is asked for more only when those here run out.
    var commentsShown by rememberSaveable(shown?.id) { mutableIntStateOf(3) }
    val moreComments = {
        val next = commentsShown + 10
        commentsShown = next
        val c = comments
        if (c != null && next > c.comments.size && !c.end) onMoreComments()
    }

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface).windowInsetsPadding(side)) {
        Row(Modifier.fillMaxSize()) {
            if (twoPanes) Box(Modifier.weight(1f).fillMaxHeight().background(Color.Black)) {
                Pictures(urls, pager, attention, still = atTop && !list.isScrollInProgress, fit = true, modifier = Modifier.fillMaxSize(), onOpen = open)
                // Over the picture, clear of the status bar, as in portrait.
                Row(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.statusBars).padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    RoundButton(onBack) { Icon(OrcaIcons.ArrowBack, contentDescription = "Back") }
                    Spacer(Modifier.weight(1f))
                    RoundButton(toWebsite) { Icon(OrcaIcons.OpenInNew, contentDescription = "On the website") }
                }
            }
            Column(Modifier.weight(1f).fillMaxHeight()) {
                LazyColumn(
                    // Beside the pictures nothing runs under the status bar: the details start below it.
                    Modifier.weight(1f).fillMaxWidth().then(if (twoPanes) Modifier.windowInsetsPadding(WindowInsets.statusBars) else Modifier),
                    state = list, contentPadding = PaddingValues(bottom = 16.dp),
                ) {
                    if (!twoPanes) item(key = "pictures") {
                        // Below the status bar and the back/website row, not under them: lower, where a thumb swipes
                        // through them more easily.
                        Column {
                            Spacer(Modifier.windowInsetsTopHeight(WindowInsets.statusBars))
                            Spacer(Modifier.height(TOP_ROW))
                            Pictures(urls, pager, attention, still = !list.isScrollInProgress, fit = false, modifier = Modifier.fillMaxWidth().aspectRatio(4f / 3f), onOpen = open)
                        }
                    }
                    item(key = "head") { Head(shown, onDesigner) }
                    if (shown != null && (onLike != null || onSave != null || onShare != null)) item(key = "actions") {
                        // MakerWorld's count already holds a like made before the page was read: only a tap on this visit
                        // moves it (before, a liked model showed one more than MakerWorld).
                        var tapped by remember(shown.id) { mutableStateOf<Boolean?>(null) }
                        val before = remember(shown.id) { liked == true }
                        val delta = when (tapped) { true -> if (before) 0 else 1; false -> if (before) -1 else 0; null -> 0 }
                        Actions(
                            likes = (shown.likes + delta).coerceAtLeast(0), liked = liked == true, saved = saved,
                            onLike = onLike?.let { l -> { tapped = liked != true; l() } }, onSave = onSave,
                            onShare = onShare?.let { s -> { attention?.shared = true; s() } },
                        )
                    }
                    when {
                        model != null -> {
                            item(key = "profiles-title") {
                                Text(
                                    if (profiles.isEmpty()) "No print profiles" else "Print profile",
                                    style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 8.dp),
                                )
                            }
                            // The one it'll print (yours first), and the others folded away under it.
                            chosen?.let { c -> item(key = "p${c.id}") { ProfileRow(c, true, printerCode) {} } }
                            val others = profiles.filter { it.id != chosen?.id }
                            if (others.isNotEmpty()) item(key = "others") {
                                Surface(
                                    onClick = { showOthers = !showOthers }, shape = RoundedCornerShape(14.dp), color = Color.Transparent,
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp),
                                ) {
                                    Row(Modifier.padding(horizontal = 12.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Text("Other profiles (${others.size})", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
                                        Icon(
                                            OrcaIcons.ExpandMore, contentDescription = if (showOthers) "Hide" else "Show",
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.graphicsLayer { rotationZ = if (showOthers) 180f else 0f },
                                        )
                                    }
                                }
                            }
                            if (showOthers) items(others, key = { "p${it.id}" }) { p ->
                                ProfileRow(p, false, printerCode) {
                                    attention?.let { a -> a.pickedProfile = true; a.profilesPicked += p.id }
                                    picked = p.id
                                    showOthers = false
                                }
                            }
                            if (model.summary.isNotBlank() || model.summaryHtml.isNotBlank() || model.card.tags.isNotEmpty() || shown?.licence != null) {
                                item(key = "summary") {
                                    About(model, shown?.licence, onLink = { url -> onLink?.invoke(url) }, onTag = onTag, onMore = { attention?.readMore = true })
                                }
                            }
                            commentItems(comments, commentsShown, moreComments, { pictures, i -> commentPictures = pictures to i }, commentActions)
                        }
                        loading -> item(key = "loading") { Box(Modifier.fillMaxWidth().padding(48.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 3.dp) } }
                        problem != null -> item(key = "problem") {
                            Column(Modifier.fillMaxWidth().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(problem, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                TextButton(onClick = onRetry) { Text("Try again") }
                            }
                        }
                    }
                }
                if (model != null && chosen != null) TakeBar(chosen, taking, trouble) { onTake(chosen) }
                // Clear of the floating tab bar and the system's own bar under it.
                Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars))
                Spacer(Modifier.height(LocalTabBarSpace.current))
            }
        }
        // Over the pictures, clear of the status bar: back, and the same model on the website. Once the pictures are scrolled
        // away, a solid bar with the model's name (nothing runs under the status bar or the buttons).
        if (!twoPanes) {
            val density = LocalDensity.current
            // Solid as soon as the title would slide under the bar: the pictures (4:3) sit below a space as tall as the bar.
            val turnAt = with(density) { (LocalConfiguration.current.screenWidthDp.dp * 0.75f + TOP_ROW - 64.dp).roundToPx() }
            val solid by remember(turnAt) { derivedStateOf { list.firstVisibleItemIndex > 0 || list.firstVisibleItemScrollOffset > turnAt } }
            Surface(color = if (solid) MaterialTheme.colorScheme.surfaceContainer else Color.Transparent, modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.statusBars).padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (solid) IconButton(onClick = onBack) { Icon(OrcaIcons.ArrowBack, contentDescription = "Back") }
                    else RoundButton(onBack) { Icon(OrcaIcons.ArrowBack, contentDescription = "Back") }
                    if (solid) Text(
                        shown?.title ?: "", style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                    ) else Spacer(Modifier.weight(1f))
                    if (solid) IconButton(onClick = toWebsite) { Icon(OrcaIcons.OpenInNew, contentDescription = "On the website") }
                    else RoundButton(toWebsite) { Icon(OrcaIcons.OpenInNew, contentDescription = "On the website") }
                }
            }
        }
    }
    viewing?.let { start ->
        PictureViewer(urls, start, attention, savePicture) { viewing = null }
    }
    // A comment's pictures aren't the model's: nothing of them is told to For you.
    commentPictures?.let { (pictures, start) ->
        PictureViewer(pictures, start, null, savePicture) { commentPictures = null }
    }
}

/** Saves a picture (its address) to the phone's Gallery; [done] gets what to say ("Saved to Gallery"). */
fun interface SavePicture {
    fun save(url: String, done: (String) -> Unit)
}

@Composable
private fun RoundButton(onClick: () -> Unit, content: @Composable () -> Unit) {
    Surface(shape = CircleShape, color = Color.Black.copy(alpha = 0.45f), contentColor = Color.White) {
        IconButton(onClick = onClick) { content() }
    }
}

/**
 * The model's pictures to swipe through: cut to fill the 4:3 box at the top of the page, or ([fit]) beside the details, each
 * whole on black.
 */
@Composable
private fun Pictures(
    urls: List<String>, pager: PagerState, attention: PageAttention?, still: Boolean, fit: Boolean, modifier: Modifier, onOpen: (Int) -> Unit,
) {
    val width = LocalConfiguration.current.screenWidthDp
    val px = with(LocalDensity.current) { width.dp.roundToPx() }
    Watch(pager.settledPage, still && !pager.isScrollInProgress, attention)
    Box(modifier.background(if (fit) Color.Black else MaterialTheme.colorScheme.surfaceContainerHighest)) {
        HorizontalPager(pager, Modifier.fillMaxSize(), key = { it }) { i ->
            val picture by rememberPicture(LocalPictures.current, urls.getOrNull(i), px)
            // An animated picture plays here too, only the one you're on.
            val on = i == pager.settledPage
            val animation = rememberAnimation(urls.getOrNull(i), px, active = on)
            Box(Modifier.fillMaxSize().clickable { onOpen(i) }) {
                picture?.let {
                    Image(
                        it.asImageBitmap(), contentDescription = "Picture ${i + 1}", contentScale = if (fit) ContentScale.Fit else ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                if (on) animation?.let { AnimatedPicture(it, crop = !fit, modifier = Modifier.fillMaxSize()) }
            }
        }
        if (urls.size > 1) Surface(
            shape = RoundedCornerShape(12.dp), color = Color.Black.copy(alpha = 0.5f), contentColor = Color.White,
            // Beside the details the pictures run to the bottom of the screen: the count stays above the system's bar.
            modifier = Modifier.align(Alignment.BottomEnd).then(if (fit) Modifier.windowInsetsPadding(WindowInsets.navigationBars) else Modifier).padding(12.dp),
        ) { Text("${pager.currentPage + 1}/${urls.size}", style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)) }
    }
}

@Composable
private fun Head(card: MwCard?, onDesigner: ((dev.skye.orcahandy.core.sources.makerworld.MwDesigner) -> Unit)? = null) {
    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 16.dp)) {
        Text(card?.title ?: "", style = MaterialTheme.typography.titleLarge)
        card?.designer?.let { d ->
            // The designer: a tap opens their models.
            Row(
                Modifier.padding(top = 10.dp).clip(RoundedCornerShape(20.dp))
                    .let { m -> if (onDesigner != null && d.uid > 0) m.clickable { onDesigner(d) } else m }.padding(end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Avatar(d.avatar, d.name, 28)
                Spacer(Modifier.width(8.dp))
                Text(d.name, style = MaterialTheme.typography.titleSmall)
            }
        }
        if (card != null) {
            val facts = buildList {
                // The likes are on the Like button just below, not here too.
                add("${count(card.downloads)} downloads")
                add("${count(card.prints)} prints")
                if (card.boosts > 0) add("${count(card.boosts)} boosts")
            }
            Text(
                facts.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 10.dp),
            )
        }
    }
}

/** Like (on MakerWorld), Save (on the phone), Share: under the designer, as on Handy. */
@Composable
private fun Actions(likes: Int, liked: Boolean, saved: Boolean, onLike: (() -> Unit)?, onSave: (() -> Unit)?, onShare: (() -> Unit)?) {
    Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        onLike?.let { f ->
            FilterChip(selected = liked, onClick = f, label = { Text(count(likes)) }, leadingIcon = { Icon(OrcaIcons.ThumbUp, contentDescription = if (liked) "Liked" else "Like", modifier = Modifier.size(18.dp)) })
        }
        onSave?.let { f ->
            FilterChip(selected = saved, onClick = f, label = { Text(if (saved) "Saved" else "Save") }, leadingIcon = { Icon(OrcaIcons.Bookmark, contentDescription = null, modifier = Modifier.size(18.dp)) })
        }
        onShare?.let { f ->
            AssistChip(onClick = f, label = { Text("Share") }, leadingIcon = { Icon(OrcaIcons.Share, contentDescription = null, modifier = Modifier.size(18.dp)) })
        }
    }
}

@Composable
private fun ProfileRow(p: MwProfile, chosen: Boolean, printerCode: String?, onClick: () -> Unit) {
    val mine = printerCode != null && p.madeFor(printerCode)
    Surface(
        onClick = onClick, shape = RoundedCornerShape(14.dp),
        color = if (chosen) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
        border = if (chosen) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
    ) {
        Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
            val px = with(LocalDensity.current) { 64.dp.roundToPx() }
            val picture by rememberPicture(LocalPictures.current, p.picture, px)
            Box(Modifier.size(64.dp).clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
                picture?.let { Image(it.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                if (mine) Text("For your ${p.printer}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                Text(p.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(facts(p, mine), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
            }
        }
    }
}

/** The picture you're on: counted as looked at, and stared at after a few seconds with nothing moving. */
@Composable
private fun Watch(page: Int, still: Boolean, attention: PageAttention?) {
    if (attention == null) return
    LaunchedEffect(page) { attention.pictures += page }
    LaunchedEffect(page, still) {
        if (!still) return@LaunchedEffect
        delay(PageAttention.STARE_MS)
        if (attention.foreground) attention.stared = true
    }
}

/**
 * The pictures full screen, to look closely: pinch or double-tap to zoom (zooming in counts as looking closely), swipe between
 * them when not zoomed in, Back or × to close.
 */
@Composable
internal fun PictureViewer(urls: List<String>, start: Int, attention: PageAttention?, save: SavePicture?, onClose: () -> Unit) {
    // A dialog is a window of its own: the picture loader is handed in by hand (without it, the spinner never ended).
    val pictures = LocalPictures.current
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        androidx.compose.runtime.CompositionLocalProvider(LocalPictures provides pictures) {
            PictureViewerContent(urls, start, attention, save, onClose)
        }
    }
}

/**
 * The full-screen viewer's insides: the pictures, × and the count, and Save, which puts the picture you're on in the
 * Gallery as it came and says so.
 * [savedNote] starts it with a note showing (the look tests).
 */
@Composable
internal fun PictureViewerContent(
    urls: List<String>, start: Int, attention: PageAttention?, save: SavePicture?, onClose: () -> Unit, savedNote: String? = null,
) {
    val pager = rememberPagerState(initialPage = start.coerceIn(0, (urls.size - 1).coerceAtLeast(0))) { urls.size.coerceAtLeast(1) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var saving by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf(savedNote) }
    // A note shows a few seconds, then goes.
    LaunchedEffect(note) { if (note != null && savedNote == null) { delay(2500); note = null } }
    Watch(pager.settledPage, !pager.isScrollInProgress, attention)
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        HorizontalPager(pager, Modifier.fillMaxSize(), key = { it }, userScrollEnabled = zoom <= 1.01f) { i ->
            Zoomable(urls.getOrNull(i), onZoom = { z -> zoom = z; if (z > 1.4f) attention?.zoomed = true })
        }
        Row(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.statusBars).padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            RoundButton(onClose) { Icon(OrcaIcons.Close, contentDescription = "Close") }
            Spacer(Modifier.weight(1f))
            if (urls.size > 1) Text("${pager.currentPage + 1}/${urls.size}", color = Color.White, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(end = 12.dp))
            if (save != null) RoundButton({
                val url = urls.getOrNull(pager.currentPage)
                if (url != null && !saving) {
                    saving = true
                    save.save(url) { said -> saving = false; note = said }
                }
            }) {
                if (saving) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = Color.White)
                else Icon(OrcaIcons.Download, contentDescription = "Save to Gallery")
            }
        }
        note?.let { said ->
            Surface(
                shape = RoundedCornerShape(20.dp), color = Color.Black.copy(alpha = 0.7f), contentColor = Color.White,
                modifier = Modifier.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.navigationBars).padding(bottom = 32.dp),
            ) { Text(said, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) }
        }
    }
}

/**
 * An animated picture (a GIF) as an animation, once [active] (the picture you're on): fetched as animated WebP, kept on disk
 * (`RemotePictures.animation`). Null for a still picture, or until it has come.
 */
@Composable
private fun rememberAnimation(url: String?, px: Int, active: Boolean): android.graphics.drawable.AnimatedImageDrawable? {
    val source = LocalPictures.current
    var drawable by remember(url) { mutableStateOf<android.graphics.drawable.AnimatedImageDrawable?>(null) }
    LaunchedEffect(url, active) {
        if (!active || drawable != null || url == null || source == null || !dev.skye.orcahandy.app.makerworld.RemotePictures.isAnimated(url)) return@LaunchedEffect
        val file = source.animation(url, px) ?: return@LaunchedEffect
        drawable = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                android.graphics.ImageDecoder.decodeDrawable(android.graphics.ImageDecoder.createSource(file)) as? android.graphics.drawable.AnimatedImageDrawable
            }.logFailure("OrcaMakerWorld", "decoding an animated picture").getOrNull()
        }
    }
    return drawable
}

/**
 * Draws [drawable] playing, cropped to fill ([crop]) or whole. Drawn in Compose (not an Android view on top), so taps,
 * zoom and paging go on as with a still picture. Runs while shown, stops when it leaves.
 */
@Composable
private fun AnimatedPicture(drawable: android.graphics.drawable.AnimatedImageDrawable, crop: Boolean, modifier: Modifier) {
    var frame by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    // Held here: a drawable keeps its callback only weakly, and a collected one would freeze the animation.
    val next = remember(drawable) {
        object : android.graphics.drawable.Drawable.Callback {
            override fun invalidateDrawable(who: android.graphics.drawable.Drawable) { frame++ }
            override fun scheduleDrawable(who: android.graphics.drawable.Drawable, what: Runnable, `when`: Long) {}
            override fun unscheduleDrawable(who: android.graphics.drawable.Drawable, what: Runnable) {}
        }
    }
    androidx.compose.runtime.DisposableEffect(drawable) {
        drawable.callback = next
        drawable.start()
        onDispose { drawable.stop(); drawable.callback = null }
    }
    androidx.compose.foundation.Canvas(modifier) {
        frame
        val w = drawable.intrinsicWidth.toFloat().coerceAtLeast(1f)
        val h = drawable.intrinsicHeight.toFloat().coerceAtLeast(1f)
        val k = if (crop) maxOf(size.width / w, size.height / h) else minOf(size.width / w, size.height / h)
        val dw = w * k
        val dh = h * k
        val left = (size.width - dw) / 2f
        val top = (size.height - dh) / 2f
        drawable.setBounds(left.toInt(), top.toInt(), (left + dw).toInt(), (top + dh).toInt())
        clipRect { drawIntoCanvas { drawable.draw(it.nativeCanvas) } }
    }
}

@Composable
private fun Zoomable(url: String?, onZoom: (Float) -> Unit) {
    val px = with(LocalDensity.current) { LocalConfiguration.current.screenWidthDp.dp.roundToPx() * 2 }
    val loaded by rememberPictureOrFail(LocalPictures.current, url, px)
    val picture = loaded.first
    val animated = rememberAnimation(url, px, active = true)
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var box by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }
    // The picture follows the finger one to one (the move is applied after the zoom, so it isn't scaled again: it went
    // twice as fast), and stops at its edges.
    fun clamp(o: Offset, s: Float): Offset {
        val maxX = box.width * (s - 1f) / 2f
        val maxY = box.height * (s - 1f) / 2f
        return Offset(o.x.coerceIn(-maxX, maxX), o.y.coerceIn(-maxY, maxY))
    }
    val state = rememberTransformableState { zoomBy, panBy, _ ->
        scale = (scale * zoomBy).coerceIn(1f, 6f)
        offset = if (scale <= 1.01f) Offset.Zero else clamp(offset + panBy, scale)
        onZoom(scale)
    }
    Box(
        Modifier.fillMaxSize()
            .onSizeChanged { box = it }
            .pointerInput(Unit) {
                detectTapGestures(onDoubleTap = {
                    scale = if (scale > 1.01f) 1f else 2.5f
                    offset = Offset.Zero
                    onZoom(scale)
                })
            }
            .transformable(state, canPan = { scale > 1.01f }),
        contentAlignment = Alignment.Center,
    ) {
        picture?.let {
            Image(
                it.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize().graphicsLayer { scaleX = scale; scaleY = scale; translationX = offset.x; translationY = offset.y },
            )
        }
        // An animated picture plays over its still frame once it has come.
        animated?.let { drawable ->
            AnimatedPicture(
                drawable, crop = false,
                modifier = Modifier.fillMaxSize().graphicsLayer { scaleX = scale; scaleY = scale; translationX = offset.x; translationY = offset.y },
            )
        }
        if (picture == null && animated == null) if (loaded.second) Text("The picture didn't load.", color = Color.White, style = MaterialTheme.typography.bodyMedium)
        else CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 3.dp, color = Color.White)
    }
}

/** "just now", "5 min ago", "3 h ago", "yesterday", "3 days ago", "2 weeks ago", then the month: "Nov 2025". Null: no time. */
fun commentWhen(iso: String?, nowMs: Long): String? {
    if (iso.isNullOrBlank()) return null
    val at = runCatching { java.time.OffsetDateTime.parse(iso).toInstant() }
        .recoverCatching { java.time.LocalDateTime.parse(iso).toInstant(java.time.ZoneOffset.UTC) }
        .getOrNull() ?: return null
    val minutes = (nowMs - at.toEpochMilli()) / 60_000
    val day = 24 * 60L
    return when {
        minutes < 1 -> "just now"
        minutes < 60 -> "$minutes min ago"
        minutes < day -> "${minutes / 60} h ago"
        minutes < 2 * day -> "yesterday"
        minutes < 7 * day -> "${minutes / day} days ago"
        minutes < 30 * day -> (minutes / (7 * day)).let { w -> if (w == 1L) "a week ago" else "$w weeks ago" }
        else -> java.time.format.DateTimeFormatter.ofPattern("MMM yyyy", java.util.Locale.ENGLISH).format(at.atZone(java.time.ZoneId.systemDefault()))
    }
}

@Composable
private fun TakeBar(chosen: MwProfile, taking: Boolean, trouble: TakeTrouble?, onTake: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 10.dp)) {
            if (trouble != null) Row(verticalAlignment = Alignment.CenterVertically) {
                Text(trouble.text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f))
                trouble.action?.let { a -> TextButton(onClick = trouble.onAction) { Text(a) } }
            }
            Button(onClick = onTake, enabled = !taking, modifier = Modifier.fillMaxWidth().height(52.dp)) {
                if (taking) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                    Spacer(Modifier.width(12.dp))
                    Text("Getting the file…")
                } else {
                    Icon(OrcaIcons.Download, contentDescription = null, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(10.dp))
                    // Its sheet opens it in the Slicer, sets up a print or keeps it ("Open in OrcaHandy" was the website's).
                    Text("Get this profile", style = MaterialTheme.typography.titleSmall)
                }
            }
        }
    }
}

/** Profiles made for your printer first, then those that suit it, then the designer's default, then the most downloaded. */
fun profileOrder(printerCode: String?): Comparator<MwProfile> = compareByDescending<MwProfile> { printerCode != null && it.madeFor(printerCode) }
    .thenByDescending { printerCode != null && it.suits(printerCode) }
    .thenByDescending { it.isDefault }
    .thenByDescending { it.downloads }

/** "P2S · 2 h 13 min · 33 g · 4 colours · ★ 4.8 (12)". */
fun facts(p: MwProfile, mine: Boolean): String = buildList {
    // Not when its title already says it ("P2S · 0.2mm layer..."): once is enough.
    if (!mine) p.printer?.takeIf { !p.title.contains(it, ignoreCase = true) }?.let { add(it) }
    p.seconds?.let { add(duration(it)) }
    p.grams?.let { add("${it.toInt()} g") }
    if (p.plates > 1) add("${p.plates} plates")
    p.colours?.takeIf { it > 1 }?.let { add("$it colours") }
    p.rating?.let { add("★ " + String.format(java.util.Locale.ROOT, "%.1f", it) + " (${p.ratings})") }
}.joinToString(" · ")

fun duration(seconds: Long): String {
    val m = ((seconds + 59) / 60).toInt()
    return if (m < 60) "$m min" else "${m / 60} h" + (if (m % 60 > 0) " ${m % 60} min" else "")
}

/** The back/website row over a model page's top, and the room left for it above the pictures. */
private val TOP_ROW = 64.dp
