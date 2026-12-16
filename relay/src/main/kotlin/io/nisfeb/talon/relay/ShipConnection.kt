package io.nisfeb.talon.relay

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener
import okhttp3.sse.EventSources
import org.slf4j.LoggerFactory
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Per-ship SSE consumer. The relay opens one of these for every
 * unique (shipUrl, cookie) pair on startup and dispatches FCM
 * pushes for every `%activity` event that lands on a non-muted
 * whom we haven't already notified the device about, and for every
 * incoming %trunk ring.
 *
 * Reconnect strategy: if the SSE event source closes for any
 * reason, we wait with exponential backoff (capped at 60s) and
 * re-open. A successful event resets the backoff. The relay is
 * supposed to be the layer that "always finds a way" — drop nothing.
 *
 * Dedup: we record [Db.setLastEventId] for the per-(ship, device)
 * cursor on every successful push; on relay restart, we resume from
 * that cursor instead of "now," which prevents losing events the
 * relay was holding when it crashed.
 */
private const val NOTIFY_PREFS_TTL_MS = 5 * 60_000L

class ShipConnection(
    private val shipRowId: Long,
    private val shipUrl: String,
    private val cookie: String,
    private val deviceId: String,
    private val patp: String,
    private val db: Db,
    private val push: Push,
    private val http: OkHttpClient,
    /** Tunables for the cold-start warmup + freshness filter. Defaults
     *  in [SuppressionConfig] match what the relay ships with; tests
     *  inject shorter windows so they don't sleep for minutes. */
    private val suppression: SuppressionConfig = SuppressionConfig(),
) {

    private val log = LoggerFactory.getLogger("ShipConn[$patp/${deviceId.take(6)}]")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val factory by lazy { EventSources.createFactory(http) }
    private var sourceJob: Job? = null
    private val ackedIds = ConcurrentHashMap.newKeySet<String>()
    private val rungCalls = RungCalls()

    fun start() {
        sourceJob = scope.launch {
            var backoffMs = 1_000L
            while (isActive) {
                val ok = runConnection()
                if (ok) backoffMs = 1_000L
                else {
                    // Jittered: the relay holds one stream per registered
                    // device, so a ship restart drops them all at the same
                    // instant and a fixed delay marches them back in step.
                    val waitMs = (backoffMs * kotlin.random.Random.nextDouble(0.5, 1.5))
                        .toLong().coerceAtLeast(1L)
                    log.warn("SSE dropped; reconnecting in ${waitMs}ms")
                    delay(waitMs)
                    backoffMs = (backoffMs * 2).coerceAtMost(60_000L)
                }
            }
        }
    }

    fun stop() {
        sourceJob?.cancel()
        scope.cancel()
    }

    /** Returns true if we exited via cancellation (operator-driven),
     *  false on any other failure path so the caller backs off. */
    private suspend fun runConnection(): Boolean {
        val channelId = openChannel() ?: return false
        val subscribed = subscribe(channelId)
        if (!subscribed) {
            deleteChannel(channelId)
            return false
        }
        // Per-connection state for the suppression decision (see
        // [decideSuppress]). Captured into the handler closure so
        // each fresh SSE connection starts a new warmup window.
        val connStartMs = System.currentTimeMillis()
        val isFirstConnect = db.lastEventId(shipRowId, deviceId) == null
        try {
            return consumeEvents(channelId, connStartMs, isFirstConnect)
        } finally {
            // End the channel on the ship. Every reconnect used to leave
            // the old one behind with its subscriptions live, and the
            // ship queued each activity and call fact for it until it
            // expired hours later ("eyre: clogged"), which was enough
            // to peg a ship's core.
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { deleteChannel(channelId) }
        }
    }

    private fun deleteChannel(channelId: String) {
        val req = Request.Builder()
            .url("$shipUrl/~/channel/$channelId")
            .put("""[{"id":1,"action":"delete"}]""".toRequestBody(JSON_MEDIA))
            .header("Cookie", cookie)
            .build()
        runCatching { http.newCall(req).execute().use { } }
            .onFailure { log.warn("deleteChannel failed: ${it.message}") }
    }

    /** Open a `/~/channel/<id>` and return its id. Cookie auth via
     *  the urbauth-~patp header we got from /~/login at registration. */
    private fun openChannel(): String? {
        val channelId = UUID.randomUUID().toString().replace("-", "")
        // Urbit channels are auto-created on first poke. We touch
        // them with an empty PUT to /~/channel/<id> to materialize.
        // (Tlon's webapp does the same — sends a no-op poke first.)
        val req = Request.Builder()
            .url("$shipUrl/~/channel/$channelId")
            .put("[]".toRequestBody(JSON_MEDIA))
            .header("Cookie", cookie)
            .build()
        return runCatching {
            http.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) channelId else {
                    log.warn("openChannel failed: ${resp.code}")
                    null
                }
            }
        }.getOrNull()
    }

    private fun subscribe(channelId: String): Boolean {
        val payload = subscribePayload(patp)
        val req = Request.Builder()
            .url("$shipUrl/~/channel/$channelId")
            .put(payload.toRequestBody(JSON_MEDIA))
            .header("Cookie", cookie)
            .build()
        return runCatching {
            http.newCall(req).execute().use { resp -> resp.isSuccessful }
        }.getOrDefault(false)
    }

    private suspend fun consumeEvents(
        channelId: String,
        connStartMs: Long,
        isFirstConnect: Boolean,
    ): Boolean {
        val req = Request.Builder()
            .url("$shipUrl/~/channel/$channelId")
            .header("Cookie", cookie)
            .header("Accept", "text/event-stream")
            .build()

        val gate = Mutex(locked = true)
        var clean = false
        val source: EventSource = factory.newEventSource(
            req,
            object : EventSourceListener() {
                override fun onOpen(eventSource: EventSource, response: okhttp3.Response) {
                    log.info(
                        "SSE open (firstConnect=$isFirstConnect, warmup=${
                            if (isFirstConnect) suppression.firstConnectWarmupMs
                            else suppression.reconnectWarmupMs
                        }ms)",
                    )
                }

                override fun onEvent(
                    eventSource: EventSource,
                    id: String?,
                    type: String?,
                    data: String,
                ) {
                    val parsed = runCatching { Json.parseToJsonElement(data).jsonObject }
                        .getOrNull() ?: return
                    handleEvent(id, parsed, channelId, connStartMs, isFirstConnect)
                }

                override fun onClosed(eventSource: EventSource) {
                    log.info("SSE closed by server")
                    if (gate.isLocked) gate.unlock()
                }

                override fun onFailure(
                    eventSource: EventSource,
                    t: Throwable?,
                    response: okhttp3.Response?,
                ) {
                    log.warn("SSE failure: ${t?.message ?: response?.code}")
                    if (gate.isLocked) gate.unlock()
                }
            },
        )
        return try {
            gate.withLock { /* unlocked by onClosed/onFailure */ }
            clean
        } finally {
            source.cancel()
        }
    }

    private fun handleEvent(
        eventId: String?,
        body: JsonObject,
        channelId: String,
        connStartMs: Long,
        isFirstConnect: Boolean,
    ) {
        // Ack the SSE event so the channel doesn't backfill on reconnect.
        eventId?.let { ackEvent(channelId, it) }

        // Tlon wraps events as {response, json: {...inner...}} on the
        // "channel" wire shape. Most events on the stream aren't
        // notification-triggers (activity-summary diffs, ack frames,
        // muted-thread updates) — silent early-return is intentional.
        val response = body["response"]?.jsonPrimitive?.contentOrNull
        if (response != "diff" && response != "subscribe") return

        // A nacked subscribe carries `err` and no `json`. The %trunk one
        // nacks on any ship without the desk, which is the common case.
        body["err"]?.jsonPrimitive?.contentOrNull?.let { err ->
            log.warn("subscription ${body["id"]?.jsonPrimitive?.contentOrNull} refused: $err")
            return
        }
        val json = body["json"]?.jsonObject ?: return

        // Route by subscription id: the streams have nothing in common
        // beyond the channel they share.
        val stream = streamOf(body["id"]?.jsonPrimitive?.contentOrNull)
        if (stream == Stream.CALLS) {
            handleRing(json)
            return
        }

        // Read to the end, on this ship's own client or any other: the
        // phone's notifications for it go, as Tlon's %notify dismisses
        // them. Off the message cursor, like a ring. Only from /v4/reads:
        // /v4 carries no ordinary read, only a deleted chat's dummy one,
        // which /v4/reads carries too.
        if (json.containsKey("read")) {
            if (stream != Stream.READS) return
            val dev = db.deviceFor(deviceId) ?: return
            val whom = readPushWhom(json, dev.caps) ?: return
            log.info("read whom=$whom")
            push.sendRead(endpoint = dev.pushEndpoint, patp = patp, whom = whom, platform = dev.platform)
            return
        }

        // %activity /v4 envelope shape:
        //   { add: { source: { dm | club | channel: {...} },
        //            event: { notified: bool, dm-post|chan-post: {...} } } }
        // The `notified` flag lives inside `event`, not on `add` itself
        // — earlier revisions read `add.notified` and silently dropped
        // every real notification because that field doesn't exist.
        val add = json["add"]?.jsonObject ?: return
        val sourceObj = add["source"]?.jsonObject ?: return
        val whom = activityWhom(sourceObj) ?: return
        val event = add["event"]?.jsonObject ?: return
        val notify = (event["notified"] as? JsonPrimitive)?.booleanOrNull == true
        if (!notify) return
        // Globally-unique post id. dm-post / chan-post / club-post
        // all wrap the same key.id shape: "<author>/<128-bit-id>".
        // Using this as the dedup cursor instead of the SSE event id
        // means a reconnect-and-replay won't re-push events we
        // already delivered (the SSE event id resets to 1 on every
        // channel open).
        val postId = activityPostId(event) ?: return

        val cursor = db.lastEventId(shipRowId, deviceId)
        if (cursor == postId) return

        // Suppression layer — see Suppression.kt for the full
        // contract. Cursor still advances on suppress so we don't
        // re-evaluate the same event on the next reconnect.
        val nowMs = System.currentTimeMillis()
        val eventTimeMs = UrbitTime.postIdToMs(postId)
        val decision = decideSuppress(
            nowMs = nowMs,
            connStartMs = connStartMs,
            isFirstConnect = isFirstConnect,
            eventTimeMs = eventTimeMs,
            config = suppression,
        )
        if (decision != SuppressReason.NONE) {
            log.info(
                "suppress ($decision) post=$postId age=${
                    eventTimeMs?.let { nowMs - it }?.toString() ?: "?"
                }ms",
            )
            db.setLastEventId(shipRowId, deviceId, postId)
            return
        }

        val (level, from) = NotifyPolicy.resolve(notifyLevels(), whom, activityGroup(sourceObj, event))
        // Said on each line: which level decided, and whose it was.
        val said = "$from ${level ?: NotifyPolicy.MENTIONS}"
        if (!NotifyPolicy.allows(whom, level, isMention(event), reply = activityParentId(event) != null)) {
            log.info("muted ($said) whom=$whom post=$postId")
            db.setLastEventId(shipRowId, deviceId, postId)
            return
        }
        // The owner's quiet hours and %chat blocked list: blocked authors
        // never push, and during quiet hours only a favourite pushes.
        val author = postId.substringBefore('/').takeIf { it.startsWith("~") }
        val blocked = blockedShips
        if (whom in blocked || !reachAllows(reach, author, nowMs, blocked)) {
            log.info("suppressed (reach/blocked) whom=$whom post=$postId")
            db.setLastEventId(shipRowId, deviceId, postId)
            return
        }

        val dev = db.deviceFor(deviceId) ?: run {
            log.warn("device $deviceId has no push endpoint; skipping")
            return
        }
        log.info("push ($said) whom=$whom post=$postId")
        val profile = if (dev.platform == Push.IOS && author != null) {
            runCatching { fetchContactProfile(author) }.getOrNull()
        } else null
        push.send(
            endpoint = dev.pushEndpoint,
            patp = patp,
            whom = whom,
            postId = postId,
            platform = dev.platform,
            author = author,
            preview = ActivityPreview.of(event),
            parent = activityParentId(event),
            badge = if (dev.platform == Push.IOS) db.nextBadge(Db.DEVICES, deviceId) else null,
            title = profile?.name,
            avatar = profile?.avatar,
        )
        db.setLastEventId(shipRowId, deviceId, postId)
    }

    /**
     * An incoming 1:1 signal. Only a ring wakes the device — plus the
     * cancel that un-rings it when the caller hangs up first: the rest
     * of the exchange (offer / accept) is for a client that is already
     * awake and subscribed.
     *
     * Deliberately outside the suppression layer. Warmup exists to
     * swallow %activity's subscribe-time backlog, and a ring has no
     * equivalent — %trunk sends nothing on subscribe, and every relay
     * connection opens a brand-new channel, so there is no replay to
     * damp. A ring reaching us is always live, and suppressing it for
     * 30s after a reconnect would simply mean a missed call.
     *
     * It also stays off the %activity cursor: that cursor resumes the
     * message stream after a crash, and a call is not a message.
     */
    private fun handleRing(json: JsonObject) {
        when (val fact = parseCallFact(json)) {
            is CallFact.Ring -> {
                val dev = db.deviceFor(deviceId) ?: run {
                    log.warn("device $deviceId has no push endpoint; dropping ring")
                    return
                }
                log.info("push ring from=${fact.from} call=${fact.callId}")
                push.sendRing(
                    endpoint = dev.pushEndpoint,
                    patp = patp,
                    from = fact.from,
                    callId = fact.callId,
                    platform = dev.platform,
                )
                rungCalls.rang(fact.callId, dev.pushEndpoint, dev.platform)
            }
            // The ring's undoing — a hangup for the id, or a "handled"
            // fact (another of the user's clients answered). Only a
            // call we actually pushed a ring for gets a cancel, and
            // only while the device could still be ringing; RungCalls
            // enforces both.
            is CallFact.Settled -> {
                val rung = rungCalls.settle(fact.callId, answered = fact.answered) ?: return
                log.info("push ring-cancel call=${fact.callId}")
                push.sendRingCancel(
                    endpoint = rung.endpoint,
                    patp = patp,
                    callId = fact.callId,
                    platform = rung.platform,
                    reason = if (fact.answered) "answered" else "hangup",
                )
            }
            null -> Unit
        }
    }

    /** Pull the globally-unique post id out of an %activity event.
     *  The Tlon agent wraps it in dm-post / chan-post / club-post
     *  depending on the source kind; all three share `.key.id`. */
    /** The app's per-chat levels, scried from %settings and cached;
     *  a scry that fails leaves the last known map in place. */
    @Volatile private var notifyPrefs: Map<String, String> = emptyMap()
    @Volatile private var notifyPrefsAtMs = 0L

    /** Who can reach the owner, from the same scry as [notifyPrefs]; read as levels are. */
    @Volatile private var reach: RelayReach? = null

    /** Ships blocked in `%chat` (`/chat/blocked`), cached on the same TTL as [notifyPrefs]. */
    @Volatile private var blockedShips: Set<String> = emptySet()

    private fun notifyLevels(): Map<String, String> {
        val now = System.currentTimeMillis()
        if (now - notifyPrefsAtMs > NOTIFY_PREFS_TTL_MS) {
            notifyPrefsAtMs = now
            runCatching { fetchNotifyPrefs() }
                .onSuccess { notifyPrefs = it }
                .onFailure { log.warn("notify-prefs scry failed: ${it.message}") }
            runCatching { fetchBlockedShips() }
                .onSuccess { blockedShips = it }
                .onFailure { log.warn("chat/blocked scry failed: ${it.message}") }
        }
        return notifyPrefs
    }

    private fun fetchBlockedShips(): Set<String> {
        val req = Request.Builder()
            .url("${shipUrl.trimEnd('/')}/~/scry/chat/blocked.json")
            .header("Cookie", cookie)
            .get()
            .build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            return blockedShipsOf(Json.parseToJsonElement(resp.body.string()))
        }
    }

    private fun fetchContactProfile(author: String): RelayContactProfile? {
        val base = shipUrl.trimEnd('/')
        for (path in listOf("/~/scry/contacts/v1/contact/$author.json", "/~/scry/contacts/v1/book/$author.json")) {
            val req = Request.Builder()
                .url("$base$path")
                .header("Cookie", cookie)
                .get()
                .build()
            val found = runCatching {
                http.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    parseRelayContactProfile(Json.parseToJsonElement(resp.body.string()))
                }
            }.getOrNull()
            if (found != null && (found.name != null || found.avatar != null)) return found
        }
        return null
    }

    private fun fetchNotifyPrefs(): Map<String, String> {
        val req = Request.Builder()
            .url("${shipUrl.trimEnd('/')}/~/scry/settings/desk/talon.json")
            .header("Cookie", cookie)
            .get()
            .build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            val settings = Json.parseToJsonElement(resp.body.string()).jsonObject
            reach = reachOf(settings)
            return notifyLevels(settings)
        }
    }

    private fun isMention(event: JsonObject): Boolean {
        for ((kind, v) in event) {
            if (kind.contains("mention")) return true
            val m = (v as? JsonObject)?.get("mention") as? JsonPrimitive
            if (m?.booleanOrNull == true) return true
        }
        return false
    }


    private fun ackEvent(channelId: String, id: String) {
        if (!ackedIds.add(id)) return
        val payload = """[{"id":${id.toLongOrNull() ?: return},"action":"ack","event-id":${id.toLong()}}]"""
        val req = Request.Builder()
            .url("$shipUrl/~/channel/$channelId")
            .put(payload.toRequestBody(JSON_MEDIA))
            .header("Cookie", cookie)
            .build()
        runCatching { http.newCall(req).execute().close() }
    }

    private val JsonPrimitive.contentOrNull: String?
        get() = runCatching { content }.getOrNull()
    private val JsonPrimitive.booleanOrNull: Boolean?
        get() = runCatching { boolean }.getOrNull()

    internal companion object {
        /** Subscription ids on the shared eyre channel. */
        const val SUB_ACTIVITY = 1
        const val SUB_CALLS = 2
        const val SUB_READS = 3

        private val JSON_MEDIA = "application/json".toMediaType()
    }
}

