package io.nisfeb.talon.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** The widest a form's fields run. A field wider than this is hard to read across. */
val FORM_MAX_WIDTH = 640.dp

/** Fills the room it has, up to [FORM_MAX_WIDTH]. The cap comes first: after fillMaxWidth it cannot lower the minimum. */
fun Modifier.formWidth(): Modifier = widthIn(max = FORM_MAX_WIDTH).fillMaxWidth()

/**
 * A form's column. [modifier] is the scroll area and fills the window, so
 * its scrollbar stays at the window's edge; what is inside is one centred
 * column of at most [FORM_MAX_WIDTH], so every field in a form shares one
 * width.
 */
@Composable
fun FormColumn(
    modifier: Modifier = Modifier,
    verticalArrangement: Arrangement.Vertical = Arrangement.Top,
    content: @Composable ColumnScope.() -> Unit,
) = Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
    Column(Modifier.formWidth(), verticalArrangement = verticalArrangement, content = content)
}
