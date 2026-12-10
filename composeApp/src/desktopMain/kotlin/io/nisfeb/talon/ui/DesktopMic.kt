package io.nisfeb.talon.ui

import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.TargetDataLine

/** 16 kHz mono 16-bit little-endian PCM — the format sherpa-onnx expects. */
internal val DICTATION_AUDIO_FORMAT = AudioFormat(16_000f, 16, 1, true, false)

/**
 * Candidate desktop capture formats ordered by preference: native 16 kHz mono
 * first, falling back to standard 48 kHz / 44.1 kHz mono or stereo when a
 * PipeWire/ALSA/CoreAudio device rejects 16 kHz directly.
 */
internal val DESKTOP_MIC_FORMATS: List<AudioFormat> = listOf(
    DICTATION_AUDIO_FORMAT,
    AudioFormat(48_000f, 16, 1, true, false),
    AudioFormat(44_100f, 16, 1, true, false),
    AudioFormat(48_000f, 16, 2, true, false),
    AudioFormat(44_100f, 16, 2, true, false),
)

internal fun bestDesktopMicFormat(): AudioFormat? = DESKTOP_MIC_FORMATS.firstOrNull { fmt ->
    runCatching { AudioSystem.isLineSupported(DataLine.Info(TargetDataLine::class.java, fmt)) }.getOrDefault(false)
}

/** Whether the host exposes an audio input line for dictation (native 16 kHz or resampled fallback). */
internal fun hasDesktopMicrophone(): Boolean = bestDesktopMicFormat() != null

/**
 * Convert signed 16-bit little-endian PCM from [srcRate] Hz / [channels] to
 * normalized `[-1, 1]` 16 kHz mono float samples via linear interpolation.
 */
internal fun resamplePcm16LeTo16kMono(
    buf: ByteArray,
    length: Int,
    srcRate: Int,
    channels: Int,
    targetRate: Int = DesktopMic.RATE,
): FloatArray {
    val frameBytes = 2 * channels
    val frames = length / frameBytes
    if (frames <= 0) return FloatArray(0)
    val mono = FloatArray(frames) { f ->
        var sum = 0f
        val base = f * frameBytes
        for (c in 0 until channels) {
            val off = base + 2 * c
            val sample = ((buf[off].toInt() and 0xff) or (buf[off + 1].toInt() shl 8)).toShort()
            sum += sample / 32768f
        }
        sum / channels
    }
    if (srcRate == targetRate || frames == 1) return mono
    val outLen = ((frames.toLong() * targetRate) / srcRate).toInt().coerceAtLeast(1)
    val ratio = srcRate.toDouble() / targetRate.toDouble()
    return FloatArray(outLen) { i ->
        val pos = i * ratio
        val idx = pos.toInt().coerceAtMost(frames - 1)
        val next = (idx + 1).coerceAtMost(frames - 1)
        val frac = (pos - idx).toFloat()
        mono[idx] * (1f - frac) + mono[next] * frac
    }
}

/**
 * Default desktop microphone capture for built-in dictation. Reads 100 ms
 * chunks on a dedicated daemon thread so model loading or decoding never
 * drops audio frames, automatically resampling when the OS device rejects
 * 16 kHz mono directly.
 */
internal object DesktopMic {
    const val RATE = 16_000

    private val lock = Any()
    private var line: TargetDataLine? = null
    @Volatile private var sink: ((FloatArray) -> Unit)? = null

    /** Open the default microphone and deliver 16 kHz mono float samples to [to] until [release]. */
    fun listen(to: (FloatArray) -> Unit) {
        synchronized(lock) {
            sink = to
            if (line != null) return
            val fmt = bestDesktopMicFormat() ?: DICTATION_AUDIO_FORMAT
            val info = DataLine.Info(TargetDataLine::class.java, fmt)
            val l = AudioSystem.getLine(info) as TargetDataLine
            val srcRate = fmt.sampleRate.toInt()
            val channels = fmt.channels
            l.open(fmt, (srcRate / 5) * 2 * channels)
            l.start()
            line = l
            Thread({ read(l, srcRate, channels) }, "talon-mic").apply { isDaemon = true; start() }
        }
    }

    /** Stop delivering samples to [from] and close the microphone line. */
    fun release(from: (FloatArray) -> Unit) {
        synchronized(lock) {
            if (sink !== from) return
            sink = null
            val l = line ?: return
            line = null
            runCatching { l.stop() }
            runCatching { l.close() }
        }
    }

    private fun read(l: TargetDataLine, srcRate: Int, channels: Int) {
        val buf = ByteArray((srcRate / 10) * 2 * channels)
        while (true) {
            val n = runCatching { l.read(buf, 0, buf.size) }.getOrDefault(-1)
            if (n <= 0 || synchronized(lock) { line !== l }) break
            val s = sink ?: continue
            val samples = resamplePcm16LeTo16kMono(buf, n, srcRate, channels)
            if (samples.isNotEmpty()) runCatching { s(samples) }
        }
    }
}
