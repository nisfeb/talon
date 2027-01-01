package io.nisfeb.talon.ui

import io.nisfeb.talon.ui.theme.talonColors
import io.nisfeb.talon.ui.theme.selectedTint
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onRoot
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.rightClick
import kotlinx.coroutines.flow.first
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.nisfeb.talon.compose.App
import io.nisfeb.talon.data.AppDatabase
import io.nisfeb.talon.data.MessageEntity
import io.nisfeb.talon.update.NoopUpdateInstallerHook
import io.nisfeb.talon.update.StaticUpdateRuntime
import io.nisfeb.talon.update.UpdateState
import io.nisfeb.talon.urbit.FakeAiSettings
import io.nisfeb.talon.urbit.FakeShip
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import androidx.compose.ui.platform.LocalPlatformWindowInsets
import androidx.compose.ui.platform.PlatformInsets
import androidx.compose.ui.platform.PlatformWindowInsets
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import io.nisfeb.talon.ai.AiSettings
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.performTextReplacement
import io.ktor.client.engine.mock.respond
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * The whole desktop app against a [FakeShip]: getting into a section and,
 * above all, out of it again. Sections shipped stuck more than once
 * (CLAUDE.md, rule 7).
 */
@OptIn(ExperimentalTestApi::class, androidx.compose.ui.InternalComposeUiApi::class)
class AppShellTest {

    private fun app(
        seed: suspend AppDatabase.() -> Unit = {},
        ai: FakeAiSettings = FakeAiSettings(),
        ui: UiSettings = InMemoryUiSettings(initialRailVisibility = RailItem.entries.associateWith { true }),
        // The test window is 1024dp wide: Modifier.size clamps anything
        // wider to that, so 1200 here is really 1024.
        width: androidx.compose.ui.unit.Dp = 1200.dp,
        /** The window's width where a test resizes it; [width] otherwise. */
        window: (() -> androidx.compose.ui.unit.Dp)? = null,
        /** Below 1 fits more dp in the test window: 0.8 makes it 1280dp wide. */
        density: Float = 1f,
        /** The ship as it is before the app first asks it anything. */
        setup: FakeShip.() -> Unit = {},
        /** Media for 1:1 calls; null keeps calls dark, as on a platform without them. */
        calls: io.nisfeb.talon.call.CallEngineProvider? = null,
        /** The saved ships; the fake ship's own, ~zod alone, by default. */
        sessions: ((FakeShip) -> io.nisfeb.talon.urbit.SessionStore)? = null,
        relay: io.nisfeb.talon.notify.RelaySettings = io.nisfeb.talon.notify.InMemoryRelaySettings(),
        drafts: DraftStore = InMemoryDraftStore(),
        theme: io.nisfeb.talon.ui.theme.ThemePreference = io.nisfeb.talon.ui.theme.InMemoryThemePreference(),
        notifier: io.nisfeb.talon.notify.Notifier = io.nisfeb.talon.notify.NoopNotifier,
        /** How soon the chat list's sync status says something is wrong. */
        sync: io.nisfeb.talon.ui.SyncThresholds = io.nisfeb.talon.ui.SyncThresholds(),
        audioDevices: io.nisfeb.talon.call.AudioDevices = io.nisfeb.talon.call.AudioDevices.Noop,
        videoDevices: io.nisfeb.talon.call.VideoDevices = io.nisfeb.talon.call.VideoDevices.Noop,
        /** Grubbery's stock apps added on the way in; off, so other tests' ships hear nothing of it. */
        defaultApps: Boolean = false,
        /** Whether the app is in front, as a phone's lifecycle says; null for always, as before. */
        foreground: kotlinx.coroutines.flow.Flow<Boolean>? = null,
        /** Platform background loop scheduler wired into App(). */
        loopScheduler: io.nisfeb.talon.ai.LoopScheduler = io.nisfeb.talon.ai.LoopScheduler.Noop,
        /** Optional hook invoked with each created ship DB so tests can inspect rows directly. */
        onDb: ((AppDatabase) -> Unit)? = null,
        /** Optional %settings sync factory (matching Main.kt); null keeps other shell tests silent on settings. */
        createSettingsSync: ((AppDatabase) -> io.nisfeb.talon.urbit.SettingsSync)? = null,
        /** Optional per-ship UiSettings factory (matching Main.kt) for tests that exercise Room-backed railVisibility. */
        createUiSettings: ((AppDatabase, CoroutineScope) -> UiSettings)? = null,
        /** Wait for the home list before entering [block]; false when cold-start lands directly in a section. */
        waitForHome: Boolean = true,
        /** Optional fake dictation / speech engines injected into [rememberHostVoice] for end-to-end voice tests. */
        dictation: Dictation? = null,
        speech: Speech? = null,
        /** Optional custom UriHandler for verifying external URIs (e.g. `sms:` / `mailto:`) through real App() wiring. */
        uriHandler: androidx.compose.ui.platform.UriHandler? = null,
        /** The on-screen keyboard's height, over a phone's status and gesture bars; null for a desktop's none. */
        keyboard: (() -> androidx.compose.ui.unit.Dp)? = null,
        block: ComposeUiTest.(FakeShip) -> Unit,
    ) {
        val tmp = createTempDirectory(prefix = "talon-app-").toFile()
        // The chat list's snapshot is per ship and outlives a test, list
        // state and all. Every test here is ~zod, as other classes are, and
        // one left behind by a class run before this one broke the first
        // test's opening frame ("pending composition has not been
        // applied"), only in the full suite. HomeListTest does the same.
        io.nisfeb.talon.ui.screens.forgetHomeListSnapshot("~zod")
        // And each chat's rows, kept the same way: another test's "hello
        // there" under this one's id opened this test's chat.
        io.nisfeb.talon.ui.screens.forgetChatRowsSnapshot()
        // Hosts' answers for references outside this ship's groups are kept a session: another test's are not this one's.
        io.nisfeb.talon.ui.OutsideCites.clear()
        // App sets Coil's one image loader, which refuses once anything has
        // used Coil: a chat test's pictures run first in the same JVM failed
        // every test here (2026-11-08). AnimatedGifTest does the same.
        coil3.SingletonImageLoader.reset()
        // A ship with nothing yet: an empty feed and no invites, which is
        // not the same as one that does not answer.
        val ship = FakeShip("~zod").apply {
            scries["activity/v6/feed/init/30"] = """{"all":[]}"""
            scries["groups-ui/v7/init"] = """{"foreigns":{}}"""
            setup()
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val store = sessions?.invoke(ship) ?: ship.session
        try {
            runComposeUiTest {
                setContent {
                    androidx.compose.runtime.CompositionLocalProvider(
                        androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(density),
                    ) {
                    Box(Modifier.size(width = window?.invoke() ?: width, height = 800.dp)) {
                        val defaultUriHandler = androidx.compose.ui.platform.LocalUriHandler.current
                        androidx.compose.runtime.CompositionLocalProvider(
                            io.nisfeb.talon.ui.LocalSyncThresholds provides sync,
                            io.nisfeb.talon.ui.LocalDictation provides dictation,
                            io.nisfeb.talon.ui.LocalSpeech provides speech,
                            androidx.compose.ui.platform.LocalUriHandler provides (uriHandler ?: defaultUriHandler),
                            LocalPlatformWindowInsets provides (keyboard?.let { phoneInsets(density, it) } ?: LocalPlatformWindowInsets.current),
                        ) {
                        App(
                            http = ship.http,
                            sessionStore = store,
                            installDefaultApps = defaultApps,
                            aiSettings = ai,
                            themePreference = theme,
                            createDb = { key ->
                                Room.databaseBuilder<AppDatabase>(File(tmp, "$key.db").absolutePath)
                                    .setDriver(BundledSQLiteDriver())
                                    .fallbackToDestructiveMigration(dropAllTables = true)
                                    .build().also { db ->
                                        runBlocking { db.seed() }
                                        onDb?.invoke(db)
                                    }
                            },
                            drafts = drafts,
                            relaySettings = relay,
                            updateState = UpdateState(scope, StaticUpdateRuntime(), NoopUpdateInstallerHook()),
                            createUiSettings = { db -> createUiSettings?.invoke(db, scope) ?: ui },
                            createSettingsSync = createSettingsSync,
                            callEngineProvider = calls,
                            notifier = notifier,
                            audioDevices = audioDevices,
                            videoDevices = videoDevices,
                            appForeground = foreground,
                            loopScheduler = loopScheduler,
                        )
                        }
                    }
                    }
                }
                if (waitForHome) {
                    waitUntil(timeoutMillis = 10_000) {
                        onAllNodesWithContentDescription("New message").fetchSemanticsNodes().isNotEmpty()
                    }
                }
                dumpingScreenOnFailure(ship) { block(ship) }
            }
        } finally {
            scope.cancel()
            // The app closes its databases itself, two seconds after it
            // goes, so work still in flight can finish. Closing them here
            // too pulled SQLite out from under a running query, and deleting
            // the files at once did the same: a read in those two seconds
            // could not open them (SQLite 14), failing the NEXT test with
            // "uncaught exceptions before the test started" (CI, 2026-10-07).
            io.nisfeb.talon.urbit.OpenTalonLinkRequests.clear()
            Thread { Thread.sleep(5_000); tmp.deleteRecursively() }.apply { isDaemon = true }.start()
        }
    }

    private fun phoneInsets(density: Float, keyboard: () -> androidx.compose.ui.unit.Dp) = object : PlatformWindowInsets {
        private fun px(dp: androidx.compose.ui.unit.Dp) = (dp.value * density).toInt()
        override val statusBars = PlatformInsets(top = px(40.dp))
        override val navigationBars = PlatformInsets(bottom = px(24.dp))
        override val systemBars = PlatformInsets(top = px(40.dp), bottom = px(24.dp))
        override val ime get() = PlatformInsets(bottom = px(keyboard()))
    }

    private fun ComposeUiTest.present(description: String) =
        onAllNodesWithContentDescription(description).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.showing(text: String) =
        onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.home() = waitUntil(timeoutMillis = 20_000) { present("New message") && present("Chats") }

    @Test
    fun `a chosen folder tab is a tint, and New message is still solid`() = app {
        fun fillLeftOf(node: androidx.compose.ui.test.SemanticsNodeInteraction): androidx.compose.ui.graphics.Color {
            val img = node.captureToImage().toPixelMap()
            return img[5, img.height / 2]
        }
        val solid = fillLeftOf(onNodeWithContentDescription("New message"))
        val chosen = fillLeftOf(onNodeWithText("All"))
        val scheme = listOf(false, true).map(::talonColors).singleOrNull { it.primary == solid }
        assertTrue(scheme != null, "New message is the solid accent, got $solid")
        val tint = scheme.selectedTint()
        assertTrue(
            kotlin.math.abs(tint.red - chosen.red) < 0.012f && kotlin.math.abs(tint.green - chosen.green) < 0.012f && kotlin.math.abs(tint.blue - chosen.blue) < 0.012f,
            "All is the tint $tint, got $chosen",
        )
    }

    @Test
    fun `an unread group's news line reads on its card`() = app(seed = {
        groups().upsertGroups(listOf(io.nisfeb.talon.data.GroupEntity("~bus/crew", "The Crew", null)))
        groups().upsertChannelGroups(listOf("general", "random").map { io.nisfeb.talon.data.ChannelGroupEntity("chat/~bus/$it", "~bus/crew", title = it) })
        messages().upsert(MessageEntity("chat/~bus/general", "170141184501", "~bus", 99_000, """[{"inline":["hello"]}]""", "/chat"))
        unreads().upsert(io.nisfeb.talon.data.UnreadEntity("chat/~bus/general", count = 2, notifyCount = 0, recencyMs = 99_000))
    }, theme = io.nisfeb.talon.ui.theme.InMemoryThemePreference(io.nisfeb.talon.ui.theme.ThemePreference.Mode.Light)) {
        waitUntil(timeoutMillis = 20_000) { showing("New in general 2") }
        val news = onNodeWithText("New in general 2", useUnmergedTree = true)
        val card = news.captureToImage().toPixelMap()[0, 0]
        val text = news.textColour()
        assertTrue(contrast(text, card) >= 4.5f, "news $text on $card is ${contrast(text, card)}:1")
        assertEquals(talonColors(false).surface, card, "this test means the light theme")
    }

    // The list fills after its first frame, and Mentions is put in before All.
    // A narrow strip stays anchored on All and hid the left of it.
    @Test
    fun `the Mentions chip is whole when it arrives on a narrow folder strip`() = app(density = 0.8f, seed = {
        messages().upsert(MessageEntity("chat/~nec/talk", "170141184501", "~nec", 99_000, """[{"inline":["hey ~zod"]}]""", "/chat"))
        unreads().upsert(io.nisfeb.talon.data.UnreadEntity("chat/~nec/talk", count = 15, notifyCount = 15, recencyMs = 99_000))
    }) {
        waitUntil(timeoutMillis = 20_000) { showing("Mentions") }
        waitForIdle()
        val chip = onAllNodesWithText("Mentions", useUnmergedTree = true).onFirst().fetchSemanticsNode()
        assertEquals(chip.size.width.toFloat(), chip.boundsInRoot.width, 0.5f, "the word is not cut at the strip's edge")
    }

    @Test
    fun `the Groups and DMs counts add up to the sidebar's Chats badge, with a muted chat, a blocked one and a group`() = app(
        seed = {
            groups().upsertGroups(listOf(io.nisfeb.talon.data.GroupEntity("~bus/crew", "The Crew", null)))
            groups().upsertChannelGroups(listOf("general", "random").map { io.nisfeb.talon.data.ChannelGroupEntity("chat/~bus/$it", "~bus/crew", title = it) })
            suspend fun say(whom: String, author: String, at: Long, unread: Int) {
                messages().upsert(MessageEntity(whom, "$at", author, at, """[{"inline":["hello"]}]""", "/chat"))
                unreads().upsert(io.nisfeb.talon.data.UnreadEntity(whom, count = unread, notifyCount = 0, recencyMs = at))
            }
            say("~nec", "~nec", 90_000, 2)
            // Muted: its own notifications are off, its unread still counts.
            say("~wes", "~wes", 91_000, 3)
            notifyPrefs().upsert(io.nisfeb.talon.data.NotifyPreferenceEntity("~wes", io.nisfeb.talon.data.NotifyLevel.NONE))
            // Blocked: the author is on the ship's blocked list.
            say("~dev", "~dev", 92_000, 4)
            say("chat/~bus/general", "~bus", 93_000, 5)
            say("chat/~bus/random", "~bus", 94_000, 6)
        },
        setup = { scries["chat/blocked"] = """["~dev"]""" },
    ) {
        waitUntil(timeoutMillis = 20_000) { showing("New in ") }
        val said = Regex("(\\d+) unread")
        fun androidx.compose.ui.semantics.SemanticsNode.cd() =
            if (androidx.compose.ui.semantics.SemanticsProperties.ContentDescription in config) config[androidx.compose.ui.semantics.SemanticsProperties.ContentDescription] else emptyList()
        fun numbers(node: androidx.compose.ui.semantics.SemanticsNode) =
            (node.cd() +
                node.children.flatMap { it.cd() })
                .mapNotNull { said.find(it)?.groupValues?.get(1)?.toInt() }
        waitUntil(timeoutMillis = 5_000) { showing("Groups · 11") && showing("DMs · 9") }
        val side = onAllNodes(androidx.compose.ui.test.hasContentDescription("Chats, ", substring = true))
            .fetchSemanticsNodes().flatMap(::numbers)
        assertEquals(listOf(20), side.distinct(), "the sidebar's Chats badge is the two tabs' sum")
    }

    /** The node of [item] on the sidebar: its label, or its icon where only icons show. */
    private fun ComposeUiTest.chosen(item: String) =
        onAllNodes(androidx.compose.ui.test.hasContentDescription(item, substring = true) and isSelected())
            .fetchSemanticsNodes().isNotEmpty()

    @Test
    fun `every section keeps the sidebar, marks its own row, and needs no back arrow`() = app {
        for ((item, marker) in listOf(
            "My profile" to "Nothing here yet",
            "Moderation" to "Moderation",
            "Invites" to "No pending invites",
            "Orrery" to "Orrery isn't enabled yet",
            "Assistant" to "Set up AI to use Assistant",
            "Settings" to "Appearance",
        )) {
            onNodeWithContentDescription(item).performClick()
            waitUntil(timeoutMillis = 5_000) { showing(marker) && chosen(item) }
            assertTrue(present("Chats") && !chosen("Chats"), "$item keeps the sidebar, and is the only one marked")
            assertTrue(!present("Back"), "$item needs no back arrow: the sidebar leaves it")
            press(Key.Escape)
            home()
            assertTrue(!showing(marker), "Escape leaves $item")
            assertTrue(chosen("Chats"), "and the list is marked again")
        }
        for (tab in listOf("Home", "Mail", "Calendar", "Tasks", "Statuses", "Bookmarks", "Activity")) {
            // The page may have a Tasks of its own: the sidebar's comes first.
            onAllNodesWithContentDescription(tab)[0].performClick()
            waitUntil(timeoutMillis = 5_000) { chosen(tab) }
            assertTrue(present("Chats") && !present("Back"), "$tab is left by the sidebar")
        }
        // From one section straight to another, with nothing closed between.
        onAllNodesWithContentDescription("Settings")[0].performClick()
        waitUntil(timeoutMillis = 5_000) { showing("Appearance") }
        onAllNodesWithContentDescription("Invites")[0].performClick()
        waitUntil(timeoutMillis = 5_000) { showing("No pending invites") && !showing("Appearance") }
        onAllNodesWithContentDescription("Chats")[0].performClick()
        home()
    }

    // Off the sidebar by default, so the sidebar cannot be the way back.
    @Test
    fun `a section opened from the list's More menu has its own way back`() = app(
        ui = InMemoryUiSettings(initialRailVisibility = RailItem.entries.associateWith { it == RailItem.Chats }),
    ) {
        for ((item, marker) in listOf(
            "Moderation" to "Moderation",
            "Orrery" to "Orrery isn't enabled yet",
            "Assistant" to "Set up AI to use Assistant",
            "Home" to "Set a location",
            "Mail" to "Mail runs in Grubbery",
            "Calendar" to "The Today widget on the home page can install it.",
        )) {
            onNodeWithContentDescription("More").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
            waitUntil(timeoutMillis = 20_000) { showing("People & sidebar") }
            onNodeWithText(item).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
            waitUntil(timeoutMillis = 5_000) { showing(marker) && !showing("People & sidebar") }
            assertTrue(present("Back"), "$item needs a way back: it is not on the sidebar")
            onNodeWithContentDescription("Back").performClick()
            home()
            waitUntil(timeoutMillis = 5_000) { !showing(marker) }
        }
    }

    @Test
    fun `what is not on the menu keeps the sidebar and its own way back`() = app {
        onNodeWithContentDescription("New message").performClick()
        waitUntil(timeoutMillis = 5_000) { present("Back") }
        assertTrue(present("Settings") && !chosen("Chats"), "New message: beside the sidebar, with nothing marked")
        onNodeWithContentDescription("Back").performClick()
        home()
    }

    /**
     * A tab of the bottom bar, or a tile or row of its More sheet: words,
     * not an icon's name. The last on screen, as the bar is under the
     * section and the sheet over both, and a section may say the same word.
     */
    private fun ComposeUiTest.tap(text: String) {
        waitUntil(timeoutMillis = 10_000) { onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        onAllNodesWithText(text).onLast().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
    }

    private fun ComposeUiTest.barShown() =
        onAllNodes(hasText("More") and isSelectable()).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.onBar(text: String) =
        onAllNodes(hasText(text) and isSelectable()).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun `on a node without Mail the bar moves the next place up, and More still offers Mail`() = app(width = 600.dp) {
        waitUntil(timeoutMillis = 10_000) { barShown() && onBar("Tasks") }
        assertTrue(!onBar("Mail"))
        tap("More")
        waitUntil(timeoutMillis = 5_000) { showing("Edit menu") }
        tap("Mail")
        waitUntil(timeoutMillis = 5_000) { showing("Mail runs in Grubbery") && !showing("Edit menu") }
        onNodeWithContentDescription("Back").performClick()
        waitUntil(timeoutMillis = 5_000) { present("New message") }
    }

    @Test
    fun `a node that does not answer for Mail keeps its place on the bar`() {
        val asked = java.util.concurrent.atomic.AtomicInteger()
        app(width = 600.dp, setup = {
            externalHttp = { req ->
                if (!req.url.encodedPath.startsWith("/apps/auspex")) null
                else respond("", io.ktor.http.HttpStatusCode.BadGateway).also { asked.incrementAndGet() }
            }
        }) {
            waitUntil(timeoutMillis = 10_000) { asked.get() > 0 }
            Thread.sleep(1_000)
            waitForIdle()
            assertTrue(onBar("Mail") && !onBar("Tasks"), "no answer is not an absent app")
            tap("Mail")
            waitUntil(timeoutMillis = 5_000) { !present("New message") }
            assertTrue(!present("Back"), "the bar is the way out of Mail")
        }
    }

    @Test
    fun `a phone switches its first four places from the bar, and the rest from More`() = app(width = 600.dp) {
        waitUntil(timeoutMillis = 5_000) { barShown() }
        tap("Calendar")
        waitUntil(timeoutMillis = 5_000) { showing("The Today widget on the home page can install it.") }
        assertTrue(!present("Back") && barShown(), "the bar is the way out of the calendar")
        tap("Home")
        waitUntil(timeoutMillis = 5_000) { showing("Set a location") }
        tap("Chats")
        waitUntil(timeoutMillis = 5_000) { present("New message") }

        // The rest open from More, keep the bar, and have a back arrow.
        for ((item, marker) in listOf("Orrery" to "Orrery isn't enabled yet", "Invites" to "No pending invites", "Settings" to "Appearance")) {
            tap("More")
            waitUntil(timeoutMillis = 5_000) { showing("Edit menu") }
            tap(item)
            waitUntil(timeoutMillis = 5_000) { showing(marker) && !showing("Edit menu") }
            assertTrue(barShown(), "$item keeps the bar")
            assertTrue(onAllNodes(hasText("More") and isSelected()).fetchSemanticsNodes().isNotEmpty(), "More is marked for $item")
            onNodeWithContentDescription("Back").performClick()
            waitUntil(timeoutMillis = 5_000) { present("New message") && !showing(marker) }
        }
        // And straight from one of them to a tab.
        tap("More")
        waitUntil(timeoutMillis = 5_000) { showing("Edit menu") }
        tap("Settings")
        waitUntil(timeoutMillis = 5_000) { showing("Appearance") }
        tap("Chats")
        waitUntil(timeoutMillis = 5_000) { present("New message") && !showing("Appearance") }
    }

    @Test
    fun `the bar goes inside a chat, and comes back with the list`() = app(width = 600.dp, seed = {
        messages().upsert(MessageEntity("~bus", "~bus/170141184506", "~bus", 1_000, """[{"inline":["hello there"]}]""", "/chat"))
    }) {
        waitUntil(timeoutMillis = 5_000) { barShown() }
        onNodeWithText("DMs").performClick()
        waitUntil(timeoutMillis = 5_000) { showing("hello there") }
        onNodeWithText("~bus").performClick()
        waitUntil(timeoutMillis = 5_000) { present("Message actions") }
        assertTrue(!barShown(), "a chat has the whole phone")
        onNodeWithContentDescription("Back").performClick()
        waitUntil(timeoutMillis = 5_000) { present("New message") && barShown() }
    }

    @Test
    fun `Contacts, from More, keeps its way back`() = app(width = 600.dp) {
        tap("More")
        waitUntil(timeoutMillis = 5_000) { showing("Edit menu") }
        tap("Contacts")
        waitUntil(timeoutMillis = 5_000) { !present("New message") && present("Back") }
        onNodeWithContentDescription("Back").performClick()
        waitUntil(timeoutMillis = 5_000) { present("New message") }
    }

    // Settings opened from another screen lands on the page that screen
    // asked for, at a phone's width and a desktop's. The Android shell
    // and the top-up and local-ship ways in are not driven here: they
    // set the same settingsStart, and SettingsDeepLinkGuardTest pins that.
    private fun ComposeUiTest.openPlace(name: String) {
        if (present(name)) onNodeWithContentDescription(name).performClick() else { tap("More"); tap(name) }
    }

    @Test
    fun `the assistant's key prompt opens Settings on AI`() {
        for (w in listOf(390.dp, 1200.dp)) app(width = w) {
            openPlace("Assistant")
            waitUntil(timeoutMillis = 5_000) { showing("Choose a model") }
            tap("Choose a model")
            waitUntil(timeoutMillis = 5_000) { showing("Manage models in Armillary") }
            assertTrue(!showing("Density") && !showing("Enable Groundwire Assistant"), "AI, not Appearance or Assistant, at $w")
        }
    }

    // The keyboard rose over the field being typed in.
    @Test
    fun `the assistant's field rises with the keyboard, and comes back down`() {
        var keyboard by mutableStateOf(0.dp)
        app(
            width = 390.dp, keyboard = { keyboard },
            ai = FakeAiSettings(AiSettings.Config(provider = AiSettings.Provider.Custom, apiKey = "k", model = "m", baseUrl = "http://127.0.0.1:1", agentEnabled = true)),
        ) {
            openPlace("Assistant")
            waitUntil(timeoutMillis = 5_000) { onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
            fun bottom() = onNode(hasSetTextAction()).getUnclippedBoundsInRoot().bottom
            val down = bottom()
            assertTrue(barShown())
            onNode(hasSetTextAction()).performClick()
            keyboard = 300.dp
            waitForIdle()
            assertTrue(!barShown(), "the bar makes way")
            assertTrue(bottom() <= 500.dp, "the field is above the keyboard, whose top is at 500: ${bottom()}")
            assertTrue(bottom() > 420.dp, "and sits on it, with no gap: ${bottom()}")
            keyboard = 0.dp
            waitForIdle()
            assertEquals(down, bottom())
        }
    }

    @Test
    fun `Orrery's set-up prompt opens Settings on Assistant`() {
        for (w in listOf(390.dp, 1200.dp)) app(width = w) {
            openPlace("Orrery")
            waitUntil(timeoutMillis = 5_000) { showing("Turn on Orrery") }
            tap("Turn on Orrery")
            waitUntil(timeoutMillis = 5_000) { showing("Turning it on lets:") }
            assertTrue(!showing("Density"), "not Appearance, at $w")
        }
    }

    // Settings is not one of the bar's four places, so its list keeps its
    // arrow (out of Settings) and a page's arrow goes to the list.
    @Test
    fun `on a phone Settings opens on its list, a page's arrow goes to it, and the list's leaves`() = app(width = 390.dp) {
        openPlace("Settings")
        waitUntil(timeoutMillis = 5_000) { showing("Always on") }
        tap("Appearance")
        waitUntil(timeoutMillis = 5_000) { showing("Density") }
        assertTrue(present("Back"), "a page goes back to the list")
        onNodeWithContentDescription("Back").performClick()
        waitUntil(timeoutMillis = 5_000) { showing("Always on") }
        onNodeWithContentDescription("Back").performClick()
        waitUntil(timeoutMillis = 5_000) { !showing("Always on") }
    }

    @Test
    fun `a deep link opens the page, and Back goes to the list, not out of Settings`() = app(width = 390.dp) {
        openPlace("Assistant")
        waitUntil(timeoutMillis = 5_000) { showing("Choose a model") }
        tap("Choose a model")
        waitUntil(timeoutMillis = 5_000) { showing("Manage models in Armillary") }
        onNodeWithContentDescription("Back").performClick()
        waitUntil(timeoutMillis = 5_000) { showing("Always on") }
        assertTrue(!present("New message"), "still in Settings")
    }

    @Test
    fun `Settings opened from the menu afterwards does not remember the earlier page`() {
        for (w in listOf(390.dp, 1200.dp)) app(width = w) {
            openPlace("Orrery")
            waitUntil(timeoutMillis = 5_000) { showing("Turn on Orrery") }
            tap("Turn on Orrery")
            waitUntil(timeoutMillis = 5_000) { showing("Turning it on lets:") }
            openPlace("Chats")
            waitUntil(timeoutMillis = 5_000) { present("New message") }
            openPlace("Settings")
            waitUntil(timeoutMillis = 5_000) { (if (w < 720.dp) showing("Always on") else showing("Density")) }
            assertTrue(!showing("Turning it on lets:"), "the earlier page is gone, at $w")
        }
    }

    @Test
    fun `a phone's tabs are the ones chosen in Edit menu, and the others are behind More`() = app(width = 600.dp) {
        fun tab(label: String) {
            onNode(hasScrollAction()).performScrollToNode(hasText(label))
            onNodeWithContentDescription("$label: bottom tab").performClick()
        }
        waitUntil(timeoutMillis = 10_000) { onBar("Calendar") && onBar("Tasks") }
        tap("More")
        waitUntil(timeoutMillis = 5_000) { showing("Edit menu") }
        assertTrue(!onBar("Bookmarks") && showing("Bookmarks"), "Bookmarks starts behind More")
        tap("Edit menu")
        waitUntil(timeoutMillis = 5_000) { present("Calendar: bottom tab") }
        tab("Calendar")
        waitUntil(timeoutMillis = 5_000) { !onBar("Calendar") }
        tab("Bookmarks")
        waitUntil(timeoutMillis = 5_000) { onBar("Bookmarks") }
        assertTrue(onBar("Home") && onBar("Chats") && onBar("Tasks"), "the others stay")
        // Calendar is behind More now, and opens from there.
        tap("More")
        waitUntil(timeoutMillis = 5_000) { showing("View profile") }
        tap("Calendar")
        waitUntil(timeoutMillis = 5_000) { showing("The Today widget on the home page can install it.") }
        assertTrue(present("Back"), "from More, so with a way back")
        assertTrue(onAllNodes(hasText("More") and isSelected()).fetchSemanticsNodes().isNotEmpty(), "More is marked")
        tap("Bookmarks")
        waitUntil(timeoutMillis = 5_000) { !present("Back") && !showing("The Today widget on the home page can install it.") }
    }

    @Test
    fun `the tabs chosen for a phone leave the desktop's sidebar alone`() = app(
        ui = InMemoryUiSettings(initialRailVisibility = RailItem.entries.associateWith { true })
            .apply { setBarTabs(setOf(RailItem.Chats)) },
    ) {
        for (label in listOf("Home", "Chats", "Calendar", "Tasks", "Bookmarks")) assertTrue(present(label) || showing(label), label)
    }

    @Test
    fun `Edit menu, from More, opens the menu's settings over Settings`() = app(width = 600.dp) {
        tap("More")
        tap("Edit menu")
        waitUntil(timeoutMillis = 5_000) { !present("New message") && !showing("Appearance") && present("Back") }
        onNodeWithContentDescription("Back").performClick()
        waitUntil(timeoutMillis = 5_000) { showing("Appearance") }
    }

    @Test
    fun `unsaved profile edits are asked about before the sidebar or the bar leaves them`() {
        for (width in listOf(1000.dp, 600.dp)) app(width = width) {
            if (width == 600.dp) { tap("More"); tap("~zod") } else onNodeWithContentDescription("My profile").performClick()
            waitUntil(timeoutMillis = 5_000) { showing("Nothing here yet") }
            onNodeWithText("Edit").performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
            onAllNodes(hasSetTextAction())[0].performTextReplacement("Zoddy")
            fun toChats() = if (width == 600.dp) tap("Chats") else onNodeWithContentDescription("Chats").performClick().let { }
            toChats()
            waitUntil(timeoutMillis = 5_000) { showing("Discard your changes?") }
            assertTrue(!present("New message"), "still on the profile at $width")
            onNodeWithText("Discard").performClick()
            waitUntil(timeoutMillis = 5_000) { present("New message") }
        }
    }

    @Test
    fun `narrowing the window leaves the open section open, and widening it too`() {
        val width = androidx.compose.runtime.mutableStateOf(1000.dp)
        app(window = { width.value }) {
            onNodeWithContentDescription("Settings").performClick()
            waitUntil(timeoutMillis = 5_000) { showing("Appearance") }
            onNodeWithText("Notifications").performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodes(hasText("Notifications") and isSelected()).fetchSemanticsNodes().isNotEmpty() }
            width.value = 600.dp
            waitUntil(timeoutMillis = 5_000) { barShown() }
            assertTrue(!present("Chats"), "the sidebar gave way to the bar")
            // The page chosen inside it, not only the section: a phone's width
            // shows it under its own arrow to the list, where there is no rail.
            assertTrue(present("Back") && !showing("Always on"), "still on the page it was on in Settings")
            width.value = 1000.dp
            waitUntil(timeoutMillis = 5_000) { present("Chats") && !barShown() }
            assertTrue(onAllNodes(hasText("Notifications") and isSelected()).fetchSemanticsNodes().isNotEmpty())
        }
    }

    @Test
    fun `a wide window names the sidebar's places until it is collapsed, and that is kept`() {
        val ui = InMemoryUiSettings(initialRailVisibility = RailItem.entries.associateWith { true })
        app(ui = ui, density = 0.8f, width = 1280.dp) {
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Bookmarks").fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText("Collapse").performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Bookmarks").fetchSemanticsNodes().isEmpty() && present("Bookmarks") }
            assertTrue(ui.sidebarCollapsed.value)
        }
        app(ui = ui, density = 0.8f, width = 1280.dp) {
            waitUntil(timeoutMillis = 5_000) { present("Expand") }
            assertTrue(onAllNodesWithText("Bookmarks").fetchSemanticsNodes().isEmpty(), "collapsed when it opens again")
            onNodeWithContentDescription("Expand").performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Bookmarks").fetchSemanticsNodes().isNotEmpty() }
        }
    }

    // Under 1100dp the labels would take the chat's room, so there is nothing to collapse.
    @Test
    fun `a middling window has the sidebar's icons alone`() = app {
        assertTrue(!present("Collapse") && !present("Expand") && !showing("Collapse"))
        assertTrue(onAllNodesWithText("Bookmarks").fetchSemanticsNodes().isEmpty())
    }

