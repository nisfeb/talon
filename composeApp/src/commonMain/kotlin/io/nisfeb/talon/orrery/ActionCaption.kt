package io.nisfeb.talon.orrery

import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.jsonPrimitive

/** The authors that are machinery, not people: a card never says "from" them. */
private val SYSTEM_AUTHORS = setOf("generator", "analyst", "talon", "orrery", "instruct", "owner")

/** Whether [by] is orrery's own machinery or the owner, rather than a person worth naming. */
fun isSystemAuthor(by: String): Boolean = by.trim().lowercase().removePrefix("the ") in SYSTEM_AUTHORS

private fun OrreryAction.say(k: String): String? =
    payload[k]?.let { v -> runCatching { v.jsonPrimitive.content }.getOrNull() }?.trim()?.takeIf { it.isNotEmpty() }

/**
 * The line under an action's title, in the owner's words: "Message to Theo
 * Park", "Event, answer by Fri 6:54 AM", "Due Thu 24 Dec", then "from <who>"
 * only for a person, then the status when it is not just proposed. The kind
 * word and the machinery's name are never shown. A late one says [lateLine].
 */
fun actionCaption(a: OrreryAction, nowMs: Long, zone: TimeZone, twentyFourHour: Boolean): String {
    if (a.lateAt(nowMs)) return lateLine(a, nowMs, zone, twentyFourHour)
    val due = a.due?.let { OrreryText.dueText(it, zone, twentyFourHour) }
    val what = when (a.kind) {
        "message" -> (a.say("to_name") ?: a.say("name") ?: a.say("to")?.takeIf { it.startsWith("~") })?.let { "Message to $it" } ?: "Message"
        "event" -> due?.let { "Event, answer by $it" } ?: "Event"
        else -> due?.let { "Due $it" }
    }
    val status = when (a.status) {
        "proposed" -> null
        "waiting" -> "Waiting on another step"
        else -> a.status.replaceFirstChar { it.uppercase() }
    }
    val from = a.by.trim().takeIf { it.isNotEmpty() && !isSystemAuthor(it) }?.let { "from $it" }
    return listOfNotNull(what, from, status).joinToString(", ")
}
