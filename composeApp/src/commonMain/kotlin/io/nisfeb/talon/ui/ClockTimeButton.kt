package io.nisfeb.talon.ui

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue

/**
 * A time of day as a button, "10:00 PM", that opens the clock to change it:
 * quiet hours' ends, a check-in's time. [minute] is minutes after midnight.
 * [typed] opens the clock with boxes for the hour and minute, as the event
 * editor always had, rather than the dial.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ClockTimeButton(minute: Int, onPick: (Int) -> Unit, label: String? = null, twentyFourHour: Boolean = false, typed: Boolean = false) {
    var open by remember { mutableStateOf(false) }
    TextButton(onClick = { open = true }) { Text(listOfNotNull(label, if (twentyFourHour) "${(minute / 60).toString().padStart(2, '0')}:${(minute % 60).toString().padStart(2, '0')}" else minuteLabel(minute)).joinToString(" ")) }
    if (open) {
        val state = rememberTimePickerState(initialHour = minute / 60, initialMinute = minute % 60, is24Hour = twentyFourHour)
        TalonDialog(
            onDismissRequest = { open = false },
            title = null,
            confirm = DialogAction("OK") { open = false; onPick(state.hour * 60 + state.minute) },
            text = { if (typed) TimeInput(state = state) else TimePicker(state = state) },
        )
    }
}
