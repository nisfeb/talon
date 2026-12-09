package io.nisfeb.talon.ui

import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import io.nisfeb.talon.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.SourceDataLine
import kotlin.concurrent.thread

/** Float samples as 16-bit little-endian PCM, clipped. */
internal fun pcm16(samples: FloatArray, from: Int = 0, count: Int = samples.size - from): ByteArray {
    val out = ByteArray(count * 2)
    for (i in 0 until count) {
        val v = (samples[from + i].coerceIn(-1f, 1f) * 32767f).toInt()
        out[2 * i] = v.toByte()
        out[2 * i + 1] = (v shr 8).toByte()
    }
    return out
}

/**
 * Talon's built-in offline desktop voice (same stack as Android and Reins):
 * sherpa-onnx running Piper's hfc_male with Talon's pronunciation dictionary.
 * One thread synthesizes sentence N+1 while another plays sentence N, so
 * multi-sentence replies play seamlessly with instant stop/barge-in.
 */
internal class BuiltInVoice(
    /** Playback speed read per sentence (1.0 is natural). */
    private val speed: () -> Float = { 1.0f },
) : Speech {
    val present: Boolean = SpeechModels.present("tts")
    override val available: Boolean get() = present
    override val paced: Boolean get() = true

    private val _speaking = MutableStateFlow(false)
    override val speaking: StateFlow<Boolean> = _speaking

    private val lock = Any()
    private var run = 0L
    private var pending = 0
    private val texts = LinkedBlockingQueue<Pair<Long, String>>()
    private val sounds = LinkedBlockingQueue<Pair<Long, FloatArray>>()
    private var started = false
    @Volatile private var closed = false

    @Volatile private var engine: OfflineTts? = null
    @Volatile private var known: Set<String> = emptySet()
    @Volatile private var line: SourceDataLine? = null
    @Volatile private var rate = 22050

    private fun current(r: Long) = synchronized(lock) { r == run && !closed }

    private fun add(text: String, flush: Boolean) {
        if (!present || closed) return
        synchronized(lock) {
            if (flush) {
                run++
                pending = 0
                texts.clear()
                sounds.clear()
            }
            pending++
            texts.put(run to text)
            _speaking.value = true
            if (!started) {
                started = true
                thread(name = "talon-voice-make", isDaemon = true) { make() }
                thread(name = "talon-voice-play", isDaemon = true) { play() }
            }
        }
        if (flush) line?.let { runCatching { it.flush() } }
    }

    private fun done(r: Long) = synchronized(lock) {
        if (r != run) return
        pending = (pending - 1).coerceAtLeast(0)
        if (pending == 0) _speaking.value = false
    }

    override fun speak(text: String) = add(text, flush = true)

    override fun enqueue(text: String) {
        if (text.isNotBlank()) add(text, flush = false)
    }

    override fun cue(cue: Cue) = Earcon.play(cue)

    override fun stop() {
        synchronized(lock) {
            run++
            pending = 0
            texts.clear()
            sounds.clear()
            _speaking.value = false
        }
        line?.let { runCatching { it.flush() } }
    }

    fun shutdown() {
        stop()
        closed = true
        texts.put(-1L to "")
        sounds.put(-1L to FloatArray(0))
    }

    private fun load(): OfflineTts? {
        engine?.let { return it }
        val t0 = System.currentTimeMillis()
        val dir: File = SpeechModels.ttsDir() ?: return null
        val e = runCatching {
            OfflineTts(
                OfflineTtsConfig.builder().setModel(
                    OfflineTtsModelConfig.builder()
                        .setVits(
                            OfflineTtsVitsModelConfig.builder()
                                .setModel("$dir/voice.onnx")
                                .setLexicon("$dir/lexicon.txt")
                                .setTokens("$dir/tokens.txt")
                                .build(),
                        )
                        .setNumThreads(THREADS)
                        .setDebug(false)
                        .build(),
                ).build(),
            )
        }.onFailure { Log.w(TAG, "voice couldn't load: ${it.message ?: it}") }.getOrNull() ?: return null
        known = runCatching {
            File(dir, "lexicon.txt").bufferedReader().useLines { lines ->
                lines.filter { !it.startsWith("#") }
                    .mapNotNull { it.substringBefore(" || ", "").takeIf { w -> w.isNotEmpty() } }
                    .toHashSet()
            }
        }.getOrDefault(emptySet())
        rate = e.sampleRate
        line = runCatching { openLine(rate) }
            .onFailure { Log.w(TAG, "voice no speaker: ${it.message ?: it}") }
            .getOrNull()
        Log.i(TAG, "voice loaded in ${System.currentTimeMillis() - t0} ms, ${known.size} words")
        engine = e
        return e
    }

    private fun make() {
        while (true) {
            val (r, text) = texts.take()
            if (closed) break
            try {
                if (!current(r)) continue
                val e = load() ?: continue
                val words = known
                val prepared = voiceText(text, spelled = { Log.i(TAG, "spelled out \"$it\"") }) { it in words }
                for (s in voiceSentences(prepared)) {
                    if (!current(r)) break
                    val samples = e.generate(s, 0, speed()).samples
                    if (samples.isEmpty()) continue
                    synchronized(lock) {
                        if (r == run) {
                            pending++
                            sounds.put(r to samples)
                        }
                    }
                }
            } catch (t: Throwable) {
                Log.w(TAG, "voice synthesis failed: ${t.message ?: t}")
            } finally {
                done(r)
            }
        }
        runCatching { engine?.release() }
    }

    private fun play() {
        while (true) {
            val (r, samples) = sounds.take()
            if (closed) break
            val l = line
            try {
                if (l == null || !current(r)) continue
                var at = 0
                while (at < samples.size && current(r)) {
                    val n = minOf(SLICE, samples.size - at)
                    l.write(pcm16(samples, at, n), 0, n * 2)
                    at += n
                }
                if (synchronized(lock) { r == run && pending == 1 }) {
                    val until = System.currentTimeMillis() + 2_000
                    while (current(r) && l.available() < l.bufferSize && System.currentTimeMillis() < until) {
                        Thread.sleep(20)
                    }
                }
            } catch (e: Throwable) {
                Log.w(TAG, "voice playback failed: ${e.message ?: e}")
            } finally {
                done(r)
            }
        }
        runCatching { line?.close() }
    }

    private companion object {
        const val TAG = "BuiltInVoice"
        const val THREADS = 3
        const val SLICE = 2048

        fun openLine(rate: Int): SourceDataLine {
            val f = AudioFormat(rate.toFloat(), 16, 1, true, false)
            return AudioSystem.getSourceDataLine(f).apply { open(f, rate / 5 * 2); start() }
        }
    }
}

