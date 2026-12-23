package io.nisfeb.talon.ui.screens
import io.nisfeb.talon.ui.OutlinedTextField
import io.nisfeb.talon.ui.selectedLook
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.WindowInsetsSides
import io.nisfeb.talon.ui.ChatBackdrop
import io.nisfeb.talon.ui.chatLabel
import androidx.compose.foundation.border
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.nisfeb.talon.ai.forFeature
import io.nisfeb.talon.util.formatMonthDay
import kotlinx.coroutines.flow.update
import io.nisfeb.talon.util.formatMonthDayClock
import io.nisfeb.talon.util.formatMonthDayYear
import kotlin.time.Clock
import kotlinx.datetime.DateTimeUnit
import kotlin.time.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import io.nisfeb.talon.util.nowMs

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.ui.draw.alpha
import io.nisfeb.talon.ui.combinedClickableWithSecondary
import io.nisfeb.talon.ui.onSecondaryClick
import io.nisfeb.talon.ui.leftwardDrag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalContentColor
import io.nisfeb.talon.ui.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import io.nisfeb.talon.ui.ModalBottomSheet
import androidx.compose.material3.Text
import io.nisfeb.talon.ui.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.delay
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import io.nisfeb.talon.ai.AiClient
import io.nisfeb.talon.ai.AiFeatures
import io.nisfeb.talon.ai.AiSettingsRepository
import io.nisfeb.talon.data.AppDatabase
import io.nisfeb.talon.data.MessageEntity
import io.nisfeb.talon.data.NotifyLevel
import io.nisfeb.talon.data.ReactionEntity
import io.nisfeb.talon.data.ReplyCount
import io.nisfeb.talon.ui.Avatar
import io.nisfeb.talon.ui.ContactMap
import io.nisfeb.talon.ui.ContactProfileSheet
import io.nisfeb.talon.ui.DraftStore
import io.nisfeb.talon.ui.EmojiCatalog
import io.nisfeb.talon.ui.LinkPreviewCard
import io.nisfeb.talon.ui.firstLinkUrl
import io.nisfeb.talon.ui.ReactionPalette
import io.nisfeb.talon.ui.StoryRenderer
import io.nisfeb.talon.urbit.StoryCache
import io.nisfeb.talon.urbit.TlonChatRepo
import io.nisfeb.talon.util.Log
import io.nisfeb.talon.util.runSuspendCatching
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import io.ktor.client.HttpClient
import io.nisfeb.talon.ui.icons.TalonIcons
import io.nisfeb.talon.ai.hasModelFor

