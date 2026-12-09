package io.nisfeb.talon.ui.screens
import io.nisfeb.talon.ai.asTap
import io.nisfeb.talon.ai.braveSearch
import io.nisfeb.talon.ai.puttingToOwner
import io.nisfeb.talon.ai.forFeature
import io.nisfeb.talon.ai.loopsCanRun
import io.nisfeb.talon.util.nowMs

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material3.AlertDialog
import io.nisfeb.talon.ui.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import io.nisfeb.talon.ui.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
    data class You(val text: String, val imageCount: Int = 0) : Line
    data class Note(val text: String) : Line
    data class Said(val text: String) : Line
    /** What the answer read, drawn under it: not kept, so a conversation opened again shows text only. */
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
 * Split the flat transcript into exchanges, each starting at a [Line.You].
 * Used to render newest-exchange-first (so the latest answer sits at the
 * top, under the input) while preserving question→log→answer order WITHIN
 * an exchange — a naive reverse of the line list would scramble that.
 * A leading run with no [Line.You] (unusual) becomes its own group.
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
    val contactMap by io.nisfeb.talon.ui.rememberContactMap(db)
    val scope = rememberCoroutineScope()

    val agentClient = remember(aiSettings) { AgentClient(io.nisfeb.talon.ai.AiFeature.Assistant) { aiSettings.state.value.forFeature(io.nisfeb.talon.ai.AiFeature.Assistant) } }

    // Multi-server MCP discovery (built-in ship /mcp + external Streamable HTTP
    // + Desktop local stdio), cached in McpHub with explicit Refresh and
    // per-tool toggles via the in-Assistant Tools Inspector.
    val uiSettings = io.nisfeb.talon.ui.LocalUiSettings.current
    val configuredMcp by (uiSettings?.mcpServers ?: remember { kotlinx.coroutines.flow.MutableStateFlow<List<io.nisfeb.talon.ai.McpServerConfig>>(emptyList()) }).collectAsState()
    var mcpServers by remember { mutableStateOf<List<io.nisfeb.talon.ai.ConnectedMcpServer>>(emptyList()) }
    var mcpTools by remember { mutableStateOf<List<Tool>>(emptyList()) }
    var mcpStatus by remember { mutableStateOf<String?>(null) }
    var mcpRefreshing by remember { mutableStateOf(false) }
    var mcpRefreshTick by remember { mutableStateOf(0) }
    var showMcpInspector by remember { mutableStateOf(false) }
    // The key goes with no cookie, or lattice would take it for the owner;
    // also reused for external HTTP MCP servers.
    val bareHttp = http ?: remember { io.nisfeb.talon.util.createAppHttpClient() }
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
        val allTools = io.nisfeb.talon.ai.McpHub.allTools(connected)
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
    // The time is appended per call rather than baked in, so a
    // conversation that runs past midnight still says today.
    val completer = AgentLoop.Completer { sys, msgs, tools ->
        agentClient.completeWithTools(sys + "\n\n" + io.nisfeb.talon.ai.nowHere(zoneFor(calendarZone)), msgs, tools)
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
    val agentLoop = remember(aiSettings, embedder, repo, contactMap, mcpTools, memory, braveKeyPresent, systemPrompt, mail, calendar, calls, orrery, calendarZone, session, twentyFourHour, http) {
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
                    }.orEmpty() + memory.tools + mcpTools).dedupToolNames(),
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
            // Resuming is an explicit continuation of that topic.
            explicitConv = true
            // Replay the resumed conversation into the transcript so the
            // screen shows which topic you're continuing. Without this the
            // assistant opens blank even though a conversation is active,
            // and "New" (which detaches that topic) looks like it does
            // nothing — there's no visible thread for it to clear.
            if (transcript.isEmpty()) {
                historyDao.forConversation(c.id).forEach { t ->
                    transcript.add(Line.You(t.question))
                    transcript.add(Line.Said(t.answer))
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
        quick: (suspend (List<io.nisfeb.talon.ai.DictationFlow.Earlier>) -> String?)? = null,
    ) {
        val loop = agentLoop ?: return
        val attached = if (asked == null) {
            (session.pendingImages.toList() + images).also { session.pendingImages.clear() }
        } else images
        val rawQ = (asked ?: questionField.text).trim()
        val q = rawQ.ifEmpty { if (attached.isNotEmpty()) io.nisfeb.talon.ui.LOOK_DEFAULT else "" }
        if (q.isEmpty() || busy) return
        if (asked == null) questionField = TextFieldValue("")
        busy = true; error = null; session.allowAll = false
        session.seen.reset()
        transcript.add(Line.You(q, attached.size))
        var finalAnswer = ""
        // What the run did, kept with the turn: the next "(no reply)" is
        // read from the row, not reconstructed from the model's bill.
        val turnLog = StringBuilder()
        // Snapshot the conversation this question belongs to. The run below
        // suspends for seconds-to-minutes, during which the user can select
        // another conversation (or hit New) — re-reading the live state after
        // the run would file this turn into THAT conversation and merge this
        // question's vector into its centroid.
        val gen = convGeneration
        val snapConvId = currentConvId
        var snapConvGid = currentConvGid
        var snapCentroid = currentCentroid
        val snapTurnCount = currentTurnCount
        val snapExplicit = explicitConv
        // A write was let through in this run: a stopped run says it may
        // have done part of it, and keeps the turn rather than the question.
        var wrote = false
        // The host's scope, not this screen's: the run goes on when the
        // screen is left, and its dot says so when it is done.
        // Lazy, so the session holds the run before any of it goes.
        val job = session.scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            val self = coroutineContext[kotlinx.coroutines.Job]
            var qVec: FloatArray? = null
            var continuing = false

            // The turn into history, and the conversation it belongs to.
            suspend fun keep(answer: String) {
                val now = nowMs()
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
                        )
                        convDao.update(updated)
                        updated
                    } else {
                        // The conversation row was trimmed away under us;
                        // recreate it (same gid) so the turn isn't orphaned.
                        val row = AssistantConversationEntity(
                            gid = gid, title = q.take(CONV_TITLE_CHARS).trim(),
                            createdAt = now, updatedAt = now,
                            centroid = packEmbedding(merged), dim = merged.size,
                            turnCount = snapTurnCount + 1,
                        )
                        row.copy(id = convDao.insert(row))
                    }
                } else {
                    val row = AssistantConversationEntity(
                        gid = newGid(),
                        title = q.take(CONV_TITLE_CHARS).trim(),
                        createdAt = now,
                        updatedAt = now,
                        centroid = packEmbedding(vec),
                        dim = vec.size,
                        turnCount = 1,
                    )
                    row.copy(id = convDao.insert(row))
                }
                convDao.trim(CONV_KEEP)

                // Only adopt this run's conversation as the active one if
                // the user hasn't moved on to another since we started.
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
                )
                historyDao.insert(turnEntity)
                historyDao.trim(HISTORY_KEEP)

                // Replicate to the user's other devices. No-op without a
                // synced ship session; embeddings stay local (not pushed).
                runCatching { repo?.settingsSync?.pushAssistantTurn(convEntity, turnEntity) }
            }

            fun putBack() {
                // Restore the question so a network timeout doesn't cost
                // the user their typed text — unless they've started
                // typing something new while the run was in flight.
                if (asked == null && questionField.text.isBlank()) {
                    questionField = TextFieldValue(q, TextRange(q.length))
                }
            }

            runCatching {
                qVec = embedder?.embed(q)
                // Lazily rebuild a synced conversation's centroid. A
                // conversation pulled from another device has no local
                // centroid (embeddings are device-local), so without this
                // every follow-up to it would fork a new topic. Recompute
                // once from its turns, persist, and reuse thereafter.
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
                // Continue the active topic when the user explicitly opened it,
                // when we can't judge (no embedder / no centroid — the
                // heuristic returns false for both, which used to fork on every
                // single question), or when the heuristic says it's on-topic.
                // Otherwise start fresh, which also resets the model's context.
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
                    transcript.add(Line.Said(said))
                    turnLog.append("answered with no agent loop, ${said.length} chars\n")
                } else loop.run(
                    // What memory recalls of it goes before it for this turn
                    // alone: not shown, not kept, not replayed.
                    question = memory.ask(q),
                    priorTurns = priorTurns,
                    images = attached,
                    confirm = { call, tool ->
                        if (session.allowAll && call.name in io.nisfeb.talon.ai.ALLOW_ALL_TOOLS) {
                            transcript.add(Line.Note("✓ ${describe(call, contactMap, calendar)} (allowed with Allow all)"))
                            wrote = true
                            true
                        } else {
                            val gate = CompletableDeferred<Boolean>()
                            val desc = describe(call, contactMap, calendar)
                            pending = Pending(call, tool, gate)
                            session.pendingVoice.value = io.nisfeb.talon.ui.VoicePendingAction(call.id, desc)
                            // It cannot go on without the owner: say so.
                            session.tell()
                            val ok = gate.await()
                            pending = null
                            session.pendingVoice.value = null
                            if (ok) wrote = true
                            ok
                        }
                    },
                    onEvent = { ev ->
                        if (ev is AgentLoop.Event.Answer) finalAnswer = ev.text
                        transcript.add(ev.toLine())
                        turnLog.append(ev.toLogLine()).append('\n')
                    },
                )
            }.onSuccess {
                session.seen.card(zoneFor(calendarZone), { contactMap.displayName(it) }, twentyFourHour)
                    .takeUnless { it.isEmpty }?.let { transcript.add(Line.Card(it)) }
                // Persist uncancellably: by here any confirmed write has
                // already executed on the ship, so letting a navigation-away
                // cancel us would lose the record of what the assistant did
                // (the ship-side effect persists regardless). Out of the
                // runCatching, so a Stop during it cannot keep the turn twice.
                withContext(NonCancellable) { keep(finalAnswer.ifBlank { "(no reply)" }) }
                onFinished?.invoke(io.nisfeb.talon.ui.VoiceTurnOutcome.Answer(finalAnswer))
            }.onFailure {
                if (it is CancellationException) {
                    // Not Stop: the host is going, and the run with it.
                    if (session.stopped !== self) throw it
                    withContext(NonCancellable) {
                        if (wrote) {
                            transcript.add(Line.Said(STOPPED_AFTER_WRITE))
                            turnLog.append("stopped by the owner\n")
                            keep(STOPPED_AFTER_WRITE)
                        } else {
                            transcript.add(Line.Said("Stopped."))
                            putBack()
                        }
                    }
                    onFinished?.invoke(io.nisfeb.talon.ui.VoiceTurnOutcome.Error("Stopped."))
                    return@onFailure
                }
                val prob = io.nisfeb.talon.ai.modelProblem("Couldn't complete", it)
                error = prob
                // B2-15: after a write the turn is kept, as a Stop keeps it;
                // the question put back would be sent again and done twice.
                if (wrote) {
                    transcript.add(Line.Said(FAILED_AFTER_WRITE))
                    turnLog.append("failed: ${it.message}\n")
                    withContext(NonCancellable) { keep(FAILED_AFTER_WRITE) }
                } else {
                    putBack()
                }
                onFinished?.invoke(io.nisfeb.talon.ui.VoiceTurnOutcome.Error(prob.line))
            }
            // Stop has freed the box already, and a newer run may hold it.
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

    // Load a past conversation into the active transcript — replaces the
    // old inline-expand. Restores the topic context (id/gid/centroid/turns)
    // so a follow-up continues it instead of forking, and replays its turns.
    fun selectConversation(c: AssistantConversationEntity) {
        convGeneration += 1
        currentConvId = c.id
        currentConvGid = c.gid.ifBlank { null }
        currentCentroid = if (c.dim > 0) unpackEmbedding(c.centroid, c.dim) else null
        currentTurnCount = c.turnCount
        // Picking a conversation means "continue this one".
        explicitConv = true
        error = null
        session.clear()
        scope.launch {
            val turns = historyDao.forConversation(c.id)
            // Guard the async replay: a second select (or a New) while this
            // DB read was in flight has already re-pointed currentConvId and
            // cleared the transcript — appending now would splice this topic's
            // turns onto the newer one. Bail if we've been superseded.
            if (currentConvId != c.id) return@launch
            turns.forEach { t ->
                transcript.add(Line.You(t.question))
                transcript.add(Line.Said(t.answer))
            }
        }
        mobileShowSidebar = false
    }

    val jobsEnabled = isLoopsSupported && aiState.loopsCanRun()
    val settingsSync = repo?.settingsSync

    BoxWithConstraints(modifier.fillMaxSize()) {
        val expanded = forceExpanded || maxWidth >= ExpandedThreshold

        // Detail pane: transcript + composer. Beside the sidebar when the
        // window is wide; stacked when narrow, where the top-bar menu opens
        // the sidebar (flips `mobileShowSidebar`).
        val transcriptPane: @Composable () -> Unit = {
            Scaffold(
                modifier = Modifier.fillMaxSize(),
                topBar = {
                    TopAppBar(
                        title = { Text("Assistant") },
                        navigationIcon = {
                            onBack?.let { back ->
                                io.nisfeb.talon.ui.NavIcon(onBack = back)
                            }
                        },
                        actions = {
                            // Narrow screens stack the panes — this opens the
                            // conversations/jobs sidebar. Hidden when wide,
                            // where the sidebar is always on-screen.
                            if (!expanded) {
                                io.nisfeb.talon.ui.IconButton(tip = "Conversations", onClick = { mobileShowSidebar = true }) {
                                    Icon(Icons.Filled.Menu, contentDescription = "Conversations")
                                }
                            }
                        },
                    )
                },
            ) { padding ->
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding)
                        .padding(16.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
            // Clickable MCP Tools status bar — opens the Tools & MCP Inspector
            // (with per-tool toggles, resources/prompts, and Refresh).
            mcpStatus?.let { status ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showMcpInspector = true }
                        .padding(vertical = 2.dp),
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
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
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
                    onRunPrompt = { srv, prompt ->
                        showMcpInspector = false
                        val conn = srv.connection ?: return@McpToolsInspectorDialog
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
                    },
                    onDismiss = { showMcpInspector = false },
                )
            }

            val ready = agentLoop != null
            // Dictation inserts at the caret without wiping existing text
            // (same DictationDraft contract as ChatComposer). Auto-submits
            // only when launched specifically via listenOnOpen on an empty box.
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
            // One listen per opening: the flag is consumed the first time
            // the loop is ready, so a recomposition does not listen twice.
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
            OutlinedTextField(
                value = questionField,
                onValueChange = { typed ->
                    if (typed.text != questionField.text && dictState.active) {
                        dictating?.let { d ->
                            d.edited(typed.text)?.also { dictating = it } ?: cancelDictation()
                        }
                    }
                    questionField = typed
                },
                modifier = Modifier.fillMaxWidth().focusRequester(fieldFocus),
                label = { Text("Ask or tell your assistant…") },
                enabled = ready && !busy,
                trailingIcon = if (dictation != null && io.nisfeb.talon.ui.isDictationSupported) {
                    {
                        val listening = dictating != null && dictState is io.nisfeb.talon.ui.DictationState.Listening
                        io.nisfeb.talon.ui.IconButton(
                            tip = if (listening) "Stop dictation" else "Speak to your assistant",
                            onClick = { toggleDictate() },
                            enabled = ready && !busy && (dictating != null || !dictState.active),
                        ) {
                            androidx.compose.material3.Icon(
                                if (listening) TalonIcons.Stop else TalonIcons.Mic,
                                contentDescription = if (listening) "Stop dictation" else "Speak to your assistant",
                                tint = if (listening) MaterialTheme.colorScheme.error
                                else if (dictating != null) MaterialTheme.colorScheme.primary
                                else androidx.compose.material3.LocalContentColor.current,
                            )
                        }
                    }
                } else null,
                keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSend = { submit() }),
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = ImeAction.Send),
            )

            // @p suggestions for the word the caret is in. Tapping inserts
            // the ship at the trigger and moves the caret past it.
            val mention = detectMentionQuery(questionField.text, questionField.selection.start)
            val suggestions = mention?.let { (q, _) -> suggestionsFor(q, contactMap, allShips) }.orEmpty()
            if (ready && !busy && mention != null && suggestions.isNotEmpty()) {
                val triggerStart = mention.second
                MentionPicker(
                    suggestions = suggestions,
                    onPick = { ship ->
                        val text = questionField.text
                        val caret = questionField.selection.start.coerceIn(0, text.length)
                        val before = text.substring(0, triggerStart)
                        val after = text.substring(caret)
                        val inserted = "$ship "
                        questionField = TextFieldValue(
                            text = before + inserted + after,
                            selection = TextRange(before.length + inserted.length),
                        )
                    },
                )
            }

            val speech = io.nisfeb.talon.ui.LocalSpeech.current?.takeIf { it.available }
            val speechSpeaking by (speech?.speaking ?: remember { kotlinx.coroutines.flow.MutableStateFlow(false) }).collectAsState()
            val glasses = io.nisfeb.talon.ui.LocalGlassesCamera.current?.takeIf { it.available }
            val pickImage = io.nisfeb.talon.util.rememberImagePicker()
            var capturingGlasses by remember { mutableStateOf(false) }

            // Cross-platform hands-free voice loop (never speaks unasked).
            val quietNow = io.nisfeb.talon.ui.rememberQuietNow()
            val voicePrefs = remember {
                object : io.nisfeb.talon.ui.VoicePrefs {
                    override val confirmBeforeSend: Boolean = false
                    override var voiceSpeed: Float = 1.0f
                }
            }
            val voiceLoop = remember(dictation, speech, glasses, session) {
                if (dictation != null && speech != null) {
                    io.nisfeb.talon.ui.AssistantVoiceLoop(
                        desk = object : io.nisfeb.talon.ui.AssistantVoiceDesk {
                            override suspend fun ask(
                                text: String,
                                images: List<io.nisfeb.talon.ai.AgentImage>,
                            ): io.nisfeb.talon.ui.VoiceTurnOutcome {
                                val done = CompletableDeferred<io.nisfeb.talon.ui.VoiceTurnOutcome>()
                                submit(asked = text, images = images, onFinished = { done.complete(it) })
                                return done.await()
                            }
                            override val pending = session.pendingVoice
                            override fun answerPending(allow: Boolean) {
                                pending?.gate?.complete(allow)
                            }
                        },
                        speech = speech,
                        dictation = dictation,
                        prefs = voicePrefs,
                        scope = session.scope,
                        night = quietNow,
                        glasses = glasses,
                    )
                } else null
            }
            val voiceRunning by (voiceLoop?.running ?: remember { kotlinx.coroutines.flow.MutableStateFlow(false) }).collectAsState()
            val voiceDoing by (voiceLoop?.doing ?: remember { kotlinx.coroutines.flow.MutableStateFlow(io.nisfeb.talon.ui.VoiceDoing.Idle) }).collectAsState()
            val voiceHeard by (voiceLoop?.heard ?: remember { kotlinx.coroutines.flow.MutableStateFlow("") }).collectAsState()
            val headsetTaps = io.nisfeb.talon.ui.rememberHeadsetTaps(voiceRunning)
            io.nisfeb.talon.ui.rememberHandsFreeBackground(voiceRunning)
            LaunchedEffect(headsetTaps, voiceLoop) {
                headsetTaps?.collect { voiceLoop?.tap() }
            }
            DisposableEffect(voiceLoop) {
                onDispose { voiceLoop?.quiet() }
            }

            if (session.pendingImages.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    session.pendingImages.forEachIndexed { idx, img ->
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = MaterialTheme.colorScheme.secondaryContainer,
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(
                                    TalonIcons.Image,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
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

            if (voiceRunning) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.primaryContainer,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        val label = when (voiceDoing) {
                            io.nisfeb.talon.ui.VoiceDoing.Listening -> if (voiceHeard.isBlank()) "Voice: Listening…" else "Voice: $voiceHeard"
                            io.nisfeb.talon.ui.VoiceDoing.Waiting -> "Voice: Thinking…"
                            io.nisfeb.talon.ui.VoiceDoing.Speaking -> "Voice: Speaking…"
                            io.nisfeb.talon.ui.VoiceDoing.Idle -> "Voice active"
                        }
                        Text(
                            label,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = { voiceLoop?.quiet() }) { Text("End voice") }
                    }
                }
            }

            if (!ready) {
                Text(
                    "The assistant needs an active Groundwire node session to run. Sign in and try again.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            } else {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Button(
                        onClick = { submit() },
                        enabled = !busy && (questionField.text.isNotBlank() || session.pendingImages.isNotEmpty()),
                    ) {
                        Text(if (busy) "Working…" else "Send")
                    }
                    // Attach picture from gallery / file picker.
                    io.nisfeb.talon.ui.IconButton(
                        tip = "Attach picture",
                        enabled = !busy,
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
                        Icon(TalonIcons.Image, contentDescription = "Attach picture")
                    }
                    // Capture picture from Ray-Ban Meta glasses (Android with Meta AI installed).
                    if (glasses != null) {
                        io.nisfeb.talon.ui.IconButton(
                            tip = "Take picture on Meta glasses",
                            enabled = !busy && !capturingGlasses,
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
                    // Cross-platform hands-free voice conversation (Android, Desktop, iOS).
                    if (voiceLoop != null && !busy) {
                        OutlinedButton(onClick = { voiceLoop.tap() }) {
                            Text(if (voiceRunning) "Stop voice" else "Voice")
                        }
                    }
                    // The day as Archie opens it, in a conversation of its own.
                    if (!busy) OutlinedButton(onClick = { briefMe() }) { Text(BRIEF_ME) }
                    // A stalled model call held the run for minutes a step.
                    if (busy) OutlinedButton(onClick = { session.stop() }) { Text("Stop") }
                }
            }

            if (busy && pending == null) CircularProgressIndicator()

            error?.let {
                io.nisfeb.talon.ui.ProblemLine(it)
                if (onTopUp != null && io.nisfeb.talon.ui.isArmillaryPurchaseSupported && io.nisfeb.talon.ai.isOutOfCredit(it.line)) {
                    TextButton(onClick = { error = null; onTopUp() }) { Text("Top up") }
                }
            }

            // The write-confirmation card — the Phase 2 trust boundary.
            pending?.let { p ->
                ConfirmCard(
                    summary = describe(p.call, contactMap, calendar),
                    onAllow = { p.gate.complete(true) },
                    onAllowAll = if (!p.tool.destructive && p.call.name in io.nisfeb.talon.ai.ALLOW_ALL_TOOLS) {
                        { session.allowAll = true; p.gate.complete(true) }
                    } else null,
                    onDeny = { p.gate.complete(false) },
                )
            }

            // SelectionContainer makes the whole transcript (questions,
            // tool log, answers) highlightable + copyable — MarkdownText and
            // the Text lines all participate. Consecutive Note (agent-log)
            // lines are batched into a constrained, independently-scrollable
            // box so a long tool log doesn't push the answer below the fold.
            SelectionContainer {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    // Newest exchange first, so the latest answer sits at the
                    // top (right under the input) instead of below the
                    // resumed conversation's text. Lines stay in
                    // question→log→answer order within each exchange.
                    val exchanges = toExchanges(transcript).asReversed()
                    exchanges.forEachIndexed { idx, lines ->
                        if (idx > 0) HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                        var i = 0
                        while (i < lines.size) {
                            when (val line = lines[i]) {
                                is Line.You -> {
                                    val prefix = if (line.imageCount > 0) {
                                        val tag = if (line.imageCount == 1) "[photo]" else "[${line.imageCount} photos]"
                                        "You $tag: ${line.text}"
                                    } else {
                                        "You: ${line.text}"
                                    }
                                    Text(
                                        prefix,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                    i++
                                }
                                is Line.Said -> {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.Top,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Box(modifier = Modifier.weight(1f)) {
                                            MarkdownText(line.text)
                                        }
                                        if (speech != null) {
                                            androidx.compose.foundation.text.selection.DisableSelection {
                                                io.nisfeb.talon.ui.IconButton(
                                                    tip = if (speechSpeaking) "Stop reading" else "Read aloud",
                                                    onClick = {
                                                        if (speechSpeaking) speech.stop()
                                                        else speech.speak(io.nisfeb.talon.ui.speechText(line.text, codeSaid = true))
                                                    },
                                                    modifier = Modifier.size(32.dp),
                                                ) {
                                                    Icon(
                                                        if (speechSpeaking) TalonIcons.Stop else TalonIcons.VolumeUp,
                                                        contentDescription = if (speechSpeaking) "Stop reading" else "Read aloud",
                                                        modifier = Modifier.size(18.dp),
                                                    )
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
                                    androidx.compose.foundation.text.selection.DisableSelection {
                                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) { io.nisfeb.talon.ui.AnswerCard(line.card, openCard) }
                                    }
                                    i++
                                }
                                is Line.Note -> {
                                    val logLines = ArrayList<String>()
                                    while (i < lines.size && lines[i] is Line.Note) {
                                        logLines.add((lines[i] as Line.Note).text)
                                        i++
                                    }
                                    AgentLog(logLines)
                                }
                            }
                        }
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
                    onNewConversation = { newConversation() },
                    onClearAll = {
                        scope.launch {
                            historyDao.clearAll(); convDao.clearAll()
                            // Clearing is explicit user intent → forget on
                            // the ship too, so it doesn't sync back / linger
                            // on other devices. (Auto-trim stays local.)
                            runCatching { repo?.settingsSync?.clearAssistantHistoryOnShip() }
                        }
                        newConversation()
                    },
                    onCloseSidebar = { mobileShowSidebar = false },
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
 * it shows a back affordance ([onCloseSidebar]) to return to the transcript.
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
    onNewConversation: () -> Unit,
    onClearAll: () -> Unit,
    onCloseSidebar: () -> Unit,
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
                if (!expanded) {
                    io.nisfeb.talon.ui.NavIcon(onBack = onCloseSidebar, backLabel = "Back to assistant")
                }
                Text(
                    "Assistant",
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(start = 8.dp),
                )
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
                    onNew = onNewConversation,
                    onClearAll = onClearAll,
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
    onNew: () -> Unit,
    onClearAll: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // Clearing wipes every conversation locally AND on the ship, with no
    // undo — gate it behind a confirmation.
    var confirmClear by remember { mutableStateOf(false) }
    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Delete all conversations?") },
            text = { Text("This also removes them from your Groundwire node.") },
            confirmButton = {
                io.nisfeb.talon.ui.DestructiveTextButton(onClick = {
                    confirmClear = false
                    onClearAll()
                }) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) { Text("Cancel") }
            },
        )
    }
    Column(modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = onNew) { Text("New conversation") }
            if (conversations.isNotEmpty()) {
                TextButton(onClick = { confirmClear = true }) { Text("Clear all") }
            }
        }
        if (conversations.isEmpty()) {
            Text(
                "No conversations yet.",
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
                items(conversations, key = { it.id }) { conv ->
                    ConversationRow(
                        conversation = conv,
                        nowMs = now,
                        selected = conv.id == currentConvId,
                        onClick = { onSelect(conv) },
                    )
                }
            }
        }
    }
}

