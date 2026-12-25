package io.nisfeb.talon.calendar

import io.nisfeb.talon.ui.CalendarRange
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atTime
import kotlinx.datetime.plus
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime

/**
 * The rows the Today widget shows for [range] at [nowMs]: whatever is
 * under way or starts before the range ends, in time order. "Next
 * only" is the first of those, however far off; "rest of today" runs
 * to midnight in [zone].
 */
fun agenda(rows: List<CalendarRow>, range: CalendarRange, nowMs: Long, zone: TimeZone): List<CalendarRow> {
    val live = rows.map { it to it.bounds(zone) }.filter { (_, b) -> b.second > nowMs }
        .sortedWith(compareBy({ it.second.first }, { it.second.second }))
    val until = rangeEnd(range, nowMs, zone) ?: return live.take(1).map { it.first }
    return live.filter { (_, b) -> b.first < until }.map { it.first }
}

/**
 * What the widget calls itself. A window a day wide reaches into
 * tomorrow, so it stops claiming to be today.
 */
fun agendaHeading(range: CalendarRange): String =
    if (range == CalendarRange.NEXT_DAY) "Coming Up" else "Today"

/**
 * The day a row belongs to in the list. Anything already under way is
 * today's, whenever it began, so the line the list draws where the day
 * turns over falls above the first event of tomorrow and nowhere else.
 */
fun agendaDay(startMs: Long, nowMs: Long, zone: TimeZone): LocalDate =
    Instant.fromEpochMilliseconds(maxOf(startMs, nowMs)).toLocalDateTime(zone).date

/** Where the widget's window ends, in unix ms; null for "next only", which has no end. */
fun rangeEnd(range: CalendarRange, nowMs: Long, zone: TimeZone): Long? = when (range) {
    CalendarRange.NEXT_ONLY -> null
    CalendarRange.NEXT_3_HOURS -> nowMs + 3 * HOUR_MS
    CalendarRange.NEXT_6_HOURS -> nowMs + 6 * HOUR_MS
    CalendarRange.NEXT_DAY -> nowMs + 24 * HOUR_MS
    CalendarRange.REST_OF_DAY -> midnightAfter(nowMs, zone)
}

internal fun midnightAfter(ms: Long, zone: TimeZone): Long {
    val day = Instant.fromEpochMilliseconds(ms).toLocalDateTime(zone).date
    return day.plus(1, DateTimeUnit.DAY).atTime(LocalTime(0, 0)).toInstant(zone).toEpochMilliseconds()
}

private const val HOUR_MS = 60 * 60 * 1000L

/** The tasks list's order: open ones soonest due first, undated last, then by priority, then by name. */
fun taskOrder(tasks: List<CalendarTask>): List<CalendarTask> =
    tasks.sortedWith(compareBy({ it.dueMs ?: Long.MAX_VALUE }, { it.priorityRank }, { it.name.lowercase() }))

/** Where a task goes by priority: 1 first, 9 after, none last, as the calendar's page sorts. */
val CalendarTask.priorityRank: Int get() = priority?.takeIf { it in 1..9 } ?: 10

private const val DAY_MS = 24 * HOUR_MS

/**
 * Whether the task is due on a day rather than at a moment: the calendar
 * marks a day as midnight UTC. Orrery (version 130) can give one a time.
 */
val CalendarTask.dueIsDate: Boolean get() = dueMs?.let { it % DAY_MS == 0L } == true

/**
 * The task's due day: a day's own date, as the calendar's page reads it,
 * or for a due with a time the date it falls on in [zone]. Read as UTC,
 * 02:00 UTC on the 30th was the 30th in New York, where it is 22:00 on
 * the 29th.
 */
fun CalendarTask.dueDate(zone: TimeZone): LocalDate? = dueMs?.let {
    Instant.fromEpochMilliseconds(it).toLocalDateTime(if (dueIsDate) TimeZone.UTC else zone).date
}

private fun dayOf(nowMs: Long, zone: TimeZone): LocalDate = Instant.fromEpochMilliseconds(nowMs).toLocalDateTime(zone).date

/**
 * Late at [nowMs], as orrery counts it for the evening review
 * (+evening-counts): a day before today in [zone], or a time gone by.
 */
