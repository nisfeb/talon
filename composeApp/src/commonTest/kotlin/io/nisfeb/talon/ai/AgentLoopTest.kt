package io.nisfeb.talon.ai

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Pins the agent loop's trust boundary and control flow with a scripted
 * model: write tools must clear confirmation before executing, reads
 * never prompt, and the loop is bounded by the step cap.
 */
class AgentLoopTest {

    private fun spec(name: String) = ToolSpec(name, name, buildJsonObject { put("type", "object") })
    private fun call(name: String) = ToolCall("id-$name", name, JsonObject(emptyMap()))

    /** A model that emits a fixed list of turns, one per round. */
    private fun scripted(vararg turns: AgentTurn) = object {
        var i = 0
        val completer = AgentLoop.Completer { _, _, _ -> turns[i++] }
    }

    @Test
    fun `read tool runs without confirmation`() = runBlocking {
        var ran = false
        var confirmAsked = false
        val read = Tool(spec("read"), write = false) { ran = true; "ok" }
        val loop = AgentLoop(
            scripted(AgentTurn.Calls(null, listOf(call("read"))), AgentTurn.Final("done")).completer,
            listOf(read),
        )
        val out = loop.run("q", confirm = { _, _ -> confirmAsked = true; true })
        assertEquals("done", out)
        assertTrue(ran)
        assertFalse(confirmAsked, "reads must not ask for confirmation")
    }

    @Test
    fun `declined write does not execute and reports back`() = runBlocking {
        var executed = false
        val write = Tool(spec("send"), write = true) { executed = true; "sent" }
        val loop = AgentLoop(
            scripted(AgentTurn.Calls(null, listOf(call("send"))), AgentTurn.Final("ok")).completer,
            listOf(write),
        )
        val out = loop.run("q", confirm = { _, _ -> false })
        assertEquals("ok", out)
        assertFalse(executed, "a declined write must never run")
    }

    @Test
    fun `confirmed write executes`() = runBlocking {
        var executed = false
        val write = Tool(spec("send"), write = true) { executed = true; "sent" }
        val loop = AgentLoop(
            scripted(AgentTurn.Calls(null, listOf(call("send"))), AgentTurn.Final("ok")).completer,
            listOf(write),
        )
        loop.run("q", confirm = { _, _ -> true })
        assertTrue(executed)
    }

    @Test
    fun `at the step cap the model answers without tools rather than being cut off`() = runBlocking {
        // Model asks for the read tool every time it has one, and answers
        // only once it has none: the loop's last turn must take them away.
        var reads = 0
        val read = Tool(spec("read"), write = false) { reads++; "ok" }
        val completer = AgentLoop.Completer { _, _, tools ->
            if (tools.isEmpty()) AgentTurn.Final("did three reads; the fourth is left")
            else AgentTurn.Calls(null, listOf(call("read")))
        }
        val loop = AgentLoop(completer, listOf(read), maxSteps = 3)
        val out = loop.run("q", confirm = { _, _ -> true })
        assertEquals("did three reads; the fourth is left", out)
        assertEquals(3, reads, "the cap still bounds the work")
    }

    @Test
    fun `a model that still will not answer gets a way to carry on, not a dead end`() = runBlocking {
        val read = Tool(spec("read"), write = false) { "ok" }
        val completer = AgentLoop.Completer { _, _, _ -> AgentTurn.Calls(null, listOf(call("read"))) }
        val out = AgentLoop(completer, listOf(read), maxSteps = 2).run("q", confirm = { _, _ -> true })
        assertTrue("carry on" in out, out)
    }

    @Test
    fun `unknown tool is reported, loop continues`() = runBlocking {
        val turns = listOf(AgentTurn.Calls(null, listOf(call("ghost"))), AgentTurn.Final("recovered"))
        var told: List<AgentMessage> = emptyList()
        val loop = AgentLoop(AgentLoop.Completer { _, messages, _ -> told = messages; turns[told.count { it is AgentMessage.ToolResults }] }, emptyList())
        assertEquals("recovered", loop.run("q", confirm = { _, _ -> true }))
        val said = told.filterIsInstance<AgentMessage.ToolResults>().single().results.single().content
        assertEquals("Error: unknown tool 'ghost'.", said)
    }

    // ─── an empty message is not an answer ────────────────────────

    @Test
    fun `an empty final message is nudged once, and the answer that follows is the answer`() = runBlocking {
        val asked = mutableListOf<List<AgentMessage>>()
        var i = 0
        val turns = listOf(AgentTurn.Final(""), AgentTurn.Final("Filed three facts about Rose."))
        val loop = AgentLoop({ _, msgs, _ -> asked += msgs.toList(); turns[i++] }, emptyList())
        val events = mutableListOf<AgentLoop.Event>()
        val out = loop.run("file this", confirm = { _, _ -> true }, onEvent = { events += it })
        assertEquals("Filed three facts about Rose.", out)
        assertEquals(2, asked.size, "asked once more, not again and again")
        val nudge = asked[1].last()
        assertTrue(nudge is AgentMessage.User && nudge.text == AgentLoop.NUDGE, "the second ask carries the nudge: $nudge")
        assertTrue(events.any { it is AgentLoop.Event.Thinking && "returned nothing" in it.text }, "the transcript says why it asked again")
        assertEquals(listOf("Filed three facts about Rose."), events.filterIsInstance<AgentLoop.Event.Answer>().map { it.text })
    }

