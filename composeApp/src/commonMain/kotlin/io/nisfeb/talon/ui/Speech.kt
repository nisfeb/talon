package io.nisfeb.talon.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.staticCompositionLocalOf
import io.nisfeb.talon.ai.DictationSpeech
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** Reading a message aloud. [available] false hides "Read aloud" controls. */
interface Speech {
    val available: Boolean

    /** True while something is being read. */
    val speaking: StateFlow<Boolean>

    /** Read [text] (plain, already from [speechText]), replacing anything being read. */
    fun speak(text: String)

    /** Read [text] after whatever is being read or waiting; a [stop] or [speak] drops what waits. */
    fun enqueue(text: String)

    fun stop()

    /** Whether its pace follows the voice speed setting. */
    val paced: Boolean get() = false

    /** Sound [cue]'s short tone, where the platform has tones. */
    fun cue(cue: Cue) {}
}

/** The short tones hands-free sounds instead of words. */
enum class Cue {
    /** The microphone is live: speak now. */
    Listening,
    /** A dictated message went. */
    Sent,
    /** The assistant's turn is over. */
    Done,
    /** Something needs an answer (confirmation / permission). */
    NeedsYou,
    /** The microphone or the voice failed. */
    Error,
}

/** The app's speech engine, if this platform has any; null or unavailable hides TTS controls. */
val LocalSpeech = staticCompositionLocalOf<Speech?> { null }

/** Shared mutable voice playback speed read by [rememberSpeech] and updated by VoiceLoop / settings. */
val LocalVoiceSpeed = staticCompositionLocalOf<MutableState<Float>> { mutableStateOf(1.0f) }

/** This platform's speech engine, released when it leaves composition; null when unavailable. */
@Composable
expect fun rememberSpeech(voiceSpeed: () -> Float = { 1.0f }): Speech?

/** Headset play/pause taps while hands-free [on] is active; null where unsupported. */
@Composable
expect fun rememberHeadsetTaps(on: Boolean): Flow<Unit>?

/** Whether the device should keep quiet now (e.g. screen off + Do Not Disturb). */
@Composable
expect fun rememberQuietNow(): () -> Boolean

/** Platform hook while hands-free voice mode is active (Bluetooth mic routing + Android screen-off FGS). */
@Composable
expect fun rememberHandsFreeBackground(active: Boolean)

/** Available voice playback speeds for the pace control & spoken commands. */
val VOICE_SPEEDS: List<Pair<Float, String>> = listOf(
    0.85f to "0.85×",
    1.0f to "1.0×",
    1.15f to "1.15×",
    1.3f to "1.3×",
    1.5f to "1.5×",
)

/** Speak [text] and suspend until playback finishes or times out. */
suspend fun Speech.sayAndWait(text: String, timeoutMs: Long = 5 * 60_000L) =
    saySpeechAndWait(this, text, timeoutMs)

suspend fun saySpeechAndWait(speech: Speech, text: String, timeoutMs: Long = 5 * 60_000L) {
    if (!speech.available || text.isBlank()) return
    speech.speak(text)
    // Real engines flip speaking=true synchronously (or within a few ms on iOS dispatch_async).
    if (!speech.speaking.value) {
        withTimeoutOrNull(100L) { speech.speaking.first { it } }
    }
    if (speech.speaking.value) {
        withTimeoutOrNull(timeoutMs) { speech.speaking.first { !it } }
    }
}

private val TERMINAL = setOf('.', '!', '?', ':', ';')
private val UNDERSCORE_EMPHASIS = Regex("""(?<![\w])_(\S(?:[^_]*\S)?)_(?![\w])""")
private val INLINE_LINK = Regex("""\[([^\]]+)]\(([^)]+)\)""")
private val INLINE_BOLD = Regex("""\*\*(.+?)\*\*""")
private val INLINE_ITALIC = Regex("""(?<!\*)\*(?!\*)(.+?)(?<!\*)\*(?!\*)""")
private val INLINE_CODE = Regex("""`([^`]+)`""")

