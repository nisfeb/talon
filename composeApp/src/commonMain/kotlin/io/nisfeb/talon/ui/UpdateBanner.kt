package io.nisfeb.talon.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.nisfeb.talon.update.UpdateStatus

@Composable
fun UpdateBanner(
    status: UpdateStatus,
    onTap: () -> Unit,
    onDismiss: () -> Unit,
    dismissible: Boolean = true,
    horizontalPadding: Dp = 12.dp,
) {
    when (status) {
        is UpdateStatus.Idle -> Unit
        is UpdateStatus.Available -> BannerSurface(
            primary = "Groundwire ${status.manifest.versionName} available",
            secondary = status.manifest.changelog.takeIf { it.isNotBlank() }
                ?: "${io.nisfeb.talon.ui.tapWord} to update.",
            onTap = onTap,
            onDismiss = if (!dismissible || status.manifest.mandatory) null else onDismiss,
            horizontalPadding = horizontalPadding,
        )
        is UpdateStatus.Downloading -> BannerSurface(
            primary = "Downloading ${status.manifest.versionName}…",
            secondary = "${status.progress}%",
            onTap = null,
            onDismiss = null,
            progress = status.progress,
            horizontalPadding = horizontalPadding,
        )
        is UpdateStatus.Ready -> BannerSurface(
            primary = "${io.nisfeb.talon.ui.tapWord} to install ${status.manifest.versionName}",
            secondary = status.hint,
            onTap = onTap,
            onDismiss = null,
            horizontalPadding = horizontalPadding,
        )
        is UpdateStatus.Failed -> BannerSurface(
            // The message IS the headline: desktop's browser-open path
            // reports through Failed by design, and a hardcoded
            // "Update failed" read as an error above a sentence
            // describing success. Android's real failures ("Couldn't
            // …") still read as failures on their own.
            primary = status.message,
            secondary = "${io.nisfeb.talon.ui.tapWord} to try again.",
            onTap = onTap,
            onDismiss = if (dismissible) onDismiss else null,
            horizontalPadding = horizontalPadding,
        )
    }
}

@Composable
private fun BannerSurface(
    primary: String,
    secondary: String,
    onTap: (() -> Unit)?,
    onDismiss: (() -> Unit)?,
    progress: Int? = null,
    horizontalPadding: Dp = 12.dp,
) {
    val rowMod = Modifier
        .fillMaxWidth()
        .padding(horizontal = horizontalPadding, vertical = 6.dp)
        .clip(RoundedCornerShape(10.dp))
        .background(MaterialTheme.colorScheme.primaryContainer)
        .let { if (onTap != null) it.clickable(onClick = onTap) else it }
        .padding(horizontal = 12.dp, vertical = 10.dp)
    Row(
        modifier = rowMod,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                primary,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
            Text(
                secondary,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
            if (progress != null) {
                LinearProgressIndicator(
                    progress = { progress / 100f },
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    trackColor = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.24f),
                )
            }
        }
        if (onDismiss != null) {
            io.nisfeb.talon.ui.IconButton(tip = "Dismiss", onClick = onDismiss) {
                Icon(
                    Icons.Filled.Close,
                    contentDescription = "Dismiss",
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
        }
    }
}
