package io.nisfeb.talon.reins

import io.nisfeb.talon.ai.AgentMessage
import io.nisfeb.talon.ai.AgentTurn
import io.nisfeb.talon.urbit.FakeShip
import io.nisfeb.talon.urbit.PokeNacked
import io.nisfeb.talon.urbit.UrbitSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Exercises [ReinsInferenceClient] against Talon's REAL [io.nisfeb.talon.urbit.UrbitChannel]
 * and [FakeShip] (real Eyre ack semantics, real wall-clock timing).
 *
 * Pinning real-time turnaround proves teardown pokes (`end-session`, `forget-session`)
 * run BEFORE `collector.cancel()` so `UrbitChannel.awaitStream()` and `POKE_ACK_TIMEOUT_MS`
 * never stall the turn by ~25s.
 */
class ReinsChannelIntegrationTest {

    private fun updateFact(sid: ReinsSid, seq: Long, event: JsonObject): String = buildJsonObject {
        put("sid", buildJsonObject { put("controller", sid.controller); put("key", sid.key) })
        put("seq", seq)
        put("event", event)
    }.toString()

    private fun diffFrame(subId: Long, factJson: String): String =
        """{"id":$subId,"response":"diff","json":$factJson}"""

    private fun outputEvent(contentJson: String): JsonObject = buildJsonObject {
        put("type", "output")
        put("content", contentJson)
    }

    private fun statusEvent(status: String, detail: String = ""): JsonObject = buildJsonObject {
        put("type", "status")
        put("status", status)
        put("detail", detail)
    }

    private fun permEvent(reqId: String, tool: String): JsonObject = buildJsonObject {
        put("type", "permission-request")
        put("reqId", reqId)
        put("tool", tool)
        put("input", "{}")
    }

