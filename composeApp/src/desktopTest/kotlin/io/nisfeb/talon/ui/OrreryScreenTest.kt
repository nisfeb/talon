package io.nisfeb.talon.ui

import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.v2.runComposeUiTest
import io.nisfeb.talon.ui.screens.OrreryScreen
import io.nisfeb.talon.ui.theme.TalonTheme
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The Orrery section over a fake of the ship's orrery: its three tabs, a
 * thing opened from Coming up or Browse with Directions first, and a leave
 * alert landing straight on the thing it is about.
 */
@OptIn(ExperimentalTestApi::class)
class OrreryScreenTest {
    private val opened: MutableList<String> = java.util.concurrent.CopyOnWriteArrayList()
    private val did: MutableList<String> = java.util.concurrent.CopyOnWriteArrayList()
    /** The section on screen; false is the owner leaving it. */
    private val here = mutableStateOf(true)
    private val hour = 3_600_000L
    private val soon = System.currentTimeMillis() + 2 * hour
    private fun iso(ms: Long) = kotlin.time.Instant.fromEpochMilliseconds(ms).toString()

    private val state: JsonObject = Json.parseToJsonElement(
        """{"me":"person/me","bodies":[
        {"id":"activity/fencing-lesson","kind":"activity","name":"Fencing lesson","attrs":{
            "next":{"value":"${iso(soon)}"},"location":{"value":"Fencing Club, 1 Main St"},"schedule":{"value":"weekly"},
            "participants":[{"value":{"ref":"person/me"}},{"value":{"ref":"person/kid"}}]}},
        {"id":"situation/visit","kind":"situation","name":"Grandparents visit","attrs":{"starts":{"value":"${iso(soon + 24 * hour)}"}}},
        {"id":"person/kid","kind":"person","name":"Kid","aliases":["the boy"],"attrs":{"school":{"value":"Elm Street"}}},
        {"id":"person/me","kind":"person","name":"Me","attrs":{}}
        ]}""",
    ).jsonObject
    private val plan: JsonObject = Json.parseToJsonElement(
        """{"next":{"key":"activity/fencing-lesson@$soon","leave_by":"${iso(soon - hour / 2)}","minutes":23}}""",
    ).jsonObject

    private fun orrery(
        openItem: String? = null,
        view: io.nisfeb.talon.orrery.OrreryView? = io.nisfeb.talon.orrery.OrreryView(state, plan, System.currentTimeMillis()),
        problem: Throwable? = null,
        turnOn: (suspend () -> Result<Unit>)? = null,
        setUpAgain: (suspend () -> Result<Unit>)? = null,
        loadPrep: (suspend (String) -> Result<io.nisfeb.talon.orrery.PrepDossier?>)? = null,
        onSearch: (suspend (String, String?, String?) -> Result<io.nisfeb.talon.orrery.OrreryQueryResult>)? = null,
        openActions: List<io.nisfeb.talon.orrery.OrreryAction> = emptyList(),
        onOpenAction: ((io.nisfeb.talon.orrery.OrreryAction) -> Unit)? = null,
        pause: io.nisfeb.talon.orrery.PauseState? = null,
        onPause: (suspend (Int) -> Result<io.nisfeb.talon.orrery.PauseState>)? = null,
        onResume: (suspend () -> Result<io.nisfeb.talon.orrery.PauseState>)? = null,
        actionsTab: @androidx.compose.runtime.Composable () -> Unit = { Text("The actions list") },
        locationSharing: LocationSharing? = null,
        block: ComposeUiTest.() -> Unit,
    ) = runComposeUiTest {
        val item = mutableStateOf(openItem)
        val uris = object : UriHandler { override fun openUri(uri: String) { opened += uri } }
        setContent {
            TalonTheme(darkTheme = false) {
                CompositionLocalProvider(LocalUriHandler provides uris) {
                    if (here.value) OrreryScreen(
                        onBack = { did += "back" },
                        view = view,
                        refreshing = false,
                        problem = problem,
                        onOpen = { force -> did += if (force) "refresh" else "open" },
                        onRefreshActions = { did += "actions" },
                        onLeave = { did += "left" },
                        openItem = item.value,
                        onOpenedItem = { did += "opened"; item.value = null },
                        turnOn = turnOn,
                        setUpAgain = setUpAgain,
                        loadPrep = loadPrep,
                        onSearch = onSearch,
                        openActions = openActions,
                        onOpenAction = onOpenAction,
                        pause = pause,
                        onPause = onPause,
                        onResume = onResume,
                        actionsTab = actionsTab,
                        locationSharing = locationSharing,
                    )
                }
            }
        }
        block()
    }

