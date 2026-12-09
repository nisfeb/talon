package io.nisfeb.talon.ui

import io.nisfeb.talon.data.ContactEntity
import io.nisfeb.talon.urbit.AdminMember
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MemberFilterTest {
    private fun member(ship: String, admin: Boolean = false) =
        AdminMember(ship = ship, sects = if (admin) setOf("admin") else emptySet(), isAdmin = admin)

    @Test
    fun `blank or punctuation-only queries return the full roster unchanged`() {
        val roster = listOf(member("~zod", admin = true), member("~nec"), member("~bus"))
        val map = ContactMap()
        for (q in listOf("", "   ", "~", ".", "..", "  ~..  ")) {
            assertEquals(roster, filterGroupMembers(roster, q, map), "query='$q'")
        }
    }

    @Test
    fun `ranks exact, prefix, word-boundary substring, mid-word substring, and fuzzy subsequence`() {
        val roster = listOf(
            member("~bostud-tosted"), // fuzzy subsequence for "bot" (b..o..t)
            member("~abbot-mid"),     // mid-word substring "bot"
            member("~mastyr-bottec"), // word-boundary substring "-bot"
            member("~bottec-palnet"), // prefix "bot"
            member("~bot"),           // exact "bot"
            member("~zod"),           // no match
        )
        val filtered = filterGroupMembers(roster, "bot", ContactMap()).map { it.ship }
        assertEquals(
            listOf("~bot", "~bottec-palnet", "~mastyr-bottec", "~abbot-mid", "~bostud-tosted"),
            filtered,
        )
    }

    @Test
    fun `matches patp with or without leading tilde and supports fuzzy subsequence`() {
        val roster = listOf(member("~zod"), member("~sampel-palnet"), member("~mastyr-bottec"))
        val map = ContactMap()
        assertEquals(listOf("~sampel-palnet"), filterGroupMembers(roster, "~sampel", map).map { it.ship })
        assertEquals(listOf("~sampel-palnet"), filterGroupMembers(roster, "splpnt", map).map { it.ship })
        assertEquals(listOf("~mastyr-bottec"), filterGroupMembers(roster, "mbot", map).map { it.ship })
    }

    @Test
    fun `matches contact nicknames including multi-word queries`() {
        val roster = listOf(member("~zod"), member("~sampel-palnet"), member("~nec"))
        val map = ContactMap(
            contacts = listOf(
                ContactEntity("~sampel-palnet", "Sam Bell", null, null),
                ContactEntity("~nec", "Alice Smith", null, null),
            ),
        )
        assertEquals(listOf("~sampel-palnet"), filterGroupMembers(roster, "sam bell", map).map { it.ship })
        assertEquals(listOf("~sampel-palnet"), filterGroupMembers(roster, "sam b", map).map { it.ship })
        assertEquals(listOf("~nec"), filterGroupMembers(roster, "alsm", map).map { it.ship })
        assertEquals(emptyList(), filterGroupMembers(roster, "sam alice", map))
    }

    @Test
    fun `matches comet mnemonym word names with or without leading dots`() {
        val comet = "~satwex-talsyn-dospet-misfeb--dozrym-ridsyn-bospet-misfeb"
        val nym = Mnemonym.forShip(comet)
        assertTrue(!nym.isNullOrBlank(), "expected comet mnemonym")
        val firstWord = nym.trimStart('.').substringBefore('.')
        val roster = listOf(member("~zod"), member(comet), member("~nec"))
        val map = ContactMap()
        assertEquals(listOf(comet), filterGroupMembers(roster, firstWord, map).map { it.ship })
        assertEquals(listOf(comet), filterGroupMembers(roster, "..$firstWord", map).map { it.ship })
    }

    @Test
    fun `finds a single bot at the end of a 2000-member roster`() {
        val roster = (1..1999).map { i ->
            member("~ship-$i-palnet")
        } + member("~spammy-botnet")
        val found = filterGroupMembers(roster, "spmbnt", ContactMap())
        assertEquals(listOf("~spammy-botnet"), found.map { it.ship })
    }

    @Test
    fun `filterShips filters banned ship lists with the same fuzzy rules`() {
        val banned = listOf("~dopzod", "~mastyr-bottec", "~sampel-palnet")
        val map = ContactMap(contacts = listOf(ContactEntity("~dopzod", "Spam Bot", null, null)))
        assertEquals(listOf("~dopzod", "~mastyr-bottec"), filterShips(banned, "bot", map))
        assertEquals(banned, filterShips(banned, "  ", map))
    }
}
