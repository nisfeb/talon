package io.nisfeb.talon.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * Two or three views of one thing, side by side and all in sight: Month
 * and Week. The chosen one is drawn as everything selected is, and a
 * screen reader is told which. Each is at least 48dp high.
 */
@Composable
fun ViewSwitch(options: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    val round = MaterialTheme.shapes.small
    val square = CornerSize(0.dp)
    Row(modifier, horizontalArrangement = Arrangement.spacedBy((-1).dp)) {
        options.forEachIndexed { i, label ->
            // Joined: only the outer corners are round.
            val shape = RoundedCornerShape(
                topStart = if (i == 0) round.topStart else square,
                bottomStart = if (i == 0) round.bottomStart else square,
                topEnd = if (i == options.lastIndex) round.topEnd else square,
                bottomEnd = if (i == options.lastIndex) round.bottomEnd else square,
            )
            ChoiceButton(
                selected = i == selected,
                onClick = { if (i != selected) onSelect(i) },
                modifier = Modifier.heightIn(min = 48.dp),
                shape = shape,
            ) { Text(label) }
        }
    }
}