@OptIn(
    ExperimentalFoundationApi::class,
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class,
)
@Composable
fun DmChatScreen(
    db: AppDatabase,
    repo: TlonChatRepo,
    drafts: DraftStore,
    http: HttpClient,
    aiSettings: AiSettingsRepository,
    uiSettings: io.nisfeb.talon.ui.UiSettings,
    ourPatp: String,
    whom: String,
    initialScrollMessageId: String? = null,
    onScrollConsumed: () -> Unit = {},
    onBack: () -> Unit,
    onOpenThread: (parentId: String) -> Unit,
    onOpenThreadAt: (parentId: String, replyAnchor: String) -> Unit = { p, _ -> onOpenThread(p) },
    onOpenConversation: (whom: String) -> Unit,
    onOpenImage: (url: String) -> Unit,
    onOpenSelfProfile: () -> Unit,
    /** Optional Android-only platform widget slots. Each replaces a
     *  former expect/actual shim; desktop and tests pass null and the
     *  surface degrades gracefully (no voice button, no GPS for /loc, no
     *  voice preview playback). The platform entry point that creates
     *  App() supplies these — Main.kt stays null, the future MainActivity
     *  will pass real Composables. */
    voiceComposer: (@Composable (
        enabled: Boolean,
        onRecorded: (path: String, durationMs: Long) -> Unit,
        onRecordingChange: (Boolean) -> Unit,
    ) -> Unit)? = null,
    locationProvider: io.nisfeb.talon.ui.LocationProvider? = null,
    /** The calendar, where this ship has one: what lets a message
     *  become an event or a task without leaving the conversation. */
    calendar: io.nisfeb.talon.calendar.CalendarRepo? = null,
    /** Opens Settings, AI on the top-up sheet, for a failure that was
     *  the empty Armillary balance. Null where the shell has no way there. */
    onTopUp: (() -> Unit)? = null,
    /** Inline play/pause control for the voice preview row. Android
     *  wires an ExoPlayer-backed control; desktop passes null and
     *  the preview row hides the play button (still allows send/cancel). */
    voicePlayer: (@Composable (path: String, sending: Boolean) -> Unit)? = null,
    /** Triggered when the user types `/mic` and hits send. Android
     *  wires this to start the voice recorder (same path the
     *  voiceComposer mic button uses). When null the slash command
     *  surfaces a user-facing "tap the mic button" error. */
    onSlashMic: (() -> Unit)? = null,
    /** Place a Trunkline call to this conversation's peer. Null hides
     *  the affordance (platform unsupported or group chat). */
    onStartCall: (() -> Unit)? = null,
    /** `/trunk`: makes a call anyone can join from a browser. Null
     *  on platforms without a call engine. */
    onSlashTrunk: io.nisfeb.talon.ui.TrunkMaker? = null,
    /** Join (or open) this channel's party line. Null for DMs and on
     *  platforms without a call engine. */
    onPartyLine: (() -> Unit)? = null,
    /** How many are on the line right now (wire 6). 0 hides the badge. */
    partyPresent: Int = 0,
    /** `/party` roll call for this channel's line, or null when the
     *  chat has no line (which also hides the slash suggestion). Live:
     *  the note row re-renders as the host answers. */
    partyStatus: String? = null,
    /** Fired when `/party` is sent, so the caller can ask the host for
     *  fresh names. The note itself is local UI state here. */
    onSlashParty: (() -> Unit)? = null,
    /** Slot for the live party-line strip, rendered under the header. */
    partyLineBar: (@Composable () -> Unit)? = null,
    /**
     * Tap handler for the new info icon in the chat header. v1 routes
     * this to the right pane on wide and to a full-screen
     * [GroupInfoScreen] on compact. Caller decides — `DmChatScreen`
     * just fires the lambda. Pass `null` from a caller that hasn't
     * wired info yet (icon stays hidden).
     */
    onOpenGroupInfo: (() -> Unit)? = null,
    /**
     * A phone, or a window under [io.nisfeb.talon.ui.ExpandedThreshold]:
     * the header keeps room for the chat's name, and a channel's party
     * line and followed threads move to its Info. A DM has no Info, so
     * its threads stay here.
     */
    compact: Boolean = false,
    /** Scroll position + first-anchor flag, optionally hoisted by the
     *  caller so they survive this screen being unmounted. On compact,
     *  opening a thread swaps DmChatScreen out for a full-screen
     *  ThreadScreen; a locally-owned LazyListState would reset and the
     *  anchor effect would snap back to the bottom on return, stranding
     *  the user below any unreads. The caller keys these on the chat so
     *  they persist across the thread round-trip but reset on a real
     *  chat switch. Null → owned locally (tests, previews, wide where the
     *  screen never unmounts). */
    scrollState: LazyListState? = null,
    scrollAnchored: MutableState<Boolean>? = null,
    modifier: Modifier = Modifier,
) {
    io.nisfeb.talon.notify.ClearNotificationsWhileShown(whom)
    val aiConfigured by aiSettings.state.collectAsState()
    val hideComposerButtons by uiSettings.hideComposerButtons.collectAsState()
    val swipeQuotes by uiSettings.swipeQuotes.collectAsState()
    val chatBubbles by uiSettings.chatBubbles.collectAsState()
    val chatBackgroundImage by uiSettings.chatBackgroundImage.collectAsState()
    val chatLook = remember(chatBubbles, chatBackgroundImage) { io.nisfeb.talon.ui.chatLookOf(chatBubbles, chatBackgroundImage) }
    // The owner's contact book: their bubbles take the contacts' colour.
    val book by repo.bookContacts.collectAsState()
    val powerFeaturesEnabled by uiSettings.powerFeaturesEnabled.collectAsState()
    val aiFeatures = remember(aiSettings) {
        AiFeatures(AiClient(io.nisfeb.talon.ai.AiFeature.CatchUp) { aiSettings.state.value.forFeature(io.nisfeb.talon.ai.AiFeature.CatchUp) })
    }
    var catchUpSummary by remember(whom) { mutableStateOf<String?>(null) }
    var catchingUp by remember(whom) { mutableStateOf(false) }
    var catchUpError by remember(whom) { mutableStateOf<io.nisfeb.talon.util.Problem?>(null) }
    // Latches once a summary succeeds — unreadSnapshot never clears, so
    // without this the banner reoffered (and would re-spend an AI call
    // on) the exact content the user just dismissed.
    var caughtUp by remember(whom) { mutableStateOf(false) }
    // The threads the owner follows here: the way back to one that
    // scrolled away, from the chip over the chat or the header.
    var threadsSheetOpen by remember(whom) { mutableStateOf(false) }
    val followedHere by remember(whom) {
        db.followedThreads().streamThreads(whom).map { io.nisfeb.talon.data.threadsInOrder(it) }
    }.collectAsState(initial = emptyList())
    // Read once: the rows below take it from here, not from a second query.
    val follows by remember(whom) { db.followedThreads().streamForWhom(whom) }.collectAsState(initial = emptyList())
    val followOfPost = remember(follows) { follows.associate { it.parentPostId to it.follow } }
    val composerState = io.nisfeb.talon.ui.rememberComposerState(whom, drafts)
    // The chat's window: its posts sent from this time on, the newest
    // CHAT_WINDOW at first. New posts fall inside it; scrolling back and
    // jumping to an older post move it back (see [reach]).
    var windowFromMs by remember(whom) { mutableStateOf<Long?>(null) }
    fun widenTo(fromMs: Long) { windowFromMs = minOf(windowFromMs ?: Long.MAX_VALUE, fromMs) }
    /** Take in [id]'s post, if it is kept here and older than the window; whether it is kept. */
    suspend fun reach(id: String): Boolean = db.messages().getOne(whom, id)?.sentMs?.let { widenTo(it); true } ?: false
    LaunchedEffect(whom) { widenTo(db.messages().sentMsAfterNewest(whom, CHAT_WINDOW - 1) ?: Long.MIN_VALUE) }
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val rows by remember(whom) {
        var prevByMsgId: Map<String, DisplayRow> = emptyMap()
        kotlinx.coroutines.flow.combine(
            snapshotFlow { windowFromMs }.filterNotNull().distinctUntilChanged()
                .flatMapLatest { from -> db.messages().streamFrom(whom, from) }
                .distinctUntilChanged(),
            db.reactions().stream(whom).distinctUntilChanged()
                .onStart { emit(emptyList()) },
            db.messages().streamReplyCounts(whom).distinctUntilChanged()
                .onStart { emit(emptyList()) },
            db.threadUnreads().streamForWhom(whom).distinctUntilChanged()
                .onStart { emit(emptyList()) },
            snapshotFlow { follows },
        ) { messages, reactions, replyCounts, allThreadUnreads, follows ->
            // Only a thread that counts tints: one the owner follows, a
            // DM's, or under their own post. A channel's thread they never
            // joined has replies, not unread ones.
            val followOf = follows.associate { it.parentPostId to it.follow }
            val authorOf = messages.associate { it.id to it.author }
            val dm = io.nisfeb.talon.urbit.isDirect(whom)
            val threadUnreads = allThreadUnreads.filter {
                io.nisfeb.talon.urbit.threadCounts(followOf[it.parentPostId], dm, ours = authorOf[it.parentPostId] == ourPatp)
            }
            if (messages.isEmpty()) {
                prevByMsgId = emptyMap()
                emptyList()
            } else {
                val (items, nextMap) = buildChatListItemsReusing(
                    messages = messages,
                    reactsByPost = reactions.groupBy { it.postId },
                    countsByPost = replyCounts.associateBy(ReplyCount::postId),
                    threadUnreadByPost = threadUnreads
                        .associateBy { it.parentPostId },
                    prev = prevByMsgId,
                )
                prevByMsgId = nextMap
                items
            }
        }
            .onEach { items ->
                items.takeLast(STORY_WARM_TAIL).forEach { item ->
                    if (item is ChatListItem.Message) {
                        StoryCache.partsFor(item.row.m.id, item.row.m.contentJson)
                    }
                }
                ChatRowsSnapshot.put(ourPatp, whom, items)
            }
            .flowOn(Dispatchers.Default)
    }.collectAsStateWithLifecycle(initialValue = ChatRowsSnapshot.get(ourPatp, whom))

    // Unread COUNT — drives the catch-me-up banner only. Captured on
    // entry; not used for the divider anymore (see dividerAnchorId).
    var unreadSnapshot by remember(whom) { mutableStateOf<Int?>(null) }

    // "New" divider anchor: the id of the first-unread message, taken
    // from %activity's server-provided boundary (UnreadEntity.first
    // UnreadId), captured ONCE on entry. null = no divider. Anchoring
    // to the message id instead of "count from the end" fixes two
    // bugs: (1) the count includes reaction / reply events, so a
    // reaction on an old post used to drop a spurious divider over old
    // content; (2) it mis-placed the divider whenever unread events
    // outnumbered unread messages. The id boundary is exact and is
    // null precisely when the conversation is caught up.
    var dividerAnchorId by remember(whom) { mutableStateOf<String?>(null) }
    var dividerResolved by remember(whom) { mutableStateOf(false) }
    // The first unread is kept here, so its row (and the divider over it)
    // is on its way into the window: entry waits for it.
    var dividerComing by remember(whom) { mutableStateOf(false) }
    var partyNoteOpen by remember(whom) { mutableStateOf(false) }
    // The list's top edge in the window: it moves down when something
    // above the list (the pinned post, the catch-me-up banner, the
    // followed-threads chip) arrives after the divider was placed.
    var listTop by remember(whom) { mutableStateOf<Float?>(null) }

    val displayRows = remember(rows, dividerAnchorId) {
        val anchor = dividerAnchorId
        if (anchor == null || rows.isEmpty()) rows
        else {
            val idx = rows.indexOfFirst {
                it is ChatListItem.Message && it.row.m.id == anchor
            }
            // Anchor not loaded yet (rows still paging in) → no divider
            // this pass; recomputes when `rows` updates and the message
            // lands.
            if (idx < 0) rows
            else ArrayList<ChatListItem>(rows.size + 1).apply {
                addAll(rows.subList(0, idx))
                add(ChatListItem.UnreadDivider)
                addAll(rows.subList(idx, rows.size))
            }
        }
    }

    // Starts from the names the chat list already has, not from none.
    // Built empty, every author in view is its bare @p and every
    // avatar its fallback for the frame it takes Room to answer --
    // which is the whole channel visibly assembling itself on the way
    // in, for a conversation that was on screen a moment ago. The
    // snapshot is per-ship, so a switch still starts clean.
    val contactMap by io.nisfeb.talon.ui.rememberContactMap(db)

    // Current pinned-post id for this channel (chat channels only);
    // null for DMs / clubs / non-chat channels.
    val pinnedPostId by remember(whom) {
        if (whom.startsWith("chat/")) db.groups().streamPinnedPostId(whom)
        else kotlinx.coroutines.flow.flowOf(null)
    }.collectAsState(initial = null)

    val notifyPref by remember(whom) { db.notifyPrefs().stream(whom) }
        .collectAsState(initial = null)
    // A group's channel with no level of its own follows the group's.
    val chatGroupFlag by produceState<String?>(null, whom) { value = db.groups().channelGroupFor(whom)?.groupFlag }
    val groupNotifyPref by remember(chatGroupFlag) {
        chatGroupFlag?.let { db.notifyPrefs().stream(io.nisfeb.talon.data.groupLevelKey(it)) } ?: kotlinx.coroutines.flow.flowOf(null)
    }.collectAsState(initial = null)
    val notifyLevel = io.nisfeb.talon.data.effectiveLevel(notifyPref?.level, groupNotifyPref?.level)

    // Fall back to locally-owned state when the caller doesn't hoist it.
    // Both are always created (no conditional composable calls) so the
    // fallback stays valid across recompositions.
    val fallbackScrollState = rememberLazyListState()
    val listState = scrollState ?: fallbackScrollState

    // Keyed on listState: the desktop pane keeps this screen composed
    // across chat switches while the host hands in a fresh LazyListState
    // per chat, so an unkeyed remember kept watching the first chat's
    // state (always "at bottom") and the jump button never appeared.
    val isPinnedToBottom by remember(listState) {
        derivedStateOf {
            listState.firstVisibleItemIndex == 0 &&
                listState.firstVisibleItemScrollOffset == 0
        }
    }

    val fallbackAnchored = remember(whom) { mutableStateOf(false) }
    var hasAnchored by (scrollAnchored ?: fallbackAnchored)
    var flashMessageId by remember(whom) { mutableStateOf<String?>(null) }
    // Tracks which anchor (if any) we've already scrolled to, so a fresh
    // initialScrollMessageId fires even when the user clicks a bookmark
    // for the chat they're already in (hasAnchored is already true from
    // the initial bottom-snap). Keyed on whom so a chat switch resets.
    var lastAppliedAnchor by remember(whom) { mutableStateOf<String?>(null) }
    // The post to open at, as rows keep it: a notification's id is dotted.
    val jumpId = remember(whom, initialScrollMessageId) {
        initialScrollMessageId?.let { io.nisfeb.talon.urbit.keptPostId(whom, it) }
    }
    val scope = rememberCoroutineScope()
    // A post jumped to (the pin, a topic) that the window is taking in.
    var pendingJump by remember(whom) { mutableStateOf<String?>(null) }
    LaunchedEffect(displayRows.size, pendingJump) {
        val id = pendingJump ?: return@LaunchedEffect
        val idx = displayRows.indexOfFirst { it is ChatListItem.Message && it.row.m.id == id }
        if (idx >= 0) {
            // In the screen's scope: clearing the key below ends this effect,
            // and a scroll run inside it went with it.
            scope.launch { listState.animateScrollToItem(displayRows.size - 1 - idx) }
            flashMessageId = id
            pendingJump = null
        }
    }
    // Where the list stood (first visible item's key and offset) right
    // after it put the divider at the top; null once the reader has moved
    // it. A key, not an index: newer rows landing below shift the index.
    var dividerPlaced by remember(whom, listState) { mutableStateOf<Pair<Any, Int>?>(null) }
    var placingDivider by remember(whom, listState) { mutableStateOf(false) }

    /**
     * Land with the divider at the top of the viewport (below the list's
     * top contentPadding) and the new messages reading down from it. Under
     * reverseLayout scrollToItem puts the item at the bottom edge, or as
     * near it as the oldest message lets it go in a short chat, so back
     * off by what is left above it (toward index 0, the newest). False
     * with no divider.
     */
    fun listAt(): Pair<Any, Int>? {
        val visible = listState.layoutInfo.visibleItemsInfo
        val first = visible.firstOrNull { it.index == listState.firstVisibleItemIndex }
            ?: visible.firstOrNull()
        return first?.let { it.key to listState.firstVisibleItemScrollOffset }
    }
    suspend fun placeDivider(rows: List<ChatListItem>, requireHeld: Boolean = false): Boolean {
        val dividerIdx = rows.indexOfFirst { it is ChatListItem.UnreadDivider }
        if (dividerIdx < 0) return false
        val headOffset = if (partyNoteOpen && partyStatus != null) 1 else 0
        val reverseIdx = headOffset + (rows.lastIndex - dividerIdx)
        // At a frame boundary: the second scroll remeasures the list, and
        // mid-frame that re-composes items whose last composition is unapplied.
        withFrameNanos { }
        if (requireHeld && (dividerPlaced == null || listState.isScrollInProgress)) return false
        placingDivider = true
        try {
            val infoNow = listState.layoutInfo
            val visibleNow = infoNow.visibleItemsInfo
                .firstOrNull { it.key == ChatListItem.UnreadDivider.key }
            if (visibleNow != null) {
                val delta = io.nisfeb.talon.ui.dividerScrollDelta(
                    dividerOffset = visibleNow.offset,
                    dividerSize = visibleNow.size,
                    viewportEndOffset = infoNow.viewportEndOffset,
                    afterContentPadding = infoNow.afterContentPadding,
                )
                if (delta != 0f) listState.scrollBy(delta)
            } else {
                listState.scrollToItem(reverseIdx)
                val info = listState.layoutInfo
                val divider = info.visibleItemsInfo
                    .firstOrNull { it.key == ChatListItem.UnreadDivider.key }
                if (divider != null) {
                    val delta = io.nisfeb.talon.ui.dividerScrollDelta(
                        dividerOffset = divider.offset,
                        dividerSize = divider.size,
                        viewportEndOffset = info.viewportEndOffset,
                        afterContentPadding = info.afterContentPadding,
                    )
                    if (delta != 0f) listState.scrollBy(delta)
                }
            }
            dividerPlaced = listAt()
        } finally {
            placingDivider = false
        }
        return true
    }
    val density = androidx.compose.ui.platform.LocalDensity.current
    val imeBottom = WindowInsets.ime.getBottom(density)
    val currentRows by rememberUpdatedState(displayRows)
    val currentImeBottom by rememberUpdatedState(imeBottom)
    // Any scroll the reader (or another jump) starts ends divider holding.
    LaunchedEffect(whom, listState) {
        snapshotFlow { listState.isScrollInProgress && !placingDivider }.collect { userScrolling ->
            if (userScrolling) dividerPlaced = null
        }
    }
    // Something above the list arrived (pinned post, catch-me-up banner,
    // followed-threads chip) or rows below the divider grew (reactions,
    // reply counts, link previews, images, contact names) after the
    // divider was placed: under reverseLayout the bottom item holds its
    // anchor, pushing the divider up past the top edge. Put it back
    // inside the top of the view unless the reader has scrolled or the
    // keyboard opened.
    LaunchedEffect(whom, listState) {
        snapshotFlow {
            val placed = dividerPlaced ?: return@snapshotFlow null
            if (placingDivider) return@snapshotFlow null
            if (currentImeBottom > 0) return@snapshotFlow "ime"
            if (listAt() != placed) return@snapshotFlow "moved"
            val rowsNow = currentRows
            val dividerIdx = rowsNow.indexOfFirst { it is ChatListItem.UnreadDivider }
            if (dividerIdx < 0) return@snapshotFlow null
            val info = listState.layoutInfo
            val divider = info.visibleItemsInfo
                .firstOrNull { it.key == ChatListItem.UnreadDivider.key }
            val headOffset = if (partyNoteOpen && partyStatus != null) 1 else 0
            val reverseIdx = headOffset + (rowsNow.lastIndex - dividerIdx)
            val pushed = io.nisfeb.talon.ui.dividerPushedAboveTop(
                dividerOffset = divider?.offset,
                dividerSize = divider?.size ?: 0,
                dividerReverseIndex = reverseIdx,
                topVisibleIndex = info.visibleItemsInfo.lastOrNull()?.index ?: -1,
                viewportEndOffset = info.viewportEndOffset,
                afterContentPadding = info.afterContentPadding,
            )
            if (pushed) "reanchor:${info.viewportEndOffset}:${divider?.offset}:${divider?.size}:$listTop"
            else null
        }.filterNotNull().distinctUntilChanged().collect { reason ->
            if (reason == "moved" || reason == "ime") {
                dividerPlaced = null
            } else {
                placeDivider(currentRows, requireHeld = true)
            }
        }
    }
    LaunchedEffect(displayRows.size, jumpId, dividerResolved) {
        if (displayRows.isEmpty()) return@LaunchedEffect
        // At a frame boundary, as placeDivider is. A chat composed inside
        // a measure (a BoxWithConstraints, as the pane is when a meeting
        // hands it back) starts this effect there, with its cached rows,
        // and a scroll then remeasures in the middle of the measure.
        withFrameNanos { }
        if (jumpId != null && jumpId != lastAppliedAnchor) {
            val originalIdx = displayRows.indexOfFirst { item ->
                item is ChatListItem.Message && item.row.m.id == jumpId
            }
            if (originalIdx >= 0) {
                listState.scrollToItem(displayRows.lastIndex - originalIdx)
                hasAnchored = true
                flashMessageId = jumpId
                lastAppliedAnchor = jumpId
                onScrollConsumed()
                return@LaunchedEffect
            }
        }
        if (!hasAnchored) {
            // Wait for the first-unread lookup so the "New" divider, if
            // there is one, is already in displayRows. A fresh list sits
            // at the bottom in the meantime, which is also where a
            // caught-up chat belongs.
            if (!dividerResolved) return@LaunchedEffect
            // The window is still taking the first unread in: settling at
            // the bottom now left the divider out of sight for good.
            if (dividerComing && displayRows.none { it is ChatListItem.UnreadDivider }) return@LaunchedEffect
            if (!placeDivider(displayRows)) listState.scrollToItem(0)
        }
        hasAnchored = true
    }
    LaunchedEffect(flashMessageId) {
        if (flashMessageId != null) {
            kotlinx.coroutines.delay(5_500)
            flashMessageId = null
        }
    }

    var forceBottomTick by remember(whom) { mutableStateOf(0) }
    // pendingSendBaselineSize: the row count captured at the moment
    // doSend fires, BEFORE the optimistic upsert lands. The
    // LaunchedEffect(rows.size) below uses it to detect "the user
    // just sent — once rows grows past this baseline, snap to bottom
    // unconditionally so their own message can't end up below the
    // fold". The baseline is set inside doSend (see the send
    // composer), not here, because the upsert is fast enough on a
    // local DB to race a LaunchedEffect-deferred snapshot.
    var pendingSendBaselineSize by remember(whom) { mutableStateOf<Int?>(null) }
    // Tracks the optimistic row's id between catch-up scroll and
    // the server-echo swap. See decideAutoScroll's swap branch.
    var pendingSelfSendNewestId by remember(whom) { mutableStateOf<String?>(null) }
    LaunchedEffect(forceBottomTick) {
        if (forceBottomTick > 0 && rows.isNotEmpty()) {
            listState.scrollToItem(0)
        }
    }

    // Auto-scroll-to-bottom heuristic: only fire when a NEW message
    // landed at the head (newest), not when pagination prepended
    // older messages at the tail. Without this, short chats where
    // the load-older trigger and "near bottom" guard overlap will
    // yank the user from history they were trying to read.
    // rows is oldest-first; LazyColumn renders displayRows.asReversed()
    // with reverseLayout=true so the LAST Message renders at the
    // visual bottom (newest). Walk backward to find the newest id.
    fun newestMessageId(items: List<ChatListItem>): String? {
        for (i in items.indices.reversed()) {
            val item = items[i]
            if (item is ChatListItem.Message) return item.row.m.id
        }
        return null
    }
    var lastNewestId by remember(whom) { mutableStateOf<String?>(newestMessageId(rows)) }
    var lastSize by remember(whom) { mutableStateOf(rows.size) }
    // Re-key on `(rows.size, newestMessageId(rows))` so the swap
    // emission — same size, different newest — also fires this
    // effect. rc25's "verified row jumps below fold" bug was: the
    // effect was keyed on rows.size alone, so a swap that didn't
    // change size (optimistic deleted + verified inserted in the
    // same Room transaction → one emission, size unchanged) never
    // re-ran the decision.
    val newestIdNow = newestMessageId(rows)
    LaunchedEffect(rows.size, newestIdNow) {
        val decision = io.nisfeb.talon.ui.decideAutoScroll(
            rowsSize = rows.size,
            newestId = newestIdNow,
            lastNewestId = lastNewestId,
            lastSize = lastSize,
            sawLastNewest = io.nisfeb.talon.ui.readerAtNewest(
                lastNewestId, listState.firstVisibleItemIndex, rows.size - lastSize,
                listState.layoutInfo.visibleItemsInfo.map { it.key },
            ),
            pendingSendBaselineSize = pendingSendBaselineSize,
            pendingSelfSendNewestId = pendingSelfSendNewestId,
            // Until entry has placed the reader, the first load of rows is
            // not an arrival. It counted as "a new message, near the
            // bottom", and its scroll cancelled the divider's placement
            // mid-scroll: the reader landed at the bottom, past it.
            holdInbound = !hasAnchored,
        )
        lastNewestId = newestIdNow
        lastSize = rows.size
        pendingSendBaselineSize = decision.nextBaseline
        pendingSelfSendNewestId = decision.nextPendingSelfSendNewestId
        if (decision.scrollToBottom) {
            // At a frame boundary, as placeDivider: a scroll remeasures the
            // list, and mid-frame that re-composes items whose last
            // composition is unapplied (a runtime error under test).
            withFrameNanos { }
            listState.scrollToItem(0)
        }
    }

    DisposableEffect(whom) {
        onDispose { repo.setOpenChat(null) }
    }

    LaunchedEffect(whom) {
        if (!dividerResolved) {
            // Read the unread row BEFORE setOpenChat (which fires
            // markRead, clearing count + boundary). We snapshot both
            // here so the divider survives the channel-open mark-read
            // and only clears via the dwell logic below.
            val u = db.unreads().getOne(whom)
            unreadSnapshot = u?.count ?: 0
            dividerAnchorId = u?.firstUnreadId
            // The first unread may be further back than the window.
            dividerComing = u?.firstUnreadId?.let { reach(it) } ?: false
            dividerResolved = true
        }
        repo.setOpenChat(whom)
    }

    // The "New" divider stays for as long as the conversation is open.
    // markRead cleared the server and local boundary on entry, so it is
    // not there on the next entry unless something newer arrived.

    var refreshing by remember(whom) { mutableStateOf(false) }
    var refreshFailed by remember(whom) { mutableStateOf(false) }
    LaunchedEffect(whom) {
        Log.i("DmChatScreen", "mount whom=$whom rows=${rows.size}")
        refreshing = true
        refreshFailed = runSuspendCatching { repo.refreshOnOpen(whom) }
            .onFailure { Log.w("DmChatScreen", "refresh $whom failed: ${it.message}") }
            .isFailure
        refreshing = false
    }

    // A jump to a post not kept here: it may come with the refresh on
    // opening (a notification tapped before its message landed), so that
    // is waited for. Still not here, it is said, where the chat used to
    // open at the bottom with no word. Not fetched alone: a lone old post
    // stored here leaves a hole behind it that paging never fills.
    LaunchedEffect(whom, jumpId) {
        val id = jumpId ?: return@LaunchedEffect
        if (reach(id)) return@LaunchedEffect
        snapshotFlow { refreshing }.first { !it }
        if (reach(id)) return@LaunchedEffect
        lastAppliedAnchor = id
        onScrollConsumed()
        composerState.sendError = "That message isn't loaded here yet. Scroll up to load older messages."
    }

    var paginating by remember(whom) { mutableStateOf(false) }

    var olderFailedAtMs by remember(whom) { mutableStateOf(0L) }
    var paginationExhausted by remember(whom) { mutableStateOf(false) }
    LaunchedEffect(whom) {
        snapshotFlow {
            listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
        }.collect { maxIdx ->
            val total = rows.size
            if (
                total > 0 &&
                maxIdx >= total - 4 &&
                !paginating &&
                !paginationExhausted
            ) {
                // Older posts kept here first; the ship only past them.
                val shown = rows.count { it is ChatListItem.Message }
                // Another window's start, or, with less than a window left,
                // whether anything older is kept here at all.
                val nextWindow = db.messages().sentMsAfterNewest(whom, shown + CHAT_WINDOW - 1)
                if (nextWindow != null || db.messages().sentMsAfterNewest(whom, shown) != null) {
                    widenTo(nextWindow ?: Long.MIN_VALUE)
                } else {
                    // Wait for the initial open-refresh to settle so a short/new
                    // chat whose newest page already returned `older: null`
                    // doesn't fire a redundant loadOlder scry on mount.
                    snapshotFlow { refreshing }.first { !it }
                    if (repo.isPaginationExhausted(whom)) {
                        // Skip the retry backoff check and spinner once the repo
                        // already knows there is nothing older.
                        widenTo(Long.MIN_VALUE)
                        paginationExhausted = true
                    } else if (nowMs() - olderFailedAtMs >= OLDER_RETRY_MS) {
                        widenTo(Long.MIN_VALUE)
                        // A brand-new channel's optimistic row (`local_...`) is not
                        // on the ship yet, so don't paginate older from it.
                        val hasServerRow = rows.any {
                            it is ChatListItem.Message && !isLocalOnly(it.row.m.id)
                        }
                        if (hasServerRow) {
                            paginating = true
                            try {
                                // A failed page is not the bottom: the next scroll asks
                                // again, but not at once. A short chat keeps its top in
                                // view, so every layout change asked again: eight failed
                                // pages, sixty-four scries, in the first tenth of a second.
                                runSuspendCatching { repo.loadOlder(whom) }
                                    .onSuccess { if (!it) paginationExhausted = true }
                                    .onFailure {
                                        olderFailedAtMs = nowMs()
                                        Log.w("DmChatScreen", "older $whom failed: ${it.message}")
                                    }
                            } finally {
                                paginating = false
                            }
                        }
                    }
                }
            }
        }
    }


    // ── message action sheet state ──
    // Each keyed on the chat: the desktop pane keeps this screen across a
    // switch, and a dialog left open acted on the next chat's whom.
    var actionTarget by remember(whom) { mutableStateOf<MessageEntity?>(null) }
    // The message whose full emoji browser is open, lifted out of the
    // per-row action menu so the sheet has the screen's whole height.
    var emojiPickerTarget by remember(whom) { mutableStateOf<MessageEntity?>(null) }
    // Long-press / right-click on any reaction chip surfaces the
    // per-reactor breakdown. Set to the message's reactions list and
    // the sheet renders; null = closed.
    var reactionDetailsTarget by remember(whom) {
        mutableStateOf<List<ReactionEntity>?>(null)
    }
    var confirmingDelete by remember(whom) { mutableStateOf<MessageEntity?>(null) }
    var confirmingReport by remember(whom) { mutableStateOf<MessageEntity?>(null) }
    var publishTarget by remember(whom) { mutableStateOf<MessageEntity?>(null) }
    // What was said, on its way to becoming an event or a task.
    var calendarTarget by remember(whom) { mutableStateOf<Pair<FromMessage, MessageEntity>?>(null) }
    // The repo is always handed in, so whether the ship has a calendar
    // is its availability, not whether there is a repo: without this
    // New event was offered on ships with no calendar and failed on Add.
    val calendarHere = calendar?.availability?.collectAsState()?.value == io.nisfeb.talon.calendar.CalendarAvailability.PRESENT
    calendarTarget?.let { (kind, target) ->
        val cal = calendar
        if (cal == null) {
            calendarTarget = null
        } else {
            val zoneId by cal.zone.collectAsState()
            MessageToCalendarDialog(
                kind = kind,
                initialTitle = titleFromMessage(StoryCache.textFor(target.id, target.contentJson)),
                initialNote = StoryCache.copyTextFor(target.id, target.contentJson).let { said ->
                    descriptionFromMessage(said, titleFromMessage(said))
                },
                zone = runCatching { kotlinx.datetime.TimeZone.of(zoneId ?: "") }
                    .getOrElse { kotlinx.datetime.TimeZone.currentSystemDefault() },
                nowMs = io.nisfeb.talon.util.nowMs(),
                twentyFourHour = uiSettings.homeTwentyFourHour.collectAsState().value,
                onDismiss = { calendarTarget = null },
                onSave = { draft ->
                    calendarTarget = null
                    // Written by the calendar's repo, not this screen: the
                    // task is on the list at once, and leaving the chat
                    // does not lose the write.
                    // Why it did not land, the calendar's own refusal after its
                    // ack too, said here and so not again when it opens. Only
                    // while this chat is still open: from a chat already left,
                    // that cleared it unsaid. That refusal alone, not another.
                    val said = { why: String ->
                        composerState.sendError = why
                        if (scope.coroutineContext[kotlinx.coroutines.Job]?.isActive != false) cal.heard(why)
                    }
                    if (draft.cat == io.nisfeb.talon.calendar.EventCat.TODO) {
                        cal.addTask(draft, said)
                    } else {
                        cal.writeInBackground(io.nisfeb.talon.calendar.eventBody(draft), said)
                    }
                },
            )
        }
    }

    val canSend = remember(whom) {
        io.nisfeb.talon.urbit.isDirect(whom) || whom.startsWith("chat/")
    }

    val contactList by remember {
        db.contacts().stream()
    }.collectAsState(initial = emptyList())

    val allShips = remember(rows, contactList) {
        val set = linkedSetOf<String>()
        rows.forEach { item -> if (item is ChatListItem.Message) set.add(item.row.m.author) }
        contactList.forEach { set.add(it.ship) }
        set.toList()
    }

    // DM dispatch: top-level posts via repo.send / repo.sendImage,
    // quotes via repo.sendQuote.
    val dmStrategy = remember(repo, whom) {
        object : io.nisfeb.talon.ui.ChatSendStrategy {
            override suspend fun sendText(text: String) { repo.send(whom, text) }
            override suspend fun sendImage(
                src: String,
                width: Int,
                height: Int,
                alt: String,
                caption: String,
            ) {
                repo.sendImage(
                    whom = whom,
                    src = src,
                    width = width,
                    height = height,
                    alt = alt,
                    caption = caption,
                )
            }
            override val supportsQuote: Boolean = true
            override suspend fun sendQuote(
                body: String,
                quoteWhom: String,
                quoteId: String,
            ) {
                repo.sendQuote(whom, body, quoteWhom, quoteId)
            }
            override suspend fun sendImageQuote(
                src: String,
                width: Int,
                height: Int,
                alt: String,
                caption: String,
                quoteWhom: String,
                quoteId: String,
            ) {
                repo.sendImage(whom, src, width, height, alt, caption, quotedNest = quoteWhom, quotedPostId = quoteId)
            }
        }
    }

    var profileSheetShip by remember(whom) { mutableStateOf<String?>(null) }

    val currentOnOpenThread by rememberUpdatedState(onOpenThread)
    val currentOnOpenConversation by rememberUpdatedState(onOpenConversation)
    val currentOnOpenImage by rememberUpdatedState(onOpenImage)

    val onOpenThreadForMessage: (MessageEntity) -> Unit = remember {
        { m -> currentOnOpenThread(m.id) }
    }
    val onSwipeMessage: (MessageEntity) -> Unit = remember(swipeQuotes, whom) {
        { m ->
            // Not yet on the ship: no post there to quote or answer.
            if (isLocalOnly(m.id)) Unit
            else if (shouldQuoteOnSwipe(swipeQuotes, whom, m.parentId)) {
                composerState.pendingQuote = m
            } else {
                io.nisfeb.talon.ui.screens.ThreadOpenIntent.reply(m.id)
                currentOnOpenThread(m.id)
            }
        }
    }
    // Keyed on the chat as the sheet's state is: remembered once, these
    // kept the first chat's state, so after a switch in the desktop pane
    // a tap set a state no sheet read, and no profile opened.
    val onMentionTap: (String) -> Unit = remember(whom) {
        { patp -> profileSheetShip = patp }
    }
    val onAvatarTap: (String) -> Unit = remember(whom) {
        { patp -> profileSheetShip = patp }
    }
    val onLinkTap: (String) -> Unit = io.nisfeb.talon.ui.rememberLinkOpener()
    val onReactionForMessage: (MessageEntity, List<ReactionEntity>, String) -> Unit =
        remember(ourPatp) {
            { m, reactions, emoji ->
                // Compare on the canonical key: react() stores the
                // variation-selector-stripped form, and the picker may
                // hand us a shortcode or a glyph — normalize both sides
                // so tapping our own reaction toggles it off reliably.
                val ours = ReactionPalette.normalize(emoji)
                val mineSame = reactions.any {
                    it.author == ourPatp && ReactionPalette.normalize(it.emoji) == ours
                }
                scope.launch {
                    runCatching {
                        if (mineSame) repo.unreact(m.whom, m.id)
                        else repo.react(m.whom, m.id, emoji)
                    }.onFailure {
                        composerState.failed("react", it)
                    }
                }
                Unit
            }
        }

    // A stranger's DM not yet accepted: read, but nothing of theirs is
    // fetched (pictures, previews, media), and nothing here answers them,
    // since on the ship a reply or a reaction accepts it (2026-11-08). Null
    // until the database says: guarded until then, so nothing loads early,
    // but the composer is there at once, as it was; the request's bar takes
    // its place within the first read.
    // Held with the chat it is of: this screen is not made again for
    // another chat, and the last one's answer stood until the database
    // said, so a request opened after a chat drew a moment unguarded.
    val requestUnread: Boolean? = if (whom.startsWith("~")) null else false
    val requestOf by androidx.compose.runtime.produceState(whom to requestUnread, whom) {
        if (whom.startsWith("~")) db.dmInvites().stream().collect { l -> value = whom to l.any { it.ship == whom } }
        else value = whom to false
    }
    val request = if (requestOf.first == whom) requestOf.second else requestUnread
    val guarded = request != false
    // What Accept, Decline or Block could not do, said in the bar: the
    // composer, where a send's failure shows, is not there in a request.
    var requestProblem by remember(whom) { mutableStateOf<io.nisfeb.talon.util.Problem?>(null) }
    var requestBusy by remember(whom) { mutableStateOf(false) }
    // The write on the repo's scope, so leaving does not stop it; what
    // the screen does with its answer, on the screen's.
    fun answerRequest(what: String, leave: Boolean, write: suspend () -> Unit) {
        if (requestBusy) return
        requestBusy = true
        requestProblem = null
        val done = repo.pushScope.async { runCatching { write() } }
        scope.launch {
            val r = try { done.await() } finally { requestBusy = false }
            r.onFailure { requestProblem = io.nisfeb.talon.util.problemOf(what, it) }
            if (r.isSuccess && leave) onBack()
        }
    }

    Column(
        // The foot's inset is padded inside the picture's box below, so
        // the picture runs to the bottom of the screen.
        modifier = modifier
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            io.nisfeb.talon.ui.NavIcon(onBack = onBack)
            // One line however narrow: the buttons keep their room. In a
            // DM the name opens their profile, as their picture on a
            // message does (sneagan, 2026-11-10); not in a request, where
            // the picture opens nothing either.
            val toProfile = whom.startsWith("~") && !guarded
            if (whom.startsWith("~")) {
                // Read from the row, not the contact map: the map ignores a status change.
                val theirContact by remember(whom) { db.contacts().streamOne(whom) }.collectAsState(initial = null)
                io.nisfeb.talon.ui.ChatHeaderIdentity(
                    whom = whom,
                    contactMap = contactMap,
                    guarded = guarded,
                    status = theirContact?.status,
                    onOpenProfile = if (toProfile) ({ onAvatarTap(whom) }) else null,
                    modifier = Modifier.weight(1f),
                )
            } else Text(
                contactMap.conversationLabel(whom),
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(start = 4.dp),
            )
            // Group/channel chats only for v1 — clubs (`0v...`) don't
            // map to a single group flag, so GroupInfoPane's "View
            // members" handler (which resolves channel-nest →
            // group-flag via `db.groups().channelGroupFor`) silently
            // no-ops for them. DMs (`~ship`) likewise have no
            // group-info concept in v1 (architecture is chat-shape-
            // aware so club + DM support is additive later).
            // Trunkline: voice-call the DM peer. onStartCall arrives
            // non-null only for 1:1 DMs on platforms with a call
            // engine (isCallsSupported gates the wiring upstream).
            if (onStartCall != null) {
                io.nisfeb.talon.ui.IconButton(tip = "Voice call", onClick = onStartCall) {
                    Icon(Icons.Filled.Call, contentDescription = "Voice call")
                }
            }
            val hasInfoPane = onOpenGroupInfo != null && whom.startsWith("chat/")
            val toInfo = compact && hasInfoPane
            if (onPartyLine != null && !toInfo) {
                androidx.compose.material3.BadgedBox(
                    badge = {
                        if (partyPresent > 0) {
                            androidx.compose.material3.Badge { Text("$partyPresent") }
                        }
                    },
                ) {
                    io.nisfeb.talon.ui.IconButton(tip = if (partyPresent > 0) {
                                "Party line — $partyPresent on the line"
                            } else {
                                "Party line"
                            }, onClick = onPartyLine) {
                        Icon(
                            TalonIcons.Groups,
                            contentDescription = if (partyPresent > 0) {
                                "Party line — $partyPresent on the line"
                            } else {
                                "Party line"
                            },
                        )
                    }
                }
            }
            if (followedHere.isNotEmpty() && !toInfo) {
                io.nisfeb.talon.ui.IconButton(tip = "Threads you follow", onClick = { threadsSheetOpen = true }) {
                    Icon(TalonIcons.Reply, contentDescription = "Threads you follow")
                }
            }
            if (hasInfoPane) {
                io.nisfeb.talon.ui.IconButton(tip = "Info", onClick = onOpenGroupInfo) {
                    Icon(Icons.Filled.Info, contentDescription = "Info")
                }
            }
            // For group channels, the Info pane already exposes the
            // notification settings — duplicating the dropdown in
            // the header is just clutter. DMs / clubs have no Info
            // pane, so the dropdown stays in the header for them.
            if (!hasInfoPane) {
                NotifyLevelDropdown(
                    level = notifyLevel,
                    own = notifyPref?.level,
                    groupLevel = chatGroupFlag?.let { groupNotifyPref?.level ?: NotifyLevel.DEFAULT },
                    enabled = repo.settingsSync != null,
                    onSelect = { level ->
                        val sync = repo.settingsSync
                        // On the repo's scope: leaving the chat mid-write keeps it.
                        if (sync != null) scope.launch {
                            runCatching { repo.carry { if (level == null) sync.clearNotifyLevel(whom) else sync.setNotifyLevel(whom, level) } }
                                .onFailure { composerState.failed("notify", it) }
                        }
                    },
                )
            }
        }
        HorizontalDivider()
        partyLineBar?.invoke()
        if (whom.startsWith("~")) io.nisfeb.talon.ui.LiveLocationStrip(whom, contactMap.conversationLabel(whom))
        if (refreshing && rows.isEmpty()) {
            androidx.compose.material3.LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.dp),
            )
        }
        val showCatchUp = aiConfigured.hasModelFor(io.nisfeb.talon.ai.AiFeature.CatchUp) &&
            aiConfigured.catchMeUpEnabled &&
            (unreadSnapshot ?: 0) >= CATCH_UP_MIN_UNREAD &&
            catchUpSummary == null &&
            !caughtUp
        if (showCatchUp) {
            CatchMeUpBanner(
                count = unreadSnapshot ?: 0,
                loading = catchingUp,
                onClick = {
                    if (catchingUp) return@CatchMeUpBanner
                    catchingUp = true
                    catchUpError = null
                    scope.launch {
                        runCatching {
                            val count = (unreadSnapshot ?: 0).coerceIn(1, 60)
                            val latest = db.messages().latestFor(whom, count)
                            val ordered = latest.asReversed()
                            aiFeatures.catchMeUp(ordered) { patp ->
                                contactMap.displayName(patp)
                            }
                        }.onSuccess {
                            catchUpSummary = it
                            caughtUp = true
                        }
                            .onFailure { catchUpError = io.nisfeb.talon.ai.modelProblem("Couldn't catch you up", it) }
                        catchingUp = false
                    }
                },
            )
        }
        // Followed threads with new replies, which may be far up the chat.
        followedHere.count { it.unread > 0 }.takeIf { it > 0 }?.let { n ->
            io.nisfeb.talon.ui.FollowedThreadsChip(n) { threadsSheetOpen = true }
        }
        // Pinned-post banner — chat channels only, surfaces just
        // above the message list when an admin has pinned a post.
        // Subtle on purpose: surfaceVariant background, small pin
        // icon, single-line preview. Tap → scroll to the message.
        pinnedPostId?.let { pinId ->
            PinnedPostBanner(
                whom = whom,
                postId = pinId,
                db = db,
                contactMap = contactMap,
                onTap = {
                    val idx = displayRows.indexOfFirst {
                        it is ChatListItem.Message && it.row.m.id == pinId
                    }
                    if (idx >= 0) {
                        val reverseIdx = displayRows.size - 1 - idx
                        scope.launch { listState.animateScrollToItem(reverseIdx) }
                        flashMessageId = pinId
                    } else {
                        // Older than the window: take it in and go there.
                        // Not kept here at all, say so instead of a dead tap.
                        pendingJump = pinId
                        scope.launch {
                            reach(pinId)
                            kotlinx.coroutines.delay(2_000)
                            if (pendingJump == pinId) {
                                pendingJump = null
                                composerState.sendError =
                                    "Pinned message is older than what's loaded — scroll up to load more"
                            }
                        }
                    }
                },
            )
        }
        // The owner's picture behind the bubbles, down to the bottom of
        // the screen under the composer (sneagan, 2026-11-06), and the
        // look this screen read for everything drawn over it.
        Box(Modifier.weight(1f).fillMaxWidth()) {
        ChatBackdrop(chatLook)
        androidx.compose.runtime.CompositionLocalProvider(
            io.nisfeb.talon.ui.LocalChatLook provides chatLook,
            io.nisfeb.talon.ui.LocalGuardedContent provides guarded,
        ) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))) {
        Box(
            modifier = Modifier.weight(1f).fillMaxSize()
                .onGloballyPositioned { listTop = it.positionInRoot().y },
        ) {
        // Empty-state placeholder. Triggers when the refresh has
        // finished and we still have no rows — usually a
        // never-DMed peer where the ship has no writ history. We
        // keep the composer enabled below; the first send creates
        // the DM on the ship side, so "say hi" is the literal fix.
        if (!refreshing && displayRows.isEmpty()) {
            EmptyChatPlaceholder(
                label = contactMap.conversationLabel(whom),
                isDm = whom.startsWith("~"),
                unread = refreshFailed,
                modifier = Modifier.align(Alignment.Center).padding(horizontal = 24.dp),
            )
        }
        val chatDensity = io.nisfeb.talon.ui.LocalChatDensity.current
        // Admin-groups cache for the pin gate. Null until the menu's
        // first open reads it (below); we fall back to
        // "is the user the group host?" until it lands so the
        // option still appears immediately for host-admins. See
        // [io.nisfeb.talon.urbit.canPinInGroup].
        val adminGroups by repo.adminGroupsFlow.collectAsState()
        // Per-row action-menu body. Wired here so the slot's
        // closure captures repo / scope / composerState / pinned
        // state without exploding [MessageRow]'s parameter list.
        // The slot is composed only when a row's menu is expanded
        // (DropdownMenu's content composes lazily), so the
        // bookmark/pinned lookups don't run for every list row.
        val clipboardManager = LocalClipboardManager.current
        val messageActionMenuFor: @Composable (MessageEntity) -> Unit = { target ->
            val followingTarget = target.parentId == null && io.nisfeb.talon.urbit.threadCounts(
                followOfPost[target.id], io.nisfeb.talon.urbit.isDirect(whom), target.author == ourPatp,
            )
            // Read here, not at launch: a scry per group, cached 5 minutes.
            if (whom.startsWith("chat/")) LaunchedEffect(Unit) { repo.prefetchAdminGroups() }
            val isBookmarked by remember(target.whom, target.id) {
                db.bookmarks().isBookmarked(target.whom, target.id)
            }.collectAsState(initial = false)
            val canBookmark = repo.settingsSync != null

            MessageActionMenu(
                db = db,
                message = target,
                ourPatp = ourPatp,
                isChannel = whom.startsWith("chat/"),
                isBookmarked = isBookmarked,
                isPinned = pinnedPostId == target.id,
                canBookmark = canBookmark,
                canPin = whom.startsWith("chat/") && target.parentId == null &&
                    io.nisfeb.talon.urbit.canPinInGroup(
                        ourPatp = ourPatp,
                        groupFlag = contactMap.groupOfChannel(whom),
                        adminGroups = adminGroups,
                    ),
                canModerate = io.nisfeb.talon.urbit.canPinInGroup(
                    ourPatp = ourPatp,
                    groupFlag = contactMap.groupOfChannel(whom),
                    adminGroups = adminGroups,
                ),
                canQuote = whom.startsWith("chat/") && target.parentId == null,
                onDismiss = { actionTarget = null },
                onPickReaction = { emoji ->
                    actionTarget = null
                    scope.launch {
                        runCatching { repo.react(whom, target.id, emoji) }
                            .onFailure {
                                composerState.failed("react", it)
                            }
                    }
                },
                onBrowseEmoji = {
                    actionTarget = null
                    emojiPickerTarget = target
                },
                onReply = {
                    actionTarget = null
                    io.nisfeb.talon.ui.screens.ThreadOpenIntent.reply(target.id)
                    onOpenThread(target.id)
                },
                onQuote = {
                    actionTarget = null
                    composerState.pendingQuote = target
                },
                onCopy = {
                    actionTarget = null
                    val text = StoryCache.copyTextFor(target.id, target.contentJson)
                    clipboardManager.setText(AnnotatedString(text))
                },
                onCopyMarkdown = {
                    actionTarget = null
                    val md = io.nisfeb.talon.urbit.RawMarkdown
                        .fromStoryJson(target.contentJson)
                    clipboardManager.setText(AnnotatedString(md))
                },
                onCopyLink = {
                    actionTarget = null
                    // Tlon's reference for a channel post, which Tlon and Talon both show as a card.
                    clipboardManager.setText(AnnotatedString(io.nisfeb.talon.urbit.TalonLink.linkFor(target.whom, target.id, target.parentId)))
                },
                onToggleBookmark = {
                    actionTarget = null
                    scope.launch {
                        if (isBookmarked) {
                            repo.settingsSync?.removeBookmark(target.whom, target.id)
                        } else {
                            repo.settingsSync?.addBookmark(
                                target.whom,
                                target.id,
                                nowMs(),
                            )
                        }
                    }
                },
                onEdit = {
                    actionTarget = null
                    // Into the composer, not a dialog: same keyboard,
                    // same autocomplete, and the conversation stays
                    // visible behind what you are changing.
                    composerState.beginEdit(
                        target.id, target.sentMs, target.contentJson,
                        io.nisfeb.talon.urbit.editableText(target.contentJson),
                    )
                },
                onDelete = {
                    actionTarget = null
                    confirmingDelete = target
                },
                onReport = {
                    actionTarget = null
                    confirmingReport = target
                },
                onPublish = {
                    actionTarget = null
                    publishTarget = target
                },
                onMakeEvent = calendar?.takeIf { calendarHere }?.let {
                    { actionTarget = null; calendarTarget = FromMessage.Event to target }
                },
                onMakeTask = calendar?.takeIf { calendarHere }?.let {
                    { actionTarget = null; calendarTarget = FromMessage.Task to target }
                },
                followLabel = if (target.parentId != null) null else if (followingTarget) "Unfollow thread" else "Follow thread",
                onToggleFollow = {
                    actionTarget = null
                    scope.launch {
                        runCatching { repo.setFollow(whom, target.id, !followingTarget) }
                            .onFailure { composerState.failed("follow", it) }
                    }
                },
                onTogglePin = {
                    val wasPinned = pinnedPostId == target.id
                    actionTarget = null
                    scope.launch {
                        runCatching {
                            if (wasPinned) repo.unpinPost(whom)
                            else repo.pinPost(whom, target.id)
                        }.onFailure {
                            composerState.failed("pin", it)
                        }
                    }
                },
            )
        }

        var revealedBlockedIds by remember(whom) { mutableStateOf<Set<String>>(emptySet()) }

        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                horizontal = chatDensity.chatHorizontalPadding,
                vertical = chatDensity.chatVerticalPadding,
            ),
            reverseLayout = true,
            verticalArrangement = Arrangement.spacedBy(chatDensity.messageSpacing),
        ) {
            // `/party` roll call: a local, greyed note under the newest
            // message. Never sent; tap to dismiss.
            if (partyNoteOpen && partyStatus != null) {
                item(key = "__party", contentType = "party-note") {
                    PartyNoteRow(partyStatus, onDismiss = { partyNoteOpen = false })
                }
            }
            items(
                items = displayRows.asReversed(),
                key = { it.key },
                contentType = { it.contentType },
            ) { item ->
                when (item) {
                    is ChatListItem.DateDivider -> DateDividerRow(item.label)
                    is ChatListItem.UnreadDivider ->
                        io.nisfeb.talon.ui.UnreadDividerRow()
                    is ChatListItem.Message -> {
                        val rowMsg = item.row.m
                        MessageRow(
                            row = item.row,
                            ourPatp = ourPatp,
                            contactMap = contactMap,
                            http = http,
                            menuExpanded = actionTarget?.id == rowMsg.id,
                            onMenuExpand = { if (!guarded) actionTarget = rowMsg },
                            onMenuDismiss = { actionTarget = null },
                            actionMenu = {
                                // Per-row menu body. State lookups
                                // (bookmark flag) live in here so they
                                // only fire for the row whose menu is
                                // open. All callbacks dismiss via
                                // `actionTarget = null` to mirror the
                                // old bottom-sheet's auto-close.
                                messageActionMenuFor(rowMsg)
                            },
                            // A thread has a composer of its own, and a reply accepts.
                            onOpenThread = if (guarded) { _ -> } else onOpenThreadForMessage,
                            // A request answers nothing and opens nothing of theirs.
                            onSwipe = if (guarded) { _ -> } else onSwipeMessage,
                            onReactionTap = if (guarded) { _, _, _ -> } else onReactionForMessage,
                            onReactionLongPress = { reactions ->
                                reactionDetailsTarget = reactions
                            },
                            onMentionTap = if (guarded) { _ -> } else onMentionTap,
                            onLinkTap = if (guarded) { _ -> } else onLinkTap,
                            onImageTap = if (guarded) { _ -> } else currentOnOpenImage,
                            onAvatarTap = if (guarded) { _ -> } else onAvatarTap,
                            flashAmber = item.row.m.id == flashMessageId,
                            bubbles = chatBubbles,
                            bubbleKind = io.nisfeb.talon.ui.bubbleKindOf(item.row.m.author, ourPatp, book),
                            revealedBlocked = rowMsg.id in revealedBlockedIds,
                            onToggleRevealBlocked = {
                                revealedBlockedIds = if (rowMsg.id in revealedBlockedIds) {
                                    revealedBlockedIds - rowMsg.id
                                } else {
                                    revealedBlockedIds + rowMsg.id
                                }
                            },
                        )
                    }
                }
            }
        }

        // Overlay at the top of the list rather than a LazyColumn footer item:
        // keeps the loading indicator visible on slow ships for both short and
        // long chats without shifting short-chat messages down by ~40 px or
        // mutating LazyColumn's visibleItemsInfo (which caused a feedback loop).
        if (paginating) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 8.dp),
            ) {
                CircularProgressIndicator(
                    Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                )
            }
        }

        // Jump to the newest message. Only while the user is away from
        // the bottom; a snap, not an animated scroll.
        if (!isPinnedToBottom) {
            io.nisfeb.talon.ui.SmallFloatingActionButton(
                onClick = { scope.launch { listState.scrollToItem(0) } },
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 16.dp, bottom = 12.dp),
            ) {
                Icon(
                    Icons.Filled.KeyboardArrowDown,
                    contentDescription = "Jump to latest",
                )
            }
        }
        } // close empty-state Box
        TypingIndicator(whom = whom, repo = repo, contactMap = contactMap)
        if (request == true) DmRequestBar(
            who = contactMap.conversationLabel(whom),
            problem = requestProblem,
            busy = requestBusy,
            onAccept = { answerRequest("Couldn't accept the request", leave = false) { repo.acceptDmInvite(whom) } },
            onDecline = { answerRequest("Couldn't decline the request", leave = true) { repo.declineDmInvite(whom) } },
            onBlock = { answerRequest("Couldn't block them", leave = true) { repo.blockShip(whom) } },
        ) else io.nisfeb.talon.ui.ChatComposer(
            state = composerState,
            db = db,
            repo = repo,
            http = http,
            drafts = drafts,
            whom = whom,
            contactMap = contactMap,
            allShips = allShips,
            canSend = canSend,
            hideComposerButtons = hideComposerButtons,
            placeholder = "Message",
            locationProvider = locationProvider,
            voiceComposer = voiceComposer,
            voicePlayer = voicePlayer,
            onSlashMic = onSlashMic,
            onSlashCall = onStartCall,
            onSlashTrunk = onSlashTrunk,
            onSlashParty = if (partyStatus != null) {
                { partyNoteOpen = true; onSlashParty?.invoke() }
            } else {
                null
            },
            powerFeaturesEnabled = powerFeaturesEnabled,
            // Up-arrow-on-empty-composer edits your most recent
            // message. Same predicate as the Edit menu action
            // (mine, channel chat, top-level) so it can only open
            // an edit the action menu would also allow. Null on
            // non-channel chats — %chat DMs ignore edit pokes.
            // Waited for by the composer, which keeps the edit until it lands;
            // the write itself is on the repo's scope.
            onSaveEdit = { target, newText ->
                repo.edit(
                    whom = whom,
                    postId = target.postId,
                    text = newText,
                    originalSentMs = target.originalSentMs,
                    originalContentJson = target.originalContentJson,
                )
            },
            onEditLast = if (whom.startsWith("chat/")) {
                {
                    rows.asSequence()
                        .filterIsInstance<ChatListItem.Message>()
                        .map { it.row.m }
                        // Not one the ship has yet: there is no post of that id to edit.
                        .filter { it.author == ourPatp && it.parentId == null && !isLocalOnly(it.id) }
                        .maxByOrNull { it.sentMs }
                        ?.let { target ->
                            composerState.beginEdit(
                                target.id, target.sentMs, target.contentJson,
                                io.nisfeb.talon.urbit.editableText(target.contentJson),
                            )
                        }
                }
            } else null,
            onBeforeLocalEcho = {
                // Capture the row count synchronously BEFORE the
                // optimistic upsert can land, then bump the
                // force-bottom tick. The self-send-scroll
                // heuristic uses these to detect "the user just
                // sent" and snap to bottom regardless of how far
                // up they had scrolled. Setting the baseline here
                // (vs. inside a LaunchedEffect) is load-bearing —
                // see decideAutoScroll's docs and the rc23 fix.
                pendingSendBaselineSize = rows.size
                forceBottomTick += 1
            },
            strategy = dmStrategy,
        )
        } // the column over the picture
        } // the look's provider
        } // the picture's box
    }

    reactionDetailsTarget?.let { reactions ->
        io.nisfeb.talon.ui.ReactionDetailsSheet(
            reactions = reactions,
            contactMap = contactMap,
            onDismiss = { reactionDetailsTarget = null },
            onOpenProfile = { ship ->
                reactionDetailsTarget = null
                profileSheetShip = ship
            },
        )
    }

    emojiPickerTarget?.let { target ->
        val frequent by remember {
            db.reactionUsage().streamTop(16)
        }.collectAsState(initial = emptyList())
        io.nisfeb.talon.ui.ReactionPickerSheet(
            frequent = frequent.map { it.shortcode },
            onPick = { code ->
                emojiPickerTarget = null
                scope.launch {
                    runCatching { repo.react(whom, target.id, code) }
                        .onFailure { composerState.failed("react", it) }
                }
            },
            onDismiss = { emojiPickerTarget = null },
        )
    }

    profileSheetShip?.let { ship ->
        // Pull the live entity rather than reading from contactMap:
        // the upstream contactMap flow now suppresses status-only
        // emissions for perf, so contactMap.contact(ship)?.status
        // can be stale by minutes. The profile sheet is the one
        // surface that wants fresh status / bio.
        val freshContact by remember(ship) {
            db.contacts().streamOne(ship)
        }.collectAsState(initial = null)
        val bookContacts by repo.bookContacts.collectAsState()
        ContactProfileSheet(
            ship = ship,
            self = ship == ourPatp,
            contact = freshContact,
            isInBook = ship in bookContacts,
            // On the repo's scope, so leaving the chat keeps the write; and
            // said when it does not land, where it used to go silently.
            onAddContact = {
                val target = ship
                profileSheetShip = null
                scope.launch {
                    runCatching { repo.carry { repo.addContact(target) } }
                        .onFailure { composerState.failed("add contact", it) }
                }
            },
            onRemoveContact = {
                val target = ship
                profileSheetShip = null
                scope.launch {
                    runCatching { repo.carry { repo.removeContact(target) } }
                        .onFailure { composerState.failed("remove contact", it) }
                }
            },
            onMessage = {
                profileSheetShip = null
                currentOnOpenConversation(ship)
            },
            onEditSelf = {
                profileSheetShip = null
                onOpenSelfProfile()
            },
            onDismiss = { profileSheetShip = null },
        )
    }


    catchUpSummary?.let { summary ->
        AlertDialog(
            onDismissRequest = { catchUpSummary = null },
            title = { Text("Catch me up") },
            text = { Text(summary, style = MaterialTheme.typography.bodyMedium) },
            confirmButton = {
                TextButton(onClick = { catchUpSummary = null }) { Text("Got it") }
            },
        )
    }

    catchUpError?.let { err ->
        AlertDialog(
            onDismissRequest = { catchUpError = null },
            title = { Text("Catch me up failed") },
            text = { io.nisfeb.talon.ui.ProblemLine(err) },
            confirmButton = {
                TextButton(onClick = { catchUpError = null }) { Text("OK") }
            },
            dismissButton = if (onTopUp != null && io.nisfeb.talon.ui.isArmillaryPurchaseSupported && io.nisfeb.talon.ai.isOutOfCredit(err.line)) ({
                TextButton(onClick = { catchUpError = null; onTopUp() }) { Text("Top up") }
            }) else null,
        )
    }

    confirmingDelete?.let { target ->
        DeleteMessageDialog(
            mine = target.author == ourPatp,
            onDelete = {
                confirmingDelete = null
                scope.launch {
                    runCatching { repo.delete(whom, target.id, target.parentId) }
                        .onFailure { composerState.failed("delete", it) }
                }
            },
            onDismiss = { confirmingDelete = null },
        )
    }

    confirmingReport?.let { target ->
        AlertDialog(
            onDismissRequest = { confirmingReport = null },
            title = { Text("Report message?") },
            text = {
                Text(
                    "Sends this message to the group's admins for review. " +
                        "They'll see who reported it.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val toReport = target
                    confirmingReport = null
                    val flag = contactMap.groupOfChannel(whom)
                    if (flag == null) {
                        composerState.sendError = "report failed: no group for this channel"
                    } else {
                        scope.launch {
                            runCatching {
                                repo.reportMessage(flag, whom, toReport.id, toReport.parentId)
                            }.onSuccess {
                                composerState.sendError = "Reported to the group's admins"
                            }.onFailure {
                                composerState.failed("report", it)
                            }
                        }
                    }
                }) { Text("Report") }
            },
            dismissButton = {
                TextButton(onClick = { confirmingReport = null }) { Text("Cancel") }
            },
        )
    }

    publishTarget?.let { target ->
        val publishShipUrl = io.nisfeb.talon.ui.LocalShipUrl.current
        val publishCookie = io.nisfeb.talon.ui.LocalShipCookie.current
        var title by remember(target.id) {
            mutableStateOf(
                androidx.compose.ui.text.input.TextFieldValue(
                    io.nisfeb.talon.urbit.StoryCache.textFor(target.id, target.contentJson)
                        .lineSequence().firstOrNull { it.isNotBlank() }?.take(60) ?: "Note",
                ),
            )
        }
        var publishing by remember(target.id) { mutableStateOf(false) }
        var resultUrb by remember(target.id) { mutableStateOf<String?>(null) }
        var pubError by remember(target.id) { mutableStateOf<io.nisfeb.talon.util.Problem?>(null) }
        AlertDialog(
            onDismissRequest = { if (!publishing) publishTarget = null },
            title = { Text(if (resultUrb != null) "Published to Lattice" else "Publish to Lattice") },
            text = {
                val urb = resultUrb
                if (urb != null) {
                    Text("Published at\n\n$urb")
                } else {
                    androidx.compose.foundation.layout.Column(
                        verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            "Publishes this message and its thread replies as a " +
                                "note on your own Groundwire node.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        OutlinedTextField(
                            value = title,
                            onValueChange = { title = it },
                            label = { Text("Title") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        pubError?.let { io.nisfeb.talon.ui.ProblemLine(it) }
                    }
                }
            },
            confirmButton = {
                val urb = resultUrb
                if (urb != null) {
                    TextButton(onClick = {
                        val cur = composerState.draft.text
                        composerState.draft = androidx.compose.ui.text.input.TextFieldValue(
                            if (cur.isBlank()) urb else "$cur $urb",
                        )
                        publishTarget = null
                    }) { Text("Add link to message") }
                } else {
                    TextButton(
                        enabled = !publishing && title.text.isNotBlank() &&
                            publishShipUrl != null && publishCookie != null,
                        onClick = {
                            publishing = true
                            pubError = null
                            val ttl = title.text.trim()
                            scope.launch {
                                runCatching {
                                    val s = publishShipUrl!!
                                    val replies = db.messages().repliesSnapshot(whom, target.id)
                                    val entries = (listOf(target) + replies).map {
                                        io.nisfeb.talon.urbit.StoryToGemtext.Entry(
                                            byline = contactMap.displayName(it.author) +
                                                " · " + io.nisfeb.talon.util.formatMonthDayClock(it.sentMs),
                                            contentJson = it.contentJson,
                                        )
                                    }
                                    val gemtext =
                                        io.nisfeb.talon.urbit.StoryToGemtext.thread(ttl, entries)
                                    val slug = io.nisfeb.talon.urbit.LatticePublish.slug(ttl, target.id)
                                    io.nisfeb.talon.urbit.LatticePublish.publish(
                                        http, s, ourPatp, publishCookie!!, slug, gemtext,
                                    )
                                }.onSuccess { resultUrb = it }
                                    .onFailure {
                                        pubError = io.nisfeb.talon.util.problemOf("Couldn't publish", it)
                                    }
                                publishing = false
                            }
                        },
                    ) { Text(if (publishing) "Publishing…" else "Publish") }
                }
            },
            dismissButton = {
                TextButton(onClick = { if (!publishing) publishTarget = null }) {
                    Text(if (resultUrb != null) "Done" else "Cancel")
                }
            },
        )
    }

    if (threadsSheetOpen) {
        io.nisfeb.talon.ui.FollowedThreadsSheet(
            rows = followedHere,
            contactMap = contactMap,
            onOpen = { row ->
                threadsSheetOpen = false
                row.lastReplyId?.let { onOpenThreadAt(row.parentPostId, it) } ?: onOpenThread(row.parentPostId)
            },
            onDismiss = { threadsSheetOpen = false },
        )
    }
}

