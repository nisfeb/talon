package io.nisfeb.talon.ui.screens

import io.nisfeb.talon.ui.TalonDialog
import io.nisfeb.talon.ui.PlatformBackHandler
import io.nisfeb.talon.ui.PicturePickerSheet
import io.nisfeb.talon.ui.formWidth
import io.nisfeb.talon.ui.FormColumn
import io.nisfeb.talon.ui.DialogAction
import io.nisfeb.talon.ui.ChoiceButton
import io.nisfeb.talon.ui.OutlinedTextField
import io.nisfeb.talon.ui.submitOnEnter
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.foundation.ExperimentalFoundationApi
import io.nisfeb.talon.ui.combinedClickableWithSecondary
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import io.nisfeb.talon.ui.isCallsSupported
import io.nisfeb.talon.ui.Switch
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import io.nisfeb.talon.ui.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import io.nisfeb.talon.ui.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import io.nisfeb.talon.ui.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.nisfeb.talon.data.AppDatabase
import io.nisfeb.talon.ui.Avatar
import io.nisfeb.talon.ui.ContactMap
import io.nisfeb.talon.ui.theme.accentInk
import io.nisfeb.talon.urbit.AdminChannel
import io.nisfeb.talon.urbit.AdminGroup
import io.nisfeb.talon.urbit.AdminMember
import io.nisfeb.talon.urbit.TlonChatRepo
import io.nisfeb.talon.util.decodeImageDimensions
import io.nisfeb.talon.util.rememberImagePicker
import kotlinx.coroutines.launch
import io.nisfeb.talon.ui.icons.TalonIcons

/** Whether [me] hosts the group or is one of its admins. */
internal fun mayAdminister(me: String, flag: String, group: AdminGroup): Boolean =
    me.isNotEmpty() && (me == flag.substringBefore('/') || group.members.any { it.ship == me && it.isAdmin })

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun GroupAdminScreen(
    db: AppDatabase,
    repo: TlonChatRepo,
    flag: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    /** Drives the party-line switches. Null hides that section — a
     *  platform without calls has nothing to configure. */
    callController: io.nisfeb.talon.call.CallController? = null,
    /** Our own @p, to decide whether we may change the line. */
    me: String = "",
) {
    val scope = rememberCoroutineScope()

    var group by remember { mutableStateOf<AdminGroup?>(null) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<io.nisfeb.talon.util.Problem?>(null) }
    var memberActionTarget by remember {
        mutableStateOf<AdminMember?>(null)
    }
    var pendingKick by remember { mutableStateOf<String?>(null) }
    var pendingBan by remember { mutableStateOf<String?>(null) }
    var newChannelOpen by remember { mutableStateOf(false) }
    var creatingChannel by remember { mutableStateOf(false) }
    var newChannelError by remember { mutableStateOf<io.nisfeb.talon.util.Problem?>(null) }
    var savingMeta by remember { mutableStateOf(false) }
    // The short page is home; a row opens one page. The draft fields live in
    // AdminBody, which this switch never leaves, so they survive a page.
    var page by remember { mutableStateOf<GroupAdminPage?>(null) }
    // Registered inside the shell's section, so after its own and it wins.
    PlatformBackHandler(enabled = page != null) { page = null }

    // Contact map for nicknames on member rows. Updates live as
    // %contacts events come in.
    val contactMap by io.nisfeb.talon.ui.rememberContactMap(db)

    /** Re-read the group. It clears only a failure of its own: an
     *  action's refusal stays until dismissed, or the refresh after it
     *  (its rollback, or another action's) cleared it before anyone
     *  could read it, and the row just came back, unexplained. */
    var refreshSaid by remember { mutableStateOf<io.nisfeb.talon.util.Problem?>(null) }
    suspend fun refresh() {
        runCatching { repo.fetchGroupAdmin(flag) }
            .onSuccess { group = it; if (error == refreshSaid) error = null; refreshSaid = null }
            .onFailure { e -> io.nisfeb.talon.util.problemOf("Couldn't load the group", e).let { error = it; refreshSaid = it } }
    }

    LaunchedEffect(flag) {
        loading = true
        refresh()
        loading = false
    }

    Column(modifier = modifier.windowInsetsPadding(WindowInsets.safeDrawing)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            io.nisfeb.talon.ui.IconButton(tip = "Back", onClick = { if (page != null) page = null else onBack() }) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
            }
            Text(
                group?.title ?: flag,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                modifier = Modifier.padding(start = 4.dp).weight(1f),
                maxLines = 1,
            )
            // A member, or a group still loading, is not offered what only
            // an admin may do: the ship would refuse the channel.
            if (group?.let { mayAdminister(me, flag, it) } == true) {
                io.nisfeb.talon.ui.IconButton(tip = "New channel", enabled = !creatingChannel,
                    onClick = { newChannelOpen = true },
                ) {
                    Icon(Icons.Filled.Add, contentDescription = "New channel")
                }
            }
        }
        HorizontalDivider()
        when {
            loading -> Row(
                modifier = Modifier.fillMaxWidth().padding(24.dp),
                horizontalArrangement = Arrangement.Center,
            ) { CircularProgressIndicator() }

            // Full-screen error only when there's nothing to show. A
            // failed *action* on a loaded group renders as a dismissible
            // banner instead — replacing the body would throw away
            // unsaved metadata edits.
            error != null && group == null -> Column(Modifier.padding(vertical = 16.dp)) {
                io.nisfeb.talon.ui.ProblemLine(error!!)
                TextButton(onClick = { scope.launch { loading = true; refresh(); loading = false } }, modifier = Modifier.padding(start = 8.dp)) { Text("Try again") }
            }

            group != null -> Column {
                error?.let { e ->
                    Row(
                        modifier = Modifier.fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        androidx.compose.foundation.layout.Box(Modifier.weight(1f)) { io.nisfeb.talon.ui.ProblemLine(e) }
                        TextButton(onClick = { error = null }) { Text("Dismiss") }
                    }
                }
                AdminBody(
                repo = repo,
                page = page,
                onOpen = { page = it },
                    callController = callController,
                    me = me,
                flag = flag,
                group = group!!,
                contactMap = contactMap,
                savingMeta = savingMeta,
                onChannelChanged = { scope.launch { kotlinx.coroutines.delay(500); refresh() } },
                onSaveMeta = { title, desc, img, cover ->
                    scope.launch {
                        savingMeta = true
                        runCatching {
                            repo.updateGroupMeta(flag, title, desc, img, cover)
                        }.onSuccess { refresh() }
                            .onFailure { error = io.nisfeb.talon.util.problemOf("Couldn't save the group's details", it) }
                        savingMeta = false
                    }
                },
                onInvite = { ship ->
                    scope.launch {
                        runCatching { repo.inviteToGroup(flag, ship) }
                            .onSuccess { scope.launch { kotlinx.coroutines.delay(500); refresh() } }
                            .onFailure { error = io.nisfeb.talon.util.problemOf("Couldn't invite ${io.nisfeb.talon.ui.shipHandle(ship)}", it) }
                    }
                },
                onRevokeInvite = { ship ->
                    val snapshot = group ?: return@AdminBody
                    // Optimistic: drop the ship from the local group state
                    // so the row disappears immediately. The real scry
                    // reconciles a moment later.
                    group = snapshot.copy(
                        invitedTokenByShip = snapshot.invitedTokenByShip - ship,
                        directInvitedShips = snapshot.directInvitedShips - ship,
                    )
                    scope.launch {
                        val action = runCatching {
                            val token = snapshot.invitedTokenByShip[ship]
                            if (token != null) {
                                repo.revokeTokenInvite(flag, token)
                            } else {
                                repo.revokeDirectInvite(flag, ship)
                            }
                        }
                        action.onSuccess {
                            // Give the agent a beat to commit before re-scrying.
                            kotlinx.coroutines.delay(500)
                            refresh()
                        }.onFailure {
                            error = io.nisfeb.talon.util.problemOf("Couldn't take back the invite", it)
                            // Rollback by re-fetching.
                            refresh()
                        }
                    }
                },
                onApproveRequest = { ship ->
                    val snapshot = group ?: return@AdminBody
                    group = snapshot.copy(pendingShips = snapshot.pendingShips - ship)
                    scope.launch {
                        runCatching { repo.approveRequest(flag, ship) }
                            .onSuccess {
                                kotlinx.coroutines.delay(500)
                                refresh()
                            }
                            .onFailure {
                                error = io.nisfeb.talon.util.problemOf("Couldn't let ${io.nisfeb.talon.ui.shipHandle(ship)} in", it)
                                refresh()
                            }
                    }
                },
                onDenyRequest = { ship ->
                    val snapshot = group ?: return@AdminBody
                    group = snapshot.copy(pendingShips = snapshot.pendingShips - ship)
                    scope.launch {
                        runCatching { repo.denyRequest(flag, ship) }
                            .onSuccess {
                                kotlinx.coroutines.delay(500)
                                refresh()
                            }
                            .onFailure {
                                error = io.nisfeb.talon.util.problemOf("Couldn't turn ${io.nisfeb.talon.ui.shipHandle(ship)} away", it)
                                refresh()
                            }
                    }
                },
                onUnban = { ship ->
                    val snapshot = group ?: return@AdminBody
                    group = snapshot.copy(bannedShips = snapshot.bannedShips - ship)
                    scope.launch {
                        runCatching { repo.unbanFromGroup(flag, ship) }
                            .onSuccess {
                                kotlinx.coroutines.delay(500)
                                refresh()
                            }
                            .onFailure {
                                error = io.nisfeb.talon.util.problemOf("Couldn't unban ${io.nisfeb.talon.ui.shipHandle(ship)}", it)
                                refresh()
                            }
                    }
                },
                onMemberLongPress = { memberActionTarget = it },
                onReportError = { e -> error = e },
                )
            }
        }
    }

    memberActionTarget?.let { m ->
        val hostShip = flag.substringBefore('/')
        val isHostRow = m.ship == hostShip
        val hasAdminRole = "admin" in m.sects
        // Kick and Ban each ask again in red, so both sit off the main button;
        // Ban is the one set apart, as the worse of the two.
        val canModerate = !isHostRow && m.ship != me
        TalonDialog(
            onDismissRequest = { memberActionTarget = null },
            title = contactMap.displayName(m.ship),
            confirm = if (isHostRow) null else DialogAction(if (hasAdminRole) "Revoke admin" else "Make admin") {
                val target = m
                memberActionTarget = null
                scope.launch {
                    runCatching {
                        repo.setMemberRole(flag, target.ship, "admin", add = !hasAdminRole)
                    }.onSuccess { refresh() }
                        .onFailure { error = io.nisfeb.talon.util.problemOf("Couldn't change ${io.nisfeb.talon.ui.shipHandle(target.ship)}'s role", it) }
                }
            },
            // The ship always refuses kicking/banning the host,
            // and kicking yourself is "leave", not admin;
            // don't offer actions that can only fail.
            secondary = listOfNotNull(if (canModerate) DialogAction("Kick") { memberActionTarget = null; pendingKick = m.ship } else null),
            danger = if (canModerate) DialogAction("Ban") { memberActionTarget = null; pendingBan = m.ship } else null,
            text = {
                Text(
                    // Titles as the group names them; an id where it has none.
                    "Roles: ${if (m.sects.isEmpty()) "(none)" else m.sects.joinToString(", ") { group?.roles?.get(it)?.takeIf(String::isNotBlank) ?: it }}",
                )
            },
        )
    }

    pendingKick?.let { ship ->
        TalonDialog(
            onDismissRequest = { pendingKick = null },
            title = "Kick ${io.nisfeb.talon.ui.shipHandle(ship)}?",
            confirm = null,
            danger = DialogAction("Kick") {
                    val s = ship
                    pendingKick = null
                    scope.launch {
                        runCatching { repo.kickFromGroup(flag, s) }
                            .onSuccess { refresh() }
                            .onFailure { error = io.nisfeb.talon.util.problemOf("Couldn't kick ${io.nisfeb.talon.ui.shipHandle(s)}", it) }
                    }
                },
            text = { Text("They'll be removed from the group but can re-join.") },
        )
    }

    pendingBan?.let { ship ->
        TalonDialog(
            onDismissRequest = { pendingBan = null },
            title = "Ban ${io.nisfeb.talon.ui.shipHandle(ship)}?",
            confirm = null,
            danger = DialogAction("Ban") {
                    val s = ship
                    pendingBan = null
                    scope.launch {
                        runCatching { repo.banFromGroup(flag, s) }
                            .onSuccess { refresh() }
                            .onFailure { error = io.nisfeb.talon.util.problemOf("Couldn't ban ${io.nisfeb.talon.ui.shipHandle(s)}", it) }
                    }
                },
            text = {
                Text(
                    "They'll be prevented from joining or re-joining. " +
                        "You can unban them later under Banned, on this screen.",
                )
            },
        )
    }

    if (newChannelOpen) {
        NewChannelDialog(
            busy = creatingChannel,
            error = newChannelError,
            onDismiss = {
                if (!creatingChannel) {
                    newChannelOpen = false
                    newChannelError = null
                }
            },
            ownShip = repo.ownShip,
            onCreate = { kind, title, description, shortName ->
                creatingChannel = true
                newChannelError = null
                scope.launch {
                    repo.shortNameTaken(shortName, kind)?.let { id ->
                        creatingChannel = false
                        newChannelError = io.nisfeb.talon.util.Problem("$id is already a channel of yours. Choose another short name.")
                        return@launch
                    }
                    runCatching {
                        repo.createChannel(flag, kind, title, description, shortName)
                    }.onSuccess {
                        creatingChannel = false
                        newChannelOpen = false
                        // The ship confirmed it; read the channels again so it shows here.
                        refresh()
                    }.onFailure {
                        creatingChannel = false
                        // Into the dialog, not the screen: the screen-level
                        // error renders behind the dialog where it can't
                        // be seen.
                        newChannelError = io.nisfeb.talon.util.problemOf("Couldn't make the channel", it)
                    }
                }
            },
        )
    }
}

