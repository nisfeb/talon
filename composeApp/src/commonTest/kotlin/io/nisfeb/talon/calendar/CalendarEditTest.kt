package io.nisfeb.talon.calendar

import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atTime
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import kotlinx.datetime.toInstant
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class CalendarEditTest {
    private val day = LocalDate(2026, 9, 14)

    @Test fun `a one-off timed event anchors on its wall clock, sent as utc`() {
        val b = eventBody(EventDraft(name = "Dentist", date = day, minuteOfDay = 14 * 60 + 30, durMin = 45, cal = "work"))
        assertEquals("add-event", b["action"]!!.jsonPrimitive.content)
        assertEquals("timed", b["cat"]!!.jsonPrimitive.content)
        assertEquals("once", b["kind"]!!.jsonPrimitive.content)
        assertEquals(1_789_396_200_000L, b["start_ms"]!!.jsonPrimitive.content.toLong())
        assertEquals("45", b["dur_min"]!!.jsonPrimitive.content)
        assertEquals("work", b["cal"]!!.jsonPrimitive.content)
        assertNull(b["count"])
    }

    @Test fun `a weekly event anchors on the day and carries its time and days in args`() {
        val b = eventBody(EventDraft(name = "Standup", date = day, minuteOfDay = 9 * 60, repeat = Repeat.WEEKLY,
            weekdays = setOf(DayOfWeek.WEDNESDAY, DayOfWeek.MONDAY), count = 10), id = "e1")
        assertEquals("edit-event", b["action"]!!.jsonPrimitive.content)
        assertEquals(1_789_344_000_000L, b["start_ms"]!!.jsonPrimitive.content.toLong(), "midnight utc of the day")
        val args = b["args"]!!.jsonObject
        assertEquals("540", args["at"]!!.jsonPrimitive.content)
        assertEquals(listOf("mon", "wed"), args["days"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals("10", b["count"]!!.jsonPrimitive.content)
    }

    @Test fun `a date event is a month and a day, nothing else`() {
        val b = eventBody(EventDraft(name = "Birthday", date = LocalDate(2026, 3, 9), cat = EventCat.DATE))
        assertEquals("3", b["month"]!!.jsonPrimitive.content)
        assertEquals("9", b["day"]!!.jsonPrimitive.content)
        assertNull(b["kind"])
    }

    @Test fun `an event round-trips through its json`() {
        val d = EventDraft(name = "Standup", note = "daily", date = day, minuteOfDay = 9 * 60 + 15, repeat = Repeat.WEEKLY,
            weekdays = setOf(DayOfWeek.FRIDAY), count = 4, cal = "default")
        val json = eventBody(d, "e1").let { it.jsonObject }
        // event.json carries the same fields the poke does, plus id.
        val back = draftFromEvent(json, day)!!
        assertEquals(d.name, back.name)
        assertEquals(d.minuteOfDay, back.minuteOfDay)
        assertEquals(d.weekdays, back.weekdays)
        assertEquals(d.count, back.count)
        assertEquals(d.date, back.date)
    }

    @Test fun `the month grid starts on the monday on or before the first`() {
        val g = monthGrid(2026, 9)
        assertEquals(42, g.size)
        assertEquals(LocalDate(2026, 8, 31), g.first(), "1 Sep 2026 is a Tuesday")
        assertEquals(LocalDate(2026, 9, 1), g[1])
    }

    @Test fun `tags ride in meta as an array and come back`() {
        assertEquals(listOf("work", "lunch"), parseTags(" work, #lunch,, work "))
        val d = EventDraft(name = "Lunch", date = day, tags = listOf("work", "lunch"))
        val b = eventBody(d)
        assertEquals(listOf("work", "lunch"), b["meta"]!!.jsonObject["tags"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals(listOf("work", "lunch"), draftFromEvent(eventBody(d, "e1"), day)!!.tags)
        assertNull(eventBody(EventDraft(name = "Plain", date = day))["meta"]!!.jsonObject["tags"], "no tags, no key")
    }

    @Test fun `monthly-nth and every carry their own arguments`() {
        val nth = eventBody(EventDraft(name = "Board", date = day, minuteOfDay = 10 * 60, repeat = Repeat.MONTHLY_NTH, ordinal = "second", nthDay = DayOfWeek.TUESDAY))
        val a = nth["args"]!!.jsonObject
        assertEquals("second", a["ord"]!!.jsonPrimitive.content)
        assertEquals("tue", a["day"]!!.jsonPrimitive.content)
        assertEquals("600", a["at"]!!.jsonPrimitive.content)
        val every = eventBody(EventDraft(name = "Pills", date = day, minuteOfDay = 8 * 60, repeat = Repeat.EVERY, periodMin = 720))
        assertEquals("720", every["args"]!!.jsonObject["period"]!!.jsonPrimitive.content)
        assertEquals(1_789_372_800_000L, every["start_ms"]!!.jsonPrimitive.content.toLong(), "every anchors on the moment, like once")
        assertNull(every["args"]!!.jsonObject["at"])
    }

    @Test fun `an imported rule is kept whole through an edit`() {
        val imported = io.nisfeb.talon.mail.AuspexApi.json.parseToJsonElement(
            """{"id":"x","cat":"timed","meta":{"name":"Standup"},"kind":"rrule","start_ms":1789372800000,"args":{"rrule":"FREQ=WEEKLY;BYDAY=MO"},"zone":"none","count":0,"fin":"dur","dur_min":15}""",
        ).jsonObject
        val d = draftFromEvent(imported, day)!!
        assertEquals("rrule", d.rawKind)
        assertEquals(8 * 60 to 15, d.minuteOfDay to d.durMin, "the form shows its own hour and length")
        val b = eventBody(d.copy(name = "Standup, renamed"), "x")
        assertEquals("rrule", b["kind"]!!.jsonPrimitive.content)
        assertEquals("FREQ=WEEKLY;BYDAY=MO", b["args"]!!.jsonObject["rrule"]!!.jsonPrimitive.content)
        assertEquals("1789372800000", b["start_ms"]!!.jsonPrimitive.content)
        assertEquals("Standup, renamed", b["meta"]!!.jsonObject["name"]!!.jsonPrimitive.content)
    }

    @Test fun `this one only is a one-off where the editor put it, this and following restarts the series there`() {
        val d = EventDraft(name = "Gym", date = LocalDate(2026, 9, 1), minuteOfDay = 7 * 60, repeat = Repeat.DAILY)
            .atOccurrence(kotlinx.datetime.LocalDateTime(2026, 9, 20, 7, 0)).copy(minuteOfDay = 8 * 60)
        val only = onlyBody(d)
        assertEquals("once", only["kind"]!!.jsonPrimitive.content)
        assertEquals("add-event", only["action"]!!.jsonPrimitive.content)
        assertEquals(LocalDate(2026, 9, 20).atTime(8, 0).toInstant(TimeZone.UTC).toEpochMilliseconds(), only["start_ms"]!!.jsonPrimitive.content.toLong(), "at the time it was moved to")
        val following = eventBody(d)
        assertEquals("daily", following["kind"]!!.jsonPrimitive.content)
        assertEquals(LocalDate(2026, 9, 20).atTime(0, 0).toInstant(TimeZone.UTC).toEpochMilliseconds(), following["start_ms"]!!.jsonPrimitive.content.toLong())
        assertEquals("480", following["args"]!!.jsonObject["at"]!!.jsonPrimitive.content)
    }

    /** A series as the calendar holds every one now (presets became rrules), shaped as one from a CalDAV calendar. */
    private val weekly = io.nisfeb.talon.mail.AuspexApi.json.parseToJsonElement(
        """{"id":"f1","cal":"family","cat":"timed","kind":"rrule","start_ms":1788192000000,"zone":"America/New_York","dur_min":60,"fin":"dur","count":0,"args":{"rrule":"FREQ=WEEKLY;UNTIL=20261020T025959Z"},"meta":{"name":"Fencing lesson"}}""",
    ).jsonObject
    private fun startOf(b: kotlinx.serialization.json.JsonObject) = b["start_ms"]!!.jsonPrimitive.content.toLong()
    private fun wall(y: Int, m: Int, d: Int, h: Int, min: Int) = LocalDate(y, m, d).atTime(h, min).toInstant(TimeZone.UTC).toEpochMilliseconds()

    @Test fun `an rrule series moves when its time is changed`() {
        // It sent back the start it was read with, so the move never took.
        val d = draftFromEvent(weekly, day)!!
        assertEquals(LocalDate(2026, 8, 31) to 16 * 60, d.date to d.minuteOfDay)
        val b = eventBody(d.copy(minuteOfDay = 17 * 60), "f1")
        assertEquals("edit-event", b["action"]!!.jsonPrimitive.content)
        assertEquals("rrule", b["kind"]!!.jsonPrimitive.content)
        assertEquals(wall(2026, 8, 31, 17, 0), startOf(b))
        assertEquals("FREQ=WEEKLY;UNTIL=20261020T025959Z", b["args"]!!.jsonObject["rrule"]!!.jsonPrimitive.content)
        assertEquals("America/New_York", b["zone"]!!.jsonPrimitive.content)
        assertEquals("family", b["cal"]!!.jsonPrimitive.content)
    }

    @Test fun `every occurrence, edited from one, moves the series as far as that one moved`() {
        val series = draftFromEvent(weekly, day)!!
        val opened = series.atOccurrence(kotlinx.datetime.LocalDateTime(2026, 10, 5, 16, 0))
        assertEquals(LocalDate(2026, 10, 5), opened.date, "the editor shows the occurrence")
        assertEquals(wall(2026, 8, 31, 17, 0), startOf(eventBody(seriesEdit(opened.copy(minuteOfDay = 17 * 60), opened, series), "f1")))
        val further = opened.copy(date = LocalDate(2026, 10, 6), minuteOfDay = 23 * 60 + 30)
        assertEquals(wall(2026, 9, 1, 23, 30), startOf(eventBody(seriesEdit(further, opened, series), "f1")), "a day and a time on, across midnight")
        val renamed = seriesEdit(opened.copy(name = "Fencing"), opened, series)
        assertEquals(series.date to series.minuteOfDay, renamed.date to renamed.minuteOfDay, "a rename leaves the series where it was")
        assertEquals("Fencing", renamed.name)
    }

    @Test fun `this one only and this and following keep the time given, on an rrule series`() {
        val moved = draftFromEvent(weekly, day)!!.atOccurrence(kotlinx.datetime.LocalDateTime(2026, 10, 5, 16, 0)).copy(minuteOfDay = 17 * 60)
        val only = onlyBody(moved)
        assertEquals(listOf("add-event", "once"), listOf(only["action"]!!.jsonPrimitive.content, only["kind"]!!.jsonPrimitive.content))
        assertEquals(wall(2026, 10, 5, 17, 0), startOf(only))
        assertEquals("America/New_York", only["zone"]!!.jsonPrimitive.content)
        assertNull(only["id"])
        val following = eventBody(moved)
        assertEquals("rrule", following["kind"]!!.jsonPrimitive.content)
        assertEquals(wall(2026, 10, 5, 17, 0), startOf(following), "not midnight")
        assertEquals("FREQ=WEEKLY;UNTIL=20261020T025959Z", following["args"]!!.jsonObject["rrule"]!!.jsonPrimitive.content)
    }

    @Test fun `a task carries its due day at utc midnight and keeps its done moment`() {
        val open = eventBody(EventDraft(name = "Bins", cat = EventCat.TODO, date = day, due = day, cal = "home"))
        assertEquals("todo", open["cat"]!!.jsonPrimitive.content)
        assertEquals(1_789_344_000_000L, open["due_ms"]!!.jsonPrimitive.content.toLong())
        assertNull(open["done_ms"]); assertNull(open["kind"]); assertNull(open["start_ms"])
        val undated = eventBody(EventDraft(name = "Call mum", cat = EventCat.TODO, date = day))
        assertNull(undated["due_ms"])
        val done = eventBody(EventDraft(name = "Bins", cat = EventCat.TODO, date = day, done = true, doneMs = 1_789_300_000_000L), "t1")
        assertEquals("1789300000000", done["done_ms"]!!.jsonPrimitive.content, "an edit does not move the done moment")
        assertEquals("edit-event", done["action"]!!.jsonPrimitive.content)
        val tick = doneBody("t1", false)
        assertEquals("done-event", tick["action"]!!.jsonPrimitive.content)
        assertEquals("false", tick["done"]!!.jsonPrimitive.content)
    }

    @Test fun `a task read back keeps due, done and its moment`() {
        val e = io.nisfeb.talon.mail.AuspexApi.json.parseToJsonElement(
            """{"id":"t1","cal":"home","cat":"todo","meta":{"name":"Bins","tags":["chores"]},"due_ms":1789344000000,"done_ms":1789300000000,"done":true}""",
        ).jsonObject
        val d = draftFromEvent(e, LocalDate(2026, 1, 1))!!
        assertEquals(EventCat.TODO, d.cat)
        assertEquals(day, d.due)
        assertEquals(day, d.date)
        assertEquals(true, d.done)
        assertEquals(1_789_300_000_000L, d.doneMs)
        assertEquals(listOf("chores"), d.tags)
        assertEquals(false, d.repeats)
        val none = draftFromEvent(io.nisfeb.talon.mail.AuspexApi.json.parseToJsonElement("""{"id":"t2","cat":"todo","meta":{"name":"x"},"done":false}""").jsonObject, day)!!
        assertNull(none.due)
        assertEquals(day, none.date)
    }

    @Test fun `an all-day row is a utc day whatever the zone, a timed row is not`() {
        val ny = TimeZone.of("America/New_York")
        val utcMidnight = day.atTime(0, 0).toInstant(TimeZone.UTC).toEpochMilliseconds()
        val allDay = CalendarRow(id = "a", all = true, l = utcMidnight, r = utcMidnight + 86_400_000L)
        assertEquals(listOf(day), daysOf(allDay, ny), "not the evening before")
        val (s, e) = allDay.bounds(ny)
        assertEquals(day.atTime(0, 0).toInstant(ny).toEpochMilliseconds(), s, "starts at the zone's midnight")
        assertEquals(day.plus(1, kotlinx.datetime.DateTimeUnit.DAY).atTime(0, 0).toInstant(ny).toEpochMilliseconds(), e)
        val timed = CalendarRow(id = "t", l = utcMidnight + 3_600_000L, r = utcMidnight + 7_200_000L)
        assertEquals(listOf(day.minus(1, kotlinx.datetime.DateTimeUnit.DAY)), daysOf(timed, ny), "01:00 utc is the evening before in new york")
        assertEquals(timed.l to timed.r, timed.bounds(ny))
    }

    @Test fun `a shared event is a day event over whole utc days and timed otherwise`() {
        val ny = TimeZone.of("America/New_York")
        val d0 = day.atTime(0, 0).toInstant(TimeZone.UTC).toEpochMilliseconds()
        val allDay = sharedDraft("Fair", d0, d0 + 2 * 86_400_000L, "home", ny, "America/New_York")
        assertEquals(EventCat.ALLDAY, allDay.cat)
        assertEquals(day, allDay.date, "the utc day, not the evening before in new york")
        assertEquals(2, allDay.spanDays)
        val start = day.atTime(16, 0).toInstant(ny).toEpochMilliseconds()
        val timed = sharedDraft("Lunch", start, start + 90 * 60_000L, null, ny, "America/New_York")
        assertEquals(EventCat.TIMED, timed.cat)
        assertEquals(day, timed.date)
        assertEquals(16 * 60, timed.minuteOfDay)
        assertEquals(90, timed.durMin)
        assertEquals("America/New_York", timed.zone)
    }

    @Test fun `an until is written as the midnight after and read back as the last day`() {
        val until = LocalDate(2026, 9, 20)
        val d = EventDraft(name = "Term", date = day, repeat = Repeat.DAILY, until = until)
        val b = eventBody(d)
        assertEquals(
            until.plus(1, kotlinx.datetime.DateTimeUnit.DAY).atTime(0, 0).toInstant(TimeZone.UTC).toEpochMilliseconds(),
            b["until_ms"]!!.jsonPrimitive.content.toLong(),
            "until_ms is the day after the last occurrence, at utc midnight",
        )
        assertNull(b["count"])
        val back = draftFromEvent(eventBody(d, "e1"), day)!!
        assertEquals(until, back.until, "the last day itself survives the round trip")
        assertNull(eventBody(EventDraft(name = "x", date = day, repeat = Repeat.DAILY))["until_ms"], "no until, no key")
        val both = eventBody(EventDraft(name = "x", date = day, repeat = Repeat.DAILY, count = 3, until = until))
        assertEquals("3", both["count"]!!.jsonPrimitive.content)
        assertNull(both["until_ms"], "a count wins over an until")
    }

    @Test fun `an out-of-range at from a peer is coerced into the day`() {
        fun at(v: Int) = io.nisfeb.talon.mail.AuspexApi.json.parseToJsonElement(
            """{"id":"x","cat":"timed","meta":{"name":"Standup"},"kind":"daily","start_ms":1789344000000,"args":{"at":$v},"fin":"dur","dur_min":15}""",
        ).jsonObject
        assertEquals(1439, draftFromEvent(at(99999), day)!!.minuteOfDay)
        assertEquals(0, draftFromEvent(at(-5), day)!!.minuteOfDay)
    }

    @Test fun `an all-day occurrence is read as utc, a timed one in the zone`() {
        val ny = TimeZone.of("America/New_York")
        val utcMidnight = day.atTime(0, 0).toInstant(TimeZone.UTC).toEpochMilliseconds()
        assertEquals(
            kotlinx.datetime.LocalDateTime(2026, 9, 14, 0, 0),
            occurrenceAt(utcMidnight, true, ny),
            "date-space: the same date whatever the zone",
        )
        assertEquals(
            kotlinx.datetime.LocalDateTime(2026, 9, 13, 20, 0),
            occurrenceAt(utcMidnight, false, ny),
            "a moment: midnight utc is the evening before in new york",
        )
    }

    @Test fun `a long all-day row keeps its end while the days shown are capped`() {
        val utcMidnight = day.atTime(0, 0).toInstant(TimeZone.UTC).toEpochMilliseconds()
        val long = CalendarRow(id = "long", all = true, l = utcMidnight, r = utcMidnight + 90 * 86_400_000L)
        assertEquals(62, daysOf(long, TimeZone.UTC).size, "the grid never lists more than this")
        val (s, e) = long.bounds(TimeZone.UTC)
        assertEquals(utcMidnight, s)
        assertEquals(utcMidnight + 90 * 86_400_000L, e, "the full ninety days, not the capped list's end")
    }

    @Test fun `an edit keeps the colour and everything it does not show`() {
        // A task as the ship holds it, mirrored from orrery and coloured.
        val onShip = kotlinx.serialization.json.Json.parseToJsonElement(
            """{"cat":"todo","cal":"default","done":false,"due_ms":null,
               "meta":{"name":"Book the ferry","note":"the description","color":"#c0392b",
                       "orrery":"act-123","priority":"5"}}""",
        ).jsonObject
        val d = assertNotNull(draftFromEvent(onShip, day))
        assertEquals("the description", d.note)
        assertEquals("#c0392b", d.color)
        val back = eventBody(d.copy(name = "Book the ferry, Friday"), id = "t1")["meta"]!!.jsonObject
        assertEquals("Book the ferry, Friday", back["name"]!!.jsonPrimitive.content, "the edit lands")
        assertEquals("#c0392b", back["color"]!!.jsonPrimitive.content, "the colour survives")
        assertEquals("act-123", back["orrery"]!!.jsonPrimitive.content, "and so does the link orrery finds it by")
        assertEquals("5", back["priority"]!!.jsonPrimitive.content, "and a field another client wrote")
        assertEquals("the description", back["note"]!!.jsonPrimitive.content)
    }

    @Test fun `a task's draft comes from its row, due on the day the row is on`() {
        // As the feed gives it: midnight UTC of the due day, whatever the zone.
        val dayStart = LocalDate(2026, 9, 30).atTime(0, 0).toInstant(TimeZone.UTC).toEpochMilliseconds()
        val meta = io.nisfeb.talon.mail.AuspexApi.json.parseToJsonElement("""{"name":"Buy milk","note":"oat","tags":["home"],"list":"shop"}""").jsonObject
        val d = taskDraft(CalendarRow(id = "t1", cal = "home", meta = meta, cat = "todo", kind = "todo", all = true, l = dayStart, r = dayStart, done = true), day)!!
        assertEquals(EventCat.TODO, d.cat)
        assertEquals("Buy milk" to "oat", d.name to d.note)
        assertEquals(listOf("home"), d.tags)
        assertEquals("home", d.cal)
        assertEquals(LocalDate(2026, 9, 30), d.due)
        assertEquals(true, d.done)
        assertEquals(true, "list" in d.otherMeta, "meta the form does not edit is kept")
        assertNull(taskDraft(CalendarRow(id = "t2", cat = "todo", l = 0, r = 0), day)!!.due, "no day, no due")
    }

    // West of UTC a task due 1 October opened as due 30 September, read in
    // the calendar's zone, and saving even a rename wrote 30 September.
    @Test fun `a task due 1 October in a calendar in New York stays due 1 October through a rename`() {
        val oct1Utc = LocalDate(2026, 10, 1).atTime(0, 0).toInstant(TimeZone.UTC).toEpochMilliseconds()
        val row = CalendarRow(id = "t1", cal = "home", meta = kotlinx.serialization.json.buildJsonObject { put("name", kotlinx.serialization.json.JsonPrimitive("Pay rent")) },
            cat = "todo", kind = "todo", all = true, l = oct1Utc, r = oct1Utc)
        assertEquals(LocalDate(2026, 10, 1), row.dueDay(), "the row's day, as the grid shows it")
        val d = taskDraft(row, day)!!
        assertEquals(LocalDate(2026, 10, 1), d.due)
        val saved = eventBody(d.copy(name = "Pay the rent"), id = "t1")
        assertEquals(oct1Utc, saved["due_ms"]!!.jsonPrimitive.content.toLong(), "the rename keeps the day")
        // The grid and the editor agree on it in New York, where midnight UTC is the evening before.
        assertEquals(listOf(LocalDate(2026, 10, 1)), daysOf(row, TimeZone.of("America/New_York")))
        assertNull(row.copy(l = 0, r = 0).dueDay(), "no day, none")
    }

    // A second calendar named as the first, or one named Default, wrote
    // over a calendar already there.
    @Test fun `a new calendar's id is its name made safe, and never one already in use`() {
        assertEquals("work-trips", newCalendarId("Work trips!", listOf("default")))
        assertEquals("default-2", newCalendarId("Default", listOf("default")))
        assertEquals("work-3", newCalendarId("work", listOf("default", "work", "work-2")))
        assertEquals("cal", newCalendarId("!!!", emptyList()))
        assertEquals("cal-2", newCalendarId("", listOf("cal")))
    }

    // ─── reminders ───────────────────────────────────────────────

    private val oct1 = LocalDate(2026, 10, 1)
    private fun alarms(vararg raw: String) = raw.map { CalAlarm(kotlinx.serialization.json.Json.parseToJsonElement(it).jsonObject) }

    @Test
    fun `an event's reminders are read, and a calendar that does not say gives none`() {
        val e = kotlinx.serialization.json.Json.parseToJsonElement(
            """{"cat":"timed","kind":"once","start_ms":1790000000000,"meta":{"name":"x"},"alarms":[{"kind":"before","s":900,"desc":""},{"kind":"at","at_ms":1790000000000,"desc":""}]}""",
        ).jsonObject
        assertEquals(listOf("before", "at"), draftFromEvent(e, oct1)!!.alarms!!.map { it.kind })
        val old = kotlinx.serialization.json.Json.parseToJsonElement("""{"cat":"timed","kind":"once","start_ms":1790000000000,"meta":{"name":"x"}}""").jsonObject
        assertNull(draftFromEvent(old, oct1)!!.alarms)
    }

    // The wire, as the contract handed to the calendar reads it: a new
    // event sends its list; an edit only when it changed; an older
    // calendar never.
    @Test
    fun `reminders go on the wire only where the calendar takes them and the edit changed them`() {
        val d = EventDraft(name = "Dentist", date = oct1, cal = "default", alarms = alarms("""{"kind":"before","s":900,"desc":""}"""))
        assertEquals("""[{"kind":"before","s":900,"desc":""}]""", eventBody(d)["alarms"].toString(), "a new event")
        assertNull(eventBody(d, "e1")["alarms"], "an edit that left them alone")
        assertEquals("[]", eventBody(d.copy(alarms = emptyList(), alarmsChanged = true), "e1")["alarms"].toString(), "cleared")
        assertNull(eventBody(d.copy(alarms = null))["alarms"], "a calendar older than reminders")
        assertEquals("[]", eventBody(d.copy(alarms = emptyList()))["alarms"].toString(), "a new event with none")
    }

    @Test
    fun `a kind this app does not edit goes back exactly as it came`() {
        val kept = """{"kind":"offset","from":"end","after":true,"s":600,"desc":"wrap up","x-extra":1}"""
        val d = EventDraft(name = "x", date = oct1, alarms = alarms(kept) + CalAlarm.before(300), alarmsChanged = true)
        assertEquals("""[$kept,{"kind":"before","s":300,"desc":""}]""", eventBody(d, "e1")["alarms"].toString())
    }

    @Test
    fun `a reminder says itself in words`() {
        val z = TimeZone.UTC
        fun say(raw: String) = alarmLabel(alarms(raw).single(), z, twentyFourHour = true)
        assertEquals("At the start", say("""{"kind":"before","s":0}"""))
        assertEquals("15 min before", say("""{"kind":"before","s":900}"""))
        assertEquals("1 hour before", say("""{"kind":"before","s":3600}"""))
        assertEquals("2 days before", say("""{"kind":"before","s":172800}"""))
        assertEquals("90 seconds before", say("""{"kind":"before","s":90}"""))
        assertEquals("10 min after the start", say("""{"kind":"offset","from":"start","after":true,"s":600}"""))
        assertEquals("5 min before the end", say("""{"kind":"offset","from":"end","after":false,"s":300}"""))
        assertEquals("At the end", say("""{"kind":"offset","from":"end","after":true,"s":0}"""))
        assertEquals("At 09:00 on Thu, Oct 1, 2026", say("""{"kind":"at","at_ms":${oct1.atTime(9, 0).toInstant(z).toEpochMilliseconds()}}"""))
        assertEquals("A reminder of a kind this app does not know", say("""{"kind":"geofence"}"""))
    }

    // ─── task priority ───────────────────────────────────────────

    // As the calendar takes it (version 25): absent keeps, a number sets,
    // 0 clears; on a todo only.
    @Test
    fun `a task's priority goes on the wire only where the calendar keeps one and it changed`() {
        val t = EventDraft(name = "Pay rent", cat = EventCat.TODO, date = oct1, cal = "default", priority = 1)
        assertEquals("1", eventBody(t)["priority"].toString(), "a new task")
        assertNull(eventBody(t, "t1")["priority"], "an edit that left it alone")
        assertEquals("0", eventBody(t.copy(priority = 0, priorityChanged = true), "t1")["priority"].toString(), "cleared")
        assertNull(eventBody(t.copy(priority = null))["priority"], "a calendar older than priority")
        assertNull(eventBody(t.copy(cat = EventCat.TIMED))["priority"], "an event has none")
    }

    @Test
    fun `a task's priority is read, from the event and from its row`() {
        val e = kotlinx.serialization.json.Json.parseToJsonElement("""{"cat":"todo","meta":{"name":"x"},"priority":3}""").jsonObject
        assertEquals(3, draftFromEvent(e, oct1)!!.priority)
        val old = kotlinx.serialization.json.Json.parseToJsonElement("""{"cat":"todo","meta":{"name":"x"}}""").jsonObject
        assertNull(draftFromEvent(old, oct1)!!.priority)
        val row = CalendarRow(id = "t1", cat = "todo", kind = "todo", all = true, l = 0, r = 0, priority = 9)
        assertEquals(9, taskDraft(row, oct1)!!.priority)
    }

    @Test
    fun `priorities read as the RFC's bands`() {
        assertEquals(listOf("High", "High", "Medium", "Low", "Low", null, null),
            listOf(1, 4, 5, 6, 9, 0, null).map { priorityBand(it) })
    }

    @Test
    fun `a reminder on an all-day event's day reads as its time, as the calendar's page says`() {
        val z = TimeZone.UTC
        assertEquals("09:00 on the day", alarmLabel(CalAlarm.onTheDay(9 * 60), z, twentyFourHour = true, untimed = true))
        assertEquals("9 hours after the start", alarmLabel(CalAlarm.onTheDay(9 * 60), z, twentyFourHour = true), "a timed event keeps the plain words")
        assertEquals(null, CalAlarm.before(900).onTheDayMinute)
    }

    // In a year with no 29 February the event had no draft: it could not be opened to edit.
    @Test fun `a date event on 29 February opens in any year`() {
        val leap = eventBody(EventDraft(name = "Leap", date = LocalDate(2028, 2, 29), cat = EventCat.DATE), id = "e1")
        for (today in listOf(LocalDate(2026, 9, 14), LocalDate(2028, 1, 1), LocalDate(2097, 1, 1))) {
            val back = draftFromEvent(leap, today)
            assertEquals(2 to 29, back?.date?.let { it.month.ordinal + 1 to it.day }, "$today")
        }
        val wrong = eventBody(EventDraft(name = "Birthday", date = LocalDate(2026, 3, 9), cat = EventCat.DATE), id = "e1")
        assertEquals(LocalDate(2027, 3, 9), draftFromEvent(wrong, LocalDate(2027, 1, 1))?.date, "this year's, where there is one")
        assertNull(draftFromEvent(kotlinx.serialization.json.JsonObject(leap + ("month" to kotlinx.serialization.json.JsonPrimitive(13))), day))
    }
}
