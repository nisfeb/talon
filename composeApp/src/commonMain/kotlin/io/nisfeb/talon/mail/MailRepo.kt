package io.nisfeb.talon.mail

import io.ktor.client.HttpClient
import io.nisfeb.talon.urbit.LatticeInstall
import io.nisfeb.talon.urbit.jittered
import io.nisfeb.talon.util.Log
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import io.nisfeb.talon.util.nowMs
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import io.nisfeb.talon.util.ioDispatcher
import io.nisfeb.talon.data.MailRowEntity
import okio.Path.Companion.toPath
import io.nisfeb.talon.util.runSuspendCatching

/**
 * Whether this ship can do mail at all.
 *
 * Auspex is a nexus inside the %grubbery desk rather than a desk of its
 * own, so "not installed" splits in two: a ship with no grubbery, and a
 * ship whose grubbery predates auspex. They need different sentences —
 * one is an install, the other is waiting for a sync — so they are
 * different states rather than one absence.
 */
enum class MailAvailability {
    /** Not probed yet this session. */
    UNKNOWN,

    /** The nexus answered. Mail works. */
    PRESENT,

    /** No grubbery on this ship. Offer to install it. */
    NO_GRUBBERY,

    /** Grubbery is here but its shell has not fetched the mail desk yet. Offer to. */
    NOT_FETCHED,

    /** The session is over. Not a statement about mail. */
    SIGNED_OUT,
}

/**
 * The mailbox, read from the ship on a timer.
 *
 * There is no mirror and no stream. Auspex owns every fact here, and a
 * client that invented its own copy would be a second source of truth
 * for something already stored in exactly one place. So this holds the
 * last answer, in memory and on disk where the host gives it a place,
 * shows it while it asks again, and knows when to ask.
 *
 * Asking again has four triggers, and the timer is only one of them.
 * A write answers as soon as the ship's writer accepts the poke, not
 * when it applies, so nothing is confirmed until a read shows it — see
 * [refresh] and the callers that follow a write with one.
 */
