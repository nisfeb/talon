package io.nisfeb.talon.ui

import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import io.nisfeb.talon.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Offline desktop speech-to-text using sherpa-onnx and the Kroko English
 * streaming zipformer model (CC-BY-SA, Banafo), matching Android and reins.
 * The model loads once on first use (or [prepare]) and stays warm; audio
 * heard while it loads is buffered and decoded once ready so opening words
 * are not lost.
 */
internal class BuiltInDictation : Dictation {
    override val available: Boolean = SpeechModels.present() && hasDesktopMicrophone()
    private val _state = MutableStateFlow<DictationState>(DictationState.Idle)
    override val state: StateFlow<DictationState> = _state

    @Volatile private var model: OnlineRecognizer? = null
    @Volatile private var loadFailed: String? = null
    private val loading = Any()
    private val lock = Any()
    private var run: Run? = null

    override fun prepare() {
        if (available && model == null && loadFailed == null) {
            thread(name = "talon-speech-model", isDaemon = true) { load() }
        }
    }

    private fun load(): OnlineRecognizer? = synchronized(loading) {
        model?.let { return it }
        val t0 = System.currentTimeMillis()
        runCatching {
            val dir = SpeechModels.sttDir() ?: error("model files couldn't be unpacked")
            OnlineRecognizer(
                OnlineRecognizerConfig.builder()
                    .setFeatureConfig(
                        FeatureConfig.builder()
                            .setSampleRate(DesktopMic.RATE)
                            .setFeatureDim(80)
                            .build(),
                    )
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
        }.onFailure {
            loadFailed = it.message ?: it.toString()
            Log.w(TAG, "speech model failed to load: $loadFailed")
        }.getOrNull()?.also {
            model = it
            Log.i(TAG, "speech model loaded in ${System.currentTimeMillis() - t0} ms")
        }
    }

    private inner class Run(
        val onPartial: (String) -> Unit,
        val onFinal: (String) -> Unit,
        handsFree: Boolean = false,
    ) {
        val heard = LinkedBlockingQueue<FloatArray>()
        val sink: (FloatArray) -> Unit = { heard.put(it) }
        val end = if (handsFree) SpeechEnd.handsFree(DesktopMic.RATE) else SpeechEnd.tapped(DesktopMic.RATE)
        @Volatile var finishing = false
        @Volatile var cancelled = false

        fun mine() = synchronized(lock) { run === this }

        fun go() {
            if (model == null) thread(name = "talon-speech-model", isDaemon = true) { load() }
            try {
                DesktopMic.listen(sink)
            } catch (e: Exception) {
                Log.w(TAG, "couldn't open microphone: ${e.message ?: e}")
                finishRun("", "Couldn't open the microphone: ${e.message ?: e::class.simpleName}")
                return
            }
            var stream: OnlineStream? = null
            var said = ""
            var hearing = false
            var error: String? = null
            try {
                work@ do {
                    val early = ArrayList<FloatArray>()
                    fun feed(m: OnlineRecognizer, s: OnlineStream, samples: FloatArray): Boolean {
                        s.acceptWaveform(samples, DesktopMic.RATE)
                        while (m.isReady(s)) m.decode(s)
                        val text = tidy(m.getResult(s).text)
                        if (text != said) {
                            said = text
                            if (text.isNotEmpty() && mine()) onPartial(text)
                        }
                        return end.heard(samples.size, said)
                    }
                    while (!cancelled) {
                        val samples = heard.poll(100, TimeUnit.MILLISECONDS)
                        if (samples == null) {
                            if (finishing) break else continue
                        }
                        // Microphones often yield exact zeros until warm; flip to Listening on first real audio.
                        if (!hearing && samples.any { it != 0f }) {
                            hearing = true
                            if (mine()) _state.compareAndSet(DictationState.Starting, DictationState.Listening)
                        }
                        val m = model
                        if (m == null) {
                            loadFailed?.let { error = "Speech recognition couldn't start: $it"; break@work }
                            early += samples
                            if (finishing) break else continue
                        }
                        val s = stream ?: m.createStream().also { created ->
                            stream = created
                            var over = false
                            early.forEach { if (feed(m, created, it)) over = true }
                            early.clear()
                            if (over) {
                                finishing = true
                            }
                        }
                        if (feed(m, s, samples) || finishing) break
                    }
                    DesktopMic.release(sink)
                    if (cancelled) break@work
                    if (mine()) _state.value = DictationState.Working
                    val m = model ?: load()
                    if (m == null) {
                        error = "Speech recognition couldn't start: $loadFailed"
                        break@work
                    }
                    val s = stream ?: m.createStream().also { stream = it }
                    early.forEach { feed(m, s, it) }
                    early.clear()
                    generateSequence { heard.poll() }.forEach { feed(m, s, it) }
                    // Trailing silence flushes the final word through the streaming decoder.
                    feed(m, s, FloatArray(DesktopMic.RATE * 6 / 10))
                    s.inputFinished()
                    while (m.isReady(s)) m.decode(s)
                    said = tidy(m.getResult(s).text)
                } while (false)
            } catch (e: Exception) {
                error = "Dictation failed: ${e.message ?: e}"
            } finally {
                DesktopMic.release(sink)
                runCatching { stream?.release() }
            }
            if (!cancelled) finishRun(said, error)
        }

        private fun finishRun(words: String, error: String?) {
            synchronized(lock) {
                if (run !== this) return
                run = null
            }
            if (error != null) {
                _state.value = DictationState.Error(error)
                return
            }
            words.takeIf { it.isNotBlank() }?.let { runCatching { onFinal(it) } }
            _state.value = DictationState.Idle
        }
    }

    override fun start(onPartial: (String) -> Unit, onFinal: (String) -> Unit, handsFree: Boolean) {
        val r = synchronized(lock) {
            if (_state.value.active) return
            if (!available) {
                _state.value = DictationState.Error("Dictation is not available on this device")
                return
            }
            Run(onPartial, onFinal, handsFree = handsFree).also {
                run = it
                _state.value = DictationState.Starting
            }
        }
        thread(name = "talon-dictation", isDaemon = true) { r.go() }
    }

    override fun stop() {
        synchronized(lock) { run }?.finishing = true
    }

    override fun cancel() {
        val r = synchronized(lock) { run.also { run = null } } ?: return
        r.cancelled = true
        _state.value = DictationState.Idle
    }

    private companion object {
        const val TAG = "BuiltInDictation"
        fun tidy(text: String): String = text.trim().replaceFirstChar { it.uppercase() }
    }
}
