package io.nisfeb.talon.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import io.nisfeb.talon.notify.IosVoipBridge
import io.nisfeb.talon.util.Log
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import platform.AVFAudio.AVAudioEngine
import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.AVAudioSessionCategoryRecord
import platform.AVFAudio.AVAudioSessionRecordPermissionDenied
import platform.AVFAudio.setActive
import platform.Foundation.NSTimer
import platform.Speech.SFSpeechAudioBufferRecognitionRequest
import platform.Speech.SFSpeechRecognitionTask
import platform.Speech.SFSpeechRecognizer
import platform.Speech.SFSpeechRecognizerAuthorizationStatus
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

/**
 * Apple's on-device speech recognizer wrapped as [Dictation], with live
 * partial results and stop/cancel support.
 */
@Composable
actual fun rememberDictationEngine(): Dictation? {
    val engine = remember { IosDictationEngine() }
    DisposableEffect(engine) {
        onDispose { engine.cancel() }
    }
    return engine
}

/** No quick dictation on iOS ([isQuickDictationSupported]). */
@Composable
actual fun QuickDictationButtons() {}

@OptIn(ExperimentalForeignApi::class)
private class IosDictationEngine : Dictation {
    override val available: Boolean
        get() = IosDictation.canListen()

    private val _state = MutableStateFlow<DictationState>(DictationState.Idle)
    override val state: StateFlow<DictationState> = _state

    override fun start(onPartial: (String) -> Unit, onFinal: (String) -> Unit, handsFree: Boolean) {
        if (_state.value.active) return
        _state.value = DictationState.Starting
        IosDictation.start(
            handsFree = handsFree,
            onListening = { _state.value = DictationState.Listening },
            onPartial = onPartial,
            onFinal = { text ->
                if (text.isNotBlank()) onFinal(text)
                _state.value = DictationState.Idle
            },
            onError = { msg -> _state.value = DictationState.Error(msg) },
        )
    }

    override fun stop() {
        if (!_state.value.active) return
        _state.value = DictationState.Working
        IosDictation.finishNow()
    }

    override fun cancel() {
        IosDictation.cancel()
        _state.value = DictationState.Idle
    }
}

@OptIn(ExperimentalForeignApi::class)
private object IosDictation {
    private const val TAG = "IosDictation"
    private var engine: AVAudioEngine? = null
    private var task: SFSpeechRecognitionTask? = null
    private var request: SFSpeechAudioBufferRecognitionRequest? = null
    private var quiet: NSTimer? = null
    private var maxTimer: NSTimer? = null
    private var activeFinish: (() -> Unit)? = null
    // Which listen is current. Starting again cancels the old task, whose
    // callback then finished the old listen by stopping the new one.
    private var generation = 0

    /** Whether a listen can come to anything; not yet asked counts as yes, the asking is [start]'s. */
    fun canListen(): Boolean {
        val speech = SFSpeechRecognizer.authorizationStatus()
        if (speech == SFSpeechRecognizerAuthorizationStatus.SFSpeechRecognizerAuthorizationStatusDenied ||
            speech == SFSpeechRecognizerAuthorizationStatus.SFSpeechRecognizerAuthorizationStatusRestricted
        ) return false
        if (AVAudioSession.sharedInstance().recordPermission == AVAudioSessionRecordPermissionDenied) return false
        // Caught: the recogniser's init is nil for a locale it does not know.
        return runCatching { SFSpeechRecognizer().supportsOnDeviceRecognition }.getOrDefault(false)
    }

    fun start(
        handsFree: Boolean = false,
        onListening: () -> Unit,
        onPartial: (String) -> Unit,
        onFinal: (String) -> Unit,
        onError: (String) -> Unit,
    ) {
        SFSpeechRecognizer.requestAuthorization { status ->
            if (status != SFSpeechRecognizerAuthorizationStatus.SFSpeechRecognizerAuthorizationStatusAuthorized) {
                Log.w(TAG, "speech recognition not authorized: $status")
                dispatch_async(dispatch_get_main_queue()) { onError("Speech recognition permission denied") }
                return@requestAuthorization
            }
            // Speech authorization says nothing about the microphone: a
            // previously-denied mic would otherwise fail silently into a
            // fifteen-second no-op listen.
            AVAudioSession.sharedInstance().requestRecordPermission { granted ->
                if (!granted) {
                    Log.w(TAG, "microphone permission denied — dictation unavailable")
                    dispatch_async(dispatch_get_main_queue()) { onError("Dictation needs the microphone permission") }
                    return@requestRecordPermission
                }
                dispatch_async(dispatch_get_main_queue()) { listen(handsFree, onListening, onPartial, onFinal, onError) }
            }
        }
    }

