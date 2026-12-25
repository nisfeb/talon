package io.nisfeb.talon.ui

import io.nisfeb.talon.util.takeWhole
import io.nisfeb.talon.ai.AgentImage
import io.nisfeb.talon.util.Log
import io.nisfeb.talon.util.nowMs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/*
 * Cross-platform hands-free voice conversation loop for Talon's Assistant
 * (ported from Reins's VoiceLoop). Works identically on Android, Desktop,
 * and iOS over [Speech] + [Dictation] + optional [GlassesCamera].
 *
 * Key invariants learned from Reins:
 *  - Never speak unasked: entering Assistant stays quiet until tapped or
 *    triggered by a headset button.
 *  - Long replies (>600 chars) are cut cleanly at ~400 chars on a sentence
 *    boundary ("There's more. Say more to hear it.").
 *  - Spoken commands control playback/pace/confirmation without reaching the model.
 *  - Spoken "look" / "what am I looking at?" captures a photo from Meta glasses
 *    and sends it directly with the question.
 *  - Night mode (screen off + Do Not Disturb) stays completely silent once
 *    [QUIET_GRACE_MS] passes after the user last spoke.
 */

/** Voice preferences read and updated by hands-free mode. */
interface VoicePrefs {
    val confirmBeforeSend: Boolean
    var voiceSpeed: Float
}

/** What hands-free mode is currently doing. */
enum class VoiceDoing { Idle, Speaking, Listening, Waiting }

/** Spoken commands intercepted before reaching the assistant model. */
enum class VoiceCommand { Send, Cancel, StartOver, Again, Skip, More, Slower, Faster, Stop }

/** Where in the voice conversation words were heard. */
enum class VoiceStage {
    /** Listening for the next message. */
    Talk,
    /** A long reply was cut short: "more" hears the rest. */
    More,
    /** A dictation was read back: "send" sends it. */
    Confirm,
}

private fun phrases(vararg p: String) = p.toSet()

private val TALK = mapOf(
    VoiceCommand.Again to phrases("read that again", "say that again", "repeat that", "read it again", "what was that", "come again"),
    VoiceCommand.Slower to phrases("slower", "slow down", "speak slower", "talk slower", "read slower"),
    VoiceCommand.Faster to phrases("faster", "speed up", "speak faster", "talk faster", "read faster"),
    VoiceCommand.Stop to phrases(
        "stop", "stop it", "stop listening", "stop talking", "quit listening", "that's all", "thats all",
        "that's it", "thats it", "that's it for now", "i'm done", "im done", "we're done", "were done", "all done",
        "done", "quiet", "be quiet", "shut up", "go to sleep", "hang up", "exit", "goodbye", "good bye", "bye",
        "never mind", "nevermind", "end conversation", "hands free off",
    ),
)
private val MORE = mapOf(
    VoiceCommand.More to phrases("more", "say more", "tell me more", "read more", "the rest", "read the rest", "yes", "yeah", "go on", "keep going", "continue"),
    VoiceCommand.Skip to phrases("skip", "skip it", "skip that", "no", "nope", "no thanks"),
)
private val CONFIRM = mapOf(
    VoiceCommand.Send to phrases("send", "send it", "send that", "yes", "yeah", "yep", "go ahead", "okay", "ok", "sure", "yes send it"),
    VoiceCommand.Cancel to phrases("cancel", "cancel that", "cancel it", "no", "nope", "don't send", "dont send", "don't send it", "never mind", "nevermind", "scratch that"),
    VoiceCommand.StartOver to phrases("start over", "start again", "say it again", "again", "redo", "try again"),
)

private val ALLOW_WORDS = phrases("allow", "yes", "yeah", "yep", "approve", "go ahead", "do it", "okay", "ok", "sure", "send", "send it")
private val DENY_WORDS = phrases("deny", "no", "nope", "cancel", "don't", "dont", "stop", "reject", "never mind", "nevermind")

private fun normalized(heard: String): String =
    heard.lowercase()
        .replace('\u2019', '\'')
        .replace(Regex("[^a-z0-9' ]"), " ")
        .split(Regex("\\s+"))
        .filter { it.isNotEmpty() }
        .joinToString(" ")
        .removePrefix("okay ")
        .removePrefix("ok ")
        .removePrefix("please ")
        .removeSuffix(" please")

