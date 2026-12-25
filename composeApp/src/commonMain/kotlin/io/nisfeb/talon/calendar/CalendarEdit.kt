package io.nisfeb.talon.calendar

import kotlinx.datetime.number
import io.nisfeb.talon.util.nowMs
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.DayOfWeek
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atTime
import kotlinx.datetime.isoDayNumber
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** The four shapes an event can have, in the calendar's own words. */
enum class EventCat(val wire: String, val label: String) {
    TIMED("timed", "At a time"),
    ALLDAY("allday", "All day"),
    DATE("date", "A date each year"),
    TODO("todo", "Task"),
}

/** The recurrence kinds the editor offers; the calendar has more. */
enum class Repeat(val kind: String, val label: String) {
    ONCE("once", "Once"),
    DAILY("daily", "Daily"),
    WEEKLY("weekly", "Weekly"),
    MONTHLY("monthly", "Monthly"),
    MONTHLY_NTH("monthly-nth", "Monthly, a weekday"),
    YEARLY("yearly", "Yearly"),
    EVERY("every", "Every so many minutes"),
}

/** The ordinals monthly-nth takes, in the calendar's words. */
val ORDINALS = listOf("first", "second", "third", "fourth", "last")

/** How an edit of a repeating event applies. */
enum class EditScope(val label: String) {
    ALL("Every occurrence"),
    ONLY("This one only"),
    FOLLOWING("This and following"),
}

/** What the editor holds; [eventBody] turns it into what the calendar takes. */
data class EventDraft(
    val name: String = "",
    val note: String = "",
    val location: String = "",
    val cal: String? = null,
    val cat: EventCat = EventCat.TIMED,
    val date: LocalDate,
    val minuteOfDay: Int = 9 * 60,
    val durMin: Int = 60,
    val spanDays: Int = 1,
    val repeat: Repeat = Repeat.ONCE,
    val weekdays: Set<DayOfWeek> = emptySet(),
    /** Occurrences, 0 for no limit. */
    val count: Int = 0,
    val until: LocalDate? = null,
    /** A zone name, or null for the calendar's own. */
    val zone: String? = null,
    /** iCalendar CATEGORIES; other clients show them as categories. */
    val tags: List<String> = emptyList(),
    /** monthly-nth: which weekday of the month, and which one. */
    val ordinal: String = "first",
    val nthDay: DayOfWeek? = null,
    /** every: the period, in minutes. */
    val periodMin: Int = 60,
    /**
     * A rule the editor does not model (an rrule, which is every series
     * the calendar holds since it turned its presets into rrules): the
     * kind and its arguments are kept verbatim, so the rest of the event
     * can still be edited without rewriting the rule. When it starts is
     * [date] and [minuteOfDay], like any other event's.
     */
    val rawKind: String? = null,
    val rawArgs: JsonObject? = null,
    /** A task: when it is due, if ever, and whether it is done. The
     *  done moment is kept across an edit rather than reset to now. */
    val due: LocalDate? = null,
    val done: Boolean = false,
    val doneMs: Long? = null,
    /** "#rrggbb", or blank for the calendar's own colour. */
    val color: String = "",
    /**
     * Whatever else the entry carries that this editor does not show:
     * an orrery task's link back to its action, a field another client
     * wrote. Sent back as it came. Without it, saving an edit rebuilt
     * the entry from the fields above and dropped the rest.
     */
    val otherMeta: JsonObject = JsonObject(emptyMap()),
    /** Its reminders; null where the calendar does not say (one older than reminders), and then none are shown or sent. */
    val alarms: List<CalAlarm>? = null,
    /**
     * Whether [alarms] were changed here. An edit sends them only then:
     * one sent unchanged would undo a change made elsewhere since this
     * was read. A new event sends them always.
     */
    val alarmsChanged: Boolean = false,
    /** A task's priority, 0 to 9 ([PRIORITY_CHOICES]); null where the calendar does not say, and then none is shown or sent. */
    val priority: Int? = null,
    /** Whether [priority] was changed here: an edit sends it only then, as with reminders. */
    val priorityChanged: Boolean = false,
    /**
     * The guests field as typed: emails and ship names, comma separated.
     * Null where the editor did not show it, and then meta's guests and
     * ships go back as they came ([withGuests]).
     */
    val guests: String? = null,
    /** The video call picked; null leaves meta's `call` as it came. */
    val call: VideoCall? = null,
) {
    val repeats: Boolean get() = cat != EventCat.TODO && cat != EventCat.DATE && (rawKind != null || repeat != Repeat.ONCE)
}

