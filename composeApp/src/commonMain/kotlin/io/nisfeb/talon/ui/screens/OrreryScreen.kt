package io.nisfeb.talon.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import io.nisfeb.talon.ui.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.nisfeb.talon.orrery.CompactAction
import io.nisfeb.talon.orrery.LeaveBy
import io.nisfeb.talon.orrery.ORRERY_KINDS
import io.nisfeb.talon.orrery.OrreryAction
import io.nisfeb.talon.orrery.OrreryItem
import io.nisfeb.talon.orrery.OrreryQueryResult
import io.nisfeb.talon.orrery.OrreryRepo
import io.nisfeb.talon.orrery.OrreryText
import io.nisfeb.talon.orrery.PROACTIVE_VERSION
import io.nisfeb.talon.orrery.PauseState
import io.nisfeb.talon.orrery.PrepDossier
import io.nisfeb.talon.orrery.Upcoming
import io.nisfeb.talon.orrery.browse
import io.nisfeb.talon.orrery.comingUp
import io.nisfeb.talon.orrery.dependsOn
import io.nisfeb.talon.orrery.displayRef
import io.nisfeb.talon.orrery.groupByKind
import io.nisfeb.talon.orrery.isUpcomingSituation
import io.nisfeb.talon.orrery.isWaiting
import io.nisfeb.talon.orrery.leaveByOf
import io.nisfeb.talon.orrery.matchesSphere
import io.nisfeb.talon.orrery.orreryItems
import io.nisfeb.talon.orrery.pauseStatusLine
import io.nisfeb.talon.ui.PlatformBackHandler
import io.nisfeb.talon.ui.mapsSearchUri
import io.nisfeb.talon.util.formatClock
import io.nisfeb.talon.util.formatWeekdayMonthDay
import io.nisfeb.talon.util.nowMs
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

enum class OrreryTab(val label: String) { ACTIONS("Actions"), COMING_UP("Coming up"), BROWSE("Browse") }

/**
 * The Orrery section, wired to the ship: what orrery proposes, what is
 * coming up, and everything it knows. Both shells show this one.
 */
@Composable
fun OrreryRepoScreen(
    orreryRepo: OrreryRepo,
    actions: List<OrreryAction>,
    twentyFourHour: Boolean,
    onBack: () -> Unit,
    onOpenAction: (OrreryAction) -> Unit,
    modifier: Modifier = Modifier,
    /** Whether Orrery is switched on in Settings. False shows a setup prompt without contacting the ship. */
    orreryEnabled: Boolean = true,
    /** Opens Settings on the Orrery/Assistant tab so the user can enable Orrery. */
    onOpenSettings: (() -> Unit)? = null,
    /** Opens Settings → Apps so the user can install Orrery on their ship. */
    onOpenApps: (() -> Unit)? = null,
    openItem: String? = null,
    onOpenedItem: () -> Unit = {},
    /** If set, tapping Back from the root [openItem] returns to the caller (e.g. Evening Review) instead of Orrery's tabs. */
    onBackFromOpenItem: (() -> Unit)? = null,
    /** The calendar the evening review organizes, and the way to it; the entry shows on orrery 130 or later. */
    calendar: io.nisfeb.talon.calendar.CalendarRepo? = null,
    onEveningReview: (() -> Unit)? = null,
) {
    val availability by orreryRepo.availability.collectAsState()
    when {
        !orreryEnabled -> {
            OrrerySetupScreen(
                onBack = onBack,
                title = "Orrery isn't enabled yet",
                body = "Orrery is a private notebook kept on your Groundwire node that tracks actions, upcoming events, and context across your chats, mail, and calendar. Turn it on in Settings to get started.",
                actionLabel = onOpenSettings?.let { "Open Orrery settings" },
                onAction = onOpenSettings,
                modifier = modifier,
            )
            return
        }
        availability == io.nisfeb.talon.orrery.OrreryAvailability.MISSING -> {
            OrrerySetupScreen(
                onBack = onBack,
                title = "Orrery isn't installed on your Groundwire node",
                body = "Install Orrery from Settings → Apps to use it here.",
                actionLabel = onOpenApps?.let { "Open Apps settings" },
                onAction = onOpenApps,
                modifier = modifier,
            )
            return
        }
        availability == io.nisfeb.talon.orrery.OrreryAvailability.SIGNED_OUT -> {
            OrrerySetupScreen(
                onBack = onBack,
                title = "Signed out of your Groundwire node",
                body = "Sign in to your Groundwire node to use Orrery.",
                actionLabel = null,
                onAction = null,
                modifier = modifier,
            )
            return
        }
    }
    val told by orreryRepo.told.collectAsState()
    val failed by orreryRepo.failed.collectAsState()
    val answerProblem by orreryRepo.answerProblem.collectAsState()
    val error by orreryRepo.error.collectAsState()
    val generator by orreryRepo.generator.collectAsState()
    val on by orreryRepo.enabled.collectAsState()
    val version by orreryRepo.version.collectAsState()
    val pause by orreryRepo.pause.collectAsState()
    val proactive = (version ?: 0) >= PROACTIVE_VERSION
    val store = orreryRepo.view
    OrreryScreen(
        onBack = onBack,
        view = store.view.collectAsState().value,
        refreshing = store.refreshing.collectAsState().value,
        problem = store.problem.collectAsState().value,
        onOpen = store::open,
        onRefreshActions = { orreryRepo.opened() },
        onLeave = { orreryRepo.toldSeen() },
        modifier = modifier,
        openItem = openItem,
        onOpenedItem = onOpenedItem,
        onBackFromOpenItem = onBackFromOpenItem,
        turnOn = if (on) null else orreryRepo::ensureEnabled,
        setUpAgain = orreryRepo::setUpAgain,
        eveningReview = if (calendar != null && onEveningReview != null && (version ?: 0) >= io.nisfeb.talon.orrery.EVENING_VERSION) {
            { EveningReviewEntry(calendar, onEveningReview) }
        } else null,
        loadPrep = if (proactive) orreryRepo::prep else null,
        onSearch = if (proactive) { q, kind, sphere -> orreryRepo.query(q, kind, sphere, limit = 50) } else null,
        openActions = actions,
        onOpenAction = onOpenAction,
        twentyFourHour = twentyFourHour,
        pause = if (proactive) pause else null,
        onRefreshPause = if (proactive) ({ orreryRepo.refreshPause(); Unit }) else null,
        onPause = if (proactive) orreryRepo::pauseFor else null,
        onResume = if (proactive) orreryRepo::resumeProactive else null,
    ) {
        OrreryActionsScreen(
            actions = actions,
            onBack = onBack,
            told = told,
            failed = failed,
            onDecide = { a, status, why -> orreryRepo.answer(a.id, status, why) },
            problem = answerProblem ?: error,
            generator = generator?.let {
                io.nisfeb.talon.orrery.generatorLine(it, nowMs(), kotlinx.datetime.TimeZone.currentSystemDefault())
            },
            twentyFourHour = twentyFourHour,
            header = false,
            marks = (version ?: 0) >= io.nisfeb.talon.orrery.MARKS_VERSION,
            onSnooze = { orreryRepo.mark(it.id, snoozeMinutes = io.nisfeb.talon.orrery.SNOOZE_MINUTES) },
            onPriority = { a, high -> orreryRepo.mark(a.id, high = high) },
            onOpen = onOpenAction,
        )
    }
}

