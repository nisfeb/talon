package io.nisfeb.talon.ui

import androidx.compose.material3.MaterialTheme
import io.nisfeb.talon.ui.theme.accentInk
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.nisfeb.talon.data.AppDatabase
import io.nisfeb.talon.data.ChannelGroupEntity
import io.nisfeb.talon.data.GroupEntity
import io.nisfeb.talon.data.MessageMediaEntity
import io.nisfeb.talon.data.notifyLevelOf
import io.nisfeb.talon.urbit.MediaCategory
import io.nisfeb.talon.ui.screens.GroupInfoPane
import io.nisfeb.talon.ui.theme.TalonTheme
import io.nisfeb.talon.urbit.FakeAiSettings
import io.nisfeb.talon.urbit.FakeShip
import io.nisfeb.talon.urbit.SettingsSyncImpl
import io.nisfeb.talon.urbit.TlonChatRepo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The pane beside a group channel: who is in it, inviting, notifications,
 * shared media and leaving. Each action is checked by the poke it sends.
 */
@OptIn(ExperimentalTestApi::class)
class GroupInfoPaneTest {
    private val flag = "~bus/crew"
    private val nest = "chat/~bus/general"

    private fun record(privacy: String, requests: String, roles: String) = """{
        "meta":{"title":"The Crew","description":"","image":"","cover":""},
        "admins":["admin"],
        "seats":{"~bus":{"roles":[],"joined":0},"~zod":{"roles":[$roles],"joined":0},"~nec":{"roles":[],"joined":0}},
        "admissions":{"privacy":"$privacy","banned":{"ships":[],"ranks":[]},"invited":{},"pending":{},"requests":{$requests}}}"""

    private val opened = mutableListOf<String>()
    private var quiet = androidx.compose.ui.graphics.Color.Unspecified
    private var accent = androidx.compose.ui.graphics.Color.Unspecified
    private var danger = androidx.compose.ui.graphics.Color.Unspecified

