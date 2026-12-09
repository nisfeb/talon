package io.nisfeb.talon.ui

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import io.nisfeb.talon.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Fallback system TextToSpeech when a build lacks bundled Piper assets.
 * Uses [VoiceFocus] so music pauses across listening & speaking handoffs.
 */
private class AndroidSpeech(private val context: Context) : Speech {
    override val available = true
    private val _speaking = MutableStateFlow(false)
    override val speaking: StateFlow<Boolean> = _speaking
    private val focusJob = VoiceFocus.follow(context, speaking)
    private val lock = Any()
    private var tts: TextToSpeech? = null
    private var ready = false
    private var disposed = false
    private val pending = mutableListOf<Pair<String, Boolean>>()
    private var run = 0L
    private var next = 0
    private var lastId = ""

    private fun current(id: String) = synchronized(lock) { id.startsWith("talon-$run-") }

    private fun engine(): TextToSpeech? = synchronized(lock) {
        if (disposed) return null
        tts ?: TextToSpeech(context) { status -> onInit(status) }.also { t ->
            t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String) {}
                override fun onDone(id: String) {
                    if (synchronized(lock) { current(id) && id == lastId }) _speaking.value = false
                }
                @Deprecated("Deprecated in Java")
                override fun onError(id: String) {
                    Log.w(TAG, "tts error $id")
                    if (current(id)) _speaking.value = false
                }
                override fun onStop(id: String, interrupted: Boolean) {
                    if (current(id)) _speaking.value = false
                }
            })
            tts = t
        }
    }

    private fun onInit(status: Int) {
        val text: List<Pair<String, Boolean>> = synchronized(lock) {
            if (disposed) return
            if (status != TextToSpeech.SUCCESS) {
                Log.w(TAG, "tts no engine ($status)")
                tts?.shutdown()
                tts = null
                ready = false
                pending.clear()
                _speaking.value = false
                return
            }
            ready = true
            pending.toList().also { pending.clear() }
        }
        text.forEach { (t, flush) -> say(t, flush) }
    }

    private fun say(text: String, flush: Boolean) {
        val t = engine() ?: return
        val chunks = speechChunks(text, TextToSpeech.getMaxSpeechInputLength() - 1)
        if (chunks.isEmpty()) {
            if (flush) stop()
            return
        }
        val (n, first) = synchronized(lock) {
            if (flush) {
                run++
                next = 0
            }
            (run to next).also {
                next += chunks.size
                lastId = "talon-$run-${next - 1}"
            }
        }
        chunks.forEachIndexed { i, c ->
            t.speak(
                c,
                if (flush && i == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD,
                null,
                "talon-$n-${first + i}",
            )
        }
    }

    private fun ask(text: String, flush: Boolean) {
        if (synchronized(lock) { disposed }) return
        if (!flush && text.isBlank()) return
        _speaking.value = true
        engine() ?: return
        val now = synchronized(lock) {
            if (ready) true else {
                if (flush) pending.clear()
                pending.add(text to flush)
                false
            }
        }
        if (now) say(text, flush)
    }

    override fun speak(text: String) = ask(text, flush = true)

    override fun enqueue(text: String) = ask(text, flush = false)

    override fun stop() {
        synchronized(lock) {
            pending.clear()
            run++
            next = 0
            lastId = ""
        }
        tts?.stop()
        _speaking.value = false
    }

    override fun cue(cue: Cue) { Earcon.play(cue) }

    fun shutdown() {
        focusJob?.cancel()
        synchronized(lock) {
            disposed = true
            pending.clear()
            tts?.shutdown()
            tts = null
            ready = false
        }
        _speaking.value = false
    }

    private companion object {
        const val TAG = "AndroidSpeech"
    }
}

@Composable
actual fun rememberSpeech(voiceSpeed: () -> Float): Speech? {
    val context = LocalContext.current.applicationContext
    val speech = remember {
        BuiltInVoice(context, voiceSpeed).takeIf { it.present } ?: AndroidSpeech(context)
    }
    DisposableEffect(speech) {
        onDispose { (speech as? BuiltInVoice)?.shutdown() ?: (speech as? AndroidSpeech)?.shutdown() }
    }
    return speech
}