    /** The phone's Send where I am, as a phone has it: off until turned on. */
    private class FakeSending : LocationSharing {
        override val on = kotlinx.coroutines.flow.MutableStateFlow(false)
        override fun allowed() = true
        override val names = true
        var starts = 0
        override suspend fun start(): Boolean { starts++; on.value = true; return true }
        override fun stop() { on.value = false }
    }

    @Test
    fun `the Orrery tab turns Send where I am on and off`() {
        val sending = FakeSending()
        orrery(locationSharing = sending) {
            waitUntil(timeoutMillis = 5_000) { shows("Send where I am") }
            onNodeWithText("Send where I am").performClick()
            waitUntil(timeoutMillis = 5_000) { sending.on.value }
            assertEquals(1, sending.starts)
            onNodeWithText("Send where I am").performClick()
            waitUntil(timeoutMillis = 5_000) { !sending.on.value }
        }
    }

    @Test
    fun `where orrery is not on for this device, the Orrery tab offers no Send where I am`() =
        orrery(view = null, turnOn = { Result.success(Unit) }, locationSharing = FakeSending()) {
            waitForIdle()
            assertTrue(!shows("Send where I am"))
        }

    private fun ComposeUiTest.shows(text: String) = onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun `it opens on Actions, and Coming up lists what is ahead with when to leave`() = orrery {
        assertTrue(shows("The actions list"))
        onNodeWithText("Coming up").performClick()
        waitUntil(timeoutMillis = 5_000) { shows("Fencing lesson") }
        assertTrue(shows("Grandparents visit"))
        assertTrue(shows("Leave by") && shows("23 min with traffic"), "the ship's plan on the lesson it is for")
        assertTrue(shows("Fencing Club"))
    }

    @Test
    fun `a thing opened has Directions first, to its place in a maps app`() = orrery {
        onNodeWithText("Coming up").performClick()
        waitUntil(timeoutMillis = 5_000) { shows("Fencing lesson") }
        onNodeWithText("Fencing lesson").performClick()
        waitUntil(timeoutMillis = 5_000) { shows("Directions") }
        val top = { text: String -> onAllNodesWithText(text, substring = true).fetchSemanticsNodes().first().boundsInRoot.top }
        assertTrue(top("Directions") < top("Fencing lesson"), "Directions above everything else")
        onNodeWithText("Directions").performClick()
        assertEquals(listOf(mapsSearchUri("Fencing Club, 1 Main St")), opened.toList())
        assertTrue(shows("You") && shows("Kid"), "who, by name, the owner as You")
        assertTrue(shows("Leave by"))
    }

    @Test
    fun `a leave alert lands on its thing, and back goes to the list, then leaves`() = orrery(openItem = "activity/fencing-lesson") {
        waitUntil(timeoutMillis = 5_000) { shows("Directions") }
        assertTrue("opened" in did && "open" in did, "it asks the ship again behind what it shows: $did")
        // A person from it opens in turn, and back retraces.
        onNodeWithText("Kid").performClick()
        waitUntil(timeoutMillis = 5_000) { shows("Elm Street") }
        onNodeWithContentDescription("Back").performClick()
        waitUntil(timeoutMillis = 5_000) { shows("Directions") }
        onNodeWithContentDescription("Back").performClick()
        waitUntil(timeoutMillis = 5_000) { shows("Grandparents visit") }
        assertTrue(shows("Coming up"))
        onNodeWithContentDescription("Back").performClick()
        assertEquals(listOf("opened", "back"), did.filter { it == "opened" || it == "back" })
    }

    // The Actions tab's body comes and goes with the tabs. Its own read
    // and its leaving ran each time: a read per tab switch, and what
    // Orrery said to the last Tell counted seen at the first tap away.
    @Test
    fun `the actions are read on entering and seen on leaving, not at each tab`() = orrery(actionsTab = {
        io.nisfeb.talon.ui.screens.OrreryActionsScreen(
            actions = emptyList(), onBack = {}, onOpen = {}, header = false,
            onShown = { did += "tab read" }, onLeave = { did += "tab left" },
        )
    }) {
        waitUntil(timeoutMillis = 5_000) { "actions" in did }
        for (t in listOf("Coming up", "Actions", "Browse", "Actions")) {
            onNodeWithText(t).performClick()
            waitForIdle()
        }
        assertEquals(1, did.count { it == "actions" }, "$did")
        assertTrue(did.none { it == "left" || it.startsWith("tab") }, "a tab switch neither reads nor leaves: $did")
        here.value = false
        waitForIdle()
        assertEquals(1, did.count { it == "left" }, "$did")
    }

