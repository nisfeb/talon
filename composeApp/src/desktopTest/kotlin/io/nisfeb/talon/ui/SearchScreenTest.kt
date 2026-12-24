package io.nisfeb.talon.ui

import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.assertTextContains
import androidx.compose.runtime.mutableStateOf
import io.nisfeb.talon.ui.screens.SearchDraft
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.nisfeb.talon.ai.IndexProgress
import io.nisfeb.talon.ai.SearchEmbedderClient
import io.nisfeb.talon.data.AppDatabase
import io.nisfeb.talon.data.ContactEntity
import io.nisfeb.talon.data.GroupEntity
import io.nisfeb.talon.data.UnreadEntity
import io.nisfeb.talon.data.MessageEntity
import io.nisfeb.talon.data.MessageMediaEntity
import io.nisfeb.talon.ui.screens.SearchScreen
import io.nisfeb.talon.ui.theme.TalonTheme
import io.nisfeb.talon.urbit.FakeAiSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Search over what is kept here: groups, people and messages for a word,
 * the from:/since:/has: operators, and search by meaning when an
 * embedder is there.
 */
@OptIn(ExperimentalTestApi::class)
class SearchScreenTest {
    private val db: AppDatabase = createTempDirectory(prefix = "talon-search-").toFile().let { dir ->
        Room.databaseBuilder<AppDatabase>(File(dir, "t.db").absolutePath)
            .setDriver(BundledSQLiteDriver()).fallbackToDestructiveMigration(dropAllTables = true).build()
    }
    private val now = System.currentTimeMillis()
    private val day = 24 * 60 * 60 * 1000L

    private fun msg(whom: String, id: String, author: String, ago: Long, text: String, deleted: Boolean = false) =
        MessageEntity(whom, id, author, now - ago, """[{"inline":["$text"]}]""", "/chat", isDeleted = deleted)

    private val noon = msg("~bus", "1", "~bus", 60 * 60 * 1000L, "lunch at noon")
    private val plans = msg("chat/~bus/general", "2", "~nec", 30 * day, "lunch plans tomorrow")
    private val dinner = msg("~bus", "3", "~zod", 2 * day, "dinner later")

    init {
        runBlocking {
            db.messages().upsertAll(listOf(noon, plans, dinner, msg("~bus", "4", "~bus", day, "lunch deleted", deleted = true)))
            db.messageMedia().insertAll(listOf(MessageMediaEntity("chat/~bus/general", "2", "https://x.test/a.png", "Photo", null, plans.sentMs, "~nec")))
            db.contacts().upsert(ContactEntity("~bus", "Bus", null, null))
            db.contacts().upsert(ContactEntity("~nec", "Lunch Club", null, null))
            db.contacts().upsert(ContactEntity("~zod", "Zed Myself", null, null))
            db.groups().upsertGroups(listOf(GroupEntity("~bus/crew", "Lunch Crew", null)))
        }
    }

    @AfterTest
    fun close() { SearchDraft.query = ""; SearchDraft.fromBar = false; io.nisfeb.talon.urbit.closeAfter(db) }

    private val ui = InMemoryUiSettings()
    private val opened = mutableListOf<String>()

    private class Embedder(@Volatile var meaning: List<MessageEntity>, private val highlights: List<MessageEntity>) : SearchEmbedderClient {
        override val progress = MutableStateFlow(IndexProgress(indexed = 3, total = 3))
        @Volatile var starts = 0
        @Volatile var asked = 0
        override suspend fun start() { starts++ }
        override suspend fun semanticSearch(query: String) = meaning.also { asked++ }
        override suspend fun keywordSearch(terms: List<String>) = emptyList<MessageEntity>()
        override suspend fun embed(text: String): FloatArray? = null
        override suspend fun computeHighlights() = highlights
    }

    /** Whether Search is on screen. Opening a message or a person takes
     *  it off, as Android's chat does when it covers Search. */
    private val shown = mutableStateOf(true)