    fun finishNow() {
        dispatch_async(dispatch_get_main_queue()) {
            activeFinish?.invoke() ?: stop()
        }
    }

    fun cancel() {
        dispatch_async(dispatch_get_main_queue()) {
            generation++
            activeFinish = null
            stop()
        }
    }

    private fun listen(
        handsFree: Boolean,
        onListening: () -> Unit,
        onPartial: (String) -> Unit,
        onFinal: (String) -> Unit,
        onError: (String) -> Unit,
    ) {
        stop()
        val mine = ++generation
        val recognizer = SFSpeechRecognizer() ?: run {
            onError("Speech recognition unavailable")
            return
        }
        // Info.plist promises the transcription happens on this device;
        // a recognizer that can't do that has no business streaming the
        // mic to Apple's servers under that wording.
        if (!recognizer.supportsOnDeviceRecognition) {
            Log.w(TAG, "on-device speech recognition unsupported on this device — refusing to stream audio off-device")
            onError("On-device speech recognition is unavailable")
            return
        }
        // During a call TalonRtc owns the shared session, already set to
        // play and record: Record here silenced the call's audio. The tap
        // listens through the call's session instead, as a voice message does.
        if (!IosVoipBridge.callLive.value) runCatching {
            val session = AVAudioSession.sharedInstance()
            session.setCategory(AVAudioSessionCategoryRecord, null)
            session.setActive(true, null)
        }
        val req = SFSpeechAudioBufferRecognitionRequest().also {
            it.shouldReportPartialResults = true
            it.requiresOnDeviceRecognition = true
        }
        val eng = AVAudioEngine()
        val input = eng.inputNode
        input.installTapOnBus(0u, 1024u, input.outputFormatForBus(0u)) { buffer, _ ->
            buffer?.let { req.appendAudioPCMBuffer(it) }
        }
        eng.prepare()
        if (!eng.startAndReturnError(null)) {
            input.removeTapOnBus(0u)
            onError("Couldn't start the microphone")
            return
        }
        engine = eng
        request = req
        onListening()
        var heard = ""
        var delivered = false
        fun finish() {
            if (delivered || mine != generation) return
            delivered = true
            activeFinish = null
            stop()
            onFinal(heard)
        }
        activeFinish = ::finish
        // The speaker stopping is the end: 2.0 s hands-free or 2.5 s tapped
        // without a new word, or 60 s in all (tap Stop anytime to finish immediately).
        val quietSeconds = if (handsFree) 2.0 else 2.5
        fun armQuiet() {
            quiet?.invalidate()
            quiet = NSTimer.scheduledTimerWithTimeInterval(quietSeconds, false) { finish() }
        }
        task = recognizer.recognitionTaskWithRequest(req) { result, error ->
            // This handler runs on the recognition task's own GCD queue,
            // which has no run loop — an NSTimer armed here never fires
            // and silence detection dies with it. Do the work on main.
            dispatch_async(dispatch_get_main_queue()) {
                // A superseded listen's last words must not re-arm the new one's timer.
                if (mine != generation) return@dispatch_async
                if (result != null) {
                    val next = result.bestTranscription.formattedString
                    if (next != heard) {
                        heard = next
                        if (next.isNotBlank()) onPartial(next)
                    }
                    if (result.isFinal()) finish() else armQuiet()
                }
                if (error != null) finish()
            }
        }
        maxTimer = NSTimer.scheduledTimerWithTimeInterval(60.0, false) { finish() }
    }

    private fun stop() {
        quiet?.invalidate(); quiet = null
        maxTimer?.invalidate(); maxTimer = null
        task?.cancel(); task = null
        request?.endAudio(); request = null
        engine?.let { it.stop(); it.inputNode.removeTapOnBus(0u) }
        engine = null
        // Hand the Record session back — unless a call took it over in
        // the meantime, in which case TalonRtc owns it and deactivating
        // here would drop the call's audio.
        if (!IosVoipBridge.callLive.value) {
            runCatching { AVAudioSession.sharedInstance().setActive(false, null) }
        }
    }
}