@Composable
private fun NewChannelDialog(
    busy: Boolean,
    onDismiss: () -> Unit,
    /** [shortName] is empty for a random one, and for a notebook, which %notes names from its title. */
    onCreate: (kind: String, title: String, description: String, shortName: String) -> Unit,
    error: io.nisfeb.talon.util.Problem? = null,
    ownShip: String = "",
) {
    var kind by remember { mutableStateOf("chat") }
    var title by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    var shortName by remember { mutableStateOf("") }
    val named = kind != "notes"

    TalonDialog(
        onDismissRequest = onDismiss,
        title = "New channel",
        confirm = DialogAction("Create", enabled = title.trim().isNotEmpty() && !busy && (!named || io.nisfeb.talon.urbit.shortNameProblem(shortName) == null)) { onCreate(kind, title.trim(), description.trim(), if (named) shortName else "") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Type",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    // No "diary"/Bulletin here: Tlon deprecated the type in
                    // webapp v12 (it was the old "Notebook"). Existing
                    // bulletins still render and stay readable/writable —
                    // we just don't mint new ones. "notes" is its
                    // replacement, served by the %notes agent.
                    listOf(
                        "chat" to "Chat",
                        "heap" to "Gallery",
                        "notes" to "Notebook",
                    ).forEach { (k, label) ->
                        val selected = k == kind
                        ChoiceButton(selected = selected, onClick = { kind = k }, enabled = !busy) { Text(label) }
                    }
                }
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("Title") },
                    singleLine = true,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = description,
                    onValueChange = { description = it },
                    label = { Text("Description (optional)") },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (named) io.nisfeb.talon.ui.ShortNameField(shortName, { shortName = it }, "$kind/$ownShip/", enabled = !busy)
                if (busy) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                        )
                        Text(
                            "Creating…",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                error?.let { io.nisfeb.talon.ui.ProblemLine(it) }
            }
        },
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AdminBody(
    repo: TlonChatRepo,
    page: GroupAdminPage?,
    onOpen: (GroupAdminPage) -> Unit,
    flag: String,
    group: AdminGroup,
    callController: io.nisfeb.talon.call.CallController?,
    me: String,
    contactMap: ContactMap,
    savingMeta: Boolean = false,
    onSaveMeta: (title: String, description: String, image: String, cover: String) -> Unit,
    onInvite: (ship: String) -> Unit,
    onRevokeInvite: (ship: String) -> Unit,
    onApproveRequest: (ship: String) -> Unit,
    onDenyRequest: (ship: String) -> Unit,
    onUnban: (ship: String) -> Unit,
    onMemberLongPress: (AdminMember) -> Unit,
    onReportError: (io.nisfeb.talon.util.Problem) -> Unit,
    /** A channel's settings changed: read the group again. */
    onChannelChanged: () -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    var openChannel by remember { mutableStateOf<String?>(null) }

    var title by remember(group.flag) { mutableStateOf(group.title.orEmpty()) }
    var description by remember(group.flag) { mutableStateOf(group.description.orEmpty()) }
    var image by remember(group.flag) { mutableStateOf(group.image.orEmpty()) }
    var cover by remember(group.flag) { mutableStateOf(group.cover.orEmpty()) }
    var inviteText by remember { mutableStateOf("") }
    // Which picture the sheet is choosing: "image", "cover" or none.
    var picking by remember { mutableStateOf<String?>(null) }

    // The same test the party-line section already used, hoisted: this
    // screen is reachable from "view members", which everyone can do,
    // so everything that changes the group has to be gated rather than
    // relying on the ship to refuse. Editing a field that silently
    // never persists is worse than not offering it.
    val mayAdminister = mayAdminister(me, flag, group)

    val metaDirty = title != group.title.orEmpty() ||
        description != group.description.orEmpty() ||
        image != group.image.orEmpty() ||
        cover != group.cover.orEmpty()

    FormColumn(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (page == null) {
        // ───────── The short page ─────────
        if (mayAdminister) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Avatar(label = title.ifBlank { group.flag }, url = image, colorHex = image.takeIf { it.startsWith("#") }, size = 64.dp)
                TextButton(onClick = { picking = "image" }) { Text("Change picture") }
                TextButton(onClick = { picking = "cover" }) { Text("Change cover") }
            }
            OutlinedTextField(
                value = title,
                onValueChange = { title = it },
                label = { Text("Name") },
                modifier = Modifier.formWidth(),
                singleLine = true,
            )
            OutlinedTextField(
                value = description,
                onValueChange = { description = it },
                label = { Text("About") },
                modifier = Modifier.formWidth(),
            )
            Button(
                onClick = { onSaveMeta(title, description, image, cover) },
                enabled = metaDirty && !savingMeta,
            ) { Text(if (savingMeta) "Saving…" else "Save") }
        } else {
            // A member reads the name and about; there is nothing to change.
            Text(group.title.orEmpty(), style = MaterialTheme.typography.titleMedium)
            group.description?.takeIf { it.isNotBlank() }?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        // Says nothing until the ship has answered: no answer is not off.
        val partyLine = callController?.let { c ->
            val wire by c.wire.collectAsState()
            val hosted by c.rooms.collectAsState()
            val invited by c.invites.collectAsState()
            val key = io.nisfeb.talon.call.PartyLineHost.roomForGroup(flag)?.let { "${it.first}/${it.second}" }
            when {
                key != null && (key in hosted || key in invited) -> "On, everyone can join"
                wire == 0 -> ""
                else -> "Off"
            }
        }.orEmpty()
        val hosts = me.isNotEmpty() && group.flag == flag && me == group.flag.substringBefore('/')
        val disappearing by produceState("", group, hosts) {
            if (hosts) value = runCatching { repo.disappearingState(group) }.getOrNull()?.let { s ->
                disappearingSummary(s.nests.map { s.hooks.delayOn(it, flag) }, s.nests.any { s.hooks.unfinished(it, flag) })
            }.orEmpty()
        }
        val rows = buildList {
            if (mayAdminister) add(GroupRowSpec(GroupAdminPage.Channels, "Channels", TalonIcons.Label, channelsSummary(group.channels.map { it.title.ifBlank { it.nest.substringAfterLast('/') } })))
            add(GroupRowSpec(GroupAdminPage.Members, "Members", TalonIcons.People, membersSummary(group.members.size, (group.invitedTokenByShip.keys + group.directInvitedShips).size)))
            if (mayAdminister) {
                add(GroupRowSpec(GroupAdminPage.Invite, "Invite", TalonIcons.PersonAdd, ""))
                add(GroupRowSpec(GroupAdminPage.Requests, "Requests", TalonIcons.GroupAdd, requestsSummary(group.pendingShips.sorted()), badge = group.pendingShips.size))
            }
            if (callController != null && isCallsSupported) add(GroupRowSpec(GroupAdminPage.PartyLine, "Party line", TalonIcons.Mic, partyLine))
            if (hosts) add(GroupRowSpec(GroupAdminPage.Disappearing, "Disappearing messages", TalonIcons.Schedule, disappearing))
            if (mayAdminister) add(GroupRowSpec(GroupAdminPage.Banned, "Banned", TalonIcons.VisibilityOff, bannedSummary(group.bannedShips.size)))
        }
        GroupRows(rows, onOpen)
        }

        // ───────── Channels ─────────
        if (page == GroupAdminPage.Channels && mayAdminister) {
            SectionHeader("Channels")
            if (group.channels.isEmpty()) Text("No channels yet.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            group.channels.forEach { c ->
                Row(
                    modifier = Modifier.fillMaxWidth().clickable { openChannel = c.nest }.padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(c.title.ifBlank { c.nest.substringAfterLast('/') }, style = MaterialTheme.typography.bodyMedium)
                        Text(
                            channelKindLabel(c.kind) + if (c.readers.isEmpty()) "" else " · only some roles can read",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text("Settings", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.accentInk)
                }
            }
            HorizontalDivider()
        }
        // Looked up by nest each time, so a re-read group shows in it.
        openChannel?.let { nest -> group.channels.firstOrNull { it.nest == nest } }?.let { c ->
            ChannelSettingsDialog(repo, flag, c, group.roles, onDismiss = { openChannel = null }, onChanged = onChannelChanged)
        }

        // ───────── Invite ─────────
        if (page == GroupAdminPage.Invite && mayAdminister) {
        SectionHeader("Invite")
        val privacyLabel = when (group.privacy) {
            "public" -> "Public — anyone can join. Invites still speed up discovery."
            "private" -> "Private — members must be invited or request access."
            "secret" -> "Secret — invite-only; the group isn't discoverable."
            null -> when (group.cordonKind) {
                "open" -> "Open group — anyone can join."
                else -> "Invite-only."
            }
            else -> "Privacy: ${group.privacy}"
        }
        Text(
            privacyLabel,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        // Same resolution as NewDmScreen: a @p with or without its
        // sig, a full word name (checksummed, so a typo fails rather
        // than inviting somebody else), or a short name or nickname
        // matched against people already known.
        val invited = remember(inviteText, contactMap) {
            io.nisfeb.talon.ui.NameToShip.resolve(
                typed = inviteText,
                known = contactMap.contacts.map { it.ship },
                nicknameOf = { ship -> contactMap.nickname(ship) },
            )
        }
        val invitePatp = (invited as? io.nisfeb.talon.ui.NameToShip.Result.One)?.ship
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val invite = {
                invitePatp?.let { onInvite(it) }
                inviteText = ""
            }
            OutlinedTextField(
                value = inviteText,
                onValueChange = { inviteText = it },
                label = { Text("~address, or a word name") },
                keyboardOptions = io.nisfeb.talon.ui.GoKeyboard,
                keyboardActions = io.nisfeb.talon.ui.goActions { if (invitePatp != null) invite() },
                modifier = Modifier.weight(1f).submitOnEnter(invitePatp != null, invite),
                // A comet's @p is fifty-six characters and its full
                // name twelve words; on one line you could not see what
                // you had pasted, and in three the rest had to scroll
                // inside the box, which on a phone it would not do.
                singleLine = false,
                maxLines = 6,
            )
            Button(
                enabled = invitePatp != null,
                onClick = invite,
            ) { Text("Invite") }
        }
        // Contacts, offered as you type. A short name keeps two words
        // of twelve, so it is the one form that can fit two people --
        // picking from a list settles that before the invite goes out,
        // and saves anybody typing a twelve-word name by hand.
        val inviteSuggestions = remember(inviteText, contactMap) {
            if (inviteText.isBlank() || invitePatp != null) emptyList()
            // The picker matches @ps with the sig stripped, so a typed
            // one has to come off or nothing would ever match.
            else io.nisfeb.talon.ui.suggestionsFor(
                inviteText.trim().removePrefix("~"),
                contactMap,
                contactMap.contacts.map { it.ship },
            )
        }
        for (s in inviteSuggestions) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { inviteText = s.ship }
                    .padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    s.nickname?.let { nick ->
                        Text(nick, style = MaterialTheme.typography.bodyMedium)
                    }
                    Text(
                        s.label,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        io.nisfeb.talon.ui.NameToShip.hint(invited, inviteText)?.let {
            if (inviteSuggestions.isEmpty()) {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        HorizontalDivider()
        }

        // ───────── Outstanding invites ─────────
        val allInvited = (group.invitedTokenByShip.keys + group.directInvitedShips).sorted()
        if (page == GroupAdminPage.Invite && allInvited.isNotEmpty()) {
            SectionHeader("Invited · ${allInvited.size}")
            for (ship in allInvited) {
                ShipRow(
                    ship = ship,
                    contactMap = contactMap,
                    trailing = {
                        OutlinedButton(onClick = { onRevokeInvite(ship) }) {
                            Text("Revoke")
                        }
                    },
                )
            }
            HorizontalDivider()
        }

        // ───────── Join requests ─────────
        if (page == GroupAdminPage.Requests && mayAdminister) {
            if (group.pendingShips.isEmpty()) Text("No requests.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            SectionHeader("Requests · ${group.pendingShips.size}")
            for (ship in group.pendingShips.sorted()) {
                ShipRow(
                    ship = ship,
                    contactMap = contactMap,
                    trailing = {
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Button(onClick = { onApproveRequest(ship) }) { Text("Accept") }
                            OutlinedButton(onClick = { onDenyRequest(ship) }) { Text("Deny") }
                        }
                    },
                )
            }
            HorizontalDivider()
        }

        // ───────── Banned ─────────
        if (page == GroupAdminPage.Banned && mayAdminister) {
            if (group.bannedShips.isEmpty()) Text("No one is banned.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            var bannedQuery by remember(group.flag) { mutableStateOf("") }
            val sortedBanned = remember(group.bannedShips) { group.bannedShips.sorted() }
            val filteredBanned = remember(sortedBanned, contactMap, bannedQuery) {
                io.nisfeb.talon.ui.filterShips(sortedBanned, bannedQuery, contactMap)
            }
            val filteringBanned = bannedQuery.trim().trimStart('~', '.').isNotEmpty()
            SectionHeader(
                if (filteringBanned) "Banned · ${filteredBanned.size} of ${group.bannedShips.size}"
                else "Banned · ${group.bannedShips.size}",
            )
            if (group.bannedShips.size > BANNED_FILTER_THRESHOLD || bannedQuery.isNotEmpty()) {
                OutlinedTextField(
                    value = bannedQuery,
                    onValueChange = { bannedQuery = it },
                    placeholder = { Text("Filter banned") },
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                    trailingIcon = if (bannedQuery.isNotEmpty()) {
                        {
                            io.nisfeb.talon.ui.IconButton(tip = "Clear banned filter", onClick = { bannedQuery = "" }) {
                                Icon(Icons.Filled.Close, contentDescription = "Clear banned filter")
                            }
                        }
                    } else null,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            var shownBanned by remember(group.flag, bannedQuery) { mutableStateOf(MEMBER_PAGE) }
            val visibleBanned = filteredBanned.take(shownBanned)
            if (filteredBanned.isEmpty() && filteringBanned) {
                Text(
                    "No banned members match \"$bannedQuery\".",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 4.dp),
                )
            }
            for (ship in visibleBanned) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Avatar(
                        label = contactMap.displayName(ship),
                        url = contactMap.avatar(ship),
                        colorHex = contactMap.shipColor(ship),
                        size = 32.dp,
                    )
                    Column(Modifier.weight(1f)) {
                        contactMap.nickname(ship)?.let {
                            Text(
                                it,
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontWeight = FontWeight.Medium,
                                ),
                            )
                            Text(
                                contactMap.handle(ship),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } ?: Text(
                            contactMap.handle(ship),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                    OutlinedButton(onClick = { onUnban(ship) }) { Text("Unban") }
                }
            }
            val remainingBanned = filteredBanned.size - visibleBanned.size
            if (remainingBanned > 0) {
                TextButton(
                    onClick = { shownBanned += MEMBER_PAGE },
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                ) {
                    Text(
                        if (remainingBanned > MEMBER_PAGE) {
                            "Show $MEMBER_PAGE more · $remainingBanned remaining"
                        } else {
                            "Show $remainingBanned more"
                        },
                    )
                }
            }
            HorizontalDivider()
        }

        // ───────── Party line ─────────
        if (page == GroupAdminPage.PartyLine && callController != null && isCallsSupported) {
            PartyLineSection(callController, repo, flag, group, me, contactMap)
            HorizontalDivider()
        }

        // ───────── Disappearing messages ─────────
        // The host's own channels-server does the deleting, and takes
        // hook pokes from no other ship, so it is the host's to set.
        // The group on show must be the one asked for: between one group and
        // the next, the last one's record is still here for a moment.
        if (page == GroupAdminPage.Disappearing && me.isNotEmpty() && group.flag == flag && me == group.flag.substringBefore('/')) {
            DisappearingSection(repo, group, onChanged = onChannelChanged, onReportError = onReportError)
            HorizontalDivider()
        }

        // ───────── Members ─────────
        //
        // Paged rather than lazy: this whole screen is one
        // verticalScroll Column, and a LazyColumn nested in that has
        // no bounded height to work with. A `for` over every member
        // composed the entire roster up front, which is what made big
        // groups crawl. Filtering runs over the full roster before
        // paging, so finding one ship in a 2,000-member group never
        // requires tapping "Show more".
        if (page == GroupAdminPage.Members) {
        var memberQuery by remember(group.flag) { mutableStateOf("") }
        val filteredMembers = remember(group.members, contactMap, memberQuery) {
            io.nisfeb.talon.ui.filterGroupMembers(group.members, memberQuery, contactMap)
        }
        val filteringMembers = memberQuery.trim().trimStart('~', '.').isNotEmpty()
        SectionHeader(
            if (filteringMembers) "Members · ${filteredMembers.size} of ${group.members.size}"
            else "Members · ${group.members.size}",
        )
        if (group.members.size > 1 || memberQuery.isNotEmpty()) {
            OutlinedTextField(
                value = memberQuery,
                onValueChange = { memberQuery = it },
                placeholder = { Text("Filter members") },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                trailingIcon = if (memberQuery.isNotEmpty()) {
                    {
                        io.nisfeb.talon.ui.IconButton(tip = "Clear filter", onClick = { memberQuery = "" }) {
                            Icon(Icons.Filled.Close, contentDescription = "Clear filter")
                        }
                    }
                } else null,
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        var shownMembers by remember(group.flag, memberQuery) { mutableStateOf(MEMBER_PAGE) }
        val visible = filteredMembers.take(shownMembers)
        if (filteredMembers.isEmpty() && filteringMembers) {
            Text(
                "No members match \"$memberQuery\".",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 4.dp),
            )
        }
        for (m in visible) {
            MemberRow(
                member = m,
                contactMap = contactMap,
                // Make admin, kick and ban live behind this. A non-admin
                // gets no sheet rather than one whose every action is refused.
                onManage = if (mayAdminister) ({ onMemberLongPress(m) }) else null,
            )
        }
        val remaining = filteredMembers.size - visible.size
        if (remaining > 0) {
            TextButton(
                onClick = { shownMembers += MEMBER_PAGE },
                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
            ) {
                Text(
                    if (remaining > MEMBER_PAGE) {
                        "Show $MEMBER_PAGE more · $remaining remaining"
                    } else {
                        "Show $remaining more"
                    },
                )
            }
        }
        }
    }
    picking?.let { slot ->
        PicturePickerSheet(
            title = if (slot == "image") "Group picture" else "Group cover",
            current = if (slot == "image") image else cover,
            upload = { picked ->
                // A bounds-only decode proves the bytes are a real image before they go up.
                check(decodeImageDimensions(picked.bytes) != null) { "not a valid image" }
                repo.uploadImage(picked.bytes, picked.mimeType, picked.displayName)
            },
            onPick = { url -> if (slot == "image") image = url else cover = url; picking = null },
            onDismiss = { picking = null },
        )
    }
}

private class GroupRowSpec(val page: GroupAdminPage, val label: String, val icon: androidx.compose.ui.graphics.vector.ImageVector, val summary: String, val badge: Int = 0)

/** One card of rows, each opening a page of group settings. */
@Composable
private fun GroupRows(rows: List<GroupRowSpec>, onOpen: (GroupAdminPage) -> Unit) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface,
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column {
            rows.forEach { r ->
                Row(
                    modifier = Modifier.fillMaxWidth().clickable { onOpen(r.page) }.padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Icon(r.icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(22.dp))
                    Column(Modifier.weight(1f)) {
                        Text(r.label, style = MaterialTheme.typography.bodyLarge)
                        if (r.summary.isNotEmpty()) io.nisfeb.talon.ui.screens.SettingsHint(r.summary)
                    }
                    if (r.badge > 0) io.nisfeb.talon.ui.NavBadgeMark(io.nisfeb.talon.ui.NavBadge(r.badge))
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

/** How many members to add per page. Big enough that small groups
 *  never see the button, small enough that one page is cheap. */
private const val MEMBER_PAGE = 50

/** Only show a banned-list filter box once the banned list is long enough to scroll. */
private const val BANNED_FILTER_THRESHOLD = 10

/**
 * Whether this group has a voice room, and on whose terms.
 *
 * One line per group, so this is the group's switch rather than a
 * per-channel one, and the call button in every channel follows it.
 * Only the host ship and the group's admins may change it — %trunk
 * enforces that on its own, but showing switches that would be
 * refused is worse than showing none.
 */
/** The roster a host's %trunk takes from another ship (roster-cap). */
private const val LINE_ROSTER_CAP = 256

/** What the admin sees after switching on a line [host] keeps. */
internal fun lineAskText(ask: io.nisfeb.talon.call.LineAsk, host: String, members: Int): String =
    when {
        ask is io.nisfeb.talon.call.LineAsk.Asking -> "Asking $host to open it…"
        ask == io.nisfeb.talon.call.LineAsk.OwnShip ->
            "Your Groundwire node didn't take the request. Check that %trunk is installed and running on it."
        ask == io.nisfeb.talon.call.LineAsk.Refused ->
            "$host turned it down. Its %trunk may be out of date."
        // A host refuses a bigger roster without a word.
        members > LINE_ROSTER_CAP ->
            "$host won't open it: a party line holds at most $LINE_ROSTER_CAP members, and this group has $members."
        ask == io.nisfeb.talon.call.LineAsk.Ignored ->
            "$host has %trunk but didn't open the line. Its call settings may not let your Groundwire node ring it."
        else ->
            "$host hasn't answered. This group's line lives on $host, which needs %trunk installed and running. " +
                "It may also be offline, or not let your Groundwire node ring it."
    }

@Composable
private fun PartyLineSection(
    controller: io.nisfeb.talon.call.CallController,
    repo: TlonChatRepo,
    flag: String,
    group: AdminGroup,
    me: String,
    contactMap: ContactMap,
) {
    val target = io.nisfeb.talon.call.PartyLineHost.roomForGroup(flag) ?: return
    val (host, roomName) = target
    val key = "$host/$roomName"

    val hosted by controller.rooms.collectAsState()
    val invited by controller.invites.collectAsState()
    val link by controller.listenLink.collectAsState()
    val scope = rememberCoroutineScope()

    val room = hosted[key]
    val invite = invited[key]
    val enabled = room != null || invite != null
    val listening = room?.listen ?: invite?.listen ?: false
    // The room's own server if it has one, otherwise the host ship's.
    // Showing "the host's" without saying *which* is useless — the
    // whole point of the setting is knowing where the audio goes.
    val shipSfu by controller.shipSfuBase.collectAsState()
    val customSfu = room?.sfuBase?.takeIf { it.isNotEmpty() }
        ?: invite?.sfuBase?.takeIf { it.isNotEmpty() }
    val sfuBase = customSfu ?: shipSfu.takeIf { it.isNotEmpty() }

    val mayEdit = me.isNotEmpty() &&
        (me == host || group.members.any { it.ship == me && it.isAdmin })

    var sfuOpen by remember(flag) { mutableStateOf(false) }
    var sfuBaseField by remember(flag) { mutableStateOf("") }
    var sfuGroupField by remember(flag) { mutableStateOf("talon") }
    var sfuKeyField by remember(flag) { mutableStateOf("") }

    SectionHeader("Party line")
    if (!mayEdit) {
        Text(
            if (enabled) "This group has a party line." else "This group has no party line.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        return
    }

    FeatureRow(
        label = "Party line",
        description = "A voice room for the whole group. Every channel joins the same one.",
        checked = enabled,
        onChange = { on ->
            scope.launch {
                // title/roster only matter when creating: the host may
                // never have hosted this line before.
                // Give the line a server when creating. The host may
                // be a ship that never runs Talon and so has no
                // sidecar of its own — without this its tickets fail
                // with "no sfu configured" and the line is unusable.
                controller.configureRoom(
                    host, roomName, open = on, listen = false,
                    sfu = if (on) io.nisfeb.talon.call.TrunkWire.defaultSfu(io.nisfeb.talon.call.buildCallDefaults) else null,
                    keepSfu = false,
                    title = group.title.orEmpty().ifEmpty { roomName },
                    members = group.members.map { it.ship },
                    admins = group.members.filter { it.isAdmin }.map { it.ship },
                )
            }
        },
    )

    // Switching on a line another ship hosts is a request to that
    // ship, and most ways it fails are silence. Say which.
    val asks by controller.lineAsks.collectAsState()
    val ask = asks[key]
    if (!enabled && ask != null) {
        Text(
            lineAskText(ask, host, group.members.size),
            style = MaterialTheme.typography.bodySmall,
            color = if (ask is io.nisfeb.talon.call.LineAsk.Asking) {
                MaterialTheme.colorScheme.onSurfaceVariant
            } else {
                MaterialTheme.colorScheme.error
            },
        )
    }

    if (!enabled) return

    FeatureRow(
        label = "Anyone with a link can listen",
        description = if (listening) {
            "People outside the group can listen with a link."
        } else {
            "Only group members can join."
        },
        checked = listening,
        onChange = { on ->
            scope.launch { controller.configureRoom(host, roomName, open = true, listen = on) }
        },
    )

    // The topic: what this line is about right now, rather than the
    // group's name. Members see it on the bar and listeners on the
    // listen page, so it is the one thing that tells someone what
    // they've walked into.
    var topicField by remember(flag, room?.title) { mutableStateOf(room?.title.orEmpty()) }
    Spacer(Modifier.height(8.dp))
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OutlinedTextField(
            value = topicField,
            onValueChange = { topicField = it },
            label = { Text("Topic") },
            singleLine = true,
            modifier = Modifier.weight(1f),
        )
        Button(
            enabled = topicField.isNotBlank() && topicField != room?.title,
            onClick = {
                scope.launch {
                    controller.configureRoom(
                        host, roomName, open = true, listen = listening,
                        title = topicField.trim(),
                    )
                }
            },
        ) { Text("Set") }
    }

    if (listening) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (link == null) {
                OutlinedButton(onClick = { scope.launch { controller.shareRoom(host, roomName) } }) {
                    Text("Create listen link")
                }
            } else {
                Text(
                    // The token is the credential; don't put it on screen.
                    link!!.url.substringBefore("&token="),
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    modifier = Modifier.weight(1f),
                )
                link?.url?.let { url -> io.nisfeb.talon.ui.CopyButton({ url }) }
                // Links expire, so there has to be a way to get
                // another one — the button used to vanish for good
                // after the first press.
                TextButton(onClick = {
                    scope.launch {
                        controller.clearListenLink()
                        controller.shareRoom(host, roomName)
                    }
                }) { Text("New") }
            }
        }
        Text(
            "A link expires on its own and can't be revoked early.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    // Whose sidecar the audio runs through. Groups that would rather
    // not route through the host ship's server can point at their own.
    Spacer(Modifier.height(8.dp))
    Row(
        modifier = Modifier.fillMaxWidth().clickable { sfuOpen = !sfuOpen },
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text("Server", style = MaterialTheme.typography.bodyMedium)
            Text(
                when {
                    sfuBase == null -> "None configured — party lines won't connect"
                    customSfu != null -> "$sfuBase · chosen by this group"
                    else -> "$sfuBase · the host node's"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
        Icon(
            if (sfuOpen) TalonIcons.ExpandLess else TalonIcons.ExpandMore,
            contentDescription = if (sfuOpen) "Hide server settings" else "Server settings",
        )
    }
    if (sfuOpen) {
        OutlinedTextField(
            value = sfuBaseField,
            onValueChange = { sfuBaseField = it },
            label = { Text("https://your-sidecar") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = sfuGroupField,
            onValueChange = { sfuGroupField = it },
            label = { Text("Galène group") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = sfuKeyField,
            onValueChange = { sfuKeyField = it },
            label = { Text("Shared secret") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                enabled = sfuBaseField.isNotBlank() && sfuKeyField.isNotBlank(),
                onClick = {
                    scope.launch {
                        controller.configureRoom(
                            host, roomName, open = true, listen = listening,
                            sfu = io.nisfeb.talon.call.SfuConfig(
                                sfuBaseField.trim().trimEnd('/'),
                                sfuGroupField.trim(),
                                sfuKeyField.trim(),
                            ),
                            keepSfu = false,
                        )
                        sfuKeyField = ""
                        sfuOpen = false
                    }
                },
            ) { Text("Use this server") }
            if (customSfu != null) {
                OutlinedButton(onClick = {
                    scope.launch {
                        controller.configureRoom(
                            host, roomName, open = true, listen = listening,
                            sfu = null, keepSfu = false,
                        )
                        sfuOpen = false
                    }
                }) { Text("Use the host's") }
            }
        }
    }

    // ───── Role gates + moderation (wire 5) ─────
    // Two surfaces share these controls. Hosting the room ourselves:
    // shown when it's bound to a group (roles come from the group
    // mirror). A line someone else hosts: any group admin may reach
    // the gates over ames (%get-access/%access), so show them
    // whenever the line exists — RoomAccessControls times out with
    // an honest message if the host's %trunk is too old to answer.
    // `wire` is our own ship's; without 5 locally the pokes nack.
    val wire by controller.wire.collectAsState()
    val roleSurface = when {
        room != null -> room.groupFlag
        invite != null -> flag
        else -> null
    }
    if (roleSurface != null && wire >= 5) {
        RoomAccessControls(controller, repo, host, roomName, roleSurface, contactMap)
    }
}

/**
 * Who may join and who may speak on a bound room, plus the ships an
 * admin has muted. Reads [io.nisfeb.talon.call.CallController.roomAccess]
 * (asking the host on first compose); every edit submits the full
 * desired role list, null meaning everyone. Wire 5.
 */
@Composable
private fun RoomAccessControls(
    controller: io.nisfeb.talon.call.CallController,
    repo: TlonChatRepo,
    host: String,
    roomName: String,
    groupFlag: String,
    contactMap: ContactMap,
) {
    val scope = rememberCoroutineScope()
    val key = "$host/$roomName"
    val accessMap by controller.roomAccess.collectAsState()
    val access = accessMap[key]
    val roleError by controller.roleError.collectAsState()

    // The host's word on the gates, asked once per room; the answer is
    // an %access-state fact that lands in controller.roomAccess.
    LaunchedEffect(key) { controller.getRoomAccess(host, roomName) }
    // No answer isn't an error state the wire reports: a wire-4 host
    // drops %get-access on the floor, and a deleted room is a silent
    // positive ack. The clock is the only honest signal.
    var timedOut by remember(key) { mutableStateOf(false) }
    LaunchedEffect(key) {
        kotlinx.coroutines.delay(8_000)
        timedOut = true
    }

    // Role id → display title, for the checkboxes. Ids go on the wire.
    // Null until read, and where it could not be: taken as "no roles",
    // the gate hid the roles it already had, and the next tap on it
    // sent an empty list over them.
    var roles by remember(groupFlag) {
        mutableStateOf<Map<String, String>?>(null)
    }
    LaunchedEffect(groupFlag) {
        roles = io.nisfeb.talon.util.runSuspendCatching { repo.fetchGroupRoles(groupFlag) }.getOrNull()
    }

    Spacer(Modifier.height(8.dp))
    roleError?.let { e ->
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                e,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.weight(1f),
                maxLines = 2,
            )
            TextButton(onClick = { controller.dismissRoleError() }) { Text("Dismiss") }
        }
    }

    // Never write a gate we haven't read: every edit submits BOTH
    // gates, so acting on a null `access` would silently reset the
    // other one to "everyone".
    if (access == null) {
        Text(
            if (timedOut) {
                "The line's host hasn't answered. Its calling app may be out of date."
            } else {
                "Asking the host who may join and speak…"
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        return
    }

    RoleGate(
        label = "Who can join",
        selected = access.joinRoles,
        roles = roles,
        onChange = { join ->
            scope.launch {
                controller.setRoomAccess(host, roomName, join, access.speakRoles)
            }
        },
    )
    RoleGate(
        label = "Who can speak",
        selected = access.speakRoles,
        roles = roles,
        onChange = { speak ->
            scope.launch {
                controller.setRoomAccess(host, roomName, access.joinRoles, speak)
            }
        },
    )

    val muted = access.muted
    if (muted.isNotEmpty()) {
        Spacer(Modifier.height(4.dp))
        Text("Muted on the line", style = MaterialTheme.typography.bodyMedium)
        for (ship in muted.sorted()) {
            ShipRow(
                ship = ship,
                contactMap = contactMap,
                trailing = {
                    OutlinedButton(onClick = {
                        scope.launch {
                            controller.moderateMember(host, roomName, ship, mute = false)
                        }
                    }) { Text("Unmute") }
                },
            )
        }
    }
}

/**
 * One gate: Everyone ⟷ only these roles, with the role checkboxes
 * shown while restricted. [selected] null means everyone — switching
 * to "Only these roles" starts from an empty list (admins and the
 * host always pass the gates regardless).
 */
@Composable
private fun RoleGate(
    label: String,
    selected: List<String>?,
    /** Null where the group's roles could not be read. */
    roles: Map<String, String>?,
    onChange: (List<String>?) -> Unit,
) {
    val everyone = selected == null
    Spacer(Modifier.height(4.dp))
    Text(label, style = MaterialTheme.typography.bodyMedium)
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        listOf(true to "Everyone", false to "Only these roles").forEach { (all, text) ->
            ChoiceButton(selected = everyone == all, onClick = { if (everyone != all) onChange(if (all) null else emptyList()) }) { Text(text) }
        }
    }
    if (selected != null) {
        if (roles == null) {
            Text(
                "The group's roles could not be read. Those already chosen are listed by their ids.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        } else if (roles.isEmpty()) {
            Text(
                "This group has no roles — only admins pass this gate.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        val shown = roles ?: selected.associateWith { it }
        for ((id, title) in shown.toList().sortedBy { it.second.lowercase() }) {
            val checked = id in selected
            Row(
                modifier = Modifier.fillMaxWidth()
                    .clickable {
                        onChange(if (checked) selected - id else selected + id)
                    },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                androidx.compose.material3.Checkbox(
                    checked = checked,
                    onCheckedChange = { on ->
                        onChange(if (on) selected + id else selected - id)
                    },
                )
                Text(title, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@Composable
private fun FeatureRow(
    label: String,
    description: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            Text(
                description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun ShipRow(
    ship: String,
    contactMap: ContactMap,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Avatar(
            label = contactMap.displayName(ship),
            url = contactMap.avatar(ship),
            colorHex = contactMap.shipColor(ship),
            size = 32.dp,
        )
        Column(Modifier.weight(1f)) {
            contactMap.nickname(ship)?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontWeight = FontWeight.Medium,
                    ),
                )
                Text(
                    contactMap.handle(ship),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } ?: Text(contactMap.handle(ship), style = MaterialTheme.typography.bodyMedium)
        }
        trailing?.invoke()
    }
}

private fun channelKindLabel(kind: String) = when (kind) {
    "chat" -> "Chat"
    "heap" -> "Gallery"
    "diary" -> "Notebook"
    else -> kind
}

/**
 * One channel's settings, for an admin: its title and description, who
 * may post, who may read, and taking it out of the group. Each change is
 * sent on its own and confirmed by the ship; a refusal is said here.
 */
@Composable
private fun ChannelSettingsDialog(
    repo: TlonChatRepo,
    flag: String,
    c: AdminChannel,
    roles: Map<String, String>,
    onDismiss: () -> Unit,
    onChanged: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<io.nisfeb.talon.util.Problem?>(null) }
    var title by remember(c.nest, c.title) { mutableStateOf(c.title) }
    var description by remember(c.nest, c.description) { mutableStateOf(c.description) }
    var readers by remember(c.nest, c.readers) { mutableStateOf(c.readers) }
    // Null until the ship says. Posting is offered only once it has said
    // which roles: an empty list would read as everyone.
    val notebook = c.kind == "notes"
    var writers by remember(c.nest) { mutableStateOf<TlonChatRepo.ChannelWriters?>(null) }
    LaunchedEffect(c.nest) { if (!notebook) writers = repo.fetchChannelWriters(c.nest) }
    var confirmDelete by remember { mutableStateOf(false) }
    fun act(block: suspend () -> Unit, after: () -> Unit = {}) {
        scope.launch {
            busy = true
            note = null
            runCatching { block() }
                .onSuccess { after(); onChanged() }
                .onFailure { note = io.nisfeb.talon.util.problemOf("Your Groundwire node did not take it", it) }
            busy = false
        }
    }
    TalonDialog(
        onDismissRequest = onDismiss,
        title = c.title.ifBlank { "Channel" },
        confirm = DialogAction("Done") { onDismiss() },
        cancel = null,
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = title, onValueChange = { title = it }, enabled = !busy && c.editable, singleLine = true,
                    label = { Text("Title") }, modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = description, onValueChange = { description = it }, enabled = !busy && c.editable,
                    label = { Text("Description") }, modifier = Modifier.fillMaxWidth(),
                )
                if (!c.editable) {
                    Text(
                        "The group's record of this channel is incomplete, so its title can't be changed here.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else if (title.trim() != c.title || description.trim() != c.description) {
                    TextButton(
                        enabled = !busy && title.isNotBlank(),
                        onClick = { act({ repo.editChannel(flag, c, title.trim(), description.trim()) }) },
                    ) { Text("Save title and description") }
                }
                HorizontalDivider()
                Text("Who can post", style = MaterialTheme.typography.titleSmall)
                // %notes makes everyone who joins a notebook an editor, and a
                // group notebook takes its readers from the group.
                if (notebook) Text("In a notebook, everyone who can read it can also write in it.", style = MaterialTheme.typography.bodySmall)
                else when (val w = writers) {
                    null -> Text("Asking your Groundwire node…", style = MaterialTheme.typography.bodySmall)
                    TlonChatRepo.ChannelWriters.NotJoined -> Text(
                        "Your Groundwire node hasn't joined this channel, so it can't say who can post. Join it on this node to change this.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                    is TlonChatRepo.ChannelWriters.NoAnswer -> Text(
                        "Your Groundwire node didn't say who can post (${w.why}). Close this and open it again to retry.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                    is TlonChatRepo.ChannelWriters.Roles -> Audience("post", roles, w.ids, busy) { now ->
                        act({ repo.setChannelWriters(c.nest, w.ids, now) }, after = { writers = TlonChatRepo.ChannelWriters.Roles(now) })
                    }
                }
                HorizontalDivider()
                Text("Who can read", style = MaterialTheme.typography.titleSmall)
                Audience("read", roles, readers, busy) { now ->
                    val was = readers
                    act({ repo.setChannelReaders(flag, c.nest, was, now) }, after = { readers = now })
                }
                HorizontalDivider()
                TextButton(enabled = !busy, onClick = { confirmDelete = true }) {
                    Text("Delete channel", color = MaterialTheme.colorScheme.error)
                }
                note?.let { io.nisfeb.talon.ui.ProblemLine(it) }
            }
        },
    )
    if (confirmDelete) {
        TalonDialog(
            onDismissRequest = { confirmDelete = false },
            title = "Delete ${c.title.ifBlank { "this channel" }}?",
            confirm = null,
            danger = DialogAction("Delete") {
                    confirmDelete = false
                    act({ repo.deleteChannel(flag, c.nest) }, after = onDismiss)
                },
            text = { Text("It leaves the group for every member.") },
        )
    }
}

/**
 * Everyone in the group, or only the roles picked. No roles picked is
 * how the ship says everyone, so the last role cannot be unticked: the
 * switch turns everyone back on instead.
 */
@Composable
private fun Audience(verb: String, roles: Map<String, String>, current: Set<String>, busy: Boolean, onChange: (Set<String>) -> Unit) {
    // The whole row is the switch, read out with its words.
    val everyoneEnabled = !busy && (current.isNotEmpty() || roles.isNotEmpty())
    Row(
        modifier = Modifier.fillMaxWidth().toggleable(
            value = current.isEmpty(),
            enabled = everyoneEnabled,
            role = Role.Switch,
            onValueChange = { everyone ->
                onChange(if (everyone) emptySet() else setOf(if ("admin" in roles) "admin" else roles.keys.sorted().first()))
            },
        ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("Everyone in the group can $verb", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Switch(checked = current.isEmpty(), onCheckedChange = null, enabled = everyoneEnabled)
    }
    if (current.isNotEmpty()) {
        (roles.keys + current).sorted().forEach { id ->
            val enabled = !busy && !(id in current && current.size == 1)
            Row(
                modifier = Modifier.fillMaxWidth().toggleable(
                    value = id in current,
                    enabled = enabled,
                    role = Role.Checkbox,
                    onValueChange = { on -> onChange(if (on) current + id else current - id) },
                ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                androidx.compose.material3.Checkbox(checked = id in current, onCheckedChange = null, enabled = enabled)
                Text(roles[id] ?: id, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

/**
 * Disappearing messages, for the group's host: every message in the
 * channels it hosts is deleted for everyone once it is older than the
 * time picked. See [io.nisfeb.talon.urbit.Disappearing].
 */
@Composable
private fun DisappearingSection(
    repo: TlonChatRepo,
    group: AdminGroup,
    onChanged: () -> Unit,
    onReportError: (io.nisfeb.talon.util.Problem) -> Unit,
) {
    val d = io.nisfeb.talon.urbit.Disappearing
    val scope = rememberCoroutineScope()
    var state by remember(group.flag) { mutableStateOf<TlonChatRepo.DisappearingState?>(null) }
    var readFailed by remember(group.flag) { mutableStateOf<io.nisfeb.talon.util.Problem?>(null) }
    // All of it the group's: a choice waiting to be confirmed never carries to another group.
    var reads by remember(group.flag) { mutableStateOf(0) }
    var busy by remember(group.flag) { mutableStateOf(false) }
    var confirming by remember(group.flag) { mutableStateOf<Long?>(null) }
    var custom by remember(group.flag) { mutableStateOf(false) }

    LaunchedEffect(group.flag, reads) {
        runCatching { repo.disappearingState(group) }
            .onSuccess { state = it; readFailed = null }
            .onFailure { readFailed = io.nisfeb.talon.util.problemOf("Couldn't read disappearing messages", it) }
    }

    // The write runs on the repo's scope; this one only waits to show it.
    fun set(seconds: Long?) {
        busy = true
        scope.launch {
            runCatching { repo.setDisappearing(group, seconds) }
                .onSuccess { state = it; custom = false; onChanged() }
                .onFailure { onReportError(io.nisfeb.talon.util.problemOf("Couldn't change disappearing messages", it)); reads++ }
            busy = false
        }
    }

    SectionHeader("Disappearing messages")
    val h = state?.hooks
    val nests = state?.nests.orEmpty()
    val flag = group.flag
    val failed = readFailed
    when {
        failed != null -> {
            io.nisfeb.talon.ui.ProblemLine(failed)
            TextButton(onClick = { reads++ }) { Text("Try again") }
        }
        h == null -> Text("Reading…", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        nests.isEmpty() -> Text(
            "Your Groundwire node hosts none of this group's chats or galleries, so there is nothing here it can delete.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        else -> {
            val now = nests.map { h.delayOn(it, flag) }.distinct()
            // Half on is never shown as off: it may still be deleting.
            val unfinished = nests.any { h.unfinished(it, flag) }
            val mixed = now.size > 1 || unfinished
            val current = now.singleOrNull().takeUnless { unfinished }
            Text(
                "Deletes every message, for everyone, once it is older than the time you pick. " +
                    "Members' notifications and their nodes' logs can keep copies.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (unfinished) {
                Text(
                    "Disappearing messages are only partly set up here, so messages may still be deleted. " +
                        "Pick a time, or Off, to finish.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            } else if (mixed) {
                Text(
                    "The channels differ. Pick a time to set them all.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            fun pick(seconds: Long?) {
                custom = false
                when {
                    !mixed && seconds == current -> {}
                    seconds == null -> set(null)
                    else -> confirming = seconds
                }
            }
            for (o in listOf<Long?>(null) + d.CHOICES) {
                DelayChoice(o?.let(d::label) ?: "Off", selected = !mixed && !custom && current == o, enabled = !busy) { pick(o) }
            }
            val isCustom = !mixed && current != null && current !in d.CHOICES
            DelayChoice(
                if (isCustom) "Custom (${d.label(current!!)})" else "Custom",
                selected = custom || isCustom,
                enabled = !busy,
            ) { custom = true }
            if (custom) CustomDelay(busy, onSet = ::pick)
            val missed = group.channels.filter { it.nest !in nests }
            if (missed.isNotEmpty()) {
                Text(
                    "Not covered: ${missed.joinToString(", ") { it.title.ifBlank { it.nest.substringAfterLast('/') } }}. " +
                        "Your Groundwire node can only delete in chats and galleries it hosts for this group.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }

    confirming?.let { seconds ->
        TalonDialog(
            onDismissRequest = { confirming = null },
            title = "Delete messages in ${group.title?.takeIf { it.isNotBlank() } ?: group.flag} after ${d.label(seconds)}?",
            confirm = null,
            danger = DialogAction(if (state?.let { st -> st.nests.any { st.hooks.delayOn(it, group.flag) != null } } == true) "Change" else "Turn on") { confirming = null; set(seconds) },
            text = {
                Text(
                    "Every message in this group's channels, from every member, is deleted for everyone once it is " +
                        "${d.label(seconds)} old. Messages already older than that are deleted now. " +
                        "Members' notifications and their nodes' logs can still hold copies.",
                )
            },
        )
    }
}

@Composable
private fun DelayChoice(label: String, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth()
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        androidx.compose.material3.RadioButton(selected = selected, onClick = null, enabled = enabled)
        Text(label, style = MaterialTheme.typography.bodyMedium)
    }
}

/** A time of the admin's own: a number and a unit, up to a year. */
@Composable
private fun CustomDelay(busy: Boolean, onSet: (Long) -> Unit) {
    val d = io.nisfeb.talon.urbit.Disappearing
    var amount by remember { mutableStateOf("") }
    var unit by remember { mutableStateOf(d.DAY) }
    val seconds = amount.toLongOrNull()?.takeIf { it > 0 }?.let { it * unit }?.takeIf { it <= d.MAX_SECONDS }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedTextField(
            value = amount,
            onValueChange = { amount = it.filter(Char::isDigit).take(4) },
            label = { Text("How many") },
            singleLine = true,
            modifier = Modifier.weight(1f),
        )
        Button(enabled = seconds != null && !busy, onClick = { seconds?.let(onSet) }) { Text("Set") }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for ((name, s) in listOf("minutes" to d.MINUTE, "hours" to d.HOUR, "days" to d.DAY, "weeks" to d.WEEK)) {
            io.nisfeb.talon.ui.FilterChip(selected = unit == s, onClick = { unit = s }, label = { Text(name) })
        }
    }
    if (amount.isNotEmpty() && seconds == null) {
        Text("Up to a year.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    }
}

@Composable
private fun SectionHeader(label: String) {
    Text(
        label,
        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MemberRow(
    member: AdminMember,
    contactMap: ContactMap,
    /**
     * Opens the member's actions (make admin, kick, ban), or null where
     * this ship may do none of them. Behind a long-press alone, nobody
     * found them: there was "no way to make someone an admin".
     */
    onManage: (() -> Unit)?,
) {
    val nickname = contactMap.nickname(member.ship)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickableWithSecondary(onClick = { onManage?.invoke() }, onLongClick = { onManage?.invoke() })
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Avatar(
            label = contactMap.displayName(member.ship),
            url = contactMap.avatar(member.ship),
            colorHex = contactMap.shipColor(member.ship),
            size = 32.dp,
        )
        Column(Modifier.weight(1f)) {
            if (!nickname.isNullOrBlank()) {
                Text(
                    nickname,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontWeight = FontWeight.Medium,
                    ),
                )
                Text(
                    contactMap.handle(member.ship),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Text(
                    contactMap.handle(member.ship),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        // Admin badge + other sects rendered as chips.
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            for (s in member.sects) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = if (s == "admin") MaterialTheme.colorScheme.primaryContainer
                    else MaterialTheme.colorScheme.surfaceVariant,
                ) {
                    Text(
                        s,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontWeight = FontWeight.SemiBold,
                        ),
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
            }
        }
        if (onManage != null) {
            io.nisfeb.talon.ui.IconButton(tip = "Manage ${contactMap.displayName(member.ship)}", onClick = onManage, modifier = Modifier.size(32.dp)) {
                androidx.compose.material3.Icon(
                    androidx.compose.material.icons.Icons.Filled.MoreVert,
                    contentDescription = "Manage ${contactMap.displayName(member.ship)}",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
