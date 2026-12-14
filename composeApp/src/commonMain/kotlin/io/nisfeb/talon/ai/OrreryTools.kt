package io.nisfeb.talon.ai

import io.nisfeb.talon.orrery.ObserveAnswer
import io.nisfeb.talon.orrery.OrreryAction
import io.nisfeb.talon.orrery.OrreryApi
import io.nisfeb.talon.orrery.OrreryError
import io.nisfeb.talon.orrery.OrreryPreferences
import io.nisfeb.talon.orrery.OrreryRepo
import io.nisfeb.talon.orrery.MARKS_VERSION
import io.nisfeb.talon.orrery.answerShown
import io.nisfeb.talon.orrery.dependsOn
import io.nisfeb.talon.orrery.high
import io.nisfeb.talon.orrery.isWaiting
import io.nisfeb.talon.orrery.markable
import io.nisfeb.talon.urbit.asText
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/**
 * Orrery, as something the owner can talk to.
 *
 * Deliberately general. Orrery's own routes are a handful of documents
 * and one fact-writing route, so these tools are that shape and know
 * nothing about what any one document is for: setting up the Telegram
 * reader is writing `telegram`, and this file has never heard of
 * Telegram. A setting orrery grows next month needs nothing here.
 *
 * The long rules are not in the system prompt. A general question
 * about Urbit should not pay for them, so they sit behind
 * [orreryGuide] and arrive only once somebody is actually doing this.
 */

/** What the model is told before it writes anything to orrery. */
internal const val ORRERY_GUIDE = """
Orrery is the owner's own model of their life, kept on their ship. It
holds bodies (person/, place/, activity/, situation/, thing/, org/,
note/) and facts about them. You are talking to it as the owner.

Before you write:

- Ask the ship what it knows. orrery_find resolves a name to a body id;
  a hit IS the thing, so never create a second body for a name that
  already resolves. orrery_read with no body gives the brief view,
  whole: every body, the open situations and actions, and the schema:
  which kinds exist and which attributes each kind takes. Read it once,
  then ask for the few bodies you need more of.
- Write all the facts of a task in one orrery_observe (up to 50 bodies
  and 200 observations), not one call per fact: each call costs the
  ship seconds before any work. When the owner asked for the entries,
  write them in this turn; one confirmation covers the turn.
- An event, appointment or visit goes on the calendar with
  create_event, and only there. Orrery reads the calendar itself and
  makes the situation from it. Telling orrery the same event as well
  (orrery_instruct, orrery_file_text, or a situation with `starts`)
  makes it place a second copy on the calendar. Facts about the
  people in it, such as who they are and what they do, are still
  orrery_observe.
- Orrery's calendar reader counts as taking part everyone it knows who
  is named in an event's title or note. So an event's note is about
  the event alone: "before you leave for Magnus's gymnastics" put
  Magnus at Linus's woodwork. When the owner takes part (supervises,
  drives, attends), the title names them by the name orrery holds for
  person/me, such as "Jackson supervises Linus nailing wood": "me" and
  "I" count for nobody, and a title naming only someone else leaves
  the owner out.
- Who drops off and who picks up for an activity are facts on the
  activity, written with orrery_observe, not told as an instruction:
  attributes drop-off and pick-up, one row per leg, each value
  {"ref": "person/…", "days": ["wednesday"]}. A row without days covers
  the activity's other days. The owner is person/me.
- Someone or something orrery_find does not find is created in the
  same orrery_observe as the facts about it, in `bodies`. A value that
  names a body is {"ref": "person/alice"}, not the id as text.
- What the owner says about a person is facts on that person, in the
  same orrery_observe that creates or finds them, with the person's
  own attributes only: phone, email, employer, and relationship, which
  also takes their trade as the owner puts it ("carpenter", "our
  electrician"). An address is no person's: it goes on a place body
  (place/…, attribute address) when it is a place the owner goes,
  found or made, and otherwise stays in the event's note. An event's
  note may keep its copy of the rest, but held only there, orrery
  cannot answer "what is the carpenter's number" or find him again.
- Two bodies for one name (activity/ballet and an old
  activity/rose-ballet): take the one with a current `next` or an open
  situation. When neither or both have one, ask the owner which.
- Every write to orrery reads the record back and answers, for each
  change, Confirmed or Not confirmed with what the record still shows.
  A change is done only once it is Confirmed. Tell the owner which of
  their changes are confirmed and which are not, and never say a change
  is made that the record does not show. A refused row, or an
  instruction orrery filed as a preference, did not land.
- A fact is one subject, one attribute, one value. `at` is when the
  thing happened or will happen, not when you are writing it. A row
  dated ahead of now counts only from its time.
- A schedule is not a fact about the past. An activity's `next` and a
  situation's `starts` are the plan; `started` and `ended` are written
  only once they have.
- A status is a circumstance, not a feeling. "on jury duty" is a
  status; "fed up" is not, and does not go on one.
- An activity's `status` is the whole series: `active`, or `cancelled`
  only where the owner says the series itself is over. One meeting
  being called off is not that and has no field yet.
- health and income are kept from most keys. If the ship refuses one,
  that is its answer, not a problem to work around.
- Something the owner hands you to keep (a list of todos for an event
  with its details, notes, a pasted page) goes to orrery_file_text
  whole, not fact by fact: the ship's reader files it and proposes the
  actions it implies for the owner to approve.
- A standing rule from the owner ("never propose calls before 9",
  "write briefly") is a preference: orrery_set_preferences. Every
  prompt on the ship reads them.
- A value orrery holds that should change or go (the plan changed, or
  it is wrong) is orrery_set, once orrery_read of the body shows the
  attribute: it files the owner's new value as of now, or takes the
  value off, and reads it back. wrong true when the old value was never
  true; the ship then refuses it from anyone. Do not chain
  orrery_observe and orrery_correct for this. A value that is wrong
  with nothing to put in its place is orrery_correct. Anything looser
  ("Sam and Samuel are one person", "she moved to Lisbon", "Andrea was
  not in Barcelona" before you know which body) is orrery_instruct with
  the owner's words: the ship's model works out the change and files it
  for the owner to approve.
- What orrery took from the calendar is the calendar's. An event's
  time (starts, ends, next) changes with update_event alone, and orrery
  takes the new time from the calendar itself. Its place or its people
  change with update_event, then orrery_set with calendar true, since
  orrery does not read a one-off event's new place or people again.
- leave-by is the ship's: it works it out from the start, the place and
  the drive with traffic, and writes it again as they move, so it is
  never set. orrery_read of the body says under leave_by_basis what it
  was worked out from, where the ship says; where it says the record
  does not keep that, tell the owner so rather than a guess.
- What orrery has waiting for the owner is orrery_actions. orrery_answer
  approves one, or dismisses it, which is how a proposal is rejected.
- An open action whose due costs what cannot be had back once missed (a
  check-in, a filing) is marked high with orrery_mark. Once a high one is
  past its due the ship pushes the owner every 15 minutes until it is
  done, dismissed, unmarked or snoozed; orrery_mark snoozes it too.

Settings live in documents, read and written whole by name:

- `generator`: the on-ship model. Its OpenRouter key is what every
  other on-ship reader borrows, so a blank key means the ship reads
  nothing, whatever else is switched on.
- `telegram`: the Telegram reader. Its token comes from BotFather, its
  secret is the owner's own invention and must be 16 bytes or longer,
  and `public_url` is the ship's base HTTPS address as the internet
  reaches it, with no path, because Telegram pushes to it. `enabled`
  must be true, or the ship drops every update it is sent. It reads a
  message only from a chat id listed in `chats` and a sender whose
  Telegram user id is in `people` (mapped to a body id); anything else
  is dropped. Once token, secret and public_url are set,
  orrery_register telegram: the ship asks Telegram to push updates to
  it and reads back what Telegram holds. A 200 is not delivery: report
  the url held, pending_update_count and last_error_message. A
  last_error_message naming TLS or DNS means the public URL is not
  reachable from the internet, which is the owner's to fix. To learn
  the ids for `chats` and `people`, have the owner message the bot,
  then read orrery_settings telegram/last: its `chat` and `from` are
  the last update's ids, and `outcome` says why it was dropped.
- `chat`: the ship's own reader of the owner's Tlon chats. `enabled`,
  `dms` (whom strings: a ~ship, or a group DM id like 0v4.abcde),
  `channels` (nests like chat/~host/general), `people` (a ship to a
  body id, needed only for a person with no body carrying that ship),
  `read_own`, `poll_minutes`, `backfill_hours`, `gate` and `escalate`
  (0 to 100), `max_daily_messages` and `model`. A list you give
  replaces the list whole. `poll_minutes` is 1 to 1440 and
  `backfill_hours` at most 720; the ship clamps what is outside. What
  the ship holds to pick from is orrery_settings chat/dms and
  chat/channels, each item an id and a name: pick by the name, since
  many channel ids are random strings, and by the id where the name is
  blank.
  Its last pass is orrery_settings chat/last. It borrows the
  generator's key, so that is set first. It reads only the DMs and
  channels listed, and only from people it knows by ship (a person
  body with its ship, or one in `people`). It is the only reader of
  the owner's chats: the app reads none itself. The app goes on reading
  calls and mail. The calendar's events the ship also writes itself.
- `schema`, `policy`: what bodies may carry, and what the ship does
  with what it is told.

A fresh setup goes: the generator's key; `telegram`'s token, secret,
public_url and enabled true, then orrery_register telegram, then its
`chats` and `people` from telegram/last once the owner has messaged
the bot; then `chat` with the DMs and channels the owner picked and
enabled true.

Writing `generator`, `telegram` or `chat` merges: a field you leave
out keeps its value, a field you send as null is cleared so the ship's
default stands, and a credential you leave blank ("") keeps the stored
one. `schema` and `policy` are replaced whole: read the document,
change it, and send all of it, or what you left out is gone. The ship
answers a write with the document as stored, once the write has landed
or it has stopped waiting: check your change is in it. Credentials
come back masked, never as themselves, so you cannot show the owner a
token they have already set, and you should not ask them to repeat one
to confirm it.
"""