/**
 * The agent's running log (thinking + tool calls) for one turn, in a
 * height-capped, independently-scrollable box so a long tool transcript
 * doesn't push the answer below the fold. Auto-scrolls to the latest line
 * as the run progresses.
 */
@Composable
private fun AgentLog(lines: List<String>) {
    val scroll = rememberScrollState()
    LaunchedEffect(lines.size) { scroll.scrollTo(scroll.maxValue) }
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(8.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .heightIn(max = 160.dp)
                .verticalScroll(scroll)
                .padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            lines.forEach { line ->
                Text(
                    line,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontFamily = FontFamily.Monospace,
                )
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
) {
    Card(
        modifier = Modifier.fillMaxWidth().clickable { onClick() },
        colors = if (selected) {
            CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
        } else {
            CardDefaults.cardColors()
        },
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    shortRelativeTime(conversation.updatedAt, nowMs),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    "${conversation.turnCount} ${if (conversation.turnCount == 1) "turn" else "turns"}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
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
                Text(outcome, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

@Composable
private fun ConfirmCard(summary: String, onAllow: () -> Unit, onAllowAll: (() -> Unit)?, onDeny: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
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

/** One line of the turn's kept log, sized and timed where the line is a tool. */
internal fun AgentLoop.Event.toLogLine(): String = when (this) {
    is AgentLoop.Event.Thinking -> "thinking: ${text.take(200)}"
    is AgentLoop.Event.ToolStarted -> "→ ${call.name}${if (write) " (write)" else ""} args ${call.args.toString().length} chars"
    is AgentLoop.Event.ToolFinished -> "✓ ${call.name} ${ms}ms, result ${result.length} chars" +
        if (result.startsWith("Error:")) ": ${result.take(200)}" else ""
    is AgentLoop.Event.Declined -> "✗ declined ${call.name}"
    is AgentLoop.Event.Answer -> "answer ${text.length} chars"
}

private fun AgentLoop.Event.toLine(): Line = when (this) {
    is AgentLoop.Event.Thinking -> Line.Note("💭 $text")
    is AgentLoop.Event.ToolStarted -> Line.Note("→ ${call.name}${if (write) " (needs confirmation)" else ""}")
    is AgentLoop.Event.ToolFinished -> Line.Note("✓ ${call.name}")
    is AgentLoop.Event.Declined -> Line.Note("✗ declined ${call.name}")
    is AgentLoop.Event.Answer -> Line.Said(text)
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
