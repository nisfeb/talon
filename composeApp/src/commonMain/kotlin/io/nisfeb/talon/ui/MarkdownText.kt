package io.nisfeb.talon.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp

/**
 * Tiny Markdown renderer for assistant output — just enough to make
 * answers readable: fenced code blocks (styled like chat's
 * [StoryRenderer] code, monospace on a surface), inline `code`, **bold**,
 * *italic*, `[label](url)` links, `#` headers, and `- ` bullet lists.
 * Deliberately not a full CommonMark implementation (no nested lists, no
 * tables, no reference links) — the assistant rarely needs more, and a
 * real parser would be a dependency we don't want.
 */
internal sealed interface MdBlock {
    data class Code(val text: String, val lang: String = "") : MdBlock
    data class Heading(val level: Int, val text: String) : MdBlock
    data class Bullet(val text: String) : MdBlock
    data class Ordered(val number: Int, val text: String) : MdBlock
    data class Paragraph(val text: String) : MdBlock
}

/** Split Markdown source into block-level elements. Pure. */
/** `1. item` / `12) item` — the number is kept, not renumbered. */
private val ORDERED_ITEM = Regex("""^(\d{1,9})[.)]\s+(.*)$""")

internal fun parseMarkdownBlocks(src: String): List<MdBlock> {
    val out = ArrayList<MdBlock>()
    val lines = src.replace("\r\n", "\n").split("\n")
    val para = StringBuilder()
    fun flushPara() {
        val t = para.toString().trim()
        if (t.isNotEmpty()) out.add(MdBlock.Paragraph(t))
        para.setLength(0)
    }
    var i = 0
    while (i < lines.size) {
        val line = lines[i]
        val trimmed = line.trimStart()
        when {
            trimmed.startsWith("```") -> {
                flushPara()
                val lang = trimmed.removePrefix("```").trim().substringBefore(' ')
                val sb = StringBuilder()
                i++
                while (i < lines.size && !lines[i].trimStart().startsWith("```")) {
                    sb.append(lines[i]).append('\n')
                    i++
                }
                if (i < lines.size) i++ // consume the closing fence
                out.add(MdBlock.Code(sb.toString().trimEnd('\n'), lang))
                continue
            }
            trimmed.startsWith("#") -> {
                flushPara()
                val level = trimmed.takeWhile { it == '#' }.length
                out.add(MdBlock.Heading(level.coerceIn(1, 6), trimmed.dropWhile { it == '#' }.trim()))
            }
            trimmed.startsWith("- ") || trimmed.startsWith("* ") -> {
                flushPara()
                out.add(MdBlock.Bullet(trimmed.drop(2).trim()))
            }
            // Ordered items. Without this they fell through to the
            // paragraph branch, which joins consecutive lines with
            // spaces — a numbered list collapsed into one run-on line.
            ORDERED_ITEM.matchEntire(trimmed) != null -> {
                flushPara()
                val m = ORDERED_ITEM.matchEntire(trimmed)!!
                out.add(
                    MdBlock.Ordered(
                        number = m.groupValues[1].toIntOrNull() ?: 1,
                        text = m.groupValues[2].trim(),
                    ),
                )
            }
            trimmed.isBlank() -> flushPara()
            else -> {
                if (para.isNotEmpty()) para.append(' ')
                para.append(line.trim())
            }
        }
        i++
    }
    flushPara()
    return out
}

/** Inline `code`, **bold**, *italic* and `[label](url)` within one block. */
internal fun inlineAnnotated(text: String, codeBg: Color, linkColor: Color? = null): AnnotatedString = buildAnnotatedString {
    var i = 0
    while (i < text.length) {
        when {
            text.startsWith("**", i) -> {
                val end = text.indexOf("**", i + 2)
                if (end == -1) {
                    append(text.substring(i)); i = text.length
                } else {
                    withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(text.substring(i + 2, end)) }
                    i = end + 2
                }
            }
            text[i] == '*' -> {
                // Single `*`: italic, but only when the stars hug the text
                // (CommonMark flanking): `*word*` italicizes; the bare stars
                // in `2 * 3 * 4` stay literal. The `**` case is matched
                // above, so a lone star here never sees another adjacent.
                val end = text.indexOf('*', i + 1)
                val opens = end > i + 1 &&
                    !text[i + 1].isWhitespace() && !text[end - 1].isWhitespace()
                if (!opens) {
                    append(text[i]); i++
                } else {
                    withStyle(SpanStyle(fontStyle = FontStyle.Italic)) {
                        append(text.substring(i + 1, end))
                    }
                    i = end + 1
                }
            }
            text[i] == '`' -> {
                val end = text.indexOf('`', i + 1)
                if (end == -1) {
                    append(text.substring(i)); i = text.length
                } else {
                    withStyle(SpanStyle(fontFamily = FontFamily.Monospace, background = codeBg)) {
                        append(text.substring(i + 1, end))
                    }
                    i = end + 1
                }
            }
            text[i] == '[' -> {
                // `[label](url)` — the shape the assistant cites sources in.
                // The label ends at the ']' that BALANCES this '[' (labels
                // like `[[1]]` nest brackets), and it must be immediately
                // followed by '(' — otherwise a bare `[1]` earlier in the
                // line would swallow everything up to a later real link.
                var depth = 1
                var close = -1
                var j = i + 1
                while (j < text.length) {
                    when (text[j]) {
                        '[' -> depth++
                        ']' -> { depth--; if (depth == 0) { close = j; break } }
                    }
                    j++
                }
                val isLink = close != -1 && text.startsWith("](", close)
                val end = if (isLink) text.indexOf(')', close + 2) else -1
                if (end == -1) {
                    append(text[i]); i++
                } else {
                    withLink(
                        LinkAnnotation.Url(
                            url = text.substring(close + 2, end),
                            styles = TextLinkStyles(style = linkSpan(linkColor)),
                        ),
                    ) { append(text.substring(i + 1, close)) }
                    i = end + 1
                }
            }
            else -> {
                append(text[i]); i++
            }
        }
    }
}

@Composable
fun MarkdownText(text: String, modifier: Modifier = Modifier) {
    val blocks = remember(text) { parseMarkdownBlocks(text) }
    val codeBg = MaterialTheme.colorScheme.surfaceVariant
    val linkColor = io.nisfeb.talon.ui.theme.LocalLinkColor.current
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        blocks.forEach { block ->
            when (block) {
                is MdBlock.Code -> Surface(color = codeBg, shape = RoundedCornerShape(8.dp)) {
                    Text(
                        block.text,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    )
                }
                is MdBlock.Heading -> Text(
                    inlineAnnotated(block.text, codeBg, linkColor),
                    style = when (block.level) {
                        1 -> MaterialTheme.typography.titleMedium
                        2 -> MaterialTheme.typography.titleSmall
                        else -> MaterialTheme.typography.bodyLarge
                    },
                    fontWeight = FontWeight.Bold,
                )
                is MdBlock.Bullet -> Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("•", style = MaterialTheme.typography.bodyLarge)
                    Text(inlineAnnotated(block.text, codeBg, linkColor), style = MaterialTheme.typography.bodyLarge)
                }
                is MdBlock.Ordered -> Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    // Author's own number, so "3." after a break still
                    // reads as 3 rather than being renumbered.
                    Text("${block.number}.", style = MaterialTheme.typography.bodyLarge)
                    Text(inlineAnnotated(block.text, codeBg, linkColor), style = MaterialTheme.typography.bodyLarge)
                }
                is MdBlock.Paragraph -> Text(
                    inlineAnnotated(block.text, codeBg, linkColor),
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
        }
    }
}
