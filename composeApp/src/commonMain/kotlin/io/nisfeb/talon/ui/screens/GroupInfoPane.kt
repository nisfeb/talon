@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package io.nisfeb.talon.ui.screens

import io.nisfeb.talon.ui.theme.accentInk
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import io.nisfeb.talon.ui.submitOnEnter
import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import io.nisfeb.talon.ui.pressable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import kotlinx.coroutines.flow.map
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.nisfeb.talon.data.AppDatabase
import io.nisfeb.talon.data.NotifyLevel
import io.nisfeb.talon.data.effectiveLevel
import io.nisfeb.talon.data.groupLevelKey
import io.nisfeb.talon.urbit.MediaCategory
import io.nisfeb.talon.urbit.TlonChatRepo
import io.nisfeb.talon.urbit.mediaCategoryOrLink
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import io.nisfeb.talon.ui.icons.TalonIcons

/**
 * Group info body: header + mute toggle + member-count link + media
 * stats + leave button. Hosted by `RightPaneHost` on wide and by
 * `GroupInfoScreen` on compact (both arrive in later Phase 3 tasks).
 *
 * `whom` is a channel nest (e.g. `chat/~host/slug`). The pane resolves
 * the enclosing group's `flag` via [io.nisfeb.talon.data.GroupDao.channelGroupFor]
 * — the caller doesn't have to know about the channel→group mapping.
 * If no mapping exists (DM, club, or a freshly-bootstrapped channel
 * the %groups scry hasn't covered yet) the leave row hides itself.
 *
 * Member count is fetched once via [TlonChatRepo.fetchGroupAdmin]
 * because Talon doesn't persist a member table — the count is a
 * snapshot, not a live stream. Good enough for a side pane that
 * already costs a network round-trip when it opens.
 */
