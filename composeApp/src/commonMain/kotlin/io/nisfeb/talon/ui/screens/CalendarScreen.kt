package io.nisfeb.talon.ui.screens

import io.nisfeb.talon.ui.TalonDialog
import io.nisfeb.talon.ui.DialogAction
import io.nisfeb.talon.ui.DatePicker
import io.nisfeb.talon.ui.OutlinedTextField
import io.nisfeb.talon.ui.selectedLook
import io.nisfeb.talon.ui.theme.accentInk
import kotlinx.datetime.number
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.material3.VerticalDivider
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.unit.Dp
import kotlinx.datetime.minus
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material3.InputChip
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material3.AlertDialog
import io.nisfeb.talon.ui.theme.hex
import io.nisfeb.talon.ui.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import io.nisfeb.talon.ui.FilterChip
import io.nisfeb.talon.ui.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import io.nisfeb.talon.ui.TextButton
import io.nisfeb.talon.ui.TimeInput
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.nisfeb.talon.calendar.CalendarAvailability
import io.nisfeb.talon.calendar.CalendarInfo
import io.nisfeb.talon.calendar.CalendarInvite
import io.nisfeb.talon.calendar.ANSWERS
import io.nisfeb.talon.calendar.VideoCall
import io.nisfeb.talon.calendar.answerWords
import io.nisfeb.talon.calendar.callOf
import io.nisfeb.talon.calendar.overdue
import io.nisfeb.talon.calendar.editAtBody
import io.nisfeb.talon.calendar.guestText
import io.nisfeb.talon.calendar.isCopy
import io.nisfeb.talon.calendar.mailsGuests
import io.nisfeb.talon.calendar.guestsOf
import io.nisfeb.talon.calendar.guestsProblem
import io.nisfeb.talon.calendar.joinLink
import io.nisfeb.talon.calendar.rsvpBody
import io.nisfeb.talon.calendar.splitBody
import io.nisfeb.talon.calendar.CalendarRepo
import io.nisfeb.talon.calendar.CalendarRow
import io.nisfeb.talon.calendar.CellStyle
import io.nisfeb.talon.calendar.cellStyle
import io.nisfeb.talon.calendar.cellSummary
import io.nisfeb.talon.calendar.CalendarTask
import io.nisfeb.talon.calendar.Shares
import io.nisfeb.talon.calendar.SyncConflict
import io.nisfeb.talon.calendar.SyncRow
import io.nisfeb.talon.urbit.isValidPatp
import io.nisfeb.talon.ui.PickConversationDialog
import io.nisfeb.talon.ui.mapsSearchUri
import io.nisfeb.talon.ui.openableUrl
import io.nisfeb.talon.ui.urlsIn
import io.nisfeb.talon.ui.phoneNumbersIn
import io.nisfeb.talon.ui.telUri
import io.nisfeb.talon.calendar.dueDate
import io.nisfeb.talon.calendar.emptyTasksMessage
import io.nisfeb.talon.calendar.groupTasks
import io.nisfeb.talon.calendar.taskDraft
import io.nisfeb.talon.calendar.dueDay
import io.nisfeb.talon.calendar.inFilter
import io.nisfeb.talon.calendar.matches
import io.nisfeb.talon.calendar.taskOrder
import io.nisfeb.talon.calendar.EventCat
import io.nisfeb.talon.calendar.EventDraft
import io.nisfeb.talon.calendar.EditScope
import io.nisfeb.talon.calendar.ORDINALS
import io.nisfeb.talon.calendar.Repeat
import io.nisfeb.talon.calendar.atOccurrence
import io.nisfeb.talon.calendar.onlyBody
import io.nisfeb.talon.calendar.seriesEdit
import io.nisfeb.talon.calendar.daysOf
import io.nisfeb.talon.calendar.draftFromEvent
import io.nisfeb.talon.calendar.eventBody
import io.nisfeb.talon.calendar.monthGrid
import io.nisfeb.talon.calendar.occurrenceAt
import io.nisfeb.talon.util.nowMs
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.DayOfWeek
import kotlin.time.Instant
import io.nisfeb.talon.calendar.calendarRowOfPushTag
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atTime
import kotlinx.datetime.daysUntil
import kotlinx.datetime.format.MonthNames
import kotlinx.datetime.isoDayNumber
import kotlinx.datetime.plus
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import io.nisfeb.talon.ui.icons.TalonIcons

/** An answer its host did not hear: the calendar's reply-pass sends it again an hour on. */
private const val RETOLD = "The calendar tries again in about an hour."

