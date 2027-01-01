package io.nisfeb.talon.ai

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Pins the trust-posture classification (what the model may see / must
 * confirm) and the tool-result flattening — the two pure pieces of the
 * MCP bridge. Getting the classification wrong is a security issue, so
 * it's worth a test even though the transport itself needs a live ship.
 */
class McpToolsTest {

    @Test
    fun `eval and install tools are hidden`() {
        assertEquals(McpVisibility.Hidden, mcpToolVisibility("mcp/eval-thread-builder"))
        assertEquals(McpVisibility.Hidden, mcpToolVisibility("mcp/install-mcp-feature"))
        // Defence-in-depth: renamed/namespaced eval or install stays hidden.
        assertEquals(McpVisibility.Hidden, mcpToolVisibility("custom/eval-hoon"))
        assertEquals(McpVisibility.Hidden, mcpToolVisibility("install-desk"))
        assertEquals(McpVisibility.Hidden, mcpToolVisibility("run-eval-now"))
        assertEquals(McpVisibility.Hidden, mcpToolVisibility("evaluate-code"))
        // Word PREFIX, so mid-name eval spellings stay hidden too…
        assertEquals(McpVisibility.Hidden, mcpToolVisibility("hoon-evaluator"))
        assertEquals(McpVisibility.Hidden, mcpToolVisibility("run-evaluate-now"))
        // …but not mid-WORD: these are ordinary tools.
        assertEquals(McpVisibility.Write, mcpToolVisibility("retrieval-search"))
        assertEquals(McpVisibility.Write, mcpToolVisibility("uninstall-nothing"))
    }

    @Test
    fun `scry tools are read, everything else is write-gated`() {
        assertEquals(McpVisibility.Read, mcpToolVisibility("mcp/scry-agent"))
        assertEquals(McpVisibility.Read, mcpToolVisibility("scry-anything"))
        // poke + unknown default to write (confirm gate).
        assertEquals(McpVisibility.Write, mcpToolVisibility("mcp/poke-agent"))
        assertEquals(McpVisibility.Write, mcpToolVisibility("mcp/some-future-tool"))
    }

    private fun result(text: String) = Json.parseToJsonElement(text).jsonObject

    @Test
    fun `extractToolText joins content text blocks`() {
        val r = result("""{"content":[{"type":"text","text":"a"},{"type":"text","text":"b"}]}""")
        assertEquals("a\nb", McpClient.extractToolText(r))
    }

    @Test
    fun `extractToolText surfaces isError`() {
        val r = result("""{"content":[{"type":"text","text":"boom"}],"isError":true}""")
        assertEquals("Error: boom", McpClient.extractToolText(r))
    }

    @Test
    fun `extractToolText handles empty content`() {
        assertEquals("(no output)", McpClient.extractToolText(result("""{"content":[]}""")))
        assertEquals("(no output)", McpClient.extractToolText(result("""{}""")))
    }

    @Test
    fun `extractToolText surfaces structuredContent when there is no text block`() {
        // Structured tools (e.g. get-our-id) return structuredContent and
        // NO content[].text — that read as "(no output)" and made every
        // structured tool look like it returned nothing.
        val r = result("""{"structuredContent":{"ship":"~sampel-palnet"},"isError":false}""")
        val out = McpClient.extractToolText(r)
        assertTrue(out.contains("~sampel-palnet"), "must surface the structured data: $out")
    }

    @Test
    fun `extractToolText reads text nested under a resource block`() {
        val r = result("""{"content":[{"type":"resource","resource":{"uri":"x","text":"file body"}}]}""")
        assertEquals("file body", McpClient.extractToolText(r))
    }

    @Test
    fun `extractToolText combines text and structuredContent`() {
        val r = result("""{"content":[{"type":"text","text":"summary"}],"structuredContent":{"n":3}}""")
        val out = McpClient.extractToolText(r)
        assertTrue(out.contains("summary") && out.contains("\"n\":3"), out)
    }

    @Test
    fun `sanitizeToolName coerces namespaced MCP names to the provider pattern`() {
        // The bug: an MCP tool named with a "/" (or ":" / "%") was sent as
        // a function name and the provider 400'd the whole request with
        // tools.N.name must match ^[A-Za-z0-9_-]{1,128}$.
        val pattern = Regex("^[A-Za-z0-9_-]{1,64}$")
        listOf(
            "chat/send" to "chat_send",
            "%settings:get" to "settings_get",
            "scry-agent" to "scry-agent", // already valid, unchanged
            "poke agent!" to "poke_agent",
        ).forEach { (input, expected) ->
            val out = sanitizeToolName(input)
            assertEquals(expected, out, "for '$input'")
            assertTrue(pattern.matches(out), "'$out' must match the provider pattern")
        }
        // Never blank, even when every char is illegal.
        assertEquals("tool", sanitizeToolName("///"))
        assertTrue(pattern.matches(sanitizeToolName("////")))
    }

