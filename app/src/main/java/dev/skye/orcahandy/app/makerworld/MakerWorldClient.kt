package dev.skye.orcahandy.app.makerworld

import android.util.Log
import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.core.log.Redact
import dev.skye.orcahandy.core.log.logFailure
import dev.skye.orcahandy.core.sources.makerworld.MakerWorldApi
import dev.skye.orcahandy.core.sources.makerworld.MakerWorldJson
import dev.skye.orcahandy.core.sources.makerworld.MwCategory
import dev.skye.orcahandy.core.sources.makerworld.MwComment
import dev.skye.orcahandy.core.sources.makerworld.MwModel
import dev.skye.orcahandy.core.sources.makerworld.MwPage
import dev.skye.orcahandy.core.sources.makerworld.MwReason
import dev.skye.orcahandy.core.sources.makerworld.MwUser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** What came back from MakerWorld: the thing, or why not. */
sealed interface MwAnswer<out T> {
    data class Ok<T>(val value: T, val stale: Boolean = false) : MwAnswer<T>
    /** No internet, MakerWorld didn't answer, or answered something that isn't what was asked. */
    data object Offline : MwAnswer<Nothing>
    /** MakerWorld asked to slow down (403, 418, 429): nothing more is asked until [MakerWorldClient.restingUntil]. */
    data object SlowDown : MwAnswer<Nothing>
}

/**
 * MakerWorld's lists and model pages for our own screens (route B): always signed out, an honest app
 * name, one request at a time with a gap between them, answers kept on disk and used again while fresh. When MakerWorld says
 * "slow down", it rests: a minute the first time, twice as long each time after, at most half an hour; any good answer resets
 * it. It never sends anyone to the website: the screens say so in place.
 */
