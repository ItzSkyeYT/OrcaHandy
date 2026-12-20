package dev.skye.orcahandy.app.ui.makerworld

import dev.skye.orcahandy.core.sources.makerworld.MwRich
import androidx.compose.material3.SecondaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.runtime.produceState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.size
import dev.skye.orcahandy.app.ui.LocalTabBarSpace
import dev.skye.orcahandy.app.makerworld.MwAnswer
import dev.skye.orcahandy.core.sources.makerworld.MwUser
import dev.skye.orcahandy.core.log.logFailure
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.add
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import dev.skye.orcahandy.app.makerworld.MakerWorldBrowser
import dev.skye.orcahandy.app.makerworld.MakerWorldBrowser.Screen
import dev.skye.orcahandy.app.makerworld.MwProblem
import dev.skye.orcahandy.app.makerworld.PageAttention
import dev.skye.orcahandy.app.makerworld.MwCollection
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import dev.skye.orcahandy.app.makerworld.MakerWorldAccount
import dev.skye.orcahandy.app.makerworld.LocalPictures
import dev.skye.orcahandy.app.makerworld.rememberPicture
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material3.Surface
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalContext
import dev.skye.orcahandy.app.ui.AppSheet
import dev.skye.orcahandy.app.ui.LocalTabRailSpace
import dev.skye.orcahandy.app.ui.OrcaIcons
import dev.skye.orcahandy.core.sources.makerworld.BambuPrinterCodes
import dev.skye.orcahandy.core.sources.makerworld.MakerWorldApi
import dev.skye.orcahandy.core.sources.makerworld.MwCard
import dev.skye.orcahandy.core.sources.makerworld.MwProfile
import dev.skye.orcahandy.core.sources.makerworld.MwModel
import dev.skye.orcahandy.core.taste.Surface
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import kotlinx.coroutines.launch

/**
 * Our own MakerWorld screens (route B): home with its tabs, search, a model. Back goes back through them, then leaves the tab.
 * [onWebsite]: an address on MakerWorld's website, shown inside the tab.
 */
