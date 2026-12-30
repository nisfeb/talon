package io.nisfeb.talon.urbit

import io.ktor.http.decodeURLPart
import io.ktor.http.encodeURLParameter

/**
 * Somebody's Glurff (a pixel world on a ship), as its invite names it: the
 * ship that hosts it and its Noltbook note. A ship hosts one Glurff, so the
 * page needs only the host; glurff.com's links are made of both.
 */
data class GlurffRef(val host: String, val note: String) {
    /** The address without glurff.com in it. */
    val address: String get() = "urb://$host/glurff/$note"

    /** It on [shipUrl], the reader's ship, whose Glurff fetches it from the host. */
    fun pageUrl(shipUrl: String): String = "${GlurffLink.home(shipUrl)}?w=$host"

    /** It on glurff.com, which lets anyone in as a guest. */
    val webUrl: String get() = "https://glurff.com/" + "~ref[$note|$host]".encodeURLParameter()
}

/**
 * Finds a Glurff in a whole link, in either form:
 *
 *  - `https://glurff.com/~ref[note-…|~host|name]`, what Glurff's Copy link
 *    gives, with the ref percent-encoded once, twice or not at all, as
 *    Glurff's own `webRef` (ui/src/lib/note-link.js) reads it;
 *  - `urb://~host/glurff/note-…`. Only a note's id: any other page under
 *    /glurff is lattice's.
 */
object GlurffLink {
    /** Loose on purpose, as FurumLink is: Glurff itself checks the @p. */
    private const val SHIP = "~[a-z]+(?:-[a-z]+)*"
    private const val NOTE = """note-[\w.~-]+"""

    private val WEB = Regex("""^https?://(?:www\.)?glurff\.com/+(~ref\S+)$""", RegexOption.IGNORE_CASE)
    private val URB = Regex("""^urb://($SHIP)/glurff/($NOTE)/?$""")

    // The name is not read, and need not be whole: a name's apostrophe ends
    // the link early in a status, and a closing bracket is trimmed in a message.
    private val REF = Regex("""^~ref\[($NOTE)\|($SHIP)(?:[|\]].*)?$""")

    fun parse(s: String): GlurffRef? {
        val t = s.trim()
        URB.matchEntire(t)?.let { return GlurffRef(host = it.groupValues[1], note = it.groupValues[2]) }
        var ref = WEB.matchEntire(t)?.groupValues?.get(1) ?: return null
        repeat(4) {
            REF.matchEntire(ref)?.let { return GlurffRef(host = it.groupValues[2], note = it.groupValues[1]) }
            ref = runCatching { ref.decodeURLPart() }.getOrNull() ?: return null
        }
        return null
    }

    /** Glurff's page on [shipUrl]; a 404 there is a ship without it. */
    fun home(shipUrl: String): String = "${shipUrl.trimEnd('/')}/apps/glurff/"
}
