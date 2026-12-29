package io.nisfeb.talon.call

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Who hears that a call ended, and from where. The app letting go of a
 * call told nobody; a device that lost the race to answer hung up the
 * one that won; the call notification's Hang up did nothing during a
 * call's Ended notice; and a decline from the notification left its
 * channel on the ship and held the receiver for the ack's whole wait.
 */
class CallEndsTest {
    private fun ring(id: String) = """{"recv":{"from":"~zod","sig":{"ring":{"id":"$id"}}}}"""
    private fun offer(id: String) =
        """{"recv":{"from":"~zod","sig":{"offer":{"id":"$id","sdp":"v=0\na=fingerprint:sha-256 AA:AA\n","fpr":"sha-256 AA:AA"}}}}"""

    private fun hangups(h: TrunkHarness, id: String) = h.putsSnapshot().count { TrunkHarness.sigIdIn(it, "hangup") == id }

    @Test
    fun `letting go of a placed call hangs it up on the peer, and a ring is left alone`() = runBlocking<Unit> {
        val h = TrunkHarness()
        val c = CallController(h.session, CallEngineProvider { HangingCallEngine() })
        c.start()
        h.awaitConnected()
        withTimeout(10_000) { c.policy.first { it != null } }
        c.placeCall("~zod")
        withTimeout(10_000) { c.state.first { it is CallUiState.Outgoing } }
        h.awaitPut { TrunkHarness.sigIdIn(it, "ring") != null }
        val id = c.currentCallId!!
        c.stop()
        h.awaitPut { TrunkHarness.sigIdIn(it, "hangup") == id }
        h.awaitPut { it.contains("\"action\":\"delete\"") }
        val puts = h.putsSnapshot()
        assertTrue(
            puts.indexOfFirst { TrunkHarness.sigIdIn(it, "hangup") == id } < puts.indexOfLast { it.contains("\"action\":\"delete\"") },
            "the hangup goes on the channel before it is ended",
        )

        val h2 = TrunkHarness()
        val ringing = CallController(h2.session, CallEngineProvider { HangingCallEngine() })
        ringing.start()
        h2.awaitConnected()
        h2.emitFact(ring("r1"))
        withTimeout(10_000) { ringing.state.first { it is CallUiState.Incoming } }
        ringing.stop()
        h2.awaitPut { it.contains("\"action\":\"delete\"") }
        assertTrue(h2.putsSnapshot().none { TrunkHarness.sigIdIn(it, "reject") != null || TrunkHarness.sigIdIn(it, "hangup") != null })
    }

    // The stream closing first held the hangup back for longer than stop
    // waits, so it was never sent. This ran in either order before.
    @Test
    fun `letting go of a call with the stream already down still hangs up`() = runBlocking<Unit> {
        val h = TrunkHarness()
        val c = CallController(h.session, CallEngineProvider { HangingCallEngine() })
        c.start()
        h.awaitConnected()
        withTimeout(10_000) { c.policy.first { it != null } }
        c.placeCall("~zod")
        h.awaitPut { TrunkHarness.sigIdIn(it, "ring") != null }
        val id = c.currentCallId!!
        h.streamDelayMs = 60_000
        val asked = h.opened.size
        h.endStream()
        h.await { h.opened.size > asked } // down, and the next one not answered
        c.stop()
        h.awaitPut { TrunkHarness.sigIdIn(it, "hangup") == id }
        h.awaitPut { it.contains("\"action\":\"delete\"") }
    }

    private suspend fun placed(h: TrunkHarness): Pair<CallController, String> {
        val c = CallController(h.session, CallEngineProvider { HangingCallEngine() })
        c.start()
        h.awaitConnected()
        withTimeout(10_000) { c.policy.first { it != null } }
        c.placeCall("~zod")
        h.awaitPut { TrunkHarness.sigIdIn(it, "ring") != null }
        return c to c.currentCallId!!
    }

    // Quitting cancels every request next, so the hangup must be out.
    @Test
    fun `stopping everything waits for the hangup, whoever stopped the call first`() = runBlocking<Unit> {
        for (windowFirst in listOf(false, true)) {
            val h = TrunkHarness()
            val (c, id) = placed(h)
            h.putDelayMs = 500
            if (windowFirst) c.stop()
            val began = System.currentTimeMillis()
            CallController.stopAll()
            val took = System.currentTimeMillis() - began
            assertEquals(1, hangups(h, id), "windowFirst=$windowFirst")
            assertTrue(took < 2_500, "sent is enough, no ack is coming: waited $took ms")
            c.stop()
            delay(700)
            assertEquals(1, hangups(h, id), "told once")
        }
    }

