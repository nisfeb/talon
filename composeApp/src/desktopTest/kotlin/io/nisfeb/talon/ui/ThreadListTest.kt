package io.nisfeb.talon.ui

import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.printToString
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.nisfeb.talon.data.AppDatabase
import io.nisfeb.talon.data.MessageEntity
import io.nisfeb.talon.data.ThreadUnreadEntity
import io.nisfeb.talon.ui.screens.ThreadList
import io.nisfeb.talon.ui.theme.TalonTheme
import io.nisfeb.talon.urbit.FakeShip
import io.nisfeb.talon.urbit.TlonChatRepo
import io.nisfeb.talon.util.createAppHttpClient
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
 * A thread, opened: its parent and replies, fetched fresh from the ship,
 * read on opening, and answered from its own composer. A [FakeShip]
 * stands in for the ship.
 */
@OptIn(ExperimentalTestApi::class)
class ThreadListTest {
    private val parent = "~bus/170141184506"

    private fun thread(
        whom: String = "~bus",
        parentId: String = parent,
        seed: suspend AppDatabase.() -> Unit = {},
        prepare: FakeShip.() -> Unit = {},
        look: ChatLook = ChatLook(),
        chatDensity: ChatDensity = ChatDensity.Comfortable,
        /** A phone's way into a reply's menu: a tap on it, opening at the finger. */
        touch: Boolean = false,
        block: ComposeUiTest.(FakeShip, AppDatabase) -> Unit,
    ) {
        val tmp = createTempDirectory(prefix = "talon-thread-").toFile()
        val db = Room.databaseBuilder<AppDatabase>(File(tmp, "t.db").absolutePath)
            .setDriver(BundledSQLiteDriver()).fallbackToDestructiveMigration(dropAllTables = true).build()
        val ship = FakeShip("~zod").apply(prepare)
        val repo = TlonChatRepo(db).apply { attachForTest(ship.channel, "~zod") }
        val stream = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        ship.channel.events().launchIn(stream)
        runBlocking { db.seed() }
        // The contact map starts from the last one any screen built, which
        // another test in this JVM may have left; the app forgets it too
        // on a change of ship.
        io.nisfeb.talon.ui.LastContactMap.forget()
        try {
            runComposeUiTest {
                setContent {
                    androidx.compose.runtime.CompositionLocalProvider(
                        androidx.compose.ui.platform.LocalClipboardManager provides object : androidx.compose.ui.platform.ClipboardManager {
                            override fun getText(): androidx.compose.ui.text.AnnotatedString? = null
                            override fun setText(annotatedString: androidx.compose.ui.text.AnnotatedString) { copied += annotatedString.text }
                        },
                        // What the shells provide from the bubbles and density settings.
                        LocalChatLook provides look,
                        LocalChatDensity provides chatDensity,
                        io.nisfeb.talon.ui.screens.LocalTapOpensMenu provides touch,
                        // The shell's profile sheet, and lattice's answer for an urb:// card.
                        LocalOpenProfile provides { ship: String -> profiles += ship },
                        LocalUrbFetcher provides { url: String -> kotlinx.coroutines.flow.flowOf(io.nisfeb.talon.urbit.UrbUnfurlCache.Unfurl(url, "A page title", "its first lines")) },
                    ) {
                    TalonTheme(darkTheme = false) {
                        ThreadList(
                            db = db, repo = repo, http = createAppHttpClient(), drafts = InMemoryDraftStore(),
                            ourPatp = "~zod", whom = whom, parentId = parentId, initialScrollReplyId = null,
                            onOpenConversation = {}, onOpenImage = {},
                        )
                    }
                    }
                }
                waitForIdle()
                block(ship, db)
            }
        } finally {
            stream.cancel()
            io.nisfeb.talon.urbit.closeAfter(db, repo)
            tmp.deleteRecursively()
        }
    }

    private val copied = java.util.concurrent.CopyOnWriteArrayList<String>()
    private val profiles = java.util.concurrent.CopyOnWriteArrayList<String>()

    private fun msg(id: String, author: String, text: String, sent: Long, parentId: String? = null, status: String? = null) =
        MessageEntity("~bus", id, author, sent, """[{"inline":["$text"]}]""", "/chat", parentId = parentId, status = status)

    private fun essay(author: String, text: String, sent: Long) =
        """{"content":[{"inline":["$text"]}],"author":"$author","sent":$sent,"blob":null}"""

    /** Waits for [text]; if it never comes, says what the screen showed instead. */
    private fun ComposeUiTest.shows(text: String) {
        runCatching {
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        }.onFailure {
            val screen = onAllNodes(isRoot()).printToString(maxDepth = 60).lines()
                .filter { "Text = " in it || "ScrollAxisRange" in it }.joinToString(" | ") { it.trim() }
            error("never showed \"$text\"; the screen showed: $screen")
        }
    }