/** The spoken command [heard] maps to at [stage], or null if it is a message. */
fun voiceCommand(heard: String, stage: VoiceStage = VoiceStage.Talk): VoiceCommand? {
    val s = normalized(heard)
    val table = when (stage) {
        VoiceStage.Talk -> TALK
        VoiceStage.More -> MORE + TALK
        VoiceStage.Confirm -> CONFIRM + TALK.filterKeys {
            it == VoiceCommand.Slower || it == VoiceCommand.Faster || it == VoiceCommand.Stop
        }
    }
    return table.entries.firstOrNull { s in it.value }?.key
}

/** Spoken allow/deny answer to a write-tool confirmation card; null if ambiguous. */
fun voicePermissionAnswer(heard: String): Boolean? = when (normalized(heard)) {
    in ALLOW_WORDS -> true
    in DENY_WORDS -> false
    else -> null
}

/** A reply longer than this is read as its gist, the rest on asking "more". */
const val LONG_REPLY_CHARS = 600

/** How much of a long reply is read before asking. */
const val REPLY_GIST_CHARS = 400

/** [text] as heard by ear: all of it, or for a long one its start and the rest held back. */
fun forEar(text: String, long: Int = LONG_REPLY_CHARS, head: Int = REPLY_GIST_CHARS): Pair<String, String?> {
    val t = text.trim()
    if (t.length <= long) return t to null
    val cut = t.substring(0, head)
    val end = Regex("[.!?](\\s|$)").findAll(cut).lastOrNull()?.range?.first
    val at = if (end != null && end >= head / 3) end + 1 else cut.lastIndexOf(' ').takeIf { it > 0 } ?: head
    return t.substring(0, at).trim() to t.substring(at).trim().takeIf { it.isNotEmpty() }
}

/** Pause before opening the microphone after TTS ends so our own voice isn't re-heard. */
const val HANDS_FREE_LISTEN_DELAY_MS = 350L

/** Longest single dictation before giving up. */
const val VOICE_LISTEN_MAX_MS = 120_000L

/** At night (screen off + DND), how long after the user last spoke a reply may still be read. */
const val QUIET_GRACE_MS = 2 * 60_000L

/** Pending confirmation awaiting spoken allow/deny. */
data class VoicePendingAction(val id: String, val summary: String)

/** Outcome of sending one spoken turn to the assistant. */
sealed interface VoiceTurnOutcome {
    data class Answer(val text: String) : VoiceTurnOutcome
    data class Error(val message: String) : VoiceTurnOutcome
}

/**
 * Accumulates streaming token deltas into complete spoken sentences so
 * [AssistantVoiceLoop] can start Piper/system TTS after the first sentence
 * instead of waiting for the entire response to finish.
 */
internal class SentenceBuffer(private val minChars: Int = 18) {
    private val buf = StringBuilder()

    fun push(delta: String): List<String> {
        if (delta.isEmpty()) return emptyList()
        buf.append(delta)
        val out = mutableListOf<String>()
        while (true) {
            val s = buf.toString()
            val breakAt = findBoundary(s) ?: break
            val raw = s.substring(0, breakAt).trim()
            buf.deleteRange(0, breakAt)
            if (raw.isNotEmpty()) {
                val spoken = speechText(raw, codeSaid = true).trim()
                if (spoken.isNotEmpty()) out += spoken
            }
        }
        return out
    }

    fun flush(): String? {
        val raw = buf.toString().trim()
        buf.clear()
        if (raw.isEmpty()) return null
        return speechText(raw, codeSaid = true).trim().takeIf { it.isNotEmpty() }
    }

    fun clear() {
        buf.clear()
    }

    private fun findBoundary(s: String): Int? {
        // Paragraph break always flushes once we have something meaningful.
        val para = s.indexOf("\n\n")
        if (para >= minChars) return para + 2
        // Sentence-ending punctuation followed by whitespace (avoiding abbreviations & numbered lists).
        for (i in minChars until s.length - 1) {
            val c = s[i]
            if ((c == '.' || c == '!' || c == '?') && s[i + 1].isWhitespace()) {
                if (c == '.' && isNonTerminalPeriod(s, i)) continue
                return i + 1
            }
        }
        return null
    }

    private fun isNonTerminalPeriod(s: String, dot: Int): Boolean {
        // Numbered list item like "1. " or "12. " at line/word start.
        var start = dot - 1
        while (start >= 0 && !s[start].isWhitespace()) start--
        val token = s.substring(start + 1, dot)
        if (token.isEmpty()) return false
        if (token.all { it.isDigit() } && (start < 0 || s[start] == '\n')) return true
        // Single-letter initial ("J. ") or common abbreviation ("Dr. ", "e.g. ").
        if (token.length == 1 && token[0].isUpperCase()) return true
        return token.lowercase() in ABBREVIATIONS
    }

