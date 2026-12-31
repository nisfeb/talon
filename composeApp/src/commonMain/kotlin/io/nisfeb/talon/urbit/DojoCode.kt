package io.nisfeb.talon.urbit

import androidx.compose.ui.text.AnnotatedString

/** A posted `|install ~ship %desk`, as it is run. */
private val INSTALL = Regex("""\|install\s+(~[a-z-]+)\s+%([a-z][a-z0-9-]*)(?:,\s*=local\s+%([a-z][a-z0-9-]*))?""")

/** A line only dojo reads: `|commit %x`, `+code`, `:app|do`, `-thread`, `=a 5`. A rune (`|=`, `=/`) has no letter there. */
private val COMMAND = Regex("""^[|+:=-][a-z]""")

/** The prompt a command is pasted with: `> ` or `~zod:dojo> `. */
private val PROMPT = Regex("""^(?:~[a-z-]+:[^\s>]*>|> ) *""")

/** The languages a dojo command or Hoon is posted as; "text" is what Talon writes for a block with none named. */
private val DOJO_LANGS = setOf("", "hoon", "dojo", "urbit", "text", "plaintext")

/**
 * What [part] would run in dojo, one command each in order, and nothing
 * for a part that holds none: a code block that is Hoon or names no
 * language, or an install command in the words of a message.
 */
fun dojoCommands(part: StoryPart): List<String> = when (part) {
    is StoryPart.Code ->
        if (part.lang.orEmpty().trim().lowercase() in DOJO_LANGS) codeCommands(part.code) else installCommands(part.code)
    is StoryPart.Text -> installCommands(part.text.withShips())
    else -> emptyList()
}

/** Every `|install` in [text] of a real ship's desk. */
fun installCommands(text: String): List<String> = INSTALL.findAll(text)
    .filter { isValidPatp(it.groupValues[1]) }
    .map { m ->
        val (ship, desk, local) = m.destructured
        "|install $ship %$desk" + if (local.isEmpty()) "" else ", =local %$local"
    }
    .distinct().toList()

/** The ship and desk [command] installs, or null when it is not an install. */
fun installOf(command: String): Pair<String, String>? =
    INSTALL.matchAt(command, 0)?.let { it.groupValues[1] to it.groupValues[2] }

/**
 * A code block as dojo takes it. Dojo refuses a leading space and a
 * comment line before or after the code, and takes one command at a time,
 * so a list of commands is split; Hoon goes whole. Pasted with prompts,
 * only the prompted lines are commands: the rest is what they printed.
 */
fun codeCommands(code: String): List<String> {
    // Marks that reorder or hide text: what is confirmed must be what runs.
    val text = code.replace("\r\n", "\n")
    if (text.any(::hidesText)) return emptyList()
    val lines = text.trimIndent().lines()
    val prompted = lines.mapNotNull { l -> PROMPT.matchAt(l, 0)?.let { l.substring(it.range.last + 1) } }
    if (prompted.isNotEmpty()) return prompted.map { it.trim() }.filterNot(::saysNothing)
    val body = lines.dropWhile(::saysNothing).dropLastWhile(::saysNothing)
    if (body.isEmpty()) return emptyList()
    if (!COMMAND.containsMatchIn(body.first())) return listOf(body.joinToString("\n").trim())
    val out = mutableListOf<MutableList<String>>()
    // A line that is no command of its own is the rest of the one above.
    for (l in body) if (COMMAND.containsMatchIn(l)) out += mutableListOf(l) else out.last() += l
    return out.map { c -> c.dropLastWhile(::saysNothing).joinToString("\n").trim() }
}

private fun saysNothing(line: String) = line.isBlank() || line.trimStart().startsWith("::")

/** Unicode's invisible marks and line breaks of other kinds; \uDB40 starts its hidden "tag" letters. */
private fun hidesText(c: Char) = c == '\uDB40' || c != '\n' && c != '\t' && c.category in HIDDEN

private val HIDDEN = setOf(CharCategory.CONTROL, CharCategory.FORMAT, CharCategory.LINE_SEPARATOR, CharCategory.PARAGRAPH_SEPARATOR)

/** The words as posted: a mention is drawn as the reader's name for the ship, and is the ship again here. */
private fun AnnotatedString.withShips(): String {
    val out = StringBuilder(text)
    getStringAnnotations(MENTION_TAG, 0, length).sortedByDescending { it.start }
        .forEach { out.deleteRange(it.start, it.end).insert(it.start, it.item) }
    return out.toString()
}
