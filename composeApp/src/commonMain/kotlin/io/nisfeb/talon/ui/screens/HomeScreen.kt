package io.nisfeb.talon.ui.screens

import io.nisfeb.talon.ui.ChatBackdrop
import io.nisfeb.talon.ui.chatLabel
import io.nisfeb.talon.ui.onChatPicture
import io.nisfeb.talon.ui.theme.accentInk
import okio.Path.Companion.toPath
import androidx.compose.runtime.CompositionLocalProvider
import kotlinx.datetime.number
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.nisfeb.talon.ui.onSecondaryClick
import io.nisfeb.talon.ui.combinedClickableWithSecondary
import io.nisfeb.talon.data.latestPerConversation
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MailOutline
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import io.nisfeb.talon.ui.Button
import io.nisfeb.talon.ui.OutlinedButton
import io.nisfeb.talon.ui.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.zIndex
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.nisfeb.talon.data.AppDatabase
import io.nisfeb.talon.mail.MailAvailability
import io.nisfeb.talon.mail.MailRepo
import androidx.compose.material.icons.filled.Edit
import kotlinx.coroutines.launch
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.foundation.shape.CircleShape
import io.nisfeb.talon.calendar.CalendarAvailability
import io.nisfeb.talon.calendar.CalendarRepo
import io.nisfeb.talon.calendar.CalendarRow
import io.nisfeb.talon.calendar.CalendarTask
import io.nisfeb.talon.calendar.agenda
import io.nisfeb.talon.calendar.agendaDay
import io.nisfeb.talon.calendar.agendaHeading
import io.nisfeb.talon.calendar.bounds
import io.nisfeb.talon.calendar.tasksInRange
import io.nisfeb.talon.calendar.dueDate
import io.nisfeb.talon.calendar.overdue
import io.nisfeb.talon.calendar.dueIsDate
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.nisfeb.talon.ui.CalendarRange
import io.nisfeb.talon.ui.HOME_COUNTS
import io.nisfeb.talon.ui.HOME_COLUMNS
import io.nisfeb.talon.ui.HomeLayout
import io.nisfeb.talon.ui.HomePlace
import io.nisfeb.talon.ui.HomeWidget
import io.nisfeb.talon.ui.HomeWidgetKind
import io.nisfeb.talon.ui.columnPitch
import io.nisfeb.talon.ui.homeStacks
import io.nisfeb.talon.ui.listed
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import io.nisfeb.talon.ui.HOME_ROW_RANGE
import io.nisfeb.talon.ui.NotificationDot
import io.nisfeb.talon.ui.NotificationBadge
import io.nisfeb.talon.ui.Avatar
import io.nisfeb.talon.ui.stackedOrder
import io.nisfeb.talon.ui.droppedAt
import io.nisfeb.talon.ui.keepEdgeGesture
import io.nisfeb.talon.ui.resizedRows
import io.nisfeb.talon.ui.square
import io.nisfeb.talon.ui.squareSpan
import io.nisfeb.talon.ui.resizedSpan
import io.nisfeb.talon.ui.SkyClock
import io.nisfeb.talon.ui.Solar
import kotlinx.coroutines.delay
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.plus
import kotlinx.datetime.atTime
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.format.MonthNames
import kotlinx.datetime.offsetAt
import kotlinx.datetime.toLocalDateTime
import io.nisfeb.talon.ui.ContactMap
import io.nisfeb.talon.ui.shortRelativeTime
import io.nisfeb.talon.urbit.StoryCache
import io.nisfeb.talon.util.nowMs
import io.nisfeb.talon.ui.icons.TalonIcons

/**
 * The home page.
 *
 * Widgets, each a door rather than a destination: the chats that moved
 * most recently, the newest mail, the time and weather, today's
 * calendar, who is up to what. None tries to be the surface it points
 * at — a handful of rows and a way through is the whole job.
 *
 * Which of them appear, and how many rows each carries, is set in
 * Settings under Home. Where they sit and how big they are is set
 * here: a long press on any of them starts arranging, after which
 * they can be dragged about and pulled by their corners.
 *
 * The calendar is still a placeholder. It is drawn as what it is, so
 * the page reads as a page rather than as most of one, and so the seam
 * it drops into is obvious.
 */
