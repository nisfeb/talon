package io.nisfeb.talon.urbit

import io.nisfeb.talon.data.ThreadUnreadEntity
import io.nisfeb.talon.data.UnreadEntity
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Pure classifiers for %activity update payloads. Source-key parsing,
 * read-action source building, and summary → UnreadEntity mapping all
 * live here so tests can pin them down without spinning up a ship.
 *
 * When %activity's schema changes (it has — `activity/v4` etc.) these
 * are the first things to check.
 */

/**
 * Split `"<kind>/<rest>"` source keys into a `whom` we can look up
 * locally. Tlon's source-key encoding (see `desk/lib/activity-json.hoon
 * string-source`) supports six shapes; this resolver covers the
 * conversation-level ones:
 *  - `ship/<patp>`            → the ship          (1:1 DM)
 *  - `club/<id>`              → the club          (group DM)
 *  - `channel/<nest>`         → the channel       (group channel)
 *  - anything else            → null
 *
 * Thread / dm-thread keys deliberately resolve to null here — they
 * used to collapse onto the parent conversation's whom and feed the
 * channel-level [UnreadEntity], which double-counted: the agent's
 * `channel/<nest>` summary already reflects per-channel activity, so
 * adding the thread summaries on top inflated the count (1 new reply
 * → channel badge showed 2). Thread events now flow exclusively
 * through [sourceKeyToThreadSource] → [ThreadUnreadEntity], which
 * drives the per-thread indicator tint without touching the
 * channel rollup.
 */
internal fun sourceKeyToWhom(key: String): String? = when {
    // A notebook (activity /v6, 12.1.0) is Talon's `notes/` conversation.
    // Its notes (`note/~h/n/<id>`) are children, counted in it.
    key.startsWith("notebook/") -> "notes/" + key.removePrefix("notebook/")
    key.startsWith("ship/") -> key.removePrefix("ship/")
    key.startsWith("club/") -> key.removePrefix("club/")
    key.startsWith("channel/") -> key.removePrefix("channel/")
    else -> null
}

/**
 * The ship's notify-count for each chat and thread in [summaries], keyed
 * as reads are: whom, and whom#parent for a thread.
 */
internal fun notifyCounts(summaries: JsonObject): Map<String, Int> = buildMap {
    for ((key, summary) in summaries) {
        val n = (summary as? JsonObject)?.get("notify-count").asInt() ?: continue
        val at = sourceKeyToWhom(key) ?: sourceKeyToThreadSource(key)?.let { "${it.whom}#${it.parentPostId}" } ?: continue
        put(at, n)
    }
}

/**
 * What [whom]'s own stream notified that the ship still counts: its
 * notify-count less its threads', which roll up into it. A reaction to
 * the owner's message notifies and is never unread (Tlon's default
 * volumes), so no row here counts it, and only a read of the chat takes
 * it off the ship's total, the number on the iPhone's icon.
 * ponytail: a scan of every source per read; index by whom if it shows.
 */
internal fun ownNotified(counts: Map<String, Int>, whom: String): Int {
    val threads = counts.entries.sumOf { (k, v) -> if (k.startsWith("$whom#")) v else 0 }
    return ((counts[whom] ?: 0) - threads).coerceAtLeast(0)
}

/**
 * For `thread/<nest>/<msg>` and `dm-thread/<whom>/<msg>` source keys,
 * extract both the parent conversation [whom] AND the parent post id
 * the thread hangs off. Returns null for any non-thread key.
 *
 * The returned `parentPostId` is normalized to the form
 * [io.nisfeb.talon.data.MessageEntity.parentId] uses for its
 * conversation:
 *  - channels (`chat/`, `diary/`, `heap/`) → bare `<da>`
 *  - DMs / clubs → full `~author/<da>`
 *
 * Without this, all thread events for a given conversation collapse
 * onto a single [UnreadEntity] row and the per-thread breakdown
 * needed for the per-row unread tint / in-thread "New" divider is
 * lost.
 */
internal data class ThreadSource(val whom: String, val parentPostId: String)

/**
 * A thread's follow in the ship's volume settings, from its volume map:
 * followed when its replies notify, unfollowed when they neither notify
 * nor count, null (the defaults) otherwise. A channel's thread replies
 * are `reply`, a DM's `dm-reply`.
 */
