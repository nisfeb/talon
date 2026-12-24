package io.nisfeb.talon.ui

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.withKeyDown
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.nisfeb.talon.data.AppDatabase
import io.nisfeb.talon.data.MessageEntity
import io.nisfeb.talon.ui.screens.GalleryComposeScreen
import io.nisfeb.talon.ui.screens.GalleryGridScreen
import io.nisfeb.talon.ui.screens.GalleryPostScreen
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
 * A gallery channel: the grid of posts, one post with its comments, and
 * a new post of text or a link, each checked by the poke it sends.
 */
@OptIn(ExperimentalTestApi::class)
class GalleryScreensTest {
    private val whom = "heap/~bus/pics"
    private val did: MutableList<String> = java.util.concurrent.CopyOnWriteArrayList()

    /** Pages a link's preview is read from. */
    private val web = HttpClient(MockEngine { req ->
        val html = """<html><head><title>Plain</title><meta property="og:title" content="A fine page"></head></html>"""
        if (req.url.host == "fine.example") respond(html, HttpStatusCode.OK, headersOf("Content-Type", "text/html"))
        else respond("", HttpStatusCode.NotFound)
    })

    private fun post(id: String, author: String, json: String, parent: String? = null) =
        MessageEntity(whom, id, author, id.takeLast(3).toLong(), json, "/heap", parentId = parent)