class MailRepo(
    private val http: HttpClient,
    private val scope: CoroutineScope,
    private val pollIntervalMs: Long = DEFAULT_POLL_MS,
    /** This ship's stored folder listings. Null keeps none. */
    private val rows: io.nisfeb.talon.data.MailRowDao? = null,
    /** This ship's thread directory, from [MailThreadFiles.dirFor]. Null keeps none. */
    threadDir: String? = null,
    /** The first wait before asking again a ship that did not answer. */
    private val firstRetryMs: Long = FIRST_RETRY_MS,
    /** Coming back to the app reads the mailbox only if it was last read longer ago than this. */
    private val focusFreshMs: Long = FOCUS_FRESH_MS,
) {
    private val files = threadDir?.let { MailThreadFiles(it.toPath()) }
    private var api: AuspexApi? = null
    private var shipUrl: String? = null

    /** Our own @p, learned from the nexus on the first good read. It is
     *  what a published note's address is built from. */
    /** The ship this mail is read on. */
    var ourShip: String? = null
        private set
    private var poller: Job? = null
    private var foreground = true
    private val gate = Mutex()

    private val _availability = MutableStateFlow(MailAvailability.UNKNOWN)
    val availability: StateFlow<MailAvailability> = _availability.asStateFlow()

    /** The open folder's last page the ship gave us, or null before the first answer. */
    private val _page = MutableStateFlow<InboxPage?>(null)
    val page: StateFlow<InboxPage?> = _page.asStateFlow()

    private val _loading = MutableStateFlow(false)
    val loading: StateFlow<Boolean> = _loading.asStateFlow()

    /** The last failure, in the ship's words where it had any. Cleared
     *  by the next answer, so a stale error never outlives a good read. */
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    /** Bumped each time a refused write's optimistic edit is rolled
     *  back, so a view holding its own copy of a thread can re-derive
     *  it. A flow of the error text cannot do it: two refusals with the
     *  same reason are one emission. */
    private val _rollbacks = MutableStateFlow(0)
    val rollbacks: StateFlow<Int> = _rollbacks.asStateFlow()

    /**
     * Raised for mail that arrived since the last read. Set by the host,
     * which owns the platform's notifier; null means nothing is
     * listening, which is the correct state for a host that has no way
     * to raise one.
     */
    var onNewMail: ((List<MailNotification>) -> Unit)? = null

    /** Threads that were unread when we last looked. Null until the
     *  first read seeds it, which is what stops a launch from replaying
     *  a backlog somebody has had for days. */
    private var seenUnread: Set<String>? = null

    /**
     * Which mailbox is open. One value rather than a view, a label and a
     * drafts flag kept in step by hand: the sidebar and the list read the
     * same thing, so they cannot disagree about what is showing.
     */
    private val _folder = MutableStateFlow<MailFolder>(MailFolder.View(MailView.INBOX))
    val folder: StateFlow<MailFolder> = _folder.asStateFlow()

    fun selectFolder(f: MailFolder) {
        if (_folder.value == f && _query.value.isEmpty()) return
        _query.value = ""
        _folder.value = f
        if (f == MailFolder.Drafts) {
            scope.launch { refreshDrafts() }
        } else {
            // The folder's last listing, if there is one, while it is read again.
            val key = pageKey()
            _page.value = pageCache.value[key]
            scope.launch { restore(key); refresh() }
        }
    }

    /** What the ship is asked for, read off the one folder value. */
    // ---- what was last seen, shown at once while the ship is asked again ----

    /** A listing's identity: its view, the label of a label view, and the search. */
    internal data class PageKey(val view: MailView, val label: String?, val query: String) {
        /** Its name on disk. Searches are not kept: they are asked, not browsed. */
        val stored: String? get() = when {
            query.isNotEmpty() -> null
            label != null -> "label:$label"
            else -> view.wire
        }
    }
    private fun pageKey(): PageKey = viewAndLabel().let { (v, l) -> PageKey(v, l, _query.value) }

    // This session's copies. [rows] and [files] carry them across a restart.
    private val pageCache = MutableStateFlow<Map<PageKey, InboxPage>>(emptyMap())
    private val threadCache = MutableStateFlow<Map<String, MailThread>>(emptyMap())

    /**
     * When [threadId]'s newest message is, as any listing read this
     * session says. An open thread reads it again once a listing says
     * there is something newer, rather than only when it is reopened.
     */
    fun listedLast(threadId: String): StateFlow<Long?> = io.nisfeb.talon.util.mapState(pageCache) { pages ->
        pages.values.mapNotNull { p -> p.threads.firstOrNull { it.id == threadId }?.last }.maxOrNull()
    }

    /**
     * The threads being read as a tree, this session. Here and not in the
     * pane: writing a reply puts the composer where the pane was, and the
     * pane came back as a list. Read when a pane opens, so plain storage
     * is enough; only the UI thread touches it.
     */
    private val treeShown = HashSet<String>()
    fun treeShown(threadId: String): Boolean = threadId in treeShown
    fun showTree(threadId: String, on: Boolean) {
        if (on) treeShown += threadId else treeShown -= threadId
    }

    /** The inbox as last listed, whichever folder is open: Home showed Sent, or a search, as the inbox. */
    val inbox: StateFlow<InboxPage?> = io.nisfeb.talon.util.mapState(pageCache) { it[INBOX] }

    /** How many the inbox as last listed holds unread, for the menu's Mail. No request of its own. */
    val inboxUnreadBadge: StateFlow<io.nisfeb.talon.ui.NavBadge?> = io.nisfeb.talon.util.mapState(pageCache) { pages ->
        inboxUnreadBadge(pages[PageKey(MailView.INBOX, null, "")])
    }

    /**
     * The Inbox row's count ([inboxUnreadLabel]), off the same listing as
     * [inboxUnreadBadge]: the poll reads the inbox beside whatever folder is open.
     */
    val inboxUnreadCount: StateFlow<String?> = io.nisfeb.talon.util.mapState(pageCache) { pages ->
        inboxUnreadLabel(pages[PageKey(MailView.INBOX, null, "")])
    }

    /** The last copy of a thread this session read, to show while it is read again. */
    fun cachedThread(id: String): MailThread? = threadCache.value[id]

    /**
     * The thread a message is in, for a draft that says what it answers
     * and not where. What is in hand first, then what is on disk: a
     * reply's thread is always one of those, since it had to be open to
     * be replied to.
     */
    suspend fun threadFor(msgId: String): String? =
        threadCache.value.values.firstOrNull { t -> t.messages.any { it.id == msgId } }?.id
            ?: withContext(ioDispatcher) { files?.holding(msgId)?.also(::keepThread)?.id }

    /** [cachedThread], or else the copy an earlier session left on disk. */
    suspend fun storedThread(id: String): MailThread? =
        cachedThread(id) ?: files?.let { f -> withContext(ioDispatcher) { f.read(id) } }?.also { keepThread(it) }

    /** Show a folder's stored listing, unless the ship has already answered for it. */
    private suspend fun restore(key: PageKey) {
        if (key in pageCache.value) return
        val name = key.stored ?: return
        val stored = runSuspendCatching { rows?.listing(name) }.getOrNull().orEmpty()
        if (stored.isEmpty()) return
        val threads = stored.mapNotNull { r ->
            runSuspendCatching { AuspexApi.json.decodeFromString(InboxEntry.serializer(), r.json) }.getOrNull()
        }
        val p = InboxPage(total = stored.first().total, limit = threads.size, view = key.view.wire, threads = threads)
        pageCache.update { if (key in it) it else it + (key to p) }
        if (pageKey() == key && _page.value == null) _page.value = p
    }

    private suspend fun store(name: String, p: InboxPage) {
        val d = rows ?: return
        runSuspendCatching {
            d.replace(
                name,
                p.threads.mapIndexed { i, t ->
                    MailRowEntity(name, t.id, i, p.total, AuspexApi.json.encodeToString(InboxEntry.serializer(), t))
                },
            )
        }.onFailure { Log.w(TAG, "mail listing not stored", it) }
    }

    /** A thread that is gone leaves nothing of itself on disk. */
    private suspend fun forget(threadId: String) {
        files?.let { f -> withContext(ioDispatcher) { f.delete(threadId) } }
        runSuspendCatching { rows?.dropThread(threadId) }
    }

    private fun keepThread(t: MailThread) = threadCache.update { m ->
        (m - t.id + (t.id to t)).let { if (it.size > THREAD_CACHE) it - it.keys.first() else it }
    }

    private fun editThread(id: String, f: (MailThread) -> MailThread) =
        threadCache.update { m -> m[id]?.let { m + (id to f(it)) } ?: m }

    /** Edit every cached listing, and the one on screen with them. */
    private fun editPages(f: (PageKey, InboxPage) -> InboxPage) {
        pageCache.update { m -> m.mapValues { (k, p) -> f(k, p) } }
        _page.value?.let { shown -> _page.value = pageCache.value[pageKey()] ?: f(pageKey(), shown) }
    }

    private fun viewAndLabel(): Pair<MailView, String?> = when (val f = _folder.value) {
        is MailFolder.View -> f.view to null
        is MailFolder.Label -> MailView.LABEL to f.name
        MailFolder.Drafts -> MailView.INBOX to null
    }

    // ---- lifecycle -----------------------------------------------------

    /**
     * Point at a signed-in ship. Safe to call again on a re-login. With
     * [poll] false nothing is read until asked: a headless run's mail
     * tools ask the ship themselves, and a poll alongside them only
     * slowed the ship down for the run.
     */
    fun attach(baseUrl: String, poll: Boolean = true) {
        if (shipUrl == baseUrl && api != null) return
        shipUrl = baseUrl
        api = AuspexApi(http, baseUrl)
        _availability.value = MailAvailability.UNKNOWN
        _page.value = null
        _error.value = null
        seenUnread = null
        pageCache.value = emptyMap()
        threadCache.value = emptyMap()
        forgetShip()
        pollStopped = false
        if (poll) startPolling()
        // Detach emptied the drafts; with the folder still open on them
        // nothing else would read them again.
        if (_folder.value == MailFolder.Drafts) scope.launch { refreshDrafts() }
    }

    /** What is the last ship's alone: who we were on it, its drafts, filters and lists. */
    private fun forgetShip() {
        ourShip = null
        _drafts.value = emptyList()
        _rules.value = emptyList()
        _lists.value = emptyList()
    }

    fun detach() {
        askAgain?.cancel()
        poller?.cancel()
        poller = null
        pollStopped = false
        api = null
        shipUrl = null
        _availability.value = MailAvailability.UNKNOWN
        _page.value = null
        _error.value = null
        pageCache.value = emptyMap()
        threadCache.value = emptyMap()
        forgetShip()
    }

    /**
     * Trigger three: coming back to the app. A list that is minutes old
     * at the moment somebody looks at it is the case the timer alone
     * cannot cover.
     */
    fun setForeground(on: Boolean) {
        val was = foreground
        foreground = on
        // Not on every alt-tab: a desktop window's focus comes back each
        // time a menu or dialog closes, and each was a read of the ship.
        if (on && !was && nowMs() - lastReadMs >= focusFreshMs) scope.launch { refreshForNews() }
    }

    /** When a listing was last read from the ship. */
    @kotlin.concurrent.Volatile private var lastReadMs = 0L

    /**
     * [refresh], and the inbox as well where another listing is open: what
     * the poll and coming back read. New mail is announced from the inbox
     * alone, and the Mail section's pip is read off its listing, so after a
     * search or a folder switch no notice came and the pip stood still.
     * Not every refresh: one after each write would read the ship twice.
     */
    private suspend fun refreshForNews() {
        val before = lastReadMs
        refresh()
        // Not after a listing the ship did not answer: the inbox would not
        // be answered either, and was a second request to a ship down.
        if (lastReadMs != before && pageKey() != INBOX) readInboxAside()
    }

    /** The inbox's first page, read beside the listing on screen and left off it. */
    private suspend fun readInboxAside() = gate.withLock {
        val a = api ?: return@withLock
        val have = pageCache.value[INBOX]?.threads?.size ?: 0
        val p = try {
            a.inbox(view = MailView.INBOX, limit = have.coerceIn(AuspexApi.DEFAULT_PAGE, MAX_PAGE))
        } catch (e: AuspexError) {
            // The listing on screen has said whatever is wrong with the ship.
            Log.w(TAG, "inbox not read beside the open listing", e)
            return@withLock
        }
        if (api !== a) return@withLock
        pageCache.update { it + (INBOX to p) }
        INBOX.stored?.let { store(it, p) }
        // The disk write is a wait too: a detach during it must not seed a baseline.
        if (api !== a) return@withLock
        announceInbox(p)
    }



    // ---- reading -------------------------------------------------------

    /**
     * Trigger four, and the body of the other three: ask the ship what
     * is in the mailbox now.
     *
     * Serialised, because the timer, a foreground return and a tap on
     * the refresh control can all land together and the ship runs its
     * events one at a time.
     */
    suspend fun refresh(asked: Boolean = false) = gate.withLock {
        val a = api ?: return@withLock
        // Re-read everything already on screen, not just the first page:
        // a refresh that threw away what somebody had paged into would
        // look like mail disappearing.
        // The spinner is for someone waiting: who asked, or who has
        // nothing on screen yet. A read behind mail already shown (the
        // timer, coming back, after an action) is quiet; it spun on every
        // thread opened, since opening one marks it read and re-reads.
        // The folder this read is for, as read() takes it: the open one can
        // change while the read is out.
        val key = pageKey()
        val p = read(a, maxOf(_page.value?.threads?.size ?: 0, AuspexApi.DEFAULT_PAGE), spin = asked || _page.value == null)
            ?: return@withLock
        _availability.value = MailAvailability.PRESENT
        // A 403 stopped the poll; signed in again, this read is the first
        // to go through, and nothing else would start it again.
        if (pollStopped) { pollStopped = false; startPolling(readFirst = false) }
        if (api !== a) return@withLock
        if (ourShip == null) {
            val who = try {
                a.whoami()
            } catch (e: AuspexError) {
                // Mail still works; filing to Lattice is what breaks,
                // and a quiet null there reads as "no address" rather
                // than a failure. Say which it was.
                if (api === a) _error.value = e.said()
                null
            }
            // Detached, or on another ship, while whoami was out: its
            // answer is of the old ship, and so is the page announced.
            if (api !== a) return@withLock
            ourShip = who
        }
        announce(p, key)
    }

    /**
     * One listing read that leaves the screen alone: a view, a search,
     * or both, for the assistant, which must not move what the reader
     * has open. Null when the ship refused or is out of reach.
     */
    suspend fun listing(view: MailView = MailView.INBOX, query: String? = null, limit: Int = AuspexApi.DEFAULT_PAGE): InboxPage? =
        call(probeAbsentApp = true) { it.inbox(view = view, query = query?.takeIf { q -> q.isNotBlank() }, limit = limit.coerceAtMost(MAX_PAGE)) }

    /** One listing read for the open folder, or null after [onFailure]. */
    private suspend fun read(a: AuspexApi, limit: Int, spin: Boolean = true): InboxPage? {
        if (spin) _loading.value = true
        try {
            val key = pageKey()
            val p = a.inbox(
                view = key.view,
                label = key.label,
                query = key.query.takeIf { it.isNotEmpty() },
                limit = limit.coerceAtMost(MAX_PAGE),
            )
            // Detached, or attached to another ship, while this was out:
            // its answer is of a ship no longer shown, and detach's clearing
            // stands.
            if (api !== a) return null
            pageCache.update { it + (key to p) }
            key.stored?.let { store(it, p) }
            // The write to disk is a wait too: a detach during it has
            // cleared the screen and this must not put the page back.
            if (api !== a) return null
            lastReadMs = nowMs()
            // Somebody who changed folder while this was on its way sees the new one.
            if (pageKey() == key) _page.value = p
            _error.value = null
            askAgainMs = firstRetryMs
            return p
        } catch (e: AuspexError) {
            if (api === a) onFailure(e, probeAbsentApp = true)
            return null
        } finally {
            if (spin) _loading.value = false
        }
    }

    /**
     * Tell the host about mail that is new since the last read.
     *
     * Only the inbox: the sent and archived views are places a person
     * goes looking, not places mail arrives, and announcing a thread
     * because they switched tabs would be noise. The first read of a
     * session only seeds the baseline.
     */
    private fun announce(p: InboxPage, key: PageKey) {
        // The folder the page is of, not the one open now: tapping Inbox
        // while a Sent or search read was out made that page the inbox's
        // baseline, and the next inbox read announced every unread thread
        // already seen.
        if (key == INBOX) announceInbox(p)
    }

    /** [announce] of a page known to be the inbox's. */
    private fun announceInbox(p: InboxPage) {
        val before = seenUnread
        if (before == null) {
            seenUnread = seedMailBaseline(p.threads)
            return
        }
        val (fired, now) = diffMailNotifications(p.threads, before, io.nisfeb.talon.ui.ShipNames.resolve)
        seenUnread = now
        if (fired.isNotEmpty()) onNewMail?.invoke(fired)
    }

    /**
     * Work out why a call failed, and in particular tell "this ship has
     * no mail app" apart from "mail is broken". Auspex has no
     * unauthenticated surface, so unlike lattice this cannot be probed
     * without a session — which is also why a dead session has to be its
     * own answer rather than being read as an absent app.
     *
     * [probeAbsentApp] is for the inbox read path ONLY: a 404 there
     * means the nexus is gone, so grubbery is asked whether it ever
     * arrived. Every other call routes a 404 to the ordinary refusal
     * branch — a thread or draft that is gone is the thing being written
     * to having vanished, not the app, and swapping the whole inbox for
     * an install prompt over it is how a deleted thread used to look
     * like an uninstalled one.
     */
    private suspend fun onFailure(e: AuspexError, probeAbsentApp: Boolean = false) {
        when {
            e.isSignedOut -> {
                _availability.value = MailAvailability.SIGNED_OUT
                _error.value = "Signed out of your node."
                // Nothing retries its way back from this one; the next read
                // that goes through, once signed in again, starts it.
                poller?.let { it.cancel(); poller = null; pollStopped = true }
            }
            probeAbsentApp && e is AuspexError.Refused && e.status == AuspexApi.NOT_FOUND -> {
                val url = shipUrl
                val asked = api
                val grubbery = url != null && LatticeInstall.hasShell(http, url)
                // The probe is a wait: detached or moved on, it is of a ship no longer shown.
                if (api !== asked) return
                _availability.value =
                    if (grubbery) MailAvailability.NOT_FETCHED else MailAvailability.NO_GRUBBERY
                _error.value = null
            }
            else -> {
                _error.value = e.said()
                Log.w(TAG, "mail refresh failed", e)
                // Soon only for a ship that is down, back from a restart in
                // minutes. A slow one (a timeout, a 504) asked every few
                // seconds is only made slower; the poll asks it again.
                if (e is AuspexError.Unreachable && e.down) askAgainSoon()
            }
        }
    }

    @kotlin.concurrent.Volatile private var askAgain: Job? = null
    @kotlin.concurrent.Volatile private var askAgainMs = firstRetryMs

    /**
     * No answer: ask again soon, a little later each time, rather than at
     * the next poll ten minutes on. A ship back from a restart cleared the
     * line only then, and it read as stuck.
     */
    private fun askAgainSoon() {
        if (askAgain?.isActive == true) return
        val wait = askAgainMs
        askAgainMs = (wait * 2).coerceAtMost(MAX_RETRY_MS)
        askAgain = scope.launch {
            delay(jittered(wait))
            askAgain = null
            if (foreground) refresh()
        }
    }

    /** The listing line put away; the next read that fails says it again. */
    fun clearError() {
        _error.value = null
    }

    /** True while there is more of this view than we have asked for. */
    val hasMore: StateFlow<Boolean> = _page
        .map { p -> p != null && p.threads.size < p.total && p.threads.size < MAX_PAGE }
        .stateIn(scope, SharingStarted.Eagerly, false)

    /**
     * Ask for more of the same view.
     *
     * A longer first page rather than a second one appended: the ship
     * caps a listing at two hundred anyway, and re-reading is how every
     * other refresh works, so one shape covers both.
     */
    suspend fun loadMore() = gate.withLock {
        val a = api ?: return@withLock
        val have = _page.value?.threads?.size ?: return@withLock
        if (have >= MAX_PAGE) return@withLock
        read(a, have + AuspexApi.DEFAULT_PAGE)
    }

    // ---- filing to Lattice ---------------------------------------------

    /**
     * Publish a message or a whole thread to this ship's Lattice as a
     * gemtext note, and answer its urb:// address.
     *
     * Null when it did not land, with the reason in [error]. Lattice
     * lives in the same desk as auspex, so a ship with mail has it; a
     * failure here is a real failure rather than a missing app.
     *
     * The slug is derived from the title and a seed, so publishing the
     * same thread twice edits one note rather than piling up copies.
     */
    suspend fun publishToLattice(title: String, seed: String, gemtext: String): String? = scope.async {
        // On the repo scope, like sendMessage: leaving the thread while the
        // publish is in flight would otherwise cancel it on the screen scope.
        val url = shipUrl ?: return@async null
        val ship = ourShip ?: return@async null
        val slug = io.nisfeb.talon.urbit.LatticePublish.slug(title, seed)
        runSuspendCatching {
            io.nisfeb.talon.urbit.LatticePublish.publish(http, url, ship, slug, gemtext)
        }.onFailure {
            Log.w(TAG, "lattice publish failed", it)
            // In words: it showed the save's own text, a transport's included.
            _problem.value = "Could not file to Lattice: " + when {
                io.nisfeb.talon.util.isTransientNetworkError(it) || Regex("returned 50[234]$").containsMatchIn(it.message.orEmpty()) ->
                    "your node did not answer. Try again when it's back."
                else -> "your node did not keep it. Try again shortly."
            }
        }.getOrNull()
    }.await()

    // ---- one thread ----------------------------------------------------

    /** Read one thread. Null when it is gone, which the reader shows
     *  differently from a thread that failed to load. */
    suspend fun loadThread(id: String): MailThread? {
        val asked = api
        val t = call { a -> a.thread(id).also { if (api === a) _error.value = null } }
        // Of a ship since detached: not kept, nor is its absence a deletion.
        if (api !== asked) return t
        when {
            t != null -> {
                keepThread(t)
                files?.let { f -> withContext(ioDispatcher) { f.write(t) } }
            }
            // Gone, rather than out of reach: nothing of it stays on disk.
            _error.value == null -> forget(id)
        }
        return t
    }

    /**
     * Mark messages read, then re-read the listing.
     *
     * The refresh is the point, not politeness: a write answers when the
     * ship's writer accepts the poke, so the listing is the only thing
     * that can say the mark landed. Read marks are invisible to every
     * other client, so nothing else will ever tell us.
     */
    fun markRead(msgIds: List<String>, threadId: String) =
        act(threadId, { readState(msgIds, threadId, read = true) }) { it.markRead(threadId, msgIds) }

    /** Put a thread back to unread, so it stands out again on return.
     *  Also local, so this refreshes its own view like the rest. */
    fun markUnread(msgIds: List<String>, threadId: String) =
        act(threadId, { readState(msgIds, threadId, read = false) }) { it.markUnread(threadId, msgIds) }

    /**
     * Close messages to their header line on every client, or open them
     * again. A fold changes no listing row, so nothing is re-read after it.
     */
    fun setFolded(msgIds: List<String>, threadId: String, folded: Boolean) =
        act(threadId, {
            editThread(threadId) { t -> t.copy(folded = if (folded) (t.folded + msgIds).distinct() else t.folded - msgIds.toSet()) }
        }, relist = false) { if (folded) it.fold(threadId, msgIds) else it.unfold(threadId, msgIds) }

    private fun readState(msgIds: List<String>, threadId: String, read: Boolean) {
        editPages { _, p -> p.editRow(threadId) { it.copy(unread = !read) } }
        editThread(threadId) { t -> t.copy(messages = t.messages.map { m -> if (m.id in msgIds) m.copy(read = read) else m }) }
    }

    fun setArchived(threadId: String, archived: Boolean) = act(threadId, {
        editPages { key, p -> p.archived(key.view, threadId, archived) }
        editThread(threadId) { it.copy(archived = archived) }
    }) { it.setArchived(threadId, archived) }

    fun deleteThread(threadId: String) = act(threadId, {
        editPages { _, p -> p.without(threadId) }
        threadCache.update { it - threadId }
    }) { it.deleteThread(threadId); forget(threadId) }

    /** Ask the network for an attachment we do not hold. Throws [AuspexError.Unreachable], as [blob] does. */
    suspend fun fetchBlob(hash: String, from: String) {
        callOrDown { it.fetchBlob(hash, from) }
    }

    /**
     * An attachment's bytes, or null while this ship holds no copy. Our own
     * ship not answering is thrown, not null: read as "not here", the
     * network was asked and waited on, and the row said whoever holds it
     * may be offline, when it was the owner's ship that was.
     */
    suspend fun blob(hash: String, name: String, mime: String): Blob? = callOrDown { it.blob(hash, name, mime) }

    /** [call], with no answer from our own ship thrown rather than null. */
    private suspend fun <T> callOrDown(block: suspend (AuspexApi) -> T): T? {
        val a = api ?: return null
        return try {
            block(a)
        } catch (e: AuspexError) {
            onFailure(e)
            if (e is AuspexError.Unreachable) throw e
            null
        }
    }

    /**
     * Send, then re-read. True only when the ship accepted the poke;
     * that it applied is a thing only the refetch can show, which is why
     * one follows immediately rather than at the next tick.
     */
    suspend fun send(
        to: List<String>,
        subject: String,
        body: String,
        prev: String?,
        attachments: List<AttachRef>,
    ): Boolean {
        // A reply shows in its thread at once, as this ship's own message,
        // until the thread is read again; a refused send takes it back out.
        var optimistic: Pair<String, MailThread>? = null
        if (prev != null) {
            threadCache.value.values.firstOrNull { t -> t.messages.any { it.id == prev } }?.let { t ->
                optimistic = t.id to t
                val now = nowMs()
                editThread(t.id) {
                    it.copy(
                        messages = it.messages + MailMessage(
                            id = "local-$now-${localSeq++}", from = ourShip.orEmpty(), to = to, subject = subject, body = body,
                            sent = now, prev = prev, verdict = Verdict.VERIFIED, read = true,
                            attachments = attachments.map { a -> Attachment(name = a.name, mime = a.mime, hash = a.hash) },
                        ),
                    )
                }
            }
        }
        if (call { it.send(to, subject, body, prev, attachments) } == null) {
            // Only the thread the phantom reply went into goes back; a
            // refresh that landed while the send was out stays.
            optimistic?.let { (id, before) ->
                threadCache.update { it + (id to before) }
                _rollbacks.update { it + 1 }
            }
            return false
        }
        refresh()
        return true
    }

    /** A file going out with a message, uploaded before it is sent. */
    class Outgoing(val bytes: ByteArray, val name: String, val mime: String)

    /** A send under way: which message, and where it has got to. */
    data class Sending(val draftId: String, val subject: String, val stage: String)

    private val _outbox = MutableStateFlow<List<Sending>>(emptyList())

    /**
     * Sends under way, for a line on the list. The composer closes at
     * Send: it held the reading pane until the ship took the message, and
     * no other mail could be opened meanwhile.
     */
    val outbox: StateFlow<List<Sending>> = _outbox.asStateFlow()

    /** A message that did not go, whole: why, and its text and files, to open again. */
    class Unsent(val line: String, val draft: Draft, val files: List<Outgoing>)

    private val _unsent = MutableStateFlow<List<Unsent>>(emptyList())

    /**
     * Every message that did not go, oldest first. Its draft may not have
     * reached the ship either (a ship that is down takes no draft), and its
     * files never did: this is where they are kept. All of them, since two
     * sent to a ship that is down both fail, and the first is not to be
     * written over by the second.
     */
    val unsent: StateFlow<List<Unsent>> = _unsent.asStateFlow()

    /** [message] put away, opened again or dismissed. */
    fun dismiss(message: Unsent) {
        _unsent.update { it - message }
    }

    private val _problem = MutableStateFlow<String?>(null)

    /** How a message is named in a line about it: its subject, quoted, or "A message". */
    private fun named(subject: String) = subject.ifBlank { "A message" }.let { s -> if (s == "A message") s else "\"$s\"" }

    /**
     * Something asked of the ship that did not happen: an archive, label
     * or delete it refused, a draft that did not land, a thread not
     * filed. Its own line until dismissed: in [error] it was wiped by the
     * next read that went well, often before anyone saw it.
     */
    val problem: StateFlow<String?> = _problem.asStateFlow()

    fun clearProblem() {
        _problem.value = null
    }

    /**
     * Save, upload and send one message on the repo's scope, so that
     * leaving the composer does not stop it: on the composer's own scope,
     * leaving mid-send cancelled it, and the message sat in Drafts unsent.
     * The draft is saved first, so a send that fails leaves the message
     * in Drafts, and it is dropped once the ship takes the message.
     * [progress] is told where it is, for whoever is still watching. The
     * answer is null when it went, else why not, which is also left in
     * [unsent] for a composer no longer there to show it.
     */
    fun sendMessage(draft: Draft, files: List<Outgoing>, progress: (String?) -> Unit = {}): Deferred<String?> =
        scope.async {
            fun stage(s: String?) {
                progress(s)
                _outbox.update { list ->
                    list.filterNot { it.draftId == draft.id } +
                        listOfNotNull(s?.let { Sending(draft.id, draft.subject, it) })
                }
            }
            try { sendNow(draft, files, ::stage) } finally { stage(null) }
        }

    private suspend fun sendNow(draft: Draft, files: List<Outgoing>, progress: (String?) -> Unit): String? {
        progress("Saving")
        val errorBefore = _error.value
        fun why(fallback: String) = _error.value?.takeIf { it != errorBefore } ?: fallback
        var kept = false
        val problem = run {
            if (!saveDraft(draft)) return@run why("the message did not reach your node.")
            kept = true
            val refs = mutableListOf<AttachRef>()
            for ((i, f) in files.withIndex()) {
                progress("Uploading ${i + 1} of ${files.size}")
                val hash = runSuspendCatching { uploadBlob(f.bytes) }
                    .getOrElse { e ->
                        val why = (e as? AuspexError)?.said() ?: io.nisfeb.talon.util.readableReason(e.message)?.let { "$it." }
                        return@run "${f.name}: ${why ?: "the upload gave no reason."}"
                    }
                refs += AttachRef(name = f.name, mime = f.mime, hash = hash)
            }
            progress("Sending")
            if (!send(draft.to, draft.subject, draft.body, draft.prev, refs)) return@run why("your node did not take it.")
            runSuspendCatching { deleteDraft(draft.id) }
            null
        }
        return problem?.also {
            val line = "${named(draft.subject)} was not sent: $it" + if (kept) " It is in Drafts." else ""
            // One notice for a message, but not in place of a copy that holds files this one lacks.
            _unsent.update { list -> list.filterNot { it.draft.id == draft.id && (it.files.isEmpty() || files.isNotEmpty()) } + Unsent(line, draft, files) }
        }
    }

    /** Distinguishes two phantom replies minted inside one millisecond. */
    private var localSeq = 0

    /** Store one file, answering the address a send will name. */
    suspend fun uploadBlob(bytes: ByteArray): String {
        val a = api ?: error("not signed in")
        return a.uploadBlob(bytes)
    }

    /** One request against the ship, or null after [onFailure]. The
     *  inbox read path alone passes [probeAbsentApp]; everything else
     *  treats a 404 as an ordinary refusal. */
    private suspend fun <T> call(probeAbsentApp: Boolean = false, block: suspend (AuspexApi) -> T): T? {
        val a = api ?: return null
        return try {
            block(a)
        } catch (e: AuspexError) {
            if (api === a) onFailure(e, probeAbsentApp)
            null
        }
    }

    /** A write, and the re-read that shows it. False when the write failed. */
    private suspend fun mutate(refresh: suspend () -> Unit, block: suspend (AuspexApi) -> Unit): Boolean {
        call(block = block) ?: return false
        refresh()
        return true
    }

    /**
     * An action shows at once: [local] edits what is on screen, the write
     * goes to the ship in the background, and a refused write puts the
     * screen back as it was. Returns straight away, so a view that leaves
     * after the action does not cancel the write by leaving.
     *
     * [tid] is the one thread [local] touches, and the rollback puts
     * back only that thread and its listing rows — never a wholesale
     * snapshot, which would throw away a refresh that landed while the
     * write was out. [relist] re-reads the listing once the write lands,
     * which a write that changes no row can skip.
     */
    private fun act(tid: String?, local: () -> Unit, relist: Boolean = true, write: suspend (AuspexApi) -> Unit): Job {
        val threadBefore = tid?.let { threadCache.value[it] }
        val rowsBefore = tid?.let { id -> pageCache.value.mapValues { (_, p) -> p.rowAt(id) } }.orEmpty()
        val shownKey = pageKey()
        val shownRowBefore = tid?.let { id -> _page.value?.rowAt(id) }
        local()
        writesOut.update { it + 1 }
        return scope.launch {
            try {
                val a = api ?: return@launch
                try {
                    write(a)
                } catch (e: AuspexError) {
                    // A 404 on a write is the thing being written to having
                    // gone -- a thread another client deleted -- not the nexus
                    // being absent. onFailure reads every 404 as the latter and
                    // replaced the whole inbox with an install prompt. Refresh
                    // instead, which drops the vanished row.
                    if (e is AuspexError.Refused && e.status == AuspexApi.NOT_FOUND) {
                        refresh()
                        return@launch
                    }
                    if (tid != null) {
                        // Only what local() touched goes back. Anything a
                        // refresh landed meanwhile is newer than the snapshot
                        // and stays.
                        if (threadBefore != null) threadCache.update { it + (tid to threadBefore) }
                        pageCache.update { m -> m.mapValues { (k, p) -> p.restoring(tid, rowsBefore[k]) } }
                        if (pageKey() == shownKey) {
                            _page.value?.let { _page.value = it.restoring(tid, shownRowBefore) }
                        }
                        _rollbacks.update { it + 1 }
                    }
                    // Signed out is the whole app's state; anything else is
                    // this one write, said until dismissed.
                    if (e.isSignedOut) onFailure(e) else _problem.value =
                        if (e is AuspexError.Unreachable) e.said() + " That was not done." else "Your node did not do that: ${e.said()}"
                    return@launch
                }
                if (relist) relistSoon()
            } finally {
                writesOut.update { it - 1 }
            }
        }
    }

    /** Writes sent and not yet answered. */
    private val writesOut = MutableStateFlow(0)
    /** Bumped for each read asked of [relistSoon]; [relister] answers the latest. */
    private val relistAsked = MutableStateFlow(0L)

    // One worker, restarted by each ask: writes finish on several threads
    // at once, and a timer job swapped by each of them was not atomic, so
    // two survived and the listing was read twice.
    private val relister = scope.launch {
        relistAsked.collectLatest { n ->
            if (n == 0L) return@collectLatest
            // After the last write is answered, not a fixed time after the
            // first: a slow one would otherwise land after the read.
            writesOut.first { it == 0 }
            delay(RELIST_AFTER_MS)
            refresh()
        }
    }

    /**
     * Re-read the listing once the writes have settled: one read for a
     * burst (threads opened one after another, a selection archived)
     * rather than one per write, each seconds of the ship's one thread
     * and each holding the gate a folder switch then waited behind.
     */
    private fun relistSoon() = relistAsked.update { it + 1 }

    // ---- several threads at once ---------------------------------------

    /**
     * Do [each] to every thread in [ids] (a selection): each shows at
     * once and is written behind it, a refused one goes back as it was,
     * and the listing is read once when they are all in. On this repo's
     * scope, so leaving the screen does not stop it halfway. [done] is
     * said if any were refused: "3 of 10 were not archived".
     */
    private fun many(ids: Collection<String>, done: String, each: suspend (String) -> Job?): Job = scope.launch {
        val before = _rollbacks.value
        ids.toList().mapNotNull { each(it) }.joinAll()
        val refused = _rollbacks.value - before
        if (refused > 0) _problem.value = "$refused of ${ids.size} were not $done; they are back as they were."
        relistSoon()
    }

    /** Archive the threads, or bring them back. */
    fun archiveMany(ids: Collection<String>, archived: Boolean): Job =
        many(ids, if (archived) "archived" else "brought back") { id ->
            act(id, {
                editPages { key, p -> p.archived(key.view, id, archived) }
                editThread(id) { it.copy(archived = archived) }
            }, relist = false) { it.setArchived(id, archived) }
        }

    /** Delete the threads. */
    fun deleteMany(ids: Collection<String>): Job =
        many(ids, "deleted") { id ->
            act(id, {
                editPages { _, p -> p.without(id) }
                threadCache.update { it - id }
            }, relist = false) { it.deleteThread(id); forget(id) }
        }

    /**
     * Mark the threads read, or unread. The ship marks messages, not
     * threads, and a listing row names none, so a thread not already
     * here is read for its messages first: every unread one to mark read,
     * the newest to mark unread, as the reader does.
     */
    fun markManyRead(ids: Collection<String>, read: Boolean): Job =
        many(ids, if (read) "marked read" else "marked unread") { id ->
            // A reply since the thread was read leaves the copy here with
            // nothing unread while its row says unread, and the mark did
            // nothing: that copy is read again.
            val cached = threadCache.value[id]
            val stale = read && cached != null && cached.messages.none { !it.read } &&
                pageCache.value.values.any { p -> p.threads.any { it.id == id && it.unread } }
            val t = cached?.takeUnless { stale } ?: loadThread(id) ?: return@many null
            val msgs = if (read) t.messages.filter { !it.read }.map { it.id }
            else listOfNotNull(t.messages.maxByOrNull { it.sent }?.id)
            if (msgs.isEmpty()) return@many null
            act(id, { readState(msgs, id, read) }, relist = false) {
                if (read) it.markRead(id, msgs) else it.markUnread(id, msgs)
            }
        }

    // ---- labels, filters, lists ----------------------------------------

    private val _query = MutableStateFlow("")

    /** What the listing is searching for, or empty. */
    val query: StateFlow<String> = _query.asStateFlow()

    /** The folder a search started from, which clearing it goes back to. */
    private var beforeSearch: MailFolder = MailFolder.View(MailView.INBOX)

    /**
     * Search, which the ship runs over subjects, bodies and rendered
     * senders, case-insensitively.
     *
     * It leaves the current mailbox on purpose: an archived forgery is
     * exactly the thing somebody searches for, and a search that only
     * looked where they already were would not find it.
     */
    fun search(q: String) {
        val trimmed = q.trim()
        if (_query.value == trimmed) return
        if (_query.value.isEmpty()) beforeSearch = _folder.value
        _query.value = trimmed
        _folder.value = if (trimmed.isEmpty()) beforeSearch else MailFolder.View(MailView.ALL)
        val key = pageKey()
        _page.value = pageCache.value[key]
        scope.launch { restore(key); refresh() }
    }

    private val _rules = MutableStateFlow<List<Rule>>(emptyList())
    val rules: StateFlow<List<Rule>> = _rules.asStateFlow()

    private val _lists = MutableStateFlow<List<MailingList>>(emptyList())
    val lists: StateFlow<List<MailingList>> = _lists.asStateFlow()

    /** Every label the current page mentions. The ship keeps no index
     *  of them, so the listing is where they come from. */
    val knownLabels: StateFlow<List<String>> = _page
        .map { page -> page?.threads.orEmpty().flatMap { it.labels }.distinct().sorted() }
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    fun setLabel(threadId: String, label: String, add: Boolean) = act(threadId, {
        editPages { key, p ->
            if (!add && key.view == MailView.LABEL && key.label == label) p.without(threadId)
            else p.editRow(threadId) { r -> r.copy(labels = if (add) (r.labels + label).distinct() else r.labels - label) }
        }
        editThread(threadId) { t -> t.copy(labels = if (add) (t.labels + label).distinct() else t.labels - label) }
    }) { it.setLabel(threadId, label, add) }

    suspend fun refreshRules() {
        call { a -> a.rules().let { v -> if (api === a) _rules.value = v } }
    }

    /**
     * [block] on this repo's scope, awaited. A filter or list saved from the
     * organise sheet ran on the sheet's scope, and closing the sheet while a
     * busy ship held the write cancelled it. A failure is caught inside and
     * thrown here: an async that fails takes a scope with a plain Job with it.
     */
    private suspend fun <T> carry(block: suspend () -> T): T = scope.async { runSuspendCatching { block() } }.await().getOrThrow()

    suspend fun saveRule(r: Rule) = carry { mutate(::refreshRules) { it.saveRule(r) } }

    suspend fun deleteRule(id: String) = carry { mutate(::refreshRules) { it.deleteRule(id) } }

    suspend fun refreshLists() {
        call { a -> a.lists().let { v -> if (api === a) _lists.value = v } }
    }

    suspend fun saveList(l: MailingList) = carry { mutate(::refreshLists) { it.saveList(l) } }

    suspend fun deleteList(name: String) = carry { mutate(::refreshLists) { it.deleteList(name) } }

    // ---- drafts --------------------------------------------------------

    private val _drafts = MutableStateFlow<List<Draft>>(emptyList())
    val drafts: StateFlow<List<Draft>> = _drafts.asStateFlow()

    suspend fun refreshDrafts() {
        call { a -> a.drafts().let { v -> if (api === a) _drafts.value = v } }
    }

    /** Store a draft. The id comes from the caller and stays the same
     *  across saves, so the second save overwrites the first. */
    suspend fun saveDraft(d: Draft): Boolean = mutate(::refreshDrafts) { it.saveDraft(d) }

    /**
     * Save a draft from somewhere that cannot wait for it: a screen on
     * its way out of composition, whose own scope dies with it. The
     * repo's scope outlives every screen, so the save still lands.
     */
    fun keepDraft(d: Draft, files: List<Outgoing> = emptyList()) {
        scope.launch {
            // A save that does not land is kept with what did not go, to
            // open again: said to be "still here", it was in neither Drafts
            // nor anywhere the list could open it, and was lost.
            val ok = runSuspendCatching { saveDraft(d) }.getOrDefault(false)
            if (!ok) {
                val line = "${named(d.subject)} was not saved: the draft did not reach your node. It is kept here until Groundwire closes."
                _unsent.update { list -> list.filterNot { it.draft.id == d.id } + Unsent(line, d, files) }
            } else if (files.isNotEmpty()) {
                // Auspex's drafts hold no files: opened from Drafts later,
                // the message had silently lost them.
                val line = "${named(d.subject)} is in Drafts without its ${if (files.size == 1) "file" else "files"}: a draft can't hold them. The whole of it is kept here until Groundwire closes."
                _unsent.update { list -> list.filterNot { it.draft.id == d.id } + Unsent(line, d, files) }
            }
        }
    }

    /** Drop a draft from a screen on its way out, like [keepDraft]. */
    fun dropDraft(id: String) {
        scope.launch { runSuspendCatching { deleteDraft(id) } }
    }

    /** Thrown away or sent, so the copy kept here ([unsent]) goes with it. */
    suspend fun deleteDraft(id: String): Boolean {
        _unsent.update { list -> list.filterNot { it.draft.id == id } }
        return mutate(::refreshDrafts) { it.deleteDraft(id) }
    }

    // ---- the timer -----------------------------------------------------

    /**
     * Trigger one. Ten minutes, jittered, because a pier restart drops
     * every client at once and a fixed interval marches them all back on
     * the same tick.
     *
     * This costs the user's own ship one authenticated read per tick and
     * fans out to nobody, which is why a poll is the right shape here and
     * was the wrong shape for party-line presence.
     */
    private fun startPolling(readFirst: Boolean = true) {
        poller?.cancel()
        poller = scope.launch {
            if (readFirst) {
                restore(pageKey())
                refresh()
            }
            while (isActive) {
                delay(jittered(pollIntervalMs))
                if (foreground && _availability.value != MailAvailability.SIGNED_OUT) refreshForNews()
            }
        }
    }

    /** A signed-out answer stopped the poll; the next read that goes through starts it again. */
    @kotlin.concurrent.Volatile private var pollStopped = false

    companion object {
        private const val TAG = "MailRepo"

        /** The inbox as it arrives: no label, no search. */
        private val INBOX = PageKey(MailView.INBOX, null, "")

        /** Threads kept for a quick return; the oldest read goes first. */
        private const val THREAD_CACHE = 40

        /** Mail is considered correspondence, not chat. The refresh
         *  control covers the case where the reader knows better. */
        const val DEFAULT_POLL_MS = 10 * 60 * 1000L

        /** The least time between two reads on coming back to the app. */
        const val FOCUS_FRESH_MS = 60 * 1000L
        const val FIRST_RETRY_MS = 15_000L
        private const val MAX_RETRY_MS = 2 * 60_000L

        /** How long the listing waits after a write before it is read again. */
        const val RELIST_AFTER_MS = 1_500L

        /** The ship's own ceiling on a listing. Asking past it answers
         *  the same page, so the control has to stop here and say so. */
        const val MAX_PAGE = 200
    }
}

