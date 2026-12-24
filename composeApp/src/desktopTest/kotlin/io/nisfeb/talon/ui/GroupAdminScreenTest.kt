package io.nisfeb.talon.ui

import androidx.compose.ui.test.ComposeUiTest
import kotlin.test.assertEquals
import kotlinx.coroutines.launch
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.nisfeb.talon.call.CallController
import io.nisfeb.talon.call.CallEngineProvider
import io.nisfeb.talon.data.AppDatabase
import io.nisfeb.talon.ui.screens.GroupAdminScreen
import io.nisfeb.talon.ui.theme.TalonTheme
import io.nisfeb.talon.urbit.FakeShip
import io.nisfeb.talon.urbit.TlonChatRepo
import io.nisfeb.talon.urbit.UrbitSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Running a group we host: what the admin screen shows from the ship's
 * own record of the group, and the poke each action sends.
 */
@OptIn(ExperimentalTestApi::class)
class GroupAdminScreenTest {
    private val flag = "~zod/garden"

    /** The group as %groups returns it: us hosting, a member, a ban, an invite and a request. */
    private val record = """{
        "meta":{"title":"The Garden","description":"growing things","image":"","cover":""},
        "admins":["admin"],
        "seats":{"~zod":{"roles":[],"joined":0},"~nec":{"roles":[],"joined":0}},
        "admissions":{"privacy":"private",
          "banned":{"ships":["~dopzod"],"ranks":[]},
          "invited":{"~mastyr-bottec":{"token":"0v2.abc","at":"~2026"}},
          "pending":{"~rallec-tadpur":[]},
          "requests":{"~wicrys-bortel":{"requestedAt":0}}}}"""

