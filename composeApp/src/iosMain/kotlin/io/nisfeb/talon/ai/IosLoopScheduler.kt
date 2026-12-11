package io.nisfeb.talon.ai

import io.ktor.client.HttpClient
import io.nisfeb.talon.calendar.CalendarRepo
import io.nisfeb.talon.data.AppDatabase
import io.nisfeb.talon.data.LoopEntity
import io.nisfeb.talon.data.closeAfterWork
import io.nisfeb.talon.data.createAppDatabase
import io.nisfeb.talon.mail.MailRepo
import io.nisfeb.talon.notify.IosNotifier
import io.nisfeb.talon.orrery.OrreryRepo
import io.nisfeb.talon.ui.ContactMap
import io.nisfeb.talon.ui.createUiSettings
import io.nisfeb.talon.ui.platformLabel
import io.nisfeb.talon.ui.screens.zoneFor
import io.nisfeb.talon.urbit.SessionStore
import io.nisfeb.talon.urbit.SettingsSyncImpl
import io.nisfeb.talon.urbit.TlonChatRepo
import io.nisfeb.talon.urbit.UrbitSession
import io.nisfeb.talon.urbit.createSessionStore
import io.nisfeb.talon.util.IosFiles
import io.nisfeb.talon.util.Log
import io.nisfeb.talon.util.backgroundExceptionHandler
import io.nisfeb.talon.util.createAppHttpClient
import io.nisfeb.talon.util.nowMs
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCObjectVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.datetime.TimeZone
import platform.BackgroundTasks.BGProcessingTask
import platform.BackgroundTasks.BGProcessingTaskRequest
import platform.BackgroundTasks.BGTaskScheduler
import platform.BackgroundTasks.BGTaskSchedulerErrorCodeUnavailable
import platform.Foundation.NSDate
import platform.Foundation.NSError
import platform.Foundation.NSLock
import platform.Foundation.dateWithTimeIntervalSince1970
import kotlin.concurrent.Volatile

/**
 * iOS [LoopScheduler] backed by Apple's `BGTaskScheduler` (`BGProcessingTask`).
 *
 * - [register] MUST be called from `AppDelegate.application(_:didFinishLaunchingWithOptions:)`
 *   before launch completes (Apple enforces this with an assertion).
 * - [reschedule] delegates to [LoopSchedule.planBackgroundRearm] to decide
 *   whether to submit a [BGProcessingTaskRequest] (`requiresNetworkConnectivity = true`)
 *   for the earliest next-fire, arm a locked-device retry when protected
 *   credential files exist but cannot be read, or cancel the pending request
 *   when logged out, keyless, or no loops are enabled.
 * - While the UI process is alive ([attach]), [IosLoopScheduler] reuses the
 *   UI's exact [AppDatabase], [TlonChatRepo], and [UrbitSession] via lazy
 *   lambdas (mirroring Android's `Loops.kt`), only constructing a fresh
 *   headless stack on cold background launches.
 * - When iOS wakes the app for [TASK_IDENTIFIER], [handleProcessing] submits
 *   the next wake immediately, installs `task.expirationHandler` BEFORE
 *   launching work, executes the entire pass under one overall deadline, skips
 *   loops when remaining budget is too small without stamping `lastRunAt`, and
 *   reports `false` on timeout or expiration.
 */
@OptIn(ExperimentalForeignApi::class)
object IosLoopScheduler : LoopScheduler {

    /** Must match `BGTaskSchedulerPermittedIdentifiers` in `iosApp/iosApp/Info.plist`. */
    const val TASK_IDENTIFIER = "io.nisfeb.talon.loops.process"

    private const val TAG = "IosLoopScheduler"
    private const val SESSIONS_FILE = "sessions.json"
    private const val AI_SETTINGS_FILE = "ai_settings.json"