    // sneagan, 2026-11-05: "threaded messages are always rows instead of
    // respecting the bubble setting".
    private val replies: suspend AppDatabase.() -> Unit = {
        messages().upsert(msg(parent, "~bus", "the question", 1_000))
        messages().upsert(msg("~nec/170141184507", "~nec", "their answer", 2_000, parentId = parent))
        messages().upsert(msg("~zod/170141184508", "~zod", "my answer", 3_000, parentId = parent))
    }

    private fun ComposeUiTest.left(text: String) = onNodeWithText(text).fetchSemanticsNode().boundsInRoot.left

    @Test
    fun `in bubbles a thread puts ours on the right, as a chat does`() = thread(seed = replies, look = ChatLook(bubbles = true)) { _, _ ->
        shows("my answer")
        assertTrue(left("my answer") > left("their answer") + 200f, "ours on the right")
        assertTrue(onAllNodesWithText("~nec", substring = true).fetchSemanticsNodes().isNotEmpty(), "theirs named")
    }

    // sneagan, 2026-11-06: the picture behind the chat's bubbles is behind
    // a thread's too, below its last reply where nothing else is.
    @Test
    fun `in bubbles a thread sits on the owner's picture`() {
        val f = File(createTempDirectory(prefix = "talon-picture-").toFile(), "p.png")
        val img = java.awt.image.BufferedImage(64, 64, java.awt.image.BufferedImage.TYPE_INT_RGB)
        img.createGraphics().apply { color = java.awt.Color.RED; fillRect(0, 0, 64, 64); dispose() }
        javax.imageio.ImageIO.write(img, "png", f)
        thread(seed = replies, look = ChatLook(bubbles = true, image = okio.Path.Companion.run { f.absolutePath.toPath() })) { _, _ ->
            shows("my answer")
            fun belowEveryReply(): androidx.compose.ui.graphics.Color {
                val list = onNode(androidx.compose.ui.test.hasScrollToIndexAction()).fetchSemanticsNode().boundsInRoot
                return onRoot().captureToImage().toPixelMap()[list.center.x.toInt(), (list.bottom - 4f).toInt()]
            }
            waitUntil(timeoutMillis = 5_000) { belowEveryReply() == androidx.compose.ui.graphics.Color.Red }
            // Under the composer too, which has no bar of its own.
            val root = onRoot().fetchSemanticsNode().boundsInRoot
            assertEquals(androidx.compose.ui.graphics.Color.Red, onRoot().captureToImage().toPixelMap()[2, (root.bottom - 3).toInt()])
        }
    }

    /** The pixel three quarters across [text]'s row, past a bubble on the left and clear of the scrollbar. */
    private fun ComposeUiTest.besideRow(text: String): androidx.compose.ui.graphics.Color {
        waitForIdle()
        val y = onNodeWithText(text).fetchSemanticsNode().boundsInRoot.center.y.toInt()
        val right = onRoot().fetchSemanticsNode().boundsInRoot.right
        return onRoot().captureToImage().toPixelMap()[(right * 0.75f).toInt(), y]
    }

    // sneagan, 2026-11-07: "in the thread view the parent message that
    // starts the thread has a square background peeking out from behind
    // the chat bubble".
    @Test
    fun `in bubbles the thread's first message sits on the picture, with no square behind its bubble`() {
        val f = File(createTempDirectory(prefix = "talon-picture-").toFile(), "p.png")
        val img = java.awt.image.BufferedImage(64, 64, java.awt.image.BufferedImage.TYPE_INT_RGB)
        img.createGraphics().apply { color = java.awt.Color.RED; fillRect(0, 0, 64, 64); dispose() }
        javax.imageio.ImageIO.write(img, "png", f)
        thread(seed = replies, look = ChatLook(bubbles = true, image = okio.Path.Companion.run { f.absolutePath.toPath() })) { _, _ ->
            shows("their answer")
            waitUntil(timeoutMillis = 5_000) { besideRow("their answer") == androidx.compose.ui.graphics.Color.Red }
            assertEquals(androidx.compose.ui.graphics.Color.Red, besideRow("the question"))
        }
    }

    @Test
    fun `in rows the thread's first message still stands out from its replies`() = thread(seed = replies, look = ChatLook(bubbles = false)) { _, _ ->
        shows("their answer")
        assertTrue(besideRow("the question") != besideRow("their answer"), "the first message is tinted")
    }

    @Test
    fun `in rows a thread puts every message on the left under its byline`() = thread(seed = replies, look = ChatLook(bubbles = false)) { _, _ ->
        shows("my answer")
        assertEquals(left("their answer"), left("my answer"))
        assertTrue(onAllNodesWithText("~zod", substring = true).fetchSemanticsNodes().isNotEmpty(), "ours under its byline")
    }

