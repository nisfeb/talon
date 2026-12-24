package io.nisfeb.talon.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.ui.platform.ClipboardManager
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.text.AnnotatedString
import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.nisfeb.talon.data.AppDatabase
import io.nisfeb.talon.data.ContactEntity
import io.nisfeb.talon.ui.screens.ProfileEditScreen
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
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Editing your own profile: the form starts from what is kept, Save
 * sends the edits and leaves, a refusal says so and stays; and the
 * ship's public keys are shown and copied, or it says why not.
 */
@OptIn(ExperimentalTestApi::class)
class ProfileEditScreenTest {
    private val did = CopyOnWriteArrayList<String>()
    private val shown = androidx.compose.runtime.mutableStateOf(true)

    private val zodKeys = object : AzimuthRpc {
        override suspend fun fingerprint(ship: String) = Result.failure<AzimuthRpc.Answer>(IllegalStateException("unused"))
        override suspend fun keys(ship: String) = Result.success<AzimuthRpc.Keys?>(AzimuthRpc.Keys(auth = "0xauthkey", crypt = "0xcryptkey", suite = 1))
    }

    private fun profile(keys: AzimuthRpc = AzimuthRpc.None, edit: Boolean = true, wide: Boolean = false, prepare: FakeShip.() -> Unit = {}, sections: io.nisfeb.talon.ui.Sections? = null, pick: (suspend () -> io.nisfeb.talon.util.PickedImage?)? = null, block: ComposeUiTest.(FakeShip) -> Unit) {
        val tmp = createTempDirectory(prefix = "talon-profile-edit-").toFile()
        val db = Room.databaseBuilder<AppDatabase>(File(tmp, "t.db").absolutePath)
            .setDriver(BundledSQLiteDriver()).fallbackToDestructiveMigration(dropAllTables = true).build()
        runBlocking { db.contacts().upsertAll(listOf(ContactEntity("~zod", "Zod", "runs the place", null, status = "around"))) }
        val ship = FakeShip("~zod").apply(prepare)
        val repo = TlonChatRepo(db).apply { attachForTest(ship.channel, "~zod", http = ship.http, base = "https://my.ship") }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        ship.channel.events().launchIn(scope)
        try {
            runComposeUiTest {
                setContent {
                    CompositionLocalProvider(
                        LocalClipboardManager provides object : ClipboardManager {
                            override fun getText(): AnnotatedString? = null
                            override fun setText(annotatedString: AnnotatedString) { did += "copied ${annotatedString.text}" }
                        },
                    ) {
                        TalonTheme(darkTheme = false) {
                            if (shown.value) androidx.compose.foundation.layout.Box(
                                if (wide) Modifier.requiredWidth(1280.dp) else Modifier,
                            ) {
                                ProfileEditScreen(db = db, repo = repo, ourPatp = "~zod", onBack = { did += "back" }, keys = keys, sections = sections, pick = pick)
                            }
                        }
                    }
                }
                // The page opens to read; most tests here want the form.
                waitUntil(timeoutMillis = 5_000) { shows("runs the place") }
                if (edit) {
                    onNodeWithText("Edit").performClick()
                    waitUntil(timeoutMillis = 5_000) { fieldText("Nickname") == "Zod" }
                }
                block(ship)
            }
        } finally {
            runBlocking { repo.stopAndJoinForTest() }
            scope.cancel()
            io.nisfeb.talon.urbit.closeAfter(db)
            tmp.deleteRecursively()
        }
    }

    private fun ComposeUiTest.fieldText(label: String): String? =
        onAllNodes(hasSetTextAction() and hasText(label)).fetchSemanticsNodes().firstOrNull()
            ?.config?.getOrNull(SemanticsProperties.EditableText)?.text

    private fun ComposeUiTest.shows(text: String) = onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun `it opens on the profile, not on a form`() = profile(edit = false) {
        assertTrue(onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isEmpty())
        assertTrue(shows("Zod") && shows("around") && shows("runs the place"))
        assertTrue(shows("~zod"), "a named profile still shows the address beneath the name")
        assertTrue(onAllNodes(hasText("Edit")).fetchSemanticsNodes().isNotEmpty())
        assertTrue(shows("My profile") && !shows("Edit profile"))
    }

    @Test
    fun `on a wide pane the profile is a column, so Edit is not stranded far right`() = profile(edit = false, wide = true) {
        val bio = onNodeWithText("runs the place").fetchSemanticsNode().boundsInRoot
        val edit = onNodeWithText("Edit").fetchSemanticsNode().boundsInRoot
        assertTrue(edit.right - bio.left <= 561f, "Edit is within the column: ${edit.right - bio.left}")
    }

