package io.nisfeb.talon.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import io.nisfeb.talon.notify.IosVoipBridge
import io.nisfeb.talon.util.Log
import io.nisfeb.talon.util.toNSData
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCObjectVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import platform.AVFAudio.AVAudioPlayer
import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.AVAudioSessionCategoryPlayback
import platform.AVFAudio.AVSpeechBoundary
import platform.AVFAudio.AVSpeechSynthesizer
import platform.AVFAudio.AVSpeechSynthesizerDelegateProtocol
import platform.AVFAudio.AVSpeechUtterance
import platform.AVFAudio.AVSpeechUtteranceDefaultSpeechRate
import platform.AVFAudio.AVSpeechUtteranceMaximumSpeechRate
import platform.AVFAudio.AVSpeechUtteranceMinimumSpeechRate
import platform.AVFAudio.setActive
import platform.Foundation.NSError
import platform.darwin.NSObject
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

/**
 * iOS speech synthesis backed by Apple's built-in [AVSpeechSynthesizer]
 * (zero binary size overhead), with synthesized in-memory PCM WAV earcons
 * played through [AVAudioPlayer]. Never alters [AVAudioSession] or sounds
 * earcons while a VoIP call is active ([IosVoipBridge.callLive]).
 */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
private class IosSpeech(
    private val voiceSpeed: () -> Float = { 1.0f },
) : Speech {
    override val available: Boolean = true
    override val paced: Boolean = true

    private val _speaking = MutableStateFlow(false)
    override val speaking: StateFlow<Boolean> = _speaking

    private val synth = AVSpeechSynthesizer()
    private var cuePlayer: AVAudioPlayer? = null
    private val cueWavCache = mutableMapOf<Cue, ByteArray>()
    private val delegate = object : NSObject(), AVSpeechSynthesizerDelegateProtocol {
        override fun speechSynthesizer(
            synthesizer: AVSpeechSynthesizer,
            didFinishSpeechUtterance: AVSpeechUtterance,
        ) {
            dispatch_async(dispatch_get_main_queue()) {
                if (!synthesizer.isSpeaking()) _speaking.value = false
            }
        }
    }

    init {
        synth.delegate = delegate
    }

    private fun add(text: String, flush: Boolean) {
        val chunks = speechChunks(text, 400)
        if (chunks.isEmpty()) {
            if (flush) stop()
            return
        }
        dispatch_async(dispatch_get_main_queue()) {
            if (!IosVoipBridge.callLive.value) {
                runCatching {
                    val session = AVAudioSession.sharedInstance()
                    session.setCategory(AVAudioSessionCategoryPlayback, null)
                    session.setActive(true, null)
                }
            }
            if (flush) synth.stopSpeakingAtBoundary(AVSpeechBoundary.AVSpeechBoundaryImmediate)
            _speaking.value = true
            val rate = (AVSpeechUtteranceDefaultSpeechRate * voiceSpeed())
                .coerceIn(AVSpeechUtteranceMinimumSpeechRate, AVSpeechUtteranceMaximumSpeechRate)
            for (chunk in chunks) {
                val u = AVSpeechUtterance.speechUtteranceWithString(chunk)
                u.rate = rate
                synth.speakUtterance(u)
            }
        }
    }

    override fun speak(text: String) = add(text, flush = true)

    override fun enqueue(text: String) {
        if (text.isNotBlank()) add(text, flush = false)
    }

    override fun cue(cue: Cue) {
        if (IosVoipBridge.callLive.value) return
        dispatch_async(dispatch_get_main_queue()) {
            if (IosVoipBridge.callLive.value) return@dispatch_async
            runCatching {
                val session = AVAudioSession.sharedInstance()
                session.setCategory(AVAudioSessionCategoryPlayback, null)
                session.setActive(true, null)
            }
            val wav = cueWavCache.getOrPut(cue) { wavPcm16Tone(cue) }
            cuePlayer?.stop()
            cuePlayer = memScoped {
                val err = alloc<ObjCObjectVar<NSError?>>()
                val player = try {
                    AVAudioPlayer(data = wav.toNSData(), error = err.ptr)
                } catch (t: Throwable) {
                    Log.w(TAG, "earcon init failed: ${err.value?.localizedDescription ?: t.message}")
                    null
                }
                player?.takeIf { it.prepareToPlay() }?.also { it.play() }
            }
        }
    }

    override fun stop() {
        dispatch_async(dispatch_get_main_queue()) {
            synth.stopSpeakingAtBoundary(AVSpeechBoundary.AVSpeechBoundaryImmediate)
            _speaking.value = false
        }
    }

    fun shutdown() {
        stop()
        dispatch_async(dispatch_get_main_queue()) {
            cuePlayer?.stop()
            cuePlayer = null
        }
        synth.delegate = null
    }

    private companion object {
        const val TAG = "IosSpeech"
    }
}

@Composable
actual fun rememberSpeech(voiceSpeed: () -> Float): Speech? {
    val speech = remember { IosSpeech(voiceSpeed) }
    DisposableEffect(speech) {
        onDispose { speech.shutdown() }
    }
    return speech
}

@Composable
actual fun rememberHeadsetTaps(on: Boolean): Flow<Unit>? = null

@Composable
actual fun rememberQuietNow(): () -> Boolean = remember { { false } }

@Composable
actual fun rememberHandsFreeBackground(active: Boolean) {}
