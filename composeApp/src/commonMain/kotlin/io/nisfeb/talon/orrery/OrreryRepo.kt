package io.nisfeb.talon.orrery

import io.ktor.client.HttpClient
import io.ktor.http.isSuccess
import io.ktor.utils.io.readUTF8Line
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.nisfeb.talon.calendar.CalendarApi
import io.nisfeb.talon.data.AppDatabase
import io.nisfeb.talon.data.OrreryAccountEntity
import io.nisfeb.talon.data.OrreryNoticedEntity
import io.nisfeb.talon.ui.isLocalTriageSupported
import io.nisfeb.talon.ui.shipHandle
import io.nisfeb.talon.ui.shipHandleLong
import io.nisfeb.talon.util.Log
import io.nisfeb.talon.util.createAppHttpClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import io.nisfeb.talon.ai.withOrrery
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.time.Instant
import io.nisfeb.talon.util.nowMs
import kotlinx.datetime.toLocalDateTime
import io.nisfeb.talon.ui.parseIsoUtc
import io.nisfeb.talon.urbit.asText

/**
 * The structural pipe into orrery: what Talon knows for certain about
 * contacts and calls, pushed to the ship as observations under a key
 * this install minted for itself. The owner's chats, calendar and mail
 * the ship reads itself, and it writes the daily brief and sends what
 * the owner approved.
 *
 * Off until the user turns it on. Turning it on mints the key; turning
 * it off revokes the key on the ship and forgets it here. While on, a
 * pass runs every ten minutes. Observation ids are content hashes, so
 * a pass said again costs a resend the ship answers `existing`, never
 * a duplicate.
 *
 * Text never goes up. An observation's source is a pointer Talon can
 * open, and its value is a date, a name, a place or a time.
 */
