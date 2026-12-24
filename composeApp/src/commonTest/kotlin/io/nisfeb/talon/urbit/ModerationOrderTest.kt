package io.nisfeb.talon.urbit

import kotlin.test.Test
import kotlin.test.assertEquals

/** Moderation lists the group with something waiting first. */
class ModerationOrderTest {
    private fun g(title: String, waiting: Int) = AdminGroup(
        flag = "~zod/${title.lowercase()}", title = title, description = null, image = null, cover = null,
        members = emptyList(), cordonKind = "open", privacy = null, bannedShips = emptySet(),
        invitedTokenByShip = emptyMap(), directInvitedShips = emptySet(),
        pendingShips = (1..waiting).map { "~s$it" }.toSet(), adminSects = emptySet(),
    )

    @Test
    fun `most requests first, then by title ignoring case`() {
        assertEquals(listOf("B", "C", "A"), waitingFirst(listOf(g("A", 0), g("B", 2), g("C", 1))).map { it.title })
        assertEquals(listOf("apple", "Banana", "cherry"), waitingFirst(listOf(g("cherry", 0), g("apple", 0), g("Banana", 0))).map { it.title })
        assertEquals(listOf("a", "B"), waitingFirst(listOf(g("B", 1), g("a", 1))).map { it.title })
    }

    @Test
    fun `empty stays empty and the input is not changed`() {
        assertEquals(emptyList(), waitingFirst(emptyList()))
        val input = listOf(g("A", 0), g("B", 1))
        waitingFirst(input)
        assertEquals(listOf("A", "B"), input.map { it.title })
    }

    @Test
    fun `a line says how many wait`() {
        assertEquals("Nothing waiting", moderationLine(g("A", 0)))
        assertEquals("1 request", moderationLine(g("A", 1)))
        assertEquals("3 requests", moderationLine(g("A", 3)))
    }
}
