package dev.skye.orcahandy.app.report

import dev.skye.orcahandy.app.LogFiles
import dev.skye.orcahandy.core.log.Redact

/**
 * A bug report's text: the build and the phone first, the person's own words, then the settings and the state
 * that bear on a problem (each setting changed from its default marked with a star), then the log. The settings come
 * before the log because they say what the lines below mean.
 *
 * Everything here is plain text and needs no phone, so unit tests hold the layout (ProblemReportTest). The facts come
 * from [ReportFacts]; copying, sharing and saving from [ReportFiles]. All of it goes through [Redact] once more.
 */
object ProblemReport {
    /** A block of the report: its title and its lines. Empty blocks are left out. */
    data class Section(val title: String, val lines: List<String>)

    /** The first lines: the build, the phone, the phone's state now, when the report was made. */
    data class Head(val build: String, val phone: String, val madeAt: String, val phoneNow: String? = null)

    /** One setting as a report shows it: its name, its value in words, and whether that is not its default. */
    data class Setting(val label: String, val value: String, val changed: Boolean)

    /** The clipboard's share: GitHub's issue body takes 65,536 characters, a chat less. The file has everything. */
    const val COPY_LIMIT = 60_000

    /** How wide a line of a settings list may be before the next item goes on the next line. */
    const val WIDTH = 60

    /** Everything above the log. */
    fun top(head: Head, words: String?, sections: List<Section>): String = Redact.text(
        buildString {
            appendLine("OrcaHandy ${head.build}")
            appendLine(head.phone)
            head.phoneNow?.let { appendLine("Phone now: $it") }
            appendLine("Made ${head.madeAt}")
            words?.trim()?.takeIf { it.isNotEmpty() }?.let {
                appendLine()
                appendLine("What happened:")
                appendLine(it)
            }
            for (section in sections) {
                if (section.lines.isEmpty()) continue
                appendLine()
                appendLine("${section.title}:")
                section.lines.forEach { appendLine(it) }
            }
        }.trimEnd(),
    )

    /**
     * Settings: those changed from their default first, one to a line with a star,
     * then the rest in a few lines.
     */
    fun settings(items: List<Setting>): List<String> {
        val changed = items.filter { it.changed }
        val rest = items.filter { !it.changed }
        return buildList {
            if (changed.isEmpty()) add("None changed from the default.")
            else {
                add("* = not the default")
                changed.forEach { add("* ${it.label} ${it.value}") }
            }
            if (rest.isNotEmpty()) addAll(wrapped("At default: ", rest.map { "${it.label} ${it.value}" }))
        }
    }

    /** [items] after [lead], separated by commas, in lines of [WIDTH] at most where an item allows, the next ones indented. */
    fun wrapped(lead: String, items: List<String>): List<String> {
        val lines = mutableListOf<String>()
        var line = lead
        var first = true
        for (item in items) {
            val piece = if (first) item else ", $item"
            if (!first && (line + piece).length > WIDTH) {
                lines += "$line,"
                line = "  $item"
            } else {
                line += piece
            }
            first = false
        }
        lines += line
        return lines
    }

    /** The log's heading in a full report: how much there is and from when. */
    fun logHeading(files: Int, bytes: Long, from: String?, to: String?): String =
        "Log, oldest first (" + (if (files == 1) "1 file" else "$files files") + ", " + dev.skye.orcahandy.core.log.LogWords.size(bytes) +
            (if (from != null && to != null) ", $from to $to" else "") + "):"

    /** The whole report as one text: [top], then [heading] and every line of [log]. */
    fun full(top: String, heading: String, log: List<String>): String = buildString {
        append(top)
        append("\n\n")
        append(heading)
        for (line in log) {
            append('\n')
            append(Redact.text(line))
        }
    }

    /**
     * The lines a copied report keeps: OrcaHandy's own (tags starting "Orca" or "Cam"), every warning and error, the
     * log keeper's own lines and each kept line's continuation (a trace's frames). The file keeps every line.
     */
    fun forCopy(log: List<String>): List<String> {
        val out = ArrayList<String>(log.size)
        var keeping = false
        for (line in log) {
            val parsed = LogFiles.levelAndTag(line)
            keeping = if (parsed == null) keeping else parsed.first in "WEFA" || parsed.second.startsWith("Orca") || parsed.second.startsWith("Cam")
            if (keeping) out += line
        }
        return out
    }

    /**
     * For the clipboard: [top], then as much of the end of [log] as fits in [limit] characters, from the start of a
     * line, under a heading that says how many earlier lines were left out. [top] itself is never cut: the settings
     * are what a report is read by.
     */
    fun fitted(top: String, log: List<String>, limit: Int = COPY_LIMIT): String {
        val chosen = forCopy(log)
        val room = limit - top.length - 200
        val kept = ArrayDeque<String>()
        var used = 0
        for (line in chosen.asReversed()) {
            val clean = Redact.text(line)
            if (used + clean.length + 1 > room) break
            kept.addFirst(clean)
            used += clean.length + 1
        }
        val left = chosen.size - kept.size
        val heading = when {
            chosen.isEmpty() -> "Log: nothing kept yet."
            left == 0 -> "Log, OrcaHandy's own lines and every warning (${kept.size} lines; the file has every line):"
            else -> "Log, OrcaHandy's own lines and every warning, the last ${kept.size} ($left earlier ones left out; the file has every line):"
        }
        return buildString {
            append(top)
            append("\n\n")
            append(heading)
            kept.forEach { append('\n').append(it) }
        }
    }
}