@OptIn(
    ExperimentalFoundationApi::class,
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class,
)
@Composable
private fun MessageRow(
    row: DisplayRow,
    ourPatp: String,
    contactMap: ContactMap,
    http: HttpClient,
    /** True when this row's action menu is open. Source of truth is
     *  the screen-level `actionTarget` so opening one menu auto-closes
     *  any other. */
    menuExpanded: Boolean,
    /** Mark this row as the one whose action menu should be open.
     *  Fires from the trailing "⋯" tap AND from desktop right-click on
     *  the row chrome. */
    onMenuExpand: () -> Unit,
    /** Clear the open-menu marker (DropdownMenu dismiss). */
    onMenuDismiss: () -> Unit,
    /** Body of the row's action menu — invoked inside a [DropdownMenu]
     *  anchored to the trailing "⋯" button. Composed only when
     *  [menuExpanded] becomes true, so the per-target state lookups
     *  (bookmark flag, pin state) don't run for every row in the list. */
    actionMenu: @Composable () -> Unit,
    onOpenThread: (MessageEntity) -> Unit,
    /** A swipe across the row: a quote or the thread, per the setting. */
    onSwipe: (MessageEntity) -> Unit,
    onReactionTap: (MessageEntity, List<ReactionEntity>, String) -> Unit,
    /** Long-press / right-click on any reaction chip — surfaces the
     *  per-reactor breakdown so the user can see who reacted with
     *  what without long-pressing the message itself. Where a pointer
     *  hovers, the chip also names them in a tip. */
    onReactionLongPress: (List<ReactionEntity>) -> Unit,
    onMentionTap: (String) -> Unit,
    onLinkTap: (String) -> Unit,
    onImageTap: (String) -> Unit,
    onAvatarTap: (String) -> Unit,
    flashAmber: Boolean = false,
    /** Bubbles, or the classic rows: [io.nisfeb.talon.ui.UiSettings.chatBubbles]. */
    bubbles: Boolean = true,
    /** Whose words, for the bubble's colour. */
    bubbleKind: io.nisfeb.talon.ui.BubbleKind = io.nisfeb.talon.ui.BubbleKind.Theirs,
    /** Whether the owner chose "Show" on this blocked user's message. */
    revealedBlocked: Boolean = false,
    onToggleRevealBlocked: (() -> Unit)? = null,
) {
    val m = row.m
    val chatDensity = io.nisfeb.talon.ui.LocalChatDensity.current
    val authorBlocked = io.nisfeb.talon.ui.isBlockedAuthor(m.author)
    var localRevealed by remember(m.id) { mutableStateOf(false) }
    val revealed = if (onToggleRevealBlocked != null) revealedBlocked else localRevealed
    val toggleReveal: () -> Unit = onToggleRevealBlocked ?: { localRevealed = !localRevealed }
    if (authorBlocked && !revealed) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    top = if (row.showHeader) chatDensity.messageHeaderTopPadding else chatDensity.messageGroupedTopPadding,
                    bottom = if (chatDensity.mode == io.nisfeb.talon.ui.Density.Compact) 1.dp else 2.dp,
                    start = if (bubbles) 8.dp else 0.dp,
                    end = if (bubbles) 8.dp else 0.dp,
                ),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            io.nisfeb.talon.ui.BlockedContentNotice(
                kind = io.nisfeb.talon.ui.BlockedContentKind.Message,
                onShow = toggleReveal,
            )
            if (row.replyCount > 0) {
                io.nisfeb.talon.ui.ThreadIndicator(
                    count = row.replyCount,
                    lastSentMs = row.lastReplySentMs,
                    lastAuthor = row.lastReplyAuthor,
                    contactMap = contactMap,
                    nowMs = nowMs(),
                    onClick = { onOpenThread(m) },
                    hasUnread = row.threadHasUnread,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
        return
    }
    val parts = remember(m.id, m.contentJson) { StoryCache.partsFor(m.id, m.contentJson) }
    val stamp = remember(m.sentMs) { formatMonthDayClock(m.sentMs) }
    val clock = remember(m.sentMs) { io.nisfeb.talon.util.formatClock(m.sentMs) }
    val mine = m.author == ourPatp
    val authorLabel = remember(m.author, contactMap) { contactMap.displayName(m.author) }
    val grouped = remember(row.reactions) {
        // Normalize on read too: rows stored before we normalized on write
        // still carry FE0F, and would otherwise render as a separate chip.
        row.reactions.groupBy { ReactionPalette.normalize(it.emoji) }
            .map { (emoji, rs) -> Triple(emoji, rs.size, rs.any { it.author == ourPatp }) }
    }

    val offsetX = remember { androidx.compose.runtime.mutableStateOf(0f) }
    val isPending = remember(m.id) { isLocalOnly(m.id) }

    val flashAlpha = remember(m.id) { Animatable(0f) }
    LaunchedEffect(flashAmber) {
        if (flashAmber) {
            flashAlpha.snapTo(1f)
            flashAlpha.animateTo(0f, tween(5_000, easing = LinearEasing))
        }
    }
    val flashColor = Color(0xFFFFC107).copy(alpha = 0.30f * flashAlpha.value)

    // Desktop only: track row hover so the trailing "⋯" can reveal on
    // hover (the touch path opens the menu by tapping the row instead).
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    val tapOpens = LocalTapOpensMenu.current
    val tapAt = remember { TapPoint() }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .hoverable(interactionSource)
            .background(flashColor)
            // Accent tint while this message's menu is open, plus a subtle
            // hover tint (desktop) so it's clear which message the trailing
            // "⋯" acts on when rows are short or the window is wide.
            .background(
                when {
                    // In bubbles the row is the window's width, and a tint
                    // across all of it said little: the "⋯" beside the bubble
                    // says which message the pointer is on (sneagan).
                    bubbles -> Color.Transparent
                    menuExpanded -> MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
                    hovered -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.05f)
                    else -> Color.Transparent
                },
            )
            // Touch only: a left-tap anywhere on the row opens the action
            // menu (children that handle their own taps — avatar, reactions,
            // thread pill, images, links — consume first). On desktop this
            // clickable is OFF so a left-press-drag reaches the message
            // text's SelectionContainer instead of being swallowed and
            // popping the menu on mouse-up; desktop opens the menu via
            // right-click below. (isTapToOpenMenuSupported) The press is
            // noted first, so the menu opens at the finger.
            .then(
                if (tapOpens) {
                    Modifier.tapPoint(tapAt).clickable { onMenuExpand() }
                } else Modifier,
            )
            .onSecondaryClick { onMenuExpand() }
            .graphicsLayer {
                translationX = offsetX.value
                alpha = if (isPending) 0.55f else 1f
            }
            // The swipe is a touch gesture only. On desktop
            // the row-level horizontal-drag detector competed with
            // child clicks — a click with a few px of horizontal drift
            // got claimed as a sub-threshold swipe and the child's
            // click (link, reaction, ⋯, thread pill) was cancelled, so
            // they read as dead. Gated off on desktop via
            // isTouchSwipeNavSupported; mouse users use the pill / ⋯ /
            // right-click instead.
            .then(
                if (io.nisfeb.talon.ui.isTouchSwipeNavSupported) {
                    // Leftward only: a drag to the right is the swipe back.
                    Modifier.leftwardDrag(
                        m.id,
                        onDrag = { dx ->
                            offsetX.value = (offsetX.value + dx)
                                .coerceIn(-SWIPE_REPLY_MAX_PX, 0f)
                        },
                        onEnd = {
                            val fired = offsetX.value < -SWIPE_REPLY_THRESHOLD_PX
                            offsetX.value = 0f
                            if (fired) onSwipe(m)
                        },
                        onCancel = {
                            offsetX.value = 0f
                        },
                    )
                } else Modifier,
            )
            .then(
                if (bubbles) Modifier.padding(
                    top = if (row.showHeader) chatDensity.messageHeaderTopPadding else chatDensity.messageGroupedTopPadding,
                    start = 4.dp,
                    end = 4.dp,
                )
                else Modifier.padding(
                    top = if (row.showHeader) chatDensity.messageHeaderTopPadding else chatDensity.messageGroupedTopPadding,
                    bottom = if (chatDensity.mode == io.nisfeb.talon.ui.Density.Compact) 1.dp else 2.dp,
                ),
            ),
        // Bubbles blend the big messengers' shared shape: ours on the right
        // in a soft accent bubble, theirs on the left in grey with the
        // avatar beside the first of a run, the time inside the bubble.
        // The avatar at the run's top: at the foot of its first message it
        // sat down by the second (sneagan, 2026-11-08).
        // Rows put every message on the left under its author and time.
        horizontalArrangement = when {
            !bubbles -> Arrangement.spacedBy(chatDensity.messageRowHorizontalGap)
            mine -> Arrangement.End
            else -> Arrangement.spacedBy((chatDensity.messageRowHorizontalGap - 2.dp).coerceAtLeast(4.dp))
        },
        verticalAlignment = Alignment.Top,
    ) {
        val onRight = bubbles && mine
        if (!onRight) MessageAvatar(m.author, contactMap, row.showHeader) { onAvatarTap(m.author) }
        if (onRight) MessageActionsDots(hovered, menuExpanded, onMenuExpand, Modifier.align(Alignment.Top))
        Column(
            modifier = if (bubbles) Modifier.weight(1f, fill = false).widthIn(max = 560.dp) else Modifier.weight(1f),
            horizontalAlignment = if (onRight) Alignment.End else Alignment.Start,
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            val body: @Composable () -> Unit = {
                StoryRenderer(
                    parts = parts,
                    onMentionTap = onMentionTap,
                    onLinkTap = onLinkTap,
                    onImageTap = onImageTap,
                    reactions = row.reactions,
                    ourPatp = ourPatp,
                    // A poll the ship has not taken yet has no post to vote on.
                    onPollVote = if (isPending) null else { emoji -> onReactionTap(m, row.reactions, emoji) },
                    // Touch only: tapping the message text (off any link) opens
                    // the action menu — same as tapping the row background. Null
                    // on desktop so a left-press-drag in text selects rather than
                    // opening the menu (right-click opens it instead).
                    onMessageTap = if (tapOpens) onMenuExpand else null,
                )
            }
            // Only a post that could run long is measured for a fold.
            val folded: @Composable () -> Unit = {
                if (remember(parts) { io.nisfeb.talon.ui.mightFold(parts) }) {
                    io.nisfeb.talon.ui.FoldLongPost(m.id, hasMedia = remember(parts) { io.nisfeb.talon.ui.hasMedia(parts) }, content = body)
                } else body()
            }
            if (bubbles) {
                io.nisfeb.talon.ui.MessageBubble(bubbleKind, chromeless = remember(parts) { io.nisfeb.talon.ui.isStickerOnly(parts) }) {
                    // Their name opens the first bubble of a run wherever
                    // more than one other person talks: a group's channel
                    // or a club. In a 1:1 DM, only when it says more than
                    // the name (a bot that is offline). Ours need none.
                    val nameLine = contactMap.byline(m.author, authorLabel, "").removeSuffix(" · ")
                    // In the bubble's own ink, softened: a theme or a
                    // background can make the bubble any colour.
                    val quiet = androidx.compose.material3.LocalContentColor.current.copy(alpha = 0.72f)
                    if (!mine && row.showHeader && (!m.whom.startsWith("~") || nameLine != authorLabel)) {
                        Text(
                            nameLine,
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold),
                            color = quiet,
                            modifier = Modifier.padding(bottom = 2.dp),
                        )
                    }
                    folded()
                    // A link's card is part of the message that posted it:
                    // under the bubble it read as a second bubble.
                    MessageLinkCards(parts, http, onLinkTap)
                    // The time inside the bubble, at its foot, with the
                    // send state beside it.
                    Row(
                        modifier = Modifier.align(Alignment.End).padding(top = 1.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(clock, style = MaterialTheme.typography.labelSmall, color = quiet)
                        if (m.status == "pending") SendingIcon()
                    }
                }
            } else {
                if (row.showHeader) {
                    MessageByline(
                        author = m.author,
                        authorLabel = authorLabel,
                        stamp = stamp,
                        contactMap = contactMap,
                        pending = m.status == "pending",
                    )
                }
                folded()
            }
            SendStateNote(m.status)
            if (authorBlocked && revealed) io.nisfeb.talon.ui.HideBlockedButton(onHide = toggleReveal)
            if (!bubbles) MessageLinkCards(parts, http, onLinkTap)
            if (grouped.isNotEmpty()) {
                FlowRow(
                    modifier = Modifier.padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    grouped.forEach { (emoji, count, mine) ->
                        ReactionChip(
                            emoji = emoji,
                            count = count,
                            mine = mine,
                            reactors = io.nisfeb.talon.ui.reactorsLine(
                                row.reactions.filter { ReactionPalette.normalize(it.emoji) == emoji }.map { it.author },
                                ourPatp,
                            ) { contactMap.displayName(it) },
                            onClick = { onReactionTap(m, row.reactions, emoji) },
                            onLongClick = { onReactionLongPress(row.reactions) },
                        )
                    }
                }
            }
            if (row.replyCount > 0) {
                // Thread indicator on its own row below reactions —
                // avatar + count + relative time is wider than a
                // reaction chip and reads better as a standalone
                // affordance than inline among the emoji.
                io.nisfeb.talon.ui.ThreadIndicator(
                    count = row.replyCount,
                    lastSentMs = row.lastReplySentMs,
                    lastAuthor = row.lastReplyAuthor,
                    contactMap = contactMap,
                    nowMs = nowMs(),
                    onClick = { onOpenThread(m) },
                    hasUnread = row.threadHasUnread,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            // Action menu. On touch, opened by a single tap on the row (see
            // the gated row clickable + the StoryRenderer onMessageTap above),
            // at the finger. On desktop, anchored to the message and opened
            // by the trailing hover "⋯" below (left-click/drag is reserved for
            // text selection, and right-click is eaten by the text's
            // SelectionContainer).
            if (tapOpens) {
                if (menuExpanded) TouchMenuPopup(tapAt, onMenuDismiss) { actionMenu() }
            } else androidx.compose.material3.DropdownMenu(
                expanded = menuExpanded,
                onDismissRequest = onMenuDismiss,
                // Narrower, and set off from the chat behind it: its own
                // raised colour and a hairline edge, as the menu's own (on
                // its inner column they lost the menu's rounded corners).
                modifier = Modifier.widthIn(min = 200.dp, max = 260.dp),
                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                actionMenu()
            }
        }
        if (!onRight) MessageActionsDots(hovered, menuExpanded, onMenuExpand, Modifier.align(Alignment.Top))
    }
}

/**
 * The poster's picture beside the first message of their run, and its
 * width kept empty beside the rest. Shared by the chat and the thread.
 */
@Composable
internal fun MessageAvatar(author: String, contactMap: ContactMap, show: Boolean, onClick: () -> Unit) {
    val size = io.nisfeb.talon.ui.LocalChatDensity.current.messageAvatarSize
    if (!show) {
        Spacer(Modifier.width(size))
        return
    }
    Avatar(
        label = remember(author, contactMap) { contactMap.displayName(author) },
        url = remember(author, contactMap) { contactMap.avatar(author) },
        colorHex = remember(author, contactMap) { contactMap.shipColor(author) },
        size = size,
        onClick = onClick,
    )
}

/**
 * Slack-style row header: bold sender name in primary ink with the timestamp
 * (and any bot-offline status) quietly beside it, rendered in a single
 * AnnotatedString so semantics and search keep the exact [ContactMap.byline].
 * Shared by the chat and the thread.
 */
@Composable
internal fun MessageByline(
    author: String,
    authorLabel: String,
    stamp: String,
    contactMap: ContactMap,
    pending: Boolean,
) {
    val full = remember(author, authorLabel, stamp, contactMap) {
        contactMap.byline(author, authorLabel, stamp)
    }
    val nameStyle = androidx.compose.ui.text.SpanStyle(
        fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurface,
        fontSize = MaterialTheme.typography.bodyMedium.fontSize,
    )
    val metaStyle = androidx.compose.ui.text.SpanStyle(
        fontWeight = androidx.compose.ui.text.font.FontWeight.Normal,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        fontSize = MaterialTheme.typography.labelSmall.fontSize,
    )
    val styled = remember(full, authorLabel, nameStyle, metaStyle) {
        androidx.compose.ui.text.buildAnnotatedString {
            val split = authorLabel.length.coerceAtMost(full.length)
            append(full)
            if (split > 0) addStyle(nameStyle, 0, split)
            if (split < full.length) addStyle(metaStyle, split, full.length)
        }
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            styled,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (pending) SendingIcon()
    }
}

/**
 * The cards under a message for its first web, urb:// and furum links.
 * Shared by the chat and the thread. A request's links are not fetched
 * for a card ([io.nisfeb.talon.ui.LocalGuardedContent]).
 */
@Composable
internal fun MessageLinkCards(parts: List<io.nisfeb.talon.urbit.StoryPart>, http: HttpClient, onLinkTap: (String) -> Unit) {
    val guarded = io.nisfeb.talon.ui.LocalGuardedContent.current
    val firstLink = remember(parts) { firstLinkUrl(parts) }.takeUnless { guarded }
    if (firstLink != null) {
        LinkPreviewCard(url = firstLink, http = http, onOpen = onLinkTap, modifier = Modifier.padding(top = 6.dp))
    }
    val firstUrb = remember(parts) { io.nisfeb.talon.ui.firstUrbUrl(parts) }.takeUnless { guarded }
    if (firstUrb != null) {
        io.nisfeb.talon.ui.UrbUnfurlCard(urbUrl = firstUrb, onOpen = onLinkTap, modifier = Modifier.padding(top = 6.dp))
    }
    val firstFurum = remember(parts) { io.nisfeb.talon.ui.firstFurumLink(parts) }.takeUnless { guarded }
    if (firstFurum != null) {
        io.nisfeb.talon.ui.FurumCard(link = firstFurum, http = http, onOpen = onLinkTap, modifier = Modifier.padding(top = 6.dp))
    }
}

/**
 * Desktop affordance: a hover-revealed "⋯" beside the bubble is the
 * reliable way to open the menu when tap-to-open is off (selection owns
 * left-drag; SelectionContainer swallows the row's right-click). A plain
 * Icon, not IconButton, so short rows keep their height; alpha-toggled so
 * the slot never shifts.
 */
@Composable
internal fun MessageActionsDots(hovered: Boolean, menuExpanded: Boolean, onMenuExpand: () -> Unit, modifier: Modifier = Modifier) {
    if (LocalTapOpensMenu.current) return
    Icon(
        Icons.Filled.MoreVert,
        contentDescription = "Message actions",
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
        // At the top of the bubble, beside its first line, where the eye
        // (and the tests) look for it.
        modifier = modifier
            .alpha(if (hovered || menuExpanded) 1f else 0f)
            .clip(RoundedCornerShape(6.dp))
            .clickable(onClick = onMenuExpand)
            .padding(2.dp)
            .size(20.dp),
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ReactionChip(
    emoji: String,
    count: Int,
    mine: Boolean,
    /** Who reacted, for the hover tip ("You, Alice and Bob"). */
    reactors: String,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
) {
    val sticker = remember(emoji) { io.nisfeb.talon.urbit.decodeStickerReaction(emoji) }
    val guarded = io.nisfeb.talon.ui.LocalGuardedContent.current
    // Names on hover where there is a pointer; a phone keeps the long press.
    io.nisfeb.talon.ui.HoverTip(reactors) { Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .selectedLook(mine, RoundedCornerShape(12.dp), rest = MaterialTheme.colorScheme.surfaceVariant)
            .combinedClickableWithSecondary(
                onClick = onClick,
                onLongClick = onLongClick,
            )
            .padding(
                horizontal = if (sticker != null) 8.dp else 10.dp,
                vertical = if (sticker != null) 3.dp else 4.dp,
            ),
    ) {
        if (sticker != null && !guarded) {
            val uiSettings = io.nisfeb.talon.ui.LocalUiSettings.current
            val animateStickers = if (uiSettings != null) {
                uiSettings.animateStickers.collectAsState().value
            } else true
            val platformContext = coil3.compose.LocalPlatformContext.current
            // Separate memory-cache key for the tiny 24dp chip so Coil decodes a
            // mipmapped chip-sized bitmap instead of handing back a 168dp chat
            // sticker (7x shrink on Compose's strict=true Skia canvas aliases).
            val model = remember(sticker.src, animateStickers, platformContext) {
                coil3.request.ImageRequest.Builder(platformContext)
                    .data(sticker.src)
                    .memoryCacheKey("${sticker.src}#chip${if (animateStickers) "" else "-static"}")
                    .apply { if (!animateStickers) extras[io.nisfeb.talon.ui.ANIMATE_IMAGE_EXTRA] = false }
                    .build()
            }
            coil3.compose.AsyncImage(
                model = model,
                contentDescription = io.nisfeb.talon.urbit.stickerPlainText(sticker.emoji),
                contentScale = androidx.compose.ui.layout.ContentScale.Fit,
                filterQuality = androidx.compose.ui.graphics.FilterQuality.Medium,
                error = androidx.compose.ui.graphics.vector.rememberVectorPainter(io.nisfeb.talon.ui.icons.TalonIcons.BrokenImage),
                modifier = Modifier.size(24.dp),
            )
        } else {
            Text(
                sticker?.emoji ?: ReactionPalette.display(emoji),
                fontFamily = io.nisfeb.talon.ui.EmojiFontFamily,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        if (count > 1) {
            Text(
                " $count",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    } }
}

/**
 * Subtle pinned-post banner above the channel message list. Renders
 * `surfaceVariant` instead of the loud `secondaryContainer` an earlier
 * draft used (per user feedback "make it more subtle"); a small pin
 * icon plus a one-line preview is enough to advertise that something
 * is pinned without competing with the messages below.
 */
@Composable
private fun PinnedPostBanner(
    whom: String,
    postId: String,
    db: AppDatabase,
    contactMap: ContactMap,
    onTap: () -> Unit,
) {
    val message by remember(whom, postId) {
        db.messages().streamOne(whom, postId)
    }.collectAsState(initial = null)
    val m = message ?: return
    val blocked = io.nisfeb.talon.ui.isBlockedAuthor(m.author)
    val preview = remember(m.id, m.contentJson) {
        StoryCache.textFor(m.id, m.contentJson).take(140).replace('\n', ' ')
    }
    val author = remember(m.author, contactMap) { contactMap.displayName(m.author) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .clickable(onClick = onTap)
            .padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = TalonIcons.PushPin,
            contentDescription = "Pinned",
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(14.dp),
        )
        Text(
            if (blocked) io.nisfeb.talon.ui.BLOCKED_PREVIEW else "$author: $preview",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

/**
 * A stranger's DM, not yet accepted, in place of the composer: on the ship
 * a reply or a reaction would accept it. Accept makes it a chat; Decline
 * and Block leave it. Block says what Tlon tells their ship.
 */
@Composable
private fun DmRequestBar(
    who: String,
    problem: io.nisfeb.talon.util.Problem?,
    busy: Boolean,
    onAccept: () -> Unit,
    onDecline: () -> Unit,
    onBlock: () -> Unit,
) {
    var confirmBlock by remember { mutableStateOf(false) }
    Column(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("$who wants to message you", style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold))
        Text(
            "Their pictures and links stay hidden until you accept.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        problem?.let { io.nisfeb.talon.ui.ProblemLine(it) }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            io.nisfeb.talon.ui.DestructiveTextButton(onClick = { confirmBlock = true }, enabled = !busy) { Text("Block") }
            Spacer(Modifier.weight(1f))
            io.nisfeb.talon.ui.OutlinedButton(onClick = onDecline, enabled = !busy) { Text("Decline") }
            io.nisfeb.talon.ui.Button(onClick = onAccept, enabled = !busy) { Text("Accept") }
        }
    }
    if (confirmBlock) io.nisfeb.talon.ui.ConfirmDestructive(
        title = "Block $who?",
        text = "They won't be able to message or call you, their messages in channels and groups will be hidden, and this request is declined. Their node is told that you blocked them.",
        confirm = "Block",
        onConfirm = onBlock,
        onDismiss = { confirmBlock = false },
    )
}

@Composable
private fun EmptyChatPlaceholder(
    label: String,
    isDm: Boolean,
    unread: Boolean = false,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            if (unread) "Messages could not be loaded" else "No messages yet",
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            text = when {
                unread -> "Your Groundwire node did not send this chat. Open it again to retry."
                isDm -> "Say hi to $label — your first message starts the DM."
                else -> "Be the first to post in this channel."
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
    }
}

@Composable
private fun PartyNoteRow(text: String, onDismiss: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .background(io.nisfeb.talon.ui.onChatPicture(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)))
            .clickable(onClick = onDismiss)
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium.copy(fontStyle = FontStyle.Italic),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            "Only you can see this. ${io.nisfeb.talon.ui.tapWord} to dismiss.",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
            modifier = Modifier.padding(top = 2.dp),
        )
    }
}

@Composable
private fun DateDividerRow(label: String) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        HorizontalDivider(modifier = Modifier.weight(1f))
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 12.dp).chatLabel(),
        )
        HorizontalDivider(modifier = Modifier.weight(1f))
    }
}

