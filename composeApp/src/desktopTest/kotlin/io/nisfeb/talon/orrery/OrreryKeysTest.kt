package io.nisfeb.talon.orrery

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.nisfeb.talon.data.AppDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.runBlocking
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * This install's key on the ship's orrery: minted with everything the
 * ship's schema has, kept here and nowhere else, revoked and forgotten
 * when the pipe is turned off; and a revoke the ship will not do
 * leaves the key and the pipe as they were.
 */
class OrreryKeysTest {
    private val asked = CopyOnWriteArrayList<String>()
    @Volatile private var schemaAnswers = true
    @Volatile private var revokeStatus = 200
    @Volatile private var healthStops = 0
    @Volatile private var readsMail = true
    /** Holds the ship's answer to a mint until completed: a slow ship. */
    @Volatile private var holdMint: kotlinx.coroutines.CompletableDeferred<Unit>? = null

    private val schema = """{"kinds":{"person":{"attrs":["name"]},"garden":{"attrs":["plot"]}},"actions":["task","message"]}"""

    private fun keys(block: suspend (OrreryRepo, AppDatabase) -> Unit) = runBlocking {
        val dir = createTempDirectory(prefix = "talon-orrery-keys-").toFile()
        val db = Room.databaseBuilder<AppDatabase>(File(dir, "t.db").absolutePath)
            .setDriver(BundledSQLiteDriver()).fallbackToDestructiveMigration(dropAllTables = true).build()
        val scope = CoroutineScope(SupervisorJob())
        val http = HttpClient(MockEngine { req ->
            val url = req.url.toString()
            asked += "${req.method.value} ${req.url.encodedPath} ${req.body.toByteArray().decodeToString()}"
            val json = headersOf(HttpHeaders.ContentType, "application/json")
            when {
                "/api/schema" in url ->
                    if (schemaAnswers) respond(schema, headers = json) else respond("down", HttpStatusCode.InternalServerError)
                "/api/clients" in url && req.method == HttpMethod.Post -> {
                    holdMint?.await()
                    respond("""{"id":"c1","token":"k1.secret"}""", headers = json)
                }
                "/api/clients/" in url && req.method == HttpMethod.Delete -> respond("", HttpStatusCode.fromValue(revokeStatus))
                "/api/state" in url -> respond("""{"me":"person/me","rev":1,"bodies":[],"schema":$schema}""", headers = json)
                req.url.encodedPath.endsWith("/mail") -> respond("""{"enabled":$readsMail}""", headers = json)
                else -> respond("[]", headers = json)
            }
        })
        val repo = OrreryRepo(http, scope, db, "test", bareClient = http, stopHealth = { healthStops++ })
            .apply { attach("https://ship.test", "~zod") }
        try {
            block(repo, db)
        } finally {
            scope.coroutineContext[Job]!!.let { it.cancel(); it.join() }
            io.nisfeb.talon.urbit.closeAfter(db)
            dir.deleteRecursively()
        }
    }

    private fun minted() = asked.single { it.startsWith("POST") && "/api/clients" in it }

    @Test
    fun `turning the pipe on mints a key with the ship's whole scope, and keeps it here`() = keys { repo, db ->
        assertTrue(repo.enable().isSuccess)
        val mint = minted()
        for (part in listOf("\"garden\"", "\"person\"", "\"task\"", "\"message\"", "\"sensitive\":\"write\"")) assertTrue(part in mint, "$part in $mint")
        assertEquals("k1.secret", db.orreryAccounts().get("~zod")?.token)
        assertTrue(repo.enabled.value)
    }

    // Turned on from the Orrery page or Settings, which the owner left
    // while the ship was slow: the key was minted on the ship and never
    // kept here, a key nobody held.
    @Test
    fun `turning it on finishes though the page that asked is left`() = keys { repo, db ->
        val hold = kotlinx.coroutines.CompletableDeferred<Unit>()
        holdMint = hold
        val page = CoroutineScope(Job())
        page.launch { repo.enable() }
        withTimeout(15_000) { while (asked.none { it.startsWith("POST") && "/api/clients" in it }) delay(10) }
        page.cancel()
        hold.complete(Unit)
        // The switch goes on just after the row is kept: waited for too. The
        // cap is generous: under the full suite's load this took over 5 s.
        withTimeout(15_000) { while (db.orreryAccounts().get("~zod") == null || !repo.enabled.value) delay(20) }
        assertEquals("k1.secret", db.orreryAccounts().get("~zod")?.token)
        assertTrue(repo.enabled.value)
    }

