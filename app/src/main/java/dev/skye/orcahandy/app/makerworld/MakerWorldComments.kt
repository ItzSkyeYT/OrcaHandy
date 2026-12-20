package dev.skye.orcahandy.app.makerworld

import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.core.log.logFailure
import android.content.Context
import android.net.Uri
import android.util.Log
import dev.skye.orcahandy.core.sources.makerworld.MakerWorldJson
import dev.skye.orcahandy.core.sources.makerworld.MakerWorldWrite
import dev.skye.orcahandy.core.sources.makerworld.MwComment
import dev.skye.orcahandy.core.sources.makerworld.MwCommentKind
import dev.skye.orcahandy.core.sources.makerworld.MwMyRating
import dev.skye.orcahandy.core.sources.makerworld.MwReason
import dev.skye.orcahandy.core.sources.makerworld.MwThreads
import dev.skye.orcahandy.core.sources.makerworld.MwUser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Comments you can act on: like, reply, write with up to 8 pictures, edit and delete your own, report
 * others', rate your print. Every write goes through the signed-in page as a like does ([account] through [web]), obeys the
 * pause switch and MakerWorld's 24-hour rest, and takes its turn: one every 3 seconds, 30 an hour. A write is never sent
 * twice. What's read stays signed out ([browser]); only your own ratings and your uid are read signed in, on opening a
 * model, at most every half hour.
 */
