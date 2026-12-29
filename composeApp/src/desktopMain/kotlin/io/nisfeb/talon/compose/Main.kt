package io.nisfeb.talon.compose

import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.window.Notification
import androidx.compose.ui.window.Tray
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberTrayState
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import io.nisfeb.talon.notify.Notifier
import io.nisfeb.talon.notify.SystemNotifier
import org.jetbrains.skia.Image as SkiaImage
import io.nisfeb.talon.ai.AiSettingsRepository
import io.nisfeb.talon.ai.createAiSettings
import io.nisfeb.talon.ui.DesktopUiSettings
import io.nisfeb.talon.ui.UiSettings
import io.nisfeb.talon.ui.theme.DesktopThemePreference
import io.nisfeb.talon.ui.theme.ThemePreference
import io.nisfeb.talon.data.AppDatabase
import io.nisfeb.talon.data.DatabaseOpenTimeoutException
import io.nisfeb.talon.data.createAppDatabase
import io.nisfeb.talon.ui.DraftStore
import io.nisfeb.talon.update.DesktopUpdateInstaller
import io.nisfeb.talon.update.HttpUpdateChecker
import io.nisfeb.talon.update.UpdateRuntime
import io.nisfeb.talon.update.UpdateState
import io.nisfeb.talon.util.AppDirs
import io.nisfeb.talon.util.Log
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.io.File
import java.util.Properties
import io.nisfeb.talon.urbit.SessionStore
import io.nisfeb.talon.urbit.SettingsSync
import io.nisfeb.talon.urbit.SettingsSyncImpl
import io.nisfeb.talon.urbit.createSessionStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import io.ktor.client.HttpClient
import io.nisfeb.talon.util.createAppHttpClient
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * Desktop counterpart to the Android `TalonComposeApp` class. Holds
 * everything that should outlive a single composition + tears it
 * down cleanly when the window closes. Without [shutdown], closing
 * the window leaks:
 *   - the OkHttp dispatcher's executor service (non-daemon threads
 *     keep the JVM alive)
 *   - the connection pool (sockets stay open until server timeout)
 *   - the UpdateState supervisor scope
 *   - SQLite WAL handles (can race on rapid restart)
 * Symptom: the window vanishes but the process lingers in `ps -ef`
 * for up to 60s, sometimes indefinitely if SSE keeps a thread
 * parked.
 */