/**
 * The two %trunk /calls fact shapes the relay acts on: a ring to push,
 * and the fact that settles it. Everything else on the stream
 * (offer / accept / reject, room opens, tickets…) is for a client
 * that is already awake.
 */
internal sealed interface CallFact {
    data class Ring(val from: String, val callId: String) : CallFact
    /** [answered]: another of the user's clients took the call, as
     *  opposed to the caller giving up. A phone files the two
     *  differently — one is a missed call, the other is not. */
    data class Settled(val callId: String, val answered: Boolean) : CallFact
}

/** Classify a /calls fact. Wire shapes (see core's TrunkWire):
 *  ring    {"recv":{"from":"~zod","sig":{"ring":{"id":i}}}}
 *  hangup  {"recv":{"from":"~zod","sig":{"hangup":{"id":i}}}}
 *  handled {"handled":"<id>"} — our own ship saying another of the
 *          user's clients answered. */
/**
 * The chat an %activity /v4 read update says is read to the end:
 * `{read: {source, activity: {count, notify-count, …}}}` with both counts
 * zero. Null for a thread's read (its chat may still be unread), a read
 * that leaves some unread, and anything else.
 */
internal fun readWhom(json: JsonObject): String? {
    val read = json["read"] as? JsonObject ?: return null
    val summary = read["activity"] as? JsonObject ?: return null
    val counts = listOf("count", "notify-count").map { (summary[it] as? JsonPrimitive)?.content?.toIntOrNull() }
    if (counts.any { it != 0 }) return null
    val source = read["source"] as? JsonObject ?: return null
    return ((source["dm"] as? JsonObject)?.let { it["ship"] ?: it["club"] }
        ?: (source["club"] as? JsonObject)?.get("id")
        ?: (source["channel"] as? JsonObject)?.get("nest"))
        ?.let { (it as? JsonPrimitive)?.content }
}