internal fun followOf(volumeMap: JsonObject): Boolean? {
    val v = (volumeMap["reply"] ?: volumeMap["dm-reply"]) as? JsonObject ?: return null
    val unreads = v["unreads"].asBool()
    val notify = v["notify"].asBool()
    return when {
        notify == true -> true
        notify == false && unreads == false -> false
        else -> null
    }
}

/** Every thread the ship's volume settings (%activity /v6/volume-settings) name, followed or not. */
internal fun followedThreadsOf(settings: JsonObject): Map<ThreadSource, Boolean> =
    settings.entries.mapNotNull { (key, map) ->
        val src = sourceKeyToThreadSource(key) ?: return@mapNotNull null
        val follow = followOf(map as? JsonObject ?: return@mapNotNull null) ?: return@mapNotNull null
        src to follow
    }.toMap()

/** The volume map that follows a thread or stops: its replies unread and notifying, or neither. */
internal fun followVolume(whom: String, follow: Boolean): JsonObject = buildJsonObject {
    put(if (isDirect(whom)) "dm-reply" else "reply", buildJsonObject {
        put("unreads", follow)
        put("notify", follow)
    })
}

/**
 * Whether a thread counts for the owner: its unread replies tint, its
 * replies notify, it is in the Threads lists. The follow when there is
 * one; otherwise a DM's thread counts, as the ship's defaults have it,
 * and a channel's once the owner is in it ([ours]: their post, a reply
 * of theirs, a mention of them). The ship follows those itself, but its
 * word can arrive after the reply it was for.
 */
fun threadCounts(follow: Boolean?, isDm: Boolean, ours: Boolean): Boolean = follow ?: (isDm || ours)

internal fun sourceKeyToThreadSource(key: String): ThreadSource? = when {
    key.startsWith("thread/") -> {
        // Tlon shape (via desk/lib/activity-json.hoon string-source):
        //   thread/<nest=kind/~host/slug>/<dotted-da>
        // The nest is exactly 3 path segments; the tail is `scot %ud
        // time.key`, i.e. the DOTTED-decimal @da. MessageEntity stores
        // channel post ids UNDOTTED, so we undot before returning.
        val parts = key.removePrefix("thread/").split("/")
        if (parts.size < 4) null
        else ThreadSource(
            whom = parts.subList(0, 3).joinToString("/"),
            parentPostId = parts[3].undot(),
        )
    }
    key.startsWith("dm-thread/") -> {
        // Tlon shape:
        //   dm-thread/<whom-segment>/<patp>/<dotted-da>
        // whom-segment is `~ship` or `0vclub`. The trailing two
        // segments are the writ message-id: `<author-patp>/<dotted-da>`.
        // DM / club MessageEntity rows key on the full `~author/<da>`
        // form with the @da UNDOTTED, so we undot just the @da half.
        val rest = key.removePrefix("dm-thread/")
        val firstSlash = rest.indexOf('/')
        if (firstSlash <= 0) null
        else {
            val whom = rest.substring(0, firstSlash)
            val msgId = rest.substring(firstSlash + 1)
            val lastSlash = msgId.lastIndexOf('/')
            if (lastSlash <= 0) null
            else ThreadSource(
                whom = whom,
                parentPostId = msgId.substring(0, lastSlash) + "/" +
                    msgId.substring(lastSlash + 1).undot(),
            )
        }
    }
    else -> null
}

private fun String.undot(): String = replace(".", "")

/**
 * Map a `thread/` or `dm-thread/` activity summary into a
 * [ThreadUnreadEntity]. Returns null when [sourceKey] isn't a thread
 * source.
 */
internal fun toThreadUnread(sourceKey: String, summary: JsonObject): ThreadUnreadEntity? {
    val src = sourceKeyToThreadSource(sourceKey) ?: return null
    return threadUnreadOf(src, summary)
}

internal fun threadUnreadOf(src: ThreadSource, summary: JsonObject) = ThreadUnreadEntity(
    whom = src.whom,
    parentPostId = src.parentPostId,
    count = summary["count"].asInt() ?: 0,
    notifyCount = summary["notify-count"].asInt() ?: 0,
    recencyMs = summary["recency"].asLong() ?: 0L,
)

