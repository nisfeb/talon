package io.nisfeb.talon.ui

import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.nisfeb.talon.data.AppDatabase
import io.nisfeb.talon.ui.screens.GroupInvitesScreen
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
 * Group invites waiting for an answer: what each says of the group, and
 * accepting or declining it on the ship.
 */
@OptIn(ExperimentalTestApi::class)
class GroupInvitesScreenTest {
    private val init = """{"foreigns":{
        "~nec/garden":{"invites":[{"from":"~nec","valid":true}],
          "preview":{"meta":{"title":"The Garden","description":"growing things","image":"#336699","cover":""},"member-count":12,"privacy":"private"}},
        "~bus/lapsed":{"invites":[{"from":"~bus","valid":false}],"preview":{"meta":{"title":"Lapsed"}}}}}"""

    private fun invites(prepare: FakeShip.() -> Unit = {}, block: ComposeUiTest.(FakeShip) -> Unit) =
        invitesWith(prepare) { ship, _ -> block(ship) }

    /** What the invite card handed the share sheet; [shareSheet] says whether there is one. */
    private val shared = mutableListOf<String>()
    private var shareSheet = true
    private val sharer = TextSharer { text, _ -> if (shareSheet) { shared += text; true } else false }
    private val copied = java.util.concurrent.CopyOnWriteArrayList<String>()
    private val smsSent = java.util.concurrent.CopyOnWriteArrayList<String>()
    private var contactsImporter: DeviceContactsImporter = NoopDeviceContactsImporter
    private val friendInviteService = object : FriendInviteService {
        override val portalUrl = "https://portal.infinitum.systems/portal#sms-invites"
        override val isSignedIn = kotlinx.coroutines.flow.MutableStateFlow(true)
        override suspend fun sendSmsInvite(
            phoneE164: String,
            billingMode: SmsInviteBillingMode,
            expiresDays: Int,
        ): SmsInviteResult {
            smsSent += phoneE164
            return SmsInviteResult.Sent("inv_${smsSent.size}", maskPhoneNumber(phoneE164), billingMode.wireValue, "SENT")
        }
    }
    private val clipboard = object : androidx.compose.ui.platform.ClipboardManager {
        override fun getText(): androidx.compose.ui.text.AnnotatedString? = null
        override fun setText(annotatedString: androidx.compose.ui.text.AnnotatedString) { copied += annotatedString.text }
    }

    private val sentInvites = InMemorySentInvites()
    private val screenShown = androidx.compose.runtime.mutableStateOf(true)

    private fun invitesWith(prepare: FakeShip.() -> Unit = {}, block: ComposeUiTest.(FakeShip, TlonChatRepo) -> Unit) {
        val tmp = createTempDirectory(prefix = "talon-invites-").toFile()
        val db = Room.databaseBuilder<AppDatabase>(File(tmp, "t.db").absolutePath)
            .setDriver(BundledSQLiteDriver()).fallbackToDestructiveMigration(dropAllTables = true).build()
        val ship = FakeShip("~zod").apply { scries["groups-ui/v7/init"] = init }.apply(prepare)
        val repo = TlonChatRepo(db).apply { attachForTest(ship.channel, "~zod") }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        ship.channel.events().launchIn(scope)
        try {
            runComposeUiTest {
                setContent {
                    androidx.compose.runtime.CompositionLocalProvider(
                        LocalTextSharer provides sharer,
                        LocalFriendInviteService provides friendInviteService,
                        LocalDeviceContactsImporter provides contactsImporter,
                        LocalSentInvites provides sentInvites,
                        androidx.compose.ui.platform.LocalClipboardManager provides clipboard,
                    ) {
                        TalonTheme(darkTheme = false) { if (screenShown.value) GroupInvitesScreen(repo = repo, onBack = {}, ourShip = "~zod", ourName = "Zod") }
                    }
                }
                waitUntil(timeoutMillis = 5_000) { repo.invitesFlow.value != null || shows("Couldn't load invites") }
                block(ship, repo)
            }
        } finally {
            runBlocking { repo.stopAndJoinForTest() }
            scope.cancel()
            io.nisfeb.talon.urbit.closeAfter(db)
            tmp.deleteRecursively()
        }
    }

