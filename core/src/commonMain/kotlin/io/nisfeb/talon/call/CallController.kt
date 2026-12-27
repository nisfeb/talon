package io.nisfeb.talon.call

import io.nisfeb.talon.urbit.UrbitChannel
import io.nisfeb.talon.urbit.PokeNacked
import io.nisfeb.talon.urbit.UrbitSession
import io.nisfeb.talon.urbit.jittered
import io.nisfeb.talon.urbit.pauseAfterStream
import io.nisfeb.talon.urbit.shouldBootstrap
import io.nisfeb.talon.util.Log
import io.nisfeb.talon.util.backgroundExceptionHandler
import io.nisfeb.talon.util.ioDispatcher
import io.nisfeb.talon.util.nowMs
import kotlin.concurrent.Volatile
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * Whether to offer installing %trunk, and how that is going.
 *
 * Calls need the desk on both ships and it isn't part of %base, so a
 * user who has never installed it would otherwise tap the call button
 * and get nothing at all.
 */
sealed interface TrunkInstall {
    data object Hidden : TrunkInstall
    data object Offered : TrunkInstall

    /**
     * The desk is installed but speaks an older wire than this client.
     * The remedy is the same poke as installing — kiln fetches the
     * publisher's current version — so it shares this flow.
     */
    data class Outdated(val shipWire: Int, val ourWire: Int) : TrunkInstall
    data object Installing : TrunkInstall
    data class Failed(val why: String) : TrunkInstall
}

/**
 * What came of switching on a line another ship hosts. The host answers
 * a line it opened with an announcement, which clears the ask. Its
 * %trunk nacks a poke it can't take. A host with no %trunk, an offline
 * host, and a host whose call settings don't let us ring it all say
 * nothing at all.
 */
sealed interface LineAsk {
    /** Sent, waiting on the host. Compared by identity, so the timer
     *  of an earlier ask can't settle a later one. */
    class Asking : LineAsk
    /** Our own ship didn't take the poke. */
    data object OwnShip : LineAsk
    /** The host's %trunk nacked it: most likely too old. */
    data object Refused : LineAsk
    /** No answer from a host we have heard %trunk speak for. */
    data object Ignored : LineAsk
    /** No answer, and we have never heard %trunk on the host. */
    data object NoAnswer : LineAsk
}

/** An anonymous listen link, and when it stops working. */
data class ListenLink(val room: String, val url: String, val expiresSecs: Long)

/**
 * A call people with no ship can join: the line opened for it and the
 * link's [path] on our ship. [origin] is the ship's public address where
 * the owner has set one, else "". The path is a bearer secret.
 */
data class GuestCall(val room: String, val path: String, val origin: String, val expiresSecs: Long, val uses: Int)

/** Why a guest call was not made, in words for the person who asked. */
class GuestCallRefused(message: String) : Exception(message)

/** What the call UI renders. One active call at a time (v0). */
sealed interface CallUiState {
    data object None : CallUiState
    data class Outgoing(val peer: String) : CallUiState
    data class Incoming(val peer: String) : CallUiState
    data class Active(
        val peer: String,
        val media: MediaState,
        val muted: Boolean,
        /** When media first went live; 0 until then. The UI's timer
         *  counts from here, not from whenever a strip happened to
         *  compose. */
        val connectedAtMs: Long = 0L,
    ) : CallUiState
    data class Ended(val peer: String, val reason: String) : CallUiState
}

/**
 * The signaling half of a 1:1 call — design §04's state machine.
 * Owns its own eyre channel (subscription to %trunk /calls) and one
 * [CallEngine] per call. All WebRTC knowledge stays in the engine;
 * all %trunk knowledge stays here.
 *
 * v0 spike: instruments the two numbers the design says to measure
 * first — signaling RTT (offer→answer) and time-to-live-media. Grep
 * logs for "Trunk metric".
 */