@Composable
fun HomeScreen(
    db: AppDatabase,
    mail: MailRepo?,
    /** The ship's calendar, or null where the host wires none. */
    calendar: CalendarRepo? = null,
    /** Opens the calendar's own page, where events are made. */
    onOpenCalendar: (() -> Unit)? = null,
    /** Installs the calendar desk on the ship, where it is missing. */
    onInstallCalendar: (suspend () -> Result<Unit>)? = null,
    /** Opens the assistant; true asks it to start listening. Null
     *  where the assistant is off, and the widget says how to turn it on. */
    onOpenAssistant: ((listen: Boolean) -> Unit)? = null,
    /** Starts a spoken check-in with Archie on the dictation card. Null where there is no such card. */
    onTalk: (() -> Unit)? = null,
    /** Whether a host-scoped hands-free voice loop is currently active (switches Talk tooltip to "Stop voice"). */
    talkActive: Boolean = false,
    /** Opens the evening review; null where orrery is too old for it (before 130) or off. */
    onEveningReview: (() -> Unit)? = null,
    contacts: ContactMap,
    ourShip: String,
    /** Whether `%groups` has synced this session; excludes orphaned channels from Recent/New. */
    groupsKnown: Boolean = false,
    /** Where the dial thinks you are, or null before anyone has said. */
    place: HomePlace? = null,
    /**
     * Today's weather, or null before anything has fetched it.
     *
     * Passed in rather than fetched here. This screen is torn down
     * every time somebody looks at their messages, so state kept
     * inside it comes back empty: the dial would redraw with no
     * weather, then pop when the answer arrived. It lives above the
     * navigation instead, and comes back ready.
     */
    weather: SkyClock.Sky? = null,
    /** Ask the device where it is. Null where it cannot say, which is
     *  desktop and a refused permission alike. */
    onUseDeviceLocation: (suspend () -> Result<HomePlace>)? = null,
    /** Turn a typed place into coordinates, or null for coordinates only. */
    placeLookup: io.nisfeb.talon.ui.PlaceLookup? = null,
    onPlacePicked: (HomePlace) -> Unit = {},
    /** How the dial reads out. Set in Settings, under Home. */
    fahrenheit: Boolean = true,
    twentyFourHour: Boolean = false,
    /** Which widgets, in what order, at what size. */
    layout: HomeLayout = HomeLayout.DEFAULT,
    /** Called when the page is rearranged from the page itself. */
    onLayoutChanged: (HomeLayout) -> Unit = {},
    /** Statuses, for the status widget. */
    statuses: List<io.nisfeb.talon.data.ContactEntity> = emptyList(),
    onOpenContact: (ship: String) -> Unit = {},
    onOpenStatuses: () -> Unit = {},
    /** Group flags awaiting an answer, for the things-waiting-on-you
     *  widget. Empty where the host has not wired invitations. */
    invites: List<String> = emptyList(),
    onOpenInvites: () -> Unit = {},
    /** The analyst's open actions, for the New widget. */
    actions: List<io.nisfeb.talon.ui.NewAction> = emptyList(),
    onOpenAction: (String) -> Unit = {},
    /** Approve (true) or reject a suggestion in place. Null shows no buttons, as in a host without Orrery. */
    onAnswerAction: ((id: String, approve: Boolean) -> Unit)? = null,
    /** Why Orrery's last answer did not take, from the same repo the Actions page reads. */
    answerProblem: String? = null,
    onOpenConversation: (whom: String) -> Unit,
    onOpenChats: () -> Unit,
    onOpenMailThread: (threadId: String) -> Unit,
    onOpenMail: () -> Unit,
    /** The owner's background picture, a path; "" is none. See [io.nisfeb.talon.ui.UiSettings.chatBackgroundImage]. */
    backgroundImage: String = "",
    modifier: Modifier = Modifier,
) {
    val latest by remember(db) { db.latestPerConversation() }
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val unreads by remember(db) { db.unreads().stream() }
        .collectAsState(initial = emptyList())

    val recent = remember(latest, contacts, groupsKnown) {
        latest.filterNot { isOrphanedChannel(it.whom, contacts, groupsKnown) }
            .take(HOME_COUNTS.last())
    }
    val unreadBy = remember(unreads, contacts, groupsKnown) {
        unreads.filterNot { isOrphanedChannel(it.whom, contacts, groupsKnown) }
            .associateBy { it.whom }
    }

    var editing by remember { mutableStateOf(false) }

    // The greeting changes four times a day, so a minute is plenty.
    // On the place's own clock, like the dial: a page set to somewhere
    // else should not wish you good morning at their midnight.
    var greetingTick by remember { mutableStateOf(nowMs()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(60_000)
            greetingTick = nowMs()
        }
    }
    // A derived value rather than a keyed remember: the minute-floor
    // is the intent, and only a change in it redraws the greeting.
    val greetingMinute by derivedStateOf {
        val zone = zoneFor(place?.timeZoneId ?: weather?.zoneId)
        val local = Instant.fromEpochMilliseconds(greetingTick).toLocalDateTime(zone)
        local.hour * 60 + local.minute
    }
    var drag by remember { mutableStateOf<Drag?>(null) }

    // Gesture modifiers keep whatever lambda they were made with. Keyed
    // on the layout they would restart on every change and drop the
    // drag; captured plainly they would go on reading a stale layout.
    val put by rememberUpdatedState<(HomeWidgetKind, Int, Int) -> Unit> { kind, col, row ->
        onLayoutChanged(layout.placed(kind, col, row))
    }
    val resizeTo by rememberUpdatedState<(HomeWidget) -> Unit> { w ->
        onLayoutChanged(layout.with(w))
    }

    // The owner's picture, edge to edge behind the page, and what is drawn
    // on it made to read there, as over a chat's bubbles (sneagan,
    // 2026-11-06). Home has no bubbles, so it shows in rows as well.
    val picture = remember(backgroundImage) { backgroundImage.takeIf { it.isNotEmpty() }?.toPath() }
    val look = io.nisfeb.talon.ui.LocalChatLook.current.copy(image = picture)
    Box(modifier.fillMaxSize()) {
    ChatBackdrop(look)
    CompositionLocalProvider(io.nisfeb.talon.ui.LocalChatLook provides look) {
    // Every screen pads for the safe area itself, and this one did not:
    // on a phone with a notch it ran up under the clock. A parent that
    // has already padded consumes the inset, so this adds nothing there.
    BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
        // Under a phone's width the page is one column, in reading order.
        // Drawn that way only: `real`, below, is the stored widget, so
        // arranging from here never writes the stacked coordinates.
        val stacked = homeStacks(maxWidth.value)
        val placedWidgets = remember(layout, stacked) {
            if (stacked) stackedOrder(layout.widgets)
            else layout.shown.sortedWith(compareBy({ it.row }, { it.col }))
        }
        // A drag cut off by the page narrowing has no overlay left to end it.
        LaunchedEffect(stacked) { if (stacked) drag = null }
        val guideBand = MaterialTheme.colorScheme.primary.copy(alpha = 0.030f)
        val guideLine = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.20f)
        // Worked out from the width the page already has rather than
        // reported back out of the layout pass. Set from inside measure
        // it was still zero when a drag read it, and a column pitch of
        // zero is a widget that cannot be moved sideways at all.
        val density = LocalDensity.current
        val rowPitch = with(density) { HOME_ROW_UNIT.toPx() }
        val colPitch = with(density) { columnPitch(maxWidth.toPx(), PAGE_PADDING.toPx(), GRID_GAP.toPx()) }
        // Held rather than captured, for the same reason as everything
        // else a gesture reads: pointerInput keeps whatever it was
        // given when the node was made.
        val pitch = rememberUpdatedState(colPitch to rowPitch)

        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(PAGE_PADDING),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(Modifier.chatLabel(), verticalAlignment = Alignment.CenterVertically) {
                io.nisfeb.talon.ui.NavIcon(onBack = onOpenChats)
                Text(
                    greeting(ourShip, contacts, greetingMinute),
                    style = MaterialTheme.typography.headlineSmall
                        .copy(fontWeight = FontWeight.SemiBold),
                    modifier = Modifier.weight(1f),
                )
                if (onTalk != null && !editing) {
                    val talkLabel = if (talkActive) "Stop voice" else "Talk to ${io.nisfeb.talon.ui.icons.ASSISTANT_NAME}"
                    io.nisfeb.talon.ui.IconButton(onClick = onTalk, tip = talkLabel) {
                        Icon(
                            io.nisfeb.talon.ui.icons.ArchieMark,
                            contentDescription = talkLabel,
                            tint = if (talkActive) MaterialTheme.colorScheme.error else MaterialTheme.accentInk,
                            modifier = Modifier.size(32.dp),
                        )
                    }
                }
                // No Arrange button. A long press on any widget starts
                // it, which is the gesture people already try on a page
                // of tiles.
                if (editing) {
                    TextButton(onClick = { editing = false }) { Text("Done") }
                }
            }

            if (onEveningReview != null && calendar != null && !editing) EveningReviewEntry(calendar, onEveningReview)

            if (layout.shown.isEmpty()) {
                Text(
                    "Nothing on the home page. Settings, under Home, has the list.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.chatLabel(),
                )
            }

            HomeGrid(
                widgets = placedWidgets,
                gap = GRID_GAP,
                stacked = stacked,
                modifier = Modifier
                    .fillMaxWidth()
                    // One lattice over the whole page now, because every
                    // widget sits on the same grid rather than in a row
                    // of its own working out.
                    .then(
                        if (!editing || stacked) Modifier else Modifier.drawWithContent {
                            drawContent()
                            val gap = GRID_GAP.toPx()
                            val colWidth = (size.width - gap * (HOME_COLUMNS - 1)) / HOME_COLUMNS
                            for (i in 0 until HOME_COLUMNS) {
                                drawRect(
                                    color = guideBand,
                                    topLeft = Offset(i * (colWidth + gap), 0f),
                                    size = Size(colWidth, size.height),
                                )
                            }
                            var y = rowPitch
                            while (y < size.height) {
                                drawLine(
                                    color = guideLine,
                                    start = Offset(0f, y),
                                    end = Offset(size.width, y),
                                    strokeWidth = 1f,
                                )
                                y += rowPitch
                            }
                        }
                    ),
            ) { widget ->
                // The widget as it is drawn, and the widget as it is
                // stored. On a narrow window they differ ([stackedOrder]): everything is
                // laid out full width in reading order, and editing has
                // to write to what is stored or a phone would flatten
                // the arrangement made on a desktop.
                val real by rememberUpdatedState(layout[widget.kind])
                val held = drag?.kind == widget.kind
                // Overlapping is allowed, so it has to be visible.
                // Nothing gets moved out of the way any more, and two
                // widgets silently stacked would read as one missing.
                val clashes = editing && !held && placedWidgets.any {
                    it.kind != widget.kind && io.nisfeb.talon.ui.overlaps(it, widget)
                }
                Box(
                    Modifier
                        // Stacked, a widget is as tall as what it holds, so the
                        // page reads as a column of cards, not a column of gaps.
                        .then(if (stacked) Modifier else Modifier.fillMaxSize())
                        .zIndex(if (held) 1f else 0f)
                        .graphicsLayer {
                            drag?.takeIf { it.kind == widget.kind }?.let {
                                translationX = it.by.x
                                translationY = it.by.y
                                scaleX = 1.02f
                                scaleY = 1.02f
                            }
                        }
                        .then(
                            if (editing) Modifier else Modifier.pointerInput(Unit) {
                                detectTapGestures(onLongPress = { editing = true })
                            }.onSecondaryClick { editing = true }
                        )
                        .then(
                            if (!editing) Modifier else Modifier.border(
                                width = 1.dp,
                                color = when {
                                    held -> MaterialTheme.colorScheme.primary
                                    clashes -> MaterialTheme.colorScheme.error
                                    else -> MaterialTheme.colorScheme.outlineVariant
                                },
                                shape = RoundedCornerShape(10.dp),
                            )
                        ),
                ) {
                    WidgetBody(
                        widget = widget,
                        recent = recent,
                        unreadBy = unreadBy,
                        contacts = contacts,
                        ourShip = ourShip,
                        mail = mail,
                        calendar = calendar,
                        onOpenCalendar = onOpenCalendar,
                        onInstallCalendar = onInstallCalendar,
                        onOpenAssistant = onOpenAssistant,
                        statuses = statuses,
                        place = place,
                        weather = weather,
                        fahrenheit = fahrenheit,
                        twentyFourHour = twentyFourHour,
                        onUseDeviceLocation = onUseDeviceLocation,
                        placeLookup = placeLookup,
                        onPlacePicked = onPlacePicked,
                        onOpenConversation = onOpenConversation,
                        onOpenChats = onOpenChats,
                        onOpenMailThread = onOpenMailThread,
                        onOpenMail = onOpenMail,
                        onOpenContact = onOpenContact,
                        onOpenStatuses = onOpenStatuses,
                        invites = invites,
                        onOpenInvites = onOpenInvites,
                        actions = actions,
                        onOpenAction = onOpenAction,
                        onAnswerAction = onAnswerAction,
                        answerProblem = answerProblem,
                        onLongPress = { editing = true },
                    )

                    if (editing) {
                      if (!stacked) {
                        // The move surface sits over the whole widget
                        // and the grips sit over that. Overlapping
                        // siblings hit-test topmost first, so a grip
                        // takes the pointer outright rather than racing
                        // the move gesture for it.
                        Box(
                            Modifier
                                .matchParentSize()
                                // Keyed on the widget alone. Keyed on
                                // the layout it would be torn down and
                                // rebuilt on every step of the drag
                                // that changed it, which is to say on
                                // every step that worked.
                                .pointerInput(widget.kind) {
                                    detectDragGestures(
                                        onDragStart = { drag = Drag(widget.kind, real.col, real.row) },
                                        onDragEnd = { drag = null },
                                        onDragCancel = { drag = null },
                                    ) { change, delta ->
                                        change.consume()
                                        val d = drag?.let { it.copy(by = it.by + delta) }
                                            ?: return@detectDragGestures
                                        drag = d
                                        val (c, r) = droppedAt(
                                            startCol = d.col,
                                            startRow = d.row,
                                            dragXPx = d.by.x,
                                            dragYPx = d.by.y,
                                            colPitchPx = pitch.value.first,
                                            rowPitchPx = pitch.value.second,
                                        )
                                        if (c != real.col || r != real.row) {
                                            put(widget.kind, c, r)
                                            // It has just been moved to
                                            // where the pointer is, so
                                            // the offset and the origin
                                            // both start again there.
                                            drag = Drag(widget.kind, c, r)
                                        }
                                    }
                                },
                        )
                      }
                        if (!held) {
                            ResizeHandles(
                                widget = real,
                                grips = !stacked,
                                cellWidthPx = colPitch,
                                onResize = resizeTo,
                                onRemove = { resizeTo(real.copy(visible = false)) },
                            )
                        }
                    }
                }
            }
        }
    }
    } // the look's provider
    } // the picture's box
}

