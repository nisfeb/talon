package io.nisfeb.talon.ui

import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.nisfeb.talon.data.AppDatabase
import io.nisfeb.talon.ui.screens.SidebarSettingsScreen
import io.nisfeb.talon.ui.theme.TalonTheme
import io.nisfeb.talon.urbit.FakeAiSettings
import io.nisfeb.talon.urbit.FakeShip
import io.nisfeb.talon.urbit.SettingsSyncImpl
import io.nisfeb.talon.urbit.TlonChatRepo
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * What the sidebar holds: default-on items start on, default-off items start
 * off, toggling persists locally and mirrors to the ship, Chats never hides,
 * and Assistant/Orrery stay toggleable (opening them when unconfigured prompts
 * the user to set them up). Reordering is not covered: the reorder library's
 * handle does not answer the harness's injected drags.
 */
@OptIn(ExperimentalTestApi::class)
class SidebarSettingsScreenTest {
    private var ui = InMemoryUiSettings()
    private val ship = FakeShip("~zod")

    /** The screen with the bar and More the shells give it. */
    @androidx.compose.runtime.Composable
    private fun Screen(repo: TlonChatRepo, onBack: () -> Unit) {
        val order by ui.railItemOrder.collectAsState()
        val shown by ui.railVisibility.collectAsState()
        val tabs by ui.barTabs.collectAsState()
        SidebarSettingsScreen(
            repo = repo, uiSettings = ui,
            bar = barItems(order, shown, tabs = tabs), more = moreItems(order, shown, tabs = tabs), onBack = onBack,
        )
    }

    private fun sidebar(
        synced: Boolean = true,
        block: ComposeUiTest.(AppDatabase) -> Unit,
    ) {
        val tmp = createTempDirectory(prefix = "talon-sidebar-").toFile()
        val db = Room.databaseBuilder<AppDatabase>(File(tmp, "t.db").absolutePath)
            .setDriver(BundledSQLiteDriver()).fallbackToDestructiveMigration(dropAllTables = true).build()
        val sync = if (synced) SettingsSyncImpl(db = db, aiSettings = FakeAiSettings()).apply { attach(ship.channel) } else null
        val repo = TlonChatRepo(db, settingsSync = sync).apply { attachForTest(ship.channel, "~zod") }
        val events = ship.channel.events().launchIn(repo.pushScope)
        try {
            runComposeUiTest {
                setContent {
                    TalonTheme(darkTheme = false) {
                        Screen(repo) {}
                    }
                }
                waitUntil(timeoutMillis = 5_000) { shows("Chats") }
                block(db)
            }
        } finally {
            events.cancel()
            io.nisfeb.talon.urbit.closeAfter(db, repo)
            tmp.deleteRecursively()
        }
    }

    private fun ComposeUiTest.shows(text: String) = onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.scrollTo(label: String) {
        onNode(hasScrollAction()).performScrollToNode(hasText(label))
    }

    /** The switch on [label]'s row: the one level with it. */
    private fun ComposeUiTest.switchNodeOf(label: String) = run {
        scrollTo(label)
        val y = onAllNodesWithText(label)[0].fetchSemanticsNode().boundsInRoot.center.y
        val switches = onAllNodes(isToggleable())
        val idx = switches.fetchSemanticsNodes().indices.minBy {
            kotlin.math.abs(switches[it].fetchSemanticsNode().boundsInRoot.center.y - y)
        }
        switches[idx]
    }

    private fun ComposeUiTest.switchOf(label: String) {
        switchNodeOf(label).performClick()
    }

    @Test
    fun `default sidebar switches match minimal new-user defaults`() = sidebar {
        assertTrue(shows("Always in the menu") && shows("On"))
        for (label in listOf("Calendar", "Invites")) {
            assertEquals(
                ToggleableState.On,
                switchNodeOf(label).fetchSemanticsNode().config[SemanticsProperties.ToggleableState],
                "$label should start On",
            )
        }
        for (label in listOf("Home", "Mail", "Tasks", "Statuses", "Bookmarks", "Activity", "Assistant", "Moderation", "Orrery")) {
            assertEquals(
                ToggleableState.Off,
                switchNodeOf(label).fetchSemanticsNode().config[SemanticsProperties.ToggleableState],
                "$label should start Off",
            )
        }
    }

