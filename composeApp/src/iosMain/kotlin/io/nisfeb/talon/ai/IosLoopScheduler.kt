package io.nisfeb.talon.ai

import io.nisfeb.talon.calendar.CalendarRepo
import io.nisfeb.talon.data.createAppDatabase
import io.nisfeb.talon.mail.MailRepo
import io.nisfeb.talon.notify.IosNotifier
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
import platform.BackgroundTasks.BGAppRefreshTask
import platform.BackgroundTasks.BGAppRefreshTaskRequest
import platform.BackgroundTasks.BGTaskScheduler
import platform.BackgroundTasks.BGTaskSchedulerErrorCodeUnavailable
import platform.Foundation.NSDate
import platform.Foundation.NSError
import platform.Foundation.NSLock
import platform.Foundation.dateWithTimeIntervalSince1970
import kotlin.concurrent.Volatile

/**
 * iOS [LoopScheduler] backed by Apple's `BGTaskScheduler` (`BGAppRefreshTask`).
 *
 * - [register] MUST be called from `AppDelegate.application(_:didFinishLaunchingWithOptions:)`
 *   before launch completes (Apple enforces this with an assertion).
 * - [reschedule] reads the active ship's enabled loops, finds the earliest
 *   next-fire via [LoopSchedule.earliestNextFireMs], and submits a single
 *   [BGAppRefreshTaskRequest] with `earliestBeginDate` set to that time (or
 *   cancels the pending request when no enabled loops can run).
 * - When iOS wakes the app for [TASK_IDENTIFIER], [handleRefresh] launches a
 *   headless [LoopRunner.runDue] pass on a background coroutine, cancels it
 *   cleanly on `task.expirationHandler`, re-arms the next wake in `finally`,
 *   and calls `task.setTaskCompletedWithSuccess(...)` exactly once.
 */
@OptIn(ExperimentalForeignApi::class)
object IosLoopScheduler : LoopScheduler {

