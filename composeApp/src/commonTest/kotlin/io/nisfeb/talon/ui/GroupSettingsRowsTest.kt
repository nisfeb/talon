package io.nisfeb.talon.ui

import io.nisfeb.talon.ui.screens.bannedSummary
import io.nisfeb.talon.ui.screens.channelsSummary
import io.nisfeb.talon.ui.screens.membersSummary
import io.nisfeb.talon.ui.screens.requestsSummary
import kotlin.test.Test
import kotlin.test.assertEquals

class GroupSettingsRowsTest {
    @Test
    fun `channels name the first two and count the rest`() {
        assertEquals("None", channelsSummary(emptyList()))
        assertEquals("General", channelsSummary(listOf("General")))
        assertEquals("General, Seed swap", channelsSummary(listOf("General", "Seed swap")))
        assertEquals("General, Seed swap and 1 more", channelsSummary(listOf("General", "Seed swap", "Tools")))
        assertEquals("General, Seed swap and 3 more", channelsSummary(listOf("General", "Seed swap", "a", "b", "c")))
    }

    @Test
    fun `members say one person or many, and who is invited`() {
        assertEquals("1 person", membersSummary(1, 0))
        assertEquals("24 people, 2 invited", membersSummary(24, 2))
        assertEquals("1 person, 1 invited", membersSummary(1, 1))
    }

    @Test
    fun `requests name a lone ship and count several`() {
        assertEquals("None", requestsSummary(emptyList()))
        assertEquals("~x wants to join", requestsSummary(listOf("~x")))
        assertEquals("3 want to join", requestsSummary(listOf("~a", "~b", "~c")))
    }

    @Test
    fun `banned is singular for one`() {
        assertEquals("None", bannedSummary(0))
        assertEquals("1 person", bannedSummary(1))
        assertEquals("2 people", bannedSummary(2))
    }
}
