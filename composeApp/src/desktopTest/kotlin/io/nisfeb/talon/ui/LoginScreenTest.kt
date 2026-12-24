package io.nisfeb.talon.ui

import io.ktor.client.engine.mock.respondOk
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.foundation.layout.size
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.v2.runComposeUiTest
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.nisfeb.talon.login.TalonLoginUri
import io.nisfeb.talon.ui.screens.LoginDraft
import io.nisfeb.talon.ui.screens.LoginScreen
import io.nisfeb.talon.ui.theme.TalonTheme
import io.nisfeb.talon.urbit.DesktopSessionStore
import io.nisfeb.talon.urbit.UrbitSession
import java.io.File
import java.net.ConnectException
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Signing in with a ship URL and +code, and what each failure says. */
@OptIn(ExperimentalTestApi::class)
class LoginScreenTest {
    private val store = DesktopSessionStore(File(createTempDirectory("talon-login-").toFile(), "sessions.json"))

    /** The ship and +code each sign-in handed the notifications offer. */
    private val codes: MutableList<Pair<String, String>> = java.util.concurrent.CopyOnWriteArrayList()

    /** Each login asked for, as URL and form body. */
    private val asked: MutableList<Pair<String, String>> = java.util.concurrent.CopyOnWriteArrayList()

    private val ship = "~zod"
    private val signsIn: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData = {
        respond("", HttpStatusCode.NoContent, headersOf("Set-Cookie", "urbauth-$ship=0v7.abc; Path=/; Max-Age=604800"))
    }

    private fun login(
        answer: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData = signsIn,
        notice: String? = null,
        qr: TalonLoginUri.Payload? = null,
        /** The scanner is backed out of: it answers nothing. */
        scanCancels: Boolean = false,
        onRunLocalShip: (() -> Unit)? = null,
        onCancel: (() -> Unit)? = null,
        opened: MutableList<String> = mutableListOf(),
        block: ComposeUiTest.(loggedIn: List<String>) -> Unit,
    ) = runComposeUiTest {
        LoginDraft.clear() // it outlives a screen, and so a test
        val http = HttpClient(MockEngine { req ->
            asked += req.url.toString() to req.body.toByteArray().decodeToString()
            answer(req)
        })
        val loggedIn = java.util.concurrent.CopyOnWriteArrayList<String>()
        setContent {
            CompositionLocalProvider(LocalUriHandler provides object : UriHandler {
                override fun openUri(uri: String) { opened += uri }
            }) {
                TalonTheme(darkTheme = false) {
                    LoginScreen(
                        session = UrbitSession(http, store),
                        onLoggedIn = { loggedIn += it },
                        onLoginCode = { who, code -> codes += who to code },
                        notice = notice,
                        qrScanIntegration = if (qr != null || scanCancels) { onResult -> { onResult(qr) } } else null,
                        onRunLocalShip = onRunLocalShip,
                        onCancel = onCancel,
                    )
                }
            }
        }
        block(loggedIn)
    }

    private fun ComposeUiTest.shows(text: String) = onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.connect(url: String, code: String) {
        onNodeWithText("Node address").performTextInput(url)
        onNodeWithText("Access code").performTextInput(code)
        onNodeWithText("Connect").performClick()
    }

