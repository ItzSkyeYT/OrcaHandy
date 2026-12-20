package dev.skye.orcahandy.core.camera

import dev.skye.orcahandy.core.camera.AlertSchedule.Time
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AlertScheduleTest {
    private fun at(hour: Int, minute: Int = 0) = hour * 60 + minute
    private val weekdays = setOf(1, 2, 3, 4, 5)
    private val work = AlertSchedule(listOf(Time(weekdays, at(9), at(17))))
    private val nights = AlertSchedule(listOf(Time(setOf(5, 7), at(22), at(7))))

    @Test
    fun onItsDaysAndHoursOnly() {
        assertTrue(work.isOn(1, at(9)))
        assertTrue(work.isOn(5, at(16, 59)))
        assertFalse(work.isOn(5, at(17)))
        assertFalse(work.isOn(1, at(8, 59)))
        assertFalse(work.isOn(6, at(12)))
    }

    @Test
    fun aNightBelongsToTheDayItStartsOn() {
        assertTrue(nights.isOn(5, at(23)))
        assertTrue(nights.isOn(6, at(6, 59)), "Friday night ends on Saturday morning")
        assertFalse(nights.isOn(6, at(7)))
        assertFalse(nights.isOn(6, at(23)), "Saturday night isn't picked")
        assertFalse(nights.isOn(5, at(3)), "Thursday night isn't either")
        assertTrue(nights.isOn(1, at(3)), "Sunday night runs over the end of the week")
    }

    @Test
    fun theSameTimeTwiceIsAWholeDay() {
        val day = AlertSchedule(listOf(Time(setOf(6), at(10), at(10))))
        assertTrue(day.isOn(6, at(10)))
        assertTrue(day.isOn(7, at(9, 59)))
        assertFalse(day.isOn(7, at(10)))
    }

    @Test
    fun severalTimesAddUp() {
        val both = AlertSchedule(work.times + nights.times)
        assertTrue(both.isOn(5, at(12)) && both.isOn(5, at(23)))
        assertFalse(both.isOn(5, at(18)))
    }

    @Test
    fun knowsWhenItChangesNext() {
        assertEquals(60, work.minutesToChange(1, at(8)))
        assertEquals(8 * 60, work.minutesToChange(1, at(9)))
        // Friday at 17:00 to Monday at 09:00.
        assertEquals(64 * 60, work.minutesToChange(5, at(17)))
        assertNull(AlertSchedule(listOf(Time(AlertSchedule.EVERY_DAY, 0, 0))).minutesToChange(3, at(12)))
        // A time with a single day: a week round.
        assertEquals(7 * 24 * 60 - 60, AlertSchedule(listOf(Time(setOf(3), at(10), at(11)))).minutesToChange(3, at(11)))
    }

    @Test
    fun saysItInWords() {
        assertEquals("Mon to Fri, 09:00 to 17:00", work.times[0].words)
        assertEquals("Fri, Sun, 22:00 to 07:00 the next day", nights.times[0].words)
        assertEquals("Every day", AlertSchedule.daysInWords(AlertSchedule.EVERY_DAY))
        assertEquals("On now, until 17:00", work.status(2, at(10)))
        assertEquals("On now, until 07:00 tomorrow", nights.status(5, at(23)))
        assertEquals("Off now, on again at 09:00", work.status(2, at(8)))
        assertEquals("Off now, on again at 09:00 tomorrow", work.status(2, at(18)))
        assertEquals("Off now, on again on Mon at 09:00", work.status(6, at(12)))
        assertEquals("On all week", AlertSchedule(listOf(Time(AlertSchedule.EVERY_DAY, 0, 0))).status(1, 5))
    }

    @Test
    fun isKeptAsText() {
        val both = AlertSchedule(work.times + nights.times)
        assertEquals("12345/540-1020;57/1320-420", both.key)
        assertEquals(both, AlertSchedule.fromKey(both.key))
        for (broken in listOf(null, "", " ", "x", "8/1-2", "12/5", "/1-2", "1/1-9999", "1/1-2;")) assertNull(AlertSchedule.fromKey(broken), "$broken")
        assertFailsWith<IllegalArgumentException> { AlertSchedule(emptyList()) }
    }
}