    @Test
    fun `real UrbitChannel turn completes and tears down in under 2s with exact reins-do wire bodies`() = runBlocking {
        val ship = FakeShip("~zod")
        val sid = ReinsSid("~zod", "0v1.abcde.12345")
        val watchKey = "reins/session/${sid.controller}/${sid.key}"
        val responderScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        ship.refuse = { p ->
            if (p.app == "reins" && p.mark == "reins-do") {
                val cmd = p.json.jsonObject["command"]!!.jsonObject
                val action = cmd["action"]!!.jsonPrimitive.content
                responderScope.launch {
                    val subId = ship.subIds[watchKey] ?: 1L
                    when (action) {
                        "start-session" -> {
                            ship.emit(diffFrame(subId, updateFact(sid, 0, statusEvent("running"))))
                        }
                        "send-turn" -> {
                            ship.emit(diffFrame(subId, updateFact(sid, 1, outputEvent("""{"turn":"working"}"""))))
                            ship.emit(diffFrame(subId, updateFact(sid, 2, outputEvent("""{"text":"Hello from real UrbitChannel!"}"""))))
                            ship.emit(diffFrame(subId, updateFact(sid, 3, outputEvent("""{"usage":{"inputTokens":42,"outputTokens":11,"cacheRead":0,"costUsd":0.002}}"""))))
                            ship.emit(diffFrame(subId, updateFact(sid, 4, outputEvent("""{"turn":"idle"}"""))))
                        }
                        "end-session" -> {
                            ship.emit(diffFrame(subId, updateFact(sid, 5, statusEvent("done"))))
                        }
                    }
                }
            }
            null
        }

        val session = UrbitSession(ship.http, ship.session).apply { tryRestore("~zod") }
        val client = ReinsInferenceClient(
            ourShip = { "~zod" },
            channelFactory = ReinsChannelFactory { UrbitReinsChannelTransport(session.openChannel()) },
            targetResolver = { ReinsTarget(host = "~worker", agentId = "claude-code", model = "claude-sonnet-5-5", account = null) },
            keyGenerator = { sid.key },
        )

        val t0 = System.currentTimeMillis()
        val result = client.complete(
            modelId = "claude-code/claude-sonnet-5-5",
            systemPrompt = "Be brief.",
            userPrompt = "Ping",
            timeoutMs = 10_000L,
        )
        val elapsedMs = System.currentTimeMillis() - t0
        responderScope.cancel()

        assertEquals("Hello from real UrbitChannel!", result.text)
        assertEquals(0.002, result.usage?.costUsd)
        // Must NOT hit awaitStream (5s) or POKE_ACK_TIMEOUT_MS (15s).
        assertTrue(elapsedMs < 2_500L, "real UrbitChannel turn + teardown stalled for ${elapsedMs}ms")

        // Verify exact wire order & bodies matching desk/lib/reins.hoon `de-do` / `de-command`.
        assertEquals(listOf(watchKey), ship.subscribed)
        assertTrue(ship.unsubscribed.isEmpty(), "channel.delete() replaces explicit unsubscribe")
        assertEquals(1, ship.deleted.size, "ephemeral channel must be deleted")
        assertTrue(ship.acked.isEmpty(), "short turn must not spam per-fact ack PUTs")

        val reinsPokes = ship.pokesTo("reins")
        assertEquals(4, reinsPokes.size, "expected start-session, send-turn, end-session, forget-session")
        assertEquals(listOf("reins-do", "reins-do", "reins-do", "reins-do"), reinsPokes.map { it.mark })

        // 1. start-session
        val startBody = reinsPokes[0].json.jsonObject
        assertEquals("~worker", startBody["host"]!!.jsonPrimitive.content)
        val startCmd = startBody["command"]!!.jsonObject
        assertEquals("start-session", startCmd["action"]!!.jsonPrimitive.content)
        assertEquals("~zod", startCmd["sid"]!!.jsonObject["controller"]!!.jsonPrimitive.content)
        assertEquals(sid.key, startCmd["sid"]!!.jsonObject["key"]!!.jsonPrimitive.content)
        assertEquals("claude-code", startCmd["agentId"]!!.jsonPrimitive.content)
        assertEquals("", startCmd["cwd"]!!.jsonPrimitive.content)
        val opts = Json.parseToJsonElement(startCmd["opts"]!!.jsonPrimitive.content).jsonObject
        assertEquals("true", opts["general"]!!.jsonPrimitive.content)
        assertEquals("claude-sonnet-5-5", opts["model"]!!.jsonPrimitive.content)
        assertEquals("default", opts["permissionMode"]!!.jsonPrimitive.content)
        assertNull(opts["account"], "account must be omitted")

        // 2. send-turn
        val sendBody = reinsPokes[1].json.jsonObject
        assertEquals("~worker", sendBody["host"]!!.jsonPrimitive.content)
        val sendCmd = sendBody["command"]!!.jsonObject
        assertEquals("send-turn", sendCmd["action"]!!.jsonPrimitive.content)
        assertEquals(sid.key, sendCmd["sid"]!!.jsonObject["key"]!!.jsonPrimitive.content)
        assertTrue("Ping" in sendCmd["text"]!!.jsonPrimitive.content)

        // 3. end-session
        val endBody = reinsPokes[2].json.jsonObject
        assertEquals("~worker", endBody["host"]!!.jsonPrimitive.content)
        assertEquals("end-session", endBody["command"]!!.jsonObject["action"]!!.jsonPrimitive.content)
        assertEquals(sid.key, endBody["command"]!!.jsonObject["sid"]!!.jsonObject["key"]!!.jsonPrimitive.content)

        // 4. forget-session
        val forgetBody = reinsPokes[3].json.jsonObject
        assertEquals("~worker", forgetBody["host"]!!.jsonPrimitive.content)
        assertEquals("forget-session", forgetBody["command"]!!.jsonObject["action"]!!.jsonPrimitive.content)
        assertEquals(sid.key, forgetBody["command"]!!.jsonObject["sid"]!!.jsonObject["key"]!!.jsonPrimitive.content)
    }

