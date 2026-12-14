package io.nisfeb.talon.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import io.nisfeb.talon.data.AppDatabase
import io.nisfeb.talon.mail.LocalGrubberyInstall
import io.nisfeb.talon.orrery.OrreryRepo
import io.nisfeb.talon.ui.screens.AppsSettingsScreen
import io.nisfeb.talon.ui.theme.TalonTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The ship's apps: whether each answers, the install offered where one
 * is missing and what it says after, and the ship's permits page.
 */
@OptIn(ExperimentalTestApi::class)
class AppsSettingsScreenTest {
    private val did: MutableList<String> = java.util.concurrent.CopyOnWriteArrayList()
    @Volatile private var groupsHere = false
    @Volatile private var latticeHere = true
    @Volatile private var orreryHere = false
    @Volatile private var calendarHere = false

    private fun apps(
        installGroups: (suspend () -> Result<Unit>)? = { did += "install groups"; groupsHere = true; Result.success(Unit) },
        grubbery: (suspend () -> Result<Unit>)? = null,
        withOrrery: Boolean = false,
        withCalendar: Boolean = false,
        assistantOff: Boolean = false,
        shipUrl: String? = "https://zod.test",
        inApp: Boolean = false,
        cookie: String? = null,
        pendingPermits: (suspend () -> List<String>?)? = null,
        latticeProbe: (suspend () -> Boolean)? = null,
        memoryKey: kotlinx.coroutines.flow.Flow<io.nisfeb.talon.data.LatticeKeyEntity?>? = null,
        renewKey: (suspend () -> Result<Unit>)? = null,
        beforeOpen: ((io.nisfeb.talon.calendar.CalendarRepo?, OrreryRepo?) -> Unit)? = null,
        block: ComposeUiTest.() -> Unit,
    ) {
        val tmp = createTempDirectory(prefix = "talon-apps-").toFile()
        val db = Room.databaseBuilder<AppDatabase>(File(tmp, "t.db").absolutePath)
            .setDriver(BundledSQLiteDriver()).fallbackToDestructiveMigration(dropAllTables = true).build()
        val http = HttpClient(MockEngine { req ->
            when {
                req.url.encodedPath.startsWith("/apps/calendar") ->
                    if (calendarHere) respond("""{"rows":[]}""", HttpStatusCode.OK)
                    else respond("", HttpStatusCode.NotFound)
                else -> respond(if (orreryHere) "{}" else "", if (orreryHere) HttpStatusCode.OK else HttpStatusCode.NotFound)
            }
        })
        val scope = CoroutineScope(SupervisorJob())
        val orrery = if (!withOrrery) null else OrreryRepo(http, scope, db, "test", bareClient = http).apply {
            attach("https://zod.test", "~zod")
            runBlocking { probe() }
        }
        val calendar = if (!withCalendar) null else io.nisfeb.talon.calendar.CalendarRepo(http, scope).apply {
            attach("https://zod.test", poll = false)
            runBlocking {
                refresh()
                loadRange(0L, 1_000L)
                refreshTasks()
            }
        }
        beforeOpen?.invoke(calendar, orrery)
        try {
            runComposeUiTest {
                setContent {
                    CompositionLocalProvider(
                        LocalGrubberyInstall provides grubbery,
                        LocalShipCookie provides cookie,
                        LocalUriHandler provides object : UriHandler {
                            override fun openUri(uri: String) { did += "open $uri" }
                        },
                    ) {
                        TalonTheme(darkTheme = false) {
                            AppsSettingsScreen(
                                mail = null, calendar = calendar, orrery = orrery, assistantOff = assistantOff,
                                latticeInstalled = latticeProbe ?: { did += "asked lattice"; latticeHere },
                                groupsInstalled = { groupsHere },
                                pendingPermits = pendingPermits,
                                onInstallGroups = installGroups,
                                onAddOrrery = { did += "add orrery"; orreryHere = true; Result.success(Unit) },
                                shipUrl = shipUrl, inApp = inApp, onBack = {},
                                latticeKey = memoryKey, onNewLatticeKey = renewKey,
                            )
                        }
                    }
                }
                block()
            }
        } finally {
            // Joined, not just cancelled: work still running on a closed db
            // fails a later test as an uncaught exception.
            kotlinx.coroutines.runBlocking { scope.coroutineContext[kotlinx.coroutines.Job]!!.let { it.cancel(); it.join() } }
            io.nisfeb.talon.urbit.closeAfter(db)
            tmp.deleteRecursively()
        }
    }

    private fun ComposeUiTest.shows(text: String) = onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.row(name: String, state: String) =
        waitUntil(timeoutMillis = 5_000) { onAllNodes(hasText(name) and hasText(state)).fetchSemanticsNodes().isNotEmpty() || (shows(name) && shows(state)) }

