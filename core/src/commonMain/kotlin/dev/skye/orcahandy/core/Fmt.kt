package dev.skye.orcahandy.core

import kotlin.math.abs

// Shared stand-ins for String.format(Locale.ROOT, ...), so the core can be shared with OrcaHandy on iOS.
// They give exactly what the JVM gave, character for character (FmtTest compares them with String.format).

/**
 * `"%.Nf"` with Locale.ROOT. Java rounds half-up on the number's shortest decimal form (the digits of
 * Double.toString): 0.15 gives "0.2" and 2.675 gives "2.68", where C's printf says "0.1" and "2.67".
 */
fun Double.fixed(decimals: Int): String {
    require(decimals >= 0)
    if (isNaN()) return "NaN"
    if (isInfinite()) return if (this > 0) "Infinity" else "-Infinity"
    val negative = this < 0 || (this == 0.0 && 1.0 / this < 0)
    var text = abs(this).toString()
    var exponent = 0
    val e = text.indexOfFirst { it == 'E' || it == 'e' }
    if (e >= 0) {
        exponent = text.substring(e + 1).toInt()
        text = text.substring(0, e)
    }
    val dot = text.indexOf('.')
    val whole = if (dot >= 0) text.substring(0, dot) else text
    val fraction = if (dot >= 0) text.substring(dot + 1) else ""
    var digits = whole + fraction
    var point = whole.length + exponent // the decimal point sits after this many digits
    while (digits.length > 1 && digits[0] == '0') {
        digits = digits.substring(1)
        point--
    }
    // value × 10^decimals, rounded half-up, as a string of digits
    val keep = point + decimals
    val scaled: String = when {
        keep < 0 -> "0"
        keep >= digits.length -> digits + "0".repeat(keep - digits.length)
        else -> {
            val kept = digits.substring(0, keep).ifEmpty { "0" }
            if (digits[keep] >= '5') increment(kept) else kept
        }
    }
    val padded = scaled.trimStart('0').padStart(decimals + 1, '0')
    val integer = padded.substring(0, padded.length - decimals)
    val result = if (decimals == 0) integer else integer + "." + padded.substring(padded.length - decimals)
    return if (negative) "-$result" else result
}

/** `"%.Nf"` for a Float: Java widens it to a Double first, and so does this. */
fun Float.fixed(decimals: Int): String = toDouble().fixed(decimals)

private fun increment(number: String): String {
    val chars = number.toCharArray()
    var i = chars.size - 1
    while (i >= 0) {
        if (chars[i] == '9') {
            chars[i] = '0'
            i--
        } else {
            chars[i] = chars[i] + 1
            return chars.concatToString()
        }
    }
    return "1" + chars.concatToString()
}

/** `"%0Nd"`: at least [width] characters, zero-padded, the sign first. */
fun Int.zeroPadded(width: Int): String = toLong().zeroPadded(width)

fun Long.zeroPadded(width: Int): String {
    val digits = if (this < 0) (-(this + 1) + 1).toULong().toString() else toString()
    return if (this < 0) "-" + digits.padStart(width - 1, '0') else digits.padStart(width, '0')
}

/** `"%0Nx"` / `"%0NX"`: two's complement for negatives, as Java prints them for an Int. */
fun Int.hex(width: Int = 1, upper: Boolean = false): String =
    toUInt().toString(16).padStart(width, '0').let { if (upper) it.uppercase() else it }

fun Long.hex(width: Int = 1, upper: Boolean = false): String =
    toULong().toString(16).padStart(width, '0').let { if (upper) it.uppercase() else it }

/** `"%02x"` for a Byte: Java prints its 8 bits unsigned. */
fun Byte.hex(width: Int = 2, upper: Boolean = false): String = (toInt() and 0xFF).hex(width, upper)

/**
 * `BigDecimal(this).setScale(scale, HALF_UP).stripTrailingZeros().toPlainString()`: the number's exact binary
 * value (not its shortest decimal form) rounded half-up, without trailing zeros or an exponent.
 */
fun Double.exactPlain(scale: Int): String {
    require(isFinite()) { "not a finite number" }
    if (this == 0.0) return "0"
    val bits = toRawBits()
    val negative = bits < 0
    val exponentBits = ((bits ushr 52) and 0x7FF).toInt()
    val fraction = bits and 0xFFFFFFFFFFFFFL
    val mantissa = if (exponentBits == 0) fraction else fraction or (1L shl 52)
    val power = (if (exponentBits == 0) 1 else exponentBits) - 1075 // value = mantissa × 2^power
    // The exact value as decimal digits (least significant first) over 10^decimals.
    val digits = mantissa.toString().reversed().map { it - '0' }.toMutableList()
    var decimals = 0
    if (power >= 0) {
        repeat(power) { multiply(digits, 2) }
    } else {
        repeat(-power) { multiply(digits, 5) } // m × 2^-k = m × 5^k / 10^k
        decimals = -power
    }
    var text = digits.reversed().joinToString("").trimStart('0').ifEmpty { "0" }
    if (decimals > scale) {
        val drop = decimals - scale
        val padded = text.padStart(drop + 1, '0')
        val kept = padded.substring(0, padded.length - drop)
        text = if (padded[padded.length - drop] >= '5') increment(kept) else kept
        decimals = scale
    }
    val padded = text.padStart(decimals + 1, '0')
    val whole = padded.substring(0, padded.length - decimals).trimStart('0').ifEmpty { "0" }
    val part = padded.substring(padded.length - decimals).trimEnd('0')
    val plain = if (part.isEmpty()) whole else "$whole.$part"
    return if (negative && plain != "0") "-$plain" else plain
}

private fun multiply(digits: MutableList<Int>, by: Int) {
    var carry = 0
    for (i in digits.indices) {
        val v = digits[i] * by + carry
        digits[i] = v % 10
        carry = v / 10
    }
    while (carry > 0) {
        digits.add(carry % 10)
        carry /= 10
    }
}
