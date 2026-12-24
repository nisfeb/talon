package io.nisfeb.talon.calendar

import io.nisfeb.talon.ui.CalendarRange
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.TimeZone
import kotlinx.datetime.plus
import kotlin.test.Test
import kotlin.test.assertEquals

class CalendarAgendaTest {
    private val h = 60 * 60 * 1000L
    // 2026-09-14 10:00 UTC
    private val now = 1_789_380_000_000L
    private fun row(id: String, l: Long, r: Long) = CalendarRow(id = id, l = l, r = r)
    private val rows = listOf(
        row("past", now - 3 * h, now - 2 * h),
        row("ongoing", now - 1 * h, now + 1 * h),
        row("soon", now + 2 * h, now + 3 * h),
        row("tonight", now + 10 * h, now + 11 * h),
        row("nextweek", now + 7 * 24 * h, now + 7 * 24 * h + h),
    )
    private val utc = TimeZone.UTC

    @Test fun `next only is the first live one however far off`() {
        assertEquals(listOf("ongoing"), agenda(rows, CalendarRange.NEXT_ONLY, now, utc).map { it.id })
        assertEquals(listOf("nextweek"), agenda(listOf(rows.last()), CalendarRange.NEXT_ONLY, now, utc).map { it.id })
    }

    @Test fun `rest of today ends at midnight in the zone`() {
        // 10:00 UTC: tonight (20:00) is today; next week is not.
        assertEquals(listOf("ongoing", "soon", "tonight"), agenda(rows, CalendarRange.REST_OF_DAY, now, utc).map { it.id })
        // In a zone eleven hours ahead it is already 21:00, so 20:00 UTC (07:00 tomorrow there) is not today.
        assertEquals(listOf("ongoing", "soon"), agenda(rows, CalendarRange.REST_OF_DAY, now, TimeZone.of("Pacific/Noumea")).map { it.id })
    }

    @Test fun `a window row parses with its meta`() {
        val w = io.nisfeb.talon.mail.AuspexApi.json.decodeFromString(
            CalendarWindow.serializer(),
            """{"caps":[],"rows":[{"id":"e1","cal":"default","idx":3,"meta":{"name":"Dentist","color":"#abc","location":"Town"},"cat":"timed","kind":"once","all":false,"l":1,"r":2}]}""",
        )
        val r = w.rows.single()
        assertEquals("Dentist", r.name)
        assertEquals("Town", r.location)
        assertEquals("#abc", r.color)
        assertEquals(false, r.all)
    }

    private fun task(id: String, due: Long?, done: Boolean = false) =
        CalendarTask(id = id, cat = "todo", dueMs = due, done = done, meta = kotlinx.serialization.json.buildJsonObject { put("name", kotlinx.serialization.json.JsonPrimitive(id)) })

    @Test fun `tasks go soonest due first, undated last, and only open ones due by today nag`() {
        val day = 24 * h
        val today = kotlinx.datetime.LocalDate(2026, 9, 14)
        val tomorrow = 1_789_430_400_000L
        val ts = listOf(task("b-undated", null), task("a-undated", null), task("late", tomorrow - 3 * day), task("today", tomorrow - day), task("soon", tomorrow), task("done-late", tomorrow - day, done = true))
        assertEquals(listOf("late", "done-late", "today", "soon", "a-undated", "b-undated"), taskOrder(ts).map { it.id }, "same day: by name")
        // 2026-09-14 22:00 UTC: the rest of today stops at midnight; three hours cross it.
        val evening = 1_789_423_200_000L
        assertEquals(listOf("late", "today"), tasksInRange(ts, CalendarRange.REST_OF_DAY, evening, utc).map { it.id })
        assertEquals(listOf("late", "today", "soon"), tasksInRange(ts, CalendarRange.NEXT_3_HOURS, evening, utc).map { it.id })
        assertEquals(listOf("late", "today"), tasksInRange(ts, CalendarRange.NEXT_3_HOURS, evening - 6 * h, utc).map { it.id }, "at 16:00 it does not")
        assertEquals(listOf("late", "today", "soon"), tasksInRange(ts, CalendarRange.NEXT_DAY, evening, utc).map { it.id })
        assertEquals(listOf("late", "today"), tasksInRange(ts, CalendarRange.NEXT_ONLY, evening, utc).map { it.id })
        assertEquals(today, task("today", tomorrow - day).dueDate(utc))
    }