// UnreadDividerRow lives in io.nisfeb.talon.ui.UnreadDivider so the
// thread list (ThreadList.kt) can reuse the exact same widget.

// Thread-safe formatter — message rendering happens on whatever
// dispatcher Compose lands on, and `buildChatListItemsReusing`
// runs on Dispatchers.Default with concurrent emissions in flight.
private const val GROUP_GAP_MS = 5L * 60_000L

private const val STORY_WARM_TAIL = 30

/** Posts a chat shows at first, and adds from what is kept as it is scrolled back. */
private const val CHAT_WINDOW = 200

/**
 * Minimum unread count before the catch-me-up banner appears. Below
 * this, scrolling is faster than reading a summary.
 */
private const val CATCH_UP_MIN_UNREAD = 20

private const val SWIPE_REPLY_THRESHOLD_PX = 180f
private const val SWIPE_REPLY_MAX_PX = 320f

private sealed interface ChatListItem {
    val key: String
    val contentType: String

    @androidx.compose.runtime.Immutable
    data class DateDivider(val label: String, val dayKey: String) : ChatListItem {
        override val key: String get() = "__date_$dayKey"
        override val contentType: String get() = "date"
    }

    @androidx.compose.runtime.Immutable
    data class Message(val row: DisplayRow) : ChatListItem {
        override val key: String get() = row.m.id
        override val contentType: String get() = "message"
    }

