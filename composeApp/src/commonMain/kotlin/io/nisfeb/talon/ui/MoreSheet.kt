package io.nisfeb.talon.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Place
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import kotlinx.coroutines.delay
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.nisfeb.talon.ui.icons.TalonIcons

/** The signed-in ship, as the menu shows it. */
data class NavProfile(val ship: String, val name: String?, val avatar: String?, val colorHex: String?) {
    /** The nickname, or the ship where there is none. */
    val shown: String get() = name?.takeIf { it.isNotBlank() } ?: ship
}

private class SheetTile(val icon: ImageVector, val label: String, val badge: NavBadge?, val go: () -> Unit)

private const val COLUMNS = 3

/**
 * What the bottom bar has no room for ([moreItems]): the profile, the other
 * sections as tiles, and what is not a section. Choosing anything closes it.
 * A null action is one this host cannot do, and is left out.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MoreSheet(
    items: List<RailItem>,
    badges: MenuBadges,
    profile: NavProfile,
    onItem: (RailItem) -> Unit,
    onContacts: () -> Unit,
    onLocations: (() -> Unit)?,
    onEditMenu: () -> Unit,
    onInviteFriend: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    fun go(to: () -> Unit): () -> Unit = { onDismiss(); to() }
    // Opened whole: half of it would hide Settings.
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(start = 12.dp, end = 12.dp, top = if (isTouchPrimary) 0.dp else 12.dp, bottom = 12.dp),
        ) {
            ProfileRow(profile, go { onItem(RailItem.Profile) })
            Spacer(Modifier.size(8.dp))
            val tiles = items.map { SheetTile(railIcon(it), railLabel(it), badges.badge(it), go { onItem(it) }) } +
                listOfNotNull(onLocations?.let { SheetTile(Icons.Filled.Place, "Locations", null, go(it)) })
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (row in tiles.chunked(COLUMNS)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        row.forEach { Tile(it, Modifier.weight(1f)) }
                        repeat(COLUMNS - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
            Spacer(Modifier.size(8.dp))
            SheetRow(TalonIcons.People, "Contacts", go(onContacts))
            onInviteFriend?.let { SheetRow(TalonIcons.PersonAdd, "Invite a friend", go(it)) }
            SheetRow(Icons.Filled.Edit, "Edit menu", go(onEditMenu))
            SheetRow(railIcon(RailItem.Settings), railLabel(RailItem.Settings), go { onItem(RailItem.Settings) })
        }
    }
}

@Composable
private fun ProfileRow(profile: NavProfile, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable(role = Role.Button, onClick = onClick).padding(8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Avatar(profile.shown, profile.avatar, 36.dp, colorHex = profile.colorHex)
        Column(Modifier.weight(1f)) {
            Text(profile.shown, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                if (profile.shown == profile.ship) "View profile" else "${profile.ship} · View profile",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun Tile(tile: SheetTile, modifier: Modifier) {
    Box(
        modifier.clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .clickable(role = Role.Button, onClick = tile.go)
            .semantics { tile.badge.said(tile.label)?.let { contentDescription = it } },
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(tile.icon, contentDescription = null, modifier = Modifier.size(22.dp))
            CompositionLocalProvider(LocalTextStyle provides MaterialTheme.typography.labelLarge) { FitText(tile.label) }
        }
        tile.badge?.let { NavBadgeMark(it, Modifier.align(Alignment.TopEnd).padding(6.dp)) }
    }
}

@Composable
private fun SheetRow(icon: ImageVector, label: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 48.dp).padding(horizontal = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(22.dp))
        Text(label)
    }
}

/**
 * A phone's menu: the bar, and the sheet behind its More. Both shells
 * draw this one. [onItem] opens a section, having asked about unsaved work.
 */
@Composable
fun PhoneMenu(
    current: RailItem?,
    barItems: List<RailItem>,
    moreItems: List<RailItem>,
    badges: MenuBadges,
    profile: NavProfile,
    onItem: (RailItem) -> Unit,
    onContacts: () -> Unit,
    onLocations: (() -> Unit)?,
    onEditMenu: () -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val invite = rememberInviteFriend(profile.ship, profile.name)
    // What the invite has to say, where no share sheet took it.
    var note by remember { mutableStateOf<String?>(null) }
    if (open) MoreSheet(
        items = moreItems,
        badges = badges,
        profile = profile,
        onItem = onItem,
        onContacts = onContacts,
        onLocations = onLocations,
        onEditMenu = onEditMenu,
        onInviteFriend = { note = invite() },
        onDismiss = { open = false },
    )
    Column {
        note?.let {
            LaunchedEffect(it) { delay(5_000); note = null }
            Text(it, Modifier.padding(horizontal = 16.dp, vertical = 6.dp), style = MaterialTheme.typography.bodySmall)
        }
        BottomBar(barItems, current, badges, more = badges.combined(moreItems), onItem = onItem, onMore = { open = true })
    }
}