    @Test
    fun `Edit opens the form with what is kept, and Cancel returns to the page`() = profile(edit = false) {
        onNodeWithText("Edit").performClick()
        waitUntil(timeoutMillis = 5_000) { fieldText("Nickname") == "Zod" }
        assertEquals("around" to "runs the place", fieldText("Status") to fieldText("Bio"))
        assertTrue(shows("Edit profile"))
        onNodeWithText("Cancel").performClick()
        waitUntil(timeoutMillis = 5_000) { shows("My profile") }
        assertTrue(onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isEmpty())
        assertTrue("back" !in did)
    }

    @Test
    fun `Cancel with a change asks first, and Discard returns to the page with what was kept`() = profile(edit = false) {
        onNodeWithText("Edit").performClick()
        waitUntil(timeoutMillis = 5_000) { fieldText("Nickname") == "Zod" }
        onNode(hasSetTextAction() and hasText("Nickname")).performTextReplacement("Zed")
        onNodeWithText("Cancel").performClick()
        waitUntil(timeoutMillis = 5_000) { shows("Discard your changes?") }
        onNodeWithText("Discard").performClick()
        waitUntil(timeoutMillis = 5_000) { shows("My profile") }
        assertTrue(onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isEmpty())
        assertTrue(shows("Zod") && !shows("Zed"))
        assertTrue("back" !in did)
    }

    /** A picker that waits for [chosen], then hands over a picture the app can decode. */
    private fun slowPick(chosen: kotlinx.coroutines.CompletableDeferred<Unit>): suspend () -> io.nisfeb.talon.util.PickedImage? = {
        chosen.await()
        val png = java.io.ByteArrayOutputStream().also {
            javax.imageio.ImageIO.write(java.awt.image.BufferedImage(2, 2, java.awt.image.BufferedImage.TYPE_INT_RGB), "png", it)
        }.toByteArray()
        io.nisfeb.talon.util.PickedImage(png, "image/png", "me.png")
    }

    @Test
    fun `a photo that arrives after Cancel does not change the profile`() {
        val chosen = kotlinx.coroutines.CompletableDeferred<Unit>()
        val stored = java.util.concurrent.atomic.AtomicInteger()
        profile(pick = slowPick(chosen), prepare = {
            scries["storage/credentials"] = """{"storage-update":{"credentials":{"endpoint":"https://s3.test","access-key-id":"AK","secret-access-key":"SK"}}}"""
            scries["storage/configuration"] =
                """{"storage-update":{"configuration":{"current-bucket":"pics","region":"","public-url-base":"https://pics.test","service":"credentials"}}}"""
            answerApi = { method, _, _ -> if (method == "PUT") { stored.incrementAndGet(); "" } else null }
        }) {
            onNodeWithText("Change photo").performClick()
            onNodeWithText("Cancel").performClick()
            waitUntil(timeoutMillis = 5_000) { shows("My profile") }
            chosen.complete(Unit)
            waitUntil(timeoutMillis = 10_000) { stored.get() == 1 }
            // Time for the address to come back to the screen, were it listening.
            Thread.sleep(500)
            waitForIdle()
            // An unsaved photo would make leaving ask about changes nobody made.
            onNodeWithContentDescription("Back").performClick()
            waitForIdle()
            assertTrue(!shows("Discard your changes?"))
            assertTrue("back" in did)
        }
    }

    @Test
    fun `Edit after cancelling a photo can save at once`() {
        val chosen = kotlinx.coroutines.CompletableDeferred<Unit>()
        profile(pick = slowPick(chosen)) {
            onNodeWithText("Change photo").performClick()
            onNodeWithText("Save").assertIsNotEnabled()
            // The arrow leaves the form too, and must forget the photo as Cancel does.
            onNodeWithContentDescription("Back").performClick()
            waitUntil(timeoutMillis = 5_000) { shows("My profile") }
            onNodeWithText("Edit").performClick()
            waitUntil(timeoutMillis = 5_000) { fieldText("Nickname") == "Zod" }
            onNodeWithText("Save").assertIsEnabled()
        }
    }

    @Test
    fun `Back in the form with no change returns to the page, and from the page leaves`() = profile {
        onNodeWithContentDescription("Back").performClick()
        waitUntil(timeoutMillis = 5_000) { shows("My profile") }
        assertTrue("back" !in did)
        onNodeWithContentDescription("Back").performClick()
        assertTrue("back" in did)
    }

