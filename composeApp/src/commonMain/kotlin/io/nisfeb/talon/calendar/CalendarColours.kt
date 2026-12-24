package io.nisfeb.talon.calendar

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import io.nisfeb.talon.ui.screens.calendarHexColor

/** How many theme colours a colourless calendar can take before they go round again. */
internal const val FALLBACK_ROLES = 3

/**
 * Each colourless calendar's place in line, counted from 0 in the order
 * the ship lists them. A calendar whose colour is not "#rrggbb" is
 * colourless. One that has a colour has no slot and uses none up.
 */
fun fallbackSlots(calendars: List<CalendarInfo>): Map<String, Int> {
    val out = LinkedHashMap<String, Int>()
    calendars.forEach { if (calendarHexColor(it.color) == null) out[it.id] = out.size }
    return out
}

/**
 * The colour of an entry: its own, else its calendar's, else the theme's
 * primary, secondary or tertiary in turn for a calendar with none, else
 * primary. Nothing is written to the ship: the colour is only drawn.
 */
@Composable
fun rememberCalendarColours(calendars: List<CalendarInfo>): (calId: String?, own: String?) -> Color {
    val scheme = MaterialTheme.colorScheme
    return remember(calendars, scheme.primary, scheme.secondary, scheme.tertiary) {
        val slots = fallbackSlots(calendars)
        val own = calendars.associate { it.id to calendarHexColor(it.color) }
        val roles = listOf(scheme.primary, scheme.secondary, scheme.tertiary)
        ({ calId: String?, entry: String? ->
            calendarHexColor(entry) ?: own[calId] ?: slots[calId]?.let { roles[it % FALLBACK_ROLES] } ?: scheme.primary
        })
    }
}
