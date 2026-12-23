package io.nisfeb.talon.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import io.nisfeb.talon.ui.theme.accentInk

/** The sidebar with its labels. As icons alone it is [RAIL_WIDTH]. */
val SIDEBAR_WIDTH = 184.dp

/** A pointer's row, or a thumb's on a tablet. */
private val ROW_HEIGHT = if (isTouchPrimary) 48.dp else 36.dp

/**
 * The wide window's way around: the sections ([sidebarItems]), then
 * Settings and the profile at the foot, always there. Not [labelled], it is
 * icons, their names on hover and to a screen reader.
 *
 * [onToggle] is null where there is no room for labels, and [onSwitchShip]
 * where there is no ship to switch to.
 */
@Composable
fun Sidebar(
    items: List<RailItem>,
    current: RailItem?,
    badges: MenuBadges,
    profile: NavProfile,
    labelled: Boolean,
    onItem: (RailItem) -> Unit,
    onToggle: (() -> Unit)?,
    onHide: (RailItem) -> Unit,
    onEditMenu: () -> Unit,
    onSwitchShip: (() -> Unit)?,
) {
    Surface(Modifier.fillMaxHeight().width(if (labelled) SIDEBAR_WIDTH else RAIL_WIDTH), color = MaterialTheme.colorScheme.background) {
        Row {
            Column(Modifier.weight(1f).padding(horizontal = 8.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                // Scrolls: a short window clipped Settings off the end.
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    for (item in items) {
                        var menu by remember(item) { mutableStateOf(false) }
                        Box {
                            SidebarRow(
                                railIcon(item), railLabel(item), labelled, item == current, badges.badge(item),
                                Modifier.onSecondaryClick { menu = true },
                            ) { onItem(item) }
                            DropdownMenu(menu, onDismissRequest = { menu = false }) {
                                // Chats is where everything lands: it is never hidden.
                                if (item != RailItem.Chats) {
                                    DropdownMenuItem({ Text("Hide from menu") }, onClick = { menu = false; onHide(item) })
                                }
                                DropdownMenuItem({ Text("Edit menu") }, onClick = { menu = false; onEditMenu() })
                            }
                        }
                    }
                }
                SidebarRow(railIcon(RailItem.Settings), railLabel(RailItem.Settings), labelled, current == RailItem.Settings) { onItem(RailItem.Settings) }
                onToggle?.let {
                    val arrows = Icons.AutoMirrored.Filled
                    if (labelled) SidebarRow(arrows.KeyboardArrowLeft, "Collapse", true, onClick = it)
                    else SidebarRow(arrows.KeyboardArrowRight, "Expand", false, onClick = it)
                }
                HorizontalDivider(Modifier.padding(vertical = 4.dp))
                ProfileFoot(profile, labelled, current == RailItem.Profile, { onItem(RailItem.Profile) }, onSwitchShip)
            }
            VerticalDivider()
        }
    }
}

@Composable
private fun SidebarRow(
    icon: ImageVector,
    label: String,
    labelled: Boolean,
    selected: Boolean = false,
    badge: NavBadge? = null,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val ink = if (selected) MaterialTheme.accentInk else MaterialTheme.colorScheme.onSurfaceVariant
    val spoken = badge.said(label) ?: label.takeUnless { labelled }
    Tipped(label.takeUnless { labelled }) {
        Row(
            modifier.fillMaxWidth().selectedLook(selected).clickable(role = Role.Button, onClick = onClick)
                .semantics { spoken?.let { contentDescription = it } }
                .heightIn(min = ROW_HEIGHT).padding(horizontal = 10.dp),
            horizontalArrangement = if (labelled) Arrangement.spacedBy(12.dp) else Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box {
                Icon(icon, contentDescription = null, tint = ink, modifier = Modifier.size(20.dp))
                if (!labelled) badge?.let { NavBadgeMark(it, Modifier.align(Alignment.TopStart).offset(x = 11.dp, y = (-7).dp)) }
            }
            if (labelled) {
                Text(
                    label, Modifier.weight(1f), color = ink, style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                badge?.let { NavBadgeMark(it) }
            }
        }
    }
}

/** Who is signed in, and beside it the ship's own mark, which switches ships. */
@Composable
private fun ProfileFoot(profile: NavProfile, labelled: Boolean, selected: Boolean, onProfile: () -> Unit, onSwitchShip: (() -> Unit)?) {
    val name = railLabel(RailItem.Profile)
    val open = Modifier.selectedLook(selected).clickable(role = Role.Button, onClick = onProfile).heightIn(min = ROW_HEIGHT).padding(6.dp)
    val switch: @Composable () -> Unit = {
        onSwitchShip?.let {
            Tipped("Switch node") {
                Box(Modifier.size(ROW_HEIGHT).clip(RoundedCornerShape(8.dp)).clickable(role = Role.Button, onClick = it), Alignment.Center) {
                    ShipMark(profile.ship, 24.dp, contentDescription = "Switch node")
                }
            }
        }
    }
    if (labelled) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(open.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Avatar(profile.shown, profile.avatar, 28.dp, colorHex = profile.colorHex)
                Column {
                    Text(profile.shown, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (profile.shown != profile.ship) {
                        Text(
                            profile.ship, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            switch()
        }
    } else {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Tipped(name) {
                Box(open.semantics { contentDescription = name }) { Avatar(profile.shown, profile.avatar, 28.dp, colorHex = profile.colorHex) }
            }
            switch()
        }
    }
}

/** [content] with [tip] on hover, for an icon with no words beside it. */
@Composable
private fun Tipped(tip: String?, content: @Composable () -> Unit) = if (tip == null) content() else HoverTip(tip, content)
