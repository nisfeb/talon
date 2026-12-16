package io.nisfeb.talon.ai

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Armillary is the only cloud AI (docs/superpowers/specs/2026-10-16-armillary-only-design.md):
 * every feature runs on the vendor's model, whatever the profile kept
 * from before; triage stays on this device; with no Armillary row
 * nothing runs, and an old key does not stand in.
 */
class ArmillaryOnlyTest {
    private val device = AiProvider(DEVICE_PROVIDER, ProviderKind.ThisDevice, "On this device")
    private val own = AiProvider("or", ProviderKind.OpenRouter, "OpenRouter", apiKey = "sk-own")
    private val server = AiProvider("lm", ProviderKind.OpenAiCompatible, "LM Studio", baseUrl = "http://127.0.0.1:1234/v1")
    private val row = armillaryRow(suggested = mapOf("default" to "d/1", "catch_up" to "c/1", "assistant" to "a/1"))

    /** A profile from before: own providers, an own default, and own picks on every feature. */
    private val before = AiProfile(
        providers = listOf(own, server, device, row),
        defaultModel = ModelRef("or", "own/default"),
        defaultOwn = true,
        features = mapOf(
            AiFeature.CatchUp to FeatureSetting(true, ModelRef("lm", "qwen"), own = true),
            AiFeature.Assistant to FeatureSetting(true, ModelRef("or", "own/a"), own = true),
            AiFeature.OrreryTriage to FeatureSetting(true, ModelRef("or", "own/t"), own = true),
        ),
    )

    @Test
    fun `every feature runs on the vendor's model, whatever was picked before`() {
        assertEquals(Resolved(row, "c/1"), before.resolve(AiFeature.CatchUp))
        assertEquals(Resolved(row, "a/1"), before.resolve(AiFeature.Assistant))
        assertEquals(Resolved(row, "a/1"), before.resolve(AiFeature.Dictation), "the assistant's, where the vendor names none")
        assertEquals(Resolved(row, "d/1"), before.resolve(AiFeature.OrreryGenerator), "the vendor's default for a feature it does not name")
        listOf(AiFeature.CatchUp, AiFeature.Assistant, AiFeature.Dictation).forEach {
            assertTrue(before.followsVendor(it))
            assertTrue(before.vendorZdr(it))
        }
    }

    @Test
    fun `a vendor that names nothing runs the row's first chat model`() {
        val bare = row.copy(suggested = emptyMap(), models = listOf(ModelInfo("embed/x"), ModelInfo("chat/1")))
        val p = before.copy(providers = listOf(device, bare))
        assertEquals(Resolved(bare, "chat/1"), p.resolve(AiFeature.CatchUp))
    }

    @Test
    fun `triage stays on this device, keeping the device model it was given`() {
        val r = before.resolve(AiFeature.OrreryTriage)!!
        assertEquals(ProviderKind.ThisDevice, r.provider.kind)
        assertFalse(before.followsVendor(AiFeature.OrreryTriage))
        val named = before.copy(features = before.features + (AiFeature.OrreryTriage to FeatureSetting(true, ModelRef(DEVICE_PROVIDER, "gemma-3n"))))
        assertEquals("gemma-3n", named.resolve(AiFeature.OrreryTriage)!!.model)
        assertEquals(ProviderKind.ThisDevice, AiProfile().resolve(AiFeature.OrreryTriage)!!.provider.kind, "even with no device row")
    }

    @Test
    fun `with no Armillary row nothing runs, and an old key does not stand in`() {
        val p = before.copy(providers = listOf(own, server, device))
        assertNull(p.resolve(AiFeature.CatchUp))
        assertNull(p.resolve(AiFeature.Assistant))
        assertFalse(p.vendorZdr(AiFeature.CatchUp), "nothing runs, so nothing asks")
        assertFalse(before.vendorZdr(AiFeature.OrreryTriage), "triage is this device's, never a call out")
        val c = AiSettings.Config(provider = AiSettings.Provider.OpenRouter, apiKey = "sk-own", model = "own/default", savedProfile = p)
        assertFalse(c.hasModelFor(AiFeature.CatchUp))
        assertEquals("", c.forFeature(AiFeature.CatchUp).apiKey, "the old key is never sent")
        // An install that never saved a profile: its old key makes no provider.
        val old = AiSettings.Config(provider = AiSettings.Provider.OpenAi, apiKey = "sk-old", model = "gpt-4o", sttApiKey = "sk-whisper", privateBaseUrl = "http://127.0.0.1:1234/v1")
        assertEquals(listOf(ProviderKind.ThisDevice), old.profile().providers.map { it.kind })
        assertFalse(old.hasModelFor(AiFeature.Assistant))
    }

