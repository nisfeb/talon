package io.nisfeb.talon.ui.screens

/** The pages group settings opens from its short main page. */
enum class GroupAdminPage { Channels, Members, Invite, Requests, Banned, PartyLine, Disappearing }

private fun plural(n: Int, one: String, many: String) = if (n == 1) "1 $one" else "$n $many"

/** "General, Seed swap and 2 more": the first [show] titles, then how many are left. */
fun channelsSummary(titles: List<String>, show: Int = 2): String = when {
    titles.isEmpty() -> "None"
    titles.size <= show -> titles.joinToString(", ")
    else -> titles.take(show).joinToString(", ") + " and ${titles.size - show} more"
}

/** "24 people, 2 invited". */
fun membersSummary(members: Int, invited: Int): String =
    plural(members, "person", "people") + if (invited > 0) ", $invited invited" else ""

/** "~x wants to join" for one, "3 want to join" for more, "None" for none. */
fun requestsSummary(ships: List<String>): String = when (ships.size) {
    0 -> "None"
    1 -> "${ships[0]} wants to join"
    else -> "${ships.size} want to join"
}

/** "1 person" or "3 people"; "None" for none. */
fun bannedSummary(n: Int): String = if (n <= 0) "None" else plural(n, "person", "people")

/** How a group's channels stand. Half on is never shown as off: it may still be deleting. */
fun disappearingSummary(delays: List<Long?>, unfinished: Boolean): String = when {
    delays.isEmpty() -> ""
    unfinished -> "Only partly set up"
    delays.distinct().size > 1 -> "Differs by channel"
    else -> delays[0]?.let { "After ${io.nisfeb.talon.urbit.Disappearing.label(it)}" } ?: "Off"
}
