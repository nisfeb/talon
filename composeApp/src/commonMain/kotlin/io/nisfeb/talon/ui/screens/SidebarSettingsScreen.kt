package io.nisfeb.talon.ui.screens

import io.nisfeb.talon.ui.reorderHandle
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Menu
import io.nisfeb.talon.ui.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import io.nisfeb.talon.ui.Switch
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
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.nisfeb.talon.ui.RailItem
import io.nisfeb.talon.ui.UiSettings
import io.nisfeb.talon.ui.isVisible
import io.nisfeb.talon.ui.BAR_ITEMS
import io.nisfeb.talon.ui.toggledTabs
import io.nisfeb.talon.urbit.TlonChatRepo
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

/** [bar] is what a phone's bottom bar holds now, and [more] what could be put there instead. */
@Composable
fun SidebarSettingsScreen(
    repo: TlonChatRepo,
    uiSettings: UiSettings,
    bar: List<RailItem>,
    more: List<RailItem>,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val railVisibility by uiSettings.railVisibility.collectAsState()
    val railItemOrder by uiSettings.railItemOrder.collectAsState()
    val haptics = LocalHapticFeedback.current
    // A failed visibility write never ticks the railVisibility flow, so
    // the Switch silently snaps back — surface why instead.
    var syncError by remember { mutableStateOf<String?>(null) }
    // Asked for a fifth tab. Gone once one of the four is taken off.
    var askedForMore by remember { mutableStateOf(false) }

    val listState = rememberLazyListState()
    val reorderState = rememberReorderableLazyListState(listState) { from, to ->
        // Long-press-drag fires this on every visited slot. Compute the
        // new order from the current saved order and persist; the
        // StateFlow tick re-renders the list at the new position.
        val list = railItemOrder.toMutableList()
        val fromKey = from.key as? String ?: return@rememberReorderableLazyListState
        val toKey = to.key as? String ?: return@rememberReorderableLazyListState
        val fromIdx = list.indexOfFirst { it.name == fromKey }
        val toIdx = list.indexOfFirst { it.name == toKey }
        if (fromIdx < 0 || toIdx < 0 || fromIdx == toIdx) return@rememberReorderableLazyListState
        list.add(toIdx, list.removeAt(fromIdx))
        uiSettings.setRailItemOrder(list)
    }

    Column(modifier = modifier.windowInsetsPadding(WindowInsets.safeDrawing)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            io.nisfeb.talon.ui.IconButton(tip = "Back", onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
            }
            Text(
                "Edit menu",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                modifier = Modifier.padding(start = 4.dp),
            )
        }
        Text(
            "Drag the handle to reorder, and switch off what you do not use. " +
                "On a phone, up to four marked Tab are along the bottom, and the rest are behind More.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )
        if (askedForMore && bar.size == BAR_ITEMS) {
            Text(
                "The bottom bar is full. Take a tab off it first.",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        syncError?.let {
            Text(
                it,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }
        HorizontalDivider()
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxWidth(),
        ) {
            items(railItemOrder, key = { it.name }) { item ->
                ReorderableItem(reorderState, key = item.name) { _ ->
                    SidebarItemRow(
                        item = item,
                        visible = railVisibility.isVisible(item),
                        // Moderation is behind More even when off: a tab is for what is on.
                        tab = if (!railVisibility.isVisible(item)) null else when (item) {
                            in bar -> true
                            in more -> false
                            else -> null
                        },
                        onTab = {
                            val tabs = toggledTabs(bar, item, uiSettings.barTabs.value)
                            askedForMore = tabs == null
                            tabs?.let(uiSettings::setBarTabs)
                        },
                        onToggle = { newVisible ->
                            val sync = repo.settingsSync
                            if (sync == null) {
                                syncError = "Couldn't save — settings sync unavailable."
                            } else {
                                // Run on repo.pushScope so leaving this screen right
                                // after flipping toggles doesn't cancel queued
                                // outbox/poke writes on SettingsSync's sending mutex.
                                val write = repo.pushScope.async {
                                    runCatching {
                                        sync.setRailItemVisibility(item, newVisible)
                                    }
                                }
                                scope.launch {
                                    syncError = if (write.await().isFailure) {
                                        "Couldn't save — check your connection."
                                    } else {
                                        null
                                    }
                                }
                            }
                        },
                        dragHandleModifier = reorderHandle(
                            onDragStarted = {
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            },
                        ),
                    )
                    HorizontalDivider()
                }
            }
        }
    }
}

@Composable
private fun SidebarItemRow(
    item: RailItem,
    visible: Boolean,
    /** Whether it is a bottom tab; null for one that cannot be. */
    tab: Boolean?,
    onTab: () -> Unit,
    onToggle: (Boolean) -> Unit,
    dragHandleModifier: Modifier,
) {
    val state = sidebarRowState(item)
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // Drag handle: a long press on touch, at once with a mouse.
        Icon(
            Icons.Filled.Menu,
            contentDescription = "Drag to reorder",
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = dragHandleModifier.size(24.dp),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(state.label, style = MaterialTheme.typography.bodyLarge)
            if (state.subtitle != null) {
                Text(
                    state.subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (tab != null) {
            FilterChip(
                selected = tab,
                onClick = onTab,
                label = { Text("Tab") },
                leadingIcon = if (tab) ({ Icon(Icons.Filled.Check, contentDescription = null, Modifier.size(16.dp)) }) else null,
                modifier = Modifier.semantics { contentDescription = "${state.label}: bottom tab" },
            )
        }
        if (state.fixedAlwaysOn) {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer,
                shape = MaterialTheme.shapes.small,
            ) {
                Text(
                    "On",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
        } else {
            Switch(checked = visible, onCheckedChange = { onToggle(it) })
        }
    }
}

private data class SidebarRowState(
    val label: String,
    val subtitle: String?,
    val fixedAlwaysOn: Boolean,
)

private fun sidebarRowState(item: RailItem): SidebarRowState = when (item) {
    RailItem.Chats -> SidebarRowState(
        label = "Chats",
        subtitle = "Always in the menu",
        fixedAlwaysOn = true,
    )
    RailItem.Home -> SidebarRowState("Home", null, false)
    RailItem.Mail -> SidebarRowState("Mail", null, false)
    RailItem.Calendar -> SidebarRowState("Calendar", null, false)
    RailItem.Tasks -> SidebarRowState("Tasks", "The calendar's task list", false)
    RailItem.Statuses -> SidebarRowState("Statuses", null, false)
    RailItem.Bookmarks -> SidebarRowState("Bookmarks", null, false)
    RailItem.Activity -> SidebarRowState("Activity", null, false)
    RailItem.Assistant -> SidebarRowState("Assistant", null, false)
    RailItem.Profile -> SidebarRowState("My profile", "Always in the menu", true)
    RailItem.Administration -> SidebarRowState("Moderation", null, false)
    RailItem.Invites -> SidebarRowState("Invites", null, false)
    RailItem.Actions -> SidebarRowState("Orrery", null, false)
    RailItem.Settings -> SidebarRowState("Settings", "Always in the menu", true)
}
