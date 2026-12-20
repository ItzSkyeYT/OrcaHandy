package dev.skye.orcahandy.app.makerworld

import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.core.log.Redact
import dev.skye.orcahandy.core.log.logFailure
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import android.util.Log
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * MakerWorld's pictures for our own screens: asked from their picture server already shrunk to the size shown (a 2.5 MB cover
 * comes as a 15 KB WebP at card size), kept in memory and on disk. Only MakerWorld's own picture hosts.
 */
class RemotePictures(private val dir: File) {
    // A model's pictures at full width are ~6 MB each: room for a page of them and the cards behind it.
    private val memory = object : LruCache<String, Bitmap>(minOf(Runtime.getRuntime().maxMemory() / 6, 128L * 1024 * 1024).toInt().coerceAtLeast(MEMORY_BYTES)) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }
    // Eight at once: MakerWorld's picture server answers fast, the wait was the queue.
    private val loading = Semaphore(8)

    init {
        // Pictures cached before GIFs got still frames were whole animations under the same names, which a phone
        // then showed as grey cards: the old cache goes once, and the new one is marked.
        runCatching {
            val mark = File(dir, ".v2")
            if (!mark.isFile) { dir.deleteRecursively(); dir.mkdirs(); mark.writeText("2") }
        }.logFailure(TAG, "making the picture cache anew")
    }

    /** Already in memory: shown at once, without a frame of grey. */
    fun cached(url: String, width: Int): Bitmap? = memory.get(key(url, bucket(width)))

    /** The same picture at any size already in memory: shown meanwhile (a card's picture while the page's sharper one comes). */
    fun cachedAny(url: String): Bitmap? {
        for (w in WIDTHS.reversed()) memory.get(key(url, w))?.let { return it }
        return null
    }

    /**
     * An animated picture (a GIF) as an animation, for the full-screen viewer: animated WebP at
     * [width] from MakerWorld's picture server (about 12 MB at full width), kept on disk; null for a still picture or when
     * it didn't come.
     */
    suspend fun animation(url: String, width: Int): File? {
        if (!trusted(url) || !isAnimated(url)) return null
        val w = bucket(width)
        val file = File(dir, name("anim|" + key(url, w)) + ".webp")
        if (file.isFile && file.length() > 0) return file.also { it.setLastModified(System.currentTimeMillis()) }
        return withContext(Dispatchers.IO) {
            val bytes = loading.withPermit { download("$url?x-oss-process=image/resize,w_$w/format,webp", MAX_ANIMATION) } ?: return@withContext null
            runCatching {
                dir.mkdirs()
                val tmp = File(dir, file.name + ".tmp")
                tmp.writeBytes(bytes)
                tmp.renameTo(file)
                trim()
            }.logFailure(TAG, "keeping an animation on disk")
            file.takeIf { it.isFile }
        }
    }

    /**
     * The picture as its writer put it up, for saving to the Gallery: the address as given (never the picture host's
     * shrinking or WebP), so a GIF stays a GIF and a photo keeps its size. Only MakerWorld's own picture hosts; null when it
     * didn't come.
     */
    suspend fun original(url: String): ByteArray? {
        if (!trusted(url)) return null
        return withContext(Dispatchers.IO) { loading.withPermit { download(url, MAX_ORIGINAL) } }
    }

    /** Starts loading [urls] at [width] before they're shown (a model's other pictures, the next cards). */
    fun prefetch(scope: kotlinx.coroutines.CoroutineScope, urls: List<String>, width: Int) {
        for (u in urls.distinct()) if (cached(u, width) == null && trusted(u)) scope.launch(Dispatchers.IO) { runCatching { load(u, width) }.logFailure(TAG, "loading a picture ahead") }
    }

    /** Pictures on their way: whoever else asks for the same one waits for it, never a second download of it. */
    private val coming = HashMap<String, kotlinx.coroutines.Deferred<Bitmap?>>()
    private val loaderScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)

    suspend fun load(url: String, width: Int): Bitmap? {
        val w = bucket(width)
        val k = key(url, w)
        memory.get(k)?.let { return it }
        if (!trusted(url)) return null
        val job = synchronized(coming) {
            coming[k] ?: loaderScope.async { fetch(url, w, k) }.also { d ->
                coming[k] = d
                d.invokeOnCompletion { synchronized(coming) { coming.remove(k) } }
            }
        }
        return job.await()
    }

    private suspend fun fetch(url: String, w: Int, k: String): Bitmap? {
        val file = File(dir, name(k))
        // From the disk first; a file that doesn't decode (cut short) is thrown away and fetched again.
        file.takeIf { it.isFile }?.let { f ->
            val b = runCatching { f.readBytes() }.logFailure(TAG, "reading a kept picture").getOrNull()
            val bitmap = b?.let { runCatching { BitmapFactory.decodeByteArray(it, 0, it.size) }.logFailure(TAG, "decoding a kept picture").getOrNull() }
            if (bitmap != null) { f.setLastModified(System.currentTimeMillis()); memory.put(k, bitmap); return bitmap }
            f.delete()
        }
        val bytes = loading.withPermit { download(sized(url, w)) } ?: return null
        val bitmap = runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }.logFailure(TAG, "decoding a picture").getOrNull()
        if (bitmap == null) { Log.i(TAG, "a picture didn't decode (${bytes.size} bytes)"); OrcaLog.w(TAG, "a picture didn't decode (${bytes.size} bytes) from ${Redact.path(url)}"); return null }
        memory.put(k, bitmap)
        // Written whole, then put in place: a reader never sees half a file.
        runCatching {
            dir.mkdirs()
            val tmp = File(dir, name(k) + ".tmp")
            tmp.writeBytes(bytes)
            tmp.renameTo(file)
            trim()
        }.logFailure(TAG, "keeping a picture on disk")
        return bitmap
    }

    private fun download(url: String, max: Int = MAX_PICTURE): ByteArray? {
        val c = runCatching { URL(url).openConnection() as HttpURLConnection }.logFailure(TAG, "opening ${Redact.path(url)}").getOrNull() ?: return null
        return try {
            c.instanceFollowRedirects = false
            c.connectTimeout = 15_000
            c.readTimeout = 20_000
            c.setRequestProperty("User-Agent", Taker.USER_AGENT)
            val code = c.responseCode
            if (code != 200) {
                Log.i(TAG, "a picture answered $code")
                OrcaLog.w(TAG, "GET ${Redact.path(url)}: $code")
                runCatching { c.errorStream?.use { it.readBytes() } }
                c.disconnect()
                return null
            }
            c.inputStream.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > max) { Log.i(TAG, "a picture was over ${max / 1_000_000} MB: left out"); OrcaLog.w(TAG, "GET ${Redact.path(url)}: over ${max / 1_000_000} MB, left out"); c.disconnect(); return null }
                }
                out.toByteArray()
            }
        } catch (e: Exception) {
            // Only a broken connection is closed; a good one goes back to be used again (a new secure connection per
            // picture was most of the wait).
            Log.i(TAG, "a picture didn't come: ${e.javaClass.simpleName}")
            OrcaLog.failed(TAG, "GET ${Redact.path(url)}", e)
            c.disconnect()
            null
        }
    }

    private fun trim() {
        // Not the cache's own marks (".v2"): losing it would throw the whole cache away at the next start.
        val files = dir.listFiles()?.filterNot { it.name.startsWith(".") } ?: return
        var total = files.sumOf { it.length() }
        if (total <= MAX_DISK) return
        for (f in files.sortedBy { it.lastModified() }) {
            if (total <= MAX_DISK * 3 / 4) break
            total -= f.length()
            f.delete()
        }
    }

    companion object {
        private const val TAG = "OrcaPictures"
        private const val MEMORY_BYTES = 48 * 1024 * 1024
        private const val MAX_DISK = 120L * 1024 * 1024
        private const val MAX_PICTURE = 8 * 1024 * 1024
        private const val MAX_ANIMATION = 40 * 1024 * 1024
        private const val MAX_ORIGINAL = 40 * 1024 * 1024

        fun isAnimated(url: String): Boolean = Uri.parse(url).path.orEmpty().endsWith(".gif", ignoreCase = true)
        private val HOSTS = setOf("makerworld.bblmw.com", "public-cdn.bblmw.com", "public-cdn.bambulab.com", "makerworld.bblmw.cn")
        private val WIDTHS = intArrayOf(96, 200, 400, 600, 800, 1080)

        fun trusted(url: String): Boolean {
            val u = runCatching { Uri.parse(url) }.getOrNull() ?: return false
            return u.scheme == "https" && u.host?.lowercase() in HOSTS
        }

        /** Rounded up to a few sizes, so the same picture isn't fetched again for every pixel of difference. */
        fun bucket(width: Int): Int = WIDTHS.firstOrNull { it >= width } ?: WIDTHS.last()

        /** The picture server's own shrinking (and WebP): only for MakerWorld's own picture host. */
        fun sized(url: String, width: Int): String {
            val u = Uri.parse(url)
            if (u.host != "makerworld.bblmw.com" || url.contains('?')) return url
            // An animated GIF comes back as a whole animation in WebP (12 MB at full width, 2.7 MB as a card): a still
            // frame instead (49 KB).
            val still = u.path.orEmpty().endsWith(".gif", ignoreCase = true)
            return "$url?x-oss-process=image/resize,w_$width/format," + if (still) "jpg" else "webp"
        }

        private fun key(url: String, width: Int) = "$width|$url"
        private fun name(key: String) = MessageDigest.getInstance("SHA-1").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }
    }
}