    @androidx.compose.runtime.Immutable
    data object UnreadDivider : ChatListItem {
        override val key: String get() = "__unread_line"
        override val contentType: String get() = "unread"
    }
}

@androidx.compose.runtime.Immutable
private data class DisplayRow(
    val m: MessageEntity,
    val reactions: List<ReactionEntity>,
    val replyCount: Int,
    /** Wall-clock ms of the most recent reply, or 0 when [replyCount]
     *  is 0. Drives the relative-time text on the [ThreadIndicator]. */
    val lastReplySentMs: Long,
    /** Patp of the author of the most recent reply. Empty when
     *  [replyCount] is 0; drives the indicator avatar. */
    val lastReplyAuthor: String,
    /** True when this thread has unread events (per
     *  [io.nisfeb.talon.data.ThreadUnreadEntity] for `whom + this
     *  message id`). Drives the accent tint on the [ThreadIndicator]. */
    val threadHasUnread: Boolean,
    val showHeader: Boolean,
)

private object ChatRowsSnapshot {
    /** The last few chats shown: each kept all its rows for the life of the process. */
    private val recent = RecentByKey<List<ChatListItem>>(keep = 6)
    // By ship too: two ships share a channel's whom, and after a switch
    // the other ship's rows showed for the first frames.
    fun get(ship: String, whom: String): List<ChatListItem> = recent["$ship $whom"].orEmpty()
    fun put(ship: String, whom: String, rows: List<ChatListItem>) = recent.put("$ship $whom", rows)
    fun clear() = recent.clear()
}