    @Test
    fun `a feature's client gets the row's base, key and the vendor's model, under ZDR`() {
        val c = AiSettings.Config(provider = AiSettings.Provider.Anthropic, apiKey = "sk-old", model = "claude", savedProfile = before)
        val f = c.forFeature(AiFeature.Assistant)
        assertEquals(listOf<Any?>(AiSettings.Provider.Custom, "sk-or-lease", "a/1", "https://openrouter.ai/api/v1", true, true),
            listOf(f.provider, f.apiKey, f.model, f.baseUrl, f.usageInclude, f.zdrOnly))
        assertEquals("Armillary has no key.", AiSettings.Config(provider = AiSettings.Provider.Custom, apiKey = "", model = null,
            savedProfile = before.copy(providers = listOf(device, row.copy(apiKey = "")))).modelProblem(AiFeature.CatchUp))
    }

    @Test
    fun `the reset runs once, own providers and keys go, and every paid feature is on`() {
        val off = before.copy(
            features = before.features + mapOf(
                AiFeature.CatchUp to FeatureSetting(false, ModelRef("lm", "qwen"), own = true),
                AiFeature.Assistant to FeatureSetting(false),
                AiFeature.OrreryTriage to FeatureSetting(true, ModelRef(DEVICE_PROVIDER, "gemma-3n")),
            ),
            jev = true,
            orrery = true,
        )
        val old = AiSettings.Config(
            provider = AiSettings.Provider.OpenRouter, apiKey = "sk-own", model = "own/default", sttApiKey = "sk-whisper", braveApiKey = "brave",
            privateApiKey = "sk-p", privateBaseUrl = "http://127.0.0.1:1234/v1", catchMeUpEnabled = false, agentEnabled = false, askUrbitEnabled = false,
            assistantPrompt = "Be brief.", savedProfile = off,
        )
        val now = old.armillaryOnly()
        val p = now.savedProfile!!
        assertEquals(listOf(ProviderKind.ThisDevice, ProviderKind.Armillary), p.providers.map { it.kind })
        assertTrue(PAID_FEATURES.all { p.isOn(it) }, p.features.toString())
        assertTrue(p.features.values.none { it.own } && p.defaultModel == null)
        assertEquals(listOf("", "", "", ""), listOf(now.apiKey, now.sttApiKey, now.braveApiKey, now.privateApiKey))
        assertTrue(now.catchMeUpEnabled && now.assistantOn())
        assertEquals("Be brief.", now.assistantPrompt, "the owner's instructions stay")
        assertEquals(FeatureSetting(true, ModelRef(DEVICE_PROVIDER, "gemma-3n")), p.features[AiFeature.OrreryTriage], "triage keeps its device model and switch")
        assertEquals(true, p.jev)
        assertEquals(true, p.orrery)
        assertTrue(p.armillaryOnly && p.ownKeysDropped)
        // Once only: an owner's off after it is theirs.
        val turnedOff = now.copy(savedProfile = p.copy(features = p.features + (AiFeature.CatchUp to FeatureSetting(false))))
        assertEquals(turnedOff, turnedOff.armillaryOnly())
    }

    @Test
    fun `a fresh install has everything on and nothing to say about keys`() {
        val fresh = AiSettings.Config(provider = AiSettings.Provider.Anthropic, apiKey = "", model = null).armillaryOnly()
        val p = fresh.savedProfile!!
        assertTrue(PAID_FEATURES.all { p.isOn(it) } && fresh.assistantOn())
        assertFalse(p.ownKeysDropped)
        assertEquals(listOf(ProviderKind.ThisDevice), p.providers.map { it.kind })
        assertNull(p.resolve(AiFeature.CatchUp), "and nothing runs until there is an Armillary row")
    }

    @Test
    fun `legacy persisted config and profile with removed Reins entries decode cleanly back to Armillary`() {
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true; encodeDefaults = false }
        val legacyProfileJson = """
            {
              "providers": [
                {"id": "device", "kind": "ThisDevice", "label": "On this device"},
                {"id": "armillary", "kind": "Armillary", "label": "Armillary", "baseUrl": "https://openrouter.ai/api/v1", "apiKey": "sk-arm", "suggested": {"assistant": "anthropic/claude-sonnet-4"}},
                {"id": "reins", "kind": "Reins", "label": "Reins", "baseUrl": "https://ship.test", "models": [{"id": "claude-code/sonnet", "name": "Sonnet"}]}
              ],
              "defaultModel": {"provider": "reins", "model": "claude-code/sonnet"},
              "features": {
                "Assistant": {"on": true, "model": {"provider": "reins", "model": "claude-code/sonnet"}},
                "CatchUp": {"on": true}
              },
              "jev": true,
              "orrery": true,
              "armillaryOnly": true
            }
        """.trimIndent()
        val (profile, profileScrubbed) = decodeAiProfileCompat(json, legacyProfileJson)
        assertTrue(profileScrubbed)
        assertEquals(listOf(ProviderKind.ThisDevice, ProviderKind.Armillary), profile.providers.map { it.kind })
        assertNull(profile.defaultModel)
        assertNull(profile.features[AiFeature.Assistant]?.model)
        assertEquals(true, profile.orrery)
        assertEquals(true, profile.jev)
        assertEquals(ProviderKind.Armillary, profile.resolve(AiFeature.Assistant)?.provider?.kind)
        assertEquals("anthropic/claude-sonnet-4", profile.resolve(AiFeature.Assistant)?.model)

