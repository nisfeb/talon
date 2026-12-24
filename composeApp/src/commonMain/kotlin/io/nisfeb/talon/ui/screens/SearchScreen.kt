package io.nisfeb.talon.ui.screens
import io.nisfeb.talon.ui.TalonDialog
import io.nisfeb.talon.ui.DialogAction
import io.nisfeb.talon.ui.OutlinedTextField
import io.nisfeb.talon.ui.shipHandle
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import io.nisfeb.talon.util.formatMonthDayClock
import io.nisfeb.talon.util.nowMs

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import io.nisfeb.talon.ui.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.nisfeb.talon.data.AppDatabase
import io.nisfeb.talon.data.ContactEntity
import io.nisfeb.talon.data.MessageEntity
import io.nisfeb.talon.ui.Avatar
import io.nisfeb.talon.ui.ContactMap
import io.nisfeb.talon.urbit.StoryCache
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.take

/**
 * The query a result was opened from. Android keeps Search open under the
 * chat but drops it from the screen, and Back from the chat must come back
 * to the same search, not an empty one. Taken by the next Search screen.
 */
internal object SearchDraft {
    var query = ""
    /** The query came from the list's search bar (its first row, or
     *  Enter), not one a result brought back: only then does emptying it
     *  close Search. */
    var fromBar = false
}


/**
 * [searches] with [query] put first, as Search keeps its recent ones: a
 * repeat moves up rather than showing twice, and five at most are kept.
 * Under two characters is no search, so nothing changes.
 */
internal fun withRecentSearch(searches: List<String>, query: String, max: Int = 5): List<String> {
    // A pasted line break would split the one-a-line Android store.
    val q = query.replace('\n', ' ').trim()
    if (q.length < 2) return searches
    return (listOf(q) + searches.filter { it != q }).take(max)
}

/** When Search last ran an indexer pass, for the life of the process. */
internal var lastSearchPassMs = Long.MIN_VALUE / 2
/** Search runs a pass on opening at most this often. */
private const val SEARCH_PASS_EVERY_MS = 10 * 60_000L

