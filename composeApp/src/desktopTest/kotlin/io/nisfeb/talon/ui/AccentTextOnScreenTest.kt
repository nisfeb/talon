package io.nisfeb.talon.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.text.TextLayoutResult
import io.nisfeb.talon.ai.CardProposal
import io.nisfeb.talon.orrery.OrreryAction
import io.nisfeb.talon.ui.screens.OrreryActionsScreen
import io.nisfeb.talon.ui.theme.TalonTheme
import io.nisfeb.talon.ui.theme.accentInk
import io.nisfeb.talon.urbit.StickerJobState
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** The colour a text was laid out in. */
internal fun SemanticsNodeInteraction.textColour(): Color {
    val out = mutableListOf<TextLayoutResult>()
    fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!.invoke(out)
    return out.single().layoutInput.style.color
}

/** Accent words read where they are drawn: the page, a card, a bubble, a tinted band. */
@OptIn(ExperimentalTestApi::class)
class AccentTextOnScreenTest {
    private class Seen(var ink: Color = Color.Unspecified, var primary: Color = Color.Unspecified, var variant: Color = Color.Unspecified, var surface: Color = Color.Unspecified, var raised: Color = Color.Unspecified)

    private fun themed(accent: Color? = null, dark: Boolean = false, content: @Composable () -> Unit, check: ComposeUiTest.(Seen) -> Unit) = runComposeUiTest {
        val seen = Seen()
        setContent {
            TalonTheme(darkTheme = dark, accentOverride = accent) {
                MaterialTheme.colorScheme.let { seen.primary = it.primary; seen.variant = it.surfaceVariant; seen.surface = it.surface; seen.raised = it.surfaceContainerHighest }
                seen.ink = MaterialTheme.accentInk
                Surface { content() }
            }
        }
        waitForIdle()
        check(seen)
    }

    private fun ComposeUiTest.words(text: String) = onNodeWithText(text, useUnmergedTree = true).textColour()

    private fun assertReads(text: Color, on: Color, what: String) =
        assertTrue(contrast(text, on) >= 4.5f, "$what: $text on $on is ${contrast(text, on)}:1")

    @Test
    fun `a text button reads in light mode`() = themed(content = {
        Column {
            TextButton(onClick = {}) { Text("Cancel") }
            OutlinedButton(onClick = {}) { Text("Deny") }
        }
    }) {
        assertEquals(Color(0xFFB45309), words("Cancel"))
        assertEquals(Color(0xFFB45309), words("Deny"))
    }

    @Test
    fun `a disabled text button is not full strength`() = themed(content = {
        TextButton(onClick = {}, enabled = false) { Text("Cancel") }
    }) { assertNotEquals(it.ink, words("Cancel")) }

    @OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
    @Test
    fun `today in a date picker reads`() {
        val today = kotlin.time.Clock.System.now().toEpochMilliseconds()
        themed(content = {
            // Another day chosen, so today is only outlined.
            DatePicker(androidx.compose.material3.rememberDatePickerState(initialSelectedDateMillis = today + 400L * 86_400_000, initialDisplayedMonthMillis = today))
        }) {
            val day = onNode(androidx.compose.ui.test.hasText("Today", substring = true) and androidx.compose.ui.test.hasClickAction())
            // The number has no semantics of its own, so its pixels are read.
            val px = day.captureToImage().toPixelMap()
            val drawn = (0 until px.width).flatMap { x -> (0 until px.height).map { y -> px[x, y] } }.toSet()
            assertTrue(it.ink in drawn, "today's number is not in the ink")
            assertTrue(it.primary !in drawn, "today is still drawn in the raw accent")
        }
    }

    @Test
    fun `a focused field's label reads`() = themed(content = {
        OutlinedTextField(value = "", onValueChange = {}, label = { Text("Name") }, modifier = Modifier.testTag("field"))
    }) {
        onNodeWithTag("field").requestFocus()
        waitForIdle()
        mainClock.advanceTimeBy(1_000)
        assertEquals(it.ink, words("Name"))
    }

