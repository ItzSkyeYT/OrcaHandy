package dev.skye.orcahandy.app.makerworld

import dev.skye.orcahandy.core.log.logFailure
import dev.skye.orcahandy.core.sources.makerworld.MwCard
import dev.skye.orcahandy.core.sources.makerworld.MwDesigner
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Models you saved: your default MakerWorld collection, kept on the phone too. Save and Unsave change the phone at once
 * and MakerWorld right after ([account]); what couldn't reach it (signed out, offline) waits and goes up at the next
 * [sync], which also reads the collection back.
 */
class SavedModels(private val file: File, private val scope: kotlinx.coroutines.CoroutineScope) {
    private val pendingFile = File(file.parentFile, "saved-pending.json")
    private val _saved = MutableStateFlow(runCatching { file.takeIf { it.isFile }?.readText()?.let(CardJson::read) }.getOrNull().orEmpty())
    val saved: StateFlow<List<MwCard>> = _saved
    /** Saves and unsaves not on MakerWorld yet. */
    private val pendingAdd = HashSet<Long>()
    private val pendingRemove = HashSet<Long>()

    @Volatile var account: MakerWorldAccount? = null
    private val _syncing = MutableStateFlow(false)
    val syncing: StateFlow<Boolean> = _syncing
    /** Why the last sync didn't reach MakerWorld; null when it did. */
    private val _problem = MutableStateFlow<String?>(null)
    val problem: StateFlow<String?> = _problem

    init {
        runCatching {
            pendingFile.takeIf { it.isFile }?.readText()?.let { JSONObject(it) }?.let { o ->
                o.optJSONArray("add")?.let { a -> for (i in 0 until a.length()) pendingAdd += a.optLong(i) }
                o.optJSONArray("remove")?.let { a -> for (i in 0 until a.length()) pendingRemove += a.optLong(i) }
            }
        }.logFailure("OrcaMakerWorld", "reading the saves waiting for MakerWorld")
    }

    fun isSaved(id: Long): Boolean = _saved.value.any { it.id == id }

    /** Saves or unsaves, on the phone at once and on MakerWorld right after; true when it's saved now. */
    fun toggle(card: MwCard): Boolean {
        val now = !isSaved(card.id)
        _saved.value = if (now) listOf(card) + _saved.value.filter { it.id != card.id } else _saved.value.filter { it.id != card.id }
        synchronized(this) {
            if (now) { pendingAdd += card.id; pendingRemove -= card.id } else { pendingRemove += card.id; pendingAdd -= card.id }
        }
        keep()
        scope.launch { push(card.id, now) }
        return now
    }

    private suspend fun push(id: Long, save: Boolean): Boolean {
        val a = account ?: return false
        val ok = runCatching { a.setSaved(id, save) }.logFailure("OrcaMakerWorld", "saving model $id to MakerWorld").getOrDefault(false)
        if (ok) synchronized(this) { if (save) pendingAdd -= id else pendingRemove -= id }
        _problem.value = if (ok) null else "Saved here for now. Signed in to MakerWorld?"
        keep()
        return ok
    }

    /** Sends what's waiting, then reads your default collection back: it's what Saved shows (plus what's still waiting). */
    fun sync() {
        if (_syncing.value) return
        val a = account ?: return
        _syncing.value = true
        scope.launch {
            try {
                val (adds, removes) = synchronized(this@SavedModels) { pendingAdd.toList() to pendingRemove.toList() }
                for (id in adds) push(id, true)
                for (id in removes) push(id, false)
                val cid = a.defaultCollection()
                if (cid == null) { _problem.value = "Couldn't reach MakerWorld. Showing saves on this phone."; return@launch }
                val cloud = ArrayList<MwCard>()
                var offset = 0
                while (offset < MAX) {
                    val page = a.designsIn(cid, offset) ?: break
                    cloud += page.cards
                    offset += 20
                    if (page.cards.size < 20) break
                }
                val waiting = synchronized(this@SavedModels) { pendingAdd.toSet() to pendingRemove.toSet() }
                val local = _saved.value
                _saved.value = local.filter { it.id in waiting.first && cloud.none { c -> c.id == it.id } } +
                    cloud.filter { it.id !in waiting.second }.distinctBy { it.id }
                _problem.value = null
                keep()
            } finally {
                _syncing.value = false
            }
        }
    }

