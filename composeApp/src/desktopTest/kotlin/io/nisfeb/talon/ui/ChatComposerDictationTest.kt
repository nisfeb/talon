package io.nisfeb.talon.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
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
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import io.nisfeb.talon.data.AppDatabase
import io.nisfeb.talon.ui.screens.DmChatScreen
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
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class ChatComposerDictationTest {

    private class FakeDictation(override val available: Boolean = true) : Dictation {
        override val state = MutableStateFlow<DictationState>(DictationState.Idle)
        var starts = 0
        var stops = 0
        var cancels = 0
        private var partialCb: ((String) -> Unit)? = null
        private var finalCb: ((String) -> Unit)? = null

        override fun start(onPartial: (String) -> Unit, onFinal: (String) -> Unit, handsFree: Boolean) {
            starts++
            partialCb = onPartial
            finalCb = onFinal
            state.value = DictationState.Listening
        }

        override fun stop() {
            stops++
            state.value = DictationState.Working
        }

        override fun cancel() {
            cancels++
            partialCb = null
            finalCb = null
            state.value = DictationState.Idle
        }

        fun emitPartial(text: String) { partialCb?.invoke(text) }
        fun emitFinal(text: String) {
            val cb = finalCb
            partialCb = null
            finalCb = null
            cb?.invoke(text)
            state.value = DictationState.Idle
        }
        fun fail(message: String) {
            partialCb = null
            finalCb = null
            state.value = DictationState.Error(message)
        }
    }

    private fun withChat(
        dictation: Dictation?,
        block: androidx.compose.ui.test.ComposeUiTest.(FakeShip) -> Unit,
    ) {
        io.nisfeb.talon.ui.screens.forgetChatRowsSnapshot()
        val tmp = createTempDirectory(prefix = "talon-dict-").toFile()
        val db = Room.databaseBuilder<AppDatabase>(File(tmp, "t.db").absolutePath)
            .setDriver(BundledSQLiteDriver())
            .fallbackToDestructiveMigration(dropAllTables = true)
            .build()
        val ship = FakeShip("~zod")
        val repo = TlonChatRepo(db).apply { attachForTest(ship.channel, "~zod") }
        val stream = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        ship.channel.events().launchIn(stream)
        val offline = HttpClient(MockEngine { respond("", HttpStatusCode.NotFound) })
        try {
            runComposeUiTest {
                setContent {
                    TalonTheme(darkTheme = false) {
                        CompositionLocalProvider(LocalDictation provides dictation) {
                            DmChatScreen(
                                db = db,
                                repo = repo,
                                drafts = InMemoryDraftStore(),
                                http = offline,
                                aiSettings = FakeAiSettings(),
                                uiSettings = InMemoryUiSettings(),
                                ourPatp = "~zod",
                                whom = "~bus",
                                onBack = {},
                                onOpenThread = {},
                                onOpenConversation = {},
                                onOpenImage = {},
                                onOpenSelfProfile = {},
                            )
                        }
                    }
                }
                waitForIdle()
                block(ship)
            }
        } finally {
            stream.cancel()
            runBlocking { repo.stopAndJoinForTest() }
            io.nisfeb.talon.urbit.closeAfter(db)
            tmp.deleteRecursively()
        }
    }

    @Test
    fun `dictating in the chat composer streams partial words, preserves typed prefix, and sends`() {
        val fake = FakeDictation()
        withChat(fake) { ship ->
            // Empty composer puts Dictate on the far-right mic button (desktop has no voice recorder).
            onNodeWithContentDescription("Dictate").assertIsDisplayed()

            // Once text is entered, the far-right button switches to Send; Dictate stays reachable in the attachment pane.
            onNode(hasSetTextAction()).performTextInput("Hey")
            waitForIdle()
            onNodeWithContentDescription("Send").assertIsDisplayed()
            onNodeWithContentDescription("Attach").performClick()
            waitForIdle()
            onNodeWithContentDescription("Dictate").performClick()
            waitForIdle()
            assertEquals(1, fake.starts)
            onNodeWithContentDescription("Stop dictation").assertIsDisplayed()

            fake.emitPartial("meet at")
            waitForIdle()
            onNodeWithText("Hey meet at").assertIsDisplayed()

            onNodeWithContentDescription("Stop dictation").performClick()
            waitForIdle()
            assertEquals(1, fake.stops)

            fake.emitFinal("meet at noon")
            waitForIdle()
            onNodeWithText("Hey meet at noon").assertIsDisplayed()

            onNodeWithContentDescription("Send").performClick()
            waitUntil(timeoutMillis = 10_000) { ship.pokesTo("chat").isNotEmpty() }
            assertTrue("Hey meet at noon" in ship.pokesTo("chat").single().json.toString())
        }
    }

    @Test
    fun `dictation failure surfaces in the composer and hides mic when unavailable`() {
        val fake = FakeDictation()
        withChat(fake) {
            onNodeWithContentDescription("Dictate").performClick()
            waitForIdle()
            fake.fail("Dictation needs the microphone permission")
            waitForIdle()
            onNodeWithText("Dictation needs the microphone permission").assertIsDisplayed()
        }

        withChat(Dictation.Noop) {
            onAllNodesWithContentDescription("Dictate").assertCountEquals(0)
        }
    }
}
