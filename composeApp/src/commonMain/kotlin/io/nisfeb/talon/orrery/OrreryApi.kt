package io.nisfeb.talon.orrery

import io.ktor.client.HttpClient
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.plugins.timeout
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.contentType
import io.ktor.http.encodeURLParameter
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * Orrery's HTTP API on the viewer's own ship, at `/apps/orrery/api`.
 *
 * Two clients, on purpose. The owner's cookie mints and revokes this
 * install's key and asks whether orrery is there at all. Everything
 * the pipe writes goes under that key, on a client that carries no
 * cookie: a request with both would be the owner's, and the ship
 * forces `by` to the key's identity only when the key is what it saw.
 */
class OrreryApi(
    private val owner: HttpClient,
    private val bare: HttpClient,
    baseUrl: String,
) {
    private val base = baseUrl.trimEnd('/')
    private val root = base + APP_PATH

    /** Off after a scry answered 404 or 500: this ship cannot scry orrery's files, so this login stops asking. */
    @kotlin.concurrent.Volatile
    private var scryable = true

    /** Whether orrery answers on this ship, by the cheapest owner read. */
    suspend fun probe(): OrreryAvailability {
        val resp = send(owner, "/api/state?kind=none") { method = HttpMethod.Get }
        return when {
            resp.status.isSuccess() -> OrreryAvailability.PRESENT
            resp.status.value == NOT_FOUND -> OrreryAvailability.MISSING
            resp.status.value == FORBIDDEN -> OrreryAvailability.SIGNED_OUT
            else -> throw OrreryError.Refused(resp.status.value, reasonOf(reading { resp.bodyAsText() }))
        }
    }

    /**
     * A key for this install. The secret comes back once; the ship keeps
     * a hash. Every kind and action kind the ship has, writing, and
     * sensitive: write, because the owner's reply to the brief names
     * health, which the key may then file without ever reading it back.
     */
    suspend fun mint(
        name: String,
        by: String,
        kinds: List<String> = KINDS,
        actions: List<String> = ACTIONS,
    ): MintedKey {
        val body = buildJsonObject {
            put("name", name)
            put("by", by)
            putJsonObject("scope") {
                putJsonArray("kinds") { kinds.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } }
                putJsonArray("actions") { actions.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } }
                put("write", true)
                put("sensitive", "write")
            }
        }
        // The request outside [reading]: a refusal inside it was reported
        // as an answer that could not be read, and lost the ship's reason.
        val text = request(owner, HttpMethod.Post, "/api/clients", body.toString())
        val o = reading { Json.parseToJsonElement(text).jsonObject }
        return MintedKey(
            id = o["id"]?.jsonPrimitive?.content ?: throw OrreryError.Garbled(IllegalStateException("no id")),
            token = o["token"]?.jsonPrimitive?.content ?: throw OrreryError.Garbled(IllegalStateException("no token")),
        )
    }

    suspend fun revoke(id: String) {
        request(owner, HttpMethod.Delete, "/api/clients/$id")
    }

    /**
     * The state view as the key sees it: whole, for readers that need
     * attribute values, or [brief] (orrery 67+): each body's id, kind,
     * name, aliases, current values and situations, the open situations
     * and actions, and each kind's attribute names — about a tenth of the
     * whole. An older ship ignores the flag and answers whole.
     */
    suspend fun stateJson(token: String, brief: Boolean = false): JsonObject {
        val path = if (brief) "/api/state?brief=1" else "/api/state"
        val text = request(bare, HttpMethod.Get, path) { header(HttpHeaders.Authorization, "Bearer $token") }
        return reading { Json.parseToJsonElement(text).jsonObject }
    }

    /** The whole schema, which only the owner may read: what a key's scope is measured against. */
    suspend fun schema(): JsonObject {
        val text = request(owner, HttpMethod.Get, "/api/schema")
        return reading { Json.parseToJsonElement(text).jsonObject }
    }

    /**
     * What the on-ship generator's last pass did. The owner's route, so
     * the owner's session reads it; a ship whose orrery has no generator
     * yet answers nothing, and so does this.
     */
    suspend fun generatorLast(): GeneratorRun? {
        val text = runCatching { request(owner, HttpMethod.Get, "/api/generator/last") }.getOrNull() ?: return null
        val o = runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return null
        return generatorRunOf(o)
    }

    /**
     * The last daily brief the ship sent (orrery 52): its day on the
     * owner's clock, its tags (A1 to an action id) and its text. The
     * owner's route. Null before the first brief; throws where the ship
     * could not be asked, or an orrery older than the brief refused it.
     */
    suspend fun briefLast(): Brief? =
        briefOf(Json.parseToJsonElement(request(owner, HttpMethod.Get, "/api/brief/last")).jsonObject)

    /**
     * The week's review (orrery 74, Sunday 18:00), the owner's route: read
     * there and in lattice since 130, never mailed. Null before the first.
     */
    suspend fun reviewLast(): Brief? =
        briefOf(Json.parseToJsonElement(request(owner, HttpMethod.Get, "/api/review/last")).jsonObject)

    /**
     * Move an open action's due (orrery 130, serve-due): [due] a
     * "YYYY-MM-DD" day (kept as midnight UTC, the calendar's mark of a
     * day), an ISO 8601 UTC time, or null for none. Its todo follows at
     * the mirror's next pass. The ship's answer is the due it keeps, null
     * for none; it refuses a bad due (400), no such action (404), a key
     * that only reads (403), and an action not open (409).
     */
    suspend fun due(token: String?, id: String, due: String?): String? {
        val body = buildJsonObject { put("due", due) }.toString()
        val text = if (token != null) {
            request(bare, HttpMethod.Post, "/api/actions/$id/due", body) { header(HttpHeaders.Authorization, "Bearer $token") }
        } else {
            request(owner, HttpMethod.Post, "/api/actions/$id/due", body)
        }
        return reading { (Json.parseToJsonElement(text).jsonObject["due"] as? JsonPrimitive)?.contentOrNull }
    }

    /** When the ship reminds the owner to do the evening review (orrery 130 rhythm review_at): "HH:MM", "" for never. */
    suspend fun reviewAt(): String =
        reading { (Json.parseToJsonElement(request(owner, HttpMethod.Get, "/api/rhythm")).jsonObject["review_at"] as? JsonPrimitive)?.contentOrNull.orEmpty() }

    /** Set it; the rhythm PUT merges, so only review_at is sent. */
    suspend fun setReviewAt(at: String) {
        request(owner, HttpMethod.Put, "/api/rhythm", buildJsonObject { put("review_at", at) }.toString())
    }

    /** Current proactive pause state from rhythm (orrery 157, GET /api/rhythm): owner's route. */
    suspend fun pauseState(): PauseState =
        reading { pauseStateOf(Json.parseToJsonElement(request(owner, HttpMethod.Get, "/api/rhythm")).jsonObject) }

    /**
     * Pause proactive work for [hours] hours (orrery 157, POST /api/pause with `{"hours": N}`):
     * suppresses nudges, overdue nags, evening review, briefs, and generator passes while keeping
     * passive readers active. Resumes automatically once `paused_until` passes. Owner's route.
     */
    suspend fun pauseFor(hours: Int): PauseState {
        require(hours > 0) { "hours must be positive" }
        val body = buildJsonObject { put("hours", hours) }.toString()
        val text = request(owner, HttpMethod.Post, "/api/pause", body)
        return reading { pauseStateOf(Json.parseToJsonElement(text).jsonObject) }
    }

    /** Resume proactive work immediately (orrery 157, POST /api/pause with `{"paused": false}`). Owner's route. */
    suspend fun resumeProactive(): PauseState {
        val body = buildJsonObject { put("paused", false) }.toString()
        val text = request(owner, HttpMethod.Post, "/api/pause", body)
        return reading { pauseStateOf(Json.parseToJsonElement(text).jsonObject) }
    }

    /**
     * Pre-meeting dossier for a situation or body (orrery 157, GET /api/body/<kind>/<slug>/prep).
     * Returns null when the ship answers 404 (no such body or older orrery).
     */
    suspend fun prep(token: String?, id: String): PrepDossier? {
        val path = "/api/body/$id/prep"
        val text = try {
            if (token != null) {
                request(bare, HttpMethod.Get, path) { header(HttpHeaders.Authorization, "Bearer $token") }
            } else {
                request(owner, HttpMethod.Get, path)
            }
        } catch (e: OrreryError.Refused) {
            if (e.status == NOT_FOUND) return null else throw e
        }
        return reading { prepDossierOf(Json.parseToJsonElement(text).jsonObject) }
    }

    /**
     * Stale waiting-on rows, quiet situations, stale approved tasks, and upcoming renewals
     * (orrery 157, GET /api/radar).
     */
    suspend fun radar(token: String?): OrreryRadar {
        val text = if (token != null) {
            request(bare, HttpMethod.Get, "/api/radar") { header(HttpHeaders.Authorization, "Bearer $token") }
        } else {
            request(owner, HttpMethod.Get, "/api/radar")
        }
        return reading { radarOf(Json.parseToJsonElement(text).jsonObject) }
    }

    /**
     * Server-side full-text token search across scoped bodies and actions
     * (orrery 157, GET /api/query?q=&kind=&sphere=&limit=).
     */
    suspend fun query(
        token: String?,
        q: String,
        kind: String? = null,
        sphere: String? = null,
        limit: Int = 50,
    ): OrreryQueryResult {
        val params = buildList {
            add("q=${q.trim().encodeURLParameter()}")
            kind?.trim()?.takeIf { it.isNotEmpty() }?.let { add("kind=${it.encodeURLParameter()}") }
            sphere?.trim()?.takeIf { it.isNotEmpty() }?.let { add("sphere=${it.encodeURLParameter()}") }
            add("limit=${limit.coerceIn(1, 200)}")
        }
        val path = "/api/query?${params.joinToString("&")}"
        val text = if (token != null) {
            request(bare, HttpMethod.Get, path) { header(HttpHeaders.Authorization, "Bearer $token") }
        } else {
            request(owner, HttpMethod.Get, path)
        }
        return reading { queryResultOf(Json.parseToJsonElement(text).jsonObject) }
    }

    /** The generator's settings, the owner's route; its key is only ever said to be set. */
    suspend fun generatorSettings(): GeneratorSettings? {
        val text = runCatching { request(owner, HttpMethod.Get, "/api/generator") }.getOrNull() ?: return null
        return runCatching { generatorSettingsOf(Json.parseToJsonElement(text).jsonObject) }.getOrNull()
    }

    /**
     * One of the ship's settings documents, read and written whole.
     *
     * Generic on purpose. Orrery keeps its configuration in a handful
     * of owner-only docs under the same shape of route, so a client
     * that knows the shape needs to know nothing about what any one of
     * them is for: what the telegram reader wants is orrery's business
     * and the ship's, not this app's. New docs cost nothing here.
     *
     * The ship masks credentials on the way out, and a blank credential
     * on the way in keeps what the ship has; a field left out is kept
     * and one sent as null is cleared. All its rules, not ours.
     *
     * [name] is checked against [SETTINGS] rather than passed through:
     * it lands in a URL path, and the caller is sometimes a model.
     */
    suspend fun settingsDoc(name: String): String {
        require(name in SETTINGS || name in LISTS) { "no settings document called $name" }
        return request(owner, HttpMethod.Get, "/api/$name")
    }

    /**
     * Whether a key minted just now works yet. The ship answers the mint
     * before its writer stores the key, and a key it has not stored is
     * forbidden: used at once, that read as revoked and turned the pipe
     * straight back off.
     */
    suspend fun keyLanded(token: String): Boolean = settle {
        // The state narrowed to no kind: the key proved, and not the whole
        // view serialised on the ship's one thread to prove it.
        request(bare, HttpMethod.Get, "/api/state?kind=none") { header(HttpHeaders.Authorization, "Bearer $token") }
        true
    }

    /**
     * Merge [body] into a settings document. Owner's route, owner's
     * client. The ship answers once the write has landed, with the
     * document as its GET gives it: that answer is the new state, and
     * reading it again straight after adds nothing.
     */
    suspend fun setSettingsDoc(name: String, body: JsonObject): String {
        require(name in SETTINGS) { "no settings document called $name" }
        return request(owner, HttpMethod.Put, "/api/$name", body.toString())
    }

    /**
     * Text handed to the ship to read the way it reads a message (orrery
     * 59): a list of todos for an event, notes, a page. The ship keeps it
     * in its read inbox and answers at once with `{ok, id}`, or with
     * `{ok, dropped}` where its read channel is off; the read fiber files
     * what it finds and may propose actions.
     */
    suspend fun read(text: String, title: String?): JsonObject {
        val body = buildJsonObject {
            put("text", text)
            title?.let { put("title", it) }
            put("source", buildJsonObject { put("kind", "talon") })
        }
        val said = request(owner, HttpMethod.Post, "/api/read", body.toString())
        return reading { Json.parseToJsonElement(said).jsonObject }
    }

    suspend fun instruct(text: String, action: String? = null, apply: Boolean = false): Instructed {
        val body = buildJsonObject {
            put("text", clipBytes(text.trim(), 2000))
            action?.let { put("action", it) }
            put("apply", apply)
        }
        val said = io.nisfeb.talon.util.runSuspendCatching { request(owner, HttpMethod.Post, "/api/instruct", body.toString(), instructTimeout) }
            .getOrElse { e ->
                val refused = e as? OrreryError.Refused
                return Instructed(note = when (refused?.status) {
                    503 -> "Orrery has no model key on your Groundwire node, so nothing read that. Set one for its generator under Assistant in Settings."
                    429 -> "Orrery has made all of today's model calls. Try again tomorrow."
                    502 -> "Orrery's model did not answer: ${refused.reason}"
                    else -> refused?.reason ?: e.message ?: "Your Groundwire node did not answer."
                })
            }
        val o = reading { Json.parseToJsonElement(said).jsonObject }
        return Instructed(
            reply = o["reply"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            actions = (o["actions"] as? kotlinx.serialization.json.JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.let(::actionOf) },
            note = o["note"]?.jsonPrimitive?.contentOrNull.orEmpty(),
        )
    }

    /**
     * Strike a value as wrong (orrery 60): retracted from every source
     * that said it, and refused whoever files it again. [value] is a
     * string, or `{"ref": "kind/slug"}` for another body. The ship's
     * record of the correction.
     */
    suspend fun correct(subject: String, attr: String, value: kotlinx.serialization.json.JsonElement, why: String): JsonObject {
        val body = buildJsonObject {
            put("subject", subject)
            put("attr", attr)
            put("value", value)
            if (why.isNotBlank()) put("why", clipBytes(why.trim(), 500))
        }
        val said = request(owner, HttpMethod.Post, "/api/correct", body.toString())
        return reading { Json.parseToJsonElement(said).jsonObject }
    }

    /** Take one observation back, as the owner: it stays in the timeline, labelled retracted. */
    suspend fun retract(id: String, note: String) {
        val body = buildJsonObject { put("id", id); put("note", clipBytes(note.trim(), 500)) }
        request(owner, HttpMethod.Post, "/api/retract", body.toString())
    }

    /**
     * Register a settings document with the service it names, and read
     * back what that service holds. Owner's route, owner's client. The
     * ship makes the outside call itself; this app never holds the
     * token. [name] is allow-listed like [settingsDoc], for the same reason.
     */
    suspend fun register(name: String): String =
        request(owner, HttpMethod.Post, registrationPath(name))

    suspend fun registration(name: String): String =
        request(owner, HttpMethod.Get, registrationPath(name))

    private fun registrationPath(name: String): String =
        REGISTRATIONS[name] ?: throw IllegalArgumentException("no registration for $name")

    /** The bodies the key may see, with the rev the view was at. */
    suspend fun state(token: String): StateView = viewOf(stateJson(token))

    /** Propose an action under the key: its id and the status policy gave it, or the open twin's. */
    suspend fun act(action: JsonObject, token: String): Pair<String, String> {
        val text = request(bare, HttpMethod.Post, "/api/act", action.toString()) { header(HttpHeaders.Authorization, "Bearer $token") }
        val o = reading { Json.parseToJsonElement(text).jsonObject }
        val id = o["id"]?.jsonPrimitive?.content ?: throw OrreryError.Garbled(IllegalStateException("no id"))
        return id to (o["status"]?.jsonPrimitive?.content ?: "proposed")
    }

    /** A state view already read, parsed: bodies by name, and the vocabulary the key may use. */
    fun viewOf(o: JsonObject): StateView {
        val bodies = o["bodies"]?.jsonArray.orEmpty().mapNotNull { e ->
            val b = e.jsonObject
            KnownBody(
                id = b["id"]?.jsonPrimitive?.content ?: return@mapNotNull null,
                name = b["name"]?.jsonPrimitive?.content,
                aliases = b["aliases"]?.jsonArray.orEmpty().mapNotNull { it.jsonPrimitive.content },
                ship = b["ship"]?.jsonPrimitive?.content?.takeIf { it.startsWith("~") },
            )
        }
        // The ship's vocabulary per kind, trimmed to what the key may see.
        val kinds = o["schema"]?.jsonObject?.get("kinds")?.jsonObject.orEmpty()
        val attrs = kinds.mapValues { (_, k) ->
            k.jsonObject["attrs"]?.jsonArray.orEmpty().mapNotNull { it.jsonPrimitive.content }
        }
        // What the owner says those attributes mean, where they have
        // said: a ship seeded before version 11 says nothing here.
        val notes = kinds.mapValues { (_, k) ->
            k.jsonObject["notes"]?.jsonObject.orEmpty()
                .mapNotNull { (attr, v) -> (v as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull?.let { attr to it } }
                .toMap()
        }.filterValues { it.isNotEmpty() }
        return StateView(o["rev"]?.jsonPrimitive?.content?.toLongOrNull() ?: 0L, bodies, attrs, notes, o["schema"] as? JsonObject ?: JsonObject(emptyMap()))
    }

    /**
     * Bodies whose name, alias or ship matches [q], exact first, as the
     * ship itself judges a match: version 10 and later reads aliases
     * and name words too. Asking before creating is what stops one
     * event becoming two bodies.
     */
    suspend fun resolve(q: String, token: String): List<ResolvedBody> {
        if (q.isBlank()) return emptyList()
        val text = request(bare, HttpMethod.Get, "/api/resolve?q=" + q.encodeURLParameter()) {
            header(HttpHeaders.Authorization, "Bearer $token")
        }
        val arr = reading { Json.parseToJsonElement(text) } as? kotlinx.serialization.json.JsonArray ?: return emptyList()
        return arr.mapNotNull { e ->
            val o = e.jsonObject
            ResolvedBody(
                id = o["id"]?.jsonPrimitive?.content ?: return@mapNotNull null,
                kind = o["kind"]?.jsonPrimitive?.content ?: return@mapNotNull null,
                name = o["name"]?.jsonPrimitive?.content ?: "",
                match = o["match"]?.jsonPrimitive?.content ?: "",
            )
        }
    }

    /** One body as the ship shows it: its record, each attribute's current winner, its situations, actions and timeline. */
    suspend fun bodyView(id: String, token: String): JsonObject {
        val text = request(bare, HttpMethod.Get, "/api/body/$id") { header(HttpHeaders.Authorization, "Bearer $token") }
        return reading { Json.parseToJsonElement(text).jsonObject }
    }

    /**
     * One body's timeline as the ship keeps it: what was said about it,
     * when, from where, and whether the row still stands. Read before
     * taking anything back, because an observation's id is a hash the
     * ship computes and no client can work out for itself.
     */
    suspend fun observationsOf(id: String, token: String): List<KnownObs> {
        val text = request(bare, HttpMethod.Get, "/api/body/$id") {
            header(HttpHeaders.Authorization, "Bearer $token")
        }
        val rows = reading { Json.parseToJsonElement(text).jsonObject }["observations"]?.jsonArray.orEmpty()
        return rows.mapNotNull { e ->
            val o = e.jsonObject
            KnownObs(
                id = o["id"]?.jsonPrimitive?.content ?: return@mapNotNull null,
                attr = o["attr"]?.jsonPrimitive?.content ?: "",
                atMs = o["at"]?.jsonPrimitive?.content
                    ?.let { runCatching { kotlin.time.Instant.parse(it).toEpochMilliseconds() }.getOrNull() }
                    ?: return@mapNotNull null,
                sourceId = o["source"]?.jsonObject?.get("id")?.jsonPrimitive?.content ?: "",
                status = o["status"]?.jsonPrimitive?.content ?: "",
                sourceKind = o["source"]?.jsonObject?.get("kind")?.jsonPrimitive?.content ?: "",
            )
        }
    }

    /**
     * This ship's minted keys, as the owner sees them: no secret, but
     * when each was last used, to the hour. The owner cookie only; a
     * phone holds it too, which is how it knows a computer is on the
     * job.
     */
    suspend fun clients(): List<ClientKey> {
        val text = request(owner, HttpMethod.Get, "/api/clients")
        val el = reading { Json.parseToJsonElement(text) }
        val arr = (el as? kotlinx.serialization.json.JsonArray) ?: el.jsonObject["clients"]?.jsonArray.orEmpty()
        return arr.mapNotNull { e ->
            val c = e.jsonObject
            ClientKey(
                id = c["id"]?.jsonPrimitive?.content ?: return@mapNotNull null,
                by = c["by"]?.jsonPrimitive?.content ?: "",
                usedMs = c["used"]?.jsonPrimitive?.content?.takeIf { it != "null" }?.let { runCatching { kotlin.time.Instant.parse(it).toEpochMilliseconds() }.getOrNull() },
            )
        }
    }

    /**
     * The open actions, newest first as the ship lists them: under the
     * key when there is one, else as the owner, who may always see and
     * answer them. Reviewing a proposal is the owner's act, so it does
     * not wait on this install having a key.
     */
    suspend fun actions(token: String?, status: String = "open"): List<OrreryAction> {
        val text = if (token != null) {
            request(bare, HttpMethod.Get, "/api/actions?status=$status") { header(HttpHeaders.Authorization, "Bearer $token") }
        } else {
            request(owner, HttpMethod.Get, "/api/actions?status=$status")
        }
        val arr = reading { Json.parseToJsonElement(text) }.let { it as? kotlinx.serialization.json.JsonArray ?: it.jsonObject["actions"]?.jsonArray }.orEmpty()
        return arr.mapNotNull { e -> actionOf(e.jsonObject) }
    }

    /** One action as the ship gives it, or null where it gives no id or kind. */
    private fun actionOf(a: JsonObject): OrreryAction? = orreryActionOf(a)

    /**
     * What the owner typed under a proposal, sent to the ship to refine
     * it (rule 17, orrery 36). The ship reads it against the action,
     * the schema's shapes and the bodies the words could mean, and
     * answers with the action revised in place, whatever else the text
     * asked for as its own proposals, and a note where it would not.
     *
     * The action stays proposed: the owner approves what the ship
     * actually holds, with the same tap as before.
     */
    suspend fun refine(token: String?, id: String, text: String): Refined {
        // The ship takes up to 2000 bytes here, not the 500 of a note.
        val body = buildJsonObject { put("text", clipBytes(text.trim(), 2000)) }
        // A refusal is an answer the owner reads, not a failure of the
        // call: 409 for an action that has moved or a kind the ship
        // does not refine, 404 for one this key cannot see, 403 for a
        // key that may not write. All three carry the note.
        val said = runCatching {
            if (token != null) {
                request(bare, HttpMethod.Post, "/api/actions/$id/refine", body.toString(), refineTimeout) {
                    header(HttpHeaders.Authorization, "Bearer $token")
                }
            } else {
                request(owner, HttpMethod.Post, "/api/actions/$id/refine", body.toString(), refineTimeout)
            }
        }.getOrElse { e ->
            val why = (e as? OrreryError.Refused)?.reason ?: e.message ?: "Your Groundwire node did not answer."
            return Refined(null, emptyList(), why)
        }
        val o = reading { Json.parseToJsonElement(said).jsonObject }
        val note = o["note"]?.jsonPrimitive?.contentOrNull.orEmpty()
        if (o["ok"]?.jsonPrimitive?.contentOrNull == "false" || o["ok"]?.toString() == "false") {
            return Refined(null, emptyList(), note.ifBlank { "Your Groundwire node would not take that." })
        }
        return Refined(
            action = (o["action"] as? JsonObject)?.let { actionOf(it) },
            extras = (o["extras"] as? kotlinx.serialization.json.JsonArray).orEmpty()
                .mapNotNull { (it as? JsonObject)?.let { e -> actionOf(e) } },
            note = note,
        )
    }

    /** Move an action: approved, done, dismissed or failed, with a note where one is due. */
    suspend fun transition(token: String?, id: String, status: String, note: String = "") {
        val body = buildJsonObject { put("status", status); if (note.isNotBlank()) put("note", clipBytes(note.trim(), 500)) }
        if (token != null) {
            request(bare, HttpMethod.Post, "/api/actions/$id", body.toString()) { header(HttpHeaders.Authorization, "Bearer $token") }
        } else {
            request(owner, HttpMethod.Post, "/api/actions/$id", body.toString())
        }
    }

    /**
     * Done on an open action. The ship moves only an approved one to done
     * (transition-ok), and answers a move before its writer applies it, so
     * a [proposed] one is approved, read back until it shows approved, and
     * then done: sent straight after, done was refused.
     */
    suspend fun finish(token: String?, id: String, proposed: Boolean) {
        if (proposed) {
            transition(token, id, "approved")
            if (!settle { actions(token, "approved").any { it.id == id } }) error("approved, but not yet marked done. Try Done again")
        }
        transition(token, id, "done")
    }

    /**
     * Mark an open action high or not (orrery 110): `{"priority": "high"}`
     * or `{"priority": ""}`. The ship's answer: the value as it stores it.
     */
    suspend fun priority(token: String?, id: String, high: Boolean): String =
        mark(token, "/api/actions/$id/priority", buildJsonObject { put("priority", if (high) "high" else "") }, "priority")

    /**
     * Hold a late action's nags [minutes] (orrery 110), 0 to 10080; 0 ends
     * a snooze. The ship's answer: the `snooze_until` it stores, "" for none.
     */
    suspend fun snooze(token: String?, id: String, minutes: Int): String =
        mark(token, "/api/actions/$id/snooze", buildJsonObject { put("minutes", minutes) }, "snooze_until")

    /**
     * One mark-action route (serve-mark): the owner, or a key that writes
     * and holds the kind (else 403, or 404 for a kind out of its scope);
     * 409 unless the action is proposed or approved. Answered before the
     * writer applies it, with the payload field it will hold.
     */
    private suspend fun mark(token: String?, path: String, body: JsonObject, field: String): String {
        val text = if (token != null) {
            request(bare, HttpMethod.Post, path, body.toString()) { header(HttpHeaders.Authorization, "Bearer $token") }
        } else {
            request(owner, HttpMethod.Post, path, body.toString())
        }
        return reading { Json.parseToJsonElement(text).jsonObject[field]!!.jsonPrimitive.content }
    }

    /** Orrery's version on the ship (GET /api/version, open to anyone), or 0 for one too old to have the route. */
    suspend fun version(): Int {
        val text = try {
            request(owner, HttpMethod.Get, "/api/version")
        } catch (e: OrreryError.Refused) {
            if (e.status == NOT_FOUND) return 0 else throw e
        }
        return reading { Json.parseToJsonElement(text).jsonObject["version"]!!.jsonPrimitive.content.toInt() }
    }

    /**
     * Whether action [id] shows [status] yet. The ship answers a change,
     * and a new action's id, before its writer applies them, so what
     * follows at once can still see the action as it was: read back a
     * few times.
     */
    suspend fun landed(token: String?, id: String, status: String): Boolean =
        settle { actions(token, status).any { it.id == id } }

    /**
     * Ask the ship for a pass now, rather than at the top of the next
     * hour (rule 16). [about] is what the pass looks at first: the
     * situations the facts were about, at most five, and an empty list
     * where they were only about the owner. Nothing about urgency is
     * stored; the pass is earlier, that is all. Counted against the
     * owner's own cap, so the sixth in a day answers held, which is an
     * answer and not a failure.
     */
    suspend fun generate(token: String, about: List<String>): String {
        val body = buildJsonObject {
            putJsonArray("about") { about.forEach { add(JsonPrimitive(it)) } }
        }
        val text = request(bare, HttpMethod.Post, "/api/generate", body.toString()) {
            header(HttpHeaders.Authorization, "Bearer $token")
        }
        return runCatching { Json.parseToJsonElement(text).jsonObject["status"]?.jsonPrimitive?.contentOrNull }
            .getOrNull() ?: "asked"
    }

    /** The time-to-leave settings as a key sees them (orrery 69): `enabled` and `lead_min`, never the token. */
    suspend fun travel(token: String): JsonObject {
        val text = request(bare, HttpMethod.Get, "/api/travel") { header(HttpHeaders.Authorization, "Bearer $token") }
        return reading { Json.parseToJsonElement(text).jsonObject }
    }

    /** Whether the ship holds a Mapbox token (GET /api/travel's token_set, never the token): what works out a check-in's time (orrery 143). */
    suspend fun mapboxSet(): Boolean {
        val text = request(owner, HttpMethod.Get, "/api/travel")
        return reading { Json.parseToJsonElement(text).jsonObject["token_set"]?.jsonPrimitive?.booleanOrNull == true }
    }

    /** What the leave pass did last, with its plan for the next appointment: the owner's only. */
    suspend fun travelLast(): JsonObject {
        val text = request(owner, HttpMethod.Get, "/api/travel/last")
        return reading { Json.parseToJsonElement(text).jsonObject }
    }

    /**
     * Orrery's watches (version 105): each flight it checks with what it
     * last found, and each page. The owner's only. A request, not a scry:
     * the file holds the flight API key, and this route masks it.
     */
    suspend fun watches(): JsonObject {
        val text = request(owner, HttpMethod.Get, "/api/watches")
        return reading { Json.parseToJsonElement(text).jsonObject }
    }

    /** [travelLast] read by scry: the same document, or null where it cannot be scried. */
    suspend fun travelLastByScry(): JsonObject? =
        scryFile("/leave-last.json.json")?.let { text -> reading { Json.parseToJsonElement(text).jsonObject } }

    /**
     * Orrery's location document (version 88): the shares out and in, as
     * [locationShares] reads it. The file by scry, which costs the ship
     * no event; the owner's GET /api/location where it cannot be scried.
     */
    suspend fun locationDoc(): JsonObject {
        val text = scryFile("/location.json.json") ?: request(owner, HttpMethod.Get, "/api/location")
        return reading { Json.parseToJsonElement(text).jsonObject }
    }

    /** Share where the owner is with [ship]: the owner's only. See [shareBody] for the wire. */
    suspend fun shareLocation(ship: String, length: ShareLength, exact: Boolean, byMs: Long? = null, autoBy: Boolean = false) {
        request(owner, HttpMethod.Post, "/api/location/share", shareBody(ship, length, exact, byMs, autoBy))
    }

    /** Take a share from a ship orrery did not know (orrery 137): it makes them a person here. */
    suspend fun acceptLocation(ship: String) {
        request(owner, HttpMethod.Post, "/api/location/accept", askBody(ship))
    }

    /** Turn a ship's share down (orrery 137): their fixes are dropped from now on. */
    suspend fun declineLocation(ship: String) {
        request(owner, HttpMethod.Post, "/api/location/decline", askBody(ship))
    }

    /** Stop sharing with [ship]. One the ship no longer shares with (404) is already stopped. */
    suspend fun unshareLocation(ship: String) {
        try {
            request(owner, HttpMethod.Delete, "/api/location/share/$ship")
        } catch (e: OrreryError.Refused) {
            if (e.status != NOT_FOUND) throw e
        }
    }

    /** Orrery's change beacon (the time of its last write), or null where it cannot be scried. */
    suspend fun beacon(): Long? = scryFile("/beacon/rev.json")?.let { text -> reading { text.trim().toLong() } }

    /**
     * One of orrery's own files, read by eyre scry on the owner's cookie.
     * Nothing runs on the ship for it: no event, no request grub, no
     * history left behind. On ricsul 0.15 s, against 2.6 s for the same
     * read through orrery, which also adds to every later request's cost.
     * The path is where grubbery's shell installs a desk app; an install
     * elsewhere, or a ship that cannot scry it, answers 404 or 500, and
     * then this login stops asking and callers read through orrery.
     */
    private suspend fun scryFile(path: String): String? {
        if (!scryable) return null
        val resp = try {
            owner.get(base + SCRY_ROOT + path)
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            throw OrreryError.Unreachable(t)
        }
        throwIfProxied(resp)
        if (resp.status.value == NOT_FOUND || resp.status.value == SCRY_FAILED) {
            scryable = false
            return null
        }
        val text = reading { resp.bodyAsText() }
        if (!resp.status.isSuccess()) throw OrreryError.Refused(resp.status.value, reasonOf(text))
        return text
    }

    /**
     * Where the owner is, to the metre, for the ship's leave alerts
     * (orrery 69): one record the ship overwrites, never an observation.
     * See [positionBody] for the wire.
     */
    suspend fun postPosition(token: String, fix: LocationFix) {
        val zone = TimeZone.currentSystemDefault().id
        request(bare, HttpMethod.Post, "/api/position", positionBody(fix, zone)) {
            header(HttpHeaders.Authorization, "Bearer $token")
        }
    }

    /**
     * One local day of health from the phone (orrery 74), under the key;
     * a later post of the same day replaces it. See [healthBody].
     */
    suspend fun postHealth(token: String, body: String) {
        request(bare, HttpMethod.Post, "/api/health", body) { header(HttpHeaders.Authorization, "Bearer $token") }
    }

    /**
     * One observe batch under the key, or with no [token] as the owner:
     * a row that names its `by` keeps it then, and one with no `at` is
     * dated by the ship's own clock. Per-item answers, in order.
     */
    suspend fun observe(batch: JsonObject, token: String?): ObserveAnswer {
        val text = if (token != null) {
            request(bare, HttpMethod.Post, "/api/observe", batch.toString()) { header(HttpHeaders.Authorization, "Bearer $token") }
        } else {
            request(owner, HttpMethod.Post, "/api/observe", batch.toString())
        }
        val o = reading { Json.parseToJsonElement(text).jsonObject }
        fun items(k: String) = o[k]?.jsonArray.orEmpty().map { e ->
            val i = e.jsonObject
            ItemAnswer(
                id = i["id"]?.jsonPrimitive?.content,
                ok = i["ok"]?.jsonPrimitive?.booleanOrNull ?: false,
                existing = i["existing"]?.jsonPrimitive?.booleanOrNull ?: false,
                error = i["error"]?.jsonPrimitive?.content,
            )
        }
        return ObserveAnswer(bodies = items("bodies"), observations = items("observations"))
    }

    private suspend fun request(
        client: HttpClient,
        method: HttpMethod,
        path: String,
        body: String? = null,
        /** Longer than the usual, for a route that waits on a model call. */
        timeoutMs: Long? = null,
        extra: HttpRequestBuilder.() -> Unit = {},
    ): String {
        val resp = send(client, path) {
            this.method = method
            if (body != null) {
                contentType(ContentType.Application.Json)
                setBody(body)
            }
            timeoutMs?.let {
                timeout {
                    requestTimeoutMillis = it
                    socketTimeoutMillis = it
                }
            }
            extra()
        }
        val text = reading { resp.bodyAsText() }
        if (!resp.status.isSuccess()) throw OrreryError.Refused(resp.status.value, reasonOf(text))
        return text
    }

    /**
     * Anything that stops a request arriving is [OrreryError.Unreachable],
     * and so is the web server in front of the ship answering for it.
     */
    private suspend fun send(client: HttpClient, path: String, build: HttpRequestBuilder.() -> Unit): HttpResponse {
        val resp = try {
            client.request(root + path, build)
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            throw OrreryError.Unreachable(t)
        }
        throwIfProxied(resp)
        return resp
    }

    private suspend fun throwIfProxied(resp: HttpResponse) {
        proxyAnswered(resp)?.let { throw OrreryError.Unreachable(it) }
    }

    private inline fun <T> reading(block: () -> T): T = try {
        block()
    } catch (c: CancellationException) {
        throw c
    } catch (t: Throwable) {
        throw OrreryError.Garbled(t)
    }

    private fun reasonOf(text: String): String =
        runCatching {
            val o = Json.parseToJsonElement(text).jsonObject
            // A refusal carries the same words under both names, and
            // the note is the one written for the owner to read.
            o["note"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: o["error"]?.jsonPrimitive?.contentOrNull
        }.getOrNull()
            ?: io.nisfeb.talon.mail.bodyAsReason(text, 160)

    companion object {
        /**
         * A refinement is a model call on the ship, and the route waits
         * for the writer to land the revision before it reads the
         * action back: about ten seconds, says rule 17, so the wait
         * here is not the one every other route gets.
         */
        private const val refineTimeout = 45_000L
        /** The ship gives an instruction's model call two minutes. */
        private const val instructTimeout = 150_000L

        /** A settle's reads and first pause: 200 ms doubling, about six seconds in all. */
        const val SETTLE_READS = 6
        const val SETTLE_FIRST_MS = 200L

        /**
         * The ship answers a write before its writer applies it (write-then),
         * so a read straight after can still see things as they were. This
         * asks [seen] until it says yes, pausing longer each time, for about
         * six seconds; a read that fails counts as not seen. It never throws,
         * since whatever calls it has already changed something. The one
         * loop every read-back of a write goes through.
         */
        suspend fun settle(seen: suspend () -> Boolean): Boolean {
            var pause = SETTLE_FIRST_MS
            repeat(SETTLE_READS) { n ->
                if (n > 0) {
                    kotlinx.coroutines.delay(pause)
                    pause *= 2
                }
                if (runCatching { seen() }.getOrDefault(false)) return true
            }
            return false
        }

        /**
         * The settings documents the owner may read and write through
         * [settingsDoc]. An allow-list because the name is part of a
         * URL and a model sometimes chooses it: anything outside this
         * set is a mistake, and `../` is not a document.
         */
        val SETTINGS = setOf("generator", "telegram", "schema", "policy", "chat", "mail", "preferences", "read/settings")

        /** Read and never written: what the chat reader may pick from, each reader's last pass, and all of them at once. */
        val LISTS = setOf("chat/dms", "chat/channels", "chat/last", "mail/last", "telegram/last", "read/last", "settings")

        /**
         * The documents that register themselves with an outside
         * service, and the route that does it: POST registers, GET
         * reads what the service holds. Today only the Telegram
         * webhook.
         */
        val REGISTRATIONS = mapOf("telegram" to "/api/telegram/webhook")

        const val APP_PATH = "/apps/orrery"
        /** Orrery's data directory as grubbery's shell installs it, under eyre's scry of grubbery's files. */
        const val SCRY_ROOT = "/~/scry/grubbery/peek/file/apps/shell/desks/orrery.desk/desk/data/orrery.orrery_app"
        private const val SCRY_FAILED = 500
        private const val NOT_FOUND = 404
        private const val FORBIDDEN = 403
        // activity is in this list because a recurring event is one:
        // a key without it cannot see an activity, so it would resolve
        // nothing and make the situation twin all over again.
        val KINDS = listOf("person", "place", "thing", "situation", "org", "activity", "note")
        val ACTIONS = listOf("task", "note", "message", "calendar", "home")
    }
}

enum class OrreryAvailability {
    /** Not probed yet this session. */
    UNKNOWN,
    /** Orrery answered. */
    PRESENT,
    /** Nothing at its path: orrery is not installed, or Grubbery is not. */
    MISSING,
    /** The ship refused the cookie. */
    SIGNED_OUT,
}

/**
 * Whether the menu offers the Orrery section: switched on, and not known
 * to be missing. Still being looked for counts as there: the menu hid it
 * until the ship first answered, which on a busy ship was a while after
 * launch.
 */
fun orreryOffered(switchedOn: Boolean, availability: OrreryAvailability): Boolean =
    switchedOn && availability != OrreryAvailability.MISSING && availability != OrreryAvailability.SIGNED_OUT

data class MintedKey(val id: String, val token: String)

/** A body the ship matched, and how. */
data class ResolvedBody(val id: String, val kind: String, val name: String, val match: String) {
    val isExact: Boolean get() = match == "exact"
}

/** One row of a body's timeline, as far as a client needs to read it. */
data class KnownObs(val id: String, val attr: String, val atMs: Long, val sourceId: String, val status: String, val sourceKind: String = "") {
    val stands: Boolean get() = status != "retracted"
}

/** One of this ship's keys, as the owner lists them. */
data class ClientKey(val id: String, val by: String, val usedMs: Long?)

/** Something the analyst proposed, as the ship holds it. */
data class OrreryAction(
    val id: String,
    val kind: String,
    val title: String,
    val payload: JsonObject,
    val about: List<String>,
    val due: String?,
    val status: String,
    val by: String,
    /** The ship's word on the last move: why it failed, or why the owner said no. */
    val note: String = "",
    /** When it last moved, from its history. */
    val movedMs: Long? = null,
)

/**
 * What a refinement answered: the action as the ship now holds it, the
 * proposals the text asked for beyond it, and what it would not do.
 * A null [action] with a note is a refusal, which changed nothing.
 */
data class Refined(
    val action: OrreryAction?,
    val extras: List<OrreryAction> = emptyList(),
    val note: String = "",
)

data class Instructed(
    val reply: String = "",
    val actions: List<OrreryAction> = emptyList(),
    val note: String = "",
)

data class StateView(
    val rev: Long,
    val bodies: List<KnownBody>,
    val attrs: Map<String, List<String>> = emptyMap(),
    /** What the ship says each attribute means, by kind then attr. */
    val notes: Map<String, Map<String, String>> = emptyMap(),
    /** The schema as the key sees it: the action kinds it may use and their payload shapes. */
    val schema: JsonObject = JsonObject(emptyMap()),
)

/**
 * The ship's own reader of the owner's Tlon chats, as far as the screen
 * needs it, and [sendDms], whether the ship sends approved chat messages
 * (orrery 52), which lives in the same document.
 */
data class ChatReader(val enabled: Boolean, val dms: Set<String>, val channels: Set<String>, val sendDms: Boolean = false)

fun chatReaderOf(o: JsonObject) = ChatReader(
    enabled = o["enabled"]?.jsonPrimitive?.booleanOrNull == true,
    dms = names(o["dms"]).toSet(),
    channels = names(o["channels"]).toSet(),
    sendDms = o["send_dms"]?.jsonPrimitive?.booleanOrNull == true,
)

/**
 * The owner's own words, which every orrery prompt reads (orrery
 * f300be7): how they like things written, and what always or never to
 * do. The ship keeps one [list] and a write of it replaces it whole.
 */
data class OrreryPreferences(val style: String, val list: List<String>) {
    companion object {
        const val STYLE_BYTES = 1000
        const val MAX = 30
        const val ONE_BYTES = 300
    }
}

fun preferencesOf(o: JsonObject) = OrreryPreferences(
    style = o["style"]?.jsonPrimitive?.contentOrNull.orEmpty(),
    list = names(o["preferences"]),
)

/** A reader's last pass (`chat/last`, `mail/last`): when, how much it read and filed, and what it said. */
data class ChatReaderRun(val atMs: Long?, val read: Int, val filed: Int, val notes: List<String>, val modelDown: Boolean)

fun chatReaderRunOf(o: JsonObject) = ChatReaderRun(
    atMs = o["at"]?.jsonPrimitive?.contentOrNull?.let { runCatching { kotlin.time.Instant.parse(it).toEpochMilliseconds() }.getOrNull() },
    read = o["read"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 0,
    filed = o["filed"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 0,
    notes = names(o["notes"]),
    modelDown = o["down"] is JsonObject,
)

data class ItemAnswer(val id: String?, val ok: Boolean, val existing: Boolean, val error: String?)

data class ObserveAnswer(val bodies: List<ItemAnswer>, val observations: List<ItemAnswer>) {
    val refused: List<ItemAnswer> get() = (bodies + observations).filter { !it.ok }
}

/**
 * The web server in front of a ship answering for it: 502 or 503 with no
 * ship behind it (down, restarting), 504 for one too slow to answer.
 * Taken for the ship's refusal, its HTML page was the reason given.
 */
class ProxyAnswered(val status: Int) : Exception("HTTP $status from the web server in front of the ship")

/**
 * A 502 to 504 that is not the app's own JSON, as [ProxyAnswered], else
 * null. The apps send JSON 502s of their own (a vendor or a model that
 * refused), and those stay refusals.
 */
internal suspend fun proxyAnswered(resp: HttpResponse): ProxyAnswered? {
    val s = resp.status.value
    if (s !in 502..504) return null
    val text = io.nisfeb.talon.util.runSuspendCatching { resp.bodyAsText() }.getOrDefault("")
    val json = runCatching { Json.parseToJsonElement(text) is JsonObject }.getOrDefault(false)
    return if (json) null else ProxyAnswered(s)
}

sealed class OrreryError(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class Refused(val status: Int, val reason: String) : OrreryError("HTTP $status: $reason")
    class Unreachable(cause: Throwable) : OrreryError("no answer from your Groundwire node", cause)
    class Garbled(cause: Throwable) : OrreryError("your Groundwire node's answer could not be read", cause)
}

private fun names(a: kotlinx.serialization.json.JsonElement?): List<String> =
    (a as? kotlinx.serialization.json.JsonArray).orEmpty()
        .mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull }

fun schemaKinds(schema: JsonObject): List<String> = (schema["kinds"] as? JsonObject)?.keys?.toList().orEmpty()

fun schemaActions(schema: JsonObject): List<String> = names(schema["actions"])

/** What a reader may propose, rule 14; note and home are the generator's. */
val READER_ACTIONS = listOf("task", "calendar", "message")

/**
 * A payload held to the schema's shape for its kind, rule 14: every
 * `required` key present, a `one of` key holding a listed value, `to`
 * naming a body the ship has, and a time that parses, sent as UTC.
 * The payload as it should be sent, or why it is dropped.
 */
fun checkPayload(payload: JsonObject, shape: JsonObject, known: Set<String>): Pair<JsonObject?, String?> {
    val out = payload.toMutableMap()
    for ((k, spec) in shape) {
        val line = (spec as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull ?: continue
        val said = (payload[k] as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
        if (said.isNullOrEmpty()) {
            if (line.startsWith("required") && payload[k] !is JsonObject) return null to "lacks $k"
            continue
        }
        ONE_OF.find(line)?.let { m ->
            val allowed = m.groupValues[1].split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() }
            if (said.lowercase() !in allowed) return null to "$k is not one of ${allowed.joinToString(", ")}"
            out[k] = kotlinx.serialization.json.JsonPrimitive(said.lowercase())
        }
        if ("ISO 8601" in line) {
            val utc = runCatching { kotlin.time.Instant.parse(said).toString() }.getOrNull()
                ?: said.takeIf { runCatching { kotlinx.datetime.LocalDate.parse(it) }.isSuccess }
                ?: return null to "$k is not a time"
            out[k] = kotlinx.serialization.json.JsonPrimitive(utc)
        }
    }
    val to = (payload["to"] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull?.trim()?.lowercase()
    if (to != null) {
        if (to !in known) return null to "to names no body the ship has: $to"
        out["to"] = kotlinx.serialization.json.JsonPrimitive(to)
    }
    return JsonObject(out) to null
}

private val ONE_OF = Regex("one of ([^;]+)")

/**
 * Whether a key's schema view carries all of the owner's: every kind,
 * every attribute of each (a sensitive one shows only to a key that may
 * write it), and every action kind.
 */
fun scopeCovers(mine: JsonObject?, full: JsonObject): Boolean {
    if (mine == null) return false
    val theirs = (mine["kinds"] as? JsonObject).orEmpty()
    val kindsOk = (full["kinds"] as? JsonObject).orEmpty().all { (kind, spec) ->
        val have = theirs[kind] as? JsonObject ?: return@all false
        names((spec as? JsonObject)?.get("attrs")).all { it in names(have["attrs"]) }
    }
    return kindsOk && schemaActions(full).all { it in schemaActions(mine) }
}

/** The kinds orrery 60's writer carries out once approved, and the payload shape of each, word for word. */
private val V60_PAYLOADS: Map<String, Map<String, String>> = linkedMapOf(
    "correct" to linkedMapOf(
        "subject" to "required: the body id the wrong fact is about",
        "attr" to "required: the attribute, as the state names it",
        "value" to "required: the wrong value as the state shows it, a string, or {\"ref\": \"kind/slug\"}",
        "why" to "optional: the owner's reason, short",
    ),
    "fact" to linkedMapOf(
        "subject" to "required: the body id",
        "attr" to "required: an attribute the schema lists for its kind",
        "value" to "required: a string, a number, true or false, or {\"ref\": \"kind/slug\"}",
    ),
    "merge" to linkedMapOf("from" to "required: the body id folded away", "into" to "required: the body id kept"),
    "preference" to linkedMapOf("text" to "required: the standing rule, in the owner's words, at most 300 bytes"),
)

private val V60_FAMILY = linkedMapOf(
    "spouse" to "their husband, wife or partner, a person body as a ref; written on both of them",
    "children" to "each of their children, a person body as a ref, one row per child; each child gets parents",
    "parents" to "each of their parents, a person body as a ref, one row per parent; each parent gets children",
    "siblings" to "each brother or sister, a person body as a ref, one row per sibling; written on both of them",
)

private const val V60_MESSAGE_TEXT = "required: the message, short, in the owner's own voice"

/**
 * Orrery 60's owner step, word for word (its docs/releasing.md): the four
 * kinds the writer carries out and their shapes, the family attributes
 * and their notes, `multi`, and the message note without its prose rules.
 * [schema] with the step made, and a line for the owner per change; no
 * lines where the schema has it all. Nothing else in it moves.
 */
fun withVersion60(schema: JsonObject): Pair<JsonObject, List<String>> {
    fun strings(l: List<String>) = kotlinx.serialization.json.JsonArray(l.map(::JsonPrimitive))
    val out = schema.toMutableMap()
    val lines = mutableListOf<String>()

    val actions = names(schema["actions"])
    val payloads = (schema["payloads"] as? JsonObject).orEmpty().toMutableMap()
    val kinds = V60_PAYLOADS.keys.filter { it !in actions || it !in payloads }
    if (kinds.isNotEmpty()) {
        out["actions"] = strings(actions + V60_PAYLOADS.keys.filter { it !in actions })
        V60_PAYLOADS.forEach { (k, shape) -> if (k !in payloads) payloads[k] = JsonObject(shape.mapValues { JsonPrimitive(it.value) }) }
        lines += "Orrery may propose: ${kinds.joinToString(", ")}."
    }
    (payloads["message"] as? JsonObject)?.takeIf { (it["text"] as? JsonPrimitive)?.contentOrNull != V60_MESSAGE_TEXT }?.let { m ->
        payloads["message"] = JsonObject(m + ("text" to JsonPrimitive(V60_MESSAGE_TEXT)))
        lines += "A message's note drops its rules on how to write; put any you want in your style."
    }
    if (payloads != (schema["payloads"] as? JsonObject).orEmpty()) out["payloads"] = JsonObject(payloads)

    val person = (schema["kinds"] as? JsonObject)?.get("person") as? JsonObject
    val multi = names(schema["multi"])
    val family = mutableSetOf<String>()
    if (person != null) {
        val attrs = names(person["attrs"])
        val notes = (person["notes"] as? JsonObject).orEmpty()
        val newAttrs = V60_FAMILY.keys.filter { it !in attrs }
        val newNotes = V60_FAMILY.filterKeys { it !in notes }
        if (newAttrs.isNotEmpty() || newNotes.isNotEmpty()) {
            val p = JsonObject(person + ("attrs" to strings(attrs + newAttrs)) + ("notes" to JsonObject(notes + newNotes.mapValues { JsonPrimitive(it.value) })))
            out["kinds"] = JsonObject((schema["kinds"] as JsonObject) + ("person" to p))
            family += newAttrs + newNotes.keys
        }
    }
    val newMulti = listOf("children", "parents", "siblings").filter { it !in multi }
    if (newMulti.isNotEmpty()) {
        out["multi"] = strings(multi + newMulti)
        family += newMulti
    }
    if (family.isNotEmpty()) lines += "People may have: ${V60_FAMILY.keys.filter { it in family }.joinToString(", ")}."
    return JsonObject(out) to lines
}

/** [s] cut to at most [max] bytes of UTF-8, never inside a character: the ship counts bytes. */
fun clipBytes(s: String, max: Int): String {
    if (s.encodeToByteArray().size <= max) return s
    var end = s.length
    while (end > 0 && s.substring(0, end).encodeToByteArray().size > max) end--
    // Never leave half of a surrogate pair.
    if (end > 0 && s[end - 1].isHighSurrogate()) end--
    return s.substring(0, end)
}

/** What the ship's generator last did, as much of it as a line needs. */
/** The on-ship generator's settings, as far as Talon shows them. */
data class GeneratorSettings(val enabled: Boolean, val url: String?, val model: String?, val keySet: Boolean)

fun generatorSettingsOf(o: JsonObject) = GeneratorSettings(
    enabled = o["enabled"]?.jsonPrimitive?.booleanOrNull == true,
    url = o["url"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() },
    model = o["model"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() },
    // Said as a flag, or as the key's last four characters.
    keySet = o["api_key_set"]?.jsonPrimitive?.booleanOrNull == true || !o["api_key"]?.jsonPrimitive?.contentOrNull.isNullOrBlank(),
)

/**
 * A daily brief as the ship keeps it in brief-last.json: [day] is
 * "YYYY-MM-DD" on the owner's clock, [tags] maps "A1" to an action id.
 */
data class Brief(val day: String, val at: String?, val sent: Boolean, val tags: Map<String, String>, val text: String)

/** [o] as a [Brief]; null for the empty record of a ship that has sent none. */
internal fun briefOf(o: JsonObject): Brief? {
    fun str(k: String) = (o[k] as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.content
    val text = str("text")?.takeIf { it.isNotBlank() } ?: return null
    return Brief(
        day = str("day").orEmpty(),
        at = str("at"),
        sent = (o["sent"] as? kotlinx.serialization.json.JsonPrimitive)?.booleanOrNull == true,
        tags = (o["tags"] as? JsonObject).orEmpty().mapNotNull { (k, v) -> (v as? kotlinx.serialization.json.JsonPrimitive)?.content?.let { k to it } }.toMap(),
        text = text,
    )
}

data class GeneratorRun(
    val atMs: Long?,
    val filed: Int?,
    val dropped: Int?,
    val skipped: Boolean,
    val notes: List<String>,
    val costUsd: Double?,
    val error: String?,
    val callsToday: Int?,
)

/** The ship's `generator-last` document, read loosely: a pass that only called writes less. */
fun generatorRunOf(o: JsonObject): GeneratorRun {
    fun str(k: String) = (o[k] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() && it != "null" }
    fun int(k: String) = str(k)?.toDoubleOrNull()?.toInt()
    val at = (str("at") ?: str("called"))?.let { runCatching { kotlin.time.Instant.parse(it).toEpochMilliseconds() }.getOrNull() }
    val usage = o["usage"] as? JsonObject
    return GeneratorRun(
        atMs = at,
        filed = int("filed"),
        dropped = int("dropped"),
        skipped = str("skipped") == "true",
        notes = (o["notes"] as? kotlinx.serialization.json.JsonArray).orEmpty().mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull },
        costUsd = (usage?.get("cost") as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull?.toDoubleOrNull(),
        error = str("error"),
        callsToday = int("calls_today"),
    )
}

/** One line for the top of Actions: when, what it did, what it cost, and what stopped it. */
fun generatorLine(r: GeneratorRun, nowMs: Long, zone: kotlinx.datetime.TimeZone): String {
    val parts = mutableListOf<String>()
    r.atMs?.let { at ->
        val day = kotlin.time.Instant.fromEpochMilliseconds(at).toLocalDateTime(zone).date
        val today = kotlin.time.Instant.fromEpochMilliseconds(nowMs).toLocalDateTime(zone).date
        val clock = OrreryText.clock(at, zone)
        parts += if (day == today) "ran $clock" else "ran ${day.day} ${day.month.name.lowercase().replaceFirstChar { it.uppercase() }.take(3)} $clock"
    }
    when {
        r.error != null -> parts += "failed: ${r.error.take(80)}"
        r.skipped -> {
            val held = r.notes.firstOrNull { "held by the limits" in it }
            val until = held?.substringAfter(" until ", "")?.trim()
                ?.let { runCatching { kotlin.time.Instant.parse(it).toEpochMilliseconds() }.getOrNull() }
            parts += when {
                until != null -> "held by the limits until ${OrreryText.clock(until, zone)}"
                held != null -> "held by the limits"
                else -> "nothing new to ask about"
            }
        }
        else -> {
            r.filed?.let { parts += "filed $it" }
            r.dropped?.takeIf { it > 0 }?.let { parts += "dropped $it" }
        }
    }
    r.costUsd?.let { parts += "$" + (kotlin.math.round(it * 1000) / 1000).toString() }
    r.callsToday?.let { parts += if (it == 1) "1 call today" else "$it calls today" }
    return "Generator: " + parts.joinToString(", ").ifEmpty { "no run yet" }
}

/** One action as the ship gives it, or null where it gives no id or kind. */
internal fun orreryActionOf(a: JsonObject): OrreryAction? = OrreryAction(
    id = a["id"]?.jsonPrimitive?.contentOrNull ?: return null,
    kind = a["kind"]?.jsonPrimitive?.contentOrNull ?: return null,
    title = a["title"]?.jsonPrimitive?.contentOrNull ?: "",
    payload = a["payload"] as? JsonObject ?: JsonObject(emptyMap()),
    about = a["about"]?.jsonArray.orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull },
    due = (a["due"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() && it != "null" },
    status = (a["status"] as? JsonPrimitive)?.contentOrNull ?: "proposed",
    by = (a["by"] as? JsonPrimitive)?.contentOrNull ?: "",
    note = (a["note"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
    movedMs = ((a["history"] as? kotlinx.serialization.json.JsonArray)?.lastOrNull() as? JsonObject)
        ?.get("at")?.let { (it as? JsonPrimitive)?.contentOrNull }
        ?.let { runCatching { kotlin.time.Instant.parse(it).toEpochMilliseconds() }.getOrNull() },
)

// ── Orrery v157: prep dossiers, radar, server-side search, proactive pause ──

/** One participant in a pre-meeting prep dossier (orrery 157). */
data class PrepParticipant(
    val id: String,
    val name: String,
    val kind: String,
    val relationship: String = "",
    val status: String = "",
    val employer: String = "",
)

/** One `waiting_on_them` entry in a prep dossier: value may be text or a body ref. */
data class PrepWaiting(
    val subject: String,
    val value: String,
    val ref: String? = null,
    val since: String? = null,
)

/** Compact action or `needs` entry in a prep dossier (`owe_them[]` or `open_actions[]`). */
data class CompactAction(
    val id: String?,
    val kind: String,
    val title: String,
    val status: String? = null,
    val due: String? = null,
)

/** Pre-meeting dossier from `GET /api/body/<kind>/<slug>/prep` (orrery 157). */
data class PrepDossier(
    val id: String,
    val name: String,
    val starts: String? = null,
    val ends: String? = null,
    val location: String? = null,
    val participants: List<PrepParticipant> = emptyList(),
    val oweThem: List<CompactAction> = emptyList(),
    val waitingOnThem: List<PrepWaiting> = emptyList(),
    val openActions: List<CompactAction> = emptyList(),
) {
    val isEmpty: Boolean get() = participants.isEmpty() && oweThem.isEmpty() && waitingOnThem.isEmpty() && openActions.isEmpty()
}

private fun refOrText(el: kotlinx.serialization.json.JsonElement?): Pair<String, String?> = when (el) {
    is JsonPrimitive -> (el.contentOrNull?.takeUnless { it == "null" }.orEmpty()) to null
    is JsonObject -> {
        val ref = (el["ref"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
        if (ref != null) ref to ref else el.toString() to null
    }
    else -> "" to null
}

fun prepDossierOf(o: JsonObject): PrepDossier? {
    fun str(obj: JsonObject, k: String) = (obj[k] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() && it != "null" }
    val id = str(o, "id") ?: return null
    val name = str(o, "name") ?: id.substringAfter('/')
    val participants = (o["participants"] as? kotlinx.serialization.json.JsonArray).orEmpty().mapNotNull { el ->
        val p = el as? JsonObject ?: return@mapNotNull null
        val pid = str(p, "id") ?: return@mapNotNull null
        PrepParticipant(
            id = pid,
            name = str(p, "name") ?: pid.substringAfter('/'),
            kind = str(p, "kind") ?: pid.substringBefore('/'),
            relationship = str(p, "relationship").orEmpty(),
            status = str(p, "status").orEmpty(),
            employer = str(p, "employer").orEmpty(),
        )
    }
    fun compactList(key: String) = (o[key] as? kotlinx.serialization.json.JsonArray).orEmpty().mapNotNull { el ->
        val a = el as? JsonObject ?: return@mapNotNull null
        val title = str(a, "title") ?: return@mapNotNull null
        CompactAction(
            id = str(a, "id"),
            kind = str(a, "kind").orEmpty(),
            title = title,
            status = str(a, "status"),
            due = str(a, "due"),
        )
    }
    val waiting = (o["waiting_on_them"] as? kotlinx.serialization.json.JsonArray).orEmpty().mapNotNull { el ->
        val w = el as? JsonObject ?: return@mapNotNull null
        val (text, ref) = refOrText(w["value"])
        if (text.isBlank()) return@mapNotNull null
        PrepWaiting(
            subject = str(w, "subject") ?: id,
            value = text,
            ref = ref,
            since = str(w, "since"),
        )
    }
    val (locText, _) = refOrText(o["location"])
    return PrepDossier(
        id = id,
        name = name,
        starts = str(o, "starts"),
        ends = str(o, "ends"),
        location = locText.takeIf { it.isNotBlank() },
        participants = participants,
        oweThem = compactList("owe_them"),
        waitingOnThem = waiting,
        openActions = compactList("open_actions"),
    )
}

/** Stale waiting-on commitment from `GET /api/radar` (orrery 157). */
data class RadarWaiting(val id: String, val name: String, val waitingOn: String, val since: String?, val daysThreshold: Int = 7)

/** Quiet open situation with no activity for 14+ days from `GET /api/radar` (orrery 157). */
data class RadarSituation(val id: String, val name: String, val lastActivity: String?)

/** Approved task untouched for 7+ days from `GET /api/radar` (orrery 157). */
data class RadarTask(val id: String, val title: String, val lastChange: String?, val due: String?)

/** Upcoming org/thing renewal within 14 days from `GET /api/radar` (orrery 157). */
data class RadarRenewal(
    val id: String,
    val name: String,
    val kind: String,
    val renewsOn: String,
    val amount: String = "",
    val cadence: String = "",
)

/** Radar payload from `GET /api/radar` (orrery 157). */
data class OrreryRadar(
    val staleWaiting: List<RadarWaiting> = emptyList(),
    val staleSituations: List<RadarSituation> = emptyList(),
    val staleTasks: List<RadarTask> = emptyList(),
    val upcomingRenewals: List<RadarRenewal> = emptyList(),
) {
    val totalCount: Int get() = staleWaiting.size + staleSituations.size + staleTasks.size + upcomingRenewals.size
    val isEmpty: Boolean get() = totalCount == 0
}

fun radarOf(o: JsonObject): OrreryRadar {
    fun str(obj: JsonObject, k: String) = (obj[k] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() && it != "null" }
    fun arr(k: String) = (o[k] as? kotlinx.serialization.json.JsonArray).orEmpty().mapNotNull { it as? JsonObject }
    return OrreryRadar(
        staleWaiting = arr("stale_waiting").mapNotNull { w ->
            val id = str(w, "id") ?: return@mapNotNull null
            RadarWaiting(
                id = id,
                name = str(w, "name") ?: id.substringAfter('/'),
                waitingOn = str(w, "waiting_on").orEmpty(),
                since = str(w, "since"),
                daysThreshold = str(w, "days_threshold")?.toIntOrNull() ?: 7,
            )
        },
        staleSituations = arr("stale_situations").mapNotNull { s ->
            val id = str(s, "id") ?: return@mapNotNull null
            RadarSituation(
                id = id,
                name = str(s, "name") ?: id.substringAfter('/'),
                lastActivity = str(s, "last_activity"),
            )
        },
        staleTasks = arr("stale_tasks").mapNotNull { t ->
            val id = str(t, "id") ?: return@mapNotNull null
            RadarTask(
                id = id,
                title = str(t, "title") ?: id,
                lastChange = str(t, "last_change"),
                due = str(t, "due"),
            )
        },
        upcomingRenewals = arr("upcoming_renewals").mapNotNull { r ->
            val id = str(r, "id") ?: return@mapNotNull null
            RadarRenewal(
                id = id,
                name = str(r, "name") ?: id.substringAfter('/'),
                kind = str(r, "kind") ?: id.substringBefore('/'),
                renewsOn = str(r, "renews_on").orEmpty(),
                amount = str(r, "amount").orEmpty(),
                cadence = str(r, "cadence").orEmpty(),
            )
        },
    )
}

/** One body hit from `GET /api/query` with the fields where tokens matched (orrery 157). */
data class OrreryQueryBody(val item: OrreryItem, val matchIn: List<String> = emptyList())

/** Full-text search response from `GET /api/query` (orrery 157). */
data class OrreryQueryResult(
    val query: String,
    val totalBodies: Int,
    val totalActions: Int,
    val bodies: List<OrreryQueryBody>,
    val actions: List<OrreryAction>,
) {
    val isEmpty: Boolean get() = bodies.isEmpty() && actions.isEmpty()
}

fun queryResultOf(o: JsonObject): OrreryQueryResult {
    val bodies = (o["bodies"] as? kotlinx.serialization.json.JsonArray).orEmpty().mapNotNull { el ->
        val b = el as? JsonObject ?: return@mapNotNull null
        val item = orreryItemOf(b) ?: return@mapNotNull null
        OrreryQueryBody(item = item, matchIn = names(b["match_in"]))
    }
    val actions = (o["actions"] as? kotlinx.serialization.json.JsonArray).orEmpty().mapNotNull { el ->
        (el as? JsonObject)?.let(::orreryActionOf)
    }
    return OrreryQueryResult(
        query = (o["query"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
        totalBodies = (o["total_bodies"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: bodies.size,
        totalActions = (o["total_actions"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: actions.size,
        bodies = bodies,
        actions = actions,
    )
}

/**
 * Proactive pause state from `GET /api/rhythm` or `POST /api/pause` (orrery 157).
 * Mirrors orrery.hoon `+is-paused`: paused indefinitely (`paused == true`), or paused until
 * `paused_until > now`. Passive readers remain active while paused.
 */
data class PauseState(val paused: Boolean, val pausedUntil: String? = null) {
    val pausedUntilMs: Long? get() = pausedUntil?.let { io.nisfeb.talon.ui.parseIsoUtc(it) }
    fun isActiveAt(nowMs: Long): Boolean {
        if (paused) return true
        val until = pausedUntilMs ?: return false
        return until > nowMs
    }
}

fun pauseStateOf(o: JsonObject): PauseState = PauseState(
    paused = (o["paused"] as? JsonPrimitive)?.booleanOrNull == true,
    pausedUntil = (o["paused_until"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() && it != "null" },
)
