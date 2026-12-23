package io.nisfeb.talon.ui.screens

import androidx.compose.ui.platform.testTag
import androidx.compose.material3.Surface
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import io.nisfeb.talon.ui.OutlinedTextField
import io.nisfeb.talon.ui.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.nisfeb.talon.ui.Avatar
import io.nisfeb.talon.urbit.TlonChatRepo
import kotlinx.coroutines.launch

@Composable
fun GroupAdminListScreen(
    repo: TlonChatRepo,
    onBack: () -> Unit,
    onOpenGroup: (flag: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val cached by repo.adminGroupsFlow.collectAsState()
    val groups = cached ?: emptyList()
    var refreshing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<Throwable?>(null) }
    // Nothing loaded yet and nothing gone wrong: a failed first load is
    // an error to show, not a spinner to leave running.
    val loading = cached == null && error == null
    var newGroupOpen by remember { mutableStateOf(false) }
    var creating by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    suspend fun refresh(force: Boolean) {
        refreshing = true
        error = null
        runCatching { repo.refreshAdminGroups(force = force) }.onFailure { error = it }
        refreshing = false
    }
    LaunchedEffect(Unit) { refresh(force = false) }

    Column(modifier = modifier.windowInsetsPadding(WindowInsets.safeDrawing)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            io.nisfeb.talon.ui.NavIcon(onBack = onBack)
            Text(
                "Moderation",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                modifier = Modifier.padding(start = 4.dp).weight(1f),
            )
            if (refreshing && !loading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp).padding(end = 8.dp),
                    strokeWidth = 2.dp,
                )
            }
            io.nisfeb.talon.ui.IconButton(tip = "New group", enabled = !creating,
                onClick = { newGroupOpen = true },
            ) {
                Icon(Icons.Filled.Add, contentDescription = "New group")
            }
            io.nisfeb.talon.ui.IconButton(tip = "Refresh", enabled = !refreshing,
                onClick = { scope.launch { refresh(force = true) } },
            ) {
                Icon(Icons.Filled.Refresh, contentDescription = "Refresh")
            }
        }
        HorizontalDivider()
        when {
            loading -> Row(
                modifier = Modifier.fillMaxWidth().padding(24.dp),
                horizontalArrangement = Arrangement.Center,
            ) { CircularProgressIndicator() }

            // Full-screen error only when the cache has nothing to show;
            // a failed refresh over a populated list becomes a banner.
            error != null && groups.isEmpty() -> io.nisfeb.talon.ui.ErrorCard(
                io.nisfeb.talon.util.problemOf("Couldn't load groups", error!!),
                Modifier.padding(16.dp),
                onRetry = { scope.launch { refresh(force = true) } },
            )

            // The one add, when there is nothing else: the + above is it otherwise.
            groups.isEmpty() -> Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    "You don't run any groups yet. Start one",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                io.nisfeb.talon.ui.Button(enabled = !creating, onClick = { newGroupOpen = true }) { Text("Start a group") }
            }

            else -> Column {
                Text(
                    "Groups you run. What needs an answer is at the top.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
                error?.let {
                    io.nisfeb.talon.ui.ErrorCard(
                        io.nisfeb.talon.util.problemOf("Couldn't refresh", it),
                        Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                        onRetry = { scope.launch { refresh(force = true) } },
                    )
                }
                val ordered = io.nisfeb.talon.urbit.waitingFirst(groups)
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp).testTag("admin-groups"),
                ) {
                LazyColumn {
                items(items = ordered, key = { it.flag }) { g ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpenGroup(g.flag) }
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        val isHexTint = g.image?.startsWith("#") == true
                        Avatar(
                            label = g.title ?: g.flag,
                            url = if (isHexTint) null else g.image,
                            colorHex = if (isHexTint) g.image else null,
                            size = 40.dp,
                        )
                        Column(Modifier.weight(1f)) {
                            Text(
                                g.title ?: g.flag,
                                color = MaterialTheme.colorScheme.onSurface,
                                style = MaterialTheme.typography.bodyLarge.copy(
                                    fontWeight = FontWeight.SemiBold,
                                ),
                            )
                            Text(
                                io.nisfeb.talon.urbit.moderationLine(g) + " · ${g.members.size} member${if (g.members.size == 1) "" else "s"}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (g.pendingShips.isNotEmpty()) {
                            io.nisfeb.talon.ui.NavBadgeMark(io.nisfeb.talon.ui.NavBadge(g.pendingShips.size))
                        } else {
                            Icon(
                                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    if (g !== ordered.last()) HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                }
                }
                }
            }
        }
    }

    if (newGroupOpen) {
        var title by remember { mutableStateOf("") }
        var description by remember { mutableStateOf("") }
        var shortName by remember { mutableStateOf("") }
        // Dialog-local: the screen-level `error` renders behind the
        // dialog where the user can't see it.
        var dialogError by remember { mutableStateOf<io.nisfeb.talon.util.Problem?>(null) }
        AlertDialog(
            onDismissRequest = { if (!creating) newGroupOpen = false },
            title = { Text("New group") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = title,
                        onValueChange = { title = it },
                        label = { Text("Title") },
                        singleLine = true,
                        enabled = !creating,
                    )
                    OutlinedTextField(
                        value = description,
                        onValueChange = { description = it },
                        label = { Text("Description (optional)") },
                        enabled = !creating,
                    )
                    io.nisfeb.talon.ui.ShortNameField(shortName, { shortName = it }, "${repo.ownShip}/", enabled = !creating)
                    if (creating) {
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
                    dialogError?.let { io.nisfeb.talon.ui.ProblemLine(it) }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = title.trim().isNotEmpty() && !creating && io.nisfeb.talon.urbit.shortNameProblem(shortName) == null,
                    onClick = {
                        creating = true
                        dialogError = null
                        scope.launch {
                            repo.shortNameTaken(shortName)?.let { id ->
                                creating = false
                                dialogError = io.nisfeb.talon.util.Problem("$id is already one of your groups. Choose another short name.")
                                return@launch
                            }
                            runCatching {
                                repo.createGroup(title.trim(), description.trim(), shortName)
                            }.onSuccess { flag ->
                                newGroupOpen = false
                                creating = false
                                // Refresh the admin list so the new group
                                // appears, then open it for editing.
                                runCatching { repo.refreshAdminGroups(force = true) }
                                onOpenGroup(flag)
                            }.onFailure {
                                creating = false
                                dialogError = io.nisfeb.talon.util.problemOf("Couldn't create the group", it)
                            }
                        }
                    },
                ) { Text("Create") }
            },
            dismissButton = {
                TextButton(
                    enabled = !creating,
                    onClick = { newGroupOpen = false },
                ) { Text("Cancel") }
            },
        )
    }
}