@Composable
fun MakerWorldBrowse(
    browser: MakerWorldBrowser,
    grids: (String) -> LazyStaggeredGridState,
    taking: Boolean,
    trouble: TakeTrouble?,
    onTake: (MwModel, MwProfile) -> Unit,
    onWebsite: (String) -> Unit,
    /** Likes ([Boolean]: like or unlike) on MakerWorld through the signed-in page; the state after, or null. */
    onLike: ((Long, Boolean, (Boolean?) -> Unit) -> Unit)? = null,
    /** Liking, writing, replying, reporting and rating comments through the signed-in page; null: comments shown only. */
    comments: dev.skye.orcahandy.app.makerworld.MakerWorldComments? = null,
) {
    val stack by browser.stack.collectAsState()
    BackHandler(enabled = stack.size > 1) { browser.back() }
    val saving by browser.saving.collectAsState()
    saving?.let { card ->
        browser.saved?.let { store -> SaveSheet(card, store, onSaved = { any -> if (any) browser.savedNow(card) }, onClose = browser::closeSave) }
    }
    if (comments != null) {
        val context = LocalContext.current
        // What a like, a post or a report came to, said briefly (also after its sheet has gone).
        LaunchedEffect(comments) { comments.notes.collect { android.widget.Toast.makeText(context, it, android.widget.Toast.LENGTH_SHORT).show() } }
        CommentSheets(comments)
    }
    val savePicture = rememberGallerySave()
    when (val top = stack.last()) {
        Screen.Home -> Home(browser, grids)
        Screen.Saved -> SavedList(browser, grids)
        is Screen.Collection -> CollectionModels(browser, top, grids)
        is Screen.Designer -> DesignerScreen(browser, top, grids, savePicture)
        is Screen.TheirCollection -> TheirCollectionModels(browser, top, grids)
        Screen.Notices -> browser.notices?.let { n -> MakerWorldNotices(n, onBack = { browser.back() }) { id -> browser.open(Screen.Model(id, null)) } }
        is Screen.Mine -> browser.mine?.let { m ->
            val kind = when (top.list) {
                "PRINTED" -> MineKind.Printed
                "HISTORY" -> MineKind.History
                else -> MineKind.Account(MakerWorldAccount.Mine.valueOf(top.list))
            }
            MineListScreen(m, kind, grids("mine:${top.list}"), onBack = { browser.back() }, onCard = { c -> browser.open(Screen.Model(c.id, c)) }, history = browser.history)
        }
        is Screen.Search -> Search(browser, top, grids)
        is Screen.Model -> {
            val models by browser.models.collectAsState()
            val m = models[top.id]
            // What you do on the page, only while the app is on screen; told to For you once, when you leave (PageAttention).
            val latest = rememberUpdatedState(m?.model?.card ?: top.card)
            // Into your history as soon as it's known what it is (the card at once, the page's own once it comes).
            LaunchedEffect(top.id, m?.model != null) { latest.value?.let { browser.history?.add(it) } }
            val attention = remember(top) { PageAttention() }
            val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
            val activity = LocalContext.current as? android.app.Activity
            DisposableEffect(top, lifecycle) {
                val watch = androidx.lifecycle.LifecycleEventObserver { _, e ->
                    when (e) {
                        androidx.lifecycle.Lifecycle.Event.ON_STOP -> attention.pause()
                        androidx.lifecycle.Lifecycle.Event.ON_START -> attention.resume()
                        else -> Unit
                    }
                }
                lifecycle.addObserver(watch)
                // A screenshot of it: kept to look at again or show someone (Android says only that one was taken).
                val shot = if (activity != null && android.os.Build.VERSION.SDK_INT >= 34) {
                    android.app.Activity.ScreenCaptureCallback { attention.screenshot = true }.also {
                        runCatching { activity.registerScreenCaptureCallback(activity.mainExecutor, it) }
                    }
                } else null
                onDispose {
                    lifecycle.removeObserver(watch)
                    if (shot != null && activity != null && android.os.Build.VERSION.SDK_INT >= 34) runCatching { activity.unregisterScreenCaptureCallback(shot) }
                    latest.value?.let { browser.keeper?.leftPage(it, attention, top.from) }
                }
            }
            val context = LocalContext.current
            val uriHandler = androidx.compose.ui.platform.LocalUriHandler.current
            val likedMap by browser.liked.collectAsState()
            val savedList by (browser.saved?.saved ?: kotlinx.coroutines.flow.MutableStateFlow(emptyList())).collectAsState()
            val savedIds by (browser.saved?.savedIds ?: kotlinx.coroutines.flow.MutableStateFlow(emptySet())).collectAsState()
            // Read signed out, like the model; asked for when the page opened (MakerWorldBrowser.open).
            val allComments by browser.comments.collectAsState()
            // Your uid and your prints waiting for stars (signed in, at most every half hour).
            LaunchedEffect(top.id) { comments?.pageOpened() }
            val commentActions = comments?.let { cm ->
                val me by cm.uid.collectAsState()
                val pending by cm.pending.collectAsState()
                val loadingThreads by browser.threadsLoading.collectAsState()
                val endedThreads by browser.threadsEnded.collectAsState()
                CommentActions(
                    me = me,
                    onLike = { c -> cm.like(top.id, c) },
                    onReply = { thread, to -> cm.write(top.id, dev.skye.orcahandy.app.makerworld.MakerWorldComments.Target.Reply(thread, to)) },
                    onWrite = { cm.write(top.id) },
                    onEdit = { c -> cm.edit(top.id, c) },
                    onDelete = { c -> cm.askDelete(top.id, c) },
                    onReport = { c -> cm.report(top.id, c) },
                    onMoreReplies = { c -> cm.moreReplies(top.id, c) },
                    loadingThreads = loadingThreads, endedThreads = endedThreads,
                    pending = pending[top.id], onRate = { p -> cm.rate(top.id, p) },
                )
            }
            MakerWorldModelPage(
                card = top.card, model = m?.model, loading = m?.loading ?: true, problem = m?.problem?.let(::problemText),
                printerCode = browser.printerCode, taking = taking, trouble = trouble,
                startProfile = top.profile,
                onBack = { browser.back() },
                onWebsite = { profile -> onWebsite(MakerWorldApi.website(top.id, profile)) },
                onRetry = { browser.loadModel(top.id, again = true) },
                onTake = { p -> m?.model?.let { onTake(it, p) } },
                attention = attention,
                onDesigner = { d -> browser.open(Screen.Designer(d.uid, d.name, d.avatar)) },
                // A MakerWorld model's link opens here; any other, in the browser.
                onLink = { url ->
                    MwRich.modelId(url)?.let { id -> browser.open(Screen.Model(id, null)) }
                        ?: runCatching { uriHandler.openUri(url) }.logFailure("OrcaMakerWorld", "opening a description's link")
                },
                onTag = { tag -> browser.search(tag, mine = false, people = false) },
                liked = likedMap[top.id],
                onLike = onLike?.let { like ->
                    {
                        val want = likedMap[top.id] != true
                        browser.likedNow(top.id, want, latest.value)
                        like(top.id, want) { state ->
                            if (state == null) {
                                browser.likedNow(top.id, !want, null)
                                android.widget.Toast.makeText(context, "MakerWorld didn't take it. Signed in?", android.widget.Toast.LENGTH_LONG).show()
                            } else browser.likedNow(top.id, state, latest.value)
                        }
                    }
                },
                saved = top.id in savedIds || savedList.any { it.id == top.id },
                onSave = latest.value?.let { c -> { browser.askSave(c) } },
                onShare = {
                    val send = android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain")
                        .putExtra(android.content.Intent.EXTRA_TEXT, MakerWorldApi.website(top.id))
                        .putExtra(android.content.Intent.EXTRA_SUBJECT, latest.value?.title ?: "MakerWorld")
                    runCatching { context.startActivity(android.content.Intent.createChooser(send, null)) }.logFailure("OrcaMakerWorld", "sharing a model's link")
                },
                comments = allComments[top.id],
                onMoreComments = { browser.moreComments(top.id) },
                commentActions = commentActions,
                savePicture = savePicture,
            )
        }
    }
}

