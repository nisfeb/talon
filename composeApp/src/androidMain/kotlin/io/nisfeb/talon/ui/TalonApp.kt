package io.nisfeb.talon.ui

import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import io.nisfeb.talon.data.notifyLevelOf
import io.nisfeb.talon.ai.triagePrivateSlot
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Scaffold
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.filter
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.flow.first
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.compose.runtime.rememberCoroutineScope
import io.nisfeb.talon.Notifications
import io.nisfeb.talon.ShareIntent
import io.nisfeb.talon.TalonApplication
import io.nisfeb.talon.TalonSyncService
import io.nisfeb.talon.ui.RailItem
import io.nisfeb.talon.ui.BatteryExemptionBanner
import io.nisfeb.talon.ui.CalendarLauncher
import io.nisfeb.talon.ui.InlineAudioPlayer
import io.nisfeb.talon.ui.InlineVideoPlayer
import io.nisfeb.talon.ui.LocalCalendarLauncher
import io.nisfeb.talon.ui.LocalInlineMediaPlayer
import io.nisfeb.talon.ui.LocalMapsLauncher
import io.nisfeb.talon.ui.MapsLauncher
import io.nisfeb.talon.ui.MediaKind
import io.nisfeb.talon.ui.VoiceRecordButton
import io.nisfeb.talon.ui.rememberAutofillModifier
import io.nisfeb.talon.ui.rememberLocationProvider
import kotlinx.serialization.json.put
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.JsonPrimitive
import io.nisfeb.talon.ui.screens.ShareTargetScreen
import io.nisfeb.talon.ui.screens.DmChatScreen
import io.nisfeb.talon.ui.screens.DmListScreen
import io.nisfeb.talon.ui.ContactProfileSheet
import io.nisfeb.talon.ui.screens.ImageViewerScreen
import io.nisfeb.talon.ui.screens.LoginScreen
import io.nisfeb.talon.ui.screens.SettingsScreen
import io.nisfeb.talon.ui.screens.SidebarSettingsScreen
import io.nisfeb.talon.ui.screens.NewDmScreen
import io.nisfeb.talon.ui.screens.ProfileEditScreen
import io.nisfeb.talon.ui.screens.SearchScreen
import io.nisfeb.talon.ui.screens.ActivityFeedScreen
import io.nisfeb.talon.ui.screens.GroupAdminListScreen
import io.nisfeb.talon.ui.screens.GroupAdminScreen
import io.nisfeb.talon.ui.screens.GroupHomeScreen
import io.nisfeb.talon.ui.screens.GroupInvitesScreen
import io.nisfeb.talon.ui.screens.GalleryComposeScreen
import io.nisfeb.talon.ui.screens.GalleryGridScreen
import io.nisfeb.talon.ui.screens.GalleryPostScreen
import io.nisfeb.talon.ui.screens.NotebookComposeScreen
import io.nisfeb.talon.ui.screens.NoteScreen
import io.nisfeb.talon.ui.screens.NotesChannelScreen
import io.nisfeb.talon.ui.screens.NotebookListScreen
import io.nisfeb.talon.ui.screens.NotebookPostScreen
import io.nisfeb.talon.ui.screens.BookmarksScreen
import io.nisfeb.talon.ui.screens.GroupInfoScreen
import io.nisfeb.talon.ui.screens.MediaListScreen
import io.nisfeb.talon.ui.screens.StatusFeedScreen
import io.nisfeb.talon.ui.screens.ThreadScreen
import io.nisfeb.talon.ui.RightPaneState
import io.nisfeb.talon.ui.RightPaneStateReducer
import io.nisfeb.talon.urbit.MediaCategory
import kotlinx.coroutines.launch
import io.nisfeb.talon.ai.hasModelFor


/** Cheap substring test — Story mention spans serialize as {"ship":"~patp"}. */
/**
 * Resolve a share-intent URI to a human-readable filename. Falls back
 * to the last path segment (also sanitized) then `default` if nothing
 * usable is available.
 */
