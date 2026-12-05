package io.nisfeb.talon.ui

import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.TargetDataLine

/** 16 kHz mono 16-bit little-endian PCM — the format sherpa-onnx expects. */
internal val DICTATION_AUDIO_FORMAT = AudioFormat(16_000f, 16, 1, true, false)

/** Whether the host exposes an audio input line for 16 kHz mono capture. */
internal fun hasDesktopMicrophone(): Boolean = runCatching {
    AudioSystem.isLineSupported(DataLine.Info(TargetDataLine::class.java, DICTATION_AUDIO_FORMAT))
}.getOrDefault(false)

/**
 * Default desktop microphone capture for built-in dictation. Reads 100 ms
 * chunks on a dedicated daemon thread so model loading or decoding never
 * drops audio frames.
 */
internal object DesktopMic {
    const val RATE = 16_000

    private val lock = Any()
    private var line: TargetDataLine? = null
    @Volatile private var sink: ((FloatArray) -> Unit)? = null

    /** Open the default microphone and deliver float samples to [to] until [release]. */
    fun listen(to: (FloatArray) -> Unit) {
        synchronized(lock) {
            sink = to
            if (line != null) return
            val info = DataLine.Info(TargetDataLine::class.java, DICTATION_AUDIO_FORMAT)
            val l = AudioSystem.getLine(info) as TargetDataLine
            l.open(DICTATION_AUDIO_FORMAT, RATE / 5 * 2)
            l.start()
            line = l
            Thread({ read(l) }, "talon-mic").apply { isDaemon = true; start() }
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

    private fun read(l: TargetDataLine) {
        val buf = ByteArray(RATE / 10 * 2)
        while (true) {
            val n = runCatching { l.read(buf, 0, buf.size) }.getOrDefault(-1)
            if (n <= 0 || synchronized(lock) { line !== l }) break
            val s = sink ?: continue
            val samples = FloatArray(n / 2) { i ->
                ((buf[2 * i].toInt() and 0xff) or (buf[2 * i + 1].toInt() shl 8)).toShort() / 32768f
            }
            runCatching { s(samples) }
        }
    }
}
