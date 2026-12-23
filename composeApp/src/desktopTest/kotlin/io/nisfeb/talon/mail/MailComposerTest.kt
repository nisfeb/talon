package io.nisfeb.talon.mail

import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.v2.runComposeUiTest
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteReadChannel
import io.nisfeb.talon.ui.screens.MailComposer
import io.nisfeb.talon.ui.screens.MailIntent
import io.nisfeb.talon.ui.theme.TalonTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Writing one message. The claim worth pinning hardest is the
 * disclosure: a forward tells the writer how much travels, and to
 * people who have not seen it, BEFORE they choose who that is.
 */
class MailComposerTest {

    // The repo's own poller asks at the same time the test does, and a
    // plain list throws when one thread walks it while another adds.
    private val seen = java.util.concurrent.CopyOnWriteArrayList<HttpRequestData>()

    /** A ship that takes everything. [draftsListed] is what its drafts list says. */
    private fun repo(
        draftsListed: () -> String = { "[]" },
        lists: String = "[]",
        /** What the ship says to a send; it takes it by default. */
        sendAnswer: Pair<HttpStatusCode, String>? = null,
        /** Thread 0vt, where a test has one. */
        thread: String? = null,
        /** The ship is down for a draft: the web server in front of it answers with its 502. */
        draftDown: Boolean = false,
    ): MailRepo {
        val http = HttpClient(
            MockEngine { req ->
                seen += req
                val path = req.url.encodedPath
                val (status, body) = when {
                    path.endsWith("/api/draft") && draftDown -> HttpStatusCode.BadGateway to NGINX_502
                    path.endsWith("/api/send") && sendAnswer != null -> sendAnswer
                    path.endsWith("/api/thread/0vt") && thread != null -> HttpStatusCode.OK to thread
                    path.endsWith("/api/drafts") -> HttpStatusCode.OK to draftsListed()
                    path.endsWith("/api/lists") -> HttpStatusCode.OK to lists
                    else -> HttpStatusCode.OK to """{"ok":true,"threads":[]}"""
                }
                respond(
                    ByteReadChannel(body),
                    status,
                    headersOf("Content-Type", "application/json"),
                )
            },
        )
        return MailRepo(http, CoroutineScope(SupervisorJob()), pollIntervalMs = 60 * 60 * 1000L)
            .also { it.attach("https://ship.example") }
    }

    /** The last draft saved. */
    private fun draftBody() = Json.parseToJsonElement(
        (seen.last { it.url.encodedPath.endsWith("/api/draft") }.body as TextContent).text,
    ).jsonObject

