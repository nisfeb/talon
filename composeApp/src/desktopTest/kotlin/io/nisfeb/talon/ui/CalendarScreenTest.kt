package io.nisfeb.talon.ui

import kotlinx.datetime.toInstant
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.v2.runComposeUiTest
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.nisfeb.talon.calendar.CalendarRepo
import io.nisfeb.talon.ui.screens.CalendarScreen
import io.nisfeb.talon.ui.theme.TalonTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The calendar screen over a fake of the ship's calendar app: what it
 * shows of the ship's events and tasks, and what it writes back.
 */
@OptIn(ExperimentalTestApi::class)
class CalendarScreenTest {
    /** Every write the screen made: path and body. */
    private val writes: MutableList<Pair<String, String>> = java.util.concurrent.CopyOnWriteArrayList()
    /** Noon today, where the device is: today's agenda whatever the hour the test runs. */
    private val HOUR = 3_600_000L
    /** Every read the screen made, by path. */
    private val reads: MutableList<String> = java.util.concurrent.CopyOnWriteArrayList()
    /** The ship is down, and nginx in front of it answers every request with its 502 page. */
    @Volatile private var down = false
    /** The ship says no to every write. */
    @Volatile private var refuse = false
    /** The ship says no to a skip, and takes everything else. */
    @Volatile private var refuseSkip = false
    /** Writes wait for this: a busy ship, until it completes. */
    @Volatile private var shipTakes: kotlinx.coroutines.CompletableDeferred<Unit>? = null
    /** The ship's one-event read never answers: a busy ship, at its worst. */
    @Volatile private var holdDetail = false
    /** The ship's one-event read waits for this: a busy ship, until it completes. */
    @Volatile private var detailTakes: kotlinx.coroutines.CompletableDeferred<Unit>? = null
    /** The ship's calendar keeps reminders: its rows, its event read and its config say so. */
    @Volatile private var reminders = false
    /** The heads-up the ship holds, where it keeps reminders. */
    @Volatile private var leadMin = 30
    private fun alarms(json: String) = if (reminders) ",\"alarms\":$json" else ""
    @Volatile private var tasksJson = """[{"id":"t1","cal":"default","cat":"todo","meta":{"name":"Buy milk"}}]"""
    @Volatile private var zonesJson = """["UTC","America/New_York"]"""
    /** The calendar's own zone, as config.json gives it. */
    @Volatile private var calendarZone = "UTC"
    /** How long the Standup lasts, in minutes. */
    @Volatile private var standupMin = 15
    /** Rows the window has besides the four below, each led by a comma. */
    @Volatile private var moreRows = ""

    @Volatile private var calendarsJson =
        """[{"id":"default","name":"Personal","kind":"local"},{"id":"~nec/work","name":"Work","kind":"local"},{"id":"family","name":"Family","kind":"caldav"}]"""
    private val soon = java.time.LocalDate.now().atTime(12, 0).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
    /** A weekly lesson at 16:00 in New York, from a CalDAV calendar, read in a UTC calendar, on the same day as the
     *  other rows: the device's date, whose 16:00 in New York (20:00 or 21:00 UTC) is that date in UTC too. */
    private val newYork = java.time.ZoneId.of("America/New_York")
    private val lessonDay = java.time.LocalDate.now()
    private val lessonAt = lessonDay.atTime(16, 0).atZone(newYork).toInstant().toEpochMilli()
    /** The series began on Monday 31 August at 16:00, its start written as that wall clock read as UTC. */
    private val lessonJson = """{"id":"f1","cal":"family","cat":"timed","kind":"rrule","start_ms":1788192000000,"zone":"America/New_York","dur_min":60,"fin":"dur","count":0,"args":{"rrule":"FREQ=WEEKLY;UNTIL=20261020T025959Z"},"meta":{"name":"Fencing lesson"}}"""

    private val http = HttpClient(MockEngine { req ->
        val path = req.url.encodedPath
        val json = { body: String -> respond(body, HttpStatusCode.OK, headersOf("Content-Type", "application/json")) }
        if (down) return@MockEngine respond(io.nisfeb.talon.mail.NGINX_502, HttpStatusCode.BadGateway, headersOf("Content-Type", "text/html"))
        if (!path.startsWith("/grubbery/api/poke/")) reads += path
        if (holdDetail && path.endsWith("/event.json")) kotlinx.coroutines.awaitCancellation()
        if (path.endsWith("/event.json")) detailTakes?.await()
        when {
            path.startsWith("/grubbery/api/poke/") && refuse -> { shipTakes?.await(); respond("", HttpStatusCode.BadRequest) }
            path.startsWith("/grubbery/api/poke/") -> {
                shipTakes?.await()
                val body = req.body.toByteArray().decodeToString()
                if (refuseSkip && "skip-event" in body) return@MockEngine respond("", HttpStatusCode.BadRequest)
                writes += path to body
                json("")
            }
            path.endsWith("/window.json") -> json(
                """{"rows":[
                {"id":"e1","cal":"default","meta":{"name":"Dentist","location":"12 High Street","note":"Ring 020 7946 0958 first, or book at https://dent.example/book"},"l":$soon,"r":${soon + 30 * 60_000L}${alarms("""[{"kind":"before","s":900,"desc":""}]""")}},
                {"id":"s1","cal":"default","idx":3,"kind":"daily","meta":{"name":"Standup"},"l":${soon + HOUR},"r":${soon + HOUR + 15 * 60_000L}${alarms("[]")}},
                {"id":"b1","cal":"~nec/work","meta":{"name":"Board meeting"},"l":${soon + 2 * HOUR},"r":${soon + 3 * HOUR}${alarms("[]")}},
                {"id":"f1","cal":"family","idx":5,"kind":"rrule","meta":{"name":"Fencing lesson"},"l":$lessonAt,"r":${lessonAt + HOUR}${alarms("[]")}}
                $moreRows]}""",
            )
            path.endsWith("/event.json") && req.url.parameters["id"] == "f1" -> json(lessonJson)
            path.endsWith("/event.json") -> json(
                """{"id":"s1","cal":"default","cat":"timed","kind":"daily","start_ms":${soon + HOUR},"dur_min":$standupMin,"args":{"at":600},"zone":"none","meta":{"name":"Standup"}${alarms("""[{"kind":"offset","from":"end","after":true,"s":0,"desc":"wrap up"}]""")}}""",
            )
            path.endsWith("/events.json") -> json(tasksJson)
            path.endsWith("/calendars.json") -> json(calendarsJson)
            path.endsWith("/config.json") -> json(if (reminders) """{"title":"Calendar","zone":"$calendarZone","ball":"abc123","lead_min":$leadMin}""" else """{"title":"Calendar","zone":"$calendarZone","ball":"abc123"}""")
            path.endsWith("/share/shares.json") ->
                json("""{"shares":{},"offers":{},"accepted":{"~nec/work":{"key":"~nec/work","mode":"read"}}}""")
            path.endsWith("/google.json") -> json("""{"connected":false,"linked":{}}""")
            path.endsWith("/zones.json") -> json(zonesJson)
            // A calendar older than invitations (34): "this one only" is add, then skip.
            path.endsWith("/invites.json") -> respond("", HttpStatusCode.NotFound)
            else -> json("[]")
        }
    })

    /** The theme the screen was drawn in, for a test that reads pixels. */
    private var scheme: androidx.compose.material3.ColorScheme? = null

    /** The middle pixel of what is tagged: a dot, so its own colour. */
    private fun ComposeUiTest.dot(tag: String): androidx.compose.ui.graphics.Color {
        val img = onNodeWithTag(tag, useUnmergedTree = true).captureToImage().toPixelMap()
        return img[img.width / 2, img.height / 2]
    }

    private val opened: MutableList<String> = java.util.concurrent.CopyOnWriteArrayList()

