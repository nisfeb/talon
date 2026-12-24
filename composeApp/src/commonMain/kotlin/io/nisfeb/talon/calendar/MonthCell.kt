package io.nisfeb.talon.calendar

/** How a day's events are drawn in the month grid. */
enum class CellStyle { Names, Dots }

/** The narrowest cell that has room to say what an event is. */
internal const val NAMES_MIN_DP = 96f

/** Most dots one cell draws before it counts the rest. */
internal const val MAX_DOTS = 6

/** Most names one cell draws, however tall it is. */
internal const val MAX_NAMES = 4

/** Names from 96dp up, a dot for each event below it. */
fun cellStyle(cellWidthDp: Float): CellStyle = if (cellWidthDp >= NAMES_MIN_DP) CellStyle.Names else CellStyle.Dots

/** What a cell draws, and how many more it cannot. */
data class CellSummary(val shown: List<CalendarRow>, val more: Int)

/**
 * The rows a cell draws. Names take [room] of them (the cell's height
 * decides, at least 1 and at most 4). Dots take up to six. The rest are
 * counted in `more`. A done task keeps its row: it is drawn faint.
 */
fun cellSummary(style: CellStyle, rows: List<CalendarRow>, room: Int): CellSummary {
    val limit = if (style == CellStyle.Names) room.coerceIn(1, MAX_NAMES) else MAX_DOTS
    val shown = rows.take(limit)
    return CellSummary(shown, rows.size - shown.size)
}