    @Test
    fun `mcpAgentTools sanitizes names, de-dups, and drops hidden tools`() {
        val schema = JsonObject(emptyMap())
        // Dispatch closures are never invoked here, so a throwaway client is fine.
        val client = McpClient(
            HttpClient(MockEngine { respond("", HttpStatusCode.OK) }),
            "http://localhost",
        )
        val defs = listOf(
            McpToolDef("chat/send", "send", schema),
            McpToolDef("chat:send", "send2", schema), // sanitizes to the same base
            McpToolDef("mcp/eval-thread-builder", "danger", schema), // hidden
        )
        val tools = mcpAgentTools(client, defs)
        // eval is dropped; the two collide-on-sanitize names are made unique.
        assertEquals(listOf("chat_send", "chat_send_2"), tools.map { it.spec.name })
        val pattern = Regex("^[A-Za-z0-9_-]{1,64}$")
        assertTrue(tools.all { pattern.matches(it.spec.name) })
    }

    @Test
    fun `dedupToolNames keeps the first occurrence and renames later duplicates`() {
        // The cross-catalog case mcpAgentTools can't see: a ship tool whose
        // sanitized name equals a built-in. Built-ins come first in the
        // concatenation, so the built-in keeps the name and the MCP tool is
        // renamed — two advertised specs with the same name would 400 the
        // whole provider request.
        fun t(name: String) = Tool(
            spec = ToolSpec(name, "", JsonObject(emptyMap())),
            write = false,
            execute = { "" },
        )
        val builtin = t("search_history")
        val other = t("read_conversation")
        val colliding = t("search_history")
        val out = listOf(builtin, other, colliding).dedupToolNames()
        assertEquals(listOf("search_history", "read_conversation", "search_history_2"), out.map { it.spec.name })
        // Untouched entries are the same instances; the renamed one keeps
        // its own execute closure, so dispatch still reaches the MCP tool.
        assertTrue(out[0] === builtin && out[1] === other)
        assertTrue(out[2].execute === colliding.execute)
        assertTrue(Regex("^[A-Za-z0-9_-]{1,64}$").matches(out[2].spec.name))
    }

    /** A ship whose [routes] answer a POST, each with a status and a body; what was asked, as "METHOD path". */
    private fun mcpShip(asked: MutableList<String>, routes: Map<String, Pair<HttpStatusCode, String>>, full: Boolean = false) = McpClient(
        HttpClient(MockEngine { req ->
            asked += "${req.method.value} ${req.url.encodedPath}"
            // A session belongs to the address that gave it.
            req.headers["Mcp-Session-Id"]?.let { assertEquals("s-${req.url.encodedPath.removeSuffix("/api/tools")}", it) }
            val (status, body) = routes[req.url.encodedPath] ?: (HttpStatusCode.NotFound to "")
            respond(body, status, io.ktor.http.headersOf("Mcp-Session-Id", "s-${req.url.encodedPath}"))
        }) { install(io.ktor.client.plugins.HttpTimeout) },
        if (full) "https://ship.test/mcp" else "https://ship.test/",
        fullEndpointUrl = full,
    )

    private val answers = HttpStatusCode.OK to """{"jsonrpc":"2.0","id":1,"result":{"tools":[{"name":"call_tool"}]}}"""

    @Test
    fun `a ship with no MCP at its root is asked at Grubbery's own, and everything after goes there`() = runTest {
        // Nothing bound, another app's page at the root, and another app's JSON refusal.
        listOf(
            HttpStatusCode.NotFound to "",
            HttpStatusCode.OK to "<html></html>",
            HttpStatusCode.NotFound to """{"error":"not found"}""",
        ).forEach { atRoot ->
            val asked = mutableListOf<String>()
            val client = mcpShip(asked, mapOf("/mcp" to atRoot, "/grubbery/mcp" to answers, "/grubbery/mcp/api/tools" to answers))
            repeat(2) { client.initialize() }
            client.listTools()
            client.callTool("x", JsonObject(emptyMap()))
            assertEquals("s-/grubbery/mcp", client.currentSessionId)
            client.close()
            assertEquals(
                listOf("POST /mcp", "POST /grubbery/mcp", "POST /grubbery/mcp", "POST /grubbery/mcp", "GET /grubbery/mcp/api/tools", "POST /grubbery/mcp", "DELETE /grubbery/mcp"),
                asked, "$atRoot",
            )
        }
    }

