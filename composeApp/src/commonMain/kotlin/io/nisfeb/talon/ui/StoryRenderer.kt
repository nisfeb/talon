package io.nisfeb.talon.ui

import androidx.compose.foundation.horizontalScroll
import kotlinx.datetime.number
import io.nisfeb.talon.util.createTempFileUri
import io.nisfeb.talon.util.formatDecimals
import kotlinx.datetime.toLocalDateTime

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import kotlinx.coroutines.launch
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import io.nisfeb.talon.data.MessageEntity
import io.nisfeb.talon.urbit.StoryCache
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import io.nisfeb.talon.urbit.MENTION_TAG
import io.nisfeb.talon.urbit.StoryPart
import io.nisfeb.talon.urbit.URL_TAG
import kotlinx.coroutines.sync.withLock
import io.nisfeb.talon.ui.icons.TalonIcons
import io.nisfeb.talon.ui.theme.accentInk

/**
 * Resolver for citation lookups. The production app couples this
 * directly to TalonApplication; commonMain takes it via a
 * CompositionLocal so each entry point provides its own implementation.
 *
 * `findLocal` should hit the local DB; `fetchPost`/`fetchReply` scry
 * the channel for cites the local window doesn't already contain.
 */
interface CiteResolver {
    suspend fun findLocal(whom: String, da: String): MessageEntity?
    suspend fun fetchPost(whom: String, da: String): MessageEntity?
    suspend fun fetchReply(whom: String, postDa: String, replyDa: String): MessageEntity?

    /** False for a channel in a group this ship is not in: its posts are asked of its host. */
    suspend fun holds(whom: String): Boolean = true

    /** A post of a channel this ship is not in, asked of its host. */
    suspend fun fetchOutside(whom: String, postDa: String, replyDa: String?): io.nisfeb.talon.urbit.Said =
        io.nisfeb.talon.urbit.Said.NoAnswer

    /** Its host's preview of a channel this ship is not in. */
    suspend fun previewChannel(whom: String): io.nisfeb.talon.urbit.ChannelPreview? = null
}

val LocalCiteResolver = compositionLocalOf<CiteResolver?> { null }

/**
 * What a tap on a rendered citation does. Provided once at the app
 * root, next to [LocalCiteResolver], so a cite behaves identically
 * wherever it is rendered — chat, thread, notebook post, gallery. The
 * default no-op keeps previews and tests renderable without a shell.
 */
/**
 * Inside a DM request: a stranger's pictures, link previews and media are
 * not fetched, so nothing of theirs loads on this device, and tells their
 * server it was seen, before the owner accepts (2026-11-08). Provided by
 * the chat screen for a request.
 */
val LocalGuardedContent = staticCompositionLocalOf { false }

val LocalCitationOpen = compositionLocalOf<(StoryPart.Citation) -> Unit> { {} }

/** What a tap on a rendered sticker does: opens the sticker pack sheet. Provided at the app root. */
val LocalStickerTap = compositionLocalOf<(StoryPart.Sticker) -> Unit> { {} }

/** True when a message consists solely of a sticker (drawn chromeless, without a coloured bubble). */
fun isStickerOnly(parts: List<StoryPart>): Boolean =
    parts.size == 1 && parts[0] is StoryPart.Sticker

/** Names a channel nest the way the lists do ("Group · Channel"). Null
 *  keeps the parser's raw "#nest" label. */
val LocalPlaceName = compositionLocalOf<(String) -> String?> { { null } }

/**
 * Resolve a ship to the name to show for it. The default applies the
 * mnemonym fallback (`.hollow.mint.gecko` for a ship with no nick), so
 * a quoted post's author never shows a bare @p even on a surface with
 * no contact data. Chat surfaces override this with the full
 * `ContactMap.displayName`, which prefers a nickname the viewer set.
 */
val LocalDisplayName = compositionLocalOf<(String) -> String> {
    { ship -> ShipNames.resolve(ship) }
}

/**
 * Process-level cache + per-key dedup for citation resolution.
 * Without this, N visible citations to the same channel/post each
 * fire their own scry — a dense chat with 8 cites = 8 redundant
 * network round-trips, and scrolling re-creates the Composables
 * so cites re-resolve every time they re-enter the viewport.
 *
 * Caches positives only; null results are retried (a scry that
 * failed once might succeed later when network improves). The
 * underlying message body is effectively immutable for cite
 * purposes (edits / deletes show in separate UI), so unbounded
 * cache growth is fine — bounded by unique (whom, postDa) pairs
 * the user has viewed in a session, GC'd on process exit.
 *
 * The per-key Mutex serializes concurrent loads for the same key
 * so simultaneous renders coalesce into one network call.
 */
internal object CiteCache {
    private val lock = kotlinx.atomicfu.locks.SynchronizedObject()
    private val cache = HashMap<Pair<String, String>, MessageEntity>()
    private val mutexes = HashMap<Pair<String, String>, kotlinx.coroutines.sync.Mutex>()

    /**
     * When a quote last could not be found. Forgotten, one that does not
     * resolve (deleted, or a reply now read with its whole thread) was
     * asked of the ship again each time its row came back into view.
     */
    private val misses = HashMap<Pair<String, String>, Long>()
    private const val MISS_KEPT_MS = 2 * 60_000L

