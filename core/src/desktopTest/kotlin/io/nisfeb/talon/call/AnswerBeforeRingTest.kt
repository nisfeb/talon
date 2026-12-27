package io.nisfeb.talon.call

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A push rings an iPhone's lock screen before the event stream brings the
 * ring, and before there is a controller when it started the app. An
 * answer given then was dropped: the phone showed a connected call and
 * the caller went on ringing.
 */
class AnswerBeforeRingTest {
    private fun ring(id: String) = """{"recv":{"from":"~zod","sig":{"ring":{"id":"$id"}}}}"""
    private fun hangup(id: String) = """{"recv":{"from":"~zod","sig":{"hangup":{"id":"$id"}}}}"""
    private fun offer(id: String) =
        """{"recv":{"from":"~zod","sig":{"offer":{"id":"$id","sdp":"v=0\na=fingerprint:sha-256 AA:AA\n","fpr":"sha-256 AA:AA"}}}}"""

    private val engines = AtomicInteger()
    private fun controller(h: TrunkHarness) =
        CallController(h.session, CallEngineProvider { engines.incrementAndGet(); ScriptedCallEngine() })

    private fun sent(h: TrunkHarness, kind: String, id: String) =
        h.putsSnapshot().count { TrunkHarness.sigIdIn(it, kind) == id }

    /** Every fact sent before this has been handled once it returns. */
    private suspend fun settle(h: TrunkHarness, c: CallController, mode: String = "allow") {
        h.emitFact("""{"policy":{"mode":"$mode"}}""")
        withTimeout(5_000) { c.policy.first { it?.mode?.name.equals(mode, ignoreCase = true) } }
        delay(100)
    }

    private fun run(block: suspend kotlinx.coroutines.CoroutineScope.(TrunkHarness, CallController) -> Unit) = runBlocking(Dispatchers.Default) {
        val h = TrunkHarness()
        val c = controller(h)
        try { block(h, c) } finally { c.stop() }
    }

    @Test
    fun `an answer before there is a controller is taken up by the ring, once`() = run { h, c ->
        val answer = async(start = CoroutineStart.UNDISPATCHED) { CallController.answerSoon("cold1", 5_000) }
        assertTrue(CallController.answerHeld("cold1"))
        c.start()
        h.awaitConnected()
        h.emitFact(ring("cold1"))
        assertTrue(answer.await())
        h.emitFact(offer("cold1"))
        h.awaitPut { TrunkHarness.sigIdIn(it, "accept") == "cold1" }
        settle(h, c)
        assertEquals(1, sent(h, "accept", "cold1"))
        assertEquals(1, engines.get())
        assertFalse(CallController.answerHeld("cold1"))
    }

    @Test
    fun `an answer to a call already ringing here is taken at once`() = run { h, c ->
        c.start()
        h.awaitConnected()
        h.emitFact(ring("warm1"))
        withTimeout(5_000) { c.state.first { it is CallUiState.Incoming } }
        assertTrue(CallController.answerSoon("warm1", 300))
        h.emitFact(offer("warm1"))
        h.awaitPut { TrunkHarness.sigIdIn(it, "accept") == "warm1" }
        // Answered in the app, the system's own answer has nothing to add.
        assertTrue(CallController.answerSoon("warm1", 300))
        settle(h, c)
        assertEquals(1, engines.get())
    }

    @Test
    fun `another call's ring is not answered, and the answer runs out`() = run { h, c ->
        c.start()
        h.awaitConnected()
        val answer = async(start = CoroutineStart.UNDISPATCHED) { CallController.answerSoon("mine1", 600) }
        h.emitFact(ring("other1"))
        withTimeout(5_000) { c.state.first { it is CallUiState.Incoming } }
        assertFalse(answer.await())
        assertFalse(CallController.answerHeld("mine1"))
        assertTrue(c.state.value is CallUiState.Incoming)
        assertEquals(0, engines.get())
    }

    @Test
    fun `a ring after the answer ran out rings, and is not answered`() = run { h, c ->
        assertFalse(CallController.answerSoon("late1", 50))
        c.start()
        h.awaitConnected()
        h.emitFact(ring("late1"))
        withTimeout(5_000) { c.state.first { it is CallUiState.Incoming } }
        h.emitFact(offer("late1"))
        settle(h, c)
        assertTrue(c.state.value is CallUiState.Incoming)
        assertEquals(0, engines.get())
    }

    @Test
    fun `answered then ended before the ring, it neither rings nor opens the microphone`() = run { h, c ->
        val answer = async(start = CoroutineStart.UNDISPATCHED) { CallController.answerSoon("ended1", 5_000) }
        CallController.endEarly("ended1")
        assertFalse(answer.await())
        c.start()
        h.awaitConnected()
        h.emitFact(ring("ended1"))
        h.emitFact(offer("ended1"))
        // The caller is told, once, by the first client that can.
        h.awaitPut { TrunkHarness.sigIdIn(it, "reject") == "ended1" }
        h.emitFact(ring("ended1"))
        settle(h, c)
        assertEquals(CallUiState.None, c.state.value)
        assertEquals(1, sent(h, "reject", "ended1"))
        assertEquals(0, sent(h, "accept", "ended1"))
        assertEquals(0, engines.get())
    }

