package io.nisfeb.talon.ai

import android.content.res.AssetManager
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import io.nisfeb.talon.util.Log

/**
 * Android-only: no desktop or iOS analog. Desktop dictation uses streaming
 * Kroko endpointing ([io.nisfeb.talon.ui.SpeechEnd]) and iOS uses Apple's
 * on-device SFSpeechRecognizer; only Android's [io.nisfeb.talon.QuickDictation]
 * records raw PCM through [EndOfSpeech] and needs neural voice activity
 * detection to separate voice from steady car/road/fan noise.
 *
 * Backed by sherpa-onnx and the uncompressed APK asset `vad/silero_vad.onnx`.
 */
object SileroVad {
    private const val TAG = "SileroVad"
    private const val ASSET_PATH = "vad/silero_vad.onnx"

    /**
     * Short internal silence window so [EndOfSpeech] owns the outer
     * `endSilenceMs` timer while Silero smooths brief inter-syllable dips.
     */
    const val MIN_SILENCE_DURATION_SEC = 0.25f

    internal fun isPresent(assets: AssetManager?): Boolean {
        if (assets == null) return false
        return runCatching {
            assets.open(ASSET_PATH).close()
            true
        }.getOrDefault(false)
    }

    internal fun create(
        assets: AssetManager,
        sampleRate: Int = 16_000,
        threshold: Float = 0.5f,
        minSilenceDurationSec: Float = MIN_SILENCE_DURATION_SEC,
        minSpeechDurationSec: Float = 0.1f,
        maxSpeechDurationSec: Float = 60f,
    ): VoiceActivityDetector? {
        val windowSize = when (sampleRate) {
            16_000 -> 512
            8_000 -> 256
            else -> return null
        }
        if (!isPresent(assets)) return null
        return runCatching {
            val vad = Vad(
                assets,
                VadModelConfig(
                    sileroVadModelConfig = SileroVadModelConfig(
                        model = ASSET_PATH,
                        threshold = threshold,
                        minSilenceDuration = minSilenceDurationSec,
                        minSpeechDuration = minSpeechDurationSec,
                        windowSize = windowSize,
                        maxSpeechDuration = maxSpeechDurationSec,
                    ),
                    sampleRate = sampleRate,
                    numThreads = 1,
                    debug = false,
                ),
            )
            AndroidSherpaVad(vad)
        }.onFailure {
            Log.w(TAG, "Silero VAD failed to load: ${it.message ?: it}")
        }.getOrNull()
    }
}

private class AndroidSherpaVad(private val vad: Vad) : VoiceActivityDetector {
    private val lock = Any()
    @Volatile private var closed = false

    override fun isSpeech(samples: FloatArray, sampleRate: Int): Boolean = synchronized(lock) {
        if (closed || samples.isEmpty()) return false
        vad.acceptWaveform(samples)
        val detected = vad.isSpeechDetected()
        // Drain completed segments so native memory stays bounded across long recordings.
        while (!vad.empty()) vad.pop()
        detected
    }

    override fun reset() = synchronized(lock) {
        if (closed) return
        vad.reset()
        vad.clear()
    }

    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            runCatching { vad.release() }
        }
    }
}