/**
 * The widgets, each at its own coordinates.
 *
 * A plain layout rather than rows of weights, so the page can be told
 * where to put a widget and it stays put.
 */
@Composable
private fun HomeGrid(
    widgets: List<HomeWidget>,
    gap: androidx.compose.ui.unit.Dp,
    stacked: Boolean = false,
    modifier: Modifier = Modifier,
    cell: @Composable (HomeWidget) -> Unit,
) {
    androidx.compose.ui.layout.Layout(
        modifier = modifier,
        content = { widgets.forEach { w -> key(w.kind) { cell(w) } } },
    ) { measurables, constraints ->
        val gapPx = gap.roundToPx()
        val unitPx = HOME_ROW_UNIT.roundToPx()
        val width = constraints.maxWidth
        val colWidth = (width - gapPx * (HOME_COLUMNS - 1)).toFloat() / HOME_COLUMNS

        val placeables = measurables.mapIndexed { i, m ->
            val w = widgets[i]
            val cellW = (w.span * colWidth + (w.span - 1) * gapPx).toInt().coerceAtLeast(0)
            // A gap's worth is left below each widget, so the
            // spacing comes out of the grid rather than being
            // added on top of it and pushing every row out of
            // step with the guides.
            val cellH = (w.rows * unitPx - gapPx).coerceAtLeast(0)
            // A square widget is as wide as it is tall, whatever its
            // columns come to on this window.
            val side = minOf(cellW, cellH)
            if (stacked && !w.kind.square) {
                // A list is as long as the rows it was asked for, which a
                // height chosen on a desktop knows nothing of. The tallest
                // widget there is still caps it, and it scrolls past that.
                val cap = if (w.kind.listed) HOME_ROW_RANGE.last * unitPx else cellH
                m.measure(androidx.compose.ui.unit.Constraints(cellW, cellW, 0, cap))
            } else m.measure(
                androidx.compose.ui.unit.Constraints.fixed(
                    width = if (w.kind.square) side else cellW,
                    height = if (w.kind.square) side else cellH,
                ),
            )
        }
        if (stacked) {
            // One column, each card under the one before at its own height.
            // The widget's rows only cap it; they are not space to leave empty.
            val total = placeables.sumOf { it.height + gapPx }
            return@Layout layout(width, (total - gapPx).coerceAtLeast(0)) {
                var y = 0
                placeables.forEach { p -> p.place(0, y); y += p.height + gapPx }
            }
        }
        val height = widgets.maxOfOrNull { it.bottom * unitPx } ?: 0
        layout(width, height.coerceAtLeast(0)) {
            placeables.forEachIndexed { i, p ->
                val w = widgets[i]
                p.place((w.col * (colWidth + gapPx)).toInt(), w.row * unitPx)
            }
        }
    }
}


/**
 * One grid row's worth of height.
 *
 * Small, because it is the size of the step rather than the size of a
 * widget: at 168dp the only heights on offer were 168, 336 and 504,
 * and nothing anybody wanted sat on one of them.
 */
private val HOME_ROW_UNIT = io.nisfeb.talon.ui.HOME_ROW_UNIT_DP.dp

/** The space between two widgets. Named because the grid guides have
 *  to subtract exactly the same gaps the layout adds. */
private val GRID_GAP = 14.dp

/** And the page's own margin, for the same reason: the drag has to
 *  work out a column's width from the space the grid actually gets. */
private val PAGE_PADDING = 16.dp

/** The most the clock panel spends on padding and its location line,
 *  above and below the dial itself. */
private val DIAL_CHROME = 34.dp

/** And the most of a short widget it may take. A flat allowance ate
 *  nearly the whole of the smallest cell, which is what left the
 *  smallest dial a dot and made the next one look twice its size. */
private const val DIAL_CHROME_SHARE = 0.22f

/** The height of the "no location" hint, two lines of the small label. More lines come out of the dial too, see its weight. */
private val NO_PLACE_HINT = 32.dp

/**
 * How big the dial may be in a clock widget [rows] units tall.
 *
 * The dial is square, so its width is what sets the widget's height.
 * Left to fill whatever width it had, it ignored the height entirely
 * and the clock drew the same at two row units as at six.
 *
 * No floor and no ceiling. Both were fictions: the dial is also bound
 * by the width the window gives it, which slides continuously as the
 * window is dragged, so it was already being drawn at sizes arranging
 * refused to offer. The readout inside thins out to suit whatever size
 * it ends up at, which is what a floor was standing in for.
 */
internal fun dialSizeFor(rows: Int): androidx.compose.ui.unit.Dp {
    // The grid leaves a gap's worth below each cell, and the panel pads
    // six dip top and bottom; both come out of the cell before the dial
    // does, or the dial and the line under it clip at small row counts.
    val cell = HOME_ROW_UNIT * rows - GRID_GAP - 12.dp
    // Proportional while the cell is short, fixed once there is room.
    // Taken flat it was most of the smallest cell, so the dial began
    // near nothing and one row unit of drag nearly doubled it: a step
    // of ninety per cent where the cell itself grew by thirty.
    val chrome = minOf(DIAL_CHROME, cell * DIAL_CHROME_SHARE)
    return (cell - chrome).coerceAtLeast(0.dp)
}

/** How big a handle has to be to be hit with a thumb. */
private val HANDLE = 26.dp

/**
 * The grips on a widget's edges while the page is being arranged.
 *
 * A right edge for width, a bottom edge for height, a corner for both,
 * and a cross to take the thing off the page. Dragging the widget
 * itself moves it; these only resize, which is why they sit on the
 * edges where nothing else wants the pointer.
 *
 * Each snaps to whole grid units. The grid is two columns by three
 * rows, so a handle that followed the finger continuously would only
 * ever be settling back onto one of a handful of positions.
 */
