package dev.skye.orcahandy.core.camera

import dev.skye.orcahandy.core.log.logFailure
import dev.skye.orcahandy.core.zeroPadded

/**
 * When a Cam's motion alerts are on: which days, from what time to what time. Outside these times the Cam doesn't
 * look and nothing comes; quiet hours are something else, they only
 * take the sound away. Local time.
 */
data class AlertSchedule(val times: List<Time>) {
    init {
        require(times.isNotEmpty()) { "a schedule needs a time" }
    }

    /**
     * On [days] (1 Monday to 7 Sunday), [from] one minute of the day [to] another. One that ends at or before it starts
     * goes on into the next day (22:00 to 07:00 on Friday ends on Saturday; the same time twice is a whole day).
     */
    data class Time(val days: Set<Int>, val from: Int, val to: Int) {
        init {
            require(days.isNotEmpty() && days.all { it in 1..7 }) { "a time needs its days" }
            require(from in 0 until DAY && to in 0 until DAY) { "a time is a minute of the day" }
        }

        val nextDay: Boolean get() = to <= from

        fun isOn(day: Int, minute: Int): Boolean =
            if (nextDay) (day in days && minute >= from) || (before(day) in days && minute < to) else day in days && minute in from until to

        /** "Mon to Fri, 09:00 to 17:00". */
        val words: String get() = "${daysInWords(days)}, ${clock(from)} to ${clock(to)}" + if (nextDay) " the next day" else ""
    }

    fun isOn(day: Int, minute: Int): Boolean = times.any { it.isOn(day, minute) }

    /** How many minutes until it next goes on or off; null when it never does (on all week). */
    fun minutesToChange(day: Int, minute: Int): Int? {
        val now = isOn(day, minute)
        return (1..WEEK).firstOrNull { ahead -> isOnAhead(day, minute, ahead) != now }
    }

    private fun isOnAhead(day: Int, minute: Int, ahead: Int): Boolean {
        val at = minute + ahead
        return isOn((day - 1 + at / DAY) % 7 + 1, at % DAY)
    }

    /** "On now, until 17:00", "Off now, on again on Mon at 09:00". */
    fun status(day: Int, minute: Int): String {
        val on = isOn(day, minute)
        val ahead = minutesToChange(day, minute) ?: return "On all week"
        val at = minute + ahead
        val then = (day - 1 + at / DAY) % 7 + 1
        val time = clock(at % DAY)
        val name = DAY_NAMES[then - 1]
        return when (at / DAY) {
            0 -> if (on) "On now, until $time" else "Off now, on again at $time"
            1 -> if (on) "On now, until $time tomorrow" else "Off now, on again at $time tomorrow"
            else -> if (on) "On now, until $name at $time" else "Off now, on again on $name at $time"
        }
    }

    /** How it's kept: "12345/540-1020;67/1320-420". */
    val key: String get() = times.joinToString(";") { t -> "${t.days.sorted().joinToString("")}/${t.from}-${t.to}" }

    companion object {
        const val DAY = 24 * 60
        private const val WEEK = 7 * DAY
        val DAY_NAMES: List<String> = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
        val EVERY_DAY: Set<Int> = (1..7).toSet()

        /** What "At set times" starts from. */
        val DEFAULT = AlertSchedule(listOf(Time(EVERY_DAY, 8 * 60, 20 * 60)))

        fun clock(minute: Int): String = "${(minute / 60).zeroPadded(2)}:${(minute % 60).zeroPadded(2)}"

        private fun before(day: Int) = if (day == 1) 7 else day - 1

        fun daysInWords(days: Set<Int>): String {
            val sorted = days.sorted()
            return when {
                sorted.size == 7 -> "Every day"
                sorted.size > 2 && sorted.last() - sorted.first() == sorted.size - 1 -> "${DAY_NAMES[sorted.first() - 1]} to ${DAY_NAMES[sorted.last() - 1]}"
                else -> sorted.joinToString { DAY_NAMES[it - 1] }
            }
        }

        /** Null for none, and for one that can't be read: the alerts are then always on, never silently off. */
        fun fromKey(key: String?): AlertSchedule? = key?.takeIf { it.isNotBlank() }?.let { text ->
            runCatching {
                AlertSchedule(
                    text.split(";").map { part ->
                        val (days, hours) = part.split("/")
                        val (from, to) = hours.split("-").map(String::toInt)
                        Time(days.map { it.digitToInt() }.toSet(), from, to)
                    },
                )
            }.logFailure("OrcaCamera", "reading a Cam's alert times (alerts stay always on)").getOrNull()
        }
    }
}
