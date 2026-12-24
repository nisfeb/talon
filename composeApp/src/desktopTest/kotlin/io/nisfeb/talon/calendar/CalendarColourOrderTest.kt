package io.nisfeb.talon.calendar

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.runComposeUiTest
import io.nisfeb.talon.ui.theme.TalonTheme
import kotlin.test.Test
import kotlin.test.assertEquals

/** An entry's own colour wins over its calendar's, and that over the theme's. */
@OptIn(ExperimentalTestApi::class)
class CalendarColourOrderTest {
    @Test
    fun `an entry's colour, then its calendar's, then the theme's`() = runComposeUiTest {
        var primary = Color.Unspecified
        var colour: (String?, String?) -> Color = { _, _ -> Color.Unspecified }
        setContent {
            TalonTheme {
                primary = MaterialTheme.colorScheme.primary
                colour = rememberCalendarColours(listOf(CalendarInfo("work", color = "#112233"), CalendarInfo("plain")))
            }
        }
        waitForIdle()
        assertEquals(Color(0xFF445566), colour("work", "#445566"))
        assertEquals(Color(0xFF445566), colour("plain", "#445566"))
        assertEquals(Color(0xFF112233), colour("work", ""), "a blank entry colour is none")
        assertEquals(primary, colour("plain", null))
        assertEquals(primary, colour("gone", null), "a calendar the ship no longer lists")
    }
}