    // The ship refuses a key it has minted and not stored yet. "Set up this
    // device again" minted another on each tap while the first was landing.
    @Test
    fun `set up again leaves a key made moments ago to land and replaces an older one`() = keys { repo, db ->
        assertTrue(repo.enable().isSuccess)
        assertTrue(repo.setUpAgain().isSuccess)
        assertEquals(1, asked.count { it.startsWith("POST") && "/api/clients" in it }, "no second key while the first lands")
        // Made long enough ago that the ship has had it: refused now, it is gone.
        db.orrerySent().put(io.nisfeb.talon.data.OrrerySentEntity("~zod", "minted:c1", "", 0L))
        assertTrue(repo.setUpAgain().isSuccess)
        assertEquals(2, asked.count { it.startsWith("POST") && "/api/clients" in it }, "a new key for a refused old one")
    }

    @Test
    fun `a schema the ship will not give falls back to the built-in lists`() = keys { repo, _ ->
        schemaAnswers = false
        assertTrue(repo.enable().isSuccess)
        assertTrue(OrreryApi.KINDS.all { "\"$it\"" in minted() }, minted())
    }

    @Test
    fun `turning it off revokes the key on the ship and forgets it here`() = keys { repo, db ->
        repo.enable().getOrThrow()
        assertTrue(repo.disable().isSuccess)
        assertTrue(asked.any { it.startsWith("DELETE") && it.contains("/api/clients/c1") }, asked.toString())
        assertNull(db.orreryAccounts().get("~zod"))
        assertTrue(!repo.enabled.value)
        assertEquals(1, healthStops, "health sending goes off with the pipe")
    }

    @Test
    fun `a key the ship already dropped is forgotten all the same`() = keys { repo, db ->
        repo.enable().getOrThrow()
        revokeStatus = 404
        assertTrue(repo.disable().isSuccess)
        assertNull(db.orreryAccounts().get("~zod"))
    }

    @Test
    fun `a revoke the ship will not do leaves the key and the pipe on`() = keys { repo, db ->
        repo.enable().getOrThrow()
        revokeStatus = 500
        assertTrue(repo.disable().isFailure)
        assertNotNull(db.orreryAccounts().get("~zod"), "a key still good on the ship stays held")
        assertTrue(repo.enabled.value)
        assertEquals(0, healthStops, "the pipe stays on, and health with it")
    }

    // Orrery turned off on another device, or the gate closed: forgotten
    // here without the switch, and health goes with it.
    @Test
    fun `forgetting the pipe stops health sending`() = keys { repo, _ ->
        repo.enable().getOrThrow()
        assertTrue(repo.forget("https://ship.test", "~zod").isSuccess)
        assertEquals(1, healthStops)
    }

    // The attach's own look for a key ran between the switch going off and the
    // key being deleted, and put the switch back on with no key under it.
    @Test
    fun `turning it off while the app is still attaching leaves it off`() = keys { repo, db ->
        repeat(40) { i ->
            db.orreryAccounts().upsert(io.nisfeb.talon.data.OrreryAccountEntity("~zod", "k$i", "k$i.secret"))
            repo.detach()
            repo.attach("https://ship.test", "~zod")
            if (i % 2 == 0) delay((i / 2).toLong())
            assertTrue(repo.forget("https://ship.test", "~zod").isSuccess)
            delay(15)
            assertTrue(!repo.enabled.value, "round $i: on, with no key")
            assertEquals(i + 1, healthStops, "round $i: health is stopped once each time")
            assertNull(db.orreryAccounts().get("~zod"))
        }
    }

    // Read as off from the ship left, the next ship's reader was skipped when
    // everything was switched off, and went on reading mail.
    @Test
    fun `another ship's mail reader is not the last one's`() = keys { repo, _ ->
        readsMail = false
        repo.loadMailReader()
        assertEquals(false, repo.mailReader.value)
        repo.detach()
        assertNull(repo.mailReader.value)
        assertNull(repo.generatorSettings.value)
    }
}