/**
 * Forget the chats' rows kept for the life of the process. Tests sign in
 * as the same ship, and one's rows opened another's chat (shown until its
 * own came), as [forgetHomeListSnapshot] is for the list.
 */
internal fun forgetChatRowsSnapshot() = ChatRowsSnapshot.clear()

/** The last [keep] values put, by key; past that, the one put longest ago goes. */
internal class RecentByKey<V>(private val keep: Int) {
    private val byKey = kotlinx.coroutines.flow.MutableStateFlow<Map<String, V>>(emptyMap())
    operator fun get(key: String): V? = byKey.value[key]
    fun put(key: String, value: V) {
        byKey.update { m -> (m - key + (key to value)).let { if (it.size > keep) it - it.keys.first() else it } }
    }
    fun clear() {
        byKey.value = emptyMap()
    }
}

private fun buildChatListItemsReusing(
    messages: List<MessageEntity>,
    reactsByPost: Map<String, List<ReactionEntity>>,
    countsByPost: Map<String, ReplyCount>,
    threadUnreadByPost: Map<String, io.nisfeb.talon.data.ThreadUnreadEntity>,
    prev: Map<String, DisplayRow>,
): Pair<List<ChatListItem>, Map<String, DisplayRow>> {
    val out = ArrayList<ChatListItem>(messages.size + 8)
    val nextMap = HashMap<String, DisplayRow>(messages.size)
    val dayKeyer = DayKeyer(TimeZone.currentSystemDefault())
    var lastDayKey: String? = null
    var prevMsg: MessageEntity? = null
    for (m in messages) {
        val dayKey = dayKeyer.keyFor(m.sentMs)
        if (dayKey != lastDayKey) {
            out.add(ChatListItem.DateDivider(label = dividerLabel(m.sentMs), dayKey = dayKey))
            lastDayKey = dayKey
            prevMsg = null
        }
        val showHeader = prevMsg == null ||
            prevMsg.author != m.author ||
            (m.sentMs - prevMsg.sentMs) > GROUP_GAP_MS
        prevMsg = m
        val reactions = reactsByPost[m.id].orEmpty()
        val digest = countsByPost[m.id]
        val replyCount = digest?.count ?: 0
        val lastReplySentMs = digest?.lastSentMs ?: 0L
        val lastReplyAuthor = digest?.lastAuthor.orEmpty()
        val threadHasUnread = (threadUnreadByPost[m.id]?.count ?: 0) > 0
        val cached = prev[m.id]
        val row = if (
            cached != null &&
            cached.m == m &&
            cached.reactions == reactions &&
            cached.replyCount == replyCount &&
            cached.lastReplySentMs == lastReplySentMs &&
            cached.lastReplyAuthor == lastReplyAuthor &&
            cached.threadHasUnread == threadHasUnread &&
            cached.showHeader == showHeader
        ) cached
        else DisplayRow(
            m = m,
            reactions = reactions,
            replyCount = replyCount,
            lastReplySentMs = lastReplySentMs,
            lastReplyAuthor = lastReplyAuthor,
            threadHasUnread = threadHasUnread,
            showHeader = showHeader,
        )
        nextMap[m.id] = row
        out.add(ChatListItem.Message(row))
    }
    return out to nextMap
}