/**
 * A mailbox in the sidebar. The ship's own views, the local drafts
 * store, and a label used as a folder — which is what a label is, once
 * you can click it.
 */
sealed interface MailFolder {
    data class View(val view: MailView) : MailFolder
    data object Drafts : MailFolder
    data class Label(val name: String) : MailFolder
}

/**
 * Open a mail composer addressed to a ship, from anywhere in the app.
 *
 * Null where this ship has no mail app, and every consumer treats null
 * as "do not offer it". A control that cannot work is worse than one
 * that is not there, and a profile sheet three screens deep should not
 * have to be handed the plumbing to know that.
 */
val LocalMailTo = androidx.compose.runtime.staticCompositionLocalOf<((String) -> Unit)?> { null }

/**
 * Install the desk mail lives in, on the viewer's own ship, and wait
 * for it to arrive. Null where the host cannot do it.
 *
 * A composition local for the same reason [LocalMailTo] is one: the
 * place that needs to offer this is an empty state several screens
 * deep, and it should not have to be handed a ship URL and a poke
 * function to say one sentence.
 */
val LocalGrubberyInstall =
    androidx.compose.runtime.staticCompositionLocalOf<(suspend () -> Result<Unit>)?> { null }

/** A listing without one thread, and one fewer in its total. */
internal fun InboxPage.without(id: String): InboxPage =
    if (threads.none { it.id == id }) this else copy(threads = threads.filter { it.id != id }, total = (total - 1).coerceAtLeast(0))

