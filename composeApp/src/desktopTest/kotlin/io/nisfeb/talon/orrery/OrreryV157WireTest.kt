package io.nisfeb.talon.orrery

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import io.nisfeb.talon.data.AppDatabase
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Orrery 157's routes pinned against app.hoon and lib/orrery.hoon:
 * - GET /api/body/<kind>/<slug>/prep (+serve-body-prep, %any)
 * - GET /api/radar (+serve-radar, %any)
 * - GET /api/query?q=&kind=&sphere=&limit= (+serve-query, %any)
 * - GET /api/rhythm (+serve-rhythm, %own) & POST /api/pause (+serve-pause, %own)
 */
class OrreryV157WireTest {
    private val sent = mutableListOf<HttpRequestData>()
    private val owned = mutableListOf<HttpRequestData>()

    private fun api(status: HttpStatusCode = HttpStatusCode.OK, body: String = "{}"): OrreryApi {
        fun engine(into: MutableList<HttpRequestData>) = MockEngine { req ->
            into += req
            respond(body, status, headersOf(HttpHeaders.ContentType, "application/json"))
        }
        return OrreryApi(owner = HttpClient(engine(owned)), bare = HttpClient(engine(sent)), baseUrl = "https://ship/")
    }

    private fun HttpRequestData.text() = (body as TextContent).text

    @Test
    fun `prep calls body prep route with token or owner cookie and returns null on 404`() = runTest {
        val body = """{"id":"situation/q4","name":"Q4 review","starts":"2026-12-14T18:00:00Z","location":"Room 3","participants":[{"id":"person/alice","name":"Alice","kind":"person","relationship":"colleague","status":"","employer":"Acme"}],"owe_them":[{"kind":"needs","title":"Slides"}],"waiting_on_them":[],"open_actions":[{"id":"a1","kind":"task","title":"Send slides","status":"approved","due":"2026-12-14T17:00:00Z"}]}"""
        val withKey = api(body = body).prep("k1.secret", "situation/q4")
        assertNotNull(withKey)
        assertEquals("https://ship/apps/orrery/api/body/situation/q4/prep", sent.last().url.toString())
        assertEquals("Bearer k1.secret", sent.last().headers[HttpHeaders.Authorization])
        assertTrue(owned.isEmpty())

        val withOwner = api(body = body).prep(null, "situation/q4")
        assertNotNull(withOwner)
        assertEquals("https://ship/apps/orrery/api/body/situation/q4/prep", owned.last().url.toString())

        assertNull(api(HttpStatusCode.NotFound, """{"error":"no such body"}""").prep("k1.secret", "situation/missing"))
        assertFailsWith<OrreryError.Refused> { api(HttpStatusCode.InternalServerError, """{"error":"boom"}""").prep("k1.secret", "situation/q4") }
    }

    @Test
    fun `radar calls GET api radar with token or owner cookie`() = runTest {
        val body = """{"stale_waiting":[],"stale_situations":[],"stale_tasks":[{"id":"a1","title":"Follow up","last_change":"2026-12-01T00:00:00Z","due":null}],"upcoming_renewals":[{"id":"org/zenbusiness","name":"ZenBusiness","kind":"org","renews_on":"2026-12-27","amount":"$199","cadence":"yearly"}]}"""
        val r = api(body = body).radar("k1.secret")
        assertEquals("https://ship/apps/orrery/api/radar", sent.last().url.toString())
        assertEquals("Bearer k1.secret", sent.last().headers[HttpHeaders.Authorization])
        assertEquals(2, r.totalCount)
        assertEquals("ZenBusiness", r.upcomingRenewals.single().name)

        api(body = body).radar(null)
        assertEquals("https://ship/apps/orrery/api/radar", owned.last().url.toString())
    }

    @Test
    fun `query encodes q, optional kind and sphere, and limit=50`() = runTest {
        val body = """{"query":"roof repair","total_bodies":1,"total_actions":1,"bodies":[{"id":"situation/roof","kind":"situation","name":"Roof repair","aliases":[],"match_in":["name"],"attrs":{}}],"actions":[{"id":"a2","kind":"task","title":"Book roofer","payload":{"depends_on":"a1"},"about":["situation/roof"],"due":null,"status":"waiting","by":"template","note":""}]}"""
        val res = api(body = body).query("k1.secret", "roof repair", kind = "situation", sphere = "sphere/home", limit = 50)
        assertEquals(
            "https://ship/apps/orrery/api/query?q=roof%20repair&kind=situation&sphere=sphere%2Fhome&limit=50",
            sent.last().url.toString(),
        )
        assertEquals("Bearer k1.secret", sent.last().headers[HttpHeaders.Authorization])
        assertEquals(1, res.bodies.size)
        assertEquals("a1", res.actions.single().dependsOn)

        api(body = body).query(null, "fencing", kind = null, sphere = "", limit = 50)
        assertEquals(
            "https://ship/apps/orrery/api/query?q=fencing&limit=50",
            owned.last().url.toString(),
        )
    }

