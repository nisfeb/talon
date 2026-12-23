package io.nisfeb.talon.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.nisfeb.talon.ui.theme.accentInk

/**
 * Schematic geometry for a density preset's miniature thumbnail.
 * Kept pure so unit tests can assert strict ordering and proportions
 * across Compact, Comfortable, and Cozy independently of Compose rendering.
 */
@Immutable
data class DensityPreviewSpec(
    val mode: Density,
    val title: String,
    val subtitle: String,
    val visibleItems: Int,
    val avatarDiameterDp: Float,
    val rowGapDp: Float,
    val bubblePadVerticalDp: Float,
    val bubblePadHorizontalDp: Float,
    val bubbleCornerDp: Float,
    val lineHeightDp: Float,
    val lineGapDp: Float,
    val framePaddingDp: Float,
)

/** Returns the schematic thumbnail proportions for [mode]. */
fun densityPreviewSpec(mode: Density): DensityPreviewSpec = when (mode) {
    Density.Compact -> DensityPreviewSpec(
        mode = Density.Compact,
        title = "Compact",
        subtitle = "Dense",
        visibleItems = 5,
        avatarDiameterDp = 6.5f,
        rowGapDp = 2.5f,
        bubblePadVerticalDp = 2.2f,
        bubblePadHorizontalDp = 4.5f,
        bubbleCornerDp = 4.5f,
        lineHeightDp = 2.2f,
        lineGapDp = 1.6f,
        framePaddingDp = 5f,
    )
    Density.Comfortable -> DensityPreviewSpec(
        mode = Density.Comfortable,
        title = "Comfortable",
        subtitle = "Default",
        visibleItems = 3,
        avatarDiameterDp = 9f,
        rowGapDp = 6f,
        bubblePadVerticalDp = 4f,
        bubblePadHorizontalDp = 6.5f,
        bubbleCornerDp = 6.5f,
        lineHeightDp = 3f,
        lineGapDp = 2.4f,
        framePaddingDp = 7f,
    )
    Density.Cozy -> DensityPreviewSpec(
        mode = Density.Cozy,
        title = "Cozy",
        subtitle = "Roomy",
        visibleItems = 2,
        avatarDiameterDp = 11.5f,
        rowGapDp = 10.5f,
        bubblePadVerticalDp = 6.5f,
        bubblePadHorizontalDp = 9f,
        bubbleCornerDp = 8.5f,
        lineHeightDp = 3.8f,
        lineGapDp = 3.2f,
        framePaddingDp = 9f,
    )
}

/** One option in the chat message layout picker (Telegram-style Bubbles vs Slack-style Rows). */
@Immutable
data class ChatStyleOption(
    val bubbles: Boolean,
    val title: String,
    val subtitle: String,
    val testTag: String,
    val thumbnailTag: String,
    val thumbnailDescription: String,
)

val CHAT_STYLE_OPTIONS: List<ChatStyleOption> = listOf(
    ChatStyleOption(
        bubbles = true,
        title = "Bubbles",
        subtitle = "Telegram-style",
        testTag = "chat-layout-preset-bubbles",
        thumbnailTag = "chat-layout-thumbnail-bubbles",
        thumbnailDescription = "Telegram-style bubbles layout preview",
    ),
    ChatStyleOption(
        bubbles = false,
        title = "Rows",
        subtitle = "Slack-style",
        testTag = "chat-layout-preset-rows",
        thumbnailTag = "chat-layout-thumbnail-rows",
        thumbnailDescription = "Slack-style rows layout preview",
    ),
)

/** Schematic message item drawn inside [ChatPresetThumbnail]. */
@Immutable
data class PreviewMessageItem(
    val mine: Boolean,
    val contact: Boolean,
    val showAvatar: Boolean,
    val lineFractions: List<Float>,
)

/**
 * Sample conversation items for a thumbnail preview of [count] messages in
 * either Bubbles (Telegram-style) or Rows (Slack-style) layout.
 */