private class DesktopAppGraph {
    // OkHttp client for the desktop-only leaf consumers (image
    // downloader). The session/repo/UI path uses [ktorHttp] instead.
    val http: OkHttpClient = io.nisfeb.talon.util.sharedOkHttp
    // Shared multiplatform HTTP client threaded into common (UrbitSession,
    // TlonChatRepo, link previews). Ktor over an OkHttp engine on desktop.
    val ktorHttp: HttpClient = createAppHttpClient()
    val sessionStore: SessionStore = createSessionStore()
    /** The comet Talon runs on this machine, if the user set one up. */
    val localShip = io.nisfeb.talon.comet.DesktopLocalShip(ktorHttp)
    val aiSettings: AiSettingsRepository = createAiSettings()
    val themePreference: ThemePreference = DesktopThemePreference()
    val relaySettings: io.nisfeb.talon.notify.RelaySettings =
        io.nisfeb.talon.ui.StoredRelaySettings(io.nisfeb.talon.ui.JvmUiSettingsStore(File(io.nisfeb.talon.util.AppDirs.userData, "relay.json")))
    val lastOpenChatStore: io.nisfeb.talon.notify.LastOpenChatStore =
        io.nisfeb.talon.notify.DesktopLastOpenChatStore()
    // On disk, a file per ship as on iOS: held in memory, every draft was
    // lost on quit or an update. Written off the main thread and in
    // order, since a save comes with every keystroke.
    private val draftWrites = java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it, "talon-drafts").apply { isDaemon = true } }
    val drafts: DraftStore = io.nisfeb.talon.ui.FileDraftStore(
        activeShip = { sessionStore.activeShip() },
        read = { io.nisfeb.talon.ui.JvmUiSettingsStore(File(io.nisfeb.talon.util.AppDirs.userData, it)).read() },
        write = { name, text ->
            draftWrites.execute {
                runCatching { io.nisfeb.talon.ui.JvmUiSettingsStore(File(io.nisfeb.talon.util.AppDirs.userData, name)).write(text) }
                    .onFailure { io.nisfeb.talon.util.Log.w("Drafts", "could not keep a draft: ${it.message}") }
            }
        },
    )

    private val updateScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    init {
        // Eager smoke-test open against the ship we'll first land on,
        // closed immediately. Surfaces DatabaseOpenTimeoutException to
        // main()'s catch arms (so the friendly "data dir unavailable"
        // dialog still fires when a home-dir mount is wedged) before
        // the App composition mounts. The App's key(shipKey) block
        // reopens the same file moments later.
        val probe = createAppDatabase(sessionStore.activeShip() ?: "__loggedout__")
        runCatching { probe.close() }
    }

    // Per-ship UiSettings factory. App.kt invokes this inside its
    // key(shipKey) block so the rail-visibility flow is bound to the
    // active ship's `rail_item_prefs` Room table — without per-ship
    // construction the flow would either be stuck on the first ship's
    // DB or contend with the App composition's per-ship handle on the
    // same SQLite file.
    val createUiSettings: (AppDatabase) -> UiSettings = { db ->
        DesktopUiSettings(db = db, scope = updateScope)
    }

    // Tracks the currently-mounted db so window-close shutdown can
    // synchronously flush WAL — the daemon-thread close in App's
    // DisposableEffect runs on a 2s delay and may not finish before
    // exitProcess fires.
    @Volatile var currentDb: AppDatabase? = null
    /** Stops the signed-in ship's work and waits for it; App hands it over (onShipWork). */
    @Volatile var stopShipWork: (suspend () -> Unit)? = null
    val createDb: (String) -> AppDatabase = { shipKey ->
        createAppDatabase(shipKey).also { currentDb = it }
    }
    val createSettingsSync: (AppDatabase) -> SettingsSync = { db ->
        SettingsSyncImpl(
            db = db,
            aiSettings = aiSettings,
            // Desktop has no AlarmManager equivalent wired, so the
            // digest doesn't actually fire here. The callback's a no-op
            // until that subsystem ports.
        )
    }

    private val updateChecker: HttpUpdateChecker = run {
        // Update checks: at launch and every hour while Talon runs, the
        // network asked at most every six hours (the timestamp and last
        // manifest persist in AppDirs, so relaunching does not re-ask
        // GitHub while still re-offering an already-known update).
        val updatePrefs = File(AppDirs.userData, "update.properties")
        val updateManifestCache = File(AppDirs.userData, "update-manifest.json")
        val readLastChecked: () -> Long = {
            runCatching {
                if (updatePrefs.exists()) {
                    Properties().apply { updatePrefs.inputStream().use { load(it) } }
                        .getProperty("last_http_check_ms")?.toLongOrNull() ?: 0L
                } else 0L
            }.getOrElse { 0L }
        }
        val writeLastChecked: (Long) -> Unit = { ms ->
            runCatching {
                val p = Properties().apply {
                    if (updatePrefs.exists()) updatePrefs.inputStream().use { load(it) }
                    setProperty("last_http_check_ms", ms.toString())
                }
                updatePrefs.outputStream().use { p.store(it, "Talon update check timestamp") }
            }.onFailure { Log.w("UpdateChecker", "couldn't persist last-check ts: ${it.message}") }
        }
        val readCachedManifest: () -> String? = {
            runCatching {
                if (updateManifestCache.exists()) updateManifestCache.readText() else null
            }.getOrNull()
        }
        val writeCachedManifest: (String) -> Unit = { body ->
            runCatching {
                updateManifestCache.parentFile?.mkdirs()
                updateManifestCache.writeText(body)
            }.onFailure { Log.w("UpdateChecker", "couldn't persist update manifest: ${it.message}") }
        }
        HttpUpdateChecker(
            http = ktorHttp,
            url = "https://github.com/nisfeb/talon/releases/latest/download/latest.json",
            now = { System.currentTimeMillis() },
            lastCheckedAtMs = readLastChecked,
            recordCheckedAt = writeLastChecked,
            minIntervalMs = io.nisfeb.talon.update.UPDATE_MIN_INTERVAL_MS,
            readCachedManifest = readCachedManifest,
            writeCachedManifest = writeCachedManifest,
        )
    }

    val updateState: UpdateState = UpdateState(
        scope = updateScope,
        // Use the real packaged versionCode so the banner only fires
        // when the manifest is genuinely newer than what's running.
        // supportedSdk stays MAX_VALUE — Android SDK gating is
        // meaningless on desktop builds.
        runtime = object : UpdateRuntime {
            override fun installedVersionCode(): Int = io.nisfeb.talon.TalonBuild.versionCode
            override fun supportedSdk(): Int = Int.MAX_VALUE
        },
        installer = DesktopUpdateInstaller(
            http = ktorHttp,
            updatesDir = File(AppDirs.userData, "updates"),
            quit = { ExitPolicy.exitAfterShutdown { shutdown() } },
        ),
        checker = updateChecker,
    )

    init {
        updateScope.launch {
            io.nisfeb.talon.update.keepCheckingForUpdates(updateChecker, io.nisfeb.talon.update.UPDATE_RECHECK_MS, updateState::onManifest)
        }
    }

    fun shutdown() {
        // Best-effort teardown. Order matters:
        //  1. Cancel update scope so its in-flight HTTP calls bail.
        //  2. Hang up a call in progress (3s at most), then
        //     cancel the ship's requests, which run on ktorHttp's own
        //     dispatcher. Then cancelAll() on the shared one, which
        //     pictures and the image downloader use.
        //  3. shutdownNow() then awaitTermination(2s).
        //     OkHttp 4.x's Dispatcher constructs its executor with
        //     a NON-daemon thread factory (verified against
        //     OkHttp 4.12 source — Util.threadFactory(name, false)).
        //     A worker mid-Socket.read on a synchronous execute()
        //     only unwinds when the underlying socket closes;
        //     shutdownNow interrupts but doesn't always reach the
        //     blocking syscall. Without awaitTermination the JVM
        //     stays alive waiting for the non-daemon worker.
        //     2s is the cap before we give up and let the daemon-
        //     wrapped exitProcess in Main.kt force-kill.
        //  4. Evict the connection pool.
        //  5. Close Room — synchronous WAL flush, must complete.
        //     The current ship's db is captured by `currentDb` from
        //     the App composition; closing here ensures WAL flush even
        //     if the App's deferred-close daemon hasn't fired yet.
        runCatching { updateScope.cancel() }
        runCatching { ExitPolicy.stopRequests(ktorHttp) }
        runCatching { http.dispatcher.cancelAll() }
        runCatching {
            val exec = http.dispatcher.executorService
            exec.shutdownNow()
            exec.awaitTermination(2, TimeUnit.SECONDS)
        }
        runCatching { http.connectionPool.evictAll() }
        runCatching { ktorHttp.close() }
        // The ship's own work first, waited for: closed under a running
        // query (a bootstrap, the indexer, a sync write) the process
        // crashed on the way out, or instead of restarting for an update.
        currentDb?.let { db ->
            runCatching {
                kotlinx.coroutines.runBlocking {
                    io.nisfeb.talon.data.closeAfterWork(db, waitMs = 5_000) { stopShipWork?.invoke() }
                }
            }
        }
        // The local ship last: |exit lets it checkpoint, and its stop can
        // take a minute, past ExitPolicy's 13 s halt. First, the halt cut
        // off the database close above; now it can only cut the wait for
        // a ship that was already told to exit.
        runCatching { kotlinx.coroutines.runBlocking { localShip.stop() } }
    }
}