    private fun keep() {
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(CardJson.write(_saved.value))
            tmp.renameTo(file)
            val (adds, removes) = synchronized(this) { pendingAdd.toList() to pendingRemove.toList() }
            pendingFile.writeText(JSONObject().put("add", JSONArray(adds)).put("remove", JSONArray(removes)).toString())
        }.logFailure("OrcaMakerWorld", "keeping your saved models")
    }

    // ---- your collections ("folders": saving asks which one) ----

    private val _collections = MutableStateFlow<List<MwCollection>?>(null)
    /** Your MakerWorld collections, the default first; null until read (or when they couldn't be). */
    val collections: StateFlow<List<MwCollection>?> = _collections
    private val _inCollection = MutableStateFlow<Map<Long, List<MwCard>>>(emptyMap())
    /** Each opened collection's models. */
    val inCollection: StateFlow<Map<Long, List<MwCard>>> = _inCollection
    /** Models known to be in some collection (from what was read or saved here): the Save chip shows "Saved". */
    private val _savedIds = MutableStateFlow<Set<Long>>(emptySet())
    val savedIds: StateFlow<Set<Long>> = _savedIds

    private val _previews = MutableStateFlow<Map<Long, List<MwCard>>>(emptyMap())
    /** Each collection's first models, for its card's pictures (as the Files tab's cards show theirs). */
    val previews: StateFlow<Map<Long, List<MwCard>>> = _previews

    /** The first few models of each collection, one after another, for the cards. */
    suspend fun loadPreviews(list: List<MwCollection>) {
        val a = account ?: return
        for (c in list) {
            if (c.count == 0) { _previews.value = _previews.value + (c.id to emptyList()); continue }
            val page = runCatching { a.designsIn(c.id, 0, 4) }.getOrNull() ?: continue
            _previews.value = _previews.value + (c.id to page.cards)
        }
    }

    /** Reads your collections (opening Saved, or the Save sheet). */
    suspend fun loadCollections(): List<MwCollection>? {
        val a = account ?: return null
        val list = runCatching { a.collections() }.getOrNull()
        if (list != null) { _collections.value = list; _problem.value = null }
        else _problem.value = "Couldn't reach MakerWorld. Signed in?"
        return list
    }

    /** One collection's models, read anew. */
    fun openCollection(id: Long) {
        val a = account ?: return
        scope.launch {
            _syncing.value = true
            try {
                val out = ArrayList<MwCard>()
                var offset = 0
                while (offset < MAX) {
                    val page = a.designsIn(id, offset) ?: break
                    out += page.cards
                    offset += 20
                    if (page.cards.size < 20) break
                }
                _inCollection.value = _inCollection.value + (id to out.distinctBy { it.id })
                _savedIds.value = _savedIds.value + out.map { it.id }
            } finally {
                _syncing.value = false
            }
        }
    }

    /** Makes a collection on MakerWorld and adds it to the list; its id, or null. */
    suspend fun createCollection(title: String): MwCollection? {
        val a = account ?: return null
        val id = runCatching { a.createCollection(title) }.getOrNull() ?: return null
        val c = MwCollection(id, title.trim().take(32), 0, isDefault = false, private = false, cover = null)
        _collections.value = (_collections.value ?: emptyList()) + c
        _previews.value = _previews.value + (id to emptyList())
        return c
    }

    /** Which collections [designId] is in now; null when MakerWorld couldn't be asked. */
    suspend fun collectionsOf(designId: Long): List<Long>? = account?.let { runCatching { it.collectionsOf(designId) }.getOrNull() }

    /**
     * Puts [card] in exactly [ids] (the Save sheet's ticks), on MakerWorld; true when it took. The phone's lists follow, and
     * newly saved models teach For you.
     */
    suspend fun setIn(card: MwCard, ids: List<Long>, before: List<Long>): Boolean {
        val a = account ?: return false
        val ok = runCatching { a.setCollections(card.id, ids) }.logFailure("OrcaMakerWorld", "setting model ${card.id}'s collections").getOrDefault(false)
        if (!ok) { _problem.value = "MakerWorld didn't take it. Signed in?"; return false }
        val added = ids - before.toSet()
        val removed = before - ids.toSet()
        _inCollection.value = _inCollection.value.mapValues { (cid, cards) ->
            when (cid) {
                in added -> listOf(card) + cards.filter { it.id != card.id }
                in removed -> cards.filter { it.id != card.id }
                else -> cards
            }
        }
        _collections.value = _collections.value?.map { c ->
            when (c.id) {
                in added -> c.copy(count = c.count + 1)
                in removed -> c.copy(count = (c.count - 1).coerceAtLeast(0))
                else -> c
            }
        }
        _savedIds.value = if (ids.isEmpty()) _savedIds.value - card.id else _savedIds.value + card.id
        // The phone's own list: what's in a collection now.
        if (ids.isNotEmpty() && !isSaved(card.id)) _saved.value = listOf(card) + _saved.value
        if (ids.isEmpty()) _saved.value = _saved.value.filter { it.id != card.id }
        keep()
        return true
    }

    fun knownSaved(id: Long): Boolean = id in _savedIds.value || isSaved(id)

    private companion object { const val MAX = 400 }
}

/** Cards as JSON on the phone (For you's pool, the saved list). */
object CardJson {
    fun write(cards: Collection<MwCard>): String {
        val a = JSONArray()
        for (c in cards) a.put(JSONObject().apply {
            put("id", c.id); put("t", c.title); put("p", c.picture ?: ""); put("pt", c.portrait)
            put("du", c.designer?.uid ?: 0L); put("dn", c.designer?.name ?: ""); put("da", c.designer?.avatar ?: "")
            put("l", c.likes); put("d", c.downloads); put("pr", c.prints); put("c", c.collections); put("b", c.boosts)
            put("n", c.nsfw); put("s", c.staffPick); put("tg", JSONArray(c.tags)); put("li", c.licence ?: "")
        })
        return a.toString()
    }

    fun read(text: String): List<MwCard> {
        val a = JSONArray(text)
        val out = ArrayList<MwCard>()
        for (i in 0 until a.length()) {
            val o = a.optJSONObject(i) ?: continue
            val id = o.optLong("id", 0L).takeIf { it > 0 } ?: continue
            val tags = o.optJSONArray("tg")?.let { t -> (0 until t.length()).map { t.optString(it) } }.orEmpty()
            out += MwCard(
                id = id, title = o.optString("t"), picture = o.optString("p").ifBlank { null }, portrait = o.optBoolean("pt"),
                designer = o.optString("dn").takeIf { it.isNotBlank() }?.let { MwDesigner(o.optLong("du"), it, o.optString("da").ifBlank { null }) },
                likes = o.optInt("l"), downloads = o.optInt("d"), prints = o.optInt("pr"), collections = o.optInt("c"), boosts = o.optInt("b"),
                nsfw = o.optBoolean("n"), printable = true, staffPick = o.optBoolean("s"), tags = tags, licence = o.optString("li").ifBlank { null },
            )
        }
        return out
    }
}
