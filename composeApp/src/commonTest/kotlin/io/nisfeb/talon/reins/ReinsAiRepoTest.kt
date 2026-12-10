package io.nisfeb.talon.reins

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.nisfeb.talon.ai.ARMILLARY_PROVIDER
import io.nisfeb.talon.ai.AiFeature
import io.nisfeb.talon.ai.AiProfile
import io.nisfeb.talon.ai.AiProvider
import io.nisfeb.talon.ai.AiSettings
import io.nisfeb.talon.ai.AiSettingsRepository
import io.nisfeb.talon.ai.DEVICE_PROVIDER
import io.nisfeb.talon.ai.FeatureSetting
import io.nisfeb.talon.ai.ModelInfo
import io.nisfeb.talon.ai.ModelRef
import io.nisfeb.talon.ai.ProviderKind
import io.nisfeb.talon.ai.REINS_PROVIDER
import io.nisfeb.talon.ai.Resolved
import io.nisfeb.talon.ai.armillaryOnly
import io.nisfeb.talon.ai.forFeature
import io.nisfeb.talon.ai.hasModelFor
import io.nisfeb.talon.ai.keepingLocal
import io.nisfeb.talon.ai.modelProblem
import io.nisfeb.talon.ai.profile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReinsAiRepoTest {

    private val jsonHeaders = headersOf("Content-Type", "application/json")

    private fun mockHttp(reply: (String) -> Pair<HttpStatusCode, String>): HttpClient =
        HttpClient(MockEngine { req ->
            val (status, body) = reply(req.url.encodedPath)
            respond(body, status, jsonHeaders)
        })

    private class FakeAiSettings(initial: AiSettings.Config) : AiSettingsRepository {
        private val _state = MutableStateFlow(initial)
        override val state: StateFlow<AiSettings.Config> = _state.asStateFlow()
        override var onStateChange: ((AiSettings.Config, Boolean) -> Unit)? = null
        override fun update(provider: AiSettings.Provider, apiKey: String, model: String?, baseUrl: String?) = Unit
        override fun setPrivateModel(baseUrl: String?, model: String?, apiKey: String) = Unit
        override fun setProfile(profile: AiProfile) {
            _state.value = _state.value.copy(savedProfile = profile)
        }
        override fun setFeature(feature: AiSettings.Feature, enabled: Boolean) = Unit
        override fun setPrompt(kind: AiSettings.PromptKind, value: String) = Unit
        override fun applyRemote(config: AiSettings.Config) {
            _state.value = config
        }
        override fun clear() = Unit
    }

    // ── Discovery: PRESENT / ABSENT / UNKNOWN ──────────────────────

    @Test
    fun `discovers PRESENT reins, merges local and remote inventories, and parses advertised models`() = runTest {
        val dispatchJson = """
            {
              "projects": [],
              "machines": [
                {"ship": "~worker-one", "path": "", "branch": "", "dirty": false, "ahead": 0, "behind": 0, "reasons": []},
                {"ship": "~zod", "path": "", "branch": "", "dirty": false, "ahead": 0, "behind": 0, "reasons": []}
              ],
              "accounts": [
                {"account": "limited-acct", "worst": 100, "limited": true, "reasons": ["rate limit"]},
                {"account": "work", "worst": 12, "limited": false, "reasons": []}
              ],
              "hermes": [{"ship": "~worker-one", "todayCents": 50, "capCents": 500, "remainingCents": 450}],
              "defaults": {"": {"host": "~worker-one", "agent": "claude-code", "account": "work", "model": "claude-sonnet-5-5", "mode": "auto"}}
            }
        """.trimIndent()
        val workerInv = """
            {
              "harness": "up",
              "agents": [
                {
                  "id": "claude-code",
                  "type": "claude-code",
                  "name": "Claude Code",
                  "meta": "{\"accounts\":[\"work\"],\"models\":[{\"id\":\"default\",\"label\":\"Default (latest)\"},{\"id\":\"claude-sonnet-5-5\",\"label\":\"Sonnet 5.5\"},{\"id\":\"claude-opus-5-5\",\"label\":\"Opus 5.5\"}]}"
                },
                {
                  "id": "antigravity",
                  "type": "antigravity",
                  "name": "Antigravity (Gemini)",
                  "meta": "{}"
                },
                {
                  "id": "new-project",
                  "type": "new-project",
                  "name": "New Project",
                  "meta": "{}"
                }
              ]
            }
        """.trimIndent()
        val localInv = """{"harness":"down","agents":[]}"""

        val seenPaths = mutableListOf<String>()
        val http = mockHttp { path ->
            seenPaths += path
            when (path) {
                "/~/scry/reins/dispatch.json" -> HttpStatusCode.OK to dispatchJson
                "/~/scry/reins/inventory.json" -> HttpStatusCode.OK to localInv
                "/~/scry/reins/inventory/~worker-one.json" -> HttpStatusCode.OK to workerInv
                else -> HttpStatusCode.NotFound to ""
            }
        }
        val ai = FakeAiSettings(
            AiSettings.Config(
                provider = AiSettings.Provider.Custom,
                apiKey = "",
                model = null,
                savedProfile = AiProfile(
                    providers = listOf(AiProvider(REINS_PROVIDER, ProviderKind.Reins, "Reins")),
                    defaultModel = ModelRef(REINS_PROVIDER, "claude-code/default"),
                ),
            ),
        )
        val repo = ReinsAiRepo(http, backgroundScope, ai)
        repo.attach("https://zod.example", "~zod")
        val res = repo.refresh()

        assertTrue(res.isSuccess)
        assertEquals(ReinsAvailability.PRESENT, repo.availability.value)
        assertEquals(1, repo.onlineHostCount())

        val ids = repo.models.value.map { it.id }
        assertTrue("claude-code/default" in ids)
        assertTrue("claude-code/claude-sonnet-5-5" in ids)
        assertTrue("claude-code/claude-opus-5-5" in ids)
        assertTrue("antigravity/gemini-4-neon-high" in ids)
        assertTrue("hermes/default" in ids)
        assertFalse(ids.any { it.startsWith("new-project/") }, "pseudo-agents must be filtered out")

        // Published onto the enabled Reins row in AiSettings.
        val published = ai.state.value.profile().reins()
        assertEquals(repo.models.value, published?.models)
        assertEquals("https://zod.example", published?.baseUrl)

        // Target resolution picks online host advertising agentId and non-limited account.
        val claudeTarget = repo.resolveTarget("claude-code/claude-sonnet-5-5")
        assertEquals("~worker-one", claudeTarget.host)
        assertEquals("claude-code", claudeTarget.agentId)
        assertEquals("claude-sonnet-5-5", claudeTarget.model)
        assertEquals("work", claudeTarget.account)

        val agTarget = repo.resolveTarget("antigravity/gemini-4-neon-high")
        assertEquals("~worker-one", agTarget.host)
        assertEquals("antigravity", agTarget.agentId)
        assertEquals("gemini-4-neon-high", agTarget.model)
        assertNull(agTarget.account)

        repo.detach()
    }

    @Test
    fun `falls back to built-in Claude models when older harness omits meta models`() {
        val inv = ReinsInventory(
            harness = "up",
            agents = listOf(ReinsAgentDesc("claude-code", "claude-code", "Claude Code", "{}")),
        )
        val models = discoverReinsModels(mapOf("~zod" to inv))
        assertEquals(REINS_BUILTIN_CLAUDE_MODELS.size, models.size)
        assertEquals("claude-code/default", models.first().id)
        assertEquals("Claude Code · Default (latest)", models.first().name)
    }

    @Test
    fun `404 on dispatch marks ABSENT and clears stale Reins provider row`() = runTest {
        val http = mockHttp { HttpStatusCode.NotFound to "" }
        val armillary = AiProvider(
            id = ARMILLARY_PROVIDER,
            kind = ProviderKind.Armillary,
            label = "Armillary",
            baseUrl = "https://openrouter.ai/api/v1",
            apiKey = "sk-arm",
            suggested = mapOf("default" to "a/1"),
        )
        val ai = FakeAiSettings(
            AiSettings.Config(
                provider = AiSettings.Provider.Custom,
                apiKey = "",
                model = null,
                savedProfile = AiProfile(
                    providers = listOf(armillary, AiProvider(REINS_PROVIDER, ProviderKind.Reins, "Reins")),
                    defaultModel = ModelRef(REINS_PROVIDER, "claude-code/default"),
                ),
            ),
        )
        val repo = ReinsAiRepo(http, backgroundScope, ai)
        repo.attach("https://zod.example", "~zod")
        val res = repo.refresh()

        assertTrue(res.isSuccess)
        assertEquals(ReinsAvailability.ABSENT, repo.availability.value)
        assertTrue(repo.models.value.isEmpty())
        assertNull(ai.state.value.profile().reins(), "stale Reins row is removed on confirmed ABSENT")
        assertFalse(ai.state.value.profile().usingReins())
        assertEquals(Resolved(armillary, "a/1"), ai.state.value.profile().resolve(AiFeature.Assistant))

        repo.detach()
    }

    @Test
    fun `502 on dispatch keeps UNKNOWN and preserves existing Reins provider row`() = runTest {
        val http = mockHttp { HttpStatusCode.BadGateway to "bad gateway" }
        val reinsRow = AiProvider(
            id = REINS_PROVIDER,
            kind = ProviderKind.Reins,
            label = "Reins",
            models = listOf(ModelInfo("claude-code/default", "Claude Code · Default")),
        )
        val ai = FakeAiSettings(
            AiSettings.Config(
                provider = AiSettings.Provider.Custom,
                apiKey = "",
                model = null,
                savedProfile = AiProfile(
                    providers = listOf(reinsRow),
                    defaultModel = ModelRef(REINS_PROVIDER, "claude-code/default"),
                ),
            ),
        )
        val repo = ReinsAiRepo(http, backgroundScope, ai)
        repo.attach("https://zod.example", "~zod")
        val res = repo.refresh()

        assertTrue(res.isFailure)
        assertEquals(ReinsAvailability.UNKNOWN, repo.availability.value)
        assertEquals(reinsRow, ai.state.value.profile().reins(), "transient failure must not drop Reins row")
        repo.detach()
    }

    // ── AiProfile provider switching & zero regressions ────────────

    @Test
    fun `AiProfile keeps Armillary default until Reins is selected, and routes cleanly when chosen`() {
        val device = AiProvider(DEVICE_PROVIDER, ProviderKind.ThisDevice, "On this device")
        val armillary = AiProvider(
            id = ARMILLARY_PROVIDER,
            kind = ProviderKind.Armillary,
            label = "Armillary",
            baseUrl = "https://openrouter.ai/api/v1",
            apiKey = "sk-arm",
            suggested = mapOf("default" to "arm/def", "assistant" to "arm/asst", "catch_up" to "arm/catch"),
            models = listOf(ModelInfo("arm/asst"), ModelInfo("arm/catch")),
        )
        val reins = AiProvider(
            id = REINS_PROVIDER,
            kind = ProviderKind.Reins,
            label = "Reins",
            baseUrl = "https://zod.example",
            models = listOf(
                ModelInfo("claude-code/default", "Claude Code · Default (latest)"),
                ModelInfo("claude-code/claude-sonnet-5-5", "Claude Code · Sonnet 5.5"),
            ),
        )

        // 1. Both providers present, defaultModel unset -> Armillary stays default.
        val armillaryDefault = AiProfile(providers = listOf(device, armillary, reins))
        assertFalse(armillaryDefault.usingReins())
        assertEquals(Resolved(armillary, "arm/asst"), armillaryDefault.resolve(AiFeature.Assistant))
        assertEquals(Resolved(armillary, "arm/catch"), armillaryDefault.resolve(AiFeature.CatchUp))
        assertTrue(armillaryDefault.followsVendor(AiFeature.Assistant))

        // 2. Switch to Reins -> Assistant, CatchUp, Dictation route to Reins; Transcription stays on Armillary; Triage stays on ThisDevice.
        val usingReins = armillaryDefault.copy(defaultModel = ModelRef(REINS_PROVIDER, "claude-code/claude-sonnet-5-5"))
        assertTrue(usingReins.usingReins())
        assertEquals(Resolved(reins, "claude-code/claude-sonnet-5-5"), usingReins.resolve(AiFeature.Assistant))
        assertEquals(Resolved(reins, "claude-code/claude-sonnet-5-5"), usingReins.resolve(AiFeature.CatchUp))
        assertEquals(Resolved(reins, "claude-code/claude-sonnet-5-5"), usingReins.resolve(AiFeature.Dictation))
        assertEquals(Resolved(armillary, "arm/def"), usingReins.resolve(AiFeature.Transcription))
        assertEquals(ProviderKind.ThisDevice, usingReins.resolve(AiFeature.OrreryTriage)?.provider?.kind)
        assertFalse(usingReins.followsVendor(AiFeature.Assistant))
        assertFalse(usingReins.vendorZdr(AiFeature.Assistant))

        val cfg = AiSettings.Config(
            provider = AiSettings.Provider.Custom,
            apiKey = "",
            model = null,
            savedProfile = usingReins,
        )
        assertTrue(cfg.hasModelFor(AiFeature.Assistant))
        assertNull(cfg.modelProblem(AiFeature.Assistant))
        val featureCfg = cfg.forFeature(AiFeature.Assistant)
        assertEquals(AiSettings.Provider.Reins, featureCfg.provider)
        assertEquals("claude-code/claude-sonnet-5-5", featureCfg.model)
        assertEquals("", featureCfg.apiKey)
        assertFalse(featureCfg.zdrOnly)
        assertEquals(ReinsInferenceClient.REINS_WAIT_MS, featureCfg.upstreamTimeoutMs)

        // 3. Reins works standalone WITHOUT any Armillary row or API key.
        val reinsOnly = AiProfile(
            providers = listOf(device, reins),
            defaultModel = ModelRef(REINS_PROVIDER, ""),
        )
        assertEquals(Resolved(reins, "claude-code/default"), reinsOnly.resolve(AiFeature.Assistant))
        val reinsOnlyCfg = AiSettings.Config(provider = AiSettings.Provider.Anthropic, apiKey = "", model = null, savedProfile = reinsOnly)
        assertTrue(reinsOnlyCfg.hasModelFor(AiFeature.Assistant))
        assertEquals(AiSettings.Provider.Reins, reinsOnlyCfg.forFeature(AiFeature.Assistant).provider)
        assertEquals("claude-code/default", reinsOnlyCfg.forFeature(AiFeature.Assistant).model)

        // 4. Empty Reins models reports clear problem.
        val emptyReinsCfg = AiSettings.Config(
            provider = AiSettings.Provider.Reins,
            apiKey = "",
            model = null,
            savedProfile = AiProfile(
                providers = listOf(device, reins.copy(models = emptyList())),
                defaultModel = ModelRef(REINS_PROVIDER, ""),
            ),
        )
        assertEquals("Reins has no model chosen.", emptyReinsCfg.modelProblem(AiFeature.Assistant))
        assertFalse(emptyReinsCfg.hasModelFor(AiFeature.Assistant))

        // 5. armillaryOnly() and keepingLocal() preserve ship-local Reins row and defaultModel.
        val afterReset = cfg.copy(
            savedProfile = usingReins.copy(
                features = mapOf(AiFeature.Assistant to FeatureSetting(on = true)),
                armillaryOnly = false,
            ),
        ).armillaryOnly()
        assertTrue(afterReset.profile().usingReins())
        assertEquals(ModelRef(REINS_PROVIDER, "claude-code/claude-sonnet-5-5"), afterReset.profile().defaultModel)

        val synced = AiProfile(providers = listOf(device)).keepingLocal(usingReins)
        assertTrue(synced.usingReins())
        assertEquals(reins, synced.reins())
    }
}
