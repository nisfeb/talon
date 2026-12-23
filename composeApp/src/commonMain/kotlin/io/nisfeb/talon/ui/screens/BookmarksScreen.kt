package io.nisfeb.talon.ui.screens
import io.nisfeb.talon.ui.OutlinedTextField
import io.nisfeb.talon.util.formatMonthDayClock

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import io.nisfeb.talon.ui.combinedClickableWithSecondary
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import io.nisfeb.talon.ui.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import io.nisfeb.talon.ui.ModalBottomSheet
import androidx.compose.material3.Text
import io.nisfeb.talon.ui.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.nisfeb.talon.data.AppDatabase
import io.nisfeb.talon.data.BookmarkFolderEntity
import io.nisfeb.talon.data.BookmarkedMessage
import io.nisfeb.talon.ui.Avatar
import io.nisfeb.talon.ui.ContactMap
import io.nisfeb.talon.urbit.StoryCache
import io.nisfeb.talon.urbit.TlonChatRepo

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun BookmarksScreen(
    db: AppDatabase,
    repo: TlonChatRepo,
    onOpenConversation: (whom: String, postId: String?) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.windowInsetsPadding(WindowInsets.safeDrawing)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            io.nisfeb.talon.ui.NavIcon(onBack = onBack)
            Text(
                "Bookmarks",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                modifier = Modifier.padding(start = 4.dp),
            )
        }
        HorizontalDivider()
        BookmarksList(
            db = db,
            repo = repo,
            onOpenConversation = onOpenConversation,
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun FolderChipWithMenu(
    folder: BookmarkFolderEntity,
    selected: Boolean,
    onClick: () -> Unit,
    onLongPress: () -> Unit,
) {
    // FilterChip has no long-press hook, and its own click takes the
    // press before anything around it: wrapped in a long-press Row, a
    // phone never reached the folder menu (right-click still did). A
    // layer on top of the chip takes the tap, the long press and the
    // right-click instead.
    Box {
        FilterChip(
            selected = selected,
            onClick = onClick,
            label = { Text(folder.name) },
        )
        Box(
            Modifier
                .matchParentSize()
                .clip(FilterChipDefaults.shape)
                .combinedClickableWithSecondary(onClick = onClick, onLongClick = onLongPress),
        )
    }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
internal fun AssignToFoldersSheet(
    target: BookmarkedMessage,
    allFolders: List<BookmarkFolderEntity>,
    currentlyIn: Set<Long>,
    onDismiss: () -> Unit,
    onToggle: (BookmarkFolderEntity, Boolean) -> Unit,
    onCreateNew: (String) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState()
    var newName by remember { mutableStateOf("") }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
                .windowInsetsPadding(WindowInsets.navigationBars),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("Add to folder", style = MaterialTheme.typography.titleMedium)
            if (allFolders.isEmpty()) {
                Text(
                    "No folders yet. Create one below.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            allFolders.forEach { f ->
                val isIn = f.id in currentlyIn
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onToggle(f, !isIn) }
                        .padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Checkbox(checked = isIn, onCheckedChange = { onToggle(f, it) })
                    Text(f.name, style = MaterialTheme.typography.bodyLarge)
                }
            }
            HorizontalDivider()
            Text("New folder", style = MaterialTheme.typography.labelMedium)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = newName,
                    onValueChange = { newName = it },
                    placeholder = { Text("Folder name") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = {
                        if (newName.isNotBlank()) {
                            onCreateNew(newName)
                            newName = ""
                        }
                    },
                    enabled = newName.isNotBlank(),
                ) { Text("Create + add") }
            }
        }
    }
}

@Composable
internal fun FolderNameDialog(
    initial: String,
    title: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var name by remember(initial) { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                singleLine = true,
                placeholder = { Text("Folder name") },
            )
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(name) },
                enabled = name.isNotBlank(),
            ) { Text("Save") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun BookmarkRow(
    b: BookmarkedMessage,
    contactMap: ContactMap,
    onClick: () -> Unit,
    onAssignToFolder: () -> Unit,
) {
    val authorBlocked = io.nisfeb.talon.ui.isBlockedAuthor(b.author)
    var revealed by remember(b.id) { mutableStateOf(false) }
    val masked = authorBlocked && !revealed
    val fullBody = remember(b.id, b.contentJson) {
        StoryCache.textFor(b.id, b.contentJson)
    }
    val body = remember(fullBody) { fullBody.replace('\n', ' ') }
    val title = remember(b.whom, contactMap) { contactMap.conversationLabel(b.whom) }
    val authorLabel = remember(b.author, contactMap) { contactMap.displayName(b.author) }
    val sentStamp = remember(b.sentMs) { formatMonthDayClock(b.sentMs) }
    val avatar = remember(b.whom, contactMap) { contactMap.conversationAvatar(b.whom) }
    val clipboard = LocalClipboardManager.current
    var menuOpen by remember(b.id, b.whom) { mutableStateOf(false) }

    Box(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .combinedClickableWithSecondary(
                    onClick = onClick,
                    onLongClick = { menuOpen = true },
                )
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Avatar(
                label = if (masked) "?" else title,
                url = if (masked) null else avatar,
                // The author's colour on a masked row would unmask them.
                colorHex = if (masked) null else contactMap.conversationColor(b.whom),
                size = 40.dp,
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                )
                if (masked) {
                    io.nisfeb.talon.ui.BlockedContentNotice(
                        kind = io.nisfeb.talon.ui.BlockedContentKind.Message,
                        onShow = { revealed = true },
                    )
                } else {
                    Text(
                        "$authorLabel · $sentStamp",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        body,
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 3,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    )
                    if (authorBlocked) {
                        io.nisfeb.talon.ui.HideBlockedButton(onHide = { revealed = false })
                    }
                }
            }
        }
        DropdownMenu(
            expanded = menuOpen,
            onDismissRequest = { menuOpen = false },
        ) {
            DropdownMenuItem(
                text = { Text("Copy text") },
                enabled = !masked && fullBody.isNotEmpty(),
                onClick = {
                    clipboard.setText(AnnotatedString(fullBody))
                    menuOpen = false
                },
            )
            DropdownMenuItem(
                text = { Text("Add to folder…") },
                onClick = {
                    menuOpen = false
                    onAssignToFolder()
                },
            )
        }
    }
}

