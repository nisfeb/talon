package io.nisfeb.talon.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import io.nisfeb.talon.ui.theme.TalonTheme
import io.nisfeb.talon.ui.theme.lateEdge
import io.nisfeb.talon.ui.theme.waitingEdge
import kotlin.test.Test
import kotlin.test.assertTrue

/** The thin edge on an Orrery card is a non-text mark: 3:1 against the page it sits on, in any theme. */
@OptIn(ExperimentalTestApi::class)
class WaitingEdgeContrastTest {
    private fun check(name: String, surface: Color?, dark: Boolean) = runComposeUiTest {
        var waiting = Color.Unspecified
        var late = Color.Unspecified
        var page = Color.Unspecified
        setContent {
            TalonTheme(darkTheme = dark) {
                val look = if (surface == null) MaterialTheme.colorScheme else MaterialTheme.colorScheme.copy(surface = surface)
                androidx.compose.material3.MaterialTheme(colorScheme = look) {
                    waiting = MaterialTheme.waitingEdge
                    late = MaterialTheme.lateEdge
                    page = MaterialTheme.colorScheme.surface
                }
            }
        }
        waitForIdle()
        assertTrue(contrast(waiting, page) >= 3f, "$name waiting edge ${contrast(waiting, page)}")
        assertTrue(contrast(late, page) >= 3f, "$name late edge ${contrast(late, page)}")
    }

    @Test fun `light`() = check("light", null, false)
    @Test fun `dark`() = check("dark", null, true)
    @Test fun `a custom theme with a yellow surface`() = check("yellow", Color(0xFFFFF59D), false)
}
