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
import io.nisfeb.talon.data.StickerEntity
import io.nisfeb.talon.data.StickerPackEntity
import io.nisfeb.talon.ui.icons.TalonIcons
import io.nisfeb.talon.ui.theme.TalonTheme
import io.nisfeb.talon.urbit.LocalStickerRepo
import io.nisfeb.talon.urbit.StickerRepo
import io.nisfeb.talon.urbit.TlonChatRepo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class TelegramComposerTest {

    private fun withComposer(
        installStickerPack: Boolean = false,
        hideComposerButtons: Boolean = false,
        withVoiceMic: Boolean = true,
        locationProvider: LocationProvider? = null,
        block: androidx.compose.ui.test.ComposeUiTest.(
            state: ComposerState,
            sentTexts: List<String>,
            voiceTaps: () -> Int,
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
        var voiceClicks = 0
        val strategy = object : ChatSendStrategy {
            override suspend fun sendText(text: String) { sentTexts += text }
            override suspend fun sendImage(src: String, width: Int, height: Int, alt: String, caption: String) = Unit
            override val supportsQuote = false
            override suspend fun sendQuote(body: String, quoteWhom: String, quoteId: String) = Unit
        }
        val fakeVoiceComposer: (@Composable (Boolean, (String, Long) -> Unit) -> Unit)? =
            if (!withVoiceMic) null else { enabled, _ ->
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary)
                        .clickable(enabled = enabled) { voiceClicks++ },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        TalonIcons.Mic,
                        contentDescription = "Record voice",
                        tint = MaterialTheme.colorScheme.onPrimary,
                    )
                }
            }
        try {
            runComposeUiTest {
                val drafts = InMemoryDraftStore()
                lateinit var state: ComposerState
                setContent {
                    TalonTheme(darkTheme = false) {
                        CompositionLocalProvider(LocalStickerRepo provides stickerRepo) {
                            state = rememberComposerState("~bus", drafts)
                            ChatComposer(
                                state = state,
                                db = db,
                                repo = repo,
                                http = offline,
                                drafts = drafts,
                                whom = "~bus",
                                contactMap = ContactMap.EMPTY,
                                allShips = emptyList(),
                                canSend = true,
                                hideComposerButtons = hideComposerButtons,
                                focusOnOpen = false,
                                locationProvider = locationProvider,
                                voiceComposer = fakeVoiceComposer,
                                strategy = strategy,
                            )
                        }
                    }
                }
                waitForIdle()
                block(state, sentTexts) { voiceClicks }
            }
        } finally {
            stickerScope.cancel()
            io.nisfeb.talon.urbit.closeAfter(db)
            tmp.deleteRecursively()
        }
    }

    @Test
    fun `sticker button appears on the left only when the user has installed sticker packs`() {
        withComposer(installStickerPack = false) { _, _, _ ->
            // Hidden in the bar when 0 packs installed
            onAllNodesWithContentDescription("Stickers").assertCountEquals(0)
            // Still discoverable inside the attachment pane
            onNodeWithContentDescription("Attach").performClick()
            waitForIdle()
            onNodeWithContentDescription("Stickers").assertIsDisplayed()
        }

        withComposer(installStickerPack = true) { _, _, _ ->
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
        withComposer(withVoiceMic = true) { _, sentTexts, voiceTaps ->
            onNodeWithContentDescription("Record voice").assertIsDisplayed()
            onAllNodesWithContentDescription("Send").assertCountEquals(0)

            val attach = onNodeWithContentDescription("Attach").fetchSemanticsNode().boundsInRoot
            val mic = onNodeWithContentDescription("Record voice").fetchSemanticsNode().boundsInRoot
            assertTrue(mic.left >= attach.right - 1f, "Mic sits to the right of Attach")

            onNodeWithContentDescription("Record voice").performClick()
            waitForIdle()
            assertEquals(1, voiceTaps())

            onNode(hasSetTextAction()).performTextInput("hello telegram")
            waitForIdle()
            onNodeWithContentDescription("Send").assertIsDisplayed()
            onAllNodesWithContentDescription("Record voice").assertCountEquals(0)

            onNodeWithContentDescription("Send").performClick()
            waitUntil(timeoutMillis = 5_000) { sentTexts.isNotEmpty() }
            waitForIdle()
            assertEquals(listOf("hello telegram"), sentTexts.toList())
            // Back to empty -> returns to Microphone
            onNodeWithContentDescription("Record voice").assertIsDisplayed()
        }
    }

    @Test
    fun `attachment pane exposes photo, file, location, poll, and event and sends location`() {
        val locProvider: LocationProvider = { Result.success(37.7749 to -122.4194) }
        withComposer(locationProvider = locProvider) { state, sentTexts, _ ->
            onNodeWithContentDescription("Attach").performClick()
            waitForIdle()

            onNodeWithContentDescription("Attach image").assertIsDisplayed()
            onNodeWithContentDescription("Attach file").assertIsDisplayed()
            onNodeWithContentDescription("Share location").assertIsDisplayed()
            onNodeWithContentDescription("Create poll").assertIsDisplayed()
            onNodeWithContentDescription("Share event").assertIsDisplayed()

            onNodeWithContentDescription("Share location").performClick()
            waitUntil(timeoutMillis = 5_000) { sentTexts.isNotEmpty() }
            assertTrue(sentTexts.single().contains("37.77490"), "sent location message: ${sentTexts.single()}")

            // Event prefills /cal
            onNodeWithContentDescription("Attach").performClick()
            waitForIdle()
            onNodeWithContentDescription("Share event").performClick()
            waitForIdle()
            assertEquals("/cal ", state.draft.text)
        }
    }

    @Test
    fun `attachment pane creates and sends a poll from the dialog`() {
        withComposer { _, sentTexts, _ ->
            onNodeWithContentDescription("Attach").performClick()
            waitForIdle()
            onNodeWithContentDescription("Create poll").performClick()
            waitForIdle()

            onNodeWithText("Question").performTextInput("Lunch?")
            onNodeWithText("Option 1").performTextInput("Tacos")
            onNodeWithText("Option 2").performTextInput("Ramen")
            onNodeWithText("Send poll").performClick()
            waitUntil(timeoutMillis = 5_000) { sentTexts.isNotEmpty() }
            val sent = sentTexts.single()
            assertTrue(sent.contains("Lunch?") && sent.contains("Tacos") && sent.contains("Ramen") && sent.contains("[poll|"))
        }
    }

    @Test
    fun `hideComposerButtons hides stickers, attach, and mic while keeping Send`() {
        withComposer(installStickerPack = true, hideComposerButtons = true, withVoiceMic = true) { _, _, _ ->
            onAllNodesWithContentDescription("Stickers").assertCountEquals(0)
            onAllNodesWithContentDescription("Attach").assertCountEquals(0)
            onAllNodesWithContentDescription("Record voice").assertCountEquals(0)
            onNodeWithContentDescription("Send").assertIsDisplayed()
        }
    }
}
