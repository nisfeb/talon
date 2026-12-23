package io.nisfeb.talon.ui

import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.MailOutline
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.nisfeb.talon.ui.icons.TalonIcons

/**
 * The chats' panes: list, chat, and at the right a thread or the group's
 * info. [AppFrame] has the sidebar beside them.
 *
 * As the room narrows, in order: the list and the right pane give up
 * width down to their minimums; then, below [RIGHT_BESIDE_WIDTH], the
 * right pane opens over the chat instead of beside it; then, where the
 * window is not [expanded], one thing shows at a time. The chat column
 * never gets narrower than [MIN_CHAT_WIDTH], nor does a desktop window.
 */
@Composable
fun DesktopShell(
    expanded: Boolean,
    list: @Composable () -> Unit,
    detail: (@Composable () -> Unit)?,
    listFraction: Float,
    onListFractionChange: (Float) -> Unit,
    rightSidebar: (@Composable () -> Unit)? = null,
    // The right pane's width; dragged at its left edge like the list pane.
    rightPaneWidth: Dp = DEFAULT_RIGHT_PANE_WIDTH,
    onRightPaneWidthChange: (Dp) -> Unit = {},
    // Takes the whole area instead of the list and chat, for a screen with
    // panes of its own (the assistant, mail).
    content: (@Composable () -> Unit)? = null,
    // What the right pane says while no chat is open: per section.
    empty: @Composable () -> Unit = { EmptyChatPane() },
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        if (!expanded) {
            when {
                content != null -> content()
                detail != null -> detail()
                else -> list()
            }
            return@BoxWithConstraints
        }
        // The right pane sits beside the chat only while list and chat
        // keep their minimums; narrower, it opens over the chat, as it
        // does full-screen in the compact layout. Its close button is
        // the way back to the chat.
        val density = LocalDensity.current
        val room = maxWidth
        val rightWidth = rightSidebar?.let { rightPaneBesideWidth(room, rightPaneWidth) }
        val overChat = rightSidebar != null && rightWidth == null
        Row(modifier = Modifier.fillMaxSize()) {
            Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                if (content != null) {
                    content()
                } else {
                    ChatPaneScaffold(
                        list = list,
                        detail = if (overChat) rightSidebar else detail,
                        listFraction = listFraction,
                        onListFractionChange = onListFractionChange,
                        // Every width this branch sees splits: the list
                        // narrows to its minimum rather than folding away.
                        splitFrom = SPLIT_WIDTH,
                        empty = empty,
                    )
                }
            }
            // Null unless there is something to show, so an empty pane
            // never takes room.
            if (rightSidebar != null && rightWidth != null) {
                PaneDragHandle(onDragDelta = { deltaPx ->
                    val delta = with(density) { deltaPx.toDp() }
                    rightPaneBesideWidth(room, rightWidth - delta)
                        ?.let(onRightPaneWidthChange)
                })
                Box(modifier = Modifier.width(rightWidth).fillMaxHeight()) {
                    rightSidebar()
                }
            }
        }
    }
}

/**
 * True where [AppFrame]'s sidebar shows. The chat list reads it to leave
 * out the ship switcher, which the sidebar holds, and to offer what the
 * owner hid from the sidebar.
 */
val LocalRailShown = androidx.compose.runtime.staticCompositionLocalOf { false }

internal fun railIcon(item: RailItem): ImageVector = when (item) {
    // Core icons, or ones the app owns in TalonIcons: the extended
    // set is not shipped.
    RailItem.Home -> Icons.Filled.Home
    // Chats gave up the house to the home page and took the icon
    // that actually means chat.
    RailItem.Chats -> TalonIcons.Chat
    RailItem.Mail -> Icons.Filled.MailOutline
    RailItem.Calendar -> Icons.Filled.DateRange
    // Not the checklist: that is Orrery's.
    RailItem.Tasks -> Icons.Filled.CheckCircle
    RailItem.Statuses -> Icons.Filled.Person
    RailItem.Bookmarks -> Icons.Filled.Star
    RailItem.Activity -> Icons.Filled.Notifications
    // Was the letter "A": narrower than an icon, it pulled its label
    // out of line with every other one in the menu.
    RailItem.Assistant -> TalonIcons.AutoAwesome
    RailItem.Profile -> Icons.Filled.AccountCircle
    RailItem.Administration -> Icons.Filled.Build
    // Not an envelope: that reads as mail. An invite is to a group.
    RailItem.Invites -> TalonIcons.GroupAdd
    RailItem.Actions -> TalonIcons.Checklist
    RailItem.Settings -> Icons.Filled.Settings
}

internal fun railLabel(item: RailItem): String = when (item) {
    RailItem.Home -> "Home"
    RailItem.Chats -> "Chats"
    RailItem.Mail -> "Mail"
    RailItem.Calendar -> "Calendar"
    RailItem.Tasks -> "Tasks"
    RailItem.Statuses -> "Statuses"
    RailItem.Bookmarks -> "Bookmarks"
    RailItem.Activity -> "Activity"
    RailItem.Assistant -> "Assistant"
    RailItem.Profile -> "My profile"
    RailItem.Administration -> "Moderation"
    RailItem.Invites -> "Invites"
    RailItem.Actions -> "Orrery"
    RailItem.Settings -> "Settings"
}

val RAIL_WIDTH = 64.dp
val DEFAULT_RIGHT_PANE_WIDTH = 360.dp
val MIN_RIGHT_PANE_WIDTH = 280.dp
val MAX_RIGHT_PANE_WIDTH = 900.dp

/**
 * The right pane's width beside the list and chat in [room], what the
 * sidebar leaves of the window: the [wanted] width, held between the pane's own bounds and
 * what leaves the list and chat their minimums ([SPLIT_WIDTH]). Null
 * where even the pane's minimum does not fit beside them: the pane then
 * opens over the chat. With the minimums as they are, that is below
 * [RIGHT_BESIDE_WIDTH].
 */
fun rightPaneBesideWidth(room: Dp, wanted: Dp): Dp? {
    val most = (room - SPLIT_WIDTH - HANDLE_WIDTH).coerceAtMost(MAX_RIGHT_PANE_WIDTH)
    return if (most < MIN_RIGHT_PANE_WIDTH) null else wanted.coerceIn(MIN_RIGHT_PANE_WIDTH, most)
}

/** The least [room][rightPaneBesideWidth] with the right pane beside the chat. */
val RIGHT_BESIDE_WIDTH = SPLIT_WIDTH + HANDLE_WIDTH + MIN_RIGHT_PANE_WIDTH
