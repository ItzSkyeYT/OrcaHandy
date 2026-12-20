package dev.skye.orcahandy.app.files

import dev.skye.orcahandy.app.slicer.SliceRecord
import dev.skye.orcahandy.app.slicer.SlicerModel
import dev.skye.orcahandy.core.JobFile
import java.text.Normalizer
import java.util.Locale

/**
 * The Files tab's one list: slices and models on
 * the phone, timelapses, and each printer's storage, as [FileItem]s, with the tab's search, pills and sorts.
 * No Android here, so it's tested on the JVM (FileCatalogTest).
 */
enum class FileKind(val label: String) {
    SLICE("Slices"),
    TIMELAPSE("Timelapses"),
    MODEL("Models"),
    OTHER("Other files"),
}

/** A timelapse video on the phone (MediaStore). */
data class Timelapse(val uri: String, val name: String, val createdAt: Long, val sizeBytes: Long?, val durationMs: Long?)

sealed interface FileItem {
    /** Unique and stable across reloads: the grid's key, the selection's and the picture cache's. */
    val key: String
    /** What the card says: the file's name without ".gcode.3mf" and the like. */
    val title: String
    val kind: FileKind
    /** null on the phone, else the printer's id. */
    val printerId: String?
    /** When it was made or saved, in ms; null when nobody knows (files on a printer). */
    val date: Long?
    val sizeBytes: Long?
    val printSeconds: Long?

    data class Slice(val record: SliceRecord) : FileItem {
        override val key get() = "slice:${record.id}"
        override val title get() = record.modelName
        override val kind get() = FileKind.SLICE
        override val printerId: String? get() = null
        override val date: Long get() = record.createdAt
        override val sizeBytes: Long? get() = null
        override val printSeconds: Long get() = record.printSeconds
    }

    data class Model(val model: SlicerModel) : FileItem {
        override val key get() = "model:${model.id}"
        override val title get() = shortTitle(model.name)
        override val kind get() = FileKind.MODEL
        override val printerId: String? get() = null
        override val date: Long get() = model.openedAt
        override val sizeBytes: Long get() = model.sizeBytes
        override val printSeconds: Long? get() = null
    }

    data class Video(val timelapse: Timelapse) : FileItem {
        override val key get() = "video:${timelapse.uri}"
        override val title get() = shortTitle(timelapse.name)
        override val kind get() = FileKind.TIMELAPSE
        override val printerId: String? get() = null
        override val date: Long get() = timelapse.createdAt
        override val sizeBytes: Long? get() = timelapse.sizeBytes
        override val printSeconds: Long? get() = null
    }

    data class OnPrinter(val printer: String, val printerName: String, val file: JobFile, val facts: FileFacts? = null) : FileItem {
        override val key get() = "printer:$printer:${file.id}"
        override val title get() = shortTitle(file.name)
        override val kind get() = kindOfName(file.name)
        override val printerId: String get() = printer
        override val date: Long? get() = null
        override val sizeBytes: Long? get() = file.sizeBytes
        override val printSeconds: Long? get() = facts?.seconds
    }
}

/** What a file on a printer is, from its name. */
fun kindOfName(name: String): FileKind {
    val n = name.lowercase(Locale.ROOT)
    return when {
        n.endsWith(".gcode.3mf") || n.endsWith(".gcode") || n.endsWith(".3mf") -> FileKind.SLICE
        n.endsWith(".mp4") || n.endsWith(".avi") || n.endsWith(".mov") -> FileKind.TIMELAPSE
        n.endsWith(".stl") || n.endsWith(".obj") || n.endsWith(".step") || n.endsWith(".stp") -> FileKind.MODEL
        else -> FileKind.OTHER
    }
}

private val ENDINGS = listOf(".gcode.3mf", ".3mf", ".gcode", ".stl", ".obj", ".step", ".stp", ".mp4", ".avi", ".mov")

/** "3DBenchy.gcode.3mf" to "3DBenchy". */
fun shortTitle(name: String): String {
    val base = name.substringAfterLast('/')
    val ending = ENDINGS.firstOrNull { base.lowercase(Locale.ROOT).endsWith(it) && base.length > it.length }
    return if (ending == null) base else base.dropLast(ending.length)
}

enum class FileSort(val label: String) {
    NEWEST("Newest first"),
    NAME("Name"),
    SIZE("Biggest first"),
    PRINT_TIME("Longest print first"),
}

/** The pills: "all", "phone" or a printer's id. */
const val PLACE_ALL = "all"
const val PLACE_PHONE = "phone"

object FileCatalog {
    /** Everything, phone first (newest first), then each printer's storage in the printer's own order. */
    fun build(
        slices: List<SliceRecord>,
        models: List<SlicerModel>,
        timelapses: List<Timelapse>,
        printers: List<Triple<String, String, List<JobFile>?>>,
        /** What printers' files take to print, by [PrinterFilesMemory.keyOf]. */
        facts: Map<String, FileFacts> = emptyMap(),
    ): List<FileItem> =
        slices.map { FileItem.Slice(it) } +
            timelapses.map { FileItem.Video(it) } +
            models.map { FileItem.Model(it) } +
            printers.flatMap { (id, name, files) -> files.orEmpty().map { f -> FileItem.OnPrinter(id, name, f).let { it.copy(facts = facts[PrinterFilesMemory.keyOf(it)]) } } }

    fun inPlace(item: FileItem, place: String): Boolean = when (place) {
        PLACE_ALL -> true
        PLACE_PHONE -> item.printerId == null
        else -> item.printerId == place
    }

    /**
     * What a grid shows: [kind] (null: every kind), [place] (a pill), the words of [query] all in the
     * title (any case, accents ignored), sorted by [sort].
     */
    fun select(items: List<FileItem>, kind: FileKind?, place: String, query: String, sort: FileSort): List<FileItem> {
        val words = words(query)
        val picked = items.filter { item ->
            (kind == null || item.kind == kind) && inPlace(item, place) &&
                (words.isEmpty() || plain(item.title).let { t -> words.all { it in t } })
        }
        return sorted(picked, sort)
    }

    /** Stable: equal keys keep the list's order, and unknown values (null) go last. */
    fun sorted(items: List<FileItem>, sort: FileSort): List<FileItem> = when (sort) {
        FileSort.NEWEST -> items.sortedWith(compareBy(nullsLast(reverseOrder())) { it.date })
        FileSort.NAME -> items.sortedWith(compareBy { plain(it.title) })
        FileSort.SIZE -> items.sortedWith(compareBy(nullsLast(reverseOrder())) { it.sizeBytes })
        FileSort.PRINT_TIME -> items.sortedWith(compareBy(nullsLast(reverseOrder())) { it.printSeconds })
    }

    /** Lower case, without accents: "Bénchy" matches "benchy". */
    fun plain(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "").lowercase(Locale.ROOT)

    private fun words(query: String): List<String> = plain(query).split(Regex("\\s+")).filter { it.isNotEmpty() }
}
