package io.nisfeb.talon.ui.screens
import io.nisfeb.talon.util.takeWhole
import io.nisfeb.talon.ui.OutlinedTextField
import io.nisfeb.talon.ui.theme.AccentInkOn
import io.nisfeb.talon.ui.theme.InkedSurface
import io.nisfeb.talon.ui.theme.accentInk
import io.nisfeb.talon.ui.theme.selectedTint
import io.nisfeb.talon.ui.saysSelected
import io.nisfeb.talon.ui.selectedOutline
import io.nisfeb.talon.ai.asTap
import io.nisfeb.talon.ai.braveSearch
import io.nisfeb.talon.ai.puttingToOwner
import io.nisfeb.talon.ai.forFeature
import io.nisfeb.talon.ai.loopsCanRun
import io.nisfeb.talon.ai.profile
import io.nisfeb.talon.util.nowMs

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import coil3.compose.AsyncImage
import io.nisfeb.talon.ui.ClipboardPaste
import io.nisfeb.talon.ui.ctrlVPaste
import io.nisfeb.talon.ui.fileDropTarget
import io.nisfeb.talon.ui.imagePasteTarget
import io.nisfeb.talon.ui.readClipboardImageOrNull
import io.nisfeb.talon.ui.readCopiedImageFileOrNull
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.MoreVert
import io.nisfeb.talon.ui.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import io.nisfeb.talon.ui.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import io.nisfeb.talon.ui.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.ui.focus.focusRequester
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import io.nisfeb.talon.ai.AgentClient
import io.nisfeb.talon.ai.Briefing
import io.nisfeb.talon.ai.VoiceConversation
import kotlinx.datetime.toLocalDateTime
import io.nisfeb.talon.ai.AgentLoop
import io.nisfeb.talon.ai.AgentPrompt
import io.nisfeb.talon.ai.AgentMessage
import io.nisfeb.talon.ai.AiSettingsRepository
import io.nisfeb.talon.ai.BraveSearchClient
import io.nisfeb.talon.ai.ConversationGrouper
import io.nisfeb.talon.ai.LoopScheduler
import io.nisfeb.talon.ai.UrlFetcher
import io.nisfeb.talon.ai.McpClient
import io.nisfeb.talon.ai.McpSessions
import io.nisfeb.talon.ai.McpToolDef
import io.nisfeb.talon.ai.mcpAgentTools
import io.nisfeb.talon.ai.packEmbedding
import io.nisfeb.talon.ai.SearchEmbedderClient
import io.nisfeb.talon.ai.Tool
import io.nisfeb.talon.ai.ToolCall
import io.nisfeb.talon.ai.ToolCatalog
import io.nisfeb.talon.ai.allowAllCovers
import io.nisfeb.talon.ai.dedupToolNames
import io.nisfeb.talon.ai.unpackEmbedding
import io.nisfeb.talon.data.AppDatabase
import io.nisfeb.talon.data.AssistantConversationEntity
import io.nisfeb.talon.data.AssistantHistoryEntity
import io.nisfeb.talon.data.LoopEntity
import io.nisfeb.talon.data.newGid
import io.nisfeb.talon.ui.ChatPaneScaffold
import io.nisfeb.talon.ui.active
import io.nisfeb.talon.ui.ContactMap
import io.nisfeb.talon.ui.DEFAULT_LIST_FRACTION
import io.nisfeb.talon.ui.ExpandedThreshold
import io.nisfeb.talon.ui.MarkdownText
import io.nisfeb.talon.ui.MentionPicker
import io.nisfeb.talon.ui.detectMentionQuery
import io.nisfeb.talon.ui.isLoopsSupported
import io.nisfeb.talon.ui.shortRelativeTime
import io.nisfeb.talon.ui.suggestionsFor
import io.nisfeb.talon.urbit.SettingsSync
import io.nisfeb.talon.urbit.TlonChatRepo
import io.nisfeb.talon.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import io.nisfeb.talon.ui.icons.TalonIcons
import io.nisfeb.talon.ai.hasModelFor
import io.nisfeb.talon.ai.modelProblem

/**
 * Talon Assistant (docs/assistant.md). One opt-in agent: it answers
 * questions grounded in the user's real messages (via its search/read
 * tools) and takes actions on request. Reads run freely; every write
 * surfaces a confirmation card before it executes — that gate, not a
 * mode split, is the trust boundary. Visible only when the assistant
 * feature is on and a key is set, so it stays invisible during rollout.
 */

/** A line in the agent transcript. */
internal sealed interface Line {
    data class You(
        val text: String,
        val imageCount: Int = 0,
        val images: List<io.nisfeb.talon.ai.AgentImage> = emptyList(),
        val createdAt: Long = 0L,
    ) : Line
    data class Thinking(val text: String, val streaming: Boolean = false) : Line
    data class ToolRun(val step: ToolStep) : Line
    data class Note(val text: String) : Line
    data class Said(val text: String, val streaming: Boolean = false, val question: String = "", val createdAt: Long = 0L) : Line
    /** Structured card of what the answer read, persisted in SQLite (`cardJson`). */
    data class Card(val card: io.nisfeb.talon.ai.DictationCard) : Line

    /**
     * What orrery left waiting, with orrery's [reply], put to the owner
     * as the voice card puts it: Approve or Don't, and the run waits for
     * their word. Left unanswered, it waits under Actions.
     */
    class Proposals(val reply: String, val items: List<io.nisfeb.talon.ai.CardProposal>) : Line {
        private val word = CompletableDeferred<Boolean?>()

        /** Null while it asks; then what became of it, in place of the buttons. */
        var outcome by mutableStateOf<String?>(null)
            private set

        /** The owner's word: true, false, or null for none, which leaves it under Actions. */
        fun answer(ok: Boolean?) {
            if (word.complete(ok)) outcome = when (ok) {
                true -> "Approved."
                false -> "Dropped. Nothing was done."
                null -> "Waiting for you under Actions."
            }
        }

        /** Their word; a run stopped meanwhile leaves it unanswered. */
        suspend fun await(): Boolean? = try { word.await() } finally { answer(null) }
    }
}

/**
 * Split the flat transcript into chronological exchanges, each starting at a
 * [Line.You], preserving question→thinking→tools→answer→card order within each
 * exchange for the bottom-anchored `LazyColumn`. A leading run with no
 * [Line.You] (unusual) becomes its own group.
 */
internal fun toExchanges(lines: List<Line>): List<List<Line>> {
    val out = ArrayList<List<Line>>()
    var cur = ArrayList<Line>()
    for (line in lines) {
        if (line is Line.You && cur.isNotEmpty()) {
            out.add(cur); cur = ArrayList()
        }
        cur.add(line)
    }
    if (cur.isNotEmpty()) out.add(cur)
    return out
}

internal data class Pending(val call: ToolCall, val tool: Tool, val gate: CompletableDeferred<Boolean>)

/**
 * An assistant run, and everything the screen shows of it, held by the
 * host rather than by the screen. A run is minutes of model calls and
 * tool use, and it lived in the screen's own scope: leaving the Assistant
 * section tore that down and cancelled the run halfway, transcript and
 * all. The host keeps one of these per ship, over a scope that outlives
 * the section, and the screen reads and writes it.
 */
class AssistantSession(internal val scope: kotlinx.coroutines.CoroutineScope) {
    internal val transcript = mutableStateListOf<Line>()
    internal var question by mutableStateOf(TextFieldValue(""))
    /** Pictures attached to the next turn (gallery/file picker or Meta glasses). */
    internal val pendingImages = mutableStateListOf<io.nisfeb.talon.ai.AgentImage>()
    internal var busy by mutableStateOf(false)
    internal var error by mutableStateOf<io.nisfeb.talon.util.Problem?>(null)
    internal var pending by mutableStateOf<Pending?>(null)
    internal val pendingVoice = kotlinx.coroutines.flow.MutableStateFlow<io.nisfeb.talon.ui.VoicePendingAction?>(null)
    /** "Allow all" was pressed in this answer: its calendar adds and edits go ahead. */
    internal var allowAll by mutableStateOf(false)
    /** What this run's tools read, for the card under its answer; reset as a run starts. */
    internal val seen = io.nisfeb.talon.ai.CardSeen()
    internal var convId by mutableStateOf<Long?>(null)
    internal var convGid by mutableStateOf<String?>(null)
    internal var centroid by mutableStateOf<FloatArray?>(null)
    internal var turnCount by mutableStateOf(0)
    internal var explicit by mutableStateOf(false)
    internal var generation by mutableStateOf(0)
    /** Per-conversation Armillary model override; blank uses the default Assistant model. */
    internal var selectedModelId by mutableStateOf("")
    /** Token/cost accounting accumulated across the active/latest turn. */
    internal var lastUsage by mutableStateOf<io.nisfeb.talon.ai.TurnUsage?>(null)
    /** The most recent conversation is resumed once, not on every return. */
    internal var resumed = false
    /** Whether the Assistant is on screen now. */
    internal var shown = false
    /** The run going now. Kept here, so Stop reaches it after the screen is left and opened again. */
    internal var run: kotlinx.coroutines.Job? = null
    /** The run Stop ended, so its cancellation is told from the host's going. */
    internal var stopped: kotlinx.coroutines.Job? = null

    /**
     * End the run now. The box is free at once; the run, cancelled, says
     * "Stopped." and keeps what it must ([AssistantScreen]'s submit).
     */
    internal fun stop() {
        val r = run ?: return
        stopped = r
        run = null
        busy = false
        pending = null
        pendingVoice.value = null
        allowAll = false
        r.cancel()
    }

    private val _news = kotlinx.coroutines.flow.MutableStateFlow(false)
    /**
     * A run finished, or is waiting on a confirmation, while the Assistant
     * was not on screen: the dot on its icon. Cleared once it is shown.
     */
    val news: kotlinx.coroutines.flow.StateFlow<Boolean> = _news

    internal fun tell() { if (!shown) _news.value = true }

    /** What orrery left waiting, in the transcript, and the owner's word on it. */
    internal suspend fun propose(reply: String, items: List<io.nisfeb.talon.ai.CardProposal>): Boolean? {
        val line = Line.Proposals(reply, items)
        transcript.add(line)
        // It cannot go on without the owner: say so.
        tell()
        return line.await()
    }

    /** The transcript cleared: what still asks is left under Actions, and its run goes on. */
    internal fun clear() {
        // Cleared before they are answered: an answer wakes its run, which
        // writes on, and into a transcript still being walked that threw.
        val waiting = transcript.filterIsInstance<Line.Proposals>()
        transcript.clear()
        waiting.forEach { it.answer(null) }
    }
    internal fun seen() { shown = true; _news.value = false }

    /** Host-scoped hands-free voice controller attached to this ship session; outlives [AssistantScreen]. */
    var voice: io.nisfeb.talon.ui.HostVoiceController? = null
        private set

    fun attachVoice(controller: io.nisfeb.talon.ui.HostVoiceController?) {
        if (voice === controller) return
        voice?.dispose()
        voice = controller
    }

    fun disposeVoice() {
        voice?.dispose()
        voice = null
    }
}

/** How many turns to retain across all conversations. Defined with the DAO
 *  so the sync path (which re-applies the cap after pulling the ship's
 *  append-only superset) can't drift from this screen's value. */
private const val HISTORY_KEEP = io.nisfeb.talon.data.ASSISTANT_HISTORY_KEEP

/** How many topic conversations to retain. */
private const val CONV_KEEP = io.nisfeb.talon.data.ASSISTANT_CONV_KEEP

/** Max chars of the first question used as a conversation's title. */
private const val CONV_TITLE_CHARS = 60

/** What the opener is asked as, in the transcript and the history. */
internal const val BRIEF_ME = "Brief me"

/** A run that failed after a write: asked again, it would do the write twice. */
internal const val FAILED_AFTER_WRITE =
    "It did not finish. It may have done part of it, so check before asking again."