    // "once you tap add ship there is no way to cancel and return to a
    // working ship".
    // B1-4: a first read that failed said "No direct messages yet". No
    // answer is not empty: it says so, and Try again reads them.
    @Test
    fun `a first load that fails says so and Try again reads the chats`() = app(setup = { failScry = { "init-posts" in it } }) { ship ->
        waitUntil(timeoutMillis = 20_000) { showing("Couldn't load your chats") }
        assertTrue(!showing("No direct messages yet"), "a failed read called empty")
        ship.answerScry = { if ("init-posts" in it) """{"chat":{},"channels":{}}""" else null }
        ship.failScry = { false }
        val asked = ship.scried.count { "init-posts" in it }
        onNodeWithText("Try again").performClick()
        waitUntil(timeoutMillis = 20_000) { ship.scried.count { "init-posts" in it } > asked }
        // Read, and empty: now it is said so.
        waitUntil(timeoutMillis = 20_000) { !showing("Couldn't load your chats") }
        assertTrue(showing("No direct messages yet") || showing("No groups yet"), "the empty line")
    }

    @Test
    fun `Add ship can be cancelled, back to the ship that was open`() = app {
        onNodeWithContentDescription("Switch node").performClick()
        waitUntil(timeoutMillis = 5_000) { showing("Add node") }
        onNodeWithText("Add node").performClick()
        waitUntil(timeoutMillis = 5_000) { showing("Connect") }
        assertTrue(!present("New message"), "the login form, not the ship")
        onNodeWithText("Cancel").performClick()
        home()
        assertTrue(!showing("Connect"))
    }

    // Orrery is off unless the owner turns it on, and off means the ship's
    // Orrery hears nothing from this device: not a probe, not a read.
    @Test
    fun `with Orrery off the app asks the ship nothing of it`() = app { ship ->
        mainClock.advanceTimeBy(60_000)
        Thread.sleep(3_000)
        waitForIdle()
        assertTrue(ship.requests.none { "/apps/orrery" in it }, ship.requests.filter { "/apps/orrery" in it }.toString())
    }

    @Test
    fun `turned on, the app goes to the ship's Orrery`() = app(
        ai = FakeAiSettings().apply {
            applyRemote(io.nisfeb.talon.ai.AiSettings.Config(
                provider = io.nisfeb.talon.ai.AiSettings.Provider.Anthropic, apiKey = "", model = null,
                savedProfile = io.nisfeb.talon.ai.AiProfile(orrery = true),
            ))
        },
    ) { ship ->
        waitUntil(timeoutMillis = 10_000) { ship.requests.any { "/apps/orrery/api/state" in it } }
    }

    // Orrery 110's late nags, the whole way through the app: a late high
    // task leads Orrery's Actions in red, Snooze 1 h reaches the ship as
    // orrery's serve-mark reads it, and Late empties. The app holds no key
    // here, so every orrery request is the owner's, through this ship.
    private fun FakeShip.orrery(version: Int) {
        val due = kotlin.time.Instant.fromEpochMilliseconds(System.currentTimeMillis() - 2 * 3_600_000).toString()
        answerApi = { method, path, _ ->
            when {
                path == "/apps/orrery/api/state" -> "{}"
                path == "/apps/orrery/api/version" -> """{"version":$version}"""
                path == "/apps/orrery/api/actions" ->
                    """[{"id":"a1","kind":"task","title":"Check in for DL 2627","payload":{"priority":"high"},"due":"$due","status":"approved"}]"""
                method == "POST" && path == "/apps/orrery/api/actions/a1" -> """{"ok":true}"""
                method == "POST" && path == "/apps/orrery/api/actions/a1/snooze" ->
                    """{"ok":true,"id":"a1","snooze_until":"${kotlin.time.Instant.fromEpochMilliseconds(System.currentTimeMillis() + 3_600_000)}"}"""
                else -> null
            }
        }
    }

    private val orreryOn get() = FakeAiSettings().apply {
        applyRemote(io.nisfeb.talon.ai.AiSettings.Config(
            provider = io.nisfeb.talon.ai.AiSettings.Provider.Anthropic, apiKey = "", model = null,
            savedProfile = io.nisfeb.talon.ai.AiProfile(orrery = true),
        ))
    }

    private fun ComposeUiTest.openOrrery() {
        waitUntil(timeoutMillis = 10_000) { present("Orrery") }
        onNodeWithContentDescription("Orrery").performClick()
    }

    // Live location (orrery 88) on every screen that shows it: theirs and
    // ours under the DM's header, and ours in Settings, where it can stop.
    @Test
    fun `a share either way shows in the DM, and ours in Settings`() {
        val now = System.currentTimeMillis()
        fun iso(ms: Long) = kotlin.time.Instant.fromEpochMilliseconds(ms).toString()
        val doc = """{"out": [{"ship": "~bus", "until": "${iso(now + 3_600_000)}", "home": false, "exact": true, "since": "${iso(now)}"}],
            "in": {"~bus": {"name": "Bus", "lat": "1", "lon": "2", "at": "${iso(now - 60_000)}", "until": "${iso(now + 3_600_000)}", "home": false}},
            "asks": {"~nec": {"lat": "1", "lon": "2", "at": "${iso(now)}", "until": null, "home": true}}}"""
        app(
            ai = orreryOn,
            seed = { messages().upsert(MessageEntity("~bus", "~bus/170141184506", "~bus", 1_000, """[{"inline":["hello there"]}]""", "/chat")) },
            setup = {
                answerApi = { method, path, _ ->
                    when {
                        path == "/apps/orrery/api/state" -> "{}"
                        method == "GET" && path == "/apps/orrery/api/location" -> doc
                        else -> null
                    }
                }
            },
        ) { ship ->
            onNodeWithText("DMs").performClick()
            waitUntil(timeoutMillis = 5_000) { showing("hello there") }
            onNodeWithText("~bus").performClick()
            waitUntil(timeoutMillis = 10_000) { showing("is sharing where they are") }
            assertTrue(showing("You're sharing where you are"), "ours, under theirs")
            onNodeWithContentDescription("Settings").performClick()
            waitUntil(timeoutMillis = 5_000) { showing("Appearance") }
            // Settings' Orrery page: the first "Orrery", in its list of pages
            // (Appearance lists the rail's items, Orrery among them).
            onAllNodesWithText("Assistant")[0].performClick()
            waitUntil(timeoutMillis = 10_000) { showing("Sharing where you are with") }
            // A ship with no chat here asks in Settings.
            assertTrue(showing("~nec wants to share where they are"), "the ask, where there is no chat for it")
            assertTrue(ship.api.none { "/location/" in it }, "reading shares writes none: ${ship.api}")
        }
    }

    // sneagan, 2026-11-10: a place for everyone sharing where they are,
    // "like find my friends". It opens from the menu, shows who shares,
    // who asks and what we share, and Back leaves it (a section that could
    // not be left shipped more than once).
    @Test
    fun `Locations lists who shares with us, who asks and what we share, and Back leaves it`() {
        val now = System.currentTimeMillis()
        fun iso(ms: Long) = kotlin.time.Instant.fromEpochMilliseconds(ms).toString()
        val doc = """{"out": [{"ship": "~fed", "until": "${iso(now + 3_600_000)}", "home": false, "exact": true, "since": "${iso(now)}"}],
            "in": {"~bus": {"name": "Bus", "lat": "1", "lon": "2", "at": "${iso(now - 60_000)}", "until": "${iso(now + 3_600_000)}", "home": false}},
            "asks": {"~nec": {"lat": "1", "lon": "2", "at": "${iso(now)}", "until": null, "home": true}}}"""
        app(
            ai = orreryOn,
            setup = {
                answerApi = { method, path, _ ->
                    when {
                        path == "/apps/orrery/api/state" -> "{}"
                        method == "GET" && path == "/apps/orrery/api/location" -> doc
                        else -> null
                    }
                }
            },
        ) { ship ->
            home()
            onNodeWithContentDescription("More").performClick()
            waitUntil(timeoutMillis = 10_000) { showing("Locations") }
            onNodeWithText("Locations").performClick()
            waitUntil(timeoutMillis = 10_000) { showing("Bus") && showing("Open map") }
            assertTrue(showing("~nec wants to share where they are"), "the ask")
            assertTrue(showing("Sharing where you are with") && showing("~fed"), "ours")
            assertTrue(present("Chats") && !chosen("Chats"), "beside the sidebar, on none of its places")
            assertTrue(ship.api.none { "/location/" in it }, "reading shares writes none: ${ship.api}")
            onNodeWithContentDescription("Back").performClick()
            home()
        }
    }

    // Gated, not greyed: with the assistant off there is nothing to show.
    @Test
    fun `with the assistant off the menu offers no Locations`() = app {
        home()
        onNodeWithContentDescription("More").performClick()
        waitUntil(timeoutMillis = 5_000) { showing("People & sidebar") }
        assertTrue(!showing("Locations"))
    }

    // Off means off: with Orrery off, no screen asks the ship where anyone is.
    @Test
    fun `with Orrery off the DM asks nothing about location`() = app(
        seed = { messages().upsert(MessageEntity("~bus", "~bus/170141184506", "~bus", 1_000, """[{"inline":["hello there"]}]""", "/chat")) },
    ) { ship ->
        onNodeWithText("DMs").performClick()
        waitUntil(timeoutMillis = 5_000) { showing("hello there") }
        onNodeWithText("~bus").performClick()
        waitUntil(timeoutMillis = 5_000) { !showing("Select a chat to begin") }
        waitForIdle()
        assertTrue(ship.requests.none { "location" in it } && ship.scried.none { "location" in it }, ship.requests.toString())
        assertTrue(!showing("sharing where"))
    }

    // Two suggestions of Orrery's, answered from Home. The ship keeps what
    // it was told, as the real one does, so a later read agrees. A POST to
    // /api/actions/<id> with {"status":..} is what orrery's own parser
    // (api actions, status and optional note) takes.
    private fun FakeShip.suggestions() {
        val status = java.util.concurrent.ConcurrentHashMap(mapOf("a1" to "proposed", "a2" to "proposed"))
        answerApi = { method, path, body ->
            when {
                path == "/apps/orrery/api/state" -> "{}"
                path == "/apps/orrery/api/version" -> """{"version":130}"""
                path == "/apps/orrery/api/actions" ->
                    """[{"id":"a1","kind":"message","title":"Tell Theo the fleece arrived","status":"${status["a1"]}"},""" +
                        """{"id":"a2","kind":"event","title":"Work day, Saturday","status":"${status["a2"]}"}]"""
                method == "POST" && path.startsWith("/apps/orrery/api/actions/") -> {
                    val id = path.substringAfterLast('/')
                    status[id] = Regex("\"status\":\"(\\w+)\"").find(body)?.groupValues?.get(1) ?: "proposed"
                    """{"ok":true}"""
                }
                else -> null
            }
        }
    }

    private fun ComposeUiTest.goTo(place: String) {
        waitUntil(timeoutMillis = 10_000) { present(place) }
        onNodeWithContentDescription(place).performClick()
    }

    // The sidebar row says its count: "Orrery, 2 unread".
    private fun ComposeUiTest.openOrreryCounted() {
        val row = hasContentDescription("Orrery", substring = true) and androidx.compose.ui.test.hasClickAction()
        waitUntil(timeoutMillis = 10_000) { onAllNodes(row).fetchSemanticsNodes().isNotEmpty() }
        onAllNodes(row).onFirst().performClick()
    }

    private fun ComposeUiTest.suggestionsOnHome() {
        goTo("Home")
        waitUntil(timeoutMillis = 10_000) { showing("Tell Theo the fleece arrived") && present("Approve Tell Theo the fleece arrived") }
    }

    private fun FakeShip.answers(id: String) = api.filter { it.startsWith("POST /apps/orrery/api/actions/$id ") }

    @Test
    fun `Approve on Home reaches the ship, and every screen agrees`() = app(ai = orreryOn, setup = { suggestions() }) { ship ->
        suggestionsOnHome()
        assertTrue(present("Orrery, 2 unread"), "the sidebar's Orrery count is 2")
        onNodeWithContentDescription("Approve Tell Theo the fleece arrived").performClick()
        waitUntil(timeoutMillis = 10_000) { ship.answers("a1").isNotEmpty() }
        assertEquals(listOf("POST /apps/orrery/api/actions/a1 {\"status\":\"approved\"}"), ship.answers("a1"))
        waitUntil(timeoutMillis = 10_000) { !present("Approve Tell Theo the fleece arrived") }
        assertTrue(present("Approve Work day, Saturday"), "the other is still asked")
        waitUntil(timeoutMillis = 10_000) { !present("Orrery, 2 unread") && present("Orrery, 1 unread") }
        openOrreryCounted()
        waitUntil(timeoutMillis = 10_000) { showing("Tell Theo the fleece arrived") && showing("Work day, Saturday") }
        assertTrue(showing("Approved"), "Actions lists it as approved")
        assertEquals(1, onAllNodesWithText("Approve").fetchSemanticsNodes().size, "only the other waits on the owner")
    }

    @Test
    fun `Reject on Home sends dismissed, and the action is gone everywhere`() = app(ai = orreryOn, setup = { suggestions() }) { ship ->
        suggestionsOnHome()
        onNodeWithContentDescription("Reject Work day, Saturday").performClick()
        waitUntil(timeoutMillis = 10_000) { ship.answers("a2").isNotEmpty() }
        assertEquals(listOf("POST /apps/orrery/api/actions/a2 {\"status\":\"dismissed\"}"), ship.answers("a2"))
        waitUntil(timeoutMillis = 10_000) { !present("Reject Work day, Saturday") }
        openOrreryCounted()
        waitUntil(timeoutMillis = 10_000) { showing("Tell Theo the fleece arrived") }
        assertTrue(!showing("Work day, Saturday"), "gone from the Actions page too")
    }

    @Test
    fun `Approve and Reject on Home each send their own status, and nothing else is answered`() = app(ai = orreryOn, setup = { suggestions() }) { ship ->
        suggestionsOnHome()
        onNodeWithContentDescription("Approve Tell Theo the fleece arrived").performClick()
        onNodeWithContentDescription("Reject Work day, Saturday").performClick()
        waitUntil(timeoutMillis = 10_000) { ship.answers("a1").isNotEmpty() && ship.answers("a2").isNotEmpty() }
        val posts = ship.requests.filter { "POST" in it && "/apps/orrery/api/actions/" in it }
        assertEquals(1, posts.count { "/actions/a1" in it }, posts.toString())
        assertEquals(1, posts.count { "/actions/a2" in it }, posts.toString())
        assertEquals(listOf("POST /apps/orrery/api/actions/a1 {\"status\":\"approved\"}"), ship.answers("a1"))
        assertEquals(listOf("POST /apps/orrery/api/actions/a2 {\"status\":\"dismissed\"}"), ship.answers("a2"))
        assertEquals(2, posts.size, "no other write: $posts")
    }

    @Test
    fun `a refused answer puts the suggestion back and says why on Home and on Actions`() = app(ai = orreryOn, setup = {
        suggestions()
        answerApiStatus = { method, path, _ ->
            if (method == "POST" && path == "/apps/orrery/api/actions/a1") io.ktor.http.HttpStatusCode.Conflict to """{"error":"already answered"}""" else null
        }
    }) { _ ->
        suggestionsOnHome()
        onNodeWithContentDescription("Approve Tell Theo the fleece arrived").performClick()
        val line = "Orrery did not take that answer"
        waitUntil(timeoutMillis = 10_000) { showing(line) }
        waitUntil(timeoutMillis = 10_000) { present("Approve Tell Theo the fleece arrived") }
        waitUntil(timeoutMillis = 10_000) { present("Orrery, 2 unread") }
        openOrreryCounted()
        waitUntil(timeoutMillis = 10_000) { showing(line) }
    }

    @Test
    fun `a ship that does not answer puts it back with the try-again line`() = app(ai = orreryOn, setup = {
        suggestions()
        answerApiOther = { method, path ->
            if (method == "POST" && path == "/apps/orrery/api/actions/a1") io.ktor.http.HttpStatusCode.BadGateway to "bad gateway" else null
        }
    }) { _ ->
        suggestionsOnHome()
        onNodeWithContentDescription("Approve Tell Theo the fleece arrived").performClick()
        waitUntil(timeoutMillis = 10_000) { showing("Your node did not answer, so that answer was not given. Try it again.") }
        waitUntil(timeoutMillis = 10_000) { present("Approve Tell Theo the fleece arrived") }
    }

    @Test
    fun `leaving Home right after Approve still sends it`() = app(ai = orreryOn, setup = { suggestions() }) { ship ->
        suggestionsOnHome()
        onNodeWithContentDescription("Approve Tell Theo the fleece arrived").performClick()
        goTo("Chats")
        waitUntil(timeoutMillis = 10_000) { ship.answers("a1").isNotEmpty() }
        assertEquals(1, ship.answers("a1").size)
        // The write is on the repo's scope: a refusal found after Home was
        // left still puts the row back, and Home says why on its return.
        ship.answerApiStatus = { method, path, _ ->
            if (method == "POST" && path == "/apps/orrery/api/actions/a2") io.ktor.http.HttpStatusCode.Conflict to """{"error":"already answered"}""" else null
        }
        goTo("Home")
        waitUntil(timeoutMillis = 10_000) { present("Approve Work day, Saturday") }
        onNodeWithContentDescription("Approve Work day, Saturday").performClick()
        goTo("Chats")
        waitUntil(timeoutMillis = 10_000) { ship.api.any { it.startsWith("POST /apps/orrery/api/actions/a2 ") } }
        goTo("Home")
        waitUntil(timeoutMillis = 10_000) { showing("Orrery did not take that answer") && present("Approve Work day, Saturday") }
    }

    @Test
    fun `two taps on Approve send one answer`() = app(ai = orreryOn, setup = { suggestions() }) { ship ->
        suggestionsOnHome()
        val button = onNodeWithContentDescription("Approve Tell Theo the fleece arrived")
        button.performClick()
        runCatching { button.performClick() }
        waitUntil(timeoutMillis = 10_000) { ship.answers("a1").isNotEmpty() }
        mainClock.advanceTimeBy(1_000)
        waitForIdle()
        assertEquals(1, ship.answers("a1").size)
    }

    @Test
    fun `a late high action leads Orrery and Snooze 1 h reaches the ship and empties Late`() = app(ai = orreryOn, setup = { orrery(110) }) { ship ->
        openOrrery()
        waitUntil(timeoutMillis = 10_000) { showing("Late · 1") }
        assertTrue(showing("Check in for DL 2627") && showing("2 h") && showing("late"))
        onNodeWithText("Snooze 1 h").performClick()
        waitUntil(timeoutMillis = 10_000) { !showing("Late ·") }
        waitUntil(timeoutMillis = 10_000) { ship.api.any { "/snooze" in it } }
        assertEquals(listOf("POST /apps/orrery/api/actions/a1/snooze {\"minutes\":60}"), ship.api.filter { "/snooze" in it })
        assertTrue(showing("Check in for DL 2627"), "still listed, to be done")
    }

    @Test
    fun `orrery's actions are neutral cards with a late edge, and Done still answers the ship`() = app(
        ai = orreryOn,
        setup = {
            orrery(110)
            val before = answerApi
            val due = kotlin.time.Instant.fromEpochMilliseconds(System.currentTimeMillis() - 2 * 3_600_000).toString()
            answerApi = { method, path, body ->
                if (path == "/apps/orrery/api/actions" && method == "GET") {
                    """[{"id":"a1","kind":"task","title":"Check in for DL 2627","payload":{"priority":"high"},"due":"$due","status":"approved"},
                        {"id":"m1","kind":"message","title":"Tell Theo the fleece arrived","payload":{"via":"chat","to":"~nec","to_name":"Theo Park","text":"it came"},"status":"proposed","by":"generator"}]"""
                } else before(method, path, body)
            }
        },
    ) { ship ->
        // The proposed one puts "1 unread" on the nav item's description.
        waitUntil(timeoutMillis = 10_000) { present("Orrery, 1 unread") }
        onNodeWithContentDescription("Orrery, 1 unread").performClick()
        waitUntil(timeoutMillis = 10_000) { showing("Late · 1") && showing("Waiting for you · 1") }
        onNodeWithTag("edge-late", useUnmergedTree = true).assertExists()
        onNodeWithTag("edge-waiting", useUnmergedTree = true).assertExists()
        assertTrue(showing("Message to Theo Park") && showing("2 h") && !showing("generator"))
        onNodeWithText("Done").performClick()
        waitUntil(timeoutMillis = 10_000) { !showing("Late ·") }
        waitUntil(timeoutMillis = 10_000) { ship.api.any { it.startsWith("POST /apps/orrery/api/actions/a1 ") } }
        assertEquals(listOf("POST /apps/orrery/api/actions/a1 {\"status\":\"done\"}"), ship.api.filter { it.startsWith("POST /apps/orrery/api/actions/a1 ") })
    }

    // Done takes back the nag: the app's own slot, and on iOS the ship's
    // push under its tag, which the system shows as it came.
    @Test
    fun `Done on a late one takes back its nag under both its keys`() {
        val cleared = java.util.concurrent.CopyOnWriteArrayList<String>()
        val notifier = object : io.nisfeb.talon.notify.Notifier {
            override fun notify(title: String, body: String, key: String?) {}
            override fun clear(key: String) { cleared += key }
        }
        app(ai = orreryOn, setup = { orrery(110) }, notifier = notifier) { ship ->
            openOrrery()
            waitUntil(timeoutMillis = 10_000) { showing("Late · 1") }
            onNodeWithText("Done").performClick()
            waitUntil(timeoutMillis = 10_000) { !showing("Late ·") }
            waitUntil(timeoutMillis = 10_000) { ship.api.any { it.startsWith("POST /apps/orrery/api/actions/a1 ") } }
            assertEquals(listOf("POST /apps/orrery/api/actions/a1 {\"status\":\"done\"}"), ship.api.filter { it.startsWith("POST /apps/orrery/api/actions/a1 ") })
            assertTrue("action:a1" in cleared && "orrery-overdue-a1" in cleared, cleared.toString())
        }
    }

    @Test
    fun `an orrery older than 110 shows no Late section`() = app(ai = orreryOn, setup = { orrery(109) }) { ship ->
        openOrrery()
        waitUntil(timeoutMillis = 10_000) { showing("Check in for DL 2627") }
        waitUntil(timeoutMillis = 10_000) { ship.api.any { "/api/version" in it } }
        mainClock.advanceTimeBy(1_000)
        waitForIdle()
        assertTrue(!showing("Late") && !showing("Snooze 1 h") && !showing("Not high"))
    }

    @Test
    fun `the rail's tabs switch the list pane and Chats brings the list back`() = app {
        onNodeWithContentDescription("Bookmarks").performClick()
        // Each pane says it is empty once the ship has answered, and the app
        // is still starting: 5 s ran out on a loaded runner (2026-10-29).
        waitUntil(timeoutMillis = 20_000) { showing("No bookmarks yet") }
        assertTrue(!present("New message"))
        onNodeWithContentDescription("Activity").performClick()
        waitUntil(timeoutMillis = 20_000) { showing("No activity yet") }
        assertTrue(!showing("No bookmarks yet"), "one tab at a time")
        onNodeWithContentDescription("Chats").performClick()
        home()
    }

    // The empty pane said "Select a chat to begin" in every section.
    @Test
    fun `each list section's empty pane says what that section opens`() {
        val width = androidx.compose.runtime.mutableStateOf(1000.dp)
        app(window = { width.value }) {
            val chat = "Select a chat to begin"
            onNodeWithContentDescription("Statuses").performClick()
            waitUntil(timeoutMillis = 20_000) { showing("Pick someone to see their profile") }
            assertTrue(!showing(chat))
            onNodeWithContentDescription("Bookmarks").performClick()
            waitUntil(timeoutMillis = 20_000) { showing("Pick a bookmark to open it in its chat") }
            assertTrue(!showing(chat) && !showing("Pick someone"))
            onNodeWithContentDescription("Activity").performClick()
            waitUntil(timeoutMillis = 20_000) { showing("Pick something to open where it happened") }
            assertTrue(!showing(chat))
            onNodeWithContentDescription("Chats").performClick()
            waitUntil(timeoutMillis = 20_000) { showing(chat) }
            onNodeWithContentDescription("Bookmarks").performClick()
            waitUntil(timeoutMillis = 20_000) { showing("Pick a bookmark to open it in its chat") }
            width.value = 600.dp
            waitUntil(timeoutMillis = 5_000) { barShown() }
            width.value = 1000.dp
            waitUntil(timeoutMillis = 5_000) { !barShown() && showing("Pick a bookmark to open it in its chat") }
            assertTrue(!showing(chat), "still Bookmarks' line after a narrow window and back")
        }
    }

    // B1-5 through the shell: a group's activity row opens its page. It
    // read "group/~bus/crew" and did nothing.
    @Test
    fun `a group's activity row opens the group`() = app(
        seed = { groups().upsertGroups(listOf(io.nisfeb.talon.data.GroupEntity("~bus/crew", "The Crew", null))) },
        setup = {
            scries["activity/v6/feed/init/30"] = """{"all":[{"source-key":"group/~bus/crew","events":[
                {"time":"300","event":{"group-join":{"group":"~bus/crew","ship":"~nec"}}}
            ]}]}"""
        },
    ) {
        onNodeWithContentDescription("Activity").performClick()
        waitUntil(timeoutMillis = 5_000) { showing("Joined the group · The Crew") }
        onNodeWithText("Joined the group", substring = true).performClick()
        // The group's page: kept here, so as a member's, with no channels.
        waitUntil(timeoutMillis = 5_000) { showing("No channels in this group yet.") }
    }

    @Test
    fun `reading a chat takes its count off the DMs tab`() = app(seed = {
        messages().upsert(MessageEntity("~bus", "~bus/170141184506", "~bus", 1_000, """[{"inline":["hello there"]}]""", "/chat"))
        unreads().upsert(io.nisfeb.talon.data.UnreadEntity("~bus", count = 3, notifyCount = 0, recencyMs = 1_000))
    }) {
        waitUntil(timeoutMillis = 5_000) { showing("DMs · 3") }
        onNodeWithText("DMs · 3").performClick()
        waitUntil(timeoutMillis = 5_000) { showing("hello there") }
        onNodeWithText("~bus").performClick()
        waitUntil(timeoutMillis = 10_000) { !showing("DMs · 3") }
        onNodeWithText("DMs").assertExists()
    }

    @Test
    fun `Escape in a chat's composer closes the chat`() = app(seed = {
        messages().upsert(MessageEntity("~bus", "~bus/170141184506", "~bus", 1_000, """[{"inline":["hello there"]}]""", "/chat"))
    }) {
        onNodeWithText("DMs").performClick()
        waitUntil(timeoutMillis = 5_000) { showing("hello there") }
        onNodeWithText("~bus").performClick()
        waitUntil(timeoutMillis = 5_000) { !showing("Select a chat to begin") }
        // The chat's composer: the list's search bar is a text field too.
        // The chat's composer, by what it is, not where it sits: the
        // list's search bar is a text field too.
        val composer = hasSetTextAction() and !androidx.compose.ui.test.hasContentDescription("Search")
        onNode(composer).performClick() // typing in the chat
        onNode(composer).performKeyInput { pressKey(Key.Escape) }
        waitUntil(timeoutMillis = 5_000) { showing("Select a chat to begin") }
    }

