package io.nisfeb.talon.orrery

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.nisfeb.talon.data.AppDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A refused answer stays said until the next answer: in the pipe's
 * error it went with the next pass or probe, often before the person
 * who tapped Approve had looked up. And a probe clears only a failure
 * of its own.
 */
class OrreryAnswerProblemTest {
    @Volatile private var probeStatus = HttpStatusCode.OK
    @Volatile private var proxied = false

    @Test
    fun `a refused answer outlasts a probe, and a probe clears only its own failure`() = runBlocking {
        val dir = createTempDirectory(prefix = "talon-answer-").toFile()
        val db = Room.databaseBuilder<AppDatabase>(File(dir, "t.db").absolutePath)
            .setDriver(BundledSQLiteDriver()).fallbackToDestructiveMigration(dropAllTables = true).build()
        val scope = CoroutineScope(SupervisorJob())
        val http = HttpClient(MockEngine { req ->
            val path = req.url.encodedPath
            val json = { status: HttpStatusCode, body: String -> respond(body, status, headersOf(HttpHeaders.ContentType, "application/json")) }
            when {
                proxied -> respond("<html><body>502 Bad Gateway</body></html>", HttpStatusCode.BadGateway)
                path.startsWith("/apps/orrery/api/actions/") && req.method == HttpMethod.Post -> json(HttpStatusCode.Conflict, """{"error":"already answered"}""")
                path == "/apps/orrery/api/state" -> json(probeStatus, "{}")
                else -> json(HttpStatusCode.OK, "[]")
            }
        })
        val repo = OrreryRepo(http, scope, db, "test", bareClient = http).apply { attach("https://ship.test", "~zod") }
        try {
            withTimeout(5_000) { while (repo.availability.value != OrreryAvailability.PRESENT) delay(20) }
            repo.answer("a1", "approved")
            withTimeout(5_000) { while (repo.answerProblem.value == null) delay(20) }
            val refused = repo.answerProblem.value!!
            assertTrue(refused.startsWith("Orrery did not take that answer") && "already answered" in refused, refused)
            assertEquals(refused, repo.answerRefused.value, "Home shows a refused answer")
            repo.probe()
            assertEquals(refused, repo.answerProblem.value, "a probe is not an answer")

            // The web server in front of a ship that is down: no answer,
            // and the action back, never the ship refusing with its page.
            proxied = true
            repo.answer("a2", "dismissed")
            withTimeout(5_000) { while (repo.answerProblem.value.let { it == null || it == refused }) delay(20) }
            assertEquals("Your node did not answer, so that answer was not given. Try it again.", repo.answerProblem.value)
            proxied = false

            probeStatus = HttpStatusCode.InternalServerError
            repo.probe()
            assertEquals(OrreryAvailability.UNKNOWN, repo.availability.value)
            val failed = repo.error.value
            probeStatus = HttpStatusCode.OK
            repo.probe()
            assertNull(repo.error.value, "its own failure ($failed) is the probe's to clear")
        } finally {
            scope.coroutineContext.job.cancelAndJoin()
            io.nisfeb.talon.urbit.closeAfter(db)
            dir.deleteRecursively()
        }
    }

    /** A repo on a ship whose answer to an action, and to the list of them, the test decides. */
    private fun ship(answer: suspend () -> HttpStatusCode, list: () -> HttpStatusCode, block: suspend (OrreryRepo, () -> Int) -> Unit) = runBlocking {
        val dir = createTempDirectory(prefix = "talon-answer-").toFile()
        val db = Room.databaseBuilder<AppDatabase>(File(dir, "t.db").absolutePath)
            .setDriver(BundledSQLiteDriver()).fallbackToDestructiveMigration(dropAllTables = true).build()
        val scope = CoroutineScope(SupervisorJob())
        val answers = java.util.concurrent.atomic.AtomicInteger()
        val http = HttpClient(MockEngine { req ->
            val path = req.url.encodedPath
            val json = headersOf(HttpHeaders.ContentType, "application/json")
            when {
                path.startsWith("/apps/orrery/api/actions/") && req.method == HttpMethod.Post -> {
                    answers.incrementAndGet()
                    respond("{}", answer(), json)
                }
                path.startsWith("/apps/orrery/api/actions") -> respond("[]", list(), json)
                path == "/apps/orrery/api/state" -> respond("{}", HttpStatusCode.OK, json)
                else -> respond("[]", HttpStatusCode.OK, json)
            }
        })
        val repo = OrreryRepo(http, scope, db, "test", bareClient = http).apply { attach("https://ship.test", "~zod") }
        try {
            withTimeout(5_000) { while (repo.availability.value != OrreryAvailability.PRESENT) delay(20) }
            block(repo) { answers.get() }
        } finally {
            scope.coroutineContext.job.cancelAndJoin()
            io.nisfeb.talon.urbit.closeAfter(db)
            dir.deleteRecursively()
        }
    }

    // A double tap sent the answer twice; orrery refused the second, and an
    // answer that had worked was said not to have.
    @Test
    fun `the same answer tapped twice is sent once, and a changed mind is sent`() {
        val hold = kotlinx.coroutines.CompletableDeferred<Unit>()
        ship(answer = { hold.await(); HttpStatusCode.OK }, list = { HttpStatusCode.OK }) { repo, answers ->
            repo.answer("a1", "approved")
            repo.answer("a1", "approved")
            withTimeout(5_000) { while (answers() == 0) delay(10) }
            delay(200)
            assertEquals(1, answers())
            repo.answer("a1", "dismissed")
            withTimeout(5_000) { while (answers() < 2) delay(10) }
            hold.complete(Unit)
        }
    }

    // A list that could not be read was shown as "Nothing to answer".
    @Test
    fun `actions that could not be read are said, until they are read`() {
        var status = HttpStatusCode.InternalServerError
        ship(answer = { HttpStatusCode.OK }, list = { status }) { repo, _ ->
            repo.refreshActions()
            assertTrue(!repo.actionsProblem.value.isNullOrBlank())
            status = HttpStatusCode.OK
            repo.refreshActions()
            assertNull(repo.actionsProblem.value)
        }
    }
}
