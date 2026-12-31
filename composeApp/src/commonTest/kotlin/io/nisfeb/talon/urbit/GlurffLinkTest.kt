package io.nisfeb.talon.urbit

import io.nisfeb.talon.ui.firstLinkUrl
import io.nisfeb.talon.ui.firstUrbUrl
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class GlurffLinkTest {
    private val note = "note-~2026.12.30..17.24.55..1351"
    private val ref = GlurffRef("~minder-folden", note)
    private val copied = "https://glurff.com/~ref%5B$note%7C~minder-folden%7C~minder-folden's%2520Glurff%5D"

    @Test
    fun readsALinkAsItMayArrive() {
        listOf(
            copied,
            "http://www.glurff.com/~ref%5B$note%7C~minder-folden%7Cx%5D?a=1#b",
            "https://glurff.com/~ref[$note|~minder-folden|a%20b]",
            "https://glurff.com/~ref%255B$note%257C~minder-folden%257Cx%255D",
            // Cut at the name's apostrophe, as a status cuts it, and at a trimmed bracket.
            copied.substringBefore('\''),
            "https://glurff.com/~ref[$note|~minder-folden",
            "urb://~minder-folden/glurff/$note",
            "urb://~minder-folden/glurff/$note/",
        ).forEach { assertEquals(ref, GlurffLink.parse(it), it) }
    }

    @Test
    fun leavesTheRestAlone() {
        listOf(
            "https://glurff.com/",
            "https://glurff.com/guest/",
            "https://notglurff.com/~ref[$note|~zod]",
            "https://glurff.com.evil.io/~ref[$note|~zod]",
            "https://glurff.com/~ref[$note]",
            "https://glurff.com/~ref[$note|~zod&x=1]",
            "https://glurff.com/~ref%5B$note%7C~zod%ZZ",
            // Pages lattice reads.
            "urb://~zod/glurff",
            "urb://~zod/glurff/about",
            "urb://~zod/n/glurff/$note",
            "see $copied",
        ).forEach { assertNull(GlurffLink.parse(it), it) }
    }

    @Test
    fun opensAtTheHostOnEitherSide() {
        assertEquals("https://ship.test/apps/glurff/?w=~minder-folden", ref.pageUrl("https://ship.test/"))
        assertEquals("https://glurff.com/~ref%5B$note%7C~minder-folden%5D", ref.webUrl)
        assertEquals(ref, GlurffLink.parse(ref.webUrl))
        assertEquals(ref, GlurffLink.parse(ref.address))
    }

    @Test
    fun aGlurffsWebLinkKeepsItsPreviewAndItsUrbLinkAsksLatticeNothing() {
        fun parts(text: String) = Story.parse(Json.parseToJsonElement("""[{"inline":[$text]}]"""))
        val web = parts("""{"link":{"href":"$copied","content":"$copied"}}""")
        assertEquals(copied, firstLinkUrl(web))
        val urb = parts(""""come to ${ref.address} and urb://~zod/notes"""")
        assertEquals("urb://~zod/notes", firstUrbUrl(urb))
    }
}