/**
 * Save for the full-screen pictures: the picture as it was put up, into Pictures/OrcaHandy. Android 9 asks for the storage
 * permission first (later ones need none).
 */
@Composable
private fun rememberGallerySave(): SavePicture {
    val context = LocalContext.current
    val pictures = dev.skye.orcahandy.app.makerworld.LocalPictures.current
    val scope = rememberCoroutineScope()
    var waiting by remember { mutableStateOf<Pair<String, (String) -> Unit>?>(null) }
    fun go(url: String, done: (String) -> Unit) {
        scope.launch {
            val bytes = runCatching { pictures?.original(url) }.logFailure("OrcaMakerWorld", "getting a picture to save").getOrNull()
            val said = if (bytes == null) "Couldn't get the picture. Try again?" else kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { dev.skye.orcahandy.app.makerworld.GallerySaver.save(context, bytes, url) }.fold(
                    { "Saved to Gallery" },
                    { e -> android.util.Log.i("OrcaMakerWorld", "a picture wasn't saved: ${e.javaClass.simpleName} ${e.message}"); dev.skye.orcahandy.core.log.OrcaLog.failed("OrcaMakerWorld", "saving a picture to the Gallery", e); "Couldn't save it to the Gallery." },
                )
            }
            done(said)
        }
    }
    val ask = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { granted ->
        val w = waiting
        waiting = null
        if (w != null) { if (granted) go(w.first, w.second) else w.second("Saving needs the storage permission.") }
    }
    return SavePicture { url, done ->
        if (dev.skye.orcahandy.app.makerworld.GallerySaver.needsPermission(context)) {
            waiting = url to done
            ask.launch(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else go(url, done)
    }
}

@Composable
private fun Home(browser: MakerWorldBrowser, grids: (String) -> LazyStaggeredGridState) {
    val key by browser.selected.collectAsState()
    val unread by (browser.notices?.unread ?: kotlinx.coroutines.flow.MutableStateFlow(0)).collectAsState()
    val category by browser.category.collectAsState()
    val events by browser.events.collectAsState()
    val listings by browser.listings.collectAsState()
    var picking by remember { mutableStateOf(false) }
    val tabs = browser.homeTabs(events, category)
    LaunchedEffect(Unit) { browser.loadEvents() }
    // A tab that's gone (For you switched off in Settings): the first one instead.
    LaunchedEffect(tabs) { if (tabs.none { it.key == key }) browser.pickTab(tabs.first().key) }
    var why by remember { mutableStateOf<Pair<String, List<String>>?>(null) }
    val scope = rememberCoroutineScope()
    val surface = surfaceOf(key)
    LaunchedEffect(key) { browser.ensure(key) }
    val listing = listings[key]
    // For you's fresh start: MakerWorld's categories to tap while our engine knows nothing yet.
    var freshStart by remember { mutableStateOf(false) }
    LaunchedEffect(key, browser.keeper) {
        freshStart = key == MakerWorldBrowser.FOR_YOU && browser.keeper?.needsFreshStart() == true
        if (freshStart) browser.loadCategories()
    }
    val categories by browser.categories.collectAsState()
    var picked by remember { mutableStateOf(emptySet<Int>()) }
    val header: (@Composable () -> Unit)? = if (freshStart && categories.isNotEmpty()) ({
        FreshStartCard(
            categories = categories.take(FRESH_START_CATEGORIES),
            chosen = picked,
            onToggle = { c -> picked = if (c.id in picked) picked - c.id else picked + c.id },
            onDone = {
                browser.keeper?.answerFreshStart(categories.filter { it.id in picked }.map { it.id to it.name })
                freshStart = false
                browser.refresh(key)
            },
            onSkip = {
                browser.keeper?.answerFreshStart(emptyList())
                freshStart = false
            },
            modifier = Modifier.padding(bottom = 4.dp),
        )
    }) else null
    MakerWorldFeed(
        tabs = tabs.map { it.label }, selected = tabs.indexOfFirst { it.key == key }.coerceAtLeast(0),
        cards = listing?.cards.orEmpty().map(::feedCard),
        footer = footerOf(listing) { browser.refresh(key) },
        unread = unread,
        onSearch = { browser.open(Screen.Search("", mine = false)) },
        onBell = if (browser.notices != null) ({ browser.open(Screen.Notices) }) else null,
        onTab = { i -> tabs.getOrNull(i)?.let { browser.pickTab(it.key) } },
        onMore = { browser.loadCategories(); picking = true },
        onCard = { c -> browser.open(Screen.Model(c.id, listing?.cards?.firstOrNull { it.id == c.id }, surface)) },
        onEnd = { browser.more(key) },
        grid = grids(key),
        refreshing = listing?.refreshing == true,
        onRefresh = { browser.refresh(key) },
        menu = cardMenu(browser, listing) { c ->
            if (key == MakerWorldBrowser.FOR_YOU && browser.keeper != null) { { f: FeedCard ->
                scope.launch { browser.keeper?.why(c(f), f.id in listing?.explore.orEmpty())?.let { why = f.title to it } }
            } } else null
        },
        onSeen = if (surface == Surface.OTHER) null else ({ seen -> browser.keeper?.seen(seen, surface) }),
        onSaved = if (browser.saved != null) ({ browser.open(Screen.Saved) }) else null,
        header = header,
    )
    why?.let { (title, lines) ->
        AppSheet(onDismissRequest = { why = null }) {
            Column(Modifier.padding(start = 24.dp, end = 24.dp, bottom = 24.dp)) {
                Text("Why this?", style = MaterialTheme.typography.titleLarge)
                Text(title, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp, bottom = 12.dp))
                lines.ifEmpty { listOf("It's popular.") }.forEach { line ->
                    Text("• $line", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(vertical = 4.dp))
                }
                Text(
                    "Worked out on this phone. Nothing is sent.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 12.dp),
                )
            }
        }
    }
    if (picking) {
        val categories by browser.categories.collectAsState()
        AppSheet(onDismissRequest = { picking = false }) {
            Column {
                Text("Categories", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(start = 24.dp, bottom = 8.dp))
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 520.dp)) {
                    items(categories, key = { it.id }) { c ->
                        ListItem(
                            headlineContent = { Text(c.name) },
                            supportingContent = c.children.takeIf { it.isNotEmpty() }?.let { ch -> { Text(ch.take(4).joinToString(" · ") { it.name }, maxLines = 1) } },
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            modifier = Modifier.clickable { browser.pickCategory(c); picking = false }.padding(horizontal = 8.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun Search(browser: MakerWorldBrowser, screen: Screen.Search, grids: (String) -> LazyStaggeredGridState) {
    var text by rememberSaveable(screen.query) { mutableStateOf(screen.query) }
    val listings by browser.listings.collectAsState()
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val code = browser.printerCode
    val key = browser.searchKey(screen)
    val listing = if (screen.query.isBlank()) null else listings[key]
    LaunchedEffect(Unit) { if (screen.query.isBlank()) focus.requestFocus() }
    val room = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal).add(WindowInsets(left = LocalTabRailSpace.current))
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface).windowInsetsPadding(room)) {
        Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 12.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { browser.back() }) { Icon(OrcaIcons.ArrowBack, contentDescription = "Back") }
            TextField(
                value = text, onValueChange = { text = it }, singleLine = true,
                placeholder = { Text(if (screen.people) "Search users" else "Search models") },
                leadingIcon = { Icon(OrcaIcons.Search, contentDescription = null) },
                trailingIcon = if (text.isNotEmpty()) ({ IconButton(onClick = { text = "" }) { Icon(OrcaIcons.Close, contentDescription = "Clear") } }) else null,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = {
                    if (text.isNotBlank()) { browser.search(text.trim(), screen.mine); focusManager.clearFocus() }
                }),
                shape = RoundedCornerShape(24.dp),
                colors = TextFieldDefaults.colors(
                    focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh, unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                ),
                modifier = Modifier.weight(1f).focusRequester(focus),
            )
        }
        // Models or Users, as on MakerWorld's own search.
        SecondaryTabRow(selectedTabIndex = if (screen.people) 1 else 0, containerColor = Color.Transparent) {
            listOf(false to "Models", true to "Users").forEach { (people, label) ->
                Tab(
                    selected = screen.people == people,
                    onClick = { if (screen.people != people) browser.search(screen.query.ifBlank { text.trim() }, screen.mine, screen.order, people) },
                    text = { Text(label) },
                )
            }
        }
        if (screen.people) {
            if (screen.query.isNotBlank()) PeopleFound(browser, screen.query)
        } else {
        // Sorting and your printer, as on Handy's search (one row, scrolling sideways when it's narrow).
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, top = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (code != null) FilterChip(
                selected = screen.mine,
                onClick = { browser.search(screen.query.ifBlank { text.trim() }, !screen.mine) },
                label = { Text("For my ${BambuPrinterCodes.nameOf(code) ?: "printer"}") },
            )
            listOf(
                MakerWorldApi.Order.RELEVANT to "Relevant", MakerWorldApi.Order.POPULAR to "Popular",
                MakerWorldApi.Order.NEW to "New", MakerWorldApi.Order.DOWNLOADS to "Most downloaded",
            ).forEach { (o, label) ->
                FilterChip(
                    selected = screen.order == o,
                    onClick = { browser.search(screen.query.ifBlank { text.trim() }, screen.mine, o) },
                    label = { Text(label) },
                )
            }
        }
        if (listing != null || screen.query.isNotBlank()) {
            CardGrid(
                cards = listing?.cards.orEmpty().map(::feedCard),
                footer = footerOf(listing) { browser.refresh(key) },
                onCard = { c -> browser.open(Screen.Model(c.id, listing?.cards?.firstOrNull { it.id == c.id }, Surface.SEARCH)) },
                onEnd = { browser.more(key) },
                grid = grids(key),
                modifier = Modifier.fillMaxSize().padding(top = 8.dp),
                refreshing = listing?.refreshing == true,
                onRefresh = { browser.refresh(key) },
                menu = cardMenu(browser, listing) { null },
            )
        }
        }
    }
}