class MakerWorldComments(
    private val context: Context,
    private val browser: MakerWorldBrowser,
    private val likes: CommentLikes,
    private val scope: CoroutineScope,
) {
    @Volatile var web: MakerWorldWeb? = null
    @Volatile var account: MakerWorldAccount? = null

    /** A picture in the composer: one already on MakerWorld (being edited), or one picked from the phone. */
    data class Picture(val remote: String? = null, val local: Uri? = null)

    /** What the composer writes. */
    sealed interface Target {
        data object New : Target
        /** A reply in [top]'s thread, answering [to] (the thread itself, or one of its replies). */
        data class Reply(val top: MwComment, val to: MwComment) : Target
        data class Edit(val c: MwComment) : Target
    }

    /** What's open over the model page. */
    sealed interface Sheet {
        val designId: Long
        data class Write(override val designId: Long, val target: Target) : Sheet
        data class Report(override val designId: Long, val c: MwComment) : Sheet
        /** Stars for a print: a pending rating ([pending]) or your own rating, changed ([editing]). */
        data class Rate(override val designId: Long, val pending: MwMyRating?, val editing: MwComment?) : Sheet {
            val ratingId: Long get() = editing?.id ?: pending?.id ?: 0L
            val printed: Boolean? get() = editing?.printed ?: pending?.printed
        }
        data class Delete(override val designId: Long, val c: MwComment) : Sheet
    }

    /** What's being typed, kept while the sheet is closed and opened again for the same thing. */
    data class Draft(val text: String = "", val picked: List<MakerWorldWrite.Picked> = emptyList(), val pictures: List<Picture> = emptyList(), val stars: Int = 0)

    private val _sheet = MutableStateFlow<Sheet?>(null)
    val sheet: StateFlow<Sheet?> = _sheet
    /** What's going on with a post ("Uploading picture 2 of 3…"); null when nothing is. */
    private val _working = MutableStateFlow<String?>(null)
    val working: StateFlow<String?> = _working
    /** Why the last post, report or rating didn't go, shown in its sheet. */
    private val _problem = MutableStateFlow<String?>(null)
    val problem: StateFlow<String?> = _problem
    /** Short notes for the screen ("Reported", "MakerWorld didn't take it…"). */
    private val _notes = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val notes: SharedFlow<String> = _notes
    /** The signed-in account's uid, once known: your own comments are the ones with it. */
    private val _uid = MutableStateFlow<Long?>(null)
    val uid: StateFlow<Long?> = _uid
    /** Your ratings MakerWorld made when you printed and that still want stars, by model. */
    private val _pending = MutableStateFlow<Map<Long, MwMyRating>>(emptyMap())
    val pending: StateFlow<Map<Long, MwMyRating>> = _pending
    private val _reasons = MutableStateFlow<List<MwReason>?>(null)
    val reasons: StateFlow<List<MwReason>?> = _reasons
    private val _reasonsFailed = MutableStateFlow(false)
    val reasonsFailed: StateFlow<Boolean> = _reasonsFailed

    /** Drafts by what they're for; only touched on the main thread. */
    private val drafts = HashMap<String, Draft>()
    private var mineReadAt = 0L

    // ---- the sheets ----

    fun write(designId: Long, target: Target = Target.New) = open(Sheet.Write(designId, target))
    fun report(designId: Long, c: MwComment) { if (MakerWorldWrite.reportable(c)) { open(Sheet.Report(designId, c)); loadReasons() } }
    fun rate(designId: Long, pending: MwMyRating) = open(Sheet.Rate(designId, pending, null))
    fun askDelete(designId: Long, c: MwComment) = open(Sheet.Delete(designId, c))

    /** Your own comment or reply in the composer, your own rating in the stars sheet. */
    fun edit(designId: Long, c: MwComment) =
        open(if (c.kind == MwCommentKind.RATING) Sheet.Rate(designId, null, c) else Sheet.Write(designId, Target.Edit(c)))

    /** The sheet goes (a post on its way goes on: it's said when it's done, or why not). */
    fun close() { _sheet.value = null; _problem.value = null }

    private fun open(s: Sheet) {
        gateProblem()?.let { note(it); return }
        _problem.value = null
        _sheet.value = s
    }

    /** What's typed for [s] so far: as left, or (an edit) the comment as it is. */
    fun draftFor(s: Sheet): Draft = drafts[draftKey(s)] ?: when (s) {
        is Sheet.Write -> (s.target as? Target.Edit)?.c?.let { c -> Draft(c.original, pictures = c.pictures.map { Picture(remote = it) }) } ?: Draft()
        is Sheet.Rate -> s.editing?.let { c -> Draft(c.original, pictures = c.pictures.map { Picture(remote = it) }, stars = c.stars ?: 0) }
            ?: s.pending?.let { p -> Draft(p.words, pictures = p.pictures.map { Picture(remote = it) }) } ?: Draft()
        else -> Draft()
    }

    /** Closed without sending (or sending): what was typed stays for next time. */
    fun keepDraft(s: Sheet, d: Draft) { drafts[draftKey(s)] = d }

    /** Closed with what was typed kept. */
    fun dismiss(s: Sheet, d: Draft?) { d?.let { keepDraft(s, it) }; if (_sheet.value?.let(::draftKey) == draftKey(s)) close() }

    /**
     * The sheet for the same thing closed once it's sent: by what it's for, not the whole sheet, whose comment can have
     * changed meanwhile (a like, its replies loaded). Compared whole, a sheet opened again while the first was posting
     * stayed open with the posted text and Post on, and a second tap posted it twice.
     */
    private fun closeIfSame(s: Sheet) { if (_sheet.value?.let(::draftKey) == draftKey(s)) _sheet.value = null }

    /**
     * A new comment whose post had no answer (lost on the way back, or the page gone): whether it's there anyway, yours
     * with the same words, in a fresh read. Called failed without looking, a second Post put it there twice.
     */
    private suspend fun postedAnyway(designId: Long, words: MakerWorldWrite.Words, before: Set<String>): Boolean {
        if (account?.uid == null) return false
        browser.client.forgetComments(designId)
        if (!browser.freshComments(designId)) return false
        val found = (mineSaying(designId, words) - before).isNotEmpty()
        if (found) OrcaLog.i(TAG, "a comment with no answer was there after all: shown as posted")
        return found
    }

    /** Your top comments on [designId] in the list now that say [words]. */
    private fun mineSaying(designId: Long, words: MakerWorldWrite.Words): Set<String> {
        val me = account?.uid ?: return emptySet()
        val said = setOf(words.content.trim(), words.message.trim())
        return browser.comments.value[designId]?.comments.orEmpty()
            .filter { c -> !c.isReply && c.uid == me && (c.original.trim() in said || c.text.trim() in said) }
            .mapTo(HashSet()) { MwThreads.key(it) }
    }

    /** A write took: the model's kept comment pages forgotten, and the first reply page of the thread [c] is in (if any). */
    private fun forgetKept(designId: Long, c: MwComment?) {
        val top = c?.let { if (it.isReply) it.parentId else it.id }
        val rating = c != null && (c.kind == dev.skye.orcahandy.core.sources.makerworld.MwCommentKind.RATING ||
            c.kind == dev.skye.orcahandy.core.sources.makerworld.MwCommentKind.RATING_REPLY)
        browser.client.forgetComments(designId, threads = listOfNotNull(top.takeIf { !rating }), ratings = listOfNotNull(top.takeIf { rating }))
    }

    private fun draftKey(s: Sheet): String = when (s) {
        is Sheet.Write -> "${s.designId}:" + when (val t = s.target) {
            Target.New -> "new"
            is Target.Reply -> "reply:" + MwThreads.key(t.to)
            is Target.Edit -> "edit:" + MwThreads.key(t.c)
        }
        is Sheet.Rate -> "${s.designId}:rate:${s.ratingId}"
        is Sheet.Report -> "${s.designId}:report:" + MwThreads.key(s.c)
        is Sheet.Delete -> "${s.designId}:delete:" + MwThreads.key(s.c)
    }

    // ---- reads ----

    /** A model page opened: your uid and your ratings waiting for stars, signed in, at most every half hour. */
    fun pageOpened() {
        val a = account ?: return
        a.uid?.let { _uid.value = it }
        if (web?.writeGate() != MakerWorldWeb.WriteGate.OPEN) return
        val now = System.currentTimeMillis()
        if (now - mineReadAt < MINE_EVERY_MS) return
        mineReadAt = now
        scope.launch(Dispatchers.Main) {
            val mine = runCatching { a.myRatings() }.logFailure(TAG, "reading your ratings").getOrNull()
            if (mine != null) _pending.value = mine.filter { it.pending }.associateBy { it.designId }
            if (a.uid == null) runCatching { a.myUid() }.logFailure(TAG, "reading your MakerWorld account number")
            a.uid?.let { _uid.value = it }
        }
    }

    /** People for an @mention as typed (signed out); empty when none or unreachable. */
    suspend fun people(typed: String): List<MwUser> =
        (browser.client.users(typed.trim()) as? MwAnswer.Ok)?.value.orEmpty()

    fun loadReasons() {
        if (_reasons.value != null) return
        _reasonsFailed.value = false
        scope.launch(Dispatchers.Main) {
            when (val a = browser.client.reportReasons()) {
                is MwAnswer.Ok -> _reasons.value = a.value
                else -> _reasonsFailed.value = true
            }
        }
    }

    /** The rest of a thread's replies (signed out). */
    fun moreReplies(designId: Long, top: MwComment) {
        scope.launch(Dispatchers.Main) { if (!browser.moreReplies(designId, MwThreads.key(top))) note("The replies didn't load. Try again?") }
    }

    // ---- writes ----

    /** Comments whose like is on its way: a second tap waits for it (two that both failed left the heart on for good). */
    private val liking = HashSet<String>()

    /** Liked or not, at once on the screen; taken back if MakerWorld doesn't take it. */
    fun like(designId: Long, c: MwComment) {
        gateProblem()?.let { note(it); return }
        val key = MwThreads.key(c)
        if (!liking.add(key)) return
        val now = browser.comments.value[designId]?.comments?.let { MwThreads.find(it, key) } ?: c
        val want = !now.liked
        fun show(liked: Boolean) { browser.changeComments(designId) { MwThreads.liked(it, key, liked) }; likes.set(key, liked) }
        show(want)
        scope.launch(Dispatchers.Main) {
            try {
                val problem = send(MakerWorldWrite.like(now, want)).problem
                if (problem != null) { show(!want); note(problem) }
            } finally {
                liking.remove(key)
            }
        }
    }

    /** The composer's Post: pictures up first, then the comment, the reply or the change; shown at once when it took. */
    fun post(s: Sheet.Write, draft: Draft) {
        if (_working.value != null) return
        val text = draft.text.trim()
        if (text.isEmpty() && draft.pictures.isEmpty()) return
        keepDraft(s, draft)
        work(s) {
            val pictures = upload(draft.pictures) ?: return@work
            val words = MakerWorldWrite.words(text.take(MakerWorldWrite.MAX_CHARS), draft.picked)
            val call = when (val t = s.target) {
                Target.New -> MakerWorldWrite.comment(s.designId, words, pictures)
                is Target.Reply -> MakerWorldWrite.reply(t.top, t.to, words, pictures)
                is Target.Edit -> MakerWorldWrite.edit(t.c, words, pictures)
            }
            _working.value = if (s.target is Target.Edit) "Saving…" else "Posting…"
            // Yours with these words already there (a "Thanks!" from before): never taken for this one after a lost answer.
            val mineBefore = mineSaying(s.designId, words)
            val answer = sendNow(call)
            // No answer at all to a new comment: MakerWorld may have taken it, so a fresh read looks for it first.
            val tookAnyway = answer.problem != null && answer.status == 0 && s.target == Target.New && gateProblem() == null &&
                postedAnyway(s.designId, words, mineBefore)
            if (!tookAnyway) answer.problem?.let { failed(it); return@work }
            forgetKept(s.designId, when (val t = s.target) { Target.New -> null; is Target.Reply -> t.top; is Target.Edit -> t.c })
            drafts.remove(draftKey(s))
            closeIfSame(s)
            shown(s, words, pictures, answer.body)
        }
    }

    /** Stars for a print (and words, pictures); your own rating changed the same way. */
    fun sendRating(s: Sheet.Rate, draft: Draft) {
        if (_working.value != null || s.ratingId <= 0) return
        val stars = draft.stars.coerceIn(0, MakerWorldWrite.maxStars(s.printed))
        if (stars < 1) { _problem.value = "Pick the stars first."; return }
        keepDraft(s, draft)
        work(s) {
            val pictures = upload(draft.pictures) ?: return@work
            val words = MakerWorldWrite.words(draft.text.trim().take(MakerWorldWrite.MAX_CHARS), draft.picked)
            _working.value = "Sending…"
            val answer = sendNow(MakerWorldWrite.rate(s.ratingId, stars, words, pictures))
            answer.problem?.let { failed(it); return@work }
            forgetKept(s.designId, s.editing)
            drafts.remove(draftKey(s))
            closeIfSame(s)
            val editing = s.editing
            if (editing != null) {
                browser.changeComments(s.designId) { list ->
                    MwThreads.changed(list, MwThreads.key(editing)) { it.copy(stars = stars, text = words.message, original = words.content, pictures = pictures, edited = true) }
                }
                note("Saved.")
            } else {
                _pending.value = _pending.value - s.designId
                // Your rating is MakerWorld's to show now: the first page anew.
                note(if (browser.freshComments(s.designId)) "Thanks for rating it." else "Rated. It shows on MakerWorld; it'll be here next time.")
            }
        }
    }

    fun sendReport(s: Sheet.Report, reason: Int, words: String) {
        if (_working.value != null) return
        work(s) {
            _working.value = "Sending…"
            val answer = sendNow(MakerWorldWrite.report(s.c, reason, words.take(500)))
            answer.problem?.let { failed(it); return@work }
            closeIfSame(s)
            note("Reported. MakerWorld looks at it.")
        }
    }

    fun delete(s: Sheet.Delete) {
        val key = MwThreads.key(s.c)
        _sheet.value = null
        scope.launch(Dispatchers.Main) {
            val answer = send(MakerWorldWrite.delete(s.c))
            if (answer.problem != null) { note(answer.problem); return@launch }
            forgetKept(s.designId, s.c)
            browser.changeComments(s.designId, counted = if (s.c.isReply) 0 else -1) { MwThreads.removed(it, key) }
            note(if (s.c.isReply) "Reply deleted." else "Deleted.")
        }
    }

    // ---- how a write goes ----

    private data class Answer(val status: Int, val body: String?, val problem: String?)

    /** A write after its turn: the pause switch and the rest, then at most one every 3 seconds and 30 an hour. */
    private suspend fun send(call: MakerWorldWrite.Call): Answer {
        gateProblem()?.let { return Answer(0, null, it) }
        val w = web ?: return Answer(0, null, NOT_READY)
        val wait = w.writeSlot() ?: return Answer(0, null, TOO_MANY)
        if (wait > 0) delay(wait)
        return sendNow(call)
    }

    /** A write whose turn was already taken (a post's pictures and the post itself are one turn). */
    private suspend fun sendNow(call: MakerWorldWrite.Call): Answer {
        gateProblem()?.let { return Answer(0, null, it) }
        val a = account ?: return Answer(0, null, NOT_READY)
        val (status, body) = runCatching { a.send(call) }.logFailure(TAG, "sending a ${call.method} (${call.path.substringBefore('?').replace(Regex("\\d+"), "#")})").getOrDefault(0 to null)
        if (status !in 200..299) Log.i(TAG, "MakerWorld didn't take a ${call.method} (${call.path.substringBefore('?').replace(Regex("\\d+"), "#")}): $status")
        return Answer(status, body, if (status in 200..299) null else problemOf(status))
    }

    /** One post, rating or report at a time, its turn taken first; [_working] says how it goes and is cleared at the end. */
    private fun work(s: Sheet, block: suspend () -> Unit) {
        _problem.value = null
        _working.value = "Sending…"
        workingOn = s
        scope.launch(Dispatchers.Main) {
            try {
                gateProblem()?.let { failed(it); return@launch }
                val w = web ?: run { failed(NOT_READY); return@launch }
                val wait = w.writeSlot() ?: run { failed(TOO_MANY); return@launch }
                if (wait > 0) { _working.value = "Waiting a moment…"; delay(wait) }
                block()
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Log.w(TAG, "a comment write failed", e)
                OrcaLog.failed(TAG, "a comment write", e, OrcaLog.Level.ERROR)
                failed("Something went wrong. Try again?")
            } finally {
                _working.value = null
                workingOn = null
            }
        }
    }

    /** The sheet being sent from, while it is. */
    private var workingOn: Sheet? = null

    /** Why it didn't go: in its sheet while that's open, else as a note (it was swiped away meanwhile). */
    private fun failed(why: String) { if (workingOn != null && _sheet.value == workingOn) _problem.value = why else note(why) }

    /**
     * The composer's pictures as addresses on MakerWorld, in their order: those already there as they are, the phone's made
     * JPEGs and put up. Null (with the problem said) when one didn't go.
     */
    private suspend fun upload(pictures: List<Picture>): List<String>? {
        val phone = pictures.mapNotNull { it.local }
        if (phone.isEmpty()) return pictures.mapNotNull { it.remote }
        val ready = ArrayList<ByteArray>()
        for ((i, uri) in phone.withIndex()) {
            _working.value = if (phone.size == 1) "Getting the picture ready…" else "Getting picture ${i + 1} of ${phone.size} ready…"
            ready += withContext(Dispatchers.Default) { CommentPictures.jpeg(context, uri) } ?: run {
                failed("Couldn't read a picture. Remove it and retry.")
                return null
            }
        }
        val day = java.time.LocalDate.now(java.time.ZoneOffset.UTC).toString()
        val random = java.security.SecureRandom()
        val names = ready.map { MakerWorldWrite.fileName(day, random.nextLong()) }
        _working.value = "Uploading…"
        val slots = sendNow(MakerWorldWrite.uploadSlots(names))
        slots.problem?.let { failed(it); return null }
        val (urls, host) = slots.body?.let(MakerWorldWrite::slots)?.takeIf { it.first.size == names.size } ?: run {
            Log.i(TAG, "MakerWorld's upload addresses came in a shape not read")
            failed("Picture upload failed. Try again?")
            return null
        }
        for (i in urls.indices) {
            _working.value = if (urls.size == 1) "Uploading the picture…" else "Uploading picture ${i + 1} of ${urls.size}…"
            val ok = withContext(Dispatchers.IO) { CommentPictures.put(urls[i], names[i], ready[i]) }
            if (!ok) { failed("A picture didn't upload. Try again?"); return null }
        }
        val up = urls.map { MakerWorldWrite.pictureUrl(it, host) }
        var next = 0
        return pictures.map { p -> p.remote ?: up[next++] }
    }

    /**
     * What was posted, on the screen at once: from MakerWorld's answer when it holds it (with its writer, so it shows as
     * yours), else the first page or the thread read anew. It's said either way.
     */
    private suspend fun shown(s: Sheet.Write, words: MakerWorldWrite.Words, pictures: List<String>, body: String?) {
        val list = browser.comments.value[s.designId]?.comments.orEmpty()
        when (val t = s.target) {
            is Target.Edit -> {
                browser.changeComments(s.designId) {
                    MwThreads.changed(it, MwThreads.key(t.c)) { c -> c.copy(text = words.message, original = words.content, pictures = pictures, edited = true) }
                }
                note("Saved.")
            }
            Target.New -> {
                val made = body?.let { MakerWorldJson.posted(it, MwCommentKind.COMMENT) }?.takeIf { it.uid != null }
                if (made != null) {
                    made.uid?.let { account?.learnedUid(it); _uid.value = it }
                    browser.changeComments(s.designId, counted = 1) { MwThreads.added(it, made.copy(time = made.time ?: nowIso())) }
                    note("Posted.")
                } else note(if (browser.freshComments(s.designId)) "Posted." else "Posted. It shows on MakerWorld; it'll be here next time.")
            }
            is Target.Reply -> {
                val topKey = MwThreads.key(t.top)
                val kind = if (t.top.kind == MwCommentKind.RATING) MwCommentKind.RATING_REPLY else MwCommentKind.COMMENT_REPLY
                // Never the thread or the comment answered: an answer shaped like the thread's read would make that one
                // "your reply", and its writer you (Edit and Delete on their comments). Then the fresh read decides.
                val made = body?.let { MakerWorldJson.posted(it, kind, t.top.id) }?.takeIf { it.uid != null && it.id != t.top.id && it.id != t.to.id }
                if (made != null && MwThreads.find(list, topKey) != null) {
                    made.uid?.let { account?.learnedUid(it); _uid.value = it }
                    browser.replyAdded(s.designId, topKey, made.copy(time = made.time ?: nowIso()))
                    note("Replied.")
                } else note(if (browser.moreReplies(s.designId, topKey, fresh = true)) "Replied." else "Replied. It shows on MakerWorld; it'll be here next time.")
            }
        }
    }

    // ---- words ----

    private fun gateProblem(): String? = when (web?.writeGate()) {
        null -> NOT_READY
        MakerWorldWeb.WriteGate.PAUSED -> "MakerWorld actions are paused for now."
        MakerWorldWeb.WriteGate.RESTING -> "MakerWorld says slow down. Try tomorrow."
        MakerWorldWeb.WriteGate.OPEN -> null
    }

    private fun note(text: String) { _notes.tryEmit(text) }

    private fun nowIso(): String = java.time.Instant.now().toString()

    companion object {
        private const val TAG = "OrcaMakerWorld"
        private const val MINE_EVERY_MS = 30 * 60_000L
        private const val NOT_READY = "MakerWorld isn't ready. Try again soon."
        private const val TOO_MANY = "Too many this hour. Try later."

        /** What a refused write's status means, said plainly. */
        fun problemOf(status: Int): String = when (status) {
            0 -> "MakerWorld didn't answer. Online and signed in?"
            401, 403 -> "MakerWorld didn't take it. Signed in?"
            418, 429 -> "MakerWorld says slow down. Try tomorrow."
            else -> "MakerWorld didn't take it ($status). Try again?"
        }
    }
}
