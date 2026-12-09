package io.nisfeb.talon.ui

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import io.nisfeb.talon.util.Log
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * On-device speech recognition inside Talon for Android: sherpa-onnx running
 * the Kroko English streaming zipformer model (CC-BY-SA, Banafo) from APK
 * assets (`stt/`), fully offline and independent of Google Speech Services
 * (works on GrapheneOS and other degoogled builds).
 *
 * Shared per-process via [forContext] so the model loads once and serves both
 * in-app dictation (composer/assistant) and Quick Dictation's offline fallback.
 */
internal class BuiltInSpeech private constructor(private val context: Context) {
    /** Whether this APK bundles the Kroko STT model under assets/stt/. */
    val present: Boolean = runCatching {
        context.assets.open("stt/tokens.txt").close()
        true
    }.getOrDefault(false)

    @Volatile private var model: OnlineRecognizer? = null
    @Volatile private var loadFailed: String? = null
    private val loading = Any()

    /** Preload the model off the calling thread so the first dictation starts promptly. */
    fun warm() {
        if (present && model == null && loadFailed == null) {
            thread(name = "talon-speech-model", isDaemon = true) { load() }
        }
    }

    private fun load(): OnlineRecognizer? = synchronized(loading) {
        model?.let { return it }
        val t0 = System.currentTimeMillis()
        runCatching {
            OnlineRecognizer(
                context.assets,
                OnlineRecognizerConfig(
                    featConfig = FeatureConfig(sampleRate = RATE, featureDim = 80),
                    modelConfig = OnlineModelConfig(
                        transducer = OnlineTransducerModelConfig(
                            "stt/encoder.onnx",
                            "stt/decoder.onnx",
                            "stt/joiner.onnx",
                        ),
                        tokens = "stt/tokens.txt",
                        numThreads = 2,
                    ),
                    enableEndpoint = false,
                ),
            )
        }.onFailure {
            loadFailed = it.message ?: it.toString()
            Log.w(TAG, "speech model failed to load: $loadFailed")
        }.getOrNull()?.also {
            model = it
            Log.i(TAG, "speech model loaded in ${System.currentTimeMillis() - t0} ms")
        }
    }

    /**
     * Transcribe a recorded 16-bit little-endian mono PCM buffer offline
     * (used as Quick Dictation's offline fallback when no cloud/Armillary STT
     * key is configured). Blocks on the calling (background) thread.
     */
    fun transcribePcm16Le(pcm: ByteArray, sampleRate: Int = RATE): String {
        val m = model ?: load() ?: error("Speech recognition couldn't start: ${loadFailed ?: "model missing"}")
        val samples = FloatArray(pcm.size / 2) { i ->
            ((pcm[2 * i].toInt() and 0xff) or (pcm[2 * i + 1].toInt() shl 8)).toShort() / 32768f
        }
        val s = m.createStream()
        return try {
            // Feed in ~0.5 s chunks plus 0.6 s trailing silence to flush the final word.
            val chunkSize = sampleRate / 2
            var offset = 0
            while (offset < samples.size) {
                val end = minOf(offset + chunkSize, samples.size)
                s.acceptWaveform(samples.copyOfRange(offset, end), sampleRate)
                while (m.isReady(s)) m.decode(s)
                offset = end
            }
            s.acceptWaveform(FloatArray(sampleRate * 6 / 10), sampleRate)
            s.inputFinished()
            while (m.isReady(s)) m.decode(s)
            tidy(m.getResult(s).text)
        } finally {
            runCatching { s.release() }
        }
    }

