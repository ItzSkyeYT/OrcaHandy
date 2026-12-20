package dev.skye.orcahandy.app.makerworld

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Log
import dev.skye.orcahandy.app.slicer.ModelParts
import dev.skye.orcahandy.app.slicer.Slicer
import dev.skye.orcahandy.app.ui.makerworld.TakeOffer
import dev.skye.orcahandy.core.log.LogWords
import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.core.log.logFailure
import dev.skye.orcahandy.core.sources.makerworld.MakerWorldFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipFile

/**
 * Takes a file the MakerWorld site hands over (its download, its "Open in Bambu Studio" link) into
 * the app: fetched only from MakerWorld's own file hosts, over HTTPS, without any cookie or token; read for what it is; then
 * into the Slicer or Files on the owner's tap. One at a time; a second replaces the first.
 */
class Taker(private val app: Context, private val slicer: Slicer, private val scope: CoroutineScope) {
    /** What's being taken, while it comes in and once it's here; null when nothing is. */
    data class Taking(
        val offer: TakeOffer, val name: String, val from: String, val file: File? = null, val problem: String? = null, val modelId: Long? = null,
        val designer: String? = null, val licence: String? = null,
    )

    /** A MakerWorld file was kept ([intoSlicer]: opened in the Slicer): For you learns from it, by the model the file names. */
    @Volatile var onTaken: ((modelId: Long, title: String, intoSlicer: Boolean) -> Unit)? = null

    private val _taking = MutableStateFlow<Taking?>(null)
    val taking: StateFlow<Taking?> = _taking

    /** The printers the owner has, by name ("P2S"), for "Made for your P2S". Set by the screen. */
    @Volatile var yours: Set<String> = emptySet()

    private var job: Job? = null
    private val dir get() = File(app.cacheDir, "makerworld-takes").apply { mkdirs() }

    /**
     * MakerWorld's number for the model a take was started from on our own screens. A file only names its own text id
     * ("US2bb7…", `DesignModelId`), so without this a take reached neither For you nor Files' way back.
     */
    @Volatile var asked: Long? = null
        set(value) { field = value; askedAt = System.currentTimeMillis() }
    @Volatile private var askedAt = 0L

    /** [url] from the site; [name] what it says the file is called, if it does; [page] the page it came from. */
    fun take(url: String, name: String?, page: String?) {
        val uri = runCatching { Uri.parse(url) }.logFailure(TAG, "reading a download address").getOrNull()
        if (uri == null || uri.scheme != "https" || !trusted(uri.host)) {
            Log.i(TAG, "not taken: not one of MakerWorld's file hosts")
            OrcaLog.w(TAG, "download refused: ${uri?.host ?: "unreadable address"} is not one of MakerWorld's file hosts")
            return
        }
        Log.i(TAG, "taking a file from ${uri.host}")
        OrcaLog.i(TAG, "download: ${cleanName(name ?: uri.lastPathSegment ?: "model.3mf")} from ${uri.host}, model ${asked ?: "?"}")
        val fileName = cleanName(name ?: uri.lastPathSegment ?: "model.3mf")
        val start = Taking(offerFor(fileName, null, null, 0L to 0L), fileName, from = "makerworld:" + (page ?: uri.path.orEmpty()))
        job?.cancel()
        _taking.value = start
        job = scope.launch(Dispatchers.IO) {
            val target = File(dir, "taking-" + System.nanoTime() + "-" + fileName)
            val began = System.currentTimeMillis()
            try {
                fetch(URL(url), target) { done, all -> _taking.update { it?.copy(offer = it.offer.copy(coming = done to all)) } }
                val size = target.length()
                arrived(target, fileName, start.from)
                Log.i(TAG, "taken: ${size / 1024} KB")
                OrcaLog.i(TAG, "download done: $fileName, ${LogWords.size(size)} in ${System.currentTimeMillis() - began} ms, model ${asked ?: "?"}")
            } catch (e: Exception) {
                target.delete()
                if (e is kotlinx.coroutines.CancellationException) throw e
                Log.w(TAG, "taking: ${e.javaClass.simpleName}")
                OrcaLog.failed(TAG, "download of $fileName from ${uri.host} (${System.currentTimeMillis() - began} ms)", e, OrcaLog.Level.ERROR)
                _taking.update { it?.copy(problem = "Download failed. Try again or use the website.") }
            }
        }
    }

