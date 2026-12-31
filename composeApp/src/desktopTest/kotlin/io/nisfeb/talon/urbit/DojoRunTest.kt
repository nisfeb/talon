package io.nisfeb.talon.urbit

import io.nisfeb.talon.urbit.FakeShip.FakeDojo
import io.nisfeb.talon.urbit.FakeShip.FakeDojo.Companion.CLEARED
import io.nisfeb.talon.urbit.FakeShip.FakeDojo.Companion.PROMPT
import io.nisfeb.talon.urbit.FakeShip.FakeDojo.Companion.tan
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Commands in a dojo session: the requests, what each ending says, and what it never does twice. */
class DojoRunTest {
    private val dojo = FakeDojo()
    private val ship = FakeShip("~zod").also { it.dojo = dojo }

    private fun run(vararg commands: String, waitMs: Long = 20_000): DojoRun = runBlocking {
        val now = MutableStateFlow(DojoRun())
        runInDojo(ship.channel, "~zod", commands.toList(), now, waitMs)
        now.value.also { assertFalse(it.running, "every run ends") }
    }

    private fun sent() = ship.pokesTo("dojo").map { p ->
        assertEquals("sole-action", p.mark)
        assertEquals("zod", p.ship)
        val id = p.json.jsonObject["id"]!!.jsonObject
        assertEquals("~zod", id["who"]!!.jsonPrimitive.content)
        assertTrue("dojo/sole/~zod/${id["ses"]!!.jsonPrimitive.content}" in ship.subscribed, "the session it watches")
        p.json.jsonObject["dat"].toString()
    }

    // As a real ~pex took them, 2026-12-30.
    @Test
    fun `each command is typed on the right clock and entered`() {
        dojo.run = { listOf(tan(if (it == "=a 5") "" else "6"), CLEARED, PROMPT) }
        val r = run("=a 5", "(add a 1)", "(add a 2)")
        assertEquals(
            listOf(
                """{"det":{"ler":[0,0],"ted":{"set":"=a 5"}}}""", "\"ret\"",
                """{"det":{"ler":[2,1],"ted":{"set":"(add a 1)"}}}""", "\"ret\"",
                """{"det":{"ler":[4,2],"ted":{"set":"(add a 2)"}}}""", "\"ret\"",
            ),
            sent(),
        )
        assertFalse(r.failed)
        assertTrue("> (add a 1)\n6\n" in r.output, r.output)
    }

    @Test
    fun `one command shows what it printed and not itself`() {
        dojo.run = { listOf(tan("4"), CLEARED, PROMPT) }
        assertEquals(DojoRun("4\n", running = false), run("(add 2 2)"))
    }

    @Test
    fun `an install says what Groundwire cannot see`() {
        dojo.run = { listOf("""{"txt":">="}""", CLEARED, PROMPT) }
        val r = run("|install ~bus %groups")
        assertFalse(r.failed)
        assertEquals("", r.output)
        assertTrue("%groups" in r.note!! && "can't see" in r.note!!, r.note)
    }

    @Test
    fun `nothing printed is said`() {
        dojo.run = { listOf(CLEARED, PROMPT) }
        assertEquals("Done. It printed nothing.", run("=a 5").note)
    }

    @Test
    fun `an answer after the prompt is still shown`() {
        dojo.run = { listOf(CLEARED, PROMPT, tan("late")) }
        assertEquals("late\n", run(":app %x").output)
    }

    @Test
    fun `code it cannot read stops there, and says where`() {
        dojo.run = { listOf("""[{"det":{"ler":[1,0],"ted":"nop"}},{"hop":9}]""") }
        val r = run("=/  a  1\n(add a", "+code")
        assertTrue(r.failed)
        assertTrue("line 2: (add a" in r.note!!, r.note)
        assertEquals(1, dojo.ran.size, "the next command is not run")
    }

    @Test
    fun `a command that fails stops the ones after it`() {
        for (why in listOf("dojo: hoon expression failed", "dojo: app poke failed")) {
            dojo.ran.clear()
            dojo.run = { listOf(tan("a trace\n\n$why"), CLEARED, PROMPT) }
            val now = MutableStateFlow(DojoRun())
            val fresh = FakeShip("~zod").also { it.dojo = dojo }
            runBlocking { runInDojo(fresh.channel, "~zod", listOf("!!", "+code"), now) }
            assertTrue(now.value.failed && why in now.value.output, why)
            assertEquals(listOf("!!"), dojo.ran.toList(), why)
        }
    }

