package io.nisfeb.talon.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DrawerSectionsTest {

    private val all = RailItem.entries.toList()

    @Test
    fun `default empty visibility shows only default-on sections`() {
        val out = drawerSections(all, emptyMap())
        assertEquals(
            listOf(
                RailItem.Chats,
                RailItem.Calendar,
                RailItem.Profile,
                RailItem.Invites,
                RailItem.Settings,
            ),
            out,
        )
    }

    @Test
    fun `hiding a default-on section leaves it out and enabling a default-off section shows it`() {
        val out = drawerSections(all, mapOf(RailItem.Invites to false, RailItem.Mail to true))
        assertTrue(RailItem.Invites !in out)
        assertTrue(RailItem.Mail in out)
        assertTrue(RailItem.Bookmarks !in out)
    }

    @Test
    fun `hiding everything still leaves a way back`() {
        val out = drawerSections(all, all.associateWith { false })
        assertEquals(listOf(RailItem.Chats, RailItem.Settings), out)
    }

    @Test
    fun `a section this host cannot open is left out, settings included`() {
        // canOpen is the host saying "no such destination here", which
        // outranks the always-on rule: offering a row that goes
        // nowhere is worse than not offering it.
        val out = drawerSections(all, emptyMap()) { it != RailItem.Settings }
        assertTrue(RailItem.Settings !in out)
    }

    @Test
    fun `order is preserved`() {
        val reversed = all.reversed()
        val allVisible = all.associateWith { true }
        assertEquals(reversed, drawerSections(reversed, allVisible))
    }

    @Test
    fun `keeps Settings when hidden while respecting other visibility toggles`() {
        // Mirrors App.kt's SectionsDrawer call: hiding Settings on desktop syncs
        // Settings=false, yet the phone drawer must keep Settings reachable, and
        // unconfigured features (Assistant, Orrery) remain visible when left on.
        val out = drawerSections(
            order = all,
            visibility = mapOf(
                RailItem.Settings to false,
                RailItem.Mail to false,
                RailItem.Assistant to true,
                RailItem.Actions to true,
            ),
        )
        assertTrue(RailItem.Settings in out, "Settings must stay in the phone drawer")
        assertTrue(RailItem.Mail !in out, "user-hidden item stays hidden")
        assertTrue(RailItem.Assistant in out, "Assistant stays visible so it can prompt setup")
        assertTrue(RailItem.Actions in out, "Orrery stays visible so it can prompt setup")
    }
}
