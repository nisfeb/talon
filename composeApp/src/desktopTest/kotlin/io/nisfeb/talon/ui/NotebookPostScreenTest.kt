package io.nisfeb.talon.ui

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.nisfeb.talon.data.AppDatabase
import io.nisfeb.talon.data.MessageEntity
import io.nisfeb.talon.ui.screens.NotebookPostScreen
import io.nisfeb.talon.ui.theme.TalonTheme
import io.nisfeb.talon.urbit.FakeShip
import io.nisfeb.talon.urbit.TlonChatRepo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A notebook post in a group channel: read with its comments, edited
 * from its own markdown, deleted after asking, and commented on, with a
 * refused comment marked as not sent rather than looking posted.
 */
@OptIn(ExperimentalTestApi::class)
class NotebookPostScreenTest {
    private val whom = "diary/~bus/blog"
    private val did: MutableList<String> = java.util.concurrent.CopyOnWriteArrayList()

    private fun post(author: String, commenter: String = "~nec", status: String? = null, postId: String = "170141184500100", widthDp: Int = 0, block: ComposeUiTest.(FakeShip) -> Unit) {
        val tmp = createTempDirectory(prefix = "talon-diary-").toFile()
        val db = Room.databaseBuilder<AppDatabase>(File(tmp, "t.db").absolutePath)
            .setDriver(BundledSQLiteDriver()).fallbackToDestructiveMigration(dropAllTables = true).build()
        val ship = FakeShip("~zod")
        val repo = TlonChatRepo(db).apply { attachForTest(ship.channel, "~zod") }
        runBlocking {
            db.messages().upsertAll(listOf(
                MessageEntity(whom, "170141184500100", author, 100, """[{"inline":["Hello ",{"bold":["world"]}]}]""", "/diary",
                    title = "Spring", image = "https://x.test/cover.png", status = status),
                MessageEntity(whom, "170141184500200", commenter, 200, """[{"inline":["lovely"]}]""", "/diary", parentId = "170141184500100"),
            ))
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        ship.channel.events().launchIn(scope)
        try {
            runComposeUiTest {
                setContent {
                    TalonTheme(darkTheme = false) {
                        NotebookPostScreen(
                            modifier = if (widthDp > 0) androidx.compose.ui.Modifier.requiredSize(widthDp.dp, 800.dp) else androidx.compose.ui.Modifier,
                            db = db, repo = repo, ourPatp = "~zod", whom = whom, postId = postId,
                            onBack = { did += "back" },
                            onEdit = { title, image, body, sent -> did += "edit $title $image $body $sent" },
                        )
                    }
                }
                waitUntil(timeoutMillis = 5_000) { shows("Comments · 1") }
                block(ship)
            }
        } finally {
            scope.cancel()
            runBlocking { repo.stopAndJoinForTest() }
            io.nisfeb.talon.urbit.closeAfter(db)
            tmp.deleteRecursively()
        }
    }

    private fun ComposeUiTest.shows(text: String) = onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
    private fun ComposeUiTest.showing(text: String) = waitUntil(timeoutMillis = 5_000) { shows(text) }

    // The scroll area spans the window; what is read, and the comments, sit in one 680dp column.
    @Test
    fun `the reading page is a column no wider than 680dp, and the comment box is not capped`() {
        post("~bus", widthDp = 1000) { _ ->
            val centre = onRoot().fetchSemanticsNode().boundsInRoot.center.x
            val px = onAllNodesWithText("Spring", substring = true)[0].fetchSemanticsNode().layoutInfo.density.density
            for (t in listOf("Spring", "Hello world", "lovely")) {
                // The title is also in the top bar, which is the first match.
                val b = onAllNodesWithText(t, substring = true).fetchSemanticsNodes().last().boundsInRoot
                assertTrue(b.width / px <= 680.5f, "$t is ${b.width / px} dp wide")
                assertTrue((centre - b.left) / px <= 340.6f, "$t starts ${(centre - b.left) / px} dp left of the middle")
                assertTrue((b.right - centre) / px <= 340.6f, "$t ends ${(b.right - centre) / px} dp right of the middle")
            }
            val box = onNode(hasSetTextAction()).fetchSemanticsNode().boundsInRoot
            assertTrue(box.width / px > 800f, "the comment box spans the window: ${box.width / px}")
        }
    }

    @Test
    fun `a post reads with its title, body and comments`() = post("~bus") { _ ->
        assertTrue(shows("Spring") && shows("Hello world") && shows("lovely"))
        assertTrue(onAllNodesWithText("More").fetchSemanticsNodes().isEmpty(), "someone else's post has no menu")
    }

    // "notebook comments ... still show comet @p instead of mnemonym".
    @Test
    fun `a comet's post and comment are shown by its word name`() {
        val comet = Mnemonym.shipForNym(
            "..bespoke.unnerved.describe.convince.inhale.charade.relieve.obey.reword.dislodge.hereby.kazoo",
        )!!
        post(comet, commenter = comet) { _ ->
            // One dot or two: another test may have marked it Groundwire.
            assertEquals(2, onAllNodesWithText("bespoke...kazoo", substring = true).fetchSemanticsNodes().size)
            assertTrue(!shows(comet), "no @p on screen")
        }
    }

    // B6-1: a notification's id is %activity's, dotted and with its author.
    @Test
    fun `a post opened from a notification's dotted id shows`() = post("~bus", postId = "~bus/170.141.184.500.100") { _ ->
        assertTrue(shows("Spring") && shows("lovely"))
    }

    @Test
    fun `our post is edited from its own markdown`() = post("~zod") { _ ->
        onNodeWithContentDescription("More").performClick()
        onNodeWithText("Edit").performClick()
        assertEquals(listOf("edit Spring https://x.test/cover.png Hello **world** 100"), did)
    }

    @Test
    fun `our post is deleted after asking`() = post("~zod") { ship ->
        onNodeWithContentDescription("More").performClick()
        onNodeWithText("Delete").performClick()
        showing("Delete post?")
        onAllNodesWithText("Delete").let { it[it.fetchSemanticsNodes().size - 1] }.performClick()
        waitUntil(timeoutMillis = 5_000) { ship.pokesTo("channels").isNotEmpty() }
        assertTrue("\"del\"" in ship.pokesTo("channels").single().json.toString())
    }

    @Test
    fun `a comment goes under the post`() = post("~bus") { ship ->
        onNode(hasSetTextAction()).performTextInput("agreed")
        onNodeWithContentDescription("Send").performClick()
        waitUntil(timeoutMillis = 5_000) { ship.pokesTo("channels").isNotEmpty() }
        val reply = ship.pokesTo("channels").single().json.toString()
        assertTrue("reply" in reply && "agreed" in reply, reply)
        showing("Comments · 2")
    }

    // As under a gallery post: Enter sends, Ctrl (Cmd) with it too.
    @Test
    fun `Enter sends a comment, and Ctrl+Enter sends the next`() = post("~bus") { ship ->
        val box = onNode(hasSetTextAction())
        box.performTextInput("agreed")
        box.performKeyInput { pressKey(Key.Enter) }
        waitUntil(timeoutMillis = 5_000) { ship.pokesTo("channels").isNotEmpty() }
        assertTrue("agreed" in ship.pokesTo("channels").single().json.toString())
        showing("Comments · 2")
        waitUntil(timeoutMillis = 5_000) { box.fetchSemanticsNode().config.getOrNull(SemanticsProperties.IsEditable) == true }
        box.performTextInput("more")
        box.performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.Enter) } }
        waitUntil(timeoutMillis = 5_000) { ship.pokesTo("channels").size == 2 }
        assertTrue("more" in ship.pokesTo("channels").last().json.toString())
    }

    @Test
    fun `a refused comment says so, keeps its text, and is marked not sent`() = post("~bus") { ship ->
        ship.refuse = { if (it.app == "channels") "no" else null }
        onNode(hasSetTextAction()).performTextInput("agreed")
        onNodeWithContentDescription("Send").performClick()
        showing("Couldn't send")
        val box = onNode(hasSetTextAction()).fetchSemanticsNode().config[SemanticsProperties.EditableText].text
        assertEquals("agreed", box, "the text is back to send again")
        showing("Not sent")
    }

    @Test
    fun `a post the ship refused says so under its byline`() = post("~zod", status = "failed") { _ ->
        showing("Not sent")
    }
}