private fun LocalDate.utcMidnightMs() = atTime(0, 0).toInstant(TimeZone.UTC).toEpochMilliseconds()

/** The tick poke: done-event, the way the calendar's page sends it. */
fun doneBody(id: String, done: Boolean): JsonObject = buildJsonObject {
    put("action", "done-event")
    put("id", id)
    put("done", done)
}

/** Take an event or a todo away. */
fun deleteBody(id: String): JsonObject = buildJsonObject {
    put("action", "del-event")
    put("id", id)
}

/** "work, family" -> ["work", "family"]: trimmed, blanks and repeats dropped. */
fun parseTags(text: String): List<String> =
    text.split(',').map { it.trim().trimStart('#') }.filter { it.isNotEmpty() }.distinct()

private val WIRE_DAYS = listOf("mon", "tue", "wed", "thu", "fri", "sat", "sun")

/**
 * The poke for [d]: add-event, or edit-event of [id]. Mirrors the
 * calendar's own page: wall-clock fields are sent as if UTC and the
 * calendar reads them in the event's zone; a repeating timed event
 * anchors on the day and carries its time in the rule's arguments.
 */
fun eventBody(d: EventDraft, id: String? = null): JsonObject = buildJsonObject {
    put("action", if (id == null) "add-event" else "edit-event")
    if (id != null) put("id", id)
    put("cat", d.cat.wire)
    put("meta", draftMeta(d))
    d.cal?.let { put("cal", it) }
    d.alarms?.let { a -> if (id == null || d.alarmsChanged) put("alarms", JsonArray(a.map { it.raw })) }
    if (d.cat == EventCat.TODO) {
        d.priority?.let { p -> if (id == null || d.priorityChanged) put("priority", p) }
        d.due?.let { put("due_ms", it.utcMidnightMs()) }
        if (d.done) put("done_ms", d.doneMs ?: nowMs())
        return@buildJsonObject
    }
    if (d.cat == EventCat.DATE) {
        put("month", d.date.month.number)
        put("day", d.date.day)
        return@buildJsonObject
    }
    if (d.rawKind != null) {
        // The rule's text as it came. Its start is the form's: it sent the
        // start it was read with, so a moved series stayed where it was.
        put("kind", d.rawKind)
        val at = if (d.cat == EventCat.TIMED) LocalTime(d.minuteOfDay / 60, d.minuteOfDay % 60) else LocalTime(0, 0)
        put("start_ms", d.date.atTime(at).toInstant(TimeZone.UTC).toEpochMilliseconds())
        put("args", d.rawArgs ?: JsonObject(emptyMap()))
    } else {
        put("kind", d.repeat.kind)
        val wall = d.date.atTime(LocalTime(d.minuteOfDay / 60, d.minuteOfDay % 60))
        // once and every anchor on the moment; the grid kinds on the day,
        // with the time in their arguments.
        val anchorsOnTime = d.cat == EventCat.TIMED && (d.repeat == Repeat.ONCE || d.repeat == Repeat.EVERY)
        put("start_ms", (if (anchorsOnTime) wall else d.date.atTime(0, 0)).toInstant(TimeZone.UTC).toEpochMilliseconds())
        putJsonObject("args") {
            if (d.cat == EventCat.TIMED && d.repeat != Repeat.ONCE && d.repeat != Repeat.EVERY) put("at", d.minuteOfDay)
            when (d.repeat) {
                Repeat.WEEKLY -> put("days", JsonArray(d.weekdays.sortedBy { it.isoDayNumber }.map { JsonPrimitive(WIRE_DAYS[it.isoDayNumber - 1]) }))
                Repeat.MONTHLY -> put("day", d.date.day)
                Repeat.MONTHLY_NTH -> {
                    put("ord", d.ordinal.takeIf { it in ORDINALS } ?: "first")
                    put("day", WIRE_DAYS[(d.nthDay ?: d.date.dayOfWeek).isoDayNumber - 1])
                }
                Repeat.YEARLY -> { put("month", d.date.month.number); put("day", d.date.day) }
                Repeat.EVERY -> put("period", d.periodMin.coerceAtLeast(1))
                else -> Unit
            }
        }
    }
    if (d.cat == EventCat.TIMED) {
        d.zone?.let { put("zone", it) }
        put("fin", "dur")
        put("dur_min", d.durMin.coerceAtLeast(0))
    } else {
        put("span_days", d.spanDays.coerceAtLeast(1))
    }
    if (d.rawKind == null && d.repeat != Repeat.ONCE) {
        if (d.count > 0) put("count", d.count)
        else d.until?.let { put("until_ms", it.plus(1, DateTimeUnit.DAY).atTime(0, 0).toInstant(TimeZone.UTC).toEpochMilliseconds()) }
    }
}

