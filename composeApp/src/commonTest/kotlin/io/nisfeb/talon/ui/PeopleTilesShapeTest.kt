package io.nisfeb.talon.ui

import io.nisfeb.talon.call.PartyMember
import kotlin.test.Test
import kotlin.test.assertEquals

class PeopleTilesShapeTest {
    private fun m(ship: String, speaking: Boolean = false) = PartyMember(id = ship, ship = ship, speaking = speaking)

    @Test
    fun `we are first, a speaker second, and the rest keep the roster's order`() {
        val roster = listOf(m("~bus"), m("~zod"), m("~nec", speaking = true), m("~wet"))
        assertEquals(listOf("~zod", "~nec", "~bus", "~wet"), peopleTileOrder(roster, "~zod").map { it.ship })
    }

    @Test
    fun `when we speak we are shown once, first`() {
        val roster = listOf(m("~bus"), m("~zod", speaking = true), m("~nec", speaking = true))
        assertEquals(listOf("~zod", "~nec", "~bus"), peopleTileOrder(roster, "~zod").map { it.ship })
    }

    @Test
    fun `with no speaker it is us, then the roster's order`() {
        val roster = listOf(m("~bus"), m("~zod"), m("~nec"))
        assertEquals(listOf("~zod", "~bus", "~nec"), peopleTileOrder(roster, "~zod").map { it.ship })
    }

    @Test
    fun `one member gives that member, and a line we are not on keeps its order`() {
        assertEquals(listOf("~bus"), peopleTileOrder(listOf(m("~bus")), "~zod").map { it.ship })
        assertEquals(listOf("~bus", "~nec"), peopleTileOrder(listOf(m("~bus"), m("~nec")), "~zod").map { it.ship })
    }

    @Test
    fun `the headcount keeps the header's words`() {
        assertEquals("1 person on the line", headcountLine(1, 0))
        assertEquals("3 people on the line · 4 listening", headcountLine(3, 4))
        assertEquals("2 people on the line · 1 listening", headcountLine(2, 1))
    }

    @Test
    fun `a muted person is said to be, and an admin's mute outranks their own`() {
        assertEquals(null, muteLabel(m("~zod")))
        assertEquals("Muted", muteLabel(m("~zod").copy(muted = true)))
        assertEquals("Muted by an admin", muteLabel(m("~zod").copy(mutedByAdmin = true)))
        assertEquals("Muted by an admin", muteLabel(m("~zod").copy(muted = true, mutedByAdmin = true)))
    }
}
