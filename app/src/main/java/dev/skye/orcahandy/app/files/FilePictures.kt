package dev.skye.orcahandy.app.files

import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.core.log.logFailure
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.Log
import android.util.LruCache
import android.util.Size
import dev.skye.orcahandy.app.slicer.ModelParts
import dev.skye.orcahandy.app.slicer.ModelParts.read
import dev.skye.orcahandy.app.slicer.SliceFiles
import dev.skye.orcahandy.app.slicer.SliceRecord
import dev.skye.orcahandy.app.slicer.SlicerModel
import dev.skye.orcahandy.core.lan.FileServiceException
import dev.skye.orcahandy.core.slicer.gcode.GcodeMoves
import dev.skye.orcahandy.core.slicer.gcode.GcodeShape
import dev.skye.orcahandy.core.slicer.scene.Mat4
import dev.skye.orcahandy.core.slicer.scene.MeshPicture
import dev.skye.orcahandy.core.slicer.scene.ModelReader
import dev.skye.orcahandy.core.slicer.scene.PicturePart
import dev.skye.orcahandy.core.slicer.scene.ThreeMfReader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipFile

/**
 * The Files tab's pictures, made on the phone for every file, whatever the printer: the one a slicer put in it, else
 * drawn from its shapes ([ThreeMfReader], [ModelReader]) or from its G-code ([GcodeShape]). Made once and kept on the
 * phone, so scrolling back is instant and a printer's files keep theirs while it's off.
 */