/**
 * The structured form of a thread source, as a read or delete fact
 * carries it: `{thread: {key, channel, group}}` or
 * `{dm-thread: {key, whom}}`. Same normalisation as
 * [sourceKeyToThreadSource]. Null for any other source.
 */
internal fun sourceToThreadSource(source: JsonObject): ThreadSource? {
    (source["thread"] as? JsonObject)?.let { t ->
        val nest = t["channel"].asStr() ?: return null
        val da = (t["key"] as? JsonObject)?.get("time").asStr() ?: return null
        return ThreadSource(whom = nest, parentPostId = da.undot())
    }
    (source["dm-thread"] as? JsonObject)?.let { t ->
        val whomObj = t["whom"] as? JsonObject ?: return null
        val whom = whomObj["ship"].asStr() ?: whomObj["club"].asStr() ?: return null
        val key = t["key"] as? JsonObject ?: return null
        val id = key["id"].asStr() ?: return null
        val slash = id.lastIndexOf('/')
        if (slash <= 0) return null
        return ThreadSource(
            whom = whom,
            parentPostId = id.substring(0, slash) + "/" + id.substring(slash + 1).undot(),
        )
    }
    return null
}

/**
 * The activity source for reading one thread: the parent's message
 * key (`~author/<dotted-da>` + dotted time) under the conversation.
 * Channel parents are stored by bare da, so the author comes from the
 * parent row; DM parents already carry it in the id. Null when the
 * key cannot be built.
 *
 * A DM thread's key `time` is when the ship STORED the parent, its
 * writ's `seal.time`, not the send time in its id: chat files the
 * thread as `top-con [id time]:op` (tlon-apps chat.hoon). The two
 * differ, so a read keyed by the id's time named no thread and the
 * ship dropped it; the thread came back unread and kept the badge up
 * (a user's report, 2026-10-08). [dmStoredDa] is that time, undotted;
 * without it the id's time stands in, as before.
 */
internal fun activityThreadReadSource(
    whom: String,
    parentPostId: String,
    parentAuthor: String?,
    groupFlag: String?,
    dmStoredDa: String? = null,
): JsonObject? {
    val (author, da) = if (parentPostId.startsWith("~")) {
        parentPostId.substringBefore('/') to parentPostId.substringAfter('/')
    } else {
        (parentAuthor ?: return null) to parentPostId
    }
    if (da.isEmpty() || !da.all { it.isDigit() }) return null
    val dotted = dotAtom(da)
    val isDm = whom.startsWith("~") || whom.startsWith("0v")
    val stored = dmStoredDa?.takeIf { isDm && it.isNotEmpty() && it.all(Char::isDigit) }
    val key = buildJsonObject {
        put("id", "$author/$dotted")
        put("time", stored?.let(::dotAtom) ?: dotted)
    }
    return when {
        whom.startsWith("~") -> buildJsonObject {
            put("dm-thread", buildJsonObject {
                put("key", key)
                put("whom", buildJsonObject { put("ship", whom) })
            })
        }
        whom.startsWith("0v") -> buildJsonObject {
            put("dm-thread", buildJsonObject {
                put("key", key)
                put("whom", buildJsonObject { put("club", whom) })
            })
        }
        whom.startsWith("chat/") || whom.startsWith("diary/") || whom.startsWith("heap/") -> {
            groupFlag ?: return null
            buildJsonObject {
                put("thread", buildJsonObject {
                    put("key", key)
                    put("channel", whom)
                    put("group", groupFlag)
                })
            }
        }
        else -> null
    }
}

/**
 * Extract a `whom` from a structured activity source object — shape
 * used by read-deltas where the source is nested (`{dm: {ship}}` etc.)
 * rather than string-keyed.
 */
internal fun sourceToWhom(source: JsonObject): String? {
    (source["dm"] as? JsonObject)?.let { dm ->
        dm["ship"].asStr()?.let { return it }
        dm["club"].asStr()?.let { return it }
    }
    (source["channel"] as? JsonObject)?.let { ch ->
        ch["nest"].asStr()?.let { return it }
    }
    (source["notebook"] as? JsonObject)?.let { nb ->
        nb["flag"].asStr()?.let { return "notes/$it" }
    }
    return null
}

