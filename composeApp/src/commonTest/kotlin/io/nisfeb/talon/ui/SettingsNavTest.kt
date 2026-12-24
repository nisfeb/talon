package io.nisfeb.talon.ui

import io.nisfeb.talon.ui.screens.SettingsNav
import io.nisfeb.talon.ui.screens.SettingsPage
import io.nisfeb.talon.ui.screens.SettingsPage.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SettingsNavTest {
    private val all = SettingsPage.entries.toList()
    private val noCalls = all - Calls - Shortcuts

    @Test
    fun `a phone with no start shows the list`() {
        assertNull(SettingsNav(noCalls, null, wide = false).page)
    }

    @Test
    fun `a start opens that page on a phone`() {
        assertEquals(Ai, SettingsNav(noCalls, Ai, wide = false).page)
    }

    @Test
    fun `back from a page goes to the list, and back from the list is not taken`() {
        val nav = SettingsNav(noCalls, Node, wide = false)
        assertTrue(nav.back())
        assertNull(nav.page)
        assertFalse(nav.back())
        assertNull(nav.page)
    }

    @Test
    fun `a wide window resolves to the start, else the first page`() {
        assertEquals(Orrery, SettingsNav(noCalls, Orrery, wide = true).resolve())
        assertEquals(Appearance, SettingsNav(noCalls, null, wide = true).resolve())
    }

    @Test
    fun `a start that is hidden falls back (phone list, wide first page)`() {
        val phone = SettingsNav(noCalls, Calls, wide = false)
        assertNull(phone.page)
        assertEquals(Appearance, SettingsNav(noCalls, Shortcuts, wide = true).resolve())
    }

    @Test
    fun `opening a page on a wide window does not change the list`() {
        val nav = SettingsNav(noCalls, null, wide = true)
        nav.open(Chats)
        assertEquals(Chats, nav.resolve())
        assertEquals(noCalls, nav.visible)
        assertFalse(nav.back(), "a wide window has no list to go back to")
    }

    @Test
    fun `a page that is not shown cannot be opened`() {
        val nav = SettingsNav(noCalls, null, wide = false)
        nav.open(Calls)
        assertNull(nav.page)
    }
}