    private fun ComposeUiTest.shows(text: String) = onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun `an invite says who sent it, what the group is, and how big`() = invites {
        assertTrue(shows("from ~nec") && shows("growing things") && shows("12 members · Private"))
        assertTrue(!shows("Lapsed"), "an invite no longer valid is not offered")
    }

    @Test
    fun `accepting joins the group, and it waits as joining, not as an invite`() = invites { ship ->
        onNodeWithText("Accept").performClick()
        waitUntil(timeoutMillis = 5_000) { shows("Waiting for ~nec, which hosts the group, to answer your Groundwire node.") }
        assertTrue(onAllNodesWithText("Accept").fetchSemanticsNodes().isEmpty(), "nothing left to accept")
        val join = ship.pokesTo("groups").first { it.mark == "group-join" }.json.toString()
        assertTrue("\"flag\":\"~nec/garden\"" in join, join)
    }

    /** The Garden, accepted, with the ship still waiting on its host. */
    private val joining = """{"groups":{},"foreigns":{
        "~nec/garden":{"invites":[{"from":"~nec","valid":true}],"progress":"join",
          "preview":{"meta":{"title":"The Garden"},"member-count":12,"privacy":"private"}}}}"""

    // The invite stays valid on the ship while it waits, and %groups does
    // nothing with another join then. Listed as an invite it came back
    // after every refresh, was announced again, and was accepted again.
    @Test
    fun `a join the host has not answered is joining, not an invite, and is not announced again`() = invitesWith(
        prepare = { scries["groups-ui/v7/init"] = joining },
    ) { ship, repo ->
        assertTrue(shows("Joining") && shows("Waiting for ~nec, which hosts the group, to answer your Groundwire node."))
        assertTrue(onAllNodesWithText("Accept").fetchSemanticsNodes().isEmpty())
        assertTrue(repo.invitesFlow.value.orEmpty().isEmpty(), "nothing waits on an answer, so no badge counts it")
        val told = java.util.concurrent.CopyOnWriteArrayList<String>()
        repo.groupInviteListener = { told += it.flag }
        runBlocking { repo.refreshInvites(notify = true) }
        assertTrue(told.isEmpty(), "announced again: $told")

        // Stopped, the ship clears the join and the invite is back to answer.
        ship.scries["groups-ui/v7/init"] = init
        onNodeWithText("Stop joining").performClick()
        waitUntil(timeoutMillis = 5_000) { shows("Accept") }
        val cancel = ship.pokesTo("groups").single { it.mark == "group-cancel" }
        assertTrue(cancel.json.toString() == "\"~nec/garden\"", cancel.toString())
        assertTrue(!shows("Waiting for ~nec"))
    }

    // The ship's own answer (ricsul, 2026-09-29) for a join whose host
    // never acked it: invited by one ship, hosted on another, offline.
    @Test
    fun `a join the host never answered says who invited, who hosts, and why it waits`() = invites(
        prepare = {
            scries["groups-ui/v7/init"] = """{"groups":{},"foreigns":{
                "~sarhut/sovereign":{"invites":[{"flag":"~sarhut/sovereign","token":null,"from":"~tansyr-tilbus","note":null,"valid":true}],
                  "lookup":null,"progress":"join","token":null,"preview":{"meta":{"title":"Urbit Curious"}}},
                "~nec/garden":{"invites":[{"from":"~nec","valid":true}],"progress":"watch","preview":{"meta":{"title":"The Garden"}}}}}"""
        },
    ) {
        waitUntil(timeoutMillis = 5_000) { shows("Urbit Curious") }
        assertTrue(shows("from ~tansyr-tilbus") && shows("~sarhut is likely offline"))
        assertTrue(shows("~nec let your Groundwire node in. Getting the group.") && !shows("~nec is likely offline"))
    }

    @Test
    fun `a group already joined is not an invite, and a failed join says so`() = invites(
        prepare = {
            scries["groups-ui/v7/init"] = """{"groups":{"~nec/garden":{}},"foreigns":{
                "~nec/garden":{"invites":[{"from":"~nec","valid":true}],"progress":null,"preview":{"meta":{"title":"The Garden"}}},
                "~bus/stuck":{"invites":[{"from":"~bus","valid":true}],"progress":"error","preview":{"meta":{"title":"Stuck"}}}}}"""
        },
    ) {
        waitUntil(timeoutMillis = 5_000) { shows("Stuck") }
        assertTrue(!shows("The Garden"), "we are in it")
        assertTrue(shows("Joining it failed last time. Accept tries again."))
    }