    private fun search(embedder: SearchEmbedderClient? = null, fromBar: String? = null, own: String = "~zod", blocked: Set<String> = emptySet(), block: ComposeUiTest.() -> Unit) = runComposeUiTest {
        SearchDraft.query = ""
        SearchDraft.fromBar = false
        // The list's search bar hands over its first letters this way.
        fromBar?.let { SearchDraft.query = it; SearchDraft.fromBar = true }
        // A pass is run at most every ten minutes, process-wide: each test is a fresh start.
        io.nisfeb.talon.ui.screens.lastSearchPassMs = Long.MIN_VALUE / 2
        setContent {
            val blocking = ShipBlocking(MutableStateFlow(blocked)) { _, _ -> }
            TalonTheme(darkTheme = false) {
                if (shown.value) androidx.compose.runtime.CompositionLocalProvider(LocalShipBlocking provides blocking) { SearchScreen(
                    db = db, aiSettings = FakeAiSettings(), uiSettings = ui,
                    onOpenConversation = { opened += "dm $it" },
                    onOpenMessage = { whom, id, parent -> opened += "msg $whom $id $parent"; shown.value = false },
                    onOpenGroup = { opened += "group $it" },
                    onBack = { opened += "back" },
                    embedder = embedder,
                    ourPatp = own,
                ) }
            }
        }
        block()
    }

    private fun ComposeUiTest.shows(text: String) = onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.type(query: String, until: String) {
        onNode(hasSetTextAction()).performTextClearance()
        onNode(hasSetTextAction()).performTextInput(query)
        waitUntil(timeoutMillis = 5_000) { shows(until) }
    }

    private fun ComposeUiTest.top(text: String) = onNodeWithText(text, substring = true).fetchSemanticsNode().boundsInRoot.top

    @Test
    fun `a word finds groups, people and messages, newest first, and not deleted ones`() = search {
        type("lunch", "lunch at noon")
        // Groups, people and messages are three queries that land in any
        // order; the first message alone is not all of them. A person's
        // "start a DM" comes after their row: waited for too, or it failed
        // on a slow machine.
        waitUntil(timeoutMillis = 5_000) {
            shows("Lunch Crew") && shows("Lunch Club") && shows("lunch plans tomorrow") && shows("to start a DM")
        }
        assertTrue(shows("GROUPS") && shows("Lunch Crew"))
        assertTrue(shows("PEOPLE") && shows("Lunch Club") && shows("Click to start a DM"), "a contact never written to says how to start")
        assertTrue(shows("lunch plans tomorrow"))
        assertTrue(top("lunch at noon") < top("lunch plans tomorrow"), "newest first")
        assertTrue(!shows("lunch deleted") && !shows("dinner later"))
    }

    @Test
    fun `each result opens what it is`() = search {
        type("lunch", "lunch at noon")
        // The group and the person land on their own: clicked before they
        // were there, the test failed on a slow machine.
        // The person's own row: "Lunch Club" is in a message's byline too.
        waitUntil(timeoutMillis = 5_000) { shows("Lunch Crew") && shows("to start a DM") }
        // Each one opened keeps the search it came from.
        onNodeWithText("Lunch Crew").performClick()
        assertEquals(listOf("lunch"), ui.recentSearches.value, "a group")
        ui.setRecentSearches(emptyList())
        onNodeWithText("Lunch Club").performClick()
        assertEquals(listOf("lunch"), ui.recentSearches.value, "a person")
        ui.setRecentSearches(emptyList())
        onNodeWithText("lunch at noon").performClick()
        assertEquals(listOf("lunch"), ui.recentSearches.value, "a message")
        assertEquals(listOf("group ~bus/crew", "dm ~nec", "msg ~bus 1 null"), opened)
    }

    @Test
    fun `back from a result comes back to the same search`() = search {
        type("lunch", "lunch plans tomorrow")
        onNodeWithText("lunch plans tomorrow").performClick()
        waitUntil(timeoutMillis = 5_000) { !shows("lunch at noon") }
        shown.value = true
        waitUntil(timeoutMillis = 5_000) { shows("lunch at noon") && shows("lunch plans tomorrow") }
        onNode(hasSetTextAction()).assertTextContains("lunch")
        assertEquals("", SearchDraft.query, "taken once: the next Search starts empty")
    }

    // Android keeps Search open under a result and brings its query back:
    // emptying that query is starting another, not leaving (review,
    // 2026-11-05). Emptying what the list's bar typed is leaving.
    @Test
    fun `a query brought back from a result is cleared to type another, and Search stays`() = search {
        type("lunch", "lunch plans tomorrow")
        onNodeWithText("lunch plans tomorrow").performClick()
        waitUntil(timeoutMillis = 5_000) { !shows("lunch at noon") }
        shown.value = true
        waitUntil(timeoutMillis = 5_000) { shows("lunch at noon") }
        onNode(hasSetTextAction()).performTextClearance()
        waitForIdle()
        assertTrue("back" !in opened, "still searching: $opened")
    }

