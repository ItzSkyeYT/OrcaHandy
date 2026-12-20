// The shared pieces behind the java.lang stand-ins (JavaLangDefaults.kt, one per app package).
package dev.skye.orcahandy.shim

import dev.skye.orcahandy.core.epochMillisNow
import dev.skye.orcahandy.core.fixed
import dev.skye.orcahandy.core.monotonicNanos
import kotlin.math.pow
import kotlin.math.roundToLong

open class JavaMath {
    val PI: Double = kotlin.math.PI
    val E: Double = kotlin.math.E

    /** Java rounds half up (towards positive infinity), not half even. */
    fun round(value: Float): Int = kotlin.math.floor(value + 0.5f).toInt()
    fun round(value: Double): Long = kotlin.math.floor(value + 0.5).toLong()
    fun exp(value: Double): Double = kotlin.math.exp(value)
    fun log(value: Double): Double = kotlin.math.ln(value)
    fun log10(value: Double): Double = kotlin.math.log10(value)
    fun pow(a: Double, b: Double): Double = a.pow(b)
    fun sqrt(value: Double): Double = kotlin.math.sqrt(value)
    fun cos(value: Double): Double = kotlin.math.cos(value)
    fun sin(value: Double): Double = kotlin.math.sin(value)
    fun tan(value: Double): Double = kotlin.math.tan(value)
    fun atan2(y: Double, x: Double): Double = kotlin.math.atan2(y, x)
    fun hypot(x: Double, y: Double): Double = kotlin.math.hypot(x, y)
    fun toRadians(degrees: Double): Double = degrees * 0.017453292519943295
    fun toDegrees(radians: Double): Double = radians * 57.29577951308232
    fun floor(value: Double): Double = kotlin.math.floor(value)
    fun ceil(value: Double): Double = kotlin.math.ceil(value)
    fun abs(value: Int): Int = kotlin.math.abs(value)
    fun abs(value: Long): Long = kotlin.math.abs(value)
    fun abs(value: Float): Float = kotlin.math.abs(value)
    fun abs(value: Double): Double = kotlin.math.abs(value)
    fun max(a: Int, b: Int): Int = kotlin.math.max(a, b)
    fun max(a: Long, b: Long): Long = kotlin.math.max(a, b)
    fun max(a: Float, b: Float): Float = kotlin.math.max(a, b)
    fun max(a: Double, b: Double): Double = kotlin.math.max(a, b)
    fun min(a: Int, b: Int): Int = kotlin.math.min(a, b)
    fun min(a: Long, b: Long): Long = kotlin.math.min(a, b)
    fun min(a: Float, b: Float): Float = kotlin.math.min(a, b)
    fun min(a: Double, b: Double): Double = kotlin.math.min(a, b)
    fun signum(value: Float): Float = kotlin.math.sign(value)
    fun signum(value: Double): Double = kotlin.math.sign(value)
    fun floorMod(a: Int, b: Int): Int = a.mod(b)
    fun floorMod(a: Long, b: Long): Long = a.mod(b)
    fun floorDiv(a: Int, b: Int): Int = kotlin.math.floor(a.toDouble() / b).toInt()
    fun floorDiv(a: Long, b: Long): Long = kotlin.math.floor(a.toDouble() / b).toLong()
}

open class JavaSystem {
    fun currentTimeMillis(): Long = epochMillisNow()
    fun nanoTime(): Long = monotonicNanos()
}

/** Java's printf, for the conversions OrcaHandy's screens use: %s %d %f %x %c %%, with flags, width and precision. */
fun javaFormat(format: String, args: Array<out Any?>): String {
    val out = StringBuilder()
    var i = 0
    var next = 0
    while (i < format.length) {
        val c = format[i++]
        if (c != '%') {
            out.append(c)
            continue
        }
        if (i < format.length && format[i] == '%') {
            out.append('%')
            i++
            continue
        }
        if (i < format.length && format[i] == 'n') {
            out.append('\n')
            i++
            continue
        }
        var zero = false
        var left = false
        var plus = false
        var group = false
        while (i < format.length && format[i] in "0-+ ,#") {
            when (format[i]) {
                '0' -> zero = true
                '-' -> left = true
                '+' -> plus = true
                ',' -> group = true
            }
            i++
        }
        var width = 0
        while (i < format.length && format[i].isDigit()) width = width * 10 + (format[i++] - '0')
        var precision = -1
        if (i < format.length && format[i] == '.') {
            i++
            precision = 0
            while (i < format.length && format[i].isDigit()) precision = precision * 10 + (format[i++] - '0')
        }
        val conversion = format[i++]
        val arg = args.getOrNull(next++)
        var text = when (conversion) {
            'd' -> (arg as Number).toLong().toString().let { if (group) grouped(it) else it }
            'f' -> (arg as Number).toDouble().fixed(if (precision < 0) 6 else precision)
            'x' -> (arg as Number).toLong().let { if (it < 0 && arg is Int) (it and 0xFFFFFFFFL) else it }.toString(16)
            'X' -> (arg as Number).toLong().let { if (it < 0 && arg is Int) (it and 0xFFFFFFFFL) else it }.toString(16).uppercase()
            'c' -> arg.toString()
            's', 'S' -> arg.toString().let { if (precision >= 0) it.take(precision) else it }.let { if (conversion == 'S') it.uppercase() else it }
            'b' -> (arg != null && arg != false).toString()
            'e' -> (arg as Number).toDouble().let { scientific(it, if (precision < 0) 6 else precision) }
            else -> arg.toString()
        }
        if (plus && conversion in "df" && !text.startsWith('-')) text = "+$text"
        if (text.length < width) {
            text = when {
                left -> text.padEnd(width)
                zero && conversion in "dfxXe" -> {
                    val sign = if (text.startsWith('-') || text.startsWith('+')) text.take(1) else ""
                    sign + text.drop(sign.length).padStart(width - sign.length, '0')
                }
                else -> text.padStart(width)
            }
        }
        out.append(text)
    }
    return out.toString()
}

private fun grouped(digits: String): String {
    val negative = digits.startsWith('-')
    val body = digits.removePrefix("-")
    val withCommas = body.reversed().chunked(3).joinToString(",").reversed()
    return if (negative) "-$withCommas" else withCommas
}

private fun scientific(value: Double, precision: Int): String {
    if (value == 0.0) return 0.0.fixed(precision) + "e+00"
    var exponent = kotlin.math.floor(kotlin.math.log10(kotlin.math.abs(value))).toInt()
    var mantissa = value / 10.0.pow(exponent.toDouble())
    if (kotlin.math.abs(mantissa.fixed(precision).toDouble()) >= 10.0) {
        mantissa /= 10
        exponent++
    }
    val sign = if (exponent < 0) "-" else "+"
    return mantissa.fixed(precision) + "e" + sign + kotlin.math.abs(exponent).toString().padStart(2, '0')
}

@Suppress("unused")
private fun Double.roundHalfUp(): Long = (this + 0.5).let { kotlin.math.floor(it) }.roundToLong()

/** kotlin.text.Charsets exists on the JVM only; on iOS everything is UTF-8 (all OrcaHandy uses). */
class Charset(val name: String) {
    override fun toString(): String = name
}

object JavaCharsets {
    val UTF_8 = Charset("UTF-8")
    val US_ASCII = Charset("US-ASCII")
    val ISO_8859_1 = Charset("ISO-8859-1")
}