/**
 * The meta [d] is written with: [EventDraft.otherMeta] as it came, the
 * editor's own fields over it, then the guests and the video call where
 * the editor changed them, as the calendar's page writes them.
 */
fun draftMeta(d: EventDraft): JsonObject {
    val m = LinkedHashMap<String, JsonElement>(d.otherMeta)
    m["name"] = JsonPrimitive(d.name.trim())
    if (d.color.isNotBlank()) m["color"] = JsonPrimitive(d.color.trim())
    if (d.note.isNotBlank()) m["note"] = JsonPrimitive(d.note.trim())
    if (d.location.isNotBlank()) m["location"] = JsonPrimitive(d.location.trim())
    if (d.tags.isNotEmpty()) m["tags"] = JsonArray(d.tags.map { JsonPrimitive(it) })
    if (d.cat == EventCat.TIMED || d.cat == EventCat.ALLDAY) d.guests?.let { m.putAll(withGuests(JsonObject(m), it)) }
    if (d.cat == EventCat.TIMED) when (d.call) {
        VideoCall.MEET -> m["call"] = JsonPrimitive("meet")
        VideoCall.NONE -> m.remove("call")
        VideoCall.KEEP, null -> Unit
    }
    return JsonObject(m)
}

/** The draft opened on one occurrence of a series: its day and time are that occurrence's. */
fun EventDraft.atOccurrence(at: LocalDateTime): EventDraft =
    copy(date = at.date, minuteOfDay = if (cat == EventCat.TIMED) at.hour * 60 + at.minute else minuteOfDay)

/**
 * The event this occurrence becomes on its own: a one-off at the day and
 * time in the editor, which opened on the occurrence. Added before a
 * skip-event for the occurrence, so a refused add loses nothing.
 */
fun onlyBody(d: EventDraft): JsonObject =
    eventBody(d.copy(repeat = Repeat.ONCE, rawKind = null, rawArgs = null, count = 0, until = null))

/**
 * "This one only" as one step, on a calendar that has it (version 34):
 * the occurrence that starts at [atMs] (its row's start, as skip-at
 * names it) becomes the series' own exception, at the day and time in
 * the editor. On Google it moves for every guest. The page's own body:
 * add-event's fields for a single event, and no `cal`.
 */
fun editAtBody(d: EventDraft, id: String, home: String?, atMs: Long): JsonObject = buildJsonObject {
    put("action", "edit-at")
    put("id", id)
    home?.let { put("home", it) }
    put("at_ms", atMs)
    put("cat", d.cat.wire)
    put("meta", draftMeta(d))
    put("kind", "once")
    d.alarms?.let { a -> put("alarms", JsonArray(a.map { it.raw })) }
    val at = if (d.cat == EventCat.TIMED) LocalTime(d.minuteOfDay / 60, d.minuteOfDay % 60) else LocalTime(0, 0)
    put("start_ms", d.date.atTime(at).toInstant(TimeZone.UTC).toEpochMilliseconds())
    if (d.cat == EventCat.TIMED) {
        d.zone?.let { put("zone", it) }
        put("fin", "dur")
        put("dur_min", d.durMin.coerceAtLeast(0))
    } else {
        put("span_days", d.spanDays.coerceAtLeast(1))
    }
}

/**
 * "This and following" as one step (calendar 18 on, as its page sends
 * it): the series [id] on [home] ends before occurrence [idx], and a new
 * one, add-event's fields from [d], starts there, keeping the old one's
 * skips that fall on its days.
 */
fun splitBody(d: EventDraft, id: String, home: String?, idx: Int): JsonObject = buildJsonObject {
    put("action", "split-event")
    put("id", id)
    home?.let { put("home", it) }
    put("idx", idx)
    eventBody(d).forEach { (k, v) -> if (k != "action") put(k, v) }
}

/** The owner's own answer to a Google invitation: accepted, tentative or declined. */
fun rsvpBody(id: String, home: String, status: String): JsonObject = buildJsonObject {
    put("action", "rsvp")
    put("id", id)
    put("home", home)
    put("status", status)
}

/** The answers a guest can give, in the calendar's words and the page's. */
val ANSWERS: List<Pair<String, String>> = listOf("accepted" to "Going", "tentative" to "Maybe", "declined" to "No")

/** A guest's answer in words, as the page says it. */
fun answerWords(status: String): String = when (status) {
    "accepted" -> "going"
    "tentative" -> "maybe"
    "declined" -> "not going"
    else -> "no answer"
}

