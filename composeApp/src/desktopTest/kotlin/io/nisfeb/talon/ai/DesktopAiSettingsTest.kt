package io.nisfeb.talon.ai

import io.nisfeb.talon.util.AppDirs
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * The desktop AI settings file, which holds the user's API keys in the
 * clear: what survives a relaunch, and what a bad file costs. The test
 * JVM's config dir is the build's own test-home, never the real one.
 */
class DesktopAiSettingsTest {
    private val file = File(AppDirs.userData, "ai_settings.json")
    private val bak = File(AppDirs.userData, "ai_settings.json.bak")

    @BeforeTest
    @AfterTest
    fun clean() {
        file.delete()
        bak.delete()
    }

    @Test
    fun `a fresh install writes its device id at once, and a relaunch keeps it`() {
        val first = DesktopAiSettings().state.value.deviceId
        assertTrue(first.isNotBlank() && file.exists(), "written before any setting is saved")
        assertEquals(first, DesktopAiSettings().state.value.deviceId)
    }

    @Test
    fun `a provider and key survive a relaunch, and each change is announced`() {
        val seen = mutableListOf<Boolean>()
        DesktopAiSettings().apply {
            onStateChange = { _, off -> seen += off }
            update(AiSettings.Provider.OpenAi, "sk-test", "gpt-x", null)
            setFeature(AiSettings.Feature.Agent, true)
        }
        val back = DesktopAiSettings().state.value
        assertEquals(AiSettings.Provider.OpenAi to "sk-test", back.provider to back.apiKey)
        assertTrue(back.agentEnabled && back.askUrbitEnabled, "the legacy flag follows the assistant")
        assertEquals(listOf(false, false), seen)
    }

    @Test
    fun `an unreadable file is kept as a backup, key and all, and defaults written`() {
        file.parentFile.mkdirs()
        file.writeText("""{"provider":"OpenAi","apiKey":"sk-precious" GARBAGE""")
        val cfg = DesktopAiSettings().state.value
        assertEquals("", cfg.apiKey)
        assertTrue("sk-precious" in bak.readText(), "the key is not destroyed")
        assertTrue(file.exists() && "sk-precious" !in file.readText())
    }

    @Test
    fun `the old per-feature switches, all off, keep smart features off`() {
        file.parentFile.mkdirs()
        file.writeText(
            """{"provider":"Anthropic","apiKey":"","model":null,"deviceId":"d1","semanticSearchEnabled":false,""" +
                """"topicClustersEnabled":false,"importantMessagesEnabled":false,"entityActionsEnabled":false}""",
        )
        assertFalse(DesktopAiSettings().state.value.smartFeaturesEnabled)
        assertFalse(DesktopAiSettings().state.value.smartFeaturesEnabled, "and it was written back")
    }

    @Test
    fun `a file from before device ids gets one, and keeps it`() {
        file.parentFile.mkdirs()
        file.writeText("""{"provider":"Anthropic","apiKey":"sk-a","model":null}""")
        val id = DesktopAiSettings().state.value.deviceId
        assertTrue(id.isNotBlank())
        assertEquals(id, DesktopAiSettings().state.value.deviceId)
    }

    @Test
    fun `a file from before Armillary-only is reset once and written, and an off after it stays`() {
        file.parentFile.mkdirs()
        file.writeText("""{"provider":"Anthropic","apiKey":"sk-a","model":null,"deviceId":"d1","catchMeUpEnabled":false,"agentEnabled":false}""")
        val first = DesktopAiSettings().state.value
        assertEquals("", first.apiKey, "the own key is dropped")
        assertTrue(first.catchMeUpEnabled && first.assistantOn())
        assertTrue(first.savedProfile!!.armillaryOnly && first.savedProfile!!.ownKeysDropped)
        assertFalse("sk-a" in file.readText(), "and written, not only held")
        val s = DesktopAiSettings()
        s.setProfile(s.state.value.savedProfile!!.copy(features = s.state.value.savedProfile!!.features + (AiFeature.CatchUp to FeatureSetting(false))))
        assertFalse(DesktopAiSettings().state.value.savedProfile!!.isOn(AiFeature.CatchUp), "the reset does not run again")
    }

