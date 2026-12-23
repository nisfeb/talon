package io.nisfeb.talon.ui.screens
import io.nisfeb.talon.ui.OutlinedTextField
import io.nisfeb.talon.ui.theme.accentInk
import io.nisfeb.talon.util.formatMonthDayYear

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import io.nisfeb.talon.ui.sendOnEnter
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import io.nisfeb.talon.ui.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.nisfeb.talon.data.AppDatabase
import io.nisfeb.talon.ui.Avatar
import io.nisfeb.talon.ui.StoryRenderer
import io.nisfeb.talon.urbit.StoryCache
import io.nisfeb.talon.urbit.TlonChatRepo
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * Detail view for one %heap (gallery) post. Shows the item at full
 * width, author row, and a threaded comment list.
 */
@Composable
fun GalleryPostScreen(
    db: AppDatabase,
    repo: TlonChatRepo,
    http: io.ktor.client.HttpClient,
    ourPatp: String,
    whom: String,
    postId: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    // The post as rows keep it: a notification's id is dotted.
    val anchorId = remember(whom, postId) { io.nisfeb.talon.urbit.keptPostId(whom, postId) }

    // Keep this channel "focused" while the post overlay is open. Opening a
    // post unmounts GalleryGridScreen (App.kt routes grid/post/compose as
    // mutually-exclusive branches), so its onDispose clears openWhom. Without
    // this, openWhom goes null while you view a post: the %activity
    // focus-override stops suppressing unread re-bumps for this channel, and
    // navigating straight to another channel never fires this channel's
    // markRead — so the badge sticks until you back all the way out.
    // Comments are this post's thread: reading them here reads the
    // thread, locally and on the ship, the way the thread list does.
    DisposableEffect(whom, anchorId) {
        repo.setOpenThread(whom, anchorId)
        onDispose { repo.setOpenThread(null, null) }
    }

    DisposableEffect(whom) {
        repo.setOpenChat(whom)
        onDispose { repo.setOpenChat(null) }
    }

    // Suppress Room's invalidation-tracker re-emissions on unrelated
    // messages-table writes — without this the post body and replies
    // re-collect every time any other channel's SSE event lands.
    val post by remember(whom, anchorId) {
        db.messages().streamOne(whom, anchorId).distinctUntilChanged()
    }.collectAsState(initial = null)

    val replies by remember(whom, anchorId) {
        db.messages().streamReplies(whom, anchorId).distinctUntilChanged()
    }.collectAsState(initial = emptyList())

    val contactMap by io.nisfeb.talon.ui.rememberContactMap(db)

    var replyText by remember(anchorId) { mutableStateOf(TextFieldValue()) }
    var sending by remember(anchorId) { mutableStateOf(false) }
    var actionError by remember(anchorId) { mutableStateOf<String?>(null) }
    // Deleted from another client while open: there is nothing left
    // to comment on, so leave rather than post into a tombstone.
    LaunchedEffect(post?.isDeleted) {
        if (post?.isDeleted == true) onBack()
    }
    var menuOpen by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val isOurs = post?.author == ourPatp
    /** False only while we're still waiting for the row to show up. */
    var settled by remember(anchorId) { mutableStateOf(false) }
    LaunchedEffect(anchorId, post) {
        // Long enough for a sync on a slow ship, short enough that a
        // deleted post does not read as a hang. As NotebookPostScreen.
        if (post == null) kotlinx.coroutines.delay(6_000)
        settled = true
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
                "Post",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                modifier = Modifier.padding(start = 4.dp).weight(1f),
            )
            if (isOurs) {
                androidx.compose.foundation.layout.Box {
                    io.nisfeb.talon.ui.IconButton(tip = "More", onClick = { menuOpen = true }) {
                        Icon(Icons.Filled.MoreVert, contentDescription = "More")
                    }
                    DropdownMenu(
                        expanded = menuOpen,
                        onDismissRequest = { menuOpen = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text("Delete") },
                            onClick = {
                                menuOpen = false
                                confirmDelete = true
                            },
                        )
                    }
                }
            }
        }
        HorizontalDivider()

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // As the notebook's post: a bounded spinner, then say the post
            // is gone. A blank body with a live comment box read as broken.
            val p = post
            if (p == null) {
                androidx.compose.foundation.layout.Box(
                    Modifier.fillMaxWidth().padding(top = 48.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    if (!settled) {
                        androidx.compose.material3.CircularProgressIndicator()
                    } else {
                        Text(
                            "This post isn't here — it may have been deleted.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                return@Column
            }
            val postBlocked = io.nisfeb.talon.ui.isBlockedAuthor(p.author)
            var postRevealed by remember(p.id) { mutableStateOf(false) }
            if (postBlocked && !postRevealed) {
                io.nisfeb.talon.ui.BlockedContentNotice(
                    kind = io.nisfeb.talon.ui.BlockedContentKind.Post,
                    onShow = { postRevealed = true },
                )
            } else {
                val parts = remember(p.id, p.contentJson) {
                    StoryCache.partsFor(p.id, p.contentJson)
                }
                StoryRenderer(parts = parts, modifier = Modifier.fillMaxWidth())
                // Same fallback as the grid tile: a post with no preview of
                // its own gets chat's client-side card.
                val uriHandler = androidx.compose.ui.platform.LocalUriHandler.current
                io.nisfeb.talon.ui.galleryPreviewUrl(parts)?.let { url ->
                    io.nisfeb.talon.ui.LinkPreviewCard(
                        url = url,
                        http = http,
                        onOpen = { uriHandler.openUri(it) },
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Avatar(
                        label = contactMap.displayName(p.author),
                        url = contactMap.avatar(p.author),
                        colorHex = contactMap.shipColor(p.author),
                        size = 28.dp,
                    )
                    Text(
                        contactMap.displayName(p.author),
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontWeight = FontWeight.Medium,
                        ),
                    )
                    Text(
                        formatDate(p.sentMs),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (postBlocked) io.nisfeb.talon.ui.HideBlockedButton(onHide = { postRevealed = false })
            }

            HorizontalDivider()
            Text(
                if (replies.isEmpty()) "No comments yet" else "Comments · ${replies.size}",
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
            )
            for (r in replies) {
                androidx.compose.runtime.key(r.id) {
                val replyBlocked = io.nisfeb.talon.ui.isBlockedAuthor(r.author)
                var replyRevealed by remember(r.id) { mutableStateOf(false) }
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(8.dp),
                    tonalElevation = 1.dp,
                ) {
                    if (replyBlocked && !replyRevealed) {
                        io.nisfeb.talon.ui.BlockedContentNotice(
                            kind = io.nisfeb.talon.ui.BlockedContentKind.Message,
                            onShow = { replyRevealed = true },
                            modifier = Modifier.padding(12.dp),
                        )
                    } else {
                        Column(Modifier.padding(12.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Avatar(
                                    label = contactMap.displayName(r.author),
                                    url = contactMap.avatar(r.author),
                                    colorHex = contactMap.shipColor(r.author),
                                    size = 24.dp,
                                )
                                Text(
                                    contactMap.displayName(r.author),
                                    style = MaterialTheme.typography.labelMedium.copy(
                                        fontWeight = FontWeight.Medium,
                                    ),
                                )
                                Text(
                                    formatDate(r.sentMs),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                // As threads show it: a refused comment otherwise looked posted.
                                if (r.status == "pending") SendingIcon()
                            }
                            Spacer(Modifier.height(6.dp))
                            val rParts = remember(r.id, r.contentJson) {
                                StoryCache.partsFor(r.id, r.contentJson)
                            }
                            StoryRenderer(parts = rParts)
                            SendStateNote(r.status)
                            if (replyBlocked) io.nisfeb.talon.ui.HideBlockedButton(onHide = { replyRevealed = false })
                        }
                    }
                }
                }
            }
        }

        HorizontalDivider()
        actionError?.let {
            Text(
                it,
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Send accent. Theme primary already carries the user's
            // chosen accent (per App.kt's TalonTheme override).
            val sendAccent = MaterialTheme.accentInk
            val canComment = replyText.text.isNotBlank() && !sending && post != null
            val sendComment: () -> Unit = {
                val text = replyText.text.trim()
                replyText = TextFieldValue()
                actionError = null
                sending = true
                scope.launch {
                    // A failed send restores the text — swallowing a
                    // typed comment is the one unforgivable outcome.
                    runCatching { repo.reply(whom, anchorId, text) }
                        .onFailure {
                            replyText = TextFieldValue(text, TextRange(text.length))
                            actionError = "Couldn't send — check your connection."
                        }
                    sending = false
                }
            }
            OutlinedTextField(
                value = replyText,
                onValueChange = { replyText = it },
                placeholder = { Text("Write a comment") },
                modifier = Modifier.weight(1f).sendOnEnter(replyText, { replyText = it }, canComment, sendComment),
                // No post to comment on while its row is missing.
                enabled = post != null,
                // Read-only, not disabled, while it sends: a disabled box
                // lets go of the cursor, and Enter's next comment needs it.
                readOnly = sending,
            )
            io.nisfeb.talon.ui.IconButton(tip = "Send", enabled = canComment, onClick = sendComment) {
                Icon(
                    Icons.AutoMirrored.Filled.Send,
                    contentDescription = "Send",
                    tint = if (replyText.text.isNotBlank() && !sending) sendAccent
                    else LocalContentColor.current,
                )
            }
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete post?") },
            text = { Text("This is permanent.") },
            confirmButton = {
                io.nisfeb.talon.ui.DestructiveTextButton(onClick = {
                    confirmDelete = false
                    scope.launch {
                        runCatching { repo.delete(whom, anchorId) }
                            .onSuccess { onBack() }
                            .onFailure { actionError = "Couldn't delete — check your connection." }
                    }
                }) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text("Cancel") }
            },
        )
    }
}

private fun formatDate(ms: Long): String = formatMonthDayYear(ms)
