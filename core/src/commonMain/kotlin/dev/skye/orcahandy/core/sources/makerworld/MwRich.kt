package dev.skye.orcahandy.core.sources.makerworld

/**
 * A model's description as MakerWorld's editor writes it (HTML), in blocks the app draws itself: text with bold,
 * italics and links, headings, lists, pictures, tables of pictures, and MakerWorld's own boxes ("Membership" for a
 * commercial licence, "Boost me"). As plain text, unlike in Bambu Handy, the description lost its pictures, ran its
 * boxes together ("MembershipVisit this page…") and its links did nothing.
 */
sealed interface MwBlock {
    /** A paragraph, or a heading when [heading] is 1 to 6. */
    data class Text(val spans: List<MwSpan>, val heading: Int = 0) : MwBlock

    data class Bullets(val items: List<List<MwSpan>>, val numbered: Boolean = false) : MwBlock

    data class Picture(val url: String, val link: String? = null) : MwBlock

    /** A table, row by row; MakerWorld's designers mostly use them for grids of pictures linking to other models. */
    data class Table(val rows: List<List<MwCell>>) : MwBlock

    /** One of MakerWorld's boxes: [kind] "commercial" (its Membership box) or "boost". */
    data class Box(val kind: String, val title: String, val text: String) : MwBlock

    /** An empty paragraph: a little space. */
    data object Gap : MwBlock

    data object Rule : MwBlock
}

data class MwSpan(val text: String, val bold: Boolean = false, val italic: Boolean = false, val link: String? = null)

data class MwCell(val pictures: List<MwBlock.Picture>, val spans: List<MwSpan>)