/**
 * %activity /v4's message events (landscape sur/activity.hoon): a channel
 * post, a reply in a thread, and their DM twins; chan-post and club-post
 * are older names. The relay read only dm-post, chan-post and club-post,
 * so it never pushed a channel post, a reply or a club DM (2026-10-06).
 */
internal val ACTIVITY_MESSAGE_TAGS = arrayOf("post", "reply", "dm-post", "dm-reply", "chan-post", "club-post")

/** The message an /v4 event is about: its key.id, "<author>/<id>". */
internal fun activityPostId(event: JsonObject): String? {
    for (kind in ACTIVITY_MESSAGE_TAGS) {
        (((event[kind] as? JsonObject)?.get("key") as? JsonObject)?.get("id") as? JsonPrimitive)
            ?.contentOrNull?.let { return it }
    }
    return null
}

/** A reply's parent post, so a tap opens the thread; null for a top-level post. */
internal fun activityParentId(event: JsonObject): String? {
    for (kind in arrayOf("reply", "dm-reply")) {
        (((event[kind] as? JsonObject)?.get("parent") as? JsonObject)?.get("id") as? JsonPrimitive)
            ?.contentOrNull?.let { return it }
    }
    return null
}

/**
 * The group a channel post or reply belongs to: the event's own "group"
 * (on every v4 post and reply), else its source's. Null for a DM.
 */