/**
 * Short synthesized earcons for hands-free voice cues on desktop.
 */
internal object Earcon {
    private const val TAG = "Earcon"
    private const val RATE = 22050

    /** [cue] as notes: frequency in Hz and length in ms, 0 Hz a rest. */
    fun notes(cue: Cue): List<Pair<Int, Int>> = when (cue) {
        Cue.Listening -> listOf(880 to 110)
        Cue.Sent -> listOf(660 to 80, 0 to 30, 990 to 110)
        Cue.Done -> listOf(990 to 90, 0 to 30, 660 to 150)
        Cue.NeedsYou -> listOf(1175 to 70, 0 to 60, 1175 to 70, 0 to 60, 1175 to 70)
        Cue.Error -> listOf(330 to 300)
    }

    fun samples(cue: Cue): FloatArray {
        val out = ArrayList<Float>()
        for ((hz, ms) in notes(cue)) {
            val n = RATE * ms / 1000
            val edge = minOf(n / 4, RATE / 200)
            for (i in 0 until n) {
                val env = if (edge == 0) 1f else minOf(1f, i / edge.toFloat(), (n - 1 - i) / edge.toFloat())
                out += if (hz == 0) 0f else (kotlin.math.sin(2 * Math.PI * hz * i / RATE).toFloat() * 0.35f * env)
            }
        }
        return out.toFloatArray()
    }

    fun play(cue: Cue) {
        thread(name = "talon-earcon", isDaemon = true) {
            runCatching {
                val f = AudioFormat(RATE.toFloat(), 16, 1, true, false)
                val l = AudioSystem.getSourceDataLine(f)
                l.open(f)
                l.start()
                val b = pcm16(samples(cue))
                l.write(b, 0, b.size)
                l.drain()
                l.close()
            }.onFailure { Log.w(TAG, "earcon failed: ${it.message ?: it}") }
        }
    }
}