    @Test
    fun `browse finds a thing by an alias`() = orrery {
        onNodeWithText("Browse").performClick()
        waitUntil(timeoutMillis = 5_000) { shows("People") }
        assertTrue(shows("Activities") && shows("Situations"))
        onNode(hasSetTextAction()).performTextInput("boy")
        waitUntil(timeoutMillis = 5_000) { !shows("Fencing lesson") }
        onNodeWithText("Kid").performClick()
        waitUntil(timeoutMillis = 5_000) { shows("Elm Street") }
        assertTrue(!shows("Directions"), "nowhere to go, no Directions")
    }

    private val down = io.nisfeb.talon.orrery.OrreryError.Unreachable(io.nisfeb.talon.orrery.ProxyAnswered(502))

    @Test
    fun `a ship that never answered says so, and the Actions tab still works`() = orrery(view = null, problem = down) {
        onNodeWithText("Coming up").performClick()
        waitUntil(timeoutMillis = 5_000) { shows("Your node did not answer.") }
        onNodeWithText("Actions").performClick()
        assertTrue(shows("The actions list"))
    }

    // "is this pane going to be ass slow with no caching or incremental loading"
    @Test
    fun `what was kept shows at once while the ship does not answer, and says how old it is`() =
        orrery(view = io.nisfeb.talon.orrery.OrreryView(state, plan, System.currentTimeMillis() - 3 * hour), problem = down) {
            onNodeWithText("Coming up").performClick()
            assertTrue(shows("Fencing lesson"), "the kept answer, not Looking…")
            assertTrue(shows("Your node did not answer; this is as of"))
            onNodeWithContentDescription("More").performClick()
            onNodeWithText("Refresh").performClick()
            assertTrue("refresh" in did)
        }

    // "getting 'Orrery could not be read: This install has no orrery key
    // yet' when it absolutely does": the ship held a key for this desktop,
    // and the desktop had lost its copy weeks before.
    @Test
    fun `not set up on this device, it says so and offers to try again`() =
        orrery(view = null, problem = IllegalStateException("This install has no orrery key yet."), turnOn = { did += "turned on"; Result.success(Unit) }) {
            onNodeWithText("Coming up").performClick()
            waitUntil(timeoutMillis = 5_000) { shows("isn't set up on this device yet") }
            assertTrue(!shows("could not be read"), "not a failure to read")
            onNodeWithText("Set up this device").performClick()
            waitUntil(timeoutMillis = 5_000) { "refresh" in did }
            assertTrue("turned on" in did, did.toString())
        }

    @Test
    fun `setting up that fails says why`() =
        orrery(view = null, turnOn = { Result.failure(IllegalStateException("Orrery is not on this ship.")) }) {
            onNodeWithText("Coming up").performClick()
            onNodeWithText("Set up this device").performClick()
            waitUntil(timeoutMillis = 5_000) { shows("Orrery is not on this ship.") && shows("Details") }
            assertTrue("refresh" !in did)
        }

    @Test
    fun `on for this device, a read that failed still says so`() = orrery(view = null, problem = down) {
        onNodeWithText("Coming up").performClick()
        waitUntil(timeoutMillis = 5_000) { shows("Your node did not answer.") }
        assertTrue(!shows("Try again"))
    }

    // Every failure read "The ship did not answer": a revoked key and an
    // uninstalled Orrery showed old data under that line.
    @Test
    fun `a key the ship refused is said, with a new one offered`() =
        orrery(
            view = io.nisfeb.talon.orrery.OrreryView(state, plan, System.currentTimeMillis() - hour),
            problem = io.nisfeb.talon.orrery.OrreryError.Refused(403, "forbidden"),
            setUpAgain = { did += "set up"; Result.success(Unit) },
        ) {
            onNodeWithText("Coming up").performClick()
            assertTrue(shows("Orrery no longer takes this device's key; this is as of"))
            assertTrue(!shows("did not answer"))
            onNodeWithText("Set up this device again").performClick()
            waitUntil(timeoutMillis = 5_000) { "refresh" in did }
            assertTrue("set up" in did, did.toString())
        }

