package io.nisfeb.talon.urbit

import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.request.put
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.utils.io.readUTF8Line
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.nisfeb.talon.util.ioDispatcher
import io.nisfeb.talon.util.Log
import io.nisfeb.talon.util.nowMs
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.concurrent.Volatile
import kotlin.random.Random

/**
 * One /~/channel/{uid} connection. Multiplexes subscriptions + pokes over
 * a single SSE stream. Call connect() to get a Flow of wire events; call
 * subscribe/poke/unsubscribe/ack to send messages back up the channel.
 *
 * Events are returned as raw JsonElements — the caller is responsible for
 * typed decoding per-agent.
 */
class UrbitChannel internal constructor(
    private val http: HttpClient,
    private val baseUrl: String,
    private val ship: String,
    /** How long a PUT between streams waits for the next one ([awaitStream]). */
    private val streamAnswerWaitMs: Long = STREAM_ANSWER_WAIT_MS,
) {
    private val channelId = "${nowMs()}-${Random.nextLong().toString(16).take(8)}"
    private val channelUrl: String = "${baseUrl.trimEnd('/')}/~/channel/$channelId"

    private val nextId = atomic(1L)
    private val json = Json { ignoreUnknownKeys = true }

    /** Unique message id generator. Urbit requires monotonically-increasing ids. */
    private fun nextRequestId(): Long = nextId.getAndIncrement()

    // Pokes awaiting their ack, by request id. Eyre answers every poke
    // on the SSE stream with {"id":n,"response":"poke","ok"|"err"}, so
    // the forwarder below can settle them.
    private val pendingPokes = mutableMapOf<Long, CompletableDeferred<String?>>()
    private val pokeLock = Mutex()

    /**
     * Settle a poke waiting on its ack. Called for every inbound event.
     *
     * Failing to find an id is normal and silent: facts, subscription
     * responses and acks for pokes we already gave up on all land here.
     */
    private suspend fun settlePokeAck(element: JsonElement) {
        val obj = element as? JsonObject ?: return
        if (obj["response"]?.jsonPrimitive?.contentOrNull != "poke") return
        val id = obj["id"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: return
        val err = obj["err"]?.jsonPrimitive?.contentOrNull
        pokeLock.withLock { pendingPokes.remove(id) }?.complete(err)
    }

    /**
     * The newest event the caller has finished with, or -1: a stream
     * opened on this channel again asks eyre to start after it, and a
     * replay of anything up to it is skipped. See [applied].
     */
    @Volatile
    private var appliedId: Long = -1L

    /**
     * Event [id] is handled. Eyre keeps a channel, its subscriptions and
     * every event since the last one acked for twelve hours after its
     * stream drops, so a stream opened again resumes where this one
     * stopped instead of a new channel watching everything again.
     */
    fun applied(id: Long) {
        if (id > appliedId) appliedId = id
    }

    private val goneNow = MutableStateFlow(false)

    /**
     * The ship no longer has this channel (eyre answered 404), or it was
     * retired or deleted here: a stream cannot be opened on it again.
     */
    var gone: Boolean
        get() = goneNow.value
        private set(value) { goneNow.value = value }

    /** Streams on this channel eyre has answered that are still open. */
    private val openStreams = MutableStateFlow(0)

    /** A stream on this channel was answered once: eyre holds it, or did. */
    @Volatile
    private var streamedOnce = false

    /** Never resume this channel: a subscription on it was dropped, or it is being given up. */
    fun retire() {
        gone = true
    }

    /** Eyre refused this channel to this login: said again by a stream asked for after. */
    @Volatile
    private var refused: Boolean = false

    /** The open stream's inbox, so a refused PUT can end the stream too. */
    @Volatile
    private var streamInbox: Channel<UrbitEvent>? = null

    /**
     * Eyre ties a channel to the identity that made it and answers 403 to
     * anyone else, a lapsed login included. Nothing on this channel will
     * work again, so the open stream ends with it and the next pass opens
     * another.
     */
    private fun forbidden(): Nothing {
        gone = true
        refused = true
        val e = ChannelGone(forbidden = true)
        streamInbox?.close(e)
        throw e
    }

    /**
     * Opens the SSE stream. Hot flow — every collector shares the same
     * connection for the life of this UrbitChannel instance. Called again
     * after a stream ends, it resumes the channel; on a channel the ship
     * has reaped it fails with [ChannelGone].
     *
     * Events are buffered through an UNLIMITED intermediate Channel so
     * that bursts (e.g. 10 messages delivered back-to-back after a
     * reconnect) never drop events due to downstream backpressure —
     * the DB writes in applyEvent are slow enough that the default
     * rendezvous/buffered channel would shed events under load.
     */
    fun events(): Flow<UrbitEvent> = channelFlow {
        // Refused, it says so: as a plain "gone" the next pass came back
        // at once, and on a lapsed login every two seconds, a whole pass each.
        if (gone) throw ChannelGone(forbidden = refused)
        val inbox = Channel<UrbitEvent>(Channel.UNLIMITED)
        streamInbox = inbox
        // Drive the SSE session on its own coroutine. The sse{} block
        // stays suspended for the life of the connection; when this
        // job is cancelled (awaitClose below) the session closes.
        val reader = launch {
            try {
                // Read the event-stream by hand instead of via Ktor's SSE
                // plugin. The plugin left eyre holding the channel GET open
                // but never flushing facts — the field symptom was the 90s
                // watchdog force-reconnecting forever with zero events,
                // which stranded every optimistic grey post (its echo never
                // arrived to reap it) and let the reconnect re-scry re-add
                // the same post as a second row: the duplicate-message bug.
                // A plain streaming GET with `Accept-Encoding: identity`
                // makes eyre emit each frame uncompressed the instant it's
                // ready; parsing frames ourselves keeps this in commonMain
                // for every platform.
                val resumeAfter = appliedId
                var counted = false
                try {
                    http.prepareGet(channelUrl) {
                        header(HttpHeaders.Accept, "text/event-stream")
                        header(HttpHeaders.CacheControl, "no-cache")
                        header(HttpHeaders.AcceptEncoding, "identity")
                        // Eyre acks every event up to this one and replays the rest.
                        if (resumeAfter >= 0) header(HttpHeaders.LastEventID, resumeAfter.toString())
                    }.execute { resp ->
                        if (resp.status.value == 404) {
                            gone = true
                            throw ChannelGone()
                        }
                        if (resp.status.value == 403) forbidden()
                        if (!resp.status.isSuccess()) error("channel SSE: HTTP ${resp.status.value}")
                        lastStreamMs = nowMs()
                        streamedOnce = true
                        counted = true
                        openStreams.update { it + 1 }
                        val body = resp.bodyAsChannel()
                        var id: Long? = null
                        val data = StringBuilder()
                        while (true) {
                            val line = body.readUTF8Line() ?: break
                            // Any line at all means the stream is alive, and on
                            // an idle ship the only lines are eyre's `:`
                            // heartbeats (~every 25s). Recording them is what
                            // separates "nothing is happening" from "the socket
                            // is dead" — see [streamIdleMs].
                            lastStreamMs = nowMs()
                            when {
                                // Blank line terminates a frame — dispatch it.
                                line.isEmpty() -> {
                                    if (data.isNotEmpty()) {
                                        val element = runCatching { json.parseToJsonElement(data.toString()) }.getOrNull()
                                        // inbox is UNLIMITED so trySend only fails
                                        // after close, when the flow is shutting down.
                                        // Eyre may replay events already handled here;
                                        // its own note says the client must skip them.
                                        val replayed = id != null && id <= appliedId
                                        if (element != null && !replayed) inbox.trySend(UrbitEvent(id, element))
                                    }
                                    id = null
                                    data.setLength(0)
                                }
                                line.startsWith(":") -> {} // heartbeat / comment
                                line.startsWith("id:") -> id = line.removePrefix("id:").trim().toLongOrNull()
                                line.startsWith("data:") -> {
                                    if (data.isNotEmpty()) data.append('\n')
                                    data.append(line.removePrefix("data:").removePrefix(" "))
                                }
                            }
                        }
                    }
                } finally {
                    if (counted) openStreams.update { it - 1 }
                }
                inbox.close()
            } catch (t: Throwable) {
                inbox.close(t)
            }
        }
        // Drain the inbox into the channelFlow's send slot. Suspends when
        // the collector is slow, but inbox is unlimited so the SSE reader
        // never has to block on the engine's dispatcher.
        val forwarder = launch {
            for (event in inbox) {
                // Settle before forwarding: a collector that is slow to
                // consume must not delay a poke waiting on its ack.
                settlePokeAck(event.body)
                send(event)
            }
            close()
        }
        awaitClose {
            reader.cancel()
            inbox.close()
            forwarder.cancel()
        }
    }

    /**
     * How long since anything at all arrived on the event stream,
     * heartbeats included; [Long.MAX_VALUE] before it connects.
     *
     * Eyre sends an SSE comment every ~25 seconds whether or not the
     * ship has news, so a live stream is never quiet for long. A
     * watchdog that instead measured time since the last *event* fired
     * on every idle ship: it force-reconnected every 90 seconds all
     * day, and each reconnect re-ran the full bootstrap, which is most
     * of what a busy ship was serving.
     */
    val streamIdleMs: Long
        get() = lastStreamMs.let { if (it == 0L) Long.MAX_VALUE else nowMs() - it }

    /** When anything last arrived on the event stream, heartbeats included; 0 before it connects. */
    @Volatile
    var lastStreamMs: Long = 0L
        private set

    suspend fun subscribe(app: String, path: String, registered: (Long) -> Unit = {}): Long =
        subscribeAll(listOf(app to path)) { registered(it.single()) }.single()

    /**
     * Several subscriptions in one PUT, answering their request ids in the
     * order given. One PUT each, as it was, was an event on the ship for
     * every one of them, on every connect.
     *
     * [registered] gets the ids before the PUT goes: eyre may answer a
     * watch down the stream before the PUT returns, and a refusal read
     * then found nothing to fall back to.
     */
    suspend fun subscribeAll(watches: List<Pair<String, String>>, registered: (List<Long>) -> Unit = {}): List<Long> {
        if (watches.isEmpty()) return emptyList()
        val ids = watches.map { nextRequestId() }
        registered(ids)
        put(buildJsonArray {
            watches.forEachIndexed { i, (app, path) ->
                add(buildJsonObject {
                    put("id", ids[i])
                    put("action", "subscribe")
                    put("ship", ship)
                    put("app", app)
                    put("path", path)
                })
            }
        })
        return ids
    }

    suspend fun unsubscribe(subscriptionId: Long) {
        val id = nextRequestId()
        val msg = buildJsonObject {
            put("id", id)
            put("action", "unsubscribe")
            put("subscription", subscriptionId)
        }
        put(buildJsonArray { add(msg) })
    }

    /**
     * Poke an agent and wait for the ship to accept it.
     *
     * This used to PUT and return, never reading the ack, so a nacked
     * poke was indistinguishable from a delivered one. Every failure of
     * that kind surfaced instead as a control that silently did nothing
     * — a mark whose key we had spelled wrong, an agent too old to
     * understand the action — and each one cost a debugging session.
     *
     * A nack now throws. A timeout does not: an ack only arrives if
     * something is collecting [events], and callers that poke without a
     * live stream are not wrong, merely unobserved. Losing the signal
     * there is the old behaviour, so it stays a warning rather than
     * failing work that probably succeeded.
     */
    suspend fun poke(
        app: String,
        mark: String,
        payload: JsonElement,
        onShip: String = ship,
        /**
         * Whether the ship going quiet is a failure.
         *
         * A poke is answered twice: eyre takes it at once, and the
         * agent's own yes or no comes back later down the channel. A
         * no throws either way. Silence is the third answer, and for
         * most pokes it is not worth stopping for, since the ship is
         * busy and the write almost certainly landed.
         *
         * It is worth stopping for wherever somebody is about to be
         * told the thing is done. A wedged ames flow to one peer is
         * silence and nothing else, and "invited" over a message that
         * never left is the report that sends people looking at the
         * wrong ship.
         */
        confirm: Boolean = false,
        /**
         * The last poke on a channel about to be deleted. Its stream is
         * closed, so this waits for neither a stream ([awaitStream]) nor
         * an ack: it is done when eyre has taken it.
         */
        last: Boolean = false,
    ): Long {
        val id = nextRequestId()
        val msg = buildJsonObject {
            put("id", id)
            put("action", "poke")
            put("ship", onShip)
            put("app", app)
            put("mark", mark)
            put("json", payload)
        }
        if (last) {
            put(buildJsonArray { add(msg) }, hold = false)
            return id
        }
        val ack = CompletableDeferred<String?>()
        pokeLock.withLock { pendingPokes[id] = ack }
        try {
            put(buildJsonArray { add(msg) })
        } catch (t: Throwable) {
            pokeLock.withLock { pendingPokes.remove(id) }
            throw t
        }
        val err = withTimeoutOrNull(POKE_ACK_TIMEOUT_MS) { ack.await() }
        if (err == null && !ack.isCompleted) {
            pokeLock.withLock { pendingPokes.remove(id) }
            Log.w(TAG, "no ack for poke $id to $app/$mark within ${POKE_ACK_TIMEOUT_MS}ms")
            if (confirm) throw PokeUnacked(app, mark)
            return id
        }
        if (err != null) throw PokeNacked(app, mark, err)
        return id
    }

    suspend fun ack(eventId: Long) {
        val id = nextRequestId()
        val msg = buildJsonObject {
            put("id", id)
            put("action", "ack")
            put("event-id", eventId)
        }
        put(buildJsonArray { add(msg) })
    }

    /**
     * Ends the channel on the ship: every subscription on it is
     * dropped and eyre stops queuing events for it. Without this an
     * abandoned channel lives on for hours with its subscriptions
     * intact, and the ship keeps delivering every fact into a queue
     * nobody reads ("eyre: clogged"). Call it before opening a
     * replacement and on the way out.
     */
    /**
     * Give this channel up now and end it on the ship in [scope], waiting
     * at most [timeoutMs]: a ship that does not answer keeps it until
     * eyre reaps it, and nothing here waits on that.
     */
    fun deleteSoon(scope: kotlinx.coroutines.CoroutineScope, timeoutMs: Long = 5_000) {
        retire()
        scope.launch { io.nisfeb.talon.util.runSuspendCatching { withTimeoutOrNull(timeoutMs) { delete() } } }
    }

    /** The delete went to the ship, or is going. */
    private val deleteSent = atomic(false)

    suspend fun delete() {
        retire()
        // Once: a channel given up twice asked the ship twice.
        if (!deleteSent.compareAndSet(false, true)) return
        val msg = buildJsonObject {
            put("id", nextRequestId())
            put("action", "delete")
        }
        // Not held: on a channel eyre reaped, a delete makes it and ends it.
        put(buildJsonArray { add(msg) }, hold = false)
    }

    /**
     * Run a spider thread and return its output JSON. Threads are
     * one-shot RPCs that do synchronous work (like creating a group).
     * Path: `/spider/<desk>/<input-mark>/<thread-name>/<output-mark>.json`.
     */
    suspend fun runThread(
        desk: String,
        inputMark: String,
        threadName: String,
        outputMark: String,
        body: JsonElement,
    ): JsonElement = withContext(ioDispatcher) {
        val url = "${baseUrl.trimEnd('/')}/spider/$desk/$inputMark/$threadName/$outputMark.json"
        val resp = http.put(url) {
            contentType(ContentType.Application.Json)
            setBody(body.toString())
            timeout { requestTimeoutMillis = RPC_TIMEOUT_SECS * 1000 }
        }
        if (!resp.status.isSuccess()) error("thread $threadName: HTTP ${resp.status.value}")
        val text = resp.bodyAsText()
        if (text.isBlank()) JsonNull else json.parseToJsonElement(text)
    }

    /**
     * Synchronous scry — reads a noun path without subscribing.
     *
     * [timeoutSecs] caps the per-request duration. Defaults to
     * [RPC_TIMEOUT_SECS] for the bootstrap / poke paths that can
     * legitimately take a few seconds on a slow ship; chat-refresh
     * probes pass a tighter value because they iterate up to 20
     * shape-fallback paths and any single one being slow blocks the
     * loading indicator.
     */
    suspend fun scry(
        app: String,
        path: String,
        timeoutSecs: Long = RPC_TIMEOUT_SECS,
    ): JsonElement = withContext(ioDispatcher) {
        val url = "${baseUrl.trimEnd('/')}/~/scry/$app$path.json"
        val resp = http.get(url) {
            timeout { requestTimeoutMillis = timeoutSecs * 1000 }
        }
        if (!resp.status.isSuccess()) error("scry $app$path: HTTP ${resp.status.value}")
        val body = resp.bodyAsText()
        if (body.isEmpty()) error("empty scry body")
        json.parseToJsonElement(body)
    }

    /**
     * Authenticated JSON request against an agent's own eyre-bound HTTP
     * API (e.g. %notes' `/notes/~/v1/...`).
     *
     * Channel pokes are fire-and-forget: the PUT returns as soon as eyre
     * accepts it, and a nack only shows up later as an SSE poke-ack. That
     * makes them unusable when the caller needs the outcome — an edit
     * rejected for being stale looks identical to one that landed. These
     * REST endpoints answer synchronously with a typed body instead.
     *
     * Returns the parsed response, or throws on a transport/HTTP failure.
     */
    suspend fun apiJson(
        method: String,
        path: String,
        body: JsonElement? = null,
    ): JsonElement = withContext(ioDispatcher) {
        val url = "${baseUrl.trimEnd('/')}$path"
        val resp = http.request(url) {
            this.method = HttpMethod.parse(method)
            if (body != null) {
                contentType(ContentType.Application.Json)
                setBody(body.toString())
            }
            timeout { requestTimeoutMillis = RPC_TIMEOUT_SECS * 1000 }
        }
        if (!resp.status.isSuccess()) error("$method $path: HTTP ${resp.status.value}")
        val text = resp.bodyAsText()
        if (text.isBlank()) JsonNull else json.parseToJsonElement(text)
    }

    /**
     * Whether the ship is busy, down or out of reach, from vere's own
     * /~_~/healthz: no event on the ship, so it can be asked of one too
     * slow to answer anything else. Three seconds, then out of reach.
     */
    suspend fun health(): ShipHealth = shipHealthOf(
        io.nisfeb.talon.util.runSuspendCatching {
            withContext(ioDispatcher) {
                http.get("${baseUrl.trimEnd('/')}/~_~/healthz") { timeout { requestTimeoutMillis = 3_000 } }.status.value
            }
        }.getOrNull(),
    )

    /**
     * A PUT between streams waits, a while, for the next stream on this
     * channel to be answered. Eyre makes a channel on any PUT to one it
     * does not hold, empty: a PUT that beat the resume's GET to a channel
     * it had reaped made it again, the GET then found it, and the chat
     * heard nothing, with nothing to say so (2026-11-07). Answered, the
     * PUT goes; told the channel is gone, it fails as gone, and a send is
     * queued for the next channel; with no stream asked for within
     * [streamAnswerWaitMs], it goes as it always did. Before the first
     * stream there is nothing to wait for: eyre makes the channel on its
     * first PUT.
     */
    private suspend fun awaitStream() {
        if (!streamedOnce || openStreams.value > 0) return
        withTimeoutOrNull(streamAnswerWaitMs) {
            combine(openStreams, goneNow) { open, isGone -> open > 0 || isGone }.first { it }
        }
        if (openStreams.value == 0 && gone) throw ChannelGone(forbidden = refused)
    }

    /** PUT a batch of channel actions. Runs on the IO dispatcher. */
    private suspend fun put(messages: JsonArray, hold: Boolean = true) = withContext(ioDispatcher) {
        if (hold) awaitStream()
        val resp = http.put(channelUrl) {
            contentType(ContentType.Application.Json)
            setBody(messages.toString())
            timeout { requestTimeoutMillis = RPC_TIMEOUT_SECS * 1000 }
        }
        if (resp.status.value == 403) forbidden()
        if (!resp.status.isSuccess()) error("channel PUT: HTTP ${resp.status.value}")
    }

    companion object {
        private const val RPC_TIMEOUT_SECS = 30L
        private const val TAG = "UrbitChannel"

        /**
         * How long to wait for a poke ack.
         *
         * Generous: this covers a round trip to the ship, not any work
         * the agent does afterwards. Short enough that a caller poking
         * with no live event stream isn't held up for long.
         */
        private const val POKE_ACK_TIMEOUT_MS = 15_000L

        /**
         * How long a PUT between streams waits for the next ([awaitStream]):
         * past the reconnect after a stream ends (one to three seconds), short
         * of keeping a send waiting when no stream is coming at all.
         */
        const val STREAM_ANSWER_WAIT_MS = 5_000L
    }
}

/** Raw SSE event: optional sequence id from the server, plus JSON payload. */
data class UrbitEvent(val id: Long?, val body: JsonElement)

/**
 * The ship reaped the channel (twelve hours without a stream) or never had
 * it: open a new one. [forbidden]: eyre refused it to this login (403), so
 * the new one waits out a backoff, in case the login itself has lapsed.
 */
class ChannelGone(val forbidden: Boolean = false) :
    RuntimeException(if (forbidden) "the ship refused this channel to this login" else "the ship no longer has this channel")

/**
 * The ship refused a poke.
 *
 * Carries what was refused as well as why: eyre's message is a crash
 * stack, and "bad-key" on its own says nothing about which action was
 * being attempted.
 */
class PokeNacked(
    val app: String,
    val mark: String,
    val reason: String,
) : RuntimeException("$app rejected a $mark poke: $reason")

/**
 * The ship never said either way within the wait.
 *
 * Raised only for a poke that asked to be confirmed. It is not proof
 * the write failed: it is the absence of proof that it landed, which
 * is the most that can be said before telling somebody it is done.
 * A flow wedged to one peer looks exactly like this and like nothing
 * else.
 */
class PokeUnacked(
    val app: String,
    val mark: String,
) : RuntimeException("$app never answered a $mark poke: it may or may not have landed")

/** Events waiting before an ack is sent for them all. */
const val ACK_EVERY = 20

/** Quiet before the events waiting are acked. */
const val ACK_QUIET_MS = 5_000L

/**
 * Ack the event ids from [ids] in batches: the newest once [every] are
 * waiting, or once [quietMs] pass with none newer, and whatever waits
 * when [ids] closes. Eyre's ack prunes every event up to the id it names,
 * so one covers the run before it. One PUT per event, as it was, made
 * every fact cost the ship a second event of its own. Well inside eyre's
 * clog limits: 50 events unacked and 30 seconds old.
 */
suspend fun ackInBatches(
    ids: kotlinx.coroutines.channels.ReceiveChannel<Long>,
    every: Int = ACK_EVERY,
    quietMs: Long = ACK_QUIET_MS,
    ack: suspend (Long) -> Unit,
) {
    var newest = -1L
    var waiting = 0
    suspend fun flush() {
        if (waiting == 0) return
        waiting = 0
        runCatching { ack(newest) }
    }
    while (true) {
        // Nothing owed: wait for the next event without waking every [quietMs].
        val next = if (waiting == 0) ids.receiveCatching()
        else kotlinx.coroutines.withTimeoutOrNull(quietMs) { ids.receiveCatching() }
        when {
            next == null -> flush()
            next.isClosed -> { flush(); return }
            else -> {
                newest = maxOf(newest, next.getOrThrow())
                waiting += 1
                if (waiting >= every) flush()
            }
        }
    }
}

