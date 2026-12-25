package io.nisfeb.talon.ui

import io.nisfeb.talon.mail.MailAvailability
import io.nisfeb.talon.orrery.OrreryAvailability

/**
 * Every clickable entry on the desktop rail. Superset of [RailTab]:
 * pane-tab items (Chats / Statuses / Bookmarks / Activity) still swap
 * the left pane via the existing activeRailTab plumbing; modal items
 * fire the same kebab handlers they always have.
 *
 * Order is canonical (declaration order). Reorder UI is deferred —
 * see the spec's "Out of scope" section.
 *
 * Sign out is intentionally not a RailItem — it's destructive and
 * stays exclusively in the kebab dropdown.
 */
enum class RailItem(
    val isPaneTab: Boolean,
    /** Whether a new user with no saved override sees this item on the sidebar. */
    val defaultVisible: Boolean,
) {
    Home(true, defaultVisible = false),
    Chats(true, defaultVisible = true),
    Mail(true, defaultVisible = false),
    Calendar(true, defaultVisible = true),
    /** The calendar's task list, by itself: add one, tick one, with no month to pass through. */
    Tasks(true, defaultVisible = false),
    Statuses(true, defaultVisible = false),
    Bookmarks(true, defaultVisible = false),
    Activity(true, defaultVisible = false),
    Assistant(false, defaultVisible = false),
    Profile(false, defaultVisible = true),
    Administration(false, defaultVisible = false),
    Invites(false, defaultVisible = true),
    /** Orrery's proposals, waiting for a yes or a no. */
    Actions(false, defaultVisible = false),
    Settings(false, defaultVisible = true),
    ;

    /**
     * Maps a pane-tab item to its [RailTab] counterpart for the
     * existing activeRailTab plumbing. Returns null for modal items
     * (which don't have a "selected" state).
     */
    fun toRailTab(): RailTab? = if (isPaneTab) RailTab.valueOf(name) else null
}

/**
 * Persistence helper. [RailItem.valueOf] throws on unknown names; this
 * version returns null on any parse failure so a future enum rename
 * doesn't blow up rows / wire entries that pre-date the change.
 */
fun railItemOrNull(name: String?): RailItem? {
    if (name.isNullOrBlank()) return null
    return runCatching { RailItem.valueOf(name) }.getOrNull()
}

/**
 * Read-site helper: falls back to [RailItem.defaultVisible] if not in
 * the map. The Map is sparse — only contains rows for items whose
 * visibility differs from their default (explicit hides for default-on
 * items, explicit shows for default-off items).
 *
 * [RailItem.Chats] is enforced always-visible regardless of the
 * map's state. The Settings sub-page already gates the toggle for
 * Chats (renders an "On" badge instead of a Switch), but the
 * underlying state isn't otherwise prevented from holding
 * `Chats=false` — direct DB tampering, a forward-compat scenario
 * where another client renamed Chats and pushed `Chats=false`,
 * or a bug elsewhere could otherwise strand the user with no rail
 * icon for the chat list and no kebab "Chats" entry to fall back
 * to. Forcing the invariant here means both the rail filter and
 * the Settings UI can never show Chats as hidden.
 */
fun Map<RailItem, Boolean>.isVisible(item: RailItem): Boolean {
    if (item == RailItem.Chats) return true
    return this[item] ?: item.defaultVisible
}

/**
 * Rail items currently shown on the desktop sidebar: user-ordered,
 * respecting visibility (with Chats always on). Unconfigured features
 * (Assistant, Orrery) remain visible when toggled on and prompt the user
 * to configure them when opened.
 */
fun enabledRailItems(
    order: List<RailItem>,
    visibility: Map<RailItem, Boolean>,
    canOpen: (RailItem) -> Boolean = { true },
): List<RailItem> = order.filter { item ->
    visibility.isVisible(item) && canOpen(item)
}

/** In a place of their own (More's profile row and last row, the sidebar's foot), whatever the order says. */
private val FIXED = setOf(RailItem.Settings, RailItem.Profile)

/** How many sections the phone's bar holds beside More. */
internal const val BAR_ITEMS = 4

/** The desktop sidebar's sections, in the owner's order. Settings and the profile sit under them, always. */
fun sidebarItems(
    order: List<RailItem>,
    visibility: Map<RailItem, Boolean>,
    canOpen: (RailItem) -> Boolean = { true },
): List<RailItem> = enabledRailItems(order, visibility, canOpen) - FIXED

