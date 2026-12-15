package io.nisfeb.talon.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RailItemTest {

    @Test
    fun `default visibility enables Chat, Calendar, Profile, Invites, Settings and hides secondary items`() {
        val defaults = emptyMap<RailItem, Boolean>()
        val expectedOn = setOf(
            RailItem.Chats,
            RailItem.Calendar,
            RailItem.Profile,
            RailItem.Invites,
            RailItem.Settings,
        )
        val expectedOff = setOf(
            RailItem.Home,
            RailItem.Mail,
            RailItem.Tasks,
            RailItem.Statuses,
            RailItem.Bookmarks,
            RailItem.Activity,
            RailItem.Assistant,
            RailItem.Administration,
            RailItem.Actions,
        )
        assertEquals(RailItem.entries.toSet(), expectedOn + expectedOff)
        for (item in expectedOn) {
            assertTrue(item.defaultVisible, "$item should default ON")
            assertTrue(defaults.isVisible(item), "$item should be visible by default")
        }
        for (item in expectedOff) {
            assertFalse(item.defaultVisible, "$item should default OFF")
            assertFalse(defaults.isVisible(item), "$item should be hidden by default")
        }
    }

    @Test
    fun `isVisible respects explicit overrides and keeps Chats always visible`() {
        val overrides = mapOf(
            RailItem.Chats to false,
            RailItem.Calendar to false,
            RailItem.Mail to true,
            RailItem.Home to true,
        )
        assertTrue(overrides.isVisible(RailItem.Chats), "Chats is always visible")
        assertFalse(overrides.isVisible(RailItem.Calendar), "default-on item explicitly hidden")
        assertTrue(overrides.isVisible(RailItem.Mail), "default-off item explicitly shown")
        assertTrue(overrides.isVisible(RailItem.Home), "default-off item explicitly shown")
        assertFalse(overrides.isVisible(RailItem.Tasks), "untouched default-off item stays off")
        assertTrue(overrides.isVisible(RailItem.Invites), "untouched default-on item stays on")
    }

    @Test
    fun `every RailTab has a RailItem of the same name`() {
        // Pinned the contract so adding a RailTab without a RailItem
        // would surface here, not as a runtime crash in the rail code.
        for (tab in RailTab.entries) {
            val item = railItemOrNull(tab.name)
            assertNotNull(item, "RailTab $tab has no matching RailItem")
            assertTrue(item!!.isPaneTab, "RailItem ${tab.name} should be a pane tab")
        }
    }

    @Test
    fun `railItemOrNull returns null for null, blank, unknown`() {
        assertNull(railItemOrNull(null))
        assertNull(railItemOrNull(""))
        assertNull(railItemOrNull("   "))
        assertNull(railItemOrNull("NotAValue"))
    }

    // ---- sanitizeRailItemOrder ---------------------------------------

    @Test
    fun `sanitizeRailItemOrder de-duplicates with first-occurrence-wins`() {
        val input = listOf(
            RailItem.Statuses,
            RailItem.Chats,
            RailItem.Statuses,  // duplicate; should be ignored
            RailItem.Bookmarks,
        )
        val out = sanitizeRailItemOrder(input)
        // Statuses appears once, at its first position
        assertEquals(1, out.count { it == RailItem.Statuses })
        assertTrue(out.indexOf(RailItem.Statuses) < out.indexOf(RailItem.Bookmarks))
    }

    @Test
    fun `sanitizeRailItemOrder appends missing enum values at declaration position`() {
        // User reordered some items; the rest haven't been touched yet
        // (e.g. a future enum addition the user's saved config
        // doesn't know about). Missing items should land at their
        // declaration index — not always at the end.
        //
        // Use a partial input where the user has put Settings + Chats
        // first, leaving the others to fall in. The trailing fill is
        // RailItem.entries minus the listed prefix, in declaration
        // order.
        val partial = listOf(RailItem.Settings, RailItem.Chats)
        val out = sanitizeRailItemOrder(partial)
        assertEquals(RailItem.Settings, out[0])
        assertEquals(RailItem.Chats, out[1])
        // Fill order matches enum declaration for the items not in `partial`
        val remaining = RailItem.entries.filter { it !in partial }
        assertEquals(remaining, out.drop(2))
    }

    // ---- enabledRailItems --------------------------------------------

    @Test
    fun `enabledRailItems applies order, visibility, and Chats always-on without feature gating`() {
        val order = listOf(RailItem.Assistant, RailItem.Actions, RailItem.Chats, RailItem.Mail, RailItem.Tasks)
        val visibility = mapOf(
            RailItem.Chats to false,
            RailItem.Assistant to true,
            RailItem.Actions to true,
            RailItem.Mail to false,
            RailItem.Tasks to true,
        )

        assertEquals(
            listOf(RailItem.Assistant, RailItem.Actions, RailItem.Chats, RailItem.Tasks),
            enabledRailItems(order, visibility),
        )
    }

    @Test
    fun `enabledRailItems drops items excluded by canOpen capability filter`() {
        val order = listOf(RailItem.Chats, RailItem.Assistant, RailItem.Actions)
        val visibility = mapOf(RailItem.Assistant to true, RailItem.Actions to true)
        assertEquals(
            listOf(RailItem.Chats, RailItem.Actions),
            enabledRailItems(order, visibility) { it != RailItem.Assistant },
        )
    }
}
