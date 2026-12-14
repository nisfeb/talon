package io.nisfeb.talon.data

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import androidx.compose.ui.text.AnnotatedString
import io.nisfeb.talon.urbit.MENTION_TAG
import io.nisfeb.talon.urbit.Story
import io.nisfeb.talon.urbit.StoryPart
import io.nisfeb.talon.urbit.URL_TAG
import kotlinx.serialization.json.Json
import kotlinx.coroutines.flow.Flow

@Dao
abstract class MessageDao {
    /**
     * Upsert a single message. Strips dot-grouping from id + parentId
     * before the write so a dotted id can never reach the DB — that
     * bug has burnt us twice (DMs doubled across the full history when
     * SSE and bootstrap stored the same post under two keys). This is
     * the last-line-of-defense guard; all our ingest paths should also
     * normalize, but if one regresses, the DAO still keeps the DB sane.
     */
    open suspend fun upsert(message: MessageEntity) {
        upsertRaw(message.normalized().searchable())
    }

    open suspend fun upsertAll(messages: List<MessageEntity>) {
        upsertAllRaw(messages.map { it.normalized().searchable() })
    }

    @Query("SELECT * FROM messages WHERE searchText IS NULL LIMIT :limit")
    protected abstract suspend fun unsearchable(limit: Int): List<MessageEntity>

    @Query("UPDATE messages SET searchText = :text WHERE whom = :whom AND id = :id")
    protected abstract suspend fun setSearchText(whom: String, id: String, text: String)

    /**
     * Forget the search text of rows that may hold a link or a mention,
     * for [fillSearchText] to write again: their addresses and @p were not
     * in it ([SEARCH_TEXT_EXTRAS_MARK]).
     */
    @Query("UPDATE messages SET searchText = NULL WHERE contentJson LIKE '%://%' OR contentJson LIKE '%~%'")
    abstract suspend fun forgetLinkSearchText(): Int

    /**
     * Give up to [limit] rows stored before [MessageEntity.searchText]
     * existed their text. Returns how many it did; call until 0.
     */
    @Transaction
    open suspend fun fillSearchText(limit: Int): Int {
        val rows = unsearchable(limit)
        rows.forEach { setSearchText(it.whom, it.id, searchTextOf(it.contentJson, it.title)) }
        return rows.size
    }

    @Upsert
    protected abstract suspend fun upsertRaw(message: MessageEntity)

    @Upsert
    protected abstract suspend fun upsertAllRaw(messages: List<MessageEntity>)

    @Query("SELECT * FROM messages WHERE whom = :whom AND id IN (:ids)")
    protected abstract suspend fun getMany(whom: String, ids: List<String>): List<MessageEntity>

    /**
     * [messages] as they would be stored, less those stored exactly so.
     * A page read again (a chat opened, a catch-up) rewrote every row and
     * woke every screen watching the table, for nothing new.
     */
    open suspend fun changedOf(messages: List<MessageEntity>): List<MessageEntity> {
        val incoming = messages.map { it.normalized() }
        val stored = HashMap<Pair<String, String>, MessageEntity>(incoming.size)
        for ((whom, rows) in incoming.groupBy { it.whom }) {
            for (ids in rows.map { it.id }.chunked(500)) getMany(whom, ids).forEach { stored[it.whom to it.id] = it }
        }
        // Compared without the search text, which is a parse of the whole
        // story: only a row that changed pays for one. A row stored before
        // search text existed gets it from fillSearchText instead.
        return incoming.filter { stored[it.whom to it.id]?.copy(searchText = null) != it }.map { it.searchable() }
    }

    /**
     * Rows as [changedOf] gives them, and their media, in one transaction:
     * one commit and one wake for the screens, where each row's media was
     * a transaction of its own.
     */
    @Transaction
    open suspend fun upsertPage(media: MessageMediaDao, messages: List<MessageEntity>) {
        upsertAllRaw(messages)
        for (m in messages) media.replaceForMessage(m.whom, m.id, io.nisfeb.talon.urbit.MediaClassifier.extractMedia(m))
    }

    /**
     * The row stays, as the tombstone the ship keeps, but none of what was
     * said: a post deleted for everyone, by its author, an admin or a
     * group's disappearing messages, is not left readable on the device.
     */
    @Query("UPDATE messages SET isDeleted = 1, contentJson = '[]', searchText = '', title = NULL, image = NULL WHERE whom = :whom AND id = :id")
    abstract suspend fun softDelete(whom: String, id: String)

