package io.nisfeb.talon.ui

import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.nisfeb.talon.data.AppDatabase
import io.nisfeb.talon.data.BookmarkEntity
import io.nisfeb.talon.data.BookmarkFolderEntity
import io.nisfeb.talon.data.MessageEntity
import io.nisfeb.talon.ui.screens.BookmarksScreen
import io.nisfeb.talon.ui.theme.TalonTheme
import io.nisfeb.talon.urbit.FakeAiSettings
import io.nisfeb.talon.urbit.FakeShip
import io.nisfeb.talon.urbit.SettingsSyncImpl
import io.nisfeb.talon.urbit.TlonChatRepo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Bookmarks: what was kept and where it opens, folders made and chosen
 * to narrow the list, a bookmark filed into one, and folders renamed and
 * deleted, each kept here and sent to %settings.
 */
@OptIn(ExperimentalTestApi::class)
class BookmarksScreenTest {
    private val did = mutableListOf<String>()

    private fun bookmarks(blocked: Set<String> = emptySet(), block: ComposeUiTest.(FakeShip, AppDatabase) -> Unit) {
        val tmp = createTempDirectory(prefix = "talon-marks-").toFile()
        val db = Room.databaseBuilder<AppDatabase>(File(tmp, "t.db").absolutePath)
            .setDriver(BundledSQLiteDriver()).fallbackToDestructiveMigration(dropAllTables = true).build()
        val ship = FakeShip("~zod")
        val sync = SettingsSyncImpl(db = db, aiSettings = FakeAiSettings()).apply { attach(ship.channel) }
        val repo = TlonChatRepo(db, settingsSync = sync).apply { attachForTest(ship.channel, "~zod") }
        runBlocking {
            db.messages().upsertAll(listOf(
                MessageEntity("~bus", "~bus/1", "~bus", 10, """[{"inline":["the recipe for soup"]}]""", "/chat"),
                MessageEntity("chat/~bus/general", "2", "~nec", 20, """[{"inline":["meeting notes"]}]""", "/chat"),
            ))
            db.bookmarks().upsert(BookmarkEntity("~bus", "~bus/1", 100))
            db.bookmarks().upsert(BookmarkEntity("chat/~bus/general", "2", 200))
            db.bookmarkFolders().upsert(BookmarkFolderEntity(id = 1, name = "Kitchen"))
            db.bookmarkFolders().addMember(1, "~bus", "~bus/1")
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        ship.channel.events().launchIn(scope)
        try {
            runComposeUiTest {
                setContent {
                    TalonTheme(darkTheme = false) {
                        androidx.compose.runtime.CompositionLocalProvider(
                            LocalShipBlocking provides ShipBlocking(kotlinx.coroutines.flow.MutableStateFlow<Set<String>?>(blocked)) { _, _ -> },
                        ) {
                            BookmarksScreen(db = db, repo = repo, onOpenConversation = { whom, id -> did += "open $whom $id" }, onBack = {})
                        }
                    }
                }
                waitUntil(timeoutMillis = 5_000) { shows("meeting notes") }
                block(ship, db)
            }
        } finally {
            scope.cancel()
            io.nisfeb.talon.urbit.closeAfter(db, repo)
            tmp.deleteRecursively()
        }
    }

    private fun ComposeUiTest.shows(text: String) = onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.settled(what: () -> Boolean) = waitUntil(timeoutMillis = 5_000, condition = what)

    private fun sent(ship: FakeShip) = ship.pokesTo("settings").map { it.json.toString() }

    @Test
    fun `what was kept is listed newest first, and opens where it was said`() = bookmarks { _, _ ->
        val notes = onNodeWithText("meeting notes").fetchSemanticsNode().boundsInRoot.top
        val soup = onNodeWithText("the recipe for soup").fetchSemanticsNode().boundsInRoot.top
        assertTrue(notes < soup, "newest bookmark first")
        onNodeWithText("the recipe for soup").performClick()
        assertEquals(listOf("open ~bus ~bus/1"), did)
    }

    @Test
    fun `a folder narrows the list to what is in it`() = bookmarks { _, _ ->
        onNodeWithText("Kitchen").performClick()
        settled { !shows("meeting notes") }
        assertTrue(shows("the recipe for soup"))
        onNodeWithText("All").performClick()
        settled { shows("meeting notes") }
    }

    // It said "a bookmark below" over an empty list: the way in is All.
    @Test
    fun `an empty folder says to file a bookmark from All`() = bookmarks { _, db ->
        runBlocking { db.bookmarkFolders().upsert(BookmarkFolderEntity(id = 2, name = "Garden")) }
        settled { shows("Garden") }
        onNodeWithText("Garden").performClick()
        settled { shows("No bookmarks in this folder yet.") }
        assertTrue(shows("Open All and ${io.nisfeb.talon.ui.holdWord.lowercase()} a bookmark to add it here."))
    }

    @Test
    fun `a new folder is kept here and sent`() = bookmarks { ship, db ->
        onNodeWithText("+ New").performClick()
        // The dialog's field, once it is there: CI typed before it was.
        waitUntil(timeoutMillis = 20_000) { onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
        onNode(hasSetTextAction()).performTextInput("Work")
        onNodeWithText("Save").performClick()
        settled { runBlocking { db.bookmarkFolders().streamFolders().first().any { it.name == "Work" } } }
        settled { sent(ship).any { "bookmark-folders" in it && "Work" in it } }
    }

    @Test
    fun `a bookmark is filed into a folder from its long press`() = bookmarks { ship, db ->
        onNodeWithText("meeting notes").performTouchInput { longClick() }
        onNodeWithText("Add to folder…").performClick()
        settled { shows("Add to folder") }
        onAllNodesWithText("Kitchen").let { it[it.fetchSemanticsNodes().size - 1] }.performClick()
        settled {
            runBlocking { db.bookmarkFolders().streamMembers().first() }.any { it.folderId == 1L && it.postId == "2" }
        }
        settled { sent(ship).any { "bookmark-folder-members" in it && "chat/~bus/general" in it } }
    }

    @Test
    fun `a folder's menu opens with a right-click too, and a tap still chooses it`() = bookmarks { _, _ ->
        onNodeWithText("Kitchen").performMouseInput { rightClick() }
        settled { shows("Rename") }
    }

    @Test
    fun `a folder is renamed and deleted from its long press, and the bookmarks stay`() = bookmarks { ship, db ->
        onNodeWithText("Kitchen").performTouchInput { longClick() } // as on a phone
        onNodeWithText("Rename").performClick()
        onNode(hasSetTextAction()).performTextReplacement("Kitchen things")
        onNodeWithText("Save").performClick()
        settled { shows("Kitchen things") }
        onNodeWithText("Kitchen things").performTouchInput { longClick() }
        onNodeWithText("Delete folder").performClick()
        settled { shows("The bookmarks themselves stay.") }
        onNodeWithText("Delete").performClick()
        settled { runBlocking { db.bookmarkFolders().streamFolders().first() }.isEmpty() }
        assertEquals(2, runBlocking { db.bookmarks().all() }.size)
        // The ship is told after the rows go: a beat later, not at once.
        settled { sent(ship).any { "del-entry" in it && "bookmark-folders" in it } }
    }

    // The bookmark's avatar was always the monogram tint of the chat's name.
    @Test
    fun `a bookmark's avatar takes the colour of the chat it is from`() = bookmarks { _, db ->
        runBlocking {
            db.contacts().upsert(io.nisfeb.talon.data.ContactEntity("~bus", "Bussy", null, null, color = "#E63946"))
            db.groups().upsertGroups(listOf(
                io.nisfeb.talon.data.GroupEntity("~bus/crew", "Zebra Crew", "#264653"),
            ))
            db.groups().upsertChannelGroups(listOf(
                io.nisfeb.talon.data.ChannelGroupEntity("chat/~bus/general", "~bus/crew"),
            ))
        }
        settled { shows("Bussy") }
        assertEquals(hexColor("#E63946"), avatarTint("BU"), "a DM takes the contact's colour")
        assertEquals(hexColor("#264653"), avatarTint("ZC"), "a channel takes its group's colour")
    }

    @Test
    fun `a masked bookmark keeps the neutral tint and not the author's colour`() = bookmarks(blocked = setOf("~bus")) { _, db ->
        runBlocking {
            db.contacts().upsert(io.nisfeb.talon.data.ContactEntity("~bus", "Bussy", null, null, color = "#E63946"))
        }
        settled { shows("Bussy") }
        assertEquals(colorForLabel("?"), avatarTint("?"), "the author's colour would unmask them")
    }
}
