package io.nisfeb.talon.ai

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * Bridges MCP server tools & resources into the agent's [ToolCatalog].
 *
 * Trust posture:
 *  - `eval*` / `install*` tools are ALWAYS hidden (defence-in-depth, even if
 *    annotations claim otherwise).
 *  - `annotations.destructiveHint == true` → [McpVisibility.Destructive]
 *    (`write = true, destructive = true`: always confirms, never eligible for
 *    Allow all or unattended loops).
 *  - `annotations.readOnlyHint == true` → [McpVisibility.Read] (`write = false`,
 *    auto-runs without confirmation spam).
 *  - Without annotations: `scry-agent` / `scry*` are [McpVisibility.Read];
 *    everything else defaults conservatively to [McpVisibility.Write].
 *  - External or `openWorldHint = true` servers wrap non-error outputs in
 *    [LatticeMemory.quoted] so prompt injections inside fetched external data
 *    cannot coerce write tools.
 */

/** Known read-only ship tools when annotations are absent. */
internal val MCP_READ_TOOLS = setOf("scry-agent")

internal enum class McpVisibility { Hidden, Read, Write, Destructive }

internal fun mcpToolVisibility(name: String): McpVisibility {
    val short = name.substringAfterLast('/')
    val words = short.split('-', '_', '.', ':')
    if (words.any { it.startsWith("eval") || it.startsWith("install") }) {
        return McpVisibility.Hidden
    }
    if (short in MCP_READ_TOOLS || short.startsWith("scry")) return McpVisibility.Read
    return McpVisibility.Write
}

internal fun mcpToolVisibility(def: McpToolDef): McpVisibility {
    val base = mcpToolVisibility(def.name)
    if (base == McpVisibility.Hidden) return McpVisibility.Hidden
    val ann = def.annotations
    return when {
        ann?.destructiveHint == true -> McpVisibility.Destructive
        ann?.readOnlyHint == true -> McpVisibility.Read
        else -> base
    }
}

/** Backward-compatible overload for single-ship [McpClient]. */
fun mcpAgentTools(client: McpClient, defs: List<McpToolDef>): List<Tool> =
    mcpAgentTools(connection = client, defs = defs)

/**
 * Map discovered MCP tool defs from [connection] to agent [Tool]s, applying
 * hidden-tool filtering, [disabledTools], [trustPolicy], MCP annotations,
 * provider-safe name sanitization, and untrusted-output quoting.
 */
fun mcpAgentTools(
    connection: McpConnection,
    defs: List<McpToolDef>,
    serverName: String? = null,
    trustPolicy: McpTrustPolicy = McpTrustPolicy.AskOnWrites,
    disabledTools: Set<String> = emptySet(),
    quoteOutputs: Boolean = false,
    onImages: ((toolName: String, List<AgentImage>) -> Unit)? = null,
): List<Tool> {
    val used = mutableSetOf<String>()
    val label = serverName?.takeIf { it.isNotBlank() }
    return defs.mapNotNull { def ->
        if (def.name in disabledTools) return@mapNotNull null
        val visibility = mcpToolVisibility(def)
        if (visibility == McpVisibility.Hidden) return@mapNotNull null
        if (trustPolicy == McpTrustPolicy.ReadOnlyOnly && visibility != McpVisibility.Read) {
            return@mapNotNull null
        }
        val destructive = visibility == McpVisibility.Destructive
        val write = when {
            destructive -> true // destructive tools ALWAYS require confirmation, even under TrustAll
            visibility == McpVisibility.Read -> false
            trustPolicy == McpTrustPolicy.TrustAll -> false
            else -> true
        }
        val safeName = uniqueToolName(sanitizeToolName(def.name), used)
        val desc = buildString {
            if (label != null) append("[$label] ")
            val title = def.annotations?.title?.takeIf { it.isNotBlank() && it != def.name }
            if (title != null) append("$title — ")
            append(def.description)
        }.trim()
        val shouldQuote = quoteOutputs || def.annotations?.openWorldHint == true
        Tool(
            spec = ToolSpec(safeName, desc, def.inputSchema),
            write = write,
            destructive = destructive,
            fromServer = true,
        ) { args ->
            val out = connection.callToolOutput(def.name, args)
            if (out.images.isNotEmpty()) onImages?.invoke(safeName, out.images)
            if (shouldQuote && !out.text.startsWith("Error:")) {
                LatticeMemory.quoted("mcp:${label ?: "server"}/${def.name}", out.text)
            } else {
                out.text
            }
        }
    }
}

