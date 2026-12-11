package io.nisfeb.talon.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.layout.ContentScale
import coil3.compose.AsyncImage
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.nisfeb.talon.ai.AgentImage
import io.nisfeb.talon.ai.ConnectedMcpServer
import io.nisfeb.talon.ai.McpPromptDef
import io.nisfeb.talon.ai.McpResourceDef
import io.nisfeb.talon.ai.ModelInfo
import io.nisfeb.talon.ai.TurnUsage
import io.nisfeb.talon.ui.Button
import io.nisfeb.talon.ui.DestructiveTextButton
import io.nisfeb.talon.ui.IconButton
import io.nisfeb.talon.ui.TextButton
import io.nisfeb.talon.ui.icons.TalonIcons
import kotlin.math.round

/**
 * One structured entry inside an Assistant turn's expandable tool timeline.
 * Covers both live [AgentLoop] tool executions and persisted `log` lines
 * restored when reopening a past conversation.
 */
internal data class ToolStep(
    val id: String = "",
    val name: String,
    val write: Boolean = false,
    val argsPreview: String = "",
    val resultPreview: String = "",
    val durationMs: Long? = null,
    val declined: Boolean = false,
    val inProgress: Boolean = false,
    val note: String? = null,
    val serverName: String? = null,
    val images: List<AgentImage> = emptyList(),
)

/** Format compact token + cost badge for the Assistant header. */
internal fun formatUsageBadge(usage: TurnUsage): String {
    fun k(n: Long): String = when {
        n >= 1_000_000 -> "${round(n / 100_000.0) / 10.0}M"
        n >= 1_000 -> "${round(n / 100.0) / 10.0}k"
        else -> n.toString()
    }
    fun usd(d: Double): String {
        val scaled = round(d * 10_000.0).toLong().coerceAtLeast(0L)
        val whole = scaled / 10_000L
        val frac = (scaled % 10_000L).toString().padStart(4, '0').trimEnd('0')
        return if (frac.isEmpty()) "$$whole" else "$$whole.$frac"
    }
    val tok = "${k(usage.totalTokens)} tok"
    val cost = usage.costUsd?.let { d -> " · ${usd(d)}" }.orEmpty()
    return tok + cost
}

private val PERSISTED_MS_RE = Regex("""^(\d+)ms\b""")

/** Parse a persisted `AssistantHistoryEntity.log` into compact [ToolStep]s for replay. */
internal fun parsePersistedToolLog(log: String): List<ToolStep> {
    if (log.isBlank()) return emptyList()
    return log.lineSequence()
        .map { it.trim() }
        .filter {
            it.isNotEmpty() &&
                !it.startsWith("answer ") &&
                !it.startsWith("answered with no agent loop") &&
                !it.startsWith("usage:") &&
                !it.startsWith("thinking:")
        }
        .map { line ->
            when {
                line.startsWith("✓ ") -> {
                    val rest = line.removePrefix("✓ ")
                    val name = rest.substringBefore(' ')
                    val detail = rest.substringAfter(' ', "")
                    val ms = PERSISTED_MS_RE.find(detail)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
                    ToolStep(name = name, resultPreview = detail, durationMs = ms)
                }
                line.startsWith("✗ declined ") -> {
                    ToolStep(name = line.removePrefix("✗ declined ").trim(), declined = true)
                }
                line.startsWith("→ ") -> {
                    val rest = line.removePrefix("→ ")
                    ToolStep(name = rest.substringBefore(' '), write = "(write)" in rest, note = rest)
                }
                else -> ToolStep(name = "log", note = line)
            }
        }
        // Collapse paired → start + ✓ finish lines so persisted history shows one clean row per call.
        .fold(mutableListOf()) { acc, step ->
            val prev = acc.lastOrNull()
            if (prev != null && prev.note?.startsWith(step.name) == true && step.note == null && prev.resultPreview.isEmpty()) {
                acc[acc.lastIndex] = step.copy(write = prev.write)
            } else {
                acc += step
            }
            acc
        }
}

/** Collapsible reasoning / thinking drawer shown above or during an Assistant reply. */
@Composable
internal fun ThinkingDrawer(
    text: String,
    streaming: Boolean,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(streaming) }
    var userToggled by remember { mutableStateOf(false) }
    LaunchedEffect(streaming) {
        if (!userToggled) expanded = streaming
    }
    val shown = expanded
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
    ) {
        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        userToggled = true
                        expanded = !expanded
                    },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    TalonIcons.AutoAwesome,
                    contentDescription = null,
                    modifier = Modifier.size(14.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    when {
                        streaming -> "Thinking…"
                        !shown && text.isNotBlank() -> text.lineSequence().first().take(90)
                        else -> "Thought process"
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    if (shown) TalonIcons.ExpandLess else TalonIcons.ExpandMore,
                    contentDescription = if (shown) "Collapse thinking" else "Expand thinking",
                    modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (shown && text.isNotBlank()) {
                Text(
                    text,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .padding(top = 6.dp)
                        .heightIn(max = 180.dp)
                        .verticalScroll(rememberScrollState()),
                )
            }
        }
    }
}