    @Test
    fun `opened from the list's bar with a letter, the cursor follows it, and emptying it gives the list back`() = search(fromBar = "l") {
        onNode(hasSetTextAction()).performTextInput("unch")
        waitUntil(timeoutMillis = 5_000) { shows("lunch at noon") }
        onNode(hasSetTextAction()).assertTextContains("lunch")
        onNode(hasSetTextAction()).performTextClearance()
        waitUntil(timeoutMillis = 5_000) { "back" in opened }
    }

    @Test
    fun `search opened afresh starts empty`() = search {
        type("lunch", "lunch at noon")
        shown.value = false
        waitForIdle()
        shown.value = true
        waitUntil(timeoutMillis = 5_000) { shows("Search tips") }
        waitForIdle()
        assertTrue(!shows("lunch at noon"))
    }

    @Test
    fun `operators narrow the search and say what they did`() = search {
        type("lunch from:~nec", "from ~nec")
        // The old rows go before the narrowed ones come, so wait for both.
        waitUntil(timeoutMillis = 5_000) { !shows("lunch at noon") && shows("lunch plans tomorrow") }

        type("lunch has:image", "has image")
        waitUntil(timeoutMillis = 5_000) { !shows("lunch at noon") && shows("lunch plans tomorrow") }

        type("lunch since:1w", "since ")
        waitUntil(timeoutMillis = 5_000) { shows("lunch at noon") && !shows("lunch plans tomorrow") }
    }

    // The last five searches, kept on this device, so a long one with
    // operators is run again without typing it (sneagan, 2026-11-05).
    @Test
    fun `a search a result was opened from is kept, and runs again from the empty field`() = search {
        type("lunch from:~nec", "lunch plans tomorrow")
        waitUntil(timeoutMillis = 5_000) { !shows("lunch at noon") }
        onNodeWithText("lunch plans tomorrow").performClick()
        assertEquals(listOf("lunch from:~nec"), ui.recentSearches.value)
        shown.value = true
        waitUntil(timeoutMillis = 5_000) { shows("lunch plans tomorrow") }
        onNode(hasSetTextAction()).performTextClearance()
        waitUntil(timeoutMillis = 5_000) { shows("RECENT SEARCHES") }
        onNodeWithText("lunch from:~nec").performClick()
        onNode(hasSetTextAction()).assertTextContains("lunch from:~nec")
        waitUntil(timeoutMillis = 5_000) { shows("from ~nec") && shows("lunch plans tomorrow") }
        assertTrue(!shows("lunch at noon"), "run again whole, operators and all")
    }

    @Test
    fun `Enter keeps a search, newest first, and the cross takes one off`() = search {
        type("lunch", "lunch at noon")
        onNode(hasSetTextAction()).performKeyInput { pressKey(Key.Enter) }
        type("dinner", "dinner later")
        onNode(hasSetTextAction()).performKeyInput { pressKey(Key.Enter) }
        assertEquals(listOf("dinner", "lunch"), ui.recentSearches.value)
        onNode(hasSetTextAction()).performTextClearance()
        waitUntil(timeoutMillis = 5_000) { shows("RECENT SEARCHES") }
        assertTrue(top("dinner") < top("lunch"))
        onNodeWithContentDescription("Remove dinner from recent searches").performClick()
        waitUntil(timeoutMillis = 5_000) { !shows("dinner") }
        assertEquals(listOf("lunch"), ui.recentSearches.value)
        onNodeWithContentDescription("Remove lunch from recent searches").performClick()
        waitUntil(timeoutMillis = 5_000) { shows("Search finds groups, people and messages") }
    }

    @Test
    fun `typing alone keeps nothing`() = search {
        type("lunch", "lunch at noon")
        type("dinner", "dinner later")
        onNode(hasSetTextAction()).performTextClearance()
        waitUntil(timeoutMillis = 5_000) { shows("Search finds groups, people and messages") }
        assertEquals(emptyList(), ui.recentSearches.value)
    }

