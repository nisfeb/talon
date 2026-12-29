package io.nisfeb.talon.mail

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteReadChannel
import io.nisfeb.talon.data.MailRowDao
import io.nisfeb.talon.data.MailRowEntity
import kotlinx.coroutines.*
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * What the mailbox does when the ship answers, and what it concludes
 * when it does not. The distinctions here are the ones a user sees as
 * different sentences: no mail app, an out-of-date one, a dead session,
 * and a mailbox that is simply empty.
 */
class MailRepoTest {

    private val emptyPage =
        """{"total":0,"offset":0,"limit":50,"view":"inbox","threads":[]}"""

    private fun repo(
        scope: CoroutineScope,
        respond: (String) -> Pair<Int, String>,
    ): MailRepo {
        val http = HttpClient(
            MockEngine { req ->
                val (code, body) = respond(req.url.encodedPath)
                if (code == 200) {
                    respond(
                        ByteReadChannel(body),
                        HttpStatusCode.OK,
                        headersOf("Content-Type", "application/json"),
                    )
                } else {
                    respondError(HttpStatusCode.fromValue(code), body)
                }
            },
        )
        // A poll interval far past the test, so only explicit refreshes run.
        return MailRepo(http, scope, pollIntervalMs = 60 * 60 * 1000L)
    }

    private fun <T> withRepo(
        respond: (String) -> Pair<Int, String>,
        block: suspend (MailRepo) -> T,
    ): T {
        val scope = CoroutineScope(SupervisorJob())
        return try {
            runBlocking { block(repo(scope, respond)) }
        } finally {
            scope.cancel()
        }
    }

    /** Wait for the poller's opening read to finish. */
    private suspend fun settle(r: MailRepo) {
        repeat(200) {
            kotlinx.coroutines.delay(20)
            if (!r.loading.value && r.page.value != null) return
        }
    }