/**
 * Transparent, expandable timeline of tool calls & notes for one Assistant turn.
 * Shows live progress while running and collapses neatly once complete, while
 * keeping any "allowed with Allow all" notes visible so confirmations stay clear.
 */
@Composable
internal fun ToolTimelineCard(
    steps: List<ToolStep>,
    active: Boolean,
    modifier: Modifier = Modifier,
) {
    val keepOpen = remember(steps) {
        steps.any { it.images.isNotEmpty() || it.declined || it.note?.contains("allowed with Allow all") == true }
    }
    var expanded by remember(active, keepOpen) { mutableStateOf(active || keepOpen) }
    val runningStep = steps.lastOrNull { it.inProgress }
    val totalMs = steps.mapNotNull { it.durationMs }.sum()
    val header = when {
        runningStep != null -> "Running ${runningStep.name}…"
        steps.size == 1 -> buildString {
            val s = steps.single()
            append(if (s.note != null && s.name == "log") s.note.take(60) else "Used ${s.name}")
            s.durationMs?.let { append(" · ${it}ms") }
        }
        else -> buildString {
            append("${steps.size} steps")
            if (totalMs > 0) append(" · ${totalMs}ms")
        }
    }
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
    ) {
        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    TalonIcons.Tune,
                    contentDescription = null,
                    modifier = Modifier.size(14.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    header,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    if (expanded) TalonIcons.ExpandLess else TalonIcons.ExpandMore,
                    contentDescription = if (expanded) "Collapse tools" else "Expand tools",
                    modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (expanded) {
                Column(
                    modifier = Modifier
                        .padding(top = 6.dp)
                        .heightIn(max = 220.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    steps.forEach { step ->
                        ToolStepRow(step)
                    }
                }
            }
        }
    }
}

@Composable
private fun ToolStepRow(step: ToolStep) {
    var showDetail by remember { mutableStateOf(false) }
    val hasDetail = step.argsPreview.isNotBlank() || step.resultPreview.isNotBlank()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (hasDetail) Modifier.clickable { showDetail = !showDetail } else Modifier)
            .padding(vertical = 1.dp),
    ) {
        val line = if (step.note != null) {
            step.note
        } else if (step.declined) {
            "✗ declined ${step.name}"
        } else {
            val glyph = if (step.inProgress) "→" else "✓"
            buildString {
                append("$glyph ${step.name}")
                if (step.write) append(" (write)")
                step.durationMs?.let { append(" · ${it}ms") }
            }
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                line,
                style = MaterialTheme.typography.bodySmall,
                color = if (step.declined) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                fontFamily = FontFamily.Monospace,
                modifier = Modifier.weight(1f, fill = false),
            )
            step.serverName?.takeIf { it.isNotBlank() }?.let { srv ->
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.75f),
                ) {
                    Text(
                        srv,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                    )
                }
            }
        }
        if (step.images.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .padding(top = 4.dp)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                step.images.forEach { img ->
                    AsyncImage(
                        model = img.bytes,
                        contentDescription = img.name,
                        contentScale = ContentScale.Fit,
                        filterQuality = FilterQuality.Medium,
                        modifier = Modifier
                            .heightIn(max = 160.dp)
                            .widthIn(max = 220.dp)
                            .clip(RoundedCornerShape(8.dp)),
                    )
                }
            }
        }
        if (showDetail && hasDetail) {
            if (step.argsPreview.isNotBlank()) {
                Text(
                    "args: ${step.argsPreview.take(240)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.padding(start = 12.dp),
                )
            }
            if (step.resultPreview.isNotBlank()) {
                Text(
                    "out: ${step.resultPreview.take(300)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.padding(start = 12.dp),
                )
            }
        }
    }
}

/**
 * Filters a persisted per-conversation [selectedModelId] against the active
 * backend's [availableModels]. Returns null when blank or not offered by the
 * active backend so an Armillary id (`anthropic/...`) is never sent to Reins
 * and a Reins id (`claude-code/...`) is never sent to Armillary.
 */
internal fun effectiveModelOverride(
    selectedModelId: String,
    availableModels: List<ModelInfo>,
): String? {
    val trimmed = selectedModelId.trim()
    if (trimmed.isEmpty()) return null
    return trimmed.takeIf { id -> availableModels.any { it.id == id } }
}