    /** Bytes the page handed over itself (a download made in the page, `blob:`). */
    fun takeBytes(name: String, bytes: ByteArray, page: String?) {
        val fileName = cleanName(name)
        val target = File(dir, "taking-" + System.nanoTime() + "-" + fileName)
        OrcaLog.i(TAG, "download from the page: $fileName, ${LogWords.size(bytes.size.toLong())}")
        runCatching { target.writeBytes(bytes) }.logFailure(TAG, "keeping the page's download $fileName", OrcaLog.Level.ERROR).getOrThrow()
        arrived(target, fileName, "makerworld:" + (page ?: fileName))
    }

    private fun arrived(file: File, name: String, from: String) {
        val kind = Slicer.kindOf(name)
        if (kind == null && !Slicer.isZip(name)) {
            file.delete()
            OrcaLog.w(TAG, "download $name can't be opened: not an STL, OBJ, 3MF or zip")
            _taking.value = Taking(offerFor(name, null, null, null), name, from, problem = "Can't open ${name.substringAfterLast('.', "").uppercase()} files yet.")
            return
        }
        val (about, picture) = if (ModelParts.is3mf(name)) read(file) else MakerWorldFile() to null
        // The same file again is the same one: its design and profile, and its size, say which.
        val sameAs = listOfNotNull(about.designModelId, about.profileId).joinToString(":").ifEmpty { from } + ":" + file.length()
        // Asked for on our own screens, a few minutes ago at most: a take that failed there mustn't name a later one.
        val fresh = asked?.takeIf { System.currentTimeMillis() - askedAt < 3 * 60_000L }
        asked = null
        val design = about.designModelId?.trim()?.toLongOrNull() ?: fresh ?: Regex("/models/(\\d+)").find(from)?.groupValues?.get(1)?.toLongOrNull()
        _taking.value = Taking(offerFor(name, about, picture, null), name, "makerworld:$sameAs", file, modelId = design, designer = about.designer, licence = about.licence)
    }

    /** Into the Slicer: on the plate, or in the layer view when it's sliced already. */
    fun openInSlicer(): Boolean = finish(open = true)

    /** Kept in Files, not opened. */
    fun keep(): Boolean = finish(open = false)

    /** Print as published: into the Slicer with its designer's settings, sliced, then the print setup. */
    fun printInSlicer(): Boolean = finish(open = true, print = true)

    private fun finish(open: Boolean, print: Boolean = false): Boolean {
        val t = _taking.value ?: return false
        val file = t.file ?: return false
        return try {
            slicer.takeFile(file, t.name, t.from, open, print, Slicer.Companion.MakerWorldNote(t.modelId, t.designer, t.licence))
            _taking.value = null
            t.modelId?.let { id -> onTaken?.invoke(id, t.offer.title, open) }
            true
        } catch (e: Exception) {
            Log.w(TAG, "keeping: ${e.javaClass.simpleName}")
            OrcaLog.failed(TAG, "keeping ${t.name} in the Slicer", e, OrcaLog.Level.ERROR)
            _taking.update { it?.copy(problem = "Couldn't save it on the phone.") }
            false
        }
    }

    fun dismiss() {
        job?.cancel()
        _taking.value?.file?.delete()
        _taking.value = null
    }

    private fun offerFor(name: String, about: MakerWorldFile?, picture: Bitmap?, coming: Pair<Long, Long>?): TakeOffer {
        val printer = about?.printer
        val mine = printer != null && yours.any { it.equals(printer, ignoreCase = true) }
        val facts = listOfNotNull(
            printer?.let { if (mine) "Made for your $it" else "Made for ${article(it)} $it" },
            about?.seconds?.let(::duration),
            about?.grams?.let { "%.0f g".format(it) },
            about?.plates?.takeIf { it > 1 }?.let { "$it plates" },
        )
        return TakeOffer(
            title = about?.title ?: name.substringBeforeLast(".gcode.3mf").substringBeforeLast('.'),
            designer = about?.designer ?: "MakerWorld",
            licence = about?.licence?.let { if (it.startsWith("BY")) "CC $it" else it } ?: "licence on its page",
            profile = about?.profile, picture = picture, facts = facts, madeForYours = mine, coming = coming,
            // Printed on another printer than it was made for: said before printing (§5.3), as the Slicer leaves those out.
            printNote = printer?.takeIf { !mine && yours.isNotEmpty() }?.let { "Made for ${article(it)} $it. Printer-specific settings are left out." },
        )
    }