private fun resolveFileName(
    resolver: android.content.ContentResolver,
    uri: android.net.Uri,
    default: String,
): String {
    val sanitize: (String) -> String = { it.replace(Regex("[^A-Za-z0-9._-]"), "_") }
    runCatching {
        resolver.query(
            uri,
            arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),
            null, null, null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                val name = if (idx >= 0) cursor.getString(idx) else null
                if (!name.isNullOrBlank()) return sanitize(name)
            }
        }
    }
    val tail = uri.lastPathSegment?.substringAfterLast('/')
    if (!tail.isNullOrBlank()) return sanitize(tail)
    return default
}

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
fun TalonApp(
    /**
     * The ship a tapped notification belonged to.
     *
     * A notification raised for one ship used to open its conversation
     * under whichever ship happened to be signed in, where that whom is
     * somebody else's conversation or nothing at all. Honoured before
     * anything else in the deep link, because everything else is read
     * out of that ship's database.
     */
    initialForShip: String? = null,
    initialOpenWhom: String? = null,
    initialScrollMessageId: String? = null,
    /** Set when a notification's tap-intent points at a thread reply
     *  — TalonApp routes into ThreadScreen anchored on
     *  [initialThreadAnchor] rather than just the chat. */
    initialOpenThread: String? = null,
    initialThreadAnchor: String? = null,
    /** A tapped mail notification: open Mail on arrival. */
    initialOpenMail: Boolean = false,
    initialOpenActions: Boolean = false,
    /** A tapped evening-review reminder (orrery 130): open the review. */
    initialOpenEvening: Boolean = false,
    /** A tapped leave alert: open Orrery on the thing it is about ("activity/slug"). */
    initialOpenOrreryItem: String? = null,
    /** A tapped calendar reminder: open the Calendar on its occurrence (the push's tag). */
    initialOpenCalendarTag: String? = null,
    pendingShare: ShareIntent? = null,
    /** When non-null, the system share sheet named the share target
     *  (Sharing Shortcut). Skip the in-app picker and open this whom
     *  with [pendingShare] waiting in its composer (shareStep). */
    pendingShareTarget: String? = null,
    onShareConsumed: () -> Unit = {},
    /** Called once TalonApp has consumed an `initialOpen*` /
     *  `initialScroll*` / `initialThread*`
     *  param. MainActivity uses this to clear its source mutable
     *  state so re-tapping the same notification re-routes —
     *  without it the param value never changes on the second tap
     *  and the LaunchedEffect below doesn't re-fire. */
    onDeepLinkConsumed: () -> Unit = {},
    /** The @p whose call the user answered from the notification. */
    initialAnswerFrom: String? = null,
    /** The ring the Answer action was posted for — accept() pins on it
     *  so a stale notification can't answer a different caller. */
    initialAnswerCallId: String? = null,
    onAnswerConsumed: () -> Unit = {},
    /** A ship to call, from a missed-call notification's Call back. */
    initialCallBack: String? = null,
    onCallBackConsumed: () -> Unit = {},
) {
    val app = LocalContext.current.applicationContext as TalonApplication
    val context = LocalContext.current
    val appScope = rememberCoroutineScope()
    // Follow TalonApplication's active-ship flow so switch / logout /
    // add-ship events reshape the UI without each callback having to
    // update local state.
    // Read the active ship straight from the StateFlow rather than
    // funnelling it through a remember-backed mirror. Earlier versions
    // pumped `activeShip` into a local `loggedInShip` via a
    // LaunchedEffect — at first composition `loggedInShip` was always
    // null while `activeShip` already held the right value, producing
    // a one-frame LoginScreen flash plus a key(loggedInShip) reset
    // that remounted the entire subtree as the LaunchedEffect caught
    // up. That looked like a black/empty home on quick app opens and
    // share-sheet entries.
    val activeShip by app.activeShipFlow.collectAsState()
    val allShips by app.allShipsFlow.collectAsState()
    val loggedInShip = activeShip
    // Trunkline signaling — one controller per logged-in ship. The
    // overlay is a Popup, so incoming calls surface over any screen.
    val callEngineProvider = rememberCallEngineProvider()
    // One player for the process: it owns a loop thread, and two would
    // ring over each other.
    val callSounds = remember { io.nisfeb.talon.call.AndroidCallSoundPlayer() }
    val callController = remember(loggedInShip) {
        if (loggedInShip != null) {
            io.nisfeb.talon.call.CallController(app.session, callEngineProvider, sounds = callSounds, defaults = io.nisfeb.talon.call.buildCallDefaults)
                .also {
                    // A recorded call tells the peer in the chat first.
                    it.recordingNotice = { peer, text -> app.repo.sendConfirmed(peer, text) }
                    it.start()
                }
        } else {
            null
        }
    }
    val micGate = rememberMicGate()
    val partyLine = remember(callController, micGate) {
        if (callController != null) {
            io.nisfeb.talon.call.PartyLine(
                app.ktorHttp,
                io.nisfeb.talon.call.PeerLinkFactory { ice, send ->
                    // Only the up link captures; a down link needs no
                    // permission and must never sit on a dialog.
                    if (send && !micGate()) {
                        io.nisfeb.talon.util.Log.w(
                            "PartyLine",
                            "RECORD_AUDIO denied; joining without a working mic",
                        )
                    }
                    io.nisfeb.talon.call.AndroidPeerLink(app, ice, send)
                },
                callSounds,
                videoSupported = io.nisfeb.talon.ui.isPartyVideoSupported,
                displayName = { partyName(app.db.contactMap().value, loggedInShip.orEmpty()) },
            ).also { line ->
                // Joins, titles and heartbeats the host so its "N on the
                // line" count includes us. Mirrors App.kt.
                callController.onTicket = { host, ticket ->
                    callController.joinGranted(line, host, ticket, loggedInShip ?: "")
                }
                callController.onDenied = { name, why -> line.showRefused(name, why) }
            }
        } else {
            null
        }
    }
    androidx.compose.runtime.LaunchedEffect(partyLine, callController) {
        // A 1:1 call and a party line can be live at the same time, and
        // every setMuted is per-track — CallController's mute physically
        // cannot quiet the party mic. Answering a private call while
        // unmuted on a group line broadcast the whole conversation to
        // the room. Mute the line for the call.
        val line = partyLine ?: return@LaunchedEffect
        callController?.state?.collect { st ->
            if (st is io.nisfeb.talon.call.CallUiState.Active) line.setMuted(true)
        }
    }
    androidx.compose.runtime.DisposableEffect(callController) {
        // The push path rings the system ringtone unless it knows the
        // in-app ring will sound; that is only true while a controller
        // is actually composed (not on the login screen).
        io.nisfeb.talon.Notifications.callControllerLive = callController != null
        io.nisfeb.talon.Notifications.liveCallId = { callController?.currentCallId }
        onDispose {
            io.nisfeb.talon.Notifications.callControllerLive = false
            io.nisfeb.talon.Notifications.liveCallId = { null }
            partyLine?.leave()
            callController?.stop()
        }
    }
    // Pre-wire-4 lines never bound to their group; reconcile so their
    // rosters mirror instead of freezing at the opening snapshot.
    // Mirrors App.kt.
    callController?.let { c ->
        val bindRooms by c.rooms.collectAsState()
        val bindWire by c.wire.collectAsState()
        androidx.compose.runtime.LaunchedEffect(bindRooms, bindWire) {
            loggedInShip?.let { me ->
                io.nisfeb.talon.call.PartyLineHost.bindLegacyRooms(c, app.db, me)
            }
        }
    }
    // The push notification rings; the app decides when to stop. Once
    // the controller is showing anything other than an incoming call —
    // answered, declined, or the caller gave up — the notification has
    // nothing left to say.
    if (callController != null) {
        val callState by callController.state.collectAsState()
        val ringLifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
        androidx.compose.runtime.LaunchedEffect(callState) {
            val ring = callState as? io.nisfeb.talon.call.CallUiState.Incoming
            if (ring == null) {
                io.nisfeb.talon.Notifications.cancelIncomingCall(app)
                return@LaunchedEffect
            }
            // Talon behind with no push: the ring came over the stream, and
            // only the push posted its notification, so nothing showed it.
            // Posted once Talon is not in front; a ring the push already
            // posted is left (one id, one call).
            ringLifecycle.currentStateFlow.first { !it.isAtLeast(Lifecycle.State.STARTED) }
            val id = callController.currentCallId ?: return@LaunchedEffect
            if (io.nisfeb.talon.Notifications.shownCall != id) {
                io.nisfeb.talon.Notifications.showIncomingCall(
                    app, ring.peer, id, io.nisfeb.talon.ui.LastContactMap.value.displayName(ring.peer),
                    forShip = loggedInShip,
                )
            }
        }

        // Answering from the notification. The platform action only
        // opens the activity — the media negotiation needs the
        // controller and a live channel — so the accept has to happen
        // here, or the user lands on the in-app ring and has to press
        // Answer a second time. On a cold start the ring hasn't
        // arrived over SSE yet, so wait for it rather than firing once
        // and missing.
        if (initialAnswerFrom != null) {
            // Keyed on the controller too: a ring for another ship switches
            // first (MainActivity), and the wait must be on that ship's.
            androidx.compose.runtime.LaunchedEffect(callController, initialAnswerFrom, initialAnswerCallId) {
                // Matched to the ring timeout rather than picked: a
                // cold start has to open the channel and run its
                // scries before the ring can land, and giving up
                // while the caller is still ringing is the bug this
                // is here to fix.
                val rang = kotlinx.coroutines.withTimeoutOrNull(
                    io.nisfeb.talon.call.CallController.DEFAULT_RING_TIMEOUT_MS,
                ) {
                    callController.state.first { s ->
                        s is io.nisfeb.talon.call.CallUiState.Incoming &&
                            s.peer == initialAnswerFrom
                    }
                }
                if (rang != null) callController.accept(forCallId = initialAnswerCallId)
                onAnswerConsumed()
            }
        }

        // Hold the microphone while there is live audio. Without a
        // microphone-typed foreground service, Android 14+ hands the
        // recorder silence the moment the app stops being visible —
        // which read as "backgrounding Talon mutes you, but you can
        // still hear them".
        // partyLine is non-null exactly when callController is, but
        // read through a remembered fallback rather than a `remember`
        // inside an elvis — a remember that only runs on one side of
        // a branch is a slot that appears and disappears.
        val idleParty = remember {
            kotlinx.coroutines.flow.MutableStateFlow<io.nisfeb.talon.call.PartyState>(
                io.nisfeb.talon.call.PartyState.Idle,
            )
        }
        // Only (live, muted): the line's state moves whenever anyone
        // starts or stops speaking, and each move recomposed the shell.
        val partyOnAir by remember(partyLine) {
            io.nisfeb.talon.util.mapState(partyLine?.state ?: idleParty) {
                (it as? io.nisfeb.talon.call.PartyState.Live)?.let { live -> true to live.muted } ?: (false to false)
            }
        }.collectAsState()
        val onAir = callState is io.nisfeb.talon.call.CallUiState.Active ||
            callState is io.nisfeb.talon.call.CallUiState.Outgoing ||
            partyOnAir.first
        // Naming the peer, but never an opaque room id — a party
        // line's room is a Galène identifier, not something to put on
        // a lock screen.
        val onAirWith = (callState as? io.nisfeb.talon.call.CallUiState.Active)?.peer.orEmpty()
        val onAirMuted = (callState as? io.nisfeb.talon.call.CallUiState.Active)?.muted
            ?: partyOnAir.second.takeIf { partyOnAir.first }
            ?: false
        // The notification's Mute and Hang up need the live call or
        // line, which only this composition holds. Hand the service a
        // pair of closures for as long as we're on air.
        androidx.compose.runtime.DisposableEffect(onAir, callController, partyLine) {
            if (onAir) {
                io.nisfeb.talon.CallForegroundService.controls =
                    io.nisfeb.talon.CallForegroundService.Controls(
                        toggleMute = {
                            val cs = callController.state.value
                            val ps = partyLine?.state?.value
                            when {
                                cs is io.nisfeb.talon.call.CallUiState.Active ->
                                    callController.setMuted(!cs.muted)
                                ps is io.nisfeb.talon.call.PartyState.Live ->
                                    partyLine.setMuted(!ps.muted)
                            }
                        },
                        // The call if one is on, else the line: a call's
                        // Ended notice is not one, and hanging it up did
                        // nothing for its five seconds.
                        hangUp = { if (!callController.hangupLive()) partyLine?.leave() },
                    )
            }
            onDispose { io.nisfeb.talon.CallForegroundService.controls = null }
        }
        // Starting is keyed on the title too, so an outgoing call that
        // connects re-posts as "On a call with ~ship" instead of
        // keeping the placeholder for the length of the call. Stopping
        // is keyed only on onAir, so a title change updates the
        // notification without dropping the mic hold in between.
        androidx.compose.runtime.LaunchedEffect(onAir, onAirWith, onAirMuted) {
            if (onAir) io.nisfeb.talon.CallForegroundService.start(context, onAirWith, onAirMuted)
        }
        androidx.compose.runtime.DisposableEffect(onAir) {
            onDispose { if (onAir) io.nisfeb.talon.CallForegroundService.stop(context) }
        }
    }
    val androidAudioDevices = remember {
        io.nisfeb.talon.call.AndroidAudioDevices(app)
    }
    // The screen off at the ear on the earpiece, as App.kt does it.
    val callProximity = remember { io.nisfeb.talon.call.AndroidCallProximity(app) }
    io.nisfeb.talon.ui.CallProximityEffect(callController?.state, partyLine?.state, androidAudioDevices, callProximity)
    // Mail rides the ship's own HTTP surface, not the eyre channel, so
    // the session's cookie-bearing client is all it needs.
    // The assistant's runs, over the app's scope: a run goes on when the
    // Assistant is left, and dots its icon when done.
    val assistantSession = remember(app.db) { io.nisfeb.talon.ui.screens.AssistantSession(appScope) }
    val mailRepo = remember(app.session) {
        io.nisfeb.talon.mail.MailRepo(
            app.session.http, appScope,
            rows = app.db.mailRows(),
            threadDir = loggedInShip?.let { io.nisfeb.talon.mail.MailThreadFiles.dirFor(it) },
        )
    }
    // A switch builds a new session and with it a new repo, but the old
    // one's poller lived in appScope and kept polling the old ship every
    // ten minutes, raising its mail as new -- one more orphan per switch.
    DisposableEffect(mailRepo) {
        onDispose { runCatching { mailRepo.detach() } }
    }
    val mailShipUrl = app.sessionStore.active()?.shipUrl
    LaunchedEffect(mailRepo, mailShipUrl, loggedInShip) {
        if (mailShipUrl != null && loggedInShip != null) mailRepo.attach(mailShipUrl)
        else mailRepo.detach()
    }
    // The calendar rides the same surface as mail: the ship's own HTTP,
    // the session's cookie, a poll and a refresh on coming back.
    val calendarRepo = remember(app.session) {
        io.nisfeb.talon.calendar.CalendarRepo(app.session.http, appScope, cache = app.db.calendarCache())
    }
    LaunchedEffect(calendarRepo) {
        calendarRepo.seedHidden(app.uiSettings.hiddenCalendars.value)
        calendarRepo.hidden.collect { app.uiSettings.setHiddenCalendars(it) }
    }
    LaunchedEffect(calendarRepo) {
        calendarRepo.seedOrder(app.uiSettings.calendarOrder.value)
        calendarRepo.order.collect { app.uiSettings.setCalendarOrder(it) }
    }
    LaunchedEffect(calendarRepo) {
        calendarRepo.defaultCalendar.value = app.uiSettings.defaultCalendar.value
        calendarRepo.defaultCalendar.collect { app.uiSettings.setDefaultCalendar(it) }
    }
    LaunchedEffect(calendarRepo) {
        calendarRepo.weekView.value = app.uiSettings.calendarWeekView.value
        calendarRepo.weekView.collect { app.uiSettings.setCalendarWeekView(it) }
    }
    DisposableEffect(calendarRepo) {
        onDispose { runCatching { calendarRepo.detach() } }
    }
    LaunchedEffect(calendarRepo, mailShipUrl, loggedInShip) {
        if (mailShipUrl != null && loggedInShip != null) calendarRepo.attach(mailShipUrl)
        else calendarRepo.detach()
    }
    // Orrery rides the same surface, under a key of its own.
    val orreryRepo = remember(app.session) {
        io.nisfeb.talon.orrery.OrreryRepo(
            app.session.http, appScope, app.db, io.nisfeb.talon.ui.platformLabel, app.searchEmbedderClient,
            cloud = io.nisfeb.talon.orrery.CloudTriage(
                io.nisfeb.talon.orrery.frontierReadsMessages(app.aiSettings),
            ) { app.aiSettings.state.value },
            book = { app.repo.bookContacts.value },
            decide = io.nisfeb.talon.orrery.DecideControl(app.uiSettings.orreryDecide, app.uiSettings::setOrreryDecide),
            location = io.nisfeb.talon.ui.AndroidLocationControl,
            stopHealth = { io.nisfeb.talon.orrery.HealthWatch.set(app, false) },
        )
    }
    DisposableEffect(orreryRepo) {
        onDispose { runCatching { orreryRepo.detach() } }
    }
    // Orrery runs only when the owner turned it on (Settings > Orrery),
    // for all their devices: off, nothing probes, pushes or listens.
    val orreryGate = app.aiSettings.state.collectAsState().value.savedProfile?.orrery
    LaunchedEffect(orreryRepo, mailShipUrl, loggedInShip, orreryGate == true) {
        if (orreryGate == true && mailShipUrl != null && loggedInShip != null) orreryRepo.attach(mailShipUrl, loggedInShip)
        else orreryRepo.detach()
    }
    // The leave plan's poll follows the switch: on, it reads; off, it stops
    // waking the phone, here or from another device.
    LaunchedEffect(orreryGate == true) {
        if (orreryGate == true) io.nisfeb.talon.orrery.LeaveAlarm.schedule(app)
        else io.nisfeb.talon.orrery.LeaveAlarm.stop(app)
    }
    LaunchedEffect(orreryRepo, mailShipUrl, loggedInShip, orreryGate) {
        val url = mailShipUrl ?: return@LaunchedEffect
        val ship = loggedInShip ?: return@LaunchedEffect
        io.nisfeb.talon.orrery.settleOrreryGate(orreryGate, app.db, app.aiSettings, orreryRepo, url, ship)
    }
    // The Activity feed's non-chat half: what notifies here and is not a
    // chat (an orrery proposal, a loop's result, Armillary credit, an
    // invite, a DM request) records a notice beside it, as App.kt does.
    // Android recorded none, so Activity had nothing past the chat.
    val noticeRepo = remember(app.db) { app.notices() }
    // Armillary rides the same surface again: the owner's cookie, and
    // the AI settings, where the provider row it keeps lives. The
    // notifier is for a payment landing while the browser is in front.
    val armillaryRepo = remember(app.session, noticeRepo) {
        io.nisfeb.talon.armillary.ArmillaryRepo(
            app.session.http, appScope, app.aiSettings,
            notifier = object : io.nisfeb.talon.notify.Notifier {
                override fun notify(title: String, body: String, key: String?) =
                    io.nisfeb.talon.Notifications.showShipPush(app, io.nisfeb.talon.notify.ShipPushMessage(title, body, key))
            },
            noticeRepo = noticeRepo,
        )
    }
    DisposableEffect(armillaryRepo) {
        onDispose { runCatching { armillaryRepo.detach() } }
    }
    LaunchedEffect(armillaryRepo, mailShipUrl, loggedInShip) {
        if (mailShipUrl != null && loggedInShip != null) armillaryRepo.attach(mailShipUrl, loggedInShip)
        else armillaryRepo.detach()
    }
    // Back in front: the vendor's picks and the account read again. The
    // process outlives the screen by days, so its start is not enough.
    DisposableEffect(armillaryRepo) {
        val back = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_START) armillaryRepo.resumed()
            else if (e == Lifecycle.Event.ON_STOP) armillaryRepo.paused()
        }
        ProcessLifecycleOwner.get().lifecycle.addObserver(back)
        onDispose { ProcessLifecycleOwner.get().lifecycle.removeObserver(back) }
    }
    val orreryActions by orreryRepo.actions.collectAsState()
    LaunchedEffect(app.aiSettings) {
        io.nisfeb.talon.orrery.movePrivateModelIn(app.aiSettings, app.uiSettings)
        app.aiSettings.state.collect { io.nisfeb.talon.orrery.LocalModels.usePrivate(it.triagePrivateSlot()) }
    }
    var openAction by remember { mutableStateOf<io.nisfeb.talon.orrery.OrreryAction?>(null) }
    openAction?.takeIf { orreryGate == true }?.let { action ->
        io.nisfeb.talon.ui.OrreryActionDialog(
            action = action,
            orrery = orreryRepo,
            onClose = { openAction = null },
            twentyFourHour = app.uiSettings.homeTwentyFourHour.collectAsState().value,
        )
    }
    val calendarInstall: suspend () -> Result<Unit> = remember(app, calendarRepo) {
        // The calendar is a stock desk of the Grubbery shell, fetched
        // with lattice and mail; kiln does not publish it on its own.
        val install = io.nisfeb.talon.urbit.LatticeInstall.grubbery(
            app.ktorHttp,
            { app.sessionStore.active()?.shipUrl },
            cookie = { app.sessionStore.active()?.let { "${it.cookieName}=${it.cookieValue}" } },
            answers = { url ->
                runCatching { io.nisfeb.talon.calendar.CalendarApi(app.session.http, url).config() }.isSuccess
            },
        ) { a, mark, body -> runCatching { app.repo.pokeRaw(a, mark, body) }.isSuccess }
        val thenRefresh: suspend () -> Result<Unit> = { install().also { calendarRepo.refresh() } }
        thenRefresh
    }

    val contactMap by io.nisfeb.talon.ui.rememberContactMap(app.db)
    // Followed threads, for the conditional Home Threads tab (moved here
    // from Activity). Shown only when at least one is followed.
    val followedThreadRows by androidx.compose.runtime.remember(app.db) {
        app.db.followedThreads().streamThreads().map { io.nisfeb.talon.data.threadsInOrder(it) }
    }.collectAsState(initial = emptyList())
    val followedUnread = followedThreadRows.count { it.unread > 0 }
    // Register every call and party line with telecom for as long as
    // it lasts, and let the audio picker route through it meanwhile.
    val telecomCalls = remember(callController, partyLine) {
        if (callController != null && partyLine != null) {
            io.nisfeb.talon.call.TelecomCalls(
                app, callController, partyLine,
                nameFor = { ship -> contactMap.displayName(ship) },
                scope = appScope,
            )
        } else {
            null
        }
    }
    DisposableEffect(telecomCalls) {
        telecomCalls?.start()
        androidAudioDevices.telecom = telecomCalls?.route
        onDispose {
            androidAudioDevices.telecom = null
            telecomCalls?.stop()
        }
    }
    // A ring that ends unanswered on our side — timed out, or the
    // caller gave up — becomes a missed-call notice with Call back.
    // Not one we declined: that was an answer.
    if (callController != null) {
        var ringingFrom by remember { mutableStateOf<String?>(null) }
        val missedState by callController.state.collectAsState()
        androidx.compose.runtime.LaunchedEffect(missedState) {
            when (val s = missedState) {
                is io.nisfeb.talon.call.CallUiState.Incoming -> ringingFrom = s.peer
                is io.nisfeb.talon.call.CallUiState.Active -> ringingFrom = null
                is io.nisfeb.talon.call.CallUiState.Ended -> {
                    val who = ringingFrom
                    ringingFrom = null
                    if (who != null && s.reason != "declined") {
                        io.nisfeb.talon.Notifications.showMissedCall(app, who, contactMap.displayName(who), forShip = loggedInShip)
                    }
                    stopShowingOverLockScreen(context)
                }
                is io.nisfeb.talon.call.CallUiState.None -> {
                    ringingFrom = null
                    stopShowingOverLockScreen(context)
                }
                else -> {}
            }
        }
        if (initialCallBack != null) {
            // Keyed on the controller: a call back for another ship switches
            // first (MainActivity), and the call goes from that ship's
            // controller once this screen has caught up with the switch.
            androidx.compose.runtime.LaunchedEffect(callController, initialCallBack) {
                if (loggedInShip != app.activeShipFlow.value) return@LaunchedEffect
                callController.placeCall(initialCallBack)
                onCallBackConsumed()
            }
        }
    }

    var addingAnotherShip by remember { mutableStateOf(false) }
    // A lapsed sign-in (the ship refuses the saved cookie): the login form,
    // saying so, over the ship as it is (App.kt does the same). The
    // session stays; signing in again replaces its cookie.
    var lapseNotice by remember { mutableStateOf<String?>(null) }
    val lapsedShips by io.nisfeb.talon.ui.screens.LoginLapses.ships.collectAsState()
    LaunchedEffect(lapsedShips, loggedInShip) {
        val ship = loggedInShip ?: return@LaunchedEffect
        if (!io.nisfeb.talon.ui.screens.LoginLapses.take(ship)) return@LaunchedEffect
        app.sessionStore.all().firstOrNull { it.ship == ship }?.let { io.nisfeb.talon.ui.screens.LoginDraft.url.value = it.shipUrl }
        lapseNotice = io.nisfeb.talon.ui.screens.lapsedLoginNotice(ship)
        addingAnotherShip = true
    }
    LaunchedEffect(addingAnotherShip) { if (!addingAnotherShip) lapseNotice = null }
    // Locally-owned navigation state. Initial values from the
    // notification-tap intent (or null on a normal cold launch). The
    // LaunchedEffect below routes any LATER param updates from
    // MainActivity (onNewIntent re-fires consumeIntent), which a
    // plain `remember { mutableStateOf(initialX) }` would silently
    // ignore — that was the rc23-era "tap a notification, nothing
    // happens" bug.
    // A "group:~host/name" deep link opens the group and an
    // "invite:~host/name" one (a group-invite notification) the invites,
    // not a chat, so keep both out of openWhom.
    var openWhom by remember {
        mutableStateOf(initialOpenWhom?.takeUnless { it.startsWith("group:") || it.startsWith("invite:") })
    }
    // True exactly while the chat's partyLineBar slot is composing the
    // inline call/party surfaces (a DisposableEffect in that slot flips
    // it). Tracking actual composition instead of `openWhom != null`
    // matters: plenty of branches keep openWhom set without rendering
    // DmChatScreen — the thread screen, group info, notes/ channels,
    // full-screen overlays — and a live call must float its strip
    // there. Mirrors App.kt.
    val inlineCallUiShown = remember { mutableStateOf(false) }
    // A live party line whose chat slot is gone (back on the list, a
    // thread, settings…) still needs a surface — the mic can be live
    // and unmuted. It goes in the root column above the screen, like
    // the 1:1 strip, so the screen moves down under it. It used to be
    // a top-aligned Popup, which covered the top bar and its menu.
    // Mirrors App.kt.
    // Idle or not, and nothing else: see partyOnAir above.
    val partyIdle by remember(partyLine) {
        io.nisfeb.talon.util.mapState(partyLine?.state ?: kotlinx.coroutines.flow.MutableStateFlow(io.nisfeb.talon.call.PartyState.Idle)) {
            it is io.nisfeb.talon.call.PartyState.Idle
        }
    }.collectAsState()
    val partyFloats = partyLine != null && !partyIdle && !inlineCallUiShown.value

    // Every full-screen section is a flag made here, so the drawer's
    // reset and the back button cannot miss one. See Sections for the
    // bug this ends.
    val sections = remember { io.nisfeb.talon.ui.Sections() }
    /** A ship whose invite-me code was scanned or tapped: message it, or invite it to a group. */
    var inviteShipFromCode by remember { mutableStateOf<String?>(null) }
    // A group's page is a section, on the group it shows. As a plain value
    // the drawer could not leave it: picking Chats, Settings or the
    // assistant did nothing, and the first Back closed it from under
    // whatever had been picked.
    var openGroupFlag by remember {
        sections.page(initialOpenWhom?.takeIf { it.startsWith("group:") }?.removePrefix("group:"))
    }
    // Scroll target is consumed once the chat screen actually uses it,
    // so navigating back and reopening doesn't re-snap to the same msg.
    var pendingScrollMessageId by remember { mutableStateOf(initialScrollMessageId) }
    var openThread by remember { mutableStateOf<String?>(initialOpenThread) }
    /** When non-null, ThreadScreen anchors its initial scroll to this
     *  reply id rather than the newest one. Consumed-once after the
     *  thread screen reads it. */
    var pendingThreadAnchor by remember { mutableStateOf<String?>(initialThreadAnchor) }
    // Chat scroll position + first-anchor flag, owned here so they survive
    // DmChatScreen unmounting when a thread opens (on phones the thread is
    // its own full-screen when-branch). Keyed on openWhom: preserved across
    // the thread round-trip, reset on an actual chat switch so a freshly
    // opened conversation still snaps to the newest message.
    val chatScrollState = remember(openWhom) { LazyListState() }
    val chatScrollAnchored = remember(openWhom) { mutableStateOf(false) }
    // Search and New message are drawn beneath the chat they open, Search
    // kept open under it so back returns to the results: held by name for
    // the back handlers below, which let the chat's back come first.
    val searchSection = remember { sections.flag() }
    var searchOpen by searchSection
    // The query a result was opened from is for Search's next draw. Search
    // stays open under that result; closed any other way (back, the
    // bar), the query must not fill a later, unrelated search.
    LaunchedEffect(searchOpen) { if (!searchOpen) io.nisfeb.talon.ui.screens.SearchDraft.query = "" }
    var revealGroupRequest by remember { mutableStateOf<String?>(null) }
    val newDmSection = remember { sections.flag() }
    var newDmOpen by newDmSection
    var viewerImageUrl by remember { mutableStateOf<String?>(null) }
    var viewerImageList by remember {
        mutableStateOf<io.nisfeb.talon.ui.screens.ViewerImageList?>(null)
    }
    var editingProfile by remember { sections.flag() }
    var statusFeedOpen by remember { sections.flag() }
    var mailOpen by remember { sections.flag(initialOpenMail) }
    /** A ship the profile sheet asked us to write to, consumed by the
     *  mail screen when it opens. */
    var mailTo by remember { mutableStateOf<String?>(null) }
    val mailAvailabilityState = mailRepo.availability.collectAsState()
    val mailAvailable =
        mailAvailabilityState.value == io.nisfeb.talon.mail.MailAvailability.PRESENT

    val mailContext = LocalContext.current
    LaunchedEffect(mailRepo) {
        mailRepo.onNewMail = { news ->
            news.forEach {
                // The thread (or the list, for the aggregate) is already
                // on screen — a notification would say what the user is
                // reading. Same suppression chat pushes get.
                val key = "mail:" + it.threadId.ifBlank { "more" }
                if (key in io.nisfeb.talon.notify.ShownConversation.keys) return@forEach
                io.nisfeb.talon.Notifications.showMail(
                    mailContext,
                    it.threadId,
                    it.title,
                    it.body,
                )
            }
        }
    }
    var bookmarksOpen by remember { sections.flag() }
    var locationsOpen by remember { sections.flag() }
    var calendarOpen by remember { sections.flag() }
    /** The menu's Tasks: the calendar's screen, on its task list. */
    var tasksOpen by remember { sections.flag() }
    var calendarPageOpen by remember { mutableStateOf(false) }
    /** The mail thread a tap outside mail asked for. */
    var pendingMailThread by remember { mutableStateOf<String?>(null) }
    /** The home widget asked the assistant to listen as it opens. */
    var assistantListen by remember { mutableStateOf(false) }
    var activityOpen by remember { sections.flag() }
    var contactsOpen by remember { sections.flag() }
    // Curated contact book (%contacts /v1/book) — gates add affordances
    // and backs the Contacts screen.
    val bookContacts by app.repo.bookContacts.collectAsState()
    // AI settings — gates the assistant entry point (see DmListScreen
    // onOpenAssistant below); collected here so a toggle/key change
    // recomposes the gate live.
    val aiState by app.aiSettings.state.collectAsState()
    var homeOpen by remember { sections.flag() }
    var settingsOpen by remember { sections.flag() }
    var settingsStart by remember { mutableStateOf<io.nisfeb.talon.ui.screens.SettingsPage?>(null) }
    // The way back to the card from a request the empty balance failed:
    // Settings on the AI tab, with the top-up sheet already open.
    val openTopUp: () -> Unit = {
        io.nisfeb.talon.ai.AiSettings.pendingTopUp.value = true
        settingsStart = io.nisfeb.talon.ui.screens.SettingsPage.Ai
        settingsOpen = true
    }
    var assistantOpen by remember { sections.flag() }
    var loopsOpen by remember { sections.flag() }
    var sidebarSettingsOpen by remember { sections.flag() }
    var appsOpen by remember { sections.flag() }
    var adminListOpen by remember { sections.flag() }
    var adminGroupFlag by remember { sections.page<String>() }
    var invitesOpen by remember { sections.flag() }
    var actionsOpen by remember { sections.flag() }
    var eveningOpen by remember { sections.flag() }
    /** The thing Orrery opens on, from a leave alert; taken when shown. */
    var orreryItem by remember { mutableStateOf<String?>(null) }
    var returnToEvening by remember { mutableStateOf(false) }
    var openedOrreryFromEvening by remember { mutableStateOf(false) }
    LaunchedEffect(actionsOpen) { if (!actionsOpen) { returnToEvening = false; openedOrreryFromEvening = false } }
    var profileSheetShip by remember { mutableStateOf<String?>(null) }
    /** Login-handoff QR generator. Reachable from the LoginScreen
     *  "Make a Login QR" link (pre-login) and from settings
     *  once a ship is logged in. Full-screen, so a section. */
    var shareLoginQrOpen by remember { sections.flag() }

    // Phase 3 right-pane state — Android phone always renders these as
    // full-screen replaces (no DesktopShell on phone). Tablet landscape
    // gets the wide-pane right-column rendering via App.kt's path; this
    // file is the phone-only entry. groupInfoDrilldown is sub-state of
    // groupInfoOpenFor — both null = pane closed.
    var groupInfoOpenFor by remember { mutableStateOf<String?>(null) }
    var groupInfoDrilldown by remember { mutableStateOf<MediaCategory?>(null) }
    // Re-route on every deep-link delivery from MainActivity. The keys
    // here match every initial* param TalonApp accepts. When any of
    // them flips to a non-null value (notification tap → onNewIntent
    // → MainActivity.consumeIntent → state changes → recompose), this
    // effect picks it up and updates the local navigation state.
    // After applying, we tell MainActivity to clear the source state
    // so re-tapping the same notification (which carries the same
    // param value) re-fires the effect.
    /**
     * Leave whichever section is open.
     *
     * The render below is a `when` over these flags, so it shows the
     * first one that happens to be true rather than the one most
     * recently asked for. Anything that moves between sections has to
     * put the old one down first, or they pile up and the earliest
     * branch wins for ever.
     */
    fun closeSections() {
        // Every section, the group pages too, including any added after
        // this was written.
        sections.closeAll()
        groupInfoOpenFor = null
        groupInfoDrilldown = null
        pendingThreadAnchor = null
        // An open conversation is a thing to put down too. It is not a
        // section, so it survived this and sat behind whatever section
        // was picked -- invisible, but still holding a back handler.
        // The first swipe out of Home spent itself closing that unseen
        // chat and appeared to do nothing at all.
        openWhom = null
        openThread = null
        // A profile or an image is drawn over everything, so a link or
        // a notice opened from one landed under it (as App.kt's leaveAllFor).
        profileSheetShip = null
        viewerImageUrl = null
        viewerImageList = null
    }
    // The ship the open chat and sections were opened on. Only the drawer
    // put them down before a switch: a ring's, call back's or sign-in's
    // notification goes straight to app.switchShip, and adding a ship logs
    // in, so the old ship's chat stayed open on the new one, sent as it,
    // and was saved as its last chat. Put down here for every switch,
    // ahead of the deep link below, which then opens what it came for.
    var navShip by remember { mutableStateOf(loggedInShip) }
    LaunchedEffect(loggedInShip) {
        if (loggedInShip != navShip) {
            if (navShip != null) closeSections()
            navShip = loggedInShip
        }
    }
    inviteShipFromCode?.let { ship ->
        io.nisfeb.talon.ui.InviteToGroupDialog(
            db = app.db, repo = app.repo, ship = ship, shipName = io.nisfeb.talon.ui.shipHandle(ship),
            onDismiss = { inviteShipFromCode = null },
            onMessage = {
                inviteShipFromCode = null
                // Every section, not a list of them: one left out stays on top.
                sections.leave { closeSections(); openWhom = ship }
            },
        )
    }
    // A wish is for the opening it was made for. Left set, the assistant
    // listened again on every later open, unasked; Mail reopened a
    // thread tapped days before, or wrote to the last profile's ship; and
    // Settings started on AI. Cleared however the section is left, since
    // only its own toolbar back used to.
    LaunchedEffect(assistantOpen) { if (!assistantOpen) assistantListen = false }
    LaunchedEffect(mailOpen) {
        if (!mailOpen) {
            pendingMailThread = null
            mailTo = null
        }
    }
    LaunchedEffect(settingsOpen) {
        if (!settingsOpen) {
            settingsStart = null
        }
    }

    // Read once above for a cold start; this is the warm one. A mail
    // notification tapped while the app was already running set the
    // flag and nothing looked at it, so Mail never opened.
    LaunchedEffect(initialOpenMail) {
        if (initialOpenMail) {
            closeSections()
            mailOpen = true
            onDeepLinkConsumed()
        }
    }
    // A tapped orrery notification: straight to what is waiting.
    LaunchedEffect(initialOpenActions) {
        if (initialOpenActions) {
            closeSections()
            actionsOpen = true
            onDeepLinkConsumed()
        }
    }
    // The ship's evening reminder: straight to the review.
    LaunchedEffect(initialOpenEvening) {
        if (initialOpenEvening) {
            closeSections()
            eveningOpen = true
            onDeepLinkConsumed()
        }
    }
    // A tapped calendar reminder: the Calendar, on its occurrence.
    var calendarPushTag by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(initialOpenCalendarTag) {
        if (initialOpenCalendarTag != null) {
            closeSections()
            calendarPushTag = initialOpenCalendarTag
            calendarOpen = true
            onDeepLinkConsumed()
        }
    }
    // Left before its event was found, it is not opened later.
    LaunchedEffect(calendarOpen) { if (!calendarOpen) calendarPushTag = null }
    // A tapped Activity notice, by the target it was recorded with. Nothing
    // here read them, so every notice row on Android opened nothing.
    LaunchedEffect(Unit) {
        io.nisfeb.talon.notify.OpenNoticeRequests.requests.collect { tag ->
            val to = io.nisfeb.talon.notify.noticeLanding(tag) ?: return@collect
            sections.leave {
                closeSections()
                when (to) {
                    is io.nisfeb.talon.notify.NoticeLanding.Calendar -> { calendarPushTag = to.tag; calendarOpen = true }
                    io.nisfeb.talon.notify.NoticeLanding.Actions -> actionsOpen = true
                    io.nisfeb.talon.notify.NoticeLanding.EveningReview -> eveningOpen = true
                    io.nisfeb.talon.notify.NoticeLanding.Loops -> loopsOpen = true
                    io.nisfeb.talon.notify.NoticeLanding.Invites -> invitesOpen = true
                    io.nisfeb.talon.notify.NoticeLanding.Assistant -> assistantOpen = true
                    is io.nisfeb.talon.notify.NoticeLanding.Chat -> openWhom = to.whom
                }
            }
        }
    }
    // A tapped leave alert: Orrery, on the thing to leave for.
    LaunchedEffect(initialOpenOrreryItem) {
        if (initialOpenOrreryItem != null) {
            // The owner has the alert in hand: the trip, armed for it, begins if it has not.
            io.nisfeb.talon.orrery.Trips.start(app)
            closeSections()
            orreryItem = initialOpenOrreryItem
            actionsOpen = true
            onDeepLinkConsumed()
        }
    }
    // New proposals notify; one answered anywhere takes its notification
    // back. Not while Actions is on screen: the list is the news.
    val actionContext = LocalContext.current
    LaunchedEffect(orreryRepo) {
        // Shares with no end still run: said every thirty days.
        orreryRepo.onAlwaysReminder = { ships ->
            io.nisfeb.talon.Notifications.showAction(
                actionContext, "location-always", "Location sharing",
                io.nisfeb.talon.orrery.alwaysReminderText(ships.map { io.nisfeb.talon.ui.shipHandle(it) }),
            )
        }
        orreryRepo.onActions = { raise, clear ->
            clear.forEach {
                io.nisfeb.talon.Notifications.clearAction(actionContext, it)
                noticeRepo.dismiss("orrery:$it")
            }
            raise.forEach {
                // The inbox keeps every proposal; only the notification
                // waits while the list is on screen.
                val key = it.id.ifBlank { "more" }
                noticeRepo.record(
                    "orrery:$key", io.nisfeb.talon.notify.NoticeRepo.DOMAIN_ASSISTANT,
                    "orrery-proposal", it.title, it.body, "orrery:$key",
                )
                if (!actionsOpen) io.nisfeb.talon.Notifications.showAction(actionContext, it.id, it.title, it.body)
            }
        }
    }

    LaunchedEffect(
        initialForShip,
        loggedInShip,
        initialOpenWhom,
        initialScrollMessageId,
        initialOpenThread,
        initialThreadAnchor,
    ) {
        // Go to the ship the notification came for, and stop: switching
        // tears down this ship's database and builds that one's, so
        // nothing below could read the right rows yet. The switch
        // re-keys the tree, this effect runs again with the ships
        // agreeing, and the rest of the deep link happens then.
        //
        // Deliberately not consumed here -- the target has to survive
        // the switch, which is the whole point.
        if (initialForShip != null && initialForShip != loggedInShip) {
            if (app.allShipsFlow.value.contains(initialForShip)) {
                app.switchShip(initialForShip)
            } else {
                // A ship no longer signed in. Opening its whom on this
                // ship is the wrong-ship bug this was added to fix, so
                // the tap lands nowhere rather than somewhere wrong.
                onDeepLinkConsumed()
            }
            return@LaunchedEffect
        }
        var consumed = false
        // A chat-targeted deep-link must clear any modal pane that
        // would render BEFORE the chat in the render-when block —
        // otherwise the user lands on (say) StatusFeed even though
        // openWhom was updated, because StatusFeed's branch matches
        // first. See the render when at "statusFeedOpen ->" et al.
        val chatTargeted = initialOpenWhom != null ||
            initialOpenThread != null ||
            initialScrollMessageId != null
        if (chatTargeted) closeSections()
        if (initialOpenWhom != null) {
            // A group deep link goes to the group screen, not openWhom
            // (which only understands channel nests and DM ships), and a
            // group invite to Invites, the one place it can be accepted.
            if (initialOpenWhom.startsWith("invite:")) {
                invitesOpen = true
            } else if (initialOpenWhom.startsWith("group:")) {
                openGroupFlag = initialOpenWhom.removePrefix("group:")
            } else {
                openWhom = initialOpenWhom
            }
            consumed = true
        }
        if (initialScrollMessageId != null) {
            pendingScrollMessageId = initialScrollMessageId
            consumed = true
        }
        if (initialOpenThread != null) {
            openThread = initialOpenThread
            consumed = true
        }
        if (initialThreadAnchor != null) {
            pendingThreadAnchor = initialThreadAnchor
            consumed = true
        }
        if (consumed) onDeepLinkConsumed()
    }
    // Right-pane state mutators — delegate to RightPaneStateReducer
    // so the mutual-exclusion rules live in one tested place. See
    // App.kt's matching block for the rationale (rc6 audit caught
    // three regressions where inline mutations missed a clear).
    // Translates this file's older naming (openThread /
    // pendingThreadAnchor) into the reducer's canonical fields.
    val rightPaneSnapshot: () -> RightPaneState = {
        RightPaneState(
            openThreadParent = openThread,
            openThreadReplyAnchor = pendingThreadAnchor,
            groupInfoOpenFor = groupInfoOpenFor,
            groupInfoDrilldown = groupInfoDrilldown,
        )
    }
    val applyRightPaneState: (RightPaneState) -> Unit = { next ->
        openThread = next.openThreadParent
        pendingThreadAnchor = next.openThreadReplyAnchor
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
    // Notebook / gallery drill-down state. openWhom picks the channel;
    // these pick the particular post / compose view within it.
    var openNotebookPostId by remember { mutableStateOf<String?>(null) }
    var notebookComposeOpen by remember { mutableStateOf(false) }
    // Edit-mode params for the notebook compose screen. Null unless
    // the user picked "Edit" from a post's overflow menu.
    var notebookEditPostId by remember { mutableStateOf<String?>(null) }
    var notebookEditTitle by remember { mutableStateOf("") }
    var notebookEditImage by remember { mutableStateOf("") }
    var notebookEditBody by remember { mutableStateOf("") }
    var notebookEditSentMs by remember { mutableStateOf(0L) }
    var openGalleryPostId by remember { mutableStateOf<String?>(null) }
    var galleryComposeOpen by remember { mutableStateOf(false) }
    // %notes (v12 Markdown notebooks): which note is open inside a
    // notes/ channel. Null = showing the notebook's folder tree.
    // Keyed on openWhom: note ids are only unique within a notebook, so
    // an id left over from the last one would render a note that doesn't
    // exist here — an endless spinner on a freshly opened notebook.
    var openNoteId by remember(openWhom) { mutableStateOf<Long?>(null) }

    // Per-ship persistent store for the last-open conversation.
    // `remember(app)` keeps the same SharedPreferences-backed instance
    // across recompositions so the read happens once and the same
    // object is reused for all subsequent set() calls.
    val lastOpenChatStore = remember(app) {
        io.nisfeb.talon.notify.AndroidLastOpenChatStore(app)
    }
    val lastOpenChatState by lastOpenChatStore.state.collectAsState()
    // True once the seed has had its chance for the current ship. Guards
    // the mirror effect below so the pre-seed `openWhom == null` at launch
    // doesn't clear the persisted entry before we've restored from it.
    var chatSeeded by remember(loggedInShip) { mutableStateOf(false) }
    // Seed openWhom from persisted store on first composition or ship
    // switch so we restore the user's last chat.
    LaunchedEffect(loggedInShip) {
        // See the matching block in App.kt: these caches belong to the
        // ship that built them.
        io.nisfeb.talon.ui.LastContactMap.forget()
        io.nisfeb.talon.ui.AzimuthNames.reset()
    }
    LaunchedEffect(loggedInShip) {
        if (loggedInShip != null) {
            if (openWhom == null) lastOpenChatState[loggedInShip]?.let { openWhom = it }
            chatSeeded = true
        }
    }
    // Mirror openWhom into the store: persist on open, and CLEAR on
    // back-out (openWhom == null) so closing on the home list reopens to
    // the list rather than forcing the last chat back open.
    LaunchedEffect(openWhom, loggedInShip) {
        val ship = loggedInShip ?: return@LaunchedEffect
        if (!chatSeeded) return@LaunchedEffect
        val whom = openWhom
        if (whom != null) lastOpenChatStore.set(ship, whom)
        else lastOpenChatStore.clear(ship)
    }

    // Single entry point for "open this conversation target" clicks.
    // `group:<flag>` (from citation taps) opens a lightweight
    // GroupHomeScreen — a member sees the channel list, a non-member
    // sees a Join CTA. Other targets route to the usual `openWhom`.
    val openConversation: (String) -> Unit = { target ->
        openConversationAction()
        if (target.startsWith("group:")) {
            openGroupFlag = target.removePrefix("group:")
        } else {
            openWhom = target
        }
    }

    // Pure dispatcher for a share into a chosen conversation. Same
    // logic the picker's onPick uses, hoisted so the
    // `pendingShareTarget` auto-dispatch path (Sharing Shortcut)
    // doesn't have to duplicate it. Caller is responsible for
    // toggling openWhom and calling onShareConsumed afterward.
    // The launches below swallowed failures whole: a share that couldn't
    // read or upload just disappeared. Toast the reason (uploadImage's
    // empty-bytes message names the cloud-photo fix) instead of going mute.
    val shareFailedToast: (Throwable) -> Unit = { t ->
        appScope.launch(kotlinx.coroutines.Dispatchers.Main) {
            android.widget.Toast.makeText(
                context,
                "Share failed: ${t.message ?: "unknown error"}",
                android.widget.Toast.LENGTH_LONG,
            ).show()
        }
    }
    // A direct share's file waits in the chat's composer for Send. Its bytes
    // are read now: the grant to read them came with the share.
    val stageShare: (ShareIntent, String) -> Unit = { share, whom ->
        appScope.launch {
            runCatching {
                val (uri, mime) = when (share) {
                    is ShareIntent.Image -> share.uri to share.mimeType
                    is ShareIntent.File -> share.uri to share.mimeType
                    is ShareIntent.Text -> return@launch
                }
                val isImage = share is ShareIntent.Image
                val resolver = context.contentResolver
                val (name, bytes) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    resolveFileName(resolver, uri, default = if (isImage) "image" else "file") to
                        (resolver.openInputStream(uri)?.use { it.readBytes() } ?: error("cannot read shared bytes"))
                }
                io.nisfeb.talon.ui.SharedAttachments.put(whom, io.nisfeb.talon.ui.PendingAttachment(bytes, mime, name, isImage))
            }.onFailure { shareFailedToast(it) }
        }
    }
    // [direct]: the share sheet named the chat, and any app can do that,
    // so nothing is posted until the owner sends it (shareStep).
    val dispatchShare: (ShareIntent, String, Boolean) -> Unit = dispatch@{ share, whom, direct ->
        when (io.nisfeb.talon.ui.shareStep(whom, share is ShareIntent.Text, direct)) {
            io.nisfeb.talon.ui.ShareStep.Pick -> return@dispatch
            io.nisfeb.talon.ui.ShareStep.Stage -> return@dispatch stageShare(share, whom)
            else -> {}
        }
        // A gallery is not a chat: its posts are gallery essays, and
        // there is no draft box to drop text into. Post directly.
        if (whom.startsWith("heap/")) {
            appScope.launch {
                runCatching {
                    val content = when (share) {
                        is ShareIntent.Text -> {
                            val text = share.text.trim()
                            val url = text.takeIf { Regex("^https?://\\S+$").matches(it) }
                            if (url != null) {
                                val preview = kotlinx.coroutines.withTimeoutOrNull(8_000) {
                                    runCatching { io.nisfeb.talon.urbit.LinkPreviewCache.await(app.ktorHttp, url) }.getOrNull()
                                }
                                buildJsonArray { add(io.nisfeb.talon.urbit.galleryLinkBlock(url, io.nisfeb.talon.urbit.linkMeta(preview))) }
                            } else {
                                buildJsonArray { add(buildJsonObject { put("inline", buildJsonArray { add(JsonPrimitive(text)) }) }) }
                            }
                        }
                        is ShareIntent.Image, is ShareIntent.File -> {
                            val resolver = context.contentResolver
                            val uri = (share as? ShareIntent.Image)?.uri ?: (share as ShareIntent.File).uri
                            val mime = (share as? ShareIntent.Image)?.mimeType ?: (share as ShareIntent.File).mimeType
                            val name = resolveFileName(resolver, uri, default = "image")
                            val bytes = resolver.openInputStream(uri)?.use { it.readBytes() }
                                ?: error("cannot read shared bytes")
                            val dims = io.nisfeb.talon.util.decodeImageDimensions(bytes) ?: error("not an image")
                            val hosted = app.repo.uploadImage(bytes = bytes, contentType = mime, fileName = name)
                            buildJsonArray {
                                add(buildJsonObject {
                                    put("block", buildJsonObject {
                                        put("image", buildJsonObject {
                                            put("src", hosted)
                                            put("width", dims.first)
                                            put("height", dims.second)
                                            put("alt", name)
                                        })
                                    })
                                })
                            }
                        }
                    }
                    app.repo.sendGalleryPost(whom, content)
                }.onFailure { shareFailedToast(it) }
            }
        } else when (share) {
            is ShareIntent.Text -> {
                val existing = app.drafts.load(whom)
                val merged = if (existing.isBlank()) share.text
                    else "${existing.trimEnd()}\n\n${share.text}"
                app.drafts.save(whom, merged)
            }
            is ShareIntent.Image -> {
                appScope.launch {
                    runCatching {
                        val resolver = context.contentResolver
                        val name = resolveFileName(resolver, share.uri, default = "image")
                        val bytes = resolver.openInputStream(share.uri)
                            ?.use { it.readBytes() }
                            ?: error("cannot read shared image bytes")
                        val hostedUrl = app.repo.uploadImage(
                            bytes = bytes,
                            contentType = share.mimeType,
                            fileName = name,
                        )
                        app.repo.sendImage(
                            whom = whom,
                            src = hostedUrl,
                            width = 0,
                            height = 0,
                            alt = name,
                        )
                    }.onFailure { shareFailedToast(it) }
                }
            }
            is ShareIntent.File -> {
                appScope.launch {
                    runCatching {
                        val resolver = context.contentResolver
                        val name = resolveFileName(resolver, share.uri, default = "file")
                        val bytes = resolver.openInputStream(share.uri)
                            ?.use { it.readBytes() }
                            ?: error("cannot read shared file bytes")
                        val hostedUrl = app.repo.uploadImage(
                            bytes = bytes,
                            contentType = share.mimeType,
                            fileName = name,
                        )
                        app.repo.send(whom, fileLink(name, hostedUrl))
                    }.onFailure { shareFailedToast(it) }
                }
            }
        }
    }

    // A share arriving puts the sections down: the picker is drawn
    // beneath them, so with one open it was hidden, and Back threw the
    // share away. A chat stays; the picker is drawn over it and its Back
    // comes back to it. On the Sharing Shortcut path the share sheet named
    // the channel, so that conversation opens without the in-app picker,
    // the share waiting in its composer. A gallery has none: the picker.
    LaunchedEffect(pendingShare, pendingShareTarget) {
        val share = pendingShare ?: return@LaunchedEffect
        val target = pendingShareTarget
        if (!target.isNullOrBlank() &&
            io.nisfeb.talon.ui.shareStep(target, share is ShareIntent.Text, direct = true) != io.nisfeb.talon.ui.ShareStep.Pick
        ) {
            dispatchShare(share, target, true)
            sections.leave { closeSections(); openWhom = target }
            onShareConsumed()
        } else {
            sections.leave { sections.closeAll() }
        }
    }

    // TalonApplication.onCreate restores the previously-active ship
    // into the ship-scoped fields (db, repo, session) and seeds
    // activeShipFlow — our collector above syncs that into
    // loggedInShip, so no extra restore pass is needed here.

    // Talon stays running in the background only while no push reaches
    // this phone for the ship (keepAliveNeeded), and only then asks to run
    // unrestricted. Again whenever the relay settings change: the move to
    // the ship finishing turns it off, "Use the relay" before registering
    // turns it back on.
    var keepAlive by remember { mutableStateOf(true) }
    // No push reaches this phone for the ship, mail aside: calls ring only
    // while Talon is open, and Settings says so.
    var noPush by remember { mutableStateOf(false) }
    // Quiet hours carry this clock's minutes from UTC, for the ship.
    LaunchedEffect(Unit) { io.nisfeb.talon.ui.keepQuietClock(app.uiSettings) }
    val keepAliveLifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current
    LaunchedEffect(loggedInShip) {
        // No ship left signed in: nothing to keep the stream for.
        val ship = loggedInShip ?: run {
            TalonSyncService.stop(context)
            io.nisfeb.talon.CatchUpWorker.cancel(context)
            return@LaunchedEffect
        }
        kotlinx.coroutines.flow.merge(
            kotlinx.coroutines.flow.flowOf(Unit),
            app.relaySettings.changes,
            // The push app gave a new endpoint, or unregistered Talon.
            io.nisfeb.talon.notify.TalonMessagingReceiver.endpointFlow(context).map { },
            // Mail notifies only from the running app.
            snapshotFlow { mailAvailabilityState.value }.map { },
            // The ship's trunk stopped answering after the move.
            io.nisfeb.talon.notify.ShipPushHealth.broken.map { },
            // Back in front: a start Android refused from the background
            // (Talon behind, a setting changed) is tried again here.
            keepAliveLifecycle.lifecycle.currentStateFlow
                .filter { it.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED) }.map { },
        ).collect {
            // An endpoint with no distributor left to deliver to is none:
            // uninstalling it sends Talon no word.
            val endpoint = io.nisfeb.talon.notify.TalonMessagingReceiver.cachedEndpoint(context)?.takeIf {
                runCatching { org.unifiedpush.android.connector.UnifiedPush.getDistributors(context).isNotEmpty() }.getOrDefault(true)
            }
            noPush = io.nisfeb.talon.notify.keepAliveNeeded(
                app.relaySettings, ship, endpoint,
                shipPushBroken = ship in io.nisfeb.talon.notify.ShipPushHealth.broken.value,
            )
            keepAlive = noPush || mailAvailabilityState.value == io.nisfeb.talon.mail.MailAvailability.PRESENT
            if (keepAlive) {
                runCatching { TalonSyncService.start(context) }
            } else {
                TalonSyncService.stop(context)
            }
            // The backstop worker is for the stream alone, not for mail.
            runCatching { io.nisfeb.talon.CatchUpWorker.follow(app) }
        }
    }
    // Mail polls only while this screen lives (mailRepo, on its scope).
    // Gone, a service kept for mail alone kept the process for nothing:
    // decided again without mail, only the stream may keep it.
    DisposableEffect(Unit) {
        onDispose { if (!TalonSyncService.streamNeeded(app)) TalonSyncService.stop(context) }
    }
    LaunchedEffect(loggedInShip) {
        if (loggedInShip != null) {
            app.repo.start(app.session)
            app.shortcuts.start()
        }
    }
    // The smart-search index follows the switch, mid-session too: on, a
    // pass runs (a no-op if one is running); off, the pass stops, and the
    // model and CPU are left alone.
    LaunchedEffect(loggedInShip, aiState.smartFeaturesEnabled) {
        if (loggedInShip == null) return@LaunchedEffect
        if (aiState.smartFeaturesEnabled) app.embeddingIndexer.start() else app.embeddingIndexer.stop()
    }

    // Keep the shared ship-profile cache in sync with the active
    // ship's self-contact nickname. Fires whenever %contacts pushes a
    // new value through the contactMap flow.
    val me = loggedInShip
    androidx.compose.runtime.LaunchedEffect(me, contactMap) {
        if (me != null) {
            app.shipProfiles.setNickname(me, contactMap.nickname(me))
        }
    }

    // The message, DM-request and invite notifications are set on each
    // ship's repo in TalonApplication (listenForAlerts), for the process's
    // life: set here, they went with the screen.

    // Foreground catch-up: when the app returns to the front, force a
    // fresh SSE reconnect (the channel may have been quietly killed by
    // doze while we were away). forceReconnect cancels the current
    // session; the loop in runSessionLoop opens a new channel and
    // calls bootstrap + bootstrapActivity, so any messages that
    // landed while we were gone show up immediately.
    //
    // We used to also call catchUp() alongside this, but it raced
    // against the new session's bootstrap — same scries, same channel
    // host — and reliably lost to the 30s RPC timeout, polluting
    // logcat with `catchUp bootstrap failed: IOException: Canceled`
    // on every foreground entry. forceReconnect alone covers the gap.
    // Keyed on the repos: they are the session's, made again on every ship
    // switch and login. Under Unit the observer kept the first ship's, so
    // the new ones were never told the app went behind (their polls ran on
    // in the background) or came back.
    DisposableEffect(mailRepo, calendarRepo, orreryRepo) {
        val lifecycle = ProcessLifecycleOwner.get().lifecycle
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> {
                    // Foreground: a chat left open now counts as actively
                    // viewed again (gates auto-mark-read in the repo).
                    app.repo.setForeground(true)
                    // The service keeps the socket up: reconnect only if it went quiet.
                    app.repo.reconnectIfStale()
                    // Coming back is one of the four things that makes the
                    // mailbox ask again; a ten-minute timer alone cannot
                    // cover the moment somebody actually looks at it.
                    mailRepo.setForeground(true)
                    calendarRepo.setForeground(true)
                    orreryRepo.setForeground(true)
                    // The next assistant reads the owner's skills again.
                    io.nisfeb.talon.ai.LatticeKeys.refreshSkills()
                }
                // Background: stop treating the open chat as read so DMs
                // arriving while away still badge + notify.
                Lifecycle.Event.ON_STOP -> {
                    app.repo.setForeground(false)
                    mailRepo.setForeground(false)
                    calendarRepo.setForeground(false)
                    orreryRepo.setForeground(false)
                }
                else -> {}
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    // Dismiss any lingering notification for the conversation we just opened.
    LaunchedEffect(openWhom) {
        openWhom?.let { Notifications.cancelAllForChat(context, it, forShip = loggedInShip) }
    }
    // The chat open here is on screen however it is drawn, for the alerts
    // TalonApplication decides by ShownConversation: on a phone its thread
    // or a post replaces the chat screen, which alone said so.
    openWhom?.let { io.nisfeb.talon.notify.ClearNotificationsWhileShown(it) }

    // Screens handle their own window insets via Modifier.windowInsetsPadding
    // so that composers can push up with the IME while everything else stays
    // under the status bar.
    val calendarLauncher = remember(context) {
        CalendarLauncher { startMs, endMs, title ->
            // Pop the system "create event" sheet pre-filled. Falls
            // through to a generic chooser if no calendar app handles
            // ACTION_INSERT.
            val intent = android.content.Intent(android.content.Intent.ACTION_INSERT)
                .setData(android.provider.CalendarContract.Events.CONTENT_URI)
                .putExtra(android.provider.CalendarContract.EXTRA_EVENT_BEGIN_TIME, startMs)
                .putExtra(android.provider.CalendarContract.EXTRA_EVENT_END_TIME, endMs)
                .putExtra(android.provider.CalendarContract.Events.TITLE, title)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(intent) }
        }
    }
    val mapsLauncher = remember(context) {
        MapsLauncher { lat, lng ->
            // geo:lat,lng?q=lat,lng — handled by Google Maps / OsmAnd
            // / etc. directly. Falls through to the chooser if no
            // maps app handles geo://.
            val uri = android.net.Uri.parse(
                "geo:%.5f,%.5f?q=%.5f,%.5f".format(lat, lng, lat, lng),
            )
            val intent = android.content.Intent(android.content.Intent.ACTION_VIEW, uri)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(intent) }
        }
    }
    // urb:// links: check lattice is installed on our ship, offer to
    // install it (from ~ricsul-bilwyt) if not, then open the webview
    // popover. The host emits its own dialog/sheet overlays.
    val platformUriHandler = androidx.compose.ui.platform.LocalUriHandler.current
    val urbLinkHandler = io.nisfeb.talon.ui.rememberUrbLinkHandler(
        http = app.ktorHttp,
        shipUrl = { app.sessionStore.active()?.shipUrl },
        cookie = {
            app.sessionStore.active()?.let { "${it.cookieName}=${it.cookieValue}" }
        },
        poke = { a, mark, body ->
            runCatching { app.repo.pokeRaw(a, mark, body) }.isSuccess
        },
    )
    val stickerRepo = remember(loggedInShip, app.db, app.repo, app.settingsSync, app.uiSettings, app.relaySettings) {
        io.nisfeb.talon.urbit.StickerRepo(
            db = app.db,
            http = app.ktorHttp,
            chatRepo = app.repo,
            settingsSync = app.settingsSync,
            relayEndpoint = { app.relaySettings.endpoint.value },
            telegramBotToken = { app.uiSettings.telegramBotToken.value },
            scope = app.repo.pushScope,
        )
    }
    val syncedStickerPacks by stickerRepo.packs.collectAsState(initial = emptyList())
    LaunchedEffect(stickerRepo, syncedStickerPacks) {
        if (syncedStickerPacks.any { it.hydratedManifestUrl != it.manifestUrl }) {
            runCatching { stickerRepo.syncMissingManifests() }
        }
    }
    var stickerSheet by remember { mutableStateOf<io.nisfeb.talon.ui.StickerSheetTarget?>(null) }
    val urbAwareUriHandler = remember(platformUriHandler, urbLinkHandler) {
        io.nisfeb.talon.ui.UrbAwareUriHandler(
            delegate = platformUriHandler,
            // A talon:// address lands on its message or mail thread.
            onTalon = { uri ->
                when (val link = io.nisfeb.talon.urbit.TalonLink.parse(uri)) {
                    // Every section down, not a list of five: a chat link
                    // in a loop's output opened behind Loops.
                    is io.nisfeb.talon.urbit.TalonLink.Chat -> {
                        sections.leave {
                            closeSections()
                            openWhom = link.whom
                        }
                        true
                    }
                    is io.nisfeb.talon.urbit.TalonLink.Message -> {
                        sections.leave {
                            closeSections()
                            openWhom = link.whom
                            if (link.parentId != null) { pendingThreadAnchor = link.id; openThread = link.parentId }
                            else pendingScrollMessageId = link.id
                        }
                        true
                    }
                    is io.nisfeb.talon.urbit.TalonLink.Mail -> {
                        // Mail is drawn over the chat, which waits under it.
                        sections.leave { sections.closeAll(); pendingMailThread = link.threadId; mailOpen = true }
                        true
                    }
                    is io.nisfeb.talon.urbit.TalonLink.Group -> {
                        sections.leave { closeSections(); openGroupFlag = link.flag }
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
                        // Same as the desktop shell: an unrecognized
                        // talon link is logged, not handed to the OS.
                        io.nisfeb.talon.util.Log.w("TalonApp", "unrecognized talon link: $uri", null)
                        true
                    }
                }
            },
            onUrb = urbLinkHandler,
        )
    }
    // Keyed on the ship, so the cards kept are the ship's own database's.
    val urbFetcher: (String) -> kotlinx.coroutines.flow.Flow<io.nisfeb.talon.urbit.UrbUnfurlCache.Unfurl> =
        remember(app, loggedInShip) {
            { urbUrl ->
                val active = app.sessionStore.active()
                val s = active?.shipUrl
                val c = active?.let { "${it.cookieName}=${it.cookieValue}" }
                if (s == null || c == null) kotlinx.coroutines.flow.emptyFlow()
                else io.nisfeb.talon.urbit.UrbUnfurlCache.cards(app.ktorHttp, s, c, urbUrl, app.db.urbUnfurls())
            }
        }
    // Keyed on the ship: the database and repo are rebuilt on a switch,
    // and a resolver remembered on the app alone kept the old ones.
    val citeResolver = remember(loggedInShip, app.db, app.repo) {
        io.nisfeb.talon.ui.TalonCiteResolver(app.db, app.repo)
    }
    // A cite of a post in a channel this ship is not in, open on its own.
    var outsideCite by remember { mutableStateOf<io.nisfeb.talon.urbit.StoryPart.Citation?>(null) }
    val openCitation: (io.nisfeb.talon.urbit.StoryPart.Citation) -> Unit =
        remember(citeResolver) {
            { cite ->
                appScope.launch {
                    val jump = io.nisfeb.talon.ui.resolveCiteJump(cite, citeResolver) {
                        runCatching { app.db.groups().channelGroupFor(it)?.groupFlag }.getOrNull()
                    }
                    when (jump) {
                        is io.nisfeb.talon.ui.CiteJump.Group -> {
                            // Open the group's own page like a group link
                            // does (channels for a member, a Join CTA for a
                            // non-member). The old reveal did nothing for a
                            // group you have not joined, so the tap went
                            // nowhere.
                            sections.leave { closeSections(); openGroupFlag = jump.flag }
                        }
                        // A reference in a section (a loop's output, the
                        // assistant's answer) lands in front of it.
                        is io.nisfeb.talon.ui.CiteJump.Message -> sections.leave {
                            closeSections()
                            jump.groupFlag?.let { revealGroupRequest = it }
                            pendingScrollMessageId = jump.messageId
                            openWhom = jump.whom
                        }
                        is io.nisfeb.talon.ui.CiteJump.Reply -> sections.leave {
                            closeSections()
                            jump.groupFlag?.let { revealGroupRequest = it }
                            openWhom = jump.whom
                            pendingThreadAnchor = jump.replyId
                            openThread = jump.parentId
                        }
                        is io.nisfeb.talon.ui.CiteJump.Outside -> outsideCite = jump.cite
                        null -> Unit
                    }
                }
                Unit
            }
        }
    // Root contact map so a quoted post's author resolves to the same
    // nickname / mnemonym the rest of the app shows, not the bare @p.
    val citeContacts by io.nisfeb.talon.ui.rememberContactMap(app.db)
    val citeDisplayName: (String) -> String = remember(citeContacts) {
        { ship -> citeContacts.displayName(ship) }
    }
    // Call from a profile: where this ship has %trunk, as App.kt.
    val trunkWire by remember(callController) {
        callController?.wire ?: kotlinx.coroutines.flow.MutableStateFlow(0)
    }.collectAsState()
    val callTarget: ((String) -> Unit)? = remember(callController, trunkWire > 0) {
        if (callController != null && trunkWire > 0) { peer: String -> callController.placeCall(peer) } else null
    }
    val openAssistantForVoice: () -> Unit = {
        sections.leave {
            closeSections()
            assistantOpen = true
        }
    }
    val hostVoice = rememberHostVoice(
        assistantSession = assistantSession,
        uiSettings = app.uiSettings,
        onNeedDesk = openAssistantForVoice,
    )
    val voiceController = hostVoice.controller
    val voiceRunning = hostVoice.running
    LaunchedEffect(app) {
        io.nisfeb.talon.ui.BuiltInSpeech.forContext(app).warm()
    }
    val cometDomes = remember(app.session, app.db) {
        io.nisfeb.talon.ui.Mnemonym.resetGroundwire()
        app.session.baseUrl?.takeIf { it.isNotBlank() }?.let {
            CometDomes(app.session.http, it, app.db, selfShip = app.session.shipName)
        }
    }
    DisposableEffect(cometDomes) {
        onDispose { cometDomes?.close() }
    }
    val existingFriendInviteService = io.nisfeb.talon.ui.LocalFriendInviteService.current
    val ownedFriendInviteClient = remember(existingFriendInviteService, app.ktorHttp, loggedInShip) {
        if (existingFriendInviteService !== io.nisfeb.talon.ui.NoopFriendInviteService) {
            null
        } else {
            io.nisfeb.talon.ui.InfinitumSmsInviteClient(
                http = app.ktorHttp,
                sessionStore = io.nisfeb.talon.ui.SecureInfinitumPortalSessionStore(ship = loggedInShip),
            )
        }
    }
    DisposableEffect(ownedFriendInviteClient) {
        onDispose { ownedFriendInviteClient?.close() }
    }
    val friendInviteService = ownedFriendInviteClient ?: existingFriendInviteService
    val codeRunner = remember(app.session, app.repo, loggedInShip) { loggedInShip?.let { CodeRunner(app.session, it, app.repo.pushScope) } }
    androidx.compose.runtime.CompositionLocalProvider(
        LocalCodeRunner provides codeRunner,
        io.nisfeb.talon.ui.LocalFriendInviteService provides friendInviteService,
        io.nisfeb.talon.ui.LocalSentInvites provides remember(app.drafts, loggedInShip) { io.nisfeb.talon.ui.DraftSentInvites(app.drafts) },
        LocalDictation provides hostVoice.dictation,
        LocalSpeech provides hostVoice.speech,
        io.nisfeb.talon.ui.LocalVoiceSpeed provides hostVoice.voiceSpeed,
        LocalVoiceController provides voiceController,
        // The density setting and the font scale, as App.kt provides them.
        *io.nisfeb.talon.ui.chatDensityLocals(app.uiSettings),
        io.nisfeb.talon.ui.LocalFontRepo provides io.nisfeb.talon.ui.rememberFontRepo(
            app.uiSettings, app.ktorHttp,
            shipUrl = { app.sessionStore.active()?.shipUrl },
            cookie = { app.sessionStore.active()?.let { "${it.cookieName}=${it.cookieValue}" } },
            scope = app.repo.pushScope,
        ),
        // Null until the nexus answers, so nothing offers mail on a ship
        // that has none.
        // Mail lives in the same desk as the link handler's app, so the
        // install is one thing offered from two places.
        io.nisfeb.talon.mail.LocalGrubberyInstall provides
            io.nisfeb.talon.urbit.LatticeInstall.grubbery(
                app.ktorHttp,
                { app.sessionStore.active()?.shipUrl },
                cookie = { app.sessionStore.active()?.let { "${it.cookieName}=${it.cookieValue}" } },
            ) { a, mark, body -> runCatching { app.repo.pokeRaw(a, mark, body) }.isSuccess },
        LocalCometDomes provides cometDomes,
        LocalOpenProfile provides { ship: String -> profileSheetShip = ship },
        // Live location rides orrery: none where the ship has none, or Orrery is off.
        io.nisfeb.talon.orrery.LocalLiveLocation provides orreryRepo.live.takeIf { orreryRepo.availability.collectAsState().value == io.nisfeb.talon.orrery.OrreryAvailability.PRESENT },
        LocalCallTo provides callTarget,
        LocalFetchProfile provides remember(app.repo) { { ship: String -> app.repo.meetIfUnknown(ship); Unit } },
        LocalShipBlocking provides remember(app.repo) { shipBlocking(app.repo) },
        LocalUiSettings provides app.uiSettings,
        io.nisfeb.talon.mail.LocalMailTo provides
            if (mailAvailable) {
                { peer: String ->
                    statusFeedOpen = false
                    mailTo = peer
                    mailOpen = true
                }
            } else null,
        // Bind the real ExoPlayer-backed inline players for chat
        // messages. Without this, StoryRenderer falls back to a
        // tap-to-open-in-browser pill — the desktop default.
        LocalInlineMediaPlayer provides { url, kind ->
            when (kind) {
                MediaKind.AUDIO -> InlineAudioPlayer(url = url)
                MediaKind.VIDEO -> InlineVideoPlayer(url = url)
            }
        },
        io.nisfeb.talon.notify.LocalNotificationClearer provides remember(context, loggedInShip) { { key: String -> Notifications.cancelAllForChat(context, key, forShip = loggedInShip) } },
        io.nisfeb.talon.calendar.LocalCalendarRepo provides calendarRepo,
        LocalCalendarLauncher provides calendarLauncher,
        LocalMapsLauncher provides mapsLauncher,
        io.nisfeb.talon.ui.LocalUrbLinkHandler provides urbLinkHandler,
        io.nisfeb.talon.ui.LocalUrbFetcher provides urbFetcher,
        io.nisfeb.talon.ui.LocalShipUrl provides app.sessionStore.active()?.shipUrl,
        io.nisfeb.talon.ui.LocalShipCookie provides
            app.sessionStore.active()?.let { "${it.cookieName}=${it.cookieValue}" },
        // Route urb:// opened via Compose link handling (statuses, bios)
        // to Lattice. Also avoids an ActivityNotFoundException crash for
        // users without Lattice — they get the install prompt instead.
        androidx.compose.ui.platform.LocalUriHandler provides urbAwareUriHandler,
        io.nisfeb.talon.ui.LocalCiteResolver provides citeResolver,
        io.nisfeb.talon.ui.LocalCitationOpen provides openCitation,
        io.nisfeb.talon.ui.LocalDisplayName provides citeDisplayName,
        io.nisfeb.talon.urbit.LocalStickerRepo provides stickerRepo,
        io.nisfeb.talon.ui.LocalStickerTap provides remember {
            { part -> stickerSheet = io.nisfeb.talon.ui.StickerSheetTarget.FromSticker(part) }
        },
        io.nisfeb.talon.ui.LocalStickerSheetOpener provides remember {
            { target -> stickerSheet = target }
        },
    ) {
    io.nisfeb.talon.ui.ShareBackOffer()
    codeRunner?.let { RunCodeDialog(it) }
    io.nisfeb.talon.ui.StickerModalHost(
        target = stickerSheet,
        stickerRepo = stickerRepo,
        chatRepo = app.repo,
        db = app.db,
        onNavigate = { stickerSheet = it },
    )
    outsideCite?.let { cite ->
        io.nisfeb.talon.ui.ReferencedPostDialog(
            cite = cite,
            resolver = citeResolver,
            // The group's own page, with its Join for a non-member, as a group reference opens.
            onOpenGroup = { flag -> outsideCite = null; sections.leave { closeSections(); openGroupFlag = flag } },
            onDismiss = { outsideCite = null },
        )
    }
    // The floating 1:1 strip sits ABOVE the screen content, in a column,
    // the way App.kt lays out its root slot. Emitted beside the Scaffold
    // it was drawn first and covered, so a live call showed no bar until
    // the chat slot rendered its inline one.
    val rootCallUi = callController?.state?.collectAsState()?.value
    val voiceFloats = voiceRunning && !assistantOpen
    val rootCallFloats = partyFloats || voiceFloats || (
        !inlineCallUiShown.value &&
            (rootCallUi is io.nisfeb.talon.call.CallUiState.Active ||
                rootCallUi is io.nisfeb.talon.call.CallUiState.Ended)
        )
    // Painted so the status-bar band above a floating call bar shows the
    // theme's background, not the window's.
    androidx.compose.foundation.layout.Column(
        Modifier.fillMaxSize().background(androidx.compose.material3.MaterialTheme.colorScheme.background),
    ) {
    androidx.compose.foundation.layout.Column(
        Modifier.fillMaxWidth().then(
            if (rootCallFloats) Modifier.windowInsetsPadding(WindowInsets.statusBars) else Modifier,
        ),
    ) {
    callController?.let {
        io.nisfeb.talon.ui.CallOverlay(
            it,
            nameFor = { ship -> contactMap.displayName(ship) },
            audioDevices = androidAudioDevices,
            // With the chat slot on screen the strip renders under its
            // header, beside the party-line bar. Floating it as well
            // would put the same call in two places.
            stripShownInline = inlineCallUiShown.value,
            http = app.ktorHttp,
            aiConfig = app.aiSettings.state.value,
            // A tap on someone in the call opens a DM with them.
            onMessage = { who -> sections.leave { closeSections(); openWhom = who } },
        )
    }
    if (partyFloats) {
        partyLine?.let { line ->
            io.nisfeb.talon.ui.PartyLineBar(
                line,
                nameFor = { ship -> contactMap.displayName(ship) },
                audioDevices = androidAudioDevices,
                // Failed is sticky; floated with no chat slot to
                // return to, this is its only way off the screen.
                onDismiss = { line.dismissFailure() },
                selfShip = loggedInShip.orEmpty(),
                onMessage = { who -> sections.leave { closeSections(); openWhom = who } },
                // No onModerate here: this floating fallback doesn't
                // know which room the line belongs to (that lives
                // with the chat slot). SFU-side moderation still
                // works; it just isn't persisted on the host ship
                // from here.
            )
        }
    }
    if (voiceFloats && voiceController != null) {
        ActiveVoiceBar(
            controller = voiceController,
            onOpenAssistant = openAssistantForVoice,
        )
    }
    }
    androidx.compose.foundation.layout.Box(
        Modifier.weight(1f).fillMaxWidth().then(
            if (rootCallFloats) Modifier.consumeWindowInsets(WindowInsets.statusBars) else Modifier,
        ),
    ) {
    Scaffold(contentWindowInsets = WindowInsets(0, 0, 0, 0)) { _ ->
        val mod = Modifier.fillMaxSize()

        // Android back: unwind the nav stack. OnBackPressedDispatcher
        // dispatches in REVERSE registration order — last-registered
        // wins — so deeper leaves go LATER below. The image viewer
        // overlays everything else (you can open it from a chat, which
        // means both `viewerImageUrl` and `openWhom` are non-null at
        // the same time), so its handler is registered last.
        // Every section, the newest first, by the registry that knows them
        // all, with no handler of its own for any: one each outranked the
        // newest (Contacts, then Mail from a profile: back closed the
        // Contacts hidden under Mail).
        PlatformBackHandler(enabled = sections.anyOpen) { sections.closeLast() }
        // The sections are drawn over the chat and all that goes with it,
        // whose handlers come later and so would win: they wait while one
        // is up, or a section opened from a chat took two backs and lost
        // the chat. Search and New message are drawn under the chat they
        // open, so the chat's back still comes before theirs.
        val sectionOnTop = sections.anyOpenExcept(searchSection, newDmSection)
        // See App.kt: post / compose state is per channel, and a deep
        // link's anchor names the post to open in a gallery or notebook.
        LaunchedEffect(openWhom) {
            openGalleryPostId = null
            galleryComposeOpen = false
            openNotebookPostId = null
            notebookComposeOpen = false
            notebookEditPostId = null
        }
        LaunchedEffect(openWhom, pendingScrollMessageId) {
            val anchor = pendingScrollMessageId ?: return@LaunchedEffect
            when {
                openWhom?.startsWith("heap/") == true -> {
                    openGalleryPostId = anchor
                    pendingScrollMessageId = null
                }
                openWhom?.startsWith("diary/") == true -> {
                    openNotebookPostId = anchor
                    pendingScrollMessageId = null
                }
            }
        }
        PlatformBackHandler(enabled = openThread != null && !sectionOnTop) { openThread = null }
        PlatformBackHandler(enabled = openThread == null && openWhom != null && !sectionOnTop) { openWhom = null }
        // After the chat handler, as in App.kt: a notebook or gallery post
        // is drawn over its channel, and its compose over the post, and
        // the later registration wins. Before the chat's, back from a post
        // closed the whole channel.
        PlatformBackHandler(enabled = openNotebookPostId != null && !notebookComposeOpen && !sectionOnTop) { openNotebookPostId = null }
        PlatformBackHandler(enabled = notebookComposeOpen && !sectionOnTop) {
            notebookComposeOpen = false
            notebookEditPostId = null
        }
        PlatformBackHandler(enabled = openGalleryPostId != null && !galleryComposeOpen && !sectionOnTop) { openGalleryPostId = null }
        PlatformBackHandler(enabled = galleryComposeOpen && !sectionOnTop) { galleryComposeOpen = false }
        // After the chat handler: an open note is *inside* a notes/
        // channel, so both are enabled and the later registration has to
        // be this one or back would close the whole notebook.
        PlatformBackHandler(enabled = openNoteId != null && !sectionOnTop) { openNoteId = null }
        // Group info and its media lists are drawn over the chat and its
        // note, so their back comes after them and wins. Before them, back
        // over Info closed the chat hidden under it, and the next back
        // went two levels up (sneagan, 2026-10-29). A media list's back
        // returns to Info; the two are never both enabled.
        PlatformBackHandler(enabled = groupInfoDrilldown != null && !sectionOnTop) {
            closeDrilldownAction()
        }
        PlatformBackHandler(enabled = groupInfoOpenFor != null && groupInfoDrilldown == null && !sectionOnTop) {
            closeRightPaneAction()
        }
        // The share picker is drawn over the chat: its back, after the
        // chat's, cancels the share and leaves the chat where it was.
        PlatformBackHandler(enabled = pendingShare != null && !sectionOnTop) { onShareConsumed() }
        // Registered last so it wins over the chat handler when an
        // image is opened from inside a chat.
        PlatformBackHandler(enabled = viewerImageList != null) { viewerImageList = null }
        PlatformBackHandler(enabled = viewerImageUrl != null && viewerImageList == null) {
            viewerImageUrl = null
        }

        // Trace every screen swap so we can correlate logcat with
        // visual artifacts. Names the branch the when-block will
        // pick this composition; TODO drop after the
        // overlap/black-screen bug is reproduced.
        val screenTag = when {
            addingAnotherShip -> "AddShipLogin"
            loggedInShip == null -> "Login"
            viewerImageUrl != null -> "ImageViewer"
            editingProfile -> "ProfileEdit"
            statusFeedOpen -> "StatusFeed"
            mailOpen -> "Mail"
            bookmarksOpen -> "Bookmarks"
            locationsOpen -> "Locations"
            calendarOpen -> "Calendar"
            tasksOpen -> "Tasks"
            activityOpen -> "Activity"
            groupInfoDrilldown != null -> "MediaList"
            groupInfoOpenFor != null -> "GroupInfo"
            homeOpen -> "Home"
            adminGroupFlag != null -> "GroupAdmin($adminGroupFlag)"
            adminListOpen -> "AdminList"
            invitesOpen -> "Invites"
            actionsOpen -> "Orrery"
            openGroupFlag != null -> "GroupHome($openGroupFlag)"
            sidebarSettingsOpen -> "SidebarSettings"
            appsOpen -> "Apps"
            assistantOpen -> "Assistant"
            loopsOpen -> "Loops"
            settingsOpen -> "Settings"
            pendingShare != null -> "ShareTarget"
            openThread != null && openWhom != null -> "Thread($openWhom/$openThread)"
            openWhom != null && openWhom!!.startsWith("diary/") -> "Diary($openWhom)"
            openWhom != null && openWhom!!.startsWith("heap/") -> "Gallery($openWhom)"
            openWhom != null -> "DmChat($openWhom)"
            searchOpen -> "Search"
            newDmOpen -> "NewDm"
            else -> "DmList"
        }
        androidx.compose.runtime.LaunchedEffect(screenTag) {
            android.util.Log.i("TalonNav", "render → $screenTag")
        }

        // Key the logged-in tree on the active ship so switching
        // resets every remember / collectAsState. Otherwise consumers
        // still hold flows from the previous ship's DB and show its
        // data even after `app.db` has been rebuilt.
        androidx.compose.runtime.key(loggedInShip) {
        // Ship-switcher drawer hoisted to TalonApp.kt level (mirroring
        // App.kt's lift in 0.10.0-rc3) so the drawer's parent is the
        // whole window. The previous home for this drawer was inside
        // DmListScreen — fine for Android phones where there's no rail,
        // but on Android tablet landscape (which uses DesktopShell's
        // wide-pane layout) the drawer's closed-state -drawer_width
        // translation overflowed the list pane and leaked over the
        // rail. Lifting here makes Android consistent with desktop.
        val drawerScope = rememberCoroutineScope()
        val drawerState = androidx.compose.material3.rememberDrawerState(
            initialValue = androidx.compose.material3.DrawerValue.Closed,
        )
        val shipNicknamesMap = app.shipProfiles.nicknames.collectAsState().value
        val railOrder by app.uiSettings.railItemOrder.collectAsState()
        val railVisible by app.uiSettings.railVisibility.collectAsState()
        val barTabs by app.uiSettings.barTabs.collectAsState()
        val menuBadges = io.nisfeb.talon.ui.rememberMenuBadges(
            db = app.db, repo = app.repo, ship = loggedInShip, menuSeen = app.menuSeen,
            mail = mailRepo.inboxUnreadBadge, shares = calendarRepo.shares,
            assistantNews = assistantSession.news, actions = orreryActions,
        )
        val canOpen: (RailItem) -> Boolean = { it != RailItem.Assistant || isAssistantSupported }
        val mailAvailability = mailAvailabilityState.value
        val orreryAvailability by orreryRepo.availability.collectAsState()
        val onNode: (RailItem) -> Boolean = { io.nisfeb.talon.ui.onNode(it, mailAvailability, orreryAvailability) }
        val barItems = remember(barTabs, railOrder, railVisible, mailAvailability, orreryAvailability) { io.nisfeb.talon.ui.barItems(railOrder, railVisible, onNode, barTabs, canOpen) }
        val moreItems = remember(barTabs, railOrder, railVisible, mailAvailability, orreryAvailability) { io.nisfeb.talon.ui.moreItems(railOrder, railVisible, onNode, barTabs, canOpen) }
        // Put the current section and chat down before opening another:
        // left to pile up, the render's `when` keeps showing whichever
        // comes first in it. Unsaved edits ask first.
        val go: (() -> Unit) -> Unit = { open -> sections.leave { closeSections(); open() } }
        val onSection: (RailItem) -> Unit = { item ->
            go {
                io.nisfeb.talon.ui.markSectionSeen(item, app.menuSeen, app.repo)
                when (item) {
                    RailItem.Home -> homeOpen = true
                    // The list, which is what is left.
                    RailItem.Chats -> Unit
                    RailItem.Mail -> mailOpen = true
                    RailItem.Statuses -> statusFeedOpen = true
                    RailItem.Bookmarks -> bookmarksOpen = true
                    RailItem.Calendar -> calendarOpen = true
                    RailItem.Tasks -> tasksOpen = true
                    RailItem.Activity -> activityOpen = true
                    RailItem.Assistant -> assistantOpen = true
                    RailItem.Profile -> editingProfile = true
                    RailItem.Administration -> adminListOpen = true
                    RailItem.Invites -> invitesOpen = true
                    RailItem.Actions -> actionsOpen = true
                    RailItem.Settings -> settingsOpen = true
                }
            }
        }
        // Where the owner is, for the bar to mark. In the order of the
        // `when` that draws it, below (NavPlaceGuardTest).
        val place = when {
            shareLoginQrOpen || addingAnotherShip || loggedInShip == null -> NavPlace.FullWindow
            viewerImageList != null || viewerImageUrl != null -> NavPlace.FullWindow
            editingProfile -> NavPlace(RailItem.Profile)
            mailOpen -> NavPlace(RailItem.Mail)
            statusFeedOpen -> NavPlace(RailItem.Statuses)
            calendarOpen || tasksOpen -> NavPlace(if (calendarOpen) RailItem.Calendar else RailItem.Tasks)
            locationsOpen -> NavPlace(null)
            bookmarksOpen -> NavPlace(RailItem.Bookmarks)
            contactsOpen -> NavPlace(null)
            activityOpen -> NavPlace(RailItem.Activity)
            homeOpen -> NavPlace(RailItem.Home)
            adminGroupFlag != null -> NavPlace(null)
            adminListOpen -> NavPlace(RailItem.Administration)
            invitesOpen -> NavPlace(RailItem.Invites)
            eveningOpen -> NavPlace(null)
            // Opened from the evening review, Back returns there.
            actionsOpen -> NavPlace(RailItem.Actions, root = !returnToEvening)
            openGroupFlag != null -> NavPlace(null)
            appsOpen || sidebarSettingsOpen -> NavPlace(RailItem.Settings, root = false)
            assistantOpen -> NavPlace(RailItem.Assistant)
            loopsOpen -> NavPlace(RailItem.Settings, root = false)
            settingsOpen -> NavPlace(RailItem.Settings)
            // Choosing where to send a share is a step to finish or cancel.
            pendingShare != null -> NavPlace.FullWindow
            groupInfoOpenFor != null || openWhom != null -> NavPlace.Chat
            searchOpen || newDmOpen -> NavPlace(null)
            else -> NavPlace(RailItem.Chats)
        }
        val ownContact by remember(loggedInShip) { app.db.contacts().streamOne(loggedInShip.orEmpty()) }.collectAsState(initial = null)

        // The ship picker moves to the right-hand side, the logo that
        // opens it having moved there too. Compose has no right-hand
        // drawer, so the drawer is laid out mirrored and its contents
        // are put back the right way round inside.
        androidx.compose.runtime.CompositionLocalProvider(
            androidx.compose.ui.platform.LocalLayoutDirection provides
                androidx.compose.ui.unit.LayoutDirection.Rtl,
        ) {
        androidx.compose.material3.ModalNavigationDrawer(
            drawerState = drawerState,
            drawerContent = {
                androidx.compose.runtime.CompositionLocalProvider(
                    androidx.compose.ui.platform.LocalLayoutDirection provides
                        androidx.compose.ui.unit.LayoutDirection.Ltr,
                ) {
                if (allShips.isNotEmpty()) {
                    io.nisfeb.talon.ui.screens.ShipSwitcherDrawer(
                        ships = allShips,
                        activeShip = loggedInShip,
                        nicknames = shipNicknamesMap,
                        onPick = { picked ->
                            drawerScope.launch { drawerState.close() }
                            // Through the guard: unsaved profile edits ask
                            // first rather than going with the old ship.
                            if (picked != loggedInShip) sections.leave {
                                // Every section, the old ship's group and
                                // admin pages too, not the two that were listed.
                                closeSections()
                                switchShipAction()
                                app.switchShip(picked)
                            }
                        },
                        onAdd = {
                            drawerScope.launch { drawerState.close() }
                            addingAnotherShip = true
                        },
                        onSignOut = { picked ->
                            drawerScope.launch { drawerState.close() }
                            closeSections()
                            app.forgetShip(picked, alsoData = false)
                        },
                        onForget = { picked ->
                            drawerScope.launch { drawerState.close() }
                            closeSections()
                            app.forgetShip(picked, alsoData = true)
                        },
                    )
                }
                }
            },
        ) {
        androidx.compose.runtime.CompositionLocalProvider(
            androidx.compose.ui.platform.LocalLayoutDirection provides
                androidx.compose.ui.unit.LayoutDirection.Ltr,
        ) {
        // Above the navigation, not inside it.
        //
        // These were held in the `homeOpen` branch, which is torn down
        // the moment somebody opens their messages and rebuilt empty on
        // the way back: the dial redrew with no weather and popped when
        // the answer landed, and the status list flashed through
        // "none". A branch of a `when` is no more durable than the
        // screen it draws. Up here they are already waiting, and the
        // panel's own cross-fades carry whatever changed while away.
        val homePlaceRaw by app.uiSettings.homePlace.collectAsState()
        val homePlace = remember(homePlaceRaw) {
            io.nisfeb.talon.ui.HomePlaceCodec.decode(homePlaceRaw)
        }
        // Word names for planets and moons: see the matching block in
        // App.kt. One call per host, not one per ContactMap.
        LaunchedEffect(app.session, app.db) {
            val url = app.session.baseUrl
            if (url.isNullOrBlank()) return@LaunchedEffect
            io.nisfeb.talon.ui.AzimuthNames.keepWarm(
                app.db.contacts().stream(),
                io.nisfeb.talon.ui.EyreAzimuthRpc(app.session.http, url),
            )
        }
        val homeStatuses by remember(app.db) {
            app.db.contacts().streamStatusFeed()
        }.collectAsState(initial = emptyList())
        // Read here for Settings too, which offers the status widget's pins.
        val homeLayoutRaw by app.uiSettings.homeLayout.collectAsState()
        val homeLayout = remember(homeLayoutRaw) {
            io.nisfeb.talon.ui.HomeLayoutCodec.decode(homeLayoutRaw)
        }
        val weatherFor = remember(app.session.http) {
            io.nisfeb.talon.ui.OpenMeteoWeather(app.session.http).asLookup()
        }
        var homeWeather by remember {
            mutableStateOf<io.nisfeb.talon.ui.SkyClock.Sky?>(null)
        }
        LaunchedEffect(homePlace, weatherFor) {
            val where = homePlace
            if (where == null) {
                homeWeather = null
                return@LaunchedEffect
            }
            var fetchedAt = 0L
            val backoff = io.nisfeb.talon.ui.FetchBackoff()
            while (true) {
                val now = io.nisfeb.talon.util.nowMs()
                // Backgrounded: nobody is looking at the dial, and a
                // fetch would only warm a cache the widget keeps too.
                val inForeground = ProcessLifecycleOwner.get()
                    .lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
                if (inForeground && backoff.ready(now) &&
                    io.nisfeb.talon.ui.screens.weatherIsStale(fetchedAt, now)
                ) {
                    weatherFor(where).onSuccess {
                        homeWeather = it
                        fetchedAt = io.nisfeb.talon.util.nowMs()
                        backoff.onSuccess()
                    }.onFailure { backoff.onFailure(now) }
                }
                kotlinx.coroutines.delay(60_000L)
            }
        }

        io.nisfeb.talon.ui.AppFrame(
            // A tablet gets the phone's menu until it has the panes too.
            wide = false,
            bar = place.bar && !io.nisfeb.talon.ui.keyboardUp(),
            sidebar = {},
            bottomBar = {
                io.nisfeb.talon.ui.PhoneMenu(
                    current = place.item,
                    barItems = barItems,
                    moreItems = moreItems,
                    badges = menuBadges,
                    profile = io.nisfeb.talon.ui.NavProfile(loggedInShip.orEmpty(), ownContact?.nickname, ownContact?.avatarUrl, ownContact?.color),
                    onItem = onSection,
                    onContacts = { go { contactsOpen = true } },
                    onLocations = if (io.nisfeb.talon.orrery.LocalLiveLocation.current != null) ({ go { locationsOpen = true } }) else null,
                    // Settings underneath, so Back lands there.
                    onEditMenu = { go { settingsOpen = true; sidebarSettingsOpen = true } },
                )
            },
        ) {
        androidx.compose.runtime.CompositionLocalProvider(
            io.nisfeb.talon.ui.LocalNavRoot provides (place.root && place.item in barItems),
        ) {
        when {
            shareLoginQrOpen -> io.nisfeb.talon.ui.screens.LoginQrShareScreen(
                onBack = { shareLoginQrOpen = false },
            )

            addingAnotherShip -> LoginScreen(
                // Its own session: the one open here stays as it is, whatever the sign-in does.
                session = remember { io.nisfeb.talon.urbit.UrbitSession(app.ktorHttp, app.sessionStore) },
                onLoggedIn = { ship ->
                    addingAnotherShip = false
                    app.onShipLoggedIn(ship)
                },
                // The ship open underneath was never left.
                onCancel = { addingAnotherShip = false },
                notice = lapseNotice,
                usernameAutofill = { onFill ->
                    rememberAutofillModifier(
                        types = listOf(
                            androidx.compose.ui.autofill.AutofillType.Username,
                        ),
                        onFill = onFill,
                    )
                },
                passwordAutofill = { onFill ->
                    rememberAutofillModifier(
                        types = listOf(
                            androidx.compose.ui.autofill.AutofillType.Password,
                        ),
                        onFill = onFill,
                    )
                },
                qrScanIntegration = { onResult ->
                    rememberQrLoginScanLauncher(onResult)
                },
                onOpenShareQr = { shareLoginQrOpen = true },
                updateState = app.updateState,
            )

            loggedInShip == null -> LoginScreen(
                session = app.session,
                onLoggedIn = { ship -> app.onShipLoggedIn(ship) },
                usernameAutofill = { onFill ->
                    rememberAutofillModifier(
                        types = listOf(
                            androidx.compose.ui.autofill.AutofillType.Username,
                        ),
                        onFill = onFill,
                    )
                },
                passwordAutofill = { onFill ->
                    rememberAutofillModifier(
                        types = listOf(
                            androidx.compose.ui.autofill.AutofillType.Password,
                        ),
                        onFill = onFill,
                    )
                },
                qrScanIntegration = { onResult ->
                    rememberQrLoginScanLauncher(onResult)
                },
                onOpenShareQr = { shareLoginQrOpen = true },
                updateState = app.updateState,
            )

            viewerImageList != null -> ImageViewerScreen(
                urls = viewerImageList!!.urls,
                initialIndex = viewerImageList!!.initialIndex,
                onClose = { viewerImageList = null },
                modifier = mod,
            )

            viewerImageUrl != null -> ImageViewerScreen(
                urls = listOf(viewerImageUrl!!),
                onClose = { viewerImageUrl = null },
                modifier = mod,
            )

            editingProfile -> ProfileEditScreen(
                db = app.db,
                repo = app.repo,
                ourPatp = loggedInShip ?: "",
                onBack = { editingProfile = false },
                sections = sections,
                keys = remember(app.session) {
                    app.session.baseUrl?.takeIf { it.isNotBlank() }
                        ?.let { io.nisfeb.talon.ui.EyreAzimuthRpc(app.session.http, it) }
                        ?: io.nisfeb.talon.ui.AzimuthRpc.None
                },
                signer = remember(app.session) {
                    app.session.baseUrl?.takeIf { it.isNotBlank() }
                        ?.let { io.nisfeb.talon.urbit.LatticeSign(app.session.http, it) }
                },
                modifier = mod,
            )

            mailOpen -> io.nisfeb.talon.ui.screens.MailScreen(
                repo = mailRepo,
                contacts = contactMap,
                ourShip = loggedInShip ?: "",
                composeTo = mailTo,
                onComposeToConsumed = { mailTo = null },
                initialThread = pendingMailThread,
                onBack = { mailOpen = false },
                // What a mail cannot carry, the ship's own storage can:
                // the same upload chat images take.
                upload = { bytes, mime, name -> app.repo.uploadImage(bytes, mime, name) },
                modifier = mod,
            )

            statusFeedOpen -> StatusFeedScreen(
                db = app.db,
                repo = app.repo,
                ourPatp = loggedInShip ?: "",
                onOpenContact = { ship ->
                    profileSheetShip = ship
                },
                onBack = { statusFeedOpen = false },
                modifier = mod,
            )

            calendarOpen || tasksOpen -> {
                if (calendarPageOpen) {
                    app.sessionStore.active()?.let { active ->
                        io.nisfeb.talon.ui.ShipPageSheet(
                            title = "Calendar settings",
                            pageUrl = active.shipUrl.trimEnd('/') + io.nisfeb.talon.calendar.CalendarApi.APP_PATH,
                            shipUrl = active.shipUrl,
                            cookie = "${active.cookieName}=${active.cookieValue}",
                            onDismiss = { calendarPageOpen = false; appScope.launch { calendarRepo.refresh() } },
                        )
                    }
                }
                io.nisfeb.talon.ui.screens.CalendarScreen(
                    repo = calendarRepo,
                    twentyFourHour = app.uiSettings.homeTwentyFourHour.collectAsState().value,
                    onBack = { calendarOpen = false; tasksOpen = false },
                    onOpenWebSettings = { calendarPageOpen = true },
                    db = app.db, chat = app.repo, mail = mailRepo, ourShip = loggedInShip,
                    openPushTag = calendarPushTag,
                    onOpenedPush = { calendarPushTag = null },
                    tasksOnly = tasksOpen && !calendarOpen,
                    modifier = mod,
                )
            }

            locationsOpen -> io.nisfeb.talon.ui.LocationsScreen(onBack = { locationsOpen = false }, modifier = mod, searchContacts = { app.db.contacts().search(it) }, us = loggedInShip)

            bookmarksOpen -> BookmarksScreen(
                db = app.db,
                repo = app.repo,
                onOpenConversation = { whom, postId ->
                    bookmarksOpen = false
                    pendingScrollMessageId = postId
                    openWhom = whom
                },
                onBack = { bookmarksOpen = false },
                modifier = mod,
            )

            contactsOpen -> io.nisfeb.talon.ui.screens.ContactsScreen(
                db = app.db,
                bookContacts = bookContacts,
                // On the repo's scope, awaited: Contacts keeps what was typed
                // until the ship has it, and says why when not.
                onAddContact = { patp, nickname -> app.repo.carry { app.repo.addContact(patp, nickname) } },
                // On the repo's scope, awaited, as an add is (see App.kt).
                onRemoveContact = { patp -> app.repo.carry { app.repo.removeContact(patp) } },
                onOpenContact = { patp -> profileSheetShip = patp },
                onBack = { contactsOpen = false },
                modifier = mod,
            )

            activityOpen -> ActivityFeedScreen(
                db = app.db,
                repo = app.repo,
                onOpenConversation = { whom ->
                    activityOpen = false
                    // A plain open drops any armed anchor — an
                    // unconsumed one re-fires on the next open of that
                    // chat and yanks the scroll to an old message.
                    pendingScrollMessageId = null
                    openWhom = whom
                },
                onOpenReply = { whom, parent, replyId ->
                    activityOpen = false
                    openWhom = whom
                    pendingThreadAnchor = replyId
                    openThread = parent
                },
                onOpenPost = { whom, postId ->
                    activityOpen = false
                    pendingScrollMessageId = postId
                    openWhom = whom
                },
                onOpenGroup = { flag -> sections.leave { closeSections(); openGroupFlag = flag } },
                onBack = { activityOpen = false },
                modifier = mod,
            )

            homeOpen -> {
                val homeFahrenheit by app.uiSettings.homeFahrenheit.collectAsState()
                val homeTwentyFourHour by app.uiSettings.homeTwentyFourHour.collectAsState()
                val deviceLocation = io.nisfeb.talon.ui.rememberDeviceLocation()
                val placeLookup = remember(app.session.http) {
                    io.nisfeb.talon.ui.OpenMeteoPlaces(app.session.http).asLookup()
                }
                io.nisfeb.talon.ui.screens.HomeScreen(
                    db = app.db,
                    mail = mailRepo,
                    calendar = calendarRepo,
                    onOpenCalendar = { homeOpen = false; calendarOpen = true },
                    onEveningReview = if ((orreryRepo.version.collectAsState().value ?: 0) >= io.nisfeb.talon.orrery.EVENING_VERSION) {
                        { homeOpen = false; eveningOpen = true }
                    } else null,
                    onOpenAssistant = if (isAssistantSupported && aiState.assistantOn() && aiState.hasModelFor(io.nisfeb.talon.ai.AiFeature.Assistant)) {
                        { listen -> homeOpen = false; assistantListen = listen; assistantOpen = true }
                    } else null,
                    onInstallCalendar = calendarInstall,
                    // Archie: a spoken check-in on the dictation card.
                    onTalk = if (io.nisfeb.talon.ui.isQuickDictationSupported) {
                        {
                            // Stop any active host hands-free voice loop so Quick Dictation
                            // gets exclusive microphone/TTS access without contention.
                            if (voiceController?.running?.value == true) voiceController.stop()
                            context.startActivity(
                                android.content.Intent(context, io.nisfeb.talon.QuickDictationActivity::class.java)
                                    .putExtra(io.nisfeb.talon.QuickDictationActivity.EXTRA_CONVERSE, true),
                            )
                        }
                    } else null,
                    contacts = contactMap,
                    ourShip = loggedInShip.orEmpty(),
                    groupsKnown = app.repo.groupsKnown.collectAsState().value,
                    place = homePlace,
                    weather = homeWeather,
                    onUseDeviceLocation = deviceLocation,
                    placeLookup = placeLookup,
                    onPlacePicked = { p ->
                        app.uiSettings.setHomePlace(io.nisfeb.talon.ui.HomePlaceCodec.encode(p))
                    },
                    fahrenheit = homeFahrenheit,
                    twentyFourHour = homeTwentyFourHour,
                    layout = homeLayout,
                    onLayoutChanged = { next ->
                        app.uiSettings.setHomeLayout(
                            io.nisfeb.talon.ui.HomeLayoutCodec.encode(next),
                        )
                    },
                    statuses = homeStatuses,
                    invites = app.repo.invitesFlow.collectAsState().value
                        ?.map { it.flag }.orEmpty(),
                    onOpenInvites = { markSectionSeen(RailItem.Invites, app.menuSeen, app.repo); homeOpen = false; invitesOpen = true },
                    actions = io.nisfeb.talon.ui.newActions(orreryActions, app.uiSettings.homeTwentyFourHour.collectAsState().value),
                    // The chip was drawn from a listing that may have moved
                    // on. A tap that found nothing used to do nothing.
                    onOpenAction = { id ->
                        orreryActions.firstOrNull { it.id == id }?.let { openAction = it } ?: run { homeOpen = false; actionsOpen = true }
                    },
                    // The same call the Actions page makes, so every screen reads one list.
                    // Reject is that page's "No reason" reject.
                    onAnswerAction = { id, approve -> orreryRepo.answer(id, if (approve) "approved" else "dismissed") },
                    answerProblem = orreryRepo.answerRefused.collectAsState().value,
                    onOpenContact = { other -> profileSheetShip = other },
                    onOpenStatuses = { markSectionSeen(RailItem.Statuses, app.menuSeen, app.repo); homeOpen = false; statusFeedOpen = true },
                    onOpenConversation = { whom -> homeOpen = false; openWhom = whom },
                    onOpenChats = { homeOpen = false },
                    onOpenMailThread = { id -> homeOpen = false; pendingMailThread = id; mailOpen = true },
                    onOpenMail = { homeOpen = false; mailOpen = true },
                    backgroundImage = app.uiSettings.chatBackgroundImage.collectAsState().value,
                    // No inset here: Home pads its own content, and its
                    // picture runs under the system bars.
                )
            }

            adminGroupFlag != null -> GroupAdminScreen(
                db = app.db,
                repo = app.repo,
                flag = adminGroupFlag!!,
                onBack = { adminGroupFlag = null },
                modifier = mod,
                callController = callController,
                me = loggedInShip.orEmpty(),
            )

            adminListOpen -> GroupAdminListScreen(
                repo = app.repo,
                onBack = { adminListOpen = false },
                onOpenGroup = { adminGroupFlag = it },
                modifier = mod,
            )

            invitesOpen -> GroupInvitesScreen(
                repo = app.repo,
                onBack = { invitesOpen = false },
                ourShip = activeShip,
                ourName = activeShip?.let { citeContacts.nickname(it) },
                modifier = mod,
            )

            // Before Actions: opened from the Orrery page, back returns there.
            eveningOpen -> io.nisfeb.talon.ui.screens.EveningReviewScreen(
                calendar = calendarRepo,
                onBack = { eveningOpen = false },
                modifier = mod,
                orrery = orreryRepo,
                onOpenItem = { id ->
                    openedOrreryFromEvening = !actionsOpen
                    returnToEvening = true
                    eveningOpen = false
                    orreryItem = id
                    actionsOpen = true
                },
                onOpenAction = { id ->
                    orreryActions.firstOrNull { it.id == id }?.let { openAction = it }
                        ?: run { returnToEvening = false; openedOrreryFromEvening = false; eveningOpen = false; actionsOpen = true }
                },
                twentyFourHour = app.uiSettings.homeTwentyFourHour.collectAsState().value,
            )

            actionsOpen -> io.nisfeb.talon.ui.screens.OrreryRepoScreen(
                orreryRepo = orreryRepo,
                actions = orreryActions,
                twentyFourHour = app.uiSettings.homeTwentyFourHour.collectAsState().value,
                orreryEnabled = orreryGate == true,
                onOpenSettings = {
                    actionsOpen = false
                    settingsStart = io.nisfeb.talon.ui.screens.SettingsPage.Orrery
                    settingsOpen = true
                },
                onOpenApps = {
                    actionsOpen = false
                    appsOpen = true
                },
                onBack = {
                    if (returnToEvening) {
                        if (openedOrreryFromEvening) { actionsOpen = false; openedOrreryFromEvening = false }
                        returnToEvening = false
                        eveningOpen = true
                    } else {
                        actionsOpen = false
                    }
                },
                onOpenAction = { a -> openAction = a },
                modifier = mod,
                openItem = orreryItem,
                onOpenedItem = { orreryItem = null },
                onBackFromOpenItem = if (returnToEvening) ({
                    if (openedOrreryFromEvening) { actionsOpen = false; openedOrreryFromEvening = false }
                    returnToEvening = false
                    eveningOpen = true
                }) else null,
                calendar = calendarRepo,
                onEveningReview = { returnToEvening = false; openedOrreryFromEvening = false; eveningOpen = true },
            )

            openGroupFlag != null -> GroupHomeScreen(
                db = app.db,
                repo = app.repo,
                flag = openGroupFlag!!,
                onBack = { openGroupFlag = null },
                onOpenChannel = { nest ->
                    openGroupFlag = null
                    openWhom = nest
                },
                modifier = mod,
            )

            // Sidebar settings drills out of Settings; both flags
            // are true while the user is in Sidebar. Order this
            // branch BEFORE `settingsOpen` so the deeper screen
            // wins (mirrors App.kt's same fix).
            appsOpen -> io.nisfeb.talon.ui.screens.AppsSettingsScreen(
                mail = mailRepo,
                calendar = calendarRepo,
                // Off, Orrery is nowhere in Talon, the Apps page too.
                orrery = orreryRepo.takeIf { orreryGate == true },
                assistantOff = orreryGate != true,
                armillary = armillaryRepo,
                latticeInstalled = app.sessionStore.active()?.shipUrl?.let { url ->
                    { io.nisfeb.talon.urbit.LatticeInstall.installedOrUnknown(app.ktorHttp, url) ?: error("Your node could not be asked.") }
                },
                latticeKey = app.sessionStore.active()?.ship.let { s -> remember(s) { s?.let { app.db.latticeKeys().stream(it) } } },
                onNewLatticeKey = app.sessionStore.active()?.let { s ->
                    {
                        io.nisfeb.talon.ai.LatticeKeys(
                            app.db.latticeKeys(), s.ship, io.nisfeb.talon.ai.LatticeApi(app.session.http, app.ktorHttp, s.shipUrl), io.nisfeb.talon.ui.platformLabel,
                        ).renew()
                    }
                },
                latticeSkillsReadable = app.sessionStore.active()?.let { s ->
                    {
                        io.nisfeb.talon.ai.LatticeKeys(
                            app.db.latticeKeys(), s.ship, io.nisfeb.talon.ai.LatticeApi(app.session.http, app.ktorHttp, s.shipUrl), io.nisfeb.talon.ui.platformLabel,
                        ).skillsReadable()
                    }
                },
                groupsInstalled = app.sessionStore.active()?.shipUrl?.let { url ->
                    { io.nisfeb.talon.urbit.GroupsInstall.installedOrUnknown(app.session.http, url) ?: error("Your node could not be asked.") }
                },
                pendingPermits = app.sessionStore.active()?.shipUrl?.let { url ->
                    { io.nisfeb.talon.ui.fetchPendingPermits(app.session.http, url) }
                },
                onInstallGroups = io.nisfeb.talon.urbit.GroupsInstall.installer(
                    app.session.http,
                    { app.sessionStore.active()?.shipUrl },
                ) { a, mark, body -> runCatching { app.repo.pokeRaw(a, mark, body) }.isSuccess },
                // Shell desks, not kiln desks: the session's own client,
                // since adding one is an owner's call.
                onAddOrrery = io.nisfeb.talon.urbit.LatticeInstall.shellDesk(
                    app.session.http,
                    { app.sessionStore.active()?.shipUrl },
                    name = "orrery",
                    answers = {
                        orreryRepo.probe()
                        orreryRepo.availability.value == io.nisfeb.talon.orrery.OrreryAvailability.PRESENT
                    },
                ) { a, mark, body -> runCatching { app.repo.pokeRaw(a, mark, body) }.isSuccess },
                onAddArmillary = io.nisfeb.talon.urbit.LatticeInstall.shellDesk(
                    app.session.http,
                    { app.sessionStore.active()?.shipUrl },
                    name = "armillary",
                    answers = {
                        runCatching { armillaryRepo.refresh(fresh = true) }
                        armillaryRepo.availability.value == io.nisfeb.talon.armillary.ArmillaryAvailability.PRESENT
                    },
                ) { a, mark, body -> runCatching { app.repo.pokeRaw(a, mark, body) }.isSuccess },
                shipUrl = app.sessionStore.active()?.shipUrl,
                onBack = { appsOpen = false },
                modifier = mod,
            )

            sidebarSettingsOpen -> {
                SidebarSettingsScreen(
                    repo = app.repo,
                    uiSettings = app.uiSettings,
                    bar = barItems,
                    more = moreItems.filter(onNode),
                    onBack = { sidebarSettingsOpen = false },
                    modifier = mod,
                )
            }

            assistantOpen -> io.nisfeb.talon.ui.screens.AssistantScreen(
                db = app.db,
                aiSettings = app.aiSettings,
                embedder = app.searchEmbedderClient,
                repo = app.repo,
                mail = mailRepo,
                calendar = calendarRepo,
                calls = callController,
                // No Orrery tools while Orrery is off.
                orrery = orreryRepo.takeIf { orreryGate == true },
                listenOnOpen = assistantListen,
                // Put down first, as the chat and calendar ways out are:
                // the Assistant is drawn over Settings here, so Top up
                // opened it out of sight and the next back shut it.
                onTopUp = { assistantOpen = false; openTopUp() },
                onOpenSettings = {
                    assistantOpen = false
                    settingsStart = io.nisfeb.talon.ui.screens.SettingsPage.Ai
                    settingsOpen = true
                },
                session = assistantSession,
                scheduler = app.loops,
                onRunLoop = { app.loops.runOneNow(it) },
                onBack = { assistantOpen = false },
                twentyFourHour = app.uiSettings.homeTwentyFourHour.collectAsState().value,
                onOpenChat = { ship -> assistantOpen = false; openWhom = ship },
                onOpenCalendar = { assistantOpen = false; calendarOpen = true },
                http = app.ktorHttp,
                onOpenMessage = { whom, postId, parentId ->
                    assistantOpen = false
                    openWhom = whom
                    if (parentId != null) {
                        pendingThreadAnchor = postId
                        openThread = parentId
                    } else {
                        pendingScrollMessageId = postId
                    }
                },
                modifier = mod,
            )

            loopsOpen -> io.nisfeb.talon.ui.screens.LoopsScreen(
                db = app.db,
                scheduler = app.loops,
                onRunNow = { app.loops.runOneNow(it) },
                onAllowHeld = { app.loops.allowHeld(it) },
                onBack = { loopsOpen = false },
                settingsSync = app.settingsSync,
                modifier = mod,
            )

            settingsOpen -> {
                // Observe via the app-level flows so a ship switch
                // re-renders the panel with the new ship's preview.
                // Reading `app.session.shipName` / `app.sessionStore
                // .all()` directly looks like it works but doesn't —
                // those are lateinit-mutated fields Compose can't
                // track. Same trap fixed in MainActivity for the
                // theme accent.
                val multiShip = allShips.size >= 2
                val ourPatp = loggedInShip
                val profileAccentPreview = ourPatp?.let { ship ->
                    contactMap.contact(ship)?.color?.let(::parseHexColor)
                }
                val relayClient = remember(app) {
                    io.nisfeb.talon.notify.RelayClient(
                        http = app.ktorHttp,
                        endpoint = { app.relaySettings.endpoint.value },
                    )
                }
                val activeShipUrl = remember(ourPatp) {
                    ourPatp?.let { p -> app.sessionStore.all().firstOrNull { it.ship == p } }?.shipUrl
                }
                val systemProbe = remember(app) {
                    io.nisfeb.talon.notify.AndroidSystemNotificationProbe(app)
                }
                SettingsScreen(
                    // Every group's level at once, synced like a group's own.
                    onSetAllGroupsNotify = { level -> app.repo.setEveryGroupLevel(level) },
                    orrery = orreryRepo,
                    armillary = armillaryRepo,
                    mailRepo = mailRepo,
                    shipHttp = app.repo.shipHttp,
                    shipBaseUrl = app.repo.shipBaseUrl,
                    updateState = app.updateState,
                    // None were passed, so Android could pin nobody.
                    homePinCandidates = remember(homeStatuses, homeLayout, contactMap) {
                        io.nisfeb.talon.ui.screens.homePinCandidates(
                            homeStatuses, homeLayout[io.nisfeb.talon.ui.HomeWidgetKind.STATUS].pinned, ourPatp,
                        ) { contactMap.displayName(it) }
                    },
                    aiSettings = app.aiSettings,
                    themePreference = app.themePreference,
                    uiSettings = app.uiSettings,
                    callController = callController,
                    multiShip = multiShip,
                    profileAccentPreview = profileAccentPreview,
                    notificationHealth = app.notificationHealth,
                    systemNotificationProbe = systemProbe,
                    noPush = noPush,
                    relayConfig = io.nisfeb.talon.ui.screens.RelayPanelConfig(
                        client = relayClient,
                        settings = app.relaySettings,
                        // UnifiedPush — vendor-neutral push, no
                        // Google. The provider asks the user's
                        // installed distributor (ntfy / NextPush /
                        // …) for an endpoint URL; the relay POSTs
                        // to it. If no distributor is installed,
                        // token() returns null and the panel
                        // surfaces an "install one" message.
                        pushTokens = remember(app) {
                            io.nisfeb.talon.notify.UnifiedPushTokenProvider(app)
                        },
                        activePatp = ourPatp,
                        activeShipUrl = activeShipUrl,
                        // On the repo's scope: "Use the relay" and then leaving
                        // Settings at once must not cancel the ship's unregister.
                        shipPoke = { body ->
                            app.repo.carry { app.repo.pokeRaw(io.nisfeb.talon.call.TrunkWire.AGENT, io.nisfeb.talon.notify.TrunkPush.MARK, body) }
                        },
                        shipPushStatus = { app.repo.trunkDebug() },
                    ),
                    onBack = { settingsOpen = false },
                    startOn = settingsStart,
                    onOpenSidebarSettings = { sidebarSettingsOpen = true },
                    onOpenApps = { appsOpen = true },
                    onOpenShareLoginQr = { shareLoginQrOpen = true },
                    onOpenLoops = { loopsOpen = true },
                    onAlwaysPatpChanged = { on ->
                        appScope.launch {
                            runCatching { app.repo.settingsSync?.pushAlwaysPatp(on) }
                        }
                    },
                    onNonCometNamesChanged = { on ->
                        appScope.launch {
                            runCatching { app.repo.settingsSync?.pushNonCometNames(on) }
                        }
                    },
                    modifier = mod,
                )
            }

            pendingShare != null -> ShareTargetScreen(
                db = app.db,
                share = pendingShare,
                onPick = { whom ->
                    dispatchShare(pendingShare, whom, false)
                    openWhom = whom
                    onShareConsumed()
                },
                onCancel = onShareConsumed,
                modifier = mod,
            )

            // Phase 3 right-pane on phone: drilldown takes priority so
            // back-press returns to GroupInfoScreen, not the chat.
            groupInfoDrilldown != null && groupInfoOpenFor != null -> MediaListScreen(
                db = app.db,
                repo = app.repo,
                http = app.ktorHttp,
                whom = groupInfoOpenFor!!,
                category = groupInfoDrilldown!!,
                onBack = { closeDrilldownAction() },
                onOpenImageList = { urls, idx ->
                    viewerImageList = io.nisfeb.talon.ui.screens
                        .ViewerImageList(urls, idx)
                },
                modifier = mod,
            )

            groupInfoOpenFor != null -> GroupInfoScreen(
                db = app.db,
                repo = app.repo,
                whom = groupInfoOpenFor!!,
                onBack = { closeRightPaneAction() },
                // The party line and followed threads the phone's chat header leaves here.
                party = rememberPartyLineHere(
                    whom = groupInfoOpenFor, callController = callController, partyLine = partyLine,
                    db = app.db, repo = app.repo, ourShip = loggedInShip,
                    title = { contactMap.conversationLabel(it) }, scope = appScope,
                ),
                // Opening a thread closes Info (RightPaneStateReducer.openThread).
                onOpenThread = { parent, reply -> openThreadAction(parent, reply) },
                contactMap = contactMap,
                onOpenCategory = { openCategoryAction(it) },
                onOpenMembers = {
                    // Resolve channel-nest → group-flag because
                    // GroupAdminScreen takes a flag, not a whom.
                    val whom = groupInfoOpenFor
                    if (whom != null) {
                        appScope.launch {
                            val flag = runCatching {
                                app.db.groups().channelGroupFor(whom)?.groupFlag
                            }.getOrNull()
                            if (flag != null) {
                                adminGroupFlag = flag
                            }
                        }
                    }
                },
                modifier = mod,
            )

            openThread != null && openWhom != null -> {
                val threadLocationProvider = rememberLocationProvider()
                // Each thread gets its own /mic ↔ recorder bridge.
                // Re-keyed on (whom, parent) so opening a different
                // thread starts a fresh trigger.
                val threadMicTrigger = remember(openWhom, openThread) {
                    kotlinx.coroutines.flow.MutableSharedFlow<Unit>(
                        extraBufferCapacity = 1,
                    )
                }
                ThreadScreen(
                    db = app.db,
                    repo = app.repo,
                    http = app.ktorHttp,
                    drafts = app.drafts,
                    ourPatp = loggedInShip ?: "",
                    whom = openWhom!!,
                    parentId = openThread!!,
                    initialScrollReplyId = pendingThreadAnchor,
                    onScrollConsumed = { pendingThreadAnchor = null },
                    onBack = { openThread = null },
                    onOpenConversation = openConversation,
                    onOpenImage = { viewerImageUrl = it },
                    voiceComposer = { enabled, onRecorded, onRecordingChange ->
                        VoiceRecordButton(
                            enabled = enabled,
                            onRecorded = onRecorded,
                            modifier = Modifier,
                            externalTrigger = threadMicTrigger,
                            onRecordingChange = onRecordingChange,
                        )
                    },
                    onSlashMic = { threadMicTrigger.tryEmit(Unit) },
                    locationProvider = threadLocationProvider,
                    voicePlayer = { path, sending ->
                        VoicePreviewPlayButton(path = path, enabled = !sending)
                    },
                    powerFeaturesEnabled = app.uiSettings.powerFeaturesEnabled.collectAsState().value,
                    // A thread's composer follows the setting too; only the chat's did.
                    hideComposerButtons = app.uiSettings.hideComposerButtons.collectAsState().value,
                    modifier = mod,
                )
            }

            openWhom != null && openWhom!!.startsWith("diary/") -> when {
                notebookComposeOpen -> NotebookComposeScreen(
                    repo = app.repo,
                    whom = openWhom!!,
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
                    modifier = mod,
                )
                openNotebookPostId != null -> NotebookPostScreen(
                    db = app.db,
                    repo = app.repo,
                    ourPatp = loggedInShip ?: "",
                    whom = openWhom!!,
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
                    modifier = mod,
                )
                else -> NotebookListScreen(
                    db = app.db,
                    repo = app.repo,
                    whom = openWhom!!,
                    onBack = { openWhom = null },
                    onOpenPost = { openNotebookPostId = it },
                    onCompose = {
                        notebookEditPostId = null
                        notebookComposeOpen = true
                    },
                    modifier = mod,
                )
            }

            // %notes channels. Served by the %notes agent rather than
            // %channels, so they get their own screens instead of any of
            // the chat/bulletin/gallery plumbing.
            openWhom != null && openWhom!!.startsWith("notes/") -> when {
                openNoteId != null -> NoteScreen(
                    repo = app.repo,
                    whom = openWhom!!,
                    noteId = openNoteId!!,
                    onBack = { openNoteId = null },
                    modifier = mod,
                )
                else -> NotesChannelScreen(
                    repo = app.repo,
                    whom = openWhom!!,
                    onBack = { openWhom = null },
                    onOpenNote = { id -> openNoteId = id },
                    modifier = mod,
                )
            }

            openWhom != null && openWhom!!.startsWith("heap/") -> when {
                galleryComposeOpen -> GalleryComposeScreen(
                    repo = app.repo,
                    http = app.ktorHttp,
                    whom = openWhom!!,
                    onBack = { galleryComposeOpen = false },
                    onPosted = { galleryComposeOpen = false },
                    modifier = mod,
                )
                openGalleryPostId != null -> GalleryPostScreen(
                    db = app.db,
                    repo = app.repo,
                    http = app.ktorHttp,
                    ourPatp = loggedInShip ?: "",
                    whom = openWhom!!,
                    postId = openGalleryPostId!!,
                    onBack = { openGalleryPostId = null },
                    modifier = mod,
                )
                else -> GalleryGridScreen(
                    db = app.db,
                    repo = app.repo,
                    http = app.ktorHttp,
                    whom = openWhom!!,
                    onBack = { openWhom = null },
                    onOpenPost = { openGalleryPostId = it },
                    onCompose = { galleryComposeOpen = true },
                    modifier = mod,
                )
            }

            openWhom != null -> {
                val locationProvider = rememberLocationProvider()
                // Bridge between the `/mic` slash command and the
                // voice button. The slash handler emits Unit; the
                // button observes the same flow and toggles its
                // recorder. One SharedFlow per chat instance —
                // re-keyed by openWhom so a new chat starts a fresh
                // bridge.
                val micTrigger = remember(openWhom) {
                    kotlinx.coroutines.flow.MutableSharedFlow<Unit>(
                        extraBufferCapacity = 1,
                    )
                }
                // The group line this chat belongs to, and only if it
                // exists: one line per group, gated on the group's
                // admins having enabled it. Shared with App.kt.
                val partyHere = rememberPartyLineHere(
                    whom = openWhom, callController = callController, partyLine = partyLine,
                    db = app.db, repo = app.repo, ourShip = loggedInShip,
                    title = { contactMap.conversationLabel(it) }, scope = appScope,
                )
                val groupRoom = partyHere.groupRoom
                val partyRoomHere = partyHere.room
                val partyShown = partyHere.present
                // `/party` roll call (wire 8) — see App.kt.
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
                        nameFor = io.nisfeb.talon.ui.withLineNames({ contactMap.displayName(it) }, line ?: io.nisfeb.talon.call.PartyState.Idle),
                    )
                }
                // Asked once: the host announces every roster change since wire 9.
                LaunchedEffect(partyRoomHere) {
                    val (h, n) = partyRoomHere ?: return@LaunchedEffect
                    callController?.occupancyOf(h, n)
                }
                val partyStateFlow = remember(partyLine) {
                    partyLine?.state
                        ?: kotlinx.coroutines.flow.MutableStateFlow(
                            io.nisfeb.talon.call.PartyState.Idle,
                        )
                }
                val partyStateNow by partyStateFlow.collectAsState()
                // Presence is announced by the controller from the join
                // (beginPresenceAnnounce), not here: an effect keyed on the
                // open chat beat twice, told a host we left on opening a DM,
                // and entered another group's host's room.
                val onThisLine = io.nisfeb.talon.ui.onThisLine(partyStateNow, partyRoomHere, callController?.lineKey)
                // Why we couldn't find out, when we couldn't. Silence
                // here is what turns "no line in this group" and "your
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
                // Call recording (wire 7) — shared with the desktop root.
                val recordingControls = io.nisfeb.talon.ui.rememberPartyRecording(
                    callController = callController,
                    partyLine = partyLine,
                    partyRoomHere = partyRoomHere,
                    onThisLine = onThisLine,
                    occupied = partyShown > 0 || onThisLine,
                    http = app.ktorHttp,
                    aiConfig = app.aiSettings.state.value,
                    ourShip = loggedInShip.orEmpty(),
                    conversationTitle = contactMap.conversationLabel(openWhom.orEmpty()),
                    nameFor = { contactMap.displayName(it) },
                )
                DmChatScreen(
                    db = app.db,
                    repo = app.repo,
                    drafts = app.drafts,
                    http = app.ktorHttp,
                    aiSettings = app.aiSettings,
                    uiSettings = app.uiSettings,
                    calendar = calendarRepo,
                    ourPatp = loggedInShip ?: "",
                    whom = openWhom!!,
                    initialScrollMessageId = pendingScrollMessageId,
                    onScrollConsumed = { pendingScrollMessageId = null },
                    onBack = { openWhom = null },
                    onOpenThread = { parentId -> openThreadAction(parentId, null) },
                    onOpenThreadAt = { parent, anchor -> openThreadAction(parent, anchor) },
                    onOpenConversation = openConversation,
                    onOpenGroupInfo = {
                        openWhom?.let { openGroupInfoAction(it) }
                    },
                    // A phone: Info has room for what the header has not.
                    compact = true,
                    onOpenImage = { viewerImageUrl = it },
                    onOpenSelfProfile = { editingProfile = true },
                    onTopUp = openTopUp,
                    onStartCall =
                        if (callController != null && openWhom!!.startsWith("~")) {
                            { callController.placeCall(openWhom!!) }
                        } else {
                            null
                        },
                    onSlashTrunk = callController?.let { c ->
                        io.nisfeb.talon.ui.trunkMaker(c) { app.sessionStore.active()?.shipUrl }
                    },
                    // No line, no button — see the same gate in App.kt.
                    onPartyLine = partyHere.join,
                    partyPresent = partyShown,
                    partyStatus = partyStatus,
                    onSlashParty = {
                        val (h, n) = partyRoomHere ?: return@DmChatScreen
                        appScope.launch { callController?.whoIsOn(h, n) }
                    },
                    partyLineBar = partyLine?.let { line ->
                        {
                            // Tell the app-level overlays the inline
                            // surfaces are on screen, so the floating
                            // fallbacks stay hidden exactly while this
                            // slot composes. Mirrors App.kt — including
                            // the guarded composition-time write, since
                            // DisposableEffect fires only after the
                            // frame draws and the first frame otherwise
                            // shows both surfaces at once.
                            if (!inlineCallUiShown.value) {
                                inlineCallUiShown.value = true
                            }
                            DisposableEffect(Unit) {
                                inlineCallUiShown.value = true
                                onDispose { inlineCallUiShown.value = false }
                            }
                            // Persist mutes only when the line we're on
                            // IS this chat's line: the bar renders in
                            // every chat slot, and an op moderating
                            // line A from group B's chat must not
                            // poison B's muted list. SFU-side
                            // moderation still lands either way.
                            val moderateState by line.state.collectAsState()
                            val moderateRoom =
                                (moderateState as? io.nisfeb.talon.call.PartyState.Live)?.room
                            // Our own desk relays the moderate poke; a
                            // wire-4 desk nacks it invisibly, so don't
                            // pretend to persist.
                            val moderateWire =
                                callController?.wire?.collectAsState()?.value ?: 0
                            io.nisfeb.talon.ui.PartyLineBar(
                                line,
                                nameFor = { contactMap.displayName(it) },
                                audioDevices = androidAudioDevices,
                                selfShip = loggedInShip.orEmpty(),
                                onMessage = { who -> sections.leave { closeSections(); openWhom = who } },
                                // Leave the immersive full-screen when a
                                // call rings: it is a Dialog, the ring is
                                // a Popup, and the ring lost.
                                incomingCall = callController
                                    ?.state?.collectAsState()?.value
                                    is io.nisfeb.talon.call.CallUiState.Incoming,
                                // Persist ops mutes on the host ship, so
                                // they outlive the target's connection.
                                onModerate =
                                    if (callController != null &&
                                        moderateWire >= 5 &&
                                        partyRoomHere != null &&
                                        partyRoomHere!!.second == moderateRoom
                                    ) {
                                        { who, mute ->
                                            val (h, n) = partyRoomHere!!
                                            appScope.launch {
                                                callController
                                                    .moderateMember(h, n, who, mute)
                                            }
                                        }
                                    } else {
                                        null
                                    },
                                recording = recordingControls.recording,
                                recordedBy = recordingControls.recordedBy,
                                onToggleRecord = recordingControls.onToggleRecord,
                            )
                            // Between tapping the party icon and the
                            // host's grant the line is still Idle and
                            // the bar above renders nothing — show the
                            // ask in flight, with its only meaningful
                            // control: withdrawing. Mirrors App.kt.
                            callController?.let { c ->
                                val pendingAsk by c.pendingJoin.collectAsState()
                                val lineState by line.state.collectAsState()
                                val roomKey = groupRoom?.let { (h, n) -> "$h/$n" }
                                if (pendingAsk != null &&
                                    pendingAsk == roomKey &&
                                    lineState is io.nisfeb.talon.call.PartyState.Idle
                                ) {
                                    io.nisfeb.talon.ui.PartyLineAsking(
                                        onCancel = { c.cancelJoin() },
                                    )
                                }
                            }
                            callController?.let { c ->
                                io.nisfeb.talon.ui.CallStrip(
                                    c,
                                    nameFor = { contactMap.displayName(it) },
                                    audioDevices = androidAudioDevices,
                                    onMessage = { who -> sections.leave { closeSections(); openWhom = who } },
                                )
                            }
                            // Only while the line is actually unknown.
                            // A stale failure entry next to a working
                            // line read as the line being broken.
                            if (partyRoomHere == null) {
                                peekProblem?.let { why ->
                                    io.nisfeb.talon.ui.PartyLineUnavailable(why)
                                }
                            }
                        }
                    },
                    scrollState = chatScrollState,
                    scrollAnchored = chatScrollAnchored,
                    // Android-only platform widgets — desktop hosts pass null
                    // and the screen degrades gracefully. Wired via
                    // composable slots so commonMain has no Android deps.
                    voiceComposer = { enabled, onRecorded, onRecordingChange ->
                        VoiceRecordButton(
                            enabled = enabled,
                            onRecorded = onRecorded,
                            modifier = Modifier,
                            externalTrigger = micTrigger,
                            onRecordingChange = onRecordingChange,
                        )
                    },
                    onSlashMic = {
                        // tryEmit is sync (no coroutine needed) and
                        // can't fail because the buffer has room — the
                        // VoiceRecordButton's collect picks it up on
                        // the next frame and toggles the recorder.
                        micTrigger.tryEmit(Unit)
                    },
                    locationProvider = locationProvider,
                    voicePlayer = { path, sending ->
                        // Compact play/pause-only button for the
                        // in-progress voice-preview row. The full
                        // scrubber + duration of InlineAudioPlayer is
                        // overkill here and visually heavier than the
                        // pre-Stage-F UI was. `sending` disables the
                        // control during upload, matching the old
                        // behavior where the user couldn't replay an
                        // already-uploading recording.
                        VoicePreviewPlayButton(path = path, enabled = !sending)
                    },
                    modifier = mod,
                )
            }

            searchOpen -> SearchScreen(
                db = app.db,
                aiSettings = app.aiSettings,
                uiSettings = app.uiSettings,
                embedder = app.searchEmbedderClient,
                ourPatp = loggedInShip.orEmpty(),
                // searchOpen stays true under the chat/thread so back
                // pops back to the highlights/results list instead of
                // home. The when-block ordering hides SearchScreen
                // while a conversation is open.
                onOpenConversation = { whom ->
                    pendingScrollMessageId = null
                    openWhom = whom
                },
                onOpenMessage = { whom, postId, parentId ->
                    openWhom = whom
                    if (parentId != null) {
                        // Reply: anchor the thread on this reply.
                        pendingThreadAnchor = postId
                        openThread = parentId
                    } else {
                        // Top-level: anchor the chat on the message.
                        pendingScrollMessageId = postId
                    }
                },
                onOpenGroup = { flag ->
                    searchOpen = false
                    openWhom = null
                    revealGroupRequest = flag
                },
                onBack = { searchOpen = false },
                modifier = mod,
            )

            newDmOpen -> NewDmScreen(
                db = app.db,
                onPickPeer = { patp ->
                    newDmOpen = false
                    openWhom = patp
                },
                onBack = { newDmOpen = false },
                onAddContact = { patp, nickname -> app.repo.carry { app.repo.addContact(patp, nickname) } },
                bookContacts = bookContacts,
                onJoinGroup = { flag ->
                    newDmOpen = false
                    appScope.launch { runCatching { app.repo.joinGroup(flag) } }
                    openGroupFlag = flag
                },
                onInviteShip = { ship -> newDmOpen = false; inviteShipFromCode = ship },
                modifier = mod,
            )

            else -> DmListScreen(
                orreryOn = orreryGate == true,
                db = app.db,
                repo = app.repo,
                drafts = app.drafts,
                updateState = app.updateState,
                menuSeen = app.menuSeen,
                onOpenConversation = {
                    pendingScrollMessageId = null
                    openWhom = it
                },
                onOpenSearch = { searchOpen = true },
                onOpenAssistant = if (isAssistantSupported) {
                    { assistantOpen = true }
                } else null,
                onNewMessage = { newDmOpen = true },
                onOpenSelfProfile = { editingProfile = true },
                onOpenStatusFeed = { statusFeedOpen = true },
                onOpenMail = { mailOpen = true },
                partyLinesOccupied = io.nisfeb.talon.ui.screens.rememberPartyLinesOccupied(
                    callController, contactMap,
                ),
                partyLinesTab = {
                    io.nisfeb.talon.ui.screens.PartyLinesList(
                        db = app.db,
                        callController = callController,
                        partyLine = partyLine,
                        contacts = contactMap,
                        onOpenLine = { whom ->
                            openWhom = whom
                            callController?.let { cc ->
                                appScope.launch {
                                    val target = io.nisfeb.talon.call.PartyLineHost.roomFor(app.db, whom)
                                    val state = partyLine?.state?.value ?: io.nisfeb.talon.call.PartyState.Idle
                                    if (!io.nisfeb.talon.ui.isOnOrJoiningLine(state, target, cc.lineKey, cc.pendingJoin.value)) {
                                        io.nisfeb.talon.call.PartyLineHost.joinLine(cc, app.db, whom)
                                    }
                                }
                            }
                        },
                    )
                },
                threadsUnread = followedUnread,
                threadsTab = if (followedThreadRows.isEmpty()) {
                    null
                } else {
                    {
                        androidx.compose.foundation.layout.Column(modifier = Modifier.fillMaxSize()) {
                            if (followedUnread > 0) {
                                io.nisfeb.talon.ui.TextButton(
                                    onClick = {
                                        app.repo.markThreadsRead(
                                            followedThreadRows.filter { it.unread > 0 }.map { it.whom to it.parentPostId },
                                        )
                                    },
                                ) { androidx.compose.material3.Text("Mark all read") }
                            }
                            io.nisfeb.talon.ui.FollowedThreadsList(
                                rows = followedThreadRows,
                                contactMap = contactMap,
                                showChat = true,
                                onOpen = { row ->
                                    openWhom = row.whom
                                    openThread = row.parentPostId
                                    pendingThreadAnchor = row.lastReplyId ?: row.parentPostId
                                },
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }
                },
                onOpenBookmarks = { bookmarksOpen = true },
                onOpenLocations = { locationsOpen = true },
                onOpenActivity = { activityOpen = true },
                onOpenCalendar = { calendarOpen = true },
                onOpenTasks = { tasksOpen = true },
                onOpenContacts = { contactsOpen = true },
                onOpenHome = { homeOpen = true },
                onOpenActions = { actionsOpen = true },
                onOpenAdministration = { adminListOpen = true },
                onOpenInvites = { invitesOpen = true },
                onOpenSettings = { settingsOpen = true },
                onOpenSidebarSettings = {
                    closeSections()
                    settingsOpen = true
                    sidebarSettingsOpen = true
                },
                allShips = allShips,
                activeShip = loggedInShip,
                // The sync status's Sign in: the lapsed login's form again.
                onSignIn = { loggedInShip?.let { io.nisfeb.talon.ui.screens.LoginLapses.lapsed(it) } },
                shipNicknames = app.shipProfiles.nicknames.collectAsState().value,
                onSwitchShip = { ship ->
                    if (ship != loggedInShip) sections.leave {
                        closeSections()
                        switchShipAction()
                        app.switchShip(ship)
                    }
                },
                onAddShip = { addingAnotherShip = true },
                onOpenShipSwitcher = {
                    drawerScope.launch { drawerState.open() }
                },
                // Android-only OEM-killer nudge banner. Desktop hosts
                // pass null and the slot is hidden.
                batteryBanner = if (keepAlive) ({ BatteryExemptionBanner() }) else null,
                groupChannelOrder = app.uiSettings.groupChannelOrder
                    .collectAsState().value,
                folderItemOrder = app.uiSettings.folderItemOrder
                    .collectAsState().value,
                kebabItems = RailItem.entries.toSet(),
                revealGroupFlag = revealGroupRequest,
                onRevealGroupHandled = { revealGroupRequest = null },
                modifier = mod,
            )
        }
        } // CompositionLocalProvider(LocalNavRoot)
        } // AppFrame
        } // ModalNavigationDrawer body

        // Profile sheet overlay — opened from the status feed, and from
        // any other screen that sets `profileSheetShip`. Reads the
        // live contact entity directly: contactMap suppresses status-
        // only emissions for perf, so the map's snapshot can be stale
        // for the status / bio fields the sheet displays.
        profileSheetShip?.let { ship ->
            val freshContact by remember(ship) {
                app.db.contacts().streamOne(ship)
            }.collectAsState(initial = null)
            ContactProfileSheet(
                ship = ship,
                self = ship == (loggedInShip ?: ""),
                contact = freshContact,
                // Out of whatever the profile was opened over (Contacts, the
                // status feed, any section) and into the conversation:
                // setting the chat alone left Contacts on top of it.
                onMessage = {
                    profileSheetShip = null
                    sections.leave { closeSections(); openWhom = ship }
                },
                onEditSelf = {
                    profileSheetShip = null
                    editingProfile = true
                },
                onDismiss = { profileSheetShip = null },
                isInBook = ship in bookContacts,
                onAddContact = {
                    val target = ship
                    profileSheetShip = null
                    appScope.launch { runCatching { app.repo.addContact(target) } }
                },
                onRemoveContact = {
                    val target = ship
                    profileSheetShip = null
                    appScope.launch { runCatching { app.repo.removeContact(target) } }
                },
            )
        }
        } // CompositionLocalProvider(Ltr), inside the ship picker
        } // CompositionLocalProvider(Rtl), which puts it on the right
        } // key(loggedInShip)
    }
    }
    }
    } // CompositionLocalProvider(LocalInlineMediaPlayer)
}

