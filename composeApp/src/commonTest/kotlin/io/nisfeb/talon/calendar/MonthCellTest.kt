package io.nisfeb.talon.calendar

import kotlin.test.Test
import kotlin.test.assertEquals

class MonthCellTest {
    private fun rows(n: Int) = List(n) { CalendarRow(id = "e$it", l = 0, r = 0) }

    @Test fun `95dp is dots and 96dp is names`() {
        assertEquals(CellStyle.Dots, cellStyle(95f))
        assertEquals(CellStyle.Dots, cellStyle(95.9f))
        assertEquals(CellStyle.Names, cellStyle(96f))
    }

    @Test fun `names show as many as there is room for and count the rest`() {
        val s = cellSummary(CellStyle.Names, rows(5), room = 2)
        assertEquals(listOf("e0", "e1"), s.shown.map { it.id })
        assertEquals(3, s.more)
        assertEquals(1, cellSummary(CellStyle.Names, rows(5), room = 0).shown.size)
        assertEquals(4, cellSummary(CellStyle.Names, rows(9), room = 7).shown.size)
        assertEquals(0, cellSummary(CellStyle.Names, rows(4), room = 4).more)
    }

    @Test fun `dots show every event up to six and count the rest`() {
        assertEquals(6, cellSummary(CellStyle.Dots, rows(6), room = 1).shown.size)
        assertEquals(0, cellSummary(CellStyle.Dots, rows(6), room = 1).more)
        val s = cellSummary(CellStyle.Dots, rows(8), room = 1)
        assertEquals(6, s.shown.size)
        assertEquals(2, s.more)
    }

    @Test fun `a done task keeps its row in the summary`() {
        val list = listOf(CalendarRow(id = "t", cat = "todo", done = true, l = 0, r = 0), CalendarRow(id = "e", l = 0, r = 0))
        assertEquals(listOf("t", "e"), cellSummary(CellStyle.Names, list, 4).shown.map { it.id })
    }

    @Test fun `no events gives no rows and no more`() {
        assertEquals(CellSummary(emptyList(), 0), cellSummary(CellStyle.Names, emptyList(), 3))
        assertEquals(CellSummary(emptyList(), 0), cellSummary(CellStyle.Dots, emptyList(), 3))
    }
}