/**
 * What the tools need of orrery, which is less than orrery is.
 *
 * Here so the tools can be held to their own behaviour — a document
 * name refused, a malformed batch refused, the ship's answer read
 * back — without a ship, a database and a key to do it with.
 */
interface OrreryTap {
    /** Where this install reaches the owner's ship; each owner's is their own. */
    val shipUrl: String? get() = null
    suspend fun find(q: String): Result<List<Pair<String, String>>>
    suspend fun state(): Result<String>
    suspend fun body(id: String): Result<String>
    /** One body as the ship shows it, whole: each attribute's winner with where it came from, and the timeline. */
    suspend fun view(id: String): Result<JsonObject>
    /** A batch filed under the key, or [asOwner] as the owner's own word and dated by the ship; its answer per item. */
    suspend fun observe(batch: JsonObject, asOwner: Boolean = false): Result<ObserveAnswer>
    /** One observation taken back. */
    suspend fun retract(id: String, note: String): Result<Unit>
    /** What waits for the owner, read from the ship now. */
    suspend fun actions(): Result<List<OrreryAction>>
    /** The owner's word on one action: approved or dismissed, with why. */
    suspend fun transition(id: String, status: String, note: String): Result<Unit>
    suspend fun settings(name: String): Result<String>
    suspend fun configure(name: String, body: JsonObject): Result<String>
    suspend fun register(name: String): Result<String>
    suspend fun registration(name: String): Result<String>
    /** The owner's style and standing preferences, as the ship holds them now. */
    suspend fun preferences(): Result<OrreryPreferences>
    /** Style set where given ("" clears it); [add] put on and [remove] taken off the list as the ship holds it now. */
    suspend fun changePreferences(add: String?, remove: String?, style: String?): Result<OrreryPreferences>
    /** Text for the ship to read and file; its answer, `{ok, id}` or `{ok, dropped}`. */
    suspend fun hand(text: String, title: String?): Result<JsonObject>
    /** The owner's words for the ship's model to act on; what it filed is proposed, or approved with [apply]. */
    suspend fun instruct(text: String, apply: Boolean): Result<io.nisfeb.talon.orrery.Instructed>
    /** Strike a value as wrong everywhere it is said; the ship's record of it. */
    suspend fun correct(subject: String, attr: String, value: kotlinx.serialization.json.JsonElement, why: String): Result<JsonObject>
    /** An open action marked high or not ([high]), or its late pushes held [snoozeMinutes] (orrery 110). */
    suspend fun mark(id: String, high: Boolean?, snoozeMinutes: Int?): Result<Unit> =
        Result.failure(UnsupportedOperationException("this orrery cannot mark actions"))
    /** Orrery's version on the ship, where it is known. */
    suspend fun version(): Int? = null
    /** Orrery's watches: each flight with what it last found. */
    suspend fun watches(): Result<JsonObject>
}

/** The repo as the tools see it. */
fun OrreryRepo.asTap(): OrreryTap = object : OrreryTap {
    override val shipUrl get() = this@asTap.shipUrl

    override suspend fun find(q: String) =
        resolveBody(q).map { hits -> hits.map { it.id to "kind=${it.kind} name=${it.name} matched=${it.match}" } }

    // The brief view: whole JSON a tenth the size of the full one, so the
    // model reads it whole instead of a view cut mid-string.
    override suspend fun state() = readState(brief = true).map { it.toString() }

    // The leave plan only for a body with a leave-by: a scry, mostly.
    override suspend fun body(id: String) = bodyView(id).map { b ->
        bodyForModel(b, (b["attrs"] as? JsonObject)?.get("leave-by")?.let { leaveBasis(b, travelLast()) })
    }

    override suspend fun view(id: String) = bodyView(id)

    override suspend fun observe(batch: JsonObject, asOwner: Boolean) = observeNow(batch, asOwner)

    override suspend fun retract(id: String, note: String) = this@asTap.retract(id, note)

    override suspend fun actions() = readActions()

    // The repo's own answer, so the Actions page shows it too. The model's
    // word, not the owner's tap: under the key.
    override suspend fun transition(id: String, status: String, note: String) = setAction(id, status, note, asOwner = false)

    override suspend fun settings(name: String) = readSettings(name)

    override suspend fun configure(name: String, body: JsonObject) = writeSettings(name, body)

    override suspend fun register(name: String) = this@asTap.register(name)

    override suspend fun registration(name: String) = readRegistration(name)

    override suspend fun preferences() = runCatching {
        if (!loadPreferences()) error("the ship did not say; an orrery older than preferences has none")
        this@asTap.preferences.value ?: error("the ship did not say")
    }

    override suspend fun changePreferences(add: String?, remove: String?, style: String?) = runCatching {
        if (style != null) setStyle(style).getOrThrow()
        if (add != null || remove != null) {
            this@asTap.changePreferences { list ->
                list.filterNot { it == remove }.let { if (add != null && add !in it) it + add else it }
            }.getOrThrow()
        }
        this@asTap.preferences.value ?: error("the ship did not say what it now holds")
    }

    override suspend fun hand(text: String, title: String?) = this@asTap.hand(text, title)

    override suspend fun instruct(text: String, apply: Boolean) = this@asTap.instruct(text, apply = apply)

    override suspend fun correct(subject: String, attr: String, value: kotlinx.serialization.json.JsonElement, why: String) =
        this@asTap.correct(subject, attr, value, why)

    // The repo's own mark, so every list that shows actions shows it too.
    override suspend fun mark(id: String, high: Boolean?, snoozeMinutes: Int?) = markAction(id, high, snoozeMinutes)

    override suspend fun version() = this@asTap.version.value
    override suspend fun watches() = readWatches()
}

/**
 * [this] with what an instruct not applied leaves waiting put to the
 * owner at once ([DictationFlow.putToOwner]), as the voice card does,
 * and not only under Actions. What orrery_instruct then reads says what
 * they decided; with no word, it waits under Actions as before.
 */
fun OrreryTap.puttingToOwner(
    decide: suspend (reply: String, waiting: List<io.nisfeb.talon.orrery.OrreryAction>) -> Boolean?,
    answer: suspend (id: String, approve: Boolean) -> Unit,
): OrreryTap = object : OrreryTap by this {
    override suspend fun instruct(text: String, apply: Boolean): Result<io.nisfeb.talon.orrery.Instructed> {
        val said = this@puttingToOwner.instruct(text, apply).getOrElse { return Result.failure(it) }
        val waiting = said.actions.filter { it.status == "proposed" }
        if (apply || waiting.isEmpty()) return Result.success(said)
        val ok = try {
            DictationFlow.putToOwner(said.reply.ifBlank { "Orrery took it." }, waiting, decide, answer)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            return Result.success(said.copy(note = (said.note + " The owner answered, but orrery did not take the answer: ${e.message}. It waits under Actions.").trim()))
        }
        if (ok == null) return Result.success(said)
        val now = if (ok) "approved" else "dismissed"
        return Result.success(said.copy(actions = said.actions.map { if (it in waiting) it.copy(status = now) else it }))
    }
}

