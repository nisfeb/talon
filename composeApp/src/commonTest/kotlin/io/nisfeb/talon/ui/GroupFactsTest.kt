package io.nisfeb.talon.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class GroupFactsTest {
    @Test
    fun `a description and a count are joined`() = assertEquals("About line · 3 members", groupFacts("About line", 3))

    @Test
    fun `only a count`() = assertEquals("3 members", groupFacts(null, 3))

    @Test
    fun `one member is singular`() = assertEquals("1 member", groupFacts(null, 1))

    @Test
    fun `a blank description counts as none`() {
        assertEquals("2 members", groupFacts("   ", 2))
        assertNull(groupFacts("", null))
    }

    @Test
    fun `an answered group with no seats says zero, an unread one says nothing`() {
        assertEquals("0 members", groupFacts(null, 0))
        assertNull(groupFacts(null, null))
    }

    @Test
    fun `only a description`() = assertEquals("About line", groupFacts("  About line ", null))
}
