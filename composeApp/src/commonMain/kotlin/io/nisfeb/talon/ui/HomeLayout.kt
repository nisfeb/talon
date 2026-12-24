package io.nisfeb.talon.ui

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.math.roundToInt

/**
 * What sits on the home page, in what order, at what size.
 *
 * One flat record per widget rather than a type per kind. The
 * kind-specific fields (a calendar's range, a status panel's pinned
 * people) are carried by everything and ignored by most, which is the
 * cheaper trade at five kinds: a sealed hierarchy here would buy
 * nothing but a serialiser to write.
 */
@Serializable
enum class HomeWidgetKind {
    /** The clock and weather dial. */
    CLOCK,
    /**
     * What is new, across everything.
     *
     * Spelt NEEDS because that is how it was first stored and the
     * name goes into the saved layout verbatim. Renaming the constant
     * would make every page written so far fail to parse, and the
     * whole arrangement would fall back to the default.
     */
    NEEDS,
    MESSAGES,
    MAIL,
    CALENDAR,
    STATUS,
    /** Tap to tell the assistant something, aloud where the
     *  platform can listen. */
    ASSISTANT,
}

/** How far ahead the calendar looks. */
@Serializable
enum class CalendarRange(val label: String) {
    /** Just the next thing, whenever it is. */
    NEXT_ONLY("Next only"),
    NEXT_3_HOURS("Next 3 hours"),
    NEXT_6_HOURS("Next 6 hours"),
    REST_OF_DAY("Rest of today"),
    NEXT_DAY("Next 24 hours"),
}

/** The counts a list widget can be set to. */
val HOME_COUNTS = listOf(3, 5, 8, 10)

/**
 * Columns the grid offers at its widest.
 *
 * Twelve because two was the size of the step, not the size of the
 * grid: a widget could be half the page or all of it and nothing in
 * between. Twelve divides by two, three, four and six, so the useful
 * fractions all land on whole columns.
 */
const val HOME_COLUMNS = 12

/**
 * How wide a widget may be, in columns.
 *
 * Never narrower than a quarter of the page. A two-column widget is
 * arithmetically possible and is a sliver nothing reads in.
 */
val HOME_SPAN_RANGE = 3..HOME_COLUMNS

/**
 * How tall a widget may be, in row units of [HOME_ROW_UNIT_DP].
 *
 * Eighteen of them rather than twelve of a taller unit: the unit is
 * the size of the step, and the clock spends a fixed amount of its
 * height on chrome before the dial gets any, so a coarse unit left
 * only a handful of heights that changed anything at all.
 */
val HOME_ROW_RANGE = 3..18

/** A widget drawn as a square: the grid gives it the shorter of its
 *  width and height on both sides, so it keeps its shape on every window. */
val HomeWidgetKind.square: Boolean get() = this == HomeWidgetKind.ASSISTANT

/** A widget whose length is the rows it was asked for ([HomeWidget.count]). */
val HomeWidgetKind.listed: Boolean
    get() = this == HomeWidgetKind.NEEDS || this == HomeWidgetKind.MESSAGES || this == HomeWidgetKind.MAIL || this == HomeWidgetKind.STATUS

/**
 * The columns a square widget of [rows] row units needs at this column
 * pitch: enough to hold it and no more, so it does not keep a wide
 * empty strip beside itself. At least one.
 */
fun squareSpan(rows: Int, rowUnitPx: Float, colPitchPx: Float): Int =
    if (colPitchPx <= 0f) 1 else kotlin.math.ceil(rows * rowUnitPx / colPitchPx).toInt().coerceIn(1, HOME_COLUMNS)

/** How tall one row unit is. Here rather than in the drawing because
 *  migrations have to know what a stored row count was worth. */
const val HOME_ROW_UNIT_DP = 40

/**
 * What the layout's numbers currently mean.
 *
 * Bumped whenever a stored span or row would read as the wrong size;
 * `migrate` rescales each older version. Read unscaled, a layout from
 * before the grid came back as a row of slivers.
 */
const val HOME_LAYOUT_VERSION = 5

/** How much finer version 2 is than version 1, per axis. */
private const val V2_COLUMN_SCALE = 6
private const val V2_ROW_SCALE = 3

/** Version 3 keeps version 2's columns and halves its row unit from
 *  56dp to 40dp, so a stored height is worth 56/40 of what it was. */
private const val V3_ROW_SCALE = 56.0 / HOME_ROW_UNIT_DP

