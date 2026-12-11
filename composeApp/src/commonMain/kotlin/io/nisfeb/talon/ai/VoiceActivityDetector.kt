package io.nisfeb.talon.ai

/**
 * Frame-level voice activity detector used by [EndOfSpeech].
 *
 * Neural implementations (such as Android's `SileroVad` via sherpa-onnx) hold
 * native resources and must be [close]d when the recording session finishes.
 */
interface VoiceActivityDetector : AutoCloseable {
    /**
     * Feed mono float PCM samples normalized to `[-1, 1]` at [sampleRate] Hz.
     * Returns true when speech is detected.
     */
    fun isSpeech(samples: FloatArray, sampleRate: Int): Boolean

    /** Reset internal model state between utterances. */
    fun reset() {}

    override fun close() {}
}
