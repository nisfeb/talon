package io.nisfeb.talon.ui

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DatePickerDefaults
import androidx.compose.material3.DatePickerState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.TextFieldColors
import androidx.compose.material3.TimePickerDefaults
import androidx.compose.material3.TimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import io.nisfeb.talon.ui.theme.accentInk
import io.nisfeb.talon.ui.theme.selectedTint

// Material's text field with the focused label in the accent's ink: the
// label is small text, and the accent itself does not read on a light
// page. The focused border stays the accent, as every focus ring is.
// The date picker marks today the same way. AccentTextGuardTest keeps app
// code on these.

@Composable
internal fun accentFieldColors(): TextFieldColors =
    OutlinedTextFieldDefaults.colors(focusedLabelColor = MaterialTheme.accentInk)

@Composable
fun OutlinedTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    readOnly: Boolean = false,
    textStyle: TextStyle = LocalTextStyle.current,
    label: @Composable (() -> Unit)? = null,
    placeholder: @Composable (() -> Unit)? = null,
    leadingIcon: @Composable (() -> Unit)? = null,
    trailingIcon: @Composable (() -> Unit)? = null,
    prefix: @Composable (() -> Unit)? = null,
    suffix: @Composable (() -> Unit)? = null,
    supportingText: @Composable (() -> Unit)? = null,
    isError: Boolean = false,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    singleLine: Boolean = false,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    minLines: Int = 1,
    interactionSource: MutableInteractionSource? = null,
    shape: Shape = OutlinedTextFieldDefaults.shape,
    colors: TextFieldColors = accentFieldColors(),
) = androidx.compose.material3.OutlinedTextField(
    value, onValueChange, modifier, enabled, readOnly, textStyle, label, placeholder, leadingIcon, trailingIcon,
    prefix, suffix, supportingText, isError, visualTransformation, keyboardOptions, keyboardActions, singleLine,
    maxLines, minLines, interactionSource, shape, colors,
)

@Composable
fun OutlinedTextField(
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    readOnly: Boolean = false,
    textStyle: TextStyle = LocalTextStyle.current,
    label: @Composable (() -> Unit)? = null,
    placeholder: @Composable (() -> Unit)? = null,
    leadingIcon: @Composable (() -> Unit)? = null,
    trailingIcon: @Composable (() -> Unit)? = null,
    prefix: @Composable (() -> Unit)? = null,
    suffix: @Composable (() -> Unit)? = null,
    supportingText: @Composable (() -> Unit)? = null,
    isError: Boolean = false,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    singleLine: Boolean = false,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    minLines: Int = 1,
    interactionSource: MutableInteractionSource? = null,
    shape: Shape = OutlinedTextFieldDefaults.shape,
    colors: TextFieldColors = accentFieldColors(),
) = androidx.compose.material3.OutlinedTextField(
    value, onValueChange, modifier, enabled, readOnly, textStyle, label, placeholder, leadingIcon, trailingIcon,
    prefix, suffix, supportingText, isError, visualTransformation, keyboardOptions, keyboardActions, singleLine,
    maxLines, minLines, interactionSource, shape, colors,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DatePicker(state: DatePickerState) = androidx.compose.material3.DatePicker(
    state = state,
    colors = DatePickerDefaults.colors(
        todayContentColor = MaterialTheme.accentInk,
        todayDateBorderColor = MaterialTheme.accentInk,
        currentYearContentColor = MaterialTheme.accentInk,
        dateTextFieldColors = accentFieldColors(),
    ),
)

/**
 * The clock's box being set takes the solid accent: it has no outline to
 * give, and the pale container is too near the other box to tell apart
 * in the dark.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TimePicker(state: TimePickerState) = androidx.compose.material3.TimePicker(
    state,
    colors = TimePickerDefaults.colors(
        timeSelectorSelectedContainerColor = MaterialTheme.colorScheme.primary,
        timeSelectorSelectedContentColor = MaterialTheme.colorScheme.onPrimary,
    ),
)

/** Typed, the box has a focus ring and an accent cursor, so it is tinted, not solid. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TimeInput(state: TimePickerState, modifier: Modifier = Modifier) = androidx.compose.material3.TimeInput(
    state,
    modifier,
    colors = TimePickerDefaults.colors(
        timeSelectorSelectedContainerColor = MaterialTheme.selectedTint,
        timeSelectorSelectedContentColor = MaterialTheme.accentInk,
    ),
)