/**
 * Assigns each message a stable per-local-day key. Messages arrive
 * time-ordered, so we cache the current day's [start, end) epoch-ms
 * window and key every message inside it with a bare range check — only
 * crossing midnight pays for a LocalDateTime conversion. Keeps the
 * full-history chat-list rebuild at O(distinct days) instead of an
 * allocating, DST-table-hitting toLocalDateTime per message, which
 * regressed rebuild time (and post latency) on large channels.
 */
internal class DayKeyer(private val tz: TimeZone) {
    private var startMs = Long.MAX_VALUE
    private var endMs = Long.MIN_VALUE
    private var key = ""
    fun keyFor(ms: Long): String {
        if (ms in startMs until endMs) return key
        val date = Instant.fromEpochMilliseconds(ms).toLocalDateTime(tz).date
        startMs = date.atStartOfDayIn(tz).toEpochMilliseconds()
        endMs = date.plus(1, DateTimeUnit.DAY).atStartOfDayIn(tz).toEpochMilliseconds()
        key = "${date.year}-${date.dayOfYear}"
        return key
    }
}

private fun dividerLabel(ms: Long): String {
    // LocalDate compares in the device zone — "Today"/"Yesterday" and
    // an abbreviated date otherwise. Runs once per date divider during
    // chat-list rebuild.
    val zone = TimeZone.currentSystemDefault()
    val today = Clock.System.now().toLocalDateTime(zone).date
    val then = Instant.fromEpochMilliseconds(ms).toLocalDateTime(zone).date
    if (then == today) return "Today"
    if (then == today.minus(1, DateTimeUnit.DAY)) return "Yesterday"
    return if (then.year == today.year) formatMonthDay(ms)
    else formatMonthDayYear(ms)
}

