package io.nisfeb.talon.calendar

import kotlin.test.Test
import kotlin.test.assertEquals

class EventTimesTest {
    @Test
    fun `ends one hour after a 9_00 start`() {
        assertEquals(10 * 60, endMinute(9 * 60, 60))
        assertEquals(0, endDayOffset(9 * 60, 60))
    }

    @Test
    fun `an end past midnight is the next day, offset 1`() {
        assertEquals(60, endMinute(23 * 60, 120))
        assertEquals(1, endDayOffset(23 * 60, 120))
        assertEquals(0, endMinute(23 * 60, 60))
        assertEquals(1, endDayOffset(23 * 60, 60))
    }

    @Test
    fun `a 50 hour length ends at 11_00 two days on`() {
        assertEquals(11 * 60, endMinute(9 * 60, 50 * 60))
        assertEquals(2, endDayOffset(9 * 60, 50 * 60))
    }

    @Test
    fun `equal start and end is zero`() {
        assertEquals(0, durationFor(9 * 60, 9 * 60))
    }

    @Test
    fun `moving the start keeps the length`() {
        val len = durationFor(9 * 60, 10 * 60 + 30)
        assertEquals(90, len)
        assertEquals(15 * 60 + 30, endMinute(14 * 60, len))
    }

    @Test
    fun `an end before the start is the next day`() {
        assertEquals(23 * 60, durationFor(22 * 60, 21 * 60))
        assertEquals(60, durationFor(23 * 60 + 30, 30))
    }

    @Test
    fun `a new end time keeps the days of an event of a day or more`() {
        // 9:00 to 11:00 two days on, its end moved to 12:00, then to before the start's hour.
        assertEquals(51 * 60, retimedEnd(9 * 60, 50 * 60, 12 * 60))
        assertEquals(47 * 60, retimedEnd(9 * 60, 50 * 60, 8 * 60))
        assertEquals(25 * 60, retimedEnd(9 * 60, 24 * 60, 10 * 60))
        // Shorter than a day: the next time the clock says so, as ever.
        assertEquals(2 * 60, retimedEnd(23 * 60, 120 - 60, 60))
        assertEquals(60, retimedEnd(9 * 60, 23 * 60, 10 * 60))
    }

    @Test
    fun `an end day sets the length, and never one before the start`() {
        assertEquals(50 * 60, durationFor(9 * 60, 11 * 60, days = 2))
        assertEquals(24 * 60, durationFor(9 * 60, 9 * 60, days = 1))
        assertEquals(23 * 60, durationFor(9 * 60, 8 * 60, days = 1))
        // The same day, with an end before the start on the clock, is the next day.
        assertEquals(23 * 60, durationFor(9 * 60, 8 * 60, days = 0))
        assertEquals(60, durationFor(9 * 60, 10 * 60, days = -3))
    }

    @Test
    fun `the end of the day is not a start of the next`() {
        assertEquals(0, endMinute(0, 0))
        assertEquals(0, endMinute(23 * 60 + 59, 1))
        assertEquals(1, endDayOffset(23 * 60 + 59, 1))
        assertEquals(1439, durationFor(0, 1439))
    }
}
