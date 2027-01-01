package io.nisfeb.talon.ui

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.nisfeb.talon.data.AppDatabase
import io.nisfeb.talon.data.ChannelGroupEntity
import io.nisfeb.talon.data.GroupEntity
import io.nisfeb.talon.data.MessageEntity
import io.nisfeb.talon.data.OrreryNoticedEntity
import io.nisfeb.talon.data.UnreadEntity
import io.nisfeb.talon.ui.screens.DmListScreen
import io.nisfeb.talon.ui.theme.TalonTheme
import io.nisfeb.talon.update.NoopUpdateInstallerHook
import io.nisfeb.talon.update.StaticUpdateRuntime
import io.nisfeb.talon.update.UpdateState
import io.nisfeb.talon.urbit.FakeShip
import io.nisfeb.talon.urbit.TlonChatRepo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.assertTrue
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.jsonObject
import io.nisfeb.talon.data.DmInviteEntity
import io.nisfeb.talon.data.FolderEntity
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.swipe
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/**
 * The home list, from what is stored: conversations with their last
 * words and unread counts, groups under their own tab, and a tap that
 * opens the right conversation.
 */
@OptIn(ExperimentalTestApi::class)
class HomeListTest {
    private val opened = mutableListOf<String>()
    private lateinit var db: AppDatabase
    private lateinit var repo: TlonChatRepo

    /** Where the list sent the user: each menu destination by name. */
    private val did: MutableList<String> = java.util.concurrent.CopyOnWriteArrayList()

    /** [shown] false takes the list off screen, as opening a chat does on a phone. */
    private fun home(
        seed: suspend AppDatabase.() -> Unit,
        synced: Boolean = false,
        shown: androidx.compose.runtime.State<Boolean> = androidx.compose.runtime.mutableStateOf(true),
        /** Groups by their latest activity, as a phone set to Recent has them; else the saved order. */
        recent: Boolean = false,
        drafts: InMemoryDraftStore = InMemoryDraftStore(),
        /** The shell's settings, as [io.nisfeb.talon.ui.LocalUiSettings] hands them on. */
        ui: io.nisfeb.talon.ui.UiSettings = io.nisfeb.talon.ui.InMemoryUiSettings(),
        /** The shells' own lists for these tabs; null hides the tab. */
        threadsTab: (@androidx.compose.runtime.Composable () -> Unit)? = null,
        partyLinesTab: (@androidx.compose.runtime.Composable () -> Unit)? = null,
        allShips: List<String> = listOf("~zod"),
        shipNicknames: Map<String, String> = emptyMap(),
        paneWidth: Dp? = null,
        threadsUnread: Int = 0,
        railShown: Boolean = false,
        block: ComposeUiTest.(FakeShip) -> Unit,
    ) {
        val tmp = createTempDirectory(prefix = "talon-home-").toFile()
        val db = Room.databaseBuilder<AppDatabase>(File(tmp, "t.db").absolutePath)
            .setDriver(BundledSQLiteDriver()).fallbackToDestructiveMigration(dropAllTables = true).build()
        this.db = db
        val ship = FakeShip("~zod")
        val sync = if (synced) io.nisfeb.talon.urbit.SettingsSyncImpl(db = db, aiSettings = io.nisfeb.talon.urbit.FakeAiSettings()).apply { attach(ship.channel) } else null
        val repo = TlonChatRepo(db, settingsSync = sync).apply { attachForTest(ship.channel, "~zod") }
        this.repo = repo
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        ship.channel.events().launchIn(scope)
        runBlocking { db.seed() }
        // The list keeps its tab and folder per ship for the whole process;
        // start each test from a fresh one.
        io.nisfeb.talon.ui.screens.forgetHomeListSnapshot("~zod")
        try {
            runComposeUiTest {
                setContent {
                    androidx.compose.runtime.CompositionLocalProvider(
                        io.nisfeb.talon.ui.LocalUiSettings provides ui,
                        io.nisfeb.talon.ui.LocalRailShown provides railShown,
                    ) {
                    TalonTheme(darkTheme = false) {
                        if (shown.value) DmListScreen(
                            db = db, repo = repo, drafts = drafts,
                            updateState = UpdateState(scope, StaticUpdateRuntime(), NoopUpdateInstallerHook()),
                            onOpenConversation = { opened += it }, onOpenSearch = { did += "Search" }, onNewMessage = { did += "New message" },
                            onOpenSelfProfile = { did += "My profile" },
                            onOpenStatusFeed = { did += "Statuses" }, onOpenBookmarks = { did += "Bookmarks" },
                            onOpenActivity = { did += "Activity" }, onOpenSettings = { did += "Settings" },
                            onOpenMail = { did += "Mail" }, onOpenCalendar = { did += "Calendar" },
                            onOpenContacts = { did += "Contacts" },
                            onOpenAdministration = { did += "Moderation" }, onOpenInvites = { did += "Invites" },
                            onOpenHome = { did += "Home" },
                            activeShip = "~zod", allShips = allShips, shipNicknames = shipNicknames,
                            folderItemOrder = if (recent) io.nisfeb.talon.ui.FolderItemOrder.Recent else io.nisfeb.talon.ui.FolderItemOrder.Manual,
                            threadsTab = threadsTab,
                            threadsUnread = threadsUnread,
                            partyLinesTab = partyLinesTab,
                            modifier = if (paneWidth != null) Modifier.width(paneWidth).fillMaxHeight() else Modifier,
                        )
                    }
                    }
                }
                waitForIdle()
                dumpingScreenOnFailure(ship) { block(ship) }
            }
        } finally {
            io.nisfeb.talon.ui.screens.forgetHomeListSnapshot("~zod")
            scope.cancel()
            io.nisfeb.talon.urbit.closeAfter(db, repo)
            tmp.deleteRecursively()
        }
    }

    private fun msg(whom: String, id: String, author: String, text: String, sent: Long) =
        MessageEntity(whom, id, author, sent, """[{"inline":["$text"]}]""", "/chat")

    private fun ComposeUiTest.shows(text: String, substring: Boolean = false) =
        waitUntil(timeoutMillis = 20_000) { onAllNodesWithText(text, substring = substring).fetchSemanticsNodes().isNotEmpty() }

    /** The list fills from database flows off the UI thread: wait for the target, then tap it. */
    private fun ComposeUiTest.tap(text: String, substring: Boolean = false) {
        shows(text, substring)
        onNodeWithText(text, substring = substring).performClick()
    }

    /** Taps the tab [name], whatever count it carries ("DMs · 7"). */
    private fun ComposeUiTest.tapTab(name: String) {
        val tab = androidx.compose.ui.test.SemanticsMatcher("the $name tab") { node ->
            node.config.getOrNull(SemanticsProperties.Text).orEmpty()
                .any { it.text == name || it.text.startsWith("$name · ") }
        }
        waitUntil(timeoutMillis = 20_000) { onAllNodes(tab).fetchSemanticsNodes().isNotEmpty() }
        onNode(tab).performClick()
    }

    // sneagan, 2026-10-19: "mark all read should also clear the reactions".
    // A reaction to the owner notifies and is never unread: no count here,
    // but the ship keeps it on the iPhone's icon until the chat is read.
    private val reactedAndUnread = """{"ship/~bus":{"count":0,"notify-count":1,"recency":2,"notify":true,"unread":null},""" +
        """"ship/~nec":{"count":1,"notify-count":1,"recency":3,"notify":true,"unread":{"id":"~nec/170.141.184.507","time":"170.141.184.507","count":1,"notify":true}},""" +
        """"ship/~wes":{"count":0,"notify-count":0,"recency":1,"notify":false,"unread":null}}"""

    private val threeDms: suspend AppDatabase.() -> Unit = {
        messages().upsert(msg("~bus", "~zod/170141184506", "~zod", "lunch?", 1_000))
        messages().upsert(msg("~nec", "~nec/170141184507", "~nec", "see you soon", 2_000))
        messages().upsert(msg("~wes", "~wes/170141184505", "~wes", "old news", 500))
    }

    private fun readOf(p: FakeShip.Poke) = p.json.toString().substringAfter("\"ship\":\"").substringBefore("\"")

    @Test
    fun `mark all read takes the chats whose only news is a reaction, and leaves the rest`() = home(seed = threeDms) { ship ->
        ship.scries["activity/v6/activity/full"] = reactedAndUnread
        runBlocking { repo.bootstrapActivityForTest() }
        // The activity has landed once the DMs tab counts it.
        shows("DMs · 1")
        waitForIdle()
        onNodeWithText("All").performTouchInput { longClick() }
        shows("Clears the unread badge on 2 chats.")
        onNodeWithText("Mark read").performClick()
        waitUntil(timeoutMillis = 5_000) { ship.pokesTo("activity").size >= 2 }
        waitForIdle()
        assertEquals(setOf("~bus", "~nec"), ship.pokesTo("activity").map(::readOf).toSet(), "not ~wes: nothing there")
        assertEquals(2, ship.pokesTo("activity").size)
    }

    @Test
    fun `with only reactions left mark all read still has something to do`() = home(seed = threeDms) { ship ->
        ship.scries["activity/v6/activity/full"] = """{"ship/~bus":{"count":0,"notify-count":1,"recency":2,"notify":true,"unread":null},""" +
            """"ship/~nec":{"count":0,"notify-count":0,"recency":3,"notify":false,"unread":null}}"""
        runBlocking { repo.bootstrapActivityForTest() }
        // Mark all read takes every chat whatever tab is showing: no tab to
        // tap, which the activity just written could redraw from under it.
        waitForIdle()
        onNodeWithText("All").performTouchInput { longClick() }
        shows("Clears the unread badge on 1 chat.")
        onNodeWithText("Mark read").performClick()
        waitUntil(timeoutMillis = 5_000) { ship.pokesTo("activity").isNotEmpty() }
        assertEquals(listOf("~bus"), ship.pokesTo("activity").map(::readOf))
    }

    @Test
    fun `a DM shows its peer and last words, and opens on a tap`() = home(seed = {
        messages().upsert(msg("~bus", "~bus/170141184506", "~bus", "first", 1_000))
        messages().upsert(msg("~bus", "~bus/170141184507", "~bus", "see you soon", 2_000))
    }) {
        tapTab("DMs")
        shows("see you soon", substring = true)
        tap("~bus")
        waitForIdle()
        assertEquals(listOf("~bus"), opened)
    }

    // In a DM every message notifies; that is unread, not a mention (2026-10-11).
    @Test
    fun `a DM that notifies, even naming us, is unread and not a mention`() = home(seed = {
        messages().upsert(msg("~bus", "~bus/170141184506", "~bus", "hey ~zod", 1_000))
        unreads().upsert(UnreadEntity("~bus", count = 1, notifyCount = 1, recencyMs = 1_000))
    }) {
        shows("DMs · 1")
        waitForIdle()
        assertTrue(onAllNodesWithText("Mentions").fetchSemanticsNodes().isEmpty(), "no Mentions tab for a DM")
    }

