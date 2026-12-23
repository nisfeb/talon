package io.nisfeb.talon.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import io.nisfeb.talon.ui.theme.TalonTheme
import io.nisfeb.talon.ui.theme.talonColors
import kotlin.test.Test
import kotlin.test.assertTrue

/** On a dark card the thin outline was one shade off the card, so Snooze and Decline looked like bare text. */
@OptIn(ExperimentalTestApi::class)
class OutlinedButtonBorderTest {
    private fun border(dark: Boolean) = runComposeUiTest {
        setContent {
            TalonTheme(darkTheme = dark) {
                Surface(color = MaterialTheme.colorScheme.surfaceVariant) {
                    Box(Modifier.testTag("card").padding(8.dp)) { OutlinedButton(onClick = {}) { Text("Snooze") } }
                }
            }
        }
        val px = onNodeWithTag("card").captureToImage().toPixelMap()
        val want = talonColors(dark).outline.toArgb()
        assertTrue((0 until 30).any { px[it, px.height / 2].toArgb() == want }, "outline drawn, dark $dark")
    }

    @Test
    fun `an outlined button shows its outline on a dark card`() = border(true)

    @Test
    fun `and on a light one`() = border(false)
}
