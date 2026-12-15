package io.nisfeb.talon

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.window.ComposeUIViewController
import androidx.compose.ui.uikit.OnFocusBehavior
import io.nisfeb.talon.ai.IosEmbedder
import io.nisfeb.talon.ai.IosEmbeddingIndexer
import io.nisfeb.talon.ai.IosLoopScheduler
import io.nisfeb.talon.ai.IosSearchEmbedderClient
import io.nisfeb.talon.ai.createAiSettings
import io.nisfeb.talon.call.IosAudioDevices
import io.nisfeb.talon.call.IosCallEngineProvider
import io.nisfeb.talon.call.IosCallSoundPlayer
import io.nisfeb.talon.call.IosPeerLinkFactory
import io.nisfeb.talon.call.NativeRtcFactory
import io.nisfeb.talon.compose.App
import io.nisfeb.talon.compose.LiveShipHandles
import io.nisfeb.talon.data.AppDatabase
import io.nisfeb.talon.data.IosShipDataEraser
import io.nisfeb.talon.data.createAppDatabase
import io.nisfeb.talon.notify.IosNotifier
import io.nisfeb.talon.notify.IosPushTokenProvider
import io.nisfeb.talon.ui.IosDraftStore
import io.nisfeb.talon.ui.createUiSettings
import io.nisfeb.talon.ui.theme.IosThemePreference
import io.nisfeb.talon.update.UpdateInstallerHook
import io.nisfeb.talon.update.UpdateManifest
import io.nisfeb.talon.update.UpdateRuntime
import io.nisfeb.talon.update.UpdateState
import io.nisfeb.talon.urbit.SettingsSyncImpl
import io.nisfeb.talon.urbit.createSessionStore
import io.nisfeb.talon.util.IosFiles
import io.nisfeb.talon.util.backgroundExceptionHandler
import io.nisfeb.talon.util.createAppHttpClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import platform.Foundation.NSLock
import platform.UIKit.UIViewController

/**
 * iOS entry point. The Xcode host (iosApp) calls
 * `MainViewControllerKt.MainViewController(rtc:models:)` and embeds the
 * returned controller. Wires the six required App() dependencies with iOS-backed
 * impls; the rest take their commonMain defaults.
 *
 * Persistence today: session, assistant settings, and theme survive
 * restart (JSON under Application Support). UI settings use the in-memory default
 * (persistence pending — it needs the per-ship rail-visibility DB
 * projection). Update install is a no-op — App Store owns updates.
 * The semantic-search embedder uses Apple's built-in NaturalLanguage
 * `NLEmbedding` (512-dim, zero binary cost), local triage uses Apple's
 * system model / llama.cpp, and scheduled loops run both while open and in
 * the background via `IosLoopScheduler` (`BGTaskScheduler`).
 */
