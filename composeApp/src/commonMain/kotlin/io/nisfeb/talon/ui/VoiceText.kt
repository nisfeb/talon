package io.nisfeb.talon.ui

/*
 * Text made sayable by Talon's built-in Piper voice, which knows only the
 * words in its pronunciation dictionary and skips any other in silence.
 * Numbers become words, a name in code (camelCase, snake_case, a path)
 * becomes its parts, a possessive its plain word, and a word still unknown
 * is spelled out, so nothing is dropped. Ported from Reins.
 */

private val ONES = listOf(
    "zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten",
    "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen",
)
private val TENS = listOf("", "", "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety")
private val SCALES = listOf(
    1_000_000_000_000L to "trillion",
    1_000_000_000L to "billion",
    1_000_000L to "million",
    1_000L to "thousand",
)
private val DIGITS = Regex("[0-9]+")

/** [n] in words: 1234 is "one thousand two hundred thirty four". */
fun numberWords(n: Long): String {
    if (n < 0) return "minus " + numberWords(-n)
    if (n < 20) return ONES[n.toInt()]
    if (n < 100) return TENS[(n / 10).toInt()] + if (n % 10 != 0L) " " + ONES[(n % 10).toInt()] else ""
    if (n < 1000) return ONES[(n / 100).toInt()] + " hundred" + if (n % 100 != 0L) " " + numberWords(n % 100) else ""
    for ((size, name) in SCALES) if (n >= size) {
        return numberWords(n / size) + " $name" + if (n % size != 0L) " " + numberWords(n % size) else ""
    }
    return ONES[0]
}

/** A run of digits in words: a long one (an id, a hash) digit by digit. */
private fun digitsWords(d: String): String {
    val t = d.trimStart('0')
    return when {
        t.isEmpty() -> "zero"
        d.length > 1 && d.startsWith('0') || d.length > 9 -> d.map { ONES[it - '0'] }.joinToString(" ")
        else -> numberWords(t.toLong())
    }
}

private val ORDINAL_ENDS = mapOf(
    "one" to "first", "two" to "second", "three" to "third", "five" to "fifth", "eight" to "eighth",
    "nine" to "ninth", "twelve" to "twelfth",
)

private fun ordinal(words: String): String {
    val last = words.substringAfterLast(' ')
    val head = words.dropLast(last.length)
    val end = ORDINAL_ENDS[last] ?: if (last.endsWith("y")) last.dropLast(1) + "ieth" else last + "th"
    return head + end
}

private val SYMBOLS = mapOf('%' to "percent", '&' to "and", '+' to "plus", '=' to "equals", '#' to "number", '@' to "at", '~' to "")
private val CAMEL = Regex("(?<=[a-z])(?=[A-Z])|(?<=[A-Z])(?=[A-Z][a-z])|(?<=[A-Za-z])(?=[0-9])|(?<=[0-9])(?=[A-Za-z])")
private val PIECES = Regex("[^A-Za-z0-9']+")
private val EDGE = Regex("^([^A-Za-z0-9]*)(.*?)([^A-Za-z0-9]*)$")
private val NUMBER = Regex("[0-9]+(\\.[0-9]+)*")
private val ORDINAL = Regex("([0-9]+)(st|nd|rd|th)", RegexOption.IGNORE_CASE)

/**
 * [text] as words the voice knows ([known] answers for a lower-case
 * word), keeping the punctuation that shapes how it is said. Each word
 * it had to spell out letter by letter is passed to [spelled].
 */
fun voiceText(text: String, spelled: (String) -> Unit = {}, known: (String) -> Boolean): String {
    val k: (String) -> Boolean = known
    return text.split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ") { token(it, k, spelled) }.trim()
}

private fun token(t: String, known: (String) -> Boolean, spelled: (String) -> Unit): String {
    val m = EDGE.matchEntire(t) ?: return t
    val (lead, core, trail) = m.destructured
    if (core.isEmpty()) return symbolsOnly(t)
    val before = lead.mapNotNull { SYMBOLS[it]?.takeIf { s -> s.isNotEmpty() } }.joinToString(" ")
    val after = trail.mapNotNull { if (it == '%') "percent" else null }.joinToString(" ")
    val pause = trail.filter { it in ".,!?;:" }.take(1)
    val said = word(core, known, spelled)
    return listOf(before, said, after).filter { it.isNotEmpty() }.joinToString(" ") + pause
}

private fun symbolsOnly(t: String): String =
    t.mapNotNull { SYMBOLS[it]?.takeIf { s -> s.isNotEmpty() } }.joinToString(" ")

private fun word(said: String, known: (String) -> Boolean, spelled: (String) -> Unit): String {
    var w = said
    var lower = w.lowercase()
    if (known(lower)) return w
    // Possessive: "session's" said as "sessions" sounds the same.
    if (lower.endsWith("'s")) {
        val base = lower.dropLast(2)
        if (known(base + "s")) return base + "s"
        if (known(base)) return base
        w = w.dropLast(2)
        lower = base
    }
    ORDINAL.matchEntire(w)?.let { return ordinal(digitsWords(it.groupValues[1])) }
    // 3.5 or a version like 1.8.58
    if (NUMBER.matches(w)) return w.split('.').joinToString(" point ") { digitsWords(it) }
    val parts = w.split(PIECES).flatMap { it.split(CAMEL) }.map { it.trim('\'') }.filter { it.isNotEmpty() }
    if (parts.size == 1 && parts[0] == w) return part(w, known, spelled)
    return parts.joinToString(" ") { part(it, known, spelled) }
}

/** One plain piece not in the dictionary: two known words joined, else spelled out. */
private fun part(p: String, known: (String) -> Boolean, spelled: (String) -> Unit): String {
    val lower = p.lowercase()
    if (known(lower)) return lower
    if (DIGITS.matches(p)) return digitsWords(p)
    for (i in 3..lower.length - 3) {
        val a = lower.substring(0, i)
        val b = lower.substring(i)
        if (known(a) && known(b)) return "$a $b"
    }
    // A short token (<=3 chars) is typically an initialism, said as letters on purpose.
    if (lower.length > 3) spelled(lower)
    return lower.filter { it.isLetterOrDigit() }
        .map { if (it.isDigit()) ONES[it - '0'] else it.toString() }
        .joinToString(" ")
}

/** [text] in sentences for the voice to make one at a time, a long one cut at words. */
fun voiceSentences(text: String, max: Int = 240): List<String> =
    text.split(Regex("(?<=[.!?;:])\\s+")).filter { it.isNotBlank() }.flatMap { speechChunks(it, max) }
