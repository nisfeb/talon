package io.nisfeb.talon.ui

import io.nisfeb.talon.util.Log
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.Mixer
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

/** A mixer candidate and its best supported dictation capture format. */
internal data class DesktopMicCandidate(
    val name: String,
    val format: AudioFormat,
)

/** Outcome of resolving a preferred mixer name against available hardware. */
internal data class ResolvedDesktopMic(
    /** Selected mixer name, or null when using the system default input line. */
    val mixerName: String?,
    val format: AudioFormat,
    /** True when a non-blank preferred name wasn't found and fell back to system default. */
    val fellBackToDefault: Boolean = false,
)

internal fun bestFormatForMixer(mixer: Mixer): AudioFormat? = DESKTOP_MIC_FORMATS.firstOrNull { fmt ->
    runCatching { mixer.isLineSupported(DataLine.Info(TargetDataLine::class.java, fmt)) }.getOrDefault(false)
}

internal fun bestDesktopMicFormat(): AudioFormat? = DESKTOP_MIC_FORMATS.firstOrNull { fmt ->
    runCatching { AudioSystem.isLineSupported(DataLine.Info(TargetDataLine::class.java, fmt)) }.getOrDefault(false)
}

/**
 * Enumerate available desktop input mixers and their best supported capture
 * format from [DESKTOP_MIC_FORMATS].
 */
internal fun listDesktopMicCandidates(): List<DesktopMicCandidate> = runCatching {
    AudioSystem.getMixerInfo()
        .mapNotNull { info ->
            val name = info.name?.trim().orEmpty()
            if (name.isEmpty()) return@mapNotNull null
            val mixer = runCatching { AudioSystem.getMixer(info) }.getOrNull() ?: return@mapNotNull null
            val fmt = bestFormatForMixer(mixer) ?: return@mapNotNull null
            DesktopMicCandidate(name, fmt)
        }
        .distinctBy { it.name }
}.getOrDefault(emptyList())

/**
 * Enumerate available desktop input mixer names that support a [TargetDataLine]
 * for at least one format in [DESKTOP_MIC_FORMATS].
 */
internal fun listDesktopMicrophones(): List<String> = listDesktopMicCandidates().map { it.name }

/** Whether the host exposes an audio input line for dictation (native 16 kHz or resampled fallback). */
internal fun hasDesktopMicrophone(): Boolean =
    bestDesktopMicFormat() != null || listDesktopMicCandidates().isNotEmpty()

/**
 * Pure selection logic for desktop microphone routing:
 * - Blank [preferredName] -> system default ([defaultFormat], or first candidate if default probe unavailable).
 * - Non-blank [preferredName] matching a candidate -> that mixer + its best format.
 * - Non-blank [preferredName] missing (unplugged/renamed) -> clean fallback to system default (or first candidate).
 */
internal fun resolveDesktopMicSelection(
    preferredName: String,
    candidates: List<DesktopMicCandidate>,
    defaultFormat: AudioFormat?,
): ResolvedDesktopMic? {
    val wanted = preferredName.trim()
    if (wanted.isNotEmpty()) {
        val exact = candidates.firstOrNull { it.name == wanted }
        if (exact != null) return ResolvedDesktopMic(mixerName = exact.name, format = exact.format, fellBackToDefault = false)
        // Selected device is unplugged or unavailable: fall back cleanly to system default (or first working mixer).
        return defaultFormat?.let {
            ResolvedDesktopMic(mixerName = null, format = it, fellBackToDefault = true)
        } ?: candidates.firstOrNull()?.let {
            ResolvedDesktopMic(mixerName = it.name, format = it.format, fellBackToDefault = true)
        }
    }
    return defaultFormat?.let {
        ResolvedDesktopMic(mixerName = null, format = it, fellBackToDefault = false)
    } ?: candidates.firstOrNull()?.let {
        ResolvedDesktopMic(mixerName = it.name, format = it.format, fellBackToDefault = false)
    }
}

/**
 * Open a [TargetDataLine] for [preferredName] (empty = system default) via
 * [resolveDesktopMicSelection]. If the chosen mixer fails to open (e.g. busy),
 * falls back cleanly to the system default line and then to any available
 * named candidate mixer so [hasDesktopMicrophone] never promises a device that
 * cannot be opened.
 */
