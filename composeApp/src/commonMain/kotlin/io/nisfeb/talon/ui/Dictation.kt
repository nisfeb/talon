package io.nisfeb.talon.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Where an in-app dictation is: idle, getting the microphone/model ready,
 * actively listening, finishing recognition, or failed.
 */
sealed interface DictationState {
    data object Idle : DictationState
    /** Started, waiting for the microphone (or model) to start delivering audio. */
    data object Starting : DictationState
    /** Sound is coming from the microphone. */
    data object Listening : DictationState
    /** The microphone has stopped and the final words are being decoded. */
    data object Working : DictationState
    /** The last dictation failed, and why; the next [Dictation.start] clears it. */
    data class Error(val text: String) : DictationState
}

/** True while a dictation is in flight: starting, listening, or working. */
val DictationState.active: Boolean
    get() = this is DictationState.Starting || this is DictationState.Listening || this is DictationState.Working

/**
 * Speaking text instead of typing it (chat/thread composer and assistant).
 * [available] false hides the dictation button. Callbacks may fire on any thread.
 */
interface Dictation {
    val available: Boolean
    val state: StateFlow<DictationState>

    /**
     * Start listening. [onPartial] receives everything heard so far, each call
     * replacing the last; [onFinal] receives the finished text once before
     * [state] returns to [DictationState.Idle] (not called on silence or error).
     * Ignored while already [DictationState.active].
     *
     * [handsFree] = true selects [SpeechEnd.handsFree] (shorter post-speech
     * pause for hands-free voice-loop turns); false selects [SpeechEnd.tapped].
     */
    fun start(
        onPartial: (String) -> Unit,
        onFinal: (String) -> Unit,
        handsFree: Boolean = false,
    )

    /** Stop listening and finalize whatever was heard. */
    fun stop()

    /** Drop the active dictation: nothing further is delivered. */
    fun cancel()

    /** Preload the speech model off the UI thread so the first dictation starts promptly. */
    fun prepare() {}

    companion object {
        val Noop: Dictation = object : Dictation {
            override val available: Boolean = false
            override val state: StateFlow<DictationState> = MutableStateFlow(DictationState.Idle)
            override fun start(onPartial: (String) -> Unit, onFinal: (String) -> Unit, handsFree: Boolean) {}
            override fun stop() {}
            override fun cancel() {}
        }
    }
}

/** The app's speech-to-text engine; null or unavailable hides the dictation button. */
val LocalDictation = staticCompositionLocalOf<Dictation?> { null }

/**
 * This platform's speech-to-text engine, released when it leaves composition;
 * null when the platform has no engine.
 */
@Composable
expect fun rememberDictationEngine(): Dictation?

/**
 * Buttons that set up quick dictation's ways in (a Quick Settings tile,
 * a home-screen widget, Talon as the assistant), where
 * [isQuickDictationSupported]. Nothing elsewhere.
 */
@Composable
expect fun QuickDictationButtons()

/**
 * A draft with dictated words streaming into it: the text [before] and [after]
 * the cursor where dictation started, and what has been [spoken] since. Each
 * partial result replaces [spoken] alone so typed text on either side is untouched.
 */
data class DictationDraft(val before: String, val after: String, val spoken: String = "") {
    /** The combined draft text shown in the field. */
    val text: String get() = before + spoken + after

    /** Caret position immediately after the dictated words. */
    val cursor: Int get() = before.length + spoken.length

    /**
     * Replace the spoken span with [words]. Inserts separating spaces against
     * adjacent non-whitespace text (skipping a trailing space before punctuation).
     */
    fun heard(words: String): DictationDraft {
        val w = words.trim()
        if (w.isEmpty()) return copy(spoken = "")
        val b = if (before.isEmpty() || before.last().isWhitespace()) before else "$before "
        val a = if (after.isEmpty() || after.first().isWhitespace() || after.first() in ".,;:!?)") after else " $after"
        return DictationDraft(b, a, w)
    }

    /**
     * Reconcile a manual edit to [newText] mid-dictation. Edits strictly before
     * or after the dictated span adjust [before] or [after] and let dictation
     * continue; an edit that touches the dictated span returns null so dictation ends.
     */
    fun edited(newText: String): DictationDraft? {
        val old = text
        if (newText == old) return this
        var p = 0
        while (p < old.length && p < newText.length && old[p] == newText[p]) p++
        var s = 0
        while (s < old.length - p && s < newText.length - p && old[old.length - 1 - s] == newText[newText.length - 1 - s]) s++
        val from = before.length
        val to = old.length - after.length
        return when {
            old.length - s <= from -> copy(before = newText.substring(0, newText.length - (old.length - from)))
            p >= to -> copy(after = newText.substring(to))
            else -> null
        }
    }
}

/**
 * Begin dictation into [text] with selection [selMin]..[selMax]: dictated words
 * insert after the selection, keeping the selected text intact.
 */
fun dictationInto(text: String, selMin: Int, selMax: Int): DictationDraft {
    val at = maxOf(selMin, selMax).coerceIn(0, text.length)
    return DictationDraft(text.substring(0, at), text.substring(at))
}

/**
 * Sample-counted endpoint detector so slow and fast devices judge pauses
 * identically: ends after [noSpeechS] with no words, [pauseS] of silence
 * after the last new word, or [longestS] total audio.
 */
class SpeechEnd(
    private val rate: Int,
    private val noSpeechS: Float,
    private val pauseS: Float,
    private val longestS: Float,
) {
    private var total = 0L
    private var lastWord = 0L
    private var said = ""

    /** [n] more samples arrived with transcript [text]; returns true when done. */
    fun heard(n: Int, text: String): Boolean {
        total += n
        if (text != said) {
            said = text
            lastWord = total
        }
        return when {
            total >= longestS * rate -> true
            said.isBlank() -> total >= noSpeechS * rate
            else -> total - lastWord >= pauseS * rate
        }
    }

    companion object {
        /** Tap-to-stop dictation: generous pause so thinking mid-sentence does not cut off. */
        fun tapped(rate: Int) = SpeechEnd(rate, noSpeechS = 10f, pauseS = 3.5f, longestS = 120f)
        /** Hands-free voice mode: a pause is the only way to finish an utterance. */
        fun handsFree(rate: Int) = SpeechEnd(rate, noSpeechS = 8f, pauseS = 2f, longestS = 120f)
    }
}
