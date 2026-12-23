package io.nisfeb.talon.ui

import io.nisfeb.talon.mail.MailAvailability
import io.nisfeb.talon.orrery.OrreryAvailability
import io.nisfeb.talon.ui.RailItem.Actions
import io.nisfeb.talon.ui.RailItem.Administration
import io.nisfeb.talon.ui.RailItem.Calendar
import io.nisfeb.talon.ui.RailItem.Chats
import io.nisfeb.talon.ui.RailItem.Home
import io.nisfeb.talon.ui.RailItem.Mail
import io.nisfeb.talon.ui.RailItem.Profile
import io.nisfeb.talon.ui.RailItem.Settings
import io.nisfeb.talon.ui.RailItem.Tasks
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Which sections the phone's bar, its More sheet and the desktop sidebar hold. */
class NavItemsTest {
    private val order = RailItem.entries.toList()
    private val all = order.associateWith { true }
    private val none = order.associateWith { false }

    @Test
    fun `the bar holds the first four of the owner's order`() {
        assertEquals(listOf(Home, Chats, Mail, Calendar), barItems(order, all))
        assertEquals(listOf(Tasks, Home, Chats, Mail), barItems(listOf(Tasks) + (order - Tasks), all))
    }

    @Test
    fun `the next one moves up for one that is hidden or cannot be opened`() {
        assertEquals(listOf(Home, Chats, Calendar, Tasks), barItems(order, all + (Mail to false)))
        assertEquals(listOf(Home, Chats, Calendar, Tasks), barItems(order, all) { it != Mail })
    }

    @Test
    fun `Settings and My profile take no place in the bar, the grid or the list`() {
        val first = listOf(Settings, Profile) + (order - Settings - Profile)
        assertEquals(listOf(Home, Chats, Mail, Calendar), barItems(first, all))
        for (items in listOf(moreItems(first, all), sidebarItems(first, all))) {
            assertTrue(Settings !in items && Profile !in items, "$items")
        }
    }

    @Test
    fun `with everything hidden the bar is Chats and More still has Moderation`() {
        assertEquals(listOf(Chats), barItems(order, none))
        assertEquals(listOf(Administration), moreItems(order, none))
        assertEquals(listOf(Chats), sidebarItems(order, none))
    }

    @Test
    fun `Moderation is in the bar or in More, never both`() {
        val first = listOf(Administration) + (order - Administration)
        assertTrue(Administration in barItems(first, all))
        assertTrue(Administration !in moreItems(first, all))
    }

    @Test
    fun `the bar and More share nothing and leave nothing out`() {
        for (vis in listOf(all, none, emptyMap(), all + (Mail to false))) {
            val (bar, more) = barItems(order, vis) to moreItems(order, vis)
            assertEquals(emptySet(), bar.toSet() intersect more.toSet())
            val shown = order.filter { vis.isVisible(it) }.toSet() - Settings - Profile
            assertEquals(shown + Administration, (bar + more).toSet())
        }
    }

    @Test
    fun `More leaves out what cannot be opened`() =
        assertTrue(RailItem.Assistant !in moreItems(order, all) { it != RailItem.Assistant })

    @Test
    fun `Mail the node does not have gives its place to the next one, and waits in More`() {
        val onNode = { item: RailItem -> onNode(item, MailAvailability.NO_GRUBBERY, OrreryAvailability.UNKNOWN) }
        assertEquals(listOf(Home, Chats, Calendar, Tasks), barItems(order, all, onNode = onNode))
        assertTrue(Mail in moreItems(order, all, onNode = onNode), "still a way to install it")
    }

    @Test
    fun `only a node that answered without the app moves it`() {
        val mail = MailAvailability.entries.filter { !onNode(Mail, it, OrreryAvailability.MISSING) }
        assertEquals(listOf(MailAvailability.NO_GRUBBERY, MailAvailability.NOT_FETCHED), mail)
        val orrery = OrreryAvailability.entries.filter { !onNode(Actions, MailAvailability.NO_GRUBBERY, it) }
        assertEquals(listOf(OrreryAvailability.MISSING), orrery)
        for (item in order - Mail - Actions) {
            assertTrue(onNode(item, MailAvailability.NO_GRUBBERY, OrreryAvailability.MISSING), "$item")
        }
    }

    @Test
    fun `the sidebar keeps the owner's order`() {
        val mine = order.reversed()
        assertEquals(mine - Settings - Profile, sidebarItems(mine, all))
    }
}