/** Per-conversation model switcher in the Assistant header (Armillary or Reins). */
@Composable
internal fun ModelSwitcherChip(
    models: List<ModelInfo>,
    selectedModelId: String,
    defaultModelLabel: String,
    onSelect: (String) -> Unit,
    defaultBackendLabel: String = "Armillary",
    modifier: Modifier = Modifier,
) {
    if (models.isEmpty()) return
    var menuOpen by remember { mutableStateOf(false) }
    val currentLabel = if (selectedModelId.isBlank()) {
        defaultModelLabel.substringAfterLast('/').ifBlank { "Default" }
    } else {
        models.firstOrNull { it.id == selectedModelId }?.name?.ifBlank { selectedModelId }
            ?: selectedModelId.substringAfterLast('/')
    }
    Box(modifier = modifier) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.secondaryContainer,
            modifier = Modifier.clickable { menuOpen = true },
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    currentLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Icon(
                    TalonIcons.ExpandMore,
                    contentDescription = "Choose model",
                    modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                )
            }
        }
        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
            DropdownMenuItem(
                text = {
                    Text(
                        "Default (${defaultModelLabel.substringAfterLast('/').ifBlank { defaultBackendLabel }})",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                },
                onClick = {
                    menuOpen = false
                    onSelect("")
                },
            )
            HorizontalDivider()
            models.forEach { m ->
                DropdownMenuItem(
                    text = {
                        Column {
                            Text(m.name.ifBlank { m.id }, style = MaterialTheme.typography.bodyMedium)
                            if (m.name.isNotBlank() && m.name != m.id) {
                                Text(
                                    m.id,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    },
                    onClick = {
                        menuOpen = false
                        onSelect(m.id)
                    },
                )
            }
        }
    }
}

/** Slash-command popup over MCP server prompts when the composer starts with `/`. */
@Composable
internal fun SlashPromptPicker(
    prompts: List<Pair<ConnectedMcpServer, McpPromptDef>>,
    query: String,
    onPick: (ConnectedMcpServer, McpPromptDef) -> Unit,
    onDismiss: () -> Unit,
) {
    val q = query.trim().lowercase()
    val filtered = remember(prompts, q) {
        if (q.isEmpty()) prompts.take(8)
        else prompts.filter { (_, p) ->
            p.name.lowercase().contains(q) || p.description.lowercase().contains(q)
        }.take(8)
    }
    if (filtered.isEmpty()) return
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        tonalElevation = 4.dp,
        shadowElevation = 2.dp,
    ) {
        Column(modifier = Modifier.padding(vertical = 4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    "MCP Prompts",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                IconButton(tip = "Close prompts", onClick = onDismiss, modifier = Modifier.size(20.dp)) {
                    Icon(Icons.Default.Close, contentDescription = "Close prompts", modifier = Modifier.size(14.dp))
                }
            }
            filtered.forEach { (srv, prompt) ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onPick(srv, prompt) }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "/${prompt.name}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary,
                        fontFamily = FontFamily.Monospace,
                    )
                    Text(
                        prompt.description.ifBlank { srv.config.name },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

/** Autocomplete popup for `@resource` MCP URIs (e.g. `beam://…` or external server resources). */
@Composable
internal fun ResourcePicker(
    resources: List<Pair<ConnectedMcpServer, McpResourceDef>>,
    query: String,
    onPick: (McpResourceDef) -> Unit,
) {
    val q = query.trim().lowercase()
    val filtered = remember(resources, q) {
        resources.filter { (srv, r) ->
            q.isEmpty() ||
                r.uri.lowercase().contains(q) ||
                r.name.lowercase().contains(q) ||
                r.description.lowercase().contains(q) ||
                srv.config.name.lowercase().contains(q)
        }.take(6)
    }
    if (filtered.isEmpty()) return
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        tonalElevation = 4.dp,
        shadowElevation = 2.dp,
    ) {
        Column(modifier = Modifier.padding(vertical = 4.dp)) {
            Text(
                "MCP Resources",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
            )
            filtered.forEach { (srv, res) ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onPick(res) }
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        res.uri,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        res.name.ifBlank { srv.config.name },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
internal fun RenameConversationDialog(
    initialTitle: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var title by remember { mutableStateOf(initialTitle) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Rename conversation") },
        text = {
            OutlinedTextField(
                value = title,
                onValueChange = { title = it },
                singleLine = true,
                label = { Text("Title") },
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(title.trim()) },
                enabled = title.trim().isNotEmpty(),
            ) { Text("Save") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

@Composable
internal fun DeleteConversationDialog(
    title: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Delete conversation?") },
        text = { Text("\"${title.take(80)}\" will be removed from this device.") },
        confirmButton = {
            DestructiveTextButton(onClick = onConfirm) { Text("Delete") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}
