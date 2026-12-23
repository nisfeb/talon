package io.nisfeb.talon.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class EmptyPaneLineTest {
    @Test
    fun `every tab gives a line, and the three list tabs give three different ones`() {
        for (tab in RailTab.entries) assertTrue(emptyPaneLine(tab).isNotBlank(), "$tab")
        val lists = listOf(RailTab.Statuses, RailTab.Bookmarks, RailTab.Activity).map(::emptyPaneLine)
        assertEquals(3, lists.toSet().size)
        assertTrue(lists.none { "Select a chat" in it })
        assertEquals(listOf(false, false, false), lists.map { it.startsWith("Select") })
    }

    @Test
    fun `Chats keeps its old words, and Bookmarks says it opens in its chat`() {
        assertEquals("Select a chat to begin", emptyPaneLine(RailTab.Chats))
        assertTrue("its chat" in emptyPaneLine(RailTab.Bookmarks))
        assertTrue("chat" !in emptyPaneLine(RailTab.Statuses) && "chat" !in emptyPaneLine(RailTab.Activity))
    }

    // Home, Mail, Calendar and Tasks take the whole area, so never reach the pane:
    // they give the chat line as a safe default.
    @Test
    fun `tabs that never reach the pane give the chat line`() {
        for (tab in listOf(RailTab.Home, RailTab.Mail, RailTab.Calendar, RailTab.Tasks)) {
            assertEquals("Select a chat to begin", emptyPaneLine(tab))
        }
    }
}
