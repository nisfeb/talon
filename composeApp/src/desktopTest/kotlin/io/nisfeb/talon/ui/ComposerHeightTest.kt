package io.nisfeb.talon.ui

import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.Density
import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.nisfeb.talon.data.AppDatabase
import io.nisfeb.talon.ui.theme.TalonTheme
import io.nisfeb.talon.urbit.TlonChatRepo
import io.nisfeb.talon.util.createAppHttpClient
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A user reported that with a bigger text size the message box changed
 * height by a few pixels as they started typing. Material draws a
 * field's placeholder in its own style, so the empty box was sized by
 * that and the typed one by the composer's. At the default size the
 * field's minimum height hid the difference.
 */
@OptIn(ExperimentalTestApi::class)
class ComposerHeightTest {

    private val idle = object : ChatSendStrategy {
        override suspend fun sendText(text: String) = Unit
        override suspend fun sendImage(src: String, width: Int, height: Int, alt: String, caption: String) = Unit
        override val supportsQuote = false
        override suspend fun sendQuote(body: String, quoteWhom: String, quoteId: String) = Unit
    }

    @Test
    fun `the message box keeps its height when typing starts, at every text size`() {
        for (scale in listOf(1f, 1.3f, 1.6f, 2f)) {
            val (empty, typed) = heights(scale)
            assertEquals(empty, typed, "at text size $scale the box went from $empty to $typed")
        }
    }

    @Test
    fun `the assistant's empty and typed field are the chat's height at 1x, 1_5x and 2x text`() {
        for (scale in listOf(1f, 1.5f, 2f)) {
            val chat = pillHeight(scale, assistant = false)
            val empty = pillHeight(scale, assistant = true, typed = "")
            val typed = pillHeight(scale, assistant = true, typed = "hello")
            assertEquals(empty, typed, "at text size $scale the assistant's box went from $empty to $typed")
            assertEquals(chat, empty, "at text size $scale the chat's pill is $chat and the assistant's $empty")
        }
    }

    /**
     * The pill's height, drawn by the chat's composer or by the assistant's
     * parts: the same three shared pieces the assistant's dock is made of.
     */
    private fun pillHeight(fontScale: Float, assistant: Boolean, typed: String = ""): Float {
        val tmp = createTempDirectory(prefix = "talon-height-").toFile()
        val db = Room.databaseBuilder<AppDatabase>(File(tmp, "t.db").absolutePath)
            .setDriver(BundledSQLiteDriver())
            .fallbackToDestructiveMigration(dropAllTables = true)
            .build()
        try {
            var height = 0f
            runComposeUiTest {
                val whom = "chat/~nec/tlon-studio/general"
                val drafts = InMemoryDraftStore()
                setContent {
                    val d = LocalDensity.current
                    CompositionLocalProvider(LocalDensity provides Density(d.density, fontScale)) {
                        TalonTheme(darkTheme = false) {
                            if (assistant) {
                                var text by remember { mutableStateOf(typed) }
                                ComposerPill(focused = false, onPicture = false, start = 16.dp) {
                                    BasicTextField(
                                        value = text,
                                        onValueChange = { text = it },
                                        textStyle = androidx.compose.material3.MaterialTheme.typography.bodyMedium,
                                        decorationBox = { inner ->
                                            ComposerField(showPlaceholder = text.isEmpty(), placeholder = "Ask or tell", innerTextField = inner)
                                        },
                                        modifier = Modifier.weight(1f),
                                    )
                                    ComposerSendDisc(sendable = false, label = "Send", onClick = {}, icon = Icons.AutoMirrored.Filled.Send)
                                }
                            } else {
                                val state = rememberComposerState(whom, drafts)
                                ChatComposer(
                                    state = state, db = db, repo = TlonChatRepo(db), http = createAppHttpClient(),
                                    drafts = drafts, whom = whom, contactMap = ContactMap.EMPTY, allShips = emptyList(),
                                    canSend = true, hideComposerButtons = true, focusOnOpen = false, strategy = idle,
                                )
                            }
                        }
                    }
                }
                waitForIdle()
                height = onNodeWithTag("composer-pill").fetchSemanticsNode().size.height.toFloat()
            }
            return height
        } finally {
            io.nisfeb.talon.urbit.closeAfter(db)
            tmp.deleteRecursively()
        }
    }

    /** The box's height empty, then with a word typed, at [fontScale]. */
    private fun heights(fontScale: Float): Pair<Float, Float> {
        val tmp = createTempDirectory(prefix = "talon-height-").toFile()
        val db = Room.databaseBuilder<AppDatabase>(File(tmp, "t.db").absolutePath)
            .setDriver(BundledSQLiteDriver())
            .fallbackToDestructiveMigration(dropAllTables = true)
            .build()
        try {
            var result = 0f to 0f
            runComposeUiTest {
                val whom = "chat/~nec/tlon-studio/general"
                val drafts = InMemoryDraftStore()
                lateinit var state: ComposerState
                setContent {
                    val d = LocalDensity.current
                    CompositionLocalProvider(LocalDensity provides Density(d.density, fontScale)) {
                        TalonTheme(darkTheme = false) {
                            state = rememberComposerState(whom, drafts)
                            ChatComposer(
                                state = state, db = db, repo = TlonChatRepo(db), http = createAppHttpClient(),
                                drafts = drafts, whom = whom, contactMap = ContactMap.EMPTY, allShips = emptyList(),
                                canSend = true, hideComposerButtons = true, focusOnOpen = false, strategy = idle,
                            )
                        }
                    }
                }
                waitForIdle()
                val box = onNode(hasSetTextAction())
                val empty = box.fetchSemanticsNode().size.height.toFloat()
                state.draft = TextFieldValue("hello", TextRange(5))
                waitForIdle()
                result = empty to box.fetchSemanticsNode().size.height.toFloat()
            }
            return result
        } finally {
            io.nisfeb.talon.urbit.closeAfter(db)
            tmp.deleteRecursively()
        }
    }
}
