package io.nisfeb.talon.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.nisfeb.talon.data.AppDatabase
import io.nisfeb.talon.data.ChannelGroupEntity
import io.nisfeb.talon.data.GroupEntity
import io.nisfeb.talon.data.MessageEntity
import io.nisfeb.talon.data.UnreadEntity
import io.nisfeb.talon.ui.screens.DmListScreen
import io.nisfeb.talon.ui.theme.TalonTheme
import io.nisfeb.talon.update.NoopUpdateInstallerHook
import io.nisfeb.talon.update.StaticUpdateRuntime
import io.nisfeb.talon.update.UpdateState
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

@OptIn(ExperimentalTestApi::class)
class SwipeGroupMarkReadTest {

    private fun msg(whom: String, id: String, author: String, text: String, sent: Long) =
        MessageEntity(whom, id, author, sent, """[{"inline":["$text"]}]""", "/chat")

    private fun runList(
        seed: suspend AppDatabase.() -> Unit,
        block: ComposeUiTest.(AppDatabase, FakeShip) -> Unit,
    ) {
        val tmp = createTempDirectory(prefix = "talon-swipe-read-").toFile()
        val db = Room.databaseBuilder<AppDatabase>(File(tmp, "t.db").absolutePath)
            .setDriver(BundledSQLiteDriver()).fallbackToDestructiveMigration(dropAllTables = true).build()
        val ship = FakeShip("~zod")
        val repo = TlonChatRepo(db).apply { attachForTest(ship.channel, "~zod") }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        ship.channel.events().launchIn(scope)
        runBlocking { db.seed() }
        io.nisfeb.talon.ui.screens.forgetHomeListSnapshot("~zod")
        try {
            runComposeUiTest {
                setContent {
                    CompositionLocalProvider(
                        LocalUiSettings provides InMemoryUiSettings(),
                        LocalSwipeMarkReadEnabled provides true,
                    ) {
                        TalonTheme(darkTheme = false) {
                            DmListScreen(
                                db = db,
                                repo = repo,
                                drafts = InMemoryDraftStore(),
                                updateState = UpdateState(scope, StaticUpdateRuntime(), NoopUpdateInstallerHook()),
                                onOpenConversation = {},
                                onOpenSearch = {},
                                onNewMessage = {},
                                onOpenSelfProfile = {},
                                onOpenStatusFeed = {},
                                onOpenBookmarks = {},
                                onOpenActivity = {},
                                onOpenSettings = {},
                                onOpenMail = {},
                                onOpenCalendar = {},
                                onOpenContacts = {},
                                onOpenAdministration = {},
                                onOpenInvites = {},
                                onOpenHome = {},
                                activeShip = "~zod",
                                allShips = listOf("~zod"),
                            )
                        }
                    }
                }
                waitForIdle()
                block(db, ship)
            }
        } finally {
            io.nisfeb.talon.ui.screens.forgetHomeListSnapshot("~zod")
            scope.cancel()
            io.nisfeb.talon.urbit.closeAfter(db, repo)
            tmp.deleteRecursively()
        }
    }

    private val twoGroupsSeed: suspend AppDatabase.() -> Unit = {
        groups().upsertGroups(
            listOf(
                GroupEntity(flag = "~host/alpha", title = "Alpha Club", image = null),
                GroupEntity(flag = "~host/beta", title = "Beta Club", image = null),
            ),
        )
        groups().upsertChannelGroups(
            listOf(
                ChannelGroupEntity(nest = "chat/~host/general", groupFlag = "~host/alpha", title = "General"),
                ChannelGroupEntity(nest = "chat/~host/random", groupFlag = "~host/alpha", title = "Random"),
                ChannelGroupEntity(nest = "chat/~host/news", groupFlag = "~host/beta", title = "News"),
            ),
        )
        messages().upsert(msg("chat/~host/general", "~bus/170141184501", "~bus", "hello general", 10_000))
        messages().upsert(msg("chat/~host/random", "~nec/170141184502", "~nec", "hello random", 20_000))
        messages().upsert(msg("chat/~host/news", "~wes/170141184503", "~wes", "hello news", 30_000))
        unreads().upsert(UnreadEntity("chat/~host/general", count = 3, notifyCount = 1, recencyMs = 10_000))
        unreads().upsert(UnreadEntity("chat/~host/random", count = 4, notifyCount = 0, recencyMs = 20_000))
        unreads().upsert(UnreadEntity("chat/~host/news", count = 2, notifyCount = 0, recencyMs = 30_000))
    }

