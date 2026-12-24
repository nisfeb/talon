package io.nisfeb.talon.ui

import io.nisfeb.talon.data.UnreadEntity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * What replaced the daily digest, and why it is not one.
 *
 * The digest recapped a fixed day on an alarm. This is what is new,
 * worked out from what is already in the database and true at the
 * moment it is read.
 */
class WhatsNewTest {

    private val us = "~wex"

    private fun msg(whom: String, author: String, at: Long) =
        io.nisfeb.talon.data.MessageEntity(
            id = "$whom-$at", whom = whom, author = author, sentMs = at,
            contentJson = "", kind = "chat",
        )

    private fun unread(count: Int, notify: Int = 0) =
        UnreadEntity(whom = "", count = count, notifyCount = notify, recencyMs = 0)

    /** Each row under its own conversation, as the database keeps it. */
    private fun keyed(unreads: Map<String, UnreadEntity>) = unreads.mapValues { (whom, u) -> u.copy(whom = whom) }

    private fun run(
        latest: List<io.nisfeb.talon.data.MessageEntity>,
        unreads: Map<String, UnreadEntity>,
        mail: List<NewMail> = emptyList(),
        invites: List<String> = emptyList(),
        limit: Int = 10,
    ) = whatsNew(latest, keyed(unreads), mail, invites, us, limit, { it }, { "said something" })

    @Test
    fun `an action sits with the mentions, ahead of the unread`() {
        val rows = whatsNew(
            listOf(msg("~dalsyd", "~dalsyd", 100), msg("chat/~nec/general", "~nec", 200)),
            keyed(mapOf("~dalsyd" to unread(1), "chat/~nec/general" to unread(1, notify = 1))),
            emptyList(), emptyList(), us, 10, { it }, { "said" },
            actions = listOf(NewAction("a1", "task", "Call the shop", "claude-code", "Thu 24 Sep")),
        )
        assertEquals(listOf(NewKind.MENTION, NewKind.ACTION, NewKind.UNREAD), rows.map { it.kind })
        assertEquals("Task, suggested by Orrery, due Thu 24 Sep", rows[1].line)
        assertEquals(0L, rows[1].atMs, "a due is not when something happened, and shown as one read 'just now'")
    }

    @Test
    fun `a suggestion reads suggested by Orrery, whoever filed it`() {
        for (by in listOf("claude-code", "", "generator")) {
            val rows = whatsNew(
                emptyList(), emptyMap(), emptyList(), emptyList(), us, 10, { it }, { "said" },
                actions = listOf(NewAction("a1", "message", "Tell Theo", by, null)),
            )
            assertEquals("Message, suggested by Orrery", rows.single().line, "by = \"$by\"")
        }
    }

    @Test
    fun `an action row carries its id for answering, and no other row does`() {
        val rows = whatsNew(
            listOf(msg("~dalsyd", "~dalsyd", 100)),
            keyed(mapOf("~dalsyd" to unread(1))),
            listOf(NewMail("m1", "~nec", "Hi", 5)), listOf("~nec/club"), us, 10, { it }, { "said" },
            actions = listOf(NewAction("a1", "task", "Call", "x", null)),
        )
        assertEquals(listOf("a1"), rows.mapNotNull { it.answerId })
        assertEquals(NewKind.ACTION, rows.single { it.answerId != null }.kind)
        assertEquals(4, rows.size)
    }

    @Test
    fun `nothing is new about our own last word`() {
        val rows = run(
            listOf(msg("~dalsyd", us, 100)),
            mapOf("~dalsyd" to unread(3)),
        )
        assertTrue(rows.isEmpty(), "it listed a conversation we spoke last in")
    }

    @Test
    fun `a conversation we have read is not new`() {
        val rows = run(
            listOf(msg("~dalsyd", "~dalsyd", 100)),
            mapOf("~dalsyd" to unread(0)),
        )
        assertTrue(rows.isEmpty())
    }

    @Test
    fun `a conversation with no unread row at all is not new`() {
        assertTrue(run(listOf(msg("~dalsyd", "~dalsyd", 100)), emptyMap()).isEmpty())
    }