/**
 * Map an activity summary to an [UnreadEntity] for [whom]. Returns
 * null when the source-kind isn't something we surface.
 *
 * - `count` — total unread items (channel posts, DM writs, thread
 *   replies — we treat all three uniformly for badge purposes).
 * - `notify-count` — subset that should ping the user (@-mentions,
 *   replies to our own posts), of the main stream only. Drives the
 *   Mentions tab.
 * - `recency` — last-event ms, used to sort the home list.
 * - `unread.id` — first-unread message boundary (null when caught
 *   up). Canonicalized to match MessageEntity.id and stored as
 *   [UnreadEntity.firstUnreadId] for the "New" divider anchor.
 */
internal fun toUnread(
    sourceKey: String?,
    summary: JsonObject,
    overrideWhom: String? = null,
): UnreadEntity? {
    val whom = overrideWhom
        ?: sourceKeyToWhom(sourceKey ?: return null)
        ?: return null
    val recencyMs = summary["recency"].asLong() ?: 0L
    // A notebook has no stream of its own: `unread` is always ~ for it
    // (note events carry no message key), and its count is its notes'.
    // Read off `unread`, every notebook said nothing new.
    if (whom.startsWith("notes/")) {
        return UnreadEntity(
            whom = whom,
            count = summary["count"].asInt() ?: 0,
            notifyCount = summary["notify-count"].asInt() ?: 0,
            recencyMs = recencyMs,
            firstUnreadId = null,
        )
    }
    // `count` on the wire includes every child thread, which is why a
    // channel badge built from it could only clear with a deep read
    // that marked threads read behind the user's back. `unread` is the
    // main stream alone: `~` (absent) when caught up, otherwise the
    // first unread message id in wire form (`~author/<dotted-da>`) and
    // how many follow. Threads keep their own rows (toThreadUnread).
    val own = summary["unread"] as? JsonObject
    val count = own?.get("count").asInt() ?: 0
    // `notify-count` rolls up every child thread as `count` does, and a
    // shallow read never clears those, so a channel kept a thread's
    // replies as mentions for good: gone once opened, back on the next
    // full read of activity. Only the main stream's own is counted.
    // ponytail: the wire has no main-stream notify-count, only whether it
    // notifies, so the rolled-up one is capped at the main stream's count.
    val notifyCount = if (own?.get("notify").asBool() == true) minOf(summary["notify-count"].asInt() ?: 0, count) else 0
    val recency = summary["recency"].asLong() ?: 0L
    val firstUnreadId = own
        ?.get("id").asStr()
        ?.let { canonicalUnreadId(whom, it) }
    return UnreadEntity(
        whom = whom,
        count = count,
        notifyCount = notifyCount,
        recencyMs = recency,
        firstUnreadId = firstUnreadId,
    )
}

/**
 * Convert an activity `unread.id` (wire form `~author/<dotted-da>`)
 * into the conversation's canonical MessageEntity.id form:
 *  - channels (`chat/`, `diary/`, `heap/`) → bare UNDOTTED `@da`
 *    (channel rows key on just the time)
 *  - DM / club → `~author/<undotted-da>` (writ rows keep the author)
 *
 * `scot %ud` emits the @da dotted; MessageEntity stores it undotted
 * (see the dedupe pass in TlonChatRepo), so we strip dots either way.
 */
internal fun canonicalUnreadId(whom: String, rawId: String): String {
    val isChannel = whom.startsWith("chat/") ||
        whom.startsWith("diary/") || whom.startsWith("heap/")
    return if (isChannel) {
        rawId.substringAfterLast('/').replace(".", "")
    } else {
        val slash = rawId.lastIndexOf('/')
        if (slash < 0) rawId.replace(".", "")
        else rawId.substring(0, slash) + "/" + rawId.substring(slash + 1).replace(".", "")
    }
}

/**
 * Build the source object used in `activity-action.read.source` pokes.
 * Returns null when [whom] is a channel but we don't know its group
 * (caller must resolve the group flag first).
 */
/**
 * Pull the post id + parent post id out of a single %activity event
 * object. Tlon's events use a few overlapping shapes:
 *  - `key.id` is the message id of the event (post or reply)
 *  - `parent.id` is the parent post id when the event is about a reply
 *  - some shapes use `top` for the parent (e.g. dm-reply-mention)
 *  - older / shorter shapes carry `id` directly without a `key` wrap
 *
 * The tag tells us whether to interpret the event as a reply
 * ("reply", "dm-reply", "reply-mention", "dm-reply-mention") — for
 * those, we re-target so callers can deep-link into the right thread
 * + reply. Returns ids in their canonical undotted form.
 */
