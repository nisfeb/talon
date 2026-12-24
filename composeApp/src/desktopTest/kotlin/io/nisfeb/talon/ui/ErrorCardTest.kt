package io.nisfeb.talon.ui

import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import io.nisfeb.talon.ui.theme.TalonTheme
import io.nisfeb.talon.ui.theme.talonColors
import io.nisfeb.talon.util.Problem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** A failure is one card: the line in words, the raw text only behind Details. */
@OptIn(ExperimentalTestApi::class)
class ErrorCardTest {
    private val line = "Could not load your groups: your Groundwire node did not answer."
    private val raw = "IOException: Connect timeout [url=https://ship.test/x]"

    @Test
    fun `the line shows and the raw text does not until Details is tapped`() = runComposeUiTest {
        setContent { TalonTheme(darkTheme = false) { Surface { ErrorCard(Problem(line, details = raw)) } } }
        onNodeWithText(line).assertIsDisplayed()
        onNodeWithText("Details").assertIsDisplayed()
        assertTrue(onAllNodesWithText("https://ship.test/x", substring = true).fetchSemanticsNodes().isEmpty())
        assertTrue(onAllNodesWithText("IOException", substring = true).fetchSemanticsNodes().isEmpty())
        onNodeWithText("Details").performClick()
        onNodeWithText(raw).assertIsDisplayed()
        onNodeWithText("Copy error details").assertIsDisplayed()
        onNodeWithText("Details").performClick()
        assertTrue(onAllNodesWithText(raw, substring = true).fetchSemanticsNodes().isEmpty())
        assertTrue(onAllNodesWithText("Copy error details").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun `with no details there is no Details`() = runComposeUiTest {
        setContent { TalonTheme(darkTheme = false) { Surface { ErrorCard(Problem(line)) } } }
        onNodeWithText(line).assertIsDisplayed()
        assertTrue(onAllNodesWithText("Details").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun `with nothing to tap the line has the same room above and below`() = runComposeUiTest {
        setContent { TalonTheme(darkTheme = false) { Surface { ErrorCard(Problem(line)) } } }
        val card = onRoot().getBoundsInRoot()
        val text = onNodeWithText(line).getBoundsInRoot()
        val above = text.top - card.top
        val below = card.bottom - text.bottom
        // A line an odd number of pixels tall cannot be centred exactly.
        assertTrue(kotlin.math.abs((above - below).value) <= 1f, "above $above, below $below")
    }

    @Test
    fun `Try again shows only where there is something to try`() = runComposeUiTest {
        setContent { TalonTheme(darkTheme = false) { Surface { ErrorCard(Problem(line)) } } }
        assertTrue(onAllNodesWithText("Try again").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun `Try again runs once, under the label it is given`() = runComposeUiTest {
        var tries = 0
        setContent { TalonTheme(darkTheme = false) { Surface { ErrorCard(Problem(line), onRetry = { tries++ }, retryLabel = "Refresh") } } }
        assertTrue(onAllNodesWithText("Try again").fetchSemanticsNodes().isEmpty())
        onNodeWithText("Refresh").performClick()
        assertEquals(1, tries)
    }

    @Test
    fun `a slow ship is calm`() = runComposeUiTest {
        var calm by mutableStateOf(false)
        setContent { TalonTheme(darkTheme = false) { Surface { ErrorCard(Problem(line, calm = calm)) } } }
        val plain = onNodeWithText(line).textColour()
        calm = true
        waitForIdle()
        // The same words, in a quieter ink than an error's.
        onNodeWithText(line).assertIsDisplayed()
        assertNotEquals(plain, onNodeWithText(line).textColour())
        assertNotEquals(talonColors(false).error, onNodeWithText(line).textColour())
    }

    @Test
    fun `the card is announced`() = runComposeUiTest {
        setContent { TalonTheme(darkTheme = false) { Surface { ErrorCard(Problem(line, details = raw)) } } }
        val config = onNodeWithText(line).fetchSemanticsNode().let { n ->
            generateSequence(n) { it.parent }.map { it.config }.firstOrNull { SemanticsProperties.LiveRegion in it }
        }
        assertTrue(config != null, "a live region holds the line")
    }

    @Test
    fun `compact is one line with Details beside it`() = runComposeUiTest {
        setContent {
            val d = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(d.density, 1.5f)) {
                TalonTheme(darkTheme = false) {
                    Surface(Modifier.width(320.dp)) { ErrorCard(Problem("Not sent: the node refused it.", details = raw), compact = true) }
                }
            }
        }
        onNodeWithText("Not sent: the node refused it.").assertIsDisplayed()
        onNodeWithText("Details").assertIsDisplayed()
        val h = onRoot().fetchSemanticsNode().size.height / density.density
        assertTrue(h < 80f, "compact card is $h dp tall")
    }

    @Test
    fun `light and dark both read`() {
        for (dark in listOf(false, true)) runComposeUiTest {
            var ink = Color.Unspecified
            var ground = Color.Unspecified
            setContent {
                TalonTheme(darkTheme = dark) {
                    ground = MaterialTheme.colorScheme.surface
                    Surface { ErrorCard(Problem(line, details = raw)) }
                }
            }
            ink = onNodeWithText(line).textColour()
            assertTrue(contrast(ink, ground) >= 4.5f, "dark=$dark: ${contrast(ink, ground)}")
            ink = onNodeWithText("Details").textColour()
            assertTrue(contrast(ink, ground) >= 4.5f, "dark=$dark details: ${contrast(ink, ground)}")
        }
    }
}
