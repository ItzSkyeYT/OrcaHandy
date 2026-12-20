package dev.skye.orcahandy.core.stats

import dev.skye.orcahandy.core.log.logFailure
import dev.skye.orcahandy.core.ConnectionState
import dev.skye.orcahandy.core.JsonValue
import dev.skye.orcahandy.core.PrinterState
import dev.skye.orcahandy.core.PrinterStatus
import dev.skye.orcahandy.core.StrictJsonParser
import dev.skye.orcahandy.core.hex

/** How a print ended. */
enum class PrintResult { FINISHED, FAILED, UNKNOWN }

/** Where a record comes from: what OrcaHandy saw itself, or Bambu Cloud's history. */
enum class PrintSource { THIS_PHONE, BAMBU_CLOUD }

/** Filament a print used: its type ("PLA"), colour ("#1A1A1AFF" as Bambu writes it) and grams. */
data class FilamentUse(
    val type: String,
    val color: String?,
    val grams: Double?,
    /** The slot it came from, as Bambu's history numbers it (unit * 4 + slot; 254 and 255 the external spool); not stored. */
    val tray: Int? = null,
)

/**
 * One print. While it runs, [endedAtEpochMs] and [result] are null. [printerId] is OrcaHandy's id
 * for the printer when known (local records always; cloud ones when the serial matches a printer).
 */
data class PrintRecord(
    val id: String,
    val source: PrintSource,
    val printerId: String?,
    val printerName: String?,
    val jobName: String,
    val startedAtEpochMs: Long,
    val endedAtEpochMs: Long? = null,
    val result: PrintResult? = null,
    /** True when the end was only seen later (the app was not running when it ended). */
    val endApproximate: Boolean = false,
    val totalLayers: Int? = null,
    val weightGrams: Double? = null,
    val filaments: List<FilamentUse> = emptyList(),
    /** The print's picture, from Bambu Cloud. */
    val coverUrl: String? = null,
    /** OrcaHandy's own timelapse of it, as a content URI, when one was made. */
    val timelapse: String? = null,
    /** The MakerWorld model it was printed from, when Bambu's history says (its `designId`). */
    val makerWorldId: Long? = null,
) {
    val running: Boolean get() = endedAtEpochMs == null

    /** How long it ran, in seconds, once it ended. */
    val seconds: Long? get() = endedAtEpochMs?.let { ((it - startedAtEpochMs) / 1000).coerceAtLeast(0) }
}

/**
 * Turns status reports into prints: a print opens when a printer starts one (preparing, printing
 * or paused, with a job name) and closes when it reports finished or failed, or goes idle. A
 * printer that drops off the network mid-print keeps its print open; when it comes back, the same
 * job carries on, and an ended one is closed with [PrintRecord.endApproximate].
 *
 * Not thread-safe: feed it from one thread.
 */
class PrintTracker(open: List<PrintRecord> = emptyList()) {
    private val running = open.filter { it.running && it.source == PrintSource.THIS_PHONE && it.printerId != null }
        .associateBy { it.printerId!! }
        .toMutableMap()

    /** The prints running now, to keep across restarts. */
    val openPrints: List<PrintRecord> get() = running.values.toList()

    /** Records that changed with this report (opened or closed), to save. */
    fun onStatus(status: PrinterStatus, printerName: String?): List<PrintRecord> {
        if (status.connection != ConnectionState.CONNECTED) return emptyList()
        val id = status.printerId.value
        val now = status.observedAtEpochMs
        val current = running[id]
        val job = status.jobName?.trim()?.takeIf { it.isNotEmpty() }
        val active = status.state == PrinterState.PREPARING || status.state == PrinterState.PRINTING || status.state == PrinterState.PAUSED
        val changed = ArrayList<PrintRecord>(2)
        if (current != null) {
            val ended = when (status.state) {
                PrinterState.FINISHED -> PrintResult.FINISHED
                PrinterState.FAILED -> PrintResult.FAILED
                PrinterState.IDLE -> PrintResult.UNKNOWN
                else -> null
            }
            // Another job running now: the one we had ended unseen.
            val replaced = active && job != null && job != current.jobName
            if (ended != null || replaced) {
                val closed = current.copy(
                    endedAtEpochMs = now,
                    result = ended ?: PrintResult.UNKNOWN,
                    // Exact only when the report before this one was seen in this run, and recently.
                    endApproximate = replaced || lastSeen[id]?.let { now - it > SEEN_GAP_MS } ?: true,
                )
                running.remove(id)
                changed += closed
            } else if (status.totalLayers != null && status.totalLayers != current.totalLayers) {
                running[id] = current.copy(totalLayers = status.totalLayers)
            }
        }
        if (active && job != null && running[id] == null) {
            // The printer's own start time when it says it: a print first seen halfway still starts when it did.
            val started = status.jobStartedAtEpochMs?.takeIf { it <= now } ?: now
            val opened = PrintRecord(
                id = "$id@$started",
                source = PrintSource.THIS_PHONE,
                printerId = id,
                printerName = printerName,
                jobName = job,
                startedAtEpochMs = started,
                totalLayers = status.totalLayers,
            )
            running[id] = opened
            changed += opened
        }
        lastSeen[id] = now
        return changed
    }

