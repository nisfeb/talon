package io.nisfeb.talon.util

import io.nisfeb.talon.urbit.PokeNacked
import io.nisfeb.talon.ui.shownLine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * About forty screens put an exception's own message in front of people:
 * request URLs, "HTTP 502 <html>", class names. A failure is said in
 * words now, the error whole kept for Copy error details.
 */
class ProblemOfTest {
    @Test
    fun `a slow ship is said calmly, a refusal as one, and either keeps the error whole`() {
        val slow = problemOf("Couldn't save", kotlinx.io.IOException("Request timeout has expired [url=https://ship.test/~/channel/1]"))
        assertTrue(slow.calm)
        assertEquals("Couldn't save: your Groundwire node is slow or out of reach. Try again when it's back.", slow.line)
        assertTrue("url=https://ship.test" in slow.details.orEmpty())

        val refused = problemOf("Couldn't join", PokeNacked("groups", "group-join", "banned"))
        assertFalse(refused.calm)
        assertEquals("Couldn't join: the node refused it (banned).", refused.line)
        val traced = problemOf("Couldn't join", PokeNacked("groups", "group-join", "/sys/vane/gall/hoon:<[1.2 3.4]>\n/app/groups/hoon"))
        assertEquals("Couldn't join: the node refused it.", traced.line)
    }

    @Test
    fun `a failure line keeps its own sentence and says a slow ship calmly`() {
        assertEquals("Install is taking a while. Try again shortly.",
            failureLine("The install did not finish", IllegalStateException("Install is taking a while. Try again shortly.")))
        assertEquals("The install did not finish.",
            failureLine("The install did not finish", RuntimeException("java.lang.IllegalStateException: boom")))
        assertEquals("The install did not finish: your Groundwire node is slow or out of reach. Try again when it's back.",
            failureLine("The install did not finish", kotlinx.io.IOException("Connect timeout has expired [url=https://ship.test/x]")))
    }

    @Test
    fun `a sentence is said, a dump is not`() {
        assertEquals("Couldn't load: Your Groundwire node's list of groups could not be read.",
            problemOf("Couldn't load", IllegalStateException("Your Groundwire node's list of groups could not be read.")).line)
        listOf(
            "Client request(GET https://ship.test/x) invalid: 500",
            "HTTP 502 <html><body>Bad Gateway</body></html>",
            "java.lang.IllegalStateException: boom",
            """{"error":"x"}""",
        ).forEach { raw ->
            assertEquals("Couldn't load: something went wrong.", problemOf("Couldn't load", RuntimeException(raw)).line, raw)
        }
    }
    @Test
    fun `a line from a string keeps its words, and the cause goes to the details`() {
        val p = problemOfLine("Couldn't reach Infinitum", kotlinx.io.IOException("Connect timeout [url=https://x.test/a]"))
        assertEquals("Couldn't reach Infinitum", p.line)
        assertTrue("https://x.test/a" in p.details.orEmpty())
        assertEquals(null, problemOfLine("Couldn't reach Infinitum").details)
    }

    @Test
    fun `no line ever carries a path, a status or a class name`() {
        listOf(
            "scry groups/v2/groups: HTTP 404",
            "channel PUT: HTTP 500",
            "java.net.UnknownHostException: nope",
            "kotlinx.io.IOException: x",
        ).forEach { raw ->
            val p = problemOf("Couldn't load your groups", RuntimeException(raw))
            assertTrue(raw !in p.line, "${p.line} carries $raw")
            assertTrue(raw in p.details.orEmpty(), raw)
        }
        listOf("java.net.UnknownHostException: nope", "kotlinx.io.IOException: x").forEach { raw ->
            assertEquals("Couldn't load your groups: something went wrong.", problemOf("Couldn't load your groups", RuntimeException(raw)).line)
        }
        assertEquals(
            "Couldn't load your groups: your Groundwire node does not have that.",
            problemOf("Couldn't load your groups", RuntimeException("scry groups/v2/groups: HTTP 404")).line,
        )
        assertEquals(
            "Couldn't load your groups: your Groundwire node does not have that.",
            problemOf("Couldn't load your groups", RuntimeException("scry groups/v2/groups: HTTP 500")).line,
        )
    }

    @Test
    fun `a card never shows two full stops`() {
        assertEquals("It failed.", Problem("It failed..").shownLine())
        assertEquals("It failed.", Problem("It failed.").shownLine())
        assertEquals("It failed", Problem("It failed").shownLine())
        assertEquals("Trying...", Problem("Trying...").shownLine())
        assertEquals("It failed.", Problem("It failed. ").shownLine())
    }
}
