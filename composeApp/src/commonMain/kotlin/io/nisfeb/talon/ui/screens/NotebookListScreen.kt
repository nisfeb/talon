package io.nisfeb.talon.ui.screens
import io.nisfeb.talon.util.formatMonthDayYear

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import io.nisfeb.talon.data.AppDatabase
import io.nisfeb.talon.data.MessageEntity
import io.nisfeb.talon.ui.ContactMap
import io.nisfeb.talon.urbit.StoryCache
import io.nisfeb.talon.urbit.TlonChatRepo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

/**
 * Lists notebook (%diary) entries in a channel. Newest first; tap a
 * card to open the full post.
 */
@Composable
fun NotebookListScreen(
    db: AppDatabase,
    repo: TlonChatRepo,
    whom: String,
    onBack: () -> Unit,
    onOpenPost: (postId: String) -> Unit,
    onCompose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    io.nisfeb.talon.notify.ClearNotificationsWhileShown(whom)
    val contactMap by io.nisfeb.talon.ui.rememberContactMap(db)

    // distinctUntilChanged on the upstream so unrelated messages-table
    // writes don't re-emit; flowOn(Default) keeps the reverse off main.
    val posts by remember(whom) {
        db.messages().stream(whom)
            .distinctUntilChanged()
            .map { it.asReversed() }
            .flowOn(Dispatchers.Default)
    }.collectAsState(initial = emptyList())

    // First-paint spinner shown only when there's nothing cached yet.
    // Once cached posts arrive the LazyColumn just renders them — a
    // background refresh that fails (wedged network ⇒ 6s OkHttp cap)
    // shouldn't leave a spinner running on top of content.
    var loading by remember(whom) { mutableStateOf(true) }
    var unread by remember(whom) { mutableStateOf(false) }
    // Older pages load as the list nears its end; see GalleryGridScreen.
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    var paginating by remember(whom) { mutableStateOf(false) }
    var exhausted by remember(whom) { mutableStateOf(false) }
    LaunchedEffect(whom, listState) {
        androidx.compose.runtime.snapshotFlow {
            listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index to listState.layoutInfo.totalItemsCount
        }.collect { (last, total) ->
            if (last == null || total == 0 || last < total - 4 || paginating || exhausted) return@collect
            paginating = true
            // A failed page is not the end: the next scroll asks again.
            io.nisfeb.talon.util.runSuspendCatching { repo.loadOlder(whom) }.onSuccess { exhausted = !it }
            paginating = false
        }
    }
    // Clear the badge instantly: zero out the home-snapshot row (so a
    // back-nav paints a fresh state immediately) and tell the repo the
    // chat is focused. setOpenChat fires markRead off-thread so the
    // refresh below doesn't gate it. Also activates the focus filter
    // that suppresses any /v4/activity bumps for this whom while the
    // user is here. Mirrors DmChatScreen — without this, the badge
    // lingered for the duration of the refresh scry.
    DisposableEffect(whom) {
        homeSnapshotZeroUnread(whom)
        repo.setOpenChat(whom)
        onDispose { repo.setOpenChat(null) }
    }
    LaunchedEffect(whom) {
        // Read newest on the first open of a connect, so first-open isn't
        // empty. The subscription keeps us live after; it read 30 posts on
        // every open (review B5-12).
        unread = io.nisfeb.talon.util.runSuspendCatching { repo.refreshOnOpen(whom) }.isFailure
        loading = false
    }

    val title = remember(contactMap, whom) { contactMap.conversationLabel(whom) }

    Column(modifier = modifier.windowInsetsPadding(WindowInsets.safeDrawing)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            io.nisfeb.talon.ui.NavIcon(onBack = onBack)
            Text(
                title,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                modifier = Modifier.padding(start = 4.dp).weight(1f),
                maxLines = 1,
            )
            io.nisfeb.talon.ui.IconButton(tip = "New post", onClick = onCompose) {
                Icon(Icons.Filled.Edit, contentDescription = "New post")
            }
        }
        HorizontalDivider()
        when {
            loading && posts.isEmpty() -> Row(
                modifier = Modifier.fillMaxWidth().padding(24.dp),
                horizontalArrangement = Arrangement.Center,
            ) { CircularProgressIndicator() }

            posts.isEmpty() -> Text(
                if (unread) "Your Groundwire node did not send these posts. Open the channel again to retry."
                else "No posts yet. ${io.nisfeb.talon.ui.tapWord} the edit icon to write one.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(24.dp),
            )

            else -> LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(items = posts, key = { it.id }) { post ->
                    NotebookCard(
                        post = post,
                        contactMap = contactMap,
                        onClick = { onOpenPost(post.id) },
                    )
                }
            }
        }
    }
}