    @Test
    fun `orrery gone from the ship is said, and a narrower refusal offers no new key`() {
        orrery(
            view = io.nisfeb.talon.orrery.OrreryView(state, plan, System.currentTimeMillis() - hour),
            problem = io.nisfeb.talon.orrery.OrreryError.Refused(404, "not found"),
            setUpAgain = { Result.success(Unit) },
        ) {
            onNodeWithText("Coming up").performClick()
            assertTrue(shows("Orrery is not on your node now; this is as of"))
            assertTrue(!shows("Set up this device again"))
        }
        orrery(view = null, problem = io.nisfeb.talon.orrery.OrreryError.Refused(403, "outside this key's scope"), setUpAgain = { Result.success(Unit) }) {
            onNodeWithText("Coming up").performClick()
            waitUntil(timeoutMillis = 5_000) { shows("Orrery could not be read: outside this key's scope.") }
            assertTrue(!shows("Set up this device again"), "a new key would not mend a scope")
        }
    }

    @Test
    fun `upcoming situation loads prep dossier with participants, owe_them, waiting_on_them, and waiting action badge`() {
        val prepAsked = java.util.concurrent.CopyOnWriteArrayList<String>()
        val chainedAction = io.nisfeb.talon.orrery.OrreryAction(
            id = "a2", kind = "task", title = "Send thank-you note",
            payload = Json.parseToJsonElement("""{"depends_on":"a1"}""").jsonObject,
            about = listOf("situation/visit"), due = null, status = "waiting", by = "template",
        )
        val dossier = io.nisfeb.talon.orrery.PrepDossier(
            id = "situation/visit",
            name = "Grandparents visit",
            participants = listOf(io.nisfeb.talon.orrery.PrepParticipant("person/kid", "Kid", "person", relationship = "son", status = "excited")),
            oweThem = listOf(io.nisfeb.talon.orrery.CompactAction(null, "needs", "Pick up spare keys")),
            waitingOnThem = listOf(io.nisfeb.talon.orrery.PrepWaiting("situation/visit", "flight number", null, "2026-12-10T12:00:00Z")),
            openActions = listOf(io.nisfeb.talon.orrery.CompactAction("a2", "task", "Send thank-you note", "waiting", null)),
        )
        orrery(
            loadPrep = { id -> prepAsked += id; Result.success(dossier) },
            openActions = listOf(chainedAction),
            onOpenAction = { did += "action:${it.id}" },
        ) {
            onNodeWithText("Coming up").performClick()
            waitUntil(timeoutMillis = 5_000) { shows("Grandparents visit") }
            // Activity should not trigger prep.
            onNodeWithText("Fencing lesson").performClick()
            waitUntil(timeoutMillis = 5_000) { shows("Directions") }
            assertEquals(emptyList(), prepAsked.toList())
            onNodeWithContentDescription("Back").performClick()
            waitUntil(timeoutMillis = 5_000) { shows("Grandparents visit") }
            // Upcoming situation triggers prep.
            onNodeWithText("Grandparents visit").performClick()
            waitUntil(timeoutMillis = 5_000) { shows("Prep dossier") }
            assertEquals(listOf("situation/visit"), prepAsked.toList())
            assertTrue(shows("son · excited"))
            assertTrue(shows("Pick up spare keys"))
            assertTrue(shows("flight number"))
            assertTrue(shows("Waiting on a1"))
            assertTrue(!shows("Approve"), "never offer Approve on a waiting action")
            onNodeWithText("Send thank-you note").performClick()
            assertTrue("action:a2" in did)
        }
    }