/** A run stopped after a write: asked again, it would do the write twice. */
internal const val STOPPED_AFTER_WRITE =
    "Stopped. It may have done part of it before it stopped, so check before asking again."

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AssistantScreen(
    db: AppDatabase,
    aiSettings: AiSettingsRepository,
    embedder: SearchEmbedderClient?,
    // Null hides the back arrow — used when the assistant renders inside the
    // desktop shell (the rail is the way out). Non-null on narrow layouts.
    onBack: (() -> Unit)? = null,
    onOpenMessage: (whom: String, postId: String, parentId: String?) -> Unit,
    repo: TlonChatRepo? = null,
    // Backs the Jobs sidebar tab. Android passes its AlarmManager-backed
    // Loops facade; desktop passes Noop + runs loops via the LoopRunner
    // ticker, so "Run now" routes straight there.
    scheduler: LoopScheduler = LoopScheduler.Noop,
    onRunLoop: (Long) -> Unit = {},
    // Force the two-pane (sidebar + transcript) layout regardless of measured
    // width — set when hosted in the desktop shell beside the rail, so the
    // rail's 64dp can't push the content below the threshold and fall back to
    // the stacked/hamburger layout.
    forceExpanded: Boolean = false,
    // What the assistant can act on beyond chat; each null where the
    // host has none, and the agent simply gets fewer tools.
    mail: io.nisfeb.talon.mail.MailRepo? = null,
    calendar: io.nisfeb.talon.calendar.CalendarRepo? = null,
    calls: io.nisfeb.talon.call.CallController? = null,
    /** The owner's own model on their ship, where orrery is installed
     *  and this install has a key. Its rules stay behind a tool rather
     *  than in the prompt: a question about Urbit should not pay for
     *  them. */
    orrery: io.nisfeb.talon.orrery.OrreryRepo? = null,
    /** Start listening as the screen opens (the home widget's tap);
     *  where nothing can listen, the field takes the cursor instead. */
    listenOnOpen: Boolean = false,
    /** Opens Settings, AI on the top-up sheet, for a failure that was
     *  the empty Armillary balance. Null where the shell has no way there. */
    onTopUp: (() -> Unit)? = null,
    /** Opens Settings on the AI tab so the user can configure or enable
     *  the assistant when it isn't ready yet. */
    onOpenSettings: (() -> Unit)? = null,
    /** The run and what it shows, kept by the host so it goes on when the screen goes. */
    session: AssistantSession,
    /** The app's clock setting, for the times on a card. */
    twentyFourHour: Boolean = false,
    /** A card's person tapped: their chat. */
    onOpenChat: (ship: String) -> Unit = {},
    /** A card's event or task tapped: the calendar. */
    onOpenCalendar: () -> Unit = {},
    /** A client with no ship cookie, for the decision model where it is on; null and it is not asked. */
    http: io.ktor.client.HttpClient? = null,
    modifier: Modifier = Modifier,
) {
    DisposableEffect(session) {
        session.seen()
        onDispose { session.shown = false }
    }
    val aiState by aiSettings.state.collectAsState()
    val assistantReady = aiState.assistantOn() &&
        (aiState.hasModelFor(io.nisfeb.talon.ai.AiFeature.Assistant) ||
            (aiState.savedProfile == null && aiState.apiKey.isNotBlank()))
    if (!assistantReady) {
        AssistantSetupPrompt(
            assistantOff = !aiState.assistantOn(),
            modelProblem = aiState.modelProblem(io.nisfeb.talon.ai.AiFeature.Assistant),
            onBack = onBack,
            onOpenSettings = onOpenSettings,
            modifier = modifier,
        )
        return
    }
    val contactMap by io.nisfeb.talon.ui.rememberContactMap(db)
    val scope = rememberCoroutineScope()

    val agentClient = remember(aiSettings) { AgentClient(io.nisfeb.talon.ai.AiFeature.Assistant) { aiSettings.state.value.forFeature(io.nisfeb.talon.ai.AiFeature.Assistant) } }

    // Multi-server MCP discovery (built-in ship /mcp + external Streamable HTTP
    // + Desktop local stdio), cached in McpHub with explicit Refresh and
    // per-tool toggles via the in-Assistant Tools Inspector.
    val uiSettings = io.nisfeb.talon.ui.LocalUiSettings.current
    val configuredMcp by (uiSettings?.mcpServers ?: remember { kotlinx.coroutines.flow.MutableStateFlow<List<io.nisfeb.talon.ai.McpServerConfig>>(emptyList()) }).collectAsState()
    val autoSaveMemory by (uiSettings?.assistantAutoSaveMemory ?: remember { kotlinx.coroutines.flow.MutableStateFlow(true) }).collectAsState()
    var mcpServers by remember { mutableStateOf<List<io.nisfeb.talon.ai.ConnectedMcpServer>>(emptyList()) }
    var mcpTools by remember { mutableStateOf<List<Tool>>(emptyList()) }
    val mcpServerByTool = remember(mcpServers) { io.nisfeb.talon.ai.McpHub.toolServerMap(mcpServers) }
    val mcpToolImages = remember { mutableMapOf<String, List<io.nisfeb.talon.ai.AgentImage>>() }
    var mcpStatus by remember { mutableStateOf<String?>(null) }
    var mcpRefreshing by remember { mutableStateOf(false) }
    var mcpRefreshTick by remember { mutableStateOf(0) }
    var showMcpInspector by remember { mutableStateOf(false) }
    // The key goes with no cookie, or lattice would take it for the owner;
    // also reused for external HTTP MCP servers.
    val ownedBareHttp = remember(http) { if (http == null) io.nisfeb.talon.util.createAppHttpClient() else null }
    DisposableEffect(ownedBareHttp) {
        onDispose { ownedBareHttp?.close() }
    }
    val bareHttp = http ?: ownedBareHttp!!
    LaunchedEffect(repo, configuredMcp, mcpRefreshTick) {
        val shipHttp = repo?.shipHttp
        val shipBase = repo?.shipBaseUrl
        val forceRefresh = mcpRefreshTick > 0
        val effective = io.nisfeb.talon.ai.McpServerConfig.withShipDefault(configuredMcp)
        val hasAnyTarget = effective.any { cfg ->
            cfg.enabled && cfg.supportedHere && io.nisfeb.talon.ai.McpSurface.Assistant in cfg.surfaces &&
                (cfg.transport != io.nisfeb.talon.ai.McpTransportKind.ShipEyre || (shipHttp != null && !shipBase.isNullOrBlank()))
        }
        if (!hasAnyTarget) {
            mcpServers = emptyList()
            mcpTools = emptyList()
            mcpStatus = null
            return@LaunchedEffect
        }
        mcpRefreshing = true
        if (mcpStatus == null) mcpStatus = "Connecting to MCP tools…"
        val connected = io.nisfeb.talon.ai.McpHub.connectAll(
            configs = configuredMcp,
            surface = io.nisfeb.talon.ai.McpSurface.Assistant,
            shipHttp = shipHttp,
            shipBaseUrl = shipBase,
            bareHttp = bareHttp,
            forceRefresh = forceRefresh,
        )
        mcpServers = connected
        val allTools = io.nisfeb.talon.ai.McpHub.allTools(connected) { toolName, imgs ->
            if (imgs.isNotEmpty()) mcpToolImages[toolName] = imgs
        }
        mcpTools = allTools
        mcpRefreshing = false
        val okServers = connected.count { it.ok }
        val failed = connected.firstOrNull { it.error != null }
        val resourceCount = connected.sumOf { it.resources.size }
        val promptCount = connected.sumOf { it.prompts.size }
        mcpStatus = when {
            okServers == 0 && failed != null -> failed.error
            connected.size == 1 && connected.single().config.id == io.nisfeb.talon.ai.McpServerConfig.SHIP_SERVER_ID -> {
                val defs = connected.single().tools.size
                val hidden = (defs - connected.single().agentTools().size).coerceAtLeast(0)
                buildString {
                    append("Node tools: ${allTools.size} available")
                    if (hidden > 0) append(" · $hidden hidden")
                    if (resourceCount > 0) append(" · $resourceCount resources")
                    if (promptCount > 0) append(" · $promptCount prompts")
                }
            }
            else -> buildString {
                append("MCP: $okServers/${connected.size} servers · ${allTools.size} tools")
                if (resourceCount > 0) append(" · $resourceCount resources")
                if (promptCount > 0) append(" · $promptCount prompts")
            }
        }
    }

    // The owner's memory in Lattice, as Claude Code's plugin has it: this
    // install's own key, minted on first use, its tools, the index in the
    // prompt and a recall of each question. None where the ship has no
    // Lattice, and the prompt says nothing of one.
    var memory by remember { mutableStateOf(io.nisfeb.talon.ai.LatticeMind.NONE) }
    // Again once the ship is connected: before, the repo has no client to mint with.
    val booting = repo?.bootstrapping?.collectAsState()?.value
    LaunchedEffect(repo, db, booting) {
        val owner = repo?.shipHttp
        val shipBase = repo?.shipBaseUrl
        val ship = repo?.ownShip
        if (owner == null || shipBase == null || ship.isNullOrBlank()) {
            memory = io.nisfeb.talon.ai.LatticeMind.NONE
            return@LaunchedEffect
        }
        val keys = io.nisfeb.talon.ai.LatticeKeys(db.latticeKeys(), ship, io.nisfeb.talon.ai.LatticeApi(owner, bareHttp, shipBase), io.nisfeb.talon.ui.platformLabel)
        memory = keys.mind()
    }

    // Web access is part of the assistant (no separate toggle) — being here
    // means it's on, so fetch_url is always wired and web_search whenever a
    // Brave key is set. Gating tool *presence* means the model never sees a
    // tool it can't use; braveKeyPresent is a remember key so adding the key
    // rebuilds the loop with web_search.
    val braveSearch = remember(aiSettings) { BraveSearchClient { aiSettings.state.value } }
    val urlFetcher = remember(aiSettings) { UrlFetcher { aiSettings.state.value } }
    val braveKeyPresent = aiState.braveSearch() != null
    // Maps and the dialer for open_directions and call_place.
    val uriHandler = androidx.compose.ui.platform.LocalUriHandler.current
    // Where a card's row goes: a person to their chat and the calendar's
    // rows to the calendar, by the host; a message or mail through the
    // app's handler, which knows talon:// addresses.
    val openCard: (String) -> Unit = { uri ->
        val ship = io.nisfeb.talon.ui.dmShip(uri)
        when {
            ship != null -> onOpenChat(ship)
            uri == io.nisfeb.talon.ui.CALENDAR_LINK -> onOpenCalendar()
            else -> runCatching { uriHandler.openUri(uri) }
        }
    }

    // Shared Urbit knowledge + assistant specifics, each falling back to
    // its built-in default when the user hasn't customized it (set in
    // Settings). Keyed into the remember so editing a prompt part rebuilds
    // the loop with the new system message.
    // Built once per prompt change, not per recomposition — it's a multi-KB
    // concat used as a remember key, so rebuilding it every frame also meant
    // a full-length string compare every frame.
    val systemPrompt = remember(aiState.urbitKnowledgePrompt, aiState.assistantPrompt, memory) {
        // Told of a memory only where it has one: the tools and the prompt
        // arrive together or not at all.
        AgentPrompt.forAssistant(aiState) + memory.prompt.let { if (it.isBlank()) "" else "\n\n$it" }
    }
    val calendarZone by (calendar?.zone ?: remember { kotlinx.coroutines.flow.MutableStateFlow<String?>(null) }).collectAsState()
    val embedderProgress by (embedder?.progress ?: remember { kotlinx.coroutines.flow.MutableStateFlow(io.nisfeb.talon.ai.IndexProgress()) }).collectAsState()
    val armillaryModels = remember(aiState) {
        aiState.profile().providers
            .firstOrNull { it.kind == io.nisfeb.talon.ai.ProviderKind.Armillary }
            ?.models
            ?.filterNot { it.speech }
            .orEmpty()
    }
    val defaultModelLabel = remember(aiState) {
        aiState.forFeature(io.nisfeb.talon.ai.AiFeature.Assistant).model.orEmpty()
    }
    val activeModelOverride = effectiveModelOverride(session.selectedModelId, armillaryModels)
    // The time is appended per call rather than baked in, so a
    // conversation that runs past midnight still says today.
    val completer = AgentLoop.Completer { sys, msgs, tools ->
        agentClient.completeWithTools(
            sys + "\n\n" + io.nisfeb.talon.ai.nowHere(zoneFor(calendarZone)),
            msgs,
            tools,
            modelOverride = effectiveModelOverride(session.selectedModelId, armillaryModels),
        )
    }
    val streamingCompleter = AgentLoop.StreamingCompleter { sys, msgs, tools, onText, onThinking ->
        agentClient.streamWithTools(
            sys + "\n\n" + io.nisfeb.talon.ai.nowHere(zoneFor(calendarZone)),
            msgs,
            tools,
            modelOverride = effectiveModelOverride(session.selectedModelId, armillaryModels),
            onTextDelta = onText,
            onThinkingDelta = onThinking,
        )
    }
    fun today() = kotlin.time.Instant.fromEpochMilliseconds(nowMs()).toLocalDateTime(zoneFor(calendarZone)).date
    // The day as Archie opens with it, its events and unread mail on this run's card.
    suspend fun day(): Briefing.Day = Briefing.day(
        db, repo?.ownShip.orEmpty(), mail, calendar,
        http?.let { io.nisfeb.talon.ai.CalendarQuestion.decider(it, aiSettings.state.value, Briefing.QUESTIONS_WAIT_MS) },
        { zoneFor(calendarZone) }, twentyFourHour, { contactMap.displayName(it) }, session.seen,
    )
    // Today's brief for the opener: none where orrery is off or did not answer.
    suspend fun openerBrief() = orrery?.briefLast()?.getOrNull()?.let { Briefing.todays(it, today()) }
    // A plain question about what is on, answered from the calendar with no
    // model, where the decision model is on and says it is one. It costs
    // every question a decision first, three seconds at most.
    suspend fun calendarAnswer(text: String, earlier: List<io.nisfeb.talon.ai.DictationFlow.Earlier>): String? {
        val cal = calendar ?: return null
        val decider = http?.let { io.nisfeb.talon.ai.CalendarQuestion.decider(it, aiSettings.state.value) } ?: return null
        return io.nisfeb.talon.ai.CalendarQuestion.fromCalendar(cal, decider, text, earlier, twentyFourHour, session.seen) { Log.i("AssistantScreen", it) }
    }
    val agentLoop = remember(aiSettings, embedder, repo, contactMap, mcpTools, memory, autoSaveMemory, braveKeyPresent, systemPrompt, mail, calendar, calls, orrery, calendarZone, session, twentyFourHour, http, armillaryModels) {
        // Needs a ship session for its tools; the embedder is optional
        // (search_history degrades to keyword-only, grouping to flat).
        if (repo != null) {
            val actions = io.nisfeb.talon.ai.AssistantActions(
                db = db, contacts = { contactMap }, mail = mail, calendar = calendar, calls = calls,
                zone = { zoneFor(calendarZone) },
                send = { whom, text -> repo.send(whom, text) },
                onEvents = session.seen::events, onTasks = session.seen::tasks, onPeople = session.seen::people, onMail = session.seen::mail,
            )
            AgentLoop(
                completer = completer,
                streamingCompleter = streamingCompleter,
                // Built-ins first, then the assistant's actions, then the
                // ship's MCP tools — de-duplicated across the concatenation:
                // an MCP tool whose sanitized name equals a built-in would
                // otherwise advertise two specs under one name (providers
                // 400 the whole request) and shadow the built-in in the
                // loop's name→tool map. The first occurrence keeps the name.
                tools = (ToolCatalog.default(
                    repo, db, embedder,
                    braveSearch = if (braveKeyPresent) braveSearch else null,
                    places = if (braveKeyPresent) braveSearch else null,
                    urlFetcher = urlFetcher,
                    // Throws where nothing takes the link: a desktop with no maps handler.
                    open = { uri -> runCatching { uriHandler.openUri(uri) }.isSuccess },
                    dials = io.nisfeb.talon.ui.isPhoneDialSupported,
                    onMessages = session.seen::messages,
                    conversationLabel = contactMap::conversationLabel,
                ) { contactMap.displayName(it) } + io.nisfeb.talon.ai.actionTools(actions) +
                    // The day as Archie opens it, and orrery's brief where it is on.
                    Briefing.dayTool {
                        val d = day()
                        Briefing.countsLine(d.mail, d.chats, d.questions, d.mailLate) + "\n" +
                            Briefing.openerDigest(io.nisfeb.talon.ai.nowHere(zoneFor(calendarZone)), d.firstEvent, openerBrief())
                    } +
                    orrery?.let { o ->
                        val todays = suspend { o.briefLast().getOrThrow()?.let { Briefing.todays(it, today()) } }
                        listOf(
                            VoiceConversation.briefTool(todays, week = { o.reviewLast().getOrThrow() }),
                            VoiceConversation.briefActionTool(todays, VoiceConversation.briefAct(o)),
                        )
                    }.orEmpty() +
                    orrery?.let { o ->
                        // What orrery leaves waiting is put to the owner here,
                        // as the voice card puts it, and answered the same way.
                        io.nisfeb.talon.ai.orreryTools(o.asTap().puttingToOwner(
                            decide = { reply, waiting ->
                                session.propose(reply, waiting.map { io.nisfeb.talon.ai.DictationCards.proposal(it, zoneFor(calendarZone), nowMs(), twentyFourHour) })
                            },
                            answer = { id, ok -> o.setAction(id, if (ok) "approved" else "dismissed").getOrThrow() },
                        ))
                    }.orEmpty() + memory.tools.map { t ->
                        if (!autoSaveMemory && t.spec.name in io.nisfeb.talon.ai.LatticeMemory.WRITES) {
                            t.with(write = true)
                        } else t
                    } + mcpTools).dedupToolNames(),
                systemPrompt = systemPrompt,
            )
        } else null
    }

    var questionField by session::question
    var busy by session::busy
    var error by session::error

    // The agent transcript + the in-flight write awaiting confirmation.
    val transcript = session.transcript
    var pending by session::pending

    // @p autocomplete: candidate ships are the contact book. Mirrors the
    // chat composer (ChatComposer.kt) so referring to a ship feels the
    // same here as when typing a message.
    val allShips = remember(contactMap) { contactMap.contacts.map { it.ship } }

    // Conversation grouping (docs/assistant.md): turns are clustered into
    // topic conversations on-device. The active conversation resumes from
    // the most recent one on open so a topic can continue over time.
    val historyDao = remember(db) { db.assistantHistory() }
    val convDao = remember(db) { db.assistantConversations() }
    // remember the Flow: a Room DAO call returns a NEW Flow each invocation,
    // and collectAsState keys on the instance — so an inline call re-queries
    // and re-registers the invalidation observer on every recomposition.
    val conversations by remember(convDao) { convDao.recent(CONV_KEEP) }
        .collectAsState(initial = emptyList())
    var currentConvId by session::convId
    var currentConvGid by session::convGid
    var currentCentroid by session::centroid
    var currentTurnCount by session::turnCount
    // The user picked / resumed this conversation, so a follow-up continues it
    // regardless of what the similarity heuristic thinks (and the heuristic
    // can't judge at all without an embedder). Cleared by "New conversation".
    var explicitConv by session::explicit
    // Bumped whenever the active conversation is re-pointed. A run that
    // finishes after a switch must not write its turn into the newly
    // selected conversation, nor clobber that conversation's live state.
    var convGeneration by session::generation

    // Sidebar (master pane) state: which tab is showing, and — on narrow
    // screens where the panes stack — whether the sidebar or the transcript
    // is the visible pane. `listFraction` is the split ratio when wide.
    var sidebarTab by remember { mutableStateOf(SidebarTab.Conversations) }
    var mobileShowSidebar by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    var moreOpen by remember { mutableStateOf(false) }
    // Non-null while a job (from the Jobs tab) is open in the RIGHT pane —
    // its detail / editor / run history render there instead of the
    // transcript. id 0 = a new job (opens straight in the editor).
    var openJob by remember { mutableStateOf<LoopEntity?>(null) }
    var listFraction by remember { mutableStateOf(DEFAULT_LIST_FRACTION) }

    LaunchedEffect(Unit) {
        // Once per session: coming back to a run still going, or to a
        // conversation picked before leaving, must not re-point it.
        if (session.resumed) return@LaunchedEffect
        session.resumed = true
        convDao.mostRecent()?.let { c ->
            currentConvId = c.id
            currentConvGid = c.gid.ifBlank { null }
            currentCentroid = if (c.dim > 0) unpackEmbedding(c.centroid, c.dim) else null
            currentTurnCount = c.turnCount
            session.selectedModelId = c.modelId
            // Resuming is an explicit continuation of that topic.
            explicitConv = true
            if (transcript.isEmpty()) {
                historyDao.forConversation(c.id).forEach { t ->
                    transcript.add(Line.You(t.question, createdAt = t.createdAt))
                    parsePersistedToolLog(t.log).forEach { step -> transcript.add(Line.ToolRun(step)) }
                    transcript.add(Line.Said(t.answer, question = t.question, createdAt = t.createdAt))
                    io.nisfeb.talon.ai.DictationCard.fromJson(t.cardJson)?.let { card ->
                        transcript.add(Line.Card(card))
                    }
                }
            }
        }
    }

    /**
     * Ask what is typed, or [asked]. [quick] answers with no agent loop
     * where it can, from the exchanges before ([DictationFlow.Earlier]);
     * null, and the model takes it. Without one, a plain question about
     * what is on is answered from the calendar where it can be.
     */
    fun submit(
        asked: String? = null,
        images: List<io.nisfeb.talon.ai.AgentImage> = emptyList(),
        onFinished: ((io.nisfeb.talon.ui.VoiceTurnOutcome) -> Unit)? = null,
        onStepReset: (() -> Unit)? = null,
        onTextDelta: ((String) -> Unit)? = null,
        quick: (suspend (List<io.nisfeb.talon.ai.DictationFlow.Earlier>) -> String?)? = null,
    ) {
        val loop = agentLoop ?: run {
            onFinished?.invoke(io.nisfeb.talon.ui.VoiceTurnOutcome.Error("Assistant needs an active node session."))
            return
        }
        val attached = if (asked == null) {
            (session.pendingImages.toList() + images).also { session.pendingImages.clear() }
        } else images
        val rawQ = (asked ?: questionField.text).trim()
        val q = rawQ.ifEmpty { if (attached.isNotEmpty()) io.nisfeb.talon.ui.LOOK_DEFAULT else "" }
        if (q.isEmpty()) {
            onFinished?.invoke(io.nisfeb.talon.ui.VoiceTurnOutcome.Error("Nothing to ask."))
            return
        }
        if (busy) {
            onFinished?.invoke(io.nisfeb.talon.ui.VoiceTurnOutcome.Error("Assistant is busy with another request."))
            return
        }
        if (asked == null) questionField = TextFieldValue("")
        busy = true; error = null; session.allowAll = false
        session.lastUsage = null
        session.seen.reset()
        val turnCreatedAt = nowMs()
        mcpToolImages.clear()
        transcript.add(Line.You(q, attached.size, attached, createdAt = turnCreatedAt))
        var finalAnswer = ""
        val turnLog = StringBuilder()
        var streamingThinkingIdx: Int? = null
        var streamingSaidIdx: Int? = null
        val activeToolIdx = mutableMapOf<String, Int>()
        val gen = convGeneration
        val snapConvId = currentConvId
        var snapConvGid = currentConvGid
        var snapCentroid = currentCentroid
        val snapTurnCount = currentTurnCount
        val snapExplicit = explicitConv
        val snapModelId = effectiveModelOverride(session.selectedModelId, armillaryModels).orEmpty()
        var wrote = false
        val job = session.scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            val self = coroutineContext[kotlinx.coroutines.Job]
            var qVec: FloatArray? = null
            var continuing = false

            // The turn into history, and the conversation it belongs to.
            suspend fun keep(answer: String, cardJson: String = "") {
                val now = turnCreatedAt
                val vec = qVec ?: FloatArray(0)
                val convEntity: AssistantConversationEntity = if (continuing) {
                    val gid = snapConvGid ?: newGid().also { snapConvGid = it }
                    val merged = snapCentroid
                        ?.let { ConversationGrouper.updateCentroid(it, snapTurnCount, vec) }
                        ?: vec
                    val base = snapConvId?.let { convDao.get(it) }
                    if (base != null) {
                        val updated = base.copy(
                            gid = gid,
                            updatedAt = now,
                            turnCount = snapTurnCount + 1,
                            centroid = packEmbedding(merged),
                            dim = merged.size,
                            modelId = snapModelId,
                        )
                        convDao.update(updated)
                        updated
                    } else {
                        val row = AssistantConversationEntity(
                            gid = gid, title = q.takeWhole(CONV_TITLE_CHARS).trim(),
                            createdAt = now, updatedAt = now,
                            centroid = packEmbedding(merged), dim = merged.size,
                            turnCount = snapTurnCount + 1,
                            modelId = snapModelId,
                        )
                        row.copy(id = convDao.insert(row))
                    }
                } else {
                    val row = AssistantConversationEntity(
                        gid = newGid(),
                        title = q.takeWhole(CONV_TITLE_CHARS).trim(),
                        createdAt = now,
                        updatedAt = now,
                        centroid = packEmbedding(vec),
                        dim = vec.size,
                        turnCount = 1,
                        modelId = snapModelId,
                    )
                    row.copy(id = convDao.insert(row))
                }
                convDao.trim(CONV_KEEP)

                if (convGeneration == gen) {
                    currentConvId = convEntity.id
                    currentConvGid = convEntity.gid
                    currentCentroid = if (convEntity.dim > 0) {
                        unpackEmbedding(convEntity.centroid, convEntity.dim)
                    } else {
                        null
                    }
                    currentTurnCount = convEntity.turnCount
                    explicitConv = true
                }

                val turnEntity = AssistantHistoryEntity(
                    gid = newGid(),
                    mode = "Assistant",
                    question = q,
                    answer = answer,
                    createdAt = now,
                    conversationId = convEntity.id,
                    convGid = convEntity.gid,
                    log = turnLog.toString(),
                    cardJson = cardJson,
                )
                historyDao.insert(turnEntity)
                historyDao.trim(HISTORY_KEEP)

                runCatching { repo?.settingsSync?.pushAssistantTurn(convEntity, turnEntity) }
            }

            fun putBack() {
                if (asked == null && questionField.text.isBlank()) {
                    questionField = TextFieldValue(q, TextRange(q.length))
                }
            }

            fun finishStreamingLines() {
                streamingThinkingIdx?.let { idx ->
                    val cur = transcript.getOrNull(idx) as? Line.Thinking
                    if (cur != null && cur.streaming) transcript[idx] = cur.copy(streaming = false)
                }
                streamingThinkingIdx = null
            }

            runCatching {
                qVec = embedder?.embed(q)
                if (qVec != null && snapConvId != null && snapCentroid == null && embedder != null) {
                    val turns = historyDao.forConversation(snapConvId)
                    val rebuilt = ConversationGrouper.centroidOf(turns.mapNotNull { embedder.embed(it.question) })
                    if (rebuilt != null) {
                        snapCentroid = rebuilt
                        if (convGeneration == gen) currentCentroid = rebuilt
                        convDao.get(snapConvId)?.let {
                            convDao.update(it.copy(centroid = packEmbedding(rebuilt), dim = rebuilt.size))
                        }
                    }
                }
                val canJudge = qVec != null && snapCentroid != null
                continuing = snapConvId != null &&
                    (snapExplicit || !canJudge || ConversationGrouper.continues(qVec, snapCentroid))
                val prior = if (continuing) {
                    historyDao.forConversation(snapConvId!!).takeLast(ConversationGrouper.CONTEXT_TURNS)
                } else {
                    emptyList()
                }
                val priorTurns = prior.flatMap {
                    listOf(
                        AgentMessage.User(it.question),
                        AgentMessage.Assistant(it.answer, emptyList()),
                    )
                }

                val earlier = prior.map { io.nisfeb.talon.ai.DictationFlow.Earlier(it.question, it.answer) }
                val said = if (attached.isNotEmpty()) null
                else if (quick != null) quick(earlier) else calendarAnswer(q, earlier)
                if (said != null) {
                    finalAnswer = said
                    transcript.add(Line.Said(said, question = q, createdAt = turnCreatedAt))
                    turnLog.append("answered with no agent loop, ${said.length} chars\n")
                } else loop.run(
                    question = memory.ask(q),
                    priorTurns = priorTurns,
                    images = attached,
                    confirm = { call, tool ->
                        if (session.allowAll && tool.allowAllCovers()) {
                            transcript.add(Line.Note("✓ ${describe(call, contactMap, calendar)} (allowed with Allow all)"))
                            wrote = true
                            true
                        } else {
                            val gate = CompletableDeferred<Boolean>()
                            val desc = describe(call, contactMap, calendar)
                            pending = Pending(call, tool, gate)
                            session.pendingVoice.value = io.nisfeb.talon.ui.VoicePendingAction(call.id, desc)
                            session.tell()
                            val ok = gate.await()
                            pending = null
                            session.pendingVoice.value = null
                            if (ok) wrote = true
                            ok
                        }
                    },
                    onEvent = { ev ->
                        when (ev) {
                            is AgentLoop.Event.ThinkingDelta -> {
                                val idx = streamingThinkingIdx
                                val existing = idx?.let { transcript.getOrNull(it) as? Line.Thinking }
                                if (idx != null && existing != null) {
                                    transcript[idx] = existing.copy(text = existing.text + ev.delta, streaming = true)
                                } else {
                                    transcript.add(Line.Thinking(ev.delta, streaming = true))
                                    streamingThinkingIdx = transcript.lastIndex
                                }
                            }
                            is AgentLoop.Event.TextDelta -> {
                                finishStreamingLines()
                                onTextDelta?.invoke(ev.delta)
                                val idx = streamingSaidIdx
                                val existing = idx?.let { transcript.getOrNull(it) as? Line.Said }
                                if (idx != null && existing != null) {
                                    transcript[idx] = existing.copy(text = existing.text + ev.delta, streaming = true)
                                } else {
                                    transcript.add(Line.Said(ev.delta, streaming = true, question = q, createdAt = turnCreatedAt))
                                    streamingSaidIdx = transcript.lastIndex
                                }
                            }
                            is AgentLoop.Event.Thinking -> {
                                finishStreamingLines()
                                // Only add if not already streamed as a Thinking block.
                                val last = transcript.lastOrNull() as? Line.Thinking
                                if (last == null || last.text.trim() != ev.text.trim()) {
                                    transcript.add(Line.Thinking(ev.text, streaming = false))
                                }
                                turnLog.append(ev.toLogLine()).append('\n')
                            }
                            is AgentLoop.Event.ToolStarted -> {
                                finishStreamingLines()
                                onStepReset?.invoke()
                                // If streaming prose preceded tool calls, convert it to a finalized step note.
                                streamingSaidIdx?.let { idx ->
                                    val cur = transcript.getOrNull(idx) as? Line.Said
                                    if (cur != null) transcript[idx] = cur.copy(streaming = false)
                                }
                                streamingSaidIdx = null
                                val step = ToolStep(
                                    id = ev.call.id,
                                    name = ev.call.name,
                                    write = ev.write,
                                    argsPreview = ev.call.args.toString(),
                                    inProgress = true,
                                    serverName = mcpServerByTool[ev.call.name],
                                )
                                transcript.add(Line.ToolRun(step))
                                activeToolIdx[ev.call.id] = transcript.lastIndex
                                turnLog.append(ev.toLogLine()).append('\n')
                            }
                            is AgentLoop.Event.ToolFinished -> {
                                val idx = activeToolIdx.remove(ev.call.id)
                                val cur = idx?.let { transcript.getOrNull(it) as? Line.ToolRun }
                                val imgs = mcpToolImages.remove(ev.call.name).orEmpty()
                                if (idx != null && cur != null) {
                                    transcript[idx] = Line.ToolRun(
                                        cur.step.copy(
                                            resultPreview = ev.result.take(400),
                                            durationMs = ev.ms,
                                            inProgress = false,
                                            images = imgs,
                                        ),
                                    )
                                } else {
                                    transcript.add(
                                        Line.ToolRun(
                                            ToolStep(
                                                id = ev.call.id,
                                                name = ev.call.name,
                                                argsPreview = ev.call.args.toString(),
                                                resultPreview = ev.result.take(400),
                                                durationMs = ev.ms,
                                                serverName = mcpServerByTool[ev.call.name],
                                                images = imgs,
                                            ),
                                        ),
                                    )
                                }
                                turnLog.append(ev.toLogLine()).append('\n')
                            }
                            is AgentLoop.Event.Declined -> {
                                val idx = activeToolIdx.remove(ev.call.id)
                                val cur = idx?.let { transcript.getOrNull(it) as? Line.ToolRun }
                                if (idx != null && cur != null) {
                                    transcript[idx] = Line.ToolRun(cur.step.copy(declined = true, inProgress = false))
                                } else {
                                    transcript.add(
                                        Line.ToolRun(
                                            ToolStep(
                                                id = ev.call.id,
                                                name = ev.call.name,
                                                declined = true,
                                                serverName = mcpServerByTool[ev.call.name],
                                            ),
                                        ),
                                    )
                                }
                                turnLog.append(ev.toLogLine()).append('\n')
                            }
                            is AgentLoop.Event.Usage -> {
                                session.lastUsage = (session.lastUsage ?: io.nisfeb.talon.ai.TurnUsage()) + ev.usage
                            }
                            is AgentLoop.Event.Answer -> {
                                finishStreamingLines()
                                finalAnswer = ev.text
                                val idx = streamingSaidIdx
                                val existing = idx?.let { transcript.getOrNull(it) as? Line.Said }
                                if (idx != null && existing != null) {
                                    transcript[idx] = existing.copy(text = ev.text, streaming = false)
                                } else {
                                    transcript.add(Line.Said(ev.text, streaming = false, question = q, createdAt = turnCreatedAt))
                                }
                                streamingSaidIdx = null
                                turnLog.append(ev.toLogLine()).append('\n')
                            }
                        }
                    },
                )
            }.onSuccess {
                val card = session.seen.card(zoneFor(calendarZone), { contactMap.displayName(it) }, twentyFourHour)
                    .takeUnless { it.isEmpty }
                card?.let { transcript.add(Line.Card(it)) }
                val cardJson = card?.toJson().orEmpty()
                withContext(NonCancellable) { keep(finalAnswer.ifBlank { "(no reply)" }, cardJson) }
                onFinished?.invoke(io.nisfeb.talon.ui.VoiceTurnOutcome.Answer(finalAnswer))
            }.onFailure {
                finishStreamingLines()
                streamingSaidIdx?.let { idx ->
                    val cur = transcript.getOrNull(idx) as? Line.Said
                    if (cur != null && cur.streaming) transcript[idx] = cur.copy(streaming = false)
                }
                if (it is CancellationException) {
                    if (session.stopped !== self) throw it
                    withContext(NonCancellable) {
                        if (wrote) {
                            transcript.add(Line.Said(STOPPED_AFTER_WRITE, question = q, createdAt = turnCreatedAt))
                            turnLog.append("stopped by the owner\n")
                            keep(STOPPED_AFTER_WRITE)
                        } else {
                            transcript.add(Line.Said("Stopped.", question = q, createdAt = turnCreatedAt))
                            putBack()
                        }
                    }
                    onFinished?.invoke(io.nisfeb.talon.ui.VoiceTurnOutcome.Error("Stopped."))
                    return@onFailure
                }
                val prob = io.nisfeb.talon.ai.modelProblem("Couldn't complete", it)
                error = prob
                if (wrote) {
                    transcript.add(Line.Said(FAILED_AFTER_WRITE, question = q, createdAt = turnCreatedAt))
                    turnLog.append("failed: ${it.message}\n")
                    withContext(NonCancellable) { keep(FAILED_AFTER_WRITE) }
                } else {
                    putBack()
                }
                onFinished?.invoke(io.nisfeb.talon.ui.VoiceTurnOutcome.Error(prob.line))
            }
            if (session.run === self) {
                session.run = null
                busy = false
                session.allowAll = false
            }
            session.tell()
        }
        session.run = job
        job.start()
    }

    fun newConversation() {
        convGeneration += 1
        currentConvId = null
        currentConvGid = null
        currentCentroid = null
        currentTurnCount = 0
        session.selectedModelId = ""
        session.lastUsage = null
        explicitConv = false
        session.clear()
        error = null
        mobileShowSidebar = false
    }

    // Archie's opener: the counts, the model's rest after them, and the card.
    fun briefMe() {
        newConversation()
        submit(asked = BRIEF_ME) {
            val d = day()
            val counts = Briefing.countsLine(d.mail, d.chats, d.questions, d.mailLate)
            val rest = Briefing.openerRest(completer, Briefing.openerDigest(io.nisfeb.talon.ai.nowHere(zoneFor(calendarZone)), d.firstEvent, openerBrief()))
            "$counts $rest".trim()
        }
    }

    // Rewind conversation turns from [fromCreatedAt] onward and optionally immediately resend.
    fun rewindAndOptionallyResend(question: String, fromCreatedAt: Long, resendNow: Boolean) {
        if (busy) return
        val cid = currentConvId
        scope.launch {
            if (cid != null && fromCreatedAt > 0L) {
                historyDao.deleteFrom(cid, fromCreatedAt)
                val remaining = historyDao.countForConversation(cid)
                currentTurnCount = remaining
                convDao.get(cid)?.let { convDao.update(it.copy(turnCount = remaining)) }
            }
            val cutIdx = transcript.indexOfFirst { it is Line.You && it.createdAt == fromCreatedAt && it.text == question }
            if (cutIdx >= 0) {
                while (transcript.size > cutIdx) transcript.removeAt(transcript.lastIndex)
            }
            if (resendNow) {
                submit(asked = question)
            } else {
                questionField = TextFieldValue(question, TextRange(question.length))
            }
        }
    }

    // Load a past conversation into the active transcript — restores topic
    // context, per-conversation model override, persisted tool logs, and cards.
    fun selectConversation(c: AssistantConversationEntity) {
        convGeneration += 1
        currentConvId = c.id
        currentConvGid = c.gid.ifBlank { null }
        currentCentroid = if (c.dim > 0) unpackEmbedding(c.centroid, c.dim) else null
        currentTurnCount = c.turnCount
        session.selectedModelId = c.modelId
        session.lastUsage = null
        explicitConv = true
        error = null
        session.clear()
        scope.launch {
            val turns = historyDao.forConversation(c.id)
            if (currentConvId != c.id) return@launch
            turns.forEach { t ->
                transcript.add(Line.You(t.question, createdAt = t.createdAt))
                parsePersistedToolLog(t.log).forEach { step -> transcript.add(Line.ToolRun(step)) }
                transcript.add(Line.Said(t.answer, question = t.question, createdAt = t.createdAt))
                io.nisfeb.talon.ai.DictationCard.fromJson(t.cardJson)?.let { card ->
                    transcript.add(Line.Card(card))
                }
            }
        }
        mobileShowSidebar = false
    }

    val jobsEnabled = isLoopsSupported && aiState.loopsCanRun()
    val settingsSync = repo?.settingsSync

    BoxWithConstraints(modifier.fillMaxSize()) {
        val expanded = forceExpanded || maxWidth >= ExpandedThreshold
        // A phone's own Back does what the arrow does: from a conversation, the list.
        io.nisfeb.talon.ui.PlatformBackHandler(enabled = !expanded && !mobileShowSidebar && openJob == null) { mobileShowSidebar = true }
        // And from a job, the list it was opened from, as its arrow does.
        io.nisfeb.talon.ui.PlatformBackHandler(enabled = !expanded && openJob != null) { openJob = null; mobileShowSidebar = true }

        fun clearAll() {
            scope.launch {
                historyDao.clearAll(); convDao.clearAll()
                // Clearing is explicit user intent → forget on
                // the ship too, so it doesn't sync back / linger
                // on other devices. (Auto-trim stays local.)
                runCatching { repo?.settingsSync?.clearAssistantHistoryOnShip() }
            }
            newConversation()
        }
        if (confirmClear) {
            AlertDialog(
                onDismissRequest = { confirmClear = false },
                title = { Text("Delete all conversations?") },
                text = { Text("This also removes them from your node.") },
                confirmButton = {
                    io.nisfeb.talon.ui.DestructiveTextButton(onClick = {
                        confirmClear = false
                        clearAll()
                    }) { Text("Delete") }
                },
                dismissButton = {
                    TextButton(onClick = { confirmClear = false }) { Text("Cancel") }
                },
            )
        }

        // Detail pane: state-of-the-art bottom-composer LazyColumn chat layout.
        val transcriptPane: @Composable () -> Unit = {
            val clipboard = LocalClipboardManager.current
            val allMcpPrompts = remember(mcpServers) { io.nisfeb.talon.ai.McpHub.allPrompts(mcpServers) }
            val allMcpResources = remember(mcpServers) { io.nisfeb.talon.ai.McpHub.allResources(mcpServers) }
            val listState = rememberLazyListState()
            val exchangeCount = remember(transcript.size) { toExchanges(transcript).size }
            val lastLineChars = when (val last = transcript.lastOrNull()) {
                is Line.Said -> last.text.length
                is Line.Thinking -> last.text.length
                else -> 0
            }
            val isNearBottom by remember(listState) {
                androidx.compose.runtime.derivedStateOf {
                    val info = listState.layoutInfo
                    val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: return@derivedStateOf true
                    info.totalItemsCount == 0 || lastVisible >= info.totalItemsCount - 1
                }
            }
            // The list is held by its top, so a rising keyboard would cover its newest lines.
            // A raw delta, so it never cancels a scroll that is under way.
            LaunchedEffect(listState) {
                var height = 0
                androidx.compose.runtime.snapshotFlow { listState.layoutInfo.viewportSize.height }.collect { now ->
                    if (now < height) listState.dispatchRawDelta((height - now).toFloat())
                    height = now
                }
            }
            LaunchedEffect(exchangeCount) {
                if (exchangeCount > 0) {
                    runCatching { listState.animateScrollToItem(exchangeCount - 1, Int.MAX_VALUE) }
                }
            }
            LaunchedEffect(transcript.size, lastLineChars) {
                if (exchangeCount > 0 && isNearBottom) {
                    runCatching { listState.scrollToItem(exchangeCount - 1, Int.MAX_VALUE) }
                }
            }

            fun runMcpPrompt(srv: io.nisfeb.talon.ai.ConnectedMcpServer, prompt: io.nisfeb.talon.ai.McpPromptDef) {
                showMcpInspector = false
                val conn = srv.connection ?: return
                scope.launch {
                    runCatching { conn.getPrompt(prompt.name) }
                        .onSuccess { text ->
                            if (text.isNotBlank()) {
                                questionField = TextFieldValue(text, TextRange(text.length))
                            }
                        }
                        .onFailure { e ->
                            error = io.nisfeb.talon.util.problemOf("Prompt failed", e)
                        }
                }
            }

            Scaffold(
                modifier = Modifier.fillMaxSize(),
                // The default leaves out the keyboard, which then covers the field.
                contentWindowInsets = WindowInsets.safeDrawing,
                topBar = {
                    TopAppBar(
                        colors = androidx.compose.material3.TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                        title = {
                            Column {
                                Text(
                                    "Assistant",
                                    // The size and ground of every other screen's header.
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold),
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (embedderProgress.running && embedderProgress.total > 0) {
                                    Text(
                                        "Indexing ${embedderProgress.indexed}/${embedderProgress.total}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        },
                        navigationIcon = {
                            // On a phone the way back from a conversation is the
                            // list of past ones, as a chat's is (sneagan,
                            // 2026-12-26: it went straight back to the chat).
                            // Inside the assistant, so shown even where the bar
                            // is the way out.
                            if (!expanded) androidx.compose.runtime.CompositionLocalProvider(io.nisfeb.talon.ui.LocalNavRoot provides false) {
                                io.nisfeb.talon.ui.NavIcon(onBack = { mobileShowSidebar = true }, backLabel = "Conversations")
                            } else onBack?.let { back ->
                                io.nisfeb.talon.ui.NavIcon(onBack = back)
                            }
                        },
                        actions = {
                            // On wide layouts keep the model chip and usage pill in the top bar;
                            // on narrow screens render them in a slim row underneath so the title
                            // never wraps onto multiple lines.
                            if (expanded && armillaryModels.size > 1) {
                                ModelSwitcherChip(
                                    models = armillaryModels,
                                    selectedModelId = activeModelOverride.orEmpty(),
                                    defaultModelLabel = defaultModelLabel,
                                    modifier = Modifier.widthIn(max = 240.dp),
                                    onSelect = { modelId ->
                                        session.selectedModelId = modelId
                                        currentConvId?.let { cid ->
                                            scope.launch { convDao.setModel(cid, modelId) }
                                        }
                                    },
                                )
                            }
                            if (expanded) {
                                session.lastUsage?.let { usage ->
                                    Surface(
                                        shape = RoundedCornerShape(12.dp),
                                        color = MaterialTheme.colorScheme.surfaceVariant,
                                        modifier = Modifier.padding(horizontal = 4.dp),
                                    ) {
                                        Text(
                                            formatUsageBadge(usage),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            softWrap = false,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                        )
                                    }
                                }
                            }
                            io.nisfeb.talon.ui.IconButton(tip = "New conversation", onClick = { newConversation() }) {
                                Icon(Icons.Filled.Add, contentDescription = "New conversation")
                            }
                            Box {
                                io.nisfeb.talon.ui.IconButton(tip = "More", onClick = { moreOpen = true }) {
                                    Icon(Icons.Filled.MoreVert, contentDescription = "More")
                                }
                                DropdownMenu(expanded = moreOpen, onDismissRequest = { moreOpen = false }) {
                                    if (!expanded) {
                                        DropdownMenuItem(
                                            text = { Text("Conversations") },
                                            onClick = { moreOpen = false; mobileShowSidebar = true },
                                        )
                                    }
                                    if (mcpStatus != null) {
                                        DropdownMenuItem(
                                            text = { Text("Inspect tools") },
                                            onClick = { moreOpen = false; showMcpInspector = true },
                                        )
                                    }
                                    DropdownMenuItem(
                                        text = { Text("Clear all conversations") },
                                        onClick = { moreOpen = false; confirmClear = true },
                                    )
                                }
                            }
                        },
                    )
                },
            ) { padding ->
                val ready = agentLoop != null
                val dictation = (io.nisfeb.talon.ui.LocalDictation.current ?: io.nisfeb.talon.ui.rememberDictationEngine())
                    ?.takeIf { it.available }
                val dictState = dictation?.state?.collectAsState()?.value ?: io.nisfeb.talon.ui.DictationState.Idle
                var dictating by remember { mutableStateOf<io.nisfeb.talon.ui.DictationDraft?>(null) }
                var dictOwned by remember { mutableStateOf(false) }
                var dictAutoSend by remember { mutableStateOf(false) }
                fun cancelDictation() {
                    if (dictating == null) return
                    dictating = null
                    dictOwned = false
                    dictAutoSend = false
                    dictation?.cancel()
                }
                LaunchedEffect(dictState) {
                    if (!dictState.active) {
                        dictating = null
                        dictAutoSend = false
                    }
                    val err = (dictState as? io.nisfeb.talon.ui.DictationState.Error)?.text
                    if (err != null && dictOwned) {
                        error = io.nisfeb.talon.util.Problem(err)
                        dictOwned = false
                    }
                }
                DisposableEffect(dictation) {
                    onDispose {
                        if (dictating != null) {
                            dictating = null
                            dictOwned = false
                            dictAutoSend = false
                            dictation?.cancel()
                        }
                    }
                }
                fun typeIntoQuestion(typed: TextFieldValue) {
                    if (typed.text != questionField.text && dictState.active) {
                        dictating?.let { d ->
                            d.edited(typed.text)?.also { dictating = it } ?: cancelDictation()
                        }
                    }
                    questionField = typed
                }
                fun applyDictated(d: io.nisfeb.talon.ui.DictationDraft) {
                    dictating = d
                    questionField = TextFieldValue(d.text, TextRange(d.cursor))
                }
                fun toggleDictate(autoSend: Boolean = false) {
                    val engine = dictation ?: return
                    when {
                        dictating != null && dictState is io.nisfeb.talon.ui.DictationState.Starting -> { cancelDictation(); return }
                        dictating != null && dictState is io.nisfeb.talon.ui.DictationState.Listening -> { engine.stop(); return }
                        dictating != null && dictState is io.nisfeb.talon.ui.DictationState.Working -> { cancelDictation(); return }
                        dictState.active -> return
                    }
                    error = null
                    dictOwned = true
                    dictAutoSend = autoSend && questionField.text.isBlank()
                    dictating = io.nisfeb.talon.ui.dictationInto(
                        questionField.text,
                        questionField.selection.min,
                        questionField.selection.max,
                    )
                    engine.start(
                        onPartial = { spoken ->
                            scope.launch { dictating?.let { applyDictated(it.heard(spoken)) } }
                        },
                        onFinal = { spoken ->
                            scope.launch {
                                val into = dictating ?: return@launch
                                val shouldSubmit = dictAutoSend
                                applyDictated(into.heard(spoken))
                                dictating = null
                                dictOwned = false
                                dictAutoSend = false
                                if (shouldSubmit && questionField.text.isNotBlank()) submit()
                            }
                        },
                    )
                }
                var wantListen by remember { mutableStateOf(listenOnOpen) }
                val fieldFocus = remember { androidx.compose.ui.focus.FocusRequester() }
                LaunchedEffect(ready, dictation) {
                    if (!ready) return@LaunchedEffect
                    if (wantListen && dictation != null && io.nisfeb.talon.ui.isDictationSupported) {
                        wantListen = false
                        toggleDictate(autoSend = true)
                    } else if (wantListen || !io.nisfeb.talon.ui.hasSoftKeyboard) {
                        wantListen = false
                        runCatching { fieldFocus.requestFocus() }
                    }
                }

                val speech = io.nisfeb.talon.ui.LocalSpeech.current?.takeIf { it.available }
                val speechSpeaking by (speech?.speaking ?: remember { kotlinx.coroutines.flow.MutableStateFlow(false) }).collectAsState()
                val rawGlasses = io.nisfeb.talon.ui.LocalGlassesCamera.current
                val glasses = remember(rawGlasses) { rawGlasses?.takeIf { it.available } }
                val pickImage = io.nisfeb.talon.util.rememberImagePicker()
                var capturingGlasses by remember { mutableStateOf(false) }

                val voiceController: io.nisfeb.talon.ui.VoiceController? = io.nisfeb.talon.ui.LocalVoiceController.current ?: session.voice
                val submitRef = androidx.compose.runtime.rememberUpdatedState<
                    (
                        String,
                        List<io.nisfeb.talon.ai.AgentImage>,
                        (io.nisfeb.talon.ui.VoiceTurnOutcome) -> Unit,
                        (() -> Unit)?,
                        ((String) -> Unit)?,
                    ) -> Unit
                > { text, images, onFinished, onStepReset, onTextDelta ->
                    submit(
                        asked = text,
                        images = images,
                        onFinished = onFinished,
                        onStepReset = onStepReset,
                        onTextDelta = onTextDelta,
                    )
                }
                val voiceDesk = remember(session) {
                    object : io.nisfeb.talon.ui.AssistantVoiceDesk {
                        override suspend fun ask(
                            text: String,
                            images: List<io.nisfeb.talon.ai.AgentImage>,
                        ): io.nisfeb.talon.ui.VoiceTurnOutcome {
                            val done = CompletableDeferred<io.nisfeb.talon.ui.VoiceTurnOutcome>()
                            submitRef.value(text, images, { done.complete(it) }, null, null)
                            return done.await()
                        }
                        override suspend fun askStreaming(
                            text: String,
                            images: List<io.nisfeb.talon.ai.AgentImage>,
                            onStepReset: () -> Unit,
                            onTextDelta: (String) -> Unit,
                        ): io.nisfeb.talon.ui.VoiceTurnOutcome {
                            val done = CompletableDeferred<io.nisfeb.talon.ui.VoiceTurnOutcome>()
                            submitRef.value(text, images, { done.complete(it) }, onStepReset, onTextDelta)
                            return done.await()
                        }
                        override val pending = session.pendingVoice
                        override fun answerPending(allow: Boolean) {
                            session.pending?.gate?.complete(allow)
                        }
                    }
                }
                // Bind/refresh the live desk on the host-scoped voice controller; leaving
                // AssistantScreen intentionally does NOT quiet voice so hands-free runs
                // across Home, Chats, Calendar, and screen-off background sessions.
                LaunchedEffect(voiceController, voiceDesk) {
                    voiceController?.bindDesk(voiceDesk)
                }
                val voiceRunning by (voiceController?.running ?: remember { kotlinx.coroutines.flow.MutableStateFlow(false) }).collectAsState()
                val voiceDoing by (voiceController?.doing ?: remember { kotlinx.coroutines.flow.MutableStateFlow(io.nisfeb.talon.ui.VoiceDoing.Idle) }).collectAsState()
                val voiceHeard by (voiceController?.heard ?: remember { kotlinx.coroutines.flow.MutableStateFlow("") }).collectAsState()

                if (showMcpInspector) {
                    io.nisfeb.talon.ui.McpToolsInspectorDialog(
                        servers = mcpServers,
                        configured = configuredMcp,
                        refreshing = mcpRefreshing,
                        onRefresh = { mcpRefreshTick++ },
                        onToggleTool = { serverId, toolName, on ->
                            val settings = uiSettings ?: return@McpToolsInspectorDialog
                            val base = io.nisfeb.talon.ai.McpServerConfig.withShipDefault(configuredMcp)
                            settings.setMcpServers(
                                base.map { if (it.id == serverId) it.withToolEnabled(toolName, on) else it },
                            )
                        },
                        onRunPrompt = ::runMcpPrompt,
                        onDismiss = { showMcpInspector = false },
                    )
                }

                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding),
                ) {
                    // On narrow screens, place the model switcher and usage pill in a dedicated
                    // slim sub-header so TopAppBar's "Assistant" title never squishes or wraps.
                    if (!expanded && (armillaryModels.size > 1 || session.lastUsage != null)) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (armillaryModels.size > 1) {
                                ModelSwitcherChip(
                                    models = armillaryModels,
                                    selectedModelId = activeModelOverride.orEmpty(),
                                    defaultModelLabel = defaultModelLabel,
                                    modifier = Modifier.weight(1f, fill = false),
                                    onSelect = { modelId ->
                                        session.selectedModelId = modelId
                                        currentConvId?.let { cid ->
                                            scope.launch { convDao.setModel(cid, modelId) }
                                        }
                                    },
                                )
                            }
                            Spacer(modifier = Modifier.weight(1f))
                            session.lastUsage?.let { usage ->
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant,
                                ) {
                                    Text(
                                        formatUsageBadge(usage),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        softWrap = false,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                    )
                                }
                            }
                        }
                        if (mcpStatus == null) HorizontalDivider()
                    }
                    // Compact clickable MCP Tools status bar right under the header.
                    mcpStatus?.let { status ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { showMcpInspector = true }
                                .padding(horizontal = 16.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                status,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                "Inspect",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.accentInk,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                        HorizontalDivider()
                    }

                    // Virtualized chronological chat feed (oldest at top, newest at bottom).
                    val exchanges = toExchanges(transcript)
                    Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                        if (exchanges.isEmpty()) {
                            Box(
                                modifier = Modifier.fillMaxSize().padding(24.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    "Ask anything about your chats, mail, calendar, or connected MCP tools.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        } else {
                            LazyColumn(
                                state = listState,
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                items(exchanges.size, key = { it }) { exIdx ->
                                    val lines = exchanges[exIdx]
                                    val isLatestExchange = exIdx == exchanges.lastIndex
                                    SelectionContainer {
                                        Column(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            var i = 0
                                            while (i < lines.size) {
                                                when (val line = lines[i]) {
                                                    is Line.You -> {
                                                        Row(
                                                            modifier = Modifier.fillMaxWidth(),
                                                            horizontalArrangement = Arrangement.End,
                                                            verticalAlignment = Alignment.CenterVertically,
                                                        ) {
                                                            if (!busy && line.createdAt > 0L) {
                                                                androidx.compose.foundation.text.selection.DisableSelection {
                                                                    io.nisfeb.talon.ui.IconButton(
                                                                        tip = "Edit & resend",
                                                                        onClick = { rewindAndOptionallyResend(line.text, line.createdAt, resendNow = false) },
                                                                        modifier = Modifier.size(28.dp),
                                                                    ) {
                                                                        Icon(
                                                                            Icons.Filled.Edit,
                                                                            contentDescription = "Edit & resend",
                                                                            modifier = Modifier.size(15.dp),
                                                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                                        )
                                                                    }
                                                                }
                                                            }
                                                            Surface(
                                                                shape = RoundedCornerShape(16.dp),
                                                                color = MaterialTheme.colorScheme.primaryContainer,
                                                            ) {
                                                                Column(
                                                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                                                ) {
                                                                    if (line.images.isNotEmpty()) {
                                                                        Row(
                                                                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                                                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                                        ) {
                                                                            line.images.forEach { img ->
                                                                                AsyncImage(
                                                                                    model = img.bytes,
                                                                                    contentDescription = img.name,
                                                                                    contentScale = ContentScale.Crop,
                                                                                    filterQuality = FilterQuality.Medium,
                                                                                    modifier = Modifier
                                                                                        .size(72.dp)
                                                                                        .clip(RoundedCornerShape(10.dp)),
                                                                                )
                                                                            }
                                                                        }
                                                                    }
                                                                    val display = if (line.images.isEmpty() && line.imageCount > 0) {
                                                                        val tag = if (line.imageCount == 1) "[photo]" else "[${line.imageCount} photos]"
                                                                        "$tag ${line.text}"
                                                                    } else line.text
                                                                    if (display.isNotBlank()) {
                                                                        Text(
                                                                            display,
                                                                            style = MaterialTheme.typography.bodyMedium,
                                                                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                                                                        )
                                                                    }
                                                                }
                                                            }
                                                        }
                                                        i++
                                                    }
                                                    is Line.Thinking -> {
                                                        ThinkingDrawer(text = line.text, streaming = line.streaming)
                                                        i++
                                                    }
                                                    is Line.ToolRun, is Line.Note -> {
                                                        val steps = ArrayList<ToolStep>()
                                                        while (i < lines.size && (lines[i] is Line.ToolRun || lines[i] is Line.Note)) {
                                                            when (val cur = lines[i]) {
                                                                is Line.ToolRun -> steps += cur.step
                                                                is Line.Note -> steps += ToolStep(name = "note", note = cur.text)
                                                                else -> Unit
                                                            }
                                                            i++
                                                        }
                                                        ToolTimelineCard(
                                                            steps = steps,
                                                            active = busy && isLatestExchange,
                                                        )
                                                    }
                                                    is Line.Said -> {
                                                        Column(
                                                            modifier = Modifier.fillMaxWidth(),
                                                            verticalArrangement = Arrangement.spacedBy(4.dp),
                                                        ) {
                                                            MarkdownText(line.text)
                                                            if (!line.streaming) {
                                                                androidx.compose.foundation.text.selection.DisableSelection {
                                                                    Row(
                                                                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                                                                        verticalAlignment = Alignment.CenterVertically,
                                                                    ) {
                                                                        io.nisfeb.talon.ui.IconButton(
                                                                            tip = "Copy reply",
                                                                            onClick = { clipboard.setText(AnnotatedString(line.text)) },
                                                                            modifier = Modifier.size(28.dp),
                                                                        ) {
                                                                            Icon(
                                                                                TalonIcons.ContentCopy,
                                                                                contentDescription = "Copy reply",
                                                                                modifier = Modifier.size(16.dp),
                                                                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                                            )
                                                                        }
                                                                        if (speech != null) {
                                                                            io.nisfeb.talon.ui.IconButton(
                                                                                tip = if (speechSpeaking) "Stop reading" else "Read aloud",
                                                                                onClick = {
                                                                                    if (speechSpeaking) speech.stop()
                                                                                    else speech.speak(io.nisfeb.talon.ui.speechText(line.text, codeSaid = true))
                                                                                },
                                                                                modifier = Modifier.size(28.dp),
                                                                            ) {
                                                                                Icon(
                                                                                    if (speechSpeaking) TalonIcons.Stop else TalonIcons.VolumeUp,
                                                                                    contentDescription = if (speechSpeaking) "Stop reading" else "Read aloud",
                                                                                    modifier = Modifier.size(16.dp),
                                                                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                                                )
                                                                            }
                                                                        }
                                                                        if (!busy && line.question.isNotBlank() && line.createdAt > 0L) {
                                                                            io.nisfeb.talon.ui.IconButton(
                                                                                tip = "Regenerate reply",
                                                                                onClick = { rewindAndOptionallyResend(line.question, line.createdAt, resendNow = true) },
                                                                                modifier = Modifier.size(28.dp),
                                                                            ) {
                                                                                Icon(
                                                                                    Icons.Filled.Refresh,
                                                                                    contentDescription = "Regenerate reply",
                                                                                    modifier = Modifier.size(16.dp),
                                                                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                                                )
                                                                            }
                                                                        }
                                                                    }
                                                                }
                                                            }
                                                        }
                                                        i++
                                                    }
                                                    is Line.Proposals -> {
                                                        androidx.compose.foundation.text.selection.DisableSelection { ProposalLine(line, openCard) }
                                                        i++
                                                    }
                                                    is Line.Card -> {
                                                        // The chat messages it read are folded under what
                                                        // they are: drawn open, they read as part of the
                                                        // answer, and were mostly noise.
                                                        androidx.compose.runtime.key(line) {
                                                            var open by remember { mutableStateOf(false) }
                                                            val read = io.nisfeb.talon.ui.readSummary(line.card)
                                                            androidx.compose.foundation.text.selection.DisableSelection {
                                                                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                                                    io.nisfeb.talon.ui.AnswerCard(line.card.copy(messages = emptyList()), openCard)
                                                                    if (read != null) io.nisfeb.talon.ui.TextButton(
                                                                        onClick = { open = !open },
                                                                        modifier = Modifier.semantics { stateDescription = if (open) "Shown" else "Folded" },
                                                                    ) {
                                                                        Text(read + if (open) " ▴" else " ▾")
                                                                    }
                                                                    if (open) io.nisfeb.talon.ui.AnswerCard(io.nisfeb.talon.ai.DictationCard(messages = line.card.messages), openCard)
                                                                }
                                                            }
                                                        }
                                                        i++
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Bottom composer dock (confirmation card, errors, pickers, and pill input).
                    Surface(
                        tonalElevation = 2.dp,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (busy && pending == null) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                    Text(
                                        "Working…",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }

                            error?.let {
                                io.nisfeb.talon.ui.ProblemLine(it)
                                if (onTopUp != null && io.nisfeb.talon.ui.isArmillaryPurchaseSupported && io.nisfeb.talon.ai.isOutOfCredit(it.line)) {
                                    TextButton(onClick = { error = null; onTopUp() }) { Text("Top up") }
                                }
                            }

                            pending?.let { p ->
                                ConfirmCard(
                                    summary = describe(p.call, contactMap, calendar),
                                    onAllow = { p.gate.complete(true) },
                                    onAllowAll = if (p.tool.allowAllCovers()) {
                                        { session.allowAll = true; p.gate.complete(true) }
                                    } else null,
                                    onDeny = { p.gate.complete(false) },
                                )
                            }

                            if (voiceRunning) {
                                InkedSurface(
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = MaterialTheme.shapes.small,
                                    color = MaterialTheme.colorScheme.primaryContainer,
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Text(
                                            io.nisfeb.talon.ui.voiceStatusLabel(voiceDoing, voiceHeard),
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                                            modifier = Modifier.weight(1f),
                                        )
                                        TextButton(onClick = { voiceController?.stop() }) { Text("End voice") }
                                    }
                                }
                            }

                            if (session.pendingImages.isNotEmpty()) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    session.pendingImages.forEachIndexed { idx, img ->
                                        Surface(
                                            shape = MaterialTheme.shapes.small,
                                            color = MaterialTheme.colorScheme.secondaryContainer,
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            ) {
                                                AsyncImage(
                                                    model = img.bytes,
                                                    contentDescription = img.name,
                                                    contentScale = ContentScale.Crop,
                                                    filterQuality = FilterQuality.Medium,
                                                    modifier = Modifier
                                                        .size(36.dp)
                                                        .clip(RoundedCornerShape(6.dp)),
                                                )
                                                Text(
                                                    img.name,
                                                    style = MaterialTheme.typography.labelMedium,
                                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                                io.nisfeb.talon.ui.IconButton(
                                                    tip = "Remove image",
                                                    onClick = { session.pendingImages.removeAt(idx) },
                                                    modifier = Modifier.size(20.dp),
                                                ) {
                                                    Icon(Icons.Default.Close, contentDescription = "Remove image", modifier = Modifier.size(14.dp))
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            // @p & @resource autocomplete popups directly above the pill composer.
                            val mention = detectMentionQuery(questionField.text, questionField.selection.start)
                            val suggestions = mention?.let { (q, _) -> suggestionsFor(q, contactMap, allShips) }.orEmpty()
                            if (ready && !busy && mention != null) {
                                val triggerStart = mention.second
                                fun insertAtMention(inserted: String) {
                                    val text = questionField.text
                                    val caret = questionField.selection.start.coerceIn(0, text.length)
                                    val before = text.substring(0, triggerStart)
                                    val after = text.substring(caret)
                                    questionField = TextFieldValue(
                                        text = before + inserted + after,
                                        selection = TextRange(before.length + inserted.length),
                                    )
                                }
                                if (suggestions.isNotEmpty()) {
                                    MentionPicker(
                                        suggestions = suggestions,
                                        onPick = { ship -> insertAtMention("$ship ") },
                                    )
                                }
                                if (allMcpResources.isNotEmpty()) {
                                    ResourcePicker(
                                        resources = allMcpResources,
                                        query = mention.first,
                                        onPick = { res -> insertAtMention("${res.uri} ") },
                                    )
                                }
                            }

                            // /prompt MCP slash-command picker when input begins with '/'.
                            if (ready && !busy && questionField.text.startsWith("/") && allMcpPrompts.isNotEmpty()) {
                                SlashPromptPicker(
                                    prompts = allMcpPrompts,
                                    query = questionField.text.removePrefix("/"),
                                    onPick = { srv, prompt ->
                                        questionField = TextFieldValue("")
                                        runMcpPrompt(srv, prompt)
                                    },
                                    onDismiss = { questionField = TextFieldValue("") },
                                )
                            }

                            fun stageDroppedImage(file: io.nisfeb.talon.ui.DroppedFile): Boolean {
                                if (!file.isImage) return false
                                session.pendingImages.add(
                                    io.nisfeb.talon.ai.AgentImage(file.mimeType, file.bytes, file.name),
                                )
                                return true
                            }

                            if (!ready) {
                                io.nisfeb.talon.ui.ErrorCard(io.nisfeb.talon.util.Problem("The assistant needs an active node session to run. Sign in and try again."))
                            } else if (!busy) {
                                // Voice and Brief me are a daily action, so they stay on show.
                                Row(
                                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    if (voiceController != null) {
                                        OutlinedButton(
                                            onClick = { voiceController.tap() },
                                            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                        ) {
                                            Text(
                                                if (voiceRunning) "Stop voice" else "Voice",
                                                maxLines = 1,
                                                softWrap = false,
                                            )
                                        }
                                    }
                                    OutlinedButton(
                                        onClick = { briefMe() },
                                        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                    ) {
                                        Text(BRIEF_ME, maxLines = 1, softWrap = false)
                                    }
                                }
                            }

                            var fieldFocused by remember { mutableStateOf(false) }
                            val sendState = io.nisfeb.talon.ui.composerSendState(
                                busy = busy,
                                hasText = questionField.text.isNotBlank(),
                                hasImages = session.pendingImages.isNotEmpty(),
                                ready = ready,
                            )
                            io.nisfeb.talon.ui.ComposerPill(
                                focused = fieldFocused,
                                onPicture = io.nisfeb.talon.ui.LocalChatLook.current.image != null,
                                start = 4.dp,
                            ) {
                                        io.nisfeb.talon.ui.IconButton(
                                            tip = "Attach picture",
                                            enabled = !busy,
                                            modifier = Modifier.padding(vertical = 4.dp).size(io.nisfeb.talon.ui.PILL_ACTION),
                                            onClick = {
                                                scope.launch {
                                                    runCatching { pickImage() }
                                                        .onSuccess { picked ->
                                                            if (picked != null) {
                                                                session.pendingImages.add(
                                                                    io.nisfeb.talon.ai.AgentImage(picked.mimeType, picked.bytes, picked.displayName),
                                                                )
                                                            }
                                                        }
                                                        .onFailure { e ->
                                                            error = io.nisfeb.talon.util.Problem(e.message ?: "Couldn't read image")
                                                        }
                                                }
                                            },
                                        ) {
                                            Icon(TalonIcons.AttachFile, contentDescription = "Attach picture", modifier = Modifier.size(22.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                        if (glasses != null) {
                                            io.nisfeb.talon.ui.IconButton(
                                                tip = "Take picture on Meta glasses",
                                                enabled = !busy && !capturingGlasses,
                                                modifier = Modifier.padding(vertical = 4.dp).size(io.nisfeb.talon.ui.PILL_ACTION),
                                                onClick = {
                                                    capturingGlasses = true
                                                    scope.launch {
                                                        glasses.capture(interactive = true)
                                                            .onSuccess { bytes ->
                                                                session.pendingImages.add(
                                                                    io.nisfeb.talon.ai.AgentImage("image/jpeg", bytes, "glasses.jpg"),
                                                                )
                                                            }
                                                            .onFailure { e ->
                                                                error = io.nisfeb.talon.util.Problem(e.message ?: "Glasses capture failed")
                                                            }
                                                        capturingGlasses = false
                                                    }
                                                },
                                            ) {
                                                Icon(io.nisfeb.talon.ui.GlassesGlyph, contentDescription = "Take picture on Meta glasses")
                                            }
                                        }

                                BasicTextField(
                                    value = questionField,
                                    onValueChange = ::typeIntoQuestion,
                                    enabled = ready && !busy,
                                    textStyle = MaterialTheme.typography.bodyMedium.copy(
                                        color = if (ready && !busy) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
                                    ),
                                    cursorBrush = androidx.compose.ui.graphics.SolidColor(MaterialTheme.colorScheme.primary),
                                    maxLines = 5,
                                    keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSend = { submit() }),
                                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = ImeAction.Send),
                                    decorationBox = { innerTextField ->
                                        io.nisfeb.talon.ui.ComposerField(
                                            showPlaceholder = questionField.text.isEmpty(),
                                            placeholder = "Ask or tell",
                                            innerTextField = innerTextField,
                                        )
                                    },
                                modifier = Modifier
                                    .weight(1f)
                                    .focusRequester(fieldFocus)
                                    .onFocusChanged { fieldFocused = it.isFocused }
                                    .fileDropTarget(enabled = ready && !busy) { files ->
                                        val added = files.count { stageDroppedImage(it) }
                                        if (added == 0 && files.isNotEmpty()) {
                                            error = io.nisfeb.talon.util.Problem("Only image files can be attached to Assistant messages.")
                                        }
                                    }
                                    .imagePasteTarget(enabled = ready && !busy) { file ->
                                        stageDroppedImage(file)
                                    }
                                    .onPreviewKeyEvent { e ->
                                        if (e.type == KeyEventType.KeyDown && e.key == Key.Enter && questionField.composition == null) {
                                            if (e.isShiftPressed) {
                                                val cur = questionField
                                                val st = cur.selection.min
                                                val en = cur.selection.max
                                                typeIntoQuestion(TextFieldValue(
                                                    cur.text.substring(0, st) + "\n" + cur.text.substring(en),
                                                    TextRange(st + 1),
                                                ))
                                                return@onPreviewKeyEvent true
                                            }
                                            if (ready && !busy) submit()
                                            return@onPreviewKeyEvent true
                                        }
                                        if (e.type == KeyEventType.KeyDown &&
                                            e.key == Key.V &&
                                            (e.isCtrlPressed || e.isMetaPressed) &&
                                            ready && !busy
                                        ) {
                                            when (val paste = ctrlVPaste(::readCopiedImageFileOrNull, clipboard::hasText, ::readClipboardImageOrNull)) {
                                                is ClipboardPaste.Image -> {
                                                    stageDroppedImage(paste.file)
                                                    true
                                                }
                                                is ClipboardPaste.Problem -> {
                                                    error = io.nisfeb.talon.util.Problem(paste.message)
                                                    true
                                                }
                                                ClipboardPaste.None -> false
                                            }
                                        } else false
                                    }
                                )
                                if (dictation != null && io.nisfeb.talon.ui.isDictationSupported) {
                                    val listening = dictating != null && dictState is io.nisfeb.talon.ui.DictationState.Listening
                                    io.nisfeb.talon.ui.IconButton(
                                        tip = if (listening) "Stop dictation" else "Speak to your assistant",
                                        onClick = { toggleDictate() },
                                        enabled = ready && !busy && (dictating != null || !dictState.active),
                                        modifier = Modifier.padding(vertical = 4.dp).size(io.nisfeb.talon.ui.PILL_ACTION),
                                    ) {
                                        Icon(
                                            if (listening) TalonIcons.Stop else TalonIcons.Mic,
                                            contentDescription = if (listening) "Stop dictation" else "Speak to your assistant",
                                            modifier = Modifier.size(22.dp),
                                            tint = if (listening) MaterialTheme.colorScheme.error
                                            else if (dictating != null) MaterialTheme.accentInk
                                            else MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                                io.nisfeb.talon.ui.ComposerSendDisc(
                                    sendable = sendState != io.nisfeb.talon.ui.SendState.SendDisabled,
                                    label = if (sendState == io.nisfeb.talon.ui.SendState.Stop) "Stop" else "Send",
                                    onClick = { if (sendState == io.nisfeb.talon.ui.SendState.Stop) session.stop() else submit() },
                                    icon = if (sendState == io.nisfeb.talon.ui.SendState.Stop) TalonIcons.Stop else Icons.AutoMirrored.Filled.Send,
                                )
                            }
                        }
                    }
                }
            }
        }

        // Right pane: a selected job's detail/editor (from the Jobs tab)
        // takes over here; otherwise the transcript.
        val rightPane: @Composable () -> Unit = {
            val job = openJob
            if (job != null) {
                LoopDetail(
                    db = db,
                    initialLoop = job,
                    scheduler = scheduler,
                    settingsSync = settingsSync,
                    onRunNow = onRunLoop,
                    // Wide: back returns to the transcript. Narrow: reveal the
                    // sidebar (the jobs list the user came from).
                    onClose = {
                        openJob = null
                        if (!expanded) mobileShowSidebar = true
                    },
                    showBack = true,
                    // Unlike the transcript pane (which insets itself), this
                    // pane has no Scaffold, so the editor would draw under the
                    // status bar. Inset for the system bars; LoopForm's own
                    // imePadding still handles the keyboard.
                    modifier = Modifier.windowInsetsPadding(WindowInsets.systemBars),
                )
            } else {
                transcriptPane()
            }
        }
        ChatPaneScaffold(
            list = {
                AssistantSidebar(
                    expanded = expanded,
                    tab = sidebarTab,
                    onTabChange = { tab ->
                        sidebarTab = tab
                        // Leaving Jobs → close any open job so the transcript
                        // shows on the Conversations tab.
                        if (tab != SidebarTab.Jobs) openJob = null
                    },
                    jobsEnabled = jobsEnabled,
                    conversations = conversations,
                    currentConvId = currentConvId,
                    onSelectConversation = { openJob = null; selectConversation(it) },
                    onRenameConversation = { conv, newTitle ->
                        scope.launch { convDao.rename(conv.id, newTitle, nowMs()) }
                    },
                    onDeleteConversation = { conv ->
                        scope.launch {
                            historyDao.deleteForConversation(conv.id)
                            convDao.delete(conv.id)
                        }
                        if (currentConvId == conv.id) {
                            newConversation()
                            // On a phone the list is where Back led: deleting from it stays there.
                            if (!expanded) mobileShowSidebar = true
                        }
                    },
                    onLeave = onBack,
                    db = db,
                    scheduler = scheduler,
                    settingsSync = settingsSync,
                    selectedJobId = openJob?.id,
                    onSelectJob = { openJob = it; mobileShowSidebar = false },
                    onNewJob = { openJob = blankLoop(); mobileShowSidebar = false },
                )
            },
            detail = if (!expanded && mobileShowSidebar) null else rightPane,
            listFraction = listFraction,
            onListFractionChange = { listFraction = it },
            // Beside the rail the window is wide already: split as the
            // chat list does, or 840-904dp showed the transcript alone
            // with no way to the conversations.
            splitFrom = if (forceExpanded) io.nisfeb.talon.ui.SPLIT_WIDTH else ExpandedThreshold,
        )
    }
}

/** Sidebar tabs for the assistant's master pane. */
private enum class SidebarTab(val label: String) {
    Conversations("Conversations"),
    Jobs("Jobs"),
}

/**
 * The assistant's master pane: a [Conversations] list (select to load a
 * topic into the transcript) and, when loops are available, a [Jobs] tab
 * with a recent-runs feed plus inline loop management. On narrow screens
 * it is where a conversation's Back goes, and its own Back ([onLeave])
 * leaves the assistant.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AssistantSidebar(
    expanded: Boolean,
    tab: SidebarTab,
    onTabChange: (SidebarTab) -> Unit,
    jobsEnabled: Boolean,
    conversations: List<AssistantConversationEntity>,
    currentConvId: Long?,
    onSelectConversation: (AssistantConversationEntity) -> Unit,
    onRenameConversation: (AssistantConversationEntity, String) -> Unit,
    onDeleteConversation: (AssistantConversationEntity) -> Unit,
    onLeave: (() -> Unit)?,
    db: AppDatabase,
    scheduler: LoopScheduler,
    settingsSync: SettingsSync?,
    selectedJobId: Long?,
    onSelectJob: (LoopEntity) -> Unit,
    onNewJob: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(modifier = modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        // The transcript pane gets its system-bar insets from its Scaffold;
        // this pane is a bare Surface (edge-to-edge is on app-wide), so it
        // must apply them itself or the header runs under the status bar.
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (!expanded) io.nisfeb.talon.ui.NavIcon(onBack = onLeave)
                // The title is in the transcript's bar, once.
                if (!expanded && !jobsEnabled) {
                    Text(
                        "Conversations",
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
            }

            // The Jobs tab only exists where loops can run AND a key is set
            // (gated like Settings' loops row). Without it there's nothing to
            // switch between, so skip the tab strip entirely.
            val effectiveTab = if (jobsEnabled) tab else SidebarTab.Conversations
            if (jobsEnabled) {
                io.nisfeb.talon.ui.AdaptiveTabRow(
                    labels = SidebarTab.entries.map { it.label },
                    selected = effectiveTab.ordinal,
                    onSelect = { onTabChange(SidebarTab.entries[it]) },
                )
            }

            when (effectiveTab) {
                SidebarTab.Conversations -> ConversationsTab(
                    conversations = conversations,
                    currentConvId = currentConvId,
                    onSelect = onSelectConversation,
                    onRename = onRenameConversation,
                    onDelete = onDeleteConversation,
                    modifier = Modifier.weight(1f),
                )
                SidebarTab.Jobs -> LoopsList(
                    db = db,
                    scheduler = scheduler,
                    settingsSync = settingsSync,
                    selectedId = selectedJobId,
                    onSelect = onSelectJob,
                    onNew = onNewJob,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun ConversationsTab(
    conversations: List<AssistantConversationEntity>,
    currentConvId: Long?,
    onSelect: (AssistantConversationEntity) -> Unit,
    onRename: (AssistantConversationEntity, String) -> Unit,
    onDelete: (AssistantConversationEntity) -> Unit,
    modifier: Modifier = Modifier,
) {
    var searchOpen by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var renaming by remember { mutableStateOf<AssistantConversationEntity?>(null) }
    var deleting by remember { mutableStateOf<AssistantConversationEntity?>(null) }

    renaming?.let { conv ->
        RenameConversationDialog(
            initialTitle = conv.title,
            onConfirm = { newTitle ->
                renaming = null
                onRename(conv, newTitle)
            },
            onDismiss = { renaming = null },
        )
    }
    deleting?.let { conv ->
        DeleteConversationDialog(
            title = conv.title,
            onConfirm = {
                deleting = null
                onDelete(conv)
            },
            onDismiss = { deleting = null },
        )
    }
    val filtered = remember(conversations, searchQuery, searchOpen) {
        val q = if (searchOpen) searchQuery.trim().lowercase() else ""
        if (q.isEmpty()) conversations else conversations.filter { it.title.lowercase().contains(q) }
    }
    Column(modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (conversations.isNotEmpty()) {
                    io.nisfeb.talon.ui.IconButton(
                        tip = if (searchOpen) "Close search" else "Search conversations",
                        onClick = {
                            searchOpen = !searchOpen
                            if (!searchOpen) searchQuery = ""
                        },
                        modifier = Modifier.size(32.dp),
                    ) {
                        Icon(
                            if (searchOpen) Icons.Filled.Close else Icons.Filled.Search,
                            contentDescription = if (searchOpen) "Close search" else "Search conversations",
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }
        if (searchOpen) {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                singleLine = true,
                placeholder = { Text("Filter conversations…") },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
            )
        }
        if (filtered.isEmpty()) {
            Text(
                if (conversations.isEmpty()) "No conversations yet." else "No matching conversations.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 12.dp),
            )
        } else {
            val now = remember(conversations) { nowMs() }
            LazyColumn(
                Modifier.fillMaxSize().padding(horizontal = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(filtered, key = { it.id }) { conv ->
                    ConversationRow(
                        conversation = conv,
                        nowMs = now,
                        selected = conv.id == currentConvId,
                        onClick = { onSelect(conv) },
                        onRename = { renaming = conv },
                        onDelete = { deleting = conv },
                    )
                }
            }
        }
    }
}

@Composable
private fun ConversationRow(
    conversation: AssistantConversationEntity,
    nowMs: Long,
    selected: Boolean,
    onClick: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth().saysSelected(selected).clickable { onClick() },
        colors = if (selected) {
            CardDefaults.cardColors(containerColor = MaterialTheme.selectedTint, contentColor = MaterialTheme.colorScheme.onSurface)
        } else {
            CardDefaults.cardColors()
        },
        border = if (selected) selectedOutline() else null,
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    shortRelativeTime(conversation.updatedAt, nowMs),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    "${conversation.turnCount} ${if (conversation.turnCount == 1) "turn" else "turns"}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                io.nisfeb.talon.ui.IconButton(
                    tip = "Rename conversation",
                    onClick = onRename,
                    modifier = Modifier.size(24.dp),
                ) {
                    Icon(
                        Icons.Filled.Edit,
                        contentDescription = "Rename conversation",
                        modifier = Modifier.size(14.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                io.nisfeb.talon.ui.IconButton(
                    tip = "Delete conversation",
                    onClick = onDelete,
                    modifier = Modifier.size(24.dp),
                ) {
                    Icon(
                        Icons.Filled.Delete,
                        contentDescription = "Delete conversation",
                        modifier = Modifier.size(14.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Text(
                conversation.title,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** What orrery left waiting, drawn as the voice card draws it, with Approve and Don't. */
@Composable
private fun ProposalLine(p: Line.Proposals, open: (String) -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        AccentInkOn(MaterialTheme.colorScheme.surfaceContainerHighest) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(if (p.items.any { it.kind == "message" }) "Send this?" else "Do this?", style = MaterialTheme.typography.titleSmall)
                p.items.forEach { io.nisfeb.talon.ui.ProposalCard(it, open) }
                if (p.reply.isNotBlank()) Text(p.reply, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                val outcome = p.outcome
                if (outcome == null) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { p.answer(true) }) { Text("Approve") }
                        OutlinedButton(onClick = { p.answer(false) }) { Text("Don't") }
                    }
                } else {
                    Text(outcome, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.accentInk)
                }
            }
        }
    }
}

@Composable
private fun ConfirmCard(summary: String, onAllow: () -> Unit, onAllowAll: (() -> Unit)?, onDeny: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        AccentInkOn(MaterialTheme.colorScheme.surfaceContainerHighest) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Allow this action?", style = MaterialTheme.typography.titleSmall)
                Text(summary, style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onAllow) { Text("Allow") }
                    onAllowAll?.let { OutlinedButton(onClick = it) { Text("Allow all") } }
                    OutlinedButton(onClick = onDeny) { Text("Deny") }
                }
                if (onAllowAll != null) {
                    Text(
                        "Allow all lets the rest of this answer's calendar adds and edits, and its orrery entries, go ahead. Deletes, messages and mail still ask.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/** One line of the turn's kept log, sized and timed where the line is a tool. */
internal fun AgentLoop.Event.toLogLine(): String = when (this) {
    is AgentLoop.Event.Thinking -> "thinking: ${text.take(200)}"
    is AgentLoop.Event.ThinkingDelta -> ""
    is AgentLoop.Event.TextDelta -> ""
    is AgentLoop.Event.ToolStarted -> "→ ${call.name}${if (write) " (write)" else ""} args ${call.args.toString().length} chars"
    is AgentLoop.Event.ToolFinished -> "✓ ${call.name} ${ms}ms, result ${result.length} chars" +
        if (result.startsWith("Error:")) ": ${result.take(200)}" else ""
    is AgentLoop.Event.Declined -> "✗ declined ${call.name}"
    is AgentLoop.Event.Usage -> "usage: ${usage.totalTokens} tok"
    is AgentLoop.Event.Answer -> "answer ${text.length} chars"
}

/** Human-readable summary of a proposed action, resolving patps to
 *  display names where the arg looks like one. Calendar event/task ids
 *  resolve to their names too: a delete confirmed against a bare
 *  "0v…" id is a blind approval, so the card names what would go. */
private fun describe(
    call: ToolCall,
    contactMap: ContactMap,
    calendar: io.nisfeb.talon.calendar.CalendarRepo? = null,
): String {
    // The id's current name from the loaded window / task list, or the
    // raw id when the entry isn't in view (still better than nothing —
    // the id itself is shown either way).
    fun entryLabel(id: String): String {
        if (calendar == null) return id
        val name = calendar.rows.value.orEmpty().firstOrNull { it.id == id }?.name
            ?: calendar.tasks.value.orEmpty().firstOrNull { it.id == id }?.name
        return if (name.isNullOrBlank()) id else "\"$name\" ($id)"
    }
    val args = call.args.entries.joinToString("\n") { (k, v) ->
        val raw = v.toString().trim('"')
        // Resolve conversation ids to titles so the user is approving a
        // legible target, not an opaque "chat/~zod/general" / "0v..." id.
        // A ship by its name and its @p: a nickname alone could be anyone's.
        fun named(name: String) = if (raw.startsWith("~") && name != raw) "$name ($raw)" else name
        val shown = when {
            k == "whom" -> named(contactMap.conversationLabel(raw))
            k == "event" || k == "task" -> entryLabel(raw)
            raw.startsWith("~") -> named(contactMap.displayName(raw))
            else -> raw
        }
        "  $k: $shown"
    }
    return "${call.name}\n$args"
}

/**
 * Shown when the user opens Assistant from the sidebar or menu before AI is
 * configured or while Assistant is switched off in Settings.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AssistantSetupPrompt(
    assistantOff: Boolean,
    modelProblem: String?,
    onBack: (() -> Unit)?,
    onOpenSettings: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val title = if (assistantOff) "Assistant is turned off" else "Set up AI to use Assistant"
    val body = "The Assistant answers questions about your chats, mail and calendar, and does small jobs for you."
    val problem = if (assistantOff) null else modelProblem?.takeUnless { it == "No model is set." }
    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                colors = androidx.compose.material3.TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                title = {
                    Text(
                        "Assistant",
                        // The size and ground of every other screen's header.
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold),
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    onBack?.let { back ->
                        io.nisfeb.talon.ui.NavIcon(onBack = back)
                    }
                },
            )
        },
    ) { padding ->
        io.nisfeb.talon.ui.NeedsSetup(
            title = title,
            whatItDoes = body,
            buttonLabel = if (assistantOff) "Turn on Assistant" else "Choose a model",
            onButton = onOpenSettings,
            problem = problem?.let { io.nisfeb.talon.util.Problem(it) },
            modifier = Modifier.padding(padding),
        )
    }
}
