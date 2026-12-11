package io.nisfeb.talon.ui

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SpeechCueWavTest {

    private fun intLE(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)

    private fun shortLE(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8)

    private fun signedShortLE(bytes: ByteArray, offset: Int): Short =
        shortLE(bytes, offset).toShort()

    @Test
    fun `wavPcm16Tone writes valid 16-bit mono RIFF WAVE header and samples for every Cue`() {
        for (cue in Cue.entries) {
            val wav = wavPcm16Tone(cue)
            val expectedSamples = cueNotes(cue).sumOf { (_, ms) -> EARCON_SAMPLE_RATE * ms / 1000 }
            val expectedDataBytes = expectedSamples * 2

            assertEquals(44 + expectedDataBytes, wav.size, "total size for $cue")
            assertEquals("RIFF", wav.decodeToString(0, 4))
            assertEquals(36 + expectedDataBytes, intLE(wav, 4), "RIFF chunk size for $cue")
            assertEquals("WAVE", wav.decodeToString(8, 12))
            assertEquals("fmt ", wav.decodeToString(12, 16))
            assertEquals(16, intLE(wav, 16), "PCM fmt chunk size for $cue")
            assertEquals(1, shortLE(wav, 20), "PCM audio format for $cue")
            assertEquals(1, shortLE(wav, 22), "mono channel count for $cue")
            assertEquals(EARCON_SAMPLE_RATE, intLE(wav, 24), "sample rate for $cue")
            assertEquals(EARCON_SAMPLE_RATE * 2, intLE(wav, 28), "byte rate for $cue")
            assertEquals(2, shortLE(wav, 32), "block align for $cue")
            assertEquals(16, shortLE(wav, 34), "bits per sample for $cue")
            assertEquals("data", wav.decodeToString(36, 40))
            assertEquals(expectedDataBytes, intLE(wav, 40), "data chunk size for $cue")

            var peak = 0
            for (i in 0 until expectedSamples) {
                val sample = abs(signedShortLE(wav, 44 + 2 * i).toInt())
                if (sample > peak) peak = sample
            }
            assertTrue(peak > 5_000, "cue $cue should produce audible non-zero PCM waveform (peak=$peak)")
            assertTrue(peak <= 13_000, "cue $cue should stay within safe earcon gain envelope (peak=$peak)")
        }
    }

    @Test
    fun `wavPcm16Tone encodes silent rest segments as exact zeros`() {
        val sampleRate = 10_000
        val wav = wavPcm16Tone(listOf(880 to 50, 0 to 40, 440 to 50), sampleRate = sampleRate)
        val firstToneSamples = sampleRate * 50 / 1000
        val restSamples = sampleRate * 40 / 1000
        assertEquals(44 + (firstToneSamples + restSamples + firstToneSamples) * 2, wav.size)

        for (i in firstToneSamples until firstToneSamples + restSamples) {
            assertEquals(0, signedShortLE(wav, 44 + 2 * i).toInt(), "rest sample $i must be silent")
        }
    }

    @Test
    fun `wavPcm16Tone handles empty notes gracefully`() {
        val wav = wavPcm16Tone(emptyList())
        assertEquals(44, wav.size)
        assertEquals("RIFF", wav.decodeToString(0, 4))
        assertEquals(36, intLE(wav, 4))
        assertEquals(0, intLE(wav, 40))
    }
}