    // A detach clears what the last ship showed. A read already out when it
    // came was answered afterwards, and wrote that ship's listing back.
    @Test
    fun `a read in flight when mail is detached does not write back after it`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob())
        try {
            val asked = kotlinx.coroutines.CompletableDeferred<Unit>()
            val answer = kotlinx.coroutines.CompletableDeferred<Unit>()
            val http = HttpClient(
                MockEngine {
                    asked.complete(Unit)
                    answer.await()
                    respond(ByteReadChannel(emptyPage), HttpStatusCode.OK, headersOf("Content-Type", "application/json"))
                },
            )
            val r = MailRepo(http, scope, pollIntervalMs = 60 * 60 * 1000L)
            r.attach("https://ship.test", poll = false)
            val read = scope.launch { r.refresh(asked = true) }
            asked.await()
            r.detach()
            answer.complete(Unit)
            read.join()
            assertNull(r.page.value, "the old ship's listing came back after detach")
            assertEquals(MailAvailability.UNKNOWN, r.availability.value)
            assertTrue(!r.loading.value)
        } finally {
            scope.cancel()
        }
    }

    // Signed in as another ship, the mailbox is that ship's: who we are,
    // and the drafts, filters and lists, are not the last ship's.
    @Test
    fun `attached to another ship after detach, nothing of the first ship stays`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob())
        try {
            val http = HttpClient(
                MockEngine { req ->
                    val bus = req.url.host == "bus.test"
                    val body = when {
                        req.url.encodedPath.endsWith("/api/whoami") -> if (bus) """{"ship":"~bus"}""" else """{"ship":"~zod"}"""
                        req.url.encodedPath.endsWith("/api/drafts") -> if (bus) "[]" else """[{"id":"d1","subject":"zod's"}]"""
                        else -> emptyPage
                    }
                    respond(ByteReadChannel(body), HttpStatusCode.OK, headersOf("Content-Type", "application/json"))
                },
            )
            val r = MailRepo(http, scope, pollIntervalMs = 60 * 60 * 1000L)
            r.attach("https://zod.test", poll = false)
            r.refresh()
            r.refreshDrafts()
            assertEquals("~zod", r.ourShip)
            assertEquals(1, r.drafts.value.size)
            r.detach()
            r.attach("https://bus.test", poll = false)
            assertTrue(r.drafts.value.isEmpty(), "the first ship's drafts still shown")
            r.refresh()
            assertEquals("~bus", r.ourShip)
        } finally {
            scope.cancel()
        }
    }

    // A loop's run builds its own mail and calendar, then detaches them.
    // Detached, they still ran: the mail's relister and its listing's
    // flows, on the process scope, one more set for every scheduled run.
    @Test
    fun `a run's own mail and calendar end with the run, detached or not`() = runBlocking {
        val process = CoroutineScope(SupervisorJob())
        fun live() = process.coroutineContext[kotlinx.coroutines.Job]!!.children.count { it.isActive }
        val shipNot = { HttpClient(MockEngine { respondError(HttpStatusCode.NotFound, "") }) }
        MailRepo(shipNot(), process).apply { attach("https://ship.test"); detach() }
        assertTrue(live() > 0, "the leak this guards against: a detached repo on the process scope runs on")
        process.coroutineContext[kotlinx.coroutines.Job]!!.children.forEach { it.cancel() }
        io.nisfeb.talon.ai.withRunScope(process) { run ->
            MailRepo(shipNot(), run).apply { attach("https://ship.test") }.detach()
            io.nisfeb.talon.calendar.CalendarRepo(shipNot(), run).apply { attach("https://ship.test") }.detach()
        }
        kotlinx.coroutines.withTimeout(5_000) { while (live() > 0) kotlinx.coroutines.delay(10) }
        process.cancel()
    }

    @Test
    fun `a ship with no grubbery is told apart from one whose shell has not fetched mail`() {
        // The nexus is absent, and so is the shell: no grubbery.
        withRepo({ path ->
            if (path.endsWith("desks/stock")) 404 to "" else 404 to """{"error":"not found"}"""
        }) { r ->
            r.attach("https://ship.example")
            r.refresh()
            assertEquals(MailAvailability.NO_GRUBBERY, r.availability.value)
        }
        // The nexus is absent but the shell answers: grubbery is here, its mail desk is not.
        withRepo({ path ->
            if (path.endsWith("desks/stock")) 200 to "{}" else 404 to """{"error":"not found"}"""
        }) { r ->
            r.attach("https://ship.example")
            r.refresh()
            assertEquals(MailAvailability.NOT_FETCHED, r.availability.value)
        }
    }

    @Test
    fun `a dead session says so and is never read as a missing app`() =
        withRepo({ 403 to """{"error":"forbidden"}""" }) { r ->
            r.attach("https://ship.example")
            r.refresh()
            assertEquals(MailAvailability.SIGNED_OUT, r.availability.value)
            assertTrue(r.error.value!!.contains("Signed out"))
        }

    @Test
    fun `a refusal is reported in the ship's own words`() =
        withRepo({ 400 to """{"error":"limit is not a number"}""" }) { r ->
            r.attach("https://ship.example")
            r.refresh()
            assertEquals("limit is not a number", r.error.value)
            assertEquals(MailAvailability.UNKNOWN, r.availability.value)
        }

    @Test
    fun `an unreadable answer is not a missing app either`() = withRepo({ 200 to "not json" }) { r ->
        r.attach("https://ship.example")
        r.refresh()
        assertTrue(r.error.value!!.contains("could not read"))
        assertEquals(MailAvailability.UNKNOWN, r.availability.value)
    }

    @Test
    fun `one selection drives the view and the label together`() =
        withRepo({ 200 to emptyPage }) { r ->
            r.attach("https://ship.example")
            r.refresh()
            assertEquals(MailFolder.View(MailView.INBOX), r.folder.value)

            r.selectFolder(MailFolder.View(MailView.ARCHIVED))
            assertEquals(MailFolder.View(MailView.ARCHIVED), r.folder.value)

            // A label is a folder: one value, nothing kept in step by hand.
            r.selectFolder(MailFolder.Label("work"))
            assertEquals(MailFolder.Label("work"), r.folder.value)

            r.selectFolder(MailFolder.View(MailView.INBOX))
            assertEquals(MailFolder.View(MailView.INBOX), r.folder.value, "leaving a label clears the filter with it")
        }

    // On a desktop every focus that came back was a read of the ship, and
    // two with a folder other than the inbox open: the listing, and the
    // inbox beside it, asked of a ship that had just not answered.
    @Test
    fun `coming back reads the mailbox at most once a minute and not the inbox beside a listing that failed`() = runBlocking {
        val asked = java.util.concurrent.CopyOnWriteArrayList<String>()
        val down = java.util.concurrent.atomic.AtomicBoolean(false)
        val scope = CoroutineScope(SupervisorJob())
        fun mail(focusFreshMs: Long) = MailRepo(
            HttpClient(MockEngine { req ->
                // The listings alone: whoami is asked again on each read here.
                if (!req.url.encodedPath.endsWith("/whoami")) asked += req.url.encodedPath + "?" + req.url.encodedQuery
                if (down.get()) respondError(HttpStatusCode.BadGateway, "<html><body>502 Bad Gateway</body></html>")
                else respond(ByteReadChannel(emptyPage), HttpStatusCode.OK, headersOf("Content-Type", "application/json"))
            }),
            scope, pollIntervalMs = 60 * 60 * 1000L, focusFreshMs = focusFreshMs,
        ).also { it.attach("https://ship.example") }
        try {
            val r = mail(focusFreshMs = 60_000)
            settle(r)
            r.selectFolder(MailFolder.View(MailView.ARCHIVED))
            kotlinx.coroutines.delay(300)
            asked.clear()
            r.setForeground(false)
            r.setForeground(true)
            kotlinx.coroutines.delay(300)
            assertEquals(emptyList(), asked.toList(), "read a moment ago: nothing asked")

            val again = mail(focusFreshMs = 0)
            settle(again)
            again.selectFolder(MailFolder.View(MailView.ARCHIVED))
            kotlinx.coroutines.delay(300)
            asked.clear()
            again.setForeground(false)
            again.setForeground(true)
            kotlinx.coroutines.delay(300)
            assertEquals(2, asked.size, "the listing and the inbox beside it: $asked")
            down.set(true)
            asked.clear()
            again.setForeground(false)
            again.setForeground(true)
            kotlinx.coroutines.delay(300)
            assertEquals(1, asked.size, "the listing alone, from a ship that did not answer it: $asked")
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `detaching forgets the mailbox`() = withRepo({ 200 to emptyPage }) { r ->
        r.attach("https://ship.example")
        r.refresh()
        r.detach()
        assertNull(r.page.value)
        assertEquals(MailAvailability.UNKNOWN, r.availability.value)
        r.refresh()
        assertNull(r.page.value, "a detached mailbox does not talk to a ship")
    }

    @Test
    fun `searching leaves the current mailbox`() = withRepo({ 200 to emptyPage }) { r ->
        r.attach("https://ship.example")
        r.selectFolder(MailFolder.View(MailView.ARCHIVED))
        r.search("invoice")
        // An archived forgery is exactly what somebody searches for, so a
        // search that only looked where they already were would not find it.
        assertEquals(MailFolder.View(MailView.ALL), r.folder.value)
        assertEquals("invoice", r.query.value)
    }

    @Test
    fun `clearing a search goes back to the mailbox it began in`() = withRepo({ 200 to emptyPage }) { r ->
        r.attach("https://ship.example")
        r.selectFolder(MailFolder.View(MailView.ARCHIVED))
        r.search("inv")
        r.search("invoice")
        r.search("")
        assertEquals(MailFolder.View(MailView.ARCHIVED), r.folder.value)
    }

    @Test
    fun `picking a mailbox ends the search`() = withRepo({ 200 to emptyPage }) { r ->
        r.attach("https://ship.example")
        r.search("invoice")
        r.selectFolder(MailFolder.View(MailView.INBOX))
        assertEquals("", r.query.value)
    }

    @Test
    fun `more is offered only while the ship has more to give`() {
        val one = """{"total":80,"offset":0,"limit":50,"view":"inbox","threads":[
            {"id":"0v1","subject":"s","from":"~zod","snippet":"","verdict":"verified",
             "forged":false,"count":1,"last":1,"unread":false,"participants":[],
             "unreadable":0,"archived":false,"labels":[]}]}"""
        withRepo({ 200 to one }) { r ->
            r.attach("https://ship.example")
            r.refresh()
            settle(r)
            assertTrue(r.hasMore.value, "one of eighty shown means there is more")
        }
        withRepo({ 200 to emptyPage }) { r ->
            r.attach("https://ship.example")
            r.refresh()
            settle(r)
            assertEquals(false, r.hasMore.value, "nothing to show, nothing more")
        }
    }

    // ---- a ship that goes away while a read is out ----

    private val emptyInbox = """{"total":0,"offset":0,"limit":50,"view":"inbox","threads":[]}"""
    private fun listing(id: String) = """{"total":1,"offset":0,"limit":50,"view":"inbox","threads":[
        {"id":"$id","subject":"s$id","from":"~nec","snippet":"","verdict":"verified","forged":false,"count":1,"last":5,
        "unread":true,"participants":["~nec"],"unreadable":0,"archived":false,"labels":[]}]}"""

    /** Holds the first request to zod whose path ends with [hold]. */
    private inner class Rig(hold: String, held: Pair<Int, String>, rows: MailRowDao? = null, zodInbox: String = emptyInbox) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val asked = CompletableDeferred<Unit>()
        val go = CompletableDeferred<Unit>()
        val hits = java.util.concurrent.CopyOnWriteArrayList<String>()
        val http = HttpClient(MockEngine { req ->
            val p = req.url.encodedPath; val zod = req.url.host == "zod.test"
            hits += "${req.method.value} ${req.url.host} $p"
            val (c, b) = if (zod && p.endsWith(hold)) { asked.complete(Unit); go.await(); held }
            else 200 to when {
                p.endsWith("/api/whoami") -> if (zod) """{"ship":"~zod"}""" else """{"ship":"~bus"}"""
                p.endsWith("/api/drafts") || p.endsWith("/api/rules") || p.endsWith("/api/lists") -> "[]"
                else -> if (zod) zodInbox else listing("bus1")
            }
            respond(ByteReadChannel(b), HttpStatusCode.fromValue(c), headersOf("Content-Type", "application/json"))
        })
        val r = MailRepo(http, scope, pollIntervalMs = 3_600_000L, rows = rows, focusFreshMs = 0L)
    }
    private fun run(rig: Rig, b: suspend Rig.() -> Unit) = runBlocking { try { withTimeout(15_000) { rig.b() } } finally { rig.scope.cancel() } }

    @Test fun `a whoami answered after a switch of ship leaves the new ship alone`() = run(Rig("/api/whoami", 200 to """{"ship":"~zod"}""", zodInbox = listing("zod1"))) {
        val fired = java.util.concurrent.CopyOnWriteArrayList<Any>()
        r.onNewMail = { l -> l.forEach { n -> fired.add(n) } }
        r.attach("https://zod.test", poll = false)
        val read = scope.launch { r.refresh() }
        asked.await(); r.detach(); r.attach("https://bus.test", poll = false)
        go.complete(Unit); read.join()
        r.refresh(); r.refresh()
                assertEquals("~bus", r.ourShip); assertTrue(fired.isEmpty(), "old backlog announced: $fired")
    }

    @Test fun `drafts answered after a switch of ship are dropped`() = run(Rig("/api/drafts", 200 to """[{"id":"d1","subject":"zod's"}]""")) {
        r.attach("https://zod.test", poll = false)
        val read = scope.launch { r.refreshDrafts() }
        asked.await(); r.detach(); r.attach("https://bus.test", poll = false)
        go.complete(Unit); read.join()
        assertEquals(emptyList(), r.drafts.value.map { it.subject })
    }

    private class SlowDao : MailRowDao {
        val storing = CompletableDeferred<Unit>(); val go = CompletableDeferred<Unit>()
        override suspend fun listing(listing: String) = emptyList<MailRowEntity>()
        override suspend fun clear(listing: String) { storing.complete(Unit); go.await() }
        override suspend fun insert(rows: List<MailRowEntity>) {}
        override suspend fun dropThread(threadId: String) {}
    }
    @Test fun `a detach while the page is written to disk leaves nothing shown`() { val dao = SlowDao(); run(Rig("/none", 200 to "", dao, listing("zod1"))) {
        r.attach("https://zod.test", poll = false)
        val read = scope.launch { r.refresh() }
        dao.storing.await(); r.detach(); dao.go.complete(Unit); read.join()
        assertNull(r.page.value); assertEquals(MailAvailability.UNKNOWN, r.availability.value)
    } }

    @Test fun `the app probe answered after detach writes nothing`() = run(Rig("desks/stock", 404 to "", zodInbox = "")) {
        // zod's inbox is 404
        val h = HttpClient(MockEngine { req ->
            if (req.url.encodedPath.endsWith("desks/stock")) { asked.complete(Unit); go.await() }
            respondError(HttpStatusCode.NotFound, "")
        })
        val m = MailRepo(h, scope, pollIntervalMs = 3_600_000L)
        m.attach("https://zod.test", poll = false)
        val read = scope.launch { m.refresh() }
        asked.await(); m.detach(); go.complete(Unit); read.join()
        assertEquals(MailAvailability.UNKNOWN, m.availability.value)
    }


            @Test fun `drafts open across a re-login to the same ship are read again`() = run(Rig("/none", 200 to "")) {
        val h = HttpClient(MockEngine { req ->
            val p = req.url.encodedPath
            respond(ByteReadChannel(if (p.endsWith("/api/drafts")) """[{"id":"d1","subject":"mine"}]""" else if (p.endsWith("whoami")) """{"ship":"~zod"}""" else emptyInbox),
                HttpStatusCode.OK, headersOf("Content-Type", "application/json"))
        })
        val m = MailRepo(h, scope, pollIntervalMs = 3_600_000L)
        m.attach("https://zod.test"); m.selectFolder(MailFolder.Drafts)
        while (m.drafts.value.isEmpty()) delay(10)
        m.detach(); m.attach("https://zod.test")
        m.selectFolder(MailFolder.Drafts); delay(1500)
        assertEquals(1, m.drafts.value.size, "Drafts open shows none after a re-login to the same ship")
    }

    @Test fun `rules and lists answered after a switch of ship are dropped`() {
        for (which in listOf("rules", "lists")) run(Rig("/api/$which", 200 to if (which == "rules") """[{"id":"r1","subject":"zods"}]""" else """[{"name":"zods","members":[]}]""")) {
            r.attach("https://zod.test", poll = false)
            val read = scope.launch { if (which == "rules") r.refreshRules() else r.refreshLists() }
            asked.await(); r.detach(); r.attach("https://bus.test", poll = false)
            go.complete(Unit); read.join()
            assertTrue(r.rules.value.isEmpty() && r.lists.value.isEmpty(), "$which of the old ship shown: ${r.rules.value} ${r.lists.value}")
        }
    }

    @Test fun `an inbox read answered after detach is not cached`() = run(Rig("/api/inbox", 200 to listing("zod1"))) {
        r.attach("https://zod.test", poll = false)
        val read = scope.launch { r.refresh() }
        asked.await(); r.detach(); go.complete(Unit); read.join()
        assertNull(r.inbox.value, "the old ship's inbox cached after detach")
    }

    @Test fun `a read refused after detach does not sign anything out`() = run(Rig("/api/inbox", 403 to """{"error":"forbidden"}""")) {
        r.attach("https://zod.test", poll = false)
        val read = scope.launch { r.refresh() }
        asked.await(); r.detach(); go.complete(Unit); read.join()
        assertEquals(MailAvailability.UNKNOWN, r.availability.value)
    }

    private class InboxSlowDao : MailRowDao {
        val storing = CompletableDeferred<Unit>(); val go = CompletableDeferred<Unit>()
        override suspend fun listing(listing: String) = emptyList<MailRowEntity>()
        override suspend fun clear(listing: String) { if (listing == "inbox") { storing.complete(Unit); go.await() } }
        override suspend fun insert(rows: List<MailRowEntity>) {}
        override suspend fun dropThread(threadId: String) {}
    }

    @Test fun `a detach while the inbox read beside another folder is stored seeds no baseline`() {
        val dao = InboxSlowDao()
        run(Rig("/none", 200 to "", dao, listing("zod1"))) {
            val fired = java.util.concurrent.CopyOnWriteArrayList<Any>()
            r.onNewMail = { l -> l.forEach { n -> fired.add(n) } }
            r.attach("https://zod.test", poll = false)
            r.selectFolder(MailFolder.View(MailView.SENT))
            while (r.page.value == null) delay(10)
            r.setForeground(false); r.setForeground(true)
            dao.storing.await(); r.detach(); r.attach("https://bus.test", poll = false)
            dao.go.complete(Unit); delay(300)
            r.selectFolder(MailFolder.View(MailView.INBOX)); r.refresh()
            assertTrue(fired.isEmpty(), "the old ship's baseline announced the new ship's mail: $fired")
        }
    }
}