    @Test
    fun `density presets visibly tighten and loosen thread reply pitch`() {
        fun pitchFor(density: ChatDensity): Float {
            var pitch = 0f
            thread(seed = replies, chatDensity = density) { _, _ ->
                shows("my answer")
                val theirs = onNodeWithText("their answer").fetchSemanticsNode().boundsInRoot.center.y
                val mine = onNodeWithText("my answer").fetchSemanticsNode().boundsInRoot.center.y
                pitch = kotlin.math.abs(mine - theirs)
            }
            return pitch
        }

        val compact = pitchFor(ChatDensity.Compact)
        val comfortable = pitchFor(ChatDensity.Comfortable)
        val cozy = pitchFor(ChatDensity.Cozy)
        assertTrue(compact < comfortable && comfortable < cozy, "thread pitch grows across densities: $compact < $comfortable < $cozy")
    }

    @Test
    fun `a thread shows its parent and its replies, and nothing else`() = thread(seed = {
        messages().upsert(msg(parent, "~bus", "the question", 1_000))
        messages().upsert(msg("~zod/170141184507", "~zod", "first answer", 2_000, parentId = parent))
        messages().upsert(msg("~nec/170141184508", "~nec", "second answer", 3_000, parentId = parent))
        messages().upsert(msg("~bus/170141184509", "~bus", "elsewhere", 4_000))
    }) { _, _ ->
        shows("the question")
        shows("second answer")
        onNodeWithText("the question").assertIsDisplayed()
        onNodeWithText("first answer").assertIsDisplayed()
        onNodeWithText("second answer").assertIsDisplayed()
        onAllNodesWithText("elsewhere").assertCountEquals(0)
    }

    @Test
    fun `opening a thread fetches replies the database did not have`() = thread(prepare = {
        // The stored id is undotted; the ship is asked with its dots back.
        scries["chat/v4/dm/~bus/writs/writ/id/~bus/170.141.184.506"] = """{
            "seal":{"id":"$parent","reacts":{},"meta":{"replyCount":1,"lastReply":null,"lastRepliers":[]},
              "replies":{"x":{"seal":{"id":"~nec/170141184507","parent-id":"$parent","reacts":{}},
                              "reply-essay":${essay("~nec", "fetched answer", 2_000)}}}},
            "essay":${essay("~bus", "the question", 1_000)}}"""
    }) { ship, db ->
        // Stored first, then shown: a failure here says which half broke.
        runCatching {
            waitUntil(timeoutMillis = 5_000) { runBlocking { db.messages().getOne("~bus", "~nec/170141184507") } != null }
        }.onFailure { error("the fetch never stored the reply; the ship was asked ${ship.scried}") }
        shows("the question")
        shows("fetched answer")
    }

    @Test
    fun `opening a thread reads it, here and on the ship`() = thread(seed = {
        messages().upsert(msg(parent, "~bus", "the question", 1_000))
        threadUnreads().upsert(ThreadUnreadEntity("~bus", parent, count = 2, notifyCount = 0, recencyMs = 1))
    }) { ship, db ->
        waitUntil(timeoutMillis = 5_000) { runBlocking { db.threadUnreads().getOne("~bus", parent) } == null }
        waitUntil(timeoutMillis = 5_000) { ship.pokesTo("activity").isNotEmpty() }
    }

    @Test
    fun `enter answers in the thread`() = thread(seed = {
        messages().upsert(msg(parent, "~bus", "the question", 1_000))
    }) { ship, _ ->
        onNode(hasSetTextAction()).performTextInput("my answer")
        onNode(hasSetTextAction()).performKeyInput { pressKey(Key.Enter) }
        waitUntil(timeoutMillis = 5_000) { ship.pokesTo("chat").isNotEmpty() }
        val reply = ship.pokesTo("chat").single().json.toString()
        assertTrue("\"reply\"" in reply && "my answer" in reply, reply)
        shows("my answer")
    }

    @Test
    fun `a reply that did not go says so, and one on its way says that`() = thread(seed = {
        messages().upsert(msg(parent, "~bus", "the question", 1_000))
        messages().upsert(msg("~zod/170141184507", "~zod", "refused one", 2_000, parentId = parent, status = "failed"))
        // An hour on, so it heads its own group: the clock sits in the header.
        messages().upsert(msg("~zod/170141184508", "~zod", "in flight", 3_602_000, parentId = parent, status = "pending"))
    }) { _, _ ->
        shows("refused one")
        assertEquals(1, onAllNodesWithContentDescription("Send failed").fetchSemanticsNodes().size)
        onAllNodesWithText("Not sent").assertCountEquals(1)
        assertEquals(1, onAllNodesWithContentDescription("Sending").fetchSemanticsNodes().size)
    }

