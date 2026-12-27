package io.nisfeb.talon.call

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** A call answered with the app closed and the phone locked: see [CallBeforeApp]. */
class CallBeforeAppTest {
    private fun sig(kind: String, id: String) =
        """{"recv":{"from":"~zod","sig":{"$kind":{"id":"$id","sdp":"v=0\na=fingerprint:sha-256 AA:AA\n","fpr":"sha-256 AA:AA"}}}}"""

    private fun make(h: TrunkHarness) = CallController(h.session, CallEngineProvider { ScriptedCallEngine() })

    /** Answered with nothing running, and on the call. */
    private suspend fun answered(h: TrunkHarness, c: CallController, id: String) {
        h.awaitConnected()
        h.emitFact(sig("ring", id))
        assertTrue(CallController.answerSoon(id, 5_000))
        h.emitFact(sig("offer", id))
        h.awaitPut { TrunkHarness.sigIdIn(it, "accept") == id }
        withTimeout(5_000) { c.state.first { it is CallUiState.Active } }
    }

    @Test
    fun `it takes the call, and stops once the call is over`() = runBlocking<Unit>(Dispatchers.Default) {
        val h = TrunkHarness()
        val c = CallBeforeApp.begin("~nec") { make(h) }!!
        try {
            answered(h, c, "early1")
            val done = async(start = CoroutineStart.UNDISPATCHED) { CallBeforeApp.finish(c) }
            delay(200)
            assertTrue(done.isActive, "stopped in the middle of the call")
            h.emitFact(sig("hangup", "early1"))
            assertTrue(withTimeout(20_000) { done.await() })
            assertFalse(CallController.anyStarted())
            assertNull(CallBeforeApp.adopt("~nec"))
        } finally { c.stop() }
    }

    @Test
    fun `the app takes it over mid-call, once, and it is not stopped under it`() = runBlocking<Unit>(Dispatchers.Default) {
        val h = TrunkHarness()
        val c = CallBeforeApp.begin("~nec") { make(h) }!!
        try {
            answered(h, c, "early2")
            assertNull(CallBeforeApp.adopt("~bud"), "another ship's")
            assertSame(c, CallBeforeApp.adopt("~nec"))
            assertNull(CallBeforeApp.adopt("~nec"))
            assertTrue(c.state.value is CallUiState.Active)
            h.emitFact(sig("hangup", "early2"))
            assertFalse(withTimeout(20_000) { CallBeforeApp.finish(c) })
            assertTrue(CallController.anyStarted())
        } finally { c.stop() }
    }

    @Test
    fun `with a controller running none is made`() = runBlocking<Unit>(Dispatchers.Default) {
        val c = make(TrunkHarness())
        c.start()
        try {
            assertNull(CallBeforeApp.begin("~nec") { error("made a second one") })
        } finally { c.stop() }
    }
}