    @Test
    fun `settings from the ship never take away a key this device holds, and are not echoed back`() {
        val s = DesktopAiSettings()
        s.update(AiSettings.Provider.OpenAi, "sk-mine", null, null)
        var echoed = false
        s.onStateChange = { _, _ -> echoed = true }
        s.applyRemote(s.state.value.copy(apiKey = "", catchMeUpEnabled = false))
        val now = DesktopAiSettings().state.value
        assertEquals("sk-mine", now.apiKey)
        assertFalse(now.catchMeUpEnabled, "the rest of what arrived is taken")
        assertFalse(echoed)
    }

    @Test
    fun `clearing starts over with a new device`() {
        val s = DesktopAiSettings()
        val before = s.state.value.deviceId
        s.update(AiSettings.Provider.OpenAi, "sk-gone", null, null)
        s.clear()
        assertEquals("", DesktopAiSettings().state.value.apiKey)
        assertNotEquals(before, s.state.value.deviceId)
    }

    @Test
    fun `upgrading a 1_8_65 file with Reins strips Reins without backing up and keeps Armillary settings`() {
        file.parentFile.mkdirs()
        file.writeText(
            """
            {
              "provider": "Custom",
              "apiKey": "",
              "model": null,
              "smartFeaturesEnabled": true,
              "assistantPrompt": "Stay sharp.",
              "loopPrompt": "Check mail.",
              "deviceId": "dev-keep-me",
              "savedProfile": {
                "providers": [
                  {"id": "device", "kind": "ThisDevice", "label": "On this device"},
                  {"id": "armillary", "kind": "Armillary", "label": "Armillary", "baseUrl": "https://openrouter.ai/api/v1", "apiKey": "sk-arm-live", "suggested": {"assistant": "anthropic/claude-sonnet-4"}},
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
            }
            """.trimIndent(),
        )
        val cfg = DesktopAiSettings().state.value
        assertFalse(bak.exists(), "legacy Reins file must upgrade cleanly without creating .bak")
        assertEquals("dev-keep-me", cfg.deviceId)
        assertEquals("Stay sharp.", cfg.assistantPrompt)
        assertEquals("Check mail.", cfg.loopPrompt)
        assertEquals(true, cfg.savedProfile?.orrery)
        assertEquals(true, cfg.savedProfile?.jev)
        assertEquals(listOf(ProviderKind.ThisDevice, ProviderKind.Armillary), cfg.savedProfile?.providers?.map { it.kind })
        assertEquals("sk-arm-live", cfg.savedProfile?.armillary()?.apiKey)
        assertEquals("anthropic/claude-sonnet-4", cfg.forFeature(AiFeature.Assistant).model)

        val rewritten = file.readText()
        assertFalse("Reins" in rewritten, "rewritten file must drop Reins enum: $rewritten")
        assertFalse("\"reins\"" in rewritten, "rewritten file must drop reins refs: $rewritten")

        // Relaunching on the already-clean file must not rewrite it again.
        val sentinelTime = 1_700_000_000_000L
        assertTrue(file.setLastModified(sentinelTime))
        val relaunched = DesktopAiSettings().state.value
        assertEquals(sentinelTime, file.lastModified(), "clean file must not be rewritten on launch")
        assertEquals("sk-arm-live", relaunched.savedProfile?.armillary()?.apiKey)
    }

    @Test
    fun `non-object JSON still falls back to bak and defaults`() {
        file.parentFile.mkdirs()
        file.writeText("[1, 2, 3]")
        val cfg = DesktopAiSettings().state.value
        assertTrue(bak.exists(), "non-object JSON must be kept as .bak")
        assertEquals("[1, 2, 3]", bak.readText())
        assertTrue(cfg.deviceId.isNotBlank())
    }
}