    // Review B1-3: the form did not scroll, so the keyboard or a landscape
    // phone hid Connect and the error line under it.
    @Test
    fun `a short window scrolls the form to Connect`() = runComposeUiTest {
        setContent {
            TalonTheme(darkTheme = false) {
                androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.size(400.dp, 240.dp)) {
                    LoginScreen(session = UrbitSession(HttpClient(MockEngine { respondOk() }), store), onLoggedIn = {})
                }
            }
        }
        onNodeWithText("Connect").performScrollTo().assertIsDisplayed()
    }

    // "backing out of the qr scanner should leave the fields populated. if
    // I fill those in and then accidentally tap the qr scanner I don't want
    // to type them again".
    @Test
    fun `backing out of the scanner keeps what was typed`() = login(scanCancels = true) { _ ->
        onNodeWithText("Node address").performTextInput("zod.example.com")
        onNodeWithText("Access code").performTextInput("lidlut-tabwed")
        onNodeWithText("Scan a sign-in code").performClick()
        waitForIdle()
        assertEquals("zod.example.com", typed("Node address"))
        // Shown as dots; the field still holds the code.
        assertEquals("•".repeat("lidlut-tabwed".length), typed("Access code"))
        assertEquals("lidlut-tabwed", LoginDraft.code.value)
    }

    // The login-QR screen takes the form's place; back from it, the form
    // still holds what was typed. A sign-in that works empties it.
    @Test
    fun `the form outlives leaving it, until a sign-in works`() {
        var shown by mutableStateOf(true)
        LoginDraft.clear()
        runComposeUiTest {
            setContent {
                TalonTheme(darkTheme = false) {
                    if (shown) LoginScreen(session = UrbitSession(HttpClient(MockEngine { respondOk() }), store), onLoggedIn = {})
                }
            }
            onNodeWithText("Node address").performTextInput("zod.example.com")
            shown = false
            waitForIdle()
            shown = true
            waitForIdle()
            assertEquals("zod.example.com", typed("Node address"))
        }
        login { loggedIn ->
            connect("zod.example.com", "lidlut-tabwed")
            waitUntil(timeoutMillis = 5_000) { loggedIn.isNotEmpty() }
            assertEquals("" to "", LoginDraft.url.value to LoginDraft.code.value)
        }
    }

    private fun ComposeUiTest.typed(field: String) =
        onNodeWithText(field).fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.EditableText].text

    @Test
    fun `a first sign-in has no Cancel, and one from Add ship goes back`() {
        login { _ -> assertTrue(!shows("Cancel"), "nowhere to go back to") }
        val cancelled = mutableListOf<String>()
        login(onCancel = { cancelled += "cancel" }) { _ ->
            onNodeWithText("Cancel").performClick()
            assertEquals(listOf("cancel"), cancelled)
        }
    }

    @Test
    fun `a right code signs in as the ship the cookie names, and keeps the session`() = login { loggedIn ->
        connect("zod.example.com/", " +lidlut-tabwed ")
        waitUntil(timeoutMillis = 5_000) { loggedIn.isNotEmpty() }
        assertEquals(listOf("~zod"), loggedIn)
        val (url, form) = asked.single()
        assertEquals("https://zod.example.com/~/login", url, "a bare host gets https")
        assertEquals("password=lidlut-tabwed", form, "trimmed, without the +")
        // The draft is cleared on success: read after, the offer to turn
        // notifications on enrolled with an empty code (iOS).
        assertEquals(listOf("~zod" to "lidlut-tabwed"), codes.toList(), "the code as the ship took it")
        assertTrue(shows("Connected as ~zod"))
        assertEquals("~zod" to "https://zod.example.com", store.active()?.let { it.ship to it.shipUrl })
    }

    @Test
    // What eyre answers to a wrong +code: 400, with its login page.
    fun `a wrong code says so and leaves the form to try again`() = login(answer = { respond("<html/>", HttpStatusCode.BadRequest) }) { loggedIn ->
        connect("https://zod.example.com", "wrong")
        waitUntil(timeoutMillis = 5_000) { shows("Wrong access code") }
        assertTrue(loggedIn.isEmpty())
        assertNull(store.active())
        onNodeWithText("Connect").assertIsEnabled()
    }

    @Test
    fun `a ship that answers without a session cookie is not a ship`() = login(answer = { respond("<html/>", HttpStatusCode.OK) }) { loggedIn ->
        connect("https://example.com", "x")
        waitUntil(timeoutMillis = 5_000) { shows("no node signed you in there") }
        assertTrue(loggedIn.isEmpty())
    }

    @Test
    fun `a ship that is not running says so`() = login(answer = { throw ConnectException("refused") }) { loggedIn ->
        connect("http://localhost:1", "x")
        waitUntil(timeoutMillis = 5_000) { shows("Connection refused") }
        assertTrue(loggedIn.isEmpty())
    }

    @Test
    fun `a scanned QR fills the form, and Connect uses it`() =
        login(qr = TalonLoginUri.Payload("https://bus.example.com", "sampel-code")) { loggedIn ->
            onNodeWithText("Scan a sign-in code").performClick()
            waitUntil(timeoutMillis = 5_000) { shows("QR scanned") }
            onNodeWithText("Connect").performClick()
            waitUntil(timeoutMillis = 5_000) { loggedIn.isNotEmpty() }
            assertEquals("https://bus.example.com/~/login" to "password=sampel-code", asked.single())
        }

    @Test
    fun `with no scanner the fields come first and there is no scan button`() = login { _ ->
        assertTrue(onNodeWithText("Node address").getBoundsInRoot().top < onNodeWithText("Connect").getBoundsInRoot().top, "fields, then Connect")
        assertTrue(!shows("Scan") && !shows("Run one on this computer"))
    }

    @Test
    fun `why we are back at login is shown, and the other ways in work`() {
        var ranLocal = 0
        val opened = mutableListOf<String>()
        login(notice = "Your session on ~zod expired", onRunLocalShip = { ranLocal++ }, opened = opened) { _ ->
            assertTrue(shows("Your session on ~zod expired"))
            onNodeWithText("No node? Run one on this computer (beta)").performClick()
            // The link is one span of a centred sentence: click its own glyphs.
            val link = onNodeWithText("Get one", substring = true)
            val layout = mutableListOf<TextLayoutResult>().also { link.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!(it) }.single()
            val at = layout.getBoundingBox(layout.layoutInput.text.indexOf("Get one")).center
            link.performTouchInput { click(at) }
            waitForIdle()
        }
        assertEquals(1, ranLocal)
        assertTrue(opened.single().startsWith("https://urbit.org/"), opened.toString())
    }

    // The code was typed, then the mouse fetched to click Connect.
    @Test
    fun `Enter in the code signs in`() = login { loggedIn ->
        onNodeWithText("Node address").performTextInput("zod.example.com")
        onNodeWithText("Access code").performTextInput("lidlut-tabwed")
        onNodeWithText("Access code").performKeyInput { pressKey(androidx.compose.ui.input.key.Key.Enter) }
        waitUntil(timeoutMillis = 5_000) { loggedIn.isNotEmpty() }
        assertEquals(listOf("~zod"), loggedIn)
    }

    @Test
    fun `with a scanner the sign-in leads with scanning`() = login(qr = TalonLoginUri.Payload("https://bus.example.com", "sampel-code")) { _ ->
        val scan = onNodeWithText("Scan a sign-in code").getBoundsInRoot()
        val or = onNodeWithText("or").getBoundsInRoot()
        val node = onNodeWithText("Node address").getBoundsInRoot()
        assertTrue(scan.top < or.top && or.top < node.top, "scan, then or, then the fields: $scan $or $node")
        assertTrue(node.top < onNodeWithText("Connect").getBoundsInRoot().top, "Connect last")
        // Scan is the filled button and Connect the outlined one.
        fun inside(text: String) = onNode(androidx.compose.ui.test.hasText(text) and androidx.compose.ui.test.hasClickAction())
            .captureToImage().toPixelMap().let { it[6, it.height / 2] }
        val filled = inside("Scan a sign-in code")
        val outlined = inside("Connect")
        assertTrue(kotlin.math.abs(filled.red - outlined.red) + kotlin.math.abs(filled.green - outlined.green) + kotlin.math.abs(filled.blue - outlined.blue) > 0.3f, "Connect is not drawn like Scan: $filled $outlined")
    }

    @Test
    fun `the access code says what it is and where it comes from`() = login { _ ->
        onNodeWithText("The code that signs you in", substring = true).assertIsDisplayed()
        assertTrue(shows("+code"))
        assertTrue(!shows("Access code (+code)"))
        onNodeWithText("Access code").assertIsDisplayed()
    }

    @Test
    fun `at 1_5 text scale on 320dp nothing is cut`() = runComposeUiTest {
        LoginDraft.clear()
        setContent {
            CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(1f, 1.5f)) {
                TalonTheme(darkTheme = false) {
                    androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.size(320.dp, 640.dp)) {
                        LoginScreen(
                            session = UrbitSession(HttpClient(MockEngine { respondOk() }), store), onLoggedIn = {},
                            qrScanIntegration = { _ -> { } },
                        )
                    }
                }
            }
        }
        for (t in listOf("Scan a sign-in code", "Node address", "Access code", "Connect")) onNodeWithText(t).performScrollTo().assertIsDisplayed()
        val lines = mutableListOf<TextLayoutResult>()
        onNodeWithText("The code that signs you in", substring = true).performScrollTo().assertIsDisplayed()
        onNodeWithText("The code that signs you in", substring = true).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(lines) }
        assertTrue(lines.isNotEmpty() && !lines.first().hasVisualOverflow, "the access code's line is whole")
    }
}