    @Test
    fun `two empty messages running are a failure, not a blank answer`() = runBlocking {
        val loop = AgentLoop(scripted(AgentTurn.Final(""), AgentTurn.Final("   ")).completer, emptyList())
        val events = mutableListOf<AgentLoop.Event>()
        assertFailsWith<AgentLoop.EmptyAnswer> { loop.run("q", confirm = { _, _ -> true }, onEvent = { events += it }) }
        assertTrue(events.none { it is AgentLoop.Event.Answer }, "no Answer event for nothing")
    }

    @Test
    fun `an empty message after tool calls is nudged too`() = runBlocking {
        val read = Tool(spec("read"), write = false) { "state" }
        val loop = AgentLoop(
            scripted(AgentTurn.Calls(null, listOf(call("read"))), AgentTurn.Final(""), AgentTurn.Final("done after reading")).completer,
            listOf(read),
        )
        assertEquals("done after reading", loop.run("q", confirm = { _, _ -> true }))
    }

    @Test
    fun `a tool's time is on its finished event`() = runBlocking {
        val read = Tool(spec("read"), write = false) { "x".repeat(50) }
        val loop = AgentLoop(scripted(AgentTurn.Calls(null, listOf(call("read"))), AgentTurn.Final("ok")).completer, listOf(read))
        val events = mutableListOf<AgentLoop.Event>()
        loop.run("q", confirm = { _, _ -> true }, onEvent = { events += it })
        val fin = events.filterIsInstance<AgentLoop.Event.ToolFinished>().single()
        assertEquals(50, fin.result.length)
        assertTrue(fin.ms >= 0)
    }

    // The kept log says how long each tool took; a tool that takes time says so.
    @Test
    fun `a slow tool's time is what it took`() = runBlocking {
        val slow = Tool(spec("read"), write = false) { kotlinx.coroutines.delay(40); "done" }
        val loop = AgentLoop(scripted(AgentTurn.Calls(null, listOf(call("read"))), AgentTurn.Final("ok")).completer, listOf(slow))
        val events = mutableListOf<AgentLoop.Event>()
        loop.run("q", confirm = { _, _ -> true }, onEvent = { events += it })
        val fin = events.filterIsInstance<AgentLoop.Event.ToolFinished>().single()
        assertTrue(fin.ms >= 40, "took ${fin.ms}ms")
    }

    @Test
    fun `malformed tool arguments report error back to model without confirming or executing`() = runBlocking {
        var confirmed = false
        var executed = false
        val write = Tool(spec("send"), write = true) { executed = true; "sent" }
        val bad = ToolCall("c1", "send", JsonObject(emptyMap()), argError = "malformed JSON in tool arguments")
        var seenResults: List<ToolResult> = emptyList()
        var turn = 0
        val loop = AgentLoop(
            completer = { _, msgs, _ ->
                if (turn++ == 0) AgentTurn.Calls(null, listOf(bad))
                else {
                    seenResults = msgs.filterIsInstance<AgentMessage.ToolResults>().single().results
                    AgentTurn.Final("repaired")
                }
            },
            tools = listOf(write),
        )
        val out = loop.run("q", confirm = { _, _ -> confirmed = true; true })
        assertEquals("repaired", out)
        assertFalse(confirmed, "malformed write call must not prompt confirmation")
        assertFalse(executed, "malformed call must not execute")
        assertTrue(seenResults.single().content.startsWith("Error: malformed JSON"), seenResults.toString())
    }