    @Test fun `next only at exactly utc midnight still means today`() {
        // 2026-09-14 00:00:00 UTC: nowMs - 1 would be yesterday, but "next only" has no end to subtract from.
        val midnight = 1_789_344_000_000L
        val ts = listOf(task("today", midnight), task("tomorrow", midnight + 24 * h))
        assertEquals(listOf("today"), tasksInRange(ts, CalendarRange.NEXT_ONLY, midnight, utc).map { it.id })
    }

    @Test fun `a day's window stops calling itself today`() {
        assertEquals("Coming Up", agendaHeading(CalendarRange.NEXT_DAY))
        for (r in CalendarRange.entries.filter { it != CalendarRange.NEXT_DAY }) {
            assertEquals("Today", agendaHeading(r), r.name)
        }
    }

    @Test fun `the line falls where the day turns over, and not above what is running`() {
        val today = agendaDay(now, now, utc)
        // Yesterday evening, still going: today's, so no line above it.
        assertEquals(today, agendaDay(now - 20 * h, now, utc))
        assertEquals(today, agendaDay(now + 2 * h, now, utc))
        // The first thing after midnight is the one the line goes above.
        assertEquals(today.plus(1, DateTimeUnit.DAY), agendaDay(now + 20 * h, now, utc))
        // The zone decides when the day turns, not UTC.
        val noumea = TimeZone.of("Pacific/Noumea")
        assertEquals(agendaDay(now, now, noumea).plus(1, DateTimeUnit.DAY), agendaDay(now + 9 * h, now, noumea))
    }

    // ─── Today's plan: events and tasks in one list, with a line for now ───

    private val day0 = 1_789_344_000_000L // 2026-09-14 00:00 UTC
    private fun at(hours: Double) = day0 + (hours * h).toLong()
    private fun plan(
        events: List<CalendarRow>, tasks: List<CalendarTask>, nowAt: Double,
        range: CalendarRange = CalendarRange.REST_OF_DAY, zone: TimeZone = utc,
    ) = todayPlan(events, tasks, range, at(nowAt), zone)

    private fun shape(p: TodayPlan) = p.timed.map {
        when (it) {
            is TodayLine.Event -> "${it.row.id}${if (it.past) " past" else ""}"
            is TodayLine.Task -> "${it.task.id}${if (it.late) " late" else ""}"
            TodayLine.Now -> "NOW"
        }
    }

    @Test fun `todayPlan sorts events and timed tasks by time and puts one Now between the past and the coming`() {
        val events = listOf(row("e20", at(20.0), at(21.0)), row("e5", at(5.0), at(5.25)))
        val p = plan(events, listOf(task("t18", at(18.0))), nowAt = 18.0 + 52 / 60.0)
        assertEquals(listOf("e5 past", "t18 late", "NOW", "e20"), shape(p))
    }

    @Test fun `an event comes before a task at the same instant`() {
        val p = plan(listOf(row("e", at(9.0), at(10.0))), listOf(task("t", at(9.0))), nowAt = 8.0)
        assertEquals(listOf("NOW", "e", "t"), shape(p))
    }

    @Test fun `a line starting exactly now is above the line for now`() {
        val p = plan(listOf(row("e", at(9.0), at(10.0))), listOf(task("t", at(9.0))), nowAt = 9.0)
        assertEquals(listOf("e", "t", "NOW"), shape(p))
    }

    @Test fun `the whole day runs from its first millisecond to the last before midnight`() {
        // A task due on the dot of midnight is a date, so the start of the day is tried with events.
        val events = listOf(
            row("ends-at-start", at(-1.0), at(0.0)), row("ends-after-start", at(-1.0), at(0.0) + 1),
            row("starts-last", at(24.0) - 1, at(25.0)), row("starts-midnight", at(24.0), at(25.0)),
        )
        val tasks = listOf(task("last", at(24.0) - 1), task("midnight", at(24.0)), task("early", at(0.0) + 1), task("before", at(0.0) - 1))
        val timed = shape(plan(events, tasks, nowAt = 12.0)).filter { it != "NOW" }.map { it.substringBefore(' ') }
        assertEquals(listOf("ends-after-start", "early", "starts-last", "last"), timed)
    }

