package io.nisfeb.talon.urbit

import io.nisfeb.talon.data.MessageDao
import io.nisfeb.talon.data.MessageEntity
import io.nisfeb.talon.data.MessageMediaDao
import io.nisfeb.talon.data.normalized
import io.nisfeb.talon.data.searchable
import io.nisfeb.talon.data.ReactionEntity
import io.nisfeb.talon.ui.ReactionPalette
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Pure ingestion of a %channels / %chat post JSON into the entities
 * the DB stores. Separated from [TlonChatRepo] so tests can exercise
 * seal / reply / reacts / tombstone parsing without touching Room or
 * StoryCache.
 */
internal data class IngestedPost(
    /** Non-tombstone rows to upsert. */
    val messages: List<MessageEntity>,
    /** Reactions to upsert. */
    val reactions: List<ReactionEntity>,
    /**
     * Ids of posts / replies the server has tombstoned. Caller runs
     * them through `softDelete` + `reactions.clearForPost`.
     */
    val tombstones: List<String>,
)

/**
 * Classify one post JSON (from a `posts` bag or a single `r-post.set`
 * payload). Returns all entities + deletions implied. Does NOT warm
 * [StoryCache] — caller re-derives parts lazily at render time.
 */
internal fun ingestedPost(whom: String, post: JsonElement): IngestedPost {
    val obj = post as? JsonObject ?: return empty
    if (obj.isTombstone()) {
        val id = obj["id"].asText()?.let(::undotAtom) ?: return empty
        return IngestedPost(emptyList(), emptyList(), listOf(id))
    }
    val seal = obj["seal"] as? JsonObject ?: return empty
    val id = seal["id"].asText()?.let(::undotAtom) ?: return empty
    val essay = obj["essay"] as? JsonObject ?: return empty

    val msgs = mutableListOf(pureEntity(whom, id, essay))
    val rx = mutableListOf<ReactionEntity>()
    val tombs = mutableListOf<String>()

    (seal["reacts"] as? JsonObject)?.forEach { (author, emoji) ->
        val e = emoji.asText() ?: return@forEach
        // Store the canonical glyph — chips group by the stored string, so an
        // FE0F-bearing wire value would split into its own chip alongside the
        // normalized one we write from react() / the live add-react handlers.
        rx += ReactionEntity(whom, id, author, ReactionPalette.normalize(e))
    }

    (seal["replies"] as? JsonObject)?.forEach { (_, replyEl) ->
        val reply = replyEl as? JsonObject ?: return@forEach
        // Replies can be tombstones too — same shape check.
        if (reply.isTombstone()) {
            reply["id"].asText()?.let(::undotAtom)?.let { tombs += it }
            return@forEach
        }
        val rSeal = reply["seal"] as? JsonObject ?: return@forEach
        val rid = rSeal["id"].asText()?.let(::undotAtom) ?: return@forEach
        val rEssay = reply["reply-essay"] as? JsonObject ?: return@forEach
        msgs += pureReplyEntity(whom, id, rid, rEssay)
        (rSeal["reacts"] as? JsonObject)?.forEach { (author, emoji) ->
            val e = emoji.asText() ?: return@forEach
            rx += ReactionEntity(whom, rid, author, ReactionPalette.normalize(e))
        }
    }
    return IngestedPost(msgs, rx, tombs)
}

/** A JSON object is a server-side tombstone marker when it has `type: "tombstone"`. */
internal fun JsonObject.isTombstone(): Boolean =
    this["type"].asText() == "tombstone"

/** Pure essay → MessageEntity (top-level post). */
internal fun pureEntity(whom: String, id: String, essay: JsonObject): MessageEntity {
    val author = essay["author"].asAuthorShip() ?: ""
    val sent = essay["sent"].asLong() ?: 0L
    val kind = essay["kind"].asText() ?: "/chat"
    val content = essay["content"] ?: JsonArray(emptyList())
    val merged = mergeBlobIntoContent(content, essay["blob"])
    val meta = essay["meta"] as? JsonObject
    val title = meta?.get("title").asText()?.takeIf { it.isNotBlank() }
    val image = meta?.get("image").asText()?.takeIf { it.isNotBlank() }
    val mergedStr = merged.toString()
    // Pre-warm StoryCache so the first render of this message doesn't
    // re-parse JSON we just built. We pay the parse here on the apply
    // path (already off the main thread); the render path becomes
    // free for this id.
    StoryCache.warm(id, mergedStr, merged)
    return MessageEntity(
        whom = whom,
        id = id,
        author = author,
        sentMs = sent,
        contentJson = mergedStr,
        kind = kind,
        title = title,
        image = image,
    )
}

/** Pure reply-essay → MessageEntity tagged with parentId. */
internal fun pureReplyEntity(
    whom: String,
    parentId: String,
    replyId: String,
    replyEssay: JsonObject,
): MessageEntity {
    val author = replyEssay["author"].asAuthorShip() ?: ""
    val sent = replyEssay["sent"].asLong() ?: 0L
    val content = replyEssay["content"] ?: JsonArray(emptyList())
    val merged = mergeBlobIntoContent(content, replyEssay["blob"])
    val mergedStr = merged.toString()
    StoryCache.warm(replyId, mergedStr, merged)
    return MessageEntity(
        whom = whom,
        id = replyId,
        author = author,
        sentMs = sent,
        contentJson = mergedStr,
        kind = "/chat",
        parentId = parentId,
    )
}

/**
 * If [blob] carries a legacy file-upload JSON string, unpack it into
 * synthetic `{block: {file: …}}` verses and prepend them to the story
 * content. Tlon used to stuff file metadata into `blob`; we still see
 * it on older posts. No-op when [blob] is null / blank / not a
 * JSON-array / without `file` entries.
 */
