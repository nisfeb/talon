package io.nisfeb.talon.ui

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.foundation.layout.size
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import io.nisfeb.talon.ui.theme.TalonTheme
import io.nisfeb.talon.util.Problem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class NeedsSetupTest {
    private fun run(
        label: String? = "Turn on Orrery", problem: Problem? = null, scale: Float = 1f, width: Int = 400, height: Int = 800,
        onClick: () -> Unit = {}, block: androidx.compose.ui.test.ComposeUiTest.() -> Unit,
    ) = runComposeUiTest {
        setContent {
            androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides Density(1f, scale)) {
                TalonTheme(darkTheme = false) {
                    androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.size(width.dp, height.dp)) {
                        NeedsSetup("Orrery isn't enabled yet", "Orrery keeps track of what you owe.", label, if (label == null) null else onClick, problem)
                    }
                }
            }
        }
        block()
    }

    private fun androidx.compose.ui.test.ComposeUiTest.clickables() = onAllNodes(hasClickAction()).fetchSemanticsNodes().size

    @Test
    fun `it says what it does and has exactly one button`() {
        var clicked = 0
        run(onClick = { clicked++ }) {
            assertEquals(1, clickables())
            onNodeWithText("Orrery keeps track of what you owe.").assertExists()
            onNodeWithText("Turn on Orrery").performClick()
            assertEquals(1, clicked)
        }
    }

    @Test
    fun `with no label there is no button`() = run(label = null) { assertEquals(0, clickables()) }

    @Test
    fun `a problem shows above the button and Details works`() = run(problem = Problem("Your node did not answer.", details = "HTTP 502 from /apps/orrery")) {
        val top = { t: String -> onNodeWithText(t).fetchSemanticsNode().boundsInRoot.top }
        assertTrue(top("Your node did not answer.") < top("Turn on Orrery"))
        assertTrue(onAllNodesWithText("HTTP 502 from /apps/orrery").fetchSemanticsNodes().isEmpty())
        onNodeWithText("Details").performClick()
        onNodeWithText("HTTP 502 from /apps/orrery").assertExists()
    }

    @Test
    fun `at 320dp and 1_5 text the button is reachable by scrolling`() = run(scale = 1.5f, width = 320, height = 300, problem = Problem("Your node did not answer.")) {
        onNodeWithText("Turn on Orrery").performScrollTo().assertIsDisplayed()
    }
}