    // ─── a reply's menu ────────────────────────────────────────────

    // B6-6's other half: a reply's Copy text gives a link its whole
    // address, as the chat's does; the row still shows it cut short.
    @Test
    fun `copy text on a reply gives a link its whole address`() = thread(seed = {
        val url = "https://example.com/articles/2026/10/a-very-long-slug"
        messages().upsert(msg(parent, "~bus", "the question", 1_000))
        messages().upsert(MessageEntity("~bus", "~bus/170141184507", "~bus", 2_000, """[{"inline":["see ",{"link":{"href":"$url","content":"$url"}}]}]""", "/chat", parentId = parent))
    }) { _, _ ->
        menuOf("see example.com/articles…")
        onNodeWithText("Copy text").performClick()
        waitForIdle()
        assertEquals(listOf("see https://example.com/articles/2026/10/a-very-long-slug"), copied.toList())
    }

    /** Opens [text]'s menu by the Message actions button beside it, clicking again if a cold first click is lost. */
    private fun ComposeUiTest.menuOf(text: String) {
        shows(text)
        val opened = { onAllNodesWithText("Copy text").fetchSemanticsNodes().isNotEmpty() }
        for (attempt in 1..3) {
            // The lowest button at or above the words, once the list is
            // still: the nearest could be the next message's (DmChatScreenTest).
            waitForIdle()
            val y = onNodeWithText(text).fetchSemanticsNode().boundsInRoot.center.y
            val buttons = onAllNodesWithContentDescription("Message actions")
            buttons[buttons.fetchSemanticsNodes().indices.filter { buttons[it].fetchSemanticsNode().boundsInRoot.top <= y }
                .maxBy { buttons[it].fetchSemanticsNode().boundsInRoot.top }].performClick()
            if (runCatching { waitUntil(timeoutMillis = 1_500) { opened() } }.isSuccess) return
        }
        waitUntil(timeoutMillis = 1_000) { opened() }
    }

