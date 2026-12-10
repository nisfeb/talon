package io.nisfeb.talon.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.ktor.client.HttpClient
import io.nisfeb.talon.ai.ConnectedMcpServer
import io.nisfeb.talon.ai.McpHub
import io.nisfeb.talon.ai.McpPromptDef
import io.nisfeb.talon.ai.McpServerConfig
import io.nisfeb.talon.ai.McpSurface
import io.nisfeb.talon.ai.McpTransportKind
import io.nisfeb.talon.ai.McpTrustPolicy
import io.nisfeb.talon.ai.McpVisibility
import io.nisfeb.talon.ai.mcpToolVisibility
import io.nisfeb.talon.util.nowMs
import kotlinx.coroutines.launch

/**
 * In-Assistant Tools & MCP Inspector dialog: shows every connected MCP server,
 * health status, per-tool read/write/destructive badges with live enable/disable
 * toggles, discovered MCP prompts, resource counts, and an explicit Refresh action.
 */
@Composable
fun McpToolsInspectorDialog(
    servers: List<ConnectedMcpServer>,
    configured: List<McpServerConfig>,
    refreshing: Boolean,
    onRefresh: () -> Unit,
    onToggleTool: (serverId: String, toolName: String, enabled: Boolean) -> Unit,
    onRunPrompt: ((ConnectedMcpServer, McpPromptDef) -> Unit)? = null,
    onDismiss: () -> Unit,
) {
    val allConfigs = remember(configured) { McpServerConfig.withShipDefault(configured) }
    val byId = remember(servers) { servers.associateBy { it.config.id } }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("MCP Tools & Servers")
                IconButton(
                    tip = "Refresh MCP servers",
                    enabled = !refreshing,
                    onClick = onRefresh,
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = "Refresh MCP servers")
                }
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (refreshing) {
                    Text(
                        "Refreshing connected servers…",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                allConfigs.forEach { cfg ->
                    val live = byId[cfg.id]
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        tonalElevation = 1.dp,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(cfg.name, style = MaterialTheme.typography.titleSmall)
                                    val sub = when {
                                        !cfg.enabled -> "Disabled"
                                        !cfg.supportedHere -> "Desktop only (stdio)"
                                        live == null -> "Not connected"
                                        live.error != null -> live.error
                                        else -> buildString {
                                            append("${live.tools.size} tools")
                                            if (live.resources.isNotEmpty()) append(" · ${live.resources.size} resources")
                                            if (live.prompts.isNotEmpty()) append(" · ${live.prompts.size} prompts")
                                        }
                                    }
                                    Text(
                                        sub,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (live?.error != null) MaterialTheme.colorScheme.error
                                        else MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            if (live != null && live.tools.isNotEmpty()) {
                                HorizontalDivider()
                                live.tools.forEach { def ->
                                    val vis = mcpToolVisibility(def)
                                    if (vis == McpVisibility.Hidden) return@forEach
                                    val on = def.name !in cfg.disabledTools
                                    val badge = when (vis) {
                                        McpVisibility.Read -> "Read"
                                        McpVisibility.Write -> "Write"
                                        McpVisibility.Destructive -> "Destructive"
                                        McpVisibility.Hidden -> "Hidden"
                                    }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            ) {
                                                Text(
                                                    def.name,
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    fontWeight = FontWeight.Medium,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                                Text(
                                                    badge,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = when (vis) {
                                                        McpVisibility.Read -> MaterialTheme.colorScheme.primary
                                                        McpVisibility.Destructive -> MaterialTheme.colorScheme.error
                                                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                                                    },
                                                )
                                            }
                                            if (def.description.isNotBlank()) {
                                                Text(
                                                    def.description,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                        }
                                        Switch(
                                            checked = on,
                                            onCheckedChange = { checked -> onToggleTool(cfg.id, def.name, checked) },
                                        )
                                    }
                                }
                            }
                            if (live != null && live.prompts.isNotEmpty() && onRunPrompt != null) {
                                HorizontalDivider()
                                Text(
                                    "Prompts",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                live.prompts.forEach { prompt ->
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable { onRunPrompt(live, prompt) }
                                            .padding(vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text("/${prompt.name}", style = MaterialTheme.typography.bodyMedium)
                                            if (prompt.description.isNotBlank()) {
                                                Text(
                                                    prompt.description,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                        }
                                        Text(
                                            "Use",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        },
    )
}

/**
 * Settings → AI → MCP Servers management section: add/edit/remove/test remote
 * Streamable HTTP & Desktop local stdio MCP servers, configure trust policies,
 * and grant sticky opt-in approval for Voice and Loops surfaces.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun McpServersSettingsSection(
    uiSettings: UiSettings,
    shipHttp: HttpClient? = null,
    shipBaseUrl: String? = null,
    bareHttp: HttpClient? = null,
) {
    val stored by uiSettings.mcpServers.collectAsState()
    val servers = remember(stored) { McpServerConfig.withShipDefault(stored) }
    val scope = rememberCoroutineScope()
    var editing by remember { mutableStateOf<McpServerConfig?>(null) }
    var adding by remember { mutableStateOf(false) }
    var pendingApprove by remember { mutableStateOf<Pair<McpServerConfig, McpSurface>?>(null) }
    var testStatus by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    val ownedClient = remember(bareHttp) { if (bareHttp == null) io.nisfeb.talon.util.createAppHttpClient() else null }
    androidx.compose.runtime.DisposableEffect(ownedClient) {
        onDispose { ownedClient?.close() }
    }
    val testClient = bareHttp ?: ownedClient!!

    fun saveServer(updated: McpServerConfig) {
        val next = if (servers.any { it.id == updated.id }) {
            servers.map { if (it.id == updated.id) updated else it }
        } else {
            servers + updated
        }
        uiSettings.setMcpServers(next)
    }

    fun removeServer(id: String) {
        if (id == McpServerConfig.SHIP_SERVER_ID) return
        uiSettings.setMcpServers(servers.filterNot { it.id == id })
    }

    Spacer(Modifier.height(16.dp))
    HorizontalDivider()
    Spacer(Modifier.height(8.dp))
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text("MCP Servers", style = MaterialTheme.typography.bodyLarge)
            Text(
                "Connect external Streamable HTTP" +
                    (if (isLocalMcpSupported) " or local stdio" else "") +
                    " MCP tool servers to your assistant, loops, and voice mode.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        OutlinedButton(onClick = { adding = true }) {
            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.size(4.dp))
            Text("Add server")
        }
    }
    Spacer(Modifier.height(8.dp))

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        servers.forEach { srv ->
            Surface(
                shape = MaterialTheme.shapes.medium,
                tonalElevation = 1.dp,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(srv.name, style = MaterialTheme.typography.titleSmall)
                            val detail = when (srv.transport) {
                                McpTransportKind.ShipEyre -> "Built-in node (/mcp)"
                                McpTransportKind.StreamableHttp -> srv.url
                                McpTransportKind.Stdio -> "${srv.command} ${srv.args.joinToString(" ")}".trim() +
                                    if (!isLocalMcpSupported) " (desktop only)" else ""
                            }
                            Text(
                                detail,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Switch(
                            checked = srv.enabled,
                            onCheckedChange = { on -> saveServer(srv.copy(enabled = on)) },
                        )
                    }

                    // Surface opt-in chips (Assistant, Loops, Voice with sticky approval)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        McpSurface.entries.forEach { surface ->
                            val selected = surface in srv.surfaces
                            FilterChip(
                                selected = selected,
                                onClick = {
                                    if (selected) {
                                        saveServer(srv.disableSurface(surface))
                                    } else if (srv.needsApproval(surface)) {
                                        pendingApprove = srv to surface
                                    } else {
                                        saveServer(srv.approveAndEnable(surface))
                                    }
                                },
                                label = { Text(surface.name) },
                            )
                        }
                    }

                    // Trust policy + actions
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        val policyLabel = when (srv.trustPolicy) {
                            McpTrustPolicy.AskOnWrites -> "Ask on writes"
                            McpTrustPolicy.ReadOnlyOnly -> "Read-only"
                            McpTrustPolicy.TrustAll -> "Trust writes"
                        }
                        TextButton(
                            onClick = {
                                val policies = McpTrustPolicy.entries
                                val next = policies[(policies.indexOf(srv.trustPolicy) + 1) % policies.size]
                                saveServer(srv.copy(trustPolicy = next))
                            },
                        ) { Text("Policy: $policyLabel") }
                        Spacer(Modifier.weight(1f))
                        if (srv.supportedHere) {
                            TextButton(
                                onClick = {
                                    testStatus = testStatus + (srv.id to "Testing…")
                                    scope.launch {
                                        val res = McpHub.testServer(srv, shipHttp, shipBaseUrl, testClient)
                                        val msg = res.fold(
                                            onSuccess = { s ->
                                                "Connected: ${s.toolCount} tools, ${s.resourceCount} resources, ${s.promptCount} prompts"
                                            },
                                            onFailure = { e -> "Failed: ${e.message ?: e::class.simpleName}" },
                                        )
                                        testStatus = testStatus + (srv.id to msg)
                                    }
                                },
                            ) { Text("Test") }
                        }
                        if (srv.id != McpServerConfig.SHIP_SERVER_ID) {
                            IconButton(tip = "Edit server", onClick = { editing = srv }) {
                                Icon(Icons.Default.Edit, contentDescription = "Edit server", modifier = Modifier.size(18.dp))
                            }
                            IconButton(tip = "Remove server", onClick = { removeServer(srv.id) }) {
                                Icon(Icons.Default.Delete, contentDescription = "Remove server", modifier = Modifier.size(18.dp))
                            }
                        }
                    }

                    testStatus[srv.id]?.let { msg ->
                        Text(
                            msg,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (msg.startsWith("Failed")) MaterialTheme.colorScheme.error
                            else MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
        }
    }

    // One-time sticky opt-in confirmation when first enabling Loops or Voice for a server.
    pendingApprove?.let { (srv, surface) ->
        AlertDialog(
            onDismissRequest = { pendingApprove = null },
            title = { Text("Enable ${srv.name} in ${surface.name}?") },
            text = {
                val note = when (surface) {
                    McpSurface.Voice -> "Tools from \"${srv.name}\" will be available in voice mode (requiring phone unlock when locked). Once approved, this setting sticks and won't ask again."
                    McpSurface.Loops -> "Tools from \"${srv.name}\" will be available to scheduled loops (destructive tools stay blocked). Once approved, this setting sticks and won't ask again."
                    McpSurface.Assistant -> "Tools from \"${srv.name}\" will be available in the Assistant."
                }
                Text(note)
            },
            confirmButton = {
                Button(
                    onClick = {
                        saveServer(srv.approveAndEnable(surface))
                        pendingApprove = null
                    },
                ) { Text("Approve") }
            },
            dismissButton = {
                TextButton(onClick = { pendingApprove = null }) { Text("Cancel") }
            },
        )
    }

    if (adding || editing != null) {
        McpServerEditDialog(
            initial = editing,
            onSave = { cfg ->
                saveServer(cfg)
                adding = false
                editing = null
            },
            onDismiss = {
                adding = false
                editing = null
            },
        )
    }
}

/** Parse newline-delimited `Key: Value` or `KEY=VALUE` lines into an ordered map. */
internal fun parseKeyValueLines(raw: String, separator: Char): Map<String, String> {
    val out = LinkedHashMap<String, String>()
    for (line in raw.lineSequence()) {
        val trimmed = line.trim()
        if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
        val idx = trimmed.indexOf(separator)
        if (idx <= 0) continue
        val key = trimmed.substring(0, idx).trim()
        val value = trimmed.substring(idx + 1).trim()
        if (key.isNotEmpty()) out[key] = value
    }
    return out
}

internal fun formatKeyValueLines(map: Map<String, String>, separator: String): String =
    map.entries.joinToString("\n") { (k, v) -> "$k$separator$v" }

@Composable
private fun McpServerEditDialog(
    initial: McpServerConfig?,
    onSave: (McpServerConfig) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by remember { mutableStateOf(initial?.name.orEmpty()) }
    var transport by remember {
        mutableStateOf(
            initial?.transport?.takeUnless { it == McpTransportKind.ShipEyre }
                ?: McpTransportKind.StreamableHttp,
        )
    }
    var url by remember { mutableStateOf(initial?.url.orEmpty()) }
    var bearer by remember { mutableStateOf(initial?.bearerToken.orEmpty()) }
    var headersText by remember { mutableStateOf(formatKeyValueLines(initial?.headers.orEmpty(), ": ")) }
    var command by remember { mutableStateOf(initial?.command.orEmpty()) }
    var argsText by remember { mutableStateOf(initial?.args?.joinToString(" ").orEmpty()) }
    var envText by remember { mutableStateOf(formatKeyValueLines(initial?.env.orEmpty(), "=")) }

    val valid = name.isNotBlank() && when (transport) {
        McpTransportKind.StreamableHttp -> url.trim().startsWith("https://") || url.trim().startsWith("http://")
        McpTransportKind.Stdio -> command.isNotBlank()
        McpTransportKind.ShipEyre -> true
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "Add MCP server" else "Edit MCP server") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Server name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (isLocalMcpSupported) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = transport == McpTransportKind.StreamableHttp,
                            onClick = { transport = McpTransportKind.StreamableHttp },
                            label = { Text("Remote HTTP") },
                        )
                        FilterChip(
                            selected = transport == McpTransportKind.Stdio,
                            onClick = { transport = McpTransportKind.Stdio },
                            label = { Text("Local stdio") },
                        )
                    }
                }
                if (transport == McpTransportKind.StreamableHttp) {
                    OutlinedTextField(
                        value = url,
                        onValueChange = { url = it },
                        label = { Text("MCP endpoint URL (https://…)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = bearer,
                        onValueChange = { bearer = it },
                        label = { Text("Bearer token / API key (optional)") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = headersText,
                        onValueChange = { headersText = it },
                        label = { Text("Custom headers (optional, Header: Value per line)") },
                        minLines = 2,
                        maxLines = 4,
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    OutlinedTextField(
                        value = command,
                        onValueChange = { command = it },
                        label = { Text("Command (e.g. npx, uvx, node)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = argsText,
                        onValueChange = { argsText = it },
                        label = { Text("Arguments (space-separated)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = envText,
                        onValueChange = { envText = it },
                        label = { Text("Environment variables (optional, KEY=VALUE per line)") },
                        minLines = 2,
                        maxLines = 4,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        },
        confirmButton = {
            Button(
                enabled = valid,
                onClick = {
                    val cfg = (initial ?: McpServerConfig(
                        id = "mcp-${nowMs()}",
                        name = name.trim(),
                    )).copy(
                        name = name.trim(),
                        transport = transport,
                        url = url.trim(),
                        bearerToken = bearer.trim(),
                        headers = parseKeyValueLines(headersText, ':'),
                        command = command.trim(),
                        args = argsText.trim().split(Regex("\\s+")).filter { it.isNotEmpty() },
                        env = parseKeyValueLines(envText, '='),
                    )
                    onSave(cfg)
                },
            ) { Text("Save") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}
