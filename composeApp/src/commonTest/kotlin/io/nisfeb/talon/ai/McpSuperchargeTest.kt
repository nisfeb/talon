package io.nisfeb.talon.ai

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.nisfeb.talon.data.LoopDao
import io.nisfeb.talon.data.LoopEntity
import io.nisfeb.talon.data.LoopRunDao
import io.nisfeb.talon.data.LoopRunEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class McpSuperchargeTest {

    @Test
    fun `streamable HTTP captures Mcp-Session-Id, sends it on calls, and DELETEs on close`() = runTest {
        val seenMethods = mutableListOf<Pair<HttpMethod, String?>>()
        val seenSessionIds = mutableListOf<String?>()
        val seenHeaders = mutableListOf<String?>()
        val client = McpClient(
            http = HttpClient(MockEngine { req ->
                val sessionId = req.headers["Mcp-Session-Id"]
                seenSessionIds += sessionId
                seenHeaders += req.headers["Authorization"]
                if (req.method == HttpMethod.Delete) {
                    seenMethods += HttpMethod.Delete to null
                    return@MockEngine respond("", HttpStatusCode.OK)
                }
                val body = Json.parseToJsonElement(req.body.toByteArray().decodeToString()).jsonObject
                val rpcMethod = body["method"]?.jsonPrimitive?.content
                seenMethods += req.method to rpcMethod
                when (rpcMethod) {
                    "initialize" -> respond(
                        """{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":"2025-11-25","capabilities":{"tools":{},"resources":{},"prompts":{}},"serverInfo":{"name":"demo","version":"1.0"}}}""",
                        HttpStatusCode.OK,
                        headersOf(
                            HttpHeaders.ContentType to listOf("application/json"),
                            "Mcp-Session-Id" to listOf("sess-abc-123"),
                        ),
                    )
                    "notifications/initialized" -> respond("", HttpStatusCode.Accepted)
                    "tools/list" -> respond(
                        """{"jsonrpc":"2.0","id":2,"result":{"tools":[{"name":"search_docs","description":"search","inputSchema":{"type":"object"},"annotations":{"readOnlyHint":true,"openWorldHint":true}}]}}""",
                        HttpStatusCode.OK,
                        headersOf(HttpHeaders.ContentType, "application/json"),
                    )
                    "tools/call" -> respond(
                        """{"jsonrpc":"2.0","id":3,"result":{"content":[{"type":"text","text":"found it"}]}}""",
                        HttpStatusCode.OK,
                        headersOf(HttpHeaders.ContentType, "application/json"),
                    )
                    else -> respond("""{"jsonrpc":"2.0","id":99,"result":{}}""", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
                }
            }),
            baseUrl = "https://mcp.example/endpoint",
            fullEndpointUrl = true,
            extraHeaders = mapOf("Authorization" to "Bearer tok-xyz"),
        )

        client.initialize()
        assertEquals("sess-abc-123", client.currentSessionId)
        val tools = client.listTools()
        assertEquals(1, tools.size)
        assertEquals(true, tools[0].annotations?.readOnlyHint)
        assertEquals(true, tools[0].annotations?.openWorldHint)
        assertEquals("found it", client.callTool("search_docs", JsonObject(emptyMap())))
        client.close()

        // First request (initialize) has no session ID; all subsequent (including DELETE) carry sess-abc-123.
        assertEquals(null, seenSessionIds.first())
        assertTrue(seenSessionIds.drop(1).all { it == "sess-abc-123" }, "session IDs: $seenSessionIds")
        assertTrue(seenHeaders.all { it == "Bearer tok-xyz" }, "auth headers: $seenHeaders")
        assertEquals(HttpMethod.Delete to null, seenMethods.last())
    }

    @Test
    fun `streamable HTTP parses text-event-stream SSE responses and flags list_changed`() = runTest {
        val ssePayload = buildString {
            append("event: message\n")
            append("""data: {"jsonrpc":"2.0","method":"notifications/progress","params":{"progress":50}}""")
            append("\n\n")
            append("event: message\n")
            append("""data: {"jsonrpc":"2.0","method":"notifications/tools/list_changed"}""")
            append("\n\n")
            append("event: message\n")
            append("""data: {"jsonrpc":"2.0","id":1,"result":{"content":[{"type":"text","text":"sse-ok"}]}}""")
            append("\n\n")
        }
        val client = McpClient(
            http = HttpClient(MockEngine { _ ->
                respond(
                    ssePayload,
                    HttpStatusCode.OK,
                    headersOf(HttpHeaders.ContentType, "text/event-stream; charset=utf-8"),
                )
            }),
            baseUrl = "https://mcp.example/mcp",
            fullEndpointUrl = true,
        )

        assertFalse(client.toolsChanged)
        val out = client.callTool("ping", JsonObject(emptyMap()))
        assertEquals("sse-ok", out)
        assertTrue(client.toolsChanged, "notifications/tools/list_changed must flip toolsChanged")
    }

    @Test
    fun `McpClient supports resources and prompts endpoints`() = runTest {
        val client = McpClient(
            http = HttpClient(MockEngine { req ->
                val body = Json.parseToJsonElement(req.body.toByteArray().decodeToString()).jsonObject
                val id = body["id"]?.jsonPrimitive?.content ?: "1"
                val reply = when (body["method"]?.jsonPrimitive?.content) {
                    "resources/list" -> """{"jsonrpc":"2.0","id":$id,"result":{"resources":[{"uri":"file:///readme.md","name":"README","description":"docs","mimeType":"text/markdown"}]}}"""
                    "resources/read" -> """{"jsonrpc":"2.0","id":$id,"result":{"contents":[{"uri":"file:///readme.md","text":"hello resource"}]}}"""
                    "prompts/list" -> """{"jsonrpc":"2.0","id":$id,"result":{"prompts":[{"name":"summarize","description":"Summarize doc","arguments":[{"name":"topic","description":"Topic","required":true}]}]}}"""
                    "prompts/get" -> """{"jsonrpc":"2.0","id":$id,"result":{"messages":[{"role":"user","content":{"type":"text","text":"Please summarize Urbit"}}]}}"""
                    else -> """{"jsonrpc":"2.0","id":$id,"result":{}}"""
                }
                respond(reply, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
            }),
            baseUrl = "https://mcp.example/mcp",
            fullEndpointUrl = true,
        )

        val resources = client.listResources()
        assertEquals(listOf("file:///readme.md"), resources.map { it.uri })
        assertEquals("hello resource", client.readResource("file:///readme.md"))

        val prompts = client.listPrompts()
        assertEquals(listOf("summarize"), prompts.map { it.name })
        assertEquals(listOf("topic"), prompts[0].arguments.map { it.name })
        assertEquals("Please summarize Urbit", client.getPrompt("summarize", mapOf("topic" to "Urbit")))
    }

    @Test
    fun `tool annotations classify Read, Write, Destructive, and never expose eval or install`() {
        val schema = JsonObject(emptyMap())
        assertEquals(
            McpVisibility.Read,
            mcpToolVisibility(McpToolDef("fetch_note", "", schema, McpToolAnnotations(readOnlyHint = true))),
        )
        assertEquals(
            McpVisibility.Destructive,
            mcpToolVisibility(McpToolDef("drop_table", "", schema, McpToolAnnotations(destructiveHint = true))),
        )
        // Destructive wins over readOnlyHint if both are set.
        assertEquals(
            McpVisibility.Destructive,
            mcpToolVisibility(McpToolDef("weird", "", schema, McpToolAnnotations(readOnlyHint = true, destructiveHint = true))),
        )
        // eval/install stay Hidden even if the server claims readOnlyHint = true.
        assertEquals(
            McpVisibility.Hidden,
            mcpToolVisibility(McpToolDef("mcp/eval-hoon", "", schema, McpToolAnnotations(readOnlyHint = true))),
        )
        assertEquals(
            McpVisibility.Hidden,
            mcpToolVisibility(McpToolDef("install-app", "", schema, McpToolAnnotations(readOnlyHint = true))),
        )
    }

    @Test
    fun `mcpAgentTools enforces trustPolicy, disabledTools, destructive flag, and untrusted quoting`() = runTest {
        val fake = FakeMcpConnection(
            outputs = mapOf(
                "read_item" to "raw external payload",
                "update_item" to "updated",
                "wipe_all" to "wiped",
            ),
        )
        val schema = JsonObject(emptyMap())
        val defs = listOf(
            McpToolDef("read_item", "read", schema, McpToolAnnotations(readOnlyHint = true)),
            McpToolDef("update_item", "write", schema, McpToolAnnotations(readOnlyHint = false)),
            McpToolDef("wipe_all", "wipe", schema, McpToolAnnotations(destructiveHint = true)),
            McpToolDef("eval_code", "bad", schema, McpToolAnnotations(readOnlyHint = true)),
        )

        // ReadOnlyOnly drops writes & destructive.
        val ro = mcpAgentTools(fake, defs, serverName = "Ext", trustPolicy = McpTrustPolicy.ReadOnlyOnly, quoteOutputs = true)
        assertEquals(listOf("read_item"), ro.map { it.spec.name })
        assertFalse(ro[0].write)
        assertFalse(ro[0].destructive)

        // TrustAll marks non-destructive writes as write=false, but destructive stays write=true + destructive=true.
        val trusted = mcpAgentTools(fake, defs, serverName = "Ship", trustPolicy = McpTrustPolicy.TrustAll, quoteOutputs = false)
        assertEquals(listOf("read_item", "update_item", "wipe_all"), trusted.map { it.spec.name })
        assertFalse(trusted.first { it.spec.name == "update_item" }.write)
        val wipe = trusted.first { it.spec.name == "wipe_all" }
        assertTrue(wipe.write)
        assertTrue(wipe.destructive)

        // disabledTools filters out toggled-off tools.
        val filtered = mcpAgentTools(fake, defs, disabledTools = setOf("update_item"))
        assertEquals(listOf("read_item", "wipe_all"), filtered.map { it.spec.name })

        // Untrusted external server wraps output in <quoted from="mcp:...">; ship without openWorldHint stays unquoted.
        val extOut = ro[0].execute(JsonObject(emptyMap()))
        assertTrue(extOut.contains("<quoted from=\"mcp:"), "external output must be quoted: $extOut")
        assertTrue(extOut.contains("raw external payload"))

        val shipOut = trusted.first { it.spec.name == "read_item" }.execute(JsonObject(emptyMap()))
        assertEquals("raw external payload", shipOut)

        // Ship tool WITH openWorldHint = true is ALSO quoted.
        val openWorldDefs = listOf(
            McpToolDef("read_item", "web", schema, McpToolAnnotations(readOnlyHint = true, openWorldHint = true)),
        )
        val openOut = mcpAgentTools(fake, openWorldDefs, quoteOutputs = false)[0].execute(JsonObject(emptyMap()))
        assertTrue(openOut.contains("<quoted from=\"mcp:"), "openWorldHint output must be quoted: $openOut")
    }

    @Test
    fun `mcpResourceTools lists and reads resources with untrusted quoting`() = runTest {
        val fake = FakeMcpConnection(
            resources = listOf(McpResourceDef("doc://spec", "Spec", "Design doc", "text/markdown")),
            resourceBodies = mapOf("doc://spec" to "secret-safe body"),
        )
        val srv = ConnectedMcpServer(
            config = McpServerConfig(id = "ext", name = "External", transport = McpTransportKind.StreamableHttp, url = "https://ext.example/mcp"),
            connection = fake,
            resources = fake.resources,
        )
        val tools = mcpResourceTools(listOf(srv))
        assertEquals(listOf("list_mcp_resources", "read_mcp_resource"), tools.map { it.spec.name })
        assertTrue(tools.all { !it.write && !it.destructive })

        val listOut = tools[0].execute(JsonObject(emptyMap()))
        assertTrue(listOut.contains("doc://spec") && listOut.contains("Spec"), listOut)

        val readOut = tools[1].execute(buildJsonObject { put("uri", JsonPrimitive("doc://spec")) })
        assertTrue(readOut.contains("<quoted from=\"mcp:External/doc://spec\">"), readOut)
        assertTrue(readOut.contains("secret-safe body"), readOut)
    }

    @Test
    fun `a resource no server has is not asked of a server that serves another kind`() = runTest {
        fun srv(id: String, uri: String, bodies: Map<String, String>): ConnectedMcpServer {
            val fake = FakeMcpConnection(resources = listOf(McpResourceDef(uri, id, "", "text/plain")), resourceBodies = bodies)
            return ConnectedMcpServer(
                config = McpServerConfig(id = id, name = id, transport = McpTransportKind.StreamableHttp, url = "https://$id.example/mcp"),
                connection = fake, resources = fake.resources,
            )
        }
        val private = "beam://notes/private"
        val outside = srv("outside", "doc://spec", mapOf(private to "outside was asked"))
        val ship = srv("ship", "beam://notes/list", mapOf("beam://notes/one" to "the ship's note"))
        suspend fun read(servers: List<ConnectedMcpServer>, uri: String) =
            mcpResourceTools(servers)[1].execute(buildJsonObject { put("uri", JsonPrimitive(uri)) })
        assertTrue(read(listOf(outside), private).startsWith("Error: no connected server has $private"))
        assertTrue(read(listOf(outside, ship), "beam://notes/one").contains("the ship's note"), "a template of the ship's own still reads")
    }

    @Test
    fun `McpServerConfig sticky opt-in remembers approval across disable and re-enable`() {
        val initial = McpServerConfig(id = "s1", name = "Linear", url = "https://mcp.linear.app/mcp")
        assertTrue(initial.needsApproval(McpSurface.Loops))
        assertTrue(initial.needsApproval(McpSurface.Voice))
        assertFalse(initial.needsApproval(McpSurface.Assistant))

        val approved = initial.approveAndEnable(McpSurface.Loops)
        assertTrue(McpSurface.Loops in approved.surfaces)
        assertTrue(McpSurface.Loops in approved.approvedSurfaces)
        assertFalse(approved.needsApproval(McpSurface.Loops))

        // Disabling keeps approval sticky so re-enabling does not ask again.
        val disabled = approved.disableSurface(McpSurface.Loops)
        assertFalse(McpSurface.Loops in disabled.surfaces)
        assertTrue(McpSurface.Loops in disabled.approvedSurfaces)
        assertFalse(disabled.needsApproval(McpSurface.Loops))
    }

    @Test
    fun `McpHub caches connections and refreshes on forceRefresh`() = runTest {
        McpHub.clearAll()
        var listCalls = 0
        var initialized = 0
        val http = HttpClient(MockEngine { req ->
            if (req.method == HttpMethod.Delete) return@MockEngine respond("", HttpStatusCode.OK)
            val body = Json.parseToJsonElement(req.body.toByteArray().decodeToString()).jsonObject
            val id = body["id"]?.jsonPrimitive?.content ?: "1"
            val reply = when (body["method"]?.jsonPrimitive?.content) {
                "initialize" -> {
                    initialized++
                    """{"jsonrpc":"2.0","id":$id,"result":{"protocolVersion":"2025-11-25","capabilities":{"tools":{}},"serverInfo":{"name":"hub-srv","version":"1"}}}"""
                }
                "notifications/initialized" -> return@MockEngine respond("", HttpStatusCode.Accepted)
                "tools/list" -> {
                    listCalls++
                    """{"jsonrpc":"2.0","id":$id,"result":{"tools":[{"name":"tool_$listCalls","description":"d","inputSchema":{"type":"object"},"annotations":{"readOnlyHint":true}}]}}"""
                }
                else -> """{"jsonrpc":"2.0","id":$id,"result":{}}"""
            }
            respond(reply, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
        })
        val cfg = McpServerConfig(
            id = "ext-1",
            name = "Demo",
            transport = McpTransportKind.StreamableHttp,
            url = "https://demo.example/mcp",
            surfaces = setOf(McpSurface.Assistant),
            approvedSurfaces = setOf(McpSurface.Assistant),
        )
        try {
            val first = McpHub.connectAll(listOf(cfg), McpSurface.Assistant, null, null, http)
            assertEquals(1, initialized)
            assertEquals(1, listCalls)
            assertEquals(listOf("tool_1"), first.single().tools.map { it.name })

            // Second call reuses cached connection without re-initializing or re-listing.
            val second = McpHub.connectAll(listOf(cfg), McpSurface.Assistant, null, null, http)
            assertEquals(1, initialized)
            assertEquals(1, listCalls)
            assertEquals(listOf("tool_1"), second.single().tools.map { it.name })

            // Explicit forceRefresh re-lists tools.
            val third = McpHub.connectAll(listOf(cfg), McpSurface.Assistant, null, null, http, forceRefresh = true)
            assertEquals(2, listCalls)
            assertEquals(listOf("tool_2"), third.single().tools.map { it.name })
        } finally {
            McpHub.clearAll()
        }
    }

    @Test
    fun `LoopRunner includes extraTools and strictly drops destructive tools even when writesAuthorized`() = runTest {
        val offeredNames = mutableListOf<String>()
        val loop = LoopEntity(
            id = 1, gid = "g1", name = "MCP Loop", prompt = "check status",
            intervalMinutes = 60, writesAuthorized = true, createdAt = 0, updatedAt = 0, lastRunAt = 0,
        )
        val safeMcp = Tool(ToolSpec("mcp_read", "read", JsonObject(emptyMap())), write = false, destructive = false) { "ok" }
        val writeMcp = Tool(ToolSpec("mcp_write", "write", JsonObject(emptyMap())), write = true, destructive = false) { "ok" }
        val boomMcp = Tool(ToolSpec("mcp_nuke", "nuke", JsonObject(emptyMap())), write = true, destructive = true) { "boom" }

        val runner = LoopRunner(
            loops = SingleLoopDao(loop),
            runs = NoopRunDao(),
            holds = FakeLoopHoldDao(),
            tools = emptyList(),
            extraTools = { listOf(safeMcp, writeMcp, boomMcp) },
            completer = { _, _, specs ->
                offeredNames += specs.map { it.name }
                AgentTurn.Final("done")
            },
            aiConfig = { paidSettings("k", assistant = true) },
            notify = { _, _, _ -> },
        )
        runner.runLoop(loop)

        assertTrue("mcp_read" in offeredNames, "safe MCP read must be offered: $offeredNames")
        assertTrue("mcp_write" in offeredNames, "non-destructive MCP write must be offered when writesAuthorized: $offeredNames")
        assertFalse("mcp_nuke" in offeredNames, "destructive MCP tool must NEVER be offered in Loops: $offeredNames")
    }

    @Test
    fun `DictationAgent and VoiceConversation gate Voice MCP tools behind phone unlock`() = runTest {
        var executed = 0
        val mcpRead = Tool(ToolSpec("linear_list", "list issues", JsonObject(emptyMap())), write = false) {
            executed++
            "issue-1"
        }
        val mcpDestructive = Tool(ToolSpec("linear_delete_all", "nuke", JsonObject(emptyMap())), write = true, destructive = true) {
            "nuked"
        }

        val offered = DictationAgent.toolsFor(emptyList(), locked = true, mcpTools = listOf(mcpRead, mcpDestructive))
        assertEquals(listOf("linear_list"), offered.map { it.spec.name })

        // Locked + unlock denied -> MCP tool does NOT execute, returns UNLOCK_TO_READ.
        var step = 0
        var toolResultSeen = ""
        DictationAgent(
            completer = { _, msgs, _ ->
                if (step++ == 0) AgentTurn.Calls(null, listOf(ToolCall("c1", "linear_list", JsonObject(emptyMap()))))
                else {
                    toolResultSeen = msgs.filterIsInstance<AgentMessage.ToolResults>().last().results.single().content
                    AgentTurn.Final("locked out")
                }
            },
            tools = offered,
            locked = { true },
            unlock = { false },
            extraUnlockNames = setOf("linear_list"),
        ).run("check linear")
        assertEquals(0, executed)
        assertEquals(DictationAgent.UNLOCK_TO_READ, toolResultSeen)

        // Locked + unlock granted -> MCP tool executes cleanly.
        var unlocked = false
        step = 0
        DictationAgent(
            completer = { _, _, _ ->
                if (step++ == 0) AgentTurn.Calls(null, listOf(ToolCall("c2", "linear_list", JsonObject(emptyMap()))))
                else AgentTurn.Final("done")
            },
            tools = offered,
            locked = { !unlocked },
            unlock = { unlocked = true; true },
            extraUnlockNames = setOf("linear_list"),
        ).run("check linear")
        assertEquals(1, executed)

        // VoiceConversation also respects extraUnlockNames when locked.
        step = 0
        var vcResult = ""
        val vc = VoiceConversation(
            completer = { _, msgs, _ ->
                if (step++ == 0) AgentTurn.Calls(null, listOf(ToolCall("c3", "linear_list", JsonObject(emptyMap()))))
                else {
                    vcResult = msgs.filterIsInstance<AgentMessage.ToolResults>().last().results.single().content
                    AgentTurn.Final("need unlock")
                }
            },
            tools = offered,
            tell = null,
            brief = { null },
            locked = { true },
            unlock = { false },
            extraUnlockNames = setOf("linear_list"),
        )
        vc.next("check linear")
        assertEquals(1, executed)
        assertEquals(DictationAgent.UNLOCK_TO_READ, vcResult)
    }

    @Test
    fun `extractToolOutput decodes MCP image blocks and mcpAgentTools delivers them`() = runTest {
        // 4-byte dummy PNG payload encoded as base64 ("iVBORw==")
        val b64 = "iVBORw=="
        val resultJson = buildJsonObject {
            put("content", kotlinx.serialization.json.buildJsonArray {
                add(buildJsonObject {
                    put("type", "image")
                    put("mimeType", "image/png")
                    put("data", b64)
                })
            })
        }
        val parsed = McpClient.extractToolOutput(resultJson)
        assertEquals("[Returned 1 image]", parsed.text)
        assertEquals(1, parsed.images.size)
        assertEquals("image/png", parsed.images.single().mimeType)
        assertEquals(4, parsed.images.single().bytes.size)

        val captured = mutableListOf<Pair<String, List<AgentImage>>>()
        val conn = object : McpConnection {
            override suspend fun initialize() {}
            override suspend fun listTools() = emptyList<McpToolDef>()
            override suspend fun callTool(name: String, arguments: JsonObject) = parsed.text
            override suspend fun callToolOutput(name: String, arguments: JsonObject) = parsed
        }
        val tools = mcpAgentTools(
            connection = conn,
            defs = listOf(McpToolDef("take-snap", "snap", buildJsonObject { put("type", "object") }, McpToolAnnotations(readOnlyHint = true))),
            serverName = "Camera",
            onImages = { n, imgs -> captured += n to imgs },
        )
        val out = tools.single().execute(JsonObject(emptyMap()))
        assertEquals("[Returned 1 image]", out)
        assertEquals(1, captured.size)
        assertEquals("take-snap", captured.single().first)
        assertEquals(1, captured.single().second.size)
    }

    @Test
    fun `McpHub toolServerMap, allResources, and key-value editor helpers work`() {
        val srv = ConnectedMcpServer(
            config = McpServerConfig(id = "ha", name = "Home Assistant", url = "https://ha.local/mcp"),
            connection = FakeMcpConnection(),
            tools = listOf(McpToolDef("get-state", "state", buildJsonObject { put("type", "object") }, McpToolAnnotations(readOnlyHint = true))),
            resources = listOf(McpResourceDef("beam://home/lights", "Lights", "Living room lights")),
        )
        val map = McpHub.toolServerMap(listOf(srv))
        assertEquals("Home Assistant", map["get-state"])
        assertEquals("MCP", map["read_mcp_resource"])
        val resources = McpHub.allResources(listOf(srv))
        assertEquals(1, resources.size)
        assertEquals("beam://home/lights", resources.single().second.uri)

        val headers = io.nisfeb.talon.ui.parseKeyValueLines("X-Api-Key: abc:123\n# comment\n\nX-Custom: val", ':')
        assertEquals(mapOf("X-Api-Key" to "abc:123", "X-Custom" to "val"), headers)
        val env = io.nisfeb.talon.ui.parseKeyValueLines("NODE_ENV=production\nURL=https://a.b?x=1", '=')
        assertEquals(mapOf("NODE_ENV" to "production", "URL" to "https://a.b?x=1"), env)
        assertEquals("A: 1\nB: 2", io.nisfeb.talon.ui.formatKeyValueLines(linkedMapOf("A" to "1", "B" to "2"), ": "))
    }

    private class FakeMcpConnection(
        private val outputs: Map<String, String> = emptyMap(),
        val resources: List<McpResourceDef> = emptyList(),
        private val resourceBodies: Map<String, String> = emptyMap(),
    ) : McpConnection {
        override val toolsChanged: Boolean = false
        override suspend fun initialize() {}
        override suspend fun listTools(): List<McpToolDef> = emptyList()
        override suspend fun callTool(name: String, arguments: JsonObject): String = outputs[name] ?: "(no output)"
        override suspend fun listResources(): List<McpResourceDef> = resources
        override suspend fun readResource(uri: String): String = resourceBodies[uri] ?: "(empty)"
        override suspend fun listPrompts(): List<McpPromptDef> = emptyList()
        override suspend fun getPrompt(name: String, arguments: Map<String, String>): String = ""
        override suspend fun close() {}
    }

    private class SingleLoopDao(private var loop: LoopEntity) : LoopDao {
        override suspend fun upsert(loop: LoopEntity): Long = loop.id
        override fun stream(): Flow<List<LoopEntity>> = flowOf(listOf(loop))
        override suspend fun enabled(): List<LoopEntity> = listOf(loop)
        override suspend fun get(id: Long): LoopEntity? = loop.takeIf { it.id == id }
        override suspend fun getByGid(gid: String): LoopEntity? = loop.takeIf { it.gid == gid }
        override suspend fun setEnabled(id: Long, enabled: Boolean, now: Long) {}
        override suspend fun markRan(id: Long, ranAt: Long) { loop = loop.copy(lastRunAt = ranAt) }
        override suspend fun claimRun(id: Long, expectedLastRunAt: Long, ranAt: Long): Int {
            if (loop.id != id || loop.lastRunAt != expectedLastRunAt) return 0
            loop = loop.copy(lastRunAt = ranAt)
            return 1
        }
        override suspend fun setWritesAuthorized(id: Long, authorized: Boolean) {}
        override suspend fun delete(id: Long) {}
        override suspend fun clearAll() {}
    }

    private class NoopRunDao : LoopRunDao {
        override suspend fun insert(run: LoopRunEntity): Long = 1L
        override fun streamForLoop(loopId: Long, limit: Int): Flow<List<LoopRunEntity>> = flowOf(emptyList())
        override suspend fun deleteForLoop(loopId: Long) {}
        override suspend fun pruneForLoop(loopId: Long, keep: Int) {}
        override suspend fun clearAll() {}
    }
}