internal fun activityGroup(source: JsonObject, event: JsonObject): String? {
    fun JsonElement?.text() = (this as? JsonPrimitive)?.contentOrNull
    for (kind in arrayOf("post", "reply", "chan-post")) (event[kind] as? JsonObject)?.get("group").text()?.let { return it }
    (source["channel"] as? JsonObject)?.get("group").text()?.let { return it }
    return (source["thread"] as? JsonObject)?.get("group").text()
}

/**
 * The chat an /v4 source names: a DM (a ship, or a club's id), a channel,
 * a thread (its channel) or a DM thread (its whom); `club.id` from
 * before v4. The relay wanted `club.id` and had no thread forms.
 */
internal data class RelayContactProfile(val name: String?, val avatar: String?)

internal fun parseRelayContactProfile(el: kotlinx.serialization.json.JsonElement): RelayContactProfile {
    fun field(obj: JsonObject?, key: String): String? {
        val v = obj?.get(key) ?: return null
        val text = (v as? JsonObject)?.get("value")?.let { (it as? JsonPrimitive)?.contentOrNull }
            ?: (v as? JsonPrimitive)?.contentOrNull
        return text?.takeIf { it.isNotBlank() }
    }
    val (name, rawAvatar) = when (el) {
        is kotlinx.serialization.json.JsonArray -> {
            val con = el.getOrNull(0) as? JsonObject
            val mod = el.getOrNull(1) as? JsonObject
            (field(mod, "nickname") ?: field(con, "nickname")) to
                (field(mod, "avatar") ?: field(con, "avatar"))
        }
        is JsonObject -> field(el, "nickname") to field(el, "avatar")
        else -> null to null
    }
    val avatar = rawAvatar?.takeIf { it.startsWith("https://") && it.length <= 2048 }
    return RelayContactProfile(name = name, avatar = avatar)
}