@Composable
private fun NotebookCard(
    post: MessageEntity,
    contactMap: ContactMap,
    onClick: () -> Unit,
) {
    val authorBlocked = io.nisfeb.talon.ui.isBlockedAuthor(post.author)
    var revealed by remember(post.id) { mutableStateOf(false) }
    if (authorBlocked && !revealed) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            tonalElevation = 1.dp,
        ) {
            io.nisfeb.talon.ui.BlockedContentNotice(
                kind = io.nisfeb.talon.ui.BlockedContentKind.Post,
                onShow = { revealed = true },
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            )
        }
        return
    }
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() },
        shape = RoundedCornerShape(12.dp),
        tonalElevation = 1.dp,
    ) {
        Column {
            post.image?.takeIf { it.isNotBlank() }?.let { url ->
                AsyncImage(
                    model = url,
                    contentDescription = null,
                    filterQuality = androidx.compose.ui.graphics.FilterQuality.High,
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(16f / 9f)
                        .clip(RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp)),
                )
            }
            Column(Modifier.padding(16.dp)) {
                val title = post.title?.takeIf { it.isNotBlank() } ?: "(untitled)"
                Text(
                    title,
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                )
                Spacer(Modifier.height(6.dp))
                val authorName = contactMap.displayName(post.author)
                Text(
                    "$authorName · ${formatDate(post.sentMs)}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                // A post the ship refused, or one waiting for it, read as
                // published: say which, as a chat's own post does.
                SendStateNote(post.status)
                Spacer(Modifier.height(10.dp))
                val excerpt = remember(post.id, post.contentJson, post.searchText) {
                    excerptOf(post, limit = 240)
                }
                if (excerpt.isNotBlank()) {
                    Text(
                        excerpt,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 4,
                    )
                }
                if (authorBlocked) {
                    io.nisfeb.talon.ui.HideBlockedButton(onHide = { revealed = false })
                }
            }
        }
    }
}

/**
 * The post's words as stored for search, less the title shown above
 * them: no story parsed for each row drawn. A row from before
 * searchText existed is parsed, as all were.
 */
private fun excerptOf(post: io.nisfeb.talon.data.MessageEntity, limit: Int): String {
    val stored = post.searchText
    val words = if (stored == null) {
        StoryCache.partsFor(post.id, post.contentJson).joinToString(" ") { p ->
            if (p is io.nisfeb.talon.urbit.StoryPart.Text) p.text.text else ""
        }
    } else {
        // The words as shown: the search text now ends in links' addresses and mentions' @ps.
        val shown = io.nisfeb.talon.data.shownWordsOf(stored)
        post.title?.trim()?.takeIf { it.isNotEmpty() }?.let { shown.removePrefix(it) } ?: shown
    }
    val text = words.replace(SPACES, " ").trim()
    return if (text.length <= limit) text else text.take(limit - 1) + "…"
}

private val SPACES = Regex("\\s+")

private fun formatDate(ms: Long): String = formatMonthDayYear(ms)

// TODO(port-d5-followup): URL opener — production keeps a `sharePost(Intent)`
// stub so a future "share post" feature can wire through Android's share
// sheet. commonMain has no analogue yet.