@Composable
fun SearchScreen(
    db: AppDatabase,
    aiSettings: io.nisfeb.talon.ai.AiSettingsRepository,
    uiSettings: io.nisfeb.talon.ui.UiSettings,
    onOpenConversation: (whom: String) -> Unit,
    onOpenMessage: (whom: String, postId: String, parentId: String?) -> Unit,
    /** Tapping a group result reveals it in the home list (scrolls to
     *  the group head and expands its channels) rather than jumping
     *  straight into a channel — the user searched for the group, so
     *  show them the group. */
    onOpenGroup: (flag: String) -> Unit,
    onBack: () -> Unit,
    /** Optional ML-backed search affordances. Android wires the real
     *  Embedder + EmbeddingIndexer; desktop passes null and the screen
     *  renders substring + people-search only (no smart mode chip, no
     *  index status, no highlights — the previous gated-off shape). */
    /** The owner's own ship, never offered as a person to open. Required,
     *  so a shell that forgets it fails to compile. */
    ourPatp: String,
    embedder: io.nisfeb.talon.ai.SearchEmbedderClient? = null,
    modifier: Modifier = Modifier,
) {
    val aiState by aiSettings.state.collectAsState()
    // The text and the cursor: opened from the list's search bar with a
    // letter already typed, the cursor goes after it, not before.
    val opened = remember { SearchDraft.query.also { SearchDraft.query = "" } }
    val fromBar = remember { SearchDraft.fromBar.also { SearchDraft.fromBar = false } }
    var field by remember {
        mutableStateOf(androidx.compose.ui.text.input.TextFieldValue(opened, androidx.compose.ui.text.TextRange(opened.length)))
    }
    val query = field.text
    // Emptied after the bar opened it with text, search gives the list
    // back: no blank page with only a box in it. A query a result brought
    // back is cleared to type a new one, and Search stays.
    LaunchedEffect(query) { if (fromBar && opened.isNotEmpty() && query.isEmpty()) onBack() }
    var showSyntaxHelp by remember { mutableStateOf(false) }
    val trimmed = query.trim()
    val recents by uiSettings.recentSearches.collectAsState()
    // Kept when it was worth something: a result opened from it, or Enter.
    val keep = { uiSettings.setRecentSearches(withRecentSearch(uiSettings.recentSearches.value, query)) }

    // Debounce typing — `db.messages().search(...)` is a full-table LIKE
    // scan with no index. On a 50K-row archive every keystroke would
    // jank the typing thread; settle for 250ms after the user pauses.
    // A query brought back from a result starts settled: no wait, no flash of nothing.
    val debouncedTrimmed by produceState(initialValue = trimmed, trimmed) {
        if (trimmed.length < 2) {
            value = trimmed
            return@produceState
        }
        kotlinx.coroutines.delay(250)
        value = trimmed
    }

    // Parse the query into operators + free-text needle. The DAO's
    // searchFiltered method takes nullable params so the conditional
    // SQL plan unfilters legs the user didn't supply.
    val filter = remember(debouncedTrimmed) {
        io.nisfeb.talon.ui.parseSearchFilter(debouncedTrimmed, nowMs())
    }
    val escapedNeedle = remember(filter) {
        if (filter.needle.length < 2) null
        else io.nisfeb.talon.data.escapeLikeNeedle(filter.needle)
    }

    // People and group search run against the keyword text only:
    // operators like since: / from: / has: have no analog for them.
    val peopleEscapedNeedle = remember(filter) {
        if (filter.needle.length < 2) ""
        else io.nisfeb.talon.data.escapeLikeNeedle(filter.needle)
    }

    // Groups, people and messages, as one: shown as each query landed, a
    // kind a frame late went in above the row the list held its place by,
    // out of sight for good (a search for a group's name found it and showed
    // only its messages), or moved the rows under a click as it landed.
    // Groups come first, a name match being a stronger sign of intent than
    // a word in some message. Messages are read once a query: as a live flow
    // the LIKE scan ran again on every write to messages while they showed.
    val found by remember(filter) {
        kotlinx.coroutines.flow.combine(
            if (peopleEscapedNeedle.isEmpty()) flowOf(emptyList())
            else db.groups().searchGroups(peopleEscapedNeedle),
            if (peopleEscapedNeedle.isEmpty()) flowOf(emptyList())
            else db.contacts().search(peopleEscapedNeedle),
            if (filter.isTrivial) flowOf(emptyList())
            else db.messages().searchFiltered(
                needle = escapedNeedle,
                fromShip = filter.fromShip,
                inWhom = filter.inWhom,
                sinceMs = filter.sinceMs,
                hasImage = if (filter.hasImage) 1 else 0,
                hasLink = if (filter.hasLink) 1 else 0,
            ).take(1),
        ) { g: List<io.nisfeb.talon.data.GroupEntity>, p: List<ContactEntity>, m: List<MessageEntity> -> Triple(g, p, m) }
    }.collectAsState(initial = Triple(emptyList(), emptyList(), emptyList()))
    val (groups, people, substringResults) = found

    // Set of whoms the user has any activity with — used to flag a
    // search result as "you've never DMed this person, tap to start"
    // rather than letting them silently land on a 404'd empty chat.
    // unreads has a row per chat the user has *received* activity for,
    // so it's a cheap proxy for "this conversation exists on the ship".
    val knownWhoms by remember {
        db.unreads().stream()
    }.collectAsState(initial = emptyList())
    val activeWhomSet = remember(knownWhoms) {
        knownWhoms.mapTo(hashSetOf()) { it.whom }
    }

    val contactMap by io.nisfeb.talon.ui.rememberContactMap(db)

    // The blank page's people: read from contacts already kept, none until they load.
    val allContacts by remember { db.contacts().stream() }.collectAsState(initial = emptyList())
    val blockedShips = io.nisfeb.talon.ui.currentBlockedShips()
    val chatPeople = remember(allContacts, activeWhomSet, blockedShips, ourPatp) {
        io.nisfeb.talon.ui.searchPeople(allContacts, activeWhomSet - blockedShips, own = ourPatp.ifBlank { null })
    }

    // The chip surfaces a per-search-session preference — "for my
    // searches, default to smart-mode (semantic) or substring".
    // Persists in UiSettings so leaving Search and coming back keeps
    // the user's last choice. Independent of
    // AiSettings.Feature.SmartFeatures — that flag controls whether
    // the feature is *available* (Settings screen) and whether the
    // indexer runs; this UiSettings preference picks which mode the
    // chip starts in. Toggling the chip OFF gives a literal-text
    // search without disabling smart search globally.
    val semanticEnabled = embedder != null && aiState.smartFeaturesEnabled
    val smartPreferred by uiSettings.smartSearchPreferred.collectAsState()
    val smartMode = semanticEnabled && smartPreferred
    val highlightsEnabled = embedder != null && aiState.smartFeaturesEnabled

    val indexProgress by (embedder?.progress?.collectAsState()
        ?: remember { mutableStateOf(io.nisfeb.talon.ai.IndexProgress()) })

    val semanticResults = remember { mutableStateOf<List<MessageEntity>>(emptyList()) }
    var semanticBusy by remember { mutableStateOf(false) }
    var searchedFor by remember { mutableStateOf<String?>(null) }
    // Again when a pass ends, so a search typed while it ran sees what it
    // added. Not when one starts: that asked the same query again.
    androidx.compose.runtime.LaunchedEffect(debouncedTrimmed, smartMode, embedder, indexProgress.running) {
        // Each way out says it is not searching: a search this one cut off
        // left "Searching…" up for good.
        if (!smartMode || debouncedTrimmed.length < 2 || embedder == null) {
            semanticResults.value = emptyList()
            searchedFor = null
            semanticBusy = false
            return@LaunchedEffect
        }
        if (indexProgress.running && searchedFor == debouncedTrimmed) {
            semanticBusy = false
            return@LaunchedEffect
        }
        semanticBusy = true
        // A search the next keystroke cut off goes quietly. Caught as a
        // failure, it wrote no results over the newer search's, a beat later.
        semanticResults.value = io.nisfeb.talon.util.runSuspendCatching { embedder.semanticSearch(debouncedTrimmed) }
            .getOrElse { emptyList() }
        searchedFor = debouncedTrimmed
        semanticBusy = false
    }

    val highlights = remember { mutableStateOf<List<MessageEntity>>(emptyList()) }
    androidx.compose.runtime.LaunchedEffect(highlightsEnabled, indexProgress.indexed, embedder) {
        highlights.value = if (!highlightsEnabled || embedder == null) emptyList()
        else runCatching { embedder.computeHighlights() }.getOrElse { emptyList() }
    }

    // The shells run a pass when the ship opens with smart features on;
    // using smart search runs another, so messages that came in since,
    // edits and deletions reach it. A no-op while one is running.
    // Not on every open, though: a pass reads and hashes every message.
    LaunchedEffect(smartMode, embedder) {
        if (smartMode && nowMs() - lastSearchPassMs >= SEARCH_PASS_EVERY_MS) {
            lastSearchPassMs = nowMs()
            runCatching { embedder?.start() }
        }
    }

    val results = if (smartMode) semanticResults.value else substringResults

    Column(modifier = modifier.windowInsetsPadding(WindowInsets.safeDrawing)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            io.nisfeb.talon.ui.NavIcon(onBack = onBack)
            // Focus the box on open so the keyboard is up and typing
            // starts the search without a second tap.
            val focus = remember { FocusRequester() }
            LaunchedEffect(Unit) { focus.requestFocus() }
            OutlinedTextField(
                value = field,
                onValueChange = { field = it },
                shape = androidx.compose.foundation.shape.RoundedCornerShape(20.dp),
                leadingIcon = { Icon(androidx.compose.material.icons.Icons.Filled.Search, contentDescription = null) },
                placeholder = {
                    // One line only: a long placeholder wrapped to two
                    // lines on a narrow phone, inflating the field so the
                    // single-line cursor floated in the middle. The syntax
                    // hints moved to the "Search tips" dialog.
                    Text(
                        if (smartMode) "Search by meaning" else "Search messages",
                        maxLines = 1,
                    )
                },
                singleLine = true,
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Search),
                keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSearch = { keep() }),
                modifier = Modifier.fillMaxWidth().padding(start = 4.dp).focusRequester(focus),
            )
        }
        // Chip strip showing the parsed operators. Surfaces what the
        // parser actually understood so the user notices typos
        // (`fromm:~ship` falls back to keyword text and no chip
        // appears) and confirms the active filters before scrolling
        // results. Hidden in smart mode — semantic search embeds the
        // raw query and applies none of these filters, so showing the
        // chips would assert filtering that isn't happening.
        if (!smartMode) ParsedFilterChips(filter)
        // Smart-mode toggle + index status. Visible only when the
        // feature is enabled in Settings (so the indexer is also
        // running). Toggling the chip flips the per-device
        // smart-search preference — independent of the AI feature
        // flag, so a user with smart search on globally can still pick
        // substring for any individual search without disabling the
        // indexer.
        // Smart toggle (when enabled) + the always-available syntax
        // help. The operators work in substring mode, which every
        // platform has, so the tips chip shows even without an embedder.
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (semanticEnabled) {
                FilterChip(
                    selected = smartMode,
                    onClick = { uiSettings.setSmartSearchPreferred(!smartPreferred) },
                    label = { Text(if (smartMode) "✨ Smart on" else "✨ Smart") },
                )
            }
            FilterChip(
                selected = false,
                onClick = { showSyntaxHelp = true },
                label = { Text("Search tips") },
            )
            if (semanticEnabled && smartMode) {
                val p = indexProgress
                val status = when {
                    semanticBusy -> "Searching…"
                    p.running && p.total > 0 -> "Indexing ${p.indexed} of ${p.total}…"
                    p.running -> "Reading your messages…"
                    p.total == 0 -> "No messages indexed yet"
                    else -> "${p.indexed} messages indexed"
                }
                Text(
                    status,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (showSyntaxHelp) {
            SearchSyntaxDialog(onDismiss = { showSyntaxHelp = false })
        }
        HorizontalDivider()
        val showHighlights = highlightsEnabled && highlights.value.isNotEmpty()
        if (trimmed.length < 2) {
            // No query yet: a line when one letter is typed, the recent
            // searches to run again, the people already chatted with, then
            // the user's highlights. Highlights use the search hit's row.
            val nothingToOffer = recents.isEmpty() && chatPeople.isEmpty() && !showHighlights
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(vertical = 8.dp),
            ) {
                if (trimmed.length == 1) item(key = "__more_letter", contentType = "line") {
                    BlankLine("One more letter to search messages.")
                } else if (nothingToOffer) item(key = "__what_finds", contentType = "line") {
                    BlankLine("Search finds groups, people and messages. Narrow it with from:, in:, since: or has:. Search tips has the rest.")
                }
                if (recents.isNotEmpty()) {
                    item(key = "__recent_header", contentType = "header") {
                        SectionHeader("Recent searches")
                    }
                    items(items = recents, key = { "recent:$it" }, contentType = { "recent" }) { q ->
                        RecentRow(
                            query = q,
                            onRun = { field = androidx.compose.ui.text.input.TextFieldValue(q, androidx.compose.ui.text.TextRange(q.length)) },
                            onRemove = { uiSettings.setRecentSearches(uiSettings.recentSearches.value - q) },
                        )
                    }
                }
                if (chatPeople.isNotEmpty()) {
                    item(key = "__people_header", contentType = "header") {
                        SectionHeader("People")
                    }
                    items(items = chatPeople, key = { "blank-person:${it.ship}" }, contentType = { "person" }) { p ->
                        PersonRow(
                            contact = p,
                            hasChatHistory = true,
                            onClick = { SearchDraft.query = query; onOpenConversation(p.ship) },
                        )
                        HorizontalDivider()
                    }
                }
                if (showHighlights) {
                    item(key = "__highlights_header", contentType = "header") {
                        SectionHeader("Highlights")
                    }
                    items(
                        items = highlights.value,
                        key = { "hl:${it.whom}:${it.id}" },
                        contentType = { "hl" },
                    ) { m ->
                        ResultRow(m, contactMap) {
                            SearchDraft.query = query
                            onOpenMessage(m.whom, m.id, m.parentId)
                        }
                        HorizontalDivider()
                    }
                }
            }
        } else if (smartMode && semanticBusy && results.isEmpty() && people.isEmpty() && groups.isEmpty()) {
            // The semantic query is still embedding — showing "No
            // matches." here would flash a false negative on every
            // debounce tick.
            Text(
                "Searching…",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(16.dp),
            )
        } else if (results.isEmpty() && people.isEmpty() && groups.isEmpty()) {
            Text(
                "No matches.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(16.dp),
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(vertical = 8.dp),
            ) {
                if (groups.isNotEmpty()) {
                    item(key = "__groups_header", contentType = "header") {
                        SectionHeader("Groups")
                    }
                    items(
                        items = groups,
                        key = { "group:${it.flag}" },
                        contentType = { "group" },
                    ) { g ->
                        GroupRow(
                            group = g,
                            onClick = { keep(); onOpenGroup(g.flag) },
                        )
                        HorizontalDivider()
                    }
                }
                if (people.isNotEmpty()) {
                    item(key = "__people_header", contentType = "header") {
                        SectionHeader("People")
                    }
                    items(
                        items = people,
                        key = { "person:${it.ship}" },
                        contentType = { "person" },
                    ) { p ->
                        PersonRow(
                            contact = p,
                            hasChatHistory = p.ship in activeWhomSet,
                            onClick = { keep(); SearchDraft.query = query; onOpenConversation(p.ship) },
                        )
                        HorizontalDivider()
                    }
                }
                if (results.isNotEmpty()) {
                    item(key = "__msgs_header", contentType = "header") {
                        SectionHeader("Messages")
                    }
                    items(
                        items = results,
                        key = { "${it.whom}:${it.id}" },
                        contentType = { "hit" },
                    ) { m ->
                        ResultRow(m, contactMap) {
                            keep()
                            SearchDraft.query = query
                            onOpenMessage(m.whom, m.id, m.parentId)
                        }
                        HorizontalDivider()
                    }
                }
            }
        }
    }
}

