// java.time.temporal stand-ins (see JavaTime.kt).
package java.time.temporal

import java.time.LocalDate
import java.time.ZonedDateTime

enum class ChronoUnit {
    DAYS, WEEKS;

    fun between(a: LocalDate, b: LocalDate): Long = when (this) {
        DAYS -> java.time.daysBetween(a, b)
        WEEKS -> java.time.daysBetween(a, b) / 7
    }

    fun between(a: ZonedDateTime, b: ZonedDateTime): Long = between(a.toLocalDate(), b.toLocalDate())
}