/** A meeting's guest, by email (meta `guests`) or by ship (meta `ships`). [self] is the calendar's owner. */
data class Guest(val name: String, val email: String, val ship: String, val status: String, val self: Boolean) {
    val label: String get() = name.ifBlank { email }.ifBlank { ship }
}

private fun JsonObject.str(k: String): String = (this[k] as? JsonPrimitive)?.contentOrNull.orEmpty()
private val JsonElement.isSelf: Boolean get() = ((this as? JsonObject)?.get("self") as? JsonPrimitive)?.booleanOrNull == true
private fun JsonObject.array(k: String): List<JsonElement> = (this[k] as? JsonArray).orEmpty()

/** The guests by email, then by ship, as the page lists them. A peer can send anything, so what is not an object is left out. */
fun guestsOf(meta: JsonObject): List<Guest> = (meta.array("guests") + meta.array("ships")).mapNotNull { g ->
    (g as? JsonObject)?.let { Guest(it.str("name"), it.str("email"), it.str("ship"), it.str("status"), g.isSelf) }
}

/** The event's join link: meta `conference` when it is http or https, since a peer's share or a feed can carry anything. */
fun joinLink(meta: JsonObject): String? = meta.str("conference").takeIf { JOIN_LINK.matches(it) }
private val JOIN_LINK = Regex("""https?://\S+""", RegexOption.IGNORE_CASE)

/** The video call choices the editor offers. */
enum class VideoCall(val label: String) {
    NONE("None"),
    MEET("Google Meet"),
    KEEP("Keep the current link"),
}

/** What the video call shows at first: Keep while the event has a link, Meet while one is asked for, else None. */
fun callOf(meta: JsonObject): VideoCall = when {
    meta.str("conference").isNotEmpty() -> VideoCall.KEEP
    meta.str("call") == "meet" -> VideoCall.MEET
    else -> VideoCall.NONE
}

/** What the guests field shows: each guest's email or ship, the owner left out. */
fun guestText(meta: JsonObject): String = guestsOf(meta).filter { !it.self && (it.email.isNotEmpty() || it.ship.isNotEmpty()) }
    .joinToString(", ") { it.email.ifEmpty { it.ship } }

/**
 * Whether [text] names a guest by email: on a Google calendar, Google
 * mails each about every change, a move, a rename, a delete (calendar 34
 * writes with sendUpdates=all). Ships are told by their own calendars.
 */
fun mailsGuests(text: String): Boolean = guestNames(text).any { !it.startsWith("~") }

/**
 * Whether [meta] is a copy of another ship's event, placed by answering
 * its invitation: its host keeps the guests and the call, and the
 * calendar ignores them on the copy.
 */
fun isCopy(meta: JsonObject): Boolean = meta.str("host").isNotEmpty()

private fun guestNames(text: String) = text.split(',').map { it.trim() }.filter { it.isNotEmpty() }
private val SHIP_NAME = Regex("~[a-z]{3,6}(-{1,2}[a-z]{6})*")
private val EMAIL = Regex("""[^\s@,;:"<>]+@[^\s@,;:"<>]+\.[^\s@,;:"<>]+""")

/**
 * Why the guests field [text] cannot be saved on an event with [meta],
 * or null: a ship name that is not one, an email that is not one, and
 * an email on a calendar not linked to Google, which is what mails them.
 * An unchanged field is never refused.
 */
fun guestsProblem(meta: JsonObject, text: String, google: Boolean): String? {
    val names = guestNames(text)
    if (names.joinToString(", ") == guestText(meta)) return null
    val (ships, emails) = names.partition { it.startsWith("~") }
    ships.firstOrNull { !SHIP_NAME.matches(it) }?.let { return "Not an address: $it" }
    emails.firstOrNull { !EMAIL.matches(it) }?.let { return "Not an email or an address: $it" }
    if (emails.isNotEmpty() && !google) return "Email guests need a calendar linked to Google"
    return null
}

/**
 * [meta] with the guests field's [text] written in, as the page does it,
 * and only when the text differs from what [meta] holds: an untouched
 * field leaves meta's lists, and so Google's, alone. Ships go under
 * `ships`, which the calendar invites itself; emails under `guests`,
 * which Google mails. A guest kept keeps their answer, the owner (self)
 * always stays, and a new one has none yet. No list is made where there
 * was none and none is typed.
 */
