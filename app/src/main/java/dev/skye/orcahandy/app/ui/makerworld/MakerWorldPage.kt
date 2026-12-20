package dev.skye.orcahandy.app.ui.makerworld

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.repeatOnLifecycle
import dev.skye.orcahandy.app.makerworld.LocalPictures
import dev.skye.orcahandy.app.makerworld.MakerWorldBrowser
import dev.skye.orcahandy.app.makerworld.MakerWorldWeb
import dev.skye.orcahandy.app.makerworld.MakerWorldWeb.TakeProblem
import dev.skye.orcahandy.app.makerworld.PauseSwitchReader
import dev.skye.orcahandy.app.makerworld.PictureSource
import dev.skye.orcahandy.app.makerworld.Taker
import dev.skye.orcahandy.app.ui.AppSheet
import dev.skye.orcahandy.app.ui.OrcaIcons

/**
 * The MakerWorld tab as it runs. Our own screens ([browser], route B) unless the pause switch has paused them or MakerWorld
 * pushed back; then the website ([web], kept between visits), as also for one page opened from our screens with ↗. The take
 * sheet rises when a file comes ([taker]). [onOpened]: it went into the Slicer; [onTaken]: what was taken (Files).
 */
private var matureRead = false

/** Settings › MakerWorld › "Follow my MakerWorld account" for mature models (on by default). */
fun followsAccountMature(context: android.content.Context): Boolean =
    context.getSharedPreferences("makerworld", android.content.Context.MODE_PRIVATE).getBoolean("mature_follows_account", true)

fun setFollowsAccountMature(context: android.content.Context, on: Boolean) {
    context.getSharedPreferences("makerworld", android.content.Context.MODE_PRIVATE).edit().putBoolean("mature_follows_account", on).apply()
    if (on) matureRead = false
}

/** How often the open tab reads the pause switches again: just past the reader's own 5 minutes, so each one goes. */
private const val SWITCHES_EVERY_MS = 5 * 60_000L + 5_000L

@Composable
fun MakerWorldPage(
    web: MakerWorldWeb,
    taker: Taker,
    switches: PauseSwitchReader,
    browser: MakerWorldBrowser,
    pictures: PictureSource,
    onOpened: () -> Unit,
    onTaken: () -> Unit,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val paused by switches.now.collectAsState()
    // Each time the tab opens or the app comes back to it, and every 5 minutes while it's on screen: a tab
    // left open for hours, or the app resumed straight onto it, no longer runs on an old answer. The
    // reader keeps it to once every 5 minutes.
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            while (true) {
                switches.refresh()
                kotlinx.coroutines.delay(SWITCHES_EVERY_MS)
            }
        }
    }
    LaunchedEffect(paused.pageTweaks) { web.setTweaks(paused.pageTweaks) }
    // Recommendations paused: For you is off (Trending and the rest stay), as with Settings' "Off".
    LaunchedEffect(paused.recommendations) {
        if (browser.recommendationsPaused != !paused.recommendations) {
            browser.recommendationsPaused = !paused.recommendations
            browser.forYouChanged()
        }
    }
    // Only the owner's pause switch (the gist) puts the website in place of ours; nothing MakerWorld answers does.
    val native = paused.native
    // A page of the website opened from our own screens, and where its history began: Back past it returns to ours.
    var site by rememberSaveable { mutableStateOf<String?>(null) }
    var siteStart by rememberSaveable { mutableIntStateOf(-1) }
    // A makerworld.com link from another app, taken once: a model opens on our own screens (with
    // the link's profile chosen), any other page of the site on the website here; while ours are paused, all on the website.
    val link by dev.skye.orcahandy.app.ui.OpenRequests.makerWorldLink.collectAsState()
    LaunchedEffect(link) {
        val url = link ?: return@LaunchedEffect
        dev.skye.orcahandy.app.ui.OpenRequests.makerWorldLink.value = null
        val model = dev.skye.orcahandy.core.sources.makerworld.MakerWorldLinks.modelOf(url)
        when {
            !native -> web.open(url)
            model != null -> {
                site = null
                val top = browser.stack.value.lastOrNull() as? MakerWorldBrowser.Screen.Model
                if (top?.id != model.first || top.profile != model.second) {
                    browser.open(MakerWorldBrowser.Screen.Model(model.first, null, profile = model.second))
                }
            }
            else -> open(web, url) { s, i -> site = s; siteStart = i }
        }
    }
    val taking by taker.taking.collectAsState()
    // Comments you can act on: through the same signed-in page as likes.
    val comments = androidx.compose.runtime.remember { (context.applicationContext as dev.skye.orcahandy.app.OrcaHandyApplication).container.makerWorldComments }
    // Saved syncs with your MakerWorld collections through the signed-in page.
    LaunchedEffect(web) {
        val account = browser.saved?.account ?: dev.skye.orcahandy.app.makerworld.MakerWorldAccount(web)
        browser.saved?.let { if (it.account == null) it.account = account }
        browser.mine?.let { if (it.account == null) it.account = account }
        if (browser.account == null) browser.account = account
        // Always through this page's own site (a remade screen has a new one; the saved account may still hold the old).
        if (comments.web !== web) { comments.web = web; comments.account = if (account.web === web) account else dev.skye.orcahandy.app.makerworld.MakerWorldAccount(web) }
        browser.notices?.let { if (it.account == null) it.account = account; it.count() }
        // Mature models as your MakerWorld account says, read once a run, unless you chose here.
        if (followsAccountMature(context) && !matureRead) {
            account.showsMature()?.let { shown ->
                matureRead = true
                browser.keeper?.let { k -> val s = k.settings(); if (s.showMature != shown) k.setSettings(s.copy(showMature = shown)) }
                if (browser.showMature != shown) { browser.showMature = shown; browser.forYouChanged() }
            }
        }
    }
    // Leaving the tab: For you takes a few learning steps from this visit (§6.7).
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { browser.keeper?.learn() } }

    if (!native || site != null) {
        Website(web, onTaken, leave = if (native) ({ site = null }) else null, since = siteStart,
            note = paused.note.takeIf { !native && it.isNotBlank() })
    } else {
        val webTaking by web.taking.collectAsState()
        val problem by web.takeProblem.collectAsState()
        // A take that failed on our page mustn't lend its model to the next file that comes (from the website, say).
        LaunchedEffect(problem) { if (problem != null) taker.asked = null }
        val stack by browser.stack.collectAsState()
        // A problem belongs to the page it happened on.
        LaunchedEffect(stack.lastOrNull()) { web.clearTakeProblem() }
        Box(Modifier.fillMaxSize()) {
            // The signed-in site, out of sight: the downloads go through it (it is what MakerWorld lets have a file).
            val generation by web.generation.collectAsState()
            key(generation) { AndroidView(factory = { context -> web.viewFor(context) }, modifier = Modifier.size(1.dp).alpha(0f)) }
            CompositionLocalProvider(LocalPictures provides pictures) {
                MakerWorldBrowse(
                    browser = browser, grids = browser::grid,
                    taking = webTaking,
                    trouble = problem?.let { p -> trouble(p, web, onSignIn = { open(web, MakerWorldWeb.HOME) { s, i -> site = s; siteStart = i } }) },
                    onTake = { model, profile -> taker.asked = model.card.id; web.takeProfile(profile.id) },
                    onWebsite = { url -> open(web, url) { s, i -> site = s; siteStart = i } },
                    onLike = { id, want, done -> web.like(id, want, done) },
                    comments = comments,
                )
            }
        }
    }

    taking?.let { t ->
        AppSheet(onDismissRequest = taker::dismiss) {
            TakeSheetContent(
                t.offer,
                onOpen = { if (taker.openInSlicer()) onOpened() },
                // Sliced in the Slicer, where it shows; its print setup opens once that's done (OrcaHandyApp, SlicerState.toPrint).
                onPrint = { if (taker.printInSlicer()) onOpened() },
                onKeep = { taker.keep() },
                problem = t.problem,
            )
        }
    }
}

