package io.nisfeb.talon.urbit

import io.ktor.http.decodeURLPart
import io.ktor.http.encodeURLParameter

/**
 * An address for a thing inside Talon, so a message or a mail thread
 * can be copied and pasted anywhere text goes: a note on an event, a
 * task, another chat. Tapped in Talon, it lands on the thing.
 *
 *   talon://chat/<whom>
 *   talon://chat/<whom>?id=<post>[&parent=<parent>]
 *   talon://mail/<thread>
 *   talon://group/~host/name   a group, which a scan joins
 *   talon://invite/~ship       a ship asking to be invited
 */
sealed interface TalonLink {
    data class Chat(val whom: String) : TalonLink
    data class Message(val whom: String, val id: String, val parentId: String?) : TalonLink
    data class Mail(val threadId: String) : TalonLink
    /** A group by its flag, `~host/name`. */
    data class Group(val flag: String) : TalonLink
    /** A ship asking to be invited to a group. */
    data class InviteMe(val ship: String) : TalonLink
    /** A sticker pack manifest URL (`talon://sticker?manifest=<https-url>`). */
    data class StickerPack(val manifestUrl: String) : TalonLink

    companion object {
        const val SCHEME = "talon://"
        // The ship body is Patp's: moons and comets carry `--`, and a
        // regex without it parses every comet link Talon emits to null.
        private const val SHIP_BODY = "(?:[a-z]{6}|[a-z]{3})(?:--?(?:[a-z]{6}|[a-z]{3}))*"
        private val SHIP = Regex("~$SHIP_BODY")
        private val FLAG = Regex("~$SHIP_BODY/[a-z0-9][a-z0-9-]*")
        private val NEST = Regex("(chat|heap|diary)/~$SHIP_BODY/[a-z0-9][a-z0-9-]*")
        private val CLUB = Regex("0v[0-9a-v]+(\\.[0-9a-v]+)*")

        fun forChat(whom: String): String = "${SCHEME}chat/${whom.encodeURLParameter()}"

        fun forMessage(whom: String, id: String, parentId: String? = null): String =
            "${SCHEME}chat/${whom.encodeURLParameter()}?id=${id.encodeURLParameter()}" +
                (parentId?.let { "&parent=${it.encodeURLParameter()}" } ?: "")

        fun forMail(threadId: String): String = "${SCHEME}mail/${threadId.encodeURLParameter()}"

        fun forGroup(flag: String): String = "${SCHEME}group/${flag.encodeURLParameter()}"

        fun forInviteMe(ship: String): String = "${SCHEME}invite/${ship.encodeURLParameter()}"

        fun forStickerPack(manifestUrl: String): String =
            "${SCHEME}sticker?manifest=${manifestUrl.encodeURLParameter()}"

        /**
         * Tlon's reference to a group, `/1/group/~host/name` (its
         * citeToPath). Tlon's join box takes it, and pasted in a chat in
         * Tlon or Talon it goes out as the group's cite.
         */
        fun groupReference(flag: String): String = "/1/group/$flag"

        /** A group reference standing alone in a message's text; group 1 is the flag. */
        val GROUP_REFERENCE = Regex("(?<!\\S)/1/group/(~$SHIP_BODY/[a-z0-9][a-z0-9-]*)(?!\\S)")

        /**
         * Tlon's reference to a channel post, `/1/chan/<nest>/msg/<post>`
         * or `.../msg/<post>/<reply>` for a reply in its thread (Tlon's
         * citeToPath of contentReferenceToCite), the ids dot-grouped as
         * Tlon writes them. Pasted in a chat in Tlon or Talon it goes out as
         * the post's cite, which both show as a card that opens the post.
         */
        fun messageReference(nest: String, id: String, parentId: String? = null): String =
            "/1/chan/$nest/msg/" + if (parentId != null) "${ud(parentId)}/${ud(id)}" else ud(id)

        /**
         * What "Copy link" on a message copies: Tlon's reference where the
         * message is a channel post, so it becomes a card in Tlon and in
         * Talon. A DM or group DM post has no reference anyone outside it
         * could open, so it stays Talon's own link.
         */
        fun linkFor(whom: String, id: String, parentId: String? = null): String =
            if (NEST.matches(whom)) messageReference(whom, id, parentId) else forMessage(whom, id, parentId)

        /** A message reference standing alone in a message's text; group 1 is the nest, group 2 the where. */
        val CHAN_REFERENCE = Regex("(?<!\\S)/1/chan/((?:chat|heap|diary)/~$SHIP_BODY/[a-z0-9][a-z0-9-]*)(/msg/[0-9][0-9.]*(?:/[0-9][0-9.]*)?)(?!\\S)")

        /** An @ud as Tlon writes it in a reference: digits grouped by threes with dots. */
        private fun ud(id: String): String = id.replace(".", "").reversed().chunked(3).joinToString(".").reversed()

        /** The group a typed or pasted code names: `~host/name`, Tlon's reference to it, or Talon's group link. */
        fun groupFlag(code: String): String? {
            val t = code.trim()
            (parse(t) as? Group)?.let { return it.flag }
            return t.removePrefix("/1/group/").takeIf { FLAG.matches(it) }
        }

        fun isTalonUrl(s: String): Boolean = s.trim().startsWith(SCHEME, ignoreCase = true)

        /** The thing an address names, or null for one that is not ours. */
        fun parse(uri: String): TalonLink? {
            val t = uri.trim()
            if (!t.startsWith(SCHEME, ignoreCase = true)) return null
            val rest = t.substring(SCHEME.length)
            val path = rest.substringBefore('?')
            val query = rest.substringAfter('?', "").split('&').filter { it.contains('=') }
                .associate { it.substringBefore('=') to it.substringAfter('=').decodeURLPart() }
            return when {
                path.startsWith("chat/") -> {
                    val whom = path.removePrefix("chat/").decodeURLPart()
                    // whom names a conversation: a ship, a channel nest,
                    // or a club — the same shapes the rest of the app
                    // insists on, so a garbage link can't open a
                    // conversation that doesn't exist.
                    if (!(SHIP.matches(whom) || NEST.matches(whom) || CLUB.matches(whom))) return null
                    val id = query["id"]
                    when {
                        id == null && query["parent"] == null -> Chat(whom)
                        id.isNullOrBlank() -> null
                        else -> Message(whom, id, query["parent"]?.takeIf { it.isNotBlank() })
                    }
                }
                path.startsWith("mail/") -> path.removePrefix("mail/").decodeURLPart().takeIf { it.isNotBlank() }?.let { Mail(it) }
                path.startsWith("group/") -> path.removePrefix("group/").decodeURLPart().takeIf { FLAG.matches(it) }?.let { Group(it) }
                path.startsWith("invite/") -> path.removePrefix("invite/").decodeURLPart().takeIf { SHIP.matches(it) }?.let { InviteMe(it) }
                path == "sticker" || path == "sticker/" -> query["manifest"]
                    ?.takeIf { isSafeRemoteHttpsUrl(it) }
                    ?.let { StickerPack(it) }
                else -> null
            }
        }
    }
}
