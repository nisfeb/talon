package io.nisfeb.talon.ui

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DesktopMicTest {
    private fun pcm16Le(vararg samples: Short): ByteArray {
        val out = ByteArray(samples.size * 2)
        for (i in samples.indices) {
            val v = samples[i].toInt()
            out[2 * i] = (v and 0xff).toByte()
            out[2 * i + 1] = ((v ushr 8) and 0xff).toByte()
        }
        return out
    }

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
}