    @Test
    fun `a profile with nothing in it shows the address and says so`() {
        val tmp = createTempDirectory(prefix = "talon-profile-empty-").toFile()
        val db = Room.databaseBuilder<AppDatabase>(File(tmp, "t.db").absolutePath)
            .setDriver(BundledSQLiteDriver()).fallbackToDestructiveMigration(dropAllTables = true).build()
        val ship = FakeShip("~zod")
        val repo = TlonChatRepo(db).apply { attachForTest(ship.channel, "~zod", http = ship.http, base = "https://my.ship") }
        try {
            runComposeUiTest {
                setContent { TalonTheme(darkTheme = false) { ProfileEditScreen(db = db, repo = repo, ourPatp = "~zod", onBack = {}) } }
                waitUntil(timeoutMillis = 5_000) { shows("Nothing here yet") }
                assertTrue(shows("~zod"))
                assertTrue(onAllNodes(hasText("Edit")).fetchSemanticsNodes().isNotEmpty())
            }
        } finally {
            runBlocking { repo.stopAndJoinForTest() }
            io.nisfeb.talon.urbit.closeAfter(db)
            tmp.deleteRecursively()
        }
    }

    @Test
    fun `the profile editor's fields are at most 640dp and equal`() = profile { _ ->
        val widths = onAllNodes(hasSetTextAction()).fetchSemanticsNodes().map { it.boundsInRoot.width }
        assertTrue(widths.size >= 3, "$widths")
        assertTrue(widths.all { it <= 640.5f }, "$widths")
        assertEquals(1, widths.map { Math.round(it) }.toSet().size, "$widths")
    }

    @Test
    fun `the form starts from what is kept, and Save sends the edits and leaves`() = profile { ship ->
        assertEquals("around" to "runs the place", fieldText("Status") to fieldText("Bio"))
        onNode(hasSetTextAction() and hasText("Nickname")).performTextReplacement("Zed")
        onNodeWithText("Save").performScrollTo().performClick()
        waitUntil(timeoutMillis = 5_000) { "back" in did }
        assertTrue(ship.pokesTo("contacts").any { "Zed" in it.json.toString() })
    }

    @Test
    fun `a save the ship refuses says so and stays in the form`() = profile(prepare = { refuse = { if (it.app == "contacts") "not now" else null } }) {
        onNode(hasSetTextAction() and hasText("Nickname")).performTextReplacement("Zed")
        onNodeWithText("Save").performScrollTo().performClick()
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Couldn't save your profile", substring = true).fetchSemanticsNodes().isNotEmpty() }
        assertTrue("back" !in did)
        assertTrue(fieldText("Nickname") == "Zed", "still in the form, the edit kept")
    }

    @Test
    fun `a save in flight finishes when the screen is left`() = profile(prepare = { holdPoke = 1_500 }) { ship ->
        onNode(hasSetTextAction() and hasText("Nickname")).performTextReplacement("Zed")
        onNodeWithText("Save").performScrollTo().performClick()
        // The screen goes away while the ship holds the poke.
        shown.value = false
        waitForIdle()
        waitUntil(timeoutMillis = 10_000) { ship.pokesTo("contacts").any { "Zed" in it.json.toString() } }
    }

    // A refusal that came after the screen was left was said to nobody. While
    // the save is out there is no way off the screen, so it is said here.
    @Test
    fun `a save in flight cannot be left by back, so its refusal is seen`() = profile(
        prepare = { holdPoke = 1_500; refuse = { if (it.app == "contacts") "not now" else null } },
    ) {
        onNode(hasSetTextAction() and hasText("Nickname")).performTextReplacement("Zed")
        onNodeWithText("Save").performScrollTo().performClick()
        onNodeWithContentDescription("Back").performClick()
        assertTrue("back" !in did, "back does nothing while the save is out")
        waitUntil(timeoutMillis = 10_000) { shows("Couldn't save your profile") }
        assertTrue("back" !in did)
    }