/**
 * Ask for RECORD_AUDIO and block until the user answers.
 *
 * The 1:1 path has had this since the first call; the party-line path
 * had no gate at all, so joining without the permission built a
 * sending link whose mic was dead — the bar said Live, the room heard
 * silence, and nothing ever said why.
 *
 * Returns whether the mic is usable. Blocking, for the same reason
 * [rememberCallEngineProvider] blocks: the caller is a non-suspending
 * factory already running on an IO dispatcher.
 */
@Composable
private fun rememberMicGate(): () -> Boolean {
    val context = LocalContext.current
    val pending = androidx.compose.runtime.remember {
        java.util.concurrent.atomic.AtomicReference<
            kotlinx.coroutines.CompletableDeferred<Boolean>?,
            >(null)
    }
    val launcher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission(),
    ) { granted -> pending.getAndSet(null)?.complete(granted) }
    return androidx.compose.runtime.remember {
        {
            val already = androidx.core.content.ContextCompat.checkSelfPermission(
                context, android.Manifest.permission.RECORD_AUDIO,
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
            already || run {
                val wait = kotlinx.coroutines.CompletableDeferred<Boolean>()
                pending.set(wait)
                launcher.launch(android.Manifest.permission.RECORD_AUDIO)
                kotlinx.coroutines.runBlocking {
                    kotlinx.coroutines.withTimeoutOrNull(60_000L) { wait.await() } ?: false
                }
            }
        }
    }
}