    // sneagan, 2026-11-05: the list's search bar "needs to hide when not
    // in use. maybe scroll down to access it". Tucked away at first; on a
    // touch screen pulled out of the list (RevealOnPullTest), and with a
    // pointer, the header's search opens Search. (A wheel past the top
    // never reaches the list's nested scroll, so it cannot pull the bar.)
    @Test
    fun `the search bar is tucked away, and a pointer opens search from the header`() = home(seed = {
        messages().upsert(msg("~bus", "~bus/170141184506", "~bus", "hello?", 1_000))
    }) {
        assertFalse(onAllNodes(hasSetTextAction() and hasContentDescription("Search")).fetchSemanticsNodes().isNotEmpty(), "tucked away at first")
        onNodeWithContentDescription("Search messages").performClick()
        waitForIdle()
        assertTrue("Search" in did)
    }

    // A user, 2026-11-24, on desktop: "if you start typing into the search
    // bar it jumps into the full screen view. This is jarring. the search
    // being at the top of the list of groups begs to just be a search
    // filter over the sidebar contents."
    private val gardenAndFriends: suspend io.nisfeb.talon.data.AppDatabase.() -> Unit = {
        groups().upsertGroups(listOf(GroupEntity("~bus/garden", "The Garden", null), GroupEntity("~bus/quiet", "Quiet Corner", null)))
        groups().upsertChannelGroups(listOf(
            ChannelGroupEntity("chat/~bus/general", "~bus/garden", title = "general"),
            // A group nobody has written in yet: in the list all the same.
            ChannelGroupEntity("chat/~bus/hush", "~bus/quiet", title = "hush"),
        ))
        messages().upsert(msg("chat/~bus/general", "170141184506", "~bus", "in the garden", 1_000))
        messages().upsert(msg("~nec", "~nec/170141184507", "~nec", "lunch tomorrow?", 2_000))
    }

    private fun ComposeUiTest.has(text: String, substring: Boolean = false) =
        onAllNodesWithText(text, substring = substring).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.typeInTheBar(text: String) {
        onAllNodesWithText("lunch tomorrow?", substring = true).onFirst().performTouchInput { swipeDown(startY = centerY, endY = centerY + 400f, durationMillis = 400) }
        waitUntil(timeoutMillis = 5_000) { onAllNodes(hasSetTextAction() and hasContentDescription("Search")).fetchSemanticsNodes().isNotEmpty() }
        onNode(hasSetTextAction() and hasContentDescription("Search")).performTextInput(text)
    }