class OrreryRepo(
    private val http: HttpClient,
    private val scope: CoroutineScope,
    private val db: AppDatabase,
    private val platform: String,
    /** The device's embedder, where it has one; the pattern gate needs it. */
    private val embedder: io.nisfeb.talon.ai.SearchEmbedderClient? = null,
    /** The cloud opt-in, where the shell offers one. */
    val cloud: CloudTriage? = null,
    /**
     * The ships in the person's own contacts book. Bodies are made for
     * these and for nobody else the ship has merely heard of: the
     * contacts table holds every peer ever seen, which is thousands.
     */
    private val book: () -> Set<String> = { emptySet() },
    /** The decision model's switches: the gate before the reader and the status check after it. */
    val decide: DecideControl? = null,
    /** The key's client, which carries no cookie. A test hands in its own ship. */
    bareClient: HttpClient? = null,
    /** Location sharing, where the platform has it, which the pipe stops and holds. */
    private val location: io.nisfeb.talon.ui.LocationControl = io.nisfeb.talon.ui.NoopLocationControl,
    /** Health sending off, its switch with it (Android's HealthWatch); nothing where there is none. */
    private val stopHealth: () -> Unit = {},
    /** The model a test reads with, in place of the ladder, as [bareClient] is its ship. */
    private val readWith: LocalModel? = null,
    /** The first pause before a failed check of the ship is tried again; a test's own. */
    private val probeRetryFirstMs: Long = PROBE_RETRY_FIRST_MS,
    /** Whether this device sends fixes, so offers live location; a test's own. */
    private val canShareLocation: Boolean = io.nisfeb.talon.ui.isLocationSharingSupported,
) {
    private var cloudModel: LocalModel? = null

    /** The last gate built, and the tray examples it was built from. */
    private var gateBuilt: Pair<Pair<List<String>, List<String>>, PatternGate>? = null

    // Writes under the key ride a client with no cookie: with both on
    // one request the ship would take the cookie and write as the owner.
    private val bare: HttpClient by lazy { bareClient ?: createAppHttpClient() }

    private val _availability = MutableStateFlow(OrreryAvailability.UNKNOWN)
    val availability: StateFlow<OrreryAvailability> = _availability.asStateFlow()
    private val _enabled = MutableStateFlow(false)
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()
    private val _error = MutableStateFlow<String?>(null)
    /** What the last failed probe said, which the next good one may clear. */
    private var probeSaid: String? = null
    private val _answerProblem = MutableStateFlow<String?>(null)

    /**
     * An answer the ship refused, until the next answer. In [error] it
     * went with the next pass, often before the person who tapped
     * Approve had looked up.
     */
    val answerProblem: StateFlow<String?> = _answerProblem.asStateFlow()
    private val _answerRefused = MutableStateFlow<String?>(null)

    /**
     * [answerProblem], but only when it was an answer that failed. A
     * failed snooze or mark says its piece where problems are listed;
     * it is not a reason an Approve button on Home did nothing.
     */
    val answerRefused: StateFlow<String?> = _answerRefused.asStateFlow()
    val error: StateFlow<String?> = _error.asStateFlow()
    private val _actionsProblem = MutableStateFlow<String?>(null)
    /** Why the actions could not be read: an empty list is then not "nothing to answer". */
    val actionsProblem: StateFlow<String?> = _actionsProblem.asStateFlow()
    private val _lastPushMs = MutableStateFlow<Long?>(null)
    val lastPushMs: StateFlow<Long?> = _lastPushMs.asStateFlow()
    private val _pushing = MutableStateFlow(false)
    val pushing: StateFlow<Boolean> = _pushing.asStateFlow()
    /** The rung the triage reads with, or the best it could, and where it stands. */
    private val _model = MutableStateFlow<Pair<String, RungStatus>?>(null)
    val model: StateFlow<Pair<String, RungStatus>?> = _model.asStateFlow()
    private val _download = MutableStateFlow<Float?>(null)
    val download: StateFlow<Float?> = _download.asStateFlow()
    /** The analyst's open actions, as of the last pass. */
    private val _actions = MutableStateFlow<List<OrreryAction>>(emptyList())
    val actions: StateFlow<List<OrreryAction>> = _actions.asStateFlow()
    /**
     * The ship's own reader of the owner's Tlon chats, as the ship last
     * answered: null until asked, or where it cannot say. Talon reads no
     * chats itself, so this is the only reader of them.
     */
    private val _chatReader = MutableStateFlow<ChatReader?>(null)
    val chatReader: StateFlow<ChatReader?> = _chatReader.asStateFlow()
    private val _chatReaderRun = MutableStateFlow<ChatReaderRun?>(null)
    /** The chat reader's last pass. */
    val chatReaderRun: StateFlow<ChatReaderRun?> = _chatReaderRun.asStateFlow()

    /** When the page's one answer was last asked for, whether the ship gave it, and its chat lists. */
    private var settingsAt = 0L
    private var settingsOk = false
    private val settingsGate = Mutex()

    /**
     * Everything the Orrery page shows, in one request (orrery 60): each
     * row asks, and they share the answer for [SETTINGS_FRESH_MS]. Seven
     * requests took the owner's ship most of a minute. False where the
     * ship has no such route, and each row then reads its own.
     */
    suspend fun loadSettings(): Boolean = settingsGate.withLock {
        if (now() - settingsAt < SETTINGS_FRESH_MS) return settingsOk
        val a = api ?: return false
        val o = runCatching { Json.parseToJsonElement(a.settingsDoc("settings")).jsonObject }.getOrNull()
        // Its ship was left while it answered: not the next one's to show.
        if (api !== a) return false
        settingsAt = now()
        // An older ship answers 404; anything without the chat document
        // is not this route either.
        settingsOk = o?.get("chat") is JsonObject
        if (settingsOk) took(o!!)
        settingsOk
    }

    private fun took(o: JsonObject) {
        fun doc(k: String) = o[k] as? JsonObject
        doc("generator")?.let { _generatorSettings.value = generatorSettingsOf(it) }
        doc("generator_last")?.let { _generator.value = generatorRunOf(it) }
        doc("chat")?.let { _chatReader.value = chatReaderOf(it) }
        doc("chat_last")?.let { _chatReaderRun.value = chatReaderRunOf(it) }
        doc("mail")?.let { _mailReader.value = mailReaderOn(it) }
        doc("mail_last")?.let { _mailReaderRun.value = chatReaderRunOf(it) }
        // The preferences live in the schema, and came with this route.
        doc("schema")?.let { _preferences.value = preferencesOf(it); _schema.value = it }
        doc("policy")?.let { _policy.value = it }
    }

    private val _policy = MutableStateFlow<JsonObject?>(null)
    /** The ship's policy, where the executor files a todo and an event among it (orrery 60); null where the page has not read it. */
    val policy: StateFlow<JsonObject?> = _policy.asStateFlow()

    /**
     * One field of the policy, the rest as the ship holds it now: the
     * ship replaces the document whole, so a copy read when the page
     * opened would put back what was changed since. On this repo's scope.
     */
    suspend fun setPolicy(field: String, value: String): Result<Unit> = scope.async {
        runCatching {
            // One ship for both: the document was read on one and written to
            // whichever was attached by then.
            val a = attached()
            val now = Json.parseToJsonElement(a.settingsDoc("policy")).jsonObject
            writeSettings(a, "policy", JsonObject(now + (field to kotlinx.serialization.json.JsonPrimitive(value)))).getOrThrow()
            Unit
        }
    }.await()

    /** The ship's calendars, for the executor's picks. */
    suspend fun calendars(): Result<List<io.nisfeb.talon.calendar.CalendarInfo>> = runCatching {
        CalendarApi(http, shipUrl ?: error("Not attached to a node.")).calendars()
    }

    private val _schema = MutableStateFlow<JsonObject?>(null)
    /** The owner's whole schema, as the page last read it; null where it has not. */
    val schema: StateFlow<JsonObject?> = _schema.asStateFlow()

    /**
     * Orrery 60's owner step ([withVersion60]) made on the schema as the
     * ship holds it now, and written back whole. The key is measured
     * again at the next pass: one minted before the new kinds cannot
     * see the proposals made of them.
     */
    suspend fun addVersion60Schema(): Result<Unit> = scope.async {
        runCatching {
            val a = attached()
            val s = ship
            val now = Json.parseToJsonElement(a.settingsDoc("schema")).jsonObject
            val (merged, lines) = withVersion60(now)
            if (lines.isNotEmpty()) writeSettings(a, "schema", merged).getOrThrow() else if (api === a) _schema.value = now
            s?.let { db.orrerySent().forget(it, SCOPE_KEY) }
            if (api === a) scopeChecked = false
        }
    }.await()

    /** Ask the ship for its chat reader's settings and last pass; false where it did not say. */
    suspend fun loadChatReader(): Boolean {
        if (loadSettings()) return true
        val a = api ?: return false
        runCatching { lastChatRun(a) }.onSuccess { if (api === a) _chatReaderRun.value = it }
        return runCatching { chatReaderOf(Json.parseToJsonElement(a.settingsDoc("chat")).jsonObject) }
            .onSuccess { if (api === a) _chatReader.value = it }.isSuccess
    }

    private suspend fun lastChatRun(a: OrreryApi) = chatReaderRunOf(Json.parseToJsonElement(a.settingsDoc("chat/last")).jsonObject)

    /** Change the chat reader's settings; the ship's answer is the new state. */
    suspend fun setChatReader(body: JsonObject): Result<Unit> = writeSettings("chat", body).map { }

    private val _mailReader = MutableStateFlow<Boolean?>(null)
    /** Whether the ship reads the owner's mail (orrery 52); null until it says. */
    val mailReader: StateFlow<Boolean?> = _mailReader.asStateFlow()
    private val _mailReaderRun = MutableStateFlow<ChatReaderRun?>(null)
    val mailReaderRun: StateFlow<ChatReaderRun?> = _mailReaderRun.asStateFlow()

    /** Ask the ship whether its mail reader is on, and for its last pass; false where it did not say. */
    suspend fun loadMailReader(): Boolean {
        if (loadSettings()) return true
        val a = api ?: return false
        runCatching { chatReaderRunOf(Json.parseToJsonElement(a.settingsDoc("mail/last")).jsonObject) }.onSuccess { if (api === a) _mailReaderRun.value = it }
        return runCatching { mailReaderOn(Json.parseToJsonElement(a.settingsDoc("mail")).jsonObject) }
            .onSuccess { if (api === a) _mailReader.value = it }.isSuccess
    }

    private fun mailReaderOn(o: JsonObject) = o["enabled"]?.jsonPrimitive?.booleanOrNull == true

    /** Turn the ship's mail reader on or off; the ship's answer is the new state. */
    suspend fun setMailReader(on: Boolean): Result<Unit> = writeSettings("mail", buildJsonObject { put("enabled", on) }).map { }

    private val _preferences = MutableStateFlow<OrreryPreferences?>(null)
    /** The owner's style and standing preferences, which every orrery prompt reads; null until the ship says. */
    val preferences: StateFlow<OrreryPreferences?> = _preferences.asStateFlow()

    /** Ask the ship for them; false where it did not say, an orrery older than them among it. */
    suspend fun loadPreferences(): Boolean {
        if (loadSettings()) return true
        val a = api ?: return false
        return runCatching { preferencesOf(Json.parseToJsonElement(a.settingsDoc("preferences")).jsonObject) }
            .onSuccess { if (api === a) _preferences.value = it }.isSuccess
    }

    /** How the owner likes things written. */
    suspend fun setStyle(style: String): Result<Unit> =
        writeSettings("preferences", buildJsonObject { put("style", style) }).map { }

    /**
     * The standing preferences, [change]d. The ship keeps one list and a
     * write replaces it, so it is read again first: a copy read when the
     * page opened would put back what another device took out since.
     */
    suspend fun changePreferences(change: (List<String>) -> List<String>): Result<Unit> = scope.async {
        runCatching {
            val a = attached()
            val now = preferencesOf(Json.parseToJsonElement(a.settingsDoc("preferences")).jsonObject)
            val next = kotlinx.serialization.json.JsonArray(change(now.list).map { kotlinx.serialization.json.JsonPrimitive(it) })
            writeSettings(a, "preferences", buildJsonObject { put("preferences", next) }).getOrThrow()
            Unit
        }
    }.await()

    /** True while this phone is leaving the reading to a computer. */
    private val _yielding = MutableStateFlow(false)
    val yielding: StateFlow<Boolean> = _yielding.asStateFlow()

    private var api: OrreryApi? = null
    // Coroutines only touch this, so a mutex is the whole of the guard
    // (commonMain has no synchronized: iOS is native).
    private val calls = mutableListOf<((String, String?) -> String) -> Facts>()
    private val transcripts = mutableListOf<Heard>()
    private val pendingLock = Mutex()
    /** The ship the queues hold words for. Under [pendingLock]. */
    private var queuedFor: String? = null
    /** The ship this repo is attached to, as this install reaches it. */
    var shipUrl: String? = null
        private set
    private var ship: String? = null
    private var loop: Job? = null
    private var attaching: Job? = null
    private var watching: Job? = null
    private var beacon: Job? = null

    /**
     * New proposals to raise and answered ones to take back, for the
     * host to deliver as notifications. The decision is [diffActionNotifications].
     */
    var onActions: ((raise: List<ActionNotification>, clear: Set<String>) -> Unit)? = null
    private var seenProposals: Set<String>? = null

    private val _generator = MutableStateFlow<GeneratorRun?>(null)
    /** What the ship's generator last did, read with the open list. */
    val generator: StateFlow<GeneratorRun?> = _generator.asStateFlow()
    private val _generatorSettings = MutableStateFlow<GeneratorSettings?>(null)
    /** The ship's generator settings, as the owner reads them; null until read, or where there is no generator. */
    val generatorSettings: StateFlow<GeneratorSettings?> = _generatorSettings.asStateFlow()

    suspend fun loadGenerator() {
        if (loadSettings()) return
        val a = api ?: return
        a.generatorSettings()?.let { if (api === a) _generatorSettings.value = it }
        a.generatorLast()?.let { if (api === a) _generator.value = it }
    }

    /**
     * Point the ship's generator: on or off, and at a base, model and
     * key where given. The key goes to the ship, which keeps it and
     * never gives it back. Anything not given is left as the ship has it.
     */
    suspend fun setGenerator(enabled: Boolean, url: String? = null, model: String? = null, key: String? = null): Result<Unit> =
        writeSettings(
            "generator",
            buildJsonObject {
                put("enabled", enabled)
                url?.let { put("url", it) }
                model?.let { put("model", it) }
                key?.takeIf { it.isNotBlank() }?.let { put("api_key", it) }
            },
        ).map { }

    /** The owner's calendar day at [ms], which is what a day's tally is kept under. */
    private fun localDay(ms: Long): String = kotlin.time.Instant.fromEpochMilliseconds(ms)
        .toLocalDateTime(kotlinx.datetime.TimeZone.currentSystemDefault()).date.toString()

    /** The tally kept for [day], or an empty one. */
    private suspend fun keptDay(s: String, day: String): DecideDay =
        db.orrerySent().get(s, "decide:$day")?.value
            ?.let { runCatching { Json.decodeFromString(DecideDay.serializer(), it) }.getOrNull() } ?: DecideDay()

    /**
     * Answers given here that the ship's list has not shown yet: the status
     * sent, and when. Orrery applies an answer after it replies, so a list
     * read meanwhile (the home screen's, the poll's, the one after an
     * earlier answer) still had them open, and it replaced the lists: "I
     * just quickly approved a bunch of facts ... they all reappeared a few
     * seconds later". Each is kept over the ship's list until that list
     * shows it, or [ANSWER_GRACE_MS] passes with the ship never showing it.
     */
    private val answering = MutableStateFlow<Map<String, Pair<String, Long>>>(emptyMap())

    /**
     * The same for marks (orrery 110): by action and payload field, the
     * value sent and when. The ship answers a mark before its writer
     * applies it, so a list read meanwhile put a snoozed action back on
     * the Late section.
     */
    private val marking = MutableStateFlow<Map<Pair<String, String>, Pair<String, Long>>>(emptyMap())

    /** The open list as the ship just said it, and what that means for notifications. */
    private fun published(fromShip: List<OrreryAction>) {
        // Approved and gone with no answer from here: the ship carried it
        // out, or could not. Only the second is news, and it said so
        // nowhere Talon looked.
        val left = _actions.value.filter { it.status == "approved" || it.status == "claimed" }
            .map { it.id }.filter { id -> fromShip.none { it.id == id } }
        val now = nowMs()
        val waiting = answering.updateAndGet { m ->
            m.filter { (id, sent) ->
                !answerShown(fromShip.firstOrNull { it.id == id }, sent.first) && now - sent.second < ANSWER_GRACE_MS
            }
        }
        val marks = marking.updateAndGet { m ->
            m.filter { (at, sent) ->
                !markShown(fromShip.firstOrNull { it.id == at.first }, at.second, sent.first) && now - sent.second < ANSWER_GRACE_MS
            }
        }
        val list = marks.entries.fold(waiting.entries.fold(fromShip) { l, (id, sent) -> settledActions(l, id, sent.first) }) { l, (at, sent) ->
            l.map { if (it.id == at.first) it.marked(at.second, sent.first) else it }
        }
        _actions.value = list
        val news = diffActionNotifications(list, seenProposals)
        seenProposals = news.seen
        if (news.raise.isNotEmpty() || news.clear.isNotEmpty()) onActions?.invoke(news.raise, news.clear)
        // A late one's nag shares its slot: done on another device, the
        // last nag stayed on the phone, since only proposals were taken back.
        if (left.isNotEmpty()) onActions?.invoke(emptyList(), left.toSet())
        if (left.isNotEmpty()) scope.launch {
            loadFailed()
            val failed = _failed.value.filter { it.id in left }.map(::failureNotification)
            if (failed.isNotEmpty()) onActions?.invoke(failed, emptySet())
        }
    }

    private val _failed = MutableStateFlow<List<OrreryAction>>(emptyList())
    /** What the ship tried and could not do in the last week, newest first, each with the ship's note. */
    val failed: StateFlow<List<OrreryAction>> = _failed.asStateFlow()

    suspend fun loadFailed() {
        val a = api ?: return
        runCatching { a.actions(keyToken(), status = "failed") }
            .onSuccess { if (api === a) _failed.value = recentFailures(it, now()) }
            .onFailure { Log.i(TAG, "failures skipped: ${it.message}") }
    }

    fun attach(shipUrl: String, ship: String) {
        if (this.shipUrl == shipUrl && this.ship == ship) return
        detach()
        this.shipUrl = shipUrl
        this.ship = ship
        api = OrreryApi(http, bare, shipUrl)
        current = this
        // Kept, so a detach cancels it: a probe that answered after a
        // ship switch started a loop and a beacon for the ship just left.
        attaching = scope.launch {
            probe()
            // On a device that sends, the shares are read as the app starts:
            // the reminder of shares with no end has nothing else to wake it.
            if (canShareLocation && _availability.value == OrreryAvailability.PRESENT) runCatching { readShares() }
            // Raised only: detach() above lowered it, and an enable() since
            // is newer than this read. Assigned, a read from before
            // enable's row landed put the switch back off with the pipe
            // feeding, and the next enable minted a second key.
            // Under the lock a key goes back under: read between turning off
            // and the row's delete, it put the switch back on with no key.
            rowLock.withLock {
                if (db.orreryAccounts().get(ship) != null && !_enabled.value) {
                    _enabled.value = true
                    startLoop()
                }
            }
            // A ship with no pipe has nowhere to send a move, and its
            // screen has no switch to stop them: the phone kept waking
            // for every one after a switch from a ship that had a pipe.
            // Held, not turned off: there is one switch, and turning it
            // off here turned it off for the ship that has a pipe.
            location.pause(!_enabled.value)
            // Whenever orrery is first seen, not only by this first check:
            // one that failed (no network yet, a 502 mid-restart) left the
            // beacon and the actions unread for the session, however often
            // Settings saw orrery there after.
            launch {
                _availability.first { it == OrreryAvailability.PRESENT }
                // Beside the list, not before it: one request more on a busy ship.
                launch { readVersion() }
                refreshActions()
                // Orrery's beacon moves once for every write that changed
                // something: a new proposal, or an answer given anywhere.
                // It is what makes a notification prompt and an answered
                // action leave at once. The slow read below is only a net
                // for a stream that went quiet without closing.
                watchBeacon(shipUrl)
            }
            runCatching { refreshModel() }
        }
        watching = scope.launch {
            while (isActive) {
                delay(ACTIONS_EVERY_MS)
                // The net only where the beacon may have died: one that sent
                // anything in the interval is alive and told us of every move.
                if (_availability.value == OrreryAvailability.PRESENT && now() - beaconHeardMs > ACTIONS_EVERY_MS) refreshWaiting()
            }
        }
    }

    /**
     * One stream of orrery's change beacon while attached, and a read of
     * what is waiting whenever the revision moves. A stream that ends is
     * opened again after a pause that grows, with jitter; a quiet one is
     * left alone, since quiet is not dead.
     */
    /** When the beacon last sent anything, keepalives included. */
    @kotlin.concurrent.Volatile private var beaconHeardMs = 0L

    private fun watchBeacon(shipUrl: String) {
        beacon?.cancel()
        beacon = scope.launch {
            var pause = BEACON_FIRST_PAUSE_MS
            var last: String? = null
            while (isActive) {
                var openedMs = 0L
                runCatching {
                    http.prepareGet(shipUrl.trimEnd('/') + BEACON_PATH) {
                        header(io.ktor.http.HttpHeaders.Accept, "text/event-stream")
                    }.execute { resp ->
                        if (!resp.status.isSuccess()) error("the beacon answered ${resp.status.value}")
                        openedMs = now()
                        val body = resp.bodyAsChannel()
                        val reader = BeaconReader()
                        while (isActive) {
                            val line = body.readUTF8Line() ?: break
                            beaconHeardMs = now()
                            val rev = reader.feed(line) ?: continue
                            // The first revision on a connection is where
                            // things stand: a read only if it moved while
                            // nobody was listening.
                            if (last != null && rev != last) refreshWaiting()
                            last = rev
                        }
                    }
                }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; Log.i(TAG, "beacon: ${it.message}") }
                // Short again only after a stream that lived. Reset on being
                // let in, a stream ~ricsul accepted and then broke at once
                // came back every three seconds, all afternoon.
                pause = beaconPauseAfter(pause, if (openedMs != 0L) now() - openedMs else null)
                delay(pause + kotlin.random.Random.nextLong(0, 2_000))
                pause = (pause * 2).coerceAtMost(5 * 60_000L)
            }
        }
    }

    // ---- what the assistant is given ----------------------------------
    //
    // Orrery's own routes, thinly. The assistant is told what orrery's
    // documents mean by orrery, not by a wrapper here: a setting this
    // app has never heard of is one the assistant can still write, and
    // that is the point of keeping these general.

    /** The last daily brief the ship sent; null before the first. */
    suspend fun briefLast(): Result<Brief?> = runCatching { attached().briefLast() }

    /** The week's review, read in lattice and here since 130, never mailed. */
    suspend fun reviewLast(): Result<Brief?> = runCatching { attached().reviewLast() }

    /**
     * Move action [id]'s due (orrery 130): a "YYYY-MM-DD" day, an ISO time,
     * or null for none. The due the ship keeps. On this repo's scope.
     */
    suspend fun setDue(id: String, due: String?): Result<String?> = scope.async { runCatching {
        attached().due(keyToken(), id, due).also { scope.launch { refreshActions() } }
    } }.await()

    /** When the ship reminds the owner to do the evening review: "HH:MM", "" for never. */
    suspend fun reviewAt(): Result<String> = runCatching { attached().reviewAt() }

    suspend fun setReviewAt(at: String): Result<Unit> = scope.async { runCatching { attached().setReviewAt(at) } }.await()

    // ─── Orrery v157: prep dossiers, radar, server-side search, proactive pause ───

    private val _pause = MutableStateFlow<PauseState?>(null)
    /** Proactive pause state from rhythm / pause (orrery 157), shared across Settings and Orrery. */
    val pause: StateFlow<PauseState?> = _pause.asStateFlow()

    /** Pre-meeting dossier for an upcoming situation (orrery 157). */
    suspend fun prep(id: String): Result<PrepDossier?> = io.nisfeb.talon.util.runSuspendCatching { attached().prep(keyToken(), id) }

    /** Stale commitments, quiet situations, stale tasks, and upcoming renewals (orrery 157). */
    suspend fun radar(): Result<OrreryRadar> = io.nisfeb.talon.util.runSuspendCatching { attached().radar(keyToken()) }

    /** Server-side full-text search across scoped bodies and actions (orrery 157). */
    suspend fun query(q: String, kind: String? = null, sphere: String? = null, limit: Int = 50): Result<OrreryQueryResult> =
        io.nisfeb.talon.util.runSuspendCatching { attached().query(keyToken(), q, kind, sphere, limit) }

    /** Read current proactive pause state from rhythm (orrery 157) and publish it to [pause]. */
    suspend fun refreshPause(): Result<PauseState> = io.nisfeb.talon.util.runSuspendCatching {
        val a = attached()
        a.pauseState().also { if (api === a) _pause.value = it }
    }

    /** Pause proactive work for [hours] hours (orrery 157). Runs on repo scope so leaving the screen finishes the write. */
    suspend fun pauseFor(hours: Int): Result<PauseState> = scope.async {
        io.nisfeb.talon.util.runSuspendCatching {
            val a = attached()
            a.pauseFor(hours).also { if (api === a) _pause.value = it }
        }
    }.await()

    /** Resume proactive work immediately (orrery 157). Runs on repo scope so leaving the screen finishes the write. */
    suspend fun resumeProactive(): Result<PauseState> = scope.async {
        io.nisfeb.talon.util.runSuspendCatching {
            val a = attached()
            a.resumeProactive().also { if (api === a) _pause.value = it }
        }
    }.await()

    // ─── live location (orrery 88) ───

    private val _shares = MutableStateFlow<LocationShares?>(null)
    private val _shareProblems = MutableStateFlow<Map<String, Throwable>>(emptyMap())
    private val _shareBack = MutableStateFlow<String?>(null)

    /** Shares with no end still run: for the host to say, every [ALWAYS_REMINDER_MS]. The ships, by @p. */
    var onAlwaysReminder: ((ships: List<String>) -> Unit)? = null

    /** Live location with other ships, as every screen reads it ([LocalLiveLocation]). */
    val live: LiveLocation = object : LiveLocation {
        override val shares: StateFlow<LocationShares?> = _shares.asStateFlow()
        override val canShare: Boolean get() = canShareLocation
        override val canAlways: Boolean get() = (_version.value ?: 0) >= ALWAYS_VERSION
        override val shareBack: StateFlow<String?> = _shareBack.asStateFlow()
        override fun shareBackDone() { _shareBack.value = null }
        override val canCheckIn: Boolean get() = (_version.value ?: 0) >= CHECK_IN_VERSION
        override val canAutoCheckIn: Boolean get() = (_version.value ?: 0) >= AUTO_CHECK_IN_VERSION && _mapbox.value
        override suspend fun refreshCheckIn() {
            val a = api ?: return
            if (_version.value == null) readVersion() else readMapbox(a)
        }

        override suspend fun refresh() {
            runCatching { readShares() }.onFailure { Log.i(TAG, "location shares not read: ${it.message}") }
        }

        override val shareProblems: StateFlow<Map<String, Throwable>> = _shareProblems.asStateFlow()

        // Shown at once as sending, so every screen has it and the dialog
        // closes on the tap (sneagan, 2026-11-08: it stayed open while the
        // ship answered); each confirmed as the ship takes it, then read
        // back, which a failed read leaves as said.
        override fun share(ships: List<String>, length: ShareLength, exact: Boolean, byMs: Long?, autoBy: Boolean, group: Boolean): Job = scope.launch {
            val a = api
            val me = this@OrreryRepo.ship
            val until = length.hours?.let { now() + it * 3_600_000L }
            groupShared(me).let { setGroupShared(if (group) it + ships else it - ships.toSet(), me) }
            _shareProblems.update { it - ships.toSet() }
            _shares.update { s ->
                val was = s ?: LocationShares(emptyList(), emptyList())
                was.copy(out = was.out.filter { it.ship !in ships } + ships.map { OutShare(it, until, length == ShareLength.Home, exact, sending = true, byMs = byMs.takeIf { length.hours == null }, group = group, always = length == ShareLength.Always) })
            }
            try {
                for ((i, ship) in ships.withIndex()) {
                    try {
                        (a ?: error("Not attached to a node.")).shareLocation(ship, length, exact, byMs, autoBy)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        if (api !== a) break
                        val unsent = ships.drop(i).toSet()
                        _shares.update { s -> s?.copy(out = s.out.filterNot { it.sending && it.ship in unsent }) }
                        _shareProblems.update { it + (ship to e) }
                        break
                    }
                    if (api === a) _shares.update { s -> s?.copy(out = s.out.map { if (it.ship == ship) it.copy(sending = false) else it }) }
                }
            } finally {
                if (api === a) {
                    location.live(_shares.value?.let { sendFastUntil(it, now()) })
                    refresh()
                }
            }
        }

        override suspend fun stop(ships: List<String>): Result<Unit> = scope.async {
            runCatching {
                val a = attached()
                val me = this@OrreryRepo.ship
                try {
                    for (ship in ships) {
                        a.unshareLocation(ship)
                        if (api === a) _shares.update { s -> s?.copy(out = s.out.filter { it.ship != ship }) }
                    }
                    setGroupShared(groupShared(me) - ships.toSet(), me)
                } finally {
                    if (api === a) {
                        location.live(_shares.value?.let { sendFastUntil(it, now()) })
                        refresh()
                    }
                }
            }
        }.await()

        override suspend fun accept(ship: String): Result<Unit> = answerAsk(ship, take = true)

        override suspend fun decline(ship: String): Result<Unit> = answerAsk(ship, take = false)
    }

    private suspend fun answerAsk(ship: String, take: Boolean): Result<Unit> = scope.async {
        runCatching {
            val always = _shares.value?.alwaysAsks?.contains(ship) == true
            val a = attached()
            if (take) a.acceptLocation(ship) else a.declineLocation(ship)
            if (api !== a) return@runCatching
            _shares.update { s -> s?.copy(asks = s.asks - ship) }
            live.refresh()
            // Offered, not done (sneagan, 2026-11-10): theirs is accepted whatever the answer.
            if (take && always && canShareLocation && live.canAlways && _shares.value?.outTo(ship) == null) _shareBack.value = ship
        }
    }.await()

    // Which shares were started as a group's, by ship. The ship keeps one
    // grant a person and not where it came from.
    // ponytail: kept on this device only, so a group share started on
    // another shows here as each member's own; sync it if that matters.
    private suspend fun groupShared(me: String?): Set<String> =
        me?.let { db.orrerySent().get(it, GROUP_SHARES_KEY)?.value }?.split(',')?.filter { it.isNotBlank() }?.toSet().orEmpty()

    private suspend fun setGroupShared(ships: Set<String>, me: String?) {
        me?.let { db.orrerySent().put(io.nisfeb.talon.data.OrrerySentEntity(it, GROUP_SHARES_KEY, ships.joinToString(","), now())) }
    }

    private suspend fun readShares() {
        val a = attached()
        val marked = groupShared(ship)
        val s = locationShares(a.locationDoc(), now()).let { r -> r.copy(out = r.out.map { it.copy(group = it.ship in marked) }) }
        if (api !== a) return
        // A share still being sent is kept: the ship has not got it yet.
        _shares.update { was -> s.copy(out = s.out + was?.out.orEmpty().filter { it.sending && s.outTo(it.ship) == null }) }
        location.live(sendFastUntil(s, now()))
        remindOfAlways(s)
    }

    // Only on a device that sends: the phone, where the share is spent.
    private suspend fun remindOfAlways(s: LocationShares) {
        val me = ship ?: return
        if (!canShareLocation) return
        val always = s.out.filter { it.always && !it.sending }.map { it.ship }
        val last = db.orrerySent().get(me, ALWAYS_REMINDED_KEY)?.atMs
        when {
            always.isEmpty() -> Unit
            // First seen here: the month counts from now.
            last == null -> db.orrerySent().put(io.nisfeb.talon.data.OrrerySentEntity(me, ALWAYS_REMINDED_KEY, "", now()))
            alwaysReminderDue(last, now(), true) -> {
                db.orrerySent().put(io.nisfeb.talon.data.OrrerySentEntity(me, ALWAYS_REMINDED_KEY, "", now()))
                onAlwaysReminder?.invoke(always)
            }
        }
    }

    /** Orrery's flight and page watches, with what each last found; the flight API key masked. */
    suspend fun readWatches(): Result<JsonObject> = runCatching { attached().watches() }

    /** One settings document, as the ship serves it; credentials masked. */
    suspend fun readSettings(name: String): Result<String> = runCatching { attached().settingsDoc(name) }

    /**
     * Merge into a settings document: a field left out is kept, one sent
     * as null is cleared, and a blank credential keeps the stored one.
     * The ship answers with the document as stored once the write has
     * landed, and that answer is what the screens then show: a write
     * from anywhere, the assistant included, reaches them. On this
     * repo's scope: a screen left while the ship answers does not stop it.
     */
    suspend fun writeSettings(name: String, body: JsonObject): Result<String> =
        runCatching { attached() }.fold({ writeSettings(it, name, body) }, { Result.failure(it) })

    /** [writeSettings] on [a], attached still or not: shown only while it is. */
    private suspend fun writeSettings(a: OrreryApi, name: String, body: JsonObject): Result<String> = scope.async { runCatching {
        val said = a.setSettingsDoc(name, body)
        if (api !== a) return@runCatching said
        val answer = runCatching { Json.parseToJsonElement(said) }.getOrNull() as? JsonObject
        if (name == "preferences" && answer != null && "preferences" in answer) _preferences.value = preferencesOf(answer)
        // Written whole, so the answer is the whole document.
        if (name == "policy" && answer != null) _policy.value = answer
        if (name == "schema" && answer != null) _schema.value = answer
        // Only an answer that is the document: anything else is left for
        // the next read rather than shown as everything turned off.
        answer?.takeIf { "enabled" in it }?.let { doc ->
            if (name == "generator") _generatorSettings.value = generatorSettingsOf(doc)
            if (name == "chat") _chatReader.value = chatReaderOf(doc)
            if (name == "mail") _mailReader.value = mailReaderOn(doc)
        }
        said
    } }.await()

    suspend fun instruct(text: String, action: String? = null, apply: Boolean = false): Result<Instructed> = scope.async {
        runCatching {
            val a = attached()
            val answer = a.instruct(text, action, apply)
            if (api !== a) return@runCatching answer
            val open = answer.actions.filter { it.status in OPEN_STATUSES }
            if (open.isNotEmpty()) {
                _actions.value = (_actions.value + open).distinctBy { it.id }
                seenProposals = seenProposals?.plus(open.map { it.id })
            }
            answer
        }
    }.await()

    private val _told = MutableStateFlow<String?>(null)
    /**
     * What came of the owner's last Tell Orrery, for the Actions page:
     * Send closes the dialog, and the model takes up to two minutes.
     * Null before any, once the page is left ([toldSeen]), or when a
     * refusal has said why under [answerProblem].
     */
    val told: StateFlow<String?> = _told.asStateFlow()

    /**
     * [instruct], taken at once like [answer]: the dialog closes on Send
     * and what the ship says lands in [told]. A refusal quotes what was
     * said, since the box it was typed in is gone.
     */
    fun tell(text: String, action: String?) {
        _answerProblem.value = null
        _told.value = "Orrery is reading what you told it."
        val visit = left
        scope.launch {
            val said = instruct(text, action)
            if (left != visit) return@launch
            said.fold(
                onSuccess = { a ->
                    if (a.reply.isBlank() && a.actions.isEmpty()) {
                        _told.value = null
                        _answerProblem.value = "Orrery did not take \u201c$text\u201d: " + a.note.ifBlank { "it answered nothing" }
                    } else {
                        _told.value = listOfNotNull(
                            a.reply.takeIf { it.isNotBlank() },
                            "Filed: ".takeIf { a.actions.isNotEmpty() }?.plus(a.actions.joinToString { it.title.ifBlank { it.kind } }),
                            a.note.takeIf { it.isNotBlank() },
                        ).joinToString(" ")
                    }
                },
                onFailure = { e ->
                    _told.value = null
                    _answerProblem.value = "Orrery did not take \u201c$text\u201d: " + (e.message ?: "the node did not answer")
                },
            )
        }
    }

    /** The Actions page was left: what Orrery said has been seen. */
    fun toldSeen() { _told.value = null }

    /** A value struck as wrong everywhere it is said ([OrreryApi.correct]); the ship's record of it. */
    suspend fun correct(subject: String, attr: String, value: kotlinx.serialization.json.JsonElement, why: String): Result<JsonObject> =
        scope.async { runCatching { attached().correct(subject, attr, value, why) } }.await()

    /** Text for the ship to read and file ([OrreryApi.read]); its answer. */
    suspend fun hand(text: String, title: String?): Result<JsonObject> = runCatching { attached().read(text, title) }

    /** Register a settings document with the service it names; the ship's answer. */
    suspend fun register(name: String): Result<String> = runCatching { attached().register(name) }

    /** What the outside service holds for a registered document. */
    suspend fun readRegistration(name: String): Result<String> = runCatching { attached().registration(name) }

    /** The state view under this install's key: bodies and what is known of them. */
    /** The state view; [brief] is the assistant's, see [OrreryApi.stateJson]. */
    suspend fun readState(brief: Boolean = false): Result<JsonObject> = runCatching { attached().stateJson(key(), brief) }

    /** The ship's last time-to-leave pass, by scry where it can be, else GET /api/travel/last; null where it has none. */
    suspend fun travelLast(): JsonObject? =
        io.nisfeb.talon.util.runSuspendCatching { attached().let { it.travelLastByScry() ?: it.travelLast() } }.getOrNull()

    /** Orrery's change beacon by scry, or null where it cannot be read. */
    suspend fun beacon(): Long? = io.nisfeb.talon.util.runSuspendCatching { attached().beacon() }.getOrNull()

    /**
     * The Orrery section's state and leave plan, kept and asked for again
     * behind it. The brief state: values without each fact's provenance,
     * a third the size to send, keep and read, and all the section shows.
     */
    val view = OrreryViewStore(
        db.orreryCache(), scope,
        readState = { attached().stateJson(key(), brief = true) },
        readPlan = { travelLast() },
        readBeacon = { beacon() },
    )

    /** Ask the ship which body a name means, before writing about it. */
    suspend fun resolveBody(q: String): Result<List<ResolvedBody>> = runCatching { attached().resolve(q, key()) }

    /** One body's timeline: what was said about it, when, and by whom. */
    suspend fun bodyTimeline(id: String): Result<List<KnownObs>> = runCatching { attached().observationsOf(id, key()) }

    /** One body as the ship shows it, current values and all. */
    suspend fun bodyView(id: String): Result<JsonObject> = runCatching { attached().bodyView(id, key()) }

    /** One observe batch under this install's key, or [asOwner] under the owner's login, on this repo's scope. */
    suspend fun observeNow(batch: JsonObject, asOwner: Boolean = false): Result<ObserveAnswer> =
        scope.async { runCatching { attached().observe(batch, if (asOwner) null else key()) } }.await()

    /** One observation taken back ([OrreryApi.retract]), on this repo's scope. */
    suspend fun retract(id: String, note: String): Result<Unit> =
        scope.async { runCatching { attached().retract(id, note) } }.await()

    /** What waits for the owner, read from the ship now; the Actions page shows the same list. */
    suspend fun readActions(): Result<List<OrreryAction>> = runCatching {
        val a = attached()
        a.actions(keyToken()).also { if (api === a) published(it) }
    }

    private fun attached(): OrreryApi = api ?: error("Not attached to a node.")

    private suspend fun keyToken(): String? = ship?.let { db.orreryAccounts().get(it)?.token }

    private suspend fun key(): String = keyToken() ?: error("This install has no orrery key yet.")

    /**
     * What is open on the ship, read again: one small request, no
     * calendar. What opening Actions asks for; the mirror, which reads
     * every action ever filed and the whole calendar, runs on attach,
     * after an answer and in the pipe's pass, not on every look.
     */
    suspend fun refreshWaiting() {
        val a = api ?: return
        if (ship == null) return
        runCatching { a.actions(keyToken()) }
            .onSuccess { if (api === a) { published(it); _actionsProblem.value = null } }
            .onFailure { Log.i(TAG, "actions skipped: ${it.message}"); if (api === a) _actionsProblem.value = readProblemSentence(it) }
        // A pass files proposals and moves the beacon: its record comes with
        // them. Not waited for: it is one line under the title, and each
        // request queues behind the ship's others.
        scope.launch { a.generatorLast()?.let { if (api === a) _generator.value = it } }
    }

    /**
     * Opening Actions: what is waiting, read again, and the week's
     * failures beside it, not waited for. The page spins until this
     * returns, and it spun through three requests in a row to a busy
     * ship over rows already on screen (the beacon keeps them current).
     */
    suspend fun opened() {
        scope.launch { loadFailed() }
        scope.launch { readVersion() }
        refreshWaiting()
    }

    private val _version = MutableStateFlow<Int?>(null)

    /** Whether the ship holds a Mapbox token, read with the version where it can work out a check-in. */
    private val _mapbox = MutableStateFlow(false)
    /** Orrery's version on the ship, once read; null before, or while it did not answer. */
    val version: StateFlow<Int?> = _version.asStateFlow()

    /** Read once per login, and again on opening Actions only after it did not answer. */
    private suspend fun readVersion() {
        val a = api ?: return
        if (_version.value != null) return
        io.nisfeb.talon.util.runSuspendCatching { a.version() }
            .onSuccess { if (api === a) _version.value = it }
            .onFailure { Log.i(TAG, "version skipped: ${it.message}") }
        readMapbox(a)
    }

    /** Whether the ship has a Mapbox token: read with the version, and again as the share dialog opens. */
    private suspend fun readMapbox(a: OrreryApi) {
        if ((_version.value ?: 0) < AUTO_CHECK_IN_VERSION) return
        io.nisfeb.talon.util.runSuspendCatching { a.mapboxSet() }
            .onSuccess { if (api === a) _mapbox.value = it }
            .onFailure { Log.i(TAG, "travel settings skipped: ${it.message}") }
    }

    /** Counts the ships left: what a ship answers after it was left is not the next one's. */
    @kotlin.concurrent.Volatile private var left = 0

    fun detach() {
        left++
        if (current === this) current = null
        attaching?.cancel()
        attaching = null
        retrying?.cancel()
        retrying = null
        probeSaid = null
        // One still making the last ship's key is not this one's to wait for.
        enabling = null
        stopPipe()
        watching?.cancel()
        watching = null
        beacon?.cancel()
        beacon = null
        seenProposals = null
        api = null
        shipUrl = null
        ship = null
        _availability.value = OrreryAvailability.UNKNOWN
        _error.value = null
        _actionsProblem.value = null
        _told.value = null
        _chatReader.value = null
        _chatReaderRun.value = null
        // The next ship's own: one read as off from the ship left was
        // skipped by switchOff, and that ship went on reading mail.
        _mailReader.value = null
        _mailReaderRun.value = null
        _generatorSettings.value = null
        _generator.value = null
        _preferences.value = null
        settingsAt = 0L
        _failed.value = emptyList()
        _policy.value = null
        _schema.value = null
        _shares.value = null
        _shareProblems.value = emptyMap()
        _shareBack.value = null
        scopeChecked = false
        // Nothing of the ship left is waiting on the owner: with Orrery off,
        // or another ship, its proposals and their notifications go.
        val shown = _actions.value.map { it.id }.toSet()
        answering.value = emptyMap()
        marking.value = emptyMap()
        _version.value = null
        _mapbox.value = false
        _pause.value = null
        _actions.value = emptyList()
        if (shown.isNotEmpty()) onActions?.invoke(emptyList(), shown)
    }

    /**
     * Orrery turned off here: the ship's own work stops too (its chat and
     * mail readers, the DM sender and the generator), then this install's
     * key goes back ([forget]), and [after] (the switch) is flipped. What
     * did not stop is returned, in words, for the page to say. On this
     * repo's scope, so leaving the page does not stop it halfway.
     */
    suspend fun switchOff(after: () -> Unit = {}): List<String> = scope.async {
        val missed = mutableListOf<String>()
        // The ship it was asked on, to the end: left halfway, the rest of
        // the stops and the key's return went to the next one.
        val a = api
        val u = shipUrl
        val s = ship
        // Not only with Orrery known present: a first check that failed left
        // it unknown, and every reader was skipped while the page said off.
        if (a != null && _availability.value != OrreryAvailability.MISSING) {
            // Skipped only when known off. One whose state could not be read
            // is sent off too (each write is a merge), and a ship that has no
            // such reader answers 404, which is nothing to stop. A ship that
            // did not answer one is not asked the rest: each was a timeout
            // more, ten requests one behind another, and each is said missed.
            var down = false
            suspend fun stop(on: Boolean?, what: String, write: suspend () -> Result<Unit>) {
                if (on == false) return
                if (down) { missed += what; return }
                write().onFailure {
                    if (it is OrreryError.Unreachable) down = true
                    if (it !is OrreryError.Refused || it.status != 404) missed += what
                }
            }
            fun here() = api === a
            suspend fun off(name: String, vararg fields: String) =
                writeSettings(a, name, buildJsonObject { fields.forEach { put(it, false) } }).map { }
            if (here() && _chatReader.value == null) loadChatReader()
            stop(_chatReader.value?.takeIf { here() }?.let { it.enabled || it.sendDms }, "reading your chats") { off("chat", "enabled", "send_dms") }
            if (here() && _mailReader.value == null && !down) loadMailReader()
            stop(_mailReader.value.takeIf { here() }, "reading your mail") { off("mail", "enabled") }
            if (here() && _generatorSettings.value == null && !down) runCatching { loadGenerator() }
            stop(_generatorSettings.value?.takeIf { here() }?.enabled, "writing your brief") { off("generator", "enabled") }
        }
        if (u != null && s != null) forget(u, s).onFailure { missed += "taking back this device's key" }
        // The switch itself, last and here: flipped first, the repo let go
        // of the ship before it could stop anything on it.
        after()
        missed
    }.await()

    /**
     * Orrery is off, here or by another device: nothing of it stays on this
     * install. Location stops, the tray's claims go, and this install's
     * key is given back on the ship, without attaching (no probe, no pipe).
     * A ship that does not answer keeps the key's row, for the next start
     * to try again.
     */
    suspend fun forget(shipUrl: String, ship: String): Result<Unit> = runCatching {
        // Another ship attached by now keeps its own pipe.
        fun elsewhere() = this.ship != null && this.ship != ship
        if (!elsewhere()) turnOff()
        db.orreryNoticed().clear(ship)
        rowLock.withLock {
            db.orreryAccounts().get(ship)?.let { row ->
                // Gone already is the state wanted, not a failure.
                runCatching { OrreryApi(http, bare, shipUrl).revoke(row.clientId) }
                    .onFailure { if (it !is OrreryError.Refused || it.status != 404) throw it }
            }
            // Again: an attach still running may have raised it since.
            // Only the pipe: location and health went off above.
            if (!elsewhere()) stopPipe()
            db.orrerySent().clear(ship)
            db.orreryAccounts().delete(ship)
        }
    }

    /**
     * Whether the queues may give or take words for [s], under
     * [pendingLock]. They hold one ship's at a time: the repo outlives a
     * ship switch on Android, and a call on one ship once rode the next
     * pass to the other. Another ship's leftovers are dropped here.
     */
    private fun holding(s: String): Boolean {
        if (ship != s) return false
        if (queuedFor != s) {
            calls.clear()
            transcripts.clear()
            queuedFor = s
        }
        return true
    }

    /** The pipe's loop stops. */
    private fun stopPipe() {
        // Off before the cancel: a pass cancelled here puts back what it
        // took only while the pipe is on, and read the other way round it
        // could still see it on.
        _enabled.value = false
        loop?.cancel()
        loop = null
    }

    /**
     * The pipe is off for good: turned off, or its key refused. The
     * location and health switches live under the pipe, so they go off
     * the screen with it, and are turned off with it: left on, the phone
     * kept waking for moves with nowhere to send them and no way to say
     * stop, and health's 3-hourly worker kept waking for no key.
     *
     * Only here, not on detach; a ship with no pipe holds it instead
     * (see [attach]). Detaching is a restart, a ship switch, an Activity going away:
     * turning the saved switch off there put it off on every cold start
     * and every time the app was swiped away, which is exactly when
     * hearing moves with the app closed matters.
     */
    private fun turnOff() {
        stopPipe()
        location.stop()
        stopHealth()
    }

    suspend fun probe() {
        val a = api ?: return
        // A probe cancelled (its screen was left) is not an absent orrery:
        // caught as one, the Actions rail went and AI settings said
        // "not asked yet" until something probed again.
        io.nisfeb.talon.util.runSuspendCatching { a.probe() }
            .onSuccess {
                if (api !== a) return
                _availability.value = it
                // Only its own failure is its to clear: the reason the
                // pipe turned itself off went with any probe that worked.
                if (_error.value != null && _error.value == probeSaid) _error.value = null
                probeSaid = null
            }
            .onFailure {
                if (api !== a) return
                _availability.value = OrreryAvailability.UNKNOWN
                // In words: Settings shows it while it waits, where it said
                // only "Checking your ship" with the reason hidden.
                probeProblemLine(it).let { line -> probeSaid = line; _error.value = line }
                retryProbe()
            }
    }

    private var retrying: Job? = null

    /** The app is in front or behind ([setForeground]); in front until told. */
    private val inFront = MutableStateFlow(true)

    /** The app came to the front, or went behind it: a failed check waits for it to come back. */
    fun setForeground(on: Boolean) {
        inFront.value = on
    }

    /**
     * A check that failed, tried again further apart each time and never
     * in step with other clients, until the ship answers. Whoever asked:
     * the first check at attach, or Settings opening. Not while the app
     * is behind, every quarter hour for nobody: one due then goes as it
     * comes back.
     */
    private fun retryProbe() {
        if (retrying?.isActive == true || api == null) return
        retrying = scope.launch {
            var failures = 0
            while (_availability.value == OrreryAvailability.UNKNOWN && probeSaid != null) {
                delay(io.nisfeb.talon.urbit.jittered(probeRetryMs(++failures, probeRetryFirstMs)))
                inFront.first { it }
                probe()
            }
        }
    }

    /**
     * Mint this install's key and start the walk. On this repo's scope:
     * left midway, a key minted on the ship and never kept here was a key
     * nobody held.
     */
    /**
     * This install's key, made once: [enable], unless it holds one or is
     * already making one. Use Orrery turns reading on for every device,
     * so each makes its own when it sees the switch on; two at once would
     * mint two keys and keep one. A failure is said where the reading is.
     */
    suspend fun ensureEnabled(): Result<Unit> {
        if (_enabled.value) return Result.success(Unit)
        val visit = left
        val job = enabling?.takeIf { it.isActive } ?: scope.async { enable() }.also { enabling = it }
        return job.await().onFailure { if (left == visit) _error.value = readProblemSentence(it) }
    }
    private var enabling: kotlinx.coroutines.Deferred<Result<Unit>>? = null

    /** Orrery's own settings page on the ship, where what is the ship's is set. */
    fun settingsPage(): String? = shipUrl?.let { it.trimEnd('/') + OrreryApi.APP_PATH + "#settings" }

    suspend fun enable(): Result<Unit> = scope.async { runCatching {
        val a = attached()
        val s = ship ?: error("Not attached to a node.")
        // Everything the ship has; the lists are only a fallback.
        val full = runCatching { a.schema() }.getOrNull()
        val key = a.mint(
            "Groundwire on $platform", by(),
            full?.let(::schemaKinds) ?: OrreryApi.KINDS,
            ((full?.let(::schemaActions) ?: OrreryApi.ACTIONS) + SHIP_APPLIES).distinct(),
        )
        scopeChecked = full != null
        // Best effort: a writer slower than this is covered by the grace
        // a new key gets in the pass's 403 (see [minted]).
        a.keyLanded(key.token)
        rowLock.withLock {
            db.orreryAccounts().upsert(OrreryAccountEntity(s, key.id, key.token))
            minted(s, key.id)
        }
        // Left meanwhile: the key is kept for it, and its next attach starts the loop.
        if (api !== a) return@runCatching
        _enabled.value = true
        location.pause(false)
        _error.value = null
        startLoop()
    } }.await()

    /** Revoke the key on the ship and forget it here, on this repo's scope as [enable] is. */
    suspend fun disable(): Result<Unit> = scope.async { runCatching {
        val a = api
        val s = ship ?: return@runCatching
        // All under the lock a pass writes back under and replaces the
        // key under: one still running cannot put back the row this
        // deletes, and a key replaced between the revoke and the delete
        // stayed good on the ship with nobody holding it.
        rowLock.withLock {
            // The one step that can fail goes first. It used to go after
            // the loop was stopped and the records wiped, so an unreachable
            // ship left the switch on, the pipe dead and every record gone,
            // and the next pass would have made twins of what it had merged.
            db.orreryAccounts().get(s)?.let { row ->
                // A key the ship has already dropped answers 404; that is
                // the state we want, not a failure to report.
                runCatching { a?.revoke(row.clientId) }
                    .onFailure { if (it !is OrreryError.Refused || it.status != 404) throw it }
            }
            // Off before the row goes, so nothing between the two sees the
            // pipe on and keeps words for it.
            if (api === a) turnOff()
            db.orrerySent().clear(s)
            db.orreryAccounts().delete(s)
        }
        if (api === a) _error.value = null
    } }.await()

    private fun startLoop() {
        loop?.cancel()
        loop = scope.launch {
            while (isActive) {
                // A pass that throws is a pass lost, never the pipe: the
                // loop ended there once, and nothing said so.
                try {
                    push()
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    // Throwable: an Error from a local model's runtime
                    // ended the loop here, and nothing said so.
                    Log.w(TAG, "pass failed", e)
                    _error.value = readProblemSentence(e)
                }
                // A failed pass waits longer each time (see the failure rule
                // in [push]), in steps of ten minutes, so a pass that
                // succeeds from elsewhere, a push from the screen or a
                // confirm, ends a long wait at the next step.
                var left = if (failuresInARow > 0) backoff(failuresInARow) + kotlin.random.Random.nextLong(0, 60_000) else PUSH_EVERY_MS
                var waited = 0L
                while (left > 0) {
                    val step = minOf(left, PUSH_EVERY_MS)
                    delay(step)
                    waited += step
                    left = passWaitLeft(left - step, waited, failing = failuresInARow > 0, inFront = inFront.value)
                }
            }
        }
    }

    /**
     * One pass and nothing kept, for a background worker: attach without
     * a loop or a probe, push, then let the model and the ship go, so a
     * runtime of a gigabyte does not stay resident after the work.
     */
    suspend fun pass(shipUrl: String, ship: String) = headless(shipUrl, ship) { push() }

    /**
     * Attached for [block] alone, with no loop, probe or beacon, then let
     * go: a background pass, or a dictation's orrery tools. Never
     * [attach] for these: [detach] after it would take the proposals and
     * notifications of whatever the app has attached.
     */
    suspend fun <T> headless(shipUrl: String, ship: String, block: suspend () -> T): T {
        this.shipUrl = shipUrl
        this.ship = ship
        api = OrreryApi(http, bare, shipUrl)
        try {
            return block()
        } finally {
            runCatching { LocalModels.reset() }
            cloudModel?.close()
            cloudModel = null
            api = null
            this.ship = null
            this.shipUrl = null
        }
    }

    /**
     * One pass over every source. Safe to call any time, and safe to
     * run again from nothing: the ship is asked what it already has
     * before anything is made, and a body is created once or never. Replaying used to
     * recreate whatever the owner's consolidation had just merged away.
     */
    suspend fun push() {
        val a = api ?: return
        val s = ship ?: return
        if (db.orreryAccounts().get(s) == null) return
        if (_pushing.value) return
        _pushing.value = true
        // One pass in the process at a time. The app's loop and the
        // background worker each hold a repo of their own over the same
        // rows and the same local model: run together, they wrote each
        // other's cursors back and whichever finished first closed the
        // model the other was still reading with. The row is read under
        // the lock, so the cursors this pass starts from are the ones
        // the pass before it left.
        var locked = false
        var callsForRetry: List<((String, String?) -> String) -> Facts> = emptyList()
        var spokenForRetry: List<Heard> = emptyList()
        var confirmed: List<io.nisfeb.talon.data.OrreryNoticedEntity> = emptyList()
        var token: String? = null
        // Model runs the pass has spent: a failure after them buys them
        // again, and only that is worth waiting longer for.
        var ran = 0
        // Put back what this pass took from the queues, for the next one,
        // unless the pipe is off or the queues have moved to another ship.
        suspend fun putBack(c: List<((String, String?) -> String) -> Facts>, t: List<Heard>) = pendingLock.withLock {
            if (_enabled.value && holding(s)) {
                calls.addAll(0, c)
                transcripts.addAll(0, t)
            }
        }
        suspend fun requeue() = putBack(callsForRetry, spokenForRetry)
        // Whether the row this pass read is still the pipe: not turned
        // off, and its key not replaced, while the pass ran.
        suspend fun stillOurs() = db.orreryAccounts().get(s)?.token == token
        try {
            // Inside the try, so a pass cancelled while it waits for the
            // lock still clears [_pushing]. Outside it, the flag stayed
            // set and every later pass returned at once: the pipe went
            // quiet until the process restarted.
            passLock.lock()
            locked = true
            // Under the lock: a key replaced while another pass still
            // sent with the old one got that pass a 403, which turned the
            // pipe off and deleted the row holding the new key.
            db.orreryAccounts().get(s)?.let { ensureScope(s, it) }
            val row = db.orreryAccounts().get(s) ?: return
            token = row.token
            val nowMs = now()
            db.orreryNoticed().expirePending(s, nowMs, nowMs - STATUS_MAX_AGE_MS)
            var facts = Facts()
            // Claims the owner confirmed in the tray. They wait in the
            // table, not in memory, until a pass has put them on the
            // ship: a process killed before the pass used to lose them,
            // after they had already left the tray.
            confirmed = db.orreryNoticed().confirming(s).filter { n ->
                val f = oneItem("claim ${n.id}") { factsOf(n) }
                if (f != null) facts += f else db.orreryNoticed().setState(n.id, "unreadable")
                f != null
            }
            // A call's words, taken here rather than inside the triage, so
            // a pass that fails can put them back: nothing else keeps them.
            val spoken = pendingLock.withLock { if (holding(s)) transcripts.toList().also { transcripts.clear() } else emptyList() }
            spokenForRetry = spoken
            // What the ship has, which is what a client goes by. It is
            // never told what this install remembers.
            // Required: a pass with no view of the ship's bodies made
            // everyone again from their @p, the twins of whoever the owner
            // had merged. No answer here fails the pass, to be tried again.
            val raw = a.stateJson(row.token)
            val view = a.viewOf(raw)
            val sent = db.orrerySent()
            val record = mutableListOf<io.nisfeb.talon.data.OrrerySentEntity>()
            fun remember(key: String, value: String = "") {
                record += io.nisfeb.talon.data.OrrerySentEntity(s, key, value, nowMs)
            }

            val book = book()
            val people = People(a, row.token, sent, s, view.bodies)
            // Calls made since the last pass, their speakers resolved now.
            callsForRetry = pendingLock.withLock { if (holding(s)) calls.toList().also { calls.clear() } else emptyList() }
            callsForRetry.forEach { make -> oneItem("a call") { make(people::idFor) }?.let { facts += it } }
            // Read once: the table holds every peer ever seen, and the
            // triage below wants the same few.
            val known = db.contacts().all().filter { it.ship == s || it.ship in book }
            for (c in known) oneItem("contact ${c.ship}") {
                val handle = shipHandle(c.ship)
                val id = people.idFor(c.ship, c.nickname ?: handle)
                val body = personBody(c, id, handle, shipHandleLong(c.ship))
                // A body the ship does not have is made. One it has is
                // taught the names it lacks and nothing else: an upsert
                // carrying aliases alone unions them and leaves the
                // ship's own name, so a new nickname arrives without
                // remaking a body the owner may have merged. What the
                // ship goes by is read from the ship, not remembered.
                facts += Facts(bodies = teachNames(body, people.goesBy(body.id)))
            }

            // The ship reads the owner's chats (orrery 39), the calendar's
            // events (orrery 47) and the mail itself: read here too, each
            // was read twice and every fact written twice.
            val triaged = triage(a, spoken, s, nowMs, known, view) { key, value -> remember(key, value) }
            facts += triaged.facts
            ran = triaged.ran
            // Calls the triage did not finish go back once the pass has put
            // what it read of them on the ship, from where it stopped. A
            // pass that fails puts every call back from where it began:
            // resumed at once, the turns it had read were lost with it.


            // Only what the key's schema lists: a row on an attribute the
            // owner has not named sits outside their vocabulary, and one on
            // a kind the key may not see got the whole batch refused with
            // a 403, which read as the key revoked and turned the pipe off.
            view.attrs.takeIf { it.isNotEmpty() }?.let { attrs ->
                val (listed, not) = facts.observations.partition { o -> attrs[o.subject.substringBefore('/')]?.contains(o.attr) == true }
                val (seen, unseen) = facts.bodies.partition { b -> b.id.substringBefore('/') in attrs }
                // A kind the ship has and this key cannot see is the key
                // behind the schema, not the owner's vocabulary: measured
                // again at once, and the pass tried again under a key that
                // sees it, rather than its records written for facts that
                // never went.
                val blind = (not.map { it.subject.substringBefore('/') } + unseen.map { it.id.substringBefore('/') })
                    .filter { it !in attrs }.toSet()
                // Once an hour at most: a re-mint the ship keeps refusing
                // (fifty keys, or more kinds than a key may hold) failed
                // every pass after its model runs, and moved nothing. Past
                // that the facts are dropped, as an unnamed attribute is.
                val lastMeasure = db.orrerySent().get(s, SCOPE_KEY)?.value?.toLongOrNull() ?: 0L
                if (blind.isNotEmpty() && nowMs - lastMeasure > BLIND_RETRY_MS) {
                    val full = runCatching { a.schema() }.getOrNull()?.let(::schemaKinds).orEmpty()
                    if (blind.any { it in full }) {
                        db.orrerySent().forget(s, SCOPE_KEY)
                        scopeChecked = false
                        error("this install's key cannot see ${blind.filter { it in full }.joinToString()}; a key that can is asked for")
                    }
                }
                if (not.isNotEmpty() || unseen.isNotEmpty()) {
                    Log.i(TAG, "${not.size + unseen.size} not written, outside the key's schema: " +
                        (not.map { "${it.subject.substringBefore('/')}.${it.attr}" } + unseen.map { it.id.substringBefore('/') }).distinct().joinToString())
                    facts = facts.copy(observations = listed, bodies = seen)
                }
            }
            var refused = 0
            var firstReason: String? = null
            // The ship answers a bad item in its 200, beside the good ones:
            // a 400 is a batch it cannot read at all, which fails the pass.
            for (batch in batches(facts)) {
                a.observe(batch, row.token).refused.forEach {
                    refused++
                    if (firstReason == null) firstReason = it.error
                    Log.w(TAG, "refused: ${it.error}")
                }
            }
            // Rule 16: once the facts are on the ship, and only then,
            // ask for a pass now. The generator otherwise waits out the
            // owner's cooldown, so a breakdown at five past ten would
            // sit until eleven. The ship stores nothing about urgency
            // and counts this against the owner's own small daily cap,
            // so a "held" is an answer rather than a failure.
            triaged.urgentAbout?.let { about ->
                // The ship answers a batch before its writer applies it:
                // asked at once, the pass read the state without the facts
                // that called for it, and spent the owner's small cap.
                // ponytail: a pause, not a read back; the writer lands a
                // batch in well under a second.
                delay(2_000)
                runCatching { a.generate(row.token, about) }
                    .onSuccess { Log.i(TAG, "urgent pass: $it (${about.joinToString().ifBlank { "the owner" }})") }
                    .onFailure { Log.i(TAG, "urgent pass not asked for: ${it.message}") }
            }
            // Turned off, or given a new key, while this pass ran: nothing
            // it did is written back. Its cursor write brought back the row
            // turning off had just deleted, and the next launch turned the
            // pipe on again with a revoked key. Checked and written under
            // the lock turning off takes, so it cannot come in between.
            val ours = rowLock.withLock {
                stillOurs().also {
                    if (it) {
                        // Only once the ship has taken them: a pass that
                        // failed halfway must be free to say them again.
                        if (record.isNotEmpty()) sent.putAll(record)
                        confirmed.forEach { n -> db.orreryNoticed().setState(n.id, "confirmed") }
                    }
                }
            }
            if (!ours) {
                requeue()
                return
            }
            // What is open, for the tray and the notifications.
            runCatching { a.actions(row.token, status = "open") }
                .onSuccess { if (api === a) published(it) }
                .onFailure { Log.i(TAG, "actions skipped: ${it.message}") }
            // Before the check: turns of a call nobody read are kept nowhere
            // else, and [putBack] itself drops them if the pipe is off.
            if (triaged.unread.isNotEmpty()) putBack(emptyList(), triaged.unread)
            if (!rowLock.withLock { stillOurs() }) return
            if (api !== a) return
            failuresInARow = 0
            _lastPushMs.value = nowMs
            _error.value = listOfNotNull(
                "$refused refused: ${firstReason ?: "no reason given"}".takeIf { refused > 0 },
                "The model did not answer: ${triaged.modelDownWhy ?: "no reason given"}. What it would have read waits for it.".takeIf { triaged.modelDown },
            ).joinToString(" ").ifEmpty { null }
        // What a failed pass does with what it carried: one rule. A key
        // the ship refuses turns the pipe off. Anything else, a busy or
        // updating ship, no answer, one cut off halfway, a batch refused
        // whole, a fault here, is tried again: the calls and transcripts
        // go back on the queue and the claims stay in the table. The loop
        // waits longer each time, unless nothing answered at all and no
        // model runs were spent. A fault in reading one item, or the
        // ship refusing a few items, costs those items alone ([oneItem],
        // [observeSplitting]) and is not here; a model that did not answer
        // holds what it would have read and is not a failure either.
        } catch (e: OrreryError.Refused) {
            // In words: "HTTP 500: <its reason>" was the line under the row.
            if (api === a) _error.value = readProblemSentence(e)
            // Only "forbidden" is the key refused. The ship answers 403
            // too for a batch reaching past the key's scope, and for a
            // read-only key, neither of which is the key gone; and for a
            // key it has minted and not stored yet, which is a key not
            // there yet, and was turning the pipe off as it was turned on.
            val fresh = token?.let { keyFresh(s, it) } == true
            if (e.status == 403 && e.reason == "forbidden" && !fresh) {
                // Deleted before anything is cancelled: turning off cancels
                // the loop this pass may run in, and a delete after that
                // never ran, so the next launch turned the pipe on again
                // with the key the ship had just refused. Unless the key
                // has been replaced since.
                val ours = kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    rowLock.withLock { stillOurs().also { if (it) db.orreryAccounts().delete(s) } }
                }
                if (ours && api === a) {
                    _error.value = "Your node no longer accepts this install's key. Turn the pipe on again to mint a new one."
                    turnOff()
                } else {
                    requeue()
                }
            } else {
                if (ran > 0 || costTheShip(e)) failuresInARow++
                requeue()
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            // The loop restarted mid-pass: what it took waits for the
            // next one. A detach, a ship switch or turning the pipe off
            // drops it instead ([putBack]).
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { requeue() }
            throw e
        } catch (e: Throwable) {
            // Throwable: an Error here skipped the put back, and the calls
            // it took exist nowhere else. The loop carries on after it.
            if (api === a) _error.value = readProblemSentence(e)
            if (e !is OrreryError) Log.w(TAG, "pass failed", e)
            if (ran > 0 || costTheShip(e)) failuresInARow++
            requeue()
        } finally {
            if (locked) passLock.unlock()
            _pushing.value = false
        }
    }

    /** A call's words on the queue, and the turn to read from: one the model stopped answering in resumes there. */
    private data class Heard(val address: String, val lines: List<Spoken>, val from: Int = 0)

    /** When a key was minted, for the grace it gets while the ship stores it. */
    /**
     * Whether [token] is this ship's key here, made within [KEY_GRACE_MS]:
     * one the ship may not have stored yet, whose 403 is not the key gone.
     */
    private suspend fun keyFresh(s: String, token: String): Boolean =
        db.orreryAccounts().get(s)?.takeIf { it.token == token }
            ?.let { r -> db.orrerySent().get(s, "minted:${r.clientId}")?.atMs }
            ?.let { now() - it < KEY_GRACE_MS } == true

    /**
     * "Set up this device again", where the ship refused this device's key:
     * a new one, unless the key here was made within [KEY_GRACE_MS], which
     * the ship refuses until it has stored it. Minted again then, it made a
     * key more for each tap while the first was still landing.
     */
    suspend fun setUpAgain(): Result<Unit> {
        val s = ship
        val row = s?.let { db.orreryAccounts().get(it) }
        if (s != null && row != null && keyFresh(s, row.token)) return Result.success(Unit)
        return enable()
    }

    private suspend fun minted(s: String, clientId: String) =
        db.orrerySent().put(io.nisfeb.talon.data.OrrerySentEntity(s, "minted:$clientId", "", now()))

    /** Passes in a row that failed; the loop waits longer after each ([backoff]). */
    private var failuresInARow = 0

    /**
     * One item of a pass, a post, a call, a claim, an event: a fault in
     * reading it costs that item, never the pass. A pass that failed on
     * one bad item failed the same way on every pass after, and nothing
     * behind it ever moved. No answer from the ship is not the item's
     * fault: that fails the pass, which is tried again with the item in
     * it. A model that does not answer holds the item instead
     * ([Reading.modelDown]).
     */
    private inline fun <T> oneItem(what: String, block: () -> T): T? = try {
        block()
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        if (e is OrreryError || io.nisfeb.talon.util.isTransientNetworkError(e)) throw e
        Log.w(TAG, "$what skipped", e)
        null
    }


    /** Measured once a run: a key that covered the schema a minute ago still does. */
    private var scopeChecked = false

    /**
     * A key lacking any kind, attribute or action kind the ship has is
     * replaced with one that has them all, and the old one revoked. Keys
     * minted before orrery had activities, or before the brief needed
     * sensitive: write, are what this catches. A key the ship will not
     * read the state for is left alone: that is the owner revoking it,
     * and a new key would overrule them.
     */
    private suspend fun ensureScope(s: String, row: OrreryAccountEntity) {
        if (scopeChecked) return
        val a = api ?: return
        // Twice a day is enough for a schema the owner changes by hand,
        // and a background pass builds a new repo every time: without
        // this it asked the ship for the schema and the state on every
        // wake, which is two seconds of the ship for an answer that
        // almost never differs.
        val checked = db.orrerySent().get(s, SCOPE_KEY)?.value?.toLongOrNull() ?: 0L
        if (now() - checked < SCOPE_GAP_MS) {
            scopeChecked = true
            return
        }
        val full = runCatching { a.schema() }.getOrNull() ?: return
        val mine = runCatching { a.stateJson(row.token)["schema"] as? JsonObject }.getOrNull() ?: return
        suspend fun measured() {
            scopeChecked = true
            db.orrerySent().put(io.nisfeb.talon.data.OrrerySentEntity(s, SCOPE_KEY, now().toString(), now()))
        }
        if (scopeCovers(mine, full)) {
            measured()
            return
        }
        // A mint refused is measured all the same, so it is tried again in
        // twelve hours rather than on every pass.
        val minted = runCatching { a.mint("Groundwire on $platform", by(), schemaKinds(full), (schemaActions(full) + SHIP_APPLIES).distinct()) }
            .onFailure { Log.w(TAG, "could not mint a key with the whole scope: ${it.message}") }
            .getOrNull() ?: return measured()
        // Waited for, as far as it goes: a key the ship has not stored yet
        // is forbidden, and revoked before it lands it answered 404 and
        // then landed anyway, a full-scope key nobody held, one more on
        // every pass until the ship's fifty were gone. A slower writer is
        // covered by the grace a new key gets ([minted]).
        a.keyLanded(minted.token)
        // Only over the row it measured: turned off meanwhile, the new
        // key is given back rather than the row made again.
        val replaced = rowLock.withLock {
            (db.orreryAccounts().get(s)?.token == row.token).also {
                if (it) {
                    db.orreryAccounts().upsert(row.copy(clientId = minted.id, token = minted.token))
                    minted(s, minted.id)
                }
            }
        }
        if (!replaced) {
            runCatching { a.revoke(minted.id) }
            return
        }
        runCatching { a.revoke(row.clientId) }
        measured()
        Log.i(TAG, "replaced this install's key with one that has the whole scope")
    }

    /**
     * Which body a ship's person is, asked of the state view first, then
     * of resolve, and only then made up. A person the ship keeps under
     * another name is that person: writing to an id built from the @p
     * would be the twin all over again.
     */
    private class People(
        private val api: OrreryApi,
        private val token: String,
        private val sent: io.nisfeb.talon.data.OrrerySentDao,
        private val ourShip: String,
        bodies: List<KnownBody>,
    ) {
        private val byShip: Map<String, String> = bodies.mapNotNull { b -> b.ship?.let { it to b.id } }.toMap()
        private val names: List<Pair<String, String>> = bodies.filter { it.id.startsWith("person/") }.map { (it.name ?: "") to it.id }
        private val called: Map<String, Set<String>> =
            bodies.associate { b -> b.id to (b.aliases + listOfNotNull(b.name)).toSet() }
        private val decided = mutableMapOf<String, String>()

        /** What the ship already calls a body it has, or null when it has no such body. */
        fun goesBy(id: String): Set<String>? = called[id]

        /** Never suspends on the ship more than once per person per pass. */
        fun idFor(ship: String, name: String?): String {
            if (ship == ourShip) return "person/me"
            decided[ship]?.let { return it }
            val fromState = byShip[ship]
                ?: names.firstOrNull { (n, _) -> name != null && samePerson(n, name) }?.second
                ?: personId(ship)
            decided[ship] = fromState
            return fromState
        }
    }
    /** What one pass reads with: the ship's bodies, the model if any, and the gate. */
    private class Reading(
        val bodies: List<KnownBody>,
        val index: NameIndex,
        val attrs: Map<String, List<String>>,
        val notes: Map<String, Map<String, String>>,
        /** The action kinds the key may propose and their payload shapes. */
        val schema: JsonObject,
        val model: LocalModel?,
        val gate: PatternGate?,
        var modelRuns: Int = 0,
        /** The decision model, when it is on and there is a key for it. */
        val decider: Decider? = null,
        /** The gate's threshold when the gate is on, else null. */
        val threshold: Double? = null,
        /** The score a body needs for the reader to see it, when Jev chooses them, else null. */
        val keep: Double? = null,
        var day: DecideDay = DecideDay(),
        /** What the pass has done, written only once the ship has taken it. */
        var remember: (String, String) -> Unit = { _, _ -> },
        /** What a message has to score before the ship is asked for a pass now, or null. */
        val escalate: Double? = null,
        /**
         * The bodies an urgent message was about, rule 16. One request a
         * pass, however many messages say the same thing: the ship's
         * settle folds them anyway and the owner's daily cap is small.
         */
        var urgentAbout: List<String>? = null,
        /**
         * The model gave no answer this pass: out of credit, rate
         * limited, down. What it would have read waits for a pass it
         * answers in, as what the model runs did not reach does. Read
         * as having said nothing, it was marked read and never read.
         */
        var modelDown: Boolean = false,
        /** What the model's failure said: an empty balance says so, and the owner can top up. */
        var modelDownWhy: String? = null,
    ) {
        /** Every body id the pass can see: what a payload's refs are checked against. */
        val known: Set<String> by lazy { bodies.mapTo(HashSet()) { it.id } }

        /** What the ship calls [id], as the pass already read it. */
        fun nameOf(id: String): String? = bodies.firstOrNull { it.id == id }?.let { it.name ?: it.id }
    }

    /** The decision model, when the owner has turned it on and the vendor names one. */
    private fun decider(): Pair<Decider, DecideSettings>? {
        val d = decide?.settings?.value?.under(cloud?.config?.invoke())?.onVendor(cloud?.config?.invoke())?.takeIf { it.on } ?: return null
        val key = cloud?.config?.invoke()?.let(::decisionKey) ?: return null
        // The bare client: the ship's cookie has no business at OpenRouter or the vendor.
        return OpenRouterDecider(bare, key, d) to d
    }

    /** The pass reads the state once and hands it down: every read costs the ship a second of its single thread. */
    private suspend fun reading(s: String, view: StateView): Reading {
        val model = readWith ?: cloudModelIfOn() ?: (if (isLocalTriageSupported) LocalModels.best()?.second else null)
        val emb = embedder
        val gate = if (model != null && emb != null) runCatching {
            val yes = db.orreryNoticed().snippets(s, "confirmed", GATE_EXAMPLES)
            val no = db.orreryNoticed().snippets(s, "discarded", GATE_EXAMPLES)
            // Built from up to a hundred embeddings, and the same
            // examples build the same gate, so it is built again only
            // when the tray has moved. A gate that could not be built
            // is tried again next pass.
            gateBuilt?.takeIf { it.first == yes to no }?.second
                ?: PatternGate.build(emb, yes, no)?.also { gateBuilt = (yes to no) to it }
        }.getOrNull() else null
        val dec = if (model != null) decider() else null
        return Reading(
            view.bodies, NameIndex(view.bodies), view.attrs, view.notes, view.schema, model, gate,
            decider = dec?.first, threshold = dec?.second?.takeIf { it.gate }?.threshold,
            escalate = dec?.second?.escalate,
            keep = dec?.second?.takeIf { it.relevance }?.keep,
        )
    }

    /**
     * The funnel over the transcripts published since the last pass
     * and the contacts' status lines: the ones go
     * through the rules and, where there is one, the model, against
     * the ship's own bodies. Each claim lands in the tray, or goes
     * straight up when the person has trusted that kind of claim. A
     * claim already noticed is the same row again.
     */
    private suspend fun triage(
        a: OrreryApi,
        /** Calls transcribed since the last pass, taken off the queue by the pass. */
        spoken: List<Heard>,
        s: String,
        nowMs: Long,
        /** The people in the owner's book, as this pass already read them. */
        contacts: List<io.nisfeb.talon.data.ContactEntity>,
        /** The state as this pass read it, so the triage adds no read of its own. */
        view: StateView,
        remember: (String, String) -> Unit,
    ): Triaged {
        // Status lines change when nothing is said, so they are counted
        // in before the pass decides it has nothing to do.
        val lines = contacts.mapNotNull { c -> contactStatus(c)?.let { (line, at) -> Triple(c.ship, line, at) } }
        val read = db.orrerySent().some(s, lines.map { "status:${it.first}" }).associate { it.key to it.value }
        val fresh = lines.filter { (ship, line, _) -> read["status:$ship"] != line.hashCode().toString(16) }
        // Historical status lines (older than STATUS_MAX_AGE_MS) are marked read
        // without triaging so a fresh DB, re-enable, or newly added contact never
        // floods the Noticed tray with old status update suggestions.
        val (recent, stale) = fresh.partition { (_, _, at) -> nowMs - at <= STATUS_MAX_AGE_MS }
        for ((ship, line, _) in stale) {
            remember("status:$ship", line.hashCode().toString(16))
        }
        if (spoken.isEmpty() && recent.isEmpty()) return Triaged()
        // A phone with a computer on the job leaves the reading to it. The
        // phone's cursor still moves; the computer reads these from its
        // own, which did not. ponytail: a computer that never returns
        // leaves them unread; a second cursor would need a column, and
        // the table is already on testers' phones.
        val yielded = io.nisfeb.talon.ui.isTouchPrimary &&
            runCatching { computerActive(a.clients(), nowMs) }.getOrDefault(false)
        _yielding.value = yielded
        if (yielded) {
            // Advance this phone's status markers while yielding so it does not
            // replay old contact statuses later if the computer goes offline.
            for ((ship, line, _) in recent) {
                remember("status:$ship", line.hashCode().toString(16))
            }
        }
        // A call recorded here is this phone's alone: the computer never
        // has its words, so the phone reads those itself.
        if (yielded && spoken.isEmpty()) return Triaged()
        val r = reading(s, view)
        // Yielding, the calls are all this phone reads.
        val readStatus = if (yielded) emptyList() else recent
        r.remember = remember
        var up = Facts()
        // A call's words, by speaker: each run of one voice is one message.
        // Calls first, and whole: they are few, their words are kept
        // nowhere else, and read after the mail they waited behind all
        // of a busy day's. A long call held to the pass's model runs
        // had its later turns read by the rules alone, and then was gone.
        // A model that stops answering sends the call back, whole.
        val unread = mutableListOf<Heard>()
        for (h in spoken) {
            val said = mergeSpoken(h.lines)
            var i = h.from
            // A turn that faults costs that turn: around the whole loop, it
            // stopped the call there, and the turns after it were lost.
            while (i < said.size && !r.modelDown) {
                oneItem("call ${h.address} turn $i") {
                    val sp = said[i]
                    val before = said.subList(maxOf(0, i - ModelExtractor.CONTEXT_MESSAGES), i).map { it.ship to it.text }
                    up += triageText(r, s, nowMs, sp.text, sp.ship, nowMs, h.address, "$i", "talon-call", "${h.address}#$i", before, budgeted = false)
                }
                if (!r.modelDown) i++
            }
            // Stopped partway, the call goes back from the turn the model
            // did not answer: sent back whole, a call longer than the
            // provider's burst bought its first turns again every pass and
            // never finished.
            if (r.modelDown && i < said.size) unread += h.copy(from = i)
        }
        // A status line, read the way a message is read. Once per line:
        // the digest is of the words, so a line put back says nothing new.
        // One the model has no run or no answer for is left unrecorded,
        // and read on a pass that has one.
        for ((ship, line, at) in readStatus.take(STATUS_PER_PASS)) {
            if (r.modelDown || (r.model != null && r.modelRuns >= MODEL_PER_PASS)) break
            oneItem("status of $ship") {
                up += triageText(
                    r, s, nowMs, line, ship, at.coerceAtMost(nowMs), "contact:$ship", ship,
                    "contacts", "talon://profile/$ship",
                )
            }
            if (r.modelDown) break
            remember("status:$ship", line.hashCode().toString(16))
        }
        tally(s, r.day, nowMs)
        return Triaged(up, r.urgentAbout, unread, ran = r.modelRuns, modelDown = r.modelDown, modelDownWhy = r.modelDownWhy)
    }

    /** What one triage read. */
    private data class Triaged(
        val facts: Facts = Facts(),
        /** The bodies to ask the ship to look at now, or null for the usual wait. */
        val urgentAbout: List<String>? = null,
        /** Calls this pass took and did not read, for the next one. */
        val unread: List<Heard> = emptyList(),
        /** Model runs the pass spent: what a failure after it would buy again. */
        val ran: Int = 0,
        /** The model gave no answer, and what it would have read waits. */
        val modelDown: Boolean = false,
        val modelDownWhy: String? = null,
    )

    /**
     * The day's count of what the decision model did, kept with the rest
     * of this install's orrery record and logged as two lines: what the
     * gate read and skipped against what both models cost, and what the
     * status check kept and dropped. Those lines are the case for both.
     */
    private suspend fun tally(s: String, add: DecideDay, nowMs: Long) {
        if (add == DecideDay()) return
        val day = localDay(nowMs)
        val now = keptDay(s, day) + add
        db.orrerySent().put(io.nisfeb.talon.data.OrrerySentEntity(s, "decide:$day", Json.encodeToString(DecideDay.serializer(), now), nowMs))
        io.nisfeb.talon.ai.AiSpend.add(io.nisfeb.talon.ai.AiFeature.OrreryTriage.name, add.analystUsd, nowMs)
        io.nisfeb.talon.ai.AiSpend.add(io.nisfeb.talon.ai.AiSpend.JEV, add.gateUsd + add.checkUsd + add.pickUsd, nowMs)
        now.lines(day).forEach { Log.i(TAG, it) }
    }

    /** One text through the rules and the model; what it claims goes to the tray or up. */
    private suspend fun triageText(
        r: Reading,
        s: String,
        nowMs: Long,
        text: String,
        author: String,
        atMs: Long,
        whom: String,
        postId: String,
        kind: String,
        sourceId: String,
        /** What was said before this, in the same conversation, for reading only. */
        context: List<Pair<String, String>> = emptyList(),
        /** Held to the pass's model runs; a call's turns are not, see [triage]. */
        budgeted: Boolean = true,
    ): Facts {
        var up = Facts()
        // The rules first, then the model where there is one: the same
        // claim from both is one row, and the rules got there.
        val byRules = ruleFacts(text, author, atMs, s, r.index)
        val emb = embedder
        // The gate, once the person has taught it: a message that reads
        // like what they discard does not spend a model run.
        val worth = r.gate == null || emb == null ||
            (runCatching { emb.embed(text) }.getOrNull()?.let { r.gate.worthAModel(it) } ?: true)
        var byModel: List<Noticed> = emptyList()
        var plan: ModelExtractor.Plan? = null
        // A question states nothing, and the analyst never reads one, so
        // neither does the gate.
        val earlier = context.map { it.second }
        // What the message names first, then people: wherever a list is
        // cut, this decides what is cut. Worked out once, and only if
        // the reader or the escalate question asks for it.
        val ranked by lazy { rankBodies(r.bodies, r.index, text, earlier) }
        // Not once it has stopped answering: the rest of a call or a
        // thread each waited out the model's whole timeout again.
        if (r.model != null && !r.modelDown && worth && (!budgeted || r.modelRuns < MODEL_PER_PASS) && forTheReader(text)) {
            val model = r.model
            val dec = r.decider
            val from = r.index.authorId(author, s)
            val say: (String) -> Unit = { Log.i(TAG, "$sourceId $it") }
            val analyst: suspend () -> List<Noticed> = {
                r.modelRuns++
                // Jev chooses what the reader sees, when asked to: the few
                // bodies the message is about rather than the first sixty.
                val keep = r.keep
                val seen = if (dec != null && keep != null) {
                    val p = Relevance.pick(dec, text, from, earlier, ranked)
                    say(p.note)
                    val chosen = Relevance.chosen(ranked, p, keep, from)
                    r.day = r.day.copy(picked = r.day.picked + 1, pickedBodies = r.day.pickedBodies + chosen.size, pickUsd = r.day.pickUsd + p.costUsd)
                    chosen
                } else ranked
                ModelExtractor.extract(model, r.index, seen, text, author, atMs, s, r.attrs, r.notes, context, onPlan = { plan = it }, onNoAnswer = { e ->
                    r.modelDown = true
                    r.modelDownWhy = e.message ?: e::class.simpleName
                    // An Error is the runtime: the ladder moves past it next pass.
                    if (e !is Exception) LocalModels.broke(model.rung)
                })
                    .also { r.day = r.day.copy(analystUsd = r.day.analystUsd + (model.lastCostUsd ?: 0.0)) }
            }
            byModel = if (dec != null && r.threshold != null && forTheGate(text)) {
                val (g, rows) = Gate.around(dec, r.threshold, text, from, earlier, ranked, say, analyst)
                r.day = r.day.copy(
                    read = r.day.read + (if (g.read) 1 else 0),
                    skipped = r.day.skipped + (if (g.read) 0 else 1),
                    gateUsd = r.day.gateUsd + g.costUsd,
                )
                rows
            } else analyst()
            // Rule 8, held by a model that cannot answer outside the set:
            // a status that is a feeling never reaches the tray or the ship.
            if (dec != null && byModel.isNotEmpty()) {
                val (kept, t) = StatusCheck.filter(dec, text, from, byModel, say)
                byModel = kept
                r.day += t
            }
        }
        // A plan fixed in time is the owner's to put on the calendar: a
        // proposal on the ship, about the author and whom it names.
        plan?.let { p ->
            val about = (listOf(r.index.authorId(author, s)) + r.index.find(text).map { it.first.id }).filter { r.index.has(it) }.distinct().take(5)
            proposePlan(s, sourceId, p, about, r)
        }
        // A cancelled occurrence is written as a fact whatever else
        // happens; the calendar still holding it is the owner's to
        // decide, so it is offered rather than done.
        for (n in (byRules + byModel)) {
            if (n.attr != "skipped" || !n.subject.startsWith("activity/")) continue
            val iso = n.value.asText() ?: continue
            proposeCancel(s, sourceId, n.subject, iso, r)
        }
        // Rule 16: the reader is the only thing with the words in front
        // of it, so the reader decides whether this is a thing somebody
        // needs help with inside the hour. Asked once the claims have
        // survived validation, and at most once a pass.
        val kept = byRules + byModel
        val esc = r.escalate
        if (r.decider != null && esc != null && kept.isNotEmpty() && r.urgentAbout == null) {
            val p = Escalate.sure(r.decider, text, r.index.authorId(author, s), earlier, ranked, kept)
            if (p >= esc) {
                r.urgentAbout = Escalate.about(kept)
                Log.i(TAG, "$sourceId reads as help needed within the hour ($p): asking the ship for a pass")
            }
        }
        for (n in kept) {
            // Drop temporary claims whose validity window already passed.
            if (n.untilMs != null && n.untilMs <= nowMs) continue
            val trusted = trusted(s, n.attr)
            val entity = OrreryNoticedEntity(
                id = noticedId(sourceId, n.subject, n.attr, n.value), ship = s, subject = n.subject, attr = n.attr,
                valueJson = n.value.toString(), atMs = n.atMs, untilMs = n.untilMs, conf = n.conf,
                sourceKind = kind, sourceId = sourceId, bodyJson = n.body?.toJson()?.toString(),
                whom = whom, postId = postId, snippet = text.take(200),
                state = if (trusted) "confirmed" else "pending", createdMs = nowMs,
            )
            db.orreryNoticed().insertIfNew(entity)
            // The claim goes to the ship until the ship has taken it. It
            // used to go only on the pass that first noticed it, so a
            // pass that failed after the row was written left a claim
            // confirmed here that the ship was never told about.
            val told = "fact:${entity.id}"
            if (trusted && db.orrerySent().get(s, told) == null) {
                up += factsOf(entity)
                r.remember(told, "")
            }
        }
        return up
    }

    /**
     * A plan a message fixed in time, filed once per message as a
     * calendar action for the owner to approve. The ship answers a twin
     * of an open one with that one, and this install remembers the
     * message, so a replayed pass files nothing new.
     */
    private suspend fun proposePlan(s: String, sourceId: String, p: ModelExtractor.Plan, about: List<String>, r: Reading) {
        val key = "plan:$sourceId"
        if (db.orrerySent().get(s, key) != null) return
        proposeCalendar(s, sourceId, key, ModelExtractor.planAction(p, about), r, "${p.title} at ${isoUtc(p.startMs)}")
    }

    /**
     * One calendar action, proposed once under [key]. The ship's shapes,
     * not ours, rule 14: a kind it does not list, or a payload its shape
     * refuses, is a line in the log and never a request.
     */
    private suspend fun proposeCalendar(s: String, sourceId: String, key: String, body: JsonObject, r: Reading, what: String) {
        val a = api ?: return
        val token = keyToken() ?: return
        if ("calendar" !in schemaActions(r.schema)) return Log.i(TAG, "$sourceId $what dropped: the schema lists no calendar action")
        val shape = (r.schema["payloads"] as? JsonObject)?.get("calendar") as? JsonObject ?: JsonObject(emptyMap())
        val (payload, why) = checkPayload(body["payload"] as JsonObject, shape, r.known)
        if (payload == null) return Log.i(TAG, "$sourceId $what dropped: $why")
        runCatching { a.act(JsonObject(body + ("payload" to payload)), token) }
            .onSuccess { (id, _) ->
                db.orrerySent().put(io.nisfeb.talon.data.OrrerySentEntity(s, key, id, now()))
                Log.i(TAG, "$sourceId proposed $what")
            }
            .onFailure { Log.i(TAG, "$sourceId $what not proposed: ${it.message}") }
    }

    /**
     * The other half of a cancelled occurrence: the calendar still has
     * it.
     *
     * A `skipped` row says the evening is off, and says nothing to the
     * calendar, which goes on showing it and reminding about it. Rule
     * 14: where the client knows the event the occurrence came from,
     * it may propose taking it off, and this client can know, because
     * the ship signs what it writes from an event with that event.
     *
     * A proposal, never a write. Taking something off a calendar is a
     * tap, and `calendar` is not a kind the ship does unasked.
     */
    private suspend fun proposeCancel(s: String, sourceId: String, subject: String, skippedIso: String, r: Reading) {
        // One proposal per occurrence, not per message: two people
        // saying practice is off should not ask the owner twice.
        val key = "uncal:$subject/$skippedIso"
        if (db.orrerySent().get(s, key) != null) return
        val at = parseIsoUtc(skippedIso) ?: return
        val event = calendarEventFor(s, subject) ?: return Log.i(TAG, "$sourceId cancel not proposed: no calendar event for $subject")
        // The ship matches the occurrence by the moment it really
        // starts, so the calendar's own instant for that day beats the
        // model's reading of "tonight" wherever the pipe has one.
        val starts = occurrenceOn(s, event, at) ?: at
        val name = r.nameOf(subject) ?: subject.substringAfter('/')
        proposeCalendar(s, sourceId, key, cancelAction(subject, name, event.second, starts), r, "taking $name off the calendar at ${isoUtc(starts)}")
    }

    /**
     * The calendar and event this body was written from. The ship's
     * calendar reader signs each fact it writes with its event, as
     * source kind `calendar` and id `<calendar>/<uid>`, or the uid alone
     * where its calendar store does not say which calendar (it does not,
     * today), so the way back is the body's own timeline. The calendar
     * is null where the ship did not say it.
     */
    private suspend fun calendarEventFor(s: String, subject: String): Pair<String?, String>? {
        val a = api ?: return null
        val token = keyToken() ?: return null
        val ref = runCatching { a.observationsOf(subject, token) }.getOrNull()
            ?.firstOrNull { it.sourceKind == "calendar" && it.stands }?.sourceId ?: return null
        val cal = ref.substringBefore('/', "").ifBlank { null }
        val uid = ref.substringAfter('/')
        return if (uid.isBlank()) null else cal to uid
    }

    /**
     * The realized start of the event's occurrence on the same day as
     * [nearMs], off the calendar itself, or null where it has none then.
     * The calendar skips by the exact moment, so a reading of "tonight"
     * that landed on the wrong hour would skip nothing.
     */
    private suspend fun occurrenceOn(s: String, event: Pair<String?, String>, nearMs: Long): Long? {
        val url = shipUrl ?: return null
        val rows = runCatching { CalendarApi(http, url).window(nearMs - DAY_MS, nearMs + DAY_MS).rows }.getOrNull() ?: return null
        val (cal, uid) = event
        return occurrenceNear(rows.filter { (cal == null || it.cal == cal) && it.id == uid }.map { it.l }, nearMs)
    }

    /**
     * The person's word on an action: done, dismissed, or failed with why.
     * On this repo's scope: an assistant stopped while the ship answers
     * does not take the answer back halfway.
     *
     * The owner's own tap goes as the owner ([asOwner]), since orrery
     * holds a key's approval to what the key could have filed and so
     * refuses it a merge (403 `a key may not propose a merge`). What a
     * model answers goes under this install's key, and is held to it.
     */
    suspend fun setAction(id: String, status: String, note: String = "", proposed: Boolean = false, asOwner: Boolean = true): Result<Unit> = scope.async { runCatching {
        val a = api ?: error("Not attached to a node.")
        val s = ship ?: error("Not attached to a node.")
        val visit = left
        // A model's answer under this install's key where it has one; else the owner's own say.
        val token = if (asOwner) null else db.orreryAccounts().get(s)?.token
        // Done on a proposal is approve, then done: the answer below stays
        // done throughout, so a read between the two does not show it back.
        if (status == "done" && proposed) a.finish(token, id, proposed = true) else a.transition(token, id, status, note)
        if (left != visit) return@runCatching
        answering.update { it + (id to (status to nowMs())) }
        _actions.value = settledActions(_actions.value, id, status)
        // The mirror reads every action and the whole calendar before it
        // makes the todo: seconds on a busy ship, so it runs behind the
        // answer, never in its way. And after the answer has landed: read
        // at once, the list still had the action open, and the screen put
        // back what the owner had just answered.
        scope.launch {
            a.landed(token, id, status)
            refreshActions()
        }
        Unit
    } }.await()

    /**
     * Send what the owner typed under a proposal, rule 17. The ship
     * revises the action in place and may propose more beside it; the
     * answer is what the screen redraws from, never what was sent,
     * since the ship may have resolved a name loosely spelled, kept a
     * time it could not move, or refused outright.
     *
     * It stays proposed either way: approving is the same tap it was.
     * On this repo's scope: a dialog closed while the model reads does
     * not drop the revision or what it filed beside it.
     */
    suspend fun refine(id: String, text: String): Result<io.nisfeb.talon.orrery.Refined> = scope.async { runCatching {
        val a = api ?: error("Not attached to a node.")
        val s = ship ?: error("Not attached to a node.")
        // Typed by the owner under the proposal, so sent as the owner: a
        // key's refinement sees only its kinds and drops what is beyond them.
        val visit = left
        val answer = a.refine(null, id, text)
        answer.action?.takeIf { left == visit }?.let { revised ->
            _actions.value = (_actions.value.map { if (it.id == revised.id) revised else it } + answer.extras)
                .distinctBy { it.id }
            // Seen in the dialog that asked for them, as [instruct]'s are:
            // the next read raised a notification for each.
            seenProposals = seenProposals?.plus(answer.extras.filter { it.status in OPEN_STATUSES }.map { it.id })
        }
        answer
    } }.await()

    /**
     * The same, taken at once: the lists change now and the ship is told
     * behind them, so nothing waits on it. A refusal puts the action back
     * as it was and says why under Orrery in Settings.
     */
    fun answer(id: String, status: String, note: String = "") {
        // A second tap on a button on its way out: sent, orrery refused it,
        // and an answer that had worked was said not to have.
        if (answering.value[id]?.first == status) return
        _answerProblem.value = null
        _answerRefused.value = null
        val was = _actions.value.firstOrNull { it.id == id }
        answering.update { it + (id to (status to nowMs())) }
        _actions.value = settledActions(_actions.value, id, status)
        // Answered here: its notification goes now, not on the next read.
        onActions?.invoke(emptyList(), setOf(id))
        val visit = left
        scope.launch {
            setAction(id, status, note, proposed = was?.status == "proposed").onFailure { e ->
                if (left != visit) return@onFailure
                answering.update { it - id }
                if (was != null) _actions.value = listOf(was) + _actions.value.filterNot { it.id == id }
                // No answer is not a refusal: said as one, a proxy's error page was the reason.
                _answerProblem.value = if (e is OrreryError.Unreachable) "Your node did not answer, so that answer was not given. Try it again."
                else "Orrery did not take that answer: ${e.message ?: "no reason given"}"
                _answerRefused.value = _answerProblem.value
                Log.w(TAG, "answer $status on $id refused: ${e.message}")
            }
        }
    }


    /**
     * Mark [id] high or not ([high]), or hold its nags [snoozeMinutes]
     * (orrery 110), on this repo's scope. Kept over the ship's list as the
     * value the ship answered it holds, until the list shows it.
     */
    suspend fun markAction(id: String, high: Boolean? = null, snoozeMinutes: Int? = null): Result<Unit> = scope.async { runCatching {
        val a = api ?: error("Not attached to a node.")
        val visit = left
        val token = keyToken()
        val (field, held) = if (high != null) "priority" to a.priority(token, id, high)
        else "snooze_until" to a.snooze(token, id, snoozeMinutes ?: error("Say high or a snooze."))
        if (left == visit) hold(id, field, held)
    } }.await()

    private fun hold(id: String, field: String, value: String) {
        marking.update { it + ((id to field) to (value to nowMs())) }
        _actions.value = _actions.value.map { if (it.id == id) it.marked(field, value) else it }
    }

    /**
     * The same, taken at once, as [answer] is: every list shows it now and
     * the ship is told behind them. A snooze shows as this device's hour
     * until the ship says its own. A refusal puts the field back as it was
     * and says why where Actions shows problems.
     */
    fun mark(id: String, high: Boolean? = null, snoozeMinutes: Int? = null) {
        _answerProblem.value = null
        _answerRefused.value = null
        val was = _actions.value.firstOrNull { it.id == id } ?: return
        val field = if (high != null) "priority" else "snooze_until"
        val shown = when {
            high != null -> if (high) "high" else ""
            snoozeMinutes == null || snoozeMinutes <= 0 -> ""
            else -> kotlin.time.Instant.fromEpochMilliseconds(nowMs() + snoozeMinutes * 60_000L).toString()
        }
        hold(id, field, shown)
        val visit = left
        scope.launch {
            markAction(id, high, snoozeMinutes).onFailure { e ->
                if (left != visit) return@onFailure
                marking.update { it - (id to field) }
                _actions.value = _actions.value.map { if (it.id == id) it.marked(field, was.payload[field].asText().orEmpty()) else it }
                val what = when { high == true -> "Mark high"; high == false -> "Not high"; else -> "Snooze" }
                _answerProblem.value = markProblemLine(what, e)
                Log.w(TAG, "$what on $id refused: ${e.message}")
            }
        }
    }

    /**
     * What is waiting for an answer, read now. Needs nothing but orrery
     * on the ship: the pipe feeds orrery, and answering it is another
     * matter.
     */
    suspend fun refreshActions() {
        val a = api ?: return
        if (ship == null) return
        runCatching { a.actions(keyToken()) }
            .onSuccess { if (api === a) { published(it); _actionsProblem.value = null } }
            .onFailure { Log.i(TAG, "actions skipped: ${it.message}"); if (api === a) _actionsProblem.value = readProblemSentence(it) }
        a.generatorLast()?.let { if (api === a) _generator.value = it }
    }

    /** The cloud rung, opened once, only while the person has it on and a key is set. */
    private suspend fun cloudModelIfOn(): LocalModel? {
        val c = cloud ?: return null
        if (!c.on.value) return null
        if (c.rung.status() != RungStatus.Ready) return null
        return cloudModel ?: runCatching { c.rung.open() }.getOrNull()?.also { cloudModel = it }
    }

    /**
     * Where this device's own model stands, for its card in Settings. The
     * local ladder only: with cloud triage on, the cloud rung's problem
     * ("OpenRouter has no key") showed under "On this device" and read as
     * no provider at all (sneagan, 2026-10-08). The triage row says that.
     */
    suspend fun refreshModel() {
        if (!isLocalTriageSupported) { _model.value = null; return }
        val all = LocalModels.statuses()
        val pick = all.firstOrNull { it.second == RungStatus.Ready }
            ?: all.firstOrNull { it.second is RungStatus.NeedsDownload }
            ?: all.firstOrNull()
        _model.value = pick?.let { it.first.name to it.second }
    }

    /** Fetch what the best downloadable rung needs, then re-walk the ladder. */
    suspend fun prepareModel(): Result<Unit> = runCatching {
        val rung = LocalModels.statuses().firstOrNull { it.second is RungStatus.NeedsDownload }?.first ?: return@runCatching
        _download.value = 0f
        try {
            rung.prepare { _download.value = it }
            LocalModels.reset()
        } finally {
            _download.value = null
        }
        refreshModel()
    }

    /** A kind of claim the person has confirmed three times and never discarded goes up on its own. */
    private suspend fun trusted(s: String, attr: String): Boolean =
        db.orreryNoticed().countByState(s, attr, "discarded") == 0 && db.orreryNoticed().countByState(s, attr, "confirmed") >= TRUST_AFTER

    private fun by(): String =
        "talon/" + platform.lowercase().replace(Regex("[^a-z0-9.]+"), "-").trim('-').take(50)

    private fun now(): Long = nowMs()

    private val GROUP_SHARES_KEY = "location:group"
    private val ALWAYS_REMINDED_KEY = "location:always-reminded"

    companion object {
        private const val TAG = "OrreryRepo"

        /**
         * Whether a failure could have cost the ship: an error it answered,
         * or a wait it timed out on while its one thread was busy. A refused
         * connection, or a proxy answering 502 or 503 with no ship behind
         * it, cost it nothing, and waiting longer after those left the pipe
         * idle for hours after a restart. The first waits longer each time;
         * the second keeps the usual ten minutes. A proxy's 504 is a ship
         * too busy to answer in time, which is the first.
         */
        internal fun costTheShip(e: Throwable): Boolean = when (e) {
            is OrreryError.Refused -> e.status != 502 && e.status != 503
            is OrreryError.Unreachable -> (e.cause as? ProxyAnswered)?.let { it.status == 504 } ?: generateSequence(e.cause) { it.cause }.take(5).any {
                it is io.ktor.client.plugins.HttpRequestTimeoutException || it is io.ktor.client.network.sockets.SocketTimeoutException
            }
            else -> !io.nisfeb.talon.util.isTransientNetworkError(e)
        }

        /** The attached pipe, for the places that make a fact and hold no repo. */
        @kotlin.concurrent.Volatile
        private var current: OrreryRepo? = null

        /** The attached pipe, for what holds none: a payment for Armillary pointing the generator. */
        fun attached(): OrreryRepo? = current

        /**
         * A call, whose facts are made inside the next pass: that is where
         * the ship is asked who each speaker is, so a person it keeps under
         * another id is that person and not a twin named from the @p.
         */
        fun noteCall(make: (idFor: (ship: String, name: String?) -> String) -> Facts) = enqueue { calls += make }
        const val PUSH_EVERY_MS = 10L * 60 * 1000
        /** How often what is waiting is read again while attached, as a net under the beacon: one small request. */
        const val ACTIONS_EVERY_MS = 15L * 60 * 1000
        /** How long one answer of the page's settings serves every row that asks. */
        const val SETTINGS_FRESH_MS = 30_000L
        private const val BEACON_PATH = "/grubbery/api/keep/apps/shell/desks/orrery.desk/desk/data/orrery.orrery_app/beacon/rev"
        /** Decision calls the gate check has in flight at once. */
        const val GATE_CHECK_AT_ONCE = 6
        /** How long a new key's forbidden reads as not stored yet, not as revoked. */
        const val KEY_GRACE_MS = 5L * 60 * 1000
        /** How often a pass may fail on a key behind the schema, to have it measured again. */
        const val BLIND_RETRY_MS = 60L * 60 * 1000

        /** How long the loop waits after [failures] failed passes in a row: ten minutes, doubling, to five hours and a bit. */
        fun backoff(failures: Int): Long = PUSH_EVERY_MS shl (failures - 1).coerceIn(0, 5)

        /** Held by a pass writing back and by turning the pipe on or off, so neither lands inside the other. */
        private val rowLock = kotlinx.coroutines.sync.Mutex()
        /** What the ship calls open: the four statuses `?status=open` answers with (orrery 157 added `waiting`). */
        val OPEN_STATUSES = setOf("waiting", "proposed", "approved", "claimed")

        /** How long an answer is kept over a ship's list that does not show it. */
        const val ANSWER_GRACE_MS = 5 * 60_000L

        /** When the key's scope was last measured against the ship's schema. */
        private const val SCOPE_KEY = "scope:checked"
        private const val SCOPE_GAP_MS = 12L * 60 * 60 * 1000

        /** One orrery pass at a time in this process, whoever asked for it. */
        private val passLock = kotlinx.coroutines.sync.Mutex()

        /** A claim confirmed in the tray that the ship has not taken yet. */
        const val CONFIRMING = "confirming"

        const val TRUST_AFTER = 3
        // ponytail: a per-pass cap; a per-day budget when a phone needs one.
        const val MODEL_PER_PASS = 20

        /** Status lines read in one pass, so a first run does not spend every model run on them. */
        const val STATUS_PER_PASS = 5
        /** Maximum age of a contact status line that Orrery will triage into the Noticed tray. */
        const val STATUS_MAX_AGE_MS = 48L * 60 * 60 * 1000
        const val GATE_EXAMPLES = 50

        /** Whether a pending noticed claim has expired and should not be shown in the Noticed tray. */
        fun isNoticedExpired(n: OrreryNoticedEntity, nowMs: Long): Boolean =
            (n.untilMs != null && n.untilMs <= nowMs) ||
                (n.sourceKind == "contacts" && nowMs - n.atMs > STATUS_MAX_AGE_MS)

        /** A noticed row as the facts it stands for. */
        fun factsOf(n: OrreryNoticedEntity): Facts = Facts(
            bodies = listOfNotNull(n.bodyJson?.let { bodyOf(Json.parseToJsonElement(it).jsonObject) }),
            observations = listOf(Obs(n.subject, n.attr, Json.parseToJsonElement(n.valueJson), n.atMs, n.untilMs, n.conf, n.sourceKind, n.sourceId)),
        )

        private fun bodyOf(o: JsonObject) = OBody(
            id = o["id"]!!.jsonPrimitive.content,
            name = o["name"]?.jsonPrimitive?.content,
            aliases = o["aliases"]?.jsonArray.orEmpty().map { it.jsonPrimitive.content },
        )

        /**
         * The person's word on a noticed claim. The row leaves the tray
         * at once and waits, as confirming, for a pass to put it on the
         * ship, which is asked for now where a pipe is on. With no pipe
         * it waits for one: the button used to do nothing then, and a
         * tray left over from a pipe since turned off could not be
         * cleared. It teaches the gate once it is on the ship.
         */
        suspend fun confirm(db: AppDatabase, id: String) {
            db.orreryNoticed().setState(id, CONFIRMING)
            val repo = current?.takeIf { it._enabled.value } ?: return
            repo.scope.launch { repo.push() }
        }

        suspend fun discard(db: AppDatabase, id: String) = db.orreryNoticed().setState(id, "discarded")

        /**
         * The words of a call just transcribed, read on the next pass by
         * speaker. Dropped when the pipe is off, like [noteCall].
         */
        fun noteTranscript(address: String, lines: List<Spoken>) {
            if (lines.isNotEmpty()) enqueue { transcripts += Heard(address, lines) }
        }

        /**
         * Hand something to the live repo for its next pass, asked for
         * at once. Nothing is queued while the pipe is off, since no pass
         * would carry it. What a failed pass does with it is the failure
         * rule in [push]; the queue is memory, and a process that ends
         * takes it along.
         */
        private fun enqueue(add: OrreryRepo.() -> Unit) {
            val repo = current?.takeIf { it._enabled.value } ?: return
            // The ship it was said on, and no other.
            val s = repo.ship ?: return
            repo.scope.launch {
                repo.pendingLock.withLock { if (repo.holding(s)) repo.add() }
                repo.push()
            }
        }
    }
}