fun withGuests(meta: JsonObject, text: String): JsonObject {
    val names = guestNames(text)
    if (names.joinToString(", ") == guestText(meta)) return meta
    val (ships, emails) = names.partition { it.startsWith("~") }
    val m = LinkedHashMap<String, JsonElement>(meta)
    val oldShips = meta.array("ships")
    val byShip = oldShips.filterIsInstance<JsonObject>().filter { it.str("ship").isNotEmpty() }.associateBy { it.str("ship") }
    val nextShips = oldShips.filter { it.isSelf }.toMutableList()
    ships.forEach { x ->
        val had = byShip[x]
        if (had?.isSelf != true) nextShips += had ?: buildJsonObject { put("ship", x); put("status", "needs-action") }
    }
    if (nextShips.isNotEmpty() || oldShips.isNotEmpty()) m["ships"] = JsonArray(nextShips)
    val oldGuests = meta.array("guests")
    val byEmail = oldGuests.filterIsInstance<JsonObject>().filter { it.str("email").isNotEmpty() }.associateBy { it.str("email").lowercase() }
    // The owner, and any guest without an email, stay as they are.
    val next = oldGuests.filter { it.isSelf || (it as? JsonObject)?.str("email").isNullOrEmpty() }.toMutableList()
    emails.forEach { e ->
        val had = byEmail[e.lowercase()]
        if (had?.isSelf != true) next += had ?: buildJsonObject { put("email", e); put("status", "needs-action") }
    }
    if (emails.isNotEmpty() || oldGuests.isNotEmpty()) m["guests"] = JsonArray(next)
    return JsonObject(m)
}

/**
 * Every occurrence, edited from [opened] (the draft as it opened on one
 * of them): the series moves as far as that occurrence was moved, from
 * its own start in [series], and takes everything else as [edited].
 */
fun seriesEdit(edited: EventDraft, opened: EventDraft, series: EventDraft): EventDraft {
    fun EventDraft.wall() = date.atTime(minuteOfDay / 60, minuteOfDay % 60).toInstant(TimeZone.UTC)
    val moved = (series.wall() + (edited.wall() - opened.wall())).toLocalDateTime(TimeZone.UTC)
    return edited.copy(date = moved.date, minuteOfDay = moved.hour * 60 + moved.minute)
}

/** The editor's draft for an event.json answer, or null for a shape it cannot edit. */
/**
 * The meta fields the editor shows and writes itself. Everything else
 * rides through; guests, ships and call too, changed only where the
 * editor changed them ([draftMeta]).
 */
internal val EDITED_META = setOf("name", "note", "location", "tags", "color")

/**
 * A task's draft from the row the screen already has: its calendar,
 * meta, tick and due day. A task has no rule to read, so its editor
 * needs nothing from the ship and opens at once; it waited on a read
 * that queued behind everything else the ship was doing. Only the time
 * a ticked task was done is missing (the list does not carry it):
 * saving reads it.
 */
fun taskDraft(r: CalendarRow, today: LocalDate): EventDraft? = draftFromEvent(
    kotlinx.serialization.json.buildJsonObject {
        put("cat", "todo")
        put("cal", r.cal)
        put("meta", r.meta)
        put("done", r.done)
        r.priority?.let { put("priority", it) }
        r.dueDay()?.let { put("due_ms", it.utcMidnightMs()) }
    },
    today,
)

/**
 * A task row's due day, or null for none. The feed gives it as midnight
 * UTC, date-space like every all-day row: read in the calendar's zone,
 * west of UTC a task due 1 October opened as due 30 September, and
 * saving even a rename wrote that.
 */
fun CalendarRow.dueDay(): LocalDate? = l.takeIf { it > 0 }?.let { Instant.fromEpochMilliseconds(it).toLocalDateTime(TimeZone.UTC).date }

/**
 * An id for a new calendar named [name]: its words, made safe, and one
 * none of [taken] has. Two names that read alike ("Work", "work!"), or
 * one called Default, made an id already in use.
 */
fun newCalendarId(name: String, taken: Collection<String>): String {
    val base = name.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').ifBlank { "cal" }
    if (base !in taken) return base
    return generateSequence(2) { it + 1 }.map { "$base-$it" }.first { it !in taken }
}

