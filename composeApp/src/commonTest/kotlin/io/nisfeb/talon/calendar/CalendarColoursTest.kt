package io.nisfeb.talon.calendar

import kotlin.test.Test
import kotlin.test.assertEquals

class CalendarColoursTest {
    private fun cal(id: String, color: String = "") = CalendarInfo(id, color = color)

    @Test fun `three colourless calendars take slots 0, 1, 2 in the ship's order`() {
        assertEquals(mapOf("a" to 0, "b" to 1, "c" to 2), fallbackSlots(listOf(cal("a"), cal("b"), cal("c"))))
    }

    @Test fun `a fourth goes round to slot 0`() {
        val slots = fallbackSlots(listOf(cal("a"), cal("b"), cal("c"), cal("d")))
        assertEquals(3, slots["d"])
        assertEquals(slots["a"], slots["d"]!! % FALLBACK_ROLES)
    }

    @Test fun `a calendar with a colour has no slot and does not use one up`() {
        assertEquals(mapOf("a" to 0, "c" to 1), fallbackSlots(listOf(cal("a"), cal("b", "#112233"), cal("c"))))
    }

    @Test fun `"#12" and "red" count as colourless`() {
        assertEquals(mapOf("a" to 0, "b" to 1), fallbackSlots(listOf(cal("a", "#12"), cal("b", "red"))))
    }

    @Test fun `an empty list gives an empty map`() {
        assertEquals(emptyMap(), fallbackSlots(emptyList()))
    }
}
