package io.nisfeb.talon.ui

import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.nisfeb.talon.ui.theme.TalonTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The wide window's sidebar, with labels and as icons alone. */
@OptIn(ExperimentalTestApi::class)
class SidebarTest {
    private val did = mutableListOf<String>()

    private fun ComposeUiTest.sidebar(
        labelled: Boolean,
        items: List<RailItem> = listOf(RailItem.Home, RailItem.Chats, RailItem.Mail),
        current: RailItem? = RailItem.Chats,
        toggle: Boolean = true,
        switch: Boolean = true,
        dark: Boolean = false,
        height: Dp = 700.dp,
    ) = setContent {
        TalonTheme(darkTheme = dark) {
            CompositionLocalProvider(LocalDensity provides Density(1f, 1f)) {
                Box(Modifier.height(height).testTag("frame")) {
                    Sidebar(
                        items, current, MenuBadges(chats = 7), NavProfile("~zod", "Zod", null, null), labelled,
                        onItem = { did += it.name },
                        onToggle = if (toggle) ({ did += "toggle" }) else null,
                        onHide = { did += "hide ${it.name}" },
                        onEditMenu = { did += "edit" },
                        onSwitchShip = if (switch) ({ did += "switch" }) else null,
                    )
                }
            }
        }
    }

    private fun ComposeUiTest.width() = onNodeWithTag("frame").fetchSemanticsNode().size.width

    @Test
    fun `labelled, it is 184dp and says each section and its count`() {
        for (dark in listOf(false, true)) runComposeUiTest {
            sidebar(labelled = true, dark = dark)
            assertEquals(184, width())
            onNodeWithText("Chats").assertIsSelected()
            onNodeWithContentDescription("Chats, 7 unread").assertExists()
            onNodeWithText("7").assertExists()
            val tops = listOf("Home", "Chats", "Mail", "Settings", "Collapse", "Zod")
                .map { onNodeWithText(it).fetchSemanticsNode().boundsInRoot.top }
            assertEquals(tops.sorted().distinct(), tops, "Settings and the profile last")
            assertTrue(tops[3] > 500f, "at the foot, not under the sections")
        }
    }

    @Test
    fun `collapsed, it is 64dp and the names are still heard`() {
        for (dark in listOf(false, true)) runComposeUiTest {
            sidebar(labelled = false, dark = dark)
            assertEquals(64, width())
            assertTrue(onAllNodesWithText("Chats").fetchSemanticsNodes().isEmpty(), "icons alone")
            onNodeWithContentDescription("Chats, 7 unread").assertIsSelected()
            for (name in listOf("Home", "Mail", "Settings", "Expand", "My profile")) {
                onNodeWithContentDescription(name).assertExists()
            }
        }
    }

    @Test
    fun `everything in it answers, with labels and without`() {
        for (labelled in listOf(true, false)) runComposeUiTest {
            did.clear()
            sidebar(labelled)
            fun click(text: String, icon: String = text) =
                (if (labelled) onNodeWithText(text) else onNodeWithContentDescription(icon)).performClick()
            click("Mail"); click("Settings"); click("Collapse", "Expand"); click("Zod", "My profile")
            onNodeWithContentDescription("Switch node").performClick()
            assertEquals(listOf("Mail", "Settings", "toggle", "Profile", "switch"), did.toList())
        }
    }

    @Test
    fun `with no room for labels there is no toggle, and one ship has no switcher`() = runComposeUiTest {
        sidebar(labelled = false, toggle = false, switch = false)
        onNodeWithContentDescription("Settings").assertExists()
        assertTrue(onAllNodesWithContentDescription("Expand").fetchSemanticsNodes().isEmpty())
        assertTrue(onAllNodesWithContentDescription("Switch node").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun `a right click hides a section or edits the menu, but never hides Chats`() = runComposeUiTest {
        sidebar(labelled = true)
        onNodeWithText("Mail").performMouseInput { rightClick() }
        onNodeWithText("Hide from menu").performClick()
        onNodeWithText("Chats").performMouseInput { rightClick() }
        onNodeWithText("Edit menu").assertExists()
        assertTrue(onAllNodesWithText("Hide from menu").fetchSemanticsNodes().isEmpty(), "Chats stays")
        onNodeWithText("Edit menu").performClick()
        assertEquals(listOf("hide Mail", "edit"), did.toList())
    }

    @Test
    fun `a short window scrolls the sections and keeps Settings in reach`() = runComposeUiTest {
        sidebar(labelled = true, items = sidebarItems(RailItem.entries, RailItem.entries.associateWith { true }), height = 360.dp)
        val settings = onNodeWithText("Settings").fetchSemanticsNode().boundsInRoot
        assertTrue(settings.height > 30f && settings.bottom <= 360f, "$settings")
        onNodeWithText("Orrery").performScrollTo().performClick()
        assertEquals(listOf("Actions"), did.toList())
    }
}