fun previewMessagesFor(bubbles: Boolean, count: Int): List<PreviewMessageItem> {
    val safeCount = count.coerceAtLeast(1)
    val template = if (bubbles) {
        listOf(
            PreviewMessageItem(mine = false, contact = false, showAvatar = true, lineFractions = listOf(0.82f, 0.52f)),
            PreviewMessageItem(mine = true, contact = false, showAvatar = false, lineFractions = listOf(0.70f)),
            PreviewMessageItem(mine = false, contact = true, showAvatar = true, lineFractions = listOf(0.76f)),
            PreviewMessageItem(mine = true, contact = false, showAvatar = false, lineFractions = listOf(0.62f)),
            PreviewMessageItem(mine = false, contact = false, showAvatar = true, lineFractions = listOf(0.68f)),
        )
    } else {
        listOf(
            PreviewMessageItem(mine = false, contact = false, showAvatar = true, lineFractions = listOf(0.86f, 0.56f)),
            PreviewMessageItem(mine = true, contact = false, showAvatar = true, lineFractions = listOf(0.78f)),
            PreviewMessageItem(mine = true, contact = false, showAvatar = false, lineFractions = listOf(0.64f)),
            PreviewMessageItem(mine = false, contact = true, showAvatar = true, lineFractions = listOf(0.82f)),
            PreviewMessageItem(mine = false, contact = false, showAvatar = true, lineFractions = listOf(0.72f)),
        )
    }
    return template.take(safeCount)
}

/**
 * Gmail-style visual preset picker for chat message layout (Bubbles / Telegram-style
 * vs Rows / Slack-style). Each card displays a live schematic thumbnail reflecting
 * the user's current theme, bubble colours, and active [density].
 */
@Composable
fun ChatLayoutPresetPicker(
    bubbles: Boolean,
    density: Density,
    onSelect: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(modifier = modifier.fillMaxWidth().selectableGroup()) {
        val sideBySide = maxWidth >= 280.dp
        if (sideBySide) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                CHAT_STYLE_OPTIONS.forEach { option ->
                    PresetPreviewCard(
                        title = option.title,
                        subtitle = option.subtitle,
                        selected = bubbles == option.bubbles,
                        onClick = { onSelect(option.bubbles) },
                        thumbnailHeight = 96.dp,
                        cardTag = option.testTag,
                        modifier = Modifier.weight(1f),
                    ) {
                        ChatPresetThumbnail(
                            bubbles = option.bubbles,
                            density = density,
                            description = option.thumbnailDescription,
                            modifier = Modifier.fillMaxSize().testTag(option.thumbnailTag),
                        )
                    }
                }
            }
        } else {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                CHAT_STYLE_OPTIONS.forEach { option ->
                    PresetPreviewCard(
                        title = option.title,
                        subtitle = option.subtitle,
                        selected = bubbles == option.bubbles,
                        onClick = { onSelect(option.bubbles) },
                        thumbnailHeight = 88.dp,
                        cardTag = option.testTag,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        ChatPresetThumbnail(
                            bubbles = option.bubbles,
                            density = density,
                            description = option.thumbnailDescription,
                            modifier = Modifier.fillMaxSize().testTag(option.thumbnailTag),
                        )
                    }
                }
            }
        }
    }
}

/**
 * Gmail-style visual preset picker for chat density (Compact, Comfortable / Default, Cozy).
 * Each card displays a miniature chat preview scaled to that preset's spacing, avatar size,
 * and message count, using the user's active [bubbles] layout style and theme colours.
 */