    // The reported "goes nowhere": a group reference used to run the
    // home-list reveal, which silently did nothing for a group you had
    // not joined. It now opens the group's own page — here its Join CTA,
    // since this ship is not in ~bus/crew (nothing seeded for it).
    @Test
    fun `tapping a group reference opens the group page`() = app(seed = {
        messages().upsert(
            MessageEntity(
                "~bus", "~bus/170141184506", "~bus", 1_000,
                """[{"block":{"cite":{"group":"~bus/crew"}}}]""", "/chat",
            ),
        )
    }) {
        onNodeWithText("DMs").performClick()
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("~bus").fetchSemanticsNodes().isNotEmpty() }
        onAllNodesWithText("~bus")[0].performClick()
        waitUntil(timeoutMillis = 5_000) { !showing("Select a chat to begin") }
        // Click the reference chip itself. "Referenced post" is the
        // citation's own body text, rendered only in the chat pane, so it
        // targets the chip and not the list's preview of the same message.
        waitUntil(timeoutMillis = 5_000) { showing("Group ~bus/crew") && showing("Referenced post") }
        onNodeWithText("Referenced post").performClick()
        // The group's own page, in its non-member mode — not a no-op.
        waitUntil(timeoutMillis = 5_000) { showing("You haven't joined this group") }
    }

    /** ~bus's chat, holding a reference to a post in ~rud/pubref's chat, which this ship is not in. */
    private val outsideCite: suspend AppDatabase.() -> Unit = {
        messages().upsert(
            MessageEntity(
                "~bus", "~bus/170141184506", "~bus", 1_000,
                """[{"block":{"cite":{"chan":{"nest":"chat/~rud/pubchat","where":"/msg/170141184508237593667035039476012285952"}}}}]""", "/chat",
            ),
        )
    }
    private val outsideSaid = io.nisfeb.talon.urbit.OutsideReferenceTest.SAID_WATCH
    private val outsidePreview = io.nisfeb.talon.urbit.OutsideReferenceTest.PREVIEW_WATCH

    private fun ComposeUiTest.openBusCite() {
        onNodeWithText("DMs").performClick()
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("~bus").fetchSemanticsNodes().isNotEmpty() }
        onAllNodesWithText("~bus")[0].performClick()
        waitUntil(timeoutMillis = 5_000) { !showing("Select a chat to begin") }
    }

    private fun ComposeUiTest.inViewer(text: String) = onAllNodes(
        androidx.compose.ui.test.hasText(text, substring = true) and
            androidx.compose.ui.test.hasAnyAncestor(androidx.compose.ui.test.hasTestTag("referenced-post")),
    ).fetchSemanticsNodes().isNotEmpty()

    // A user's report (2026-11-01): a reference to a post in a public
    // group this ship is not in showed only the channel's id. Its host
    // shows the post to anyone who may read it: the card shows it, and a
    // tap opens it on its own, with the group's page to join from.
    @Test
    fun `a post in a public group this ship is not in shows, and opens on its own with its group to join`() = app(
        seed = outsideCite,
        setup = {
            answerWatch = {
                when (it) {
                    outsideSaid -> listOf(io.nisfeb.talon.urbit.OutsideReferenceTest.SAID_POST)
                    outsidePreview -> listOf(io.nisfeb.talon.urbit.OutsideReferenceTest.PREVIEW)
                    else -> null
                }
            }
        },
    ) { ship ->
        openBusCite()
        waitUntil(timeoutMillis = 10_000) { showing("Post in Public Ref · Public chat") && showing("hello from the public channel") }
        onNodeWithText("Post in Public Ref · Public chat").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        waitUntil(timeoutMillis = 10_000) { inViewer("hello from the public channel") && inViewer("Public Ref · Public chat") }
        // Asked once: the viewer had it from the card.
        assertEquals(1, ship.subscribed.count { it == outsideSaid })
        assertEquals(1, ship.subscribed.count { it == outsidePreview })
        assertTrue(ship.deleted.isEmpty(), "the said watch's quit did not end the channel")
        onNodeWithText("Join group").performClick()
        waitUntil(timeoutMillis = 5_000) { showing("You haven't joined this group") }
        assertTrue(!inViewer("hello from the public channel"), "the viewer closed for the group's page")
    }

    // A private group, or a channel only some roles read: the host will
    // not show the post, and says so. Its preview is not asked for (a
    // private group's is never answered), so nothing to join is offered.
    @Test
    fun `a post its host will not show says only members can see it, and offers nothing to join`() = app(
        seed = outsideCite,
        setup = { answerWatch = { if (it == outsideSaid) listOf("null") else null } },
    ) { ship ->
        openBusCite()
        waitUntil(timeoutMillis = 10_000) { showing("Only members of its group can see this post") }
        assertTrue(showing("Post in a group you're not in"), "not the channel's id")
        assertTrue(ship.subscribed.none { it == outsidePreview })
        onNodeWithText("Only members of its group can see this post").performClick()
        waitUntil(timeoutMillis = 5_000) { inViewer("Only members of this group can see this post.") }
        assertTrue(!showing("Join group"))
        onNodeWithText("Close").performClick()
        waitUntil(timeoutMillis = 5_000) { !inViewer("Only members") }
    }

    // A post the host no longer has comes back as a stand-in by ~zod.
    @Test
    fun `a post its host no longer has says so, not a post by zod`() = app(
        seed = outsideCite,
        setup = { answerWatch = { if (it == outsideSaid) listOf(io.nisfeb.talon.urbit.OutsideReferenceTest.SAID_MISSING) else null } },
    ) {
        openBusCite()
        waitUntil(timeoutMillis = 10_000) { showing("This post is no longer there") }
    }

    // One Escape closed the image and the chat with it: the image took
    // the click's focus, went with the post when the viewer replaced it,
    // and the shell took focus back from the viewer.
    @Test
    fun `Escape closes an open image first, and the chat on the second`() = app(seed = {
        messages().upsert(MessageEntity("~bus", "~bus/170141184506", "~bus", 1_000, """[{"block":{"image":{"src":"https://x.test/cat.png","alt":"a cat","height":300,"width":400}}}]""", "/chat"))
    }) {
        onNodeWithText("DMs").performClick()
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("~bus").fetchSemanticsNodes().isNotEmpty() }
        onAllNodesWithText("~bus")[0].performClick()
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithContentDescription("a cat").fetchSemanticsNodes().isNotEmpty() }
        onAllNodesWithContentDescription("a cat")[0].performMouseInput { click() }
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithContentDescription("Close").fetchSemanticsNodes().isNotEmpty() }
        waitForIdle()
        onAllNodes(androidx.compose.ui.test.isRoot())[0].performKeyInput { pressKey(Key.Escape) }
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithContentDescription("Close").fetchSemanticsNodes().isEmpty() }
        assertTrue(!showing("Select a chat to begin"), "the chat is still open")
        onAllNodes(androidx.compose.ui.test.isRoot())[0].performKeyInput { pressKey(Key.Escape) }
        waitUntil(timeoutMillis = 5_000) { showing("Select a chat to begin") }
    }

    @Test
    fun `closing a section by mouse leaves the keyboard working, and a field keeps its focus`() = app(seed = {
        messages().upsert(MessageEntity("~bus", "~bus/170141184506", "~bus", 1_000, """[{"inline":["hello there"]}]""", "/chat"))
    }) {
        onNodeWithContentDescription("My profile").performClick()
        waitUntil(timeoutMillis = 5_000) { showing("Nothing here yet") }
        onNodeWithText("Edit").performClick()
        waitUntil(timeoutMillis = 5_000) { onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
        onAllNodes(hasSetTextAction())[0].performClick() // typing in the section
        onNodeWithContentDescription("Chats").performClick() // closed by mouse: what had focus is gone
        home()
        onAllNodes(isRoot()).onFirst().performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.Comma) } }
        waitUntil(timeoutMillis = 5_000) { showing("Appearance") }
        onNodeWithContentDescription("Chats").performClick()
        home()
        // Taking focus back is only for when nothing has it: a field
        // clicked into keeps it.
        onNodeWithText("DMs").performClick()
        waitUntil(timeoutMillis = 5_000) { showing("hello there") }
        onNodeWithText("~bus").performClick()
        waitUntil(timeoutMillis = 5_000) { !showing("Select a chat to begin") }
        onNode(hasSetTextAction() and !androidx.compose.ui.test.hasContentDescription("Search")).performClick()
        Thread.sleep(300)
        onNode(hasSetTextAction() and !androidx.compose.ui.test.hasContentDescription("Search")).assertIsFocused()
    }

    @Test
    fun `Home, Mail and Calendar take the whole area, and each says what the ship lacks`() = app {
        onNodeWithContentDescription("Home").performClick()
        // "Set a location" is this device's and shows at once; the calendar's
        // offer waits for the ship's 404, a moment later on a slow runner.
        waitUntil(timeoutMillis = 5_000) { showing("Set a location") && showing("Install the calendar") }
        assertTrue(!present("New message"), "the home page, not the list")
        onNodeWithContentDescription("Mail").performClick()
        waitUntil(timeoutMillis = 5_000) { showing("Mail runs in Grubbery, which this node does not have yet.") }
        onNodeWithContentDescription("Calendar").performClick()
        waitUntil(timeoutMillis = 5_000) { showing("The Today widget on the home page can install it.") }
        onNodeWithContentDescription("Chats").performClick()
        home()
    }

    // An iPhone user, 2026-10-17: the Mail tab on a phone was the bare
    // mail list, under the clock, with no menu button and no way back,
    // and the tab is saved, so Talon opened on it again.
    @Test
    fun `on a phone Mail has its header, and the bar is the way back to the chats`() {
        val ui = InMemoryUiSettings()
        app(ui = ui, width = 600.dp) {
            // Where the drawer, the home page and a saved tab all land.
            ui.setActiveRailTab(RailTab.Mail)
            waitUntil(timeoutMillis = 5_000) { showing("Mail runs in Grubbery, which this node does not have yet.") }
            assertTrue(onAllNodesWithText("Mail").fetchSemanticsNodes().isNotEmpty(), "the mail screen's own header")
            tap("Chats")
            waitUntil(timeoutMillis = 5_000) { present("New message") }
            assertTrue(!showing("Mail runs in Grubbery"))
        }
    }

    // Review B1-2: below 840dp there was no way to Home. Unconfigured
    // destinations (Assistant, Orrery) are still offered, and prompt setup
    // when opened.
    // Statuses and invites opened from the home page kept their mark in the
    // menu, though they were on screen: only the menu itself cleared it.
    @Test
    fun `statuses and invites opened from Home are seen`() {
        val ui = {
            InMemoryUiSettings(initialRailVisibility = RailItem.entries.associateWith { true }).apply {
                setHomeLayout(HomeLayoutCodec.encode(HomeLayout.DEFAULT.let { l -> l.copy(widgets = l.widgets.map { it.copy(visible = true) }) }))
            }
        }
        // What was seen is kept for the whole run (the default store): a status
        // of now and a group per width are new whatever was opened before.
        for ((w, garden) in listOf(390.dp to "~bus/garden", 1200.dp to "~bus/orchard")) app(
            width = w, ui = ui(),
            seed = { contacts().upsert(io.nisfeb.talon.data.ContactEntity("~bus", null, null, null, status = "at sea", statusUpdatedMs = System.currentTimeMillis())) },
            setup = {
                scries["groups-ui/v7/init"] = """{"foreigns":{"$garden":{"invites":[{"flag":"$garden","from":"~bus","time":1,"token":null,"note":null,"preview":null,"valid":true}],"progress":null,"lookup":null,"preview":null,"token":null}}}"""
                // The ship lists them too: its read clears a status it does not have.
                scries["contacts/v1/directory"] = """{"~bus":{"isContact":true,"contact":{"status":{"type":"text","value":"at sea"}},"mod":{}}}"""
            },
        ) {
            val phone = w == 390.dp
            fun menu(check: () -> Boolean) {
                if (phone) { tap("More"); waitUntil(timeoutMillis = 5_000) { showing("Edit menu") } }
                waitUntil("the menu, at $w", timeoutMillis = 10_000) { check() }
                if (phone) tap("Home") else onNodeWithContentDescription("Home").performClick()
                waitUntil(timeoutMillis = 5_000) { showing("at sea") }
            }
            menu { present("Statuses, unread") && present("Invites, 1 unread") }
            val all = hasText("All") and androidx.compose.ui.test.hasClickAction() and androidx.compose.ui.test.hasAnySibling(hasText("Statuses"))
            onNode(all).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
            waitForIdle()
            menu { !present("Statuses, unread") && present("Invites, 1 unread") }
            onNode(hasText(garden, substring = true) and androidx.compose.ui.test.hasClickAction()).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
            waitForIdle()
            menu { !present("Invites, 1 unread") }
        }
    }

    @Test
    fun `on a phone every place is on the bar or in its More sheet, and the list's header has no menu`() = app(width = 600.dp) {
        waitUntil(timeoutMillis = 5_000) { barShown() }
        assertTrue(!present("More"), "one More, and it is the bar's")
        tap("More")
        waitUntil(timeoutMillis = 20_000) { showing("Edit menu") }
        for (place in RailItem.entries) assertTrue(showing(if (place == RailItem.Profile) "~zod" else railLabel(place)), "$place is reachable")
        tap("Home")
        waitUntil(timeoutMillis = 5_000) { showing("Set a location") }
        assertTrue(!present("New message"), "the home page, not the list")
    }

    // With a rail, Home is on it, so the overflow menu leaves it out.
    @Test
    fun `with the rail the More menu has no second Home`() = app {
        // Its click action: a pointer pressed as the shell first settles
        // missed it once in ten CI runs.
        onNodeWithContentDescription("More").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        // An entry only the open menu has: "Sign out of" is in the ship
        // switcher, which is composed while closed, so it proved nothing.
        waitUntil(timeoutMillis = 20_000) { showing("People & sidebar") }
        assertTrue(onAllNodesWithText("Home").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun `a thread opened from a message sits beside the chat`() = app(seed = {
        messages().upsert(MessageEntity("~bus", "~bus/170141184506", "~bus", 1_000, """[{"inline":["shall we meet"]}]""", "/chat"))
    }) {
        onNodeWithText("DMs").performClick()
        waitUntil(timeoutMillis = 5_000) { showing("shall we meet") }
        onNodeWithText("~bus").performClick()
        waitUntil(timeoutMillis = 5_000) { !showing("Select a chat to begin") }
        // Desktop's way into a message's menu: the Message actions button beside it.
        val opened = { onAllNodesWithText("Reply in thread").fetchSemanticsNodes().isNotEmpty() }
        for (attempt in 1..3) {
            onAllNodesWithContentDescription("Message actions").onFirst().performClick()
            if (runCatching { waitUntil(timeoutMillis = 1_500) { opened() } }.isSuccess) break
        }
        onNodeWithText("Reply in thread").performClick()
        // The parent, in the chat and again at the head of its thread.
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("shall we meet").fetchSemanticsNodes().size >= 2 }
        assertTrue(onAllNodes(hasSetTextAction() and !androidx.compose.ui.test.hasContentDescription("Search")).fetchSemanticsNodes().size >= 2, "the chat's composer and the thread's, side by side")
    }

    // Somebody's Glurff, by either of its links, opens in this ship's own
    // Glurff, and on glurff.com where the ship has none.
    @Test
    fun `a Glurff's link opens on our ship, from the chat and from a thread`() = glurffTapped(
        "https://glurff.com/~ref%5Bnote-~2026.12.30..17.24.55..1351%7C~minder-folden%7C~minder-folden's%2520Glurff%5D", installed = true,
    )

    @Test
    fun `a Glurff's urb address opens on glurff com where our ship has none, from the chat and from a thread`() = glurffTapped(
        "urb://~minder-folden/glurff/note-~2026.12.30..17.24.55..1351", installed = false,
    )

    private fun glurffTapped(link: String, installed: Boolean) {
        val opened = java.util.concurrent.CopyOnWriteArrayList<String>()
        val inline = if (link.startsWith("http")) """{"link":{"href":"$link","content":"$link"}}""" else "\"$link\""
        val label = io.nisfeb.talon.urbit.shortLinkLabel(link)
        app(
            seed = { messages().upsert(MessageEntity("~bus", "~bus/170141184506", "~bus", 1_000, """[{"inline":[$inline]}]""", "/chat")) },
            setup = { answerApi = { _, path, _ -> if (installed && path == "/apps/glurff/") "{}" else null } },
            uriHandler = object : androidx.compose.ui.platform.UriHandler { override fun openUri(uri: String) { opened += uri } },
        ) { ship ->
            fun tapped(times: Int) {
                waitUntil(timeoutMillis = 10_000) { opened.size == times }
                val page = opened.last()
                if (installed) assertTrue(page.startsWith("http") && page.endsWith("/apps/glurff/?w=~minder-folden") && "glurff.com" !in page, page)
                else assertEquals("https://glurff.com/~ref%5Bnote-~2026.12.30..17.24.55..1351%7C~minder-folden%5D", page)
            }
            val words = { onAllNodesWithText(label) }
            onNodeWithText("DMs").performClick()
            onNodeWithText("~bus").performClick()
            waitUntil(timeoutMillis = 5_000) { !showing("Select a chat to begin") && words().fetchSemanticsNodes().isNotEmpty() }
            words().onLast().performMouseInput { click(androidx.compose.ui.geometry.Offset(12f, 8f)) }
            tapped(1)
            val menu = { onAllNodesWithText("Reply in thread").fetchSemanticsNodes().isNotEmpty() }
            for (attempt in 1..3) {
                onAllNodesWithContentDescription("Message actions").onFirst().performClick()
                if (runCatching { waitUntil(timeoutMillis = 1_500) { menu() } }.isSuccess) break
            }
            val before = words().fetchSemanticsNodes().size
            onNodeWithText("Reply in thread").performClick()
            waitUntil(timeoutMillis = 5_000) { words().fetchSemanticsNodes().size > before }
            words().onLast().performMouseInput { click(androidx.compose.ui.geometry.Offset(12f, 8f)) }
            tapped(2)
            assertTrue(ship.pokes.none { it.app == "hood" }, "nothing is installed by a tap")
        }
    }

    // Posted code runs only after its window is confirmed, from the chat and
    // from a thread, and what it printed stays between the reader and the ship.
    private fun codeApp(author: String, story: String, dojo: FakeShip.FakeDojo = FakeShip.FakeDojo(), block: ComposeUiTest.(FakeShip, FakeShip.FakeDojo) -> Unit) = app(
        seed = { messages().upsert(MessageEntity("~bus", "~bus/170141184506", author, 1_000, story, "/chat")) },
        setup = { this.dojo = dojo },
    ) { ship ->
        onNodeWithText("DMs").performClick()
        onNodeWithText("~bus").performClick()
        waitUntil(timeoutMillis = 5_000) { !showing("Select a chat to begin") }
        block(ship, dojo)
    }

    private fun ComposeUiTest.confirmRun() {
        waitUntil(timeoutMillis = 5_000) { onAllNodes(hasText("Run") and androidx.compose.ui.test.isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithText("Run").performClick()
    }

    private fun ComposeUiTest.openThread() {
        val menu = { onAllNodesWithText("Reply in thread").fetchSemanticsNodes().isNotEmpty() }
        for (attempt in 1..3) {
            onAllNodesWithContentDescription("Message actions").onFirst().performClick()
            if (runCatching { waitUntil(timeoutMillis = 1_500) { menu() } }.isSuccess) break
        }
        onNodeWithText("Reply in thread").performClick()
    }

    @Test
    fun `posted Hoon runs on our ship once confirmed, from the chat and from a thread`() {
        val dojo = FakeShip.FakeDojo().apply { run = { listOf(FakeShip.FakeDojo.tan("4"), FakeShip.FakeDojo.CLEARED, FakeShip.FakeDojo.PROMPT) } }
        codeApp("~bus", """[{"block":{"code":{"code":"(add 2 2)","lang":"hoon"}}}]""", dojo) { ship, _ ->
            val run = { onAllNodesWithText("Run…") }
            waitUntil(timeoutMillis = 5_000) { run().fetchSemanticsNodes().isNotEmpty() }
            run().onLast().performClick()
            waitUntil(timeoutMillis = 5_000) { showing("Run this on ~zod?") }
            assertTrue(onAllNodesWithText("Posted by ~bus", substring = true).fetchSemanticsNodes().isNotEmpty())
            assertTrue(onAllNodesWithText("full control of your node", substring = true).fetchSemanticsNodes().isNotEmpty())
            // Enter does not confirm, and Cancel runs nothing.
            onAllNodes(isRoot()).onLast().performKeyInput { pressKey(Key.Enter) }
            mainClock.advanceTimeBy(1_000)
            onAllNodes(isRoot()).onLast().performKeyInput { pressKey(Key.Enter) }
            waitForIdle()
            onNodeWithText("Cancel").performClick()
            waitUntil(timeoutMillis = 5_000) { !showing("Run this on ~zod?") }
            assertTrue(ship.pokesTo("dojo").isEmpty() && ship.subscribed.none { it.startsWith("dojo") }, "nothing before it is confirmed")

            run().onLast().performClick()
            confirmRun()
            waitUntil(timeoutMillis = 10_000) { showing("Ran on ~zod") && showing("4") }
            assertEquals(listOf("(add 2 2)"), dojo.ran.toList())
            onNodeWithText("Close").performClick()
            waitUntil(timeoutMillis = 5_000) { ship.deleted.isNotEmpty() }

            val before = run().fetchSemanticsNodes().size
            openThread()
            waitUntil(timeoutMillis = 5_000) { run().fetchSemanticsNodes().size > before }
            run().onLast().performClick()
            confirmRun()
            waitUntil(timeoutMillis = 10_000) { showing("Ran on ~zod") && dojo.ran.size == 2 }
            assertTrue(ship.pokes.all { it.app == "dojo" || "(add 2 2)" !in it.json.toString() }, "nothing is posted back")
        }
    }

    @Test
    fun `an install posted as words names its publisher, and goes on after its window is closed`() {
        val slow = FakeShip.FakeDojo().apply { run = { Thread.sleep(1_500); listOf("""{"txt":">="}""", FakeShip.FakeDojo.CLEARED, FakeShip.FakeDojo.PROMPT) } }
        codeApp("~bus", """[{"inline":["try |install ",{"ship":"~sampel-palnet"}," %my-app"]}]""", slow) { ship, dojo ->
            waitUntil(timeoutMillis = 5_000) { showing("Install…") }
            onAllNodesWithText("Install…").onLast().performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("This installs %my-app from ~sampel-palnet", substring = true).fetchSemanticsNodes().isNotEmpty() }
            assertTrue(showing("|install ~sampel-palnet %my-app"), "the command itself")
            confirmRun()
            waitUntil(timeoutMillis = 5_000) { showing("Running on ~zod") }
            onNodeWithText("Close").performClick()
            waitUntil(timeoutMillis = 10_000) { dojo.ran.toList() == listOf("|install ~sampel-palnet %my-app") && ship.deleted.isNotEmpty() }
        }
    }

    @Test
    fun `a failed run says so, and other code has no Run`() {
        val dojo = FakeShip.FakeDojo().apply { run = { listOf(FakeShip.FakeDojo.tan("dojo: hoon expression failed"), FakeShip.FakeDojo.CLEARED, FakeShip.FakeDojo.PROMPT) } }
        codeApp("~zod", """[{"block":{"code":{"code":"!!","lang":"text"}}},{"block":{"code":{"code":"print(2)","lang":"python"}}}]""", dojo) { _, _ ->
            waitUntil(timeoutMillis = 5_000) { showing("Run…") }
            assertEquals(1, onAllNodesWithText("Run…").fetchSemanticsNodes().size)
            onNodeWithText("Run…").performClick()
            waitUntil(timeoutMillis = 5_000) { showing("You posted this. It runs with full control of your node.") }
            confirmRun()
            waitUntil(timeoutMillis = 10_000) { showing("It did not finish") && showing("It failed on your node.") }
        }
    }

    // "Dropdown instead of panes": in a window too narrow for list, chat
    // and thread side by side, the thread opens over the chat, the list
    // stays, and closing the thread brings the chat back.
    @Test
    fun `in a narrower window a thread opens over the chat, beside the list`() = app(width = 900.dp, seed = {
        messages().upsert(MessageEntity("~bus", "~bus/170141184506", "~bus", 1_000, """[{"inline":["shall we meet"]}]""", "/chat"))
    }) {
        onNodeWithText("DMs").performClick()
        waitUntil(timeoutMillis = 5_000) { showing("shall we meet") }
        onNodeWithText("~bus").performClick()
        waitUntil(timeoutMillis = 5_000) { !showing("Select a chat to begin") }
        // 900dp used to fold the list away as soon as a chat opened.
        assertTrue(showing("DMs"), "the list is still beside the chat")
        val opened = { onAllNodesWithText("Reply in thread").fetchSemanticsNodes().isNotEmpty() }
        for (attempt in 1..3) {
            onAllNodesWithContentDescription("Message actions").onFirst().performClick()
            if (runCatching { waitUntil(timeoutMillis = 1_500) { opened() } }.isSuccess) break
        }
        onNodeWithText("Reply in thread").performClick()
        val threadOpen = { onAllNodesWithText("Thread").fetchSemanticsNodes().isNotEmpty() }
        waitUntil(timeoutMillis = 5_000) { threadOpen() }
        assertTrue(showing("DMs"), "the list stays")
        kotlin.test.assertEquals(1, onAllNodes(hasSetTextAction() and !androidx.compose.ui.test.hasContentDescription("Search")).fetchSemanticsNodes().size, "the thread's composer alone, over the chat")
        onNodeWithContentDescription("Close").performClick()
        waitUntil(timeoutMillis = 5_000) { !threadOpen() }
        kotlin.test.assertEquals(1, onAllNodes(hasSetTextAction() and !androidx.compose.ui.test.hasContentDescription("Search")).fetchSemanticsNodes().size, "the chat's composer is back")
        assertTrue(present("Message actions"), "the chat is back")
    }

    private fun ComposeUiTest.press(key: Key, ctrl: Boolean = false) =
        onAllNodes(isRoot()).onFirst().performKeyInput { if (ctrl) withKeyDown(Key.CtrlLeft) { pressKey(key) } else pressKey(key) }

    // A shortcut's handler was in the list view, which is not drawn while a
    // section is: Ctrl+, in the profile did nothing, then opened Settings
    // as soon as Escape had left the profile.
    @Test
    fun `a shortcut works from inside a section, and Escape then leaves for good`() = app {
        onNodeWithContentDescription("My profile").performClick()
        waitUntil(timeoutMillis = 5_000) { showing("Nothing here yet") }
        press(Key.Comma, ctrl = true)
        waitUntil(timeoutMillis = 5_000) { showing("Appearance") }
        assertTrue(!showing("Nothing here yet"), "the profile is put down")
        press(Key.Escape)
        home()
        Thread.sleep(500)
        waitForIdle()
        assertTrue(!showing("Appearance"), "Settings does not come back")
    }

    // The profile asked before dropping edits only on Android's back:
    // on desktop Escape, and a shortcut, dropped them without a word.
    @Test
    fun `edits in the profile ask before Escape or a shortcut leave them`() = app {
        onNodeWithContentDescription("My profile").performClick()
        waitUntil(timeoutMillis = 5_000) { showing("Nothing here yet") }
        onNodeWithText("Edit").performClick()
        waitUntil(timeoutMillis = 5_000) { onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
        onAllNodes(hasSetTextAction())[0].performTextInput("Zod")
        press(Key.Escape)
        waitUntil(timeoutMillis = 5_000) { showing("Discard your changes?") }
        onNode(hasText("Cancel") and androidx.compose.ui.test.hasAnyAncestor(androidx.compose.ui.test.isDialog())).performClick()
        waitUntil(timeoutMillis = 5_000) { !showing("Discard your changes?") }
        assertTrue(showing("Edit profile") && showing("Zod"), "still editing, the edit kept")
        press(Key.Comma, ctrl = true)
        waitUntil(timeoutMillis = 5_000) { showing("Discard your changes?") }
        assertTrue(!showing("Appearance"))
        onNodeWithText("Discard").performClick()
        waitUntil(timeoutMillis = 5_000) { showing("Appearance") }
        assertTrue(!showing("Edit profile"), "where the shortcut was going")
    }

    @Test
    fun `the sidebar's My profile opens the page to read, and Escape leaves it with no question`() = app {
        onNodeWithContentDescription("My profile").performClick()
        waitUntil(timeoutMillis = 5_000) { showing("Nothing here yet") }
        assertTrue(onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isEmpty(), "no form until Edit")
        assertTrue(onAllNodes(hasText("Edit")).fetchSemanticsNodes().isNotEmpty(), "Edit is offered")
        press(Key.Escape)
        home()
        assertTrue(!showing("Nothing here yet") && !showing("Discard your changes?"))
    }

    // A tapped calendar reminder (iOS) set the calendar's flag under the
    // section open at the time: nothing showed, and back seemed dead.
    @Test
    fun `a tapped calendar reminder opens the calendar over an open section`() = app {
        onNodeWithContentDescription("My profile").performClick()
        waitUntil(timeoutMillis = 5_000) { showing("Nothing here yet") }
        io.nisfeb.talon.notify.OpenNoticeRequests.request(io.nisfeb.talon.calendar.CALENDAR_PUSH_PREFIX + "nowhere")
        waitUntil(timeoutMillis = 5_000) { showing("The Today widget on the home page can install it.") }
        assertTrue(!showing("Nothing here yet"))
        press(Key.Escape)
        home()
    }

    // ---- Calendar meetings (the calendar app's version 34) ----

    private val hour = 3_600_000L
    /** Noon today, where the device is; the calendar's zone is UTC, so this is also each row's wall clock. */
    private val noon = java.time.LocalDate.now().atTime(12, 0).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
    private val planningMeta =
        """{"name":"Planning","conference":"https://meet.google.com/abc-defg-hij",""" +
            """"guests":[{"email":"ana@example.com","name":"Ana","status":"accepted"},{"email":"me@example.com","status":"needs-action","self":true}],""" +
            """"ships":[{"ship":"~bus","status":"tentative"}]}"""
    /** One invitation from ~nec, unanswered; its host's last one went on Work. */
    private val gardenParty =
        """[{"key":"~nec/inv1","host":"~nec","uid":"inv1","name":"Garden party","start_ms":${noon + 5 * hour},"status":"","cal":"","route":"work","ships":[{"ship":"~zod","status":"needs-action"}],"at_ms":1}]"""

    /**
     * A ship whose calendar has a daily standup, a Google meeting this ship
     * is asked to, and a copy of ~nec's event. [invites] null is a calendar
     * older than 34, whose invites.json is a 404.
     */
    private fun withCalendar(invites: String? = "[]", more: FakeShip.FakeCalendar.() -> Unit = {}): FakeShip.() -> Unit = {
        calendar = FakeShip.FakeCalendar().apply {
            calendars = """[{"id":"default","name":"Personal","kind":"local"},{"id":"work","name":"Work","kind":"google"}]"""
            rows = """[
                {"id":"s1","cal":"default","idx":7,"cat":"timed","kind":"rrule","meta":{"name":"Standup"},"l":$noon,"r":${noon + 15 * 60_000L}},
                {"id":"g1","cal":"work","meta":$planningMeta,"l":${noon + hour},"r":${noon + 2 * hour}},
                {"id":"c1","cal":"default","meta":{"name":"Seed swap","host":"~nec","ships":[{"ship":"~nec","status":"accepted"},{"ship":"~zod","status":"needs-action","self":true}]},"l":${noon + 3 * hour},"r":${noon + 4 * hour}}
            ]"""
            events["s1"] = """{"id":"s1","cal":"default","cat":"timed","kind":"rrule","start_ms":${noon - 7 * 24 * hour},"zone":"UTC","dur_min":15,"fin":"dur","args":{"rrule":"FREQ=DAILY"},"meta":{"name":"Standup"}}"""
            events["g1"] = """{"id":"g1","cal":"work","cat":"timed","kind":"once","start_ms":${noon + hour},"zone":"UTC","dur_min":60,"fin":"dur","meta":$planningMeta}"""
            this.invites = invites
            more()
        }
    }

    private fun ComposeUiTest.openCalendar() {
        onNodeWithContentDescription("Calendar").performClick()
        waitUntil(timeoutMillis = 10_000) { showing("Standup") }
    }

    private fun ComposeUiTest.field(label: String) = onNode(hasSetTextAction() and androidx.compose.ui.test.hasText(label))

    /** Standup's occurrence today, opened, renamed, and saved as this one only; [kept] is the calendar it is said to stay on. */
    private fun ComposeUiTest.renameThisStandupOnly(kept: String? = null) {
        onNodeWithText("Standup").performClick()
        waitUntil(timeoutMillis = 5_000) { showing("Close") }
        onNodeWithText("Edit").performClick()
        waitUntil(timeoutMillis = 10_000) { showing("This change applies to") }
        onNodeWithText("This one only").performScrollTo().performClick()
        field("Name").performTextReplacement("Standup, moved")
        if (kept != null) {
            // A calendar picked for it was dropped without a word: none is offered.
            waitUntil(timeoutMillis = 5_000) { showing("This one stays on $kept, with its series.") }
            assertTrue(onAllNodes(androidx.compose.ui.test.hasText("Work") and androidx.compose.ui.test.hasAnyAncestor(androidx.compose.ui.test.isDialog())).fetchSemanticsNodes().isEmpty())
        }
        onAllNodesWithText("Save")[0].performClick()
    }

    @Test
    fun `this one only is one edit-at on a calendar that has it, and invitations are read after the month`() = app(
        setup = withCalendar {
            onPoke = { if ("edit-at" in it) rows = rows.replace("\"name\":\"Standup\"", "\"name\":\"Standup, moved\"") }
        },
    ) { ship ->
        val cal = ship.calendar!!
        Thread.sleep(1_000)
        assertTrue(ship.requests.none { it.endsWith("/invites.json") }, "nothing of invitations before the calendar is opened")
        val opened = ship.requests.size
        openCalendar()
        waitUntil(timeoutMillis = 5_000) { ship.requests.any { it.endsWith("/invites.json") } }
        val asked = ship.requests.toList()
        val month = (opened until asked.size).firstOrNull { asked[it].endsWith("/window.json") }
        assertTrue(month != null && asked.indexOfFirst { it.endsWith("/invites.json") } > month, "the month first, then invitations: $asked")
        // One occurrence stays with its series, as on the calendar's page,
        // so home is the series' own and no cal goes; none is offered.
        renameThisStandupOnly(kept = "Personal")
        waitUntil(timeoutMillis = 5_000) { cal.pokes.isNotEmpty() }
        waitUntil(timeoutMillis = 10_000) { showing("Standup, moved") && !showing("syncing") }
        assertEquals(
            listOf("""{"action":"edit-at","id":"s1","home":"default","at_ms":$noon,"cat":"timed","meta":{"name":"Standup, moved"},"kind":"once","start_ms":$noon,"zone":"UTC","fin":"dur","dur_min":15}"""),
            cal.pokes.toList(),
            "one step, nothing added and nothing skipped",
        )
    }

    @Test
    fun `on a calendar older than invitations, this one only adds the one-off and then skips the occurrence`() = app(setup = withCalendar(invites = null)) { ship ->
        val cal = ship.calendar!!
        openCalendar()
        renameThisStandupOnly()
        waitUntil(timeoutMillis = 10_000) { cal.pokes.size >= 2 }
        assertTrue("\"add-event\"" in cal.pokes[0] && "Standup, moved" in cal.pokes[0], cal.pokes[0])
        assertEquals("""{"action":"skip-event","id":"s1","idx":7}""", cal.pokes[1])
        assertTrue(cal.pokes.none { "edit-at" in it })
        assertTrue(!showing("invitation"), "no invitations on a calendar without them")
        // Its 404 is remembered: the save did not ask again.
        assertEquals(1, ship.requests.count { it.endsWith("/invites.json") })
    }

    // Not knowing is not knowing yes: a hiccup on invites.json keeps the
    // two steps every calendar takes.
    @Test
    fun `when the calendar's invitations cannot be read, this one only stays add then skip`() = app(setup = withCalendar { invitesFail = true }) { ship ->
        val cal = ship.calendar!!
        openCalendar()
        renameThisStandupOnly()
        waitUntil(timeoutMillis = 10_000) { cal.pokes.size >= 2 }
        assertTrue("\"add-event\"" in cal.pokes[0] && "skip-event" in cal.pokes[1], cal.pokes.toString())
        assertTrue(cal.pokes.none { "edit-at" in it })
    }

    // The calendar acks every poke and refuses after, keeping why in
    // outcomes.json, as its own page reads it. A refused edit-at must not
    // fall back to add and skip: the ship has the feature, and said no to
    // this one.
    @Test
    fun `an edit-at the calendar takes and then refuses reopens the editor with why, and nothing else is sent`() = app(
        setup = withCalendar { refuseLater = { if ("edit-at" in it) "no repeating event has an occurrence there, or the new one could not be read" else null } },
    ) { ship ->
        val cal = ship.calendar!!
        openCalendar()
        renameThisStandupOnly()
        waitUntil(timeoutMillis = 10_000) { showing("Not saved: no repeating event has an occurrence there, or the new one could not be read") }
        assertTrue(onAllNodes(hasSetTextAction() and androidx.compose.ui.test.hasText("Standup, moved")).fetchSemanticsNodes().isNotEmpty(), "the edit is still there")
        assertEquals(1, cal.pokes.size)
        assertTrue(cal.outcomesRead.get() > 0)
    }

    // Taken is not kept: skipped on the add's ack alone, the occurrence
    // was lost whenever the calendar then refused the add.
    @Test
    fun `on an older calendar, an add it refuses leaves the occurrence and reopens the editor`() = app(
        setup = withCalendar(invites = null) { refuseLater = { if ("add-event" in it) "the event could not be read: its name, kind, start or rule" else null } },
    ) { ship ->
        val cal = ship.calendar!!
        openCalendar()
        renameThisStandupOnly()
        waitUntil(timeoutMillis = 10_000) { showing("Not saved: the event could not be read: its name, kind, start or rule") }
        assertEquals(1, cal.pokes.size, "no skip: ${cal.pokes}")
    }

    // The add kept, the skip refused: both are on the calendar, said so,
    // and the editor stays shut, or saving again adds a third.
    @Test
    fun `on an older calendar, a skip it refuses says both are kept`() = app(
        setup = withCalendar(invites = null) { refuseLater = { if ("skip-event" in it) "no such occurrence" else null } },
    ) { ship ->
        val cal = ship.calendar!!
        openCalendar()
        renameThisStandupOnly()
        waitUntil(timeoutMillis = 10_000) { showing("kept the old one too") }
        assertEquals(2, cal.pokes.size)
        assertTrue(!showing("This change applies to"), "the editor stays shut")
    }

    // Leaving while a busy ship has the save: the refusal is still found,
    // and said when the calendar is opened again.
    @Test
    fun `a save refused after the calendar was left is said when it opens again`() = app(
        setup = withCalendar {
            hold = kotlinx.coroutines.CompletableDeferred()
            refuseLater = { if ("edit-at" in it) "no repeating event has an occurrence there, or the new one could not be read" else null }
        },
    ) { ship ->
        val cal = ship.calendar!!
        openCalendar()
        renameThisStandupOnly()
        waitUntil(timeoutMillis = 5_000) { ship.requests.any { it.endsWith("/calendar.calendar") } }
        onNodeWithContentDescription("Chats").performClick()
        home()
        cal.hold!!.complete(Unit)
        waitUntil(timeoutMillis = 10_000) { cal.outcomesRead.get() > 0 }
        waitForIdle()
        onNodeWithContentDescription("Calendar").performClick()
        waitUntil(timeoutMillis = 10_000) { showing("\"Standup, moved\" was not saved: no repeating event has an occurrence there") }
    }

    /** The task list's one add button, then the form's name and Save. */
    private fun ComposeUiTest.addTaskThroughForm(name: String) {
        onNodeWithText("Add task").performClick()
        field("Name").performTextInput(name)
        onAllNodesWithText("Save")[0].performClick()
    }

    /** A task typed into the calendar's task list and added. */
    private fun ComposeUiTest.addTask(name: String) {
        // The calendar's own way to its tasks, not the menu's Tasks entry before it.
        onAllNodesWithContentDescription("Tasks").onLast().performClick()
        waitUntil(timeoutMillis = 5_000) { showing("Open") }
        addTaskThroughForm(name)
    }

    // A user, 2026-11-17: "I would love to be able to click the todo icon
    // in the sidebar and go to the todo list management area instead of
    // having to go to calendar THEN todo THEN add something."
    @Test
    fun `Tasks in the menu opens the task list, a task is added there, and the menu leaves it`() = app(setup = withCalendar()) { ship ->
        onNodeWithContentDescription("Tasks").performClick()
        waitUntil(timeoutMillis = 10_000) { showing("Add task") }
        assertTrue(!showing("Standup"), "the task list, not the month")
        addTaskThroughForm("Buy bread")
        waitUntil(timeoutMillis = 10_000) { ship.requests.any { it.endsWith("/calendar.calendar") } }
        // The calendar is its own entry still, on its month.
        onNodeWithContentDescription("Calendar").performClick()
        waitUntil(timeoutMillis = 10_000) { showing("Standup") }
        // Two are named Tasks on the calendar: the menu's is the first.
        onAllNodesWithContentDescription("Tasks")[0].performClick()
        waitUntil(timeoutMillis = 10_000) { showing("Add task") && !showing("Standup") }
        onNodeWithContentDescription("Chats").performClick()
        home()
    }

    // As the Mail tab was on a phone (2026-10-17): a saved tab with no
    // rail to leave it by.
    @Test
    fun `with no rail, a saved Tasks tab is the task list with a way out`() {
        val ui = InMemoryUiSettings()
        app(ui = ui, width = 600.dp, setup = withCalendar()) {
            // Where the drawer and a saved tab land.
            ui.setActiveRailTab(RailTab.Tasks)
            waitUntil(timeoutMillis = 10_000) { showing("Add task") }
            tap("Chats")
            waitUntil(timeoutMillis = 5_000) { present("New message") }
            // The Calendar tab, the same.
            ui.setActiveRailTab(RailTab.Calendar)
            waitUntil(timeoutMillis = 10_000) { showing("Standup") }
            tap("Chats")
            waitUntil(timeoutMillis = 5_000) { present("New message") }
        }
    }

    // The task's refusal came back to the screen that added it, gone by
    // then, and that screen's callback cleared it from what the calendar
    // says on opening: never said at all.
    @Test
    fun `a task refused after the calendar was left is said when it opens again`() = app(
        setup = withCalendar {
            hold = kotlinx.coroutines.CompletableDeferred()
            refuseLater = { if ("Buy bread" in it) "the task could not be read" else null }
        },
    ) { ship ->
        val cal = ship.calendar!!
        openCalendar()
        addTask("Buy bread")
        waitUntil(timeoutMillis = 5_000) { ship.requests.any { it.endsWith("/calendar.calendar") } }
        onNodeWithContentDescription("Chats").performClick()
        home()
        cal.hold!!.complete(Unit)
        waitUntil(timeoutMillis = 10_000) { cal.outcomesRead.get() > 0 }
        waitForIdle()
        onNodeWithContentDescription("Calendar").performClick()
        waitUntil(timeoutMillis = 10_000) { showing("\"Buy bread\" was not added: the task could not be read") }
    }

    @Test
    fun `a task refused while the calendar is open is said there once and not again`() = app(
        setup = withCalendar { refuseLater = { if ("Buy bread" in it) "the task could not be read" else null } },
    ) { ship ->
        openCalendar()
        addTask("Buy bread")
        waitUntil(timeoutMillis = 10_000) { showing("\"Buy bread\" was not added: the task could not be read") }
        onNodeWithContentDescription("Chats").performClick()
        home()
        openCalendar()
        waitForIdle()
        assertTrue(!showing("was not added"), "said once")
    }

    // A card for an event the calendar then refused pointed at nothing.
    @Test
    fun `a new event's card goes to its chat only once the calendar has kept it`() = app(
        seed = { messages().upsert(MessageEntity("~bus", "~bus/170141184506", "~bus", 1_000, """[{"inline":["hello there"]}]""", "/chat")) },
        setup = withCalendar { refuseLater = { if ("Refused tea" in it) "the event could not be read: its name, kind, start or rule" else null } },
    ) { ship ->
        openCalendar()
        onNodeWithContentDescription("New event").performClick()
        waitUntil(timeoutMillis = 5_000) { showing("Also post to a chat") }
        field("Name").performTextInput("Refused tea")
        onNodeWithText("Also post to a chat…").performScrollTo().performClick()
        waitUntil(timeoutMillis = 5_000) { showing("Post the event to which chat?") }
        onAllNodes(androidx.compose.ui.test.hasText("~bus") and androidx.compose.ui.test.hasAnyAncestor(androidx.compose.ui.test.isDialog()))[0].performClick()
        waitUntil(timeoutMillis = 5_000) { showing("Posts to") }
        onAllNodesWithText("Save")[0].performClick()
        waitUntil(timeoutMillis = 10_000) { showing("Not saved: the event could not be read") }
        assertTrue(ship.pokesTo("chat").isEmpty(), "nothing posted for a refused event")
        assertTrue(showing("Posts to"), "the editor back with where the card was to go")
        field("Refused tea").performTextReplacement("Tea")
        onAllNodesWithText("Save")[0].performClick()
        waitUntil(timeoutMillis = 10_000) { ship.pokesTo("chat").any { "Tea" in it.json.toString() } }
    }

    // A change the calendar keeps says nothing more: no refusal of it, and
    // one an hour old, said or not, is not this one's.
    @Test
    fun `a change the calendar keeps is not said refused, whatever its record holds`() = app(
        setup = withCalendar {
            refusals += """{"at_ms":${System.currentTimeMillis() - hour},"action":"edit-at","id":"s1","from":"","why":"an old one"}"""
            onPoke = { if ("edit-at" in it) rows = rows.replace("\"name\":\"Standup\"", "\"name\":\"Standup, moved\"") }
        },
    ) { ship ->
        val cal = ship.calendar!!
        openCalendar()
        renameThisStandupOnly()
        waitUntil(timeoutMillis = 10_000) { cal.outcomesRead.get() > 0 }
        waitForIdle()
        assertTrue(!showing("Not saved") && !showing("an old one"))
    }

    @Test
    fun `a Google invitation shows its link and guests, and the owner's answer is an rsvp the details then show`() = app(
        setup = withCalendar {
            onPoke = { if ("\"rsvp\"" in it) rows = rows.replace("\"email\":\"me@example.com\",\"status\":\"needs-action\"", "\"email\":\"me@example.com\",\"status\":\"tentative\"") }
        },
    ) { ship ->
        val cal = ship.calendar!!
        openCalendar()
        onNodeWithText("Planning").performClick()
        waitUntil(timeoutMillis = 5_000) { showing("Guests: Ana (going), ~bus (maybe)") }
        assertTrue(showing("Join") && !showing("me@example.com"), "the link, and the owner is not among the guests")
        val before = ship.requests.size
        onNodeWithText("Maybe").performClick()
        waitUntil(timeoutMillis = 5_000) { cal.pokes.isNotEmpty() }
        assertEquals(listOf("""{"action":"rsvp","id":"g1","home":"work","status":"tentative"}"""), cal.pokes.toList())
        assertTrue(cal.answers.isEmpty(), "an rsvp, not an invitation's answer")
        // Read back into the month, and the details say it.
        waitUntil(timeoutMillis = 10_000) { ship.requests.drop(before).count { it.endsWith("/window.json") } >= 2 }
        waitForIdle()
        onNodeWithText("Planning").performClick()
        waitUntil(timeoutMillis = 5_000) { onAllNodes(androidx.compose.ui.test.hasText("Maybe") and androidx.compose.ui.test.isSelected()).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun `answering a copy of another ship's event answers its invitation, which tells the host`() = app(setup = withCalendar()) { ship ->
        val cal = ship.calendar!!
        openCalendar()
        onNodeWithText("Seed swap").performClick()
        waitUntil(timeoutMillis = 5_000) { showing("From ~nec. Guests: ~nec (going)") }
        onNodeWithText("Going").performClick()
        waitUntil(timeoutMillis = 5_000) { cal.answers.isNotEmpty() }
        assertEquals(listOf("""{"key":"~nec/c1","status":"accepted","cal":"default"}"""), cal.answers.toList())
        assertTrue(cal.pokes.isEmpty(), "no rsvp for a copy")
    }

    @Test
    fun `an invitation is accepted onto the calendar picked, and then it is on the calendar and no longer counted`() = app(
        setup = withCalendar(invites = gardenParty) {
            answer = {
                invites = invites!!.replace("\"status\":\"\",\"cal\":\"\"", "\"status\":\"accepted\",\"cal\":\"default\"")
                rows = rows.trimEnd().removeSuffix("]") + """,{"id":"inv1","cal":"default","meta":{"name":"Garden party","host":"~nec"},"l":${noon + 5 * hour},"r":${noon + 6 * hour}}]"""
                """{"ok":true,"cal":"default","told":true}"""
            }
        },
    ) { ship ->
        val cal = ship.calendar!!
        openCalendar()
        waitUntil(timeoutMillis = 5_000) { showing("1 invitation") }
        onNodeWithText("1 invitation").performClick()
        waitUntil(timeoutMillis = 5_000) { showing("Garden party") && showing("from ~nec") && showing("no answer yet") }
        // Where that host's last one went, until another is picked.
        onNodeWithContentDescription("Calendar for Garden party").assertTextContains("Work")
        onNodeWithContentDescription("Calendar for Garden party").performClick()
        onNode(androidx.compose.ui.test.hasText("Personal") and androidx.compose.ui.test.hasAnyAncestor(androidx.compose.ui.test.isPopup())).performClick()
        onNodeWithContentDescription("Calendar for Garden party").assertTextContains("Personal")
        onNodeWithText("Going").performClick()
        waitUntil(timeoutMillis = 5_000) { cal.answers.isNotEmpty() }
        assertEquals(listOf("""{"key":"~nec/inv1","status":"accepted","cal":"default"}"""), cal.answers.toList())
        waitUntil(timeoutMillis = 10_000) { showing("· going") }
        onNodeWithText("Done").performClick()
        waitUntil(timeoutMillis = 10_000) { showing("Garden party") && !showing("1 invitation") }
    }

    @Test
    fun `an answer the ship refuses, one only half done, and one that never reaches it each say so`() = app(
        setup = withCalendar(invites = gardenParty) {
            answer = { null }
            refuseLater = { if ("\"rsvp\"" in it) "the event names no guest who is this calendar's owner" else null }
        },
    ) { ship ->
        val cal = ship.calendar!!
        openCalendar()
        onNodeWithText("Planning").performClick()
        waitUntil(timeoutMillis = 5_000) { showing("Guests:") }
        onNodeWithText("No").performClick()
        waitUntil(timeoutMillis = 5_000) { showing("Not answered: the event names no guest who is this calendar's owner") }
        assertEquals(1, cal.pokes.size)

        onNodeWithText("1 invitation").performClick()
        waitUntil(timeoutMillis = 5_000) { showing("Garden party") }
        onNodeWithText("Maybe").performClick()
        waitUntil(timeoutMillis = 5_000) { cal.answers.size == 1 && showing("Your node did not take the answer.") && !showing("Answering") }

        cal.answer = { """{"ok":false,"cal":"work","told":false}""" }
        onNodeWithText("Going").performClick()
        waitUntil(timeoutMillis = 5_000) { showing("The event could not be put on that calendar, and ~nec could not be told yet. The calendar tries again in about an hour.") }

        cal.answer = { """{"ok":true,"cal":"work","told":false}""" }
        onNodeWithText("Going").performClick()
        waitUntil(timeoutMillis = 5_000) { showing("Answered, but ~nec could not be told yet: their node did not answer. The calendar tries again in about an hour.") }

        cal.lose = true
        onNodeWithText("Going").performClick()
        waitUntil(timeoutMillis = 5_000) { showing("No answer from the node. Nothing was changed.") }
    }

    // The answer runs on the calendar's own scope: leaving the calendar
    // while a busy ship has not yet taken it does not lose it.
    @Test
    fun `an answer given just before leaving the calendar still reaches the ship`() = app(
        setup = withCalendar(invites = gardenParty) { hold = kotlinx.coroutines.CompletableDeferred() },
    ) { ship ->
        val cal = ship.calendar!!
        openCalendar()
        onNodeWithText("1 invitation").performClick()
        waitUntil(timeoutMillis = 5_000) { showing("Garden party") }
        onNodeWithText("Maybe").performClick()
        waitUntil(timeoutMillis = 5_000) { ship.requests.any { it.endsWith("/invites/answer") } }
        onNodeWithText("Done").performClick()
        onNodeWithContentDescription("Chats").performClick()
        home()
        val before = ship.requests.size
        cal.hold!!.complete(Unit)
        waitUntil(timeoutMillis = 5_000) { cal.answers.size == 1 }
        assertEquals("""{"key":"~nec/inv1","status":"tentative","cal":"work"}""", cal.answers.single())
        // And read back behind it, with nobody on the screen to ask.
        waitUntil(timeoutMillis = 10_000) { ship.requests.drop(before).any { it.endsWith("/invites.json") } }
    }

    @Test
    fun `the editor writes guests and a video call as the calendar's page does`() = app(setup = withCalendar()) { ship ->
        val cal = ship.calendar!!
        openCalendar()
        onNodeWithText("Planning").performClick()
        waitUntil(timeoutMillis = 5_000) { showing("Close") }
        onNodeWithText("Edit").performClick()
        waitUntil(timeoutMillis = 10_000) { showing("Video call") }
        assertTrue(showing("Keep the current link") && showing("Google Meet"), "a Google calendar, and an event with a link")
        // Google mails its guests on every change (calendar 34 writes with sendUpdates=all).
        val mails = "Google emails these guests about every change."
        assertTrue(showing(mails))
        field("ana@example.com, ~bus").performTextReplacement("~bus")
        assertTrue(!showing(mails), "ships only: their own calendars tell them")
        field("~bus").performTextReplacement("ana@example.com, ~bus, ~nec")
        assertTrue(showing(mails))
        onAllNodesWithText("Save")[0].performClick()
        waitUntil(timeoutMillis = 5_000) { cal.pokes.isNotEmpty() }
        val edited = kotlinx.serialization.json.Json.parseToJsonElement(cal.pokes.single()).jsonObject["meta"]!!.jsonObject
        // A guest kept keeps their answer, the owner stays, and the new ship has none yet.
        assertEquals("""[{"ship":"~bus","status":"tentative"},{"ship":"~nec","status":"needs-action"}]""", edited["ships"].toString())
        assertEquals(
            """[{"email":"me@example.com","status":"needs-action","self":true},{"email":"ana@example.com","name":"Ana","status":"accepted"}]""",
            edited["guests"].toString(),
        )
        assertEquals("\"https://meet.google.com/abc-defg-hij\"", edited["conference"].toString())
        assertTrue("call" !in edited, "Keep leaves meta alone")

        // A new event on the local calendar: no Meet offered, and an email refused.
        onNodeWithContentDescription("New event").performClick()
        waitUntil(timeoutMillis = 5_000) { showing("Time zone, reminders, guests") }
        onNodeWithText("Time zone, reminders, guests").performScrollTo().performClick()
        waitUntil(timeoutMillis = 5_000) { showing("Video call") }
        assertTrue(!showing("Google Meet") && !showing("Keep the current link"))
        field("Name").performTextInput("Tea")
        field("Guests, comma separated").performTextInput("bo@example.com, ~nec")
        assertTrue(!showing(mails), "not a Google calendar")
        onAllNodesWithText("Save")[0].performClick()
        waitUntil(timeoutMillis = 5_000) { showing("Email guests need a calendar linked to Google") }
        assertEquals(1, cal.pokes.size)

        // On the Google calendar it goes, with a Meet asked for.
        onNode(androidx.compose.ui.test.hasText("Work") and androidx.compose.ui.test.hasAnyAncestor(androidx.compose.ui.test.isDialog())).performScrollTo().performClick()
        onNodeWithText("Google Meet").performScrollTo().performClick()
        onAllNodesWithText("Save")[0].performClick()
        waitUntil(timeoutMillis = 5_000) { cal.pokes.size == 2 }
        val added = kotlinx.serialization.json.Json.parseToJsonElement(cal.pokes[1]).jsonObject
        assertEquals("add-event", added["action"]!!.jsonPrimitive.content)
        assertEquals(
            """{"name":"Tea","ships":[{"ship":"~nec","status":"needs-action"}],"guests":[{"email":"bo@example.com","status":"needs-action"}],"call":"meet"}""",
            added["meta"].toString(),
        )
    }

    // A copy's guests and call are its host's: the calendar ignores them
    // on the copy, so the editor does not offer them there.
    @Test
    fun `a copy of another ship's event is edited without guests or a video call`() = app(
        setup = withCalendar {
            events["c1"] = """{"id":"c1","cal":"default","cat":"timed","kind":"once","start_ms":${noon + 3 * hour},"zone":"UTC","dur_min":60,"fin":"dur","meta":{"name":"Seed swap","host":"~nec","ships":[{"ship":"~nec","status":"accepted"},{"ship":"~zod","status":"needs-action","self":true}]}}"""
        },
    ) { ship ->
        val cal = ship.calendar!!
        openCalendar()
        onNodeWithText("Seed swap").performClick()
        waitUntil(timeoutMillis = 5_000) { showing("Close") }
        onNodeWithText("Edit").performClick()
        waitUntil(timeoutMillis = 10_000) { onAllNodes(hasSetTextAction() and androidx.compose.ui.test.hasText("Seed swap")).fetchSemanticsNodes().isNotEmpty() }
        assertTrue(!showing("Guests, comma separated") && !showing("Video call"), "the host's guests are not offered")
        field("Seed swap").performTextReplacement("Seed swap, mine")
        onAllNodesWithText("Save")[0].performClick()
        waitUntil(timeoutMillis = 5_000) { cal.pokes.isNotEmpty() }
        // Its meta as it came, host and guests and all: replaced whole on an edit.
        val meta = kotlinx.serialization.json.Json.parseToJsonElement(cal.pokes.single()).jsonObject["meta"]!!.jsonObject
        assertEquals(
            kotlinx.serialization.json.Json.parseToJsonElement(
                """{"name":"Seed swap, mine","host":"~nec","ships":[{"ship":"~nec","status":"accepted"},{"ship":"~zod","status":"needs-action","self":true}]}""",
            ),
            meta,
        )
    }

    // ---- Recording a 1:1 call (sneagan chose the chat notice, 2026-10-17) ----

    /** A call's media, as the test feeds it; [chatAtTap] is how many chat pokes there were when audio was first tapped. */
    private class RecordedEngine(val ship: FakeShip) : io.nisfeb.talon.call.CallEngine {
        private val desc = io.nisfeb.talon.call.SessionDesc("v=0\na=fingerprint:sha-256 AA:BB\n", "sha-256 AA:BB")
        override val state = kotlinx.coroutines.flow.MutableStateFlow(io.nisfeb.talon.call.MediaState.Idle)
        override suspend fun createOffer() = desc
        override suspend fun acceptOffer(remote: io.nisfeb.talon.call.SessionDesc) = desc
        override suspend fun setAnswer(remote: io.nisfeb.talon.call.SessionDesc) = Unit
        override fun setMuted(muted: Boolean) = Unit
        override val video = kotlinx.coroutines.flow.MutableStateFlow(io.nisfeb.talon.call.VideoState())
        override suspend fun setCameraEnabled(enabled: Boolean) = false
        @Volatile var remote: ((ByteArray, Int) -> Unit)? = null
        @Volatile var chatAtTap = -1
        override fun onPcm(mic: ((pcm: ByteArray, sampleRate: Int) -> Unit)?, remote: ((pcm: ByteArray, sampleRate: Int) -> Unit)?) {
            if (remote != null && chatAtTap < 0) chatAtTap = ship.pokesTo("chat").size
            this.remote = remote
        }
        override fun close() = Unit
    }

    private val callingShip: FakeShip.() -> Unit = {
        scries["trunk/policy"] = "{}"
        scries["trunk/version"] = """{"wire":${io.nisfeb.talon.call.TrunkWire.WIRE_VERSION}}"""
    }

    /** ~bus rings, and the call is answered and live. */
    private fun ComposeUiTest.liveCallFromBus(ship: FakeShip, engine: RecordedEngine) = liveCallFromBus(ship, engine.state)

    private fun ComposeUiTest.liveCallFromBus(ship: FakeShip, media: kotlinx.coroutines.flow.MutableStateFlow<io.nisfeb.talon.call.MediaState>) {
        waitUntil(timeoutMillis = 10_000) { ship.subIds.containsKey("trunk/calls") }
        fun fact(json: String) = runBlocking { ship.emit("""{"id":${ship.subIds.getValue("trunk/calls")},"response":"diff","json":$json}""") }
        fact("""{"recv":{"from":"~bus","sig":{"ring":{"id":"r1"}}}}""")
        waitUntil(timeoutMillis = 10_000) { onAllNodesWithContentDescription("Answer").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithContentDescription("Answer").performClick()
        fact("""{"recv":{"from":"~bus","sig":{"offer":{"id":"r1","sdp":"v=0\na=fingerprint:sha-256 AA:BB\n","fpr":"sha-256 AA:BB"}}}}""")
        media.value = io.nisfeb.talon.call.MediaState.Live
        waitUntil(timeoutMillis = 10_000) { showing("· 00:0") }
    }

    private fun ComposeUiTest.recordTheCall() {
        onAllNodesWithContentDescription("More call options")[0].performClick()
        onAllNodesWithText("Record")[0].performClick()
        waitUntil(timeoutMillis = 5_000) { showing("in your chat with") }
        onNodeWithText("Start recording").performClick()
    }

    private fun chatSaid(ship: FakeShip, text: String) = ship.pokesTo("chat").any { text in it.json.toString() }

    @Test
    fun `a call is recorded only after the DM tells them, and is offered when it ends`() {
        lateinit var engine: RecordedEngine
        app(setup = { callingShip(); engine = RecordedEngine(this) }, calls = io.nisfeb.talon.call.CallEngineProvider { engine }) { ship ->
            liveCallFromBus(ship, engine)
            recordTheCall()
            waitUntil(timeoutMillis = 10_000) { engine.remote != null }
            assertTrue(chatSaid(ship, io.nisfeb.talon.call.CallController.RECORDING_ON))
            assertEquals(1, engine.chatAtTap, "the DM went, and was taken, before any audio was tapped")
            engine.remote!!(ByteArray(960) { 1 }, 48_000)
            onAllNodesWithContentDescription("Hang up")[0].performClick()
            waitUntil(timeoutMillis = 10_000) { chatSaid(ship, io.nisfeb.talon.call.CallController.RECORDING_OFF) }
            waitUntil(timeoutMillis = 10_000) { showing("Recording finished") }
            assertTrue(showing("Captured 1 speaker"))
        }
    }

    @Test
    fun `a call whose DM the ship refuses is not recorded`() {
        lateinit var engine: RecordedEngine
        app(setup = { callingShip(); refuse = { if (it.app == "chat") "no" else null }; engine = RecordedEngine(this) }, calls = io.nisfeb.talon.call.CallEngineProvider { engine }) { ship ->
            liveCallFromBus(ship, engine)
            recordTheCall()
            waitUntil(timeoutMillis = 10_000) { showing("Not recording") }
            assertTrue(engine.chatAtTap < 0 && engine.remote == null, "nothing tapped")
        }
    }

    // "When adding a new contact and pressing Message, it should exit you
    // out of that view to the newly created DM conversation" (sneagan,
    // 2026-10-08). The sheet set the chat and left Contacts on top of it.
    @Test
    fun `Message on a contact just added leaves Contacts for the conversation`() = app { ship ->
        onNodeWithContentDescription("More").performClick()
        onNodeWithText("People & sidebar").performClick()
        onNodeWithText("Contacts").performClick()
        waitUntil(timeoutMillis = 5_000) { showing("~address, or a word name") }
        onNodeWithText("~address, or a word name").performTextInput("~bus")
        waitForIdle()
        onNodeWithText("Add").performClick()
        waitUntil(timeoutMillis = 5_000) { ship.pokesTo("contacts").isNotEmpty() && onAllNodesWithText("~bus").fetchSemanticsNodes().isNotEmpty() }
        onAllNodesWithText("~bus")[0].performClick()
        waitUntil(timeoutMillis = 5_000) { showing("Message") }
        onNodeWithText("Message").performClick()
        waitUntil(timeoutMillis = 5_000) { !showing("~address, or a word name") }
        assertTrue(!showing("Search contacts"), "Contacts is put down")
        // The sheet is gone, so the one "Message" left is the conversation's composer.
        waitUntil(timeoutMillis = 5_000) { showing("Message") }
    }

    // ---- Getting out of a page, and landing in front (review 2026-10-17) ----

    private val busSaid: suspend AppDatabase.() -> Unit = {
        messages().upsert(MessageEntity("~bus", "~bus/170141184506", "~bus", 1_000, """[{"inline":["hello there"]}]""", "/chat"))
    }

    /** The chat with ~bus is on screen: its message, with the chat's own button beside it. */
    private fun ComposeUiTest.busChatShown() = present("Message actions") && showing("hello there")

    /** ~bus's chat, then the page of ~bus/crew from the reference in it. */
    private fun ComposeUiTest.groupPageFromChat() {
        onNodeWithText("DMs").performClick()
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("~bus").fetchSemanticsNodes().isNotEmpty() }
        onAllNodesWithText("~bus")[0].performClick()
        waitUntil(timeoutMillis = 5_000) { showing("Referenced post") }
        onNodeWithText("Referenced post").performClick()
        waitUntil(timeoutMillis = 5_000) { showing("You haven't joined this group") }
    }

    // A group's page was a plain value outside the registry: Escape closed
    // the chat hidden behind it, and a shortcut (as the rail and the iOS
    // menu) put its section down and left the page, so nothing opened.
    @Test
    fun `a group's page is left by Escape and by a shortcut, and does not come back`() = app(seed = {
        messages().upsert(MessageEntity("~bus", "~bus/170141184506", "~bus", 1_000, """[{"block":{"cite":{"group":"~bus/crew"}}}]""", "/chat"))
    }) {
        groupPageFromChat()
        press(Key.Escape)
        waitUntil(timeoutMillis = 5_000) { !showing("You haven't joined this group") }
        // Back on the chat it was opened from, which is still there.
        waitUntil(timeoutMillis = 10_000) { present("Message actions") && showing("Referenced post") }
        onNodeWithText("Referenced post").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        waitUntil(timeoutMillis = 10_000) { showing("You haven't joined this group") }
        press(Key.Comma, ctrl = true)
        waitUntil(timeoutMillis = 5_000) { showing("Appearance") }
        assertTrue(!showing("You haven't joined this group"))
        onNodeWithContentDescription("Chats").performClick()
        home()
        Thread.sleep(300)
        waitForIdle()
        assertTrue(!showing("You haven't joined this group"), "the group page went with the pick")
    }

    // An iPhone tap on a chat's notification with Talon left on Home landed
    // on Home: the chat was set behind a tab that takes the whole area.
    @Test
    fun `a chat asked for from Home or Mail is shown, on the Chats tab`() {
        val ui = InMemoryUiSettings(initialRailVisibility = RailItem.entries.associateWith { true })
        app(ui = ui, seed = busSaid) {
            onNodeWithContentDescription("Home").performClick()
            waitUntil(timeoutMillis = 5_000) { showing("Set a location") }
            io.nisfeb.talon.notify.OpenChatRequests.request("~bus", null)
            waitUntil(timeoutMillis = 5_000) { busChatShown() }
            assertTrue(!showing("Set a location"), "Home is put down")
            assertEquals(RailTab.Chats, ui.activeRailTab.value)
            onNodeWithContentDescription("Mail").performClick()
            waitUntil(timeoutMillis = 5_000) { showing("Mail runs in Grubbery") }
            // A tapped DM request in Activity goes the same way.
            io.nisfeb.talon.notify.OpenNoticeRequests.request("dm:~bus")
            waitUntil(timeoutMillis = 5_000) { busChatShown() && !showing("Mail runs in Grubbery") }
        }
    }

    // sneagan, 2026-11-06: the background picture is Home's as well as the
    // chats'. Set here in rows, where chats draw on the page, it is still
    // behind Home, out to the window's edge.
    @Test
    fun `the background picture is behind Home, in rows as well`() {
        val f = java.io.File(kotlin.io.path.createTempDirectory(prefix = "talon-picture-").toFile(), "p.png")
        val img = java.awt.image.BufferedImage(64, 64, java.awt.image.BufferedImage.TYPE_INT_RGB)
        img.createGraphics().apply { color = java.awt.Color.RED; fillRect(0, 0, 64, 64); dispose() }
        javax.imageio.ImageIO.write(img, "png", f)
        val ui = InMemoryUiSettings(initialRailVisibility = RailItem.entries.associateWith { true })
            .apply { setChatBubbles(false); setChatBackgroundImage(f.absolutePath) }
        app(ui = ui, seed = busSaid) {
            onNodeWithContentDescription("Home").performClick()
            waitUntil(timeoutMillis = 5_000) { showing("Set a location") }
            // The window's own root: the rail button's tip is a second one.
            val window = onAllNodes(isRoot()).onFirst()
            val root = window.fetchSemanticsNode().boundsInRoot
            fun edge() = window.captureToImage().toPixelMap()[(root.right - 3).toInt(), (root.height / 2).toInt()]
            waitUntil(timeoutMillis = 5_000) { edge() == androidx.compose.ui.graphics.Color.Red }
        }
    }

    // sneagan, 2026-11-30: "Groups that have been active for years having
    // no content and saying nothing has been said in here yet when you
    // first open the app is unintuitive." init-posts has only the ten
    // chats busy most lately; /heads has the newest of every one.
    @Test
    fun `a first launch shows every group's newest message, in recency order`() {
        val now = System.currentTimeMillis()
        fun post(id: String, text: String, sent: Long) =
            """{"seal":{"id":"$id","reacts":{},"replies":{},"meta":{"replyCount":0,"lastReply":null,"lastRepliers":[]}},""" +
                """"essay":{"content":[{"inline":["$text"]}],"author":"~bus","sent":$sent,"kind":"/chat","blob":null,"meta":null}}"""
        fun group(flag: String, title: String, nest: String) =
            """"$flag":{"meta":{"title":"$title"},"channels":{"$nest":{"meta":{"title":"chat"}}}}"""
        val busy = post("170141184507", "lunch at noon", now - 60 * 60_000L)
        val quiet = post("170141184400", "see you at the reunion", now - 14 * 24 * 60 * 60_000L)
        val old = post("170141184300", "anyone still here", now - 365 * 24 * 60 * 60_000L)
        app(ui = InMemoryUiSettings(initialFolderItemOrder = io.nisfeb.talon.ui.FolderItemOrder.Recent), setup = {
            scries["groups/v2/groups"] = "{" + listOf(
                group("~bus/busy", "Busy Place", "chat/~bus/general"),
                group("~bus/friends", "Old Friends", "chat/~bus/quiet"),
                group("~bus/aard", "Aardvark Club", "chat/~bus/aard"),
                group("~bus/empty", "Empty Room", "chat/~bus/empty"),
            ).joinToString(",") + "}"
            // Heads come after the first read is done and the bar gone.
            holdScry = { if ("v4/heads" in it) 3_000 else 0 }
            scries["groups-ui/v6/init-posts/10/10"] = """{"chat":{},"channels":{"chat/~bus/general":{"170141184507":$busy}}}"""
            // Opening a chat that holds only its head reads the rest.
            scries["channels/v4/chat/~bus/quiet/posts/newest/50/post"] =
                """{"posts":{"170141184399":${post("170141184399", "before the reunion", now - 15 * 24 * 60 * 60_000L)}}}"""
            scries["groups-ui/v4/heads"] = """{"dms":[{"whom":"~nec","recency":${now - 30 * 24 * 60 * 60_000L},"latest":${post("~nec/170141184200", "an old DM", now - 30 * 24 * 60 * 60_000L).replace("~bus", "~nec")}}],"channels":[
                {"nest":"chat/~bus/general","recency":${now - 60 * 60_000L},"latest":$busy},
                {"nest":"chat/~bus/quiet","recency":${now - 14 * 24 * 60 * 60_000L},"latest":$quiet},
                {"nest":"chat/~bus/aard","recency":${now - 365 * 24 * 60 * 60_000L},"latest":$old}]}"""
        }) { ship ->
            home()
            onNodeWithText("Groups").performClick()
            waitUntil(timeoutMillis = 20_000) { showing("~bus: lunch at noon") && showing("Old Friends") && ship.scried.any { "v4/heads" in it } }
            assertTrue(!showing("~bus: see you at the reunion"), "heads still held")
            assertTrue(!showing("Nothing said yet"), "no group claims silence before the newest of each is read")
            waitUntil(timeoutMillis = 20_000) { showing("~bus: see you at the reunion") && showing("~bus: anyone still here") }
            assertTrue(showing("~bus: lunch at noon"))
            waitUntil(timeoutMillis = 5_000) { showing("Nothing said yet") }
            assertEquals(1, onAllNodesWithText("Nothing said yet").fetchSemanticsNodes().size, "only the group that never said anything")
            fun top(title: String) = onAllNodesWithText(title).onFirst().fetchSemanticsNode().boundsInRoot.top
            // Alphabetical, the order with nothing to go on, puts Aardvark first.
            assertTrue(top("Busy Place") < top("Old Friends") && top("Old Friends") < top("Aardvark Club"), "newest first")
            onNodeWithText("Old Friends").performClick()
            waitUntil(timeoutMillis = 20_000) { showing("before the reunion") && showing("see you at the reunion") }
            onNodeWithContentDescription("Back").performClick()
            home()
            onNodeWithText("DMs").performClick()
            waitUntil(timeoutMillis = 10_000) { showing("an old DM") }
        }
    }

    // sneagan, 2026-11-06: groups as cards on the app's own list, the
    // only groups view since 2026-11-08; a tap on a one-channel card
    // opens its channel.
    @Test
    fun `a group is a card on the list, and a tap on a card of one channel opens it`() {
        app(seed = {
            groups().upsertGroups(listOf(io.nisfeb.talon.data.GroupEntity("~bus/crew", "The Crew", null)))
            groups().upsertChannelGroups(listOf(io.nisfeb.talon.data.ChannelGroupEntity("chat/~bus/general", "~bus/crew", title = "general")))
            messages().upsert(MessageEntity("chat/~bus/general", "170141184506", "~bus", 1_000, """[{"inline":["lunch plans"]}]""", "/chat"))
        }) {
            home()
            onNodeWithText("Groups").performClick()
            waitUntil(timeoutMillis = 10_000) { showing("~bus: lunch plans") }
            assertTrue(!showing("1 channel"), "a card, not the head over its channel")
            onNodeWithText("The Crew").performClick()
            waitUntil(timeoutMillis = 10_000) { present("Message actions") }
        }
    }

    // A user, 2026-11-24, on every client: "I need to search for a group,
    // click it, have search go away and still be just looking at my
    // previous view, and then search for it again and click it to then be
    // anchor-scrolled to it."
    private val manyGroups: suspend AppDatabase.() -> Unit = {
        val flags = (1..40).map { "~bus/g${it.toString().padStart(2, '0')}" }
        groups().upsertGroups(flags.mapIndexed { i, f -> io.nisfeb.talon.data.GroupEntity(f, "Group ${(i + 1).toString().padStart(2, '0')}", null) } +
            io.nisfeb.talon.data.GroupEntity("~bus/zebra", "Zebra Lounge", null))
        groups().upsertChannelGroups(flags.map { f -> io.nisfeb.talon.data.ChannelGroupEntity("chat/$f-chat", f, title = "chat") } +
            io.nisfeb.talon.data.ChannelGroupEntity("chat/~bus/zebra-den", "~bus/zebra", title = "den"))
        // Every other group newer, so the one searched for is far down the list.
        flags.forEachIndexed { i, f ->
            messages().upsert(MessageEntity("chat/$f-chat", "1701411845${(10 + i).toString()}", "~bus", 100_000L + i * 1_000, """[{"inline":["news $i"]}]""", "/chat"))
        }
        messages().upsert(MessageEntity("chat/~bus/zebra-den", "170141184500", "~bus", 1_000, """[{"inline":["stripes"]}]""", "/chat"))
    }

    /** The group's own row in the list: its preview, which a chat's header never shows. */
    private fun ComposeUiTest.groupRowInView() =
        onAllNodesWithText("~bus: stripes", substring = true).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.pickGroupInSearch(name: String) {
        onNodeWithContentDescription("Search messages").performClick()
        waitUntil(timeoutMillis = 10_000) { onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
        onAllNodes(hasSetTextAction()).onLast().performTextInput(name.substringBefore(' '))
        waitUntil(timeoutMillis = 10_000) { onAllNodesWithText("GROUPS").fetchSemanticsNodes().isNotEmpty() && showing(name) }
        onAllNodesWithText(name).onLast().performClick()
    }

    @Test
    fun `a group picked in search is opened out and in view the first time`() = app(seed = manyGroups) {
        home()
        waitUntil(timeoutMillis = 10_000) { showing("Group 01") }
        assertTrue(!groupRowInView(), "far down the list to begin with")
        pickGroupInSearch("Zebra Lounge")
        waitUntil(timeoutMillis = 10_000) { present("New message") }
        Thread.sleep(1_500)
        waitForIdle()
        assertTrue(groupRowInView(), "the group's own row in the list, the first time")
    }

    @Test
    fun `on a phone-width window a group picked in search is in view the first time`() = app(seed = manyGroups, width = 600.dp) {
        waitUntil(timeoutMillis = 20_000) { showing("Group 01") }
        onNodeWithText("Groups").performClick()
        waitForIdle()
        assertTrue(!groupRowInView(), "far down the list to begin with")
        pickGroupInSearch("Zebra Lounge")
        waitUntil(timeoutMillis = 10_000) { present("New message") }
        Thread.sleep(1_500)
        waitForIdle()
        assertTrue(groupRowInView(), "the group's own row in the list, the first time")
    }

    @Test
    fun `scrolled partway, a group picked in search is in view the first time`() = app(seed = manyGroups) {
        home()
        waitUntil(timeoutMillis = 10_000) { showing("Group 01") }
        onAllNodes(androidx.compose.ui.test.hasScrollToIndexAction() and androidx.compose.ui.test.hasAnyDescendant(androidx.compose.ui.test.hasText("Group 01", substring = true))).onFirst().performScrollToIndex(12)
        waitForIdle()
        assertTrue(!groupRowInView(), "far down the list to begin with")
        pickGroupInSearch("Zebra Lounge")
        waitUntil(timeoutMillis = 10_000) { present("New message") }
        Thread.sleep(1_500)
        waitForIdle()
        assertTrue(groupRowInView(), "the group's own row in the list, the first time")
    }

    @Test
    fun `a group picked in search from the people tab is in view the first time`() = app(seed = manyGroups) {
        home()
        onNodeWithText("DMs").performClick()
        waitForIdle()
        pickGroupInSearch("Zebra Lounge")
        waitUntil(timeoutMillis = 10_000) { present("New message") }
        Thread.sleep(1_500)
        waitForIdle()
        assertTrue(groupRowInView(), "the group's own row in the list, the first time")
    }

    // Reported on 1.8.39 desktop: a quote did not jump to the post it
    // quotes. Opening its channel also revealed the group in the list, and
    // the reveal opened the group's latest channel over it, dropping the jump.
    @Test
    fun `a quote jumps to the post it quotes, in its own channel`() = app(seed = {
        val general = "chat/~bus/general"
        groups().upsertGroups(listOf(io.nisfeb.talon.data.GroupEntity("~bus/crew", "The Crew", null)))
        groups().upsertChannelGroups(listOf(
            io.nisfeb.talon.data.ChannelGroupEntity(general, "~bus/crew", title = "general"),
            io.nisfeb.talon.data.ChannelGroupEntity("chat/~bus/random", "~bus/crew", title = "random"),
        ))
        messages().upsert(MessageEntity(general, "170141184500", "~bus", 1_000, """[{"inline":["the original plan"]}]""", "/chat"))
        for (i in 1..60) {
            val n = i.toString().padStart(3, '0')
            messages().upsert(MessageEntity(general, "170141184${500 + i}", "~nec", 1_000L + i * 1_000, """[{"inline":["row $n"]}]""", "/chat"))
        }
        messages().upsert(MessageEntity(general, "170141184600", "~bus", 90_000,
            """[{"block":{"cite":{"chan":{"nest":"$general","where":"/msg/170141184500"}}}},{"inline":["see above"]}]""", "/chat"))
        // The group's latest channel, which the reveal used to open.
        messages().upsert(MessageEntity("chat/~bus/random", "170141184700", "~bus", 99_000, """[{"inline":["elsewhere news"]}]""", "/chat"))
    }) {
        home()
        io.nisfeb.talon.notify.OpenChatRequests.request("chat/~bus/general", null)
        waitUntil(timeoutMillis = 10_000) { showing("see above") && showing("Post in") }
        assertTrue(!showing("row 001"), "the quoted post starts out of sight")
        onAllNodesWithText("Post in", substring = true).onLast().performClick()
        waitUntil(timeoutMillis = 10_000) { showing("row 001") }
        Thread.sleep(1_000)
        waitForIdle()
        // The list beside the chat shows "see above" as the latest, so the
        // chat is judged by the quoted post still being there.
        assertTrue(showing("row 001"), "still at the quoted post, in general")
    }

    // A DM quote names the chat as its sender saw it: from ~bus's Talon,
    // "~zod", our own ship. It showed nothing here and opened a DM with
    // ourselves; the post is found by its number, in the chat it is in.
    @Test
    fun `a quote from the other side of a DM shows the post and jumps to it`() = app(seed = {
        messages().upsert(MessageEntity("~bus", "~zod/170141184500", "~zod", 1_000, """[{"inline":["the original plan"]}]""", "/chat"))
        for (i in 1..60) {
            val n = i.toString().padStart(3, '0')
            messages().upsert(MessageEntity("~bus", "~bus/170141184${500 + i}", "~bus", 1_000L + i * 1_000, """[{"inline":["row $n"]}]""", "/chat"))
        }
        messages().upsert(MessageEntity("~bus", "~bus/170141184600", "~bus", 90_000,
            """[{"block":{"cite":{"chan":{"nest":"~zod","where":"/msg/~zod/170141184500"}}}},{"inline":["see above"]}]""", "/chat"))
    }) {
        home()
        io.nisfeb.talon.notify.OpenChatRequests.request("~bus", null)
        waitUntil(timeoutMillis = 10_000) { showing("see above") && showing("the original plan") }
        assertTrue(!showing("row 001"), "the quoted post starts out of sight")
        onAllNodesWithText("Post in", substring = true).onLast().performClick()
        // A DM with ourselves has no row 001: it is the DM with ~bus.
        waitUntil(timeoutMillis = 10_000) { showing("row 001") }
    }

    // 2026-11-10: with the assistant off, the Apps page left Orrery out,
    // and the place people looked to turn it on said nothing.
    @Test
    fun `with the assistant off, the Apps page lists Orrery as off and says where to turn it on`() = app {
        home()
        onNodeWithContentDescription("Settings").performClick()
        waitUntil(timeoutMillis = 5_000) { showing("General") }
        onAllNodesWithText("General").onFirst().performClick()
        waitUntil(timeoutMillis = 5_000) { showing("whether they answer") }
        onNodeWithText("Apps").performClick()
        waitUntil(timeoutMillis = 10_000) { showing("Turn on Groundwire Assistant in Settings, under Assistant, to use it.") }
    }

    // 2026-11-08: chats could not be blocked at all; Settings' only Blocked
    // list was the calls'. The ship's list, read at sign-in, and Remove
    // lets them reach you again, chats and calls both.
    @Test
    fun `Settings lists who the ship blocks, and Remove unblocks chats and calls`() = app(setup = {
        scries["chat/blocked"] = """["~bus"]"""
    }) { ship ->
        home()
        onNodeWithContentDescription("Settings").performClick()
        waitUntil(timeoutMillis = 5_000) { showing("Appearance") }
        onNodeWithText("Notifications").performClick()
        waitUntil(timeoutMillis = 10_000) { showing("Blocked people") && showing("~bus") }
        onNodeWithText("Remove").performClick()
        waitUntil(timeoutMillis = 10_000) { ship.pokesTo("trunk").any { "unblock" in it.json.toString() } }
        assertEquals(listOf("""chat-unblock-ship {"ship":"~bus"}"""), ship.pokesTo("chat").map { "${it.mark} ${it.json}" })
        assertTrue(ship.pokesTo("trunk").any { it.json.toString() == """{"unblock":"~bus"}""" })
        waitUntil(timeoutMillis = 5_000) { showing("Nobody blocked.") }
    }

    // 2026-11-08: quiet hours hold what notifies, but a favourite's; and
    // with only people added, a stranger's request waits silently.
    @Test
    fun `in quiet hours only a favourite notifies, and with only people added a stranger's request is silent`() {
        val notified = java.util.concurrent.CopyOnWriteArrayList<String>()
        val notifier = object : io.nisfeb.talon.notify.Notifier {
            override fun notify(title: String, body: String, key: String?) { notified += key ?: title }
            override fun clear(key: String) {}
        }
        val now = io.nisfeb.talon.ui.localMinuteOfDay()
        val ui = InMemoryUiSettings().apply {
            setReach(io.nisfeb.talon.ui.ReachSettings(
                whoCanMessage = io.nisfeb.talon.ui.WhoCanMessage.Added,
                favourites = setOf("~nec"),
                quiet = io.nisfeb.talon.ui.QuietHours(on = true, fromMin = (now + 1380) % 1440, toMin = (now + 60) % 1440),
            ))
        }
        app(ui = ui, notifier = notifier) { ship ->
            home()
            waitForIdle()
            fun dm(from: String, id: String, text: String) = runBlocking {
                ship.emit("""{"id":1,"response":"diff","json":{"whom":"$from","id":"$from/$id","response":{"add":{"essay":{"content":[{"inline":["$text"]}],"author":"$from","sent":${System.currentTimeMillis()},"kind":"/chat","blob":null,"meta":null},"time":null}}}}""")
            }
            dm("~bus", "170141184508", "a stranger at night")
            dm("~nec", "170141184509", "a favourite at night")
            waitUntil(timeoutMillis = 20_000) { "~nec" in notified }
            runBlocking { ship.emit("""{"id":1,"response":"diff","json":["~wes","~nec"]}""") }
            waitUntil(timeoutMillis = 20_000) { "dm:~nec" in notified }
            // Each decided in order: ~bus before ~nec, ~wes before ~nec.
            assertTrue("~bus" !in notified, "quiet hours: $notified")
            assertTrue("dm:~wes" !in notified, "a stranger's request waits: $notified")
        }
    }

    // A reply is held in quiet hours as a message is, but a favourite's.
    @Test
    fun `in quiet hours a reply notifies only from a favourite`() {
        val notified = java.util.concurrent.CopyOnWriteArrayList<String>()
        val notifier = object : io.nisfeb.talon.notify.Notifier {
            override fun notify(title: String, body: String, key: String?) { notified += key ?: title }
            override fun clear(key: String) {}
        }
        val now = io.nisfeb.talon.ui.localMinuteOfDay()
        val ui = InMemoryUiSettings().apply {
            setReach(io.nisfeb.talon.ui.ReachSettings(
                favourites = setOf("~nec"),
                quiet = io.nisfeb.talon.ui.QuietHours(on = true, fromMin = (now + 1380) % 1440, toMin = (now + 60) % 1440),
            ))
        }
        app(ui = ui, notifier = notifier) { ship ->
            home()
            waitForIdle()
            val t = System.currentTimeMillis()
            fun essay(author: String, text: String, sent: Long) =
                """{"content":[{"inline":["$text"]}],"author":"$author","sent":$sent,"kind":"/chat","blob":null,"meta":null}"""
            fun fact(whom: String, id: String, response: String) = runBlocking {
                ship.emit("""{"id":1,"response":"diff","json":{"whom":"$whom","id":"$id","response":$response}}""")
            }
            // Ours in each DM, then a reply to each: replies to us count.
            fact("~bus", "~zod/170141184506", """{"add":{"essay":${essay("~zod", "question", t - 1_000)},"time":null}}""")
            fact("~nec", "~zod/170141184507", """{"add":{"essay":${essay("~zod", "question", t - 1_000)},"time":null}}""")
            fact("~bus", "~zod/170141184506", """{"reply":{"id":"~bus/170.141.184.510","meta":null,"delta":{"add":{"reply-essay":${essay("~bus", "a stranger's answer", t)},"time":null}}}}""")
            fact("~nec", "~zod/170141184507", """{"reply":{"id":"~nec/170.141.184.511","meta":null,"delta":{"add":{"reply-essay":${essay("~nec", "a favourite's answer", t)},"time":null}}}}""")
            waitUntil(timeoutMillis = 20_000) { "~nec" in notified }
            // Decided in order: ~bus's reply came first.
            assertTrue("~bus" !in notified, notified.toString())
        }
    }

    // A chat opened from a tab that shows one beside it stays on that tab.
    @Test
    fun `a chat asked for from Bookmarks opens beside the bookmarks`() {
        val ui = InMemoryUiSettings(initialRailVisibility = RailItem.entries.associateWith { true })
        app(ui = ui, seed = busSaid) {
            onNodeWithContentDescription("Bookmarks").performClick()
            waitUntil(timeoutMillis = 5_000) { showing("No bookmarks yet") }
            io.nisfeb.talon.notify.OpenChatRequests.request("~bus", null)
            waitUntil(timeoutMillis = 5_000) { busChatShown() }
            assertTrue(showing("No bookmarks yet"), "the list is still the bookmarks")
            assertEquals(RailTab.Bookmarks, ui.activeRailTab.value)
        }
    }

    // A full-screen page outside the registry: Escape (and the iOS back
    // gesture) closed Settings, hidden behind it, and left the QR up.
    @Test
    fun `Escape leaves the login QR for the Settings it was opened from`() = app {
        onNodeWithContentDescription("Settings").performClick()
        waitUntil(timeoutMillis = 5_000) { showing("Appearance") }
        onNodeWithText("Your node").performClick()
        waitUntil(timeoutMillis = 5_000) { showing("Login QR generator") }
        onNodeWithText("Login QR generator").performClick()
        waitUntil(timeoutMillis = 5_000) { showing("Generate Login QR") }
        press(Key.Escape)
        waitUntil(timeoutMillis = 5_000) { !showing("Generate Login QR") }
        assertTrue(showing("Appearance"), "Settings, where it was opened")
        press(Key.Escape)
        home()
    }

    // A talon:// group link from a profile opened over Contacts: the sheet
    // handed it to the system, and the group's page, once Talon had it,
    // went behind Contacts.
    @Test
    fun `a group link in a profile over Contacts opens the group in front`() = app(seed = {
        contacts().upsert(io.nisfeb.talon.data.ContactEntity("~bus", null, null, null, status = "talon://group/~bus/crew"))
    }) { ship ->
        addOnContacts("~bus")
        waitUntil(timeoutMillis = 5_000) { ship.pokesTo("contacts").size >= 2 && showing("Search contacts") }
        onAllNodesWithText("~bus")[0].performClick()
        waitUntil(timeoutMillis = 5_000) { showing("talon://group/~bus/crew") }
        onAllNodesWithText("talon://group/~bus/crew").onLast().performClick()
        waitUntil(timeoutMillis = 5_000) { showing("You haven't joined this group") }
        assertTrue(!showing("Search contacts") && !showing("talon://group/~bus/crew"), "Contacts and the profile are put down")
    }

    // ---- Adding a contact (review 2026-10-17) ----

    private fun ComposeUiTest.addOnContacts(who: String) {
        onNodeWithContentDescription("More").performClick()
        onNodeWithText("People & sidebar").performClick()
        onNodeWithText("Contacts").performClick()
        waitUntil(timeoutMillis = 5_000) { showing("~address, or a word name") }
        onNodeWithText("~address, or a word name").performTextInput(who)
        waitForIdle()
        onNodeWithText("Add").performClick()
    }

    // The fields cleared at once and the write's end was thrown away, so a
    // refusal left nothing to try again with and said nothing.
    @Test
    fun `an add the ship refuses keeps what was typed and says why`() = app(setup = {
        refuse = { if (it.app == "contacts") "not now" else null }
    }) { ship ->
        addOnContacts("~bus")
        waitUntil(timeoutMillis = 10_000) { showing("Couldn't add ~bus: the node refused it (not now).") }
        assertTrue(ship.pokesTo("contacts").isNotEmpty())
        assertTrue(showing("~bus"), "what was typed is still in the box")
        assertTrue(!showing("Copy error details"), "the raw text is behind Details")
        onNodeWithText("Details").performClick()
        assertTrue(showing("Copy error details"))
    }

    @Test
    fun `an add that never reaches the ship says it calmly, as something to try again`() = app(setup = {
        lose = { if (it.app == "contacts") kotlinx.io.IOException("connection reset") else null }
    }) {
        addOnContacts("~bus")
        waitUntil(timeoutMillis = 10_000) { showing("Couldn't add ~bus: your node is slow or out of reach. Try again when it's back.") }
        assertTrue(onAllNodes(hasSetTextAction() and androidx.compose.ui.test.hasText("~bus")).fetchSemanticsNodes().isNotEmpty(), "kept")
    }

    // Review B1-8: Remove was fire and forget, and a refusal said nothing.
    @Test
    fun `a remove the ship refuses says why and keeps the contact`() = app { ship ->
        addOnContacts("~bus")
        waitUntil(timeoutMillis = 10_000) { present("Contact actions for ~bus") }
        ship.refuse = { if (it.app == "contacts") "not now" else null }
        // Remove moved into the row's menu.
        onNodeWithContentDescription("Contact actions for ~bus").performClick()
        onNodeWithText("Remove from contacts").performClick()
        waitUntil(timeoutMillis = 10_000) { showing("Couldn't remove ~bus: the node refused it (not now).") }
        assertTrue(present("Contact actions for ~bus"), "still in the book, to try again")
    }

    // Leaving Contacts mid-add does not stop it: it runs on the repo's scope.
    @Test
    fun `an add left midway still reaches the ship`() = app { ship ->
        ship.holdPoke = 1_500
        addOnContacts("~bus")
        onNodeWithContentDescription("Back").performClick()
        home()
        waitUntil(timeoutMillis = 10_000) { ship.pokesTo("contacts").size >= 2 }
        ship.holdPoke = 0
        assertTrue(ship.pokesTo("contacts").any { "page" in it.json.toString() }, ship.pokesTo("contacts").toString())
    }

    // Areas of the app get shortcuts the owner sets: pressed anywhere, the
    // area opens as its rail item would open it.
    @Test
    fun `a shortcut the owner set opens its area`() {
        val ui = InMemoryUiSettings().apply { setKeybinds(mapOf("open:Settings" to null, "open:Contacts" to null, "open:Profile" to KeyCombo("P", alt = true))) }
        app(ui = ui) {
            onAllNodes(androidx.compose.ui.test.isRoot())[0].performKeyInput { withKeyDown(Key.AltLeft) { pressKey(Key.P) } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Nothing here yet").fetchSemanticsNodes().isNotEmpty() }
        }
    }

    /** ~zod, active, and ~bus, both at the fake ship, saved in a file as on desktop. */
    private fun twoShips(): io.nisfeb.talon.urbit.SessionStore {
        val store = io.nisfeb.talon.urbit.DesktopSessionStore(File(createTempDirectory("talon-ships-").toFile(), "sessions.json"))
        store.save(io.nisfeb.talon.urbit.SavedSession("https://ship.test", "~bus", "test-session", "0v2", "ship.test"), makeActive = false)
        store.save(io.nisfeb.talon.urbit.SavedSession("https://ship.test", "~zod", "test-session", "0v1", "ship.test"))
        return store
    }

    // Design review 12: a desktop has no scanner (isQrScanSupported is false and the shell
    // passes none), so first sign-in leads with the fields and offers no scan. The phone's
    // scan-first order and its identical login request are LoginScreenTest's, where a scan
    // integration can be handed in: the shell reads the platform flag, which a test cannot set.
    @Test
    fun `first sign-in on the desktop shell leads with the fields and offers no scan`() {
        val empty = io.nisfeb.talon.urbit.DesktopSessionStore(File(createTempDirectory("talon-nosess-").toFile(), "sessions.json"))
        app(sessions = { empty }, waitForHome = false) {
            waitUntil(timeoutMillis = 10_000) { showing("Connect") }
            assertTrue(!showing("Scan a sign-in code"), "no scan button on a desktop")
            val node = onNodeWithText("Node address").getBoundsInRoot()
            val code = onNodeWithText("Access code").getBoundsInRoot()
            val connect = onNodeWithText("Connect").getBoundsInRoot()
            assertTrue(node.top < code.top && code.top < connect.top, "fields, then Connect")
            assertTrue(showing("The code that signs you in"), "the access code says what it is")
        }
    }

    // A5-4: the chat list's Sign out logged out with no push cleanup and
    // landed on the login form, though another ship was saved.
    @Test
    fun `Sign out from the chat list stops the ship's pushes and opens the other saved ship`() {
        val store = twoShips()
        val relay = io.nisfeb.talon.notify.InMemoryRelaySettings().apply { setDeviceIdFor("~zod", "dev-zod") }
        app(sessions = { store }, relay = relay) { ship ->
            // Sign out lives with the ships, behind the switcher's mark.
            onAllNodesWithContentDescription("Switch node").onFirst().performClick()
            waitUntil(timeoutMillis = 5_000) { showing("Sign out of") }
            onNodeWithText("Sign out of", substring = true).performClick()
            waitUntil(timeoutMillis = 10_000) { store.activeShip() == "~bus" && present("New message") }
            assertTrue(!showing("Connect"), "the other ship, not the login form")
            assertEquals(listOf("~bus"), store.all().map { it.ship })
            waitUntil(timeoutMillis = 5_000) { "DELETE /devices/dev-zod" in ship.requests }
            waitUntil(timeoutMillis = 5_000) { relay.deviceIdFor("~zod").isBlank() }
        }
    }

    // A5-7: Add ship restored the ship it left into the signed-out tree,
    // which then polled that ship's mail and calendar into its database.
    @Test
    fun `Add ship asks nothing of the ship it left`() = app { ship ->
        waitUntil(timeoutMillis = 10_000) { ship.requests.any { "/apps/auspex" in it } }
        Thread.sleep(1_000)
        waitForIdle()
        onNodeWithContentDescription("Switch node").performClick()
        waitUntil(timeoutMillis = 5_000) { showing("Add node") }
        val before = ship.requests.size
        onNodeWithText("Add node").performClick()
        waitUntil(timeoutMillis = 5_000) { showing("Connect") }
        mainClock.advanceTimeBy(30_000)
        Thread.sleep(3_000)
        waitForIdle()
        val after = ship.requests.drop(before)
        assertTrue(after.none { "/apps/auspex" in it || "/apps/calendar" in it }, after.toString())
        assertTrue(after.none { it.startsWith("GET /~/channel/") }, "no stream for a ship not open: $after")
    }

    // Picking the ship already open in the switcher closed the chat on screen.
    @Test
    fun `picking the ship already open keeps the chat`() = app(seed = {
        messages().upsert(MessageEntity("~bus", "~bus/170141184506", "~bus", 1_000, """[{"inline":["hello there"]}]""", "/chat"))
    }) {
        onNodeWithText("DMs").performClick()
        waitUntil(timeoutMillis = 5_000) { showing("hello there") }
        onNodeWithText("~bus").performClick()
        waitUntil(timeoutMillis = 5_000) { !showing("Select a chat to begin") }
        onNodeWithContentDescription("Switch node").performClick()
        waitUntil(timeoutMillis = 5_000) { showing("Add node") }
        onAllNodesWithText("~zod").onLast().performClick()
        waitForIdle()
        Thread.sleep(500)
        waitForIdle()
        assertTrue(!showing("Select a chat to begin"), "the chat is still open")
    }

    // A5-18, the screens' half: a lapsed sign-in is said, calmly, on the
    // login form, with the ship's address in it; the ship stays saved, and
    // Cancel goes back to it.
    @Test
    fun `a lapsed sign-in opens the login form saying so and keeps the ship`() {
        val store = twoShips()
        app(sessions = { store }) {
            io.nisfeb.talon.ui.screens.LoginLapses.lapsed("~zod")
            waitUntil(timeoutMillis = 5_000) { showing("Connect") }
            assertTrue(showing("You were signed out of ~zod. Sign in again"), "the login form says why")
            assertTrue(showing("https://ship.test"), "the address is filled in")
            assertEquals(setOf("~zod", "~bus"), store.all().map { it.ship }.toSet(), "nothing forgotten")
            onNodeWithText("Cancel").performClick()
            home()
            assertTrue(!showing("Connect"))
            assertTrue(io.nisfeb.talon.ui.screens.LoginLapses.ships.value.isEmpty(), "said once")
        }
    }

    // A5-18 end to end: the ship refuses a lapsed login (every channel
    // request a 403), the repo says signed out, and the shell opens the
    // login form saying so, with the ship still saved.
    @Test
    fun `a login the ship refuses is said on the login form, the ship kept`() {
        val store = twoShips()
        app(sessions = { store }) { ship ->
            // Signed in, then the login lapses and the stream drops: the
            // reconnect's fresh channel is refused.
            ship.signedOut = true
            kotlinx.coroutines.runBlocking { ship.endStreams() }
            waitUntil(timeoutMillis = 20_000) { showing("You were signed out of ~zod. Sign in again") }
            assertTrue(showing("https://ship.test"), "the address is filled in")
            assertEquals(setOf("~zod", "~bus"), store.all().map { it.ship }.toSet(), "nothing forgotten")
            // B6-2: Cancel goes back to the ship, still refused, and the
            // form stays away. It came straight back: the ship's fresh
            // repo was refused again and said so. Real time, since the
            // refusal is a request.
            val asked = ship.requests.size
            onNodeWithText("Cancel").performClick()
            home()
            // The rebuilt ship asks again and is refused: what used to
            // reopen the form.
            waitUntil(timeoutMillis = 15_000) { ship.requests.drop(asked).any { "/~/channel/" in it } }
            val until = System.currentTimeMillis() + 5_000
            while (System.currentTimeMillis() < until) {
                Thread.sleep(250)
                waitForIdle()
                assertTrue(!showing("Connect"), "the form came back after Cancel")
            }
        }
    }

    // A3-4: the list's "Draft:" previews were missing after a launch, until
    // a chat had been opened.
    @Test
    fun `a draft kept from the last run shows in the list at launch`() {
        val files = mutableMapOf(draftsFileName("~zod") to """{"~bus":"half a thought"}""")
        app(
            seed = { messages().upsert(MessageEntity("~bus", "~bus/170141184506", "~bus", 1_000, """[{"inline":["hello there"]}]""", "/chat")) },
            drafts = FileDraftStore({ "~zod" }, read = { files[it] }, write = { name, text -> files[name] = text }),
        ) {
            onNodeWithText("DMs").performClick()
            waitUntil(timeoutMillis = 5_000) { showing("Draft: half a thought") }
        }
    }

    // A4-20: "Hide composer buttons" hid them in the chat and not in its
    // thread, in the side pane of a wide window and over the chat in a
    // narrower one.
    @Test
    fun `hidden composer buttons stay hidden in a thread`() = threadWithButtonsHidden(1200.dp)

    @Test
    fun `hidden composer buttons stay hidden in a thread over the chat`() = threadWithButtonsHidden(900.dp)

    private fun threadWithButtonsHidden(width: androidx.compose.ui.unit.Dp) = app(
        width = width,
        ui = InMemoryUiSettings(initialHide = true),
        seed = { messages().upsert(MessageEntity("~bus", "~bus/170141184506", "~bus", 1_000, """[{"inline":["shall we meet"]}]""", "/chat")) },
    ) {
        onNodeWithText("DMs").performClick()
        waitUntil(timeoutMillis = 5_000) { showing("shall we meet") }
        onNodeWithText("~bus").performClick()
        waitUntil(timeoutMillis = 5_000) { !showing("Select a chat to begin") }
        val opened = { onAllNodesWithText("Reply in thread").fetchSemanticsNodes().isNotEmpty() }
        for (attempt in 1..3) {
            onAllNodesWithContentDescription("Message actions").onFirst().performClick()
            if (runCatching { waitUntil(timeoutMillis = 1_500) { opened() } }.isSuccess) break
        }
        onNodeWithText("Reply in thread").performClick()
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Thread").fetchSemanticsNodes().isNotEmpty() }
        waitForIdle()
        assertTrue(!present("Attach") && !present("Attach file") && !present("Attach image"), "no composer shows them")
    }

    // ---- A share from another app (B3-2) ----

    /** Uploads land, as AttachmentWithTextTest's ship has them. */
    private val hostsUploads: FakeShip.() -> Unit = {
        shipUrl = "https://zod.tlon.network"
        scries["genuine/secret"] = "\"tok-1\""
        answerApi = { method, path, _ ->
            when {
                method == "PUT" && path == "/v1/zod/upload" ->
                    """{"uploadUrl":"https://bucket.test/put-here?sig=1","hostedUrl":"https://cdn.test/zod/cat.png"}"""
                method == "PUT" && path == "/put-here" -> ""
                else -> null
            }
        }
    }

    private fun ComposeUiTest.openBusChat() {
        onNodeWithText("DMs").performClick()
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("~bus").fetchSemanticsNodes().isNotEmpty() }
        onAllNodesWithText("~bus")[0].performClick()
        waitUntil(timeoutMillis = 5_000) { busChatShown() }
    }

    /** Nothing of [ship]'s says the file was uploaded or posted. */
    private fun nothingSent(ship: FakeShip) =
        ship.api.none { "/upload" in it || "/put-here" in it } && ship.pokesTo("chat").isEmpty()

    // A forged direct share uploaded and posted as the owner. It waits in
    // the chat's composer now, and goes on the owner's Send alone.
    @Test
    fun `a file shared into a chat waits in its composer and goes only on Send`() = app(seed = busSaid, setup = hostsUploads) { ship ->
        // Shared before the chat opens, as the share sheet's shortcut does.
        SharedAttachments.put("~bus", PendingAttachment(byteArrayOf(1, 2, 3, 4), "image/png", "cat.png", isImage = true))
        openBusChat()
        waitUntil(timeoutMillis = 5_000) { showing("Image, sent with your message") }
        // Real time: an upload or a post would have gone by now.
        Thread.sleep(1_500)
        waitForIdle()
        assertTrue(nothingSent(ship), "sent before Send: ${ship.api} ${ship.pokesTo("chat")}")
        onNodeWithContentDescription("Send").performClick()
        waitUntil(timeoutMillis = 10_000) { ship.pokesTo("chat").any { "cdn.test/zod/cat.png" in it.json.toString() } }
        assertTrue(ship.api.any { it.startsWith("PUT /v1/zod/upload") }, "uploaded on Send")
        waitUntil(timeoutMillis = 5_000) { !showing("Image, sent with your message") }
    }

    @Test
    fun `a file shared into the chat on screen is staged there too`() = app(seed = busSaid, setup = hostsUploads) { ship ->
        openBusChat()
        runOnIdle { SharedAttachments.put("~bus", PendingAttachment("x".encodeToByteArray(), "text/plain", "notes.txt", isImage = false)) }
        waitUntil(timeoutMillis = 5_000) { showing("File, sent with your message") }
        assertTrue(showing("notes.txt"))
        Thread.sleep(1_000)
        waitForIdle()
        assertTrue(nothingSent(ship))
        assertEquals(null, SharedAttachments.peek("~bus"), "taken once, by the composer")
    }

    // A cloud photo that never downloaded reads as no bytes: the composer
    // says why, as it does for a pick, and nothing goes.
    @Test
    fun `an empty shared file says why and sends nothing`() = app(seed = busSaid, setup = hostsUploads) { ship ->
        SharedAttachments.put("~bus", PendingAttachment(ByteArray(0), "image/png", "cloud.png", isImage = true))
        openBusChat()
        waitUntil(timeoutMillis = 5_000) { showing("came back empty") }
        assertTrue(!showing("Image, sent with your message"), "staged with nothing in it")
        assertTrue(nothingSent(ship))
    }

    // ---- The chat header on a phone (2026-10-28) ----
    // "You can't see what chat you're in on a phone": the header lost
    // its name to its buttons. Below the wide layout a channel's
    // followed threads (and party line) are in its Info.

    private val channelWithThread: suspend AppDatabase.() -> Unit = {
        val nest = "chat/~bus/general"
        groups().upsertGroups(listOf(io.nisfeb.talon.data.GroupEntity("~bus/crew", "The Crew", null)))
        groups().upsertChannelGroups(listOf(io.nisfeb.talon.data.ChannelGroupEntity(nest, "~bus/crew")))
        messages().upsert(MessageEntity(nest, "170141184506", "~bus", 1_000, """[{"inline":["lunch plans"]}]""", "/chat"))
        messages().upsert(MessageEntity(nest, "170141184507", "~nec", 2_000, """[{"inline":["count me in"]}]""", "/chat", parentId = "170141184506"))
        followedThreads().upsert(io.nisfeb.talon.data.FollowedThreadEntity(nest, "170141184506", follow = true, sent = true, atMs = 1))
    }

    @Test
    fun `in a phone-width window a channel's threads are in Info, which opens one`() = app(width = 600.dp, seed = channelWithThread) {
        io.nisfeb.talon.notify.OpenChatRequests.request("chat/~bus/general", null)
        waitUntil(timeoutMillis = 10_000) { showing("lunch plans") && present("Info") }
        assertTrue(!present("Threads you follow") && !present("Topics in this chat"), "the header is the name and Info")
        onNodeWithContentDescription("Info").performClick()
        waitUntil(timeoutMillis = 5_000) { showing("Threads you follow (1)") }
        onNodeWithText("Threads you follow (1)").performClick()
        waitUntil(timeoutMillis = 5_000) { showing("Threads you follow here") }
        onAllNodesWithText("lunch plans", substring = true).let { it[it.fetchSemanticsNodes().size - 1] }.performClick()
        // The thread, its reply on show, and Info gone from under it.
        waitUntil(timeoutMillis = 5_000) { showing("count me in") }
        assertTrue(!showing("Threads you follow (1)") && !showing("This channel"))
    }

    @Test
    fun `in a wide window the header keeps them and Info beside the chat does not repeat them`() = app(seed = channelWithThread) {
        io.nisfeb.talon.notify.OpenChatRequests.request("chat/~bus/general", null)
        waitUntil(timeoutMillis = 10_000) { showing("lunch plans") && present("Info") }
        assertTrue(present("Threads you follow") && !present("Topics in this chat"))
        onNodeWithContentDescription("Info").performClick()
        waitUntil(timeoutMillis = 5_000) { showing("This channel") }
        Thread.sleep(500)
        waitForIdle()
        assertTrue(!showing("Threads you follow ("), "beside the chat, the header has them")
    }

    @Test
    fun `an admin goes from a group's page to its moderation, beside the chat and on a phone`() {
        for (width in listOf(1200.dp, 600.dp)) app(width = width, seed = channelWithThread, setup = {
            scries["groups/v2/groups/~bus/crew"] = """{"meta":{"title":"The Crew","description":"","image":"","cover":""},"admins":["admin"],
                "seats":{"~bus":{"roles":[],"joined":0},"~zod":{"roles":["admin"],"joined":0}},
                "admissions":{"privacy":"private","banned":{"ships":[],"ranks":[]},"invited":{},"pending":{},"requests":{"~nec":{"requestedAt":0,"story":[]}}}}"""
        }) {
            io.nisfeb.talon.notify.OpenChatRequests.request("chat/~bus/general", null)
            waitUntil(timeoutMillis = 10_000) { showing("lunch plans") && present("Info") }
            onNodeWithContentDescription("Info").performClick()
            waitUntil(timeoutMillis = 5_000) { showing("This channel") && showing("2 members") }
            onNode(androidx.compose.ui.test.hasScrollToNodeAction() and androidx.compose.ui.test.hasAnyDescendant(hasText("This channel"))).performScrollToNode(hasText("Moderation"))
            onNodeWithText("Moderation").performClick()
            // The short page: picture, name and about, then rows.
            waitUntil(timeoutMillis = 5_000) { showing("Change picture") && showing("Requests") }
            assertTrue(!showing("Requests · 1"), "the list is a tap in")
            onNodeWithText("Requests").performClick()
            waitUntil(timeoutMillis = 5_000) { showing("Requests · 1") }
            // Back leaves the page for the short page, and the next Back leaves the screen for the group.
            onAllNodesWithContentDescription("Back").onLast().performClick()
            waitUntil(timeoutMillis = 5_000) { showing("Change picture") }
            onAllNodesWithContentDescription("Back").onLast().performClick()
            waitUntil(timeoutMillis = 5_000) { showing("This channel") }
        }
    }

    @Test
    fun `a groups list the ship cannot read is an error card with Details, and Try again asks the ship again`() = app(setup = {
        scries.remove("groups/v2/groups")
    }) { ship ->
        onNodeWithContentDescription("Moderation").performClick()
        val line = "Couldn't load groups: your node does not have that."
        waitUntil(timeoutMillis = 10_000) { showing(line) }
        assertTrue(!showing("groups/v2/groups") && !showing("HTTP 404"), "the raw path is not on the card")
        onNodeWithText("Details").performClick()
        assertTrue(showing("scry groups/v2/groups: HTTP 404"), "Details shows it")
        val asked = ship.scried.count { it == "groups/v2/groups" }
        onNodeWithText("Try again").performClick()
        waitUntil(timeoutMillis = 10_000) { ship.scried.count { it == "groups/v2/groups" } > asked }
    }

    @Test
    fun `an email typed on Invites opens the mail app with the invite, and a ~address opens that chat`() {
        val opened = java.util.concurrent.CopyOnWriteArrayList<String>()
        app(
            seed = busSaid,
            uriHandler = object : androidx.compose.ui.platform.UriHandler { override fun openUri(uri: String) { opened += uri } },
        ) { ship ->
            onNodeWithContentDescription("Invites").performClick()
            waitUntil(timeoutMillis = 5_000) { showing("Invite someone") }
            onNodeWithText("Email, phone or ~address").performTextInput("friend@example.com")
            onNodeWithText("Send invite").performClick()
            waitForIdle()
            assertEquals(listOf(io.nisfeb.talon.ui.inviteMailtoUri("friend@example.com", "~zod", null)), opened.toList())
            onNodeWithText("Email, phone or ~address").performTextInput("~bus")
            onNodeWithText("Send invite").performClick()
            waitUntil(timeoutMillis = 10_000) { busChatShown() }
            assertEquals(1, opened.size, "a ship's name sends no mail or text")
            assertTrue(ship.requests.none { "/apps/groups" in it && "invite" in it }, "no group invite was sent")
        }
    }

    @Test
    fun `an invite sent is Waiting on Invites after leaving and coming back, and after a new App`() {
        val drafts = InMemoryDraftStore()
        val handler = object : androidx.compose.ui.platform.UriHandler { override fun openUri(uri: String) {} }
        app(drafts = drafts, uriHandler = handler) {
            onNodeWithContentDescription("Invites").performClick()
            waitUntil(timeoutMillis = 5_000) { showing("Invite someone") }
            assertTrue(!showing("Waiting"))
            onNodeWithText("Email, phone or ~address").performTextInput("friend@example.com")
            onNodeWithText("Send invite").performClick()
            waitUntil(timeoutMillis = 5_000) { showing("Opened in email") }
            onAllNodesWithContentDescription("Chats")[0].performClick()
            home()
            onNodeWithContentDescription("Invites").performClick()
            waitUntil(timeoutMillis = 5_000) { showing("Waiting") && showing("friend@example.com") }
        }
        app(drafts = drafts) {
            onNodeWithContentDescription("Invites").performClick()
            waitUntil(timeoutMillis = 5_000) { showing("Waiting") && showing("Opened in email") }
        }
    }

    @Test
    fun `moderation lists the group with a request first, opens it, and approving there empties the list`() = app(setup = {
        fun record(title: String, requests: String) =
            """{"meta":{"title":"$title","description":"","image":"#223344","cover":""},"admins":["admin"],"seats":{"~zod":{"roles":["admin"],"joined":0}},""" +
                """"admissions":{"privacy":"private","banned":{"ships":[],"ranks":[]},"invited":{},"pending":{},"requests":{$requests}}}"""
        scries["groups/v2/groups"] = """{"~zod/aaa":{},"~zod/slow":{}}"""
        scries["groups/v2/groups/~zod/aaa"] = record("Alpha Quiet", "")
        scries["groups/v2/groups/~zod/slow"] = record("Slow Readers", """"~nec":{"requestedAt":0,"story":[]}""")
    }) { ship ->
        onNodeWithContentDescription("Moderation").performClick()
        waitUntil(timeoutMillis = 10_000) { showing("1 request") }
        val first = onNodeWithText("Slow Readers").fetchSemanticsNode().boundsInRoot.top
        val second = onNodeWithText("Alpha Quiet").fetchSemanticsNode().boundsInRoot.top
        assertTrue(first < second, "the group with a request leads")
        onNodeWithText("Slow Readers").performClick()
        waitUntil(timeoutMillis = 10_000) { showing("Requests") }
        tap("Requests")
        waitUntil(timeoutMillis = 10_000) { showing("Requests · 1") }
        onAllNodesWithText("Accept")[0].performScrollTo().performClick()
        waitUntil(timeoutMillis = 10_000) { ship.pokesTo("groups").isNotEmpty() }
        val body = ship.pokesTo("groups").last().json.toString()
        assertTrue("~nec" in body && "approve" in body, body)
        onNodeWithContentDescription("Back").performClick() // to the group's settings
        onNodeWithContentDescription("Back").performClick()
        waitUntil(timeoutMillis = 10_000) { showing("Groups you run") && !showing("1 request") }
        assertTrue(showing("Nothing waiting"))
    }

    // ---- The evening review (orrery 130) ----

    private fun dayMs(plusDays: Long) = java.time.LocalDate.now().plusDays(plusDays).atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli()
    private fun dayIso(plusDays: Long) = java.time.LocalDate.now().plusDays(plusDays).toString()

    /**
     * Orrery [version] with one approved task, "Call the dentist" (a1),
     * whose todo is late a day; the owner's own "Pay rent" due today and
     * "Buy milk" with no date. The calendar applies the pokes the review
     * sends to its tasks, and refuses each one [refuse] says.
     */
    private fun evening(version: Int = 130, refuse: (String) -> Boolean = { false }): FakeShip.() -> Unit = {
        val tasks = java.util.concurrent.ConcurrentHashMap<String, kotlinx.serialization.json.JsonObject>()
        fun put(id: String, name: String, due: Long?, orrery: String? = null) {
            tasks[id] = kotlinx.serialization.json.buildJsonObject {
                put("id", kotlinx.serialization.json.JsonPrimitive(id)); put("cal", kotlinx.serialization.json.JsonPrimitive("default"))
                put("cat", kotlinx.serialization.json.JsonPrimitive("todo"))
                put("meta", kotlinx.serialization.json.buildJsonObject {
                    put("name", kotlinx.serialization.json.JsonPrimitive(name))
                    orrery?.let { put("orrery", kotlinx.serialization.json.JsonPrimitive(it)) }
                })
                due?.let { put("due_ms", kotlinx.serialization.json.JsonPrimitive(it)) }
            }
        }
        put("t-orr", "Call the dentist", dayMs(-1), orrery = "a1")
        put("t-rent", "Pay rent", dayMs(0))
        put("t-milk", "Buy milk", null)
        calendar = FakeShip.FakeCalendar().apply {
            fun render() { this.tasks = kotlinx.serialization.json.JsonArray(tasks.values.toList()).toString() }
            render()
            refusePoke = refuse
            onPoke = { body ->
                val poke = kotlinx.serialization.json.Json.parseToJsonElement(body).jsonObject
                val id = poke["id"]?.jsonPrimitive?.content
                when (poke["action"]?.jsonPrimitive?.content) {
                    "del-event" -> tasks.remove(id)
                    "done-event" -> tasks.computeIfPresent(id!!) { _, t -> kotlinx.serialization.json.JsonObject(t + ("done" to kotlinx.serialization.json.JsonPrimitive(true))) }
                    "edit-event" -> tasks.computeIfPresent(id!!) { _, t ->
                        kotlinx.serialization.json.JsonObject(t - "due_ms" + listOfNotNull(poke["due_ms"]?.let { "due_ms" to it }))
                    }
                }
                render()
            }
        }
        answerApi = { method, path, _ ->
            when {
                path == "/apps/orrery/api/state" -> "{}"
                path == "/apps/orrery/api/version" -> """{"version":$version}"""
                path == "/apps/orrery/api/actions" -> """[{"id":"a1","kind":"task","title":"Call the dentist","payload":{},"due":"${dayIso(-1)}T00:00:00Z","status":"approved"}]"""
                method == "POST" && path == "/apps/orrery/api/actions/a1" -> """{"ok":true}"""
                else -> null
            }
        }
    }

    /** A menu's item, not a row's label that says the same ("Today"). */
    private fun ComposeUiTest.pick(item: String) =
        onNode(androidx.compose.ui.test.hasText(item) and androidx.compose.ui.test.hasClickAction()).performClick()

    /** The review's rows have a Drop each; nothing else in the app says it. */
    private fun ComposeUiTest.reviewOpen() = onAllNodesWithText("Drop").fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.openReviewFromHome() {
        onNodeWithContentDescription("Home").performClick()
        waitUntil(timeoutMillis = 10_000) { showing("1 overdue, 1 due today, 1 with no date") }
        onNodeWithText("Evening review").performClick()
        waitUntil(timeoutMillis = 10_000) { showing("Overdue") && showing("No date") }
    }

    @Test
    fun `the evening review opens from Home, and a day given there reaches the calendar and orrery`() = app(ai = orreryOn, setup = evening()) { ship ->
        openReviewFromHome()
        assertTrue(showing("Call the dentist") && showing("Pay rent") && showing("Buy milk") && showing("Yesterday"))
        // The owner's own: an edit on the calendar, whole, with the new day.
        onNodeWithText("Set a day").performClick()
        pick("Tomorrow")
        waitUntil(timeoutMillis = 10_000) { !showing("Buy milk") }
        val edit = ship.calendar!!.pokes.single { "edit-event" in it }.let { kotlinx.serialization.json.Json.parseToJsonElement(it).jsonObject }
        assertEquals("t-milk", edit["id"]!!.jsonPrimitive.content)
        assertEquals(dayMs(1), edit["due_ms"]!!.jsonPrimitive.content.toLong())
        assertEquals("todo", edit["cat"]!!.jsonPrimitive.content)
        // Orrery's: edited on the calendar the same, its action's id kept;
        // orrery's mirror takes the calendar's due (130 +due-ops).
        onAllNodesWithText("Move")[0].performClick()
        pick("Today")
        waitUntil(timeoutMillis = 10_000) { ship.calendar!!.pokes.any { "edit-event" in it && "t-orr" in it } }
        val moved = ship.calendar!!.pokes.single { "edit-event" in it && "t-orr" in it }.let { kotlinx.serialization.json.Json.parseToJsonElement(it).jsonObject }
        assertEquals(dayMs(0), moved["due_ms"]!!.jsonPrimitive.content.toLong())
        assertEquals("a1", moved["meta"]!!.jsonObject["orrery"]!!.jsonPrimitive.content)
        assertTrue(ship.api.none { "/due" in it }, "nothing to tell orrery: ${ship.api}")
        waitUntil(timeoutMillis = 10_000) { showing("2 due today") && !showing("Overdue") }
        // Back is the home page, whose entry says the same.
        onNodeWithContentDescription("Back").performClick()
        waitUntil(timeoutMillis = 10_000) { showing("2 due today") && !reviewOpen() }
        assertTrue(!showing("overdue,") && !showing("with no date"), "Home's entry agrees with the review")
    }

    @Test
    fun `a drop waits for Undo, and goes through though the review is left`() = app(ai = orreryOn, setup = evening()) { ship ->
        openReviewFromHome()
        // Pay rent is the second row: Overdue, then Due today.
        onAllNodesWithText("Drop")[1].performClick()
        waitUntil(timeoutMillis = 5_000) { showing("Dropped \"Pay rent\".") }
        onNodeWithText("Undo").performClick()
        waitUntil(timeoutMillis = 5_000) { showing("Pay rent") && !showing("Dropped") }
        Thread.sleep(6_000)
        assertTrue(ship.calendar!!.pokes.none { "del-event" in it }, "taken back: ${ship.calendar!!.pokes}")
        onAllNodesWithText("Drop")[1].performClick()
        waitUntil(timeoutMillis = 5_000) { showing("Dropped \"Pay rent\".") }
        onNodeWithContentDescription("Back").performClick()
        waitUntil(timeoutMillis = 10_000) { ship.calendar!!.pokes.any { "del-event" in it } }
        assertTrue(ship.calendar!!.pokes.single { "del-event" in it }.contains("t-rent"))
    }

    @Test
    fun `dropping orrery's todo dismisses its action, and ticking one off is done on the calendar`() = app(ai = orreryOn, setup = evening()) { ship ->
        openReviewFromHome()
        onAllNodes(androidx.compose.ui.test.isToggleable())[1].performClick()
        waitUntil(timeoutMillis = 10_000) { ship.calendar!!.pokes.any { "done-event" in it && "t-rent" in it } }
        waitUntil(timeoutMillis = 10_000) { !showing("Pay rent") }
        onAllNodesWithText("Drop")[0].performClick()
        waitUntil(timeoutMillis = 10_000) { ship.api.any { it.startsWith("POST /apps/orrery/api/actions/a1 ") } }
        assertEquals(listOf("POST /apps/orrery/api/actions/a1 {\"status\":\"dismissed\",\"note\":\"Removed from the calendar.\"}"), ship.api.filter { it.startsWith("POST /apps/orrery/api/actions/a1 ") })
        assertTrue(ship.calendar!!.pokes.none { "del-event" in it })
    }

    @Test
    fun `a move the calendar refuses says so and leaves it late`() = app(ai = orreryOn, setup = evening(refuse = { "edit-event" in it })) {
        openReviewFromHome()
        onAllNodesWithText("Move")[0].performClick()
        pick("Tomorrow")
        waitUntil(timeoutMillis = 10_000) { showing("The calendar did not take the new due.") }
        assertTrue(showing("Overdue") && onAllNodesWithText("Call the dentist").fetchSemanticsNodes().isNotEmpty(), "back where it was")
        assertTrue(showing("1 overdue, 1 due today, 1 with no date"), "the counts as they were")
    }

    @Test
    fun `the review opens from Orrery and back returns there`() = app(ai = orreryOn, setup = evening()) {
        openOrrery()
        waitUntil(timeoutMillis = 10_000) { showing("1 overdue, 1 due today, 1 with no date") }
        onNodeWithText("Evening review").performClick()
        waitUntil(timeoutMillis = 10_000) { showing("Overdue") && showing("No date") }
        onNodeWithContentDescription("Back").performClick()
        waitUntil(timeoutMillis = 10_000) { showing("1 overdue, 1 due today, 1 with no date") && !reviewOpen() }
    }

    // The daily push's tap (orrery-evening), over whatever was open; and
    // it can be left, by Escape and for another section, as every
    // section must (rule 7).
    @Test
    fun `the evening push opens the review over an open section, and it can be left`() = app(ai = orreryOn, setup = evening()) {
        onNodeWithContentDescription("My profile").performClick()
        waitUntil(timeoutMillis = 5_000) { showing("Nothing here yet") }
        io.nisfeb.talon.notify.OpenNoticeRequests.request(io.nisfeb.talon.orrery.EVENING_TAG)
        waitUntil(timeoutMillis = 10_000) { showing("Overdue") && showing("No date") }
        assertTrue(!showing("Nothing here yet"))
        press(Key.Escape)
        home()
        assertTrue(!reviewOpen())
        io.nisfeb.talon.notify.OpenNoticeRequests.request(io.nisfeb.talon.orrery.EVENING_TAG)
        waitUntil(timeoutMillis = 10_000) { reviewOpen() }
        press(Key.Comma, ctrl = true)
        waitUntil(timeoutMillis = 5_000) { showing("Appearance") }
        assertTrue(!reviewOpen(), "put down for Settings")
        press(Key.Escape)
        home()
        Thread.sleep(500)
        waitForIdle()
        assertTrue(!reviewOpen(), "and does not come back")
    }

    @Test
    fun `an orrery older than 130 offers no evening review`() = app(ai = orreryOn, setup = evening(version = 129)) { ship ->
        openOrrery()
        waitUntil(timeoutMillis = 10_000) { ship.requests.any { "/apps/orrery/api/version" in it } }
        Thread.sleep(1_000)
        waitForIdle()
        assertTrue(!showing("Evening review"))
        press(Key.Escape)
        home()
        onNodeWithContentDescription("Home").performClick()
        waitUntil(timeoutMillis = 5_000) { !present("New message") }
        Thread.sleep(1_500)
        waitForIdle()
        assertTrue(!showing("Evening review"))
    }

    // ---- Orrery v157 integrations (2026-12-14) ----

    @Test
    fun `orrery 157 prep dossier, chained waiting, server browse search, radar in evening review, and cross-screen pause work end to end`() {
        val now = System.currentTimeMillis()
        fun iso(ms: Long) = kotlin.time.Instant.fromEpochMilliseconds(ms).toString()
        val soon = now + 2 * 3_600_000L
        val pauseUntil = iso(now + 2 * 3_600_000L)
        val currentPause = java.util.concurrent.atomic.AtomicReference("""{"review_at":"20:00","paused":false,"paused_until":null}""")
        val stateJson = """{"brief":true,"me":"person/me","bodies":[
            {"id":"situation/q4-review","kind":"situation","name":"Q4 review","attrs":{"starts":"${iso(soon)}","ends":"${iso(soon + 3_600_000L)}","location":"Room 3"}},
            {"id":"thing/infinitum-systems","kind":"thing","name":"Infinitum Systems","attrs":{"renews-on":"2026-12-20","amount":"$49.74"}},
            {"id":"person/alice","kind":"person","name":"Alice","attrs":{"employer":"Acme"}}
        ]}"""
        val prepJson = """{"id":"situation/q4-review","name":"Q4 review","starts":"${iso(soon)}","location":"Room 3",
            "participants":[{"id":"person/alice","name":"Alice","kind":"person","relationship":"colleague","status":"in office","employer":"Acme"}],
            "owe_them":[{"kind":"needs","title":"Bring Q4 slides"}],
            "waiting_on_them":[{"subject":"situation/q4-review","value":{"ref":"person/alice"},"since":"2026-12-10T12:00:00Z"}],
            "open_actions":[{"id":"a2","kind":"task","title":"Send recap","status":"waiting","due":null}]}"""
        val radarJson = """{"stale_waiting":[{"id":"situation/q4-review","name":"Q4 review","waiting_on":"person/alice","since":"2026-12-01T12:00:00Z","days_threshold":7}],
            "stale_situations":[],"stale_tasks":[{"id":"a1","title":"Call the dentist","last_change":"2026-12-01T12:00:00Z","due":null}],
            "upcoming_renewals":[{"id":"thing/infinitum-systems","name":"Infinitum Systems","kind":"thing","renews_on":"2026-12-20","amount":"$49.74","cadence":"yearly"}]}"""
        val queryJson = """{"query":"slides","total_bodies":1,"total_actions":1,
            "bodies":[{"id":"situation/q4-review","kind":"situation","name":"Q4 review","aliases":[],"match_in":["needs"],"attrs":{"needs":"Bring Q4 slides"}}],
            "actions":[{"id":"a2","kind":"task","title":"Send recap","payload":{"depends_on":"a1"},"about":["situation/q4-review"],"due":null,"status":"waiting","by":"template","note":""}]}"""
        val actionsJson = """[
            {"id":"a1","kind":"task","title":"Call the dentist","payload":{},"about":[],"due":"${dayIso(-1)}T00:00:00Z","status":"approved","by":"analyst"},
            {"id":"a2","kind":"task","title":"Send recap","payload":{"depends_on":"a1"},"about":["situation/q4-review"],"due":null,"status":"waiting","by":"template"}
        ]"""

        app(
            ai = orreryOn,
            seed = { orreryCache().put(io.nisfeb.talon.data.OrreryCacheEntity("state", stateJson, now)) },
            setup = {
                evening(version = 157)()
                answerApi = { method, path, body ->
                    when {
                        path == "/apps/orrery/api/version" -> """{"version":157}"""
                        path == "/apps/orrery/api/state" -> stateJson
                        path == "/apps/orrery/api/actions" -> actionsJson
                        path == "/apps/orrery/api/body/situation/q4-review/prep" -> prepJson
                        path == "/apps/orrery/api/radar" -> radarJson
                        path == "/apps/orrery/api/query" -> queryJson
                        path == "/apps/orrery/api/rhythm" && method == "GET" -> currentPause.get()
                        path == "/apps/orrery/api/pause" && method == "POST" -> {
                            val next = if ("\"hours\"" in body) {
                                """{"paused":false,"paused_until":"$pauseUntil","ok":true}"""
                            } else {
                                """{"paused":false,"paused_until":null,"ok":true}"""
                            }
                            currentPause.set(next)
                            next
                        }
                        path == "/apps/orrery/api/clients" && method == "POST" -> """{"id":"k1","token":"k1.secret"}"""
                        else -> null
                    }
                }
            },
        ) { ship ->
            // 1. Chained waiting action on Actions tab: muted badge with resolved title, no Approve.
            openOrrery()
            waitUntil(timeoutMillis = 10_000) { showing("Send recap") }
            assertTrue(showing("Waiting on Call the dentist"), "muted badge resolves prerequisite title")
            assertTrue(onAllNodesWithText("Approve").fetchSemanticsNodes().isEmpty(), "no approve button offered while waiting")

            // 2. Pre-meeting dossier on upcoming situation detail view.
            onNodeWithText("Coming up").performClick()
            waitUntil(timeoutMillis = 10_000) { showing("Q4 review") }
            onNodeWithText("Q4 review").performClick()
            waitUntil(timeoutMillis = 10_000) { showing("Prep dossier") }
            assertTrue(showing("Bring Q4 slides"))
            assertTrue(showing("colleague · Acme · in office"))
            assertTrue(ship.api.any { it.startsWith("GET /apps/orrery/api/body/situation/q4-review/prep ") })
            onNodeWithContentDescription("Back").performClick()

            // 3. Server-side Browse search.
            onNodeWithText("Browse").performClick()
            waitUntil(timeoutMillis = 10_000) { showing("Infinitum Systems") }
            onNode(androidx.compose.ui.test.hasSetTextAction()).performTextInput("slides")
            waitUntil(timeoutMillis = 10_000) { showing("matched in needs") }
            assertTrue(ship.api.any { it.startsWith("GET /apps/orrery/api/query ") }, "${ship.api}")
            assertTrue(showing("Send recap") && showing("Waiting on Call the dentist"))

            // 4. Radar in Evening Review alongside overdue tasks: human-readable waiting_on,
            // tapping a renewal opens it in Orrery and Back returns to Evening Review,
            // and tapping a stale task opens its dialog.
            onNodeWithText("Evening review").performClick()
            waitUntil(timeoutMillis = 10_000) { showing("Overdue") && showing("Radar") }
            assertTrue(showing("Alice") && !showing("person/alice"), "radar waiting_on shows name, not raw id")
            assertTrue(showing("Infinitum Systems") && showing("renews 2026-12-20"))
            assertTrue(ship.api.any { it.startsWith("GET /apps/orrery/api/radar ") })
            onNodeWithText("Infinitum Systems").performClick()
            waitUntil(timeoutMillis = 10_000) { showing("$49.74") }
            onNodeWithContentDescription("Back").performClick()
            waitUntil(timeoutMillis = 10_000) { showing("Radar") && showing("Upcoming renewals") }
            onAllNodesWithText("Call the dentist").onLast().performClick()
            waitUntil(timeoutMillis = 5_000) { showing("Mark done") }
            onNodeWithText("Close").performClick()
            waitForIdle()
            onNodeWithContentDescription("Back").performClick()

            // 5. Quick pause in Orrery (2h) syncs to Settings, and Resume in Settings syncs back to Orrery.
            waitUntil(timeoutMillis = 10_000) { present("More") }
            onNodeWithContentDescription("More").performClick()
            onNodeWithText("Pause for 2 hours").performClick()
            waitUntil(timeoutMillis = 10_000) { showing("Paused until") }
            assertTrue(ship.api.any { it == """POST /apps/orrery/api/pause {"hours":2}""" }, "${ship.api}")

            onNodeWithContentDescription("Settings").performClick()
            waitUntil(timeoutMillis = 5_000) { showing("Appearance") }
            onAllNodesWithText("Assistant")[0].performClick()
            waitUntil(timeoutMillis = 10_000) { showing("Pause Orrery") && showing("Paused until") }
            onNodeWithText("Resume").performScrollTo().performClick()
            waitUntil(timeoutMillis = 10_000) { ship.api.any { it == """POST /apps/orrery/api/pause {"paused":false}""" } }
            waitUntil(timeoutMillis = 10_000) { showing("Active. Pause for 2 or 8 hours") }

            openOrrery()
            waitUntil(timeoutMillis = 10_000) { present("More") && !showing("Paused until") }
            onNodeWithContentDescription("More").performClick()
            assertTrue(showing("Pause for 2 hours"))
        }
    }

    @Test
    fun `orrery 157 prep, radar, and pause failures report clearly and allow retry`() {
        val now = System.currentTimeMillis()
        val soon = now + 2 * 3_600_000L
        val stateJson = """{"brief":true,"me":"person/me","bodies":[
            {"id":"situation/q4-review","kind":"situation","name":"Q4 review","attrs":{"starts":"${kotlin.time.Instant.fromEpochMilliseconds(soon)}"}}
        ]}"""
        val radarCalls = java.util.concurrent.atomic.AtomicInteger(0)
        app(
            ai = orreryOn,
            seed = { orreryCache().put(io.nisfeb.talon.data.OrreryCacheEntity("state", stateJson, now)) },
            setup = {
                evening(version = 157)()
                answerApiStatus = { method, path, _ ->
                    when {
                        path == "/apps/orrery/api/body/situation/q4-review/prep" -> io.ktor.http.HttpStatusCode.InternalServerError to """{"error":"prep down"}"""
                        path == "/apps/orrery/api/radar" && radarCalls.incrementAndGet() == 1 -> io.ktor.http.HttpStatusCode.InternalServerError to """{"error":"radar down"}"""
                        path == "/apps/orrery/api/rhythm" && method == "GET" -> io.ktor.http.HttpStatusCode.InternalServerError to """{"error":"rhythm down"}"""
                        path == "/apps/orrery/api/pause" && method == "POST" -> io.ktor.http.HttpStatusCode.InternalServerError to """{"error":"pause refused"}"""
                        else -> null
                    }
                }
                val base = answerApi
                answerApi = { m, p, b ->
                    when (p) {
                        "/apps/orrery/api/state" -> stateJson
                        "/apps/orrery/api/radar" -> """{"stale_waiting":[],"stale_situations":[],"stale_tasks":[],"upcoming_renewals":[{"id":"org/acme","name":"Acme","kind":"org","renews_on":"2026-12-20","amount":"$10","cadence":"yearly"}]}"""
                        else -> base(m, p, b)
                    }
                }
            },
        ) {
            openOrrery()
            // Prep failure shows error cleanly without hiding detail page.
            onNodeWithText("Coming up").performClick()
            waitUntil(timeoutMillis = 10_000) { showing("Q4 review") }
            onNodeWithText("Q4 review").performClick()
            waitUntil(timeoutMillis = 10_000) { showing("Prep dossier unavailable") }
            onNodeWithContentDescription("Back").performClick()

            // Pause refusal in Orrery shows error sentence and does not fake paused state.
            waitUntil(timeoutMillis = 10_000) { present("More") }
            onNodeWithContentDescription("More").performClick()
            onNodeWithText("Pause for 2 hours").performClick()
            waitUntil(timeoutMillis = 10_000) { showing("pause refused") }
            assertTrue(!showing("Paused until"))

            // Radar failure in Evening Review says so and Retry succeeds.
            onNodeWithText("Evening review").performClick()
            waitUntil(timeoutMillis = 10_000) { showing("Radar could not be read") }
            onNodeWithText("Retry").performClick()
            waitUntil(timeoutMillis = 10_000) { showing("Acme") && !showing("Radar could not be read") }
            onNodeWithContentDescription("Back").performClick()

            // Settings Pause row shows error without keeping "Asking your Groundwire node…".
            onNodeWithContentDescription("Settings").performClick()
            waitUntil(timeoutMillis = 5_000) { showing("Appearance") }
            onAllNodesWithText("Assistant")[0].performClick()
            waitUntil(timeoutMillis = 10_000) { showing("did not say whether Orrery is paused") }
            assertTrue(!showing("Asking your node…"))
        }
    }

    @Test
    fun `orrery older than 157 does not call prep, radar, query, or pause`() {
        val soon = System.currentTimeMillis() + 2 * 3_600_000L
        val stateJson = """{"brief":true,"me":"person/me","bodies":[
            {"id":"situation/q4-review","kind":"situation","name":"Q4 review","attrs":{"starts":"${kotlin.time.Instant.fromEpochMilliseconds(soon)}"}}
        ]}"""
        app(
            ai = orreryOn,
            seed = { orreryCache().put(io.nisfeb.talon.data.OrreryCacheEntity("state", stateJson, System.currentTimeMillis())) },
            setup = {
                evening(version = 156)()
                val base = answerApi
                answerApi = { m, p, b ->
                    when {
                        p == "/apps/orrery/api/state" -> stateJson
                        p == "/apps/orrery/api/clients" && m == "POST" -> """{"id":"k1","token":"k1.secret"}"""
                        else -> base(m, p, b)
                    }
                }
            },
        ) { ship ->
            openOrrery()
            waitUntil(timeoutMillis = 10_000) { ship.requests.any { "/apps/orrery/api/version" in it } }
            onNodeWithText("Coming up").performClick()
            waitUntil(timeoutMillis = 10_000) { showing("Q4 review") }
            onNodeWithText("Q4 review").performClick()
            waitUntil(timeoutMillis = 5_000) { showing("Situation") }
            onNodeWithContentDescription("Back").performClick()
            onNodeWithText("Evening review").performClick()
            waitUntil(timeoutMillis = 10_000) { showing("Overdue") }
            Thread.sleep(500)
            waitForIdle()
            assertTrue(ship.api.none { "/prep" in it || "/radar" in it || "/query" in it || "/pause" in it }, "${ship.api}")
            onNodeWithContentDescription("Back").performClick()
            waitUntil(timeoutMillis = 10_000) { present("More") }
            onNodeWithContentDescription("More").performClick()
            assertTrue(showing("Refresh") && !showing("Pause for"), "no Pause item on a 156 ship")
        }
    }

    // ---- The sync status (2026-10-29) ----
    // A Windows user's Talon stopped syncing for three days and said
    // nothing. The chat list's header says now whether the ship is heard
    // from, and says it plainly when it is not. Short thresholds here, real
    // time, and a ship that sends eyre's heartbeat.

    private val quickSync = io.nisfeb.talon.ui.SyncThresholds(heardRecentlyMs = 3_000, connectGraceMs = 2_000)

    /** The header's sync mark, by any of its headlines. */
    private fun ComposeUiTest.syncMarkShown() =
        listOf("Signed out of ~zod", "Connecting to ~zod", "Syncing with ~zod", "Sending ", "Can't reach ~zod")
            .any { onAllNodesWithContentDescription(it, substring = true).fetchSemanticsNodes().isNotEmpty() }

    /** Connected, synced and nothing waiting to go out: no mark, and no bar standing in for it. */
    private fun ComposeUiTest.synced() = !syncMarkShown() && !showing("Syncing chats and groups")

    // sneagan, 2026-12-24: "we already have the animated bar to indicate
    // loading. the icon doesn't add any value".
    @Test
    fun `while the chats sync the bar says so, with no mark beside it`() = app(sync = quickSync, setup = {
        heartbeat(200)
        holdScry = { if ("init-posts" in it) 3_000 else 0 }
    }) {
        waitUntil(timeoutMillis = 10_000) { showing("Syncing chats and groups") }
        // Connecting, then connected and still syncing: neither is marked.
        while (showing("Syncing chats and groups")) {
            // Read together: the bar may go between the two.
            val marked = syncMarkShown()
            assertTrue(!marked || !showing("Syncing chats and groups"), "no mark while the bar is up")
            mainClock.advanceTimeByFrame()
            Thread.sleep(20)
        }
        waitUntil(timeoutMillis = 10_000) { synced() }
    }

    @Test
    fun `the header says nothing while the ship is heard from, and when it is not, since when, with Try now`() = app(sync = quickSync, setup = { heartbeat(500) }) { ship ->
        home()
        waitUntil(timeoutMillis = 15_000) { synced() }
        Thread.sleep(4_000)
        waitForIdle()
        assertTrue(!showing("Can't reach") && !syncMarkShown(), "the heartbeat keeps it connected on a quiet ship, and all well shows no mark")
        // The network goes: the stream drops and every new one is refused.
        ship.refuseStream = true
        kotlinx.coroutines.runBlocking { ship.endStreams() }
        waitUntil(timeoutMillis = 15_000) { showing("Can't reach ~zod since") }
        assertTrue(showing("Groundwire keeps trying."))
        assertTrue(onAllNodesWithContentDescription("Can't reach ~zod since", substring = true).fetchSemanticsNodes().isNotEmpty(), "the mark says it too")
        // Back, and asked at once.
        ship.refuseStream = false
        onNodeWithText("Try now").performClick()
        // Back to connected and synced, not only out of the banner.
        waitUntil(timeoutMillis = 10_000) { !showing("Can't reach") && synced() }
    }

    // The reporter's case, as far as the code shows one: the ship refused
    // the login, the form was put off with Cancel, and nothing said the
    // app was no longer hearing anything.
    @Test
    fun `a lapsed login put off with Cancel is said, and Sign in brings the form back`() {
        val store = twoShips()
        app(sessions = { store }, sync = quickSync, setup = { heartbeat(500) }) { ship ->
            home()
            // Connected first: the reporter's login lapsed after it was.
            waitUntil(timeoutMillis = 15_000) { synced() }
            ship.signedOut = true
            kotlinx.coroutines.runBlocking { ship.endStreams() }
            waitUntil(timeoutMillis = 20_000) { showing("You were signed out of ~zod. Sign in again") }
            onNodeWithText("Cancel").performClick()
            home()
            waitUntil(timeoutMillis = 15_000) { showing("Signed out of ~zod") }
            assertTrue(showing("New messages wait until you sign in again.") && !showing("Connect"))
            onNodeWithText("Sign in").performClick()
            waitUntil(timeoutMillis = 10_000) { showing("You were signed out of ~zod. Sign in again") }
        }
    }

    // sneagan's users, 2026-11-08: "excessive 'cannot reach ship' red
    // alerts when the ship is accessible", and of coming back to the app,
    // "it shouldn't already be present". Behind, the OS cut the stream;
    // its last heard was from before, and the app opened on it in red.
    @Test
    fun `coming back to the app reconnects without first saying Can't reach`() {
        val front = kotlinx.coroutines.flow.MutableStateFlow(true)
        app(sync = quickSync, setup = { heartbeat(500) }, foreground = front) { ship ->
            home()
            waitUntil(timeoutMillis = 15_000) { synced() }
            // Behind: the stream is cut, and nothing comes back while it is.
            // Frames run meanwhile (a sleep held them): out of reach, as
            // nobody sees while the app is behind.
            front.value = false
            ship.refuseStream = true
            kotlinx.coroutines.runBlocking { ship.endStreams() }
            waitUntil(timeoutMillis = 15_000) { showing("Can't reach ~zod since") }
            // Back in front, as the phone says on its return, on a network
            // that takes its moment: the reconnect is not in yet.
            front.value = true
            waitUntil(timeoutMillis = 1_500) { !showing("Can't reach") }
            assertTrue(onAllNodesWithContentDescription("Connecting to ~zod", substring = true).fetchSemanticsNodes().isNotEmpty(), "it says it is connecting")
            ship.refuseStream = false
            waitUntil(timeoutMillis = 10_000) { synced() }
            assertTrue(!showing("Can't reach"))
        }
    }

    @Test
    fun `while all is well there is no banner and no mark`() = app(sync = quickSync, setup = { heartbeat(500) }) {
        home()
        waitUntil(timeoutMillis = 15_000) { synced() }
        Thread.sleep(4_000)
        waitForIdle()
        assertTrue(!showing("Can't reach") && !showing("Signed out of") && !syncMarkShown())
    }

    // sneagan, 2026-11-27: "talon should alert the user if it hasn't been
    // able to contact the ship for 30 minutes". Ten seconds here.

    /** The notifications the app posts and takes back, by key. */
    private class Notices : io.nisfeb.talon.notify.Notifier {
        val posted = java.util.concurrent.CopyOnWriteArrayList<Pair<String, String>>()
        val cleared = java.util.concurrent.CopyOnWriteArrayList<String>()
        override fun notify(title: String, body: String, key: String?) { posted += (key ?: "") to title }
        override fun clear(key: String) { cleared += key }
        fun unreachable() = posted.filter { it.first == "unreachable:~zod" }.map { it.second }
        fun unreachableCleared() = cleared.count { it == "unreachable:~zod" }
    }

    private val quickAlert = quickSync.copy(alertAfterMs = 10_000)

    @Test
    fun `a ship silent past the mark is said once, coming back to the app does not say it again, and its return takes it back`() {
        val front = kotlinx.coroutines.flow.MutableStateFlow(true)
        val notices = Notices()
        app(sync = quickAlert, setup = { heartbeat(500) }, notifier = notices, foreground = front) { ship ->
            home()
            waitUntil(timeoutMillis = 15_000) { synced() }
            ship.refuseStream = true
            kotlinx.coroutines.runBlocking { ship.endStreams() }
            waitUntil(timeoutMillis = 30_000) { notices.unreachable().isNotEmpty() }
            assertTrue(notices.unreachable().single().startsWith("Can't reach ~zod since"), "${notices.unreachable()}")
            // Away and back mid-outage: the list says Connecting a moment,
            // and the notice is neither taken back nor posted again.
            val clears = notices.unreachableCleared()
            front.value = false
            Thread.sleep(500)
            front.value = true
            Thread.sleep(5_000)
            assertEquals(1, notices.unreachable().size, "${notices.unreachable()}")
            assertEquals(clears, notices.unreachableCleared(), "taken back with the ship still silent")
            // The ship answers again.
            ship.refuseStream = false
            waitUntil(timeoutMillis = 10_000) { showing("Try now") }
            onNodeWithText("Try now").performClick()
            waitUntil(timeoutMillis = 15_000) { notices.unreachableCleared() > clears }
            assertEquals(1, notices.unreachable().size)
        }
    }

    @Test
    fun `a quiet ship that is there is never said to be out of reach`() {
        val notices = Notices()
        app(sync = quickAlert, setup = { heartbeat(500) }, notifier = notices) {
            home()
            Thread.sleep(15_000)
            waitForIdle()
            assertEquals(emptyList(), notices.unreachable())
        }
    }

    // ---- A 1:1 call's meeting view, cameras and share: what party lines had (sneagan, 2026-10-29) ----

    /** A call's media: a camera that opens or not, and a share, as the test says. */
    private class VideoEngine : io.nisfeb.talon.call.CallEngine {
        private val desc = io.nisfeb.talon.call.SessionDesc("v=0\na=fingerprint:sha-256 AA:BB\n", "sha-256 AA:BB")
        override val state = kotlinx.coroutines.flow.MutableStateFlow(io.nisfeb.talon.call.MediaState.Idle)
        override val video = kotlinx.coroutines.flow.MutableStateFlow(io.nisfeb.talon.call.VideoState())
        val tries = java.util.concurrent.CopyOnWriteArrayList<Boolean>()
        val shares = java.util.concurrent.CopyOnWriteArrayList<io.nisfeb.talon.call.ScreenSource?>()
        @Volatile var opens = true
        /** Holds a camera that is closing until completed: a restart caught midway. */
        @Volatile var closing: kotlinx.coroutines.CompletableDeferred<Unit>? = null
        /** The far end's audio level and our microphone's. */
        @Volatile var level: Float? = null
        @Volatile var localLevel: Float? = null
        override fun audioLevel() = level
        override fun localAudioLevel() = localLevel
        override suspend fun setCameraEnabled(enabled: Boolean): Boolean {
            tries += enabled
            if (!enabled) {
                closing?.await()
                video.value = video.value.copy(localOn = false)
                return true
            }
            if (opens) video.value = video.value.copy(localOn = true, sharing = false)
            return opens
        }
        override suspend fun screenSources() = listOf(screen)
        override suspend fun setScreenShare(source: io.nisfeb.talon.call.ScreenSource?): Boolean {
            shares += source
            video.value = video.value.copy(localOn = source != null, sharing = source != null)
            return true
        }
        override suspend fun createOffer() = desc
        override suspend fun acceptOffer(remote: io.nisfeb.talon.call.SessionDesc) = desc
        override suspend fun setAnswer(remote: io.nisfeb.talon.call.SessionDesc) = Unit
        override fun setMuted(muted: Boolean) = Unit
        override fun close() = Unit

        companion object {
            val screen = io.nisfeb.talon.call.ScreenSource(1, "Screen", isWindow = false)
        }
    }

    private class Desk : io.nisfeb.talon.call.AudioDevices {
        override val supported = true
        override fun inputs() = listOf(io.nisfeb.talon.call.AudioDevice("mic", "Desk mic"))
        override fun outputs() = listOf(io.nisfeb.talon.call.AudioDevice("hp", "Headphones"))
    }

    private class Cameras : io.nisfeb.talon.call.VideoDevices {
        override val supported = true
        override fun cameras() = listOf(
            io.nisfeb.talon.call.VideoDevice("front", "Front camera"),
            io.nisfeb.talon.call.VideoDevice("back", "Back camera"),
        )
        @Volatile var chosen: String? = "front"
        override val selectedCamera: String? get() = chosen
        override fun selectCamera(id: String?) { chosen = id }
    }

    /** A live call from ~bus on a desktop with a microphone and two cameras. */
    private fun videoCall(block: ComposeUiTest.(FakeShip, VideoEngine, Cameras) -> Unit) {
        val engine = VideoEngine()
        val cameras = Cameras()
        app(
            setup = callingShip,
            calls = io.nisfeb.talon.call.CallEngineProvider { engine },
            audioDevices = Desk(),
            videoDevices = cameras,
        ) { ship ->
            liveCallFromBus(ship, engine.state)
            block(ship, engine, cameras)
        }
    }

    private fun ComposeUiTest.openCallMeeting() {
        onAllNodesWithContentDescription("More call options")[0].performClick()
        waitUntil(timeoutMillis = 5_000) { showing("Meeting view") }
        onNodeWithText("Meeting view").performClick()
        waitUntil(timeoutMillis = 5_000) { present("Minimize the call") }
    }

    private fun ComposeUiTest.pickCamera(label: String) {
        onAllNodesWithContentDescription("More call options")[0].performClick()
        onNodeWithText("Devices").performClick()
        waitUntil(timeoutMillis = 5_000) { showing(label) }
        onNodeWithText(label).performClick()
        onNodeWithText("Done").performClick()
    }

    private fun ComposeUiTest.pickMeetingCamera(label: String) {
        onNodeWithContentDescription("Meeting options").performClick()
        onNodeWithText("Devices").performClick()
        waitUntil(timeoutMillis = 5_000) { showing(label) }
        onNodeWithText(label).performClick()
        onNodeWithText("Done").performClick()
    }

    private fun ComposeUiTest.pictures() = onAllNodes(androidx.compose.ui.test.hasTestTag("call-video")).fetchSemanticsNodes()

    private fun hungUp(ship: FakeShip) = ship.pokesTo("trunk").any { "hangup" in it.json.toString() }

    @Test
    fun `a call's meeting view fills the window with its picture, and hangs up`() = videoCall { ship, engine, _ ->
        engine.video.value = io.nisfeb.talon.call.VideoState(localOn = true, remoteOn = true)
        waitUntil(timeoutMillis = 5_000) { pictures().size == 1 }
        val strip = pictures().single().boundsInRoot
        openCallMeeting()
        waitForIdle()
        assertEquals(1, pictures().size, "the picture is drawn once, not again under the meeting")
        val meeting = pictures().single().boundsInRoot
        assertTrue(meeting.height > MAX_VIDEO_PANE_HEIGHT.value * 0.85f, "the meeting's picture fills the window, with Leave apart under the rest: $meeting, the strip's $strip")
        // Mute, camera, share and leave, and the rest behind More.
        for (control in listOf("Mute", "Camera off", "Share", "Meeting options", "Hang up")) {
            assertTrue(present(control), "the meeting has $control")
        }
        assertTrue(!present("Devices") && !present("Full screen"), "behind More, not beside the others")
        // Hang up is solid red and sits below the rest, not in their row.
        val leave = onNodeWithTag("leave-button", useUnmergedTree = true)
        val disc = leave.captureToImage().toPixelMap()
        val px = disc[disc.width / 2, 6]
        assertTrue(px.red > px.green * 2 && px.red > px.blue * 2, "Hang up is red: $px")
        assertTrue(leave.getBoundsInRoot().top > onNodeWithContentDescription("Meeting options").getBoundsInRoot().bottom, "apart from More")
        onAllNodesWithContentDescription("Hang up")[0].performClick()
        waitUntil(timeoutMillis = 10_000) { hungUp(ship) }
        waitUntil(timeoutMillis = 5_000) { !present("Minimize the call") }
    }

    @Test
    fun `the meeting view minimizes to the strip, and the call goes on`() = videoCall { ship, _, _ ->
        openCallMeeting()
        onNodeWithContentDescription("Minimize the call").performClick()
        waitUntil(timeoutMillis = 5_000) { !present("Minimize the call") && present("More call options") }
        assertTrue(showing("· 00:0"), "still on the call")
        assertTrue(!hungUp(ship))
    }

    // With the camera off there is no picture above the strip, which
    // would push its device list below this short test window.
    @Test
    fun `a camera picked on the call's strip is the one that opens`() = videoCall { _, engine, cameras ->
        pickCamera("Back camera")
        waitUntil(timeoutMillis = 5_000) { cameras.chosen == "back" }
        Thread.sleep(300)
        assertEquals(emptyList(), engine.tries.toList(), "choosing a camera did not open it")
    }

    @Test
    fun `a camera picked in the meeting view reopens on it`() = videoCall { _, engine, cameras ->
        openCallMeeting()
        onNodeWithContentDescription("Camera").performClick()
        waitUntil(timeoutMillis = 5_000) { engine.tries.toList() == listOf(true) }
        pickMeetingCamera("Back camera")
        waitUntil(timeoutMillis = 5_000) { engine.tries.size == 3 }
        assertEquals("back", cameras.chosen)
        assertEquals(listOf(true, false, true), engine.tries.toList(), "closed, then opened on the new one")
    }

    @Test
    fun `a camera that won't start says so on the call`() = videoCall { _, engine, _ ->
        engine.opens = false
        onNodeWithContentDescription("Turn the camera on").performClick()
        waitUntil(timeoutMillis = 5_000) { showing("The camera wouldn't start") }
        engine.opens = true
        onNodeWithContentDescription("Turn the camera on").performClick()
        waitUntil(timeoutMillis = 5_000) { !showing("The camera wouldn't start") }
    }

    @Test
    fun `the meeting view shares a screen, and stops`() = videoCall { _, engine, _ ->
        openCallMeeting()
        onNodeWithContentDescription("Share").performClick()
        waitUntil(timeoutMillis = 5_000) { engine.shares.size == 1 && present("Stop sharing") }
        onNodeWithContentDescription("Stop sharing").performClick()
        waitUntil(timeoutMillis = 5_000) { engine.shares.size == 2 }
        assertEquals(listOf(VideoEngine.screen, null), engine.shares.toList())
    }

    // A camera being switched when the meeting view closes still comes
    // back, on the new one: the switch is the call's, not the view's.
    @Test
    fun `a camera picked in the meeting view reopens after the view is closed`() = videoCall { _, engine, cameras ->
        openCallMeeting()
        onNodeWithContentDescription("Camera").performClick()
        waitUntil(timeoutMillis = 5_000) { engine.tries.toList() == listOf(true) }
        val held = kotlinx.coroutines.CompletableDeferred<Unit>()
        engine.closing = held
        pickMeetingCamera("Back camera")
        waitUntil(timeoutMillis = 5_000) { engine.tries.size == 2 }
        // The device menu stays open while picking; a click outside it shuts it first.
        repeat(2) {
            if (present("Minimize the call")) onNodeWithContentDescription("Minimize the call").performClick()
            waitForIdle()
        }
        assertTrue(!present("Minimize the call"), "the meeting view closed")
        held.complete(Unit)
        waitUntil(timeoutMillis = 5_000) { engine.tries.size == 3 }
        assertEquals(listOf(true, false, true), engine.tries.toList())
        assertTrue(engine.video.value.localOn, "the camera is back on")
        assertEquals("back", cameras.chosen)
    }

    // The consent dialog rides with the call's controls, so the meeting
    // view asks it too: the DM tells them before any audio is tapped.
    @Test
    fun `the meeting view records only after the DM tells them`() {
        lateinit var engine: RecordedEngine
        app(setup = { callingShip(); engine = RecordedEngine(this) }, calls = io.nisfeb.talon.call.CallEngineProvider { engine }) { ship ->
            liveCallFromBus(ship, engine)
            openCallMeeting()
            onNodeWithContentDescription("Meeting options").performClick()
            onNodeWithText("Record").performClick()
            waitUntil(timeoutMillis = 5_000) { showing("in your chat with") }
            onNodeWithText("Start recording").performClick()
            waitUntil(timeoutMillis = 10_000) { engine.remote != null }
            assertTrue(chatSaid(ship, io.nisfeb.talon.call.CallController.RECORDING_ON))
            assertEquals(1, engine.chatAtTap, "the DM went, and was taken, before any audio was tapped")
            onNodeWithContentDescription("Meeting options").performClick()
            waitUntil(timeoutMillis = 5_000) { showing("Stop recording") }
        }
    }

    // ---- A 1:1 call's views at parity with a line's (sneagan, 2026-11-03) ----

    private fun ComposeUiTest.picture(tag: String) = onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot

    @Test
    fun `a call's meeting shows who is speaking, from the call's own audio`() = videoCall { _, engine, _ ->
        engine.video.value = io.nisfeb.talon.call.VideoState(localOn = true, remoteOn = true)
        openCallMeeting()
        assertTrue(!showing("Speaking"), "nobody is, yet")
        engine.level = 0.5f
        waitUntil(timeoutMillis = 5_000) { showing("Speaking") }
        engine.level = 0.001f
        waitUntil(timeoutMillis = 5_000) { !showing("Speaking") }
    }

    @Test
    fun `a call's meeting has gallery and speaker views, as a line's does`() = videoCall { _, engine, _ ->
        engine.video.value = io.nisfeb.talon.call.VideoState(localOn = true, remoteOn = true)
        openCallMeeting()
        waitForIdle()
        val them = picture("call-video")
        val us = picture("call-video-self")
        assertTrue(us.width < them.width / 2, "speaker view: ours is the small inset: $us in $them")
        meetingOption("Gallery view")
        waitForIdle()
        val g1 = picture("call-video")
        val g2 = picture("call-video-self")
        assertEquals(g1.width, g2.width, 1f, "the same size: $g1 $g2")
        assertEquals(g1.height, g2.height, 1f, "the same size: $g1 $g2")
        assertTrue(g2.left >= g1.right || g2.top >= g1.bottom, "apart, neither inset in the other: $g1 $g2")
        meetingOption("Speaker view")
        waitForIdle()
        assertTrue(picture("call-video-self").width < picture("call-video").width / 2, "back to the inset")
    }

    // ---- The meeting's chat beside the call (sneagan, 2026-11-02) ----

    private fun ComposeUiTest.meetingOption(item: String) {
        onNodeWithContentDescription("Meeting options").performClick()
        waitUntil(timeoutMillis = 5_000) { showing(item) }
        onNodeWithText(item).performClick()
    }

    private fun ComposeUiTest.composers() = onAllNodes(hasSetTextAction() and !androidx.compose.ui.test.hasContentDescription("Search")).fetchSemanticsNodes().size

    @Test
    fun `a call's meeting shows its DM beside the call, and what is written there goes`() {
        val engine = VideoEngine()
        app(seed = busSaid, setup = callingShip, calls = io.nisfeb.talon.call.CallEngineProvider { engine }) { ship ->
            liveCallFromBus(ship, engine.state)
            openCallMeeting()
            meetingOption("Show chat")
            waitUntil(timeoutMillis = 5_000) { busChatShown() }
            assertTrue(present("Hang up") && present("Minimize the call"), "still in the meeting")
            assertEquals(1, composers(), "the chat is drawn once, beside the meeting, not again under it")
            onNode(hasSetTextAction() and !androidx.compose.ui.test.hasContentDescription("Search")).performTextInput("see you there")
            onNodeWithContentDescription("Send").performClick()
            waitUntil(timeoutMillis = 10_000) { chatSaid(ship, "see you there") }
            // Out of the meeting, the chat is where it was, with what was said.
            onNodeWithContentDescription("Minimize the call").performClick()
            waitUntil(timeoutMillis = 5_000) { !present("Minimize the call") }
            waitUntil(timeoutMillis = 5_000) { busChatShown() && showing("see you there") }
            assertEquals(1, composers())
            assertTrue(!hungUp(ship))
        }
    }

    // Real time: the ship holds the post while the pane goes.
    @Test
    fun `a message sent just before the meeting's chat is hidden still goes`() {
        val engine = VideoEngine()
        app(seed = busSaid, setup = callingShip, calls = io.nisfeb.talon.call.CallEngineProvider { engine }) { ship ->
            liveCallFromBus(ship, engine.state)
            openCallMeeting()
            meetingOption("Show chat")
            waitUntil(timeoutMillis = 5_000) { busChatShown() }
            // Long enough that a slow runner still hides the pane first.
            ship.holdPoke = 5_000
            onNode(hasSetTextAction() and !androidx.compose.ui.test.hasContentDescription("Search")).performTextInput("held a moment")
            onNodeWithContentDescription("Send").performClick()
            meetingOption("Hide chat")
            waitForIdle()
            assertTrue(!chatSaid(ship, "held a moment"), "the ship had not taken it yet when the pane went")
            val until = System.currentTimeMillis() + 15_000
            while (!chatSaid(ship, "held a moment") && System.currentTimeMillis() < until) Thread.sleep(100)
            assertTrue(chatSaid(ship, "held a moment"), "the send outlived the pane")
        }
    }

    @Test
    fun `Escape in the meeting puts its chat away and leaves the call`() {
        val engine = VideoEngine()
        app(seed = busSaid, setup = callingShip, calls = io.nisfeb.talon.call.CallEngineProvider { engine }) { ship ->
            liveCallFromBus(ship, engine.state)
            openCallMeeting()
            meetingOption("Show chat")
            waitUntil(timeoutMillis = 5_000) { busChatShown() }
            onAllNodes(isRoot())[0].performKeyInput { pressKey(Key.Escape) }
            waitForIdle()
            onNodeWithContentDescription("Meeting options").performClick()
            waitUntil(timeoutMillis = 5_000) { showing("Show chat") }
            assertTrue(present("Minimize the call") && !hungUp(ship), "the meeting and the call go on")
        }
    }

    // Grubbery's stock apps on the way in, the whole way through the app.
    private fun quickDefaultApps(block: () -> Unit) {
        io.nisfeb.talon.urbit.DefaultApps.afterStartMs = 0
        io.nisfeb.talon.urbit.DefaultApps.pollMs = 50
        io.nisfeb.talon.urbit.DefaultApps.waitMs = 10_000
        try { block() } finally {
            io.nisfeb.talon.urbit.DefaultApps.afterStartMs = 20_000
            io.nisfeb.talon.urbit.DefaultApps.pollMs = 20_000
            io.nisfeb.talon.urbit.DefaultApps.waitMs = 5 * 60_000
        }
    }

    @Test
    fun `a ship without Armillary and Orrery is given them on the way in, and asked to approve them`() = quickDefaultApps {
        val stockApps = listOf("lattice", "auspex", "calendar", "armillary", "orrery")
        val missing = setOf("armillary", "orrery")
        app(defaultApps = true, setup = {
            scries["groups/v2/groups"] = "{}"
            val asked = { n: String -> api.any { it == """POST /apps/grubbery/desks/sync {"name":"$n"}""" } }
            answerApi = { m, p, _ ->
                when {
                    m == "GET" && p == "/apps/grubbery/desks/stock" ->
                        stockApps.joinToString(",", "[", "]") { n -> """{"name":"$n","kind":"github","synced":${n !in missing || asked(n)}}""" }
                    m == "POST" && p == "/apps/grubbery/desks/sync" -> "syncing"
                    // Each app asks for its approvals once it is here.
                    p == "/apps/grubbery/asks.json" ->
                        missing.filter(asked).joinToString(",", "[", "]") { """{"app":"$it","poke":[],"peek":[],"make":[]}""" }
                    p == "/apps/grubbery/approved.json" -> "{}"
                    else -> null
                }
            }
        }) { ship ->
            waitUntil(timeoutMillis = 20_000) { ship.api.count { it.startsWith("POST /apps/grubbery/desks/sync ") } == 2 }
            assertEquals(
                listOf(
                    // The shell rebuilt first, or a fresh one pairs nothing (grubbery#13).
                    "POST /apps/grubbery/permits/refresh {}",
                    """POST /apps/grubbery/desks/sync {"name":"armillary"}""",
                    """POST /apps/grubbery/desks/sync {"name":"orrery"}""",
                ),
                ship.api.filter { it.startsWith("POST /apps/grubbery/") },
                "the two it lacks, by name, and nothing for the three it has",
            )
            assertTrue(ship.pokesTo("hood").isEmpty(), "Grubbery is there: no install")
            waitUntil(timeoutMillis = 20_000) { showing("2 apps need their permissions approved") }
        }
    }

    @Test
    fun `a ship without Grubbery has it installed from ricsul on the way in`() = quickDefaultApps {
        // eyre's 404 for every Grubbery path: the desk is not there.
        app(defaultApps = true, setup = { scries["groups/v2/groups"] = "{}" }) { ship ->
            waitUntil(timeoutMillis = 20_000) { ship.pokesTo("hood").isNotEmpty() }
            val install = ship.pokesTo("hood").single()
            assertEquals("kiln-install", install.mark)
            assertEquals(
                listOf("grubbery", "~ricsul-bilwyt", "grubbery"),
                listOf("local", "ship", "desk").map { install.json.jsonObject[it]!!.jsonPrimitive.content },
            )
        }
    }

    @Test
    fun `a ship without Groups has it installed on the way in, and its chats are read once it is there`() = quickDefaultApps {
        val up = java.util.concurrent.atomic.AtomicBoolean(false)
        app(defaultApps = true, setup = {
            answerApi = { m, p, _ -> if (m == "GET" && p == "/apps/grubbery/desks/stock") """[{"name":"lattice","synced":true}]""" else null }
            // %groups, and the chats it holds, once it is up.
            answerScry = { p ->
                if (!up.get()) null
                else when {
                    p == "groups/v2/groups" -> "{}"
                    "init-posts" in p -> """{"chat":{},"channels":{}}"""
                    else -> null
                }
            }
        }) { ship ->
            waitUntil(timeoutMillis = 20_000) { ship.pokesTo("hood").isNotEmpty() }
            val install = ship.pokesTo("hood").first()
            assertEquals("kiln-install", install.mark)
            assertEquals(
                listOf("groups", "~nisfeb", "groups"),
                listOf("local", "ship", "desk").map { install.json.jsonObject[it]!!.jsonPrimitive.content },
            )
            // The first pass had nothing to read the chats from.
            waitUntil(timeoutMillis = 20_000) { showing("Couldn't load your chats") }
            up.set(true)
            // Groups is up: the chats are read, not only the channel resumed.
            // Resumed, the list said it could not load them until a restart.
            // The banner goes as the next pass starts, a beat before the list
            // is read: the list's own words are the sign.
            waitUntil(timeoutMillis = 20_000) { showing("No direct messages yet") || showing("No groups yet") }
            assertTrue(!showing("Couldn't load your chats"), "the list, read")
        }
    }

    @Test
    fun `an external talon group link queued at cold start opens the group home`() {
        io.nisfeb.talon.urbit.OpenTalonLinkRequests.enqueue("talon://group/~bus/crew")
        app(waitForHome = false) {
            waitUntil(timeoutMillis = 10_000) { showing("You haven't joined this group") }
        }
    }

    @Test
    fun `an external talon channel link arriving while running opens the channel`() = app(seed = {
        messages().upsert(
            MessageEntity(
                whom = "chat/~bus/general",
                id = "100",
                author = "~bus",
                sentMs = 1_700_000_000_000L,
                contentJson = """[{"inline":["hello from external link"]}]""",
                kind = "/chat",
            ),
        )
    }) {
        home()
        io.nisfeb.talon.urbit.OpenTalonLinkRequests.enqueue("talon://chat/chat%2F~bus%2Fgeneral?id=100")
        waitUntil(timeoutMillis = 10_000) { showing("hello from external link") }
    }

    @Test
    fun `opening an unread DM lands with the New divider visible at the top of the chat`() = app(seed = {
        for (i in 1..60) {
            val id = "~bus/1701411845%03d".format(i)
            messages().upsert(
                MessageEntity(
                    whom = "~bus",
                    id = id,
                    author = if (i % 2 == 0) "~bus" else "~zod",
                    sentMs = 1_700_000_000_000L + i * 60_000L,
                    contentJson = """[{"inline":["dm line $i"]}]""",
                    kind = "/chat",
                ),
            )
            if (i >= 35) reactions().upsert(io.nisfeb.talon.data.ReactionEntity("~bus", id, "~bus", "👍"))
        }
        unreads().upsert(
            io.nisfeb.talon.data.UnreadEntity(
                whom = "~bus", count = 26, notifyCount = 0, recencyMs = 1_700_003_600_000L,
                firstUnreadId = "~bus/1701411845035",
            ),
        )
    }) {
        onNodeWithText("DMs", substring = true).performClick()
        waitUntil(timeoutMillis = 10_000) { onAllNodesWithText("~bus").fetchSemanticsNodes().isNotEmpty() }
        onAllNodesWithText("~bus")[0].performClick()
        waitUntil(timeoutMillis = 10_000) { onAllNodesWithText("New").fetchSemanticsNodes().isNotEmpty() }
        waitForIdle()
        val chatList = onAllNodes(androidx.compose.ui.test.hasScrollToIndexAction())
            .fetchSemanticsNodes()
            .maxBy { it.boundsInRoot.left }
            .boundsInRoot
        val divider = onNodeWithText("New").fetchSemanticsNode().boundsInRoot
        assertTrue(
            divider.top >= chatList.top + 16f && divider.bottom <= chatList.top + 80f,
            "New divider visible near the top of the chat (list.top=${chatList.top}, divider=$divider)",
        )
    }

    private class ShellFakeSpeech : Speech {
        override val available = true
        override val paced = true
        override val speaking = kotlinx.coroutines.flow.MutableStateFlow(false)
        val spoken: MutableList<String> = java.util.concurrent.CopyOnWriteArrayList()
        val cues: MutableList<Cue> = java.util.concurrent.CopyOnWriteArrayList()

        override fun speak(text: String) {
            speaking.value = true
            spoken += text
            speaking.value = false
        }

        override fun enqueue(text: String) {
            speaking.value = true
            spoken += text
            speaking.value = false
        }

        override fun stop() { speaking.value = false }
        override fun cue(cue: Cue) { cues += cue }
    }

    private class ShellFakeDictation(
        private val utterances: ArrayDeque<String>? = null,
    ) : Dictation {
        override val available = true
        override val state = kotlinx.coroutines.flow.MutableStateFlow<DictationState>(DictationState.Idle)
        @Volatile private var activeToken = 0

        override fun start(onPartial: (String) -> Unit, onFinal: (String) -> Unit, handsFree: Boolean) {
            val token = ++activeToken
            state.value = DictationState.Listening
            val queue = utterances ?: return
            Thread {
                Thread.sleep(30)
                if (activeToken != token) return@Thread
                val next = synchronized(queue) { queue.removeFirstOrNull() }
                if (!next.isNullOrBlank()) {
                    onPartial(next)
                    onFinal(next)
                }
                if (activeToken == token) state.value = DictationState.Idle
            }.apply { isDaemon = true }.start()
        }

        override fun stop() {
            activeToken++
            state.value = DictationState.Idle
        }

        override fun cancel() {
            activeToken++
            state.value = DictationState.Idle
        }
    }

    private fun withMockModelServer(
        answer: String = "Sunny all week.",
        block: (baseUrl: String, asked: MutableList<String>) -> Unit,
    ) {
        val asked: MutableList<String> = java.util.concurrent.CopyOnWriteArrayList()
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/chat/completions") { ex ->
            asked += ex.requestBody.readBytes().decodeToString()
            val body = """{"id":"x","object":"chat.completion","choices":[{"index":0,"finish_reason":"stop",
                "message":{"role":"assistant","content":${kotlinx.serialization.json.JsonPrimitive(answer)}}}]}""".toByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            block("http://127.0.0.1:${server.address.port}/v1", asked)
        } finally {
            server.stop(0)
        }
    }

    private fun assistantAi(baseUrl: String) = FakeAiSettings(
        io.nisfeb.talon.ai.paidSettings(
            row = io.nisfeb.talon.ai.armillaryRow(
                base = baseUrl,
                suggested = mapOf("default" to "test-model"),
            ),
        ),
    )

    @Test
    fun `voice started in Assistant survives navigating to Home, shows ActiveVoiceBar, reopens Assistant, and stops on End voice`() {
        withMockModelServer { baseUrl, _ ->
            val dictation = ShellFakeDictation()
            val speech = ShellFakeSpeech()
            val ui = InMemoryUiSettings(initialRailVisibility = RailItem.entries.associateWith { true })
                .apply { setRailVisibility(RailItem.Assistant, true) }
            app(ai = assistantAi(baseUrl), ui = ui, dictation = dictation, speech = speech) {
                waitUntil(timeoutMillis = 10_000) { present("Assistant") }
                onNodeWithContentDescription("Assistant").performClick()
                waitUntil(timeoutMillis = 10_000) { showing("Voice") }

                // Start hands-free voice inside Assistant.
                onNodeWithText("Voice").performClick()
                waitUntil(timeoutMillis = 10_000) { showing("Voice: Listening…") && showing("End voice") }
                assertEquals(DictationState.Listening, dictation.state.value)

                // Navigate away to Home: loop stays active, ActiveVoiceBar renders, and Home Talk switches to "Stop voice".
                onNodeWithContentDescription("Home").performClick()
                waitUntil(timeoutMillis = 10_000) { showing("Good ") && showing("Voice: Listening…") && showing("End voice") }
                assertEquals(DictationState.Listening, dictation.state.value)
                assertTrue(present("Stop voice"), "Home Talk tooltip/description should reflect active voice loop")

                // Tapping the ActiveVoiceBar reopens Assistant while keeping voice active.
                onNodeWithText("Voice: Listening…").performClick()
                waitUntil(timeoutMillis = 10_000) { showing("Ask or tell") }
                assertEquals(DictationState.Listening, dictation.state.value)

                // Navigate back to Home and stop via "End voice" on ActiveVoiceBar.
                onNodeWithContentDescription("Home").performClick()
                waitUntil(timeoutMillis = 10_000) { showing("Good ") && showing("End voice") }
                onNodeWithText("End voice").performClick()
                waitUntil(timeoutMillis = 10_000) { !showing("End voice") && dictation.state.value == DictationState.Idle }
                assertTrue(present("Talk to Archie"), "Home Talk tooltip/description should return to Talk to Archie after stopping")
            }
        }
    }

    // The push was launched on the effect that set it up, which had already
    // ended: a change to the AI settings never reached another device.
    @Test
    fun `a change to the AI settings is sent to the ship while the app is open`() {
        val ai = FakeAiSettings()
        app(ai = ai, createSettingsSync = { db -> io.nisfeb.talon.urbit.SettingsSyncImpl(db = db, aiSettings = ai) }) { ship ->
            waitUntil(timeoutMillis = 10_000) { ai.onStateChange != null }
            ai.setPrivateModel("http://box.test/v1", "small", "")
            Thread.sleep(500)
            val before = ship.pokesTo("settings").size
            ai.onStateChange!!(ai.state.value, false)
            waitUntil(timeoutMillis = 10_000) { ship.pokesTo("settings").size > before }
            assertTrue("ai" in ship.pokesTo("settings").last().json.toString(), ship.pokesTo("settings").last().json.toString())
        }
    }

    // Signed out with no other ship, the hook still held the ship left: a
    // change made at the login form was sent to it.
    @Test
    fun `signed out, a change to the AI settings is sent to no ship`() {
        val store = io.nisfeb.talon.urbit.DesktopSessionStore(File(createTempDirectory("talon-one-").toFile(), "sessions.json"))
        store.save(io.nisfeb.talon.urbit.SavedSession("https://ship.test", "~zod", "test-session", "0v1", "ship.test"))
        val ai = FakeAiSettings()
        app(sessions = { store }, ai = ai, createSettingsSync = { db -> io.nisfeb.talon.urbit.SettingsSyncImpl(db = db, aiSettings = ai) }) { _ ->
            waitUntil(timeoutMillis = 10_000) { ai.onStateChange != null }
            onAllNodesWithContentDescription("Switch node").onFirst().performClick()
            waitUntil(timeoutMillis = 5_000) { showing("Sign out of") }
            onNodeWithText("Sign out of", substring = true).performClick()
            waitUntil(timeoutMillis = 10_000) { showing("Connect") }
            waitForIdle()
            assertEquals(null, ai.onStateChange)
        }
    }

    @Test
    fun `the assistant answers through the chat composer's pill`() {
        withMockModelServer(answer = "Sunny all week.") { baseUrl, asked ->
            val ai = assistantAi(baseUrl)
            val ui = InMemoryUiSettings(initialRailVisibility = RailItem.entries.associateWith { true })
                .apply { setRailVisibility(RailItem.Assistant, true) }
            app(
                ai = ai,
                ui = ui,
                createSettingsSync = { db -> io.nisfeb.talon.urbit.SettingsSyncImpl(db = db, aiSettings = ai) },
            ) { ship ->
                waitUntil(timeoutMillis = 10_000) { present("Assistant") }
                onNodeWithContentDescription("Assistant").performClick()
                waitUntil(timeoutMillis = 10_000) { showing("Ask or tell") }
                onNodeWithTag("composer-pill").assertExists()
                onNode(hasSetTextAction()).performTextInput("check the forecast")
                onNodeWithContentDescription("Send").performClick()
                waitUntil(timeoutMillis = 15_000) { showing("Sunny all week.") }
                assertTrue(asked.any { "check the forecast" in it }, "the model got the question: $asked")
                waitUntil(timeoutMillis = 10_000) { showing("check the forecast") }

                val before = ship.pokesTo("settings").count { "del-bucket" in it.json.toString() }
                onNodeWithContentDescription("More").performClick()
                onNodeWithText("Clear all conversations").performClick()
                onNodeWithText("Delete").performClick()
                waitUntil(timeoutMillis = 10_000) { showing("No conversations yet.") }
                // Both of the assistant's buckets, once.
                waitUntil(timeoutMillis = 10_000) {
                    ship.pokesTo("settings").count { "del-bucket" in it.json.toString() } - before == 2
                }
                Thread.sleep(300)
                assertEquals(2, ship.pokesTo("settings").count { "del-bucket" in it.json.toString() } - before)
            }
        }
    }

    /**
     * The owner's own Armillary with the owner's own Gemini key, on a ship
     * whose only MCP is Grubbery's: the proxy refuses a stream as
     * armillary's +serve-proxy does, the model refuses a tool call that
     * comes back without its signature as Gemini does, and a tool that
     * writes still asks first.
     */
    @Test
    fun `the assistant works through the ship's own Armillary proxy, tools and all`() {
        val asked: MutableList<String> = java.util.concurrent.CopyOnWriteArrayList()
        val signed = """"extra_content":{"google":{"thought_signature":"sig+/="}}"""
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/apps/armillary/v1/chat/completions") { ex ->
            val sent = ex.requestBody.readBytes().decodeToString()
            asked += sent
            val toolRan = "the file is written" in sent
            val (status, body) = when {
                "\"stream\"" in sent -> 400 to """{"error":{"message":"stream: not supported on the proxy; take a lease"}}"""
                toolRan && signed !in sent -> 400 to """{"error":{"message":"Function call is missing a thought_signature"}}"""
                toolRan -> 200 to """{"choices":[{"finish_reason":"stop","message":{"role":"assistant","content":"All written down."}}]}"""
                else -> 200 to """{"choices":[{"finish_reason":"tool_calls","message":{"role":"assistant","content":null,"tool_calls":[
                    {"id":"c1","type":"function",$signed,"function":{"name":"write_file","arguments":"{}"}}]}}]}"""
            }
            val out = body.toByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(status, out.size.toLong())
            ex.responseBody.use { it.write(out) }
        }
        server.start()
        try {
            app(
                ai = assistantAi("http://127.0.0.1:${server.address.port}/apps/armillary/v1"),
                setup = {
                    val tool = """{"name":"write_file","description":"Write a file","inputSchema":{"type":"object"}}"""
                    answerApi = { method, path, body ->
                        when {
                            method == "GET" && path == "/grubbery/mcp/api/tools" -> """{"jsonrpc":"2.0","id":1,"result":{"tools":[$tool]}}"""
                            path != "/grubbery/mcp" -> null
                            "tools/list" in body -> """{"jsonrpc":"2.0","id":1,"result":{"tools":[{"name":"call_tool"},{"name":"list_tools"}]}}"""
                            "tools/call" in body -> """{"jsonrpc":"2.0","id":1,"result":{"content":[{"type":"text","text":"the file is written"}]}}"""
                            else -> """{"jsonrpc":"2.0","id":1,"result":{}}"""
                        }
                    }
                },
            ) { ship ->
                fun toolCalls() = ship.api.count { it.startsWith("POST /grubbery/mcp") && "tools/call" in it }
                waitUntil(timeoutMillis = 10_000) { present("Assistant") }
                onNodeWithContentDescription("Assistant").performClick()
                waitUntil(timeoutMillis = 10_000) { showing("Node tools: 1 available") }
                onNode(hasSetTextAction()).performTextInput("write it down")
                onNodeWithContentDescription("Send").performClick()
                waitUntil(timeoutMillis = 15_000) { showing("Allow") }
                assertEquals(0, toolCalls(), "a write ran before it was allowed")
                onNodeWithText("Allow").performClick()
                waitUntil(timeoutMillis = 15_000) { showing("All written down.") }
                assertEquals(1, toolCalls())
                assertEquals(2, asked.size, "$asked")
            }
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `desktop Home Talk with no desk opens Assistant and routes the spoken turn to the model`() {
        withMockModelServer(answer = "Sunny all week.") { baseUrl, asked ->
            val dictation = ShellFakeDictation(ArrayDeque(listOf("check the forecast", "stop")))
            val speech = ShellFakeSpeech()
            app(ai = assistantAi(baseUrl), dictation = dictation, speech = speech) {
                // Go straight to Home without ever opening Assistant (so hasDesk == false).
                onNodeWithContentDescription("Home").performClick()
                waitUntil(timeoutMillis = 10_000) { present("Talk to Archie") }
                onNodeWithContentDescription("Talk to Archie").performClick()

                // Assistant opens automatically and receives the spoken turn.
                waitUntil(timeoutMillis = 15_000) { showing("Sunny all week.") }
                assertTrue(asked.any { "check the forecast" in it }, "model must receive spoken turn: $asked")
                waitUntil(timeoutMillis = 10_000) { speech.spoken.any { "Sunny all week." in it } }
                waitUntil(timeoutMillis = 10_000) { !showing("End voice") }
            }
        }
    }

    @Test
    fun `voiceConfirmBeforeSend setting flows from UiSettings into host VoiceController`() {
        withMockModelServer(answer = "Draft sent.") { baseUrl, asked ->
            val ui = InMemoryUiSettings(initialRailVisibility = RailItem.entries.associateWith { true })
                .apply { setVoiceConfirmBeforeSend(true) }
            val dictation = ShellFakeDictation(ArrayDeque(listOf("schedule lunch with Alice", "send", "stop")))
            val speech = ShellFakeSpeech()
            app(ai = assistantAi(baseUrl), ui = ui, dictation = dictation, speech = speech) {
                onNodeWithContentDescription("Home").performClick()
                waitUntil(timeoutMillis = 10_000) { present("Talk to Archie") }
                onNodeWithContentDescription("Talk to Archie").performClick()

                waitUntil(timeoutMillis = 15_000) { showing("Draft sent.") }
                assertTrue(
                    speech.spoken.any { "Say send, cancel, or say it again." in it },
                    "voiceConfirmBeforeSend must read back draft before sending: ${speech.spoken}",
                )
                assertTrue(asked.any { "schedule lunch with Alice" in it }, "confirmed draft must reach model: $asked")
                waitUntil(timeoutMillis = 10_000) { !showing("End voice") }
            }
        }
    }
    @Test
    fun `loop foreground ticker pauses when appForeground is false and resumes when foregrounded`() {
        val front = kotlinx.coroutines.flow.MutableStateFlow(false)
        val reschedules = java.util.concurrent.atomic.AtomicInteger(0)
        val scheduler = object : io.nisfeb.talon.ai.LoopScheduler {
            override fun reschedule() { reschedules.incrementAndGet() }
        }
        var dbRef: AppDatabase? = null
        val loopAi = FakeAiSettings().apply {
            applyRemote(
                io.nisfeb.talon.ai.paidSettings(
                    row = io.nisfeb.talon.ai.armillaryRow("sk-test", base = "http://127.0.0.1:1"),
                ),
            )
        }
        app(
            ai = loopAi,
            foreground = front,
            loopScheduler = scheduler,
            onDb = { dbRef = it },
            seed = {
                loops().upsert(
                    io.nisfeb.talon.data.LoopEntity(
                        id = 1L,
                        gid = "due-bg-test",
                        name = "Due loop",
                        prompt = "check",
                        intervalMinutes = 60,
                        enabled = true,
                        createdAt = 1L,
                        updatedAt = 1L,
                        lastRunAt = 0L,
                    ),
                )
            },
        ) {
            // While backgrounded, scheduler is re-armed for background execution
            // and the foreground ticker does NOT run the due loop.
            waitUntil(timeoutMillis = 5_000) { reschedules.get() > 0 }
            mainClock.advanceTimeBy(120_000)
            Thread.sleep(500)
            waitForIdle()
            val db = requireNotNull(dbRef)
            assertEquals(0L, runBlocking { db.loops().get(1L)!!.lastRunAt }, "ticker must pause while backgrounded")

            // Coming to the foreground resumes the ticker and runs the due loop.
            front.value = true
            waitUntil(timeoutMillis = 10_000) { runBlocking { db.loops().get(1L)!!.lastRunAt } > 0L }
        }
    }

    @Test
    fun `LoopsScreen receives the real loopScheduler and Run now reschedules`() {
        val reschedules = java.util.concurrent.atomic.AtomicInteger(0)
        val scheduler = object : io.nisfeb.talon.ai.LoopScheduler {
            override fun reschedule() { reschedules.incrementAndGet() }
        }
        var dbRef: AppDatabase? = null
        val recent = System.currentTimeMillis()
        val loopAi = FakeAiSettings().apply {
            applyRemote(
                io.nisfeb.talon.ai.paidSettings(
                    row = io.nisfeb.talon.ai.armillaryRow("sk-test", base = "http://127.0.0.1:1"),
                ),
            )
        }
        app(
            ai = loopAi,
            loopScheduler = scheduler,
            onDb = { dbRef = it },
            seed = {
                loops().upsert(
                    io.nisfeb.talon.data.LoopEntity(
                        id = 1L,
                        gid = "shell-loop-1",
                        name = "Morning digest",
                        prompt = "summarise",
                        intervalMinutes = 60,
                        enabled = true,
                        createdAt = 1L,
                        updatedAt = 1L,
                        lastRunAt = recent,
                    ),
                )
            },
        ) {
            waitUntil(timeoutMillis = 5_000) { reschedules.get() > 0 }
            onNodeWithContentDescription("Settings").performClick()
            waitUntil(timeoutMillis = 5_000) { showing("AI") }
            onNodeWithText("AI").performClick()
            waitUntil(timeoutMillis = 5_000) { showing("Run a saved prompt over your chats") }
            onNodeWithText("Run a saved prompt over your chats", substring = true).performScrollTo().performClick()
            waitUntil(timeoutMillis = 5_000) { showing("Morning digest") }

            // Toggling the loop in LoopsScreen calls the real loopScheduler.
            val beforeToggle = reschedules.get()
            onNode(androidx.compose.ui.test.isToggleable()).performClick()
            waitUntil(timeoutMillis = 5_000) { reschedules.get() > beforeToggle }

            // Open the loop detail and click "Run now" -> runs and reschedules.
            onNodeWithText("Morning digest").performClick()
            waitUntil(timeoutMillis = 5_000) { showing("Run now") }
            val beforeRunNow = reschedules.get()
            onNodeWithText("Run now").performClick()
            val db = requireNotNull(dbRef)
            waitUntil(timeoutMillis = 10_000) {
                reschedules.get() > beforeRunNow && runBlocking { db.loops().get(1L)!!.lastRunAt } > recent
            }
        }
    }

    @Test
    fun `MCP server sync respects localOnly and device-local trustPolicy end to end against FakeShip`() {
        val ui = InMemoryUiSettings()
        val secretStore = io.nisfeb.talon.ai.InMemoryMcpSecretStore()
        io.nisfeb.talon.ai.McpSecretStores.install(secretStore)
        try {
            val ai = FakeAiSettings()
            app(
                ai = ai,
                ui = ui,
                createSettingsSync = { db ->
                    io.nisfeb.talon.urbit.SettingsSyncImpl(
                        db = db,
                        aiSettings = ai,
                        mcpSecretStore = { secretStore },
                    )
                },
                setup = {
                    scries["settings/desk/talon"] =
                        """{"desk":{"ui-prefs":{"power-features":"{\"enabled\":false}"}}}"""
                },
            ) { ship ->
                // Wait for settings sync bootstrap to complete and attach watchers.
                waitUntil(timeoutMillis = 10_000) {
                    "settings/desk/talon" in ship.subscribed
                }

                // 1. Adding a localOnly ("Don't sync") server sends ZERO mcp-servers pokes to the ship.
                ui.setMcpServers(
                    listOf(
                        io.nisfeb.talon.ai.McpServerConfig(
                            id = "zapier-private",
                            name = "Zapier Private",
                            transport = io.nisfeb.talon.ai.McpTransportKind.StreamableHttp,
                            url = "https://actions.zapier.com/mcp/secret-token-xyz",
                            localOnly = true,
                            updatedAt = 100L,
                        ),
                    ),
                )
                Thread.sleep(250)
                val pokesAfterLocalOnly = ship.pokesTo("settings")
                    .map { it.json.toString() }
                    .filter { "\"entry-key\":\"mcp-servers\"" in it }
                assertTrue(pokesAfterLocalOnly.isEmpty(), "localOnly server must not push to %settings: $pokesAfterLocalOnly")

                // 2. Adding a syncable server pushes schemaVersion 1 without secrets, trustPolicy, approvedSurfaces, or localOnly.
                ui.setMcpServers(
                    ui.mcpServers.value + io.nisfeb.talon.ai.McpServerConfig(
                        id = "linear-1",
                        name = "Linear",
                        transport = io.nisfeb.talon.ai.McpTransportKind.StreamableHttp,
                        url = "https://mcp.linear.app/mcp",
                        bearerToken = "never-on-wire",
                        trustPolicy = io.nisfeb.talon.ai.McpTrustPolicy.TrustAll,
                        approvedSurfaces = setOf(io.nisfeb.talon.ai.McpSurface.Assistant, io.nisfeb.talon.ai.McpSurface.Voice),
                        updatedAt = 200L,
                    ),
                )
                waitUntil(timeoutMillis = 10_000) {
                    ship.pokesTo("settings").any { "\"entry-key\":\"mcp-servers\"" in it.json.toString() }
                }
                val wire = ship.pokesTo("settings")
                    .map { it.json.toString() }
                    .last { "\"entry-key\":\"mcp-servers\"" in it }
                assertTrue("schemaVersion" in wire && "linear-1" in wire, "expected schemaVersion + linear-1: $wire")
                assertTrue("never-on-wire" !in wire, "bearerToken must never sync: $wire")
                assertTrue("TrustAll" !in wire, "trustPolicy must never sync: $wire")
                assertTrue("approvedSurfaces" !in wire, "approvedSurfaces must never sync: $wire")
                assertTrue("zapier-private" !in wire && "secret-token-xyz" !in wire, "localOnly server must never sync: $wire")
            }
        } finally {
            io.nisfeb.talon.ai.McpSecretStores.reset()
        }
    }

    @Test
    fun `new user default sidebar shows only Chat, Calendar, Profile, Invites, and Settings while hidden items stay in More`() {
        app(ui = InMemoryUiSettings()) {
            // Exactly the five minimal default sidebar items are on the rail.
            for (label in listOf("Chats", "Calendar", "My profile", "Invites", "Settings")) {
                assertTrue(present(label), "$label should be on the default sidebar")
            }
            for (label in listOf("Home", "Mail", "Tasks", "Statuses", "Bookmarks", "Activity", "Moderation", "Orrery", "Assistant")) {
                assertTrue(!present(label), "$label should be off the default sidebar")
            }
            // Hidden items remain reachable from the More overflow menu (including Tasks).
            onNodeWithContentDescription("More").performClick()
            waitUntil(timeoutMillis = 5_000) { showing("Mail") && showing("Tasks") && showing("Home") }
        }
    }

    @Test
    fun `right-clicking a sidebar item hides it, persists to SettingsSync, and switches active tab back to Chats`() {
        lateinit var shipDb: AppDatabase
        app(
            ui = InMemoryUiSettings(),
            onDb = { db -> shipDb = db },
            createSettingsSync = { db -> io.nisfeb.talon.urbit.SettingsSyncImpl(db = db, aiSettings = FakeAiSettings()) },
            setup = withCalendar(),
        ) { ship ->
            // Open Calendar, then right-click its rail icon and hide it.
            onNodeWithContentDescription("Calendar").performClick()
            waitUntil(timeoutMillis = 5_000) { showing("Today") }
            onNodeWithContentDescription("Calendar").performMouseInput {
                rightClick(center)
            }
            waitUntil(timeoutMillis = 5_000) { showing("Hide from menu") }
            onNodeWithText("Hide from menu").performClick()

            // Persists Calendar=false in Room and pokes %settings.
            waitUntil(timeoutMillis = 5_000) {
                runBlocking { shipDb.railItemPrefs().streamAll().first() }
                    .any { it.itemName == "Calendar" && !it.visible }
            }
            waitUntil(timeoutMillis = 5_000) {
                ship.pokesTo("settings").any { "rail-items" in it.json.toString() && "Calendar" in it.json.toString() }
            }
            // Active pane tab switched back to Chats so the user isn't stranded.
            home()

            // Chats cannot be hidden via right-click.
            onNodeWithContentDescription("Chats").performMouseInput {
                rightClick(center)
            }
            waitUntil(timeoutMillis = 5_000) { showing("Edit menu") }
            assertTrue(!showing("Hide from menu"), "Chats must never offer Hide from menu")
        }
    }

    @Test
    fun `unconfigured Assistant and Orrery stay on the rail and prompt setup, and hiding Tasks moves it to More`() {
        val ui = InMemoryUiSettings(
            initialRailVisibility = mapOf(
                RailItem.Assistant to true,
                RailItem.Actions to true,
                RailItem.Tasks to false,
            ),
        )
        app(ui = ui, setup = withCalendar()) { ship ->
            // Default FakeAiSettings has no AI model and Orrery off: both
            // still appear on the rail because they are enabled in Sidebar settings,
            // while hidden Tasks moves to the More menu.
            assertTrue(present("Assistant"), "Assistant stays on the rail when visible")
            assertTrue(present("Orrery"), "Orrery stays on the rail when visible")
            assertTrue(!present("Tasks"), "hidden Tasks is off the rail")

            // Clicking Assistant opens the setup prompt and deep-links to Settings -> AI.
            onNodeWithContentDescription("Assistant").performClick()
            waitUntil(timeoutMillis = 5_000) { showing("Set up AI to use Assistant") }
            onNodeWithText("Choose a model").performClick()
            waitUntil(timeoutMillis = 5_000) { showing("Features") }
            press(Key.Escape)
            waitUntil(timeoutMillis = 5_000) { showing("Set up AI to use Assistant") }

            // Clicking Orrery opens the setup prompt without contacting /apps/orrery,
            // and deep-links to Settings -> Assistant (Orrery).
            onNodeWithContentDescription("Orrery").performClick()
            waitUntil(timeoutMillis = 5_000) { showing("Orrery isn't enabled yet") }
            assertTrue(
                ship.api.none { "/apps/orrery" in it } && ship.requests.none { "/apps/orrery" in it },
                "off Orrery must not contact the ship: api=${ship.api}, req=${ship.requests}",
            )
            onNodeWithText("Turn on Orrery").performClick()
            waitUntil(timeoutMillis = 5_000) { showing("Enable Groundwire Assistant") }
            press(Key.Escape)
            waitUntil(timeoutMillis = 5_000) { showing("Orrery isn't enabled yet") }
            onNodeWithContentDescription("Chats").performClick()
            home()

            // Hidden Tasks is still reachable from the More menu.
            onNodeWithContentDescription("More").performClick()
            waitUntil(timeoutMillis = 5_000) { showing("Tasks") }
            onNodeWithText("Tasks").performClick()
            waitUntil(timeoutMillis = 10_000) { showing("Add task") }
        }
    }

    @Test
    fun `Turn on Orrery lands on the Orrery page of Settings, and back returns`() {
        val ui = InMemoryUiSettings(initialRailVisibility = mapOf(RailItem.Actions to true))
        app(ui = ui) { ship ->
            onNodeWithContentDescription("Orrery").performClick()
            waitUntil(timeoutMillis = 5_000) { showing("Orrery isn't enabled yet") }
            assertTrue(showing("Orrery keeps track of what you owe"), "says what it does")
            onNodeWithText("Turn on Orrery").performClick()
            waitUntil(timeoutMillis = 5_000) { showing("Enable Groundwire Assistant") }
            press(Key.Escape)
            waitUntil(timeoutMillis = 5_000) { showing("Turn on Orrery") }
            assertTrue(ship.api.none { "/apps/orrery" in it }, "off means off: ${ship.api}")
        }
    }

    @Test
    fun `Assistant turned off in AI settings shows a turn-on prompt`() {
        val ai = FakeAiSettings(
            io.nisfeb.talon.ai.paidSettings().copy(
                agentEnabled = false,
                askUrbitEnabled = false,
            ),
        )
        val ui = InMemoryUiSettings(initialRailVisibility = mapOf(RailItem.Assistant to true))
        app(ui = ui, ai = ai) {
            onNodeWithContentDescription("Assistant").performClick()
            waitUntil(timeoutMillis = 5_000) { showing("Assistant is turned off") }
            assertTrue(showing("Turn on Assistant"))
        }
    }

    @Test
    fun `Orrery enabled but missing on ship prompts installation from Apps settings`() {
        val ui = InMemoryUiSettings(initialRailVisibility = mapOf(RailItem.Actions to true))
        app(
            ui = ui,
            ai = orreryOn,
            setup = {
                answerApi = { _, path, _ ->
                    // Returning null causes FakeShip to answer 404 -> OrreryAvailability.MISSING.
                    if (path.startsWith("/apps/orrery")) null else null
                }
            },
        ) {
            onNodeWithContentDescription("Orrery").performClick()
            waitUntil(timeoutMillis = 10_000) { showing("Orrery isn't installed on your node") }
            onNodeWithText("Install Orrery").performClick()
            waitUntil(timeoutMillis = 5_000) { showing("Apps") }
        }
    }

    @Test
    fun `toggling sidebar items in Settings updates the rail and keeps enabled Assistant visible without AI setup`() {
        val ai = FakeAiSettings()
        val uiFile = File(createTempDirectory(prefix = "talon-ui-rail-").toFile(), "ui.json")
        try {
            app(
                ai = ai,
                createUiSettings = { db, scope ->
                    DesktopUiSettings(file = uiFile, db = db, scope = scope)
                },
                createSettingsSync = { db ->
                    io.nisfeb.talon.urbit.SettingsSyncImpl(db = db, aiSettings = ai)
                },
            ) {
                fun ComposeUiTest.toggleSidebarRow(label: String) {
                    onNode(androidx.compose.ui.test.hasScrollToNodeAction())
                        .performScrollToNode(androidx.compose.ui.test.hasText(label))
                    val y = onAllNodesWithText(label)[0].fetchSemanticsNode().boundsInRoot.center.y
                    val switches = onAllNodes(androidx.compose.ui.test.isToggleable())
                    val idx = switches.fetchSemanticsNodes().indices.minBy {
                        kotlin.math.abs(switches[it].fetchSemanticsNode().boundsInRoot.center.y - y)
                    }
                    switches[idx].performClick()
                }

                // Open Settings -> General -> Sidebar.
                onNodeWithContentDescription("Settings").performClick()
                waitUntil(timeoutMillis = 5_000) { showing("General") }
                onNodeWithText("General").performClick()
                waitUntil(timeoutMillis = 5_000) { showing("Edit menu") }
                onNodeWithText("Edit menu").performClick()
                waitUntil(timeoutMillis = 5_000) { showing("Chats") }

                // Hide default-on Calendar, and toggle default-off Assistant on, off, then back on.
                toggleSidebarRow("Calendar")
                toggleSidebarRow("Assistant")
                waitForIdle()
                toggleSidebarRow("Assistant")
                waitForIdle()
                toggleSidebarRow("Assistant")

                // Return to the main shell right away.
                onNodeWithContentDescription("Back").performClick()
                waitUntil(timeoutMillis = 5_000) { showing("General") }
                onNodeWithContentDescription("Chats").performClick()
                home()

                // Calendar is hidden from the rail and moved into More, while Assistant
                // stays visible on the rail even with no AI/Armillary configured.
                waitUntil(timeoutMillis = 5_000) { !present("Calendar") && present("Assistant") }
                onNodeWithContentDescription("Assistant").performClick()
                waitUntil(timeoutMillis = 5_000) { showing("Set up AI to use Assistant") }
            }
        } finally {
            uiFile.parentFile?.deleteRecursively()
        }
    }

    @Test
    fun `Invites real App provider wiring uses sms URI when signed out and persists Infinitum session cookie after in-app sign-in`() {
        val secretStore = io.nisfeb.talon.ai.InMemoryMcpSecretStore()
        io.nisfeb.talon.ai.McpSecretStores.install(secretStore)
        val openedUris = java.util.concurrent.CopyOnWriteArrayList<String>()
        val portalRequests = java.util.concurrent.CopyOnWriteArrayList<String>()
        var capturedSmsCookie: String? = null
        try {
            app(
                uriHandler = object : androidx.compose.ui.platform.UriHandler {
                    override fun openUri(uri: String) {
                        openedUris += uri
                    }
                },
                setup = {
                    externalHttp = { req ->
                        if (req.url.host == "portal.infinitum.systems") {
                            portalRequests += "${req.method.value} ${req.url.encodedPath}"
                            when (req.url.encodedPath) {
                                "/api/auth/request-link" -> respond(
                                    content = "",
                                    status = io.ktor.http.HttpStatusCode.SeeOther,
                                    headers = io.ktor.http.headersOf(
                                        io.ktor.http.HttpHeaders.Location,
                                        "https://portal.infinitum.systems/portal/login?sent=1",
                                    ),
                                )

                                "/auth/verify" -> respond(
                                    content = "",
                                    status = io.ktor.http.HttpStatusCode.SeeOther,
                                    headers = io.ktor.http.headersOf(
                                        io.ktor.http.HttpHeaders.Location to listOf("/portal"),
                                        io.ktor.http.HttpHeaders.SetCookie to listOf(
                                            "__Host-infinitum_portal=e2e-portal-cookie; Path=/; HttpOnly; SameSite=Lax; Max-Age=604800; Secure",
                                        ),
                                    ),
                                )

                                "/api/portal/sms-invites" -> {
                                    capturedSmsCookie = req.headers[io.ktor.http.HttpHeaders.Cookie]
                                    respond(
                                        content = """{"ok":true,"invite":{"id":"inv_e2e","phoneMasked":"+1••••••5678","billingMode":"self_pay","status":"SENT"}}""",
                                        status = io.ktor.http.HttpStatusCode.Created,
                                        headers = io.ktor.http.headersOf(
                                            io.ktor.http.HttpHeaders.ContentType,
                                            io.ktor.http.ContentType.Application.Json.toString(),
                                        ),
                                    )
                                }

                                else -> respond("", io.ktor.http.HttpStatusCode.NotFound)
                            }
                        } else {
                            null
                        }
                    }
                },
            ) {
                onNodeWithContentDescription("Invites").performClick()
                waitUntil(timeoutMillis = 5_000) { showing("Invite someone") }

                // 1. Signed out: phone invite opens sms: URI directly and does NOT hit portal.infinitum.systems.
                onNodeWithText("Email, phone or ~address").performTextInput("+1 555-111-2222")
                waitForIdle()
                assertTrue(!showing("via Infinitum SMS"), "must not claim Infinitum SMS before signing in")
                onNodeWithText("Send invite").performClick()
                waitForIdle()
                assertEquals(1, openedUris.size)
                assertTrue(openedUris.single().startsWith("sms:+15551112222?body="), openedUris.single())
                assertTrue(portalRequests.isEmpty(), "signed-out SMS invite must not hit Infinitum API: $portalRequests")

                // 2. Sign in to Infinitum in-app via the real provider wiring.
                onNodeWithText("Infinitum SMS").performClick()
                waitUntil(timeoutMillis = 5_000) { showing("Infinitum email") }
                onNodeWithText("Infinitum email").performTextInput("owner@example.com")
                onNodeWithText("Send sign-in link").performClick()
                waitUntil(timeoutMillis = 5_000) { showing("Sign-in link sent") }

                onNodeWithText("Sign-in link or token").performTextInput(
                    "https://portal.infinitum.systems/auth/verify?token=magic-e2e-tok",
                )
                onNodeWithText("Sign in").performClick()
                waitUntil(timeoutMillis = 5_000) { showing("Infinitum SMS connected") }
                assertEquals(
                    "e2e-portal-cookie",
                    secretStore.get(SecureInfinitumPortalSessionStore.secretKeyFor("~zod")).bearerToken,
                )
                assertEquals(
                    "",
                    secretStore.get(SecureInfinitumPortalSessionStore.secretKeyFor("~bus")).bearerToken,
                    "Infinitum portal cookie must stay scoped to ~zod",
                )

                // 3. Signed in: phone invite hits POST /api/portal/sms-invites with the stored cookie.
                onNodeWithText("Email, phone or ~address").performTextInput("+1 555-234-5678")
                waitForIdle()
                assertTrue(showing("via Infinitum SMS"))
                onNodeWithText("Send invite").performClick()
                waitUntil(timeoutMillis = 5_000) { showing("SMS invite sent to +1••••••5678") }
                assertEquals("__Host-infinitum_portal=e2e-portal-cookie", capturedSmsCookie)
            }
        } finally {
            io.nisfeb.talon.ai.McpSecretStores.reset()
        }
    }

    // A user's report (2026-12-29): a group they had left came back to
    // Unread on every open. Opening the app is enough to end it.
    @Test
    fun `opening the app reads an orphaned channel on the ship for good`() {
        var kept: AppDatabase? = null
        app(
            seed = { unreads().upsert(io.nisfeb.talon.data.UnreadEntity("chat/~old/ui-chat", count = 99, notifyCount = 1, recencyMs = 100)) },
            onDb = { kept = it },
            setup = {
                scries["groups/v3/groups"] = """{"~bus/garden":{"meta":{"title":"The Garden"},"channels":{"chat/~bus/general":{"meta":{"title":"general"}}}}}"""
                scries["activity/v6/activity/full"] = """{"channel/chat/~old/ui-chat":{"count":99,"notify-count":1,"recency":100,"notify":true,"unread":null}}"""
                scries["activity/v4/activity/unreads"] = """[{"source":{"channel":{"nest":"chat/~old/ui-chat","group":"~old/crew"}},"activity":{"count":99}}]"""
            },
        ) { ship ->
            waitUntil(timeoutMillis = 15_000) {
                ship.pokesTo("activity").any { it.json.toString() == """{"read":{"source":{"channel":{"nest":"chat/~old/ui-chat","group":"~old/crew"}},"action":{"all":{"time":null,"deep":true}}}}""" }
            }
            waitUntil(timeoutMillis = 5_000) { kotlinx.coroutines.runBlocking { kept!!.unreads().getOne("chat/~old/ui-chat") == null } }
        }
    }
}