/** The key's id is the part of the token before the dot; the ship answers it separately too. */

/**
 * Whether the ship's list shows an answer sent as [sent]: the action gone
 * from it, or at that open status or past it (proposed, then approved,
 * then claimed). An answer that closes it shows only once it is gone.
 * "No longer a proposal" was the rule, so Mark done or Remove on an
 * approved action came back while the ship still listed it approved.
 */
internal fun answerShown(there: OrreryAction?, sent: String): Boolean {
    if (there == null) return true
    val at = OPEN_ORDER.indexOf(sent)
    return at >= 0 && OPEN_ORDER.indexOf(there.status) >= at
}

private val OPEN_ORDER = listOf("waiting", "proposed", "approved", "claimed")

/** The open list after an answer: approved stays, to be done; anything else has left it. */
internal fun settledActions(list: List<OrreryAction>, id: String, status: String): List<OrreryAction> =
    if (status == "approved" || status == "claimed") list.map { if (it.id == id) it.copy(status = status) else it }
    else list.filterNot { it.id == id }

/**
 * Where Orrery's switch and this install disagree, the switch wins. Never
 * set, with this install already feeding Orrery: it was in use before the
 * switch existed, so the switch is turned on rather than the feed silently
 * stopped. Turned off, here or on another device, with a key still held
 * here: the key goes back and what Orrery left here goes ([OrreryRepo.forget]).
 * Turned on, here or on another device, with no key here: once the ship is
 * known to have Orrery, this install makes its own and starts reading. It
 * had a second switch of its own, and "on, for all your devices" left a
 * device reading nothing (sneagan, 2026-10-12).
 * Nothing else: a switch that is off by default stops nothing on the ship.
 */