    // Floor earliestBeginDate so overdue or never-run loops (lastRunAt == 0)
    // still hand iOS a clean near-future date rather than an epoch-1970 date.
    private const val MIN_BEGIN_DELAY_MS = 60_000L
    // If iOS wakes us while the device is locked (NSFileProtectionComplete makes
    // sessions.json / ai_settings.json unreadable), keep a retry armed instead
    // of cancelling the schedule.
    private const val LOCKED_RETRY_DELAY_MS = 15 * 60_000L
    // BGProcessingTask gets minutes of wall time. Keep the entire pass
    // (connect, calendar/orrery/MCP setup, and due loop runs) under one
    // overall deadline, and refuse to start a loop when fewer than
    // MIN_LOOP_BUDGET_MS remain so it keeps its slot instead of getting cut short.
    private const val BG_PASS_BUDGET_MS = 120_000L
    private const val BG_PER_LOOP_BUDGET_MS = 60_000L
    private const val MIN_LOOP_BUDGET_MS = 20_000L
    private const val CONNECT_WAIT_MS = 8_000L
    private const val CALENDAR_WAIT_MS = 5_000L
    private const val EXTRA_TOOLS_WAIT_MS = 8_000L
    private const val REARM_BUDGET_MS = 2_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + backgroundExceptionHandler)
    private val scheduleMutex = Mutex()
    private val runMutex = Mutex()

    @Volatile private var registered = false
    @Volatile private var attachedSessions: SessionStore? = null
    @Volatile private var attachedAiSettings: AiSettingsRepository? = null
    @Volatile private var attachedEmbedder: IosEmbedder? = null
    @Volatile private var getDb: ((ship: String) -> AppDatabase?)? = null
    @Volatile private var getRepo: ((ship: String) -> TlonChatRepo?)? = null
    @Volatile private var getSession: ((ship: String) -> UrbitSession?)? = null

    /**
     * Attach the UI process's live stores, embedder, and ship-scoped getters
     * once [MainViewController] starts so [reschedule] and background wakes
     * reuse the UI's exact [AppDatabase], [TlonChatRepo], and [UrbitSession].
     * Cold background launches fall back to fresh headless instances.
     */
    fun attach(
        sessionStore: SessionStore,
        aiSettings: AiSettingsRepository,
        embedder: IosEmbedder,
        getDb: (ship: String) -> AppDatabase? = { null },
        getRepo: (ship: String) -> TlonChatRepo? = { null },
        getSession: (ship: String) -> UrbitSession? = { null },
    ) {
        attachedSessions = sessionStore
        attachedAiSettings = aiSettings
        attachedEmbedder = embedder
        this.getDb = getDb
        this.getRepo = getRepo
        this.getSession = getSession
    }

    /**
     * Register the `BGProcessingTask` launch handler with `BGTaskScheduler`.
     * Called from `AppDelegate.application(_:didFinishLaunchingWithOptions:)`
     * in `CallPush.swift`. Idempotent.
     */
    fun register() {
        if (registered) return
        registered = true
        val ok = BGTaskScheduler.sharedScheduler.registerForTaskWithIdentifier(
            identifier = TASK_IDENTIFIER,
            usingQueue = null,
        ) { task ->
            val processingTask = task as? BGProcessingTask
            if (processingTask != null) {
                handleProcessing(processingTask)
            } else {
                task?.setTaskCompletedWithSuccess(false)
            }
        }
        if (!ok) {
            Log.w(TAG, "BGTaskScheduler failed to register $TASK_IDENTIFIER")
        }
    }

    override fun reschedule() {
        scope.launch {
            runCatching { rearm() }
                .onFailure { Log.w(TAG, "reschedule failed: ${it.message}") }
        }
    }

    private fun handleProcessing(task: BGProcessingTask) {
        // Arm the next wake right at the top of the handler (Apple's
        // BGTaskScheduler guidance) so even if iOS expires or terminates this
        // task mid-flight, a future wake is already pending. On normal
        // completion below we re-arm once more to pick up updated lastRunAt.
        reschedule()

        val stateLock = NSLock()
        var completed = false
        var expired = false
        var activeJob: Job? = null

        fun completeOnce(success: Boolean) {
            stateLock.lock()
            val shouldCall = !completed
            if (shouldCall) completed = true
            stateLock.unlock()
            if (shouldCall) task.setTaskCompletedWithSuccess(success)
        }

        // Install expirationHandler BEFORE launching the work coroutine, and
        // cancel + complete(false) immediately without blocking on DB/rearm.
        task.expirationHandler = {
            Log.w(TAG, "BGProcessingTask expired; cancelling active loop run")
            stateLock.lock()
            expired = true
            val jobToCancel = activeJob
            stateLock.unlock()
            jobToCancel?.cancel()
            completeOnce(false)
        }

        val launched = scope.launch {
            var ok = false
            try {
                ok = runDueHeadless()
            } catch (e: CancellationException) {
                ok = false
                throw e
            } catch (t: Throwable) {
                Log.w(TAG, "headless loop tick failed: ${t.message}")
                ok = false
            } finally {
                stateLock.lock()
                val alreadyFinished = completed || expired
                stateLock.unlock()
                if (!alreadyFinished) {
                    withContext(NonCancellable) {
                        withTimeoutOrNull(REARM_BUDGET_MS) {
                            runCatching { rearm() }
                        }
                    }
                }
                completeOnce(ok)
            }
        }

        stateLock.lock()
        activeJob = launched
        val expiredBeforeAssign = expired
        stateLock.unlock()
        if (expiredBeforeAssign) {
            launched.cancel()
            completeOnce(false)
        }
    }

    private suspend fun rearm() = scheduleMutex.withLock {
        val sessions = attachedSessions ?: createSessionStore()
        val ship = sessions.activeShip()
        val sessionsFileExists = if (ship == null) IosFiles.exists(SESSIONS_FILE) else true
        val sessionsFileReadable = if (ship == null) IosFiles.read(SESSIONS_FILE) != null else true

        val aiSettings = if (ship != null) (attachedAiSettings ?: createAiSettings()) else null
        val loopsCanRun = aiSettings?.state?.value?.loopsCanRun() == true
        val aiFileExists = if (ship != null && !loopsCanRun) IosFiles.exists(AI_SETTINGS_FILE) else true
        val aiFileReadable = if (ship != null && !loopsCanRun) IosFiles.read(AI_SETTINGS_FILE) != null else true

        val enabled = if (ship != null && loopsCanRun) readEnabledLoops(ship) else emptyList()

        val plan = LoopSchedule.planBackgroundRearm(
            activeShip = ship,
            sessionsFileExists = sessionsFileExists,
            sessionsFileReadable = sessionsFileReadable,
            loopsCanRun = loopsCanRun,
            aiSettingsFileExists = aiFileExists,
            aiSettingsFileReadable = aiFileReadable,
            enabledLoops = enabled,
            zone = TimeZone.currentSystemDefault(),
            nowMs = nowMs(),
            minDelayFromNowMs = MIN_BEGIN_DELAY_MS,
            lockedRetryDelayMs = LOCKED_RETRY_DELAY_MS,
        )
        when (plan) {
            BackgroundRearmPlan.Cancel -> cancelPending()
            is BackgroundRearmPlan.Submit -> submitRequest(plan.fireAtMs)
        }
    }

    private suspend fun readEnabledLoops(ship: String): List<LoopEntity> {
        val shared = getDb?.invoke(ship)
        if (shared != null) {
            return shared.loops().enabled()
        }
        val db = createAppDatabase(ship)
        return try {
            db.loops().enabled()
        } finally {
            db.close()
        }
    }

    private fun cancelPending() {
        BGTaskScheduler.sharedScheduler.cancelTaskRequestWithIdentifier(TASK_IDENTIFIER)
    }

    private fun submitRequest(fireMs: Long) {
        val request = BGProcessingTaskRequest(identifier = TASK_IDENTIFIER)
        request.earliestBeginDate = NSDate.dateWithTimeIntervalSince1970(fireMs / 1000.0)
        request.requiresNetworkConnectivity = true
        request.requiresExternalPower = false
        memScoped {
            val err = alloc<ObjCObjectVar<NSError?>>()
            val submitted = BGTaskScheduler.sharedScheduler.submitTaskRequest(request, err.ptr)
            if (!submitted) {
                val nsErr = err.value
                // On the iOS Simulator, BGTaskScheduler always reports Unavailable (code 1).
                if (nsErr?.code == BGTaskSchedulerErrorCodeUnavailable) {
                    Log.i(TAG, "BGTaskScheduler unavailable on this runtime (simulator/low-power)")
                } else {
                    Log.w(TAG, "submitTaskRequest failed: ${nsErr?.localizedDescription ?: "unknown error"}")
                }
            }
        }
    }

    private fun isProtectedFileLocked(name: String): Boolean =
        IosFiles.exists(name) && IosFiles.read(name) == null

    /**
     * Execute any due loops inside ONE bounded overall deadline.
     *
     * Reuses the live UI [AppDatabase], [TlonChatRepo], and [UrbitSession] when
     * attached, constructing a fresh headless stack only on cold background
     * launches. Returns `true` when the wake completed cleanly (including when
     * logged out, keyless, or nothing was due), and `false` on lock-out,
     * session restore failure, overall timeout, per-loop timeout, or when a
     * loop was skipped for insufficient remaining budget.
     */
    private suspend fun runDueHeadless(): Boolean = runMutex.withLock {
        val sessions = attachedSessions ?: createSessionStore()
        val activeShip = sessions.activeShip()
        if (activeShip == null) {
            // Logged out (missing or readable empty sessions.json) -> clean true.
            // Device locked (file exists but unreadable) -> false.
            return@withLock !isProtectedFileLocked(SESSIONS_FILE)
        }
        val aiSettings = attachedAiSettings ?: createAiSettings()
        val cfg = aiSettings.state.value
        if (!cfg.loopsCanRun()) {
            return@withLock !isProtectedFileLocked(AI_SETTINGS_FILE)
        }

        val passDeadlineMs = nowMs() + BG_PASS_BUDGET_MS
        val bareHttp = createAppHttpClient()
        var ownedHttp: HttpClient? = null
        var ownedDb: AppDatabase? = null
        var ownedRepo: TlonChatRepo? = null

        try {
            val passCompleted = withTimeoutOrNull(BG_PASS_BUDGET_MS) {
                val db = getDb?.invoke(activeShip)
                    ?: createAppDatabase(activeShip).also { ownedDb = it }

                val t = nowMs()
                val zone = TimeZone.currentSystemDefault()
                val enabled = db.loops().enabled()
                val due = enabled.filter { LoopSchedule.isDue(t, it, zone) }
                if (due.isEmpty()) return@withTimeoutOrNull true

                val sharedRepo = getRepo?.invoke(activeShip)
                val sharedSession = getSession?.invoke(activeShip)
                val sharedShipName = sharedSession?.shipName
                val sharedBaseUrl = sharedSession?.baseUrl

                val session: UrbitSession
                val restoredShip: String
                val url: String
                val chatRepo: TlonChatRepo
                val coordinator: LoopWriteCoordinator

                if (sharedRepo != null && sharedSession != null && sharedShipName != null && sharedBaseUrl != null) {
                    session = sharedSession
                    restoredShip = sharedShipName
                    url = sharedBaseUrl
                    chatRepo = sharedRepo
                    coordinator = chatRepo.settingsSync ?: LoopWriteCoordinator.Noop
                    runCatching { chatRepo.start(session) }
                    if (due.any { it.writesAuthorized } && !coordinator.canCoordinate()) {
                        // A suspended UI process can wake with a dead SSE socket.
                        runCatching { chatRepo.forceReconnect() }
                    }
                } else {
                    val http = createAppHttpClient().also { ownedHttp = it }
                    session = UrbitSession(http, sessions)
                    restoredShip = session.tryRestore(activeShip) ?: return@withTimeoutOrNull false
                    url = session.baseUrl ?: return@withTimeoutOrNull false
                    val settingsSync = SettingsSyncImpl(db = db, aiSettings = aiSettings)
                    chatRepo = TlonChatRepo(db = db, settingsSync = settingsSync).also { ownedRepo = it }
                    coordinator = settingsSync
                    runCatching { chatRepo.start(session) }
                }

                val hasDueWrite = due.any { it.writesAuthorized }
                if (hasDueWrite && !coordinator.canCoordinate()) {
                    val waitMs = minOf(CONNECT_WAIT_MS, (passDeadlineMs - nowMs()).coerceAtLeast(0L))
                    if (waitMs > 0L) {
                        withTimeoutOrNull(waitMs) {
                            while (!coordinator.canCoordinate()) delay(250)
                        }
                    }
                }

                if (passDeadlineMs - nowMs() < MIN_LOOP_BUDGET_MS) {
                    return@withTimeoutOrNull false
                }

                withRunScope(scope) { run ->
                    val mail = MailRepo(session.http, run).also { it.attach(url, poll = false) }
                    val calendar = CalendarRepo(session.http, run).also { it.attach(url, poll = false) }
                    try {
                        val calWaitMs = minOf(CALENDAR_WAIT_MS, (passDeadlineMs - nowMs()).coerceAtLeast(0L))
                        if (calWaitMs > 0L) {
                            runCatching {
                                withTimeoutOrNull(calWaitMs) { calendar.refresh(rarely = false) }
                            }
                        }
                        val contacts = runCatching {
                            ContactMap(
                                contacts = db.contacts().stream().first(),
                                clubs = db.clubs().stream().first(),
                                groups = db.groups().streamGroups().first(),
                                channelGroups = db.groups().streamChannelGroups().first(),
                            )
                        }.getOrElse { ContactMap() }

                        val actions = AssistantActions(
                            db = db,
                            contacts = { contacts },
                            mail = mail,
                            calendar = calendar,
                            zone = { zoneFor(calendar.zone.value) },
                            send = { whom, text -> chatRepo.send(whom, text) },
                        )

                        val embedderClient = if (cfg.smartFeaturesEnabled) {
                            val embedder = attachedEmbedder ?: IosEmbedder()
                            IosSearchEmbedderClient(db, embedder, IosEmbeddingIndexer(db, embedder, run))
                        } else {
                            null
                        }

                        val webOn = cfg.assistantOn()
                        val searchOn = webOn && cfg.braveSearch() != null
                        val braveClient = if (searchOn) BraveSearchClient { aiSettings.state.value } else null
                        val urlFetcher = if (webOn) UrlFetcher { aiSettings.state.value } else null
                        val agentClient = AgentClient(AiFeature.Assistant) {
                            aiSettings.state.value.forFeature(AiFeature.Assistant)
                        }
                        val uiSettings = createUiSettings(db, run)
                        val notifier = IosNotifier()

                        suspend fun executeWithOrrery(orrery: OrreryRepo?): Boolean {
                            val runner = LoopRunner(
                                loops = db.loops(),
                                runs = db.loopRuns(),
                                holds = db.loopHolds(),
                                tools = ToolCatalog.default(
                                    chatRepo,
                                    db,
                                    embedderClient,
                                    braveSearch = braveClient,
                                    urlFetcher = urlFetcher,
                                    places = braveClient,
                                ) { it } + actionTools(actions),
                                completer = { sys, msgs, tools -> agentClient.completeWithTools(sys, msgs, tools) },
                                aiConfig = { aiSettings.state.value },
                                coordinator = coordinator,
                                notify = { loopId, title, body -> notifier.notify(title, body, "loop:$loopId") },
                                extraTools = {
                                    val extraWaitMs = minOf(
                                        EXTRA_TOOLS_WAIT_MS,
                                        (passDeadlineMs - nowMs()).coerceAtLeast(0L),
                                    )
                                    val mcp = if (extraWaitMs > 0L) {
                                        runCatching {
                                            withTimeoutOrNull(extraWaitMs) {
                                                McpHub.allTools(
                                                    McpHub.connectAll(
                                                        uiSettings.mcpServers.value,
                                                        McpSurface.Loops,
                                                        session.http,
                                                        url,
                                                        bareHttp,
                                                    ),
                                                )
                                            }.orEmpty()
                                        }.getOrDefault(emptyList())
                                    } else {
                                        emptyList()
                                    }
                                    val memWaitMs = minOf(
                                        EXTRA_TOOLS_WAIT_MS,
                                        (passDeadlineMs - nowMs()).coerceAtLeast(0L),
                                    )
                                    val memory = if (memWaitMs > 0L) {
                                        runCatching {
                                            withTimeoutOrNull(memWaitMs) {
                                                LatticeKeys(
                                                    db.latticeKeys(),
                                                    restoredShip,
                                                    LatticeApi(session.http, bareHttp, url),
                                                    platformLabel,
                                                ).mind().tools
                                            }.orEmpty()
                                        }.getOrDefault(emptyList())
                                    } else {
                                        emptyList()
                                    }
                                    val orreryReads = orrery?.let { o ->
                                        orreryTools(o).filterNot { it.write || it.spec.name == "orrery_guide" }
                                    }.orEmpty()
                                    orreryReads + memory + mcp
                                },
                            )
                            return runner.runDue(
                                perLoopMs = BG_PER_LOOP_BUDGET_MS,
                                deadlineMs = passDeadlineMs,
                                minLoopBudgetMs = MIN_LOOP_BUDGET_MS,
                            )
                        }

                        if (cfg.orreryOn()) {
                            val orrery = OrreryRepo(
                                http = session.http,
                                scope = run,
                                db = db,
                                platform = platformLabel,
                                embedder = embedderClient,
                                bareClient = bareHttp,
                            )
                            orrery.headless(url, restoredShip) {
                                executeWithOrrery(orrery)
                            }
                        } else {
                            executeWithOrrery(null)
                        }
                    } finally {
                        mail.detach()
                        calendar.detach()
                    }
                }
            }
            passCompleted == true
        } finally {
            withContext(NonCancellable) {
                val dbToClose = ownedDb
                val repoToStop = ownedRepo
                if (dbToClose != null) {
                    runCatching { closeAfterWork(dbToClose) { repoToStop?.stopAndJoin() } }
                } else {
                    runCatching { repoToStop?.stopAndJoin() }
                }
                runCatching { ownedHttp?.close() }
                runCatching { bareHttp.close() }
            }
        }
    }
}