    /** A post's live replies: its thread, which goes when it does. */
    @Query("SELECT id FROM messages WHERE whom = :whom AND parentId = :id AND isDeleted = 0")
    abstract suspend fun replyIds(whom: String, id: String): List<String>

    /** A deleted post's embedding: semantic search must not find what it said. */
    @Query("DELETE FROM message_embeddings WHERE whom = :whom AND id = :id")
    abstract suspend fun dropEmbedding(whom: String, id: String)

    /**
     * Top-level messages in one conversation sent from [fromMs] on, oldest
     * first: a chat's window. The whole conversation was read and its rows
     * rebuilt on every write to the table.
     */
    @Query("""
        SELECT * FROM messages
        WHERE whom = :whom AND isDeleted = 0 AND parentId IS NULL AND sentMs >= :fromMs
        ORDER BY sentMs ASC
    """)
    abstract fun streamFrom(whom: String, fromMs: Long): Flow<List<MessageEntity>>

    /** When the top-level post [skip] after the newest was sent; null with no more kept. */
    @Query("""
        SELECT sentMs FROM messages
        WHERE whom = :whom AND isDeleted = 0 AND parentId IS NULL
        ORDER BY sentMs DESC LIMIT 1 OFFSET :skip
    """)
    abstract suspend fun sentMsAfterNewest(whom: String, skip: Int): Long?

    /** Top-level messages in one conversation, oldest first. */
    @Query("""
        SELECT * FROM messages
        WHERE whom = :whom AND isDeleted = 0 AND parentId IS NULL
        ORDER BY sentMs ASC
    """)
    abstract fun stream(whom: String): Flow<List<MessageEntity>>

    /** Replies under a given parent, oldest first. */
    @Query("""
        SELECT * FROM messages
        WHERE whom = :whom AND parentId = :parentId AND isDeleted = 0
        ORDER BY sentMs ASC
    """)
    abstract fun streamReplies(whom: String, parentId: String): Flow<List<MessageEntity>>

    @Query(
        """
        SELECT * FROM messages
        WHERE whom = :whom AND parentId = :parentId AND isDeleted = 0
        ORDER BY sentMs ASC
        """,
    )
    abstract suspend fun repliesSnapshot(whom: String, parentId: String): List<MessageEntity>

    /** One specific message by key. Used to render the thread's parent row. */
    @Query("SELECT * FROM messages WHERE whom = :whom AND id = :id LIMIT 1")
    abstract fun streamOne(whom: String, id: String): Flow<MessageEntity?>

    /** Synchronous-from-suspend lookup. */
    @Query("SELECT * FROM messages WHERE whom = :whom AND id = :id LIMIT 1")
    abstract suspend fun getOne(whom: String, id: String): MessageEntity?

    /**
     * Look up a post by its @da suffix within a conversation. Tlon cite
     * `where` paths reference posts by bare @da (not the full
     * "~author/<da>" key we store), so we suffix-match on id.
     */
    @Query("SELECT * FROM messages WHERE whom = :whom AND (id = :da OR id LIKE '%/' || :da) LIMIT 1")
    abstract suspend fun findByDa(whom: String, da: String): MessageEntity?

    /**
     * A DM or group DM post by its number, in whichever conversation holds
     * it. Talon's quote of a DM names the chat as its sender saw it, which
     * for the other side is their own ship, where the post is not.
     */
    @Query("SELECT * FROM messages WHERE id LIKE '%/' || :da AND whom NOT LIKE '%/%' LIMIT 1")
    abstract suspend fun findDmByDa(da: String): MessageEntity?

    /** Oldest non-deleted server top-level post id for a conversation (pagination cursor). */
    @Query("""
        SELECT id FROM messages
        WHERE whom = :whom AND isDeleted = 0 AND parentId IS NULL AND id NOT LIKE 'local_%'
        ORDER BY sentMs ASC LIMIT 1
    """)
    abstract suspend fun oldestIdFor(whom: String): String?

    /** Newest N top-level messages for a conversation, newest first. */
    @Query("""
        SELECT * FROM messages
        WHERE whom = :whom AND isDeleted = 0 AND parentId IS NULL
        ORDER BY sentMs DESC
        LIMIT :count
    """)
    abstract suspend fun latestFor(whom: String, count: Int): List<MessageEntity>