/**
 * Show a Swing error dialog from a startup-failure code path. Uses
 * a scrollable JTextArea inside a JScrollPane so long stack-trace
 * bodies don't overflow the screen the way JOptionPane.PLAIN_MESSAGE
 * with a giant String does.
 */
private fun showStartupError(title: String, body: String) {
    val area = javax.swing.JTextArea(body).apply {
        isEditable = false
        lineWrap = true
        wrapStyleWord = true
        rows = 12
        columns = 60
    }
    val scroll = javax.swing.JScrollPane(area).apply {
        preferredSize = java.awt.Dimension(640, 280)
    }
    javax.swing.JOptionPane.showMessageDialog(
        null, scroll, title, javax.swing.JOptionPane.ERROR_MESSAGE,
    )
}

/** Milliseconds from process start to now, and the heap still in use after a collection. */
internal fun startupProbeLine(): String {
    val ms = ProcessHandle.current().info().startInstant()
        .map { java.time.Duration.between(it, java.time.Instant.now()).toMillis() }.orElse(-1L)
    System.gc()
    val rt = Runtime.getRuntime()
    return "talon-first-frame-ms=$ms heap-used-mb=${(rt.totalMemory() - rt.freeMemory()) / (1024 * 1024)}"
}

/**
 * Name the X11 window class [name] so Linux panels and docks match Talon's
 * windows to its desktop entry (StartupWMClass=Talon in the AppImage) and
 * show its icon. AWT otherwise derives the class from the main class,
 * io-nisfeb-talon-compose-MainKt. Reaching the field needs --add-opens
 * java.desktop/sun.awt.X11, which the Linux build adds; anywhere else this
 * is a no-op.
 */