    /** The colour a text node was drawn in. */
    private fun colourOf(node: androidx.compose.ui.test.SemanticsNodeInteraction): androidx.compose.ui.graphics.Color {
        val results = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        node.fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult].action!!.invoke(results)
        return results.first().layoutInput.style.color
    }

    private fun ComposeUiTest.scrollTo(matcher: androidx.compose.ui.test.SemanticsMatcher) {
        onNode(androidx.compose.ui.test.hasScrollToNodeAction()).performScrollToNode(matcher)
        waitForIdle()
    }

    private val headings = listOf("This channel", "Notifications", "Shared media", "Group · The Crew", "Notifications for the whole group")

    private fun pane(
        whom: String = nest,
        groupFlag: String = flag,
        privacy: String = "private",
        requests: String = "",
        // Our own roles in the group.
        roles: String = "",
        media: List<String> = emptyList(),
        /** The group's picture field: a link, or a colour. */
        image: String? = null,
        /** The phone's page, which hosts the same pane under an Info bar. */
        screen: Boolean = false,
        // Closes the pane when set false: a write must outlive it.
        shown: androidx.compose.runtime.MutableState<Boolean> = androidx.compose.runtime.mutableStateOf(true),
        block: ComposeUiTest.(FakeShip, AppDatabase) -> Unit,
    ) {
        val tmp = createTempDirectory(prefix = "talon-info-").toFile()
        val db = Room.databaseBuilder<AppDatabase>(File(tmp, "t.db").absolutePath)
            .setDriver(BundledSQLiteDriver()).fallbackToDestructiveMigration(dropAllTables = true).build()
        val ship = FakeShip("~zod").apply { scries["groups/v2/groups/$groupFlag"] = record(privacy, requests, roles) }
        val sync = SettingsSyncImpl(db = db, aiSettings = FakeAiSettings()).apply { attach(ship.channel) }
        val repo = TlonChatRepo(db, settingsSync = sync).apply { attachForTest(ship.channel, "~zod") }
        runBlocking {
            db.groups().upsertGroups(listOf(GroupEntity(groupFlag, "The Crew", image)))
            if (whom.contains('/')) db.groups().upsertChannelGroups(listOf(ChannelGroupEntity(whom, groupFlag)))
            db.messageMedia().insertAll(media.mapIndexed { i, cat -> MessageMediaEntity(whom, "$i", "https://x.test/$i", cat, null, i.toLong(), "~bus") })
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        ship.channel.events().launchIn(scope)
        try {
            runComposeUiTest {
                setContent {
                    TalonTheme(darkTheme = false) {
                        quiet = MaterialTheme.colorScheme.onSurfaceVariant
                        accent = MaterialTheme.accentInk
                        danger = MaterialTheme.colorScheme.error
                        androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalClipboardManager provides object : androidx.compose.ui.platform.ClipboardManager {
                            override fun getText(): androidx.compose.ui.text.AnnotatedString? = null
                            override fun setText(annotatedString: androidx.compose.ui.text.AnnotatedString) { opened += "copied ${annotatedString.text}" }
                        }) {
                        if (shown.value && screen) io.nisfeb.talon.ui.screens.GroupInfoScreen(
                            db = db, repo = repo, whom = whom, onBack = {},
                            onOpenCategory = { opened += "media $it" },
                            onOpenMembers = { opened += "members" },
                        )
                        else if (shown.value) GroupInfoPane(
                            db = db, repo = repo, whom = whom,
                            onOpenCategory = { opened += "media $it" },
                            onOpenMembers = { opened += "members" },
                        )
                        }
                    }
                }
                block(ship, db)
            }
        } finally {
            scope.cancel()
            io.nisfeb.talon.urbit.closeAfter(db, repo)
            tmp.deleteRecursively()
        }
    }

    private fun ComposeUiTest.shows(text: String) = onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.showing(text: String) = waitUntil(timeoutMillis = 5_000) { shows(text) }

    @Test
    fun `it names the group and counts its members from the ship`() = pane { _, _ ->
        showing("3 members")
        showing("The Crew")
        onNodeWithText("Group members (3)").performClick()
        assertEquals(listOf("members"), opened)
        assertTrue(!shows("Join by code"), "a private group has no join code")
    }

    @Test
    fun `an admin moderates the group from its own page`() = pane(roles = "\"admin\"", requests = "\"~nec\":{\"requestedAt\":0,\"story\":[]}") { _, _ ->
        showing("3 members")
        row("Moderation")
        onNodeWithText("1 asking to join").assertExists()
        onNodeWithText("Moderation").performClick()
        assertEquals(listOf("members"), opened)
    }

    @Test
    fun `the host moderates too, and nobody waiting is not a zero`() = pane(whom = "chat/~zod/general", groupFlag = "~zod/own") { _, _ ->
        showing("3 members")
        row("Moderation")
        assertTrue(!shows("asking to join"))
    }

    @Test
    fun `a member is offered no moderation`() = pane { _, _ ->
        showing("3 members")
        row("Invite someone to the group")
        assertTrue(!shows("Moderation"))
    }

    @Test
    fun `a public group offers a code to join by`() = pane(privacy = "public") { _, _ ->
        showing("3 members")
        row("Join the group by code")
    }

    @Test
    fun `inviting sends the invite and says who went`() = pane { ship, _ ->
        showing("3 members")
        row("Invite someone to the group").performClick()
        onNode(hasSetTextAction()).performTextInput("~mastyr-bottec")
        onNodeWithText("Invite").performClick()
        showing("Invited")
        val invite = ship.pokesTo("groups").single()
        assertTrue("~mastyr-bottec" in invite.json.toString() && flag in invite.json.toString(), invite.json.toString())
    }

    @Test
    fun `every heading is one style, the quiet colour, and never the accent`() = pane(media = listOf("Photo")) { _, _ ->
        showing("3 members")
        for (h in headings) {
            scrollTo(androidx.compose.ui.test.isHeading() and androidx.compose.ui.test.hasText(h))
            val colour = colourOf(onNode(androidx.compose.ui.test.isHeading() and androidx.compose.ui.test.hasText(h)))
            assertEquals(quiet, colour, "$h is in the quiet colour")
            assertTrue(colour != accent, "$h is not the accent")
        }
    }

    @Test
    fun `the phone's Info page has the same headings`() = pane(screen = true) { _, _ ->
        showing("3 members")
        showing("Info")
        for (h in headings) {
            scrollTo(androidx.compose.ui.test.isHeading() and androidx.compose.ui.test.hasText(h))
            onNode(androidx.compose.ui.test.isHeading() and androidx.compose.ui.test.hasText(h)).assertExists()
        }
    }

    @Test
    fun `a notification level that is off is said in the heading`() = pane { _, _ ->
        showing("Notifications")
        onAllNodesWithText("Off")[0].performClick()
        showing("Notifications · off")
        onNode(androidx.compose.ui.test.isHeading() and androidx.compose.ui.test.hasText("Notifications · off")).assertExists()
        assertTrue(onAllNodesWithContentDescription("Notifications off").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun `every pressable row starts its label at the same place and is at least 48dp high`() = pane(
        roles = "\"admin\"", requests = "\"~nec\":{\"requestedAt\":0,\"story\":[]}",
    ) { _, _ ->
        showing("3 members")
        val labels = listOf("Group members (3)", "Moderation", "Invite someone to the group", "Group reference", "Leave group")
        val lefts = labels.map { l ->
            scrollTo(androidx.compose.ui.test.hasText(l))
            onAllNodesWithText(l, useUnmergedTree = true)[0].fetchSemanticsNode().boundsInRoot.left
        }
        assertEquals(1, lefts.map { it.toInt() }.toSet().size, "labels start at $lefts")
        for (l in labels.filter { it != "Group reference" }) {
            scrollTo(androidx.compose.ui.test.hasText(l))
            val node = onAllNodesWithText(l)[0].fetchSemanticsNode()
            val dp = node.layoutInfo.density.density
            assertTrue(node.boundsInRoot.height / dp >= 47.9f, "$l is ${node.boundsInRoot.height / dp} dp high")
        }
    }

    @Test
    fun `Leave group is in the error colour and still asks first`() = pane { ship, _ ->
        showing("3 members")
        scrollTo(androidx.compose.ui.test.hasText("Leave group"))
        assertEquals(danger, colourOf(onAllNodesWithText("Leave group", useUnmergedTree = true)[0]))
        onNodeWithText("Leave group").performClick()
        showing("Leave The Crew?")
        assertTrue(ship.pokesTo("groups").isEmpty())
    }

    @Test
    fun `a group whose picture is a colour draws its avatar in it`() = pane(image = "#264653") { _, _ ->
        showing("3 members")
        val title = onNodeWithText("general").fetchSemanticsNode().boundsInRoot
        val dp = onNodeWithText("general").fetchSemanticsNode().layoutInfo.density.density
        // The avatar is 72dp wide, 10dp above the title, centred on it.
        val shot = onRoot().captureToImage().toPixelMap()
        val px = shot[(title.center.x - 28 * dp).toInt(), (title.top - 10 * dp - 36 * dp).toInt()]
        assertEquals(androidx.compose.ui.graphics.Color(0xFF264653), px)
    }

    @Test
    fun `a notification level is kept here and on the ship`() = pane { ship, db ->
        showing("✓ Same as the group (Mentions only)")
        // The channel's options come first, the group's after them.
        onAllNodesWithText("All messages")[0].performClick()
        showing("✓ All messages")
        assertEquals("all", runBlocking { db.notifyPrefs().stream(nest).first()?.level })
        waitUntil(timeoutMillis = 5_000) { ship.pokesTo("settings").any { nest in it.json.toString() } }
    }

    @Test
    fun `shared media is counted by kind and opens that kind`() = pane(media = listOf("Photo", "Photo", "Link")) { _, _ ->
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithContentDescription("Photos").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithContentDescription("Photos").performClick()
        assertEquals(listOf("media ${MediaCategory.Photo}"), opened)
        assertTrue(onAllNodesWithContentDescription("Links").fetchSemanticsNodes().isNotEmpty())
        assertTrue(onAllNodesWithContentDescription("Videos").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun `each kind of shared media is drawn with its own icon and its count`() = pane(
        media = listOf("Photo", "Photo", "Video", "Gif", "Gif", "Gif", "Voice", "Audio", "File", "File", "Link"),
    ) { _, _ ->
        val kinds = listOf("Photos" to "2", "Videos" to "1", "GIFs" to "3", "Voice" to "1", "Audio" to "1", "Files" to "2", "Links" to "1")
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithContentDescription("Photos").fetchSemanticsNodes().isNotEmpty() }
        for ((word, count) in kinds) {
            onNode(androidx.compose.ui.test.hasScrollToNodeAction()).performScrollToNode(androidx.compose.ui.test.hasContentDescription(word))
            onNodeWithContentDescription(word).assertExists()
            // The count sits in the same cell as its icon.
            val icon = onNodeWithContentDescription(word, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            val counts = onAllNodesWithText(count).fetchSemanticsNodes().map { it.boundsInRoot }
            assertTrue(counts.any { it.center.x in icon.left..icon.right && kotlin.math.abs(it.center.y - icon.center.y) < 80f }, "$word shows $count")
        }
        assertTrue(!shows("📷") && !shows("🎙"), "no emoji icons")
    }

    /** A row further down the lazy list: scrolled to by the list, since it may not be composed yet. */
    private fun ComposeUiTest.row(text: String): androidx.compose.ui.test.SemanticsNodeInteraction {
        onNode(androidx.compose.ui.test.hasScrollToNodeAction()).performScrollToNode(androidx.compose.ui.test.hasText(text, substring = true))
        return onNodeWithText(text, substring = true)
    }

    /** The last row of a lazy list: scrolled to by the list, since it may not be composed yet. */
    private fun ComposeUiTest.leaveRow(): androidx.compose.ui.test.SemanticsNodeInteraction {
        onNode(androidx.compose.ui.test.hasScrollToNodeAction()).performScrollToNode(androidx.compose.ui.test.hasText("Leave group"))
        return onNodeWithText("Leave group")
    }

    @Test
    fun `leaving asks first, and goes once the ship agrees`() = pane { ship, db ->
        showing("3 members")
        leaveRow().performClick()
        showing("Leave The Crew?")
        onNodeWithText("Cancel").performClick()
        assertTrue(ship.pokesTo("groups").isEmpty())
        leaveRow().performClick()
        onNodeWithText("Leave").performClick()
        waitUntil(timeoutMillis = 5_000) { runBlocking { db.groups().getGroup(flag) } == null }
        assertEquals("group-leave", ship.pokesTo("groups").single().mark)
    }

    @Test
    fun `a leave the ship refuses says so, and the group stays`() = pane { ship, db ->
        ship.refuse = { if (it.mark == "group-leave") "not a member" else null }
        showing("3 members")
        leaveRow().performClick()
        onNodeWithText("Leave").performClick()
        showing("not a member")
        assertTrue(shows("Leave The Crew?"), "the dialog stays to say why")
        assertNotNull(runBlocking { db.groups().getGroup(flag) })
    }

    @Test
    fun `a DM has no group rows`() = pane(whom = "~bus") { _, _ ->
        showing("Notifications")
        assertTrue(!shows("Group members") && !shows("Invite someone") && !shows("Leave group") && !shows("Same as the group"))
        assertTrue(shows("No shared media yet"))
    }

    @Test
    fun `a group host is not offered Leave group`() = pane(whom = "chat/~zod/general", groupFlag = "~zod/own") { _, _ ->
        showing("3 members")
        assertTrue(!shows("Leave group"))
    }

    // sneagan, 2026-10-07: the pane headed the channel's settings with the
    // group's name and count, beside the group's members, invite and leave,
    // so what was whose was anyone's guess.
    @Test
    fun `the channel comes first by its own name, and the group's own things under the group`() = pane { _, _ ->
        showing("3 members")
        showing("general")
        showing("in The Crew")
        showing("This channel")
        showing("Notifications for the whole group")
        showing("Invite someone to the group")
    }

    private fun settingsPoke(ship: FakeShip, key: String) =
        ship.pokesTo("settings").map { it.json.toString() }.lastOrNull { key in it }

    // sneagan, 2026-10-07: "if that's per channel how do you set the whole
    // group's notification". The group's level is kept beside the channels'
    // and its channels follow it until one is given its own.
    @Test
    fun `the group's level is kept, its channels follow it, and a channel can go back to it`() = pane { ship, db ->
        showing("✓ Same as the group (Mentions only)")
        // The group's options are the second set.
        onAllNodesWithText("Off")[1].performClick()
        showing("✓ Same as the group (Off)")
        waitUntil(timeoutMillis = 5_000) { settingsPoke(ship, "group/$flag") != null }
        assertEquals(
            """{"put-entry":{"desk":"talon","bucket-key":"notify-prefs","entry-key":"group/~bus/crew","value":"{\"level\":\"none\"}"}}""",
            settingsPoke(ship, "group/$flag"),
        )
        assertEquals("none", runBlocking { db.notifyLevelOf(nest) }, "the channel follows the group")

        onAllNodesWithText("All messages")[0].performClick()
        waitUntil(timeoutMillis = 5_000) { runBlocking { db.notifyPrefs().levelFor(nest) } == "all" }
        assertEquals("all", runBlocking { db.notifyLevelOf(nest) }, "its own wins")

        onNodeWithText("Same as the group (Off)").performClick()
        waitUntil(timeoutMillis = 5_000) { runBlocking { db.notifyPrefs().levelFor(nest) } == null }
        waitUntil(timeoutMillis = 5_000) { settingsPoke(ship, "del-entry") != null }
        assertEquals(
            """{"del-entry":{"desk":"talon","bucket-key":"notify-prefs","entry-key":"chat/~bus/general"}}""",
            settingsPoke(ship, "del-entry"),
        )
        assertEquals("none", runBlocking { db.notifyLevelOf(nest) })
    }

    // The write runs on the repo's scope: closing the pane at once does not
    // take it along. Real time, not the test's virtual clock.
    @Test
    fun `a level chosen as the pane closes still reaches the ship`() {
        val shown = androidx.compose.runtime.mutableStateOf(true)
        pane(shown = shown) { ship, db ->
            showing("Notifications for the whole group")
            onAllNodesWithText("All messages")[1].performClick()
            shown.value = false
            waitForIdle()
            val until = System.currentTimeMillis() + 5_000
            while (settingsPoke(ship, "group/$flag") == null && System.currentTimeMillis() < until) Thread.sleep(50)
            assertTrue(settingsPoke(ship, "group/$flag")?.contains("all") == true, "the ship heard it")
            assertEquals("all", runBlocking { db.notifyPrefs().levelFor("group/$flag") })
        }
    }

    // Copied here, pasted in Talon's or Tlon's join box or in a chat (2026-10-09).
    @Test
    fun `the group's reference is copied in Tlon's form, for any group`() = pane { _, _ ->
        showing("3 members")
        row("Group reference")
        onNodeWithText("Copy").performClick()
        assertEquals(listOf("copied /1/group/$flag"), opened)
        showing("Copied")
    }

    /**
     * A user could not tell at first sight what in the pane could be
     * pressed: rows of plain text, and counts with an emoji. Each control
     * stands on a raised surface now, its colour just inside its edge not
     * the pane's just outside it.
     */
    @Test
    fun `everything that can be pressed stands out from the pane`() = pane(media = listOf("Photo")) { _, _ ->
        showing("Group members (3)")
        val controls = listOf("Same as the group", "Mentions only", "Group members (3)", "Invite someone to the group", "Leave group", "@Photos")
        for (label in controls) {
            onNode(androidx.compose.ui.test.hasScrollAction()).performScrollToNode(
                if (label.startsWith("@")) androidx.compose.ui.test.hasContentDescription(label.drop(1)) else androidx.compose.ui.test.hasText(label, substring = true),
            )
            waitForIdle()
            val node = if (label.startsWith("@")) onAllNodesWithContentDescription(label.drop(1))[0] else onAllNodesWithText(label, substring = true)[0]
            val b = node.fetchSemanticsNode().boundsInRoot
            val shot = onRoot().captureToImage().toPixelMap()
            val y = b.center.y.toInt()
            val inside = shot[b.left.toInt() + 3, y]
            val outside = shot[b.left.toInt() - 3, y]
            assertTrue(inside != outside, "$label: $inside inside, $outside beside it")
        }
    }

    @Test
    fun `a DM has no group reference`() = pane(whom = "~bus") { _, _ ->
        waitForIdle()
        assertTrue(!shows("Group reference"))
    }
}