/** Orrery's tools, where this install is attached to a ship that has it. */
fun orreryTools(repo: OrreryRepo): List<Tool> = orreryTools(repo.asTap())

fun orreryTools(orrery: OrreryTap): List<Tool> = buildList {
    add(Tool(
        spec = ToolSpec(
            "orrery_guide",
            "How orrery works and what its rules are. Call this once before writing facts or settings to orrery; it is short and it says what the other orrery tools expect.",
            toolSchema(required = emptyList()),
        ),
        write = false,
    ) {
        ORRERY_GUIDE.trim() + (orrery.shipUrl?.let { "\n\n" + shipUrlHint(it) } ?: "")
    })

    add(Tool(
        spec = ToolSpec(
            "orrery_find",
            "Ask orrery which body a name means, before writing anything about it. A hit is the thing itself: use its id rather than making a second body.",
            toolSchema("name" to ("string" to "The name as the owner said it."), required = listOf("name")),
        ),
        write = false,
    ) { args ->
        val q = args.str("name") ?: return@Tool "Error: name is required."
        orrery.find(q).fold(
            onSuccess = { hits ->
                if (hits.isEmpty()) "Nothing in orrery matches \"$q\"."
                else hits.take(10).joinToString("\n") { (id, rest) -> "id=$id $rest" }
            },
            onFailure = { "Could not ask orrery: ${it.message}" },
        )
    })

    add(Tool(
        spec = ToolSpec(
            "orrery_read",
            "Read orrery. With no argument, the brief view: every body the key may see as id, kind, name, aliases, current values and the situations it is in; the open situations with what each needs and whose move it is; the open actions; and the attribute names each kind takes. Read it once at the start of a task, then orrery_find and orrery_read with body for the few things you need more of. With body: what orrery now holds for it (under now, each attribute's current value), its situations and actions, its timeline with values, and for a leave-by, under leave_by_basis, what the ship worked it out from or that the record does not say.",
            toolSchema("body" to ("string" to "A body id, e.g. person/alice. Omit for the whole view."), required = emptyList()),
        ),
        write = false,
    ) { args ->
        val id = args.str("body")
        if (id == null) {
            orrery.state().fold(
                onSuccess = { clipJson(it, STATE_CHARS) },
                onFailure = { "Could not read orrery: ${it.message}" },
            )
        } else {
            orrery.body(id).fold(
                onSuccess = { it },
                onFailure = { "Could not read $id: ${it.message}" },
            )
        }
    })

    add(Tool(
        spec = ToolSpec(
            "orrery_flights",
            "The owner's flights as orrery watches them: each one's status, departure and arrival times (scheduled and revised), terminal and gates, as orrery last found them in the airline data, and when it looks again. Use it for any question about a flight: its status, a delay, a gate, when it leaves or lands. Orrery looks on its own, as often as every five minutes near departure; this reads what it found and asks the airline nothing. A flight orrery does not watch is not here.",
            toolSchema(required = emptyList()),
        ),
        write = false,
    ) { _ ->
        orrery.watches().fold(
            onSuccess = { flightLines(it, kotlinx.datetime.TimeZone.currentSystemDefault()) },
            onFailure = { e ->
                if (e is OrreryError.Refused && e.status == 404) "This orrery has no flight watches: it is older than version 105."
                else "Could not read orrery's flights: ${e.message}"
            },
        )
    })

    add(Tool(
        spec = ToolSpec(
            "orrery_observe",
            "Write facts to orrery under this install's key. Give a JSON array of observations, each {\"subject\": body id, \"attr\": attribute, \"value\": the value, \"at\": ISO 8601 UTC when it happened}. A value that names a body is {\"ref\": \"person/alice\"}, never the id as text. Put every fact of the task in ONE call: the ship takes up to 50 bodies and 200 observations at once, and each call costs it seconds before any work, so twenty calls is a minute of waiting. Resolve names with orrery_find first. Anyone or anything orrery_find did not find is created in this same call, in bodies, or the ship refuses every fact about it. The ship answers per item and may refuse one, and what it took is read back, Confirmed or Not confirmed. When the owner's message asked for the entries, write them in this turn rather than describing what you would write; the owner confirms once for the turn.",
            toolSchema(
                "observations" to ("string" to "A JSON array of observation objects."),
                "bodies" to ("string" to "A JSON array of the new bodies these facts are about, each {\"id\": \"person/mark-beale\", \"name\": \"Mark Beale\"}, with \"aliases\" if the owner gave any. Only for a body orrery_find did not find."),
                required = listOf("observations"),
            ),
        ),
        write = true,
    ) { args ->
        val raw = args.str("observations") ?: return@Tool "Error: observations is required."
        val arr = runCatching { Json.parseToJsonElement(raw) as? JsonArray }.getOrNull()
            ?: return@Tool "Error: observations must be a JSON array."
        val bodies = args.str("bodies")?.takeIf { it.isNotBlank() }?.let { b ->
            runCatching { Json.parseToJsonElement(b) as? JsonArray }.getOrNull()
                ?: return@Tool "Error: bodies must be a JSON array."
        }
        if (arr.isEmpty() && bodies.isNullOrEmpty()) return@Tool "Error: nothing to write."
        val rows = arr.map(::refBodyIds)
        val batch = buildJsonObject {
            if (!bodies.isNullOrEmpty()) put("bodies", bodies)
            put("observations", JsonArray(rows))
        }
        orrery.observe(batch).fold(
            onSuccess = { answer ->
                val said = answer.lines()
                if (said.isEmpty()) return@fold "The ship answered nothing."
                // What the ship took, read back: a row it answered is not yet one it holds.
                val taken = rows.filterIndexed { i, _ -> answer.observations.getOrNull(i)?.ok == true }
                (said + listOfNotNull(NOT_LANDED.takeIf { answer.refused.isNotEmpty() }, orrery.readBack(taken.flatMap(::changesOf)).ifEmpty { null }))
                    .joinToString("\n")
            },
            onFailure = { "Could not write to orrery: ${it.message}" },
        )
    })

    add(Tool(
        spec = ToolSpec(
            "orrery_settings",
            "Read one of orrery's settings documents: " + OrreryApi.SETTINGS.sorted().joinToString(", ") +
                ". Credentials come back only as whether they are set, never as themselves. Also, read only: " +
                OrreryApi.LISTS.sorted().joinToString(", ") + ", what the chat reader may pick from and each reader's last pass.",
            toolSchema("document" to ("string" to "The document name."), required = listOf("document")),
        ),
        write = false,
    ) { args ->
        val name = args.str("document") ?: return@Tool "Error: document is required."
        if (name !in OrreryApi.SETTINGS && name !in OrreryApi.LISTS) return@Tool unknownDoc(name, OrreryApi.SETTINGS + OrreryApi.LISTS)
        orrery.settings(name).fold(
            onSuccess = { clip(it) },
            onFailure = { "Could not read $name: ${it.message}" },
        )
    })

    add(Tool(
        spec = ToolSpec(
            "orrery_configure",
            "Change one of orrery's settings documents: " + OrreryApi.SETTINGS.sorted().joinToString(", ") +
                ". For generator, telegram, chat and mail give only the fields to change: the ship keeps the rest, clears a field given as null, and keeps a stored credential given as \"\". preferences holds the owner's style and standing preferences (\"never propose X\"), which every orrery prompt reads: send style, preferences or both, and since the preferences list replaces the one held, read it first and send it whole with the change. schema and policy are replaced whole, so send the whole document. It answers with the document as stored. Read orrery_guide first: some fields have rules the ship enforces and will refuse.",
            toolSchema(
                "document" to ("string" to "The document name."),
                "settings" to ("string" to "A JSON object of the fields to change."),
                required = listOf("document", "settings"),
            ),
        ),
        write = true,
    ) { args ->
        val name = args.str("document") ?: return@Tool "Error: document is required."
        if (name !in OrreryApi.SETTINGS) return@Tool unknownDoc(name)
        val raw = args.str("settings") ?: return@Tool "Error: settings is required."
        val obj = runCatching { Json.parseToJsonElement(raw).jsonObject }.getOrNull()
            ?: return@Tool "Error: settings must be a JSON object."
        if (obj.isEmpty()) return@Tool "Error: nothing to change."
        orrery.configure(name, obj).fold(
            onSuccess = { "Sent to $name. The ship now holds: " + clip(it) },
            onFailure = { "Could not write $name: ${it.message}" },
        )
    })

    add(Tool(
        spec = ToolSpec(
            "orrery_preferences",
            "The owner's writing style and standing preferences (\"never propose X\"), which every orrery prompt on the ship reads: the generator, the readers, the refiner and the brief. Read them before changing them.",
            toolSchema(required = emptyList()),
        ),
        write = false,
    ) { _ ->
        orrery.preferences().fold(
            onSuccess = { p ->
                "style: ${p.style.ifBlank { "(none)" }}\n" +
                    if (p.list.isEmpty()) "No standing preferences." else p.list.mapIndexed { i, s -> "${i + 1}. $s" }.joinToString("\n")
            },
            onFailure = { "Could not read orrery's preferences: ${it.message}" },
        )
    })

    add(Tool(
        spec = ToolSpec(
            "orrery_set_preferences",
            "Change the owner's standing preferences or writing style in orrery. add puts one preference on the list; remove takes one off, by its text or its number from orrery_preferences; style replaces the style, and \"\" clears it. The list is read from the ship and changed, so a change made elsewhere since stays. The ship keeps up to 30 preferences of up to 300 bytes each and a style of up to 1000 bytes, and refuses more.",
            toolSchema(
                "add" to ("string" to "A preference to add, in the owner's words, e.g. \"Never propose calls before 9am\"."),
                "remove" to ("string" to "A preference to take off: its exact text, or its number from orrery_preferences."),
                "style" to ("string" to "How the owner likes things written; replaces the style. \"\" clears it."),
                required = emptyList(),
            ),
        ),
        write = true,
    ) { args ->
        val add = args.str("add")
        // "" is a style of its own (none), so it is read raw.
        val style = (args["style"] as? JsonPrimitive)?.contentOrNull
        var remove = args.str("remove")
        if (add == null && remove == null && style == null) return@Tool "Error: give add, remove or style."
        remove?.toIntOrNull()?.let { n ->
            val list = orrery.preferences().getOrElse { return@Tool "Could not read orrery's preferences: ${it.message}" }.list
            remove = list.getOrNull(n - 1) ?: return@Tool "Error: there is no preference $n; there are ${list.size}."
        }
        orrery.changePreferences(add, remove, style).fold(
            onSuccess = { p ->
                "Orrery now holds style: ${p.style.ifBlank { "(none)" }}\n" +
                    if (p.list.isEmpty()) "No standing preferences." else p.list.mapIndexed { i, s -> "${i + 1}. $s" }.joinToString("\n")
            },
            onFailure = { "Could not change orrery's preferences: ${it.message}" },
        )
    })

    add(Tool(
        spec = ToolSpec(
            "orrery_file_text",
            "Hand orrery text to read and file the way it reads a message: a list of todos for an event with its details, notes from a call, something pasted. The ship's reader files the people, places, plans, dates and tasks in it and may propose actions, such as a calendar entry or a task, for the owner to approve under Actions. It is read soon after, not at once. Prefer this to writing facts one by one when the owner hands you something to keep. Keep the owner's words; give a title saying what it is.",
            toolSchema(
                "text" to ("string" to "The text, as the owner gave it, up to 64 KB."),
                "title" to ("string" to "What it is, e.g. \"Todos for Linus's birthday party\"; optional."),
                required = listOf("text"),
            ),
        ),
        write = true,
    ) { args ->
        val text = args.str("text") ?: return@Tool "Error: text is required."
        orrery.hand(text, args.str("title")).fold(
            onSuccess = { said ->
                val dropped = (said["dropped"] as? JsonPrimitive)?.contentOrNull
                val id = (said["id"] as? JsonPrimitive)?.contentOrNull
                when {
                    dropped != null -> "Orrery did not take it: $dropped. The owner can turn reading on in orrery's settings on the ship (the Read card)."
                    id != null -> "Handed to orrery to read (item $id). It files what it finds soon and may propose actions for the owner to approve under Actions."
                    else -> "Orrery answered, but not with an item: " + clip(said.toString())
                }
            },
            onFailure = { "Could not hand it to orrery: ${it.message}" },
        )
    })

    add(Tool(
        spec = ToolSpec(
            "orrery_instruct",
            "Tell orrery something in the owner's words for its model to act on: that a fact is wrong, that two bodies are one person, a fact to state, a standing preference, or something to do. A value to change on a body you know is orrery_set, at once and with no model call. Not for adding an event or appointment: that is create_event alone, since orrery reads the calendar itself and would place a second copy. The ship answers in words and files what it takes from them as proposals for the owner to approve under Actions. One model call on the ship, counted against its daily limit.",
            toolSchema(
                "text" to ("string" to "The owner's words, up to 2000 bytes."),
                "apply" to ("boolean" to "true only when the owner said to make the change now: everything filed is approved at once, calendar placements included, with no look under Actions."),
                required = listOf("text"),
            ),
        ),
        write = true,
    ) { args ->
        val text = args.str("text") ?: return@Tool "Error: text is required."
        val apply = args.str("apply") == "true"
        orrery.instruct(text, apply).fold(
            onSuccess = { a ->
                // What was approved is carried out by the ship soon after, and
                // read back. Applied, the answer still says proposed: the ship
                // lists what it filed before it approves it.
                val made = a.actions.filter { it.kind in FACT_KINDS && (apply || it.status in DECIDED) }
                listOfNotNull(
                    a.reply.takeIf { it.isNotBlank() }?.let { "Orrery says: $it" },
                    a.actions.takeIf { it.isNotEmpty() }?.let { filed -> "Filed:\n" + filed.joinToString("\n") { "- ${it.kind}: ${it.title} (${it.status})" } },
                    a.note.takeIf { it.isNotBlank() },
                    // A preference is free text a prompt reads, not a fact a
                    // plan reads: "Andrea drops off, I pick up" filed as one
                    // changed nothing (orrery-0c, 2026-10-07).
                    PREFERENCE_ONLY.takeIf { a.actions.any { it.kind == "preference" } && a.actions.none { it.kind in FACT_KINDS } },
                    orrery.readBack(made.flatMap(::changesOf)).ifEmpty { null },
                    made.filter { it.kind == "merge" }.takeIf { it.isNotEmpty() }?.joinToString("\n") {
                        "Not read back: the merge of ${it.payload["from"].asText()} into ${it.payload["into"].asText()}. orrery_read the one kept to see it."
                    },
                ).joinToString("\n").ifEmpty { "Orrery answered nothing." }
            },
            onFailure = { "Could not tell orrery: ${it.message}" },
        )
    })

    add(Tool(
        spec = ToolSpec(
            "orrery_correct",
            "Strike a value orrery holds as wrong: it is taken back from every source that said it, and the ship refuses it from then on, whoever files it again. Read the body first with orrery_read to give the attribute and value exactly as the ship holds them. Give value for a wrong string, or ref for a wrong body, not both.",
            toolSchema(
                "subject" to ("string" to "The body the wrong fact is about, e.g. person/andrea."),
                "attr" to ("string" to "The attribute, as the ship names it, e.g. location."),
                "value" to ("string" to "The wrong value as the ship shows it."),
                "ref" to ("string" to "Instead of value: the wrong body, e.g. place/barcelona."),
                "why" to ("string" to "The owner's reason, short; optional."),
                required = listOf("subject", "attr"),
            ),
        ),
        write = true,
    ) { args ->
        val subject = args.str("subject") ?: return@Tool "Error: subject is required."
        val attr = args.str("attr") ?: return@Tool "Error: attr is required."
        val ref = args.str("ref")
        val plain = args.str("value")
        val value = when {
            ref != null && plain != null -> return@Tool "Error: give value or ref, not both."
            ref != null -> buildJsonObject { put("ref", ref) }
            plain != null -> JsonPrimitive(plain)
            else -> return@Tool "Error: give the wrong value, or ref for a wrong body."
        }
        orrery.correct(subject, attr, value, args.str("why").orEmpty()).fold(
            onSuccess = {
                "Orrery took the strike of $subject's $attr $value, and refuses it from then on.\n" +
                    orrery.readBack(listOf(Change(subject, attr, value, gone = true)))
            },
            onFailure = { "Could not strike it: ${it.message}" },
        )
    })

    add(Tool(
        spec = ToolSpec(
            "orrery_set",
            "Change one value orrery holds: subject's attr becomes value (or the body ref), filed as the owner's own word as of now, so it wins over every older one. With remove true the value is taken off instead: a single value is cleared, and for a list such as participants only the one given goes. wrong true when the old value was never true rather than out of date: it is struck from every source first, so no reader files it again. It reads the body first and the record back after, and answers Confirmed or Not confirmed with what the record shows. A value orrery took from the calendar is the calendar's: an event's time changes only with update_event, and orrery follows it; its place or people change with update_event, then here with calendar true. leave-by is the ship's and is never set. Read the body with orrery_read first for the attribute's exact name.",
            toolSchema(
                "subject" to ("string" to "The body, e.g. situation/2026-10-18-jax-flight."),
                "attr" to ("string" to "The attribute, as orrery names it."),
                "value" to ("string" to "The new value as text; with remove, the one value to take off a list."),
                "ref" to ("string" to "Instead of value: a body, e.g. person/andrea."),
                "remove" to ("boolean" to "true to take the value off rather than set it."),
                "wrong" to ("boolean" to "true when the old value was never true, not only out of date."),
                "calendar" to ("boolean" to "true once the calendar's event has been changed to match, for a place or people orrery took from it."),
                "why" to ("string" to "The owner's reason, short; optional."),
                required = listOf("subject", "attr"),
            ),
        ),
        write = true,
    ) { args ->
        val subject = args.str("subject") ?: return@Tool "Error: subject is required."
        val attr = args.str("attr") ?: return@Tool "Error: attr is required."
        if (attr == "leave-by") return@Tool LEAVE_BY_SHIPS
        val ref = args.str("ref")
        val plain = args.str("value")
        if (ref != null && plain != null) return@Tool "Error: give value or ref, not both."
        val given = ref?.let { buildJsonObject { put("ref", it) } } ?: plain?.let { refBodyIds(buildJsonObject { put("value", it) }).jsonObject.getValue("value") }
        val remove = args.str("remove") == "true"
        val wrong = args.str("wrong") == "true"
        if (!remove && given == null) return@Tool "Error: give the new value, or ref, or remove true."
        val why = args.str("why").orEmpty()
        val body = orrery.view(subject).getOrElse { return@Tool "Could not read $subject: ${it.message}. Nothing was changed." }
        val rows = (body["observations"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
            .filter { it["attr"].asText() == attr && it["status"].asText() != "retracted" }
        val held = shownOf(body["attrs"] as? JsonObject, attr)
        val list = held is JsonArray
        // Only what an event carries: the calendar also writes a vanished
        // event's status and the owner's zone, which are no event's. And a
        // list's other values are not this change's: adding a person to an
        // event's people is no change to the ones the calendar named.
        if (attr in CALENDAR_TIMES || attr in CALENDAR_FIELDS) rows.firstOrNull { it.sourceKind() == "calendar" && (!list || it["value"] == given) }?.let { cal ->
            val event = (cal["source"] as JsonObject)["id"].asText().orEmpty().substringAfter('/')
            if (attr in CALENDAR_TIMES) return@Tool "$subject's $attr is the calendar's, from its event $event. Change the event with update_event (list_events finds it): orrery takes the new time from the calendar itself. Nothing was changed in orrery."
            if (args.str("calendar") != "true") return@Tool "$subject's $attr came from the calendar's event $event. Change the event with update_event first, so the calendar and orrery agree, then call this again with calendar true: orrery does not read a one-off event's new place or people again. Nothing was changed."
        }
        var struck = false
        suspend fun strike(v: JsonElement): String? = orrery.correct(subject, attr, v, why)
            .fold({ struck = true; null }, { "Could not strike $v: ${it.message}. Nothing was changed." })
        suspend fun file(v: JsonElement): String? =
            fileAsOwner(orrery, subject, attr, v)?.let { if (struck) "$it The old value was struck first, and stays struck." else it }
        val change = when {
            remove && list -> {
                val v = given ?: return@Tool "Error: $attr holds a list; say which value to take off."
                val saying = rows.filter { it["value"] == v }
                if (saying.isEmpty()) return@Tool "$subject's $attr does not hold $v; it holds $held. Nothing was changed."
                if (wrong) {
                    strike(v)?.let { return@Tool it }
                } else {
                    // Every row that says it: a value's newest row wins, so
                    // one left behind brings the value back.
                    for (r in saying) orrery.retract(r["id"].asText().orEmpty(), why.ifBlank { "taken off by the owner" })
                        .onFailure { return@Tool "Could not take $v off: ${it.message}. Read the body before trying again." }
                }
                Change(subject, attr, v, gone = true)
            }
            remove -> {
                if (held == null) return@Tool "$subject holds no $attr. Nothing was changed."
                if (given != null && given != held) return@Tool "$subject's $attr is $held, not $given. Nothing was changed."
                if (wrong) strike(held)?.let { return@Tool it }
                file(JsonNull)?.let { return@Tool it }
                Change(subject, attr, JsonNull)
            }
            else -> {
                if (wrong && list) return@Tool "Error: $attr holds a list, so there is no one old value to strike. Take the wrong one off with remove true and wrong true, then add the new one."
                // Never strike what is about to be filed: the ship would refuse it.
                if (wrong && held != null && held != given) strike(held)?.let { return@Tool it }
                file(given!!)?.let { return@Tool it }
                Change(subject, attr, given)
            }
        }
        orrery.readBack(listOf(change))
    })

    add(Tool(
        spec = ToolSpec(
            "orrery_actions",
            "What orrery has waiting for the owner: each open action (proposed, approved, claimed or waiting on a prerequisite) with its id, kind, status, depends_on, due, the bodies it is about and its title. Read it before orrery_answer.",
            toolSchema(required = emptyList()),
        ),
        write = false,
    ) { _ ->
        orrery.actions().fold(
            onSuccess = { open ->
                if (open.isEmpty()) "Nothing is waiting in orrery."
                else clip(open.joinToString("\n") { a ->
                    "id=${a.id} kind=${a.kind} status=${a.status}" +
                        (a.dependsOn?.let { " depends_on=$it" } ?: "") +
                        (a.due?.let { " due=$it" } ?: "") +
                        (if (a.high) " priority=high" else "") + (a.payload["snooze_until"].asText()?.takeIf { it.isNotBlank() }?.let { " snooze_until=$it" } ?: "") +
                        (a.about.takeIf { it.isNotEmpty() }?.let { " about=" + it.joinToString(",") } ?: "") + " title=${a.title}"
                })
            },
            onFailure = { "Could not read orrery's actions: ${it.message}" },
        )
    })

    add(Tool(
        spec = ToolSpec(
            "orrery_answer",
            "Answer one action orrery has waiting, by its id from orrery_actions: approved to have it done (never for a waiting action chained on a prerequisite), or dismissed to reject it (one that is old, wrong, or not wanted). It reads orrery's list back and answers what it shows.",
            toolSchema(
                "id" to ("string" to "The action's id."),
                "status" to ("string" to "approved or dismissed."),
                "note" to ("string" to "Why, short; optional."),
                required = listOf("id", "status"),
            ),
        ),
        write = true,
    ) { args ->
        val id = args.str("id") ?: return@Tool "Error: id is required."
        val status = args.str("status")?.takeIf { it in ANSWERS } ?: return@Tool "Error: status is approved or dismissed."
        // Read first: only an open action can be answered, and what it asks
        // of the record is read back once it is approved.
        val was = orrery.actions().getOrElse { return@Tool "Could not read orrery's actions: ${it.message}. Nothing was changed." }
            .firstOrNull { it.id == id } ?: return@Tool "Orrery has no open action $id; orrery_actions lists what waits. Nothing was changed."
        val title = was.title.ifBlank { id }
        if (was.isWaiting && status == "approved") {
            val dep = was.dependsOn?.let { " on $it" } ?: " on another step"
            return@Tool "Cannot approve $title while it is waiting$dep: it opens automatically once its prerequisite is done (you may dismiss it with status dismissed). Nothing was changed."
        }
        orrery.transition(id, status, args.str("note").orEmpty()).onFailure { e ->
            return@Tool if (e is OrreryError.Unreachable) "The ship did not answer, so it may or may not have taken it. orrery_actions shows what it holds now."
            else "Orrery did not take it: ${(e as? OrreryError.Refused)?.reason ?: e.message}. Nothing was changed."
        }
        var open: List<OrreryAction>? = null
        OrreryApi.settle { orrery.actions().getOrThrow().also { open = it }.let { l -> answerShown(l.firstOrNull { it.id == id }, status) } }
        val list = open ?: return@Tool "Not confirmed: orrery took the answer, but its list could not be read back. $NOT_CONFIRMED"
        val there = list.firstOrNull { it.id == id }
        val said = when {
            there == null -> "Confirmed: orrery no longer lists $title as waiting."
            answerShown(there, status) -> "Confirmed: orrery shows $title as ${there.status}."
            else -> "Not confirmed (orrery still shows $title as ${there.status}). $NOT_CONFIRMED"
        }
        if (status == "approved" && was.kind in FACT_KINDS) said + "\n" + orrery.readBack(changesOf(was)).ifEmpty { "Not read back: a ${was.kind}." } else said
    })

    add(Tool(
        spec = ToolSpec(
            "orrery_mark",
            "Mark one open orrery action (proposed or approved, by its id from orrery_actions) high priority or not, or snooze its late pushes: one change a call. Once a high action is past its due, the ship pushes the owner every 15 minutes, outside quiet hours, until it is done, dismissed, unmarked or snoozed. Mark high only what costs something that cannot be had back if missed. It reads orrery's list back and answers Confirmed or Not confirmed.",
            toolSchema(
                "id" to ("string" to "The action's id."),
                "high" to ("boolean" to "true to mark it high, false to take high off."),
                "snooze_minutes" to ("integer" to "Instead of high: hold its pushes this many minutes, 1 to 10080; 0 ends a snooze."),
                required = listOf("id"),
            ),
        ),
        write = true,
    ) { args ->
        val id = args.str("id") ?: return@Tool "Error: id is required."
        val high = args.str("high")?.let { it == "true" }
        val snooze = args.str("snooze_minutes")?.let { it.toDoubleOrNull()?.toInt() ?: return@Tool "Error: snooze_minutes is a number of minutes." }
        if ((high == null) == (snooze == null)) return@Tool "Error: give high or snooze_minutes, one a call."
        if (snooze != null && snooze !in 0..10_080) return@Tool "Error: snooze_minutes is 0 to 10080."
        if ((orrery.version() ?: MARKS_VERSION) < MARKS_VERSION) {
            return@Tool "Orrery on the owner's ship is older than $MARKS_VERSION, which marks an action high and snoozes it. Nothing was changed."
        }
        val was = orrery.actions().getOrElse { return@Tool "Could not read orrery's actions: ${it.message}. Nothing was changed." }
            .firstOrNull { it.id == id } ?: return@Tool "Orrery has no open action $id; orrery_actions lists what waits. Nothing was changed."
        val title = was.title.ifBlank { id }
        if (!was.markable) return@Tool "$title is ${was.status}: orrery marks only a proposed or approved action. Nothing was changed."
        orrery.mark(id, high, snooze).onFailure { e ->
            return@Tool if (e is OrreryError.Unreachable) "The ship did not answer, so it may or may not have taken it. orrery_actions shows what it holds now."
            else "Orrery did not take it: ${(e as? OrreryError.Refused)?.reason ?: e.message}. Nothing was changed."
        }
        // What the action says now, in the words the answer uses.
        fun said(a: OrreryAction): String = if (high != null) (if (a.high) "high" else "not high")
            else a.payload["snooze_until"].asText()?.takeIf { (io.nisfeb.talon.ui.parseIsoUtc(it) ?: 0) > io.nisfeb.talon.util.nowMs() }?.let { "snoozed until $it" } ?: "not snoozed"
        fun shows(a: OrreryAction?) = a != null && if (high != null) a.high == high else (said(a) == "not snoozed") == (snooze == 0)
        var open: List<OrreryAction>? = null
        OrreryApi.settle { orrery.actions().getOrThrow().also { open = it }.let { l -> shows(l.firstOrNull { it.id == id }) } }
        val list = open ?: return@Tool "Not confirmed: orrery took it, but its list could not be read back. $NOT_CONFIRMED"
        val there = list.firstOrNull { it.id == id } ?: return@Tool "Not confirmed: orrery no longer lists $title as open."
        if (shows(there)) "Confirmed: orrery shows $title as ${said(there)}."
        else "Not confirmed (orrery still shows $title as ${said(there)}). $NOT_CONFIRMED"
    })

    add(Tool(
        spec = ToolSpec(
            "orrery_register",
            "Register one of orrery's settings documents with the outside service it names, then read back what that service holds: " +
                OrreryApi.REGISTRATIONS.keys.sorted().joinToString(", ") +
                ". The ship makes the call itself with the credentials it already holds. Read orrery_guide first: the ship refuses until the fields it needs are set.",
            toolSchema("document" to ("string" to "The document name."), required = listOf("document")),
        ),
        write = true,
    ) { args ->
        val name = args.str("document") ?: return@Tool "Error: document is required."
        if (name !in OrreryApi.REGISTRATIONS) {
            return@Tool "There is no orrery registration for \"$name\". It is one of: " +
                OrreryApi.REGISTRATIONS.keys.sorted().joinToString(", ") + "."
        }
        val said = orrery.register(name).fold(
            onSuccess = { "Registered $name. The ship says: " + clip(it) },
            onFailure = { return@Tool "Could not register $name: ${it.message}" },
        )
        orrery.registration(name).fold(
            onSuccess = { "$said\nWhat the service holds now: " + clip(it) },
            onFailure = { "$said\nCould not read back what the service holds: ${it.message}" },
        )
    })
}

private fun unknownDoc(name: String, names: Set<String> = OrreryApi.SETTINGS) =
    "There is no orrery settings document called \"$name\". It is one of: " +
        names.sorted().joinToString(", ") + "."

/** Enough of an answer to work from; the whole state view is long. */
private fun clip(s: String, max: Int = 6000): String =
    if (s.length <= max) s else s.take(max) + "\n… cut here; ask for one body instead."

/** The brief state view's room in a tool result: a few thousand tokens. */
internal const val STATE_CHARS = 24_000

/**
 * [s] cut to [max] at a JSON boundary, saying what was cut. The view's
 * lists lose elements from the end, largest list first, and the result
 * carries a `_cut` key naming each list as kept-of-total — a view cut
 * mid-string, which the model read as the whole, was what it got before.
 * Text that is not a JSON object is cut at a line end with the same note.
 */
internal fun clipJson(s: String, max: Int): String {
    if (s.length <= max) return s
    val root = runCatching { Json.parseToJsonElement(s) as? JsonObject }.getOrNull()
        ?: return s.take(max).substringBeforeLast('\n') + "\n… cut here, ${s.length - max} more characters; ask for one body instead."
    // Sizes once, then arithmetic: no re-serialising a long view per step.
    val kept = linkedMapOf<String, MutableList<JsonElement>>()
    val sizes = linkedMapOf<String, MutableList<Int>>()
    var total = 2
    for ((k, v) in root) {
        if (v is JsonArray) {
            kept[k] = v.toMutableList()
            sizes[k] = v.map { it.toString().length + 1 }.toMutableList()
            total += k.length + 4 + 2 + sizes.getValue(k).sum()
        } else {
            total += k.length + 4 + v.toString().length
        }
    }
    val totals = kept.mapValues { it.value.size }
    while (total > max - NOTE_ROOM) {
        val (k, list) = kept.entries.maxByOrNull { sizes.getValue(it.key).sum() }?.takeIf { it.value.isNotEmpty() } ?: break
        list.removeAt(list.size - 1)
        total -= sizes.getValue(k).removeAt(list.size)
    }
    val cuts = totals.filter { (k, n) -> kept.getValue(k).size < n }
    if (cuts.isEmpty()) return s.take(max).substringBeforeLast('\n') + "\n… cut here; ask for one body instead."
    val out = buildJsonObject {
        for ((k, v) in root) put(k, if (v is JsonArray) JsonArray(kept.getValue(k)) else v)
        put("_cut", cuts.entries.joinToString("; ", postfix = ". Ask orrery_read with a body id for one of the rest.") { (k, n) -> "$k: ${kept.getValue(k).size} of $n kept" })
    }
    return out.toString()
}

/** Room left for the `_cut` note. */
private const val NOTE_ROOM = 300

private fun JsonObject.str(key: String): String? =
    this[key]?.let { (it as? JsonPrimitive)?.contentOrNull }?.takeIf { it.isNotBlank() }

/**
 * What the guide says about the address this install reaches the ship
 * at. Each owner's is their own, so it is read, never written in; and
 * only an HTTPS one off this machine and off a home network can be
 * what Telegram pushes to.
 */
internal fun shipUrlHint(url: String): String {
    val host = url.substringAfter("://").substringBefore('/').substringBefore(':').lowercase()
    val private = host == "localhost" || host.endsWith(".local") || host.startsWith("127.") ||
        host.startsWith("10.") || host.startsWith("192.168.") || Regex("^172\\.(1[6-9]|2\\d|3[01])\\.").containsMatchIn(host)
    val base = if ("://" in url) url.substringBefore("://") + "://" + url.substringAfter("://").substringBefore('/') else url
    return if (url.startsWith("https://") && !private) {
        "This install reaches the owner's ship at $base. Once the owner confirms the internet reaches it there, that is the `public_url` for Telegram, as it is."
    } else {
        "This install reaches the owner's ship at $base, which the internet cannot reach, so it is not a `public_url`. Ask the owner for the ship's public HTTPS address."
    }
}

/**
 * An observation with each value that is a bare body id sent as a
 * reference. A model wrote a situation's participants as the text
 * "person/mark-beale" beside the same as a ref, and the ship kept the
 * text as a name (orrery-0c, 2026-10-07).
 */
// ponytail: any string shaped <kind>/<slug> of orrery's kinds is a ref;
// a text value that happens to look like one would be sent as a ref too.
internal fun refBodyIds(observation: JsonElement): JsonElement {
    val o = observation as? JsonObject ?: return observation
    val value = o["value"] ?: return observation
    fun ref(v: JsonElement): JsonElement {
        val id = (v as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return v
        return if (BODY_ID.matches(id)) buildJsonObject { put("ref", id) } else v
    }
    val sent = if (value is JsonArray) JsonArray(value.map(::ref)) else ref(value)
    return if (sent == value) o else JsonObject(o + ("value" to sent))
}

// orrery's own rule (lib/orrery.hoon +parse-bid): a slug is lowercase
// letters, digits and hyphens, at most 64, not led by a hyphen.
private val BODY_ID = Regex("""(person|place|activity|situation|thing|org|note)/[a-z0-9][a-z0-9-]{0,63}""")

/** What an observe answer adds when a row was refused. */
internal const val NOT_LANDED = "Not all of it landed. Tell the owner what was refused and why; do not say it is done."

/** What an instruct answer adds when orrery filed only a preference. */
internal const val PREFERENCE_ONLY = "Orrery filed this as a preference, not as facts, so nothing it plans from changed. If the owner stated facts, write them with orrery_observe and read the body back."

/** The action kinds that change what orrery holds as fact. */
private val FACT_KINDS = setOf("fact", "correct", "merge", "resolve")

/**
 * A body for the model to check a write against: its record, what it now
 * holds (each attribute's winning value, under now), its situations and
 * actions, and its newest observations with their values. Reading a body
 * used to give each row's attribute and status but no value, so nothing
 * could be checked against what the owner said.
 */
internal fun bodyForModel(b: JsonObject, leaveBasis: String? = null): String = clipJson(
    buildJsonObject {
        for (k in listOf("id", "kind", "name", "aliases", "ship")) b[k]?.let { put(k, it) }
        (b["attrs"] as? JsonObject)?.let { attrs ->
            put("now", JsonObject(attrs.mapValues { (_, v) -> (v as? JsonObject)?.get("value") ?: v }))
        }
        leaveBasis?.let { put("leave_by_basis", it) }
        b["involved"]?.let { put("involved", it) }
        b["actions"]?.let { put("actions", it) }
        (b["observations"] as? JsonArray)?.let { obs ->
            put("timeline", JsonArray(obs.take(40).map { o ->
                (o as? JsonObject)?.let { JsonObject(it.filterKeys { k -> k in TIMELINE_KEYS }) } ?: o
            }))
        }
    }.toString(),
    BODY_CHARS,
)

private val TIMELINE_KEYS = setOf("id", "attr", "value", "at", "status")
private const val BODY_CHARS = 12_000

/** The ship's answer to an observe batch, a line an item. */
internal fun ObserveAnswer.lines(): List<String> = bodies.map {
    when {
        it.ok && it.existing -> "body ${it.id}: already there"
        it.ok -> "body ${it.id}: created"
        else -> "body ${it.id}: refused, ${it.error ?: "no reason given"}"
    }
} + observations.mapIndexed { i, it ->
    when {
        it.ok && it.existing -> "${i + 1}: already known"
        it.ok -> "${i + 1}: written"
        else -> "${i + 1}: refused, ${it.error ?: "no reason given"}"
    }
}

/**
 * One change a write asked for, as the record should then show it:
 * [value] held, or with [gone] not held; [JsonNull] is the attribute
 * cleared. [at] is the row's own time, where it gave one.
 */
internal data class Change(val subject: String, val attr: String, val value: JsonElement, val gone: Boolean = false, val at: String? = null) {
    fun shownIn(shown: JsonElement?): Boolean {
        val empty = shown == null || shown is JsonNull || (shown as? JsonArray)?.isEmpty() == true
        if (value is JsonNull) return empty
        val holds = shown == value || (shown as? JsonArray)?.contains(value) == true
        return holds != gone
    }

    /** "Confirmed" or "Not confirmed", with what the record shows now. */
    fun line(shown: JsonElement?, nowMs: Long): String {
        val what = "$subject $attr"
        val now = shown?.takeUnless { it is JsonNull || (it as? JsonArray)?.isEmpty() == true }?.toString() ?: "nothing"
        if (shownIn(shown)) return when {
            value is JsonNull -> "Confirmed: $what is cleared."
            gone -> "Confirmed: $what no longer holds $value; it shows $now."
            else -> "Confirmed: $what shows $now."
        }
        val ahead = at?.let { runCatching { kotlin.time.Instant.parse(it).toEpochMilliseconds() > nowMs }.getOrNull() } == true
        return "Not confirmed (the record still shows $now): $what" + when {
            value is JsonNull -> " was to be cleared."
            gone -> " was to lose $value."
            else -> " was to be $value."
        } + if (ahead) " The row is dated $at, ahead of now, and orrery counts it only from then." else ""
    }
}

/** What an observation asks the record to show: one change a value, a list's values each. */
internal fun changesOf(row: JsonElement): List<Change> {
    val o = row as? JsonObject ?: return emptyList()
    val subject = o["subject"].asText() ?: return emptyList()
    val attr = o["attr"].asText() ?: return emptyList()
    val at = o["at"].asText()
    return when (val v = o["value"] ?: JsonNull) {
        is JsonArray -> v.map { Change(subject, attr, it, at = at) }
        else -> listOf(Change(subject, attr, v, at = at))
    }
}

/** What an approved action of [FACT_KINDS] asks the record to show; a merge is not read back. */
internal fun changesOf(a: OrreryAction): List<Change> {
    fun s(k: String) = a.payload[k].asText()
    return when (a.kind) {
        "fact" -> listOf(Change(s("subject") ?: return emptyList(), s("attr") ?: return emptyList(), a.payload["value"] ?: return emptyList()))
        "correct" -> listOf(Change(s("subject") ?: return emptyList(), s("attr") ?: return emptyList(), a.payload["value"] ?: return emptyList(), gone = true))
        "resolve" -> {
            val sit = s("situation") ?: return emptyList()
            listOfNotNull(Change(sit, "status", JsonPrimitive("closed")), s("outcome")?.let { Change(sit, "outcome", JsonPrimitive(it)) })
        }
        else -> emptyList()
    }
}

/**
 * What a body view's or a state view's attributes show for [attr]: its
 * value without the provenance a full view wraps it in, a list of them
 * for a multi-valued one; null where it holds none.
 */
internal fun shownOf(attrs: JsonObject?, attr: String): JsonElement? {
    val v = attrs?.get(attr) ?: return null
    fun bare(e: JsonElement) = (e as? JsonObject)?.get("value") ?: e
    return if (v is JsonArray) JsonArray(v.map(::bare)) else bare(v)
}

/**
 * [changes] read back until the record shows them all, as long as
 * [OrreryApi.settle] waits, and a line for each saying what it shows. A
 * write is answered before the ship's writer applies it, so its answer
 * says nothing of what the record holds (sneagan, 2026-10-18: changes
 * reported done that the view did not show). One body is read alone;
 * more, by the brief state view, one request for them all. "" for none.
 */
internal suspend fun OrreryTap.readBack(changes: List<Change>, nowMs: Long = io.nisfeb.talon.util.nowMs()): String {
    if (changes.isEmpty()) return ""
    val subjects = changes.map { it.subject }.toSet()
    var shown: Map<String, JsonObject>? = null
    var problem: String? = null
    OrreryApi.settle {
        attrsNow(subjects).fold({ shown = it; problem = null }, { problem = it.message })
        shown?.let { s -> changes.all { it.shownIn(shownOf(s[it.subject], it.attr)) } } ?: false
    }
    val s = shown ?: return "Not confirmed: orrery took the write, but could not be read back ($problem). $NOT_CONFIRMED"
    val lines = changes.map { it.line(shownOf(s[it.subject], it.attr), nowMs) }
    return (lines + listOfNotNull(NOT_CONFIRMED.takeIf { changes.any { !it.shownIn(shownOf(s[it.subject], it.attr)) } })).joinToString("\n")
}

private suspend fun OrreryTap.attrsNow(subjects: Set<String>): Result<Map<String, JsonObject>> = runCatching {
    fun attrs(b: JsonObject) = b["attrs"] as? JsonObject ?: JsonObject(emptyMap())
    if (subjects.size == 1) {
        val id = subjects.single()
        mapOf(id to attrs(view(id).getOrThrow()))
    } else {
        ((Json.parseToJsonElement(state().getOrThrow()) as JsonObject)["bodies"] as? JsonArray).orEmpty()
            .mapNotNull { it as? JsonObject }
            .mapNotNull { b -> b["id"].asText()?.takeIf { it in subjects }?.let { it to attrs(b) } }
            .toMap()
    }
}

/** [value] filed on [subject]'s [attr] as the owner's own word, dated by the ship; why not, or null where the ship took it. */
private suspend fun fileAsOwner(orrery: OrreryTap, subject: String, attr: String, value: JsonElement): String? {
    val row = buildJsonObject { put("subject", subject); put("attr", attr); put("value", value); put("by", "owner") }
    val answer = orrery.observe(buildJsonObject { put("observations", JsonArray(listOf(row))) }, asOwner = true).getOrElse {
        return if (it is OrreryError.Unreachable) "The ship did not answer, so it may or may not have taken it. orrery_read $subject shows what it holds."
        else "Could not write to orrery: ${it.message}."
    }
    val item = answer.observations.firstOrNull() ?: return "The ship answered nothing, so it may not have taken it."
    return if (item.ok) null else "Orrery refused it: ${item.error ?: "no reason given"}."
}

private fun JsonObject.sourceKind(): String? = (this["source"] as? JsonObject)?.get("kind").asText()

/**
 * What a body's leave-by was worked out from, in words, or null for a
 * body with none. The record holds only the time, when the ship worked
 * it out and until when: the drive's length, start and roads are in the
 * leave pass's last plan (GET /api/travel/last), which covers one
 * appointment, the next. Said from that plan only where it is this
 * body's, and where it is not, said plainly.
 */
internal fun leaveBasis(b: JsonObject, plan: JsonObject?): String? {
    val row = (b["attrs"] as? JsonObject)?.get("leave-by") as? JsonObject ?: return null
    val next = plan?.get("next") as? JsonObject
    fun JsonObject.s(k: String) = this[k].asText()?.takeIf { it.isNotBlank() && it != "null" }
    if (next == null || next.s("id") != b.s("id")) {
        return "The record holds only the time, worked out by the ship at ${row.s("at") ?: "a time it does not say"} from the drive with traffic. " +
            "It keeps neither the drive's length nor its route, " +
            (next?.s("name")?.let { "and the ship's latest leave plan is for $it, not this. " } ?: if (plan == null) "and the ship's leave plan could not be read. " else "and the ship has no leave plan now. ") +
            "Say so rather than guess the basis."
    }
    val from = when (next.s("from")) {
        "position" -> "where the phone last was"
        "previous" -> "the appointment before it"
        else -> next.s("from") ?: "a start the plan does not say"
    }
    return buildString {
        append("Worked out by the ship for a start of ${next.s("starts")}: leave by ${next.s("leave_by")}")
        next.s("minutes")?.let { append(", for a $it min drive with traffic from $from") }
        next.s("via")?.let { append(" via $it") }
        next.s("typical_minutes")?.let { append(", usually $it min") }
        next.s("incident")?.let { append("; $it") }
        append(", and minutes to park")
        next.s("weather_min")?.takeIf { it != "0" }?.let { append(", $it more for ${next.s("weather") ?: "the weather"}") }
        append(". The ship works it out again as the traffic and the start move.")
    }
}

/** What an answer adds when a change does not show in the record. */
internal const val NOT_CONFIRMED = "Tell the owner which changes are confirmed and which are not; never say a change is made that the record does not show."

/** What orrery_set says of leave-by. */
internal const val LEAVE_BY_SHIPS = "leave-by is the ship's: it works it out from the start, the place and the drive with traffic, and writes it again as they move. Change the start or the place instead; leave-by itself cannot be set."

/** The times orrery takes from an event: it reads them again whenever the event's time moves. */
private val CALENDAR_TIMES = setOf("starts", "ends", "started", "ended", "next", "last")

/** The rest it takes from an event (+plan-events): a series' again as they change, a one-off's once. */
private val CALENDAR_FIELDS = setOf("location", "participants", "organizer", "cadence", "schedule")

/** The owner's two words on an action here. */
private val ANSWERS = setOf("approved", "dismissed")

/** An action's statuses once approved: what it asks of the record is carried out. */
private val DECIDED = setOf("approved", "claimed", "done")

/**
 * Orrery's flight watches as the model reads them: what each last look
 * found, its times in [zone]. The flight API's times are UTC, as
 * "2026-10-18 23:00Z", and one that does not parse is shown as it came.
 * A failed look keeps the one before it, so that is said.
 */
internal fun flightLines(doc: JsonObject, zone: kotlinx.datetime.TimeZone): String {
    val flights = (doc["watches"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().filter { it.str("kind") == "flight" }
    if (flights.isEmpty()) return "Orrery watches no flights."
    fun at(t: String?): String? = t?.let { raw ->
        runCatching {
            val d = kotlinx.datetime.LocalDateTime.parse(raw.trim().removeSuffix("Z").replace(' ', 'T'))
                .toInstant(kotlinx.datetime.TimeZone.UTC).toLocalDateTime(zone)
            "${d.date} ${d.hour.toString().padStart(2, '0')}:${d.minute.toString().padStart(2, '0')}"
        }.getOrDefault(raw)
    }
    return "Times are in ${zone.id}.\n" + flights.joinToString("\n") { w ->
        val head = listOfNotNull(w.str("flight")?.uppercase(), w.str("date")?.let { "on $it" }, w.str("from")?.let { "from ${it.uppercase()}" })
            .joinToString(" ") + (w.str("label")?.let { " ($it)" } ?: "")
        val last = w["last"] as? JsonObject
        val said = buildList {
            w.str("note")?.let { add(if (last == null) "not looked at yet: $it" else "orrery's last look failed ($it), so this is the look before") }
            if (last == null && w.str("note") == null) add("not looked at yet")
            if (last != null) {
                add("status ${last.str("status") ?: "not given"}")
                val dep = listOfNotNull(
                    at(last.str("dep_sched"))?.let { "departs $it" },
                    at(last.str("dep_revised"))?.let { "revised $it" },
                    last.str("dep_term")?.let { "terminal $it" },
                    last.str("dep_gate")?.let { "gate $it" },
                )
                val arr = listOfNotNull(
                    at(last.str("arr_sched"))?.let { "arrives $it" },
                    at(last.str("arr_revised"))?.let { "revised $it" },
                    last.str("arr_gate")?.let { "arrival gate $it" },
                )
                if (dep.isNotEmpty()) add(dep.joinToString(", "))
                if (arr.isNotEmpty()) add(arr.joinToString(", "))
            }
            if ((w["done"] as? JsonPrimitive)?.contentOrNull == "true") add("landed or a day past due: orrery no longer looks")
            else at(w.str("next"))?.let { add("orrery looks again at $it") }
        }
        "$head: ${said.joinToString("; ")}."
    }
}
