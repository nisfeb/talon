package io.nisfeb.talon.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The invites sent from this device, kept per ship beside the drafts. */
class SentInvitesTest {
    private val day = 24L * 60 * 60 * 1000

    private fun sent(key: String, at: Long, how: SentVia = SentVia.Text) = SentInvite(key, "label $key", how, at)

    @Test
    fun `newest first, one per key, and a dismissed one is gone`() {
        var now = 10 * day
        val s = DraftSentInvites(InMemoryDraftStore().also { it.save("chat", "hi") }, now = { now })
        s.add(sent("a", 1 * day))
        s.add(sent("b", 3 * day))
        s.add(sent("c", 2 * day))
        assertEquals(listOf("b", "c", "a"), s.all.value.map { it.key })
        s.add(sent("a", 5 * day, SentVia.Email))
        assertEquals(listOf("a", "b", "c"), s.all.value.map { it.key })
        assertEquals(SentVia.Email, s.all.value.first().how)
        s.dismiss("b")
        assertEquals(listOf("a", "c"), s.all.value.map { it.key })
    }

    @Test
    fun `a dismissed invite stays gone after a reload`() {
        val files = mutableMapOf<String, String>()
        fun store() = FileDraftStore({ "~zod" }, { files[it] }, { n, t -> files[n] = t })
        DraftSentInvites(store(), now = { day }).run {
            add(sent("a", day))
            add(sent("b", day))
            dismiss("a")
        }
        assertEquals(listOf("b"), DraftSentInvites(store(), now = { day }).all.value.map { it.key })
    }

    @Test
    fun `an entry 31 days old is gone after a reload, and a 29 day old one is not`() {
        val files = mutableMapOf<String, String>()
        fun store(ship: String) = FileDraftStore({ ship }, { files[it] }, { n, t -> files[n] = t })
        val now = 100 * day
        DraftSentInvites(store("~zod"), now = { now }).run {
            add(sent("old", now - 31 * day))
            add(sent("fresh", now - 29 * day))
        }
        val again = DraftSentInvites(store("~zod"), now = { now })
        assertEquals(listOf("fresh"), again.all.value.map { it.key })
    }

    @Test
    fun `a second ship's invites are separate, and a drafts entry is not an invite`() {
        val files = mutableMapOf<String, String>()
        var ship = "~zod"
        val drafts = FileDraftStore({ ship }, { files[it] }, { n, t -> files[n] = t })
        drafts.save("chat/~bus/general", "half a message")
        DraftSentInvites(drafts, now = { day }).add(sent("a", day))
        ship = "~nec"
        assertTrue(DraftSentInvites(drafts, now = { day }).all.value.isEmpty())
        ship = "~zod"
        assertEquals(listOf("a"), DraftSentInvites(drafts, now = { day }).all.value.map { it.key })
        assertEquals("half a message", drafts.load("chat/~bus/general"))
    }

    @Test
    fun `a corrupt entry loads as nothing and is not thrown`() {
        val drafts = InMemoryDraftStore()
        drafts.save("sent-invite:x", "{not json")
        drafts.save("sent-invite:y", """{"label":"Y","how":"Nope","atMs":5}""")
        val s = DraftSentInvites(drafts, now = { day })
        assertTrue(s.all.value.isEmpty())
        s.add(sent("z", day))
        assertEquals(listOf("z"), s.all.value.map { it.key })
    }
}
