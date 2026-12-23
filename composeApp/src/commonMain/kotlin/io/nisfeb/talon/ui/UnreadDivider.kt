package io.nisfeb.talon.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.nisfeb.talon.ui.theme.accentInk

/**
 * "New" divider rendered above the first unread row in a chat or
 * thread list. Color reads `colorScheme.primary` so the tint follows
 * the user's accent (brand amber by default, profile color or custom
 * hex when accent is on).
 *
 * It stays for as long as the conversation is open: readers lost it to
 * a timer before they had read down to it. markRead clears the boundary
 * on entry, so the next entry shows it only if something newer came.
 */
@Composable
fun UnreadDividerRow() {
    val tint = MaterialTheme.colorScheme.primary
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        HorizontalDivider(modifier = Modifier.weight(1f), color = tint)
        Text(
            "New",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.accentInk,
            modifier = Modifier.padding(horizontal = 10.dp).chatLabel(),
        )
        HorizontalDivider(modifier = Modifier.weight(1f), color = tint)
    }
}
