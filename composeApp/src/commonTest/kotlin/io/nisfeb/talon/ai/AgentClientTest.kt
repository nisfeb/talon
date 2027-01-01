package io.nisfeb.talon.ai

import io.ktor.client.engine.mock.respond
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Pins the agent wire translation for both provider dialects: requests
 * carry tools + the replayed conversation in the right shape, and
 * tool-call vs final responses parse back into [AgentTurn]. This is the
 * part that only fails at runtime against a live API otherwise.
 */
class AgentClientTest {

    private val json = Json { ignoreUnknownKeys = true }
    private fun args(vararg p: Pair<String, String>) =
        buildJsonObject { p.forEach { (k, v) -> put(k, v) } }

    private val convo = listOf(
        AgentMessage.User("hi"),
        AgentMessage.Assistant("let me look", listOf(ToolCall("c1", "search_history", args("query" to "launch")))),
        AgentMessage.ToolResults(listOf(ToolResult("c1", "search_history", "whom=~bus post=1 from=~bus: ship it"))),
    )
    private val tool = ToolSpec("search_history", "search", buildJsonObject { put("type", "object") })

    @Test
    fun `anthropic request shape — tools, tool_use, tool_result, and prompt caching`() {
        val req = buildAnthropicRequest("m", "SYS", convo, listOf(tool), 256)
        val sysBlock = req["system"]!!.jsonArray.single().jsonObject
        assertEquals("SYS", sysBlock["text"]!!.jsonPrimitive.content)
        assertEquals("ephemeral", sysBlock["cache_control"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        val firstTool = req["tools"]!!.jsonArray[0].jsonObject
        assertEquals("search_history", firstTool["name"]!!.jsonPrimitive.content)
        assertEquals("ephemeral", firstTool["cache_control"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        // input_schema (not "parameters") is the Anthropic key.
        assertTrue(firstTool.containsKey("input_schema"))
        val msgs = req["messages"]!!.jsonArray
        // assistant turn carries a tool_use block
        val asstContent = msgs[1].jsonObject["content"]!!.jsonArray
        assertTrue(asstContent.any { it.jsonObject["type"]?.jsonPrimitive?.content == "tool_use" })
        // tool result is a user message with a tool_result block keyed by tool_use_id + cache_control
        val tr = msgs[2].jsonObject["content"]!!.jsonArray[0].jsonObject
        assertEquals("tool_result", tr["type"]!!.jsonPrimitive.content)
        assertEquals("c1", tr["tool_use_id"]!!.jsonPrimitive.content)
        assertEquals("ephemeral", tr["cache_control"]!!.jsonObject["type"]!!.jsonPrimitive.content)
    }

    @Test
    fun `openai request shape — system first, function tools, tool role`() {
        val req = buildOpenAiRequest("m", "SYS", convo, listOf(tool), 256)
        val msgs = req["messages"]!!.jsonArray
        assertEquals("system", msgs[0].jsonObject["role"]!!.jsonPrimitive.content)
        assertEquals("function", req["tools"]!!.jsonArray[0].jsonObject["type"]!!.jsonPrimitive.content)
        // assistant tool_calls present; tool result becomes a role:tool message
        assertTrue(msgs[2].jsonObject["tool_calls"]!!.jsonArray.isNotEmpty())
        assertEquals("tool", msgs[3].jsonObject["role"]!!.jsonPrimitive.content)
        assertEquals("c1", msgs[3].jsonObject["tool_call_id"]!!.jsonPrimitive.content)
    }

    // OpenAI's own API refuses max_tokens on its newer models (a user's
    // gpt-6-luna key failed in Talon and nowhere else); the rest read it.
    @Test
    fun `the answer's cap is named as the server it goes to reads it`() {
        val toOpenAi = buildOpenAiRequest("gpt-6-luna", "SYS", convo, listOf(tool), 256, "https://api.openai.com/v1/chat/completions")
        assertEquals(256, toOpenAi["max_completion_tokens"]!!.jsonPrimitive.content.toInt())
        assertTrue("max_tokens" !in toOpenAi)
        assertEquals("max_completion_tokens", outputCapKey("https://acme.openai.azure.com/openai/deployments/x/chat/completions"))
        assertEquals("max_tokens", outputCapKey("https://openrouter.ai/api/v1/chat/completions"))
        assertEquals("max_tokens", outputCapKey("http://127.0.0.1:1234/v1/chat/completions"))
        assertTrue("max_tokens" in buildOpenAiRequest("m", "SYS", convo, listOf(tool), 256, "https://openrouter.ai/api/v1/chat/completions"))
    }

    @Test
    fun `parse anthropic tool_use yields Calls with decoded args`() {
        val body = json.parseToJsonElement(
            """
            {"content":[
              {"type":"text","text":"checking"},
              {"type":"tool_use","id":"c9","name":"send_message","input":{"whom":"~bus","text":"yo"}}
            ],"stop_reason":"tool_use"}
            """.trimIndent(),
        ).jsonObject
        val turn = parseAnthropicTurn(body)
        assertTrue(turn is AgentTurn.Calls)
        turn as AgentTurn.Calls
        assertEquals("checking", turn.text)
        assertEquals("send_message", turn.calls.single().name)
        assertEquals("~bus", turn.calls.single().args["whom"]!!.jsonPrimitive.content)
    }

    @Test
    fun `parse anthropic tolerates a block with an object-valued type`() {
        // A garbled block from a proxy/ provider — {"type":{…}} — must not
        // fail the whole turn: asText() degrades it to null and the block
        // is skipped, where .jsonPrimitive threw and lost the answer.
        val body = json.parseToJsonElement(
            """
            {"content":[
              {"type":{"unexpected":"object"},"text":"junk"},
              {"type":"text","text":"still works"}
            ],"stop_reason":"end_turn"}
            """.trimIndent(),
        ).jsonObject
        assertEquals(AgentTurn.Final("still works"), parseAnthropicTurn(body))
    }

    @Test
    fun `parse openai tool_calls decodes the arguments string`() {
        val body = json.parseToJsonElement(
            """
            {"choices":[{"message":{"role":"assistant","content":null,
              "tool_calls":[{"id":"t1","type":"function",
                "function":{"name":"react","arguments":"{\"whom\":\"~bus\",\"post\":\"5\",\"emoji\":\"👍\"}"}}]}}]}
            """.trimIndent(),
        ).jsonObject
        val turn = parseOpenAiTurn(body)
        assertTrue(turn is AgentTurn.Calls)
        turn as AgentTurn.Calls
        val call = turn.calls.single()
        assertEquals("react", call.name)
        assertEquals("5", call.args["post"]!!.jsonPrimitive.content)
        // Regression: JSON `content: null` must decode to Kotlin null,
        // not the literal string "null" (JsonNull.content == "null").
        assertNull(turn.text)
    }

    @Test
    fun `parse openai content-null without tool_calls yields empty Final, not "null"`() {
        val body = json.parseToJsonElement(
            """{"choices":[{"message":{"role":"assistant","content":null}}]}""",
        ).jsonObject
        assertEquals(AgentTurn.Final(""), parseOpenAiTurn(body))
    }

    @Test
    fun `parse openai content-only yields Final`() {
        val body = json.parseToJsonElement(
            """{"choices":[{"message":{"role":"assistant","content":"hello"}}]}""",
        ).jsonObject
        assertEquals(AgentTurn.Final("hello"), parseOpenAiTurn(body))
    }

    @Test
    fun `parse openai content-parts array joins the text parts`() {
        // OpenRouter and some OpenAI-compatible providers answer with an
        // array of typed parts. `.jsonPrimitive` threw on it.
        val body = json.parseToJsonElement(
            """{"choices":[{"message":{"role":"assistant","content":[
               {"type":"text","text":"hel"},{"type":"text","text":"lo"}]}}]}""",
        ).jsonObject
        assertEquals(AgentTurn.Final("hello"), parseOpenAiTurn(body))
    }

    @Test
    fun `extractApiError surfaces OpenRouter's wrapped upstream reason`() {
        // OpenRouter reports the upstream provider failure as a generic
        // "Provider returned error" with the real cause in error.metadata
        // (provider_name + raw, raw being the provider's own JSON error).
        // We must surface that, not just the generic wrapper.
        val body = """
            {"error":{"message":"Provider returned error","code":400,
              "metadata":{"provider_name":"Anthropic",
                "raw":"{\"type\":\"error\",\"error\":{\"type\":\"invalid_request_error\",\"message\":\"max_tokens: 1024 > 200000 is too large\"}}"}}}
        """.trimIndent()
        val msg = extractApiError("openrouter.ai", 400, body)
        assertTrue(msg.contains("openrouter.ai 400"), "keeps host + code: $msg")
        assertTrue(msg.contains("Anthropic"), "names the provider: $msg")
        assertTrue(msg.contains("max_tokens"), "surfaces the upstream reason: $msg")
    }

    @Test
    fun `extractApiError handles raw metadata as an object and plain bodies`() {
        // raw can arrive as an object (not a JSON-encoded string)…
        val objRaw = """
            {"error":{"message":"Provider returned error",
              "metadata":{"provider_name":"OpenAI","raw":{"error":{"message":"model does not support tools"}}}}}
        """.trimIndent()
        assertTrue(extractApiError("openrouter.ai", 400, objRaw).contains("model does not support tools"))

        // …and a non-JSON body must not throw — fall back to the raw text.
        val plain = extractApiError("api.openai.com", 500, "upstream timeout")
        assertTrue(plain.contains("api.openai.com 500"))
        assertTrue(plain.contains("upstream timeout"))
    }

    private fun refusing(status: Int, body: String) = AgentClient(
        http = io.ktor.client.HttpClient(io.ktor.client.engine.mock.MockEngine {
            respond(body, io.ktor.http.HttpStatusCode.fromValue(status), io.ktor.http.headersOf("Content-Type", "application/json"))
        }) { install(io.ktor.client.plugins.HttpTimeout) },
    ) { AiSettings.Config(provider = AiSettings.Provider.Custom, apiKey = "k", model = "m", baseUrl = "https://llm.example/v1") }

    // A plain error lost the status: no Top up, and a busy provider read as
    // the raw line on the assistant, dictation, Archie and loops.
    @Test
    fun `a refused agent call keeps its status and an empty balance says so`() = kotlinx.coroutines.test.runTest {
        suspend fun refused(status: Int, body: String) = kotlin.test.assertFailsWith<ModelHttpError> {
            refusing(status, body).completeWithTools("s", listOf(AgentMessage.User("hi")), emptyList())
        }
        val broke = refused(402, """{"error":{"message":"Insufficient balance"}}""")
        assertEquals(402, broke.status)
        assertTrue(isOutOfCredit(broke.message), broke.message)
        assertTrue(broke.message!!.endsWith("(llm.example 402: Insufficient balance)"), "the host once: ${broke.message}")
        val busy = refused(503, """{"error":{"message":"upstream connect error"}}""")
        assertEquals(503, busy.status)
        assertEquals("llm.example 503: upstream connect error", busy.message)
        assertTrue(modelProblem("Couldn't complete", busy).calm, "a failing provider is a calm line")
        assertEquals(429, refused(429, "slow down").status)
    }

    @Test
    fun `empty tools list omits the tools key in both dialects`() {
        val anthropic = buildAnthropicRequest("m", "SYS", convo, emptyList(), 256)
        assertTrue("tools" !in anthropic, "Anthropic wrap-up must omit empty tools: $anthropic")
        val openai = buildOpenAiRequest("m", "SYS", convo, emptyList(), 256)
        assertTrue("tools" !in openai, "OpenAI wrap-up must omit empty tools: $openai")
    }

    @Test
    fun `malformed or non-object tool arguments record argError instead of silently becoming empty`() {
        val malformed = json.parseToJsonElement(
            """
            {"choices":[{"message":{"role":"assistant","content":null,
              "tool_calls":[{"id":"t1","type":"function",
                "function":{"name":"send_message","arguments":"{\"whom\":\"~bus\""}}]}}]}
            """.trimIndent(),
        ).jsonObject
        val malformedCall = (parseOpenAiTurn(malformed) as AgentTurn.Calls).calls.single()
        assertTrue(malformedCall.argError != null && "malformed JSON" in malformedCall.argError!!, "${malformedCall.argError}")

        val nonObject = json.parseToJsonElement(
            """
            {"choices":[{"message":{"role":"assistant","content":null,
              "tool_calls":[{"id":"t2","type":"function",
                "function":{"name":"send_message","arguments":"[1,2,3]"}}]}}]}
            """.trimIndent(),
        ).jsonObject
        val nonObjCall = (parseOpenAiTurn(nonObject) as AgentTurn.Calls).calls.single()
        assertTrue(nonObjCall.argError != null && "JSON object" in nonObjCall.argError!!, "${nonObjCall.argError}")

        // Blank arguments are normal for zero-arg tools and must NOT error.
        val blank = json.parseToJsonElement(
            """
            {"choices":[{"message":{"role":"assistant","content":null,
              "tool_calls":[{"id":"t3","type":"function",
                "function":{"name":"memory_index","arguments":""}}]}}]}
            """.trimIndent(),
        ).jsonObject
        val blankCall = (parseOpenAiTurn(blank) as AgentTurn.Calls).calls.single()
        assertNull(blankCall.argError)
        assertTrue(blankCall.args.isEmpty())

        // Anthropic non-object input also flags argError.
        val badAnthropic = json.parseToJsonElement(
            """{"content":[{"type":"tool_use","id":"a1","name":"send_message","input":["oops"]}]}""",
        ).jsonObject
        val badAnthropicCall = (parseAnthropicTurn(badAnthropic) as AgentTurn.Calls).calls.single()
        assertTrue(badAnthropicCall.argError != null, "non-object Anthropic input must flag argError")
    }

    @Test
    fun `multimodal user messages encode base64 images in both Anthropic and OpenAI dialects`() {
        val img = AgentImage("image/jpeg", byteArrayOf(1, 2, 3, 4), "glasses.jpg")
        val msgs = listOf(AgentMessage.User("What am I looking at?", listOf(img)))

        val anthropic = buildAnthropicRequest("m", "SYS", msgs, emptyList(), 256)
        val aContent = anthropic["messages"]!!.jsonArray[0].jsonObject["content"]!!.jsonArray
        assertEquals("image", aContent[0].jsonObject["type"]!!.jsonPrimitive.content)
        val source = aContent[0].jsonObject["source"]!!.jsonObject
        assertEquals("base64", source["type"]!!.jsonPrimitive.content)
        assertEquals("image/jpeg", source["media_type"]!!.jsonPrimitive.content)
        assertEquals("AQIDBA==", source["data"]!!.jsonPrimitive.content)
        assertEquals("text", aContent[1].jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("What am I looking at?", aContent[1].jsonObject["text"]!!.jsonPrimitive.content)

        val openai = buildOpenAiRequest("m", "SYS", msgs, emptyList(), 256)
        val oContent = openai["messages"]!!.jsonArray[1].jsonObject["content"]!!.jsonArray
        assertEquals("text", oContent[0].jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("image_url", oContent[1].jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals(
            "data:image/jpeg;base64,AQIDBA==",
            oContent[1].jsonObject["image_url"]!!.jsonObject["url"]!!.jsonPrimitive.content,
        )
    }

    @Test
    fun `thinking blocks and signatures round-trip in Anthropic and OpenAI dialects`() {
        val aBody = json.parseToJsonElement(
            """
            {"content":[
              {"type":"thinking","thinking":"let me check","signature":"sig-123"},
              {"type":"tool_use","id":"c1","name":"search_history","input":{"query":"hi"}}
            ]}
            """.trimIndent(),
        ).jsonObject
        val aTurn = parseAnthropicTurn(aBody) as AgentTurn.Calls
        assertEquals("let me check", aTurn.thinking)
        assertEquals("sig-123", aTurn.thinkingSignature)

        // Echoing back preserves signed thinking block before tool_use.
        val req = buildAnthropicRequest(
            "claude-sonnet-4-5",
            "SYS",
            listOf(
                AgentMessage.User("hi"),
                AgentMessage.Assistant(null, aTurn.calls, aTurn.thinking, aTurn.thinkingSignature),
            ),
            listOf(tool),
            256,
        )
        val content = req["messages"]!!.jsonArray[1].jsonObject["content"]!!.jsonArray
        assertEquals("thinking", content[0].jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("sig-123", content[0].jsonObject["signature"]!!.jsonPrimitive.content)

        // OpenAI reasoning_content parsing + OpenRouter Claude cache_control.
        val oBody = json.parseToJsonElement(
            """{"choices":[{"message":{"role":"assistant","reasoning_content":"step 1","content":"answer"}}]}""",
        ).jsonObject
        val oTurn = parseOpenAiTurn(oBody) as AgentTurn.Final
        assertEquals("step 1", oTurn.thinking)
        assertEquals("answer", oTurn.text)

        val cachedOpenAi = buildOpenAiRequest("anthropic/claude-sonnet-4", "SYS", listOf(AgentMessage.User("hi")), emptyList(), 256, cacheControl = true)
        val sysPart = cachedOpenAi["messages"]!!.jsonArray[0].jsonObject["content"]!!.jsonArray.single().jsonObject
        assertEquals("ephemeral", sysPart["cache_control"]!!.jsonObject["type"]!!.jsonPrimitive.content)
    }

    @Test
    fun `streamWithTools parses OpenAI and Anthropic SSE streams and falls back to JSON`() = kotlinx.coroutines.test.runTest {
        val openaiSse = listOf(
            """data: {"choices":[{"delta":{"reasoning_content":"hmm "}}]}""",
            """data: {"choices":[{"delta":{"content":"Hello "}}]}""",
            """data: {"choices":[{"delta":{"content":"world!"}}]}""",
            """data: {"choices":[],"usage":{"prompt_tokens":100,"completion_tokens":20,"cost":0.0012}}""",
            "data: [DONE]",
        ).joinToString("\n")
        val textDeltas = mutableListOf<String>()
        val thinkDeltas = mutableListOf<String>()
        val oClient = AgentClient(
            http = io.ktor.client.HttpClient(io.ktor.client.engine.mock.MockEngine {
                respond(openaiSse, io.ktor.http.HttpStatusCode.OK, io.ktor.http.headersOf("Content-Type", "text/event-stream"))
            }) { install(io.ktor.client.plugins.HttpTimeout) },
        ) { AiSettings.Config(provider = AiSettings.Provider.OpenRouter, apiKey = "k", model = "anthropic/claude-sonnet-4") }

        val oTurn = oClient.streamWithTools(
            "SYS", listOf(AgentMessage.User("hi")), emptyList(),
            onTextDelta = { textDeltas += it },
            onThinkingDelta = { thinkDeltas += it },
        ) as AgentTurn.Final
        assertEquals("Hello world!", oTurn.text)
        assertEquals("hmm", oTurn.thinking)
        assertEquals(listOf("Hello ", "world!"), textDeltas)
        assertEquals(listOf("hmm "), thinkDeltas)
        assertEquals(120L, oTurn.usage?.totalTokens)

        // Anthropic SSE with thinking + signature + streamed tool_use JSON.
        val anthropicSse = listOf(
            """data: {"type":"message_start","message":{"usage":{"input_tokens":50,"cache_read_input_tokens":200,"output_tokens":1}}}""",
            """data: {"type":"content_block_start","index":0,"content_block":{"type":"thinking"}}""",
            """data: {"type":"content_block_delta","index":0,"delta":{"type":"thinking_delta","thinking":"checking"}}""",
            """data: {"type":"content_block_delta","index":0,"delta":{"type":"signature_delta","signature":"s99"}}""",
            """data: {"type":"content_block_start","index":1,"content_block":{"type":"tool_use","id":"tc1","name":"search_history"}}""",
            """data: {"type":"content_block_delta","index":1,"delta":{"type":"input_json_delta","partial_json":"{\"query\":"}}""",
            """data: {"type":"content_block_delta","index":1,"delta":{"type":"input_json_delta","partial_json":"\"urbit\"}"}}""",
            """data: {"type":"message_delta","usage":{"output_tokens":35}}""",
        ).joinToString("\n")
        val aClient = AgentClient(
            http = io.ktor.client.HttpClient(io.ktor.client.engine.mock.MockEngine {
                respond(anthropicSse, io.ktor.http.HttpStatusCode.OK, io.ktor.http.headersOf("Content-Type", "text/event-stream"))
            }) { install(io.ktor.client.plugins.HttpTimeout) },
        ) { AiSettings.Config(provider = AiSettings.Provider.Anthropic, apiKey = "k", model = "claude-sonnet-4-5") }
        val aTurn = aClient.streamWithTools("SYS", listOf(AgentMessage.User("hi")), listOf(tool)) as AgentTurn.Calls
        assertEquals("checking", aTurn.thinking)
        assertEquals("s99", aTurn.thinkingSignature)
        assertEquals("search_history", aTurn.calls.single().name)
        assertEquals("urbit", aTurn.calls.single().args["query"]!!.jsonPrimitive.content)
        assertEquals(200L, aTurn.usage?.cacheReadTokens)

        // Plain JSON fallback still emits onTextDelta once.
        val fallbackDeltas = mutableListOf<String>()
        val jsonClient = AgentClient(
            http = io.ktor.client.HttpClient(io.ktor.client.engine.mock.MockEngine {
                respond("""{"choices":[{"message":{"role":"assistant","content":"plain json"}}]}""", io.ktor.http.HttpStatusCode.OK, io.ktor.http.headersOf("Content-Type", "application/json"))
            }) { install(io.ktor.client.plugins.HttpTimeout) },
        ) { AiSettings.Config(provider = AiSettings.Provider.Custom, apiKey = "k", model = "m", baseUrl = "https://llm.example/v1") }
        val fTurn = jsonClient.streamWithTools("SYS", listOf(AgentMessage.User("hi")), emptyList(), onTextDelta = { fallbackDeltas += it }) as AgentTurn.Final
        assertEquals("plain json", fTurn.text)
        assertEquals(listOf("plain json"), fallbackDeltas)
    }

    private var accepted: String? = null

    /** The request body sent for [cfg], and the turn and deltas its plain JSON answer came to. */
    private suspend fun streamed(cfg: AiSettings.Config): Triple<JsonObject, AgentTurn, List<String>> {
        var sent: JsonObject? = null
        val deltas = mutableListOf<String>()
        val turn = AgentClient(
            http = io.ktor.client.HttpClient(io.ktor.client.engine.mock.MockEngine { req ->
                sent = Json.parseToJsonElement((req.body as io.ktor.http.content.TextContent).text).jsonObject
                accepted = req.headers["Accept"]
                respond("""{"choices":[{"message":{"role":"assistant","content":"whole","reasoning_content":"hmm"}}]}""", io.ktor.http.HttpStatusCode.OK, io.ktor.http.headersOf("Content-Type", "application/json"))
            }) { install(io.ktor.client.plugins.HttpTimeout) },
        ) { cfg }.streamWithTools("SYS", listOf(AgentMessage.User("hi")), listOf(tool), onTextDelta = { deltas += it }, onThinkingDelta = { deltas += it })
        return Triple(sent!!, turn, deltas)
    }

    @Test
    fun `Armillary's proxy is not asked to stream and its whole answer shows, and a lease still streams`() = kotlinx.coroutines.test.runTest {
        // The proxy answers a stream with 400 "stream: not supported on the proxy; take a lease".
        val (sent, turn, deltas) = streamed(paidSettings(row = armillaryRow(base = "https://ship.test/apps/armillary/v1")).forFeature(AiFeature.Assistant))
        assertNull(sent["stream"])
        assertNull(sent["stream_options"])
        assertTrue("event-stream" !in accepted.orEmpty(), "$accepted")
        assertEquals(1, sent["tools"]!!.jsonArray.size)
        assertEquals("whole", (turn as AgentTurn.Final).text)
        assertEquals(listOf("hmm", "whole"), deltas)

        // The same row on a lease, and a server of the owner's own.
        listOf(
            paidSettings().forFeature(AiFeature.Assistant),
            AiSettings.Config(provider = AiSettings.Provider.Custom, apiKey = "k", model = "m", baseUrl = "https://llm.example/v1"),
        ).forEach { cfg ->
            val body = streamed(cfg).first
            assertEquals("true", body["stream"]!!.jsonPrimitive.content, "${cfg.baseUrl}")
            assertTrue("stream_options" in body)
            assertEquals("text/event-stream", accepted)
        }
    }

    @Test
    fun `a tool call's extra_content goes back as it came, and only where it came`() {
        // Gemini signs the first of parallel calls and refuses the next request without it.
        val extra = """{"google":{"thought_signature":"sig+/="}}"""
        fun call(id: String, more: String) = """{"index":${id.last()},"id":"$id","function":{"name":"search_history","arguments":"{}"}$more}"""
        val signed = call("c0", ""","extra_content":$extra""")
        val plain = call("c1", "")
        val whole = parseOpenAiTurn(Json.parseToJsonElement("""{"choices":[{"message":{"tool_calls":[$signed,$plain]}}]}""").jsonObject)
        val streamed = OpenAiSseAssembler().apply {
            onLine("""data: {"choices":[{"delta":{"tool_calls":[$signed]}}]}""")
            onLine("""data: {"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"arguments":""}}]}}]}""")
            onLine("""data: {"choices":[{"delta":{"tool_calls":[$plain]}}]}""")
        }.finish()
        listOf(whole, streamed).forEach { turn ->
            val body = buildOpenAiRequest("m", "SYS", listOf(AgentMessage.Assistant(null, (turn as AgentTurn.Calls).calls)), emptyList(), 256)
            val sent = body["messages"]!!.jsonArray.last().jsonObject["tool_calls"]!!.jsonArray.map { it.jsonObject }
            assertEquals(Json.parseToJsonElement(extra), sent[0]["extra_content"])
            assertEquals(setOf("id", "type", "function"), sent[1].keys)
        }
    }

    @Test
    fun `Anthropic SSE preserves raw thinking whitespace for signature verification and surfaces stream errors`() = kotlinx.coroutines.test.runTest {
        val sse = listOf(
            """data: {"type":"content_block_start","index":0,"content_block":{"type":"thinking"}}""",
            """data: {"type":"content_block_delta","index":0,"delta":{"type":"thinking_delta","thinking":"\n  step 1\n"}}""",
            """data: {"type":"content_block_delta","index":0,"delta":{"type":"signature_delta","signature":"sig-raw"}}""",
            """data: {"type":"content_block_start","index":1,"content_block":{"type":"text"}}""",
            """data: {"type":"content_block_delta","index":1,"delta":{"type":"text_delta","text":"ok"}}""",
        ).joinToString("\n")
        val client = AgentClient(
            http = io.ktor.client.HttpClient(io.ktor.client.engine.mock.MockEngine {
                respond(sse, io.ktor.http.HttpStatusCode.OK, io.ktor.http.headersOf("Content-Type", "text/event-stream"))
            }) { install(io.ktor.client.plugins.HttpTimeout) },
        ) { AiSettings.Config(provider = AiSettings.Provider.Anthropic, apiKey = "k", model = "claude-sonnet-4-5") }
        val turn = client.streamWithTools("SYS", listOf(AgentMessage.User("hi")), emptyList()) as AgentTurn.Final
        assertEquals("\n  step 1\n", turn.thinking)
        assertEquals("sig-raw", turn.thinkingSignature)

        // Mid-stream Anthropic error frame throws instead of returning empty Final("").
        val errSse = """data: {"type":"error","error":{"type":"overloaded_error","message":"Overloaded"}}"""
        val errClient = AgentClient(
            http = io.ktor.client.HttpClient(io.ktor.client.engine.mock.MockEngine {
                respond(errSse, io.ktor.http.HttpStatusCode.OK, io.ktor.http.headersOf("Content-Type", "text/event-stream"))
            }) { install(io.ktor.client.plugins.HttpTimeout) },
        ) { AiSettings.Config(provider = AiSettings.Provider.Anthropic, apiKey = "k", model = "claude-sonnet-4-5") }
        val err = kotlin.runCatching {
            errClient.streamWithTools("SYS", listOf(AgentMessage.User("hi")), emptyList())
        }.exceptionOrNull()
        assertTrue(err != null && "Overloaded" in err.message.orEmpty(), "expected stream error, got $err")

        // Mid-stream OpenAI error frame throws too.
        val oErrSse = """data: {"error":{"message":"Rate limit exceeded"}}"""
        val oErrClient = AgentClient(
            http = io.ktor.client.HttpClient(io.ktor.client.engine.mock.MockEngine {
                respond(oErrSse, io.ktor.http.HttpStatusCode.OK, io.ktor.http.headersOf("Content-Type", "text/event-stream"))
            }) { install(io.ktor.client.plugins.HttpTimeout) },
        ) { AiSettings.Config(provider = AiSettings.Provider.OpenRouter, apiKey = "k", model = "anthropic/claude-sonnet-4") }
        val oErr = kotlin.runCatching {
            oErrClient.streamWithTools("SYS", listOf(AgentMessage.User("hi")), emptyList())
        }.exceptionOrNull()
        assertTrue(oErr != null && "Rate limit exceeded" in oErr.message.orEmpty(), "expected OpenAI stream error, got $oErr")
    }

    @Test
    fun `prompt caching splits per-minute NOW suffix into uncached system block`() {
        val sys = "Static instructions and Lattice index.\n\nNOW: 2026-12-10 (Thursday) 09:30 EST"
        val anth = buildAnthropicRequest("claude-sonnet-4-5", sys, listOf(AgentMessage.User("hi")), emptyList(), 1024)
        val anthSys = anth["system"]!!.jsonArray
        assertEquals(2, anthSys.size)
        assertEquals("Static instructions and Lattice index.", anthSys[0].jsonObject["text"]!!.jsonPrimitive.content)
        assertTrue(anthSys[0].jsonObject.containsKey("cache_control"))
        assertEquals("NOW: 2026-12-10 (Thursday) 09:30 EST", anthSys[1].jsonObject["text"]!!.jsonPrimitive.content)
        assertTrue(!anthSys[1].jsonObject.containsKey("cache_control"))

        val oa = buildOpenAiRequest(
            "anthropic/claude-sonnet-4", sys, listOf(AgentMessage.User("hi")), emptyList(), 1024,
            endpoint = "https://openrouter.ai/api/v1/chat/completions", cacheControl = true,
        )
        val oaSys = oa["messages"]!!.jsonArray[0].jsonObject["content"]!!.jsonArray
        assertEquals(2, oaSys.size)
        assertTrue(oaSys[0].jsonObject.containsKey("cache_control"))
        assertTrue(!oaSys[1].jsonObject.containsKey("cache_control"))
    }

    // Read as a whole answer whatever ended it.
    @Test
    fun `a stream that stops early or at the token limit is known from one that ended`() = kotlinx.coroutines.test.runTest {
        suspend fun turn(provider: AiSettings.Provider, vararg lines: String): AgentTurn.Final {
            val http = io.ktor.client.HttpClient(io.ktor.client.engine.mock.MockEngine {
                respond(lines.joinToString("\n"), io.ktor.http.HttpStatusCode.OK, io.ktor.http.headersOf("Content-Type", "text/event-stream"))
            }) { install(io.ktor.client.plugins.HttpTimeout) }
            return AgentClient(http = http) { AiSettings.Config(provider = provider, apiKey = "k", model = "m") }
                .streamWithTools("SYS", listOf(AgentMessage.User("hi")), emptyList()) as AgentTurn.Final
        }
        val text = """data: {"choices":[{"delta":{"content":"Half"}}]}"""
        fun end(reason: String) = """data: {"choices":[{"delta":{},"finish_reason":"$reason"}]}"""
        val open = AiSettings.Provider.OpenRouter
        assertEquals(CUT_BY_DROP, turn(open, text).cutOff)
        assertEquals(null, turn(open, text, "data: [DONE]").cutOff)
        assertEquals(null, turn(open, text, end("stop")).cutOff, "some servers send no [DONE]")
        assertEquals(CUT_BY_LENGTH, turn(open, text, end("length"), "data: [DONE]").cutOff)

        val said = """data: {"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"Half"}}"""
        val begin = """data: {"type":"content_block_start","index":0,"content_block":{"type":"text"}}"""
        fun stop(reason: String) = """data: {"type":"message_delta","delta":{"stop_reason":"$reason"},"usage":{"output_tokens":3}}"""
        val claude = AiSettings.Provider.Anthropic
        assertEquals(CUT_BY_DROP, turn(claude, begin, said).cutOff)
        assertEquals(null, turn(claude, begin, said, stop("end_turn"), """data: {"type":"message_stop"}""").cutOff)
        assertEquals(CUT_BY_LENGTH, turn(claude, begin, said, stop("max_tokens"), """data: {"type":"message_stop"}""").cutOff)
    }
}