    suspend fun resolve(
        whom: String,
        da: String,
        load: suspend () -> MessageEntity?,
    ): MessageEntity? {
        val key = whom to da
        kotlinx.atomicfu.locks.synchronized(lock) { cache[key] }?.let { return it }
        val missedAt = kotlinx.atomicfu.locks.synchronized(lock) { misses[key] }
        if (missedAt != null && io.nisfeb.talon.util.nowMs() - missedAt < MISS_KEPT_MS) return null
        val mutex = kotlinx.atomicfu.locks.synchronized(lock) {
            mutexes.getOrPut(key) { kotlinx.coroutines.sync.Mutex() }
        }
        return mutex.withLock {
            val cached = kotlinx.atomicfu.locks.synchronized(lock) { cache[key] }
            if (cached != null) return@withLock cached
            val result = load()
            kotlinx.atomicfu.locks.synchronized(lock) {
                if (result != null) { cache[key] = result; misses.remove(key) } else misses[key] = io.nisfeb.talon.util.nowMs()
                mutexes.remove(key)
            }
            result
        }
    }
}

enum class MediaKind { AUDIO, VIDEO }

fun classifyMediaUrl(url: String): MediaKind? {
    val lower = url.lowercase().substringBefore('?').substringBefore('#')
    return when {
        lower.endsWith(".mp3") || lower.endsWith(".m4a") || lower.endsWith(".aac") ||
            lower.endsWith(".wav") || lower.endsWith(".ogg") || lower.endsWith(".flac") ->
            MediaKind.AUDIO
        lower.endsWith(".mp4") || lower.endsWith(".webm") || lower.endsWith(".mov") ||
            lower.endsWith(".m4v") -> MediaKind.VIDEO
        else -> null
    }
}

/**
 * All (url, kind) media references in a parsed story, in order.
 *
 * Image parts count. Tlon sends a video as an image block with the
 * `.mp4` in its `src`, and this walked only the text parts, so a
 * shared video never reached a player: it went to the image loader,
 * which cannot decode a video, and the message looked empty.
 */
fun mediaInStory(parts: List<StoryPart>): List<Pair<String, MediaKind>> {
    val out = mutableListOf<Pair<String, MediaKind>>()
    val seen = mutableSetOf<String>()
    for (p in parts) {
        when (p) {
            is StoryPart.Image -> {
                if (p.src in seen) continue
                val kind = classifyMediaUrl(p.src) ?: continue
                out += p.src to kind
                seen += p.src
            }
            is StoryPart.Text -> {
                val anns = p.text.getStringAnnotations(URL_TAG, 0, p.text.length)
                for (a in anns) {
                    if (a.item in seen) continue
                    val kind = classifyMediaUrl(a.item) ?: continue
                    out += a.item to kind
                    seen += a.item
                }
            }
            else -> Unit
        }
    }
    return out
}

/**
 * [this] with its links and mentions in [color], the theme's link colour,
 * over the blues they were parsed in; unchanged where the theme sets none.
 */
internal fun AnnotatedString.withLinkColor(color: androidx.compose.ui.graphics.Color?): AnnotatedString {
    if (color == null) return this
    val spans = getStringAnnotations(0, length).filter { it.tag == URL_TAG || it.tag == MENTION_TAG }
    if (spans.isEmpty()) return this
    return androidx.compose.ui.text.buildAnnotatedString {
        append(this@withLinkColor)
        spans.forEach { addStyle(androidx.compose.ui.text.SpanStyle(color = color), it.start, it.end) }
    }
}

/**
 * The link or mention under [pos]: the glyph the pointer is on, not the
 * caret nearest it, so blank space past the end of a line is not the
 * link that ends it. Tap and hover both ask this, so the hand shows
 * exactly where a click opens something.
 */
internal fun TextLayoutResult.spanAt(text: AnnotatedString, pos: Offset): AnnotatedString.Range<String>? {
    val char = glyphAt(text, pos) ?: return null
    return text.getStringAnnotations(char, char + 1).firstOrNull { it.tag == URL_TAG || it.tag == MENTION_TAG }
}

/**
 * The hand over a link or mention (an @p, a mnemonym, a nickname), as
 * over any link. These spans are string annotations with their own tap
 * handling, which Compose gives no cursor. Over a span it overrides
 * the I-beam the selectable text sets for itself; elsewhere it defers.
 */
@Composable
private fun Modifier.handOverSpans(text: AnnotatedString, layout: State<TextLayoutResult?>): Modifier {
    var over by remember(text) { mutableStateOf(false) }
    return pointerInput(text) {
        awaitPointerEventScope {
            while (true) {
                val e = awaitPointerEvent()
                val pos = e.changes.firstOrNull()?.position ?: continue
                over = e.type != PointerEventType.Exit && layout.value?.spanAt(text, pos) != null
            }
        }
    // Always attached: adding and removing it moved the tap detector in
    // the chain, which reset it between a press and its release.
    }.pointerHoverIcon(if (over) PointerIcon.Hand else PointerIcon.Text, overrideDescendants = over)
}

/** How much larger an emoji-only message draws than body text. */
internal const val JUMBO_EMOJI_SCALE = 2.5f