suspend fun settleOrreryGate(
    gate: Boolean?,
    db: io.nisfeb.talon.data.AppDatabase,
    ai: io.nisfeb.talon.ai.AiSettingsRepository,
    repo: OrreryRepo,
    shipUrl: String,
    ship: String,
) {
    val holdsKey = db.orreryAccounts().get(ship) != null
    when {
        gate == null && holdsKey -> ai.setProfile(ai.state.value.withOrrery(true))
        gate == false && holdsKey -> repo.forget(shipUrl, ship)
        gate == true && !holdsKey ->
            if (repo.availability.first { it != OrreryAvailability.UNKNOWN } == OrreryAvailability.PRESENT) repo.ensureEnabled()
    }
}

/** A failed check for orrery, said plainly: no status codes and no error pages. */
internal fun probeProblemLine(e: Throwable): String = when (e) {
    is OrreryError.Refused -> io.nisfeb.talon.util.readableReason(e.reason)
        ?.let { "Orrery on your node could not answer: $it." } ?: "Orrery on your node could not answer."
    is OrreryError.Garbled -> "Your node's answer about Orrery could not be read."
    else -> "Your node did not answer."
} + " Groundwire asks again by itself."

/** The first pause before a failed check for orrery is tried again, and the most it grows to. */
internal const val PROBE_RETRY_FIRST_MS = 30_000L
internal const val PROBE_RETRY_MAX_MS = 15 * 60_000L

