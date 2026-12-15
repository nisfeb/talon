@file:OptIn(DelicateCoroutinesApi::class)

package io.nisfeb.talon.compose
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import io.nisfeb.talon.data.notifyLevelOf
import io.nisfeb.talon.data.latestPerConversation
import io.nisfeb.talon.ai.braveSearch
import io.nisfeb.talon.ai.forFeature
import io.nisfeb.talon.ai.loopsCanRun
import io.nisfeb.talon.ai.triagePrivateSlot
import io.nisfeb.talon.util.ioDispatcher
import io.nisfeb.talon.util.isMacOsHost
import io.nisfeb.talon.util.nowMs

import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.zIndex
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.update
import io.nisfeb.talon.ai.AiSettingsRepository
import io.nisfeb.talon.ui.parseHexColor
import io.nisfeb.talon.ui.contactMap
import io.nisfeb.talon.notify.NoopNotifier
import io.nisfeb.talon.notify.Notifier
import io.nisfeb.talon.data.AppDatabase
import io.nisfeb.talon.ui.DraftStore
import io.nisfeb.talon.ui.InMemoryUiSettings
import io.nisfeb.talon.ui.DesktopShell
import io.nisfeb.talon.ui.ExpandedThreshold
import io.nisfeb.talon.ui.MenuBadges
import io.nisfeb.talon.ui.PlatformBackHandler
import io.nisfeb.talon.ui.RailItem
import io.nisfeb.talon.ui.RailTab
import io.nisfeb.talon.ui.invitesSnapshot
import io.nisfeb.talon.ui.isAssistantSupported
import io.nisfeb.talon.ui.isVisible
import io.nisfeb.talon.ui.RightPaneContent
import io.nisfeb.talon.ui.RightPaneState
import io.nisfeb.talon.ui.RightPaneStateReducer
import io.nisfeb.talon.ui.RightPaneHost
import io.nisfeb.talon.ui.UiSettings
import io.nisfeb.talon.ui.screens.ActivityList
import io.nisfeb.talon.ui.screens.AssistantScreen
import io.nisfeb.talon.ui.screens.BookmarksList
import io.nisfeb.talon.ui.screens.DmChatScreen
import io.nisfeb.talon.ui.screens.DmListScreen
import io.nisfeb.talon.ui.screens.ActivityFeedScreen
import io.nisfeb.talon.ui.screens.BookmarksScreen
import io.nisfeb.talon.ui.screens.StatusFeedList
import io.nisfeb.talon.ui.screens.GalleryComposeScreen
import io.nisfeb.talon.ui.screens.GalleryGridScreen
import io.nisfeb.talon.ui.screens.GalleryPostScreen
import io.nisfeb.talon.ui.screens.GroupAdminListScreen
import io.nisfeb.talon.ui.screens.GroupAdminScreen
import io.nisfeb.talon.ui.screens.GroupHomeScreen
import io.nisfeb.talon.ui.screens.GroupInfoScreen
import io.nisfeb.talon.ui.screens.GroupInvitesScreen
import io.nisfeb.talon.ui.screens.ImageViewerScreen
import io.nisfeb.talon.ui.screens.LoginScreen
import io.nisfeb.talon.ui.screens.MediaListScreen
import io.nisfeb.talon.ui.screens.NewDmScreen
import io.nisfeb.talon.ui.screens.NotebookComposeScreen
import io.nisfeb.talon.ui.screens.NoteScreen
import io.nisfeb.talon.ui.screens.NotebookListScreen
import io.nisfeb.talon.ui.screens.NotesChannelScreen
import io.nisfeb.talon.ui.screens.NotebookPostScreen
import io.nisfeb.talon.ui.screens.ProfileEditScreen
import io.nisfeb.talon.ui.screens.SearchScreen
import io.nisfeb.talon.ui.screens.SettingsScreen
import io.nisfeb.talon.ui.screens.SidebarSettingsScreen
import io.nisfeb.talon.ui.screens.StatusFeedScreen
import io.nisfeb.talon.ui.screens.ThreadScreen
import io.nisfeb.talon.ui.theme.InMemoryThemePreference
import io.nisfeb.talon.ui.theme.TalonTheme
import io.nisfeb.talon.ui.theme.ThemePreference
import io.nisfeb.talon.update.UpdateState
import io.nisfeb.talon.urbit.MediaBackfillWorker
import io.nisfeb.talon.urbit.MediaCategory
import io.nisfeb.talon.urbit.SessionStore
import io.nisfeb.talon.urbit.SettingsSync
import io.nisfeb.talon.urbit.TlonChatRepo
import io.nisfeb.talon.urbit.UrbitSession
import io.nisfeb.talon.util.Log
import io.ktor.client.HttpClient
import io.nisfeb.talon.ai.hasModelFor

/**
 * Top-level shared app entry point. Both Android's MainActivity and
 * desktop's Main.kt mount this. Takes process-singleton dependencies;
 * ship-scoped state (UrbitSession + TlonChatRepo) is constructed
 * inside a [key] block so sign-out + sign-in fully rebuilds it. The
 * key avoids two long-standing footguns:
 *   - TlonChatRepo.start has a `started` short-circuit that strands
 *     the second login if the same instance is re-used.
 *   - TlonChatRepo.stop calls scope.cancel which permanently dies;
 *     the rebuild gets a fresh scope per ship.
 */

/**
 * Live ship-scoped runtime handles owned by an active signed-in [App]
 * composition. Handed to hosts (such as iOS's `IosLoopScheduler`) via
 * [App]'s `onLiveShip` callback so background tasks in an alive UI process
 * reuse the exact same Room DB, [TlonChatRepo], and [UrbitSession] instead
 * of opening a second SQLite handle and Eyre channel.
 */
data class LiveShipHandles(
    val ship: String,
    val db: AppDatabase,
    val repo: TlonChatRepo,
    val session: UrbitSession,
)