@Composable
fun StoryRenderer(
    parts: List<StoryPart>,
    modifier: Modifier = Modifier,
    onMentionTap: (String) -> Unit = {},
    // The gallery and notebook posts passed none, and every link in
    // them did nothing.
    onLinkTap: (String) -> Unit = rememberLinkOpener(),
    onImageTap: (String) -> Unit = {},
    /** Reactions on this message, used by the poll widget to render
     *  per-option tallies. */
    reactions: List<io.nisfeb.talon.data.ReactionEntity> = emptyList(),
    /** Viewer's own patp — lets the poll widget highlight the row the
     *  viewer already voted for. */
    ourPatp: String? = null,
    /** Tap-an-option callback: the renderer invokes this with the
     *  keycap emoji the user tapped. Host is expected to do the same
     *  toggle-on-same / replace-on-different logic used by the normal
     *  reaction pills. */
    onPollVote: ((emoji: String) -> Unit)? = null,
    /** A plain tap on the message text that did NOT hit a link or
     *  mention. The row uses this to open its action menu (tapping a
     *  message reveals the menu). Annotated text consumes its own
     *  taps, so without this hook a tap on the non-link part of a
     *  message containing a link would be swallowed; plain text falls
     *  through to the row's own clickable instead. */
    onMessageTap: (() -> Unit)? = null,
    /** Who posted it, for Run on its code ([LocalCodeRunner]); null offers none. */
    author: String? = null,
) {
    // SelectionContainer makes the rendered text drag-selectable on
    // both targets — mouse-drag on desktop, long-press-and-drag on
    // Android. The action sheet used to be wired to long-press here
    // and on the parent row; both paths were removed so Compose's
    // selection gesture has unobstructed ownership of long-press
    // inside text. The action menu is reached by tapping the row on
    // touch (onMessageTap) and by the row's hover "⋯" on desktop —
    // right-click can't be used here, this SelectionContainer eats it.
    val linkColor = io.nisfeb.talon.ui.theme.LocalLinkColor.current
    val link = rememberLinkUnder()
    CopyLinkMenu(link, modifier) {
    SelectionContainer {
    Column(
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        parts.forEach { part ->
            when (part) {
                is StoryPart.Text -> {
                    val hasSpans = part.text.spanStyles.isNotEmpty() ||
                        part.text.paragraphStyles.isNotEmpty()
                    val hasAnnotations = part.text
                        .getStringAnnotations(0, part.text.length)
                        .isNotEmpty()

                    if (!hasSpans && !hasAnnotations) {
                        // A message that is only an emoji or three draws
                        // them large; the same emoji in a sentence stays
                        // text-sized.
                        val jumbo = parts.size == 1 && remember(part.text) { isJumboEmoji(part.text.text) }
                        val body = MaterialTheme.typography.bodyMedium
                        Text(
                            remember(part.text, jumbo) { (if (jumbo) part.text.text.trim() else part.text.text).applyEmojiSpans() },
                            style = if (jumbo) body.copy(fontSize = body.fontSize * JUMBO_EMOJI_SCALE, lineHeight = body.fontSize * JUMBO_EMOJI_SCALE * 1.2f) else body,
                        )
                    } else {
                        val layout = remember { mutableStateOf<TextLayoutResult?>(null) }
                        Text(
                            text = remember(part.text, linkColor) { part.text.withLinkColor(linkColor).applyEmojiSpans() },
                            style = MaterialTheme.typography.bodyMedium,
                            onTextLayout = { layout.value = it },
                            modifier = if (hasAnnotations) {
                                Modifier.handOverSpans(part.text, layout).pressedLink(part.text, { layout.value }, link).pointerInput(part.text) {
                                    // No onLongPress here — long-press is
                                    // owned by SelectionContainer (text
                                    // selection start). Tap stays bound to
                                    // URL / mention navigation.
                                    detectTapGestures(
                                        onTap = { pos ->
                                            val ann = layout.value?.spanAt(part.text, pos)
                                            when (ann?.tag) {
                                                URL_TAG -> onLinkTap(ann.item)
                                                MENTION_TAG -> onMentionTap(ann.item)
                                                // Tap landed on text, not a link →
                                                // bubble up to open the message menu.
                                                else -> onMessageTap?.invoke()
                                            }
                                        },
                                    )
                                }
                            } else Modifier,
                        )
                    }
                }

                // An image block whose src is a video or a sound is not
                // an image: it plays below with the rest of the media.
                is StoryPart.Image -> if (LocalGuardedContent.current) {
                    GuardedPicture()
                } else if (classifyMediaUrl(part.src) == null) {
                    // Both dims must be positive: width comes off the
                    // wire unclamped, and aspectRatio() throws on <= 0
                    // — a remote message with width: 0 would crash the
                    // whole screen every time it scrolled into view.
                    val aspect = if (part.width != null && part.height != null &&
                        part.width > 0 && part.height > 0
                    ) {
                        part.width.toFloat() / part.height.toFloat()
                    } else null
                    AsyncImage(
                        model = part.src,
                        contentDescription = part.alt,
                        contentScale = ContentScale.Fit,
                        // The default (low) filter aliases a large photo
                        // scaled into a chat column; it read as compression.
                        filterQuality = androidx.compose.ui.graphics.FilterQuality.High,
                        // A dead URL used to render as a 0-height nothing —
                        // the message looked empty. The tile makes the
                        // failure visible.
                        error = rememberVectorPainter(TalonIcons.BrokenImage),
                        modifier = Modifier
                            .widthIn(max = 320.dp)
                            .heightIn(max = 360.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                            .clickable { onImageTap(part.src) }
                            // Reserve the declared aspect so the reversed
                            // list doesn't reflow under the reader when
                            // the bitmap lands.
                            .let {
                                if (aspect != null) it.fillMaxWidth().aspectRatio(aspect)
                                else it
                            },
                    )
                }

                is StoryPart.Sticker -> if (LocalGuardedContent.current) {
                    GuardedSticker()
                } else {
                    val onStickerTap = LocalStickerTap.current
                    val uiSettings = LocalUiSettings.current
                    val animateStickers = if (uiSettings != null) {
                        uiSettings.animateStickers.collectAsState().value
                    } else true
                    val platformContext = coil3.compose.LocalPlatformContext.current
                    val model = remember(part.src, animateStickers, platformContext) {
                        if (animateStickers) part.src
                        else coil3.request.ImageRequest.Builder(platformContext)
                            .data(part.src)
                            .memoryCacheKey("${part.src}#static")
                            .apply { extras[ANIMATE_IMAGE_EXTRA] = false }
                            .build()
                    }
                    val aspect = if (part.width != null && part.height != null &&
                        part.width > 0 && part.height > 0
                    ) {
                        (part.width.toFloat() / part.height.toFloat()).coerceIn(0.4f, 2.5f)
                    } else 1f
                    AsyncImage(
                        model = model,
                        contentDescription = io.nisfeb.talon.urbit.stickerPlainText(part.emoji),
                        contentScale = ContentScale.Fit,
                        filterQuality = androidx.compose.ui.graphics.FilterQuality.Medium,
                        error = rememberVectorPainter(TalonIcons.BrokenImage),
                        modifier = Modifier
                            .widthIn(min = 96.dp, max = 168.dp)
                            .heightIn(min = 96.dp, max = 168.dp)
                            .aspectRatio(aspect, matchHeightConstraintsFirst = aspect < 1f)
                            .clickable { onStickerTap(part) },
                    )
                }

                // A code block reads as one: its own panel with an edge (on
                // the dark theme the panel alone was the chat's colour, so
                // code looked like loose monospace lines), and long lines
                // scroll sideways instead of wrapping.
                // Where a swipe across a message replies (touch), the lines
                // wrap: a sideways scroll there took the swipe first.
                is StoryPart.Code -> Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(8.dp),
                    // outlineVariant was the panel's own colour on the dark theme.
                    border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)),
                ) {
                    val scrolls = !io.nisfeb.talon.ui.isTouchSwipeNavSupported
                    Text(
                        part.code,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        softWrap = !scrolls,
                        modifier = Modifier
                            .then(if (scrolls) Modifier.horizontalScroll(androidx.compose.foundation.rememberScrollState()) else Modifier)
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                    )
                }

                is StoryPart.Table -> {
                    val cols = maxOf(
                        part.header.size,
                        part.rows.maxOfOrNull { it.size } ?: 0,
                    )
                    val outline = MaterialTheme.colorScheme.outlineVariant
                    Column(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .border(1.dp, outline, RoundedCornerShape(8.dp)),
                    ) {
                        StoryTableRow(part.header, cols, header = true, outline = outline)
                        part.rows.forEach { row ->
                            HorizontalDivider(color = outline)
                            StoryTableRow(row, cols, header = false, outline = outline)
                        }
                    }
                }

                is StoryPart.LinkPreview -> if (!LocalGuardedContent.current) InlineLinkPreview(preview = part) {
                    onLinkTap(part.url)
                }

                is StoryPart.Citation -> InlineCitation(cite = part)

                is StoryPart.TzWidget -> TzWidgetBlock(
                    instantEpochMs = part.instantEpochMs,
                    sourceLabel = part.sourceLabel,
                )

                is StoryPart.CalWidget -> CalWidgetBlock(
                    startEpochMs = part.startEpochMs,
                    endEpochMs = part.endEpochMs,
                    title = part.title,
                    reactions = reactions,
                    ourPatp = ourPatp,
                    onReply = onPollVote,
                )

                is StoryPart.PollWidget -> PollWidgetBlock(
                    question = part.question,
                    options = part.options,
                    reactions = reactions,
                    ourPatp = ourPatp,
                    onVote = onPollVote,
                )

                is StoryPart.LocWidget -> LocWidgetBlock(
                    lat = part.lat,
                    lng = part.lng,
                )
            }
            if (author != null) RunCodeButton(author, remember(part) { io.nisfeb.talon.urbit.dojoCommands(part) })
        }

        // Inline media players below the text content, one per linked
        // audio/video URL (de-duped). Lets senders just paste a URL and
        // get playback without needing a bespoke block type. Android
        // host installs a real ExoPlayer-backed renderer via
        // [LocalInlineMediaPlayer]; desktop / unset falls through to a
        // tap-to-open-in-browser pill (the FallbackInlineMediaRow).
        val inlinePlayer = LocalInlineMediaPlayer.current
        // Memoize the media-extraction walk: it allocates a list + a
        // hash set and visits every annotation of every Text part.
        // Without `remember`, every recomposition (caused by ANY
        // upstream state change a row reads) re-does the walk for
        // every visible row.
        val media = remember(parts) { mediaInStory(parts) }
        if (!LocalGuardedContent.current) media.forEach { (url, kind) ->
            if (inlinePlayer != null) {
                inlinePlayer(url, kind)
            } else {
                FallbackInlineMediaRow(url, kind)
            }
        }
    }
    } // SelectionContainer
    } // CopyLinkMenu
}

