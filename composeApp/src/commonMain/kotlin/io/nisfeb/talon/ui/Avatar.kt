package io.nisfeb.talon.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage

/**
 * Circular avatar. Renders the image at `url` if it looks like an http
 * URL; otherwise falls back to a monogram tile whose background tint
 * is derived from the label so the same ship always gets the same
 * color.
 */
@Composable
fun Avatar(
    label: String,
    url: String?,
    size: Dp = 36.dp,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    colorHex: String? = null,
) {
    // A request's pictures are not fetched ([LocalGuardedContent]): the monogram.
    val isHttp = !LocalGuardedContent.current && url?.let { it.startsWith("http://") || it.startsWith("https://") } == true
    // A bare @p is a ship the caller had no name for: draw the name the
    // reader sees for it everywhere else, so a ship's tile is one tile.
    // A comet was "RI" (its words) in a chat and "LM" (its @p) on its
    // profile, in two colours. Before any contacts are read the resolver
    // hands the @p back; a comet's words need nothing read.
    val name = if (!label.startsWith("~")) label
    else ShipNames.resolve(label).takeUnless { it == label } ?: Mnemonym.display(label) ?: label
    val tint = remember(name, colorHex) { colorHex?.let(::parseHexColor) ?: colorForLabel(name) }
    val mono = remember(name) { monogramFor(name) }

    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(tint)
            .let { if (onClick != null) it.clickable(onClick = onClick) else it },
        contentAlignment = Alignment.Center,
    ) {
        if (isHttp) {
            AsyncImage(
                model = url,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                filterQuality = FilterQuality.High,
                modifier = Modifier.size(size).clip(CircleShape),
            )
        } else {
            Text(
                mono,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontWeight = FontWeight.Bold,
                    fontSize = monogramSp(size, LocalDensity.current.fontScale).sp,
                    // Clear labelMedium's fixed 16.sp lineHeight so large avatars (up to 96.dp) don't clip the monogram.
                    lineHeight = androidx.compose.ui.unit.TextUnit.Unspecified,
                    color = Color.White,
                ),
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

/**
 * The monogram's size in sp: 40% of the tile, shrinking with a small
 * text size but never growing past that. The tile is in dp and sp grows
 * with the text size, so at a large one the letters spilled out of the
 * circle (sneagan, 2026-10-08).
 */
internal fun monogramSp(size: Dp, fontScale: Float): Float = size.value * 0.4f * minOf(1f, 1f / fontScale)

private fun monogramFor(label: String): String {
    // trimStart('.') — mnemonym fallback names are dot-joined words
    // (".accept.engulf.relents"): use the words for the monogram, not
    // the leading dot.
    val cleaned = label.removePrefix("~").removePrefix("#").trimStart('.').trim()
    if (cleaned.isEmpty()) return "?"
    // "Bob (~fidzod-fidfes)" read as "B(" and an emoji nickname split
    // its surrogate pair into tofu: drop leading punctuation from each
    // word and take whole glyphs.
    val parts = cleaned.split('-', ' ', '_', '.')
        .map { it.trimStart { c -> !c.isLetterOrDigit() && c.code < 0x2000 } }
        .filter { it.isNotEmpty() }
    return when (parts.size) {
        0 -> firstGlyph(cleaned).uppercase()
        1 -> parts[0].let { firstGlyph(it) + firstGlyph(it.drop(firstGlyph(it).length)) }.uppercase()
        else -> (firstGlyph(parts[0]) + firstGlyph(parts[1])).uppercase()
    }
}

/** First user-visible character, keeping a surrogate pair together. */
private fun firstGlyph(s: String): String =
    if (s.length >= 2 && s[0].isHighSurrogate()) s.take(2) else s.take(1)

private val AVATAR_PALETTE = listOf(
    Color(0xFF6B4AE0), Color(0xFF3D7AED), Color(0xFF1AA2C6),
    Color(0xFF12A183), Color(0xFF4FA84C), Color(0xFFBC923A),
    Color(0xFFCE6A32), Color(0xFFD74C4C), Color(0xFFC94FA3),
    Color(0xFF8E4FCE),
)

internal fun colorForLabel(label: String): Color {
    var hash = 0
    for (c in label) hash = hash * 31 + c.code
    val idx = ((hash % AVATAR_PALETTE.size) + AVATAR_PALETTE.size) % AVATAR_PALETTE.size
    return AVATAR_PALETTE[idx]
}

/** Parses `#RRGGBB` into a Compose Color, or null if malformed. */
internal fun parseHexColor(hex: String): Color? {
    val trimmed = hex.trim().removePrefix("#")
    if (trimmed.length != 6) return null
    val r = trimmed.substring(0, 2).toIntOrNull(16) ?: return null
    val g = trimmed.substring(2, 4).toIntOrNull(16) ?: return null
    val b = trimmed.substring(4, 6).toIntOrNull(16) ?: return null
    return Color(red = r, green = g, blue = b)
}