fun CalendarTask.overdue(nowMs: Long, zone: TimeZone): Boolean {
    val due = dueMs ?: return false
    return if (dueIsDate) dueDate(zone)!! < dayOf(nowMs, zone) else due < nowMs
}

/** Due today in [zone] and not late: today's date, or a time still to come before midnight. */
fun CalendarTask.dueToday(nowMs: Long, zone: TimeZone): Boolean =
    dueMs != null && !overdue(nowMs, zone) && dueDate(zone) == dayOf(nowMs, zone)

/**
 * The open tasks the widget shows for [range]: due on a day the
 * window reaches, or already overdue. A task has a day, not a
 * moment, so a window that crosses midnight takes in tomorrow's
 * tasks too, and "next only" means today.
 */
fun tasksInRange(tasks: List<CalendarTask>, range: CalendarRange, nowMs: Long, zone: TimeZone): List<CalendarTask> {
    // A real end is exclusive, so its last day ends a millisecond
    // before it; "next only" has no end to subtract from, and at
    // exactly midnight nowMs - 1 would be yesterday. Its day is today.
    val lastDay = when (val end = rangeEnd(range, nowMs, zone)) {
        null -> Instant.fromEpochMilliseconds(nowMs).toLocalDateTime(zone).date
        else -> Instant.fromEpochMilliseconds(end - 1).toLocalDateTime(zone).date
    }
    return taskOrder(tasks.filter { !it.done && (it.overdue(nowMs, zone) || it.dueDate(zone)?.let { d -> d <= lastDay } == true) })
}

/** One line of Today's list, in time order. */
sealed interface TodayLine {
    /** [past] is an event that has ended, drawn above the line for now and dimmed. */
    data class Event(val row: CalendarRow, val past: Boolean) : TodayLine
    /** A task with a due time; [late] when that time has gone by. */
    data class Task(val task: CalendarTask, val late: Boolean) : TodayLine
    /** The line at the current time. */
    data object Now : TodayLine
}

/** [timed] in time order with one [TodayLine.Now] among it, then [undated] tasks, overdue first. */
data class TodayPlan(val timed: List<TodayLine>, val undated: List<CalendarTask>)

/**
 * What the Today widget lists for [range] at [nowMs]: events and tasks
 * with a time in one list, a line where the time is now, then the tasks
 * that are due on a day rather than at a moment, or overdue.
 *
 * "Rest of today" lists the whole local day, so what has ended shows
 * above the line. Every other range lists what is still to come.
 * [events] are the window's rows without its tasks.
 */
fun todayPlan(events: List<CalendarRow>, tasks: List<CalendarTask>, range: CalendarRange, nowMs: Long, zone: TimeZone): TodayPlan {
    val wholeDay = range == CalendarRange.REST_OF_DAY
    val dayStart = Instant.fromEpochMilliseconds(nowMs).toLocalDateTime(zone).date
        .atTime(LocalTime(0, 0)).toInstant(zone).toEpochMilliseconds()
    val end = rangeEnd(range, nowMs, zone) ?: midnightAfter(nowMs, zone)
    val shown = if (wholeDay) {
        events.map { it to it.bounds(zone) }.filter { (_, b) -> b.second > dayStart && b.first < end }
            .sortedBy { it.second.first }.map { it.first }
    } else {
        agenda(events, range, nowMs, zone)
    }
    val timedTasks = tasks.filter {
        val due = it.dueMs
        !it.done && !it.dueIsDate && due != null && due >= (if (wholeDay) dayStart else nowMs) && due < end
    }
    // Events first on a tie, because the sort is stable.
    val lines = (
        shown.map { r -> r.bounds(zone).let { (s, e) -> s to (TodayLine.Event(r, e <= nowMs) as TodayLine) } } +
            timedTasks.map { t -> t.dueMs!! to (TodayLine.Task(t, t.overdue(nowMs, zone)) as TodayLine) }
        ).sortedBy { it.first }
    val timed = lines.map { it.second }.toMutableList()
    if (timed.isNotEmpty()) timed.add(lines.count { it.first <= nowMs }, TodayLine.Now)
    val taken = timedTasks.map { it.id }.toSet()
    return TodayPlan(timed, tasksInRange(tasks, range, nowMs, zone).filter { it.id !in taken })
}
