package io.nisfeb.talon.ui

/**
 * What waits in each section. Surfaces a badge on the rail
 * icon (via [DesktopShell]) and inside the kebab dropdown's
 * trailing icon (via DmListScreen's local computation). DmListScreen
 * still computes its own kebab signals from the same flows because
 * it also reads the underlying state for seen-marker writes — App.kt
 * computes a parallel set so the rail can show badges without
 * threading every data source through DmListScreen's call site.
 *
 * Default = no badges. The empty case is what fresh installs render
 * before any flows have collected.
 */
data class MenuBadges(
    /** Unread messages, as the chat list counts them. */
    val chats: Int = 0,
    /** The inbox's unread threads, null when none is or the ship has not said. */
    val mail: NavBadge? = null,
    val invites: Int = 0,
    /** Calendars other ships offered, waiting to be accepted. */
    val calendarOffers: Int = 0,
    /** What Orrery has proposed and waits for an answer to. */
    val actions: Int = 0,
    /** Unread non-chat notices (orrery, loop, armillary, invite) in Activity. */
    val notices: Int = 0,
    val statusesFresh: Boolean = false,
    /** An assistant run finished, or waits on a confirmation, while it was not on screen. */
    val assistantNews: Boolean = false,
    /** A thread the owner follows has unread replies: the Home Threads tab. */
    val threadsUnread: Boolean = false,
) {
    /** What [item] shows beside its name, or null for nothing. */
    fun badge(item: RailItem): NavBadge? = when (item) {
        // A followed thread's reply: from Mail or the calendar, the only
        // sign of it outside the chat list's Threads tab.
        RailItem.Chats -> number(chats) ?: dot(threadsUnread)
        RailItem.Mail -> mail
        RailItem.Invites -> number(invites)
        RailItem.Calendar -> number(calendarOffers)
        RailItem.Actions -> number(actions)
        RailItem.Activity -> number(notices)
        RailItem.Statuses -> dot(statusesFresh)
        RailItem.Assistant -> dot(assistantNews)
        else -> null
    }

    /** One badge for all of [items], for the More that hides them: their sum, or a dot where none has a number. */
    fun combined(items: List<RailItem>): NavBadge? {
        val all = items.mapNotNull(::badge)
        val counted = all.filter { it.count != null }
        return if (counted.isEmpty()) all.firstOrNull() else NavBadge(counted.sumOf { it.count!! }, counted.any { it.more })
    }

    /** Whether [item]'s icon has a dot, where there is no room for a number. */
    fun forItem(item: RailItem): Boolean = badge(item) != null

    /** Every item's dot, for the drawer. */
    fun byItem(): Map<RailItem, Boolean> = RailItem.entries.associateWith(::forItem)

    private fun number(n: Int) = if (n > 0) NavBadge(n) else null
    private fun dot(on: Boolean) = if (on) NavBadge() else null
}

/** What waits in a section: a [count], with [more] behind it that was not read, or neither for a plain dot. */
data class NavBadge(val count: Int? = null, val more: Boolean = false) {
    val label: String?
        get() = count?.let { if (it > 99) "99+" else if (more) "$it+" else "$it" }
}

/** [name] with what waits there, for a screen reader: "Chats, 7 unread". Null for nothing. */
fun NavBadge?.said(name: String): String? = this?.let { "$name, " + (label?.let { n -> "$n unread" } ?: "unread") }
