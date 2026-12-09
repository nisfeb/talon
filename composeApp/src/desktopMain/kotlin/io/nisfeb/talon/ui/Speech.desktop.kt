package io.nisfeb.talon.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File

/**
 * Fallback OS speech command when the bundled Piper voice isn't present.
 * [argv] is fixed and text goes only on stdin so nothing can become an arg.
 */
internal data class SpeechCommand(val argv: List<String>, val stop: List<String>? = null)

internal fun speechCommand(os: String, onPath: (String) -> Boolean): SpeechCommand? {
    val o = os.lowercase()
    return when {
        o.contains("win") -> SpeechCommand(
            listOf(
                "powershell", "-NoProfile", "-NonInteractive", "-Command",
                "Add-Type -AssemblyName System.Speech; " +
                    "(New-Object System.Speech.Synthesis.SpeechSynthesizer).Speak([Console]::In.ReadToEnd())",
            ),
        )
        o.contains("mac") -> if (onPath("say")) SpeechCommand(listOf("say", "-f", "-")) else null
        onPath("espeak-ng") -> SpeechCommand(listOf("espeak-ng", "--stdin"))
        onPath("espeak") -> SpeechCommand(listOf("espeak", "--stdin"))
        onPath("spd-say") -> SpeechCommand(listOf("spd-say", "-w", "-e"), stop = listOf("spd-say", "-S"))
        else -> null
    }
}

internal class CommandSpeech(
    private val cmd: SpeechCommand,
    private val start: (List<String>) -> Process = { ProcessBuilder(it).redirectErrorStream(true).start() },
) : Speech {
    override val available = true
    private val _speaking = MutableStateFlow(false)
    override val speaking: StateFlow<Boolean> = _speaking
    private val lock = Any()
    private var proc: Process? = null
    private var gen = 0L
    private var waiting = 0
    private val worker = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "talon-speech").apply { isDaemon = true }
    }

    override fun speak(text: String) {
        stop()
        enqueue(text)
    }

    private fun done(g: Long) = synchronized(lock) {
        if (gen == g && --waiting == 0) _speaking.value = false
    }

    override fun enqueue(text: String) {
        if (text.isBlank()) return
        val g = synchronized(lock) { waiting++; gen }
        _speaking.value = true
        worker.execute {
            if (synchronized(lock) { gen != g }) return@execute
            val p = runCatching { start(cmd.argv) }.getOrNull()
            val live = synchronized(lock) { (gen == g).also { if (it) proc = p } }
            if (p == null || !live) {
                p?.destroy()
                done(g)
                return@execute
            }
            runCatching {
                p.outputStream.use { it.write(text.toByteArray()) }
                p.inputStream.readAllBytes()
                p.waitFor()
            }
            synchronized(lock) { if (proc === p) proc = null }
            done(g)
        }
    }

    override fun cue(cue: Cue) = Earcon.play(cue)

    override fun stop() {
        val p = synchronized(lock) {
            gen++
            waiting = 0
            proc.also { proc = null }
        }
        val wasSpeaking = _speaking.value
        _speaking.value = false
        p?.destroy()
        if (wasSpeaking || p != null) {
            cmd.stop?.let { s -> worker.execute { runCatching { start(s).waitFor() } } }
        }
    }
}

private fun onPath(name: String): Boolean =
    System.getenv("PATH").orEmpty().split(File.pathSeparator).any { File(it, name).canExecute() }

@Composable
actual fun rememberSpeech(voiceSpeed: () -> Float): Speech? {
    val speech = remember {
        BuiltInVoice(voiceSpeed).takeIf { it.present }
            ?: speechCommand(System.getProperty("os.name").orEmpty(), ::onPath)?.let { CommandSpeech(it) }
    }
    DisposableEffect(speech) {
        onDispose { (speech as? BuiltInVoice)?.shutdown() ?: speech?.stop() }
    }
    return speech
}

@Composable
actual fun rememberHeadsetTaps(on: Boolean): Flow<Unit>? {
    val isLinux = remember { System.getProperty("os.name").orEmpty().lowercase().contains("linux") }
    if (!isLinux) return null
    val taps = remember { MutableSharedFlow<Unit>(extraBufferCapacity = 4, onBufferOverflow = BufferOverflow.DROP_OLDEST) }
    DisposableEffect(on) {
        val player = if (on) MprisPlayer { taps.tryEmit(Unit) }.also { it.start() } else null
        onDispose { player?.stop() }
    }
    return if (on) taps else null
}

@Composable
actual fun rememberQuietNow(): () -> Boolean = remember { { false } }

@Composable
actual fun rememberHandsFreeBackground(active: Boolean) {}
