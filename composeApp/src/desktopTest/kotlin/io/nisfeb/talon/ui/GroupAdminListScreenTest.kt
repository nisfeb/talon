package io.nisfeb.talon.ui

import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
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
import io.nisfeb.talon.ui.screens.GroupAdminListScreen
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
 * The groups this ship runs: listed from the ship with their size,
 * opened, a new one made, and a load that fails said to have failed.
 */
@OptIn(ExperimentalTestApi::class)
class GroupAdminListScreenTest {
    private val opened: MutableList<String> = java.util.concurrent.CopyOnWriteArrayList()

    private fun group(title: String, members: String) =
        """{"meta":{"title":"$title","description":"","image":"#223344","cover":""},"admins":["admin"],"seats":{$members},"admissions":{"privacy":"private"}}"""

    private var repoUnderTest: TlonChatRepo? = null

    private fun admin(prepare: FakeShip.() -> Unit = {}, block: ComposeUiTest.(FakeShip) -> Unit) {
        val tmp = createTempDirectory(prefix = "talon-adminlist-").toFile()
        val db = Room.databaseBuilder<AppDatabase>(File(tmp, "t.db").absolutePath)
            .setDriver(BundledSQLiteDriver()).fallbackToDestructiveMigration(dropAllTables = true).build()
        val ship = FakeShip("~zod").apply {
            scries["groups/v2/groups"] = """{"~zod/garden":{},"~nec/book-club":{},"~bus/elsewhere":{}}"""
            scries["groups/v2/groups/~zod/garden"] = group("The Garden", """"~zod":{"roles":[]},"~nec":{"roles":[]},"~bus":{"roles":[]}""")
            scries["groups/v2/groups/~nec/book-club"] = group("Book Club", """"~zod":{"roles":["admin"]}""")
            scries["groups/v2/groups/~bus/elsewhere"] = group("Elsewhere", """"~zod":{"roles":[]},"~bus":{"roles":["admin"]}""")
        }.apply(prepare)
        val repo = TlonChatRepo(db).apply { attachForTest(ship.channel, "~zod") }
        repoUnderTest = repo
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        ship.channel.events().launchIn(scope)
        try {
            runComposeUiTest {
                setContent { TalonTheme(darkTheme = false) { GroupAdminListScreen(repo = repo, onBack = {}, onOpenGroup = { opened += it }) } }
                block(ship)
            }
        } finally {
            runBlocking { repo.stopAndJoinForTest() }
            scope.cancel()
            io.nisfeb.talon.urbit.closeAfter(db)
            tmp.deleteRecursively()
        }
    }

    private fun ComposeUiTest.shows(text: String) = onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
    private fun ComposeUiTest.showing(text: String) = waitUntil(timeoutMillis = 5_000) { shows(text) }

    @Test
    fun `the groups sit together in one card, as wide as its rows`() = admin {
        showing("The Garden")
        val card = onNodeWithTag("admin-groups").fetchSemanticsNode().boundsInRoot
        val root = onRoot().fetchSemanticsNode().boundsInRoot
        assertTrue(card.left > root.left && card.right < root.right, "inset from the page")
        assertTrue(card.bottom < root.bottom, "no taller than its groups")
        val px = onNodeWithTag("admin-groups").captureToImage().toPixelMap()
        assertEquals(io.nisfeb.talon.ui.theme.talonColors(false).surfaceVariant.toArgb(), px[px.width / 2, 6].toArgb())
    }

    @Test
    fun `the groups we host or administer are listed with their size, and open`() = admin {
        showing("The Garden")
        assertTrue(shows("3 members") && shows("Book Club") && shows("1 member"))
        assertTrue(!shows("Elsewhere"), "a group we only belong to is not ours to run")
        onNodeWithText("Book Club").performClick()
        assertEquals(listOf("~nec/book-club"), opened.toList())
    }