    // The sidebar and the phone's More both keep these: there is nothing to switch.
    @Test
    fun `it is Edit menu everywhere, says what a phone's bar holds, and keeps Chats, My profile and Settings on`() = sidebar {
        assertTrue(shows("Edit menu"))
        assertTrue(onAllNodesWithText("up to four marked Tab", substring = true).fetchSemanticsNodes().isNotEmpty(), "the bar's four are explained")
        for (label in listOf("Chats", "My profile", "Settings")) {
            scrollTo(label)
            val y = onAllNodesWithText(label)[0].fetchSemanticsNode().boundsInRoot
            assertTrue(
                onAllNodes(isToggleable()).fetchSemanticsNodes().none { it.boundsInRoot.center.y in y.top..y.bottom + y.height },
                "$label has no switch",
            )
        }
    }

    @Test
    fun `Chats is always there, enabling a default-off item and hiding a default-on item both persist and poke the ship`() = sidebar { db ->
        assertTrue(shows("Always in the menu") && shows("On"))
        switchOf("Mail")
        waitUntil(timeoutMillis = 5_000) {
            runBlocking { db.railItemPrefs().streamAll().first() }.any { it.itemName == "Mail" && it.visible }
        }
        switchOf("Calendar")
        waitUntil(timeoutMillis = 5_000) {
            runBlocking { db.railItemPrefs().streamAll().first() }.any { it.itemName == "Calendar" && !it.visible }
        }
        waitUntil(timeoutMillis = 5_000) { ship.pokesTo("settings").size >= 2 }
        val pokes = ship.pokesTo("settings").map { it.json.toString() }
        assertTrue(pokes.any { "rail-items" in it && "Mail" in it }, pokes.toString())
        assertTrue(pokes.any { "rail-items" in it && "Calendar" in it }, pokes.toString())
    }

    @Test
    fun `with no settings sync, a change says it was not saved`() = sidebar(synced = false) {
        switchOf("Mail")
        waitUntil(timeoutMillis = 5_000) { shows("Couldn't save — settings sync unavailable.") }
    }

    @Test
    fun `Assistant and Orrery have interactive switches and can be toggled on`() = sidebar { db ->
        val assistantSwitch = switchNodeOf("Assistant").fetchSemanticsNode()
        assertEquals(ToggleableState.Off, assistantSwitch.config[SemanticsProperties.ToggleableState])
        assertTrue(SemanticsProperties.Disabled !in assistantSwitch.config)

        val orrerySwitch = switchNodeOf("Orrery").fetchSemanticsNode()
        assertEquals(ToggleableState.Off, orrerySwitch.config[SemanticsProperties.ToggleableState])
        assertTrue(SemanticsProperties.Disabled !in orrerySwitch.config)

        switchOf("Assistant")
        waitUntil(timeoutMillis = 5_000) {
            runBlocking { db.railItemPrefs().streamAll().first() }.any { it.itemName == "Assistant" && it.visible }
        }
    }

    @Test
    fun `leaving the screen right after toggling still persists and pokes the ship`() {
        val tmp = createTempDirectory(prefix = "talon-sidebar-leave-").toFile()
        val db = Room.databaseBuilder<AppDatabase>(File(tmp, "t.db").absolutePath)
            .setDriver(BundledSQLiteDriver()).fallbackToDestructiveMigration(dropAllTables = true).build()
        val sync = SettingsSyncImpl(db = db, aiSettings = FakeAiSettings()).apply { attach(ship.channel) }
        val repo = TlonChatRepo(db, settingsSync = sync).apply { attachForTest(ship.channel, "~zod") }
        val events = ship.channel.events().launchIn(repo.pushScope)
        var open by mutableStateOf(true)
        try {
            runComposeUiTest {
                setContent {
                    TalonTheme(darkTheme = false) {
                        if (open) {
                            Screen(repo) { open = false }
                        }
                    }
                }
                waitUntil(timeoutMillis = 5_000) { shows("Chats") }
                // Toggle several rows rapidly and immediately unmount the screen.
                switchOf("Mail")
                switchOf("Calendar")
                open = false
                waitForIdle()
                val deadline = System.currentTimeMillis() + 5_000L
                while (System.currentTimeMillis() < deadline) {
                    val hidden = runBlocking { db.railItemPrefs().streamAll().first() }.map { it.itemName }.toSet()
                    val pokes = ship.pokesTo("settings").map { it.json.toString() }
                    if ("Mail" in hidden && "Calendar" in hidden &&
                        pokes.any { "rail-items" in it && "Mail" in it } &&
                        pokes.any { "rail-items" in it && "Calendar" in it }
                    ) break
                    Thread.sleep(25)
                }
                val hidden = runBlocking { db.railItemPrefs().streamAll().first() }.map { it.itemName }.toSet()
                val pokes = ship.pokesTo("settings").map { it.json.toString() }
                assertTrue("Mail" in hidden && "Calendar" in hidden, "expected both hidden in DB: $hidden")
                assertTrue(pokes.any { "rail-items" in it && "Mail" in it }, "expected Mail poke: $pokes")
                assertTrue(pokes.any { "rail-items" in it && "Calendar" in it }, "expected Calendar poke: $pokes")
            }
        } finally {
            events.cancel()
            io.nisfeb.talon.urbit.closeAfter(db, repo)
            tmp.deleteRecursively()
        }
    }