    @Test
    fun `server-side browse search queries ship with kind filter and falls back on error`() {
        val queries = java.util.concurrent.CopyOnWriteArrayList<Triple<String, String?, String?>>()
        val waitingAct = io.nisfeb.talon.orrery.OrreryAction(
            id = "a9", kind = "task", title = "Order spare foil",
            payload = Json.parseToJsonElement("""{"depends_on":"a8"}""").jsonObject,
            about = listOf("activity/fencing-lesson"), due = null, status = "waiting", by = "template",
        )
        val serverHit = io.nisfeb.talon.orrery.OrreryQueryResult(
            query = "foil",
            totalBodies = 1,
            totalActions = 1,
            bodies = listOf(
                io.nisfeb.talon.orrery.OrreryQueryBody(
                    item = io.nisfeb.talon.orrery.OrreryItem("thing/foil", "thing", "Practice foil", emptyList(), emptyMap()),
                    matchIn = listOf("name", "notes"),
                ),
            ),
            actions = listOf(waitingAct),
        )
        orrery(
            onSearch = { q, kind, sphere ->
                queries += Triple(q, kind, sphere)
                if (q == "boom") Result.failure(down) else Result.success(serverHit)
            },
            onOpenAction = { did += "action:${it.id}" },
        ) {
            onNodeWithText("Browse").performClick()
            waitUntil(timeoutMillis = 5_000) { shows("People") }
            onNode(hasSetTextAction()).performTextInput("foil")
            waitUntil(timeoutMillis = 5_000) { shows("Practice foil") }
            assertTrue(shows("matched in notes"))
            assertTrue(shows("Order spare foil") && shows("Waiting on a8"))
            onNodeWithText("Order spare foil").performClick()
            assertTrue("action:a9" in did)
            // Kind chip filters query.
            onNodeWithText("Things").performClick()
            waitUntil(timeoutMillis = 5_000) { queries.any { it.second == "thing" } }
            // Failure shows notice and falls back gracefully.
            onNodeWithText("All").performClick()
            waitForIdle()
            onNode(hasSetTextAction()).performTextReplacement("boom")
            waitUntil(timeoutMillis = 5_000) { shows("showing saved items") }
        }
    }

    @Test
    fun `quick pause menu pauses for 2h and paused banner offers resume`() {
        val pausedUntil = iso(System.currentTimeMillis() + 2 * hour)
        val paused = mutableStateOf<io.nisfeb.talon.orrery.PauseState?>(io.nisfeb.talon.orrery.PauseState(false, null))
        runComposeUiTest {
            setContent {
                TalonTheme(darkTheme = false) {
                    OrreryScreen(
                        onBack = {},
                        view = io.nisfeb.talon.orrery.OrreryView(state, plan, System.currentTimeMillis()),
                        refreshing = false,
                        problem = null,
                        onOpen = {},
                        onRefreshActions = {},
                        pause = paused.value,
                        onPause = { h ->
                            did += "pause:$h"
                            val next = io.nisfeb.talon.orrery.PauseState(false, pausedUntil)
                            paused.value = next
                            Result.success(next)
                        },
                        onResume = {
                            did += "resume"
                            val next = io.nisfeb.talon.orrery.PauseState(false, null)
                            paused.value = next
                            Result.success(next)
                        },
                    ) { Text("The actions list") }
                }
            }
            onNodeWithContentDescription("More").performClick()
            onNodeWithText("Pause for 2 hours").performClick()
            waitUntil(timeoutMillis = 5_000) { shows("Paused until") }
            assertTrue("pause:2" in did)
            onNodeWithText("Resume").performClick()
            waitUntil(timeoutMillis = 5_000) { !shows("Paused until") }
            onNodeWithContentDescription("More").performClick()
            assertTrue(shows("Pause for 2 hours"), "Pause is offered again once resumed")
            assertTrue("resume" in did)
        }
    }

    @Test
    fun `Pause and Refresh are in the menu, not the header`() = orrery(onPause = { Result.success(io.nisfeb.talon.orrery.PauseState(false, null)) }) {
        assertTrue(onAllNodesWithText("Pause").fetchSemanticsNodes().isEmpty() && onAllNodesWithContentDescription("Refresh").fetchSemanticsNodes().isEmpty())
        onNodeWithContentDescription("More").performClick()
        assertTrue(shows("Refresh") && shows("Pause for 2 hours") && shows("Pause for 8 hours"))
    }

    @Test
    fun `Refresh in the menu asks again, once`() = orrery {
        val before = did.count { it == "actions" }
        onNodeWithContentDescription("More").performClick()
        onNodeWithText("Refresh").performClick()
        waitUntil(timeoutMillis = 5_000) { did.count { it == "actions" } == before + 1 }
        assertEquals(1, did.count { it == "refresh" })
        assertEquals(before + 1, did.count { it == "actions" })
    }

    @Test
    fun `while paused the menu has no Pause and the banner has Resume`() =
        orrery(pause = io.nisfeb.talon.orrery.PauseState(false, iso(System.currentTimeMillis() + 2 * hour)), onPause = { Result.failure(IllegalStateException("no")) }, onResume = { Result.failure(IllegalStateException("no")) }) {
            assertTrue(shows("Paused until") && shows("Resume"))
            onNodeWithContentDescription("More").performClick()
            assertTrue(shows("Refresh") && !shows("Pause for"))
        }

