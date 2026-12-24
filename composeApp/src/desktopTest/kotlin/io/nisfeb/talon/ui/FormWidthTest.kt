package io.nisfeb.talon.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import io.nisfeb.talon.ui.theme.TalonTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A form's fields stop at 640dp and share one width. */
@OptIn(ExperimentalTestApi::class)
class FormWidthTest {
    private fun widths(window: Int) = bounds(window).map { it.width }

    private fun bounds(window: Int): List<androidx.compose.ui.geometry.Rect> {
        var out = emptyList<androidx.compose.ui.geometry.Rect>()
        runComposeUiTest {
            setContent {
                TalonTheme {
                    Box(Modifier.width(window.dp)) {
                        FormColumn(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
                            OutlinedTextField("a", {}, label = { Text("To") }, modifier = Modifier.formWidth())
                            OutlinedTextField("b", {}, label = { Text("Subject") }, modifier = Modifier.formWidth())
                            OutlinedTextField("c", {}, label = { Text("Body") }, modifier = Modifier.formWidth(), minLines = 4)
                        }
                    }
                }
            }
            waitForIdle()
            out = onAllNodes(hasSetTextAction()).fetchSemanticsNodes().map { it.boundsInRoot }
        }
        return out
    }

    @Test
    fun `at 1280dp the fields are at most 640dp and equal`() {
        val w = widths(1280)
        assertEquals(3, w.size)
        assertTrue(w.all { it <= 640f + 0.5f }, "$w")
        assertEquals(1, w.map { Math.round(it) }.toSet().size, "$w")
    }

    @Test
    fun `on a wide window the fields sit in the middle`() {
        // 1000, not 1280: the test window is 1024 wide.
        for (b in bounds(1000)) assertEquals(500f, b.center.x, 1f)
    }

    @Test
    fun `at 390dp a field fills the window less its padding`() {
        val w = widths(390)
        assertTrue(w.all { Math.abs(it - (390f - 32f)) < 1.5f }, "$w")
    }
}