    private val lastSeen = HashMap<String, Long>()

    private companion object {
        /** Longer than this between two reports and an end is only approximate. */
        const val SEEN_GAP_MS = 5 * 60_000L
    }
}

/** What the stats page shows for a set of prints. */
data class PrintStats(
    val prints: Int,
    val finished: Int,
    val failed: Int,
    val seconds: Long,
    val grams: Double,
    /** Grams by (type, colour), most used first. */
    val filament: List<FilamentUse>,
) {
    /** Finished out of those that ended as finished or failed, 0 to 1; null with none. */
    val successRate: Double? get() = (finished + failed).takeIf { it > 0 }?.let { finished.toDouble() / it }

    companion object {
        fun of(records: List<PrintRecord>): PrintStats {
            val ended = records.filter { !it.running }
            val byFilament = LinkedHashMap<Pair<String, String?>, Double>()
            ended.forEach { record ->
                record.filaments.forEach { use ->
                    val key = use.type to use.color
                    byFilament[key] = (byFilament[key] ?: 0.0) + (use.grams ?: 0.0)
                }
            }
            return PrintStats(
                prints = ended.size,
                finished = ended.count { it.result == PrintResult.FINISHED },
                failed = ended.count { it.result == PrintResult.FAILED },
                seconds = ended.sumOf { it.seconds ?: 0 },
                grams = ended.sumOf { it.weightGrams ?: it.filaments.sumOf { use -> use.grams ?: 0.0 } },
                filament = byFilament.entries.sortedByDescending { it.value }.map { (key, grams) -> FilamentUse(key.first, key.second, grams) },
            )
        }
    }
}

/**
 * Both sources together, without counting a print twice: a cloud record and a local one of the
 * same printer and job, started within a few minutes of each other, are one print (the cloud
 * one, which knows the filament, with the local timelapse).
 */
fun mergePrints(local: List<PrintRecord>, cloud: List<PrintRecord>): List<PrintRecord> {
    val used = HashSet<String>()
    val merged = cloud.map { remote ->
        val twin = local.firstOrNull { mine ->
            mine.id !in used && mine.printerId != null && mine.printerId == remote.printerId &&
                sameJob(mine.jobName, remote.jobName) && kotlin.math.abs(mine.startedAtEpochMs - remote.startedAtEpochMs) < SAME_PRINT_MS
        }
        if (twin == null) {
            remote
        } else {
            used += twin.id
            remote.copy(timelapse = remote.timelapse ?: twin.timelapse, endedAtEpochMs = remote.endedAtEpochMs ?: twin.endedAtEpochMs)
        }
    }
    return (merged + local.filter { it.id !in used }).sortedByDescending { it.startedAtEpochMs }
}

private fun baseOf(name: String) = name.lowercase().removeSuffix(".3mf").removeSuffix(".gcode").replace(Regex("[^a-z0-9]+"), " ").trim()

/** The picture Bambu Cloud has of the latest print of the file called [fileName], or null. Only a full match of names counts. */
fun List<PrintRecord>.coverOf(fileName: String): String? =
    baseOf(fileName).takeIf { it.isNotEmpty() }?.let { base ->
        filter { it.coverUrl != null && baseOf(it.jobName) == base }.maxByOrNull { it.startedAtEpochMs }?.coverUrl
    }

/** Whether a print called [jobName] came from the file called [fileName]. Only a full match counts. */
fun printedFrom(jobName: String, fileName: String): Boolean = baseOf(fileName).let { it.isNotEmpty() && it == baseOf(jobName) }

/**
 * The finished prints on [printerId] that nobody had the grams of (Bambu's history only knows prints sent through its
 * cloud), with what their files on the printer say ([used], by file name). Only those that change. A print that stopped
 * early used less than its file says, so it stays out.
 */
fun List<PrintRecord>.withGramsFrom(printerId: String, used: List<Pair<String, List<FilamentUse>>>): List<PrintRecord> =
    filter { it.printerId == printerId && it.weightGrams == null && it.result == PrintResult.FINISHED }.mapNotNull { print ->
        val filaments = used.firstOrNull { (file, _) -> printedFrom(print.jobName, file) }?.second?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
        print.copy(weightGrams = filaments.sumOf { it.grams ?: 0.0 }, filaments = filaments)
    }