@Composable
private fun BoxScope.ResizeHandles(
    widget: HomeWidget,
    /** False on a stacked page, where a size or a place has no meaning: only remove is offered. */
    grips: Boolean,
    cellWidthPx: Float,
    onResize: (HomeWidget) -> Unit,
    onRemove: () -> Unit,
) {
    val rowUnitPx = with(LocalDensity.current) { HOME_ROW_UNIT.toPx() }
    val grip = MaterialTheme.colorScheme.primary
    // Every pixel of drag reports a size; most of them the size it
    // already is, which is not worth a layout write.
    fun resize(w: HomeWidget) { if (w != widget) onResize(w) }

    // The size the widget was when this drag began.
    //
    // Load-bearing. The running total is measured from where the
    // pointer went down, so it has to be added to the size the widget
    // had at that moment. Adding it to the *current* size instead
    // compounds: cross the first snap point and the widget grows a
    // column, which becomes the new base, so the same total then reads
    // as another column, and another. A mouse moved one column wide
    // sent the widget clear across the grid.
    var startSpan by remember { mutableStateOf(widget.span) }
    var startRows by remember { mutableStateOf(widget.rows) }
    var startCell by remember { mutableStateOf(cellWidthPx) }
    fun freeze() {
        startSpan = widget.span
        startRows = widget.rows
        // Frozen too, because it is derived from the widget's own width
        // and would otherwise shift under the drag that is changing it.
        startCell = cellWidthPx
    }

    // A square widget has no width of its own: its height sets both, and
    // it holds just the columns that height covers.
    val square = widget.kind.square
    fun squared(rows: Int) = widget.copy(rows = rows, span = squareSpan(rows, rowUnitPx, startCell))
    if (grips) {
    if (!square) {
        Grip(
            Modifier.align(Alignment.CenterEnd),
            grip,
            label = "Width of ${title(widget.kind)}",
            cursor = io.nisfeb.talon.ui.ResizeLeftRightIcon,
            onStart = ::freeze,
        ) { total ->
            resize(widget.copy(span = resizedSpan(startSpan, total.x, startCell, HOME_COLUMNS)))
        }
    }
    Grip(
        Modifier.align(Alignment.BottomCenter),
        grip,
        label = "Height of ${title(widget.kind)}",
        cursor = io.nisfeb.talon.ui.ResizeUpDownIcon,
        onStart = ::freeze,
    ) { total ->
        val rows = resizedRows(startRows, total.y, rowUnitPx)
        resize(if (square) squared(rows) else widget.copy(rows = rows))
    }
    Grip(
        Modifier.align(Alignment.BottomEnd),
        grip,
        corner = true,
        label = "Size of ${title(widget.kind)}",
        cursor = io.nisfeb.talon.ui.ResizeCornerIcon,
        onStart = ::freeze,
    ) { total ->
        if (square) {
            // Whichever way the corner went further sets the side.
            val by = if (kotlin.math.abs(total.x) > kotlin.math.abs(total.y)) total.x else total.y
            resize(squared(resizedRows(startRows, by, rowUnitPx)))
        } else {
            resize(
                widget.copy(
                    span = resizedSpan(startSpan, total.x, startCell, HOME_COLUMNS),
                    rows = resizedRows(startRows, total.y, rowUnitPx),
                ),
            )
        }
    }

    }

    // The corner on a Box of its own: on desktop the tip wraps the button
    // in a box of its own too, which took the align and left it top left.
    Box(Modifier.align(Alignment.TopEnd)) {
        io.nisfeb.talon.ui.IconButton(tip = "Take ${title(widget.kind)} off the home page", onClick = onRemove,
            modifier = Modifier.size(HANDLE),
        ) {
            Icon(
                Icons.Filled.Close,
                contentDescription = "Take ${title(widget.kind)} off the home page",
                modifier = Modifier.size(16.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * A widget on the move: which, where it was when the pointer went
 * down, and how far the pointer has gone since. The offset is measured
 * from where it started, so the two travel together.
 */
private data class Drag(
    val kind: HomeWidgetKind,
    val col: Int,
    val row: Int,
    val by: Offset = Offset.Zero,
)

/**
 * One grip.
 *
 * The drag is reported as a running total from where the pointer went
 * down, and [onStart] is where the caller notes the size to add it to.
 * Both halves matter: a per-frame delta would ratchet the widget
 * across the grid on a few pixels of jitter, and a running total added
 * to a size that is itself changing compounds every snap.
 *
 * [onDrag] is held through rememberUpdatedState because pointerInput
 * keeps whatever lambda it was given when the node was made.
 */
@Composable
private fun Grip(
    modifier: Modifier,
    color: androidx.compose.ui.graphics.Color,
    label: String,
    cursor: androidx.compose.ui.input.pointer.PointerIcon,
    corner: Boolean = false,
    onStart: () -> Unit = {},
    onDrag: (Offset) -> Unit,
) {
    val current by rememberUpdatedState(onDrag)
    val began by rememberUpdatedState(onStart)
    Box(
        modifier
            .size(HANDLE)
            // A grip on a widget flush against the side of a phone
            // sits in the strip the system keeps for its back swipe,
            // which makes it a grip that leaves the app instead of
            // being dragged.
            .keepEdgeGesture()
            .pointerHoverIcon(cursor)
            .semantics { contentDescription = label }
            .pointerInput(Unit) {
                var total = Offset.Zero
                detectDragGestures(
                    onDragStart = { total = Offset.Zero; began() },
                    onDragEnd = { total = Offset.Zero },
                    onDragCancel = { total = Offset.Zero },
                ) { change, delta ->
                    change.consume()
                    total += delta
                    current(total)
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(if (corner) 14.dp else 10.dp)
                .background(color, RoundedCornerShape(3.dp)),
        )
    }
}

/** What each widget is called, wherever one needs naming. */
fun title(kind: HomeWidgetKind): String = when (kind) {
    HomeWidgetKind.CLOCK -> "Clock and weather"
    HomeWidgetKind.NEEDS -> "Needs you"
    HomeWidgetKind.MESSAGES -> "Chat"
    HomeWidgetKind.MAIL -> "Mail"
    HomeWidgetKind.CALENDAR -> "Today"
    HomeWidgetKind.STATUS -> "Statuses"
    HomeWidgetKind.ASSISTANT -> "Assistant"
}

@Composable
private fun WidgetBody(
    widget: HomeWidget,
    recent: List<io.nisfeb.talon.data.MessageEntity>,
    unreadBy: Map<String, io.nisfeb.talon.data.UnreadEntity>,
    contacts: ContactMap,
    ourShip: String,
    mail: MailRepo?,
    calendar: CalendarRepo?,
    onOpenCalendar: (() -> Unit)?,
    onInstallCalendar: (suspend () -> Result<Unit>)?,
    onOpenAssistant: ((Boolean) -> Unit)?,
    statuses: List<io.nisfeb.talon.data.ContactEntity>,
    place: HomePlace?,
    weather: SkyClock.Sky?,
    fahrenheit: Boolean,
    twentyFourHour: Boolean,
    onUseDeviceLocation: (suspend () -> Result<HomePlace>)?,
    placeLookup: io.nisfeb.talon.ui.PlaceLookup?,
    onPlacePicked: (HomePlace) -> Unit,
    onOpenConversation: (String) -> Unit,
    onOpenChats: () -> Unit,
    onOpenMailThread: (String) -> Unit,
    onOpenMail: () -> Unit,
    onOpenContact: (String) -> Unit,
    onOpenStatuses: () -> Unit,
    invites: List<String>,
    onOpenInvites: () -> Unit,
    actions: List<io.nisfeb.talon.ui.NewAction>,
    onOpenAction: (String) -> Unit,
    onAnswerAction: ((String, Boolean) -> Unit)?,
    answerProblem: String?,
    onLongPress: () -> Unit,
) {
    when (widget.kind) {
        HomeWidgetKind.NEEDS -> NewPanel(
            recent, unreadBy, mail, invites, actions, contacts, ourShip, widget,
            onOpenConversation, onOpenMailThread, onOpenInvites, onOpenAction,
            onAnswerAction, answerProblem, onLongPress,
        )
        HomeWidgetKind.CLOCK -> ClockWeatherPanel(
            dialSizeFor(widget.rows),
            place, weather, onUseDeviceLocation, placeLookup, onPlacePicked,
            fahrenheit, twentyFourHour,
        )
        HomeWidgetKind.MESSAGES -> ChatsPanel(
            recent.take(widget.count), unreadBy, contacts, ourShip,
            onOpenConversation, onOpenChats, onLongPress,
        )
        HomeWidgetKind.MAIL -> MailPanel(
            mail, contacts, ourShip, widget.count, onOpenMailThread, onOpenMail, onLongPress,
        )
        HomeWidgetKind.CALENDAR -> CalendarPanel(
            calendar, widget.calendarRange, twentyFourHour, onOpenCalendar, onInstallCalendar, onLongPress,
        )
        HomeWidgetKind.ASSISTANT -> AssistantPanel(onOpenAssistant, onLongPress)
        HomeWidgetKind.STATUS -> StatusPanel(
            statuses, contacts, ourShip, widget, onOpenContact, onOpenStatuses, onLongPress,
        )
    }
}

private fun greeting(ourShip: String, contacts: ContactMap, minuteOfDay: Int): String {
    val who = contacts.displayName(ourShip).takeIf { it.isNotBlank() && ourShip.isNotBlank() }
    val hello = timeOfDayGreeting(minuteOfDay)
    return if (who == null) hello else "$hello, $who"
}

/**
 * Morning, afternoon, evening or night, by the clock the dial runs on.
 *
 * The boundaries are where people put them rather than where a quarter
 * of the day falls: morning starts when somebody might be up and ends
 * at noon, evening starts at five, and the small hours get their own
 * because "good evening" at three in the morning reads as a machine
 * that has not looked at the time.
 */
internal fun timeOfDayGreeting(minuteOfDay: Int): String {
    val hour = minuteOfDay.mod(1440) / 60
    return when (hour) {
        in 5..11 -> "Good morning"
        in 12..16 -> "Good afternoon"
        in 17..21 -> "Good evening"
        else -> "Good night"
    }
}

// ---- panels ------------------------------------------------------------

@Composable
private fun Panel(
    title: String,
    icon: ImageVector,
    action: Pair<String, () -> Unit>? = null,
    /** Let the rows run past the widget's height and be scrolled to.
     *  The grid measures every widget at a fixed height, so the body is
     *  bounded and its scroll nests inside the page's own. */
    scrollable: Boolean = false,
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit,
) {
    Surface(
        // See-through on the page; solid on a picture, so its rows read.
        color = onChatPicture(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.30f)),
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(vertical = 10.dp)) {
            Row(
                // As tall as a link button's touch target, so a card without one is no shorter.
                Modifier.fillMaxWidth().padding(start = 14.dp, end = 6.dp, bottom = 4.dp).heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    icon,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    title,
                    style = MaterialTheme.typography.labelLarge
                        .copy(fontWeight = FontWeight.SemiBold),
                    modifier = Modifier.weight(1f),
                )
                if (action != null) {
                    TextButton(onClick = action.second) {
                        Text(action.first, style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
            HorizontalDivider(
                Modifier.padding(horizontal = 14.dp),
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
            )
            val body = if (!scrollable) {
                Modifier.padding(top = 2.dp)
            } else {
                // fill = false so a short list still sits at the top
                // rather than being stretched down the whole widget.
                Modifier.weight(1f, fill = false).padding(top = 2.dp).verticalScroll(rememberScrollState())
            }
            Column(body) { content() }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun QuickRow(
    title: String,
    line: String,
    at: Long,
    strong: Boolean,
    onClick: () -> Unit,
    onLongPress: () -> Unit,
    lineMaxLines: Int = 1,
    avatar: (@Composable () -> Unit)? = null,
    badge: @Composable () -> Unit = {},
) {
    Row(
        Modifier
            .fillMaxWidth()
            // Combined rather than a long-press detector over the top:
            // a plain clickable fires its click on release no matter
            // how long it was held, so a long press on a row would
            // arrange the page and then walk off it.
            .combinedClickableWithSecondary(onClick = onClick, onLongClick = onLongPress)
            .padding(horizontal = 14.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // The name beside it says who: the initials are not read out too.
        if (avatar != null) Box(Modifier.clearAndSetSemantics { testTag = "homeAvatar" }) { avatar() }
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    title,
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontWeight = if (strong) FontWeight.SemiBold else FontWeight.Normal,
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (at > 0) {
                    Text(
                        shortRelativeTime(at, nowMs()),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (line.isNotBlank()) {
                Text(
                    line,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = lineMaxLines,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        badge()
    }
}

@Composable
private fun Empty(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
    )
}

@Composable
private fun ChatsPanel(
    recent: List<io.nisfeb.talon.data.MessageEntity>,
    unreadBy: Map<String, io.nisfeb.talon.data.UnreadEntity>,
    contacts: ContactMap,
    ourShip: String,
    onOpen: (String) -> Unit,
    onAll: () -> Unit,
    onLongPress: () -> Unit,
) {
    val blocked = io.nisfeb.talon.ui.currentBlockedShips()
    Panel(title(HomeWidgetKind.MESSAGES), TalonIcons.Chat, "All chats" to onAll, scrollable = true) {
        if (recent.isEmpty()) {
            Empty("Nothing yet.")
        } else {
            recent.forEach { m ->
                val unread = unreadBy[m.whom]?.count ?: 0
                QuickRow(
                    title = contacts.conversationLabel(m.whom),
                    line = preview(m, contacts, ourShip, blocked),
                    at = m.sentMs,
                    strong = unread > 0,
                    onClick = { onOpen(m.whom) },
                    onLongPress = onLongPress,
                    avatar = {
                        Avatar(
                            label = contacts.avatarLabel(m.whom),
                            url = contacts.conversationAvatar(m.whom),
                            colorHex = contacts.conversationColor(m.whom),
                            size = 32.dp,
                        )
                    },
                    badge = { NotificationBadge(unread) },
                )
            }
        }
    }
}

private fun preview(
    m: io.nisfeb.talon.data.MessageEntity,
    contacts: ContactMap,
    ourShip: String,
    blocked: Set<String> = emptySet(),
): String {
    if (io.nisfeb.talon.ui.isBlockedAuthor(m.author, blocked)) return io.nisfeb.talon.ui.BLOCKED_PREVIEW
    val body = StoryCache.previewFor(m)
    val who = if (m.author == ourShip) "You" else contacts.displayName(m.author)
    return if (body.isBlank()) who else "$who: $body"
}

@Composable
private fun MailPanel(
    mail: MailRepo?,
    contacts: ContactMap,
    ourShip: String,
    count: Int,
    onOpen: (String) -> Unit,
    onAll: () -> Unit,
    onLongPress: () -> Unit,
) {
    // Null where the host wires no mailbox at all; PRESENT is the ship
    // actually having the app. Anything else and the panel says so
    // rather than sitting empty as though there were no mail.
    val availability = mail?.availability?.collectAsState()?.value
    val page = mail?.page?.collectAsState()?.value
    Panel("Mail", Icons.Filled.MailOutline, ("Inbox" to onAll).takeIf { mail != null }, scrollable = true) {
        when {
            mail == null || availability == MailAvailability.NO_GRUBBERY ||
                availability == MailAvailability.NOT_FETCHED ->
                Empty("This node has no mail app yet.")

            availability == MailAvailability.SIGNED_OUT -> Empty("Signed out of your Groundwire node.")

            page == null -> Empty("Looking…")

            page.threads.isEmpty() -> Empty("No mail.")

            else -> page.threads.take(count).forEach { row ->
                QuickRow(
                    title = mailPeople(row, ourShip) { contacts.displayName(it) },
                    line = row.subject.ifBlank { "(no subject)" },
                    at = row.last,
                    strong = row.unread,
                    onClick = { onOpen(row.id) },
                    onLongPress = onLongPress,
                    avatar = {
                        Avatar(
                            label = contacts.conversationLabel(row.from),
                            url = contacts.conversationAvatar(row.from),
                            colorHex = contacts.conversationColor(row.from),
                            size = 32.dp,
                        )
                    },
                    // The listing says a thread is unread, not how much of it is.
                    badge = { if (row.unread) NotificationDot() },
                )
            }
        }
    }
}

/**
 * The time and the day's shape, which is the page's centrepiece.
 *
 * Ticks every ten seconds rather than every second: the dial shows
 * minutes, and waking the composition sixty times a minute to redraw
 * the same picture is how a page somebody leaves open all day becomes
 * a page that costs them battery all day.
 */
@Composable
private fun ClockWeatherPanel(
    maxDial: androidx.compose.ui.unit.Dp,
    place: HomePlace?,
    weather: SkyClock.Sky?,
    onUseDeviceLocation: (suspend () -> Result<HomePlace>)?,
    placeLookup: io.nisfeb.talon.ui.PlaceLookup?,
    onPlacePicked: (HomePlace) -> Unit,
    fahrenheit: Boolean,
    twentyFourHour: Boolean,
) {
    var picking by remember { mutableStateOf(false) }
    var nowMsState by remember { mutableStateOf(nowMs()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(10_000)
            nowMsState = nowMs()
        }
    }

    val sky = remember(nowMsState / 60_000, place, weather) {
        skyFor(nowMsState, place, weather)
    }
    // Without a place the card says why under the location line, two
    // lines of it on a phone. The dial gives up that much of its height
    // so the hint is read whole rather than cut off by the card.
    val maxDial = if (place == null) (maxDial - NO_PLACE_HINT).coerceAtLeast(0.dp) else maxDial
    Surface(
        color = onChatPicture(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.30f)),
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        BoxWithConstraints(Modifier.padding(vertical = 6.dp)) {
        // The dial is square and the cell is not. Width-bound in a
        // narrow cell, it thins its readout to what fits inside, while
        // the cell's height goes spare below it: so whatever the dial
        // could not hold is written under it, a line at a time, as far
        // as that spare height allows. A small dial in a tall cell now
        // says everything a big one does.
        val side = minOf(maxWidth - 24.dp, maxDial)
        val below = buildList {
            if (side < DIAL_DATE_AT && sky.dateLabel.isNotBlank()) add(sky.dateLabel)
            if (side < DIAL_WEATHER_AT) {
                val word = conditionIcon(sky.condition)?.second
                val temp = sky.currentC?.let { SkyClock.tempLabel(it, fahrenheit) }
                listOfNotNull(word, temp).takeIf { it.isNotEmpty() }?.let { add(it.joinToString(" · ")) }
            }
            if (side < DIAL_RANGE_AT && sky.highC != null && sky.lowC != null) {
                add("H ${SkyClock.tempLabel(sky.highC, fahrenheit)} · L ${SkyClock.tempLabel(sky.lowC, fahrenheit)}")
            }
        }.take(((maxDial - side) / 18.dp).toInt().coerceAtLeast(0))
        Column(
            Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            SkyClockDial(
                sky = sky,
                fahrenheit = fahrenheit,
                twentyFourHour = twentyFourHour,
                maxSize = maxDial,
                // Measured last, so the words under it are whole however
                // many lines the font and text size make of them.
                modifier = Modifier.weight(1f, fill = false).fillMaxWidth().padding(horizontal = 12.dp),
            )
            below.forEach { line ->
                Text(
                    line,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            // A line of text rather than a button. A Material button
            // carries a forty-eight dip touch target, and on the
            // shortest clock that was more of the widget than the dial
            // itself got.
            Text(
                place?.label ?: "Set a location",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.accentInk,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .clickable { picking = true }
                    .padding(horizontal = 12.dp, vertical = 2.dp),
            )
            if (place == null) {
                Text(
                    "Without one the dial shows an even day and no weather.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 24.dp),
                )
            }
        }
        }
    }

    if (picking) {
        LocationPicker(
            current = place,
            onUseDevice = onUseDeviceLocation,
            lookup = placeLookup,
            onPick = { picking = false; onPlacePicked(it) },
            onDismiss = { picking = false },
        )
    }
}

/**
 * The dial's state for a moment in time.
 *
 * Without a place the sun's times are unknowable, so it falls back to
 * an even twelve hours and says where it is by saying nothing: the
 * panel's own caption is what admits there is no location.
 */
internal fun skyFor(atMs: Long, place: HomePlace?, weather: SkyClock.Sky?): SkyClock.Sky {
    val zone = zoneFor(place?.timeZoneId ?: weather?.zoneId)
    val local = Instant.fromEpochMilliseconds(atMs).toLocalDateTime(zone)
    val minuteOfDay = local.hour * 60 + local.minute
    val offsetMinutes = zone.offsetAt(Instant.fromEpochMilliseconds(atMs)).totalSeconds / 60

    val sun = place?.let {
        Solar.sunTimes(
            latitude = it.lat,
            longitude = it.lon,
            dayOfYear = local.date.dayOfYear,
            zoneOffsetMinutes = offsetMinutes,
            elevationMetres = it.elevationMetres ?: 0.0,
        )
    }
    val base = weather ?: SkyClock.Sky(minuteOfDay = minuteOfDay)
    return base.copy(
        minuteOfDay = minuteOfDay,
        dateLabel = dayLabel(local),
        sunriseMinute = sun?.sunriseMinute ?: base.sunriseMinute,
        sunsetMinute = sun?.sunsetMinute ?: base.sunsetMinute,
        twilight = place?.let { Solar.twilightMinutes(it.lat) } ?: base.twilight,
        polar = sun?.polar ?: false,
        polarDay = sun?.polarDay ?: false,
        // Independent of where you are: the phase is the same moon for
        // everybody, and where it sits on the dial follows from it.
        moonElongationDeg = io.nisfeb.talon.ui.Moon.phaseAt(atMs).elongationDeg,
    )
}

/** How long a forecast is good for. Finer than the model updates. */
internal const val WEATHER_MAX_AGE_MS = 30 * 60_000L

/**
 * Whether what we have is old enough to ask again.
 *
 * Never fetched counts as stale, and so does a clock that has gone
 * backwards: a machine that woke with a corrected time should refetch
 * rather than sit on an answer it now believes is from the future.
 */
internal fun weatherIsStale(fetchedAtMs: Long, nowMs: Long): Boolean =
    fetchedAtMs <= 0L || nowMs < fetchedAtMs || nowMs - fetchedAtMs >= WEATHER_MAX_AGE_MS

/**
 * The clock the dial runs on.
 *
 * The place's own, wherever it is known, and the device's otherwise.
 * This is not cosmetic: the sun's times come out of the solar geometry
 * in UTC and are shifted into a local clock, so shifting a remote
 * place's by the device's offset rotates the whole lit arc — fifteen
 * degrees of dial for every hour of error. New Zealand read on an
 * American clock is sixteen hours out and lands its daylight across
 * the bottom of the ring, very nearly upside down.
 *
 * An unknown zone id falls back rather than throwing: a dial on the
 * wrong clock is a bad dial, and a dial that crashes is no dial.
 */
internal fun zoneFor(id: String?): TimeZone =
    id?.let { runCatching { TimeZone.of(it) }.getOrNull() } ?: TimeZone.currentSystemDefault()

internal fun dayLabel(t: LocalDateTime): String {
    val d = t.day
    val suffix = when {
        d % 100 in 11..13 -> "th"
        d % 10 == 1 -> "st"
        d % 10 == 2 -> "nd"
        d % 10 == 3 -> "rd"
        else -> "th"
    }
    return "${MonthNames.ENGLISH_ABBREVIATED.names[t.month.number - 1]} $d$suffix"
}

/**
 * Today's calendar, pending the feature itself.
 *
 * Says which of the two it is waiting on. "Coming soon" on a panel
 * that is waiting on a design and one waiting on a feature would hide
 * the difference between a week and a quarter.
 */
/**
 * A button, really: tap it and the assistant is listening (or, on a
 * platform that cannot listen, ready to be typed to). A square the
 * size of the tile's shorter side, the icon alone; the widget exists
 * so an instruction is one tap from the page that opens first.
 */
@Composable
private fun AssistantPanel(onOpen: ((Boolean) -> Unit)?, onLongPress: () -> Unit) {
    val listens = io.nisfeb.talon.ui.isDictationSupported
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val side = minOf(maxWidth, maxHeight)
        Surface(
            color = if (onOpen != null) MaterialTheme.colorScheme.primary else onChatPicture(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.30f)),
            shape = RoundedCornerShape(side / 5),
            modifier = Modifier.size(side),
        ) {
            Box(
                Modifier.fillMaxSize().combinedClickableWithSecondary(onClick = { onOpen?.invoke(listens) }, onLongClick = onLongPress),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    if (listens) TalonIcons.Mic else Icons.Filled.Edit,
                    contentDescription = when {
                        onOpen == null -> "Assistant is off"
                        listens -> "Tell your assistant"
                        else -> "Ask your assistant"
                    },
                    tint = if (onOpen != null) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(side * 0.45f),
                )
            }
        }
    }
}

/**
 * What is on the calendar for the widget's range: whatever is under
 * way or starts before the range ends. Read from the ship's calendar;
 * a tap opens the calendar's own page, which is where events are made.
 */
@Composable
private fun CalendarPanel(
    calendar: CalendarRepo?,
    range: CalendarRange,
    twentyFourHour: Boolean,
    onOpen: (() -> Unit)?,
    onInstall: (suspend () -> Result<Unit>)?,
    onLongPress: () -> Unit,
) {
    val availability = calendar?.availability?.collectAsState()?.value
    val hidden = calendar?.hidden?.collectAsState()?.value.orEmpty()
    val rows = calendar?.rows?.collectAsState()?.value?.filter { it.cal !in hidden }
    val zoneId = calendar?.zone?.collectAsState()?.value
    val calendars = calendar?.calendars?.collectAsState()?.value.orEmpty()
    val rawTasks = calendar?.tasks?.collectAsState()?.value.orEmpty()
    val tasks = rawTasks.filter { it.cal !in hidden }
    val shares = calendar?.shares?.collectAsState()?.value
    val offers = shares?.offers?.size ?: 0
    val readOnly = shares?.readOnly.orEmpty()
    // Ticks on their way to the ship, kept by the calendar, not here:
    // kept here, they were lost by going to another section and back.
    val ticking = calendar?.ticking?.collectAsState()?.value.orEmpty()
    val error = calendar?.error?.collectAsState()?.value
    val scope = rememberCoroutineScope()
    var installing by remember { mutableStateOf(false) }
    var installError by remember { mutableStateOf<String?>(null) }
    // A tick the ship did not take; the box goes back by itself, and said
    // nothing of why.
    var tickError by remember { mutableStateOf<String?>(null) }
    // One read at a time from Try again: each tap stacked a full read,
    // up to nine requests of the ship's one thread.
    var retrying by remember { mutableStateOf(false) }
    // The minute decides what is "now" and what is "today".
    var tick by remember { mutableStateOf(nowMs()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(60_000)
            tick = nowMs()
        }
    }
    val action = onOpen?.takeIf { availability == CalendarAvailability.PRESENT }?.let { "Calendar" to it }
    Panel(agendaHeading(range), TalonIcons.CalendarToday, action, scrollable = true) {
        when {
            calendar == null -> Empty("This host has no calendar.")

            availability == CalendarAvailability.ABSENT -> {
                Empty("This node has no calendar yet.")
                if (onInstall != null) {
                    TextButton(
                        enabled = !installing,
                        onClick = {
                            installing = true
                            installError = null
                            scope.launch {
                                onInstall().onFailure { installError = installFailedLine(it) }
                                installing = false
                            }
                        },
                        modifier = Modifier.padding(horizontal = 6.dp),
                    ) { Text(if (installing) "Installing…" else "Install the calendar") }
                    installError?.let { Empty(it) }
                }
            }

            availability == CalendarAvailability.SIGNED_OUT -> Empty("Signed out of your Groundwire node.")

            // The first read failed with nothing kept to show: said, and
            // asked again on a tap. It said "Looking…" for good.
            rows == null && error != null -> {
                Empty(error)
                TextButton(
                    enabled = !retrying,
                    onClick = {
                        retrying = true
                        scope.launch { try { calendar.refreshAll() } finally { retrying = false } }
                    },
                    modifier = Modifier.padding(horizontal = 6.dp),
                ) { Text("Try again") }
            }

            rows == null -> Empty("Looking…")

            else -> {
                val zone = zoneFor(zoneId)
                // Tasks are planned below; the window's copy of a dated one
                // would say the same thing twice.
                val plan = remember(rows, tasks, range, tick, zoneId) {
                    io.nisfeb.talon.calendar.todayPlan(rows.filter { !it.isTask }, tasks, range, tick, zone)
                }
                val today = Instant.fromEpochMilliseconds(tick).toLocalDateTime(zone).date
                tickError?.let {
                    Text(
                        it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.fillMaxWidth().clickable { tickError = null }.padding(horizontal = 14.dp, vertical = 4.dp),
                    )
                }
                if (offers > 0) {
                    Text(
                        if (offers == 1) "A calendar was shared with you." else "$offers calendars were shared with you.",
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.accentInk,
                        modifier = Modifier.fillMaxWidth().clickable { onOpen?.invoke() }.padding(horizontal = 14.dp, vertical = 4.dp),
                    )
                }
                if (plan.timed.isEmpty() && plan.undated.isEmpty()) {
                    if (offers == 0) Empty(if (range == CalendarRange.NEXT_ONLY) "Nothing coming up." else "Nothing scheduled.")
                } else {
                    val calendarColour = io.nisfeb.talon.calendar.rememberCalendarColours(calendars)
                    val taskRow: @Composable (CalendarTask, Boolean) -> Unit = { t, late ->
                        val dueDay = t.dueDate(zone)
                        Row(
                            Modifier.fillMaxWidth().combinedClickableWithSecondary(onClick = onOpen ?: {}, onLongClick = onLongPress).padding(start = 6.dp, end = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            androidx.compose.material3.Checkbox(
                                checked = ticking[t.id] ?: t.done,
                                onCheckedChange = { done ->
                                    tickError = null
                                    scope.launch {
                                        if (!calendar!!.setDone(t.id, done)) tickError = calendar.failedLine(tickFailedLine(t.name, done))
                                    }
                                },
                                enabled = t.cal !in readOnly,
                                modifier = Modifier.size(32.dp),
                            )
                            Text(t.name.ifBlank { "(untitled)" }, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            PriorityMark(t.priority)
                            Text(
                                when {
                                    late -> "overdue"
                                    dueDay == null || dueDay == today -> "today"
                                    dueDay == today.plus(1, DateTimeUnit.DAY) -> "tomorrow"
                                    else -> dayLabel(dueDay.atTime(0, 0))
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = if (late) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                                // A long title ran into it: "Pi…tomorrow".
                                modifier = Modifier.padding(start = 8.dp),
                            )
                        }
                    }
                    // A line where the day turns over, so the first
                    // event of tomorrow reads as tomorrow's at a glance.
                    // Anything already running counts as today's.
                    var lastDay: LocalDate? = null
                    plan.timed.forEach { line ->
                        when (line) {
                            is io.nisfeb.talon.calendar.TodayLine.Event -> {
                                val row = line.row
                                val starts = row.bounds(zone).first
                                val day = agendaDay(starts, tick, zone)
                                if (lastDay != null && day != lastDay) {
                                    HorizontalDivider(
                                        Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
                                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                                    )
                                }
                                lastDay = day
                                EventRow(
                                    row = row,
                                    whenLabel = whenLabel(row, tick, zone, twentyFourHour),
                                    colour = calendarColour(row.cal, row.color),
                                    ongoing = starts <= tick,
                                    past = line.past,
                                    onClick = onOpen ?: {},
                                    onLongPress = onLongPress,
                                )
                            }
                            is io.nisfeb.talon.calendar.TodayLine.Task -> taskRow(line.task, line.late)
                            io.nisfeb.talon.calendar.TodayLine.Now -> {
                                val local = Instant.fromEpochMilliseconds(tick).toLocalDateTime(zone)
                                NowLine(SkyClock.clockLabel(local.hour * 60 + local.minute, twentyFourHour))
                            }
                        }
                    }
                    if (plan.timed.isNotEmpty() && plan.undated.isNotEmpty()) {
                        HorizontalDivider(
                            Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                        )
                    }
                    plan.undated.forEach { t -> taskRow(t, t.overdue(tick, zone)) }
                }
            }
        }
    }
}

/** The line at the current time in Today's list: the time, then a rule. */
@Composable
private fun NowLine(label: String) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 2.dp)
            .semantics(mergeDescendants = true) { contentDescription = "Now, $label" },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.accentInk)
        HorizontalDivider(Modifier.weight(1f), color = MaterialTheme.accentInk)
    }
}

@Composable
private fun EventRow(
    row: CalendarRow,
    whenLabel: String,
    colour: Color?,
    ongoing: Boolean,
    /** Ended earlier today: drawn quieter, above the line for now. */
    past: Boolean = false,
    onClick: () -> Unit,
    onLongPress: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .combinedClickableWithSecondary(onClick = onClick, onLongClick = onLongPress)
            .padding(horizontal = 14.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            Modifier.size(8.dp).clip(CircleShape)
                .background(colour ?: MaterialTheme.colorScheme.primary),
        )
        Column(Modifier.weight(1f)) {
            Text(
                row.name.ifBlank { "(untitled)" },
                style = MaterialTheme.typography.bodySmall.copy(
                    fontWeight = if (ongoing) FontWeight.SemiBold else FontWeight.Normal,
                ),
                color = if (past) MaterialTheme.colorScheme.onSurfaceVariant else Color.Unspecified,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val line = listOf(row.location.ifBlank { row.note }, row.tags.joinToString(" ") { "#$it" })
                .filter { it.isNotBlank() }.joinToString(" · ")
            if (line.isNotBlank()) {
                Text(
                    line,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Text(
            whenLabel,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

/**
 * An install of [what] that did not finish, in words: the installer's own
 * sentences, but never a transport's raw text ("Connection refused", a
 * trace), which reached the home page and the mail list as it came.
 */
internal fun installFailedLine(e: Throwable, what: String = "The calendar"): String = when {
    // A proxy's 502 too: said as a phrase in a sentence, it began in lower case.
    io.nisfeb.talon.util.isShipSlow(e) -> "Your Groundwire node did not answer. Try again when it's back."
    else -> io.nisfeb.talon.util.readableReason(e.message) ?: "$what did not install. Try again shortly."
}

/** What a tick the ship did not take says: an untick said "was not ticked". */
internal fun tickFailedLine(name: String, done: Boolean): String =
    "\"${name.ifBlank { "The task" }}\" was not ${if (done) "ticked" else "unticked"}: your Groundwire node did not take it."

/** When a row is, said the way somebody glancing at it needs. */
internal fun whenLabel(row: CalendarRow, nowMs: Long, zone: TimeZone, twentyFourHour: Boolean): String {
    if (row.all) return "All day"
    fun at(ms: Long) = Instant.fromEpochMilliseconds(ms).toLocalDateTime(zone)
    fun clock(t: LocalDateTime) = SkyClock.clockLabel(t.hour * 60 + t.minute, twentyFourHour)
    val start = at(row.l)
    val end = at(row.r)
    return when {
        row.l <= nowMs && row.r > nowMs -> "Now · until ${clock(end)}"
        // Over, and shown above the line: its own hours, not "Now".
        start.date == at(nowMs).date -> "${clock(start)}–${clock(end)}"
        else -> "${dayLabel(start)} · ${clock(start)}"
    }
}

/** A calendar's "#rrggbb", or null for anything else. */
internal fun calendarHexColor(s: String?): Color? {
    val hex = s?.trim()?.removePrefix("#") ?: return null
    if (hex.length != 6) return null
    val v = hex.toLongOrNull(16) ?: return null
    return Color(0xFF000000L or v)
}

/**
 * What is new, across everything.
 *
 * What replaced the daily digest. Nothing here is generated or
 * scheduled: unread conversations, mentions, unread mail and pending
 * invitations are already in the database and all of it is true the
 * moment it is drawn.
 *
 * New rather than owed. Most of what arrives in a group chat is not
 * addressed to anybody in particular, and a panel that called all of
 * it a thing waiting on you would be wrong about most of its rows.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NewPanel(
    recent: List<io.nisfeb.talon.data.MessageEntity>,
    unreadBy: Map<String, io.nisfeb.talon.data.UnreadEntity>,
    mail: MailRepo?,
    invites: List<String>,
    actions: List<io.nisfeb.talon.ui.NewAction>,
    contacts: ContactMap,
    ourShip: String,
    widget: HomeWidget,
    onOpenConversation: (String) -> Unit,
    onOpenMailThread: (String) -> Unit,
    onOpenInvites: () -> Unit,
    onOpenAction: (String) -> Unit,
    onAnswerAction: ((String, Boolean) -> Unit)?,
    answerProblem: String?,
    onLongPress: () -> Unit,
) {
    val page = mail?.page?.collectAsState()?.value
    val mailNeeds = remember(page) {
        page?.threads.orEmpty().filter { it.unread }
            .map { io.nisfeb.talon.ui.NewMail(it.id, it.from, it.subject, it.last) }
    }
    val rows = remember(recent, unreadBy, mailNeeds, invites, actions, ourShip, widget.count) {
        io.nisfeb.talon.ui.whatsNew(
            latest = recent,
            unreadBy = unreadBy,
            mail = mailNeeds,
            invites = invites,
            ourShip = ourShip,
            limit = widget.count,
            label = { contacts.conversationLabel(it) },
            preview = { preview(it, contacts, ourShip) },
            actions = actions,
        )
    }
    Panel(title(HomeWidgetKind.NEEDS), Icons.Filled.Notifications, scrollable = true) {
        // The repo's own line, as the Actions page shows it. It stays
        // until the next answer, as it does there.
        if (answerProblem != null) {
            Text(
                answerProblem,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
            )
        }
        if (rows.isEmpty()) {
            Empty("Nothing needs you.")
        } else {
            rows.forEach { row ->
                val answerId = row.answerId.takeIf { onAnswerAction != null }
                // Words and buttons share a line while the words keep a
                // readable width, and the buttons drop under them when
                // they would not. Eight dip clear all round, so a thumb
                // aimed at one lands on that one.
                FlowRow(
                    Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.weight(1f).widthIn(min = 240.dp)) {
                        QuickRow(
                            title = row.title,
                            line = row.line,
                            at = row.atMs,
                            // A mention is the one row here that somebody was
                            // addressed by name for, so it is the one that
                            // carries any weight.
                            strong = row.kind == io.nisfeb.talon.ui.NewKind.MENTION,
                            onClick = {
                                when (row.kind) {
                                    io.nisfeb.talon.ui.NewKind.MAIL -> onOpenMailThread(row.target)
                                    io.nisfeb.talon.ui.NewKind.INVITE -> onOpenInvites()
                                    io.nisfeb.talon.ui.NewKind.ACTION -> onOpenAction(row.target)
                                    else -> onOpenConversation(row.target)
                                }
                            },
                            onLongPress = onLongPress,
                            lineMaxLines = if (answerId != null) 3 else 1,
                        )
                    }
                    if (answerId != null) {
                        // Outside the tap-to-open area. The repo takes the
                        // row off the list at once and puts it back if the
                        // ship refuses, so nothing is held here.
                        val tight = PaddingValues(horizontal = 10.dp)
                        Row(
                            Modifier.padding(start = 14.dp, end = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Button(
                                onClick = { onAnswerAction?.invoke(answerId, true) },
                                contentPadding = tight,
                                modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = "Approve ${row.title}" },
                            ) { Text("Approve", style = MaterialTheme.typography.labelMedium) }
                            OutlinedButton(
                                onClick = { onAnswerAction?.invoke(answerId, false) },
                                contentPadding = tight,
                                modifier = Modifier.heightIn(min = 48.dp)
                                    .semantics { contentDescription = "Reject ${row.title}" },
                            ) { Text("Reject", style = MaterialTheme.typography.labelMedium) }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Who is up to what.
 *
 * Pinned people first and always, whether or not they have said
 * anything lately, then everyone else newest first. The pin is the
 * point of the widget: a feed sorted purely by recency buries the
 * three people somebody actually watches under whoever typed last.
 */
@Composable
private fun StatusPanel(
    statuses: List<io.nisfeb.talon.data.ContactEntity>,
    contacts: ContactMap,
    ourShip: String,
    widget: HomeWidget,
    onOpenContact: (String) -> Unit,
    onAll: () -> Unit,
    onLongPress: () -> Unit,
) {
    val rows = remember(statuses, widget.pinned, widget.count, ourShip) {
        statusRows(statuses, widget.pinned, widget.count, ourShip)
    }
    Panel("Statuses", Icons.Filled.Star, "All" to onAll, scrollable = true) {
        if (rows.isEmpty()) {
            Empty("No statuses yet.")
        } else {
            rows.forEach { (contact, pinned) ->
                QuickRow(
                    title = contacts.displayName(contact.ship),
                    line = contact.status?.takeIf { it.isNotBlank() } ?: "No status",
                    at = contact.statusUpdatedMs ?: 0L,
                    strong = pinned,
                    onClick = { onOpenContact(contact.ship) },
                    onLongPress = onLongPress,
                )
            }
        }
    }
}

/**
 * The status rows to show, pinned people first.
 *
 * A pinned person appears whether or not they have said anything,
 * because the silence is part of what somebody pinned them for.
 * Everybody else has to have a status to earn a row.
 */
internal fun statusRows(
    statuses: List<io.nisfeb.talon.data.ContactEntity>,
    pinned: List<String>,
    count: Int,
    ourShip: String,
): List<Pair<io.nisfeb.talon.data.ContactEntity, Boolean>> {
    val others = statuses.filter { it.ship != ourShip }
    val byShip = others.associateBy { it.ship }
    val pins = pinned.mapNotNull { byShip[it] }.map { it to true }
    val pinnedShips = pins.mapTo(mutableSetOf()) { it.first.ship }
    val rest = others
        .filter { it.ship !in pinnedShips && !it.status.isNullOrBlank() }
        .map { it to false }
    // Pins are never crowded out: they take their places first and the
    // rest fill whatever is left.
    return (pins + rest).take(count.coerceAtLeast(pins.size))
}