    /**
     * One streaming dictation session on a background thread.
     * [onHearing] fires once when non-zero audio arrives; [onPartial] receives
     * live text updates; [onDone] fires once with the final text or an error.
     */
    inner class Session(
        private val mic: AudioDeviceInfo? = null,
        handsFree: Boolean = false,
        private val onHearing: () -> Unit,
        private val onPartial: (String) -> Unit,
        private val onDone: (text: String, error: String?) -> Unit,
    ) {
        @Volatile private var finishing = false
        @Volatile private var cancelled = false
        @Volatile private var stopped = false
        @Volatile private var micError: String? = null
        @Volatile private var micDone = false
        private val end = if (handsFree) SpeechEnd.handsFree(RATE) else SpeechEnd.tapped(RATE)

        fun finish() { finishing = true }
        fun cancel() { cancelled = true }
        fun begin() { thread(name = "talon-dictation", isDaemon = true) { run() } }

        private fun run() {
            if (model == null) thread(name = "talon-speech-model", isDaemon = true) { load() }
            val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val source = if (mic != null) MediaRecorder.AudioSource.VOICE_COMMUNICATION else MediaRecorder.AudioSource.VOICE_RECOGNITION
            val rec = try {
                AudioRecord(
                    source,
                    RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    maxOf(min, RATE * 2 * MIC_BUFFER_S),
                )
            } catch (_: SecurityException) {
                onDone("", "Dictation needs the microphone permission")
                return
            } catch (_: Exception) {
                onDone("", "Couldn't record from the microphone")
                return
            }
            if (rec.state != AudioRecord.STATE_INITIALIZED) {
                rec.release()
                onDone("", "Couldn't record from the microphone")
                return
            }
            mic?.let { rec.preferredDevice = it }
            val sound = LinkedBlockingQueue<FloatArray>()
            var stream: OnlineStream? = null
            var said = ""
            var error: String? = null
            try {
                run work@{
                    rec.startRecording()
                    val reader = thread(name = "talon-mic", isDaemon = true) {
                        val chunk = ShortArray(RATE / 20)
                        var heard = false
                        try {
                            while (!cancelled && !finishing && !stopped) {
                                val n = rec.read(chunk, 0, chunk.size)
                                if (n < 0) {
                                    micError = "Couldn't record from the microphone"
                                    break
                                }
                                if (n == 0) continue
                                if (!heard && (0 until n).any { chunk[it] != 0.toShort() }) {
                                    heard = true
                                    onHearing()
                                }
                                sound.put(FloatArray(n) { chunk[it] / 32768f })
                            }
                        } catch (_: Exception) {
                            micError = "Couldn't record from the microphone"
                        } finally {
                            micDone = true
                        }
                    }
                    fun feed(m: OnlineRecognizer, s: OnlineStream, samples: FloatArray): Boolean {
                        s.acceptWaveform(samples, RATE)
                        while (m.isReady(s)) m.decode(s)
                        val text = tidy(m.getResult(s).text)
                        if (text != said) {
                            said = text
                            if (text.isNotEmpty()) onPartial(text)
                        }
                        return end.heard(samples.size, said)
                    }
                    val early = ArrayList<FloatArray>()
                    while (!cancelled) {
                        val samples = sound.poll(100, TimeUnit.MILLISECONDS)
                        if (samples == null) {
                            if (micDone) break else continue
                        }
                        val m = model
                        if (m == null) {
                            loadFailed?.let { error = "Speech recognition couldn't start: $it"; return@work }
                            early += samples
                            continue
                        }
                        val s = stream ?: m.createStream().also { stream = it }
                        var over = false
                        if (early.isNotEmpty()) {
                            early.forEach { if (feed(m, s, it)) over = true }
                            early.clear()
                        }
                        if (feed(m, s, samples) || over) break
                    }
                    stopped = true
                    reader.join(1_000)
                    runCatching { rec.stop() }
                    micError?.let { if (said.isEmpty()) { error = it; return@work } }
                    if (cancelled) return@work
                    val m = model ?: load() ?: run {
                        error = "Speech recognition couldn't start: $loadFailed"
                        return@work
                    }
                    val s = stream ?: m.createStream().also { stream = it }
                    early.forEach { feed(m, s, it) }
                    early.clear()
                    generateSequence { sound.poll() }.forEach { feed(m, s, it) }
                    feed(m, s, FloatArray(RATE * 6 / 10))
                    s.inputFinished()
                    while (m.isReady(s)) m.decode(s)
                    said = tidy(m.getResult(s).text)
                }
            } catch (e: Exception) {
                error = "Dictation failed: ${e.message ?: e}"
            } finally {
                stopped = true
                runCatching { rec.release() }
                runCatching { stream?.release() }
            }
            if (!cancelled) onDone(said, error)
        }
    }

    companion object {
        private const val TAG = "BuiltInSpeech"
        const val RATE = 16_000
        private const val MIC_BUFFER_S = 4

        @Volatile private var instance: BuiltInSpeech? = null

        fun forContext(context: Context): BuiltInSpeech =
            instance ?: synchronized(this) {
                instance ?: BuiltInSpeech(context.applicationContext).also { instance = it }
            }

        private fun tidy(text: String): String = text.trim().replaceFirstChar { it.uppercase() }
    }
}
