package io.nisfeb.talon.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import io.nisfeb.talon.data.AppDatabase
import io.nisfeb.talon.data.StickerEntity
import io.nisfeb.talon.data.StickerPackEntity
import io.nisfeb.talon.ui.theme.TalonTheme
import io.nisfeb.talon.urbit.StickerRepo
import io.nisfeb.talon.urbit.StoryPart
import io.nisfeb.talon.urbit.closeAfter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class, coil3.annotation.DelicateCoilApi::class)
class StickersUiTest {

    @AfterTest
    fun resetImageLoader() = coil3.SingletonImageLoader.reset()

    private val samplePack = StickerPackEntity(
        packId = "cats",
        title = "Cool Cats",
        author = "~zod",
        source = "custom",
        manifestUrl = "https://cdn.example.com/cats/pack.json",
        version = 1,
        sortOrder = 0,
        coverUrl = "https://cdn.example.com/cats/s1.webp",
        installedAtMs = 1L,
        updatedAtMs = 1L,
    )

    private val sampleStickers = listOf(
        StickerEntity("cats", "s1", 0, "🐱 😀", 512, 512, "image/webp", false, "h1", "https://cdn.example.com/cats/s1.webp"),
        StickerEntity("cats", "s2", 1, "🔥", 512, 512, "image/webp", true, "h2", "https://cdn.example.com/cats/s2.webp"),
    )

    private val packs = listOf(samplePack)
    private val stickersByPack = mapOf(samplePack.packId to sampleStickers)

    @Test
    fun `filterStickersForQuery matches emoji and pack title`() {
        assertEquals(listOf("s1"), filterStickersForQuery(packs, stickersByPack, "🐱").map { it.second.stickerId })
        assertEquals(listOf("s2"), filterStickersForQuery(packs, stickersByPack, "🔥").map { it.second.stickerId })
        assertEquals(listOf("s1", "s2"), filterStickersForQuery(packs, stickersByPack, "cool").map { it.second.stickerId })
        assertTrue(filterStickersForQuery(packs, stickersByPack, "zzzz").isEmpty())
    }

    @Test
    fun `stickersMatchingComposerEmoji triggers only on standalone emoji input`() {
        assertEquals(listOf("s1"), stickersMatchingComposerEmoji("🐱", packs, stickersByPack).map { it.second.stickerId })
        assertEquals(listOf("s2"), stickersMatchingComposerEmoji("  🔥  ", packs, stickersByPack).map { it.second.stickerId })
        assertTrue(stickersMatchingComposerEmoji("hello world", packs, stickersByPack).isEmpty())
        assertTrue(stickersMatchingComposerEmoji("🐱 hello", packs, stickersByPack).isEmpty())
        assertTrue(stickersMatchingComposerEmoji("", packs, stickersByPack).isEmpty())
    }

    @Test
    fun `isStickerOnly distinguishes pure stickers from mixed posts`() {
        val sticker = StoryPart.Sticker(
            src = "https://cdn.example.com/cats/s1.webp",
            width = 512,
            height = 512,
            emoji = "🐱",
            packRef = "https://cdn.example.com/cats/pack.json",
            packTitle = "Cool Cats",
            stickerId = "s1",
        )
        assertTrue(isStickerOnly(listOf(sticker)))
        assertFalse(isStickerOnly(emptyList()))
        assertFalse(isStickerOnly(listOf(sticker, StoryPart.Text(androidx.compose.ui.text.AnnotatedString("hi")))))
    }

    @Test
    fun `StoryRenderer renders a sticker and routes taps to LocalStickerTap`() = runComposeUiTest {
        var tapped: StoryPart.Sticker? = null
        val sticker = StoryPart.Sticker(
            src = "https://cdn.example.com/cats/s1.webp",
            width = 512,
            height = 512,
            emoji = "🐱",
            packRef = "https://cdn.example.com/cats/pack.json",
            packTitle = "Cool Cats",
            stickerId = "s1",
        )
        setContent {
            CompositionLocalProvider(
                LocalStickerTap provides { tapped = it },
            ) {
                TalonTheme(darkTheme = false) {
                    StoryRenderer(
                        parts = listOf(sticker),
                        onMentionTap = {},
                        onLinkTap = {},
                        onImageTap = {},
                    )
                }
            }
        }
        onNodeWithContentDescription("🐱 Sticker").performClick()
        assertEquals(sticker, tapped)
    }