    @Test
    fun `with nothing to run, it says so`() = admin(prepare = { scries["groups/v2/groups"] = "{}" }) {
        showing("You don't run any groups yet. Start one")
        assertEquals(1, onAllNodesWithText("Start a group").fetchSemanticsNodes().size)
        assertTrue(onAllNodesWithContentDescription("New group").fetchSemanticsNodes().isNotEmpty(), "the plus stays in the bar")
    }

    // A group that could not be read was left out, so a group we run
    // vanished from here (and lost its Pin) for five minutes.
    @Test
    fun `a group the ship could not read fails the list rather than leaving it out`() =
        admin(prepare = { scries.remove("groups/v2/groups/~nec/book-club") }) {
            showing("Couldn't load groups")
            assertTrue(shows("~nec/book-club could not be read"))
            assertTrue(!shows("You don't run any groups yet"))
        }

    @Test
    fun `a list the ship will not give says it failed, rather than spinning, and Try again asks again`() = admin(prepare = { scries.remove("groups/v2/groups") }) { ship ->
        showing("Couldn't load groups")
        ship.scries["groups/v2/groups"] = """{"~zod/garden":{},"~nec/book-club":{},"~bus/elsewhere":{}}"""
        onNodeWithText("Try again").performClick()
        showing("The Garden")
    }

    @Test
    fun `a new group is made with its title, then opened`() = admin(prepare = {
        answerApi = { method, path, _ -> if (method == "PUT" && path.startsWith("/spider/groups/group-create-thread/")) "{}" else null }
    }) { ship ->
        showing("The Garden")
        onNodeWithContentDescription("New group").performClick()
        onNodeWithText("Create").assertIsNotEnabled()
        onNode(hasSetTextAction() and hasText("Title")).performTextInput("Seed Swap")
        onNodeWithText("Create").performClick()
        waitUntil(timeoutMillis = 5_000) { opened.isNotEmpty() }
        assertTrue(opened.single().startsWith("~zod/v"), opened.toString())
        val made = ship.api.single { it.startsWith("PUT /spider/") }
        assertTrue("\"title\":\"Seed Swap\"" in made && "\"title\":\"General\"" in made, made)
    }

    // Its short name is the end of its id, in every link to it, and cannot
    // change once made (sneagan asked for it, 2026-11-01).
    @Test
    fun `a new group takes the short name given, as typed into one`() = admin(prepare = {
        answerApi = { method, path, _ -> if (method == "PUT" && path.startsWith("/spider/groups/group-create-thread/")) "{}" else null }
    }) { ship ->
        showing("The Garden")
        onNodeWithContentDescription("New group").performClick()
        onNode(hasSetTextAction() and hasText("Title")).performTextInput("Seed Swap")
        onNode(hasSetTextAction() and hasText("Short name (optional)")).performTextInput("Seed Swap")
        showing("~zod/seed-swap")
        onNodeWithText("Create").performClick()
        waitUntil(timeoutMillis = 5_000) { opened.isNotEmpty() }
        assertEquals(listOf("~zod/seed-swap"), opened.toList())
        val made = ship.api.single { it.startsWith("PUT /spider/") }
        assertTrue("\"groupId\":\"~zod/seed-swap\"" in made, made)
    }

    @Test
    fun `a short name already one of ours is said, and nothing is sent`() = admin { ship ->
        showing("The Garden")
        onNodeWithContentDescription("New group").performClick()
        onNode(hasSetTextAction() and hasText("Title")).performTextInput("Another garden")
        onNode(hasSetTextAction() and hasText("Short name (optional)")).performTextInput("garden")
        onNodeWithText("Create").performClick()
        showing("~zod/garden is already one of your groups. Choose another short name.")
        assertTrue(ship.api.none { it.startsWith("PUT /spider/") } && opened.isEmpty())
    }

    @Test
    fun `a short name that is not one says what to change, and Create waits`() = admin { _ ->
        showing("The Garden")
        onNodeWithContentDescription("New group").performClick()
        onNode(hasSetTextAction() and hasText("Title")).performTextInput("Lives")
        onNode(hasSetTextAction() and hasText("Short name (optional)")).performTextInput("9lives")
        showing("Start with a lowercase letter.")
        onNodeWithText("Create").assertIsNotEnabled()
    }