    private fun sentBody() = Json.parseToJsonElement(
        (seen.last { it.url.encodedPath.endsWith("/api/send") }.body as TextContent).text,
    ).jsonObject

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `a forward warns what travels, and to whom, before recipients are chosen`() =
        runComposeUiTest {
            setContent {
                TalonTheme(darkTheme = false) {
                    MailComposer(
                        repo = repo(),
                        intent = MailIntent(
                            prev = "0vparent",
                            to = emptyList(),
                            subject = "Plans",
                            travels = 3,
                            forwarding = true,
                        ),
                        onSent = {},
                        onCancel = {},
                    )
                }
            }
            onNodeWithText("3 signed messages travel to people who have not seen them.")
                .assertIsDisplayed()
        }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `a reply names its parent and keeps the conversation's recipients`() = runComposeUiTest {
        var sent = false
        setContent {
            TalonTheme(darkTheme = false) {
                MailComposer(
                    repo = repo(),
                    intent = MailIntent(
                        prev = "0vparent",
                        to = listOf("~zod"),
                        subject = "Plans",
                        travels = 2,
                    ),
                    onSent = { sent = true },
                    onCancel = {},
                )
            }
        }
        onNodeWithText("~zod").assertIsDisplayed()
        onNodeWithText("Message").performTextInput("answering")
        onNodeWithText("Send").performClick()
        // Closed at Send; the message goes on behind it.
        waitUntil(timeoutMillis = 5_000) { sent && seen.any { it.url.encodedPath.endsWith("/api/send") } }

        // One send path since auspex 14: the send route, then the draft
        // it was saved as dropped.
        val body = sentBody()
        assertEquals("0vparent", body["prev"]!!.jsonPrimitive.content)
        assertEquals(
            listOf("~zod"),
            body["to"]!!.jsonArray.map { it.jsonPrimitive.content },
        )
        assertEquals("answering", body["body"]!!.jsonPrimitive.content)
        waitUntil(timeoutMillis = 5_000) { seen.any { it.url.encodedPath.endsWith("/api/draft-delete") } }
        val dropped = seen.last { it.url.encodedPath.endsWith("/api/draft-delete") }
        assertEquals(
            draftBody()["id"]!!.jsonPrimitive.content,
            Json.parseToJsonElement((dropped.body as TextContent).text).jsonObject["id"]!!.jsonPrimitive.content,
            "the draft that was saved is the one dropped",
        )
        assertTrue(seen.none { it.url.encodedPath.endsWith("/api/draft-send") }, "a route auspex 14 no longer has")
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `a name that is not a ship is refused by name rather than dropped`() = runComposeUiTest {
        setContent {
            TalonTheme(darkTheme = false) {
                MailComposer(
                    repo = repo(),
                    intent = MailIntent(),
                    onSent = {},
                    onCancel = {},
                )
            }
        }
        // The button is gone: a trailing space finishes the names, and Enter says which was wrong.
        onAllNodes(hasSetTextAction())[0].performTextInput("~zod nonsense ")
        onAllNodes(hasSetTextAction())[0].performImeAction()
        onNodeWithText("Not an address: nonsense").assertIsDisplayed()
        // The good one still landed.
        onNodeWithText("~zod").assertIsDisplayed()
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `closing with something written keeps it as a draft`() = runComposeUiTest {
        var closed = false
        // Closing takes the composer off the screen, as both shells do
        // by clearing what is being composed. The save is the dispose's,
        // so that the button itself need not wait for the ship.
        val showing = androidx.compose.runtime.mutableStateOf(true)
        setContent {
            TalonTheme(darkTheme = false) {
                if (showing.value) {
                    MailComposer(
                        repo = repo(),
                        intent = MailIntent(),
                        onSent = {},
                        onCancel = { closed = true; showing.value = false },
                    )
                }
            }
        }
        onNodeWithText("Message").performTextInput("half a thought")
        onNodeWithContentDescription("Close").performClick()
        waitUntil(timeoutMillis = 5_000) { closed }
        waitUntil(timeoutMillis = 5_000) { seen.any { it.url.encodedPath.endsWith("/api/draft") } }
        val saved = seen.last { it.url.encodedPath.endsWith("/api/draft") }
        val body = Json.parseToJsonElement((saved.body as TextContent).text).jsonObject
        assertEquals("half a thought", body["body"]!!.jsonPrimitive.content)
        assertTrue(
            body["id"]!!.jsonPrimitive.content.startsWith("0v"),
            "the client mints the id, because the route answers before the writer applies",
        )
    }

    // A reply's recipients sit in the To field rather than in chips
    // beside it, so nothing has committed them when the composer goes
    // away. The draft that is kept has to read them off the field.
    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `a reply left half written keeps who it was going to`() = runComposeUiTest {
        var closed = false
        val showing = androidx.compose.runtime.mutableStateOf(true)
        setContent {
            TalonTheme(darkTheme = false) {
                if (showing.value) {
                    MailComposer(
                        repo = repo(),
                        intent = MailIntent(prev = "0vparent", to = listOf("~zod"), subject = "Plans"),
                        onSent = {},
                        onCancel = { closed = true; showing.value = false },
                    )
                }
            }
        }
        onNodeWithText("Message").performTextInput("later")
        onNodeWithContentDescription("Close").performClick()
        waitUntil(timeoutMillis = 5_000) { closed }
        waitUntil(timeoutMillis = 5_000) { seen.any { it.url.encodedPath.endsWith("/api/draft") } }
        val saved = seen.last { it.url.encodedPath.endsWith("/api/draft") }
        val body = Json.parseToJsonElement((saved.body as TextContent).text).jsonObject
        assertEquals(
            listOf("~zod"),
            body["to"]!!.jsonArray.map { it.jsonPrimitive.content },
            "the reply was addressed before a word of it was written",
        )
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `closing an empty composer writes nothing`() = runComposeUiTest {
        var closed = false
        setContent {
            TalonTheme(darkTheme = false) {
                MailComposer(
                    repo = repo(),
                    intent = MailIntent(),
                    onSent = {},
                    onCancel = { closed = true },
                )
            }
        }
        onNodeWithContentDescription("Close").performClick()
        waitUntil(timeoutMillis = 5_000) { closed }
        assertTrue(seen.none { it.url.encodedPath.endsWith("/api/draft") })
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `a message with nobody to send it to does not go`() = runComposeUiTest {
        setContent {
            TalonTheme(darkTheme = false) {
                MailComposer(
                    repo = repo(),
                    intent = MailIntent(),
                    onSent = {},
                    onCancel = {},
                )
            }
        }
        onNodeWithText("Message").performTextInput("hello")
        onNodeWithText("Send").performClick()
        onNodeWithText("Say who this is going to.").assertIsDisplayed()
        assertTrue(seen.none { it.url.encodedPath.endsWith("/api/send") })
    }

    /** The last save the composer asked the ship for, or null. */
    private fun savedDraft() = seen.lastOrNull { it.url.encodedPath.endsWith("/api/draft") }
        ?.let { Json.parseToJsonElement((it.body as TextContent).text).jsonObject }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `leaving the composer by any route keeps what was written`() = runComposeUiTest {
        val r = repo()
        // Compose state, so that clearing it really does take the
        // composer out of composition.
        val showing = androidx.compose.runtime.mutableStateOf(true)
        setContent {
            TalonTheme(darkTheme = false) {
                if (showing.value) {
                    MailComposer(
                        repo = r,
                        intent = MailIntent(to = listOf("~zod")),
                        onSent = {},
                        onCancel = {},
                    )
                }
            }
        }
        onNodeWithText("Message").performTextInput("half a thought")
        waitForIdle()
        // Switching section takes the composer out of composition: no
        // back button, no cancel, the way mail to chat does it.
        showing.value = false
        waitForIdle()
        waitUntil(timeoutMillis = 5_000) { savedDraft() != null }
        assertEquals("half a thought", savedDraft()?.get("body")?.jsonPrimitive?.content)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `what was typed survives the screen being rebuilt`() = runComposeUiTest {
        val r = repo()
        // One intent, two mountings: a window crossing a layout width,
        // a rail tab, a section switch all do this, and every remember
        // in the composer dies in between.
        val intent = MailIntent(to = listOf("~zod"))
        val wide = androidx.compose.runtime.mutableStateOf(false)
        setContent {
            TalonTheme(darkTheme = false) {
                if (wide.value) {
                    androidx.compose.foundation.layout.Box {
                        MailComposer(repo = r, intent = intent, onSent = {}, onCancel = {})
                    }
                } else {
                    MailComposer(repo = r, intent = intent, onSent = {}, onCancel = {})
                }
            }
        }
        onNodeWithText("Message").performTextInput("half a thought")
        onNodeWithText("Subject").performTextInput("Plans")
        waitForIdle()
        wide.value = true
        waitForIdle()
        onNodeWithText("half a thought").assertIsDisplayed()
        onNodeWithText("Plans").assertIsDisplayed()
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `a reply whose thread is not known says what it carries anyway`() = runComposeUiTest {
        setContent {
            TalonTheme(darkTheme = false) {
                MailComposer(
                    repo = repo(),
                    // A draft, as it comes back from the ship: it says
                    // what it answers and nothing about how much of the
                    // conversation goes with it.
                    intent = MailIntent(prev = "0vparent", draftId = "0vdraft", to = listOf("~bus")),
                    onSent = {},
                    onCancel = {},
                )
            }
        }
        waitForIdle()
        onNodeWithText("This reply carries the conversation it answers to whoever you name.")
            .assertIsDisplayed()
    }

    // A recipient is a name to tap for their card and a cross to take
    // them off. A tap used to take them off, which nothing said.
    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `a tap on a recipient opens their card, and only the cross removes them`() = runComposeUiTest {
        var opened: String? = null
        setContent {
            TalonTheme(darkTheme = false) {
                androidx.compose.runtime.CompositionLocalProvider(
                    io.nisfeb.talon.ui.LocalOpenProfile provides { ship: String -> opened = ship },
                ) {
                    MailComposer(
                        repo = repo(),
                        intent = MailIntent(prev = null, to = emptyList(), subject = "Hi"),
                        onSent = {},
                        onCancel = {},
                    )
                }
            }
        }
        onNodeWithText("To").performTextInput("~zod ")
        waitForIdle()
        onNodeWithText("~zod").performClick()
        waitForIdle()
        assertEquals("~zod", opened, "the card was asked for")
        onNodeWithText("~zod").assertIsDisplayed()
        onNodeWithContentDescription("Remove ~zod").performClick()
        waitForIdle()
        assertTrue(onAllNodesWithText("~zod").fetchSemanticsNodes().isEmpty(), "and the cross took them off")
    }

    // A send runs on the repo's scope: leaving the composer while it is
    // out used to cancel it, and the message sat in Drafts unsent.
    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `leaving while a message sends does not stop it`() = runComposeUiTest {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val calls = java.util.concurrent.CopyOnWriteArrayList<String>()
        val http = HttpClient(
            MockEngine { req ->
                calls += req.url.encodedPath
                // The ship holds the send until the composer is gone.
                if (req.url.encodedPath.endsWith("/api/send")) gate.await()
                val body = if (req.url.encodedPath.endsWith("/api/drafts")) "[]" else """{"ok":true,"threads":[]}"""
                respond(ByteReadChannel(body), HttpStatusCode.OK, headersOf("Content-Type", "application/json"))
            },
        )
        val repo = MailRepo(http, CoroutineScope(SupervisorJob()), pollIntervalMs = 60 * 60 * 1000L)
            .also { it.attach("https://ship.example") }
        val showing = androidx.compose.runtime.mutableStateOf(true)
        setContent {
            TalonTheme(darkTheme = false) {
                if (showing.value) {
                    MailComposer(
                        repo = repo,
                        intent = MailIntent(prev = "0vparent", to = listOf("~zod"), subject = "Plans"),
                        onSent = {},
                        onCancel = {},
                    )
                }
            }
        }
        onNodeWithText("Message").performTextInput("on my way")
        onNodeWithText("Send").performClick()
        waitUntil(timeoutMillis = 5_000) { calls.any { it.endsWith("/api/send") } }
        showing.value = false
        waitForIdle()
        gate.complete(Unit)
        waitUntil(timeoutMillis = 5_000) { calls.any { it.endsWith("/api/draft-delete") } }
        // And the way out filed nothing behind the send: a draft saved
        // after the send dropped it came back as a message still to send.
        waitForIdle()
        val all = calls.toList()
        val afterDelete = all.drop(all.indexOfLast { it.endsWith("/api/draft-delete") })
        assertTrue(afterDelete.none { it.endsWith("/api/draft") }, "$all")
        assertEquals(1, all.count { it.endsWith("/api/draft") }, "saved once, before the send: $all")
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `a mailing list adds its members, and its name never travels`() = runComposeUiTest {
        setContent {
            TalonTheme(darkTheme = false) {
                MailComposer(repo = repo(lists = """[{"name":"garden","members":["~bus","~nec"]}]"""), intent = MailIntent(), onSent = {}, onCancel = {})
            }
        }
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("+ garden").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithText("+ garden").performClick()
        onNodeWithText("Message").performTextInput("the seeds are in")
        onNodeWithText("Send").performClick()
        waitUntil(timeoutMillis = 5_000) { seen.any { it.url.encodedPath.endsWith("/api/send") } }
        assertEquals(listOf("~bus", "~nec"), sentBody()["to"]!!.jsonArray.map { it.jsonPrimitive.content })
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `a send the ship refuses says why, and the message stays`() = runComposeUiTest {
        var sent = false
        val r = repo(sendAnswer = HttpStatusCode.InternalServerError to """{"error":"no route to ~bus"}""")
        setContent {
            TalonTheme(darkTheme = false) {
                MailComposer(repo = r, intent = MailIntent(to = listOf("~bus")), onSent = { sent = true }, onCancel = {})
            }
        }
        onNodeWithText("Message").performTextInput("hello")
        onNodeWithText("Send").performClick()
        // The composer goes at Send, so other mail can be read meanwhile
        // (MailSendBehindTest); why, and the message itself, wait on the
        // list to be opened again.
        assertTrue(sent)
        waitUntil(timeoutMillis = 5_000) { r.unsent.value.isNotEmpty() }
        val kept = r.unsent.value.single()
        assertTrue("route to ~bus" in kept.line, kept.line)
        assertEquals("hello", kept.draft.body)
    }

    // Who has seen what travels is whom it was sent to. The thread's
    // participants counted the names a forged message poked into it
    // gave, so adding one of them said nothing.
    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `a name a forged message gave is still somebody who has not seen it`() = runComposeUiTest {
        val thread = """{"id":"0vt","participants":["~zod","~nec","~wex","~feb"],"last":30,"unreadable":0,
            "archived":false,"labels":[],"messages":[
            {"id":"0vroot","from":"~zod","to":["~nec"],"subject":"Plans","body":"the root","sent":10,"prev":null,"verdict":"verified","read":true},
            {"id":"0vjunk","from":"~wex","to":["~feb"],"subject":"Plans","body":"junk","sent":30,"prev":"0vroot","verdict":"forged","read":true}]}"""
        setContent {
            TalonTheme(darkTheme = false) {
                MailComposer(
                    repo = repo(thread = thread),
                    intent = MailIntent(prev = "0vroot", threadId = "0vt", to = listOf("~zod"), subject = "Plans", travels = 1),
                    onSent = {},
                    onCancel = {},
                )
            }
        }
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Replying to", substring = true).fetchSemanticsNodes().isNotEmpty() }
        onAllNodes(hasSetTextAction())[0].performTextReplacement("~zod ~wex ")
        waitForIdle()
        onNodeWithText("This signed message goes to people who have not seen it.").assertIsDisplayed()
    }

    // Closed with the ship down: said to be "still here until Talon
    // closes", the draft was in neither Drafts nor the list, and was lost.
    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `closing with the ship down keeps what was written for the list to open`() = runComposeUiTest {
        val showing = androidx.compose.runtime.mutableStateOf(true)
        val r = repo(draftDown = true)
        setContent {
            TalonTheme(darkTheme = false) {
                if (showing.value) MailComposer(repo = r, intent = MailIntent(), onSent = {}, onCancel = { showing.value = false })
            }
        }
        onNodeWithText("Message").performTextInput("half a thought")
        onNodeWithContentDescription("Close").performClick()
        waitUntil(timeoutMillis = 5_000) { r.unsent.value.isNotEmpty() }
        val kept = r.unsent.value.single()
        assertEquals("half a thought", kept.draft.body)
        assertTrue("was not saved" in kept.line, kept.line)
    }

    // A file too big to attach: the cap is the ship's, 16 MiB since
    // auspex 16, and one that could not be stored says why in words.
    @Test
    fun `the mail cap is the ship's, and a file not stored says why in words`() {
        assertEquals(16_777_216, AuspexApi.MAX_BLOB_BYTES, "auspex 16's own limit for one file")
        val noStorage = io.nisfeb.talon.urbit.UploadFailed(
            "The upload didn't go through: this Groundwire node has no image storage set up.", IllegalStateException("no memex token"),
        )
        assertEquals(
            "big.mov was not stored. The upload didn't go through: this Groundwire node has no image storage set up. A node stores files once storage is set up in Landscape.",
            io.nisfeb.talon.ui.screens.storeFailedLine("big.mov", noStorage),
        )
        val keys = io.nisfeb.talon.urbit.UploadFailed(
            "The upload didn't go through: your Groundwire node's storage turned down its keys (see Storage in Landscape's settings).", IllegalStateException("S3 PUT failed: HTTP 403 <Error>"),
        )
        assertTrue("set up in Landscape" !in io.nisfeb.talon.ui.screens.storeFailedLine("big.mov", keys), "the hint only where it is the reason")
        val down = io.nisfeb.talon.ui.screens.storeFailedLine("big.mov", IllegalStateException("not connected"))
        assertTrue("slow or out of reach" in down && "not connected" !in down, down)
        val raw = io.nisfeb.talon.ui.screens.storeFailedLine("big.mov", IllegalStateException("upload: {\"error\":\"<html>\"}"))
        assertTrue("<html>" !in raw && "{" !in raw, raw)
    }

    // "Add recipient" was a loose button. To is a field that takes names as you type.
    @OptIn(ExperimentalTestApi::class)
    private fun ComposeUiTest.opened(block: ComposeUiTest.() -> Unit = {}) {
        setContent {
            TalonTheme(darkTheme = false) {
                androidx.compose.foundation.layout.Column {
                    MailComposer(repo = repo(), intent = MailIntent(), onSent = {}, onCancel = {})
                }
            }
        }
        block()
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `a ship typed and followed by a space becomes a chip`() = runComposeUiTest {
        opened()
        onAllNodes(hasSetTextAction())[0].performTextInput("~nec ")
        waitForIdle()
        onNodeWithContentDescription("Remove ~nec").assertExists()
        assertTrue(onAllNodesWithText("Add recipient").fetchSemanticsNodes().isEmpty(), "the button is gone")
        assertEquals("", onAllNodes(hasSetTextAction())[0].fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.EditableText].text)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `Enter in To settles what is typed`() = runComposeUiTest {
        opened()
        onAllNodes(hasSetTextAction())[0].performTextInput("~nec")
        onAllNodes(hasSetTextAction())[0].performImeAction()
        waitForIdle()
        onNodeWithContentDescription("Remove ~nec").assertExists()
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `leaving the field settles what is typed`() = runComposeUiTest {
        opened()
        onAllNodes(hasSetTextAction())[0].performClick()
        onAllNodes(hasSetTextAction())[0].performTextInput("~nec")
        onAllNodes(hasSetTextAction())[1].performClick() // the subject: focus moves off To
        waitForIdle()
        onNodeWithContentDescription("Remove ~nec").assertExists()
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `an unreadable token stays in the field and nothing goes to the ship`() = runComposeUiTest {
        opened()
        onAllNodes(hasSetTextAction())[0].performTextInput("nonsense ")
        waitForIdle()
        assertEquals("nonsense ", onAllNodes(hasSetTextAction())[0].fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.EditableText].text)
        onNodeWithText("Send").performClick()
        waitForIdle()
        assertTrue(seen.none { it.url.encodedPath.endsWith("/api/send") })
        onNodeWithText("Not an address: nonsense").assertIsDisplayed()
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `Send with a half-typed valid ship in the field still goes to it`() = runComposeUiTest {
        opened()
        onAllNodes(hasSetTextAction())[0].performTextInput("~nec")
        onNodeWithText("Message").performTextInput("hello")
        onNodeWithText("Send").performClick()
        waitUntil(timeoutMillis = 5_000) { seen.any { it.url.encodedPath.endsWith("/api/send") } }
        assertEquals(listOf("~nec"), sentBody()["to"]!!.jsonArray.map { it.jsonPrimitive.content })
    }
}
