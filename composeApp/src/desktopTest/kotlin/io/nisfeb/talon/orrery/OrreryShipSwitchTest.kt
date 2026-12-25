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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A ship left while it was still answering: what it says afterwards is not
 * shown as the next ship's, and a change begun on it is finished there and
 * nowhere else. ~zod is https://zod.test and is left for ~bus, https://bus.test.
 */
class OrreryShipSwitchTest {
    /** What each ship answers, by "host METHOD path"; "{}" for anything else. */
    private val answers = ConcurrentHashMap<String, String>()
    private val asked = CopyOnWriteArrayList<String>()
    /** Requests that wait, by the same name. */
    private val held = ConcurrentHashMap<String, CompletableDeferred<Unit>>()
    private val refused = ConcurrentHashMap<String, HttpStatusCode>()

    private fun hold(what: String) = CompletableDeferred<Unit>().also { held[what] = it }

    private suspend fun until(what: String, test: () -> Boolean) =
        runCatching { withTimeout(5_000) { while (!test()) delay(10) } }.onFailure { error("$what never happened; asked: $asked") }

    private suspend fun askedFor(what: String) = until(what) { asked.any { it.startsWith(what) } }

    private fun repo(block: suspend CoroutineScope.(OrreryRepo) -> Unit) = runBlocking {
        val dir = createTempDirectory(prefix = "talon-switch-").toFile()
        val db = Room.databaseBuilder<AppDatabase>(File(dir, "t.db").absolutePath)
            .setDriver(BundledSQLiteDriver()).fallbackToDestructiveMigration(dropAllTables = true).build()
        val scope = CoroutineScope(SupervisorJob())
        val http = HttpClient(MockEngine { req ->
            val name = "${req.url.host.substringBefore('.')} ${req.method.value} ${req.url.encodedPath.substringAfter("/apps/orrery/api/")}"
            asked += "$name ${req.body.toByteArray().decodeToString()}".trim()
            held[name]?.await()
            val body = answers[name] ?: if (req.method == HttpMethod.Get && name.endsWith("/actions") || name.endsWith(" actions")) "[]" else "{}"
            respond(body, refused[name] ?: HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
        })
        val repo = OrreryRepo(http, scope, db, "test", bareClient = http, canShareLocation = false)
        try {
            repo.attach("https://zod.test", "~zod")
            until("zod seen") { repo.availability.value == OrreryAvailability.PRESENT && asked.any { it == "zod GET actions" } }
            block(repo)
        } finally {
            held.values.forEach { it.complete(Unit) }
            scope.coroutineContext.job.cancelAndJoin()
            io.nisfeb.talon.urbit.closeAfter(db)
            dir.deleteRecursively()
        }
    }

    /** ~zod is left for ~bus, which is there and read once. */
    private suspend fun OrreryRepo.toBus() {
        attach("https://bus.test", "~bus")
        until("bus seen") { availability.value == OrreryAvailability.PRESENT && asked.any { it == "bus GET actions" } }
        delay(100)
    }

    private fun writes(host: String) = asked.filter { it.startsWith("$host PUT") || it.startsWith("$host POST") || it.startsWith("$host DELETE") }

    // Read from one ship and written to whichever was attached by then.
    @Test
    fun `a setting read from one ship is never written to the next`() {
        answers["zod GET policy"] = """{"who":"zod"}"""
        answers["zod GET preferences"] = """{"style":"","preferences":["zod likes tea"]}"""
        answers["zod GET schema"] = """{"kinds":{},"actions":{}}"""
        val changes = mapOf<String, suspend (OrreryRepo) -> Result<Unit>>(
            "policy" to { it.setPolicy("todo_list", "home") },
            "preferences" to { it.changePreferences { l -> l + "and biscuits" } },
            "schema" to { it.addVersion60Schema() },
        )
        for ((name, change) in changes) {
            asked.clear()
            val gate = hold("zod GET $name")
            repo { repo ->
                val done = async { change(repo) }
                askedFor("zod GET $name")
                repo.toBus()
                gate.complete(Unit)
                assertTrue(done.await().isSuccess, "$name: it finishes on the ship it was made on")
                assertEquals(emptyList(), writes("bus"), name)
                assertEquals(1, writes("zod").count { it.startsWith("zod PUT $name") }, "$name: $asked")
                assertNull(repo.policy.value, name)
                assertNull(repo.preferences.value, name)
                assertNull(repo.schema.value, name)
            }
        }
    }

    @Test
    fun `a settings answer from the ship left is not the next one's`() {
        val on = """{"enabled":true,"send_dms":true}"""
        answers["zod GET settings"] = """{"chat":$on,"mail":$on,"generator":$on,"policy":{"who":"zod"}}"""
        // ~bus says nothing of its own, so anything shown is ~zod's.
        for (doc in listOf("chat", "mail", "preferences", "generator")) refused["bus GET $doc"] = HttpStatusCode.NotFound
        for (what in listOf("zod GET settings", "zod GET chat", "zod GET mail", "zod GET preferences", "zod GET generator")) {
            asked.clear()
            // Older ships have no one route, and each is then read alone.
            if (what != "zod GET settings") {
                answers["zod GET settings"] = "{}"
                answers[what] = """{"enabled":true,"style":"terse","preferences":["x"]}"""
            }
            val gate = hold(what)
            repo { repo ->
                val done = async {
                    when (what.substringAfterLast(' ')) {
                        "mail" -> repo.loadMailReader()
                        "preferences" -> repo.loadPreferences()
                        "generator" -> repo.loadGenerator()
                        else -> repo.loadChatReader()
                    }
                }
                askedFor(what)
                repo.toBus()
                gate.complete(Unit)
                done.await()
                assertNull(repo.chatReader.value, what)
                assertNull(repo.mailReader.value, what)
                assertNull(repo.preferences.value, what)
                assertNull(repo.generatorSettings.value, what)
                assertNull(repo.policy.value, what)
            }
        }
    }

    @Test
    fun `a settings write answered late shows nothing on the next ship`() {
        answers["zod PUT chat"] = """{"enabled":true}"""
        val gate = hold("zod PUT chat")
        repo { repo ->
            val done = async { repo.writeSettings("chat", kotlinx.serialization.json.buildJsonObject { }) }
            askedFor("zod PUT chat")
            repo.toBus()
            gate.complete(Unit)
            assertTrue(done.await().isSuccess)
            assertNull(repo.chatReader.value)
        }
    }

    @Test
    fun `actions read from the ship left are not listed on the next`() {
        val row = """[{"id":"z1","kind":"task","title":"zod's","payload":{},"status":"proposed"}]"""
        for (read in listOf<suspend (OrreryRepo) -> Unit>({ it.refreshActions() }, { it.refreshWaiting() }, { it.readActions() }, { it.loadFailed() })) {
            for (refuse in listOf(false, true)) {
                held.clear(); refused.clear(); asked.clear(); answers.clear()
                repo { repo ->
                    answers["zod GET actions"] = row
                    if (refuse) refused["zod GET actions"] = HttpStatusCode.BadRequest
                    val gate = hold("zod GET actions")
                    asked.clear()
                    val done = async { read(repo) }
                    askedFor("zod GET actions")
                    val raised = CopyOnWriteArrayList<String>()
                    repo.toBus()
                    repo.onActions = { raise, _ -> raised += raise.map { it.toString() } }
                    gate.complete(Unit)
                    done.await()
                    delay(100)
                    assertEquals(emptyList(), repo.actions.value)
                    assertEquals(emptyList(), repo.failed.value)
                    assertEquals(emptyList(), raised.toList())
                    assertNull(repo.actionsProblem.value)
                }
            }
        }
    }

    @Test
    fun `what one ship made of a Tell is not said on the next`() {
        for (refuse in listOf(false, true)) {
            held.clear(); asked.clear()
            answers["zod POST instruct"] = if (refuse) """{"error":"no"}""" else
                """{"reply":"Filed it.","actions":[{"id":"z1","kind":"task","title":"zod's","payload":{},"status":"proposed"}]}"""
            if (refuse) refused["zod POST instruct"] = HttpStatusCode.BadRequest
            val gate = hold("zod POST instruct")
            repo { repo ->
                repo.tell("buy milk", null)
                askedFor("zod POST instruct")
                repo.toBus()
                gate.complete(Unit)
                delay(300)
                assertNull(repo.told.value)
                assertNull(repo.answerProblem.value)
                assertEquals(emptyList(), repo.actions.value)
            }
        }
    }

    @Test
    fun `a check of the ship left does not decide whether the next has orrery`() {
        repo { repo ->
            refused["zod GET state"] = HttpStatusCode.NotFound
            val gate = hold("zod GET state")
            asked.clear()
            val done = async { repo.probe() }
            askedFor("zod GET state")
            repo.toBus()
            gate.complete(Unit)
            done.await()
            assertEquals(OrreryAvailability.PRESENT, repo.availability.value)
            assertNull(repo.error.value)
        }
    }

    // Left halfway, the rest of the stops went to the next ship.
    @Test
    fun `turning Orrery off stops the ship it was asked on and not the next`() {
        for (at in listOf("zod GET settings", "zod PUT chat", "zod PUT mail")) {
            held.clear(); asked.clear()
            answers["zod GET settings"] = """{"chat":{"enabled":true},"mail":{"enabled":true},"generator":{"enabled":true}}"""
            answers["bus GET settings"] = """{"chat":{"enabled":false},"mail":{"enabled":false},"generator":{"enabled":false}}"""
            val gate = hold(at)
            repo { repo ->
                val done = async { repo.switchOff() }
                askedFor(at)
                repo.toBus()
                gate.complete(Unit)
                assertEquals(emptyList(), done.await(), at)
                assertEquals(emptyList(), writes("bus"), at)
                for (doc in listOf("chat", "mail", "generator")) {
                    assertEquals(1, writes("zod").count { it.startsWith("zod PUT $doc ") }, "$at: $doc is stopped; $asked")
                }
            }
        }
    }

    @Test
    fun `turning reading on for a ship then left does not turn it on for the next`() {
        answers["zod POST clients"] = """{"id":"k1","token":"secret"}"""
        val gate = hold("zod POST clients")
        repo { repo ->
            val done = async { repo.ensureEnabled() }
            askedFor("zod POST clients")
            repo.toBus()
            gate.complete(Unit)
            assertTrue(done.await().isSuccess, "the key is kept for ~zod: ${done.await()}")
            assertTrue(!repo.enabled.value, "~bus holds no key")
        }
    }

    @Test
    fun `a share is sent and stopped only on the ship it was made on`() {
        val gate = hold("zod POST location/share")
        repo { repo ->
            val job = repo.live.share(listOf("~nec", "~wes"), ShareLength.Hour, exact = true, byMs = null, autoBy = false, group = false)
            askedFor("zod POST location/share")
            repo.toBus()
            gate.complete(Unit)
            withTimeout(5_000) { job.join() }
            assertEquals(2, writes("zod").count { it.startsWith("zod POST location/share") }, asked.toString())
            assertEquals(emptyList(), writes("bus"))
            assertTrue(repo.live.shares.value?.out.orEmpty().isEmpty(), "~bus shares with nobody")
            assertTrue(repo.live.shareProblems.value.isEmpty())
        }
        held.clear(); asked.clear()
        val stop = hold("zod DELETE location/share/~nec")
        repo { repo ->
            val done = async { repo.live.stop(listOf("~nec", "~wes")) }
            askedFor("zod DELETE location/share/~nec")
            repo.toBus()
            stop.complete(Unit)
            assertTrue(done.await().isSuccess)
            assertEquals(2, writes("zod").size, asked.toString())
            assertEquals(emptyList(), writes("bus"))
        }
    }

    @Test
    fun `shares read from the ship left are not the next one's`() {
        repo { repo ->
            answers["zod GET location"] = """{"out":[{"ship":"~nec"}],"in":[]}"""
            answers["zod POST location/accept"] = "{}"
            val gate = hold("zod POST location/accept")
            val done = async { repo.live.accept("~nec") }
            askedFor("zod POST location/accept")
            repo.toBus()
            val reads = asked.size
            gate.complete(Unit)
            done.await()
            delay(100)
            assertNull(repo.live.shareBack.value)
            assertTrue(asked.drop(reads).none { "location" in it }, "nothing more is asked of ~bus: ${asked.drop(reads)}")
        }
    }
}