/**
 * The calendar section: a month with its events, the day picked out
 * of it, and an editor for any of them. Reads the ship's calendar
 * through [CalendarRepo]; writes are the same pokes the calendar's
 * own page sends. Several calendars at once, each with its colour,
 * any of which can be switched off on this device.
 *
 * One composable for both shells: [onBack] is the phone's arrow and
 * null in a desktop pane.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CalendarScreen(
    repo: CalendarRepo,
    twentyFourHour: Boolean,
    onBack: (() -> Unit)?,
    /** Opens the calendar's own page, for what only it has: sharing
     *  over CalDAV, following, Google, ICS feeds. Null where the host
     *  cannot show it. */
    onOpenWebSettings: (() -> Unit)? = null,
    /** For sending an event on: the chats, the mail, and who we are. Null keeps those actions off. */
    db: io.nisfeb.talon.data.AppDatabase? = null,
    chat: io.nisfeb.talon.urbit.TlonChatRepo? = null,
    mail: io.nisfeb.talon.mail.MailRepo? = null,
    ourShip: String? = null,
    /** A tapped reminder's push tag: its occurrence opens once the rows holding it are in. */
    openPushTag: String? = null,
    onOpenedPush: () -> Unit = {},
    /** The menu's Tasks entry: the task list, with no month to go to. */
    tasksOnly: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val availability by repo.availability.collectAsState()
    val allTags by repo.tags.collectAsState()
    /** Tags to narrow to. Empty is the default and means all of them. */
    var tagFilter by remember { mutableStateOf(emptySet<String>()) }
    // Any of the chosen tags, not all: picking two asks for both sets.
    val tagged = { tags: List<String> -> tagFilter.isEmpty() || tags.any { it in tagFilter } }
    val rows by repo.rangeRows.collectAsState()
    val tasks by repo.tasks.collectAsState()
    // Whether the calendar keeps a priority: its tasks say one, 0 or more.
    val priorityKnown = tasks?.any { it.priority != null } == true
    var showTasks by remember(tasksOnly) { mutableStateOf(tasksOnly) }
    /** The top half: the month's grid, or the selected day's week by the hour. */
    val weekView by repo.weekView.collectAsState()
    val calendars by repo.calendars.collectAsState()
    val shares by repo.shares.collectAsState()
    /** Invitations from other ships; null on a calendar too old to have them. */
    val invites by repo.invites.collectAsState()
    val meetings by repo.meetings.collectAsState()
    val syncRows by repo.sync.collectAsState()
    val conflicts by repo.conflicts.collectAsState()
    val defaultCalendar by repo.defaultCalendar.collectAsState()
    val readOnly = shares?.readOnly.orEmpty()
    val hidden by repo.hidden.collectAsState()
    /** Where a new event goes: the chosen calendar if it is still usable, else the first that is. */
    fun newEventCalendar(): String? =
        defaultCalendar.takeIf { d -> calendars.any { it.id == d && it.id !in hidden && it.id !in readOnly } }
            ?: calendars.firstOrNull { it.id !in hidden && it.id !in readOnly }?.id
    val zoneId by repo.zone.collectAsState()
    val remindersKnown by repo.remindersKnown.collectAsState()
    val leadMin by repo.leadMin.collectAsState()
    val error by repo.error.collectAsState()
    val notice by repo.notice.collectAsState()
    val zone = zoneFor(zoneId)
    val scope = rememberCoroutineScope()

    // Read again on a slow tick: a screen left open past midnight must
    // not go on calling yesterday "today".
    // The minute, for what is late now: a task due at a time is late once it has gone by.
    val clock by produceState(initialValue = nowMs()) {
        while (true) {
            value = nowMs()
            delay(60_000L)
        }
    }
    val today = remember(clock) { Instant.fromEpochMilliseconds(clock).toLocalDateTime(TimeZone.currentSystemDefault()).date }
    var year by remember { mutableStateOf(today.year) }
    var month by remember { mutableStateOf(today.month.number) }
    var selected by remember { mutableStateOf(today) }
    var editing by remember { mutableStateOf<Pair<String?, EventDraft>?>(null) }
    /** Why the last save did not go, shown in the editor it reopened. */
    var editFailed by remember { mutableStateOf<String?>(null) }
    /** The row being looked at; editing starts from here. */
    var viewing by remember { mutableStateOf<CalendarRow?>(null) }
    var editingIdx by remember { mutableStateOf<Int?>(null) }
    /** The opened occurrence's start (its row's l): what edit-at names it by. */
    var editingAt by remember { mutableStateOf<Long?>(null) }
    /** Opened on one occurrence of a series: the series as read, and the
     *  draft as it opened on that occurrence. Every occurrence moves as
     *  far as that one was moved. */
    var editingSeries by remember { mutableStateOf<Pair<EventDraft, EventDraft>?>(null) }
    /**
     * Which open of the editor is the latest. An event's read can take a
     * busy ship seconds: tap Edit on one, then + and type, and the first
     * read landing made the editor that event's, so Save wrote the new
     * one's words over it. Every open counts here, and a read applies only
     * to the open it was for.
     */
    var opens by remember { mutableStateOf(0) }
    var zones by remember { mutableStateOf<List<String>>(emptyList()) }
    LaunchedEffect(availability) { if (availability == CalendarAvailability.PRESENT) zones = repo.zones() }
    var managing by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    // A save's refusal found after this screen had gone, or while it is
    // open (a task's, a chat's, a busy ship's late one): said now. Said
    // from the repo's callback instead, a screen already gone cleared it
    // unsaid. Taken only if still there: a save that says its own refusal
    // here (the editor back with why) has heard it first.
    val unheard by repo.unheard.collectAsState()
    LaunchedEffect(unheard) {
        val line = unheard ?: return@LaunchedEffect
        if (repo.unheard.value == line) { status = line; repo.heard(line) }
    }

    val grid = remember(year, month) { monthGrid(year, month) }
    // The page is read again on opening: ten minutes is a long time
    // after a change made on the calendar's page or another device.
    // Not every opening: past a minute, the events and tasks; past an
    // hour, everything.
    LaunchedEffect(Unit) { repo.refreshIfStale(io.nisfeb.talon.calendar.CalendarRepo.OPEN_FRESH_MS) }
    // Opening the task list reads the tasks, not the nine things a full
    // refresh reads: the calendars, the shares, the conflicts and the
    // rest have not changed because somebody tapped Tasks.
    LaunchedEffect(showTasks) { if (showTasks) repo.refreshTasks() }
    LaunchedEffect(year, month, zoneId, availability) {
        if (availability != CalendarAvailability.PRESENT) return@LaunchedEffect
        val from = grid.first().atTime(0, 0).toInstant(zone).toEpochMilliseconds()
        val to = grid.last().plus(1, DateTimeUnit.DAY).atTime(0, 0).toInstant(zone).toEpochMilliseconds()
        repo.loadRange(from, to)
        // After the month, never in front of it on the ship's one queue.
        repo.refreshInvitesIfStale()
    }
    // A tick shows at once and holds until the calendar answers; the
    // rows only learn of it on the refresh after the poke.
    // Ticks on their way to the ship: the repo's, so leaving this screen keeps them.
    val pendingTicks by repo.ticking.collectAsState()
    // A new event shows on its day the moment it is saved, greyed,
    // until the calendar's own copy arrives; its id says so.
    var pendingRows by remember { mutableStateOf(listOf<CalendarRow>()) }
    // An edited event wears its new words, greyed, until the ship takes it.
    var pendingEdits by remember { mutableStateOf(mapOf<String, EventDraft>()) }
    // Taken by the ship, and shown as saved, not greyed, while the ship's
    // own copy is read back: that reading is seconds more on a busy ship,
    // and the save waited for it before it said saved.
    var savedEdits by remember { mutableStateOf(mapOf<String, EventDraft>()) }
    var savedRows by remember { mutableStateOf(listOf<CalendarRow>()) }
    // Deleted, and gone from the screen at once rather than at the reading.
    var removing by remember { mutableStateOf(setOf<String>()) }
    fun placeholderFor(d: EventDraft): CalendarRow? {
        val id = "pending-${nowMs()}"
        fun utcDay(day: LocalDate, days: Int = 1) = day.atTime(0, 0).toInstant(TimeZone.UTC).toEpochMilliseconds().let { it to it + days * 86_400_000L }
        val (l, r) = when (d.cat) {
            // A named zone is the one the times were picked in, not the calendar's.
            EventCat.TIMED -> d.date.atTime(d.minuteOfDay / 60, d.minuteOfDay % 60).toInstant(d.zone?.let { zoneFor(it) } ?: zone).toEpochMilliseconds().let { it to it + d.durMin.coerceAtLeast(0) * 60_000L }
            EventCat.ALLDAY -> utcDay(d.date, d.spanDays.coerceAtLeast(1))
            EventCat.DATE -> utcDay(d.date)
            EventCat.TODO -> utcDay(d.due ?: return null)
        }
        return CalendarRow(
            id = id, cal = d.cal ?: "default", cat = d.cat.wire, kind = if (d.cat == EventCat.TODO) "todo" else d.repeat.kind,
            all = d.cat != EventCat.TIMED, l = l, r = r,
            meta = buildJsonObject {
                put("name", d.name.trim()); if (d.location.isNotBlank()) put("location", d.location.trim())
                if (d.tags.isNotEmpty()) put("tags", kotlinx.serialization.json.JsonArray(d.tags.map { kotlinx.serialization.json.JsonPrimitive(it) }))
            },
        )
    }
    val visible = remember(rows, hidden, tagFilter, pendingTicks, pendingRows, pendingEdits, savedEdits, savedRows, removing) {
        val edits = savedEdits + pendingEdits
        (rows.orEmpty() + pendingRows + savedRows).filter { it.cal !in hidden && tagged(it.tags) && it.id !in removing }
            .map { r -> pendingTicks[r.id]?.let { r.copy(done = it) } ?: r }
            .mapNotNull { r ->
                val d = edits[r.id] ?: return@mapNotNull r
                // A task given no day is in no day's list.
                if (d.cat == EventCat.TODO && d.due == null) return@mapNotNull null
                // On the day it was moved to: it stayed on the old one until
                // the reading came back, which read as the move not taking.
                // A series keeps its occurrences; only its words change here.
                val at = if (r.repeats || d.repeats) null else placeholderFor(d)
                r.copy(
                    meta = buildJsonObject {
                        // The rest as the row has it: its guests, its join link, its host.
                        r.meta.forEach { (k, v) -> if (k != "name" && k != "location" && k != "note") put(k, v) }
                        put("name", d.name.trim()); if (d.location.isNotBlank()) put("location", d.location.trim()); if (d.note.isNotBlank()) put("note", d.note.trim())
                    },
                    l = at?.l ?: r.l, r = at?.r ?: r.r, all = at?.all ?: r.all,
                )
            }
    }
    val byDay = remember(visible, zoneId) {
        val m = HashMap<LocalDate, MutableList<CalendarRow>>()
        visible.forEach { r -> daysOf(r, zone).forEach { d -> m.getOrPut(d) { mutableListOf() }.add(r) } }
        m
    }
    val calendarColour = io.nisfeb.talon.calendar.rememberCalendarColours(calendars)
    fun colourOf(r: CalendarRow) = calendarColour(r.cal, r.color)

    val readOnlyNote = "That calendar is shared with you read-only; its host makes the changes."
    fun openNew() {
        opens++
        val nowHere = Instant.fromEpochMilliseconds(nowMs()).toLocalDateTime(zone)
        val minute = if (selected == nowHere.date && nowHere.hour < 23) (nowHere.hour + 1) * 60 else 9 * 60
        editing = null to EventDraft(
            date = selected, minuteOfDay = minute, cal = newEventCalendar(),
            alarms = if (remindersKnown) emptyList() else null,
            priority = if (priorityKnown) 0 else null,
        )
        editingIdx = null
        editingAt = null
        editingSeries = null
    }
    /** What the wait says, where there is one long enough to say it. */
    val OPENING = "Opening the editor..."

    fun openById(id: String, idx: Int?, startMs: Long?, allDay: Boolean) {
        val open = ++opens
        scope.launch {
            // Only where the read is actually slow, and never in front
            // of it: the tap used to leave the screen exactly as it was
            // for as long as the ship's queue took, which reads as a
            // button that did nothing.
            val slow = launch { kotlinx.coroutines.delay(150); status = OPENING }
            val json = repo.eventDetail(id)
            slow.cancel()
            // Something else was opened while this was read: that one stays.
            if (open != opens || editing != null) {
                if (status == OPENING) status = null
                return@launch
            }
            val d = json?.let { draftFromEvent(it, selected) }
            if (d == null) { status = "That event could not be read for editing."; return@launch }
            if (status == OPENING) status = null
            // On one occurrence of a series the editor shows that one, in
            // the event's own zone: its day and time are what is edited.
            val opened = startMs?.takeIf { idx != null && d.repeats }
                ?.let { d.atOccurrence(occurrenceAt(it, allDay, d.zone?.let(::zoneFor) ?: zone)) }
            editing = id to (opened ?: d)
            editingIdx = idx
            editingAt = startMs
            editingSeries = opened?.let { d to it }
        }
    }
    /** A task opens at once from its row; an event reads its rule first. */
    fun openRow(r: CalendarRow) {
        if (r.isTask) {
            taskDraft(r, selected)?.let { d ->
                opens++
                editing = r.id to d
                editingIdx = null
                editingAt = null
                editingSeries = null
                return
            }
        }
        openById(r.id, r.idx, r.l, r.all)
    }
    fun view(r: CalendarRow) {
        // A stand-in has no id the ship knows, to read or to edit.
        if (r.id.startsWith("pending-") || r.id.startsWith("saved-")) return
        viewing = r
        // Edit is a button in this sheet, and it cannot open without
        // the event's rule breakdown. Read it now, while the owner is
        // reading the event, rather than after they have asked.
        if (r.cal !in readOnly) repo.prefetchEvent(r.id)
    }
    // A tapped reminder: its day, and the occurrence open on it. A
    // reminder is due soon, so the month on show holds it; until rows
    // that hold it are in, it waits.
    var openedPushTag by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(openPushTag, rows) {
        // Once per reminder: the rows come again as the calendar reads.
        if (openPushTag == null || openPushTag == openedPushTag) return@LaunchedEffect
        val r = calendarRowOfPushTag(openPushTag, rows.orEmpty()) ?: return@LaunchedEffect
        openedPushTag = openPushTag
        // Its day as the grid has it: an all-day row's in date-space, read
        // in the device's zone it opened on the day before west of UTC.
        val day = daysOf(r, zone).first()
        year = day.year
        month = day.month.number
        selected = day
        view(r)
        onOpenedPush()
    }
    fun tick(id: String, done: Boolean) {
        scope.launch {
            if (!repo.setDone(id, done)) status = repo.failedLine("Your node did not take the change.")
        }
    }
    /** Closes the editor and says what is happening; the calendar's
     *  answer, and the reads after it, take seconds on a busy ship. */
    fun say(doing: String, failed: String, body: suspend () -> Boolean) {
        status = doing
        // Done, only the "doing" line goes: what the body said of how it
        // went stays. It used to be cleared too, so a group share never
        // said whom it mailed, nor that it could mail nobody.
        scope.launch { val ok = body(); status = if (!ok) repo.failedLine(failed) else status.takeUnless { it == doing } }
    }
    fun act(doing: String, failed: String, body: suspend () -> Boolean) {
        editing = null
        say(doing, failed, body)
    }
    /** Delete [id]: gone from the screen now, back only if the ship refuses. */
    fun removeNow(id: String, doing: String, failed: String) {
        removing = removing + id
        act(doing, failed) {
            val w = repo.writeEvent(io.nisfeb.talon.calendar.deleteBody(id))
            if (w.ok) scope.launch { w.shown.join(); removing = removing - id } else removing = removing - id
            w.ok
        }
    }
    /** Answer an invitation, saying what did not go: the copy, or the word to its host. */
    fun answerInvite(key: String, host: String, st: String, cal: String) =
        say("Answering…", "Your node did not take the answer.") {
            val got = repo.answerInvite(key, st, cal) ?: return@say false
            status = when {
                !got.ok -> "The event could not be put on that calendar" + if (got.told) "; $host has your answer." else ", and $host could not be told yet. $RETOLD"
                !got.told -> "Answered, but $host could not be told yet: their node did not answer. $RETOLD"
                else -> null
            }
            true
        }
    /** The owner's own answer: to the host for a copy of another ship's event, else on the event (a Google invitation). */
    fun answer(r: CalendarRow, st: String) {
        viewing = null
        if (r.host.isNotEmpty()) answerInvite("${r.host}/${r.id}", r.host, st, r.cal)
        else say("Answering…", "Your node did not take the answer.") {
            // Refused when the event names no guest who is the owner;
            // looked for behind the write, which leaving does not stop.
            val since = nowMs()
            val (ok, check) = repo.carry {
                val ok = repo.writeEvent(rsvpBody(r.id, r.cal, st)).ok
                ok to if (!ok) null else repo.behind { repo.refusalOfSave(r.id, since, "rsvp") { "Your answer to \"${r.name}\" was not taken: $it" } }
            }
            check?.await()?.let { repo.heard(); status = "Not answered: $it" }
            ok
        }
    }
    // Sending an event on: to a chat as a message, by mail with an
    // invite file, or to a group, which is its channel and every ship
    // in it at the time.
    var sharingRow by remember { mutableStateOf<CalendarRow?>(null) }
    var sharingToGroup by remember { mutableStateOf(false) }
    var mailingRow by remember { mutableStateOf<CalendarRow?>(null) }
    var postTo by remember { mutableStateOf<String?>(null) }
    var pickingPostTo by remember { mutableStateOf(false) }
    val contactMap = db?.let { io.nisfeb.talon.ui.rememberContactMap(it).value }
    fun labelOf(whom: String) = contactMap?.conversationLabel(whom) ?: whom
    fun whenLineOf(r: CalendarRow): String {
        val day = daysOf(r, zone).first()
        val d = "${d3(day.dayOfWeek)} ${day.day} ${MonthNames.ENGLISH_ABBREVIATED.names[day.month.number - 1]} ${day.year}"
        return if (r.isTask) (r.dueLabel()?.let { "$it" } ?: "No due date") else "$d · ${spanLabel(r, day, zone, twentyFourHour)}"
    }
    fun textOf(r: CalendarRow): String {
        // A card with Add on it, for whoever sees it. A task is not an event to add.
        if (r.isTask) return io.nisfeb.talon.calendar.eventShareText(r.name, whenLineOf(r), r.location, r.note, r.tags)
        return io.nisfeb.talon.calendar.eventCardMessage(r.name, whenLineOf(r), r.location, r.note, r.tags, r.l, r.r)
    }
    fun icsOf(r: CalendarRow) = io.nisfeb.talon.calendar.eventIcs(r.id, r.name, r.location, r.note, r.l, r.r, r.all)
    suspend fun mailEvent(r: CalendarRow, to: List<String>): Boolean {
        val m = mail ?: return false
        // A task is not an event to import; the text alone carries it.
        val hash = if (r.isTask) null else io.nisfeb.talon.util.runSuspendCatching { m.uploadBlob(icsOf(r).encodeToByteArray()) }.getOrNull()
        val refs = hash?.let { listOf(io.nisfeb.talon.mail.AttachRef("event.ics", "text/calendar", it)) }.orEmpty()
        return m.send(to, r.name.ifBlank { "An event" }, textOf(r), null, refs)
    }
    fun shareToChat(r: CalendarRow, whom: String) {
        val c = chat ?: return
        say("Sending to ${labelOf(whom)}…", "The message did not go.") { repo.carry { io.nisfeb.talon.util.runSuspendCatching { c.send(whom, textOf(r)) }.isSuccess } }
    }
    fun shareToGroup(r: CalendarRow, whom: String) {
        val c = chat ?: return
        val d = db ?: return
        say("Sharing with ${labelOf(whom)}…", "The group could not be reached.") { repo.carry {
            val flag = d.groups().channelGroupFor(whom)?.groupFlag ?: return@carry false
            // Null: the roster could not be read, so no invites were mailed -- not the same as none.
            val members = io.nisfeb.talon.util.runSuspendCatching { c.fetchGroupAdmin(flag)?.members?.map { it.ship } }.getOrNull()?.filter { it != ourShip }
            val posted = io.nisfeb.talon.util.runSuspendCatching { c.send(whom, textOf(r)) }.isSuccess
            val mailed = members.isNullOrEmpty() || mailEvent(r, members)
            // Half of it done is said as that half: "could not be
            // reached" after the post went out had people share again,
            // and post twice.
            status = when {
                !posted && !mailed -> return@carry false
                !mailed -> "Posted to ${labelOf(whom)}, but the invite could not be mailed to its members."
                !posted -> "Mailed the invite to ${members!!.size} ${if (members.size == 1) "person" else "people"}, but the post to ${labelOf(whom)} did not go."
                members == null -> "Posted to ${labelOf(whom)}. The member list could not be read, so no invites were mailed."
                members.isEmpty() -> "Posted to ${labelOf(whom)}."
                else -> "Posted to ${labelOf(whom)} and mailed the invite to ${members.size} ${if (members.size == 1) "person" else "people"}."
            }
            true
        } }
    }
    // A task shows the moment it is typed, in flight, until the
    // calendar's own copy arrives. The write belongs to the repo, so
    // leaving this screen does not lose it.
    val pendingTasks by repo.pendingTasks.collectAsState()
    fun openNewTask(
        name: String = "",
        due: LocalDate? = null,
        cal: String? = newEventCalendar(),
        note: String = "",
    ) {
        opens++
        editing = null to EventDraft(
            name = name,
            note = note,
            cat = EventCat.TODO,
            date = due ?: today,
            due = due,
            cal = cal,
            tags = tagFilter.toList(),
            priority = if (priorityKnown) 0 else null,
        )
        editingIdx = null
        editingAt = null
        editingSeries = null
    }

    // A title and nine controls do not fit a phone. The title was left a
    // few dip of a shared row and wrapped ONE LETTER TO A LINE, which made
    // the bar a quarter of the screen. Narrow gives the month and its
    // arrows their own line under the chips; the line limit is the guard
    // that stops any of this wrapping again.
    BoxWithConstraints(modifier) {
    val narrow = maxWidth < 600.dp
    fun step(days: Int) {
        selected = selected.plus(days, DateTimeUnit.DAY)
        year = selected.year; month = selected.month.number
    }
    val title = if (showTasks) "Tasks" else "${MonthNames.ENGLISH_ABBREVIATED.names[month - 1]} $year"
    val viewSwitch: @Composable (Modifier) -> Unit = { m ->
        io.nisfeb.talon.ui.ViewSwitch(listOf("Month", "Week"), if (weekView) 1 else 0, { repo.weekView.value = it == 1 }, m)
    }
    val monthSteps: @Composable () -> Unit = {
        if (!showTasks) {
            io.nisfeb.talon.ui.IconButton(tip = if (weekView) "Previous week" else "Previous month", onClick = { if (weekView) step(-7) else if (month == 1) { month = 12; year -= 1 } else month -= 1 }) {
                Icon(Icons.Filled.KeyboardArrowLeft, contentDescription = if (weekView) "Previous week" else "Previous month")
            }
            TextButton(onClick = { year = today.year; month = today.month.number; selected = today }) { Text("Today") }
            io.nisfeb.talon.ui.IconButton(tip = if (weekView) "Next week" else "Next month", onClick = { if (weekView) step(7) else if (month == 12) { month = 1; year += 1 } else month += 1 }) {
                Icon(Icons.Filled.KeyboardArrowRight, contentDescription = if (weekView) "Next week" else "Next month")
            }
            // Beside Today on a desktop; a phone gives it a line of its own under the chips.
            if (!narrow) viewSwitch(Modifier.padding(horizontal = 4.dp))
        }
    }
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            io.nisfeb.talon.ui.NavIcon(onBack = onBack)
            if (narrow) {
                Spacer(Modifier.weight(1f))
            } else {
                Text(
                    title,
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                monthSteps()
            }
            if (!tasksOnly) IconButton(onClick = { showTasks = !showTasks }) {
                if (showTasks) Icon(TalonIcons.CalendarMonth, contentDescription = "Month")
                else Icon(TalonIcons.Checklist, contentDescription = "Tasks")
            }
            io.nisfeb.talon.ui.IconButton(tip = "Refresh", onClick = { say("Refreshing…", "Your node did not answer.") { repo.refreshAll(); repo.error.value == null } }) {
                Icon(Icons.Filled.Refresh, contentDescription = "Refresh")
            }
            io.nisfeb.talon.ui.IconButton(tip = "Calendars", onClick = { managing = true }) {
                Icon(TalonIcons.Tune, contentDescription = "Calendars")
            }
        }
        when (availability) {
            CalendarAvailability.ABSENT -> {
                Text(
                    "This node has no calendar yet. The Today widget on the home page can install it.",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(16.dp),
                )
                return@Column
            }
            CalendarAvailability.SIGNED_OUT -> {
                Text("Signed out of your node.", modifier = Modifier.padding(16.dp))
                return@Column
            }
            else -> Unit
        }
        if (calendars.size > 1) {
            LazyRow(
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(calendars, key = { it.id }) { c ->
                    FilterChip(
                        selected = c.id !in hidden,
                        onClick = { repo.setHidden(c.id, c.id !in hidden) },
                        label = { Text(c.name.ifBlank { c.id }) },
                        leadingIcon = {
                            Box(Modifier.testTag("cal-dot-${c.id}").size(10.dp).clip(CircleShape).background(calendarColour(c.id, c.color)))
                        },
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
        }
        // Tags narrow what is shown, and nothing is ticked to begin
        // with, so the calendar opens showing everything. A menu rather
        // than a row of chips: a ship with twenty tags scrolled the row
        // sideways past whatever was being looked for.
        if (allTags.isNotEmpty()) {
            var tagsOpen by remember { mutableStateOf(false) }
            Box(Modifier.padding(start = 8.dp)) {
                TextButton(onClick = { tagsOpen = true }) {
                    Text(
                        when (tagFilter.size) {
                            0 -> "All tags"
                            1 -> "#" + tagFilter.first()
                            else -> "${tagFilter.size} tags"
                        },
                    )
                    Icon(Icons.Filled.KeyboardArrowDown, contentDescription = null, modifier = Modifier.size(18.dp))
                }
                androidx.compose.material3.DropdownMenu(expanded = tagsOpen, onDismissRequest = { tagsOpen = false }) {
                    if (tagFilter.isNotEmpty()) {
                        androidx.compose.material3.DropdownMenuItem(
                            text = { Text("Clear") },
                            onClick = { tagFilter = emptySet() },
                        )
                        androidx.compose.material3.HorizontalDivider()
                    }
                    allTags.forEach { t ->
                        val on = t in tagFilter
                        // Stays open: picking tags is usually picking
                        // more than one.
                        androidx.compose.material3.DropdownMenuItem(
                            text = { Text("#$t") },
                            leadingIcon = { Checkbox(checked = on, onCheckedChange = null) },
                            onClick = { tagFilter = if (on) tagFilter - t else tagFilter + t },
                        )
                    }
                }
            }
        }
        if (narrow && !showTasks) viewSwitch(Modifier.padding(horizontal = 14.dp, vertical = 2.dp))
        if (narrow) {
            Row(
                Modifier.fillMaxWidth().padding(start = 14.dp, end = 4.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                monthSteps()
            }
        }
        if (showTasks) {
            // Rows stay within reach of their dates on a wide window; a phone is narrower.
            io.nisfeb.talon.ui.CappedColumn(760.dp, Modifier.weight(1f)) {
                TasksView(
                    tasks = tasks?.filter { it.cal !in hidden && tagged(it.tags) }
                        ?.map { t -> pendingTicks[t.id]?.let { t.copy(done = it) } ?: t },
                    today = today,
                    nowMs = clock,
                    readOnly = readOnly,
                    colourOf = { t -> calendarColour(t.cal, t.color) },
                    status = status ?: error,
                    onTick = ::tick,
                    onOpen = { t ->
                        // The row's day is midnight UTC, as the window feed has it.
                        val dayMs = t.dueDate(TimeZone.currentSystemDefault())?.atTime(0, 0)?.toInstant(TimeZone.UTC)?.toEpochMilliseconds() ?: 0L
                        view(CalendarRow(id = t.id, cal = t.cal, meta = t.meta, cat = "todo", kind = "todo", all = true, l = dayMs, r = dayMs, done = t.done, priority = t.priority))
                    },
                    pending = pendingTasks,
                    onNewTask = { openNewTask() },
                    modifier = Modifier.fillMaxSize(),
                )
            }
            return@Column
        }
        val monthView: @Composable ColumnScope.(fill: Boolean) -> Unit = { fill ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
                listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun").forEach {
                    Text(
                        it, style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center, modifier = Modifier.weight(1f),
                    )
                }
            }
            Column(Modifier.testTag("month-grid").then(if (fill) Modifier.weight(1f) else Modifier)) {
            grid.chunked(7).forEach { week ->
                Row(Modifier.fillMaxWidth().then(if (fill) Modifier.weight(1f) else Modifier).padding(horizontal = 8.dp)) {
                    week.forEach { d ->
                        val inMonth = d.month.number == month
                        val isSel = d == selected
                        val dayRows = byDay[d].orEmpty()
                        BoxWithConstraints(
                            Modifier
                                .weight(1f)
                                // Beside the day list the grid fills its pane; above it, cells keep their shape.
                                .then(if (fill) Modifier.fillMaxHeight() else Modifier.aspectRatio(0.9f))
                                .padding(1.dp)
                                .testTag("month-cell-$d")
                                .selectedLook(isSel, RoundedCornerShape(6.dp))
                                .clickable { selected = d },
                        ) {
                            // Names where there is room to read them, a dot for each event where not.
                            val style = cellStyle(maxWidth.value)
                            val names = style == CellStyle.Names
                            // Large text needs larger rows: fixed ones cut "24" to "2" in today's circle.
                            val grow = androidx.compose.ui.platform.LocalDensity.current.fontScale.coerceAtLeast(1f)
                            val room = ((maxHeight.value - (24f + 14f) * grow) / (14f * grow + 2f)).toInt()
                            val summary = cellSummary(style, dayRows, room)
                            Column(Modifier.fillMaxSize(), horizontalAlignment = if (names) Alignment.Start else Alignment.CenterHorizontally) {
                                val inkColour = if (inMonth) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                                // Today is a filled number, not a filled cell.
                                if (d == today) {
                                    Box(
                                        Modifier.padding(2.dp).testTag("month-today").size(22.dp * grow).clip(CircleShape)
                                            .background(MaterialTheme.colorScheme.primary)
                                            .semantics { stateDescription = "Today" },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            "${d.day}",
                                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                            color = MaterialTheme.colorScheme.onPrimary,
                                            maxLines = 1, softWrap = false,
                                        )
                                    }
                                } else {
                                    Text(
                                        "${d.day}",
                                        maxLines = 1, softWrap = false,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = inkColour,
                                        modifier = Modifier.padding(horizontal = 6.dp).padding(top = 4.dp, bottom = 2.dp).height(18.dp * grow),
                                    )
                                }
                                if (names) {
                                    summary.shown.forEach { r ->
                                        Row(
                                            Modifier.fillMaxWidth().padding(horizontal = 3.dp, vertical = 1.dp).height(14.dp * grow),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Box(Modifier.width(3.dp).fillMaxHeight().clip(RoundedCornerShape(2.dp)).background(colourOf(r).copy(alpha = if (r.done) 0.3f else 1f)))
                                            Text(
                                                r.name.ifBlank { "(untitled)" },
                                                style = MaterialTheme.typography.labelSmall,
                                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                                                color = if (r.done) MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f) else MaterialTheme.colorScheme.onSurface,
                                                modifier = Modifier.padding(start = 3.dp),
                                            )
                                        }
                                    }
                                } else {
                                    Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
                                        summary.shown.forEach { r ->
                                            Box(Modifier.testTag("month-dot").size(5.dp).clip(CircleShape).background(colourOf(r).copy(alpha = if (r.done) 0.3f else 1f)))
                                        }
                                    }
                                }
                                if (summary.more > 0) {
                                    Text(
                                        "+${summary.more}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(horizontal = if (names) 6.dp else 0.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
            }
        }
        // The selected day's events: under the grid, or beside a month where the window has room.
        val dayPane: @Composable ColumnScope.() -> Unit = {
            Row(
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "${d3(selected.dayOfWeek)} ${selected.day} ${MonthNames.ENGLISH_ABBREVIATED.names[selected.month.number - 1]}",
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
                // Unanswered invitations, a tap from where they are answered.
                val unanswered = invites?.count { it.status.isEmpty() } ?: 0
                if (unanswered > 0) {
                    TextButton(onClick = { managing = true }) { Text("$unanswered invitation" + if (unanswered == 1) "" else "s") }
                }
            }
            status?.let {
                if (it.endsWith("…")) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp))
                Text(
                    it, style = MaterialTheme.typography.bodySmall,
                    color = if (it.endsWith("…")) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            }
            error?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 16.dp))
            }
            notice?.let {
                Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                    TextButton(onClick = { repo.clearNotice() }) { Text("OK") }
                }
            }
            val dayRows = byDay[selected].orEmpty()
            // Read here, with the rows they changed with: read in an item,
            // a row from before the change could meet the state after it.
            val dayNow = selected
            val editsNow = pendingEdits
            Box(Modifier.weight(1f).fillMaxWidth()) {
                if (rows == null) {
                    Text("Looking…", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(16.dp))
                } else if (dayRows.isEmpty()) {
                    Text("Nothing on this day.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(16.dp))
                } else {
                    // Room under the last row for the button below: it sat on
                    // the bottom rows' times and their "Done".
                    LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 88.dp)) {
                        items(dayRows, key = { "${it.id}/${it.idx}" }) { r ->
                            val ghost = r.id.startsWith("pending-") || r.id in editsNow
                            Row(
                                Modifier.fillMaxWidth().clickable(enabled = !ghost && !r.id.startsWith("saved-")) { view(r) }.alpha(if (ghost) 0.45f else 1f).padding(horizontal = 16.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                if (r.isTask) {
                                    Checkbox(checked = r.done, onCheckedChange = { tick(r.id, it) }, enabled = r.cal !in readOnly, modifier = Modifier.size(24.dp))
                                }
                                Box(Modifier.testTag("event-dot-${r.id}").size(10.dp).clip(CircleShape).background(colourOf(r)))
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        r.name.ifBlank { "(untitled)" }, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                        textDecoration = if (r.done) TextDecoration.LineThrough else null,
                                    )
                                    val line = listOf(r.location.ifBlank { r.note }, r.tags.joinToString(" ") { "#$it" })
                                        .filter { it.isNotBlank() }.joinToString(" · ")
                                    if (line.isNotBlank()) Text(line, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                if (!r.alarms.isNullOrEmpty()) {
                                    Icon(Icons.Filled.Notifications, contentDescription = "Has reminders", tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(14.dp))
                                }
                                Text(if (ghost) "syncing…" else spanLabel(r, dayNow, zone, twentyFourHour), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            HorizontalDivider(Modifier.padding(start = 36.dp))
                        }
                    }
                }
                FloatingActionButton(onClick = ::openNew, modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp)) {
                    Icon(Icons.Filled.Add, contentDescription = "New event")
                }
            }
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            if (!weekView && maxWidth >= io.nisfeb.talon.ui.ExpandedThreshold) {
                Row(Modifier.fillMaxSize()) {
                    Column(Modifier.weight(3f).fillMaxHeight().padding(bottom = 8.dp)) { monthView(true) }
                    VerticalDivider()
                    Column(Modifier.weight(2f).fillMaxHeight()) { dayPane() }
                }
            } else {
                Column(Modifier.fillMaxSize()) {
                    if (weekView) {
                        val weekStart = selected.minus(selected.dayOfWeek.isoDayNumber - 1, DateTimeUnit.DAY)
                        WeekGrid(
                            weekStart = weekStart,
                            selected = selected,
                            today = today,
                            byDay = byDay,
                            zone = zone,
                            twentyFourHour = twentyFourHour,
                            colourOf = ::colourOf,
                            onSelect = { selected = it },
                            onOpen = ::view,
                            modifier = Modifier.fillMaxWidth().height(360.dp),
                        )
                    } else {
                        monthView(false)
                    }
                    HorizontalDivider(Modifier.padding(top = 4.dp))
                    dayPane()
                }
            }
        }
    }
    }

    viewing?.let { r ->
        // Deleting asks once, here in the details, and closes on the tap.
        var confirmDelete by remember(r.id) { mutableStateOf(false) }
        var moreOpen by remember(r.id) { mutableStateOf(false) }
        val calName = calendars.firstOrNull { it.id == r.cal }?.let { it.name.ifBlank { it.id } }
        val readOnlyHere = r.cal in readOnly
        // The dialog is a window of its own, handed the platform's link
        // handler again: urb:// and talon:// links in the place or the note
        // went to the system instead of to Talon. The app's goes in with it.
        val links = androidx.compose.ui.platform.LocalUriHandler.current
        TalonDialog(
            onDismissRequest = { viewing = null },
            title = r.name.ifBlank { "(untitled)" },
            confirm = if (readOnlyHere) null else DialogAction("Edit") { viewing = null; openRow(r) },
            cancel = DialogAction("Close") { viewing = null },
            text = {
              androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalUriHandler provides links) {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    val whenText = when {
                        r.isTask -> (r.dueLabel() ?: "No due date") + (if (r.done) " · done" else "") +
                            (io.nisfeb.talon.calendar.priorityBand(r.priority)?.let { " · $it priority" } ?: "")
                        else -> {
                            // The row's own day, not whatever day is selected now.
                            val day = daysOf(r, zone).first()
                            "${d3(day.dayOfWeek)} ${day.day} ${MonthNames.ENGLISH_ABBREVIATED.names[day.month.number - 1]} · ${spanLabel(r, day, zone, twentyFourHour)}" +
                                if (r.repeats) " · repeats ${r.kind}" else ""
                        }
                    }
                    Text(whenText, style = MaterialTheme.typography.bodyMedium)
                    r.alarms?.let { io.nisfeb.talon.calendar.alarmsOf(it) }?.takeIf { it.isNotEmpty() }?.let { alarms ->
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Icon(Icons.Filled.Notifications, contentDescription = "Reminders", tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                            Text(alarms.joinToString(", ") { io.nisfeb.talon.calendar.alarmLabel(it, zone, twentyFourHour, untimed = r.all) }, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    val uriHandler = androidx.compose.ui.platform.LocalUriHandler.current
                    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
                    fun open(uri: String) { runCatching { uriHandler.openUri(uri) }.onFailure { status = "Nothing here opens that." } }
                    fun copy(text: String) { clipboard.setText(androidx.compose.ui.text.AnnotatedString(text)); status = "Copied." }
                    // A meeting: its join link, whose invitation a copy is, who
                    // else is asked and how they answered, and the owner's answer.
                    joinLink(r.meta)?.let { link -> Button(onClick = { open(link) }) { Text("Join") } }
                    val guests = remember(r.meta) { guestsOf(r.meta) }
                    val others = guests.filter { !it.self }
                    val guestLine = listOfNotNull(
                        r.host.takeIf { it.isNotEmpty() }?.let { "From $it" },
                        others.takeIf { it.isNotEmpty() }?.let { "Guests: " + it.joinToString(", ") { g -> "${g.label} (${answerWords(g.status)})" } },
                    ).joinToString(". ")
                    if (guestLine.isNotEmpty()) Text(guestLine, style = MaterialTheme.typography.bodyMedium)
                    val me = guests.firstOrNull { it.self }
                    if (me != null && !readOnlyHere) {
                        androidx.compose.foundation.layout.FlowRow(itemVerticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            ANSWERS.forEach { (st, label) ->
                                FilterChip(selected = me.status == st, onClick = { answer(r, st) }, label = { Text(label) })
                            }
                        }
                    }
                    if (r.location.isNotBlank()) {
                        // The place: on the map, or copied.
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Icon(Icons.Filled.Place, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                            androidx.compose.foundation.text.selection.SelectionContainer(Modifier.weight(1f)) {
                                Text(r.location, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.clickable { open(mapsSearchUri(r.location)) })
                            }
                            io.nisfeb.talon.ui.IconButton(tip = "Copy the place", onClick = { copy(r.location) }, modifier = Modifier.size(32.dp)) {
                                Icon(TalonIcons.ContentCopy, contentDescription = "Copy the place", modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                    // Phone numbers in the place or the note: dialled, or copied.
                    phoneNumbersIn(r.location + "\n" + r.note).forEach { phone ->
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Icon(Icons.Filled.Phone, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                            // Dialled only where there is a phone to dial; copied anywhere.
                            Text(
                                phone, style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f).then(if (io.nisfeb.talon.ui.isPhoneDialSupported) Modifier.clickable { open(telUri(phone)) } else Modifier),
                            )
                            io.nisfeb.talon.ui.IconButton(tip = "Copy the number", onClick = { copy(phone) }, modifier = Modifier.size(32.dp)) {
                                Icon(TalonIcons.ContentCopy, contentDescription = "Copy the number", modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                    // Links in the place or the note: opened, or copied.
                    urlsIn(r.location + "\n" + r.note).forEach { url ->
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Icon(TalonIcons.Link, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                            Text(url, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.accentInk, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).clickable { open(openableUrl(url)) })
                            io.nisfeb.talon.ui.IconButton(tip = "Copy the link", onClick = { copy(url) }, modifier = Modifier.size(32.dp)) {
                                Icon(TalonIcons.ContentCopy, contentDescription = "Copy the link", modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                    if (r.note.isNotBlank()) {
                        androidx.compose.foundation.text.selection.SelectionContainer {
                            Text(r.note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    if (r.tags.isNotEmpty()) Text(r.tags.joinToString(" ") { "#$it" }, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Box(Modifier.size(10.dp).clip(CircleShape).background(colourOf(r)))
                        Text(
                            (calName ?: r.cal) + if (readOnlyHere) " · shared with you, read-only" else "",
                            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    // What a person does with an event, in the order they
                    // do it: read it, tick it off, edit it. Eight text
                    // buttons of equal weight were the reason this window
                    // read as a list of options rather than an event, so
                    // the ones that are neither frequent nor reversible
                    // are behind a word.
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (!readOnlyHere && r.isTask) {
                            TextButton(onClick = { tick(r.id, !r.done); viewing = null }) { Text(if (r.done) "Reopen" else "Done") }
                        }
                        if (!readOnlyHere && r.repeats) {
                            TextButton(onClick = {
                                val idx = r.idx
                                act("Skipping this one…", "Your node did not skip it.") {
                                    repo.pokeEvent(buildJsonObject { put("action", "skip-event"); put("id", r.id); put("idx", idx) })
                                }
                                viewing = null
                            }) { Text("Skip this one") }
                        }
                        Spacer(Modifier.weight(1f))
                        val sharable = chat != null && db != null
                        if (sharable || !readOnlyHere) {
                            Box {
                                TextButton(onClick = { moreOpen = true }) { Text("More") }
                                androidx.compose.material3.DropdownMenu(expanded = moreOpen, onDismissRequest = { moreOpen = false }) {
                                    if (sharable) {
                                        androidx.compose.material3.DropdownMenuItem(
                                            text = { Text("Send to a chat") },
                                            onClick = { moreOpen = false; sharingRow = r; sharingToGroup = false; viewing = null },
                                        )
                                        if (mail != null) {
                                            androidx.compose.material3.DropdownMenuItem(
                                                text = { Text("Mail") },
                                                onClick = { moreOpen = false; mailingRow = r; viewing = null },
                                            )
                                            androidx.compose.material3.DropdownMenuItem(
                                                text = { Text("Share with a group") },
                                                onClick = { moreOpen = false; sharingRow = r; sharingToGroup = true; viewing = null },
                                            )
                                        }
                                    }
                                    if (!readOnlyHere) {
                                        if (sharable) androidx.compose.material3.HorizontalDivider()
                                        androidx.compose.material3.DropdownMenuItem(
                                            text = {
                                                Text(
                                                    if (r.repeats) "Delete series" else "Delete",
                                                    color = MaterialTheme.colorScheme.error,
                                                )
                                            },
                                            onClick = { moreOpen = false; confirmDelete = true },
                                        )
                                    }
                                }
                            }
                        }
                    }
                    // Asked for, and asked again: the second tap is the
                    // one that deletes, and it says what it will take.
                    if (confirmDelete && !readOnlyHere) {
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                if (r.repeats) "Delete every occurrence of \"${r.name}\"?" else "Delete \"${r.name}\"?",
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = { confirmDelete = false }) { Text("Keep") }
                            TextButton(onClick = {
                                removeNow(r.id, if (r.repeats) "Deleting the series…" else "Deleting…", "Your node did not delete \"${r.name}\"; it is still there.")
                                viewing = null
                            }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
                        }
                    }
                }
              }
            },
        )
    }
    sharingRow?.let { r ->
        if (db != null) PickConversationDialog(
            db = db,
            title = if (sharingToGroup) "Share with which group?" else "Send to which chat?",
            onlyGroups = sharingToGroup,
            onDismiss = { sharingRow = null },
            onPick = { whom -> if (sharingToGroup) shareToGroup(r, whom) else shareToChat(r, whom); sharingRow = null },
        )
    }
    if (pickingPostTo && db != null) {
        PickConversationDialog(db = db, title = "Post the event to which chat?", onDismiss = { pickingPostTo = false }, onPick = { postTo = it; pickingPostTo = false })
    }
    mailingRow?.let { r ->
        var to by remember(r.id) { mutableStateOf("") }
        // A word name stands for its ship here too; what resolves to nobody stays as typed and is refused below.
        val ships = to.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            .map { io.nisfeb.talon.ui.NameToShip.one(it) ?: io.nisfeb.talon.urbit.normalisePatp(it) }
        TalonDialog(
            onDismissRequest = { mailingRow = null },
            title = "Mail the event",
            confirm = DialogAction("Send", enabled = ships.isNotEmpty() && ships.all { isValidPatp(it) }) {
                    mailingRow = null
                    say("Mailing the invite…", "The mail did not go.") { mailEvent(r, ships) }
                },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("The invite goes as text with an .ics file any calendar imports.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    OutlinedTextField(value = to, onValueChange = { to = it }, label = { Text("To, people separated by commas") }, placeholder = { Text("~sampel-palnet, ~zod") }, modifier = Modifier.fillMaxWidth())
                    io.nisfeb.talon.ui.ShipSuggestions(to, onPick = { to = it }, separator = ", ")
                }
            },
        )
    }
    editing?.let { (id, draft) ->
        EventEditor(
            initial = draft,
            existing = id != null,
            taskOnly = showTasks && id == null && draft.cat == EventCat.TODO,
            recurringOccurrence = id != null && draft.repeats && editingIdx != null,
            calendars = calendars.filter { it.id !in readOnly },
            zones = zones,
            meetings = meetings == true,
            allTags = allTags,
            twentyFourHour = twentyFourHour,
            zone = zone,
            postToLabel = if (id == null && chat != null && db != null) (postTo?.let { labelOf(it) } ?: "") else null,
            onChoosePostTo = { pickingPostTo = true },
            onClearPostTo = { postTo = null },
            failed = editFailed,
            onDismiss = { editing = null; postTo = null; editFailed = null },
            onSave = onSave@{ d, editScope ->
                editFailed = null
                // A new task goes on the list at once and is written behind it.
                if (id == null && d.cat == EventCat.TODO && postTo == null) {
                    editing = null
                    repo.addTask(d) { status = it }
                    return@onSave
                }
                val idx = editingIdx
                val at = editingAt
                val series = editingSeries
                // The one-off went in but the ship would not skip the old.
                var halfDone = false
                val bothKept = "\"${d.name.trim()}\" is on its new day and time, but the node kept the old one too: open it and choose Skip this one."
                // The calendar acks a poke before it reads it, and keeps
                // why it refused one: looked for after [savedAt], under the
                // poke's id, an add's being "" (it has none of its own).
                val savedAt = nowMs()
                val lookFor = id ?: ""
                var refused: String? = null
                // The old two steps' skip went: refused, both are kept.
                var skipped = false
                val ghost = if (id == null) placeholderFor(d) else null
                // A new event's card, posted once the calendar has kept it:
                // one for an event it refused pointed at nothing.
                val target = postTo?.takeIf { id == null && chat != null && ghost != null }
                val card = if (target != null) textOf(ghost!!) else null
                if (ghost != null) pendingRows = pendingRows + ghost
                if (id != null) pendingEdits = pendingEdits + (id to d)
                act(if (id == null) "Adding…" else "Saving…", "Your node did not take the change; \"${d.name.trim()}\" is as it was.") {
                    // The whole write on the repo's scope: leaving the screen
                    // no longer cancels it partway (a series edit is two pokes).
                    val (written, check) = repo.carry {
                        // A ticked task opened from its row lacks when it was
                        // done; read it here, behind the closed editor, or the
                        // save would stamp it done now.
                        val d = if (id != null && d.cat == EventCat.TODO && d.done && d.doneMs == null) {
                            d.copy(doneMs = repo.eventDetail(id)?.get("done_ms")?.jsonPrimitive?.longOrNull)
                        } else d
                        val w = when {
                            id == null || idx == null || series == null ->
                                repo.writeEvent(eventBody(d, id))
                            editScope == EditScope.ALL ->
                                repo.writeEvent(eventBody(seriesEdit(d, opened = series.second, series = series.first), id))
                            // One step, as the page has sent it since calendar
                            // 18: in two, a cap kept and an add refused lost
                            // every occurrence that followed.
                            // ponytail: a calendar older than 18 drops it, the series as it was
                            editScope == EditScope.FOLLOWING ->
                                repo.writeEvent(splitBody(d, id, home = series.first.cal, idx = idx))
                            // One step where the calendar has it: the occurrence
                            // becomes the series' own exception, and on Google
                            // it moves for every guest.
                            at != null && repo.editsAt() ->
                                repo.writeEvent(editAtBody(d, id, home = series.first.cal, atMs = at))
                            // Add, then skip the old, once the add is known
                            // kept: skipping first, or on the ship's ack alone,
                            // lost the occurrence whenever the add was refused.
                            else -> {
                                val one = repo.writeEvent(onlyBody(d), readBack = false)
                                if (!one.ok) null
                                else {
                                    refused = repo.refusalOfSave("", savedAt, "add-event") { "\"${d.name.trim()}\" was not saved: $it" }
                                    // Its stand-in goes with it: nothing reads it back.
                                    if (refused != null) run { one.undo(); null }
                                    else repo.writeEvent(buildJsonObject { put("action", "skip-event"); put("id", id); put("idx", idx) })
                                        .also { halfDone = !it.ok; skipped = true }
                                }
                            }
                        }
                        // Taken, then perhaps refused: looked for here, on the
                        // repo's scope, so leaving the calendar mid-save loses
                        // neither the refusal nor the card.
                        w to if (w?.ok != true || halfDone) null else repo.behind {
                            val why = repo.refusalOfSave(lookFor, savedAt, w?.action) { if (skipped) bothKept else "\"${d.name.trim()}\" was not saved: $it" }
                            // Here, not on this screen's scope: left, the refused
                            // edit stayed on the home page until the reading gave up.
                            if (why != null) w?.undo()
                            val unposted = why == null && target != null &&
                                io.nisfeb.talon.util.runSuspendCatching { chat!!.send(target, card!!) }.isFailure
                            why to unposted
                        }
                    }
                    val ok = written?.ok == true || halfDone
                    // Not reopened: saving again would add it twice.
                    if (halfDone) status = bothKept
                    if (ghost != null) pendingRows = pendingRows - ghost
                    if (id != null) pendingEdits = pendingEdits - id
                    if (refused != null) repo.heard()
                    // Not saved: the editor back with what was typed, and why.
                    // It closed for good, and a ship down for a restart lost the edit.
                    if (!ok && editing == null) {
                        editFailed = refused?.let { "Not saved: $it" } ?: repo.failedLine("Your node did not take the change.")
                        editing = id to d
                    }
                    if (ok) {
                        // Saved, and said so now; shown as saved until the
                        // ship's own copy comes back in. A one-off the repo
                        // has put in its lists itself, for every screen.
                        val kept = ghost?.takeIf { written?.placed != true }?.copy(id = "saved-" + ghost.id)
                        if (kept != null) savedRows = savedRows + kept
                        if (id != null) savedEdits = savedEdits + (id to d)
                        scope.launch {
                            written!!.shown.join()
                            if (kept != null) savedRows = savedRows - kept
                            if (id != null) savedEdits = savedEdits - id
                        }
                        if (target != null) postTo = null
                        // Refused: the editor back, as the page's "Not saved",
                        // with where its card was to go.
                        if (check != null) scope.launch {
                            val (why, unposted) = check.await()
                            // Said when it does not go: the event is made either way.
                            if (unposted) status = "The event is on the calendar, but posting it to ${labelOf(target!!)} did not go."
                            if (why == null) return@launch
                            repo.heard()
                            if (kept != null) savedRows = savedRows - kept
                            if (id != null) savedEdits = savedEdits - id
                            when {
                                skipped -> status = bothKept
                                editing == null -> {
                                    editFailed = "Not saved: $why"; editing = id to d; if (target != null) postTo = target
                                    // The editor says it: not under it as well.
                                    if (status == "\"${d.name.trim()}\" was not saved: $why") status = null
                                }
                                else -> status = "Not saved: $why"
                            }
                        }
                    }
                    ok
                }
            },
            onDelete = if (id == null) null else {
                {
                    removeNow(id, if (draft.repeats) "Deleting the series…" else "Deleting…", "Your node did not delete \"${draft.name.trim()}\"; it is still there.")
                }
            },
            onSkip = if (id == null || editingIdx == null) null else {
                {
                    val idx = editingIdx!!
                    act("Skipping this one…", "Your node did not skip it.") {
                        repo.pokeEvent(buildJsonObject { put("action", "skip-event"); put("id", id); put("idx", idx) })
                    }
                }
            },
        )
    }
    if (managing) {
        var deviceZone by remember { mutableStateOf<String?>(null) }
        LaunchedEffect(Unit) { deviceZone = repo.deviceZone() }
        // Read again on opening, where they are answered.
        LaunchedEffect(Unit) { if (repo.meetings.value != false) repo.refreshInvites() }
        CalendarsDialog(
            calendars = calendars,
            shares = shares,
            invites = invites,
            onAnswerInvite = { inv, st, cal -> answerInvite(inv.key, inv.host, st, cal) },
            zone = zoneId,
            zones = zones,
            sync = syncRows,
            conflicts = conflicts,
            onClearConflicts = { say("Clearing…", "Your node did not clear them.") { repo.clearConflicts() } },
            defaultCalendar = defaultCalendar,
            onSetDefaultCalendar = { repo.defaultCalendar.value = it },
            onMove = repo::moveCalendar,
            deviceZone = deviceZone,
            onSetZone = { z -> act("Setting the zone…", "Your node did not take the zone.") { repo.setZone(z) } },
            leadMin = leadMin,
            onSetLeadMin = { m -> act("Saving…", "Your node did not take the change.") { repo.setLeadMin(m) } },
            onDismiss = { managing = false },
            status = status,
            onMakeLocal = { id -> say("Making it local…", "Your node would not make that calendar local.") { repo.makeLocal(id) } },
            onOpenWebSettings = onOpenWebSettings,
            onShare = { id, ship, edit ->
                status = "Sharing with $ship…"
                scope.launch {
                    status = try {
                        when (repo.share(id, ship, edit)) {
                            null -> "Your node would not share that calendar."
                            false -> "$ship could not be reached (down, or no calendar there yet). The share is recorded; share again once it is up to send the offer."
                            true -> null
                        }
                    } catch (e: io.nisfeb.talon.mail.AuspexError.Unreachable) {
                        "Your node could not be reached; nothing was shared."
                    }
                }
            },
            onRevoke = { id, ship -> say("Revoking…", "Your node did not revoke it.") { repo.revoke(id, ship) } },
            onAccept = { key -> say("Accepting…", "Your node would not accept that offer.") { repo.accept(key) } },
            onDecline = { key -> say("Declining…", "Your node did not decline it.") { repo.decline(key) } },
            onSync = { say("Syncing…", "A sync did not start; the rows say which.") { repo.syncNow() } },
            onAdd = { name, colour ->
                val id = io.nisfeb.talon.calendar.newCalendarId(name, calendars.map { it.id })
                say("Adding \"$name\"…", "Your node did not add the calendar.") {
                    repo.poke(buildJsonObject { put("action", "add-calendar"); put("id", id); put("name", name); put("color", colour) })
                }
            },
            onEdit = { id, name, colour ->
                say("Saving…", "Your node did not take the change.") { repo.poke(buildJsonObject { put("action", "edit-calendar"); put("id", id); put("name", name); put("color", colour) }) }
            },
            onDelete = { id -> say("Deleting the calendar…", "Your node did not delete it.") { repo.poke(buildJsonObject { put("action", "del-calendar"); put("id", id) }) } },
        )
    }
}

private fun d3(d: DayOfWeek) = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")[d.isoDayNumber - 1]

/** A task row's due day, or null when it has none. */
private fun CalendarRow.dueLabel(): String? {
    val d = dueDay() ?: return null
    return "Due ${d.day} ${MonthNames.ENGLISH_ABBREVIATED.names[d.month.number - 1]}"
}

/** When a row is, on the day being looked at. */
internal fun spanLabel(r: CalendarRow, day: LocalDate, zone: TimeZone, twentyFourHour: Boolean): String {
    if (r.isTask) return listOfNotNull(if (r.done) "Done" else "Due", io.nisfeb.talon.calendar.priorityBand(r.priority)).joinToString(" · ")
    if (r.all) return "All day"
    val s = Instant.fromEpochMilliseconds(r.l).toLocalDateTime(zone)
    val e = Instant.fromEpochMilliseconds(r.r).toLocalDateTime(zone)
    fun t(x: kotlinx.datetime.LocalDateTime) = io.nisfeb.talon.ui.SkyClock.clockLabel(x.hour * 60 + x.minute, twentyFourHour)
    val toMidnight = r.r == io.nisfeb.talon.calendar.midnightAfter(r.l, zone)
    return when {
        s.date == day && toMidnight && s.hour == 0 && s.minute == 0 -> "All day"
        // An end at midnight is the end of this day, not a time on the next.
        s.date == day && (e.date == day || toMidnight) -> "${t(s)}–${t(e)}"
        s.date == day -> "from ${t(s)}"
        e.date == day -> "until ${t(e)}"
        else -> "All day"
    }
}

private val NUMBER_KEYS = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number)

/** The colours an entry can be given here: a spread that reads on light and dark. */
private val ENTRY_COLOURS = listOf(
    "#c0392b", "#d35400", "#f39c12", "#27ae60", "#16a085", "#2980b9", "#1e3a5f", "#8e44ad", "#7f8c8d",
)

/** The event form: the whole series, this one only, or this and following. */
@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun EventEditor(
    initial: EventDraft,
    existing: Boolean,
    /** Opened from the Tasks screen to create a task: keeps the form on tasks rather than offering event kinds. */
    taskOnly: Boolean = false,
    recurringOccurrence: Boolean,
    calendars: List<CalendarInfo>,
    zones: List<String>,
    /** Whether the calendar has guests and video calls (version 34); an older one would keep them as words that do nothing. */
    meetings: Boolean = false,
    /** Every tag in use, offered as the field is typed in. */
    allTags: List<String>,
    twentyFourHour: Boolean,
    /** Where a reminder set for a moment is read. */
    zone: TimeZone,
    /** For a new event: the chat it will be posted to, "" for none yet, null when posting is off. */
    postToLabel: String? = null,
    onChoosePostTo: () -> Unit = {},
    onClearPostTo: () -> Unit = {},
    /** Why the save this editor reopened from did not go. */
    failed: String? = null,
    onDismiss: () -> Unit,
    onSave: (EventDraft, EditScope) -> Unit,
    onDelete: (() -> Unit)?,
    onSkip: (() -> Unit)?,
) {
    var d by remember { mutableStateOf(initial) }
    var editScope by remember { mutableStateOf(EditScope.ALL) }
    // One occurrence made the series' own exception (edit-at) stays on the
    // series' calendar, as on the calendar's page: a calendar picked for it
    // was dropped without a word, so none is offered.
    val keepsCalendar = recurringOccurrence && meetings && editScope == EditScope.ONLY
    var zoneText by remember { mutableStateOf(initial.zone.orEmpty()) }
    // The zone it came with is kept. Where the list did not load, any this device knows will do.
    fun zoneKnown(z: String) = z in zones || z == initial.zone || (zones.isEmpty() && runCatching { TimeZone.of(z) }.isSuccess)
    // As typed: a field that would not go empty turned "1" into "13" on the way to "3".
    var daysText by remember { mutableStateOf(initial.spanDays.toString()) }
    var everyText by remember { mutableStateOf(initial.periodMin.toString()) }
    var confirmDelete by remember { mutableStateOf(false) }
    var pickingDate by remember { mutableStateOf(false) }
    var pickingUntil by remember { mutableStateOf(false) }
    var pickingEnd by remember { mutableStateOf(false) }
    // Keyed on it: a refusal that comes back before a frame reopens this
    // editor without it ever leaving the screen, and the why was lost.
    var problem by remember(failed) { mutableStateOf(failed) }
    val fieldFocus = remember { androidx.compose.ui.focus.FocusRequester() }
    LaunchedEffect(Unit) { runCatching { fieldFocus.requestFocus() } }
    // A tap outside closes it only while nothing has changed: a slip of
    // the thumb lost a half-written event. Cancel always closes it.
    val untouched = d == initial && zoneText == initial.zone.orEmpty()
    // Zone, reminders, guests and a call are folded away until they are set.
    // An event that has any of them, or a refusal about them, opens it.
    val hasMore = d.zone != null || zoneText.isNotBlank() || (d.cat != EventCat.TODO && !d.alarms.isNullOrEmpty()) ||
        d.guests?.isNotBlank() == true || (d.cat == EventCat.TIMED && d.call != null && d.call != VideoCall.NONE) ||
        (d.cat != EventCat.TODO && (!guestText(d.otherMeta).isNullOrBlank() || callOf(d.otherMeta) != VideoCall.NONE))
    var more by remember { mutableStateOf(existing && hasMore) }
    LaunchedEffect(problem) {
        val said = problem
        if (said != null && ("zone" in said || "uest" in said || "Meet" in said)) more = true
    }

    if (confirmDelete && onDelete != null) io.nisfeb.talon.ui.ConfirmDestructive(
        title = if (recurringOccurrence) "Delete the series?" else if (d.cat == EventCat.TODO) "Delete this task?" else "Delete this event?",
        text = if (recurringOccurrence) "Every occurrence of \"${initial.name}\" goes." else "\"${initial.name}\" goes.",
        dismiss = "Keep",
        onConfirm = onDelete,
        onDismiss = { confirmDelete = false },
    )
    TalonDialog(
        onDismissRequest = { if (untouched) onDismiss() },
        title = if (d.cat == EventCat.TODO) (if (existing) "Edit task" else "New task") else if (existing) "Edit event" else "New event",
        confirm = DialogAction("Save") {
                val ready = d.copy(cal = if (keepsCalendar) initial.cal else d.cal)
                problem = when {
                    ready.name.isBlank() -> "A name is needed."
                    ready.cat == EventCat.ALLDAY && (daysText.toIntOrNull() ?: 0) < 1 -> "Days is a number, 1 or more."
                    (ready.cat == EventCat.TIMED || ready.cat == EventCat.ALLDAY) && ready.rawKind == null && ready.repeat == Repeat.EVERY && (everyText.toIntOrNull() ?: 0) < 1 ->
                        "Say how many minutes it repeats after, 1 or more."
                    ready.repeats && ready.rawKind == null && ready.repeat == Repeat.WEEKLY && ready.weekdays.isEmpty() -> "Pick the weekdays."
                    ready.cat == EventCat.TIMED && zoneText.isNotBlank() && !zoneKnown(zoneText.trim()) -> "That zone is not one the calendar knows."
                    (ready.cat == EventCat.TIMED || ready.cat == EventCat.ALLDAY) && ready.guests != null ->
                        guestsProblem(ready.otherMeta, ready.guests, google = calendars.firstOrNull { it.id == ready.cal }?.kind == "google")
                    else -> null
                } ?: when {
                    ready.cat == EventCat.TIMED && ready.call == VideoCall.MEET && calendars.firstOrNull { it.id == ready.cal }?.kind != "google" ->
                        "Google Meet needs a calendar linked to Google"
                    else -> null
                }
                if (problem == null) onSave(ready, editScope)
            },
        cancel = DialogAction("Cancel") { onDismiss() },
        secondary = listOfNotNull(if (recurringOccurrence && onSkip != null) DialogAction("Skip this one") { onSkip() } else null),
        danger = onDelete?.let { del -> DialogAction(if (recurringOccurrence) "Delete series" else "Delete") { confirmDelete = true } },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = d.name, onValueChange = { d = d.copy(name = it) }, label = { Text("Name") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth().focusRequester(fieldFocus),
                )
                if (calendars.size > 1 && keepsCalendar) {
                    Text(
                        "This one stays on ${calendars.firstOrNull { it.id == initial.cal }?.let { it.name.ifBlank { it.id } } ?: "its series' calendar"}, with its series.",
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else if (calendars.size > 1) {
                    // Chips wrap: a plain Row squeezed the last of a fourth calendar
                    // to a letter a line (a user, 2026-11-02, on a phone).
                    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                        calendars.forEach { c ->
                            FilterChip(selected = d.cal == c.id, onClick = { d = d.copy(cal = c.id) }, label = { Text(c.name.ifBlank { c.id }) })
                        }
                    }
                }
                if (!taskOnly) {
                    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        EventCat.entries.forEach { c ->
                            FilterChip(selected = d.cat == c, onClick = { d = d.copy(cat = c) }, label = { Text(c.label) })
                        }
                    }
                }
                if (d.cat == EventCat.TODO) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Due", style = MaterialTheme.typography.labelMedium)
                        TextButton(onClick = { pickingDate = true }) { Text(d.due?.let { io.nisfeb.talon.util.formatDate(it) } ?: "No date") }
                        if (d.due != null) TextButton(onClick = { d = d.copy(due = null) }) { Text("Clear") }
                    }
                    if (existing || !taskOnly) {
                        FilterChip(selected = d.done, onClick = { d = d.copy(done = !d.done) }, label = { Text(if (d.done) "Done" else "To do") })
                    }
                    // Where the calendar keeps it. A number it holds that is not
                    // one of these shows as its band and goes back unchanged
                    // unless one is picked.
                    d.priority?.let { p ->
                        Text("Priority", style = MaterialTheme.typography.labelMedium)
                        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            io.nisfeb.talon.calendar.PRIORITY_CHOICES.forEach { (v, label) ->
                                FilterChip(
                                    selected = io.nisfeb.talon.calendar.priorityBand(p) == io.nisfeb.talon.calendar.priorityBand(v),
                                    onClick = { d = d.copy(priority = v, priorityChanged = true) },
                                    label = { Text(label) },
                                )
                            }
                        }
                    }
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(if (d.cat == EventCat.DATE) "Date (the year is ignored)" else "Date", style = MaterialTheme.typography.labelMedium)
                        TextButton(onClick = { pickingDate = true }) {
                            Text(if (d.cat == EventCat.DATE) io.nisfeb.talon.util.formatDateNoYear(d.date) else io.nisfeb.talon.util.formatDate(d.date))
                        }
                    }
                }
                if (d.cat == EventCat.TIMED) {
                    // Starts moves Ends with it, keeping the length. Ends sets the
                    // length. Nothing else changes it, so an event of 50 hours
                    // edited by name only is sent with the same length.
                    val endDays = io.nisfeb.talon.calendar.endDayOffset(d.minuteOfDay, d.durMin)
                    androidx.compose.foundation.layout.FlowRow(itemVerticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        io.nisfeb.talon.ui.ClockTimeButton(d.minuteOfDay, { d = d.copy(minuteOfDay = it) }, label = "Starts", twentyFourHour = twentyFourHour, typed = true)
                        io.nisfeb.talon.ui.ClockTimeButton(
                            io.nisfeb.talon.calendar.endMinute(d.minuteOfDay, d.durMin),
                            { d = d.copy(durMin = io.nisfeb.talon.calendar.retimedEnd(d.minuteOfDay, d.durMin, it)) },
                            label = "Ends", twentyFourHour = twentyFourHour, typed = true,
                        )
                        TextButton(onClick = { pickingEnd = true }) {
                            Text(when (endDays) { 0 -> "Same day"; 1 -> "Next day"; else -> "$endDays days on" })
                        }
                    }
                }
                if (d.cat == EventCat.ALLDAY) {
                    OutlinedTextField(
                        value = daysText, onValueChange = { v -> daysText = v; v.toIntOrNull()?.takeIf { it > 0 }?.let { d = d.copy(spanDays = it) } },
                        label = { Text("Days") }, singleLine = true, keyboardOptions = NUMBER_KEYS,
                    )
                }
                // One condition, not an if inside an if: Compose lost its place
                // after that, and a task got a second Note where its Tags go.
                if ((d.cat == EventCat.TIMED || d.cat == EventCat.ALLDAY) && d.rawKind != null) {
                    Text(
                        "Repeats by an imported rule (${d.rawKind}), kept as it is. Everything else here can change.",
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if ((d.cat == EventCat.TIMED || d.cat == EventCat.ALLDAY) && d.rawKind == null) {
                    Text("Repeats", style = MaterialTheme.typography.labelMedium)
                    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                        Repeat.entries.forEach { r ->
                            FilterChip(selected = d.repeat == r, onClick = { d = d.copy(repeat = r) }, label = { Text(r.label) })
                        }
                    }
                    if (d.repeat == Repeat.MONTHLY_NTH) {
                        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            ORDINALS.forEach { o ->
                                FilterChip(selected = d.ordinal == o, onClick = { d = d.copy(ordinal = o) }, label = { Text(o) })
                            }
                        }
                        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            DayOfWeek.entries.forEach { w ->
                                FilterChip(selected = (d.nthDay ?: d.date.dayOfWeek) == w, onClick = { d = d.copy(nthDay = w) }, label = { Text(d3(w).take(2)) })
                            }
                        }
                    }
                    if (d.repeat == Repeat.EVERY) {
                        OutlinedTextField(
                            value = everyText, onValueChange = { v -> everyText = v; v.toIntOrNull()?.takeIf { it > 0 }?.let { d = d.copy(periodMin = it) } },
                            label = { Text("Every, in minutes") }, singleLine = true, keyboardOptions = NUMBER_KEYS,
                        )
                    }
                    if (d.repeat == Repeat.WEEKLY) {
                        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            DayOfWeek.entries.forEach { w ->
                                FilterChip(
                                    selected = w in d.weekdays,
                                    onClick = { d = d.copy(weekdays = if (w in d.weekdays) d.weekdays - w else d.weekdays + w) },
                                    label = { Text(d3(w).take(2)) },
                                )
                            }
                        }
                    }
                    if (d.repeat != Repeat.ONCE) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = if (d.count == 0) "" else d.count.toString(),
                                // A count wins over an until on the wire; keeping both would lie.
                                onValueChange = { v -> val n = v.toIntOrNull() ?: 0; d = d.copy(count = n, until = if (n > 0) null else d.until) },
                                label = { Text("Times") }, placeholder = { Text("no limit") }, singleLine = true, keyboardOptions = NUMBER_KEYS,
                                modifier = Modifier.width(110.dp),
                            )
                            Text("or until", style = MaterialTheme.typography.labelMedium)
                            TextButton(onClick = { pickingUntil = true }) { Text(d.until?.let { io.nisfeb.talon.util.formatDate(it) } ?: "Never") }
                            if (d.until != null) TextButton(onClick = { d = d.copy(until = null) }) { Text("Clear") }
                        }
                    }
                }
                OutlinedTextField(value = d.location, onValueChange = { d = d.copy(location = it) }, label = { Text("Place") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                val moreSummary = listOfNotNull(
                    (d.zone ?: zoneText.trim().takeIf { it.isNotEmpty() })?.let { "Zone $it" },
                    d.alarms?.takeIf { d.cat != EventCat.TODO && it.isNotEmpty() }?.let { a ->
                        if (a.size == 1) "Reminder " + io.nisfeb.talon.calendar.alarmLabel(a[0], zone, twentyFourHour, untimed = d.cat != EventCat.TIMED)
                        else "${a.size} reminders"
                    },
                    (d.guests ?: guestText(d.otherMeta)).takeIf { !it.isNullOrBlank() }?.let { "Guests" },
                    (d.call ?: callOf(d.otherMeta)).takeIf { d.cat == EventCat.TIMED && it != VideoCall.NONE }?.let { "Video call" },
                ).joinToString(", ").ifEmpty { null }
                val ownEvent = !isCopy(d.otherMeta)
                // The fold is drawn only when one of its parts applies to this kind.
                val hasMore = d.cat == EventCat.TIMED ||
                    (d.alarms != null && d.cat != EventCat.TODO) ||
                    (meetings && ownEvent && d.cat == EventCat.ALLDAY)
                if (hasMore) io.nisfeb.talon.ui.MoreRow("Time zone, reminders, guests", moreSummary, more, { more = !more }) {
                if (d.cat == EventCat.TIMED) {
                    // The zone the times are in: the calendar's unless named.
                    OutlinedTextField(
                        value = zoneText,
                        onValueChange = { zoneText = it; d = d.copy(zone = it.trim().takeIf { z -> z.isNotEmpty() && zoneKnown(z) }) },
                        label = { Text("Zone") }, placeholder = { Text("the calendar's own") }, singleLine = true,
                        isError = zoneText.isNotBlank() && !zoneKnown(zoneText.trim()),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    val q = zoneText.trim()
                    if (q.length >= 2 && !zoneKnown(q)) {
                        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                            zones.filter { it.contains(q, ignoreCase = true) }.take(3).forEach { z ->
                                FilterChip(selected = false, onClick = { zoneText = z; d = d.copy(zone = z) }, label = { Text(z) })
                            }
                        }
                    }
                }
                // Reminders, where the calendar keeps them. A task's are
                // kept as they are and not shown: they are relative to a
                // start a task does not have.
                d.alarms?.takeIf { d.cat != EventCat.TODO }?.let { alarms ->
                    Text("Reminders", style = MaterialTheme.typography.labelMedium)
                    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                        alarms.forEachIndexed { i, a ->
                            val label = io.nisfeb.talon.calendar.alarmLabel(a, zone, twentyFourHour, untimed = d.cat != EventCat.TIMED)
                            InputChip(
                                selected = false,
                                onClick = { d = d.copy(alarms = alarms.filterIndexed { j, _ -> j != i }, alarmsChanged = true) },
                                label = { Text(label) },
                                trailingIcon = { Icon(Icons.Filled.Close, contentDescription = "Remove $label", modifier = Modifier.size(16.dp)) },
                            )
                        }
                        io.nisfeb.talon.calendar.ALARM_PRESETS
                            .filter { s -> alarms.none { it.kind == "before" && it.s == s } }
                            .forEach { s ->
                                FilterChip(
                                    selected = false,
                                    onClick = { d = d.copy(alarms = alarms + io.nisfeb.talon.calendar.CalAlarm.before(s), alarmsChanged = true) },
                                    label = { Text("+ " + if (s == 0L) "at the start" else io.nisfeb.talon.calendar.alarmSpan(s) + " before") },
                                )
                            }
                    }
                    Text(
                        "Your node sends these as browser notifications where you have allowed them, and to the calendars it syncs with.",
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                // Guests and a video call, as the calendar's page has them;
                // not on a copy of another ship's event, whose host keeps them.
                val google = calendars.firstOrNull { it.id == d.cal }?.kind == "google"
                if (meetings && ownEvent && (d.cat == EventCat.TIMED || d.cat == EventCat.ALLDAY)) {
                    val guests = d.guests ?: guestText(d.otherMeta)
                    OutlinedTextField(
                        value = guests, onValueChange = { d = d.copy(guests = it) },
                        label = { Text("Guests, comma separated") }, placeholder = { Text("~sampel-palnet, or an email") },
                        singleLine = true, modifier = Modifier.fillMaxWidth(),
                    )
                    if (google && mailsGuests(guests)) {
                        Text(
                            "Google emails these guests about every change.",
                            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (meetings && ownEvent && d.cat == EventCat.TIMED) {
                    val shown = d.call ?: callOf(d.otherMeta)
                    Text("Video call", style = MaterialTheme.typography.labelMedium)
                    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        VideoCall.entries.filter {
                            it == VideoCall.NONE || (it == VideoCall.MEET && google) || (it == VideoCall.KEEP && callOf(d.otherMeta) == VideoCall.KEEP)
                        }.forEach { c ->
                            FilterChip(selected = shown == c, onClick = { d = d.copy(call = c) }, label = { Text(c.label) })
                        }
                    }
                }
                }
                OutlinedTextField(value = d.note, onValueChange = { d = d.copy(note = it) }, label = { Text("Note") }, modifier = Modifier.fillMaxWidth(), minLines = 2)
                var tagText by remember { mutableStateOf(d.tags.joinToString(", ")) }
                OutlinedTextField(
                    value = tagText,
                    onValueChange = { tagText = it; d = d.copy(tags = io.nisfeb.talon.calendar.parseTags(it)) },
                    label = { Text("Tags, comma separated") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                )
                // The tags in use, narrowed by the word being typed; a tap
                // finishes it. With nothing typed, every tag not yet chosen.
                val typing = tagText.substringAfterLast(',').trim().trimStart('#')
                val offered = allTags.filter { it !in d.tags && (typing.isEmpty() || it.contains(typing, ignoreCase = true)) }.take(12)
                if (offered.isNotEmpty()) {
                    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                        offered.forEach { t ->
                            FilterChip(selected = false, onClick = {
                                val kept = d.tags.filter { it != typing }
                                tagText = (kept + t).joinToString(", ") + ", "
                                d = d.copy(tags = kept + t)
                            }, label = { Text("#$t") })
                        }
                    }
                }
                // Its own colour, or the calendar's. The calendar keeps any
                // colour, so one set elsewhere shows as chosen here too.
                Text("Color", style = MaterialTheme.typography.labelMedium)
                var colorWheel by remember { mutableStateOf(false) }
                androidx.compose.foundation.layout.FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    FilterChip(selected = d.color.isBlank(), onClick = { d = d.copy(color = "") }, label = { Text("Calendar's") })
                    // Any color, not only the eight: the wheel the themes use.
                    FilterChip(selected = colorWheel, onClick = { colorWheel = !colorWheel }, label = { Text("Custom") })
                    (ENTRY_COLOURS + listOf(d.color).filter { it.isNotBlank() && it !in ENTRY_COLOURS }).forEach { hex ->
                        val c = calendarHexColor(hex) ?: return@forEach
                        Box(
                            Modifier.size(28.dp).clip(CircleShape).background(c)
                                .then(
                                    if (d.color.equals(hex, ignoreCase = true)) {
                                        Modifier.border(2.dp, MaterialTheme.colorScheme.onSurface, CircleShape)
                                    } else Modifier,
                                )
                                .clickable { d = d.copy(color = hex) },
                        )
                    }
                }
                if (colorWheel) {
                    io.nisfeb.talon.ui.ColorWheel(
                        color = calendarHexColor(d.color) ?: MaterialTheme.colorScheme.primary,
                        onColor = { d = d.copy(color = it.hex()) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (postToLabel != null) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        TextButton(onClick = onChoosePostTo) { Text(if (postToLabel.isEmpty()) "Also post to a chat…" else "Posts to ${postToLabel}") }
                        if (postToLabel.isNotEmpty()) TextButton(onClick = onClearPostTo) { Text("Clear") }
                    }
                }
                if (recurringOccurrence) {
                    Text("This change applies to", style = MaterialTheme.typography.labelMedium)
                    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        EditScope.entries.forEach { s ->
                            FilterChip(selected = editScope == s, onClick = { editScope = s }, label = { Text(s.label) })
                        }
                    }
                }
                problem?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
    )
    if (pickingDate || pickingUntil || pickingEnd) {
        val forUntil = pickingUntil
        val forEnd = pickingEnd
        val close = { pickingDate = false; pickingUntil = false; pickingEnd = false }
        val start = (if (forUntil) d.until else if (forEnd) d.date.plus(io.nisfeb.talon.calendar.endDayOffset(d.minuteOfDay, d.durMin), DateTimeUnit.DAY) else if (d.cat == EventCat.TODO) d.due else d.date) ?: d.date
        val state = rememberDatePickerState(initialSelectedDateMillis = start.atTime(0, 0).toInstant(TimeZone.UTC).toEpochMilliseconds())
        DatePickerDialog(
            onDismissRequest = close,
            confirmButton = {
                TextButton(onClick = {
                    state.selectedDateMillis?.let { ms ->
                        val picked = Instant.fromEpochMilliseconds(ms).toLocalDateTime(TimeZone.UTC).date
                        d = when {
                            forUntil -> d.copy(until = picked, count = 0)
                            // A day before the start's is taken as the start's own.
                            forEnd -> d.copy(durMin = io.nisfeb.talon.calendar.durationFor(d.minuteOfDay, io.nisfeb.talon.calendar.endMinute(d.minuteOfDay, d.durMin), d.date.daysUntil(picked).coerceAtLeast(0)))
                            d.cat == EventCat.TODO -> d.copy(due = picked, date = picked)
                            else -> d.copy(date = picked)
                        }
                    }
                    close()
                }) { Text("OK") }
            },
        ) { DatePicker(state = state) }
    }
}

/** The calendars themselves: add one, rename or recolour, delete. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun CalendarsDialog(
    calendars: List<CalendarInfo>,
    /** Null on a calendar too old to share with ships. */
    shares: Shares?,
    /** Invitations from other ships; null on a calendar too old to have them. */
    invites: List<CalendarInvite>?,
    onAnswerInvite: (CalendarInvite, status: String, cal: String) -> Unit,
    /** The calendar's own zone, null for none; every zone it knows; the device's, if among them. */
    zone: String?,
    zones: List<String>,
    /** Each synced calendar's last pull and error, by id. */
    sync: Map<String, SyncRow>,
    /** What a sync refused or found changed on both sides. */
    conflicts: List<SyncConflict>,
    onClearConflicts: () -> Unit,
    /** The calendar new events go to; "" for the first one. */
    defaultCalendar: String,
    onSetDefaultCalendar: (String) -> Unit,
    /** Move a calendar one place up or down the list every picker shows. */
    onMove: (id: String, up: Boolean) -> Unit = { _, _ -> },
    deviceZone: String?,
    onSetZone: (String) -> Unit,
    /** Minutes of the heads-up before every timed event, 0 for none; null from a calendar too old to say. */
    leadMin: Int? = null,
    onSetLeadMin: (Int) -> Unit = {},
    onDismiss: () -> Unit,
    /** What is happening, or what was refused; shown at the top. */
    status: String?,
    onMakeLocal: (id: String) -> Unit,
    onOpenWebSettings: (() -> Unit)?,
    onShare: (id: String, ship: String, edit: Boolean) -> Unit,
    onRevoke: (id: String, ship: String) -> Unit,
    onAccept: (key: String) -> Unit,
    onDecline: (key: String) -> Unit,
    onSync: () -> Unit,
    onAdd: (name: String, colour: String) -> Unit,
    onEdit: (id: String, name: String, colour: String) -> Unit,
    onDelete: (id: String) -> Unit,
) {
    val dialogColour = io.nisfeb.talon.calendar.rememberCalendarColours(calendars)
    var newName by remember { mutableStateOf("") }
    var newColour by remember { mutableStateOf("#1e3a5f") }
    var editingId by remember { mutableStateOf<String?>(null) }
    var editName by remember { mutableStateOf("") }
    var editColour by remember { mutableStateOf("") }
    var shareShip by remember { mutableStateOf("") }
    var shareEdit by remember { mutableStateOf(false) }
    // The share whose Revoke was tapped once; a second tap revokes.
    var revoking by remember { mutableStateOf<Pair<String, String>?>(null) }
    var deleting by remember { mutableStateOf<String?>(null) }
    TalonDialog(
        onDismissRequest = onDismiss,
        title = "Calendars",
        confirm = DialogAction("Done") { onDismiss() },
        cancel = null,
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                status?.let {
                    Text(
                        it, style = MaterialTheme.typography.bodySmall,
                        color = if (it.endsWith("…")) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                    )
                }
                // First, so the count on the calendar opens onto them.
                if (!invites.isNullOrEmpty()) {
                    Text("Invitations", style = MaterialTheme.typography.labelMedium)
                    val writable = calendars.filter { it.id !in shares?.readOnly.orEmpty() }
                    invites.sortedBy { it.startMs }.forEach { inv -> InviteRow(inv, writable, onAnswerInvite) }
                    HorizontalDivider()
                }
                if (!shares?.offers.isNullOrEmpty()) {
                    Text("Offered to you", style = MaterialTheme.typography.labelMedium)
                    shares!!.offers.forEach { (key, o) ->
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Box(Modifier.size(12.dp).clip(CircleShape).background(calendarHexColor(o.color) ?: MaterialTheme.colorScheme.primary))
                            Column(Modifier.weight(1f)) {
                                Text(o.name.ifBlank { o.cal }, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("from ${o.host} · ${if (o.mode == "edit") "read and edit" else "read only"}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            TextButton(onClick = { onAccept(key) }) { Text("Accept") }
                            TextButton(onClick = { onDecline(key) }) { Text("Decline") }
                        }
                    }
                    HorizontalDivider()
                }
                calendars.forEachIndexed { at, c ->
                    if (editingId == c.id) {
                        OutlinedTextField(value = editName, onValueChange = { editName = it }, label = { Text("Name") }, singleLine = true)
                        ColorRow("Color", editColour) { editColour = it }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            TextButton(onClick = { onEdit(c.id, editName, editColour); editingId = null }) { Text("Save") }
                            TextButton(onClick = { editingId = null }) { Text("Cancel") }
                            if (c.id != "default" && c.kind == "local") {
                                if (deleting == c.id) {
                                    TextButton(onClick = { onDelete(c.id); editingId = null; deleting = null }) {
                                        Text("Delete it and its ${c.count} event${if (c.count == 1) "" else "s"}", color = MaterialTheme.colorScheme.error)
                                    }
                                    TextButton(onClick = { deleting = null }) { Text("Keep") }
                                } else {
                                    TextButton(onClick = { deleting = c.id }) { Text("Delete") }
                                }
                            }
                        }
                        if (c.kind != "local") {
                            Text(
                                if (c.kind == "ship") "Shared with you by its host; it is pulled every few minutes. Make local keeps a copy of your own and stops the sync."
                                else "Followed calendars sync both ways. Make local stops the sync and keeps everything in it; the source is left alone.",
                                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            TextButton(onClick = { onMakeLocal(c.id); editingId = null }) { Text("Make local") }
                        }
                        if (c.kind == "local" && shares != null) {
                            // Who sees this calendar, and a line to add a ship.
                            shares.shares[c.id].orEmpty().forEach { (ship, mode) ->
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Text("$ship · ${if (mode == "edit") "can edit" else "read only"}", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                                    if (revoking == c.id to ship) {
                                        Text("Their copy stays with them; it just stops syncing.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                                        TextButton(onClick = { onRevoke(c.id, ship); revoking = null }) { Text("Revoke", color = MaterialTheme.colorScheme.error) }
                                        TextButton(onClick = { revoking = null }) { Text("Keep") }
                                    } else {
                                        TextButton(onClick = { revoking = c.id to ship }) { Text("Revoke") }
                                    }
                                }
                            }
                            OutlinedTextField(
                                value = shareShip, onValueChange = { shareShip = it }, label = { Text("Share with someone") },
                                placeholder = { Text("~sampel-palnet, or a word name") }, singleLine = false, maxLines = 6,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            io.nisfeb.talon.ui.ShipSuggestions(shareShip, onPick = { shareShip = it })
                            val ship = io.nisfeb.talon.ui.NameToShip.one(shareShip)
                                ?: shareShip.trim().let { if (it.isNotEmpty() && !it.startsWith("~")) "~$it" else it }
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                FilterChip(selected = !shareEdit, onClick = { shareEdit = false }, label = { Text("Read only") })
                                FilterChip(selected = shareEdit, onClick = { shareEdit = true }, label = { Text("Read and edit") })
                                TextButton(enabled = isValidPatp(ship), onClick = { onShare(c.id, ship, shareEdit); shareShip = "" }) { Text("Share") }
                            }
                        }
                    } else {
                        Row(
                            Modifier.fillMaxWidth().clickable { editingId = c.id; editName = c.name; editColour = c.color }.padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Box(Modifier.size(12.dp).clip(CircleShape).background(dialogColour(c.id, c.color)))
                            Column(Modifier.weight(1f)) {
                                Text(c.name.ifBlank { c.id })
                                Text("${c.count} event${if (c.count == 1) "" else "s"}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            val acc = shares?.accepted?.get(c.id)
                            val row = sync[c.id]
                            val synced = when {
                                c.kind == "local" -> null
                                row == null -> "not synced yet"
                                row.lastMs == 0L -> "not synced yet"
                                else -> "synced ${agoLabel(row.lastMs)}"
                            }
                            val error = row?.error?.takeIf { it.isNotBlank() }
                            Column(horizontalAlignment = Alignment.End) {
                                Text(
                                    when (c.kind) {
                                        "google" -> "Google"
                                        "caldav" -> "Followed"
                                        "ship" -> "Shared with you" + (acc?.let { " by ${it.host}" + if (it.mode == "edit") "" else " · read only" } ?: "")
                                        else -> if (shares?.shares?.get(c.id).isNullOrEmpty()) "" else "Shared with ${shares!!.shares[c.id]!!.size}"
                                    } + (synced?.let { " · $it" } ?: ""),
                                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                if (error != null) Text(error, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                            if (calendars.size > 1) {
                                val name = c.name.ifBlank { c.id }
                                IconButton(onClick = { onMove(c.id, true) }, enabled = at > 0, modifier = Modifier.size(32.dp)) {
                                    Icon(Icons.Filled.KeyboardArrowUp, contentDescription = "Move $name up")
                                }
                                IconButton(onClick = { onMove(c.id, false) }, enabled = at < calendars.lastIndex, modifier = Modifier.size(32.dp)) {
                                    Icon(Icons.Filled.KeyboardArrowDown, contentDescription = "Move $name down")
                                }
                            }
                        }
                    }
                }
                if (calendars.any { it.kind != "local" }) {
                    Text(
                        "Synced calendars are pulled every few minutes; a change made elsewhere shows after the next pull, and one shared onward from a Google or followed calendar takes two.",
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    TextButton(onClick = onSync) { Text("Sync now") }
                }
                if (conflicts.isNotEmpty()) {
                    // What the remote would not take, or changed under us: the
                    // one place a push that never arrived leaves a trace.
                    Text("${conflicts.size} sync ${if (conflicts.size == 1) "refusal" else "refusals"} logged", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.error)
                    conflicts.take(8).forEach { k ->
                        val calName = calendars.firstOrNull { it.id == k.cal }?.name?.ifBlank { k.cal } ?: k.cal
                        Text("$calName · ${k.why} · ${agoLabel(k.atMs)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    TextButton(onClick = onClearConflicts) { Text("Clear the log") }
                }
                if (calendars.size > 1) {
                    HorizontalDivider()
                    Text("New events and tasks go to", style = MaterialTheme.typography.labelMedium)
                    Text("With none picked, the first calendar above. The arrows put them in your order, here and wherever one is picked.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        calendars.forEach { c ->
                            FilterChip(selected = defaultCalendar == c.id, onClick = { onSetDefaultCalendar(if (defaultCalendar == c.id) "" else c.id) }, label = { Text(c.name.ifBlank { c.id }) })
                        }
                    }
                }
                HorizontalDivider()
                Text(
                    if (zone == null) "Times are read as UTC: the calendar has no zone." else "Times are in $zone.",
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                var zoneText by remember(zone) { mutableStateOf(zone.orEmpty()) }
                val wanted = zoneText.trim()
                OutlinedTextField(
                    value = zoneText, onValueChange = { zoneText = it }, label = { Text("Zone") }, placeholder = { Text("Europe/London") },
                    singleLine = true, modifier = Modifier.fillMaxWidth(),
                    isError = wanted.isNotEmpty() && wanted !in zones,
                )
                if (wanted.length >= 2 && wanted !in zones) {
                    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                        zones.filter { it.contains(wanted, ignoreCase = true) }.take(6).forEach { z ->
                            FilterChip(selected = false, onClick = { zoneText = z }, label = { Text(z) })
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (deviceZone != null && deviceZone != wanted) {
                        FilterChip(selected = false, onClick = { zoneText = deviceZone }, label = { Text("This device: $deviceZone") })
                    }
                    TextButton(enabled = wanted in zones && wanted != zone, onClick = { onSetZone(wanted); onDismiss() }) { Text("Set zone") }
                }
                HorizontalDivider()
                if (leadMin != null) {
                    // A reminder nobody set: the ship's own, before every
                    // timed event, on top of each event's reminders.
                    Text("Heads-up before every timed event", style = MaterialTheme.typography.labelMedium)
                    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                        // Plus whatever the ship holds, set elsewhere (it takes up to a week).
                        (listOf(0, 5, 10, 15, 30, 60) + leadMin).distinct().sorted().forEach { m ->
                            FilterChip(
                                selected = leadMin == m,
                                onClick = { if (leadMin != m) onSetLeadMin(m) },
                                label = { Text(if (m == 0) "Off" else "$m min") },
                            )
                        }
                    }
                    Text(
                        "Sent by your node as well as each event's own reminders.",
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text("New calendar", style = MaterialTheme.typography.labelMedium)
                OutlinedTextField(value = newName, onValueChange = { newName = it }, label = { Text("Name") }, singleLine = true)
                ColorRow("Color", newColour) { newColour = it }
                TextButton(enabled = newName.isNotBlank(), onClick = { onAdd(newName.trim(), newColour.trim()); newName = "" }) { Text("Add") }
                if (onOpenWebSettings != null) {
                    HorizontalDivider()
                    Text(
                        "Sharing over CalDAV, following another calendar, Google and ICS feeds are set up on the calendar's own page.",
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    TextButton(onClick = { onOpenWebSettings(); onDismiss() }) { Text("Open the calendar's page") }
                }
            }
        },
    )
}

/**
 * One invitation: what, from whom and when, the answer so far, the
 * calendar its copy goes on (where it is, else where that host's last
 * one went, else the default), and Going, Maybe and No.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun InviteRow(inv: CalendarInvite, writable: List<CalendarInfo>, onAnswer: (CalendarInvite, String, String) -> Unit) {
    var cal by remember(inv.key, inv.cal, inv.route) {
        mutableStateOf(listOf(inv.cal, inv.route, "default").firstOrNull { c -> writable.any { it.id == c } } ?: writable.firstOrNull()?.id ?: "default")
    }
    var picking by remember { mutableStateOf(false) }
    // The wall clock, kept read as UTC.
    val day = Instant.fromEpochMilliseconds(inv.startMs).toLocalDateTime(TimeZone.UTC).date
    Column(Modifier.fillMaxWidth()) {
        Text(inv.name.ifBlank { inv.uid }, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
            "from ${inv.host}" + (if (inv.startMs > 0) " · ${d3(day.dayOfWeek)} ${day.day} ${MonthNames.ENGLISH_ABBREVIATED.names[day.month.number - 1]} ${day.year}" else "") +
                " · " + (if (inv.status.isEmpty()) "no answer yet" else answerWords(inv.status)),
            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.Center) {
            Box {
                TextButton(onClick = { picking = true }) {
                    Text(writable.firstOrNull { it.id == cal }?.let { it.name.ifBlank { it.id } } ?: cal)
                    Icon(Icons.Filled.KeyboardArrowDown, contentDescription = "Calendar for ${inv.name.ifBlank { inv.uid }}", modifier = Modifier.size(18.dp))
                }
                androidx.compose.material3.DropdownMenu(expanded = picking, onDismissRequest = { picking = false }) {
                    writable.forEach { c ->
                        androidx.compose.material3.DropdownMenuItem(text = { Text(c.name.ifBlank { c.id }) }, onClick = { cal = c.id; picking = false })
                    }
                }
            }
            ANSWERS.forEach { (st, label) ->
                FilterChip(selected = inv.status == st, onClick = { onAnswer(inv, st, cal) }, label = { Text(label) })
            }
        }
    }
}

/**
 * What is to do, soonest due first and undated last, the done ones
 * folded under; a line at the top adds one. Mirrors the calendar's
 * own Tasks view.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TasksView(
    tasks: List<CalendarTask>?,
    today: LocalDate,
    /** The minute it is, for what is late; [today] is its date here. */
    nowMs: Long,
    readOnly: Set<String>,
    /** Added here and not yet answered; shown first, greyed. */
    pending: List<CalendarTask>,
    colourOf: (CalendarTask) -> Color?,
    status: String?,
    onTick: (id: String, done: Boolean) -> Unit,
    onOpen: (CalendarTask) -> Unit,
    /** Opens the full task creation dialog directly. */
    onNewTask: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf(io.nisfeb.talon.calendar.TaskFilter.OPEN) }
    // Looking for a task is occasional; the list is what the screen is
    // for. The search is a tap away and costs a row only while it is open.
    // Adding has one control, the button below, and it opens the form.
    var searching by remember { mutableStateOf(false) }
    val searchFocus = remember { androidx.compose.ui.focus.FocusRequester() }
    // Without this the field appears but stays inert until tapped.
    LaunchedEffect(searching) { if (searching) searchFocus.requestFocus() }
    // The counts are of everything, so a filter that would show nothing
    // says so on its own chip rather than by emptying the screen. Worked
    // out when the tasks or the words change, in one walk over them:
    // every keystroke in the search field recomposes this screen.
    val all = tasks.orEmpty()
    val zone = TimeZone.currentSystemDefault()
    val counts = remember(all, query, nowMs) {
        val found = all.filter { it.matches(query) }
        io.nisfeb.talon.calendar.TaskFilter.entries.associateWith { f -> found.count { it.inFilter(f, nowMs, zone) } }
    }
    Column(modifier) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            io.nisfeb.talon.ui.IconButton(tip = if (searching) "Close the search" else "Search tasks", onClick = {
                searching = !searching
                // A search left behind a closed field would go on
                // narrowing the list with nothing on screen saying so.
                if (!searching) query = ""
            }) {
                Icon(
                    if (searching) Icons.Filled.Clear else Icons.Filled.Search,
                    contentDescription = if (searching) "Close the search" else "Search tasks",
                )
            }
            LazyRow(
                Modifier.weight(1f),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                items(io.nisfeb.talon.calendar.TaskFilter.entries.toList(), key = { it.name }) { f ->
                    val n = counts[f] ?: 0
                    FilterChip(
                        selected = filter == f,
                        onClick = { filter = f },
                        label = { Text(if (n > 0) "${f.label} $n" else f.label) },
                    )
                }
            }
        }
        if (searching) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("Search tasks") },
                singleLine = true,
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        io.nisfeb.talon.ui.IconButton(tip = "Clear the search", onClick = { query = "" }) { Icon(Icons.Filled.Clear, contentDescription = "Clear the search") }
                    }
                },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).focusRequester(searchFocus),
            )
        }
        status?.let {
            if (it.endsWith("…")) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp))
            Text(
                it, style = MaterialTheme.typography.bodySmall,
                color = if (it.endsWith("…")) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }
        if (tasks == null && pending.isEmpty()) {
            Text("Looking…", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(16.dp))
            return@Column
        }
        val shown = remember(all, filter, query, nowMs) {
            groupTasks(all.filter { it.inFilter(filter, nowMs, zone) && it.matches(query) }, nowMs, zone)
        }
        val empty = shown.isEmpty() && pending.isEmpty()
        val emptyAddAction = empty && query.isBlank() && (all.isEmpty() || filter != io.nisfeb.talon.calendar.TaskFilter.DONE)
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (empty) {
                Column(
                    Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 24.dp, vertical = 32.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    if (query.isNotBlank()) {
                        Text(
                            "Nothing matches \"${query.trim()}\".",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    } else {
                        Icon(
                            TalonIcons.Checklist,
                            contentDescription = null,
                            modifier = Modifier.size(36.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                        )
                        Text(
                            emptyTasksMessage(all.isEmpty(), filter),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                        if (emptyAddAction) {
                            Button(onClick = onNewTask) {
                                Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Add task")
                            }
                        }
                    }
                }
            } else {
                // Room under the last row for the button below so it does not cover the last task's due date.
                LazyColumn(
                    Modifier.fillMaxSize(),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 88.dp),
                ) {
                    items(pending, key = { it.id }) { t -> TaskLine(t, today, t.overdue(nowMs, zone), colourOf(t), false, onTick, {}, pending = true) }
                    shown.forEach { group ->
                        item(key = "head:" + group.label) {
                            Text(
                                group.label + " · " + group.tasks.size,
                                style = MaterialTheme.typography.labelMedium,
                                color = if (group.label == "Overdue") MaterialTheme.colorScheme.error else MaterialTheme.accentInk,
                                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 2.dp),
                            )
                        }
                        items(group.tasks, key = { it.id }) { t ->
                            TaskLine(t, today, t.overdue(nowMs, zone), colourOf(t), t.cal !in readOnly, onTick, onOpen)
                        }
                    }
                }
            }
            if (!emptyAddAction) {
                FloatingActionButton(
                    onClick = onNewTask,
                    modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
                ) {
                    Row(
                        Modifier.padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(Icons.Filled.Add, contentDescription = null)
                        Text("Add task")
                    }
                }
            }
        }
    }
}

@Composable
private fun TaskLine(
    t: CalendarTask, today: LocalDate,
    /** Late now, by [overdue]: a day gone by, or a time. */
    overdue: Boolean,
    colour: Color?, editable: Boolean,
    onTick: (String, Boolean) -> Unit, onOpen: (CalendarTask) -> Unit,
    pending: Boolean = false,
) {
    val dueDay = t.dueDate(TimeZone.currentSystemDefault())
    val late = !t.done && overdue
    Row(
        Modifier.fillMaxWidth().clickable(enabled = !pending) { onOpen(t) }
            .alpha(if (pending) 0.45f else 1f)
            .padding(start = 8.dp, end = 16.dp, top = 2.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Checkbox(checked = t.done, onCheckedChange = { onTick(t.id, it) }, enabled = editable)
        Box(Modifier.size(10.dp).clip(CircleShape).background(colour ?: MaterialTheme.colorScheme.primary))
        Column(Modifier.weight(1f)) {
            Text(
                t.name.ifBlank { "(untitled)" }, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                textDecoration = if (t.done) TextDecoration.LineThrough else null,
            )
            val line = listOf(t.note, t.tags.joinToString(" ") { "#$it" }).filter { it.isNotBlank() }.joinToString(" · ")
            if (line.isNotBlank()) Text(line, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        PriorityMark(t.priority)
        if (pending) {
            // In flight: written, and not yet read back from the ship.
            androidx.compose.material3.CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 1.5.dp)
            Text("Saving", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else if (dueDay != null) {
            Text(
                "${dueDay.day} ${MonthNames.ENGLISH_ABBREVIATED.names[dueDay.month.number - 1]}" + if (late) " · overdue" else "",
                style = MaterialTheme.typography.labelSmall,
                color = if (late) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    HorizontalDivider(Modifier.padding(start = 48.dp))
}

/**
 * A week by the hour, the way a wall planner has it: seven columns
 * from Monday, all-day rows in a strip across the top, timed rows as
 * blocks at their hour, overlapping ones side by side. Scrolls down
 * through the day, and sideways where seven columns will not fit.
 */
@Composable
private fun WeekGrid(
    weekStart: LocalDate,
    selected: LocalDate,
    today: LocalDate,
    byDay: Map<LocalDate, List<CalendarRow>>,
    zone: TimeZone,
    twentyFourHour: Boolean,
    colourOf: (CalendarRow) -> Color?,
    onSelect: (LocalDate) -> Unit,
    onOpen: (CalendarRow) -> Unit,
    modifier: Modifier = Modifier,
) {
    val days = remember(weekStart) { List(7) { weekStart.plus(it, DateTimeUnit.DAY) } }
    val hourDp = 44.dp
    val gutter = 44.dp
    val vScroll = rememberScrollState()
    val hScroll = rememberScrollState()
    // Open on the working day, not on midnight.
    val density = androidx.compose.ui.platform.LocalDensity.current
    LaunchedEffect(Unit) { vScroll.scrollTo(with(density) { (hourDp * 7).roundToPx() }) }
    fun minuteNow() = Instant.fromEpochMilliseconds(nowMs()).toLocalDateTime(zone).let { it.hour * 60 + it.minute }
    // The line moves: left open, it stayed at the minute the week was opened.
    val nowMinute by androidx.compose.runtime.produceState(minuteNow(), zone) {
        while (true) { value = minuteNow(); kotlinx.coroutines.delay(60_000) }
    }
    BoxWithConstraints(modifier) {
        val colWidth = maxOf(88.dp, (maxWidth - gutter) / 7)
        Column(Modifier.fillMaxSize()) {
            // Day heads, then the all-day strip.
            Row {
                Spacer(Modifier.width(gutter))
                Row(Modifier.horizontalScroll(hScroll)) {
                days.forEach { d ->
                    val isSel = d == selected
                    Column(
                        Modifier.width(colWidth)
                            .selectedLook(isSel, RoundedCornerShape(6.dp))
                            .clickable { onSelect(d) }.padding(vertical = 2.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(d3(d.dayOfWeek), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(
                            "${d.day}",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = if (d == today) FontWeight.SemiBold else FontWeight.Normal),
                            color = if (d == today) MaterialTheme.accentInk else MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
                }
            }
            Row(Modifier.padding(bottom = 2.dp)) {
                Spacer(Modifier.width(gutter))
                Row(Modifier.horizontalScroll(hScroll)) {
                days.forEach { d ->
                    Column(Modifier.width(colWidth).padding(horizontal = 1.dp), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                        val allDay = byDay[d].orEmpty().filter { it.all }
                        allDay.take(3).forEach { r ->
                            Text(
                                (if (r.isTask) (if (r.done) "☑ " else "☐ ") else "") + r.name.ifBlank { "(untitled)" },
                                style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                color = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(3.dp))
                                    .background((colourOf(r) ?: MaterialTheme.colorScheme.primary).copy(alpha = if (r.done) 0.4f else 0.9f))
                                    .clickable { onOpen(r) }.padding(horizontal = 3.dp),
                            )
                        }
                        if (allDay.size > 3) {
                            Text(
                                "+${allDay.size - 3} more",
                                style = MaterialTheme.typography.labelSmall, maxLines = 1,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 3.dp),
                            )
                        }
                    }
                }
                }
            }
            HorizontalDivider()
            // The hours.
            Box(Modifier.verticalScroll(vScroll)) {
                Row {
                    Column(Modifier.width(gutter)) {
                        repeat(24) { h ->
                            Box(Modifier.height(hourDp), contentAlignment = Alignment.TopEnd) {
                                Text(
                                    io.nisfeb.talon.ui.SkyClock.clockLabel(h * 60, twentyFourHour),
                                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(end = 4.dp),
                                )
                            }
                        }
                    }
                    Row(Modifier.horizontalScroll(hScroll)) {
                    days.forEach { d ->
                        val timed = byDay[d].orEmpty().filter { !it.all }.sortedWith(compareBy({ it.l }, { it.r }))
                        // Blocks that overlap sit in lanes, leftmost first.
                        val laneEnds = mutableListOf<Long>()
                        val lanes = timed.map { r ->
                            val lane = laneEnds.indexOfFirst { it <= r.l }.takeIf { it >= 0 } ?: laneEnds.size.also { laneEnds.add(0L) }
                            laneEnds[lane] = r.r
                            lane
                        }
                        val laneCount = laneEnds.size.coerceAtLeast(1)
                        Box(
                            Modifier.width(colWidth).height(hourDp * 24)
                                .selectedLook(d == selected, androidx.compose.ui.graphics.RectangleShape)
                                .clickable { onSelect(d) },
                        ) {
                            repeat(24) { h -> HorizontalDivider(Modifier.offset(y = hourDp * h), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)) }
                            timed.forEachIndexed { i, r ->
                                val s = Instant.fromEpochMilliseconds(r.l).toLocalDateTime(zone)
                                val e = Instant.fromEpochMilliseconds(r.r).toLocalDateTime(zone)
                                val startMin = if (s.date < d) 0 else s.hour * 60 + s.minute
                                val endMin = if (e.date > d) 24 * 60 else e.hour * 60 + e.minute
                                val laneW = (colWidth - 2.dp) / laneCount
                                Column(
                                    Modifier
                                        .offset(x = 1.dp + laneW * lanes[i], y = hourDp * startMin / 60f)
                                        .width(laneW - 1.dp)
                                        .height((hourDp * (endMin - startMin).coerceAtLeast(20) / 60f))
                                        .clip(RoundedCornerShape(4.dp))
                                        .background((colourOf(r) ?: MaterialTheme.colorScheme.primary).copy(alpha = if (r.id.startsWith("pending-")) 0.4f else 0.85f))
                                        .clickable { onOpen(r) }
                                        .padding(horizontal = 3.dp, vertical = 1.dp),
                                ) {
                                    Text(r.name.ifBlank { "(untitled)" }, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    if (endMin - startMin >= 45) Text(
                                        io.nisfeb.talon.ui.SkyClock.clockLabel(startMin, twentyFourHour),
                                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.8f), maxLines = 1,
                                    )
                                }
                            }
                            if (d == today) {
                                HorizontalDivider(Modifier.offset(y = hourDp * nowMinute / 60f), thickness = 2.dp, color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                    }
                }
            }
        }
    }
}

/** "3 min ago", "2 h ago", "yesterday": for a sync's last pull. */
internal fun agoLabel(ms: Long): String {
    val d = (nowMs() - ms).coerceAtLeast(0) / 60_000
    return when {
        d < 1 -> "just now"
        d < 60 -> "$d min ago"
        d < 24 * 60 -> "${d / 60} h ago"
        d < 48 * 60 -> "yesterday"
        else -> "${d / (24 * 60)} days ago"
    }
}

/** A task's priority, as the word for its band in that band's colour; nothing for none. */
@Composable
internal fun PriorityMark(p: Int?) {
    val band = io.nisfeb.talon.calendar.priorityBand(p) ?: return
    Text(
        band,
        style = MaterialTheme.typography.labelSmall,
        color = when (band) {
            "High" -> MaterialTheme.colorScheme.error
            "Medium" -> MaterialTheme.colorScheme.tertiary
            else -> MaterialTheme.colorScheme.onSurfaceVariant
        },
        modifier = Modifier.padding(end = 6.dp),
    )
}