/** MakerWorld's people search, for the search's Users tab: tap someone for their models. */
@Composable
private fun PeopleFound(browser: MakerWorldBrowser, query: String) {
    var people by remember(query) { mutableStateOf<List<MwUser>>(emptyList()) }
    var end by remember(query) { mutableStateOf(false) }
    var problem by remember(query) { mutableStateOf<MwAnswer<List<MwUser>>?>(null) }
    // Bumped for the next page (the list's end came on screen) or Try again.
    var asks by remember(query) { mutableIntStateOf(0) }
    LaunchedEffect(query, asks) {
        if (end) return@LaunchedEffect
        when (val a = browser.client.users(query, PEOPLE_PAGE, people.size)) {
            is MwAnswer.Ok -> {
                problem = null
                val fresh = a.value.filter { u -> people.none { it.uid == u.uid } }
                people = people + fresh
                if (a.value.size < PEOPLE_PAGE || fresh.isEmpty()) end = true
            }
            else -> problem = a
        }
    }
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    val problemWords = if (problem == MwAnswer.SlowDown) "MakerWorld says slow down. Wait a minute." else "Couldn't reach MakerWorld."
    when {
        people.isEmpty() && problem != null -> Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(problemWords, style = MaterialTheme.typography.bodyMedium, color = quiet)
            TextButton(onClick = { problem = null; asks++ }) { Text("Try again") }
        }
        people.isEmpty() && end -> Text("No one found.", style = MaterialTheme.typography.bodyMedium, color = quiet, modifier = Modifier.padding(24.dp))
        people.isEmpty() -> Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 3.dp)
        }
        else -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp + LocalTabBarSpace.current)) {
            items(people, key = { it.uid }) { u ->
                ListItem(
                    headlineContent = { Text(u.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    supportingContent = {
                        val fans = u.fans?.let { if (it == 1) "1 follower" else "${count(it)} followers" }
                        Text(listOfNotNull("@${u.handle}", fans).joinToString(" · "), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    },
                    leadingContent = { Avatar(u.avatar, u.name, 40) },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    modifier = Modifier.clickable { browser.open(Screen.Designer(u.uid, u.name, u.avatar)) },
                )
            }
            // The list's end on screen: the next page, as the model lists do.
            if (!end) item(key = "more") {
                if (problem != null) {
                    Column(Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(problemWords, style = MaterialTheme.typography.bodySmall, color = quiet)
                        TextButton(onClick = { problem = null; asks++ }) { Text("Try again") }
                    }
                } else {
                    LaunchedEffect(people.size) { asks++ }
                    Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                    }
                }
            }
        }
    }
}