    /** What a 3MF says about itself, and its first plate's picture. */
    /** What a 3MF says about itself (MakerWorld's model id among it), without its picture. */
    fun aboutOf(file: File): MakerWorldFile = read(file).first

    private fun read(file: File): Pair<MakerWorldFile, Bitmap?> = runCatching {
        ZipFile(file).use { zip ->
            fun text(entry: String, max: Int = 4_000_000) = zip.getEntry(entry)?.takeIf { it.size in 0..max.toLong() }?.let { e -> zip.getInputStream(e).use { String(it.readBytes()) } }
            // The model's metadata is at its top; the mesh after it can be hundreds of megabytes.
            val head = zip.getEntry("3D/3dmodel.model")?.let { e -> zip.getInputStream(e).use { String(head(it, 300_000)) } }
            val about = MakerWorldFile.read(head, text("Metadata/project_settings.config"), text("Metadata/slice_info.config"))
            val picture = zip.getEntry("Metadata/plate_1.png")?.takeIf { it.size < 8_000_000 }?.let { e ->
                zip.getInputStream(e).use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = 2 }) }
            }
            about to picture
        }
    }.logFailure(TAG, "reading ${file.name}'s details").getOrElse { MakerWorldFile() to null }

    /** At most the first [max] bytes of [input] (InputStream.readNBytes is Android 13 and later). */
    private fun head(input: java.io.InputStream, max: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        while (out.size() < max) {
            val n = input.read(buf, 0, minOf(buf.size, max - out.size()))
            if (n < 0) break
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    /** [url] into [to], following redirects only to trusted hosts, at most [MAX_BYTES]. */
    private fun fetch(url: URL, to: File, progress: (Long, Long) -> Unit) {
        var at = url
        repeat(5) {
            val c = (at.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 15_000
                readTimeout = 60_000
                setRequestProperty("User-Agent", USER_AGENT)
            }
            try {
                when (c.responseCode) {
                    in 300..399 -> {
                        val next = URL(at, c.getHeaderField("Location") ?: throw IOException("a redirect to nowhere"))
                        if (next.protocol != "https" || !trusted(next.host)) throw IOException("a redirect off MakerWorld's hosts")
                        at = next
                        return@repeat
                    }
                    200 -> {
                        val all = c.contentLengthLong.takeIf { it > 0 } ?: 0L
                        if (all > MAX_BYTES) throw IOException("too big")
                        var done = 0L
                        var told = 0L
                        c.inputStream.use { input ->
                            to.outputStream().buffered().use { out ->
                                val buf = ByteArray(64 * 1024)
                                while (true) {
                                    val n = input.read(buf)
                                    if (n < 0) break
                                    done += n
                                    if (done > MAX_BYTES) throw IOException("too big")
                                    out.write(buf, 0, n)
                                    if (done - told > 256 * 1024) { told = done; progress(done, maxOf(all, done)) }
                                }
                            }
                        }
                        progress(done, maxOf(all, done))
                        return
                    }
                    else -> throw IOException("http ${c.responseCode}")
                }
            } finally {
                c.disconnect()
            }
        }
        throw IOException("too many redirects")
    }

    companion object {
        private const val TAG = "OrcaMakerWorld"
        private const val MAX_BYTES = 500L * 1024 * 1024
        const val USER_AGENT = "OrcaHandy (Android)"

        /** The hosts Bambu Studio itself trusts for "Open in Bambu Studio" (§2.7), and MakerWorld's own. */
        fun trusted(host: String?): Boolean {
            val h = host?.lowercase() ?: return false
            return h in setOf("makerworld.bblmw.com", "makerworld.bblmw.cn", "public-cdn.bblmw.com", "or-cloud-makerlab-prod.s3-accelerate.amazonaws.com") ||
                h == "makerworld.com" || h.endsWith(".makerworld.com")
        }

        /** A file name as given, without folders or anything a file system would choke on. */
        fun cleanName(name: String): String =
            Uri.decode(name).substringAfterLast('/').substringAfterLast('\\').replace(Regex("[^\\p{L}\\p{N} ._()\\-]"), "_").trim().take(120).ifEmpty { "model.3mf" }

        /** "an" X1 Carbon, "a" P2S: as the printer's name is said. */
        private fun article(printer: String) = if ((printer.firstOrNull()?.uppercaseChar() ?: 'P') in "AEFHILMNORSX") "an" else "a"

        private fun duration(seconds: Long): String {
            val m = (seconds + 30) / 60
            return if (m >= 60) "${m / 60} h ${m % 60} min" else "$m min"
        }
    }
}
