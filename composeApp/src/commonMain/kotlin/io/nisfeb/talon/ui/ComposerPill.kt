package io.nisfeb.talon.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/*
 * The chat composer's pill and send disc, shared with the Assistant so the two
 * ask-boxes look the same. Change the look here, in one place. The behaviour
 * (Enter, Shift+Enter, paste, drafts) stays with each composer.
 */

/** Visual diameter of the icon buttons and circular accent disc inside the pill. */
internal val PILL_ACTION = 40.dp

/** Touch target size for the far-right Send / Mic button. */
internal val PILL_ACTION_TOUCH = 48.dp

/** The rounded 26dp row, 52dp at least, with fill, border (accent when focused) and padding. */
@Composable
internal fun ComposerPill(
    focused: Boolean,
    onPicture: Boolean,
    start: Dp,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit,
) {
    val shape = RoundedCornerShape(26.dp)
    val fill = if (onPicture) {
        MaterialTheme.colorScheme.surface.copy(alpha = 0.92f)
    } else {
        MaterialTheme.colorScheme.surfaceContainerHighest
    }
    val edge = when {
        focused -> MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)
        onPicture -> MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
        else -> MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
    }
    Row(
        modifier = modifier
            .testTag("composer-pill")
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clip(shape)
            .background(fill, shape)
            .border(1.dp, edge, shape)
            .padding(start = start, end = 2.dp, top = 2.dp, bottom = 2.dp),
        // Buttons stay pinned to the bottom line as the text field grows.
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        content = content,
    )
}

/**
 * The text field's decoration: the placeholder and the inner field, with the
 * same inset and height at every font scale (ComposerHeightTest).
 */
@Composable
internal fun ComposerField(
    showPlaceholder: Boolean,
    placeholder: String,
    innerTextField: @Composable () -> Unit,
) {
    Box(
        modifier = Modifier
            .testTag("composer-field")
            .fillMaxWidth()
            .heightIn(min = PILL_ACTION_TOUCH)
            .padding(horizontal = 4.dp, vertical = 10.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (showPlaceholder) {
            // Match the field's textStyle (bodyMedium) exactly so empty and typed
            // heights never jump across font scales.
            Text(
                text = placeholder,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        innerTextField()
    }
}

/** The 48dp touch target around the 40dp accent disc. Grey when not sendable. */
@Composable
internal fun ComposerSendDisc(
    sendable: Boolean,
    label: String,
    onClick: () -> Unit,
    icon: ImageVector,
    accent: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.primary,
) {
    val circle = if (sendable) accent else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)
    val tint = if (sendable) {
        MaterialTheme.colorScheme.onPrimary
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
    }
    IconButton(
        tip = label,
        onClick = onClick,
        enabled = sendable,
        modifier = Modifier.size(PILL_ACTION_TOUCH),
    ) {
        Box(
            modifier = Modifier.size(PILL_ACTION).clip(CircleShape).background(circle),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = label, modifier = Modifier.size(20.dp), tint = tint)
        }
    }
}

enum class SendState { Send, SendDisabled, Stop }

/** What the Assistant's disc shows. A run in progress can always be stopped. */
fun composerSendState(busy: Boolean, hasText: Boolean, hasImages: Boolean, ready: Boolean): SendState = when {
    busy -> SendState.Stop
    ready && (hasText || hasImages) -> SendState.Send
    else -> SendState.SendDisabled
}