    @Test
    fun `declining tells the ship and the invite goes`() = invites { ship ->
        onNodeWithText("Decline").performClick()
        waitUntil(timeoutMillis = 5_000) { shows("No pending invites to groups.") }
        val no = ship.pokesTo("groups").single()
        assertTrue(no.mark == "invite-decline" && "~nec/garden" in no.json.toString(), no.toString())
    }

    // A comet's @p is the fifty-six characters its word name replaces.
    @Test
    fun `a comet who invited us is named by its words`() {
        val comet = Mnemonym.shipForNym(
            "..bespoke.unnerved.describe.convince.inhale.charade.relieve.obey.reword.dislodge.hereby.kazoo",
        )!!
        invites(
            prepare = {
                scries["groups-ui/v7/init"] = """{"groups":{},"foreigns":{
                    "~bus/stuck":{"invites":[{"from":"$comet","valid":true}],"progress":null,"preview":{"meta":{"title":"Stuck"}}}}}"""
            },
        ) {
            waitUntil(timeoutMillis = 5_000) { shows("Stuck") }
            assertTrue(onAllNodesWithText("kazoo", substring = true).fetchSemanticsNodes().isNotEmpty(), "its word name")
            assertTrue(onAllNodesWithText(comet, substring = true).fetchSemanticsNodes().isEmpty(), "no @p on screen")
        }
    }

    @Test
    fun `a join the ship refuses says so, and the invite stays`() = invites(prepare = { refuse = { if (it.mark == "group-join") "group is full" else null } }) {
        onNodeWithText("Accept").performClick()
        waitUntil(timeoutMillis = 5_000) { shows("Couldn't join") }
        assertTrue(shows("The Garden") && !shows("Couldn't refresh"), "not dressed up as a refresh failure")
    }

    @Test
    fun `nothing waiting says so, and a refresh asks again`() = invites(prepare = { scries["groups-ui/v7/init"] = """{"foreigns":{}}""" }) { ship ->
        assertTrue(shows("No pending invites to groups."))
        val asked = ship.scried.count { it == "groups-ui/v7/init" }
        onNodeWithContentDescription("Refresh").performClick()
        waitUntil(timeoutMillis = 5_000) { ship.scried.count { it == "groups-ui/v7/init" } > asked }
    }

    @Test
    fun `invites the ship will not give say so rather than spinning, and Try again asks again`() = invites(prepare = { scries.remove("groups-ui/v7/init") }) { ship ->
        waitUntil(timeoutMillis = 5_000) { shows("Couldn't load invites") }
        assertTrue(!shows("No pending invites to groups."), "no answer is not no invites")
        ship.scries["groups-ui/v7/init"] = init
        onNodeWithText("Try again").performClick()
        waitUntil(timeoutMillis = 5_000) { shows("from ~nec") }
    }

    @Test
    fun `a refresh with no answer keeps the invites shown, and says it could not refresh`() = invites { ship ->
        ship.scries.remove("groups-ui/v7/init")
        onNodeWithContentDescription("Refresh").performClick()
        waitUntil(timeoutMillis = 5_000) { shows("Couldn't refresh") }
        assertTrue(shows("The Garden"), "the invite is still there")
    }

    @Test
    fun `Waiting says an invite handed to a mail or messages app was opened, not sent`() = invites {
        val at = java.time.LocalDate.of(2026, 12, 20).atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        sentInvites.add(SentInvite("email:a@b.co", "a@b.co", SentVia.Email, at))
        sentInvites.add(SentInvite("phone:+15552223333", "+1 555-222-3333", SentVia.TextOpened, at + 1))
        waitUntil(timeoutMillis = 5_000) { shows("Waiting") }
        waitForIdle()
        assertTrue(shows("Opened in email, Dec 20"), "the mail one")
        assertTrue(shows("Opened in messages, Dec 20"), "the messages one")
        assertTrue(!shows("Sent by email, Dec 20"))
    }

