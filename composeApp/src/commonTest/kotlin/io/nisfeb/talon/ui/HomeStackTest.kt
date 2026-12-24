package io.nisfeb.talon.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class HomeStackTest {

    @Test
    fun `a width under 600dp stacks, 600dp and over does not`() {
        assertTrue(homeStacks(599f))
        assertTrue(!homeStacks(600f))
        assertTrue(!homeStacks(1280f))
    }

    @Test
    fun `stacking is reading order, one column, no gaps and no overlaps`() {
        val stacked = stackedOrder(HomeLayout.DEFAULT.widgets)
        assertEquals(
            listOf(
                HomeWidgetKind.CALENDAR, HomeWidgetKind.NEEDS, HomeWidgetKind.MESSAGES,
                HomeWidgetKind.MAIL, HomeWidgetKind.CLOCK, HomeWidgetKind.ASSISTANT,
            ),
            stacked.map { it.kind },
        )
        assertTrue(stacked.all { it.col == 0 && it.span == HOME_COLUMNS })
        var row = 0
        for (w in stacked) {
            assertEquals(row, w.row, "${w.kind} starts where the one before ended")
            row += w.rows
        }
        for (i in stacked.indices) for (j in i + 1 until stacked.size) {
            assertTrue(!overlaps(stacked[i], stacked[j]), "${stacked[i].kind} sits on ${stacked[j].kind}")
        }
    }

    @Test
    fun `stacking does not change what is stored`() {
        val stored = HomeLayout.DEFAULT.widgets
        val before = stored.toList()
        val out = stackedOrder(stored)
        assertEquals(before, stored)
        assertTrue(out.none { it.kind == HomeWidgetKind.STATUS }, "a widget switched off is not drawn")
        assertEquals(stored.first { it.kind == HomeWidgetKind.MAIL }.rows, out.first { it.kind == HomeWidgetKind.MAIL }.rows, "heights are kept")
    }

    @Test
    fun `an arrangement with overlaps stacks without them`() {
        val clash = listOf(
            HomeWidget(HomeWidgetKind.MAIL, col = 2, row = 3, span = 6, rows = 4),
            HomeWidget(HomeWidgetKind.CLOCK, col = 2, row = 3, span = 6, rows = 5),
        )
        val out = stackedOrder(clash)
        assertEquals(listOf(HomeWidgetKind.CLOCK, HomeWidgetKind.MAIL), out.map { it.kind }, "kind order breaks the tie")
        assertEquals(listOf(0, 5), out.map { it.row })
    }

    @Test
    fun `the widgets' order across columns is row then column`() {
        val side = listOf(
            HomeWidget(HomeWidgetKind.MAIL, col = 6, row = 0, rows = 4),
            HomeWidget(HomeWidgetKind.MESSAGES, col = 0, row = 0, rows = 3),
        )
        assertEquals(listOf(HomeWidgetKind.MESSAGES, HomeWidgetKind.MAIL), stackedOrder(side).map { it.kind })
    }
}