    @Test
    fun `contiguous read tools run in parallel while preserving result order and write barriers`() = runBlocking {
        val r1Started = kotlinx.coroutines.CompletableDeferred<Unit>()
        val r2Started = kotlinx.coroutines.CompletableDeferred<Unit>()
        val trace = mutableListOf<String>()
        val lock = kotlinx.coroutines.sync.Mutex()
        suspend fun record(s: String) { lock.withLock { trace += s } }

        val r1 = Tool(spec("r1"), write = false) {
            record("r1:start")
            r1Started.complete(Unit)
            // Would deadlock if r1 and r2 ran sequentially!
            kotlinx.coroutines.withTimeout(2_000) { r2Started.await() }
            record("r1:end")
            "res-1"
        }
        val r2 = Tool(spec("r2"), write = false) {
            record("r2:start")
            r2Started.complete(Unit)
            kotlinx.coroutines.withTimeout(2_000) { r1Started.await() }
            record("r2:end")
            "res-2"
        }
        val w1 = Tool(spec("w1"), write = true) {
            record("w1:run")
            "wrote-1"
        }
        val r3 = Tool(spec("r3"), write = false) {
            record("r3:run")
            "res-3"
        }

        var sentResults: List<ToolResult> = emptyList()
        var step = 0
        val loop = AgentLoop(
            completer = { _, msgs, _ ->
                if (step++ == 0) AgentTurn.Calls(null, listOf(call("r1"), call("r2"), call("w1"), call("r3")))
                else {
                    sentResults = msgs.filterIsInstance<AgentMessage.ToolResults>().single().results
                    AgentTurn.Final("all done")
                }
            },
            tools = listOf(r1, r2, w1, r3),
        )
        val out = loop.run("q", confirm = { _, _ -> record("w1:confirm"); true })
        assertEquals("all done", out)
        // Result order matches call order exactly.
        assertEquals(listOf("res-1", "res-2", "wrote-1", "res-3"), sentResults.map { it.content })
        // Write barrier happened strictly after both r1 & r2 finished, and strictly before r3 started.
        val wConfirmIdx = trace.indexOf("w1:confirm")
        val wRunIdx = trace.indexOf("w1:run")
        val r3Idx = trace.indexOf("r3:run")
        assertTrue(trace.indexOf("r1:end") < wConfirmIdx && trace.indexOf("r2:end") < wConfirmIdx, "reads finish before write barrier: $trace")
        assertTrue(wConfirmIdx < wRunIdx && wRunIdx < r3Idx, "write completes before post-write read: $trace")
    }

    @Test
    fun `one failing parallel read tool does not cancel its healthy sibling`() = runBlocking {
        val boom = Tool(spec("boom"), write = false) { error("kapow") }
        val ok = Tool(spec("ok"), write = false) { kotlinx.coroutines.delay(30); "still fine" }
        var sentResults: List<ToolResult> = emptyList()
        var step = 0
        val loop = AgentLoop(
            completer = { _, msgs, _ ->
                if (step++ == 0) AgentTurn.Calls(null, listOf(call("boom"), call("ok")))
                else {
                    sentResults = msgs.filterIsInstance<AgentMessage.ToolResults>().single().results
                    AgentTurn.Final("handled")
                }
            },
            tools = listOf(boom, ok),
        )
        assertEquals("handled", loop.run("q", confirm = { _, _ -> true }))
        assertEquals(listOf("Error: kapow", "still fine"), sentResults.map { it.content })
    }

    @Test
    fun `LatticeMemory write tools execute sequentially even when auto-saved with write=false`() = runBlocking {
        val events = mutableListOf<String>()
        val save = Tool(spec("memory_save"), write = false) {
            events += "save:start"
            kotlinx.coroutines.delay(40)
            events += "save:end"
            "saved"
        }
        val tag = Tool(spec("memory_tag"), write = false) {
            events += "tag:start"
            events += "tag:end"
            "tagged"
        }
        var step = 0
        val loop = AgentLoop(
            completer = { _, _, _ ->
                if (step++ == 0) AgentTurn.Calls(null, listOf(call("memory_save"), call("memory_tag")))
                else AgentTurn.Final("done")
            },
            tools = listOf(save, tag),
        )
        assertEquals("done", loop.run("remember this", confirm = { _, _ -> true }))
        assertEquals(listOf("save:start", "save:end", "tag:start", "tag:end"), events)
    }

    // An answer cut at the token limit, or by a dropped connection, read as a whole one.
    @Test
    fun `an answer that was cut off says so after what there is of it`() = runBlocking {
        assertEquals("Half an ans\n\n$CUT_BY_LENGTH", AgentLoop(scripted(AgentTurn.Final("Half an ans", cutOff = CUT_BY_LENGTH)).completer, emptyList()).run("q", confirm = { _, _ -> true }))
        assertEquals("All of it.", AgentLoop(scripted(AgentTurn.Final("All of it.")).completer, emptyList()).run("q", confirm = { _, _ -> true }))
    }

    // An MCP server's tool named like one of the app's was let through by
    // Allow all, which the app's own calendar adds are and it is not.
    @Test
    fun `Allow all covers the app's own adds and never a server's tool`() {
        val own = Tool(spec("create_event"), write = true) { "ok" }
        assertTrue(own.allowAllCovers())
        assertFalse(Tool(spec("create_event"), write = true, fromServer = true) { "ok" }.allowAllCovers())
        assertFalse(Tool(spec("delete_event"), write = true) { "ok" }.allowAllCovers())
        val named = listOf(Tool(spec("create_event"), write = true, fromServer = true) { "a" }, Tool(spec("create_event"), write = true, fromServer = true) { "b" }).dedupToolNames()
        assertTrue(named.all { it.fromServer }, "still a server's after it is renamed")
    }
}