    /** Newest N messages (top-level OR replies) for a conversation, newest
     *  first. Used by the Mentions tab's true-mention filter — %activity's
     *  notify-count includes reply mentions, so the scan needs to cover
     *  the thread tree, not just top-level posts. */
    @Query("""
        SELECT * FROM messages
        WHERE whom = :whom AND isDeleted = 0
        ORDER BY sentMs DESC
        LIMIT :count
    """)
    abstract suspend fun latestAnyFor(whom: String, count: Int): List<MessageEntity>

    /** Whether [author] has replied in the thread under [parentId]. */
    @Query("SELECT EXISTS(SELECT 1 FROM messages WHERE whom = :whom AND parentId = :parentId AND author = :author AND isDeleted = 0)")
    abstract suspend fun hasReplyBy(whom: String, parentId: String, author: String): Boolean

    /** When the newest message kept here was sent; null when none is. */
    @Query("SELECT MAX(sentMs) FROM messages")
    abstract suspend fun newestSentMs(): Long?

    /** Newest non-deleted top-level post id for a conversation (refresh cursor). */
    @Query("""
        SELECT id FROM messages
        WHERE whom = :whom AND isDeleted = 0 AND parentId IS NULL
        ORDER BY sentMs DESC, id DESC LIMIT 1
    """)
    abstract suspend fun newestIdFor(whom: String): String?

    /**
     * The messages just before [beforeMs] in one conversation, newest
     * first, ours among them: a reply reads right only with what it
     * answers. Callers reverse it for the oldest first.
     */
    @Query("""
        SELECT * FROM messages
        WHERE whom = :whom AND isDeleted = 0 AND parentId IS NULL AND sentMs < :beforeMs
        ORDER BY sentMs DESC LIMIT :limit
    """)
    abstract suspend fun before(whom: String, beforeMs: Long, limit: Int): List<MessageEntity>

    /** Other people's posts after [sinceMs] and before [beforeMs], newest first: what a cursor has already walked. */
    @Query("""
        SELECT * FROM messages
        WHERE isDeleted = 0 AND parentId IS NULL AND sentMs > :sinceMs AND sentMs < :beforeMs AND author != :notAuthor
        ORDER BY sentMs DESC LIMIT :limit
    """)
    abstract suspend fun postsBetween(sinceMs: Long, beforeMs: Long, notAuthor: String, limit: Int): List<MessageEntity>

    /**
     * Remove stale optimistic-insert rows for a channel where id still
     * starts with "~". Channel post ids from the ship are raw @ud; any
     * leading-tilde row is a ghost from a pre-fix local send whose
     * echo arrived under a different id. Safe because %channels never
     * assigns author-prefixed ids.
     */
    // Only a row with no send-state: this runs on every refresh of the
    // conversation, opening it included. A pending post is in flight and
    // its send marks it queued or failed next; a queued one waits for the
    // ship; a failed one says "Not sent". Deleted, each was lost unseen.
    @Query("DELETE FROM messages WHERE whom = :whom AND (id LIKE '~%' OR id LIKE 'local_%') AND status IS NULL")
    abstract suspend fun purgeStaleLocalIds(whom: String)

    /**
     * Our posts still marked in flight when the app starts: no send of
     * theirs can be running, so they wait with the queue, whose drain asks
     * the ship whether each landed before sending it again.
     */
    @Query("UPDATE messages SET status = 'queued' WHERE status = 'pending'")
    abstract suspend fun requeueStalePending(): Int

    /**
     * Repair any optimistic local row written before `ourPatp` was known
     * (`author = ''`) so it attributes to the signed-in ship and reaps cleanly.
     */
    @Query("UPDATE messages SET author = :author WHERE id LIKE 'local_%' AND author = ''")
    abstract suspend fun repairBlankLocalAuthors(author: String): Int

    /**
     * Our messages waiting for the ship (status "queued"), oldest first, the
     * order they go out in. Not one deleted here: the drain sent those too.
     */
    @Query("SELECT * FROM messages WHERE status = 'queued' AND isDeleted = 0 ORDER BY sentMs ASC")
    abstract suspend fun queued(): List<MessageEntity>

    /** How many of one conversation's messages are waiting for the ship. */
    @Query("SELECT COUNT(*) FROM messages WHERE whom = :whom AND status = 'queued' AND isDeleted = 0")
    abstract suspend fun queuedIn(whom: String): Int

    /** A conversation's messages, all of them: one the ship no longer has. */
    @Query("DELETE FROM messages WHERE whom = :whom")
    abstract suspend fun deleteConversation(whom: String)

