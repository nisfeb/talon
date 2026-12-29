package io.nisfeb.talon.ui

import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.nisfeb.talon.calendar.ShareOffer
import io.nisfeb.talon.calendar.Shares
import io.nisfeb.talon.data.AppDatabase
import io.nisfeb.talon.data.ChannelGroupEntity
import io.nisfeb.talon.data.ContactEntity
import io.nisfeb.talon.data.GroupEntity
import io.nisfeb.talon.data.MessageEntity
import io.nisfeb.talon.data.UnreadEntity
import io.nisfeb.talon.urbit.FakeAiSettings
import io.nisfeb.talon.urbit.FakeShip
import io.nisfeb.talon.urbit.SettingsSyncImpl
import io.nisfeb.talon.urbit.TlonChatRepo
import io.nisfeb.talon.urbit.closeAfter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals

/** The counts both shells put on the menu, from a real database and the ship's own answers. */
@OptIn(ExperimentalTestApi::class)
class NavBadgesTest {
    private val mail = MutableStateFlow<NavBadge?>(null)
    private val shares = MutableStateFlow<Shares?>(null)
    private val seen = InMemoryMenuSeenStore()
    private var badges = MenuBadges()

    private fun badges(seed: suspend AppDatabase.() -> Unit = {}, block: suspend ComposeUiTest.(AppDatabase, TlonChatRepo, FakeShip) -> Unit) {
        val tmp = createTempDirectory(prefix = "talon-badges-").toFile()
        val db = Room.databaseBuilder<AppDatabase>(File(tmp, "t.db").absolutePath)
            .setDriver(BundledSQLiteDriver()).fallbackToDestructiveMigration(dropAllTables = true).build()
        val ship = FakeShip("~zod")
        val sync = SettingsSyncImpl(db = db, aiSettings = FakeAiSettings()).apply { attach(ship.channel) }
        val repo = TlonChatRepo(db, settingsSync = sync).apply { attachForTest(ship.channel, "~zod") }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        ship.channel.events().launchIn(scope)
        runBlocking { db.seed() }
        try {
            runComposeUiTest {
                setContent {
                    badges = rememberMenuBadges(
                        db = db, repo = repo, ship = "~zod", menuSeen = seen,
                        mail = mail, shares = shares, assistantNews = MutableStateFlow(false), actions = emptyList(),
                    )
                }
                waitForIdle()
                block(db, repo, ship)
            }
        } finally {
            scope.cancel()
            closeAfter(db, repo)
            tmp.deleteRecursively()
        }
    }

    private fun ComposeUiTest.until(what: String, ok: () -> Boolean) = runCatching { waitUntil(timeoutMillis = 10_000) { ok() } }
        .getOrElse { throw AssertionError("never $what: $badges", it) }

    private suspend fun AppDatabase.chat(whom: String, unread: Int, sent: Long) {
        messages().upsert(MessageEntity(whom, "17014118450$sent", "~bus", sent, """[{"inline":["hi"]}]""", "/chat"))
        unreads().upsert(UnreadEntity(whom, count = unread, notifyCount = 0, recencyMs = sent))
    }

    @Test
    fun `the chats' unread messages add up, and reading one takes its number away`() = badges(seed = {
        chat("~bus", 3, 1)
        chat("~nec", 4, 2)
        // Unread, with no message here: the list has no row for it either.
        unreads().upsert(UnreadEntity("~wes", count = 50, notifyCount = 0, recencyMs = 3))
    }) { db, _, _ ->
        until("counted both") { badges.chats == 7 }
        db.unreads().delete("~bus")
        until("counted what is left") { badges.chats == 4 }
    }

    @Test
    fun `a channel of a group since left is not counted, as the list does not show it`() = badges(seed = {
        groups().upsertGroups(listOf(GroupEntity("~bus/live", "Live", null)))
        groups().upsertChannelGroups(listOf(ChannelGroupEntity("chat/~bus/general", "~bus/live", title = "General")))
        chat("chat/~bus/general", 2, 1)
        chat("chat/~old/gone", 99, 2)
    }) { _, repo, ship ->
        ship.scries["groups/v3/groups"] = """{"~bus/live":{"meta":{"title":"Live"},"channels":{"chat/~bus/general":{"meta":{"title":"General"}}}}}"""
        repo.bootstrapGroupsForTest()
        until("dropped the one left") { badges.chats == 2 }
    }

    @Test
    fun `a channel of a group since left is not counted while this session has no answer about groups`() = badges(seed = {
        groups().upsertGroups(listOf(GroupEntity("~bus/live", "Live", null)))
        groups().upsertChannelGroups(listOf(ChannelGroupEntity("chat/~bus/general", "~bus/live", title = "General")))
        chat("chat/~bus/general", 2, 1)
        chat("chat/~old/gone", 99, 2)
    }) { _, repo, _ ->
        until("counted the live one alone") { badges.chats == 2 }
        // The ship has no answer for the groups: still not counted.
        runCatching { repo.bootstrapGroupsForTest() }
        waitForIdle()
        assertEquals(false, repo.groupsKnown.value)
        assertEquals(2, badges.chats)
    }

    @Test
    fun `mail and offered calendars show theirs, and nothing until they have answered`() = badges { _, _, _ ->
        assertEquals(null, badges.badge(RailItem.Mail))
        assertEquals(null, badges.badge(RailItem.Calendar))
        mail.value = NavBadge(50, more = true)
        shares.value = Shares(offers = mapOf("a" to ShareOffer("~bus"), "b" to ShareOffer("~nec")))
        until("showed both") { badges.badge(RailItem.Mail)?.label == "50+" && badges.badge(RailItem.Calendar) == NavBadge(2) }
    }

    @Test
    fun `invites count until they are looked at`() = badges { _, repo, ship ->
        ship.scries["groups-ui/v7/init"] = """{"groups":{},"foreigns":{"~nec/garden":{"invites":[{"from":"~nec","valid":true}],"preview":{"meta":{"title":"The Garden"}}}}}"""
        repo.refreshInvites()
        until("counted the invite") { badges.invites == 1 }
        markSectionSeen(RailItem.Chats, seen, repo)
        waitForIdle()
        assertEquals(1, badges.invites, "another section leaves it")
        markSectionSeen(RailItem.Invites, seen, repo)
        until("forgot it") { badges.invites == 0 }
    }

    @Test
    fun `a new status dots Statuses until it is looked at, here and on the other devices`() = badges(seed = {
        contacts().upsert(ContactEntity("~zod", null, null, null, status = "my own", statusUpdatedMs = 900))
    }) { db, repo, ship ->
        waitForIdle()
        assertEquals(false, badges.statusesFresh, "our own is not news")
        db.contacts().upsert(ContactEntity("~bus", null, null, null, status = "at sea", statusUpdatedMs = 1_000))
        until("saw it") { badges.statusesFresh }
        markSectionSeen(RailItem.Statuses, seen, repo)
        until("forgot it") { !badges.statusesFresh }
        until("told the ship") { ship.pokes.any { it.app == "settings" && "status" in it.json.toString() } }
    }
}