@Composable
fun DensityPresetPicker(
    selected: Density,
    bubbles: Boolean,
    onSelect: (Density) -> Unit,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(modifier = modifier.fillMaxWidth().selectableGroup()) {
        val sideBySide = maxWidth >= 310.dp
        if (sideBySide) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Density.entries.forEach { mode ->
                    val spec = densityPreviewSpec(mode)
                    val tagKey = mode.name.lowercase()
                    PresetPreviewCard(
                        title = spec.title,
                        subtitle = spec.subtitle,
                        selected = selected == mode,
                        onClick = { onSelect(mode) },
                        thumbnailHeight = 88.dp,
                        cardTag = "density-preset-$tagKey",
                        modifier = Modifier.weight(1f),
                    ) {
                        ChatPresetThumbnail(
                            bubbles = bubbles,
                            density = mode,
                            description = "${spec.title} density preview",
                            modifier = Modifier.fillMaxSize().testTag("density-thumbnail-$tagKey"),
                        )
                    }
                }
            }
        } else {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Density.entries.forEach { mode ->
                    val spec = densityPreviewSpec(mode)
                    val tagKey = mode.name.lowercase()
                    PresetPreviewCard(
                        title = spec.title,
                        subtitle = spec.subtitle,
                        selected = selected == mode,
                        onClick = { onSelect(mode) },
                        thumbnailHeight = 80.dp,
                        cardTag = "density-preset-$tagKey",
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        ChatPresetThumbnail(
                            bubbles = bubbles,
                            density = mode,
                            description = "${spec.title} density preview",
                            modifier = Modifier.fillMaxSize().testTag("density-thumbnail-$tagKey"),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PresetPreviewCard(
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
    thumbnailHeight: Dp,
    cardTag: String,
    modifier: Modifier = Modifier,
    thumbnail: @Composable () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val cardShape = MaterialTheme.shapes.medium
    val frameShape = MaterialTheme.shapes.small
    Surface(
        shape = cardShape,
        color = if (selected) scheme.primary.copy(alpha = 0.08f) else scheme.surface,
        border = BorderStroke(
            width = if (selected) 2.dp else 1.dp,
            color = if (selected) scheme.primary else scheme.outlineVariant,
        ),
        modifier = modifier
            .testTag(cardTag)
            .clip(cardShape)
            .selectable(
                selected = selected,
                onClick = onClick,
                role = Role.RadioButton,
            ),
    ) {
        Column(
            modifier = Modifier.padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(thumbnailHeight)
                    .clip(frameShape)
                    .background(scheme.surface)
                    .border(
                        width = 1.dp,
                        color = if (selected) scheme.primary.copy(alpha = 0.35f) else scheme.outlineVariant.copy(alpha = 0.6f),
                        shape = frameShape,
                    ),
            ) {
                thumbnail()
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                PresetRadioDot(selected = selected)
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        color = if (selected) MaterialTheme.accentInk else scheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun PresetRadioDot(selected: Boolean) {
    val scheme = MaterialTheme.colorScheme
    val ringColor = if (selected) scheme.primary else scheme.outline
    val fillColor = scheme.primary
    Canvas(modifier = Modifier.size(15.dp)) {
        val stroke = 1.6.dp.toPx()
        val radius = (size.minDimension - stroke) / 2f
        drawCircle(
            color = ringColor,
            radius = radius,
            style = Stroke(width = stroke),
        )
        if (selected) {
            drawCircle(
                color = fillColor,
                radius = radius * 0.54f,
            )
        }
    }
}

/**
 * Miniature schematic preview of a chat rendered in [bubbles] (Telegram-style
 * vs Slack-style) at [density]. Pulls colours from [MaterialTheme.colorScheme]
 * and [bubbleFill] so light/dark and custom themes are reflected live.
 */
@Composable
fun ChatPresetThumbnail(
    bubbles: Boolean,
    density: Density,
    description: String,
    modifier: Modifier = Modifier,
) {
    val spec = densityPreviewSpec(density)
    val items = previewMessagesFor(bubbles = bubbles, count = spec.visibleItems)
    val scheme = MaterialTheme.colorScheme
    val surfaceColor = scheme.surface
    val canvasWash = if (bubbles) scheme.surfaceContainerHighest.copy(alpha = 0.24f) else surfaceColor
    val mineFill = bubbleFill(BubbleKind.Mine)
    val contactFill = bubbleFill(BubbleKind.Contact)
    val theirsFill = bubbleFill(BubbleKind.Theirs)
    val mineInk = readableInk(mineFill, surfaceColor, scheme.onSurface)
    val contactInk = readableInk(contactFill, surfaceColor, scheme.onSurface)
    val theirsInk = readableInk(theirsFill, surfaceColor, scheme.onSurface)
    val avatarMine = scheme.primary.copy(alpha = 0.85f)
    val avatarContact = scheme.tertiary.copy(alpha = 0.82f)
    val avatarTheirs = scheme.secondary.copy(alpha = 0.78f)
    val rowHighlight = scheme.onSurface.copy(alpha = 0.045f)
    val nameInk = scheme.onSurface.copy(alpha = 0.78f)
    val bodyInk = scheme.onSurface.copy(alpha = 0.36f)
    val timeInk = scheme.onSurfaceVariant.copy(alpha = 0.45f)

    Canvas(
        modifier = modifier.semantics { contentDescription = description },
    ) {
        drawRect(color = canvasWash)

        val pad = spec.framePaddingDp.dp.toPx()
        val avatarD = spec.avatarDiameterDp.dp.toPx()
        val avatarGap = (spec.framePaddingDp * 0.65f).dp.toPx()
        val rowGap = spec.rowGapDp.dp.toPx()
        val lineH = spec.lineHeightDp.dp.toPx()
        val lineGap = spec.lineGapDp.dp.toPx()
        val lineCorner = CornerRadius(lineH / 2f, lineH / 2f)
        val innerW = (size.width - pad * 2f).coerceAtLeast(16f)

        var y = pad
        items.forEachIndexed { index, item ->
            if (y >= size.height - pad * 0.5f) return@forEachIndexed
            val avatarColor = when {
                item.mine -> avatarMine
                item.contact -> avatarContact
                else -> avatarTheirs
            }
            if (bubbles) {
                val bPadV = spec.bubblePadVerticalDp.dp.toPx()
                val bPadH = spec.bubblePadHorizontalDp.dp.toPx()
                val bCorner = spec.bubbleCornerDp.dp.toPx()
                val bTail = (bCorner * 0.32f).coerceAtLeast(1.5.dp.toPx())
                val fill = when {
                    item.mine -> mineFill
                    item.contact -> contactFill
                    else -> theirsFill
                }
                val ink = when {
                    item.mine -> mineInk
                    item.contact -> contactInk
                    else -> theirsInk
                }
                val maxBubbleW = (innerW - avatarD - avatarGap) * 0.84f
                val maxFrac = item.lineFractions.maxOrNull() ?: 0.7f
                val bubbleW = (maxBubbleW * maxFrac).coerceAtLeast(avatarD * 2.2f)
                val linesCount = item.lineFractions.size
                val contentH = linesCount * lineH + (linesCount - 1).coerceAtLeast(0) * lineGap
                val bubbleH = (contentH + bPadV * 2f).coerceAtLeast(avatarD)
                val bubbleLeft = if (item.mine) {
                    size.width - pad - bubbleW
                } else {
                    pad + avatarD + avatarGap
                }

                if (!item.mine && item.showAvatar) {
                    drawCircle(
                        color = avatarColor,
                        radius = avatarD / 2f,
                        center = Offset(pad + avatarD / 2f, y + avatarD / 2f),
                    )
                }

                val roundRect = RoundRect(
                    rect = Rect(bubbleLeft, y, bubbleLeft + bubbleW, y + bubbleH),
                    topLeft = CornerRadius(bCorner, bCorner),
                    topRight = CornerRadius(bCorner, bCorner),
                    bottomRight = CornerRadius(if (item.mine) bTail else bCorner, if (item.mine) bTail else bCorner),
                    bottomLeft = CornerRadius(if (item.mine) bCorner else bTail, if (item.mine) bCorner else bTail),
                )
                drawPath(
                    path = Path().apply { addRoundRect(roundRect) },
                    color = fill,
                )

                val textAreaW = (bubbleW - bPadH * 2f).coerceAtLeast(6f)
                var ly = y + bPadV
                item.lineFractions.forEachIndexed { li, frac ->
                    val w = when {
                        item.lineFractions.size == 1 -> textAreaW * 0.72f
                        li == 0 -> textAreaW * 0.92f
                        else -> (textAreaW * (frac / maxFrac)).coerceAtLeast(textAreaW * 0.40f)
                    }
                    drawRoundRect(
                        color = ink.copy(alpha = if (li == 0) 0.56f else 0.34f),
                        topLeft = Offset(bubbleLeft + bPadH, ly),
                        size = Size(w, lineH),
                        cornerRadius = lineCorner,
                    )
                    ly += lineH + lineGap
                }
                // Tiny timestamp mark tucked inside bottom-right of the bubble.
                val stampW = (textAreaW * 0.18f)
                    .coerceIn(3.dp.toPx(), 10.dp.toPx())
                    .coerceAtMost(textAreaW * 0.42f)
                val stampH = (lineH * 0.60f).coerceAtLeast(1.2.dp.toPx())
                drawRoundRect(
                    color = ink.copy(alpha = 0.30f),
                    topLeft = Offset(bubbleLeft + bubbleW - bPadH - stampW, y + bubbleH - bPadV * 0.55f - stampH * 0.5f),
                    size = Size(stampW, stampH),
                    cornerRadius = CornerRadius(stampH / 2f, stampH / 2f),
                )

                y += bubbleH + rowGap
            } else {
                // Slack-style Rows: every message left-aligned under a bold speaker name + timestamp.
                val headerH = if (item.showAvatar) lineH * 1.1f else 0f
                val bodyLinesH = item.lineFractions.size * lineH + (item.lineFractions.size - 1).coerceAtLeast(0) * lineGap
                val textBlockH = headerH + (if (item.showAvatar) lineGap else 0f) + bodyLinesH
                val rowH = maxOf(if (item.showAvatar) avatarD else lineH, textBlockH)
                val rowPadV = (rowGap * 0.25f).coerceAtLeast(1.dp.toPx())

                if (index == 1) {
                    drawRect(
                        color = rowHighlight,
                        topLeft = Offset(0f, y - rowPadV),
                        size = Size(size.width, rowH + rowPadV * 2f),
                    )
                }

                if (item.showAvatar) {
                    drawCircle(
                        color = avatarColor,
                        radius = avatarD / 2f,
                        center = Offset(pad + avatarD / 2f, y + avatarD / 2f),
                    )
                }

                val textLeft = pad + avatarD + avatarGap
                val textAreaW = (size.width - pad - textLeft).coerceAtLeast(10f)
                var ly = y
                if (item.showAvatar) {
                    val nameW = (textAreaW * if (item.mine) 0.28f else 0.36f).coerceAtLeast(10.dp.toPx())
                    val stampW = (textAreaW * 0.15f).coerceAtLeast(5.dp.toPx())
                    drawRoundRect(
                        color = nameInk,
                        topLeft = Offset(textLeft, ly),
                        size = Size(nameW, headerH),
                        cornerRadius = lineCorner,
                    )
                    drawRoundRect(
                        color = timeInk,
                        topLeft = Offset(textLeft + nameW + 3.dp.toPx(), ly + headerH * 0.15f),
                        size = Size(stampW.coerceAtMost((textAreaW - nameW - 3.dp.toPx()).coerceAtLeast(0f)), headerH * 0.72f),
                        cornerRadius = lineCorner,
                    )
                    ly += headerH + lineGap
                }
                item.lineFractions.forEach { frac ->
                    drawRoundRect(
                        color = bodyInk,
                        topLeft = Offset(textLeft, ly),
                        size = Size(textAreaW * frac, lineH),
                        cornerRadius = lineCorner,
                    )
                    ly += lineH + lineGap
                }

                val stepGap = if (item.showAvatar) rowGap else (rowGap * 0.45f)
                y += rowH + stepGap
            }
        }
    }
}
