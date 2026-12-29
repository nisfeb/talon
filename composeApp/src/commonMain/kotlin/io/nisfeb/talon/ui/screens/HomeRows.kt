package io.nisfeb.talon.ui.screens

import io.nisfeb.talon.data.FolderMemberEntity
import io.nisfeb.talon.data.MessageEntity
import io.nisfeb.talon.ui.ContactMap

sealed interface HomeRow {
    val key: String

    data class Header(val label: String, val tag: String) : HomeRow {
        override val key = "hdr:$tag"
    }

    data class GroupHead(
        val flag: String,
        val title: String,
        val image: String?,
        val childCount: Int,
        val totalUnread: Int,
        val expanded: Boolean,
    ) : HomeRow {
        override val key = "group:$flag"
    }

    data class GroupChild(
        val whom: String,
        val m: MessageEntity?,
        val unread: Int,
        val groupFlag: String,
    ) : HomeRow {
        override val key = "gchan:$groupFlag:$whom"
    }

    data class Flat(val m: MessageEntity, val unread: Int) : HomeRow {
        override val key = "conv:${m.whom}"
    }

    /** A loose folder member (channel/DM/club) with no cached top-level
     *  message yet — still rendered so quiet or unopened channels added
     *  to a folder appear and can be tapped or removed. */
    data class FlatPlaceholder(val whom: String, val unread: Int) : HomeRow {
        override val key = "conv:$whom"
    }
}

/**
 * A card's line of news: its channels with something unread, in the
 * order the card lists them, with how many, as "New in plans 2 ·
 * general 5". Null when nothing is new, and the card is two lines.
 */
fun newInLine(children: List<HomeRow.GroupChild>, nameOf: (String) -> String): String? =
    children.filter { it.unread > 0 }
        .takeIf { it.isNotEmpty() }
        ?.joinToString(" · ", prefix = "New in ") { "${nameOf(it.whom)} ${it.unread}" }

/** The time at the right of a card's name: its newest message in any channel, null with none. */
fun cardTime(children: List<HomeRow.GroupChild>): Long? = children.mapNotNull { it.m?.sentMs }.maxOrNull()

