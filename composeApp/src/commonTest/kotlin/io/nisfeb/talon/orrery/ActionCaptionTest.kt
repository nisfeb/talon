package io.nisfeb.talon.orrery

import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What a card says under its title: no kind word, no plumbing, in the owner's zone and clock. */
class ActionCaptionTest {
    private val utc = TimeZone.UTC
    private val now = 1_800_000_000_000L

    private fun action(
        kind: String = "task", by: String = "owner", status: String = "proposed",
        due: String? = null, payload: String = "{}",
    ) = OrreryAction("a1", kind, "T", Json.parseToJsonElement(payload).jsonObject, emptyList(), due, status, by)

    private fun caption(a: OrreryAction, h24: Boolean = true) = actionCaption(a, now, utc, h24)

    @Test
    fun `a generated message names who it is for and drops the plumbing`() {
        val c = caption(action("message", "generator", payload = """{"via":"chat","to":"~nec","to_name":"Theo Park","text":"hi"}"""))
        assertEquals("Message to Theo Park", c)
        assertFalse("message ·" in c || "from generator" in c || "·" in c)
    }

    @Test
    fun `a message with no name says to the ship, or just Message`() {
        assertEquals("Message to ~nec", caption(action("message", "generator", payload = """{"to":"~nec"}""")))
        assertEquals("Message", caption(action("message", "generator")))
    }

    @Test
    fun `a person who proposed it is named after the caption, a system author is not`() {
        assertEquals("Message to Theo Park, from ~nec", caption(action("message", "~nec", payload = """{"to_name":"Theo Park"}""")))
        assertEquals("Due Fri 26 Mar 08:00, from Rose", caption(action("task", "Rose", due = "2027-03-26T08:00:00Z")))
        for (by in listOf("generator", "analyst", "talon", "orrery", "GENERATOR", "Analyst", " Talon ", "")) {
            assertFalse("from" in caption(action("message", by)), "by=$by")
        }
    }

    @Test
    fun `isSystemAuthor is true for the four, in any casing, and false for a ship or a name`() {
        for (by in listOf("generator", "analyst", "talon", "orrery", "Generator", "ORRERY", "instruct", "owner", "the analyst")) assertTrue(isSystemAuthor(by), by)
        for (by in listOf("~nec", "Theo Park", "generators")) assertFalse(isSystemAuthor(by), by)
    }

    @Test
    fun `an event with a due says by when to answer, in the owner's clock`() {
        val a = action("event", due = "2027-03-26T18:54:00Z")
        assertEquals("Event, answer by Fri 26 Mar 18:54", caption(a, h24 = true))
        assertEquals("Event, answer by Fri 26 Mar 6:54 PM", caption(a, h24 = false))
        assertEquals("Event", caption(action("event")))
    }

    @Test
    fun `a task says when it is due, or nothing`() {
        assertEquals("", caption(action("task")))
        assertEquals("Due Fri 26 Mar 08:00", caption(action("task", due = "2027-03-26T08:00:00Z")))
    }

    @Test
    fun `the raw kind word is never shown`() {
        assertFalse("fact" in caption(action("fact", due = "2027-03-26T08:00:00Z")).lowercase())
    }

    @Test
    fun `a late one keeps the late line unchanged`() {
        val due = now - 2 * 3_600_000
        val a = action("task", status = "approved", due = kotlin.time.Instant.fromEpochMilliseconds(due).toString(), payload = """{"priority":"high"}""")
        assertTrue(a.lateAt(now))
        assertEquals(lateLine(a, now, utc, true), caption(a))
        assertTrue(caption(a).endsWith("2 h late"))
    }

    @Test
    fun `a status other than proposed is said in words`() {
        assertEquals("Approved", caption(action("task", status = "approved")))
        assertEquals("Message to Rose, Approved", caption(action("message", status = "approved", payload = """{"to_name":"Rose"}""")))
        assertEquals("Waiting on another step", caption(action("task", status = "waiting")))
        assertEquals("Done", caption(action("task", status = "done")))
    }
}