// ── MessageActionMenu ────────────────────────────────────────────────────────
//
// Ported from production app/src/main/java/io/nisfeb/talon/ui/screens/
// DmChatScreen.kt lines 1630–1792.
//
// Adaptations from production:
//  - `db` parameter replaces `LocalContext → TalonApplication.db` usage.
//  - `canBookmark` parameter gates the bookmark row (Option B from spec):
//    show only when repo.settingsSync != null.  Hides on desktop.
//  - `canPin` parameter gates pin/unpin.  Pin calls repo.pinPost /
//    unpinPost which live in commonMain TlonChatRepo.
//  - windowInsetsPadding(WindowInsets.navigationBars) kept — no-ops on
//    desktop but harmless.

@Composable
private fun CatchMeUpBanner(
    count: Int,
    loading: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.primaryContainer)
            .clickable(enabled = !loading, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("🤖", style = MaterialTheme.typography.bodyLarge)
        Text(
            if (loading) "Summarizing $count unread messages…"
            else "Catch me up on $count unread messages",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier.weight(1f),
        )
        if (loading) {
            CircularProgressIndicator(
                strokeWidth = 2.dp,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

// IconButton + DropdownMenu for the per-conversation notify level.
// Disabled (icon stays inert) when the host hasn't supplied a
// SettingsSync — desktop falls into that path until the %settings
// bridge is wired.
@Composable
private fun NotifyLevelDropdown(
    /** The level that applies, for the icon. */
    level: String,
    /** The chat's own level, or null where it has none. */
    own: String?,
    /** The group's level, for a group's channel; null for a DM or club. */
    groupLevel: String?,
    enabled: Boolean,
    /** A level, or null for the group's. */
    onSelect: (String?) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        io.nisfeb.talon.ui.IconButton(tip = "Notifications", onClick = { if (enabled) open = true }, enabled = enabled) {
            Icon(
                imageVector = if (level == NotifyLevel.NONE)
                    TalonIcons.NotificationsOff
                else Icons.Filled.Notifications,
                contentDescription = "Notifications",
            )
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            // What is ticked is the chat's own choice; with none, the group's
            // or (outside a group) the default.
            val ticked = own ?: if (groupLevel != null) null else level
            if (groupLevel != null) DropdownMenuItem(
                text = {
                    val name = when (groupLevel) { NotifyLevel.ALL -> "all messages"; NotifyLevel.NONE -> "muted"; else -> "mentions only" }
                    Text((if (own == null) "✓ " else "") + "Same as the group ($name)")
                },
                onClick = { open = false; onSelect(null) },
            )
            DropdownMenuItem(
                text = { Text(if (ticked == NotifyLevel.ALL) "✓ All messages" else "All messages") },
                onClick = { open = false; onSelect(NotifyLevel.ALL) },
            )
            DropdownMenuItem(
                text = { Text(if (ticked == NotifyLevel.MENTIONS) "✓ Mentions only" else "Mentions only") },
                onClick = { open = false; onSelect(NotifyLevel.MENTIONS) },
            )
            DropdownMenuItem(
                text = { Text(if (ticked == NotifyLevel.NONE) "✓ Mute" else "Mute") },
                onClick = { open = false; onSelect(NotifyLevel.NONE) },
            )
        }
    }
}

// AlertDialog with a single OutlinedTextField bound to the message
// body. Mirrors production exactly — there's no rich composer here
// because messages with images/quotes/polls aren't editable.

@Composable
private fun MessageActionMenu(
    db: AppDatabase,
    message: MessageEntity,
    ourPatp: String,
    isChannel: Boolean,
    isBookmarked: Boolean,
    isPinned: Boolean,
    canBookmark: Boolean,
    canPin: Boolean,
    /** Group admin here, so may act on other people's messages. */
    canModerate: Boolean,
    onDismiss: () -> Unit,
    onPickReaction: (String) -> Unit,
    /** Open the full emoji browser (the quick-bar's magnifier). */
    onBrowseEmoji: () -> Unit,
    onReply: () -> Unit,
    onQuote: () -> Unit,
    canQuote: Boolean,
    onCopy: () -> Unit,
    /** Copy preserving markdown — the source the author typed. The
     *  plain [onCopy] above flattens to text for paste-into-anywhere
     *  use; this one is for forwarding / archiving / quoting where
     *  formatting matters. */
    onCopyMarkdown: () -> Unit,
    /** Copy a talon:// address for the message, to paste anywhere. */
    onCopyLink: () -> Unit,
    onToggleBookmark: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onReport: () -> Unit,
    onPublish: () -> Unit,
    onTogglePin: () -> Unit,
    /** "Follow thread" or "Unfollow thread" for a top-level post; null for none. */
    followLabel: String? = null,
    onToggleFollow: () -> Unit = {},
    /** Make an event or a task of what was said. Null where the ship has no calendar. */
    onMakeEvent: (() -> Unit)? = null,
    onMakeTask: (() -> Unit)? = null,
) {
    val isMine = message.author == ourPatp
    // Ours, not yet taken by the ship: its id is only ours, so anything
    // sent with it (a reaction, a reply, an edit, a pin, a link, a quote,
    // a bookmark, a follow) names a post the ship has never seen. Delete
    // stays, and takes it off this device, unless its poke is on the wire:
    // then the ship takes it anyway and its echo brings it back.
    val onShip = !isLocalOnly(message.id)
    val sending = !onShip && message.status == "pending"
    val canReply = message.parentId == null && onShip
    val copyText = MenuAct("Copy text", onCopy)
    val copyMarkdown = MenuAct("Copy as Markdown", onCopyMarkdown)
    val copyLink = MenuAct("Copy link", onCopyLink).takeIf { onShip }
    val bookmark = MenuAct(if (isBookmarked) "Remove bookmark" else "Bookmark", onToggleBookmark).takeIf { canBookmark && onShip }
    val reply = MenuAct("Reply in thread", onReply).takeIf { canReply }
    val event = onMakeEvent?.let { MenuAct("New event", it) }
    val task = onMakeTask?.let { MenuAct("New task", it) }
    val quote = MenuAct("Quote", onQuote).takeIf { canQuote && onShip }
    // Edit on channel chats only — %chat (DMs + clubs) silently
    // ignores edit pokes. Thread replies have their own Edit
    // affordance in ThreadActionSheet; top-level posts get it here.
    val edit = MenuAct("Edit", onEdit).takeIf { isMine && isChannel && message.parentId == null && onShip }
    val follow = followLabel?.takeIf { onShip }?.let { MenuAct(it, onToggleFollow) }
    // Pin / Unpin — chat channels only, top-level posts only.
    val pin = MenuAct(if (isPinned) "Unpin" else "Pin", onTogglePin).takeIf { canPin && onShip }
    // Report — other people's messages in group channels only:
    // flag-content routes through the group host, so DMs have
    // nowhere to send it, and reporting yourself is noise.
    val report = MenuAct("Report", onReport, danger = true).takeIf { !isMine && isChannel }
    // Publish this message (and its thread replies) as a
    // Lattice note on your own ship. Channel content only.
    val publish = MenuAct("Publish to Lattice", onPublish).takeIf { isChannel }
    // Your own always; other people's only where you can
    // actually moderate. Offering it to everyone and letting
    // the ship refuse was the old behaviour: the row stayed
    // put, nothing said why, and the app had advertised a
    // power the reader did not have.
    val delete = MenuAct(if (isMine) "Delete" else "Delete (admin)", onDelete, danger = true)
        .takeIf { (isMine || (isChannel && canModerate)) && !sending }

    LocalTouchMenuSide.current?.let { side ->
        // A phone: what is done most at the top level, the rest a level
        // down, and an admin's delete with the rare things.
        TouchMenu(
            side,
            entries = listOfNotNull(reply, quote, edit) +
                group("Copy", listOfNotNull(copyText, copyMarkdown, copyLink)) +
                listOfNotNull(bookmark) +
                group("More", listOfNotNull(follow, pin, event, task, publish, report, delete?.takeIf { !isMine })) +
                listOfNotNull(delete?.takeIf { isMine }),
            reactions = if (onShip) ({ TouchReactions(db, onPickReaction, onBrowseEmoji) }) else null,
        )
        return
    }

    // Compact density tokens. The previous menu used Material's
    // default 8.dp spacedBy + full TextButton heights (~48.dp each)
    // and a 16.dp-tall HorizontalDivider, which on a row with 6-8
    // actions stacked to ~400.dp of dropdown — too tall for
    // single-thumb reach on phones.
    val itemPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp)
    val itemMinHeight = 30.dp
    Column(
        modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
        verticalArrangement = Arrangement.spacedBy(0.dp),
    ) {
            if (onShip) {
                // Usage-ranked reactions first, then the palette, so the
                // row is always 8 wide even before the user has reacted
                // much.
                val suggested = rememberSuggestedReactions(db, 8)

                // One line of reactions, the emoji browser at its end: the
                // "React" heading over them took a row of its own.
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalArrangement = Arrangement.Center,
                    modifier = Modifier.padding(horizontal = 2.dp),
                ) {
                    suggested.forEach { code ->
                        val glyph = ReactionPalette.display(code)
                        Text(
                            glyph,
                            fontFamily = io.nisfeb.talon.ui.EmojiFontFamily,
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { onPickReaction(code) }
                                .padding(horizontal = 4.dp, vertical = 2.dp),
                        )
                    }
                    io.nisfeb.talon.ui.IconButton(tip = "Browse emojis", onClick = onBrowseEmoji,
                        modifier = Modifier.size(28.dp),
                    ) {
                        Icon(
                            Icons.Filled.Search,
                            contentDescription = "Browse emojis",
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
                HorizontalDivider(modifier = Modifier.padding(vertical = 2.dp))
            }
            // Action rows — short, left-aligned, full-width so the
            // tap target spans the popover and reads like a menu
            // item instead of a centered button. minHeight 36 (vs
            // Material default 48) is the main driver of total
            // popover height. The menu's own ink, not the button's.
            val ink = androidx.compose.material3.LocalContentColor.current
            listOfNotNull(
                copyText, copyMarkdown, copyLink, bookmark, reply, event, task,
                quote, edit, follow, pin, report, publish, delete,
            ).forEach { act ->
                TextButton(
                    onClick = act.onClick,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = itemMinHeight),
                    contentPadding = itemPadding,
                    shape = RoundedCornerShape(6.dp),
                ) {
                    Text(
                        act.label,
                        color = if (act.danger) MaterialTheme.colorScheme.error else ink,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
    }
}

/**
 * "~bob is typing…" / "~bob is uploading an image" — %presence, folded
 * into the space just above the composer. Renders nothing at all when
 * nobody's active, when the conversation has no presence context
 * (clubs), or when the ship is older than Tlon v11.4.0 and doesn't run
 * the agent: in every one of those cases the flow is simply empty.
 */
@Composable
private fun TypingIndicator(
    whom: String,
    repo: TlonChatRepo,
    contactMap: ContactMap,
) {
    val active by remember(whom, repo) { repo.presenceIn(whom) }
        .collectAsState(initial = emptyMap())
    if (active.isEmpty()) return

    // `active` maps ship → what they're doing ("typing…", "recording
    // audio"). One person: name their action verbatim. Several: only
    // typing has a clean plural, so fall back to a count otherwise.
    val label = if (active.size == 1) {
        val (ship, verb) = active.entries.first()
        "${contactMap.displayName(ship)} is $verb"
    } else {
        val names = active.keys.sorted().map { contactMap.displayName(it) }
        if (active.values.all { it == "typing…" }) {
            if (names.size == 2) "${names[0]} and ${names[1]} are typing…"
            else "${names.size} people are typing…"
        } else {
            "${names.size} people are active"
        }
    }
    TypingLine(label)
}

/** Who is typing, above the composer; on a picture, on a pill, so it reads (sneagan, 2026-11-06). */
@Composable
internal fun TypingLine(label: String) {
    val onPicture = io.nisfeb.talon.ui.LocalChatLook.current.image != null
    Text(
        label,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = (if (onPicture) Modifier else Modifier.fillMaxWidth())
            .padding(horizontal = 12.dp, vertical = 2.dp)
            .chatLabel(),
    )
}

/**
 * Whether a swipe quotes the message rather than opening its thread.
 * A quote only exists for a channel's top-level posts; anywhere else
 * the swipe opens the thread whatever the setting says.
 */
internal fun shouldQuoteOnSwipe(setting: Boolean, whom: String, parentId: String?): Boolean =
    setting && whom.startsWith("chat/") && parentId == null

/**
 * Our own post or reply, made here and not yet taken by the ship: its id
 * is the stand-in [TlonChatRepo] gave it ("local_..."), which the ship
 * has never seen, so nothing can be asked of the ship about it.
 */
internal fun isLocalOnly(id: String): Boolean = id.startsWith("local_")

/** Our own message on its way: the ship has not taken it yet. */
@Composable
internal fun SendingIcon() {
    Icon(
        imageVector = TalonIcons.Schedule,
        contentDescription = "Sending",
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.size(14.dp),
    )
}

/**
 * Under our own message, where it has not gone: refused by the ship
 * ("failed"), or waiting for a ship that is slow or out of reach
 * ("queued"), which is not an error and is not drawn as one.
 */
@Composable
internal fun SendStateNote(status: String?) {
    if (status != "failed" && status != "queued") return
    Box(Modifier.chatLabel()) {
        if (status == "failed") SendFailedNote() else QueuedNote()
    }
}

/** Under a message waiting for the ship: it goes when the ship answers again. */
@Composable
internal fun QueuedNote() {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(
            imageVector = TalonIcons.Schedule,
            contentDescription = "Queued",
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(14.dp),
        )
        Text(
            "Queued · sends when your Groundwire node is back",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** Under a message the ship refused. */
@Composable
internal fun SendFailedNote() {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(
            imageVector = TalonIcons.ErrorOutline,
            contentDescription = "Send failed",
            tint = MaterialTheme.colorScheme.error,
            modifier = Modifier.size(14.dp),
        )
        Text(
            "Not sent",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.error,
        )
    }
}

/**
 * Deleting a message, said the same wherever it is asked: the chat and
 * a thread worded it differently, and only one of them in red.
 * Another's message is deleted as an admin, and says so.
 */
@Composable
internal fun DeleteMessageDialog(mine: Boolean, onDelete: () -> Unit, onDismiss: () -> Unit) = io.nisfeb.talon.ui.ConfirmDestructive(
    title = "Delete message?",
    text = "It goes for everyone in the chat. This cannot be undone.",
    confirm = if (mine) "Delete" else "Delete (admin)",
    onConfirm = onDelete,
    onDismiss = onDismiss,
)

/** How long after a failed older page before the list asks again. */
private const val OLDER_RETRY_MS = 15_000L
