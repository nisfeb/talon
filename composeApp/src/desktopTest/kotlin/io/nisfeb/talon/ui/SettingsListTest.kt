package io.nisfeb.talon.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import io.nisfeb.talon.ui.screens.SettingsScreen
import io.nisfeb.talon.ui.theme.InMemoryThemePreference
import io.nisfeb.talon.ui.theme.TalonTheme
import io.nisfeb.talon.urbit.FakeAiSettings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Settings at a phone's width: a list, a value on each line, a page that goes back to it. */
@OptIn(ExperimentalTestApi::class)
class SettingsListTest {
    private val ui = InMemoryUiSettings()
    private val theme = InMemoryThemePreference()
    private var backs = 0

    private fun phone(
        startOn: io.nisfeb.talon.ui.screens.SettingsPage? = null,
        block: ComposeUiTest.() -> Unit,
    ) = runComposeUiTest {
        setContent {
            Box(Modifier.size(width = 390.dp, height = 800.dp)) {
                TalonTheme(darkTheme = false) {
                    SettingsScreen(
                        aiSettings = FakeAiSettings(), themePreference = theme, uiSettings = ui,
                        onBack = { backs++ }, startOn = startOn,
                    )
                }
            }
        }
        waitForIdle()
        block()
    }

    private fun ComposeUiTest.shows(text: String) = onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.tap(text: String) = onAllNodesWithText(text).onFirst().performClick().also { waitForIdle() }

    @Test
    fun `every visible page is a row with its value`() = phone {
        for ((label, value) in listOf(
            "Appearance" to "System, comfortable, system font",
            "Home" to "widget",
            "Chats" to "Bubbles",
            "Notifications" to "Always on",
            "AI" to "Off",
            "Assistant" to "Off",
            "General" to "12-hour time",
            "Your node" to "Not signed in",
            "Experimental" to "Off",
            "About" to io.nisfeb.talon.TalonBuild.versionName,
        )) {
            assertTrue(shows(label), "$label is a row")
            assertTrue(shows(value), "$label shows $value")
        }
        assertFalse(shows("Custom themes") || shows("Density"), "no page's content on the list")
    }

    @Test
    fun `the list hides Calls where there is no calling`() = phone {
        assertFalse(onAllNodesWithText("Calls").fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun `tapping a row opens the page and Back returns to the list`() = phone {
        tap("Appearance")
        assertTrue(shows("Density"), "the page")
        assertFalse(shows("Always on"), "not the list")
        onNodeWithContentDescription("Back").performClick()
        waitForIdle()
        assertTrue(shows("Always on"), "the list again")
        assertEquals(0, backs, "Back from a page does not leave Settings")
        onNodeWithContentDescription("Back").performClick()
        waitForIdle()
        assertEquals(1, backs, "Back from the list does")
    }

    @Test
    fun `a page opened from a deep link goes back to the list, not out of Settings`() =
        phone(startOn = io.nisfeb.talon.ui.screens.SettingsPage.Experimental) {
            assertTrue(shows("Power features"))
            onNodeWithContentDescription("Back").performClick()
            waitForIdle()
            assertEquals(0, backs)
            assertTrue(shows("Always on"))
        }

    @Test
    fun `a page's switches write to the same settings as on desktop`() = phone {
        tap("Chats")
        val before = ui.hideComposerButtons.value
        onAllNodesWithText("Hide composer buttons").onFirst().performScrollTo()
        val switches = onAllNodes(isToggleable())
        val y = onAllNodesWithText("Hide composer buttons").onFirst().fetchSemanticsNode().boundsInRoot.center.y
        val nearest = switches.fetchSemanticsNodes().indices
            .minBy { kotlin.math.abs(switches[it].fetchSemanticsNode().boundsInRoot.center.y - y) }
        switches[nearest].performClick()
        waitForIdle()
        assertEquals(!before, ui.hideComposerButtons.value)
    }

    @Test
    fun `a changed value shows in the list on return`() = phone {
        tap("Appearance")
        tap("Compact")
        assertEquals(Density.Compact, ui.density.value)
        onNodeWithContentDescription("Back").performClick()
        waitForIdle()
        assertTrue(shows("System, compact, system font"))
    }

    @Test
    fun `quiet hours show on the list once they are on`() {
        ui.setReach(ui.reach.value.copy(quiet = ui.reach.value.quiet.copy(on = true)))
        phone { assertTrue(shows("Quiet 10 PM to 7 AM")) }
    }
}
