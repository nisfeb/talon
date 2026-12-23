package io.nisfeb.talon.ui.screens

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/** The gap between blocks on a Settings page. The body column spaces its children by it. */
val SettingsGap = 16.dp

/** The widest a Settings page reads. */
val SettingsMaxWidth = 640.dp

/**
 * The one heading style on a Settings page. It is not a link, so it does
 * not take the accent. The semantics mark it, so a test can read every
 * heading on a page.
 */
@Composable
fun SettingsHeading(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
        modifier = modifier.semantics { heading() },
    )
}

/** The caption under a heading. */
@Composable
fun SettingsHint(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier,
    )
}

/** The name of the screen itself, in its header: not a section heading. */
@Composable
internal fun SettingsTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
        modifier = modifier,
    )
}