    @Test
    fun `a pause the ship refuses is an error card, and Try again repeats it`() {
        val tried = java.util.concurrent.CopyOnWriteArrayList<Int>()
        orrery(onPause = { h -> tried += h; Result.failure(io.nisfeb.talon.orrery.OrreryError.Refused(409, "pause refused")) }) {
            onNodeWithContentDescription("More").performClick()
            onNodeWithText("Pause for 8 hours").performClick()
            waitUntil(timeoutMillis = 5_000) { shows("pause refused") }
            assertTrue(shows("Details"), "the raw text is behind Details")
            onNodeWithText("Try again").performClick()
            waitUntil(timeoutMillis = 5_000) { tried.size == 2 }
            assertEquals(listOf(8, 8), tried.toList())
        }
    }

    @Test
    fun `blank browse kind chip filters locally, truncation counts show, and cancelled mid-flight search shows no error`() {
        val queries = java.util.concurrent.CopyOnWriteArrayList<Triple<String, String?, String?>>()
        val holdFirst = kotlinx.coroutines.CompletableDeferred<Unit>()
        val firstStarted = kotlinx.coroutines.CompletableDeferred<Unit>()
        val truncatedHit = io.nisfeb.talon.orrery.OrreryQueryResult(
            query = "fast",
            totalBodies = 75,
            totalActions = 60,
            bodies = listOf(
                io.nisfeb.talon.orrery.OrreryQueryBody(
                    item = io.nisfeb.talon.orrery.OrreryItem("thing/fast", "thing", "Fast item", emptyList(), emptyMap()),
                    matchIn = listOf("name"),
                ),
            ),
            actions = listOf(
                io.nisfeb.talon.orrery.OrreryAction("a1", "task", "Fast task", JsonObject(emptyMap()), emptyList(), null, "proposed", "analyst"),
            ),
        )
        orrery(
            onSearch = { q, kind, sphere ->
                queries += Triple(q, kind, sphere)
                if (q == "slow") {
                    firstStarted.complete(Unit)
                    holdFirst.await()
                }
                Result.success(truncatedHit)
            },
        ) {
            onNodeWithText("Browse").performClick()
            waitUntil(timeoutMillis = 5_000) { shows("People") }
            // Tapping a kind chip with blank query filters locally without hitting /api/query.
            onNodeWithText("People").performClick()
            waitForIdle()
            assertTrue(shows("Kid") && !shows("Fencing lesson"))
            assertEquals(emptyList(), queries.toList(), "blank query + chip stays local")
            onNodeWithText("All").performClick()
            // Typing a second query while the first hangs cancels the first without showing an error.
            onNode(hasSetTextAction()).performTextInput("slow")
            waitUntil(timeoutMillis = 5_000) { firstStarted.isCompleted }
            onNode(hasSetTextAction()).performTextReplacement("fast")
            waitUntil(timeoutMillis = 5_000) { shows("Fast item") }
            assertTrue(!shows("showing saved items"), "cancelled search must not flash error")
            assertTrue(shows("Showing 1 of 75 items"), "truncated body count shown")
            assertTrue(shows("Actions (1 of 60)"), "truncated action count shown")
        }
    }

    @Test
    fun `refresh reloads a failed prep dossier`() {
        val attempts = java.util.concurrent.atomic.AtomicInteger(0)
        val dossier = io.nisfeb.talon.orrery.PrepDossier(
            id = "situation/visit",
            name = "Grandparents visit",
            oweThem = listOf(io.nisfeb.talon.orrery.CompactAction(null, "needs", "Pick up keys")),
        )
        orrery(
            loadPrep = {
                if (attempts.incrementAndGet() == 1) Result.failure(down) else Result.success(dossier)
            },
        ) {
            onNodeWithText("Coming up").performClick()
            waitUntil(timeoutMillis = 5_000) { shows("Grandparents visit") }
            onNodeWithText("Grandparents visit").performClick()
            waitUntil(timeoutMillis = 5_000) { shows("Prep dossier unavailable") }
            onNodeWithContentDescription("More").performClick()
            onNodeWithText("Refresh").performClick()
            waitUntil(timeoutMillis = 5_000) { shows("Pick up keys") }
            assertTrue(!shows("Prep dossier unavailable"))
        }
    }
}
