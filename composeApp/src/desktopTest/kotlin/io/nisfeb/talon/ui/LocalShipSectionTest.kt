package io.nisfeb.talon.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.ClipboardManager
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.AnnotatedString
import io.nisfeb.talon.comet.LocalShip
import io.nisfeb.talon.comet.LocalShipInfo
import io.nisfeb.talon.comet.LocalShipState
import io.nisfeb.talon.comet.RuntimeUpdate
import io.nisfeb.talon.ui.screens.LocalShipSection
import io.nisfeb.talon.ui.theme.TalonTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The comet on this computer: what and where it is, started and stopped,
 * its login code, a runtime upgrade, and a dojo line sent.
 */
@OptIn(ExperimentalTestApi::class)
class LocalShipSectionTest {
    private val did: MutableList<String> = java.util.concurrent.CopyOnWriteArrayList()
    private val comet = "~radbes-dasdul-wicsed-mislyd--dolnul-sipnyd-labmyr-marzod"

    private inner class FakeComet(
        initial: LocalShipState,
        private val code: String? = "ridlur-figbud-sampel-palnet",
        private val update: RuntimeUpdate? = null,
        private val startFails: String? = null,
        private val checkFails: String? = null,
        /** Real milliseconds the check takes to answer. */
        private val checkHold: Long = 0,
    ) : LocalShip {
        override val state = MutableStateFlow(initial)
        override val terminal = MutableStateFlow("")
        override val busy = MutableStateFlow(false)
        /** False: the ship is working and takes nothing yet, as a new one is for minutes. */
        var takes = true
        override fun pierExists() = true
        override suspend fun setup() = error("not in these tests")
        override suspend fun start(): LocalShipState.Ready {
            did += "start"
            startFails?.let { error(it) }
            return LocalShipState.Ready(comet, "http://localhost:8080", "code").also { state.value = it }
        }
        override suspend fun stop() { did += "stop"; state.value = LocalShipState.Stopped }
        override fun send(line: String) { did += "send $line"; if (takes) terminal.value += "~$comet:dojo> $line\n4\n" }
        override fun describe() = LocalShipInfo(ship = comet, pierPath = "/home/me/.talon/comet", runtimeVersion = "3.4")
        override suspend fun pierBytes() = 5L * 1_048_576
        override fun keptCode() = code
        override suspend fun checkRuntimeUpdate(): RuntimeUpdate? { did += "check"; if (checkHold > 0) kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { Thread.sleep(checkHold) }; checkFails?.let { error(it) }; return update }
        override suspend fun upgradeRuntime(version: String) { did += "upgrade $version" }
    }

    private fun section(ship: FakeComet, block: ComposeUiTest.() -> Unit) = runComposeUiTest {
        setContent {
            CompositionLocalProvider(
                LocalClipboardManager provides object : ClipboardManager {
                    override fun getText(): AnnotatedString? = null
                    override fun setText(annotatedString: AnnotatedString) { did += "copied ${annotatedString.text}" }
                },
            ) {
                TalonTheme(darkTheme = false) {
                    Column(Modifier.verticalScroll(rememberScrollState())) { LocalShipSection(ship) }
                }
            }
        }
        waitUntil(timeoutMillis = 5_000) { shows("Local node (beta)") }
        block()
    }

    private fun ComposeUiTest.shows(text: String) = onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
    private fun ComposeUiTest.tap(text: String) = onNodeWithText(text).performScrollTo().performClick()
    private fun ComposeUiTest.exact(text: String) = onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    private fun ComposeUiTest.fromMenu(item: String) {
        onNodeWithContentDescription("More").performScrollTo().performClick()
        waitUntil(timeoutMillis = 5_000) { shows(item) }
        onNodeWithText(item).performClick()
    }

    private val running = LocalShipState.Ready(comet, "http://localhost:8080", "code")

    @Test
    fun `a running comet says what and where it is, is copied, and stops`() = section(FakeComet(running)) {
        assertTrue(shows("Running") && shows("/home/me/.talon/comet") && shows("vere 3.4"))
        waitUntil(timeoutMillis = 5_000) { shows("(5 MB)") }
        fromMenu("Copy address")
        waitUntil(timeoutMillis = 5_000) { shows("Address copied") }
        tap("Stop")
        waitUntil(timeoutMillis = 5_000) { shows("Start") }
        assertEquals(listOf("copied $comet", "stop"), did.toList())
        assertTrue(shows("Your Groundwire node is not running."))
    }

    @Test
    fun `a running node leads with Stop and a stopped one with Start, and only one of them shows`() {
        section(FakeComet(running)) {
            assertTrue(exact("Stop") && !exact("Start"))
        }
        section(FakeComet(LocalShipState.Stopped)) {
            assertTrue(exact("Start") && !exact("Stop"))
        }
    }

    @Test
    fun `the rest is in the menu`() = section(FakeComet(running)) {
        assertTrue(!shows("Copy address") && !shows("Show login code") && !shows("Check for runtime update"))
        onNodeWithContentDescription("More").performScrollTo().performClick()
        waitUntil(timeoutMillis = 5_000) { shows("Copy address") }
        assertTrue(shows("Show login code") && shows("Check for runtime update"))
    }