    @Test fun `a window includes a task due right now, and leaves out one due as it ends`() {
        val nowAt = 9.0
        val tasks = listOf(
            task("past", at(nowAt) - 1), task("now", at(nowAt)), task("edge", at(nowAt + 3.0) - 1), task("end", at(nowAt + 3.0)),
        )
        val timed = shape(plan(emptyList(), tasks, nowAt, range = CalendarRange.NEXT_3_HOURS)).filter { it != "NOW" }.map { it.substringBefore(' ') }
        assertEquals(listOf("now", "edge"), timed)
    }

    @Test fun `with nothing started yet the line is first, with everything over it is last`() {
        val events = listOf(row("a", at(9.0), at(10.0)), row("b", at(11.0), at(12.0)))
        assertEquals(listOf("NOW", "a", "b"), shape(plan(events, emptyList(), nowAt = 6.0)))
        assertEquals(listOf("a past", "b past", "NOW"), shape(plan(events, emptyList(), nowAt = 13.0)))
    }

    @Test fun `an event under way is not past, and sits above the line`() {
        val p = plan(listOf(row("now", at(9.0), at(11.0)), row("next", at(12.0), at(13.0))), emptyList(), nowAt = 10.0)
        assertEquals(listOf("now", "NOW", "next"), shape(p))
    }

    @Test fun `a task due on a day, and an overdue one, go below, overdue first`() {
        val ts = listOf(task("today", day0), task("late", day0 - 2 * 24 * h), task("noDay", null))
        val p = plan(listOf(row("e", at(12.0), at(13.0))), ts, nowAt = 10.0)
        assertEquals(listOf("NOW", "e"), shape(p))
        assertEquals(listOf("late", "today"), p.undated.map { it.id })
    }

    @Test fun `a task due at a time is listed once, among the timed lines and not again below`() {
        val p = plan(emptyList(), listOf(task("t15", at(15.0)), task("day", day0)), nowAt = 10.0)
        assertEquals(listOf("NOW", "t15"), shape(p))
        assertEquals(listOf("day"), p.undated.map { it.id })
    }

    @Test fun `a done task is left out`() {
        val p = plan(emptyList(), listOf(task("x", at(12.0), done = true), task("y", day0, done = true)), nowAt = 10.0)
        assertEquals(emptyList(), p.timed)
        assertEquals(emptyList(), p.undated)
    }

    @Test fun `a task due tomorrow is left out of Rest of today and in for Next 24 hours`() {
        val tomorrow = task("tm", day0 + 24 * h)
        assertEquals(emptyList(), plan(emptyList(), listOf(tomorrow), 10.0).undated.map { it.id })
        assertEquals(listOf("tm"), plan(emptyList(), listOf(tomorrow), 10.0, CalendarRange.NEXT_DAY).undated.map { it.id })
    }

    @Test fun `other ranges show no past events`() {
        val events = listOf(row("e5", at(5.0), at(6.0)), row("soon", at(19.5), at(20.0)))
        val p = plan(events, emptyList(), nowAt = 18.0 + 52 / 60.0, range = CalendarRange.NEXT_3_HOURS)
        assertEquals(listOf("NOW", "soon"), shape(p))
    }

    @Test fun `an empty day has no line, and Next only keeps its one row`() {
        assertEquals(emptyList(), plan(emptyList(), emptyList(), 10.0).timed)
        val events = listOf(row("a", at(12.0), at(13.0)), row("b", at(14.0), at(15.0)))
        assertEquals(listOf("NOW", "a"), shape(plan(events, emptyList(), 10.0, CalendarRange.NEXT_ONLY)))
    }

    @Test fun `a day in a zone west of UTC puts a date-only task due today in undated, not overdue`() {
        val ny = TimeZone.of("America/New_York")
        // 18:52 UTC is 14:52 on the 14th in New York; the task is due on the 14th, a day, not a time.
        val p = plan(emptyList(), listOf(task("water", day0)), nowAt = 18.0 + 52 / 60.0, zone = ny)
        assertEquals(emptyList(), p.timed)
        assertEquals(listOf("water"), p.undated.map { it.id })
        assertEquals(false, p.undated.single().overdue(at(18.0 + 52 / 60.0), ny))
    }
}
