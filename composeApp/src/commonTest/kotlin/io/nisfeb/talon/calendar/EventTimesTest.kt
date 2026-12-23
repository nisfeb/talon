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
    fun `the end of the day is not a start of the next`() {
        assertEquals(0, endMinute(0, 0))
        assertEquals(0, endMinute(23 * 60 + 59, 1))
        assertEquals(1, endDayOffset(23 * 60 + 59, 1))
        assertEquals(1439, durationFor(0, 1439))
    }
}
