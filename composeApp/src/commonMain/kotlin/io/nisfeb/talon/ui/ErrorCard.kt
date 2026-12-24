package io.nisfeb.talon.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import io.nisfeb.talon.ui.icons.TalonIcons
import io.nisfeb.talon.util.Problem

/**
 * The line with a lone trailing full stop: a sentence a site closed with
 * a stop of its own, after a reason that already had one, shows one.
 */
fun Problem.shownLine(): String {
    val t = line.trimEnd()
    return if (t.endsWith("..") && !t.endsWith("...")) t.dropLast(1) else t
}

/**
 * The only way a screen shows a failure: [problem]'s line in words first,
 * then [onRetry] as [retryLabel] where there is something to try again,
 * and Details, which opens the raw text with a button to copy it. A calm
 * problem (a slow ship) is quiet ink with a plain edge; an error has the
 * error colour on its edge and icon only, never as a slab. [compact] is
 * the strip over a composer: one line and Details, no box.
 */
@Composable
fun ErrorCard(
    problem: Problem,
    modifier: Modifier = Modifier,
    onRetry: (() -> Unit)? = null,
    retryLabel: String = "Try again",
    compact: Boolean = false,
) {
    var open by remember { mutableStateOf(false) }
    val scheme = MaterialTheme.colorScheme
    val ink = if (problem.calm) scheme.onSurfaceVariant else scheme.onSurface
    val live = modifier.semantics(mergeDescendants = false) { liveRegion = LiveRegionMode.Polite }
    val details = problem.details
    val raw: @Composable () -> Unit = {
        if (open && details != null) {
            Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.Top) {
                SelectionContainer(Modifier.weight(1f)) {
                    Text(details, style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace, color = scheme.onSurfaceVariant)
                }
                CopyButton({ details }, label = "Copy error details", style = MaterialTheme.typography.labelSmall)
            }
        }
    }
    if (compact) {
        Column(live.fillMaxWidth().padding(start = 16.dp, end = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    problem.shownLine(),
                    style = MaterialTheme.typography.labelSmall,
                    color = ink,
                    modifier = Modifier.weight(1f).padding(vertical = 4.dp),
                )
                if (details != null) DetailsLink { open = !open }
            }
            raw()
        }
        return
    }
    Surface(
        modifier = live.fillMaxWidth(),
        shape = RoundedCornerShape(topStart = 4.dp, bottomStart = 4.dp, topEnd = 12.dp, bottomEnd = 12.dp),
        color = scheme.surfaceVariant,
    ) {
        Row(Modifier.height(IntrinsicSize.Min)) {
            Box(Modifier.width(3.dp).fillMaxHeight().background(if (problem.calm) scheme.outline else scheme.error))
            Row(Modifier.padding(start = 12.dp, end = 8.dp, top = 10.dp, bottom = if (onRetry == null && details == null) 10.dp else 4.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(
                    TalonIcons.ErrorOutline,
                    contentDescription = null,
                    tint = if (problem.calm) scheme.onSurfaceVariant else scheme.error,
                    modifier = Modifier.size(20.dp),
                )
                Column(Modifier.weight(1f)) {
                    // As tall as the icon, so one line sits level with it in any font.
                    Text(
                        problem.shownLine(),
                        style = MaterialTheme.typography.bodyMedium,
                        color = ink,
                        modifier = Modifier.heightIn(min = 20.dp).wrapContentHeight(),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (onRetry != null) TextButton(onRetry) { Text(retryLabel, style = MaterialTheme.typography.labelLarge) }
                        if (details != null) DetailsLink { open = !open }
                    }
                    raw()
                }
            }
        }
    }
}

@Composable
private fun DetailsLink(toggle: () -> Unit) =
    TextButton(toggle) { Text("Details", style = MaterialTheme.typography.labelSmall) }