    @Test
    fun `an unread thread's pill and the chip above the chat read on their own bands`() {
        // Amber, and a pale colour a profile could be.
        for (accent in listOf(null, Color(0xFFA7F3D0))) themed(accent, content = {
            Column {
                ThreadIndicator(count = 3, lastSentMs = 0, lastAuthor = "", contactMap = ContactMap(), nowMs = 0, onClick = {}, hasUnread = true)
                FollowedThreadsChip(2) {}
            }
        }) { seen ->
            for (page in listOf(seen.surface, seen.variant)) {
                assertReads(words("3 replies"), seen.primary.copy(alpha = 0.20f).compositeOver(page), "the chat's pill, accent $accent")
                assertReads(words("2 threads you follow have new replies"), seen.primary.copy(alpha = 0.15f).compositeOver(page), "the chat's chip, accent $accent")
            }
        }
    }

    @Test
    fun `the followed threads sheet's chat names read on its rows, in amber and in a pale colour`() {
        val row = io.nisfeb.talon.data.FollowedThreadRow(
            whom = "~zod", parentPostId = "170", parentAuthor = null, parentContent = null,
            replyCount = 2, lastReplyMs = null, lastReplier = null, lastReplyId = null, unread = 3,
        )
        val label = ContactMap().conversationLabel("~zod")
        for (accent in listOf(null, Color(0xFFA7F3D0))) for (dark in listOf(false, true)) themed(accent, dark, content = {
            FollowedThreadsList(listOf(row), ContactMap(), showChat = true, onOpen = {})
        }) { seen ->
            assertReads(words(label), seen.surface, "a thread's chat name, accent $accent dark $dark")
            assertEquals(seen.ink, words(label))
        }
    }

    @Test
    fun `accent words in a bubble or on an answer card read on it`() = themed(content = {
        Column {
            MessageBubble(BubbleKind.Theirs) { TextButton(onClick = {}) { Text("Show more") } }
            MessageBubble(BubbleKind.Mine) { TextButton(onClick = {}) { Text("Show less") } }
            ProposalCard(CardProposal(kind = "calendar", title = "Dentist", time = "Tomorrow, 9:00")) {}
        }
    }) { seen ->
        assertReads(words("Show more"), seen.raised, "another's bubble")
        assertReads(words("Show less"), seen.primary.copy(alpha = 0.22f).compositeOver(seen.surface), "our bubble")
        assertReads(words("Tomorrow, 9:00"), seen.raised, "an answer card")
    }

    @Test
    fun `a button on a coloured band reads on it, in light and dark, whatever the accent`() {
        val late = OrreryAction("a", "task", "Renew passport", JsonObject(mapOf("priority" to JsonPrimitive("high"))), emptyList(), "2026-01-01T00:00:00Z", "approved", "owner")
        for (dark in listOf(false, true)) for (accent in listOf(null, Color(0xFF2563EB), Color(0xFFA7F3D0))) {
            lateinit var cs: ColorScheme
            themed(accent, dark, content = {
                cs = MaterialTheme.colorScheme
                Column {
                    PartyLineAsking(onCancel = {})
                    LandingBanner(LandingProgress("Joining", 9), terminalLine = null, onOpenTerminal = {}, onDismiss = {})
                    StickerJobBanner(StickerJobState.Failed("No", details = "x"), onDismiss = {}, onDismissDone = {})
                    OrreryActionsScreen(
                        actions = listOf(late, late.copy(id = "b", title = "Call Mum", due = null, status = "proposed", payload = JsonObject(emptyMap()))),
                        onBack = {}, header = false, marks = true, onDecide = { _, _, _ -> }, onOpen = {}, onSnooze = {}, onPriority = { _, _ -> },
                    )
                }
            }) {
                val what = "dark=$dark accent=$accent"
                assertReads(words("Cancel"), cs.secondaryContainer, "the party line's Cancel, $what")
                assertReads(words("Terminal"), cs.secondaryContainer, "the landing's Terminal, $what")
                assertReads(words("Dismiss"), cs.errorContainer, "a failed sticker's Dismiss, $what")
                assertReads(words("Not high"), cs.errorContainer, "a late action's Not high, $what")
                assertReads(words("Snooze 1 h"), cs.errorContainer, "a late action's Snooze, $what")
                assertReads(words("Reject"), cs.primaryContainer, "a waiting action's Reject, $what")
            }
        }
    }
}
