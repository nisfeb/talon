package io.nisfeb.talon.ui

import androidx.compose.runtime.staticCompositionLocalOf
import io.nisfeb.talon.util.nowMs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * How an invite went out. [Email] and [TextOpened] were handed to the mail or
 * messages app as a draft, so they read as opened. [Text] was sent by the SMS
 * service. Rows stored before [TextOpened] existed as [Text] still read as sent.
 */
enum class SentVia { Email, Text, Link, TextOpened }

/** An invite sent from this device. [key] is the recipient's `dedupeKey`. */
data class SentInvite(val key: String, val label: String, val how: SentVia, val atMs: Long)

/**
 * The invites this device sent, for the Waiting list on Invites. Device
 * local, not synced, so it has no schema version: a second device does
 * not show them.
 */
interface SentInvites {
    /** Newest first, one per key. */
    val all: StateFlow<List<SentInvite>>
    fun add(invite: SentInvite)
    fun dismiss(key: String)
}

object NoopSentInvites : SentInvites {
    override val all: StateFlow<List<SentInvite>> = MutableStateFlow(emptyList())
    override fun add(invite: SentInvite) {}
    override fun dismiss(key: String) {}
}

class InMemorySentInvites : SentInvites {
    private val held = MutableStateFlow<List<SentInvite>>(emptyList())
    override val all: StateFlow<List<SentInvite>> = held.asStateFlow()
    override fun add(invite: SentInvite) { held.value = (listOf(invite) + held.value.filter { it.key != invite.key }).sortedByDescending { it.atMs } }
    override fun dismiss(key: String) { held.value = held.value.filter { it.key != key } }
}

val LocalSentInvites = staticCompositionLocalOf<SentInvites> { NoopSentInvites }

private const val KEEP_DAYS = 30
private const val PREFIX = "sent-invite:"

@Serializable
private class Stored(val label: String, val how: String, val atMs: Long)

/**
 * [SentInvites] kept in the ship's [DraftStore], under keys no
 * conversation has, so every platform keeps them per ship, across a
 * relaunch, and erases them with the ship, with nothing more to wire.
 * An entry older than 30 days is dropped on load.
 */
class DraftSentInvites(
    private val drafts: DraftStore,
    private val now: () -> Long = ::nowMs,
) : SentInvites {
    private val held = MutableStateFlow(load())
    override val all: StateFlow<List<SentInvite>> = held.asStateFlow()

    private fun load(): List<SentInvite> {
        // A file store fills its state for the active ship when asked for a draft.
        drafts.load(PREFIX)
        val cutoff = now() - KEEP_DAYS * 24L * 60 * 60 * 1000
        return drafts.state.value.mapNotNull { (k, v) ->
            if (!k.startsWith(PREFIX)) return@mapNotNull null
            val s = runCatching { Json.decodeFromString<Stored>(v) }.getOrNull() ?: return@mapNotNull null
            val how = SentVia.entries.firstOrNull { it.name == s.how } ?: return@mapNotNull null
            if (s.atMs < cutoff) { drafts.clear(k); null } else SentInvite(k.removePrefix(PREFIX), s.label, how, s.atMs)
        }.sortedByDescending { it.atMs }
    }

    override fun add(invite: SentInvite) {
        drafts.save(PREFIX + invite.key, Json.encodeToString(Stored(invite.label, invite.how.name, invite.atMs)))
        held.value = (listOf(invite) + held.value.filter { it.key != invite.key }).sortedByDescending { it.atMs }
    }

    override fun dismiss(key: String) {
        drafts.clear(PREFIX + key)
        held.value = held.value.filter { it.key != key }
    }
}
