package io.nisfeb.talon.ui

import io.nisfeb.talon.data.MessageEntity
import io.nisfeb.talon.ui.screens.HomeRow
import io.nisfeb.talon.ui.screens.cardTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The time a group's card shows at the right of its name. */
class GroupCardLineTest {
    private fun child(whom: String, sent: Long?) = HomeRow.GroupChild(
        whom = whom,
        m = sent?.let { MessageEntity(whom, "~bus/$it", "~bus", it, "[]", "/chat") },
        unread = 0,
        groupFlag = "~bus/garden",
    )

    @Test
    fun `cardTime is the newest message of any channel, and null with none`() {
        assertEquals(3_000L, cardTime(listOf(child("a", 1_000), child("b", 3_000), child("c", null), child("d", 2_000))))
        assertNull(cardTime(listOf(child("a", null), child("b", null))))
        assertNull(cardTime(emptyList()))
    }
}
