package io.nisfeb.talon.ui

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.ToneGenerator
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import io.nisfeb.talon.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch

/**
 * Media session claiming headset Play/Pause taps (e.g. Ray-Ban Meta temple tap)
 * while hands-free is on. Plays 200ms of silence on start and after TTS ends
 * so Android routes media buttons to Talon. Ported from Reins.
 */
internal class HeadsetButton(private val context: Context) {
    val taps = MutableSharedFlow<Unit>(extraBufferCapacity = 4, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private var session: MediaSession? = null

    fun start() {
        if (session != null) return
        val s = runCatching { MediaSession(context, "talon-hands-free") }.getOrNull() ?: return
        s.setCallback(object : MediaSession.Callback() {
            override fun onMediaButtonEvent(intent: Intent): Boolean {
                @Suppress("DEPRECATION")
                val ev = intent.getParcelableExtra<KeyEvent>(Intent.EXTRA_KEY_EVENT) ?: return false
                if (ev.action == KeyEvent.ACTION_DOWN) {
                    Log.i(TAG, "media session: ${KeyEvent.keyCodeToString(ev.keyCode)} (${ev.device?.name ?: "no device"})")
                }
                if (ev.keyCode !in BUTTONS) return false
                if (ev.action == KeyEvent.ACTION_DOWN && ev.repeatCount == 0) taps.tryEmit(Unit)
                return true
            }
        })
        s.setPlaybackState(
            PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE)
                .setState(PlaybackState.STATE_PAUSED, 0, 1f)
                .build(),
        )
        s.isActive = true
        session = s
        claimButtons()
    }

    fun stop() {
        session?.let { runCatching { it.isActive = false; it.release() } }
        session = null
    }

    fun claimButtons() = runCatching {
        if (session == null) return@runCatching
        val rate = 8000
        val bytes = rate / 5 * 2 // 200 ms of 16-bit silence
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(rate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
            )
            .setBufferSizeInBytes(bytes)
            .setTransferMode(AudioTrack.MODE_STATIC)
            .build()
        track.write(ByteArray(bytes), 0, bytes)
        track.setNotificationMarkerPosition(bytes / 2 - 1)
        track.setPlaybackPositionUpdateListener(object : AudioTrack.OnPlaybackPositionUpdateListener {
            override fun onMarkerReached(t: AudioTrack) { runCatching { t.release() } }
            override fun onPeriodicNotification(t: AudioTrack) {}
        })
        track.play()
    }

    fun key(ev: KeyEvent): Boolean {
        if (session == null || ev.keyCode !in BUTTONS) return false
        if (ev.action == KeyEvent.ACTION_DOWN && ev.repeatCount == 0) taps.tryEmit(Unit)
        return true
    }

    companion object {
        private const val TAG = "HeadsetButton"
        val BUTTONS = setOf(
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            KeyEvent.KEYCODE_MEDIA_PLAY,
            KeyEvent.KEYCODE_MEDIA_PAUSE,
            KeyEvent.KEYCODE_HEADSETHOOK,
        )
    }
}

internal object Headset {
    private const val TAG = "Headset"
    private var button: HeadsetButton? = null
    private var users = 0

    fun take(context: Context): HeadsetButton {
        val b = button ?: HeadsetButton(context.applicationContext).also { button = it }
        if (users++ == 0) b.start() else b.claimButtons()
        Log.i(TAG, "button taken ($users)")
        return b
    }

    fun key(ev: KeyEvent): Boolean = users > 0 && button?.key(ev) == true

    fun give() {
        if (users <= 0) return
        if (--users == 0) button?.stop()
        Log.i(TAG, "button given ($users)")
    }
}

@Composable
actual fun rememberHeadsetTaps(on: Boolean): Flow<Unit>? {
    val context = LocalContext.current.applicationContext
    var button by remember { mutableStateOf<HeadsetButton?>(null) }
    DisposableEffect(on) {
        if (on) button = Headset.take(context)
        onDispose { if (on) { Headset.give(); button = null } }
    }
    val speech = LocalSpeech.current
    LaunchedEffect(button, speech) {
        val b = button ?: return@LaunchedEffect
        speech?.speaking?.collect { if (!it) b.claimButtons() }
    }
    return button?.taps
}

/**
 * Bluetooth headset microphone routing for one dictation. Immediately dropped
 * when dictation ends so TTS and music play over A2DP media quality instead of
 * staying stuck in HFP/SCO call mode (Reins 81de312).
 */
internal object HeadsetRoute {
    private const val TAG = "HeadsetRoute"
    @Volatile var held = false
        private set
    private var audio: AudioManager? = null

    val MICS = setOf(
        android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
        android.media.AudioDeviceInfo.TYPE_BLE_HEADSET,
    )

