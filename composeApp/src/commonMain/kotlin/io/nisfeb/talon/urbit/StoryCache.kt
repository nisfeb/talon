package io.nisfeb.talon.urbit

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

/**
 * Process-wide cache of (messageId → rendered Story parts).
 * LazyColumn row recompositions are free after the first render.
 * The cache re-parses when a message's contentJson changes (e.g. after
 * an edit) — otherwise edits arrive in Room but never repaint.
 *
 * Bounded LRU (cap = [MAX_ENTRIES] per cache) so a long session over a
 * large archive doesn't accumulate every rendered message indefinitely.
 * Stale-detection is cheap: we hash the contentJson with [String.hashCode]
 * (effectively content-addressed for this purpose, since edits are rare
 * and a hash collision just causes a re-parse on the next render —
 * never an incorrect display).
 *
 * The hot apply path (PostIngest) calls [warm] with the JsonElement
 * it just built, so the first render skips the JSON re-parse. Only
 * messages we never warm (e.g. legacy rows loaded straight from the DB
 * without going through PostIngest) take the parse hit on first read.
 */
object StoryCache {
    private val json = Json { ignoreUnknownKeys = true }

    /** Per-cache cap. Each entry is roughly contentHash + List<StoryPart>;
     *  list contents are AnnotatedStrings so a few KB each on average. At
     *  4096 entries we're at single-digit MB. Tune up if a power user
     *  scrolls through hundreds of channels in one session. */
    private const val MAX_ENTRIES = 4096

    /** Access-order LRU. Plain [LinkedHashMap] (insertion-order) plus
     *  manual move-to-most-recent on touch and eldest-eviction on
     *  overflow — Kotlin/Native has no `LinkedHashMap(accessOrder=true)`
     *  / `removeEldestEntry` (those are java.util). Guarded by [lock]. */
    private class Lru<V>(private val maxEntries: Int) {
        private val map = LinkedHashMap<String, V>()
        operator fun get(key: String): V? {
            val v = map.remove(key) ?: return null
            map[key] = v // reinsert → most-recently-used
            return v
        }
        operator fun set(key: String, value: V) {
            map.remove(key)
            map[key] = value
            while (map.size > maxEntries) {
                val eldest = map.keys.firstOrNull() ?: break
                map.remove(eldest)
            }
        }
        fun remove(key: String) { map.remove(key) }
    }

    /**
     * Rendered parts embed the reader's chosen names for any mentions,
     * so the key has to move when those names would change — otherwise
     * a nickname edit (or flipping the naming setting) keeps serving
     * text rendered under the old policy.
     */
    private fun cacheKey(contentJson: String): Int =
        contentJson.hashCode() * 31 + io.nisfeb.talon.ui.ShipNames.generation.value

    private val parts = Lru<Pair<Int, List<StoryPart>>>(MAX_ENTRIES)
    private val previews = Lru<Pair<Int, String>>(MAX_ENTRIES)
    private val lock = SynchronizedObject()

    /**
     * Pre-warm the parts cache with an already-parsed [tree]. Called by
     * PostIngest the moment a new message arrives, so the first render
     * doesn't have to re-parse the JSON we just stringified for SQLite.
     * No-op when the cache already holds a current entry for [id].
     */
    fun warm(id: String, contentJson: String, tree: JsonElement) {
        val hash = cacheKey(contentJson)
        synchronized(lock) {
            val existing = parts[id]
            if (existing != null && existing.first == hash) return
            val freshParts = runCatching { Story.parse(tree) }.getOrDefault(emptyList())
            parts[id] = hash to freshParts
            previews.remove(id)
        }
    }

    fun partsFor(id: String, contentJson: String): List<StoryPart> {
        val hash = cacheKey(contentJson)
        synchronized(lock) {
            val cached = parts[id]
            if (cached != null && cached.first == hash) return cached.second
        }
        // Parse outside the lock — JSON parsing is the expensive part.
        val fresh = runCatching { Story.parse(json.parseToJsonElement(contentJson)) }
            .getOrDefault(emptyList())
        synchronized(lock) {
            parts[id] = hash to fresh
            previews.remove(id)
        }
        return fresh
    }

    /** [textFor] with a notebook post's title in front, which lives
     *  on the row, not in the content, and is often all the post says. */
    fun previewFor(m: io.nisfeb.talon.data.MessageEntity): String {
        val body = textFor(m.id, m.contentJson)
        val title = m.title?.trim().orEmpty()
        return when {
            title.isEmpty() -> body
            body.isBlank() -> title
            else -> "$title: $body"
        }
    }

    fun textFor(id: String, contentJson: String): String {
        val hash = cacheKey(contentJson)
        synchronized(lock) {
            val cached = previews[id]
            if (cached != null && cached.first == hash) return cached.second
        }
        val text = flatten(partsFor(id, contentJson)) { it.text }
        synchronized(lock) {
            previews[id] = hash to text
        }
        return text
    }

    /**
     * [textFor] with each link cut short on screen given its whole address:
     * for Copy text, a new event's notes and the assistant's reads. Previews
     * (the chat list, quotes, cites, notifications) keep the cut form.
     */
    fun copyTextFor(id: String, contentJson: String): String =
        flatten(partsFor(id, contentJson), ::withAddresses)

    private fun flatten(
        parts: List<StoryPart>,
        words: (androidx.compose.ui.text.AnnotatedString) -> String,
    ): String =
        parts.joinToString("\n") { part ->
            when (part) {
                is StoryPart.Text -> words(part.text)
                is StoryPart.Image -> part.alt?.takeIf { it.isNotBlank() } ?: "[image]"
                is StoryPart.Sticker -> stickerPlainText(part.emoji)
                is StoryPart.Code -> "```\n${part.code}\n```"
                is StoryPart.Table -> (listOf(part.header) + part.rows)
                    .joinToString("\n") { row -> row.joinToString(" | ") { it.text } }
                is StoryPart.LinkPreview -> part.title ?: part.url
                is StoryPart.Citation -> part.label
                is StoryPart.TzWidget -> "[tz]"
                is StoryPart.CalWidget -> "📅 ${part.title}"
                is StoryPart.PollWidget -> "📊 ${part.question}"
                is StoryPart.LocWidget -> "📍 ${part.lat}, ${part.lng}"
            }
        }.trim()
}

/**
 * [text] with each link drawn as its address cut short given the whole
 * address back. The cut is for the screen only: Copy text, a new event's
 * notes and the assistant's reads all got "example.com/a/long/p…" in
 * place of the link. A link its author named keeps the name.
 */
internal fun withAddresses(text: androidx.compose.ui.text.AnnotatedString): String {
    val links = text.getStringAnnotations(URL_TAG, 0, text.length).sortedBy { it.start }
    if (links.isEmpty()) return text.text
    val out = StringBuilder()
    var at = 0
    for (link in links) {
        if (link.start < at) continue
        val shown = text.text.substring(link.start, link.end)
        out.append(text.text, at, link.start)
        out.append(if (shown != link.item && shown == shortLinkLabel(link.item)) link.item else shown)
        at = link.end
    }
    out.append(text.text, at, text.length)
    return out.toString()
}
