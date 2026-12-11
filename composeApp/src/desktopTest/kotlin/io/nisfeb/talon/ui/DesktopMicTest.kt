package io.nisfeb.talon.ui

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import io.nisfeb.talon.ui.screens.DesktopMicrophoneSection
import io.nisfeb.talon.ui.theme.TalonTheme
import java.lang.reflect.Proxy
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.LineUnavailableException
import javax.sound.sampled.TargetDataLine
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DesktopMicTest {

    @AfterTest
    fun resetPreferredDevice() {
        DesktopMic.preferredDevice = ""
    }

    private fun pcm16Le(vararg samples: Short): ByteArray {
        val out = ByteArray(samples.size * 2)
        for (i in samples.indices) {
            val v = samples[i].toInt()
            out[2 * i] = (v and 0xff).toByte()
            out[2 * i + 1] = ((v ushr 8) and 0xff).toByte()
        }
        return out
    }

    private fun stubTargetLine(tag: String): TargetDataLine =
        Proxy.newProxyInstance(
            TargetDataLine::class.java.classLoader,
            arrayOf(TargetDataLine::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "toString" -> "StubTargetDataLine($tag)"
                "hashCode" -> tag.hashCode()
                "equals" -> false
                "read" -> -1
                else -> null
            }
        } as TargetDataLine

    @Test
    fun `resamplePcm16LeTo16kMono passes 16k mono through and downsamples 48k stereo cleanly`() {
        // 16 kHz mono passthrough
        val mono16 = pcm16Le(16384, -16384, 0, 8192)
        val direct = resamplePcm16LeTo16kMono(mono16, mono16.size, srcRate = 16_000, channels = 1)
        assertEquals(4, direct.size)
        assertTrue(abs(direct[0] - 0.5f) < 0.001f)
        assertTrue(abs(direct[1] + 0.5f) < 0.001f)
        assertTrue(abs(direct[2]) < 0.001f)
        assertTrue(abs(direct[3] - 0.25f) < 0.001f)

        // 48 kHz stereo (30 frames = 60 samples -> 10 output samples at 16 kHz mono)
        // Left=+16384 (+0.5), Right=+8192 (+0.25) => averaged mono = +0.375
        val stereo48 = ShortArray(60) { idx -> if (idx % 2 == 0) 16384 else 8192 }
        val bytes48 = pcm16Le(*stereo48)
        val down = resamplePcm16LeTo16kMono(bytes48, bytes48.size, srcRate = 48_000, channels = 2)
        assertEquals(10, down.size)
        down.forEach { sample ->
            assertTrue(abs(sample - 0.375f) < 0.002f, "expected ~0.375, got $sample")
        }
    }

    @Test
    fun `resolveDesktopMicSelection picks preferred device when present`() {
        val fmt48 = AudioFormat(48_000f, 16, 1, true, false)
        val candidates = listOf(
            DesktopMicCandidate("Built-in Mic", DICTATION_AUDIO_FORMAT),
            DesktopMicCandidate("USB Headset", fmt48),
        )
        val resolved = resolveDesktopMicSelection("USB Headset", candidates, DICTATION_AUDIO_FORMAT)
        assertNotNull(resolved)
        assertEquals("USB Headset", resolved.mixerName)
        assertEquals(fmt48, resolved.format)
        assertFalse(resolved.fellBackToDefault)
    }

    @Test
    fun `resolveDesktopMicSelection falls back to system default when preferred device is unplugged`() {
        val candidates = listOf(
            DesktopMicCandidate("Built-in Mic", DICTATION_AUDIO_FORMAT),
        )
        val resolved = resolveDesktopMicSelection("Unplugged Yeti", candidates, DICTATION_AUDIO_FORMAT)
        assertNotNull(resolved)
        assertNull(resolved.mixerName)
        assertEquals(DICTATION_AUDIO_FORMAT, resolved.format)
        assertTrue(resolved.fellBackToDefault)
    }

    @Test
    fun `resolveDesktopMicSelection uses system default or first candidate when default probe unavailable`() {
        val fmt48 = AudioFormat(48_000f, 16, 1, true, false)
        val candidates = listOf(
            DesktopMicCandidate("Built-in Mic", fmt48),
        )
        val withDefault = resolveDesktopMicSelection("", candidates, DICTATION_AUDIO_FORMAT)
        assertNotNull(withDefault)
        assertNull(withDefault.mixerName)
        assertFalse(withDefault.fellBackToDefault)

        val withoutDefault = resolveDesktopMicSelection("", candidates, defaultFormat = null)
        assertNotNull(withoutDefault)
        assertEquals("Built-in Mic", withoutDefault.mixerName)
        assertEquals(fmt48, withoutDefault.format)
        assertFalse(withoutDefault.fellBackToDefault)
    }

    @Test
    fun `openDesktopMicLine routes through resolveDesktopMicSelection with consistent fallbacks`() {
        val usbLine = stubTargetLine("usb")
        val builtInLine = stubTargetLine("builtin")
        val defaultLine = stubTargetLine("default")
        val fmt48 = AudioFormat(48_000f, 16, 1, true, false)
        val candidates = listOf(
            DesktopMicCandidate("Built-in Mic", DICTATION_AUDIO_FORMAT),
            DesktopMicCandidate("USB Mic", fmt48),
        )

        // 1. Found preferred device -> opens named line with its resolved format.
        val (line1, format1) = openDesktopMicLine(
            preferredName = "USB Mic",
            candidates = candidates,
            defaultFormat = DICTATION_AUDIO_FORMAT,
            openNamed = { name, fmt ->
                assertEquals("USB Mic", name)
                assertEquals(fmt48, fmt)
                usbLine
            },
            openDefault = { error("default should not be called when named opens") },
        )
        assertEquals(usbLine.toString(), line1.toString())
        assertEquals(fmt48, format1)

        // 2. Unplugged device -> resolveDesktopMicSelection picks system default directly.
        val (line2, _) = openDesktopMicLine(
            preferredName = "Missing Mic",
            candidates = candidates,
            defaultFormat = DICTATION_AUDIO_FORMAT,
            openNamed = { _, _ -> error("missing device should not call openNamed") },
            openDefault = { defaultLine },
        )
        assertEquals(defaultLine.toString(), line2.toString())

        // 3. Busy/errored preferred device -> falls back cleanly to default.
        val (line3, _) = openDesktopMicLine(
            preferredName = "USB Mic",
            candidates = candidates,
            defaultFormat = DICTATION_AUDIO_FORMAT,
            openNamed = { _, _ -> throw LineUnavailableException("device busy") },
            openDefault = { defaultLine },
        )
        assertEquals(defaultLine.toString(), line3.toString())

        // 4. Default probe unavailable (defaultFormat == null) -> opens first named candidate
        // so hasDesktopMicrophone() never promises a mic that openDesktopMicLine() won't open.
        val (line4, _) = openDesktopMicLine(
            preferredName = "",
            candidates = candidates,
            defaultFormat = null,
            openNamed = { name, _ ->
                assertEquals("Built-in Mic", name)
                builtInLine
            },
            openDefault = { error("should open available candidate when default probe is null") },
        )
        assertEquals(builtInLine.toString(), line4.toString())

        // 5. Default line throws at open time -> falls back to available named candidate.
        val (line5, _) = openDesktopMicLine(
            preferredName = "",
            candidates = candidates,
            defaultFormat = DICTATION_AUDIO_FORMAT,
            openNamed = { name, _ -> if (name == "Built-in Mic") builtInLine else null },
            openDefault = { throw LineUnavailableException("default unavailable") },
        )
        assertEquals(builtInLine.toString(), line5.toString())
    }

    @Test
    fun `selected preferredDevice takes effect when DesktopMic listen starts`() {
        val openedNames = mutableListOf<String>()
        val stub = stubTargetLine("selected")
        val sink: (FloatArray) -> Unit = {}

        JavaSoundMicPicker.selectDevice("  USB Studio Mic  ")
        assertEquals("USB Studio Mic", DesktopMic.preferredDevice)
        try {
            DesktopMic.listen(
                to = sink,
                openLine = { name ->
                    openedNames += name
                    stub to DICTATION_AUDIO_FORMAT
                },
            )
            assertEquals(listOf("USB Studio Mic"), openedNames)
        } finally {
            DesktopMic.release(sink)
        }
    }

    @Test
    fun `listDesktopMicrophones does not throw in headless environment`() {
        val list = listDesktopMicrophones()
        assertTrue(list.all { it.isNotBlank() })
        assertEquals(list.distinct(), list)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `DesktopMicrophoneSection loads mics asynchronously, saves choice, and flags unavailable device`() = runComposeUiTest {
        val settings = InMemoryUiSettings()
        val fakePicker = object : DesktopMicPicker {
            override suspend fun listDevices(): List<String> = listOf("Built-in Mic", "USB Studio Mic")
            override fun selectDevice(name: String) {}
        }
        setContent {
            TalonTheme(darkTheme = false) {
                DesktopMicrophoneSection(
                    uiSettings = settings,
                    micPicker = fakePicker,
                )
            }
        }
        waitForIdle()
        onNodeWithText("System default").performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithText("USB Studio Mic").fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithText("USB Studio Mic").performClick()
        assertEquals("USB Studio Mic", settings.desktopMicDevice.value)

        // Switching to a saved device not in the available list shows "(unavailable — using system default)".
        settings.setDesktopMicDevice("Old Headset")
        waitForIdle()
        onNodeWithText("Old Headset (unavailable — using system default)").assertExists()
    }
}
