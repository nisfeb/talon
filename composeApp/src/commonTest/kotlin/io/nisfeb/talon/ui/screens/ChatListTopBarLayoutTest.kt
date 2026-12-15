package io.nisfeb.talon.ui.screens

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ChatListTopBarLayoutTest {

    @Test
    fun `wide bar stays inline with disjoint intervals for leading, strip, and trailing`() {
        val plan = chatListTopBarLayout(
            maxWidth = 400,
            leftW = 56,
            rightW = 104,
            edgeGapPx = 8,
            minInlineStripPx = 148,
        )
        assertFalse(plan.stacked)
        assertEquals(56, plan.stripX)
        assertEquals(240, plan.stripWidth)
        assertEquals(0, plan.startPadPx)
        assertEquals(0, plan.endPadPx)
        assertTrue(plan.stripX + plan.stripWidth <= 400 - 104)
    }

    @Test
    fun `inline bar applies edge gap only on edges without chrome`() {
        val noLeading = chatListTopBarLayout(
            maxWidth = 300,
            leftW = 0,
            rightW = 104,
            edgeGapPx = 8,
            minInlineStripPx = 148,
        )
        assertFalse(noLeading.stacked)
        assertEquals(0, noLeading.stripX)
        assertEquals(196, noLeading.stripWidth)
        assertEquals(8, noLeading.startPadPx)
        assertEquals(0, noLeading.endPadPx)

        val noTrailing = chatListTopBarLayout(
            maxWidth = 300,
            leftW = 56,
            rightW = 0,
            edgeGapPx = 8,
            minInlineStripPx = 148,
        )
        assertFalse(noTrailing.stacked)
        assertEquals(56, noTrailing.stripX)
        assertEquals(244, noTrailing.stripWidth)
        assertEquals(0, noTrailing.startPadPx)
        assertEquals(8, noTrailing.endPadPx)
    }

    @Test
    fun `narrow pane below inline minimum stacks strip full width below chrome`() {
        // 240dp split pane with Search + More (104dp) leaves 136dp < 148dp.
        val plan = chatListTopBarLayout(
            maxWidth = 240,
            leftW = 0,
            rightW = 104,
            edgeGapPx = 8,
            minInlineStripPx = 148,
        )
        assertTrue(plan.stacked)
        assertEquals(0, plan.stripX)
        assertEquals(240, plan.stripWidth)
        assertEquals(8, plan.startPadPx)
        assertEquals(8, plan.endPadPx)
    }

    @Test
    fun `ultra-narrow pane where chrome exceeds width stacks safely without negative strip width`() {
        val plan = chatListTopBarLayout(
            maxWidth = 200,
            leftW = 56,
            rightW = 160,
            edgeGapPx = 8,
            minInlineStripPx = 148,
        )
        assertTrue(plan.stacked)
        assertEquals(0, plan.stripX)
        assertEquals(200, plan.stripWidth)
        assertEquals(8, plan.startPadPx)
        assertEquals(8, plan.endPadPx)
    }

    @Test
    fun `bar with no leading or trailing chrome stays inline even when narrower than inline minimum`() {
        val plan = chatListTopBarLayout(
            maxWidth = 120,
            leftW = 0,
            rightW = 0,
            edgeGapPx = 8,
            minInlineStripPx = 148,
        )
        assertFalse(plan.stacked)
        assertEquals(0, plan.stripX)
        assertEquals(120, plan.stripWidth)
        assertEquals(8, plan.startPadPx)
        assertEquals(8, plan.endPadPx)
    }
}