    @Test
    fun `media that fails to close still hangs up`() = runBlocking<Unit> {
        val h = TrunkHarness()
        val inUse = kotlinx.coroutines.CompletableDeferred<Unit>()
        val c = CallController(h.session, CallEngineProvider {
            object : CallEngine by HangingCallEngine() {
                override suspend fun createOffer(): SessionDesc { inUse.complete(Unit); kotlinx.coroutines.awaitCancellation() }
                override fun close() = error("the audio device is gone")
            }
        })
        c.start()
        h.awaitConnected()
        withTimeout(10_000) { c.policy.first { it != null } }
        c.placeCall("~zod")
        withTimeout(10_000) { inUse.await() }
        val id = c.currentCallId!!
        val began = System.currentTimeMillis()
        CallController.stopAll()
        val took = System.currentTimeMillis() - began
        assertEquals(1, hangups(h, id))
        assertTrue(took < 2_500, "waited $took ms")
    }

    @Test
    fun `stopping everything gives up on a ship that does not answer`() = runBlocking<Unit> {
        val h = TrunkHarness()
        placed(h)
        h.putDelayMs = 60_000
        val began = System.currentTimeMillis()
        CallController.stopAll()
        val took = System.currentTimeMillis() - began
        assertTrue(took in 2_500..5_000, "waited $took ms")
    }

    @Test
    fun `stopping everything with no call waits for no ship`() = runBlocking<Unit> {
        val h = TrunkHarness()
        val c = CallController(h.session, CallEngineProvider { HangingCallEngine() })
        c.start()
        h.awaitConnected()
        h.putDelayMs = 60_000
        val began = System.currentTimeMillis()
        CallController.stopAll()
        val took = System.currentTimeMillis() - began
        assertTrue(took < 2_000, "waited $took ms")
    }

    // Two of our devices answering at once both send an accept; the
    // caller takes the first. The other never connects, and its give-up
    // must not hang up the call the first is on.
    @Test
    fun `an answered call that never connected ends here only`() = runBlocking<Unit> {
        val h = TrunkHarness()
        val c = CallController(h.session, CallEngineProvider { ScriptedCallEngine() }, connectTimeoutMs = 300)
        try {
            c.start()
            h.awaitConnected()
            h.emitFact(ring("c1"))
            withTimeout(10_000) { c.state.first { it is CallUiState.Incoming } }
            h.emitFact(offer("c1"))
            c.accept()
            h.awaitPut { TrunkHarness.sigIdIn(it, "accept") == "c1" }
            val end = withTimeout(5_000) { c.state.first { it is CallUiState.Ended } }
            assertEquals("couldn't connect", (end as CallUiState.Ended).reason)
            delay(300)
            assertEquals(0, hangups(h, "c1"), "the loser of the race hung up the winner's call")
        } finally {
            c.stop()
        }
    }

    @Test
    fun `a call we placed that never connected is still hung up on the peer`() = runBlocking<Unit> {
        val h = TrunkHarness()
        val c = CallController(h.session, CallEngineProvider { ScriptedCallEngine() }, connectTimeoutMs = 300)
        try {
            c.start()
            h.awaitConnected()
            withTimeout(10_000) { c.policy.first { it != null } }
            c.placeCall("~zod")
            h.awaitPut { TrunkHarness.sigIdIn(it, "offer") != null }
            val id = c.currentCallId!!
            h.emitFact("""{"recv":{"from":"~zod","sig":{"accept":{"id":"$id","sdp":"v=0\na=fingerprint:sha-256 AA:BB\n","fpr":"sha-256 AA:BB"}}}}""")
            val end = withTimeout(5_000) { c.state.first { it is CallUiState.Ended } }
            assertEquals("couldn't connect", (end as CallUiState.Ended).reason)
            h.awaitPut { TrunkHarness.sigIdIn(it, "hangup") == id }
        } finally {
            c.stop()
        }
    }

    @Test
    fun `hang up ends a call that is on, and says when there is none`() = runBlocking<Unit> {
        val h = TrunkHarness()
        val c = CallController(h.session, CallEngineProvider { HangingCallEngine() })
        try {
            c.start()
            h.awaitConnected()
            withTimeout(10_000) { c.policy.first { it != null } }
            assertFalse(c.hangupLive(), "no call")
            h.emitFact(ring("r1"))
            withTimeout(10_000) { c.state.first { it is CallUiState.Incoming } }
            assertFalse(c.hangupLive(), "a ring is not a call on")
            c.reject()
            withTimeout(10_000) { c.state.first { it is CallUiState.Ended } }
            assertFalse(c.hangupLive(), "an Ended notice is not a call: the line beside it is what is on")

            c.placeCall("~zod")
            withTimeout(10_000) { c.state.first { it is CallUiState.Outgoing } }
            val id = c.currentCallId!!
            assertTrue(c.hangupLive())
            h.awaitPut { TrunkHarness.sigIdIn(it, "hangup") == id }
        } finally {
            c.stop()
        }
    }