object MwRich {
    private val TAG = Regex("""<(/?)([a-zA-Z][a-zA-Z0-9]*)([^>]*?)(/?)>""")
    private val COMMENT = Regex("""<!--.*?-->""", RegexOption.DOT_MATCHES_ALL)
    private val SKIPPED = Regex("""<(script|style)[^>]*>.*?</\1>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val BLOCKS = setOf("p", "div", "blockquote", "figcaption", "pre", "section", "article", "header", "footer")

    /** The blocks of [html]; plain text without tags comes back as paragraphs. Never throws. */
    fun parse(html: String): List<MwBlock> = runCatching { Builder().apply { run(html) }.done() }.getOrElse {
        listOf(MwBlock.Text(listOf(MwSpan(decode(html.replace(Regex("<[^>]*>"), " ")).trim()))))
    }

    /** A MakerWorld model's id in a link ("https://makerworld.com/en/models/1784801-a-10…"), null for anything else. */
    fun modelId(url: String): Long? =
        Regex("""^https?://(?:www\.)?makerworld\.com(?:\.cn)?/(?:[a-z]{2}(?:-[A-Za-z]{2})?/)?models/(\d+)""")
            .find(url.trim())?.groupValues?.get(1)?.toLongOrNull()

    /** The plain text of [spans], for copying or a length check. */
    fun plain(spans: List<MwSpan>): String = spans.joinToString("") { it.text }

    private class Builder {
        val blocks = mutableListOf<MwBlock>()
        var spans = mutableListOf<MwSpan>()
        var heading = 0
        var bold = 0
        var italic = 0
        val links = ArrayDeque<String?>()

        // A list being read: its items so far, the one open now.
        var list: MutableList<List<MwSpan>>? = null
        var numbered = false
        var inItem = false

        // A table being read.
        var rows: MutableList<MutableList<MwCell>>? = null
        var row: MutableList<MwCell>? = null
        var cellPictures: MutableList<MwBlock.Picture>? = null

        // One of MakerWorld's boxes being read: its kind, then its title and text.
        var box: String? = null
        var boxPart = ""
        val boxTitle = StringBuilder()
        val boxText = StringBuilder()

        fun run(html: String) {
            val clean = SKIPPED.replace(COMMENT.replace(html, ""), "")
            var at = 0
            for (m in TAG.findAll(clean)) {
                if (m.range.first > at) text(clean.substring(at, m.range.first))
                at = m.range.last + 1
                val closing = m.groupValues[1] == "/"
                val name = m.groupValues[2].lowercase()
                val attrs = m.groupValues[3]
                if (closing) close(name) else open(name, attrs, selfClosing = m.groupValues[4] == "/")
            }
            if (at < clean.length) text(clean.substring(at))
        }

        fun done(): List<MwBlock> {
            endText()
            list?.let { endList() }
            rows?.let { endTable() }
            // Gaps only between things: none twice, none first or last, none next to a heading's own space.
            val out = mutableListOf<MwBlock>()
            for (b in blocks) {
                if (b == MwBlock.Gap && (out.isEmpty() || out.last() == MwBlock.Gap)) continue
                out += b
            }
            while (out.lastOrNull() == MwBlock.Gap) out.removeAt(out.lastIndex)
            return out
        }

        fun open(name: String, attrs: String, selfClosing: Boolean) {
            when {
                box != null -> when (name) {
                    "boosttitle", "commercialtitle" -> boxPart = "title"
                    "boostcontent", "commercialcontent" -> boxPart = "text"
                    "br" -> if (boxPart == "text") boxText.append('\n')
                }
                name == "boostme" || name == "commercialme" -> {
                    endText()
                    box = if (name == "boostme") "boost" else "commercial"
                    boxPart = ""
                    boxTitle.clear(); boxText.clear()
                }
                name == "br" -> add("\n")
                name == "strong" || name == "b" -> bold++
                name == "em" || name == "i" -> italic++
                name == "a" -> links.addLast(web(attr(attrs, "href")))
                name == "img" -> web(attr(attrs, "src"))?.let { src ->
                    val picture = MwBlock.Picture(src, links.lastOrNull { it != null })
                    val cell = cellPictures
                    if (cell != null) cell += picture else { endText(); blocks += picture }
                }
                name == "hr" -> { endText(); blocks += MwBlock.Rule }
                name.length == 2 && name[0] == 'h' && name[1] in '1'..'6' -> { endText(); heading = name[1] - '0' }
                name == "ul" || name == "ol" -> {
                    endText()
                    if (list == null) { list = mutableListOf(); numbered = name == "ol" }
                }
                name == "li" -> { endItem(); inItem = true }
                name == "table" -> { endText(); if (rows == null) rows = mutableListOf() }
                name == "tr" -> { endRow(); row = mutableListOf() }
                name == "td" || name == "th" -> { endCell(); cellPictures = mutableListOf() }
                name in BLOCKS -> endText()
            }
            if (selfClosing && name != "img" && name != "br" && name != "hr") close(name)
        }

        fun close(name: String) {
            when {
                box != null -> when (name) {
                    "boostme", "commercialme" -> {
                        blocks += MwBlock.Box(box!!, tidy(boxTitle.toString()), tidy(boxText.toString()))
                        box = null
                    }
                    "boosttitle", "commercialtitle", "boostcontent", "commercialcontent" -> boxPart = ""
                }
                name == "strong" || name == "b" -> bold = (bold - 1).coerceAtLeast(0)
                name == "em" || name == "i" -> italic = (italic - 1).coerceAtLeast(0)
                name == "a" -> links.removeLastOrNull()
                name.length == 2 && name[0] == 'h' && name[1] in '1'..'6' -> { endText(); heading = 0 }
                name == "li" -> endItem()
                name == "ul" || name == "ol" -> endList()
                name == "td" || name == "th" -> endCell()
                name == "tr" -> endRow()
                name == "table" -> endTable()
                name == "p" -> endText(gapIfEmpty = true)
                name in BLOCKS -> endText()
            }
        }

        fun text(raw: String) {
            if (box != null) {
                val t = decode(raw)
                when (boxPart) {
                    "title" -> boxTitle.append(t)
                    "text" -> boxText.append(t)
                }
                return
            }
            if (raw.isEmpty()) return
            add(decode(raw).replace(Regex("[ \\t\\r\\n]+"), " "))
        }

        fun add(t: String) {
            if (t.isEmpty()) return
            val span = MwSpan(t, bold > 0, italic > 0, links.lastOrNull { it != null })
            val last = spans.lastOrNull()
            if (last != null && last.bold == span.bold && last.italic == span.italic && last.link == span.link) {
                spans[spans.lastIndex] = last.copy(text = last.text + t)
            } else {
                spans += span
            }
        }

        /** The text read since the last block, as a paragraph or heading (or a list item's, a cell's: see those). */
        fun endText(gapIfEmpty: Boolean = false) {
            if (cellPictures != null || inItem) return
            val s = trim(spans)
            spans = mutableListOf()
            when {
                s.isNotEmpty() -> blocks += MwBlock.Text(s, heading)
                // "<p>&nbsp;</p>": the designer's own blank line.
                gapIfEmpty -> blocks += MwBlock.Gap
            }
        }

        fun endItem() {
            if (!inItem) return
            inItem = false
            val s = trim(spans)
            spans = mutableListOf()
            if (s.isNotEmpty()) (list ?: mutableListOf<List<MwSpan>>().also { list = it }) += s
        }

        fun endList() {
            endItem()
            val items = list ?: return
            list = null
            if (items.isNotEmpty()) blocks += MwBlock.Bullets(items, numbered)
        }

        fun endCell() {
            val pictures = cellPictures ?: return
            cellPictures = null
            val s = trim(spans)
            spans = mutableListOf()
            (row ?: mutableListOf<MwCell>().also { row = it }) += MwCell(pictures, s)
        }

        fun endRow() {
            endCell()
            val r = row ?: return
            row = null
            if (r.isNotEmpty()) (rows ?: mutableListOf<MutableList<MwCell>>().also { rows = it }) += r
        }

        fun endTable() {
            endRow()
            val all = rows ?: return
            rows = null
            if (all.isEmpty()) return
            // A table of one cell, or of one column, is just its contents in order.
            if (all.all { it.size == 1 }) {
                for (r in all) for (c in r) {
                    c.pictures.forEach { blocks += it }
                    if (c.spans.isNotEmpty()) blocks += MwBlock.Text(c.spans)
                }
            } else {
                blocks += MwBlock.Table(all)
            }
        }

        fun trim(spans: List<MwSpan>): List<MwSpan> {
            if (spans.isEmpty()) return spans
            val out = spans.toMutableList()
            // Spaces at the ends (including the "&nbsp;" a blank paragraph is made of) go; line breaks inside stay.
            out[0] = out[0].copy(text = out[0].text.trimStart(' ', ' ', '\n'))
            out[out.lastIndex] = out[out.lastIndex].copy(text = out[out.lastIndex].text.trimEnd(' ', ' ', '\n'))
            return out.filter { it.text.isNotEmpty() }.takeIf { s -> s.any { it.text.isNotBlank() } }.orEmpty()
        }

        fun tidy(text: String): String = text.replace(Regex("[ \\t\\r]+"), " ").lines().joinToString("\n") { it.trim() }.trim()
    }

    /** An address the app can open: http(s), "//host/…" as https; anything else (anchors, data:) is dropped. */
    private fun web(url: String?): String? = when {
        url == null -> null
        url.startsWith("//") -> "https:$url"
        url.startsWith("http://") || url.startsWith("https://") -> url
        else -> null
    }

    private fun attr(attrs: String, name: String): String? =
        Regex("""\b$name\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>]+))""", RegexOption.IGNORE_CASE).find(attrs)
            ?.let { m -> m.groupValues.drop(1).firstOrNull { it.isNotEmpty() } }?.let(::decode)?.trim()

    /** HTML's character references: the named ones the editor writes, and any number. */
    internal fun decode(text: String): String {
        if ('&' !in text) return text
        return Regex("""&(#x[0-9a-fA-F]+|#[0-9]+|[a-zA-Z]+);""").replace(text) { m ->
            val ref = m.groupValues[1]
            when {
                ref.startsWith("#x") || ref.startsWith("#X") -> ref.drop(2).toIntOrNull(16)?.let(::codePoint) ?: m.value
                ref.startsWith("#") -> ref.drop(1).toIntOrNull()?.let(::codePoint) ?: m.value
                else -> NAMED[ref] ?: m.value
            }
        }
    }

    private fun codePoint(cp: Int): String = when {
        cp in 0..0xFFFF -> cp.toChar().toString()
        cp in 0x10000..0x10FFFF -> {
            val v = cp - 0x10000
            charArrayOf((0xD800 + (v shr 10)).toChar(), (0xDC00 + (v and 0x3FF)).toChar()).concatToString()
        }
        else -> ""
    }

    private val NAMED = mapOf(
        "nbsp" to " ", "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "#39" to "'",
        "ldquo" to "“", "rdquo" to "”", "lsquo" to "‘", "rsquo" to "’", "hellip" to "…",
        "mdash" to "—", "ndash" to "–", "deg" to "°", "times" to "×", "copy" to "©",
        "reg" to "®", "trade" to "™", "euro" to "€", "bull" to "•", "middot" to "·",
    )
}