fun buildHomeRows(
    allConvs: List<Pair<MessageEntity, Int>>,
    contactMap: ContactMap,
    expandedGroups: Set<String>,
    allUnreads: Map<String, Int>,
    groupOrderFlags: List<String> = emptyList(),
    /** When [GroupChannelOrder.HostOrder], sort channels under each
     *  group head by the host-defined ordinal (captured from the
     *  %groups scry's iteration order). Default Recent keeps the
     *  unread-first → most-recent → alpha cascade. Unread channels
     *  always float to the top regardless of mode. */
    groupChannelOrder: io.nisfeb.talon.ui.GroupChannelOrder =
        io.nisfeb.talon.ui.GroupChannelOrder.Recent,
    /** When [io.nisfeb.talon.ui.FolderItemOrder.Recent], reorder the
     *  Groups section's top-level entries by the most-recent activity
     *  across each group's channels (unread groups float first).
     *  Default Manual preserves the user's saved group order
     *  ([groupOrderFlags]). */
    folderItemOrder: io.nisfeb.talon.ui.FolderItemOrder =
        io.nisfeb.talon.ui.FolderItemOrder.Manual,
): List<HomeRow> {
    val byWhom = allConvs.associateBy { it.first.whom }

    val out = mutableListOf<HomeRow>()

    val allFlags = contactMap.allGroups().associateBy { it.flag }
    val groups = when (folderItemOrder) {
        io.nisfeb.talon.ui.FolderItemOrder.Manual -> {
            val orderedFlagsSet = groupOrderFlags.toSet()
            val orderedGroups = groupOrderFlags.mapNotNull { allFlags[it] }
            val unorderedGroups = allFlags.values
                .filter { it.flag !in orderedFlagsSet }
                .sortedBy { (it.title ?: it.flag).lowercase() }
            orderedGroups + unorderedGroups
        }
        io.nisfeb.talon.ui.FolderItemOrder.Recent -> {
            // Order groups by aggregate activity: unread groups first
            // (any channel with unread > 0 floats the group up), then
            // by the freshest channel timestamp inside that group.
            // Alpha-by-title as the final tiebreaker so groups with no
            // activity yet still sort stably.
            allFlags.values.sortedWith(
                compareByDescending<io.nisfeb.talon.data.GroupEntity> { g ->
                    contactMap.channelsOfGroup(g.flag).any { (allUnreads[it] ?: 0) > 0 }
                }
                    .thenByDescending { g ->
                        contactMap.channelsOfGroup(g.flag)
                            .maxOfOrNull { byWhom[it]?.first?.sentMs ?: 0L } ?: 0L
                    }
                    .thenBy { (it.title ?: it.flag).lowercase() }
            )
        }
    }
    val ordinalByNest = contactMap.channelGroups.associate { it.nest to it.ordinal }
    if (groups.isNotEmpty()) {
        out += HomeRow.Header("Groups", "groups")
        for (g in groups) {
            val channels = contactMap.channelsOfGroup(g.flag)
            val sortedChannels = channels.sortedWith(
                compareByDescending<String> { (allUnreads[it] ?: 0) > 0 }
                    .let { primary ->
                        when (groupChannelOrder) {
                            io.nisfeb.talon.ui.GroupChannelOrder.HostOrder ->
                                primary.thenBy { ordinalByNest[it] ?: Int.MAX_VALUE }
                            io.nisfeb.talon.ui.GroupChannelOrder.Recent ->
                                primary.thenByDescending {
                                    byWhom[it]?.first?.sentMs ?: 0L
                                }
                        }
                    }
                    .thenBy { it }
            )
            val totalUnread = channels.sumOf { allUnreads[it] ?: 0 }
            val expanded = g.flag in expandedGroups
            out += HomeRow.GroupHead(
                flag = g.flag,
                title = g.title ?: g.flag,
                image = g.image,
                childCount = channels.size,
                totalUnread = totalUnread,
                expanded = expanded,
            )
            for (whom in sortedChannels) {
                val row = byWhom[whom]
                out += HomeRow.GroupChild(
                    whom = whom,
                    m = row?.first,
                    unread = allUnreads[whom] ?: 0,
                    groupFlag = g.flag,
                )
            }
        }
    }

    // Channel-shaped whoms (chat/host/name etc.) are never DMs. Filter
    // them out by shape, not just by group-membership lookup — the latter
    // returns null while group→channel state hasn't synced yet, which
    // would let the channel briefly show up in the DM section.
    val dmRows = allConvs
        .filter { (m, _) -> !isChannelNest(m.whom) && contactMap.groupOfChannel(m.whom) == null }
        .sortedByDescending { (m, _) -> m.sentMs }
    if (dmRows.isNotEmpty()) {
        out += HomeRow.Header("Direct Messages", "dms")
        for ((m, unread) in dmRows) {
            out += HomeRow.Flat(m = m, unread = unread)
        }
    }

    return out
}

private fun isChannelNest(whom: String): Boolean =
    whom.startsWith("chat/") ||
        whom.startsWith("diary/") ||
        whom.startsWith("heap/")

/**
 * Whether [whom] is a group channel (`chat/`, `diary/`, `heap/`) whose
 * enclosing group is absent from [contactMap] once the groups are known.
 * Orphaned channels are already excluded from Groups/DMs and should not
 * surface as phantom unreads in Unread, Mentions, or Home either.
 */
internal fun isOrphanedChannel(
    whom: String,
    contactMap: ContactMap,
    groupsKnown: Boolean,
): Boolean = isChannelNest(whom) && contactMap.groupOfChannel(whom) == null && groupsKnown(contactMap, groupsKnown)

