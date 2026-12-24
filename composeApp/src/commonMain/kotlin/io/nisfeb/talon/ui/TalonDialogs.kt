package io.nisfeb.talon.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * One button of a [TalonDialog]: its [label], whether it can be pressed,
 * and what it does. A dialog closes itself in [onClick]; the wrapper does
 * not close it for you.
 */
data class DialogAction(val label: String, val enabled: Boolean = true, val onClick: () -> Unit)

/** The least room between a red action and the buttons beside it. */
private val DANGER_GAP = 24.dp

/**
 * Every dialog in the app, with one order for its buttons, left to
 * right: [danger] (red text, at the start), a gap, [secondary] (text),
 * [cancel] (text), then [confirm], the one filled button. A destructive
 * confirm (delete, kick) is passed as [danger] with no [confirm], so the
 * one filled button is never red. With no [confirm] there is only Cancel.
 *
 * It sits on Material's dialog with the whole row in `confirmButton` and
 * an empty `dismissButton`, so Material's own arrangement cannot reorder
 * it. DialogOrderGuardTest keeps app code off a direct
 * `AlertDialog(`.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TalonDialog(
    onDismissRequest: () -> Unit,
    title: String?,
    confirm: DialogAction?,
    modifier: Modifier = Modifier,
    cancel: DialogAction? = DialogAction("Cancel", onClick = onDismissRequest),
    danger: DialogAction? = null,
    secondary: List<DialogAction> = emptyList(),
    text: (@Composable () -> Unit)? = null,
) = AlertDialog(
    onDismissRequest = onDismissRequest,
    modifier = modifier,
    title = title?.let { t -> { Text(t) } },
    text = text,
    confirmButton = {
        // One flow, so a row that is too narrow moves a whole button down, never cuts a label.
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalArrangement = Arrangement.Center) {
            if (danger != null) {
                DestructiveTextButton(onClick = danger.onClick, enabled = danger.enabled) { Text(danger.label, maxLines = 1) }
                Spacer(Modifier.widthIn(min = DANGER_GAP).weight(1f))
            }
            secondary.forEach { a -> TextButton(onClick = a.onClick, enabled = a.enabled) { Text(a.label, maxLines = 1) } }
            if (cancel != null) TextButton(onClick = cancel.onClick, enabled = cancel.enabled) { Text(cancel.label, maxLines = 1) }
            if (confirm != null) Button(onClick = confirm.onClick, enabled = confirm.enabled) { Text(confirm.label, maxLines = 1) }
        }
    },
)