    private fun gallery(block: ComposeUiTest.(FakeShip) -> Unit, content: @Composable (TlonChatRepo, AppDatabase) -> Unit) {
        val tmp = createTempDirectory(prefix = "talon-heap-").toFile()
        val db = Room.databaseBuilder<AppDatabase>(File(tmp, "t.db").absolutePath)
            .setDriver(BundledSQLiteDriver()).fallbackToDestructiveMigration(dropAllTables = true).build()
        val ship = FakeShip("~zod")
        val repo = TlonChatRepo(db).apply { attachForTest(ship.channel, "~zod", http = ship.http, base = "https://my.ship") }
        runBlocking {
            db.messages().upsertAll(listOf(
                post("170141184500100", "~bus", """[{"inline":["a note on the wall"]}]"""),
                post("170141184500200", "~zod", """[{"block":{"image":{"src":"https://x.test/cat.png","alt":"a cat","height":300,"width":400}}}]"""),
                post("170141184500300", "~nec", """[{"inline":["nice cat"]}]""", parent = "170141184500200"),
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
    private fun ComposeUiTest.showing(text: String) = waitUntil(timeoutMillis = 5_000) { shows(text) }

    private fun textOf(node: SemanticsNodeInteraction) =
        node.fetchSemanticsNode().config[SemanticsProperties.EditableText].text
    private fun editable(node: SemanticsNodeInteraction) =
        node.fetchSemanticsNode().config.getOrNull(SemanticsProperties.IsEditable) == true

    /** What the last post or reply sent to %channels carried. */
    private fun ComposeUiTest.sent(ship: FakeShip): String {
        waitUntil(timeoutMillis = 5_000) { ship.pokesTo("channels").isNotEmpty() }
        return ship.pokesTo("channels").last().json.toString()
    }

    // ─── the grid ─────────────────────────────────────────────────

    @Test
    fun `the grid shows each post by its kind and opens it`() = gallery({ _ ->
        showing("a note on the wall")
        assertTrue(!shows("nice cat"), "comments stay inside their post")
        onNodeWithText("a note on the wall").performClick()
        onNodeWithContentDescription("New post").performClick()
        assertEquals(listOf("open 170141184500100", "compose"), did)
    }) { repo, db ->
        GalleryGridScreen(db, repo, web, whom, onBack = {}, onOpenPost = { did += "open $it" }, onCompose = { did += "compose" })
    }

    // ─── one post ─────────────────────────────────────────────────

    @Test
    fun `a post shows its comments and takes a new one`() = gallery({ ship ->
        showing("Comments · 1")
        assertTrue(shows("nice cat"))
        onNode(hasSetTextAction()).performTextInput("agreed")
        onNodeWithContentDescription("Send").performClick()
        val reply = sent(ship)
        assertTrue("reply" in reply && "agreed" in reply, reply)
    }) { repo, db ->
        GalleryPostScreen(db, repo, web, ourPatp = "~zod", whom = whom, postId = "170141184500200", onBack = {})
    }

    // B6-1: a notification's id is %activity's, dotted and with its author.
    @Test
    fun `a post opened from a notification's dotted id shows`() = gallery({ _ ->
        showing("Comments · 1")
        assertTrue(!shows("may have been deleted"))
    }) { repo, db ->
        GalleryPostScreen(db, repo, web, ourPatp = "~zod", whom = whom, postId = "~zod/170.141.184.500.200", onBack = {})
    }

    @Test
    fun `a refused comment is marked not sent, and its text kept`() = gallery({ ship ->
        ship.refuse = { if (it.app == "channels") "no" else null }
        showing("Comments · 1")
        onNode(hasSetTextAction()).performTextInput("agreed")
        onNodeWithContentDescription("Send").performClick()
        showing("Couldn't send")
        showing("Not sent")
    }) { repo, db ->
        GalleryPostScreen(db, repo, web, ourPatp = "~zod", whom = whom, postId = "170141184500200", onBack = {})
    }

    // A user: "commenting in a gallery doesn't post with enter nor with
    // cmd+enter." Enter sends, as the chat composer does, Ctrl (Cmd) held
    // or not; Shift+Enter is a new line; the cursor stays for the next.
    @Test
    fun `Enter sends a comment, Ctrl+Enter too, and Shift+Enter breaks its line`() = gallery({ ship ->
        showing("Comments · 1")
        val box = onNode(hasSetTextAction())
        box.performTextInput("agreed")
        box.performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.Enter) } }
        box.performTextInput("twice")
        assertEquals("agreed\ntwice", textOf(box))
        assertTrue(ship.pokesTo("channels").isEmpty(), "Shift+Enter is a line, not a send")
        box.performKeyInput { pressKey(Key.Enter) }
        val reply = sent(ship)
        assertTrue("agreed" in reply && "twice" in reply && "\"break\"" in reply, reply)
        waitUntil(timeoutMillis = 5_000) { editable(box) && textOf(box).isEmpty() }
        box.assertIsFocused()
        box.performTextInput("and again")
        box.performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.Enter) } }
        waitUntil(timeoutMillis = 5_000) { ship.pokesTo("channels").size == 2 }
        assertTrue("and again" in ship.pokesTo("channels").last().json.toString())
    }) { repo, db ->
        GalleryPostScreen(db, repo, web, ourPatp = "~zod", whom = whom, postId = "170141184500200", onBack = {})
    }

    @Test
    fun `Enter on an empty comment sends nothing`() = gallery({ ship ->
        showing("Comments · 1")
        val box = onNode(hasSetTextAction())
        box.performTextInput("   ")
        box.performKeyInput { pressKey(Key.Enter) }
        box.performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.Enter) } }
        waitForIdle()
        assertTrue(ship.pokesTo("channels").isEmpty())
        assertEquals("   ", textOf(box), "and Enter is not a line either")
    }) { repo, db ->
        GalleryPostScreen(db, repo, web, ourPatp = "~zod", whom = whom, postId = "170141184500200", onBack = {})
    }

    @Test
    fun `our own post can be deleted, after asking`() = gallery({ ship ->
        showing("Comments · 1")
        onNodeWithContentDescription("More").performClick()
        onNodeWithText("Delete").performClick()
        showing("Delete post?")
        onAllNodesWithText("Delete").let { it[it.fetchSemanticsNodes().size - 1] }.performClick()
        assertTrue("\"del\"" in sent(ship))
    }) { repo, db ->
        GalleryPostScreen(db, repo, web, ourPatp = "~zod", whom = whom, postId = "170141184500200", onBack = { did += "back" })
    }

    @Test
    fun `someone else's post offers no delete`() = gallery({ _ ->
        showing("No comments yet")
        assertTrue(onAllNodesWithText("More").fetchSemanticsNodes().isEmpty())
        assertEquals(0, onAllNodesWithText("Delete").fetchSemanticsNodes().size)
    }) { repo, db ->
        GalleryPostScreen(db, repo, web, ourPatp = "~zod", whom = whom, postId = "170141184500100", onBack = {})
    }

    // ─── a new post ───────────────────────────────────────────────

    @Test
    fun `the image tab leads with a real Upload button, and the loose Pick image text is gone`() = gallery({ _ ->
        assertTrue(shows("Upload image") && !shows("Pick image"))
        onNodeWithText("Upload image").assertIsEnabled()
        onNodeWithText("Upload image").assertHasClickAction()
    }) { repo, _ ->
        GalleryComposeScreen(repo, web, whom, onBack = {}, onPosted = {})
    }

    @Test
    fun `an uploaded image goes out as it did, with its size and name`() = gallery({ ship ->
        ship.scries["storage/credentials"] = """{"storage-update":{"credentials":{"endpoint":"https://s3.test","access-key-id":"AK","secret-access-key":"SK"}}}"""
        ship.scries["storage/configuration"] =
            """{"storage-update":{"configuration":{"current-bucket":"pics","region":"","public-url-base":"https://pics.test","service":"credentials"}}}"""
        ship.answerApi = { method, path, _ -> if (method == "PUT" && path.startsWith("/pics/talon/")) "" else null }
        onNodeWithText("Upload image").performClick()
        showing("Replace image")
        onNodeWithText("Post").performClick()
        val body = sent(ship)
        assertTrue(Regex("\"src\":\"https://pics\\.test/talon/[0-9a-f]{32}\\.png\",\"width\":2,\"height\":2,\"alt\":\"cat\\.png\"").containsMatchIn(body), body)
    }) { repo, _ ->
        val png = java.io.ByteArrayOutputStream().also {
            javax.imageio.ImageIO.write(java.awt.image.BufferedImage(2, 2, java.awt.image.BufferedImage.TYPE_INT_RGB), "png", it)
        }.toByteArray()
        GalleryComposeScreen(repo, web, whom, onBack = {}, onPosted = {}, pick = { io.nisfeb.talon.util.PickedImage(png, "image/png", "cat.png") })
    }

    @Test
    fun `a text post keeps its lines, and breaks them as the ship reads them`() = gallery({ ship ->
        onNodeWithText("Post").assertIsNotEnabled()
        onNodeWithText("Text").performClick()
        onNode(hasSetTextAction() and hasText("Text")).performTextInput("first line\nsecond line")
        onNodeWithText("Post").performClick()
        val body = sent(ship)
        assertTrue("first line" in body && "second line" in body && "\"break\":null" in body, body)
        waitUntil(timeoutMillis = 5_000) { did == listOf("posted") }
    }) { repo, _ ->
        GalleryComposeScreen(repo, web, whom, onBack = { did += "back" }, onPosted = { did += "posted" })
    }

    // Cmd+Enter (Ctrl off a Mac) posts from the body; plain Enter stays
    // a new line in it.
    @Test
    fun `Ctrl+Enter posts a text post and Cmd+Enter does too, while Enter is a new line`() = gallery({ ship ->
        onNodeWithText("Text").performClick()
        val body = onNode(hasSetTextAction() and hasText("Text"))
        body.performTextInput("first line")
        body.performKeyInput { pressKey(Key.Enter) }
        body.performTextInput("second line")
        waitForIdle()
        assertTrue(ship.pokesTo("channels").isEmpty(), "Enter is a line in a post")
        body.performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.Enter) } }
        val sentBody = sent(ship)
        assertTrue("first line" in sentBody && "second line" in sentBody && "\"break\":null" in sentBody, sentBody)
        waitUntil(timeoutMillis = 5_000) { did == listOf("posted") }
    }) { repo, _ ->
        GalleryComposeScreen(repo, web, whom, onBack = { did += "back" }, onPosted = { did += "posted" })
    }

    @Test
    fun `Cmd+Enter posts a link post, and nothing with nothing to post`() = gallery({ ship ->
        onNodeWithText("Link").performClick()
        val url = onNode(hasSetTextAction() and hasText("URL"))
        url.performKeyInput { withKeyDown(Key.MetaLeft) { pressKey(Key.Enter) } }
        waitForIdle()
        assertTrue(ship.pokesTo("channels").isEmpty(), "not while Post is off")
        url.performTextInput("https://fine.example/page")
        url.performKeyInput { withKeyDown(Key.MetaLeft) { pressKey(Key.Enter) } }
        assertTrue("https://fine.example/page" in sent(ship))
    }) { repo, _ ->
        GalleryComposeScreen(repo, web, whom, onBack = {}, onPosted = {})
    }

    @Test
    fun `a link post carries the page's title`() = gallery({ ship ->
        onNodeWithText("Link").performClick()
        onNode(hasSetTextAction() and hasText("URL")).performTextInput("https://fine.example/page")
        onNodeWithText("Post").performClick()
        val body = sent(ship)
        assertTrue("https://fine.example/page" in body && "A fine page" in body, body)
    }) { repo, _ ->
        GalleryComposeScreen(repo, web, whom, onBack = {}, onPosted = {})
    }

    @Test
    fun `leaving a started post asks, and Keep editing keeps it`() = gallery({ _ ->
        onNodeWithText("Text").performClick()
        onNode(hasSetTextAction() and hasText("Text")).performTextInput("half a thought")
        onNodeWithContentDescription("Back").performClick()
        showing("Discard this post?")
        onNodeWithText("Keep editing").performClick()
        assertTrue(shows("half a thought") && did.isEmpty())
        onNodeWithContentDescription("Back").performClick()
        onNodeWithText("Discard").performClick()
        assertEquals(listOf("back"), did)
    }) { repo, _ ->
        GalleryComposeScreen(repo, web, whom, onBack = { did += "back" }, onPosted = {})
    }

    // A post not here drew a blank page with a live comment box.
    @Test
    fun `a post not here waits and then says so with no comment box to post into`() = gallery({ _ ->
        waitForIdle()
        // A field turned off takes no text: none here can be typed into.
        onAllNodes(androidx.compose.ui.test.hasSetTextAction()).assertCountEquals(0)
        mainClock.advanceTimeBy(7_000)
        showing("This post isn't here")
        onAllNodes(androidx.compose.ui.test.hasSetTextAction()).assertCountEquals(0)
        onNodeWithContentDescription("Send").assertIsNotEnabled()
    }) { repo, db ->
        GalleryPostScreen(db, repo, web, ourPatp = "~zod", whom = whom, postId = "170141184500999", onBack = {})
    }
}
