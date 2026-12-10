package io.nisfeb.talon.ui

import android.Manifest
import android.app.Activity
import android.app.StatusBarManager
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import io.nisfeb.talon.DictationTileService
import io.nisfeb.talon.DictationWidgetProvider
import io.nisfeb.talon.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map

/**
 * Android speech-to-text engine: uses Talon's built-in offline Kroko model
 * ([BuiltInSpeech]) whenever bundled — working identically on GrapheneOS and
 * stock Android with no Google Speech Services dependency — and falls back to
 * the system speech prompt only if a build lacks the model.
 */
private class AndroidDictation(
    private val context: Context,
    private val permit: (granted: (Boolean) -> Unit) -> Unit,
    private val prompt: (Intent, (String?) -> Unit) -> Unit,
    private val headset: () -> Boolean = { false },
) : Dictation {
    private val builtIn = BuiltInSpeech.forContext(context)
    private val hasSystemPrompt: Boolean = runCatching {
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .resolveActivity(context.packageManager) != null
    }.getOrDefault(false)

    override val available: Boolean = builtIn.present || hasSystemPrompt
    private val _state = MutableStateFlow<DictationState>(DictationState.Idle)
    override val state: StateFlow<DictationState> = _state
    private val main = Handler(Looper.getMainLooper())
    private val audio: AudioManager? = context.getSystemService(AudioManager::class.java)
    private val focusJob = VoiceFocus.follow(context, state.map { it.active })
    private var session: BuiltInSpeech.Session? = null
    private var asking = false
    private var routed = false
    private var generation = 0

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else main.post(block)
    }

    private fun routeToHeadset(): Boolean {
        if (!headset()) {
            HeadsetRoute.drop()
            routed = false
            return false
        }
        val fresh = HeadsetRoute.take(context)
        routed = HeadsetRoute.held
        return fresh
    }

    private fun unroute() {
        if (!routed) return
        routed = false
        HeadsetRoute.drop()
    }

    override fun start(onPartial: (String) -> Unit, onFinal: (String) -> Unit, handsFree: Boolean) = onMain {
        if (_state.value.active || asking || !available) return@onMain
        _state.value = DictationState.Idle
        if (!builtIn.present) {
            askSystemPrompt(onFinal)
            return@onMain
        }
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            beginWithRoute(onPartial, onFinal, handsFree)
            return@onMain
        }
        asking = true
        runCatching {
            permit { granted ->
                onMain {
                    asking = false
                    if (granted) beginWithRoute(onPartial, onFinal, handsFree)
                    else _state.value = DictationState.Error("Dictation needs the microphone permission")
                }
            }
        }.onFailure {
            asking = false
            _state.value = DictationState.Error("Couldn't ask for the microphone")
        }
    }

    private fun beginWithRoute(onPartial: (String) -> Unit, onFinal: (String) -> Unit, handsFree: Boolean) {
        // Go active immediately so VoiceFocus pauses music before SCO engages.
        _state.value = DictationState.Starting
        if (!routeToHeadset()) {
            beginBuiltIn(onPartial, onFinal, handsFree)
            return
        }
        val mine = ++generation
        main.postDelayed({
            if (mine != generation || session != null) return@postDelayed
            if (_state.value == DictationState.Starting) {
                beginBuiltIn(onPartial, onFinal, handsFree)
            } else {
                unroute()
                _state.value = DictationState.Idle
            }
        }, HEADSET_LINK_MS)
    }

    private fun beginBuiltIn(onPartial: (String) -> Unit, onFinal: (String) -> Unit, handsFree: Boolean) {
        val mic = if (routed) {
            audio?.getDevices(AudioManager.GET_DEVICES_INPUTS)?.firstOrNull { it.type in HeadsetRoute.MICS }
        } else null
        lateinit var s: BuiltInSpeech.Session
        s = builtIn.Session(
            mic = mic,
            handsFree = handsFree || headset(),
            onHearing = {
                onMain {
                    if (session === s && _state.value == DictationState.Starting) {
                        _state.value = DictationState.Listening
                        if (mic != null) Earcon.play(Cue.Listening)
                    }
                }
            },
            onPartial = { words ->
                onMain { if (session === s) onPartial(words) }
            },
            onDone = { words, error ->
                onMain {
                    if (session !== s) return@onMain
                    session = null
                    unroute()
                    if (error != null) {
                        _state.value = DictationState.Error(error)
                        return@onMain
                    }
                    words.takeIf { it.isNotBlank() }?.let(onFinal)
                    _state.value = DictationState.Idle
                }
            },
        )
        session = s
        _state.value = DictationState.Starting
        s.begin()
    }

    private fun askSystemPrompt(onFinal: (String) -> Unit) {
        val mine = ++generation
        _state.value = DictationState.Listening
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        }
        runCatching {
            prompt(intent) { text ->
                onMain {
                    if (mine != generation) return@onMain
                    text?.takeIf { it.isNotBlank() }?.let(onFinal)
                    _state.value = DictationState.Idle
                }
            }
        }.onFailure {
            _state.value = DictationState.Error("No speech recognizer is available")
        }
    }

    override fun stop() = onMain {
        val now = _state.value
        if (now != DictationState.Listening && now != DictationState.Starting) return@onMain
        if (now == DictationState.Starting) {
            cancel()
            return@onMain
        }
        session?.let {
            _state.value = DictationState.Working
            it.finish()
        }
    }

    override fun cancel() = onMain {
        generation++
        session?.cancel()
        session = null
        unroute()
        _state.value = DictationState.Idle
    }

    override fun prepare() {
        builtIn.warm()
    }

    fun shutdown() {
        cancel()
        onMain {
            focusJob?.cancel()
            HeadsetRoute.drop()
        }
    }

    private companion object {
        const val HEADSET_LINK_MS = 800L
    }
}

