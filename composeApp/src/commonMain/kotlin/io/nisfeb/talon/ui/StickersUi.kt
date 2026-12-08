package io.nisfeb.talon.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import io.nisfeb.talon.data.AppDatabase
import io.nisfeb.talon.data.StickerEntity
import io.nisfeb.talon.data.StickerPackEntity
import io.nisfeb.talon.data.StickerUsageEntity
import io.nisfeb.talon.ui.icons.TalonIcons
import io.nisfeb.talon.urbit.CustomStickerDraft
import io.nisfeb.talon.urbit.LocalStickerRepo
import io.nisfeb.talon.urbit.MAX_STICKERS_PER_PACK
import io.nisfeb.talon.urbit.StickerJobState
import io.nisfeb.talon.urbit.StickerPackManifest
import io.nisfeb.talon.urbit.StickerRepo
import io.nisfeb.talon.urbit.StoryPart
import io.nisfeb.talon.urbit.TalonLink
import io.nisfeb.talon.urbit.TelegramPackPreview
import io.nisfeb.talon.urbit.TlonChatRepo
import io.nisfeb.talon.urbit.encodeStickerAlt
import io.nisfeb.talon.urbit.isSafeRemoteHttpsUrl
import io.nisfeb.talon.urbit.parseTelegramPackName
import io.nisfeb.talon.util.rememberAnyFilePicker
import io.nisfeb.talon.util.rememberMultiImagePicker
import io.nisfeb.talon.util.sniffStickerMime
import kotlinx.coroutines.launch

/** What sticker modal/sheet the app shell is currently showing. */
sealed interface StickerSheetTarget {
    data class FromSticker(val sticker: StoryPart.Sticker) : StickerSheetTarget
    data class FromManifestUrl(val manifestUrl: String) : StickerSheetTarget
    data class FromTelegramInput(val initialInput: String = "") : StickerSheetTarget
    data object Manager : StickerSheetTarget
    data class Creator(val editPackId: String? = null) : StickerSheetTarget
}

/** Open a sticker modal (Manager, Pack Preview, Telegram Import, Creator) from any surface. */
val LocalStickerSheetOpener = staticCompositionLocalOf<(StickerSheetTarget) -> Unit> { {} }

private const val TAB_RECENTS = "__recents__"
private const val TAB_FAVORITES = "__favorites__"

/**
 * Filter installed stickers matching a search query (matches emoji glyph,
 * `:shortcode:` via [EmojiCatalog], or pack title). Pure for unit testing.
 */
internal fun filterStickersForQuery(
    packs: List<StickerPackEntity>,
    stickersByPack: Map<String, List<StickerEntity>>,
    query: String,
): List<Pair<StickerPackEntity, StickerEntity>> {
    val q = query.trim().lowercase()
    if (q.isEmpty()) return emptyList()
    val matchingGlyphs = EmojiCatalog.search(q.removePrefix(":").removeSuffix(":"), limit = 12)
        .map { it.glyph }
        .toSet()
    val out = mutableListOf<Pair<StickerPackEntity, StickerEntity>>()
    for (pack in packs) {
        val packMatch = pack.title.lowercase().contains(q)
        for (s in stickersByPack[pack.packId].orEmpty()) {
            val emojiMatch = s.emojis.contains(q, ignoreCase = true) ||
                matchingGlyphs.any { g -> s.emojis.contains(g) }
            if (packMatch || emojiMatch) out += pack to s
        }
    }
    return out
}

/**
 * Stickers whose tagged emojis match a single emoji (or emoji run) typed into
 * the composer, for the quick suggestion strip above the input box.
 */
internal fun stickersMatchingComposerEmoji(
    draftText: String,
    packs: List<StickerPackEntity>,
    stickersByPack: Map<String, List<StickerEntity>>,
    limit: Int = 12,
): List<Pair<StickerPackEntity, StickerEntity>> {
    val trimmed = draftText.trim()
    if (trimmed.isEmpty() || trimmed.length > 8 || trimmed.any { it.isLetterOrDigit() }) return emptyList()
    val out = mutableListOf<Pair<StickerPackEntity, StickerEntity>>()
    for (pack in packs) {
        for (s in stickersByPack[pack.packId].orEmpty()) {
            if (s.emojis.isNotBlank() && s.emojis.split(' ').any { it == trimmed }) {
                out += pack to s
                if (out.size >= limit) return out
            }
        }
    }
    return out
}

/**
 * Compact horizontal suggestion strip shown above the composer when the draft
 * is a single emoji matching one or more installed stickers.
 */
@Composable
fun EmojiStickerStrip(
    matches: List<Pair<StickerPackEntity, StickerEntity>>,
    onPick: (StickerPackEntity, StickerEntity) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (matches.isEmpty()) return
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surface,
        shape = MaterialTheme.shapes.small,
        shadowElevation = 2.dp,
    ) {
        LazyRow(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(matches, key = { (p, s) -> "${p.packId}:${s.stickerId}" }) { (pack, sticker) ->
                AsyncImage(
                    model = sticker.hostedUrl,
                    contentDescription = "${pack.title} sticker",
                    contentScale = ContentScale.Fit,
                    error = rememberVectorPainter(TalonIcons.BrokenImage),
                    modifier = Modifier
                        .size(52.dp)
                        .clip(MaterialTheme.shapes.small)
                        .clickable { onPick(pack, sticker) }
                        .padding(2.dp),
                )
            }
        }
    }
}

