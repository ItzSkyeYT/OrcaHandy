package dev.skye.orcahandy.core.lan

/** An element read by [MiniXml]: its name, its attributes and its child elements (text is not kept). */
internal class XmlElement(val name: String, val attributes: Map<String, String>, val children: List<XmlElement>) {
    /** Like DOM's getAttribute: "" when there is none. */
    fun attribute(name: String): String = attributes[name] ?: ""

    /** Like DOM's getElementsByTagName on the document: every element called [name], this one included, in document order. */
    fun elementsNamed(name: String): List<XmlElement> {
        val out = ArrayList<XmlElement>()
        val stack = ArrayDeque<XmlElement>()
        stack.addLast(this)
        while (stack.isNotEmpty()) {
            val element = stack.removeLast()
            if (element.name == name) out += element
            for (i in element.children.indices.reversed()) stack.addLast(element.children[i])
        }
        return out
    }
}

internal class XmlException(message: String) : IllegalArgumentException(message)

/**
 * Well-formed XML 1.0 from files off a printer, for shared code (shared core, 12 Dec), standing in for DOM set up
 * as PrintFileDetails had it: a DOCTYPE is refused, so there are no entities but the five built-in ones and
 * character references, and nothing outside the file is ever read. UTF-8 only (Bambu Studio writes nothing else).
 * Anything not well-formed is an [XmlException], where DOM threw too; MiniXmlTest compares the two on thousands of
 * broken and mutated files. Names follow Java's older rules (see nameStart). Reads without recursion, so no nesting depth can overflow the stack.
 */
internal object MiniXml {
    fun parse(bytes: ByteArray): XmlElement {
        val text = try {
            bytes.decodeToString(throwOnInvalidSequence = true)
        } catch (bad: CharacterCodingException) {
            throw XmlException("not UTF-8")
        }
        return Reader(text).document()
    }

    private class Open(val name: String, val attributes: Map<String, String>) {
        val children = ArrayList<XmlElement>()
    }

    private class Reader(private val s: String) {
        private var i = 0

        fun document(): XmlElement {
            if (s.startsWith('﻿')) i = 1
            if (s.startsWith("<?xml", i) && i + 5 < s.length && isSpace(s[i + 5])) declaration()
            misc()
            if (s.startsWith("<!DOCTYPE", i)) fail("a DOCTYPE")
            if (i >= s.length || s[i] != '<') fail("no root element")
            val root = elements()
            misc()
            if (i != s.length) fail("content after the root element")
            return root
        }

        /** The root element and everything in it, with an explicit stack of open elements. */
        private fun elements(): XmlElement {
            val open = ArrayList<Open>()
            var root: XmlElement? = null
            fun finished(element: XmlElement) {
                if (open.isEmpty()) root = element else open.last().children += element
            }
            startTag(open, ::finished)
            while (open.isNotEmpty()) {
                if (i >= s.length) fail("unclosed <${open.last().name}>")
                when {
                    s.startsWith("</", i) -> {
                        i += 2
                        val name = name()
                        skipSpace()
                        expect('>')
                        val top = open.removeAt(open.size - 1)
                        if (name != top.name) fail("</$name> closes <${top.name}>")
                        finished(XmlElement(top.name, top.attributes, top.children))
                    }
                    s.startsWith("<!--", i) -> comment()
                    s.startsWith("<![CDATA[", i) -> {
                        val end = s.indexOf("]]>", i + 9)
                        if (end < 0) fail("unclosed CDATA")
                        checkChars(i + 9, end)
                        i = end + 3
                    }
                    s.startsWith("<?", i) -> pi()
                    s.startsWith("<!", i) -> fail("markup declaration in content")
                    s[i] == '<' -> startTag(open, ::finished)
                    s[i] == '&' -> reference()
                    else -> {
                        if (s.startsWith("]]>", i)) fail("]]> in text")
                        checkChar(i)
                        i++
                    }
                }
            }
            return root ?: fail("no root element")
        }