    @Test
    fun `StickerPickerPanel renders empty state CTA and opens Telegram importer`() = runComposeUiTest {
        val dir = createTempDirectory("talon-sticker-ui-").toFile()
        val db = Room.databaseBuilder<AppDatabase>(File(dir, "t.db").absolutePath)
            .setDriver(BundledSQLiteDriver())
            .fallbackToDestructiveMigration(dropAllTables = true)
            .build()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val http = HttpClient(MockEngine { respond("", HttpStatusCode.NotFound) })
        val repo = StickerRepo(db, http, { _, _, _, _, _, _ -> "" }, { "~zod" }, null, scope = scope)
        try {
            var opened: StickerSheetTarget? = null
            setContent {
                CompositionLocalProvider(
                    LocalStickerSheetOpener provides { opened = it },
                ) {
                    TalonTheme(darkTheme = false) {
                        StickerPickerPanel(
                            stickerRepo = repo,
                            onSendSticker = { _, _ -> },
                            onClose = {},
                        )
                    }
                }
            }
            onNodeWithText("No sticker packs yet").assertExists()
            onNodeWithText("Import from Telegram").performClick()
            assertTrue(opened is StickerSheetTarget.FromTelegramInput)
        } finally {
            scope.cancel()
            closeAfter(db)
            dir.deleteRecursively()
        }
    }

