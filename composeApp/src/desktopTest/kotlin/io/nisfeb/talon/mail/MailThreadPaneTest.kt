package io.nisfeb.talon.mail

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.v2.runComposeUiTest
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteReadChannel
import io.nisfeb.talon.ui.ContactMap
import io.nisfeb.talon.ui.screens.MailThreadPane
import io.nisfeb.talon.ui.screens.sizeLabel
import io.nisfeb.talon.ui.screens.unreadableThreadLine
import io.nisfeb.talon.ui.theme.TalonTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import androidx.compose.ui.test.onAllNodesWithText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The reader. The claims here are the ones the tree exists for: what a
 * reply would carry is stated, it changes when the selection changes,
 * and a forged copy says so and cannot be selected to answer.
 */
class MailThreadPaneTest {

    /** A root with two replies, so the thread branches. */
    private val branching = """
        {"id":"0vt","participants":["~zod","~nec"],"last":40,"unreadable":0,
         "archived":false,"labels":[],"messages":[
          {"id":"0vroot","from":"~zod","to":["~nec"],"subject":"Plans",
           "body":"the root","sent":10,"prev":null,"verdict":"verified","read":true},
          {"id":"0vmine","from":"~nec","to":["~zod"],"subject":"Plans",
           "body":"my branch","sent":20,"prev":"0vroot","verdict":"verified","read":true},
          {"id":"0vtheirs","from":"~zod","to":["~nec"],"subject":"Plans",
           "body":"their branch","sent":30,"prev":"0vroot","verdict":"verified","read":true}]}
    """.trimIndent()

    private fun repoServing(body: String): MailRepo {
        val http = HttpClient(
            MockEngine {
                respond(
                    ByteReadChannel(body),
                    HttpStatusCode.OK,
                    headersOf("Content-Type", "application/json"),
                )
            },
        )
        return MailRepo(http, CoroutineScope(SupervisorJob()), pollIntervalMs = 60 * 60 * 1000L)
            .also { it.attach("https://ship.example") }
    }

    // The line "N signed messages travel with a reply from here." is gone from the
    // thread pane: the composer says it beside the thing it warns about. What
    // travels is still counted, and still what the tree lights.
    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `a reply from the thread still carries what the tree lights`() = runComposeUiTest {
        val repo = repoServing(branching)
        val asked = mutableListOf<io.nisfeb.talon.ui.screens.MailIntent>()
        setContent {
            TalonTheme(darkTheme = false) {
                MailThreadPane(
                    repo = repo,
                    threadId = "0vt",
                    contacts = ContactMap.EMPTY,
                    ourShip = "~nec",
                    onCompose = { asked += it },
                )
            }
        }
        waitUntil(timeoutMillis = 5_000) {
            runCatching { onNodeWithText("the root").assertIsDisplayed(); true }.getOrDefault(false)
        }
        assertTrue(onAllNodesWithText("signed messages travel", substring = true).fetchSemanticsNodes().isEmpty())
        assertTrue(onAllNodesWithText("signed message travels", substring = true).fetchSemanticsNodes().isEmpty())
        // The default is the newest honest message: the root and that branch.
        onNodeWithText("Reply").performClick()
        assertEquals(2, asked.last().travels, "the root and its branch")
        // Selecting the root narrows what travels to the root alone.
        onNodeWithText("the root").performClick()
        waitUntil(timeoutMillis = 5_000) {
            runCatching { onNodeWithText("Reply").performClick(); asked.size == 2 }.getOrDefault(false)
        }
        assertEquals(1, asked.last().travels, "the root alone")
    }