internal fun inlinePlain(src: String): String {
    var s = INLINE_LINK.replace(src) { it.groupValues[1] }
    s = INLINE_BOLD.replace(s) { it.groupValues[1] }
    s = INLINE_ITALIC.replace(s) { it.groupValues[1] }
    s = INLINE_CODE.replace(s) { it.groupValues[1] }
    return s
}

/**
 * A message's markdown as words to say: code blocks left out (or with
 * [codeSaid], named by their size and language), inline markup dropped,
 * ISO dates/times expanded via [DictationSpeech.expandDates], and headings
 * or list items ended as sentences, all on one line.
 */
fun speechText(md: String, codeSaid: Boolean = false): String {
    val parts = parseMarkdownBlocks(md).mapNotNull { b ->
        when (b) {
            is MdBlock.Code -> if (codeSaid) codeMention(b) else null
            is MdBlock.Heading -> sentence(inlinePlain(b.text))
            is MdBlock.Bullet -> sentence(inlinePlain(b.text))
            is MdBlock.Ordered -> sentence(inlinePlain(b.text))
            is MdBlock.Paragraph -> inlinePlain(b.text)
        }
    }
    val plain = UNDERSCORE_EMPHASIS.replace(parts.joinToString(" ")) { it.groupValues[1] }
        .replace(Regex("\\s+"), " ").trim()
    return DictationSpeech.times(DictationSpeech.dates(plain))
}

private val LANGUAGES = mapOf(
    "kt" to "Kotlin", "kotlin" to "Kotlin", "kts" to "Kotlin",
    "ts" to "TypeScript", "typescript" to "TypeScript", "tsx" to "TypeScript",
    "js" to "JavaScript", "javascript" to "JavaScript",
    "py" to "Python", "python" to "Python",
    "sh" to "shell", "bash" to "shell", "shell" to "shell", "zsh" to "shell", "console" to "shell",
    "hoon" to "Hoon", "json" to "JSON", "yaml" to "YAML", "yml" to "YAML",
    "go" to "Go", "rust" to "Rust", "rs" to "Rust", "diff" to "diff",
    "sql" to "SQL", "html" to "HTML", "css" to "CSS", "java" to "Java",
    "c" to "C", "cpp" to "C plus plus", "toml" to "TOML", "xml" to "XML",
    "md" to "markdown", "markdown" to "markdown", "text" to "text", "txt" to "text",
)

/** A code block as said aloud: "A 20 line Kotlin block." */
internal fun codeMention(code: MdBlock.Code): String {
    val n = code.text.lines().size
    val lang = code.lang.lowercase().let {
        LANGUAGES[it] ?: it.takeIf { l -> l.isNotEmpty() && l.all { c -> c.isLetter() } }
    } ?: "code"
    return if (n == 1) "A one line $lang block." else "A $n line $lang block."
}

private fun sentence(s: String): String {
    val t = s.trim()
    return if (t.isEmpty() || t.last() in TERMINAL) t else "$t."
}

/**
 * [text] in pieces of at most [max] characters for a speech engine:
 * whole sentences where they fit, else whole words, and a word longer
 * than [max] cut.
 */
fun speechChunks(text: String, max: Int): List<String> {
    val words = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.flatMap { it.chunked(max) }
    val out = mutableListOf<String>()
    val cur = StringBuilder()
    for (w in words) {
        if (cur.isNotEmpty() && cur.length + 1 + w.length > max) {
            out.add(cur.toString())
            cur.clear()
        }
        if (cur.isNotEmpty()) cur.append(' ')
        cur.append(w)
        if (w.last() in setOf('.', '!', '?')) {
            out.add(cur.toString())
            cur.clear()
        }
    }
    if (cur.isNotEmpty()) out.add(cur.toString())
    return out
}