@Composable
fun GroupInfoPane(
    db: AppDatabase,
    repo: TlonChatRepo,
    whom: String,
    onOpenCategory: (MediaCategory) -> Unit,
    onOpenMembers: () -> Unit,
    modifier: Modifier = Modifier,
    /**
     * What the chat's header leaves to Info where it has no room (a
     * phone): the group's party line, and the threads followed here,
     * opened at [onOpenThread]'s reply. Null for each keeps it off Info,
     * as beside a wide window's chat, whose header has it.
     */
    party: io.nisfeb.talon.ui.PartyLineHere? = null,
    onOpenThread: ((parentId: String, replyId: String?) -> Unit)? = null,
    contactMap: io.nisfeb.talon.ui.ContactMap = io.nisfeb.talon.ui.ContactMap(),
) {
    val scope = rememberCoroutineScope()
    val followed by remember(whom) {
        db.followedThreads().streamThreads(whom).map { io.nisfeb.talon.data.threadsInOrder(it) }
    }.collectAsState(initial = emptyList())
    var threadsOpen by remember(whom) { mutableStateOf(false) }
    if (threadsOpen && onOpenThread != null) {
        io.nisfeb.talon.ui.FollowedThreadsSheet(
            rows = followed,
            contactMap = contactMap,
            onOpen = { row ->
                threadsOpen = false
                onOpenThread(row.parentPostId, row.lastReplyId)
            },
            onDismiss = { threadsOpen = false },
        )
    }

    // What the pane learns of the group, as one state. As three, the
    // count landed and the header went on without it: the list's rows
    // missed one of several states written together, as ThreadList's
    // did (d5617e98).
    var group by remember(whom) { mutableStateOf(PaneGroup()) }
    // Null means we either don't know the group yet or this isn't a
    // group channel (DM/club). The leave row hides in that case.
    val groupFlag = group.flag
    // Null until the fetch lands (or forever if it fails) — the count
    // lines render only when we actually know the number, never "0".
    val memberCount = group.members
    val isPublic = group.public
    var pendingLeave by remember(whom) { mutableStateOf(false) }
    var leaving by remember(whom) { mutableStateOf(false) }
    var leaveError by remember(whom) { mutableStateOf<io.nisfeb.talon.util.Problem?>(null) }
    var inviteOpen by remember(whom) { mutableStateOf(false) }
    var inviteShip by remember(whom) { mutableStateOf("") }
    var inviteBusy by remember(whom) { mutableStateOf(false) }
    var inviteResult by remember(whom) { mutableStateOf<String?>(null) }
    // Whatever name they were given: a @p, the twelve-word name, or a
    // short name or nickname of somebody already known. The box used to
    // put a sig on the front of anything and send that, so a word name
    // went out as a ship, the host refused it, and Talon blamed the
    // group's permissions.
    val inviteContacts by remember { db.contacts().stream() }.collectAsState(initial = emptyList())
    val inviteNames by io.nisfeb.talon.ui.AzimuthNames.generation.collectAsState()
    val invited = remember(inviteShip, inviteContacts, inviteNames) {
        io.nisfeb.talon.ui.NameToShip.resolve(
            typed = inviteShip.trim(),
            known = inviteContacts.map { it.ship },
            nicknameOf = { ship -> inviteContacts.firstOrNull { it.ship == ship }?.nickname },
        )
    }
    if (inviteOpen) {
        // The invite, from its button or Enter in the name.
        val inviteTo = (invited as? io.nisfeb.talon.ui.NameToShip.Result.One)?.ship
        val canInvite = !inviteBusy && inviteTo != null && groupFlag != null
        val sendInvite: () -> Unit = send@{
            val flag = groupFlag ?: return@send
            val ship = inviteTo ?: return@send
            inviteBusy = true
            inviteResult = null
            scope.launch {
                inviteResult = runCatching { repo.inviteToGroup(flag, ship) }
                    .fold({ "Invited ${io.nisfeb.talon.ui.shipHandle(ship)}." }, { e -> io.nisfeb.talon.ui.inviteFailure(e) })
                inviteBusy = false
            }
        }
        AlertDialog(
            onDismissRequest = { if (!inviteBusy) { inviteOpen = false; inviteResult = null } },
            title = { Text("Invite someone") },
            text = {
                Column {
                    Text(
                        "They get an invite to this group on their node. If the group " +
                            "only lets admins invite, the host refuses and you will see that here.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.size(8.dp))
                    io.nisfeb.talon.ui.OutlinedTextField(
                        value = inviteShip,
                        onValueChange = { inviteShip = it; inviteResult = null },
                        label = { Text("~address, or a word name") },
                        // Room for all twelve words of a name: what does
                        // not fit has to scroll inside the box, which on a
                        // phone fights the screen and loses.
                        singleLine = false,
                        maxLines = 6,
                        enabled = !inviteBusy,
                        keyboardOptions = io.nisfeb.talon.ui.GoKeyboard,
                        keyboardActions = io.nisfeb.talon.ui.goActions { if (canInvite) sendInvite() },
                        modifier = Modifier.fillMaxWidth().submitOnEnter(canInvite, sendInvite),
                    )
                    io.nisfeb.talon.ui.ShipSuggestions(inviteShip, onPick = { inviteShip = it; inviteResult = null }, Modifier.padding(top = 4.dp))
                    val landed = (invited as? io.nisfeb.talon.ui.NameToShip.Result.One)?.ship
                    (io.nisfeb.talon.ui.NameToShip.hint(invited, inviteShip.trim())
                        ?: landed?.takeIf { it != inviteShip.trim() }?.let { "Invites ${io.nisfeb.talon.ui.shipHandle(it)}." })
                        ?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    inviteResult?.let {
                        Spacer(Modifier.size(8.dp))
                        Text(it, style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = canInvite, onClick = sendInvite) { Text(if (inviteBusy) "Inviting…" else "Invite") }
            },
            dismissButton = {
                TextButton(enabled = !inviteBusy, onClick = { inviteOpen = false; inviteResult = null }) { Text("Close") }
            },
        )
    }
    LaunchedEffect(whom) {
        val mapping = runCatching { db.groups().channelGroupFor(whom) }.getOrNull()
        val flag = mapping?.groupFlag ?: return@LaunchedEffect
        group = PaneGroup(flag, channelTitle = mapping.title)
        runCatching { repo.fetchGroupAdmin(flag) }
            .getOrNull()
            ?.let { group = group.copy(members = it.members.size, ships = it.members.map { m -> m.ship }, public = it.privacy == "public", asking = it.pendingShips.size.takeIf { _ -> mayAdminister(repo.ownShip, flag, it) }) }
    }

    val groupRowFlow: Flow<io.nisfeb.talon.data.GroupEntity?> =
        remember(groupFlag) {
            val flag = groupFlag
            if (flag == null) flowOf(null) else db.groups().streamGroup(flag)
        }
    val groupRow by groupRowFlow.collectAsState(initial = null)

    val notifyPref by remember(whom) { db.notifyPrefs().stream(whom) }
        .collectAsState(initial = null)
    // The group's own level, which a channel with none of its own follows.
    val groupPref by remember(groupFlag) {
        groupFlag?.let { db.notifyPrefs().stream(groupLevelKey(it)) } ?: flowOf(null)
    }.collectAsState(initial = null)
    val countsList by remember(whom) {
        db.messageMedia().streamCounts(whom)
    }.collectAsState(initial = emptyList())

    val countsByCategory = remember(countsList) {
        countsList.associate { mediaCategoryOrLink(it.category) to it.n }
    }

    // Read here, not inside the items: the title and the level land in
    // the same moments the group's rows are added, and a row reading
    // them missed the change (as memberCount did, see PaneGroup).
    val groupTitle = groupRow?.title ?: groupFlag
    val channelTitle = group.channelTitle?.takeIf { it.isNotBlank() } ?: whom.substringAfterLast('/')
    val ownLevel = notifyPref?.level
    val groupLevel = groupPref?.level ?: NotifyLevel.DEFAULT
    val canMutate = repo.settingsSync != null
    var saveProblem by remember(whom) { mutableStateOf<io.nisfeb.talon.util.Problem?>(null) }
    // On the repo's scope: leaving the pane while the ship is asked does
    // not take the write with it.
    fun save(write: suspend (io.nisfeb.talon.urbit.SettingsSync) -> Unit) {
        val sync = repo.settingsSync ?: return
        saveProblem = null
        scope.launch {
            runCatching { repo.carry { write(sync) } }
                .onFailure { saveProblem = io.nisfeb.talon.util.problemOf("Couldn't save the notification setting", it) }
        }
    }
    // The pane used to head everything with the group's name and count,
    // then set the channel's level under it, beside the group's members,
    // invite and leave: what was the group's and what the channel's was
    // anyone's guess (sneagan, 2026-10-07). The channel comes first, by
    // its own name; the group follows under its own.
    LazyColumn(modifier = modifier.fillMaxWidth()) {
        item {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                io.nisfeb.talon.ui.Avatar(label = groupTitle ?: channelTitle, url = groupRow?.image, size = 72.dp)
                Spacer(Modifier.height(10.dp))
                Text(channelTitle, style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold))
                groupTitle?.let {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        "in $it" + (memberCount?.let { n -> " · $n members" } ?: ""),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        item { PaneHeading(if (groupFlag != null) "This channel" else "This chat") }
        party?.join?.let { join ->
            item {
                InfoActionRow(
                    icon = TalonIcons.Groups,
                    label = "Party line",
                    detail = party.present.takeIf { it > 0 }?.let { "$it on the line" },
                    onClick = join,
                )
            }
        }
        if (onOpenThread != null && followed.isNotEmpty()) item {
            InfoActionRow(
                icon = TalonIcons.Reply,
                label = "Threads you follow (${followed.size})",
                detail = followed.count { it.unread > 0 }.takeIf { it > 0 }?.let { "$it with new replies" },
                onClick = { threadsOpen = true },
            )
        }
        item {
            Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                NotifyHeading(off = effectiveLevel(ownLevel, groupPref?.level) == NotifyLevel.NONE, text = "Notifications")
                androidx.compose.foundation.layout.FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (groupFlag != null) NotifyLevelOption(
                        label = "Same as the group (${levelLabel(groupLevel)})",
                        selected = ownLevel == null,
                        enabled = canMutate,
                        onClick = { save { it.clearNotifyLevel(whom) } },
                    )
                    // With no group there is nothing to follow: no level is the default.
                    val shown = if (groupFlag != null) ownLevel else ownLevel ?: NotifyLevel.DEFAULT
                    for (l in LEVELS) NotifyLevelOption(
                        label = levelLabel(l),
                        selected = shown == l,
                        enabled = canMutate,
                        onClick = { save { it.setNotifyLevel(whom, l) } },
                    )
                }
                saveProblem?.let { io.nisfeb.talon.ui.ProblemLine(it) }
            }
        }
        item {
            PaneHeading("Shared media")
        }
        item {
            MediaStatsGrid(
                counts = countsByCategory,
                onSelect = onOpenCategory,
            )
        }

        // The group's own: hidden when no group flag resolved (a DM, a
        // club, a channel not mapped yet), whose handlers would no-op.
        groupFlag?.let { flag ->
            item {
                Spacer(Modifier.height(8.dp))
                PaneHeading("Group · ${groupTitle ?: flag}")
            }
            item {
                Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                    NotifyHeading(off = groupLevel == NotifyLevel.NONE, text = "Notifications for the whole group")
                    Text(
                        "Channels set to Same as the group follow this.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 6.dp),
                    )
                    androidx.compose.foundation.layout.FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        for (l in LEVELS) NotifyLevelOption(
                            label = levelLabel(l),
                            selected = groupLevel == l,
                            enabled = canMutate,
                            onClick = { save { it.setNotifyLevel(groupLevelKey(flag), l) } },
                        )
                    }
                }
            }
            // Members link → opens existing GroupAdminScreen via the
            // caller-supplied onOpenMembers handler.
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 8.dp, end = 8.dp, top = 8.dp, bottom = 2.dp)
                        .pressable(onClick = onOpenMembers)
                        .padding(horizontal = 8.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(TalonIcons.People, contentDescription = null)
                    Spacer(Modifier.size(12.dp))
                    Text(
                        memberCount?.let { "Group members ($it)" } ?: "Group members",
                        modifier = Modifier.weight(1f).padding(end = 8.dp),
                    )
                    Icon(
                        Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = "Open members",
                    )
                }
            }
            // The same page as Members, under the name an admin looks for.
            group.asking?.let { asking ->
                item {
                    InfoActionRow(
                        icon = io.nisfeb.talon.ui.railIcon(io.nisfeb.talon.ui.RailItem.Administration),
                        label = "Moderation",
                        detail = asking.takeIf { it > 0 }?.let { "$it asking to join" },
                        onClick = onOpenMembers,
                    )
                }
            }
            // Any member may try to invite. The group's host decides:
            // a group that lets members invite accepts the poke, one
            // that does not nacks it, and the dialog says which.
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 8.dp, end = 8.dp, top = 2.dp, bottom = 8.dp)
                        .pressable(onClick = { inviteOpen = true })
                        .padding(horizontal = 8.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(TalonIcons.PersonAdd, contentDescription = null)
                    Spacer(Modifier.size(12.dp))
                    Text("Invite someone to the group", modifier = Modifier.weight(1f).padding(end = 8.dp))
                }
                if (group.ships.isNotEmpty()) androidx.compose.foundation.layout.Column(Modifier.padding(horizontal = 16.dp)) {
                    io.nisfeb.talon.ui.GroupLiveLocationRows(group.ships, repo.ownShip)
                }
                HorizontalDivider()
            }
            // Tlon's own reference: its join box and Talon's + screen take
            // it, and pasted in a chat it shows the group.
            item {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Filled.Share, contentDescription = null)
                    Spacer(Modifier.size(12.dp))
                    Column(Modifier.weight(1f).padding(end = 8.dp)) {
                        Text("Group reference")
                        Text(
                            "Paste it in a join box to find the group, or in a chat to share it.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    io.nisfeb.talon.ui.CopyButton(text = { io.nisfeb.talon.urbit.TalonLink.groupReference(flag) })
                }
                HorizontalDivider()
            }
            // A public group's code: another phone scans it from the + screen and joins.
            if (isPublic) item {
                io.nisfeb.talon.ui.ShareQr(
                    link = io.nisfeb.talon.urbit.TalonLink.forGroup(flag),
                    title = "Join the group by code",
                    caption = "Anyone can scan this from Groundwire's + screen to join.",
                    fileName = "group-" + flag.removePrefix("~").replace('/', '-'),
                    modifier = Modifier.padding(16.dp),
                )
                HorizontalDivider()
            }
            if (!io.nisfeb.talon.urbit.isGroupHost(flag, repo.ownShip)) item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        // Destructive — confirm via dialog rather than
                        // firing on a single tap of a list row.
                        .padding(8.dp)
                        .pressable { pendingLeave = true }
                        .padding(horizontal = 8.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        Icons.AutoMirrored.Filled.ExitToApp,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                    )
                    Spacer(Modifier.size(12.dp))
                    Text(
                        "Leave group",
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }

    if (pendingLeave) {
        // Waits for the ship, as GroupHomeScreen's does: a refused leave
        // used to close the dialog and leave the group there, unexplained.
        AlertDialog(
            onDismissRequest = { if (!leaving) { pendingLeave = false; leaveError = null } },
            title = { Text("Leave ${groupRow?.title ?: "this group"}?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("You'll be removed from every channel in the group.")
                    leaveError?.let { io.nisfeb.talon.ui.ProblemLine(it) }
                }
            },
            confirmButton = {
                io.nisfeb.talon.ui.DestructiveTextButton(enabled = !leaving, onClick = {
                    val flag = groupFlag ?: return@DestructiveTextButton
                    leaving = true
                    leaveError = null
                    scope.launch {
                        runCatching { repo.leaveGroup(flag) }
                            .onSuccess { pendingLeave = false }
                            .onFailure { leaveError = io.nisfeb.talon.util.problemOf("Couldn't leave the group", it) }
                        leaving = false
                    }
                }) { Text(if (leaving) "Leaving…" else "Leave") }
            },
            dismissButton = {
                TextButton(enabled = !leaving, onClick = { pendingLeave = false; leaveError = null }) { Text("Cancel") }
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MediaStatsGrid(
    counts: Map<MediaCategory, Int>,
    onSelect: (MediaCategory) -> Unit,
) {
    // Order matches the spec mock-up: Photo, Video, Gif, Voice, Audio,
    // File, Link. Zero-count buckets are hidden.
    val entries = MediaCategory.entries
        .map { it to (counts[it] ?: 0) }
        .filter { (_, n) -> n > 0 }
    if (entries.isEmpty()) {
        Text(
            "No shared media yet",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
        )
        return
    }
    FlowRow(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        for ((cat, n) in entries) {
            StatCell(category = cat, count = n, onClick = { onSelect(cat) })
        }
    }
}

/** The one table from a kind of shared media to its icon. */
internal fun mediaIcon(category: MediaCategory): androidx.compose.ui.graphics.vector.ImageVector = when (category) {
    MediaCategory.Photo -> TalonIcons.Image
    MediaCategory.Video -> TalonIcons.Videocam
    MediaCategory.Gif -> TalonIcons.Gif
    MediaCategory.Voice -> TalonIcons.Mic
    MediaCategory.Audio -> TalonIcons.MusicNote
    MediaCategory.File -> TalonIcons.Description
    MediaCategory.Link -> TalonIcons.Link
}

private fun mediaWord(category: MediaCategory): String = when (category) {
    MediaCategory.Photo -> "Photos"
    MediaCategory.Video -> "Videos"
    MediaCategory.Gif -> "GIFs"
    MediaCategory.Voice -> "Voice"
    MediaCategory.Audio -> "Audio"
    MediaCategory.File -> "Files"
    MediaCategory.Link -> "Links"
}

@Composable
private fun StatCell(
    category: MediaCategory,
    count: Int,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(width = 64.dp, height = 64.dp)
            .padding(2.dp)
            .pressable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(count.toString(), style = MaterialTheme.typography.titleMedium)
            Icon(
                mediaIcon(category),
                contentDescription = mediaWord(category),
                modifier = Modifier.size(24.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * One row in the notification-level picker. Compact text + checkmark
 * on a raised surface, so it reads as a choice to press — matches the
 * in-pane style and stays narrow enough for the 360-dp right column on
 * desktop.
 */
@Composable
private fun NotifyLevelOption(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    // A compact pill: the choices sit side by side instead of a stack of
    // full-width rows, and the chosen one is filled.
    // pressable draws the fill (the chosen one tinted), so the chosen
    // text takes the ink that reads on that tint.
    Text(
        if (selected) "✓ $label" else label,
        style = MaterialTheme.typography.labelLarge,
        color = if (selected) MaterialTheme.accentInk
                else MaterialTheme.colorScheme.onSurface,
        modifier = Modifier
            .semantics { this.selected = selected }
            .pressable(
                enabled = enabled, selected = selected,
                shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp), onClick = onClick,
            )
            .padding(horizontal = 12.dp, vertical = 7.dp),
    )
}

/** The group behind a channel as the info pane knows it: none yet, then its flag and the channel's title, then its count and privacy. */
private data class PaneGroup(
    val flag: String? = null,
    val members: Int? = null,
    /** The members' ships, as the same fetch had them. */
    val ships: List<String> = emptyList(),
    val public: Boolean = false,
    /** How many ask to join, for an admin to answer. Null where we are not one. */
    val asking: Int? = null,
    val channelTitle: String? = null,
)

private val LEVELS = listOf(NotifyLevel.ALL, NotifyLevel.MENTIONS, NotifyLevel.NONE)

private fun levelLabel(level: String) = when (level) {
    NotifyLevel.ALL -> "All messages"
    NotifyLevel.NONE -> "Off"
    else -> "Mentions only"
}

@Composable
private fun PaneHeading(text: String) {
    // A quiet section label; the rows under it carry the weight.
    Text(
        text,
        style = MaterialTheme.typography.labelLarge.copy(letterSpacing = androidx.compose.ui.unit.TextUnit(0.4f, androidx.compose.ui.unit.TextUnitType.Sp)),
        color = MaterialTheme.accentInk,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp),
    )
}

@Composable
private fun NotifyHeading(off: Boolean, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 8.dp)) {
        Icon(if (off) TalonIcons.NotificationsOff else Icons.Filled.Notifications, contentDescription = null)
        Spacer(Modifier.size(12.dp))
        Text(text, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold))
    }
}

/** One of the pane's tappable rows: an icon, what it does, and a line under it. */
@Composable
private fun InfoActionRow(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, detail: String?, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 2.dp)
            .pressable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null)
        Spacer(Modifier.size(12.dp))
        Column(Modifier.weight(1f).padding(end = 8.dp)) {
            Text(label)
            detail?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null)
    }
}