@Composable
fun App(
    http: HttpClient,
    sessionStore: SessionStore,
    /** Add %groups, Grubbery and its stock apps where the ship lacks them, once a sign-in. Off in tests of other things. */
    installDefaultApps: Boolean = true,
    /** Where this device sends its position from (iOS: IosLocationWatch). Android builds its own shell; desktop sends none. */
    locationControl: io.nisfeb.talon.ui.LocationControl = io.nisfeb.talon.ui.NoopLocationControl,
    /** Deletes a ship's cached data when somebody asks for it to go.
     *  Noop where the host stores nothing per ship. */
    shipDataEraser: io.nisfeb.talon.data.ShipDataEraser =
        io.nisfeb.talon.data.ShipDataEraser.Noop,
    aiSettings: AiSettingsRepository,
    /** Builds a per-ship AppDatabase. Called inside `key(shipKey)` so each
     *  ship's data lives in its own SQLite file — without this the DM
     *  list and unread counts cross-pollinate when the user switches. */
    createDb: (shipKey: String) -> AppDatabase,
    drafts: DraftStore,
    updateState: UpdateState,
    /**
     * Whether the app is in front, where the host knows better than
     * the window does. iOS: UIKit's notifications, since a phone's one
     * window never loses focus while the process is suspended and its
     * sockets die. Null means window focus is the signal (desktop).
     */
    appForeground: kotlinx.coroutines.flow.Flow<Boolean>? = null,
    /** Builds a SettingsSync bound to the per-ship db. Null on platforms
     *  without %settings sync wired. */
    createSettingsSync: ((AppDatabase) -> SettingsSync)? = null,
    /** Per-device theme override (System / Light / Dark). In-memory by
     *  default; desktop passes a JSON-backed impl so the choice
     *  survives restart. */
    themePreference: ThemePreference = InMemoryThemePreference(),
    /** Trunkline call engine — platform entry points pass a real
     *  provider where isCallsSupported; null keeps calls dark. */
    callEngineProvider: io.nisfeb.talon.call.CallEngineProvider? = null,
    /** Party-line media factory (one link per SFU stream). Null keeps
     *  party lines dark even where 1:1 calls work. */
    peerLinkFactory: io.nisfeb.talon.call.PeerLinkFactory? = null,
    /** Microphone / speaker selection. The no-op default renders no
     *  pane at all, which is right for platforms where the OS owns
     *  routing — gate it, don't fake it. */
    audioDevices: io.nisfeb.talon.call.AudioDevices =
        io.nisfeb.talon.call.AudioDevices.Noop,
    /** The screen off at the ear on a call: an iPhone's sensor; Noop where there is none. */
    callProximity: io.nisfeb.talon.call.CallProximity = io.nisfeb.talon.call.CallProximity.Noop,
    videoDevices: io.nisfeb.talon.call.VideoDevices = io.nisfeb.talon.call.VideoDevices.Noop,
    /** A comet Talon runs on this machine; Noop where unsupported. */
    localShip: io.nisfeb.talon.comet.LocalShip = io.nisfeb.talon.comet.LocalShip.Noop,
    /** Call tones. Noop renders the app silent rather than absent, so
     *  a platform without playback needs no gating. */
    callSounds: io.nisfeb.talon.call.CallSoundPlayer =
        io.nisfeb.talon.call.CallSoundPlayer.Noop,
    /** OS-level notifier. Desktop wires a tray-balloon impl; other
     *  platforms (Android composeApp) get the no-op default until
     *  their notification stories port. */
    notifier: Notifier = NoopNotifier,
    /** Per-ship UiSettings factory. Called inside the `key(shipKey)`
     *  block so the rail-visibility flow (sourced from the per-ship
     *  `rail_item_prefs` Room table) reflects the active ship. Default
     *  ignores the db arg and hands back an in-memory instance for
     *  tests. */
    createUiSettings: (AppDatabase) -> UiSettings = { InMemoryUiSettings() },
    /** Process-wide diagnostics for the Notification Health panel.
     *  Single instance shared by all consumers (repo writes,
     *  Settings reads, future relay reads). Defaults to a fresh
     *  instance for tests. */
    notificationHealth: io.nisfeb.talon.notify.NotificationHealth =
        io.nisfeb.talon.notify.NotificationHealth(),
    /** Optional factory for the on-device search embedder. Desktop
     *  passes a DJL-ONNX-backed impl and iOS passes an Apple NaturalLanguage
     *  (`NLEmbedding`) impl that powers smart search + important-message
     *  highlights + assistant recall. Null means no smart features on this
     *  build (the screen falls back to substring search). */
    createSearchEmbedderClient: ((AppDatabase) -> io.nisfeb.talon.ai.SearchEmbedderClient)? = null,
    /** Platform background loop scheduler (re-armed when loops change or run).
     *  iOS wires `IosLoopScheduler` (`BGTaskScheduler`); desktop keeps the
     *  no-op default and relies on the while-open ticker. */
    loopScheduler: io.nisfeb.talon.ai.LoopScheduler = io.nisfeb.talon.ai.LoopScheduler.Noop,
    /** Saves images shown in the fullscreen viewer to the user's
     *  device. NoopImageDownloader (default) returns Unsupported and
     *  the viewer hides its download button; production hosts pass
     *  their platform-specific impl. */
    imageDownloader: io.nisfeb.talon.ui.ImageDownloader =
        io.nisfeb.talon.ui.NoopImageDownloader,
    /** Persistent relay-registration state — endpoint URL + per-ship
     *  device ids the relay assigned. In-memory default for tests;
     *  desktop/Android pass JSON / SharedPrefs impls. */
    relaySettings: io.nisfeb.talon.notify.RelaySettings =
        io.nisfeb.talon.notify.InMemoryRelaySettings(),
    /** Source of FCM/APNS/desktop-webhook push tokens. Defaults to
     *  the NoPushTokenProvider so the relay panel renders a friendly
     *  "no push token available on this build" message instead of
     *  silently doing nothing. */
    pushTokenProvider: io.nisfeb.talon.notify.PushTokenProvider =
        io.nisfeb.talon.notify.NoPushTokenProvider,
    /** The unread count on the app icon, where there is one (iOS). */
    appIconBadge: io.nisfeb.talon.notify.AppIconBadge = io.nisfeb.talon.notify.NoopAppIconBadge,
    /** OS-level system notification probe (battery / restriction /
     *  permission status). Defaults to a no-op so desktop hosts and
     *  tests don't have to wire one — Android passes
     *  AndroidSystemNotificationProbe and gets the real signals. */
    systemNotificationProbe: io.nisfeb.talon.notify.SystemNotificationProbe =
        io.nisfeb.talon.notify.NoopSystemNotificationProbe,
    /** Per-ship factory for the menu-seen store. Called inside the
     *  `key(shipKey)` block so a ship-switch yields a fresh seen-
     *  state from that ship's persisted file (or SharedPreferences
     *  on Android). Defaults to NoopMenuSeenStore for tests. */
    createMenuSeen: (ship: String) -> io.nisfeb.talon.ui.MenuSeenStore =
        { io.nisfeb.talon.ui.NoopMenuSeenStore },
    /** Per-ship "what chat was open last" memory. Wide windows seed
     *  the right pane from this so the user lands back on their
     *  conversation instead of an empty pane. Default Noop for tests. */
    lastOpenChatStore: io.nisfeb.talon.notify.LastOpenChatStore =
        io.nisfeb.talon.notify.NoopLastOpenChatStore,
    /** Opens urb:// links (Lattice handoff). Desktop passes
     *  DesktopUrbLinkLauncher, Android AndroidUrbLinkLauncher; the
     *  Noop default reports NotInstalled so tests / unwired hosts
     *  show the install prompt rather than swallowing taps. */
    urbLinkLauncher: io.nisfeb.talon.urbit.UrbLinkLauncher =
        io.nisfeb.talon.urbit.NoopUrbLinkLauncher,
    /** Desktop dictation microphone selector; Noop on mobile where the OS owns audio routing. */
    desktopMicPicker: io.nisfeb.talon.ui.DesktopMicPicker = io.nisfeb.talon.ui.DesktopMicPicker.Noop,
    /** Handed the way to stop the signed-in ship's work and wait for it,
     *  or null when it goes: a host closing the database itself (quitting,
     *  restarting for an update) runs it first. See closeAfterWork. */
    onShipWork: ((suspend () -> Unit)?) -> Unit = {},
    /** Handed the signed-in ship's live [AppDatabase], [TlonChatRepo], and
     *  [UrbitSession] while this composition is mounted, and null on dispose.
     *  Used by iOS's `IosLoopScheduler` to avoid opening a second Room DB or
     *  Eyre channel when the UI process is alive. */
    onLiveShip: (LiveShipHandles?) -> Unit = {},
) {
    // GIFs that move (desktop and iOS; Android's shell sets its own).
    coil3.compose.setSingletonImageLoaderFactory { ctx -> io.nisfeb.talon.ui.talonImageLoader(ctx) }
    // Derive the initial logged-in ship from sessionStore.active()
    // (the joined SavedSession) rather than activeShip() (just the
    // ship pointer). active() returns null when the pointer is stale
    // — i.e. when activeShip points at a ship whose entry was
    // removed but the pointer wasn't repaired. Otherwise the next
    // tryRestore() returns null while loggedInShip stays non-null
    // and repo.start crashes on session.ourPatp ("not logged in").
    var loggedInShip by remember { mutableStateOf(sessionStore.active()?.ship) }
    // Notifications through the relay, where that is the only way
    // (iOS): the +code just signed in with and the ship it is for, held
    // until the owner answers. Another ship's code the relay refuses.
    var notifyCode by remember { mutableStateOf<Pair<String, String>?>(null) }
    var notifyAsk by remember { mutableStateOf(false) }
    val relayClient = remember(http) {
        io.nisfeb.talon.notify.RelayClient(http = http, endpoint = { relaySettings.endpoint.value })
    }
    // Outlives any one ship's tree: signing out of a ship tears its tree
    // down while its push cleanup is still on the wire.
    val pushCleanupScope = remember {
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default)
    }
    LaunchedEffect(loggedInShip) {
        notifyAsk = io.nisfeb.talon.notify.shouldOfferNotificationSetup(
            io.nisfeb.talon.ui.isRelayNotificationSetupNeeded, loggedInShip, relaySettings,
            justSignedIn = io.nisfeb.talon.notify.heldCodeFor(notifyCode, loggedInShip) != null,
        )
        // Not asked: the code has nothing left to do here.
        if (!notifyAsk) notifyCode = null
    }
    // A token that changed since registering (an iPhone's alert token
    // comes with the owner's yes, which can come later) goes to the relay.
    LaunchedEffect(loggedInShip) {
        val s = loggedInShip ?: return@LaunchedEffect
        if (!io.nisfeb.talon.ui.isRelayNotificationSetupNeeded) return@LaunchedEffect
        pushTokenProvider.changes.collect {
            io.nisfeb.talon.notify.refreshRegisteredEndpoint(relayClient, relaySettings, pushTokenProvider, s)
        }
    }
    // The ship "Add ship" left, which the login form's Cancel goes back
    // to. Null when there was none: a first sign-in has nowhere to return.
    var addingFrom by remember { mutableStateOf<String?>(null) }
    // The ship whose lapse opened the form, and the ships whose lapse the
    // owner put off with Cancel. Cancel builds the ship anew, and its
    // fresh repo is refused again: without this the form came straight
    // back. Put off until that ship is signed in to.
    var lapsing by remember { mutableStateOf<String?>(null) }
    var lapseHeldOff by remember { mutableStateOf(emptySet<String>()) }
    // Local comet: the setup screen replaces the login form, and a
    // first login lands in the public Nisfeb Software group.
    var localShipSetupOpen by remember { mutableStateOf(false) }
    // The ship and the group: a landing is that ship's, and followed a
    // switch to another, which it then joined to the group (A5-6).
    var pendingLanding by remember { mutableStateOf<Pair<String, String>?>(null) }
    // Shown as a banner while the landing runs; null when there is
    // nothing to wait for.
    var landingProgress by remember { mutableStateOf<io.nisfeb.talon.ui.LandingProgress?>(null) }
    var landingHidden by remember { mutableStateOf(false) }
    var settingsStartOnLocalShip by remember { mutableStateOf(false) }
    var settingsStartOnAi by remember { mutableStateOf(false) }
    var settingsStartOnOrrery by remember { mutableStateOf(false) }
    // Every full-screen section is a flag made here, so the resets and
    // the back gesture cannot miss one. See Sections for the bug this ends.
    val sections = remember { io.nisfeb.talon.ui.Sections() }
    var showSettings by remember { sections.flag() }
    // The way back to the card from a request the empty balance failed:
    // Settings on the AI tab, with the top-up sheet already open.
    val openTopUp: () -> Unit = {
        io.nisfeb.talon.ai.AiSettings.pendingTopUp.value = true
        settingsStartOnAi = true
        showSettings = true
    }
    var showSidebarSettings by remember { sections.flag() }
    var showApps by remember { sections.flag() }
    var showLoops by remember { sections.flag() }
    var openChat by remember { mutableStateOf<String?>(null) }
    // Optional message id to scroll-and-flash when DmChatScreen mounts /
    // re-mounts on a new whom. Set when navigating from bookmarks (or any
    // surface that points at a specific message); cleared by DmChatScreen's
    // onScrollConsumed once it finds + scrolls to the row, or on whom switch
    // so a stale anchor can't paint on the wrong chat.
    var openChatFocusMessageId by remember { mutableStateOf<String?>(null) }
    /** Login-handoff QR generator. Reachable from LoginScreen
     *  ("Signing in on another device? Make a Login QR →") on cold launch
     *  and from Settings once a ship is logged in. Full-screen, so a
     *  section: as a dialog, Escape and back closed what lay behind it. */
    var shareLoginQrOpen by remember { sections.flag() }
    var viewerImageUrl by remember { mutableStateOf<String?>(null) }
    // Multi-image viewer state — set by the photo / gif drilldown
    // (MediaListPane) so the viewer's prev/next + arrow-key
    // navigation can step through the list. Single-image flows (chat
    // row tap, gallery, notebook) keep using viewerImageUrl above and
    // wrap into a singleton list at the call site.
    var viewerImageList by remember {
        mutableStateOf<io.nisfeb.talon.ui.screens.ViewerImageList?>(null)
    }
    var openThreadParent by remember { mutableStateOf<String?>(null) }
    var openThreadReplyAnchor by remember { mutableStateOf<String?>(null) }
    // Chat scroll position + first-anchor flag, owned here so they survive
    // DmChatScreen unmounting when a thread opens on compact (the thread is
    // its own full-screen when-branch). Keyed on openChat: preserved across
    // the thread round-trip, reset on an actual chat switch so a freshly
    // opened conversation still snaps to the newest message.
    val chatScrollState = remember(openChat) { LazyListState() }
    val chatScrollAnchored = remember(openChat) { mutableStateOf(false) }
    var groupInfoOpenFor by remember { mutableStateOf<String?>(null) }
    var groupInfoDrilldown by remember { mutableStateOf<MediaCategory?>(null) }
    // Right-pane state mutators — delegate to RightPaneStateReducer
    // so the mutual-exclusion rules (opening a thread closes group
    // info, switching ships clears everything, etc.) live in one
    // tested place. Adding a new transition is a one-touch reducer
    // change + one helper here, not a 7-site grep + write-site
    // update — that scattering pattern leaked three classes of
    // state-mutex bugs through the rc6 audit.
    val rightPaneSnapshot: () -> RightPaneState = {
        RightPaneState(
            openThreadParent = openThreadParent,
            openThreadReplyAnchor = openThreadReplyAnchor,
            groupInfoOpenFor = groupInfoOpenFor,
            groupInfoDrilldown = groupInfoDrilldown,
        )
    }
    val applyRightPaneState: (RightPaneState) -> Unit = { next ->
        openThreadParent = next.openThreadParent
        openThreadReplyAnchor = next.openThreadReplyAnchor
        groupInfoOpenFor = next.groupInfoOpenFor
        groupInfoDrilldown = next.groupInfoDrilldown
    }
    val openThreadAction: (parentId: String, anchor: String?) -> Unit = { p, a ->
        applyRightPaneState(RightPaneStateReducer.openThread(rightPaneSnapshot(), p, a))
    }
    val openGroupInfoAction: (whom: String) -> Unit = { w ->
        applyRightPaneState(RightPaneStateReducer.openGroupInfo(rightPaneSnapshot(), w))
    }
    val openCategoryAction: (MediaCategory) -> Unit = { c ->
        applyRightPaneState(RightPaneStateReducer.openCategory(rightPaneSnapshot(), c))
    }
    val closeDrilldownAction: () -> Unit = {
        applyRightPaneState(RightPaneStateReducer.closeDrilldown(rightPaneSnapshot()))
    }
    val closeRightPaneAction: () -> Unit = {
        applyRightPaneState(RightPaneStateReducer.closeRightPane(rightPaneSnapshot()))
    }
    val openConversationAction: () -> Unit = {
        applyRightPaneState(RightPaneStateReducer.openConversation(rightPaneSnapshot()))
    }
    val switchShipAction: () -> Unit = {
        applyRightPaneState(RightPaneStateReducer.switchShip(rightPaneSnapshot()))
    }
    var showSelfProfile by remember { sections.flag() }
    /** A message being written, if any. Owns the detail pane while it
     *  is open, so a reply cannot be lost behind the thread it answers. */
    var mailComposing by remember { mutableStateOf<io.nisfeb.talon.ui.screens.MailIntent?>(null) }
    /** The mail thread the reader is on. The reader itself is the next
     *  slice; until it lands this records the tap and nothing renders it. */
    var openMailThread by remember { mutableStateOf<String?>(null) }
    var showStatusFeed by remember { sections.flag() }
    var showInvites by remember { sections.flag() }
    var showActions by remember { sections.flag() }
    var orreryItem by remember { mutableStateOf<String?>(null) }
    var returnToEvening by remember { mutableStateOf(false) }
    var openedOrreryFromEvening by remember { mutableStateOf(false) }
    LaunchedEffect(showActions) { if (!showActions) { returnToEvening = false; openedOrreryFromEvening = false } }
    var showEvening by remember { sections.flag() }
    var showBookmarks by remember { sections.flag() }
    var showLocations by remember { sections.flag() }
    var showCalendar by remember { sections.flag() }
    var calendarPageOpen by remember { mutableStateOf(false) }
    var assistantListen by remember { mutableStateOf(false) }
    var showActivity by remember { sections.flag() }
    var showSearch by remember { sections.flag() }
    var showAssistant by remember { sections.flag() }
    /** The assistant claims the whole content area; a thread or group-info
     *  pane left open would dock beside it and swallow clicks meant for it. */
    val openAssistantAction: () -> Unit = {
        closeRightPaneAction()
        showAssistant = true
    }
    var showNewDm by remember { sections.flag() }
    var showContacts by remember { sections.flag() }
    var showGroupAdminList by remember { sections.flag() }
    // A group's pages are sections too, on the group they show: plain
    // values, the rail and Escape could not leave them.
    var openGroupAdminFlag by remember { sections.page<String>() }
    var openGroupHomeFlag by remember { sections.page<String>() }
    /** A ship whose invite-me code was scanned or tapped: message it, or invite it to a group. */
    var inviteShipFromCode by remember { mutableStateOf<String?>(null) }
    // Notebook overlay state. notebookComposeOpen + notebookEdit*
    // mirror production's edit flow: tap Edit on a post → close
    // the viewer, capture the existing fields into the edit-* vars,
    // open compose with that context. Compose's onPosted clears.
    var notebookComposeOpen by remember { mutableStateOf(false) }
    var openNotebookPostId by remember { mutableStateOf<String?>(null) }
    var notebookEditPostId by remember { mutableStateOf<String?>(null) }
    var notebookEditTitle by remember { mutableStateOf("") }
    var notebookEditImage by remember { mutableStateOf("") }
    var notebookEditBody by remember { mutableStateOf("") }
    var notebookEditSentMs by remember { mutableStateOf(0L) }
    // Gallery: simpler — no in-place edit on desktop yet.
    var galleryComposeOpen by remember { mutableStateOf(false) }
    var openGalleryPostId by remember { mutableStateOf<String?>(null) }
    // %notes (v12 Markdown notebooks): which note is open inside a
    // notes/ channel. Null = showing the notebook's folder tree.
    // Keyed on openChat: note ids are only unique within a notebook, so
    // an id left over from the last one would render a note that doesn't
    // exist here — an endless spinner on a freshly opened notebook.
    var openNoteId by remember(openChat) { mutableStateOf<Long?>(null) }
    var profileSheetShip by remember { mutableStateOf<String?>(null) }
    /**
     * Put down everything drawn over the content (every section, a
     * profile, an image, a side pane), then [then]. A link, a notice or a
     * call's Message can come from any of them, and each outranks the
     * content in the render's `when`: left up, the place asked for was
     * set and hidden.
     */
    val leaveAllFor: (then: () -> Unit) -> Unit = { then -> sections.leave {
        sections.closeAll()
        profileSheetShip = null
        viewerImageUrl = null
        viewerImageList = null
        openConversationAction()
        then()
    } }
    // The rail's tab is the ship's own setting, inside the per-ship block
    // below and out of reach here: a chat opened from outside asks for
    // the Chats tab, and the block switches to it. Home, Mail and Calendar
    // take the whole area, so a chat opened over them stayed hidden.
    var chatsTabWanted by remember { mutableStateOf(false) }
    // Land on a chat from anywhere: a call's "Message" can be tapped from
    // settings, the admin screens, the image viewer, the home page.
    val jumpToChat: (String) -> Unit = { who -> leaveAllFor {
        openChat = who
        chatsTabWanted = true
    } }
    // Hoisted at App level (not inside the key block) so it survives
    // the re-key triggered by tryRestore-failure recovery. Cleared
    // automatically once the user successfully signs back in.
    var loginNotice by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(loggedInShip) {
        if (loggedInShip != null) loginNotice = null
        // Both of these are the signed-in ship's, and another ship's
        // names are worse than no names. Screens seed from the first
        // and would otherwise open showing the last ship's nicknames.
        io.nisfeb.talon.ui.LastContactMap.forget()
        io.nisfeb.talon.ui.AzimuthNames.reset()
        // The list's draft previews are the ship's own, from the start.
        drafts.showActiveShip()
    }
    // A "forget + erase" of the active ship waits on the database
    // re-key before it can delete files; if the process died in that
    // window, the marker is still here. Finish what was asked — unless
    // the ship came back: re-adding it means the data is wanted, and
    // erasing now would delete the database under the open connection.
    LaunchedEffect(Unit) {
        shipDataEraser.takePending()?.let { gone ->
            if (sessionStore.all().none { it.ship == gone }) {
                shipDataEraser.erase(gone)
                    .onFailure {
                        io.nisfeb.talon.util.Log.w("App", "pending erase replay failed for $gone", it)
                        shipDataEraser.markPending(gone)
                    }
            }
        }
    }

    // A tapped notice (iOS) from another app on the ship: a calendar
    // reminder opens its event; anything else just opens the app.
    var noticeCalendarTag by remember { mutableStateOf<String?>(null) }
    /** Put down the ship on screen before the active one changes. */
    val leaveShip: () -> Unit = {
        // A reminder is the old ship's: its event is not on the new one.
        noticeCalendarTag = null
        // Two ships can name the same conversation; a quote is the one
        // ship's own and does not follow us to the other.
        io.nisfeb.talon.ui.PendingQuotes.clear()
        // Names belong to the ship that set them. Dropped here, before
        // the switch, so the new ship never composes one frame wearing
        // the old ship's nicknames (the LaunchedEffect above re-drops
        // them on the restore path, where leaveShip doesn't run).
        io.nisfeb.talon.ui.LastContactMap.forget()
        io.nisfeb.talon.ui.AzimuthNames.reset()
        openChat = null
        switchShipAction()
        viewerImageUrl = null
        viewerImageList = null
        // Every section, the old ship's group pages among them: a list
        // that named four left those on screen over the new ship.
        sections.closeAll()
    }
    // A tapped system notification (iOS) asks for a chat from outside
    // the composition; land there the way the call strip's Message
    // does -- on the ship it was for, first, when that is another of
    // ours. The state this writes is hoisted above the re-key a switch
    // causes, so the chat opens once the new ship's tree is up.
    LaunchedEffect(Unit) {
        io.nisfeb.talon.notify.OpenNoticeRequests.requests.collect { tag ->
            // A tapped push, or a tapped Activity notice row, by its tag.
            // Everything down first: the render shows the first open
            // section, and one left open would hide the target and steal
            // its back.
            when (val to = io.nisfeb.talon.notify.noticeLanding(tag)) {
                is io.nisfeb.talon.notify.NoticeLanding.Calendar -> leaveAllFor {
                    noticeCalendarTag = to.tag
                    showCalendar = true
                }
                io.nisfeb.talon.notify.NoticeLanding.Actions -> leaveAllFor { showActions = true }
                io.nisfeb.talon.notify.NoticeLanding.EveningReview -> leaveAllFor { showEvening = true }
                io.nisfeb.talon.notify.NoticeLanding.Loops -> leaveAllFor { showLoops = true }
                io.nisfeb.talon.notify.NoticeLanding.Invites -> leaveAllFor { showInvites = true }
                io.nisfeb.talon.notify.NoticeLanding.Assistant -> leaveAllFor { showAssistant = true }
                is io.nisfeb.talon.notify.NoticeLanding.Chat -> jumpToChat(to.whom)
                null -> Unit
            }
        }
    }
    // Left before its event was found, it is not opened later.
    LaunchedEffect(showCalendar) { if (!showCalendar) noticeCalendarTag = null }
    LaunchedEffect(Unit) {
        io.nisfeb.talon.notify.OpenChatRequests.requests.collect { r ->
            val forShip = r.forShip
            if (forShip != null && sessionStore.all().none { it.ship == forShip }) {
                // A tap for a ship this device no longer knows. Opening
                // the same-named chat on the current ship would be the
                // wrong conversation; nowhere to land, so drop it.
                return@collect
            }
            if (forShip != null && forShip != loggedInShip) {
                leaveShip()
                sessionStore.setActive(forShip)
                loggedInShip = forShip
            }
            jumpToChat(r.whom)
            openChatFocusMessageId = r.postId
        }
    }
    // A lapsed sign-in (the ship refuses the saved cookie): the login form,
    // saying so, with the ship's address filled in. The session stays saved,
    // and Cancel goes back to the ship as it is, as from Add ship.
    val lapsedShips by io.nisfeb.talon.ui.screens.LoginLapses.ships.collectAsState()
    LaunchedEffect(lapsedShips, loggedInShip) {
        val ship = loggedInShip ?: return@LaunchedEffect
        if (!io.nisfeb.talon.ui.screens.LoginLapses.take(ship)) return@LaunchedEffect
        if (ship in lapseHeldOff) return@LaunchedEffect
        sessionStore.all().firstOrNull { it.ship == ship }?.let { io.nisfeb.talon.ui.screens.LoginDraft.url.value = it.shipUrl }
        addingFrom = ship
        lapsing = ship
        leaveShip()
        loggedInShip = null
        loginNotice = io.nisfeb.talon.ui.screens.lapsedLoginNotice(ship)
    }

    // Keyboard-shortcut request flags. Hoisted outside key() so the
    // onPreviewKeyEvent handler (on the Surface inside key()) can flip
    // them, and DmListScreen (also inside key()) can consume them.
    var focusSearchRequest by remember { mutableStateOf(false) }
    // Set when a group is tapped in search; consumed by DmListScreen to
    // scroll-to + expand that group on the home list.
    var revealGroupRequest by remember { mutableStateOf<String?>(null) }
    var showNewDmRequest by remember { mutableStateOf(false) }

    // Used by the onPreviewKeyEvent handler to pick the right modifier
    // key (Cmd on macOS, Ctrl everywhere else).
    val isMacHost = isMacOsHost

    // Seed openChat from the store when we (re)land on a ship — so
    // wide windows restore the user's last conversation instead of
    // showing an empty right pane. Must be AFTER `var openChat` and
    // keyed on loggedInShip so a ship-switch seeds the new ship's entry.
    val seedChat by lastOpenChatStore.state.collectAsState()
    // True once the seed has had its chance for the current ship. Guards
    // the mirror effect below so the pre-seed `openChat == null` at launch
    // doesn't clear the persisted entry before we've restored from it.
    var chatSeeded by remember(loggedInShip) { mutableStateOf(false) }
    LaunchedEffect(loggedInShip) {
        if (loggedInShip != null) {
            if (openChat == null) seedChat[loggedInShip]?.let { openChat = it }
            chatSeeded = true
        }
    }

    // Mirror openChat into the store so the next launch / ship switch
    // restores where the user actually left off: persist on open, and
    // CLEAR on back-out (openChat == null) so closing on the home list
    // reopens to the list rather than forcing the last chat back open.
    LaunchedEffect(openChat, loggedInShip) {
        val ship = loggedInShip ?: return@LaunchedEffect
        if (!chatSeeded) return@LaunchedEffect
        val whom = openChat
        if (whom != null) lastOpenChatStore.set(ship, whom)
        else lastOpenChatStore.clear(ship)
    }

    // BackHandlers live outside the key block so they observe the
    // global state without being rebuilt on ship change. LIFO — the
    // LAST registered enabled callback wins. Declare in reverse
    // render precedence (chat = lowest, settings = highest).
    PlatformBackHandler(enabled = openChat != null && openThreadParent == null) {
        openChat = null
    }
    PlatformBackHandler(enabled = openThreadParent != null) {
        openThreadParent = null
        openThreadReplyAnchor = null
    }
    // After the chat handler (LIFO): an open note sits inside a notes/
    // channel, so both predicates hold and this must win or back would
    // close the whole notebook instead of the note.
    PlatformBackHandler(enabled = openNoteId != null) {
        openNoteId = null
    }
    // Group info / media drilldown back stack (mobile / compact only —
    // wide windows render these in the right pane and dismiss via the
    // pane's close button). Drilldown predicate is mutually exclusive
    // with group-info so the right one fires regardless of registration
    // order.
    PlatformBackHandler(enabled = groupInfoDrilldown != null) {
        groupInfoDrilldown = null
    }
    PlatformBackHandler(enabled = groupInfoOpenFor != null && groupInfoDrilldown == null) {
        groupInfoOpenFor = null
    }
    PlatformBackHandler(enabled = viewerImageList != null) {
        viewerImageList = null
    }
    PlatformBackHandler(enabled = viewerImageUrl != null && viewerImageList == null) {
        viewerImageUrl = null
    }
    // Notebook: compose overlays the post viewer (which overlays the list).
    PlatformBackHandler(enabled = notebookComposeOpen) {
        notebookComposeOpen = false
        notebookEditPostId = null
    }
    // A gallery / notebook's open post and compose state belong to
    // the channel they were set in: leaving it any way (activity feed,
    // search, a notification, group home) must not carry a post id or
    // an abandoned compose into the next channel of that type.
    LaunchedEffect(openChat) {
        openGalleryPostId = null
        galleryComposeOpen = false
        openNotebookPostId = null
        notebookComposeOpen = false
        notebookEditPostId = null
    }
    // A deep link into a gallery / notebook (search hit, bookmark,
    // notification) names the post; the chat screen is the
    // only consumer of the anchor otherwise, so open the post here.
    LaunchedEffect(openChat, openChatFocusMessageId) {
        val anchor = openChatFocusMessageId ?: return@LaunchedEffect
        when {
            openChat?.startsWith("heap/") == true -> {
                openGalleryPostId = anchor
                openChatFocusMessageId = null
            }
            openChat?.startsWith("diary/") == true -> {
                openNotebookPostId = anchor
                openChatFocusMessageId = null
            }
        }
    }
    PlatformBackHandler(
        enabled = openNotebookPostId != null && !notebookComposeOpen,
    ) { openNotebookPostId = null }
    // Gallery: same precedence.
    PlatformBackHandler(enabled = galleryComposeOpen) { galleryComposeOpen = false }
    PlatformBackHandler(
        enabled = openGalleryPostId != null && !galleryComposeOpen,
    ) { openGalleryPostId = null }
    // Every section, the newest first, by the registry that knows them
    // all. After everything above, which the sections are drawn over;
    // per-section handlers here outranked the newest one, so back could
    // close a section hidden behind the one on screen.
    PlatformBackHandler(enabled = sections.anyOpen) { sections.closeLast() }
    // The profile sheet floats over any section.
    PlatformBackHandler(enabled = profileSheetShip != null) {
        profileSheetShip = null
    }
    // A wish to listen is for the opening it was made for. Left set, the
    // assistant listened again on every later open, unasked. The pages a
    // payment or a terminal asked Settings to start on are the same.
    LaunchedEffect(showAssistant) { if (!showAssistant) assistantListen = false }
    LaunchedEffect(showSettings) {
        if (!showSettings) {
            settingsStartOnLocalShip = false
            settingsStartOnAi = false
            settingsStartOnOrrery = false
        }
    }

    // Ship-scoped graph. Re-keyed on (loggedInShip ?: "__loggedout__")
    // so signing out and back in fully rebuilds session + repo. The
    // DisposableEffect tears down the prior repo before the next
    // composes, which is the only path that doesn't permanently kill
    // repo's scope (see KDoc above).
    val shipKey = loggedInShip ?: "__loggedout__"
    // What waits on a ship's database closing, by ship: forgetting it
    // erases its files, which must not happen while SQLite has them open.
    // Outside the key block, so it outlives the ship it is waiting on.
    val afterShipClose = remember { kotlinx.coroutines.flow.MutableStateFlow<Map<String, () -> Unit>>(emptyMap()) }
    key(shipKey) {
        // Per-ship db + settingsSync. Built inside the key block so a
        // ship switch tears the prior pair down and constructs fresh
        // ones bound to the new ship's SQLite file. Without this the
        // home list keeps showing the prior ship's DMs after switch.
        val db = remember { createDb(shipKey).also { io.nisfeb.talon.ai.AiSpend.dao = it.orrerySent() } }
        val settingsSync = remember { createSettingsSync?.invoke(db) }
        // Per-ship UiSettings. railVisibility's read-flow is sourced
        // from the active ship's rail_item_prefs Room table, so this
        // also has to rebuild on ship switch — otherwise the rail
        // would render the prior ship's hidden-item set after a
        // switch. The other fields (accent, hideComposerButtons, etc.)
        // are per-device and are still served from the same desktop
        // JSON file / SharedPreferences regardless of which db is
        // passed; the impls just don't read those fields from db.
        val uiSettings = remember { createUiSettings(db) }
        // A chat asked for from outside the Chats tab (jumpToChat): to the
        // Chats tab from one that takes the whole area, or it stayed hidden.
        // Leaving Mail closes its thread, as the rail does.
        LaunchedEffect(chatsTabWanted) {
            if (!chatsTabWanted) return@LaunchedEffect
            chatsTabWanted = false
            val tab = uiSettings.activeRailTab.value
            if (tab == RailTab.Mail) {
                openMailThread = null
                mailComposing = null
            }
            if (tab == RailTab.Home || tab == RailTab.Mail || tab == RailTab.Calendar || tab == RailTab.Tasks) {
                uiSettings.setActiveRailTab(RailTab.Chats)
            }
        }
        // The mic processing choice is read by every audio source at creation.
        LaunchedEffect(uiSettings) {
            uiSettings.micProcessing.collect { io.nisfeb.talon.call.MicProcessingSettings.current = it }
        }
        // Preferred desktop dictation microphone mixer ("" = system default).
        LaunchedEffect(uiSettings, desktopMicPicker) {
            uiSettings.desktopMicDevice.collect { desktopMicPicker.selectDevice(it) }
        }

        // tryRestore() pulls the saved ship's cookie + baseUrl into
        // this fresh UrbitSession on first composition. After login,
        // sessionStore has the new entry; the next re-key picks it up.
        val session = remember {
            UrbitSession(http, sessionStore).also { s ->
                // Only the ship this tree is for. Signed out to add a ship,
                // the saved active one was restored here all the same: its
                // mail and calendar polled into the signed-out database, and
                // a call controller started for it.
                val restored = loggedInShip?.let { s.tryRestore(it) }
                if (restored == null && loggedInShip != null) {
                    // The active pointer says a ship is signed in, but
                    // tryRestore couldn't hydrate the session — corrupt
                    // shipUrl, missing entry, etc. Surface it for the
                    // support thread before the LaunchedEffect below
                    // routes us back to login.
                    Log.w(
                        "App",
                        "tryRestore null for active=${sessionStore.activeShip()}",
                    )
                }
            }
        }
        val repo = remember {
            TlonChatRepo(
                db = db,
                settingsSync = settingsSync,
                notificationHealth = notificationHealth,
                installDefaultApps = installDefaultApps,
                initialPatp = loggedInShip.orEmpty(),
            ).also { r -> r.readListener = { whom -> notifier.clear(whom) } }
        }
        // Let user-shaped preferences ride %settings to this user's
        // other devices. Screen-shaped ones stay local by design.
        DisposableEffect(settingsSync, uiSettings) {
            settingsSync?.attachUiSettings(uiSettings, repo.pushScope)
            onDispose { }
        }

        // Trunkline signaling — one controller per logged-in ship
        // composition; the key() re-key tears it down on ship switch.
        // Gated on a live session so the login screen doesn't spin a
        // doomed channel loop.
        val callController =
            if (io.nisfeb.talon.ui.isCallsSupported &&
                callEngineProvider != null &&
                session.shipName != null
            ) {
                remember {
                    io.nisfeb.talon.call.CallController(session, callEngineProvider, sounds = callSounds, defaults = io.nisfeb.talon.call.buildCallDefaults)
                        .also {
                            // A recorded call tells the peer in the chat first.
                            it.recordingNotice = { peer, text -> repo.sendConfirmed(peer, text) }
                            it.start()
                        }
                }
            } else {
                null
            }
        // A login that lapsed (the repo's signedOut): the shell offers to
        // sign in again (LoginLapses), with the session and data kept.
        LaunchedEffect(repo) {
            val ship = loggedInShip ?: return@LaunchedEffect
            repo.signedOut.collect { if (it) io.nisfeb.talon.ui.screens.LoginLapses.lapsed(ship) }
        }
        // Thirty minutes with nothing from the ship: a notification says
        // so, once, where the chat list's red line goes unseen.
        val alertAfterMs = io.nisfeb.talon.ui.LocalSyncThresholds.current.alertAfterMs
        LaunchedEffect(repo, notifier, alertAfterMs) {
            val ship = loggedInShip ?: return@LaunchedEffect
            io.nisfeb.talon.ui.watchShipSilence(
                repo, ship, alertAfterMs,
                post = { title, body -> notifier.notify(title, body, "unreachable:$ship") },
                clear = { notifier.clear("unreachable:$ship") },
            )
        }
        // iOS: notifications from the owner's own ship once its %trunk can
        // send them (wire 11), with the relay only the Apple hop. Again when
        // the phone's tokens change, so the gateway has the new ones.
        if (io.nisfeb.talon.ui.isRelayNotificationSetupNeeded) {
            LaunchedEffect(repo) {
                val ship = loggedInShip ?: return@LaunchedEffect
                val ports = io.nisfeb.talon.notify.ShipPushPorts(
                    trunkWire = { repo.trunkWire() },
                    poke = { body -> repo.pokeRaw(io.nisfeb.talon.call.TrunkWire.AGENT, io.nisfeb.talon.notify.TrunkPush.MARK, body) },
                    register = { id ->
                        io.nisfeb.talon.notify.gatewayRegistration(
                            ship, id, relaySettings, relayClient, pushTokenProvider,
                            caps = io.nisfeb.talon.notify.TrunkPush.iosCaps(badges = relaySettings.badges.value),
                        )
                    },
                    relayUnregister = { id -> relayClient.unregister(id, io.nisfeb.talon.notify.RelayClient.REASON_SHIP_PUSH) },
                    newId = { io.nisfeb.talon.data.newGid() },
                )
                // Only in front: the test push counts only when Talon is open
                // to take it, and a backgrounded wait unregistered a working
                // device. Again when %trunk lands after sign-in (Talon
                // installs it), not only at the next start.
                launch {
                    io.nisfeb.talon.notify.keepMovingToShipPush(
                        ship, relaySettings, ports,
                        bootstrapping = kotlinx.coroutines.flow.combine(
                            repo.bootstrapping, appForeground ?: kotlinx.coroutines.flow.flowOf(true),
                        ) { busy, front -> busy || !front },
                        trunkArrived = io.nisfeb.talon.call.TrunkArrivals.arrived.filter { it == ship }.map { },
                    ) {
                        io.nisfeb.talon.util.Log.i("ShipPush", "$ship: $it")
                    }
                }
                // Once moved, a new token or the badge switch is told to the
                // ship at once (an upsert): the ship counts the badge only for
                // a device that says so ("badge" cap, wire 12).
                kotlinx.coroutines.flow.merge(
                    pushTokenProvider.changes.drop(1),
                    relaySettings.badges.drop(1).map { },
                ).collect {
                    if (relaySettings.viaShipPush(ship)) {
                        io.nisfeb.talon.util.Log.i("ShipPush", "$ship: ${io.nisfeb.talon.notify.moveToShipPush(ship, relaySettings, ports)}")
                    }
                }
            }
        }
        // Quiet hours carry this clock's minutes from UTC, for the ship.
        LaunchedEffect(Unit) { io.nisfeb.talon.ui.keepQuietClock(uiSettings) }
        // The unread count on the app icon, by the owner's choice (iOS):
        // set while open, and told to whoever pushes, so each alert while
        // closed adds one to the true count. Off clears it everywhere.
        if (io.nisfeb.talon.ui.isAppIconBadgeSupported) {
            val badgesOn by relaySettings.badges.collectAsState()
            LaunchedEffect(db, badgesOn) {
                val ship = loggedInShip ?: return@LaunchedEffect
                if (!badgesOn) {
                    appIconBadge.set(0)
                    io.nisfeb.talon.notify.reportBadge(ship, null, relaySettings, relayClient)
                    return@LaunchedEffect
                }
                kotlinx.coroutines.flow.combine(
                    db.unreads().streamWithMentions(),
                    db.threadUnreads().streamNotified(),
                    repo.notifiedTotal,
                ) { chats, threads, base ->
                    // The ship's own total when it has said one: the number
                    // its %trunk puts on the alerts (wire 12).
                    base ?: io.nisfeb.talon.notify.badgeCount(chats, threads)
                }
                    .distinctUntilChanged()
                    .collectLatest { n: Int ->
                        appIconBadge.set(n)
                        // A burst of reads settles before the relay hears of it.
                        kotlinx.coroutines.delay(1_500)
                        io.nisfeb.talon.notify.reportBadge(ship, n, relaySettings, relayClient)
                    }
            }
        }
        // A comet's first login: join Nisfeb Software, put the calling
        // desk on the ship, and open the group's chat once it arrives.
        LaunchedEffect(repo, pendingLanding) {
            val flag = landingFor(pendingLanding, loggedInShip) ?: run {
                // Another ship's, or none: its banner is not this ship's.
                landingProgress = null
                return@LaunchedEffect
            }
            val began = nowMs()
            landingHidden = false
            fun step(text: String) {
                val secs = (nowMs() - began) / 1000
                io.nisfeb.talon.util.Log.i("Landing", "$text (${secs}s)")
                if (!landingHidden) landingProgress = io.nisfeb.talon.ui.LandingProgress(text, secs, slow = secs > 600)
            }
            step("Connecting to your Groundwire node")
            repo.bootstrapping.first { !it }
            // Join, then keep reconciling the group list until the group
            // is really here. A fresh comet is busy with updates and the
            // calling desk: it acks late or not at all, and a channel
            // that cycles in between loses the join's facts. The join
            // poke is idempotent, so it is repeated while we wait. There
            // is no deadline: a slow machine took eleven minutes and the
            // old ten-minute cutoff called that a failure just as the
            // group arrived. After ten minutes the banner only says it
            // is slow, and the pokes space out.
            var lastJoin = 0L
            var asks = 0
            while (db.groups().getGroup(flag) == null) {
                val slow = nowMs() - began > 600_000L
                if (nowMs() - lastJoin > (if (slow) 90_000L else 30_000L)) {
                    asks++
                    step(if (asks == 1) "Joining Nisfeb Software" else "Joining Nisfeb Software, try $asks. The node is still installing updates")
                    runCatching { repo.acceptInvite(flag) }
                    lastJoin = nowMs()
                }
                runCatching { repo.refreshGroups() }
                if (db.groups().getGroup(flag) == null) {
                    step(if (asks <= 1) "Waiting for the node to confirm the group" else "Joining Nisfeb Software, try $asks. The node is still installing updates")
                    kotlinx.coroutines.delay(if (slow) 15_000 else 5_000)
                }
            }
            // The desk is expected; only a failure is worth a dialog.
            callController?.installTrunkQuietly()
            // The group row lands before its channels do, sometimes by
            // minutes, and the channel facts can be lost the same way
            // the join's were. Keep reconciling until a chat channel is
            // really there.
            var whom: String? = null
            var polls = 0
            while (whom == null) {
                whom = db.groups().streamChannelsForGroup(flag).first()
                    .firstOrNull { it.nest.startsWith("chat/") }?.nest
                if (whom == null) {
                    polls++
                    step("Joined Nisfeb Software. Waiting for its channels to arrive" + if (polls > 6) " (the node is still busy)" else "")
                    runCatching { repo.refreshGroups() }
                    kotlinx.coroutines.delay(if (nowMs() - began > 600_000L) 15_000 else 5_000)
                }
            }
            openChat = whom
            // From Home, Mail or Calendar, which take the whole area, the
            // chat opened out of sight.
            chatsTabWanted = true
            revealGroupRequest = flag
            // Now the messages: the chat opens empty until its first
            // page is fetched, so the banner stays up for that too.
            step("Opening the chat and loading messages")
            runCatching { repo.refreshConversation(whom, count = 30) }
            kotlinx.coroutines.withTimeoutOrNull(60_000) {
                db.messages().stream(whom).first { it.isNotEmpty() }
            }
            step("Ready")
            pendingLanding = null
            landingProgress = null
        }
        val partyLine = remember(callController, peerLinkFactory) {
            if (callController != null && peerLinkFactory != null) {
                io.nisfeb.talon.call.PartyLine(
                    http,
                    peerLinkFactory,
                    callSounds,
                    videoSupported = io.nisfeb.talon.ui.isPartyVideoSupported,
                    displayName = { io.nisfeb.talon.ui.partyName(db.contactMap().value, shipKey) },
                )
                    .also { line ->
                        callController.onTicket = { host, ticket ->
                            callController.joinGranted(line, host, ticket, shipKey)
                        }
                        callController.onDenied = { name, why -> line.showRefused(name, why) }
                    }
            } else {
                null
            }
        }
        // The screen off at the ear on the earpiece, as TalonApp.kt does it.
        io.nisfeb.talon.ui.CallProximityEffect(callController?.state, partyLine?.state, audioDevices, callProximity)
        LaunchedEffect(partyLine, callController) {
            // A 1:1 call and a party line can be live at the same time,
            // and every setMuted is per-track — CallController's mute
            // physically cannot quiet the party mic. Answering a private
            // call while unmuted on a group line broadcast the whole
            // conversation to the room. Mute the line for the call.
            val line = partyLine ?: return@LaunchedEffect
            callController?.state?.collect { st ->
                if (st is io.nisfeb.talon.call.CallUiState.Active) line.setMuted(true)
            }
        }
        // Keyed on the line itself, not the controller: if the line is
        // ever replaced (a factory that isn't stable across
        // recomposition did exactly this on iOS), the old one must be
        // left — or it stays connected with no UI and the next join
        // opens a second audio line.
        DisposableEffect(partyLine) {
            onDispose { partyLine?.leave() }
        }
        DisposableEffect(callController) {
            onDispose {
                partyLine?.leave()
                callController?.stop()
            }
        }
        // Lines created before wire 4 never got bound to their group,
        // so their rosters froze at the opening snapshot and every
        // later group joiner peeks into "not a member". Reconcile
        // whenever the hosted set or the wire changes — idempotent,
        // and a no-op for anyone who hosts nothing.
        callController?.let { c ->
            val bindRooms by c.rooms.collectAsState()
            val bindWire by c.wire.collectAsState()
            LaunchedEffect(bindRooms, bindWire) {
                loggedInShip?.let { me ->
                    io.nisfeb.talon.call.PartyLineHost.bindLegacyRooms(c, db, me)
                }
            }
        }
        // Names for every surface below — calls, cites, the party
        // roster: one collection of the same local-Room flows, hoisted
        // from what used to be three identical ones.
        val callContacts by io.nisfeb.talon.ui.rememberContactMap(db)
        // iOS wires CallKit here — answer/end/mute/hold in, every call
        // and line reported out; no-op on Android and desktop. After
        // the party line, which it reports too, and reading names
        // through the state so a late nickname still shows.
        remember(callController, partyLine) {
            callController?.let { c ->
                io.nisfeb.talon.call.bindNativeCallActions(
                    c,
                    partyLine,
                    nameFor = { ship -> callContacts.displayName(ship) },
                    shipFor = { name -> callContacts.shipForDisplayName(name) },
                )
            }
        }
        // True exactly while the chat pane's partyLineBar slot is
        // composing the inline call/party surfaces (a DisposableEffect
        // in that slot flips it). Tracking actual composition instead
        // of `openChat != null` matters: plenty of branches keep
        // openChat set without rendering DmChatScreen — the compact
        // thread, compact group info, notes/ channels, full-screen
        // overlays — and a live call must float its strip there.
        val inlineCallUiShown = remember { mutableStateOf(false) }
        // Curated contact book (from %contacts /v1/book) — gates the
        // "Add to contacts" affordances and backs the Contacts screen.
        val bookContacts by repo.bookContacts.collectAsState()
        // Per-ship menu-seen store. Constructed inside the
        // key(shipKey) block so a ship-switch starts collecting from
        // the new ship's persisted file (the host's createMenuSeen
        // factory routes to a per-ship pref / JSON file).
        val menuSeen = remember(shipKey) { createMenuSeen(shipKey) }
        // On-device sentence embedder for smart search + highlights.
        // Lazy under the hood — model load happens on the first
        // SemanticSearch / computeHighlights call. Per-ship since the
        // indexer is bound to this ship's DB.
        val searchEmbedderClient = remember(db) {
            createSearchEmbedderClient?.invoke(db)
        }

        val aiState by aiSettings.state.collectAsState()

        val loopScope = rememberCoroutineScope()

        // Mail lives on the ship's own HTTP surface, not the eyre
        // channel, so it needs only the session's cookie-bearing client.
        // The assistant's runs, over a scope that outlives its section: a
        // run goes on when the Assistant is left, and dots its icon when done.
        val assistantScope = rememberCoroutineScope()
        val assistantSession = remember(db) { io.nisfeb.talon.ui.screens.AssistantSession(assistantScope) }
        val mailRepo = remember(session, db, loggedInShip) {
            io.nisfeb.talon.mail.MailRepo(
                session.http, loopScope,
                rows = db.mailRows(),
                threadDir = loggedInShip?.let { io.nisfeb.talon.mail.MailThreadFiles.dirFor(it) },
            )
        }

        // Word names for planets and moons, fetched once per ship and
        // kept. One call, here rather than at each of the places a
        // ContactMap is built: those would each ask for the same ships
        // and the two hosts would drift apart, which is how this file
        // and TalonApp have parted company before.
        LaunchedEffect(session, db) {
            val url = session.baseUrl
            if (url.isNullOrBlank()) return@LaunchedEffect
            io.nisfeb.talon.ui.AzimuthNames.keepWarm(
                db.contacts().stream(),
                io.nisfeb.talon.ui.EyreAzimuthRpc(session.http, url),
            )
        }
        // Mail and the link handler's lattice are both stock desks of the
        // Grubbery shell, so the install is one thing offered from two places.
        val grubberyInstall: (suspend () -> Result<Unit>)? = remember(session) {
            io.nisfeb.talon.urbit.LatticeInstall.grubbery(
                http,
                { sessionStore.active()?.shipUrl },
                cookie = { sessionStore.active()?.let { "${it.cookieName}=${it.cookieValue}" } },
            ) { app, mark, body -> runCatching { repo.pokeRaw(app, mark, body) }.isSuccess }
        }
        val homePlaceRaw by uiSettings.homePlace.collectAsState()
        val homePlace = remember(homePlaceRaw) {
            io.nisfeb.talon.ui.HomePlaceCodec.decode(homePlaceRaw)
        }
        // Only ever called when somebody types a place and asks; see the
        // note on the class about what leaves the machine.
        val placeLookup = remember(http) { io.nisfeb.talon.ui.OpenMeteoPlaces(http).asLookup() }
        val deviceLocation = io.nisfeb.talon.ui.rememberDeviceLocation()
        val chatLocationProvider = io.nisfeb.talon.ui.rememberChatLocationProvider()
        val weatherFor = remember(http) { io.nisfeb.talon.ui.OpenMeteoWeather(http).asLookup() }
        val homeFahrenheit by uiSettings.homeFahrenheit.collectAsState()
        val homeLayoutRaw by uiSettings.homeLayout.collectAsState()
        val homeLayout = remember(homeLayoutRaw) {
            io.nisfeb.talon.ui.HomeLayoutCodec.decode(homeLayoutRaw)
        }
        // Collected above the navigation for the same reason the
        // weather is: held inside the page it comes back empty and the
        // status list flashes through "none" on every return.
        val homeStatuses by remember(db) { db.contacts().streamStatusFeed() }
            .collectAsState(initial = emptyList())
        val homeInvites = repo.invitesFlow.collectAsState().value
            ?.map { it.flag }.orEmpty()
        val homeTwentyFourHour by uiSettings.homeTwentyFourHour.collectAsState()

        // Kept here rather than inside HomeScreen, which is torn down
        // every time somebody looks at their messages. Held below the
        // navigation it came back empty, so the dial redrew with no
        // weather and then popped when the answer landed. Up here it is
        // already waiting, and the panel's own cross-fades carry any
        // change that arrived while it was away.
        var homeWeather by remember { mutableStateOf<io.nisfeb.talon.ui.SkyClock.Sky?>(null) }
        LaunchedEffect(homePlace, weatherFor) {
            val where = homePlace
            if (where == null) {
                homeWeather = null
                return@LaunchedEffect
            }
            var fetchedAt = 0L
            val backoff = io.nisfeb.talon.ui.FetchBackoff()
            while (true) {
                val now = nowMs()
                if (backoff.ready(now) &&
                    io.nisfeb.talon.ui.screens.weatherIsStale(fetchedAt, now)
                ) {
                    weatherFor(where).onSuccess {
                        homeWeather = it
                        fetchedAt = nowMs()
                        backoff.onSuccess()
                    }.onFailure { backoff.onFailure(now) }
                }
                delay(60_000L)
            }
        }
        val mailAvailability by mailRepo.availability.collectAsState()
        // Null until the nexus answers, so nothing offers mail on a ship
        // that has none.
        // Call from a profile: where this ship has %trunk (a wire read off it).
        val trunkWire by remember(callController) {
            callController?.wire ?: kotlinx.coroutines.flow.MutableStateFlow(0)
        }.collectAsState()
        val callTarget: ((String) -> Unit)? = remember(callController, trunkWire > 0) {
            if (callController != null && trunkWire > 0) { peer: String -> callController.placeCall(peer) } else null
        }
        val mailTarget: ((String) -> Unit)? =
            if (mailAvailability == io.nisfeb.talon.mail.MailAvailability.PRESENT) {
                { peer ->
                    // Out of whatever the profile was opened over: Mail is
                    // a tab, drawn beneath every section, so over Contacts
                    // the tap did nothing anyone could see.
                    leaveAllFor {
                        mailComposing = io.nisfeb.talon.ui.screens.MailIntent(to = listOf(peer))
                        uiSettings.setActiveRailTab(RailTab.Mail)
                    }
                }
            } else null
        val mailShipUrl = if (loggedInShip != null) sessionStore.active()?.shipUrl else null
        LaunchedEffect(mailRepo, mailShipUrl) {
            if (mailShipUrl != null) mailRepo.attach(mailShipUrl) else mailRepo.detach()
        }
        // The calendar rides the same surface as mail.
        val calendarRepo = remember(session) {
            io.nisfeb.talon.calendar.CalendarRepo(session.http, loopScope, cache = db.calendarCache())
        }
        LaunchedEffect(calendarRepo, mailShipUrl) {
            if (mailShipUrl != null) calendarRepo.attach(mailShipUrl) else calendarRepo.detach()
        }
        // Orrery rides the same surface, under a key of its own.
        val orreryRepo = remember(session, db) {
            io.nisfeb.talon.orrery.OrreryRepo(
                session.http, loopScope, db, io.nisfeb.talon.ui.platformLabel, searchEmbedderClient,
                cloud = io.nisfeb.talon.orrery.CloudTriage(
                    io.nisfeb.talon.orrery.frontierReadsMessages(aiSettings),
                ) { aiSettings.state.value },
                book = { repo.bookContacts.value },
                decide = io.nisfeb.talon.orrery.DecideControl(uiSettings.orreryDecide, uiSettings::setOrreryDecide),
                location = locationControl,
            )
        }
        // Orrery runs only when the owner turned it on (Settings > Orrery),
        // for all their devices: off, nothing probes, pushes or listens.
        val orreryGate = aiState.savedProfile?.orrery
        LaunchedEffect(orreryRepo, mailShipUrl, loggedInShip, orreryGate == true) {
            val ship = loggedInShip
            if (orreryGate == true && mailShipUrl != null && ship != null) orreryRepo.attach(mailShipUrl, ship) else orreryRepo.detach()
        }
        LaunchedEffect(orreryRepo, mailShipUrl, loggedInShip, orreryGate) {
            val url = mailShipUrl ?: return@LaunchedEffect
            val ship = loggedInShip ?: return@LaunchedEffect
            io.nisfeb.talon.orrery.settleOrreryGate(orreryGate, db, aiSettings, orreryRepo, url, ship)
        }
        // The non-chat half of the Activity feed: every non-chat local
        // notification (orrery, loop, armillary, invite, dm request) records
        // a notice here next to the toast, so Activity can show it.
        val noticeRepo = remember(db, loopScope) {
            io.nisfeb.talon.notify.NoticeRepo(db.notices(), loopScope)
        }
        // Armillary rides the same surface again: the owner's cookie,
        // and the AI settings, where the provider row it keeps lives.
        // The notifier is for a payment landing while the window is
        // behind the browser.
        val armillaryRepo = remember(session, aiSettings, notifier, noticeRepo) {
            io.nisfeb.talon.armillary.ArmillaryRepo(session.http, loopScope, aiSettings, notifier, noticeRepo)
        }
        val reinsRepo = remember(session, aiSettings) {
            io.nisfeb.talon.reins.ReinsAiRepo(session.http, loopScope, aiSettings, sessionProvider = { session })
        }
        androidx.compose.runtime.DisposableEffect(reinsRepo) {
            onDispose { runCatching { reinsRepo.detach() } }
        }
        LaunchedEffect(armillaryRepo, reinsRepo, mailShipUrl, loggedInShip) {
            val ship = loggedInShip
            if (mailShipUrl != null && ship != null) {
                armillaryRepo.attach(mailShipUrl, ship)
                reinsRepo.attach(mailShipUrl, ship)
            } else {
                armillaryRepo.detach()
                reinsRepo.detach()
            }
        }
        // Back in front: the vendor's picks and the account read again.
        val armillaryWindow = androidx.compose.ui.platform.LocalWindowInfo.current
        LaunchedEffect(armillaryRepo, reinsRepo) {
            androidx.compose.runtime.snapshotFlow { armillaryWindow.isWindowFocused }.collect {
                if (it) {
                    armillaryRepo.resumed()
                    reinsRepo.resumed()
                } else {
                    armillaryRepo.paused()
                }
            }
        }
        val orreryActions by orreryRepo.actions.collectAsState()
        // The private model, from Settings, into the ladder.
        LaunchedEffect(aiSettings, uiSettings) {
            io.nisfeb.talon.orrery.movePrivateModelIn(aiSettings, uiSettings)
            aiSettings.state.collect { io.nisfeb.talon.orrery.LocalModels.usePrivate(it.triagePrivateSlot()) }
        }
        var openAction by remember { mutableStateOf<io.nisfeb.talon.orrery.OrreryAction?>(null) }
        openAction?.takeIf { orreryGate == true }?.let { action ->
            io.nisfeb.talon.ui.OrreryActionDialog(
                action = action,
                orrery = orreryRepo,
                onClose = { openAction = null },
                twentyFourHour = uiSettings.homeTwentyFourHour.collectAsState().value,
            )
        }
        // Desktop loop runner. No AlarmManager on desktop, so loops run
        // via a while-open ticker (below, inside the logged-in guard) plus
        // the "Run now" button. Built here so both the ticker and the
        // LoopsScreen branch share one instance. Full tool catalog —
        // LoopRunner keeps write tools only for loops that opted in.
        // Web access belongs to the assistant: with it off both web tools
        // hard-refuse, so gate their PRESENCE (as AssistantScreen does)
        // rather than hand a scheduled run a tool it can only fail with.
        val loopWebOn = aiState.assistantOn()
        val loopBraveOn = loopWebOn && aiState.braveSearch() != null
        val loopBareHttp = remember { io.nisfeb.talon.util.createAppHttpClient() }
        androidx.compose.runtime.DisposableEffect(loopBareHttp) {
            onDispose { loopBareHttp.close() }
        }
        val loopRunner = remember(db, repo, searchEmbedderClient, loopWebOn, loopBraveOn, mailRepo, calendarRepo, loopBareHttp, reinsRepo) {
            val agentClient = io.nisfeb.talon.ai.AgentClient(
                feature = io.nisfeb.talon.ai.AiFeature.Assistant,
                reinsClient = { reinsRepo.inferenceClient() },
            ) { aiSettings.state.value.forFeature(io.nisfeb.talon.ai.AiFeature.Assistant) }
            io.nisfeb.talon.ai.LoopRunner(
                loops = db.loops(),
                runs = db.loopRuns(),
                holds = db.loopHolds(),
                tools = io.nisfeb.talon.ai.ToolCatalog.default(
                    repo, db, searchEmbedderClient,
                    braveSearch = if (loopBraveOn) {
                        io.nisfeb.talon.ai.BraveSearchClient { aiSettings.state.value }
                    } else {
                        null
                    },
                    urlFetcher = if (loopWebOn) {
                        io.nisfeb.talon.ai.UrlFetcher { aiSettings.state.value }
                    } else {
                        null
                    },
                    places = if (loopBraveOn) io.nisfeb.talon.ai.BraveSearchClient { aiSettings.state.value } else null,
                ) { it } + io.nisfeb.talon.ai.actionTools(
                    // The mail, calendar, task and event tools, as the assistant has them;
                    // no calls, since no one is there to talk.
                    io.nisfeb.talon.ai.AssistantActions(
                        db = db, contacts = { callContacts }, mail = mailRepo, calendar = calendarRepo,
                        zone = { io.nisfeb.talon.ui.screens.zoneFor(calendarRepo.zone.value) },
                        send = { whom, text -> repo.send(whom, text) },
                    ),
                ),
                // No orrery here. A loop runs headless on a timer, and
                // reconfiguring the ship is not something to wake up
                // and find done. The assistant has them; a loop asks a
                // person. Android's Loops has no orrery handle either,
                // and the two shells agreeing is the point.
                completer = { sys, msgs, t -> agentClient.completeWithTools(sys, msgs, t) },
                aiConfig = { aiSettings.state.value },
                // One device runs a scheduled write fire — the %settings lease
                // (SettingsSyncImpl implements LoopWriteCoordinator). Noop when
                // there's no sync channel (a write loop needs the ship anyway).
                coordinator = settingsSync ?: io.nisfeb.talon.ai.LoopWriteCoordinator.Noop,
                // Keyed on the loop, so a click opens Loops
                // (openNotificationKey), where a held call waits.
                notify = { loopId, title, body ->
                    notifier.notify(title, body, "loop:$loopId")
                    noticeRepo.record(
                        "loop:$loopId", io.nisfeb.talon.notify.NoticeRepo.DOMAIN_ASSISTANT,
                        "loop-result", title, body, "loop:$loopId",
                    )
                },
                extraTools = {
                    val mcp = runCatching {
                        io.nisfeb.talon.ai.McpHub.allTools(
                            io.nisfeb.talon.ai.McpHub.connectAll(
                                uiSettings.mcpServers.value,
                                io.nisfeb.talon.ai.McpSurface.Loops,
                                repo.shipHttp,
                                repo.shipBaseUrl,
                                loopBareHttp,
                            ),
                        )
                    }.getOrDefault(emptyList())
                    val ship = repo.ownShip
                    val shipHttp = repo.shipHttp
                    val shipBase = repo.shipBaseUrl
                    val memory = if (!ship.isNullOrBlank() && shipHttp != null && !shipBase.isNullOrBlank()) {
                        runCatching {
                            io.nisfeb.talon.ai.LatticeKeys(
                                db.latticeKeys(),
                                ship,
                                io.nisfeb.talon.ai.LatticeApi(shipHttp, loopBareHttp, shipBase),
                                io.nisfeb.talon.ui.platformLabel,
                            ).mind().tools
                        }.getOrDefault(emptyList())
                    } else emptyList()
                    val orreryReads = if (orreryGate == true && orreryRepo.availability.value == io.nisfeb.talon.orrery.OrreryAvailability.PRESENT) {
                        io.nisfeb.talon.ai.orreryTools(orreryRepo).filterNot { it.write || it.spec.name == "orrery_guide" }
                    } else emptyList()
                    orreryReads + memory + mcp
                },
            )
        }
        // Which calendars this device keeps off survives a restart.
        LaunchedEffect(calendarRepo, uiSettings) {
            calendarRepo.seedHidden(uiSettings.hiddenCalendars.value)
            calendarRepo.hidden.collect { uiSettings.setHiddenCalendars(it) }
        }
        LaunchedEffect(calendarRepo, uiSettings) {
            calendarRepo.seedOrder(uiSettings.calendarOrder.value)
            calendarRepo.order.collect { uiSettings.setCalendarOrder(it) }
        }
        LaunchedEffect(calendarRepo, uiSettings) {
            calendarRepo.defaultCalendar.value = uiSettings.defaultCalendar.value
            calendarRepo.defaultCalendar.collect { uiSettings.setDefaultCalendar(it) }
        }
        LaunchedEffect(calendarRepo, uiSettings) {
            calendarRepo.weekView.value = uiSettings.calendarWeekView.value
            calendarRepo.weekView.collect { uiSettings.setCalendarWeekView(it) }
        }
        inviteShipFromCode?.let { ship ->
            io.nisfeb.talon.ui.InviteToGroupDialog(
                db = db, repo = repo, ship = ship, shipName = io.nisfeb.talon.ui.shipHandle(ship),
                onDismiss = { inviteShipFromCode = null },
                onMessage = {
                    inviteShipFromCode = null
                    jumpToChat(ship)
                },
            )
        }
        val calendarInstall: suspend () -> Result<Unit> = remember(session, calendarRepo) {
            // The calendar is a stock desk of the Grubbery shell, fetched
            // with lattice and mail; kiln does not publish it on its own.
            val install = io.nisfeb.talon.urbit.LatticeInstall.grubbery(
                http,
                { sessionStore.active()?.shipUrl },
                cookie = { sessionStore.active()?.let { "${it.cookieName}=${it.cookieValue}" } },
                answers = { url ->
                    runCatching { io.nisfeb.talon.calendar.CalendarApi(session.http, url).config() }.isSuccess
                },
            ) { app, mark, body -> runCatching { repo.pokeRaw(app, mark, body) }.isSuccess }
            val thenRefresh: suspend () -> Result<Unit> = { install().also { calendarRepo.refresh() } }
            thenRefresh
        }
        // One decision in common, delivered through the interface that
        // already exists. Chat notifies twice on this codebase; mail has
        // no reason to inherit that.
        LaunchedEffect(mailRepo, notifier) {
            mailRepo.onNewMail = { news ->
                news.forEach {
                    // Not for the thread or the list on screen, which
                    // already say it (as on Android).
                    val key = "mail:" + it.threadId.ifBlank { "more" }
                    if (key !in io.nisfeb.talon.notify.ShownConversation.keys) notifier.notify(it.title, it.body, key)
                }
            }
        }
        // New orrery proposals notify; one answered anywhere is taken back.
        // Not while Actions is on screen: the list is the news.
        LaunchedEffect(orreryRepo, notifier, noticeRepo) {
            // Shares with no end still run: said every thirty days, on the device that sends.
            orreryRepo.onAlwaysReminder = { ships ->
                notifier.notify("Location sharing", io.nisfeb.talon.orrery.alwaysReminderText(ships.map { io.nisfeb.talon.ui.shipHandle(it) }), "location:always")
            }
            orreryRepo.onActions = { raise, clear ->
                // The ship's own nag about a late one too: iOS shows it as
                // pushed, under its tag, where the app's own slot is not.
                clear.forEach { notifier.clear("action:$it"); notifier.clear(io.nisfeb.talon.orrery.OVERDUE_TAG_PREFIX + it); noticeRepo.dismiss("orrery:$it") }
                raise.forEach {
                    val key = it.id.ifBlank { "more" }
                    // The inbox records every proposal; the toast is only
                    // suppressed while the Actions list (the news) is open.
                    noticeRepo.record(
                        "orrery:$key", io.nisfeb.talon.notify.NoticeRepo.DOMAIN_ASSISTANT,
                        "orrery-proposal", it.title, it.body, "orrery:$key",
                    )
                    if (!showActions) notifier.notify(it.title, it.body, "action:$key")
                }
            }
        }
        // "Run now", from both the Loops screen and the assistant's jobs pane.
        val runLoopNow: (Long) -> Unit = { loopId ->
            loopScope.launch {
                db.loops().get(loopId)?.let { loopRunner.runLoop(it) }
                loopScheduler.reschedule()
            }
        }
        // Allow on a held call; on the loops' scope, so leaving Loops does not stop it.
        val allowHeld: (Long) -> Unit = { holdId -> loopScope.launch { loopRunner.allow(holdId) } }

        // Kick off the embedder index as soon as ANY feature that
        // depends on it is enabled — smart search, topic clusters, or
        // important-message highlights. Previously start() only ran
        // when SearchScreen mounted, which meant the topic icon and
        // highlights would render an empty / "go to Search to index"
        // state until the user happened to open Search. start() is a
        // no-op if already running, so flipping any toggle (or cold-
        // launching with one already on) just wakes the indexer once.
        // Off stops it, mid-session too.
        LaunchedEffect(searchEmbedderClient, aiState.smartFeaturesEnabled) {
            val client = searchEmbedderClient ?: return@LaunchedEffect
            if (aiState.smartFeaturesEnabled) runCatching { client.start() } else runCatching { client.stop() }
        }

        // Populate message_media for messages that pre-date Task 2.3's
        // ingest hook. Skipped on fresh installs (nothing to backfill).
        // Runs once per db instance; subsequent launches are no-ops.
        LaunchedEffect(db) {
            runCatching { MediaBackfillWorker.runIfNeeded(db) }
                .onFailure { Log.w("MediaBackfill", "backfill failed: $it") }
        }

        DisposableEffect(Unit) {
            val stopWork: suspend () -> Unit = {
                repo.stopAndJoin()
                searchEmbedderClient?.stop()
            }
            val liveHandles = if (loggedInShip != null && session.shipName != null) {
                LiveShipHandles(ship = loggedInShip!!, db = db, repo = repo, session = session)
            } else {
                null
            }
            onShipWork(stopWork)
            if (liveHandles != null) onLiveShip(liveHandles)
            onDispose {
                onShipWork(null)
                if (liveHandles != null) onLiveShip(null)
                runCatching { repo.stop() }
                // Defer the close 2s so the prior composition's Flow
                // collectors unwind, then stop the ship's own work and
                // wait for it: the delay alone let the indexer, a
                // bootstrap or a sync write run into the close, which is
                // a native crash. Matches production's
                // TalonApplication.scheduleShipScopedTeardown.
                val dying = db
                val dyingShip = shipKey
                // Fire-and-forget deferred close that must outlive this
                // composition (a re-key) — GlobalScope is deliberate, the
                // daemon Thread this replaces had the same lifetime.
                GlobalScope.launch(ioDispatcher) {
                    delay(2_000)
                    val closed = io.nisfeb.talon.data.closeAfterWork(dying, stopWork = stopWork)
                    var then: (() -> Unit)? = null
                    afterShipClose.update { waiting -> then = waiting[dyingShip]; waiting - dyingShip }
                    // Left open, its files stay: the pending marker erases
                    // them at the next launch instead.
                    if (closed) then?.let { runCatching(it) }
                }
            }
        }

        // tryRestore-failure recovery. If loggedInShip says a ship
        // is signed in but the session couldn't actually restore
        // (shipName stayed null), wipe the bad sessionStore entry
        // and reset loggedInShip so the next re-key lands on
        // LoginScreen — and surface a notice so the user knows
        // why they got logged out, instead of assuming the app
        // randomly forgot.
        LaunchedEffect(Unit) {
            if (loggedInShip != null && session.shipName == null) {
                val staleShip = sessionStore.activeShip()
                runCatching {
                    staleShip?.let {
                        sessionStore.remove(it)
                        io.nisfeb.talon.ui.SecureInfinitumPortalSessionStore.clearForShip(it)
                    }
                }
                loginNotice = if (staleShip != null) {
                    "Couldn't restore your session for $staleShip — please sign in again."
                } else {
                    "Couldn't restore your session — please sign in again."
                }
                loggedInShip = null
            }
        }

        // Re-arm background scheduling whenever the active ship (including
        // sign-out) or AI key readiness changes (no-op on desktop; arms or
        // cancels BGProcessingTask on iOS).
        LaunchedEffect(shipKey, aiState.loopsCanRun(), loopScheduler) {
            loopScheduler.reschedule()
        }

        if (loggedInShip != null && session.shipName != null) {
            LaunchedEffect(Unit) { repo.start(session) }

            // Relay AI settings mutations to %settings on the active
            // ship's SettingsSync. Per-feature toggles push every
            // time; cloud-key fields are gated inside pushAiSettings
            // on local syncEnabled. Re-binds when the active ship
            // (and therefore settingsSync) switches; the latest bind
            // wins, so older ships' instances stop receiving relays.
            // Re-using onStateChange — single-listener model.
            //
            // Note: Android calls TalonApp.kt instead of App.kt, so
            // this LaunchedEffect never runs there. The Android
            // aiSettings.onStateChange binding lives in
            // TalonApplication.onCreate. Don't move it here without
            // also fixing that path.
            LaunchedEffect(settingsSync, aiSettings) {
                val sink = settingsSync ?: return@LaunchedEffect
                val scope = this
                aiSettings.onStateChange = { _, _ ->
                    scope.launch {
                        runCatching { sink.pushAiSettings() }
                    }
                }
            }

            // While-open loop ticker: runs due loops once a minute while the
            // app is active. Bounded to the logged-in session and cancelled on
            // ship re-key / app exit. On iOS (`appForeground != null`), pauses
            // while backgrounded so it cannot race BGTaskScheduler wakes, and
            // re-arms the background task as the app enters background.
            val loopForeground by remember(appForeground) {
                appForeground ?: kotlinx.coroutines.flow.flowOf(true)
            }.collectAsState(
                initial = (appForeground as? kotlinx.coroutines.flow.StateFlow<Boolean>)?.value ?: true,
            )
            LaunchedEffect(loopRunner, loopForeground, loopScheduler) {
                if (!loopForeground) {
                    loopScheduler.reschedule()
                    return@LaunchedEffect
                }
                while (true) {
                    runCatching { loopRunner.runDue() }
                        .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
                    kotlinx.coroutines.delay(60_000)
                }
            }

            // Desktop "is the user actually here" signal = window focus.
            // Drives the repo's auto-mark-read gate so a chat left open in
            // an unfocused / minimized window doesn't silently read its
            // incoming messages, and feeds the notification suppression
            // below. Without this, a DM open in a background window got
            // neither an unread badge nor a notification.
            val windowInfo = LocalWindowInfo.current
            LaunchedEffect(repo, windowInfo, appForeground) {
                if (appForeground != null) {
                    // A process that was suspended comes back with a
                    // dead event stream and no way to know it short of
                    // the ninety-second watchdog; reconnecting at once
                    // is what Android does on ON_START, and it is why
                    // new messages were slow to show on iOS.
                    var was = true
                    appForeground.collect { front ->
                        repo.setForeground(front)
                        mailRepo.setForeground(front)
                        calendarRepo.setForeground(front)
                        orreryRepo.setForeground(front)
                        if (front && !was) {
                            repo.forceReconnect()
                            // The next assistant reads the owner's skills again.
                            io.nisfeb.talon.ai.LatticeKeys.refreshSkills()
                        }
                        was = front
                    }
                } else {
                    snapshotFlow { windowInfo.isWindowFocused }
                        .collect { focused ->
                            repo.setForeground(focused)
                            // Coming back to the window is one of the four
                            // things that makes the mailbox ask again.
                            mailRepo.setForeground(focused)
                            calendarRepo.setForeground(focused)
                            orreryRepo.setForeground(focused)
                            if (focused) {
                                io.nisfeb.talon.ai.LatticeKeys.refreshSkills()
                                launch { runCatching { repo.refreshBlocked() } }
                            }
                        }
                }
            }

            // New pending DM request → tray notification. Always fires
            // (an unaccepted request has no "open" state to suppress
            // against), so a brand-new DM no longer arrives silently.
            DisposableEffect(repo, notifier) {
                repo.dmInviteListener = { ship ->
                    val blocked = repo.blockedShips.value.orEmpty()
                    if (ship !in blocked) {
                        // Held, not dropped: it still waits under Requests, and in the notices.
                        if (io.nisfeb.talon.ui.requestReaches(uiSettings.reach.value, ship, ship in repo.bookContacts.value, io.nisfeb.talon.ui.localMinuteOfDay(), blocked)) {
                            runCatching { notifier.notify(callContacts.displayName(ship), "wants to message you", "dm:$ship") }
                        }
                        noticeRepo.record(
                            "dm:$ship", io.nisfeb.talon.notify.NoticeRepo.DOMAIN_CHAT, "dm-request",
                            callContacts.displayName(ship), "wants to message you", "dm:$ship",
                        )
                    }
                }
                // A new group invite is as easy to miss as a DM request —
                // toast it the same way so it doesn't sit unseen behind a
                // badge you have no reason to check.
                repo.groupInviteListener = { invite ->
                    val blocked = repo.blockedShips.value.orEmpty()
                    if (invite.inviter == null || invite.inviter !in blocked) {
                        val name = invite.title ?: invite.flag
                        val from = invite.inviter?.let { " from " + callContacts.displayName(it) } ?: ""
                        // Quiet hours hold an invite too, but a favourite's; it still waits under Invites.
                        if (io.nisfeb.talon.ui.messageReaches(uiSettings.reach.value, invite.inviter.orEmpty(), io.nisfeb.talon.ui.localMinuteOfDay(), blocked)) {
                            runCatching { notifier.notify(name, "invited you to a group$from", "invite:${invite.flag}") }
                        }
                        noticeRepo.record(
                            "invite:${invite.flag}", io.nisfeb.talon.notify.NoticeRepo.DOMAIN_CHAT, "group-invite",
                            name, "invited you to a group$from", "invite:${invite.flag}",
                        )
                    }
                }
                onDispose {
                    repo.dmInviteListener = null
                    repo.groupInviteListener = null
                }
            }

            // OS notifications for incoming messages. Watches the
            // per-conversation latest-message flow and fires a balloon
            // when a whom's latest id changes to something authored by
            // someone other than us, AND the chat isn't currently open
            // *and focused*, AND the chat isn't muted. Decision logic lives in
            // [diffNewMessageNotifications] — kept pure and unit-tested
            // so the seeding behavior can't silently regress.
            //
            // Notifications are suppressed while [TlonChatRepo.bootstrapping]
            // is true — otherwise a fresh ship-keyed DB plus a long
            // initial scry produces a notification per backfilled
            // message (a horrible "Talon-DOSes-your-tray" experience
            // we shipped in 0.8.1). The baseline is still kept current
            // during bootstrap so the next post-bootstrap emission
            // diffs against the loaded snapshot, not against empty.
            LaunchedEffect(notifier, loggedInShip) {
                var lastSeenIds: Map<String, io.nisfeb.talon.data.MessageEntity> = emptyMap()
                var seeded = false
                kotlinx.coroutines.flow.combine(
                    db.latestPerConversation(),
                    db.notifyPrefs().streamAll(),
                    db.groups().streamChannelGroups(),
                    repo.bootstrapping,
                ) { rows, prefs, channels, bootstrapping ->
                    // A channel with no level of its own follows its group's.
                    val levels = io.nisfeb.talon.data.withGroupLevels(
                        prefs.associate { it.whom to it.level },
                        channels.associate { it.nest to it.groupFlag },
                    )
                    Triple(rows, levels, bootstrapping)
                }
                    .collect { (rows, levels, bootstrapping) ->
                        if (bootstrapping || !seeded) {
                            lastSeenIds = io.nisfeb.talon.notify
                                .seedNewMessageBaseline(rows)
                            seeded = true
                            return@collect
                        }
                        val diff = io.nisfeb.talon.notify
                            .diffNewMessageNotifications(
                                rows = rows,
                                lastSeen = lastSeenIds,
                                ourPatp = loggedInShip,
                                // Only suppress for the open chat while the
                                // window is focused — an unfocused window's
                                // open chat should still notify.
                                openChat = openChat.takeIf { windowInfo.isWindowFocused },
                                levels = levels,
                                storyText = { id, json ->
                                    io.nisfeb.talon.urbit.StoryCache.textFor(id, json)
                                },
                                // Staleness guard: only notify for
                                // messages posted in the last 5 min.
                                // The `bootstrapping` flag flips false
                                // after the shallow scry, but deep-
                                // history + late SSE init keep landing
                                // older messages (especially after a
                                // schema-bump DB wipe re-syncs from
                                // scratch) — without this, all of them
                                // fire as "new". Backlog has old sentMs
                                // and is dropped; live messages pass.
                                nowMs = nowMs(),
                                freshnessMaxAgeMs = 5L * 60_000L,
                                // The name the rest of the app shows,
                                // read as the balloon is built so a
                                // nickname landing late is still used.
                                nameFor = { callContacts.displayName(it) },
                            )
                        lastSeenIds = diff.newLastSeen
                        val minute = io.nisfeb.talon.ui.localMinuteOfDay()
                        val blocked = repo.blockedShips.value.orEmpty()
                        for (n in diff.notifications) {
                            // Quiet hours: only a favourite's gets through; blocked ships never alert.
                            val author = rows.firstOrNull { it.whom == n.whom }?.author ?: n.whom
                            if (!io.nisfeb.talon.ui.messageReaches(uiSettings.reach.value, author, minute, blocked)) continue
                            runCatching { notifier.notify(n.title, n.body, n.whom) }
                        }
                    }
            }
            // Replies, which the diff above never sees. Only those in a
            // thread that counts reach the listener: the repo decides. One
            // this device had before is not news again.
            val replyScope = rememberCoroutineScope()
            DisposableEffect(repo, notifier, loggedInShip) {
                repo.messageListener = { m, _, heard ->
                    // Quiet hours hold a reply as they do a message; blocked ships never alert; a request's waits for Accept.
                    if (m.parentId != null && !heard &&
                        io.nisfeb.talon.ui.messageReaches(uiSettings.reach.value, m.author, io.nisfeb.talon.ui.localMinuteOfDay(), repo.blockedShips.value.orEmpty())
                    ) replyScope.launch {
                        if (db.dmInvites().has(m.whom)) return@launch
                        val level = db.notifyLevelOf(m.whom)
                        io.nisfeb.talon.notify.replyNotification(
                            reply = m,
                            level = level,
                            openChat = openChat.takeIf { windowInfo.isWindowFocused },
                            nowMs = nowMs(),
                            freshnessMaxAgeMs = 5L * 60_000L,
                            storyText = { id, json -> io.nisfeb.talon.urbit.StoryCache.textFor(id, json) },
                            nameFor = { callContacts.displayName(it) },
                        )?.let { n -> runCatching { notifier.notify(n.title, n.body, n.whom) } }
                    }
                }
                onDispose { repo.messageListener = null }
            }
        }


        val themeMode by themePreference.mode.collectAsState()
        val systemDark = isSystemInDarkTheme()
        val darkTheme = when (themeMode) {
            ThemePreference.Mode.System -> systemDark
            ThemePreference.Mode.Light -> false
            ThemePreference.Mode.Dark -> true
        }

        // Effective accent: drives `colorScheme.primary` for every
        // primary-tinted surface (send icon, focused border, ship pip,
        // FilterChip selected, etc). Single override-point so adding
        // a new accent-using composable doesn't need a code change.
        //
        //   * stored Disabled or stored unset on a single-ship login
        //     → null (brand palette stays).
        //   * stored Enabled (or auto-enabled for multi-ship) and
        //     mode = Profile → active ship's contact color.
        //   * mode = Custom → user's hex.
        //   * mode = Brand → null (explicit opt-out also stays brand).
        val accentSettings by uiSettings.accentSettings.collectAsState()
        val powerFeaturesEnabled by uiSettings.powerFeaturesEnabled.collectAsState()
        // A thread's composer follows the setting too; only the chat's did.
        val hideComposerButtons by uiSettings.hideComposerButtons.collectAsState()
        // User font scale (Ctrl/Cmd +/-/0). Layered on top of the
        // density preset's own multiplier below.
        val userFontScale by uiSettings.fontScale.collectAsState()
        val multiShip = remember(loggedInShip) {
            sessionStore.all().size >= 2
        }
        // Pull active ship's profile color upfront so the accent
        // computation is a pure expression below (no conditional
        // composable calls).
        val ownContactsList by remember(db) {
            db.contacts().stream()
        }.collectAsState(initial = emptyList<io.nisfeb.talon.data.ContactEntity>())
        val activeShip = session.shipName ?: loggedInShip
        val profileAccent = remember(ownContactsList, activeShip) {
            if (activeShip == null) null
            else ownContactsList.firstOrNull { it.ship == activeShip }?.color
                ?.let(::parseHexColor)
        }
        val accentEnabled = io.nisfeb.talon.ui.AccentSettings
            .isEnabled(accentSettings, multiShip)
        val accentOverride: androidx.compose.ui.graphics.Color? = remember(
            accentEnabled, accentSettings, profileAccent,
        ) {
            if (!accentEnabled) null
            else when (accentSettings.mode) {
                io.nisfeb.talon.ui.AccentMode.Brand -> null
                io.nisfeb.talon.ui.AccentMode.Custom ->
                    accentSettings.customHex?.let(::parseHexColor)
                io.nisfeb.talon.ui.AccentMode.Profile -> profileAccent
            }
        }
        val themeSettings by uiSettings.themeSettings.collectAsState()
        val fontRepo = io.nisfeb.talon.ui.rememberFontRepo(
            uiSettings, http,
            shipUrl = { sessionStore.active()?.shipUrl },
            cookie = { sessionStore.active()?.let { "${it.cookieName}=${it.cookieValue}" } },
            scope = repo.pushScope,
        )
        val stickerRepo = remember(db, http, repo, settingsSync, uiSettings, relaySettings) {
            io.nisfeb.talon.urbit.StickerRepo(
                db = db,
                http = http,
                chatRepo = repo,
                settingsSync = settingsSync,
                relayEndpoint = { relaySettings.endpoint.value },
                telegramBotToken = { uiSettings.telegramBotToken.value },
                scope = repo.pushScope,
            )
        }
        val syncedStickerPacks by stickerRepo.packs.collectAsState(initial = emptyList())
        LaunchedEffect(stickerRepo, syncedStickerPacks) {
            if (syncedStickerPacks.any { it.hydratedManifestUrl != it.manifestUrl }) {
                runCatching { stickerRepo.syncMissingManifests() }
            }
        }
        var stickerSheet by remember { mutableStateOf<io.nisfeb.talon.ui.StickerSheetTarget?>(null) }
        TalonTheme(
            darkTheme = darkTheme, accentOverride = accentOverride, customTheme = themeSettings.active,
            fontFamily = io.nisfeb.talon.ui.rememberAppFontFamily(uiSettings, fontRepo.files),
        ) {
          // urb:// links: check lattice is installed on our ship,
          // offer to install it (from ~ricsul-bilwyt) if not, then
          // resolve — webview popover on mobile, system browser on
          // desktop. The host emits its own dialog/sheet overlays.
          val platformUriHandler = androidx.compose.ui.platform.LocalUriHandler.current
          val urbLinkHandler = io.nisfeb.talon.ui.rememberUrbLinkHandler(
              http = http,
              shipUrl = { sessionStore.active()?.shipUrl },
              cookie = {
                  sessionStore.active()?.let { "${it.cookieName}=${it.cookieValue}" }
              },
              poke = { app, mark, body ->
                  runCatching { repo.pokeRaw(app, mark, body) }.isSuccess
              },
          )
          val handleTalonLink: (String) -> Boolean = { uri ->
              when (val link = io.nisfeb.talon.urbit.TalonLink.parse(uri)) {
                  // Every section down, not a list of three: a chat
                  // link in a loop's output opened behind Loops.
                  is io.nisfeb.talon.urbit.TalonLink.Chat -> {
                      jumpToChat(link.whom)
                      true
                  }
                  is io.nisfeb.talon.urbit.TalonLink.Message -> {
                      jumpToChat(link.whom)
                      if (link.parentId != null) { openThreadParent = link.parentId; openThreadReplyAnchor = link.id }
                      else openChatFocusMessageId = link.id
                      true
                  }
                  is io.nisfeb.talon.urbit.TalonLink.Mail -> {
                      leaveAllFor {
                          openMailThread = link.threadId
                          uiSettings.setActiveRailTab(RailTab.Mail)
                      }
                      true
                  }
                  is io.nisfeb.talon.urbit.TalonLink.Group -> {
                      leaveAllFor {
                          uiSettings.setActiveRailTab(RailTab.Chats)
                          openGroupHomeFlag = link.flag
                      }
                      true
                  }
                  is io.nisfeb.talon.urbit.TalonLink.InviteMe -> {
                      inviteShipFromCode = link.ship
                      true
                  }
                  is io.nisfeb.talon.urbit.TalonLink.StickerPack -> {
                      stickerSheet = io.nisfeb.talon.ui.StickerSheetTarget.FromManifestUrl(link.manifestUrl)
                      true
                  }
                  null -> {
                      // A talon:// shape we don't know. Returning
                      // false hands it to the OS handler, which on
                      // desktop surfaces an OS-level error for what
                      // is really just an unrecognized link.
                      io.nisfeb.talon.util.Log.w("App", "unrecognized talon link: $uri", null)
                      true
                  }
              }
          }
          // External talon:// links from desktop CLI args, single-instance
          // IPC handoff, or macOS OpenURIHandler. Held until signed in so a
          // cold-start click before login still lands once the ship opens.
          val pendingTalonLinks by io.nisfeb.talon.urbit.OpenTalonLinkRequests.pending.collectAsState()
          LaunchedEffect(pendingTalonLinks, loggedInShip) {
              if (loggedInShip == null || pendingTalonLinks.isEmpty()) return@LaunchedEffect
              for (uri in io.nisfeb.talon.urbit.OpenTalonLinkRequests.takeAll()) {
                  handleTalonLink(uri)
              }
          }
          // Wrap the platform URI handler so urb:// links opened via
          // Compose's built-in LinkAnnotation handling (statuses, bios)
          // also route here, not just the chat screens' onLinkTap.
          val urbAwareUriHandler = remember(platformUriHandler, urbLinkHandler) {
              io.nisfeb.talon.ui.UrbAwareUriHandler(
                  delegate = platformUriHandler,
                  // A talon:// address lands on its message or mail thread.
                  onTalon = handleTalonLink,
                  onUrb = urbLinkHandler,
              )
          }
          // Resolves a urb:// address to title+snippet for the inline
          // unfurl card, against the active ship over the authenticated
          // http client (which already carries the session cookie).
          // Keyed on the database, so the cards kept are this ship's.
          val urbFetcher: (String) -> kotlinx.coroutines.flow.Flow<io.nisfeb.talon.urbit.UrbUnfurlCache.Unfurl> =
              remember(http, db) {
                  { urbUrl ->
                      val active = sessionStore.active()
                      val s = active?.shipUrl
                      val c = active?.let { "${it.cookieName}=${it.cookieValue}" }
                      if (s == null || c == null) kotlinx.coroutines.flow.emptyFlow()
                      else io.nisfeb.talon.urbit.UrbUnfurlCache.cards(http, s, c, urbUrl, db.urbUnfurls())
                  }
              }
          val citeScope = rememberCoroutineScope()
          val citeResolver = remember(db, repo) {
              io.nisfeb.talon.ui.TalonCiteResolver(db, repo)
          }
          // A cite of a post in a channel this ship is not in, open on its own.
          var outsideCite by remember { mutableStateOf<io.nisfeb.talon.urbit.StoryPart.Citation?>(null) }
          val openCitation: (io.nisfeb.talon.urbit.StoryPart.Citation) -> Unit =
              remember(db, citeResolver) {
                  { cite ->
                      citeScope.launch {
                          val jump = io.nisfeb.talon.ui.resolveCiteJump(cite, citeResolver) {
                              runCatching { db.groups().channelGroupFor(it)?.groupFlag }.getOrNull()
                          }
                          when (jump) {
                              is io.nisfeb.talon.ui.CiteJump.Group -> {
                                  // Open the group's own page: its channels
                                  // for a member, a Join CTA for a non-member
                                  // — the same landing a group link opens.
                                  // The old reveal only scrolled the home
                                  // list, which does nothing for a group you
                                  // have not joined (the usual case for a
                                  // shared reference), so the tap went nowhere.
                                  leaveAllFor {
                                      uiSettings.setActiveRailTab(RailTab.Chats)
                                      openGroupHomeFlag = jump.flag
                                  }
                              }
                              // A reference in a section (a loop's output,
                              // the assistant's answer) lands in front of it.
                              is io.nisfeb.talon.ui.CiteJump.Message -> {
                                  jumpToChat(jump.whom)
                                  jump.groupFlag?.let { revealGroupRequest = it }
                                  openChatFocusMessageId = jump.messageId
                              }
                              is io.nisfeb.talon.ui.CiteJump.Reply -> {
                                  jumpToChat(jump.whom)
                                  jump.groupFlag?.let { revealGroupRequest = it }
                                  openThreadParent = jump.parentId
                                  openThreadReplyAnchor = jump.replyId
                              }
                              is io.nisfeb.talon.ui.CiteJump.Outside -> outsideCite = jump.cite
                              null -> Unit
                          }
                      }
                      Unit
                  }
              }
          // Root contact map so a quoted post's author resolves to the
          // same nickname / mnemonym the rest of the app shows, rather
          // than the bare @p the renderer would emit on its own.
          val citeContacts = callContacts
          val citeDisplayName: (String) -> String = remember(citeContacts) {
              { ship -> citeContacts.displayName(ship) }
          }
          val citePlaceName: (String) -> String? = remember(citeContacts) {
              { whom -> citeContacts.conversationLabel(whom) }
          }
          // Live location rides orrery: none where the ship has none, or Orrery is off.
          val liveLocation = orreryRepo.live.takeIf { orreryRepo.availability.collectAsState().value == io.nisfeb.talon.orrery.OrreryAvailability.PRESENT }
          val hostVoice = io.nisfeb.talon.ui.rememberHostVoice(
              assistantSession = assistantSession,
              uiSettings = uiSettings,
              onNeedDesk = { leaveAllFor { showAssistant = true } },
          )
          val voiceController = hostVoice.controller
          val voiceRunning = hostVoice.running
          val cometDomes = remember(session, db) {
              io.nisfeb.talon.ui.Mnemonym.resetGroundwire()
              session.baseUrl?.takeIf { it.isNotBlank() }?.let {
                  io.nisfeb.talon.ui.CometDomes(session.http, it, db, selfShip = session.shipName)
              }
          }
          DisposableEffect(cometDomes) {
              onDispose { cometDomes?.close() }
          }
          val existingFriendInviteService = io.nisfeb.talon.ui.LocalFriendInviteService.current
          val ownedFriendInviteClient = remember(existingFriendInviteService, http, session.shipName) {
              if (existingFriendInviteService !== io.nisfeb.talon.ui.NoopFriendInviteService) {
                  null
              } else {
                  io.nisfeb.talon.ui.InfinitumSmsInviteClient(
                      http = http,
                      sessionStore = io.nisfeb.talon.ui.SecureInfinitumPortalSessionStore(ship = session.shipName),
                  )
              }
          }
          DisposableEffect(ownedFriendInviteClient) {
              onDispose { ownedFriendInviteClient?.close() }
          }
          val friendInviteService = ownedFriendInviteClient ?: existingFriendInviteService
          androidx.compose.runtime.CompositionLocalProvider(
              io.nisfeb.talon.ui.LocalFriendInviteService provides friendInviteService,
              io.nisfeb.talon.ui.LocalDictation provides hostVoice.dictation,
              io.nisfeb.talon.ui.LocalDesktopMicPicker provides desktopMicPicker,
              io.nisfeb.talon.ui.LocalSpeech provides hostVoice.speech,
              io.nisfeb.talon.ui.LocalVoiceSpeed provides hostVoice.voiceSpeed,
              io.nisfeb.talon.ui.LocalVoiceController provides voiceController,
              io.nisfeb.talon.orrery.LocalLiveLocation provides liveLocation,
              io.nisfeb.talon.ui.LocalImageDownloader provides imageDownloader,
              io.nisfeb.talon.ui.LocalInlineMediaPlayer provides io.nisfeb.talon.ui.platformInlineMediaPlayer(),
              io.nisfeb.talon.notify.LocalNotificationClearer provides remember(notifier) { { key: String -> notifier.clear(key) } },
              io.nisfeb.talon.calendar.LocalCalendarRepo provides calendarRepo,
              io.nisfeb.talon.mail.LocalMailTo provides mailTarget,
              io.nisfeb.talon.ui.LocalCallTo provides callTarget,
              io.nisfeb.talon.ui.LocalFetchProfile provides remember(repo) { { ship: String -> repo.meetIfUnknown(ship); Unit } },
              io.nisfeb.talon.ui.LocalShipBlocking provides remember(repo) { io.nisfeb.talon.ui.shipBlocking(repo) },
              io.nisfeb.talon.ui.LocalUiSettings provides uiSettings,
              io.nisfeb.talon.ui.LocalOpenProfile provides { ship: String -> profileSheetShip = ship },
              io.nisfeb.talon.ui.LocalCometDomes provides cometDomes,
              io.nisfeb.talon.mail.LocalGrubberyInstall provides grubberyInstall,
              *io.nisfeb.talon.ui.chatDensityLocals(uiSettings),
              io.nisfeb.talon.ui.LocalFontRepo provides fontRepo,
              io.nisfeb.talon.ui.LocalUrbLinkHandler provides urbLinkHandler,
              io.nisfeb.talon.ui.LocalUrbFetcher provides urbFetcher,
              io.nisfeb.talon.ui.LocalShipUrl provides sessionStore.active()?.shipUrl,
              io.nisfeb.talon.ui.LocalShipCookie provides
                  sessionStore.active()?.let { "${it.cookieName}=${it.cookieValue}" },
              androidx.compose.ui.platform.LocalUriHandler provides urbAwareUriHandler,
              io.nisfeb.talon.ui.LocalCiteResolver provides citeResolver,
              io.nisfeb.talon.ui.LocalCitationOpen provides openCitation,
              io.nisfeb.talon.ui.LocalDisplayName provides citeDisplayName,
              io.nisfeb.talon.ui.LocalPlaceName provides citePlaceName,
              io.nisfeb.talon.urbit.LocalStickerRepo provides stickerRepo,
              io.nisfeb.talon.ui.LocalStickerTap provides remember {
                  { part -> stickerSheet = io.nisfeb.talon.ui.StickerSheetTarget.FromSticker(part) }
              },
              io.nisfeb.talon.ui.LocalStickerSheetOpener provides remember {
                  { target -> stickerSheet = target }
              },
          ) {
            io.nisfeb.talon.ui.ShareBackOffer()
            io.nisfeb.talon.ui.StickerModalHost(
                target = stickerSheet,
                stickerRepo = stickerRepo,
                chatRepo = repo,
                db = db,
                onNavigate = { stickerSheet = it },
            )
            outsideCite?.let { cite ->
                io.nisfeb.talon.ui.ReferencedPostDialog(
                    cite = cite,
                    resolver = citeResolver,
                    // The group's own page, with its Join for a non-member, as a group reference opens.
                    onOpenGroup = { flag ->
                        outsideCite = null
                        leaveAllFor {
                            uiSettings.setActiveRailTab(RailTab.Chats)
                            openGroupHomeFlag = flag
                        }
                    },
                    onDismiss = { outsideCite = null },
                )
            }
            // A live call or party line whose chat slot is gone (the
            // list, settings, a compact thread…) still needs a surface:
            // the mic can be live and unmuted. This used to float as a
            // Popup, which drew over whatever screen was underneath —
            // header and back button included — and stranded you
            // there. It is a slot above the screens now, so they
            // shrink beneath it. It takes the status-bar inset itself
            // and consumes it: every screen pads for safeDrawing on its
            // own, and would otherwise pad a second time.
            val callUiFlow = remember(callController) {
                callController?.state
                    ?: kotlinx.coroutines.flow.MutableStateFlow(io.nisfeb.talon.call.CallUiState.None)
            }
            val callUi by callUiFlow.collectAsState()
            // Only what this level decides on, (live, idle): the line's
            // state moves whenever anyone starts or stops speaking, and
            // each move recomposed the whole window.
            val partyPhase by remember(partyLine) {
                io.nisfeb.talon.util.mapState(partyLine?.state ?: kotlinx.coroutines.flow.MutableStateFlow(io.nisfeb.talon.call.PartyState.Idle)) {
                    (it is io.nisfeb.talon.call.PartyState.Live) to (it is io.nisfeb.talon.call.PartyState.Idle)
                }
            }.collectAsState()
            val (partyLive, partyIdle) = partyPhase
            // Desktop meeting view: the call view over the whole window.
            var meetingOpen by remember { mutableStateOf(false) }
            LaunchedEffect(partyLive) {
                if (!partyLive) meetingOpen = false
            }
            // The same for a 1:1 call.
            var callMeetingOpen by remember { mutableStateOf(false) }
            val callLive = callUi is io.nisfeb.talon.call.CallUiState.Active
            LaunchedEffect(callLive) {
                if (!callLive) callMeetingOpen = false
            }
            // The meeting's chat pane: the open chat, beside the call
            // instead of behind it. While it shows, the chat pane under
            // the meeting is not drawn, so the chat is on screen once.
            // ponytail: closed at each meeting's start; keep it in UiSettings if it should stay open across meetings.
            var meetingChatOpen by remember { mutableStateOf(false) }
            val inMeeting = (meetingOpen && partyLine != null) || (callMeetingOpen && callController != null)
            LaunchedEffect(inMeeting) { if (!inMeeting) meetingChatOpen = false }
            val meetingChatShown = meetingChatOpen && inMeeting && loggedInShip != null &&
                openChat?.let { io.nisfeb.talon.ui.isChatScreenWhom(it) } == true
            // What its picker offers: the line's group's chats, or the peer.
            val meetingChannels = remember(meetingOpen, callMeetingOpen, callContacts) {
                when {
                    callMeetingOpen -> listOfNotNull((callController?.state?.value as? io.nisfeb.talon.call.CallUiState.Active)?.peer)
                    meetingOpen -> callController?.lineKey
                        ?.let { io.nisfeb.talon.ui.lineGroupFlag(it, callController.rooms.value, callContacts.allGroups()) }
                        ?.let { flag -> callContacts.channelsOfGroup(flag).filter { it.startsWith("chat/") } }
                        .orEmpty()
                    else -> emptyList()
                }
            }
            val openInMeetingChat: (String) -> Unit = { other ->
                if (io.nisfeb.talon.ui.isChatScreenWhom(other)) {
                    openConversationAction()
                    openChatFocusMessageId = null
                    openChat = other
                } else {
                    // A notebook or gallery has no place beside a call.
                    meetingOpen = false
                    callMeetingOpen = false
                    jumpToChat(other)
                }
            }
            val meetingChatScope = rememberCoroutineScope()
            // A phone's full-screen call has no room for a chat beside it.
            val toggleMeetingChat: (() -> Unit)? = if (meetingChannels.isEmpty() || io.nisfeb.talon.ui.isImmersiveCallSupported) null else ({
                if (meetingChatShown) {
                    meetingChatOpen = false
                } else {
                    meetingChatScope.launch {
                        val latest = runCatching { db.latestPerConversation().first().map { it.whom } }.getOrDefault(emptyList())
                        io.nisfeb.talon.ui.meetingChatTarget(openChat, meetingChannels, latest)?.let {
                            if (it != openChat) openInMeetingChat(it)
                            meetingChatOpen = true
                        }
                    }
                }
            })
            val callFloats = !inlineCallUiShown.value && !callMeetingOpen &&
                (callUi is io.nisfeb.talon.call.CallUiState.Active ||
                    callUi is io.nisfeb.talon.call.CallUiState.Ended)
            val partyFloats = !inlineCallUiShown.value &&
                !partyIdle && !meetingOpen
            val voiceFloats = voiceRunning && !showAssistant
            val floats = callFloats || partyFloats || voiceFloats
            // Keys are handled here, above the call strip, the party-line
            // bar and the meeting view as well as the screens, so nothing
            // in the window can hold focus outside it. When nothing does
            // (the focused field went with a section closed by mouse),
            // this takes it back, or shortcuts and Escape went dead until
            // a click. Dialogs have their own focus, so none is taken.
            val rootFocusRequester = remember { FocusRequester() }
            var rootFocusLost by remember { mutableStateOf(0) }
            LaunchedEffect(rootFocusLost) { runCatching { rootFocusRequester.requestFocus() } }
            // The owner's shortcuts over the defaults; an area a binding asks
            // for is opened by the rail's own handler, further in (railRequest).
            val storedKeybinds by uiSettings.keybinds.collectAsState()
            val keybinds = remember(storedKeybinds) { io.nisfeb.talon.ui.effectiveKeybinds(storedKeybinds, isMacHost) }
            var railRequest by remember { mutableStateOf<RailItem?>(null) }
            /** A shortcut from the keys. Back is the Column's own. */
            fun runShortcut(action: io.nisfeb.talon.ui.ShortcutAction) {
                when (action) {
                    io.nisfeb.talon.ui.ShortcutAction.Back -> Unit
                    // Its handler is in the list view, which is not drawn
                    // while a section is: put the section down first, or the
                    // shortcut waited there and fired once the section left.
                    is io.nisfeb.talon.ui.ShortcutAction.Open -> sections.leave {
                        sections.closeAll()
                        railRequest = action.item
                    }
                    io.nisfeb.talon.ui.ShortcutAction.NewDm -> showNewDmRequest = true
                    io.nisfeb.talon.ui.ShortcutAction.FocusSearch -> focusSearchRequest = true
                    io.nisfeb.talon.ui.ShortcutAction.IncreaseFontSize ->
                        uiSettings.setFontScale(
                            userFontScale + io.nisfeb.talon.ui.FONT_SCALE_STEP,
                        )
                    io.nisfeb.talon.ui.ShortcutAction.DecreaseFontSize ->
                        uiSettings.setFontScale(
                            userFontScale - io.nisfeb.talon.ui.FONT_SCALE_STEP,
                        )
                    io.nisfeb.talon.ui.ShortcutAction.ResetFontSize ->
                        uiSettings.setFontScale(1.0f)
                    is io.nisfeb.talon.ui.ShortcutAction.SwitchShip -> {
                        sessionStore.all().getOrNull(action.index)?.ship?.let { targetShip ->
                            leaveShip()
                            sessionStore.setActive(targetShip)
                            loggedInShip = targetShip
                        }
                    }
                }
            }
            androidx.compose.foundation.layout.Column(
                Modifier
                    .fillMaxSize()
                    .focusRequester(rootFocusRequester)
                    .onFocusChanged { if (!it.hasFocus) rootFocusLost++ }
                    .focusable()
                    // Escape is taken on the way back up, after whatever has
                    // focus: a composer drops its attachment, a viewer or a
                    // dialog closes, and only an Escape nobody took leaves the
                    // screen. Sections are drawn over the chat, so they close
                    // first, the last opened first, by the registry that
                    // knows every one of them.
                    .onKeyEvent { event ->
                        if (io.nisfeb.talon.ui.KeybindCapture.active) return@onKeyEvent false
                        if (io.nisfeb.talon.ui.keyEventToShortcut(event, isMacHost = isMacHost, binds = keybinds) !=
                            io.nisfeb.talon.ui.ShortcutAction.Back
                        ) return@onKeyEvent false
                        when {
                            sections.anyOpen -> sections.leave { sections.closeLast() }
                            // In the order they are drawn: an image is over
                            // the chat. It closes itself when it has focus,
                            // but the shell can take focus back from it.
                            viewerImageList != null -> viewerImageList = null
                            viewerImageUrl != null -> viewerImageUrl = null
                            openThreadParent != null -> {
                                openThreadParent = null
                                openThreadReplyAnchor = null
                            }
                            meetingChatShown -> meetingChatOpen = false
                            openChat != null -> openChat = null
                            else -> return@onKeyEvent false
                        }
                        true
                    }
                    .onPreviewKeyEvent { event ->
                        // Settings is taking down a new shortcut: the keys are its.
                        if (io.nisfeb.talon.ui.KeybindCapture.active) return@onPreviewKeyEvent false
                        val action = io.nisfeb.talon.ui.keyEventToShortcut(event, isMacHost = isMacHost, binds = keybinds)
                            ?: return@onPreviewKeyEvent false
                        if (action == io.nisfeb.talon.ui.ShortcutAction.Back) return@onPreviewKeyEvent false
                        runShortcut(action)
                        true
                    },
            ) {
                landingProgress?.let { progress ->
                    val terminalText by localShip.terminal.collectAsState()
                    val lastLine = remember(terminalText) {
                        terminalText.lineSequence().map { it.trim() }.lastOrNull { it.isNotEmpty() }
                    }
                    io.nisfeb.talon.ui.LandingBanner(
                        progress = progress,
                        terminalLine = lastLine,
                        onOpenTerminal = {
                            settingsStartOnLocalShip = true
                            showSettings = true
                        },
                        onDismiss = { landingProgress = null; landingHidden = true },
                    )
                }
                androidx.compose.foundation.layout.Column(
                    Modifier.fillMaxWidth().then(
                        if (floats) Modifier.windowInsetsPadding(WindowInsets.statusBars) else Modifier,
                    ),
                ) {
                    // Always composed: the ring for an incoming or
                    // outgoing call is its own full-screen popup.
                    callController?.let {
                        io.nisfeb.talon.ui.CallOverlay(
                            it,
                            nameFor = { ship -> callContacts.displayName(ship) },
                            audioDevices = audioDevices,
                            // With the chat slot on screen the strip
                            // renders under its header, beside the
                            // party-line bar. Showing it here as well
                            // would put the same call in two places.
                            // Nor under its own meeting view.
                            stripShownInline = inlineCallUiShown.value || callMeetingOpen,
                            onMessage = jumpToChat,
                            http = http,
                            aiConfig = aiSettings.state.value,
                            videoDevices = videoDevices,
                            onOpenMeeting = { callMeetingOpen = true },
                        )
                    }
                    val notifyShip = loggedInShip
                    val notifyShipUrl = notifyShip?.let { s -> sessionStore.all().firstOrNull { it.ship == s }?.shipUrl }
                    if (notifyAsk && notifyShip != null && notifyShipUrl != null) {
                        io.nisfeb.talon.ui.NotificationSetupDialog(
                            code = io.nisfeb.talon.notify.heldCodeFor(notifyCode, notifyShip),
                            enroll = { c ->
                                io.nisfeb.talon.notify.enrollDevice(relayClient, relaySettings, pushTokenProvider, notifyShip, notifyShipUrl, c)
                            },
                            onDone = { notifyAsk = false; notifyCode = null },
                            onNotNow = { relaySettings.setDeclinedFor(notifyShip, true); notifyAsk = false; notifyCode = null },
                        )
                    }
                    if (partyFloats) {
                        partyLine?.let { line ->
                            io.nisfeb.talon.ui.PartyLineBar(
                                line,
                                nameFor = { ship -> callContacts.displayName(ship) },
                                audioDevices = audioDevices,
                                videoDevices = videoDevices,
                                onOpenMeeting = { meetingOpen = true },
                                // Failed is sticky; with no chat slot to
                                // return to, this is its only way off
                                // the screen.
                                onDismiss = { line.dismissFailure() },
                                selfShip = shipKey,
                                onMessage = jumpToChat,
                                // No onModerate here: this fallback
                                // doesn't know which room the line
                                // belongs to (that lives with the chat
                                // slot). SFU-side moderation still
                                // works; it just isn't persisted on the
                                // host ship from here.
                            )
                        }
                    }
                    if (voiceFloats && voiceController != null) {
                        io.nisfeb.talon.ui.ActiveVoiceBar(
                            controller = voiceController,
                            onOpenAssistant = { leaveAllFor { showAssistant = true } },
                        )
                    }
                }
                androidx.compose.foundation.layout.Box(
                    Modifier.weight(1f).fillMaxWidth().then(
                        if (floats) Modifier.consumeWindowInsets(WindowInsets.statusBars) else Modifier,
                    ),
                ) {
            val meetingChat: @Composable () -> Unit = {
                val whom = openChat
                val me = loggedInShip
                if (whom != null && me != null) io.nisfeb.talon.ui.MeetingChatPane(
                    channels = meetingChannels,
                    labelFor = { callContacts.channelShortName(it) },
                    onPick = openInMeetingChat,
                ) {
                    val thread = openThreadParent
                    if (thread != null) {
                        ThreadScreen(
                            db = db,
                            repo = repo,
                            http = http,
                            drafts = drafts,
                            ourPatp = me,
                            whom = whom,
                            parentId = thread,
                            initialScrollReplyId = openThreadReplyAnchor,
                            onScrollConsumed = { openThreadReplyAnchor = null },
                            onBack = { closeRightPaneAction() },
                            onOpenConversation = openInMeetingChat,
                            onOpenImage = { url -> viewerImageUrl = url },
                            powerFeaturesEnabled = uiSettings.powerFeaturesEnabled.collectAsState().value,
                            hideComposerButtons = uiSettings.hideComposerButtons.collectAsState().value,
                        )
                    } else {
                        DmChatScreen(
                            db = db,
                            repo = repo,
                            drafts = drafts,
                            http = http,
                            aiSettings = aiSettings,
                            uiSettings = uiSettings,
                            calendar = calendarRepo,
                            reins = reinsRepo,
                            ourPatp = me,
                            whom = whom,
                            initialScrollMessageId = openChatFocusMessageId,
                            onScrollConsumed = { openChatFocusMessageId = null },
                            onBack = { meetingChatOpen = false },
                            onOpenThread = { parentId -> openThreadAction(parentId, null) },
                            onOpenThreadAt = { parentId, replyAnchor -> openThreadAction(parentId, replyAnchor) },
                            onOpenConversation = openInMeetingChat,
                            onOpenImage = { url -> viewerImageUrl = url },
                            onOpenSelfProfile = {
                                meetingOpen = false
                                callMeetingOpen = false
                                showSelfProfile = true
                            },
                            onTopUp = openTopUp,
                            compact = true,
                        )
                    }
                }
            }
            // Drawn above the app content and catching pointer input, so
            // nothing underneath reacts while the meeting is up.
            val meetingModifier = Modifier
                .fillMaxSize()
                .zIndex(1f)
                .pointerInput(Unit) { detectTapGestures { } }
            // On a phone this is the full-screen call (iOS draws it here,
            // not in a Dialog, which cannot hold its video), and back
            // minimizes it as the Dialog's did. Composed as it opens, so
            // it outranks the handlers of the chat behind it.
            if (io.nisfeb.talon.ui.isImmersiveCallSupported && inMeeting) {
                PlatformBackHandler { meetingOpen = false; callMeetingOpen = false }
            }
            if (meetingOpen && partyLine != null) {
                androidx.compose.foundation.layout.Row(meetingModifier) {
                    io.nisfeb.talon.ui.PartyLineMeeting(
                        party = partyLine,
                        nameFor = { ship -> callContacts.displayName(ship) },
                        selfShip = shipKey,
                        audioDevices = audioDevices,
                        videoDevices = videoDevices,
                        onClose = { meetingOpen = false },
                        onMessage = { who -> if (meetingChatShown) openInMeetingChat(who) else { meetingOpen = false; jumpToChat(who) } },
                        onToggleChat = toggleMeetingChat,
                        chatOpen = meetingChatShown,
                        modifier = Modifier.weight(1f),
                    )
                    if (meetingChatShown) meetingChat()
                }
            }
            if (callMeetingOpen && callController != null) {
                androidx.compose.foundation.layout.Row(meetingModifier) {
                    io.nisfeb.talon.ui.CallMeeting(
                        controller = callController,
                        nameFor = { ship -> callContacts.displayName(ship) },
                        audioDevices = audioDevices,
                        videoDevices = videoDevices,
                        onClose = { callMeetingOpen = false },
                        onMessage = { who -> if (meetingChatShown) openInMeetingChat(who) else { callMeetingOpen = false; jumpToChat(who) } },
                        onToggleChat = toggleMeetingChat,
                        chatOpen = meetingChatShown,
                        modifier = Modifier.weight(1f),
                    )
                    if (meetingChatShown) meetingChat()
                }
            }
            // An image from the meeting's chat opens over the meeting;
            // the app's own viewer is under it.
            if (meetingChatShown) viewerImageUrl?.let { url ->
                ImageViewerScreen(
                    urls = listOf(url),
                    onClose = { viewerImageUrl = null },
                    modifier = Modifier.fillMaxSize().zIndex(2f),
                )
            }
            Surface(
                modifier = Modifier.fillMaxSize(),
            ) {
                // Effective ship: the session's actual restored state.
                // Using session.shipName instead of loggedInShip avoids
                // the one-frame flash of a stale DmListScreen during
                // tryRestore-failure recovery — without this gate, the
                // composition where loggedInShip != null but
                // session.shipName == null would render DmListScreen
                // briefly before the recovery LaunchedEffect fires.
                val ship = if (session.shipName != null) loggedInShip else null
                // Ship-switcher drawer hoisted to App.kt level so it
                // wraps the entire navigation tree below (LoginScreen +
                // post-login screens + DesktopShell). Was previously
                // inside DmListScreen, which on the wide split-pane
                // layout scoped the drawer to the list pane only — its
                // closed-state -drawer_width translation then overflowed
                // the list pane's left edge and rendered over the rail
                // at column 0-64, hiding the rail icons and leaking
                // drawer content (brand mark + ship avatars).
                val drawerScope = rememberCoroutineScope()
                val drawerState = androidx.compose.material3.rememberDrawerState(
                    initialValue = androidx.compose.material3.DrawerValue.Closed,
                )
                val allShipsList = remember(loggedInShip) {
                    sessionStore.all().map { it.ship }
                }
                val shipNicknamesMap = run {
                    val nicknames = remember(loggedInShip) {
                        mutableStateOf<Map<String, String>>(emptyMap())
                    }
                    LaunchedEffect(allShipsList) {
                        val map = allShipsList.mapNotNull { s ->
                            val nick = runCatching { db.contacts().get(s)?.nickname }.getOrNull()
                            if (nick.isNullOrBlank()) null else s to nick
                        }.toMap()
                        nicknames.value = map
                    }
                    nicknames.value
                }
                val switchShip: (String) -> Unit = { newShip ->
                    // Picking the ship already open is no switch: it
                    // closed the chat on screen for nothing.
                    if (newShip != loggedInShip) {
                        leaveShip()
                        sessionStore.setActive(newShip)
                        loggedInShip = newShip
                    }
                }
                /**
                 * Drop a ship's saved session, and optionally what it
                 * cached. Any saved ship, not only the active one: the
                 * switcher lists them all, and clearing out an account
                 * somebody no longer uses should not require switching
                 * into it first.
                 *
                 * TalonApplication.kt (androidMain) has its own
                 * forgetShip for the system-settings path — keep the
                 * two in step when the erase timing changes.
                 */
                val forgetShip: (String, Boolean) -> Unit = { gone, alsoData ->
                    val wasActive = gone == loggedInShip
                    // Nothing pushes here for it any more: the relay, and the
                    // ship's own %trunk, with the saved cookie, since the
                    // session goes next. Best effort, on the app's scope.
                    val goneSaved = sessionStore.all().firstOrNull { it.ship == gone }
                    val goneRelayId = relaySettings.deviceIdFor(gone)
                    pushCleanupScope.launch {
                        // Kept when the relay did not take it: cleared,
                        // nothing could ever stop its pushes.
                        if (goneRelayId.isNotBlank() &&
                            relayClient.unregister(goneRelayId, io.nisfeb.talon.notify.RelayClient.REASON_FORGOTTEN)
                        ) {
                            relaySettings.clearDeviceIdFor(gone)
                        }
                        io.nisfeb.talon.notify.forgetShipPush(gone, relaySettings) { body ->
                            goneSaved?.let { io.nisfeb.talon.notify.pokeTrunkSignedOut(it, body, http) }
                        }
                    }
                    if (wasActive) {
                        leaveShip()
                    }
                    // Its cached list rows go too, or an erased ship came
                    // back in the same session with every row it had.
                    io.nisfeb.talon.ui.screens.forgetHomeListSnapshot(gone)
                    // Erasing data for a ship whose session never went
                    // away would leave a signed-in ship with nothing
                    // under it.
                    val removed = runCatching { sessionStore.remove(gone) }
                    runCatching { io.nisfeb.talon.ui.SecureInfinitumPortalSessionStore.clearForShip(gone) }
                    if (removed.isFailure) {
                        io.nisfeb.talon.util.Log.w("App", "forgetShip: session remove failed for $gone", removed.exceptionOrNull())
                    }
                    if (alsoData && removed.isSuccess) {
                        if (wasActive) {
                            // The key block closes this database once
                            // its work has stopped, after it re-keys.
                            // Erasing before that deletes a file SQLite
                            // still has open: Windows refuses, and
                            // elsewhere the next checkpoint writes it
                            // straight back. So the erase waits on it.
                            // The marker is the record in case the
                            // process dies inside the window — the next
                            // launch replays it (see the takePending
                            // call near the top of App).
                            shipDataEraser.markPending(gone)
                            afterShipClose.update { waiting ->
                                waiting + (gone to {
                                    shipDataEraser.erase(gone)
                                        .onSuccess { drafts.forget(gone) }
                                        .onFailure { io.nisfeb.talon.util.Log.w("App", "forgetShip: erase failed for $gone", it) }
                                    Unit
                                })
                            }
                        } else {
                            shipDataEraser.erase(gone)
                                .onSuccess { drafts.forget(gone) }
                                .onFailure { io.nisfeb.talon.util.Log.w("App", "forgetShip: erase failed for $gone", it) }
                        }
                    }
                    if (wasActive) {
                        loggedInShip = sessionStore.activeShip()
                            ?: sessionStore.all().firstOrNull()?.ship
                    }
                }
                val addShip: () -> Unit = {
                    addingFrom = loggedInShip
                    leaveShip()
                    loggedInShip = null
                }
                // Modal / full-screen branches short-circuit first so they
                // render at full width without entering ChatPaneScaffold.
                // Only DmList + chat-detail screens (chat, thread, notebook,
                // gallery) participate in the list/detail split.
                // Back over the open switcher shuts it, not the screen under it.
                if (drawerState.isOpen) io.nisfeb.talon.ui.PlatformBackHandler { drawerScope.launch { drawerState.close() } }
                androidx.compose.material3.ModalNavigationDrawer(
                    drawerState = drawerState,
                    // Desktop opens the ship switcher only via the Talon
                    // logo click — the edge-swipe is a touch gesture that
                    // a mouse triggers ambiguously, so it's off there.
                    // On iOS the same edge belongs to the back gesture,
                    // which users reach for far more often; the switcher
                    // keeps its logo tap.
                    // Material gates the scrim tap on this flag too, so an
                    // open drawer keeps it on: the ambiguity is only in the
                    // swipe that opens, never in the tap that closes.
                    gesturesEnabled = drawerState.isOpen ||
                        (io.nisfeb.talon.ui.isTouchSwipeNavSupported &&
                            !io.nisfeb.talon.ui.isEdgeSwipeBackSupported),
                    drawerContent = {
                        // Empty drawer content when no ships are logged in
                        // (LoginScreen path). The drawer trigger isn't
                        // visible there anyway — this is just defensive.
                        if (allShipsList.isNotEmpty()) {
                            io.nisfeb.talon.ui.screens.ShipSwitcherDrawer(
                                ships = allShipsList,
                                activeShip = ship,
                                nicknames = shipNicknamesMap,
                                onPick = { picked ->
                                    drawerScope.launch { drawerState.close() }
                                    switchShip(picked)
                                },
                                onAdd = {
                                    drawerScope.launch { drawerState.close() }
                                    addShip()
                                },
                                onSignOut = { gone ->
                                    drawerScope.launch { drawerState.close() }
                                    forgetShip(gone, false)
                                },
                                onForget = { gone ->
                                    drawerScope.launch { drawerState.close() }
                                    forgetShip(gone, true)
                                },
                            )
                        }
                    },
                ) {
                BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                    val expanded = maxWidth >= ExpandedThreshold
                    // Mirror DesktopShell's threshold so the kebab menu makes the right
                    // navigation move at this breakpoint. Mobile / compact (<840dp):
                    // flip the existing show* flag (full-screen replace, with back
                    // arrow). Wide (>=840dp): switch the rail tab instead — the rail is
                    // visible so no full-screen replace is needed.
                    val onOpenStatusFeed: () -> Unit = {
                        if (expanded) uiSettings.setActiveRailTab(RailTab.Statuses)
                        else showStatusFeed = true
                    }
                    // Land in the group's most recent channel and join its
                    // line — the same path as the channel header's button.
                    // Already on or joining that line: still jump to its chat,
                    // without sending a redundant join poke.
                    val openLineFromList: (String) -> Unit = { whom ->
                        jumpToChat(whom)
                        callController?.let { cc ->
                            loopScope.launch {
                                val target = io.nisfeb.talon.call.PartyLineHost.roomFor(db, whom)
                                val state = partyLine?.state?.value ?: io.nisfeb.talon.call.PartyState.Idle
                                if (!io.nisfeb.talon.ui.isOnOrJoiningLine(state, target, cc.lineKey, cc.pendingJoin.value)) {
                                    io.nisfeb.talon.call.PartyLineHost.joinLine(cc, db, whom)
                                }
                            }
                        }
                    }
                    val onOpenBookmarks: () -> Unit = {
                        if (expanded) uiSettings.setActiveRailTab(RailTab.Bookmarks)
                        else showBookmarks = true
                    }
                    val onOpenActivity: () -> Unit = {
                        if (expanded) uiSettings.setActiveRailTab(RailTab.Activity)
                        else showActivity = true
                    }
                    val onOpenCalendar: () -> Unit = {
                        if (expanded) uiSettings.setActiveRailTab(RailTab.Calendar)
                        else showCalendar = true
                    }
                    // The calendar's own page: in-app where there is a
                    // webview, the browser on desktop, which has none.
                    val calendarPageOpener = androidx.compose.ui.platform.LocalUriHandler.current
                    val onOpenCalendarPage: () -> Unit = {
                        val s = sessionStore.active()?.shipUrl
                        if (s != null) {
                            if (io.nisfeb.talon.ui.isUrbWebViewSupported) calendarPageOpen = true
                            else runCatching { calendarPageOpener.openUri(s.trimEnd('/') + io.nisfeb.talon.calendar.CalendarApi.APP_PATH) }
                        }
                    }
                    if (calendarPageOpen) {
                        sessionStore.active()?.let { active ->
                            io.nisfeb.talon.ui.ShipPageSheet(
                                title = "Calendar settings",
                                pageUrl = active.shipUrl.trimEnd('/') + io.nisfeb.talon.calendar.CalendarApi.APP_PATH,
                                shipUrl = active.shipUrl,
                                cookie = "${active.cookieName}=${active.cookieValue}",
                                onDismiss = { calendarPageOpen = false; loopScope.launch { calendarRepo.refresh() } },
                            )
                        }
                    }
                    // Right-pane content. Computed at render time from the
                    // flat state vars; mutual exclusion is enforced at the
                    // write sites (thread-open clears group-info and vice
                    // versa). null means no fourth column on wide; on
                    // compact the new outer-when branches handle the
                    // full-screen render.
                    val rightPaneContent: RightPaneContent? = when {
                        openThreadParent != null && openChat != null -> RightPaneContent.Thread(
                            whom = openChat!!,
                            parentId = openThreadParent!!,
                            replyAnchor = openThreadReplyAnchor,
                        )
                        groupInfoDrilldown != null && groupInfoOpenFor != null ->
                            RightPaneContent.GroupInfoDrilldown(
                                whom = groupInfoOpenFor!!,
                                category = groupInfoDrilldown!!,
                            )
                        groupInfoOpenFor != null ->
                            RightPaneContent.GroupInfo(whom = groupInfoOpenFor!!)
                        else -> null
                    }
                    // Coroutine scope used by the right-pane onOpenMembers
                    // bridge — resolving channel-nest → group-flag is a
                    // suspend DAO call.
                    val rightPaneScope = rememberCoroutineScope()
                    when {
                    shareLoginQrOpen -> io.nisfeb.talon.ui.screens.LoginQrShareScreen(
                        onBack = { shareLoginQrOpen = false },
                    )
                    ship == null && localShipSetupOpen -> io.nisfeb.talon.ui.screens.LocalShipSetupScreen(
                        localShip = localShip,
                        onReady = { ready ->
                            loopScope.launch {
                                session.login(ready.url, ready.code)
                                    .onSuccess { who ->
                                        pendingLanding = who to io.nisfeb.talon.comet.LocalShip.LANDING_GROUP
                                        localShipSetupOpen = false
                                        loggedInShip = who
                                    }
                                    .onFailure {
                                        loginNotice = io.nisfeb.talon.ui.screens.bootedLoginNotice(it)
                                        localShipSetupOpen = false
                                    }
                            }
                        },
                        onCancel = {
                            localShipSetupOpen = false
                            loopScope.launch { runCatching { localShip.stop() } }
                        },
                    )
                    ship == null -> LoginScreen(
                        session = session,
                        onLoggedIn = { addingFrom = null; lapsing = null; lapseHeldOff = lapseHeldOff - it; loggedInShip = it },
                        onLoginCode = { who, code ->
                            if (io.nisfeb.talon.ui.isRelayNotificationSetupNeeded) notifyCode = who to code
                        },
                        onCancel = addingFrom?.let { from ->
                            {
                                if (lapsing == from) lapseHeldOff = lapseHeldOff + from
                                addingFrom = null
                                lapsing = null
                                switchShip(from)
                            }
                        },
                        notice = loginNotice,
                        onRunLocalShip = if (io.nisfeb.talon.ui.isLocalCometSupported) {
                            { localShipSetupOpen = true }
                        } else {
                            null
                        },
                        // iOS scans with the camera; desktop has none to
                        // assume and the keyboard is already the fast path.
                        // The generator works everywhere: the QR matrix is
                        // painted and shown to a phone.
                        qrScanIntegration = if (io.nisfeb.talon.ui.isQrScanSupported) {
                            { onResult -> io.nisfeb.talon.ui.rememberQrLoginScanLauncher(onResult) }
                        } else null,
                        onOpenShareQr = { shareLoginQrOpen = true },
                    )
                    // Sidebar settings drills out of Settings; both flags
                    // are true while the user is in Sidebar. Order this
                    // branch BEFORE `showSettings` so the deeper screen
                    // wins. Back from Sidebar clears `showSidebarSettings`
                    // and falls through to the next branch — `showSettings`
                    // — which renders Settings, giving the user a
                    // breadcrumb pop instead of a full unwind to the
                    // chat list.
                    // Before showSettings, so Back from Apps pops to
                    // Settings rather than out of it (same as Sidebar).
                    showApps -> io.nisfeb.talon.ui.screens.AppsSettingsScreen(
                        mail = mailRepo,
                        calendar = calendarRepo,
                        // Off, Orrery is nowhere in Talon, the Apps page too.
                        orrery = orreryRepo.takeIf { orreryGate == true },
                        assistantOff = orreryGate != true,
                        armillary = armillaryRepo,
                        latticeInstalled = sessionStore.active()?.shipUrl?.let { url ->
                            { io.nisfeb.talon.urbit.LatticeInstall.installedOrUnknown(http, url) ?: error("Your Groundwire node could not be asked.") }
                        },
                        latticeKey = sessionStore.active()?.ship.let { s -> remember(s, db) { s?.let { db.latticeKeys().stream(it) } } },
                        onNewLatticeKey = sessionStore.active()?.let { s ->
                            {
                                io.nisfeb.talon.ai.LatticeKeys(
                                    db.latticeKeys(), s.ship, io.nisfeb.talon.ai.LatticeApi(session.http, http, s.shipUrl), io.nisfeb.talon.ui.platformLabel,
                                ).renew()
                            }
                        },
                        latticeSkillsReadable = sessionStore.active()?.let { s ->
                            {
                                io.nisfeb.talon.ai.LatticeKeys(
                                    db.latticeKeys(), s.ship, io.nisfeb.talon.ai.LatticeApi(session.http, http, s.shipUrl), io.nisfeb.talon.ui.platformLabel,
                                ).skillsReadable()
                            }
                        },
                        groupsInstalled = sessionStore.active()?.shipUrl?.let { url ->
                            { io.nisfeb.talon.urbit.GroupsInstall.installedOrUnknown(session.http, url) ?: error("Your Groundwire node could not be asked.") }
                        },
                        pendingPermits = sessionStore.active()?.shipUrl?.let { url ->
                            { io.nisfeb.talon.ui.fetchPendingPermits(session.http, url) }
                        },
                        onInstallGroups = io.nisfeb.talon.urbit.GroupsInstall.installer(
                            session.http,
                            { sessionStore.active()?.shipUrl },
                        ) { a, mark, body -> runCatching { repo.pokeRaw(a, mark, body) }.isSuccess },
                        // Shell desks, not kiln desks: the session's own
                        // client, since adding one is an owner's call.
                        onAddOrrery = io.nisfeb.talon.urbit.LatticeInstall.shellDesk(
                            session.http,
                            { sessionStore.active()?.shipUrl },
                            name = "orrery",
                            answers = {
                        orreryRepo.probe()
                        orreryRepo.availability.value == io.nisfeb.talon.orrery.OrreryAvailability.PRESENT
                    },
                        ) { a, mark, body -> runCatching { repo.pokeRaw(a, mark, body) }.isSuccess },
                        onAddArmillary = io.nisfeb.talon.urbit.LatticeInstall.shellDesk(
                            session.http,
                            { sessionStore.active()?.shipUrl },
                            name = "armillary",
                            answers = {
                        runCatching { armillaryRepo.refresh(fresh = true) }
                        armillaryRepo.availability.value == io.nisfeb.talon.armillary.ArmillaryAvailability.PRESENT
                    },
                        ) { a, mark, body -> runCatching { repo.pokeRaw(a, mark, body) }.isSuccess },
                        shipUrl = sessionStore.active()?.shipUrl,
                        onBack = { showApps = false },
                    )
                    showSidebarSettings -> {
                        SidebarSettingsScreen(
                            repo = repo,
                            uiSettings = uiSettings,
                            onBack = { showSidebarSettings = false },
                        )
                    }
                    // Ordered before showSettings so Back from Loops pops
                    // to Settings (same breadcrumb rationale as Sidebar).
                    // Desktop has no AlarmManager, so there's no scheduler to
                    // re-arm — the while-open ticker (above) drives runs and
                    // "Run now" goes straight to loopRunner. Noop scheduler
                    // satisfies the screen's reschedule() calls.
                    showLoops -> io.nisfeb.talon.ui.screens.LoopsScreen(
                        db = db,
                        scheduler = loopScheduler,
                        onRunNow = runLoopNow,
                        onAllowHeld = allowHeld,
                        onBack = { showLoops = false },
                        settingsSync = settingsSync,
                    )
                    showSettings -> {
                        val activeShipUrl = remember(ship) {
                            ship?.let { sessionStore.all().firstOrNull { it.ship == ship } }?.shipUrl
                        }
                        SettingsScreen(
                            // Every group's level at once, synced like a group's own.
                            onSetAllGroupsNotify = { level -> repo.setEveryGroupLevel(level) },
                            orrery = orreryRepo,
                            armillary = armillaryRepo,
                            reins = reinsRepo,
                            mailRepo = mailRepo,
                            shipHttp = repo.shipHttp,
                            shipBaseUrl = repo.shipBaseUrl,
                            updateState = updateState,
                            // Anyone who has ever posted a status, plus
                            // whoever is already pinned so a pin can be
                            // taken off again when they go quiet.
                            homePinCandidates = remember(homeStatuses, homeLayout, callContacts) {
                                io.nisfeb.talon.ui.screens.homePinCandidates(
                                    homeStatuses, homeLayout[io.nisfeb.talon.ui.HomeWidgetKind.STATUS].pinned, ship,
                                ) { callContacts.displayName(it) }
                            },
                            aiSettings = aiSettings,
                            themePreference = themePreference,
                            uiSettings = uiSettings,
                            callController = callController,
                            multiShip = multiShip,
                            profileAccentPreview = profileAccent,
                            notificationHealth = notificationHealth,
                            systemNotificationProbe = systemNotificationProbe,
                            relayConfig = io.nisfeb.talon.ui.screens.RelayPanelConfig(
                                client = relayClient,
                                settings = relaySettings,
                                pushTokens = pushTokenProvider,
                                activePatp = ship,
                                activeShipUrl = activeShipUrl,
                                shipPoke = if (io.nisfeb.talon.ui.isRelayNotificationSetupNeeded) {
                                    // On the repo's scope: leaving Settings must not cancel it.
                                    { body -> repo.carry { repo.pokeRaw(io.nisfeb.talon.call.TrunkWire.AGENT, io.nisfeb.talon.notify.TrunkPush.MARK, body) } }
                                } else {
                                    null
                                },
                                shipPushStatus = { repo.trunkDebug() },
                            ),
                            onBack = {
                                showSettings = false
                                settingsStartOnLocalShip = false
                                settingsStartOnAi = false
                                settingsStartOnOrrery = false
                            },
                            // wires it to dailyDigest.generateAndNotifyAsync
                            // when the production MainActivity migrates here.
                            onOpenSidebarSettings = { showSidebarSettings = true },
                            onOpenApps = { showApps = true },
                            onOpenShareLoginQr = { shareLoginQrOpen = true },
                            onOpenLoops = { showLoops = true },
                            localShip = localShip,
                            startOnLocalShip = settingsStartOnLocalShip,
                            startOnAi = settingsStartOnAi,
                            startOnOrrery = settingsStartOnOrrery,
                            onAlwaysPatpChanged = { on ->
                                repo.pushScope.launch {
                                    runCatching { settingsSync?.pushAlwaysPatp(on) }
                                }
                            },
                            onNonCometNamesChanged = { on ->
                                repo.pushScope.launch {
                                    runCatching { settingsSync?.pushNonCometNames(on) }
                                }
                            },
                        )
                    }
                    showSelfProfile -> ProfileEditScreen(
                        db = db,
                        repo = repo,
                        ourPatp = ship,
                        onBack = { showSelfProfile = false },
                        sections = sections,
                        keys = remember(session) {
                            session.baseUrl?.takeIf { it.isNotBlank() }
                                ?.let { io.nisfeb.talon.ui.EyreAzimuthRpc(session.http, it) }
                                ?: io.nisfeb.talon.ui.AzimuthRpc.None
                        },
                        signer = remember(session) {
                            session.baseUrl?.takeIf { it.isNotBlank() }
                                ?.let { io.nisfeb.talon.urbit.LatticeSign(session.http, it) }
                        },
                    )
                    showStatusFeed -> StatusFeedScreen(
                        db = db,
                        repo = repo,
                        ourPatp = ship,
                        onBack = { showStatusFeed = false },
                        onOpenContact = { other -> profileSheetShip = other },
                    )
                    showInvites -> GroupInvitesScreen(
                        repo = repo,
                        onBack = { showInvites = false },
                        ourShip = loggedInShip,
                        ourName = activeShip?.let { s -> ownContactsList.firstOrNull { it.ship == s }?.nickname },
                    )
                    showCalendar -> io.nisfeb.talon.ui.screens.CalendarScreen(
                        openPushTag = noticeCalendarTag,
                        onOpenedPush = { noticeCalendarTag = null },
                        repo = calendarRepo,
                        twentyFourHour = homeTwentyFourHour,
                        onBack = { showCalendar = false },
                        onOpenWebSettings = onOpenCalendarPage,
                        db = db, chat = repo, mail = mailRepo, ourShip = ship,
                    )
                    showLocations -> io.nisfeb.talon.ui.LocationsScreen(onBack = { showLocations = false })
                    showBookmarks -> BookmarksScreen(
                        db = db,
                        repo = repo,
                        onBack = { showBookmarks = false },
                        // Opened on a phone from the menu, over whatever tab
                        // was showing: the chat goes to one that shows it.
                        onOpenConversation = { other, postId ->
                            jumpToChat(other)
                            openChatFocusMessageId = postId
                        },
                    )
                    showActivity -> ActivityFeedScreen(
                        db = db,
                        repo = repo,
                        onBack = { showActivity = false },
                        onOpenConversation = { other ->
                            jumpToChat(other)
                            // A plain open must drop any armed anchor: an
                            // unconsumed one (message not in the local DB)
                            // otherwise re-fires on the next open of that
                            // chat and yanks the scroll to an old message.
                            openChatFocusMessageId = null
                        },
                        onOpenReply = { whomTarget, parentId, replyId ->
                            jumpToChat(whomTarget)
                            openThreadParent = parentId
                            openThreadReplyAnchor = replyId
                        },
                        onOpenPost = { whomTarget, postId ->
                            jumpToChat(whomTarget)
                            openChatFocusMessageId = postId
                        },
                        onOpenGroup = { flag ->
                            leaveAllFor {
                                uiSettings.setActiveRailTab(RailTab.Chats)
                                openGroupHomeFlag = flag
                            }
                        },
                    )
                    // showAssistant is NOT a full-screen branch — it renders
                    // inside DesktopShell's content (keeping the rail on wide;
                    // full-screen with a back arrow on narrow). See the
                    // DesktopShell `list`/`detail` override below.
                    showSearch -> SearchScreen(
                        db = db,
                        aiSettings = aiSettings,
                        uiSettings = uiSettings,
                        embedder = searchEmbedderClient,
                        onBack = { showSearch = false },
                        // Search closes here when a result opens, so the
                        // query kept for Android's Back must not prefill
                        // the next search.
                        onOpenConversation = { other ->
                            showSearch = false
                            io.nisfeb.talon.ui.screens.SearchDraft.query = ""
                            openChat = other
                        },
                        onOpenMessage = { whomTarget, postId, parentId ->
                            showSearch = false
                            io.nisfeb.talon.ui.screens.SearchDraft.query = ""
                            openChat = whomTarget
                            // Land on the tapped hit, not the bottom of the
                            // chat — same anchors Bookmarks/Activity use.
                            if (parentId != null) {
                                openThreadParent = parentId
                                openThreadReplyAnchor = postId
                            } else {
                                openChatFocusMessageId = postId
                            }
                        },
                        onOpenGroup = { flag ->
                            // Back to the home list, then let DmListScreen
                            // reveal + expand the group.
                            showSearch = false
                            openChat = null
                            revealGroupRequest = flag
                        },
                    )
                    showNewDm -> NewDmScreen(
                        db = db,
                        onBack = { showNewDm = false },
                        onPickPeer = { peer ->
                            showNewDm = false
                            openChat = peer
                        },
                        onAddContact = { patp, nickname -> repo.carry { repo.addContact(patp, nickname) } },
                        bookContacts = bookContacts,
                        onJoinGroup = { flag ->
                            showNewDm = false
                            rightPaneScope.launch { runCatching { repo.joinGroup(flag) } }
                            openGroupHomeFlag = flag
                        },
                        onInviteShip = { ship -> showNewDm = false; inviteShipFromCode = ship },
                    )
                    showContacts -> io.nisfeb.talon.ui.screens.ContactsScreen(
                        db = db,
                        bookContacts = bookContacts,
                        // On the repo's scope, awaited: Contacts keeps what was
                        // typed until the ship has it, and says why when not.
                        onAddContact = { patp, nickname -> repo.carry { repo.addContact(patp, nickname) } },
                        onRemoveContact = { patp -> repo.carry { repo.removeContact(patp) } },
                        onOpenContact = { patp -> profileSheetShip = patp },
                        onBack = { showContacts = false },
                    )
                    // Before Actions: opened from the Orrery page, back returns there.
                    showEvening -> io.nisfeb.talon.ui.screens.EveningReviewScreen(
                        calendar = calendarRepo,
                        onBack = { showEvening = false },
                        orrery = orreryRepo,
                        onOpenItem = { id ->
                            openedOrreryFromEvening = !showActions
                            returnToEvening = true
                            showEvening = false
                            orreryItem = id
                            showActions = true
                        },
                        onOpenAction = { id ->
                            orreryActions.firstOrNull { it.id == id }?.let { openAction = it }
                                ?: run { returnToEvening = false; openedOrreryFromEvening = false; showEvening = false; showActions = true }
                        },
                        twentyFourHour = uiSettings.homeTwentyFourHour.collectAsState().value,
                    )
                    showActions -> io.nisfeb.talon.ui.screens.OrreryRepoScreen(
                        orreryRepo = orreryRepo,
                        actions = orreryActions,
                        twentyFourHour = uiSettings.homeTwentyFourHour.collectAsState().value,
                        orreryEnabled = orreryGate == true,
                        onOpenSettings = {
                            settingsStartOnOrrery = true
                            showSettings = true
                        },
                        onOpenApps = { showApps = true },
                        onBack = {
                            if (returnToEvening) {
                                if (openedOrreryFromEvening) { showActions = false; openedOrreryFromEvening = false }
                                returnToEvening = false
                                showEvening = true
                            } else {
                                showActions = false
                            }
                        },
                        onOpenAction = { a -> openAction = a },
                        openItem = orreryItem,
                        onOpenedItem = { orreryItem = null },
                        onBackFromOpenItem = if (returnToEvening) ({
                            if (openedOrreryFromEvening) { showActions = false; openedOrreryFromEvening = false }
                            returnToEvening = false
                            showEvening = true
                        }) else null,
                        calendar = calendarRepo,
                        onEveningReview = { returnToEvening = false; openedOrreryFromEvening = false; showEvening = true },
                    )
                    openGroupAdminFlag != null -> GroupAdminScreen(
                        db = db,
                        repo = repo,
                        flag = openGroupAdminFlag!!,
                        onBack = { openGroupAdminFlag = null },
                        callController = callController,
                        me = ship.orEmpty(),
                    )
                    showGroupAdminList -> GroupAdminListScreen(
                        repo = repo,
                        onBack = { showGroupAdminList = false },
                        onOpenGroup = { flag -> openGroupAdminFlag = flag },
                    )
                    openGroupHomeFlag != null -> GroupHomeScreen(
                        db = db,
                        repo = repo,
                        flag = openGroupHomeFlag!!,
                        onBack = { openGroupHomeFlag = null },
                        onOpenChannel = { nest ->
                            openGroupHomeFlag = null
                            openChat = nest
                        },
                    )
                    viewerImageList != null -> ImageViewerScreen(
                        urls = viewerImageList!!.urls,
                        initialIndex = viewerImageList!!.initialIndex,
                        onClose = { viewerImageList = null },
                    )
                    viewerImageUrl != null -> ImageViewerScreen(
                        urls = listOf(viewerImageUrl!!),
                        onClose = { viewerImageUrl = null },
                    )
                    // Compact-only group-info back stack. Order matters:
                    // drilldown branch first so its back-arrow exits the
                    // drilldown, leaving the user on group info instead of
                    // dismissing both at once. Predicates are mutually
                    // exclusive (drilldown-without-info isn't a state we
                    // produce — opening a category requires info to be open).
                    groupInfoDrilldown != null && groupInfoOpenFor != null && !expanded -> {
                        MediaListScreen(
                            db = db,
                            repo = repo,
                            http = http,
                            whom = groupInfoOpenFor!!,
                            category = groupInfoDrilldown!!,
                            onBack = { closeDrilldownAction() },
                            onOpenImageList = { urls, idx ->
                                viewerImageList = io.nisfeb.talon.ui.screens
                                    .ViewerImageList(urls, idx)
                            },
                        )
                    }
                    groupInfoOpenFor != null && !expanded -> {
                        // The party line and followed threads the compact chat header left here.
                        val infoParty = io.nisfeb.talon.ui.rememberPartyLineHere(
                            whom = groupInfoOpenFor, callController = callController, partyLine = partyLine,
                            db = db, repo = repo, ourShip = ship,
                            title = { callContacts.conversationLabel(it) }, scope = loopScope,
                        )
                        GroupInfoScreen(
                            db = db,
                            repo = repo,
                            whom = groupInfoOpenFor!!,
                            onBack = { closeRightPaneAction() },
                            // Opening a thread closes Info (RightPaneStateReducer.openThread).
                            party = infoParty,
                            onOpenThread = { parent, reply -> openThreadAction(parent, reply) },
                            contactMap = callContacts,
                            onOpenCategory = { openCategoryAction(it) },
                            onOpenMembers = {
                                val whom = groupInfoOpenFor
                                if (whom != null) {
                                    rightPaneScope.launch {
                                        val flag = runCatching {
                                            db.groups().channelGroupFor(whom)?.groupFlag
                                        }.getOrNull()
                                        if (flag != null) {
                                            openGroupAdminFlag = flag
                                        }
                                    }
                                }
                            },
                        )
                    }
                    // Compact-only thread. Wide windows render the thread
                    // in the right pane next to the chat. Replaces the
                    // detailSlot thread branch that lived here in Phase 2.
                    openThreadParent != null && openChat != null && !expanded && !meetingChatShown -> {
                        val threadMicTrigger = remember(openChat, openThreadParent) { kotlinx.coroutines.flow.MutableSharedFlow<Unit>(extraBufferCapacity = 1) }
                        ThreadScreen(
                            db = db,
                            repo = repo,
                            http = http,
                            drafts = drafts,
                            ourPatp = ship,
                            whom = openChat!!,
                            parentId = openThreadParent!!,
                            initialScrollReplyId = openThreadReplyAnchor,
                            onScrollConsumed = { openThreadReplyAnchor = null },
                            onBack = { closeRightPaneAction() },
                            onOpenConversation = { other ->
                                openConversationAction()
                                openChat = other
                            },
                            onOpenImage = { url -> viewerImageUrl = url },
                            voiceComposer = voiceComposerFor(threadMicTrigger),
                            onSlashMic = if (io.nisfeb.talon.ui.isVoiceMessagesSupported) { { threadMicTrigger.tryEmit(Unit) } } else null,
                            locationProvider = chatLocationProvider,
                            voicePlayer = voicePreviewPlayer,
                            powerFeaturesEnabled = powerFeaturesEnabled,
                            hideComposerButtons = hideComposerButtons,
                        )
                    }
                    else -> {
                        // List/detail surface. detailSlot is null when at
                        // the list root (no openChat), which causes
                        // ChatPaneScaffold to render DmListScreen full-width
                        // on narrow windows and in the right pane on wide
                        // windows (showing EmptyChatPane as placeholder).
                        val detailSlot: (@Composable () -> Unit)? = when {
                            // Notebook channels (whom prefix "diary/").
                            // Compose overlays the post viewer overlays the
                            // list — same precedence as production.
                            openChat?.startsWith("diary/") == true && notebookComposeOpen -> ({
                                NotebookComposeScreen(
                                    repo = repo,
                                    whom = openChat!!,
                                    onBack = {
                                        notebookComposeOpen = false
                                        notebookEditPostId = null
                                    },
                                    onPosted = {
                                        notebookComposeOpen = false
                                        notebookEditPostId = null
                                    },
                                    editPostId = notebookEditPostId,
                                    // An edit's words only for an edit: kept after it, a New
                                    // post opened as a copy of the last post edited.
                                    initialTitle = if (notebookEditPostId != null) notebookEditTitle else "",
                                    initialImage = if (notebookEditPostId != null) notebookEditImage else "",
                                    initialBody = if (notebookEditPostId != null) notebookEditBody else "",
                                    originalSentMs = if (notebookEditPostId != null) notebookEditSentMs else 0L,
                                )
                            })
                            openChat?.startsWith("diary/") == true && openNotebookPostId != null -> ({
                                NotebookPostScreen(
                                    db = db,
                                    repo = repo,
                                    ourPatp = ship,
                                    whom = openChat!!,
                                    postId = openNotebookPostId!!,
                                    onBack = { openNotebookPostId = null },
                                    onEdit = { title, image, body, sent ->
                                        notebookEditPostId = openNotebookPostId
                                        notebookEditTitle = title
                                        notebookEditImage = image
                                        notebookEditBody = body
                                        notebookEditSentMs = sent
                                        openNotebookPostId = null
                                        notebookComposeOpen = true
                                    },
                                )
                            })
                            openChat?.startsWith("diary/") == true -> ({
                                NotebookListScreen(
                                    db = db,
                                    repo = repo,
                                    whom = openChat!!,
                                    onBack = { openChat = null },
                                    onOpenPost = { id -> openNotebookPostId = id },
                                    onCompose = {
                                        notebookEditPostId = null
                                        notebookComposeOpen = true
                                    },
                                )
                            })
                            // Gallery channels (whom prefix "heap/").
                            openChat?.startsWith("heap/") == true && galleryComposeOpen -> ({
                                GalleryComposeScreen(
                                    repo = repo,
                                    http = http,
                                    whom = openChat!!,
                                    onBack = { galleryComposeOpen = false },
                                    onPosted = { galleryComposeOpen = false },
                                )
                            })
                            openChat?.startsWith("heap/") == true && openGalleryPostId != null -> ({
                                GalleryPostScreen(
                                    db = db,
                                    repo = repo,
                                    http = http,
                                    ourPatp = ship,
                                    whom = openChat!!,
                                    postId = openGalleryPostId!!,
                                    onBack = { openGalleryPostId = null },
                                )
                            })
                            openChat?.startsWith("heap/") == true -> ({
                                GalleryGridScreen(
                                    db = db,
                                    repo = repo,
                                    http = http,
                                    whom = openChat!!,
                                    onBack = { openChat = null },
                                    onOpenPost = { id -> openGalleryPostId = id },
                                    onCompose = { galleryComposeOpen = true },
                                )
                            })
                            // %notes channels (whom prefix "notes/"). Served
                            // by the %notes agent, not %channels, so they
                            // route to their own screens rather than any of
                            // the chat/bulletin/gallery plumbing.
                            openChat?.startsWith("notes/") == true && openNoteId != null -> ({
                                NoteScreen(
                                    repo = repo,
                                    whom = openChat!!,
                                    noteId = openNoteId!!,
                                    onBack = { openNoteId = null },
                                )
                            })
                            openChat?.startsWith("notes/") == true -> ({
                                NotesChannelScreen(
                                    repo = repo,
                                    whom = openChat!!,
                                    onBack = { openChat = null },
                                    onOpenNote = { id -> openNoteId = id },
                                )
                            })
                            // Thread no longer lives in detailSlot — it
                            // renders in the right pane on wide and as a
                            // dedicated outer-when branch on compact (see
                            // below). DmChatScreen stays mounted underneath
                            // so the chat list doesn't unmount when the
                            // user opens a thread.
                            openChat != null -> ({
                                // Nicknames for the party-line roster:
                                // the @p is the identity, the nickname
                                // is what a reader actually recognises.
                                val partyContacts = callContacts
                                // The group line this chat belongs to,
                                // and only if it actually exists. One
                                // line per group, so every channel in a
                                // group resolves to the same room.
                                val partyHere = io.nisfeb.talon.ui.rememberPartyLineHere(
                                    whom = openChat, callController = callController, partyLine = partyLine,
                                    db = db, repo = repo, ourShip = ship,
                                    title = { partyContacts.conversationLabel(it) }, scope = loopScope,
                                )
                                val groupRoom = partyHere.groupRoom
                                val partyRoomHere = partyHere.room
                                val partyShown = partyHere.present
                                // `/party` roll call (wire 8): our own roster
                                // while on the line, else the host's answer.
                                val onLineFlow = remember(callController) {
                                    callController?.onLine
                                        ?: kotlinx.coroutines.flow.MutableStateFlow(emptyMap())
                                }
                                val onLine by onLineFlow.collectAsState()
                                val partyStatus = partyRoomHere?.let { (h, n) ->
                                    val line = (partyLine?.state?.value as? io.nisfeb.talon.call.PartyState.Live)?.takeIf { it.room == n }
                                    io.nisfeb.talon.ui.partyRollCall(
                                        count = partyShown,
                                        ships = line?.members?.map { it.ship } ?: onLine["$h/$n"].orEmpty().toList(),
                                        nameFor = io.nisfeb.talon.ui.withLineNames({ callContacts.displayName(it) }, line ?: io.nisfeb.talon.call.PartyState.Idle),
                                    )
                                }
                                // Asked once: the host announces every roster change
                                // since wire 9. Each ask was an ames message to the
                                // host, every 20 s, from every member with it open.
                                LaunchedEffect(partyRoomHere) {
                                    val (h, n) = partyRoomHere ?: return@LaunchedEffect
                                    callController?.occupancyOf(h, n)
                                }
                                // Presence itself is announced by the
                                // controller from the moment we join —
                                // not here, where the open chat changing
                                // used to read as leaving the line.
                                val partyStateFlow = remember(partyLine) {
                                    partyLine?.state
                                        ?: kotlinx.coroutines.flow.MutableStateFlow(
                                            io.nisfeb.talon.call.PartyState.Idle,
                                        )
                                }
                                val partyStateNow by partyStateFlow.collectAsState()
                                val onThisLine = io.nisfeb.talon.ui.onThisLine(
                                    partyStateNow, partyRoomHere, callController?.lineKey,
                                )
                                // Why we couldn't find out, when we
                                // couldn't. Silence here is what turns
                                // "no line in this group" and "your
                                // ship can't ask" into the same thing.
                                val peekProblems by (
                                    callController?.peekFailed
                                        ?: kotlinx.coroutines.flow.MutableStateFlow(
                                            emptyMap<String, String>(),
                                        )
                                    ).collectAsState()
                                val peekProblem = groupRoom?.let { (h, n) ->
                                    peekProblems["$h/$n"]
                                }
                                // ─── Call recording (wire 7) ───
                                // Shared with the Android root; see
                                // rememberPartyRecording.
                                val recordingControls = io.nisfeb.talon.ui.rememberPartyRecording(
                                    callController = callController,
                                    partyLine = partyLine,
                                    partyRoomHere = partyRoomHere,
                                    onThisLine = onThisLine,
                                    occupied = partyShown > 0 || onThisLine,
                                    http = http,
                                    aiConfig = aiSettings.state.value,
                                    ourShip = ship.orEmpty(),
                                    conversationTitle =
                                        partyContacts.conversationLabel(openChat.orEmpty()),
                                    nameFor = { partyContacts.displayName(it) },
                                )
                                val recordingNow = recordingControls.recording
                                val recordedBy = recordingControls.recordedBy
                                val onToggleRecord = recordingControls.onToggleRecord
                                val micTrigger = remember(openChat) { kotlinx.coroutines.flow.MutableSharedFlow<Unit>(extraBufferCapacity = 1) }
                                DmChatScreen(
                                    db = db,
                                    repo = repo,
                                    drafts = drafts,
                                    http = http,
                                    aiSettings = aiSettings,
                                    uiSettings = uiSettings,
                                    calendar = calendarRepo,
                                    reins = reinsRepo,
                                    ourPatp = ship,
                                    whom = openChat!!,
                                    initialScrollMessageId = openChatFocusMessageId,
                                    onScrollConsumed = { openChatFocusMessageId = null },
                                    onBack = { openChat = null },
                                    onOpenThread = { parentId -> openThreadAction(parentId, null) },
                                    onOpenThreadAt = { parentId, replyAnchor ->
                                        openThreadAction(parentId, replyAnchor)
                                    },
                                    onOpenConversation = { other ->
                                        openConversationAction()
                                        openChatFocusMessageId = null
                                        openChat = other
                                    },
                                    onOpenImage = { url -> viewerImageUrl = url },
                                    onOpenSelfProfile = { showSelfProfile = true },
                                    onTopUp = openTopUp,
                                    onStartCall =
                                        if (callController != null && openChat!!.startsWith("~")) {
                                            { callController.placeCall(openChat!!) }
                                        } else {
                                            null
                                        },
                                    onSlashTrunk = callController?.let { c ->
                                        io.nisfeb.talon.ui.trunkMaker(c) { sessionStore.active()?.shipUrl }
                                    },
                                    // No line, no button. A group's party
                                    // line exists only once its admins
                                    // turn it on, and the call icon
                                    // follows that rather than offering
                                    // something the ship would refuse.
                                    onPartyLine = partyHere.join,
                                    voiceComposer = voiceComposerFor(micTrigger),
                                    onSlashMic = if (io.nisfeb.talon.ui.isVoiceMessagesSupported) { { micTrigger.tryEmit(Unit) } } else null,
                                    locationProvider = chatLocationProvider,
                                    voicePlayer = voicePreviewPlayer,
                                    partyPresent = partyShown,
                                    partyStatus = partyStatus,
                                    onSlashParty = {
                                        val (h, n) = partyRoomHere ?: return@DmChatScreen
                                        loopScope.launch { callController?.whoIsOn(h, n) }
                                    },
                                    // One slot under the channel header
                                    // for both: a 1:1 call and a party
                                    // line are the same kind of thing
                                    // and belong in the same place,
                                    // bounded by the chat pane rather
                                    // than spanning the window.
                                    partyLineBar = {
                                        // Tell the app-level overlays the
                                        // inline surfaces are on screen, so
                                        // the floating fallbacks stay hidden
                                        // exactly while this slot composes.
                                        // The guarded composition-time write
                                        // exists because DisposableEffect
                                        // fires only after the frame draws —
                                        // without it the first frame showed
                                        // the floating strip AND the inline
                                        // bar at once.
                                        if (!inlineCallUiShown.value) {
                                            inlineCallUiShown.value = true
                                        }
                                        DisposableEffect(Unit) {
                                            inlineCallUiShown.value = true
                                            onDispose {
                                                inlineCallUiShown.value = false
                                            }
                                        }
                                        partyLine?.let { line ->
                                            // Persist mutes only when the
                                            // line we're on IS this chat's
                                            // line: the bar renders in every
                                            // chat slot, and an op moderating
                                            // line A from group B's chat must
                                            // not poison B's muted list.
                                            // SFU-side moderation still lands
                                            // either way.
                                            val moderateState by line.state.collectAsState()
                                            val moderateRoom =
                                                (moderateState as? io.nisfeb.talon.call.PartyState.Live)?.room
                                            // Our own desk relays the
                                            // moderate poke; a wire-4 desk
                                            // nacks it invisibly, so don't
                                            // pretend to persist.
                                            val moderateWire =
                                                callController?.wire?.collectAsState()?.value ?: 0
                                            io.nisfeb.talon.ui.PartyLineBar(
                                                line,
                                                nameFor = { partyContacts.displayName(it) },
                                                audioDevices = audioDevices,
                                                videoDevices = videoDevices,
                                onOpenMeeting = { meetingOpen = true },
                                                selfShip = ship.orEmpty(),
                                                onMessage = jumpToChat,
                                                // Persist ops mutes on the
                                                // host ship, so they outlive
                                                // the target's connection.
                                                onModerate =
                                                    if (callController != null &&
                                                        moderateWire >= 5 &&
                                                        partyRoomHere != null &&
                                                        partyRoomHere!!.second == moderateRoom
                                                    ) {
                                                        { who, mute ->
                                                            val (h, n) = partyRoomHere!!
                                                            loopScope.launch {
                                                                callController
                                                                    .moderateMember(h, n, who, mute)
                                                            }
                                                        }
                                                    } else {
                                                        null
                                                    },
                                                recording = recordingNow,
                                                recordedBy = recordedBy,
                                                onToggleRecord = onToggleRecord,
                                            )
                                            // Between tapping the party icon
                                            // and the host's grant the line
                                            // is still Idle and the bar above
                                            // renders nothing — show the ask
                                            // in flight, with its only
                                            // meaningful control: withdrawing.
                                            callController?.let { c ->
                                                val pendingAsk by
                                                    c.pendingJoin.collectAsState()
                                                val lineState by
                                                    line.state.collectAsState()
                                                val roomKey = groupRoom
                                                    ?.let { (h, n) -> "$h/$n" }
                                                if (pendingAsk != null &&
                                                    pendingAsk == roomKey &&
                                                    lineState is
                                                        io.nisfeb.talon.call.PartyState.Idle
                                                ) {
                                                    io.nisfeb.talon.ui.PartyLineAsking(
                                                        onCancel = { c.cancelJoin() },
                                                    )
                                                }
                                            }
                                        }
                                        // Not under its own meeting view: the
                                        // picture would be drawn twice.
                                        if (!callMeetingOpen) callController?.let { c ->
                                            io.nisfeb.talon.ui.CallStrip(
                                                c,
                                                nameFor = { partyContacts.displayName(it) },
                                                audioDevices = audioDevices,
                                                videoDevices = videoDevices,
                                                onMessage = jumpToChat,
                                                onOpenMeeting = { callMeetingOpen = true },
                                            )
                                        }
                                        // Only while the line is actually
                                        // unknown. A stale failure entry next
                                        // to a working line read as the line
                                        // being broken.
                                        if (partyRoomHere == null) {
                                            peekProblem?.let { why ->
                                                io.nisfeb.talon.ui.PartyLineUnavailable(why)
                                            }
                                        }
                                    },
                                    onOpenGroupInfo = {
                                        openChat?.let { openGroupInfoAction(it) }
                                    },
                                    // Info is a screen of its own here, with room for what the header has not.
                                    compact = !expanded,
                                    scrollState = chatScrollState,
                                    scrollAnchored = chatScrollAnchored,
                                )
                            })
                            else -> null
                        }
                        val listFraction by uiSettings.chatPaneListFraction.collectAsState()
                        val rightPaneWidthDp by uiSettings.rightPaneWidthDp.collectAsState()
                        val activeRailTab by uiSettings.activeRailTab.collectAsState()
                        val railVisibility by uiSettings.railVisibility.collectAsState()
                        val railItemOrder by uiSettings.railItemOrder.collectAsState()
                        val enabledItems: List<RailItem> = remember(
                            railVisibility, railItemOrder,
                        ) {
                            io.nisfeb.talon.ui.enabledRailItems(
                                order = railItemOrder,
                                visibility = railVisibility,
                                canOpen = { item -> item != RailItem.Assistant || isAssistantSupported },
                            )
                        }
                        val kebabItems: Set<RailItem> = remember(expanded, enabledItems) {
                            if (expanded) {
                                // Wide: kebab is the overflow tray. Show only items NOT on
                                // the rail. Chats is always on the rail (and wouldn't make
                                // sense in the kebab anyway), so the difference is the
                                // pane-tab + modal items the user has hidden.
                                RailItem.entries.filter { it !in enabledItems }.toSet()
                            } else {
                                // Compact: rail not visible. Kebab shows everything so
                                // mobile users always reach every destination.
                                RailItem.entries.toSet()
                            }
                        }
                        // Per-ship freshness for rail badges. Mirrors the
                        // computations DmListScreen does for its kebab pip;
                        // we read the same flows here so the rail can paint
                        // a dot on Statuses / TodaysBrief / Invites without
                        // threading every data source down through DmListScreen.
                        // Two `collectAsState` subscriptions on the same Room
                        // queries is the trade-off — cheap, and lets each
                        // call site stay self-contained.
                        val menuSeenState by menuSeen.state.collectAsState()
                        // Cross-device status-seen marker (see DmListScreen).
                        val railStatusesSeenFlow = remember(repo) {
                            repo.settingsSync?.statusesSeenMs
                                ?: kotlinx.coroutines.flow.MutableStateFlow(0L)
                        }
                        val railSyncedStatusesSeenMs by railStatusesSeenFlow.collectAsState()
                        val railPendingInvites = repo.invitesFlow.collectAsState().value
                            ?: emptyList()
                        val railStatusFeed by remember(db) {
                            db.contacts().streamStatusFeed()
                        }.collectAsState(initial = emptyList())
                        val railInvitesSnapshot = remember(railPendingInvites) {
                            invitesSnapshot(railPendingInvites.map { it.flag })
                        }
                        val railEffectiveStatusesSeenMs =
                            maxOf(menuSeenState.lastSeenStatusesMs, railSyncedStatusesSeenMs)
                        val calendarShares by calendarRepo.shares.collectAsState()
                        val mailUnread by mailRepo.inboxUnread.collectAsState()
                        val assistantNews by assistantSession.news.collectAsState()
                        val threadsUnread by remember(db) { db.followedThreads().streamAnyUnread() }.collectAsState(initial = false)
                        val noticesUnread by remember(db) { db.notices().unreadCount().map { it > 0 } }.collectAsState(initial = false)
                        val menuBadges = remember(
                            railStatusFeed, railPendingInvites,
                            railInvitesSnapshot, menuSeenState, railEffectiveStatusesSeenMs, ship, calendarShares,
                            orreryActions, mailUnread, assistantNews, threadsUnread, noticesUnread,
                        ) {
                            MenuBadges(
                                threadsUnread = threadsUnread,
                                noticesUnread = noticesUnread,
                                mailUnread = mailUnread,
                                assistantNews = assistantNews,
                                // A proposal is a question, and a question
                                // nobody sees is the same as no question.
                                actionsWaiting = orreryActions.any { it.status == "proposed" },
                                calendarOffers = !calendarShares?.offers.isNullOrEmpty(),
                                statusesFresh = railStatusFeed.any { c ->
                                    (c.statusUpdatedMs ?: 0L) > railEffectiveStatusesSeenMs &&
                                        !c.status.isNullOrBlank() &&
                                        c.ship != ship
                                },
                                invitesPending = railPendingInvites.isNotEmpty() &&
                                    railInvitesSnapshot != menuSeenState.lastSeenInvitesSnapshot,
                            )
                        }
                        val onRailItemClicked: (RailItem) -> Unit = { item -> sections.leave {
                            // Leaving the assistant: it renders in the shell
                            // content with the rail still visible, so clicking
                            // ANY rail item must close it (the Assistant case
                            // below re-opens it, so clicking A is a no-op).
                            // And leaving whichever of the others was open.
                            // The render is a `when` over these flags, so it
                            // shows the first one that is true rather than the
                            // one most recently asked for: left set, they pile
                            // up and the earliest keeps winning. Every one the
                            // registry made, so a new section cannot be left
                            // out of this and stick.
                            sections.closeAll()
                            // Clear the rail badge for items that show
                            // freshness signals — rail clicks were missing
                            // the markXSeen calls the kebab paths in
                            // DmListScreen already had, so the dot lingered
                            // until the user opened the kebab.
                            when (item) {
                                RailItem.Statuses -> {
                                    val now = nowMs()
                                    menuSeen.markStatusesSeenAt(now)
                                    repo.pushScope.launch {
                                        runCatching { repo.settingsSync?.pushStatusesSeen(now) }
                                    }
                                }
                                RailItem.Invites ->
                                    menuSeen.markInvitesSeen(railInvitesSnapshot)
                                else -> Unit
                            }
                            // Leaving Mail closes the thread it was showing.
                            if (item != RailItem.Mail) {
                                openMailThread = null
                                mailComposing = null
                            }
                            item.toRailTab()?.let { tab ->
                                // Three of the pane tabs are lists that live
                                // inside the rail's left column: the rail
                                // supplies their header, and the window its
                                // insets. With no rail on screen they render
                                // bare, under the notch, with nothing to tap
                                // to get back. Compact opens the screen
                                // instead, which is what the kebab does.
                                val paneOnly = !expanded && item in setOf(
                                    RailItem.Statuses, RailItem.Bookmarks, RailItem.Activity,
                                )
                                if (paneOnly) {
                                    when (item) {
                                        RailItem.Statuses -> showStatusFeed = true
                                        RailItem.Bookmarks -> showBookmarks = true
                                        else -> showActivity = true
                                    }
                                } else {
                                    uiSettings.setActiveRailTab(tab)
                                    // With no rail on screen the tab is the
                                    // whole of the navigation: a chat left
                                    // open would stay in front of it, and
                                    // picking Mail or Home did nothing.
                                    if (!expanded) {
                                        openChat = null
                                        openThreadParent = null
                                        groupInfoOpenFor = null
                                        groupInfoDrilldown = null
                                    }
                                }
                            } ?: when (item) {
                                RailItem.Assistant -> openAssistantAction()
                                RailItem.Profile -> showSelfProfile = true
                                RailItem.Administration -> showGroupAdminList = true
                                RailItem.Invites -> showInvites = true
                                RailItem.Actions -> showActions = true
                                RailItem.Settings -> showSettings = true
                                // pane tabs handled above; never reaches here
                                RailItem.Home, RailItem.Chats, RailItem.Mail, RailItem.Calendar, RailItem.Tasks,
                                RailItem.Statuses, RailItem.Bookmarks, RailItem.Activity -> Unit
                            }
                        } }
                        // An area a shortcut asked for, opened as its rail item
                        // is. Unconfigured destinations (Assistant, Orrery) open
                        // to their setup prompt rather than silently doing nothing.
                        LaunchedEffect(railRequest) {
                            val item = railRequest ?: return@LaunchedEffect
                            railRequest = null
                            onRailItemClicked(item)
                        }
                        val railListSlot: @Composable () -> Unit = {
                            when (activeRailTab) {
                                // Home takes the whole area; see the content
                                // slot, where it sits beside Mail.
                                RailTab.Home -> Unit
                                RailTab.Chats -> {
                                    val followedThreadRows by androidx.compose.runtime.remember(db) {
                                        db.followedThreads().streamThreads().map { io.nisfeb.talon.data.threadsInOrder(it) }
                                    }.collectAsState(initial = emptyList())
                                    val followedUnread = followedThreadRows.count { it.unread > 0 }
                                    val followedContacts by io.nisfeb.talon.ui.rememberContactMap(db)
                                    DmListScreen(
                                        orreryOn = orreryGate == true,
                                        db = db,
                                        repo = repo,
                                        drafts = drafts,
                                        updateState = updateState,
                                        menuSeen = menuSeen,
                                        // The detail pane is beside us at this width,
                                        // so expanding a group can land its most
                                        // recent channel there without navigating.
                                        autoOpenOnExpand = expanded,
                                        openWhom = openChat.takeIf { expanded },
                                        onOpenConversation = { whom ->
                                            openConversationAction()
                                            openChatFocusMessageId = null
                                            openChat = whom
                                        },
                                        onOpenSearch = { showSearch = true },
                                        // Always offered when supported; if not yet configured
                                        // or turned off, AssistantScreen prompts the user to set it up.
                                        onOpenAssistant = if (isAssistantSupported) {
                                            openAssistantAction
                                        } else null,
                                        onNewMessage = { showNewDm = true },
                                        // The drawer's sign-out: the ship's
                                        // pushes stop, and another saved ship
                                        // opens rather than the login form.
                                        onOpenSelfProfile = { showSelfProfile = true },
                                        kebabItems = kebabItems,
                                        onOpenStatusFeed = onOpenStatusFeed,
                                        onOpenMail = {
                                            uiSettings.setActiveRailTab(RailTab.Mail)
                                        },
                                        partyLinesOccupied =
                                            io.nisfeb.talon.ui.screens.rememberPartyLinesOccupied(
                                                callController, callContacts,
                                            ),
                                        partyLinesTab = {
                                            io.nisfeb.talon.ui.screens.PartyLinesList(
                                                db = db,
                                                callController = callController,
                                                partyLine = partyLine,
                                                contacts = callContacts,
                                                onOpenLine = openLineFromList,
                                            )
                                        },
                                        threadsUnread = followedUnread,
                                        // Followed threads moved out of Activity to here: a
                                        // conditional Home tab, shown only when one is followed.
                                        threadsTab = if (followedThreadRows.isEmpty()) {
                                            null
                                        } else {
                                            {
                                                androidx.compose.foundation.layout.Column(modifier = Modifier.fillMaxSize()) {
                                                    if (followedUnread > 0) {
                                                        io.nisfeb.talon.ui.TextButton(
                                                            onClick = {
                                                                repo.markThreadsRead(
                                                                    followedThreadRows.filter { it.unread > 0 }.map { it.whom to it.parentPostId },
                                                                )
                                                            },
                                                        ) { androidx.compose.material3.Text("Mark all read") }
                                                    }
                                                    io.nisfeb.talon.ui.FollowedThreadsList(
                                                        rows = followedThreadRows,
                                                        contactMap = followedContacts,
                                                        showChat = true,
                                                        onOpen = { row ->
                                                            openChat = row.whom
                                                            openThreadParent = row.parentPostId
                                                            openThreadReplyAnchor = row.lastReplyId ?: row.parentPostId
                                                        },
                                                        modifier = Modifier.fillMaxSize(),
                                                    )
                                                }
                                            }
                                        },
                                        onOpenInvites = { showInvites = true },
                                        onOpenBookmarks = onOpenBookmarks,
                                        onOpenLocations = { showLocations = true },
                                        onOpenActivity = onOpenActivity,
                                        onOpenCalendar = onOpenCalendar,
                                        onOpenTasks = { onRailItemClicked(RailItem.Tasks) },
                                        onOpenContacts = { showContacts = true },
                                        // Below 840dp this menu is the only
                                        // navigation, so Home and Orrery are here.
                                        onOpenHome = { onRailItemClicked(RailItem.Home) },
                                        onOpenActions = { onRailItemClicked(RailItem.Actions) },
                                        onOpenAdministration = { showGroupAdminList = true },
                                        onOpenSettings = { showSettings = true },
                                        onOpenSidebarSettings = {
                                            // Settings underneath, so Back lands there.
                                            showSettings = true
                                            showSidebarSettings = true
                                        },
                                        activeShip = ship,
                                        // The sync status's Sign in: the form again, though
                                        // it was put off with Cancel (lapseHeldOff).
                                        onSignIn = {
                                            lapseHeldOff = lapseHeldOff - ship
                                            io.nisfeb.talon.ui.screens.LoginLapses.lapsed(ship)
                                        },
                                        allShips = remember(loggedInShip) {
                                            sessionStore.all().map { it.ship }
                                        },
                                        shipNicknames = run {
                                            // Async lookup — replaces a runBlocking on the
                                            // composing thread that stalled the first
                                            // frame for N saved ships * one DB hit each.
                                            val savedShips = remember(loggedInShip) {
                                                sessionStore.all().map { it.ship }
                                            }
                                            val nicknames = remember(loggedInShip) {
                                                mutableStateOf<Map<String, String>>(emptyMap())
                                            }
                                            LaunchedEffect(savedShips) {
                                                val map = savedShips.mapNotNull { ship ->
                                                    val nick = runCatching {
                                                        db.contacts().get(ship)?.nickname
                                                    }.getOrNull()
                                                    if (nick.isNullOrBlank()) null else ship to nick
                                                }.toMap()
                                                nicknames.value = map
                                            }
                                            nicknames.value
                                        },
                                        onSwitchShip = switchShip,
                                        onAddShip = addShip,
                                        onOpenShipSwitcher = {
                                            drawerScope.launch { drawerState.open() }
                                        },
                                        groupChannelOrder = uiSettings.groupChannelOrder
                                            .collectAsState().value,
                                        folderItemOrder = uiSettings.folderItemOrder
                                            .collectAsState().value,
                                        focusSearchRequest = focusSearchRequest,
                                        onFocusSearchHandled = { focusSearchRequest = false },
                                        showNewDmRequest = showNewDmRequest,
                                        onShowNewDmHandled = { showNewDmRequest = false },
                                        revealGroupFlag = revealGroupRequest,
                                        onRevealGroupHandled = { revealGroupRequest = null },
                                    )
                                }
                                // Mail takes the whole area instead; see
                                // DesktopShell's content slot above.
                                RailTab.Mail -> Unit
                                RailTab.Statuses -> StatusFeedList(
                                    db = db,
                                    repo = repo,
                                    ourPatp = ship,
                                    onOpenContact = { other -> profileSheetShip = other },
                                )
                                // Calendar takes the whole area too; see the content slot.
                                RailTab.Calendar, RailTab.Tasks -> Unit
                                RailTab.Bookmarks -> BookmarksList(
                                    db = db,
                                    repo = repo,
                                    onOpenConversation = { other, postId ->
                                        showBookmarks = false
                                        openChatFocusMessageId = postId
                                        openChat = other
                                    },
                                )
                                RailTab.Activity -> ActivityList(
                                    db = db,
                                    repo = repo,
                                    onOpenConversation = { other ->
                                        showActivity = false
                                        openChatFocusMessageId = null
                                        openChat = other
                                    },
                                    onOpenPost = { whomTarget, postId ->
                                        showActivity = false
                                        openChatFocusMessageId = postId
                                        openChat = whomTarget
                                    },
                                    onOpenReply = { whomTarget, parentId, replyId ->
                                        showActivity = false
                                        openChat = whomTarget
                                        openThreadParent = parentId
                                        openThreadReplyAnchor = replyId
                                    },
                                    onOpenGroup = { flag ->
                                        leaveAllFor {
                                            uiSettings.setActiveRailTab(RailTab.Chats)
                                            openGroupHomeFlag = flag
                                        }
                                    },
                                )
                            }
                        }
                        // iOS reaches its sections through this; desktop has the
                        // rail, and TalonDrawer is a pass-through there.
                        io.nisfeb.talon.ui.TalonDrawer(
                            drawer = { closeDrawer ->
                                io.nisfeb.talon.ui.SectionsDrawer(
                                    order = railItemOrder,
                                    visibility = railVisibility,
                                    active = activeRailTab?.let {
                                        runCatching { io.nisfeb.talon.ui.RailItem.valueOf(it.name) }.getOrNull()
                                    },
                                    canOpen = { item -> item != RailItem.Assistant || isAssistantSupported },
                                    badges = menuBadges.byItem(),
                                    onSection = { item ->
                                        closeDrawer()
                                        onRailItemClicked(item)
                                    },
                                    onEditMenu = {
                                        closeDrawer()
                                        // Settings underneath, so Back lands there.
                                        onRailItemClicked(io.nisfeb.talon.ui.RailItem.Settings)
                                        showSidebarSettings = true
                                    },
                                    onContacts = {
                                        closeDrawer()
                                        leaveAllFor { showContacts = true }
                                    },
                                )
                            },
                        ) {
                        DesktopShell(
                            activeRailTab = activeRailTab,
                            // Assistant is a modal destination that keeps the
                            // rail — highlight its "A" (and dim the pane-tab)
                            // while it's open.
                            activeModalItem = if (showAssistant) RailItem.Assistant else null,
                            enabledItems = enabledItems,
                            onItemClicked = onRailItemClicked,
                            onHideItem = { item ->
                                if (item != RailItem.Chats) {
                                    if (item.isPaneTab && item.toRailTab() == activeRailTab) {
                                        uiSettings.setActiveRailTab(RailTab.Chats)
                                    }
                                    repo.pushScope.launch {
                                        runCatching { repo.settingsSync?.setRailItemVisibility(item, false) }
                                    }
                                }
                            },
                            onOpenSidebarSettings = {
                                sections.leave {
                                    sections.closeAll()
                                    showSettings = true
                                    showSidebarSettings = true
                                }
                            },
                            list = railListSlot,
                            // The meeting's chat pane holds the chat meanwhile.
                            detail = detailSlot.takeUnless { meetingChatShown },
                            listFraction = listFraction,
                            onListFractionChange = { uiSettings.setChatPaneListFraction(it) },
                            rightPaneWidth = rightPaneWidthDp.dp,
                            onRightPaneWidthChange = { uiSettings.setRightPaneWidthDp(it.value) },
                            menuBadges = menuBadges,
                            // Ship switcher at the foot of the rail; the list's
                            // header drops its copy while the rail shows.
                            railFooter = {
                                // The signed-in ship's own mark, coloured as in the switcher.
                                val open = Modifier.size(32.dp).clickable { drawerScope.launch { drawerState.open() } }
                                loggedInShip?.let { io.nisfeb.talon.ui.ShipMark(it, size = 32.dp, modifier = open, contentDescription = "Switch node") }
                                    ?: io.nisfeb.talon.ui.TalonLogo(contentDescription = "Switch node", modifier = open)
                            },
                            // The assistant takes over the whole area beside the
                            // rail and manages its OWN panes (conversations/jobs
                            // list left, transcript right) — so it gets full
                            // width here instead of being crammed into the 30%
                            // list slot. Rail stays for navigation; back arrow
                            // only on narrow (where DesktopShell stacks it).
                            // The assistant outranks the two tabs that take the
                            // whole area; opened over either, it used to show nothing.
                            content = if (activeRailTab == RailTab.Home && !showAssistant && !showEvening) {
                                {
                                    val assistantEnabled = isAssistantSupported &&
                                        aiState.assistantOn() &&
                                        aiState.hasModelFor(io.nisfeb.talon.ai.AiFeature.Assistant)
                                    io.nisfeb.talon.ui.screens.HomeScreen(
                                        db = db,
                                        mail = mailRepo,
                                        calendar = calendarRepo,
                                        onOpenCalendar = onOpenCalendar,
                                        onEveningReview = if ((orreryRepo.version.collectAsState().value ?: 0) >= io.nisfeb.talon.orrery.EVENING_VERSION) {
                                            { showEvening = true }
                                        } else null,
                                        onInstallCalendar = calendarInstall,
                                        onOpenAssistant = if (assistantEnabled) {
                                            { listen -> assistantListen = listen; openAssistantAction() }
                                        } else null,
                                        onTalk = if (assistantEnabled && voiceController != null) {
                                            {
                                                if (voiceController.running.value) {
                                                    voiceController.tap()
                                                } else {
                                                    if (!voiceController.hasDesk) openAssistantAction()
                                                    voiceController.start()
                                                }
                                            }
                                        } else null,
                                        talkActive = voiceRunning,
                                        contacts = callContacts,
                                        ourShip = ship,
                                        groupsKnown = repo.groupsKnown.collectAsState().value,
                                        place = homePlace,
                                        // Null on desktop, which is the
                                        // manual-fallback case by default.
                                        onUseDeviceLocation = deviceLocation,
                                        placeLookup = placeLookup,
                                        weather = homeWeather,
                                        fahrenheit = homeFahrenheit,
                                        twentyFourHour = homeTwentyFourHour,
                                        layout = homeLayout,
                                        onLayoutChanged = { next ->
                                            uiSettings.setHomeLayout(
                                                io.nisfeb.talon.ui.HomeLayoutCodec.encode(next),
                                            )
                                        },
                                        statuses = homeStatuses,
                                        invites = homeInvites,
                                        onOpenInvites = { showInvites = true },
                                        actions = io.nisfeb.talon.ui.newActions(orreryActions, uiSettings.homeTwentyFourHour.collectAsState().value),
                                        // The chip was drawn from a listing that may
                                        // have moved on. A tap that found nothing used
                                        // to do nothing; it opens the list instead.
                                        onOpenAction = { id ->
                                            orreryActions.firstOrNull { it.id == id }
                                                ?.let { openAction = it } ?: run { showActions = true }
                                        },
                                        onOpenContact = { other -> profileSheetShip = other },
                                        // The same rule the kebab menu uses: a rail
                                        // to switch only where one is on screen.
                                        // Switching it on a phone put the bare list
                                        // under the notch with no way back.
                                        onOpenStatuses = onOpenStatusFeed,
                                        onPlacePicked = { p ->
                                            uiSettings.setHomePlace(
                                                io.nisfeb.talon.ui.HomePlaceCodec.encode(p),
                                            )
                                        },
                                        // Home keeps the whole content area, so the
                                        // chat goes to a tab that shows one.
                                        onOpenConversation = { whom -> jumpToChat(whom) },
                                        onOpenChats = { uiSettings.setActiveRailTab(RailTab.Chats) },
                                        onOpenMailThread = { id ->
                                            openMailThread = id
                                            uiSettings.setActiveRailTab(RailTab.Mail)
                                        },
                                        onOpenMail = { uiSettings.setActiveRailTab(RailTab.Mail) },
                                        backgroundImage = uiSettings.chatBackgroundImage.collectAsState().value,
                                    )
                                }
                            } else if (activeRailTab == RailTab.Mail && !showAssistant && !showEvening) {
                                {
                                    // What a mail cannot carry, the ship's own
                                    // storage can: the same upload chat images take.
                                    val upload: suspend (ByteArray, String, String) -> String = { bytes, mime, name -> repo.uploadImage(bytes, mime, name) }
                                    if (expanded) {
                                        io.nisfeb.talon.ui.screens.MailWorkspace(
                                            repo = mailRepo,
                                            contacts = callContacts,
                                            ourShip = ship,
                                            openThread = openMailThread,
                                            onOpenThread = { openMailThread = it },
                                            composing = mailComposing,
                                            onCompose = { mailComposing = it },
                                            upload = upload,
                                        )
                                    } else {
                                        // No rail on screen: the bare workspace
                                        // had no menu button and no way back,
                                        // and ran under the clock on an iPhone.
                                        io.nisfeb.talon.ui.screens.MailScreen(
                                            repo = mailRepo,
                                            contacts = callContacts,
                                            ourShip = ship,
                                            openThread = openMailThread,
                                            onOpenThread = { openMailThread = it },
                                            composing = mailComposing,
                                            onCompose = { mailComposing = it },
                                            // As leaving Mail by the rail does.
                                            onBack = {
                                                openMailThread = null
                                                mailComposing = null
                                                uiSettings.setActiveRailTab(RailTab.Chats)
                                            },
                                            upload = upload,
                                        )
                                    }
                                }
                            } else if ((activeRailTab == RailTab.Calendar || activeRailTab == RailTab.Tasks) && !showAssistant && !showEvening) {
                                {
                                    io.nisfeb.talon.ui.screens.CalendarScreen(
                                        repo = calendarRepo,
                                        twentyFourHour = homeTwentyFourHour,
                                        // No rail on screen, as for Mail: a way back to the chats.
                                        onBack = if (expanded) null else { { uiSettings.setActiveRailTab(RailTab.Chats) } },
                                        onOpenWebSettings = onOpenCalendarPage,
                                        db = db, chat = repo, mail = mailRepo, ourShip = ship,
                                        tasksOnly = activeRailTab == RailTab.Tasks,
                                    )
                                }
                            } else if (showAssistant) {
                                {
                                    AssistantScreen(
                                        db = db,
                                        aiSettings = aiSettings,
                                        embedder = searchEmbedderClient,
                                        repo = repo,
                                        mail = mailRepo,
                                        calendar = calendarRepo,
                                        calls = callController,
                                        // No Orrery tools while Orrery is off.
                                        orrery = orreryRepo.takeIf { orreryGate == true },
                                        listenOnOpen = assistantListen,
                                        onTopUp = openTopUp,
                                        onOpenSettings = {
                                            settingsStartOnAi = true
                                            showSettings = true
                                        },
                                        session = assistantSession,
                                        scheduler = loopScheduler,
                                        onRunLoop = runLoopNow,
                                        onBack = if (expanded) null else ({ showAssistant = false; assistantListen = false }),
                                        // Rail is showing → force the two-pane
                                        // layout so the 64dp rail can't trip the
                                        // stacked/hamburger fallback.
                                        forceExpanded = expanded,
                                        twentyFourHour = homeTwentyFourHour,
                                        onOpenChat = jumpToChat,
                                        onOpenCalendar = { showAssistant = false; assistantListen = false; onOpenCalendar() },
                                        http = http,
                                        reins = reinsRepo,
                                        // Opened over Home, Mail or Calendar, which
                                        // take the whole area: the chat goes to a
                                        // tab that shows it.
                                        onOpenMessage = { whomTarget, postId, parentId ->
                                            jumpToChat(whomTarget)
                                            if (parentId != null) {
                                                // Anchor on the cited reply, not
                                                // the top of the thread.
                                                openThreadParent = parentId
                                                openThreadReplyAnchor = postId
                                            } else {
                                                openChatFocusMessageId = postId
                                            }
                                        },
                                    )
                                }
                            } else null,
                            // A tab that takes the whole area has no chat beside it,
                            // so no thread or info pane either.
                            rightSidebar = rightPaneContent?.takeIf {
                                !meetingChatShown && !showAssistant && activeRailTab != RailTab.Home &&
                                    activeRailTab != RailTab.Mail && activeRailTab != RailTab.Calendar &&
                                    activeRailTab != RailTab.Tasks
                            }?.let { content ->
                                {
                                    val paneMicTrigger = remember(content) { kotlinx.coroutines.flow.MutableSharedFlow<Unit>(extraBufferCapacity = 1) }
                                    RightPaneHost(
                                        content = content,
                                        db = db,
                                        repo = repo,
                                        http = http,
                                        drafts = drafts,
                                        ourPatp = ship,
                                        onClose = { closeRightPaneAction() },
                                        onOpenCategory = { openCategoryAction(it) },
                                        onLeaveCategoryDrilldown = { closeDrilldownAction() },
                                        onOpenConversation = { other ->
                                            openConversationAction()
                                            openChat = other
                                        },
                                        onOpenImage = { url -> viewerImageUrl = url },
                                        onOpenImageList = { urls, idx ->
                                            viewerImageList = io.nisfeb.talon.ui.screens
                                                .ViewerImageList(urls, idx)
                                        },
                                        voiceComposer = voiceComposerFor(paneMicTrigger),
                                        onSlashMic = if (io.nisfeb.talon.ui.isVoiceMessagesSupported) { { paneMicTrigger.tryEmit(Unit) } } else null,
                                        locationProvider = chatLocationProvider,
                                        voicePlayer = voicePreviewPlayer,
                                        onOpenMembers = { whom ->
                                            // Resolve channel-nest → group-flag
                                            // because GroupAdminScreen takes a
                                            // group flag, not a whom. Async
                                            // because the DAO call is suspend.
                                            rightPaneScope.launch {
                                                val flag = runCatching {
                                                    db.groups().channelGroupFor(whom)?.groupFlag
                                                }.getOrNull()
                                                if (flag != null) {
                                                    openGroupAdminFlag = flag
                                                }
                                            }
                                        },
                                        powerFeaturesEnabled = powerFeaturesEnabled,
                                        hideComposerButtons = hideComposerButtons,
                                    )
                                }
                            },
                        )
                        }
                    }
                    }
                }

                // ContactProfileSheet rendered as an overlay so it
                // floats above any of the rendered screens. Only
                // active when a ship is requested via profileSheetShip.
                profileSheetShip?.let { peer ->
                    val contact by remember(peer) {
                        db.contacts().streamOne(peer)
                    }.collectAsState(initial = null)
                    val profileScope = rememberCoroutineScope()
                    io.nisfeb.talon.ui.ContactProfileSheet(
                        ship = peer,
                        self = peer == loggedInShip,
                        contact = contact,
                        // Out of whatever the profile was opened over (Contacts,
                        // Home, a section) and into the conversation: setting
                        // the chat alone left Contacts on top of it.
                        onMessage = { jumpToChat(peer) },
                        onEditSelf = {
                            profileSheetShip = null
                            showSelfProfile = true
                        },
                        onDismiss = { profileSheetShip = null },
                        isInBook = peer in bookContacts,
                        onAddContact = {
                            val target = peer
                            profileSheetShip = null
                            profileScope.launch {
                                runCatching { repo.addContact(target) }
                            }
                        },
                        onRemoveContact = {
                            val target = peer
                            profileSheetShip = null
                            profileScope.launch {
                                runCatching { repo.removeContact(target) }
                            }
                        },
                    )
                }
            }
                } // ModalNavigationDrawer body
                }
            }
          }
        }
    }
}

/** The mic button slot, where the platform records; null elsewhere. */
private fun voiceComposerFor(trigger: kotlinx.coroutines.flow.Flow<Unit>): (@Composable (enabled: Boolean, onRecorded: (String, Long) -> Unit, onRecordingChange: (Boolean) -> Unit) -> Unit)? =
    if (!io.nisfeb.talon.ui.isVoiceMessagesSupported) null else { enabled, onRecorded, onRecordingChange ->
        io.nisfeb.talon.ui.VoiceRecordButton(
            enabled = enabled,
            onRecorded = onRecorded,
            externalTrigger = trigger,
            onRecordingChange = onRecordingChange,
        )
    }

private val voicePreviewPlayer: (@Composable (path: String, sending: Boolean) -> Unit)? =
    if (!io.nisfeb.talon.ui.isVoiceMessagesSupported) null else { path, sending ->
        io.nisfeb.talon.ui.VoicePreviewPlayButton(path = path, enabled = !sending)
    }

/** The group a comet's first login lands in, while [ship] is the ship it was for; null on any other. */
internal fun landingFor(pending: Pair<String, String>?, ship: String?): String? =
    pending?.takeIf { it.first == ship }?.second