    private companion object {
        val ABBREVIATIONS = setOf(
            "dr", "mr", "mrs", "ms", "prof", "sr", "jr", "st", "vs", "etc", "e.g", "i.e", "approx", "no",
        )
    }
}

/** Bridge between [AssistantVoiceLoop] and Talon's Assistant screen/session. */
interface AssistantVoiceDesk {
    /** Send a user turn (with optional images, e.g. from Meta glasses) and suspend until it completes. */
    suspend fun ask(text: String, images: List<AgentImage> = emptyList()): VoiceTurnOutcome

    /** Streaming variant that emits incremental assistant text deltas as tokens arrive. */
    suspend fun askStreaming(
        text: String,
        images: List<AgentImage> = emptyList(),
        onStepReset: () -> Unit = {},
        onTextDelta: (String) -> Unit,
    ): VoiceTurnOutcome = ask(text, images)

    /** Current pending write confirmation, if any, observed while a turn is running. */
    val pending: StateFlow<VoicePendingAction?>

    /** Answer the pending write confirmation. */
    fun answerPending(allow: Boolean)
}

/**
 * Host-scoped cross-platform hands-free conversation engine for Talon's Assistant.
 */
class AssistantVoiceLoop(
    private val desk: AssistantVoiceDesk,
    private val speech: Speech,
    private val dictation: Dictation,
    private val prefs: VoicePrefs,
    private val scope: CoroutineScope,
    private val night: () -> Boolean = { false },
    private val clock: () -> Long = { nowMs() },
    private val glasses: GlassesCamera? = null,
    private val listenDelayMs: Long = HANDS_FREE_LISTEN_DELAY_MS,
) {
    private val _doing = MutableStateFlow(VoiceDoing.Idle)
    val doing: StateFlow<VoiceDoing> = _doing

    private val _heard = MutableStateFlow("")
    val heard: StateFlow<String> = _heard

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running

    private var job: Job? = null
    private var lastReplies: List<String> = emptyList()
    private var more: List<String> = emptyList()
    private var lastAsked = Long.MIN_VALUE / 2

    /** Headset tap or Voice button tap: toggle/barge-in/finish cleanly. */
    fun tap() {
        lastAsked = clock()
        val d = dictation.state.value
        when {
            speech.speaking.value -> quiet()
            d is DictationState.Listening && _heard.value.isBlank() -> quiet()
            d is DictationState.Listening -> dictation.stop()
            d.active -> quiet()
            _running.value -> quiet()
            else -> start()
        }
    }

    /** Start a hands-free conversation turn (never called automatically on screen open). */
    fun start() {
        lastAsked = clock()
        launch { converse() }
    }

    /** Stop speaking, listening, and the voice loop immediately. */
    fun quiet() {
        job?.cancel()
        job = null
        _running.value = false
        _doing.value = VoiceDoing.Idle
        _heard.value = ""
        more = emptyList()
        speech.stop()
        if (dictation.state.value.active) dictation.cancel()
    }

    private fun launch(block: suspend () -> Unit) {
        job?.cancel()
        if (dictation.state.value.active) dictation.cancel()
        val me = scope.launch(start = CoroutineStart.LAZY) {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Log.w(TAG, "voice loop failed: ${t.message ?: t}")
                speech.cue(Cue.Error)
            } finally {
                if (job === coroutineContext[Job]) {
                    job = null
                    _running.value = false
                    _doing.value = VoiceDoing.Idle
                    _heard.value = ""
                }
            }
        }
        job = me
        _running.value = true
        me.start()
    }

    private fun hushed(): Boolean = night() && clock() - lastAsked > QUIET_GRACE_MS

    private suspend fun say(text: String) {
        if (text.isBlank()) return
        _doing.value = VoiceDoing.Speaking
        speech.sayAndWait(text)
        _doing.value = VoiceDoing.Idle
    }

    private suspend fun listen(): String? {
        if (listenDelayMs > 0) delay(listenDelayMs)
        if (withTimeoutOrNull(3_000) { dictation.state.first { !it.active } } == null) return null
        _heard.value = ""
        _doing.value = VoiceDoing.Listening
        val got = CompletableDeferred<String>()
        dictation.start(onPartial = { _heard.value = it }, onFinal = { got.complete(it) }, handsFree = true)
        if (!got.isCompleted) {
            if (!dictation.state.value.active) {
                if (withTimeoutOrNull(5_000) { dictation.state.first { it.active } } == null && !got.isCompleted) {
                    _doing.value = VoiceDoing.Idle
                    return null
                }
            }
            if (!got.isCompleted && dictation.state.value.active) {
                if (withTimeoutOrNull(VOICE_LISTEN_MAX_MS) { dictation.state.first { !it.active } } == null) {
                    dictation.cancel()
                    _doing.value = VoiceDoing.Idle
                    return null
                }
            }
        }
        _doing.value = VoiceDoing.Idle
        val words = if (got.isCompleted) got.await().trim() else ""
        if (words.isNotEmpty()) lastAsked = clock()
        return words.takeIf { it.isNotEmpty() }
    }

    private suspend fun converse() {
        more = emptyList()
        while (true) {
            val heard = listen() ?: return
            if (more.isNotEmpty()) {
                val rest = more
                more = emptyList()
                when (voiceCommand(heard, VoiceStage.More)) {
                    VoiceCommand.More -> {
                        readList(rest)
                        speech.cue(Cue.Done)
                        continue
                    }
                    VoiceCommand.Skip -> continue
                    else -> Unit
                }
            }
            when (voiceCommand(heard)) {
                VoiceCommand.Again -> { readAgain(); continue }
                VoiceCommand.Slower -> { pace(-1); continue }
                VoiceCommand.Faster -> { pace(1); continue }
                VoiceCommand.Stop -> { say("Okay."); return }
                else -> Unit
            }
            val looked = lookVoiceTurn(heard)
            if (looked != null) {
                if (!handleLook(looked)) return
                continue
            }
            val text = if (prefs.confirmBeforeSend) {
                when (val c = confirmDraft(heard)) {
                    is Confirmed.Send -> c.text
                    Confirmed.Cancelled -> { say("Cancelled."); continue }
                    Confirmed.Silence -> { say("Not sent."); return }
                }
            } else heard

            if (!sendAndSpeak(text, emptyList())) return
        }
    }

    private suspend fun handleLook(prompt: String): Boolean {
        val cam = glasses?.takeIf { it.available }
        if (cam == null) {
            say("There's no glasses camera here.")
            return true
        }
        say("Looking.")
        val bytes = cam.capture(interactive = false).getOrElse { e ->
            say("No picture: ${e.message ?: "the glasses didn't answer"}.")
            return true
        }
        return sendAndSpeak(prompt, listOf(AgentImage("image/jpeg", bytes, "glasses.jpg")))
    }

    private suspend fun sendAndSpeak(text: String, images: List<AgentImage>): Boolean {
        speech.cue(Cue.Sent)
        _doing.value = VoiceDoing.Waiting
        // Watch for write-tool confirmation prompts concurrently while the assistant runs.
        val askedIds = mutableSetOf<String>()
        val pendingWatcher = scope.launch {
            desk.pending.collect { p ->
                if (p == null || !askedIds.add(p.id)) return@collect
                if (hushed()) return@collect
                askPermissionAloud(p)
            }
        }
        val sentenceBuf = SentenceBuffer()
        var streamedChars = 0
        var streamedAny = false
        val overflow = StringBuilder()
        val outcome = try {
            desk.askStreaming(
                text = text,
                images = images,
                onStepReset = {
                    // Tool calls are about to run: drop any un-flushed preamble fragment so it
                    // never glues onto the final answer, and give the final answer a fresh gist budget.
                    sentenceBuf.clear()
                    overflow.clear()
                    streamedChars = 0
                },
            ) { delta ->
                if (hushed() || desk.pending.value != null) return@askStreaming
                for (sentence in sentenceBuf.push(delta)) {
                    if (streamedChars < REPLY_GIST_CHARS) {
                        streamedAny = true
                        streamedChars += sentence.length
                        _doing.value = VoiceDoing.Speaking
                        speech.enqueue(sentence)
                    } else {
                        if (overflow.isNotEmpty()) overflow.append(' ')
                        overflow.append(sentence)
                    }
                }
            }
        } finally {
            pendingWatcher.cancel()
        }
        return when (outcome) {
            is VoiceTurnOutcome.Error -> {
                if (streamedAny) speech.stop()
                if (hushed()) return false
                speech.cue(Cue.Error)
                say("That didn't work: ${outcome.message.takeWhole(180)}")
                false
            }
            is VoiceTurnOutcome.Answer -> {
                val spoken = speechText(outcome.text, codeSaid = true)
                if (spoken.isBlank()) {
                    speech.cue(Cue.Done)
                    return true
                }
                lastReplies = listOf(spoken)
                if (hushed()) {
                    Log.i(TAG, "hushed (screen off + DND): reply kept for 'read that again'")
                    return false
                }
                if (streamedAny) {
                    val tail = sentenceBuf.flush()
                    if (tail != null) {
                        if (overflow.isEmpty() && streamedChars + tail.length <= LONG_REPLY_CHARS) {
                            speech.enqueue(tail)
                        } else {
                            if (overflow.isNotEmpty()) overflow.append(' ')
                            overflow.append(tail)
                        }
                    }
                    withTimeoutOrNull(5 * 60_000L) { speech.speaking.first { !it } }
                    _doing.value = VoiceDoing.Idle
                    val restText = overflow.toString().trim()
                    if (restText.isNotEmpty()) {
                        more = listOf(restText)
                        say("There's more. Say more to hear it.")
                    }
                } else {
                    val (head, rest) = forEar(spoken)
                    say(head)
                    if (rest != null) {
                        more = listOf(rest)
                        say("There's more. Say more to hear it.")
                    }
                }
                speech.cue(Cue.Done)
                true
            }
        }
    }

    private suspend fun askPermissionAloud(p: VoicePendingAction) {
        speech.cue(Cue.NeedsYou)
        for (again in listOf(false, true)) {
            say(if (!again) "${p.summary}. Say allow or deny." else "Allow or deny?")
            if (desk.pending.value?.id != p.id) return
            val h = listen() ?: break
            if (desk.pending.value?.id != p.id) return
            val allow = voicePermissionAnswer(h) ?: continue
            desk.answerPending(allow)
            say(if (allow) "Allowed." else "Denied.")
            return
        }
        say("Answer on the screen.")
    }

    private sealed interface Confirmed {
        data class Send(val text: String) : Confirmed
        data object Cancelled : Confirmed
        data object Silence : Confirmed
    }

    private suspend fun confirmDraft(heard: String): Confirmed {
        var text = heard
        var first = true
        while (true) {
            say(if (first) "$text. Say send, cancel, or say it again." else "$text. Send it?")
            first = false
            val h = listen() ?: return Confirmed.Silence
            when (voiceCommand(h, VoiceStage.Confirm)) {
                VoiceCommand.Send -> return Confirmed.Send(text)
                VoiceCommand.Cancel -> return Confirmed.Cancelled
                VoiceCommand.Stop -> return Confirmed.Silence
                VoiceCommand.StartOver -> {
                    say("Go ahead.")
                    text = listen() ?: return Confirmed.Silence
                }
                VoiceCommand.Slower -> pace(-1)
                VoiceCommand.Faster -> pace(1)
                else -> text = h
            }
        }
    }

    private suspend fun readList(texts: List<String>) {
        if (texts.isEmpty()) return
        _doing.value = VoiceDoing.Speaking
        texts.forEach { speech.enqueue(it) }
        withTimeoutOrNull(5 * 60_000L) { speech.speaking.first { !it } }
        _doing.value = VoiceDoing.Idle
    }

    private suspend fun readAgain() {
        if (lastReplies.isEmpty()) say("Nothing to read yet.") else readList(lastReplies)
    }

    private suspend fun pace(step: Int) {
        if (!speech.paced) {
            say("This voice's speed can't be changed here.")
            return
        }
        val speeds = VOICE_SPEEDS.map { it.first }
        val now = speeds.indexOfFirst { it >= prefs.voiceSpeed }.takeIf { it >= 0 } ?: speeds.lastIndex
        val to = (now + step).coerceIn(speeds.indices)
        if (to == now) {
            say(if (step < 0) "That's the slowest." else "That's the fastest.")
            return
        }
        prefs.voiceSpeed = speeds[to]
        say(if (step < 0) "Slower." else "Faster.")
    }

    private companion object {
        const val TAG = "AssistantVoiceLoop"
    }
}