@Serializable
data class HomeWidget(
    val kind: HomeWidgetKind,
    val visible: Boolean = true,
    /** How many rows a list widget shows. Ignored by the clock. */
    val count: Int = 5,
    /**
     * Where its top left corner sits, in columns from the left.
     *
     * A coordinate rather than a place in a queue. Packed from an
     * ordered list, a widget's row was worked out rather than chosen,
     * so there was no way to say "the calendar goes on the second row"
     * — and the arrangement somebody saw while dragging was not the
     * one they got when they stopped.
     */
    val col: Int = 0,
    /** And in row units from the top. */
    val row: Int = 0,
    /** Grid columns it takes, within [HOME_SPAN_RANGE]. */
    val span: Int = HOME_COLUMNS / 2,
    /** Grid rows it takes, within [HOME_ROW_RANGE]. */
    val rows: Int = 4,
    val calendarRange: CalendarRange = CalendarRange.REST_OF_DAY,
    /** Ships whose status is kept at the top of the status widget,
     *  in the order they were pinned. */
    val pinned: List<String> = emptyList(),
) {
    /** Clamped into what the grid can actually draw, whatever a stored
     *  line or an older version happened to say. */
    fun sane(): HomeWidget {
        // A square widget needs only the columns its height covers.
        val w = span.coerceIn(if (kind.square) 1 else HOME_SPAN_RANGE.first, HOME_SPAN_RANGE.last)
        return copy(
            count = count.coerceIn(HOME_COUNTS.first(), HOME_COUNTS.last()),
            span = w,
            rows = rows.coerceIn(HOME_ROW_RANGE.first, HOME_ROW_RANGE.last),
            // Never hanging off the right-hand edge, whatever a stored
            // line or a half-finished drag happened to say.
            col = col.coerceIn(0, HOME_COLUMNS - w),
            row = row.coerceAtLeast(0),
            pinned = pinned.distinct().take(HOME_PINNED_MAX),
        )
    }

    /** One past its right-hand column. */
    val right: Int get() = col + span

    /** One past its bottom row. */
    val bottom: Int get() = row + rows
}

/** Whether two widgets are trying to occupy the same squares. */
fun overlaps(a: HomeWidget, b: HomeWidget): Boolean =
    a.col < b.right && b.col < a.right && a.row < b.bottom && b.row < a.bottom

/** Narrower than this, in dp, the page is one column. */
const val HOME_STACK_BELOW_DP = 600

/** Whether a page [widthDp] wide stacks its widgets one under another. */
fun homeStacks(widthDp: Float): Boolean = widthDp < HOME_STACK_BELOW_DP

/**
 * The shown widgets as a phone draws them: in reading order (row, then
 * column, then kind), each full width, each starting where the one
 * before ended. Copies. What is stored is never touched, so a phone
 * cannot flatten the arrangement a desktop made. A square widget keeps
 * its square size at the left: the grid draws it as the shorter side.
 */
fun stackedOrder(widgets: List<HomeWidget>): List<HomeWidget> {
    var row = 0
    return widgets.filter { it.visible }
        .sortedWith(compareBy({ it.row }, { it.col }, { it.kind }))
        .map { w -> w.copy(col = 0, span = HOME_COLUMNS, row = row).also { row += w.rows } }
}

/** More pinned people than this and the widget is just a contact list. */
const val HOME_PINNED_MAX = 8

