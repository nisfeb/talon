package io.nisfeb.talon.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.nisfeb.talon.util.Problem

/**
 * A screen that cannot work yet: what it is called, one sentence of what
 * it does for the owner, and one filled button to set it up. A [problem]
 * shows above the button as the shared error card. No second button and
 * no link beside it. Scrolls, so the button is reachable at large text.
 */
@Composable
fun NeedsSetup(
    title: String,
    whatItDoes: String,
    buttonLabel: String?,
    onButton: (() -> Unit)?,
    problem: Problem? = null,
    modifier: Modifier = Modifier,
    buttonEnabled: Boolean = true,
) {
    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
        Text(whatItDoes, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        problem?.let { ErrorCard(it) }
        if (buttonLabel != null && onButton != null) Button(onClick = onButton, enabled = buttonEnabled) { Text(buttonLabel) }
    }
}
