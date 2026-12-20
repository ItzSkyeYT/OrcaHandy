@file:OptIn(kotlin.time.ExperimentalTime::class)

// The slice of java.time Android's screens use (finish times, "Mon 09:00", print history dates), on
// kotlinx-datetime and the phone's time zone. English names, as the app's text is English. (OrcaHandy on iOS.)
package java.time

import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.daysUntil
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlinx.datetime.todayIn
import kotlinx.datetime.isoDayNumber
import kotlinx.datetime.number
import kotlin.time.Clock
import kotlin.time.Instant as KInstant

class ZoneId private constructor(internal val zone: TimeZone) {
    val id: String get() = zone.id
    override fun equals(other: Any?): Boolean = other is ZoneId && other.zone == zone
    override fun hashCode(): Int = zone.hashCode()
    override fun toString(): String = zone.id

    companion object {
        fun systemDefault(): ZoneId = ZoneId(TimeZone.currentSystemDefault())
        fun of(id: String): ZoneId = ZoneId(TimeZone.of(id))
    }
}

class Instant private constructor(internal val instant: KInstant) : Comparable<Instant> {
    fun toEpochMilli(): Long = instant.toEpochMilliseconds()
    val epochSecond: Long get() = instant.epochSeconds
    fun atZone(zone: ZoneId): ZonedDateTime = ZonedDateTime(instant, zone)
    fun plusSeconds(seconds: Long): Instant = Instant(instant + kotlin.time.Duration.parse("${seconds}s"))
    fun plusMillis(ms: Long): Instant = Instant(KInstant.fromEpochMilliseconds(instant.toEpochMilliseconds() + ms))
    override fun compareTo(other: Instant): Int = instant.compareTo(other.instant)
    override fun toString(): String = instant.toString()

    companion object {
        fun ofEpochMilli(ms: Long): Instant = Instant(KInstant.fromEpochMilliseconds(ms))
        fun ofEpochSecond(seconds: Long): Instant = Instant(KInstant.fromEpochSeconds(seconds))
        fun now(): Instant = Instant(Clock.System.now())
    }
}

class ZonedDateTime internal constructor(internal val instant: KInstant, val zone: ZoneId) {
    internal val local: LocalDateTime get() = instant.toLocalDateTime(zone.zone)
    fun plusSeconds(seconds: Long): ZonedDateTime = ZonedDateTime(KInstant.fromEpochMilliseconds(instant.toEpochMilliseconds() + seconds * 1000), zone)
    fun plusDays(days: Long): ZonedDateTime =
        ZonedDateTime(local.date.plus(DatePeriod(days = days.toInt())).let { LocalDateTime(it, local.time) }.toInstant(zone.zone), zone)
    fun minusDays(days: Long): ZonedDateTime = plusDays(-days)
    fun toLocalDate(): LocalDate = LocalDate(local.date)
    fun toInstant(): Instant = Instant.ofEpochMilli(instant.toEpochMilliseconds())
    fun toEpochSecond(): Long = instant.epochSeconds
    val dayOfWeek: DayOfWeek get() = DayOfWeek.entries[local.dayOfWeek.isoDayNumber - 1]
    val year: Int get() = local.year
    val monthValue: Int get() = local.month.number
    val dayOfMonth: Int get() = local.day
    val hour: Int get() = local.hour
    val minute: Int get() = local.minute
    fun format(formatter: java.time.format.DateTimeFormatter): String = formatter.format(this)
}

class LocalDate internal constructor(internal val date: kotlinx.datetime.LocalDate) : Comparable<LocalDate> {
    val year: Int get() = date.year
    val monthValue: Int get() = date.month.number
    val dayOfMonth: Int get() = date.day
    val dayOfWeek: DayOfWeek get() = DayOfWeek.entries[date.dayOfWeek.isoDayNumber - 1]
    fun plusDays(days: Long): LocalDate = LocalDate(date.plus(DatePeriod(days = days.toInt())))
    fun minusDays(days: Long): LocalDate = LocalDate(date.minus(DatePeriod(days = days.toInt())))
    fun plusWeeks(weeks: Long): LocalDate = plusDays(weeks * 7)
    fun minusWeeks(weeks: Long): LocalDate = minusDays(weeks * 7)
    fun toEpochDay(): Long = date.toEpochDays()
    fun isBefore(other: LocalDate): Boolean = date < other.date
    fun isAfter(other: LocalDate): Boolean = date > other.date
    fun atStartOfDay(zone: ZoneId): ZonedDateTime = ZonedDateTime(LocalDateTime(date, kotlinx.datetime.LocalTime(0, 0)).toInstant(zone.zone), zone)
    fun format(formatter: java.time.format.DateTimeFormatter): String = formatter.formatDate(this)
    override fun compareTo(other: LocalDate): Int = date.compareTo(other.date)
    override fun equals(other: Any?): Boolean = other is LocalDate && other.date == date
    override fun hashCode(): Int = date.hashCode()
    override fun toString(): String = date.toString()

    companion object {
        fun now(zone: ZoneId = ZoneId.systemDefault()): LocalDate = LocalDate(Clock.System.todayIn(zone.zone))
        fun of(year: Int, month: Int, day: Int): LocalDate = LocalDate(kotlinx.datetime.LocalDate(year, month, day))
        fun ofEpochDay(day: Long): LocalDate = LocalDate(kotlinx.datetime.LocalDate.fromEpochDays(day))
    }
}

enum class DayOfWeek {
    MONDAY, TUESDAY, WEDNESDAY, THURSDAY, FRIDAY, SATURDAY, SUNDAY;

    val value: Int get() = ordinal + 1

    fun getDisplayName(style: java.time.format.TextStyle, @Suppress("UNUSED_PARAMETER") locale: java.util.Locale): String {
        val full = name.lowercase().replaceFirstChar { it.uppercase() }
        return when (style) {
            java.time.format.TextStyle.FULL -> full
            java.time.format.TextStyle.SHORT -> full.take(3)
            java.time.format.TextStyle.NARROW -> full.take(1)
        }
    }
}

internal fun daysBetween(a: LocalDate, b: LocalDate): Long = a.date.daysUntil(b.date).toLong()