fun draftFromEvent(e: JsonObject, today: LocalDate): EventDraft? {
    fun str(k: String) = e[k]?.jsonPrimitive?.contentOrNull
    fun num(k: String) = e[k]?.jsonPrimitive?.intOrNull
    val meta = e["meta"] as? JsonObject
    fun metaStr(k: String) = meta?.get(k)?.jsonPrimitive?.contentOrNull.orEmpty()
    val cat = EventCat.entries.firstOrNull { it.wire == str("cat") } ?: return null
    val base = EventDraft(
        name = metaStr("name"), note = metaStr("note"), location = metaStr("location"),
        cal = str("cal"), cat = cat, date = today,
        tags = (meta?.get("tags") as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty(),
        color = metaStr("color"),
        otherMeta = JsonObject(meta.orEmpty().filterKeys { it !in EDITED_META }),
        alarms = alarmsOf(e["alarms"] as? JsonArray),
    )
    if (cat == EventCat.TODO) {
        val due = e["due_ms"]?.jsonPrimitive?.longOrNull?.let { Instant.fromEpochMilliseconds(it).toLocalDateTime(TimeZone.UTC).date }
        return base.copy(
            date = due ?: today, due = due,
            done = e["done"]?.jsonPrimitive?.booleanOrNull ?: false,
            doneMs = e["done_ms"]?.jsonPrimitive?.longOrNull,
            priority = e["priority"]?.jsonPrimitive?.intOrNull?.takeIf { it in 0..9 },
        )
    }
    if (cat == EventCat.DATE) {
        val m = num("month") ?: return null
        val d = num("day") ?: return null
        // 29 February is in the next leap year: only its month and day are written back.
        val date = (today.year..today.year + 8).firstNotNullOfOrNull { y -> runCatching { LocalDate(y, m, d) }.getOrNull() }
        return base.copy(date = date ?: return null)
    }
    val kind = str("kind") ?: return null
    val startMs = e["start_ms"]?.jsonPrimitive?.longOrNull ?: return null
    val wall = Instant.fromEpochMilliseconds(startMs).toLocalDateTime(TimeZone.UTC)
    val args = e["args"] as? JsonObject
    val zone = str("zone")?.takeIf { it != "none" }
    val common = base.copy(
        date = wall.date,
        durMin = num("dur_min") ?: 60,
        spanDays = num("span_days") ?: 1,
        count = num("count") ?: 0,
        // Written as midnight of the day after the last occurrence;
        // read back as the last day itself.
        until = e["until_ms"]?.jsonPrimitive?.longOrNull?.let {
            Instant.fromEpochMilliseconds(it).toLocalDateTime(TimeZone.UTC).date.minus(1, DateTimeUnit.DAY)
        },
        zone = zone,
    )
    val repeat = Repeat.entries.firstOrNull { it.kind == kind }
        // A rule the form does not model is kept whole: the rest of the
        // event stays editable.
        ?: return common.copy(rawKind = kind, rawArgs = args, minuteOfDay = wall.hour * 60 + wall.minute)
    val at = args?.get("at")?.jsonPrimitive?.intOrNull
    val days = (args?.get("days") as? JsonArray)?.mapNotNull { j ->
        WIRE_DAYS.indexOf(j.jsonPrimitive.contentOrNull).takeIf { it >= 0 }?.let { DayOfWeek(it + 1) }
    }.orEmpty().toSet()
    val anchorsOnTime = cat == EventCat.TIMED && (repeat == Repeat.ONCE || repeat == Repeat.EVERY)
    return common.copy(
        // A shared calendar's args come from a peer; an out-of-range at
        // would crash the time picker or throw on save.
        minuteOfDay = if (anchorsOnTime) wall.hour * 60 + wall.minute else at?.coerceIn(0, 1439) ?: 0,
        repeat = repeat,
        weekdays = days,
        ordinal = args?.get("ord")?.jsonPrimitive?.contentOrNull?.takeIf { it in ORDINALS } ?: "first",
        nthDay = WIRE_DAYS.indexOf(args?.get("day")?.jsonPrimitive?.contentOrNull).takeIf { it >= 0 }?.let { DayOfWeek(it + 1) },
        periodMin = args?.get("period")?.jsonPrimitive?.intOrNull ?: 60,
    )
}

/**
 * When a row starts and ends as moments in [zone]: a timed row's own,
 * an all-day row's days translated from date-space to the zone's
 * midnights, so "under way" and "today" mean the reader's day.
 */
fun CalendarRow.bounds(zone: TimeZone): Pair<Long, Long> {
    if (!all) return l to r
    // Straight from the moments rather than through daysOf, whose cap
    // on the days shown would shorten a long span's end.
    val first = Instant.fromEpochMilliseconds(l).toLocalDateTime(TimeZone.UTC).date
    val last = Instant.fromEpochMilliseconds(r - 1).toLocalDateTime(TimeZone.UTC).date
    val start = first.atTime(0, 0).toInstant(zone).toEpochMilliseconds()
    val end = (if (last < first) first else last).plus(1, DateTimeUnit.DAY).atTime(0, 0).toInstant(zone).toEpochMilliseconds()
    return start to end
}

/**
 * The occurrence a scoped edit ("this one only", "this and following")
 * anchors on. An all-day row's start is date-space -- midnight UTC --
 * and is read as UTC whatever the display zone, or the write lands on
 * the day before in a zone behind UTC; a timed row's is a moment, read
 * in [zone].
 */
fun occurrenceAt(startMs: Long, allDay: Boolean, zone: TimeZone): LocalDateTime =
    Instant.fromEpochMilliseconds(startMs).toLocalDateTime(if (allDay) TimeZone.UTC else zone)

/**
 * A shared event, given as moments, as a draft for this ship's calendar.
 * A range of whole UTC days is a day event, the calendar's date-space;
 * anything else is timed, read in [zone] and named as [zoneId] so the
 * calendar reads the wall clock the same way.
 */
fun sharedDraft(title: String, startMs: Long, endMs: Long, cal: String?, zone: TimeZone, zoneId: String?): EventDraft {
    val day = 86_400_000L
    if (endMs > startMs && startMs % day == 0L && endMs % day == 0L) {
        return EventDraft(
            name = title, cal = cal, cat = EventCat.ALLDAY,
            date = Instant.fromEpochMilliseconds(startMs).toLocalDateTime(TimeZone.UTC).date,
            spanDays = ((endMs - startMs) / day).toInt(),
        )
    }
    val wall = Instant.fromEpochMilliseconds(startMs).toLocalDateTime(zone)
    return EventDraft(
        name = title, cal = cal, cat = EventCat.TIMED, date = wall.date,
        minuteOfDay = wall.hour * 60 + wall.minute,
        durMin = ((endMs - startMs) / 60_000L).toInt().coerceAtLeast(0),
        zone = zoneId,
    )
}

/** The six weeks a month view shows, Monday first, 42 days. */
fun monthGrid(year: Int, month: Int): List<LocalDate> {
    val first = LocalDate(year, month, 1)
    val start = first.minus(first.dayOfWeek.isoDayNumber - 1, DateTimeUnit.DAY)
    return List(42) { start.plus(it, DateTimeUnit.DAY) }
}

/**
 * Every day a row touches. A timed row's moments are read in [zone];
 * an all-day row (a date, a task's due day, a span of days) is kept
 * by the calendar in date-space, midnight UTC to midnight UTC, and
 * is read as UTC whatever the zone, as the calendar's page does.
 */
fun daysOf(row: CalendarRow, zone: TimeZone): List<LocalDate> {
    val z = if (row.all) TimeZone.UTC else zone
    val first = Instant.fromEpochMilliseconds(row.l).toLocalDateTime(z).date
    val last = Instant.fromEpochMilliseconds(row.r - 1).toLocalDateTime(z).date
    if (last < first) return listOf(first)
    return generateSequence(first) { d -> d.plus(1, DateTimeUnit.DAY).takeIf { it <= last } }.take(62).toList()
}

/**
 * One reminder, as the calendar gives it: before the start ("before",
 * seconds `s`), at a moment ("at", `at_ms`), or offset from the start
 * or the end ("offset", `from`, `after`, `s`). Kept whole, so a kind or
 * a field this app does not edit goes back as it came.
 */
data class CalAlarm(val raw: JsonObject) {
    val kind: String get() = raw["kind"]?.jsonPrimitive?.contentOrNull.orEmpty()
    val s: Long get() = raw["s"]?.jsonPrimitive?.longOrNull ?: 0L

    /** The minute of the day this fires on an untimed event's day ([onTheDay]), else null. */
    val onTheDayMinute: Int? get() =
        (s / 60).toInt().takeIf {
            kind == "offset" && raw["from"]?.jsonPrimitive?.contentOrNull == "start" &&
                raw["after"]?.jsonPrimitive?.booleanOrNull == true && s % 60 == 0L && s < 86_400L
        }

    companion object {
        /** [s] seconds before the start: what the editor adds. */
        fun before(s: Long) = CalAlarm(buildJsonObject { put("kind", "before"); put("s", s); put("desc", "") })

        /**
         * At [minuteOfDay] on an all-day event's day: an offset after its
         * start, the calendar form's "the morning of (9:00)".
         */
        fun onTheDay(minuteOfDay: Int) = CalAlarm(buildJsonObject {
            put("kind", "offset"); put("from", "start"); put("after", true); put("s", minuteOfDay * 60L); put("desc", "")
        })
    }
}

/**
 * The assistant's reminder words as the calendar's alarms (calendar
 * docs/using.md, lib/calendar-core parse-alarm): "30m", "2h", "1d" before
 * the start; "morning" (9:00) or "HH:MM" on the day of an all-day
 * event; "none" for none. Several, comma-separated. A word that does not
 * read throws, saying what does.
 */
fun reminderAlarms(text: String, allDay: Boolean): List<CalAlarm> {
    val words = text.split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() }
    if (words.isEmpty() || words == listOf("none")) return emptyList()
    return words.map { w ->
        val span = Regex("""(\d+)\s*(m|min|mins|minutes?|h|hours?|d|days?)""").matchEntire(w)
        val clock = if (w == "morning") 9 * 60 else io.nisfeb.talon.ai.parseClock(w)
        when {
            span != null -> {
                val unit = when (span.groupValues[2].first()) { 'd' -> 86_400L; 'h' -> 3_600L; else -> 60L }
                CalAlarm.before(span.groupValues[1].toLong() * unit)
            }
            clock != null -> {
                require(allDay) { "\"$w\" is a time of day, for an all-day event; for a timed one say how long before, such as 30m" }
                CalAlarm.onTheDay(clock)
            }
            else -> throw IllegalArgumentException("\"$w\" is not a reminder: give 30m, 2h, 1d, morning, a time HH:MM, or none")
        }
    }
}