/** People asked for at a time (MakerWorld's best matches come first). */
private const val PEOPLE_PAGE = 20

/** Not interested and Fewer from… on every list (the engine learns from them); Why this? where [why] gives one. */
internal fun cardMenu(
    browser: MakerWorldBrowser,
    listing: MakerWorldBrowser.Listing?,
    why: ((FeedCard) -> MwCard) -> ((FeedCard) -> Unit)?,
): CardMenu? {
    if (browser.keeper == null) return null
    val card = { f: FeedCard -> listing?.cards?.firstOrNull { it.id == f.id } ?: MwCard(f.id, f.title, f.picture, f.portrait, null, f.likes, 0, 0, 0, 0, false, true, false, emptyList(), null) }
    return CardMenu(
        why = why(card),
        save = browser.saved?.let { { f: FeedCard -> browser.askSave(card(f)) } },
        isSaved = { _ -> false },
        notInterested = { f -> browser.hide(card(f)) },
        fewerFromDesigner = { f -> browser.fewerFrom(card(f)) },
    )
}

private fun surfaceOf(key: String): Surface = when (key) {
    MakerWorldBrowser.FOR_YOU -> Surface.FOR_YOU
    "feed:TRENDING" -> Surface.TRENDING
    "feed:NEW" -> Surface.NEW
    else -> Surface.OTHER
}

