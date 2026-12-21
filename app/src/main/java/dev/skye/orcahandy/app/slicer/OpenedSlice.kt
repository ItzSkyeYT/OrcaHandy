package dev.skye.orcahandy.app.slicer

import dev.skye.orcahandy.core.lan.FileServiceException
import dev.skye.orcahandy.core.slicer.gcode.GcodeBytes
import dev.skye.orcahandy.core.slicer.gcode.GcodeMoves
import dev.skye.orcahandy.core.slicer.gcode.GcodePreview
import dev.skye.orcahandy.core.slicer.gcode.GcodeTooLongException
import dev.skye.orcahandy.core.slicer.preview.Preview
import dev.skye.orcahandy.core.slicer.preview.PreviewReader
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * A file that is already sliced, open in the Slicer's layer view beside the plates (every file opens in the
 * Slicer): a slice on the phone, or one on a printer, read from there.
 */
data class OpenedSlice(
    /** The file it is (a FileItem's key), so printing it knows which. */
    val key: String,
    val name: String,
    val printSeconds: Long? = null,
    val grams: Double? = null,
    val filament: String? = null,
    /** Null while it's being read, or when [problem] says why it can't be. */
    val preview: Preview? = null,
    val problem: String? = null,
    /** Where its 3D model can come from, to slice it again; null while it's being read. */
    val edit: EditFrom? = null,
    /** Edit was tapped: its model is on its way to the plate. */
    val working: Boolean = false,
    /** The MakerWorld design it was made from. */
    val design: ModelParts.Design? = null,
)

enum class EditFrom {
    /** Sliced here, and its models are still on the phone: the plate as it was. */
    PLATE,

    /** The model inside the file. */
    MODEL,

    /** None inside: one made from its layers (GcodeSolid). */
    LAYERS,
}

/** What [SliceFiles] and the printers' files are read through: G-code into moves as it comes, never held whole. */
class GcodeSink(sink: GcodeMoves.Sink) : OutputStream() {
    private val bytes = GcodeBytes(GcodeMoves(sink))
    override fun write(b: Int) = bytes.write(byteArrayOf(b.toByte()))
    override fun write(b: ByteArray, off: Int, len: Int) = bytes.write(b, off, len)
    override fun close() = bytes.flush()
}

object SliceFiles {
    /** An engine's preview.bin. One with more lines than the memory has room for comes with those on the outside only. */
    fun preview(file: File): Preview = file.inputStream().use { input ->
        // 19 bytes a move, 16 more a line while they're packed, and as much again to sort out what can be seen: half of what there is.
        val most = (Runtime.getRuntime().maxMemory() / 2 / 45).coerceIn(500_000, 12_000_000).toInt()
        PreviewReader.read(file.length(), most) { into, from, n -> input.read(into, from, n) }
    }

    /** The moves of [record]: what the engine wrote for this view when it sliced, else its G-code read again. */
    fun preview(record: SliceRecord): Preview {
        record.preview?.let(::File)?.takeIf { it.isFile }?.let { file ->
            runCatching { preview(file) }.getOrNull()?.let { return it }
        }
        val moves = GcodePreview()
        if (!readGcode(record, moves)) error("Its G-code isn't on this phone any more.")
        return moves.build(record.printSeconds.takeIf { it > 0 })
    }

    /** [record]'s G-code into [sink]; false when it has none here. */
    fun readGcode(record: SliceRecord, sink: GcodeMoves.Sink): Boolean {
        val plain = File(record.gcode)
        if (record.gcode.isNotEmpty() && plain.isFile) {
            plain.inputStream().use { it.into(sink) }
            return true
        }
        return readGcode(File(record.file3mf), record.plate + 1, sink)
    }

    /** Plate [plate]'s G-code in a .gcode.3mf, or the first plate's that has any. */
    fun readGcode(file3mf: File, plate: Int, sink: GcodeMoves.Sink): Boolean {
        if (!file3mf.isFile) return false
        if (!ModelParts.is3mf(file3mf.path)) {
            file3mf.inputStream().use { it.into(sink) }
            return true
        }
        val plates = ModelParts.slicedPlates(file3mf)
        val n = plate.takeIf { it in plates } ?: plates.firstOrNull() ?: return false
        ZipFile(file3mf).use { zip -> zip.getInputStream(zip.getEntry("Metadata/plate_$n.gcode")).use { it.into(sink) } }
        return true
    }

    /** [file] as a .gcode.3mf at [to]: copied, or a plain .gcode put inside one. */
    fun as3mf(file: File, to: File) {
        // By what it is, not by its name: a copy from a printer may have lost its ending.
        if (file.inputStream().use { it.read() == 'P'.code && it.read() == 'K'.code }) {
            file.copyTo(to, overwrite = true)
            return
        }
        ZipOutputStream(to.outputStream().buffered()).use { zip ->
            zip.putNextEntry(ZipEntry("Metadata/plate_1.gcode"))
            file.inputStream().use { it.copyTo(zip, 65_536) }
        }
    }

    private fun InputStream.into(sink: GcodeMoves.Sink) = GcodeSink(sink).use { copyTo(it, 65_536) }

    /** Why a file can't be shown, for the screen. */
    fun reason(error: Throwable): String = when (error) {
        is GcodeTooLongException -> error.message!!
        // "Result 2": a P2S doesn't give out the files in its own history, whoever asks.
        is FileServiceException -> if (error.result == 2L) "This file can only be printed, not opened." else "The printer didn't send it. Try again."
        is dev.skye.orcahandy.app.files.PrinterFileFetch.NotNow -> error.message!!
        is java.io.IOException -> "The printer didn't answer. Try again in a moment."
        is OutOfMemoryError -> "This print is too big to show on this phone."
        is IllegalStateException -> error.message ?: "It couldn't be read."
        else -> "It couldn't be read."
    }
}