        private fun startTag(open: MutableList<Open>, finished: (XmlElement) -> Unit) {
            expect('<')
            val name = name()
            val attributes = LinkedHashMap<String, String>()
            while (true) {
                val spaced = skipSpace()
                if (s.startsWith("/>", i)) {
                    i += 2
                    finished(XmlElement(name, attributes, emptyList()))
                    return
                }
                if (i < s.length && s[i] == '>') {
                    i++
                    open += Open(name, attributes)
                    return
                }
                if (!spaced) fail("no space before an attribute")
                val key = name()
                skipSpace()
                expect('=')
                skipSpace()
                if (attributes.put(key, attributeValue()) != null) fail("attribute $key twice")
            }
        }

        /** The value with XML's normalisation: tabs and line ends become spaces, references are replaced. */
        private fun attributeValue(): String {
            if (i >= s.length || (s[i] != '"' && s[i] != '\'')) fail("an attribute value without quotes")
            val quote = s[i++]
            val out = StringBuilder()
            while (true) {
                if (i >= s.length) fail("unclosed attribute value")
                val c = s[i]
                when {
                    c == quote -> { i++; return out.toString() }
                    c == '<' -> fail("< in an attribute value")
                    c == '&' -> out.append(reference())
                    c == '\r' -> { out.append(' '); i++; if (i < s.length && s[i] == '\n') i++ }
                    c == '\n' || c == '\t' -> { out.append(' '); i++ }
                    else -> { checkChar(i); out.append(c); i++ }
                }
            }
        }

        /** `&lt;` and the other four, or `&#N;` / `&#xH;`: the text it stands for. */
        private fun reference(): String {
            expect('&')
            if (i < s.length && s[i] == '#') {
                i++
                val hex = i < s.length && s[i] == 'x'
                if (hex) i++
                val start = i
                while (i < s.length && s[i] != ';') i++
                if (i >= s.length || i == start) fail("a broken character reference")
                val digits = s.substring(start, i)
                i++
                val ok = digits.all { if (hex) it.digitToIntOrNull(16) != null else it in '0'..'9' }
                val code = if (ok && digits.length <= 8) digits.toLong(if (hex) 16 else 10) else -1L
                if (!legal(code)) fail("&#$digits; is not a character")
                return codePointText(code.toInt())
            }
            val name = name()
            expect(';')
            return when (name) {
                "lt" -> "<"
                "gt" -> ">"
                "amp" -> "&"
                "quot" -> "\""
                "apos" -> "'"
                else -> fail("&$name; is not defined")
            }
        }

        private fun declaration() {
            i += 5
            val pseudo = ArrayList<Pair<String, String>>()
            while (true) {
                val spaced = skipSpace()
                if (s.startsWith("?>", i)) { i += 2; break }
                if (!spaced) fail("no space in the XML declaration")
                val key = name()
                skipSpace()
                expect('=')
                skipSpace()
                if (i >= s.length || (s[i] != '"' && s[i] != '\'')) fail("unquoted value in the XML declaration")
                val quote = s[i++]
                val end = s.indexOf(quote, i)
                if (end < 0) fail("unclosed XML declaration")
                pseudo += key to s.substring(i, end)
                i = end + 1
            }
            val keys = pseudo.map { it.first }
            val allowed = listOf(listOf("version"), listOf("version", "encoding"), listOf("version", "standalone"),
                listOf("version", "encoding", "standalone"))
            if (keys !in allowed) fail("XML declaration with $keys")
            val values = pseudo.toMap()
            if (values["version"] != "1.0" && values["version"] != "1.1") fail("XML version ${values["version"]}")
            values["encoding"]?.let { if (!it.equals("UTF-8", ignoreCase = true) && !it.equals("UTF8", ignoreCase = true)) fail("encoding $it") }
            values["standalone"]?.let { if (it != "yes" && it != "no") fail("standalone=$it") }
        }