@OptIn(ExperimentalUuidApi::class)
class CallController(
    private val session: UrbitSession,
    private val engineProvider: CallEngineProvider,
    /** How long a phone rings before giving up. Without this a caller
     *  that vanishes mid-ring (app killed, crash, network drop) leaves
     *  the callee ringing internally forever — and a device that thinks
     *  it is ringing answers "busy" to every call after it. */
    private val ringTimeoutMs: Long = DEFAULT_RING_TIMEOUT_MS,
    /** How long a call may sit "connecting" before we give up on it. */
    private val connectTimeoutMs: Long = 60_000L,
    /** Call tones. Noop where a platform has no playback path, so
     *  nothing here has to check. */
    private val sounds: CallSoundPlayer = CallSoundPlayer.Noop,
    /** How long a party-line ask (a join, or switching on a line
     *  another ship hosts) may sit unanswered before the pending
     *  indicator gives up on the host. A knob for tests. */
    private val joinAskTimeoutMs: Long = JOIN_ASK_TIMEOUT_MS,
    /** Fallback ICE and sidecar this build ships, adopted by a ship
     *  that has none. [CallDefaults.None] adopts nothing. */
    private val defaults: CallDefaults = CallDefaults.None,
    /** How long a lost path may take to come back. A knob for tests. */
    private val restartGiveUpMs: Long = RESTART_GIVE_UP_MS,
    /** How often a recording is announced again. A knob for tests. */
    private val recordHeartbeatMs: Long = RECORD_HEARTBEAT_MS,
    /** How often we tell a host we are on its line. A knob for tests. */
    private val presenceHeartbeatMs: Long = PRESENCE_HEARTBEAT_MS,
) {
    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher + backgroundExceptionHandler)
    private val _state = MutableStateFlow<CallUiState>(CallUiState.None)

    /**
     * Who may ring this ship, or null if we don't know yet.
     *
     * Null is load-bearing: %trunk is a desk the user installs by
     * hand, so a ship without it answers the scry with an error. That
     * has to stay distinguishable from "installed, and set to open" —
     * otherwise the settings screen shows an editor whose every poke
     * is nacked, which reads as a broken toggle rather than a missing
     * desk. The agent enforces the policy; this is only a read model.
     */
    private val _policy = MutableStateFlow<CallPolicy?>(null)
    val state: StateFlow<CallUiState> = _state.asStateFlow()

    init {
        // Tones follow the call state rather than being sprinkled
        // through placeCall / accept / reject / hangup / the watchdogs.
        // Every one of those already moves the state, and half of them
        // are reached from more than one path.
        scope.launch {
            _state.collect { st ->
                when (st) {
                    is CallUiState.Outgoing ->
                        sounds.loop(CallSounds.ringback(), RINGBACK_GAP_MS)
                    is CallUiState.Incoming ->
                        // The only tone that honours the silent
                        // switch: it is the one the user silenced.
                        sounds.loop(
                            CallSounds.incoming(), INCOMING_GAP_MS, ToneStream.Ringer,
                        )
                    else -> sounds.stopLoop()
                }
            }
        }
    }
    val policy: StateFlow<CallPolicy?> = _policy.asStateFlow()

    /**
     * The most recently minted anonymous listen link, or null. Held
     * rather than fired-and-forgotten so the UI can show it until the
     * user has actually copied it somewhere.
     */
    /**
     * Every party line this ship can see: the ones it hosts, and the
     * ones it has been invited onto, keyed "~host/name".
     *
     * This is what decides whether a group shows a call button at all
     * — no line, no button — and what the admin switches read their
     * current state from.
     */
    private val _rooms = MutableStateFlow<Map<String, PartyRoom>>(emptyMap())
    val rooms: StateFlow<Map<String, PartyRoom>> = _rooms.asStateFlow()

    private val _invites = MutableStateFlow<Map<String, PartyInvite>>(emptyMap())
    val invites: StateFlow<Map<String, PartyInvite>> = _invites.asStateFlow()

    /** The line for [host]/[name], from whichever side we know it. */
    fun lineFor(host: String, name: String): PartyRoom? {
        val key = "$host/$name"
        _rooms.value[key]?.let { return it }
        return _invites.value[key]?.let {
            PartyRoom(it.name, it.title, it.listen, it.sfuBase, it.sfuBase.isNotEmpty())
        }
    }

    /**
     * The sidecar this ship uses when a room doesn't name its own.
     * Surfaced so the admin screen can show which server a group is
     * actually on, rather than "the host's" with no way to see it.
     */
    private val _shipSfuBase = MutableStateFlow("")
    val shipSfuBase: StateFlow<String> = _shipSfuBase.asStateFlow()

    /** "host/room" this device asked to join, or null. Exposed so the
     *  bar can show "asking the host…" the moment the button is
     *  tapped — the grant rides ames and a sleeping host answers in
     *  seconds-to-never, and silence reads as a dead button. */
    private val _pendingJoin = MutableStateFlow<String?>(null)
    val pendingJoin: StateFlow<String?> = _pendingJoin.asStateFlow()

    /** Peeks in flight, by "host/name". A peek is answered
     *  asynchronously — an %open fact on success, a %denied fact
     *  otherwise — so the poke's own ack says nothing. This is how
     *  those answers find their way back to [peekFailed].
     *  A StateFlow, not a plain set: peekRoom mutates from the UI
     *  dispatcher while the signal loop mutates from ioDispatcher,
     *  and a torn LinkedHashSet iteration inside events.collect
     *  would tear down the whole SSE channel. */
    private val pendingPeeks = MutableStateFlow<Set<String>>(emptySet())

    /** Switching on a line another ship hosts, by "host/name": what the
     *  admin screen says while the host thinks it over, or after it
     *  didn't. */
    private val _lineAsks = MutableStateFlow<Map<String, LineAsk>>(emptyMap())
    val lineAsks: StateFlow<Map<String, LineAsk>> = _lineAsks.asStateFlow()

    /** Hosts whose %trunk has answered us. Silence from one of these
     *  is a quiet refusal, not a missing desk. */
    private val trunkHosts = MutableStateFlow<Set<String>>(emptySet())

    /** The wire the ship speaks, once known. */
    private val _wire = MutableStateFlow(0)

    private val _connected = MutableStateFlow(false)

    /**
     * True while the calls subscription is live. A poke sent before
     * this is answered into the void: gall drops a fact nobody watches,
     * so a fast host (our own ship) answers before we can hear it.
     */
    val connected: StateFlow<Boolean> = _connected.asStateFlow()
    val wire: StateFlow<Int> = _wire.asStateFlow()

    private val _listenLink = MutableStateFlow<ListenLink?>(null)
    val listenLink: StateFlow<ListenLink?> = _listenLink.asStateFlow()

    fun clearListenLink() { _listenLink.value = null }

    private val guestInvites = kotlinx.coroutines.flow.MutableSharedFlow<TrunkUpdate.GuestInvite>(extraBufferCapacity = 16)

    private val _install = MutableStateFlow<TrunkInstall>(TrunkInstall.Hidden)
    val install: StateFlow<TrunkInstall> = _install.asStateFlow()

    /** No %trunk (or one too old to answer /x/policy) — see [_policy]. */
    private val trunkMissing: Boolean get() = _policy.value == null
    private var installJob: Job? = null
    private var autoInstallTried = false

    private var channel: UrbitChannel? = null
    private var loop: Job? = null

    // Per-call context. Guarded by single-threaded discipline: every
    // mutation happens inside `scope` (a single logical actor for v0).
    private val _ice = MutableStateFlow<List<IceServer>>(emptyList())

    /**
     * The STUN/TURN servers in play, as this ship advertises them.
     *
     * Exposed so the settings editor can show what a call will
     * actually use — an empty list means every call off the local
     * network fails, and that is worth being able to see.
     */
    val ice: StateFlow<List<IceServer>> = _ice.asStateFlow()

    private val iceServers: List<IceServer> get() = _ice.value
    private var callId: String? = null
    /** The id of the call in progress, for a platform that keys its own
     *  call UI by it (iOS CallKit). Null between calls. */
    val currentCallId: String? get() = callId
    private var peer: String? = null
    private var engine: CallEngine? = null
    /** True when we placed the call. Only the caller restarts ICE, so both sides never race offers. */
    private var isCaller = false
    private var restarting = false
    private var restartToken = 0
    // Completed when the peer's offer lands. A user can answer while
    // the ring is still going and the offer still in flight (slow
    // gather on the caller's side) — accept() awaits this instead of
    // racing it.
    private var pendingOffer = CompletableDeferred<SessionDesc>()
    /** The last line asked for, so a grant that outlives the ask timeout still joins. */
    private var lastAskKey: String? = null
    private var lastAskAtMs = 0L
    private var mediaWatch: Job? = null
    // Ended is a notice, not a call: it must never make us look busy.
    // It used to, and because it was only cleared by the overlay's
    // timer, a device whose UI wasn't composed (backgrounded phone,
    // failed first attempt) answered "busy" to every ring afterwards.
    private val isFree: Boolean
        get() = _state.value.let { it is CallUiState.None || it is CallUiState.Ended }

    // Bumped per call so a stale auto-clear can't wipe a newer one.
    private var endedToken = 0
    // Same idea for the ring watchdog: answering, ending, or starting
    // another call must disarm the one already in flight.
    private var ringToken = 0
    private var connectToken = 0
    private var tPlaced = 0L
    private var tOfferSent = 0L

    fun start() {
        if (loop != null) return
        started.update { it + this }
        loop = scope.launch { runLoop() }
        scope.launch {
            io.nisfeb.talon.util.NetworkChanges.events.collect {
                if (_state.value is CallUiState.Active && isCaller) tryIceRestart("network changed", mediaLost = false)
            }
        }
    }

    fun stop() {
        started.update { it - this }
        loop?.cancel()
        loop = null
        val ch = channel
        channel = null
        // A call placed or live as the app lets go of it is hung up on the
        // peer too: ended only here, they sat on a dead call until their
        // own watchdog gave up. A ring is left to our other devices.
        val id = callId
        val p = peer
        val live = _state.value is CallUiState.Outgoing || _state.value is CallUiState.Active
        endLocal("stopped")
        if (ch == null) return
        scope.launch {
            // Bounded: the ack would come down the stream just cancelled.
            if (live && id != null && p != null) withTimeoutOrNull(STOP_HANGUP_MS) {
                runCatching { ch.poke(TrunkWire.AGENT, TrunkWire.ACTION_MARK, TrunkWire.sendAction(p, TrunkSig.Hangup(id))) }
            }
            ch.deleteSoon(scope, timeoutMs = 3_000)
        }
    }

    /** Give [ch] up: never resumed, and ended on the ship so its watch does not clog. */
    private fun drop(ch: UrbitChannel) {
        ch.deleteSoon(scope)
        if (channel === ch) channel = null
    }

    private suspend fun runLoop() {
        var backoff = 2_000L
        // When the six reads last ran, and when a stream last heard
        // anything. ~ricsul dropped every stream at 45 s while it was
        // busy, and each reconnect read all six again, about a second
        // each, to the same answers.
        var readsAtMs = 0L
        var heardMs = 0L
        while (scope.isActive) {
            var openedMs = 0L
            runCatching {
                _connected.value = false
                // The last channel while the ship keeps it: eyre holds its
                // /calls watch and what came while the stream was down, and
                // replays that to a stream opened on it again.
                val kept = channel?.takeIf { !it.gone }
                val ch = kept ?: session.openChannel()
                channel = ch
                if (kept == null) lookedFor.clear()
                // Asks made on a channel given up are answered on it, never here.
                if (kept == null) unanswered.clear()
                val read = kept == null && shouldBootstrap(readsAtMs == 0L, readsAtMs, nowMs(), heardMs)
                // The six reads at once: one after another they held the
                // subscription, and with it every call, six round trips back.
                if (read) kotlinx.coroutines.coroutineScope {
                    listOf(
                        async {
                            // The ship's advertised ICE servers (its sidecar / its
                            // sponsor's). Best-effort: no config means Tier 0 only.
                            val ice = runCatching { ch.scry(TrunkWire.AGENT, "/ice") }
                                .onFailure { Log.w(TAG, "ice scry failed (Tier 0 only)", it) }
                                .getOrNull()
                            if (ice != null) {
                                _ice.value = TrunkWire.parseIce(ice)
                                Log.i(TAG, "ice config: ${iceServers.size} servers")
                            }
                            // Only a ship that answered it has none takes the default:
                            // a failed read, or an answer in another shape, replaced
                            // the servers someone had set, for every device on it.
                            // Guarded like every other step here. It is internally
                            // safe today, but a throw between opening the channel
                            // and subscribing is the worst failure this loop has:
                            // `channel` is already assigned, so pokes keep working
                            // and the ship looks reachable while no fact ever
                            // arrives again.
                            // Off the connect path: the poke's ack comes down the event
                            // stream, which is read only once this loop subscribes
                            // below, so waiting for it here held calls up for the
                            // poke's whole 15s timeout. It reads /ice again itself.
                            // Or one still on servers an earlier build gave it.
                            val retired = ice != null && defaults.retiresIce(iceServers)
                            if (ice is kotlinx.serialization.json.JsonArray && ice.isEmpty() || retired) {
                                scope.launch {
                                    runCatching { adoptDefaultIce(ch, replace = retired) }
                                        .onFailure { Log.w(TAG, "adopting default ice failed", it) }
                                }
                            }
                        },
                        async {
                            // No %trunk (or a desk predating policy) leaves this
                            // null, and the settings editor stays hidden.
                            runCatching { _policy.value = TrunkWire.parsePolicy(ch.scry(TrunkWire.AGENT, "/policy")) }
                                .onFailure {
                                    Log.w(TAG, "policy scry failed; hiding the editor", it)
                                    // eyre answers 404 for an agent that isn't there.
                                    // Anything else is a hiccup this loop retries on
                                    // its own, and must not trigger an install.
                                    if (it.message?.contains("HTTP 404") == true) autoInstallTrunk()
                                }
                        },
                        async {
                            // A ship running an older wire than we speak is the
                            // failure that looks like nothing happening: pokes
                            // gall cannot cast, switches that do not move. Say so
                            // instead.
                            runCatching {
                                val shipWire = TrunkWire.parseWireVersion(
                                    ch.scry(TrunkWire.AGENT, "/version"),
                                )
                                _wire.value = shipWire
                                if (shipWire < TrunkWire.WIRE_VERSION &&
                                    _install.value == TrunkInstall.Hidden
                                ) {
                                    Log.w(TAG, "ship speaks wire $shipWire; we speak ${TrunkWire.WIRE_VERSION}")
                                    _install.value =
                                        TrunkInstall.Outdated(shipWire, TrunkWire.WIRE_VERSION)
                                }
                            }.onFailure { Log.w(TAG, "version scry failed; assuming an old desk", it) }
                        },
                        async {
                            // A ship with no sidecar of its own gets the one this
                            // build ships with, so party lines work without any
                            // setup. Group admins can point their group elsewhere;
                            // a ship that already has an SFU is left alone.
                            runCatching {
                                val sfu = ch.scry(TrunkWire.AGENT, "/sfu") as? JsonObject
                                // Only a ship that answered it has none takes the default,
                                // and off the connect path, like the ICE above.
                                // So does one still on the sidecar an earlier build gave it.
                                val base = sfu?.get("base")?.jsonPrimitive?.content.orEmpty()
                                val none = sfu != null && sfu["configured"]?.jsonPrimitive?.content != "true"
                                if ((none || defaults.retires(base)) && defaults.sfuBase.isNotEmpty()) {
                                    _shipSfuBase.value = defaults.sfuBase
                                    scope.launch { adoptDefaultSfu(ch, was = base.takeUnless { none }.orEmpty()) }
                                } else {
                                    _shipSfuBase.value = base
                                }
                            }.onFailure { Log.w(TAG, "sfu scry failed", it) }
                        },
                        async {
                            runCatching {
                                val ours = session.shipName.orEmpty()
                                _rooms.value = TrunkWire.parseRooms(ch.scry(TrunkWire.AGENT, "/rooms"))
                                    .associateBy { "$ours/${it.name}" }
                            }.onFailure { Log.w(TAG, "rooms scry failed", it) }
                        },
                        async {
                            runCatching {
                                _invites.value = TrunkWire.parseLines(ch.scry(TrunkWire.AGENT, "/lines"))
                                    .associateBy { "${it.host}/${it.name}" }
                            }.onFailure { Log.w(TAG, "lines scry failed", it) }
                        },
                    ).forEach { it.await() }
                }
                if (read) readsAtMs = nowMs()
                ch.events().let { events ->
                    // A channel whose watch never went out is no use resumed.
                    if (kept == null) runCatching { ch.subscribe(TrunkWire.AGENT, TrunkWire.CALLS_PATH) }
                        .onFailure { drop(ch); throw it }
                    openedMs = nowMs()
                    heardMs = openedMs
                    _connected.value = true
                    // Acked in batches, as the main channel is: a PUT per
                    // event doubled what each fact cost the ship.
                    val acks = kotlinx.coroutines.channels.Channel<Long>(kotlinx.coroutines.channels.Channel.UNLIMITED)
                    scope.launch { io.nisfeb.talon.urbit.ackInBatches(acks) { ch.ack(it) } }
                    try {
                    events.collect { ev ->
                        heardMs = nowMs()
                        ev.id?.let {
                            ch.applied(it)
                            acks.trySend(it)
                        }
                        val body = ev.body as? JsonObject ?: return@collect
                        // Surface poke nacks — a silently-refused poke cost
                        // us a day of "the accept never arrives" debugging.
                        body["err"]?.let { Log.e(TAG, "channel error: $it") }

                        // A kicked or refused subscription is silent
                        // otherwise, and permanent: gall sends %kick,
                        // eyre turns it into {"response":"quit"} with no
                        // error text and no payload, and nothing here or
                        // in the channel layer ever asked again. The
                        // result is a client that pokes fine — so calls
                        // can still be placed — while no ring, accept or
                        // hangup ever arrives, until the app is killed.
                        // Tlon's agents kick subscribers during state
                        // migrations, and a nacked watch lands the same
                        // way, so this has to recover on its own.
                        when (body["response"]?.jsonPrimitive?.contentOrNull) {
                            "quit" -> {
                                Log.w(TAG, "calls subscription was kicked; resubscribing")
                                _connected.value = false
                                // Lost, the watch is not asked for again: a kept
                                // channel resumes without subscribing. Given up,
                                // the next pass is a new one that watches.
                                runCatching { ch.subscribe(TrunkWire.AGENT, TrunkWire.CALLS_PATH) }
                                    .onSuccess { _connected.value = true }
                                    .onFailure { Log.e(TAG, "resubscribe failed", it); drop(ch); throw it }
                                return@collect
                            }
                            "subscribe" -> {
                                val err = body["err"]
                                if (err != null && err !is kotlinx.serialization.json.JsonNull) {
                                    // Refused. Retrying the same path in a
                                    // tight loop would spin, so let the
                                    // outer reconnect back off instead.
                                    Log.e(TAG, "calls subscription refused: $err")
                                    drop(ch)
                                    throw IllegalStateException("calls watch refused: $err")
                                }
                                return@collect
                            }
                        }
                        val fact = body["json"] ?: return@collect
                        when (val up = TrunkWire.parseUpdate(fact)) {
                            is TrunkUpdate.Recv -> onSignal(up)
                            is TrunkUpdate.Handled -> {
                                dropAnswer(up.callId)
                                // Another of our devices answered or
                                // declined. Stop ringing — but only for
                                // the call we are actually ringing for,
                                // or a stale notice would silence a
                                // genuine incoming call that arrived
                                // since.
                                if (up.callId == callId &&
                                    _state.value is CallUiState.Incoming
                                ) {
                                    Log.i(TAG, "call ${up.callId} handled on another device")
                                    ringToken++
                                    callId = null
                                    peer = null
                                    _state.value = CallUiState.None
                                }
                            }
                            is TrunkUpdate.Ticket -> {
                                // Only the device that asked. A ship is
                                // one identity across many devices and
                                // they all see this fact, so without
                                // this a desktop joining dragged the
                                // phone onto the line too — two
                                // entries for one person, and two
                                // streams the listener has to pick
                                // between.
                                val key = "${up.from}/${up.ticket.name}"
                                trace?.invoke("ticket $key pending=${_pendingJoin.value}")
                                // A slow ship delivers the grant after the ask timed
                                // out; the person is still waiting, so a grant for a
                                // room this device asked for within the last couple of
                                // minutes is taken as well.
                                val late = lastAskKey == key && nowMs() - lastAskAtMs < LATE_GRANT_MS
                                if (_pendingJoin.value == key || late) {
                                    _pendingJoin.value = null
                                    lastAskKey = null
                                    if (late && _pendingJoin.value != key) Log.i(TAG, "late ticket for $key; joining anyway")
                                    onTicket?.invoke(up.from, up.ticket)
                                } else {
                                    Log.i(TAG, "ignoring ticket for $key; this device didn't ask")
                                }
                            }
                            is TrunkUpdate.Policy -> _policy.value = up.policy
                            // A room of our own changing announces to
                            // us as well, so the switch reflects the
                            // ship rather than a re-scry that races it.
                            is TrunkUpdate.Open -> {
                                val key = "${up.invite.host}/${up.invite.name}"
                                // An announcement answers any peek we had
                                // in flight — and retires the failure
                                // banner a slower earlier attempt left,
                                // which otherwise sat beside a working
                                // line until the chat was reopened.
                                pendingPeeks.update { it - key }
                                _peekFailed.value = _peekFailed.value - key
                                _lineAsks.update { it - key }
                                trunkHosts.update { it + up.invite.host }
                                _invites.value = _invites.value + (key to up.invite)
                                if (up.invite.host == session.shipName) refreshRooms()
                            }
                            is TrunkUpdate.Shut -> {
                                _invites.value = _invites.value - "${up.from}/${up.name}"
                                if (up.from == session.shipName) refreshRooms()
                            }
                            is TrunkUpdate.ListenLink ->
                                _listenLink.value = ListenLink(up.room, up.url, up.expiresSecs)
                            is TrunkUpdate.GuestInvite -> guestInvites.tryEmit(up)
                            is TrunkUpdate.AccessState ->
                                _roomAccess.value = _roomAccess.value +
                                    ("${up.from}/${up.name}" to up.access)
                            is TrunkUpdate.Present ->
                                _presence.value = _presence.value +
                                    ("${up.from}/${up.name}" to up.n)
                            is TrunkUpdate.OnLine -> {
                                val key = "${up.from}/${up.name}"
                                _onLine.value = _onLine.value + (key to up.who)
                                // The count travels with the names. A
                                // wire-9 host announces %on-line when a
                                // line's roster changes and never sends
                                // %present unasked, so a count left over
                                // from the last ask outlived the people
                                // it counted: the party tab's dot stayed
                                // lit after the line emptied, until some
                                // other surface happened to ask. Both
                                // numbers come off the same pruned map on
                                // the host, so the set's size is the
                                // count, not a guess at it.
                                _presence.value = _presence.value + (key to up.who.size)
                                // Not an answer to an ask of ours: the host pushed it,
                                // so it tells of every roster change and needs no
                                // polling. Counted, not timed: a slow host's answer,
                                // or one replayed on a resumed channel, still answers.
                                var answered = false
                                unanswered.update(key) { n -> answered = n != null; n?.minus(1)?.takeIf { it > 0 } }
                                if (!answered) announcers.add(up.from)
                            }
                            is TrunkUpdate.Recorders ->
                                _recording.value = _recording.value +
                                    ("${up.from}/${up.name}" to up.who)
                            is TrunkUpdate.Denied -> {
                                Log.w(
                                    TAG,
                                    "room " + up.name + " denied by " + up.from + ": " + up.why,
                                )
                                // A relay nack names only the host, not
                                // the room, so an empty name matches any
                                // ask outstanding against that host.
                                fun matches(k: String) = k == "${up.from}/${up.name}" ||
                                    (up.name.isEmpty() && k.startsWith("${up.from}/"))
                                val why = if (up.why == "host unreachable") {
                                    "the host couldn't be reached"
                                } else {
                                    up.why
                                }
                                // A named denial is the host's %trunk
                                // speaking. A nameless one is our own
                                // ship relaying a nack.
                                if (up.name.isNotEmpty()) trunkHosts.update { it + up.from }
                                // A nack answering a switch-on: the host
                                // has %trunk but couldn't take the poke.
                                // A nameless nack from a peek or join to
                                // the same host matches too.
                                _lineAsks.update { asks ->
                                    asks.mapValues { (k, v) ->
                                        if (v is LineAsk.Asking && matches(k)) LineAsk.Refused else v
                                    }
                                }
                                val peeked = pendingPeeks.value.filter(::matches)
                                if (peeked.isNotEmpty()) {
                                    pendingPeeks.update { it - peeked.toSet() }
                                    // "no such room" answering a peek is
                                    // not a failure — it is the host
                                    // saying this group has no line.
                                    // Every group chat peeks on open, so
                                    // bannering it painted red text over
                                    // healthy line-less groups the moment
                                    // trunk v15 made denials deliverable
                                    // at all. Silence is correct: the
                                    // icon's absence already says it.
                                    if (up.why != "no such room") {
                                        _peekFailed.value =
                                            _peekFailed.value + peeked.associateWith { why }
                                    }
                                }
                                when {
                                    // A denial settles the ask. Leaving
                                    // pendingJoin set meant a grant fact
                                    // fanned out by another device months
                                    // later dragged this one onto the
                                    // line too.
                                    _pendingJoin.value?.let(::matches) == true -> {
                                        // A relay nack names no room, so
                                        // take it from the ask we're
                                        // settling — the banner should
                                        // never name an empty line.
                                        val asked = _pendingJoin.value
                                        _pendingJoin.value = null
                                        // Refused: no grant is still to come.
                                        lastAskKey = null
                                        val name = up.name.ifEmpty {
                                            asked?.substringAfter('/').orEmpty()
                                        }
                                        onDenied?.invoke(name, why)
                                    }
                                    // A denial that settled a peek stays
                                    // in the peek lane: falling through
                                    // painted the sticky join-refusal
                                    // Failed bar for what was only the
                                    // client's automatic background
                                    // question.
                                    peeked.isNotEmpty() -> {}
                                    // Anything else this device did not
                                    // ask for gets no banner: a second
                                    // deny for a peek already settled
                                    // (pendingPeeks is a set, so two
                                    // chat mounts peeking the same room
                                    // collapse into one entry and the
                                    // second answer found nothing), a
                                    // fact fanned out from another of
                                    // our devices, or a nameless relay
                                    // reflection. Every one of those
                                    // painted "Party line: no such room"
                                    // over a healthy line-less group.
                                    else -> {}
                                }
                            }
                            null -> {}
                        }
                    }
                    } finally {
                        // What waits is acked as the stream ends.
                        acks.close()
                    }
                }
            }.onFailure {
                // Cancellation is the normal stop(); only a real failure
                // deserves a warning with a stack.
                if (it is kotlin.coroutines.cancellation.CancellationException) throw it
                Log.w(TAG, "signal loop ended", it)
            }
            // The channel stays for the next stream to resume; stop() and
            // drop() end it on the ship.
            if (!scope.isActive) break
            backoff = pauseAfterStream(backoff, if (openedMs != 0L) nowMs() - openedMs else null, 2_000L, CALLS_HEALTHY_MS)
            // Jittered: a ship restart drops every client at once, and a
            // fixed delay brings the whole fleet back on the same tick.
            // An answer waiting on its ring cannot sit out a long pause,
            // and its quick retries do not lengthen the ones after it.
            if (held.value.isNotEmpty()) {
                delay(jittered(ANSWER_RETRY_MS))
            } else {
                withTimeoutOrNull(jittered(backoff)) { held.first { it.isNotEmpty() } }
                backoff = (backoff * 2).coerceAtMost(60_000L)
            }
        }
    }

    // ── outbound actions ──────────────────────────────────────────

    fun placeCall(target: String) {
        scope.launch {
            if (offerInstallIfMissing()) return@launch
            if (!isFree) return@launch
            val id = Uuid.random().toString()
            callId = id
            peer = target
            isCaller = true
            tPlaced = nowMs()
            _state.value = CallUiState.Outgoing(target)
            armRingWatchdog()
            // Checked, not fire-and-forget: a ring that never left the
            // device used to play 45s of ringback and then blame the
            // callee with "no answer" for a call they never heard of.
            if (!pokeChecked(target, TrunkSig.Ring(id))) {
                if (callId == id) endLocal("couldn't reach your ship")
                return@launch
            }
            // The ack wait above can outlive the call (hangup, glare
            // adoption). A superseded coroutine must not open a mic —
            // and must close the one it opened, because endLocal has
            // already run for this call and will not run again.
            if (callId != id) return@launch
            // Gather while the far end rings (design D3: the slow parts overlap).
            val eng = engineProvider.create(iceServers)
            if (callId != id) {
                eng.close()
                return@launch
            }
            engine = eng
            _cameraFailed.value = false
            watchMedia(eng, target)
            runCatching { eng.createOffer() }
                .onSuccess { offer ->
                    // Still ours? A hangup during gathering (or a glare
                    // tie-break) supersedes this coroutine, and its
                    // stale offer must not poke — or worse, its stale
                    // failure must not end the NEXT call. The desktop
                    // engine makes that real: close() mid-gather leaves
                    // createOffer to throw a full 8s later.
                    if (callId != id) return@onSuccess
                    tOfferSent = nowMs()
                    Log.i(TAG, "Trunk metric: gather took ${tOfferSent - tPlaced}ms")
                    // A lost offer strands the callee ringing toward
                    // "no offer arrived" — end honestly instead.
                    if (!pokeChecked(target, TrunkSig.Offer(id, offer.sdp, offer.fingerprint)) &&
                        callId == id
                    ) {
                        endLocal("couldn't reach your ship")
                        poke(target, TrunkSig.Hangup(id))
                    }
                }
                .onFailure {
                    if (callId != id) return@onFailure
                    Log.e(TAG, "offer failed", it)
                    // Locally first — same rule as hangup(): the state
                    // change shouldn't wait on the poke's ack.
                    endLocal(it.message ?: "media error")
                    poke(target, TrunkSig.Hangup(id))
                }
        }
    }

    /** Answer the ringing call. [forCallId] pins which call the caller
     *  of this function meant — a notification action can outlive the
     *  ring it was posted for, and answering whatever rings *now*
     *  would accept a different caller. Null answers unconditionally
     *  (the in-app button, which renders live state). */
    fun accept(forCallId: String? = null) {
        scope.launch {
            val id = callId ?: return@launch
            if (forCallId != null && forCallId != id) {
                Log.i(TAG, "stale accept for $forCallId; ringing call is $id")
                return@launch
            }
            // Answering in-app reports "answered" to CallKit, which echoes
            // it back through the system answer handler. A second accept
            // built a second engine and sent a second SDP answer: the
            // first engine's mic kept sending while the second never
            // connected, so the peer heard us and we heard nothing.
            if (_state.value is CallUiState.Active) {
                Log.i(TAG, "accept ignored: call $id is already active")
                return@launch
            }
            trace?.invoke("accept $id")
            ringToken++ // answered: stop the give-up timer
            val from = peer ?: return@launch
            _state.value = CallUiState.Active(from, MediaState.Connecting, muted = false)
            armConnectWatchdog()
            val offer = runCatching {
                kotlinx.coroutines.withTimeout(20_000) { pendingOffer.await() }
            }.getOrElse {
                if (callId != id) return@launch
                Log.e(TAG, "no offer within 20s of answering")
                endLocal("no offer arrived")
                poke(from, TrunkSig.Hangup(id))
                return@launch
            }
            // The offer wait above is up to 20s, and Android's engine
            // provider can itself block on the mic-permission prompt —
            // the call may be long gone when either returns. A stale
            // engine here is a hot mic nothing will ever close.
            if (callId != id) return@launch
            val eng = engineProvider.create(iceServers)
            if (callId != id) {
                eng.close()
                return@launch
            }
            engine = eng
            _cameraFailed.value = false
            // A mute tapped while "Connecting…" hit a null engine and
            // only flipped the UI flag, so the strip showed MicOff with
            // a live mic. The strip is interactive for the whole offer
            // wait, so re-apply whatever it is showing.
            (_state.value as? CallUiState.Active)?.let { eng.setMuted(it.muted) }
            watchMedia(eng, from)
            runCatching { eng.acceptOffer(offer) }
                .onSuccess { answer ->
                    if (callId != id) return@onSuccess
                    if (!pokeChecked(from, TrunkSig.Accept(id, answer.sdp, answer.fingerprint)) &&
                        callId == id
                    ) {
                        endLocal("couldn't reach your ship")
                        poke(from, TrunkSig.Hangup(id))
                    }
                }
                .onFailure {
                    if (callId != id) return@onFailure
                    Log.e(TAG, "answer failed", it)
                    endLocal(it.message ?: "media error")
                    poke(from, TrunkSig.Hangup(id))
                }
        }
    }

    /** Take up an answer [answerSoon] holds for [id], if that call is here. */
    private fun takeHeldAnswer(id: String) {
        // The state before the id: a ring sets them the other way round.
        val s = _state.value
        if (callId != id) return
        // Answered in our own UI already: the hold is met, with nothing to do.
        if (s is CallUiState.Active) held.value[id]?.complete(true)
        // Only the one that completes it answers: a second accept is a second engine.
        else if (s is CallUiState.Incoming && held.value[id]?.complete(true) == true) accept(forCallId = id)
    }

    /** Decline the ringing call; [forCallId] as for [accept]. */
    fun reject(forCallId: String? = null) {
        scope.launch {
            val id = callId ?: return@launch
            if (forCallId != null && forCallId != id) return@launch
            val p = peer
            endLocal("declined")
            p?.let { poke(it, TrunkSig.Reject(id, "declined")) }
        }
    }

    /**
     * Hang up the call if one is placed or live, and say whether there
     * was one. For a control that ends "whatever is on": the call's
     * Ended notice is not a call, and a ring is not ours to end there.
     */
    fun hangupLive(): Boolean {
        val s = _state.value
        if (s !is CallUiState.Outgoing && s !is CallUiState.Active) return false
        hangup()
        return true
    }

    fun hangup() {
        scope.launch {
            val id = callId ?: return@launch
            val p = peer
            // End locally FIRST, then tell the far end. A poke now
            // waits for its ack (up to POKE_ACK_TIMEOUT_MS), so doing
            // this the other way round left the call on screen — and
            // the red button looking dead — for as long as the peer's
            // ship took to answer, or the full timeout if it never
            // did. Hanging up is a local decision; it doesn't need
            // anyone's permission.
            endLocal("hung up")
            p?.let { poke(it, TrunkSig.Hangup(id)) }
        }
    }

    /**
     * The live call's engine, or null between calls.
     *
     * Exposed only so the video surface can reach the platform's own
     * track — it is the one thing that cannot cross into commonMain.
     * Everything else about a call still goes through this controller.
     */
    val mediaEngine: CallEngine? get() = engine

    /**
     * Turn our camera on or off for the live call.
     *
     * No signalling: the video transceiver was negotiated in the first
     * offer, so this is a local track swap (see
     * [CallEngine.setCameraEnabled]). Silent when there is no call.
     */
    fun setCamera(on: Boolean) {
        val eng = engine ?: return
        scope.launch {
            val ok = eng.setCameraEnabled(on)
            if (!ok && on) Log.w(TAG, "the camera would not start")
            if (eng === engine) _cameraFailed.value = on && !ok
        }
    }

    /**
     * Reopen a running camera on the one now chosen
     * ([VideoDevices.selectCamera]). Off and on in one go: as two
     * [setCamera] calls they could land in either order. A camera that
     * is off, or has given way to a share, opens on the choice when it
     * next starts.
     */
    fun restartCamera() {
        val eng = engine ?: return
        scope.launch {
            val v = eng.video.value
            if (!v.localOn || v.sharing) return@launch
            eng.setCameraEnabled(false)
            val ok = eng.setCameraEnabled(true)
            if (!ok) Log.w(TAG, "the camera would not start")
            if (eng === engine) _cameraFailed.value = !ok
        }
    }

    private val _cameraFailed = MutableStateFlow(false)

    /** The last try to open the camera on this call failed: no camera, or it was refused. */
    val cameraFailed: StateFlow<Boolean> = _cameraFailed

    /** Flip our camera front to back on the live call, where the platform can. */
    fun switchCamera() {
        engine?.switchCamera()
    }

    /** What the live call could share; empty between calls. */
    suspend fun screenSources(): List<ScreenSource> = engine?.screenSources().orEmpty()

    /**
     * Share [source] on the live call, or stop with null. Like
     * [setCamera], no signalling. Runs on the controller's scope, so a
     * screen that closes midway doesn't cancel it; false when it failed.
     */
    suspend fun setScreenShare(source: ScreenSource?): Boolean {
        val eng = engine ?: return false
        val ok = scope.async { eng.setScreenShare(source) }.await()
        if (!ok && source != null) Log.w(TAG, "the screen share would not start")
        return ok
    }

    fun setMuted(muted: Boolean) {
        engine?.setMuted(muted)
        val cur = _state.value
        if (cur is CallUiState.Active) _state.value = cur.copy(muted = muted)
    }

    // ── recording a 1:1 call ──────────────────────────────────────

    /**
     * Posts a line in the DM with a peer and says whether our ship took
     * it. Set by each app root. A 1:1 call is recorded only once the
     * other person has been told in the chat (sneagan, 2026-10-17), as a
     * party line records only where the room sees a badge; null leaves
     * recording off.
     */
    @Volatile var recordingNotice: (suspend (peer: String, text: String) -> Boolean)? = null

    private val callRecorder = CallRecorder(TAG) { (_state.value as? CallUiState.Active)?.muted == true }

    /** Whether we are recording the live call. */
    val callRecording: StateFlow<Boolean> get() = callRecorder.recording

    /** The finished recording of a call, until the UI has dealt with it. */
    val lastCallRecording: StateFlow<RecordedCall?> get() = callRecorder.last

    fun clearLastCallRecording() = callRecorder.clearLast()

    /** Who the last recorded call was with, for its title. */
    @Volatile var lastCallPeer: String? = null
        private set

    /** Our own ship, as the recording files our voice. */
    val ourShip: String? get() = session.shipName

    /** A start in flight: a second tap while the notice goes must not send it twice. */
    @Volatile private var startingRecording = false

    /** [recordCall] on the controller's scope, so leaving the screen mid-notice still starts or refuses it; [onProblem] hears why not. */
    fun beginCallRecording(onProblem: (String) -> Unit) {
        scope.launch { recordCall()?.let(onProblem) }
    }

    /**
     * Record the live call: tell the peer in the chat first, and tap
     * both voices only once our ship has taken that. Null once
     * recording, else why not.
     */
    suspend fun recordCall(): String? {
        val p = peer
        val eng = engine
        val ourShip = session.shipName
        if (p == null || eng == null || ourShip == null) return "There is no call to record."
        val notice = recordingNotice ?: return "Recording isn't available here."
        if (callRecorder.isRecording || startingRecording) return null
        startingRecording = true
        val told = try {
            notice(p, RECORDING_ON)
        } catch (c: kotlinx.coroutines.CancellationException) {
            throw c
        } catch (t: Throwable) {
            Log.w(TAG, "the recording notice did not go", t)
            false
        } finally {
            startingRecording = false
        }
        if (!told) {
            // Not told now is often told later: a notice the ship could not
            // take waits in the queue and goes when it is back, saying a
            // call is recorded that never was. The stop goes after it, and
            // queues behind it, so the two arrive in order.
            // ponytail: a refused notice followed by a stop the ship takes
            // reaches the peer as a stray stop line. Withdrawing the queued
            // row instead needs a second hook from the app roots.
            scope.launch { runCatching { notice(p, RECORDING_OFF) } }
            return "Couldn't tell $p in your chat, so the call isn't being recorded."
        }
        // The call ended while the notice went: say it stopped, too.
        if (engine !== eng || peer != p) {
            scope.launch { runCatching { notice(p, RECORDING_OFF) } }
            return "The call ended."
        }
        if (!callRecorder.start()) return null
        eng.onPcm(callRecorder.sink(ourShip, isSelf = true), callRecorder.sink(p))
        Log.i(TAG, "recording the call with $p")
        return null
    }

    /** Stop recording the call: the audio goes to [lastCallRecording], and the peer is told. */
    fun stopRecordingCall() = finishCallRecording(peer)

    /** Every end of a call comes through here before the engine goes, so a recording is never stranded. */
    private fun finishCallRecording(p: String?) {
        if (!callRecorder.isRecording) return
        engine?.onPcm(null, null)
        lastCallPeer = p
        callRecorder.stop()
        val notice = recordingNotice
        if (p != null && notice != null) {
            scope.launch {
                if (!runCatching { notice(p, RECORDING_OFF) }.getOrDefault(false)) Log.w(TAG, "the stopped-recording notice did not go")
            }
        }
    }

    /** Clear a transient Ended banner. */
    fun dismissEnded() {
        if (_state.value is CallUiState.Ended) _state.value = CallUiState.None
    }

    // ── inbound signals ───────────────────────────────────────────

    /** Set by the party-line surface: a host granted us a room ticket. */
    /** (host, ticket): the host is needed to find the room the
     *  ticket belongs to, which is where the topic lives. */
    /** Ask the host how many are on [host]'s line [name] right now.
     *  The answer lands in [presence]. Fire-and-forget; a wire-5 host
     *  just nacks and presence stays absent. */
    suspend fun occupancyOf(host: String, name: String) {
        val ch = channel ?: return
        runCatching { ch.poke(TrunkWire.AGENT, TrunkWire.ACTION_MARK, TrunkWire.occupancyOfAction(host, name)) }
            .onFailure { Log.i(TAG, "occupancy-of declined (older host?): ${it.message}") }
    }

    /** Ask [host] who is on its line [name]; the answer lands in
     *  [onLine]. Wire 8 on our ship; an older host simply never answers. */
    suspend fun whoIsOn(host: String, name: String) {
        if (_wire.value < TrunkWire.WIRE_VERSION_WHO) return
        val ch = channel ?: return
        val key = "$host/$name"
        // Counted before the poke: the answer can come down the stream first.
        unanswered.update(key) { (it ?: 0) + 1 }
        runCatching { ch.poke(TrunkWire.AGENT, TrunkWire.ACTION_MARK, TrunkWire.whoIsOnAction(host, name)) }
            .onFailure {
                unanswered.update(key) { n -> n?.minus(1)?.takeIf { it > 0 } }
                Log.i(TAG, "who-is-on declined (older host?): ${it.message}")
            }
    }

    /** Tell [host] we connected to / left its line [name]. enterRoom
     *  doubles as a heartbeat; the host ages us out if we stop. */
    suspend fun enterRoom(host: String, name: String) {
        val ch = channel ?: return
        runCatching { ch.poke(TrunkWire.AGENT, TrunkWire.ACTION_MARK, TrunkWire.enterRoomAction(host, name)) }
            .onFailure { Log.i(TAG, "enter-room declined: ${it.message}") }
    }

    suspend fun leaveRoom(host: String, name: String) {
        val ch = channel ?: return
        runCatching { ch.poke(TrunkWire.AGENT, TrunkWire.ACTION_MARK, TrunkWire.leaveRoomAction(host, name)) }
            .onFailure { Log.i(TAG, "leave-room declined: ${it.message}") }
    }

    /** Tell [host] we started / stopped recording its line [name].
     *  startRecording doubles as a heartbeat; the host ages us out of
     *  the recorder set if we stop pinging. Fire-and-forget; a pre-
     *  wire-7 host just nacks and no badge appears. */
    suspend fun startRecording(host: String, name: String) {
        val ch = channel ?: return
        runCatching { ch.poke(TrunkWire.AGENT, TrunkWire.ACTION_MARK, TrunkWire.startRecordingAction(host, name)) }
            .onFailure { Log.i(TAG, "start-recording declined (older host?): ${it.message}") }
    }

    /**
     * Announce that we are recording (host, name) and keep saying so
     * until [recording] ends, or [endRecordingAnnounce].
     *
     * The heartbeat lives here, on the controller's own scope, rather
     * than in the screen that started it. Two bugs came from having it
     * in the chat slot: opening a DM disposed the effect, whose `finally`
     * told the room recording had stopped while the taps kept running,
     * and the room it announced to was whichever chat happened to be
     * open rather than the line being recorded. Both are captured here
     * once, at the moment recording starts.
     *
     * Ended with the recording, however that ends: stopped, the line
     * left or traded for another ([joinGranted]), admin rights lost. It
     * ran on until the result dialog closed, so the host showed us
     * recording a line we had left; with that chat off screen, for good.
     */
    fun beginRecordingAnnounce(host: String, name: String, recording: StateFlow<Boolean>) {
        recAnnounce?.cancel()
        recAnnounce = scope.launch {
            try {
                val beat = launch {
                    while (true) {
                        startRecording(host, name)
                        delay(recordHeartbeatMs)
                    }
                }
                recording.first { !it }
                beat.cancel()
            } finally {
                withContext(NonCancellable) { stopRecording(host, name) }
            }
        }
    }

    /** Stop announcing, and tell the room we stopped. */
    fun endRecordingAnnounce() {
        recAnnounce?.cancel()
        recAnnounce = null
    }

    /**
     * Tell the host we're on its line (host, name), keep saying so
     * until [line] ends, then tell it we left.
     *
     * Same lesson as [beginRecordingAnnounce]: this used to be an
     * effect in the chat slot keyed on the open group, so walking to
     * another group while still talking cancelled it, its `finally`
     * sent %left, and everyone's "N on the line" badge dropped by one
     * for someone who was still there. The line's own state is the
     * only thing that says whether we're on it. The occupancy ask
     * after each enter and the final leave is what lets our own badge
     * catch up within a second instead of at the next 20s poll.
     */
    fun beginPresenceAnnounce(host: String, name: String, line: StateFlow<PartyState>) {
        presenceAnnounce?.cancel()
        presenceAnnounce = scope.launch {
            // A rejoin waits for the old session to wind down before the
            // line reads Connecting, so callers that checked the state
            // once at ticket time never started this for anyone who had
            // left and come back, and the badge undercounted them. Wait
            // for the line to be on this room instead; give up if it
            // never is (the join was refused or superseded).
            val onThisRoom = withTimeoutOrNull(60_000) {
                line.first { st ->
                    (st is PartyState.Connecting && st.room == name) ||
                        (st is PartyState.Live && st.room == name)
                }
            } ?: return@launch
            try {
                val beat = launch {
                    var first = true
                    while (true) {
                        enterRoom(host, name) // doubles as heartbeat
                        // A host that pushes its roster (wire 9) sends the
                        // count with every change, so it is asked on the
                        // first beat and on leave only. One that does not
                        // is asked every beat (review B5-15).
                        if (first || !announces(host)) occupancyOf(host, name)
                        first = false
                        delay(presenceHeartbeatMs)
                    }
                }
                line.first { it is PartyState.Idle || it is PartyState.Failed }
                beat.cancel()
            } finally {
                withContext(NonCancellable) {
                    leaveRoom(host, name)
                    occupancyOf(host, name)
                }
            }
        }
    }

    suspend fun stopRecording(host: String, name: String) {
        val ch = channel ?: return
        runCatching { ch.poke(TrunkWire.AGENT, TrunkWire.ACTION_MARK, TrunkWire.stopRecordingAction(host, name)) }
            .onFailure { Log.i(TAG, "stop-recording declined: ${it.message}") }
    }

    /** Ask the host who is recording [host]'s line [name] right now.
     *  The answer lands in [recording]. */
    suspend fun recordersOf(host: String, name: String) {
        val ch = channel ?: return
        runCatching { ch.poke(TrunkWire.AGENT, TrunkWire.ACTION_MARK, TrunkWire.recordersOfAction(host, name)) }
            .onFailure { Log.i(TAG, "recorders-of declined (older host?): ${it.message}") }
    }

    var onTicket: ((String, TrunkTicket) -> Unit)? = null

    /** The line [joinGranted] last stepped onto, "host/name": a room is a slug, the same on two hosts. */
    private val _lineKey = MutableStateFlow<String?>(null)

    /** Observable form of [lineKey] so UI recomposes even when switching between two hosts with the same room slug. */
    val lineKeyFlow: StateFlow<String?> = _lineKey.asStateFlow()

    /** The line we were last granted, "host/name", or null. A chat is on
     *  the line only when its own host and room are this. */
    val lineKey: String? get() = _lineKey.value

    /**
     * Step [line] onto the line [ticket] from [host] grants: the
     * [onTicket] of both app roots. Off another group's line first.
     * Kept on it, its bar took this line's name, this join was dropped
     * because the line was busy, and its presence told that host we had
     * left a line we were still on. A grant for the line we are on is
     * nothing to do.
     */
    fun joinGranted(line: PartyLine, host: String, ticket: TrunkTicket, ourShip: String) {
        val key = "$host/${ticket.name}"
        val st = line.state.value
        val busy = st is PartyState.Connecting || st is PartyState.Live
        if (busy && _lineKey.value == key) return
        if (busy) line.leave()
        _lineKey.value = key
        line.join(ticket, ourShip)
        // The topic lives on the host's room, not in Galene.
        line.setTopic(lineFor(host, ticket.name)?.title.orEmpty())
        // Waits for the line to be on this room, so a rejoin, which winds
        // the old session down first, counts too.
        beginPresenceAnnounce(host, ticket.name, line.state)
    }

    /** Diagnostic sink: iOS points it at the on-device call trace
     *  (Documents/call-trace.txt) so a user can hand back the Kotlin
     *  side of a call, not just CallKit's. */
    var trace: ((String) -> Unit)? = null

    /** A host refused us a line. Surfaced so tapping the button always
     *  says something — silence reads as a broken button. */
    var onDenied: ((name: String, why: String) -> Unit)? = null

    /** Host a party line: [members] are the ships allowed to join and
     *  [admins] those allowed to reconfigure it. The agent announces
     *  it to each member. */
    suspend fun openRoom(
        name: String,
        title: String,
        members: List<String>,
        admins: List<String> = emptyList(),
    ) {
        val ch = channel ?: return
        runCatching {
            ch.poke(
                TrunkWire.AGENT, TrunkWire.ACTION_MARK,
                TrunkWire.openRoomAction(name, title, members, admins),
            )
        }.onFailure { Log.e(TAG, "open-room poke failed", it) }
    }

    /**
     * Reconfigure a line hosted by [host]. Works whether or not we are
     * the host: our ship relays it, and the host enforces membership
     * of its admin list. Setting [open] false closes the line.
     */
    suspend fun configureRoom(
        host: String,
        name: String,
        open: Boolean,
        listen: Boolean,
        sfu: SfuConfig? = null,
        keepSfu: Boolean = true,
        title: String = "",
        members: List<String> = emptyList(),
        admins: List<String> = emptyList(),
    ) {
        // On our own scope: backing out of the admin screen mid-poke
        // must neither drop the change nor strand the ask at "asking".
        scope.launch {
            val key = "$host/$name"
            // Only switching on a line another ship hosts waits on an
            // answer. Every other change clears what an earlier ask left.
            val ask = LineAsk.Asking().takeIf {
                open && host != session.shipName && lineFor(host, name) == null
            }
            _lineAsks.update { if (ask != null) it + (key to ask) else it - key }
            val ch = channel
            val sent = ch != null && runCatching {
                ch.poke(
                    TrunkWire.AGENT, TrunkWire.ACTION_MARK,
                    TrunkWire.configureRoomAction(
                        host, name, open, listen, sfu, keepSfu, title, members, admins,
                    ),
                    // Silence from our own ship would otherwise pass
                    // as sent, and the wait below would blame the host.
                    confirm = ask != null,
                )
            }.onFailure { Log.e(TAG, "configure-room poke failed", it) }.isSuccess
            if (ask != null) {
                if (!sent) {
                    _lineAsks.update { if (it[key] === ask) it + (key to LineAsk.OwnShip) else it }
                } else {
                    scope.launch {
                        delay(joinAskTimeoutMs)
                        _lineAsks.update {
                            if (it[key] !== ask) return@update it
                            it + (key to if (host in trunkHosts.value) LineAsk.Ignored else LineAsk.NoAnswer)
                        }
                    }
                }
            }
            // The host answers with an announcement; refresh our own view
            // too, for the case where the host is us.
            refreshRooms()
        }.join()
    }

    /**
     * Point this ship, which said it has no sidecar, at the build's
     * default. Never called for a ship that has been configured — a
     * user who set their own server keeps it.
     */
    private suspend fun adoptDefaultSfu(ch: UrbitChannel, was: String = "") {
        Log.i(TAG, if (was.isEmpty()) "no sidecar on this ship; adopting the built-in default" else "moving this ship off a retired sidecar")
        io.nisfeb.talon.util.runSuspendCatching {
            ch.poke(
                TrunkWire.AGENT, TrunkWire.ACTION_MARK,
                TrunkWire.setSfuAction(
                    defaults.sfuBase,
                    defaults.sfuGroup,
                    defaults.sfuKey,
                ),
            )
        }.onFailure {
            Log.w(TAG, "set-sfu poke failed", it)
            _shipSfuBase.compareAndSet(defaults.sfuBase, was)
        }
    }

    /**
     * Point this ship at the build's default STUN/TURN, but only if
     * it has none. Same contract as [adoptDefaultSfu]: a ship someone
     * configured keeps what they chose.
     *
     * Writing it to the ship rather than falling back locally is
     * deliberate — `/x/ice` is then right for every device signed
     * into this ship and for any other app sharing %trunk, and the
     * settings editor has one place to read and write.
     */
    private suspend fun adoptDefaultIce(ch: UrbitChannel, replace: Boolean = false) {
        if (!replace && iceServers.isNotEmpty()) return
        val fallback = TrunkWire.defaultIce(defaults)
        if (fallback.isEmpty()) return
        Log.i(TAG, "${if (replace) "retired ICE on this ship" else "no ICE on this ship"}; adopting ${fallback.size} built-in servers")
        runCatching {
            ch.poke(TrunkWire.AGENT, TrunkWire.ACTION_MARK, TrunkWire.setIceAction(fallback))
        }.onFailure {
            Log.w(TAG, "set-ice poke failed", it)
            return
        }
        // Only trust it once the ship confirms; a nacked poke that
        // still updated the flow would hide a broken desk behind a
        // settings screen that looks configured.
        runCatching { _ice.value = TrunkWire.parseIce(ch.scry(TrunkWire.AGENT, "/ice")) }
            .onFailure { Log.w(TAG, "ice re-scry after adopt failed", it) }
    }

    /**
     * Replace this ship's ICE servers. An empty list clears them, and
     * the build default is adopted again on the next connect.
     */
    suspend fun setIce(servers: List<IceServer>) {
        val ch = channel ?: return
        runCatching {
            ch.poke(TrunkWire.AGENT, TrunkWire.ACTION_MARK, TrunkWire.setIceAction(servers))
        }.onFailure {
            Log.e(TAG, "set-ice poke failed", it)
            return
        }
        runCatching { _ice.value = TrunkWire.parseIce(ch.scry(TrunkWire.AGENT, "/ice")) }
            .onFailure { Log.w(TAG, "ice re-scry failed", it) }
    }

    /** Re-read the lines this ship hosts. */
    suspend fun refreshRooms() {
        val ch = channel ?: return
        val ours = session.shipName.orEmpty()
        runCatching {
            _rooms.value = TrunkWire.parseRooms(ch.scry(TrunkWire.AGENT, "/rooms"))
                .associateBy { "$ours/${it.name}" }
        }.onFailure { Log.w(TAG, "rooms refresh failed", it) }
    }

    /** Turn anonymous listening on or off for a room we host. */
    suspend fun setRoomListen(name: String, listen: Boolean) {
        val ch = channel ?: return
        runCatching {
            ch.poke(
                TrunkWire.AGENT, TrunkWire.ACTION_MARK,
                TrunkWire.setRoomListenAction(name, listen),
            )
        }.onFailure { Log.e(TAG, "set-room-listen poke failed", it) }
    }

    /**
     * Ask for an anonymous listen link. The ship answers with a
     * %listen-link fact on [listenLink] — and answers with nothing at
     * all if the room's admins haven't enabled listening, which is the
     * refusal, not an error.
     */
    suspend fun shareRoom(
        host: String,
        name: String,
        ttlSecs: Int = DEFAULT_LISTEN_TTL_SECS,
    ) {
        val ch = channel ?: return
        runCatching {
            ch.poke(
                TrunkWire.AGENT, TrunkWire.ACTION_MARK,
                TrunkWire.shareRoomAction(host, name, ttlSecs),
            )
        }.onFailure { Log.e(TAG, "share-room poke failed", it) }
    }

    /**
     * Open a line of its own and make a link to it for people with no
     * ship ([seats] new guests over [ttlSecs] seconds), then hand it to
     * [deliver], which posts it. All of it runs on this controller's
     * scope: asked from a chat the user then leaves, the line is still
     * opened and its link still posted. Whatever fails, the line opened
     * for it is closed again, and the reason is thrown as
     * [GuestCallRefused].
     *
     * The line is opened plain, with no call server of its own: trunk
     * seats guests only on the ship's own (503 otherwise).
     * ponytail: nothing closes the line once its invite has expired;
     * that belongs in trunk, which knows when the last guest left.
     */
    suspend fun guestCall(
        title: String,
        seats: Int,
        ttlSecs: Int,
        speak: Boolean,
        answerTimeoutMs: Long = 15_000,
        deliver: suspend (GuestCall) -> Unit,
    ) {
        val ch = channel ?: throw GuestCallRefused("Not connected to your ship yet. Try again in a moment.")
        if (trunkMissing) throw GuestCallRefused("Your ship has no %trunk, which hosts calls.")
        if (_wire.value < TrunkWire.WIRE_VERSION_GUESTS) {
            throw GuestCallRefused("Your ship's %trunk is too old to seat guests. Update it and try again.")
        }
        if (_shipSfuBase.value.isEmpty()) throw GuestCallRefused("Your ship has no call server set up.")
        scope.async {
            val name = "call-" + kotlin.random.Random.nextBytes(6).joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
            // Listening before the poke: the answer can come first.
            val answer = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                withTimeoutOrNull(answerTimeoutMs) { guestInvites.first { it.room == name } }
            }
            var opened = false
            try {
                ch.poke(TrunkWire.AGENT, TrunkWire.ACTION_MARK, TrunkWire.openRoomAction(name, title, emptyList()))
                opened = true
                ch.poke(TrunkWire.AGENT, TrunkWire.ACTION_MARK, TrunkWire.inviteGuestsAction(name, speak, ttlSecs, seats))
                val inv = answer.await() ?: throw GuestCallRefused("Your ship did not answer. No call was made.")
                val origin = runCatching { TrunkWire.parseGuestsOrigin(ch.scry(TrunkWire.AGENT, "/guests")) }.getOrDefault("")
                deliver(GuestCall(name, inv.path, origin, inv.expiresSecs, inv.uses))
                runCatching { refreshRooms() }
            } catch (e: Throwable) {
                answer.cancel()
                if (opened) withContext(NonCancellable) {
                    runCatching { ch.poke(TrunkWire.AGENT, TrunkWire.ACTION_MARK, TrunkWire.closeRoomAction(name)) }
                }
                Log.w(TAG, "guest call not made: ${e::class.simpleName}")
                throw when (e) {
                    is GuestCallRefused, is kotlinx.coroutines.CancellationException -> e
                    is PokeNacked -> GuestCallRefused(
                        if (opened) "Your ship refused the invite. It keeps at most 64 open at once." else "Your ship refused to open a line.",
                    )
                    else -> GuestCallRefused("The call's link could not be posted. No call was left open.")
                }
            }
        }.await()
    }

    /**
     * True when we asked the user to install %trunk instead of doing
     * what they wanted. Checked before placing a call or joining a
     * line — the two things that need the desk.
     */
    private fun offerInstallIfMissing(): Boolean {
        if (!trunkMissing) return false
        if (_install.value == TrunkInstall.Hidden) _install.value = TrunkInstall.Offered
        return true
    }

    fun dismissInstall() { _install.value = TrunkInstall.Hidden }

    /**
     * Install %trunk from the publisher on the user's say-so. The
     * dialog shows progress and the reason if it fails. The poke
     * returns as soon as %kiln accepts it, but the desk arrives over
     * ames afterwards, so success means "the agent answers a scry",
     * not "the poke acked".
     */
    fun installTrunk(publisher: String = TrunkWire.PUBLISHER) {
        _install.value = TrunkInstall.Installing
        startInstall(publisher)
    }

    /**
     * Install %trunk with no dialog while it works, but with the usual
     * dialog if it fails. For a fresh comet's first login, where the
     * desk is expected to arrive and only a problem is worth a word.
     * Joins an install already under way rather than starting another.
     */
    fun installTrunkQuietly(publisher: String = TrunkWire.PUBLISHER) {
        surfaceInstallFailure = true
        startInstall(publisher)
    }

    private var surfaceInstallFailure = false

    /**
     * Install %trunk without asking, once per login, when the ship
     * plainly hasn't got it. Calls used to wait for the first tap on a
     * call button and then stop to ask; a ship that has never had the
     * desk gets it on the way in instead. Quiet on failure: the first
     * call or join then raises the usual offer, with the reason.
     */
    private fun autoInstallTrunk() {
        if (autoInstallTried) return
        autoInstallTried = true
        Log.i(TAG, "no %trunk on this ship; installing from " + TrunkWire.PUBLISHER)
        startInstall(TrunkWire.PUBLISHER)
    }

    /** One install at a time. A tap on Install while the quiet one is
     *  running just makes it visible rather than starting a second. */
    private fun startInstall(publisher: String) {
        if (installJob?.isActive == true) return
        installJob = scope.launch {
            val why = runInstall(publisher)
            when {
                why == null -> _install.value = TrunkInstall.Hidden
                _install.value is TrunkInstall.Installing || surfaceInstallFailure ->
                    _install.value = TrunkInstall.Failed(why)
                else -> Log.w(TAG, "quiet %trunk install did not complete: $why")
            }
            surfaceInstallFailure = false
        }
    }

    /** The install itself. Null on success, otherwise why not. */
    private suspend fun runInstall(publisher: String): String? {
        val ch = channel ?: return "not connected to your ship"
        val (app, mark, body) = TrunkWire.installTrunkPoke(publisher)
        val poked = runCatching { ch.poke(app, mark, body) }
            .onFailure { Log.e(TAG, "kiln-install poke failed", it) }
            .isSuccess
        if (!poked) return "your ship refused the install"
        // Poll rather than guess a duration: a desk can take a
        // while to come over ames, and there is no fact to await.
        val started = nowMs()
        val deadline = started + INSTALL_TIMEOUT_MS
        var revived = false
        while (nowMs() < deadline) {
            delay(3_000)
            // A ship that previously removed %trunk keeps the desk
            // suspended, and installing re-syncs it without
            // starting it. Nudge it once, halfway in, rather than
            // waiting out the whole timeout for nothing.
            if (!revived && nowMs() - started > INSTALL_REVIVE_AFTER_MS) {
                revived = true
                val (rApp, rMark, rBody) = TrunkWire.reviveTrunkPoke()
                runCatching { ch.poke(rApp, rMark, rBody) }
                    .onFailure { Log.i(TAG, "revive poke declined (usually fine): " + it.message) }
            }
            val got = runCatching {
                TrunkWire.parsePolicy(ch.scry(TrunkWire.AGENT, "/policy"))
            }.getOrNull()
            if (got != null) {
                _policy.value = got
                Log.i(TAG, "%trunk installed from " + publisher)
                // Its wire, read again: it was 0 at connect, before the desk
                // came, and calls (the profile's Call) and the move to the
                // ship's own pushes both wait on it.
                runCatching { _wire.value = TrunkWire.parseWireVersion(ch.scry(TrunkWire.AGENT, "/version")) }
                runCatching { session.ourPatp }.getOrNull()?.let { TrunkArrivals.arrived(it) }
                return null
            }
        }
        // Deliberately not "check your ship can reach X". A poke is
        // fire-and-forget over the channel — we never see its ack —
        // so this branch cannot distinguish a refused install from
        // a slow one, and it used to assert the one diagnosis we
        // have no evidence for.
        return "%trunk hasn't arrived from $publisher yet. It may still be " +
            "on its way — check with |vats %trunk in the dojo."
    }

    /**
     * Change who may ring us. Each edit is a poke; the agent echoes the
     * whole policy back on /calls, so [policy] updates from the fact
     * rather than optimistically here — that keeps every device on the
     * ship showing the same thing.
     */
    suspend fun setCallMode(mode: CallPolicy.Mode) =
        pokePolicy("set-call-mode", TrunkWire.setCallModeAction(mode))

    suspend fun setAllowed(peer: String, allowed: Boolean) =
        pokePolicy("allow", TrunkWire.allowAction(peer, allowed))

    suspend fun setBlocked(peer: String, blocked: Boolean) =
        pokePolicy("block", TrunkWire.blockAction(peer, blocked))

    private suspend fun pokePolicy(what: String, action: kotlinx.serialization.json.JsonElement) {
        val ch = channel ?: return
        runCatching { ch.poke(TrunkWire.AGENT, TrunkWire.ACTION_MARK, action) }
            .onFailure { Log.e(TAG, "$what poke failed", it) }
    }

    /**
     * Ask [host] whether it hosts a line called [name].
     *
     * Cheap and idempotent: the host answers with the announcement a
     * member would have received, which lands in [invites] exactly as
     * a pushed one does, or with a denial that costs nothing. Safe to
     * fire on opening a group — it mints no token and joins nothing.
     */
    /**
     * Hosts we asked and could not reach, by "host/name".
     *
     * A peek needs wire 2 on *both* ships: ours to send it, and the
     * host's to understand it. An older host receives a room-sig
     * carrying a variant its type has no case for, the mark fails to
     * cast, and the poke nacks — so the answer never comes and the
     * line stays invisible with nothing to explain why. This is that
     * explanation, kept so the UI can say it.
     */
    private val _peekFailed = MutableStateFlow<Map<String, String>>(emptyMap())
    val peekFailed: StateFlow<Map<String, String>> = _peekFailed.asStateFlow()

    /** Lines looked for since this connect; each opening of a group looked anew. */
    private val lookedFor = io.nisfeb.talon.util.ConcurrentSet<String>()

    /**
     * Ask [host] whether its line [name] exists, while we hold no room or
     * invite for it: a few widening tries (an ames round trip to a sleeping
     * host can miss one), once a connect rather than on every opening of
     * the group. A member whose ship had no %trunk when the host announced
     * never heard of the line; before this the only cure was an admin
     * toggling it off and on.
     */
    suspend fun lookForLine(host: String, name: String) {
        val key = "$host/$name"
        if (lookedFor.contains(key)) return
        var wait = 2_000L
        repeat(PEEK_ATTEMPTS) { attempt ->
            if (_rooms.value.containsKey(key) || _invites.value.containsKey(key)) return
            peekRoom(host, name)
            if (attempt < PEEK_ATTEMPTS - 1) {
                delay(wait)
                wait *= 3
            }
        }
        lookedFor.add(key)
    }

    suspend fun peekRoom(host: String, name: String) {
        val ch = channel ?: return
        val key = "$host/$name"
        try {
            pendingPeeks.update { it + key }
            ch.poke(TrunkWire.AGENT, TrunkWire.ACTION_MARK, TrunkWire.peekRoomAction(host, name))
            _peekFailed.value = _peekFailed.value - key
        } catch (t: kotlinx.coroutines.CancellationException) {
            pendingPeeks.update { it - key }
            // Navigating away while the ack is in flight cancels this
            // coroutine — it says nothing about the host. Recording it
            // was the bug users saw as a permanent "Party line: The
            // coroutine scope left the composition" banner: peekFailed
            // outlives the screen, so the internal message came back
            // every time the chat reopened.
            throw t
        } catch (t: Throwable) {
            // A nack here is information, not noise: our own ship
            // refusing the action means our desk is too old, and the
            // host refusing means theirs is. But the banner gets a
            // sentence we wrote, never t.message — a Ktor timeout's
            // message is a URL and a config dump, and rc31 shipped it
            // verbatim above people's pinned messages.
            // This poke goes to our OWN ship — the host only hears
            // about it later, over ames. So a nack here is our desk
            // refusing the action (bad-key = it predates %peek-room),
            // never the host's answer; blaming "$host is running an
            // older Trunk" pointed users at the one ship that had
            // done nothing wrong. The host's side arrives async as an
            // %open or %denied fact and is handled there.
            pendingPeeks.update { it - key }
            val why = when {
                t is PokeNacked && t.reason.contains("bad-key") ->
                    "your ship's Trunk is too old to ask — update %trunk"
                t is PokeNacked -> "your ship declined to ask"
                else -> "your ship didn't answer in time"
            }
            Log.w(TAG, "peek $key failed: $why (${t.message})")
            _peekFailed.value = _peekFailed.value + (key to why)
        }
    }

    /**
     * Role gates per room, keyed "~host/name", fed by %access-state
     * facts — the host's answer to every one of the three role
     * actions below. Empty until [getRoomAccess] (or an edit) asks.
     */
    private val _roomAccess = MutableStateFlow<Map<String, RoomAccess>>(emptyMap())
    val roomAccess: StateFlow<Map<String, RoomAccess>> = _roomAccess.asStateFlow()

    /** Live occupancy per line, keyed "~host/name" — how many are on
     *  the line right now, for the "N on the line" chip a non-joined
     *  viewer sees. Fed by %present facts (wire 6). */
    private val _presence = MutableStateFlow<Map<String, Int>>(emptyMap())
    val presence: StateFlow<Map<String, Int>> = _presence.asStateFlow()

    /** "host/name" → ships on that line, per the host's last %on-line
     *  answer (wire 8). Only lines we asked about via [whoIsOn]. */
    private val _onLine = MutableStateFlow<Map<String, Set<String>>>(emptyMap())
    val onLine: StateFlow<Map<String, Set<String>>> = _onLine.asStateFlow()

    /** Who-is-on asks not yet answered, per "host/name": an %on-line with none waiting is a push. */
    private val unanswered = io.nisfeb.talon.util.ConcurrentMap<String, Int>()
    private val announcers = io.nisfeb.talon.util.ConcurrentSet<String>()

    /** Hosts seen pushing a roster nobody asked for (wire 9): asked once, then heard. */
    fun announces(host: String): Boolean = announcers.contains(host)

    /** Per line ("~host/name"), the ships recording it right now, for
     *  the recording badge every member on the line sees. Fed by
     *  %recorders facts (wire 7). */
    /** The live recording-announce heartbeat, if we are recording. */
    private var recAnnounce: Job? = null
    /** The live presence heartbeat, while we are on a line. */
    private var presenceAnnounce: Job? = null

    private val _recording = MutableStateFlow<Map<String, Set<String>>>(emptyMap())
    val recording: StateFlow<Map<String, Set<String>>> = _recording.asStateFlow()

    /**
     * Why the last role action failed, or null. Only the wire-5 role
     * pokes write it: a host desk that predates roles can't cast the
     * action mark and nacks, and the admin screen shows this instead
     * of a switch that silently snaps back. Cleared by
     * [dismissRoleError] and by the next role change that succeeds; a
     * read going through says nothing about a change that did not.
     */
    private val _roleError = MutableStateFlow<String?>(null)
    val roleError: StateFlow<String?> = _roleError.asStateFlow()

    fun dismissRoleError() { _roleError.value = null }

    /** Set who may join / speak on [host]'s line. Null = everyone.
     *  The host answers with an %access-state fact → [roomAccess]. */
    suspend fun setRoomAccess(
        host: String,
        name: String,
        joinRoles: List<String>?,
        speakRoles: List<String>?,
    ) = pokeRoles(
        "set-room-access",
        TrunkWire.setRoomAccessAction(host, name, joinRoles, speakRoles),
    )

    /** Mute (or unmute) [who] on [host]'s line — moderation. */
    suspend fun moderateMember(host: String, name: String, who: String, mute: Boolean) {
        // A guest has no @p, and the host keeps mutes by @p: an op's mute
        // of a guest stays with Galene, for as long as the guest is on.
        if (io.nisfeb.talon.comet.isGuestName(who)) return
        pokeRoles("moderate-member", TrunkWire.moderateMemberAction(host, name, who, mute))
    }

    /** Ask [host] for a room's gates; the answer lands in [roomAccess]. */
    suspend fun getRoomAccess(host: String, name: String) =
        pokeRoles("get-room-access", TrunkWire.getRoomAccessAction(host, name), read = true)

    private suspend fun pokeRoles(what: String, action: kotlinx.serialization.json.JsonElement, read: Boolean = false) {
        val ch = channel
        if (ch == null) {
            // A silent no-op here read as "saved" in the admin UI.
            _roleError.value = "not connected to your ship"
            return
        }
        try {
            ch.poke(TrunkWire.AGENT, TrunkWire.ACTION_MARK, action)
            if (!read) _roleError.value = null
        } catch (t: kotlinx.coroutines.CancellationException) {
            // Navigating away mid-ack says nothing about the host.
            throw t
        } catch (t: Throwable) {
            Log.e(TAG, "$what poke failed", t)
            _roleError.value = if (t is PokeNacked) {
                // Our own ship acks these pokes; a remote wire-4 host
                // just drops the sig, which no ack ever reports.
                "your ship's %trunk doesn't support roles yet"
            } else {
                "your ship didn't answer"
            }
        }
    }

    /**
     * Bind a room we host to a Tlon group, so its roster mirrors the
     * group's from now on. Wire 4+; callers gate on [wire].
     */
    suspend fun bindRoom(name: String, groupFlag: String?) {
        val ch = channel ?: return
        runCatching {
            ch.poke(
                TrunkWire.AGENT, TrunkWire.ACTION_MARK,
                TrunkWire.bindRoomAction(name, groupFlag),
            )
        }.onFailure { Log.w(TAG, "bind-room poke failed", it) }
    }

    /** Ask [host] to let us onto its party line. */
    suspend fun joinRoom(host: String, name: String) {
        if (offerInstallIfMissing()) return
        val ch = channel ?: return
        // Claim the answer before asking: the grant comes back as a
        // fact every device of this ship can see.
        val key = "$host/$name"
        val token = ++joinToken
        trace?.invoke("joinRoom $key (call=${_state.value::class.simpleName})")
        _pendingJoin.value = key
        lastAskKey = key
        lastAskAtMs = nowMs()
        // Cancelled is not declined (as peekRoom and pokeRoles have it).
        io.nisfeb.talon.util.runSuspendCatching {
            ch.poke(
                TrunkWire.AGENT, TrunkWire.ACTION_MARK,
                TrunkWire.joinRoomAction(host, name),
            )
        }.onFailure {
            // Never asked; nothing can ever answer.
            _pendingJoin.value = null
            lastAskKey = null
            Log.e(TAG, "join-room poke failed", it)
            onDenied?.invoke(name, "your ship declined to ask")
        }
        // The grant rides ames; a sleeping host answers in seconds to
        // never. Give the ask a deadline so the pending indicator
        // can't sit forever, and so a grant provoked much later (by
        // another device's ask) can't drag this one onto the line.
        scope.launch {
            delay(joinAskTimeoutMs)
            if (joinToken == token && _pendingJoin.value == key) {
                _pendingJoin.value = null
                onDenied?.invoke(name, "the host didn't answer")
            }
        }
    }

    /** Withdraw a pending ask — the bar's cancel while "asking…". The
     *  grant may still arrive; with the claim cleared it is ignored,
     *  exactly like a grant another device asked for. */
    fun cancelJoin() {
        joinToken++
        _pendingJoin.value = null
        // Or a grant within LATE_GRANT_MS still took the line.
        lastAskKey = null
    }

    /** Disarms a superseded ask's deadline, ringToken-style. */
    private var joinToken = 0

    private suspend fun onSignal(recv: TrunkUpdate.Recv) {
        val sig = recv.sig
        when (sig) {
            is TrunkSig.Ring -> {
                // Declined from the notification before it rang here.
                if (sig.id in declinedHere.value) {
                    Log.i(TAG, "ring ${sig.id} was declined here already")
                    if (takeUntold(sig.id)) scope.launch { poke(recv.from, TrunkSig.Reject(sig.id, "declined")) }
                    return
                }
                // Glare: a ring FROM the ship we are currently dialing
                // is unambiguous mutual intent, not a busy signal.
                // Ignoring it (as any other mid-call ring is ignored)
                // meant two people dialing each other both sat through
                // the full ring timeout and both got "no answer". Tie-
                // break deterministically: the lexicographically lower
                // ship abandons its own attempt and takes the incoming
                // ring; the higher one keeps ringing and is answered.
                val cur = _state.value
                if (cur is CallUiState.Outgoing && recv.from == peer) {
                    val ours = session.shipName.orEmpty()
                    if (ours >= recv.from) return
                    Log.i(TAG, "glare with ${recv.from}; adopting their ring")
                    val oldId = callId
                    connectToken++
                    mediaWatch?.cancel()
                    mediaWatch = null
                    engine?.close()
                    engine = null
                    // Their other devices may be ringing for our
                    // abandoned call — tell them it's over.
                    oldId?.let { old ->
                        scope.launch { poke(recv.from, TrunkSig.Hangup(old)) }
                    }
                    callId = sig.id
                    // Theirs now, so they restart ice, not us: still the
                    // caller here, a network change sent a restart offer
                    // they ignore, and the call ended 25 s later.
                    isCaller = false
                    pendingOffer = CompletableDeferred()
                    _state.value = CallUiState.Incoming(recv.from)
                    armRingWatchdog()
                    takeHeldAnswer(sig.id)
                    return
                }
                if (!isFree) {
                    // Stay silent rather than replying busy.
                    //
                    // A ship is one identity across many devices, and
                    // every one of them gets this ring — that is the
                    // point. Rejecting would speak for all of them: a
                    // phone mid-call would cancel a ring the desktop
                    // was about to answer, which is how "it just says
                    // busy" happened even when a device was visibly
                    // ringing. Whoever is free answers; if nobody does,
                    // the caller's own ring watchdog ends it.
                    Log.i(TAG, "ignoring ring from " + recv.from + "; this device is " + _state.value)
                    return
                }
                callId = sig.id
                peer = recv.from
                isCaller = false
                pendingOffer = CompletableDeferred()
                _state.value = CallUiState.Incoming(recv.from)
                armRingWatchdog()
                takeHeldAnswer(sig.id)
            }
            is TrunkSig.Offer -> {
                if (sig.id != callId) return
                // Answering makes the call Active before its first offer
                // lands (the caller gathers only once the ring is acked),
                // so Active alone is not a restart; an offer after the
                // first one is. A quick answer's offer taken for a
                // restart was dropped, and the call died of "no offer".
                val cur = _state.value
                if (cur is CallUiState.Active && pendingOffer.isCompleted) {
                    // Media that never came up here lost the race to answer:
                    // another of our devices answered too, and the caller
                    // took its accept. Answering the restart gave the caller
                    // this device's answer over the one it was talking to.
                    // ponytail: a restart before even the winner's media is
                    // up goes unanswered too, and the call rests on its first
                    // negotiation. A wire that says whose accept won is the fix.
                    if (cur.connectedAtMs == 0L) {
                        Log.i(TAG, "restart offer for ${sig.id} ignored: its media never came up here")
                        return
                    }
                    // The caller restarted ICE after a network change:
                    // answer in place on the live engine.
                    if (sdpFingerprint(sig.sdp) != sig.fpr) {
                        Log.e(TAG, "fingerprint mismatch on ice restart from ${recv.from}")
                        endCall("security error")
                        return
                    }
                    val eng = engine ?: return
                    scope.launch {
                        runCatching { eng.acceptOffer(SessionDesc(sig.sdp, sig.fpr)) }
                            .onSuccess { ans -> poke(recv.from, TrunkSig.Accept(sig.id, ans.sdp, ans.fingerprint)) }
                            .onFailure { Log.e(TAG, "ice restart answer failed", it) }
                    }
                    return
                }
                // Cross-check the signaled fingerprint against the SDP's own
                // a=fingerprint line — catches a tampered relay.
                // ponytail: v0 verifies signaling consistency; pinning the
                // live DTLS handshake to fpr lands with the engine work.
                if (sdpFingerprint(sig.sdp) != sig.fpr) {
                    Log.e(TAG, "fingerprint mismatch from ${recv.from} — dropping call")
                    poke(recv.from, TrunkSig.Reject(sig.id, "fingerprint mismatch"))
                    endLocal("security error")
                    return
                }
                pendingOffer.complete(SessionDesc(sig.sdp, sig.fpr))
            }
            is TrunkSig.Accept -> {
                if (sig.id != callId) return
                if (_state.value is CallUiState.Active && restarting) {
                    // The answer to our ICE restart offer.
                    if (sdpFingerprint(sig.sdp) != sig.fpr) {
                        endCall("security error")
                        return
                    }
                    val eng = engine ?: return
                    scope.launch {
                        runCatching { eng.setAnswer(SessionDesc(sig.sdp, sig.fpr)) }
                            .onFailure { Log.e(TAG, "ice restart setAnswer failed", it) }
                    }
                    return
                }
                // Only the first accept transitions the call. Every
                // callee device rings and the handled-elsewhere
                // suppression is asynchronous, so two of them answering
                // within an ames round trip sends two accepts with the
                // same id — and the second used to knock a live call
                // back to Connecting and then drop it when libwebrtc
                // refused the duplicate remote description.
                if (_state.value !is CallUiState.Outgoing) {
                    Log.i(TAG, "duplicate accept for ${sig.id} ignored")
                    return
                }
                if (sdpFingerprint(sig.sdp) != sig.fpr) {
                    Log.e(TAG, "fingerprint mismatch from ${recv.from} — dropping call")
                    endCall("security error")
                    return
                }
                Log.i(TAG, "Trunk metric: offer→answer RTT ${nowMs() - tOfferSent}ms")
                val eng = engine ?: return
                _state.value = CallUiState.Active(recv.from, MediaState.Connecting, muted = false)
                armConnectWatchdog()
                runCatching { eng.setAnswer(SessionDesc(sig.sdp, sig.fpr)) }
                    .onFailure {
                        Log.e(TAG, "setAnswer failed", it)
                        endCall("media error")
                    }
            }
            is TrunkSig.Reject -> {
                // An old desk's relay nack can't echo the call id — it
                // wasn't in the wire — so it rejects as id "unknown".
                // Coming from the ship we are calling, that can only
                // mean our signaling never got through (no %trunk, or
                // unreachable); dropping it left the caller hearing
                // ringback for the full timeout and then a "no answer"
                // that blamed the callee.
                val unreachable = sig.id == "unknown" && recv.from == peer &&
                    (_state.value is CallUiState.Outgoing || _state.value is CallUiState.Active)
                if (sig.id != callId && !unreachable) return
                endLocal(
                    when {
                        sig.reason == "unreachable" || unreachable -> "couldn't be reached"
                        sig.reason == "busy" -> "busy"
                        else -> "declined"
                    },
                )
            }
            is TrunkSig.Hangup -> {
                dropAnswer(sig.id)
                if (sig.id != callId) return
                endLocal("ended")
            }
        }
    }

    /** Give up on a call that never finishes connecting. Only a call
     *  with live media is allowed to hold the device indefinitely —
     *  anything else eventually frees it, so no sequence of failures
     *  can leave a device permanently "busy". */
    private fun armConnectWatchdog() {
        val token = ++connectToken
        scope.launch {
            delay(connectTimeoutMs)
            if (connectToken != token) return@launch
            if (_state.value is CallUiState.Active && !mediaLive()) {
                Log.w(TAG, "media never connected after ${connectTimeoutMs}ms")
                giveUp("couldn't connect")
            }
        }
    }

    /**
     * Whether the call's media is up now, as its engine has it. Not
     * [CallUiState.Active.media]: Failed never reaches that copy (it goes
     * to [tryIceRestart]), so a path lost mid-call still read Live there,
     * the give-up never came, and the call held the mic and the device
     * until somebody hung up.
     */
    private fun mediaLive(): Boolean = engine?.state?.value == MediaState.Live

    private fun watchMedia(eng: CallEngine, withPeer: String) {
        mediaWatch?.cancel()
        mediaWatch = scope.launch {
            eng.state.collect { media ->
                when (media) {
                    MediaState.Live -> {
                        connectToken++ // connected: stop the give-up timer
                        restarting = false
                        if (tPlaced != 0L) {
                            Log.i(TAG, "Trunk metric: place→live ${nowMs() - tPlaced}ms")
                        }
                        val cur = _state.value
                        if (cur is CallUiState.Active) {
                            _state.value = cur.copy(
                                media = media,
                                connectedAtMs = if (cur.connectedAtMs == 0L) nowMs() else cur.connectedAtMs,
                            )
                        }
                    }
                    MediaState.Failed -> {
                        // Before the call is Active, the offer/answer
                        // path is mid-flight and fails with the
                        // engine's own message — the actionable one
                        // (the unavailable-engine says how to fix the
                        // mic). Ending here first replaced it with a
                        // generic "connection failed".
                        if (_state.value is CallUiState.Active) tryIceRestart("media failed", mediaLost = true)
                    }
                    else -> {
                        val cur = _state.value
                        if (cur is CallUiState.Active) _state.value = cur.copy(media = media)
                    }
                }
            }
        }
    }

    /**
     * A live call lost its path (wifi to cellular, most often). The
     * caller sends a fresh offer with ICE restart over the same
     * signaling; the callee answers in place. Either side gives up and
     * hangs up if media is not back within [RESTART_GIVE_UP_MS].
     * [mediaLost] is false for a network change, which says nothing yet
     * about whether the call still works.
     */
    private fun tryIceRestart(why: String, mediaLost: Boolean) {
        val eng = engine ?: return
        val id = callId ?: return
        val p = peer ?: return
        if (_state.value !is CallUiState.Active) return
        val token = ++restartToken
        scope.launch {
            if (isCaller) {
                if (!restarting) {
                    restarting = true
                    Log.w(TAG, "ice restart: $why")
                    val offer = runCatching { eng.restartIce() }.getOrNull()
                    if (offer == null) {
                        restarting = false
                        // An engine that cannot restart (iOS has no restartIce
                        // yet) ended every call whose phone changed networks,
                        // one losing cellular in a lift among them, though
                        // most calls carry on over the path left. Failed
                        // media comes back here and ends it if not.
                        if (!mediaLost) {
                            Log.i(TAG, "no ice restart here; the call goes on unless its media fails")
                            return@launch
                        }
                        endCall("connection failed")
                        return@launch
                    }
                    poke(p, TrunkSig.Offer(id, offer.sdp, offer.fingerprint))
                }
            } else {
                Log.w(TAG, "waiting for the caller to restart ice: $why")
            }
            delay(restartGiveUpMs)
            if (restartToken == token && _state.value is CallUiState.Active && !mediaLive()) {
                giveUp("connection failed")
            }
        }
    }

    /**
     * Give up on the call by ourselves, after a watchdog. A callee that
     * never went live tells nobody: two of our devices answering at once
     * each send an accept, the caller takes the first, and the other's
     * give-up hung up the call the first one was on. The caller's own
     * watchdog ends its side of a call that never connected.
     */
    private fun giveUp(reason: String) {
        val cur = _state.value
        if (!isCaller && cur is CallUiState.Active && cur.connectedAtMs == 0L) endLocal(reason) else endCall(reason)
    }

    private fun endCall(reason: String) {
        val id = callId
        val p = peer
        if (id != null && p != null) scope.launch { poke(p, TrunkSig.Hangup(id)) }
        endLocal(reason)
    }

    private fun endLocal(reason: String) {
        finishCallRecording(peer)
        // A call can end down more than one path at once — an engine
        // failure racing its own cleanup poke. The first arrival wins;
        // a second must not downgrade the Ended banner (and its
        // reason) to None.
        val cur = _state.value
        if (callId == null && peer == null &&
            (cur is CallUiState.None || cur is CallUiState.Ended)
        ) {
            // Still sweep the engine: a superseded coroutine may have
            // parked one after its call already ended, and this guard
            // must never turn that into a permanently hot mic.
            mediaWatch?.cancel()
            mediaWatch = null
            engine?.close()
            engine = null
            return
        }
        ringToken++
        connectToken++
        // The restart is this call's: left set, the next call never
        // restarted, and its give-up timer could end the next call while
        // it was still connecting.
        restarting = false
        restartToken++
        mediaWatch?.cancel()
        mediaWatch = null
        engine?.close()
        engine = null
        pendingOffer = CompletableDeferred()
        val p = peer
        callId = null
        peer = null
        tPlaced = 0L
        if (p == null) {
            _state.value = CallUiState.None
            return
        }
        _state.value = CallUiState.Ended(p, reason)
        val token = ++endedToken
        scope.launch {
            delay(ENDED_NOTICE_MS)
            if (endedToken == token && _state.value is CallUiState.Ended) {
                _state.value = CallUiState.None
            }
        }
    }

    /** Give up on a ring nobody answered, on either side. */
    private fun armRingWatchdog() {
        val token = ++ringToken
        val id = callId
        val target = peer
        scope.launch {
            delay(ringTimeoutMs)
            if (ringToken != token) return@launch
            when (_state.value) {
                is CallUiState.Outgoing -> {
                    Log.i(TAG, "no answer after ${ringTimeoutMs}ms")
                    // Locally first, poke second — same rule as
                    // hangup(): waiting on the poke's ack kept the
                    // ringback going up to 15s past the timeout on a
                    // connection whose ack path had died. id and
                    // target were captured when the watchdog was
                    // armed, so ending first loses nothing.
                    endLocal("no answer")
                    if (id != null && target != null) poke(target, TrunkSig.Hangup(id))
                }
                is CallUiState.Incoming -> {
                    Log.i(TAG, "missed call from $target")
                    endLocal("missed")
                }
                else -> {}
            }
        }
    }

    private suspend fun poke(target: String, sig: TrunkSig) {
        pokeChecked(target, sig)
    }

    /** Like [poke], but the caller learns whether it left the device.
     *  Ring/Offer/Accept need to know — a signal that never went out
     *  must end the call now, not after a watchdog blames the peer.
     *  Hangup/Reject stay fire-and-forget: the call is already over
     *  locally and the peer's own watchdog covers the loss. */
    private suspend fun pokeChecked(target: String, sig: TrunkSig): Boolean {
        val ch = channel ?: return false
        return runCatching {
            ch.poke(TrunkWire.AGENT, TrunkWire.ACTION_MARK, TrunkWire.sendAction(target, sig))
        }.onFailure { Log.e(TAG, "poke ${sig::class.simpleName} failed", it) }.isSuccess
    }

    companion object {
        /** The controllers started in this process, for [declineWithoutApp]. */
        private val started = MutableStateFlow<Set<CallController>>(emptySet())

        /** Calls declined from the notification ([declineWithoutApp]), newest last: none rings here. */
        private val declinedHere = MutableStateFlow<List<String>>(emptyList())

        /** Answers given before their ring came ([answerSoon]), by call id. */
        private val held = MutableStateFlow<Map<String, CompletableDeferred<Boolean>>>(emptyMap())

        /** Calls in [declinedHere] whose caller has not been told ([endEarly]). */
        private val untold = MutableStateFlow<Set<String>>(emptySet())

        private fun takeUntold(callId: String): Boolean {
            val had = callId in untold.value
            untold.update { it - callId }
            return had
        }

        /** The pause between connects while an answer waits on its ring. */
        private const val ANSWER_RETRY_MS = 1_000L

        /** Over eyre's heartbeat (about 25 s): a stream this quiet died
         *  while the app was suspended. */
        private const val STREAM_QUIET_MS = 30_000L

        /**
         * Answer [callId], now or when its ring gets here. The system's
         * call UI rings from a push, which can be well ahead of the event
         * stream, and ahead of any controller when the push started the
         * app. A ship from wire 21 gives the ring and its offer again to a
         * client that has just come. False when no ring came in [waitMs],
         * or the call ended first, and the system's call should end too.
         */
        suspend fun answerSoon(
            callId: String,
            waitMs: Long = DEFAULT_RING_TIMEOUT_MS,
            quietMs: Long = STREAM_QUIET_MS,
        ): Boolean {
            val answer = held.updateAndGet {
                if (callId in it) it else it + (callId to CompletableDeferred())
            }.getValue(callId)
            try {
                started.value.forEach {
                    it.takeHeldAnswer(callId)
                    if (!answer.isCompleted) it.channel?.endQuietStream(quietMs)
                }
                withTimeoutOrNull(waitMs) { answer.await() }
            } finally {
                // Never left to answer a call whose system UI has gone.
                answer.complete(false)
                held.update { if (it[callId] === answer) it - callId else it }
            }
            return answer.await()
        }

        /** Whether any controller is running in this process. */
        fun anyStarted(): Boolean = started.value.isNotEmpty()

        /** Whether [callId] is answered and waiting on its ring. */
        fun answerHeld(callId: String): Boolean = held.value[callId]?.isActive == true

        /** Let go of an answer that is still waiting: its call is over. */
        fun dropAnswer(callId: String) {
            held.value[callId]?.complete(false)
        }

        /**
         * End [callId] from the system's call UI before its ring got here.
         * The ring does not ring when it comes, and its caller is told then.
         */
        fun endEarly(callId: String) {
            dropAnswer(callId)
            untold.update { (it + callId).toList().takeLast(DECLINED_KEPT).toSet() }
            declinedHere.update { (it - callId + callId).takeLast(DECLINED_KEPT) }
            // It rang here meanwhile: declined the usual way.
            started.value.firstOrNull { it.callId == callId }?.let {
                takeUntold(callId)
                it.reject(forCallId = callId)
            }
        }

        /** Peeks for a line per connect, 2 s then 6 s apart: enough for a host
         *  briefly asleep, few enough not to hammer one that is gone. */
        const val PEEK_ATTEMPTS = 3

        private const val TAG = "Trunk"

        /** What the peer reads in the chat when a recording starts, and when it stops. */
        const val RECORDING_ON = "Recording this call."
        const val RECORDING_OFF = "Stopped recording this call."

        /** Default life of a listen link. Short on purpose: the link
         *  is a bearer token nothing can revoke, so its lifetime is
         *  the only brake. The ship caps it regardless. */
        const val DEFAULT_LISTEN_TTL_SECS = 900

        /** How long to wait for an installed desk to start answering. */
        /**
         * How long to watch for an installing desk.
         *
         * Was two minutes, which is simply less than a cold desk sync
         * from a foreign ship takes over ames — reported as an install
         * that "failed" twice and then worked from the dojo, because
         * by then most of the sync our two attempts started had
         * already happened.
         *
         * Long is cheap now that the dialog can be closed: the poll
         * runs on the controller's scope, not the composition.
         */
        /** Silence between ringback bursts, as a phone network does. */
        private const val RINGBACK_GAP_MS = 3_000
        /** Shorter for an incoming call: it is asking for attention. */
        private const val INCOMING_GAP_MS = 1_400

        private const val INSTALL_TIMEOUT_MS = 600_000L

        /** Nudge a suspended desk early rather than at half of ten
         *  minutes, which would be far too late to help. */
        private const val INSTALL_REVIVE_AFTER_MS = 45_000L

        /** How long a caller rings before giving up. Public because
         *  Android's ring notification has to expire no later than
         *  this — see Notifications.showIncomingCall. */
        const val DEFAULT_RING_TIMEOUT_MS = 45_000L

        /** How long a party-line ask may sit unanswered before the
         *  pending indicator gives up on the host. */
        internal const val JOIN_ASK_TIMEOUT_MS = 20_000L
        /** How long after an ask a grant is still welcome. */
        private const val LATE_GRANT_MS = 120_000L
        /** A /calls stream that lived this long was let in and kept, so the
         *  next connect waits the first pause. Under vere's 45 s cut of a
         *  stream the ship has gone quiet on: a busy ship's streams end
         *  there, and rings must not wait out a backoff for it. */
        private const val CALLS_HEALTHY_MS = 30_000L

        /** How long the "call ended" notice lingers before the surface
         *  goes quiet. Cleared here, not in the UI, so a backgrounded
         *  app still frees itself to take the next call. */
        private const val ENDED_NOTICE_MS = 5_000L

        /** How often we re-announce an active recording. The host ages a
         *  recorder out after 90s, so this has to stay well under it. */
        private const val RECORD_HEARTBEAT_MS = 30_000L
        private const val RESTART_GIVE_UP_MS = 25_000L
        private const val PRESENCE_HEARTBEAT_MS = 30_000L
        /** How long [stop] waits on the hangup of a call it ends. */
        private const val STOP_HANGUP_MS = 3_000L

        /** How many declined calls [declinedHere] remembers. */
        private const val DECLINED_KEPT = 16

        /**
         * Decline [callId] from [from] with no controller: the ring
         * notification's Decline, in a process that may have no app up.
         * A controller here ringing for it declines it instead, so the
         * call log files it as declined: through the ship's "handled" it
         * was filed as answered elsewhere. With none, the call is noted
         * first, so a ring for it arriving later does not ring here.
         *
         * On a channel of its own, ended on the ship after, or eyre kept
         * it and queued its ack for nobody. Waits at most [waitMs] on the
         * poke, whose ack comes down a stream nothing here reads. False
         * when it could not be sent.
         */
        suspend fun declineWithoutApp(
            session: UrbitSession,
            from: String,
            callId: String,
            waitMs: Long = 5_000L,
        ): Boolean {
            declinedHere.update { (it - callId + callId).takeLast(DECLINED_KEPT) }
            // ponytail: a ring landing between the note and this check still
            // rings until the ship's "handled", filed as answered elsewhere.
            started.value.firstOrNull { it.callId == callId && it._state.value is CallUiState.Incoming }?.let {
                it.reject(forCallId = callId)
                return true
            }
            val ch = session.openChannel()
            return try {
                // Timed out is sent: the PUT went, only its ack is late.
                withTimeoutOrNull(waitMs) {
                    ch.poke(TrunkWire.AGENT, TrunkWire.ACTION_MARK, TrunkWire.sendAction(from, TrunkSig.Reject(callId, "declined")))
                }
                true
            } catch (c: kotlin.coroutines.cancellation.CancellationException) {
                throw c
            } catch (t: Throwable) {
                Log.w(TAG, "decline poke failed", t)
                false
            } finally {
                withContext(NonCancellable) {
                    io.nisfeb.talon.util.runSuspendCatching { withTimeoutOrNull(3_000) { ch.delete() } }
                }
            }
        }
    }
}
