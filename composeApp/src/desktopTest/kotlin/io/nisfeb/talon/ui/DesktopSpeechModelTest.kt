package io.nisfeb.talon.ui

import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import io.nisfeb.talon.ai.EndOfSpeech
import io.nisfeb.talon.ai.VoiceActivityDetector
import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Verifies the desktop build bundles the Kroko streaming model under `stt/`
 * (and Piper TTS under `tts/`), unpacks them cleanly, loads sherpa-onnx's JVM
 * native library, and runs recognition and Silero VAD ONNX inference end to end.
 */
class DesktopSpeechModelTest {

    @Test
    fun `desktop build bundles Kroko model and runs sherpa-onnx OnlineRecognizer`() {
        assertTrue(SpeechModels.present(), "desktop resources must bundle stt/{encoder,decoder,joiner}.onnx and tokens.txt")
        val dir = SpeechModels.sttDir()
        assertTrue(dir != null && dir.isDirectory, "stt model unpacks to cache dir")

        val rec = OnlineRecognizer(
            OnlineRecognizerConfig.builder()
                .setFeatureConfig(FeatureConfig.builder().setSampleRate(16_000).setFeatureDim(80).build())
                .setOnlineModelConfig(
                    OnlineModelConfig.builder()
                        .setTransducer(
                            OnlineTransducerModelConfig.builder()
                                .setEncoder("$dir/encoder.onnx")
                                .setDecoder("$dir/decoder.onnx")
                                .setJoiner("$dir/joiner.onnx")
                                .build(),
                        )
                        .setTokens("$dir/tokens.txt")
                        .setNumThreads(2)
                        .setDebug(false)
                        .build(),
                )
                .setEnableEndpoint(false)
                .build(),
        )
        val stream = rec.createStream()
        try {
            // Feed 1 second of silence and finish cleanly.
            stream.acceptWaveform(FloatArray(16_000), 16_000)
            stream.inputFinished()
            while (rec.isReady(stream)) rec.decode(stream)
            val result = rec.getResult(stream).text
            assertTrue(result.isBlank(), "silence should decode to blank text, got \"$result\"")
        } finally {
            stream.release()
            rec.release()
        }
    }

    @Test
    fun `SpeechModels cacheDir resolves per OS`() {
        val linux = SpeechModels.cacheDir(os = "Linux", env = { if (it == "XDG_CACHE_HOME") "/tmp/xdg" else null })
        assertTrue(linux.path.endsWith("/tmp/xdg/talon/voice"), linux.path)
        val mac = SpeechModels.cacheDir(os = "Mac OS X", env = { null })
        assertTrue(mac.path.endsWith("Library/Caches/talon/voice"), mac.path)
        val win = SpeechModels.cacheDir(os = "Windows 11", env = { if (it == "LOCALAPPDATA") "C:/Users/u/AppData/Local" else null })
        assertTrue(win.path.replace('\\', '/').endsWith("AppData/Local/talon/voice"), win.path)
    }

    private fun openTestSileroVad(modelPath: String): VoiceActivityDetector {
        val vad = Vad(
            VadModelConfig.builder()
                .setSileroVadModelConfig(
                    SileroVadModelConfig.builder()
                        .setModel(modelPath)
                        .setThreshold(0.5f)
                        .setMinSilenceDuration(0.25f)
                        .setMinSpeechDuration(0.1f)
                        .setWindowSize(512)
                        .setMaxSpeechDuration(60f)
                        .build(),
                )
                .setSampleRate(16_000)
                .setNumThreads(1)
                .setDebug(false)
                .build(),
        )
        return object : VoiceActivityDetector {
            override fun isSpeech(samples: FloatArray, sampleRate: Int): Boolean {
                if (samples.isEmpty()) return false
                vad.acceptWaveform(samples)
                val detected = vad.isSpeechDetected()
                while (!vad.empty()) vad.pop()
                return detected
            }

            override fun close() {
                runCatching { vad.release() }
            }
        }
    }

    private fun resampleFloatsTo16kPcm16Le(samples: FloatArray, srcRate: Int): ByteArray {
        val targetRate = 16_000
        val outLen = ((samples.size.toLong() * targetRate) / srcRate).toInt().coerceAtLeast(1)
        val ratio = srcRate.toDouble() / targetRate.toDouble()
        val out = ByteArray(outLen * 2)
        for (i in 0 until outLen) {
            val pos = i * ratio
            val idx = pos.toInt().coerceAtMost(samples.lastIndex)
            val next = (idx + 1).coerceAtMost(samples.lastIndex)
            val frac = (pos - idx).toFloat()
            val f = (samples[idx] * (1f - frac) + samples[next] * frac).coerceIn(-1f, 1f)
            val s = (f * 32767f).toInt().coerceIn(-32768, 32767)
            out[2 * i] = (s and 0xFF).toByte()
            out[2 * i + 1] = ((s shr 8) and 0xFF).toByte()
        }
        return out
    }