    /** Must match `BGTaskSchedulerPermittedIdentifiers` in `iosApp/iosApp/Info.plist`. */
    const val TASK_IDENTIFIER = "io.nisfeb.talon.loops.refresh"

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
    // iOS BGAppRefreshTask gives ~30s of wall time. Keep the headless pass
    // inside 24s so we always leave headroom to record, close SQLite, and
    // submit the next task request before expirationHandler fires.
    private const val BG_FIRE_BUDGET_MS = 24_000L
    private const val BG_PER_LOOP_BUDGET_MS = 20_000L
    private const val CONNECT_WAIT_MS = 5_000L
    private const val CALENDAR_WAIT_MS = 4_000L
    private const val REARM_BUDGET_MS = 2_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + backgroundExceptionHandler)
    private val scheduleMutex = Mutex()
    private val runMutex = Mutex()

    @Volatile private var registered = false
    @Volatile private var attachedSessions: SessionStore? = null
    @Volatile private var attachedAiSettings: AiSettingsRepository? = null
    @Volatile private var attachedEmbedder: IosEmbedder? = null

    /**
     * Attach the UI process's live stores and embedder once [MainViewController]
     * starts so [reschedule] sees in-memory setting edits immediately without
     * re-creating stores. Headless cold launches fall back to fresh stores.
     */
    fun attach(
        sessionStore: SessionStore,
        aiSettings: AiSettingsRepository,
        embedder: IosEmbedder,
    ) {
        attachedSessions = sessionStore
        attachedAiSettings = aiSettings
        attachedEmbedder = embedder
    }

    /**
     * Register the `BGAppRefreshTask` launch handler with `BGTaskScheduler`.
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
            val refreshTask = task as? BGAppRefreshTask
            if (refreshTask != null) {
                handleRefresh(refreshTask)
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

    private fun handleRefresh(task: BGAppRefreshTask) {
        val completionLock = NSLock()
        var completed = false
        fun completeOnce(success: Boolean) {
            completionLock.lock()
            val shouldCall = !completed
            if (shouldCall) completed = true
            completionLock.unlock()
            if (shouldCall) task.setTaskCompletedWithSuccess(success)
        }

        val job = scope.launch {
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
                withContext(NonCancellable) {
                    withTimeoutOrNull(REARM_BUDGET_MS) {
                        runCatching { rearm() }
                    }
                }
                completeOnce(ok)
            }
        }

        task.expirationHandler = {
            Log.w(TAG, "BGAppRefreshTask expired; cancelling active loop run")
            job.cancel()
        }
    }

    private suspend fun rearm() = scheduleMutex.withLock {
        val sessions = attachedSessions ?: createSessionStore()
        val ship = sessions.activeShip()
        if (ship == null) {
            if (IosFiles.exists(SESSIONS_FILE)) {
                // Device is locked (NSFileProtectionComplete); keep a retry armed.
                submitRequest(nowMs() + LOCKED_RETRY_DELAY_MS)
            } else {
                cancelPending()
            }
            return@withLock
        }

        val aiSettings = attachedAiSettings ?: createAiSettings()
        val cfg = aiSettings.state.value
        if (!cfg.loopsCanRun()) {
            if (IosFiles.exists(AI_SETTINGS_FILE) && IosFiles.read(AI_SETTINGS_FILE) == null) {
                // Device is locked so ai_settings.json could not be read; keep a retry armed.
                submitRequest(nowMs() + LOCKED_RETRY_DELAY_MS)
            } else {
                cancelPending()
            }
            return@withLock
        }

        val db = createAppDatabase(ship)
        val enabled = try {
            db.loops().enabled()
        } finally {
            db.close()
        }

        val fireMs = LoopSchedule.earliestNextFireMs(
            loops = enabled,
            zone = TimeZone.currentSystemDefault(),
            loopsCanRun = true,
            nowMs = nowMs(),
            minDelayFromNowMs = MIN_BEGIN_DELAY_MS,
        )
        if (fireMs == null) {
            cancelPending()
        } else {
            submitRequest(fireMs)
        }
    }

    private fun cancelPending() {
        BGTaskScheduler.sharedScheduler.cancelTaskRequestWithIdentifier(TASK_IDENTIFIER)
    }

    private fun submitRequest(fireMs: Long) {
        val request = BGAppRefreshTaskRequest(identifier = TASK_IDENTIFIER)
        request.earliestBeginDate = NSDate.dateWithTimeIntervalSince1970(fireMs / 1000.0)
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

    /**
     * Execute any due loops headless inside a bounded background budget.
     * Returns true when the wake completed cleanly (including when nothing
     * was due or no ship/key is configured), false on failure or lock-out.
     */
    private suspend fun runDueHeadless(): Boolean = runMutex.withLock {
        val sessions = attachedSessions ?: createSessionStore()
        val activeShip = sessions.activeShip() ?: return@withLock !IosFiles.exists(SESSIONS_FILE)
        val aiSettings = attachedAiSettings ?: createAiSettings()
        val cfg = aiSettings.state.value
        if (!cfg.loopsCanRun()) return@withLock true

        val db = createAppDatabase(activeShip)
        val http = createAppHttpClient()
        val bareHttp = createAppHttpClient()
        var repo: TlonChatRepo? = null
        try {
            val t = nowMs()
            val zone = TimeZone.currentSystemDefault()
            val enabled = db.loops().enabled()
            val due = enabled.filter { LoopSchedule.isDue(t, it, zone) }
            if (due.isEmpty()) return@withLock true

            val session = UrbitSession(http, sessions)
            val restoredShip = session.tryRestore() ?: return@withLock false
            val url = session.baseUrl ?: return@withLock false

            val settingsSync = SettingsSyncImpl(db = db, aiSettings = aiSettings)
            val chatRepo = TlonChatRepo(db = db, settingsSync = settingsSync)
            repo = chatRepo
            runCatching { chatRepo.start(session) }

            val hasDueWrite = due.any { it.writesAuthorized }
            if (hasDueWrite && !settingsSync.canCoordinate()) {
                withTimeoutOrNull(CONNECT_WAIT_MS) {
                    while (!settingsSync.canCoordinate()) delay(250)
                }
            }

            withTimeoutOrNull(BG_FIRE_BUDGET_MS) {
                withRunScope(scope) { run ->
                    val mail = MailRepo(session.http, run).also { it.attach(url, poll = false) }
                    val calendar = CalendarRepo(session.http, run).also { it.attach(url, poll = false) }
                    try {
                        runCatching {
                            withTimeoutOrNull(CALENDAR_WAIT_MS) { calendar.refresh(rarely = false) }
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
                            coordinator = settingsSync,
                            notify = { loopId, title, body -> notifier.notify(title, body, "loop:$loopId") },
                            extraTools = {
                                val mcp = runCatching {
                                    McpHub.allTools(
                                        McpHub.connectAll(
                                            uiSettings.mcpServers.value,
                                            McpSurface.Loops,
                                            session.http,
                                            url,
                                            bareHttp,
                                        ),
                                    )
                                }.getOrDefault(emptyList())
                                val memory = runCatching {
                                    LatticeKeys(
                                        db.latticeKeys(),
                                        restoredShip,
                                        LatticeApi(session.http, bareHttp, url),
                                        platformLabel,
                                    ).mind().tools
                                }.getOrDefault(emptyList())
                                memory + mcp
                            },
                        )
                        runner.runDue(perLoopMs = BG_PER_LOOP_BUDGET_MS)
                    } finally {
                        mail.detach()
                        calendar.detach()
                    }
                }
            }
            true
        } finally {
            runCatching { repo?.stop() }
            runCatching { db.close() }
            runCatching { bareHttp.close() }
            runCatching { http.close() }
        }
    }
}