    @Test
    fun `a mention outranks a newer plain unread`() {
        // Ordered by kind before recency on purpose: a list that
        // reshuffled by the clock would bury this morning's mention
        // under a group message from a minute ago.
        val rows = run(
            listOf(msg("chat/~bus/mentions", "~a", 100), msg("~chatter", "~b", 900)),
            mapOf(
                "chat/~bus/mentions" to unread(1, notify = 1),
                "~chatter" to unread(9),
            ),
        )
        assertEquals(listOf(NewKind.MENTION, NewKind.UNREAD), rows.map { it.kind })
        assertEquals("chat/~bus/mentions", rows.first().target)
    }

    @Test
    fun `within a kind it is newest first`() {
        val rows = run(
            listOf(msg("~old", "~a", 100), msg("~new", "~b", 900), msg("~mid", "~c", 500)),
            mapOf("~old" to unread(1), "~new" to unread(1), "~mid" to unread(1)),
        )
        assertEquals(listOf("~new", "~mid", "~old"), rows.map { it.target })
    }

    @Test
    fun `mail and invitations come after the conversations`() {
        val rows = run(
            latest = listOf(msg("~dalsyd", "~dalsyd", 100)),
            unreads = mapOf("~dalsyd" to unread(1)),
            mail = listOf(NewMail("m1", "~ricsul", "Re: release", 50)),
            invites = listOf("~host/group"),
        )
        assertEquals(
            listOf(NewKind.UNREAD, NewKind.MAIL, NewKind.INVITE),
            rows.map { it.kind },
        )
    }

    @Test
    fun `an empty mail subject still reads as something`() {
        val rows = run(
            emptyList(), emptyMap(),
            mail = listOf(NewMail("m1", "~ricsul", "   ", 50)),
        )
        assertEquals("(no subject)", rows.single().line)
    }

    @Test
    fun `the limit bites, and bites the least notable`() {
        val rows = run(
            latest = listOf(msg("chat/~a/m", "~a", 100), msg("~r", "~b", 100)),
            unreads = mapOf("chat/~a/m" to unread(1, notify = 1), "~r" to unread(1)),
            mail = listOf(NewMail("m1", "~x", "s", 10)),
            limit = 2,
        )
        assertEquals(listOf(NewKind.MENTION, NewKind.UNREAD), rows.map { it.kind })
    }

    @Test
    fun `only a proposal is new, and an action answered anywhere is not`() {
        fun a(id: String, status: String) = io.nisfeb.talon.orrery.OrreryAction(
            id, "task", "Call the shop", kotlinx.serialization.json.JsonObject(emptyMap()), emptyList(), "2026-09-20T13:00:00Z", status, "generator",
        )
        val new = newActions(listOf(a("p", "proposed"), a("ap", "approved"), a("c", "claimed"), a("d", "done"), a("x", "dismissed")))
        assertEquals(listOf("p"), new.map { it.id })
        assertEquals("Sun 20 Sep 13:00", newActions(listOf(a("p", "proposed")), twentyFourHour = true, zone = kotlinx.datetime.TimeZone.UTC).single().due)
    }

    // In a DM every message notifies: that is unread, not a mention (2026-10-11).
    @Test
    fun `a DM or a group DM is never a mention, however it notifies`() {
        val rows = run(
            listOf(msg("~dalsyd", "~dalsyd", 100), msg("0v4.abcde", "~nec", 200), msg("chat/~bus/general", "~bus", 300)),
            mapOf("~dalsyd" to unread(2, notify = 2), "0v4.abcde" to unread(1, notify = 1), "chat/~bus/general" to unread(1, notify = 1)),
        )
        assertEquals(listOf("chat/~bus/general"), rows.filter { it.kind == NewKind.MENTION }.map { it.target })
        assertEquals(setOf("~dalsyd", "0v4.abcde"), rows.filter { it.kind == NewKind.UNREAD }.map { it.target }.toSet())
    }
}