internal data class ActivityEventTarget(
    val postId: String?,
    val parentPostId: String?,
)

/**
 * Normalize a wire-form post id to the form Talon's DB stores for the
 * given conversation. Activity events emit `~author/<da>` everywhere
 * (the `message-key = [author=ship time=da]` shape); our channel
 * tables key on the bare `<da>`, while DM and club tables key on the
 * full `~author/<da>`. Without this normalization, deep-link lookups
 * for channel threads miss the parent and the thread renders blank.
 *
 * Returns null when [rawId] is null. Also handles unprefixed input —
 * if the wire id arrived without the author segment it's already in
 * channel form.
 */
internal fun canonicalPostIdForWhom(whom: String?, rawId: String?): String? {
    if (rawId == null) return null
    val isChannel = whom?.let {
        it.startsWith("chat/") || it.startsWith("diary/") || it.startsWith("heap/")
    } == true
    return if (isChannel) rawId.substringAfterLast('/') else rawId
}

/**
 * A post id from a notification, a hint or a link, in the form kept here
 * for [whom]: channel posts by their bare id, and never dot-grouped. The
 * %activity id is `~author/<dotted ud>`; rows keep `~author/<ud>` for DMs
 * and clubs and `<ud>` for channels.
 */
internal fun keptPostId(whom: String, rawId: String): String =
    undotAtom(canonicalPostIdForWhom(whom, rawId) ?: rawId)

internal fun parseActivityEventTarget(tag: String, eventObj: JsonObject): ActivityEventTarget {
    val keyId = (eventObj["key"] as? JsonObject)?.get("id").asStr()
        ?: eventObj["id"].asStr()
    val parentId = (eventObj["parent"] as? JsonObject)?.get("id").asStr()
        ?: (eventObj["top"] as? JsonObject)?.get("id").asStr()
    // A %react / %dm-react names the reacted-to message in `key` and
    // carries `parent` only when that message was itself a reply. So a
    // react with a parent deep-links exactly like a reply does; one
    // without is a react on a top-level post.
    val isReplyTag = tag.contains("reply") || (tag.endsWith("react") && parentId != null)
    return when {
        isReplyTag && parentId != null ->
            ActivityEventTarget(keyId?.let(::undotAtom), parentId.let(::undotAtom))
        isReplyTag && parentId == null ->
            ActivityEventTarget(null, keyId?.let(::undotAtom))
        else ->
            ActivityEventTarget(keyId?.let(::undotAtom), null)
    }
}

internal fun activityReadSource(whom: String, groupFlag: String? = null): JsonObject? {
    return when {
        whom.startsWith("~") -> buildJsonObject {
            put("dm", buildJsonObject { put("ship", whom) })
        }
        whom.startsWith("0v") -> buildJsonObject {
            put("dm", buildJsonObject { put("club", whom) })
        }
        whom.startsWith("chat/") ||
            whom.startsWith("diary/") ||
            whom.startsWith("heap/") -> {
            groupFlag ?: return null
            buildJsonObject {
                put("channel", buildJsonObject {
                    put("nest", whom)
                    put("group", groupFlag)
                })
            }
        }
        // activity-action-2 only (12.1.0). `group` must be there, null
        // for a notebook in no group (activity-json's decoder asks for it).
        whom.startsWith("notes/") -> buildJsonObject {
            put("notebook", buildJsonObject {
                put("flag", whom.removePrefix("notes/"))
                put("group", groupFlag?.let(::JsonPrimitive) ?: kotlinx.serialization.json.JsonNull)
            })
        }
        else -> null
    }
}

/**
 * Build the full `activity-action` poke body for marking a
 * conversation read. Caller supplies the source object (built with
 * [activityReadSource]).
 */
