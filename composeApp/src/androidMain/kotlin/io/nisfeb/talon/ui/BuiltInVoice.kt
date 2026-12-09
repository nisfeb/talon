package io.nisfeb.talon.ui

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.SystemClock
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import io.nisfeb.talon.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.LinkedBlockingQueue
import kotlin.concurrent.thread

/**
 * Talon's built-in offline voice on Android (works on GrapheneOS and any
 * phone without a system TTS engine): sherpa-onnx running Piper's hfc_male
 * from APK assets (`tts/`). One thread synthesizes sentence N+1 while another
 * plays sentence N, with instant flush on stop/barge-in. Ported from Reins.
 */
internal class BuiltInVoice(
    private val context: Context,
    /** Playback speed read per sentence (1.0 is natural). */
    private val speed: () -> Float = { 1.0f },
) : Speech {
    val present: Boolean = runCatching { context.assets.open("tts/tokens.txt").close(); true }.getOrDefault(false)
    override val available: Boolean get() = present
    override val paced: Boolean get() = true

    private val _speaking = MutableStateFlow(false)
    override val speaking: StateFlow<Boolean> = _speaking
    private val focusJob = VoiceFocus.follow(context, speaking)

    private val lock = Any()
    private var run = 0L
    private var pending = 0
    private val texts = LinkedBlockingQueue<Pair<Long, String>>()
    private val sounds = LinkedBlockingQueue<Pair<Long, FloatArray>>()
    private var started = false
    @Volatile private var closed = false

    @Volatile private var engine: OfflineTts? = null
    @Volatile private var known: Set<String> = emptySet()
    @Volatile private var track: AudioTrack? = null
    @Volatile private var rate = 22050
    private var onLink = false

    private fun newTrack(link: Boolean): AudioTrack {
        onLink = link
        val attrs = AudioAttributes.Builder()
            .setUsage(if (link) AudioAttributes.USAGE_VOICE_COMMUNICATION else AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        return AudioTrack.Builder()
            .setAudioAttributes(attrs)
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .setSampleRate(rate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
            )
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(
                maxOf(
                    AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT),
                    rate / 5 * 4,
                ),
            )
            .build()
            .also { it.play() }
    }

    private fun trackNow(): AudioTrack? {
        val t = track ?: return null
        if (HeadsetRoute.held == onLink) return t
        runCatching { t.pause(); t.flush(); t.release() }
        return newTrack(HeadsetRoute.held).also { track = it }
    }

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
        if (flush) track?.let { t -> runCatching { t.pause(); t.flush(); t.play() } }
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

    override fun cue(cue: Cue) { Earcon.play(cue) }

    override fun stop() {
        synchronized(lock) {
            run++
            pending = 0
            texts.clear()
            sounds.clear()
            _speaking.value = false
        }
        track?.let { t -> runCatching { t.pause(); t.flush(); t.play() } }
    }

    fun shutdown() {
        stop()
        focusJob?.cancel()
        closed = true
        texts.put(-1L to "")
        sounds.put(-1L to FloatArray(0))
    }

    private fun load(): OfflineTts? {
        engine?.let { return it }
        val t0 = SystemClock.elapsedRealtime()
        val e = runCatching {
            OfflineTts(
                context.assets,
                OfflineTtsConfig(
                    model = OfflineTtsModelConfig(
                        vits = OfflineTtsVitsModelConfig(
                            model = "tts/voice.onnx",
                            lexicon = "tts/lexicon.txt",
                            tokens = "tts/tokens.txt",
                        ),
                        numThreads = THREADS,
                    ),
                ),
            )
        }.onFailure { Log.w(TAG, "voice couldn't load: ${it.message ?: it}") }.getOrNull() ?: return null
        known = runCatching {
            context.assets.open("tts/lexicon.txt").bufferedReader().useLines { lines ->
                lines.filter { !it.startsWith("#") }
                    .mapNotNull { it.substringBefore(" || ", "").takeIf { w -> w.isNotEmpty() } }
                    .toHashSet()
            }
        }.getOrDefault(emptySet())
        rate = e.sampleRate()
        track = newTrack(HeadsetRoute.held)
        Log.i(TAG, "voice loaded in ${SystemClock.elapsedRealtime() - t0} ms, ${known.size} words")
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
        var written = 0L
        while (true) {
            val (r, samples) = sounds.take()
            if (closed) break
            val t = trackNow()
            try {
                if (t == null || !current(r)) continue
                if (t.playbackHeadPosition == 0) written = 0
                var at = 0
                while (at < samples.size && current(r)) {
                    val n = t.write(samples, at, minOf(SLICE, samples.size - at), AudioTrack.WRITE_BLOCKING)
                    if (n <= 0) break
                    at += n
                    written += n
                }
                if (synchronized(lock) { r == run && pending == 1 }) {
                    val until = SystemClock.elapsedRealtime() + 2_000
                    while (current(r) && (t.playbackHeadPosition.toLong() and 0xffffffffL) < written && SystemClock.elapsedRealtime() < until) {
                        Thread.sleep(20)
                    }
                }
            } catch (e: Throwable) {
                Log.w(TAG, "voice playback failed: ${e.message ?: e}")
            } finally {
                done(r)
            }
        }
        runCatching { track?.release() }
    }

    private companion object {
        const val TAG = "BuiltInVoice"
        const val THREADS = 3
        const val SLICE = 2048
    }
}