    @Test
    fun `typing in the list's search bar narrows the list there, and the search page stays shut`() = home(seed = gardenAndFriends) {
        tapTab("DMs")
        shows("lunch tomorrow?")
        typeInTheBar("gard")
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("lunch tomorrow?").fetchSemanticsNodes().isEmpty() }
        assertTrue(has("in the garden", substring = true), "the group's channel, from the DMs tab")
        assertTrue(has("Search messages for \u201cgard\u201d"))
        assertFalse("Search" in did, "the search page did not open")
        // Escape empties it, and the list comes back.
        onNode(hasSetTextAction() and hasContentDescription("Search")).performKeyInput { pressKey(androidx.compose.ui.input.key.Key.Escape) }
        waitUntil(timeoutMillis = 5_000) { has("lunch tomorrow?") }
        assertFalse("Search" in did)
    }

    @Test
    fun `the bar's first row, or Enter, searches the messages for what it holds`() = home(seed = gardenAndFriends) {
        tapTab("DMs")
        shows("lunch tomorrow?")
        typeInTheBar("lunch")
        waitUntil(timeoutMillis = 5_000) { has("Search messages for \u201clunch\u201d") }
        assertTrue(has("No chats named \u201clunch\u201d."), "names, not messages: ~nec is not named lunch")
        tap("Search messages for \u201clunch\u201d")
        assertTrue("Search" in did)
        assertEquals("lunch", io.nisfeb.talon.ui.screens.SearchDraft.query)
        did.clear()
        typeInTheBar("nec")
        waitUntil(timeoutMillis = 5_000) { has("lunch tomorrow?") && !has("in the garden", substring = true) }
        // Enter itself, on desktop, where this was reported.
        onNode(hasSetTextAction() and hasContentDescription("Search")).performKeyInput { pressKey(androidx.compose.ui.input.key.Key.Enter) }
        waitUntil(timeoutMillis = 5_000) { "Search" in did }
        assertEquals("nec", io.nisfeb.talon.ui.screens.SearchDraft.query)
        io.nisfeb.talon.ui.screens.SearchDraft.query = ""
        io.nisfeb.talon.ui.screens.SearchDraft.fromBar = false
    }

    @Test
    fun `a group nobody has written in is found by its name`() = home(seed = gardenAndFriends) {
        tapTab("DMs")
        shows("lunch tomorrow?")
        typeInTheBar("quiet")
        waitUntil(timeoutMillis = 5_000) { has("Quiet Corner", substring = true) }
        assertFalse(has("No chats named", substring = true))
    }

    // The bar folded under the results as they scrolled, and once emptied
    // it left the screen with the cursor in it.
    @Test
    fun `the bar stays out while in use, through a scroll, an emptying and a second word`() = home(seed = manyGroups) {
        shows("Group 00")
        onNodeWithText("Group 00").performTouchInput { swipeDown(startY = centerY, endY = centerY + 400f, durationMillis = 400) }
        waitUntil(timeoutMillis = 5_000) { onAllNodes(hasSetTextAction() and hasContentDescription("Search")).fetchSemanticsNodes().isNotEmpty() }
        val bar = hasSetTextAction() and hasContentDescription("Search")
        onNode(bar).performTextInput("Group")
        waitUntil(timeoutMillis = 5_000) { has("Search messages for \u201cGroup\u201d") }
        onNodeWithText("Group 03").performTouchInput { swipeUp(startY = centerY, endY = centerY - 500f, durationMillis = 400) }
        waitForIdle()
        assertTrue(onAllNodes(bar).fetchSemanticsNodes().isNotEmpty(), "still out after the results scrolled")
        onNode(bar).performTextClearance()
        waitForIdle()
        assertTrue(onAllNodes(bar).fetchSemanticsNodes().isNotEmpty(), "still out, emptied, while the cursor is in it")
        onNode(bar).performTextInput("Group 39")
        waitUntil(timeoutMillis = 5_000) { has("Search messages for \u201cGroup 39\u201d") && !has("Group 00") }
    }

    // A screen reader cannot pull a list: the header offers search itself.
    @Test
    fun `with the bar tucked away, the header offers search to a screen reader`() = home(seed = {}) {
        fun actionsOf(n: androidx.compose.ui.semantics.SemanticsNode): List<androidx.compose.ui.semantics.CustomAccessibilityAction> =
            if (androidx.compose.ui.semantics.SemanticsActions.CustomActions in n.config) n.config[androidx.compose.ui.semantics.SemanticsActions.CustomActions] else emptyList()
        val header = onNode(androidx.compose.ui.test.SemanticsMatcher("offers Search") { n -> actionsOf(n).any { a -> a.label == "Search" } })
        val action = actionsOf(header.fetchSemanticsNode()).first { a -> a.label == "Search" }
        runOnIdle { action.action() }
        assertTrue("Search" in did)
    }

    @Test
    fun `an unread conversation shows how many`() = home(seed = {
        messages().upsert(msg("~bus", "~bus/170141184506", "~bus", "hello?", 1_000))
        unreads().upsert(UnreadEntity("~bus", count = 7, notifyCount = 0, recencyMs = 1_000))
    }) {
        tapTab("DMs")
        // The bubble says its count once, as "7 unread", not its text again.
        waitUntil(timeoutMillis = 5_000) { onAllNodes(hasText("hello?") and hasContentDescription("7 unread")).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun `a read conversation has no count, and the unread one beside it does`() = home(seed = {
        messages().upsert(msg("~bus", "~bus/170141184506", "~bus", "waiting on you", 1_000))
        messages().upsert(msg("~nec", "~nec/170141184507", "~nec", "all caught up", 2_000))
        unreads().upsert(UnreadEntity("~bus", count = 2, notifyCount = 0, recencyMs = 1_000))
        unreads().upsert(UnreadEntity("~nec", count = 0, notifyCount = 0, recencyMs = 2_000))
    }) {
        tapTab("DMs")
        shows("all caught up")
        onAllNodes(hasText("all caught up") and hasContentDescription("unread", substring = true)).assertCountEquals(0)
        onAllNodes(hasText("waiting on you") and hasContentDescription("2 unread")).assertCountEquals(1)
    }

    @Test
    fun `a group of one channel shows under Groups, and a tap on its card opens the channel`() = home(seed = {
        groups().upsertGroups(listOf(GroupEntity("~bus/garden", "The Garden", null)))
        groups().upsertChannelGroups(listOf(ChannelGroupEntity("chat/~bus/general", "~bus/garden", title = "general")))
        messages().upsert(msg("chat/~bus/general", "170141184506", "~bus", "in the garden", 1_000))
    }) {
        tapTab("Groups")
        shows("~bus: in the garden", substring = true)
        assertTrue(onAllNodesWithText("channel", substring = true).fetchSemanticsNodes().isEmpty(), "one channel has nothing to unfold")
        tap("The Garden")
        waitForIdle()
        assertEquals(listOf("chat/~bus/general"), opened)
    }

    // sneagan, 2026-11-06: the Threads tab lay under the chats' own empty
    // list ("No direct messages yet"), which took its taps. A dangling
    // else: the search bar's lines (e9aa110a) went between it and the
    // list, so the list was drawn on every tab.
    @Test
    fun `the Threads and Party lines tabs show their own list, alone, and it takes taps`() {
        var taps = 0
        home(
            seed = {},
            threadsTab = { androidx.compose.material3.TextButton(onClick = { taps++ }) { androidx.compose.material3.Text("A followed thread") } },
            partyLinesTab = { androidx.compose.material3.Text("A party line") },
        ) {
            tap("Threads", substring = true)
            tap("A followed thread")
            waitForIdle()
            assertEquals(1, taps, "the tab's own list takes the tap")
            assertTrue(onAllNodesWithText("No direct messages yet", substring = true).fetchSemanticsNodes().isEmpty(), "no chats list over it")
            tap("Party lines")
            shows("A party line")
            assertTrue(onAllNodesWithText("No direct messages yet", substring = true).fetchSemanticsNodes().isEmpty())
        }
    }

    // ---- Groups as cards (sneagan, 2026-11-06), the only groups view
    // since 2026-11-08 ----

    /** A group of five channels: one unread, one with our own newest words, two quiet. */
    private val garden: suspend AppDatabase.() -> Unit = {
        groups().upsertGroups(listOf(GroupEntity("~bus/garden", "The Garden", null)))
        groups().upsertChannelGroups(listOf("general", "plans", "photos", "recipes", "books").map {
            ChannelGroupEntity("chat/~bus/$it", "~bus/garden", title = it)
        })
        messages().upsert(msg("chat/~bus/photos", "170141184501", "~bus", "look at the roses", 1_000))
        messages().upsert(msg("chat/~bus/plans", "170141184502", "~wes", "saturday works", 2_000))
        messages().upsert(msg("chat/~bus/general", "170141184503", "~nec", "see you at 7", 3_000))
        messages().upsert(msg("chat/~bus/recipes", "170141184504", "~zod", "I will bring bread", 4_000))
        unreads().upsert(UnreadEntity("chat/~bus/plans", count = 2, notifyCount = 0, recencyMs = 2_000))
    }

    @Test
    fun `as a card, a group shows its newest words with who said them, and a tap on them unfolds its channels`() = home(seed = garden) {
        tapTab("Groups")
        shows("The Garden")
        shows("You: I will bring bread", substring = true)
        assertTrue(onAllNodesWithText("· active", substring = true).fetchSemanticsNodes().isEmpty(), "a card, not the head over its channels")
        // Only the channel with news is named (sneagan: chips for every
        // channel were disliked).
        shows("New in plans 2")
        assertTrue(onAllNodesWithText("photos", substring = true).fetchSemanticsNodes().isEmpty(), "a quiet channel is not named")
        // sneagan, 2026-11-08: a tap anywhere on the card, not only on
        // "N channels", unfolds them.
        tap("You: I will bring bread", substring = true)
        listOf("general", "plans", "photos", "recipes", "books").forEach { shows(it) }
        waitForIdle()
        assertEquals(emptyList(), opened, "unfolding opens no chat")
    }

    /** Twelve channels with long names: more than one line of chips holds. */
    private val hall: suspend AppDatabase.() -> Unit = {
        groups().upsertGroups(listOf(GroupEntity("~bus/hall", "The Hall", null)))
        groups().upsertChannelGroups((1..12).map {
            ChannelGroupEntity("chat/~bus/c$it", "~bus/hall", title = "a-long-channel-name-" + "$it".padStart(2, '0'))
        })
        messages().upsert(msg("chat/~bus/c1", "170141184501", "~nec", "hello", 1_000))
    }

    // sneagan, 2026-11-06: the channels as chips were disliked. A tap on
    // the card opens the list's own channel rows, and opening them opens
    // no chat. Anywhere on it (2026-11-08): the name, or "N channels".
    @Test
    fun `a tap on a card unfolds its channel rows without opening anything, and a row opens its channel`() = home(seed = hall) {
        tapTab("Groups")
        shows("12 channels")
        fun rows() = onAllNodesWithText("a-long-channel-name-", substring = true).fetchSemanticsNodes()
        assertEquals(0, rows().size, "no channel names on the card")
        assertTrue(onAllNodesWithText("New in", substring = true).fetchSemanticsNodes().isEmpty(), "a quiet group's card has no line of news")
        fun said(label: String) = onAllNodes(androidx.compose.ui.test.SemanticsMatcher(label) {
            val click = androidx.compose.ui.semantics.SemanticsActions.OnClick
            click in it.config && it.config[click].label == label
        }).fetchSemanticsNodes().size
        assertEquals(1, said("Show channels"), "a screen reader hears what the tap does")
        tap("The Hall")
        waitUntil(timeoutMillis = 5_000) { rows().size == 12 }
        assertEquals(emptyList(), opened, "showing the channels opens no chat")
        tap("a-long-channel-name-02")
        waitForIdle()
        assertEquals(listOf("chat/~bus/c2"), opened, "a row opens its own channel")
        assertEquals(1, said("Hide channels"))
        tap("12 channels")
        waitUntil(timeoutMillis = 5_000) { rows().isEmpty() }
    }

    // sneagan, 2026-11-06: edge to edge, touching, a fine rule between.
    @Test
    fun `cards run edge to edge and touch, with only a rule between`() = home(seed = { garden(); hall() }) {
        tapTab("Groups")
        shows("The Garden")
        shows("The Hall")
        val root = onRoot().fetchSemanticsNode().boundsInRoot
        val garden = onNodeWithText("The Garden").fetchSemanticsNode().boundsInRoot
        val hall = onNodeWithText("The Hall").fetchSemanticsNode().boundsInRoot
        assertEquals(root.left, garden.left, 0.5f)
        assertEquals(root.right, garden.right, 0.5f)
        // Touching but for the rule: 1 dp, no more, no less.
        assertEquals(1f * density.density, hall.top - garden.bottom, 0.5f)
    }

    // sneagan, 2026-11-06: the faces of recent speakers came off the cards.
    @Test
    fun `a card shows no faces of who has been talking`() = home(seed = garden) {
        tapTab("Groups")
        shows("You: I will bring bread", substring = true)
        val faces = androidx.compose.ui.test.SemanticsMatcher("a face pile") { n ->
            val cd = androidx.compose.ui.semantics.SemanticsProperties.ContentDescription
            cd in n.config && n.config[cd].any { it.startsWith("Recently") }
        }
        assertTrue(onAllNodes(faces, useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun `in a folder of the owner's, a group is a card too`() = home(seed = {
        garden()
        val id = folders().createFolder(io.nisfeb.talon.data.FolderEntity(name = "Friends"))
        folders().addMemberRaw(id, "~bus/garden", 0, io.nisfeb.talon.data.FolderMemberEntity.KIND_GROUP)
    }) {
        tap("Friends", substring = true)
        shows("You: I will bring bread", substring = true)
        assertTrue(onAllNodesWithText("· active", substring = true).fetchSemanticsNodes().isEmpty(), "a card, not the head over its channels")
    }

    @Test
    fun `a draft waiting in a channel is on the card`() {
        val drafts = InMemoryDraftStore().apply { save("chat/~bus/general", "bring the cake") }
        home(seed = garden, drafts = drafts) {
            tapTab("Groups")
            shows("Draft in general: bring the cake", substring = true)
        }
    }

    // "when you scroll down, open a group, enter a channel, and go back it
    // takes you to the top of the group list rather than keeping your
    // scroll position".
    @Test
    fun `back from a channel, the group list is where it was left`() {
        val shown = androidx.compose.runtime.mutableStateOf(true)
        home(shown = shown, seed = {
            val names = (0 until 40).map { "Group %02d".format(it) }
            groups().upsertGroups(names.mapIndexed { i, n -> GroupEntity("~bus/g$i", n, null) })
            groups().upsertChannelGroups(names.indices.map { i -> ChannelGroupEntity("chat/~bus/c$i", "~bus/g$i", title = "general") })
            // Newest first, so the list reads Group 00 down to Group 39.
            messages().upsertAll(names.indices.map { i -> msg("chat/~bus/c$i", "1701411845${100 + i}", "~bus", "hi", 100_000L - i) })
        }) {
            shows("Group 00")
            val list = io.nisfeb.talon.ui.screens.HomeListSnapshot.active!!.listState
            runOnIdle { runBlocking { list.scrollToItem(25) } }
            shows("Group 25")
            shown.value = false // into the channel
            waitForIdle()
            shown.value = true // and back
            waitForIdle()
            shows("Group 25")
            assertEquals(25, list.firstVisibleItemIndex)
            onAllNodesWithText("Group 00").assertCountEquals(0)
        }
    }

    private val manyGroups: suspend AppDatabase.() -> Unit = {
        val names = (0 until 40).map { "Group %02d".format(it) }
        groups().upsertGroups(names.mapIndexed { i, n -> GroupEntity("~bus/g$i", n, null) })
        groups().upsertChannelGroups(names.indices.map { i -> ChannelGroupEntity("chat/~bus/c$i", "~bus/g$i", title = "general") })
        // Newest first, so the list reads Group 00 down to Group 39.
        messages().upsertAll(names.indices.map { i -> msg("chat/~bus/c$i", "1701411845${100 + i}", "~bus", "hi", 100_000L - i) })
    }

    /** What new messages do to a group, the oldest here: a post, and an unread count with its recency. */
    private fun newsForLast() = runBlocking {
        db.messages().upsert(msg("chat/~bus/c39", "170141184599", "~bus", "news", 200_000L))
        db.unreads().upsert(UnreadEntity("chat/~bus/c39", count = 1, notifyCount = 0, recencyMs = 200_000L))
    }

    private fun ComposeUiTest.top(text: String) = onNodeWithText(text).fetchSemanticsNode().boundsInRoot.top

    // At the top, a group with new messages moved above the first row; the
    // list anchored on that row, so the group landed just out of sight.
    @Test
    fun `at the top, a conversation that moves up stays in view`() = home(seed = manyGroups, recent = true) {
        shows("Group 00")
        val list = io.nisfeb.talon.ui.screens.HomeListSnapshot.active!!.listState
        newsForLast()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithText("Group 39").fetchSemanticsNodes().isNotEmpty() && top("Group 39") < top("Group 00")
        }
        waitForIdle()
        assertEquals(0 to 0, list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset)
    }

    @Test
    fun `scrolled down, a conversation that moves up does not pull the list to the top`() = home(seed = manyGroups, recent = true) {
        shows("Group 00")
        val list = io.nisfeb.talon.ui.screens.HomeListSnapshot.active!!.listState
        runOnIdle { runBlocking { list.scrollToItem(10) } }
        shows("Group 10")
        newsForLast()
        waitForIdle()
        Thread.sleep(500)
        waitForIdle()
        assertTrue(list.firstVisibleItemIndex > 0, "pulled to the top")
    }

    // Moved a little by the user, the list stays where it was put: the
    // check that brings a new arrival into view must not take it back.
    @Test
    fun `a small scroll from the top stays where it was put`() = home(seed = manyGroups, recent = true) {
        shows("Group 00")
        val list = io.nisfeb.talon.ui.screens.HomeListSnapshot.active!!.listState
        onNodeWithText("Group 02").performTouchInput { swipeUp(startY = centerY, endY = centerY - 60f, durationMillis = 400) }
        waitForIdle()
        Thread.sleep(300)
        waitForIdle()
        assertTrue(list.firstVisibleItemIndex > 0 || list.firstVisibleItemScrollOffset > 0, "taken back to the top")
    }

    @Test
    fun `each tab keeps its own place across a switch`() = home(seed = {
        val names = (0 until 40).map { "Group %02d".format(it) }
        groups().upsertGroups(names.mapIndexed { i, n -> GroupEntity("~bus/g$i", n, null) })
        groups().upsertChannelGroups(names.indices.map { i -> ChannelGroupEntity("chat/~bus/c$i", "~bus/g$i", title = "general") })
        messages().upsertAll(names.indices.map { i -> msg("chat/~bus/c$i", "1701411845${100 + i}", "~bus", "hi", 100_000L - i) })
        messages().upsert(msg("~nec", "~nec/170141184506", "~nec", "a DM", 1_000))
    }) {
        shows("Group 00")
        val list = io.nisfeb.talon.ui.screens.HomeListSnapshot.active!!.listState
        runOnIdle { runBlocking { list.scrollToItem(25) } }
        tapTab("DMs")
        shows("a DM")
        assertEquals(0, list.firstVisibleItemIndex, "DMs from its own top")
        tapTab("Groups")
        shows("Group 25")
        assertEquals(25, list.firstVisibleItemIndex)
    }

    // ─── DM requests ──────────────────────────────────────────────

    private fun rsvp(ship: FakeShip): Pair<String, String> {
        val j = ship.pokesTo("chat").single().json.jsonObject
        return j["ship"]!!.jsonPrimitive.content to j["ok"]!!.jsonPrimitive.content
    }

    @Test
    fun `a DM request is accepted from the list and opens the chat`() = home(seed = {
        dmInvites().upsertAll(listOf(DmInviteEntity("~bus", 1)))
    }) { ship ->
        shows("Requests")
        tap("Accept")
        waitUntil(timeoutMillis = 5_000) { ship.pokesTo("chat").isNotEmpty() }
        assertEquals("~bus" to "true", rsvp(ship))
        assertEquals(listOf("~bus"), opened)
    }

    // 2026-11-08: the ship sends a stranger's messages whether or not the
    // DM is accepted, and they showed as an ordinary chat beside the
    // request. They wait under Requests; accepted, the chat is there.
    @Test
    fun `a stranger's message waits under Requests, not as a chat, until it is accepted`() = home(seed = {
        dmInvites().upsertAll(listOf(DmInviteEntity("~bus", 1)))
        messages().upsert(msg("~bus", "~bus/170141184506", "~bus", "hey stranger", 1_000))
        messages().upsert(msg("~nec", "~nec/170141184507", "~nec", "a friend says hi", 2_000))
    }) {
        tapTab("DMs")
        shows("a friend says hi", substring = true)
        shows("wants to message you", substring = true)
        assertTrue(onAllNodesWithText("hey stranger", substring = true).fetchSemanticsNodes().isEmpty(), "not a chat yet")
        tap("Accept")
        shows("hey stranger", substring = true)
    }

    // sneagan, 2026-11-09: the people starred, a tap from their chat.
    @Test
    fun `favourites sit atop the list as faces, by name, and a tap opens the chat`() = home(
        ui = io.nisfeb.talon.ui.InMemoryUiSettings().apply {
            setReach(io.nisfeb.talon.ui.ReachSettings(favourites = setOf("~wes", "~nec")))
        },
        seed = { messages().upsert(msg("~bus", "~bus/170141184506", "~bus", "not a favourite", 1_000)) },
    ) {
        tapTab("DMs")
        shows("~wes")
        val nec = onNodeWithText("~nec").fetchSemanticsNode().boundsInRoot
        val wes = onNodeWithText("~wes").fetchSemanticsNode().boundsInRoot
        assertTrue(nec.left < wes.left && nec.top == wes.top, "one row, in name order: $nec $wes")
        assertTrue(wes.bottom < onNodeWithText("not a favourite", substring = true).fetchSemanticsNode().boundsInRoot.top, "above the chats")
        tap("~wes")
        assertEquals(listOf("~wes"), opened)
    }

    @Test
    fun `with nobody starred there is no favourites row`() = home(seed = {
        messages().upsert(msg("~bus", "~bus/170141184506", "~bus", "hello", 1_000))
    }) {
        tapTab("DMs")
        shows("hello", substring = true)
        assertTrue(onAllNodes(androidx.compose.ui.test.SemanticsMatcher("opens a chat from the row") {
            val click = androidx.compose.ui.semantics.SemanticsActions.OnClick
            click in it.config && it.config[click].label?.startsWith("Open chat with") == true
        }).fetchSemanticsNodes().isEmpty())
    }

    // With only people added, a stranger's request folds under one line,
    // closed; a favourite's stays in view (2026-11-08).
    @Test
    fun `with only people added, strangers' requests fold under one line`() = home(
        ui = io.nisfeb.talon.ui.InMemoryUiSettings().apply {
            setReach(io.nisfeb.talon.ui.ReachSettings(whoCanMessage = io.nisfeb.talon.ui.WhoCanMessage.Added, favourites = setOf("~nec")))
        },
        seed = { dmInvites().upsertAll(listOf(DmInviteEntity("~bus", 1), DmInviteEntity("~wes", 2), DmInviteEntity("~nec", 3))) },
    ) {
        shows("~nec")
        shows("2 from people you haven't added")
        assertTrue(onAllNodesWithText("~bus").fetchSemanticsNodes().isEmpty(), "folded away")
        tap("2 from people you haven't added")
        shows("~bus")
        shows("~wes")
    }

    @Test
    fun `a request is read with a tap before it is answered`() = home(seed = {
        dmInvites().upsertAll(listOf(DmInviteEntity("~bus", 1)))
    }) { ship ->
        tap("wants to message you", substring = true)
        waitForIdle()
        assertEquals(listOf("~bus"), opened)
        assertTrue(ship.pokesTo("chat").isEmpty(), "reading answers nothing")
    }

    @Test
    fun `a DM request declined is refused on the ship and opens nothing`() = home(seed = {
        dmInvites().upsertAll(listOf(DmInviteEntity("~bus", 1)))
    }) { ship ->
        tap("Decline")
        waitUntil(timeoutMillis = 5_000) { ship.pokesTo("chat").isNotEmpty() }
        assertEquals("~bus" to "false", rsvp(ship))
        assertTrue(opened.isEmpty())
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Requests").fetchSemanticsNodes().isEmpty() }
    }

    // ─── what Orrery noticed ───────────────────────────────────────

    private fun noticed(id: String, subject: String, attr: String, value: String, snippet: String, at: Long) = OrreryNoticedEntity(
        id = id, ship = "~zod", subject = subject, attr = attr, valueJson = value, atMs = 1_000, untilMs = null, conf = 80,
        sourceKind = "chat", sourceId = "~bus/1", bodyJson = null, whom = "~bus", postId = "1", snippet = snippet,
        state = "pending", createdMs = at,
    )

    @Test
    fun `claims Orrery noticed wait above the list, each confirmed or discarded`() = home(seed = {
        orreryNoticed().insertIfNew(noticed("n1", "person/bus", "birthday", "\"12 March\"", "mine's the 12th of March", at = 2_000))
        orreryNoticed().insertIfNew(noticed("n2", "person/me", "manager", """{"ref":"person/nec"}""", "nec runs my team now", at = 1_000))
    }) {
        shows("Noticed")
        shows("~bus: birthday is 12 March")
        shows("You: manager is ~nec")
        shows("mine's the 12th of March")
        // Newest first.
        onAllNodesWithText("Confirm")[0].performClick()
        waitUntil(timeoutMillis = 5_000) { runBlocking { db.orreryNoticed().get("n1")?.state } == "confirming" }
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("~bus: birthday is 12 March").fetchSemanticsNodes().isEmpty() }
        onNodeWithText("Discard").performClick()
        waitUntil(timeoutMillis = 5_000) { runBlocking { db.orreryNoticed().get("n2")?.state } == "discarded" }
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Noticed").fetchSemanticsNodes().isEmpty() }
    }

    @Test
    fun `expired temporary and stale contact status claims are hidden from the Noticed tray`() {
        val now = io.nisfeb.talon.util.nowMs()
        home(seed = {
            orreryNoticed().insertIfNew(
                noticed("expired-temp", "person/bus", "status", "\"sick\"", "I'm sick", at = now - 10L * 60 * 60 * 1000)
                    .copy(untilMs = now - 60_000L),
            )
            orreryNoticed().insertIfNew(
                noticed("stale-contact", "person/nec", "status", "\"in Rome\"", "In Rome", at = now - 5L * 24 * 60 * 60 * 1000)
                    .copy(sourceKind = "contacts", atMs = now - 5L * 24 * 60 * 60 * 1000),
            )
            orreryNoticed().insertIfNew(
                noticed("active", "person/bus", "birthday", "\"12 March\"", "mine's the 12th of March", at = now - 1_000L),
            )
        }) {
            shows("Noticed")
            shows("~bus: birthday is 12 March")
            assertTrue(onAllNodesWithText("~bus: status is sick").fetchSemanticsNodes().isEmpty(), "expired temporary claim hidden")
            assertTrue(onAllNodesWithText("~nec: status is in Rome").fetchSemanticsNodes().isEmpty(), "stale contact status hidden")
        }
    }

    // ─── mentions ──────────────────────────────────────────────────

    @Test
    fun `mentions of us are gathered, even where nothing is cached, and open on a tap`() = home(seed = {
        messages().upsert(msg("chat/~bus/talk", "170141184506", "~bus", "hey ~zod look at this", 2_000))
        messages().upsert(msg("chat/~dev/talk", "170141184507", "~dev", "nothing about you", 3_000))
        // A DM notifies for every message, so even one naming us is not a mention.
        messages().upsert(msg("~nec", "~nec/170141184508", "~nec", "dm for ~zod", 4_000))
        unreads().upsert(UnreadEntity("chat/~bus/talk", count = 1, notifyCount = 1, recencyMs = 2_000))
        unreads().upsert(UnreadEntity("chat/~dev/talk", count = 1, notifyCount = 1, recencyMs = 3_000))
        unreads().upsert(UnreadEntity("~nec", count = 1, notifyCount = 1, recencyMs = 4_000))
        unreads().upsert(UnreadEntity("chat/~nec/general", count = 2, notifyCount = 2, recencyMs = 1_000))
    }) {
        tap("Mentions", substring = true)
        shows("hey ~zod look at this", substring = true)
        onAllNodesWithText("nothing about you", substring = true).assertCountEquals(0)
        onAllNodesWithText("dm for ~zod", substring = true).assertCountEquals(0)
        // Nothing cached for the channel: a row made from what is known of it.
        val placeholder = onAllNodes(hasText("general", substring = true) and hasContentDescription("2 unread")).fetchSemanticsNodes()
        assertTrue(placeholder.isNotEmpty(), "the channel's mention is listed with its count")
        onAllNodes(hasText("general", substring = true) and hasContentDescription("2 unread"))[0].performClick()
        waitForIdle()
        assertEquals(listOf("chat/~nec/general"), opened)
    }

    @Test
    fun `orphaned channels hide from the list and Mentions once groups sync, while Mark all read still clears them on the ship`() = home(seed = {
        groups().upsertGroups(listOf(GroupEntity("~bus/live", "Live", null)))
        groups().upsertChannelGroups(listOf(ChannelGroupEntity("chat/~bus/general", "~bus/live", title = "General")))
        messages().upsert(msg("chat/~bus/general", "170141184501", "~bus", "active message", 1_000))
        messages().upsert(msg("chat/~old/ui-chat", "170141184502", "~old", "hey ~zod stale orphan", 2_000))
        unreads().upsert(UnreadEntity("chat/~bus/general", count = 1, notifyCount = 0, recencyMs = 1_000))
        unreads().upsert(UnreadEntity("chat/~old/ui-chat", count = 99, notifyCount = 1, recencyMs = 2_000))
    }) { ship ->
        ship.scries["groups/v3/groups"] = """{"~bus/live":{"meta":{"title":"Live"},"channels":{"chat/~bus/general":{"meta":{"title":"General"}}}}}"""
        ship.scries["activity/v4/activity/unreads"] = """[{"source":{"channel":{"nest":"chat/~old/ui-chat","group":"~old/gone"}},"activity":{"count":99,"notify-count":1,"recency":2000}}]"""
        runBlocking { repo.bootstrapGroupsForTest() }
        waitForIdle()
        shows("Groups · 1")
        shows("active message", substring = true)
        onAllNodesWithText("stale orphan", substring = true).assertCountEquals(0)
        // Mentions tab hides too (only the orphaned channel had a mention).
        onAllNodesWithText("Mentions", substring = true).assertCountEquals(0)
        // Mark all read still reaches %activity for the orphaned channel via /v4/activity/unreads.
        onNodeWithText("All").performTouchInput { longClick() }
        shows("Mark all chats as read?")
        tap("Mark read")
        waitUntil(timeoutMillis = 5_000) {
            ship.pokesTo("activity").any { "chat/~old/ui-chat" in it.json.toString() && "~old/gone" in it.json.toString() }
        }
    }

    @Test
    fun `orphaned channels stay hidden from the start, before this session has read the groups`() = home(seed = {
        groups().upsertGroups(listOf(GroupEntity("~bus/live", "Live", null)))
        groups().upsertChannelGroups(listOf(ChannelGroupEntity("chat/~bus/general", "~bus/live", title = "General")))
        messages().upsert(msg("chat/~bus/general", "170141184501", "~bus", "active message", 1_000))
        messages().upsert(msg("chat/~old/ui-chat", "170141184502", "~old", "hey ~zod stale orphan", 2_000))
        unreads().upsert(UnreadEntity("chat/~bus/general", count = 1, notifyCount = 0, recencyMs = 1_000))
        unreads().upsert(UnreadEntity("chat/~old/ui-chat", count = 99, notifyCount = 1, recencyMs = 2_000))
    }) {
        assertEquals(false, repo.groupsKnown.value)
        shows("Groups · 1")
        shows("active message", substring = true)
        onAllNodesWithText("stale orphan", substring = true).assertCountEquals(0)
        onAllNodesWithText("Mentions", substring = true).assertCountEquals(0)
    }

    // ─── the More menu and folders ─────────────────────────────────

    @Test
    fun `every place in the More menu opens`() = home(seed = {}, railShown = true) {
        val places = listOf("Home", "My profile", "Mail", "Bookmarks", "Activity", "Calendar",
            "Moderation", "Invites", "Settings")
        for (place in places) {
            onNodeWithContentDescription("More").performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(place).fetchSemanticsNodes().isNotEmpty() }
            onAllNodesWithText(place).let { it[it.fetchSemanticsNodes().size - 1] }.performClick()
            waitUntil(timeoutMillis = 5_000) { did.lastOrNull() == place }
        }
        assertEquals(places, did.toList())
    }

    @Test
    fun `statuses, contacts and the sidebar are one entry in the More menu, and sign out is not there`() = home(seed = {}, railShown = true) {
        for (place in listOf("Statuses", "Contacts")) {
            onNodeWithContentDescription("More").performClick()
            assertTrue(onAllNodesWithText("Sign out").fetchSemanticsNodes().isEmpty())
            assertTrue(onAllNodesWithText(place).fetchSemanticsNodes().isEmpty(), "folded until opened")
            onNodeWithText("People & sidebar").performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(place).fetchSemanticsNodes().isNotEmpty() }
            onAllNodesWithText(place).let { it[it.fetchSemanticsNodes().size - 1] }.performClick()
            waitUntil(timeoutMillis = 5_000) { did.lastOrNull() == place }
        }
    }

    @Test
    fun `a folder is made from the plus tab while editing, and opens saying how to fill it`() = home(seed = {}, synced = true) { ship ->
        assertTrue(onAllNodesWithText("+").fetchSemanticsNodes().isEmpty(), "+ stays hidden until edit mode")
        onNodeWithContentDescription("Edit folders").performClick()
        tap("+")
        shows("New folder")
        onNodeWithText("Create").assertIsNotEnabled()
        onNode(hasSetTextAction() and hasText("Name")).performTextInput("Friends")
        onNodeWithText("Create").performClick()
        tap("Friends")
        shows("This folder is empty. Right-click a chat or group to add it.")
        waitUntil(timeoutMillis = 5_000) { ship.pokesTo("settings").any { "Friends" in it.json.toString() } }
        onNodeWithContentDescription("Done editing").performClick()
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("+").fetchSemanticsNodes().isEmpty() }
    }

    @Test
    fun `a folder is renamed and deleted from its tab while editing`() = home(seed = {}, synced = true) { ship ->
        onNodeWithContentDescription("Edit folders").performClick()
        tap("+")
        onNode(hasSetTextAction() and hasText("Name")).performTextInput("Friends")
        onNodeWithText("Create").performClick()
        tap("Friends")
        onNodeWithContentDescription("Rename folder").performClick()
        shows("Edit folder")
        onNodeWithText("Rename").assertIsNotEnabled()
        onNode(hasSetTextAction() and hasText("Friends")).performTextReplacement("Mates")
        onNodeWithText("Rename").performClick()
        shows("Mates")
        waitUntil(timeoutMillis = 5_000) { ship.pokesTo("settings").any { "put-entry" in it.json.toString() && "Mates" in it.json.toString() } }
        onNodeWithContentDescription("Rename folder").performClick()
        shows("Edit folder")
        onNodeWithText("Delete").performClick()
        // And asked again, saying the conversations stay.
        shows("The conversations themselves stay", substring = true)
        onNodeWithText("Delete").performClick()
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Mates").fetchSemanticsNodes().isEmpty() }
        waitUntil(timeoutMillis = 5_000) { ship.pokesTo("settings").any { "del-entry" in it.json.toString() && "\"bucket-key\":\"folders\"" in it.json.toString() } }
    }

    @Test
    fun `without a settings sink no folder is made`() = home(seed = {}) {
        onNodeWithContentDescription("Edit folders").performClick()
        tap("+")
        onNode(hasSetTextAction() and hasText("Name")).performTextInput("Friends")
        onNodeWithText("Create").performClick()
        Thread.sleep(300)
        waitForIdle()
        assertTrue(onAllNodesWithText("Friends").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun `new chat floats in the bottom right and opens the new message flow`() = home(seed = {}) {
        val root = onRoot().getUnclippedBoundsInRoot()
        val fab = onNodeWithContentDescription("New message").getUnclippedBoundsInRoot()
        assertTrue(fab.left > (root.left + root.right) / 2, "bottom right horizontally: $fab in $root")
        assertTrue(fab.top > (root.top + root.bottom) / 2, "bottom right vertically: $fab in $root")
        onNodeWithContentDescription("New message").performClick()
        waitForIdle()
        assertTrue("New message" in did)
    }

    @Test
    fun `folders start the top row and share it with the node icon, with no ship name when two are signed in`() = home(
        seed = {
            folders().upsert(FolderEntity(id = 1, name = "Alpha", sortOrder = 0))
            folders().upsert(FolderEntity(id = 2, name = "Beta", sortOrder = 1))
        },
        allShips = listOf("~zod", "~bus"),
        shipNicknames = mapOf("~zod" to "Alice", "~bus" to "Bob"),
    ) {
        shows("Alpha")
        shows("All")
        assertTrue(onAllNodesWithText("Alice").fetchSemanticsNodes().isEmpty(), "ship name removed from top bar")
        assertTrue(onAllNodesWithText("~zod").fetchSemanticsNodes().isEmpty(), "ship handle removed from top bar")
        val alpha = onNodeWithText("Alpha").getUnclippedBoundsInRoot()
        val all = onNodeWithText("All").getUnclippedBoundsInRoot()
        val edit = onNodeWithContentDescription("Edit folders").getUnclippedBoundsInRoot()
        val mark = onNodeWithContentDescription("Switch node").getUnclippedBoundsInRoot()
        // Same top row vertically.
        assertTrue(alpha.top < mark.bottom && alpha.bottom > mark.top, "folders sit in the top row: alpha=$alpha mark=$mark")
        assertTrue(all.top < mark.bottom && all.bottom > mark.top, "All aligns with node mark: all=$all mark=$mark")
        // The bottom bar and the sidebar are the menu: nothing comes before the folders.
        assertTrue(onAllNodesWithContentDescription("Open the menu").fetchSemanticsNodes().isEmpty() && alpha.left < 32.dp, "the first folder starts the row: alpha=$alpha")
        assertTrue(edit.left >= all.right, "pencil sits to the right of All: edit=$edit all=$all")
    }

    @Test
    fun `many folders scroll sideways under the top bar icons and reach the edit pencil clear of the right edge`() = home(
        seed = {
            for (i in 1..16) folders().upsert(FolderEntity(id = i.toLong(), name = "Folder$i", sortOrder = i))
        },
    ) {
        shows("Folder1")
        val search = onNodeWithContentDescription("Search messages").getUnclippedBoundsInRoot()
        val firstBefore = onNodeWithText("Folder1").getUnclippedBoundsInRoot()
        assertTrue(firstBefore.left < 32.dp, "starts the row: $firstBefore")
        // Swipe the folder strip left until the edit pencil at the end appears.
        var attempts = 0
        while (onAllNodesWithContentDescription("Edit folders").fetchSemanticsNodes().isEmpty() && attempts < 12) {
            onRoot().performTouchInput {
                val y = (search.top.toPx() + search.bottom.toPx()) / 2f
                swipe(
                    start = Offset(search.left.toPx() - 20f, y),
                    end = Offset(20f, y),
                )
            }
            waitForIdle()
            attempts++
        }
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithContentDescription("Edit folders").fetchSemanticsNodes().isNotEmpty() }
        // One more swipe to hit the right scroll bound so the pencil clears the right controls.
        onRoot().performTouchInput {
            val y = (search.top.toPx() + search.bottom.toPx()) / 2f
            swipe(
                start = Offset(search.left.toPx() - 20f, y),
                end = Offset(20f, y),
            )
        }
        waitForIdle()
        val edit = onNodeWithContentDescription("Edit folders").getUnclippedBoundsInRoot()
        assertTrue(edit.right <= search.left, "edit pencil scrolls clear of the right controls: edit=$edit search=$search")
        // Tapping the pencil reveals + and nudges the strip so + is also clear of the right controls.
        onNodeWithContentDescription("Edit folders").performClick()
        shows("+")
        waitForIdle()
        val plus = onNodeWithText("+").getUnclippedBoundsInRoot()
        assertTrue(plus.right <= search.left, "plus chip scrolls clear of the right controls: plus=$plus search=$search")
    }

    @Test
    fun `creating folders in a narrow 240dp split pane stacks the strip cleanly below top bar controls`() = home(
        seed = {},
        synced = true,
        paneWidth = 240.dp,
        railShown = true,
    ) {
        onNodeWithContentDescription("Edit folders").performClick()
        waitForIdle()

        for (name in listOf("Alpha", "Beta", "Gamma")) {
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("+").fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText("+").performClick()
            shows("New folder")
            onNode(hasSetTextAction() and hasText("Name")).performTextInput(name)
            onNodeWithText("Create").performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(name).fetchSemanticsNodes().isNotEmpty() }
            waitForIdle()
            val search = onNodeWithContentDescription("Search messages").getUnclippedBoundsInRoot()
            val more = onNodeWithContentDescription("More").getUnclippedBoundsInRoot()
            val chip = onNodeWithText(name).getUnclippedBoundsInRoot()
            assertTrue(search.right <= more.left, "trailing buttons stay disjoint: search=$search more=$more")
            assertTrue(chip.top >= search.bottom, "stacked folder chip '$name' sits below top controls: chip=$chip search=$search")
            assertTrue(chip.top >= more.bottom, "stacked folder chip '$name' sits below More: chip=$chip more=$more")
        }

        // Newly created folder and trailing controls stay independently clickable.
        onNodeWithText("Gamma").performClick()
        shows("This folder is empty", substring = true)
        onNodeWithContentDescription("Search messages").performClick()
        waitForIdle()
        assertTrue("Search" in did)
    }

    @Test
    fun `creating folders in an inline narrow 280dp pane clips the strip clear of trailing controls`() = home(
        seed = {},
        synced = true,
        paneWidth = 280.dp,
        railShown = true,
    ) {
        onNodeWithContentDescription("Edit folders").performClick()
        waitForIdle()

        for (name in listOf("Alpha", "Beta", "Gamma", "Delta")) {
            // Scroll to the right end of the strip if + scrolled off after an earlier creation.
            if (onAllNodesWithText("+").fetchSemanticsNodes().isEmpty()) {
                val search = onNodeWithContentDescription("Search messages").getUnclippedBoundsInRoot()
                onRoot().performTouchInput {
                    val y = (search.top.toPx() + search.bottom.toPx()) / 2f
                    swipe(
                        start = Offset(search.left.toPx() - 16f, y),
                        end = Offset(16f, y),
                    )
                }
                waitForIdle()
            }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("+").fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText("+").performClick()
            shows("New folder")
            onNode(hasSetTextAction() and hasText("Name")).performTextInput(name)
            onNodeWithText("Create").performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(name).fetchSemanticsNodes().isNotEmpty() }
            waitForIdle()
        }

        val searchRect = onNodeWithContentDescription("Search messages").fetchSemanticsNode().boundsInRoot
        val deltaRect = onNodeWithText("Delta").fetchSemanticsNode().boundsInRoot
        // Inline: shares the top row with Search, yet clipped strictly to the left of Search.
        assertTrue(deltaRect.top < searchRect.bottom && deltaRect.bottom > searchRect.top,
            "inline strip shares top row: delta=$deltaRect search=$searchRect")
        assertTrue(deltaRect.right <= searchRect.left + 1f,
            "folder chip clipped clear of Search button: delta=$deltaRect search=$searchRect")
        // Any visible All / Done chips must also stay clipped clear of Search.
        for (label in listOf("All")) {
            onAllNodesWithText(label).fetchSemanticsNodes().forEach { node ->
                assertTrue(node.boundsInRoot.right <= searchRect.left + 1f,
                    "chip '$label' clipped clear of Search button: chip=${node.boundsInRoot} search=$searchRect")
            }
        }
        onNodeWithContentDescription("Search messages").performClick()
        waitForIdle()
        assertTrue("Search" in did)
    }

    @Test
    fun `editing shows a resize handle under favourites that drags up and down to scale circles and space`() {
        val ui = io.nisfeb.talon.ui.InMemoryUiSettings().apply {
            setReach(io.nisfeb.talon.ui.ReachSettings(favourites = setOf("~wes", "~nec")))
        }
        home(
            ui = ui,
            seed = { messages().upsert(msg("~bus", "~bus/170141184506", "~bus", "first chat row", 1_000)) },
        ) {
            tapTab("DMs")
            shows("~nec")
            shows("first chat row", substring = true)
            // Handle stays hidden outside edit mode.
            assertTrue(onAllNodesWithContentDescription("Resize favourites").fetchSemanticsNodes().isEmpty())

            onNodeWithContentDescription("Edit folders").performClick()
            waitUntil(timeoutMillis = 5_000) {
                onAllNodesWithContentDescription("Resize favourites").fetchSemanticsNodes().isNotEmpty()
            }

            val handleBounds = onNodeWithContentDescription("Resize favourites").getUnclippedBoundsInRoot()
            val favBefore = onNodeWithText("~nec").getUnclippedBoundsInRoot()
            val chatBefore = onNodeWithText("first chat row", substring = true).getUnclippedBoundsInRoot()
            // Handle sits between the favourites area and the top of the chat list.
            assertTrue(handleBounds.top >= favBefore.bottom - 1.dp, "handle under favourites: handle=$handleBounds fav=$favBefore")
            assertTrue(handleBounds.bottom <= chatBefore.top + 1.dp, "handle above chat list: handle=$handleBounds chat=$chatBefore")

            // Drag handle down to grow favourites and push the chat list down.
            onNodeWithContentDescription("Resize favourites").performTouchInput {
                down(center)
                moveBy(Offset(0f, 30f))
                moveBy(Offset(0f, 30f))
                up()
            }
            waitForIdle()
            val grownSize = ui.favouritesSizeDp.value
            val favGrown = onNodeWithText("~nec").getUnclippedBoundsInRoot()
            val chatGrown = onNodeWithText("first chat row", substring = true).getUnclippedBoundsInRoot()
            assertTrue(grownSize > io.nisfeb.talon.ui.FAVOURITES_SIZE_DEFAULT_DP, "persisted larger size: $grownSize")
            assertTrue((favGrown.bottom - favGrown.top) > (favBefore.bottom - favBefore.top), "favourite tile grew vertically: $favBefore -> $favGrown")
            assertTrue((favGrown.right - favGrown.left) > (favBefore.right - favBefore.left), "favourite tile grew horizontally: $favBefore -> $favGrown")
            assertTrue(chatGrown.top > chatBefore.top, "chat list moved down: $chatBefore -> $chatGrown")

            // Drag handle up to shrink below default and pull the chat list up.
            onNodeWithContentDescription("Resize favourites").performTouchInput {
                down(center)
                moveBy(Offset(0f, -40f))
                moveBy(Offset(0f, -40f))
                moveBy(Offset(0f, -40f))
                up()
            }
            waitForIdle()
            val shrunkSize = ui.favouritesSizeDp.value
            val favShrunk = onNodeWithText("~nec").getUnclippedBoundsInRoot()
            val chatShrunk = onNodeWithText("first chat row", substring = true).getUnclippedBoundsInRoot()
            assertTrue(shrunkSize < io.nisfeb.talon.ui.FAVOURITES_SIZE_DEFAULT_DP, "persisted smaller size: $shrunkSize")
            assertTrue(shrunkSize >= io.nisfeb.talon.ui.FAVOURITES_SIZE_MIN_DP, "clamped at min: $shrunkSize")
            assertTrue((favShrunk.bottom - favShrunk.top) < (favBefore.bottom - favBefore.top), "favourite tile shrank: $favBefore -> $favShrunk")
            assertTrue(chatShrunk.top < chatBefore.top, "chat list moved up: $chatBefore -> $chatShrunk")

            // Leaving edit mode hides the handle while keeping the chosen size.
            onNodeWithContentDescription("Done editing").performClick()
            waitUntil(timeoutMillis = 5_000) {
                onAllNodesWithContentDescription("Resize favourites").fetchSemanticsNodes().isEmpty()
            }
            assertEquals(shrunkSize, ui.favouritesSizeDp.value)
        }
    }

    @Test
    fun `with no favourites, edit mode shows no favourites resize handle`() = home(seed = {}) {
        onNodeWithContentDescription("Edit folders").performClick()
        shows("+")
        assertTrue(onAllNodesWithContentDescription("Resize favourites").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun `persisted favourites size renders on mount and survives remount`() {
        val shown = androidx.compose.runtime.mutableStateOf(true)
        val ui = io.nisfeb.talon.ui.InMemoryUiSettings().apply {
            setReach(io.nisfeb.talon.ui.ReachSettings(favourites = setOf("~nec")))
            setFavouritesSizeDp(84f)
        }
        home(ui = ui, shown = shown, seed = {}) {
            shows("~nec")
            val mounted = onNodeWithText("~nec").getUnclippedBoundsInRoot()
            val widthDp = mounted.right - mounted.left
            // Tile width is avatarSize + 20.dp = 104.dp.
            assertTrue(widthDp >= 102.dp && widthDp <= 106.dp, "seeded 84dp avatar renders 104dp tile: $widthDp")

            // Clamp at max and reverse smoothly on drag.
            onNodeWithContentDescription("Edit folders").performClick()
            waitUntil(timeoutMillis = 5_000) {
                onAllNodesWithContentDescription("Resize favourites").fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithContentDescription("Resize favourites").performTouchInput {
                down(center)
                moveBy(Offset(0f, 80f))
                moveBy(Offset(0f, 80f))
                up()
            }
            waitForIdle()
            assertEquals(io.nisfeb.talon.ui.FAVOURITES_SIZE_MAX_DP, ui.favouritesSizeDp.value)

            // Unmount and remount: keeps 96dp size.
            runOnIdle { shown.value = false }
            waitForIdle()
            runOnIdle { shown.value = true }
            shows("~nec")
            val remounted = onNodeWithText("~nec").getUnclippedBoundsInRoot()
            val remountWidthDp = remounted.right - remounted.left
            assertTrue(remountWidthDp >= 114.dp && remountWidthDp <= 118.dp, "remounted 96dp avatar renders 116dp tile: $remountWidthDp")
        }
    }

    @Test
    fun `leaving mid-drag commits the resized favourites size without leaking drag state`() {
        val shown = androidx.compose.runtime.mutableStateOf(true)
        val ui = io.nisfeb.talon.ui.InMemoryUiSettings().apply {
            setReach(io.nisfeb.talon.ui.ReachSettings(favourites = setOf("~nec")))
        }
        home(ui = ui, shown = shown, seed = {}) {
            shows("~nec")
            onNodeWithContentDescription("Edit folders").performClick()
            waitUntil(timeoutMillis = 5_000) {
                onAllNodesWithContentDescription("Resize favourites").fetchSemanticsNodes().isNotEmpty()
            }
            // Start dragging down and leave composition before lifting the pointer.
            onNodeWithContentDescription("Resize favourites").performTouchInput {
                down(center)
                moveBy(Offset(0f, 25f))
                moveBy(Offset(0f, 25f))
            }
            waitForIdle()
            runOnIdle { shown.value = false }
            waitForIdle()
            assertTrue(
                ui.favouritesSizeDp.value > io.nisfeb.talon.ui.FAVOURITES_SIZE_DEFAULT_DP,
                "mid-drag unmount committed resized value: ${ui.favouritesSizeDp.value}",
            )
            // External update after remount still applies (resizingFavourites did not stay stuck true).
            runOnIdle { shown.value = true }
            shows("~nec")
            runOnIdle { ui.setFavouritesSizeDp(36f) }
            waitForIdle()
            val tile = onNodeWithText("~nec").getUnclippedBoundsInRoot()
            val tileWidth = tile.right - tile.left
            assertTrue(tileWidth >= 54.dp && tileWidth <= 58.dp, "external update applied after remount: $tileWidth")
        }
    }

    @Test
    fun `favourites resize handle exposes accessibility state and actions`() {
        val ui = io.nisfeb.talon.ui.InMemoryUiSettings().apply {
            setReach(io.nisfeb.talon.ui.ReachSettings(favourites = setOf("~nec")))
        }
        home(ui = ui, seed = {}) {
            shows("~nec")
            onNodeWithContentDescription("Edit folders").performClick()
            waitUntil(timeoutMillis = 5_000) {
                onAllNodesWithContentDescription("Resize favourites").fetchSemanticsNodes().isNotEmpty()
            }
            fun runAction(label: String) {
                val node = onNodeWithContentDescription("Resize favourites").fetchSemanticsNode()
                val action = node.config[androidx.compose.ui.semantics.SemanticsActions.CustomActions]
                    .first { it.label == label }
                runOnIdle { action.action() }
                waitForIdle()
            }
            assertEquals(
                "52 dp",
                onNodeWithContentDescription("Resize favourites").fetchSemanticsNode()
                    .config[androidx.compose.ui.semantics.SemanticsProperties.StateDescription],
            )
            runAction("Make favourites larger")
            assertEquals(60f, ui.favouritesSizeDp.value)
            assertEquals(
                "60 dp",
                onNodeWithContentDescription("Resize favourites").fetchSemanticsNode()
                    .config[androidx.compose.ui.semantics.SemanticsProperties.StateDescription],
            )
            runAction("Make favourites smaller")
            assertEquals(52f, ui.favouritesSizeDp.value)
            runAction("Make favourites smaller")
            assertEquals(44f, ui.favouritesSizeDp.value)
            runAction("Reset favourites size")
            assertEquals(io.nisfeb.talon.ui.FAVOURITES_SIZE_DEFAULT_DP, ui.favouritesSizeDp.value)
        }
    }

    @Test
    fun `creating a new folder from a group adds the group immediately and survives leaving mid-poke`() {
        val flag = "~darduc-mitfen/v12s6q7e"
        val shown = androidx.compose.runtime.mutableStateOf(true)
        home(
            synced = true,
            shown = shown,
            seed = {
                groups().upsertGroups(listOf(GroupEntity(flag, "Nisfeb Software", null)))
                groups().upsertChannelGroups(listOf(
                    ChannelGroupEntity("chat/~darduc-mitfen/v3l8bgc0", flag, title = "general"),
                ))
                messages().upsert(msg("chat/~darduc-mitfen/v3l8bgc0", "170141184506", "~darduc-mitfen", "welcome", 1_000))
            },
        ) { ship ->
            ship.holdPoke = 1_500L
            shows("Nisfeb Software")
            onNodeWithText("Nisfeb Software").performTouchInput { longClick() }
            shows("+ New folder")
            tap("+ New folder")
            shows("New folder")
            onNode(hasSetTextAction()).performTextInput("Talon")
            tap("Create")
            // Immediately while the folder poke is still held, the new folder row
            // in the sheet is already present AND checked (toggleable state On).
            waitUntil(timeoutMillis = 5_000) {
                onAllNodes(hasText("Talon") and isToggleable()).fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals(
                androidx.compose.ui.state.ToggleableState.On,
                onNode(hasText("Talon") and isToggleable()).fetchSemanticsNode()
                    .config[androidx.compose.ui.semantics.SemanticsProperties.ToggleableState],
                "group is immediately checked in the new folder before the poke completes",
            )
            // Leave the screen immediately while the folder poke is still held:
            // writes run on repo.pushScope so both DB rows and ship pokes complete.
            runOnIdle { shown.value = false }
            waitForIdle()
            waitUntil(timeoutMillis = 10_000) {
                ship.pokesTo("settings").any {
                    val s = it.json.toString()
                    "\"bucket-key\":\"folder-members\"" in s && flag in s
                }
            }
            // Return and open the new folder: Nisfeb Software is in the list.
            runOnIdle { shown.value = true }
            waitForIdle()
            tap("Talon")
            shows("Nisfeb Software")
        }
    }

    @Test
    fun `adding a group to an existing folder by tapping its name shows it in that folder`() {
        val flag = "~darduc-mitfen/v12s6q7e"
        val shown = androidx.compose.runtime.mutableStateOf(true)
        home(
            synced = true,
            shown = shown,
            seed = {
                folders().upsert(FolderEntity(id = 7L, name = "Talon", sortOrder = 0))
                groups().upsertGroups(listOf(GroupEntity(flag, "Nisfeb Software", null)))
                groups().upsertChannelGroups(listOf(
                    ChannelGroupEntity("chat/~darduc-mitfen/v3l8bgc0", flag, title = "general"),
                ))
                messages().upsert(msg("chat/~darduc-mitfen/v3l8bgc0", "170141184506", "~darduc-mitfen", "welcome", 1_000))
            },
        ) { ship ->
            ship.holdPoke = 300L
            tap("All")
            shows("Nisfeb Software")
            onNodeWithText("Nisfeb Software").performTouchInput { longClick() }
            shows("Group · Nisfeb Software")
            // Tap the toggleable folder row inside the sheet directly by semantics.
            onNode(hasText("Talon") and isToggleable()).performClick()
            // Leave mid-poke to prove repo.pushScope carries the write to the ship.
            runOnIdle { shown.value = false }
            waitForIdle()
            waitUntil(timeoutMillis = 5_000) {
                ship.pokesTo("settings").any {
                    val s = it.json.toString()
                    "\"bucket-key\":\"folder-members\"" in s && flag in s
                }
            }
            runOnIdle { shown.value = true }
            waitForIdle()
            tap("Talon")
            shows("Nisfeb Software")
        }
    }

    @Test
    fun `a quiet channel with no messages added to a folder still appears and opens on tap`() {
        val flag = "~darduc-mitfen/v12s6q7e"
        val quietChan = "chat/~darduc-mitfen/quiet"
        val shown = androidx.compose.runtime.mutableStateOf(true)
        home(
            synced = true,
            shown = shown,
            seed = {
                folders().upsert(FolderEntity(id = 7L, name = "Talon", sortOrder = 0))
                groups().upsertGroups(listOf(GroupEntity(flag, "Nisfeb Software", null)))
                groups().upsertChannelGroups(listOf(
                    ChannelGroupEntity("chat/~darduc-mitfen/v3l8bgc0", flag, title = "general"),
                    ChannelGroupEntity(quietChan, flag, title = "quiet"),
                ))
            },
        ) { ship ->
            tap("All")
            shows("Nisfeb Software")
            tap("Nisfeb Software")
            shows("quiet")
            onNodeWithText("quiet").performTouchInput { longClick() }
            shows("Nisfeb Software · quiet")
            onNode(hasText("Talon") and isToggleable()).performClick()
            waitUntil(timeoutMillis = 5_000) {
                ship.pokesTo("settings").any {
                    val s = it.json.toString()
                    "\"bucket-key\":\"folder-members\"" in s && quietChan in s
                }
            }
            // Close the sheet via remount and open the folder.
            runOnIdle { shown.value = false }
            waitForIdle()
            runOnIdle { shown.value = true }
            waitForIdle()
            tap("Talon")
            shows("Nisfeb Software · quiet")
            tap("Nisfeb Software · quiet")
            waitForIdle()
            assertEquals(listOf(quietChan), opened)
        }
    }

    // ---- Proposal 5: the group card takes the DM row's shape ----

    /** A group of four channels: [unread] on the first, our own words newest. */
    private fun fourChannels(flag: String, title: String, unread: Int, sentAt: Long = 4 * day): suspend AppDatabase.() -> Unit = {
        val host = flag.substringBefore('/')
        val slug = flag.substringAfter('/')
        groups().upsertGroups(listOf(GroupEntity(flag, title, null)))
        groups().upsertChannelGroups(listOf("general", "plans", "photos", "books").map {
            ChannelGroupEntity("chat/$host/$slug-$it", flag, title = it)
        })
        messages().upsert(msg("chat/$host/$slug-general", "170141184501", "~nec", "see you at 7", sentAt - day))
        messages().upsert(msg("chat/$host/$slug-plans", "170141184502", "~zod", "I will bring bread", sentAt))
        if (unread > 0) unreads().upsert(UnreadEntity("chat/$host/$slug-general", count = unread, notifyCount = 0, recencyMs = sentAt - day))
    }

    private fun ComposeUiTest.leaf(text: String) = onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
    /** The count's badge in the list: the lowest, where a chip above carries the same. */
    private fun ComposeUiTest.badge(count: Int) =
        onAllNodes(hasContentDescription("$count unread"), useUnmergedTree = true).fetchSemanticsNodes().map { it.boundsInRoot }.maxByOrNull { it.top }!!

    private val day = 86_400_000L
    private fun ComposeUiTest.card(title: String) = onNodeWithText(title).fetchSemanticsNode().boundsInRoot

    @Test
    fun `a group's name has the whole first line, with the time at the right`() = home(seed = fourChannels("~bus/garden", "The Garden", unread = 3)) {
        tapTab("Groups")
        shows("The Garden")
        val name = leaf("The Garden")
        val time = leaf(io.nisfeb.talon.util.formatMonthDay(4 * day))
        val card = card("The Garden")
        assertTrue(name.right <= time.left, "name $name then time $time")
        assertEquals(card.right - 16f * density.density, time.right, 1f, "the time ends at the card's content edge")
        // Nothing but the name and the time shares the name's line.
        val sameLine = onAllNodes(androidx.compose.ui.test.SemanticsMatcher("text on the name's line") {
            androidx.compose.ui.semantics.SemanticsProperties.Text in it.config &&
                (it.boundsInRoot.top + it.boundsInRoot.bottom) / 2f in name.top..name.bottom && it.boundsInRoot.left >= card.left && it.boundsInRoot.right <= card.right
        }, useUnmergedTree = true).fetchSemanticsNodes().flatMap { n -> n.config[androidx.compose.ui.semantics.SemanticsProperties.Text].map { it.text } }
        assertEquals(setOf("The Garden", io.nisfeb.talon.util.formatMonthDay(4 * day)), sameLine.toSet(), "line holds $sameLine")
        assertTrue(onAllNodesWithText("channels", substring = true, useUnmergedTree = true).fetchSemanticsNodes().none {
            it.boundsInRoot.top in (name.top - 2f)..(name.top + 2f)
        }, "the channel count is not on the name's line")
        assertTrue(badge(3).top > name.bottom - 2f, "the badge is below the name's line, not beside it")
    }

    @Test
    fun `the unread count sits under the time, in the same column for every card`() = home(seed = {
        fourChannels("~bus/garden", "The Garden", unread = 3)()
        fourChannels("~bus/hall", "The Hall", unread = 12, sentAt = 8 * day)()
        fourChannels("~bus/yard", "The Yard", unread = 0, sentAt = 6 * day)()
    }) {
        tapTab("Groups")
        shows("The Hall")
        shows("The Garden")
        shows("The Yard")
        val a = badge(3)
        val b = badge(12)
        assertEquals(b.right, a.right, 0.5f, "every badge ends in one column")
        assertEquals(card("The Garden").right - 16f * density.density, a.right, 1f, "and it is the time's column")
        assertTrue(a.top >= leaf("The Garden").bottom - 2f, "under the name's line")
        // Each card's time ends where its badge does.
        val times = onAllNodesWithText(io.nisfeb.talon.util.formatMonthDay(4 * day), useUnmergedTree = true).fetchSemanticsNodes()
        assertTrue(times.isNotEmpty() && times.all { kotlin.math.abs(it.boundsInRoot.right - a.right) <= 1f }, "times share the column")
    }

    @Test
    fun `"4 channels" is on the last line, next to what is new`() = home(seed = {
        fourChannels("~bus/garden", "The Garden", unread = 3)()
        fourChannels("~bus/yard", "The Yard", unread = 0, sentAt = 6 * day)()
        groups().upsertGroups(listOf(GroupEntity("~bus/solo", "The Solo", null)))
        groups().upsertChannelGroups(listOf(ChannelGroupEntity("chat/~bus/solo-one", "~bus/solo", title = "one")))
        messages().upsert(msg("chat/~bus/solo-one", "170141184509", "~bus", "alone here", 2_000))
    }) {
        tapTab("Groups")
        shows("The Yard")
        shows("The Solo")
        val channels = onAllNodesWithText("4 channels", useUnmergedTree = true).fetchSemanticsNodes().map { it.boundsInRoot }
        assertEquals(2, channels.size, "one per four-channel card")
        val news = leaf("New in general 3")
        val preview = onAllNodesWithText("You: I will bring bread", useUnmergedTree = true).fetchSemanticsNodes()
            .map { it.boundsInRoot }.filter { it.top < news.top }.maxByOrNull { it.top }!!
        val garden = channels.minByOrNull { kotlin.math.abs(it.top - news.top) }!!
        assertEquals(news.top, garden.top, 2f, "next to what is new")
        assertTrue(news.top >= preview.bottom - 1f, "both below the preview")
        // The group with nothing new has the count alone, below its preview.
        val yard = channels.first { it !== garden }
        assertTrue(yard.top > leaf("The Yard").bottom, "alone on the last line, below the name")
        assertEquals(2, onAllNodesWithText("You: I will bring bread", useUnmergedTree = true).fetchSemanticsNodes().size)
        assertTrue(onAllNodesWithText("1 channel", substring = true).fetchSemanticsNodes().isEmpty(), "a group of one channel has no such line")
    }

    @Test
    fun `the preview no longer ends in the time`() = home(seed = fourChannels("~bus/garden", "The Garden", unread = 0)) {
        tapTab("Groups")
        shows("You: I will bring bread")
        assertTrue(onAllNodesWithText(" · ", substring = true).fetchSemanticsNodes().isEmpty(), "no time hanging on the preview")
    }

    @Test
    fun `at 240dp the name is not squeezed out by the badge and the count`() = home(
        seed = fourChannels("~bus/garden", "The Riverside Garden Co-operative of Friends", unread = 12),
        paneWidth = 240.dp,
    ) {
        tapTab("Groups")
        shows("The Riverside", substring = true)
        val name = leaf("The Riverside Garden Co-operative of Friends")
        val time = leaf(io.nisfeb.talon.util.formatMonthDay(4 * day))
        val card = card("The Riverside Garden Co-operative of Friends")
        assertTrue(name.width >= 0.4f * card.width, "name $name in card $card")
        assertTrue(name.right <= time.left)
        val line = onAllNodesWithText("4 channels", useUnmergedTree = true).fetchSemanticsNodes().single().boundsInRoot
        val b = badge(12)
        assertTrue(line.left >= card.left && line.right <= card.right, "the count is inside the card")
        assertTrue(b.left >= card.left && b.right <= card.right, "the badge is inside the card")
    }

    @Test
    fun `at 1280dp with the info pane open the name is whole`() = home(
        seed = fourChannels("~bus/garden", "The Garden", unread = 12),
        paneWidth = 340.dp,
    ) {
        tapTab("Groups")
        shows("The Garden")
        val out = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        onNodeWithText("The Garden", useUnmergedTree = true).fetchSemanticsNode()
            .config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult].action!!.invoke(out)
        assertFalse(out.single().didOverflowWidth, "the name fits whole")
    }

    @Test
    fun `a screen reader hears the group, its unread and its channels`() = home(seed = fourChannels("~bus/garden", "The Garden", unread = 12)) {
        tapTab("Groups")
        shows("The Garden")
        val cfg = onNodeWithText("The Garden").fetchSemanticsNode().config
        val cd = androidx.compose.ui.semantics.SemanticsProperties.ContentDescription
        val tx = androidx.compose.ui.semantics.SemanticsProperties.Text
        val heard = (if (cd in cfg) cfg[cd] else emptyList()) + (if (tx in cfg) cfg[tx].map { it.text } else emptyList())
        assertEquals(1, heard.count { it == "12 unread" }, "$heard")
        assertEquals(1, heard.count { it == "4 channels" }, "$heard")
    }

    // ---- 5.2: channel rows and the tabs ----

    @Test
    fun `an unfolded channel has its time at the right and its count under it`() = home(seed = fourChannels("~bus/garden", "The Garden", unread = 2)) {
        tapTab("Groups")
        tap("The Garden")
        shows("general")
        val time = leaf(io.nisfeb.talon.util.formatMonthDay(3 * day))
        val count = badge(2)
        assertEquals(time.right, count.right, 1f, "the count is in the time's column")
        assertTrue(count.top >= time.bottom - 2f, "under the time")
        shows("nec: see you at 7", substring = true)
        // The tab's own "Groups · 2" is the only one.
        assertEquals(
            listOf("Groups · 2"),
            onAllNodesWithText(" · ", substring = true, useUnmergedTree = true).fetchSemanticsNodes()
                .flatMap { n -> n.config[SemanticsProperties.Text].map { it.text } },
            "no time in the preview line",
        )
    }

    @Test
    fun `the Groups and DMs tabs each carry their own count, and there is no Unread chip`() = home(seed = {
        garden()
        messages().upsert(msg("~bus", "~bus/170141184506", "~bus", "hello?", 1_000))
        unreads().upsert(UnreadEntity("~bus", count = 7, notifyCount = 0, recencyMs = 1_000))
    }) {
        // Both at once: a tab's count does not wait for the tab to be opened.
        shows("Groups · 2")
        shows("DMs · 7")
        onAllNodesWithText("Unread").assertCountEquals(0)
        tap("DMs · 7")
        shows("Groups · 2")
        // Read: the count goes, and the other tab's stays.
        runBlocking { db.unreads().upsert(UnreadEntity("~bus", count = 0, notifyCount = 0, recencyMs = 1_000)) }
        shows("DMs")
        shows("Groups · 2")
    }

    @Test
    fun `a tab's count leaves out a group since left, and stops at 99+`() = home(seed = {
        garden()
        messages().upsert(msg("chat/~old/ui-chat", "170141184502", "~old", "stale orphan", 2_000))
        unreads().upsert(UnreadEntity("chat/~old/ui-chat", count = 50, notifyCount = 0, recencyMs = 2_000))
        messages().upsert(msg("~bus", "~bus/170141184506", "~bus", "hello?", 1_000))
        unreads().upsert(UnreadEntity("~bus", count = 140, notifyCount = 0, recencyMs = 1_000))
    }) {
        shows("DMs · 99+")
        shows("Groups · 2")
    }

    @Test
    fun `the Threads tab keeps its own count`() = home(seed = {}, threadsTab = { androidx.compose.material3.Text("A followed thread") }, threadsUnread = 3) {
        shows("Threads · 3")
    }

    // ---- 5.3: the folder strip starts where it should ----

    private val fourFolders: suspend AppDatabase.() -> Unit = {
        listOf("Work", "Family", "Friends", "School").forEachIndexed { n, name ->
            folders().upsert(FolderEntity(id = n + 1L, name = name, sortOrder = n))
        }
    }

    // The strip anchors on the first visible chip by key. With no folder yet
    // that chip is All, so a chip inserted before it is scrolled off the left.
    @Test
    fun `Mentions arriving late does not scroll the strip`() = home(seed = {}, paneWidth = 240.dp, railShown = true) {
        shows("All")
        runBlocking {
            db.messages().upsert(msg("chat/~bus/talk", "170141184506", "~bus", "hey ~zod look at this", 2_000))
            db.unreads().upsert(UnreadEntity("chat/~bus/talk", count = 1, notifyCount = 1, recencyMs = 2_000))
        }
        shows("Mentions")
        waitForIdle()
        Thread.sleep(300)
        waitForIdle()
        val b = onNodeWithText("Mentions").fetchSemanticsNode().boundsInRoot
        assertTrue(b.left >= 0f, "the Mentions chip is whole, not scrolled off to the left: $b")
    }

    @Test
    fun `a strip the owner has scrolled stays put when Mentions arrives`() = home(seed = fourFolders, paneWidth = 240.dp, railShown = true) {
        shows("Work")
        repeat(2) {
            onRoot().performTouchInput {
                val y = 70.dp.toPx()
                swipe(start = Offset(220.dp.toPx(), y), end = Offset(20.dp.toPx(), y))
            }
            waitForIdle()
        }
        val names = listOf("Work", "Family", "Friends", "School")
        fun composed() = names.filter { onAllNodesWithText(it).fetchSemanticsNodes().isNotEmpty() }
        val before = composed()
        assertTrue("Work" !in before, "the owner scrolled the strip: $before")
        runBlocking {
            db.messages().upsert(msg("chat/~bus/talk", "170141184506", "~bus", "hey ~zod look at this", 1_000))
            db.unreads().upsert(UnreadEntity("chat/~bus/talk", count = 2, notifyCount = 2, recencyMs = 1_000))
        }
        waitUntil(timeoutMillis = 20_000) { onAllNodes(hasContentDescription("2 unread")).fetchSemanticsNodes().isNotEmpty() || onAllNodesWithText("Mentions").fetchSemanticsNodes().isNotEmpty() }
        waitForIdle()
        Thread.sleep(300)
        waitForIdle()
        assertEquals(before, composed(), "the strip is where the owner left it")
    }

    @Test
    fun `Mentions leaving does not strand the strip`() = home(seed = {
        messages().upsert(msg("chat/~bus/talk", "170141184506", "~bus", "hey ~zod look at this", 1_000))
        unreads().upsert(UnreadEntity("chat/~bus/talk", count = 2, notifyCount = 2, recencyMs = 1_000))
    }, paneWidth = 240.dp, railShown = true) {
        shows("Mentions")
        runBlocking { db.unreads().upsert(UnreadEntity("chat/~bus/talk", count = 0, notifyCount = 0, recencyMs = 1_000)) }
        waitUntil(timeoutMillis = 20_000) { onAllNodesWithText("Mentions").fetchSemanticsNodes().isEmpty() }
        waitForIdle()
        Thread.sleep(300)
        waitForIdle()
        val all = onNodeWithText("All").fetchSemanticsNode().boundsInRoot
        assertTrue(all.left >= 0f, "All is in view: $all")
    }

    @Test
    fun `at 240dp creating a folder still reveals the new chip`() = home(seed = fourFolders, synced = true, paneWidth = 240.dp, railShown = true) {
        shows("Work")
        repeat(4) {
            onRoot().performTouchInput {
                val y = 70.dp.toPx()
                swipe(start = Offset(220.dp.toPx(), y), end = Offset(20.dp.toPx(), y))
            }
            waitForIdle()
        }
        onNodeWithContentDescription("Edit folders").performClick()
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("+").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithText("+").performClick()
        shows("New folder")
        onNode(hasSetTextAction() and hasText("Name")).performTextInput("Garden")
        onNodeWithText("Create").performClick()
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Garden").fetchSemanticsNodes().isNotEmpty() }
        waitForIdle()
        val chip = onNodeWithText("Garden").fetchSemanticsNode().boundsInRoot
        assertTrue(chip.left >= 0f && chip.right <= 240f * density.density, "the new chip is in view: $chip")
    }
}
