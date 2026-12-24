package io.nisfeb.talon.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.width
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.runtime.CompositionLocalProvider
import io.nisfeb.talon.ui.theme.TalonTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** One order for every dialog: text Cancel, one filled main button, a red action apart. */
@OptIn(ExperimentalTestApi::class)
class TalonDialogTest {
    private class Seen(var primary: Color = Color.Unspecified, var error: Color = Color.Unspecified, var surface: Color = Color.Unspecified)

    private fun shown(
        scale: Float = 1f,
        content: @Composable (dismiss: () -> Unit) -> Unit,
        check: ComposeUiTest.(Seen, () -> Int) -> Unit,
    ) = runComposeUiTest {
        val seen = Seen()
        var dismissed = 0
        setContent {
            TalonTheme {
                MaterialTheme.colorScheme.let { seen.primary = it.primary; seen.error = it.error; seen.surface = it.surfaceContainerHigh }
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                    content { dismissed++ }
                }
            }
        }
        waitForIdle()
        check(seen) { dismissed }
    }

    /** The colour at the left edge of a button, inside its fill and outside its label. */
    private fun SemanticsNodeInteraction.edge(): Color {
        val img = captureToImage().toPixelMap()
        return img[2, img.height / 2]
    }

    private fun ComposeUiTest.left(text: String) = onNodeWithText(text).fetchSemanticsNode().boundsInRoot.left
    private fun ComposeUiTest.right(text: String) = onNodeWithText(text).fetchSemanticsNode().boundsInRoot.right

    @Test
    fun `Cancel is text, the main button is filled`() = shown(content = { d ->
        TalonDialog(d, "Rename", DialogAction("Save") {}, text = { Text("body") })
    }) { seen, _ ->
        assertEquals(seen.primary, onNodeWithText("Save").edge())
        assertNotEquals(seen.primary, onNodeWithText("Cancel").edge())
        assertNotEquals(seen.error, onNodeWithText("Cancel").edge())
    }

    @Test
    fun `Cancel sits left of the main button`() = shown(content = { d ->
        TalonDialog(d, "Rename", DialogAction("Save") {})
    }) { _, _ ->
        assertTrue(right("Cancel") <= left("Save"), "Cancel ends at ${right("Cancel")}, Save starts at ${left("Save")}")
    }

    @Test
    fun `a danger action is at the start, at least 24dp from Cancel, and red`() = shown(content = { d ->
        TalonDialog(d, "Series", null, danger = DialogAction("Delete series") {}, secondary = listOf(DialogAction("Skip this one") {}))
    }) { seen, _ ->
        assertEquals(seen.error, onNodeWithText("Delete series").textColour())
        assertTrue(left("Delete series") < left("Skip this one"))
        assertTrue(left("Skip this one") < left("Cancel"))
        val gap = left("Skip this one") - right("Delete series")
        assertTrue(gap >= 24 * 1f, "the gap is $gap px")
    }

    // On a narrow phone they share a row only with the gap kept; else Cancel drops below.
    @Test
    fun `on a 280dp dialog a danger action still keeps its 24dp`() = shown(content = { d ->
        TalonDialog(d, "Series", null, modifier = Modifier.width(280.dp), danger = DialogAction("Delete series") {})
    }) { _, _ ->
        val danger = onNodeWithText("Delete series").fetchSemanticsNode().boundsInRoot
        val cancel = onNodeWithText("Cancel").fetchSemanticsNode().boundsInRoot
        assertTrue(cancel.left - danger.right >= 24f || cancel.top >= danger.bottom, "$danger $cancel")
    }

    @Test
    fun `a dialog has at most one filled button`() = shown(content = { d ->
        TalonDialog(d, "Event", DialogAction("Save") {}, danger = DialogAction("Delete") {}, secondary = listOf(DialogAction("Skip") {}))
    }) { seen, _ ->
        val filled = listOf("Delete", "Skip", "Cancel", "Save").count { onNodeWithText(it).edge() == seen.primary }
        assertEquals(1, filled)
        assertEquals(seen.primary, onNodeWithText("Save").edge())
    }

    @Test
    fun `a destructive dialog has no filled button`() = shown(content = { d ->
        ConfirmDestructive("Delete this theme?", "It goes.", onConfirm = {}, onDismiss = d)
    }) { seen, _ ->
        assertEquals(seen.error, onNodeWithText("Delete").textColour())
        assertNotEquals(seen.primary, onNodeWithText("Delete").edge())
        assertTrue(left("Delete") < left("Cancel"))
    }

    @Test
    fun `Cancel always closes it and calls only onDismissRequest`() {
        var saved = 0
        shown(content = { d -> TalonDialog(d, "Rename", DialogAction("Save") { saved++ }) }) { _, dismissed ->
            onNodeWithText("Cancel").performClick()
            assertEquals(1, dismissed())
            assertEquals(0, saved)
        }
    }

    @Test
    fun `the main button does what it was given`() {
        var saved = 0
        shown(content = { d -> TalonDialog(d, "Rename", DialogAction("Save") { saved++ }) }) { _, dismissed ->
            onNodeWithText("Save").performClick()
            assertEquals(1, saved)
            assertEquals(0, dismissed())
        }
    }

    @Test
    fun `a disabled main button is shown disabled and not clickable`() {
        var saved = 0
        shown(content = { d -> TalonDialog(d, "Rename", DialogAction("Save", enabled = false) { saved++ }) }) { _, _ ->
            onNodeWithText("Save").assertIsNotEnabled()
            onNodeWithText("Cancel").assertIsEnabled()
            onNodeWithText("Save").performClick()
            assertEquals(0, saved)
        }
    }

    @Test
    fun `with no main action there is only Cancel`() = shown(content = { d ->
        TalonDialog(d, "Done", null, text = { Text("body") })
    }) { _, _ ->
        assertEquals(1, onAllNodesWithText("Cancel").fetchSemanticsNodes().size)
        assertFalse(onAllNodesWithText("Save").fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun `at 1_5 times text size no label is cut`() = shown(scale = 1.5f, content = { d ->
        TalonDialog(d, "Event", DialogAction("Save event") {}, danger = DialogAction("Delete series") {}, secondary = listOf(DialogAction("Skip this one") {}))
    }) { _, _ ->
        listOf("Save event", "Delete series", "Skip this one", "Cancel").forEach { label ->
            val layout = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
            onNodeWithText(label).fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult].action!!.invoke(layout)
            val n = onNodeWithText(label).fetchSemanticsNode()
            assertTrue(layout.single().size.width <= n.boundsInRoot.width, "$label is cut: text ${layout.single().size.width}px in ${n.boundsInRoot.width}px")
            assertTrue(n.boundsInRoot.right <= 1024f && n.boundsInRoot.left >= 0f, "$label is off the window")
            assertEquals(1, layout.single().lineCount, "$label wraps")
        }
    }
}