internal fun activityWhom(source: JsonObject): String? {
    fun JsonElement?.text() = (this as? JsonPrimitive)?.contentOrNull
    (source["dm"] as? JsonObject)?.let { d -> (d["ship"].text() ?: d["club"].text())?.let { return it } }
    ((source["dm-thread"] as? JsonObject)?.get("whom") as? JsonObject)
        ?.let { w -> (w["ship"].text() ?: w["club"].text())?.let { return it } }
    (source["channel"] as? JsonObject)?.get("nest").text()?.let { return it }
    (source["thread"] as? JsonObject)?.get("channel").text()?.let { return it }
    (source["club"] as? JsonObject)?.get("id").text()?.let { return it }
    return null
}

/**
 * Talon's per-chat levels from %settings' talon desk: whom to level.
 * %settings keeps strings, not objects, so each value is the string
 * "{\"level\":\"mentions\"}". The relay read it as an object and got
 * nothing, so no per-chat level ever applied to a push (2026-10-06).
 * An object is read too.
 */
internal fun notifyLevels(settings: JsonObject): Map<String, String> {
    val desk = settings["desk"] as? JsonObject ?: settings
    val bucket = desk["notify-prefs"] as? JsonObject ?: return emptyMap()
    return bucket.entries.mapNotNull { (whom, v) ->
        val obj = v as? JsonObject
            ?: (v as? JsonPrimitive)?.contentOrNull?.let { runCatching { Json.parseToJsonElement(it) as? JsonObject }.getOrNull() }
        (obj?.get("level") as? JsonPrimitive)?.contentOrNull?.let { whom to it }
    }.toMap()
}