@Serializable
data class HomeLayout(
    val widgets: List<HomeWidget> = emptyList(),
    /** Defaults to 1 because a layout written before versioning has no
     *  such key, and that is exactly what it is. */
    val version: Int = 1,
) {

    /** In the order they should be drawn, skipping what is switched off. */
    val shown: List<HomeWidget> get() = widgets.filter { it.visible }

    operator fun get(kind: HomeWidgetKind): HomeWidget =
        widgets.firstOrNull { it.kind == kind } ?: HomeWidget(kind)

    fun with(updated: HomeWidget): HomeLayout =
        copy(widgets = widgets.map { if (it.kind == updated.kind) updated.sane() else it })

    /**
     * [kind] put down with its top left corner at [col], [row].
     *
     * Nothing else moves. A widget that is not being dragged stays
     * where it was put, even when the one in hand lands on top of it:
     * shoving it downwards to make room sent it off the bottom of the
     * page as often as not, and it had never been asked to move.
     * Making space is the arranger's business, and they can see what
     * they are doing.
     */
    fun placed(kind: HomeWidgetKind, col: Int, row: Int): HomeLayout {
        val moving = widgets.firstOrNull { it.kind == kind } ?: return this
        val put = moving.copy(col = col, row = row).sane()
        return copy(widgets = widgets.map { if (it.kind == kind) put else it })
    }

    /**
     * Every kind present exactly once, clamped, with anything the
     * stored copy never heard of appended switched off.
     *
     * A layout missing a widget is how a new kind reaches somebody who
     * saved a layout before it existed: it arrives hidden rather than
     * rearranging a page they had already set up.
     */
    fun complete(): HomeLayout {
        val seen = mutableSetOf<HomeWidgetKind>()
        val kept = widgets.filter { seen.add(it.kind) }.map { it.sane() }
        // The assistant's tile is the exception: its point is being one
        // tap away, so it arrives switched on, a small square at the
        // right under everything the page already shows.
        val bottom = kept.filter { it.visible }.maxOfOrNull { it.row + it.rows } ?: 0
        val missing = HomeWidgetKind.entries
            .filterNot { it in seen }
            .map {
                if (it == HomeWidgetKind.ASSISTANT) HomeWidget(kind = it, col = HOME_COLUMNS - 3, row = bottom, span = 3, rows = 3)
                else HomeWidget(kind = it, visible = false)
            }
        // Not untangled. An arrangement is whatever somebody made of
        // it, overlaps included: they put it there, they can see it,
        // and nothing here knows better than they do.
        return HomeLayout(kept + missing, version = HOME_LAYOUT_VERSION)
    }

    companion object {
        /**
         * What somebody sees before they have touched any of it: Today
         * at the top left, what needs them and the two panels that
         * carry live traffic stacked at its right, then the dial as a
         * small card. Reading order, row then column, is the order a
         * phone stacks them in. Status starts off, as it is the one
         * people either want badly or not at all.
         *
         * Only a blank or unreadable store reads this. A stored layout
         * never does, and nothing writes this back to the store, so an
         * arrangement somebody already has is not moved by a change here.
         */
        val DEFAULT = HomeLayout(
            listOf(
                HomeWidget(HomeWidgetKind.CALENDAR, col = 0, row = 0, span = 6, rows = 14),
                HomeWidget(HomeWidgetKind.NEEDS, count = 5, col = 6, row = 0, span = 6, rows = 7),
                HomeWidget(HomeWidgetKind.MESSAGES, count = 5, col = 6, row = 7, span = 6, rows = 6),
                HomeWidget(HomeWidgetKind.MAIL, count = 5, col = 6, row = 13, span = 6, rows = 5),
                HomeWidget(HomeWidgetKind.CLOCK, col = 0, row = 14, span = 6, rows = 4),
                HomeWidget(HomeWidgetKind.ASSISTANT, col = 0, row = 18, span = 3, rows = 3),
                HomeWidget(
                    HomeWidgetKind.STATUS, visible = false, count = 5,
                    col = 6, row = 18, span = 6, rows = 4,
                ),
            ),
            version = HOME_LAYOUT_VERSION,
        )
    }
}

/**
 * Where a sideways drag of [dragPx] leaves a widget that started at
 * [startSpan], given a column [unitPx] wide.
 *
 * Snapped to whole columns, and rounded, so the handle flips at the
 * half-way mark rather than once a column has been fully entered.
 */
fun resizedSpan(startSpan: Int, dragPx: Float, unitPx: Float, columns: Int): Int {
    val widest = columns.coerceAtLeast(1)
    val narrowest = HOME_SPAN_RANGE.first.coerceAtMost(widest)
    if (unitPx <= 0f) return startSpan.coerceIn(narrowest, widest)
    val steps = (dragPx / unitPx).roundToInt()
    return (startSpan + steps).coerceIn(narrowest, widest)
}

/** The same, downwards, in row units. */
fun resizedRows(startRows: Int, dragPx: Float, unitPx: Float): Int {
    if (unitPx <= 0f) return startRows.coerceIn(HOME_ROW_RANGE.first, HOME_ROW_RANGE.last)
    val steps = (dragPx / unitPx).roundToInt()
    return (startRows + steps).coerceIn(HOME_ROW_RANGE.first, HOME_ROW_RANGE.last)
}

/**
 * One column's pitch, the distance a drag must cover to move a widget
 * one column: a column's width plus the gap after it. Any unit, as long
 * as all three arguments share it.
 */
fun columnPitch(pageWidth: Float, padding: Float, gap: Float, columns: Int = HOME_COLUMNS): Float =
    (pageWidth - padding * 2 - gap * (columns - 1)) / columns + gap

/**
 * Which column and row a widget's top left corner lands in, given how
 * far it has been dragged from where it started.
 *
 * Rounded, so it settles on the nearest square rather than the one it
 * has fully entered — the same reason the resize handles round.
 */
