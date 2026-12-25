package io.nisfeb.talon.urbit

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Lightweight markdown → Tlon inline-span converter. Handles the chunks
 * that show up in real-world chat (**bold**, *italic* / _italic_,
 * `code`, [label](url), ~patp) without pulling in a full markdown
 * parser. Anything we don't recognize passes through as plain text so
 * no content is ever lost.
 *
 * Returns a list of inline spans suitable for plugging into a Story
 * verse's `inline` array.
 */
object Markdown {

    /** Parse one line/paragraph into inline spans. */
    fun parseInlines(text: String): JsonArray = buildJsonArray {
        val tokens = tokenize(text)
        tokens.forEach { add(emit(it)) }
    }

    private fun emit(token: Token): JsonElement = when (token) {
        is Token.Plain -> JsonPrimitive(token.text)
        is Token.Bold -> buildJsonObject {
            put("bold", buildJsonArray { token.inner.forEach { add(emit(it)) } })
        }
        is Token.Italic -> buildJsonObject {
            put("italics", buildJsonArray { token.inner.forEach { add(emit(it)) } })
        }
        is Token.Strike -> buildJsonObject {
            put("strike", buildJsonArray { token.inner.forEach { add(emit(it)) } })
        }
        is Token.Code -> buildJsonObject { put("code", token.text) }
        is Token.Link -> buildJsonObject {
            put("link", buildJsonObject {
                put("href", token.href)
                put("content", token.label)
            })
        }
        is Token.Ship -> buildJsonObject { put("ship", token.patp) }
    }

    // ───────── tokenizer ─────────

    private sealed interface Token {
        data class Plain(val text: String) : Token
        data class Bold(val inner: List<Token>) : Token
        data class Italic(val inner: List<Token>) : Token
        data class Strike(val inner: List<Token>) : Token
        data class Code(val text: String) : Token
        data class Link(val label: String, val href: String) : Token
        data class Ship(val patp: String) : Token
    }

    /** Characters a backslash makes literal, both here and in
     *  [RawMarkdown]'s escaping. */
    const val ESCAPABLE = "\\`*_~[]()#>+-!"

    /** Whether the backslash at [at] opens a line that goes on "1. " or "1) ", as [RawMarkdown.escape] writes one. */
    private fun numberedLineAt(text: String, at: Int): Boolean {
        var b = at - 1
        while (b >= 0 && text[b] != '\n') { if (!text[b].isWhitespace()) return false; b-- }
        var d = at + 1
        while (d < text.length && text[d].isDigit()) d++
        return d > at + 1 && d + 1 < text.length && (text[d] == '.' || text[d] == ')') && text[d + 1] == ' '
    }