    /** Whether anything of a conversation is kept here. */
    @Query("SELECT EXISTS(SELECT 1 FROM messages WHERE whom = :whom)")
    abstract suspend fun hasConversation(whom: String): Boolean

    /** How many messages are waiting for the ship. */
    @Query("SELECT COUNT(*) FROM messages WHERE status = 'queued' AND isDeleted = 0")
    abstract fun queuedCount(): Flow<Int>

    /**
     * Whether the ship's own copy of our post sent at [sentMs] is here: a
     * row by [author] at that time under an id the ship gave it. A queued
     * channel post that has one got there, whatever the write that timed
     * out said, and is not sent again.
     */
    @Query("SELECT COUNT(*) FROM messages WHERE whom = :whom AND author = :author AND sentMs = :sentMs AND id NOT LIKE 'local_%' AND isDeleted = 0")
    abstract suspend fun shipCopyCount(whom: String, author: String, sentMs: Long): Int

    /**
     * Find every (whom, id) whose id contains a dot. Used by the
     * one-shot dotted-id dedupe migration on startup. Returns the
     * rows themselves so callers can re-insert them under their
     * normalized id.
     */
    @Query("SELECT * FROM messages WHERE id LIKE '%.%'")
    abstract suspend fun findDottedIdRows(): List<MessageEntity>

    /** Hard-delete one specific (whom, id) — used during dedupe. */
    @Query("DELETE FROM messages WHERE whom = :whom AND id = :id")
    abstract suspend fun hardDelete(whom: String, id: String)

    /**
     * Every row, [limit] at a time in key order, after ([whom], [id]) (""
     * and "" for the first page), soft-deleted ones included so the
     * embedding indexer can mark them seen. Found by the primary key: an
     * OFFSET read every row before the page again, so a pass was quadratic.
     */
    @Query("SELECT * FROM messages WHERE (whom, id) > (:whom, :id) ORDER BY whom, id LIMIT :limit")
    abstract suspend fun pageAfter(whom: String, id: String, limit: Int): List<MessageEntity>

    /**
     * Reap our own `local_*` optimistic-insert twin for a post that the
     * server just echoed back under its own id. Scoped to (whom,
     * author, sentMs) so it only targets the exact matching twin.
     */
    @Query("""
        DELETE FROM messages
        WHERE whom = :whom
          AND (author = :author OR author = '')
          AND sentMs = :sentMs
          AND id LIKE 'local_%'
    """)
    abstract suspend fun reapLocalTwin(whom: String, author: String, sentMs: Long): Int

    /**
     * Fallback reap for our own echo when [reapLocalTwin]'s exact
     * (whom, author, sentMs) match found nothing — e.g. the host didn't
     * round-trip essay.sent byte-for-byte. Removes the single oldest
     * still-pending local twin for this channel. Echoes arrive in
     * send order, so oldest-first is the right one; the caller only
     * invokes this after confirming an exact miss, so a re-delivered
     * echo (whose twin is already gone) can't clobber a different
     * in-flight post.
     *
     * Only a top-level post in flight, and none sent after the echo's
     * own [sentMs] (a second either way, the skew this is for): a queued
     * or failed post, a reply, or a later post was reaped by the echo of
     * one sent from another device, and never went.
     */
    @Query("""
        DELETE FROM messages
        WHERE whom = :whom AND id = (
            SELECT id FROM messages
            WHERE whom = :whom AND (author = :author OR author = '') AND id LIKE 'local_%'
              AND status = 'pending' AND parentId IS NULL AND sentMs <= :sentMs + 1000
            ORDER BY sentMs ASC LIMIT 1
        )
    """)
    abstract suspend fun reapOldestLocalTwin(whom: String, author: String, sentMs: Long): Int

    /**
     * Set the send-state column for one row. The send path marks a
     * row "failed" when the ship refuses it; sent is implicit, by the
     * local twin getting reaped. The id is undotted as [upsert] stores
     * it, or a dotted DM id would match no row.
     */
    open suspend fun setStatus(whom: String, id: String, status: String?) =
        setStatusRaw(whom, id.replace(".", ""), status)

    @Query("UPDATE messages SET status = :status WHERE whom = :whom AND id = :id")
    protected abstract suspend fun setStatusRaw(whom: String, id: String, status: String?)

