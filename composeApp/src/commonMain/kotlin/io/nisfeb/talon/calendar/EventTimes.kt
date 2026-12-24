package io.nisfeb.talon.calendar

private const val DAY_MIN = 24 * 60

/** The clock time, in minutes after midnight, an event of [durMin] minutes starting at [start] ends at. */
fun endMinute(start: Int, durMin: Int): Int = (start + durMin).mod(DAY_MIN)

/** How many days on from the start's day the end falls: 0 the same day, 1 the next, 2 the one after. */
fun endDayOffset(start: Int, durMin: Int): Int = (start + durMin).floorDiv(DAY_MIN)

/**
 * The length, in minutes, of an event that starts at [start] and ends at
 * [end] on the clock. An end before the start is the next day, and an end
 * equal to it is no length at all.
 */
fun durationFor(start: Int, end: Int): Int = if (end >= start) end - start else end + DAY_MIN - start