/** The pause before the [failures]th retry of a failed check: [first], doubling, to [PROBE_RETRY_MAX_MS]. */
internal fun probeRetryMs(failures: Int, first: Long = PROBE_RETRY_FIRST_MS): Long =
    (first shl (failures - 1).coerceIn(0, 10)).coerceAtMost(PROBE_RETRY_MAX_MS)

/** The pass while the app is behind: every half hour, for nobody's screen, where in front it is ten minutes. */
internal const val BEHIND_PUSH_EVERY_MS = 3 * OrreryRepo.PUSH_EVERY_MS

/**
 * What is left of the pass loop's wait after a step, [waited] in all. A
 * failing pass waits out its backoff, [left]. Otherwise the next pass is
 * due now in front, and behind once [BEHIND_PUSH_EVERY_MS] has gone by;
 * one due behind goes at the next step after the app comes back.
 */
internal fun passWaitLeft(left: Long, waited: Long, failing: Boolean, inFront: Boolean): Long = when {
    failing -> left
    inFront -> 0
    else -> (BEHIND_PUSH_EVERY_MS - waited).coerceAtLeast(0)
}

/** The beacon's first pause after a stream ends, and the floor it goes back to. */
internal const val BEACON_FIRST_PAUSE_MS = 3_000L

/** A beacon stream that lived this long was healthy; its end is no sign of trouble. */
internal const val BEACON_HEALTHY_MS = 60_000L

/** The pause before opening the beacon again; see [io.nisfeb.talon.urbit.pauseAfterStream]. */
internal fun beaconPauseAfter(pause: Long, livedMs: Long?): Long =
    io.nisfeb.talon.urbit.pauseAfterStream(pause, livedMs, BEACON_FIRST_PAUSE_MS, BEACON_HEALTHY_MS)

