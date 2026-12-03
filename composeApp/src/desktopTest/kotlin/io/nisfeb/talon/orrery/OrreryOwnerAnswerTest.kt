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
import io.nisfeb.talon.data.OrreryAccountEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The owner's tap on an action goes as the owner, and a model's answer
 * under this install's key. Orrery refuses a key the approval of a
 * merge (403), so a tap sent under the key left every merge unanswerable
 * from the phone. The ship here answers as orrery does: 403 to a key.
 */
class OrreryOwnerAnswerTest {
    @Test
    fun `a tap approves a merge as the owner, and a model's answer stays under the key`() = runBlocking {
        val dir = createTempDirectory(prefix = "talon-owner-answer-").toFile()
        val db = Room.databaseBuilder<AppDatabase>(File(dir, "t.db").absolutePath)
            .setDriver(BundledSQLiteDriver()).fallbackToDestructiveMigration(dropAllTables = true).build()
        db.orreryAccounts().upsert(OrreryAccountEntity("~zod", "c1", "k1.secret"))
        val scope = CoroutineScope(SupervisorJob())
        val answers = CopyOnWriteArrayList<String?>()
        val others = CopyOnWriteArrayList<Pair<String, String?>>()
        val http = HttpClient(MockEngine { req ->
            val json = { status: HttpStatusCode, body: String -> respond(body, status, headersOf(HttpHeaders.ContentType, "application/json")) }
            val auth = req.headers[HttpHeaders.Authorization]
            when {
                req.url.encodedPath == "/apps/orrery/api/actions/m1" && req.method == HttpMethod.Post -> {
                    answers += auth
                    if (auth != null) json(HttpStatusCode.Forbidden, """{"error":"a key may not propose a merge"}""") else json(HttpStatusCode.OK, "{}")
                }
                req.url.encodedPath == "/apps/orrery/api/state" -> json(HttpStatusCode.OK, "{}")
                req.url.encodedPath == "/apps/orrery/api/actions/m1/refine" -> { others += "refine" to auth; json(HttpStatusCode.OK, "{}") }
                req.url.encodedPath == "/apps/orrery/api/actions" && req.url.parameters["status"] == "approved" -> { others += "landed" to auth; json(HttpStatusCode.OK, "[]") }
                else -> json(HttpStatusCode.OK, "[]")
            }
        })
        val repo = OrreryRepo(http, scope, db, "test", bareClient = http).apply { attach("https://ship.test", "~zod") }
        try {
            withTimeout(5_000) { while (repo.availability.value != OrreryAvailability.PRESENT) delay(20) }
            repo.answer("m1", "approved")
            withTimeout(5_000) { while (answers.isEmpty()) delay(20) }
            delay(200)
            assertEquals(listOf<String?>(null), answers.toList(), "the tap carries no key")
            assertNull(repo.answerProblem.value, "and the ship took it")
            // Read back as the owner until it shows, not slept through.
            withTimeout(5_000) { while (others.none { it.first == "landed" }) delay(20) }
            assertEquals(listOf<String?>(null), others.filter { it.first == "landed" }.map { it.second }.distinct(), "the read back carries no key")

            // What the owner types under a proposal is the owner's too.
            repo.refine("m1", "the other way round")
            assertEquals(listOf<String?>(null), others.filter { it.first == "refine" }.map { it.second })

            val modelled = repo.setAction("m1", "approved", asOwner = false)
            assertEquals("Bearer k1.secret", answers.last(), "a model's answer is the key's")
            assertTrue(modelled.exceptionOrNull().let { it is OrreryError.Refused && "may not propose a merge" in it.reason }, "${modelled.exceptionOrNull()}")
        } finally {
            scope.coroutineContext.job.cancelAndJoin()
            io.nisfeb.talon.urbit.closeAfter(db)
            dir.deleteRecursively()
        }
    }
}
