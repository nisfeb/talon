package io.nisfeb.talon.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import io.nisfeb.talon.ui.Button
import androidx.compose.material3.HorizontalDivider
import io.nisfeb.talon.ui.OutlinedButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.nisfeb.talon.orrery.OrreryAction
import io.nisfeb.talon.orrery.dependsOn
import io.nisfeb.talon.orrery.high
import io.nisfeb.talon.orrery.shipCarriesOut
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import io.nisfeb.talon.ui.theme.InkedSurface
import io.nisfeb.talon.ui.theme.accentInk
import io.nisfeb.talon.ui.theme.lateEdge
import io.nisfeb.talon.ui.theme.waitingEdge
import io.nisfeb.talon.orrery.actionCaption
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import kotlinx.coroutines.launch
import kotlin.time.Instant
import io.nisfeb.talon.orrery.OrreryText
import kotlinx.datetime.TimeZone

/**
 * What orrery has proposed, waiting for a yes or a no.
 *
 * The analyst reads what it is allowed to read and proposes; nothing
 * it proposes happens until somebody says so. This is where that is
 * said. A proposal is a question, and the ones already approved are
 * here too, because an approved action is still something to carry
 * out or to drop.
 */
@Composable
fun OrreryActionsScreen(
    actions: List<OrreryAction>,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    /** Read what is waiting now, rather than whatever the last pass saw. */
    onShown: suspend () -> Unit = {},
    /** What the ship's generator last did, as one line; null when the ship has no generator. */
    generator: String? = null,
    /** Answer one on the spot: approved or dismissed, with the owner's reason when they give one. */
    onDecide: (OrreryAction, String, String) -> Unit = { _, _, _ -> },
    /**
     * What the pipe last could not do, shown here. A refused answer put
     * the row back and said why under Orrery in Settings, which is not
     * where the person who tapped Approve is looking.
     */
    problem: String? = null,
    /** The owner's clock, from the 12 or 24 hour setting. */
    twentyFourHour: Boolean = false,
    /** What the ship tried lately and could not do, with its reason. */
    failed: List<OrreryAction> = emptyList(),
    /** What came of the owner's last Tell Orrery ([io.nisfeb.talon.orrery.OrreryRepo.told]). */
    told: String? = null,
    /** The page is left: [told] has been seen. */
    onLeave: () -> Unit = {},
    /** Off under the Orrery section's tabs, which carry back and refresh, and read on entering and see [told] on leaving. */
    header: Boolean = true,
    /** Orrery keeps priorities and nags about late ones (110 and later): the Late section, the badge and their buttons. */
    marks: Boolean = false,
    /** Hold a late one's nags an hour. */
    onSnooze: (OrreryAction) -> Unit = {},
    /** Mark one high, or not. */
    onPriority: (OrreryAction, Boolean) -> Unit = { _, _ -> },
    onOpen: (OrreryAction) -> Unit,
) {
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var refreshing by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    fun refresh() {
        if (refreshing) return
        refreshing = true
        scope.launch { runCatching { onShown() }; refreshing = false }
    }
    // Under the section's tabs the section reads and is left, once: this
    // body comes and goes with every tab switch.
    if (header) {
        androidx.compose.runtime.LaunchedEffect(Unit) { refresh() }
        androidx.compose.runtime.DisposableEffect(Unit) { onDispose { onLeave() } }
    }
    Column(modifier.fillMaxSize().then(if (header) Modifier.windowInsetsPadding(WindowInsets.safeDrawing) else Modifier)) {
        if (header) Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            io.nisfeb.talon.ui.NavIcon(onBack = onBack)
            Text(
                "Actions",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                modifier = Modifier.padding(start = 4.dp).weight(1f),
            )
            if (refreshing) {
                androidx.compose.material3.CircularProgressIndicator(
                    strokeWidth = 2.dp,
                    modifier = Modifier.padding(12.dp).size(20.dp),
                )
            } else {
                io.nisfeb.talon.ui.IconButton(tip = "Refresh", onClick = ::refresh) {
                    androidx.compose.material3.Icon(
                        androidx.compose.material.icons.Icons.Filled.Refresh,
                        contentDescription = "Refresh",
                    )
                }
            }
        }
        generator?.let {
            Text(
                it,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
        told?.let {
            Text(
                it,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            )
        }
        problem?.let { io.nisfeb.talon.ui.ErrorCard(io.nisfeb.talon.util.Problem(it), Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) }
        HorizontalDivider()
        if (problem == null || actions.isNotEmpty() || failed.isNotEmpty()) Body(actions, failed, onOpen, onDecide, twentyFourHour, marks, onSnooze, onPriority)
    }
}

@Composable
private fun Body(
    actions: List<OrreryAction>,
    failed: List<OrreryAction>,
    onOpen: (OrreryAction) -> Unit,
    onDecide: (OrreryAction, String, String) -> Unit,
    twentyFourHour: Boolean,
    marks: Boolean,
    onSnooze: (OrreryAction) -> Unit,
    onPriority: (OrreryAction, Boolean) -> Unit,
) {
    // A minute's clock, so one comes onto Late as its due passes with the page open.
    val now by androidx.compose.runtime.produceState(io.nisfeb.talon.util.nowMs()) {
        while (true) { kotlinx.coroutines.delay(60_000); value = io.nisfeb.talon.util.nowMs() }
    }
    // Each in one place: a late one leads, in red, until it is done or snoozed.
    val late = if (marks) io.nisfeb.talon.orrery.lateActions(actions, now) else emptyList()
    val waiting = actions.filter { it.status == "proposed" && it !in late }
    val chained = actions.filter { it.status == "waiting" && it !in late }
    val settled = actions.filter { it.status != "proposed" && it.status != "waiting" && it !in late }
    val titleById = androidx.compose.runtime.remember(actions) {
        actions.associate { it.id to it.title.takeIf { t -> t.isNotBlank() } }
    }
    if (actions.isEmpty() && failed.isEmpty()) {
        Column(
            Modifier.fillMaxSize().padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("Nothing to answer", style = MaterialTheme.typography.bodyLarge)
            Text(
                "Orrery proposes a thing to do when it reads one. Nothing it proposes happens until you say so.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        return
    }
    LazyColumn(Modifier.fillMaxSize()) {
        // High and past its due: the ship nags about each every 15 minutes,
        // so the ways to stop it are on the row. Words as orrery's Late card.
        if (late.isNotEmpty()) {
            item(key = "late-head") { Heading("Late · ${late.size}", accent = true, color = MaterialTheme.colorScheme.error) }
            items(late, key = { "l-" + it.id }) { a ->
                ActionCard(MaterialTheme.lateEdge, "late", "l-" + a.id) {
                    Column(Modifier.clickable { onOpen(a) }.padding(12.dp)) {
                        CardText(a, actionCaption(a, now, TimeZone.currentSystemDefault(), twentyFourHour))
                        @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
                        androidx.compose.foundation.layout.FlowRow(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            // One the ship carries out is approved in its window:
                            // Done here would send it.
                            if (!a.shipCarriesOut) Button(onClick = { onDecide(a, "done", "") }) { Text("Done") }
                            OutlinedButton(onClick = { onSnooze(a) }) { Text("Snooze 1 h") }
                            Box {
                                var more by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
                                io.nisfeb.talon.ui.IconButton(tip = "More", onClick = { more = true }) {
                                    androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Filled.MoreVert, contentDescription = "More")
                                }
                                androidx.compose.material3.DropdownMenu(expanded = more, onDismissRequest = { more = false }) {
                                    androidx.compose.material3.DropdownMenuItem(text = { Text("Not high") }, onClick = { more = false; onPriority(a, false) })
                                }
                            }
                        }
                    }
                }
            }
        }
        // What needs you, first and unmistakable: its own heading, a card
        // in the accent colour, and the answer right there on the row.
        item(key = "waiting-head") {
            Heading(
                if (waiting.isEmpty()) "Nothing waiting for you" else "Waiting for you · ${waiting.size}",
                accent = waiting.isNotEmpty(),
            )
        }
        items(waiting, key = { "w-" + it.id }) { a ->
            ActionCard(MaterialTheme.waitingEdge, "waiting", "w-" + a.id) {
                Column(Modifier.clickable { onOpen(a) }.padding(12.dp)) {
                    if (marks && a.high) HighBadge()
                    CardText(a, actionCaption(a, now, TimeZone.currentSystemDefault(), twentyFourHour))
                    Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { onDecide(a, "approved", "") }) { Text("Approve") }
                        // Reject asks why, in a tap: a reason teaches the
                        // generator, and none is ever made up. The same word
                        // as the action's own window.
                        var asking by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
                        androidx.compose.foundation.layout.Box {
                            OutlinedButton(onClick = { asking = true }) { Text("Reject") }
                            androidx.compose.material3.DropdownMenu(expanded = asking, onDismissRequest = { asking = false }) {
                                androidx.compose.material3.DropdownMenuItem(text = { Text("No reason") }, onClick = { asking = false; onDecide(a, "dismissed", "") })
                                io.nisfeb.talon.ui.DISMISS_REASONS.forEach { r ->
                                    androidx.compose.material3.DropdownMenuItem(text = { Text(r) }, onClick = { asking = false; onDecide(a, "dismissed", r) })
                                }
                                androidx.compose.material3.DropdownMenuItem(text = { Text("Say why…") }, onClick = { asking = false; onOpen(a) })
                            }
                        }
                    }
                }
            }
        }
        // Chained behind a prerequisite step (orrery 157): muted badge, no approve/claim while waiting.
        if (chained.isNotEmpty()) {
            item(key = "chained-head") { Heading("Waiting on another step · ${chained.size}", accent = false) }
            items(chained, key = { "c-" + it.id }) { a ->
                Column(
                    Modifier.fillMaxWidth().clickable { onOpen(a) }
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    io.nisfeb.talon.ui.WaitingBadge(a.dependsOn, a.dependsOn?.let(titleById::get))
                    Text(
                        a.title.ifBlank { a.kind },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        actionCaption(a, if (marks) now else 0L, TimeZone.currentSystemDefault(), twentyFourHour),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                    )
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
            }
        }
        // Already answered: kept, quieter, below a line of its own.
        if (settled.isNotEmpty()) {
            item(key = "settled-head") { Heading("Approved, still to be done", accent = false) }
            items(settled, key = { "s-" + it.id }) { a ->
                Column(
                    Modifier.fillMaxWidth().clickable { onOpen(a) }
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    if (marks && a.high) HighBadge()
                    Text(
                        a.title.ifBlank { a.kind },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        actionCaption(a, if (marks) now else 0L, TimeZone.currentSystemDefault(), twentyFourHour),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                    )
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
            }
        }
        // Approved, and the ship could not carry it out: said nowhere
        // else, so here with the ship's reason, for a week.
        if (failed.isNotEmpty()) {
            item(key = "failed-head") { Heading("Did not go through", accent = false) }
            items(failed, key = { "f-" + it.id }) { a ->
                Column(
                    Modifier.fillMaxWidth().clickable { onOpen(a) }
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    Text(a.title.ifBlank { a.kind }, style = MaterialTheme.typography.bodyMedium)
                    Text(
                        a.note.ifBlank { "Your node gave no reason." },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                    Text(
                        actionCaption(a, if (marks) now else 0L, TimeZone.currentSystemDefault(), twentyFourHour),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                    )
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
            }
        }
    }
}

@Composable
private fun Heading(text: String, accent: Boolean, color: androidx.compose.ui.graphics.Color? = null) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
        color = color ?: if (accent) MaterialTheme.accentInk else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 4.dp),
    )
}

/** Marked high: orrery nags about it once it is late. */
@Composable
private fun HighBadge() {
    Text(
        "high",
        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
        color = MaterialTheme.colorScheme.error,
    )
}

/**
 * One proposal as a card: the same neutral for late and waiting, with a
 * thin [edge] on its left. The words "Late" and "Waiting for you" are in
 * the heading above it, so colour is never the only signal.
 */
@Composable
private fun ActionCard(edge: Color, name: String, key: String, content: @Composable () -> Unit) {
    InkedSurface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).testTag("card-$name"),
    ) {
        Row(Modifier.height(IntrinsicSize.Min)) {
            Box(Modifier.width(3.dp).fillMaxHeight().background(edge).testTag("edge-$name"))
            Box(Modifier.weight(1f)) { content() }
        }
    }
}

@Composable
private fun CardText(a: OrreryAction, caption: String) {
    Text(
        a.title.ifBlank { a.kind },
        style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
        color = MaterialTheme.colorScheme.onSurface,
    )
    if (caption.isNotBlank()) Text(
        caption,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