class FilePictures(
    context: Context,
    private val printerFiles: PrinterFileReader,
    /** The picture the account's print history has of a file the printer keeps to itself, or null. */
    private val cover: (FileItem.OnPrinter) -> ByteArray? = { null },
    /** The printer's own timelapse of a print of that file, or null: its picture shows the finished print. */
    private val filmed: (FileItem.OnPrinter) -> FileItem.OnPrinter? = { null },
) {
    private val appContext = context.applicationContext
    /** Not the cache folder: Android empties that, and a printer may be off when they'd be needed again. */
    private val dir = File(appContext.noBackupFilesDir, "file-pictures")
    private val memory = object : LruCache<String, Bitmap>(32 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    /** Pictures are made here, not in the card that asked: scrolled away, its picture is still finished and kept. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val making = ConcurrentHashMap<String, Deferred<Bitmap?>>()
    /** A big model takes a lot of memory while it's read; a printer answers one at a time. */
    private val here = Semaphore(2)
    private val onPrinter = Semaphore(1)

    /** Nothing to make one from: not tried again until the app restarts. */
    private val none = ConcurrentHashMap.newKeySet<String>()
    /** When making one failed (the printer didn't answer): tried again after [RETRY_MS]. */
    private val failed = ConcurrentHashMap<String, Long>()
    private val asked = ConcurrentHashMap.newKeySet<String>()
    /** The printer keeps these to itself, and the print history had no picture of them then. */
    private val refused = ConcurrentHashMap<String, Long>()

    fun cached(item: FileItem, size: Int): Bitmap? = memory.get(nameOf(item) + "@" + size)

    /** One of any size, to show while the right one is fetched: a card's, when it grows into its page. */
    fun cachedAny(item: FileItem): Bitmap? {
        val name = nameOf(item) + "@"
        return memory.snapshot().entries.filter { it.key.startsWith(name) }.maxByOrNull { it.value.width }?.value
    }

    suspend fun picture(item: FileItem, size: Int): Bitmap? {
        val name = nameOf(item)
        memory.get("$name@$size")?.let { return it }
        val full = withContext(Dispatchers.IO) { kept(name) } ?: made(item, name) ?: return null
        return withContext(Dispatchers.Default) { fit(full, size) }.also { memory.put("$name@$size", it) }
    }

    /** Makes the pictures [items] still miss, one after the other, so they're there before anyone scrolls to them. */
    suspend fun fill(items: List<FileItem>) {
        // Printers that don't answer are left alone for the rest of this round.
        val failures = HashMap<String, Int>()
        for (item in items) {
            val name = nameOf(item)
            val printer = item.printerId
            if (printer != null && (failures[printer] ?: 0) >= 3) continue
            val has = withContext(Dispatchers.IO) { File(dir, name).isFile }
            // A printed file's picture made before its figures were kept: those are read now.
            if (has && item is FileItem.OnPrinter && item.kind == FileKind.SLICE && item.facts == null && asked.add(name)) {
                withContext(Dispatchers.IO) { onPrinter.withPermit { runCatching { printerFiles.peek(item) }.logFailure("OrcaFiles", "reading ${item.file.name}'s print figures") } }
            }
            if (has) continue
            val picture = made(item, name)
            if (printer == null) continue
            if (picture != null || name in none || refused.containsKey(name)) failures[printer] = 0 else failures[printer] = (failures[printer] ?: 0) + 1
            // Room for whatever else asks the printer: its list, a file being opened.
            kotlinx.coroutines.delay(60)
        }
    }

    /** An empty one, kept before those were turned away, is thrown out: its kind's icon says more. */
    private fun kept(name: String): Bitmap? {
        val file = File(dir, name).takeIf { it.isFile } ?: return null
        val picture = BitmapFactory.decodeFile(file.path) ?: return null
        if (!isBlank(picture)) return picture
        file.delete()
        return null
    }

    private suspend fun made(item: FileItem, name: String): Bitmap? {
        if (name in none) return null
        refused[name]?.let { if (System.currentTimeMillis() - it < REFUSED_MS) return null }
        failed[name]?.let { if (System.currentTimeMillis() - it < RETRY_MS) return null }
        val job = making.getOrPut(name) {
            scope.async(start = CoroutineStart.LAZY) {
                try {
                    val bitmap = (if (item is FileItem.OnPrinter) onPrinter else here).withPermit { kept(name) ?: make(item)?.takeUnless(::isBlank)?.also { keep(name, it) } }
                    if (bitmap == null) none += name
                    failed.remove(name)
                    bitmap
                } catch (e: FileServiceException) {
                    // "Result 2": the printer keeps that file to itself, however it's asked. Anything else may pass.
                    Log.i(TAG, "no picture of a printer's file: result ${e.result}")
                    OrcaLog.w("OrcaFiles", "no picture of ${item.title}: the printer answered result ${e.result}" + if (e.result == 2L) " (keeps it to itself)" else "")
                    (if (e.result == 2L) refused else failed)[name] = System.currentTimeMillis()
                    null
                } catch (e: Throwable) { // a model too big for the memory, too
                    Log.i(TAG, "no picture of a ${item.kind} ${if (item is FileItem.OnPrinter) "on a printer" else "here"} for now: ${e.javaClass.simpleName} ${e.message.orEmpty().take(80)}")
                    failed[name] = System.currentTimeMillis()
                    OrcaLog.failed("OrcaFiles", "making a picture of ${item.title} (${item.kind})", e)
                    null
                }
            }.also { it.invokeOnCompletion { making.remove(name) } }
        }
        return job.await()
    }

    private fun keep(name: String, bitmap: Bitmap) {
        dir.mkdirs()
        val part = File(dir, "$name.part")
        part.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        part.renameTo(File(dir, name))
    }

    /** Nothing to wait for: there's nothing in the file to make a picture from. */
    fun hopeless(item: FileItem): Boolean = nameOf(item) in none

    /** Forgets a file's pictures (it was deleted or renamed). */
    fun forget(item: FileItem) {
        val name = nameOf(item)
        none -= name
        failed -= name
        memory.snapshot().keys.filter { it.startsWith("$name@") }.forEach { memory.remove(it) }
        File(dir, name).delete()
        if (item is FileItem.OnPrinter) printerFiles.forget(item)
    }

    private fun make(item: FileItem): Bitmap? = when (item) {
        is FileItem.Slice -> slicePicture(item.record)
        is FileItem.Model -> modelPicture(item.model)
        is FileItem.Video -> videoPicture(item.timelapse)
        is FileItem.OnPrinter -> printerPicture(item)
    }

    /** The picture drawn when it was sliced, else the one inside its .gcode.3mf, else drawn from its G-code. */
    private fun slicePicture(record: SliceRecord): Bitmap? {
        val drawn = File(File(record.file3mf).parentFile, SLICE_PICTURE)
        if (drawn.isFile) BitmapFactory.decodeFile(drawn.path)?.let { return it }
        inside(File(record.file3mf), record.plate + 1)?.let { return it }
        return drawGcode(record.filamentColour) { sink -> SliceFiles.readGcode(record, sink()) }
    }

    private fun modelPicture(model: SlicerModel): Bitmap? {
        val file = File(model.path)
        if (!file.isFile) return null
        if (!ModelParts.is3mf(file.path)) {
            if (file.length() > MAX_MODEL_BYTES) return null
            // By the file's own name: the model's has no ending, and with it no model ever had a picture.
            val mesh = ModelReader.read(file.name, file.readBytes())
            return draw(listOf(PicturePart(mesh, Mat4.identity(), MODEL_COLOUR)))
        }
        inside(file, 1)?.let { return it }
        val objects = ZipFile(file).use { zip -> ThreeMfReader.read { name -> zip.read(name) } }
        val plate = objects.minOfOrNull { it.plate } ?: return null
        return draw(objects.filter { it.plate == plate }.map { PicturePart(it.mesh, it.transform, SlicePicture.colourOf(it.filament?.colour) ?: MODEL_COLOUR) })
    }

    private fun printerPicture(item: FileItem.OnPrinter): Bitmap? = when (item.kind) {
        FileKind.SLICE -> try {
            val peek = printerFiles.peek(item)
            decode(peek.picture) ?: if ((item.file.sizeBytes ?: 0) > MAX_FETCH_BYTES && printerFiles.copied(item) == null) decode(cover(item))
            else drawGcode(peek.plate?.filaments?.firstOrNull()?.color) { printerFiles.gcode(item, peek.plate?.index ?: 1, it) }
        } catch (kept: FileServiceException) {
            // A P2S doesn't give out the files in its own history (prints from MakerWorld, say), not even their pictures.
            decode(runCatching { cover(item) }.logFailure("OrcaFiles", "getting the cover of ${item.title}").getOrNull())
                ?: filmed(item)?.let { video -> decode(printerFiles.videoPicture(video)) }?.let { squared(widened(it)) }
                ?: throw kept
        }
        FileKind.TIMELAPSE -> decode(printerFiles.videoPicture(item))?.let(::widened)
        else -> null
    }

    /** [read] gets a maker of sinks: it may start over when one way of reading the file fails. */
    private fun drawGcode(colour: String?, read: (() -> GcodeMoves.Sink) -> Boolean): Bitmap? {
        var shape = GcodeShape()
        if (!read { GcodeShape().also { shape = it } } || shape.isEmpty) return null
        return draw(listOf(PicturePart(shape.toMesh(), Mat4.identity(), SlicePicture.colourOf(colour) ?: MODEL_COLOUR)))
    }

    private fun draw(parts: List<PicturePart>): Bitmap? {
        if (parts.sumOf { it.mesh.triangleCount } == 0) return null
        val pixels = MeshPicture.render(parts, FULL)
        // Nothing to see of it: its kind's icon says more than an empty tile.
        if (pixels.none { it ushr 24 != 0 }) return null
        return bitmapOf(pixels, FULL)
    }

    private fun videoPicture(video: Timelapse): Bitmap? {
        val uri = Uri.parse(video.uri)
        if (Build.VERSION.SDK_INT >= 29) return appContext.contentResolver.loadThumbnail(uri, Size(FULL, FULL), null)
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(appContext, uri)
            retriever.getFrameAtTime(0)?.let { fit(it, FULL) }
        } finally {
            retriever.release()
        }
    }

    /** The picture a slicer put in a 3MF, the plate's own first. */
    private fun inside(file: File, plate: Int): Bitmap? {
        if (!file.isFile || !ModelParts.is3mf(file.path)) return null
        return runCatching {
            ZipFile(file).use { zip ->
                (listOf("Metadata/plate_$plate.png") + INSIDE).firstNotNullOfOrNull { name -> decode(zip.read(name)) }
            }
        }.logFailure("OrcaFiles", "reading the picture inside ${file.name}").getOrNull()
    }

    /** Null for anything that isn't a picture, or one with nothing on it (a slicer without a screen writes those). */
    private fun decode(bytes: ByteArray?): Bitmap? {
        if (bytes == null) return null
        // Cut off on the way, it would be kept half grey for good: tried again instead.
        if (isPng(bytes) && !endsAsPng(bytes)) throw java.io.IOException("a picture came cut off")
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
        if (isBlank(bitmap)) return null
        return lifted(fit(bitmap, FULL))
    }

    private fun isPng(b: ByteArray) = b.size > 8 && b[1] == 'P'.code.toByte() && b[2] == 'N'.code.toByte() && b[3] == 'G'.code.toByte()

    /** A PNG's last chunk, IEND, within its last bytes. */
    private fun endsAsPng(b: ByteArray) = String(b, maxOf(0, b.size - 64), minOf(64, b.size), Charsets.ISO_8859_1).contains("IEND")

    /** Black filament on a dark card is a hole in it: a picture that's nearly black all over is made greyer. */
    private fun lifted(bitmap: Bitmap): Bitmap {
        val w = bitmap.width
        val h = bitmap.height
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        var sum = 0L
        var count = 0
        var clear = 0
        for (p in pixels) {
            if (p ushr 24 < 128) { clear++; continue }
            sum += maxOf((p shr 16) and 0xFF, (p shr 8) and 0xFF, p and 0xFF)
            count++
        }
        // Only a slicer's drawing on nothing, never a photo.
        if (count == 0 || clear < pixels.size / 10 || sum / count >= DARK) return bitmap
        for (i in pixels.indices) {
            val p = pixels[i]
            fun up(v: Int) = (v * 1.5f + 28).toInt().coerceAtMost(255)
            pixels[i] = (p and 0xFF000000.toInt()) or (up((p shr 16) and 0xFF) shl 16) or (up((p shr 8) and 0xFF) shl 8) or up(p and 0xFF)
        }
        return Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
    }

    private fun squared(bitmap: Bitmap): Bitmap {
        val side = minOf(bitmap.width, bitmap.height)
        return Bitmap.createBitmap(bitmap, (bitmap.width - side) / 2, (bitmap.height - side) / 2, side, side)
    }

    /** The P2S's pictures of its timelapses are squeezed into a square; its camera films in 16:9. */
    private fun widened(bitmap: Bitmap): Bitmap =
        if (bitmap.width > bitmap.height * 11 / 10) bitmap
        else Bitmap.createScaledBitmap(bitmap, bitmap.height * 16 / 9, bitmap.height, true)

    private fun isBlank(bitmap: Bitmap): Boolean {
        val first = bitmap.getPixel(0, 0)
        for (y in 0 until 32) for (x in 0 until 32) {
            if (bitmap.getPixel(x * (bitmap.width - 1) / 31, y * (bitmap.height - 1) / 31) != first) return false
        }
        return true
    }

    /** Down to [size] on its longest side (never up). */
    private fun fit(bitmap: Bitmap, size: Int): Bitmap {
        val longest = maxOf(bitmap.width, bitmap.height)
        if (longest <= size) return bitmap
        val k = size.toFloat() / longest
        return Bitmap.createScaledBitmap(bitmap, (bitmap.width * k).toInt().coerceAtLeast(1), (bitmap.height * k).toInt().coerceAtLeast(1), true)
    }

    /** A picture's file: the same file changed (another size) gets another. No names on the disk. */
    private fun nameOf(item: FileItem): String = sha1(
        when (item) {
            is FileItem.Model -> "${item.key}:${item.model.sizeBytes}"
            // "3": made anew since dark ones are greyer and timelapses wide.
            is FileItem.OnPrinter -> "3:${item.key}:${item.file.sizeBytes}"
            else -> item.key
        },
    ) + ".png"

    companion object {
        private const val TAG = "FilePictures"

        /** Next to a slice's .gcode.3mf: its plate drawn on the phone when it was sliced. */
        const val SLICE_PICTURE = "plate.png"
        const val MODEL_COLOUR = 0xFF00AE42.toInt()
        private const val MAX_MODEL_BYTES = 120L * 1024 * 1024
        const val RETRY_MS = 60_000L
        /** How long until a file the printer keeps to itself is looked up in the print history again. */
        private const val REFUSED_MS = 10 * 60_000L
        /** A file without a picture of its own isn't fetched from a printer just for one when it's bigger. */
        private const val MAX_FETCH_BYTES = 60L * 1024 * 1024

        /** Kept at this size, for the file's own page; the cards' are made from it. */
        private const val FULL = 640
        private const val DARK = 60

        /** Where else Bambu Studio, OrcaSlicer, PrusaSlicer and drawing programs put a 3MF's picture. */
        private val INSIDE = listOf(
            "Metadata/plate_1.png", "Auxiliaries/.thumbnails/thumbnail_middle.png", "Auxiliaries/.thumbnails/thumbnail_3mf.png",
            "Metadata/thumbnail.png", "Thumbnails/thumbnail.png", "Metadata/thumbnail.jpeg", "3D/Metadata/thumbnail.png",
        )

        fun bitmapOf(pixels: IntArray, size: Int): Bitmap = Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)

        private fun sha1(text: String): String =
            MessageDigest.getInstance("SHA-1").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
    }
}