fun MainViewController(rtc: NativeRtcFactory?, models: io.nisfeb.talon.orrery.NativeModelFactory?): UIViewController {
    // The orrery triage's models live in Swift; the ladder asks this.
    io.nisfeb.talon.orrery.IosModels.factory = models
    // Kotlin/Native terminates on any exception that escapes to a foreign
    // (GCD) frame — Apple review hit that as an undiagnosable SIGABRT
    // crash-loop, and the .ips logs carry no Kotlin frames. Write the
    // real stack to last-crash.txt before the runtime aborts. IosFiles
    // keeps it in Application Support, not Documents, so it is not in the
    // Files app: read it from the app container (Xcode's Devices window).
    // A crash while the device is locked writes nothing.
    @OptIn(kotlin.experimental.ExperimentalNativeApi::class)
    setUnhandledExceptionHook { t ->
        val report = "Groundwire ${TalonBuild.versionName} uncaught: $t\n${t.stackTraceToString()}"
        println(report)
        IosFiles.write("last-crash.txt", report)
    }
    val http = createAppHttpClient()
    val imageDownloader = io.nisfeb.talon.ui.IosImageDownloader(http)
    val relaySettings = io.nisfeb.talon.ui.StoredRelaySettings(io.nisfeb.talon.ui.IosTextStore("relay.json"))
    val sessionStore = createSessionStore()
    val aiSettings = createAiSettings()
    val themePreference = IosThemePreference()
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + backgroundExceptionHandler)
    // Digest has no scheduler on iOS (gated off in Capabilities), but
    // %settings sync still needs a sink for the bucket.

    val updateState = UpdateState(
        scope = scope,
        runtime = object : UpdateRuntime {
            override fun installedVersionCode(): Int = TalonBuild.versionCode
            override fun supportedSdk(): Int = Int.MAX_VALUE
        },
        installer = object : UpdateInstallerHook {
            override suspend fun download(
                manifest: UpdateManifest,
                onProgress: (Int) -> Unit,
                onReady: (String) -> Unit,
                onFailure: (String) -> Unit,
            ) {
                onFailure("In-app update isn't available on iOS — updates come from the App Store.")
            }

            override fun install(apkPath: String) {
                // No sideload on iOS.
            }

            override val readyHint = ""

        },
    )

    // Built ONCE, outside the composable. Constructed inline in the
    // App(...) call these were re-created on every recomposition, and
    // App keys its PartyLine on the factory — so a recomposition minted
    // a NEW PartyLine while the old one stayed connected with no UI,
    // and re-entering the group joined a second time: two audio lines
    // and an echo. Desktop never had this: its factory is an object.
    val callEngineProvider = rtc?.let { IosCallEngineProvider(it) }
    val peerLinkFactory = rtc?.let { IosPeerLinkFactory(it) }
    // Built once, like the factories above: anything constructed inside
    // the composable lambda is rebuilt on recomposition.
    val drafts = IosDraftStore { sessionStore.activeShip() }
    val shipDataEraser = IosShipDataEraser()
    val audioDevices = IosAudioDevices()
    val callSounds = IosCallSoundPlayer()
    val pushTokenProvider = IosPushTokenProvider()
    val notifier = IosNotifier()
    val embedder = IosEmbedder()
    // Memoize the mounted ship's Room DB and track live App() handles so
    // IosLoopScheduler reuses the exact same AppDatabase, TlonChatRepo, and
    // UrbitSession while the UI process is alive instead of opening a second
    // SQLite handle and Eyre channel.
    val liveLock = NSLock()
    var memoizedDbShip: String? = null
    var memoizedDb: AppDatabase? = null
    var liveShipHandles: LiveShipHandles? = null

    val createDb: (String) -> AppDatabase = { shipKey ->
        liveLock.lock()
        try {
            val existing = memoizedDb
            if (existing != null && memoizedDbShip == shipKey) {
                existing
            } else {
                createAppDatabase(shipKey).also { created ->
                    memoizedDbShip = shipKey
                    memoizedDb = created
                }
            }
        } finally {
            liveLock.unlock()
        }
    }

    val onLiveShip: (LiveShipHandles?) -> Unit = { handles ->
        liveLock.lock()
        try {
            if (handles != null) {
                liveShipHandles = handles
                memoizedDbShip = handles.ship
                memoizedDb = handles.db
            } else {
                val previousDb = liveShipHandles?.db
                liveShipHandles = null
                // Clear memoizedDb only when it is the disposing ship's DB
                // (not a newly-created DB from an in-progress ship switch).
                if (previousDb != null && memoizedDb === previousDb) {
                    memoizedDb = null
                    memoizedDbShip = null
                }
            }
        } finally {
            liveLock.unlock()
        }
    }

    IosLoopScheduler.attach(
        sessionStore = sessionStore,
        aiSettings = aiSettings,
        embedder = embedder,
        getDb = { ship ->
            liveLock.lock()
            try {
                liveShipHandles?.takeIf { it.ship == ship }?.db
                    ?: memoizedDb?.takeIf { memoizedDbShip == ship }
            } finally {
                liveLock.unlock()
            }
        },
        getRepo = { ship ->
            liveLock.lock()
            try {
                liveShipHandles?.takeIf { it.ship == ship }?.repo
            } finally {
                liveLock.unlock()
            }
        },
        getSession = { ship ->
            liveLock.lock()
            try {
                liveShipHandles?.takeIf { it.ship == ship }?.session
            } finally {
                liveLock.unlock()
            }
        },
    )
    IosAppLifecycle.observe()
    // Moves are heard with the app closed: listen again as it starts.
    io.nisfeb.talon.orrery.IosLocationWatch.resume()
    // The keyboard is the app's business, not the controller's. Every
    // screen pads for safe drawing, which on iOS counts the keyboard, so
    // a controller that ALSO lifted the view made room twice: the space
    // it left behind is the white band under a dismissed keyboard.
    val contactsImporter = io.nisfeb.talon.ui.IosDeviceContactsImporter()
    val textSharer = io.nisfeb.talon.ui.IosTextSharer()
    return ComposeUIViewController(configure = { onFocusBehavior = OnFocusBehavior.DoNothing }) {
        CompositionLocalProvider(
            io.nisfeb.talon.ui.LocalDeviceContactsImporter provides contactsImporter,
            io.nisfeb.talon.ui.LocalTextSharer provides textSharer,
        ) {
        io.nisfeb.talon.ui.IosBackSwipeHost(themePreference) {
        App(
            http = http,
            sessionStore = sessionStore,
            shipDataEraser = shipDataEraser,
            aiSettings = aiSettings,
            createDb = createDb,
            onLiveShip = onLiveShip,
            drafts = drafts,
            updateState = updateState,
            themePreference = themePreference,
            // Without these two iOS fell back to in-memory defaults:
            // folders were created into a null sink and never appeared,
            // and every per-device preference reset on relaunch.
            createSettingsSync = { db ->
                SettingsSyncImpl(
                    db = db,
                    aiSettings = aiSettings,
                )
            },
            createUiSettings = { db -> createUiSettings(db, scope) },
            // Media comes from the Xcode target, where WebRTC lives as
            // a Swift Package. Null keeps calls dark — App() gates the
            // controller on it, so a host that hasn't wired the engine
            // shows no call button rather than a broken one.
            callEngineProvider = callEngineProvider,
            peerLinkFactory = peerLinkFactory,
            audioDevices = audioDevices,
            callProximity = io.nisfeb.talon.call.IosCallProximity,
            callSounds = callSounds,
            // PushKit VoIP token → relay, so a backgrounded phone
            // gets an APNs VoIP ring. The token itself arrives from
            // CallPush.swift via IosVoipBridge.
            pushTokenProvider = pushTokenProvider,
            appIconBadge = io.nisfeb.talon.notify.IosAppIconBadge,
            appForeground = IosAppLifecycle.foreground,
            notifier = notifier,
            createSearchEmbedderClient = { db ->
                IosSearchEmbedderClient(
                    db = db,
                    embedder = embedder,
                    indexer = IosEmbeddingIndexer(db = db, embedder = embedder),
                )
            },
            loopScheduler = IosLoopScheduler,
            // Without one the viewer hid its download: nothing could save.
            imageDownloader = imageDownloader,
            // These two were left to App's in-memory defaults and forgot
            // themselves on every launch: the relay's endpoint and device
            // ids, and the drawer's seen dots.
            relaySettings = relaySettings,
            createMenuSeen = { s -> io.nisfeb.talon.ui.StoredMenuSeenStore(io.nisfeb.talon.ui.IosTextStore(io.nisfeb.talon.ui.menuSeenFileName(s))) },
            locationControl = io.nisfeb.talon.orrery.IosLocationWatch.control,
        )
        }
        }
    }
}