    @Test
    fun `swiping left on a group tile marks all of its channels read and leaves other groups untouched`() =
        runList(seed = twoGroupsSeed) { db, _ ->
            waitUntil(timeoutMillis = 20_000) {
                onAllNodesWithText("Alpha Club").fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithText("Alpha Club").performTouchInput { swipeLeft() }
            waitUntil(timeoutMillis = 10_000) {
                runBlocking {
                    db.unreads().getOne("chat/~host/general")?.count == 0 &&
                        db.unreads().getOne("chat/~host/random")?.count == 0
                }
            }
            val betaUnread = runBlocking { db.unreads().getOne("chat/~host/news")?.count }
            assertEquals(2, betaUnread, "other group's channel should stay unread")
        }

    @Test
    fun `swiping left on a channel under an expanded group marks only that channel read`() =
        runList(seed = twoGroupsSeed) { db, _ ->
            waitUntil(timeoutMillis = 20_000) {
                onAllNodesWithText("Alpha Club").fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithText("Alpha Club").performClick()
            waitUntil(timeoutMillis = 10_000) {
                onAllNodesWithText("General").fetchSemanticsNodes().isNotEmpty() &&
                    onAllNodesWithText("Random").fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithText("General").performTouchInput { swipeLeft() }
            waitUntil(timeoutMillis = 10_000) {
                runBlocking { db.unreads().getOne("chat/~host/general")?.count == 0 }
            }
            val randomUnread = runBlocking { db.unreads().getOne("chat/~host/random")?.count }
            assertEquals(4, randomUnread, "sibling channel in the same group should stay unread")
            val betaUnread = runBlocking { db.unreads().getOne("chat/~host/news")?.count }
            assertEquals(2, betaUnread)
        }

    @Test
    fun `short swipe and rightward swipe do not mark read`() =
        runList(seed = twoGroupsSeed) { db, _ ->
            waitUntil(timeoutMillis = 20_000) {
                onAllNodesWithText("Alpha Club").fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithText("Alpha Club").performTouchInput {
                down(center)
                moveBy(Offset(-25f, 0f))
                up()
            }
            onNodeWithText("Alpha Club").performTouchInput { swipeRight() }
            waitForIdle()
            val generalUnread = runBlocking { db.unreads().getOne("chat/~host/general")?.count }
            val randomUnread = runBlocking { db.unreads().getOne("chat/~host/random")?.count }
            assertEquals(3, generalUnread)
            assertEquals(4, randomUnread)
        }

    @Test
    fun `swiping an already-read group or channel does not trigger mark-read DB writes`() =
        runList(
            seed = {
                groups().upsertGroups(listOf(GroupEntity(flag = "~host/read", title = "Quiet Club", image = null)))
                groups().upsertChannelGroups(
                    listOf(
                        ChannelGroupEntity(nest = "chat/~host/quiet1", groupFlag = "~host/read", title = "Quiet One"),
                        ChannelGroupEntity(nest = "chat/~host/quiet2", groupFlag = "~host/read", title = "Quiet Two"),
                    ),
                )
                messages().upsert(msg("chat/~host/quiet1", "~bus/170141184511", "~bus", "already read 1", 10_000))
                messages().upsert(msg("chat/~host/quiet2", "~nec/170141184512", "~nec", "already read 2", 20_000))
                unreads().upsert(UnreadEntity("chat/~host/quiet1", count = 0, notifyCount = 0, recencyMs = 1234L))
                unreads().upsert(UnreadEntity("chat/~host/quiet2", count = 0, notifyCount = 0, recencyMs = 5678L))
            },
        ) { db, _ ->
            waitUntil(timeoutMillis = 20_000) {
                onAllNodesWithText("Quiet Club").fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithText("Quiet Club").performTouchInput { swipeLeft() }
            waitForIdle()
            assertEquals(1234L, runBlocking { db.unreads().getOne("chat/~host/quiet1")?.recencyMs })
            assertEquals(5678L, runBlocking { db.unreads().getOne("chat/~host/quiet2")?.recencyMs })
            // Expand (if not already expanded by the unconsumed touch) and swipe
            // an already-read channel as well.
            if (onAllNodesWithText("Quiet One").fetchSemanticsNodes().isEmpty()) {
                onNodeWithText("Quiet Club").performClick()
            }
            waitUntil(timeoutMillis = 10_000) {
                onAllNodesWithText("Quiet One").fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithText("Quiet One").performTouchInput { swipeLeft() }
            waitForIdle()
            assertEquals(1234L, runBlocking { db.unreads().getOne("chat/~host/quiet1")?.recencyMs })
            assertEquals(5678L, runBlocking { db.unreads().getOne("chat/~host/quiet2")?.recencyMs })
        }
}