    fun take(context: Context): Boolean {
        if (held) return false
        val a = audio ?: context.getSystemService(AudioManager::class.java).also { audio = it } ?: return false
        held = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val dev = a.availableCommunicationDevices.firstOrNull { it.type in MICS }
                dev != null && a.setCommunicationDevice(dev)
            } else {
                val has = a.getDevices(AudioManager.GET_DEVICES_INPUTS)
                    .any { it.type == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
                @Suppress("DEPRECATION")
                if (has && a.isBluetoothScoAvailableOffCall) {
                    a.startBluetoothSco()
                    a.isBluetoothScoOn = true
                    true
                } else false
            }
        }.getOrDefault(false)
        if (held) Log.i(TAG, "Bluetooth headset mic link set up")
        return held
    }

    fun drop() {
        if (!held) return
        held = false
        Log.i(TAG, "Bluetooth headset mic link let go")
        val a = audio ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                a.clearCommunicationDevice()
            } else {
                @Suppress("DEPRECATION")
                run {
                    a.isBluetoothScoOn = false
                    a.stopBluetoothSco()
                }
            }
        }
    }
}

/** Short hands-free audio cues: on the headset link while held, else media. */
internal object Earcon {
    fun play(cue: Cue) = runCatching {
        val (tone, ms) = when (cue) {
            Cue.Listening -> ToneGenerator.TONE_PROP_BEEP to 120
            Cue.Sent -> ToneGenerator.TONE_PROP_ACK to 200
            Cue.Done -> ToneGenerator.TONE_PROP_BEEP2 to 250
            Cue.NeedsYou -> ToneGenerator.TONE_CDMA_PIP to 400
            Cue.Error -> ToneGenerator.TONE_PROP_NACK to 300
        }
        val stream = if (HeadsetRoute.held) AudioManager.STREAM_VOICE_CALL else AudioManager.STREAM_MUSIC
        val g = ToneGenerator(stream, 70)
        g.startTone(tone, ms)
        Handler(Looper.getMainLooper()).postDelayed({ runCatching { g.release() } }, ms + 300L)
    }
}

/** Screen off and Do Not Disturb active. */
@Composable
actual fun rememberQuietNow(): () -> Boolean {
    val context = LocalContext.current.applicationContext
    return remember(context) {
        val power = context.getSystemService(android.os.PowerManager::class.java)
        val notes = context.getSystemService(android.app.NotificationManager::class.java)
        val quiet: () -> Boolean = {
            val dark = power?.isInteractive == false
            val filter = notes?.currentInterruptionFilter ?: android.app.NotificationManager.INTERRUPTION_FILTER_UNKNOWN
            dark && filter != android.app.NotificationManager.INTERRUPTION_FILTER_ALL &&
                filter != android.app.NotificationManager.INTERRUPTION_FILTER_UNKNOWN
        }
        quiet
    }
}

@Composable
actual fun rememberHandsFreeBackground(active: Boolean) {
    val context = LocalContext.current.applicationContext
    var serviceUp by remember { mutableStateOf(false) }
    DisposableEffect(active) {
        HandsFreeRouting.enabled = active
        if (!active) HeadsetRoute.drop()
        serviceUp = io.nisfeb.talon.VoiceService.sync(context, on = active, up = serviceUp)
        onDispose {
            HandsFreeRouting.enabled = false
            HeadsetRoute.drop()
            serviceUp = io.nisfeb.talon.VoiceService.sync(context, on = false, up = serviceUp)
        }
    }
}

/**
 * Exclusive transient audio focus across both listening and speaking, with a
 * 700 ms release grace so music stays paused across speak -> listen handoffs
 * (Reins fc0ce96 & 8604d91; deliberately omits setWillPauseWhenDucked which
 * throws IllegalStateException without an OnAudioFocusChangeListener).
 */
internal object VoiceFocus {
    private const val TAG = "VoiceFocus"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var held = 0
    private var request: android.media.AudioFocusRequest? = null
    private var letting: Job? = null

    private const val GRACE_MS = 700L

    fun follow(context: Context, busy: Flow<Boolean>): Job? {
        val a = context.applicationContext.getSystemService(AudioManager::class.java) ?: return null
        return scope.launch {
            var on = false
            try {
                busy.collect { now ->
                    if (now == on) return@collect
                    on = now
                    if (now) take(a) else give(a)
                }
            } finally {
                if (on) give(a)
            }
        }
    }

    private fun take(a: AudioManager) {
        letting?.cancel()
        letting = null
        if (held++ > 0 || request != null) return
        val got = runCatching {
            val r = android.media.AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                .build()
            request = r
            a.requestAudioFocus(r)
        }.getOrElse {
            Log.w(TAG, "audio focus request failed: ${it.message ?: it}")
            -1
        }
        Log.i(TAG, "focus taken ($got)")
    }

    private fun give(a: AudioManager) {
        if (held == 0 || --held > 0) return
        letting?.cancel()
        letting = scope.launch {
            delay(GRACE_MS)
            letting = null
            if (held > 0) return@launch
            request?.let { r -> runCatching { a.abandonAudioFocusRequest(r) } }
            request = null
            Log.i(TAG, "focus let go")
        }
    }
}
