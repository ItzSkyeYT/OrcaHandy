package dev.skye.orcahandy.core

/**
 * Minimal JSON tree used only at the bridge boundary. It never leaves this
 * module: decoded envelopes are mapped to typed [GatewayEvent] values before
 * anything else sees them.
 */
internal sealed interface JsonValue {
    data class Obj(val fields: Map<String, JsonValue>) : JsonValue
    data class Arr(val items: List<JsonValue>) : JsonValue
    data class Str(val value: String) : JsonValue
    data class Bool(val value: Boolean) : JsonValue
    data object Null : JsonValue

    /** Keeps the literal text so integer checks are exact (no float rounding). */
    data class Num(val literal: String) : JsonValue {
        /** The value of a plain integer literal, or null for fractions, exponents, or overflow. */
        fun asLongOrNull(): Long? =
            if (literal.any { it == '.' || it == 'e' || it == 'E' }) null else literal.toLongOrNull()
    }
}

/**
 * Strict RFC 8259 parser with the same rejections as tools/gateway_protocol.py:
 * duplicate keys at any level, NaN/Infinity, raw control characters in
 * strings, trailing data, and nesting deeper than [maxDepth] containers.
 *
 * Error messages describe the fault and position only; they never quote the
 * input, which may contain values that must not reach logs.
 */
internal class StrictJsonParser private constructor(
    private val text: String,
    private val maxDepth: Int,
) {
    private var index = 0

    companion object {
        fun parse(text: String, maxDepth: Int): JsonValue {
            require(maxDepth >= 1) { "maxDepth must be at least 1" }
            return StrictJsonParser(text, maxDepth).parseDocument()
        }
    }

    private fun parseDocument(): JsonValue {
        skipWhitespace()
        val value = parseValue(depth = 0)
        skipWhitespace()
        if (index != text.length) invalid("extra data")
        return value
    }

    private fun parseValue(depth: Int): JsonValue {
        if (index >= text.length) invalid("unexpected end of input")
        val c = text[index]
        return when {
            c == '{' -> parseObject(depth + 1)
            c == '[' -> parseArray(depth + 1)
            c == '"' -> JsonValue.Str(parseString())
            c == 't' -> keyword("true", JsonValue.Bool(true))
            c == 'f' -> keyword("false", JsonValue.Bool(false))
            c == 'n' -> keyword("null", JsonValue.Null)
            text.startsWith("NaN", index) || text.startsWith("Infinity", index) ||
                text.startsWith("-Infinity", index) -> throw GatewayProtocolException("non-standard number")
            c == '-' || c in '0'..'9' -> parseNumber()
            else -> invalid("unexpected character")
        }
    }

    private fun parseObject(depth: Int): JsonValue.Obj {
        enter(depth)
        index++ // '{'
        // Pairs are collected first and checked for duplicates when the object
        // closes, matching Python's object_pairs_hook so both report the same
        // first fault.
        val pairs = mutableListOf<Pair<String, JsonValue>>()
        skipWhitespace()
        if (peek() == '}') {
            index++
            return JsonValue.Obj(emptyMap())
        }
        while (true) {
            skipWhitespace()
            if (peek() != '"') invalid("expected an object key")
            val key = parseString()
            skipWhitespace()
            expect(':')
            skipWhitespace()
            pairs += key to parseValue(depth)
            skipWhitespace()
            when (peek()) {
                ',' -> index++
                '}' -> {
                    index++
                    break
                }
                else -> invalid("expected ',' or '}'")
            }
        }
        val fields = LinkedHashMap<String, JsonValue>(pairs.size)
        for ((key, value) in pairs) {
            if (fields.put(key, value) != null) throw GatewayProtocolException("duplicate object key")
        }
        return JsonValue.Obj(fields)
    }

    private fun parseArray(depth: Int): JsonValue.Arr {
        enter(depth)
        index++ // '['
        val items = mutableListOf<JsonValue>()
        skipWhitespace()
        if (peek() == ']') {
            index++
            return JsonValue.Arr(items)
        }
        while (true) {
            skipWhitespace()
            items += parseValue(depth)
            skipWhitespace()
            when (peek()) {
                ',' -> index++
                ']' -> {
                    index++
                    return JsonValue.Arr(items)
                }
                else -> invalid("expected ',' or ']'")
            }
        }
    }

    private fun parseString(): String {
        index++ // opening quote
        val out = StringBuilder()
        while (true) {
            if (index >= text.length) invalid("unterminated string")
            val c = text[index++]
            when {
                c == '"' -> return out.toString()
                c == '\\' -> out.append(parseEscape())
                c < ' ' -> invalid("control character in string")
                else -> out.append(c)
            }
        }
    }

    private fun parseEscape(): Char {
        if (index >= text.length) invalid("unterminated string")
        return when (text[index++]) {
            '"' -> '"'
            '\\' -> '\\'
            '/' -> '/'
            'b' -> '\b'
            'f' -> '\u000C'
            'n' -> '\n'
            'r' -> '\r'
            't' -> '\t'
            'u' -> {
                if (index + 4 > text.length) invalid("truncated unicode escape")
                var code = 0
                repeat(4) {
                    val digit = (text[index++].digitToIntOrNull(16) ?: -1)
                    if (digit < 0) invalid("bad unicode escape")
                    code = code * 16 + digit
                }
                code.toChar()
            }
            else -> invalid("bad escape")
        }
    }

    private fun parseNumber(): JsonValue.Num {
        val start = index
        if (peek() == '-') index++
        when (peek()) {
            '0' -> index++
            in '1'..'9' -> skipDigits()
            else -> invalid("bad number")
        }
        if (peek() == '.') {
            index++
            if (peek() !in '0'..'9') invalid("bad number")
            skipDigits()
        }
        if (peek() == 'e' || peek() == 'E') {
            index++
            if (peek() == '+' || peek() == '-') index++
            if (peek() !in '0'..'9') invalid("bad number")
            skipDigits()
        }
        return JsonValue.Num(text.substring(start, index))
    }

    private fun skipDigits() {
        while (peek() in '0'..'9') index++
    }

    private fun <T : JsonValue> keyword(word: String, value: T): T {
        if (!text.startsWith(word, index)) invalid("unexpected character")
        index += word.length
        return value
    }

    private fun enter(depth: Int) {
        if (depth > maxDepth) throw GatewayProtocolException("nesting too deep")
    }

    private fun expect(c: Char) {
        if (peek() != c) invalid("expected '$c'")
        index++
    }

    /** Returns the current character, or NUL at the end of input (never valid there). */
    private fun peek(): Char = if (index < text.length) text[index] else '\u0000'

    private fun skipWhitespace() {
        while (index < text.length && text[index].let { it == ' ' || it == '\t' || it == '\n' || it == '\r' }) {
            index++
        }
    }

    private fun invalid(problem: String): Nothing =
        throw GatewayProtocolException("invalid JSON: $problem at offset $index")
}