/**
 * In-composer sticker picker panel (shared between DM/Channel chat and Threads).
 * One tap sends immediately; right-click / menu stars or opens the pack sheet.
 */
@Composable
fun StickerPickerPanel(
    stickerRepo: StickerRepo,
    onSendSticker: (StickerPackEntity, StickerEntity) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    showCloseButton: Boolean = true,
    embedded: Boolean = false,
) {
    val packs by stickerRepo.packs.collectAsState(initial = emptyList())
    val stickersByPack by stickerRepo.stickersByPack.collectAsState(initial = emptyMap())
    val usage by stickerRepo.usage.collectAsState(initial = emptyList())
    val jobState by stickerRepo.jobState.collectAsState()
    val openSheet = LocalStickerSheetOpener.current
    val scope = rememberCoroutineScope()

    var selectedTab by remember { mutableStateOf(TAB_RECENTS) }
    var search by remember { mutableStateOf("") }
    var pendingDeletePack by remember { mutableStateOf<StickerPackEntity?>(null) }

    pendingDeletePack?.let { pack ->
        ConfirmDeleteStickerPackDialog(
            packTitle = pack.title,
            onConfirm = {
                pendingDeletePack = null
                stickerRepo.launchUninstallPack(pack.packId)
                if (selectedTab == pack.packId) selectedTab = TAB_RECENTS
            },
            onDismiss = { pendingDeletePack = null },
        )
    }

    // Default to the first pack when there are no recents yet.
    LaunchedEffect(packs, usage) {
        if (selectedTab == TAB_RECENTS && usage.isEmpty() && packs.isNotEmpty()) {
            selectedTab = packs.first().packId
        } else if (selectedTab != TAB_RECENTS && selectedTab != TAB_FAVORITES && packs.none { it.packId == selectedTab }) {
            selectedTab = packs.firstOrNull()?.packId ?: TAB_RECENTS
        }
    }

    val packById = remember(packs) { packs.associateBy { it.packId } }
    val stickerIndex = remember(stickersByPack) {
        buildMap<Pair<String, String>, StickerEntity> {
            stickersByPack.forEach { (pid, list) ->
                list.forEach { put(pid to it.stickerId, it) }
            }
        }
    }
    val favSet = remember(usage) {
        usage.filter { it.isFavorite }.map { it.packId to it.stickerId }.toSet()
    }

    val displayed: List<Pair<StickerPackEntity, StickerEntity>> = remember(
        search, selectedTab, packs, stickersByPack, usage, packById, stickerIndex,
    ) {
        if (search.isNotBlank()) {
            filterStickersForQuery(packs, stickersByPack, search)
        } else when (selectedTab) {
            TAB_RECENTS -> usage.filter { it.useCount > 0 }
                .sortedByDescending { it.lastUsedMs }
                .mapNotNull { u ->
                    val p = packById[u.packId] ?: return@mapNotNull null
                    val s = stickerIndex[u.packId to u.stickerId] ?: return@mapNotNull null
                    p to s
                }
            TAB_FAVORITES -> usage.filter { it.isFavorite }
                .sortedByDescending { it.lastUsedMs }
                .mapNotNull { u ->
                    val p = packById[u.packId] ?: return@mapNotNull null
                    val s = stickerIndex[u.packId to u.stickerId] ?: return@mapNotNull null
                    p to s
                }
            else -> {
                val p = packById[selectedTab]
                if (p == null) emptyList() else stickersByPack[p.packId].orEmpty().map { p to it }
            }
        }
    }

    Surface(
        modifier = if (embedded) {
            modifier.fillMaxWidth()
        } else {
            modifier
                .fillMaxWidth()
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, MaterialTheme.shapes.medium)
        },
        color = MaterialTheme.colorScheme.surface,
        shape = MaterialTheme.shapes.medium,
        shadowElevation = if (embedded) 0.dp else 4.dp,
    ) {
        Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            // Top bar: search + manage + optional close.
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                OutlinedTextField(
                    value = search,
                    onValueChange = { search = it },
                    placeholder = { Text("Search stickers or emoji", style = MaterialTheme.typography.bodySmall) },
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f),
                )
                IconButton(
                    tip = "Manage sticker packs",
                    onClick = { openSheet(StickerSheetTarget.Manager) },
                ) {
                    Icon(Icons.Filled.Settings, contentDescription = "Manage sticker packs", modifier = Modifier.size(20.dp))
                }
                if (showCloseButton) {
                    IconButton(tip = "Close stickers", onClick = onClose) {
                        Icon(Icons.Filled.Close, contentDescription = "Close stickers", modifier = Modifier.size(20.dp))
                    }
                }
            }

            // Live upload/import progress bar if a background job is running.
            StickerJobBanner(jobState, onDismiss = { stickerRepo.clearJobState() })

            // Pack tabs strip.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StickerTabChip(
                    selected = search.isBlank() && selectedTab == TAB_RECENTS,
                    onClick = { search = ""; selectedTab = TAB_RECENTS },
                ) {
                    Icon(TalonIcons.Schedule, contentDescription = "Recent stickers", modifier = Modifier.size(20.dp))
                }
                StickerTabChip(
                    selected = search.isBlank() && selectedTab == TAB_FAVORITES,
                    onClick = { search = ""; selectedTab = TAB_FAVORITES },
                ) {
                    Icon(Icons.Filled.Star, contentDescription = "Favorite stickers", modifier = Modifier.size(20.dp))
                }
                packs.forEach { pack ->
                    var tabMenuOpen by remember(pack.packId) { mutableStateOf(false) }
                    Box {
                        StickerTabChip(
                            selected = search.isBlank() && selectedTab == pack.packId,
                            onClick = { search = ""; selectedTab = pack.packId },
                            onSecondaryAction = { tabMenuOpen = true },
                        ) {
                            if (!pack.coverUrl.isNullOrBlank()) {
                                AsyncImage(
                                    model = pack.coverUrl,
                                    contentDescription = pack.title,
                                    contentScale = ContentScale.Fit,
                                    error = rememberVectorPainter(TalonIcons.BrokenImage),
                                    modifier = Modifier.size(26.dp),
                                )
                            } else {
                                Text(
                                    pack.title.take(2).uppercase(),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                        DropdownMenu(
                            expanded = tabMenuOpen,
                            onDismissRequest = { tabMenuOpen = false },
                        ) {
                            DropdownMenuItem(
                                text = { Text("View pack") },
                                onClick = {
                                    tabMenuOpen = false
                                    openSheet(StickerSheetTarget.FromManifestUrl(pack.manifestUrl))
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Delete pack", color = MaterialTheme.colorScheme.error) },
                                onClick = {
                                    tabMenuOpen = false
                                    pendingDeletePack = pack
                                },
                            )
                        }
                    }
                }
                StickerTabChip(
                    selected = false,
                    onClick = { openSheet(StickerSheetTarget.Manager) },
                ) {
                    Icon(Icons.Filled.Add, contentDescription = "Add sticker pack", modifier = Modifier.size(20.dp))
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            val activePack = if (search.isBlank()) packById[selectedTab] else null
            if (activePack != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        activePack.title,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(
                        tip = "Delete pack",
                        onClick = { pendingDeletePack = activePack },
                    ) {
                        Icon(
                            Icons.Filled.Delete,
                            contentDescription = "Delete pack",
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }

            // Grid or empty state.
            if (packs.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 18.dp, horizontal = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        "No sticker packs yet",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        "Import a Telegram sticker pack, create your own from images, or tap any sticker someone sends to install their pack.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { openSheet(StickerSheetTarget.FromTelegramInput()) }) {
                            Text("Import from Telegram")
                        }
                        OutlinedButton(onClick = { openSheet(StickerSheetTarget.Creator()) }) {
                            Text("Create pack")
                        }
                    }
                }
            } else if (displayed.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(140.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        when {
                            search.isNotBlank() -> "No stickers match \"$search\"."
                            selectedTab == TAB_RECENTS -> "Stickers you send appear here."
                            selectedTab == TAB_FAVORITES -> "Right-click or hold a sticker to favorite it."
                            else -> "Loading stickers…"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                val cols = if (isTouchPrimary) 4 else 5
                LazyVerticalGrid(
                    columns = GridCells.Fixed(cols),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(230.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(
                        items = displayed,
                        key = { (p, s) -> "${p.packId}:${s.stickerId}" },
                    ) { (pack, sticker) ->
                        var menuOpen by remember { mutableStateOf(false) }
                        val isFav = (pack.packId to sticker.stickerId) in favSet
                        Box(
                            modifier = Modifier
                                .aspectRatio(1f)
                                .clip(MaterialTheme.shapes.small)
                                .onSecondaryClick { menuOpen = true }
                                .clickable { onSendSticker(pack, sticker) }
                                .padding(4.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            AsyncImage(
                                model = sticker.hostedUrl,
                                contentDescription = "${pack.title} ${sticker.emojis}".trim(),
                                contentScale = ContentScale.Fit,
                                error = rememberVectorPainter(TalonIcons.BrokenImage),
                                modifier = Modifier.fillMaxWidth().aspectRatio(1f),
                            )
                            DropdownMenu(
                                expanded = menuOpen,
                                onDismissRequest = { menuOpen = false },
                            ) {
                                DropdownMenuItem(
                                    text = { Text(if (isFav) "Remove favorite" else "Add to favorites") },
                                    onClick = {
                                        menuOpen = false
                                        scope.launch { stickerRepo.toggleFavorite(pack.packId, sticker.stickerId) }
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text("View pack") },
                                    onClick = {
                                        menuOpen = false
                                        openSheet(StickerSheetTarget.FromManifestUrl(pack.manifestUrl))
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun StickerTabChip(
    selected: Boolean,
    onClick: () -> Unit,
    onSecondaryAction: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val bg = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface
    Box(
        modifier = Modifier
            .size(36.dp)
            .clip(MaterialTheme.shapes.small)
            .background(bg)
            .let { mod ->
                if (onSecondaryAction != null) {
                    mod
                        .onSecondaryClick(onSecondaryAction)
                        .combinedClickable(onClick = onClick, onLongClick = onSecondaryAction)
                } else {
                    mod.clickable(onClick = onClick)
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

@Composable
internal fun ConfirmDeleteStickerPackDialog(
    packTitle: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Delete \"$packTitle\"?") },
        text = {
            Text(
                "This removes the sticker pack from your library across your synced devices.",
                style = MaterialTheme.typography.bodySmall,
            )
        },
        confirmButton = {
            Button(onClick = onConfirm) { Text("Delete") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

@Composable
internal fun StickerJobBanner(
    state: StickerJobState,
    onDismiss: () -> Unit,
) {
    when (state) {
        StickerJobState.Idle -> Unit
        is StickerJobState.Running -> Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(MaterialTheme.shapes.small)
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                "${state.label} (${state.done}/${state.total})",
                style = MaterialTheme.typography.labelMedium,
            )
            if (state.total > 0) {
                LinearProgressIndicator(
                    progress = { (state.done.toFloat() / state.total.toFloat()).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
        }
        is StickerJobState.Done -> Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(MaterialTheme.shapes.small)
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text("\"${state.packTitle}\" is ready on all your devices.", style = MaterialTheme.typography.bodySmall)
                state.note?.let {
                    Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            TextButton(onClick = onDismiss) { Text("OK") }
        }
        is StickerJobState.Failed -> Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(MaterialTheme.shapes.small)
                .background(MaterialTheme.colorScheme.errorContainer)
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                state.message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val clipboard = LocalClipboardManager.current
                if (!state.details.isNullOrBlank()) {
                    TextButton(onClick = { clipboard.setText(AnnotatedString(state.details)) }) {
                        Text("Copy error details")
                    }
                }
                TextButton(onClick = onDismiss) { Text("Dismiss") }
            }
        }
    }
}

/**
 * Root modal host mounted once in both shells (`App.kt` and `TalonApp.kt`).
 * Drives Pack Preview/Install, Sticker Pack Manager, Telegram Importer,
 * Custom Pack Creator/Editor, and Share-to-Chat.
 */
@Composable
fun StickerModalHost(
    target: StickerSheetTarget?,
    stickerRepo: StickerRepo,
    chatRepo: TlonChatRepo,
    db: AppDatabase,
    onNavigate: (StickerSheetTarget?) -> Unit,
) {
    if (target == null) return
    when (target) {
        is StickerSheetTarget.FromSticker -> StickerPackPreviewDialog(
            manifestUrl = target.sticker.packRef,
            fallbackTitle = target.sticker.packTitle,
            fallbackStickerSrc = target.sticker.src,
            stickerRepo = stickerRepo,
            chatRepo = chatRepo,
            db = db,
            onDismiss = { onNavigate(null) },
            onEdit = { packId -> onNavigate(StickerSheetTarget.Creator(editPackId = packId)) },
        )
        is StickerSheetTarget.FromManifestUrl -> StickerPackPreviewDialog(
            manifestUrl = target.manifestUrl,
            fallbackTitle = "Sticker Pack",
            fallbackStickerSrc = null,
            stickerRepo = stickerRepo,
            chatRepo = chatRepo,
            db = db,
            onDismiss = { onNavigate(null) },
            onEdit = { packId -> onNavigate(StickerSheetTarget.Creator(editPackId = packId)) },
        )
        is StickerSheetTarget.FromTelegramInput -> TelegramImportDialog(
            initialInput = target.initialInput,
            stickerRepo = stickerRepo,
            onDismiss = { onNavigate(null) },
            onOpenArchiveCreator = { onNavigate(StickerSheetTarget.Creator()) },
        )
        StickerSheetTarget.Manager -> StickerManagerDialog(
            stickerRepo = stickerRepo,
            chatRepo = chatRepo,
            db = db,
            onDismiss = { onNavigate(null) },
            onOpenTarget = onNavigate,
        )
        is StickerSheetTarget.Creator -> StickerPackCreatorDialog(
            editPackId = target.editPackId,
            stickerRepo = stickerRepo,
            onDismiss = { onNavigate(null) },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StickerPackPreviewDialog(
    manifestUrl: String?,
    fallbackTitle: String,
    fallbackStickerSrc: String?,
    stickerRepo: StickerRepo,
    chatRepo: TlonChatRepo,
    db: AppDatabase,
    onDismiss: () -> Unit,
    onEdit: (String) -> Unit,
) {
    val packs by stickerRepo.packs.collectAsState(initial = emptyList())
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current

    var loading by remember(manifestUrl) { mutableStateOf(manifestUrl != null) }
    var manifest by remember(manifestUrl) { mutableStateOf<StickerPackManifest?>(null) }
    var error by remember(manifestUrl) { mutableStateOf<String?>(null) }
    var statusLine by remember { mutableStateOf<String?>(null) }
    var sharePickOpen by remember { mutableStateOf(false) }

    LaunchedEffect(manifestUrl) {
        if (manifestUrl == null) {
            loading = false
            return@LaunchedEffect
        }
        loading = true
        error = null
        stickerRepo.fetchManifest(manifestUrl)
            .onSuccess { manifest = it }
            .onFailure { error = it.message ?: "Could not load sticker pack." }
        loading = false
    }

    val installed = remember(packs, manifest, manifestUrl) {
        manifest?.let { m -> packs.firstOrNull { it.packId == m.id } }
            ?: manifestUrl?.let { url -> packs.firstOrNull { it.manifestUrl == url } }
    }
    val hasUpdate = manifest != null && installed != null && manifest!!.version > installed.version
    val isMine = manifest?.author != null && manifest?.author == chatRepo.ownShip
    var confirmDelete by remember { mutableStateOf(false) }

    if (confirmDelete && installed != null) {
        ConfirmDeleteStickerPackDialog(
            packTitle = manifest?.title ?: installed.title,
            onConfirm = {
                confirmDelete = false
                stickerRepo.launchUninstallPack(installed.packId)
                onDismiss()
            },
            onDismiss = { confirmDelete = false },
        )
    }

    if (sharePickOpen && manifest != null && manifestUrl != null) {
        val m = manifest!!
        val cover = m.stickers.firstOrNull { it.id == m.coverId } ?: m.stickers.first()
        PickConversationDialog(
            db = db,
            title = "Share \"${m.title}\" to…",
            onDismiss = { sharePickOpen = false },
            onPick = { whom ->
                sharePickOpen = false
                statusLine = "Sharing to $whom…"
                val alt = encodeStickerAlt(
                    emoji = cover.emojis.firstOrNull().orEmpty(),
                    packRef = manifestUrl,
                    packTitle = m.title,
                    stickerId = cover.id,
                )
                stickerRepo.launchAction {
                    io.nisfeb.talon.util.runSuspendCatching {
                        chatRepo.sendImage(
                            whom = whom,
                            src = cover.src,
                            width = cover.width,
                            height = cover.height,
                            alt = alt,
                        )
                    }.onSuccess { statusLine = "Shared to $whom." }
                        .onFailure { statusLine = it.message ?: "Could not share." }
                }
            },
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column {
                Text(manifest?.title ?: fallbackTitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val subtitle = buildList {
                    manifest?.author?.let { add("by ${ShipNames.resolve(it)}") }
                    manifest?.source?.takeIf { it.startsWith("telegram:") }?.let {
                        add("Telegram · ${it.removePrefix("telegram:")}")
                    }
                    manifest?.let { add("${it.stickers.size} sticker${if (it.stickers.size == 1) "" else "s"}") }
                }.joinToString(" · ")
                if (subtitle.isNotBlank()) {
                    Text(
                        subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                statusLine?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                }
                when {
                    loading -> Box(Modifier.fillMaxWidth().height(160.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                    error != null -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(error!!, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                        if (fallbackStickerSrc != null) {
                            AsyncImage(
                                model = fallbackStickerSrc,
                                contentDescription = fallbackTitle,
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.size(120.dp).align(Alignment.CenterHorizontally),
                            )
                        }
                    }
                    manifest == null -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            "This sticker does not carry a valid pack link.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (fallbackStickerSrc != null) {
                            AsyncImage(
                                model = fallbackStickerSrc,
                                contentDescription = fallbackTitle,
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.size(120.dp).align(Alignment.CenterHorizontally),
                            )
                        }
                    }
                    else -> {
                        val m = manifest!!
                        LazyVerticalGrid(
                            columns = GridCells.Fixed(4),
                            modifier = Modifier.fillMaxWidth().heightIn(max = 280.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            items(m.stickers, key = { it.id }) { s ->
                                AsyncImage(
                                    model = s.src,
                                    contentDescription = s.emojis.joinToString(" ").ifBlank { m.title },
                                    contentScale = ContentScale.Fit,
                                    error = rememberVectorPainter(TalonIcons.BrokenImage),
                                    modifier = Modifier.aspectRatio(1f).padding(2.dp),
                                )
                            }
                        }
                        if (manifestUrl != null) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                OutlinedButton(onClick = { sharePickOpen = true }) {
                                    Text("Share to chat")
                                }
                                OutlinedButton(onClick = {
                                    clipboard.setText(AnnotatedString(TalonLink.forStickerPack(manifestUrl)))
                                    statusLine = "Pack link copied."
                                }) {
                                    Text("Copy link")
                                }
                                if (installed != null && isMine) {
                                    OutlinedButton(onClick = { onEdit(installed.packId) }) {
                                        Text("Edit pack")
                                    }
                                }
                                if (installed != null && !isMine) {
                                    OutlinedButton(onClick = {
                                        statusLine = "Mirroring to your storage…"
                                        stickerRepo.launchAction {
                                            stickerRepo.mirrorPeerPack(installed.packId)
                                                .onSuccess { statusLine = "Mirrored to your storage." }
                                                .onFailure { statusLine = it.message ?: "Mirror failed." }
                                        }
                                    }) {
                                        Text("Mirror to my storage")
                                    }
                                }
                                if (installed != null) {
                                    OutlinedButton(onClick = { confirmDelete = true }) {
                                        Text("Delete pack", color = MaterialTheme.colorScheme.error)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            val m = manifest
            when {
                m != null && manifestUrl != null && installed == null -> Button(onClick = {
                    stickerRepo.launchAction {
                        stickerRepo.installFromManifest(manifestUrl, m)
                            .onSuccess { onDismiss() }
                            .onFailure { error = it.message ?: "Install failed." }
                    }
                }) { Text("Install pack") }
                m != null && manifestUrl != null && hasUpdate -> Button(onClick = {
                    stickerRepo.launchAction {
                        stickerRepo.installFromManifest(manifestUrl, m)
                            .onSuccess { onDismiss() }
                            .onFailure { error = it.message ?: "Update failed." }
                    }
                }) { Text("Update pack") }
                installed != null && m == null -> OutlinedButton(onClick = { confirmDelete = true }) {
                    Text("Delete pack", color = MaterialTheme.colorScheme.error)
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StickerManagerDialog(
    stickerRepo: StickerRepo,
    chatRepo: TlonChatRepo,
    db: AppDatabase,
    onDismiss: () -> Unit,
    onOpenTarget: (StickerSheetTarget?) -> Unit,
) {
    val packs by stickerRepo.packs.collectAsState(initial = emptyList())
    val stickersByPack by stickerRepo.stickersByPack.collectAsState(initial = emptyMap())
    val jobState by stickerRepo.jobState.collectAsState()
    val scope = rememberCoroutineScope()

    var linkInput by remember { mutableStateOf("") }
    var linkError by remember { mutableStateOf<String?>(null) }
    var pendingDeletePack by remember { mutableStateOf<StickerPackEntity?>(null) }

    pendingDeletePack?.let { pack ->
        ConfirmDeleteStickerPackDialog(
            packTitle = pack.title,
            onConfirm = {
                pendingDeletePack = null
                stickerRepo.launchUninstallPack(pack.packId)
            },
            onDismiss = { pendingDeletePack = null },
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Sticker packs") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                StickerJobBanner(jobState, onDismiss = { stickerRepo.clearJobState() })

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Button(onClick = { onOpenTarget(StickerSheetTarget.Creator()) }) {
                        Text("Create pack")
                    }
                    OutlinedButton(onClick = { onOpenTarget(StickerSheetTarget.FromTelegramInput()) }) {
                        Text("Import Telegram")
                    }
                }

                // Quick install-from-link bar (accepts talon://sticker?..., https://.../pack.json, or t.me/addstickers/...).
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    OutlinedTextField(
                        value = linkInput,
                        onValueChange = { linkInput = it; linkError = null },
                        placeholder = { Text("Paste pack or t.me/addstickers/… link", style = MaterialTheme.typography.bodySmall) },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedButton(
                        enabled = linkInput.isNotBlank(),
                        onClick = {
                            val raw = linkInput.trim()
                            val talonLink = TalonLink.parse(raw) as? TalonLink.StickerPack
                            val tgName = parseTelegramPackName(raw, allowBareName = false)
                            when {
                                talonLink != null -> onOpenTarget(StickerSheetTarget.FromManifestUrl(talonLink.manifestUrl))
                                tgName != null -> onOpenTarget(StickerSheetTarget.FromTelegramInput(tgName))
                                isSafeRemoteHttpsUrl(raw) -> onOpenTarget(StickerSheetTarget.FromManifestUrl(raw))
                                else -> linkError = "Enter a talon://sticker, https://…/pack.json, or t.me/addstickers/… link."
                            }
                        },
                    ) { Text("Open") }
                }
                linkError?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                if (packs.isEmpty()) {
                    Text(
                        "No sticker packs installed yet.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().heightIn(max = 260.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        itemsIndexed(packs, key = { _, p -> p.packId }) { idx, pack ->
                            val count = stickersByPack[pack.packId]?.size ?: 0
                            // Two-line card so Delete never clips off the right edge on phones.
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(MaterialTheme.shapes.small)
                                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f))
                                    .clickable { onOpenTarget(StickerSheetTarget.FromManifestUrl(pack.manifestUrl)) }
                                    .padding(horizontal = 8.dp, vertical = 6.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    AsyncImage(
                                        model = pack.coverUrl,
                                        contentDescription = pack.title,
                                        contentScale = ContentScale.Fit,
                                        error = rememberVectorPainter(TalonIcons.BrokenImage),
                                        modifier = Modifier.size(36.dp),
                                    )
                                    Column(Modifier.weight(1f)) {
                                        Text(pack.title, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(
                                            "$count sticker${if (count == 1) "" else "s"}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    IconButton(
                                        tip = "Delete pack",
                                        onClick = { pendingDeletePack = pack },
                                    ) {
                                        Icon(
                                            Icons.Filled.Delete,
                                            contentDescription = "Delete pack",
                                            tint = MaterialTheme.colorScheme.error,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    IconButton(
                                        tip = "Move up",
                                        enabled = idx > 0,
                                        onClick = {
                                            val ids = packs.map { it.packId }.toMutableList()
                                            val moved = ids.removeAt(idx)
                                            ids.add(idx - 1, moved)
                                            stickerRepo.launchReorderPacks(ids)
                                        },
                                    ) { Icon(Icons.Filled.KeyboardArrowUp, contentDescription = "Move up", modifier = Modifier.size(18.dp)) }
                                    IconButton(
                                        tip = "Move down",
                                        enabled = idx < packs.lastIndex,
                                        onClick = {
                                            val ids = packs.map { it.packId }.toMutableList()
                                            val moved = ids.removeAt(idx)
                                            ids.add(idx + 1, moved)
                                            stickerRepo.launchReorderPacks(ids)
                                        },
                                    ) { Icon(Icons.Filled.KeyboardArrowDown, contentDescription = "Move down", modifier = Modifier.size(18.dp)) }
                                    if (pack.author == chatRepo.ownShip) {
                                        TextButton(
                                            onClick = { onOpenTarget(StickerSheetTarget.Creator(editPackId = pack.packId)) },
                                        ) { Text("Edit") }
                                    }
                                    Spacer(Modifier.weight(1f))
                                    TextButton(
                                        onClick = { pendingDeletePack = pack },
                                    ) { Text("Delete", color = MaterialTheme.colorScheme.error) }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

@Composable
private fun TelegramImportDialog(
    initialInput: String,
    stickerRepo: StickerRepo,
    onDismiss: () -> Unit,
    onOpenArchiveCreator: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val jobState by stickerRepo.jobState.collectAsState()
    var input by remember(initialInput) { mutableStateOf(initialInput) }
    var loading by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf<TelegramPackPreview?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    fun loadPreview() {
        if (input.isBlank() || loading) return
        loading = true
        error = null
        preview = null
        scope.launch {
            stickerRepo.previewTelegramPack(input)
                .onSuccess { preview = it }
                .onFailure { error = it.message ?: "Could not load Telegram sticker pack." }
            loading = false
        }
    }

    LaunchedEffect(initialInput) {
        if (initialInput.isNotBlank()) loadPreview()
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Import from Telegram") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    "Paste a Telegram sticker pack link (t.me/addstickers/<name>) or pack short name. Stickers are uploaded once to your storage so they work on all your devices and in Tlon.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    OutlinedTextField(
                        value = input,
                        onValueChange = { input = it; error = null },
                        placeholder = { Text("t.me/addstickers/Animals", style = MaterialTheme.typography.bodySmall) },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedButton(enabled = input.isNotBlank() && !loading, onClick = ::loadPreview) {
                        Text("Preview")
                    }
                }
                StickerJobBanner(jobState, onDismiss = { stickerRepo.clearJobState() })
                if (loading) {
                    Box(Modifier.fillMaxWidth().height(100.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                }
                error?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
                preview?.let { p ->
                    Text(
                        "${p.title} · ${p.stickers.size} stickers",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    if (p.hasAnimatedOrVideo) {
                        Text(
                            "Contains animated/video stickers — converted to animated WebP where supported, otherwise imported as still thumbnails.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(4),
                        modifier = Modifier.fillMaxWidth().heightIn(max = 200.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        items(p.stickers.take(32), key = { it.fileUniqueId }) { s ->
                            val thumb = stickerRepo.telegramPreviewThumbUrl(p, s)
                            Box(
                                modifier = Modifier
                                    .aspectRatio(1f)
                                    .clip(MaterialTheme.shapes.small)
                                    .background(MaterialTheme.colorScheme.surfaceVariant),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (thumb != null) {
                                    AsyncImage(
                                        model = thumb,
                                        contentDescription = s.emoji.ifBlank { p.title },
                                        contentScale = ContentScale.Fit,
                                        modifier = Modifier.fillMaxWidth().aspectRatio(1f).padding(2.dp),
                                    )
                                } else {
                                    Text(s.emoji.ifBlank { "🖼" }, style = MaterialTheme.typography.titleMedium)
                                }
                            }
                        }
                    }
                }
                TextButton(onClick = onOpenArchiveCreator) {
                    Text("Or import a local .zip / .wastickers archive…")
                }
            }
        },
        confirmButton = {
            val p = preview
            if (p != null) {
                Button(
                    enabled = jobState !is StickerJobState.Running,
                    onClick = {
                        stickerRepo.launchImportTelegramPack(p)
                        onDismiss()
                    },
                ) { Text("Import pack") }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun StickerPackCreatorDialog(
    editPackId: String?,
    stickerRepo: StickerRepo,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val pickImages = rememberMultiImagePicker()
    val pickFile = rememberAnyFilePicker()
    val jobState by stickerRepo.jobState.collectAsState()

    var seeded by remember(editPackId) { mutableStateOf(editPackId == null) }
    var title by remember(editPackId) { mutableStateOf("") }
    var drafts by remember(editPackId) { mutableStateOf<List<CustomStickerDraft>>(emptyList()) }
    // Keep raw text per draft id so trailing spaces aren't eaten while typing multiple emoji tags.
    var emojiTextById by remember(editPackId) { mutableStateOf<Map<String, String>>(emptyMap()) }
    var error by remember { mutableStateOf<String?>(null) }
    var picking by remember { mutableStateOf(false) }

    // Direct suspend DAO load so editing never races Room's Flow initial empty emission.
    LaunchedEffect(editPackId) {
        if (editPackId == null) {
            seeded = true
            return@LaunchedEffect
        }
        val loaded = stickerRepo.loadPackForEdit(editPackId)
        if (loaded != null) {
            val (pack, rows) = loaded
            title = pack.title
            drafts = rows.map { s ->
                CustomStickerDraft(
                    id = s.stickerId,
                    fileName = "${s.stickerId}.webp",
                    mimeType = s.mimeType,
                    hostedUrl = s.hostedUrl,
                    width = s.width,
                    height = s.height,
                    animated = s.animated,
                    sha256 = s.sha256,
                    emojis = s.emojis.split(' ').filter { it.isNotBlank() },
                )
            }
            emojiTextById = drafts.associate { it.id to it.emojis.joinToString(" ") }
        } else {
            error = "Sticker pack could not be loaded."
        }
        seeded = true
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (editPackId != null) "Edit sticker pack" else "Create sticker pack") },
        text = {
            if (!seeded) {
                Box(Modifier.fillMaxWidth().height(140.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            } else {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { if (it.length <= 64) title = it; error = null },
                    label = { Text("Pack title") },
                    placeholder = { Text("e.g. Office Memes") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    OutlinedButton(
                        enabled = !picking && drafts.size < MAX_STICKERS_PER_PACK,
                        onClick = {
                            scope.launch {
                                picking = true
                                runCatching { pickImages() }
                                    .onSuccess { picked ->
                                        val remaining = (MAX_STICKERS_PER_PACK - drafts.size).coerceAtLeast(0)
                                        val nextIdx = drafts.size + 1
                                        val added = picked.take(remaining).mapIndexed { i, p ->
                                            CustomStickerDraft(
                                                id = "s${nextIdx + i}_${io.nisfeb.talon.util.nowMs()}",
                                                fileName = p.displayName,
                                                mimeType = sniffStickerMime(p.bytes, p.mimeType, p.displayName),
                                                rawBytes = p.bytes,
                                            )
                                        }
                                        drafts = drafts + added
                                        error = null
                                    }
                                    .onFailure { error = it.message ?: "Could not read images." }
                                picking = false
                            }
                        },
                    ) { Text("Add images") }
                    OutlinedButton(
                        enabled = !picking,
                        onClick = {
                            scope.launch {
                                picking = true
                                runCatching { pickFile() }
                                    .onSuccess { picked ->
                                        if (picked != null) {
                                            stickerRepo.extractArchiveDrafts(picked.bytes)
                                                .onSuccess { (archiveTitle, items) ->
                                                    if (title.isBlank() && !archiveTitle.isNullOrBlank()) title = archiveTitle
                                                    val remaining = (MAX_STICKERS_PER_PACK - drafts.size).coerceAtLeast(0)
                                                    drafts = drafts + items.take(remaining)
                                                    error = null
                                                }
                                                .onFailure { error = it.message ?: "Could not read archive." }
                                        }
                                    }
                                    .onFailure { error = it.message ?: "Could not read archive." }
                                picking = false
                            }
                        },
                    ) { Text("Import .zip / .wastickers") }
                }

                error?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }

                Text(
                    "${drafts.size} / $MAX_STICKERS_PER_PACK stickers (WebP, PNG, GIF, JPEG; auto-scaled to 512px, metadata stripped)",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                if (drafts.isNotEmpty()) {
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().heightIn(max = 240.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        itemsIndexed(drafts, key = { _, d -> d.id }) { idx, d ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(MaterialTheme.shapes.small)
                                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f))
                                    .padding(6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                AsyncImage(
                                    model = d.hostedUrl ?: d.rawBytes,
                                    contentDescription = d.fileName,
                                    contentScale = ContentScale.Fit,
                                    error = rememberVectorPainter(TalonIcons.BrokenImage),
                                    modifier = Modifier.size(44.dp),
                                )
                                OutlinedTextField(
                                    value = emojiTextById[d.id] ?: d.emojis.joinToString(" "),
                                    onValueChange = { raw ->
                                        emojiTextById = emojiTextById + (d.id to raw)
                                        val tags = raw.split(Regex("\\s+")).filter { it.isNotBlank() }.take(8)
                                        drafts = drafts.toMutableList().also { list ->
                                            list[idx] = d.copy(emojis = tags)
                                        }
                                    },
                                    placeholder = { Text("Emoji tag (e.g. 😂)", style = MaterialTheme.typography.labelSmall) },
                                    singleLine = true,
                                    textStyle = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.weight(1f),
                                )
                                IconButton(
                                    tip = "Move up",
                                    enabled = idx > 0,
                                    onClick = {
                                        val list = drafts.toMutableList()
                                        val item = list.removeAt(idx)
                                        list.add(idx - 1, item)
                                        drafts = list
                                    },
                                ) { Icon(Icons.Filled.KeyboardArrowUp, contentDescription = "Move up", modifier = Modifier.size(18.dp)) }
                                IconButton(
                                    tip = "Remove",
                                    onClick = {
                                        drafts = drafts.filterIndexed { i, _ -> i != idx }
                                        emojiTextById = emojiTextById - d.id
                                    },
                                ) { Icon(Icons.Filled.Delete, contentDescription = "Remove", modifier = Modifier.size(18.dp)) }
                            }
                        }
                    }
                }
            }
            }
        },
        confirmButton = {
            Button(
                enabled = seeded && title.isNotBlank() && drafts.isNotEmpty() && jobState !is StickerJobState.Running,
                onClick = {
                    stickerRepo.launchPublishCustomPack(
                        title = title,
                        items = drafts,
                        existingPackId = editPackId,
                    )
                    onDismiss()
                },
            ) {
                Text(if (editPackId != null) "Save & upload" else "Create & upload")
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (editPackId != null) {
                    var confirmDelete by remember { mutableStateOf(false) }
                    if (confirmDelete) {
                        ConfirmDeleteStickerPackDialog(
                            packTitle = title.ifBlank { "this pack" },
                            onConfirm = {
                                confirmDelete = false
                                stickerRepo.launchUninstallPack(editPackId)
                                onDismiss()
                            },
                            onDismiss = { confirmDelete = false },
                        )
                    }
                    TextButton(onClick = { confirmDelete = true }) {
                        Text("Delete pack", color = MaterialTheme.colorScheme.error)
                    }
                }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        },
    )
}