/**
 * False for a section whose app the node answered it does not have. Not
 * yet asked, no answer and signed out all keep the section where it is.
 */
fun onNode(item: RailItem, mail: MailAvailability, orrery: OrreryAvailability): Boolean = when (item) {
    RailItem.Mail -> mail != MailAvailability.NO_GRUBBERY && mail != MailAvailability.NOT_FETCHED
    RailItem.Actions -> orrery != OrreryAvailability.MISSING
    else -> true
}

/**
 * The phone's bottom bar: the [tabs] the owner chose, or the first four
 * where they have chosen none ([UiSettings.barTabs]). Only those that show
 * and that the node has the app for ([onNode]): the rest wait behind More,
 * which can still install them.
 */
fun barItems(
    order: List<RailItem>,
    visibility: Map<RailItem, Boolean>,
    onNode: (RailItem) -> Boolean = { true },
    tabs: Set<RailItem>? = null,
    canOpen: (RailItem) -> Boolean = { true },
): List<RailItem> = sidebarItems(order, visibility, canOpen)
    .filter { onNode(it) && (tabs == null || it in tabs) }.take(BAR_ITEMS)

/**
 * The choice once [item] is put on the [bar], or taken off it; null where
 * the bar is full. Made from the choice so far ([tabs]), not from the bar:
 * a tab that is hidden, or whose app the node lacks, is still chosen.
 */
fun toggledTabs(bar: List<RailItem>, item: RailItem, tabs: Set<RailItem>? = null): Set<RailItem>? {
    val chosen = tabs ?: bar.toSet()
    return when {
        item in bar -> chosen - item
        bar.size < BAR_ITEMS -> chosen + item
        else -> null
    }
}

/** A saved choice of tabs. Null where it names nothing this build knows, which is no choice, unlike an empty one. */
fun barTabsOf(names: List<String>): Set<RailItem>? =
    names.mapNotNull { railItemOrNull(it) }.toSet().takeIf { it.isNotEmpty() || names.isEmpty() }

/**
 * What the bar has no room for, behind More. Moderation is always one of
 * the two: it is off by default, and a phone has no overflow menu to
 * find a hidden section in.
 */
fun moreItems(
    order: List<RailItem>,
    visibility: Map<RailItem, Boolean>,
    onNode: (RailItem) -> Boolean = { true },
    tabs: Set<RailItem>? = null,
    canOpen: (RailItem) -> Boolean = { true },
): List<RailItem> =
    sidebarItems(order, visibility + (RailItem.Administration to true), canOpen) -
        barItems(order, visibility, onNode, tabs, canOpen).toSet()

/**
 * Project a sparse `rail_item_prefs` row stream into the dense
 * `Map<RailItem, Boolean>` shape consumers expect. Pulled out of
 * [io.nisfeb.talon.ui.AndroidUiSettings] / [io.nisfeb.talon.ui.DesktopUiSettings]
 * so the projection logic — and only the projection logic — has a
 * test (RailVisibilityProjectionTest). Unknown `itemName` values
 * are dropped silently so a future enum rename can't crash the read.
 */
fun railVisibilityFromRows(
    rows: List<io.nisfeb.talon.data.RailItemPrefEntity>,
): Map<RailItem, Boolean> = rows.mapNotNull { row ->
    val item = railItemOrNull(row.itemName) ?: return@mapNotNull null
    item to row.visible
}.toMap()

/**
 * Sanitize a (possibly stale) saved rail order against the current
 * [RailItem.entries]. Future enum additions get appended at their
 * declaration position so users on older configs see new items the
 * first time they upgrade — no manual reset. Removed values are
 * dropped silently. Duplicates collapse. Result is always exactly
 * the current [RailItem] universe in some order.
 */
fun sanitizeRailItemOrder(saved: List<RailItem>): List<RailItem> {
    val seen = LinkedHashSet<RailItem>(saved.size)
    for (item in saved) seen.add(item)  // de-dup, preserve order
    val universe = RailItem.entries
    val result = ArrayList<RailItem>(universe.size)
    for (item in seen) if (item in universe) result.add(item)
    for (item in universe) if (item !in result) result.add(item)
    return result
}
