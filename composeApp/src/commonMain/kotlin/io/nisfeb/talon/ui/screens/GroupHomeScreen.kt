package io.nisfeb.talon.ui.screens
import io.nisfeb.talon.util.nowMs

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import io.nisfeb.talon.ui.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import io.nisfeb.talon.ui.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.unit.dp
import io.nisfeb.talon.data.AppDatabase
import io.nisfeb.talon.data.ChannelGroupEntity
import io.nisfeb.talon.ui.Avatar
import io.nisfeb.talon.urbit.TlonChatRepo
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import io.nisfeb.talon.ui.icons.TalonIcons

/**
 * Landing screen for a single group, used when the user taps a group
 * reference. Two modes:
 *
 * - **Member**: show the group's channels, tap to open.
 * - **Non-member**: show a "Join group" CTA that pokes `group-knock`.
 *
 * No navigation happens inside the group itself — we defer to the
 * home list's All tab for folder-y browsing; this screen is a lightly
 * curated landing page.
 */
@Composable
fun GroupHomeScreen(
    db: AppDatabase,
    repo: TlonChatRepo,
    flag: String,
    onBack: () -> Unit,
    onOpenChannel: (nest: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()

    val group by remember(flag) {
        db.groups().streamGroup(flag).distinctUntilChanged()
    }.collectAsState(initial = null)
    val channels by remember(flag) {
        db.groups().streamChannelsForGroup(flag).distinctUntilChanged()
    }.collectAsState(initial = emptyList())

    var joining by remember { mutableStateOf(false) }
    var joinError by remember { mutableStateOf<io.nisfeb.talon.util.Problem?>(null) }
    var joinRequested by remember { mutableStateOf(false) }

    var menuOpen by remember { mutableStateOf(false) }
    var confirmLeave by remember { mutableStateOf(false) }
    var leaving by remember { mutableStateOf(false) }
    var leaveError by remember { mutableStateOf<io.nisfeb.talon.util.Problem?>(null) }

    val title = group?.title ?: flag
    val isMember = group != null

    // What the group is about and how many are in it, read once. A group the
    // ship will not answer for shows neither: not a description, not a zero.
    var facts by remember(flag) { mutableStateOf<String?>(null) }
    LaunchedEffect(flag) {
        facts = runCatching { repo.fetchGroupAdmin(flag) }.getOrNull()
            ?.let { io.nisfeb.talon.ui.groupFacts(it.description, it.members.size.takeIf { _ -> it.membersListed }) }
    }

    Column(modifier = modifier.windowInsetsPadding(WindowInsets.safeDrawing)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            io.nisfeb.talon.ui.NavIcon(onBack = onBack)
            val g = group
            val isHexTint = g?.image?.startsWith("#") == true
            Avatar(
                label = title,
                url = if (isHexTint) null else g?.image,
                colorHex = if (isHexTint) g?.image else null,
                size = 36.dp,
            )
            Column(Modifier.weight(1f)) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontWeight = FontWeight.SemiBold,
                    ),
                    maxLines = 1,
                )
                if (!isMember) {
                    Text(
                        flag,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                } else {
                    // When the group was last active — newest message
                    // across its channels. Durable, unlike the transient
                    // typing presence, and consistent with the home-list
                    // group row.
                    val lastActive by remember(flag, repo) {
                        repo.groupLastActive(flag)
                    }.collectAsState(initial = null)
                    lastActive?.let {
                        Text(
                            "Active ${io.nisfeb.talon.ui.shortRelativeTime(it, nowMs())}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                }
            }
            // Overflow menu only makes sense for non-host members — for
            // non-members the screen's whole purpose is the join CTA, and
            // `%groups` refuses `group-leave` for groups our own ship hosts.
            if (isMember && !io.nisfeb.talon.urbit.isGroupHost(flag, repo.ownShip)) {
                Box {
                    io.nisfeb.talon.ui.IconButton(tip = "More", onClick = { menuOpen = true }) {
                        Icon(Icons.Filled.MoreVert, contentDescription = "More")
                    }
                    DropdownMenu(
                        expanded = menuOpen,
                        onDismissRequest = { menuOpen = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text("Leave group") },
                            leadingIcon = {
                                Icon(
                                    TalonIcons.Logout,
                                    contentDescription = null,
                                )
                            },
                            onClick = {
                                menuOpen = false
                                confirmLeave = true
                            },
                        )
                    }
                }
            }
        }
        HorizontalDivider()

        io.nisfeb.talon.ui.CappedColumn(720.dp, Modifier.weight(1f)) {
            when {
                isMember -> Column(Modifier.fillMaxSize()) {
                    facts?.let {
                        Text(
                            it,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                    }
                    if (channels.isEmpty()) {
                        Text(
                            "No channels in this group yet.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(24.dp),
                        )
                    } else {
                        LazyColumn(
                            modifier = Modifier.weight(1f).fillMaxWidth(),
                            contentPadding = PaddingValues(vertical = 4.dp),
                        ) {
                            items(items = channels, key = { it.nest }) { ch ->
                                ChannelRow(
                                    ch = ch,
                                    onClick = { onOpenChannel(ch.nest) },
                                )
                                HorizontalDivider()
                            }
                        }
                    }
                }
                joinRequested -> {
                    Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(
                            "Requested to join.",
                            style = MaterialTheme.typography.bodyLarge.copy(
                                fontWeight = FontWeight.SemiBold,
                            ),
                        )
                        Text(
                            "Public groups will land in your list automatically. " +
                                "For private groups the host needs to approve.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                else -> {
                    Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(
                            "You haven't joined this group.",
                            style = MaterialTheme.typography.bodyLarge.copy(
                                fontWeight = FontWeight.SemiBold,
                            ),
                        )
                        Text(
                            "Request access below. Public groups add you straight away; " +
                                "private groups wait on a host.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Button(
                            enabled = !joining,
                            onClick = {
                                joining = true
                                joinError = null
                                scope.launch {
                                    runCatching { repo.knockGroup(flag) }
                                        .onSuccess { joinRequested = true }
                                        .onFailure {
                                            joinError = io.nisfeb.talon.util.problemOf("Couldn't join the group", it)
                                        }
                                    joining = false
                                }
                            },
                        ) {
                            if (joining) {
                                CircularProgressIndicator(
                                    strokeWidth = 2.dp,
                                    modifier = Modifier.height(16.dp),
                                )
                                Spacer(Modifier.width(8.dp))
                            }
                            Text("Join group")
                        }
                        joinError?.let { io.nisfeb.talon.ui.ProblemLine(it) }
                    }
                }
            }
        }
    }

    if (confirmLeave) {
        AlertDialog(
            onDismissRequest = { if (!leaving) confirmLeave = false },
            title = { Text("Leave $title?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "You'll stop receiving messages from this group's channels. " +
                            "You can rejoin later if it's public, or ask for a new invite.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    leaveError?.let { io.nisfeb.talon.ui.ProblemLine(it) }
                }
            },
            confirmButton = {
                io.nisfeb.talon.ui.DestructiveTextButton(
                    enabled = !leaving,
                    onClick = {
                        leaving = true
                        leaveError = null
                        scope.launch {
                            runCatching { repo.leaveGroup(flag) }
                                .onSuccess {
                                    leaving = false
                                    confirmLeave = false
                                    onBack()
                                }
                                .onFailure {
                                    leaveError = io.nisfeb.talon.util.problemOf("Couldn't leave the group", it)
                                    leaving = false
                                }
                        }
                    },
                ) {
                    Text(if (leaving) "Leaving…" else "Leave")
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !leaving,
                    onClick = { confirmLeave = false },
                ) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun ChannelRow(
    ch: ChannelGroupEntity,
    onClick: () -> Unit,
) {
    val typeLabel = when {
        ch.nest.startsWith("diary/") -> "Bulletin"
        ch.nest.startsWith("notes/") -> "Notebook"
        ch.nest.startsWith("heap/") -> "Gallery"
        else -> null
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            ch.title?.takeIf { it.isNotBlank() }
                ?: ("#" + ch.nest.substringAfterLast('/')),
            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
            maxLines = 1,
        )
        // The type sits under the name, not at the far edge of a wide row.
        typeLabel?.let {
            Text(
                it,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
