package io.nisfeb.talon.urbit

import io.nisfeb.talon.data.AppDatabase
import io.nisfeb.talon.data.NotesFolderEntity
import io.nisfeb.talon.data.NotesNoteEntity
import io.nisfeb.talon.data.NotesNotebookEntity
import io.nisfeb.talon.util.Log
import io.nisfeb.talon.util.nowMs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.coroutines.async
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Client for the %notes agent — Tlon v12's Markdown "Notebook" channels.
 *
 * %notes is a separate agent from %channels, so this owns its own
 * scry/subscribe/poke surface rather than riding the chat plumbing. It
 * attaches to the same [UrbitChannel] the session loop already holds
 * (mirroring [SettingsSync]): the session calls [attach] + [bootstrap]
 * on connect, and routes matching SSE facts here via [applyNotesEvent].
 *
 * Room is the UI's source of truth; every read below writes through it
 * and screens observe Flows, so the UI is unaffected by whether the
 * ship is reachable.
 */
class NotesRepo(
    private val db: AppDatabase,
    private val scope: CoroutineScope,
    /**
     * How long a deleted note stays hidden here while its host answers,
     * and when its notebook is read again: a note the host kept comes back
     * then. Read at three seconds, a busy host's notebook still had it,
     * and the note came back before the host took it away again.
     */
    private val deleteSettleMs: Long = 30_000,
) {
    private var channel: UrbitChannel? = null

    /** Notebooks we've opened a /stream subscription for this session. */
    private val subscribed = mutableSetOf<String>()

    /** Notes deleted here, `flag#id` to when they may show again: a read before then does not bring them back. */
    private val deleted = mutableMapOf<String, Long>()

    /** Stale in-flight marks are swept once per process; see bootstrap. */
    private var clearedStalePending = false
    private val subLock = Mutex()

    fun attach(ch: UrbitChannel) {
        channel = ch
        // Subscriptions are per-channel; a reconnect means a fresh
        // channel, so forget what we thought we were watching.
        subscribed.clear()
    }

    fun detach() {
        channel = null
        subscribed.clear()
    }

    // ---- reads ---------------------------------------------------------

    fun streamNotebooks(): Flow<List<NotesNotebookEntity>> = db.notes().streamNotebooks()
    fun streamNotebook(flag: NotesFlag) = db.notes().streamNotebook(flag.flagString)
    fun streamFolders(flag: NotesFlag) = db.notes().streamFolders(flag.flagString)
    fun streamNotes(flag: NotesFlag) = db.notes().streamNotes(flag.flagString)
    fun streamNote(flag: NotesFlag, noteId: Long) = db.notes().streamNote(flag.flagString, noteId)

    /** A quick reconnect's: watch the notebooks kept here again, reading nothing. */
    suspend fun resubscribe() {
        ensureSubscribedAll(db.notes().allNotebooks().mapNotNull { NotesFlag.parse(it.flag) })
    }

    /**
     * Pull the notebook list. Safe to call on every reconnect: it
     * replaces the notebook rows and (re)subscribes to each stream.
     */
    suspend fun bootstrap() {
        val ch = channel ?: return
        // Once per process: a save is a single HTTP request, so nothing
        // survives a restart still in flight. Any mark left over is from
        // a save that died before it settled, and replaceTree preserves
        // pending rows — so without this the note reads "saving…" forever
        // and no refresh can talk it out of that.
        if (!clearedStalePending) {
            clearedStalePending = true
            val cleared = db.notes().clearAllPending()
            if (cleared > 0) Log.i(TAG, "cleared $cleared stale in-flight note mark(s)")
        }
        val body = runCatching { readNotes(ch, NotesPaths.V1_NOTEBOOKS, NotesPaths.NOTEBOOKS) }
            .onFailure {
                // A ship on webapp <v12 has no %notes agent at all. That's
                // the expected state until the user updates, so don't
                // escalate — just leave the cache empty.
                Log.i(TAG, "notes bootstrap skipped (no %notes agent?): ${it.message}")
            }
            .getOrNull() ?: return

        val summaries = NotesParser.notebookSummaries(body)
        // What we already hold, read BEFORE the upsert below overwrites
        // the stamps. Re-reading one notebook is two scries, so on a
        // ship with ten notebooks the old unconditional refresh cost
        // twenty scries on every connect for data that had not moved.
        // Live edits arrive on the per-notebook stream we subscribe to
        // just below; the scry only has to cover the disconnected gap.
        val knownStamps = runCatching {
            db.notes().allNotebooks().associate { it.flag to it.updatedAtMs }
        }.getOrDefault(emptyMap())
        Log.i(TAG, "notes bootstrap: ${summaries.size} notebook(s)")
        db.notes().upsertNotebooks(
            summaries.map { s ->
                NotesNotebookEntity(
                    flag = s.flag.flagString,
                    notebookId = s.notebook.id,
                    title = s.notebook.title,
                    rootFolderId = s.notebook.rootFolderId,
                    visibility = if (s.visibility == NotesVisibility.Public) "public" else "private",
                    createdBy = s.notebook.createdBy,
                    createdAtMs = s.notebook.createdAtMs,
                    updatedBy = s.notebook.updatedBy,
                    updatedAtMs = s.notebook.updatedAtMs,
                )
            },
        )
        // Every notebook's stream in one PUT: one each was an event apiece.
        ensureSubscribedAll(summaries.map { it.flag })
        var reread = 0
        summaries.forEach { s ->
            val known = knownStamps[s.flag.flagString]
            if (known == null || known != s.notebook.updatedAtMs) {
                reread++
                refreshNotebook(s.flag)
            }
        }
        Log.i(TAG, "notes bootstrap: re-read $reread of ${summaries.size} notebook(s)")
    }

    /**
     * Join [flag] unless we already have it. %notes only serves notebooks
     * in our own `books` map — a group channel someone else created isn't
     * there until we join, and scrying one we haven't joined doesn't
     * return empty, it fails the scry outright. So opening a notes
     * channel from a group has to join first; that's what tapping the
     * channel means, and it's idempotent once joined.
     */
    suspend fun ensureJoined(flag: NotesFlag) {
        if (db.notes().notebook(flag.flagString) != null) {
            ensureSubscribed(flag)
            return
        }
        Log.i(TAG, "joining notes channel ${flag.flagString}")
        joinNotebook(flag)
    }

    /**
     * A %notes read: the /v0 [scry] first, and its HTTP twin [get] only on a
     * ship that does not serve the scry. The two answer the same JSON from
     * the same encoders, but a scry is a read and an HTTP request is an
     * event on the ship, written to its log: read over HTTP, refreshing the
     * notebooks cost the ship an event per notebook and per list, and the
     * whole app slowed with it. %notes' own page still reads the scries,
     * so Tlon's N-1 policy is unlikely to take them soon.
     */
    private suspend fun readNotes(ch: UrbitChannel, get: String, scry: String): kotlinx.serialization.json.JsonElement =
        io.nisfeb.talon.util.runSuspendCatching { ch.scry(NotesPaths.APP, scry) }.getOrElse { t ->
            if (!notServed(t)) throw t
            ch.apiJson(method = "GET", path = get).takeIf { it is kotlinx.serialization.json.JsonArray } ?: throw t
        }

    /** Re-read one notebook's folder tree + notes and swap it in. */
    suspend fun refreshNotebook(flag: NotesFlag) {
        val ch = channel ?: return
        val key = flag.flagString
        val foldersJson = runCatching { readNotes(ch, NotesPaths.v1Folders(flag), NotesPaths.folders(flag)) }
            .getOrElse {
                Log.w(TAG, "notes folders scry failed for $key", it)
                return
            }
        val notesJson = runCatching { readNotes(ch, NotesPaths.v1Notes(flag), NotesPaths.notes(flag)) }
            .getOrElse {
                Log.w(TAG, "notes scry failed for $key", it)
                return
            }
        // An answer that is not the lists is not an empty notebook: read as
        // one, the tree below replaced every folder and note kept here.
        if (foldersJson !is kotlinx.serialization.json.JsonArray || notesJson !is kotlinx.serialization.json.JsonArray) {
            Log.w(TAG, "notes for $key came back in a shape this build does not read; keeping what is here")
            return
        }

        val folders = NotesParser.folders(foldersJson).map { f ->
            NotesFolderEntity(
                flag = key,
                folderId = f.id,
                name = f.name,
                parentFolderId = f.parentFolderId,
                createdBy = f.createdBy,
                createdAtMs = f.createdAtMs,
                updatedBy = f.updatedBy,
                updatedAtMs = f.updatedAtMs,
            )
        }
        // A note deleted here that the host has not let go of yet stays
        // hidden until the settle is over; one the host no longer has is
        // gone for good.
        val now = nowMs()
        val hidden = subLock.withLock {
            val read = NotesParser.notes(notesJson).map { "$key#${it.id}" }.toSet()
            deleted.entries.removeAll { (k, until) -> k.startsWith("$key#") && (k !in read || until <= now) }
            deleted.keys.filter { it.startsWith("$key#") }.toSet()
        }
        val notes = NotesParser.notes(notesJson).filter { "$key#${it.id}" !in hidden }.map { n ->
            NotesNoteEntity(
                flag = key,
                noteId = n.id,
                folderId = n.folderId,
                title = n.title,
                slug = n.slug,
                bodyMd = n.bodyMd,
                createdBy = n.createdBy,
                createdAtMs = n.createdAtMs,
                updatedBy = n.updatedBy,
                updatedAtMs = n.updatedAtMs,
                revision = n.revision,
            )
        }
        db.notes().replaceTree(key, folders, notes)
    }

    private suspend fun ensureSubscribedAll(flags: List<NotesFlag>) {
        val ch = channel ?: return
        val fresh = subLock.withLock { flags.filter { subscribed.add(it.flagString) } }
        if (fresh.isEmpty()) return
        runCatching { ch.subscribeAll(fresh.map { NotesPaths.APP to NotesPaths.stream(it) }) }
            .onFailure {
                subLock.withLock { fresh.forEach { f -> subscribed.remove(f.flagString) } }
                // A resumed channel watches nothing again: kept, it would go
                // without these for good. Given up, the next connect makes a
                // new one with every watch.
                Log.w(TAG, "notes subscribe failed for ${fresh.size} notebook(s); giving the channel up", it)
                ch.deleteSoon(scope)
            }
    }

    private suspend fun ensureSubscribed(flag: NotesFlag) = ensureSubscribedAll(listOf(flag))

    // ---- events --------------------------------------------------------

    /**
     * Handle one %notes stream fact.
     *
     * ponytail: every event just re-scries the affected notebook rather
     * than applying the ~15 typed deltas (note-created, folder-update,
     * member-joined, …). The host stays the source of truth and one code
     * path covers every variant; the ceiling is one scry per update
     * burst, which is fine for documents but would be wrong for chat
     * traffic. If notebooks ever get chatty, parse the deltas in
     * NotesParser and apply them in place.
     */
    suspend fun applyNotesEvent(payload: JsonObject) {
        val host = payload["host"].asStr() ?: return
        val name = payload["flagName"].asStr() ?: return
        val flag = NotesFlag(host, name)
        when (payload["type"].asStr()) {
            "notebook-deleted" -> {
                val key = flag.flagString
                db.notes().clearNotes(key)
                db.notes().clearFolders(key)
                db.notes().deleteNotebook(key)
            }
            // Membership/invite changes can gate visibility, so re-read
            // the list as well as the tree.
            "notebook-created", "notebook-updated", "notebook-visibility-changed",
            "member-joined", "member-left", "invite-received", "invite-removed",
            -> {
                bootstrap()
            }
            else -> refreshNotebook(flag)
        }
    }

    // ---- writes --------------------------------------------------------

    // On the repo's scope, like write(): leaving the screen mid-poke (a
    // rename, move, delete, publish) must not cancel the write. Every
    // note/folder mutation but createNote/updateNote routes through here.
    private suspend fun poke(action: JsonObject): Boolean = scope.async {
        val ch = channel ?: return@async false
        runCatching { ch.poke(NotesPaths.APP, NotesPaths.POKE_MARK, action) }
            .onFailure { Log.w(TAG, "notes poke failed", it) }
            .isSuccess
    }.await()

    /**
     * A new note, over %notes' REST route; null when the host took it,
     * otherwise what to say ([write]).
     */
    suspend fun createNote(flag: NotesFlag, folderId: Long, title: String, body: String): String? =
        write(flag, NotesPaths.v1Notes(flag), buildJsonObject {
            put("folder", folderId)
            put("title", title)
            put("body", body)
        })

    /**
     * A write whose answer the owner must hear. As a channel poke it was
     * answered as soon as this ship had it, and the host's refusal (not an
     * editor here, a folder gone) never came back: a new folder or note
     * just did not appear. The REST route answers once the host has, and
     * the notebook is read again at once rather than waiting on its
     * stream, which may not be open yet. On this repo's scope, so leaving
     * the screen does not stop it.
     */
    private suspend fun write(flag: NotesFlag, path: String, body: JsonObject? = null, method: String = "POST"): String? = scope.async {
        val ch = channel ?: return@async "Not connected to your node."
        val resp = runCatching { ch.apiJson(method = method, path = path, body = body) }
            .getOrElse { err -> return@async notSent(err) }
        NotesParser.writeRefusal(resp).also { if (it == null) refreshNotebook(flag) }
    }.await()

    /**
     * A write that got no answer, said calmly, not as a raw transport
     * string: a slow or unreachable ship said "Read timed out" /
     * "Connection refused" to the user verbatim.
     */
    private fun notSent(err: Throwable): String =
        if (io.nisfeb.talon.util.isShipSlow(err)) {
            "Your node is slow, so it didn't go through. Try again when it's back."
        } else {
            "Your node couldn't take it" +
                (io.nisfeb.talon.util.readableReason(err.message)?.let { " ($it)" } ?: "") + "."
        }

    /**
     * Save an edited body. [expectedRevision] must be the revision the
     * editor opened — the host rejects the poke if it moved on, so a
     * concurrent edit surfaces as a failure instead of silently winning.
     * The row is marked pending and the host echo clears it. Null when
     * the host took it, otherwise what to say: [NOTE_CHANGED] when the
     * note moved on, [SAVE_SENT] when it went to a host that has not
     * answered yet, and the rest ([NotesParser.saveRefusal], no answer)
     * as what they are. Every failure was called a conflict.
     */
    suspend fun updateNote(
        flag: NotesFlag,
        noteId: Long,
        body: String,
        expectedRevision: Long,
    ): String? = scope.async {
        // On the repo's scope: the row is marked pending before the PUT and
        // the mark is cleared after. Leaving the screen mid-save on the
        // caller's scope cancelled it between the two, and replaceTree then
        // re-applied pending on every later scry, pinning the note as
        // "saving…" forever.
        val ch = channel ?: return@async "Not connected to your node."
        val key = flag.flagString
        // The host's copy, put back if the save does not land. Left to the
        // read after it, a ship down for that read kept the unsaved body
        // here as the current revision.
        val hosts = db.notes().note(key, noteId)
        db.notes().applyLocalEdit(key, noteId, body, nowMs())
        // Deliberately NOT a poke. A channel poke returns the moment eyre
        // accepts it, so a stale-revision rejection is indistinguishable
        // from a successful write and the user's edit would vanish
        // silently. The v1 endpoint answers synchronously with
        // {"body":{"type":"ok"|"error"}}, which is the whole point of
        // threading expectedRevision through in the first place.
        val said = runCatching {
            val resp = ch.apiJson(
                method = "PUT",
                path = NotesPaths.v1Note(flag, noteId),
                body = buildJsonObject {
                    put("body", body)
                    put("expectedRevision", expectedRevision)
                },
            )
            if (!NotesParser.isWriteOk(resp)) {
                Log.w(TAG, "note update rejected for $key/$noteId: ${NotesParser.writeErrorType(resp)}")
            }
            NotesParser.saveRefusal(resp)
        }.getOrElse {
            Log.w(TAG, "note update failed for $key/$noteId", it)
            notSent(it)
        }
        // Clear the in-flight mark either way — the write is settled, and
        // only an unsettled row should read as "saving…". This has to
        // happen before the refresh: replaceTree deliberately re-applies
        // pending to rows still in flight, so leaving it set here would
        // make every later scry restore it and pin the note as saving
        // forever.
        db.notes().setPending(key, noteId, false)
        // Sent to a host still to answer is not refused: nothing to put back.
        if (said != null && said != SAVE_SENT) hosts?.let { db.notes().upsertNotes(listOf(it.copy(pending = false))) }
        // Re-read either way. On success it picks up the host's new
        // revision, which the next edit must send back as
        // expectedRevision; on failure the host's own, where it answers.
        refreshNotebook(flag)
        return@async said
    }.await()

    suspend fun renameNote(flag: NotesFlag, noteId: Long, title: String): Boolean =
        poke(NotesActions.renameNote(flag, noteId, title))

    suspend fun moveNote(flag: NotesFlag, noteId: Long, folderId: Long): Boolean =
        poke(NotesActions.moveNote(flag, noteId, folderId))

    suspend fun deleteNote(flag: NotesFlag, noteId: Long): Boolean {
        val ok = poke(NotesActions.deleteNote(flag, noteId))
        if (ok) {
            // Gone here at once, and read again behind it: in a notebook
            // that is not ours the poke is answered before its host has,
            // and a host that refused it (a reader's delete) sends nothing,
            // so the note stayed hidden until the notebook next changed.
            db.notes().deleteNote(flag.flagString, noteId)
            subLock.withLock { deleted["${flag.flagString}#$noteId"] = nowMs() + deleteSettleMs }
            scope.launch {
                kotlinx.coroutines.delay(deleteSettleMs)
                refreshNotebook(flag)
            }
        }
        return ok
    }

    /**
     * Publish [noteId] to the clear web, rendering its Markdown to HTML
     * here because the host stores whatever we send and serves it
     * unauthenticated. Returns the public path on success.
     */
    suspend fun publishNote(flag: NotesFlag, noteId: Long): String? {
        val row = db.notes().note(flag.flagString, noteId) ?: return null
        val html = MarkdownHtml.render(row.bodyMd)
        if (!poke(NotesActions.publishNote(flag, noteId, html))) return null
        return NotesPaths.publicPath(flag, noteId)
    }

    suspend fun unpublishNote(flag: NotesFlag, noteId: Long): Boolean =
        poke(NotesActions.unpublishNote(flag, noteId))

    /**
     * Note ids currently published, as `<flag>#<id>` keys, or null where
     * the host could not be asked: read as none, a public note offered
     * to be published and not to be taken down.
     */
    suspend fun publishedKeys(): Set<String>? {
        val ch = channel ?: return null
        val body = io.nisfeb.talon.util.runSuspendCatching { ch.scry(NotesPaths.APP, NotesPaths.PUBLISHED) }
            .getOrElse { return null }
        return NotesParser.publishedKeys(body)
    }

    suspend fun restoreNote(flag: NotesFlag, noteId: Long, rev: Long): Boolean =
        poke(NotesActions.restoreNote(flag, noteId, rev))

    /** A new folder under [parentFolderId]; null when the host took it, otherwise what to say ([write]). */
    suspend fun createFolder(flag: NotesFlag, parentFolderId: Long, name: String): String? =
        write(flag, NotesPaths.v1Folders(flag), buildJsonObject {
            put("folderName", name)
            put("parent", parentFolderId)
        })

    /** Null when the host took it, otherwise what to say ([write]), as the two below. */
    suspend fun renameFolder(flag: NotesFlag, folderId: Long, name: String): String? =
        write(flag, NotesPaths.v1Folder(flag, folderId), buildJsonObject { put("folderName", name) }, "PUT")

    suspend fun moveFolder(flag: NotesFlag, folderId: Long, newParentId: Long): String? =
        write(flag, NotesPaths.v1Folder(flag, folderId), buildJsonObject { put("parent", newParentId) }, "PUT")

    /** Delete a folder and all that is in it: the host keeps one that is not empty unless it is told `recursive`. */
    suspend fun deleteFolder(flag: NotesFlag, folderId: Long): String? =
        write(flag, "${NotesPaths.v1Folder(flag, folderId)}?recursive=true", method = "DELETE")
            // Gone here at once, though the read after it did not come back.
            .also { if (it == null) db.notes().deleteFolder(flag.flagString, folderId) }

    suspend fun createNotebook(title: String): Boolean =
        poke(NotesActions.createNotebook(title))

    /**
     * Create a notebook as a channel of [groupFlag], returning its nest.
     *
     * Goes over v1 rather than poking: the host slugifies the title into
     * the flag (a "Team notes" becomes `team-notes-3`), so a
     * fire-and-forget poke would leave us unable to name what we just
     * made. The response carries the full summary.
     *
     * %notes registers the channel with %groups itself, so unlike the
     * other channel kinds there's no separate %channels create to do.
     */
    suspend fun createGroupNotebook(
        groupFlag: String,
        title: String,
        readers: Set<String> = emptySet(),
    ): String? = scope.async {
        // On the repo's scope, like write(): made from a group's admin page,
        // leaving it while the host answered lost the notebook it made.
        createGroupNotebookNow(groupFlag, title, readers)
    }.await()

    private suspend fun createGroupNotebookNow(groupFlag: String, title: String, readers: Set<String>): String? {
        val ch = channel ?: return null
        val group = NotesFlag.parse(groupFlag) ?: run {
            Log.w(TAG, "createGroupNotebook: bad group flag $groupFlag")
            return null
        }
        val resp = runCatching {
            ch.apiJson(
                method = "POST",
                path = NotesPaths.V1_NOTEBOOKS,
                body = buildJsonObject {
                    put("title", title)
                    put("group", buildJsonObject {
                        put("host", group.host)
                        put("flagName", group.name)
                    })
                    put("readers", buildJsonArray { readers.forEach { add(JsonPrimitive(it)) } })
                },
            )
        }.getOrElse {
            Log.w(TAG, "create notebook failed in $groupFlag", it)
            return null
        }
        val created = NotesParser.createdNotebook(resp) ?: run {
            Log.w(TAG, "create notebook rejected: ${NotesParser.writeErrorType(resp)}")
            return null
        }
        // Pull it into the cache + subscribe so the new channel opens
        // populated instead of empty.
        bootstrap()
        return created.flag.nest
    }

    suspend fun renameNotebook(flag: NotesFlag, title: String): Boolean =
        poke(NotesActions.renameNotebook(flag, title))

    /**
     * Join/leave must go through %notes even for a group channel —
     * %channels rejects the unknown `notes/...` nest outright, so the
     * usual group-channel join path can't be reused here.
     */
    suspend fun joinNotebook(flag: NotesFlag): Boolean {
        val ok = poke(NotesActions.join(flag))
        if (ok) {
            ensureSubscribed(flag)
            refreshNotebook(flag)
        }
        return ok
    }

    suspend fun leaveNotebook(flag: NotesFlag): Boolean {
        val ok = poke(NotesActions.leave(flag))
        if (ok) {
            val key = flag.flagString
            db.notes().clearNotes(key)
            db.notes().clearFolders(key)
            db.notes().deleteNotebook(key)
            subLock.withLock { subscribed.remove(key) }
        }
        return ok
    }

    companion object {
        private const val TAG = "NotesRepo"

        /**
         * What a save says when it went to the notebook's host, which has
         * not answered yet: taken, not refused, said calmly. The host's
         * answer comes down the notebook's stream.
         */
        const val SAVE_SENT = "Sent. The notebook's host hasn't answered yet, so your change may show in a moment."

        /** What a save says when the note moved on since the editor opened. */
        const val NOTE_CHANGED =
            "This note changed on the node since you started editing, so the save was rejected to avoid overwriting it. " +
                "Your text is still here: copy anything you need, then back out and re-open to get the latest version."

        /**
         * Does this SSE payload belong to %notes? Facts don't name their
         * agent, so the session loop routes by shape — %notes updates are
         * the only ones carrying `type` + `host` + `flagName` together.
         */
        fun isNotesEvent(payload: JsonObject): Boolean =
            payload.containsKey("type") &&
                payload.containsKey("host") &&
                payload.containsKey("flagName")
    }
}