/**
 * Whether [contactMap] can say which groups we are in: `%groups` was read
 * this session, or its channels are kept from an earlier one. Waiting for
 * this session's read showed every orphan's unreads at each start, and
 * for as long as that read failed.
 */
private fun groupsKnown(contactMap: ContactMap, readThisSession: Boolean): Boolean =
    readThisSession || contactMap.channelGroups.isNotEmpty()

fun buildFolderRows(
    members: List<FolderMemberEntity>,
    allConvs: List<Pair<MessageEntity, Int>>,
    contactMap: ContactMap,
    expandedGroups: Set<String>,
    allUnreads: Map<String, Int>,
    groupChannelOrder: io.nisfeb.talon.ui.GroupChannelOrder =
        io.nisfeb.talon.ui.GroupChannelOrder.Recent,
    /** When [io.nisfeb.talon.ui.FolderItemOrder.Recent], top-level
     *  folder members (groups + DMs) reorder by most-recent activity,
     *  with unread items floating first. Default Manual respects each
     *  member's saved [FolderMemberEntity.ordinal]. */
    folderItemOrder: io.nisfeb.talon.ui.FolderItemOrder =
        io.nisfeb.talon.ui.FolderItemOrder.Manual,
    /** True once `%groups` has synced this session: hides stale `KIND_GROUP`
     *  entries for groups we are no longer in so they don't linger as empty
     *  zombie heads whose "Leave group" errors with `go-abed-group-not-found`. */
    groupsKnown: Boolean = false,
): List<HomeRow> {
    val activeMembers = if (!groupsKnown(contactMap, groupsKnown)) members else members.filterNot { m ->
        (io.nisfeb.talon.data.isGroupMember(m) && contactMap.group(m.whom) == null) ||
            (!io.nisfeb.talon.data.isGroupMember(m) && isOrphanedChannel(m.whom, contactMap, groupsKnown = true))
    }
    if (activeMembers.isEmpty()) return emptyList()
    val byWhom = allConvs.associateBy { it.first.whom }
    val sorted = when (folderItemOrder) {
        io.nisfeb.talon.ui.FolderItemOrder.Manual -> activeMembers.sortedBy { it.ordinal }
        io.nisfeb.talon.ui.FolderItemOrder.Recent -> {
            // For a group member: aggregate unread / max sentMs across
            // the group's channels. For a loose conv (DM): its own
            // unread + sentMs. Both metrics resolve to the same
            // comparators so groups and DMs interleave by recency.
            fun unreadOf(m: FolderMemberEntity): Boolean =
                if (io.nisfeb.talon.data.isGroupMember(m))
                    contactMap.channelsOfGroup(m.whom).any { (allUnreads[it] ?: 0) > 0 }
                else (allUnreads[m.whom] ?: 0) > 0
            fun sentOf(m: FolderMemberEntity): Long =
                if (io.nisfeb.talon.data.isGroupMember(m))
                    contactMap.channelsOfGroup(m.whom)
                        .maxOfOrNull { byWhom[it]?.first?.sentMs ?: 0L } ?: 0L
                else byWhom[m.whom]?.first?.sentMs ?: 0L
            fun labelOf(m: FolderMemberEntity): String =
                if (io.nisfeb.talon.data.isGroupMember(m)) {
                    val g = contactMap.allGroups().firstOrNull { it.flag == m.whom }
                    (g?.title ?: m.whom).lowercase()
                } else m.whom.lowercase()
            activeMembers.sortedWith(
                compareByDescending<FolderMemberEntity> { unreadOf(it) }
                    .thenByDescending { sentOf(it) }
                    .thenBy { labelOf(it) }
            )
        }
    }
    val ordinalByNest = contactMap.channelGroups.associate { it.nest to it.ordinal }

    val coveredByGroup = buildSet {
        for (m in sorted) {
            if (io.nisfeb.talon.data.isGroupMember(m)) {
                addAll(contactMap.channelsOfGroup(m.whom))
            }
        }
    }

    val out = mutableListOf<HomeRow>()
    for (m in sorted) {
        if (io.nisfeb.talon.data.isGroupMember(m)) {
            val flag = m.whom
            val group = contactMap.allGroups().firstOrNull { it.flag == flag }
            val channels = contactMap.channelsOfGroup(flag)
            val sortedChannels = channels.sortedWith(
                compareByDescending<String> { (allUnreads[it] ?: 0) > 0 }
                    .let { primary ->
                        when (groupChannelOrder) {
                            io.nisfeb.talon.ui.GroupChannelOrder.HostOrder ->
                                primary.thenBy { ordinalByNest[it] ?: Int.MAX_VALUE }
                            io.nisfeb.talon.ui.GroupChannelOrder.Recent ->
                                primary.thenByDescending {
                                    byWhom[it]?.first?.sentMs ?: 0L
                                }
                        }
                    }
                    .thenBy { it }
            )
            val totalUnread = channels.sumOf { allUnreads[it] ?: 0 }
            val expanded = flag in expandedGroups
            out += HomeRow.GroupHead(
                flag = flag,
                title = group?.title ?: flag,
                image = group?.image,
                childCount = channels.size,
                totalUnread = totalUnread,
                expanded = expanded,
            )
            for (whom in sortedChannels) {
                val row = byWhom[whom]
                out += HomeRow.GroupChild(
                    whom = whom,
                    m = row?.first,
                    unread = allUnreads[whom] ?: 0,
                    groupFlag = flag,
                )
            }
        } else {
            if (m.whom in coveredByGroup) continue
            val row = byWhom[m.whom]
            if (row != null) {
                out += HomeRow.Flat(m = row.first, unread = row.second)
            } else {
                out += HomeRow.FlatPlaceholder(whom = m.whom, unread = allUnreads[m.whom] ?: 0)
            }
        }
    }
    return out
}