    @Test
    fun `Waiting lists what was sent, Resend sends it again, and dismissing removes it`() = invites {
        assertTrue(!shows("Waiting"), "nothing sent, no Waiting")
        val at = java.time.LocalDate.of(2026, 12, 20).atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        sentInvites.add(SentInvite("phone:+15552223333", "+1 555-222-3333", SentVia.Text, at))
        waitUntil(timeoutMillis = 5_000) { shows("Waiting") }
        assertTrue(shows("+1 555-222-3333") && shows("Sent by text, Dec 20"))
        onNodeWithText("Resend").performClick()
        waitUntil(timeoutMillis = 5_000) { smsSent.isNotEmpty() }
        assertEquals(listOf("+15552223333"), smsSent.toList())
        onNodeWithContentDescription("Dismiss +1 555-222-3333").performClick()
        waitUntil(timeoutMillis = 5_000) { !shows("Waiting") }
        assertTrue(sentInvites.all.value.isEmpty())
    }

    @Test
    fun `leaving midway, an accept finishes once after the screen is left`() = invitesWith(prepare = { holdPoke = 1_500 }) { ship, repo ->
        onNodeWithText("Accept").performClick()
        screenShown.value = false
        waitForIdle()
        waitUntil(timeoutMillis = 15_000) { repo.joiningFlow.value.any { it.flag == "~nec/garden" } }
        assertEquals(1, ship.pokesTo("groups").count { it.mark == "group-join" })
    }

    @Test
    fun `leaving midway, a decline finishes once after the screen is left`() = invitesWith(prepare = { holdPoke = 1_500 }) { ship, repo ->
        onNodeWithText("Decline").performClick()
        screenShown.value = false
        waitForIdle()
        waitUntil(timeoutMillis = 15_000) { repo.invitesFlow.value.orEmpty().none { it.flag == "~nec/garden" } }
        assertEquals(1, ship.pokesTo("groups").count { it.mark == "invite-decline" })
    }

    @Test
    fun `the field leads the screen under the title`() = invites {
        val title = onNodeWithText("Invites").fetchSemanticsNode().boundsInRoot.top
        val field = onNodeWithText("Email, phone or ~address").fetchSemanticsNode().boundsInRoot.top
        val groups = onNodeWithText("Invites to groups").fetchSemanticsNode().boundsInRoot.top
        assertTrue(title < field && field < groups, "title $title, field $field, groups $groups")
    }

    @Test
    fun `one tap hands the whole invite to the share sheet`() = invites {
        onNodeWithText("Share link").performClick()
        waitForIdle()
        val m = shared.single()
        assertTrue(m.startsWith("It's Zod.") && "Add me: ~zod" in m && GROUNDWIRE_INSTALL_URL in m, m)
    }

    @Test
    fun `with no share sheet the invite is copied, and the owner is told`() {
        shareSheet = false
        invites {
            onNodeWithText("Share link").performClick()
            waitUntil(timeoutMillis = 5_000) { shows("Invite copied") }
            assertTrue(shared.isEmpty())
            val m = copied.single()
            assertTrue("Add me: ~zod" in m && GROUNDWIRE_INSTALL_URL in m, "the whole invite, not an empty copy: $m")
        }
    }

    @Test
    fun `invites screen sends SMS invite by phone number and supports 1-tap contact invite alongside group invites`() {
        contactsImporter = DeviceContactsImporter {
            DeviceContactsResult.Loaded(
                listOf(DeviceContact("c1", "Mary Smith", phones = listOf("+15553334444"))),
            )
        }
        invites {
            onNodeWithText("Email, phone or ~address").performTextInput("+1 555-222-3333")
            onNodeWithText("Send invite").performClick()
            waitUntil(timeoutMillis = 5_000) { shows("SMS invite sent to +1••••••3333") }

            onNodeWithContentDescription("Pick a contact").performClick()
            waitUntil(timeoutMillis = 5_000) { shows("Mary Smith") }
            onNodeWithText("Invite").performClick()
            waitUntil(timeoutMillis = 5_000) { shows("SMS invite sent to +1••••••4444") }

            assertTrue(smsSent == listOf("+15552223333", "+15553334444"), "sent=$smsSent")
            // Existing group invites below the card remain reachable.
            assertTrue(shows("The Garden"))
        }
    }
}
