package io.nisfeb.talon.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.nisfeb.talon.ui.theme.accentInk

private val BAR_HEIGHT = 64.dp

/**
 * The phone's way around: the first sections ([barItems]) and More for the
 * rest, under the thumb and always on screen. [current] marks its tab, or
 * More where the section is one of More's; null marks none.
 */
@Composable
fun BottomBar(
    items: List<RailItem>,
    current: RailItem?,
    badges: MenuBadges,
    more: NavBadge?,
    onItem: (RailItem) -> Unit,
    onMore: () -> Unit,
) {
    Surface(color = MaterialTheme.colorScheme.background) {
        Box {
            Row(Modifier.fillMaxWidth().height(BAR_HEIGHT).selectableGroup()) {
                val tab = Modifier.weight(1f)
                for (item in items) {
                    Tab(railIcon(item), railLabel(item), item == current, badges.badge(item), tab) { onItem(item) }
                }
                Tab(Icons.Filled.MoreVert, "More", current != null && current !in items, more, tab, onMore)
            }
            HorizontalDivider()
        }
    }
}

@Composable
private fun Tab(icon: ImageVector, label: String, selected: Boolean, badge: NavBadge?, modifier: Modifier, onClick: () -> Unit) {
    val ink = if (selected) MaterialTheme.accentInk else MaterialTheme.colorScheme.onSurfaceVariant
    Column(
        modifier.fillMaxHeight()
            .selectable(selected, role = Role.Tab, onClick = onClick)
            .semantics { badge.said(label)?.let { contentDescription = it } }
            .padding(horizontal = 2.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box {
            Icon(icon, contentDescription = null, tint = ink, modifier = Modifier.size(22.dp))
            // Over the icon's corner, and out of its size: the icon stays centred.
            badge?.let { NavBadgeMark(it, Modifier.align(Alignment.TopStart).offset(x = 13.dp, y = (-6).dp)) }
        }
        val style = LocalTextStyle.current.copy(
            color = ink, fontSize = 12.sp, lineHeight = 16.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
        )
        CompositionLocalProvider(LocalTextStyle provides style) { FitText(label, minSize = 7.sp) }
    }
}
