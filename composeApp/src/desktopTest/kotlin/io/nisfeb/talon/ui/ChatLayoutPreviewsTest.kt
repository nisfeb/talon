package io.nisfeb.talon.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import io.nisfeb.talon.ui.theme.TalonTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class ChatLayoutPreviewsTest {

    @Test
    fun `DensityPresetPicker shows all three visual thumbnails and updates selection`() = runComposeUiTest {
        var selected by mutableStateOf(Density.Comfortable)
        setContent {
            TalonTheme(darkTheme = false) {
                Box(Modifier.width(420.dp)) {
                    DensityPresetPicker(
                        selected = selected,
                        bubbles = true,
                        onSelect = { selected = it },
                    )
                }
            }
        }
        waitForIdle()

        onNodeWithTag("density-preset-compact").assertIsDisplayed().assertIsNotSelected()
        onNodeWithTag("density-preset-comfortable").assertIsDisplayed().assertIsSelected()
        onNodeWithTag("density-preset-cozy").assertIsDisplayed().assertIsNotSelected()

        onNodeWithTag("density-thumbnail-compact", useUnmergedTree = true).assertIsDisplayed().assertHeightIsAtLeast(60.dp)
        onNodeWithTag("density-thumbnail-comfortable", useUnmergedTree = true).assertIsDisplayed().assertHeightIsAtLeast(60.dp)
        onNodeWithTag("density-thumbnail-cozy", useUnmergedTree = true).assertIsDisplayed().assertHeightIsAtLeast(60.dp)

        onNodeWithText("Dense").assertIsDisplayed()
        onNodeWithText("Default").assertIsDisplayed()
        onNodeWithText("Roomy").assertIsDisplayed()

        onNodeWithTag("density-preset-compact").performClick()
        waitForIdle()
        assertEquals(Density.Compact, selected)
        onNodeWithTag("density-preset-compact").assertIsSelected()
        onNodeWithTag("density-preset-comfortable").assertIsNotSelected()

        onNodeWithTag("density-preset-cozy").performClick()
        waitForIdle()
        assertEquals(Density.Cozy, selected)
        onNodeWithTag("density-preset-cozy").assertIsSelected()
    }

    @Test
    fun `ChatLayoutPresetPicker shows Telegram-style Bubbles and Slack-style Rows thumbnails and updates selection`() = runComposeUiTest {
        var bubbles by mutableStateOf(true)
        setContent {
            TalonTheme(darkTheme = false) {
                Box(Modifier.width(420.dp)) {
                    ChatLayoutPresetPicker(
                        bubbles = bubbles,
                        density = Density.Comfortable,
                        onSelect = { bubbles = it },
                    )
                }
            }
        }
        waitForIdle()

        onNodeWithTag("chat-layout-preset-bubbles").assertIsDisplayed().assertIsSelected()
        onNodeWithTag("chat-layout-preset-rows").assertIsDisplayed().assertIsNotSelected()
        onNodeWithContentDescription("Telegram-style bubbles layout preview").assertIsDisplayed()
        onNodeWithContentDescription("Slack-style rows layout preview").assertIsDisplayed()
        onNodeWithText("Telegram-style").assertIsDisplayed()
        onNodeWithText("Slack-style").assertIsDisplayed()

        onNodeWithTag("chat-layout-preset-rows").performClick()
        waitForIdle()
        assertEquals(false, bubbles)
        onNodeWithTag("chat-layout-preset-rows").assertIsSelected()
        onNodeWithTag("chat-layout-preset-bubbles").assertIsNotSelected()
    }

    @Test
    fun `Bubbles and Rows thumbnails render visually distinct pixels`() = runComposeUiTest {
        setContent {
            TalonTheme(darkTheme = false) {
                Box(Modifier.width(420.dp)) {
                    ChatLayoutPresetPicker(
                        bubbles = true,
                        density = Density.Comfortable,
                        onSelect = {},
                    )
                }
            }
        }
        waitForIdle()

        val bubblesMap = onNodeWithTag("chat-layout-thumbnail-bubbles", useUnmergedTree = true).captureToImage().toPixelMap()
        val rowsMap = onNodeWithTag("chat-layout-thumbnail-rows", useUnmergedTree = true).captureToImage().toPixelMap()
        val w = minOf(bubblesMap.width, rowsMap.width)
        val h = minOf(bubblesMap.height, rowsMap.height)
        var differing = 0
        for (y in 0 until h step 2) {
            for (x in 0 until w step 2) {
                if (bubblesMap[x, y] != rowsMap[x, y]) differing++
            }
        }
        val sampled = ((w + 1) / 2) * ((h + 1) / 2)
        assertTrue(differing > sampled / 10, "Bubbles and Rows thumbnails should differ substantially ($differing/$sampled pixels)")
    }

    @Test
    fun `Compact and Cozy density thumbnails render visually distinct pixels`() = runComposeUiTest {
        setContent {
            TalonTheme(darkTheme = false) {
                Box(Modifier.width(420.dp)) {
                    DensityPresetPicker(
                        selected = Density.Comfortable,
                        bubbles = true,
                        onSelect = {},
                    )
                }
            }
        }
        waitForIdle()

        val compactMap = onNodeWithTag("density-thumbnail-compact", useUnmergedTree = true).captureToImage().toPixelMap()
        val cozyMap = onNodeWithTag("density-thumbnail-cozy", useUnmergedTree = true).captureToImage().toPixelMap()
        val w = minOf(compactMap.width, cozyMap.width)
        val h = minOf(compactMap.height, cozyMap.height)
        var differing = 0
        for (y in 0 until h step 2) {
            for (x in 0 until w step 2) {
                if (compactMap[x, y] != cozyMap[x, y]) differing++
            }
        }
        val sampled = ((w + 1) / 2) * ((h + 1) / 2)
        assertTrue(differing > sampled / 10, "Compact and Cozy thumbnails should differ substantially ($differing/$sampled pixels)")
    }

    @Test
    fun `narrow screens stack preset cards vertically without clipping`() = runComposeUiTest {
        setContent {
            TalonTheme(darkTheme = false) {
                Box(Modifier.width(240.dp)) {
                    DensityPresetPicker(
                        selected = Density.Compact,
                        bubbles = false,
                        onSelect = {},
                    )
                }
            }
        }
        waitForIdle()

        val compactTop = onNodeWithTag("density-preset-compact").fetchSemanticsNode().boundsInRoot.top
        val comfortableTop = onNodeWithTag("density-preset-comfortable").fetchSemanticsNode().boundsInRoot.top
        val cozyTop = onNodeWithTag("density-preset-cozy").fetchSemanticsNode().boundsInRoot.top
        assertTrue(compactTop < comfortableTop && comfortableTop < cozyTop, "cards stack vertically when narrow")
    }

    @Test
    fun `MessageBubble padding and rendered dimensions visibly grow from Compact to Comfortable to Cozy`() = runComposeUiTest {
        val settings = InMemoryUiSettings()
        setContent {
            TalonTheme(darkTheme = false) {
                CompositionLocalProvider(*chatDensityLocals(settings)) {
                    MessageBubble(
                        kind = BubbleKind.Mine,
                        modifier = Modifier.testTag("sample-bubble"),
                    ) {
                        Text("Hello world")
                    }
                }
            }
        }

        fun measure(): Pair<Float, Float> {
            waitForIdle()
            val b = onNodeWithTag("sample-bubble").fetchSemanticsNode().boundsInRoot
            return b.width to b.height
        }

        settings.setDensity(Density.Compact)
        val (compactW, compactH) = measure()
        settings.setDensity(Density.Comfortable)
        val (comfW, comfH) = measure()
        settings.setDensity(Density.Cozy)
        val (cozyW, cozyH) = measure()

        assertTrue(compactW < comfW && comfW < cozyW, "bubble width should grow: $compactW < $comfW < $cozyW")
        assertTrue(compactH < comfH && comfH < cozyH, "bubble height should grow: $compactH < $comfH < $cozyH")
    }
}
