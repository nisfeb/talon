package io.nisfeb.talon.ui.screens
import io.nisfeb.talon.ui.OutlinedTextField
import io.nisfeb.talon.ui.shipHandle
import io.nisfeb.talon.ui.theme.accentInk
import io.nisfeb.talon.util.formatMonthDay
import io.nisfeb.talon.util.formatClock
import io.nisfeb.talon.util.nowMs

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import io.nisfeb.talon.ui.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import io.nisfeb.talon.data.AppDatabase
import io.nisfeb.talon.data.ContactEntity
import io.nisfeb.talon.ui.Avatar
import io.nisfeb.talon.ui.linkifyStatus
import io.nisfeb.talon.urbit.TlonChatRepo

/**
 * Rolling feed of contact statuses sorted by when we last noticed
 * them change. Tap a row to open that peer's profile sheet (handled
 * by the caller).
 */
@Composable
fun StatusFeedScreen(
    db: AppDatabase,
    repo: TlonChatRepo,
    ourPatp: String,
    onOpenContact: (ship: String) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.windowInsetsPadding(WindowInsets.safeDrawing)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            io.nisfeb.talon.ui.NavIcon(onBack = onBack)
            Text(
                "Statuses",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                modifier = Modifier.padding(start = 4.dp),
            )
        }
        HorizontalDivider()
        StatusFeedList(
            db = db,
            repo = repo,
            ourPatp = ourPatp,
            onOpenContact = onOpenContact,
        )
    }
}

@Composable
internal fun SelfStatusRow(
    self: ContactEntity?,
    ourPatp: String,
    onEdit: () -> Unit,
) {
    val label = self?.nickname?.takeIf { !it.isNullOrBlank() } ?: ourPatp
    val status = self?.status?.takeIf { !it.isNullOrBlank() }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onEdit)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Avatar(
            label = label,
            url = self?.avatarUrl,
            colorHex = self?.color,
            size = 40.dp,
        )
        Column(Modifier.weight(1f)) {
            Text(
                "Your status",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            // Render the empty-state hint as plain text; only linkify
            // when a real status is set (otherwise the placeholder text
            // is sniffed for "no status yet" patterns and breaks).
            if (status != null) {
                Text(
                    text = linkifyStatus(status, io.nisfeb.talon.ui.theme.LocalLinkColor.current),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.accentInk,
                )
            } else {
                Text(
                    "${io.nisfeb.talon.ui.tapWord} to set a status",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Icon(
            Icons.Filled.Edit,
            contentDescription = "Edit status",
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
internal fun EditStatusDialog(
    initial: String,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
) {
    // Field opens empty — the user is replacing the status, not
    // editing in place. The current value sits in the placeholder so
    // they can see what they're replacing without having to delete it.
    var field by remember { mutableStateOf(TextFieldValue("")) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    val placeholder = initial.takeIf { it.isNotBlank() }
        ?: "e.g. heads-down on a thing"
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Update status") },
        text = {
            OutlinedTextField(
                value = field,
                onValueChange = { field = it },
                placeholder = { Text(placeholder) },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focus),
            )
        },
        confirmButton = {
            // Disabled on blank so tapping Save on the untouched empty
            // field can't silently wipe the current status; clearing is
            // the explicit button below instead.
            TextButton(
                enabled = field.text.isNotBlank(),
                onClick = { onSave(field.text.trim()) },
            ) { Text("Save") }
        },
        dismissButton = {
            if (initial.isNotBlank()) {
                TextButton(onClick = { onSave("") }) { Text("Clear status") }
            }
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

@Composable
internal fun StatusRow(c: ContactEntity, onClick: () -> Unit) {
    val label = c.nickname ?: shipHandle(c.ship)
    val stamp = remember(c.statusUpdatedMs) {
        c.statusUpdatedMs?.let { formatRelative(it) }
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Avatar(label = label, url = c.avatarUrl, colorHex = c.color, size = 40.dp)
        Column(Modifier.weight(1f)) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // One line each. A long nickname took the row's width and
                // left the @p beside it a column one letter wide, spelled
                // down the side of the row.
                Text(
                    label,
                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                // Not where the nickname already says it ("~nomryg-nilref (Jack Fox)").
                val handle = shipHandle(c.ship)
                if (!c.nickname.isNullOrBlank() && handle !in label) {
                    Text(
                        handle,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
            c.status?.let {
                // Plain text in the quiet colour, two lines at most: in the
                // accent, every row's status shouted over its name.
                Text(
                    text = linkifyStatus(it, io.nisfeb.talon.ui.theme.LocalLinkColor.current),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                )
            }
        }
        stamp?.let {
            Text(
                it,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}


private fun formatRelative(ms: Long): String {
    val diff = nowMs() - ms
    return when {
        diff < 60_000L -> "now"
        diff < 3600_000L -> "${diff / 60_000L}m"
        diff < 24 * 3600_000L -> formatClock(ms)
        else -> formatMonthDay(ms)
    }
}