/** The pictures our MakerWorld screens use; the look tests put their own in. */
interface PictureSource {
    fun cached(url: String, width: Int): Bitmap?
    suspend fun load(url: String, width: Int): Bitmap?
    fun cachedAny(url: String): Bitmap? = null
    fun prefetch(scope: kotlinx.coroutines.CoroutineScope, urls: List<String>, width: Int) {}
    suspend fun animation(url: String, width: Int): File? = null
    /** The picture's own bytes, as put up (to save it); null where there's no such thing. */
    suspend fun original(url: String): ByteArray? = null
}

fun RemotePictures.asSource(): PictureSource = object : PictureSource {
    override fun cached(url: String, width: Int) = this@asSource.cached(url, width)
    override suspend fun load(url: String, width: Int) = this@asSource.load(url, width)
    override fun cachedAny(url: String) = this@asSource.cachedAny(url)
    override fun prefetch(scope: kotlinx.coroutines.CoroutineScope, urls: List<String>, width: Int) = this@asSource.prefetch(scope, urls, width)
    override suspend fun animation(url: String, width: Int) = this@asSource.animation(url, width)
    override suspend fun original(url: String) = this@asSource.original(url)
}

val LocalPictures = staticCompositionLocalOf<PictureSource?> { null }

/**
 * A picture at about [widthPx] wide: at once if it's in memory (or the same picture at another size, meanwhile), else when it
 * has come.
 */