class MakerWorldClient(private val dir: File, private val clock: () -> Long = System::currentTimeMillis) {
    private val lock = Mutex()
    private var lastRequest = 0L
    private val memory = object : LinkedHashMap<String, Pair<Long, String>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Long, String>>?) = size > 64
    }
    @Volatile private var rest = 0L
    @Volatile var restingUntil = 0L
        private set

    init {
        // The 24-hour pause of the first version: gone.
        File(dir, "paused-until").delete()
    }

    suspend fun page(url: String, freshFor: Long = 10 * MINUTE): MwAnswer<MwPage> = get(url, freshFor) { MakerWorldJson.pageOrNull(it) }
    suspend fun model(id: Long): MwAnswer<MwModel> = get(MakerWorldApi.model(id), 30 * MINUTE) { MakerWorldJson.model(it) }
    suspend fun navs(): MwAnswer<List<dev.skye.orcahandy.core.sources.makerworld.MwNav>> =
        get(MakerWorldApi.homeNav(), 6 * 60 * MINUTE) { MakerWorldJson.navs(it).takeIf { n -> n.isNotEmpty() } }
    /** [fresh]: asked anew, not from what's kept (after posting, to see it). */
    suspend fun comments(id: Long, offset: Int, fresh: Boolean = false): MwAnswer<dev.skye.orcahandy.core.sources.makerworld.MwComments> =
        get(MakerWorldApi.comments(id, offset), if (fresh) 0 else 10 * MINUTE) { MakerWorldJson.comments(it) }

    /** A comment's replies after the reply [after] (0: from the start), signed out like the comments. */
    suspend fun commentReplies(id: Long, after: Long, fresh: Boolean = false): MwAnswer<List<MwComment>> =
        get(MakerWorldApi.commentReplies(id, after), if (fresh) 0 else 10 * MINUTE) { MakerWorldJson.commentReplies(it, id) }

    /** A print rating's replies after the reply [after]. */
    suspend fun ratingReplies(id: Long, after: Long, fresh: Boolean = false): MwAnswer<List<MwComment>> =
        get(MakerWorldApi.ratingReplies(id, after), if (fresh) 0 else 10 * MINUTE) { MakerWorldJson.ratingReplies(it, id) }

    /** People for an @mention or the search's Users tab, as typed (signed out: MakerWorld's public people search). */
    suspend fun users(keyword: String, limit: Int = 8, offset: Int = 0): MwAnswer<List<MwUser>> =
        get(MakerWorldApi.users(keyword, limit, offset), 30 * MINUTE) { MakerWorldJson.users(it) }

    /** A designer's profile (signed out: never says you follow them); [fresh]: asked anew (pulled down). */
    suspend fun designerProfile(uid: Long, fresh: Boolean = false): MwAnswer<dev.skye.orcahandy.core.sources.makerworld.MwDesignerProfile> =
        get(MakerWorldApi.designerProfile(uid), if (fresh) 0 else 10 * MINUTE) { MakerWorldJson.designerProfile(it) }

    /** A page of a designer's posts, newest first. */
    suspend fun posts(uid: Long, offset: Int, fresh: Boolean = false): MwAnswer<dev.skye.orcahandy.core.sources.makerworld.MwPosts> =
        get(MakerWorldApi.designerPosts(uid, offset), if (fresh) 0 else 10 * MINUTE) { MakerWorldJson.posts(it) }

    /** What a comment can be reported for (MakerWorld's list, kept a day). */
    suspend fun reportReasons(): MwAnswer<List<MwReason>> =
        get(MakerWorldApi.reportReasons(), DAY) { MakerWorldJson.reportReasons(it).takeIf { r -> r.isNotEmpty() } }
    suspend fun categories(): MwAnswer<List<MwCategory>> = get(MakerWorldApi.categories(), DAY) { MakerWorldJson.categories(it).takeIf { c -> c.isNotEmpty() } }

    private suspend fun <T : Any> get(url: String, freshFor: Long, read: (String) -> T?): MwAnswer<T> = withContext(Dispatchers.IO) {
        val now = clock()
        val kept = (synchronized(memory) { memory[url] } ?: fromDisk(url))?.takeUnless { keptBeforeWrite(url, it.first) }
        if (kept != null && now - kept.first < freshFor) read(kept.second)?.let { return@withContext MwAnswer.Ok(it) }
        val stale = kept?.let { read(it.second) }
        if (restingUntil > now) {
            OrcaLog.d(TAG, "GET ${Redact.path(url)} not sent: resting ${(restingUntil - now) / 1000} s more" + if (stale != null) ", kept answer shown" else "")
            return@withContext stale?.let { MwAnswer.Ok(it, stale = true) } ?: MwAnswer.SlowDown
        }
        when (val r = fetch(url)) {
            is Fetched.Text -> {
                val value = read(r.body)
                if (value == null) {
                    Log.i(TAG, "MakerWorld answered something that isn't a list or a model (${r.body.take(60).replace('\n', ' ')})")
                    OrcaLog.w(TAG, "GET ${Redact.path(url)}: answer is not a list or a model (${r.body.length} chars)")
                    return@withContext stale?.let { MwAnswer.Ok(it, stale = true) } ?: MwAnswer.Offline
                }
                rest = 0L
                remember(url, r.body)
                MwAnswer.Ok(value)
            }
            is Fetched.Refused -> {
                rest = (rest * 2).coerceIn(MINUTE, 30 * MINUTE)
                restingUntil = clock() + rest
                OrcaLog.w(TAG, "MakerWorld asked to slow down (${r.code}): resting ${rest / 1000} s")
                Log.i(TAG, "MakerWorld asked to slow down (${r.code}); resting ${rest / 1000} s")
                stale?.let { MwAnswer.Ok(it, stale = true) } ?: MwAnswer.SlowDown
            }
            Fetched.Failed -> stale?.let { MwAnswer.Ok(it, stale = true) } ?: MwAnswer.Offline
        }
    }

    private sealed interface Fetched {
        data class Text(val body: String) : Fetched
        data class Refused(val code: Int) : Fetched
        data object Failed : Fetched
    }

    private suspend fun fetch(url: String): Fetched = lock.withLock {
        val wait = lastRequest + GAP_MS - clock()
        if (wait > 0) delay(wait)
        lastRequest = clock()
        val u = runCatching { URL(url) }.logFailure(TAG, "reading the address ${Redact.path(url)}").getOrNull() ?: return@withLock Fetched.Failed
        if (u.protocol != "https" || u.host != API_HOST) {
            OrcaLog.w(TAG, "GET ${Redact.path(url)} not sent: not MakerWorld's API host")
            return@withLock Fetched.Failed
        }
        val c = runCatching { u.openConnection() as HttpURLConnection }.logFailure(TAG, "opening ${Redact.path(url)}").getOrNull() ?: return@withLock Fetched.Failed
        val asked = clock()
        try {
            c.instanceFollowRedirects = false
            c.connectTimeout = 15_000
            c.readTimeout = 20_000
            c.setRequestProperty("User-Agent", Taker.USER_AGENT)
            c.setRequestProperty("Accept", "application/json")
            val code = c.responseCode
            when {
                code == 200 -> {
                    val bytes = c.inputStream.use { input ->
                        val out = java.io.ByteArrayOutputStream()
                        val buf = ByteArray(16 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            if (out.size() > MAX_BYTES) {
                                OrcaLog.w(TAG, "GET ${Redact.path(url)}: answer over ${MAX_BYTES / 1024} KB, dropped")
                                return@withLock Fetched.Failed
                            }
                        }
                        out.toByteArray()
                    }
                    OrcaLog.i(TAG, "GET ${Redact.path(url)}: $code in ${clock() - asked} ms, ${bytes.size} bytes")
                    Fetched.Text(String(bytes, Charsets.UTF_8))
                }
                code == 403 || code == 418 || code == 429 -> {
                    OrcaLog.w(TAG, "GET ${Redact.path(url)}: $code in ${clock() - asked} ms (asked to slow down)")
                    Fetched.Refused(code)
                }
                else -> { Log.i(TAG, "MakerWorld answered $code"); OrcaLog.w(TAG, "GET ${Redact.path(url)}: $code in ${clock() - asked} ms"); Fetched.Failed }
            }
        } catch (e: Exception) {
            OrcaLog.failed(TAG, "GET ${Redact.path(url)} (${clock() - asked} ms)", e)
            Fetched.Failed
        } finally {
            c.disconnect()
        }
    }

    /**
     * After a write to a model's comments: its kept comment pages forgotten, in memory and on disk, and the first page of
     * each thread in [threads] (comment ids; later reply pages are kept by addresses not known here and age out in 10
     * min). Kept, a restart within their 10 minutes showed the list from before: a new comment missing (inviting a second
     * post), a deleted one back, an edit's old text to edit from.
     */
    fun forgetComments(designId: Long, threads: Collection<Long> = emptyList(), ratings: Collection<Long> = emptyList()) {
        val urls = threads.map { MakerWorldApi.commentReplies(it, 0) } + ratings.map { MakerWorldApi.ratingReplies(it, 0) }
        synchronized(memory) {
            urls.forEach { memory.remove(it) }
            memory.keys.removeAll { k ->
                "designId=$designId&" in k || threads.any { "/comment/$it/reply" in k } || ratings.any { "/rating/$it/reply" in k }
            }
        }
        val d = File(dir, "answers")
        runCatching { urls.forEach { File(d, name(it)).delete() } }.logFailure(TAG, "forgetting a model's kept comments")
        // Its pages on disk are read at any offset (the list's own count), so not known by name here: what was kept
        // before this write is stale instead, also after a restart.
        writtenComments(designId)
    }

    /** When each model's comments were last written to from here, kept on disk: answers kept before are stale. */
    private val commentsWritten: MutableMap<Long, Long> by lazy {
        runCatching {
            File(dir, "comments-written").takeIf { it.isFile }?.readLines()?.mapNotNull { line ->
                line.split(' ').takeIf { it.size == 2 }?.let { (id, at) -> id.toLongOrNull()?.let { i -> at.toLongOrNull()?.let { i to it } } }
            }?.toMap()
        }.getOrNull().orEmpty().toMutableMap()
    }

    private fun writtenComments(designId: Long) = synchronized(commentsWritten) {
        commentsWritten[designId] = clock()
        val keep = commentsWritten.entries.sortedByDescending { it.value }.take(200)
        // The folder too: on a fresh install it only comes with the first kept answer.
        runCatching { File(dir.apply { mkdirs() }, "comments-written").writeText(keep.joinToString("\n") { "${it.key} ${it.value}" }) }
            .logFailure(TAG, "keeping when comments were written")
    }

    /** A kept answer at [url] from before a write to that model's comments: not to be shown. */
    private fun keptBeforeWrite(url: String, at: Long): Boolean {
        val design = COMMENTS_OF.find(url)?.groupValues?.get(1)?.toLongOrNull() ?: return false
        val written = synchronized(commentsWritten) { commentsWritten[design] } ?: return false
        return at <= written
    }

    /** Forgets every kept answer (Start over: some were searches made of your interests and things). */
    fun forgetAll() {
        synchronized(memory) { memory.clear() }
        runCatching { File(dir, "answers").listFiles()?.forEach { it.delete() } }.logFailure(TAG, "clearing the kept answers")
        OrcaLog.i(TAG, "kept answers cleared")
    }

    private fun remember(url: String, body: String) {
        val now = clock()
        synchronized(memory) { memory[url] = now to body }
        runCatching {
            val d = File(dir, "answers").apply { mkdirs() }
            File(d, name(url)).writeText("$now\n$body")
            trim(d)
        }.logFailure(TAG, "keeping an answer on disk")
    }

    private fun fromDisk(url: String): Pair<Long, String>? = runCatching {
        val text = File(File(dir, "answers"), name(url)).takeIf { it.isFile }?.readText() ?: return null
        val nl = text.indexOf('\n')
        val at = text.substring(0, nl).toLong()
        if (clock() - at > WEEK) return null
        (at to text.substring(nl + 1)).also { synchronized(memory) { memory[url] = it } }
    }.logFailure(TAG, "reading a kept answer").getOrNull()

    private fun trim(d: File) {
        val files = d.listFiles() ?: return
        var total = files.sumOf { it.length() }
        if (total <= MAX_DISK) return
        for (f in files.sortedBy { it.lastModified() }) {
            if (total <= MAX_DISK * 3 / 4) break
            total -= f.length()
            f.delete()
        }
    }

    private fun name(url: String): String =
        MessageDigest.getInstance("SHA-1").digest(url.toByteArray()).joinToString("") { "%02x".format(it) }

    companion object {
        private const val TAG = "OrcaMakerWorld"
        private const val API_HOST = "api.bambulab.com"
        private const val GAP_MS = 400L
        /** A model's comments page address: its model. */
        private val COMMENTS_OF = Regex("commentandrating\\?designId=(\\d+)&")
        private const val MAX_BYTES = 4 * 1024 * 1024
        private const val MAX_DISK = 20L * 1024 * 1024
        private const val MINUTE = 60_000L
        private const val DAY = 24 * 60 * MINUTE
        private const val WEEK = 7 * DAY
    }
}