    private fun ComposeUiTest.tabOf(label: String) = run {
        scrollTo(label)
        onNodeWithContentDescription("$label: bottom tab")
    }

    private fun ComposeUiTest.offersTab(label: String): Boolean {
        scrollTo(label)
        return onAllNodesWithContentDescription("$label: bottom tab").fetchSemanticsNodes().isNotEmpty()
    }

    @Test
    fun `each item that is on says whether it is a bottom tab, and one that is off or fixed does not`() = sidebar {
        for (label in listOf("Chats", "Calendar", "Invites")) tabOf(label).assertIsSelected()
        for (label in listOf("Home", "Moderation", "My profile", "Settings")) assertTrue(!offersTab(label), label)
    }

    @Test
    fun `a tab taken off the bar goes to More and stays there until it is put back`() = sidebar {
        tabOf("Calendar").performClick()
        tabOf("Calendar").assertIsNotSelected()
        assertEquals(setOf(RailItem.Chats, RailItem.Invites), ui.barTabs.value)
        tabOf("Calendar").performClick()
        tabOf("Calendar").assertIsSelected()
    }

    @Test
    fun `a fifth tab is refused with why, until one comes off`() {
        ui = InMemoryUiSettings(initialRailVisibility = RailItem.entries.associateWith { true })
        sidebar {
            val full = "The bottom bar is full. Take a tab off it first."
            tabOf("Tasks").performClick()
            tabOf("Tasks").assertIsNotSelected()
            assertTrue(shows(full))
            assertEquals(null, ui.barTabs.value, "refused is not a choice")
            tabOf("Mail").performClick()
            waitForIdle()
            assertTrue(!shows(full))
            tabOf("Tasks").performClick()
            tabOf("Tasks").assertIsSelected()
            assertEquals(setOf(RailItem.Home, RailItem.Chats, RailItem.Calendar, RailItem.Tasks), ui.barTabs.value)
        }
    }

    // The choice was made again from what the bar showed, so a tab that was
    // hidden, or whose app the node lacked just then, was dropped from it.
    @Test
    fun `a chosen tab that is not showing is still chosen after another changes`() = sidebar {
        ui.setBarTabs(setOf(RailItem.Chats, RailItem.Calendar, RailItem.Mail))
        waitForIdle()
        assertTrue(!offersTab("Mail"), "Mail is off")
        tabOf("Calendar").performClick()
        assertEquals(setOf(RailItem.Chats, RailItem.Mail), ui.barTabs.value)
        tabOf("Calendar").performClick()
        assertEquals(setOf(RailItem.Chats, RailItem.Mail, RailItem.Calendar), ui.barTabs.value)
    }

    @Test
    fun `a full bar is not said once it has room`() {
        ui = InMemoryUiSettings(initialRailVisibility = RailItem.entries.associateWith { true })
        sidebar {
            val full = "The bottom bar is full. Take a tab off it first."
            tabOf("Tasks").performClick()
            assertTrue(shows(full))
            ui.setBarTabs(setOf(RailItem.Home, RailItem.Chats))
            waitForIdle()
            assertTrue(!shows(full))
        }
    }
}
