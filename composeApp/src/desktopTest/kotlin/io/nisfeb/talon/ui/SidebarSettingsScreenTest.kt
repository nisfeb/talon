package io.nisfeb.talon.ui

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
 * off, toggling persists locally and mirrors to the ship, and Chats never hides.
 * Reordering is not covered: the reorder library's handle does not answer the
 * harness's injected drags.
 */
@OptIn(ExperimentalTestApi::class)
class SidebarSettingsScreenTest {
    private val ui = InMemoryUiSettings()
    private val ship = FakeShip("~zod")

    private fun sidebar(synced: Boolean = true, block: ComposeUiTest.(AppDatabase) -> Unit) {
        val tmp = createTempDirectory(prefix = "talon-sidebar-").toFile()
        val db = Room.databaseBuilder<AppDatabase>(File(tmp, "t.db").absolutePath)
            .setDriver(BundledSQLiteDriver()).fallbackToDestructiveMigration(dropAllTables = true).build()
        val sync = if (synced) SettingsSyncImpl(db = db, aiSettings = FakeAiSettings()).apply { attach(ship.channel) } else null
        val repo = TlonChatRepo(db, settingsSync = sync).apply { attachForTest(ship.channel, "~zod") }
        val events = ship.channel.events().launchIn(repo.pushScope)
        try {
            runComposeUiTest {
                setContent { TalonTheme(darkTheme = false) { SidebarSettingsScreen(repo = repo, uiSettings = ui, onBack = {}) } }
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
        assertTrue(shows("Always on the sidebar") && shows("On"))
        for (label in listOf("Calendar", "My profile", "Invites", "Settings")) {
            assertEquals(
                ToggleableState.On,
                switchNodeOf(label).fetchSemanticsNode().config[SemanticsProperties.ToggleableState],
                "$label should start On",
            )
        }
        for (label in listOf("Home", "Mail", "Tasks", "Statuses", "Bookmarks", "Activity", "Group Moderation", "Orrery")) {
            assertEquals(
                ToggleableState.Off,
                switchNodeOf(label).fetchSemanticsNode().config[SemanticsProperties.ToggleableState],
                "$label should start Off",
            )
        }
    }

    @Test
    fun `Chats is always there, enabling a default-off item and hiding a default-on item both persist and poke the ship`() = sidebar { db ->
        assertTrue(shows("Always on the sidebar") && shows("On"))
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
}