/**
 * Host-scoped [AssistantVoiceDesk] proxy that outlives [io.nisfeb.talon.ui.screens.AssistantScreen].
 *
 * The active screen binds its live desk while composed, and the most recently bound desk
 * remains usable after navigating away so hands-free voice stays active across tabs and
 * screens. If a voice turn starts before a desk has ever bound (e.g. starting voice directly
 * from Home), [onNeedDesk] can open Assistant and [HostVoiceDesk] waits up to [deskTimeoutMs]
 * for the desk to attach before failing cleanly.
 */
class HostVoiceDesk(
    private val scope: CoroutineScope,
    private val onNeedDesk: (() -> Unit)? = null,
    private val deskTimeoutMs: Long = 5_000L,
) : AssistantVoiceDesk {
    private val delegate = MutableStateFlow<AssistantVoiceDesk?>(null)
    private val _pending = MutableStateFlow<VoicePendingAction?>(null)
    override val pending: StateFlow<VoicePendingAction?> = _pending
    private var pendingJob: Job? = null

    val hasDesk: Boolean get() = delegate.value != null

    /** Bind or refresh the active desk without interrupting an in-flight voice loop. */
    fun bind(desk: AssistantVoiceDesk) {
        if (delegate.value === desk) return
        delegate.value = desk
        pendingJob?.cancel()
        _pending.value = desk.pending.value
        pendingJob = scope.launch {
            desk.pending.collect { _pending.value = it }
        }
    }

    /** Detach the bound desk when the host ship session itself is disposed. */
    fun clear() {
        pendingJob?.cancel()
        pendingJob = null
        delegate.value = null
        _pending.value = null
    }

    private suspend fun resolveDesk(): AssistantVoiceDesk? {
        delegate.value?.let { return it }
        onNeedDesk?.invoke()
        return withTimeoutOrNull(deskTimeoutMs) { delegate.first { it != null } }
    }

    override suspend fun ask(text: String, images: List<AgentImage>): VoiceTurnOutcome {
        val d = resolveDesk() ?: return VoiceTurnOutcome.Error("Assistant is not ready yet.")
        return d.ask(text, images)
    }

    override suspend fun askStreaming(
        text: String,
        images: List<AgentImage>,
        onStepReset: () -> Unit,
        onTextDelta: (String) -> Unit,
    ): VoiceTurnOutcome {
        val d = resolveDesk() ?: return VoiceTurnOutcome.Error("Assistant is not ready yet.")
        return d.askStreaming(text, images, onStepReset, onTextDelta)
    }

    override fun answerPending(allow: Boolean) {
        delegate.value?.answerPending(allow)
    }
}

