package io.nisfeb.talon.ai

import kotlin.math.sqrt

/**
 * When a dictation has been said: the owner speaks and stops, and nothing
 * is pressed to end it. Fed the recording a frame at a time (16-bit
 * little-endian mono PCM), it says whether to keep listening.
 *
 * Listening ends after [endSilenceMs] of quiet once speech was heard, after
 * [giveUpMs] with no speech at all ([heard] stays false: nothing to send),
 * or at [maxMs] whatever is happening.
 *
 * When a neural [detector] (Android's Silero VAD) is supplied, speech presence
 * comes from the model combined with a minimum loudness check (`minSpeechRms / 2`)
 * so steady car/road/fan noise is rejected while distant background voices or a
 * TV across the room cannot hold dictation open until [maxMs].
 *
 * Without a neural detector (unit tests, or if the model is absent), it falls
 * back to the energy gate: speech is a frame at least as loud as [minSpeechRms]
 * and [overFloor] times the quietest non-zero frame so far ([floor]).
 */
class EndOfSpeech(
    private val sampleRate: Int,
    private val endSilenceMs: Long = 1_800,
    private val giveUpMs: Long = 8_000,
    private val maxMs: Long = 120_000,
    private val minSpeechRms: Double = 500.0,
    private val overFloor: Double = 3.0,
    private val detector: VoiceActivityDetector? = null,
) : AutoCloseable {
    /** Whether any speech was heard. */
    var heard: Boolean = false
        private set

    /** The last frame's loudness, 0 to 1, for a level meter. */
    var level: Float = 0f
        private set

    /** The loudest frame so far, for calibrating the thresholds on a device. */
    var peak: Double = 0.0
        private set

    /** The quietest non-zero frame so far: the room. */
    var floor: Double = Double.MAX_VALUE
        private set

    /** Whether this gate is backed by a neural [VoiceActivityDetector]. */
    val usingNeuralVad: Boolean
        get() = detector != null

    private var elapsedMs = 0L
    private var quietMs = 0L

    /** Take the first [bytes] of [pcm]; true to keep listening. */
    fun offer(pcm: ByteArray, bytes: Int = pcm.size): Boolean {
        val samples = bytes / 2
        if (samples == 0) return true
        val frameMs = samples * 1000L / sampleRate
        elapsedMs += frameMs
        val r = rms(pcm, samples)
        level = (r / LOUD_RMS).toFloat().coerceIn(0f, 1f)
        peak = maxOf(peak, r)
        // Digital silence is the mic starting up, not the room: as the
        // floor it would make any steady noise speech, and a dictation in
        // a car would run to maxMs.
        if (r >= 1.0) floor = minOf(floor, r)

        val vad = detector
        val speech = if (vad != null) {
            val floats = pcm16LeToFloats(pcm, samples)
            runCatching { vad.isSpeech(floats, sampleRate) }
                .map { vadSays -> vadSays && r >= minSpeechRms / 2.0 }
                .getOrElse { r >= minSpeechRms && r >= floor * overFloor }
        } else {
            r >= minSpeechRms && r >= floor * overFloor
        }

        if (speech) {
            heard = true
            quietMs = 0
        } else {
            quietMs += frameMs
        }
        return when {
            elapsedMs >= maxMs -> false
            heard -> quietMs < endSilenceMs
            else -> elapsedMs < giveUpMs
        }
    }

    override fun close() {
        runCatching { detector?.close() }
    }

    companion object {
        /** Where the level meter reads full: a voice close to the phone. */
        private const val LOUD_RMS = 6_000.0

        /** Read sample [index] (16-bit signed little-endian) starting at byte [from]. */
        private fun sampleAt(pcm: ByteArray, index: Int, from: Int): Int =
            (pcm[from + 2 * index].toInt() and 0xFF) or (pcm[from + 2 * index + 1].toInt() shl 8)

        /** The root mean square of [samples] 16-bit little-endian samples, from byte [from]. */
        fun rms(pcm: ByteArray, samples: Int, from: Int = 0): Double {
            if (samples <= 0) return 0.0
            var sum = 0.0
            for (i in 0 until samples) {
                val s = sampleAt(pcm, i, from).toDouble()
                sum += s * s
            }
            return sqrt(sum / samples)
        }

        /** Convert [samples] 16-bit signed little-endian PCM samples to normalized `[-1, 1]` floats. */
        fun pcm16LeToFloats(pcm: ByteArray, samples: Int, from: Int = 0): FloatArray =
            FloatArray(samples) { i -> sampleAt(pcm, i, from) / 32768f }
    }
}