    @Test
    fun `a group the ship will not make says why, and the dialog stays`() = admin { _ ->
        showing("The Garden")
        onNodeWithContentDescription("New group").performClick()
        onNode(hasSetTextAction() and hasText("Title")).performTextInput("Seed Swap")
        onNodeWithText("Create").performClick()
        waitUntil(timeoutMillis = 5_000) { shows("HTTP 404") }
        assertTrue(shows("New group") && opened.isEmpty())
    }

    // The page waited ten to twenty seconds: every group in the list was
    // read again on its own, though %groups sends each one whole in it.
    @Test
    fun `a list that holds every group whole is read once`() = admin(prepare = {
        val garden = scries.getValue("groups/v2/groups/~zod/garden")
        val club = scries.getValue("groups/v2/groups/~nec/book-club")
        val elsewhere = scries.getValue("groups/v2/groups/~bus/elsewhere")
        scries["groups/v3/groups"] = """{"~zod/garden":$garden,"~nec/book-club":$club,"~bus/elsewhere":$elsewhere}"""
    }) { ship ->
        showing("The Garden")
        assertTrue(shows("Book Club") && !shows("Elsewhere"))
        assertTrue(ship.scried.none { it.startsWith("groups/v3/groups/~") || it.startsWith("groups/v2/groups/~") }, "${ship.scried}")
    }

    @Test
    fun `the one add opens the new-group form`() = admin {
        showing("The Garden")
        onNodeWithContentDescription("New group").performClick()
        waitUntil(timeoutMillis = 5_000) { shows("New group") && shows("Title") }
    }

    private fun withRequest(ship: FakeShip) {
        ship.scries["groups/v2/groups/~zod/garden"] =
            """{"meta":{"title":"The Garden","description":"","image":"#223344","cover":""},"admins":["admin"],"seats":{"~zod":{"roles":[]}},""" +
                """"admissions":{"privacy":"private","banned":{"ships":[],"ranks":[]},"invited":{},"pending":{},"requests":{"~nec":{"requestedAt":0,"story":[]}}}}"""
    }

    @Test
    fun `a group with requests leads, says how many, and the rest say nothing is waiting`() = admin(prepare = { withRequest(this) }) {
        showing("1 request")
        val garden = onNodeWithText("The Garden").fetchSemanticsNode().boundsInRoot.top
        val book = onNodeWithText("Book Club").fetchSemanticsNode().boundsInRoot.top
        assertTrue(garden < book, "the group with a request is first")
        assertTrue(shows("Nothing waiting"))
        assertTrue(shows("Groups you run. What needs an answer is at the top."))
    }

