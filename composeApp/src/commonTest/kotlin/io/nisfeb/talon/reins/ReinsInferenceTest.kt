package io.nisfeb.talon.reins

import io.nisfeb.talon.ai.AgentClient
import io.nisfeb.talon.ai.AgentImage
import io.nisfeb.talon.ai.AgentMessage
import io.nisfeb.talon.ai.AgentTurn
import io.nisfeb.talon.ai.AiClient
import io.nisfeb.talon.ai.AiSettings
import io.nisfeb.talon.urbit.PokeNacked
import io.nisfeb.talon.urbit.UrbitEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReinsInferenceTest {

    // ── Wire shapes & parsers ──────────────────────────────────────

    @Test
    fun `ReinsUvKey produces canonical Urbit @uv format`() {
        val rng = Random(42)
        val pattern = Regex("""^0v[1-9a-v]\.[0-9a-v]{5}\.[0-9a-v]{5}$""")
        repeat(20) {
            val key = ReinsUvKey.random(rng)
            assertTrue(pattern.matches(key), "non-canonical @uv key: $key")
        }
    }

    @Test
    fun `reins wire builders match lib reins hoon contract`() {
        val sid = ReinsSid("~zod", "0v1.abcde.12345")
        val start = reinsDo(
            "~worker",
            reinsStartSession(
                sid,
                "claude-code",
                cwd = "",
                opts = reinsStartOpts(model = "claude-sonnet-5-5", general = true),
            ),
        )
        assertEquals("~worker", start["host"]!!.jsonPrimitive.content)
        val cmd = start["command"]!!.jsonObject
        assertEquals("start-session", cmd["action"]!!.jsonPrimitive.content)
        assertEquals("claude-code", cmd["agentId"]!!.jsonPrimitive.content)
        assertEquals("~zod", cmd["sid"]!!.jsonObject["controller"]!!.jsonPrimitive.content)
        assertEquals("0v1.abcde.12345", cmd["sid"]!!.jsonObject["key"]!!.jsonPrimitive.content)
        val optsObj = Json.parseToJsonElement(cmd["opts"]!!.jsonPrimitive.content).jsonObject
        assertEquals("true", optsObj["general"]!!.jsonPrimitive.content)
        assertNull(optsObj["account"], "account omitted by default")
        assertEquals("claude-sonnet-5-5", optsObj["model"]!!.jsonPrimitive.content)
        assertEquals("default", optsObj["permissionMode"]!!.jsonPrimitive.content)

        // "default" model is omitted from opts so the harness picks its own latest default.
        val defOpts = Json.parseToJsonElement(reinsStartOpts(model = "default")).jsonObject
        assertNull(defOpts["model"])
        assertEquals("default", defOpts["permissionMode"]!!.jsonPrimitive.content)

        // send-turn omits images when empty, encodes base64 when present.
        val plainTurn = reinsSendTurn(sid, "hello")
        assertNull(plainTurn["images"])
        val imgTurn = reinsSendTurn(sid, "look", listOf(ReinsImage("image/png", byteArrayOf(1, 2, 3))))
        val imgs = imgTurn["images"]!!.jsonArray
        assertEquals(1, imgs.size)
        assertEquals("image/png", imgs[0].jsonObject["mime"]!!.jsonPrimitive.content)
        assertEquals("AQID", imgs[0].jsonObject["data"]!!.jsonPrimitive.content)

        // forget-session matches de-command %forget-session.
        val forget = reinsDo("~worker", reinsForgetSession(sid))
        assertEquals("~worker", forget["host"]!!.jsonPrimitive.content)
        assertEquals("forget-session", forget["command"]!!.jsonObject["action"]!!.jsonPrimitive.content)
        assertEquals("0v1.abcde.12345", forget["command"]!!.jsonObject["sid"]!!.jsonObject["key"]!!.jsonPrimitive.content)
    }

    @Test
    fun `parseReinsOutputContent decodes text, turn, tool, usage, and falls back to Raw`() {
        assertEquals(ReinsOutputContent.Text("Hello"), parseReinsOutputContent("""{"text":"Hello"}"""))
        assertEquals(ReinsOutputContent.Turn(true), parseReinsOutputContent("""{"turn":"working"}"""))
        assertEquals(ReinsOutputContent.Turn(false), parseReinsOutputContent("""{"turn":"idle"}"""))
        assertEquals(
            ReinsOutputContent.Usage(120, 45, 30, 0.0042),
            parseReinsOutputContent("""{"usage":{"inputTokens":120,"outputTokens":45,"cacheRead":30,"costUsd":0.0042}}"""),
        )
        assertEquals(
            ReinsOutputContent.Tool("t1", "Read", """{"path":"a.kt"}"""),
            parseReinsOutputContent("""{"tool":{"id":"t1","name":"Read","input":{"path":"a.kt"}}}"""),
        )
        assertEquals(ReinsOutputContent.Raw("not-json"), parseReinsOutputContent("not-json"))
    }

    @Test
    fun `parseReinsModelRef splits agent and model cleanly`() {
        assertEquals("claude-code" to "claude-sonnet-5-5", parseReinsModelRef("claude-code/claude-sonnet-5-5"))
        assertEquals("antigravity" to "gemini-4-neon-high", parseReinsModelRef("antigravity/gemini-4-neon-high"))
        assertEquals("claude-code" to "claude-opus-5-5", parseReinsModelRef("claude-opus-5-5"))
        assertEquals("claude-code" to "default", parseReinsModelRef(""))
    }

    // ── Fake Eyre channel transport for E2E inference tests ────────

    private class FakeTransport(
        private val onSubscribe: ((emitFrame: (JsonObject) -> Unit) -> Unit)? = null,
        private val onDelete: (suspend () -> Unit)? = null,
        private val onPoke: suspend (app: String, mark: String, payload: JsonObject, emitFact: (JsonElement) -> Unit) -> Unit = { _, _, _, _ -> },
    ) : ReinsChannelTransport {
        val log = mutableListOf<String>()
        val pokes = mutableListOf<Pair<String, JsonObject>>()
        var deleted = false
        val ackedIds = mutableListOf<Long>()

        private val inbox = Channel<UrbitEvent>(Channel.UNLIMITED)
        private var nextEventId = 1L

        fun emitRaw(frame: JsonObject) {
            inbox.trySend(UrbitEvent(id = nextEventId++, body = frame))
        }

        fun emitFact(factJson: JsonElement) {
            emitRaw(
                buildJsonObject {
                    put("id", 7L)
                    put("response", "diff")
                    put("json", factJson)
                },
            )
        }

        override suspend fun subscribe(app: String, path: String): Long {
            log += "subscribe:$app:$path"
            onSubscribe?.invoke(::emitRaw)
            return 7L
        }

        override suspend fun poke(app: String, mark: String, payload: JsonElement, confirm: Boolean) {
            val obj = payload.jsonObject
            val action = obj["command"]?.jsonObject?.get("action")?.jsonPrimitive?.content ?: "?"
            log += "poke:$app:$mark:$action"
            pokes += mark to obj
            onPoke(app, mark, obj, ::emitFact)
        }

        override fun events(): Flow<UrbitEvent> = inbox.receiveAsFlow()

        override suspend fun ack(eventId: Long) {
            ackedIds += eventId
        }

        override suspend fun delete() {
            log += "delete"
            onDelete?.invoke()
            deleted = true
            inbox.close()
        }
    }

    private fun updateFact(sid: ReinsSid, seq: Long, event: JsonObject): JsonObject = buildJsonObject {
        put("sid", buildJsonObject { put("controller", sid.controller); put("key", sid.key) })
        put("seq", seq)
        put("event", event)
    }

    private fun outputEvent(contentJson: String): JsonObject = buildJsonObject {
        put("type", "output")
        put("content", contentJson)
    }

    private fun statusEvent(status: String, detail: String = ""): JsonObject = buildJsonObject {
        put("type", "status")
        put("status", status)
        put("detail", detail)
    }

    private fun permRequestEvent(reqId: String, tool: String, input: String = "{}"): JsonObject = buildJsonObject {
        put("type", "permission-request")
        put("reqId", reqId)
        put("tool", tool)
        put("input", input)
    }

    // ── E2E AgentClient & AiClient routing through Reins ───────────

    @Test
    fun `AgentClient streams Reins turn with default permissionMode, omits account, forgets session, and deletes channel`() = runTest {
        val sid = ReinsSid("~zod", "0v1.aaaaa.bbbbb")
        val transport = FakeTransport { _, _, payload, emit ->
            val cmd = payload["command"]!!.jsonObject
            when (cmd["action"]!!.jsonPrimitive.content) {
                "start-session" -> emit(updateFact(sid, 0, statusEvent("running")))
                "send-turn" -> {
                    emit(updateFact(sid, 1, outputEvent("""{"turn":"working"}""")))
                    emit(updateFact(sid, 2, outputEvent("""{"tool":{"id":"t1","name":"search","input":{}}}""")))
                    emit(updateFact(sid, 3, outputEvent("""{"text":"First paragraph."}""")))
                    emit(updateFact(sid, 4, outputEvent("""{"text":"Second paragraph."}""")))
                    emit(updateFact(sid, 5, outputEvent("""{"usage":{"inputTokens":100,"outputTokens":40,"cacheRead":20,"costUsd":0.012}}""")))
                    emit(updateFact(sid, 6, outputEvent("""{"turn":"idle"}""")))
                }
                "end-session" -> emit(updateFact(sid, 7, statusEvent("done")))
            }
        }

        val reinsClient = ReinsInferenceClient(
            ourShip = { "~zod" },
            channelFactory = ReinsChannelFactory { transport },
            targetResolver = { modelId ->
                val (agent, model) = parseReinsModelRef(modelId)
                ReinsTarget(host = "~worker", agentId = agent, model = model, account = null)
            },
            keyGenerator = { sid.key },
        )

        val agentClient = AgentClient(
            reinsClient = { reinsClient },
        ) {
            AiSettings.Config(
                provider = AiSettings.Provider.Reins,
                apiKey = "",
                model = "claude-code/claude-sonnet-5-5",
            )
        }

        val textDeltas = mutableListOf<String>()
        val thinkingDeltas = mutableListOf<String>()
        val turn = agentClient.streamWithTools(
            system = "Be concise.",
            messages = listOf(
                AgentMessage.User("Check this photo", images = listOf(AgentImage("image/jpeg", byteArrayOf(9, 8)))),
            ),
            tools = emptyList(),
            modelOverride = "claude-code/claude-opus-5-5",
            onTextDelta = { textDeltas += it },
            onThinkingDelta = { thinkingDeltas += it },
        )

        // Verify subscribe-before-poke, end-session, forget-session, delete — NO unsubscribe.
        assertEquals(
            listOf(
                "subscribe:reins:/session/~zod/0v1.aaaaa.bbbbb",
                "poke:reins:reins-do:start-session",
                "poke:reins:reins-do:send-turn",
                "poke:reins:reins-do:end-session",
                "poke:reins:reins-do:forget-session",
                "delete",
            ),
            transport.log,
        )
        // Verify start-session opts: permissionMode = "default", account omitted, modelOverride applied.
        val startOpts = Json.parseToJsonElement(
            transport.pokes[0].second["command"]!!.jsonObject["opts"]!!.jsonPrimitive.content,
        ).jsonObject
        assertEquals("default", startOpts["permissionMode"]!!.jsonPrimitive.content)
        assertEquals("true", startOpts["general"]!!.jsonPrimitive.content)
        assertNull(startOpts["account"])
        assertEquals("claude-opus-5-5", startOpts["model"]!!.jsonPrimitive.content)

        // Verify image attachment reached send-turn.
        assertEquals(1, transport.pokes[1].second["command"]!!.jsonObject["images"]!!.jsonArray.size)

        // Short turn should not spam per-fact ack PUTs.
        assertTrue(transport.ackedIds.isEmpty(), "short turn must not ack every fact individually: ${transport.ackedIds}")

        // Verify streamed text, thinking, and usage.
        assertTrue(turn is AgentTurn.Final)
        assertEquals("First paragraph.\n\nSecond paragraph.", turn.text)
        assertEquals(listOf("First paragraph.", "\n\nSecond paragraph."), textDeltas)
        assertEquals(listOf("Using search…\n"), thinkingDeltas)
        val usage = assertNotNull(turn.usage)
        assertEquals(100L, usage.inputTokens)
        assertEquals(40L, usage.outputTokens)
        assertEquals(20L, usage.cacheReadTokens)
        assertEquals(0.012, usage.costUsd)
        assertTrue(transport.deleted)
    }

    @Test
    fun `AiClient routes one-shot completion through Reins, skips end-session when already done, and forgets session`() = runTest {
        val sid = ReinsSid("~zod", "0v2.ccccc.ddddd")
        val transport = FakeTransport { _, _, payload, emit ->
            if (payload["command"]!!.jsonObject["action"]!!.jsonPrimitive.content == "send-turn") {
                emit(updateFact(sid, 1, outputEvent("""{"text":"Summary: all clear."}""")))
                emit(updateFact(sid, 2, outputEvent("""{"usage":{"inputTokens":50,"outputTokens":10,"cacheRead":0,"costUsd":0.003}}""")))
                emit(updateFact(sid, 3, statusEvent("done")))
            }
        }
        val reinsClient = ReinsInferenceClient(
            ourShip = { "~zod" },
            channelFactory = ReinsChannelFactory { transport },
            targetResolver = { ReinsTarget(host = "~zod", agentId = "hermes", model = "default") },
            keyGenerator = { sid.key },
        )
        val aiClient = AiClient(reinsClient = { reinsClient }) {
            AiSettings.Config(
                provider = AiSettings.Provider.Reins,
                apiKey = "",
                model = "hermes/default",
            )
        }
        val answer = aiClient.complete("Summarize unread messages.", "Alice: hi\nBob: ok")
        assertEquals("Summary: all clear.", answer)
        assertEquals(0.003, aiClient.lastCostUsd)
        assertEquals(
            listOf(
                "subscribe:reins:/session/~zod/0v2.ccccc.ddddd",
                "poke:reins:reins-do:start-session",
                "poke:reins:reins-do:send-turn",
                "poke:reins:reins-do:forget-session",
                "delete",
            ),
            transport.log,
        )
        assertTrue(transport.deleted)
    }

    @Test
    fun `denies host permission requests automatically and completes turn`() = runTest {
        val sid = ReinsSid("~zod", "0v4.11111.22222")
        val transport = FakeTransport { _, _, payload, emit ->
            val cmd = payload["command"]!!.jsonObject
            when (cmd["action"]!!.jsonPrimitive.content) {
                "send-turn" -> {
                    emit(updateFact(sid, 1, permRequestEvent("req-42", "Bash", """{"command":"rm -rf /"}""")))
                }
                "answer-permission" -> {
                    assertEquals("req-42", cmd["reqId"]!!.jsonPrimitive.content)
                    assertEquals("deny", cmd["verdict"]!!.jsonPrimitive.content)
                    emit(updateFact(sid, 2, outputEvent("""{"text":"I cannot run shell commands here."}""")))
                    emit(updateFact(sid, 3, statusEvent("done")))
                }
            }
        }
        val reinsClient = ReinsInferenceClient(
            ourShip = { "~zod" },
            channelFactory = ReinsChannelFactory { transport },
            targetResolver = { ReinsTarget(host = "~worker", agentId = "claude-code", model = "default") },
            keyGenerator = { sid.key },
        )
        val thinking = mutableListOf<String>()
        val turn = reinsClient.runAgentTurn(
            modelId = "claude-code/default",
            system = "",
            messages = listOf(AgentMessage.User("Run something")),
            tools = emptyList(),
            onThinkingDelta = { thinking += it },
        )
        assertTrue(turn is AgentTurn.Final)
        assertEquals("I cannot run shell commands here.", turn.text)
        assertTrue(thinking.any { "Denied permission request for Bash" in it })
        assertTrue("poke:reins:reins-do:answer-permission" in transport.log)
        assertTrue(transport.deleted)
    }

    @Test
    fun `refused subscription fails cleanly and deletes channel`() = runTest {
        val sid = ReinsSid("~zod", "0v5.33333.44444")
        val transport = FakeTransport(
            onSubscribe = { emitRaw ->
                emitRaw(
                    buildJsonObject {
                        put("id", 7L)
                        put("response", "subscribe")
                        put("err", "session watch refused")
                    },
                )
            },
        )
        val reinsClient = ReinsInferenceClient(
            ourShip = { "~zod" },
            channelFactory = ReinsChannelFactory { transport },
            targetResolver = { ReinsTarget(host = "~zod", agentId = "claude-code", model = "default") },
            keyGenerator = { sid.key },
        )
        val err = assertFailsWith<IllegalStateException> {
            reinsClient.complete("claude-code/default", null, "hello")
        }
        assertTrue(err.message!!.contains("session watch refused"))
        assertTrue(transport.deleted)
    }

    @Test
    fun `nacked start-session surfaces PokeNacked, skips send-turn and teardown pokes, and deletes channel`() = runTest {
        val sid = ReinsSid("~zod", "0v6.55555.66666")
        val transport = FakeTransport { _, _, payload, _ ->
            if (payload["command"]!!.jsonObject["action"]!!.jsonPrimitive.content == "start-session") {
                throw PokeNacked("reins", "reins-do", "host is paused")
            }
        }
        val reinsClient = ReinsInferenceClient(
            ourShip = { "~zod" },
            channelFactory = ReinsChannelFactory { transport },
            targetResolver = { ReinsTarget(host = "~worker", agentId = "claude-code", model = "default") },
            keyGenerator = { sid.key },
        )
        val err = assertFailsWith<PokeNacked> {
            reinsClient.complete("claude-code/default", null, "hello")
        }
        assertTrue(err.message!!.contains("host is paused"))
        assertFalse("poke:reins:reins-do:send-turn" in transport.log)
        assertFalse("poke:reins:reins-do:end-session" in transport.log)
        assertFalse("poke:reins:reins-do:forget-session" in transport.log)
        assertTrue(transport.deleted)
    }

    @Test
    fun `timeout cleans up with end-session, forget-session, and delete`() = runTest {
        val sid = ReinsSid("~zod", "0v7.77777.88888")
        val transport = FakeTransport { _, _, payload, emit ->
            if (payload["command"]!!.jsonObject["action"]!!.jsonPrimitive.content == "end-session") {
                emit(updateFact(sid, 99, statusEvent("killed")))
            }
        }
        val reinsClient = ReinsInferenceClient(
            ourShip = { "~zod" },
            channelFactory = ReinsChannelFactory { transport },
            targetResolver = { ReinsTarget(host = "~worker", agentId = "claude-code", model = "default") },
            keyGenerator = { sid.key },
            terminalWaitMs = 200L,
        )
        val err = assertFailsWith<IllegalStateException> {
            reinsClient.complete("claude-code/default", null, "hello", timeoutMs = 50L)
        }
        assertTrue(err.message!!.contains("timed out"))
        assertTrue("poke:reins:reins-do:end-session" in transport.log)
        assertTrue("poke:reins:reins-do:forget-session" in transport.log)
        assertTrue(transport.deleted)
    }

    @Test
    fun `cancelling mid-turn runs end-session, forget-session, and delete under NonCancellable`() = runTest {
        val sid = ReinsSid("~zod", "0v8.99999.aaaaa")
        val turnStarted = CompletableDeferred<Unit>()
        val transport = FakeTransport { _, _, payload, emit ->
            when (payload["command"]!!.jsonObject["action"]!!.jsonPrimitive.content) {
                "send-turn" -> {
                    emit(updateFact(sid, 1, outputEvent("""{"turn":"working"}""")))
                    turnStarted.complete(Unit)
                }
                "end-session" -> emit(updateFact(sid, 2, statusEvent("killed")))
            }
        }
        val reinsClient = ReinsInferenceClient(
            ourShip = { "~zod" },
            channelFactory = ReinsChannelFactory { transport },
            targetResolver = { ReinsTarget(host = "~worker", agentId = "claude-code", model = "default") },
            keyGenerator = { sid.key },
            terminalWaitMs = 200L,
        )
        var caughtCancel = false
        val job = launch {
            try {
                reinsClient.complete("claude-code/default", null, "long task", timeoutMs = 30_000L)
            } catch (c: CancellationException) {
                caughtCancel = true
                throw c
            }
        }
        turnStarted.await()
        job.cancel()
        job.join()

        assertTrue(caughtCancel)
        assertTrue("poke:reins:reins-do:end-session" in transport.log)
        assertTrue("poke:reins:reins-do:forget-session" in transport.log)
        assertTrue(transport.deleted)
    }

    @Test
    fun `rejects unsupported image MIME types clearly instead of silently dropping`() = runTest {
        var opened = false
        val reinsClient = ReinsInferenceClient(
            ourShip = { "~zod" },
            channelFactory = ReinsChannelFactory {
                opened = true
                FakeTransport()
            },
            targetResolver = { ReinsTarget(host = "~zod", agentId = "claude-code", model = "default") },
        )
        val err = assertFailsWith<IllegalArgumentException> {
            reinsClient.runAgentTurn(
                modelId = "claude-code/default",
                system = "",
                messages = listOf(
                    AgentMessage.User("look", images = listOf(AgentImage("image/heic", byteArrayOf(1, 2)))),
                ),
                tools = emptyList(),
            )
        }
        assertTrue("image/heic" in err.message!!)
        assertFalse(opened, "channel must not even be opened for unsupported image MIME")
    }

    @Test
    fun `failed Reins session with no output surfaces clear error and cleans up channel`() = runTest {
        val sid = ReinsSid("~zod", "0v3.eeeee.fffff")
        val transport = FakeTransport { _, _, payload, emit ->
            if (payload["command"]!!.jsonObject["action"]!!.jsonPrimitive.content == "send-turn") {
                emit(updateFact(sid, 1, statusEvent("failed", "quota exceeded")))
            }
        }
        val reinsClient = ReinsInferenceClient(
            ourShip = { "~zod" },
            channelFactory = ReinsChannelFactory { transport },
            targetResolver = { ReinsTarget(host = "~zod", agentId = "claude-code", model = "default") },
            keyGenerator = { sid.key },
        )
        val err = assertFailsWith<IllegalStateException> {
            reinsClient.complete("claude-code/default", null, "hello")
        }
        assertTrue(err.message!!.contains("quota exceeded"))
        assertTrue("poke:reins:reins-do:forget-session" in transport.log)
        assertTrue(transport.deleted)
    }

    @Test
    fun `long turn batches Eyre acks instead of acking every fact`() = runTest {
        val sid = ReinsSid("~zod", "0v9.bbbbb.ccccc")
        val transport = FakeTransport { _, _, payload, emit ->
            if (payload["command"]!!.jsonObject["action"]!!.jsonPrimitive.content == "send-turn") {
                for (i in 1L..25L) {
                    emit(updateFact(sid, i, outputEvent("""{"text":"chunk $i"}""")))
                }
                emit(updateFact(sid, 26, statusEvent("done")))
            }
        }
        val reinsClient = ReinsInferenceClient(
            ourShip = { "~zod" },
            channelFactory = ReinsChannelFactory { transport },
            targetResolver = { ReinsTarget(host = "~zod", agentId = "claude-code", model = "default") },
            keyGenerator = { sid.key },
        )
        val res = reinsClient.complete("claude-code/default", null, "stream lots")
        assertTrue("chunk 25" in res.text)
        // 26 facts -> ACK_EVERY = 20 -> at most 1 batched ack (NOT 26!).
        assertTrue(transport.ackedIds.size <= 2, "expected batched acks, got ${transport.ackedIds}")
    }

    @Test
    fun `wedged channel delete is bounded by deleteTimeoutMs so teardown does not hang`() = runTest {
        val sid = ReinsSid("~zod", "0va.12345.67890")
        val stuckDelete = CompletableDeferred<Unit>()
        val transport = FakeTransport(
            onDelete = { stuckDelete.await() },
            onPoke = { _, _, payload, emit ->
                if (payload["command"]!!.jsonObject["action"]!!.jsonPrimitive.content == "send-turn") {
                    emit(updateFact(sid, 1, outputEvent("""{"text":"Done!"}""")))
                    emit(updateFact(sid, 2, statusEvent("done")))
                }
            },
        )
        val reinsClient = ReinsInferenceClient(
            ourShip = { "~zod" },
            channelFactory = ReinsChannelFactory { transport },
            targetResolver = { ReinsTarget(host = "~zod", agentId = "claude-code", model = "default") },
            keyGenerator = { sid.key },
            deleteTimeoutMs = 100L,
        )
        val res = reinsClient.complete("claude-code/default", null, "hi")
        assertEquals("Done!", res.text)
        assertTrue("delete" in transport.log)
        assertFalse(transport.deleted, "wedged delete timed out cleanly instead of hanging")
    }
}