/**
 * Saved: your MakerWorld collections ("folders"), as cards like the Files tab's: the name and count, the first models'
 * pictures, a word under it. Grey cards while they come; what's kept on this phone only when MakerWorld couldn't be
 * reached.
 */
@Composable
private fun SavedList(browser: MakerWorldBrowser, grids: (String) -> LazyStaggeredGridState) {
    val store = browser.saved
    val collections by (store?.collections ?: kotlinx.coroutines.flow.MutableStateFlow(null)).collectAsState()
    val previews by (store?.previews ?: kotlinx.coroutines.flow.MutableStateFlow(emptyMap())).collectAsState()
    val local by (store?.saved ?: kotlinx.coroutines.flow.MutableStateFlow(emptyList())).collectAsState()
    var loading by remember { mutableStateOf(collections == null) }
    var failed by remember { mutableStateOf(false) }
    // Read anew each time Saved opens; what waits on the phone goes up first.
    LaunchedEffect(store) {
        store?.sync()
        val list = store?.loadCollections()
        failed = list == null
        loading = false
        list?.let { store.loadPreviews(it) }
    }
    val room = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal).add(WindowInsets(left = LocalTabRailSpace.current))
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface).windowInsetsPadding(room)) {
        Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 12.dp, top = 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { browser.back() }) { Icon(OrcaIcons.ArrowBack, contentDescription = "Back") }
            Text("Saved", style = MaterialTheme.typography.titleLarge)
        }
        val list = collections
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp + dev.skye.orcahandy.app.ui.LocalTabBarSpace.current),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            when {
                list != null -> {
                    item(key = "collections-title") { Text("Collections", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 4.dp, start = 4.dp)) }
                    items(list, key = { it.id }) { c ->
                        CollectionCard(c, previews[c.id]) { browser.open(Screen.Collection(c.id, c.title)) }
                    }
                }
                loading -> items(3, key = { "wait$it" }) { CollectionCard(null, null) {} }
            }
            // Yours: liked, downloaded, printed, your own models, as cards like the collections.
            browser.mine?.let { m ->
                item(key = "mine-title") { Text("Yours", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 12.dp, start = 4.dp)) }
                item(key = "mine") {
                    MineCards(m, browser.history) { kind ->
                        browser.open(Screen.Mine(when (kind) { is MineKind.Account -> kind.list.name; MineKind.Printed -> "PRINTED"; MineKind.History -> "HISTORY" }))
                    }
                }
            }
            when {
                list != null || loading -> Unit
                else -> {
                    item(key = "failed") {
                        Text(
                            if (local.isEmpty()) "Couldn't reach MakerWorld. Signed in?"
                            else "Couldn't reach MakerWorld. Signed in? Saved here for now:",
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 8.dp),
                        )
                    }
                    if (failed && local.isNotEmpty()) item(key = "local") {
                        CollectionCard(MwCollection(-1, "On this phone", local.size, false, false, null), local.take(4)) { }
                    }
                }
            }
        }
    }
}