    @Test
    fun `one letter asks for one more, and nothing found says so`() = search {
        type("l", "One more letter to search messages.")
        assertTrue(!shows("Type at least two characters."))
        type("zzzz", "No matches.")
    }

    private fun chattedWith(vararg whoms: String) = runBlocking {
        for (w in whoms) db.unreads().upsert(UnreadEntity(w, count = 0, notifyCount = 0, recencyMs = now))
    }

    @Test
    fun `a blank search shows recent searches, then people, then highlights`() {
        ui.setRecentSearches(listOf("lunch"))
        chattedWith("~bus")
        search(Embedder(meaning = emptyList(), highlights = listOf(noon))) {
            waitUntil(timeoutMillis = 5_000) { shows("RECENT SEARCHES") && shows("PEOPLE") && shows("HIGHLIGHTS") }
            assertTrue(!shows("Type at least two characters."))
            assertTrue(top("RECENT SEARCHES") < top("PEOPLE") && top("PEOPLE") < top("HIGHLIGHTS"))
            assertTrue(!shows("Lunch Club"), "someone never chatted with is not offered")
        }
    }

    @Test
    fun `the owner is not offered as a person on the blank page`() {
        chattedWith("~bus", "~zod")
        search {
            waitUntil(timeoutMillis = 5_000) { shows("PEOPLE") && shows("Bus") }
            assertTrue(!shows("Zed Myself"), "the owner's own contact row is left out")
        }
    }

    @Test
    fun `a blocked person is not offered on the blank page`() {
        chattedWith("~bus", "~nec")
        search(blocked = setOf("~nec")) {
            waitUntil(timeoutMillis = 5_000) { shows("PEOPLE") && shows("Bus") }
            assertTrue(!shows("Lunch Club"), "they are masked everywhere else")
        }
    }

    @Test
    fun `with no recents, people show`() {
        chattedWith("~bus", "~nec")
        search {
            waitUntil(timeoutMillis = 5_000) { shows("PEOPLE") && shows("Lunch Club") }
            assertTrue(!shows("RECENT SEARCHES") && !shows("Search finds groups"))
        }
    }

    @Test
    fun `with nothing at all, one line says what search finds and how to narrow it`() = search {
        waitUntil(timeoutMillis = 5_000) { shows("Search finds groups, people and messages") }
        assertTrue(shows("from:") && shows("Search tips"))
        assertTrue(!shows("PEOPLE") && !shows("RECENT SEARCHES"))
    }

    @Test
    fun `one letter shows the same page with its one line`() {
        ui.setRecentSearches(listOf("lunch"))
        chattedWith("~bus")
        search {
            type("l", "One more letter to search messages.")
            assertTrue(shows("RECENT SEARCHES") && shows("PEOPLE"))
        }
    }

    @Test
    fun `a person from the blank page opens their chat, and Search keeps what was typed`() {
        chattedWith("~bus")
        search {
            waitUntil(timeoutMillis = 5_000) { shows("PEOPLE") && shows("Bus") }
            onNode(hasSetTextAction()).performTextInput("l")
            waitUntil(timeoutMillis = 5_000) { shows("One more letter") }
            onNodeWithText("Bus").performClick()
            assertEquals(listOf("dm ~bus"), opened)
            assertEquals("l", SearchDraft.query)
        }
    }

    @Test
    fun `people from before any contact has loaded give no heading`() {
        // Chatted with a ship that has no contact row: nothing to show, no empty heading.
        chattedWith("~unknown-ship")
        search {
            waitUntil(timeoutMillis = 5_000) { shows("Search finds groups, people and messages") }
            assertTrue(!shows("PEOPLE"))
        }
    }

    @Test
    fun `smart search finds by meaning once chosen, and shows highlights before typing`() {
        ui.setSmartSearchPreferred(false)
        search(Embedder(meaning = listOf(dinner), highlights = listOf(noon))) {
            waitUntil(timeoutMillis = 5_000) { shows("HIGHLIGHTS") && shows("lunch at noon") }
            assertTrue(!shows("Search finds groups"), "highlights are something to offer, so the what-it-finds line stays away")
            onNodeWithText("✨ Smart").performClick()
            waitUntil(timeoutMillis = 5_000) { shows("✨ Smart on") && shows("3 messages indexed") }
            assertTrue(ui.smartSearchPreferred.value, "the choice is kept")
            type("evening meal", "dinner later")
        }
    }