internal fun activityReadAction(source: JsonObject, deep: Boolean = false, upTo: Long? = null): JsonObject =
    buildJsonObject {
        put("read", buildJsonObject {
            put("source", source)
            put("action", buildJsonObject {
                put("all", buildJsonObject {
                    // deep=true recurses into child sources. For a
                    // channel that means the per-post `thread/<nest>/<msg>`
                    // sources spawned by diary comments / heap reactions;
                    // for a DM that means `dm-thread/<whom>/<msg>`. These
                    // child sources collapse onto the same `whom` in our
                    // unreads table, so without recursion the badge
                    // refuses to clear on diary / heap channels (and on
                    // any chat with reply traffic).
                    // Up to now, or for a read that reaches the ship late, up
                    // to when it was read ([upTo], ms): what came in since stays
                    // unread. An @da as dotted @ud, as activity-json's
                    // all-read decodes it: (un (mu (se %ud))).
                    put("time", upTo?.let { kotlinx.serialization.json.JsonPrimitive(UrbitTime.daToUd(UrbitTime.unixMsToDa(it))) } ?: kotlinx.serialization.json.JsonNull)
                    // deep=true recurses into child sources: every
                    // thread under a channel, every reply thread under
                    // a DM. Reading a conversation must NOT do that —
                    // it marked threads read on the ship the user never
                    // opened. Threads are read one at a time through
                    // activityThreadReadSource; the channel badge is
                    // the main stream's own count (toUnread), so a
                    // shallow read clears it.
                    put("deep", deep)
                })
            })
        })
    }

/**
 * %chat's chat-dm-status fact (12.3.0, on /v4): `{"ship":"~zod","net":…}`,
 * net one of inviting, invited, archive, done, or null for a DM that is
 * gone. Null for anything else: only these two keys make one.
 */
internal fun dmStatusOf(p: JsonObject): Pair<String, String?>? {
    if (p.keys != setOf("ship", "net")) return null
    val ship = (p["ship"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.startsWith("~") } ?: return null
    val net = p["net"]
    if (net is kotlinx.serialization.json.JsonNull) return ship to null
    val s = (net as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
    return if (s in setOf("inviting", "invited", "archive", "done")) ship to s else null
}

/**
 * Extract `nest -> groupFlag` pairs from `%activity /v4/activity/unreads`
 * (`activity-summary-pairs-4`: `[{"source": ..., "activity": ...}, ...]`).
 *
 * `%activity`'s `/v6/activity/full` and `/v4/activity/full` key channels by
 * `"channel/<nest>"` without the enclosing group flag, while `read` pokes
 * require both `nest` and `group`. When a channel has been orphaned from
 * `%groups` (no row in local `channel_groups`), `/v4/activity/unreads` still
 * carries the structured `source` with the exact `group` flag `%activity`
 * indexed that channel under, allowing [TlonChatRepo.markRead] and
 * [TlonChatRepo.markThreadRead] to clear it on the ship instead of silently
 * skipping the poke.
 */
internal fun channelGroupFlagsFromUnreads(arr: kotlinx.serialization.json.JsonArray): Map<String, String> =
    buildMap {
        for (el in arr) {
            val source = (el as? JsonObject)?.get("source") as? JsonObject ?: continue
            (source["channel"] as? JsonObject)?.let { ch ->
                val nest = ch["nest"].asStr()
                val group = ch["group"].asStr()
                if (!nest.isNullOrBlank() && !group.isNullOrBlank()) put(nest, group)
            }
            (source["thread"] as? JsonObject)?.let { th ->
                val nest = th["channel"].asStr()
                val group = th["group"].asStr()
                if (!nest.isNullOrBlank() && !group.isNullOrBlank() && nest !in this) put(nest, group)
            }
        }
    }

/**
 * Whether [flag] (`~host/slug`) is hosted by [ownShip]. `%groups` rejects
 * `group-leave` for groups our own ship hosts (`?< =(our.bowl p.flag)`).
 */
internal fun isGroupHost(flag: String, ownShip: String?): Boolean {
    val me = ownShip?.trim()?.takeIf { it.isNotEmpty() }
        ?.let { if (it.startsWith("~")) it else "~$it" }
        ?: return false
    return flag.substringBefore('/') == me
}

/**
 * %activity's "base" summary: everything that notified, on the whole
 * ship. The ship's own %trunk sends this as an iPhone's app-icon badge
 * (wire 12), so the app shows the same number while it is open. Null in
 * a summary map without it.
 */
internal fun baseNotifyCount(summaries: JsonObject): Int? =
    ((summaries["base"] as? JsonObject)?.get("notify-count") as? JsonPrimitive)?.content?.toIntOrNull()