        /** Comments, processing instructions and white space, before or after the root element. */
        private fun misc() {
            while (true) {
                skipSpace()
                when {
                    s.startsWith("<!--", i) -> comment()
                    s.startsWith("<?", i) -> pi()
                    else -> return
                }
            }
        }

        private fun comment() {
            i += 4
            val end = s.indexOf("--", i)
            if (end < 0) fail("unclosed comment")
            if (end + 2 >= s.length || s[end + 2] != '>') fail("-- inside a comment")
            checkChars(i, end)
            i = end + 3
        }

        private fun pi() {
            i += 2
            val target = name()
            if (target.equals("xml", ignoreCase = true)) fail("<?xml?> not at the start")
            val end = s.indexOf("?>", i)
            if (end < 0) fail("unclosed processing instruction")
            if (end != i && !isSpace(s[i])) fail("processing instruction target $target runs on")
            checkChars(i, end)
            i = end + 2
        }

        private fun name(): String {
            val start = i
            if (i >= s.length || !nameStart(codePointAt(i))) fail("a name was expected")
            i += charCount(codePointAt(i))
            while (i < s.length && nameChar(codePointAt(i))) i += charCount(codePointAt(i))
            return s.substring(start, i)
        }

        private fun skipSpace(): Boolean {
            val start = i
            while (i < s.length && isSpace(s[i])) i++
            return i > start
        }

        private fun expect(c: Char) {
            if (i >= s.length || s[i] != c) fail("'$c' was expected")
            i++
        }

        private fun checkChars(from: Int, to: Int) {
            var k = from
            while (k < to) {
                checkChar(k)
                k++
            }
        }

        /** Characters XML allows; a surrogate pair is a character above U+FFFF (strict UTF-8 never leaves one alone). */
        private fun checkChar(at: Int) {
            val c = s[at].code
            if (c in 0xD800..0xDFFF) return
            if (!legal(c.toLong())) fail("character U+${c.toString(16)} is not allowed")
        }

        private fun codePointAt(at: Int): Int {
            val c = s[at]
            if (c.isHighSurrogate() && at + 1 < s.length && s[at + 1].isLowSurrogate()) {
                return 0x10000 + ((c.code - 0xD800) shl 10) + (s[at + 1].code - 0xDC00)
            }
            return c.code
        }

        private fun fail(why: String): Nothing = throw XmlException("$why at $i")
    }

    private fun isSpace(c: Char) = c == ' ' || c == '\t' || c == '\n' || c == '\r'

    private fun legal(code: Long): Boolean = code == 0x9L || code == 0xAL || code == 0xDL ||
        code in 0x20L..0xD7FFL || code in 0xE000L..0xFFFDL || code in 0x10000L..0x10FFFFL

    private fun charCount(codePoint: Int) = if (codePoint >= 0x10000) 2 else 1

    private fun codePointText(code: Int): String =
        if (code < 0x10000) code.toChar().toString()
        else charArrayOf((0xD800 + ((code - 0x10000) shr 10)).toChar(), (0xDC00 + ((code - 0x10000) and 0x3FF)).toChar()).concatToString()

    // Names as Java's own parser takes them (XML 1.0 before the fifth edition): ASCII as the standard says, and
    // beyond ASCII only letters (plus digits and combining marks after the first), nothing above U+FFFF. Stricter
    // than the fifth edition, which allows e.g. U+FEFF; Bambu Studio writes ASCII names only.
    private fun nameStart(c: Int): Boolean = c == ':'.code || c == '_'.code || c in 'A'.code..'Z'.code ||
        c in 'a'.code..'z'.code || (c in 0x80..0xFFFF && c.toChar().isLetter())

    private fun nameChar(c: Int): Boolean = nameStart(c) || c == '-'.code || c == '.'.code ||
        c in '0'.code..'9'.code || c == 0xB7 ||
        (c in 0x80..0xFFFF && (c.toChar().isLetterOrDigit() || c.toChar().category in NAME_MARKS))

    private val NAME_MARKS = setOf(CharCategory.NON_SPACING_MARK, CharCategory.COMBINING_SPACING_MARK)
}