/** "Benchy.gcode.3mf", "Benchy" and "benchy plate 1" are one job. */
private fun sameJob(a: String, b: String): Boolean {
    val x = baseOf(a)
    val y = baseOf(b)
    return x == y || x.startsWith(y) || y.startsWith(x)
}

private const val SAME_PRINT_MS = 10 * 60_000L

/** The print log on disk: one JSON object per line, newest last. Never holds credentials. */
object PrintLogCodec {
    fun encode(record: PrintRecord): String = buildString {
        append('{')
        field("id", record.id)
        field("source", record.source.name)
        record.printerId?.let { field("printer", it) }
        record.printerName?.let { field("printer_name", it) }
        field("job", record.jobName)
        number("started", record.startedAtEpochMs)
        record.endedAtEpochMs?.let { number("ended", it) }
        record.result?.let { field("result", it.name) }
        if (record.endApproximate) append("\"approx\":true,")
        record.totalLayers?.let { number("layers", it.toLong()) }
        record.weightGrams?.let { append("\"grams\":").append(it).append(',') }
        record.coverUrl?.let { field("cover", it) }
        record.timelapse?.let { field("timelapse", it) }
        record.makerWorldId?.let { number("mw", it) }
        if (record.filaments.isNotEmpty()) {
            append("\"filaments\":[")
            record.filaments.forEachIndexed { i, use ->
                if (i > 0) append(',')
                append('{').append("\"type\":").append(quote(use.type))
                use.color?.let { append(",\"color\":").append(quote(it)) }
                use.grams?.let { append(",\"grams\":").append(it) }
                append('}')
            }
            append("],")
        }
        if (endsWith(',')) setLength(length - 1)
        append('}')
    }

    /** The records in [text], one a line; a damaged line is skipped, never the whole log. */
    fun decode(text: String): List<PrintRecord> = text.lineSequence()
        .filter { it.isNotBlank() }
        .mapNotNull { line -> runCatching { decodeLine(line) }.logFailure("OrcaStats", "reading a line of the print log (skipped)").getOrNull() }
        .toList()

    private fun decodeLine(line: String): PrintRecord? {
        val obj = StrictJsonParser.parse(line, maxDepth = 4) as? JsonValue.Obj ?: return null
        val f = obj.fields
        fun str(key: String) = (f[key] as? JsonValue.Str)?.value
        fun long(key: String) = (f[key] as? JsonValue.Num)?.literal?.toDoubleOrNull()?.toLong()
        fun dbl(key: String) = (f[key] as? JsonValue.Num)?.literal?.toDoubleOrNull()
        return PrintRecord(
            id = str("id") ?: return null,
            source = runCatching { PrintSource.valueOf(str("source") ?: "") }.getOrDefault(PrintSource.THIS_PHONE),
            printerId = str("printer"),
            printerName = str("printer_name"),
            jobName = str("job") ?: return null,
            startedAtEpochMs = long("started") ?: return null,
            endedAtEpochMs = long("ended"),
            result = str("result")?.let { name -> runCatching { PrintResult.valueOf(name) }.getOrNull() },
            endApproximate = (f["approx"] as? JsonValue.Bool)?.value == true,
            totalLayers = long("layers")?.toInt(),
            weightGrams = dbl("grams"),
            filaments = (f["filaments"] as? JsonValue.Arr)?.items.orEmpty().mapNotNull { item ->
                val use = (item as? JsonValue.Obj)?.fields ?: return@mapNotNull null
                val type = (use["type"] as? JsonValue.Str)?.value ?: return@mapNotNull null
                FilamentUse(type, (use["color"] as? JsonValue.Str)?.value, (use["grams"] as? JsonValue.Num)?.literal?.toDoubleOrNull())
            },
            coverUrl = str("cover"),
            timelapse = str("timelapse"),
            makerWorldId = long("mw")?.takeIf { it > 0 },
        )
    }

    private fun StringBuilder.field(key: String, value: String) {
        append(quote(key)).append(':').append(quote(value)).append(',')
    }

    private fun StringBuilder.number(key: String, value: Long) {
        append(quote(key)).append(':').append(value).append(',')
    }

    internal fun quote(value: String): String = buildString {
        append('"')
        value.forEach { c ->
            when {
                c == '"' -> append("\\\"")
                c == '\\' -> append("\\\\")
                c == '\n' -> append("\\n")
                c == '\r' -> append("\\r")
                c == '\t' -> append("\\t")
                c < ' ' -> append("\\u" + c.code.hex(4))
                else -> append(c)
            }
        }
        append('"')
    }
}