    /**
     * Per-parent reply digest: count, most-recent reply timestamp, and
     * the author of that most-recent reply. Drives the thread indicator
     * under each top-level message (`"$N replies · author · 2m ago"`
     * with an avatar). `lastAuthor` is the patp of the most-recent
     * replier — pulled via correlated subquery so the row matches the
     * MAX(sentMs)'s author rather than the first one GROUP BY happens
     * to pick. Always populated when count > 0 (rows with zero replies
     * never appear in this query because of the `parentId IS NOT NULL`
     * filter).
     */
    @Query("""
        SELECT m.parentId AS postId,
               COUNT(*) AS count,
               MAX(m.sentMs) AS lastSentMs,
               (SELECT r.author FROM messages r
                WHERE r.whom = :whom
                  AND r.parentId = m.parentId
                  AND r.isDeleted = 0
                ORDER BY r.sentMs DESC, r.id DESC
                LIMIT 1) AS lastAuthor
        FROM messages m
        WHERE m.whom = :whom AND m.parentId IS NOT NULL AND m.isDeleted = 0
        GROUP BY m.parentId
    """)
    abstract fun streamReplyCounts(whom: String): Flow<List<ReplyCount>>

    /**
     * Latest top-level message per conversation — drives the DM list.
     * One row per whom, id the tiebreaker when two posts share a sentMs
     * (scry replies, bulk imports). The subquery runs once a conversation
     * (the distinct whoms come off the index), where it ran once a
     * message, every write. Collect [latestPerConversation], which shares
     * one run among every screen.
     */
    @Query("""
        SELECT m.* FROM (SELECT DISTINCT whom FROM messages) w
        JOIN messages m ON m.rowid = (
            SELECT m2.rowid FROM messages m2
            WHERE m2.whom = w.whom AND m2.parentId IS NULL AND m2.isDeleted = 0
            ORDER BY m2.sentMs DESC, m2.id DESC
            LIMIT 1
        )
        ORDER BY m.sentMs DESC
    """)
    abstract fun conversationLatest(): Flow<List<MessageEntity>>

    /**
     * Substring search across messages' titles and words as shown
     * ([MessageEntity.searchText]). It matched the story JSON once, so
     * "ship", "link" or "break" found every mention, link and line break.
     *
     * Callers MUST pre-escape the needle via [escapeLikeNeedle] — without
     * it, queries containing `%` or `_` produce wrong results (search
     * for "100%" returns every message). The ESCAPE clause below tells
     * SQLite that `\` is a literal-prefix marker.
     */
    @Query("""
        SELECT * FROM messages
        WHERE isDeleted = 0
          AND COALESCE(searchText, contentJson) LIKE '%' || :needle || '%' ESCAPE '\' COLLATE NOCASE
        ORDER BY sentMs DESC
        LIMIT 100
    """)
    abstract fun search(needle: String): Flow<List<MessageEntity>>

    /**
     * Search with the operator-aware shape parsed by
     * [io.nisfeb.talon.ui.parseSearchFilter]. Each filter value is
     * NULL-checked at the SQL level so callers pass NULL for
     * "operator absent" — the conditional plan is the same query,
     * just unfilters the unused legs. Boolean flags use 0/1 for the
     * same reason: SQLite doesn't have a real Boolean.
     *
     * `hasImage` covers Photo / Gif / Video together (the user just
     * wants "messages with an image-shaped attachment"). `hasLink`
     * covers Link.
     *
     * Limit 100 mirrors the existing [search] cap so a worst-case
     * query stays bounded.
     */
    @Query("""
        SELECT * FROM messages m
        WHERE m.isDeleted = 0
          AND (
            :needle IS NULL
            OR COALESCE(m.searchText, m.contentJson) LIKE '%' || :needle || '%' ESCAPE '\' COLLATE NOCASE
          )
          AND (:fromShip IS NULL OR m.author = :fromShip)
          AND (:inWhom IS NULL OR m.whom = :inWhom)
          AND (:sinceMs IS NULL OR m.sentMs >= :sinceMs)
          AND (
            :hasImage = 0
            OR EXISTS (
              SELECT 1 FROM message_media mm
              WHERE mm.whom = m.whom
                AND mm.messageId = m.id
                AND mm.category IN ('Photo', 'Gif', 'Video')
            )
          )
          AND (
            :hasLink = 0
            OR EXISTS (
              SELECT 1 FROM message_media mm
              WHERE mm.whom = m.whom
                AND mm.messageId = m.id
                AND mm.category = 'Link'
            )
          )
        ORDER BY m.sentMs DESC
        LIMIT 100
    """)
    abstract fun searchFiltered(
        needle: String?,
        fromShip: String?,
        inWhom: String?,
        sinceMs: Long?,
        hasImage: Int,
        hasLink: Int,
    ): Flow<List<MessageEntity>>

}