/** Where a row sits in this listing, and the row — or null when it is not here. */
private fun InboxPage.rowAt(id: String): Pair<Int, InboxEntry>? =
    threads.indexOfFirst { it.id == id }.let { if (it < 0) null else it to threads[it] }

/**
 * A listing with one row put back the way [before] remembers: replaced
 * where it still sits, re-seated at its old place where an optimistic
 * edit took it out, and left alone where it never was — a row that
 * turned up meanwhile is a refresh's news, not a rollback's to take.
 */
internal fun InboxPage.restoring(id: String, before: Pair<Int, InboxEntry>?): InboxPage {
    val at = threads.indexOfFirst { it.id == id }
    return when {
        before == null -> this
        at >= 0 -> copy(threads = threads.mapIndexed { i, r -> if (i == at) before.second else r })
        else -> copy(
            threads = threads.toMutableList().apply { add(before.first.coerceIn(0, size), before.second) },
            total = total + 1,
        )
    }
}

/** A listing with one row changed. */
internal fun InboxPage.editRow(id: String, f: (InboxEntry) -> InboxEntry): InboxPage =
    copy(threads = threads.map { if (it.id == id) f(it) else it })

/**
 * What archiving or unarchiving a thread does to a listing of [view]: it
 * leaves the inbox or the archive it no longer belongs in, and anywhere
 * else it only says so.
 */
internal fun InboxPage.archived(view: MailView, threadId: String, archived: Boolean): InboxPage = when {
    view == MailView.INBOX && archived -> without(threadId)
    view == MailView.ARCHIVED && !archived -> without(threadId)
    else -> editRow(threadId) { it.copy(archived = archived) }
}

/**
 * Unread threads on the inbox's first page, as the folder list shows
 * them, or null for none. "+" when that whole page is unread and more of
 * the inbox lies past it.
 * ponytail: counts the first page only; ask the ship for an unread total
 * if a count past it ever matters.
 */
internal fun inboxUnreadLabel(page: InboxPage?): String? =
    inboxUnreadBadge(page)?.let { if (it.more) "${it.count}+" else "${it.count}" }

/** The same count for the menu; null where nothing is unread or the ship has not answered. */
internal fun inboxUnreadBadge(page: InboxPage?): io.nisfeb.talon.ui.NavBadge? {
    val threads = page?.threads ?: return null
    val n = threads.count { it.unread }
    if (n == 0) return null
    return io.nisfeb.talon.ui.NavBadge(n, more = n == threads.size && threads.size < page.total)
}
