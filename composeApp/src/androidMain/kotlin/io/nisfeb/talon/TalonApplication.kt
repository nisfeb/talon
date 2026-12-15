package io.nisfeb.talon

import io.nisfeb.talon.ai.forFeature
import io.nisfeb.talon.ai.orreryOn
import android.app.Application
import io.nisfeb.talon.ai.AiClient
import io.nisfeb.talon.ai.AiFeatures
import io.nisfeb.talon.data.AppDatabase
import io.nisfeb.talon.notify.messageAlerts
import io.nisfeb.talon.ui.contactMapNow
import io.nisfeb.talon.ui.DraftStore
import io.nisfeb.talon.ui.ShipProfileStore
import io.nisfeb.talon.ui.UiSettings
import io.nisfeb.talon.update.HttpUpdateChecker
import io.nisfeb.talon.update.UpdateInstaller
import io.nisfeb.talon.update.UpdateState
import io.nisfeb.talon.urbit.SessionStore
import io.nisfeb.talon.urbit.TlonChatRepo
import io.nisfeb.talon.urbit.UrbitSession
import kotlinx.coroutines.async
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import io.ktor.client.HttpClient
import io.nisfeb.talon.util.createAppHttpClient
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import coil3.memoryCacheMaxSizePercentWhileInBackground
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/** App context for module-internal leaf helpers with no Context of
 *  their own. Set in [TalonApplication.onCreate]. */
internal var talonAppContext: android.content.Context? = null

class TalonApplication : Application() {
    // Always-on singletons — not ship-scoped.
    // OkHttp client for the Android-only leaf consumers (the image
    // downloader). Session/repo/UI use [ktorHttp] instead.
    lateinit var http: OkHttpClient
        private set
    // Shared multiplatform HTTP client threaded into common
    // (UrbitSession, TlonChatRepo, link previews).
    lateinit var ktorHttp: HttpClient
        private set
    lateinit var sessionStore: SessionStore
        private set
    lateinit var shipDataEraser: io.nisfeb.talon.data.ShipDataEraser
        private set
    lateinit var aiSettings: io.nisfeb.talon.ai.AiSettingsRepository
        private set
    lateinit var uiSettings: UiSettings
        private set
    /** SharedPreferences-backed override for the app's color scheme.
     *  Persists the user's choice across process death; observed by
     *  MainActivity to derive the active TalonTheme darkTheme arg. */
    lateinit var themePreference: io.nisfeb.talon.ui.theme.ThemePreference
        private set
    lateinit var shipProfiles: ShipProfileStore
        private set
    lateinit var aiClient: AiClient
        private set
    lateinit var ai: AiFeatures
        private set
    lateinit var embedder: io.nisfeb.talon.ai.Embedder
        private set
    lateinit var loops: io.nisfeb.talon.ai.Loops
        private set
    lateinit var updateState: UpdateState
        private set

    // Ship-scoped — rebuilt on ship switch. lateinit so the first
    // access after startup is valid (initialized in onCreate for the
    // last-active ship, or a placeholder when none is logged in).
    lateinit var db: AppDatabase
        private set
    lateinit var session: UrbitSession
        private set
    lateinit var repo: TlonChatRepo
        private set
    /** Ship-scoped `%reins` discovery and inference repo. Owned at app scope so
     *  background AlarmManager loops and app-level Catch-up reach Reins even
     *  when no UI composition is active. */
    lateinit var reinsRepo: io.nisfeb.talon.reins.ReinsAiRepo
        private set
    /** Process-wide notification-delivery diagnostics. Single
     *  instance shared with the per-ship repo so the Settings →
     *  Notification Health panel surfaces accurate state. */
    val notificationHealth: io.nisfeb.talon.notify.NotificationHealth =
        io.nisfeb.talon.notify.NotificationHealth()
    /** Persistent relay-registration state — endpoint URL and the
     *  per-ship device ids the relay assigned at /register time.
     *  Lives at the app level so a ship switch preserves the user's
     *  endpoint config and looks up the right per-ship deviceId. */
    val relaySettings: io.nisfeb.talon.notify.RelaySettings by lazy {
        io.nisfeb.talon.notify.AndroidRelaySettings(this)
    }
    lateinit var settingsSync: io.nisfeb.talon.urbit.SettingsSyncImpl
        private set
    lateinit var drafts: DraftStore
        private set
    lateinit var menuSeen: io.nisfeb.talon.ui.MenuSeenStore
        private set
    lateinit var shortcuts: ShortcutsPublisher
        private set
    lateinit var embeddingIndexer: io.nisfeb.talon.ai.EmbeddingIndexer
        private set
    /** Adapter that satisfies the commonMain SearchEmbedderClient
     *  interface SearchScreen consumes. Rebuilt per ship since both
     *  db and embeddingIndexer are ship-scoped. */
    lateinit var searchEmbedderClient: io.nisfeb.talon.ai.AndroidSearchEmbedderClient
        private set

    private val _activeShip = MutableStateFlow<String?>(null)
    /** Active ship patp, or null if none logged in. Changes on switch
     *  so UI can re-key its tree and pick up the new ship's data. */
    val activeShipFlow: StateFlow<String?> = _activeShip.asStateFlow()

    private val _allShips = MutableStateFlow<List<String>>(emptyList())
    /** Every logged-in ship's patp. Populated from SessionStore and
     *  kept in sync by the login / switch / signout paths. */
    val allShipsFlow: StateFlow<List<String>> = _allShips.asStateFlow()