    /** [rooms], when given, is %trunk's list of lines this ship hosts, and turns calling on. */
    /** [group] null: the ship will not give the group, until a test sets it. */
    /** [flag] another ship's group: a line there is asked of that ship. */
    private fun admin(
        me: String = "~zod",
        rooms: String? = null,
        group: String? = record,
        flag: String = this.flag,
        /** The row to open once the group shows: the short page's rows each open one page. */
        page: String? = null,
        block: ComposeUiTest.(FakeShip) -> Unit,
    ) {
        val tmp = createTempDirectory(prefix = "talon-admin-").toFile()
        val db = Room.databaseBuilder<AppDatabase>(File(tmp, "t.db").absolutePath)
            .setDriver(BundledSQLiteDriver()).fallbackToDestructiveMigration(dropAllTables = true).build()
        val ship = FakeShip("~zod").apply {
            if (group != null) scries["groups/v2/groups/$flag"] = group
            scries["trunk/version"] = """{"wire":9}"""
            scries["trunk/policy"] = "{}"
            scries["trunk/sfu"] = """{"base":"https://sfu.zod.test","configured":"true"}"""
            scries["trunk/rooms"] = rooms ?: "[]"
            scries["trunk/lines"] = "[]"
        }
        val repo = TlonChatRepo(db).apply { attachForTest(ship.channel, "~zod"); notes.attach(ship.channel) }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        ship.channel.events().launchIn(scope)
        val calls = rooms?.let {
            CallController(
                UrbitSession(ship.http, ship.session).apply { tryRestore("~zod") },
                CallEngineProvider { error("no media") },
                joinAskTimeoutMs = 500,
            )
                .apply { start() }
        }
        try {
            runComposeUiTest {
                calls?.let { c -> waitUntil(timeoutMillis = 10_000) { c.wire.value == 9 && c.shipSfuBase.value.isNotEmpty() } }
                setContent {
                    TalonTheme(darkTheme = false) {
                        GroupAdminScreen(db = db, repo = repo, flag = flag, onBack = {}, me = me, callController = calls)
                    }
                }
                if (group != null) waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("The Garden", substring = true).fetchSemanticsNodes().isNotEmpty() }
                page?.let { open(it) }
                block(ship)
            }
        } finally {
            calls?.stop()
            scope.cancel()
            io.nisfeb.talon.urbit.closeAfter(db, repo)
            tmp.deleteRecursively()
        }
    }

    /** Tap the row [page] on the short page. */
    private fun ComposeUiTest.open(page: String) {
        onNodeWithText(page).performScrollTo().performClick()
        waitForIdle()
    }

    private fun ComposeUiTest.shows(text: String) =
        onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    /** Tap the [n]th node reading [text], and wait for the poke to [app] it sends. */
    private fun ComposeUiTest.pressFor(ship: FakeShip, text: String, n: Int = 0, app: String = "groups"): String {
        val before = ship.pokesTo(app).size
        val node = onAllNodesWithText(text)[n]
        runCatching { node.performScrollTo() } // a dialog's buttons have nothing to scroll
        node.performClick()
        waitUntil(timeoutMillis = 5_000) { ship.pokesTo(app).size > before }
        return ship.pokesTo(app).last().json.toString()
    }

    // ─── channels ─────────────────────────────────────────────

    /** The group with its roles and one channel, General, open to every member. */
    private val withChannels = record.trimEnd().removeSuffix("}") + """,
        "roles":{"admin":{"meta":{"title":"Admin","description":"","image":"","cover":""}},
                 "gardener":{"meta":{"title":"Gardeners","description":"","image":"","cover":""}}},
        "channels":{"chat/~zod/general":{"meta":{"title":"General","description":"talk","image":"","cover":""},
                    "added":1700000000000,"section":"default","readers":[],"join":true}}}"""

    private val nest = "chat/~zod/general"

    /** Open General's settings; [writers] is what this ship's %channels says of who may post, null for nothing. */
    private fun ComposeUiTest.openGeneral(ship: FakeShip, writers: String? = "[]") {
        writers?.let { ship.scries["channels/v5/$nest/perm"] = """{"writers":$it,"group":"$flag"}""" }
        open("Channels")
        onNodeWithText("Settings").performScrollTo().performClick()
        waitUntil(timeoutMillis = 5_000) { shows("Who can post") }
        waitUntil(timeoutMillis = 5_000) { !shows("Asking your Groundwire node…") }
    }

    private fun ComposeUiTest.toggle(label: String) = onNode(isToggleable() and hasText(label))

    /** Toggle [label]'s switch or box and wait for the poke to [app] it sends. */
    private fun ComposeUiTest.flip(ship: FakeShip, label: String, app: String): FakeShip.Poke {
        val before = ship.pokesTo(app).size
        toggle(label).performClick()
        waitUntil(timeoutMillis = 5_000) { ship.pokesTo(app).size > before }
        return ship.pokesTo(app).last()
    }

    private fun ComposeUiTest.says(text: String) = onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    // A new channel's short name ends its id (sneagan, 2026-11-01). A
    // notebook has none to give: %notes names it from its title.
    @Test
    fun `a new channel takes the short name given, and a notebook asks for none`() = admin { ship ->
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithContentDescription("New channel").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithContentDescription("New channel").performClick()
        val inDialog = androidx.compose.ui.test.hasAnyAncestor(androidx.compose.ui.test.isDialog())
        onNode(hasSetTextAction() and hasText("Title") and inDialog).performTextInput("Town hall")
        onNode(hasSetTextAction() and hasText("Short name (optional)") and inDialog).performTextInput("town-hall")
        waitUntil(timeoutMillis = 5_000) { shows("chat/~zod/town-hall") }
        onNodeWithText("Notebook").performClick()
        waitUntil(timeoutMillis = 5_000) { !shows("Short name (optional)") }
        onNodeWithText("Chat").performClick()
        onNodeWithText("Create").performClick()
        waitUntil(timeoutMillis = 5_000) { ship.pokesTo("channels").isNotEmpty() }
        val create = ship.pokesTo("channels").map { it.json.toString() }.first { "\"create\"" in it }
        assertTrue("\"name\":\"town-hall\"" in create && "\"group\":\"$flag\"" in create, create)
    }

    @Test
    fun `an admin decides who can post in a channel, a role at a time`() = admin(group = withChannels) { ship ->
        openGeneral(ship)
        val only = flip(ship, "Everyone in the group can post", "channels")
        assertEquals("channel-action-2", only.mark)
        assertEquals("""{"channel":{"nest":"$nest","action":{"add-writers":["admin"]}}}""", only.json.toString())
        waitUntil(timeoutMillis = 5_000) { shows("Gardeners") }
        assertEquals("""{"channel":{"nest":"$nest","action":{"add-writers":["gardener"]}}}""", flip(ship, "Gardeners", "channels").json.toString())
        assertEquals("""{"channel":{"nest":"$nest","action":{"del-writers":["admin"]}}}""", flip(ship, "Admin", "channels").json.toString())
        // The last role left cannot be unticked: none is everyone.
        toggle("Gardeners").assertIsNotEnabled()
        assertEquals("""{"channel":{"nest":"$nest","action":{"del-writers":["gardener"]}}}""", flip(ship, "Everyone in the group can post", "channels").json.toString())
    }

    @Test
    fun `who can read is the group's, sent to it`() = admin(group = withChannels) { ship ->
        openGeneral(ship)
        assertEquals(
            """{"group":{"flag":"$flag","a-group":{"channel":{"nest":"$nest","a-channel":{"add-readers":["admin"]}}}}}""",
            flip(ship, "Everyone in the group can read", "groups").json.toString(),
        )
    }

    @Test
    fun `a new title goes with the rest of the channel as the group had it`() = admin(group = withChannels) { ship ->
        openGeneral(ship)
        onNode(hasSetTextAction() and hasText("General")).performTextReplacement("Chat")
        val saved = pressFor(ship, "Save title and description")
        assertEquals(
            """{"group":{"flag":"$flag","a-group":{"channel":{"nest":"$nest","a-channel":{"edit":{"meta":{"title":"Chat","description":"talk","image":"","cover":""},"added":1700000000000,"section":"default","readers":[],"join":true}}}}}}""",
            saved,
        )
    }

    @Test
    fun `a channel is deleted only once that is confirmed`() = admin(group = withChannels) { ship ->
        openGeneral(ship)
        onNodeWithText("Delete channel").performClick()
        waitUntil(timeoutMillis = 5_000) { shows("Delete General?") }
        onNodeWithText("Cancel").performClick()
        assertTrue(ship.pokesTo("groups").none { "del" in it.json.toString() })
        onNodeWithText("Delete channel").performClick()
        waitUntil(timeoutMillis = 5_000) { shows("Delete General?") }
        assertEquals(
            """{"group":{"flag":"$flag","a-group":{"channel":{"nest":"$nest","a-channel":{"del":null}}}}}""",
            pressFor(ship, "Delete"),
        )
    }

    @Test
    fun `a channel this ship has not joined says so, and posting is not offered`() = admin(group = withChannels) { ship ->
        openGeneral(ship, writers = null) // %channels has no such channel here: 404
        assertTrue(says("hasn't joined this channel"))
        assertTrue(onAllNodes(isToggleable() and hasText("Everyone in the group can post")).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun `a ship that fails to say who can post says so, not that it has not joined`() = admin(group = withChannels) { ship ->
        ship.failScry = { it.endsWith("/perm") }
        openGeneral(ship, writers = null)
        assertTrue(says("didn't say who can post"))
        assertTrue(!says("hasn't joined"))
        assertTrue(onAllNodes(isToggleable() and hasText("Everyone in the group can post")).fetchSemanticsNodes().isEmpty())
    }

    // A notebook is %notes', not a %channels channel: asking %channels
    // who may post in one always failed, and said to join a notebook the
    // owner had written in that day.
    @Test
    fun `a notebook says everyone who reads it writes in it, and its readers are still set`() = admin(
        group = record.trimEnd().removeSuffix("}") + """,
            "roles":{"admin":{"meta":{"title":"Admin","description":"","image":"","cover":""}}},
            "channels":{"notes/~zod/journal":{"meta":{"title":"Journal","description":"","image":"","cover":""},
                        "added":1700000000000,"section":"default","readers":[],"join":true}}}""",
    ) { ship ->
        open("Channels")
        onNodeWithText("Settings").performScrollTo().performClick()
        waitUntil(timeoutMillis = 5_000) { shows("Who can post") }
        assertTrue(says("everyone who can read it can also write in it"))
        assertTrue(ship.scried.none { it.startsWith("channels/") }, ship.scried.toString())
        assertTrue(onAllNodes(isToggleable() and hasText("Everyone in the group can post")).fetchSemanticsNodes().isEmpty())
        assertEquals(
            """{"group":{"flag":"$flag","a-group":{"channel":{"nest":"notes/~zod/journal","a-channel":{"add-readers":["admin"]}}}}}""",
            flip(ship, "Everyone in the group can read", "groups").json.toString(),
        )
    }

    @Test
    fun `a member who is no admin is shown no channel settings`() = admin(me = "~nec", group = withChannels) {
        assertTrue(!shows("Channels") && !shows("Settings"))
    }

    @Test
    fun `a change the ship refuses is said`() = admin(group = withChannels) { ship ->
        ship.refuse = { if (it.app == "channels") "not an admin" else null }
        openGeneral(ship)
        toggle("Everyone in the group can post").performClick()
        waitUntil(timeoutMillis = 5_000) { says("Your Groundwire node did not take it") }
    }

    @Test
    fun `a change of roles adds before it takes away, and finishes when the screen goes`() = runBlocking {
        val tmp = createTempDirectory(prefix = "talon-admin-").toFile()
        val db = Room.databaseBuilder<AppDatabase>(File(tmp, "t.db").absolutePath)
            .setDriver(BundledSQLiteDriver()).fallbackToDestructiveMigration(dropAllTables = true).build()
        val ship = FakeShip("~zod")
        val repo = TlonChatRepo(db).apply { attachForTest(ship.channel, "~zod") }
        val events = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        ship.channel.events().launchIn(events)
        try {
            // A busy ship: each poke takes a while to be answered.
            ship.refuse = { Thread.sleep(300); null }
            val screen = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            screen.launch { repo.setChannelWriters(nest, setOf("admin"), setOf("gardener")) }
            kotlinx.coroutines.delay(100)
            screen.cancel()
            kotlinx.coroutines.withTimeout(10_000) { while (ship.pokesTo("channels").size < 2) kotlinx.coroutines.delay(20) }
            assertEquals(
                listOf("add-writers", "del-writers"),
                ship.pokesTo("channels").map { it.json.toString().substringAfter("\"action\":{\"").substringBefore('"') },
                "never open to everyone in between",
            )
        } finally {
            events.cancel()
            io.nisfeb.talon.urbit.closeAfter(db, repo)
            tmp.deleteRecursively()
        }
    }

    @Test
    fun `the ship's record of the group is laid out in full`() = admin {
        for (t in listOf("2 people, 2 invited", "~wicrys-bortel wants to join", "1 person")) {
            assertTrue(says(t), "the short page says $t")
        }
        open("Invite")
        for (t in listOf("Invited · 2", "~mastyr-bottec", "~rallec-tadpur")) assertTrue(shows(t), "shows $t")
        assertTrue(shows("Private — members must be invited or request access."))
        onNodeWithContentDescription("Back").performClick()
        open("Requests")
        assertTrue(shows("Requests · 1") && shows("~wicrys-bortel"))
        onNodeWithContentDescription("Back").performClick()
        open("Banned")
        assertTrue(shows("Banned · 1") && shows("~dopzod"))
        onNodeWithContentDescription("Back").performClick()
        open("Members")
        assertTrue(shows("Members · 2") && shows("~nec"))
    }

    // Making someone an admin was behind a long-press alone, and nobody
    // found it: "there's no way to make someone an admin".
    @Test
    fun `a member's Manage button makes them an admin, by role, and only them`() = admin(page = "Members") { ship ->
        onNodeWithContentDescription("Manage ~nec").performScrollTo().performClick()
        waitForIdle()
        val made = pressFor(ship, "Make admin")
        assertTrue("\"~nec\"" in made && "add-roles" in made && "[\"admin\"]" in made, made)
        assertTrue("~zod" !in made.substringAfter("ships"), "not the host: $made")
    }

    // A comet's @p is the fifty-six characters its word name replaces:
    // "administration member lists both still show comet @p".
    @Test
    fun `a comet member is shown by its word name, its actions too`() {
        val comet = Mnemonym.shipForNym(
            "..bespoke.unnerved.describe.convince.inhale.charade.relieve.obey.reword.dislodge.hereby.kazoo",
        )!!
        admin(page = "Members", group = record.replace("\"~nec\":{", "\"$comet\":{")) {
            // One dot or two: another test may have marked it Groundwire.
            waitUntil(timeoutMillis = 5_000) { says("bespoke...kazoo") }
            onNodeWithContentDescription("bespoke...kazoo", substring = true).performScrollTo().performClick()
            waitForIdle()
            assertTrue(shows("Make admin"))
            assertTrue(!shows(comet), "no @p on screen")
            onNodeWithText("Kick").performClick()
            waitUntil(timeoutMillis = 5_000) { says("kazoo?") }
            assertTrue(!says(comet), "nor in the question")
        }
    }

    // The member's menu listed role ids where the group has titles for them.
    @Test
    fun `a member's roles are named by their titles`() =
        admin(page = "Members", group = withChannels.replace("\"~nec\":{\"roles\":[]", "\"~nec\":{\"roles\":[\"gardener\"]")) {
            onAllNodesWithText("~nec", substring = true)[0].performScrollTo().performTouchInput { longClick() }
            waitUntil(timeoutMillis = 5_000) { shows("Roles: Gardeners") }
        }

    @Test
    fun `tapping a member opens the same actions`() = admin(page = "Members") {
        onNodeWithText("~nec").performScrollTo().performClick()
        waitForIdle()
        assertTrue(shows("Make admin") && shows("Kick") && shows("Ban"))
    }

    @Test
    fun `a member who is no admin is offered no Manage button`() = admin(me = "~nec") {
        assertTrue(
            onAllNodes(androidx.compose.ui.test.hasContentDescription("Manage", substring = true)).fetchSemanticsNodes().isEmpty(),
        )
    }

    @Test
    fun `accepting a request lets them in by name`() = admin(page = "Requests") { ship ->
        val yes = pressFor(ship, "Accept")
        assertTrue("~wicrys-bortel" in yes && "approve" in yes, yes)
    }

    @Test
    fun `denying a request turns them away by name`() = admin(page = "Requests") { ship ->
        val no = pressFor(ship, "Deny")
        assertTrue("~wicrys-bortel" in no && "deny" in no, no)
    }

    @Test
    fun `a ban is lifted by name`() = admin(page = "Banned") { ship ->
        val unban = pressFor(ship, "Unban")
        assertTrue("~dopzod" in unban && "del-ships" in unban, unban)
    }

    @Test
    fun `an approval the ship refuses says why, and the request is still there`() = admin(page = "Requests") { ship ->
        ship.refuse = { if (it.app == "groups") "not allowed" else null }
        onAllNodesWithText("Accept")[0].performScrollTo().performClick()
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("not allowed", substring = true).fetchSemanticsNodes().isNotEmpty() }
        waitUntil(timeoutMillis = 5_000) { shows("~wicrys-bortel") }
    }

    @Test
    fun `an unban the ship refuses says why, and the ban stands`() = admin(page = "Banned") { ship ->
        ship.refuse = { if (it.app == "groups") "not allowed" else null }
        onAllNodesWithText("Unban")[0].performScrollTo().performClick()
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("not allowed", substring = true).fetchSemanticsNodes().isNotEmpty() }
        waitUntil(timeoutMillis = 5_000) { shows("~dopzod") }
    }

    @Test
    fun `a refusal outlasts the next action's refresh, until dismissed`() = admin(page = "Requests") { ship ->
        ship.refuse = { if (it.app == "groups") "not allowed" else null }
        onAllNodesWithText("Accept")[0].performScrollTo().performClick()
        val refused = { onAllNodesWithText("not allowed", substring = true).fetchSemanticsNodes().isNotEmpty() }
        waitUntil(timeoutMillis = 5_000, condition = refused)
        ship.refuse = { null }
        onNodeWithContentDescription("Back").performClick()
        open("Banned")
        pressFor(ship, "Unban")
        val reads = ship.scried.size
        waitUntil(timeoutMillis = 5_000) { ship.scried.size > reads }
        waitForIdle()
        assertTrue(refused(), "the unban's refresh is not an answer to the approval")
        onNodeWithText("Dismiss").performClick()
        waitUntil(timeoutMillis = 5_000) { !refused() }
    }

    @Test
    fun `revoking takes back a link invite by its token and a direct one by name`() = admin(page = "Invite") { ship ->
        val token = pressFor(ship, "Revoke", n = 0)
        assertTrue("0v2.abc" in token, token)
        val direct = pressFor(ship, "Revoke") // the first row is gone at once
        assertTrue("~rallec-tadpur" in direct, direct)
    }

    @Test
    fun `saving the metadata sends the new title`() = admin { ship ->
        onNode(hasSetTextAction() and hasText("The Garden")).performTextReplacement("The Orchard")
        val meta = pressFor(ship, "Save")
        assertTrue("The Orchard" in meta && "growing things" in meta, meta)
    }

    @Test
    fun `an admin's page shows picture, name and about, and rows for the rest, and none of the old long page`() = admin {
        for (t in listOf("Change picture", "Change cover", "Save")) assertTrue(shows(t), "shows $t")
        for (t in listOf("Channels", "Members", "Invite", "Requests", "Banned")) assertTrue(shows(t), "a row for $t")
        assertTrue(!says("Image URL or #RRGGBB") && !says("Metadata"), "the old long page is gone")
        assertTrue(!shows("Accept") && !shows("Unban"), "the rest is a tap in")
    }

    @Test
    fun `a row opens its page, and Back returns with the draft kept`() = admin {
        onNode(hasSetTextAction() and hasText("The Garden")).performTextReplacement("The Orchard")
        open("Channels")
        assertTrue(!shows("Change picture"), "the page replaces the short one")
        onNodeWithContentDescription("Back").performClick()
        waitForIdle()
        assertTrue(shows("Change picture"))
        onNode(hasSetTextAction() and hasText("The Orchard")).assertExists()
        onNodeWithText("Save").assertIsEnabled()
    }

    @Test
    fun `a member sees no Save, no Invite and no Banned`() = admin(me = "~nec") {
        assertTrue(shows("Members"))
        for (t in listOf("Save", "Invite", "Banned", "Requests", "Channels", "Change picture")) assertTrue(!shows(t), "no $t")
    }

    @Test
    fun `Requests shows its count on the row and opens the list with Accept and Deny`() = admin {
        onNodeWithText("1").assertExists() // the count on the row, and the list below says the same
        open("Requests")
        assertTrue(shows("Requests · 1") && shows("Accept") && shows("Deny"))
    }

    @Test
    fun `a changed picture is sent with the rest as it was`() = admin { ship ->
        onNodeWithText("Change picture").performClick()
        waitUntil(timeoutMillis = 5_000) { shows("Use a link or #RRGGBB") }
        onNodeWithText("Use a link or #RRGGBB").performClick()
        onNode(hasSetTextAction() and hasText("Link or colour")).performTextInput("#1A2B3C")
        onNodeWithText("Use").performClick()
        waitForIdle()
        val meta = pressFor(ship, "Save")
        assertTrue("\"image\":\"#1A2B3C\"" in meta && "The Garden" in meta && "growing things" in meta, meta)
    }

    @Test
    fun `a refused save says so in plain words and keeps the draft`() = admin { ship ->
        ship.refuse = { if (it.app == "groups") "not allowed" else null }
        onNode(hasSetTextAction() and hasText("The Garden")).performTextReplacement("The Orchard")
        onNodeWithText("Save").performClick()
        waitUntil(timeoutMillis = 5_000) { says("Couldn't save the group's details") }
        onNode(hasSetTextAction() and hasText("The Orchard")).assertExists()
        onNodeWithText("Save").assertIsEnabled()
    }

    // The write is the repo's (pokeAGroup carries), so a screen that goes mid-save
    // does not take it back. Only the refresh after it is the screen's, and the
    // next opening reads the group again.
    @Test
    fun `leaving during a save still finishes it`() = runBlocking {
        val tmp = createTempDirectory(prefix = "talon-admin-").toFile()
        val db = Room.databaseBuilder<AppDatabase>(File(tmp, "t.db").absolutePath)
            .setDriver(BundledSQLiteDriver()).fallbackToDestructiveMigration(dropAllTables = true).build()
        val ship = FakeShip("~zod")
        val repo = TlonChatRepo(db).apply { attachForTest(ship.channel, "~zod") }
        val events = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        ship.channel.events().launchIn(events)
        try {
            ship.refuse = { Thread.sleep(300); null }
            val screen = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            screen.launch { repo.updateGroupMeta(flag, "The Orchard", "growing things", "", "") }
            kotlinx.coroutines.delay(100)
            screen.cancel()
            kotlinx.coroutines.withTimeout(10_000) { while (ship.pokesTo("groups").isEmpty()) kotlinx.coroutines.delay(20) }
            assertTrue("The Orchard" in ship.pokesTo("groups").last().json.toString())
        } finally {
            events.cancel()
            io.nisfeb.talon.urbit.closeAfter(db, repo)
            tmp.deleteRecursively()
        }
    }

    @Test
    fun `an invite goes to the ship typed`() = admin(page = "Invite") { ship ->
        onNode(hasSetTextAction() and hasText("~address, or a word name")).performTextInput("~bus")
        val invite = pressFor(ship, "Invite", n = 1)
        assertTrue("~bus" in invite, invite)
    }

    private fun ComposeUiTest.memberMenu(ship: String) {
        onAllNodesWithText(ship, substring = true)[0].performScrollTo().performTouchInput { longClick() }
        waitUntil(timeoutMillis = 5_000) { shows("Roles: (none)") }
    }

    @Test
    fun `a member's menu makes them admin`() = admin(page = "Members") { ship ->
        memberMenu("~nec")
        val role = pressFor(ship, "Make admin")
        assertTrue("~nec" in role && "admin" in role, role)
    }

    @Test
    fun `kicking and banning each ask first, and cancelling sends nothing`() = admin(page = "Members") { ship ->
        memberMenu("~nec")
        onNodeWithText("Kick").performClick()
        waitUntil(timeoutMillis = 5_000) { shows("Kick ~nec?") }
        onNodeWithText("Cancel").performClick()
        waitForIdle()
        assertTrue(ship.pokesTo("groups").isEmpty(), "cancelled")

        memberMenu("~nec")
        onNodeWithText("Kick").performClick()
        waitUntil(timeoutMillis = 5_000) { shows("Kick ~nec?") }
        val kick = pressFor(ship, "Kick")
        assertTrue("~nec" in kick, kick)

        memberMenu("~nec")
        onNodeWithText("Ban").performClick()
        waitUntil(timeoutMillis = 5_000) { shows("Ban ~nec?") }
        val ban = pressFor(ship, "Ban")
        assertTrue("~nec" in ban && "add-ships" in ban, ban)
    }

    @Test
    fun `our own row as host offers nothing that can only fail`() = admin(page = "Members") {
        onAllNodesWithText("~zod", substring = true).fetchSemanticsNodes().size.let { assertTrue(it > 0) }
        onAllNodesWithText("~zod", substring = true)[0].performScrollTo().performTouchInput { longClick() }
        waitUntil(timeoutMillis = 5_000) { shows("Roles: (none)") }
        for (t in listOf("Make admin", "Kick", "Ban")) assertTrue(!shows(t), "no $t for the host")
    }

    // ─── new channels ─────────────────────────────────────────────

    private fun ComposeUiTest.offersNewChannel() =
        onAllNodesWithContentDescription("New channel").fetchSemanticsNodes().isNotEmpty()

    @Test
    fun `a member who is no admin is offered no new channel`() = admin(me = "~nec") {
        assertTrue(!offersNewChannel())
    }

    @Test
    fun `an admin who does not host is offered a new channel`() =
        admin(me = "~nec", group = record.replace(""""~nec":{"roles":[]""", """"~nec":{"roles":["admin"]""")) {
            assertTrue(offersNewChannel())
        }

    private fun ComposeUiTest.newChannel(kind: String?, title: String, description: String = "") {
        onNodeWithContentDescription("New channel").performClick()
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Title").fetchSemanticsNodes().isNotEmpty() }
        kind?.let { onNodeWithText(it).performClick() }
        onAllNodes(hasSetTextAction() and hasText("Title")).onLast().performTextInput(title) // the dialog's, over the group's own
        if (description.isNotEmpty()) onNode(hasSetTextAction() and hasText("Description (optional)")).performTextInput(description)
        onNodeWithText("Create").performClick()
    }

    @Test
    fun `a chat channel is made in the group, with its title and description`() = admin { ship ->
        newChannel(kind = null, title = "Seeds", description = "what to plant")
        waitUntil(timeoutMillis = 5_000) { ship.pokesTo("channels").isNotEmpty() }
        val create = ship.pokesTo("channels").map { it.json.toString() }.first { "\"create\"" in it }
        for (part in listOf("\"kind\":\"chat\"", "\"group\":\"$flag\"", "\"title\":\"Seeds\"", "\"description\":\"what to plant\"")) {
            assertTrue(part in create, "$part in $create")
        }
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Description (optional)").fetchSemanticsNodes().isEmpty() }
    }

    @Test
    fun `a gallery is a heap channel`() = admin { ship ->
        newChannel(kind = "Gallery", title = "Photos")
        waitUntil(timeoutMillis = 5_000) { ship.pokesTo("channels").isNotEmpty() }
        assertTrue("\"kind\":\"heap\"" in ship.pokesTo("channels").single().json.toString())
    }

    @Test
    fun `a notebook is made through the notes app, named by the host`() = admin { ship ->
        ship.answerApi = { method, path, _ ->
            if (method == "POST" && path == "/notes/~/v1/notebooks") """{"body":{"type":"notebook","notebook":{"flagName":"plans-2","host":"~zod","notebook":{"title":"Plans","id":1,"rootFolderId":2},"visibility":"private"}}}""" else null
        }
        newChannel(kind = "Notebook", title = "Plans")
        waitUntil(timeoutMillis = 5_000) { ship.api.any { it.startsWith("POST /notes/~/v1/notebooks") } }
        assertTrue(ship.api.single { !it.startsWith("GET ") }.contains("\"flagName\":\"garden\""), "made in this group")
        assertTrue(ship.pokesTo("channels").isEmpty())
    }

    @Test
    fun `a channel the ship refuses says why in the dialog, which stays`() = admin { ship ->
        ship.refuse = { if (it.app == "channels") "not an admin" else null }
        newChannel(kind = null, title = "Seeds")
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("not an admin", substring = true).fetchSemanticsNodes().isNotEmpty() }
        assertTrue(onAllNodesWithText("Description (optional)").fetchSemanticsNodes().isNotEmpty())
    }

    // ─── the group's party line ────────────────────────────────────

    /** A line this ship hosts for the group, as %trunk lists it. */
    private fun line(listen: Boolean = false, title: String = "The Garden", sfu: String = "", bound: Boolean = false) =
        """[{"name":"garden","title":"$title","listen":$listen,"sfu-base":"$sfu","custom-sfu":${sfu.isNotEmpty()},"members":["~zod","~nec"],"admins":["~zod"]""" +
            (if (bound) ""","group":{"ship":"~zod","name":"garden"}""" else "") + "}]"

    private fun ComposeUiTest.switchOf(label: String) {
        onAllNodesWithText(label)[0].performScrollTo()
        val y = onAllNodesWithText(label)[0].fetchSemanticsNode().boundsInRoot.center.y
        val switches = onAllNodes(isToggleable())
        switches[switches.fetchSemanticsNodes().indices.minBy { kotlin.math.abs(switches[it].fetchSemanticsNode().boundsInRoot.center.y - y) }].performClick()
    }

    private fun ComposeUiTest.trunkPoke(ship: FakeShip, containing: String): String {
        waitUntil(timeoutMillis = 5_000) { ship.pokesTo("trunk").any { containing in it.json.toString() } }
        return ship.pokesTo("trunk").last { containing in it.json.toString() }.json.toString()
    }

    @Test
    fun `the group's party line is switched on with its people`() = admin(page = "Party line", rooms = "[]") {
        waitUntil(timeoutMillis = 5_000) { shows("A voice room for the whole group. Every channel joins the same one.") }
        switchOf("A voice room for the whole group. Every channel joins the same one.")
        val on = trunkPoke(it, "configure-room")
        for (part in listOf("\"host\":\"~zod\"", "\"name\":\"garden\"", "\"open\":true", "\"title\":\"The Garden\"", "\"~nec\"")) {
            assertTrue(part in on, "$part in $on")
        }
    }

    @Test
    fun `a line another ship keeps, switched on and never answered, says that ship needs trunk`() = admin(page = "Party line", 
        rooms = "[]",
        flag = "~bus/garden",
        // We hold the admin role in ~bus's group.
        group = record.replace("\"~zod\":{\"roles\":[]", "\"~bus\":{\"roles\":[],\"joined\":0},\"~zod\":{\"roles\":[\"admin\"]"),
    ) {
        waitUntil(timeoutMillis = 5_000) { shows("A voice room for the whole group. Every channel joins the same one.") }
        switchOf("A voice room for the whole group. Every channel joins the same one.")
        assertTrue("\"host\":\"~bus\"" in trunkPoke(it, "configure-room"))
        waitUntil(timeoutMillis = 5_000) { says("which needs %trunk installed and running") }
        assertTrue(says("~bus hasn't answered."))
    }

    @Test
    fun `a line is opened to listeners, and its topic set`() = admin(page = "Party line", rooms = line()) {
        waitUntil(timeoutMillis = 5_000) { shows("Only group members can join.") }
        switchOf("Only group members can join.")
        assertTrue("\"listen\":true" in trunkPoke(it, "\"listen\":true"))
        onNode(hasSetTextAction() and hasText("Topic")).performScrollTo().performTextReplacement("Seed swap tonight")
        onNodeWithText("Set").performClick()
        assertTrue("Seed swap tonight" in trunkPoke(it, "Seed swap tonight"))
    }

    @Test
    fun `listening on, a link is asked for`() = admin(page = "Party line", rooms = line(listen = true)) {
        waitUntil(timeoutMillis = 5_000) { shows("Create listen link") }
        assertTrue(shows("A link expires on its own and can't be revoked early."))
        onNodeWithText("Create listen link").performScrollTo().performClick()
        assertTrue("\"name\":\"garden\"" in trunkPoke(it, "share-room"))
    }

    @Test
    fun `the group chooses its own server, and can go back to the host's`() = admin(page = "Party line", rooms = line(sfu = "https://ours.test")) {
        waitUntil(timeoutMillis = 5_000) { shows("https://ours.test · chosen by this group") }
        onNodeWithContentDescription("Server settings").performScrollTo().performClick()
        val base = onNode(hasSetTextAction() and hasText("https://your-sidecar"))
        base.performScrollTo().performTextInput("https://mine.test/")
        onNodeWithText("Use this server").assertIsNotEnabled()
        onNode(hasSetTextAction() and hasText("Shared secret")).performTextInput("s3cret")
        onNodeWithText("Use this server").performScrollTo().performClick()
        val chosen = trunkPoke(it, "https://mine.test")
        assertTrue("\"base\":\"https://mine.test\"" in chosen && "\"key\":\"s3cret\"" in chosen, chosen)

        onNodeWithContentDescription("Server settings").performScrollTo().performClick()
        onNodeWithText("Use the host's").performScrollTo().performClick()
        waitUntil(timeoutMillis = 5_000) { it.pokesTo("trunk").any { p -> "\"sfu\":null" in p.json.toString() && "\"keep-sfu\":false" in p.json.toString() } }
    }

    @Test
    fun `a member who is not an admin is only told whether there is a line`() = admin(page = "Party line", me = "~nec", rooms = line()) {
        waitUntil(timeoutMillis = 5_000) { shows("This group has a party line.") }
        assertTrue(!shows("Anyone with a link can listen"))
    }

    @Test
    fun `a line's gates are asked of its host, then set, and a muted ship unmuted`() = admin(page = "Party line", 
        rooms = line(bound = true),
        group = record.replaceFirst("\"admins\":", "\"roles\":{\"gardener\":{\"meta\":{\"title\":\"Gardener\"}}},\"admins\":"),
    ) { ship ->
        waitUntil(timeoutMillis = 5_000) { shows("Asking the host who may join and speak…") }
        trunkPoke(ship, "get-room-access")
        // The host's answer, on the controller's /calls subscription.
        runBlocking { ship.emit("""{"id":1,"response":"diff","json":{"access-state":{"from":"~zod","name":"garden","join":null,"speak":["gardener"],"muted":["~bus"]}}}""") }
        waitUntil(timeoutMillis = 5_000) { shows("Who can join") && shows("Muted on the line") }
        // Speaking is for gardeners already; joining opens to them too.
        onAllNodesWithText("Only these roles")[0].performScrollTo().performClick()
        val set = trunkPoke(ship, "set-room-access")
        assertTrue("\"join\":[]" in set && "\"speak\":[\"gardener\"]" in set, set)
        onNodeWithText("Unmute").performScrollTo().performClick()
        val unmute = trunkPoke(ship, "moderate-member")
        assertTrue("\"who\":\"~bus\"" in unmute && "\"mute\":false" in unmute, unmute)
    }

    @Test
    fun `a group the ship will not give says so, and Try again asks again`() = admin(group = null) { ship ->
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Couldn't load the group", substring = true).fetchSemanticsNodes().isNotEmpty() }
        assertTrue(!offersNewChannel(), "not until the group says who may")
        ship.scries["groups/v2/groups/$flag"] = record
        onNodeWithText("Try again").performClick()
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("The Garden", substring = true).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun `fuzzy filtering members finds a ship past the first page and lets an admin ban it`() {
        val seats = buildString {
            append("\"~zod\":{\"roles\":[\"admin\"],\"joined\":0}")
            for (i in 1..198) {
                val padded = i.toString().padStart(3, '0')
                append(",\"~mem$padded-palnet\":{\"roles\":[],\"joined\":0}")
            }
            append(",\"~zzspam-botnet\":{\"roles\":[],\"joined\":0}")
        }
        val bigGroup = """{
            "meta":{"title":"The Garden","description":"huge public group","image":"","cover":""},
            "admins":["admin"],
            "seats":{$seats},
            "admissions":{"privacy":"public","banned":{"ships":[],"ranks":[]},"invited":{},"pending":{},"requests":{}}}"""
        admin(page = "Members", group = bigGroup) { ship ->
            waitUntil(timeoutMillis = 5_000) { shows("Members · 200") }
            // Beyond the 50-row page, the bot isn't composed until filtered.
            assertTrue(!shows("~zzspam-botnet"), "not composed in first 50 before filtering")
            onNode(hasSetTextAction() and hasText("Filter members")).performScrollTo().performTextInput("spmbnt")
            waitUntil(timeoutMillis = 5_000) { shows("Members · 1 of 200") && shows("~zzspam-botnet") }

            // Ban straight from the filtered row without paging through 200 ships.
            onNodeWithText("~zzspam-botnet").performScrollTo().performClick()
            waitUntil(timeoutMillis = 5_000) { shows("Ban") }
            onNodeWithText("Ban").performClick()
            waitUntil(timeoutMillis = 5_000) { shows("Ban ~zzspam-botnet?") }
            ship.scries["groups/v2/groups/$flag"] = bigGroup
                .replace(",\"~zzspam-botnet\":{\"roles\":[],\"joined\":0}", "")
                .replace("\"banned\":{\"ships\":[]", "\"banned\":{\"ships\":[\"~zzspam-botnet\"]")
            val banPoke = pressFor(ship, "Ban")
            assertTrue("\"~zzspam-botnet\"" in banPoke, banPoke)
            waitUntil(timeoutMillis = 5_000) { shows("Members · 0 of 199") && shows("No members match \"spmbnt\".") }

            // Clearing the filter brings the full roster count back.
            onNodeWithContentDescription("Clear filter").performScrollTo().performClick()
            waitUntil(timeoutMillis = 5_000) { shows("Members · 199") }
        }
    }

    @Test
    fun `filtering a large banned list narrows to the matching ship for unbanning`() {
        val banned = (1..12).map { "\"~ban${it.toString().padStart(2, '0')}-palnet\"" } + "\"~zzbot-badguy\""
        val manyBanned = """{
            "meta":{"title":"The Garden","description":"","image":"","cover":""},
            "admins":["admin"],
            "seats":{"~zod":{"roles":["admin"],"joined":0}},
            "admissions":{"privacy":"public","banned":{"ships":[${banned.joinToString(",")}],"ranks":[]},"invited":{},"pending":{},"requests":{}}}"""
        admin(page = "Banned", group = manyBanned) { ship ->
            waitUntil(timeoutMillis = 5_000) { shows("Banned · 13") }
            onNode(hasSetTextAction() and hasText("Filter banned")).performScrollTo().performTextInput("bdgy")
            waitUntil(timeoutMillis = 5_000) { shows("Banned · 1 of 13") && shows("~zzbot-badguy") }
            val unbanPoke = pressFor(ship, "Unban")
            assertTrue("\"~zzbot-badguy\"" in unbanPoke, unbanPoke)
        }
    }

    @Test
    fun `New channel has a Cancel that sends nothing`() = admin { ship ->
        onNodeWithContentDescription("New channel").performClick()
        waitUntil(timeoutMillis = 5_000) { shows("Description (optional)") }
        onNodeWithText("Cancel").performClick()
        waitUntil(timeoutMillis = 5_000) { !shows("Description (optional)") }
        assertTrue(ship.pokesTo("channels").isEmpty())
    }

    @Test
    fun `the Party line row says whether it is on`() {
        admin(rooms = line()) { waitUntil(timeoutMillis = 5_000) { shows("On, everyone can join") } }
        admin(rooms = "[]") {
            waitUntil(timeoutMillis = 5_000) { shows("Off") }
            assertTrue(!shows("On, everyone can join"))
        }
    }
}
