package io.nisfeb.talon.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onAllNodesWithText

/**
 * The colour of the avatar circle whose monogram reads [monogram]: the
 * pixel at the left edge of the letters, which is inside the circle and
 * left of the glyphs.
 */
@OptIn(ExperimentalTestApi::class)
fun ComposeUiTest.avatarTint(monogram: String): Color {
    val px = onAllNodesWithText(monogram, useUnmergedTree = true)[0].captureToImage().toPixelMap()
    return px[0, px.height / 2]
}

/** A colour as the tests write it: `#RRGGBB`. */
fun hexColor(hex: String): Color = parseHexColor(hex)!!
