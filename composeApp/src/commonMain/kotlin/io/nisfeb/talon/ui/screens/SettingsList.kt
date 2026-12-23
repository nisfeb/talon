package io.nisfeb.talon.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import io.nisfeb.talon.ui.icons.TalonIcons

/**
 * What each Settings page holds right now, ready to read: the phone's list
 * shows one line of it under each page's name. Strings that name a state
 * ([themeMode], [density], [font], [quietHours], [callPolicy], [aiProvider])
 * are already in words; the rest are the facts to count or choose by.
 */
data class SettingsValues(
    val themeMode: String,
    val density: String,
    val font: String,
    val homeWidgets: Int,
    val bubbles: Boolean,
    /** "10 PM to 7 AM" while quiet hours are on, else null. */
    val quietHours: String?,
    val aiOn: Boolean,
    val orreryOn: Boolean,
    /** What the ship's call policy says, or null where calls are not set up. */
    val callPolicy: String?,
    val twentyFourHour: Boolean,
    val ship: String?,
    val experimentalOn: Int,
    val version: String,
    /** The assistant's provider while AI is on, if known. */
    val aiProvider: String? = null,
)

/** One line under a page's name on the list. Empty says nothing rather than guess. */
fun settingsValue(page: SettingsPage, v: SettingsValues): String = when (page) {
    SettingsPage.Appearance -> "${v.themeMode}, ${v.density}, ${v.font}"
    SettingsPage.Home -> when (v.homeWidgets) {
        0 -> "No widgets"
        1 -> "1 widget"
        else -> "${v.homeWidgets} widgets"
    }
    SettingsPage.Chats -> if (v.bubbles) "Bubbles" else "Rows"
    SettingsPage.Notifications -> v.quietHours?.let { "Quiet $it" } ?: "Always on"
    SettingsPage.Ai -> if (v.aiOn) v.aiProvider ?: "On" else "Off"
    SettingsPage.Orrery -> if (v.orreryOn) "Orrery on" else "Off"
    SettingsPage.Calls -> v.callPolicy.orEmpty()
    SettingsPage.General -> if (v.twentyFourHour) "24-hour time" else "12-hour time"
    SettingsPage.Node -> v.ship ?: "Not signed in"
    SettingsPage.Experimental -> if (v.experimentalOn <= 0) "Off" else "${v.experimentalOn} on"
    SettingsPage.About -> v.version
    SettingsPage.Shortcuts -> "Desktop shortcuts"
}

/** "10 PM to 7 AM": quiet hours as a person says them, across midnight too. */
fun quietHoursText(fromMin: Int, toMin: Int, twentyFourHour: Boolean): String =
    "${clockText(fromMin, twentyFourHour)} to ${clockText(toMin, twentyFourHour)}"

private fun clockText(min: Int, twentyFourHour: Boolean): String {
    val h = (min / 60) % 24
    val m = min % 60
    val mm = if (m == 0) "" else ":" + m.toString().padStart(2, '0')
    if (twentyFourHour) return h.toString().padStart(2, '0') + ":" + m.toString().padStart(2, '0')
    val h12 = if (h % 12 == 0) 12 else h % 12
    return "$h12$mm ${if (h < 12) "AM" else "PM"}"
}

private fun SettingsPage.icon(): ImageVector = when (this) {
    SettingsPage.Appearance -> TalonIcons.Image
    SettingsPage.General -> Icons.Filled.Settings
    SettingsPage.Home -> Icons.Filled.Home
    SettingsPage.Chats -> Icons.Filled.Email
    SettingsPage.Notifications -> Icons.Filled.Notifications
    SettingsPage.Ai -> TalonIcons.AutoAwesome
    SettingsPage.Orrery -> TalonIcons.Public
    SettingsPage.Calls -> Icons.Filled.Call
    SettingsPage.Shortcuts -> TalonIcons.Checklist
    SettingsPage.Node -> TalonIcons.CloudDone
    SettingsPage.Experimental -> Icons.Filled.Build
    SettingsPage.About -> Icons.Filled.Info
}

/** The list's cards: how it looks, the assistants, then this device. */
internal val SETTINGS_GROUPS: List<List<SettingsPage>> = listOf(
    listOf(SettingsPage.Appearance, SettingsPage.Home, SettingsPage.Chats, SettingsPage.Notifications),
    listOf(SettingsPage.Ai, SettingsPage.Orrery, SettingsPage.Calls),
    listOf(SettingsPage.General, SettingsPage.Shortcuts, SettingsPage.Node, SettingsPage.Experimental, SettingsPage.About),
)

/** A phone's Settings: grouped cards, a row per visible page with its current value. */
@Composable
fun SettingsList(
    pages: List<SettingsPage>,
    values: SettingsValues,
    onOpen: (SettingsPage) -> Unit,
    modifier: Modifier = Modifier,
    /** Held by the screen, so the list is where it was left when a page goes back to it. */
    scroll: androidx.compose.foundation.ScrollState = rememberScrollState(),
) {
    Column(
        modifier = modifier.verticalScroll(scroll).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(SettingsGap),
    ) {
        SETTINGS_GROUPS.forEach { group ->
            val rows = group.filter { it in pages }
            if (rows.isEmpty()) return@forEach
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surface,
                border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column {
                    rows.forEach { page ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onOpen(page) }
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            Icon(
                                page.icon(),
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(22.dp),
                            )
                            Column(Modifier.weight(1f)) {
                                Text(page.label, style = MaterialTheme.typography.bodyLarge)
                                val value = settingsValue(page, values)
                                if (value.isNotEmpty()) SettingsHint(value)
                            }
                            Icon(
                                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** What a search found: each hit's label and the page it is on. A tap opens that page. */
@Composable
fun SettingsSearchResults(
    results: List<SettingsEntry>,
    modifier: Modifier = Modifier,
    onPick: (SettingsPage) -> Unit,
) {
    Column(modifier = modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
        if (results.isEmpty()) {
            Text("Nothing matches", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        results.forEach { hit ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onPick(hit.page) }
                    .padding(horizontal = 8.dp, vertical = 12.dp),
            ) {
                Text(hit.label, style = MaterialTheme.typography.bodyLarge)
                SettingsHint("in ${hit.page.label}")
            }
        }
    }
}