    // A thread that never starts gives no prompt back: waited for, it was two minutes of nothing.
    @Test
    fun `a thread that fails is over without a prompt`() {
        dojo.run = { listOf(tan("/app/spider/hoon\n\ndojo: thread poke failed")) }
        assertEquals("It failed on your node.", run("-hello").note)
    }

    @Test
    fun `a question is shown and not answered`() {
        dojo.run = { listOf("""{"pro":{"cad":": nuke? (y/N) ","vis":true,"tag":"prompt"}}""") }
        val r = run("|nuke %groups")
        assertTrue(r.failed && "nuke? (y/N)" in r.output && "question" in r.note!!, "$r")
        assertEquals(2, ship.pokesTo("dojo").size)
    }

    // Dojo keeps an unfinished line and asks for more with "<": the next command must not be typed into it.
    @Test
    fun `half a command stops there`() {
        dojo.run = { listOf(CLEARED, """{"pro":{"cad":"~zod:dojo< ","vis":true,"tag":""}}""") }
        val r = run("(add 2", "+code")
        assertTrue(r.failed && "rest of the command" in r.note!!, "$r")
        assertEquals(1, dojo.ran.size)
    }

    // What dojo prints that our mark cannot carry crashes it, and it lets go of us.
    @Test
    fun `a session closed under a command says it may have run`() {
        dojo.run = { runBlocking { ship.quit(ship.subscribed.last { it.startsWith("dojo/sole/") }) }; emptyList() }
        val r = run("*%/out/txt (add 2 2)")
        assertTrue(r.failed && "may still have run" in r.note!!, "$r")
    }

    @Test
    fun `one with no end is said to be still going`() {
        dojo.run = { listOf(tan("so far")) }
        val r = run("-time ~d1", waitMs = 2_000)
        assertTrue(r.failed && r.note!!.startsWith("No end to it after 2 seconds") && "may still be running" in r.note!! && "so far" in r.output, "$r")
    }

    @Test
    fun `a ship that does not answer has run nothing`() {
        ship.dojo = null
        val r = run("+code", waitMs = 1_000)
        assertEquals("Your node did not answer. Nothing was run.", r.note)
        assertEquals(0, ship.pokesTo("dojo").size)
    }

    @Test
    fun `a ship with no dojo for us, and one that refuses the command, say so`() {
        ship.refuseWatch = { if (it.startsWith("dojo")) "no" else null }
        assertTrue("would not open" in run("+code").note!!)
        ship.refuseWatch = { null }
        ship.refuse = { "no" }
        val other = FakeShip("~zod").also { it.dojo = FakeDojo(); it.refuse = { "no" } }
        val now = MutableStateFlow(DojoRun())
        runBlocking { runInDojo(other.channel, "~zod", listOf("+code"), now) }
        assertEquals("Your node refused it.", now.value.note)
    }

    // A ship slow to compute answers after the request gave up. Sent again, it would run twice.
    @Test
    fun `an entry whose answer is lost is never sent again`() {
        ship.landThenFail = { if (it.json.jsonObject["dat"].toString() == "\"ret\"") java.io.IOException("timeout") else null }
        dojo.run = { listOf(tan("4"), CLEARED, PROMPT) }
        assertEquals("4\n", run("(add 2 2)").output)
        assertEquals(1, dojo.ran.size)
    }

    @Test
    fun `a command lost on the way is not run and says so`() {
        ship.lose = { java.io.IOException("connection reset") }
        val r = run("(add 2 2)")
        assertTrue(r.failed && "still have run" !in r.note!!, "$r")
        assertEquals(0, dojo.ran.size)
    }

    @Test
    fun `a stream that drops is resumed`() {
        dojo.run = { runBlocking { ship.endStreams() }; listOf(tan("4"), CLEARED, PROMPT) }
        assertEquals("4\n", run("(add 2 2)").output)
        assertTrue(ship.streamsOpened.size >= 2)
    }

    @Test
    fun `much output is cut and long runs are acked`() {
        dojo.run = { List(60) { tan("x".repeat(1_000)) } + listOf(CLEARED, PROMPT) }
        val r = run("(gulf 1 9)")
        assertTrue(r.output.length < 21_000 && r.output.endsWith("[The rest is not shown.]"), "${r.output.length}")
        assertFalse(r.failed)
        assertTrue(ship.acked.size >= 2, "${ship.acked}")
    }
}
