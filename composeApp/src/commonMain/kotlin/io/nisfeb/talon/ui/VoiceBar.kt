package io.nisfeb.talon.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.nisfeb.talon.ui.icons.TalonIcons
import io.nisfeb.talon.ui.screens.AssistantSession
import kotlinx.coroutines.flow.MutableStateFlow

/** Host-scoped hands-free voice controller provided by [io.nisfeb.talon.compose.App] / [TalonApp]. */
val LocalVoiceController = staticCompositionLocalOf<VoiceController?> { null }

/** Host-scoped voice engines, prefs state, and controller shared by both app shells. */
data class HostVoice(
    val dictation: Dictation?,
    val speech: Speech?,
    val voiceSpeed: MutableState<Float>,
    val controller: HostVoiceController?,
    val running: Boolean,
)

/**
 * Shared [VoicePrefs] backed by [uiSettings] (`voiceConfirmBeforeSend`) and [voiceSpeedState].
 * Built once per shell so hands-free Voice mode always respects live Settings toggles.
 */
@Composable
fun rememberVoicePrefs(
    uiSettings: UiSettings,
    voiceSpeedState: MutableState<Float>,
): VoicePrefs {
    val confirmBeforeSend by uiSettings.voiceConfirmBeforeSend.collectAsState()
    val confirmState = rememberUpdatedState(confirmBeforeSend)
    return remember(voiceSpeedState) {
        object : VoicePrefs {
            override val confirmBeforeSend: Boolean
                get() = confirmState.value
            override var voiceSpeed: Float
                get() = voiceSpeedState.value
                set(value) { voiceSpeedState.value = value }
        }
    }
}

/**
 * Host-scoped hands-free voice wiring shared by `App.kt` (desktop/iOS) and `TalonApp.kt` (Android).
 *
 * Respects pre-provided [LocalDictation] / [LocalSpeech] (for end-to-end tests), caches
 * [LocalGlassesCamera] availability inside [remember], binds the [HostVoiceController] to
 * [assistantSession], and connects headset taps + background hands-free hooks while active.
 */
@Composable
fun rememberHostVoice(
    assistantSession: AssistantSession,
    uiSettings: UiSettings,
    onNeedDesk: () -> Unit,
): HostVoice {
    val providedDictation = LocalDictation.current
    val dictationEngine = providedDictation ?: rememberDictationEngine()
    val voiceSpeedState = remember { mutableStateOf(1.0f) }
    val providedSpeech = LocalSpeech.current
    val speechEngine = providedSpeech ?: rememberSpeech(voiceSpeed = { voiceSpeedState.value })
    val quietNow = rememberQuietNow()
    val rawGlasses = LocalGlassesCamera.current
    val glassesCamera = remember(rawGlasses) { rawGlasses?.takeIf { it.available } }
    val voicePrefs = rememberVoicePrefs(uiSettings, voiceSpeedState)
    val needDeskRef = rememberUpdatedState(onNeedDesk)
    val voiceController = remember(assistantSession, dictationEngine, speechEngine, glassesCamera, voicePrefs) {
        val d = dictationEngine?.takeIf { it.available }
        val s = speechEngine?.takeIf { it.available }
        if (d != null && s != null) {
            HostVoiceController(
                speech = s,
                dictation = d,
                prefs = voicePrefs,
                scope = assistantSession.scope,
                night = quietNow,
                glasses = glassesCamera,
                onNeedDesk = { needDeskRef.value.invoke() },
            )
        } else null
    }
    DisposableEffect(assistantSession, voiceController) {
        assistantSession.attachVoice(voiceController)
        onDispose {
            if (assistantSession.voice === voiceController) {
                assistantSession.disposeVoice()
            } else {
                voiceController?.dispose()
            }
        }
    }
    val voiceRunning by (voiceController?.running ?: remember { MutableStateFlow(false) }).collectAsState()
    val headsetTaps = rememberHeadsetTaps(voiceRunning)
    rememberHandsFreeBackground(voiceRunning)
    LaunchedEffect(headsetTaps, voiceController) {
        headsetTaps?.collect { voiceController?.tap() }
    }
    return HostVoice(
        dictation = dictationEngine,
        speech = speechEngine,
        voiceSpeed = voiceSpeedState,
        controller = voiceController,
        running = voiceRunning,
    )
}

/** Human-readable status line for the active hands-free voice session. */
internal fun voiceStatusLabel(doing: VoiceDoing, heard: String): String = when (doing) {
    VoiceDoing.Listening -> if (heard.isBlank()) "Voice: Listening…" else "Voice: $heard"
    VoiceDoing.Waiting -> "Voice: Thinking…"
    VoiceDoing.Speaking -> "Voice: Speaking…"
    VoiceDoing.Idle -> "Voice active"
}

/**
 * Compact persistent banner shown at the top of the app shell while hands-free voice is
 * running outside the Assistant screen. Tapping the bar opens Assistant; "End voice" stops
 * the host-scoped [VoiceController] immediately.
 */
@Composable
fun ActiveVoiceBar(
    controller: VoiceController,
    onOpenAssistant: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val doing by controller.doing.collectAsState()
    val heard by controller.heard.collectAsState()
    Surface(
        color = MaterialTheme.colorScheme.primaryContainer,
        tonalElevation = 2.dp,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    if (onOpenAssistant != null) {
                        Modifier.clickable(
                            onClickLabel = "Open Assistant",
                            onClick = onOpenAssistant,
                        )
                    } else Modifier,
                )
                .padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                TalonIcons.Mic,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
            )
            Text(
                voiceStatusLabel(doing, heard),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = { controller.stop() }) {
                Text("End voice")
            }
        }
    }
}
