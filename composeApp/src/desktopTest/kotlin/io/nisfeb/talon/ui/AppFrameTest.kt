package io.nisfeb.talon.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import kotlin.test.Test
import kotlin.test.assertEquals

/** The menu around every section: a sidebar where there is width, a bar where there is not. */
@OptIn(ExperimentalTestApi::class)
class AppFrameTest {

    private var wide by mutableStateOf(true)
    private var bar by mutableStateOf(false)

    /** The frame, with content that pads for the safe areas itself, as the real screens do. */
    private fun ComposeUiTest.frame(safe: WindowInsets = WindowInsets(0)) = setContent {
        Box(Modifier.size(800.dp, 600.dp)) {
            AppFrame(
                wide = wide, bar = bar, safeArea = safe,
                sidebar = { Box(Modifier.fillMaxHeight().width(RAIL_WIDTH).testTag("side")) },
                bottomBar = { Box(Modifier.fillMaxWidth().height(64.dp).testTag("bar")) },
            ) {
                Box(Modifier.fillMaxSize().windowInsetsPadding(safe).testTag("content")) {
                    var taps by remember { mutableStateOf(0) }
                    androidx.compose.material3.TextButton(onClick = { taps++ }) { Text("taps $taps") }
                    Text(if (LocalRailShown.current) "beside a sidebar" else "no sidebar", Modifier.testTag("told"))
                }
            }
        }
    }

    private fun ComposeUiTest.at(tag: String) = onNodeWithTag(tag).getBoundsInRoot()

    @Test
    fun `wide has the sidebar beside the section, and tells it so`() = runComposeUiTest {
        wide = true; bar = false
        frame()
        assertEquals(0.dp, at("side").left)
        assertEquals(RAIL_WIDTH, at("content").left)
        assertEquals(800.dp, at("content").right)
        onNodeWithTag("bar").assertDoesNotExist()
        onNodeWithText("beside a sidebar").assertExists()
    }

    @Test
    fun `narrow has the bar under the section, and nothing where it is hidden`() = runComposeUiTest {
        wide = false; bar = true
        frame()
        onNodeWithTag("side").assertDoesNotExist()
        onNodeWithText("no sidebar").assertExists()
        assertEquals(536.dp, at("content").bottom)
        assertEquals(536.dp, at("bar").top)
        assertEquals(600.dp, at("bar").bottom)
        bar = false
        waitForIdle()
        onNodeWithTag("bar").assertDoesNotExist()
        assertEquals(600.dp, at("content").bottom, "the section has the whole window")
    }

    @Test
    fun `the section keeps what it holds as the window changes`() = runComposeUiTest {
        wide = true; bar = false
        frame()
        onNodeWithText("taps 0").performClick()
        onNodeWithText("taps 1").assertExists()
        wide = false; bar = true
        waitForIdle()
        onNodeWithText("taps 1").assertExists()
        bar = false
        waitForIdle()
        onNodeWithText("taps 1").assertExists()
        wide = true
        waitForIdle()
        onNodeWithText("taps 1").assertExists()
    }

    // A home indicator: the bar sits above it, and the section, which pads
    // for it too, must not leave the same strip again above the bar.
    @Test
    fun `the bar takes the bottom safe area, once`() = runComposeUiTest {
        val safe = WindowInsets(top = 40.dp, bottom = 34.dp)
        wide = false; bar = true
        frame(safe)
        assertEquals(600.dp - 34.dp, at("bar").bottom)
        assertEquals(600.dp - 34.dp - 64.dp, at("content").bottom)
        assertEquals(40.dp, at("content").top, "the clock's strip is still the section's to leave")
        bar = false
        waitForIdle()
        assertEquals(600.dp - 34.dp, at("content").bottom, "with no bar the section leaves it itself")
    }

    // The bar goes as the keyboard rises: what it took of the safe area is
    // the section's again at once, keyboard and all.
    @Test
    fun `the section sits on the keyboard once the bar has made way`() = runComposeUiTest {
        var keyboard by mutableStateOf(0)
        val safe = object : WindowInsets {
            override fun getLeft(density: androidx.compose.ui.unit.Density, layoutDirection: androidx.compose.ui.unit.LayoutDirection) = 0
            override fun getRight(density: androidx.compose.ui.unit.Density, layoutDirection: androidx.compose.ui.unit.LayoutDirection) = 0
            override fun getTop(density: androidx.compose.ui.unit.Density) = 0
            override fun getBottom(density: androidx.compose.ui.unit.Density) = maxOf(34, keyboard)
        }
        wide = false; bar = true
        frame(safe)
        keyboard = 300; bar = false
        waitForIdle()
        assertEquals(300.dp, at("content").bottom)
        keyboard = 0; bar = true
        waitForIdle()
        assertEquals(600.dp - 34.dp - 64.dp, at("content").bottom)
    }

    // An iPhone on its side: the sidebar inside the left safe area, and the
    // section with none of its own beside it.
    @Test
    fun `the side safe areas are taken once, around the sidebar and the section`() = runComposeUiTest {
        val safe = WindowInsets(left = 59.dp, right = 59.dp, bottom = 21.dp)
        wide = true; bar = false
        frame(safe)
        assertEquals(59.dp, at("side").left)
        assertEquals(600.dp - 21.dp, at("side").height, "clear of the home indicator")
        assertEquals(59.dp + RAIL_WIDTH, at("content").left)
        assertEquals(800.dp - 59.dp, at("content").right)
        assertEquals(600.dp - 21.dp, at("content").bottom)
    }

    // An iPhone on its side, 852 by 393: every pane padded for both safe
    // areas itself, so the list kept about half its 240 points and the chat
    // lost 59 on the side by the list (sneagan, 2026-10-09).
    @Test
    fun `on an iPhone's side the list and the chat keep their widths, with nothing between them`() = runComposeUiTest {
        val safe = WindowInsets(left = 59.dp, right = 59.dp)
        fun pane(tag: String) = Modifier.fillMaxSize().windowInsetsPadding(safe).testTag(tag)
        setContent {
            Box(Modifier.size(852.dp, 393.dp)) {
                AppFrame(wide = true, bar = false, safeArea = safe, sidebar = { Box(Modifier.fillMaxHeight().width(RAIL_WIDTH)) }, bottomBar = {}) {
                    DesktopShell(
                        expanded = true, list = { Box(pane("list")) }, detail = { Box(pane("chat")) },
                        listFraction = 0.30f, onListFractionChange = {},
                    )
                }
            }
        }
        assertEquals(59.dp + RAIL_WIDTH, at("list").left)
        assertEquals(MIN_LIST_WIDTH, at("list").width)
        assertEquals(at("list").right + HANDLE_WIDTH, at("chat").left)
        assertEquals(852.dp - 59.dp, at("chat").right)
    }

    @Test
    fun `the left safe area is the sidebar's colour, not a bare strip`() = runComposeUiTest {
        setContent {
            Box(Modifier.size(852.dp, 393.dp).testTag("app")) {
                AppFrame(
                    wide = true, bar = false, safeArea = WindowInsets(left = 59.dp),
                    sidebar = { Sidebar(listOf(RailItem.Chats), RailItem.Chats, MenuBadges(), NavProfile("~zod", null, null, null), false, {}, null, {}, {}, null) },
                    bottomBar = {},
                ) {}
            }
        }
        val img = onNodeWithTag("app").captureToImage().toPixelMap()
        fun at(x: androidx.compose.ui.unit.Dp) = with(density) { img[x.roundToPx(), 200.dp.roundToPx()] }
        assertEquals(at(63.dp), at(20.dp))
    }
}