    private fun calendar(
        pushTag: String? = null,
        /** What shows once the screen is up: today's Dentist, unless [pushTag] opens another day. */
        ready: String = "Dentist",
        /** The app's own link handler, as the shells provide one; the platform's where null. */
        links: androidx.compose.ui.platform.UriHandler? = null,
        /** The window's size in dp, where a test needs a phone or a wide desktop. */
        widthDp: Int = 0,
        heightDp: Int = 900,
        dark: Boolean = false,
        /** The device's text size. */
        fontScale: Float = 1f,
        block: ComposeUiTest.(CalendarRepo) -> Unit,
    ) {
        val scope = CoroutineScope(SupervisorJob())
        val repo = CalendarRepo(http, scope, pollIntervalMs = 60 * 60_000L).apply { attach("https://ship.test") }
        runBlocking { repo.refresh(); repo.refreshAll() }
        try {
            runComposeUiTest {
                setContent {
                    TalonTheme(darkTheme = dark) {
                        scheme = androidx.compose.material3.MaterialTheme.colorScheme
                        androidx.compose.runtime.CompositionLocalProvider(
                            androidx.compose.ui.platform.LocalUriHandler provides (links ?: androidx.compose.ui.platform.LocalUriHandler.current),
                            androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(androidx.compose.ui.platform.LocalDensity.current.density, fontScale),
                        ) {
                            val size = if (widthDp > 0) androidx.compose.ui.Modifier.requiredSize(widthDp.dp, heightDp.dp) else androidx.compose.ui.Modifier
                            CalendarScreen(repo = repo, twentyFourHour = true, onBack = {}, openPushTag = pushTag, onOpenedPush = { opened += "opened" }, modifier = size)
                        }
                    }
                }
                waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(ready, substring = true).fetchSemanticsNodes().isNotEmpty() }
                block(repo)
            }
        } finally {
            scope.cancel()
        }
    }

    private fun ComposeUiTest.shows(text: String) =
        onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.field(label: String) = onNode(hasSetTextAction() and hasText(label))

    @Test
    fun `today's events are listed on today with their times`() = calendar {
        // Shown in the calendar's own zone, UTC here: local noon is 16:00 in summer.
        val row = onAllNodes(hasText("Dentist") and hasText("–", substring = true)).fetchSemanticsNodes()
        assertTrue(row.isNotEmpty(), "listed with its start and end")
    }

    @Test
    fun `a new event goes to the ship with what was typed, and Cancel sends nothing`() = calendar {
        onNodeWithContentDescription("New event").performClick()
        waitUntil(timeoutMillis = 5_000) { shows("Repeats") }
        onAllNodesWithText("Cancel")[0].performClick()
        waitForIdle()
        assertTrue(writes.isEmpty(), "cancelled")

        onNodeWithContentDescription("New event").performClick()
        waitUntil(timeoutMillis = 5_000) { shows("Repeats") }
        field("Name").performTextInput("Lunch with Bus")
        onAllNodesWithText("Save")[0].performClick()
        waitUntil(timeoutMillis = 5_000) { writes.isNotEmpty() }
        val body = writes.single().second
        assertTrue("Lunch with Bus" in body, body)
        // On show once the ship has it, though its window never has: the
        // repo's own stand-in, which every screen reads, and not this
        // screen's beside it as well.
        waitUntil(timeoutMillis = 5_000) { shows("Lunch with Bus") }
        assertEquals(
            onAllNodesWithText("Dentist").fetchSemanticsNodes().size,
            onAllNodesWithText("Lunch with Bus").fetchSemanticsNodes().size,
            "shown as often as an event the ship has, not twice",
        )
    }

    // ─── calendar colours ─────────────────────────────────────────

    @Test
    fun `colourless calendars show three different dots in the filter chips`() = calendar {
        val dots = listOf("default", "~nec/work", "family").map { dot("cal-dot-$it") }
        assertEquals(listOf(scheme!!.primary, scheme!!.secondary, scheme!!.tertiary), dots)
        assertEquals(3, dots.toSet().size)
    }

    @Test
    fun `a calendar with its own colour keeps it`() {
        calendarsJson = """[{"id":"default","name":"Personal","color":"#112233"},{"id":"~nec/work","name":"Work"},{"id":"family","name":"Family"}]"""
        calendar {
            assertEquals(androidx.compose.ui.graphics.Color(0xFF112233), dot("cal-dot-default"))
            // It used no slot: the next two take the first two.
            assertEquals(scheme!!.primary, dot("cal-dot-~nec/work"))
            assertEquals(scheme!!.secondary, dot("cal-dot-family"))
        }
    }

    @Test
    fun `an entry's own colour wins over its calendar's`() {
        moreRows = """,{"id":"c1","cal":"default","meta":{"name":"Choir","color":"#ff0000"},"l":${soon + 4 * HOUR},"r":${soon + 5 * HOUR}}"""
        calendar {
            waitUntil(timeoutMillis = 5_000) { shows("Choir") }
            assertEquals(androidx.compose.ui.graphics.Color(0xFFFF0000), dot("event-dot-c1"))
            assertEquals(scheme!!.primary, dot("event-dot-e1"))
            assertEquals(scheme!!.secondary, dot("event-dot-b1"))
        }
    }

    @Test
    fun `nothing is written to the ship for a fallback colour`() = calendar {
        waitForIdle()
        assertTrue(writes.isEmpty(), "no write: $writes")
    }

    // ─── the month ────────────────────────────────────────────────

    private val todayDate: String get() = java.time.LocalDate.now().toString()

    /** Whether [text] is drawn inside the month's cell for [date], not only in the day list. */
    private fun ComposeUiTest.inCell(date: String, text: String) =
        onAllNodes(hasText(text) and hasAnyAncestor(hasTestTag("month-cell-$date")), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.inGrid(text: String) =
        onAllNodes(hasText(text) and hasAnyAncestor(hasTestTag("month-grid")), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    /** A cell that is not selected says nothing of it: a false would be read out on every day. */
    private fun androidx.compose.ui.test.SemanticsNodeInteraction.assertNotSelected() =
        assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Selected))

    /** A day other than today, in the month shown. */
    private fun otherDay(): java.time.LocalDate = java.time.LocalDate.now().let { if (it.dayOfMonth >= 20) it.minusDays(3) else it.plusDays(3) }

    /** The pixel near a cell's top-right, where no number or name is. */
    private fun ComposeUiTest.cornerOf(date: java.time.LocalDate): androidx.compose.ui.graphics.Color {
        val img = onNodeWithTag("month-cell-$date", useUnmergedTree = true).captureToImage().toPixelMap()
        return img[img.width - 10, 10]
    }

    @Test
    fun `a wide month names the day's events`() = calendar(widthDp = 1280) {
        assertTrue(inCell(todayDate, "Standup"))
        assertTrue(inCell(todayDate, "Dentist"))
    }

    @Test
    fun `a day with more than fit says plus 2`() {
        moreRows = (1..2).joinToString("") { n -> ",{\"id\":\"x$n\",\"cal\":\"default\",\"meta\":{\"name\":\"Extra $n\"},\"l\":${soon + (3 + n) * HOUR},\"r\":${soon + (4 + n) * HOUR}}" }
        calendar(widthDp = 1280) {
            assertTrue(inCell(todayDate, "+2"))
        }
    }

    @Test
    fun `a phone month draws one dot per event and no names`() {
        moreRows = ",{\"id\":\"x1\",\"cal\":\"default\",\"meta\":{\"name\":\"Extra\"},\"l\":${soon + 4 * HOUR},\"r\":${soon + 5 * HOUR}}"
        calendar(widthDp = 390) {
            // Five events today: Dentist, Standup, Board meeting, Fencing lesson, Extra.
            val dots = onAllNodes(hasTestTag("month-dot") and hasAnyAncestor(hasTestTag("month-cell-$todayDate")), useUnmergedTree = true).fetchSemanticsNodes().size
            assertEquals(5, dots)
            assertFalse(inGrid("Standup"))
            assertFalse(inGrid("Dentist"))
        }
    }

    @Test
    fun `today is a filled number, not a filled cell`() = calendar(widthDp = 390) {
        val primary = scheme!!.primary
        // Today starts selected: pick another day so its cell is bare.
        onNodeWithTag("month-cell-${otherDay()}", useUnmergedTree = true).performClick()
        waitForIdle()
        val num = onNodeWithTag("month-today", useUnmergedTree = true).captureToImage().toPixelMap()
        assertEquals(primary, num[num.width / 2, 2], "the number sits on a primary circle")
        assertEquals(cornerOf(java.time.LocalDate.now().plusDays(1)), cornerOf(java.time.LocalDate.now()), "today's cell has no fill of its own")
    }

    @Test
    fun `the selected day takes selectedLook, and today stays unfilled when it is selected`() = calendar(widthDp = 390) {
        val other = otherDay()
        onNodeWithTag("month-cell-$other", useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithTag("month-cell-$other").assertIsSelected()
        onNodeWithTag("month-cell-$todayDate").assertNotSelected()
        assertEquals(cornerOf(other.plusDays(1)), cornerOf(java.time.LocalDate.now()), "unselected, today's cell is bare")
        // Selecting today leaves its number as it was.
        onNodeWithTag("month-cell-$todayDate", useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithTag("month-cell-$todayDate").assertIsSelected()
        onNodeWithTag("month-today", useUnmergedTree = true).assertExists()
    }

    @Test
    fun `a selected other day and today are told apart without colour`() = calendar(widthDp = 390) {
        val other = otherDay()
        onNodeWithTag("month-cell-$other", useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithTag("month-today", useUnmergedTree = true)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Today"))
        onNodeWithTag("month-cell-$other").assertIsSelected()
        onNodeWithTag("month-cell-$todayDate").assertNotSelected()
    }

    // ─── task priority ────────────────────────────────────────────

    // "b4bp calendar is adding priority to tasks. talon should too".
    @Test
    fun `tasks show their priority, most pressing first, and the editor sets it`() {
        tasksJson = """[
            {"id":"t1","cal":"default","cat":"todo","meta":{"name":"Buy milk"},"priority":0},
            {"id":"t2","cal":"default","cat":"todo","meta":{"name":"Pay rent"},"priority":1}]"""
        calendar {
            onNodeWithContentDescription("Tasks").performClick()
            waitUntil(timeoutMillis = 5_000) { shows("Pay rent") }
            assertTrue(shows("High"))
            val top = { name: String -> onNodeWithText(name).fetchSemanticsNode().boundsInRoot.top }
            assertTrue(top("Pay rent") < top("Buy milk"), "the high one first, as the calendar's page has it")
            onNodeWithText("Buy milk").performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Edit").fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText("Edit").performClick()
            waitUntil(timeoutMillis = 5_000) { shows("Priority") }
            chip("Medium")
            save()
            val body = wrote("edit-event")
            assertTrue("\"priority\":5" in body, body)
        }
    }

    @Test
    fun `a task edit that leaves the priority alone sends none, and the ship keeps it`() {
        tasksJson = """[{"id":"t1","cal":"default","cat":"todo","meta":{"name":"Buy milk"},"priority":3}]"""
        calendar {
            onNodeWithContentDescription("Tasks").performClick()
            waitUntil(timeoutMillis = 5_000) { shows("Buy milk") }
            onNodeWithText("Buy milk").performClick()
            waitUntil(timeoutMillis = 5_000) { shows("High priority") }
            onNodeWithText("Edit").performClick()
            waitUntil(timeoutMillis = 5_000) { shows("Priority") }
            field("Name").performTextReplacement("Buy oat milk")
            save()
            assertTrue("priority" !in wrote("Buy oat milk"), "a 3 it did not set goes back untouched")
        }
    }

    // A calendar older than priority is offered none and sent none.
    @Test
    fun `a calendar that does not keep a priority is offered none`() = calendar {
        onNodeWithContentDescription("Tasks").performClick()
        waitUntil(timeoutMillis = 5_000) { shows("Buy milk") }
        onNodeWithText("Buy milk").performClick()
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Edit").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithText("Edit").performClick()
        waitUntil(timeoutMillis = 5_000) { shows("Edit task") }
        assertTrue(!shows("Priority"))
        field("Name").performTextReplacement("Buy oat milk")
        save()
        assertTrue("priority" !in wrote("Buy oat milk"))
    }

    @Test
    fun `an open task is listed, and ticking it writes it done`() = calendar {
        onNodeWithContentDescription("Tasks").performClick()
        waitUntil(timeoutMillis = 5_000) { shows("Buy milk") }
        assertTrue(shows("Open 1"))
        onAllNodes(isToggleable())[0].performClick()
        waitUntil(timeoutMillis = 5_000) { writes.isNotEmpty() }
        assertTrue("t1" in writes.single().second, writes.single().second)
    }

    @Test
    fun `a task's editor opens at once, and its save reads back only what it changed`() {
        holdDetail = true
        calendar {
            onNodeWithContentDescription("Tasks").performClick()
            waitUntil(timeoutMillis = 5_000) { shows("Buy milk") }
            onNodeWithText("Buy milk").performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Edit").fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText("Edit").performClick()
            // It waited on the ship's copy of the task, which a busy ship took minutes to send.
            waitUntil(timeoutMillis = 2_000) { shows("Edit task") }
            field("Name").performTextReplacement("Buy oat milk")
            // The ship will have it once written: the read-back finds it moved.
            tasksJson = """[{"id":"t1","cal":"default","cat":"todo","meta":{"name":"Buy oat milk"}}]"""
            reads.clear()
            onAllNodesWithText("Save")[0].performClick()
            waitUntil(timeoutMillis = 5_000) { writes.isNotEmpty() }
            assertTrue("Buy oat milk" in writes.single().second, writes.single().second)
            waitUntil(timeoutMillis = 5_000) { reads.any { it.endsWith("/events.json") } }
            waitForIdle()
            assertTrue(
                reads.none { it.endsWith("/calendars.json") || it.endsWith("/shares.json") || it.endsWith("/google.json") },
                "a task's save reads the lists it changed, not the calendars: $reads",
            )
            assertTrue(reads.none { it.endsWith("/window.json") }, "an undated task is in no window: $reads")
        }
    }

    // "saving a todo edit takes way too long": the task list kept the old
    // task until the ship had answered, seconds on a busy one.
    private fun ComposeUiTest.renameMilk() {
        onNodeWithContentDescription("Tasks").performClick()
        waitUntil(timeoutMillis = 5_000) { shows("Buy milk") }
        onNodeWithText("Buy milk").performClick()
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Edit").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithText("Edit").performClick()
        waitUntil(timeoutMillis = 2_000) { shows("Edit task") }
        field("Name").performTextReplacement("Buy oat milk")
        onAllNodesWithText("Save")[0].performClick()
    }

    @Test
    fun `a task edit is in the task list at Save, before a slow ship answers`() {
        holdDetail = true
        val takes = kotlinx.coroutines.CompletableDeferred<Unit>()
        shipTakes = takes
        calendar {
            renameMilk()
            waitUntil(timeoutMillis = 2_000) { shows("Buy oat milk") && !shows("Edit task") }
            assertTrue(!shows("Buy milk"), "the old name is gone")
            assertTrue(writes.isEmpty(), "and the ship has not taken it yet")
            tasksJson = """[{"id":"t1","cal":"default","cat":"todo","meta":{"name":"Buy oat milk"}}]"""
            takes.complete(Unit)
            waitUntil(timeoutMillis = 5_000) { writes.isNotEmpty() }
            waitForIdle()
            assertTrue(shows("Buy oat milk"))
        }
    }

    @Test
    fun `a task edit the ship refuses goes back to what it was`() {
        holdDetail = true
        refuse = true
        calendar { repo ->
            renameMilk()
            waitUntil(timeoutMillis = 5_000) { shows("did not take") }
            // The list is back as it was; the change waits in the editor it
            // reopened, to try again.
            assertEquals("Buy milk", repo.tasks.value?.single { it.id == "t1" }?.name)
            assertTrue(onAllNodes(hasSetTextAction() and hasText("Buy oat milk")).fetchSemanticsNodes().isNotEmpty())
        }
    }

    @Test
    fun `the month moves on and back, and Today comes home`() = calendar {
        val fmt = java.time.format.DateTimeFormatter.ofPattern("MMM yyyy", java.util.Locale.ENGLISH)
        val now = java.time.YearMonth.now()
        assertTrue(shows(now.format(fmt)))
        // Both views are on screen, Month chosen.
        onNodeWithText("Month").assertIsSelected()
        onNodeWithText("Week").assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, false))
        onNodeWithContentDescription("Next month").performClick()
        waitUntil(timeoutMillis = 5_000) { shows(now.plusMonths(1).format(fmt)) }
        onNodeWithContentDescription("Previous month").performClick()
        onNodeWithContentDescription("Previous month").performClick()
        waitUntil(timeoutMillis = 5_000) { shows(now.minusMonths(1).format(fmt)) }
        onAllNodesWithText("Today")[0].performClick()
        waitUntil(timeoutMillis = 5_000) { shows(now.format(fmt)) }
    }

    @Test
    fun `Week switches the grid and the arrows then step a week`() = calendar {
        onNodeWithText("Week").performClick()
        waitUntil(timeoutMillis = 5_000) { shows("Next week") || onAllNodesWithContentDescription("Next week").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithText("Week").assertIsSelected()
        assertTrue(onAllNodesWithContentDescription("Next month").fetchSemanticsNodes().isEmpty())
        val first = java.time.LocalDate.now()
        onNodeWithContentDescription("Next week").performClick()
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(first.plusWeeks(1).dayOfMonth.toString()).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithText("Month").performClick()
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithContentDescription("Next month").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun `the choice survives leaving the screen and coming back`() = calendar { repo ->
        onNodeWithText("Week").performClick()
        waitForIdle()
        assertTrue(repo.weekView.value, "the repo keeps it, so a new screen reads it")
    }

    @Test
    fun `on a phone the switch has its own line under the chips, on a desktop it is in the bar`() {
        calendar(widthDp = 390) {
            val chips = onNodeWithText("Family").getUnclippedBoundsInRoot()
            val sw = onNodeWithText("Week").getUnclippedBoundsInRoot()
            assertTrue(sw.top >= chips.bottom, "under the chips: ${sw.top} vs ${chips.bottom}")
        }
        calendar(widthDp = 1280) {
            val today = onAllNodesWithText("Today")[0].getUnclippedBoundsInRoot()
            val sw = onNodeWithText("Week").getUnclippedBoundsInRoot()
            assertTrue(sw.top < 60.dp && today.top < 60.dp, "both in the bar: ${sw.top}, ${today.top}")
        }
    }

    // ─── one event, opened ─────────────────────────────────────────

    private fun ComposeUiTest.open(name: String) {
        onAllNodesWithText(name, substring = true)[0].performClick()
        waitUntil(timeoutMillis = 5_000) { shows("Close") }
    }

    // The details are a window of their own, handed the platform's link
    // handler again: a talon:// link in an event's note went to the system
    // instead of to the app.
    @Test
    fun `a talon link in an event's note goes to the app's own handler`() {
        moreRows = """,{"id":"e7","cal":"default","meta":{"name":"Seed swap","note":"Notes in talon://chat/~bus/seeds"},"l":${soon + 4 * HOUR},"r":${soon + 5 * HOUR}}"""
        val toApp = java.util.concurrent.CopyOnWriteArrayList<String>()
        val app = object : androidx.compose.ui.platform.UriHandler {
            override fun openUri(uri: String) { toApp += uri }
        }
        calendar(links = app) {
            open("Seed swap")
            onNodeWithText("talon://chat/~bus/seeds").performScrollTo().performClick()
            waitForIdle()
            assertEquals(listOf("talon://chat/~bus/seeds"), toApp.toList())
        }
    }

    private fun ComposeUiTest.wrote(action: String): String {
        waitUntil(timeoutMillis = 5_000) { writes.any { action in it.second } }
        return writes.last { action in it.second }.second
    }

    @Test
    fun `an event opened offers its place, and the number and link in its note`() = calendar {
        open("Dentist")
        // The dialog brings its own clipboard and link handler, so what
        // is checked is what is offered, not what a tap does.
        for (what in listOf("Copy the place", "Copy the number", "Copy the link")) {
            assertTrue(onAllNodesWithContentDescription(what).fetchSemanticsNodes().size == 1, what)
        }
        assertTrue(onAllNodesWithText("020 7946 0958").fetchSemanticsNodes().size == 1)
        assertTrue(onAllNodesWithText("https://dent.example/book").fetchSemanticsNodes().size == 1)
        assertTrue(shows("Personal"))
    }

    @Test
    fun `deleting an event asks once more, and Keep keeps it`() = calendar {
        open("Dentist")
        onNodeWithText("More").performClick()
        onNodeWithText("Delete").performClick()
        waitUntil(timeoutMillis = 5_000) { shows("Delete \"Dentist\"?") }
        onNodeWithText("Keep").performClick()
        assertTrue(!shows("Delete \"Dentist\"?") && writes.isEmpty())
        onNodeWithText("More").performClick()
        onNodeWithText("Delete").performClick()
        onNodeWithText("Delete").performClick()
        assertTrue("\"id\":\"e1\"" in wrote("del-event"))
    }

    @Test
    fun `one of a series is skipped, and deleting says it takes the series`() = calendar {
        open("Standup")
        onNodeWithText("More").performClick()
        onNodeWithText("Delete series").performClick()
        waitUntil(timeoutMillis = 5_000) { shows("Delete every occurrence of \"Standup\"?") }
        onNodeWithText("Skip this one").performClick()
        val skip = wrote("skip-event")
        assertTrue("\"id\":\"s1\"" in skip && "\"idx\":3" in skip, skip)
    }

    @Test
    fun `this one only, edited, adds it back as it now is and then skips the occurrence`() = calendar {
        open("Standup")
        onNodeWithText("Edit").performClick()
        waitUntil(timeoutMillis = 5_000) { shows("This change applies to") }
        onNodeWithText("This one only").performScrollTo().performClick()
        field("Name").performTextReplacement("Standup, moved")
        onAllNodesWithText("Save")[0].performClick()
        val skip = wrote("skip-event")
        assertTrue("\"idx\":3" in skip, skip)
        val added = wrote("Standup, moved")
        // A new single event, the series left as it was.
        assertTrue("add-event" in added && Regex("kind.{0,6}once").containsMatchIn(added), added)
        // Added first: skipping first lost the occurrence when the add was refused.
        assertTrue(writes.indexOfFirst { "Standup, moved" in it.second } < writes.indexOfFirst { "skip-event" in it.second })
    }

    /** The clock hour the editor's [label] button says. */
    private fun ComposeUiTest.hourOf(label: String) = Regex("$label (\\d\\d):").find(
        onNode(hasText(label, substring = true)).fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.Text].joinToString { it.text },
    )!!.groupValues[1].toInt()

    private fun ComposeUiTest.setHour(label: String, hour: Int) {
        val was = hourOf(label).toString().padStart(2, '0')
        onNode(hasText(label, substring = true)).performScrollTo().performClick()
        waitForIdle()
        onNode(hasSetTextAction() and hasText(was)).performTextReplacement(hour.toString().padStart(2, '0'))
        onNodeWithText("OK").performClick()
        waitForIdle()
    }

    private fun sentMinutes(body: String) = Regex("dur_min\\D{1,6}(\\d+)").find(body)!!.groupValues[1].toInt()

    // An event of 50 hours whose end was moved by an hour was saved as one
    // of 3: the days it ran for were dropped (review of 1.8.69-rc1).
    @Test
    fun `a new end time on an event of days keeps its days`() {
        standupMin = 50 * 60
        calendar {
            open("Standup")
            onNodeWithText("Edit").performClick()
            waitUntil(timeoutMillis = 5_000) { shows("2 days on") || shows("3 days on") }
            val was = hourOf("Ends")
            val to = if (was == 0) 1 else was - 1
            setHour("Ends", to)
            onAllNodesWithText("Save")[0].performClick()
            assertEquals((50 + to - was) * 60, sentMinutes(wrote("dur_min")))
        }
    }

    // Nothing in the editor could make an event longer than a day.
    @Test
    fun `the end's day is picked, on a phone too`() = calendar(widthDp = 360, heightDp = 740) {
        newEvent()
        field("Name").performTextInput("Retreat")
        // A fixed start: the next hour's event ends tomorrow late in the evening.
        setHour("Starts", 9)
        assertTrue(shows("Same day"))
        onNodeWithText("Same day").performScrollTo().performClick()
        waitForIdle()
        onNodeWithContentDescription("Switch to text input mode").performClick()
        waitForIdle()
        // A new event is on the device's today: UTC's is tomorrow in an evening west of it.
        val day = java.time.LocalDate.now().plusDays(2)
        onNode(hasSetTextAction() and hasText("Date", substring = true)).performTextReplacement("%02d%02d%04d".format(day.monthValue, day.dayOfMonth, day.year))
        waitForIdle()
        onNodeWithText("OK").performClick()
        waitForIdle()
        assertTrue(shows("2 days on"))
        save()
        assertEquals(49 * 60, sentMinutes(wrote("Retreat")))
    }

    /** Opens the lesson's editor on today's occurrence and sets its hour. */
    private fun ComposeUiTest.moveLesson(scope: String?, hour: String) {
        onAllNodesWithText("Fencing lesson", substring = true)[0].performScrollTo().performClick()
        waitUntil(timeoutMillis = 5_000) { shows("Close") }
        onNodeWithText("Edit").performClick()
        waitUntil(timeoutMillis = 5_000) { shows("This change applies to") }
        // It opens on the occurrence, at 16:00 where the lesson is, not on the
        // day the series began.
        assertTrue(shows(io.nisfeb.talon.util.formatDate(kotlinx.datetime.LocalDate(lessonDay.year, lessonDay.monthValue, lessonDay.dayOfMonth))), "opens on today's lesson")
        if (scope != null) onNodeWithText(scope).performScrollTo().performClick()
        // Starts is a button that opens the clock, which takes the hour typed.
        onNode(hasText("Starts", substring = true)).performScrollTo().performClick()
        waitForIdle()
        onNode(hasSetTextAction() and hasText("16")).performTextReplacement(hour)
        onNodeWithText("OK").performClick()
        waitForIdle()
        onAllNodesWithText("Save")[0].performClick()
    }
    private fun wallMs(d: java.time.LocalDate, h: Int) = d.atTime(h, 0).toInstant(java.time.ZoneOffset.UTC).toEpochMilli()

    // "I've moved Magnus fencing to 5pm on the calendar twice and it still doesn't save."
    // A busy ship's read of an event opened the editor over whatever was
    // opened while it was on its way: Edit on the Dentist, then + and a
    // name typed, and the Dentist's read landing made the editor the
    // Dentist's, so Save wrote the new event over it.
    @Test
    fun `a slow event read does not take over an editor opened since`() {
        val takes = kotlinx.coroutines.CompletableDeferred<Unit>()
        detailTakes = takes
        calendar {
            open("Dentist")
            onNodeWithText("Edit").performClick()
            waitForIdle()
            newEvent()
            field("Name").performTextInput("Lunch with Bus")
            takes.complete(Unit)
            // The Dentist's read has landed and been put aside.
            waitUntil(timeoutMillis = 5_000) { reads.count { it.endsWith("/event.json") } >= 1 }
            Thread.sleep(300)
            waitForIdle()
            save()
            val added = wrote("add-event")
            assertTrue("Lunch with Bus" in added, added)
            assertTrue(writes.none { "edit-event" in it.second }, "the new event was written over the Dentist: $writes")
        }
    }

    @Test
    fun `a series moved to five, every occurrence, moves on the ship`() = calendar {
        moveLesson(scope = null, hour = "17")
        val edit = wrote("edit-event")
        assertTrue("\"start_ms\":${wallMs(java.time.LocalDate.of(2026, 8, 31), 17)}" in edit, "from its own first day, an hour later: $edit")
        assertTrue("FREQ=WEEKLY;UNTIL=20261020T025959Z" in edit && "\"cal\":\"family\"" in edit && "America/New_York" in edit, edit)
        assertTrue(writes.none { "skip-event" in it.second || "add-event" in it.second }, "the series itself, nothing added")
    }

    @Test
    fun `one lesson moved to five, this one only, is a one-off at five and the old one skipped`() = calendar {
        moveLesson(scope = "This one only", hour = "17")
        val skip = wrote("skip-event")
        assertTrue("\"id\":\"f1\"" in skip && "\"idx\":5" in skip, skip)
        val added = writes.first { "add-event" in it.second }.second
        assertTrue("\"start_ms\":${wallMs(lessonDay, 17)}" in added && Regex("kind.{0,6}once").containsMatchIn(added) && "America/New_York" in added, added)
        assertTrue(writes.none { "edit-event" in it.second }, "the series left as it was")
    }

    @Test
    fun `this and following restarts the series at five on that day, not at midnight, in one split`() = calendar {
        moveLesson(scope = "This and following", hour = "17")
        val split = wrote("split-event")
        assertTrue("\"id\":\"f1\"" in split && "\"home\":\"family\"" in split && "\"idx\":5" in split, split)
        assertTrue("\"start_ms\":${wallMs(lessonDay, 17)}" in split && "FREQ=WEEKLY" in split, split)
        // Two steps lost every later lesson when the add was refused after the cap.
        assertTrue(writes.none { "cap-event" in it.second || "add-event" in it.second }, writes.toString())
    }

    @Test
    fun `a move whose skip the ship refuses says the old one is still there, and does not offer to add it twice`() = calendar {
        refuseSkip = true
        moveLesson(scope = "This one only", hour = "17")
        waitUntil(timeoutMillis = 5_000) { shows("kept the old one too") }
        assertEquals(1, writes.count { "add-event" in it.second })
        assertFalse(shows("This change applies to"), "the editor stays closed")
    }

    @Test
    fun `an event on a calendar shared read-only can be read but not changed`() = calendar {
        open("Board meeting")
        assertTrue(shows("Work · shared with you, read-only"))
        for (gone in listOf("Edit", "More", "Done")) assertTrue(onAllNodesWithText(gone).fetchSemanticsNodes().isEmpty(), gone)
    }

    // ─── reminders ─────────────────────────────────────────────────

    // "add reminder configuration and editing to talon".
    @Test
    fun `an event's reminders show on its row and in its details, and a new one can have one`() {
        reminders = true
        calendar {
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithContentDescription("Has reminders").fetchSemanticsNodes().size == 1 }
            open("Dentist")
            assertTrue(shows("15 min before"))
            onNodeWithText("Close").performClick()
            newEvent()
            field("Name").performTextInput("Lunch with Bus")
            unfold() // the reminders are folded away now
            chip("+ 30 min before")
            assertTrue(onAllNodesWithContentDescription("Remove 30 min before").fetchSemanticsNodes().size == 1)
            save()
            val body = wrote("Lunch with Bus")
            assertTrue(""""alarms":[{"kind":"before","s":1800,"desc":""}]""" in body, body)
        }
    }

    // An edit that does not touch them sends none, and the ship keeps
    // them; one that does sends the whole list, a kind this app does not
    // edit going back as it came.
    @Test
    fun `an edit that leaves the reminders alone sends none, and the ship keeps them`() {
        reminders = true
        calendar {
            open("Standup")
            onNodeWithText("Edit").performClick()
            waitUntil(timeoutMillis = 5_000) { shows("At the end") }
            field("Name").performTextReplacement("Standup, renamed")
            save()
            assertTrue("alarms" !in wrote("Standup, renamed"), "untouched, not sent")
        }
    }

    @Test
    fun `an edit to the reminders sends the whole list, keeping a kind this app does not edit`() {
        reminders = true
        calendar {
            open("Standup")
            onNodeWithText("Edit").performClick()
            waitUntil(timeoutMillis = 5_000) { shows("At the end") }
            chip("+ 5 min before")
            save()
            val body = wrote("edit-event")
            assertTrue(""""alarms":[{"kind":"offset","from":"end","after":true,"s":0,"desc":"wrap up"},{"kind":"before","s":300,"desc":""}]""" in body, body)
        }
    }

    @Test
    fun `this one only takes the series' reminders with it`() {
        reminders = true
        calendar {
            open("Standup")
            onNodeWithText("Edit").performClick()
            waitUntil(timeoutMillis = 5_000) { shows("This change applies to") }
            onNodeWithText("This one only").performScrollTo().performClick()
            field("Name").performTextReplacement("Standup, moved")
            save()
            val added = wrote("Standup, moved")
            assertTrue(""""alarms":[{"kind":"offset","from":"end","after":true,"s":0,"desc":"wrap up"}]""" in added, added)
        }
    }

    // A calendar older than reminders shows none and is sent none: one set
    // there would go nowhere.
    @Test
    fun `a calendar that does not keep reminders is offered none`() = calendar {
        waitForIdle()
        assertTrue(onAllNodesWithContentDescription("Has reminders").fetchSemanticsNodes().isEmpty())
        newEvent()
        assertTrue(!shows("Reminders") && !shows("before"))
        field("Name").performTextInput("Lunch with Bus")
        save()
        assertTrue("alarms" !in wrote("Lunch with Bus"))
        onNodeWithContentDescription("Calendars").performClick()
        waitUntil(timeoutMillis = 5_000) { shows("New calendar") }
        assertTrue(!shows("Heads-up before every timed event"))
    }

    // Set elsewhere to a value this page does not offer, it still shows as the one chosen.
    @Test
    fun `a heads-up set elsewhere shows as chosen`() {
        reminders = true
        leadMin = 120
        calendar {
            onNodeWithContentDescription("Calendars").performClick()
            waitUntil(timeoutMillis = 5_000) { shows("Heads-up before every timed event") }
            assertTrue(onAllNodes(hasText("120 min") and androidx.compose.ui.test.isSelected()).fetchSemanticsNodes().size == 1)
        }
    }

    @Test
    fun `the heads-up before every timed event is set, or turned off`() {
        reminders = true
        calendar { repo ->
            onNodeWithContentDescription("Calendars").performClick()
            waitUntil(timeoutMillis = 5_000) { shows("Heads-up before every timed event") }
            chip("Off")
            val body = wrote("lead_min")
            assertTrue("""{"action":"config","lead_min":0}""" == body, body)
            waitUntil(timeoutMillis = 5_000) { repo.leadMin.value == 0 }
        }
    }

    // ─── the new event form ────────────────────────────────────────

    private fun ComposeUiTest.newEvent() {
        onNodeWithContentDescription("New event").performClick()
        waitUntil(timeoutMillis = 5_000) { shows("Repeats") }
    }

    private fun ComposeUiTest.chip(label: String) = onAllNodesWithText(label).let { it[it.fetchSemanticsNodes().size - 1] }.performScrollTo().performClick()

    private fun ComposeUiTest.save() = onAllNodesWithText("Save")[0].performClick()

    private fun sentMatching(pattern: String) = writes.any { Regex(pattern).containsMatchIn(it.second) }

    // The first calendar took every new event and task: "birthday", by the
    // ship's sort. Put first by the owner, another takes them.
    @Test
    fun `a new event and a new task go to the calendar the owner put first`() {
        calendarsJson = """[{"id":"birthday","name":"Birthdays","kind":"local"},{"id":"default","name":"Personal","kind":"local"},{"id":"work","name":"Work","kind":"local"}]"""
        calendar(ready = "Dentist") { repo ->
            // What the device holds for another ship's calendars is not lost to a move here.
            repo.seedOrder(listOf("garden", "allotment"))
            repo.moveCalendar("work", up = true)
            repo.moveCalendar("work", up = true)
            assertEquals(listOf("work", "birthday", "default"), repo.calendars.value.map { it.id })
            assertEquals(listOf("work", "birthday", "default", "garden", "allotment"), repo.order.value)
            newEvent()
            field("Name").performTextInput("Planning")
            save()
            assertTrue("\"cal\":\"work\"" in wrote("Planning"), "the event went to the first")
            onNodeWithContentDescription("Tasks").performClick()
            onNodeWithText("Add task").performClick()
            field("Name").performTextInput("File the report")
            save()
            assertTrue("\"cal\":\"work\"" in wrote("File the report"), "the task went to the first")
            // And a read of the ship again does not undo the order.
            kotlinx.coroutines.runBlocking { repo.refreshAll() }
            assertEquals(listOf("work", "birthday", "default"), repo.calendars.value.map { it.id })
        }
    }

    // The menu's Tasks entry: the list at once, and no month to go to.
    @Test
    fun `opened for its tasks, the screen is the task list, and a task is added there`() {
        val scope = CoroutineScope(SupervisorJob())
        val repo = CalendarRepo(http, scope, pollIntervalMs = 60 * 60_000L).apply { attach("https://ship.test") }
        runBlocking { repo.refresh(); repo.refreshAll() }
        try {
            runComposeUiTest {
                setContent { TalonTheme(darkTheme = false) { CalendarScreen(repo = repo, twentyFourHour = true, onBack = {}, tasksOnly = true) } }
                waitUntil(timeoutMillis = 5_000) { shows("Add task") }
                assertTrue(onAllNodesWithContentDescription("Month").fetchSemanticsNodes().isEmpty(), "no way to the month: the Calendar entry is that")
                assertTrue(onAllNodesWithContentDescription("Tasks").fetchSemanticsNodes().isEmpty())
                onNodeWithText("Add task").performClick()
                waitUntil(timeoutMillis = 5_000) { shows("New task") }
                field("Name").performTextInput("Water the plants")
                save()
                assertTrue("Water the plants" in wrote("Water the plants"))
            }
        } finally {
            scope.cancel()
        }
    }

    // A user, 2026-11-02, on a phone: "I have more than 3 calendars but
    // that area doesn't scroll sideways or anything". The chips sat in
    // one row, and the last was squeezed to a letter a line, as was "A
    // date each year".
    @Test
    fun `every calendar's chip shows whole in the event dialog, and the last can be picked`() {
        val names = listOf("Personal", "Work", "Family", "Birthdays", "General", "EBTM meetups", "Holidays abroad")
        calendarsJson = names.mapIndexed { i, n -> """{"id":"c$i","name":"$n","kind":"local"}""" }.joinToString(",", "[", "]")
        calendar(ready = "Dentist") {
            newEvent()
            field("Name").performTextInput("Masquerade Show")
            fun label(text: String) = onAllNodesWithText(text).fetchSemanticsNodes().last().boundsInRoot
            val oneLine = label("Work").height
            for (n in names + listOf("At a time", "All day", "A date each year")) {
                val b = label(n)
                assertTrue(b.height < oneLine * 1.5f, "$n is on one line, not squeezed: $b, a line is $oneLine")
            }
            chip("Holidays abroad")
            save()
            assertTrue("\"cal\":\"c6\"" in wrote("Masquerade Show"), "saved to the last calendar")
        }
    }

    // "now calendar says the ship isn't taking my changes to events": the
    // ship was down for a restart. Said as that, and the edit is kept.
    @Test
    fun `a save while the ship is down says so, and the editor comes back with the change to try again`() = calendar {
        open("Dentist")
        onNodeWithText("Edit").performClick()
        waitUntil(timeoutMillis = 5_000) { shows("Repeats") }
        field("Name").performTextReplacement("Dentist, moved")
        down = true
        save()
        waitUntil(timeoutMillis = 5_000) { shows("Your node isn't answering") }
        assertTrue(onAllNodes(hasSetTextAction() and hasText("Dentist, moved")).fetchSemanticsNodes().isNotEmpty(), "the edit is still there")
        assertTrue(!shows("did not take") && !shows("<html"), "not a refusal, and no markup")
        assertTrue(writes.isEmpty())
        down = false
        save()
        wrote("Dentist, moved")
    }

    @Test
    fun `a save the ship refuses still says the ship did not take it`() = calendar {
        open("Dentist")
        onNodeWithText("Edit").performClick()
        waitUntil(timeoutMillis = 5_000) { shows("Repeats") }
        refuse = true
        save()
        waitUntil(timeoutMillis = 5_000) { shows("Your node did not take the change") }
        assertTrue(!shows("isn't answering"))
    }

    @Test
    fun `an event needs a name before it goes`() = calendar {
        newEvent()
        save()
        waitUntil(timeoutMillis = 5_000) { shows("A name is needed.") }
        assertTrue(writes.isEmpty())
    }

    @Test
    fun `a weekly event needs its weekdays, and goes with the ones picked`() = calendar {
        newEvent()
        field("Name").performTextInput("Choir")
        chip("Weekly")
        save()
        waitUntil(timeoutMillis = 5_000) { shows("Pick the weekdays.") }
        assertTrue(writes.isEmpty())
        chip("Tu")
        save()
        waitUntil(timeoutMillis = 5_000) { writes.isNotEmpty() }
        assertTrue(sentMatching("weekly") && sentMatching("tue"), writes.toString())
    }

    @Test
    fun `a zone the calendar does not know is refused`() = calendar {
        newEvent()
        field("Name").performTextInput("Call with Nec")
        unfold() // the zone is folded away now
        field("Zone").performScrollTo().performTextInput("Mars/Olympus")
        save()
        waitUntil(timeoutMillis = 5_000) { shows("That zone is not one the calendar knows.") }
        assertTrue(writes.isEmpty())
    }

    @Test
    fun `a zone that is refused opens the fold, folded or not`() = calendar {
        newEvent()
        field("Name").performTextInput("Call with Nec")
        unfold()
        field("Zone").performScrollTo().performTextInput("Mars/Olympus")
        onNodeWithContentDescription("Fold Time zone, reminders, guests").performScrollTo().performClick()
        save()
        waitUntil(timeoutMillis = 5_000) { shows("That zone is not one the calendar knows.") }
        assertTrue(onAllNodes(hasSetTextAction() and hasText("Zone")).fetchSemanticsNodes().isNotEmpty(), "the zone is shown again")
    }

    @Test
    fun `a new event shows Starts and Ends, and no Minutes`() = calendar {
        newEvent()
        assertTrue(onAllNodesWithText("Starts", substring = true).fetchSemanticsNodes().isNotEmpty())
        assertTrue(onAllNodesWithText("Ends", substring = true).fetchSemanticsNodes().isNotEmpty())
        assertTrue(onAllNodesWithText("Minutes").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun `zone and reminders are folded until opened, and the fold says what is set`() = calendar {
        newEvent()
        assertTrue(onAllNodes(hasSetTextAction() and hasText("Zone")).fetchSemanticsNodes().isEmpty(), "folded")
        unfold()
        assertTrue(onAllNodes(hasSetTextAction() and hasText("Zone")).fetchSemanticsNodes().isNotEmpty(), "unfolded")
    }

    @Test
    fun `an all-day event spans the days asked, and carries its tags`() = calendar {
        newEvent()
        field("Name").performTextInput("Festival")
        chip("All day")
        field("Days").performScrollTo().performTextReplacement("3")
        field("Tags, comma separated").performScrollTo().performTextInput("music, summer")
        save()
        waitUntil(timeoutMillis = 5_000) { writes.isNotEmpty() }
        assertTrue(sentMatching("allday") && sentMatching("span_days\\W+3") && sentMatching("music") && sentMatching("summer"), writes.toString())
    }

    // ─── tasks ─────────────────────────────────────────────────────

    private val dayMs = 86_400_000L
    private val todayUtc = java.time.LocalDate.now(java.time.ZoneOffset.UTC).atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli()

    private fun ComposeUiTest.tasks() {
        onNodeWithContentDescription("Tasks").performClick()
        waitUntil(timeoutMillis = 5_000) { shows("Open") }
    }

    @Test
    fun `a task added through the form goes to the ship`() = calendar {
        tasks()
        onNodeWithText("Add task").performClick()
        field("Name").performTextInput("Water the plants")
        save()
        waitUntil(timeoutMillis = 5_000) { writes.any { "Water the plants" in it.second } }
        assertTrue(sentMatching("todo"), writes.toString())
    }

    // A task has no zone, no reminders and no guests: its fold would open
    // to nothing, so the row is not drawn.
    @Test
    fun `a task and a yearly date have no empty fold of zone, reminders and guests`() = calendar {
        newEvent()
        assertTrue(shows("Time zone, reminders, guests"), "a timed event keeps it")
        chip("Task")
        waitUntil(timeoutMillis = 5_000) { !shows("Time zone, reminders, guests") }
        chip("A date each year")
        waitForIdle()
        assertTrue(!shows("Time zone, reminders, guests"), "a yearly date has nothing to fold")
        chip("Task")
        waitForIdle()
        for (one in listOf("Note", "Tags, comma separated", "Place")) assertEquals(1, onAllNodesWithText(one).fetchSemanticsNodes().size, one)
        chip("At a time")
        waitUntil(timeoutMillis = 5_000) { shows("Time zone, reminders, guests") }
    }

    // The inline row is gone, the form is the one way in.
    @Test
    fun `one control makes a new event, on a phone and on a desktop`() {
        for (w in listOf(390, 1280)) calendar(widthDp = w) {
            assertEquals(1, onAllNodesWithContentDescription("New event").fetchSemanticsNodes().size, "at $w dp")
        }
    }

    // The rows and their dates stay within 760dp of each other on a wide window.
    @Test
    fun `at 1000dp the tasks are a centred column of at most 760dp, and at 390dp they fill the window`() {
        for ((w, wide) in listOf(1000 to true, 390 to false)) calendar(widthDp = w, heightDp = 700) {
            tasks()
            waitUntil(timeoutMillis = 5_000) { shows("Buy milk") }
            val px = onNodeWithText("Buy milk").fetchSemanticsNode().layoutInfo.density.density
            val centre = onRoot().fetchSemanticsNode().boundsInRoot.center.x
            val add = onNodeWithText("Add task").fetchSemanticsNode().boundsInRoot
            val row = onNodeWithText("Buy milk").fetchSemanticsNode().boundsInRoot
            val chip = onNodeWithText("Open", substring = true).fetchSemanticsNode().boundsInRoot
            if (wide) {
                assertTrue((add.right - centre) / px <= 380.6f, "the add button ends ${(add.right - centre) / px} dp right of the middle")
                assertTrue((centre - row.left) / px <= 380.6f, "the row starts ${(centre - row.left) / px} dp left of the middle")
                assertTrue((centre - chip.left) / px <= 380.6f, "the filter chips share the column")
            } else {
                assertTrue((add.right - centre) / px > 150f, "on a phone the column is the window")
            }
        }
    }

    @Test
    fun `Tasks has one add control, and it opens the full form with the name focused`() = calendar {
        tasks()
        waitUntil(timeoutMillis = 5_000) { shows("Buy milk") }
        assertEquals(1, onAllNodesWithText("Add task").fetchSemanticsNodes().size)
        assertTrue(onAllNodesWithContentDescription("New task").fetchSemanticsNodes().isEmpty(), "no second add in the header")
        assertTrue(onAllNodesWithContentDescription("Add task").fetchSemanticsNodes().isEmpty())
        onNodeWithText("Add task").performClick()
        waitUntil(timeoutMillis = 5_000) { shows("New task") }
        field("Name").assertIsFocused()
        // A task the ship refuses is said, not lost: the same editor, the same refusal as an event's.
        refuse = true
        field("Name").performTextInput("Water the plants")
        save()
        waitUntil(timeoutMillis = 5_000) { shows("did not take") }
    }

    @Test
    fun `an empty Tasks screen offers an Add task button that opens the task creation flow and saves`() {
        tasksJson = "[]"
        val scope = CoroutineScope(SupervisorJob())
        val repo = CalendarRepo(http, scope, pollIntervalMs = 60 * 60_000L).apply { attach("https://ship.test") }
        runBlocking { repo.refresh(); repo.refreshAll() }
        try {
            runComposeUiTest {
                setContent { TalonTheme(darkTheme = false) { CalendarScreen(repo = repo, twentyFourHour = true, onBack = {}, tasksOnly = true) } }
                waitUntil(timeoutMillis = 5_000) { shows("No tasks yet.") && shows("Add task") }
                // Single unambiguous Add task button in the empty state.
                assertEquals(1, onAllNodesWithText("Add task").fetchSemanticsNodes().size)
                onNodeWithText("Add task").performClick()
                waitUntil(timeoutMillis = 5_000) { shows("New task") }
                // Focused on tasks: no event-kind chips shown.
                assertTrue(!shows("At a time") && !shows("All day"), "task creation flow does not offer event kinds")
                // Validation still guards against blank names.
                save()
                waitUntil(timeoutMillis = 5_000) { shows("A name is needed.") }
                assertTrue(writes.isEmpty())
                field("Name").performTextInput("Pack lunch")
                field("Note").performScrollTo().performTextInput("Sandwich and apple")
                save()
                val body = wrote("Pack lunch")
                assertTrue("\"cat\":\"todo\"" in body && "\"note\":\"Sandwich and apple\"" in body, body)
                waitUntil(timeoutMillis = 5_000) { !shows("New task") }
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a non-empty Tasks screen keeps an Add task button that creates another task`() {
        tasksJson = """[{"id":"t1","cal":"default","cat":"todo","meta":{"name":"Buy milk"}}]"""
        val scope = CoroutineScope(SupervisorJob())
        val repo = CalendarRepo(http, scope, pollIntervalMs = 60 * 60_000L).apply { attach("https://ship.test") }
        runBlocking { repo.refresh(); repo.refreshAll() }
        try {
            runComposeUiTest {
                setContent { TalonTheme(darkTheme = false) { CalendarScreen(repo = repo, twentyFourHour = true, onBack = {}, tasksOnly = true) } }
                waitUntil(timeoutMillis = 5_000) { shows("Buy milk") && shows("Add task") }
                assertEquals(1, onAllNodesWithText("Add task").fetchSemanticsNodes().size)
                onNodeWithText("Add task").performClick()
                waitUntil(timeoutMillis = 5_000) { shows("New task") }
                field("Name").performTextInput("Walk the dog")
                save()
                val body = wrote("Walk the dog")
                assertTrue("\"cat\":\"todo\"" in body, body)
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `when all tasks are done, the Open filter shows Nothing to do and an Add task button`() {
        tasksJson = """[{"id":"t2","cal":"default","cat":"todo","meta":{"name":"Old errand"},"done":true}]"""
        val scope = CoroutineScope(SupervisorJob())
        val repo = CalendarRepo(http, scope, pollIntervalMs = 60 * 60_000L).apply { attach("https://ship.test") }
        runBlocking { repo.refresh(); repo.refreshAll() }
        try {
            runComposeUiTest {
                setContent { TalonTheme(darkTheme = false) { CalendarScreen(repo = repo, twentyFourHour = true, onBack = {}, tasksOnly = true) } }
                waitUntil(timeoutMillis = 5_000) { shows("Nothing to do.") && shows("Add task") }
                assertTrue(!shows("No tasks yet."))
                onNodeWithText("Add task").performClick()
                waitUntil(timeoutMillis = 5_000) { shows("New task") }
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `searching narrows the tasks, and a search that finds nothing says so`() {
        tasksJson = """[{"id":"t1","cal":"default","cat":"todo","meta":{"name":"Buy milk"}},{"id":"t2","cal":"default","cat":"todo","meta":{"name":"Call mum"}}]"""
        calendar {
            tasks()
            waitUntil(timeoutMillis = 5_000) { shows("Call mum") }
            onNodeWithContentDescription("Search tasks").performClick()
            onNode(hasSetTextAction() and hasText("Search tasks")).performTextInput("milk")
            waitUntil(timeoutMillis = 5_000) { !shows("Call mum") }
            assertTrue(shows("Buy milk"))
            onNode(hasSetTextAction() and hasText("milk")).performTextReplacement("zzz")
            waitUntil(timeoutMillis = 5_000) { shows("Nothing matches \"zzz\".") }
        }
    }

    @Test
    fun `the filters count what they hold, late ones are overdue and done ones are kept apart`() {
        tasksJson = """[
            {"id":"t1","cal":"default","cat":"todo","meta":{"name":"File taxes"},"due_ms":${todayUtc - 3 * dayMs}},
            {"id":"t2","cal":"default","cat":"todo","meta":{"name":"Old errand"},"done":true}]"""
        calendar {
            tasks()
            waitUntil(timeoutMillis = 5_000) { shows("File taxes") }
            assertTrue(shows("Overdue 1") && shows("Done 1"), "each chip counts its own")
            assertTrue(!shows("Old errand"), "done is not open")
            onNodeWithText("Done 1").performClick()
            waitUntil(timeoutMillis = 5_000) { shows("Old errand") }
            assertTrue(!shows("File taxes"))
        }
    }

    // ─── sending an event on ───────────────────────────────────────

    private val mailed = java.util.concurrent.CopyOnWriteArrayList<String>()
    @Volatile private var mailRefuses = false
    /** The calendar was left, for another screen. */
    private val left = androidx.compose.runtime.mutableStateOf(false)

    private val mailHttp = HttpClient(MockEngine { req ->
        val path = req.url.encodedPath
        val json = { body: String -> respond(body, HttpStatusCode.OK, headersOf("Content-Type", "application/json")) }
        when {
            path.endsWith("/api/blob") -> json("""{"hash":"0vics"}""")
            path.endsWith("/api/send") && mailRefuses -> respond("""{"error":"outbox full"}""", HttpStatusCode.InternalServerError, headersOf("Content-Type", "application/json"))
            path.endsWith("/api/send") -> { mailed += req.body.toByteArray().decodeToString(); json("{}") }
            else -> json("""{"ok":true,"threads":[]}""")
        }
    })

    /** The calendar with the chats and the mail to send an event on through; [roster] is the group's, or none. */
    private fun sharing(roster: Boolean, block: ComposeUiTest.(io.nisfeb.talon.urbit.FakeShip) -> Unit) {
        val tmp = kotlin.io.path.createTempDirectory(prefix = "talon-cal-share-").toFile()
        val db = androidx.room.Room.databaseBuilder<io.nisfeb.talon.data.AppDatabase>(java.io.File(tmp, "t.db").absolutePath)
            .setDriver(androidx.sqlite.driver.bundled.BundledSQLiteDriver()).fallbackToDestructiveMigration(dropAllTables = true).build()
        val ship = io.nisfeb.talon.urbit.FakeShip("~zod").apply {
            if (roster) scries["groups/v2/groups/~bus/garden"] = """{"meta":{"title":"The Garden","description":"","image":"","cover":""},"admins":[],
                "seats":{"~bus":{"roles":[],"joined":0},"~zod":{"roles":[],"joined":0},"~nec":{"roles":[],"joined":0}},
                "admissions":{"privacy":"private","banned":{"ships":[],"ranks":[]},"invited":{},"pending":{},"requests":{}}}"""
        }
        val chat = io.nisfeb.talon.urbit.TlonChatRepo(db).apply { attachForTest(ship.channel, "~zod") }
        val scope = CoroutineScope(SupervisorJob())
        val events = CoroutineScope(SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
        ship.channel.events().launchIn(events)
        runBlocking {
            db.groups().upsertGroups(listOf(io.nisfeb.talon.data.GroupEntity("~bus/garden", "The Garden", null)))
            db.groups().upsertChannelGroups(listOf(io.nisfeb.talon.data.ChannelGroupEntity("chat/~bus/seeds", "~bus/garden", title = "Seed swap")))
            db.messages().upsert(io.nisfeb.talon.data.MessageEntity("chat/~bus/seeds", "~bus/1", "~bus", 1_000, """[{"inline":["hello"]}]""", "/chat"))
        }
        val repo = CalendarRepo(http, scope, pollIntervalMs = 60 * 60_000L).apply { attach("https://ship.test") }
        val mail = io.nisfeb.talon.mail.MailRepo(mailHttp, scope, pollIntervalMs = 60 * 60_000L).apply { attach("https://ship.test") }
        runBlocking { repo.refresh(); repo.refreshAll() }
        try {
            runComposeUiTest {
                setContent {
                    TalonTheme(darkTheme = false) {
                        if (!left.value) CalendarScreen(repo = repo, twentyFourHour = true, onBack = {}, db = db, chat = chat, mail = mail, ourShip = "~zod")
                    }
                }
                waitUntil(timeoutMillis = 5_000) { shows("Dentist") }
                block(ship)
            }
        } finally {
            runBlocking { chat.stopAndJoinForTest() }
            scope.cancel()
            events.cancel()
            io.nisfeb.talon.urbit.closeAfter(db)
            tmp.deleteRecursively()
        }
    }

    private fun ComposeUiTest.shareWithGroup() {
        open("Dentist")
        onNodeWithText("More").performClick()
        onNodeWithText("Share with a group").performClick()
        waitUntil(timeoutMillis = 5_000) { shows("Seed swap") }
        onAllNodesWithText("Seed swap", substring = true)[0].performClick()
    }

    @Test
    fun `an event shared with a group is posted there, and its members are mailed the invite`() = sharing(roster = true) { ship ->
        shareWithGroup()
        waitUntil(timeoutMillis = 5_000) { shows("and mailed the invite to 2 people.") }
        assertTrue(ship.pokesTo("channels").any { "Dentist" in it.json.toString() })
        val sent = mailed.single()
        assertTrue("~bus" in sent && "~nec" in sent && "~zod" !in sent && "event.ics" in sent, sent)
    }

    @Test
    fun `a group whose members cannot be read is posted to, and says no invites went`() = sharing(roster = false) { ship ->
        shareWithGroup()
        waitUntil(timeoutMillis = 5_000) { shows("The member list could not be read, so no invites were mailed.") }
        assertTrue(ship.pokesTo("channels").any { "Dentist" in it.json.toString() })
        assertTrue(mailed.isEmpty())
    }

    // "The group could not be reached" after the post had gone out had
    // people share it again, and post it twice.
    @Test
    fun `a share whose post went but whose invites did not says which half went`() = sharing(roster = true) { ship ->
        mailRefuses = true
        shareWithGroup()
        waitUntil(timeoutMillis = 5_000) { shows("but the invite could not be mailed") }
        assertTrue(ship.pokesTo("channels").any { "Dentist" in it.json.toString() })
        assertTrue(!shows("The group could not be reached."))
    }

    // A slip of the thumb outside the dialog lost a half-written event.
    @Test
    fun `a dismiss closes the editor only while nothing was written in it`() = calendar {
        onNodeWithContentDescription("New event").performClick()
        waitUntil(timeoutMillis = 5_000) { shows("Repeats") }
        field("Name").performTextInput("Lunch with Bus")
        tapOutside()
        assertTrue(shows("Repeats"), "kept open with something written in it")
        onAllNodesWithText("Cancel")[0].performClick()
        waitForIdle()
        assertTrue(!shows("Repeats"), "Cancel still closes it")

        onNodeWithContentDescription("New event").performClick()
        waitUntil(timeoutMillis = 5_000) { shows("Repeats") }
        tapOutside()
        assertTrue(!shows("Repeats"), "nothing written: it closes")
    }

    private fun ComposeUiTest.tapOutside() {
        onAllNodes(androidx.compose.ui.test.isRoot())[0].performTouchInput { click(androidx.compose.ui.geometry.Offset(2f, 2f)) }
        waitForIdle()
    }

    // "I just got a notification for opti sail leave soon and tapping it
    // just took me to where I left the app": a calendar reminder's tap
    // opens its event.
    @Test
    fun `a tapped reminder opens its occurrence`() = calendar(pushTag = "cal-s1-3-0") {
        // The occurrence's sheet: its Edit button.
        waitUntil(timeoutMillis = 15_000) { onAllNodesWithText("Edit").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(listOf("opened"), opened)
        assertTrue(shows("Standup"))
    }

    @Test
    fun `no reminder, nothing opens`() = calendar {
        waitForIdle()
        assertTrue(onAllNodesWithText("Edit").fetchSemanticsNodes().isEmpty() && opened.isEmpty())
    }

    // ─── days west of UTC ───────────────────────────────────────────

    private fun header(d: java.time.LocalDate) =
        "${listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")[d.dayOfWeek.value - 1]} ${d.dayOfMonth} ${kotlinx.datetime.format.MonthNames.ENGLISH_ABBREVIATED.names[d.monthValue - 1]}"

    // In New York a task due 1 October opened as due 30 September, and
    // saving even a rename wrote 30 September: its row's day, midnight
    // UTC, was read in the calendar's zone.
    @Test
    fun `a task opened from its day keeps that day in a calendar west of UTC, and a rename keeps it too`() {
        calendarZone = "America/New_York"
        val today = java.time.LocalDate.now()
        val dueMs = today.atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli()
        moreRows = """,{"id":"t9","cal":"default","cat":"todo","kind":"todo","all":true,"meta":{"name":"Pay rent"},"l":$dueMs,"r":$dueMs}"""
        calendar {
            open("Pay rent")
            val day = "${today.dayOfMonth} ${kotlinx.datetime.format.MonthNames.ENGLISH_ABBREVIATED.names[today.monthValue - 1]}"
            assertTrue(shows("Due $day"), "due on its own day")
            onNodeWithText("Edit").performClick()
            waitUntil(timeoutMillis = 5_000) { shows("Edit task") }
            assertTrue(shows(io.nisfeb.talon.util.formatDate(kotlinx.datetime.LocalDate(today.year, today.monthValue, today.dayOfMonth))), "the editor opens on it")
            field("Name").performTextReplacement("Pay the rent")
            save()
            val body = wrote("Pay the rent")
            assertTrue("\"due_ms\":$dueMs" in body, body)
        }
    }

    // A tapped reminder for an all-day event opened the day before west of
    // UTC: its start, midnight UTC, was read in the device's zone.
    @Test
    fun `a tapped reminder opens an all-day event on its own day west of UTC`() {
        val was = java.util.TimeZone.getDefault()
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("America/New_York"))
        try {
            val today = java.time.LocalDate.now()
            val l = today.atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli()
            moreRows = """,{"id":"a1","cal":"default","cat":"allday","all":true,"meta":{"name":"Fair"},"l":$l,"r":${l + 86_400_000L}}"""
            // Not Dentist: that is today where the machine is, and from 8 pm
            // in New York UTC is already tomorrow (CI, 2026-10-30 00:26 UTC).
            calendar(pushTag = "cal-a1-0", ready = "Fair") {
                waitUntil(timeoutMillis = 15_000) { onAllNodesWithText("Edit").fetchSemanticsNodes().isNotEmpty() }
                assertTrue(shows("Fair"))
                assertTrue(!shows(header(today.minusDays(1))), "not the day before")
            }
        } finally {
            java.util.TimeZone.setDefault(was)
        }
    }

    // ─── what a tick, a number and a new calendar do ────────────────

    @Test
    fun `a tick while the ship is down says it is not answering, not that it refused`() = calendar {
        onNodeWithContentDescription("Tasks").performClick()
        waitUntil(timeoutMillis = 5_000) { shows("Buy milk") }
        down = true
        onAllNodes(isToggleable())[0].performClick()
        waitUntil(timeoutMillis = 5_000) { shows("isn't answering") }
        assertTrue(!shows("did not take"))
    }

    // A computer has no phone to dial: the number is there to copy, not to tap.
    @Test
    fun `a phone number on desktop is copied, not dialled`() = calendar {
        open("Dentist")
        assertTrue(onAllNodes(hasText("020 7946 0958") and androidx.compose.ui.test.hasClickAction()).fetchSemanticsNodes().isEmpty(), "nothing to tap")
        assertTrue(shows("020 7946 0958"))
        assertTrue(onAllNodesWithContentDescription("Copy the number").fetchSemanticsNodes().size == 1)
    }

    // A calendar named as one already there went out under that one's id.
    @Test
    fun `a new calendar named as one already there gets an id of its own`() = calendar {
        onNodeWithContentDescription("Calendars").performClick()
        waitUntil(timeoutMillis = 5_000) { shows("New calendar") }
        field("Name").performScrollTo().performTextInput("Family")
        onAllNodesWithText("Add").let { it[it.fetchSemanticsNodes().size - 1] }.performScrollTo().performClick()
        val body = wrote("add-calendar")
        assertTrue("\"id\":\"family-2\"" in body && "\"name\":\"Family\"" in body, body)
    }

    /** Opens the fold that holds the zone, reminders and guests. */
    private fun ComposeUiTest.unfold() {
        onNodeWithText("Time zone, reminders, guests").performScrollTo().performClick()
        waitForIdle()
    }

    // The invites were mailed on the screen's own scope: leaving it as the
    // post went out left the group told of an event nobody was invited to.
    @Test
    fun `a share finishes though the calendar is left midway`() = sharing(roster = true) { ship ->
        ship.holdPoke = 700
        shareWithGroup()
        waitUntil(timeoutMillis = 5_000) { ship.scried.any { "garden" in it } }
        left.value = true
        waitForIdle()
        waitUntil(timeoutMillis = 8_000) { mailed.isNotEmpty() }
        assertTrue(ship.pokesTo("channels").any { "Dentist" in it.json.toString() })
    }

    // The details' Delete asks; the editor's, beside Save, took the whole series at one tap.
    @Test
    fun `the editor's Delete asks too, and Keep keeps the event and the edit`() = calendar {
        open("Standup")
        onNodeWithText("Edit").performClick()
        waitUntil(timeoutMillis = 5_000) { shows("Edit event") }
        onNodeWithText("Delete series").performClick()
        waitUntil(timeoutMillis = 5_000) { shows("Delete the series?") }
        assertTrue(writes.isEmpty())
        onNodeWithText("Keep").performClick()
        waitForIdle()
        assertTrue(!shows("Delete the series?") && shows("Edit event") && writes.isEmpty())
        onNodeWithText("Delete series").performClick()
        waitUntil(timeoutMillis = 5_000) { shows("Delete the series?") }
        onNodeWithText("Delete").performClick()
        assertTrue("del-event" in wrote("del-event"))
    }

    // The field would not go empty: "1" cleared stayed "1", and "3" made it 13 or 31.
    @Test
    fun `Days can be cleared and typed again, and is asked for while it is empty`() = calendar {
        newEvent()
        field("Name").performTextInput("Festival")
        chip("All day")
        field("Days").performScrollTo().performTextReplacement("")
        waitForIdle()
        assertEquals("", field("Days").fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.EditableText].text)
        save()
        waitUntil(timeoutMillis = 5_000) { shows("Days is a number, 1 or more.") }
        assertTrue(writes.isEmpty())
        field("Days").performScrollTo().performTextInput("3")
        save()
        waitUntil(timeoutMillis = 5_000) { writes.isNotEmpty() }
        assertTrue(sentMatching("span_days\\W+3\\b"), writes.toString())
    }

    // An event in a zone the list lacks, or any at all where the list did
    // not load, could not be saved, whatever was changed in it.
    @Test
    fun `an event keeps a zone the list does not name`() {
        for (zones in listOf("""["UTC"]""", "[]")) {
            zonesJson = zones
            writes.clear()
            calendar {
                onAllNodesWithText("Fencing lesson", substring = true)[0].performScrollTo().performClick()
                waitUntil(timeoutMillis = 5_000) { shows("Close") }
                onNodeWithText("Edit").performClick()
                waitUntil(timeoutMillis = 5_000) { shows("This change applies to") }
                field("Name").performTextReplacement("Sabre lesson")
                save()
                val body = wrote("Sabre lesson")
                assertTrue("America/New_York" in body, body)
            }
        }
    }

    // With no list to check against, any word at all was sent as the zone.
    @Test
    fun `a zone that is none is refused though the list did not load`() {
        zonesJson = "[]"
        calendar {
            onAllNodesWithText("Fencing lesson", substring = true)[0].performScrollTo().performClick()
            waitUntil(timeoutMillis = 5_000) { shows("Close") }
            onNodeWithText("Edit").performClick()
            waitUntil(timeoutMillis = 5_000) { shows("This change applies to") }
            field("Zone").performScrollTo().performTextReplacement("Nowhere/Atall")
            save()
            waitForIdle()
            assertTrue(shows("That zone is not one the calendar knows."))
            assertTrue(writes.none { "Nowhere" in it.toString() }, writes.toString())
            field("Zone").performScrollTo().performTextReplacement("Europe/Paris")
            save()
            wrote("Europe/Paris")
        }
    }

    // At the largest text size today's circle held "2" of "24".
    @Test
    fun `today's number fits its circle at the largest text size`() {
        fun number(scale: Float): Pair<Float, Float> {
            var circle = 0f; var text = 0f
            calendar(widthDp = 400, heightDp = 800, fontScale = scale) {
                val day = java.time.LocalDate.now().dayOfMonth.toString()
                circle = onNodeWithTag("month-today", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.width
                val node = onNode(hasText(day) and androidx.compose.ui.test.hasParent(androidx.compose.ui.test.hasTestTag("month-today")), useUnmergedTree = true).fetchSemanticsNode()
                val layouts = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
                node.config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult].action!!(layouts)
                text = layouts.single().getLineRight(0)
                assertEquals(1, layouts.single().lineCount)
            }
            return circle to text
        }
        assertEquals(22f, number(1f).first, "unchanged at the normal size")
        val (circle, text) = number(2f)
        assertTrue(text <= circle, "$text wide in a circle of $circle")
    }

    @Test
    fun `an event that ends at midnight says when it ends`() {
        val zone = kotlinx.datetime.TimeZone.of("America/New_York")
        fun at(day: Int, h: Int, m: Int = 0) =
            kotlinx.datetime.LocalDateTime(2026, 11, day, h, m).toInstant(zone).toEpochMilliseconds()
        fun label(l: Long, r: Long) = io.nisfeb.talon.ui.screens.spanLabel(
            io.nisfeb.talon.calendar.CalendarRow(id = "e", l = l, r = r), kotlinx.datetime.LocalDate(2026, 11, 3), zone, true,
        )
        assertEquals("22:00–00:00", label(at(3, 22), at(4, 0)))
        assertEquals("from 22:00", label(at(3, 22), at(4, 0, 30)))
        assertEquals("from 22:00", label(at(3, 22), at(5, 0)), "a midnight a day later is not tonight's")
        assertEquals("All day", label(at(3, 0), at(4, 0)), "midnight to midnight said 00:00–00:00")
    }
}