@Composable
private fun RecentRow(query: String, onRun: () -> Unit, onRemove: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onRun).padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            androidx.compose.material.icons.Icons.Filled.Search,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            query,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(horizontal = 12.dp),
        )
        androidx.compose.material3.IconButton(onClick = onRemove) {
            Icon(
                androidx.compose.material.icons.Icons.Filled.Close,
                contentDescription = "Remove $query from recent searches",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ResultRow(m: MessageEntity, contactMap: ContactMap, onClick: () -> Unit) {
    val authorBlocked = io.nisfeb.talon.ui.isBlockedAuthor(m.author)
    val preview = remember(m.id, m.contentJson, m.title, authorBlocked) {
        if (authorBlocked) io.nisfeb.talon.ui.BLOCKED_PREVIEW
        else StoryCache.previewFor(m).replace('\n', ' ')
    }
    val title = remember(m.whom, contactMap) { contactMap.conversationLabel(m.whom) }
    val authorLabel = remember(m.author, contactMap) { contactMap.displayName(m.author) }
    val stamp = remember(m.sentMs) { formatMonthDayClock(m.sentMs) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            if (authorBlocked) "$title · $stamp" else "$title · $authorLabel · $stamp",
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(preview, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}


@Composable
private fun BlankLine(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(16.dp),
    )
}

@Composable
private fun SectionHeader(label: String) {
    Text(
        label.uppercase(),
        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
    )
}

@Composable
private fun GroupRow(
    group: io.nisfeb.talon.data.GroupEntity,
    onClick: () -> Unit,
) {
    val label = group.title?.takeIf { it.isNotBlank() } ?: group.flag
    // GroupEntity.image is either an S3 URL or a hex tint fallback —
    // Avatar already disambiguates by shape (http* vs hex), same as the
    // home-list group heads.
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Avatar(
            label = label,
            url = group.image,
            colorHex = group.image,
            size = 40.dp,
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                label,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                "Group",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun PersonRow(
    contact: ContactEntity,
    hasChatHistory: Boolean,
    onClick: () -> Unit,
) {
    val label = contact.nickname?.takeIf { it.isNotBlank() } ?: shipHandle(contact.ship)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Avatar(
            label = label,
            url = contact.avatarUrl,
            colorHex = contact.color,
            size = 40.dp,
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                label,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            // Subtitle: real patp when we showed a nickname above, or
            // a "tap to start" hint when this contact has never shown
            // up in unreads (so DmChatScreen wouldn't be picking up an
            // existing conversation — first send creates the DM).
            val showShipSubtitle =
                !contact.nickname.isNullOrBlank() && contact.nickname != contact.ship
            when {
                showShipSubtitle -> Text(
                    shipHandle(contact.ship),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                !hasChatHistory -> Text(
                    "${io.nisfeb.talon.ui.tapWord} to start a DM",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            // If the contact has both a nickname AND no chat history,
            // we still want the hint somewhere; tuck it under the patp.
            if (showShipSubtitle && !hasChatHistory) {
                Text(
                    "${io.nisfeb.talon.ui.tapWord} to start a DM",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** Render an AssistChip for each operator the parser recognized.
 *  Hidden entirely when the user typed only free-text — chip strip
 *  shouldn't take screen real estate when there's nothing to show. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun ParsedFilterChips(filter: io.nisfeb.talon.ui.SearchFilter) {
    val chips = buildList {
        filter.fromShip?.let { add("from $it") }
        filter.inWhom?.let { add("in $it") }
        filter.sinceMs?.let { add("since " + formatMonthDayClock(it)) }
        if (filter.hasImage) add("has image")
        if (filter.hasLink) add("has link")
    }
    if (chips.isEmpty()) return
    androidx.compose.foundation.layout.FlowRow(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        chips.forEach { label ->
            androidx.compose.material3.AssistChip(
                onClick = {},
                label = { Text(label, style = MaterialTheme.typography.labelSmall) },
            )
        }
    }
}

/** The advanced-search cheat sheet, opened from the "Search tips" chip.
 *  Lists every operator the parser in [io.nisfeb.talon.ui.SearchFilter]
 *  understands. Keep in sync with parseSearchFilter. */
@Composable
private fun SearchSyntaxDialog(onDismiss: () -> Unit) {
    TalonDialog(
        onDismissRequest = onDismiss,
        title = "Advanced search",
        confirm = DialogAction("Got it") { onDismiss() },
        cancel = null,
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SyntaxRow("from:~address", "messages from one person")
                SyntaxRow("in:chat/~address/channel", "one conversation")
                SyntaxRow("since:1w", "newer than the offset (m, h, d, w, mo)")
                SyntaxRow("has:image", "messages with an image")
                SyntaxRow("has:link", "messages with a link")
                Text(
                    "Combine them, e.g. from:~sampel has:image since:3d",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
    )
}

@Composable
private fun SyntaxRow(op: String, desc: String) {
    Column {
        Text(
            op,
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
        )
        Text(
            desc,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
