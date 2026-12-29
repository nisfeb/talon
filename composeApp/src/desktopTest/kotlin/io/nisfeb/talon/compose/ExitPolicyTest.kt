package io.nisfeb.talon.compose

import com.sun.net.httpserver.HttpServer
import io.ktor.client.engine.okhttp.OkHttpConfig
import io.ktor.client.request.get
import io.nisfeb.talon.call.CallController
import io.nisfeb.talon.call.CallEngineProvider
import io.nisfeb.talon.urbit.FakeShip
import io.nisfeb.talon.urbit.UrbitSession
import io.nisfeb.talon.util.createAppHttpClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Talon always leaves: a process left behind holds the single-instance
 * lock, and every launch after it said Talon was already running.
 */
class ExitPolicyTest {
    private val did = CopyOnWriteArrayList<String>()

    @Test
    fun `a shutdown that finishes exits with its code`() {
        val exited = CountDownLatch(1)
        ExitPolicy.exitAfterShutdown(
            code = 0, graceMs = 5_000,
            exit = { did += "exit $it"; exited.countDown() },
            halt = { did += "halt $it" },
        ) { did += "shutdown" }
        assertTrue(exited.await(2, TimeUnit.SECONDS))
        assertEquals(listOf("shutdown", "exit 0"), did.toList())
    }

    // The ship session is built on the app's client, as here.
    @Test
    fun `quitting cancels the ship's requests and refuses new ones`() = runBlocking<Unit> {
        val arrived = CompletableDeferred<Unit>()
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
            createContext("/") { arrived.complete(Unit) } // never answers
            start()
        }
        val url = "http://127.0.0.1:${server.address.port}/"
        val app = createAppHttpClient()
        val ship = app.config { }
        try {
            val stream = async(Dispatchers.IO) { runCatching { ship.get(url) } }
            withTimeout(10_000) { arrived.await() }
            ExitPolicy.stopRequests(app)
            assertTrue(withTimeout(5_000) { stream.await() }.isFailure, "the open request ends")
            assertTrue(withTimeout(5_000) { async(Dispatchers.IO) { runCatching { ship.get(url) } }.await() }.isFailure, "a new one is refused")
            val threads = (app.engine.config as OkHttpConfig).preconfigured!!.dispatcher.executorService
            withTimeout(5_000) { while (!threads.isShutdown) delay(10) }
        } finally {
            server.stop(0)
        }
    }

    // The window going stops the call too, at the same moment.
    @Test
    fun `quitting in a call hangs up before requests are cancelled`() = runBlocking<Unit> {
        for (windowToo in listOf(false, true)) {
            val ship = FakeShip()
            ship.scries["trunk/policy"] = "{}"
            val session = UrbitSession(ship.http, ship.session).apply { tryRestore(ship.us) }
            val calls = CallController(session, CallEngineProvider { error("no media here") })
            fun sent(kind: String) = ship.pokesTo("trunk").count { kind in it.json.toString() }
            calls.start()
            withTimeout(10_000) { while (ship.subscribed.none { it.startsWith("trunk/") }) delay(10) }
            withTimeout(10_000) { calls.policy.first { it != null } }
            calls.placeCall("~nec")
            withTimeout(10_000) { while (sent("\"ring\"") == 0) delay(10) }
            if (windowToo) Thread { calls.stop() }.start()
            ExitPolicy.stopRequests(ship.http)
            assertEquals(1, sent("\"hangup\""), "windowToo=$windowToo")
            assertTrue(runCatching { ship.http.get("https://ship.test/") }.isFailure, "then nothing more goes")
        }
    }

    @Test
    fun `a shutdown that hangs is halted after the grace`() {
        val halted = CountDownLatch(1)
        val hang = CountDownLatch(1)
        val started = System.nanoTime()
        ExitPolicy.exitAfterShutdown(
            code = 0, graceMs = 300,
            exit = { did += "exit $it" },
            halt = { did += "halt $it"; halted.countDown() },
        ) { hang.await() }
        assertTrue(halted.await(3, TimeUnit.SECONDS), "halted")
        assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) >= 300, "not before the grace")
        assertEquals(listOf("halt 0"), did.toList(), "the stuck shutdown never got to exit")
        hang.countDown()
    }

    @Test
    fun `out of memory anywhere halts at once, with a line in the log`() {
        val logged = CopyOnWriteArrayList<String>()
        val handler = ExitPolicy.fatalHandler(previous = null, log = { m, _ -> logged += m }, halt = { did += "halt $it" })
        handler.uncaughtException(Thread.currentThread(), OutOfMemoryError("Java heap space"))
        assertEquals(listOf("halt 1"), did.toList())
        assertTrue(logged.single().startsWith("fatal on "), "$logged")
    }

    // A deep recursion in one screen is that thread's bug: halting on it
    // ended the app for what the log alone should have said.
    @Test
    fun `a stack overflow is logged, not the end of the app`() {
        val logged = CopyOnWriteArrayList<String>()
        ExitPolicy.fatalHandler(previous = null, log = { m, _ -> logged += m }, halt = { did += "halt $it" })
            .uncaughtException(Thread.currentThread(), StackOverflowError())
        assertTrue(did.isEmpty(), "$did")
        assertTrue(logged.single().startsWith("uncaught on "), "$logged")
    }

    @Test
    fun `anything else goes where it went before, and does not end the app`() {
        val before = CopyOnWriteArrayList<Throwable>()
        val previous = Thread.UncaughtExceptionHandler { _, e -> before += e }
        val handler = ExitPolicy.fatalHandler(previous, log = { _, _ -> did += "logged" }, halt = { did += "halt $it" })
        val e = IllegalStateException("a bug")
        handler.uncaughtException(Thread.currentThread(), e)
        assertEquals(listOf<Throwable>(e), before.toList())
        assertTrue(did.isEmpty(), "$did")
        ExitPolicy.fatalHandler(null, log = { _, _ -> did += "logged" }, halt = { did += "halt $it" })
            .uncaughtException(Thread.currentThread(), e)
        assertEquals(listOf("logged"), did.toList())
    }
}
