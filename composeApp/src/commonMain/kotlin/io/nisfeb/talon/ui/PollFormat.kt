package io.nisfeb.talon.ui

/**
 * `/poll <question> | <opt1> | <opt2> | ...`
 *
 * Encodes a poll into a chat message body with a machine-readable tag.
 * Votes are expressed as reactions using keycap-digit emojis — no new
 * agent state; reactions are already synced and counted.
 *
 * Mirrors yap/ui/src/util/poll.ts.
 */
data class Poll(val question: String, val options: List<String>)

/** Keycap-digit emojis used as vote reactions. Index matches option index. */
val VOTE_EMOJIS: List<String> = listOf(
    "1️⃣", "2️⃣", "3️⃣", "4️⃣", "5️⃣",
    "6️⃣", "7️⃣", "8️⃣", "9️⃣", "🔟",
)

const val MAX_POLL_OPTIONS: Int = 10

/** [VOTE_EMOJIS] as reactions are stored: normalized, so without the U+FE0F most of them carry. */
private val VOTE_KEYS: List<String> = VOTE_EMOJIS.map(ReactionPalette::normalize)

/**
 * Which option [emoji] votes for, or -1. A reaction is stored normalized,
 * which drops the U+FE0F in "1️⃣", so the raw keycaps never matched one
 * and a poll counted no votes at all.
 */
fun voteIndex(emoji: String?): Int = emoji?.let { VOTE_KEYS.indexOf(ReactionPalette.normalize(it)) } ?: -1

/** The votes for each of [options] options, from a post's reactions. */
fun pollTallies(reactions: List<String>, options: Int): IntArray = IntArray(options).also { tally ->
    for (r in reactions) {
        val i = voteIndex(r)
        if (i in 0 until options) tally[i] += 1
    }
}

/** A reply to an event card, kept as a reaction on the card's message. */
enum class EventReply(val emoji: String, val label: String) {
    Going("✅", "Going"),
    Maybe("🤔", "Maybe"),
    No("❌", "Can't go"),
}

/** Which reply [emoji] is, or null: compared normalized, as reactions are stored. */
fun eventReplyOf(emoji: String?): EventReply? =
    emoji?.let { e -> ReactionPalette.normalize(e).let { n -> EventReply.entries.firstOrNull { ReactionPalette.normalize(it.emoji) == n } } }

/** How many gave each reply, from a card's reactions. */
fun eventReplyCounts(reactions: List<String>): Map<EventReply, Int> =
    reactions.mapNotNull(::eventReplyOf).groupingBy { it }.eachCount()

sealed interface PollParseResult {
    data class Ok(val poll: Poll) : PollParseResult
    data class Err(val error: String) : PollParseResult
}

fun parsePollInput(raw: String): PollParseResult {
    val parts = raw.split("|").map { it.trim() }.filter { it.isNotEmpty() }
    if (parts.size < 3) {
        return PollParseResult.Err("need at least a question and 2 options, e.g. \"q? | a | b\"")
    }
    val question = parts.first()
    val options = parts.drop(1)
    if (options.size > MAX_POLL_OPTIONS) {
        return PollParseResult.Err("max $MAX_POLL_OPTIONS options")
    }
    if (options.any { it.length > 120 }) {
        return PollParseResult.Err("each option must be under 120 chars")
    }
    if (question.length > 240) {
        return PollParseResult.Err("question must be under 240 chars")
    }
    return PollParseResult.Ok(Poll(question, options))
}

private fun esc(s: String): String = s.replace("|", "%7C").replace("]", "%5D")
private fun unesc(s: String): String = s.replace("%7C", "|").replace("%5D", "]")

fun encodePollTag(poll: Poll): String {
    val segs = (listOf(poll.question) + poll.options).joinToString("|") { esc(it) }
    return "[poll|$segs]"
}

/** Formats [poll] into the exact chat message body posted by both `/poll` and the poll composer dialog. */
fun formatPollMessage(poll: Poll): String {
    val lines = poll.options.mapIndexed { i, o -> "${VOTE_EMOJIS[i]} $o" }
    return "📊 ${poll.question}\n${lines.joinToString("\n")}\n${encodePollTag(poll)}"
}

val POLL_TAG_RE: Regex = Regex("\\[poll\\|([^\\]]+)\\]")

fun decodePollTag(text: String): Poll? {
    val m = POLL_TAG_RE.find(text) ?: return null
    val segs = m.groupValues[1].split("|").map(::unesc)
    if (segs.size < 3) return null
    val question = segs.first()
    val options = segs.drop(1)
    return Poll(question, options)
}
