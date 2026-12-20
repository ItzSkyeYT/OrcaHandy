package dev.skye.orcahandy.app.files

import dev.skye.orcahandy.core.log.LogWords
import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.core.log.logFailure
import dev.skye.orcahandy.app.slicer.GcodeSink
import dev.skye.orcahandy.app.slicer.SliceFiles
import dev.skye.orcahandy.core.lan.PlateDetails
import dev.skye.orcahandy.core.lan.PrintFileDetails
import dev.skye.orcahandy.core.slicer.gcode.GcodeMoves
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.security.MessageDigest

/**
 * Files on a printer, read onto the phone once and worked on there: [copy] fetches
 * one whole and keeps it a while, so its picture, its layers and its model all come from the one copy. Its picture alone
 * is asked for first ([pieces]): most files have one, and it's a few KB instead of MBs. Blocking; throws when the
 * printer can't be read now.
 */
class PrinterFileReader(
    private val pieces: (printerId: String, path: String, inner: List<String>) -> Map<String, ByteArray>,
    private val gcodePiece: (printerId: String, path: String, plate: Int, out: OutputStream) -> Long?,
    private val whole: (printerId: String, path: String, out: OutputStream) -> Long,
    private val dir: File,
    /** What a file takes to print, whenever reading it told. */
    private val learn: (FileItem.OnPrinter, FileFacts) -> Unit = { _, _ -> },
    private val keepBytes: Long = 300L * 1024 * 1024,
    private val minAgeMs: Long = 60_000,
) {
    /** What comes before anything is fetched: the picture a slicer put in it, and what it says about its plate. */
    class Peek(val plate: PlateDetails?, val picture: ByteArray?)

    private fun is3mf(item: FileItem.OnPrinter) = item.file.name.endsWith(".3mf", ignoreCase = true)

    fun peek(item: FileItem.OnPrinter): Peek {
        if (!is3mf(item)) return Peek(null, null)
        // Already here: the printer needn't even be on.
        copied(item)?.let { file ->
            val plate = PrintedFile.plates(file).firstOrNull()
            return Peek(plate, PrintedFile.piece(file, picture(plate?.index ?: 1)))
        }
        val got = pieces(item.printer, item.file.id, listOf(picture(1), PrintFileDetails.SLICE_INFO))
        val plate = got[PrintFileDetails.SLICE_INFO]?.let { PrintFileDetails.parse(it, null) }?.plates?.firstOrNull()
        plate?.let(PrintedFile::facts)?.let { learn(item, it) }
        // A file sliced for its third plate alone has only that one's picture.
        val picture = got[picture(1)] ?: plate?.index?.takeIf { it != 1 }?.let { n -> pieces(item.printer, item.file.id, listOf(picture(n)))[picture(n)] }
        return Peek(plate, picture)
    }

    /** The picture the printer keeps of one of its own timelapses (Bambu Studio asks for it by this name). */
    fun videoPicture(item: FileItem.OnPrinter): ByteArray? = pieces(item.printer, item.file.id, listOf("thumbnail"))["thumbnail"]

    private fun copyFile(item: FileItem.OnPrinter): File {
        val name = MessageDigest.getInstance("SHA-1").digest("${item.key}:${item.file.sizeBytes}".toByteArray()).joinToString("") { "%02x".format(it) }
        // Its own ending, which says how it's read or played.
        return File(dir, name + "." + item.file.name.substringAfterLast('.', "gcode").lowercase().filter { it.isLetterOrDigit() })
    }

    /** The copy on the phone, when it was fetched before. */
    fun copied(item: FileItem.OnPrinter): File? = copyFile(item).takeIf { it.isFile }?.also { it.setLastModified(System.currentTimeMillis()) }

    /** Whether its copy is on the phone, so it opens with the printer off too. */
    fun isHere(item: FileItem.OnPrinter): Boolean = copyFile(item).isFile

    /** The whole file on the phone, fetched now if it isn't here yet; one caller at a time for each file. */
    fun copy(item: FileItem.OnPrinter, progress: (Long) -> Unit = {}): File =
        copied(item) ?: synchronized(fetching.getOrPut(copyFile(item).name) { Any() }) { copied(item) ?: fetch(item, progress) }

    private val fetching = java.util.concurrent.ConcurrentHashMap<String, Any>()

    private fun fetch(item: FileItem.OnPrinter, progress: (Long) -> Unit): File {
        dir.mkdirs()
        val file = copyFile(item)
        val part = File(file.path + ".part")
        val began = System.currentTimeMillis()
        OrcaLog.i(TAG, "read ${item.file.name} from the printer (${item.file.sizeBytes?.let { LogWords.size(it) } ?: "size unknown"})")
        try {
            val came = part.outputStream().buffered(65_536).use { out -> whole(item.printer, item.file.id, Counting(out, progress)) }
            if (came <= 0) throw IOException("nothing came")
            if (!part.renameTo(file)) throw IOException("couldn't keep the copy")
            OrcaLog.i(TAG, "read ${item.file.name}: ${LogWords.size(came)} in ${System.currentTimeMillis() - began} ms")
            if (item.kind == FileKind.SLICE) runCatching { PrintedFile.facts(file) }.logFailure(TAG, "reading ${item.file.name}'s print figures").getOrNull()?.let { learn(item, it) }
        } catch (e: Exception) {
            OrcaLog.failed(TAG, "reading ${item.file.name} from the printer (${System.currentTimeMillis() - began} ms)", e)
            throw e
        } finally {
            part.delete()
        }
        // The copies used longest ago make room.
        var kept = 0L
        dir.listFiles().orEmpty().sortedByDescending { it.lastModified() }.forEach { f ->
            kept += f.length()
            // Not one still coming in, nor one just fetched for something else.
            if (f != file && kept > keepBytes && !f.name.endsWith(".part") && System.currentTimeMillis() - f.lastModified() > minAgeMs) f.delete()
        }
        return file
    }

    /** Its G-code into [sink], from the copy, else (the printer keeps some files to itself) that piece alone. False when there is none. */
    fun gcode(item: FileItem.OnPrinter, plate: Int, sink: () -> GcodeMoves.Sink): Boolean {
        val file = runCatching { copy(item) }.getOrElse { refused ->
            if (!is3mf(item)) throw refused
            OrcaLog.w(TAG, "whole ${item.file.name} not readable (${OrcaLog.describe(refused)}): asking for the plate's G-code alone")
            val came = GcodeSink(sink()).use { out -> gcodePiece(item.printer, item.file.id, plate, out) } ?: 0
            if (came > 0) return true
            throw refused
        }
        return SliceFiles.readGcode(file, plate, sink())
    }

    fun forget(item: FileItem.OnPrinter) { copyFile(item).delete() }

    private class Counting(private val out: OutputStream, private val progress: (Long) -> Unit) : OutputStream() {
        private var done = 0L
        override fun write(b: Int) { out.write(b); progress(++done) }
        override fun write(b: ByteArray, off: Int, len: Int) { out.write(b, off, len); done += len; progress(done) }
        override fun flush() = out.flush()
    }

    private fun picture(plate: Int) = "Metadata/plate_$plate.png"

    private companion object {
        const val TAG = "OrcaFiles"
    }
}