    @Test
    fun `real UrbitChannel denies permission request quickly without stalling teardown`() = runBlocking {
        val ship = FakeShip("~zod")
        val sid = ReinsSid("~zod", "0v2.11111.22222")
        val watchKey = "reins/session/${sid.controller}/${sid.key}"
        val responderScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        ship.refuse = { p ->
            if (p.app == "reins" && p.mark == "reins-do") {
                val cmd = p.json.jsonObject["command"]!!.jsonObject
                val action = cmd["action"]!!.jsonPrimitive.content
                responderScope.launch {
                    val subId = ship.subIds[watchKey] ?: 1L
                    when (action) {
                        "send-turn" -> ship.emit(diffFrame(subId, updateFact(sid, 1, permEvent("p-1", "Bash"))))
                        "answer-permission" -> {
                            ship.emit(diffFrame(subId, updateFact(sid, 2, outputEvent("""{"text":"Refused safely."}"""))))
                            ship.emit(diffFrame(subId, updateFact(sid, 3, statusEvent("done"))))
                        }
                    }
                }
            }
            null
        }

        val session = UrbitSession(ship.http, ship.session).apply { tryRestore("~zod") }
        val client = ReinsInferenceClient(
            ourShip = { "~zod" },
            channelFactory = ReinsChannelFactory { UrbitReinsChannelTransport(session.openChannel()) },
            targetResolver = { ReinsTarget(host = "~worker", agentId = "claude-code", model = "default") },
            keyGenerator = { sid.key },
        )

        val t0 = System.currentTimeMillis()
        val turn = client.runAgentTurn(
            modelId = "claude-code/default",
            system = "",
            messages = listOf(AgentMessage.User("Run bash")),
            tools = emptyList(),
            timeoutMs = 10_000L,
        )
        val elapsedMs = System.currentTimeMillis() - t0
        responderScope.cancel()

        assertTrue(turn is AgentTurn.Final)
        assertEquals("Refused safely.", turn.text)
        assertTrue(elapsedMs < 2_500L, "permission deny turn took ${elapsedMs}ms")

        val ansPoke = ship.pokesTo("reins").first {
            it.json.jsonObject["command"]!!.jsonObject["action"]!!.jsonPrimitive.content == "answer-permission"
        }
        val ansCmd = ansPoke.json.jsonObject["command"]!!.jsonObject
        assertEquals("p-1", ansCmd["reqId"]!!.jsonPrimitive.content)
        assertEquals("deny", ansCmd["verdict"]!!.jsonPrimitive.content)
    }

    @Test
    fun `real UrbitChannel surfaces nacked start-session and refused subscription promptly`() = runBlocking {
        // 1. Nacked start-session
        val nackShip = FakeShip("~zod")
        nackShip.refuse = { p -> if (p.app == "reins") "machine is paused" else null }
        val nackSession = UrbitSession(nackShip.http, nackShip.session).apply { tryRestore("~zod") }
        val nackClient = ReinsInferenceClient(
            ourShip = { "~zod" },
            channelFactory = ReinsChannelFactory { UrbitReinsChannelTransport(nackSession.openChannel()) },
            targetResolver = { ReinsTarget(host = "~worker", agentId = "claude-code", model = "default") },
            keyGenerator = { "0v3.aaaaa.bbbbb" },
        )
        val t0 = System.currentTimeMillis()
        val nackErr = assertFailsWith<PokeNacked> {
            nackClient.complete("claude-code/default", null, "hi", timeoutMs = 10_000L)
        }
        assertTrue("machine is paused" in nackErr.message!!)
        assertTrue(System.currentTimeMillis() - t0 < 2_500L)
        assertEquals(1, nackShip.deleted.size)

        // 2. Refused subscription
        val subShip = FakeShip("~zod")
        val subKey = "0v4.ccccc.ddddd"
        subShip.refuseWatch = { w -> if (w == "reins/session/~zod/$subKey") "not authorized" else null }
        // Give the subscribe error frame a moment to arrive before start-session runs if needed.
        val subSession = UrbitSession(subShip.http, subShip.session).apply { tryRestore("~zod") }
        val subClient = ReinsInferenceClient(
            ourShip = { "~zod" },
            channelFactory = ReinsChannelFactory { UrbitReinsChannelTransport(subSession.openChannel()) },
            targetResolver = {
                delay(20)
                ReinsTarget(host = "~worker", agentId = "claude-code", model = "default")
            },
            keyGenerator = { subKey },
        )
        val t1 = System.currentTimeMillis()
        val subErr = assertFailsWith<IllegalStateException> {
            subClient.complete("claude-code/default", null, "hi", timeoutMs = 10_000L)
        }
        assertTrue("not authorized" in subErr.message!!)
        assertTrue(System.currentTimeMillis() - t1 < 2_500L)
        assertEquals(1, subShip.deleted.size)
    }
}
