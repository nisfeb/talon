package io.nisfeb.talon.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import io.nisfeb.talon.ui.theme.TalonTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The phone's bottom bar: four sections and More, at a thumb's size, saying what waits in each. */
@OptIn(ExperimentalTestApi::class)
class BottomBarTest {
    private val items = listOf(RailItem.Bookmarks, RailItem.Chats, RailItem.Mail, RailItem.Calendar)
    private val labels = listOf("Bookmarks", "Chats", "Mail", "Calendar", "More")
    private val went = mutableListOf<String>()
    private var page = Color.Unspecified

    private fun ComposeUiTest.bar(
        current: RailItem? = RailItem.Chats,
        badges: MenuBadges = MenuBadges(),
        more: NavBadge? = null,
        dark: Boolean = false,
        fontScale: Float = 1f,
    ) = setContent {
        TalonTheme(darkTheme = dark) {
            page = MaterialTheme.colorScheme.background
            CompositionLocalProvider(LocalDensity provides Density(1f, fontScale)) {
                Box(Modifier.width(360.dp)) {
                    BottomBar(items, current, badges, more, onItem = { went += it.name }, onMore = { went += "More" })
                }
            }
        }
    }

    @Test
    fun `five tabs in order share the width, each 64dp high`() = runComposeUiTest {
        bar()
        val bounds = labels.map { onNodeWithText(it).fetchSemanticsNode().boundsInRoot }
        assertEquals(bounds.map { it.left }.sorted(), bounds.map { it.left })
        bounds.forEach {
            assertEquals(64f, it.height)
            assertEquals(72f, it.width)
        }
    }

    @Test
    fun `a tap on a tab goes there, and on More opens the rest`() = runComposeUiTest {
        bar()
        labels.forEach { onNodeWithText(it).performClick() }
        assertEquals(listOf("Bookmarks", "Chats", "Mail", "Calendar", "More"), went.toList())
    }

    @Test
    fun `the section showing is the selected tab`() = runComposeUiTest {
        bar(current = RailItem.Mail)
        onNodeWithText("Mail").assertIsSelected()
        (labels - "Mail").forEach { onNodeWithText(it).assertIsNotSelected() }
    }

    @Test
    fun `a section from More marks More`() = runComposeUiTest {
        bar(current = RailItem.Activity)
        onNodeWithText("More").assertIsSelected()
    }

    @Test
    fun `nowhere in the menu marks nothing`() = runComposeUiTest {
        bar(current = null)
        labels.forEach { onNodeWithText(it).assertIsNotSelected() }
    }

    @Test
    fun `what waits is heard once, with the tab's name`() = runComposeUiTest {
        bar(badges = MenuBadges(chats = 7, mail = NavBadge(50, more = true)), more = NavBadge())
        onNodeWithContentDescription("Chats, 7 unread").assertIsSelected()
        onNodeWithContentDescription("Mail, 50+ unread").assertExists()
        onNodeWithContentDescription("More, unread").assertExists()
        // The number is drawn too, not only said.
        onNodeWithText("7").assertExists()
        val said = onNodeWithText("Calendar").fetchSemanticsNode().config
        assertTrue(SemanticsProperties.ContentDescription !in said, "nothing waits")
    }

    @Test
    fun `no label is cut with text at one and a half times its size`() = runComposeUiTest {
        bar(fontScale = 1.5f)
        for (label in labels) {
            val out = mutableListOf<TextLayoutResult>()
            onNodeWithText(label, useUnmergedTree = true).fetchSemanticsNode()
                .config[SemanticsActions.GetTextLayoutResult].action!!.invoke(out)
            val layout = out.single()
            assertEquals(1, layout.lineCount, label)
            assertTrue(layout.multiParagraph.maxIntrinsicWidth <= 72f, "$label is wider than its tab")
            assertTrue(layout.multiParagraph.maxIntrinsicWidth <= layout.size.width + 0.5f, "$label cut short")
        }
    }

    @Test
    fun `the selected tab's words read in light and dark`() {
        for (dark in listOf(false, true)) runComposeUiTest {
            bar(dark = dark)
            val out = mutableListOf<TextLayoutResult>()
            onNodeWithText("Chats", useUnmergedTree = true).fetchSemanticsNode()
                .config[SemanticsActions.GetTextLayoutResult].action!!.invoke(out)
            val ink = out.single().layoutInput.style.color
            assertTrue(contrast(ink, page) >= 4.5f, "dark=$dark")
        }
    }
}