    // Reply and Forward were drawn twice on the message being read: as icons on its
    // header and as buttons under it.
    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `the selected message has Reply and Forward once, and the others keep their icons`() = runComposeUiTest {
        val repo = repoServing(branching)
        setContent {
            TalonTheme(darkTheme = false) {
                MailThreadPane(repo = repo, threadId = "0vt", contacts = ContactMap.EMPTY, ourShip = "~nec", onCompose = {})
            }
        }
        waitUntil(timeoutMillis = 5_000) {
            runCatching { onNodeWithText("the root").assertIsDisplayed(); true }.getOrDefault(false)
        }
        for (word in listOf("Reply", "Forward")) {
            assertEquals(1, onAllNodesWithText(word).fetchSemanticsNodes().size, "$word: the selected message's one button")
            assertEquals(2, onAllNodesWithContentDescription(word).fetchSemanticsNodes().size, "$word: an icon on each of the other two")
        }
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `a forged copy says why it cannot be answered`() = runComposeUiTest {
        val repo = repoServing(
            """{"id":"0vt","participants":["~zod"],"last":10,"unreadable":0,
                "archived":false,"labels":[],"messages":[
                 {"id":"0vf","from":"~zod","subject":"Invoice","body":"pay me",
                  "sent":10,"prev":null,"verdict":"forged","read":true}]}""",
        )
        setContent {
            TalonTheme(darkTheme = false) {
                MailThreadPane(
                    repo = repo,
                    threadId = "0vt",
                    contacts = ContactMap.EMPTY,
                    ourShip = "~nec",
                    onCompose = {},
                )
            }
        }
        waitUntil(timeoutMillis = 5_000) {
            runCatching { onNodeWithText("FORGED").assertIsDisplayed(); true }.getOrDefault(false)
        }
        onNodeWithText(
            "A copy of this message failed its signature. It is kept as " +
                "evidence and cannot be answered.",
        ).assertIsDisplayed()
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `a body that asked for another format is shown as plain text and says so`() =
        runComposeUiTest {
            val repo = repoServing(
                """{"id":"0vt","participants":["~zod"],"last":10,"unreadable":0,
                    "archived":false,"labels":[],"messages":[
                     {"id":"0vh","from":"~zod","subject":"Hi","body":"<b>bold</b>",
                      "body-mime":"text/html","sent":10,"prev":null,
                      "verdict":"verified","read":true}]}""",
            )
            setContent {
                TalonTheme(darkTheme = false) {
                    MailThreadPane(
                    repo = repo,
                    threadId = "0vt",
                    contacts = ContactMap.EMPTY,
                    ourShip = "~nec",
                    onCompose = {},
                )
                }
            }
            waitUntil(timeoutMillis = 5_000) {
                runCatching {
                    onNodeWithText("Shown as plain text; this message asked for text/html.")
                        .assertIsDisplayed()
                    true
                }.getOrDefault(false)
            }
            // The markup is text, not markup: it is rendered verbatim.
            onNodeWithText("<b>bold</b>").assertIsDisplayed()
        }

    @Test
    fun `sizes and unreadable counts read as sentences`() {
        assertEquals("unknown size", sizeLabel(0))
        assertEquals("512 B", sizeLabel(512))
        assertEquals("2.0 KB", sizeLabel(2048))
        assertTrue(unreadableThreadLine(1).startsWith("1 copy here is"))
        assertTrue(unreadableThreadLine(3).startsWith("3 copies here are"))
    }

    // Writing a reply puts the composer where the reader was, and the
    // reader came back from it as a list, not the tree it was left in.
    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `the tree is still shown when the reader comes back from a reply`() = runComposeUiTest {
        val repo = repoServing(branching)
        var reading by androidx.compose.runtime.mutableStateOf(true)
        setContent {
            TalonTheme(darkTheme = false) {
                if (reading) {
                    MailThreadPane(
                        repo = repo,
                        threadId = "0vt",
                        contacts = ContactMap.EMPTY,
                        ourShip = "~nec",
                        onCompose = {},
                    )
                }
            }
        }
        waitUntil(timeoutMillis = 5_000) {
            runCatching { onNodeWithText("Tree").assertIsDisplayed(); true }.getOrDefault(false)
        }
        onNodeWithText("Tree").performClick()
        waitForIdle()
        onNodeWithText("Tree").assertIsSelected()
        reading = false // the composer takes its place
        waitForIdle()
        reading = true // sent, and back to the thread
        waitUntil(timeoutMillis = 5_000) {
            runCatching { onNodeWithText("Tree").assertIsDisplayed(); true }.getOrDefault(false)
        }
        onNodeWithText("Tree").assertIsSelected()
    }

    // By the time the thread shows, the ship has marked it read. What was
    // new when it opened stays marked under a New line, and what had been
    // read already folds to its header, in a thread long enough to fold.
    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `what was new when the thread opened is marked, and what was read folds`() = runComposeUiTest {
        val repo = repoServing(
            """
            {"id":"0vt","participants":["~zod","~nec"],"last":30,"unreadable":0,
             "archived":false,"labels":[],"messages":[
              {"id":"0va","from":"~zod","to":["~nec"],"subject":"Plans",
               "body":"first line\nsecond line","sent":10,"prev":null,"verdict":"verified","read":true},
              {"id":"0vb","from":"~nec","to":["~zod"],"subject":"Plans",
               "body":"a reply","sent":20,"prev":"0va","verdict":"verified","read":true},
              {"id":"0vc","from":"~zod","to":["~nec"],"subject":"Plans",
               "body":"the news","sent":30,"prev":"0vb","verdict":"verified","read":false}]}
            """.trimIndent(),
        )
        setContent {
            TalonTheme(darkTheme = false) {
                MailThreadPane(repo = repo, threadId = "0vt", contacts = ContactMap.EMPTY, ourShip = "~nec", onCompose = {})
            }
        }
        waitUntil(timeoutMillis = 5_000) {
            runCatching { onNodeWithText("New").assertIsDisplayed(); true }.getOrDefault(false)
        }
        onNodeWithText("the news").assertIsDisplayed()
        // Folded: its two lines as one, which only the header line shows.
        onNodeWithText("first line second line").assertIsDisplayed()
    }

    // Auspex 15 keeps a card the owner closed, on every client: one the
    // ship holds closed opens closed here, and opening or closing one by
    // hand tells the ship, with the thread named.
    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `a message closed on another client opens closed, and a close or open here is kept`() = runComposeUiTest {
        val posts = java.util.concurrent.CopyOnWriteArrayList<String>()
        val http = HttpClient(
            MockEngine { req ->
                if (req.method == io.ktor.http.HttpMethod.Post) {
                    posts += req.url.encodedPath + " " + (req.body as io.ktor.http.content.TextContent).text
                }
                val body = if ("/api/thread/" in req.url.encodedPath) """
                    {"id":"0vt","participants":["~bus","~nec"],"last":20,"unreadable":0,
                     "archived":false,"labels":[],"folded":["0va"],"messages":[
                      {"id":"0va","from":"~bus","to":["~nec"],"subject":"Plans",
                       "body":"first line\nsecond line","sent":10,"prev":null,"verdict":"verified","read":true},
                      {"id":"0vb","from":"~nec","to":["~bus"],"subject":"Plans",
                       "body":"a reply","sent":20,"prev":"0va","verdict":"verified","read":true}]}
                """.trimIndent() else """{"ok":true,"threads":[]}"""
                respond(ByteReadChannel(body), HttpStatusCode.OK, headersOf("Content-Type", "application/json"))
            },
        )
        val repo = MailRepo(http, CoroutineScope(SupervisorJob()), pollIntervalMs = 60 * 60 * 1000L)
            .also { it.attach("https://ship.example") }
        setContent {
            TalonTheme(darkTheme = false) {
                MailThreadPane(repo = repo, threadId = "0vt", contacts = ContactMap.EMPTY, ourShip = "~nec", onCompose = {})
            }
        }
        // Two messages, which Talon would show open: the ship's fold wins.
        waitUntil(timeoutMillis = 5_000) {
            runCatching { onNodeWithText("first line second line").assertIsDisplayed(); true }.getOrDefault(false)
        }
        onNodeWithText("~bus").performClick()
        waitUntil(timeoutMillis = 5_000) { posts.any { "/api/unfold" in it } }
        assertEquals(listOf("""/apps/auspex/api/unfold {"thread-id":"0vt","msg-ids":["0va"]}"""), posts.filter { "fold" in it })
        onNodeWithText("~bus").performClick()
        waitUntil(timeoutMillis = 5_000) { posts.any { it.startsWith("/apps/auspex/api/fold") } }
        // And it stays closed: on desktop the card's own click watcher saw
        // the name's click too, and opened the card again straight after.
        waitForIdle()
        onNodeWithText("first line second line").assertIsDisplayed()
        assertEquals(
            listOf(
                """/apps/auspex/api/unfold {"thread-id":"0vt","msg-ids":["0va"]}""",
                """/apps/auspex/api/fold {"thread-id":"0vt","msg-ids":["0va"]}""",
            ),
            posts.filter { "fold" in it },
        )
        // The other card was never closed by hand, so nothing was said of it.
        assertTrue(posts.none { "0vb" in it && "fold" in it }, "$posts")
    }

    /** ~bus was on the root, and taken off the reply to it. */
    private val takenOff = """
        {"id":"0vt","participants":["~zod","~nec","~bus"],"last":20,"unreadable":0,
         "archived":false,"labels":[],"messages":[
          {"id":"0vroot","from":"~zod","to":["~nec","~bus"],"subject":"Plans",
           "body":"the root","sent":10,"prev":null,"verdict":"verified","read":true},
          {"id":"0vnobus","from":"~nec","to":["~zod"],"subject":"Plans",
           "body":"without bus","sent":20,"prev":"0vroot","verdict":"verified","read":true}]}
    """.trimIndent()

    // A reply was addressed to everyone the thread had ever held, so
    // someone taken off a message was back on every reply after it.
    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `someone taken off a message is not on a reply to it`() = runComposeUiTest {
        val repo = repoServing(takenOff)
        val asked = mutableListOf<io.nisfeb.talon.ui.screens.MailIntent>()
        setContent {
            TalonTheme(darkTheme = false) {
                MailThreadPane(repo = repo, threadId = "0vt", contacts = ContactMap.EMPTY, ourShip = "~nec", onCompose = { asked += it })
            }
        }
        waitUntil(timeoutMillis = 5_000) {
            runCatching { onNodeWithText("without bus").assertIsDisplayed(); true }.getOrDefault(false)
        }
        // An icon on every message but the one read, whose button is text.
        val replies = onAllNodes(hasContentDescription("Reply") or hasText("Reply"))
        (0 until replies.fetchSemanticsNodes().size).forEach { replies[it].performClick() }
        val to = asked.associate { it.prev to it.to }
        assertEquals(listOf("~zod"), to["0vnobus"], "~bus was taken off it")
        assertEquals(listOf("~zod", "~bus"), to["0vroot"], "the root still went to ~bus")
    }

    // A subject changed in a reply read one way in the list (the ship draws
    // the row from the newest honest message) and another at the top of
    // the thread (the first message's). A reply took the old one back.
    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `the thread is headed as its row is, and a reply takes the subject it answers`() = runComposeUiTest {
        val repo = repoServing(
            """{"id":"0vt","participants":["~zod","~nec"],"last":30,"unreadable":0,
                "archived":false,"labels":[],"messages":[
                {"id":"0va","from":"~zod","to":["~nec"],"subject":"Plans","body":"first","sent":10,"prev":null,"verdict":"verified","read":true},
                {"id":"0vb","from":"~nec","to":["~zod"],"subject":"Plans, now Friday","body":"second","sent":20,"prev":"0va","verdict":"verified","read":true},
                {"id":"0vc","from":"~zod","to":["~nec"],"subject":"Click here","body":"forged","sent":30,"prev":"0vb","verdict":"forged","read":true}]}""",
        )
        val intents = mutableListOf<io.nisfeb.talon.ui.screens.MailIntent>()
        setContent {
            TalonTheme(darkTheme = false) {
                MailThreadPane(repo = repo, threadId = "0vt", contacts = ContactMap.EMPTY, ourShip = "~zod", onCompose = { intents += it })
            }
        }
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Plans, now Friday").fetchSemanticsNodes().isNotEmpty() }
        assertTrue(onAllNodesWithText("Plans").fetchSemanticsNodes().isEmpty(), "the first subject does not head it")
        assertTrue(onAllNodesWithText("Click here").fetchSemanticsNodes().isEmpty(), "nor a forged one")
        onAllNodes(hasContentDescription("Reply") or hasText("Reply"))[0].performClick()
        waitUntil(timeoutMillis = 5_000) { intents.isNotEmpty() }
        assertEquals("Re: Plans", intents.last().subject, "the first message answered keeps its own subject")
        // The button under the message read may be below the fold.
        onNode(androidx.compose.ui.test.hasScrollToNodeAction()).performScrollToNode(hasText("Reply"))
        onAllNodes(hasContentDescription("Reply") or hasText("Reply"))[1].performClick()
        waitUntil(timeoutMillis = 5_000) { intents.size == 2 }
        assertEquals("Re: Plans, now Friday", intents.last().subject)
    }

    // A long list of names pushed the thread down the screen.
    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `a long list of people folds, opens on its count, and folds back`() = runComposeUiTest {
        val ships = listOf("~zod", "~nec", "~bud", "~wes", "~sev", "~per", "~sut", "~let", "~ful")
        val repo = repoServing(
            """{"id":"0vt","participants":[${ships.joinToString { "\"$it\"" }}],"last":10,"unreadable":0,
                "archived":false,"labels":[],"messages":[
                {"id":"0va","from":"~zod","to":["~nec"],"subject":"Party","body":"all of you","sent":10,"prev":null,"verdict":"verified","read":true}]}""",
        )
        setContent {
            TalonTheme(darkTheme = false) {
                MailThreadPane(repo = repo, threadId = "0vt", contacts = ContactMap.EMPTY, ourShip = "~zod", onCompose = {})
            }
        }
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("and 4 more", substring = true).fetchSemanticsNodes().isNotEmpty() }
        assertTrue(onAllNodesWithText("~ful", substring = true).fetchSemanticsNodes().isEmpty(), "folded away")
        onNodeWithText("and 4 more", substring = true).performClick()
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("~ful", substring = true).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithText("Show fewer", substring = true).performClick()
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("~ful", substring = true).fetchSemanticsNodes().isEmpty() }
    }