internal fun mergeBlobIntoContent(
    content: JsonElement,
    blob: JsonElement?,
): JsonElement {
    val blobStr = blob.asText() ?: return content
    if (blobStr.isBlank()) return content
    val parsed = runCatching { Json.parseToJsonElement(blobStr) }.getOrNull()
        ?: return content
    val arr = parsed as? JsonArray ?: return content
    if (arr.isEmpty()) return content
    val synthetic = buildJsonArray {
        for (entry in arr) {
            val o = entry as? JsonObject ?: continue
            if (o["type"].asText() != "file") continue
            val uri = o["fileUri"].asText() ?: o["url"].asText() ?: continue
            add(buildJsonObject {
                put("block", buildJsonObject {
                    put("file", buildJsonObject {
                        put("url", uri)
                        o["name"].asText()?.let { put("name", it) }
                        o["size"].asLong()?.let { put("size", it) }
                        o["mimeType"].asText()?.let { put("mime", it) }
                    })
                })
            })
        }
    }
    if (synthetic.isEmpty()) return content
    return buildJsonArray {
        synthetic.forEach { add(it) }
        (content as? JsonArray)?.forEach { add(it) }
    }
}

private val empty = IngestedPost(emptyList(), emptyList(), emptyList())

// ───────── media-index sync ─────────
//
// Three small wrappers around the message-write paths that also keep the
// derived `message_media` index (queried by group-info media drilldowns)
// in sync. The contract is: every place TlonChatRepo persists or
// soft-deletes a [MessageEntity] goes through one of these helpers
// instead of touching [MessageDao] directly. This avoids drift between
// the canonical message rows and the derived index.
//
// MediaClassifier.extractMedia returns the rows that *should* exist for
// a given message (based on URLs / image blocks in its story). It
// returns emptyList() for soft-deleted messages, so passing a
// soft-deleted entity here also wipes its media rows correctly.
//
// replaceForMessage is delete-then-insert inside a @Transaction, so it
// handles the edit case (rows change shape on edit) without us needing
// to diff old vs new.

/**
 * Upsert a single message + sync its media-index rows. Use instead of
 * `messages.upsert(...)` whenever the row is being created or its
 * content/isDeleted state can change.
 */
internal suspend fun MessageDao.upsertWithMedia(
    media: MessageMediaDao,
    message: MessageEntity,
) {
    // One transaction for the row and its media, as a page's are.
    upsertPage(media, listOf(message.normalized().searchable()))
}

/**
 * Upsert a batch of messages + sync each one's media-index rows, in one
 * transaction, writing only what differs from what is stored.
 */
internal suspend fun MessageDao.upsertAllWithMedia(
    media: MessageMediaDao,
    messages: List<MessageEntity>,
) {
    if (messages.isEmpty()) return
    // ponytail: an unchanged row keeps its media rows, so a MediaClassifier
    // change reaches stored rows only through a reindex (MediaBackfillWorker).
    val fresh = changedOf(messages)
    if (fresh.isNotEmpty()) upsertPage(media, fresh)
}

/**
 * Soft-delete one message + wipe its media-index rows. We pass an
 * empty list rather than re-extracting because the row's isDeleted
 * flag isn't yet flipped at the in-memory level when callers reach
 * here, and extractMedia keys off the entity's own isDeleted. Empty
 * list is the unambiguous "this message contributes no media"
 * signal.
 */
internal suspend fun MessageDao.softDeleteWithMedia(
    media: MessageMediaDao,
    whom: String,
    id: String,
) {
    // The ship drops a deleted post's thread with it; so does the device.
    for (gone in listOf(id) + replyIds(whom, id)) {
        softDelete(whom, gone)
        dropEmbedding(whom, gone)
        media.replaceForMessage(whom = whom, messageId = gone, rows = emptyList())
    }
}

/**
 * Every bot author in a post, its replies included.
 *
 * A bot carries its own profile inline — a nickname and an avatar the
 * %contacts store knows nothing about, because a bot is not a contact.
 * Collected here, pure, so the repo can write it somewhere the display
 * stack already looks. Humans are skipped: their author is a bare
 * ship, so [PostAuthor.isBot] is false and nothing is emitted.
 */
internal fun botAuthorsIn(post: JsonElement): List<PostAuthor> {
    val obj = post as? JsonObject ?: return emptyList()
    val out = mutableListOf<PostAuthor>()
    (obj["essay"] as? JsonObject)?.get("author").asAuthor()
        ?.takeIf { it.isBot }?.let { out += it }
    val seal = obj["seal"] as? JsonObject
    (seal?.get("replies") as? JsonObject)?.forEach { (_, replyEl) ->
        val reply = replyEl as? JsonObject ?: return@forEach
        (reply["reply-essay"] as? JsonObject)?.get("author").asAuthor()
            ?.takeIf { it.isBot }?.let { out += it }
    }
    return out
}

/**
 * groups-ui's /heads (`channels`: nest, recency, latest; `dms`: whom,
 * recency, latest or null) in init-posts' shape, each chat a map of its
 * one post, so it goes in as init-posts does.
 */
internal fun headsAsPosts(heads: JsonObject): JsonObject = buildJsonObject {
    fun part(name: String, list: String, key: String) = put(name, buildJsonObject {
        (heads[list] as? JsonArray)?.forEach { h ->
            val head = h as? JsonObject ?: return@forEach
            val whom = head[key].asStr() ?: return@forEach
            val latest = head["latest"] as? JsonObject ?: return@forEach
            put(whom, buildJsonObject { put("latest", latest) })
        }
    })
    part("channels", "channels", "nest")
    part("chat", "dms", "whom")
}