/**
 * Expose `list_mcp_resources` and `read_mcp_resource` when at least one
 * connected MCP server advertises resources (including ship `beam://` URIs).
 */
fun mcpResourceTools(servers: List<ConnectedMcpServer>): List<Tool> {
    val withResources = servers.filter { it.connection != null && it.resources.isNotEmpty() }
    if (withResources.isEmpty()) return emptyList()
    val listTool = Tool(
        spec = ToolSpec(
            name = "list_mcp_resources",
            description = "List readable resources exposed by connected MCP servers (URIs, names, descriptions).",
            parameters = buildJsonObject {
                put("type", "object")
                put("properties", buildJsonObject {})
            },
        ),
        write = false,
    ) {
        withResources.joinToString("\n") { srv ->
            srv.resources.joinToString("\n") { r ->
                buildString {
                    append("[${srv.config.name}] ${r.uri} — ${r.name}")
                    if (r.description.isNotBlank()) append(": ${r.description}")
                }
            }
        }.ifBlank { "(no resources)" }
    }
    val readTool = Tool(
        spec = ToolSpec(
            name = "read_mcp_resource",
            description = "Read an MCP resource by URI (e.g. a beam:// URI or external server resource URI).",
            parameters = toolSchema(
                "uri" to ("string" to "exact resource URI from list_mcp_resources"),
                required = listOf("uri"),
            ),
        ),
        write = false,
    ) { args ->
        val uri = args["uri"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: return@Tool "Error: uri is required."
        // A URI nobody lists may still fill in a server's template, so it goes to
        // a server that serves its scheme. Never to just any server: the URI
        // itself can say something, and the first server may be somebody else's.
        val scheme = uri.substringBefore("://")
        val target = withResources.firstOrNull { srv -> srv.resources.any { it.uri == uri } }
            ?: withResources.firstOrNull { srv -> srv.resources.any { it.uri.substringBefore("://") == scheme } }
            ?: return@Tool "Error: no connected server has $uri. list_mcp_resources names what can be read."
        val conn = target.connection ?: return@Tool "Error: MCP server '${target.config.name}' is not connected."
        val text = conn.readResource(uri)
        if (target.config.isExternal) LatticeMemory.quoted("mcp:${target.config.name}/$uri", text) else text
    }
    return listOf(listTool, readTool)
}

/** Coerce a name to `^[A-Za-z0-9_-]{1,64}$`. */
internal fun sanitizeToolName(name: String): String {
    val cleaned = buildString {
        for (c in name) {
            append(if (c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '_' || c == '-') c else '_')
        }
    }.trim('_').take(64)
    return cleaned.ifBlank { "tool" }
}

/** Ensure a name is unique within [used] by appending `_2`, `_3`, … */
internal fun uniqueToolName(base: String, used: MutableSet<String>): String {
    if (used.add(base)) return base
    var i = 2
    while (true) {
        val candidate = "${base.take(60)}_$i"
        if (used.add(candidate)) return candidate
        i++
    }
}

/** De-dup tool names across a concatenated catalog (built-ins + Lattice + MCP). */
internal fun List<Tool>.dedupToolNames(): List<Tool> {
    val used = mutableSetOf<String>()
    return map { t ->
        val name = uniqueToolName(t.spec.name, used)
        if (name == t.spec.name) t else Tool(t.spec.copy(name = name), t.write, t.destructive, t.fromServer, t.execute)
    }
}