    @Test
    fun `a save in flight cannot be left from the shell's rail either`() {
        val sections = io.nisfeb.talon.ui.Sections()
        profile(prepare = { holdPoke = 1_500; refuse = { if (it.app == "contacts") "not now" else null } }, sections = sections) {
            onNode(hasSetTextAction() and hasText("Nickname")).performTextReplacement("Zed")
            onNodeWithText("Save").performScrollTo().performClick()
            waitForIdle()
            sections.leave { did += "left" }
            waitForIdle()
            assertTrue("left" !in did, "the rail does nothing while the save is out")
            assertTrue(!shows("Discard your changes?"), "and asks nothing")
            waitUntil(timeoutMillis = 10_000) { shows("Couldn't save your profile") }
            // Free again once the answer is in, and the edit still asks.
            sections.leave { did += "left" }
            waitUntil(timeoutMillis = 5_000) { shows("Discard your changes?") }
        }
    }

    @Test
    fun `the ship's public keys are shown and copied`() = profile(keys = zodKeys) {
        onNodeWithText("Public keys").performClick()
        waitUntil(timeoutMillis = 5_000) { shows("0xauthkey") }
        assertTrue(shows("0xcryptkey"))
        onNodeWithText("Copy keys").performScrollTo().performClick()
        waitUntil(timeoutMillis = 5_000) { shows("Copied") }
        assertTrue(did.any { it.startsWith("copied") && "0xauthkey" in it })
    }

    @Test
    fun `a ship Azimuth has no keys for, or a lookup that fails, says which`() {
        profile(keys = object : AzimuthRpc by zodKeys {
            override suspend fun keys(ship: String) = Result.success<AzimuthRpc.Keys?>(null)
        }) {
            onNodeWithText("Public keys").performClick()
            waitUntil(timeoutMillis = 5_000) { shows("Azimuth holds no keys for this node.") }
        }
        profile(keys = object : AzimuthRpc by zodKeys {
            override suspend fun keys(ship: String) = Result.failure<AzimuthRpc.Keys?>(IllegalStateException("down"))
        }) {
            onNodeWithText("Public keys").performClick()
            waitUntil(timeoutMillis = 5_000) { shows("Could not read your keys") }
        }
    }

    // Back left with whatever was typed, unsaved and unsaid.
    @Test
    fun `leaving with an edit unsaved asks first, and without one does not`() = profile {
        onNodeWithContentDescription("Back").performClick() // the form, no edit: to the page
        onNodeWithContentDescription("Back").performClick()
        assertTrue("back" in did, "nothing changed: straight out")
        did.clear()
        onNodeWithText("Edit").performClick()
        onNode(hasSetTextAction() and hasText("Nickname")).performTextReplacement("Zed")
        onNodeWithContentDescription("Back").performClick()
        waitUntil(timeoutMillis = 5_000) { shows("Discard your changes?") }
        assertTrue("back" !in did)
        onNode(hasText("Cancel") and hasAnyAncestor(isDialog())).performClick()
        onNodeWithContentDescription("Back").performClick()
        onNodeWithText("Discard").performClick()
        assertTrue("back" in did)
    }

    // The form sat empty while the ship was asked: seconds on a busy one.
    private val slowSelf: FakeShip.() -> Unit = {
        scries["contacts/v1/self"] = """{"nickname":{"type":"text","value":"Zeta"},"bio":{"type":"text","value":"from the ship"}}"""
        holdScry = { if (it == "contacts/v1/self") 2_000 else 0 }
    }

    @Test
    fun `the form shows what is kept at once, then what the ship says`() = profile(prepare = slowSelf) { _ ->
        // The harness saw "Zod" before the ship's answer, two seconds off.
        assertEquals("runs the place", fieldText("Bio"))
        waitUntil(timeoutMillis = 5_000) { fieldText("Nickname") == "Zeta" }
        assertEquals("from the ship", fieldText("Bio"))
    }

    @Test
    fun `a field typed in before the ship answers keeps what was typed`() = profile(prepare = slowSelf) { _ ->
        onNode(hasSetTextAction() and hasText("Bio")).performTextReplacement("mine")
        waitUntil(timeoutMillis = 5_000) { fieldText("Nickname") == "Zeta" }
        assertEquals("mine", fieldText("Bio"))
    }

    @Test
    fun `each kind of thing has its own section, keys and the invite code apart from the profile`() = profile(keys = zodKeys) {
        assertTrue(shows("Nickname"))
        assertTrue(!shows("0xauthkey") && !shows("Post this anywhere"))
        onNodeWithText("Invite me").performClick()
        waitUntil(timeoutMillis = 5_000) { shows("Post this anywhere") }
        assertTrue(!shows("Nickname"))
        onNodeWithText("Profile").performClick()
        waitUntil(timeoutMillis = 5_000) { shows("Nickname") }
    }
}
