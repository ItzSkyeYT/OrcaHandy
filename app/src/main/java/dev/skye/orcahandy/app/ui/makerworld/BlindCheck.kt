package dev.skye.orcahandy.app.ui.makerworld

import dev.skye.orcahandy.core.log.logFailure
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.skye.orcahandy.app.OrcaHandyApplication
import dev.skye.orcahandy.app.makerworld.MakerWorldBrowser
import dev.skye.orcahandy.app.makerworld.asSource
import dev.skye.orcahandy.app.makerworld.rememberPicture
import dev.skye.orcahandy.app.ui.AppDialog
import dev.skye.orcahandy.app.ui.OrcaIcons
import dev.skye.orcahandy.core.sources.makerworld.MwCard
import org.json.JSONArray
import org.json.JSONObject

/** How many cards each side brings to the check: 20 and 20. */
private const val EACH = 20
private const val FOR_YOU = "feed:FOR_YOU"
private const val TRENDING = "feed:TRENDING"

/** One finished check: when, and how many of each side's [shown] cards were marked "would print". */
data class BlindCheckResult(val at: Long, val forYou: Int, val trending: Int, val shown: Int) {
    /** The plan's bar: For you at least twice Trending, and something marked at all. */
    val clearWin: Boolean get() = forYou > 0 && forYou >= 2 * trending
}

/** The checks done, newest first, kept on the phone only (never learned from, never sent). */
object BlindChecks {
    private const val PREFS = "makerworld-blind-checks"
    private const val KEY = "results"

    fun all(context: android.content.Context): List<BlindCheckResult> = runCatching {
        val a = JSONArray(context.getSharedPreferences(PREFS, 0).getString(KEY, "[]"))
        (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            BlindCheckResult(o.getLong("at"), o.getInt("forYou"), o.getInt("trending"), o.getInt("shown"))
        }.filter { it.forYou + it.trending > 0 }
    }.logFailure("OrcaMakerWorld", "reading the blind checks").getOrDefault(emptyList())

    fun add(context: android.content.Context, r: BlindCheckResult) {
        val next = (listOf(r) + all(context)).take(20)
        val a = JSONArray()
        next.forEach { a.put(JSONObject().put("at", it.at).put("forYou", it.forYou).put("trending", it.trending).put("shown", it.shown)) }
        context.getSharedPreferences(PREFS, 0).edit().putString(KEY, a.toString()).apply()
    }
}

/**
 * The blind check (a measure of For you): up to 20 of For you's cards and as many of
 * Trending's, none in both, in one shuffled grid without saying which is which; you tap what you would print, and only
 * then see how each side did. Nothing here teaches For you: the check stays a check.
 */
