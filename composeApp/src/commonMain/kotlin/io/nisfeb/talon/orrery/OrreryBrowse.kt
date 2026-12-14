package io.nisfeb.talon.orrery

import io.nisfeb.talon.ui.parseIsoUtc
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/**
 * One thing orrery knows, as the Orrery section shows it. [values] holds
 * each attribute's current values: one for most, several for a list such
 * as participants. A value is text, or `{"ref": "kind/slug"}` for another
 * thing it knows.
 */
data class OrreryItem(
    val id: String,
    val kind: String,
    val name: String,
    val aliases: List<String>,
    val values: Map<String, List<JsonElement>>,
) {
    fun text(attr: String): String? = (values[attr]?.firstOrNull() as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
    fun refs(attr: String): List<String> =
        values[attr].orEmpty().mapNotNull { ((it as? JsonObject)?.get("ref") as? JsonPrimitive)?.contentOrNull }
    fun ms(attr: String): Long? = text(attr)?.let(::parseIsoUtc)
    /** Where it is: an activity's or a situation's location, a place's address. */
    val where: String? get() = text("location") ?: text("address")
}

/** Parse one body object from `/api/state` (brief or full) or `/api/query`. */
fun orreryItemOf(o: JsonObject): OrreryItem? {
    fun str(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull
    val id = str("id") ?: return null
    fun current(v: JsonElement): JsonElement? =
        (if (v is JsonObject && "value" in v) v["value"] else v)?.takeUnless { it is JsonNull }
    return OrreryItem(
        id = id,
        kind = str("kind") ?: id.substringBefore('/'),
        name = str("name")?.takeIf { it.isNotBlank() } ?: id.substringAfter('/'),
        aliases = (o["aliases"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull },
        values = (o["attrs"] as? JsonObject).orEmpty()
            .mapValues { (_, v) -> if (v is JsonArray) v.mapNotNull(::current) else listOfNotNull(current(v)) }
            .filterValues { it.isNotEmpty() },
    )
}

/**
 * Every thing in orrery's state, as it stands: the brief form (GET
 * /api/state?brief=1, orrery 67+), where an attribute is its value, or the
 * full one, where it is `{value, source, conf, at, ...}`. A copy kept from
 * before the switch to brief is the full form.
 */
fun orreryItems(state: JsonObject): List<OrreryItem> =
    (state["bodies"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.let(::orreryItemOf) }

/** One entry of Coming up: [item] from [startMs], to [endMs] where it says. */
data class Upcoming(val item: OrreryItem, val startMs: Long, val endMs: Long?)

/** A situation or activity so marked is over, whatever its times say. */
private val FINISHED = setOf("closed", "ended", "done", "resolved", "cancelled", "canceled")

/** An activity's next time stays on Coming up this long after it starts: it says no end. */
private const val UNDER_WAY_MS = 60 * 60_000L

/**
 * What is ahead, soonest first: situations by their start, activities by
 * their next time. One under way stays (a situation until it ends, an
 * activity for an hour); one finished or already over does not.
 */
fun comingUp(items: List<OrreryItem>, nowMs: Long): List<Upcoming> = items.mapNotNull { i ->
    if (i.text("status") in FINISHED) return@mapNotNull null
    when (i.kind) {
        "situation" -> {
            val start = i.ms("starts") ?: return@mapNotNull null
            val end = i.ms("ends")
            Upcoming(i, start, end).takeIf { (end ?: start) >= nowMs }
        }
        "activity" -> {
            val next = i.ms("next") ?: return@mapNotNull null
            Upcoming(i, next, null).takeIf { next + UNDER_WAY_MS >= nowMs }
        }
        else -> null
    }
}.sortedBy { it.startMs }

/** The kinds in the order Browse lists them, with their headings. Others follow, as named. */
val ORRERY_KINDS = listOf(
    "situation" to "Situations", "activity" to "Activities", "person" to "People", "place" to "Places",
    "org" to "Organizations", "thing" to "Things", "note" to "Notes",
)

/** Whether [item] is an upcoming or active situation eligible for a pre-meeting prep dossier (orrery 157). */
fun isUpcomingSituation(item: OrreryItem, nowMs: Long): Boolean {
    if (item.kind != "situation") return false
    if (item.text("status") in FINISHED) return false
    val start = item.ms("starts") ?: return false
    val end = item.ms("ends")
    return (end ?: start) >= nowMs
}

/** Muted badge label for a chained action with `status == "waiting"` (orrery 157). */
fun waitingBadgeText(dependsOn: String?, dependsOnTitle: String? = null): String {
    val title = dependsOnTitle?.trim()?.takeIf { it.isNotEmpty() }
    val id = dependsOn?.trim()?.takeIf { it.isNotEmpty() }
    return when {
        title != null -> "Waiting on $title"
        id != null -> "Waiting on $id"
        else -> "Waiting"
    }
}

/**
 * Display a body ref (`person/alice-baker`) as the owner's name for it (`Alice Baker`,
 * or `You` for [me]); plain text without `/` is returned unchanged.
 */
fun displayRef(raw: String, byId: Map<String, OrreryItem>, me: String? = null): String {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return ""
    if (me != null && trimmed == me) return "You"
    byId[trimmed]?.let { return it.name }
    if ('/' in trimmed && ' ' !in trimmed) {
        val slug = trimmed.substringAfter('/')
        if (slug.isNotEmpty()) {
            return slug.split('-').filter { it.isNotEmpty() }
                .joinToString(" ") { w -> w.replaceFirstChar(Char::uppercase) }
        }
    }
    return trimmed
}

/**
 * Whether [item] belongs to [sphere], matching `lib/orrery.hoon` `+in-sphere`:
 * an item with no `sphere` attribute belongs to `sphere/home`.
 */
fun matchesSphere(item: OrreryItem, sphere: String?): Boolean {
    if (sphere == null) return true
    if (item.id == sphere) return true
    val spheres = item.refs("sphere") + listOfNotNull(item.text("sphere"))
    return if (spheres.isEmpty()) sphere == "sphere/home" else sphere in spheres
}

/** Human-readable pause status when [pause] is active at [nowMs], else null. */
fun pauseStatusLine(
    pause: PauseState?,
    nowMs: Long,
    zone: kotlinx.datetime.TimeZone = kotlinx.datetime.TimeZone.currentSystemDefault(),
    twentyFourHour: Boolean = true,
): String? {
    if (pause == null || !pause.isActiveAt(nowMs)) return null
    val untilMs = pause.pausedUntilMs?.takeIf { it > nowMs }
    return if (untilMs != null) "Paused until ${OrreryText.whenText(untilMs, zone, twentyFourHour)}"
    else "Paused"
}

/** Group [items] under their kind's heading in [ORRERY_KINDS] order, unknown kinds last. */
fun groupByKind(items: List<OrreryItem>, sortByName: Boolean = true): List<Pair<String, List<OrreryItem>>> {
    val known = ORRERY_KINDS.map { it.first }.toSet()
    val headed = ORRERY_KINDS + items.map { it.kind }.filter { it !in known }.distinct().sorted().map { it to it.replaceFirstChar(Char::uppercase) }
    return headed.mapNotNull { (kind, heading) ->
        val inKind = items.filter { it.kind == kind }.let { if (sortByName) it.sortedBy { i -> i.name.lowercase() } else it }
        inKind.takeIf { it.isNotEmpty() }?.let { heading to it }
    }
}

/** Every thing whose name or an alias holds [query], under its kind's heading, each kind by name. */
fun browse(items: List<OrreryItem>, query: String): List<Pair<String, List<OrreryItem>>> {
    val q = query.trim()
    val hits = items.filter { q.isEmpty() || it.name.contains(q, ignoreCase = true) || it.aliases.any { a -> a.contains(q, ignoreCase = true) } }
    return groupByKind(hits, sortByName = true)
}

/** The ship's "running late" push (orrery 73): [LATE_TAG_PREFIX] + the same key a leave push has. */
const val LATE_TAG_PREFIX = "orrery-late-"

/**
 * The thing a leave or running-late alert is about: its tag's key without
 * the occurrence ("activity/x@123" and "activity/x@123/pick" are "activity/x").
 */
fun alertItemOf(tag: String?): String? =
    (leaveKeyOfTag(tag) ?: tag?.takeIf { it.startsWith(LATE_TAG_PREFIX) }?.removePrefix(LATE_TAG_PREFIX))
        ?.substringBefore('@')?.takeIf { it.isNotBlank() }

/** The ship's next time to leave (GET /api/travel/last's `next`): for which thing, when, and how long the drive. */
data class LeaveBy(val itemId: String, val leaveByMs: Long, val minutes: Int)

fun leaveByOf(last: JsonObject?): LeaveBy? {
    val next = last?.get("next") as? JsonObject ?: return null
    fun str(k: String) = (next[k] as? JsonPrimitive)?.contentOrNull
    return LeaveBy(
        itemId = str("key")?.substringBefore('@')?.takeIf { it.isNotBlank() } ?: return null,
        leaveByMs = str("leave_by")?.let(::parseIsoUtc) ?: return null,
        minutes = (next["minutes"] as? JsonPrimitive)?.intOrNull ?: 0,
    )
}

/**
 * The ship's nag about a late high-priority action (orrery 110):
 * [OVERDUE_TAG_PREFIX] + the action's id, pushed again every fifteen
 * minutes until it is done, dismissed, unmarked or snoozed.
 */
const val OVERDUE_TAG_PREFIX = "orrery-overdue-"

/** The ship's daily push to do the evening review (orrery 130): not about one action. */
const val EVENING_TAG = "orrery-evening"

/**
 * The action a ship push is about, from its tag: orrery tags a proposed
 * or filed action `orrery-<id>`, and a late one `orrery-overdue-<id>`,
 * beside its leave, late and nudge tags, the review and the evening
 * review. Talon shows that action under its own slot, so the pushed copy
 * and the app's own replace each other, each nag replaces the last, and
 * answering it anywhere takes back both. Null for anything else.
 *
 * ponytail: the words orrery keeps for itself are listed by hand, so a
 * new one reads as an action id until it is added here ("evening" was,
 * and showed as an action under Actions).
 */
fun actionIdOfTag(tag: String?): String? {
    val rest = tag?.takeIf { it.startsWith("orrery-") }?.removePrefix("orrery-") ?: return null
    if (tag.startsWith(OVERDUE_TAG_PREFIX)) return tag.removePrefix(OVERDUE_TAG_PREFIX).takeIf { it.isNotBlank() }
    if (rest.isBlank() || rest == "review" || tag == EVENING_TAG) return null
    if (listOf("leave-", "late-", "nudge-").any { rest.startsWith(it) }) return null
    return rest
}

/** Whether a ship push is the nag about a late action: its own channel and buttons on Android. */
fun isOverdueTag(tag: String?): Boolean = tag != null && tag.startsWith(OVERDUE_TAG_PREFIX) && actionIdOfTag(tag) != null

