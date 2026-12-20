package dev.skye.orcahandy.app.makerworld

import dev.skye.orcahandy.core.sources.makerworld.MwCard
import dev.skye.orcahandy.core.stats.PrintRecord
import dev.skye.orcahandy.core.stats.PrintResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * Your own MakerWorld lists: liked, downloaded and your own models from your account (through the signed-in page, only
 * when you open them), and printed from your Bambu print history the app already reads.
 */
class MineStore(private val scope: CoroutineScope) {
    @Volatile var account: MakerWorldAccount? = null

    data class MineList(val cards: List<MwCard>? = null, val loading: Boolean = false, val end: Boolean = false, val failed: Boolean = false)

    private val _lists = MutableStateFlow<Map<MakerWorldAccount.Mine, MineList>>(emptyMap())
    val lists: StateFlow<Map<MakerWorldAccount.Mine, MineList>> = _lists

    /** Printed, newest first: each MakerWorld model once, from the print history. */
    private val _printed = MutableStateFlow<List<MwCard>>(emptyList())
    val printed: StateFlow<List<MwCard>> = _printed

    private var fromHistory: List<MwCard> = emptyList()
    private var fromReminders: List<MwCard> = emptyList()

    /**
     * A page of your Liked or Downloaded list just arrived (fetched for Mine): each model in it, For you learns once.
     * Never PUBLISHED (your own models).
     */
    @Volatile var onMinePage: ((MakerWorldAccount.Mine, List<MwCard>) -> Unit)? = null

    /** MakerWorld's rate-your-print reminders: the models you printed, with their title and picture. */
    fun printReminders(items: List<MakerWorldAccount.NoticeItem>) {
        fromReminders = items.mapNotNull { n ->
            val id = n.designId ?: return@mapNotNull null
            MwCard(
                id = id, title = n.about ?: "Printed model", picture = n.picture, portrait = false, designer = null,
                likes = 0, downloads = 0, prints = 0, collections = 0, boosts = 0, nsfw = false, printable = true,
                staffPick = false, tags = emptyList(), licence = null,
            )
        }
        _printed.value = (fromHistory + fromReminders).distinctBy { it.id }
    }

    fun printHistory(records: List<PrintRecord>) {
        fromHistory = records.filter { it.makerWorldId != null && it.result == PrintResult.FINISHED }
            .sortedByDescending { it.startedAtEpochMs }
            .distinctBy { it.makerWorldId }
            .map { r ->
                MwCard(
                    id = r.makerWorldId!!, title = r.jobName, picture = r.coverUrl, portrait = false, designer = null,
                    likes = 0, downloads = 0, prints = 0, collections = 0, boosts = 0, nsfw = false, printable = true,
                    staffPick = false, tags = emptyList(), licence = null,
                )
            }
        _printed.value = (fromHistory + fromReminders).distinctBy { it.id }
    }

    /** The first page of a list (opening Mine), or the next one (scrolling); [fresh] reads it anew. */
    fun more(list: MakerWorldAccount.Mine, fresh: Boolean = false) {
        val a = account ?: return
        val now = if (fresh) MineList() else _lists.value[list] ?: MineList()
        if (now.loading || (now.end && !fresh)) return
        _lists.value = _lists.value + (list to now.copy(loading = true, failed = false))
        scope.launch {
            val have = now.cards.orEmpty()
            val page = runCatching { a.mine(list, have.size) }.getOrNull()
            val next = if (page == null) now.copy(loading = false, failed = true, cards = now.cards ?: emptyList())
            else {
                val ids = have.mapTo(HashSet()) { it.id }
                val add = page.cards.filter { it.id !in ids }
                if (add.isNotEmpty() && list != MakerWorldAccount.Mine.PUBLISHED) onMinePage?.invoke(list, add)
                MineList(cards = have + add, loading = false, end = add.isEmpty() || page.cards.size < 20)
            }
            _lists.value = _lists.value + (list to next)
        }
    }
}
