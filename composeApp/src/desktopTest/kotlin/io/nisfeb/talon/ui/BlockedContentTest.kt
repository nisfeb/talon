package io.nisfeb.talon.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import io.nisfeb.talon.data.AppDatabase
import io.nisfeb.talon.data.ChannelGroupEntity
import io.nisfeb.talon.data.MessageEntity
import io.nisfeb.talon.ui.screens.DmChatScreen
import io.nisfeb.talon.ui.screens.ThreadList
import io.nisfeb.talon.ui.theme.TalonTheme
import io.nisfeb.talon.urbit.FakeAiSettings
import io.nisfeb.talon.urbit.FakeShip
import io.nisfeb.talon.urbit.TlonChatRepo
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

@OptIn(ExperimentalTestApi::class)
class BlockedContentTest {

    private val offline = HttpClient(MockEngine { respond("", HttpStatusCode.NotFound) })

    private fun msg(
        whom: String,
        id: String,
        author: String,
        text: String,
        sent: Long,
        parent: String? = null,
    ) = MessageEntity(whom, id, author, sent, """[{"inline":["$text"]}]""", "/chat", parentId = parent)

    @Test
    fun `blocked user message in group channel is masked with show and hide toggles and clears on unblock`() {
        io.nisfeb.talon.ui.screens.forgetChatRowsSnapshot()
        val tmp = createTempDirectory(prefix = "talon-blocked-chat-").toFile()
        val db = Room.databaseBuilder<AppDatabase>(File(tmp, "t.db").absolutePath)
            .setDriver(BundledSQLiteDriver()).fallbackToDestructiveMigration(dropAllTables = true).build()
        val ship = FakeShip("~zod")
        val repo = TlonChatRepo(db).apply { attachForTest(ship.channel, "~zod") }
        val stream = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        ship.channel.events().launchIn(stream)
        val channel = "chat/~host/general"
        val blockedFlow = MutableStateFlow<Set<String>?>(setOf("~nec"))
        runBlocking {
            db.groups().upsertChannelGroups(
                listOf(
                    ChannelGroupEntity(
                        nest = channel,
                        groupFlag = "~host/club",
                        title = "General",
                        pinnedPostId = "~nec/170141184501",
                    ),
                ),
            )
            db.messages().upsert(msg(channel, "~nec/170141184501", "~nec", "secret blocked text", 1_000_000L))
            db.messages().upsert(msg(channel, "~bus/170141184502", "~bus", "visible peer text", 2_000_000L))
        }
        try {
            runComposeUiTest {
                setContent {
                    TalonTheme(darkTheme = false) {
                        CompositionLocalProvider(
                            LocalShipBlocking provides ShipBlocking(blockedFlow) { who, block ->
                                blockedFlow.value = if (block) blockedFlow.value.orEmpty() + who else blockedFlow.value.orEmpty() - who
                            },
                        ) {
                            DmChatScreen(
                                db = db,
                                repo = repo,
                                drafts = InMemoryDraftStore(),
                                http = offline,
                                aiSettings = FakeAiSettings(),
                                uiSettings = InMemoryUiSettings(),
                                ourPatp = "~zod",
                                whom = channel,
                                onBack = {},
                                onOpenThread = {},
                                onOpenConversation = {},
                                onOpenImage = {},
                                onOpenSelfProfile = {},
                            )
                        }
                    }
                }
                waitUntil(timeoutMillis = 20_000) {
                    onAllNodesWithText("visible peer text").fetchSemanticsNodes().isNotEmpty()
                }
                // Normal message shows; blocked message and pinned banner are masked.
                onNodeWithText("visible peer text").assertIsDisplayed()
                onNodeWithText(BlockedContentKind.Message.notice).assertIsDisplayed()
                onNodeWithText(BLOCKED_PREVIEW).assertIsDisplayed()
                assert(onAllNodesWithText("secret blocked text", substring = true).fetchSemanticsNodes().isEmpty())

                // Tapping Show reveals the message locally and offers Hide.
                onNodeWithTag("show-blocked-content").performSemanticsAction(SemanticsActions.OnClick)
                waitForIdle()
                onNodeWithText("secret blocked text").assertIsDisplayed()
                onNodeWithTag("hide-blocked-content").assertIsDisplayed()

                // Tapping Hide collapses it again.
                onNodeWithTag("hide-blocked-content").performSemanticsAction(SemanticsActions.OnClick)
                waitForIdle()
                onNodeWithText(BlockedContentKind.Message.notice).assertIsDisplayed()
                assert(onAllNodesWithText("secret blocked text", substring = true).fetchSemanticsNodes().isEmpty())

                // Unblocking the ship reveals both the message and the pinned preview immediately.
                blockedFlow.value = emptySet()
                waitForIdle()
                onNodeWithText("secret blocked text").assertIsDisplayed()
                assert(onAllNodesWithText(BlockedContentKind.Message.notice).fetchSemanticsNodes().isEmpty())
            }
        } finally {
            stream.cancel()
            runBlocking { repo.stopAndJoinForTest() }
            io.nisfeb.talon.urbit.closeAfter(db)
            tmp.deleteRecursively()
        }
    }