    @Test
    fun `ended early once it rings here, it is declined`() = run { h, c ->
        c.start()
        h.awaitConnected()
        h.emitFact(ring("raced1"))
        withTimeout(5_000) { c.state.first { it is CallUiState.Incoming } }
        CallController.endEarly("raced1")
        h.awaitPut { TrunkHarness.sigIdIn(it, "reject") == "raced1" }
        h.emitFact(ring("raced1"))
        settle(h, c)
        assertEquals(1, sent(h, "reject", "raced1"))
        assertFalse(c.state.value is CallUiState.Incoming)
    }

    @Test
    fun `a caller who hangs up, or another device answering, ends the wait`() = run { h, c ->
        c.start()
        h.awaitConnected()
        val gaveUp = async(start = CoroutineStart.UNDISPATCHED) { CallController.answerSoon("gone1", 20_000) }
        val elsewhere = async(start = CoroutineStart.UNDISPATCHED) { CallController.answerSoon("gone2", 20_000) }
        h.emitFact(hangup("gone1"))
        assertFalse(withTimeout(5_000) { gaveUp.await() })
        assertTrue(CallController.answerHeld("gone2"))
        h.emitFact("""{"handled":"gone2"}""")
        assertFalse(withTimeout(5_000) { elsewhere.await() })
    }

    @Test
    fun `an answer cancelled while it waits is let go`() = run { h, c ->
        val answer = async(start = CoroutineStart.UNDISPATCHED) { CallController.answerSoon("cut1", 20_000) }
        answer.cancel()
        answer.join()
        c.start()
        h.awaitConnected()
        h.emitFact(ring("cut1"))
        withTimeout(5_000) { c.state.first { it is CallUiState.Incoming } }
        settle(h, c)
        assertEquals(0, engines.get())
    }

    // The app was asleep: its loop sits in a long pause while the lock screen rings.
    @Test
    fun `an answer cuts a reconnect's pause short`() = run { h, c ->
        c.start()
        h.awaitConnected()
        // Each short-lived stream doubles the pause: 2, then 4, then 8 s.
        repeat(2) {
            val before = h.streams.get()
            h.endStream()
            h.await(10_000) { h.streams.get() > before }
        }
        h.endStream()
        delay(200)
        val before = h.streams.get()
        val answer = async(start = CoroutineStart.UNDISPATCHED) { CallController.answerSoon("slept1", 10_000) }
        // Eight seconds jittered is four at the least.
        h.await(2_500) { h.streams.get() > before }
        h.emitFact(ring("slept1"))
        assertTrue(answer.await())
    }

    @Test
    fun `retries with an answer waiting still pause between them`() = run { h, c ->
        c.start()
        h.awaitConnected()
        val answer = async(start = CoroutineStart.UNDISPATCHED) { CallController.answerSoon("paced1", 5_000) }
        val before = h.streams.get()
        h.endStream()
        delay(250)
        assertEquals(before, h.streams.get())
        h.await(2_500) { h.streams.get() > before }
        answer.cancel()
    }

    // We were dialing them when they rang us, and their ring wins.
    @Test
    fun `an answer is taken up by a ring that crosses our own call`() = run { h, c ->
        c.start()
        h.awaitConnected()
        withTimeout(5_000) { c.policy.first { it != null } }
        c.placeCall("~zod")
        withTimeout(5_000) { c.state.first { it is CallUiState.Outgoing } }
        val answer = async(start = CoroutineStart.UNDISPATCHED) { CallController.answerSoon("glare1", 5_000) }
        h.emitFact(ring("glare1"))
        assertTrue(answer.await())
        h.emitFact(offer("glare1"))
        h.awaitPut { TrunkHarness.sigIdIn(it, "accept") == "glare1" }
    }

    @Test
    fun `an answer resumes a stream that died quietly`() = run { h, c ->
        c.start()
        h.awaitConnected()
        settle(h, c)
        val before = h.streams.get()
        val answer = async(start = CoroutineStart.UNDISPATCHED) { CallController.answerSoon("quiet1", 8_000, quietMs = 50) }
        h.await(5_000) { h.streams.get() > before }
        h.emitFact(ring("quiet1"))
        assertTrue(answer.await())
    }

    @Test
    fun `an answer leaves a live stream alone`() = run { h, c ->
        c.start()
        h.awaitConnected()
        settle(h, c)
        val before = h.streams.get()
        assertFalse(CallController.answerSoon("lively1", 1_500))
        assertEquals(before, h.streams.get())
    }

    // Suspended, a phone keeps a stream whose socket is dead and says nothing.
    @Test
    fun `a stream gone quiet is ended for its reader, and a live one is left`() = runBlocking<Unit>(Dispatchers.Default) {
        val h = TrunkHarness()
        val ch = h.session.openChannel()
        ch.endQuietStream(0) // before it opens: nothing to end
        val read = async { runCatching { ch.events().collect {} } }
        h.await { ch.lastStreamMs != 0L }
        ch.endQuietStream(60_000)
        delay(150)
        assertTrue(read.isActive)
        ch.endQuietStream(50)
        assertTrue(withTimeout(5_000) { read.await() }.isFailure)
        assertFalse(ch.gone, "the channel is kept, to be resumed")
    }
}