    @Test
    fun `each app says whether it answers, and Groups is installed where it is missing`() = apps {
        row("Lattice", "working")
        row("Groups", "not installed")
        assertTrue(shows("Chat runs on Groups, which this node does not have."))
        onNodeWithText("Install").performClick()
        waitUntil(timeoutMillis = 5_000) { shows("Installed Groups.") }
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("not installed").fetchSemanticsNodes().isEmpty() }
        assertTrue("install groups" in did && onAllNodesWithText("Install").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun `a failed install says why, and the app stays missing`() = apps(installGroups = { Result.failure(IllegalStateException("The ship would not fetch it.")) }) {
        row("Groups", "not installed")
        onNodeWithText("Install").performClick()
        waitUntil(timeoutMillis = 5_000) { shows("The ship would not fetch it.") }
        assertTrue(shows("not installed"))
    }

    // The exception's own text was the line: a URL and a class name.
    @Test
    fun `an install the network cut is said calmly and with no URL`() = apps(
        installGroups = { Result.failure(kotlinx.io.IOException("Connect timeout has expired [url=https://ship.test/~/channel/1]")) },
    ) {
        row("Groups", "not installed")
        onNodeWithText("Install").performClick()
        waitUntil(timeoutMillis = 5_000) { shows("The install did not finish: your Groundwire node is slow or out of reach.") }
        assertTrue(!shows("url="))
    }

    @Test
    fun `missing Lattice is fetched with Grubbery, and missing is only offered where it can be`() {
        latticeHere = false
        groupsHere = true
        apps(grubbery = { did += "grubbery"; latticeHere = true; Result.success(Unit) }) {
            row("Lattice", "not installed")
            onNodeWithText("Install").performClick()
            waitUntil(timeoutMillis = 5_000) { shows("Grubbery and its apps are here.") }
            assertEquals(listOf("grubbery"), did.filter { it == "grubbery" })
        }
    }

    @Test
    fun `without the Grubbery install, missing Lattice offers no dead button`() {
        latticeHere = false
        groupsHere = true
        apps {
            row("Lattice", "not installed")
            assertTrue(onAllNodesWithText("Install").fetchSemanticsNodes().isEmpty())
        }
    }

    @Test
    fun `missing Orrery is added to the shell, then says where its settings live`() {
        groupsHere = true
        apps(withOrrery = true) {
            row("Orrery", "not installed")
            onNodeWithText("Install").performClick()
            waitUntil(timeoutMillis = 5_000) { shows("Added Orrery to your Grubbery shell.") }
            waitUntil(timeoutMillis = 5_000) { shows("Feed Orrery from Settings, under Assistant.") }
            assertTrue("add orrery" in did)
        }
    }

    // 2026-11-10: someone looked here for Orrery to turn it on, found
    // nothing, and bought Armillary credit hoping it would appear.
    @Test
    fun `with the assistant off, Orrery is listed as off with where to turn it on`() {
        groupsHere = true
        apps(assistantOff = true) {
            row("Orrery", "off")
            assertTrue(shows("Turn on Groundwire Assistant in Settings, under Assistant, to use it."))
            assertTrue(onAllNodesWithText("Install").fetchSemanticsNodes().isEmpty(), "nothing to install: it may be on the node already")
        }
    }

    @Test
    fun `permits open on the ship, and Check again asks each app afresh`() = apps {
        row("Lattice", "working")
        onNodeWithText("Open permits on your node").performClick()
        assertTrue("open https://zod.test/~/login?redirect=/apps/grubbery/permits" in did, did.toString())
        val asked = did.count { it == "asked lattice" }
        onNodeWithText("Check again").performClick()
        waitUntil(timeoutMillis = 5_000) { did.count { it == "asked lattice" } > asked }
    }

    @Test
    fun `signed out, the permits page is only mentioned`() = apps(shipUrl = null) {
        waitUntil(timeoutMillis = 5_000) { shows("Sign in to a node to reach its permits page.") }
        assertTrue(!shows("Open permits on your node"))
    }

    // sneagan, 2026-10-19: the assistants' memory key. Made on first use;
    // revoked by the owner, made again only here, at their word.
    private val key = kotlinx.coroutines.flow.MutableStateFlow<io.nisfeb.talon.data.LatticeKeyEntity?>(null)

    @Test
    fun `no key yet, no memory row`() = apps(memoryKey = key) {
        waitForIdle()
        assertTrue(onAllNodesWithText("Assistant memory").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun `a working key is said, and offers nothing`() {
        key.value = io.nisfeb.talon.data.LatticeKeyEntity("~zod", "k1", "k1.s")
        apps(memoryKey = key, renewKey = { did += "renew"; Result.success(Unit) }) {
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Assistant memory").fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText("The assistants remember in Lattice with this install's own key.").assertExists()
            assertTrue(onAllNodesWithText("Make a new key").fetchSemanticsNodes().isEmpty())
        }
    }

    @Test
    fun `a revoked key is said, and a new one is made at the owner's word`() {
        key.value = io.nisfeb.talon.data.LatticeKeyEntity("~zod", "k1", "k1.s", revoked = true)
        apps(memoryKey = key, renewKey = {
            did += "renew"
            key.value = io.nisfeb.talon.data.LatticeKeyEntity("~zod", "k2", "k2.s")
            Result.success(Unit)
        }) {
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Make a new key").fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText("Lattice refused this app's key", substring = true).assertExists()
            onNodeWithText("Make a new key").performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Made a new key. The assistants remember again.").fetchSemanticsNodes().isNotEmpty() }
            assertEquals(listOf("renew"), did.filter { it == "renew" })
            onNodeWithText("The assistants remember in Lattice with this install's own key.").assertExists()
        }
    }

    @Test
    fun `a new key the ship will not make says why, and leaves the offer`() {
        key.value = io.nisfeb.talon.data.LatticeKeyEntity("~zod", "k1", "k1.s", revoked = true)
        apps(memoryKey = key, renewKey = { Result.failure(io.nisfeb.talon.ai.LatticeError.Refused(409, "keys: 50 at most")) }) {
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Make a new key").fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText("Make a new key").performClick()
            waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("The key was not made", substring = true).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText("keys: 50 at most", substring = true).assertExists()
            onNodeWithText("Make a new key").assertExists()
        }
    }

    @Test
    fun `missing Calendar after loadRange and refreshTasks 404 never shows no reason given`() {
        groupsHere = true
        calendarHere = false
        apps(withCalendar = true) {
            row("Calendar", "not installed")
            assertTrue(!shows("no reason given"), "empty 404 body must not show 'no reason given'")
        }
    }

    @Test
    fun `installed apps waiting for Grubbery permissions show needs approval with Review permissions and no Install`() {
        groupsHere = true
        latticeHere = false
        calendarHere = false
        apps(
            withCalendar = true,
            grubbery = { Result.success(Unit) },
            pendingPermits = { listOf("/apps/calendar", "/apps/lattice") },
        ) {
            row("Calendar", "needs approval")
            row("Lattice", "needs approval")
            assertTrue(shows("Installed on your Groundwire node, waiting for permissions approval."))
            assertTrue(onAllNodesWithText("Install").fetchSemanticsNodes().isEmpty(), "already installed, needs approval only")
            assertTrue(!shows("not installed"))
            assertEquals(2, onAllNodesWithText("Review permissions").fetchSemanticsNodes().size)
            onAllNodesWithText("Review permissions").onFirst().performClick()
            assertTrue("open https://zod.test/~/login?redirect=/apps/grubbery/permits" in did, did.toString())
        }
    }

    @Test
    fun `Review permissions opens the in-app permits sheet when supported and re-checks on close`() {
        groupsHere = true
        latticeHere = false
        var stillPending = true
        apps(
            inApp = true,
            cookie = "session=x",
            pendingPermits = { if (stillPending) listOf("/apps/lattice") else emptyList() },
        ) {
            row("Lattice", "needs approval")
            onNodeWithText("Review permissions").performClick()
            waitUntil(timeoutMillis = 5_000) { shows("Permissions") && onAllNodesWithText("Close").fetchSemanticsNodes().isEmpty() }
            assertTrue(did.none { it.startsWith("open ") }, "in-app sheet, not external browser: $did")
            // Approve while sheet is open, then close it -> screen re-probes automatically.
            stillPending = false
            latticeHere = true
            onNodeWithContentDescription("Close").performClick()
            row("Lattice", "working")
            assertTrue(onAllNodesWithText("Review permissions").fetchSemanticsNodes().isEmpty())
        }
    }

    @Test
    fun `a failed probe shows unavailable instead of Not asked yet`() {
        groupsHere = true
        apps(latticeProbe = { error("Your Groundwire node could not be asked.") }) {
            row("Lattice", "unavailable")
            assertTrue(shows("Could not check this app on your Groundwire node."))
            assertTrue(shows("Your Groundwire node could not be asked."))
            assertTrue(!shows("Not asked yet."))
        }
    }

    @Test
    fun `opening Apps re-checks stale missing repos and updates them to working`() {
        groupsHere = true
        orreryHere = false
        apps(
            withOrrery = true,
            beforeOpen = { _, _ ->
                // Simulate Orrery finishing installation after the earlier probe saw 404.
                orreryHere = true
            },
        ) {
            row("Orrery", "working")
            assertTrue(!shows("not installed"))
        }
    }
}