/** A collection as a card like the Files tab's: name and count, four pictures (the last with "+N"), a word under it. */
@Composable
private fun CollectionCard(c: MwCollection?, first: List<MwCard>?, onClick: () -> Unit) {
    Surface(
        onClick = onClick, enabled = c != null,
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(OrcaIcons.Bookmark, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(10.dp))
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                    if (c != null) {
                        Text(c.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                        Spacer(Modifier.width(8.dp))
                        Text("${c.count}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                    } else Box(Modifier.width(120.dp).height(18.dp).clip(RoundedCornerShape(6.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest))
                }
                Icon(OrcaIcons.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.outline)
            }
            if (c == null || c.count > 0) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val shown = first.orEmpty().take(4)
                    val slots = if (c == null || first == null) 4 else shown.size
                    for (k in 0 until 4) {
                        Box(Modifier.weight(1f).aspectRatio(1f)) {
                            if (k < slots) {
                                val card = shown.getOrNull(k)
                                val px = with(LocalDensity.current) { 120.dp.roundToPx() }
                                val picture by rememberPicture(LocalPictures.current, card?.picture, px)
                                Box(Modifier.fillMaxSize().clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
                                    picture?.let { Image(it.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
                                }
                                val more = (c?.count ?: 0) - shown.size
                                if (card != null && k == shown.lastIndex && more > 0) {
                                    Box(Modifier.fillMaxSize().clip(RoundedCornerShape(12.dp)).background(Color.Black.copy(alpha = 0.55f)), contentAlignment = Alignment.Center) {
                                        Text("+$more", style = MaterialTheme.typography.titleMedium, color = Color.White)
                                    }
                                }
                            }
                        }
                    }
                }
            }
            if (c != null) {
                val words = listOfNotNull("Default collection".takeIf { c.isDefault }, "Private".takeIf { c.private }, "Nothing in it yet".takeIf { c.count == 0 })
                if (words.isNotEmpty()) Text(words.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** One collection's models. */
@Composable
private fun CollectionModels(browser: MakerWorldBrowser, screen: Screen.Collection, grids: (String) -> LazyStaggeredGridState) {
    val store = browser.saved
    val all by (store?.inCollection ?: kotlinx.coroutines.flow.MutableStateFlow(emptyMap())).collectAsState()
    val syncing by (store?.syncing ?: kotlinx.coroutines.flow.MutableStateFlow(false)).collectAsState()
    val cards = all[screen.id]
    val room = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal).add(WindowInsets(left = LocalTabRailSpace.current))
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface).windowInsetsPadding(room)) {
        Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 12.dp, top = 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { browser.back() }) { Icon(OrcaIcons.ArrowBack, contentDescription = "Back") }
            Text(screen.title, style = MaterialTheme.typography.titleLarge, maxLines = 1)
        }
        CardGrid(
            cards = cards.orEmpty().map(::feedCard),
            footer = when { cards == null -> FeedFooter.Loading; cards.isEmpty() -> FeedFooter.End; else -> FeedFooter.None },
            onCard = { c -> browser.open(Screen.Model(c.id, cards?.firstOrNull { it.id == c.id })) },
            onEnd = {},
            grid = grids("collection:${screen.id}"),
            modifier = Modifier.fillMaxSize(),
            menu = cardMenu(browser, MakerWorldBrowser.Listing(cards = cards.orEmpty())) { null },
            refreshing = syncing && cards != null,
            onRefresh = { store?.openCollection(screen.id) },
        )
    }
}

fun feedCard(c: MwCard) = FeedCard(
    id = c.id, title = c.title, designer = c.designer?.name ?: "", avatar = c.designer?.avatar, likes = c.likes,
    picture = c.picture, portrait = c.portrait,
)

internal fun footerOf(listing: MakerWorldBrowser.Listing?, onRetry: () -> Unit): FeedFooter = when {
    listing == null || listing.loading -> FeedFooter.Loading
    listing.problem == MwProblem.SLOW_DOWN -> FeedFooter.Problem("MakerWorld says slow down. Wait a minute.", "Try again", onRetry)
    listing.problem == MwProblem.OFFLINE -> FeedFooter.Problem(if (listing.cards.isEmpty()) "MakerWorld needs the internet." else "Couldn't load more.", "Try again", onRetry)
    listing.end -> FeedFooter.End
    else -> FeedFooter.None
}

fun problemText(p: MwProblem): String = when (p) {
    MwProblem.OFFLINE -> "Couldn't reach MakerWorld."
    MwProblem.SLOW_DOWN -> "MakerWorld says slow down. Wait a minute."
}

/** At most this many of MakerWorld's categories on For you's fresh start: the first, as the site orders them. */
private const val FRESH_START_CATEGORIES = 16