    @Test
    fun `a decline from outside the app ends its channel and does not wait on the ack`() = runBlocking<Unit> {
        val h = TrunkHarness()
        val started = System.currentTimeMillis()
        assertTrue(CallController.declineWithoutApp(h.session, "~zod", "c9", waitMs = 500))
        val took = System.currentTimeMillis() - started
        assertTrue(took < 4_000, "held for ${took}ms")
        val puts = h.putsSnapshot()
        val reject = puts.indexOfFirst { TrunkHarness.sigIdIn(it, "reject") == "c9" }
        assertTrue(reject >= 0, "$puts")
        assertTrue("\"declined\"" in puts[reject])
        assertTrue(puts.drop(reject + 1).any { it.contains("\"action\":\"delete\"") }, "the channel is ended on the ship")
    }

    private fun accepts(h: TrunkHarness, id: String) = h.putsSnapshot().count { TrunkHarness.sigIdIn(it, "accept") == id }

    // A Decline from this phone's notification went out on a channel of
    // its own, and the ship's "handled" then ended the ring here as
    // answered elsewhere: the call log said another device took it.
    @Test
    fun `a decline from the notification while it rings here is filed as declined`() = runBlocking<Unit> {
        val h = TrunkHarness()
        val c = CallController(h.session, CallEngineProvider { HangingCallEngine() })
        try {
            c.start()
            h.awaitConnected()
            h.emitFact(ring("d1"))
            withTimeout(10_000) { c.state.first { it is CallUiState.Incoming } }
            val ours = h.putsWithPaths().first { "\"action\":\"subscribe\"" in it.second }.first
            assertTrue(CallController.declineWithoutApp(h.session, "~zod", "d1", waitMs = 500))
            val end = withTimeout(5_000) { c.state.first { it is CallUiState.Ended } }
            assertEquals(CallEnd.Rejected, callEnd(incoming = true, answered = false, end = end))
            val reject = h.awaitPut { TrunkHarness.sigIdIn(it, "reject") == "d1" }
            assertTrue("\"declined\"" in reject, reject)
            assertEquals(setOf(ours), h.putsWithPaths().map { it.first }.toSet(), "on the app's channel; none opened for it")
        } finally {
            c.stop()
        }
    }

    @Test
    fun `a call declined from the notification before its ring arrives does not ring`() = runBlocking<Unit> {
        val h = TrunkHarness()
        val c = CallController(h.session, CallEngineProvider { HangingCallEngine() })
        try {
            c.start()
            h.awaitConnected()
            assertTrue(CallController.declineWithoutApp(h.session, "~zod", "d2", waitMs = 500))
            h.awaitPut { TrunkHarness.sigIdIn(it, "reject") == "d2" }
            h.emitFact(ring("d2"))
            h.emitFact("""{"policy":{"mode":"allow"}}""")
            withTimeout(10_000) { c.policy.first { it?.mode == CallPolicy.Mode.Allow } }
            assertEquals(CallUiState.None, c.state.value, "rang for a call declined already")
            h.emitFact(ring("d3"))
            withTimeout(10_000) { c.state.first { it is CallUiState.Incoming } }
        } finally {
            c.stop()
        }
    }

    // The device that lost the race to answer sat connecting until its
    // watchdog, and answered each restart offer the caller sent the
    // device that won: the caller took its answer over the winner's.
    @Test
    fun `a device whose media never came up does not answer a restart`() = runBlocking<Unit> {
        val h = TrunkHarness()
        val eng = ScriptedCallEngine()
        val c = CallController(h.session, CallEngineProvider { eng })
        try {
            c.start()
            h.awaitConnected()
            h.emitFact(ring("r1"))
            withTimeout(10_000) { c.state.first { it is CallUiState.Incoming } }
            h.emitFact(offer("r1"))
            c.accept()
            h.awaitPut { TrunkHarness.sigIdIn(it, "accept") == "r1" }
            h.emitFact(offer("r1"))
            h.emitFact("""{"policy":{"mode":"allow"}}""")
            withTimeout(10_000) { c.policy.first { it?.mode == CallPolicy.Mode.Allow } }
            delay(300)
            assertEquals(1, accepts(h, "r1"), "answered a restart meant for the device that won")
            assertTrue(c.state.value is CallUiState.Active)

            // Its media up, a restart is its own.
            eng.stateFlow.value = MediaState.Live
            withTimeout(10_000) { c.state.first { (it as? CallUiState.Active)?.media == MediaState.Live } }
            h.emitFact(offer("r1"))
            h.await { accepts(h, "r1") == 2 }
        } finally {
            c.stop()
        }
    }
}
