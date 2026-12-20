package dev.skye.orcahandy.app.makerworld

import dev.skye.orcahandy.core.log.logFailure
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * Your MakerWorld notifications (comments, likes, boosts and makes on your models): the unread count
 * for the bell, read when the tab opens and at most every 15 minutes, and each kind's list when opened (then marked read,
 * as the site does).
 */
class NoticeStore(private val scope: CoroutineScope) {
    @Volatile var account: MakerWorldAccount? = null
    private val _unread = MutableStateFlow(0)
    val unread: StateFlow<Int> = _unread
    private val _lists = MutableStateFlow<Map<MakerWorldAccount.Notice, List<MakerWorldAccount.NoticeItem>?>>(emptyMap())
    val lists: StateFlow<Map<MakerWorldAccount.Notice, List<MakerWorldAccount.NoticeItem>?>> = _lists
    private val _failed = MutableStateFlow<Set<MakerWorldAccount.Notice>>(emptySet())
    val failed: StateFlow<Set<MakerWorldAccount.Notice>> = _failed
    private var countedAt = 0L
    private var remindersAt = 0L

    /**
     * MakerWorld's "How did it print? Rate the profile" reminders come only for profiles you printed: For you counts them as
     * prints (each once). Read quietly with the count, at most twice a day, never marked read.
     */
    @Volatile var onPrintReminders: ((List<MakerWorldAccount.NoticeItem>) -> Unit)? = null

    fun count(force: Boolean = false) {
        val a = account ?: return
        val now = System.currentTimeMillis()
        // At most every 6 hours unasked; opening the bell asks at once.
        if (!force && now - countedAt < 6 * 60 * 60_000L) return
        countedAt = now
        // Only an answer counts as counted: a failed read is tried again next time.
        scope.launch {
            a.noticeCounts()?.let { m -> _unread.value = m.values.sum() } ?: run { countedAt = 0L }
            val hear = onPrintReminders ?: return@launch
            if (now - remindersAt < 12 * 60 * 60_000L) return@launch
            val page = runCatching { a.notices(MakerWorldAccount.Notice.MODELS, 0) }.getOrNull() ?: return@launch
            remindersAt = now
            hear(page.filter { it.what == "instanceRatingRemind" && it.designId != null })
        }
    }

    fun open(kind: MakerWorldAccount.Notice) {
        val a = account ?: return
        scope.launch {
            val list = runCatching { a.notices(kind, 0) }.logFailure("OrcaMakerWorld", "reading your ${kind.title} notifications").getOrNull()
            _lists.value = _lists.value + (kind to list)
            _failed.value = if (list == null) _failed.value + kind else _failed.value - kind
            if (list != null) { runCatching { a.readNotices(kind) }.logFailure("OrcaMakerWorld", "marking ${kind.title} notifications read"); countedAt = 0L; count() }
        }
    }
}