    @Test
    fun `blocked reply in thread is masked with show toggle`() {
        val tmp = createTempDirectory(prefix = "talon-blocked-thread-").toFile()
        val db = Room.databaseBuilder<AppDatabase>(File(tmp, "t.db").absolutePath)
            .setDriver(BundledSQLiteDriver()).fallbackToDestructiveMigration(dropAllTables = true).build()
        val ship = FakeShip("~zod")
        val repo = TlonChatRepo(db).apply { attachForTest(ship.channel, "~zod") }
        val stream = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        ship.channel.events().launchIn(stream)
        val channel = "chat/~host/general"
        val parentId = "~bus/170141184510"
        val blockedFlow = MutableStateFlow<Set<String>?>(setOf("~nec"))
        runBlocking {
            db.messages().upsert(msg(channel, parentId, "~bus", "parent thread post", 1_000_000L))
            db.messages().upsert(msg(channel, "~nec/170141184511", "~nec", "hidden reply body", 2_000_000L, parent = parentId))
        }
        try {
            runComposeUiTest {
                setContent {
                    TalonTheme(darkTheme = false) {
                        CompositionLocalProvider(
                            LocalShipBlocking provides ShipBlocking(blockedFlow) { _, _ -> },
                        ) {
                            ThreadList(
                                db = db,
                                repo = repo,
                                http = offline,
                                drafts = InMemoryDraftStore(),
                                ourPatp = "~zod",
                                whom = channel,
                                parentId = parentId,
                                initialScrollReplyId = null,
                                onOpenConversation = {},
                                onOpenImage = {},
                            )
                        }
                    }
                }
                waitUntil(timeoutMillis = 20_000) {
                    onAllNodesWithText("parent thread post").fetchSemanticsNodes().isNotEmpty()
                }
                onNodeWithText("parent thread post").assertIsDisplayed()
                onNodeWithText(BlockedContentKind.Message.notice).assertIsDisplayed()
                assert(onAllNodesWithText("hidden reply body").fetchSemanticsNodes().isEmpty())

                onNodeWithTag("show-blocked-content").performSemanticsAction(SemanticsActions.OnClick)
                waitForIdle()
                onNodeWithText("hidden reply body").assertIsDisplayed()
            }
        } finally {
            stream.cancel()
            runBlocking { repo.stopAndJoinForTest() }
            io.nisfeb.talon.urbit.closeAfter(db)
            tmp.deleteRecursively()
        }
    }

    @Test
    fun `thread indicator skips blocked last replier avatar`() {
        val blockedFlow = MutableStateFlow<Set<String>?>(setOf("~nec"))
        val contacts = ContactMap(
            contacts = listOf(
                io.nisfeb.talon.data.ContactEntity(
                    ship = "~nec",
                    nickname = "BlockedNick",
                    bio = null,
                    avatarUrl = null,
                ),
            ),
        )
        runComposeUiTest {
            setContent {
                TalonTheme(darkTheme = false) {
                    CompositionLocalProvider(
                        LocalShipBlocking provides ShipBlocking(blockedFlow) { _, _ -> },
                    ) {
                        ThreadIndicator(
                            count = 2,
                            lastSentMs = 1_000L,
                            lastAuthor = "~nec",
                            contactMap = contacts,
                            nowMs = 61_000L,
                            onClick = {},
                        )
                    }
                }
            }
            waitForIdle()
            onNodeWithText("2 replies", useUnmergedTree = true).assertIsDisplayed()
            // BlockedNick's monogram ("BL") should not be rendered while blocked.
            assert(onAllNodesWithText("BL", useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
            blockedFlow.value = emptySet()
            waitForIdle()
            onNodeWithText("BL", useUnmergedTree = true).assertIsDisplayed()
        }
    }

    @Test
    fun `bookmark row masks blocked author with show and hide toggles`() {
        val blockedFlow = MutableStateFlow<Set<String>?>(setOf("~nec"))
        val bookmark = io.nisfeb.talon.data.BookmarkedMessage(
            bookmarkedMs = 2_000_000L,
            whom = "chat/~host/general",
            id = "~nec/170141184520",
            author = "~nec",
            sentMs = 1_000_000L,
            contentJson = """[{"inline":["secret bookmarked text"]}]""",
            kind = "chat",
            isDeleted = false,
            parentId = null,
        )
        runComposeUiTest {
            setContent {
                TalonTheme(darkTheme = false) {
                    CompositionLocalProvider(
                        LocalShipBlocking provides ShipBlocking(blockedFlow) { _, _ -> },
                    ) {
                        io.nisfeb.talon.ui.screens.BookmarkRow(
                            b = bookmark,
                            contactMap = ContactMap(),
                            onClick = {},
                            onAssignToFolder = {},
                        )
                    }
                }
            }
            waitForIdle()
            onNodeWithText(BlockedContentKind.Message.notice).assertIsDisplayed()
            assert(onAllNodesWithText("secret bookmarked text").fetchSemanticsNodes().isEmpty())
            onNodeWithTag("show-blocked-content").performSemanticsAction(SemanticsActions.OnClick)
            waitForIdle()
            onNodeWithText("secret bookmarked text").assertIsDisplayed()
            onNodeWithTag("hide-blocked-content").performSemanticsAction(SemanticsActions.OnClick)
            waitForIdle()
            onNodeWithText(BlockedContentKind.Message.notice).assertIsDisplayed()
            assert(onAllNodesWithText("secret bookmarked text").fetchSemanticsNodes().isEmpty())
        }
    }
}
