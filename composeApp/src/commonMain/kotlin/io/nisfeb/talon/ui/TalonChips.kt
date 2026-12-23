package io.nisfeb.talon.ui

import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import io.nisfeb.talon.ui.theme.accentInk
import io.nisfeb.talon.ui.theme.selectedTint

/**
 * Material's filter chip, chosen as everything else is: see
 * [selectedLook]. Disabled keeps Material's own colours.
 * MaterialChipsGuardTest keeps app code on this one.
 */
@Composable
fun FilterChip(
    selected: Boolean,
    onClick: () -> Unit,
    label: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    leadingIcon: @Composable (() -> Unit)? = null,
    trailingIcon: @Composable (() -> Unit)? = null,
    shape: Shape = FilterChipDefaults.shape,
) = androidx.compose.material3.FilterChip(
    selected, onClick, label, modifier, enabled, leadingIcon, trailingIcon, shape,
    colors = FilterChipDefaults.filterChipColors(
        selectedContainerColor = MaterialTheme.selectedTint,
        selectedLabelColor = MaterialTheme.accentInk,
        selectedLeadingIconColor = MaterialTheme.accentInk,
        selectedTrailingIconColor = MaterialTheme.accentInk,
    ),
    border = FilterChipDefaults.filterChipBorder(
        enabled, selected,
        selectedBorderColor = MaterialTheme.accentInk,
        selectedBorderWidth = selectedOutline().width,
    ),
)
