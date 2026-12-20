package dev.skye.orcahandy.app.makerworld

import dev.skye.orcahandy.core.log.logFailure
import android.util.Log
import dev.skye.orcahandy.core.sources.makerworld.MakerWorldApi
import dev.skye.orcahandy.core.sources.makerworld.MwCard
import dev.skye.orcahandy.core.sources.makerworld.MwDesigner
import dev.skye.orcahandy.core.sources.makerworld.MwModel
import dev.skye.orcahandy.core.taste.ExplicitInterest
import dev.skye.orcahandy.core.taste.Surface
import dev.skye.orcahandy.core.taste.Taste
import dev.skye.orcahandy.core.taste.TasteCategory
import dev.skye.orcahandy.core.taste.TasteDetails
import dev.skye.orcahandy.core.taste.TasteEventKind
import dev.skye.orcahandy.core.taste.TasteFeed
import dev.skye.orcahandy.core.taste.TasteItem
import dev.skye.orcahandy.core.taste.TasteKnowledge
import dev.skye.orcahandy.core.taste.TastePrintProfile
import dev.skye.orcahandy.core.taste.TasteRequest
import dev.skye.orcahandy.core.taste.TasteSettings
import dev.skye.orcahandy.core.taste.TasteThings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.random.Random

/** A For you card: what to show, and whether it's one of the "something new" cards. */
data class ForYouCard(val card: MwCard, val exploration: Boolean)