/**
 * Who can reach the owner: Talon's ReachSettings, the "reach" entry of
 * %settings' talon ui-prefs, a string of JSON as %settings keeps it
 * (2026-11-08). Only what a push needs: the favourites and quiet hours.
 */
internal data class RelayReach(val favourites: Set<String>, val quietOn: Boolean, val fromMin: Int, val toMin: Int, val zone: String)

internal fun reachOf(settings: JsonObject): RelayReach? {
    val desk = settings["desk"] as? JsonObject ?: settings
    val v = (desk["ui-prefs"] as? JsonObject)?.get("reach") ?: return null
    val obj = v as? JsonObject
        ?: (v as? JsonPrimitive)?.contentOrNull?.let { runCatching { Json.parseToJsonElement(it) as? JsonObject }.getOrNull() }
        ?: return null
    val quiet = obj["quiet"] as? JsonObject
    fun int(k: String, d: Int) = (quiet?.get(k) as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: d
    return RelayReach(
        favourites = (obj["favourites"] as? kotlinx.serialization.json.JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }?.toSet().orEmpty(),
        quietOn = (quiet?.get("on") as? JsonPrimitive)?.booleanOrNull == true,
        fromMin = int("fromMin", 22 * 60),
        toMin = int("toMin", 7 * 60),
        zone = (quiet?.get("zone") as? JsonPrimitive)?.contentOrNull.orEmpty(),
    )
}

/** Parse the JSON array returned by `/~/scry/chat/blocked.json`. */
internal fun blockedShipsOf(body: kotlinx.serialization.json.JsonElement): Set<String> =
    (body as? kotlinx.serialization.json.JsonArray)
        ?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
        ?.toSet()
        .orEmpty()

/**
 * Whether a post by [author] pushes at [nowMs]: blocked authors never push;
 * in the owner's quiet hours, read in their zone, only a favourite's pushes.
 * As Talon's quietAt and messageReaches decide on the device. A zone it cannot
 * read holds nothing: better a push at night than none all day.
 */
internal fun reachAllows(
    r: RelayReach?,
    author: String?,
    nowMs: Long,
    blocked: Set<String> = emptySet(),
): Boolean {
    if (author != null && author in blocked) return false
    if (r == null || !r.quietOn || r.fromMin == r.toMin) return true
    if (author != null && author in r.favourites) return true
    val zone = runCatching { java.time.ZoneId.of(r.zone) }.getOrNull() ?: return true
    val t = java.time.Instant.ofEpochMilli(nowMs).atZone(zone)
    val m = t.hour * 60 + t.minute
    val quiet = if (r.fromMin < r.toMin) m >= r.fromMin && m < r.toMin else m >= r.fromMin || m < r.toMin
    return !quiet
}

/**
 * The channel's subscriptions: %activity /v4 (the path Talon itself uses)
 * for messages, /v4/reads for reads, and %trunk /calls for rings.
 *
 * Tlon sends an ordinary read only to /v4/reads (give-reads is
 * `[%only /reads]` in app/activity.hoon, /v4/unreads before late 2025),
 * so watching /v4 alone, the relay never sent a read push (found in the
 * gwbtc/trunk#1 review, 2026-10-06). Most ships have no %trunk, and a
 * ship on a Tlon without /v4/reads has no such path: eyre nacks that one
 * subscription and the channel carries on, so either costs nothing but a
 * logged warning.
 */
internal fun subscribePayload(patp: String): String {
    val ship = patp.removePrefix("~")
    fun sub(id: Int, app: String, path: String) =
        """{"id":$id,"action":"subscribe","ship":"$ship","app":"$app","path":"$path"}"""
    return listOf(
        sub(ShipConnection.SUB_ACTIVITY, "activity", "/v4"),
        sub(ShipConnection.SUB_READS, "activity", "/v4/reads"),
        sub(ShipConnection.SUB_CALLS, "trunk", "/calls"),
    ).joinToString(",", "[", "]")
}

internal enum class Stream { ACTIVITY, READS, CALLS }

/** The stream an event came on, by the subscription id eyre gives it. */
internal fun streamOf(subscriptionId: String?): Stream = when (subscriptionId) {
    ShipConnection.SUB_CALLS.toString() -> Stream.CALLS
    ShipConnection.SUB_READS.toString() -> Stream.READS
    else -> Stream.ACTIVITY
}

/** Whether a device whose app declared [caps] is sent read pushes. */
internal fun wantsRead(caps: Set<String>): Boolean = "read" in caps

/**
 * The chat to send a read push about, for a device whose app declared
 * [caps]: only one that said it understands one, since an older app
 * shows any push it does not know as a new message.
 */
internal fun readPushWhom(json: JsonObject, caps: Set<String>): String? =
    if (wantsRead(caps)) readWhom(json) else null

internal fun parseCallFact(json: JsonObject): CallFact? {
    fun JsonElement?.str(): String? =
        runCatching { (this as? JsonPrimitive)?.content }.getOrNull()
    val recv = json["recv"] as? JsonObject
    val sig = recv?.get("sig") as? JsonObject
    (sig?.get("ring") as? JsonObject)?.get("id").str()?.let { id ->
        val from = recv?.get("from").str() ?: return null
        return CallFact.Ring(from, id)
    }
    (sig?.get("hangup") as? JsonObject)?.get("id").str()?.let { return CallFact.Settled(it, answered = false) }
    json["handled"].str()?.let { return CallFact.Settled(it, answered = true) }
    return null
}

/**
 * The rings this connection actually pushed, so a settling fact only
 * produces a cancel push for a device that was told to ring in the
 * first place. Entries expire at ring-timeout age: past that the
 * client's own 45s ring watchdog has already gone quiet and a cancel
 * is noise the push server may bill us battery for.
 */
internal class RungCalls(
    private val maxAgeMs: Long = 60_000L,
    /** An answered call can run for hours; its hangup must still find
     *  the device to push to, or the far end's screen outlives the
     *  call whenever its event stream is asleep. */
    private val answeredMaxAgeMs: Long = 4 * 60 * 60_000L,
) {

    /** Where and how to cancel a ring we sent. */
    data class Target(val endpoint: String, val platform: String)

    private data class Rung(
        val endpoint: String,
        val platform: String,
        val atMs: Long,
        val answered: Boolean = false,
    )
    private val rung = ConcurrentHashMap<String, Rung>()

    private fun Rung.fresh(nowMs: Long) =
        nowMs - atMs <= if (answered) answeredMaxAgeMs else maxAgeMs

    fun rang(
        callId: String,
        endpoint: String,
        platform: String,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        rung[callId] = Rung(endpoint, platform, nowMs)
        // Prune on write — the map only ever holds the handful of
        // rings from the last minute, plus the calls still up.
        rung.entries.removeIf { !it.value.fresh(nowMs) }
    }

    /** The target for this id, or null if it wasn't recently rung. An
     *  answer keeps the entry (marked, clock restarted) so the eventual
     *  hangup can still be pushed; a hangup removes it. */
    fun settle(
        callId: String,
        answered: Boolean = false,
        nowMs: Long = System.currentTimeMillis(),
    ): Target? {
        val r = if (answered) {
            rung[callId]?.also { rung[callId] = it.copy(atMs = nowMs, answered = true) }
        } else {
            rung.remove(callId)
        } ?: return null
        return Target(r.endpoint, r.platform).takeIf { r.fresh(nowMs) }
    }
}

/**
 * Coordinates [ShipConnection] instances across the relay. One
 * registry per relay process.
 */
class ConnectionPool(
    private val db: Db,
    private val push: Push,
    private val masterSecret: String,
) {

    private val log = LoggerFactory.getLogger("ConnectionPool")
    private val active = ConcurrentHashMap<Long, ShipConnection>()
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        // Long-lived SSE — no read timeout.
        .readTimeout(0, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()

    fun startAll() {
        for (row in db.allShips()) ensureRunning(row)
    }

    fun stopAll() {
        active.values.forEach { it.stop() }
        active.clear()
    }

    fun ensureRunning(row: Db.ShipRow) {
        if (active.containsKey(row.rowId)) return
        val cookie = Crypto.open(
            Crypto.Sealed(row.ciphertextB64, row.saltB64, row.nonceB64),
            masterSecret,
        ) ?: run {
            log.warn("decrypt failed for ship row ${row.rowId}; skipping")
            return
        }
        val conn = ShipConnection(
            shipRowId = row.rowId,
            shipUrl = row.shipUrl,
            cookie = cookie,
            deviceId = row.deviceId,
            patp = row.patp,
            db = db,
            push = push,
            http = http,
        )
        conn.start()
        active[row.rowId] = conn
        log.info("ship connection started: ${row.patp} for device=${row.deviceId.take(6)}")
    }

    fun stopRow(rowId: Long) {
        active.remove(rowId)?.stop()
    }
}