    @Test
    fun `a runtime update that cannot be checked says so`() = section(FakeComet(running, checkFails = "offline")) {
        fromMenu("Check for runtime update")
        waitUntil(timeoutMillis = 5_000) { shows("offline") }
    }

    @Test
    fun `a start that fails says why`() = section(FakeComet(LocalShipState.Stopped, startFails = "port 8080 is taken")) {
        assertTrue(shows("Stopped"))
        tap("Start")
        waitUntil(timeoutMillis = 5_000) { shows("port 8080 is taken") }
    }

    @Test
    fun `a comet still booting cannot be started again`() = section(FakeComet(LocalShipState.Booting(firstBoot = true, detail = "fetching the pill"))) {
        assertTrue(shows("Booting: fetching the pill"))
        onNodeWithText("Start").assertIsNotEnabled()
    }

    @Test
    fun `the login code is shown on asking, and copied`() = section(FakeComet(running)) {
        assertTrue(!shows("ridlur-figbud-sampel-palnet"))
        fromMenu("Show login code")
        waitUntil(timeoutMillis = 5_000) { shows("Login code: ridlur-figbud-sampel-palnet") }
        tap("Copy")
        assertTrue("copied ridlur-figbud-sampel-palnet" in did)
        fromMenu("Hide login code")
        waitUntil(timeoutMillis = 5_000) { !shows("ridlur-figbud-sampel-palnet") }
    }

    // The check sits in a menu now: its second tap while the first is out must not be one.
    @Test
    fun `a check in flight cannot be asked again from the menu`() = section(FakeComet(running, checkHold = 2_000)) {
        fromMenu("Check for runtime update")
        waitUntil(timeoutMillis = 5_000) { "check" in did }
        onNodeWithContentDescription("More").performScrollTo().performClick()
        waitUntil(timeoutMillis = 5_000) { shows("Show login code") }
        onNodeWithText("Check for runtime update").assertIsNotEnabled()
        waitUntil(timeoutMillis = 10_000) { shows("The runtime is up to date.") }
    }

    @Test
    fun `without a kept code it says when one is read`() = section(FakeComet(running, code = null)) {
        fromMenu("Show login code")
        waitUntil(timeoutMillis = 5_000) { shows("No code kept yet; it is read at the first boot.") }
    }

    @Test
    fun `a newer runtime is offered and upgraded to`() = section(FakeComet(running, update = RuntimeUpdate("3.4", "3.5"))) {
        fromMenu("Check for runtime update")
        waitUntil(timeoutMillis = 5_000) { shows("vere 3.5 is available (you have 3.4).") }
        tap("Upgrade")
        waitUntil(timeoutMillis = 5_000) { !shows("vere 3.5 is available") }
        assertEquals(listOf("check", "upgrade 3.5"), did.toList())
    }

    @Test
    fun `an up-to-date runtime says so`() = section(FakeComet(running)) {
        fromMenu("Check for runtime update")
        waitUntil(timeoutMillis = 5_000) { shows("The runtime is up to date.") }
    }

    @Test
    fun `a dojo line goes to the ship, and its answer shows`() = section(FakeComet(running)) {
        assertTrue(shows("Waiting for output…"))
        onNode(hasSetTextAction()).performScrollTo().performTextInput("(add 2 2)")
        tap("Send")
        waitUntil(timeoutMillis = 5_000) { shows("dojo> (add 2 2)") }
        assertEquals(listOf("send (add 2 2)"), did.toList())
    }

    // A user's comet answered nothing for minutes: it was installing its
    // first update, and the panel looked dead.
    @Test
    fun `a busy ship says so, and a line sent waits until it is taken and answered`() {
        val ship = FakeComet(running).apply { busy.value = true; takes = false }
        section(ship) {
            waitUntil(timeoutMillis = 5_000) { shows("Your node is busy and will answer when it's done") }
            assertTrue(shows("A new node spends its first several minutes installing updates."))
            onNode(hasSetTextAction()).performScrollTo().performTextInput("(add 2 2)")
            tap("Send")
            waitUntil(timeoutMillis = 5_000) { shows("Your node is busy and will take \"(add 2 2)\" when it's done") }
            assertEquals(listOf("send (add 2 2)"), did.toList())
            // Done: dojo takes the line, prints it back and answers.
            ship.terminal.value += "~$comet:dojo> (add 2 2)\n> (add 2 2)\n4\n"
            ship.busy.value = false
            waitUntil(timeoutMillis = 5_000) { !shows("Your node is busy") && !shows("Sent:") }
            assertTrue(shows("4"))
        }
    }

    @Test
    fun `a ship that is not busy says nothing more than its answer`() = section(FakeComet(running)) {
        onNode(hasSetTextAction()).performScrollTo().performTextInput("(add 2 2)")
        tap("Send")
        waitUntil(timeoutMillis = 5_000) { shows("dojo> (add 2 2)") }
        waitUntil(timeoutMillis = 5_000) { !shows("Sent:") }
        assertTrue(!shows("Your node is busy"))
    }

    @Test
    fun `a stopped ship is not called busy`() {
        val ship = FakeComet(LocalShipState.Stopped).apply { busy.value = true }
        section(ship) {
            assertTrue(shows("Your Groundwire node is not running."))
            assertTrue(!shows("Your node is busy"))
        }
    }
}
