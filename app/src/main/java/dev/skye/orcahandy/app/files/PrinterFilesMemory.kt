package dev.skye.orcahandy.app.files

import dev.skye.orcahandy.core.log.logFailure
import dev.skye.orcahandy.core.JobFile
import dev.skye.orcahandy.core.JobSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File

/**
 * What printers' storages held last time, and what their files take to print, kept on the phone: the Files tab shows it
 * at once, also with the printer off, and reads the printer again behind it.
 */
class PrinterFilesMemory(private val dir: File) {
    private val lists = MutableStateFlow(read(LISTS) { f -> if (f.size == 5) (f[0] to f[1]) to JobFile(f[2], f[3], f[4].toLongOrNull(), JobSource.PRINTER_STORAGE) else null }.groupBy({ it.first }, { it.second }))
    private val known = MutableStateFlow(read(FACTS, ::factsOf).toMap())

    /** Each file's facts by [keyOf]. */
    val facts: StateFlow<Map<String, FileFacts>> = known.asStateFlow()

    /** [printerId]'s print files ([PRINTS]) or its own timelapses ([VIDEOS]) as last listed; null when never. */
    fun list(printerId: String, what: String): List<JobFile>? = lists.value[printerId to what]

    @Synchronized
    fun remember(printerId: String, what: String, files: List<JobFile>) {
        if (lists.value[printerId to what] == files) return
        lists.update { it + ((printerId to what) to files) }
        write(LISTS, lists.value.flatMap { (of, all) -> all.map { listOf(of.first, of.second, it.id, it.name, it.sizeBytes?.toString().orEmpty()) } })
    }

    @Synchronized
    fun learn(item: FileItem.OnPrinter, facts: FileFacts) {
        val key = keyOf(item)
        if (known.value[key] == facts) return
        known.update { it + (key to facts) }
        write(FACTS, known.value.map { (k, f) -> listOf(k, f.seconds?.toString().orEmpty()) + f.filaments.flatMap { listOf(it.type, it.grams.toString(), it.colour.orEmpty()) } })
    }

    /** The files of [printerId] whose figures are known, by name. */
    fun known(printerId: String): List<Pair<String, FileFacts>> = known.value.mapNotNull { (key, f) ->
        if (!key.startsWith("printer:$printerId:")) null else key.substringBeforeLast(':').substringAfterLast('/').substringAfterLast("$printerId:") to f
    }

    private fun factsOf(f: List<String>): Pair<String, FileFacts>? {
        if (f.size < 5 || (f.size - 2) % 3 != 0) return null
        return f[0] to FileFacts(
            f[1].toLongOrNull(),
            f.drop(2).chunked(3).map { (type, grams, colour) -> FileFacts.Filament(type, grams.toDoubleOrNull() ?: return null, colour.ifEmpty { null }) },
        )
    }

    private fun <T : Any> read(name: String, line: (List<String>) -> T?): List<T> = runCatching {
        File(dir, name).takeIf { it.isFile }?.readLines().orEmpty().mapNotNull { line(it.split('\t')) }
    }.logFailure("OrcaFiles", "reading the kept list $name").getOrDefault(emptyList())

    private fun write(name: String, lines: List<List<String>>) {
        runCatching {
            dir.mkdirs()
            val part = File(dir, "$name.part")
            part.writeText(lines.joinToString("\n") { l -> l.joinToString("\t") { it.replace('\t', ' ').replace('\n', ' ') } })
            part.renameTo(File(dir, name))
        }.logFailure("OrcaFiles", "keeping the list $name")
    }

    companion object {
        const val PRINTS = "prints"
        const val VIDEOS = "videos"
        private const val LISTS = "lists.txt"
        private const val FACTS = "facts.txt"

        /** The same file at another size is another file. */
        fun keyOf(item: FileItem.OnPrinter) = "${item.key}:${item.file.sizeBytes}"
    }
}
