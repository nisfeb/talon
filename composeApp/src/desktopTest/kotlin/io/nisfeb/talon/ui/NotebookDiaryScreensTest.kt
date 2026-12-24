package io.nisfeb.talon.ui

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.withKeyDown
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.nisfeb.talon.data.AppDatabase
import io.nisfeb.talon.data.MessageEntity
import io.nisfeb.talon.ui.screens.NotebookComposeScreen
import io.nisfeb.talon.ui.screens.NotebookListScreen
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
 * A notebook channel's list and its composer: posts by title, a new
 * post written in markdown, an edit that keeps what it does not touch,
 * and a draft not thrown away without asking.
 */
@OptIn(ExperimentalTestApi::class)
class NotebookDiaryScreensTest {
    private val whom = "diary/~bus/blog"
    private val did: MutableList<String> = java.util.concurrent.CopyOnWriteArrayList()

    private fun diary(block: ComposeUiTest.(FakeShip) -> Unit, content: @Composable (TlonChatRepo, AppDatabase) -> Unit) {
        val tmp = createTempDirectory(prefix = "talon-blog-").toFile()
        val db = Room.databaseBuilder<AppDatabase>(File(tmp, "t.db").absolutePath)
            .setDriver(BundledSQLiteDriver()).fallbackToDestructiveMigration(dropAllTables = true).build()
        val ship = FakeShip("~zod")
        val repo = TlonChatRepo(db).apply { attachForTest(ship.channel, "~zod", http = ship.http, base = "https://my.ship") }
        runBlocking {
            db.messages().upsertAll(listOf(
                MessageEntity(whom, "170141184500100", "~bus", 100, """[{"inline":["first words"]}]""", "/diary", title = "Spring"),
                MessageEntity(whom, "170141184500200", "~nec", 200, """[{"inline":["later words"]}]""", "/diary", title = "Summer"),
            ))
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        ship.channel.events().launchIn(scope)
        try {
            runComposeUiTest {
                setContent { TalonTheme(darkTheme = false) { content(repo, db) } }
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

    private fun ComposeUiTest.posted(ship: FakeShip): String {
        waitUntil(timeoutMillis = 5_000) { ship.pokesTo("channels").isNotEmpty() }
        return ship.pokesTo("channels").single().json.toString()
    }

    @Test
    fun `the list shows posts by title, newest first, and opens one`() = diary({ _ ->
        waitUntil(timeoutMillis = 5_000) { shows("Summer") }
        val summer = onNodeWithText("Summer").fetchSemanticsNode().boundsInRoot.top
        val spring = onNodeWithText("Spring").fetchSemanticsNode().boundsInRoot.top
        assertTrue(summer < spring, "newest first")
        onNodeWithText("Spring").performClick()
        onNodeWithContentDescription("New post").performClick()
        assertEquals(listOf("open 170141184500100", "compose"), did)
    }) { repo, db ->
        NotebookListScreen(db, repo, whom, onBack = {}, onOpenPost = { did += "open $it" }, onCompose = { did += "compose" })
    }

    @Test
    fun `a new post needs a title, and goes out with its markdown as a story`() = diary({ ship ->
        onNodeWithText("Post").assertIsNotEnabled()
        onNode(hasSetTextAction() and hasText("Title")).performTextInput("Autumn")
        onNode(hasSetTextAction() and hasText("Body (markdown)")).performTextInput("Leaves **fall**.")
        onNodeWithText("Post").performClick()
        val essay = posted(ship)
        assertTrue("\"title\":\"Autumn\"" in essay && "\"bold\":[\"fall\"]" in essay && "/diary" in essay, essay)
        waitUntil(timeoutMillis = 5_000) { did == listOf("posted") }
    }) { repo, _ ->
        NotebookComposeScreen(repo, whom, onBack = { did += "back" }, onPosted = { did += "posted" })
    }

    // Cmd+Enter (Ctrl off a Mac) posts from the body, where Enter is a
    // new line, and does nothing while Post is off for want of a title.
    @Test
    fun `Ctrl+Enter from the body posts, once there is a title`() = diary({ ship ->
        val body = onNode(hasSetTextAction() and hasText("Body (markdown)"))
        body.performTextInput("Leaves")
        body.performKeyInput { pressKey(Key.Enter) }
        body.performTextInput("fall.")
        body.performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.Enter) } }
        waitForIdle()
        assertTrue(ship.pokesTo("channels").isEmpty(), "no title, no post")
        onNode(hasSetTextAction() and hasText("Title")).performTextInput("Autumn")
        body.performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.Enter) } }
        val essay = posted(ship)
        assertTrue("\"title\":\"Autumn\"" in essay && "Leaves" in essay && "fall." in essay, essay)
        waitUntil(timeoutMillis = 5_000) { did == listOf("posted") }
    }) { repo, _ ->
        NotebookComposeScreen(repo, whom, onBack = { did += "back" }, onPosted = { did += "posted" })
    }

    /** A picture the app can decode, so an upload gets as far as the ship's storage. */
    private val png: ByteArray = java.io.ByteArrayOutputStream().also {
        javax.imageio.ImageIO.write(java.awt.image.BufferedImage(2, 2, java.awt.image.BufferedImage.TYPE_INT_RGB), "png", it)
    }.toByteArray()
    private val pickPng: suspend () -> io.nisfeb.talon.util.PickedImage? = { io.nisfeb.talon.util.PickedImage(png, "image/png", "cat.png") }

    /** The ship has its own bucket, and takes (or refuses) what is put in it. */
    private fun storage(ship: FakeShip, takes: Boolean) {
        ship.scries["storage/credentials"] = """{"storage-update":{"credentials":{"endpoint":"https://s3.test","access-key-id":"AK","secret-access-key":"SK"}}}"""
        ship.scries["storage/configuration"] =
            """{"storage-update":{"configuration":{"current-bucket":"pics","region":"","public-url-base":"https://pics.test","service":"credentials"}}}"""
        ship.answerApi = { method, path, _ -> if (takes && method == "PUT" && path.startsWith("/pics/talon/")) "" else null }
    }

    @Test
    fun `the cover starts with Upload, and a link is a second choice`() = diary({ ship ->
        assertTrue(shows("Upload cover image") && !shows("Cover image URL"), "no URL field first")
        onNodeWithText("Use a link instead").performClick()
        assertTrue(shows("Cover image URL") && !shows("Use a link instead"))
        onNode(hasSetTextAction() and hasText("Title")).performTextInput("Autumn")
        onNode(hasSetTextAction() and hasText("Cover image URL", substring = true)).performTextInput("https://img.test/c.png")
        onNodeWithText("Post").performClick()
        val essay = posted(ship)
        // The same body a link made before the cover led with Upload.
        assertTrue(Regex("\"meta\":\\{[^}]*\"image\":\"https://img.test/c.png\"").containsMatchIn(essay), essay)
    }) { repo, _ ->
        NotebookComposeScreen(repo, whom, onBack = {}, onPosted = {}, pick = pickPng)
    }

    @Test
    fun `an uploaded cover shows with Replace and Remove, and its address is what goes out`() = diary({ ship ->
        storage(ship, takes = true)
        onNode(hasSetTextAction() and hasText("Title")).performTextInput("Autumn")
        onNodeWithText("Upload cover image").performClick()
        waitUntil(timeoutMillis = 5_000) { shows("Replace") }
        assertTrue(shows("Remove") && onAllNodesWithContentDescription("Cover image").fetchSemanticsNodes().isNotEmpty())
        onNodeWithText("Post").performClick()
        val essay = posted(ship)
        assertTrue(Regex("\"image\":\"https://pics\\.test/talon/[0-9a-f]{32}\\.png\"").containsMatchIn(essay), essay)
    }) { repo, _ ->
        NotebookComposeScreen(repo, whom, onBack = {}, onPosted = {}, pick = pickPng)
    }

    @Test
    fun `an upload the ship refuses says so and keeps the cover as it was`() = diary({ ship ->
        storage(ship, takes = false)
        onNodeWithText("Upload cover image").performClick()
        waitUntil(timeoutMillis = 5_000) { shows("Couldn't upload the image") }
        assertTrue(shows("Upload cover image") && !shows("Remove"), "still no cover")
        // A cover that was there stays after a refused replacement.
    }) { repo, _ ->
        NotebookComposeScreen(repo, whom, onBack = {}, onPosted = {}, pick = pickPng)
    }

    @Test
    fun `a refused replacement leaves the cover there was`() = diary({ ship ->
        storage(ship, takes = false)
        onNodeWithText("Replace").performClick()
        waitUntil(timeoutMillis = 5_000) { shows("Couldn't upload the image") }
        assertTrue(shows("Remove"), "the old cover is still set")
    }) { repo, _ ->
        NotebookComposeScreen(
            repo, whom, onBack = {}, onPosted = {}, pick = pickPng,
            editPostId = "170141184500100", initialTitle = "Spring", initialImage = "https://x.test/c.png", initialBody = "first words", originalSentMs = 100,
        )
    }

    @Test
    fun `Remove clears the cover, and the edit goes out with an empty image`() = diary({ ship ->
        ship.scries["channels/v5/$whom/posts/post/170.141.184.500.100"] = onShip.replace("\"image\":\"\"", "\"image\":\"https://x.test/c.png\"")
        onNodeWithText("Remove").performClick()
        assertTrue(!shows("Remove") && shows("Upload cover image"))
        onNodeWithText("Save").performClick()
        val edit = posted(ship)
        assertTrue("\"image\":\"\"" in edit && "https://x.test/c.png" !in edit, edit)
    }) { repo, _ ->
        NotebookComposeScreen(
            repo, whom, onBack = {}, onPosted = {},
            editPostId = "170141184500100", initialTitle = "Spring", initialImage = "https://x.test/c.png", initialBody = "first words", originalSentMs = 100,
        )
    }

    /** The post as the ship has it, with the description and cover the composer does not show. */
    private val onShip = """{"essay":{"content":[{"inline":["first words"]}],"author":"~bus","sent":100,"kind":"/diary",
        "meta":{"title":"Spring","image":"","description":"A spring walk","cover":"https://img.test/cover.jpg"}}}"""

    @Test
    fun `an edit keeps the post's time and sends the new words`() = diary({ ship ->
        ship.scries["channels/v5/$whom/posts/post/170.141.184.500.100"] = onShip
        onNode(hasSetTextAction() and hasText("Body (markdown)")).performTextReplacement("Rain, mostly.")
        onNodeWithText("Save").performClick()
        val edit = posted(ship)
        assertTrue("\"edit\"" in edit && "170.141.184.500.100" in edit && "Rain, mostly." in edit && "\"sent\":100" in edit, edit)
        assertTrue("A spring walk" in edit && "https://img.test/cover.jpg" in edit, "what the composer does not show is kept: $edit")
    }) { repo, _ ->
        NotebookComposeScreen(
            repo, whom, onBack = {}, onPosted = {},
            editPostId = "170141184500100", initialTitle = "Spring", initialBody = "first words", originalSentMs = 100,
        )
    }

    // An edit sent without the post as it stands blanked its description,
    // cover and quotes for every reader.
    @Test
    fun `an edit the ship's copy cannot be read for sends nothing, and keeps the words`() = diary({ ship ->
        onNode(hasSetTextAction() and hasText("Body (markdown)")).performTextReplacement("Rain, mostly.")
        onNodeWithText("Save").performClick()
        waitUntil(timeoutMillis = 5_000) { shows("nothing was changed") }
        assertTrue(ship.pokesTo("channels").isEmpty())
        assertTrue(shows("Rain, mostly."))
    }) { repo, _ ->
        NotebookComposeScreen(
            repo, whom, onBack = {}, onPosted = {},
            editPostId = "170141184500100", initialTitle = "Spring", initialBody = "first words", originalSentMs = 100,
        )
    }

    @Test
    fun `leaving a started draft asks, and Keep writing keeps it`() = diary({ _ ->
        onNode(hasSetTextAction() and hasText("Title")).performTextInput("Winter")
        onNodeWithContentDescription("Back").performClick()
        waitUntil(timeoutMillis = 5_000) { shows("Discard this draft?") }
        onNodeWithText("Keep writing").performClick()
        assertTrue(did.isEmpty() && shows("Winter"))
        onNodeWithContentDescription("Back").performClick()
        onNodeWithText("Discard").performClick()
        assertEquals(listOf("back"), did)
    }) { repo, _ ->
        NotebookComposeScreen(repo, whom, onBack = { did += "back" }, onPosted = {})
    }

    // A refused post read as published on the notebook's list.
    @Test
    fun `a post the ship refused says so on its card`() = diary({ _ ->
        waitUntil(timeoutMillis = 5_000) { shows("Autumn") }
        waitUntil(timeoutMillis = 5_000) { shows("Not sent") }
        assertEquals(1, onAllNodesWithText("Not sent").fetchSemanticsNodes().size, "only the refused one")
    }) { repo, db ->
        androidx.compose.runtime.LaunchedEffect(Unit) {
            db.messages().upsert(MessageEntity(whom, "local_170141184500300", "~zod", 300, """[{"inline":["fall words"]}]""", "/diary", title = "Autumn", status = "failed"))
        }
        NotebookListScreen(db, repo, whom, onBack = {}, onOpenPost = {}, onCompose = {})
    }

    // Review B5-12: it read 30 posts from the ship on every open.
    @Test
    fun `a notebook opened again in one connect does not read the ship again`() {
        // Shown once the ship is set to answer: a read that failed is
        // tried again on the next open, as it should be.
        val shown = androidx.compose.runtime.mutableStateOf(false)
        diary({ ship ->
            ship.scries["channels/v4/$whom/posts/newest/50/post"] = """{"posts":{}}"""
            val reads = { ship.requests.count { "/posts/newest/" in it && "blog" in it } }
            shown.value = true
            waitUntil(timeoutMillis = 5_000) { reads() >= 1 }
            Thread.sleep(500)
            waitForIdle()
            val first = reads()
            shown.value = false
            waitForIdle()
            shown.value = true
            waitForIdle()
            Thread.sleep(500)
            assertEquals(first, reads(), ship.requests.toString())
        }) { repo, db ->
            if (shown.value) NotebookListScreen(db, repo, whom, onBack = {}, onOpenPost = {}, onCompose = {})
        }
    }
}