/**
 * Composable slot for inline audio/video playback inside chat
 * messages. Android binds this to ExoPlayer-backed [InlineAudioPlayer]
 * / [InlineVideoPlayer] so received voice messages and shared
 * audio/video URLs play directly in the chat row. Unset (desktop and
 * tests) falls through to [FallbackInlineMediaRow], a tap-to-open
 * browser handoff that keeps the feature usable without a platform
 * media stack.
 */
val LocalInlineMediaPlayer:
    androidx.compose.runtime.ProvidableCompositionLocal<
        (@Composable (url: String, kind: MediaKind) -> Unit)?
    > = androidx.compose.runtime.compositionLocalOf { null }

/**
 * Routes for entity-style external launches (calendar event, maps
 * pin). Android binds these to platform Intents
 * (CalendarContract.ACTION_INSERT, geo://lat,lng) so the user lands
 * directly in their calendar / maps app. Unset (desktop) falls
 * through to a generic URI-handler / browser handoff — the calendar
 * path uses an .ics tempfile, the maps path uses an OSM web URL.
 */
fun interface CalendarLauncher {
    fun launch(startEpochMs: Long, endEpochMs: Long, title: String)
}
fun interface MapsLauncher {
    fun launch(lat: Double, lng: Double)
}
val LocalCalendarLauncher:
    androidx.compose.runtime.ProvidableCompositionLocal<CalendarLauncher?> =
    androidx.compose.runtime.compositionLocalOf { null }
