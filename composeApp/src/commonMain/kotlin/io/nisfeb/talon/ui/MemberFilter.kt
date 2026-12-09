package io.nisfeb.talon.ui

import io.nisfeb.talon.urbit.AdminMember

/**
 * Filter and rank [members] against a user-typed [query].
 *
 * Matches against each member's `@p` (with or without leading `~`),
 * contact nickname, and comet mnemonym word name (both abridged and
 * full). Blank queries return [members] unchanged in their existing
 * order; non-blank queries rank exact, prefix, word-boundary substring,
 * substring, and fuzzy-subsequence hits in that order, breaking ties by
 * original roster order.
 */
fun filterGroupMembers(
    members: List<AdminMember>,
    query: String,
    contactMap: ContactMap,
): List<AdminMember> {
    if (query.trim().trimStart('~', '.').isEmpty()) return members
    val scored = ArrayList<Pair<AdminMember, Int>>()
    for (m in members) {
        val s = shipMatchScore(query, m.ship, contactMap) ?: continue
        scored += m to s
    }
    scored.sortBy { it.second }
    return scored.map { it.first }
}

/**
 * Filter and rank a collection of ship `@p`s (such as a group's banned
 * list) with the same fuzzy rules as [filterGroupMembers].
 */
fun filterShips(
    ships: List<String>,
    query: String,
    contactMap: ContactMap,
): List<String> {
    if (query.trim().trimStart('~', '.').isEmpty()) return ships
    val scored = ArrayList<Pair<String, Int>>()
    for (ship in ships) {
        val s = shipMatchScore(query, ship, contactMap) ?: continue
        scored += ship to s
    }
    scored.sortBy { it.second }
    return scored.map { it.first }
}

/**
 * Lower score is better; `null` means no match.
 * Multi-word queries require every whitespace-separated token to match
 * at least one field of [ship] (`@p`, nickname, or comet word name).
 */
internal fun shipMatchScore(
    query: String,
    ship: String,
    contactMap: ContactMap,
): Int? {
    val trimmed = query.trim().lowercase()
    if (trimmed.trimStart('~', '.').isEmpty()) return 0

    val shipNoSig = ship.lowercase().removePrefix("~")
    val nick = contactMap.nickname(ship)?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
    val fullNym = Mnemonym.forShip(ship)?.lowercase()
    val abridgedNym = if (fullNym != null) shipHandle(ship).lowercase().trimStart('.') else null
    val fullNymTrimmed = fullNym?.trimStart('.')

    fun scoreToken(rawTok: String): Int? {
        val tokNoSig = rawTok.removePrefix("~")
        val tokNoDots = rawTok.trimStart('.')
        var best: Int? = null
        fun consider(score: Int?) {
            if (score != null && (best == null || score < best!!)) best = score
        }
        if (tokNoSig.isNotEmpty()) {
            consider(fuzzyScore(tokNoSig, shipNoSig))
        }
        if (nick != null) {
            consider(fuzzyScore(rawTok, nick))
            if (tokNoSig != rawTok && tokNoSig.isNotEmpty()) {
                consider(fuzzyScore(tokNoSig, nick))
            }
        }
        if (tokNoDots.isNotEmpty()) {
            if (abridgedNym != null) consider(fuzzyScore(tokNoDots, abridgedNym))
            if (fullNymTrimmed != null) consider(fuzzyScore(tokNoDots, fullNymTrimmed))
        }
        return best
    }

    // Fast path for single-token queries (no regex/list allocation).
    if (!trimmed.any { it.isWhitespace() }) {
        return scoreToken(trimmed)
    }

    var total = 0
    var start = 0
    val n = trimmed.length
    while (start < n) {
        while (start < n && trimmed[start].isWhitespace()) start++
        if (start >= n) break
        var end = start
        while (end < n && !trimmed[end].isWhitespace()) end++
        val tokenScore = scoreToken(trimmed.substring(start, end)) ?: return null
        total += tokenScore
        start = end
    }
    return total
}

/**
 * Rank how well a lowercase non-empty [query] matches a lowercase
 * [candidate]. Lower is better; `null` means no match.
 *
 * Tiers:
 * - `0`: exact match
 * - `100+`: prefix match
 * - `200+`: word-boundary substring match (after `-`, `.`, space, or `_`)
 * - `300+`: mid-word substring match
 * - `1000+`: fuzzy subsequence match (preferring tight spans, consecutive
 *   runs, and word-boundary hits)
 */
internal fun fuzzyScore(query: String, candidate: String): Int? {
    if (query.isEmpty()) return 0
    if (candidate.isEmpty() || query.length > candidate.length) return null
    if (candidate == query) return 0
    if (candidate.startsWith(query)) return 100 + (candidate.length - query.length)

    val sub = candidate.indexOf(query)
    if (sub >= 0) {
        val boundary = sub == 0 || isWordBoundary(candidate[sub - 1])
        return (if (boundary) 200 else 300) + sub
    }

    // Subsequence scan: every character of query must appear in order.
    var qIdx = 0
    var firstIdx = -1
    var prevIdx = -2
    var consecutive = 0
    var boundaries = 0
    for (cIdx in candidate.indices) {
        if (candidate[cIdx] == query[qIdx]) {
            if (firstIdx == -1) firstIdx = cIdx
            if (cIdx == prevIdx + 1) consecutive++
            if (cIdx == 0 || isWordBoundary(candidate[cIdx - 1])) boundaries++
            prevIdx = cIdx
            qIdx++
            if (qIdx == query.length) {
                val span = cIdx - firstIdx + 1
                val gaps = span - query.length
                return (1000 + gaps * 10 + firstIdx - consecutive * 4 - boundaries * 6).coerceAtLeast(500)
            }
        }
    }
    return null
}

private fun isWordBoundary(c: Char): Boolean = c == '-' || c == '.' || c == ' ' || c == '_'
