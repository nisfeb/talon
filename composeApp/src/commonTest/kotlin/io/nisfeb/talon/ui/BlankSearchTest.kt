package io.nisfeb.talon.ui

import io.nisfeb.talon.data.ContactEntity
import kotlin.test.Test
import kotlin.test.assertEquals

class BlankSearchTest {
    private fun c(ship: String, name: String? = null) = ContactEntity(ship, name, null, null)

    @Test
    fun `only contacts the owner has a chat with are chosen`() {
        val got = searchPeople(listOf(c("~bus", "Bus"), c("~nec", "Nec")), chatted = setOf("~bus", "chat/~x/y"))
        assertEquals(listOf("~bus"), got.map { it.ship })
    }

    @Test
    fun `named ones come before unnamed, then by name without regard to case`() {
        val all = listOf(c("~aaa"), c("~zed", "zed"), c("~bus", "Bus"), c("~nec", "alpha"), c("~bbb"))
        val got = searchPeople(all, chatted = all.map { it.ship }.toSet())
        assertEquals(listOf("~nec", "~bus", "~zed", "~aaa", "~bbb"), got.map { it.ship })
    }

    @Test
    fun `at most six by default, and the cap can be set`() {
        val all = (1..9).map { c("~s$it", "n$it") }
        val chatted = all.map { it.ship }.toSet()
        assertEquals(6, searchPeople(all, chatted).size)
        assertEquals(2, searchPeople(all, chatted, max = 2).size)
    }

    @Test
    fun `a blank name counts as unnamed`() {
        val all = listOf(c("~aaa", " "), c("~bus", "Bus"))
        assertEquals(listOf("~bus", "~aaa"), searchPeople(all, setOf("~aaa", "~bus")).map { it.ship })
    }

    @Test
    fun `the owner's own ship is never in it`() {
        val all = listOf(c("~zod", "Zod"), c("~bus", "Bus"))
        assertEquals(listOf("~bus"), searchPeople(all, setOf("~zod", "~bus"), own = "~zod").map { it.ship })
    }

    @Test
    fun `no chats, or no contacts, give none`() {
        assertEquals(emptyList(), searchPeople(listOf(c("~bus", "Bus")), emptySet()))
        assertEquals(emptyList(), searchPeople(emptyList(), setOf("~bus")))
    }
}