val LocalMapsLauncher:
    androidx.compose.runtime.ProvidableCompositionLocal<MapsLauncher?> =
    androidx.compose.runtime.compositionLocalOf { null }

/** One row of a markdown [StoryPart.Table]. Cells share the row width
 *  equally; vertical dividers separate columns, and the header row gets a
 *  tinted background + bold text. `IntrinsicSize.Min` makes the dividers
 *  span the tallest cell so wrapped text still lines up. */
@Composable
private fun StoryTableRow(
    cells: List<AnnotatedString>,
    cols: Int,
    header: Boolean,
    outline: Color,
) {
    val rowBg = if (header) MaterialTheme.colorScheme.surfaceVariant else Color.Unspecified
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(rowBg)
            .height(IntrinsicSize.Min),
    ) {
        for (c in 0 until cols) {
            if (c > 0) VerticalDivider(color = outline)
            Text(
                text = cells.getOrElse(c) { AnnotatedString("") }.applyEmojiSpans(),
                style = MaterialTheme.typography.bodyMedium.let {
                    if (header) it.copy(fontWeight = FontWeight.Bold) else it
                },
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
            )
        }
    }
}

@Composable
internal fun FallbackInlineMediaRow(url: String, kind: MediaKind) {
    val uriHandler = androidx.compose.ui.platform.LocalUriHandler.current
    val label = when (kind) {
        MediaKind.AUDIO -> "🔊 Play $url"
        MediaKind.VIDEO -> "🎬 Play $url"
    }
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier
            .fillMaxWidth()
            .clickable { runCatching { uriHandler.openUri(url) } },
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
        )
    }
}

/** Where a request's picture would be: said, not fetched ([LocalGuardedContent]). */
@Composable
private fun GuardedPicture() {
    Text(
        "Picture hidden until you accept",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(horizontal = 12.dp, vertical = 10.dp),
    )
}

/** Where a request's sticker would be: said, not fetched ([LocalGuardedContent]). */
@Composable
private fun GuardedSticker() {
    Text(
        "Sticker hidden until you accept",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(horizontal = 12.dp, vertical = 10.dp),
    )
}