@Composable
fun rememberPicture(source: PictureSource?, url: String?, widthPx: Int): State<Bitmap?> =
    produceState(initialValue = if (url == null || source == null) null else source.cached(url, widthPx) ?: source.cachedAny(url), source, url, widthPx) {
        if (url == null || source == null) return@produceState
        // Come meanwhile (the feed's prefetch, often): shown now. Returning without it left the card grey until it was
        // drawn again, scrolled away and back.
        source.cached(url, widthPx)?.let { value = it; return@produceState }
        // Once more after a moment if it didn't come (a dropped connection shouldn't leave a grey box for good).
        val b = source.load(url, widthPx) ?: run { kotlinx.coroutines.delay(1500); source.load(url, widthPx) }
        b?.let { value = it }
    }

/** Like [rememberPicture], and whether it failed (so a spinner never spins for ever). */
@Composable
fun rememberPictureOrFail(source: PictureSource?, url: String?, widthPx: Int): State<Pair<Bitmap?, Boolean>> =
    produceState(initialValue = (if (url == null || source == null) null else source.cached(url, widthPx) ?: source.cachedAny(url)) to (url == null || source == null), source, url, widthPx) {
        if (url == null || source == null) { value = null to true; return@produceState }
        source.cached(url, widthPx)?.let { value = it to false; return@produceState }
        val b = source.load(url, widthPx)
        value = (b ?: value.first) to (b == null && value.first == null)
    }
