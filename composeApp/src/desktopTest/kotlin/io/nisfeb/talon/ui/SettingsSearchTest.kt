package io.nisfeb.talon.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.nisfeb.talon.ui.screens.SETTINGS_INDEX
import io.nisfeb.talon.ui.screens.SettingsPage
import io.nisfeb.talon.ui.screens.SettingsScreen
import io.nisfeb.talon.ui.theme.InMemoryThemePreference
import io.nisfeb.talon.ui.theme.TalonTheme
import io.nisfeb.talon.urbit.FakeAiSettings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Search in Settings, on a phone behind an icon and on a wide window beside the title. */
@OptIn(ExperimentalTestApi::class)
class SettingsSearchTest {
    private val ui = InMemoryUiSettings()
    private var backs = 0

    private fun settings(width: Dp, startOn: SettingsPage? = null, block: ComposeUiTest.() -> Unit) = runComposeUiTest {
        setContent {
            Box(Modifier.size(width = width, height = 900.dp)) {
                TalonTheme(darkTheme = false) {
                    SettingsScreen(
                        aiSettings = FakeAiSettings(), themePreference = InMemoryThemePreference(), uiSettings = ui,
                        onBack = { backs++ }, startOn = startOn,
                    )
                }
            }
        }
        waitForIdle()
        block()
    }

    private fun ComposeUiTest.shows(text: String) = onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
    private fun ComposeUiTest.type(text: String) {
        onNodeWithTextField().performTextInput(text)
        waitForIdle()
    }
    private fun ComposeUiTest.onNodeWithTextField() = onNode(hasSetTextAction())
    private fun ComposeUiTest.onNode(m: androidx.compose.ui.test.SemanticsMatcher) = onAllNodes(m).onFirst()

    @Test
    fun `on a phone, typing a word lists where it is and a tap lands on that page`() = settings(390.dp) {
        onNodeWithContentDescription("Search settings").performClick()
        type("dark")
        assertTrue(shows("Theme") && shows("in Appearance"), "the hit and its page")
        onAllNodesWithText("Theme").onFirst().performClick()
        waitForIdle()
        assertTrue(shows("Density"), "Appearance is open")
        assertFalse(shows("in Appearance"), "the search is cleared")
        assertFalse(onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty(), "and the field is closed")
    }

    @Test
    fun `on a wide window, the field sits beside the title and a tap selects the rail row`() = settings(1280.dp) {
        assertTrue(onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty(), "the field is there without a tap")
        type("quiet")
        assertTrue(shows("in Notifications"))
        onAllNodesWithText("Quiet hours").onFirst().performClick()
        waitForIdle()
        assertTrue(onAllNodes(hasText("Notifications") and isSelected()).fetchSemanticsNodes().isNotEmpty(), "the rail row is chosen")
        assertFalse(shows("in Notifications"))
    }

    @Test
    fun `nothing matching says so`() = settings(1280.dp) {
        type("xyzzy")
        assertTrue(shows("Nothing matches"))
    }

    @Test
    fun `Back closes the search before it leaves Settings`() = settings(390.dp) {
        onNodeWithContentDescription("Search settings").performClick()
        type("dark")
        onNodeWithContentDescription("Back").performClick()
        waitForIdle()
        assertEquals(0, backs, "the first Back only closed the search")
        assertFalse(onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty())
        assertTrue(shows("Always on"), "the list is there")
        onNodeWithContentDescription("Back").performClick()
        waitForIdle()
        assertEquals(1, backs)
    }

    @Test
    fun `search from a deep-linked page works`() = settings(390.dp, startOn = SettingsPage.Experimental) {
        assertTrue(shows("Power features"))
        onNodeWithContentDescription("Search settings").performClick()
        type("density")
        onAllNodesWithText("Density").onFirst().performClick()
        waitForIdle()
        assertTrue(shows("Compact") && !shows("Power features"))
    }

    // The guard that stops the index going stale: every switch a page draws
    // has its label in the index, as a label or one of its other words.
    @Test
    fun `every switch label drawn on a page is in the index`() {
        val known = SETTINGS_INDEX.flatMap { listOf(it.label) + it.words }.map { it.lowercase() }.toSet()
        val missing = mutableListOf<String>()
        for (page in SettingsPage.entries) {
            settings(1280.dp, startOn = page) {
                val texts = onAllNodes(hasText("", substring = true)).fetchSemanticsNodes()
                val reach = 640f * density.density
                for (sw in onAllNodes(isToggleable()).fetchSemanticsNodes()) {
                    val b = sw.boundsInRoot
                    val near = texts.filter {
                        val t = it.boundsInRoot
                        t.right <= b.left + 1 && t.left >= b.right - reach && t.bottom >= b.center.y - 60 && t.top <= b.center.y + 60
                    }.flatMap { n -> n.config.filter { e -> e.key.name == "Text" }.flatMap { e -> (e.value as List<*>).map { a -> a.toString() } } }
                    if (near.none { it.lowercase() in known }) missing += "$page: $near"
                }
            }
        }
        assertTrue(missing.isEmpty(), "switches with no index entry:\n" + missing.joinToString("\n"))
    }
}
