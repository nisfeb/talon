package io.nisfeb.talon.ui

import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Verifies the desktop build bundles the Kroko streaming model under `stt/`,
 * unpacks it cleanly, loads sherpa-onnx's JVM native library, and runs the
 * recognizer end to end without crashing or colliding with DJL ONNX Runtime.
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
}