    private fun tokenize(text: String): List<Token> {
        val out = mutableListOf<Token>()
        var i = 0
        val len = text.length
        val plain = StringBuilder()

        fun flushPlain() {
            if (plain.isNotEmpty()) {
                out.add(Token.Plain(plain.toString()))
                plain.clear()
            }
        }

        while (i < len) {
            val c = text[i]
            // Backslash escape: the next markdown-significant character
            // is literal. RawMarkdown writes these so an edited or
            // copied message keeps its `*`, `_`, `~ship` and `[x](y)`
            // as text instead of re-parsing them as markup.
            if (c == '\\' && i + 1 < len && text[i + 1] in ESCAPABLE) {
                plain.append(text[i + 1])
                i += 2
                continue
            }

            // The same before a line that starts like a numbered list:
            // RawMarkdown writes "\1. " so a paragraph stays one. Only
            // there, so a backslash before a digit elsewhere is kept.
            // Left in, an edited message came back as "\1. yeah".
            if (c == '\\' && numberedLineAt(text, i)) {
                i += 1
                continue
            }

            // Inline code: `text`
            if (c == '`') {
                val end = text.indexOf('`', i + 1)
                if (end > i) {
                    flushPlain()
                    out.add(Token.Code(text.substring(i + 1, end)))
                    i = end + 1
                    continue
                }
            }

            // Bare URL autolink: http(s)://… or urb://… — matches at word
            // boundaries so we don't glom onto adjacent punctuation.
            // The Markdown `[label](url)` path above takes precedence
            // because that branch runs first. urb:// must be handled here
            // (before the ~patp branch below) or the `~ship` inside a
            // `urb://~ship/path` link gets split out as a mention.
            if ((c == 'h' || c == 'H' || c == 'u' || c == 'U') && looksLikeUrlStart(text, i)) {
                val end = urlEndAt(text, i)
                if (end > i) {
                    flushPlain()
                    val url = text.substring(i, end)
                    out.add(Token.Link(label = url, href = url))
                    i = end
                    continue
                }
            }

            // Furum's f/~host/board shorthand stays text, whole: its ~host
            // made a mention below, which notified the host of a board it
            // hosts. No other client knows it as a link, so it goes out
            // as text and Talon links it when it is shown.
            if (c == 'f') {
                val end = FurumLink.shorthandAt(text, i)
                if (end != null) {
                    plain.append(text, i, end)
                    i = end
                    continue
                }
            }

            // A comet's full word name, typed or pasted as the name reads
            // everywhere else, is a mention of that comet, as its @p is.
            // Full only, ten words or more: its checksum is four bits, so
            // a short dotted phrase would name some near-empty comet by
            // chance one time in sixteen.
            if (c == '.' && (i == 0 || text[i - 1].isWhitespace())) {
                val nym = FULL_NYM.matchAt(text, i)
                val end = nym?.let { it.range.last + 1 }
                val after = end?.let { text.getOrNull(it) }
                val bounded = after == null || !(after.isLetter() || (after == '.' && text.getOrNull(end + 1)?.isLetter() == true))
                val ship = if (nym != null && bounded) io.nisfeb.talon.ui.Mnemonym.shipForNym(nym.value) else null
                if (ship != null && end != null) {
                    flushPlain()
                    out.add(Token.Ship(ship))
                    i = end
                    continue
                }
            }

            // Link: [label](url)
            if (c == '[') {
                val closeBracket = text.indexOf(']', i + 1)
                if (closeBracket > i && closeBracket + 1 < len && text[closeBracket + 1] == '(') {
                    val closeParen = text.indexOf(')', closeBracket + 2)
                    if (closeParen > closeBracket + 1) {
                        val label = text.substring(i + 1, closeBracket)
                        val href = text.substring(closeBracket + 2, closeParen)
                        flushPlain()
                        out.add(Token.Link(label = label, href = href))
                        i = closeParen + 1
                        continue
                    }
                }
            }

            // Bold: **text** (greedy match closing **)
            if (c == '*' && i + 1 < len && text[i + 1] == '*') {
                val end = text.indexOf("**", i + 2)
                if (end > i + 1) {
                    flushPlain()
                    out.add(Token.Bold(tokenize(text.substring(i + 2, end))))
                    i = end + 2
                    continue
                }
            }

            // Italic: *text* or _text_. The marks hug what they mark, as
            // everywhere else: "2 * 3 * 4" and "*.txt and *.md" went out in
            // italics with their asterisks eaten, and no reader could tell.
            if ((c == '*' || c == '_') && i + 1 < len && text[i + 1] != c && !text[i + 1].isWhitespace() &&
                !(c == '_' && isWordChar(text.getOrNull(i - 1)))
            ) {
                val end = text.indexOf(c, i + 1)
                if (end > i && !text[end - 1].isWhitespace() && !isWordChar(text.getOrNull(end + 1))) {
                    flushPlain()
                    out.add(Token.Italic(tokenize(text.substring(i + 1, end))))
                    i = end + 1
                    continue
                }
            }

            // Strikethrough: ~~text~~
            if (c == '~' && i + 1 < len && text[i + 1] == '~') {
                val end = text.indexOf("~~", i + 2)
                if (end > i + 1) {
                    flushPlain()
                    out.add(Token.Strike(tokenize(text.substring(i + 2, end))))
                    i = end + 2
                    continue
                }
            }

            // ~patp mention — reuse the shared regex for consistency.
            if (c == '~' && (i == 0 || !isPatpChar(text[i - 1]))) {
                val rest = text.substring(i)
                val match = PATP_REGEX.find(rest)
                if (match != null && match.range.first == 0) {
                    val end = i + match.range.last + 1
                    val after = text.getOrNull(end)
                    // Only a real ship becomes a mention. The ship's own
                    // parser rejects a shape-alike like `~wisper`, and
                    // with it the whole message.
                    if ((after == null || !isPatpChar(after)) && isValidPatp(match.value)) {
                        flushPlain()
                        out.add(Token.Ship(match.value))
                        i = end
                        continue
                    }
                }
            }

            plain.append(c)
            i++
        }
        flushPlain()
        return out
    }

    private fun isWordChar(c: Char?): Boolean =
        c != null && (c.isLetterOrDigit() || c == '_')

    private fun isPatpChar(c: Char): Boolean =
        c.isLetterOrDigit() || c == '-'

    /**
     * True if `text` at `i` begins with `http://`, `https://`, or `urb://`
     * (Urbit gemtext links, e.g. from Lattice) and is positioned at a word
     * boundary (so "foohttp://..." doesn't match).
     */
    private fun looksLikeUrlStart(text: String, i: Int): Boolean {
        if (i > 0 && isWordChar(text[i - 1])) return false
        return text.regionMatches(i, "http://", 0, 7, ignoreCase = true) ||
            text.regionMatches(i, "https://", 0, 8, ignoreCase = true) ||
            text.regionMatches(i, "urb://", 0, 6, ignoreCase = true)
    }

    /**
     * Return the exclusive end index of the URL that starts at `i`.
     * Consumes printable non-whitespace characters, then trims trailing
     * sentence punctuation that most URLs don't actually end with.
     */
    private fun urlEndAt(text: String, i: Int): Int {
        var end = i
        while (end < text.length) {
            val ch = text[end]
            if (ch.isWhitespace()) break
            // Fence the URL on wrapping characters that shouldn't be
            // part of it — they're almost always chat syntax or
            // enclosing brackets, not URL payload.
            if (ch == '<' || ch == '>' || ch == '"' || ch == '`') break
            end++
        }
        // Strip common trailing punctuation. Parens are balanced (Tlon
        // and Wikipedia-style URLs do have parens, so only strip an
        // unbalanced close paren).
        while (end > i) {
            val last = text[end - 1]
            val trim = last in setOf('.', ',', ';', ':', '!', '?', ']')
            val unbalancedParen = last == ')' &&
                text.substring(i, end).count { it == '(' } <
                    text.substring(i, end).count { it == ')' }
            if (trim || unbalancedParen) end-- else break
        }
        return end
    }
}

/** A comet's full word name: one or two dots, then ten to twelve words. */
private val FULL_NYM = Regex("""\.{1,2}[a-z]+(?:\.[a-z]+){9,11}""")
