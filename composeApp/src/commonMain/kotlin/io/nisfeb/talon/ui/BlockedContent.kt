package io.nisfeb.talon.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.nisfeb.talon.ui.theme.accentInk

/** What kind of entry is hidden so the placeholder matches Tlon's wording. */
enum class BlockedContentKind(val notice: String) {
    Message("Message from a blocked user"),
    Post("Post from a blocked user"),
}

/** Preview placeholder for conversation lists, group cards, search, activity, and followed threads. */
const val BLOCKED_PREVIEW: String = "(Message from a blocked user)"

/** Pure check: whether [author] is in the ship's `%chat` blocked set. */
fun isBlockedAuthor(author: String?, blocked: Set<String>?): Boolean =
    !author.isNullOrEmpty() && blocked != null && author in blocked

/** Reactive blocked check for UI composables reading [LocalShipBlocking]. */
@Composable
fun isBlockedAuthor(author: String?): Boolean {
    val blocked = LocalShipBlocking.current?.blocked?.collectAsState()?.value
    return isBlockedAuthor(author, blocked)
}

/** Current blocked set from [LocalShipBlocking], or empty when no ship is wired. */
@Composable
fun currentBlockedShips(): Set<String> =
    LocalShipBlocking.current?.blocked?.collectAsState()?.value.orEmpty()

/**
 * Compact placeholder replacing a blocked user's message or post, with a
 * "Show" action to reveal it locally for this view.
 */
@Composable
fun BlockedContentNotice(
    kind: BlockedContentKind = BlockedContentKind.Message,
    onShow: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .testTag("blocked-content-notice")
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = kind.notice,
            style = MaterialTheme.typography.bodySmall.copy(fontStyle = FontStyle.Italic),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (onShow != null) {
            Text(
                text = "Show",
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                color = MaterialTheme.accentInk,
                modifier = Modifier
                    .testTag("show-blocked-content")
                    .clickable(onClick = onShow)
                    .padding(horizontal = 4.dp, vertical = 2.dp),
            )
        }
    }
}

/** Compact "Hide" affordance shown after locally revealing a blocked user's message or post. */
@Composable
fun HideBlockedButton(
    onHide: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Text(
        text = "Hide",
        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
        color = MaterialTheme.accentInk,
        modifier = modifier
            .testTag("hide-blocked-content")
            .clickable(onClick = onHide)
            .padding(horizontal = 4.dp, vertical = 2.dp),
    )
}
