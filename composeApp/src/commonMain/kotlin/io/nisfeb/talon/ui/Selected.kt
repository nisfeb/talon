package io.nisfeb.talon.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp
import io.nisfeb.talon.ui.theme.accentInk
import io.nisfeb.talon.ui.theme.selectedTint

/**
 * What is selected, drawn one way everywhere: a wash of the accent with
 * an outline in its ink. It was indigo, pale amber or solid amber by
 * screen, and none of them followed a profile colour. The solid accent
 * is left for the main action. The outline is drawn inside the bounds,
 * so choosing something never moves it.
 *
 * [rest] fills it while it is not selected; [strength] fades either, for
 * something disabled.
 */
@Composable
fun Modifier.selectedLook(
    selected: Boolean,
    shape: Shape = RoundedCornerShape(8.dp),
    rest: Color = Color.Transparent,
    strength: Float = 1f,
): Modifier {
    fun Color.faded() = copy(alpha = alpha * strength)
    val base = clip(shape).background((if (selected) MaterialTheme.selectedTint else rest).faded())
    return if (selected) base.border(1.dp, MaterialTheme.accentInk.faded(), shape) else base
}

/** The outline alone, for what takes a border of its own: a card, a button. */
@Composable
fun selectedOutline(): BorderStroke = BorderStroke(1.dp, MaterialTheme.accentInk)