/**
 * Host-scoped hands-free voice controller shared across Home, Assistant, and the app shell.
 */
interface VoiceController {
    val running: StateFlow<Boolean>
    val doing: StateFlow<VoiceDoing>
    val heard: StateFlow<String>
    val hasDesk: Boolean

    fun bindDesk(desk: AssistantVoiceDesk)
    fun start()
    fun tap()
    fun stop()
}

/**
 * Concrete host-scoped [VoiceController] pairing a rebindable [HostVoiceDesk] with an
 * [AssistantVoiceLoop] owned by the ship/host scope rather than a single screen composition.
 */
class HostVoiceController(
    speech: Speech,
    dictation: Dictation,
    prefs: VoicePrefs,
    scope: CoroutineScope,
    night: () -> Boolean = { false },
    clock: () -> Long = { nowMs() },
    glasses: GlassesCamera? = null,
    listenDelayMs: Long = HANDS_FREE_LISTEN_DELAY_MS,
    onNeedDesk: (() -> Unit)? = null,
    deskTimeoutMs: Long = 5_000L,
) : VoiceController {
    val desk = HostVoiceDesk(
        scope = scope,
        onNeedDesk = onNeedDesk,
        deskTimeoutMs = deskTimeoutMs,
    )
    val loop = AssistantVoiceLoop(
        desk = desk,
        speech = speech,
        dictation = dictation,
        prefs = prefs,
        scope = scope,
        night = night,
        clock = clock,
        glasses = glasses,
        listenDelayMs = listenDelayMs,
    )

    override val running: StateFlow<Boolean> get() = loop.running
    override val doing: StateFlow<VoiceDoing> get() = loop.doing
    override val heard: StateFlow<String> get() = loop.heard
    override val hasDesk: Boolean get() = desk.hasDesk

    override fun bindDesk(desk: AssistantVoiceDesk) = this.desk.bind(desk)

    override fun start() = loop.start()

    override fun tap() = loop.tap()

    override fun stop() = loop.quiet()

    fun dispose() {
        loop.quiet()
        desk.clear()
    }
}