/** The reminders in a calendar answer, or null where it has none to say (an older calendar). */
fun alarmsOf(a: JsonArray?): List<CalAlarm>? = a?.mapNotNull { (it as? JsonObject)?.let(::CalAlarm) }

/** What the editor offers to add, in seconds before the start. */
val ALARM_PRESETS: List<Long> = listOf(0L, 300L, 900L, 1_800L, 3_600L, 86_400L)

/** "15 min", "1 hour", "2 days": a reminder's distance, in the largest whole unit. */
fun alarmSpan(s: Long): String {
    fun n(v: Long, one: String, many: String = one + "s") = "$v ${if (v == 1L) one else many}"
    return when {
        s >= 86_400 && s % 86_400 == 0L -> n(s / 86_400, "day")
        s >= 3_600 && s % 3_600 == 0L -> n(s / 3_600, "hour")
        s >= 60 && s % 60 == 0L -> "${s / 60} min"
        else -> n(s, "second")
    }
}

/** A reminder in words: "15 min before", "At the start", "At 9:00 on 2026-10-01". */
fun alarmLabel(a: CalAlarm, zone: TimeZone, twentyFourHour: Boolean, untimed: Boolean = false): String = when {
    // On an untimed event, a whole-minute offset after its midnight start
    // within the day is a time on the day, as the calendar's page says
    // ("9:00 the day of"); "9 hours after the start" read as nonsense.
    untimed && a.onTheDayMinute != null -> "${io.nisfeb.talon.ui.SkyClock.clockLabel(a.onTheDayMinute!!, twentyFourHour)} on the day"
    else -> alarmLabelAsKept(a, zone, twentyFourHour)
}