/**
 * OrcaHandy's own "For you": the engine (core's [Taste]) on the phone, fed with MakerWorld's lists
 * through [client] (signed out), told what you open, take and turn down, and kept in `noBackupFilesDir/taste/` (never backed
 * up, never sent). Everything touching the engine runs on one thread.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TasteKeeper(private val dir: File, private val client: MakerWorldClient, private val scope: CoroutineScope) {
    private val one = Dispatchers.Default.limitedParallelism(1)
    private var taste: Taste? = null
    /** How each model in the pool looks on a card (the engine keeps only what it ranks by). */
    private val cards = HashMap<String, MwCard>()
    private var feed: TasteFeed? = null
    /** Cards shown lately (3 hours): a refresh puts them last, so it shows something new. */
    private val shownLately = LinkedHashMap<String, Long>()
    private var saving: Job? = null
    private var toppingUp: Job? = null

    /** Goes up whenever what it knows changes: the settings pages read again. */
    private val _changes = MutableStateFlow(0)
    val changes: StateFlow<Int> = _changes

    private fun t(): Taste = taste ?: load().also { taste = it }

    private fun load(): Taste {
        val state = runCatching { File(dir, STATE).takeIf { it.isFile }?.readText() }.logFailure(TAG, "reading what For you knows").getOrNull()
        runCatching { File(dir, CARDS).takeIf { it.isFile }?.readText()?.let(::readCards) }.logFailure(TAG, "reading For you's kept cards")
        return Taste.decode(state)
    }

    suspend fun <T> use(block: (Taste) -> T): T = withContext(one) { block(t()) }

    /** A change from the settings pages or an event: done on the engine's thread, kept on disk soon after. */
    fun change(block: (Taste) -> Unit) {
        scope.launch(one) {
            block(t())
            feed = null
            _changes.value++
            saveSoon()
        }
    }

    suspend fun settings(): TasteSettings = use { it.settings }

    /**
     * For you's fresh start (your MakerWorld history if there is some, else a few interests tapped the first time):
     * asked while the engine knows nothing (no event, none of your own interests) and until answered.
     */
    suspend fun needsFreshStart(): Boolean =
        !File(dir, FRESH_START).isFile && use { it.interests.isEmpty() && it.knows(now()).events == 0 }

    /** The fresh start answered: [picked] start For you (each +2 for its category, §6.4); none (Skip) just ends it. */
    fun answerFreshStart(picked: List<Pair<Int, String>>) {
        runCatching { dir.mkdirs(); File(dir, FRESH_START).writeText(picked.joinToString(",") { it.first.toString() }) }
            .logFailure(TAG, "keeping the fresh start's answer")
        if (picked.isEmpty()) return
        change { t -> picked.forEach { (id, name) -> t.pickInterest(dev.skye.orcahandy.core.taste.TasteCategory(MW + id, name), now()) } }
    }
    suspend fun knows(): TasteKnowledge = use { it.knows(now()) }

    fun setThings(things: TasteThings) = scope.launch(one) { t().things = things }

    // ---- what you did ----

    /** Last open of each model, so coming back to it within half an hour counts once (unless it's now looked at closely). */
    private val lastOpen = HashMap<Long, Pair<Long, Boolean>>()

    /** Leaving a model's page: one open, "looked closely", or nothing (see [PageAttention]). */
    fun leftPage(card: MwCard, a: PageAttention, from: Surface) {
        if (a.saysNothing()) return
        val studied = a.studied()
        val t0 = now()
        lastOpen[card.id]?.let { (at, wasStudied) -> if (t0 - at < 30 * 60_000L && (wasStudied || !studied)) return }
        lastOpen[card.id] = t0 to studied
        val dwell = a.dwellMs()
        Log.i(TAG, "left a model after ${dwell / 1000} s" + if (studied) ", looked at closely" else "")
        change { if (studied) it.studied(item(card), dwell, from, now()) else it.opened(item(card), dwell, from, now()) }
    }

    /** A MakerWorld model's print started from this phone: the strongest thing it learns from. */
    fun printed(modelId: Long, title: String) = change { t ->
        val it0 = t.item(MW + modelId) ?: cards[MW + modelId]?.let { item(it) } ?: TasteItem(id = MW + modelId, title = title)
        Log.i(TAG, "a MakerWorld model is being printed")
        t.record(TasteEventKind.PRINTED, it0, now())
    }

    /** Liked on MakerWorld (from our screens): +3, and it's out of For you (you have it). */
    fun liked(card: MwCard) = change { it.record(TasteEventKind.LIKED, item(card), now()) }

    /** Saved on the phone: +3 like a collection, and it's out of For you. */
    fun saved(card: MwCard) = change { it.record(TasteEventKind.COLLECTED, item(card), now()) }

    /** Prints in Bambu's history already counted (by record id), so each one counts once. */
    private val fromHistory = HashSet<String>()

    /**
     * Your Bambu print history (prints started anywhere: Handy, Studio, here): each finished print of a MakerWorld model counts
     * as printed, once (the Learn-from "What I print" switch decides, as for the rest).
     */
    fun printHistory(records: List<dev.skye.orcahandy.core.stats.PrintRecord>) = scope.launch(one) {
        if (fromHistory.isEmpty()) runCatching { File(dir, HISTORY).takeIf { it.isFile }?.readLines()?.let { fromHistory += it } }.logFailure(TAG, "reading the counted prints")
        val t = t()
        var any = false
        for (r in records) {
            val id = r.makerWorldId ?: continue
            if (r.result != dev.skye.orcahandy.core.stats.PrintResult.FINISHED || r.id in fromHistory) continue
            fromHistory += r.id
            val item = t.item(MW + id) ?: cards[MW + id]?.let { item(it) } ?: TasteItem(id = MW + id, title = r.jobName)
            // At the time it was printed, so its weight fades from then.
            t.record(TasteEventKind.PRINTED, item, r.endedAtEpochMs ?: r.startedAtEpochMs)
            any = true
        }
        if (any) {
            runCatching { dir.mkdirs(); File(dir, HISTORY).writeText(fromHistory.joinToString("\n")) }.logFailure(TAG, "keeping the counted prints")
            feed = null
            _changes.value++
            saveSoon()
        }
    }

    /** Rate-your-print reminders already counted (by notification id). */
    private val fromReminders = HashSet<String>()

    /** MakerWorld's rate-your-print reminders: each one a print of its model, at the time it came, counted once. */
    fun printReminders(items: List<MakerWorldAccount.NoticeItem>) = scope.launch(one) {
        if (fromReminders.isEmpty()) runCatching { File(dir, REMINDERS).takeIf { it.isFile }?.readLines()?.let { fromReminders += it } }.logFailure(TAG, "reading the counted reminders")
        val t = t()
        var any = false
        for (n in items) {
            val id = n.designId ?: continue
            if (!fromReminders.add(n.id)) continue
            val at = n.time?.let { runCatching { java.time.Instant.parse(it).toEpochMilli() }.getOrNull() } ?: now()
            val item = t.item(MW + id) ?: cards[MW + id]?.let { item(it) } ?: TasteItem(id = MW + id, title = n.about ?: "Printed model")
            t.record(TasteEventKind.PRINTED, item, at)
            any = true
        }
        if (any) {
            runCatching { dir.mkdirs(); File(dir, REMINDERS).writeText(fromReminders.joinToString("\n")) }.logFailure(TAG, "keeping the counted reminders")
            feed = null
            _changes.value++
            saveSoon()
        }
    }

    /** Your Liked and Downloaded lists, counted once each (by list and model id). */
    private val fromMine = HashSet<String>()

    /**
     * Your own MakerWorld Liked or Downloaded list (a page fetched for Mine): each model in it counts once, as liked or
     * downloaded (the Learn-from switches decide, as for the rest). A model the engine refused (switch off) isn't marked
     * counted, so it's learned later if the switch goes on.
     */
    fun mine(list: MakerWorldAccount.Mine, arrived: List<MwCard>) = scope.launch(one) {
        val kind = when (list) {
            MakerWorldAccount.Mine.LIKED -> TasteEventKind.LIKED
            MakerWorldAccount.Mine.DOWNLOADED -> TasteEventKind.DOWNLOADED
            else -> return@launch
        }
        if (fromMine.isEmpty()) runCatching { File(dir, MINE).takeIf { it.isFile }?.readLines()?.let { fromMine += it } }.logFailure(TAG, "reading the counted lists")
        val t = t()
        var any = false
        for (c in arrived) {
            val key = list.name + ":" + c.id
            if (key in fromMine) continue
            if (!t.record(kind, item(c), now())) continue
            fromMine += key
            any = true
        }
        if (any) {
            runCatching { dir.mkdirs(); File(dir, MINE).writeText(fromMine.joinToString("\n")) }.logFailure(TAG, "keeping the counted lists")
            feed = null
            _changes.value++
            saveSoon()
        }
    }

    /** A search you typed: its words, as a short-lived interest (with "What I search for" on). */
    fun searched(words: String) = change { it.searched(words, now()) }

    /**
     * A file from MakerWorld arrived (from our screens or the website): the model it says it is. Opened in the Slicer counts more
     * than kept in Files.
     */
    fun took(modelId: Long, title: String, intoSlicer: Boolean) = change { t ->
        val it0 = t.item(MW + modelId) ?: cards[MW + modelId]?.let { item(it) } ?: TasteItem(id = MW + modelId, title = title)
        t.record(if (intoSlicer) TasteEventKind.OPENED_IN_SLICER else TasteEventKind.DOWNLOADED, it0, now())
    }
    fun notInterested(card: MwCard) = change { it.notInterested(item(card), now()) }
    fun fewerFromDesigner(card: MwCard) = change { it.fewerFromDesigner(item(card), now()) }
    fun seen(ids: List<Pair<Long, Int>>, from: Surface) = scope.launch(one) {
        val t = t()
        for ((id, position) in ids) t.seen(MW + id, position, from, now())
        saveSoon()
    }
    /** A model's page came: its profiles and description make its score better (stage 2). */
    fun details(model: MwModel) = scope.launch(one) {
        cards[MW + model.card.id] = model.card
        if (t().addDetails(listOf(item(model)), now()) > 0) saveSoon()
    }

    suspend fun why(card: MwCard, exploration: Boolean): List<String> = use { it.why(MW + card.id, now(), exploration) }

    // ---- For you ----

    /**
     * The next page of For you; [fresh] starts it over (pulled down). Tops the pool up first when the engine asks for it
     * (at most 6 lists, one after another, only while the tab is open): the first list's models show at once, the rest come
     * in behind them. Null: MakerWorld couldn't be reached and nothing is kept.
     */
    suspend fun page(fresh: Boolean, categories: List<TasteCategory>): List<ForYouCard>? {
        val wanted = use { t -> if (fresh || feed == null || feed!!.done) t.plan(now(), Random.Default, Taste.MAKERWORLD, categories) else emptyList() }
        if (wanted.isNotEmpty()) {
            Log.i(TAG, "For you asks MakerWorld for ${wanted.size} lists")
            val first = wanted.first()
            fetch(first)
            if (wanted.size > 1 && toppingUp?.isActive != true) toppingUp = scope.launch { for (r in wanted.drop(1)) fetch(r) }
        }
        return use { t ->
            val t0 = now()
            shownLately.entries.removeAll { t0 - it.value > 3 * 60 * 60_000L }
            if (fresh || feed == null || feed!!.done) feed = t.feed(t0, Random.Default, later = shownLately.keys.toSet())
            val next = feed!!.nextPage()
            for (c in next) shownLately[c.id] = t0
            val page = next.mapNotNull { c -> cards[c.id]?.let { ForYouCard(it, c.exploration) } }
            saveSoon()
            if (page.isEmpty() && t.poolSize == 0) null else page
        }
    }

    private suspend fun fetch(r: TasteRequest) {
        val url = address(r) ?: return
        val a = client.page(url, freshFor = 60 * 60_000L)
        if (a !is MwAnswer.Ok) return
        withContext(one) {
            val category = (r as? TasteRequest.Category)?.let { TasteCategory(it.id, it.name ?: "") }
            val items = a.value.cards.map { c -> cards[MW + c.id] = c; item(c, category) }
            t().addToPool(items, r, now())
            saveSoon()
        }
    }

    private fun address(r: TasteRequest): String? = when (r) {
        is TasteRequest.Search -> MakerWorldApi.search(r.words, MakerWorldApi.Order.RELEVANT, 0, r.limit, printerCode = r.printerCode)
        is TasteRequest.Category -> r.id.removePrefix(MW).toIntOrNull()?.let { MakerWorldApi.search("", MakerWorldApi.Order.POPULAR, r.offset, r.limit, printerCode = r.printerCode, category = it) }
        is TasteRequest.Trending -> MakerWorldApi.nav("Trending", r.offset, r.limit)
        is TasteRequest.New -> MakerWorldApi.newest(r.offset, r.limit)
        is TasteRequest.StaffPicks -> MakerWorldApi.staffPicks(r.offset, r.limit)
        is TasteRequest.Related -> r.itemId.removePrefix(MW).toLongOrNull()?.let { MakerWorldApi.related(it, 0, r.limit) }
        is TasteRequest.Designer -> r.id.removePrefix(MW).toLongOrNull()?.let { MakerWorldApi.designer(it, 0, r.limit) }
    }

    // ---- settings and What it knows ----

    fun setSettings(s: TasteSettings) = change { it.settings = s }
    fun setGear(items: List<String>) = change { it.setGear(items) }
    fun setInterest(i: ExplicitInterest) = change { it.setInterest(i) }
    fun dropInterest(key: String) = change { it.dropInterest(key) }
    fun removeInterest(key: String) = change { it.removeInterest(key) }
    fun removeDesigner(id: String) = change { it.removeDesigner(id) }
    fun restore(key: String) = change { it.restore(key) }
    fun undoHide(id: String) = change { it.undoHide(id) }

    /** Start over: everything it learned, gone from the phone; the switches stay as they are. */
    fun startOver() = change { t ->
        t.startOver()
        cards.clear()
        File(dir, CARDS).delete()
        // The kept answers too: some were searches made of your interests and hardware names.
        client.forgetAll()
        // Past prints and your own lists stay counted (print-history-counted.txt, mine-counted.txt): after Start over they don't come back.
    }

    /** After a visit to the tab: a few learning steps (§6.7). */
    fun learn() = change { it.learn(now()) }

    // ---- MakerWorld's models as the engine sees them ----

    private fun item(c: MwCard, category: TasteCategory? = null) = TasteItem(
        id = MW + c.id, title = c.title, tags = c.tags,
        designerId = c.designer?.let { MW + it.uid }, designerName = c.designer?.name,
        categories = listOfNotNull(category),
        likes = c.likes, collections = c.collections, downloads = c.downloads, prints = c.prints, boosts = c.boosts,
        staffPick = c.staffPick, nsfw = c.nsfw, licence = c.licence,
    )

    private fun item(m: MwModel) = item(m.card).copy(
        categories = m.categoryIds.zip(m.categories).map { (id, name) -> TasteCategory(MW + id, name) },
        details = TasteDetails(
            profiles = m.profiles.map { p ->
                TastePrintProfile(
                    printerCode = p.printerCode, otherPrinterCodes = p.otherPrinterCodes, nozzle = p.nozzle, needAms = p.needAms,
                    colours = p.colours, filamentTypes = p.filaments.map { it.type }, seconds = p.seconds, grams = p.grams,
                    ratingTotal = (p.rating ?: 0.0) * p.ratings, ratingCount = p.ratings,
                )
            },
            summary = m.summary.take(300),
            rawFiles = m.card.printable,
        ),
    )

    // ---- on disk ----

    private fun saveSoon() {
        saving?.cancel()
        saving = scope.launch(one) {
            delay(1500)
            val t = taste ?: return@launch
            runCatching {
                dir.mkdirs()
                write(File(dir, STATE), t.encode())
                // Only the models still in the pool (or that it may still show).
                val keep = cards.filterKeys { t.item(it) != null }
                write(File(dir, CARDS), cardsJson(keep))
            }.onFailure { Log.w(TAG, "couldn't keep For you: $it") }
        }
    }

    private fun write(f: File, text: String) {
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeText(text)
        tmp.renameTo(f)
    }

    private fun cardsJson(m: Map<String, MwCard>): String = CardJson.write(m.values)

    private fun readCards(text: String) {
        for (c in CardJson.read(text)) cards[MW + c.id] = c
    }

    private fun now() = System.currentTimeMillis()

    companion object {
        private const val TAG = "OrcaTaste"
        const val MW = "makerworld:"
        private const val STATE = "state.json"
        private const val FRESH_START = "fresh-start"
        private const val CARDS = "cards.json"
        private const val HISTORY = "print-history-counted.txt"
        private const val REMINDERS = "print-reminders-counted.txt"
        private const val MINE = "mine-counted.txt"
    }
}