@Composable
internal fun BlindCheckPage(browser: MakerWorldBrowser, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current
    val pictures = remember { (context.applicationContext as OrcaHandyApplication).container.makerWorldPictures.asSource() }
    val listings by browser.listings.collectAsState()
    val fy = listings[FOR_YOU]
    val tr = listings[TRENDING]
    LaunchedEffect(Unit) { browser.ensure(FOR_YOU); browser.ensure(TRENDING) }
    // Enough of each, a page at a time, unless a list has nothing more.
    LaunchedEffect(fy?.cards?.size, fy?.loading, fy?.end) { if (fy != null && fy.cards.size < EACH && !fy.loading && !fy.end && fy.problem == null) browser.more(FOR_YOU) }
    LaunchedEffect(tr?.cards?.size, tr?.loading, tr?.end) { if (tr != null && tr.cards.size < EACH && !tr.loading && !tr.end && tr.problem == null) browser.more(TRENDING) }

    // The deck, fixed once both sides are in: ids with their side, shuffled; kept across turning the phone.
    var deckIds by rememberSaveable { mutableStateOf<List<Long>?>(null) }
    var deckSides by rememberSaveable { mutableStateOf<List<Boolean>?>(null) }
    var picked by rememberSaveable { mutableStateOf(listOf<Long>()) }
    var result by remember { mutableStateOf<BlindCheckResult?>(null) }
    val ready = fy != null && tr != null && (fy.cards.size >= EACH || fy.end || fy.problem != null) && (tr.cards.size >= EACH || tr.end || tr.problem != null)
    val cardsById = remember(fy?.cards, tr?.cards) { (fy?.cards.orEmpty() + tr?.cards.orEmpty()).associateBy { it.id } }
    LaunchedEffect(ready) {
        if (!ready || deckIds != null || fy == null || tr == null) return@LaunchedEffect
        val trIds = tr.cards.mapTo(HashSet()) { it.id }
        val fyIds = fy.cards.mapTo(HashSet()) { it.id }
        val mine = fy.cards.filter { it.id !in trIds }.distinctBy { it.id }
        val theirs = tr.cards.filter { it.id !in fyIds }.distinctBy { it.id }
        val n = minOf(EACH, mine.size, theirs.size)
        if (n == 0) return@LaunchedEffect
        val deck = (mine.take(n).map { it.id to true } + theirs.take(n).map { it.id to false }).shuffled()
        deckIds = deck.map { it.first }
        deckSides = deck.map { it.second }
    }
    val last = remember(result) { BlindChecks.all(context).firstOrNull() }

    @OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
    androidx.compose.material3.Scaffold(
        contentWindowInsets = dev.skye.orcahandy.app.ui.SafeContentInsets,
        topBar = {
            androidx.compose.material3.TopAppBar(
                title = { Text("Check For you", maxLines = 1) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(OrcaIcons.ArrowBack, contentDescription = "Back") } },
                windowInsets = dev.skye.orcahandy.app.ui.SafeBarInsets,
            )
        },
    ) { padding ->
    Column(Modifier.fillMaxSize().padding(padding)) {
        val ids = deckIds
        val sides = deckSides
        if (ids == null || sides == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                if (ready) {
                    Text("Not enough cards yet. Try later.", modifier = Modifier.padding(32.dp))
                } else {
                    CircularProgressIndicator()
                }
            }
            return@Column
        }
        val px = with(LocalDensity.current) { 200.dp.roundToPx() }
        LazyVerticalGrid(
            columns = GridCells.Adaptive(150.dp),
            contentPadding = PaddingValues(12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.weight(1f),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        "Tap every model you'd print. Half are For you, half Trending.",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    last?.let {
                        Text(
                            "Last check, ${java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM).format(java.util.Date(it.at))}: For you ${it.forYou} of ${it.shown}, Trending ${it.trending} of ${it.shown}.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            items(ids, key = { it }) { id ->
                val card: MwCard? = cardsById[id]
                val on = id in picked
                Column(
                    Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .border(if (on) BorderStroke(3.dp, MaterialTheme.colorScheme.primary) else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant), RoundedCornerShape(12.dp))
                        .clickable { picked = if (on) picked - id else picked + id },
                ) {
                    Box(Modifier.fillMaxWidth().aspectRatio(3f / 4f).background(MaterialTheme.colorScheme.surfaceVariant)) {
                        val picture by rememberPicture(pictures, card?.picture, px)
                        picture?.let { Image(it.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
                        if (on) {
                            Box(
                                Modifier.align(Alignment.TopEnd).padding(6.dp).size(28.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary),
                                contentAlignment = Alignment.Center,
                            ) { Icon(OrcaIcons.CheckCircle, contentDescription = "Would print", tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(20.dp)) }
                        }
                    }
                    Text(
                        card?.title ?: "", style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                    )
                }
            }
        }
        Button(
            onClick = {
                val n = sides.count { it }
                val fyPicked = ids.indices.count { sides[it] && ids[it] in picked }
                val trPicked = ids.indices.count { !sides[it] && ids[it] in picked }
                val r = BlindCheckResult(System.currentTimeMillis(), fyPicked, trPicked, n)
                // Nothing marked says nothing about either side: shown, not kept.
                if (fyPicked + trPicked > 0) BlindChecks.add(context, r)
                result = r
            },
            modifier = Modifier.fillMaxWidth().padding(16.dp),
        ) { Text(if (picked.isEmpty()) "Done: none I'd print" else "Done (${picked.size} I'd print)") }
    }
    }

    result?.let { r ->
        AppDialog(
            onDismissRequest = { result = null; onBack() },
            title = {
                Text(
                    when {
                        r.forYou + r.trending == 0 -> "Nothing marked"
                        r.clearWin -> "For you wins"
                        r.forYou > r.trending -> "For you is ahead"
                        else -> "For you needs work"
                    },
                )
            },
            text = {
                if (r.forYou + r.trending == 0) {
                    Text("Not kept. Try another day.")
                } else Text(
                    "For you ${r.forYou} of ${r.shown}, Trending ${r.trending} of ${r.shown}. " +
                        when {
                            r.clearWin -> "2 to 1 or better."
                            r.forYou > r.trending -> "Not yet 2 to 1."
                            else -> "The bar is 2 to 1."
                        },
                )
            },
            confirmButton = { TextButton(onClick = { result = null; onBack() }) { Text("OK") } },
        )
    }
}
