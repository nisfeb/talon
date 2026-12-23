package io.nisfeb.talon.ui.screens

import kotlin.test.Test
import kotlin.test.assertEquals

class ChatListTopBarLayoutTest {
    private fun plan(maxWidth: Int, rightW: Int) =
        chatListTopBarLayout(maxWidth = maxWidth, rightW = rightW, edgeGapPx = 8, minInlineStripPx = 148)

    @Test
    fun `a wide bar's strip stops at the controls`() =
        assertEquals(ChatListTopBarLayout(stacked = false, stripWidth = 296, endPadPx = 0), plan(400, 104))

    @Test
    fun `the strip shares the row down to its least width, and not a pixel less`() {
        assertEquals(ChatListTopBarLayout(stacked = false, stripWidth = 148, endPadPx = 0), plan(252, 104))
        assertEquals(ChatListTopBarLayout(stacked = true, stripWidth = 251, endPadPx = 8), plan(251, 104))
    }

    @Test
    fun `a pane narrower than its controls stacks the strip at full width`() =
        assertEquals(ChatListTopBarLayout(stacked = true, stripWidth = 100, endPadPx = 8), plan(100, 160))

    @Test
    fun `with no controls the strip stays in the row however narrow, clear of the edge`() =
        assertEquals(ChatListTopBarLayout(stacked = false, stripWidth = 120, endPadPx = 8), plan(120, 0))
}