    @Test
    fun `a reply is reacted to from its menu, from the palette or a search`() = thread(seed = {
        messages().upsert(msg(parent, "~bus", "the question", 1_000))
        messages().upsert(msg("~bus/170141184507", "~bus", "an answer", 2_000, parentId = parent))
    }) { ship, _ ->
        menuOf("an answer")
        assertTrue(onAllNodesWithText("Delete").fetchSemanticsNodes().isEmpty(), "not ours to delete in a DM")
        onAllNodesWithText("👍")[0].performClick()
        waitUntil(timeoutMillis = 5_000) { ship.pokesTo("chat").isNotEmpty() }
        assertTrue("170.141.184.507" in ship.pokesTo("chat").single().json.toString())

        menuOf("an answer")
        // The magnifier now opens the full picker sheet, not an inline field.
        onAllNodesWithContentDescription("Browse emojis")[0].performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithText("Search emoji").fetchSemanticsNodes().isNotEmpty()
        }
        onNode(hasSetTextAction() and androidx.compose.ui.test.hasText("Search emoji")).performTextInput("taco")
        onAllNodesWithText("🌮")[0].performClick()
        waitUntil(timeoutMillis = 5_000) { ship.pokesTo("chat").size == 2 }
    }

    // sneagan, 2026-11-07: the reactions were far from the tap, and the
    // menu too full for bigger buttons.
    @Test
    fun `on a phone a reply's menu opens at the finger, the copies a level down`() = thread(touch = true, whom = nest, parentId = "170141184506", seed = {
        messages().upsert(post("170141184506", "~bus", "the question", 1_000))
        messages().upsert(post("170141184507", "~zod", "my answer", 2_000, parentId = "170141184506"))
    }) { ship, _ ->
        // A real pointer, tried again where the words are now if it opened
        // nothing: a list still settling moves them (DmChatScreenTest.tapOpen).
        fun open(): androidx.compose.ui.geometry.Offset {
            shows("my answer")
            repeat(3) {
                waitForIdle()
                val at = onNodeWithText("my answer").fetchSemanticsNode().boundsInWindow.center
                onNodeWithText("my answer").performTouchInput { click(center) }
                if (runCatching { waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Copy").fetchSemanticsNodes().isNotEmpty() } }.isSuccess) return at
            }
            error("tapping the reply opened no menu")
        }
        fun shown(text: String) = onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        val at = open()
        val thumbs = onNodeWithText("👍").fetchSemanticsNode().boundsInWindow
        val near = with(density) { 32.dp.toPx() }
        assertTrue(minOf(kotlin.math.abs(thumbs.top - at.y), kotlin.math.abs(thumbs.bottom - at.y)) < near, "the reactions beside the finger: ${thumbs.top}..${thumbs.bottom} at ${at.y}")
        assertTrue(shown("Edit") && shown("Delete") && !shown("Copy text"), "edit and delete at the top, the copies under Copy")
        onNodeWithText("Copy").performClick()
        shows("Copy as Markdown")
        onNodeWithText("Copy text").performClick()
        waitUntil(timeoutMillis = 5_000) { !shown("Copy text") }
        assertEquals(listOf("my answer"), copied.toList())

        open()
        onAllNodesWithText("👍")[0].performClick()
        waitUntil(timeoutMillis = 5_000) { ship.pokesTo("channels").isNotEmpty() }
        val react = ship.pokesTo("channels").single().json.toString()
        assertTrue("react" in react && "170.141.184.507" in react, react)
    }

    // The chat named who reacted on hover and the thread did not
    // (reported on 1.8.39 desktop): the thread kept its own copy of the chip.
    @Test
    fun `hovering a reaction in a thread names who reacted, as in the chat`() = thread(seed = {
        messages().upsert(msg(parent, "~bus", "the question", 1_000))
        messages().upsert(msg("~bus/170141184507", "~bus", "an answer", 2_000, parentId = parent))
        reactions().upsert(io.nisfeb.talon.data.ReactionEntity("~bus", "~bus/170141184507", "~zod", "🔥"))
        reactions().upsert(io.nisfeb.talon.data.ReactionEntity("~bus", "~bus/170141184507", "~nec", "🔥"))
    }) { _, _ ->
        shows("an answer")
        val chip = onNodeWithText("🔥", substring = true)
        assertTrue(onAllNodesWithText("You and ", substring = true).fetchSemanticsNodes().isEmpty(), "no names until hovered")
        chip.performMouseInput { moveTo(center) }
        mainClock.advanceTimeBy(800)
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("You and ", substring = true).fetchSemanticsNodes().isNotEmpty() }
        chip.performMouseInput { exit() }
    }

    // The thread lacked what the chat's row has: the poster's picture,
    // opening their profile, and a card for a link (sneagan, 2026-11-10:
    // "these should be at parity").
    @Test
    fun `a reply shows its poster's picture, which opens the profile, and its link's card`() = thread(seed = {
        messages().upsert(msg(parent, "~bus", "the question", 1_000))
        // A ship no other test names, so its picture's letters are its own
        // (LN), whatever contact maps ran before this one.
        messages().upsert(msg("~lagrev-nocfep/170141184507", "~lagrev-nocfep", "see urb://~zod/notes", 2_000, parentId = parent))
    }) { _, _ ->
        shows("A page title")
        shows("LN")
        onAllNodesWithText("LN").onFirst().performClick()
        waitUntil(timeoutMillis = 5_000) { profiles.isNotEmpty() }
        assertEquals(listOf("~lagrev-nocfep"), profiles.toList())
    }

    // As the chat's (sneagan, 2026-11-14): the card inside the bubble, above its time.
    @Test
    fun `in bubbles a reply's link card sits inside its bubble, above its time`() = thread(look = ChatLook(bubbles = true), seed = {
        messages().upsert(msg(parent, "~bus", "the question", 3_600_000L * 10))
        messages().upsert(msg("~lagrev-nocfep/170141184507", "~lagrev-nocfep", "see urb://~zod/notes", 3_600_000L * 30 + 60_000 * 17, parentId = parent))
    }) { _, _ ->
        val time = io.nisfeb.talon.util.formatClock(3_600_000L * 30 + 60_000 * 17)
        shows("A page title")
        shows(time)
        waitForIdle()
        val card = onNodeWithText("A page title").fetchSemanticsNode().boundsInRoot
        val foot = onAllNodesWithText(time).onFirst().fetchSemanticsNode().boundsInRoot
        assertTrue(card.bottom <= foot.top, "the card above the bubble's time: card ${card.bottom}, time ${foot.top}")
    }

    @Test
    fun `our own reply is deleted after asking`() = thread(seed = {
        messages().upsert(msg(parent, "~bus", "the question", 1_000))
        messages().upsert(msg("~zod/170141184507", "~zod", "my answer", 2_000, parentId = parent))
    }) { ship, _ ->
        menuOf("my answer")
        onNodeWithText("Delete").performClick()
        shows("Delete message?")
        onNodeWithText("Cancel").performClick()
        assertTrue(ship.pokesTo("chat").isEmpty())
        menuOf("my answer")
        onNodeWithText("Delete").performClick()
        shows("Delete message?")
        onAllNodesWithText("Delete").let { it[it.fetchSemanticsNodes().size - 1] }.performClick()
        waitUntil(timeoutMillis = 5_000) { ship.pokesTo("chat").isNotEmpty() }
        assertTrue("\"del\"" in ship.pokesTo("chat").single().json.toString())
    }

    private val nest = "chat/~bus/general"

    private fun post(id: String, author: String, text: String, sent: Long, parentId: String? = null) =
        MessageEntity(nest, id, author, sent, """[{"inline":["$text"]}]""", "/chat", parentId = parentId)

    @Test
    fun `in a channel, our reply is edited in place`() = thread(whom = nest, parentId = "170141184506", seed = {
        messages().upsert(post("170141184506", "~bus", "the question", 1_000))
        messages().upsert(post("170141184507", "~zod", "first try", 2_000, parentId = "170141184506"))
    }) { ship, _ ->
        menuOf("first try")
        onNodeWithText("Edit").performClick()
        shows("Edit message")
        onAllNodes(hasSetTextAction()).let { it[it.fetchSemanticsNodes().size - 1] }.performTextReplacement("second try")
        onNodeWithText("Save").performClick()
        waitUntil(timeoutMillis = 5_000) { ship.pokesTo("channels").isNotEmpty() }
        val edit = ship.pokesTo("channels").single().json.toString()
        assertTrue("second try" in edit && "170.141.184.507" in edit, edit)
    }

    @Test
    fun `in a channel, someone else's reply is reported to the group's admins`() = thread(whom = nest, parentId = "170141184506", seed = {
        groups().upsertChannelGroups(listOf(io.nisfeb.talon.data.ChannelGroupEntity(nest, "~bus/crew")))
        messages().upsert(post("170141184506", "~bus", "the question", 1_000))
        messages().upsert(post("170141184507", "~nec", "buy my coins", 2_000, parentId = "170141184506"))
    }) { ship, _ ->
        menuOf("buy my coins")
        assertTrue(onAllNodesWithText("Edit").fetchSemanticsNodes().isEmpty())
        onNodeWithText("Report").performClick()
        shows("Report message?")
        onAllNodesWithText("Report").let { it[it.fetchSemanticsNodes().size - 1] }.performClick()
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Reported to the group's admins", substring = true).fetchSemanticsNodes().isNotEmpty() }
        assertTrue(ship.pokesTo("groups").any { "~bus/crew" in it.json.toString() })
    }

    // Offered to everyone in a channel, the node refused it and nothing said why.
    @Test
    fun `in a channel we do not host another's reply offers no delete`() = thread(whom = nest, parentId = "170141184506", seed = {
        groups().upsertChannelGroups(listOf(io.nisfeb.talon.data.ChannelGroupEntity(nest, "~bus/crew")))
        messages().upsert(post("170141184506", "~bus", "the question", 1_000))
        messages().upsert(post("170141184507", "~nec", "their answer", 2_000, parentId = "170141184506"))
    }) { _, _ ->
        menuOf("their answer")
        assertTrue(onAllNodesWithText("Delete").fetchSemanticsNodes().isEmpty())
        assertTrue(onAllNodesWithText("Delete (admin)").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun `in a channel we host another's reply is deleted as an admin`() = thread(whom = "chat/~zod/general", parentId = "170141184506", seed = {
        groups().upsertChannelGroups(listOf(io.nisfeb.talon.data.ChannelGroupEntity("chat/~zod/general", "~zod/crew")))
        messages().upsert(MessageEntity("chat/~zod/general", "170141184506", "~bus", 1_000, """[{"inline":["the question"]}]""", "/chat"))
        messages().upsert(MessageEntity("chat/~zod/general", "170141184507", "~nec", 2_000, """[{"inline":["their answer"]}]""", "/chat", parentId = "170141184506"))
    }) { ship, _ ->
        menuOf("their answer")
        onNodeWithText("Delete (admin)").performClick()
        shows("Delete message?")
        onAllNodesWithText("Delete (admin)").let { it[it.fetchSemanticsNodes().size - 1] }.performClick()
        waitUntil(timeoutMillis = 5_000) { ship.pokesTo("channels").isNotEmpty() }
        assertTrue("\"del\"" in ship.pokesTo("channels").single().json.toString())
    }

    // The repo edits a chat's posts only: Edit on a gallery comment always failed.
    @Test
    fun `our comment on a gallery post offers delete and no edit`() = thread(whom = "heap/~bus/pics", parentId = "170141184506", seed = {
        messages().upsert(MessageEntity("heap/~bus/pics", "170141184506", "~bus", 1_000, """[{"inline":["a picture"]}]""", "/heap"))
        messages().upsert(MessageEntity("heap/~bus/pics", "170141184507", "~zod", 2_000, """[{"inline":["my comment"]}]""", "/heap", parentId = "170141184506"))
    }) { _, _ ->
        menuOf("my comment")
        assertTrue(onAllNodesWithText("Edit").fetchSemanticsNodes().isEmpty())
        onNodeWithText("Delete").assertExists()
    }

    @Test
    fun `a thread's menu has the chat's order, edit, copies, then Report and Delete under their own line`() = thread(whom = nest, parentId = "170141184506", seed = {
        messages().upsert(post("170141184506", "~bus", "the question", 1_000))
        messages().upsert(MessageEntity(nest, "170141184507", "~zod", 2_000, """[{"inline":["our answer"]}]""", "/chat", parentId = "170141184506"))
    }) { _, _ ->
        menuOf("our answer")
        val order = listOf("Edit", "Copy text", "Copy as Markdown", "Delete")
        waitUntil(timeoutMillis = 20_000) { onAllNodesWithText("Delete").fetchSemanticsNodes().isNotEmpty() }
        val tops = order.map { onNodeWithText(it).fetchSemanticsNode().boundsInWindow.top }
        assertEquals(tops.sorted(), tops, "the chat's order: $order")
        val rules = onAllNodesWithTag("menuRule").fetchSemanticsNodes().map { it.boundsInWindow.top }.sorted()
        assertEquals(2, rules.size, "a rule before the copies and one before Delete, no others")
        for (label in order) assertEquals(1, onAllNodes(androidx.compose.ui.test.hasTestTag("menuIcon") and androidx.compose.ui.test.hasAnySibling(androidx.compose.ui.test.hasText(label)), useUnmergedTree = true)
            .fetchSemanticsNodes().size, "$label has no icon")
        assertTrue(rules[0] > onNodeWithText("Edit").fetchSemanticsNode().boundsInWindow.bottom)
        assertTrue(rules[1] > onNodeWithText("Copy as Markdown").fetchSemanticsNode().boundsInWindow.bottom)
        assertTrue(rules[1] < onNodeWithText("Delete").fetchSemanticsNode().boundsInWindow.top)
    }

    @Test
    fun `a thread's reaction row is the same row, on one line, and the React heading is gone`() = thread(whom = nest, parentId = "170141184506", seed = {
        messages().upsert(post("170141184506", "~bus", "the question", 1_000))
        messages().upsert(MessageEntity(nest, "170141184507", "~nec", 2_000, """[{"inline":["their answer"]}]""", "/chat", parentId = "170141184506"))
    }) { _, _ ->
        menuOf("their answer")
        val six = io.nisfeb.talon.ui.ReactionPalette.picker.take(6).map { io.nisfeb.talon.ui.ReactionPalette.display(it.first) }
        waitUntil(timeoutMillis = 20_000) { onAllNodesWithContentDescription("Browse emojis").fetchSemanticsNodes().isNotEmpty() }
        val boxes = six.map { g -> onAllNodesWithText(g).fetchSemanticsNodes().last().boundsInWindow } +
            onAllNodesWithContentDescription("Browse emojis")[0].fetchSemanticsNode().boundsInWindow
        val mid = boxes.map { it.center.y }
        assertTrue(mid.all { kotlin.math.abs(it - mid[0]) <= 1f }, "one line: $mid")
        assertEquals(boxes.map { it.left }.sorted(), boxes.map { it.left }, "browse last")
        assertTrue(onAllNodesWithText("React").fetchSemanticsNodes().isEmpty(), "no heading of its own")
    }

    @Test
    fun `a reply the ship has not taken offers no reaction or edit`() = thread(whom = nest, parentId = "170141184506", seed = {
        messages().upsert(post("170141184506", "~bus", "the question", 1_000))
        messages().upsert(MessageEntity(nest, "local_170141184599", "~zod", 2_000, """[{"inline":["still going"]}]""", "/chat", parentId = "170141184506", status = "failed"))
    }) { _, _ ->
        menuOf("still going")
        assertTrue(onAllNodesWithText("React").fetchSemanticsNodes().isEmpty())
        assertTrue(onAllNodesWithText("Edit").fetchSemanticsNodes().isEmpty())
        assertTrue(onAllNodesWithText("Copy link").fetchSemanticsNodes().isEmpty())
        onNodeWithText("Delete").assertExists()
    }

    @Test
    fun `copy link in a channel thread copies Tlon's reference for both the parent and a reply`() = thread(
        whom = "chat/~darduc-mitfen/v3l8bgc0",
        parentId = "170141184508207337420778996591277113344",
        seed = {
            messages().upsert(MessageEntity("chat/~darduc-mitfen/v3l8bgc0", "170141184508207337420778996591277113344", "~bus", 1_000, """[{"inline":["the question"]}]""", "/chat"))
            messages().upsert(MessageEntity("chat/~darduc-mitfen/v3l8bgc0", "170141184508207337420778996591277113399", "~nec", 2_000, """[{"inline":["a reply worth sharing"]}]""", "/chat", parentId = "170141184508207337420778996591277113344"))
        },
    ) { _, _ ->
        menuOf("a reply worth sharing")
        onNodeWithText("Copy link").performClick()
        waitForIdle()
        menuOf("the question")
        onNodeWithText("Copy link").performClick()
        waitForIdle()
        assertEquals(
            listOf(
                "/1/chan/chat/~darduc-mitfen/v3l8bgc0/msg/170.141.184.508.207.337.420.778.996.591.277.113.344/170.141.184.508.207.337.420.778.996.591.277.113.399",
                "/1/chan/chat/~darduc-mitfen/v3l8bgc0/msg/170.141.184.508.207.337.420.778.996.591.277.113.344",
            ),
            copied.toList(),
        )
    }

    @Test
    fun `copy link on a DM thread reply stays Talon's link with its parent`() = thread(seed = {
        messages().upsert(msg(parent, "~bus", "the question", 1_000))
        messages().upsert(msg("~nec/170141184507", "~nec", "their answer", 2_000, parentId = parent))
    }) { _, _ ->
        menuOf("their answer")
        onNodeWithText("Copy link").performClick()
        waitForIdle()
        assertEquals(
            listOf(io.nisfeb.talon.urbit.TalonLink.forMessage("~bus", "~nec/170141184507", parent)),
            copied.toList(),
        )
    }

    @Test
    fun `on a phone copy link is under Copy on a thread reply`() = thread(touch = true, whom = nest, parentId = "170141184506", seed = {
        messages().upsert(post("170141184506", "~bus", "the question", 1_000))
        messages().upsert(post("170141184507", "~nec", "their answer", 2_000, parentId = "170141184506"))
    }) { _, _ ->
        shows("their answer")
        repeat(3) {
            waitForIdle()
            onNodeWithText("their answer").performTouchInput { click(center) }
            if (runCatching { waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Copy").fetchSemanticsNodes().isNotEmpty() } }.isSuccess) return@repeat
        }
        onNodeWithText("Copy").performClick()
        shows("Copy link")
        onNodeWithText("Copy link").performClick()
        waitForIdle()
        assertEquals(listOf("/1/chan/$nest/msg/170.141.184.506/170.141.184.507"), copied.toList())
    }

    private fun ComposeUiTest.editReply(to: String) {
        menuOf("first try")
        onNodeWithText("Edit").performClick()
        shows("Edit message")
        onAllNodes(hasSetTextAction()).let { it[it.fetchSemanticsNodes().size - 1] }.performTextReplacement(to)
        onNodeWithText("Save").performClick()
    }

    private val ownReply: suspend AppDatabase.() -> Unit = {
        messages().upsert(post("170141184506", "~bus", "the question", 1_000))
        messages().upsert(post("170141184507", "~zod", "first try", 2_000, parentId = "170141184506"))
    }

    // The dialog closed as Save was pressed, and a refused edit lost its words.
    @Test
    fun `an edit the ship refuses stays open with its words and says why`() = thread(whom = nest, parentId = "170141184506", seed = ownReply,
        prepare = { refuse = { if (it.app == "channels") "nope" else null } }) { _, _ ->
        editReply("second try")
        shows("Couldn't save the edit: the node refused it (nope).")
        onNodeWithText("Edit message").assertExists()
        val box = onAllNodes(hasSetTextAction()).let { it[it.fetchSemanticsNodes().size - 1] }.fetchSemanticsNode()
            .config[androidx.compose.ui.semantics.SemanticsProperties.EditableText].text
        assertEquals("second try", box)
    }

    @Test
    fun `an edit on its way says saving and closes once the ship has it`() = thread(whom = nest, parentId = "170141184506", seed = ownReply,
        prepare = { holdPoke = 1_500 }) { ship, _ ->
        editReply("second try")
        shows("Saving…")
        waitUntil(timeoutMillis = 10_000) { onAllNodesWithText("Edit message").fetchSemanticsNodes().isEmpty() }
        assertTrue("second try" in ship.pokesTo("channels").single().json.toString())
    }

    // The chat says a vote did not go; the thread, where a poll can be the parent, said nothing.
    @Test
    fun `a vote the ship refuses is said in the thread`() {
        val poll = formatPollMessage(Poll("Where to?", listOf("Park", "Pool")))
        val content = kotlinx.serialization.json.JsonArray(listOf(kotlinx.serialization.json.buildJsonObject {
            put("inline", kotlinx.serialization.json.buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive(poll)) })
        })).toString()
        thread(
            seed = { messages().upsert(MessageEntity("~bus", parent, "~bus", 1_000, content, "/chat")) },
            prepare = { refuse = { if ("react" in it.json.toString()) "nope" else null } },
        ) { ship, _ ->
            shows("Pool")
            onNodeWithText("Pool").performClick()
            waitUntil(timeoutMillis = 5_000) { ship.attempted.any { "react" in it.json.toString() } }
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("vote failed: the node refused it", substring = true).fetchSemanticsNodes().isNotEmpty() }
        }
    }
}
