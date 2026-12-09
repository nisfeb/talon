package io.nisfeb.talon.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import io.nisfeb.talon.data.AppDatabase
import io.nisfeb.talon.data.MessageEntity
import io.nisfeb.talon.data.StickerEntity
import io.nisfeb.talon.data.StickerPackEntity
import io.nisfeb.talon.orrery.LiveLocation
import io.nisfeb.talon.orrery.LocalLiveLocation
import io.nisfeb.talon.orrery.LocationShares
import io.nisfeb.talon.orrery.ShareLength
import io.nisfeb.talon.ui.icons.TalonIcons
import io.nisfeb.talon.ui.theme.TalonTheme
import io.nisfeb.talon.urbit.LocalStickerRepo
import io.nisfeb.talon.urbit.StickerRepo
import io.nisfeb.talon.urbit.TlonChatRepo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class TelegramComposerTest {

    private class FakeLiveLocation(override val canShare: Boolean = true) : LiveLocation {
        override val shares = MutableStateFlow<LocationShares?>(null)
        override val canAlways: Boolean = false
        override val shareBack = MutableStateFlow<String?>(null)
        override fun shareBackDone() = Unit
        override val canCheckIn: Boolean = false
        override val canAutoCheckIn: Boolean = false
        override suspend fun refresh() = Unit
        override fun share(ships: List<String>, length: ShareLength, exact: Boolean, byMs: Long?, autoBy: Boolean, group: Boolean) = kotlinx.coroutines.Job()
        override val shareProblems = MutableStateFlow<Map<String, Throwable>>(emptyMap())
        override suspend fun stop(ships: List<String>) = Result.success(Unit)
        override suspend fun accept(ship: String) = Result.success(Unit)
        override suspend fun decline(ship: String) = Result.success(Unit)
    }

    private fun withComposer(
        whom: String = "~bus",
        installStickerPack: Boolean = false,
        hideComposerButtons: Boolean = false,
        withVoiceMic: Boolean = true,
        locationProvider: LocationProvider? = null,
        liveLocation: LiveLocation? = null,
        block: androidx.compose.ui.test.ComposeUiTest.(
            state: ComposerState,
            sentTexts: List<String>,
            voiceStats: () -> VoiceFakeStats,
            repo: TlonChatRepo,
            http: HttpClient,
        ) -> Unit,
    ) {
        val tmp = createTempDirectory(prefix = "talon-tg-composer-").toFile()
        val db = Room.databaseBuilder<AppDatabase>(File(tmp, "t.db").absolutePath)
            .setDriver(BundledSQLiteDriver())
            .fallbackToDestructiveMigration(dropAllTables = true)
            .build()
        val repo = TlonChatRepo(db)
        val offline = HttpClient(MockEngine { respond("", HttpStatusCode.NotFound) })
        val stickerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val stickerRepo = StickerRepo(
            db = db,
            http = offline,
            upload = { _, _, _, _, _, _ -> "" },
            ourPatp = { "~zod" },
            settingsSync = null,
            scope = stickerScope,
        )
        if (installStickerPack) {
            runBlocking {
                db.stickers().replacePackAndStickers(
                    StickerPackEntity(
                        packId = "cats",
                        title = "Cool Cats",
                        author = "~zod",
                        source = "custom",
                        manifestUrl = "https://cdn.example/cats/pack.json",
                        version = 1,
                        sortOrder = 0,
                        coverUrl = "https://cdn.example/cats/1.webp",
                        installedAtMs = 1_000L,
                        updatedAtMs = 1_000L,
                    ),
                    listOf(
                        StickerEntity(
                            packId = "cats",
                            stickerId = "s1",
                            position = 0,
                            emojis = "🐱",
                            width = 512,
                            height = 512,
                            mimeType = "image/webp",
                            animated = false,
                            sha256 = "h1",
                            hostedUrl = "https://cdn.example/cats/1.webp",
                        ),
                    ),
                )
            }
        }
        val sentTexts = CopyOnWriteArrayList<String>()
        val stats = VoiceFakeStats()
        val micTrigger = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        val strategy = object : ChatSendStrategy {
            override suspend fun sendText(text: String) { sentTexts += text }
            override suspend fun sendImage(src: String, width: Int, height: Int, alt: String, caption: String) = Unit
            override val supportsQuote = true
            override suspend fun sendQuote(body: String, quoteWhom: String, quoteId: String) { sentTexts += "quote:$body" }
        }
        val fakeVoiceComposer: (@Composable (Boolean, (String, Long) -> Unit, (Boolean) -> Unit) -> Unit)? =
            if (!withVoiceMic) null else { enabled, onRecorded, onRecordingChange ->
                var recording by remember { mutableStateOf(false) }
                val currentOnRecordingChange = rememberUpdatedState(onRecordingChange)
                LaunchedEffect(recording) { currentOnRecordingChange.value(recording) }
                DisposableEffect(Unit) {
                    onDispose {
                        if (recording) stats.cancelledOnDispose++
                        currentOnRecordingChange.value(false)
                    }
                }
                val toggle: () -> Unit = {
                    if (recording) {
                        recording = false
                        stats.stops++
                        onRecorded(File(tmp, "rec.m4a").absolutePath, 2_000L)
                    } else if (enabled) {
                        recording = true
                        stats.starts++
                    }
                }
                val currentToggle = rememberUpdatedState(toggle)
                LaunchedEffect(micTrigger) {
                    micTrigger.collect {
                        stats.triggerReceived++
                        currentToggle.value()
                    }
                }
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .clickable(enabled = enabled || recording) { toggle() },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(if (recording) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            if (recording) TalonIcons.Stop else TalonIcons.Mic,
                            contentDescription = if (recording) "Stop recording" else "Record voice",
                            tint = if (recording) MaterialTheme.colorScheme.onError else MaterialTheme.colorScheme.onPrimary,
                        )
                    }
                }
            }
        try {
            runComposeUiTest {
                val drafts = InMemoryDraftStore()
                lateinit var state: ComposerState
                setContent {
                    TalonTheme(darkTheme = false) {
                        CompositionLocalProvider(
                            LocalStickerRepo provides stickerRepo,
                            LocalLiveLocation provides liveLocation,
                        ) {
                            state = rememberComposerState(whom, drafts)
                            ChatComposer(
                                state = state,
                                db = db,
                                repo = repo,
                                http = offline,
                                drafts = drafts,
                                whom = whom,
                                contactMap = ContactMap.EMPTY,
                                allShips = emptyList(),
                                canSend = true,
                                hideComposerButtons = hideComposerButtons,
                                focusOnOpen = false,
                                locationProvider = locationProvider,
                                voiceComposer = fakeVoiceComposer,
                                onSlashMic = if (withVoiceMic) { { micTrigger.tryEmit(Unit) } } else null,
                                strategy = strategy,
                            )
                        }
                    }
                }
                waitForIdle()
                block(state, sentTexts, { stats }, repo, offline)
            }
        } finally {
            PendingQuotes.set(whom, null)
            stickerScope.cancel()
            io.nisfeb.talon.urbit.closeAfter(db)
            tmp.deleteRecursively()
        }
    }

    private class VoiceFakeStats {
        var starts = 0
        var stops = 0
        var triggerReceived = 0
        var cancelledOnDispose = 0
    }

    @Test
    fun `sticker button appears on the left only when the user has installed sticker packs`() {
        withComposer(installStickerPack = false) { _, _, _, _, _ ->
            // Hidden in the bar when 0 packs installed
            onAllNodesWithContentDescription("Stickers").assertCountEquals(0)
            // Still discoverable inside the attachment pane
            onNodeWithContentDescription("Attach").performClick()
            waitForIdle()
            onNodeWithContentDescription("Stickers").assertIsDisplayed()
        }

        withComposer(installStickerPack = true) { _, _, _, _, _ ->
            waitUntil(timeoutMillis = 5_000) {
                onAllNodesWithContentDescription("Stickers").fetchSemanticsNodes().isNotEmpty()
            }
            val stickers = onNodeWithContentDescription("Stickers").fetchSemanticsNode().boundsInRoot
            val field = onNode(hasSetTextAction()).fetchSemanticsNode().boundsInRoot
            val attach = onNodeWithContentDescription("Attach").fetchSemanticsNode().boundsInRoot
            assertTrue(stickers.right <= field.left + 1f, "Stickers sits to the left of the text input")
            assertTrue(attach.left >= field.right - 1f, "Attach sits to the right of the text input")
        }
    }

    @Test
    fun `microphone sits on the far right when empty and morphs into Send when text is entered`() {
        withComposer(withVoiceMic = true) { _, sentTexts, voiceStats, _, _ ->
            onNodeWithContentDescription("Record voice").assertIsDisplayed()
            onAllNodesWithContentDescription("Send").assertCountEquals(0)

            val attach = onNodeWithContentDescription("Attach").fetchSemanticsNode().boundsInRoot
            val mic = onNodeWithContentDescription("Record voice").fetchSemanticsNode().boundsInRoot
            assertTrue(mic.left >= attach.right - 1f, "Mic sits to the right of Attach")

            onNode(hasSetTextAction()).performTextInput("hello telegram")
            waitForIdle()
            onNodeWithContentDescription("Send").assertIsDisplayed()
            onAllNodesWithContentDescription("Record voice").assertCountEquals(0)

            onNodeWithContentDescription("Send").performClick()
            waitUntil(timeoutMillis = 5_000) { sentTexts.isNotEmpty() }
            waitForIdle()
            assertEquals(listOf("hello telegram"), sentTexts.toList())
            assertEquals(0, voiceStats().starts)
            // Back to empty -> returns to Microphone
            onNodeWithContentDescription("Record voice").assertIsDisplayed()
        }
    }

    @Test
    fun `slash mic mounts VoiceRecordButton and delivers the SharedFlow trigger`() {
        withComposer(withVoiceMic = true) { state, sentTexts, voiceStats, _, _ ->
            onNode(hasSetTextAction()).performTextInput("/mic")
            waitForIdle()
            onNodeWithContentDescription("Send").performClick()
            waitForIdle()
            assertEquals(
                1,
                voiceStats().starts,
                "starts=${voiceStats().starts} trigger=${voiceStats().triggerReceived} draft='${state.draft.text}' err='${state.sendError}' sent=$sentTexts",
            )
            assertEquals(1, voiceStats().triggerReceived)
            onNodeWithContentDescription("Stop recording").assertIsDisplayed()
        }
    }

    @Test
    fun `slash mic is refused when composer buttons are hidden`() {
        withComposer(withVoiceMic = true, hideComposerButtons = true) { state, _, voiceStats, _, _ ->
            onNode(hasSetTextAction()).performTextInput("/mic")
            waitForIdle()
            onNodeWithContentDescription("Send").performClick()
            waitForIdle()
            assertEquals(0, voiceStats().starts)
            assertTrue(state.sendError?.contains("hidden") == true, "error: ${state.sendError}")
        }
    }

    @Test
    fun `active voice recording survives typing text and staging a quote`() {
        withComposer(withVoiceMic = true) { state, _, voiceStats, _, _ ->
            onNodeWithContentDescription("Record voice").performClick()
            waitForIdle()
            assertEquals(1, voiceStats().starts)
            onNodeWithContentDescription("Stop recording").assertIsDisplayed()

            // Typing text and staging a quote must NOT unmount the active recorder.
            onNode(hasSetTextAction()).performTextInput("notes while recording")
            runOnIdle {
                state.pendingQuote = MessageEntity("~bus", "~bus/1", "~bus", 1_000L, """[{"inline":["quoted"]}]""", "/chat")
            }
            waitForIdle()
            assertEquals(0, voiceStats().cancelledOnDispose)
            onNodeWithContentDescription("Stop recording").assertIsDisplayed()
            onAllNodesWithContentDescription("Send").assertCountEquals(0)

            // Stopping stages PendingVoice cleanly.
            onNodeWithContentDescription("Stop recording").performClick()
            waitForIdle()
            assertEquals(1, voiceStats().stops)
            assertNotNull(state.pendingVoice)
        }
    }

    @Test
    fun `location tile asks for confirmation before posting and surfaces failures`() {
        val locProvider: LocationProvider = { Result.success(37.7749 to -122.4194) }
        withComposer(locationProvider = locProvider) { state, sentTexts, _, _, _ ->
            onNodeWithContentDescription("Attach").performClick()
            waitForIdle()
            onNodeWithContentDescription("Share location").performClick()
            waitForIdle()

            // Must ask for confirmation rather than sending on first tap.
            onNodeWithText("Share location?").assertIsDisplayed()
            assertTrue(sentTexts.isEmpty())

            // Cancel leaves nothing sent.
            onNodeWithText("Cancel").performClick()
            waitForIdle()
            assertTrue(sentTexts.isEmpty())

            // Confirming posts the formatted location share.
            onNodeWithContentDescription("Attach").performClick()
            waitForIdle()
            onNodeWithContentDescription("Share location").performClick()
            waitForIdle()
            onNodeWithText("Send location").performClick()
            waitUntil(timeoutMillis = 5_000) { sentTexts.isNotEmpty() }
            assertEquals(listOf(formatLocationShare(37.7749, -122.4194)), sentTexts.toList())

            // Event prefills /cal
            onNodeWithContentDescription("Attach").performClick()
            waitForIdle()
            onNodeWithContentDescription("Share event").performClick()
            waitForIdle()
            assertEquals("/cal ", state.draft.text)
        }

        val failingProvider: LocationProvider = { Result.failure(IllegalStateException("Location permission was not granted.")) }
        withComposer(locationProvider = failingProvider) { state, sentTexts, _, _, _ ->
            onNodeWithContentDescription("Attach").performClick()
            waitForIdle()
            onNodeWithContentDescription("Share location").performClick()
            waitUntil(timeoutMillis = 5_000) { state.sendError?.contains("Location") == true }
            assertTrue(sentTexts.isEmpty())
        }
    }

    @Test
    fun `attachment pane poll dialog matches slash poll output byte for byte`() {
        withComposer { _, sentTexts, _, repo, http ->
            onNodeWithContentDescription("Attach").performClick()
            waitForIdle()
            onNodeWithContentDescription("Create poll").performClick()
            waitForIdle()

            onNodeWithText("Question").performTextInput("Lunch?")
            onNodeWithText("Option 1").performTextInput("Tacos")
            onNodeWithText("Option 2").performTextInput("Ramen")
            onNodeWithText("Send poll").performClick()
            waitUntil(timeoutMillis = 5_000) { sentTexts.isNotEmpty() }

            val slashResult = runBlocking { runCommand("/poll Lunch? | Tacos | Ramen", repo, http) } as CommandResult.Send
            assertEquals(slashResult.body, sentTexts.single())
        }
    }

    @Test
    fun `live location tile shows only in 1-to-1 DMs when live location sharing is available`() {
        val live = FakeLiveLocation(canShare = true)
        withComposer(whom = "~bus", liveLocation = live) { _, _, _, _, _ ->
            onNodeWithContentDescription("Attach").performClick()
            waitForIdle()
            onNodeWithContentDescription("Live location").assertIsDisplayed()
        }

        withComposer(whom = "chat/~zod/general", liveLocation = live) { _, _, _, _, _ ->
            onNodeWithContentDescription("Attach").performClick()
            waitForIdle()
            onAllNodesWithContentDescription("Live location").assertCountEquals(0)
        }
    }

    @Test
    fun `hideComposerButtons hides stickers, attach, and mic while keeping Send`() {
        withComposer(installStickerPack = true, hideComposerButtons = true, withVoiceMic = true) { _, _, _, _, _ ->
            onAllNodesWithContentDescription("Stickers").assertCountEquals(0)
            onAllNodesWithContentDescription("Attach").assertCountEquals(0)
            onAllNodesWithContentDescription("Record voice").assertCountEquals(0)
            onNodeWithContentDescription("Send").assertIsDisplayed()
        }
    }
}
