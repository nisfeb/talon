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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.nisfeb.talon.ui.icons.TalonIcons

/** Host-scoped hands-free voice controller provided by [io.nisfeb.talon.compose.App] / [TalonApp]. */
val LocalVoiceController = staticCompositionLocalOf<VoiceController?> { null }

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
                .then(if (onOpenAssistant != null) Modifier.clickable(onClick = onOpenAssistant) else Modifier)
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
