package io.nisfeb.talon.ai

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class McpStdioClientTest {

    private val fakeServerScript = """
import json, sys

for raw in sys.stdin:
    line = raw.strip()
    if not line:
        continue
    msg = json.loads(line)
    mid = msg.get("id")
    method = msg.get("method")
    if method == "notifications/initialized":
        continue
    if method == "initialize":
        res = {
            "protocolVersion": "2025-11-25",
            "capabilities": {"tools": {}, "resources": {}, "prompts": {}},
            "serverInfo": {"name": "py-stdio-test", "version": "0.1"}
        }
    elif method == "tools/list":
        res = {
            "tools": [
                {
                    "name": "echo_note",
                    "description": "Echo input",
                    "inputSchema": {"type": "object", "properties": {"msg": {"type": "string"}}},
                    "annotations": {"readOnlyHint": True}
                }
            ]
        }
    elif method == "tools/call":
        args = msg.get("params", {}).get("arguments", {})
        res = {"content": [{"type": "text", "text": "echo:" + str(args.get("msg", ""))}]}
    elif method == "resources/list":
        res = {"resources": [{"uri": "mem://hello", "name": "Hello", "description": "greeting", "mimeType": "text/plain"}]}
    elif method == "resources/read":
        res = {"contents": [{"uri": "mem://hello", "text": "stdio-resource-body"}]}
    elif method == "prompts/list":
        res = {"prompts": [{"name": "greet", "description": "Greet someone", "arguments": [{"name": "who", "required": True}]}]}
    elif method == "prompts/get":
        who = msg.get("params", {}).get("arguments", {}).get("who", "world")
        res = {"messages": [{"role": "user", "content": {"type": "text", "text": "Hello " + who}}]}
    else:
        res = {}
    if mid is not None:
        sys.stdout.write(json.dumps({"jsonrpc": "2.0", "id": mid, "result": res}) + "\n")
        sys.stdout.flush()
""".trimIndent()

    @Test
    fun `stdio MCP transport speaks JSON-RPC over stdin and stdout`() = runBlocking {
        val conn = createStdioMcpConnection(
            command = "python3",
            args = listOf("-u", "-c", fakeServerScript),
        )
        assertNotNull(conn, "Desktop must support stdio MCP")
        try {
            conn.initialize()

            val tools = conn.listTools()
            assertEquals(1, tools.size)
            assertEquals("echo_note", tools[0].name)
            assertEquals(true, tools[0].annotations?.readOnlyHint)

            val callOut = conn.callTool("echo_note", buildJsonObject { put("msg", JsonPrimitive("talon")) })
            assertEquals("echo:talon", callOut)

            val resources = conn.listResources()
            assertEquals(listOf("mem://hello"), resources.map { it.uri })
            assertEquals("stdio-resource-body", conn.readResource("mem://hello"))

            val prompts = conn.listPrompts()
            assertEquals(listOf("greet"), prompts.map { it.name })
            assertEquals("Hello Urbit", conn.getPrompt("greet", mapOf("who" to "Urbit")))
        } finally {
            conn.close()
        }
    }
}
