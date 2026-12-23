package io.nisfeb.talon.ui

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Pin the rail-item → freshness flag mapping. The DesktopShell
 * reads `menuBadges.forItem(item)` for every rail icon to decide
 * whether to render the dot — silently dropping a flag here means
 * the user never sees the freshness signal for that surface.
 */
class MenuBadgesTest {

    @Test
    fun `each flag lights only its own item`() {
        for ((b, own) in listOf(
            MenuBadges(statusesFresh = true) to RailItem.Statuses,
            MenuBadges(invites = 2) to RailItem.Invites,
            MenuBadges(assistantNews = true) to RailItem.Assistant,
            MenuBadges(notices = 1) to RailItem.Activity,
        )) {
            assertEquals(setOf(own), RailItem.entries.filter(b::forItem).toSet(), "$b")
        }
    }

    // The branch that took it away left a phone in Mail with no sign of a
    // followed thread's reply (review, 2026-11-05).
    @Test
    fun `the Chats icon shows a followed thread's reply, in the rail and the drawer`() {
        assertEquals(true, MenuBadges(threadsUnread = true).forItem(RailItem.Chats))
        assertEquals(true, MenuBadges(threadsUnread = true).byItem()[RailItem.Chats])
        assertEquals(false, MenuBadges().forItem(RailItem.Chats))
    }

    @Test
    fun `unread mail maps only to RailItem Mail, and the drawer gets it too`() {
        val b = MenuBadges(mail = NavBadge(3))
        assertEquals(setOf(RailItem.Mail), RailItem.entries.filter(b::forItem).toSet())
        assertEquals(true, b.byItem()[RailItem.Mail])
    }

    @Test
    fun `a badge says its number, and one with none is a dot`() {
        for ((badge, says) in listOf(NavBadge(7) to "7", NavBadge(99) to "99", NavBadge(100) to "99+", NavBadge(50, more = true) to "50+", NavBadge() to null)) {
            assertEquals(says, badge.label, "$badge")
        }
    }

    @Test
    fun `each number is its own item's, and none is no badge`() {
        val b = MenuBadges(chats = 4, mail = NavBadge(50, more = true), invites = 1, calendarOffers = 2, actions = 3, notices = 5, statusesFresh = true, assistantNews = true)
        assertEquals(
            mapOf(
                RailItem.Chats to NavBadge(4), RailItem.Mail to NavBadge(50, more = true), RailItem.Invites to NavBadge(1),
                RailItem.Calendar to NavBadge(2), RailItem.Actions to NavBadge(3), RailItem.Activity to NavBadge(5),
                RailItem.Statuses to NavBadge(), RailItem.Assistant to NavBadge(),
            ),
            RailItem.entries.mapNotNull { i -> b.badge(i)?.let { i to it } }.toMap(),
        )
        assertEquals(emptyList(), RailItem.entries.filter { MenuBadges().badge(it) != null })
    }

    @Test
    fun `unread chats say how many, though a followed thread waits too`() =
        assertEquals(NavBadge(4), MenuBadges(chats = 4, threadsUnread = true).badge(RailItem.Chats))

    @Test
    fun `More adds up what is behind it`() {
        val b = MenuBadges(invites = 2, actions = 3, mail = NavBadge(50, more = true), statusesFresh = true)
        assertEquals(NavBadge(5), b.combined(listOf(RailItem.Invites, RailItem.Actions, RailItem.Statuses)))
        assertEquals(NavBadge(52, more = true), b.combined(listOf(RailItem.Invites, RailItem.Mail)))
        assertEquals(NavBadge(), b.combined(listOf(RailItem.Statuses, RailItem.Tasks)))
        assertEquals(null, b.combined(listOf(RailItem.Tasks)))
        assertEquals(null, b.combined(emptyList()))
    }
}