private fun setX11WmClass(name: String) {
    runCatching {
        val toolkit = java.awt.Toolkit.getDefaultToolkit()
        if (toolkit.javaClass.name != "sun.awt.X11.XToolkit") return
        toolkit.javaClass.getDeclaredField("awtAppClassName")
            .apply { isAccessible = true }
            .set(null, name)
    }
}

fun main(args: Array<String>) {
    io.nisfeb.talon.util.DesktopNetworkWatcher.start()
    io.nisfeb.talon.util.UiWatchdog.start()
    val incomingUris = io.nisfeb.talon.urbit.OpenTalonLinkRequests.extractTalonUris(args.toList())
    val activateWindow = java.util.concurrent.atomic.AtomicReference<(() -> Unit)?>(null)
    val handleIncomingUris: (List<String>) -> Unit = { uris ->
        uris.forEach(io.nisfeb.talon.urbit.OpenTalonLinkRequests::enqueue)
        activateWindow.get()?.invoke()
    }
    // Single-instance guard. Must be the first call so we exit before
    // racing the existing Talon on DJL native extraction, SQLite open,
    // SSE channel, etc. If another Talon is running, any talon:// URIs
    // from CLI args are forwarded to it over loopback IPC.
    SingleInstance.acquireOrExit(incomingUris, onActivate = handleIncomingUris)
    // Cold-start talon:// links wait in the queue until App mounts a signed-in ship.
    incomingUris.forEach(io.nisfeb.talon.urbit.OpenTalonLinkRequests::enqueue)
    // macOS delivers talon:// clicks via AppleEvent GURL rather than CLI args.
    runCatching {
        if (java.awt.Desktop.isDesktopSupported()) {
            val desktop = java.awt.Desktop.getDesktop()
            if (desktop.isSupported(java.awt.Desktop.Action.APP_OPEN_URI)) {
                desktop.setOpenURIHandler { event ->
                    event.uri?.toString()?.let { uri -> handleIncomingUris(listOf(uri)) }
                }
            }
        }
    }
    // Register talon:// with the OS in the background when running as a packaged binary.
    Thread({ DesktopSchemeRegistration.registerIfPackaged() }, "talon-scheme-register")
        .apply { isDaemon = true }
        .start()
    // Out of memory anywhere ends the process at once, rather than leave
    // it holding the lock above with no window: see ExitPolicy.
    Thread.setDefaultUncaughtExceptionHandler(
        ExitPolicy.fatalHandler(Thread.getDefaultUncaughtExceptionHandler(), { m, e -> io.nisfeb.talon.util.Log.e("Talon", m, e) }),
    )
    // Before any window exists: the class is read when a window is created.
    setX11WmClass("Talon")

    // Decide once, in a child JVM, whether this host's libstdc++ can run
    // the DJL tokenizer without a SIGSEGV. Fire-and-forget; the verdict
    // gates the on-device embedder and takes effect next launch. See
    // EmbedderProbe.
    io.nisfeb.talon.ai.EmbedderProbe.probeIfUnknown()

    // Construct the dependency graph BEFORE entering application { … }.
    // application's body composes on the AWT EDT; building the graph
    // there means the SQLite smoke-test's runBlocking parks the EDT
    // until the open completes — multi-second hitches on slow disks
    // (encrypted home dir, AV-scanned new file on Windows). Building
    // here runs on the JVM main thread and the window only mounts
    // once the graph is ready.
    //
    // DatabaseOpenTimeoutException is special: the disk is wedged
    // (unreachable NFS, stalled FUSE), the data may be fine. Show a
    // dialog and exit non-zero rather than wiping or crashing
    // silently with a stack trace nobody will see.
    // Two catch arms: the DB-timeout case has actionable user
    // guidance; everything else (UnsatisfiedLinkError on the
    // bundled SQLite native, OOM, corrupt sessions.json that the
    // DesktopSessionStore loader didn't recover from, etc.) gets
    // the generic dialog with a stack trace excerpt. Without the
    // generic catch, double-clicking the app on Windows produces
    // an invisible stderr trace and the user sees a process that
    // briefly appeared and disappeared.
    val graph = try {
        DesktopAppGraph()
    } catch (t: DatabaseOpenTimeoutException) {
        showStartupError(
            title = "Groundwire — couldn't open data directory",
            body = "Groundwire couldn't open its data directory at:\n\n${t.dbPath}\n\n" +
                "If your home directory is on a network mount or encrypted " +
                "volume, make sure it's available and try again.",
        )
        kotlin.system.exitProcess(2)
    } catch (t: Throwable) {
        showStartupError(
            title = "Groundwire — startup error",
            body = "Groundwire couldn't start.\n\n" +
                "${t.javaClass.simpleName}: ${t.message ?: "(no message)"}\n\n" +
                t.stackTraceToString().lineSequence().take(15).joinToString("\n"),
        )
        kotlin.system.exitProcess(3)
    }
    // Load the window/taskbar icon from the bundled resources. The
    // PNG lives at composeApp/src/desktopMain/resources/icon.png and
    // gets packaged onto the classpath at /icon.png. Skia decodes
    // and we hand a Painter to Window. Best-effort: if loading
    // fails for any reason the window just gets the JVM default.
    // macOS draws the Dock and menu bar icon as given: its own file is on
    // Apple's grid, the size of the icons beside it.
    val iconName = if ("mac" in System.getProperty("os.name", "").lowercase()) "icon-macos.png" else "icon.png"
    val iconBytes = runCatching {
        ClassLoader.getSystemResourceAsStream(iconName)?.use { it.readBytes() }
    }.getOrNull()
    val iconPainter = iconBytes?.let {
        runCatching {
            BitmapPainter(SkiaImage.makeFromEncoded(it).toComposeImageBitmap())
        }.getOrNull()
    }
    // macOS dock icon: Compose's Window(icon=...) only sets the
    // window's title-bar icon, which on macOS isn't surfaced in the
    // Dock. Without this, the running app shows the JDK's default
    // Java coffee-cup glyph in the Dock instead of the Talon logo.
    // java.awt.Taskbar is the cross-platform handle (also drives the
    // Windows taskbar icon and Linux WM hint, where a default-icon
    // fallback is also possible). Call before application { } so the
    // first frame already renders with the right icon.
    runCatching {
        if (iconBytes != null && java.awt.Taskbar.isTaskbarSupported()) {
            val img = javax.imageio.ImageIO.read(java.io.ByteArrayInputStream(iconBytes))
            if (img != null) java.awt.Taskbar.getTaskbar().iconImage = img
        }
    }

    application {
        // Close button = quit. Earlier revisions hid the window
        // and kept SSE / repo / db running in the background under
        // the assumption a tray icon kept the app reachable. That's
        // the chat-client convention (Slack, Discord, Telegram). It
        // breaks down on Wayland tile WMs (Hyprland, Sway, Omarchy)
        // where there's typically no visible system tray, leaving
        // the app running invisibly with no way back. Quit-on-close
        // matches what the user expects from a window's X button;
        // the tray's "Quit" stays as a redundant exit affordance.
        // Opens where and as large as it was left (see [WindowMemory]):
        // kept as the window settles, and once more on quit.
        val windowMemory = remember { WindowMemory(io.nisfeb.talon.ui.JvmUiSettingsStore(File(AppDirs.userData, "window.json"))) }
        val windowState = remember { windowMemory.state() }
        androidx.compose.runtime.LaunchedEffect(windowState) {
            androidx.compose.runtime.snapshotFlow {
                listOf(windowState.placement, windowState.isMinimized, windowState.position, windowState.size)
            }.collectLatest {
                kotlinx.coroutines.delay(500)
                windowMemory.keep(windowState)
            }
        }
        val trayState = rememberTrayState()
        // Tray icon for OS notifications + show/quit menu. iconPainter
        // may be null when the bundled resource fails to load — Tray
        // requires non-null, so fall back to a tiny transparent painter
        // to keep the tray entry visible.
        val trayIconPainter = iconPainter
            ?: androidx.compose.ui.graphics.painter.ColorPainter(
                androidx.compose.ui.graphics.Color.Transparent,
            )
        // Full quit path — same teardown the old onCloseRequest used:
        // background thread runs shutdown + exitProcess so the user
        // sees the window vanish immediately.
        val quitToOs: () -> Unit = {
            // With a deadline: a shutdown that hangs used to leave the
            // process behind holding the single-instance lock. The
            // window's last place is written inside it, from a copy
            // taken before the window goes.
            val closing = windowState.run { androidx.compose.ui.window.WindowState(placement, isMinimized, position, size) }
            activateWindow.set(null)
            ExitPolicy.exitAfterShutdown {
                SingleInstance.stopIpc()
                windowMemory.keep(closing)
                graph.shutdown()
            }
            exitApplication()
        }
        // A comet set up earlier boots before the app connects; the
        // repo's connect path retries, so the few seconds are invisible.
        if (graph.localShip.pierExists()) {
            Thread({
                kotlinx.coroutines.runBlocking { runCatching { graph.localShip.start() } }
            }, "Talon-comet-start").apply { isDaemon = true }.start()
        }
        // Bring-to-front routine — used by tray click and the "Show
        // Talon" menu entry. Un-minimizing alone leaves the window
        // behind whatever the user was looking at; toFront + focus
        // request is what actually surfaces it. The AWT lookup runs
        // off the main thread because Compose owns the EDT and we
        // don't want to deadlock waiting for a frame swap.
        val showAndFocus: () -> Unit = {
            windowState.isMinimized = false
            // SwingUtilities ensures the toFront/requestFocus calls
            // land on the EDT regardless of caller. Without this the
            // first tray click after launch sometimes no-ops on
            // Linux WMs (Hyprland, Sway) that drop focus requests
            // from non-EDT threads.
            javax.swing.SwingUtilities.invokeLater {
                java.awt.Frame.getFrames()
                    .firstOrNull { it.title.startsWith("Groundwire") }
                    ?.let { frame ->
                        if (!frame.isVisible) frame.isVisible = true
                        frame.extendedState = java.awt.Frame.NORMAL
                        frame.toFront()
                        frame.requestFocus()
                    }
            }
        }
        activateWindow.set(showAndFocus)
        Tray(
            icon = trayIconPainter,
            state = trayState,
            tooltip = "Groundwire",
            // Primary click on the tray icon brings Talon to front +
            // focuses it. Previously only un-minimized, which left
            // the window stacked behind whatever the user was
            // looking at — defeating the whole point of clicking.
            onAction = showAndFocus,
            menu = {
                Item("Show Groundwire", onClick = showAndFocus)
                Item("Quit", onClick = quitToOs)
            },
        )
        // SystemNotifier shells out to notify-send / gdbus on Linux,
        // osascript on macOS — real native notifications, not the
        // ugly Swing balloon Compose's TrayState renders on Linux.
        // Windows falls through to the tray closure since AWT's
        // displayMessage already maps to native ITaskbarList3 toasts
        // there. The closure is also the universal final fallback.
        val notifier: Notifier = remember(trayState) {
            SystemNotifier(
                trayFallback = { title, body ->
                    trayState.sendNotification(
                        Notification(title = title, message = body),
                    )
                },
                // Clicking the notification surfaces Talon — same
                // bring-to-front routine as the tray click.
                onActivate = showAndFocus,
            )
        }
        // The call view's meeting mode: the window itself goes full
        // screen, and Esc brings it back, like every video app.
        val fullScreen = remember(windowState) {
            object : io.nisfeb.talon.ui.WindowFullScreen {
                override fun isFullScreen() =
                    windowState.placement == androidx.compose.ui.window.WindowPlacement.Fullscreen
                override fun set(full: Boolean) {
                    windowState.placement = if (full) {
                        androidx.compose.ui.window.WindowPlacement.Fullscreen
                    } else {
                        androidx.compose.ui.window.WindowPlacement.Floating
                    }
                }
            }
        }
        Window(
            // Close button = full quit. See the comment above
            // application { } for why we don't minimize-to-tray here.
            onCloseRequest = quitToOs,
            state = windowState,
            title = io.nisfeb.talon.util.AppDirs.profile?.let { "Groundwire ($it)" } ?: "Groundwire",
            icon = iconPainter,
            onPreviewKeyEvent = { e ->
                if (e.type == androidx.compose.ui.input.key.KeyEventType.KeyDown &&
                    e.key == androidx.compose.ui.input.key.Key.Escape &&
                    fullScreen.isFullScreen()
                ) {
                    fullScreen.set(false)
                    true
                } else {
                    false
                }
            },
        ) {
            // Startup probe: the AOT cache's training run and launch
            // timing set this to quit once the first frame has drawn.
            System.getenv("TALON_EXIT_AFTER_FIRST_FRAME_MS")?.toLongOrNull()?.let { linger ->
                androidx.compose.runtime.LaunchedEffect(Unit) {
                    androidx.compose.runtime.withFrameNanos { }
                    println(startupProbeLine())
                    kotlinx.coroutines.delay(linger)
                    kotlin.system.exitProcess(0)
                }
            }
            androidx.compose.runtime.LaunchedEffect(Unit) { holdOpeningSize(windowState) }
            // No narrower than the chat column's minimum: below it a
            // chat's text ran into ever more rows. AWT sizes are in the
            // same unscaled units as dp.
            androidx.compose.runtime.LaunchedEffect(Unit) {
                window.minimumSize = java.awt.Dimension(
                    io.nisfeb.talon.ui.MIN_CHAT_WIDTH.value.toInt(),
                    window.minimumSize.height,
                )
            }
            // Override Compose's default desktop UriHandler. The
            // default delegates to java.awt.Desktop.browse, which
            // throws on Wayland-only Linux setups (Hyprland, Sway,
            // Omarchy, …) and can crash the window when the
            // exception escapes a click callback. DesktopUriHandler
            // shells out to xdg-open / open / rundll32 directly.
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.ui.platform.LocalUriHandler provides
                    io.nisfeb.talon.ui.DesktopUriHandler,
                io.nisfeb.talon.ui.LocalWindowFullScreen provides fullScreen,
                io.nisfeb.talon.ui.rememberLinuxPrimarySelectionLocal(window),
            ) {
                App(
                    http = graph.ktorHttp,
                    sessionStore = graph.sessionStore,
                    shipDataEraser = io.nisfeb.talon.data.DesktopShipDataEraser(),
                    localShip = graph.localShip,
                    aiSettings = graph.aiSettings,
                    createDb = graph.createDb,
                    drafts = graph.drafts,
                    updateState = graph.updateState,
                    createSettingsSync = graph.createSettingsSync,
                    themePreference = graph.themePreference,
                    callEngineProvider = io.nisfeb.talon.call.DesktopCallEngineProvider,
                    peerLinkFactory = io.nisfeb.talon.call.DesktopPeerLinkFactory,
                    audioDevices = io.nisfeb.talon.call.DesktopAudioDevices(),
                    videoDevices = io.nisfeb.talon.call.DesktopVideoDevices(),
                    callSounds = io.nisfeb.talon.call.DesktopCallSoundPlayer(),
                    notifier = notifier,
                    createUiSettings = graph.createUiSettings,
                    relaySettings = graph.relaySettings,
                    createSearchEmbedderClient = if (io.nisfeb.talon.ui.isOnDeviceAiSupported) {
                        { db ->
                            val embedder = io.nisfeb.talon.ai.DesktopEmbedder()
                            val indexer = io.nisfeb.talon.ai.DesktopEmbeddingIndexer(
                                db = db,
                                embedder = embedder,
                            )
                            io.nisfeb.talon.ai.DesktopSearchEmbedderClient(
                                db = db,
                                embedder = embedder,
                                indexer = indexer,
                            )
                        }
                    } else null,
                    imageDownloader = io.nisfeb.talon.ui.DesktopImageDownloader(
                        http = graph.http,
                    ),
                    // Per-ship factory: App's key(shipKey) block calls
                    // this on each switch so the JSON file for the
                    // active ship is loaded fresh.
                    createMenuSeen = { ship ->
                        io.nisfeb.talon.ui.StoredMenuSeenStore(
                            io.nisfeb.talon.ui.JvmUiSettingsStore(File(io.nisfeb.talon.util.AppDirs.userData, io.nisfeb.talon.ui.menuSeenFileName(ship))),
                        )
                    },
                    lastOpenChatStore = graph.lastOpenChatStore,
                    urbLinkLauncher = io.nisfeb.talon.urbit.DesktopUrbLinkLauncher,
                    desktopMicPicker = io.nisfeb.talon.ui.JavaSoundMicPicker,
                    onShipWork = { graph.stopShipWork = it },
                )
            }
        }
    }
}