    @Test
    fun `a root MCP that answers, or refuses for itself, is not passed over`() = runTest {
        suspend fun asked(atRoot: Pair<HttpStatusCode, String>, full: Boolean = false): Pair<Throwable?, List<String>> {
            val asked = mutableListOf<String>()
            val failure = runCatching { mcpShip(asked, mapOf("/mcp" to atRoot, "/grubbery/mcp" to answers), full).initialize() }.exceptionOrNull()
            return failure to asked.filter { "grubbery" in it }
        }
        assertEquals(null to emptyList(), asked(answers))
        val refused = asked(HttpStatusCode.OK to """{"jsonrpc":"2.0","id":1,"error":{"code":-1,"message":"no"}}""")
        assertTrue(refused.first is McpException && refused.second.isEmpty(), "$refused")
        val signedOut = asked(HttpStatusCode.Unauthorized to "")
        assertTrue("401" in signedOut.first!!.message!! && signedOut.second.isEmpty(), "$signedOut")
        // A server elsewhere, given by its whole address, is asked nowhere else.
        val elsewhere = asked(HttpStatusCode.NotFound to "", full = true)
        assertTrue("404" in elsewhere.first!!.message!! && elsewhere.second.isEmpty(), "$elsewhere")
    }

    @Test
    fun `where neither answers the first refusal is the one said, and a later try starts at the root`() = runTest {
        val asked = mutableListOf<String>()
        val client = mcpShip(asked, mapOf("/grubbery/mcp" to (HttpStatusCode.Forbidden to "forbidden")))
        repeat(2) { assertTrue("404" in runCatching { client.initialize() }.exceptionOrNull()!!.message!!) }
        assertEquals(listOf("POST /mcp", "POST /grubbery/mcp", "POST /mcp", "POST /grubbery/mcp"), asked)
    }

    @Test
    fun `isLoopbackHost recognizes only localhost forms`() {
        // These pass the ship's HTTPS-or-loopback gate over http; the rest
        // trip the bodyless 400 → drive the "use https" diagnostic.
        assertTrue(McpClient.isLoopbackHost("localhost"))
        assertTrue(McpClient.isLoopbackHost("127.0.0.1"))
        assertTrue(McpClient.isLoopbackHost("127.13.2.9"))
        assertTrue(McpClient.isLoopbackHost("::1"))
        assertTrue(McpClient.isLoopbackHost("[::1]"))
        assertFalse(McpClient.isLoopbackHost("ship.example.com"))
        assertFalse(McpClient.isLoopbackHost("192.168.1.50"))
        assertFalse(McpClient.isLoopbackHost("10.0.0.5"))
    }

    @Test
    fun `listTools follows nextCursor pagination`() = runTest {
        val cursorsSeen = mutableListOf<String?>()
        val client = McpClient(
            HttpClient(MockEngine { req ->
                val body = Json.parseToJsonElement(req.body.toByteArray().decodeToString()).jsonObject
                val cursor = (body["params"] as? JsonObject)?.get("cursor")?.jsonPrimitive?.content
                cursorsSeen += cursor
                val reply = when (cursor) {
                    null -> """{"jsonrpc":"2.0","id":1,"result":{"tools":[{"name":"scry-a","description":"a","inputSchema":{"type":"object"}}],"nextCursor":"p2"}}"""
                    "p2" -> """{"jsonrpc":"2.0","id":2,"result":{"tools":[{"name":"scry-b","description":"b","inputSchema":{"type":"object"}}]}}"""
                    else -> error("unexpected cursor $cursor")
                }
                respond(reply, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
            }),
            "https://ship.example",
        )
        val defs = client.listTools()
        assertEquals(listOf("scry-a", "scry-b"), defs.map { it.name })
        assertEquals(listOf(null, "p2"), cursorsSeen)
    }

    @Test
    fun `listTools expands Grubbery dispatcher via registry and degrades cleanly on 404`() = runTest {
        var registryStatus = HttpStatusCode.OK
        val client = McpClient(
            HttpClient(MockEngine { req ->
                if (req.method == HttpMethod.Get && req.url.encodedPath.endsWith("/mcp/api/tools")) {
                    if (registryStatus == HttpStatusCode.OK) {
                        respond(
                            """{"result":{"tools":[{"name":"scry-desk","description":"read desk","inputSchema":{"type":"object"}},{"name":"poke-desk","description":"poke desk","inputSchema":{"type":"object"}}]}}""",
                            HttpStatusCode.OK,
                            headersOf(HttpHeaders.ContentType, "application/json"),
                        )
                    } else {
                        respond("not found", registryStatus)
                    }
                } else {
                    respond(
                        """{"jsonrpc":"2.0","id":1,"result":{"tools":[{"name":"call_tool","description":"dispatch","inputSchema":{}},{"name":"list_tools","description":"list","inputSchema":{}},{"name":"echo","description":"echo","inputSchema":{}}]}}""",
                        HttpStatusCode.OK,
                        headersOf(HttpHeaders.ContentType, "application/json"),
                    )
                }
            }),
            "https://ship.example",
        )
        assertEquals(listOf("scry-desk", "poke-desk"), client.listTools().map { it.name })

        registryStatus = HttpStatusCode.NotFound
        assertEquals(listOf("call_tool", "list_tools", "echo"), client.listTools().map { it.name })
    }
}
