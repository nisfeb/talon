package io.nisfeb.talon.ui

import io.nisfeb.talon.data.ChannelGroupEntity
import io.nisfeb.talon.data.MessageEntity
import io.nisfeb.talon.ui.screens.HomeRow
import io.nisfeb.talon.ui.screens.groupChannelWhoms
import io.nisfeb.talon.ui.screens.newInLine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A group's card: its line of news, channel resolution, and swipe-read threshold. */
class GroupCardTest {
    private fun child(whom: String, unread: Int = 0, author: String? = null, sent: Long = 0, groupFlag: String = "~bus/garden") = HomeRow.GroupChild(
        whom = whom,
        m = author?.let { MessageEntity(whom, "$it/$sent", it, sent, "[]", "/chat") },
        unread = unread,
        groupFlag = groupFlag,
    )

    @Test
    fun `the news names only the channels with something unread, in the card's order, with how many`() {
        val children = listOf(child("plans", unread = 2), child("quiet"), child("general", unread = 5))
        assertEquals("New in plans 2 · general 5", newInLine(children) { it })
        assertNull(newInLine(listOf(child("quiet"), child("still")), { it }), "nothing new, no line")
    }

    @Test
    fun `groupChannelWhoms combines channelGroups and visible children for that group only`() {
        val channelGroups = listOf(
            ChannelGroupEntity(nest = "chat/~bus/general", groupFlag = "~bus/garden", title = "General"),
            ChannelGroupEntity(nest = "chat/~bus/hidden", groupFlag = "~bus/garden", title = "Hidden"),
            ChannelGroupEntity(nest = "chat/~nec/other", groupFlag = "~nec/other", title = "Other"),
        )
        val visible = listOf(
            child("chat/~bus/general", unread = 2),
            child("chat/~bus/extra", unread = 1),
        )
        assertEquals(
            listOf("chat/~bus/general", "chat/~bus/hidden", "chat/~bus/extra"),
            groupChannelWhoms("~bus/garden", channelGroups, visible),
        )
    }

    @Test
    fun `swipeReadCommits fires at or past leftward threshold only`() {
        assertTrue(swipeReadCommits(-64f, 64f))
        assertTrue(swipeReadCommits(-100f, 64f))
        assertFalse(swipeReadCommits(-63.9f, 64f))
        assertFalse(swipeReadCommits(0f, 64f))
        assertFalse(swipeReadCommits(80f, 64f))
        assertFalse(swipeReadCommits(-100f, 0f))
    }
}
