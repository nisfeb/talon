package io.nisfeb.talon.ai

import io.nisfeb.talon.ui.SentenceBuffer
import io.nisfeb.talon.ui.screens.formatUsageBadge
import io.nisfeb.talon.ui.screens.parsePersistedToolLog
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class AgentStreamingCompactionTest {

    @Test
    fun `streaming AgentLoop emits deltas, usage, and preserves signed thinking across tool turns`() = runTest {
        val seenHistory = mutableListOf<List<AgentMessage>>()
        val events = mutableListOf<AgentLoop.Event>()
        var step = 0
        val readTool = Tool(ToolSpec("lookup", "read", JsonObject(emptyMap())), write = false) { "found-value" }
        val loop = AgentLoop(
            completer = { _, _, _ -> error("should use streamingCompleter") },
            streamingCompleter = { _, msgs, _, onText, onThink ->
                seenHistory += msgs.toList()
                if (step++ == 0) {
                    onThink("plan ")
                    onThink("step")
                    AgentTurn.Calls(
                        text = null,
                        calls = listOf(ToolCall("c1", "lookup", JsonObject(emptyMap()))),
                        thinking = "plan step",
                        thinkingSignature = "sig-abc",
                        usage = TurnUsage(inputTokens = 100, outputTokens = 20, costUsd = 0.001),
                    )
                } else {
                    onText("Result: ")
                    onText("found-value.")
                    AgentTurn.Final(
                        text = "Result: found-value.",
                        usage = TurnUsage(inputTokens = 150, outputTokens = 10, costUsd = 0.0005),
                    )
                }
            },
            tools = listOf(readTool),
        )

        val answer = loop.run("find it", confirm = { _, _ -> true }, onEvent = { events += it })
        assertEquals("Result: found-value.", answer)
        assertEquals(listOf("plan ", "step"), events.filterIsInstance<AgentLoop.Event.ThinkingDelta>().map { it.delta })
        assertEquals(listOf("Result: ", "found-value."), events.filterIsInstance<AgentLoop.Event.TextDelta>().map { it.delta })
        assertEquals(2, events.filterIsInstance<AgentLoop.Event.Usage>().size)

        // Second step's history contains the Assistant turn with preserved thinking + signature.
        val echoedAssistant = seenHistory[1].filterIsInstance<AgentMessage.Assistant>().single()
        assertEquals("plan step", echoedAssistant.thinking)
        assertEquals("sig-abc", echoedAssistant.thinkingSignature)
    }

    @Test
    fun `truncateToolResult keeps head and tail on oversized output`() {
        val small = "hello"
        assertEquals(small, AgentLoop.truncateToolResult(small, maxChars = 100))

        val huge = "A".repeat(1_000) + "B".repeat(5_000) + "C".repeat(1_000)
        val cut = AgentLoop.truncateToolResult(huge, maxChars = 1_000)
        assertTrue(cut.startsWith("A".repeat(650)), "must preserve head")
        assertTrue(cut.endsWith("C".repeat(250)), "must preserve tail")
        assertTrue("truncated" in cut, "must include truncation marker: $cut")
    }

    @Test
    fun `compactHistory compacts oldest tool results while keeping two most recent intact`() {
        val big = "X".repeat(2_000)
        val history = listOf(
            AgentMessage.User("start"),
            AgentMessage.Assistant(null, listOf(ToolCall("1", "t1", JsonObject(emptyMap())))),
            AgentMessage.ToolResults(listOf(ToolResult("1", "t1", big))),
            AgentMessage.Assistant(null, listOf(ToolCall("2", "t2", JsonObject(emptyMap())))),
            AgentMessage.ToolResults(listOf(ToolResult("2", "t2", big))),
            AgentMessage.Assistant(null, listOf(ToolCall("3", "t3", JsonObject(emptyMap())))),
            AgentMessage.ToolResults(listOf(ToolResult("3", "t3", big))),
        )
        val compacted = AgentLoop.compactHistory(history, maxChars = 4_500)
        val toolTurns = compacted.filterIsInstance<AgentMessage.ToolResults>()
        assertTrue("compacted earlier t1" in toolTurns[0].results.single().content, "oldest tool turn compacted")
        assertEquals(big, toolTurns[1].results.single().content, "second-newest kept intact")
        assertEquals(big, toolTurns[2].results.single().content, "newest kept intact")
    }

    @Test
    fun `SentenceBuffer splits streaming deltas into spoken sentences and flushes tail`() {
        val buf = SentenceBuffer(minChars = 12)
        assertEquals(emptyList(), buf.push("The meeting is "))
        assertEquals(emptyList(), buf.push("at 3.15 PM today."))
        val s1 = buf.push(" Bring your laptop! And snacks")
        assertEquals(listOf("The meeting is at 3.15 PM today.", "Bring your laptop!"), s1)
        assertEquals("And snacks", buf.flush())

        val buf2 = SentenceBuffer(minChars = 12)
        buf2.push("First sentence is ready. Second tail")
        assertEquals("Second tail", buf2.flush())

        // Abbreviations and numbered list markers do not split prematurely.
        val buf3 = SentenceBuffer(minChars = 12)
        assertEquals(emptyList(), buf3.push("Meet with Dr. Smith at noon"))
        assertEquals(listOf("Meet with Dr. Smith at noon."), buf3.push(". Next item"))
        buf3.clear()
        assertEquals(null, buf3.flush())
    }

    @Test
    fun `DictationCard serializes and deserializes cleanly`() {
        val card = DictationCard(
            days = listOf(CardDay("Today", listOf(CardEvent("3:00 PM – 4:00 PM", "Standup", "Office", "#3b82f6", false, false)))),
            tasks = listOf(CardTask("Buy milk", "Today", overdue = false)),
            people = listOf(CardPerson("~zod", "Zod", listOf("Zod", "~zod"))),
        )
        val json = card.toJson()
        assertTrue(json.isNotBlank())
        val restored = DictationCard.fromJson(json)
        assertNotNull(restored)
        assertEquals(card, restored)
        assertEquals("", DictationCard().toJson())
        assertEquals(null, DictationCard.fromJson(""))
    }

    @Test
    fun `formatUsageBadge and parsePersistedToolLog format cleanly`() {
        assertEquals("1.5k tok · $0.0025", formatUsageBadge(TurnUsage(1_200, 300, costUsd = 0.0025)))
        // Sub-millicent costs must never render in scientific notation ("$5.0E-4").
        assertEquals("500 tok · $0.0005", formatUsageBadge(TurnUsage(300, 200, costUsd = 0.0005)))
        assertEquals("100 tok · $0", formatUsageBadge(TurnUsage(60, 40, costUsd = 0.0)))
        val log = """
            thinking: checking history first
            → search_history args 20 chars
            ✓ search_history 45ms, result 300 chars
            usage: 500 tok
            → send_message (write) args 40 chars
            ✗ declined send_message
            answer 120 chars
        """.trimIndent()
        val steps = parsePersistedToolLog(log)
        assertEquals(2, steps.size)
        assertEquals("search_history", steps[0].name)
        assertEquals(45L, steps[0].durationMs)
        assertEquals("send_message", steps[1].name)
        assertTrue(steps[1].declined)
    }

    @Test
    fun `DictationAgent toolsForWithMcpNames tracks post-dedup renamed MCP tool names`() {
        val builtIn = Tool(ToolSpec("list_events", "built-in", toolSchema(required = emptyList())), write = false) { "ok" }
        val collidingMcp = Tool(ToolSpec("list_events", "external mcp", toolSchema(required = emptyList())), write = false) { "mcp" }
        val (offered, mcpNames) = DictationAgent.toolsForWithMcpNames(
            all = listOf(builtIn),
            locked = true,
            mcpTools = listOf(collidingMcp),
        )
        assertEquals(2, offered.size)
        val renamed = offered[1].spec.name
        assertTrue(renamed != "list_events" && renamed.startsWith("list_events"), "expected deduped name, got $renamed")
        assertEquals(setOf(renamed), mcpNames)
    }
}
