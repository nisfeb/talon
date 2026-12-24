package io.nisfeb.talon.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class CappedColumnTest {
    /** Left, width and height of the content, in dp, in a window [w] by 600dp. */
    private fun measured(w: Dp, cap: Dp): Triple<Float, Float, Float> {
        var out = Triple(0f, 0f, 0f)
        runComposeUiTest {
            setContent {
                Box(Modifier.requiredSize(w, 600.dp).testTag("o")) {
                    CappedColumn(cap) { Box(Modifier.fillMaxSize().testTag("c")) }
                }
            }
            val b = onNodeWithTag("c").fetchSemanticsNode().boundsInRoot
            val o = onNodeWithTag("o").fetchSemanticsNode().boundsInRoot
            val px = onNodeWithTag("c").fetchSemanticsNode().layoutInfo.density.density
            out = Triple((b.left - o.left) / px, b.width / px, b.height / px)
        }
        return out
    }

    @Test
    fun `in a wide window the content is capped and centred`() {
        val (left, width, _) = measured(1200.dp, 680.dp)
        assertEquals(680f, width, 0.6f)
        assertEquals(260f, left, 0.6f)
    }

    @Test
    fun `in a window narrower than the cap nothing changes, and the height is whole`() {
        val (left, width, height) = measured(400.dp, 680.dp)
        assertEquals(400f, width, 0.6f)
        assertEquals(0f, left, 0.6f)
        assertEquals(600f, height, 0.6f)
    }
}