private fun alarmLabelAsKept(a: CalAlarm, zone: TimeZone, twentyFourHour: Boolean): String = when (a.kind) {
    "before" -> if (a.s == 0L) "At the start" else "${alarmSpan(a.s)} before"
    "at" -> a.raw["at_ms"]?.jsonPrimitive?.longOrNull?.let {
        val t = Instant.fromEpochMilliseconds(it).toLocalDateTime(zone)
        "At ${io.nisfeb.talon.ui.SkyClock.clockLabel(t.hour * 60 + t.minute, twentyFourHour)} on ${io.nisfeb.talon.util.formatDate(t.date)}"
    } ?: "At a set time"
    "offset" -> {
        val end = a.raw["from"]?.jsonPrimitive?.contentOrNull == "end"
        val after = a.raw["after"]?.jsonPrimitive?.booleanOrNull ?: false
        if (a.s == 0L) (if (end) "At the end" else "At the start")
        else "${alarmSpan(a.s)} ${if (after) "after" else "before"} the ${if (end) "end" else "start"}"
    }
    else -> "A reminder of a kind this app does not know"
}

/**
 * What the editor offers, as the calendar's page does: none, and one of
 * each of iCalendar's three bands. Any other number stays as it came
 * unless the owner picks one of these.
 */
val PRIORITY_CHOICES: List<Pair<Int, String>> = listOf(0 to "None", 1 to "High", 5 to "Medium", 9 to "Low")

/** A priority's band, as RFC 5545 has them (1-4 high, 5 medium, 6-9 low); null for none. */
fun priorityBand(p: Int?): String? = when (p) {
    in 1..4 -> "High"
    5 -> "Medium"
    in 6..9 -> "Low"
    else -> null
}