@Composable
private fun InlineLinkPreview(
    preview: StoryPart.LinkPreview,
    onTap: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .widthIn(max = 420.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .clickable(onClick = onTap)
            .padding(8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        if (!preview.imageUrl.isNullOrBlank()) {
            AsyncImage(
                model = preview.imageUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                filterQuality = androidx.compose.ui.graphics.FilterQuality.High,
                modifier = Modifier
                    .widthIn(max = 96.dp)
                    .heightIn(min = 72.dp, max = 72.dp)
                    .clip(RoundedCornerShape(6.dp)),
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            val caption = preview.siteName
                ?: runCatching {
                    io.ktor.http.Url(preview.url).host.removePrefix("www.")
                        .takeIf { it.isNotBlank() }
                }.getOrNull()
                ?: preview.url
            Text(
                caption,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (!preview.title.isNullOrBlank()) {
                Text(
                    preview.title,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    maxLines = 2,
                )
            }
            if (!preview.description.isNullOrBlank()) {
                Text(
                    preview.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                )
            }
        }
    }
}

@Composable
private fun InlineCitation(cite: StoryPart.Citation) {
    val tappable = cite.openTarget != null
    val resolver = LocalCiteResolver.current
    val open = LocalCitationOpen.current

    // Resolve cite → stored message, falling back to a channel scry
    // when the post isn't in our local window. Routes through
    // CiteCache so 50 cites in viewport for the same channel/post
    // coalesce into one network call instead of stampeding the
    // ship with 50.
    var resolved by remember(cite) { mutableStateOf<MessageEntity?>(null) }
    // A channel this ship is not in: its host is asked for the post and
    // for the channel's names, in place of the bare id the cite carries.
    var outside by remember(cite) { mutableStateOf<Outside?>(null) }
    var notOurs by remember(cite) { mutableStateOf(false) }
    LaunchedEffect(cite, resolver) {
        if (resolver == null) return@LaunchedEffect
        val whom = cite.openTarget ?: return@LaunchedEffect
        val da = cite.replyDa ?: cite.postDa ?: return@LaunchedEffect
        val postDa = cite.postDa
        if (postDa != null && io.nisfeb.talon.urbit.isChannelNest(whom) && !resolver.holds(whom)) {
            notOurs = true
            val found = OutsideCites.load(whom, postDa, cite.replyDa, resolver)
            outside = found
            resolved = (found.said as? io.nisfeb.talon.urbit.Said.Post)?.message
            return@LaunchedEffect
        }
        resolved = CiteCache.resolve(whom, da) {
            resolver.findLocal(whom, da)?.let { return@resolve it }
            if (whom.startsWith("chat/") || whom.startsWith("heap/") || whom.startsWith("diary/")) {
                if (cite.replyDa != null && cite.postDa != null) {
                    resolver.fetchReply(whom, cite.postDa, cite.replyDa)
                } else {
                    resolver.fetchPost(whom, da)
                }
            } else null
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .widthIn(max = 420.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .let { if (tappable) it.clickable { open(cite) } else it }
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        // The parser only knows the nest ("Post in #ve8843l"); name the
        // channel once the contact map can.
        val placeName = LocalPlaceName.current
        // A channel nest contains '/'; so does a "group:<flag>" open
        // target, so exclude it or a group reference reads "Post in
        // group:~host/name" instead of its own "Group …" label.
        val label = cite.openTarget?.takeIf { it.contains('/') && !it.startsWith("group:") }
            // A channel this ship does not know is named by its id ("#ve8843l"):
            // its host's names, where it gave them, come first.
            ?.let { outside?.preview?.placeName() ?: if (notOurs) "a group you're not in" else placeName(it) }
            ?.let { "Post in $it" }
            ?: cite.label
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        val r = resolved
        if (r != null) {
            val authorBlocked = isBlockedAuthor(r.author)
            var revealed by remember(r.id) { mutableStateOf(false) }
            if (authorBlocked && !revealed) {
                BlockedContentNotice(
                    kind = BlockedContentKind.Message,
                    onShow = { revealed = true },
                )
            } else {
                val body = remember(r.id, r.contentJson) {
                    StoryCache.textFor(r.id, r.contentJson)
                        .replace('\n', ' ')
                        .take(240)
                }
                Text(
                    LocalDisplayName.current(r.author),
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                )
                if (body.isNotBlank()) {
                    Text(body, style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
                }
                if (authorBlocked) HideBlockedButton(onHide = { revealed = false })
            }
        } else {
            Text(
                outsideNote(outside?.said),
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
            )
        }
    }
}

/**
 * Viewer-side rendering for the `[poll|…]` tag. Shows the question
 * and each option prefixed by its keycap-digit vote emoji. Voting is
 * handled by the normal reaction UI — users long-press the message
 * and react with the matching keycap emoji.
 */
@Composable
private fun PollWidgetBlock(
    question: String,
    options: List<String>,
    reactions: List<io.nisfeb.talon.data.ReactionEntity>,
    ourPatp: String?,
    onVote: ((emoji: String) -> Unit)?,
) {
    // Per-option tallies from the keycap-digit reactions. Any reaction
    // with a non-keycap emoji is ignored for vote counting but still
    // shows in the normal reaction bar.
    val tallies = remember(reactions, options.size) { pollTallies(reactions.map { it.emoji }, options.size) }
    val mineIndex = remember(reactions, ourPatp) {
        if (ourPatp == null) -1 else voteIndex(reactions.firstOrNull { it.author == ourPatp }?.emoji)
    }
    val totalVotes = tallies.sum()
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Text(
                "📊 $question",
                style = MaterialTheme.typography.titleSmall.copy(
                    fontWeight = FontWeight.SemiBold,
                ),
            )
            Text(
                if (totalVotes == 0) "${io.nisfeb.talon.ui.tapWord} an option to vote."
                else "$totalVotes vote${if (totalVotes == 1) "" else "s"} · ${io.nisfeb.talon.ui.tapWord.lowercase()} to change.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 2.dp, bottom = 4.dp),
            )
            for ((i, opt) in options.withIndex()) {
                val emoji = VOTE_EMOJIS.getOrNull(i) ?: "•"
                val count = tallies[i]
                val mine = i == mineIndex
                val press = if (onVote != null) {
                    Modifier.selectable(selected = mine, role = Role.RadioButton) { onVote(emoji) }
                } else {
                    Modifier.semantics { selected = mine }
                }
                Row(
                    modifier = Modifier.padding(vertical = 2.dp).fillMaxWidth().selectedLook(mine)
                        .then(press).padding(horizontal = 6.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        emoji,
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.widthIn(min = 28.dp),
                    )
                    Text(
                        opt,
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontWeight = if (mine) FontWeight.SemiBold
                            else FontWeight.Normal,
                        ),
                        color = if (mine) MaterialTheme.accentInk else Color.Unspecified,
                        modifier = Modifier.weight(1f),
                    )
                    if (count > 0) {
                        Text(
                            count.toString(),
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontWeight = FontWeight.SemiBold,
                            ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Viewer-side rendering for the `[loc|lat|lng]` tag. Shows the
 * coordinates and an "Open map" action that hands off to the native
 * map app via a `geo:` URI, falling back to the OSM URL in a browser
 * if no map app is installed.
 */
@Composable
private fun LocWidgetBlock(
    lat: Double,
    lng: Double,
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    "📍 Location",
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontWeight = FontWeight.SemiBold,
                    ),
                )
                Text(
                    "${lat.formatDecimals(5)}, ${lng.formatDecimals(5)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            val uriHandlerLoc = androidx.compose.ui.platform.LocalUriHandler.current
            val mapsLauncher = LocalMapsLauncher.current
            io.nisfeb.talon.ui.TextButton(onClick = {
                runCatching {
                    // Android: Intent(geo:) hands off to Google Maps /
                    // OsmAnd / etc. directly. Desktop / unset: browser
                    // → OSM web viewer.
                    if (mapsLauncher != null) mapsLauncher.launch(lat, lng)
                    else uriHandlerLoc.openUri(osmViewerUrl(lat, lng))
                }
            }) { Text("Open") }
        }
    }
}

/**
 * Viewer-side rendering for the `[cal|…]` tag. Shows the event title +
 * human-friendly start/end, and an "Add to calendar" button that hands
 * off to the OS calendar app via Intent.ACTION_INSERT.
 */
@Composable
private fun CalWidgetBlock(
    startEpochMs: Long,
    endEpochMs: Long,
    title: String,
    reactions: List<io.nisfeb.talon.data.ReactionEntity> = emptyList(),
    ourPatp: String? = null,
    /** A reply tapped, as its reaction: the host toggles or replaces it, as a poll's vote. Null where nobody can react. */
    onReply: ((emoji: String) -> Unit)? = null,
) {
    val summary = remember(startEpochMs, endEpochMs) { formatCalSummary(startEpochMs, endEpochMs) }
    val shipCalendar = io.nisfeb.talon.calendar.LocalCalendarRepo.current
    // How this card's add to the ship's calendar stands, kept by the repo.
    val cardAdd = shipCalendar?.let { cal ->
        val key = remember(title, startEpochMs, endEpochMs) { cal.cardKey(title, startEpochMs, endEpochMs) }
        cal.cardAdds.collectAsState().value[key]
    }
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    "📅 $title",
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontWeight = FontWeight.SemiBold,
                    ),
                )
                Text(
                    summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                // Why an add did not go, from the calendar: "Not added" alone left the owner guessing.
                (cardAdd as? io.nisfeb.talon.calendar.CalendarRepo.CardAdd.NotAdded)?.let {
                    Text(it.why, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }
            val uriHandlerCal = androidx.compose.ui.platform.LocalUriHandler.current
            val calendarLauncher = LocalCalendarLauncher.current
            val shipCalendars = shipCalendar?.calendars?.collectAsState()?.value.orEmpty()
            var menuOpen by remember { mutableStateOf(false) }
            // An add on its way or done disarms the button: armed, every
            // further tap wrote another copy of the event.
            val added = when (cardAdd) {
                null -> null
                io.nisfeb.talon.calendar.CalendarRepo.CardAdd.Adding -> "Adding…"
                is io.nisfeb.talon.calendar.CalendarRepo.CardAdd.Added -> "Added to ${cardAdd.calendar}"
                is io.nisfeb.talon.calendar.CalendarRepo.CardAdd.NotAdded -> "Not added"
            }
            val armed = cardAdd == null || cardAdd is io.nisfeb.talon.calendar.CalendarRepo.CardAdd.NotAdded
            fun toAnotherApp() = runCatching {
                // Android: Intent.ACTION_INSERT pops the system
                // create-event sheet pre-filled. Desktop / unset:
                // ICS tempfile + URI-handler handoff (browsers /
                // mail clients on most OSes attach the file).
                if (calendarLauncher != null) {
                    calendarLauncher.launch(startEpochMs, endEpochMs, title)
                } else {
                    val ics = buildIcs(startEpochMs, endEpochMs, title)
                    uriHandlerCal.openUri(createTempFileUri("talon-event-", ".ics", ics))
                }
            }
            androidx.compose.foundation.layout.Box {
                // The ship's own calendars first; another calendar app after.
                io.nisfeb.talon.ui.TextButton(
                    onClick = {
                        if (shipCalendar != null && shipCalendars.isNotEmpty()) menuOpen = true else toAnotherApp()
                    },
                    enabled = armed,
                ) { Text(added ?: "Add") }
                androidx.compose.material3.DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    shipCalendar?.writable().orEmpty().forEach { c ->
                        androidx.compose.material3.DropdownMenuItem(
                            text = { Text(c.name.ifBlank { c.id }) },
                            onClick = {
                                menuOpen = false
                                // The repo's, so it finishes and is remembered with this card scrolled away.
                                shipCalendar?.addFromCard(c.id, c.name.ifBlank { c.id }, title, startEpochMs, endEpochMs)
                            },
                        )
                    }
                    androidx.compose.material3.DropdownMenuItem(text = { Text("Another calendar app…") }, onClick = { menuOpen = false; toAnotherApp() })
                }
            }
        }
        if (onReply != null || reactions.any { eventReplyOf(it.emoji) != null }) EventReplies(reactions, ourPatp, onReply)
        }
    }
}

/**
 * Going, Maybe or Can't go on an event card: each a reaction on the
 * card's message, as a poll's votes are, so they sync with no new state
 * and show to someone on Tlon's client as the reactions they are.
 */
@Composable
private fun EventReplies(reactions: List<io.nisfeb.talon.data.ReactionEntity>, ourPatp: String?, onReply: ((emoji: String) -> Unit)?) {
    val counts = remember(reactions) { eventReplyCounts(reactions.map { it.emoji }) }
    val mine = remember(reactions, ourPatp) { ourPatp?.let { us -> eventReplyOf(reactions.firstOrNull { it.author == us }?.emoji) } }
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        for (reply in EventReply.entries) {
            val n = counts[reply] ?: 0
            FilterChip(
                selected = reply == mine,
                enabled = onReply != null,
                onClick = { onReply?.invoke(reply.emoji) },
                label = { Text(if (n > 0) "${reply.emoji} ${reply.label} · $n" else "${reply.emoji} ${reply.label}") },
            )
        }
    }
}

/**
 * Viewer-side rendering for the `[tz|…]` tag. Shows the canonical US
 * zones + UTC, and adds the viewer's own zone at the top if it's not
 * already covered. A clock-emoji row draws attention without looking
 * like a regular code block.
 */
@Composable
private fun TzWidgetBlock(
    instantEpochMs: Long,
    sourceLabel: String,
) {
    val zones = remember {
        // Ordered: viewer's own zone first (when not already in the
        // canon list), then canonical US + UTC.
        val canon = listOf(
            "Eastern" to "America/New_York",
            "Central" to "America/Chicago",
            "Pacific" to "America/Los_Angeles",
            "UTC" to "UTC",
        )
        val viewerId = kotlinx.datetime.TimeZone.currentSystemDefault().id
        if (canon.any { it.second == viewerId }) canon
        else {
            val label = io.nisfeb.talon.util.timeZoneShortLabel(viewerId, io.nisfeb.talon.util.nowMs())
                .ifEmpty { viewerId }
            listOf(label to viewerId) + canon
        }
    }
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Text(
                "🕒 sender sent from $sourceLabel",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            for ((label, zoneId) in zones) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                ) {
                    Text(
                        label,
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = FontWeight.SemiBold,
                        ),
                        modifier = Modifier.widthIn(min = 72.dp),
                    )
                    Text(
                        formatInZone(instantEpochMs, zoneId),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }
    }
}

private fun icsUtc(ms: Long): String {
    val dt = kotlin.time.Instant.fromEpochMilliseconds(ms)
        .toLocalDateTime(kotlinx.datetime.TimeZone.UTC)
    fun p(n: Int, w: Int) = n.toString().padStart(w, '0')
    return "${p(dt.year, 4)}${p(dt.month.number, 2)}${p(dt.day, 2)}T" +
        "${p(dt.hour, 2)}${p(dt.minute, 2)}${p(dt.second, 2)}Z"
}

private fun buildIcs(startEpochMs: Long, endEpochMs: Long, title: String): String {
    val dtStamp = icsUtc(io.nisfeb.talon.util.nowMs())
    val dtStart = icsUtc(startEpochMs)
    val dtEnd = icsUtc(endEpochMs)
    val uid = "talon-${startEpochMs}-${title.hashCode()}@talon"
    val safeTitle = title.replace("\\", "\\\\").replace(",", "\\,")
        .replace(";", "\\;").replace("\n", "\\n")
    return buildString {
        append("BEGIN:VCALENDAR\r\n")
        append("VERSION:2.0\r\n")
        append("PRODID:-//Talon//EN\r\n")
        append("BEGIN:VEVENT\r\n")
        append("UID:").append(uid).append("\r\n")
        append("DTSTAMP:").append(dtStamp).append("\r\n")
        append("DTSTART:").append(dtStart).append("\r\n")
        append("DTEND:").append(dtEnd).append("\r\n")
        append("SUMMARY:").append(safeTitle).append("\r\n")
        append("END:VEVENT\r\n")
        append("END:VCALENDAR\r\n")
    }
}
