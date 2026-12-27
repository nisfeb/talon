package io.nisfeb.talon.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.nisfeb.talon.data.AppDatabase
import io.nisfeb.talon.data.ContactEntity
import io.nisfeb.talon.orrery.LocalLiveLocation
import io.nisfeb.talon.orrery.OrreryAvailability
import io.nisfeb.talon.orrery.OrreryRepo
import io.nisfeb.talon.ui.theme.TalonTheme
import io.nisfeb.talon.urbit.FakeShip
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Sharing where you are from the Locations page (sneagan, 2026-12-26:
 * "add a way to share locations with other people from the locations
 * tab"): pick people from the contacts, or type a ship, then the same
 * choices as a profile's Share my location.
 */
@OptIn(ExperimentalTestApi::class)
class LocationsShareTest {
    private val outs: MutableMap<String, String> = java.util.concurrent.ConcurrentHashMap()
    private val now get() = System.currentTimeMillis()
    private fun iso(ms: Long) = kotlin.time.Instant.fromEpochMilliseconds(ms).toString()

    private fun ship() = FakeShip("~zod").apply {
        answerApi = { method, path, body ->
            when {
                path == "/apps/orrery/api/state" -> "{}"
                path == "/apps/orrery/api/version" -> """{"version":162}"""
                method == "GET" && path == "/apps/orrery/api/travel" -> """{"enabled":false,"token_set":false}"""
                method == "GET" && path == "/apps/orrery/api/location" -> """{"out": ${outs.values.joinToString(",", "[", "]")}, "in": {}, "asks": {}}"""
                method == "POST" && path == "/apps/orrery/api/location/share" -> {
                    val to = Json.parseToJsonElement(body).jsonObject["ship"]!!.jsonPrimitive.content
                    outs[to] = """{"ship": "$to", "until": null, "home": true, "always": false, "exact": true, "since": "${iso(now)}", "by": null}"""
                    """{"ship": "$to"}"""
                }
                else -> null
            }
        }
    }

    private fun locations(
        contacts: List<ContactEntity> = listOf(ContactEntity("~bus", "Bus Driver", null, null), ContactEntity("~nec", null, null, null)),
        canShare: Boolean = true,
        block: ComposeUiTest.(FakeShip) -> Unit,
    ) {
        val tmp = createTempDirectory(prefix = "talon-locs-").toFile()
        val db = Room.databaseBuilder<AppDatabase>(File(tmp, "t.db").absolutePath)
            .setDriver(BundledSQLiteDriver()).fallbackToDestructiveMigration(dropAllTables = true).build()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val ship = ship()
        val repo = OrreryRepo(ship.http, scope, db, "test", bareClient = ship.http, canShareLocation = canShare)
            .apply { attach("https://ship.test", "~zod") }
        try {
            runBlocking {
                db.contacts().upsertAll(contacts)
                withTimeout(5_000) { while (repo.availability.value != OrreryAvailability.PRESENT) delay(20) }
            }
            runComposeUiTest {
                setContent {
                    CompositionLocalProvider(LocalLiveLocation provides repo.live) {
                        TalonTheme(darkTheme = false) {
                            LocationsScreen(onBack = {}, searchContacts = { q -> db.contacts().search(q) })
                        }
                    }
                }
                waitUntil(timeoutMillis = 5_000) { shows("Nobody is sharing where they are with you") }
                block(ship)
            }
        } finally {
            runBlocking { scope.coroutineContext.job.cancelAndJoin() }
            io.nisfeb.talon.urbit.closeAfter(db)
            tmp.deleteRecursively()
        }
    }

    private fun ComposeUiTest.shows(text: String) = onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
    private fun ComposeUiTest.tap(text: String) {
        waitUntil(timeoutMillis = 5_000) { shows(text) }
        onNodeWithText(text).performClick()
    }
    private fun ComposeUiTest.openPicker() = onNodeWithContentDescription("Share my location").performClick()
    private fun ComposeUiTest.search(q: String) = onNode(hasSetTextAction()).performTextInput(q)
    private fun FakeShip.shared() = api.filter { "/location/share" in it }

    @Test
    fun `Share my location finds a contact by name and shares with them`() = locations { ship ->
        openPicker()
        search("bus")
        tap("Bus Driver")
        tap("Next")
        waitUntil(timeoutMillis = 5_000) { shows("Share where you are with Bus Driver") }
        onNodeWithText("Until I'm home").performClick()
        onNodeWithText("Share").performClick()
        waitUntil(timeoutMillis = 5_000) { ship.shared().isNotEmpty() }
        assertEquals(listOf("""POST /apps/orrery/api/location/share {"ship":"~bus","home":true,"precision":"exact"}"""), ship.shared())
        waitUntil(timeoutMillis = 5_000) { shows("Sharing where you are with") }
    }

    @Test
    fun `a ship typed in full is offered though it is no contact, and gets the area unless asked`() = locations { ship ->
        openPicker()
        search("sampel-palnet")
        tap("Not in your contacts")
        tap("Next")
        waitUntil(timeoutMillis = 5_000) { shows("Share where you are with ~sampel-palnet") }
        onNodeWithText("Share").performClick()
        waitUntil(timeoutMillis = 5_000) { ship.shared().isNotEmpty() }
        assertTrue(ship.shared().single().contains(""""ship":"~sampel-palnet"""") && ship.shared().single().contains(""""precision":"area""""), ship.shared().toString())
    }

    @Test
    fun `several people picked are each shared with, the area unless asked`() = locations { ship ->
        openPicker()
        search("~")
        tap("Bus Driver")
        tap("~nec")
        tap("Next")
        waitUntil(timeoutMillis = 5_000) { shows("Share where you are with 2 people") }
        onNodeWithText("Share").performClick()
        waitUntil(timeoutMillis = 5_000) { ship.shared().size == 2 }
        assertTrue(ship.shared().any { "~bus" in it } && ship.shared().any { "~nec" in it }, ship.shared().toString())
        assertTrue(ship.shared().all { """"precision":"area"""" in it }, ship.shared().toString())
    }

    @Test
    fun `Next waits for someone to be picked, and what is not a ship is not offered`() = locations { _ ->
        openPicker()
        onNodeWithText("Next").assertIsNotEnabled()
        search("nobody-here")
        waitForIdle()
        assertTrue(!shows("~nobody-here"))
        onNodeWithText("Next").assertIsNotEnabled()
    }

    @Test
    fun `where this device sends no fixes, Locations offers no share`() = locations(canShare = false) { _ ->
        waitForIdle()
        assertTrue(onAllNodesWithContentDescription("Share my location").fetchSemanticsNodes().isEmpty())
    }
}