/**
 * Orrery: Actions, Coming up and Browse, and one thing opened from any of
 * them. It shows [view] as it is, kept from the last answer, while
 * [onOpen] asks the ship again behind it ([io.nisfeb.talon.orrery.OrreryViewStore]).
 * [openItem] (a leave alert's thing) opens on arrival, under Coming up,
 * and [onOpenedItem] says it was taken.
 */
@Composable
fun OrreryScreen(
    onBack: () -> Unit,
    /** Orrery's state and the leave plan, as last answered; null before any answer. */
    view: io.nisfeb.talon.orrery.OrreryView?,
    refreshing: Boolean,
    /** Why the last ask got nothing. */
    problem: Throwable?,
    /** Opened (false) or Refresh (true): ask the ship if it is due. */
    onOpen: (Boolean) -> Unit,
    /** Read on entering the section, and on Refresh. */
    onRefreshActions: suspend () -> Unit,
    /** The section is left: what Orrery said to the last Tell has been seen. */
    onLeave: () -> Unit = {},
    modifier: Modifier = Modifier,
    openItem: String? = null,
    onOpenedItem: () -> Unit = {},
    /** If non-null, Back from the top-level opened item returns directly to its caller (e.g. Evening Review). */
    onBackFromOpenItem: (() -> Unit)? = null,
    /** Non-null where Orrery is not on for this install (no key of its own):
     *  the screen offers to turn it on, as Settings does, rather than
     *  failing to read with "This install has no orrery key yet." */
    turnOn: (suspend () -> Result<Unit>)? = null,
    /** A new key for this device, offered where the ship refused the one it has. */
    setUpAgain: (suspend () -> Result<Unit>)? = null,
    /** The evening review's way in, above the tabs; null where orrery is older than 130. */
    eveningReview: (@Composable () -> Unit)? = null,
    /** Pre-meeting dossier loader for upcoming situations (orrery 157); null on older ships. */
    loadPrep: (suspend (String) -> Result<PrepDossier?>)? = null,
    /** Server-side Browse search (orrery 157, GET /api/query); null falls back to local filter. */
    onSearch: (suspend (q: String, kind: String?, sphere: String?) -> Result<OrreryQueryResult>)? = null,
    /** Currently open actions, used to resolve waiting prerequisites and open action detail dialogs. */
    openActions: List<OrreryAction> = emptyList(),
    /** Open one action from Browse search or a prep dossier. */
    onOpenAction: ((OrreryAction) -> Unit)? = null,
    /** The owner's clock, from the 12 or 24 hour setting. */
    twentyFourHour: Boolean = false,
    /** Proactive pause state (orrery 157), shared with Settings. */
    pause: PauseState? = null,
    /** Refresh proactive pause state on enter/refresh (orrery 157). */
    onRefreshPause: (suspend () -> Unit)? = null,
    /** Pause proactive work for N hours (orrery 157, POST /api/pause {"hours": N}). */
    onPause: (suspend (Int) -> Result<PauseState>)? = null,
    /** Resume proactive work immediately (orrery 157, POST /api/pause {"paused": false}). */
    onResume: (suspend () -> Result<PauseState>)? = null,
    actionsTab: @Composable () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var tab by rememberSaveable { mutableStateOf(OrreryTab.ACTIONS) }
    val state = view?.state
    val plan = remember(view?.plan) { leaveByOf(view?.plan) }
    // Things opened one from another; back goes to the one before.
    var stack by remember { mutableStateOf(listOf<String>()) }
    var refreshSeq by remember { mutableStateOf(0) }
    // Bodies returned by server-side Browse search that may not be in the cached brief state.
    var searchedById by remember { mutableStateOf<Map<String, OrreryItem>>(emptyMap()) }
    var pauseMenu by remember { mutableStateOf(false) }
    var pauseBusy by remember { mutableStateOf(false) }
    var pauseProblem by remember { mutableStateOf<String?>(null) }
    val clock by produceState(nowMs()) {
        while (true) { delay(60_000L); value = nowMs() }
    }
    // Once for the section, not each time the Actions tab comes back:
    // its body re-read on every tab switch, and leaving it for Coming up
    // counted what Orrery said as seen.
    LaunchedEffect(Unit) {
        onOpen(false)
        runCatching { onRefreshActions() }
    }
    LaunchedEffect(onRefreshPause) {
        if (onRefreshPause != null) runCatching { onRefreshPause() }
    }
    DisposableEffect(Unit) { onDispose { onLeave() } }
    LaunchedEffect(openItem) {
        if (openItem != null) {
            tab = OrreryTab.COMING_UP
            stack = listOf(openItem)
            onOpenedItem()
        }
    }
    val items = remember(state) { state?.let(::orreryItems).orEmpty() }
    val byId = remember(items, searchedById) { searchedById + items.associateBy { it.id } }
    val me = (state?.get("me") as? JsonPrimitive)?.contentOrNull
    val pauseLine = remember(pause, clock, twentyFourHour) {
        pauseStatusLine(pause, clock, TimeZone.currentSystemDefault(), twentyFourHour)
    }
    fun back() {
        if (stack.size == 1 && onBackFromOpenItem != null) {
            stack = emptyList()
            onBackFromOpenItem()
        } else {
            stack = stack.dropLast(1)
        }
    }
    PlatformBackHandler(enabled = stack.isNotEmpty()) { back() }

    Column(modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            // On a thing, back to where it was opened from: the shell's
            // menu button would open the drawer instead.
            if (stack.isNotEmpty()) {
                io.nisfeb.talon.ui.IconButton(tip = "Back", onClick = ::back) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                }
            } else {
                io.nisfeb.talon.ui.NavIcon(onBack = onBack)
            }
            Text(
                "Orrery",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 4.dp).weight(1f),
            )
            if (stack.isEmpty() && onPause != null && pauseLine == null) {
                Box {
                    io.nisfeb.talon.ui.TextButton(enabled = !pauseBusy, onClick = { pauseMenu = true }) {
                        Text(if (pauseBusy) "Pausing…" else "Pause")
                    }
                    DropdownMenu(expanded = pauseMenu, onDismissRequest = { pauseMenu = false }) {
                        for (hours in listOf(2, 8)) {
                            DropdownMenuItem(
                                text = { Text("Pause $hours hours") },
                                onClick = {
                                    pauseMenu = false
                                    pauseBusy = true
                                    pauseProblem = null
                                    scope.launch {
                                        onPause(hours).onFailure { pauseProblem = io.nisfeb.talon.orrery.readProblemSentence(it) }
                                        pauseBusy = false
                                    }
                                },
                            )
                        }
                    }
                }
            }
            if (refreshing) {
                CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.padding(12.dp).size(20.dp))
            } else {
                io.nisfeb.talon.ui.IconButton(tip = "Refresh", onClick = {
                    refreshSeq++
                    scope.launch {
                        runCatching { onRefreshActions() }
                        onRefreshPause?.let { runCatching { it() } }
                    }
                    onOpen(true)
                }) {
                    Icon(Icons.Filled.Refresh, contentDescription = "Refresh")
                }
            }
        }
        if (stack.isEmpty() && pauseLine != null) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
            ) {
                Row(
                    Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(pauseLine, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(
                            "Briefs, nudges and generator passes are held. Readers stay on.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (onResume != null) {
                        io.nisfeb.talon.ui.TextButton(
                            enabled = !pauseBusy,
                            onClick = {
                                pauseBusy = true
                                pauseProblem = null
                                scope.launch {
                                    onResume().onFailure { pauseProblem = io.nisfeb.talon.orrery.readProblemSentence(it) }
                                    pauseBusy = false
                                }
                            },
                        ) { Text(if (pauseBusy) "Resuming…" else "Resume") }
                    }
                }
            }
        }
        pauseProblem?.let {
            Text(
                it,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }
        if (stack.isEmpty()) eveningReview?.let { Box(Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) { it() } }
        io.nisfeb.talon.ui.AdaptiveTabRow(
            labels = OrreryTab.entries.map { it.label },
            selected = tab.ordinal,
            onSelect = { tab = OrreryTab.entries[it]; stack = emptyList() },
        )
        // Kept data on show and the last ask failed: say why, and how old it is.
        if (problem != null && view != null && tab != OrreryTab.ACTIONS) {
            Text(
                "${io.nisfeb.talon.orrery.readProblemLine(problem).trimEnd('.')}; this is as of ${formatClock(view.atMs)}.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }
        if (problem != null && setUpAgain != null && tab != OrreryTab.ACTIONS && io.nisfeb.talon.orrery.isKeyRefused(problem)) {
            SetUpAgain(setUpAgain) { onOpen(true) }
        }
        val open = stack.lastOrNull()
        when {
            open != null -> ItemPage(
                item = byId[open],
                loaded = state != null,
                byId = byId,
                me = me,
                plan = plan,
                loadPrep = loadPrep,
                openActions = openActions,
                onOpenAction = onOpenAction,
                twentyFourHour = twentyFourHour,
                refreshSeq = refreshSeq,
                onOpen = { stack = stack + it },
            )
            tab == OrreryTab.ACTIONS -> actionsTab()
            state == null && turnOn != null -> NotOnHere(turnOn) { onOpen(true) }
            state == null -> Text(
                problem?.let { io.nisfeb.talon.orrery.readProblemSentence(it) } ?: "Looking…",
                style = MaterialTheme.typography.bodySmall,
                color = if (problem != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(16.dp),
            )
            tab == OrreryTab.COMING_UP -> ComingUpList(comingUp(items, clock), plan) { stack = listOf(it) }
            else -> BrowseList(
                items = items,
                openActions = openActions,
                onSearch = onSearch,
                onSearchItems = { hits -> if (hits.isNotEmpty()) searchedById = searchedById + hits.associateBy { it.id } },
                onOpenAction = onOpenAction,
                twentyFourHour = twentyFourHour,
                onOpen = { stack = listOf(it) },
            )
        }
    }
}

@Composable
private fun ComingUpList(upcoming: List<Upcoming>, plan: LeaveBy?, onOpen: (String) -> Unit) {
    if (upcoming.isEmpty()) {
        Text("Nothing coming up.", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(16.dp))
        return
    }
    LazyColumn(Modifier.fillMaxSize()) {
        // A heading for each day, as an agenda reads.
        upcoming.groupBy { formatWeekdayMonthDay(it.startMs) }.forEach { (day, onDay) ->
            item(key = "day:$day") {
                Text(day, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp))
            }
            items(onDay, key = { it.item.id + "@" + it.startMs }) { u ->
                Column(Modifier.fillMaxWidth().clickable { onOpen(u.item.id) }.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Text(u.item.name, style = MaterialTheme.typography.bodyLarge)
                    Text(
                        listOfNotNull(timeSpan(u.startMs, u.endMs), u.item.where?.lineSequence()?.first()).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    plan?.takeIf { it.itemId == u.item.id }?.let { Text(leaveLine(it), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
                }
            }
        }
    }
}

@Composable
private fun BrowseList(
    items: List<OrreryItem>,
    openActions: List<OrreryAction>,
    onSearch: (suspend (q: String, kind: String?, sphere: String?) -> Result<OrreryQueryResult>)?,
    onSearchItems: (List<OrreryItem>) -> Unit,
    onOpenAction: ((OrreryAction) -> Unit)?,
    twentyFourHour: Boolean,
    onOpen: (String) -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var selectedKind by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedSphere by rememberSaveable { mutableStateOf<String?>(null) }
    var serverResult by remember { mutableStateOf<OrreryQueryResult?>(null) }
    var searching by remember { mutableStateOf(false) }
    var searchProblem by remember { mutableStateOf<String?>(null) }
    val spheres = remember(items) { items.filter { it.kind == "sphere" }.sortedBy { it.name.lowercase() } }
    // Keep kind/sphere chips local when the query is blank so full lists are not silently cut at 50;
    // hit server-side /api/query once there is search text.
    val wantsServer = onSearch != null && query.isNotBlank()
    val openById = remember(openActions) { openActions.associateBy { it.id } }
    val openActionsKey = remember(openActions) { openActions.map { it.id to it.status } }

    LaunchedEffect(query, selectedKind, selectedSphere, onSearch) {
        val search = onSearch?.takeIf { wantsServer }
        if (search == null) {
            serverResult = null
            searchProblem = null
            searching = false
            return@LaunchedEffect
        }
        delay(200L)
        searching = true
        searchProblem = null
        search(query, selectedKind, selectedSphere)
            .onSuccess { res ->
                searchProblem = null
                serverResult = res
                onSearchItems(res.bodies.map { it.item })
            }
            .onFailure { err ->
                serverResult = null
                searchProblem = io.nisfeb.talon.orrery.readProblemLine(err)
            }
        searching = false
    }

    // Re-fetch active search results when open actions change (e.g. after answering an action from search).
    LaunchedEffect(openActionsKey) {
        val search = onSearch?.takeIf { wantsServer } ?: return@LaunchedEffect
        val cur = serverResult ?: return@LaunchedEffect
        if (cur.actions.isEmpty()) return@LaunchedEffect
        search(query, selectedKind, selectedSphere).onSuccess { res ->
            searchProblem = null
            serverResult = res
            onSearchItems(res.bodies.map { it.item })
        }
    }

    Column(Modifier.fillMaxSize()) {
        OutlinedTextField(
            value = query, onValueChange = { query = it }, singleLine = true,
            label = { Text("Search") },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        )
        if (onSearch != null) {
            LazyRow(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item(key = "kind:all") {
                    FilterChip(
                        selected = selectedKind == null,
                        onClick = { selectedKind = null },
                        label = { Text("All") },
                    )
                }
                items(ORRERY_KINDS, key = { "kind:${it.first}" }) { (kind, heading) ->
                    FilterChip(
                        selected = selectedKind == kind,
                        onClick = { selectedKind = if (selectedKind == kind) null else kind },
                        label = { Text(heading) },
                    )
                }
            }
            if (spheres.isNotEmpty()) {
                LazyRow(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    item(key = "sphere:all") {
                        FilterChip(
                            selected = selectedSphere == null,
                            onClick = { selectedSphere = null },
                            label = { Text("All spheres") },
                        )
                    }
                    items(spheres, key = { "sphere:${it.id}" }) { sp ->
                        FilterChip(
                            selected = selectedSphere == sp.id,
                            onClick = { selectedSphere = if (selectedSphere == sp.id) null else sp.id },
                            label = { Text(sp.name) },
                        )
                    }
                }
            }
        }
        if (searching) {
            LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp))
        }
        searchProblem?.let {
            Text(
                "$it; showing saved items.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }
        val activeServer = if (wantsServer) serverResult else null
        if (activeServer != null) {
            val matchById = remember(activeServer) { activeServer.bodies.associate { it.item.id to it.matchIn } }
            val groups = remember(activeServer) { groupByKind(activeServer.bodies.map { it.item }, sortByName = false) }
            val actionTitleById = remember(activeServer.actions, openById) {
                activeServer.actions.associate { it.id to it.title } + openById.mapValues { it.value.title }
            }
            if (activeServer.isEmpty) {
                Text("Nothing matched.", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(16.dp))
            }
            LazyColumn(Modifier.fillMaxSize()) {
                if (activeServer.totalBodies > activeServer.bodies.size) {
                    item(key = "sbody-cap") {
                        Text(
                            "Showing ${activeServer.bodies.size} of ${activeServer.totalBodies} items",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                        )
                    }
                }
                groups.forEach { (heading, inKind) ->
                    item(key = "skind:$heading") {
                        Text("$heading (${inKind.size})", style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp))
                    }
                    items(inKind, key = { "sbody:${it.id}" }) { i ->
                        val matchedAttrs = matchById[i.id].orEmpty().filter { it != "name" && it != "alias" && it != "id" }
                        Column(Modifier.fillMaxWidth().clickable { onOpen(i.id) }.padding(horizontal = 16.dp, vertical = 10.dp)) {
                            Text(i.name, style = MaterialTheme.typography.bodyLarge)
                            if (matchedAttrs.isNotEmpty()) {
                                Text(
                                    "matched in ${matchedAttrs.joinToString(", ")}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
                if (activeServer.actions.isNotEmpty()) {
                    item(key = "sactions-head") {
                        val countText = if (activeServer.totalActions > activeServer.actions.size) {
                            "${activeServer.actions.size} of ${activeServer.totalActions}"
                        } else {
                            "${activeServer.actions.size}"
                        }
                        Text("Actions ($countText)", style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp))
                    }
                    items(activeServer.actions, key = { "sact:${it.id}" }) { raw ->
                        val a = openById[raw.id] ?: raw
                        val due = a.due?.let { OrreryText.dueText(it, TimeZone.currentSystemDefault(), twentyFourHour) }
                        Column(
                            Modifier.fillMaxWidth()
                                .then(if (onOpenAction != null) Modifier.clickable { onOpenAction(a) } else Modifier)
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            if (a.isWaiting) io.nisfeb.talon.ui.WaitingBadge(a.dependsOn, a.dependsOn?.let(actionTitleById::get))
                            Text(
                                a.title.ifBlank { a.kind },
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (a.isWaiting) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                listOfNotNull(a.kind, a.status, due?.let { "due $it" }).joinToString(" · "),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        } else {
            val localFiltered = remember(items, selectedKind, selectedSphere) {
                items.filter { i ->
                    (selectedKind == null || i.kind == selectedKind) && matchesSphere(i, selectedSphere)
                }
            }
            val groups = browse(localFiltered, query)
            if (groups.isEmpty() && !searching) Text("Nothing by that name.", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(16.dp))
            LazyColumn(Modifier.fillMaxSize()) {
                groups.forEach { (heading, inKind) ->
                    item(key = "kind:$heading") {
                        Text("$heading (${inKind.size})", style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp))
                    }
                    items(inKind, key = { it.id }) { i ->
                        Text(
                            i.name,
                            style = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier.fillMaxWidth().clickable { onOpen(i.id) }.padding(horizontal = 16.dp, vertical = 10.dp),
                        )
                    }
                }
            }
        }
    }
}

/** The attributes the page shows in their own places; the rest are listed under it. */
private val SHOWN = setOf("next", "starts", "ends", "location", "address", "participants", "organizer", "drop-off", "pick-up")

/**
 * One thing orrery knows. Directions first, for the alert that sent the
 * owner here: it says to leave. Then when, where, who, pre-meeting prep
 * dossier on upcoming situations (orrery 157), and the rest.
 */
@Composable
private fun ItemPage(
    item: OrreryItem?,
    loaded: Boolean,
    byId: Map<String, OrreryItem>,
    me: String?,
    plan: LeaveBy?,
    loadPrep: (suspend (String) -> Result<PrepDossier?>)?,
    openActions: List<OrreryAction>,
    onOpenAction: ((OrreryAction) -> Unit)?,
    twentyFourHour: Boolean,
    refreshSeq: Int,
    onOpen: (String) -> Unit,
) {
    if (item == null) {
        Text(
            // Not the id: "person/kid" means nothing to the owner.
            if (loaded) "Orrery no longer has this." else "Looking…",
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(16.dp),
        )
        return
    }
    val upcomingSituation = remember(item) { isUpcomingSituation(item, nowMs()) }
    var prep by remember(item.id) { mutableStateOf<PrepDossier?>(null) }
    var prepLoading by remember(item.id) { mutableStateOf(false) }
    var prepProblem by remember(item.id) { mutableStateOf<String?>(null) }
    val openActionsKey = remember(openActions) { openActions.map { it.id to it.status } }
    LaunchedEffect(item.id, upcomingSituation, loadPrep, refreshSeq, openActionsKey) {
        if (!upcomingSituation || loadPrep == null) {
            prep = null
            prepLoading = false
            prepProblem = null
            return@LaunchedEffect
        }
        if (prep == null) prepLoading = true
        prepProblem = null
        loadPrep(item.id)
            .onSuccess { prep = it; prepProblem = null }
            .onFailure { prepProblem = io.nisfeb.talon.orrery.readProblemLine(it) }
        prepLoading = false
    }
    val uri = LocalUriHandler.current
    val locRef = item.refs("location").firstOrNull()
    val whereText = item.where
        ?: locRef?.let { displayRef(it, byId, me) }
        ?: prep?.location?.let { displayRef(it, byId, me) }
    val whereQuery = item.where ?: locRef?.let { byId[it]?.where ?: byId[it]?.name }
    val showingPrep = upcomingSituation && loadPrep != null && prep != null && !prep!!.isEmpty
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        whereQuery?.let { where ->
            Button(onClick = { runCatching { uri.openUri(mapsSearchUri(where)) } }, modifier = Modifier.fillMaxWidth()) { Text("Directions") }
        }
        Text(item.name, style = MaterialTheme.typography.titleLarge)
        Text(kindLabel(item.kind), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        plan?.takeIf { it.itemId == item.id }?.let { Text(leaveLine(it), color = MaterialTheme.colorScheme.primary) }
        val start = item.ms("next") ?: item.ms("starts")
        start?.let { s ->
            Field(if (item.kind == "activity") "Next" else "When", formatWeekdayMonthDay(s) + ", " + timeSpan(s, item.ms("ends")))
        }
        whereText?.let { where ->
            if (locRef != null && locRef in byId) {
                Column {
                    Text("Where", style = MaterialTheme.typography.labelMedium)
                    Text(
                        where,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.clickable { onOpen(locRef) }.padding(vertical = 2.dp),
                    )
                }
            } else {
                Field("Where", where)
            }
        }
        if (upcomingSituation && loadPrep != null) {
            when {
                prepLoading && prep == null -> Text(
                    "Loading prep dossier…",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                prepProblem != null -> Text(
                    "Prep dossier unavailable: $prepProblem.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
                showingPrep -> PrepDossierCard(
                    prep = prep!!,
                    byId = byId,
                    me = me,
                    openActions = openActions,
                    onOpenAction = onOpenAction,
                    twentyFourHour = twentyFourHour,
                    onOpen = onOpen,
                )
            }
        }
        listOf("participants" to "Who", "organizer" to "Organizer", "drop-off" to "Drop-off", "pick-up" to "Pick-up").forEach { (attr, label) ->
            if (attr == "participants" && showingPrep && prep!!.participants.isNotEmpty()) return@forEach
            val refs = item.refs(attr)
            if (refs.isNotEmpty()) {
                Text(label, style = MaterialTheme.typography.labelMedium)
                refs.forEach { r ->
                    Text(
                        if (r == me) "You" else byId[r]?.name ?: r.substringAfter('/'),
                        color = if (byId[r] != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.then(if (byId[r] != null) Modifier.clickable { onOpen(r) } else Modifier).padding(vertical = 2.dp),
                    )
                }
            }
        }
        val hiddenByPrep = buildSet {
            if (showingPrep && prep!!.oweThem.any { it.kind == "needs" }) add("needs")
            if (showingPrep && prep!!.waitingOnThem.isNotEmpty()) add("waiting-on")
        }
        val rest = item.values.filterKeys { it !in SHOWN && it !in hiddenByPrep }
        if (rest.isNotEmpty()) {
            HorizontalDivider()
            rest.entries.sortedBy { it.key }.forEach { (attr, values) ->
                Field(attr.replace('-', ' ').replaceFirstChar(Char::uppercase), values.joinToString(", ") { v ->
                    ((v as? JsonObject)?.get("ref") as? JsonPrimitive)?.contentOrNull?.let { r -> if (r == me) "You" else byId[r]?.name ?: r }
                        ?: (v as? JsonPrimitive)?.contentOrNull ?: v.toString()
                })
            }
        }
    }
}

/** Pre-meeting dossier card for an upcoming situation (orrery 157). */
@Composable
private fun PrepDossierCard(
    prep: PrepDossier,
    byId: Map<String, OrreryItem>,
    me: String?,
    openActions: List<OrreryAction>,
    onOpenAction: ((OrreryAction) -> Unit)?,
    twentyFourHour: Boolean,
    onOpen: (String) -> Unit,
) {
    val zone = TimeZone.currentSystemDefault()
    val fullById = remember(openActions) { openActions.associateBy { it.id } }
    val titleById = remember(openActions, prep.openActions) {
        prep.openActions.mapNotNull { a -> a.id?.let { it to a.title } }.toMap() +
            openActions.associate { it.id to it.title }
    }
    val openIds = remember(prep.openActions) { prep.openActions.mapNotNull { it.id }.toSet() }
    val oweDistinct = remember(prep.oweThem, openIds) {
        prep.oweThem.filter { it.id == null || it.id !in openIds }
    }
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Prep dossier", style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold))
            if (prep.participants.isNotEmpty()) {
                Text("Participants", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                prep.participants.forEach { p ->
                    val meta = listOf(p.relationship, p.employer, p.status).filter { it.isNotBlank() }.joinToString(" · ")
                    val canOpen = p.id in byId
                    Column(Modifier.then(if (canOpen) Modifier.clickable { onOpen(p.id) } else Modifier).padding(vertical = 2.dp)) {
                        Text(
                            p.name,
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (canOpen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                        )
                        if (meta.isNotEmpty()) {
                            Text(meta, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
            if (oweDistinct.isNotEmpty()) {
                Text("You owe", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                oweDistinct.forEach { a ->
                    CompactActionRow(a, fullById[a.id], titleById, onOpenAction, zone, twentyFourHour)
                }
            }
            if (prep.waitingOnThem.isNotEmpty()) {
                Text("Waiting on them", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                prep.waitingOnThem.forEach { w ->
                    val display = when {
                        w.ref == me -> "You"
                        w.ref != null -> displayRef(w.ref, byId, me)
                        else -> w.value
                    }
                    val since = w.since?.let { OrreryText.dueText(it, zone, twentyFourHour) }
                    val ref = w.ref
                    val canOpen = ref != null && ref in byId
                    Column(Modifier.then(if (canOpen) Modifier.clickable { onOpen(ref) } else Modifier).padding(vertical = 2.dp)) {
                        Text(
                            display,
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (canOpen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                        )
                        since?.let {
                            Text("since $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
            if (prep.openActions.isNotEmpty()) {
                Text("Open actions", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                prep.openActions.forEach { a ->
                    CompactActionRow(a, fullById[a.id], titleById, onOpenAction, zone, twentyFourHour)
                }
            }
        }
    }
}

@Composable
private fun CompactActionRow(
    a: CompactAction,
    full: OrreryAction?,
    titleById: Map<String, String>,
    onOpenAction: ((OrreryAction) -> Unit)?,
    zone: TimeZone,
    twentyFourHour: Boolean,
) {
    val effectiveStatus = full?.status ?: a.status
    val waiting = effectiveStatus == "waiting"
    val due = (full?.due ?: a.due)?.let { OrreryText.dueText(it, zone, twentyFourHour) }
    val meta = listOfNotNull(
        a.kind.takeIf { it.isNotBlank() && it != "needs" },
        effectiveStatus?.takeIf { !waiting },
        due?.let { "due $it" },
    ).joinToString(" · ")
    Column(
        Modifier.fillMaxWidth()
            .then(if (full != null && onOpenAction != null) Modifier.clickable { onOpenAction(full) } else Modifier)
            .padding(vertical = 2.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        if (waiting) io.nisfeb.talon.ui.WaitingBadge(full?.dependsOn, full?.dependsOn?.let(titleById::get))
        Text(
            full?.title?.takeIf { it.isNotBlank() } ?: a.title,
            style = MaterialTheme.typography.bodyMedium,
            color = if (waiting) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
        )
        if (meta.isNotEmpty()) {
            Text(meta, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun Field(label: String, value: String) {
    Column {
        Text(label, style = MaterialTheme.typography.labelMedium)
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

private val KIND_LABELS = mapOf(
    "situation" to "Situation", "activity" to "Activity", "person" to "Person", "place" to "Place",
    "org" to "Organization", "thing" to "Thing", "note" to "Note",
)

private fun kindLabel(kind: String): String = KIND_LABELS[kind] ?: kind.replaceFirstChar(Char::uppercase)

private fun timeSpan(startMs: Long, endMs: Long?): String =
    formatClock(startMs) + (endMs?.let { "–" + formatClock(it) } ?: "")

private fun leaveLine(p: LeaveBy): String =
    "Leave by ${formatClock(p.leaveByMs)}" + (if (p.minutes > 0) " · ${p.minutes} min with traffic" else "")

/**
 * The ship refused this device's key: a new one, made as turning Orrery
 * on makes it, and the page read again with it.
 */
@Composable
private fun SetUpAgain(setUp: suspend () -> Result<Unit>, onDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var why by remember { mutableStateOf<String?>(null) }
    Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
        io.nisfeb.talon.ui.TextButton(enabled = !busy, onClick = {
            why = null
            busy = true
            scope.launch {
                setUp().onSuccess { onDone() }.onFailure { why = io.nisfeb.talon.orrery.readProblemSentence(it) }
                busy = false
            }
        }) { Text(if (busy) "Setting up…" else "Set up this device again") }
        why?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
    }
}

/**
 * Orrery is on, but this install has no key of its own yet to read it
 * with. Each device makes its key by itself when Orrery is on
 * ([io.nisfeb.talon.orrery.settleOrreryGate]); this is for when it did
 * not, said as that, not as a failure to read.
 */
@Composable
private fun NotOnHere(turnOn: suspend () -> Result<Unit>, onOn: () -> Unit) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var why by remember { mutableStateOf<String?>(null) }
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Orrery isn't set up on this device yet.", style = MaterialTheme.typography.bodyMedium)
        Text(
            "Groundwire sets each device up by itself when Orrery is on: the device gets a key of its own, reads Orrery here, and sends Orrery the facts from your calls and contacts' status lines. If that did not happen, try again.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Button(enabled = !busy, onClick = {
            why = null
            busy = true
            scope.launch {
                // In words, not the request's own text ("HTTP 500: ...").
                turnOn().onSuccess { onOn() }.onFailure { why = io.nisfeb.talon.orrery.readProblemSentence(it) }
                busy = false
            }
        }) { Text(if (busy) "Setting up…" else "Try again") }
        why?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
    }
}

/**
 * Shown when the user opens Orrery from the sidebar or menu before it is
 * enabled in Settings or installed on their node. Makes no requests to
 * `/apps/orrery`.
 */
@Composable
private fun OrrerySetupScreen(
    onBack: () -> Unit,
    title: String,
    body: String,
    actionLabel: String?,
    onAction: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            io.nisfeb.talon.ui.NavIcon(onBack = onBack)
            Text(
                "Orrery",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                modifier = Modifier.padding(start = 4.dp),
            )
        }
        HorizontalDivider()
        Column(
            modifier = Modifier.padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text(
                body,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (actionLabel != null && onAction != null) {
                Button(onClick = onAction) { Text(actionLabel) }
            }
        }
    }
}

