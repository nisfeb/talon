package io.nisfeb.talon.ui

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
import io.nisfeb.talon.ui.theme.TalonTheme
import io.nisfeb.talon.ui.theme.accentInk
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

    private fun themed(accent: Color? = null, content: @Composable () -> Unit, check: ComposeUiTest.(Seen) -> Unit) = runComposeUiTest {
        val seen = Seen()
        setContent {
            TalonTheme(darkTheme = false, accentOverride = accent) {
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
        androidx.compose.foundation.layout.Column {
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
    fun `an unread thread's line reads on its own band, in the chat and in the thread list`() {
        // Amber, and a pale colour a profile could be.
        for (accent in listOf(null, Color(0xFFA7F3D0))) themed(accent, content = {
            androidx.compose.foundation.layout.Column {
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
    fun `accent words in a bubble or on an answer card read on it`() = themed(content = {
        androidx.compose.foundation.layout.Column {
            MessageBubble(BubbleKind.Theirs) { TextButton(onClick = {}) { Text("Show more") } }
            MessageBubble(BubbleKind.Mine) { TextButton(onClick = {}) { Text("Show less") } }
            ProposalCard(CardProposal(kind = "calendar", title = "Dentist", time = "Tomorrow, 9:00")) {}
        }
    }) { seen ->
        assertReads(words("Show more"), seen.raised, "another's bubble")
        assertReads(words("Show less"), seen.primary.copy(alpha = 0.22f).compositeOver(seen.surface), "our bubble")
        assertReads(words("Tomorrow, 9:00"), seen.raised, "an answer card")
    }
}
