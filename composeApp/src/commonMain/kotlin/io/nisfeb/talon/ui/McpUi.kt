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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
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
import io.nisfeb.talon.ai.McpOAuth
import io.nisfeb.talon.ai.McpOAuthRedirectSession
import io.nisfeb.talon.ai.McpPromptDef
import io.nisfeb.talon.ai.McpSecretStore
import io.nisfeb.talon.ai.McpSecretStores
import io.nisfeb.talon.ai.McpServerConfig
import io.nisfeb.talon.ai.McpSurface
import io.nisfeb.talon.ai.McpTransportKind
import io.nisfeb.talon.ai.McpTrustPolicy
import io.nisfeb.talon.ai.McpVisibility
import io.nisfeb.talon.ai.OAuthCallbackResult
import io.nisfeb.talon.ai.OAuthDiscoveryResult
import io.nisfeb.talon.ai.createMcpOAuthRedirectSession
import io.nisfeb.talon.ai.mcpToolVisibility
import io.nisfeb.talon.ai.openOAuthBrowser
import io.nisfeb.talon.util.nowMs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select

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
    secretStore: McpSecretStore = McpSecretStores.default,
) {
    val stored by uiSettings.mcpServers.collectAsState()
    val servers = remember(stored) { McpServerConfig.withShipDefault(stored) }
    val scope = rememberCoroutineScope()
    var editing by remember { mutableStateOf<McpServerConfig?>(null) }
    var adding by remember { mutableStateOf(false) }
    var oauthServer by remember { mutableStateOf<McpServerConfig?>(null) }
    var secretVersion by remember { mutableStateOf(0) }
    var pendingApprove by remember { mutableStateOf<Pair<McpServerConfig, McpSurface>?>(null) }
    var testStatus by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    val ownedClient = remember(bareHttp) { if (bareHttp == null) io.nisfeb.talon.util.createAppHttpClient() else null }
    DisposableEffect(ownedClient) {
        onDispose { ownedClient?.close() }
    }
    val testClient = bareHttp ?: ownedClient!!

    fun saveServer(updated: McpServerConfig) {
        val clean = updated.strippedForSync()
        val next = if (servers.any { it.id == clean.id }) {
            servers.map { if (it.id == clean.id) clean else it }
        } else {
            servers + clean
        }
        uiSettings.setMcpServers(next)
        secretVersion++
    }

    fun removeServer(id: String) {
        if (id == McpServerConfig.SHIP_SERVER_ID) return
        secretStore.remove(id)
        secretVersion++
        uiSettings.setMcpServers(servers.filterNot { it.id == id })
        scope.launch { McpHub.evict(id) }
    }

    fun signOutOAuth(serverId: String) {
        val current = secretStore.get(serverId)
        val cleared = current.clearedOAuth()
        if (cleared.hasAnySecret) secretStore.put(serverId, cleared) else secretStore.remove(serverId)
        secretVersion++
        testStatus = testStatus + (serverId to "Signed out of OAuth")
        scope.launch { McpHub.evict(serverId) }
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
                            if (srv.transport == McpTransportKind.StreamableHttp) {
                                val secrets = remember(srv.id, secretVersion) { secretStore.get(srv.id) }
                                val authNote = when {
                                    secrets.hasOAuth && secrets.isOAuthExpired(nowMs()) && secrets.oauthRefreshToken.isBlank() ->
                                        "OAuth session expired"
                                    secrets.hasOAuth -> "Signed in with OAuth"
                                    secrets.bearerToken.isNotBlank() -> "Bearer token configured"
                                    else -> null
                                }
                                if (authNote != null) {
                                    Text(
                                        authNote,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = when {
                                            authNote.startsWith("OAuth session expired") -> MaterialTheme.colorScheme.error
                                            secrets.hasOAuth -> MaterialTheme.colorScheme.primary
                                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                    )
                                }
                            }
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
                        if (srv.transport == McpTransportKind.StreamableHttp) {
                            val secrets = remember(srv.id, secretVersion) { secretStore.get(srv.id) }
                            if (secrets.hasOAuth) {
                                TextButton(onClick = { signOutOAuth(srv.id) }) { Text("Sign out") }
                            } else {
                                TextButton(onClick = { oauthServer = srv }) { Text("Sign in with OAuth") }
                            }
                        }
                        if (srv.supportedHere) {
                            TextButton(
                                onClick = {
                                    testStatus = testStatus + (srv.id to "Testing…")
                                    scope.launch {
                                        val res = McpHub.testServer(
                                            config = srv,
                                            shipHttp = shipHttp,
                                            shipBaseUrl = shipBaseUrl,
                                            bareHttp = testClient,
                                            secretStore = secretStore,
                                        )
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
            secretStore = secretStore,
            onSave = { cfg ->
                saveServer(cfg)
                adding = false
                editing = null
            },
            onStartOAuth = { cfg ->
                saveServer(cfg)
                adding = false
                editing = null
                oauthServer = cfg
            },
            onSignOutOAuth = { id -> signOutOAuth(id) },
            onDismiss = {
                adding = false
                editing = null
            },
        )
    }

    oauthServer?.let { srv ->
        McpOAuthFlowDialog(
            server = srv,
            http = testClient,
            secretStore = secretStore,
            onSignedIn = { msg ->
                secretVersion++
                testStatus = testStatus + (srv.id to msg)
                oauthServer = null
            },
            onDismiss = { oauthServer = null },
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
    secretStore: McpSecretStore,
    onSave: (McpServerConfig) -> Unit,
    onStartOAuth: (McpServerConfig) -> Unit,
    onSignOutOAuth: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val existingSecrets = remember(initial?.id) {
        initial?.let { secretStore.get(it.id) } ?: io.nisfeb.talon.ai.McpServerSecrets.Empty
    }
    var name by remember { mutableStateOf(initial?.name.orEmpty()) }
    var transport by remember {
        mutableStateOf(
            initial?.transport?.takeUnless { it == McpTransportKind.ShipEyre }
                ?: McpTransportKind.StreamableHttp,
        )
    }
    var url by remember { mutableStateOf(initial?.url.orEmpty()) }
    var bearer by remember {
        mutableStateOf(existingSecrets.bearerToken.ifBlank { initial?.bearerToken.orEmpty() })
    }
    var headersText by remember {
        val h = existingSecrets.headers.ifEmpty { initial?.headers.orEmpty() }
        mutableStateOf(formatKeyValueLines(h, ": "))
    }
    var oauthSignedIn by remember { mutableStateOf(existingSecrets.hasOAuth) }
    var command by remember { mutableStateOf(initial?.command.orEmpty()) }
    var argsText by remember { mutableStateOf(initial?.args?.joinToString(" ").orEmpty()) }
    var envText by remember { mutableStateOf(formatKeyValueLines(initial?.env.orEmpty(), "=")) }

    val valid = name.isNotBlank() && when (transport) {
        McpTransportKind.StreamableHttp -> url.trim().startsWith("https://") || url.trim().startsWith("http://")
        McpTransportKind.Stdio -> command.isNotBlank()
        McpTransportKind.ShipEyre -> true
    }

    fun buildAndPersistSecrets(): McpServerConfig {
        val cfg = (initial ?: McpServerConfig(
            id = "mcp-${nowMs()}",
            name = name.trim(),
        )).copy(
            name = name.trim(),
            transport = transport,
            url = url.trim(),
            bearerToken = "",
            headers = emptyMap(),
            command = command.trim(),
            args = argsText.trim().split(Regex("\\s+")).filter { it.isNotEmpty() },
        )
        val current = secretStore.get(cfg.id)
        val updatedSecrets = current.copy(bearerToken = bearer.trim())
        if (updatedSecrets.hasAnySecret) secretStore.put(cfg.id, updatedSecrets) else secretStore.remove(cfg.id)
        return cfg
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
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            if (oauthSignedIn) "Signed in with OAuth" else "OAuth 2.1 (PKCE)",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (oauthSignedIn) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (oauthSignedIn && initial != null) {
                            TextButton(
                                onClick = {
                                    onSignOutOAuth(initial.id)
                                    oauthSignedIn = false
                                },
                            ) { Text("Sign out") }
                        } else {
                            OutlinedButton(
                                enabled = valid,
                                onClick = { onStartOAuth(buildAndPersistSecrets()) },
                            ) { Text("Sign in with OAuth") }
                        }
                    }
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
                onClick = { onSave(buildAndPersistSecrets()) },
            ) { Text("Save") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

@Composable
private fun McpOAuthFlowDialog(
    server: McpServerConfig,
    http: HttpClient,
    secretStore: McpSecretStore,
    onSignedIn: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var status by remember { mutableStateOf("Discovering OAuth server metadata…") }
    var error by remember { mutableStateOf<String?>(null) }
    var authorizeUrl by remember { mutableStateOf<String?>(null) }
    var awaitingCallback by remember { mutableStateOf(false) }
    var needsClientId by remember { mutableStateOf(false) }
    var manualClientId by remember { mutableStateOf("") }
    var pastedCallbackUrl by remember { mutableStateOf("") }

    val session = remember(server.id) { createMcpOAuthRedirectSession() }
    val clientIdDeferred = remember(server.id) { CompletableDeferred<String>() }
    val manualCallbackDeferred = remember(server.id) { CompletableDeferred<OAuthCallbackResult>() }

    DisposableEffect(session) {
        onDispose {
            session.cancel()
            clientIdDeferred.cancel()
            manualCallbackDeferred.cancel()
        }
    }

    LaunchedEffect(server.id) {
        try {
            val discovery: OAuthDiscoveryResult = McpOAuth.discoverOAuthMetadata(http, server.url)
            val existing = secretStore.get(server.id)

            val (clientId, clientSecret) = when {
                discovery.authServer.registrationEndpoint != null -> {
                    status = "Registering dynamic OAuth client…"
                    val reg = McpOAuth.registerDynamicClient(
                        http = http,
                        registrationEndpoint = discovery.authServer.registrationEndpoint,
                        redirectUri = session.redirectUri,
                        clientName = "Groundwire",
                    )
                    reg.clientId to reg.clientSecret
                }
                existing.oauthClientId.isNotBlank() -> {
                    existing.oauthClientId to existing.oauthClientSecret.ifBlank { null }
                }
                else -> {
                    status = "This server does not advertise dynamic client registration. Enter an OAuth client ID to continue."
                    needsClientId = true
                    val entered = clientIdDeferred.await()
                    needsClientId = false
                    entered to null
                }
            }

            val pkce = McpOAuth.generatePkceChallenge()
            val state = McpOAuth.generateState()
            val scopes = discovery.resourceMetadata?.scopesSupported?.takeIf { it.isNotEmpty() }
                ?: discovery.authServer.scopesSupported.takeIf { it.isNotEmpty() }
            val scopeStr = scopes?.joinToString(" ")
            val resource = discovery.resourceMetadata?.resource ?: server.url

            val url = McpOAuth.buildAuthorizeUrl(
                authorizationEndpoint = discovery.authServer.authorizationEndpoint,
                clientId = clientId,
                redirectUri = session.redirectUri,
                pkce = pkce,
                state = state,
                scope = scopeStr,
                resource = resource,
            )
            authorizeUrl = url
            awaitingCallback = true
            val opened = openOAuthBrowser(url)
            status = if (opened) {
                if (session.supportsLoopback) {
                    "Complete sign-in in your browser. Groundwire is listening on ${session.redirectUri}."
                } else {
                    "Complete sign-in in your browser. You'll be redirected back automatically, or you can paste the callback URL below."
                }
            } else {
                "Open the authorization URL in a browser, then paste the redirected callback URL below."
            }

            val autoDeferred = async { session.awaitCallback() }
            val callback = select<OAuthCallbackResult> {
                autoDeferred.onAwait { it }
                manualCallbackDeferred.onAwait { it }
            }
            autoDeferred.cancel()
            awaitingCallback = false

            if (callback.error != null) {
                val detail = listOfNotNull(callback.error, callback.errorDescription).joinToString(": ")
                error = "Authorization declined: $detail"
                return@LaunchedEffect
            }
            if (callback.state != state) {
                error = "OAuth state mismatch — sign-in aborted for security."
                return@LaunchedEffect
            }
            val code = callback.code
            if (code.isNullOrBlank()) {
                error = "OAuth callback did not include an authorization code."
                return@LaunchedEffect
            }

            status = "Exchanging authorization code for tokens…"
            val tokens = McpOAuth.exchangeCodeForTokens(
                http = http,
                tokenEndpoint = discovery.authServer.tokenEndpoint,
                code = code,
                redirectUri = session.redirectUri,
                clientId = clientId,
                codeVerifier = pkce.codeVerifier,
                clientSecret = clientSecret,
                resource = resource,
            )

            val updated = McpOAuth.applyTokenResponse(
                existing = secretStore.get(server.id),
                response = tokens,
                clientId = clientId,
                clientSecret = clientSecret,
                tokenEndpoint = discovery.authServer.tokenEndpoint,
            )
            secretStore.put(server.id, updated)
            McpHub.evict(server.id)
            onSignedIn("Signed in with OAuth")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            awaitingCallback = false
            needsClientId = false
            error = e.message ?: e::class.simpleName ?: "OAuth sign-in failed"
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Sign in to ${server.name}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    error ?: status,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (error != null) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (needsClientId) {
                    OutlinedTextField(
                        value = manualClientId,
                        onValueChange = { manualClientId = it },
                        label = { Text("OAuth Client ID") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Button(
                        enabled = manualClientId.isNotBlank(),
                        onClick = { clientIdDeferred.complete(manualClientId.trim()) },
                    ) { Text("Continue") }
                }
                if (awaitingCallback) {
                    authorizeUrl?.let { url ->
                        OutlinedButton(
                            onClick = { openOAuthBrowser(url) },
                        ) { Text("Re-open browser") }
                    }
                    OutlinedTextField(
                        value = pastedCallbackUrl,
                        onValueChange = { pastedCallbackUrl = it },
                        label = { Text("Paste callback URL (fallback)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Button(
                        enabled = pastedCallbackUrl.isNotBlank(),
                        onClick = {
                            runCatching { McpOAuth.parseCallbackUrl(pastedCallbackUrl) }
                                .onSuccess { manualCallbackDeferred.complete(it) }
                                .onFailure { error = "Invalid callback URL: ${it.message}" }
                        },
                    ) { Text("Complete sign-in") }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(if (error != null) "Close" else "Cancel") }
        },
    )
}
