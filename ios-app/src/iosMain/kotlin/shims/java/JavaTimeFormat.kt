// java.time.format and java.time.temporal stand-ins (see JavaTime.kt).
package java.time.format

import java.time.LocalDate
import java.time.ZonedDateTime

enum class FormatStyle { FULL, LONG, MEDIUM, SHORT }

enum class TextStyle { FULL, SHORT, NARROW }

/** Patterns made of d, dd, M, MM, MMM, MMMM, yy, yyyy, H, HH, mm, ss, E, EEE, EEEE and quoted text. */
class DateTimeFormatter private constructor(private val pattern: String) {
    fun withLocale(@Suppress("UNUSED_PARAMETER") locale: java.util.Locale): DateTimeFormatter = this
    fun withZone(@Suppress("UNUSED_PARAMETER") zone: java.time.ZoneId): DateTimeFormatter = this

    fun format(time: ZonedDateTime): String = render(time.year, time.monthValue, time.dayOfMonth, time.hour, time.minute, time.local.second, time.dayOfWeek.ordinal)

    internal fun formatDate(date: LocalDate): String = render(date.year, date.monthValue, date.dayOfMonth, 0, 0, 0, date.dayOfWeek.ordinal)

    fun format(temporal: Any): String = when (temporal) {
        is ZonedDateTime -> format(temporal)
        is LocalDate -> formatDate(temporal)
        else -> temporal.toString()
    }

    private fun render(year: Int, month: Int, day: Int, hour: Int, minute: Int, second: Int, weekday: Int): String {
        val out = StringBuilder()
        var i = 0
        while (i < pattern.length) {
            val c = pattern[i]
            if (c == '\'') {
                val end = pattern.indexOf('\'', i + 1).let { if (it < 0) pattern.length else it }
                out.append(pattern, i + 1, end)
                i = end + 1
                continue
            }
            var n = 1
            while (i + n < pattern.length && pattern[i + n] == c) n++
            when (c) {
                'd' -> out.append(day.toString().padStart(n, '0'))
                'M' -> out.append(
                    when {
                        n >= 4 -> MONTHS[month - 1]
                        n == 3 -> MONTHS[month - 1].take(3)
                        else -> month.toString().padStart(n, '0')
                    },
                )
                'y', 'u' -> out.append(if (n == 2) (year % 100).toString().padStart(2, '0') else year.toString())
                'H' -> out.append(hour.toString().padStart(n, '0'))
                'h' -> out.append(((hour + 11) % 12 + 1).toString().padStart(n, '0'))
                'a' -> out.append(if (hour < 12) "AM" else "PM")
                'm' -> out.append(minute.toString().padStart(n, '0'))
                's' -> out.append(second.toString().padStart(n, '0'))
                'E' -> out.append(if (n >= 4) DAYS[weekday] else DAYS[weekday].take(3))
                else -> out.append(c.toString().repeat(n))
            }
            i += n
        }
        return out.toString()
    }

    companion object {
        private val MONTHS = listOf("January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December")
        private val DAYS = listOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday")

        fun ofPattern(pattern: String): DateTimeFormatter = DateTimeFormatter(pattern)
        fun ofPattern(pattern: String, @Suppress("UNUSED_PARAMETER") locale: java.util.Locale): DateTimeFormatter = DateTimeFormatter(pattern)

        /** The phone's short time: 24-hour. */
        fun ofLocalizedTime(@Suppress("UNUSED_PARAMETER") style: FormatStyle): DateTimeFormatter = DateTimeFormatter("HH:mm")
        fun ofLocalizedDate(style: FormatStyle): DateTimeFormatter = DateTimeFormatter(if (style == FormatStyle.SHORT) "dd/MM/yyyy" else "d MMM yyyy")
        fun ofLocalizedDateTime(style: FormatStyle): DateTimeFormatter = DateTimeFormatter(if (style == FormatStyle.SHORT) "dd/MM/yyyy HH:mm" else "d MMM yyyy HH:mm")
    }
}
