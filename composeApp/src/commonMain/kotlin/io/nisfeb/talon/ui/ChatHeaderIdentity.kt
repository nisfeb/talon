package io.nisfeb.talon.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * The top of a DM: their picture, their name, and under it their address
 * and status on one small line. The address is left out when it is the
 * name, and the status when blank, so a ship the ship has told us nothing
 * of is one line, as it always was. The block is one tap target that opens
 * their profile; in a request ([guarded]) it opens nothing and the picture
 * is the monogram, as [Avatar] already does.
 */
@Composable
fun ChatHeaderIdentity(
    whom: String,
    contactMap: ContactMap,
    guarded: Boolean,
    /** Their status as the row has it now: [ContactMap] ignores a status change on purpose. */
    status: String?,
    onOpenProfile: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val name = contactMap.conversationLabel(whom)
    val address = contactMap.handle(whom).takeIf { it != name }
    val sub = listOfNotNull(address, status?.takeIf { it.isNotBlank() }).joinToString(" \u00B7 ")
    val tap = if (onOpenProfile != null && !guarded) {
        Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClickLabel = "Open profile", onClick = onOpenProfile)
    } else Modifier
    Row(
        modifier = modifier.then(tap).semantics(mergeDescendants = true) {}.padding(start = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Avatar(
            label = name,
            url = contactMap.conversationAvatar(whom),
            size = 32.dp,
            colorHex = contactMap.conversationColor(whom),
        )
        Column(modifier = Modifier.weight(1f, fill = false)) {
            Text(
                name,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (sub.isNotEmpty()) {
                Text(
                    sub,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