    // The handler: one uncaught throw in a launch here took the app down.
    internal val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + io.nisfeb.talon.util.backgroundExceptionHandler)

    /**
     * The Activity feed's own notices, for the ship signed in now. On the
     * process's scope, so a loop's result, which arrives with no screen
     * up, is kept as well as one the open app records.
     */
    fun notices(): io.nisfeb.talon.notify.NoticeRepo = io.nisfeb.talon.notify.NoticeRepo(db.notices(), appScope)

    override fun onCreate() {
        super.onCreate()
        // Which maps app directions go to (Google Maps, else OsmAnd).
        io.nisfeb.talon.ui.MapsApps.context = this
        // Images off screen leave the memory cache while Talon is in the
        // background (those still drawn stay, held weakly), so a hidden
        // Talon holds less. ponytail: half is a guess; Coil names none.
        // Images get ECH where Android does it, like ship traffic.
        coil3.SingletonImageLoader.setSafe { ctx ->
            // GIFs that move + smooth PNG downscaling: add ECH DNS via extraComponents
            // so we don't replace talonImageLoader's component registry.
            io.nisfeb.talon.ui.talonImageLoader(
                context = ctx,
                extraComponents = {
                    io.nisfeb.talon.util.echDnsOrNull()?.let { dns ->
                        add(coil3.network.okhttp.OkHttpNetworkFetcherFactory(callFactory = { OkHttpClient.Builder().dns(dns).build() }))
                    }
                },
            ) {
                memoryCacheMaxSizePercentWhileInBackground(0.5)
            }
        }
        // Module-visible app context for the few leaf helpers that have
        // no Context of their own (e.g. saveWavFile's MediaStore write).
        talonAppContext = applicationContext
        // The encrypted AI settings: the Keystore unwrap and the decrypt
        // of every value ran on the main thread before the first frame.
        // Begun here on another thread, while the rest is set up, and
        // waited for only where they are first wanted below.
        val aiSettingsOpening = appScope.async { io.nisfeb.talon.ai.AndroidAiSettings(this@TalonApplication) }
        // Live calls and party lines rejoin the moment the default
        // network changes (wifi to cellular), rather than when ICE
        // gives up half a minute later; the ship's stream reconnects
        // with them, where its socket died silently in the hand-off.
        // Here, not in TalonSyncService, which runs only without push.
        runCatching {
            val cm = getSystemService(android.content.Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
            var last: android.net.Network? = null
            cm.registerDefaultNetworkCallback(object : android.net.ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: android.net.Network) {
                    if (last != null && last != network) {
                        io.nisfeb.talon.util.NetworkChanges.bump()
                        if (::repo.isInitialized) repo.forceReconnect()
                    }
                    last = network
                }
            })
        }
        // Waking the screen catches up what doze held back (one activity
        // re-scry; forceReconnect's debounce caps the cost).
        runCatching {
            val receiver = object : android.content.BroadcastReceiver() {
                override fun onReceive(context: android.content.Context?, intent: android.content.Intent?) {
                    if (intent?.action == android.content.Intent.ACTION_SCREEN_ON && ::repo.isInitialized) repo.catchUp()
                }
            }
            val filter = android.content.IntentFilter(android.content.Intent.ACTION_SCREEN_ON)
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                registerReceiver(receiver, filter, android.content.Context.RECEIVER_NOT_EXPORTED)
            } else {
                registerReceiver(receiver, filter)
            }
        }
        // Cookie-jar-bearing client used by UrbitSession + S3Uploader.
        // Coil does NOT use this — coil-network-okhttp registers its
        // own default OkHttpClient via ServiceLoader. That's fine
        // today because every image URL Talon loads (Tlon avatars,
        // OG previews, S3 attachments) is public, no urbauth cookie
        // required. If anyone ever adds a Coil callsite for a
        // resource behind the ship's cookie wall, that callsite will
        // need its own ImageLoader configured with this client.
        http = io.nisfeb.talon.util.sharedOkHttp
        ktorHttp = createAppHttpClient()
        shipDataEraser = io.nisfeb.talon.data.AndroidShipDataEraser(this)
        sessionStore = io.nisfeb.talon.urbit.AndroidSessionStore(this)
        // A "forget + erase" of the active ship waits on the database
        // close; if the process died in that window, the marker is
        // still here. Finish what was asked — unless the ship came
        // back: re-adding it means the data is wanted, and erasing
        // now would delete the database under the open connection.
        appScope.launch {
            shipDataEraser.takePending()?.let { gone ->
                if (sessionStore.all().none { it.ship == gone }) {
                    shipDataEraser.erase(gone)
                        .onFailure {
                            android.util.Log.w("Talon", "pending erase replay failed for $gone", it)
                            shipDataEraser.markPending(gone)
                        }
                }
            }
        }
        aiSettings = kotlinx.coroutines.runBlocking { aiSettingsOpening.await() }
        // uiSettings is constructed below once buildShipScoped has set
        // up the per-ship `db` field — AndroidUiSettings derives its
        // railVisibility flow from the rail_item_prefs Room table.
        themePreference = io.nisfeb.talon.ui.theme.AndroidThemePreference(this)
        shipProfiles = ShipProfileStore(this)
        aiClient = AiClient(
            feature = io.nisfeb.talon.ai.AiFeature.CatchUp,
            reinsClient = { if (::reinsRepo.isInitialized) reinsRepo.inferenceClient() else null },
            settingsProvider = { aiSettings.state.value.forFeature(io.nisfeb.talon.ai.AiFeature.CatchUp) },
        )
        ai = AiFeatures(aiClient)
        embedder = io.nisfeb.talon.ai.Embedder(this)
        Notifications.ensureChannel(this)
        val updatePrefs = getSharedPreferences("update_state", MODE_PRIVATE)
        val httpChecker = HttpUpdateChecker(
            http = ktorHttp,
            url = "https://github.com/nisfeb/talon/releases/latest/download/latest.json",
            now = { System.currentTimeMillis() },
            lastCheckedAtMs = { updatePrefs.getLong("last_http_check_ms", 0L) },
            recordCheckedAt = { updatePrefs.edit().putLong("last_http_check_ms", it).apply() },
            minIntervalMs = io.nisfeb.talon.update.UPDATE_MIN_INTERVAL_MS,
            readCachedManifest = { updatePrefs.getString("last_manifest_json", null) },
            writeCachedManifest = { updatePrefs.edit().putString("last_manifest_json", it).apply() },
        )
        updateState = UpdateState(
            scope = appScope,
            runtime = object : io.nisfeb.talon.update.UpdateRuntime {
                override fun installedVersionCode(): Int = try {
                    @Suppress("DEPRECATION")
                    packageManager.getPackageInfo(packageName, 0).versionCode
                } catch (_: Exception) { 0 }
                override fun supportedSdk(): Int = android.os.Build.VERSION.SDK_INT
            },
            installer = UpdateInstaller(this),
            checker = httpChecker,
        )
        // Re-check on every app-foreground (cold launch AND warm
        // resume), not just process onCreate. HttpUpdateChecker has
        // its own six-hour minInterval throttle, so daily users hit
        // the network at most once per day; the lifecycle observer
        // just ensures users who keep the Talon process alive for
        // days (warm-resume only) still get the prompt eventually.
        // ProcessLifecycleOwner's ON_START fires on first Activity
        // start as well, so this also covers the initial cold-launch
        // case — no separate fire-on-create launch needed.
        androidx.lifecycle.ProcessLifecycleOwner.get().lifecycle.addObserver(
            object : androidx.lifecycle.DefaultLifecycleObserver {
                override fun onStart(owner: androidx.lifecycle.LifecycleOwner) {
                    appScope.launch {
                        val m = httpChecker.check()
                        if (m != null) updateState.onManifest(m)
                    }
                    appScope.launch {
                        if (::repo.isInitialized) runCatching { repo.refreshBlocked() }
                    }
                    if (::reinsRepo.isInitialized) reinsRepo.resumed()
                }
            },
        )

        // Pick the ship to open with — the most-recently-active one,
        // or the single saved ship if exactly one exists, or the
        // first in the list as a safe fallback.
        val initialShip = sessionStore.activeShip()
            ?: sessionStore.all().firstOrNull()?.ship
        refreshAllShips()
        // Always instantiate the ship-scoped fields so downstream code
        // can `lateinit` access them. When no ship is saved we fall
        // through to a synthetic "none" bucket — the UI shows the
        // login screen before anyone touches these values.
        val shipForInit = initialShip ?: "none"
        buildShipScoped(shipForInit)
        // Process-wide UiSettings. railVisibility is per-ship and
        // retargetted by AndroidUiSettings.rebindDb on every ship
        // switch (see buildShipScoped); other fields are SharedPrefs-
        // backed and survive switches as-is. The instance itself is
        // kept stable so subscribers outside the keyed subtree (e.g.
        // MainActivity's theme accentSettings collect) don't get
        // orphaned.
        uiSettings = io.nisfeb.talon.ui.AndroidUiSettings(
            context = this,
            initialDb = db,
            scope = appScope,
        )
        // Let user-shaped preferences ride %settings to this user's
        // other devices; screen-shaped ones stay local by design.
        runCatching { settingsSync.attachUiSettings(uiSettings, appScope) }
        _activeShip.value = initialShip

        // Phase-2 backstop: WorkManager fires `catchUp` every ~15
        // minutes. Survives force-stop and Doze, which the
        // foreground service doesn't. Idempotent (KEEP policy);
        // calling on every cold start doesn't reset the schedule.
        // Only while no push reaches the phone; TalonApp re-decides
        // when the relay settings or the endpoint change.
        runCatching { CatchUpWorker.follow(this) }
        // The orrery pass while charging and idle; a no-op until the pipe is on.
        OrreryWorker.schedule(this)
        // Where the owner is, on a move: a registration a reboot or an
        // update ended is made again here. A no-op while the switch is off.
        // And only with Orrery on: off, where the owner is goes nowhere.
        if (aiSettings.state.value.orreryOn()) runCatching { io.nisfeb.talon.orrery.LocationWatch.resume(this) }
        if (aiSettings.state.value.orreryOn()) runCatching { io.nisfeb.talon.orrery.HealthWatch.resume(this) }
        // The ship's own pushes here, and the time-to-leave alarm that
        // stands behind its leave push. A no-op with no ship, no UnifiedPush
        // distributor, or no grubbery push on the ship.
        ensureShipPushes()
        // Off, the plan is not read: the half-hourly poll went on waking the
        // phone for nothing after Orrery was turned off.
        if (aiSettings.state.value.orreryOn()) runCatching { io.nisfeb.talon.orrery.LeaveAlarm.schedule(this) }
        else runCatching { io.nisfeb.talon.orrery.LeaveAlarm.stop(this) }


        // User loops — headless scheduled agent runs. Ship-scoped deps
        // resolved lazily (getDb/getRepo/getEmbedder), so a ship switch
        // is picked up on the next run rather than captured.
        loops = io.nisfeb.talon.ai.Loops(
            context = this,
            sessionStore = sessionStore,
            getDb = { db },
            getRepo = { repo },
            getEmbedder = { searchEmbedderClient },
            aiSettings = aiSettings,
            scope = appScope,
            // Lazy — session is built later in onCreate; the receiver path
            // uses it to start the repo headless so write loops can reach
            // the ship on a cold alarm fire.
            getSession = { session },
            getMcpServers = { uiSettings.mcpServers.value },
            getReins = { if (::reinsRepo.isInitialized) reinsRepo else null },
        )

        // AI settings push hook. Originally meant to ride on a
        // commonMain App.kt LaunchedEffect — but Android calls
        // TalonApp.kt, not App.kt, so the wiring never ran here. Every
        // AI feature toggle the phone made stayed local, and a fresh
        // desktop install would scry the ship and find nothing to
        // pull. Bind it explicitly. settingsSync is `lateinit var` and
        // the lambda re-resolves it on every fire, so a ship switch
        // (which rebuilds settingsSync inside buildShipScoped) just
        // routes pushes to the active ship.
        aiSettings.onStateChange = { _, _ ->
            appScope.launch {
                runCatching { settingsSync.pushAiSettings() }
                // Loops can only run with a key; re-arm so adding a key
                // arms the schedule and removing it disarms (see Loops.rearm).
                runCatching { loops.reschedule() }
            }
        }

        // Arm the alarm if the user has enabled it (and re-arm on every
        // app start — belt-and-suspenders against the receiver being killed
        // before it finished re-arming yesterday).
        // Same for loops: re-arm the earliest due loop on every start.
        runCatching { loops.reschedule() }
    }

    /**
     * Build the ship-scoped instances against [ship] and install them.
     * Does not start the repo — callers do that explicitly.
     *
     * If a previous ship's instances are alive, hand them to
     * [scheduleShipScopedTeardown] for delayed close. We can't close
     * the old AppDatabase synchronously here because the UI is still
     * collecting Flows from `app.db` until `_activeShip.value` flips
     * and `key(loggedInShip) { … }` re-keys the tree — closing the
     * pool out from under live collectors throws SQLiteException
     * spam. The deferred close gives the recomposition a frame or two
     * to drop the old subscribers, then reclaims the pool — fixing
     * the `SQLiteConnectionPool: connection was leaked` warning that
     * fired on every ship-switch.
     */
    private var shipPushMove: kotlinx.coroutines.Job? = null

    /** The current repo's lapsed-login watch, replaced with the repo on a ship switch. */
    private var lapseWatch: kotlinx.coroutines.Job? = null

    /** The current repo's thirty-minute silence watch ([io.nisfeb.talon.ui.watchShipSilence]), replaced with it. */
    private var silenceWatch: kotlinx.coroutines.Job? = null

    /**
     * A network this app may use, and one that reaches the internet. Doze,
     * Data Saver and no signal leave the app none: the ship is not out of
     * reach then, the phone is.
     */
    private fun online(): Boolean = runCatching {
        val cm = getSystemService(android.net.ConnectivityManager::class.java)
        cm.getNetworkCapabilities(cm.activeNetwork)
            ?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
    }.getOrDefault(true)

    /** When the signed-out notice posts and goes, across each ship's repos. */
    private val lapseNotices = io.nisfeb.talon.ui.screens.LapseNotices()

    /**
     * Notifications from the ship itself, where its %trunk can (wire 11):
     * once a test push from the ship reaches this phone, the phone leaves
     * the public relay ([io.nisfeb.talon.notify.moveToShipPush]). Tried each
     * time the ship's stream comes up, until it has an answer; one that
     * could not be tried (no connection) waits for the next.
     */
    /**
     * Signing out of or forgetting [ship]: nothing pushes here for it any
     * more, from grubbery, the relay or the ship's own %trunk. A
     * notification for a ship no longer signed in has nowhere right to
     * land, and the trunk's went on with no way to stop it. Best effort,
     * with the saved cookie, since the session itself goes next; the
     * device's own records go either way.
     */
    private fun stopPushesFor(ship: String) {
        runCatching { io.nisfeb.talon.notify.ShipPushes.forget(this, ship) }
        val saved = sessionStore.all().firstOrNull { it.ship == ship }
        val deviceId = relaySettings.deviceIdFor(ship)
        appScope.launch {
            // Kept when the relay did not take it: cleared, nothing could
            // ever stop its pushes. A hint for this ship asks again
            // (TalonMessagingReceiver).
            if (deviceId.isNotBlank() &&
                io.nisfeb.talon.notify.RelayClient(http = ktorHttp, endpoint = { relaySettings.endpoint.value })
                    .unregister(deviceId, io.nisfeb.talon.notify.RelayClient.REASON_FORGOTTEN)
            ) {
                relaySettings.clearDeviceIdFor(ship)
            }
            io.nisfeb.talon.notify.forgetShipPush(ship, relaySettings) { body ->
                saved?.let { io.nisfeb.talon.notify.pokeTrunkSignedOut(it, body, ktorHttp) }
            }
        }
    }

    private fun startShipPushMove(ship: String, shipRepo: TlonChatRepo) {
        shipPushMove?.cancel()
        val tokens = io.nisfeb.talon.notify.UnifiedPushTokenProvider(this)
        val ports = io.nisfeb.talon.notify.ShipPushPorts(
            trunkWire = { shipRepo.trunkWire() },
            poke = { body -> shipRepo.pokeRaw(io.nisfeb.talon.call.TrunkWire.AGENT, io.nisfeb.talon.notify.TrunkPush.MARK, body) },
            register = { id -> tokens.token()?.let { io.nisfeb.talon.notify.TrunkPush.register(id, it, tokens.caps) } },
            relayUnregister = { id ->
                io.nisfeb.talon.notify.RelayClient(http = ktorHttp, endpoint = { relaySettings.endpoint.value })
                    .unregister(id, io.nisfeb.talon.notify.RelayClient.REASON_SHIP_PUSH)
            },
            newId = { java.util.UUID.randomUUID().toString() },
        )
        shipPushMove = appScope.launch {
            io.nisfeb.talon.notify.keepMovingToShipPush(
                ship, relaySettings, ports, shipRepo.bootstrapping,
                trunkArrived = io.nisfeb.talon.call.TrunkArrivals.arrived.filter { it == ship }.map { },
            ) {
                android.util.Log.i("Talon", "ship push for $ship: $it")
            }
        }
    }

    /**
     * New messages, DM requests and group invites, for the life of
     * [ship]'s repo rather than a screen's. Set by TalonApp's screen, they
     * went with it: a stream the sync service kept (started at boot, or
     * Talon swiped from recents) notified nobody. The ship, its database
     * and its notices are this repo's own, since a dying repo still hears
     * for a moment after a switch.
     */
    /** Who can reach the owner, and when, read as each alert comes. The first ship is built before the settings are. */
    fun reach(): io.nisfeb.talon.ui.ReachSettings =
        if (::uiSettings.isInitialized) uiSettings.reach.value else io.nisfeb.talon.ui.ReachSettings()

    private val blockedPrefs by lazy { getSharedPreferences("talon.blocked_ships", MODE_PRIVATE) }
    private var blockedPersistJob: kotlinx.coroutines.Job? = null

    /**
     * Ships blocked on [forShip]'s `%chat`: uses the live repo when active and
     * loaded, falling back to the persisted per-ship cache for cold-start pushes
     * and non-active ships.
     */
    fun blockedShipsFor(forShip: String?): Set<String> {
        val target = forShip ?: _activeShip.value
        if (::repo.isInitialized && (forShip == null || forShip == _activeShip.value)) {
            repo.blockedShips.value?.let { return it }
        }
        return if (target.isNullOrBlank()) emptySet()
        else blockedPrefs.getStringSet(target, emptySet())?.toSet().orEmpty()
    }

    private fun listenForAlerts(ship: String, shipRepo: TlonChatRepo, shipDb: AppDatabase) {
        val notices = io.nisfeb.talon.notify.NoticeRepo(shipDb.notices(), appScope)
        // Persist each ship's blocked set so cold-start UnifiedPush hints and
        // non-active ships still suppress blocked alerts before bootstrap finishes.
        blockedPersistJob?.cancel()
        blockedPersistJob = appScope.launch {
            shipRepo.blockedShips.collect { set ->
                if (set != null) {
                    blockedPrefs.edit().putStringSet(ship, set.toHashSet()).apply()
                }
            }
        }
        suspend fun names() = runCatching { kotlinx.coroutines.withTimeoutOrNull(5_000) { shipDb.contactMapNow() } }.getOrNull()
            ?: io.nisfeb.talon.ui.ContactMap(alwaysPatp = io.nisfeb.talon.ui.ShipNames.alwaysPatp.value)
        shipRepo.messageListener = { m, replyToUs, heard ->
            appScope.launch {
                // On screen is the chat open in front, for the ship signed in now.
                val onScreen = ship == _activeShip.value && m.whom in io.nisfeb.talon.notify.ShownConversation.keys
                if (!shipDb.messageAlerts(m, replyToUs, heard, ship, onScreen)) return@launch
                if (!io.nisfeb.talon.ui.messageReaches(reach(), m.author, io.nisfeb.talon.ui.localMinuteOfDay(), shipRepo.blockedShips.value ?: blockedShipsFor(ship))) return@launch
                val names = names()
                val preview = io.nisfeb.talon.urbit.StoryCache.previewFor(m).replace('\n', ' ').take(160)
                Notifications.showMessage(
                    context = this@TalonApplication,
                    whom = m.whom,
                    forShip = ship,
                    postId = m.id,
                    parentId = m.parentId,
                    title = names.conversationLabel(m.whom),
                    body = if (m.whom.startsWith("~")) preview else "${names.displayName(m.author)}: $preview",
                    sentMs = m.sentMs,
                )
            }
        }
        // A new DM request: there is no open state for one not yet accepted.
        shipRepo.dmInviteListener = { from ->
            appScope.launch {
                val blocked = shipRepo.blockedShips.value ?: blockedShipsFor(ship)
                if (from in blocked) return@launch
                val name = names().displayName(from)
                notices.record(
                    "dm:$from", io.nisfeb.talon.notify.NoticeRepo.DOMAIN_CHAT, "dm-request",
                    name, "wants to message you", "dm:$from",
                )
                // Held, not dropped: it still waits under Requests, and in the notices.
                if (!io.nisfeb.talon.ui.requestReaches(reach(), from, from in shipRepo.bookContacts.value, io.nisfeb.talon.ui.localMinuteOfDay(), blocked)) return@launch
                Notifications.showMessage(
                    context = this@TalonApplication, whom = from, forShip = ship, postId = from, parentId = null,
                    title = name, body = "wants to message you", sentMs = System.currentTimeMillis(),
                )
            }
        }
        // A new group invite. The tap opens Invites, where it can be
        // accepted; the group's own page only offered to ask to join.
        shipRepo.groupInviteListener = { invite ->
            appScope.launch {
                val blocked = shipRepo.blockedShips.value ?: blockedShipsFor(ship)
                if (invite.inviter != null && invite.inviter in blocked) return@launch
                val from = invite.inviter?.let { " from " + names().displayName(it) } ?: ""
                val title = invite.title ?: invite.flag
                notices.record(
                    "invite:${invite.flag}", io.nisfeb.talon.notify.NoticeRepo.DOMAIN_CHAT, "group-invite",
                    title, "invited you to a group$from", "invite:${invite.flag}",
                )
                // Quiet hours hold an invite too, but a favourite's; it still waits under Invites.
                if (!io.nisfeb.talon.ui.messageReaches(reach(), invite.inviter.orEmpty(), io.nisfeb.talon.ui.localMinuteOfDay(), blocked)) return@launch
                Notifications.showMessage(
                    context = this@TalonApplication, whom = "invite:${invite.flag}", forShip = ship, postId = null, parentId = null,
                    title = title, body = "invited you to a group$from", sentMs = System.currentTimeMillis(),
                )
            }
        }
    }

    private fun buildShipScoped(ship: String, afterPriorClose: (() -> Unit)? = null) {
        // A device registered with the relay before it asked what the app
        // understands has said nothing, and gets no read pushes: say it,
        // once a launch. Registering needs the +code; this does not.
        relaySettings.deviceIdFor(ship).takeIf { it.isNotBlank() }?.let { deviceId ->
            // Only when it changed: this ran on every process start, workers'
            // and alarms' too, one request each time to say the same thing.
            val caps = io.nisfeb.talon.notify.UnifiedPushTokenProvider(this@TalonApplication).caps
            val said = getSharedPreferences("talon.relay.caps", MODE_PRIVATE)
            val key = "declared::$deviceId"
            if (said.getString(key, null) != caps.joinToString(",")) {
                appScope.launch {
                    val ok = io.nisfeb.talon.notify.RelayClient(http = ktorHttp, endpoint = { relaySettings.endpoint.value })
                        .declareCaps(deviceId, caps)
                    if (ok) said.edit().putString(key, caps.joinToString(",")).apply()
                }
            }
        }
        val priorDb = if (::db.isInitialized) db else null
        val priorIndexer = if (::embeddingIndexer.isInitialized) embeddingIndexer else null
        val priorRepo = if (::repo.isInitialized) repo else null
        if (::reinsRepo.isInitialized) runCatching { reinsRepo.detach() }

        // A quote waiting in a chat belongs to the ship that picked it.
        io.nisfeb.talon.ui.PendingQuotes.clear()
        db = io.nisfeb.talon.data.createAppDatabase(this, io.nisfeb.talon.data.shipDbName(ship))
        io.nisfeb.talon.ai.AiSpend.dao = db.orrerySent()
        session = UrbitSession(ktorHttp, sessionStore)
        // Re-hydrate the cookie jar + baseUrl from the stored session
        // for this ship (if any). Skips silently for the placeholder
        // "none" ship used pre-login.
        if (ship != "none") runCatching { session.tryRestore(ship) }
        reinsRepo = io.nisfeb.talon.reins.ReinsAiRepo(
            http = session.http,
            scope = appScope,
            aiSettings = aiSettings,
            sessionProvider = { session },
        ).also { r ->
            if (ship != "none") {
                val url = sessionStore.all().firstOrNull { it.ship == ship }?.shipUrl
                    ?: sessionStore.active()?.takeIf { it.ship == ship }?.shipUrl
                if (!url.isNullOrBlank()) r.attach(url, ship)
            }
        }
        // Construct SettingsSyncImpl explicitly so callers below have a
        // typed-as-impl handle (the SettingsSync interface in commonMain
        // is intentionally narrow — push/clear methods etc. live on the
        // impl). repo gets it via constructor param.
        // The one settings store moves to this ship's sync (attached below).
        if (::settingsSync.isInitialized) settingsSync.detachUiSettings()
        settingsSync = io.nisfeb.talon.urbit.SettingsSyncImpl(
            db = db,
            aiSettings = aiSettings,
            rearmLoops = {
                // A loop synced in from another device may change the
                // next-fire time; re-arm the single loop alarm. `loops` is
                // always-on and built before buildShipScoped runs.
                runCatching { loops.reschedule() }
            },
        )
        repo = TlonChatRepo(
            db = db,
            settingsSync = settingsSync,
            notificationHealth = notificationHealth,
            installDefaultApps = true,
            initialPatp = if (ship != "none") ship else "",
        ).also { r ->
            // Here, for the app's lifetime: the screens come and go, and a
            // chat read elsewhere should leave no notification behind.
            r.readListener = { whom -> Notifications.cancelAllForChat(this, whom, forShip = ship) }
            listenForAlerts(ship, r, db)
            // A login that lapsed: TalonApp offers to sign in again (LoginLapses).
            // With Talon not in front, a notice says so, and the sync
            // service's line too.
            // Thirty minutes with nothing from the ship, said once. Its
            // finally takes the old ship's notice back on a switch.
            silenceWatch?.cancel()
            silenceWatch = if (ship == "none") null else appScope.launch {
                io.nisfeb.talon.ui.watchShipSilence(
                    r, ship, online = ::online,
                    post = { title, body -> Notifications.showUnreachable(this@TalonApplication, ship, title, body) },
                    clear = { Notifications.clearUnreachable(this@TalonApplication, ship) },
                )
            }
            lapseWatch?.cancel()
            lapseWatch = appScope.launch {
                var before: Boolean? = null
                r.signedOut.collect { now ->
                    if (now) io.nisfeb.talon.ui.screens.LoginLapses.lapsed(ship)
                    val inFront = androidx.lifecycle.ProcessLifecycleOwner.get().lifecycle
                        .currentStateFlow.value.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)
                    when (lapseNotices.heard(ship, before, now, inFront)) {
                        io.nisfeb.talon.ui.screens.LapseStep.Post -> Notifications.showSignedOut(this@TalonApplication, ship)
                        io.nisfeb.talon.ui.screens.LapseStep.Clear -> Notifications.clearSignedOut(this@TalonApplication, ship)
                        io.nisfeb.talon.ui.screens.LapseStep.None -> Unit
                    }
                    // Not on a new repo's first word: it can come before the
                    // field holds the repo, and the line would read the old one.
                    if (now || before != null) TalonSyncService.refresh(this@TalonApplication)
                    before = now
                }
            }
        }
        startShipPushMove(ship, repo)
        drafts = io.nisfeb.talon.ui.AndroidDraftStore(this, ship)
        menuSeen = io.nisfeb.talon.ui.AndroidMenuSeenStore(this, ship)
        shortcuts = ShortcutsPublisher(this, db, ship)
        embeddingIndexer = io.nisfeb.talon.ai.EmbeddingIndexer(db, embedder, appScope)
        searchEmbedderClient = io.nisfeb.talon.ai.AndroidSearchEmbedderClient(
            db, embedder, embeddingIndexer,
        )

        // Retarget the process-wide AndroidUiSettings.railVisibility
        // flow at the new ship's rail_item_prefs table. Skipped on the
        // first call from onCreate — uiSettings is not yet initialized
        // there; it's built right after the first buildShipScoped
        // returns (with `initialDb = db`).
        if (::uiSettings.isInitialized) {
            (uiSettings as? io.nisfeb.talon.ui.AndroidUiSettings)?.rebindDb(db)
            // A sync is built for every ship moved to, the first signed in
            // to among them, and only the one built at the process's start
            // was given the store. On a new phone the ship's theme, fonts,
            // bubbles and menu order were read at sign-in and put nowhere,
            // and what was changed here went nowhere, until the app was
            // started again (a user, 2026-11-21).
            runCatching { settingsSync.attachUiSettings(uiSettings, appScope) }
        }

        if (priorDb != null || priorIndexer != null) {
            scheduleShipScopedTeardown(priorDb, priorIndexer, priorRepo, afterPriorClose)
        }
    }

    /**
     * Wait for the UI to drop the prior ship's collectors, then stop the
     * prior ship's own work (its repo and embedding indexer) and wait
     * for it, and only then close its `AppDatabase`: the indexer used to
     * be cancelled and the pool closed the same instant, so a page it
     * was writing ran into the close, which is a native crash (see
     * closeAfterWork). Running on appScope (IO supervisor) means the
     * cleanup survives the ship-switch caller returning.
     */
    private fun scheduleShipScopedTeardown(
        priorDb: AppDatabase?,
        priorIndexer: io.nisfeb.talon.ai.EmbeddingIndexer?,
        priorRepo: TlonChatRepo?,
        /** Runs once the database is closed -- the only safe moment to
         *  delete its file, which forgetShip needs. Not run where the
         *  work would not stop and the database was left open: the
         *  pending marker erases it at the next launch instead. */
        afterClose: (() -> Unit)? = null,
    ) {
        appScope.launch {
            delay(2_000)
            val stopWork: suspend () -> Unit = {
                priorRepo?.stopAndJoin()
                priorIndexer?.stopAndJoin()
            }
            val closed = if (priorDb != null) io.nisfeb.talon.data.closeAfterWork(priorDb, stopWork = stopWork)
            else { runCatching { stopWork() }; true }
            if (closed) afterClose?.let { runCatching(it) }
        }
    }

    /**
     * Switch the active ship. Tears down the current repo / shortcuts,
     * rebuilds the ship-scoped instances against [ship], and notifies
     * observers. The calling UI is expected to re-key its tree on
     * [activeShipFlow] so the new ship's data is picked up cleanly.
     *
     * Pass a patp that's already present in [SessionStore]. For a fresh
     * login, save the session first (via `session.login`) and THEN
     * call this.
     */
    fun switchShip(ship: String) {
        if (ship == _activeShip.value) return
        runCatching { repo.stop() }
        runCatching { shortcuts.stop() }
        sessionStore.setActive(ship)
        buildShipScoped(ship)
        refreshAllShips()
        // Process-wide home-list cache is ship-specific. Flush so the
        // new ship's first paint doesn't briefly show the prior ship's
        // rows / previews / counts.
        io.nisfeb.talon.ui.screens.resetHomeListSnapshot()
        _activeShip.value = ship
        ensureShipPushes()
    }

    /**
     * The ship's own pushes for the ship now active. Only the one active
     * at the process's start was subscribed: after a switch, a new sign-in
     * or a sign-out to another ship, its reminders never reached the phone.
     */
    private fun ensureShipPushes() {
        runCatching { io.nisfeb.talon.notify.ShipPushes.ensure(this) }
    }

    /**
     * Signal a sign-out for the currently active ship. Stops the
     * current repo / shortcuts and falls back to the next saved ship
     * (if any). If none remain, leaves the app unbound so the UI can
     * show the login screen.
     */
    fun signOutActive() {
        _activeShip.value?.let { stopPushesFor(it) }
        runCatching { repo.stop() }
        runCatching { shortcuts.stop() }
        session.logout()
        refreshAllShips()
        io.nisfeb.talon.ui.screens.resetHomeListSnapshot()
        val next = sessionStore.activeShip() ?: sessionStore.all().firstOrNull()?.ship
        if (next != null) {
            buildShipScoped(next)
            sessionStore.setActive(next)
            _activeShip.value = next
            ensureShipPushes()
        } else {
            // Leave the lateinit fields pointing at the previous "none"
            // placeholder; the tree won't touch them while it renders
            // the login screen.
            if (::reinsRepo.isInitialized) runCatching { reinsRepo.detach() }
            _activeShip.value = null
        }
    }

    /**
     * Drop [ship]'s saved session, optionally taking its cached data
     * with it.
     *
     * Works for any saved ship, not only the active one: the switcher
     * lists them all, and somebody clearing out an account they no
     * longer use should not have to switch into it first.
     *
     * The database is closed before the files go. Deleting underneath
     * an open connection leaves Room holding a handle to something
     * that is not there any more, and the next query then fails in a
     * way that has nothing to do with signing out.
     */
    fun forgetShip(ship: String, alsoData: Boolean) {
        val wasActive = ship == _activeShip.value
        stopPushesFor(ship)
        val erase: () -> Unit = {
            if (alsoData) {
                shipDataEraser.erase(ship)
                    .onFailure { android.util.Log.w("Talon", "erase $ship failed", it) }
            }
        }
        if (wasActive) {
            runCatching { repo.stop() }
            runCatching { shortcuts.stop() }
            session.logout()
        }
        runCatching { sessionStore.remove(ship) }
        runCatching { io.nisfeb.talon.ui.SecureInfinitumPortalSessionStore.clearForShip(ship) }
        refreshAllShips()
        io.nisfeb.talon.ui.screens.forgetHomeListSnapshot(ship)
        if (!wasActive) {
            // Its database is not open. Erase now — on appScope rather
            // than the caller: the switcher calls this on the main
            // thread, and deleteDatabase plus file deletes are not
            // frame-sized work.
            appScope.launch { erase() }
            return
        }
        // The active ship's database is still being read by the mounted
        // tree, and is closed on the same deferred path a switch uses --
        // the file's own KDoc on buildShipScoped says why a synchronous
        // close here crashes. Erasing has to wait for that close, or on
        // Android the file is deleted out from under the pool. The
        // marker is the record in case the process dies first; the
        // replay in onCreate finishes it.
        if (alsoData) shipDataEraser.markPending(ship)
        val dying = db
        val dyingIndexer = if (::embeddingIndexer.isInitialized) embeddingIndexer else null
        val dyingRepo = if (::repo.isInitialized) repo else null
        val next = sessionStore.activeShip() ?: sessionStore.all().firstOrNull()?.ship
        if (next != null) {
            buildShipScoped(next, afterPriorClose = erase)
            sessionStore.setActive(next)
            _activeShip.value = next
            ensureShipPushes()
        } else {
            if (::reinsRepo.isInitialized) runCatching { reinsRepo.detach() }
            _activeShip.value = null
            scheduleShipScopedTeardown(dying, dyingIndexer, dyingRepo, afterClose = erase)
        }
    }

    /**
     * After a fresh successful login for [ship], rebuild ship-scoped
     * state and make it active. Mirrors [switchShip] but tolerates
     * the case where the ship just became known.
     */
    fun onShipLoggedIn(ship: String) {
        // Its signed-out notice goes. A ship signed in while another was
        // open gets a new repo, which never says it is signed in again.
        lapseNotices.signedIn(ship)
        Notifications.clearSignedOut(this, ship)
        // Signed in again to the ship already open: it takes the new cookie
        // and reconnects. Rebuilt, its new repo was never started, since
        // the active ship did not change and nothing ran start again, and
        // the old one was stopped: "not connected" on every screen.
        if (ship == _activeShip.value) {
            runCatching { session.tryRestore(ship) }
            repo.forceReconnect()
            if (::reinsRepo.isInitialized) {
                val url = sessionStore.all().firstOrNull { it.ship == ship }?.shipUrl
                    ?: sessionStore.active()?.takeIf { it.ship == ship }?.shipUrl
                if (!url.isNullOrBlank()) reinsRepo.attach(url, ship, forceRefresh = true)
                else reinsRepo.resumed(force = true)
            }
            return
        }
        runCatching { repo.stop() }
        runCatching { shortcuts.stop() }
        buildShipScoped(ship)
        sessionStore.setActive(ship)
        refreshAllShips()
        io.nisfeb.talon.ui.screens.resetHomeListSnapshot()
        _activeShip.value = ship
        ensureShipPushes()
    }

    private fun refreshAllShips() {
        _allShips.value = sessionStore.all().map { it.ship }
    }

}