    @Test
    fun `there is one way to add a group`() = admin {
        showing("The Garden")
        assertEquals(1, onAllNodesWithContentDescription("New group").fetchSemanticsNodes().size)
        assertTrue(onAllNodesWithText("Start a group").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun `a list the ship will not give is an error card, with Details and the one Try again`() = admin(prepare = { scries.remove("groups/v2/groups") }) {
        showing("Couldn't load groups: your Groundwire node does not have that.")
        assertTrue(!shows("HTTP 404") && !shows("scry groups"))
        onNodeWithText("Details").performClick()
        assertTrue(shows("scry groups/v2/groups: HTTP 404"))
        assertEquals(1, onAllNodesWithText("Try again").fetchSemanticsNodes().size)
    }

    @Test
    fun `a refresh that fails over a list keeps the list and shows the card above it`() = admin { ship ->
        showing("The Garden")
        ship.scries.remove("groups/v2/groups")
        onNodeWithContentDescription("Refresh").performClick()
        showing("Couldn't refresh")
        assertTrue(shows("The Garden") && shows("Details"))
    }

    @Test
    fun `approving takes the request off the list at once`() = admin(prepare = { withRequest(this) }) { ship ->
        showing("1 request")
        ship.holdPoke = 800
        val run = Thread { runCatching { runBlocking { repoUnderTest!!.approveRequest("~zod/garden", "~nec") } } }.also { it.start() }
        waitUntil(timeoutMillis = 3_000) { !shows("1 request") }
        assertTrue(ship.pokesTo("groups").isEmpty(), "gone before the ship answered")
        run.join()
        assertTrue(shows("Nothing waiting") && !shows("1 request"))
    }

    @Test
    fun `a refusal puts the request back`() = admin(prepare = { withRequest(this); refuse = { if (it.app == "groups") "not allowed" else null } }) { ship ->
        showing("1 request")
        ship.holdPoke = 800
        var failed: Throwable? = null
        val run = Thread { failed = runCatching { runBlocking { repoUnderTest!!.denyRequest("~zod/garden", "~nec") } }.exceptionOrNull() }.also { it.start() }
        waitUntil(timeoutMillis = 3_000) { !shows("1 request") }
        run.join()
        waitUntil(timeoutMillis = 3_000) { shows("1 request") }
        assertTrue(failed != null, "the refusal reaches the caller")
    }
    private fun pendingOf(flag: String) =
        repoUnderTest!!.adminGroupsFlow.value!!.first { it.flag == flag }.pendingShips

    private fun withRequestsInTwoGroups(ship: FakeShip) {
        withRequest(ship)
        ship.scries["groups/v2/groups/~nec/book-club"] =
            """{"meta":{"title":"Book Club","description":"","image":"#223344","cover":""},"admins":["admin"],"seats":{"~zod":{"roles":["admin"]}},""" +
                """"admissions":{"privacy":"private","banned":{"ships":[],"ranks":[]},"invited":{},"pending":{},"requests":{"~nec":{"requestedAt":0,"story":[]}}}}"""
    }

    private fun ComposeUiTest.requestCards() = onAllNodesWithText("1 request", substring = true).fetchSemanticsNodes().size

    @Test
    fun `resolving a request in one group leaves the same ship's request in another`() = admin(prepare = { withRequestsInTwoGroups(this) }) { ship ->
        waitUntil(timeoutMillis = 5_000) { requestCards() == 2 }
        runBlocking { repoUnderTest!!.approveRequest("~zod/garden", "~nec") }
        assertTrue(pendingOf("~zod/garden").isEmpty())
        assertEquals(setOf("~nec"), pendingOf("~nec/book-club"), "the other group still has its request")
        waitUntil(timeoutMillis = 3_000) { requestCards() == 1 }
    }

    @Test
    fun `a refused resolve in one group does not touch the same ship in another`() =
        admin(prepare = { withRequestsInTwoGroups(this); refuse = { if (it.app == "groups") "not allowed" else null } }) { ship ->
            waitUntil(timeoutMillis = 5_000) { requestCards() == 2 }
            ship.holdPoke = 800
            val run = Thread { runCatching { runBlocking { repoUnderTest!!.denyRequest("~zod/garden", "~nec") } } }.also { it.start() }
            waitUntil(timeoutMillis = 3_000) { pendingOf("~zod/garden").isEmpty() }
            assertEquals(setOf("~nec"), pendingOf("~nec/book-club"), "the other group is not emptied while it waits")
            run.join()
            assertEquals(setOf("~nec"), pendingOf("~zod/garden"))
            assertEquals(setOf("~nec"), pendingOf("~nec/book-club"))
        }

    @Test
    fun `a refusal for a request that was not listed adds nothing`() =
        admin(prepare = { withRequest(this); refuse = { if (it.app == "groups") "not allowed" else null } }) { _ ->
            showing("1 request")
            val failed = runCatching { runBlocking { repoUnderTest!!.approveRequest("~zod/garden", "~bus") } }.exceptionOrNull()
            assertTrue(failed != null, "the refusal reaches the caller")
            assertEquals(setOf("~nec"), pendingOf("~zod/garden"), "no phantom request for a ship that was never listed")
        }
}