    @Test
    fun `smart search runs an index pass and searches again when it ends`() {
        ui.setSmartSearchPreferred(true)
        val embedder = Embedder(meaning = listOf(dinner), highlights = emptyList())
        search(embedder) {
            waitUntil(timeoutMillis = 5_000) { embedder.starts == 1 }
            type("evening meal", "dinner later")
            val asked = embedder.asked
            embedder.progress.value = IndexProgress(running = true, indexed = 3, total = 4)
            waitUntil(timeoutMillis = 5_000) { shows("Indexing 3 of 4") }
            waitForIdle()
            // B6-8: a pass starting does not ask the same query again.
            assertEquals(asked, embedder.asked, "asked again as the pass began")
            // The pass found a message that came in since, and ends.
            embedder.meaning = listOf(dinner, noon)
            embedder.progress.value = IndexProgress(running = false, indexed = 4, total = 4)
            waitUntil(timeoutMillis = 5_000) { shows("lunch at noon") && shows("4 messages indexed") }
        }
    }

    /** An embedder whose search for [slow] blocks a thread until [go], as the desktop one's model does. */
    private class SlowEmbedder(private val slow: String, private val quick: List<MessageEntity>) : SearchEmbedderClient {
        val go = java.util.concurrent.CountDownLatch(1)
        val asked = java.util.concurrent.CopyOnWriteArrayList<String>()
        override val progress = MutableStateFlow(IndexProgress(indexed = 3, total = 3))
        override suspend fun start() {}
        override suspend fun semanticSearch(query: String): List<MessageEntity> {
            asked += query
            if (query != slow) return quick
            // Not cancellable while it runs: withContext only says so on the way out.
            return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { go.await(); emptyList() }
        }
        override suspend fun keywordSearch(terms: List<String>) = emptyList<MessageEntity>()
        override suspend fun embed(text: String): FloatArray? = null
        override suspend fun computeHighlights() = emptyList<MessageEntity>()
    }

    // A search the next keystroke cut off was caught as a failure when its
    // model came back, and wrote no results over the newer search's.
    @Test
    fun `a smart search cut off by typing does not wipe the newer one's results`() {
        ui.setSmartSearchPreferred(true)
        val embedder = SlowEmbedder(slow = "evening", quick = listOf(dinner))
        search(embedder) {
            onNode(hasSetTextAction()).performTextInput("evening")
            waitUntil(timeoutMillis = 5_000) { "evening" in embedder.asked }
            onNode(hasSetTextAction()).performTextInput(" meal")
            waitUntil(timeoutMillis = 5_000) { shows("dinner later") }
            embedder.go.countDown()
            Thread.sleep(500)
            waitForIdle()
            assertTrue(shows("dinner later"), "the cut-off search wiped the results")
            assertTrue(!shows("Searching"), "and left the spinner up")
        }
    }

    // B6-8: every smart Search open ran a whole indexer pass.
    @Test
    fun `smart search opened again soon runs no second pass`() {
        ui.setSmartSearchPreferred(true)
        val embedder = Embedder(meaning = listOf(dinner), highlights = emptyList())
        search(embedder) {
            waitUntil(timeoutMillis = 5_000) { embedder.starts == 1 }
            shown.value = false
            waitForIdle()
            shown.value = true
            waitForIdle()
            type("evening meal", "dinner later")
            assertEquals(1, embedder.starts)
        }
    }

    // B5-11: the results were a live query, scanned again on every write.
    @Test
    fun `results shown are not scanned again on a write`() = search {
        type("lunch", "lunch at noon")
        runBlocking { db.messages().upsert(msg("~bus", "9", "~bus", 3 * day, "lunch again friday")) }
        waitForIdle()
        assertTrue(!shows("lunch again friday"), "the scan ran again on a write")
        // A new query reads afresh.
        type("lunch again", "lunch again friday")
    }

    @Test
    fun `literal search runs no index pass`() {
        ui.setSmartSearchPreferred(false)
        val embedder = Embedder(meaning = emptyList(), highlights = emptyList())
        search(embedder) {
            type("lunch", "lunch at noon")
            waitForIdle()
            assertEquals(0, embedder.starts)
        }
    }
}