    private fun rumbleFrame100ms(): ByteArray {
        val samples = 1_600
        val rumble = ByteArray(samples * 2)
        val w = 2.0 * kotlin.math.PI * 100.0 / 16_000.0
        for (i in 0 until samples) {
            val s = (kotlin.math.sin(w * i) * 3_000).toInt()
            rumble[2 * i] = (s and 0xFF).toByte()
            rumble[2 * i + 1] = ((s shr 8) and 0xFF).toByte()
        }
        return rumble
    }

    @Test
    fun `Silero VAD rejects 100 Hz rumble, detects real Piper speech, and is not bundled in desktop resources`() {
        // Desktop dictation ends on Kroko SpeechEnd, so desktopMain must NOT ship the 629 KB VAD asset.
        assertFalse(SpeechModels.present("vad"), "desktop resources must not bundle Android-only vad/silero_vad.onnx")
        assertTrue(SpeechModels::class.java.classLoader?.getResource("vad/silero_vad.onnx") == null)

        val vadFile = File(
            System.getProperty("talon.vadModel")
                ?: "../third_party/speech/android-assets/vad/silero_vad.onnx",
        )
        assertTrue(vadFile.isFile, "Silero VAD ONNX model must exist at ${vadFile.absolutePath}")

        val rumble = rumbleFrame100ms()

        // (a) Negative case: 1 second of steady 100 Hz road rumble is NOT speech.
        EndOfSpeech(
            sampleRate = 16_000,
            giveUpMs = 1_000,
            detector = openTestSileroVad(vadFile.absolutePath),
        ).use { gate ->
            assertTrue(gate.usingNeuralVad)
            var keep = true
            repeat(10) { keep = gate.offer(rumble) }
            assertFalse(keep, "gate should time out after giveUpMs with no speech")
            assertFalse(gate.heard, "steady 100 Hz rumble must not be classified as speech by Silero VAD")
        }

        // (b) Positive case: real speech synthesized with bundled Piper TTS IS detected as speech,
        // and ends cleanly once speech stops even if 100 Hz rumble continues.
        assertTrue(SpeechModels.present("tts"), "desktop resources must bundle Piper TTS for speech test")
        val ttsDir = SpeechModels.ttsDir()
        assertTrue(ttsDir != null && ttsDir.isDirectory)
        val tts = OfflineTts(
            OfflineTtsConfig.builder().setModel(
                OfflineTtsModelConfig.builder()
                    .setVits(
                        OfflineTtsVitsModelConfig.builder()
                            .setModel("$ttsDir/voice.onnx")
                            .setLexicon("$ttsDir/lexicon.txt")
                            .setTokens("$ttsDir/tokens.txt")
                            .build(),
                    )
                    .setNumThreads(2)
                    .setDebug(false)
                    .build(),
            ).build(),
        )
        val speechPcm = try {
            val generated = tts.generate("Hello, please check my calendar for tomorrow morning.", 0, 1.0f)
            assertTrue(generated.samples.isNotEmpty(), "Piper must synthesize non-empty speech audio")
            resampleFloatsTo16kPcm16Le(generated.samples, tts.sampleRate)
        } finally {
            tts.release()
        }

        EndOfSpeech(
            sampleRate = 16_000,
            endSilenceMs = 800,
            giveUpMs = 8_000,
            maxMs = 30_000,
            detector = openTestSileroVad(vadFile.absolutePath),
        ).use { gate ->
            // Pre-roll rumble before speech.
            repeat(3) { assertTrue(gate.offer(rumble)) }
            assertFalse(gate.heard, "pre-roll rumble must not trigger speech")

            // Feed synthesized speech in 100 ms (3200-byte) chunks.
            val frameBytes = 1_600 * 2
            var off = 0
            while (off < speechPcm.size) {
                val n = minOf(frameBytes, speechPcm.size - off)
                val slice = speechPcm.copyOfRange(off, off + n)
                gate.offer(slice, n)
                off += n
            }
            assertTrue(gate.heard, "Silero VAD must detect real synthesized speech")

            // Post-speech 100 Hz road rumble: gate must finish cleanly well before maxMs.
            var endedAfterMs = 0L
            var stopped = false
            for (i in 1..40) {
                endedAfterMs = i * 100L
                if (!gate.offer(rumble)) {
                    stopped = true
                    break
                }
            }
            assertTrue(stopped, "Silero VAD gate should end cleanly after speech stops even over 100 Hz rumble")
            assertTrue(endedAfterMs <= 2_000L, "expected timely end after speech, took ${endedAfterMs}ms")
        }
    }
}