    // A thread that failed to load with no copy kept was shown as deleted.
    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `a thread the node did not answer for says so and is read again, not called gone`() = runComposeUiTest {
        var down = true
        val http = HttpClient(MockEngine { req ->
            if (down) respond(NGINX_502, HttpStatusCode.BadGateway, headersOf("Content-Type", "text/html"))
            else respond(ByteReadChannel(branching), HttpStatusCode.OK, headersOf("Content-Type", "application/json"))
        })
        val repo = MailRepo(http, CoroutineScope(SupervisorJob()), pollIntervalMs = 60 * 60 * 1000L).also { it.attach("https://ship.example") }
        setContent {
            TalonTheme(darkTheme = false) {
                MailThreadPane(repo = repo, threadId = "0vt", contacts = ContactMap.EMPTY, ourShip = "~nec", onCompose = {})
            }
        }
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("This thread could not be read", substring = true).fetchSemanticsNodes().isNotEmpty() }
        assertTrue(onAllNodesWithText("isn't answering", substring = true).fetchSemanticsNodes().isNotEmpty())
        assertTrue(onAllNodesWithText("no longer on the ship", substring = true).fetchSemanticsNodes().isEmpty(), "not called gone")
        down = false
        onNodeWithText("Try again").performClick()
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("the root").fetchSemanticsNodes().isNotEmpty() }
    }

    // Filed with the reader's times, a note kept for good went on saying
    // a message came five minutes ago.
    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `a thread filed to Lattice carries when each message was sent, not how long ago`() = runComposeUiTest {
        val sent = System.currentTimeMillis() - 5 * 60_000L
        val filed = java.util.concurrent.CopyOnWriteArrayList<String>()
        val one = """{"id":"0vt","participants":["~zod","~nec"],"last":$sent,"unreadable":0,"archived":false,"labels":[],"messages":[
            {"id":"0vroot","from":"~zod","to":["~nec"],"subject":"Plans","body":"the root","sent":$sent,"prev":null,"verdict":"verified","read":true}]}"""
        val http = HttpClient(MockEngine { req ->
            val path = req.url.encodedPath
            when {
                path.endsWith("/apps/lattice/save") -> {
                    filed += (req.body as io.ktor.http.content.TextContent).text
                    respond("", HttpStatusCode.OK)
                }
                path.endsWith("/api/whoami") -> respond("""{"ship":"~nec"}""", HttpStatusCode.OK, headersOf("Content-Type", "application/json"))
                path.endsWith("/api/inbox") -> respond("""{"total":0,"offset":0,"limit":50,"view":"inbox","threads":[]}""", HttpStatusCode.OK, headersOf("Content-Type", "application/json"))
                else -> respond(ByteReadChannel(one), HttpStatusCode.OK, headersOf("Content-Type", "application/json"))
            }
        })
        val repo = MailRepo(http, CoroutineScope(SupervisorJob()), pollIntervalMs = 60 * 60 * 1000L).also { it.attach("https://ship.example") }
        setContent {
            TalonTheme(darkTheme = false) {
                MailThreadPane(repo = repo, threadId = "0vt", contacts = ContactMap.EMPTY, ourShip = "~nec", onCompose = {})
            }
        }
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("the root").fetchSemanticsNodes().isNotEmpty() && repo.ourShip != null }
        onAllNodesWithContentDescription("Thread actions")[0].performClick()
        onNodeWithText("File to Lattice").performClick()
        waitUntil(timeoutMillis = 5_000) { filed.isNotEmpty() }
        val note = filed.single()
        assertTrue(io.nisfeb.talon.ui.screens.filedAt(sent) in note, note)
        assertTrue(io.nisfeb.talon.ui.shortRelativeTime(sent, System.currentTimeMillis()) !in note, note)
    }
}
