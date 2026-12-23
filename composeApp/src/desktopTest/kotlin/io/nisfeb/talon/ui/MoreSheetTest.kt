package io.nisfeb.talon.ui

import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.v2.runComposeUiTest
import io.nisfeb.talon.ui.theme.TalonTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** What the bottom bar has no room for: the other sections as tiles, then what is not a section. */
@OptIn(ExperimentalTestApi::class)
class MoreSheetTest {
    private val did = mutableListOf<String>()
    private val items = listOf(RailItem.Tasks, RailItem.Actions, RailItem.Statuses, RailItem.Activity)

    private fun ComposeUiTest.sheet(
        badges: MenuBadges = MenuBadges(),
        name: String? = "Zod",
        locations: Boolean = true,
        invite: Boolean = true,
    ) = setContent {
        TalonTheme(darkTheme = false) {
            MoreSheet(
                items, badges, NavProfile("~zod", name, null, null),
                onItem = { did += it.name },
                onContacts = { did += "Contacts" },
                onLocations = if (locations) ({ did += "Locations" }) else null,
                onEditMenu = { did += "Edit" },
                onInviteFriend = if (invite) ({ did += "Friend" }) else null,
                onDismiss = { did += "closed" },
            )
        }
    }

    private fun ComposeUiTest.at(text: String) = onNodeWithText(text).fetchSemanticsNode().boundsInRoot

    @Test
    fun `three tiles to a row, then Contacts, Edit menu and Settings`() = runComposeUiTest {
        sheet()
        assertEquals(at("Tasks").top, at("Statuses").top, "the third is beside the first")
        assertTrue(at("Activity").top >= at("Tasks").bottom, "the fourth is under it")
        assertEquals(at("Activity").top, at("Locations").top)
        val rows = listOf("Locations", "Contacts", "Invite a friend", "Edit menu", "Settings").map { at(it).top }
        assertEquals(rows.sorted().distinct(), rows)
        (listOf("Tasks", "Contacts", "Settings")).forEach { assertTrue(at(it).height >= 48f, "$it is a thumb high") }
    }

    @Test
    fun `choosing anything closes the sheet and goes there`() = runComposeUiTest {
        sheet()
        val each = listOf(
            "Orrery" to "Actions", "Locations" to "Locations", "Contacts" to "Contacts",
            "Invite a friend" to "Friend", "Edit menu" to "Edit", "Settings" to "Settings", "Zod" to "Profile",
        )
        for ((label, goes) in each) {
            did.clear()
            onNodeWithText(label).performScrollTo().performClick()
            assertEquals(listOf("closed", goes), did.toList(), label)
        }
    }

    @Test
    fun `the profile row names the ship under the name, and stands on the ship where there is none`() = runComposeUiTest {
        sheet(name = null)
        assertTrue(onAllNodesWithText("~zod", substring = true).fetchSemanticsNodes().isNotEmpty())
        onNodeWithText("View profile", substring = true).assertExists()
    }

    @Test
    fun `what waits is heard with the tile's name`() = runComposeUiTest {
        sheet(MenuBadges(actions = 3, statusesFresh = true))
        onNodeWithContentDescription("Orrery, 3 unread").assertExists()
        onNodeWithContentDescription("Statuses, unread").assertExists()
    }

    @Test
    fun `what this host cannot do is left out`() = runComposeUiTest {
        sheet(locations = false, invite = false)
        onNodeWithText("Contacts").assertExists()
        assertTrue(onAllNodesWithText("Locations").fetchSemanticsNodes().isEmpty())
        assertTrue(onAllNodesWithText("Invite a friend").fetchSemanticsNodes().isEmpty())
    }
}