/** Whether hands-free Bluetooth headset routing is active for dictation. */
internal object HandsFreeRouting {
    @Volatile var enabled: Boolean = false
}

@Composable
actual fun rememberDictationEngine(): Dictation? {
    val context = LocalContext.current.applicationContext
    val pendingPermission = remember { arrayOfNulls<(Boolean) -> Unit>(1) }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        pendingPermission[0]?.also { pendingPermission[0] = null }?.invoke(granted)
    }
    val pendingPrompt = remember { arrayOfNulls<(String?) -> Unit>(1) }
    val promptLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val text = if (result.resultCode == Activity.RESULT_OK) {
            result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
        } else null
        pendingPrompt[0]?.also { pendingPrompt[0] = null }?.invoke(text)
    }
    val engine = remember(context) {
        AndroidDictation(
            context = context,
            permit = { cb ->
                pendingPermission[0] = cb
                permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            },
            prompt = { intent, cb ->
                pendingPrompt[0] = cb
                promptLauncher.launch(intent)
            },
            headset = { HandsFreeRouting.enabled },
        )
    }
    DisposableEffect(engine) {
        onDispose { engine.shutdown() }
    }
    return engine
}

/** The tile, the widget and the assistant role, each asked of the system. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
actual fun QuickDictationButtons() {
    val ctx = LocalContext.current
    // Spoken highlights: the card says the gist and shows the rest.
    var speaks by remember { mutableStateOf(io.nisfeb.talon.QuickDictation.speaks(ctx)) }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.weight(1f)) {
            Text("Speak answers", style = MaterialTheme.typography.bodyLarge)
            Text(
                "Says the highlights aloud, on the phone's own voice, and asks before sending a message.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = speaks, onCheckedChange = { speaks = it; io.nisfeb.talon.QuickDictation.setSpeaks(ctx, it) })
    }
    FlowRow {
        // Below 13 there is no asking; the tile is in the Quick Settings editor.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            TextButton(onClick = {
                ctx.getSystemService(StatusBarManager::class.java)?.requestAddTileService(
                    ComponentName(ctx, DictationTileService::class.java),
                    ctx.getString(R.string.dictate_label),
                    Icon.createWithResource(ctx, R.drawable.ic_talon_mark),
                    ctx.mainExecutor,
                ) {}
            }) { Text("Add tile") }
        }
        val widgets = AppWidgetManager.getInstance(ctx)
        if (widgets.isRequestPinAppWidgetSupported) {
            TextButton(onClick = {
                widgets.requestPinAppWidget(ComponentName(ctx, DictationWidgetProvider::class.java), null, null)
            }) { Text("Add widget") }
        }
        // The assistant role cannot be asked for; the owner picks it in
        // the system's default apps, where Talon is listed.
        TextButton(onClick = {
            runCatching { ctx.startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                .recoverCatching { ctx.startActivity(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }) { Text("Assistant settings") }
    }
}