fun droppedAt(
    startCol: Int,
    startRow: Int,
    dragXPx: Float,
    dragYPx: Float,
    colPitchPx: Float,
    rowPitchPx: Float,
): Pair<Int, Int> {
    val c = if (colPitchPx <= 0f) startCol else startCol + (dragXPx / colPitchPx).roundToInt()
    val r = if (rowPitchPx <= 0f) startRow else startRow + (dragYPx / rowPitchPx).roundToInt()
    return c to r.coerceAtLeast(0)
}

/**
 * The layout as one stored string.
 *
 * JSON rather than the comma-separated line the place uses, because
 * this has a list inside a list and a codec for that written by hand
 * is a bug waiting to happen. Unknown keys are ignored and every field
 * has a default, so a layout saved by a newer build still opens in an
 * older one rather than resetting somebody's page.
 */
object HomeLayoutCodec {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun encode(layout: HomeLayout): String =
        json.encodeToString(layout.copy(version = HOME_LAYOUT_VERSION))

    /**
     * Old numbers read as the sizes they were meant to be.
     *
     * A version 1 span of 1 meant half the page and a row meant 168dp.
     * Read against the finer grid without scaling, somebody who had
     * arranged their page would open it to find every widget shrunk to
     * a sliver — which is a worse first impression than the feature
     * never having existed.
     */
    private fun migrate(layout: HomeLayout): HomeLayout {
        if (layout.version >= HOME_LAYOUT_VERSION) return layout
        var m = layout
        // Step by step rather than one combined factor, so each change
        // to the grid can be read against the one before it.
        if (m.version < 2) {
            m = m.copy(
                widgets = m.widgets.map {
                    it.copy(span = it.span * V2_COLUMN_SCALE, rows = it.rows * V2_ROW_SCALE)
                },
                version = 2,
            )
        }
        if (m.version < 3) {
            m = m.copy(
                widgets = m.widgets.map {
                    it.copy(rows = (it.rows * V3_ROW_SCALE).roundToInt())
                },
                version = 3,
            )
        }
        if (m.version < 4) m = m.copy(widgets = coordinatesFor(m.widgets), version = 4)
        if (m.version < 5) m = m.copy(widgets = withNeeds(m.widgets), version = 5)
        return m.copy(version = HOME_LAYOUT_VERSION)
    }

    /**
     * The things-waiting-on-you widget, on a page arranged before it
     * existed.
     *
     * Switched on rather than off, unlike anything else arriving late:
     * it replaces the daily digest, which was never on the home page
     * at all, so leaving it hidden would mean nobody who already had a
     * page ever saw the thing that took its place. Put below
     * everything else, where it disturbs no arrangement.
     */
    private fun withNeeds(widgets: List<HomeWidget>): List<HomeWidget> {
        if (widgets.any { it.kind == HomeWidgetKind.NEEDS }) return widgets
        val below = widgets.filter { it.visible }.maxOfOrNull { it.bottom } ?: 0
        return widgets + HomeWidget(
            kind = HomeWidgetKind.NEEDS,
            count = 5,
            col = 0,
            row = below,
            span = HOME_COLUMNS,
            rows = 6,
        )
    }

    /**
     * Coordinates for a layout that only had an order.
     *
     * Versions up to three packed an ordered list into rows greedily,
     * so this reads that packing once and writes down where each widget
     * actually ended up. The page somebody had opens looking the same;
     * the difference is that from now on they can move things off it.
     */
    private fun coordinatesFor(widgets: List<HomeWidget>): List<HomeWidget> {
        var col = 0
        var row = 0
        var tallest = 0
        return widgets.map { w ->
            if (!w.visible) return@map w
            val span = w.span.coerceIn(1, HOME_COLUMNS)
            if (col + span > HOME_COLUMNS) {
                col = 0
                row += tallest
                tallest = 0
            }
            val placed = w.copy(col = col, row = row)
            col += span
            if (w.rows > tallest) tallest = w.rows
            placed
        }
    }

    /** Anything unreadable falls back to the default rather than to an
     *  empty page, which would look like the feature had been removed. */
    fun decode(stored: String): HomeLayout {
        if (stored.isBlank()) return HomeLayout.DEFAULT
        val parsed = runCatching { json.decodeFromString<HomeLayout>(stored) }.getOrNull()
            ?: return HomeLayout.DEFAULT
        if (parsed.widgets.isEmpty()) return HomeLayout.DEFAULT
        return migrate(parsed).complete()
    }
}