/**
 * Trunkline engine factory with the mic-permission gate. If
 * RECORD_AUDIO isn't granted yet, launch the system prompt and HOLD
 * the call on its result instead of failing fast — the fail-fast
 * engine answered an incoming call with an error poke while the
 * permission dialog was still on screen, burning the user's
 * first-ever call on the prompt. Deny (or dismiss) still falls
 * through to the Unavailable engine, whose message says what to fix.
 */
@Composable
private fun rememberCallEngineProvider(): io.nisfeb.talon.call.CallEngineProvider {
    val context = LocalContext.current
    // Completed by the system dialog's result; non-null exactly while
    // a call below is holding for the answer.
    val pendingGrant = androidx.compose.runtime.remember {
        java.util.concurrent.atomic.AtomicReference<
            kotlinx.coroutines.CompletableDeferred<Boolean>?,
            >(null)
    }
    val launcher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission(),
    ) { granted -> pendingGrant.getAndSet(null)?.complete(granted) }
    return androidx.compose.runtime.remember {
        io.nisfeb.talon.call.CallEngineProvider { ice ->
            val granted = androidx.core.content.ContextCompat.checkSelfPermission(
                context, android.Manifest.permission.RECORD_AUDIO,
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
            val nowGranted = granted || run {
                val wait = kotlinx.coroutines.CompletableDeferred<Boolean>()
                pendingGrant.set(wait)
                launcher.launch(android.Manifest.permission.RECORD_AUDIO)
                // ponytail: create() runs on CallController's IO
                // dispatcher, so blocking one pool thread on the dialog
                // beats a delegating gate engine. Capped at the
                // controller's own 60s connect watchdog, past which
                // the call is over anyway.
                kotlinx.coroutines.runBlocking {
                    kotlinx.coroutines.withTimeoutOrNull(60_000L) { wait.await() } ?: false
                }
            }
            if (nowGranted) {
                io.nisfeb.talon.call.AndroidCallEngine(context.applicationContext, ice)
            } else {
                io.nisfeb.talon.call.UnavailableCallEngine(
                    "Microphone access needed — grant it, then call again",
                )
            }
        }
    }
}

/** Undo MainActivity's show-over-lock-screen once the call is over. */
private fun stopShowingOverLockScreen(context: android.content.Context) {
    val activity = context as? android.app.Activity ?: return
    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O_MR1) {
        activity.setShowWhenLocked(false)
        activity.setTurnScreenOn(false)
    }
}