/**
 * The chat list narrowed to what is typed in its search bar, in the
 * list's own order: a group whose name holds [query] with all its
 * channels, else only its channels whose names hold it (opened, to show
 * them), and the people whose name or ship holds it. Over the list's
 * rows, not its conversations: a group or channel with no messages yet
 * is in the list, and must be found. A channel is not matched on its
 * host's ship: "bus" would have found every channel ~bus keeps.
 */
fun filterHomeRows(rows: List<HomeRow>, query: String, labelOf: (String) -> String): List<HomeRow> {
    val q = query.trim()
    if (q.isEmpty()) return rows
    fun hit(s: String) = s.contains(q, ignoreCase = true)
    val out = ArrayList<HomeRow>()
    var i = 0
    while (i < rows.size) {
        when (val r = rows[i]) {
            is HomeRow.GroupHead -> {
                var j = i + 1
                val kids = ArrayList<HomeRow.GroupChild>()
                while (j < rows.size) {
                    val n = rows[j]
                    if (n is HomeRow.GroupChild && n.groupFlag == r.flag) { kids += n; j++ } else break
                }
                val named = hit(r.title)
                val keep = if (named) kids else kids.filter { hit(labelOf(it.whom)) }
                if (named || keep.isNotEmpty()) {
                    out += r.copy(expanded = true)
                    out += keep
                }
                i = j
            }
            is HomeRow.Flat -> {
                if (hit(labelOf(r.m.whom)) || (r.m.whom.startsWith("~") && hit(r.m.whom))) out += r
                i++
            }
            is HomeRow.FlatPlaceholder -> {
                if (hit(labelOf(r.whom)) || (r.whom.startsWith("~") && hit(r.whom))) out += r
                i++
            }
            // Section headers say nothing here; a channel is taken with its head.
            is HomeRow.Header, is HomeRow.GroupChild -> i++
        }
    }
    return out
}