    @Test
    fun `pause uses owner cookie only and sends exact hours or paused false bodies`() = runTest {
        val state = api(body = """{"review_at":"20:00","paused":false,"paused_until":"2026-12-14T16:00:00Z"}""").pauseState()
        assertEquals("https://ship/apps/orrery/api/rhythm", owned.last().url.toString())
        assertFalse(state.paused)
        assertEquals("2026-12-14T16:00:00Z", state.pausedUntil)

        val p2 = api(body = """{"paused":false,"paused_until":"2026-12-14T16:00:00Z","ok":true}""").pauseFor(2)
        assertEquals(HttpMethod.Post, owned.last().method)
        assertEquals("https://ship/apps/orrery/api/pause", owned.last().url.toString())
        assertEquals("""{"hours":2}""", owned.last().text())
        assertEquals("2026-12-14T16:00:00Z", p2.pausedUntil)

        api(body = """{"paused":false,"paused_until":"2026-12-14T22:00:00Z","ok":true}""").pauseFor(8)
        assertEquals("""{"hours":8}""", owned.last().text())

        val resumed = api(body = """{"paused":false,"paused_until":null,"ok":true}""").resumeProactive()
        assertEquals("""{"paused":false}""", owned.last().text())
        assertFalse(resumed.paused)
        assertNull(resumed.pausedUntil)
        assertTrue(sent.isEmpty(), "POST /api/pause is owner-only (%own), never on the bare key client")
    }

    @Test
    fun `leaving the screen midway during pauseFor still finishes on repo scope and updates pause state`() = runBlocking {
        val dir = createTempDirectory(prefix = "talon-v157-pause-").toFile()
        val db = Room.databaseBuilder<AppDatabase>(File(dir, "t.db").absolutePath)
            .setDriver(BundledSQLiteDriver()).fallbackToDestructiveMigration(dropAllTables = true).build()
        val repoScope = CoroutineScope(SupervisorJob())
        val hold = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()
        val http = HttpClient(MockEngine { req ->
            if (req.url.encodedPath.endsWith("/api/pause")) {
                started.complete(Unit)
                hold.await()
                respond("""{"paused":false,"paused_until":"2026-12-14T22:00:00Z","ok":true}""", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
            } else {
                respond("{}", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
            }
        })
        val repo = OrreryRepo(http, repoScope, db, "test", bareClient = http).apply { attach("https://ship.test", "~zod") }
        try {
            val screenScope = CoroutineScope(Job())
            screenScope.launch { repo.pauseFor(8) }
            withTimeout(5_000) { started.await() }
            // Leave the screen while the ship is still answering.
            screenScope.cancel()
            hold.complete(Unit)
            withTimeout(5_000) {
                while (repo.pause.value?.pausedUntil != "2026-12-14T22:00:00Z") delay(20)
            }
            assertEquals("2026-12-14T22:00:00Z", repo.pause.value?.pausedUntil)
        } finally {
            repoScope.coroutineContext[Job]!!.let { it.cancel(); it.join() }
            io.nisfeb.talon.urbit.closeAfter(db)
            dir.deleteRecursively()
        }
    }

    @Test
    fun `switching ships during pauseFor does not publish old ship pause onto new ship`() = runBlocking {
        val dir = createTempDirectory(prefix = "talon-v157-switch-").toFile()
        val db = Room.databaseBuilder<AppDatabase>(File(dir, "t.db").absolutePath)
            .setDriver(BundledSQLiteDriver()).fallbackToDestructiveMigration(dropAllTables = true).build()
        val repoScope = CoroutineScope(SupervisorJob())
        val hold = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()
        val http = HttpClient(MockEngine { req ->
            if (req.url.encodedPath.endsWith("/api/pause")) {
                started.complete(Unit)
                hold.await()
                respond("""{"paused":false,"paused_until":"2026-12-14T22:00:00Z","ok":true}""", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
            } else {
                respond("{}", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
            }
        })
        val repo = OrreryRepo(http, repoScope, db, "test", bareClient = http).apply { attach("https://ship-a.test", "~zod") }
        try {
            val job = repoScope.launch { repo.pauseFor(8) }
            withTimeout(5_000) { started.await() }
            // Switch to another ship while the old ship's pause is still in flight.
            repo.attach("https://ship-b.test", "~bus")
            hold.complete(Unit)
            job.join()
            assertNull(repo.pause.value, "old ship's pause response must not land on the new ship")
        } finally {
            repoScope.coroutineContext[Job]!!.let { it.cancel(); it.join() }
            io.nisfeb.talon.urbit.closeAfter(db)
            dir.deleteRecursively()
        }
    }

    @Test
    fun `cancelling repo query mid-flight propagates CancellationException instead of returning failure`() = runBlocking {
        val dir = createTempDirectory(prefix = "talon-v157-cancel-").toFile()
        val db = Room.databaseBuilder<AppDatabase>(File(dir, "t.db").absolutePath)
            .setDriver(BundledSQLiteDriver()).fallbackToDestructiveMigration(dropAllTables = true).build()
        val repoScope = CoroutineScope(SupervisorJob())
        val started = CompletableDeferred<Unit>()
        val never = CompletableDeferred<Unit>()
        val http = HttpClient(MockEngine { req ->
            if (req.url.encodedPath.endsWith("/api/query")) {
                started.complete(Unit)
                never.await()
            }
            respond("{}", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
        })
        val repo = OrreryRepo(http, repoScope, db, "test", bareClient = http).apply { attach("https://ship.test", "~zod") }
        try {
            var returnedFailure = false
            val job = repoScope.launch {
                val res = repo.query("roof")
                returnedFailure = res.isFailure
            }
            withTimeout(5_000) { started.await() }
            job.cancel()
            job.join()
            assertFalse(returnedFailure, "query cancellation must rethrow CancellationException, not return Result.failure")
        } finally {
            repoScope.coroutineContext[Job]!!.let { it.cancel(); it.join() }
            io.nisfeb.talon.urbit.closeAfter(db)
            dir.deleteRecursively()
        }
    }
}