    @Test
    fun `StickerPackCreatorDialog loads existing pack asynchronously for editing without wiping`() = runComposeUiTest {
        val dir = createTempDirectory("talon-sticker-edit-").toFile()
        val db = Room.databaseBuilder<AppDatabase>(File(dir, "t.db").absolutePath)
            .setDriver(BundledSQLiteDriver())
            .fallbackToDestructiveMigration(dropAllTables = true)
            .build()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val http = HttpClient(MockEngine { respond("", HttpStatusCode.NotFound) })
        val repo = StickerRepo(db, http, { _, _, _, _, _, _ -> "" }, { "~zod" }, null, scope = scope)
        kotlinx.coroutines.runBlocking {
            db.stickers().replacePackAndStickers(samplePack, sampleStickers)
        }
        try {
            setContent {
                TalonTheme(darkTheme = false) {
                    StickerPackCreatorDialog(
                        editPackId = samplePack.packId,
                        stickerRepo = repo,
                        onDismiss = {},
                    )
                }
            }
            waitUntil(timeoutMillis = 5_000) {
                onAllNodes(androidx.compose.ui.test.hasText("Cool Cats")).fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithText("Cool Cats").assertExists()
            onNodeWithText("2 / 120 stickers", substring = true).assertExists()
            onNodeWithText("Save & upload").assertExists()
        } finally {
            scope.cancel()
            closeAfter(db)
            dir.deleteRecursively()
        }
    }

    @Test
    fun `ReactionChip renders sticker reaction image and respects guarded content fallback`() = runComposeUiTest {
        val cord = io.nisfeb.talon.urbit.encodeStickerReaction(
            emoji = "🐱",
            src = "https://cdn.example.com/cats/s1.webp",
            packRef = "https://cdn.example.com/cats/pack.json",
            packTitle = "Cool Cats",
            stickerId = "s1",
        )
        var clicked = 0
        setContent {
            TalonTheme(darkTheme = false) {
                io.nisfeb.talon.ui.screens.ReactionChip(
                    emoji = cord,
                    count = 2,
                    mine = true,
                    reactors = "You and Alice",
                    onClick = { clicked++ },
                )
            }
        }
        onNodeWithContentDescription("🐱 Sticker").performClick()
        onNodeWithText(" 2").assertExists()
        assertEquals(1, clicked)
    }

    @Test
    fun `ReactionPickerContent switches to Stickers tab and emits Option B sticker reaction`() = runComposeUiTest {
        val dir = createTempDirectory("talon-react-sticker-").toFile()
        val db = Room.databaseBuilder<AppDatabase>(File(dir, "t.db").absolutePath)
            .setDriver(BundledSQLiteDriver())
            .fallbackToDestructiveMigration(dropAllTables = true)
            .build()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val http = HttpClient(MockEngine { respond("", HttpStatusCode.NotFound) })
        val repo = StickerRepo(db, http, { _, _, _, _, _, _ -> "" }, { "~zod" }, null, scope = scope)
        kotlinx.coroutines.runBlocking {
            db.stickers().replacePackAndStickers(samplePack, sampleStickers)
        }
        try {
            var picked: String? = null
            setContent {
                CompositionLocalProvider(
                    io.nisfeb.talon.urbit.LocalStickerRepo provides repo,
                ) {
                    TalonTheme(darkTheme = false) {
                        androidx.compose.foundation.layout.Column {
                            ReactionPickerContent(
                                frequent = emptyList(),
                                onPick = { picked = it },
                            )
                        }
                    }
                }
            }
            onNodeWithText("Stickers").performClick()
            waitUntil(timeoutMillis = 5_000) {
                onAllNodes(androidx.compose.ui.test.hasContentDescription("Cool Cats 🐱 😀")).fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithContentDescription("Cool Cats 🐱 😀").performClick()
            val decoded = io.nisfeb.talon.urbit.decodeStickerReaction(picked)
            assertEquals("🐱", decoded?.emoji)
            assertEquals("https://cdn.example.com/cats/s1.webp", decoded?.src)
            assertEquals("https://cdn.example.com/cats/pack.json", decoded?.packRef)
        } finally {
            scope.cancel()
            closeAfter(db)
            dir.deleteRecursively()
        }
    }

    @Test
    fun `StickerPickerPanel tab long-press lets the user delete a pack with confirmation`() = runComposeUiTest {
        val dir = createTempDirectory("talon-sticker-del-picker-").toFile()
        val db = Room.databaseBuilder<AppDatabase>(File(dir, "t.db").absolutePath)
            .setDriver(BundledSQLiteDriver())
            .fallbackToDestructiveMigration(dropAllTables = true)
            .build()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val http = HttpClient(MockEngine { respond("", HttpStatusCode.NotFound) })
        val repo = StickerRepo(db, http, { _, _, _, _, _, _ -> "" }, { "~zod" }, null, scope = scope)
        kotlinx.coroutines.runBlocking {
            db.stickers().replacePackAndStickers(samplePack, sampleStickers)
        }
        try {
            setContent {
                TalonTheme(darkTheme = false) {
                    StickerPickerPanel(
                        stickerRepo = repo,
                        onSendSticker = { _, _ -> },
                        onClose = {},
                    )
                }
            }
            waitUntil(timeoutMillis = 5_000) {
                onAllNodesWithContentDescription("Cool Cats").fetchSemanticsNodes().isNotEmpty()
            }
            // Long-press pack tab → Delete pack → Cancel preserves pack.
            onNodeWithContentDescription("Cool Cats").performTouchInput { longClick() }
            onNodeWithText("Delete pack").performClick()
            onNodeWithText("Delete \"Cool Cats\"?").assertExists()
            onNodeWithText("Uploaded files stay hosted", substring = true).assertExists()
            onNodeWithText("Cancel").performClick()
            assertEquals(1, kotlinx.coroutines.runBlocking { db.stickers().allPacks().size })

            // Confirm uninstalls the pack and returns to the empty state.
            onNodeWithContentDescription("Cool Cats").performTouchInput { longClick() }
            onNodeWithText("Delete pack").performClick()
            onNodeWithText("Delete").performClick()
            waitUntil(timeoutMillis = 5_000) {
                onAllNodesWithText("No sticker packs yet").fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals(0, kotlinx.coroutines.runBlocking { db.stickers().allPacks().size })
        } finally {
            scope.cancel()
            closeAfter(db)
            dir.deleteRecursively()
        }
    }

    @Test
    fun `StickerPackPreviewDialog still lets the user delete an installed pack when manifest fetch fails`() = runComposeUiTest {
        val dir = createTempDirectory("talon-sticker-del-offline-").toFile()
        val db = Room.databaseBuilder<AppDatabase>(File(dir, "t.db").absolutePath)
            .setDriver(BundledSQLiteDriver())
            .fallbackToDestructiveMigration(dropAllTables = true)
            .build()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val http = HttpClient(MockEngine { respond("", HttpStatusCode.NotFound) })
        val repo = StickerRepo(db, http, { _, _, _, _, _, _ -> "" }, { "~bus" }, null, scope = scope)
        kotlinx.coroutines.runBlocking {
            db.stickers().replacePackAndStickers(samplePack, sampleStickers)
        }
        try {
            var dismissed = false
            setContent {
                TalonTheme(darkTheme = false) {
                    StickerPackPreviewDialog(
                        manifestUrl = samplePack.manifestUrl,
                        fallbackTitle = samplePack.title,
                        fallbackStickerSrc = null,
                        stickerRepo = repo,
                        onDismiss = { dismissed = true },
                    )
                }
            }
            waitUntil(timeoutMillis = 5_000) {
                onAllNodesWithText("Delete pack").fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithText("Delete pack").performClick()
            onNodeWithText("Delete \"Cool Cats\"?").assertExists()
            onNodeWithText("Delete").performClick()
            waitUntil(timeoutMillis = 5_000) { dismissed }
            waitUntil(timeoutMillis = 5_000) {
                kotlinx.coroutines.runBlocking { db.stickers().allPacks().isEmpty() }
            }
        } finally {
            scope.cancel()
            closeAfter(db)
            dir.deleteRecursively()
        }
    }

    @Test
    fun `StickerManagerDialog shows a single Delete action and removes the pack on confirm`() = runComposeUiTest {
        val dir = createTempDirectory("talon-sticker-del-mgr-").toFile()
        val db = Room.databaseBuilder<AppDatabase>(File(dir, "t.db").absolutePath)
            .setDriver(BundledSQLiteDriver())
            .fallbackToDestructiveMigration(dropAllTables = true)
            .build()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val http = HttpClient(MockEngine { respond("", HttpStatusCode.NotFound) })
        val repo = StickerRepo(db, http, { _, _, _, _, _, _ -> "" }, { "~zod" }, null, scope = scope)
        kotlinx.coroutines.runBlocking {
            db.stickers().replacePackAndStickers(samplePack, sampleStickers)
        }
        try {
            setContent {
                TalonTheme(darkTheme = false) {
                    StickerManagerDialog(
                        stickerRepo = repo,
                        onDismiss = {},
                        onOpenTarget = {},
                    )
                }
            }
            waitUntil(timeoutMillis = 5_000) {
                onAllNodesWithText("Cool Cats").fetchSemanticsNodes().isNotEmpty()
            }
            // No duplicate trash icon beside the Delete text button.
            assertEquals(0, onAllNodesWithContentDescription("Delete pack").fetchSemanticsNodes().size)
            assertEquals(1, onAllNodesWithText("Delete").fetchSemanticsNodes().size)

            onNodeWithText("Delete").performClick()
            onNodeWithText("Delete \"Cool Cats\"?").assertExists()
            onNodeWithText("Cancel").performClick()
            assertEquals(1, kotlinx.coroutines.runBlocking { db.stickers().allPacks().size })

            onNodeWithText("Delete").performClick()
            onAllNodesWithText("Delete")[1].performClick()
            waitUntil(timeoutMillis = 5_000) {
                onAllNodesWithText("No sticker packs installed yet.").fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals(0, kotlinx.coroutines.runBlocking { db.stickers().allPacks().size })
        } finally {
            scope.cancel()
            closeAfter(db)
            dir.deleteRecursively()
        }
    }

    @Test
    fun `StickerPackCreatorDialog in edit mode offers Delete pack with confirmation`() = runComposeUiTest {
        val dir = createTempDirectory("talon-sticker-del-edit-").toFile()
        val db = Room.databaseBuilder<AppDatabase>(File(dir, "t.db").absolutePath)
            .setDriver(BundledSQLiteDriver())
            .fallbackToDestructiveMigration(dropAllTables = true)
            .build()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val http = HttpClient(MockEngine { respond("", HttpStatusCode.NotFound) })
        val repo = StickerRepo(db, http, { _, _, _, _, _, _ -> "" }, { "~zod" }, null, scope = scope)
        kotlinx.coroutines.runBlocking {
            db.stickers().replacePackAndStickers(samplePack, sampleStickers)
        }
        try {
            var dismissed = false
            setContent {
                TalonTheme(darkTheme = false) {
                    StickerPackCreatorDialog(
                        editPackId = samplePack.packId,
                        stickerRepo = repo,
                        onDismiss = { dismissed = true },
                    )
                }
            }
            waitUntil(timeoutMillis = 5_000) {
                onAllNodesWithText("Delete pack").fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithText("Delete pack").performClick()
            onNodeWithText("Delete \"Cool Cats\"?").assertExists()
            onNodeWithText("Uploaded files stay hosted", substring = true).assertExists()
            onNodeWithText("Delete").performClick()
            waitUntil(timeoutMillis = 5_000) { dismissed }
            waitUntil(timeoutMillis = 5_000) {
                kotlinx.coroutines.runBlocking { db.stickers().allPacks().isEmpty() }
            }
        } finally {
            scope.cancel()
            closeAfter(db)
            dir.deleteRecursively()
        }
    }

    @Test
    fun `closing StickerManagerDialog immediately clears the Done banner`() = runComposeUiTest {
        val dir = createTempDirectory("talon-sticker-done-mgr-").toFile()
        val db = Room.databaseBuilder<AppDatabase>(File(dir, "t.db").absolutePath)
            .setDriver(BundledSQLiteDriver())
            .fallbackToDestructiveMigration(dropAllTables = true)
            .build()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val http = HttpClient(MockEngine { respond("", HttpStatusCode.NotFound) })
        val repo = StickerRepo(
            db = db,
            http = http,
            upload = { _, _, name, _, _, _ -> "https://cdn.example.com/$name" },
            ourPatp = { "~zod" },
            settingsSync = null,
            scope = scope,
        )
        kotlinx.coroutines.runBlocking {
            repo.publishCustomPack(
                title = "Cool Cats",
                items = listOf(
                    io.nisfeb.talon.urbit.CustomStickerDraft(
                        id = "s1",
                        fileName = "s1.webp",
                        mimeType = "image/webp",
                        hostedUrl = "https://cdn.example.com/cats/s1.webp",
                    ),
                ),
            ).getOrThrow()
        }
        try {
            var managerOpen by mutableStateOf(true)
            setContent {
                TalonTheme(darkTheme = false) {
                    StickerPickerPanel(
                        stickerRepo = repo,
                        onSendSticker = { _, _ -> },
                        onClose = {},
                    )
                    if (managerOpen) {
                        StickerManagerDialog(
                            stickerRepo = repo,
                            onDismiss = { managerOpen = false },
                            onOpenTarget = {},
                        )
                    }
                }
            }
            val bannerText = "\"Cool Cats\" is ready on all your devices."
            waitUntil(timeoutMillis = 5_000) {
                onAllNodesWithText(bannerText).fetchSemanticsNodes().isNotEmpty()
            }

            // Closing the modal clears Done immediately — both in repo state and in the underlying picker.
            onNodeWithText("Close").performClick()
            waitUntil(timeoutMillis = 5_000) {
                repo.jobState.value == io.nisfeb.talon.urbit.StickerJobState.Idle &&
                    onAllNodesWithText(bannerText).fetchSemanticsNodes().isEmpty()
            }

            // Reopening the manager modal must not bring back the stale Done banner.
            managerOpen = true
            waitForIdle()
            assertEquals(0, onAllNodesWithText(bannerText).fetchSemanticsNodes().size)
        } finally {
            scope.cancel()
            closeAfter(db)
            dir.deleteRecursively()
        }
    }

    @Test
    fun `closing StickerPickerPanel clears Done banner immediately but preserves Failed`() = runComposeUiTest {
        val dir = createTempDirectory("talon-sticker-done-picker-").toFile()
        val db = Room.databaseBuilder<AppDatabase>(File(dir, "t.db").absolutePath)
            .setDriver(BundledSQLiteDriver())
            .fallbackToDestructiveMigration(dropAllTables = true)
            .build()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val http = HttpClient(MockEngine { respond("", HttpStatusCode.NotFound) })
        val repo = StickerRepo(
            db = db,
            http = http,
            upload = { _, _, name, _, _, _ -> "https://cdn.example.com/$name" },
            ourPatp = { "~zod" },
            settingsSync = null,
            scope = scope,
        )
        kotlinx.coroutines.runBlocking {
            repo.publishCustomPack(
                title = "Cool Cats",
                items = listOf(
                    io.nisfeb.talon.urbit.CustomStickerDraft(
                        id = "s1",
                        fileName = "s1.webp",
                        mimeType = "image/webp",
                        hostedUrl = "https://cdn.example.com/cats/s1.webp",
                    ),
                ),
            ).getOrThrow()
        }
        try {
            var pickerOpen by mutableStateOf(true)
            setContent {
                TalonTheme(darkTheme = false) {
                    if (pickerOpen) {
                        StickerPickerPanel(
                            stickerRepo = repo,
                            onSendSticker = { _, _ -> },
                            onClose = { pickerOpen = false },
                        )
                    }
                }
            }
            val bannerText = "\"Cool Cats\" is ready on all your devices."
            onNodeWithText(bannerText).assertExists()

            onNodeWithContentDescription("Close stickers").performClick()
            waitUntil(timeoutMillis = 5_000) {
                repo.jobState.value == io.nisfeb.talon.urbit.StickerJobState.Idle
            }

            // Reopening the picker shows no stale Done banner.
            pickerOpen = true
            waitForIdle()
            assertEquals(0, onAllNodesWithText(bannerText).fetchSemanticsNodes().size)

            // A Failed state survives closing the picker until explicitly dismissed.
            kotlinx.coroutines.runBlocking {
                repo.publishCustomPack(title = "", items = emptyList())
            }
            waitUntil(timeoutMillis = 5_000) {
                onAllNodesWithText("Dismiss").fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithContentDescription("Close stickers").performClick()
            waitForIdle()
            assertTrue(repo.jobState.value is io.nisfeb.talon.urbit.StickerJobState.Failed)
        } finally {
            scope.cancel()
            closeAfter(db)
            dir.deleteRecursively()
        }
    }

    @Test
    fun `closing StickerPackPreviewDialog clears Done state from mirroring`() = runComposeUiTest {
        val dir = createTempDirectory("talon-sticker-done-preview-").toFile()
        val db = Room.databaseBuilder<AppDatabase>(File(dir, "t.db").absolutePath)
            .setDriver(BundledSQLiteDriver())
            .fallbackToDestructiveMigration(dropAllTables = true)
            .build()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val http = HttpClient(MockEngine { respond("", HttpStatusCode.NotFound) })
        val repo = StickerRepo(
            db = db,
            http = http,
            upload = { _, _, name, _, _, _ -> "https://cdn.example.com/$name" },
            ourPatp = { "~zod" },
            settingsSync = null,
            scope = scope,
        )
        kotlinx.coroutines.runBlocking {
            db.stickers().replacePackAndStickers(samplePack, sampleStickers)
            repo.publishCustomPack(
                title = "Cool Cats",
                items = listOf(
                    io.nisfeb.talon.urbit.CustomStickerDraft(
                        id = "s1",
                        fileName = "s1.webp",
                        mimeType = "image/webp",
                        hostedUrl = "https://cdn.example.com/cats/s1.webp",
                    ),
                ),
                note = "Mirrored to your storage.",
            ).getOrThrow()
        }
        try {
            var open by mutableStateOf(true)
            setContent {
                TalonTheme(darkTheme = false) {
                    if (open) {
                        StickerPackPreviewDialog(
                            manifestUrl = samplePack.manifestUrl,
                            fallbackTitle = samplePack.title,
                            fallbackStickerSrc = null,
                            stickerRepo = repo,
                            onDismiss = { open = false },
                        )
                    }
                }
            }
            assertTrue(repo.jobState.value is io.nisfeb.talon.urbit.StickerJobState.Done)
            onNodeWithText("Close").performClick()
            waitUntil(timeoutMillis = 5_000) {
                repo.jobState.value == io.nisfeb.talon.urbit.StickerJobState.Idle
            }
        } finally {
            scope.cancel()
            closeAfter(db)
            dir.deleteRecursively()
        }
    }
}