        // Round-trip: re-encoding the scrubbed profile decodes cleanly with scrubbed = false.
        val reEncodedProfile = json.encodeToString(AiProfile.serializer(), profile)
        val (roundTripProfile, roundTripProfileScrubbed) = decodeAiProfileCompat(json, reEncodedProfile)
        assertFalse(roundTripProfileScrubbed)
        assertEquals(profile, roundTripProfile)

        val legacyConfigJson = """
            {
              "provider": "Reins",
              "apiKey": "",
              "model": null,
              "assistantPrompt": "Keep it brief.",
              "deviceId": "dev-123",
              "savedProfile": $legacyProfileJson
            }
        """.trimIndent()
        val (cfg, scrubbed) = decodeAiConfigCompat(json, legacyConfigJson)
        assertTrue(scrubbed)
        assertEquals(AiSettings.Provider.Anthropic, cfg.provider)
        assertEquals("Keep it brief.", cfg.assistantPrompt)
        assertEquals("dev-123", cfg.deviceId)
        assertEquals(listOf(ProviderKind.ThisDevice, ProviderKind.Armillary), cfg.savedProfile?.providers?.map { it.kind })
        assertEquals("anthropic/claude-sonnet-4", cfg.forFeature(AiFeature.Assistant).model)

        // Round-trip: re-encoding the scrubbed config decodes cleanly with scrubbed = false.
        val reEncodedConfig = json.encodeToString(AiSettings.Config.serializer(), cfg)
        val (roundTripCfg, roundTripScrubbed) = decodeAiConfigCompat(json, reEncodedConfig)
        assertFalse(roundTripScrubbed)
        assertEquals(cfg, roundTripCfg)
    }

    @Test
    fun `compat decoder rethrows non-Reins serialization errors and corrupt JSON`() {
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true; encodeDefaults = false }
        val unknownKindProfile = """{"providers":[{"id":"x","kind":"FutureBackend","label":"Future"}]}"""
        val unknownKindConfig = """{"provider":"FutureBackend","apiKey":"","model":null}"""
        val unknownNestedConfig = """{"provider":"Custom","apiKey":"","model":null,"savedProfile":$unknownKindProfile}"""

        for (badProfile in listOf(unknownKindProfile, "[", "123", """{"providers":""" )) {
            val err = runCatching { decodeAiProfileCompat(json, badProfile) }.exceptionOrNull()
            assertTrue(err is kotlinx.serialization.SerializationException, "expected SerializationException for $badProfile, got $err")
        }
        for (badConfig in listOf(unknownKindConfig, unknownNestedConfig, "[", "123", """{"provider":""" )) {
            val err = runCatching { decodeAiConfigCompat(json, badConfig) }.exceptionOrNull()
            assertTrue(err is kotlinx.serialization.SerializationException, "expected SerializationException for $badConfig, got $err")
        }
    }

    @Test
    fun `effectiveModelOverride accepts active models and drops stale or empty-list ids`() {
        val models = listOf(
            ModelInfo("anthropic/claude-sonnet-4", "Claude Sonnet 4"),
            ModelInfo("openai/gpt-5", "GPT-5"),
        )
        assertNull(io.nisfeb.talon.ui.screens.effectiveModelOverride("", models))
        assertNull(io.nisfeb.talon.ui.screens.effectiveModelOverride("   ", models))
        assertEquals("openai/gpt-5", io.nisfeb.talon.ui.screens.effectiveModelOverride("openai/gpt-5", models))
        assertEquals("openai/gpt-5", io.nisfeb.talon.ui.screens.effectiveModelOverride("  openai/gpt-5  ", models))
        assertNull(io.nisfeb.talon.ui.screens.effectiveModelOverride("claude-code/sonnet", models), "stale Reins id dropped")
        assertNull(io.nisfeb.talon.ui.screens.effectiveModelOverride("openai/gpt-5", emptyList()), "empty list never forwards stale id")
    }
}
