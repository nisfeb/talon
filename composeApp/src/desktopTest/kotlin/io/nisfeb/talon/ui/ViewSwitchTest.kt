package io.nisfeb.talon.ui

import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import io.nisfeb.talon.ui.theme.TalonTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class ViewSwitchTest {
    @Test
    fun `the chosen option is selected and the other is not`() = runComposeUiTest {
        setContent { TalonTheme(darkTheme = false) { ViewSwitch(listOf("Month", "Week"), selected = 0, onSelect = {}) } }
        onNodeWithText("Month").assertIsSelected()
        onNodeWithText("Week").assertIsNotSelected()
    }

    @Test
    fun `tapping the other reports its index, and tapping the chosen one reports nothing`() = runComposeUiTest {
        val got = mutableListOf<Int>()
        setContent {
            var at by androidx.compose.runtime.remember { mutableStateOf(0) }
            TalonTheme(darkTheme = false) { ViewSwitch(listOf("Month", "Week"), selected = at, onSelect = { got += it; at = it }) }
        }
        onNodeWithText("Month").performClick()
        assertTrue(got.isEmpty())
        onNodeWithText("Week").performClick()
        assertEquals(listOf(1), got)
    }

    @Test
    fun `each option is at least 48dp high`() = runComposeUiTest {
        setContent { TalonTheme(darkTheme = false) { ViewSwitch(listOf("Month", "Week"), selected = 1, onSelect = {}) } }
        for (label in listOf("Month", "Week")) {
            val b = onNodeWithText(label).getUnclippedBoundsInRoot()
            assertTrue(b.bottom - b.top >= 48.dp, label)
        }
    }
}