data class ReplyCount(
    val postId: String,
    val count: Int,
    /** Wall-clock ms of the freshest reply in this thread. 0 when the
     *  query somehow returns a count > 0 with no rows — defensive only;
     *  Room guarantees these line up. */
    val lastSentMs: Long = 0L,
    /** Patp of the author of the freshest reply. Empty when unknown
     *  (same defensive caveat as [lastSentMs]). */
    val lastAuthor: String = "",
)

/**
 * Force id + parentId to their canonical undotted form. The whole app
 * only reads / writes undotted ids; wire payloads carry dotted @ud so
 * any ingest path that forgets to strip dots produces a phantom twin.
 */
internal fun MessageEntity.searchable(): MessageEntity = copy(searchText = searchTextOf(contentJson, title))

/**
 * Set once rows written before links' addresses and mentions' @p joined
 * the search text have been given theirs again.
 */
internal const val SEARCH_TEXT_EXTRAS_MARK = "search-text-extras"

/** Set once every row has its search text: writes fill their own from then on. */
internal const val SEARCH_TEXT_FILLED_MARK = "search-text-filled"

/** Starts the line of what search finds beside the words shown: see [shownWordsOf]. */
private const val SEARCH_EXTRAS = "\n\u001F"

/**
 * The title and the words a reader sees, for search. Not the story JSON,
 * and not the placeholders previews use ("[image]" would match "image").
 * After them, on a line of its own, what the words stand for and do not
 * show: a link's address where its label is cut short or named otherwise,
 * and a mention's @p where it reads as a nickname. Search for the address
 * or the @p found nothing.
 */
internal fun searchTextOf(contentJson: String, title: String?): String {
    val head = listOfNotNull(title?.trim()?.takeIf { it.isNotEmpty() })
    val parts = runCatching { Story.parse(Json.parseToJsonElement(contentJson)) }.getOrNull()
        ?: return (head + contentJson).joinToString("\n")
    val behind = LinkedHashSet<String>()
    fun seen(text: AnnotatedString): String {
        for (tag in listOf(URL_TAG, MENTION_TAG)) {
            text.getStringAnnotations(tag, 0, text.length).forEach { if (it.item !in text.text) behind += it.item }
        }
        return text.text
    }
    val words = parts.mapNotNull { part ->
        when (part) {
            is StoryPart.Text -> seen(part.text)
            is StoryPart.Code -> part.code
            is StoryPart.Image -> part.alt
            is StoryPart.Sticker -> listOfNotNull(
                part.emoji.takeIf { it.isNotBlank() },
                part.packTitle.takeIf { it.isNotBlank() },
                "sticker",
            ).joinToString(" ")
            is StoryPart.Table -> (listOf(part.header) + part.rows).joinToString("\n") { row -> row.joinToString(" ") { seen(it) } }
            is StoryPart.LinkPreview -> listOfNotNull(part.title, part.url).joinToString(" ")
            is StoryPart.CalWidget -> part.title
            is StoryPart.PollWidget -> (listOf(part.question) + part.options).joinToString("\n")
            else -> null
        }
    }
    val shown = (head + words).joinToString("\n")
    return if (behind.isEmpty()) shown else shown + SEARCH_EXTRAS + behind.joinToString(" ")
}

/**
 * The words of a stored [MessageEntity.searchText], without the addresses
 * and @p search keeps after them: an excerpt reads these.
 */
fun shownWordsOf(searchText: String): String = searchText.substringBefore(SEARCH_EXTRAS)

internal fun MessageEntity.normalized(): MessageEntity {
    val rawId = id
    val rawParent = parentId
    if (!rawId.contains('.') && rawParent?.contains('.') != true) return this
    return copy(
        id = rawId.replace(".", ""),
        parentId = rawParent?.replace(".", ""),
    )
}

/**
 * Escape SQL LIKE wildcards in a user-supplied needle. Pairs with
 * the `ESCAPE '\'` clause on the LIKE queries in [MessageDao].
 * Without this, a search for "100%" matches every message because
 * `%` is a wildcard. Order matters — backslash first, otherwise
 * we double-escape the escapes we're inserting.
 */
fun escapeLikeNeedle(s: String): String =
    s.replace("\\", "\\\\")
        .replace("%", "\\%")
        .replace("_", "\\_")