internal fun openDesktopMicLine(
    preferredName: String,
    candidates: List<DesktopMicCandidate> = listDesktopMicCandidates(),
    defaultFormat: AudioFormat? = bestDesktopMicFormat(),
    openNamed: (name: String, format: AudioFormat) -> TargetDataLine? = ::openMixerTargetLine,
    openDefault: (format: AudioFormat) -> TargetDataLine = ::openDefaultTargetLine,
): Pair<TargetDataLine, AudioFormat> {
    val wanted = preferredName.trim()
    val resolved = resolveDesktopMicSelection(wanted, candidates, defaultFormat)
    if (resolved != null) {
        if (resolved.fellBackToDefault && wanted.isNotEmpty()) {
            Log.i(TAG, "selected microphone \"$wanted\" unavailable; falling back to ${resolved.mixerName ?: "system default"}")
        }
        val primary = runCatching {
            if (resolved.mixerName != null) {
                openNamed(resolved.mixerName, resolved.format)?.let { it to resolved.format }
            } else {
                openDefault(resolved.format) to resolved.format
            }
        }.onFailure {
            Log.w(TAG, "couldn't open microphone \"${resolved.mixerName ?: "system default"}\": ${it.message ?: it}; trying fallback")
        }.getOrNull()
        if (primary != null) return primary

        // Primary failed (e.g. device busy): try system default if we attempted a named mixer,
        // then any remaining candidate mixer.
        if (resolved.mixerName != null && defaultFormat != null) {
            runCatching { openDefault(defaultFormat) to defaultFormat }
                .onFailure { Log.w(TAG, "couldn't open system default microphone: ${it.message ?: it}") }
                .getOrNull()
                ?.let { return it }
        }
        for (candidate in candidates) {
            if (candidate.name == resolved.mixerName) continue
            runCatching { openNamed(candidate.name, candidate.format)?.let { it to candidate.format } }
                .onFailure { Log.w(TAG, "couldn't open fallback microphone \"${candidate.name}\": ${it.message ?: it}") }
                .getOrNull()
                ?.let { return it }
        }
    }
    val fmt = defaultFormat ?: DICTATION_AUDIO_FORMAT
    return openDefault(fmt) to fmt
}

private fun openMixerTargetLine(name: String, format: AudioFormat): TargetDataLine? {
    val info = AudioSystem.getMixerInfo().firstOrNull { it.name?.trim() == name } ?: return null
    val mixer = AudioSystem.getMixer(info)
    val line = mixer.getLine(DataLine.Info(TargetDataLine::class.java, format)) as TargetDataLine
    val srcRate = format.sampleRate.toInt()
    line.open(format, (srcRate / 5) * 2 * format.channels)
    return line
}

private fun openDefaultTargetLine(format: AudioFormat): TargetDataLine {
    val info = DataLine.Info(TargetDataLine::class.java, format)
    val line = AudioSystem.getLine(info) as TargetDataLine
    val srcRate = format.sampleRate.toInt()
    line.open(format, (srcRate / 5) * 2 * format.channels)
    return line
}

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

private const val TAG = "DesktopMic"

/**
 * Desktop microphone capture for built-in dictation. Opens the user's selected
 * input mixer ([preferredDevice]) when available — falling back cleanly to the
 * system default if unplugged — and reads 100 ms chunks on a dedicated daemon
 * thread, resampling to 16 kHz mono when the OS device rejects 16 kHz directly.
 */
internal object DesktopMic {
    const val RATE = 16_000

    /** Preferred input mixer name from [UiSettings.desktopMicDevice]; empty = system default. */
    @Volatile var preferredDevice: String = ""

    private val lock = Any()
    private var line: TargetDataLine? = null
    @Volatile private var sink: ((FloatArray) -> Unit)? = null

    /** Open the configured (or default) microphone and deliver 16 kHz mono float samples to [to] until [release]. */
    fun listen(
        to: (FloatArray) -> Unit,
        deviceName: String = preferredDevice,
        openLine: (String) -> Pair<TargetDataLine, AudioFormat> = { openDesktopMicLine(it) },
    ) {
        synchronized(lock) {
            sink = to
            if (line != null) return
            val (l, fmt) = openLine(deviceName)
            val srcRate = fmt.sampleRate.toInt()
            val channels = fmt.channels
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