private fun open(web: MakerWorldWeb, url: String, set: (String, Int) -> Unit) {
    set(url, web.historyIndex() + 1)
    web.open(url)
}

private fun trouble(p: TakeProblem, web: MakerWorldWeb, onSignIn: () -> Unit): TakeTrouble = when (p) {
    TakeProblem.SIGNED_OUT -> TakeTrouble("Sign in to MakerWorld to download.", "Sign in") { web.clearTakeProblem(); onSignIn() }
    TakeProblem.ROBOT_CHECK -> TakeTrouble("MakerWorld wants a robot check.", "Website") { web.clearTakeProblem(); onSignIn() }
    TakeProblem.TOO_MANY -> TakeTrouble("One at a time. Try again shortly.", null) {}
    TakeProblem.FAILED -> TakeTrouble("Download failed.", "OK") { web.clearTakeProblem() }
    TakeProblem.PAUSED -> TakeTrouble("MakerWorld downloads are paused.", "OK") { web.clearTakeProblem() }
}

/** The website in the tab: on its own (ours paused), or one page opened from our screens ([leave] goes back to them). */
@Composable
private fun Website(web: MakerWorldWeb, onTaken: () -> Unit, leave: (() -> Unit)?, since: Int, note: String?) {
    val site by web.state.collectAsState()
    val offline by web.offline.collectAsState()
    val generation by web.generation.collectAsState()
    val back = {
        if (leave != null && web.historyIndex() <= since) leave() else web.back()
    }
    // Back goes back in the site first; at its first page (or the one ours opened), it leaves.
    BackHandler(enabled = (site.canBack || leave != null) && !offline) { back() }
    Column(Modifier.fillMaxSize()) {
        if (note != null) Surface(color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth()) {
            Row(Modifier.windowInsetsPadding(WindowInsets.statusBars).padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(note, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
            }
        }
        MakerWorldTab(site.copy(canBack = site.canBack || leave != null), onBack = { back() }, onForward = web::forward, onTaken = onTaken) { m ->
            Box(m) {
                // A new view when the page's process died (MakerWorldWeb.onRenderProcessGone): keyed on how many there were.
                key(generation) { AndroidView(factory = { context -> web.viewFor(context) }, modifier = Modifier.fillMaxSize()) }
                if (offline) Offline(onRetry = web::retry, onTaken = onTaken)
            }
        }
    }
}

/** No internet (or MakerWorld not answering): said plainly, with what's still here. */
@Composable
private fun Offline(onRetry: () -> Unit, onTaken: () -> Unit) {
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(32.dp)) {
            Icon(OrcaIcons.MakerWorld, contentDescription = null, modifier = Modifier.size(48.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("MakerWorld needs the internet.", style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
            Text("Your downloads are in Files.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
            Button(onClick = onRetry) { Text("Try again") }
            TextButton(onClick = onTaken) { Text("Open Files") }
        }
    }
}
