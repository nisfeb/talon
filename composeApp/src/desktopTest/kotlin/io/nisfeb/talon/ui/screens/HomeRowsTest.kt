package io.nisfeb.talon.ui.screens

import io.nisfeb.talon.data.ChannelGroupEntity
import io.nisfeb.talon.data.FolderMemberEntity
import io.nisfeb.talon.data.GroupEntity
import io.nisfeb.talon.data.MessageEntity
import io.nisfeb.talon.ui.ContactMap
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Behavioral pin for the home-screen list builders. These pure
 * functions decide what the user sees in the DM list and folder
 * views; a regression here would either hide conversations or — as
 * happened recently — let group chat channels leak into the DMs
 * section. The channel-nest filter is the one the bug-fix audit
 * specifically called out.
 */
class HomeRowsTest {

    private fun msg(whom: String, sentMs: Long, id: String = "id-$whom-$sentMs") =
        MessageEntity(
            whom = whom, id = id, author = "~zod",
            sentMs = sentMs, contentJson = "{}", kind = "note",
        )

    private fun contactMapWith(
        groups: List<GroupEntity> = emptyList(),
        channelGroups: List<ChannelGroupEntity> = emptyList(),
    ) = ContactMap(
        contacts = emptyList(),
        clubs = emptyList(),
        groups = groups,
        channelGroups = channelGroups,
    )

    @Test
    fun `pure DMs land in DirectMessages section sorted by recency`() {
        val convs = listOf(
            msg("~zod", 100L) to 0,
            msg("~bus", 200L) to 0,
            msg("0vfoo", 150L) to 0,
        )
        val rows = buildHomeRows(
            allConvs = convs,
            contactMap = contactMapWith(),
            expandedGroups = emptySet(),
            allUnreads = emptyMap(),
        )
        // No groups → no Groups header.
        val header = rows.first()
        assertTrue(header is HomeRow.Header && header.tag == "dms")
        val flats = rows.filterIsInstance<HomeRow.Flat>()
        assertEquals(3, flats.size)
        // Sorted by sentMs descending.
        assertEquals("~bus", flats[0].m.whom)
        assertEquals("0vfoo", flats[1].m.whom)
        assertEquals("~zod", flats[2].m.whom)
    }

    @Test
    fun `channel-nest whoms never appear in DMs section even without group state`() {
        // The bug fix: a chat/host/name whom whose group hasn't synced yet
        // (so contactMap.groupOfChannel returns null) used to fall through
        // into the DMs section. Test that the shape-based filter excludes it.
        val convs = listOf(
            msg("~zod", 100L) to 0,
            msg("chat/~host/general", 200L) to 0,
            msg("diary/~host/notes", 150L) to 0,
            msg("heap/~host/pix", 175L) to 0,
        )
        val rows = buildHomeRows(
            allConvs = convs,
            contactMap = contactMapWith(),  // no groups synced yet
            expandedGroups = emptySet(),
            allUnreads = emptyMap(),
        )
        val flats = rows.filterIsInstance<HomeRow.Flat>()
        assertEquals(1, flats.size, "only the bare patp should be a Flat row")
        assertEquals("~zod", flats[0].m.whom)
    }

    @Test
    fun `GroupHead totalUnread sums its channels' unread counts`() {
        val rows = buildHomeRows(
            allConvs = emptyList(),
            contactMap = contactMapWith(
                groups = listOf(GroupEntity("~host/g1", title = "G1", image = null)),
                channelGroups = listOf(
                    ChannelGroupEntity(nest = "chat/~host/a", groupFlag = "~host/g1"),
                    ChannelGroupEntity(nest = "chat/~host/b", groupFlag = "~host/g1"),
                ),
            ),
            expandedGroups = emptySet(),
            allUnreads = mapOf(
                "chat/~host/a" to 3,
                "chat/~host/b" to 2,
            ),
        )
        val head = rows.filterIsInstance<HomeRow.GroupHead>().single()
        assertEquals(5, head.totalUnread)
        assertEquals(2, head.childCount)
    }

    @Test
    fun `GroupHead expanded flag mirrors the input set`() {
        val convs = emptyList<Pair<MessageEntity, Int>>()
        val groups = listOf(
            GroupEntity("~host/g1", title = "G1", image = null),
            GroupEntity("~host/g2", title = "G2", image = null),
        )
        val rows = buildHomeRows(
            allConvs = convs,
            contactMap = contactMapWith(groups = groups),
            expandedGroups = setOf("~host/g2"),
            allUnreads = emptyMap(),
        )
        val heads = rows.filterIsInstance<HomeRow.GroupHead>().associateBy { it.flag }
        assertEquals(false, heads["~host/g1"]?.expanded)
        assertEquals(true, heads["~host/g2"]?.expanded)
    }

    @Test
    fun `groups follow user-defined order before alphabetical fallback`() {
        val groups = listOf(
            GroupEntity("~host/zebra", title = "Zebra", image = null),
            GroupEntity("~host/aardvark", title = "Aardvark", image = null),
            GroupEntity("~host/middle", title = "Middle", image = null),
        )
        val rows = buildHomeRows(
            allConvs = emptyList(),
            contactMap = contactMapWith(groups = groups),
            expandedGroups = emptySet(),
            allUnreads = emptyMap(),
            // User pinned Zebra first, then Middle. Aardvark gets the
            // alphabetical fallback at the end.
            groupOrderFlags = listOf("~host/zebra", "~host/middle"),
        )
        val heads = rows.filterIsInstance<HomeRow.GroupHead>().map { it.flag }
        assertEquals(
            listOf("~host/zebra", "~host/middle", "~host/aardvark"),
            heads,
        )
    }

    @Test
    fun `channels within a group are sorted unread-first then recency`() {
        val convs = listOf(
            msg("chat/~host/oldest", 100L) to 0,
            msg("chat/~host/recent-unread", 200L) to 1,
            msg("chat/~host/old-unread", 90L) to 1,
            msg("chat/~host/newest", 300L) to 0,
        )
        val rows = buildHomeRows(
            allConvs = convs,
            contactMap = contactMapWith(
                groups = listOf(GroupEntity("~host/g", title = "G", image = null)),
                channelGroups = listOf(
                    ChannelGroupEntity(nest = "chat/~host/oldest", groupFlag = "~host/g"),
                    ChannelGroupEntity(nest = "chat/~host/recent-unread", groupFlag = "~host/g"),
                    ChannelGroupEntity(nest = "chat/~host/old-unread", groupFlag = "~host/g"),
                    ChannelGroupEntity(nest = "chat/~host/newest", groupFlag = "~host/g"),
                ),
            ),
            expandedGroups = setOf("~host/g"),
            allUnreads = mapOf(
                "chat/~host/recent-unread" to 1,
                "chat/~host/old-unread" to 1,
            ),
        )
        val children = rows.filterIsInstance<HomeRow.GroupChild>().map { it.whom }
        assertEquals(
            listOf(
                // unread group first, sorted by recency descending
                "chat/~host/recent-unread",
                "chat/~host/old-unread",
                // then read group, sorted by recency descending
                "chat/~host/newest",
                "chat/~host/oldest",
            ),
            children,
        )
    }

    @Test
    fun `host-order mode keeps unread channels first regardless of host ordinal`() {
        // Unread-first floats over the secondary sort in either mode —
        // a host-ordered channel with unread=0 should still sit below
        // an unread channel that the host put later in the order.
        val convs = listOf(
            msg("chat/~host/early-read", 100L) to 0,
            msg("chat/~host/middle-read", 200L) to 0,
            msg("chat/~host/late-unread", 300L) to 1,
        )
        val rows = buildHomeRows(
            allConvs = convs,
            contactMap = contactMapWith(
                groups = listOf(GroupEntity("~host/g", title = "G", image = null)),
                channelGroups = listOf(
                    ChannelGroupEntity(nest = "chat/~host/early-read", groupFlag = "~host/g", ordinal = 0),
                    ChannelGroupEntity(nest = "chat/~host/middle-read", groupFlag = "~host/g", ordinal = 1),
                    ChannelGroupEntity(nest = "chat/~host/late-unread", groupFlag = "~host/g", ordinal = 2),
                ),
            ),
            expandedGroups = setOf("~host/g"),
            allUnreads = mapOf("chat/~host/late-unread" to 1),
            groupChannelOrder = io.nisfeb.talon.ui.GroupChannelOrder.HostOrder,
        )
        val children = rows.filterIsInstance<HomeRow.GroupChild>().map { it.whom }
        assertEquals(
            listOf(
                "chat/~host/late-unread",   // unread, floats up
                "chat/~host/early-read",    // ordinal 0
                "chat/~host/middle-read",   // ordinal 1
            ),
            children,
        )
    }

    @Test
    fun `folder view skips a whom that is also covered by a group member in the same folder`() {
        // User pinned both group ~host/g (KIND_GROUP) and the channel
        // chat/~host/a (KIND_WHOM) into folder 1. The group already
        // covers the channel — show the channel only as a GroupChild,
        // not as a separate Flat row.
        val convs = listOf(
            msg("chat/~host/a", 100L) to 0,
        )
        val rows = buildFolderRows(
            members = listOf(
                FolderMemberEntity(
                    folderId = 1L, whom = "~host/g", ordinal = 0,
                    kind = FolderMemberEntity.KIND_GROUP,
                ),
                FolderMemberEntity(
                    folderId = 1L, whom = "chat/~host/a", ordinal = 1,
                    kind = FolderMemberEntity.KIND_WHOM,
                ),
            ),
            allConvs = convs,
            contactMap = contactMapWith(
                groups = listOf(GroupEntity("~host/g", title = "G", image = null)),
                channelGroups = listOf(
                    ChannelGroupEntity(nest = "chat/~host/a", groupFlag = "~host/g"),
                ),
            ),
            expandedGroups = setOf("~host/g"),
            allUnreads = emptyMap(),
        )
        // The Flat row for chat/~host/a must NOT exist — the GroupChild
        // under the GroupHead is the only place it appears.
        val flats = rows.filterIsInstance<HomeRow.Flat>()
        assertTrue(flats.isEmpty(), "covered whom must not duplicate as Flat")
        // Confirm the GroupChild path does carry it.
        val children = rows.filterIsInstance<HomeRow.GroupChild>().map { it.whom }
        assertEquals(listOf("chat/~host/a"), children)
    }

    @Test
    fun `folder view returns empty when there are no members`() {
        val rows = buildFolderRows(
            members = emptyList(),
            allConvs = listOf(msg("~zod", 100L) to 0),
            contactMap = contactMapWith(),
            expandedGroups = emptySet(),
            allUnreads = emptyMap(),
        )
        assertTrue(rows.isEmpty())
    }

    @Test
    fun `folder Flat row carries the message and unread from allConvs`() {
        val rows = buildFolderRows(
            members = listOf(
                FolderMemberEntity(folderId = 1L, whom = "~zod", ordinal = 0),
            ),
            allConvs = listOf(msg("~zod", 100L) to 7),
            contactMap = contactMapWith(),
            expandedGroups = emptySet(),
            allUnreads = mapOf("~zod" to 7),
        )
        val flat = rows.filterIsInstance<HomeRow.Flat>().single()
        assertEquals("~zod", flat.m.whom)
        assertEquals(7, flat.unread)
    }

    @Test
    fun `folder view emits a placeholder row for a member with no cached message yet`() {
        val rows = buildFolderRows(
            members = listOf(
                FolderMemberEntity(folderId = 1L, whom = "~zod", ordinal = 0),
                FolderMemberEntity(folderId = 1L, whom = "chat/~darduc-mitfen/quiet", ordinal = 1),
            ),
            allConvs = emptyList(),  // no cached messages yet
            contactMap = contactMapWith(
                groups = listOf(GroupEntity("~darduc-mitfen/v12s6q7e", title = "Nisfeb Software", image = null)),
                channelGroups = listOf(
                    ChannelGroupEntity(nest = "chat/~darduc-mitfen/quiet", groupFlag = "~darduc-mitfen/v12s6q7e", title = "quiet"),
                ),
            ),
            expandedGroups = emptySet(),
            allUnreads = mapOf("chat/~darduc-mitfen/quiet" to 2),
            groupsKnown = true,
        )
        val placeholders = rows.filterIsInstance<HomeRow.FlatPlaceholder>()
        assertEquals(
            listOf("~zod" to 0, "chat/~darduc-mitfen/quiet" to 2),
            placeholders.map { it.whom to it.unread },
        )
    }

    @Test
    fun `folder view hides stale groups and orphaned channels once groups are known`() {
        val rows = buildFolderRows(
            members = listOf(
                FolderMemberEntity(folderId = 1L, whom = "~old/gone", ordinal = 0, kind = FolderMemberEntity.KIND_GROUP),
                FolderMemberEntity(folderId = 1L, whom = "chat/~old/ui-chat", ordinal = 1, kind = FolderMemberEntity.KIND_WHOM),
                FolderMemberEntity(folderId = 1L, whom = "~zod", ordinal = 2, kind = FolderMemberEntity.KIND_WHOM),
            ),
            allConvs = listOf(
                msg("chat/~old/ui-chat", 200L) to 99,
                msg("~zod", 100L) to 1,
            ),
            contactMap = contactMapWith(
                groups = listOf(GroupEntity("~bus/live", title = "Live", image = null)),
                channelGroups = listOf(ChannelGroupEntity("chat/~bus/general", "~bus/live")),
            ),
            expandedGroups = emptySet(),
            allUnreads = mapOf("chat/~old/ui-chat" to 99, "~zod" to 1),
            groupsKnown = true,
        )
        assertEquals(listOf("conv:~zod"), rows.map { it.key })
    }

    @Test
    fun `folder view hides stale groups and orphaned channels from the kept channels, before the groups are read`() {
        val rows = buildFolderRows(
            members = listOf(
                FolderMemberEntity(folderId = 1L, whom = "~old/gone", ordinal = 0, kind = FolderMemberEntity.KIND_GROUP),
                FolderMemberEntity(folderId = 1L, whom = "chat/~old/ui-chat", ordinal = 1, kind = FolderMemberEntity.KIND_WHOM),
                FolderMemberEntity(folderId = 1L, whom = "~zod", ordinal = 2, kind = FolderMemberEntity.KIND_WHOM),
            ),
            allConvs = listOf(
                msg("chat/~old/ui-chat", 200L) to 99,
                msg("~zod", 100L) to 1,
            ),
            contactMap = contactMapWith(
                groups = listOf(GroupEntity("~bus/live", title = "Live", image = null)),
                channelGroups = listOf(ChannelGroupEntity("chat/~bus/general", "~bus/live")),
            ),
            expandedGroups = emptySet(),
            allUnreads = mapOf("chat/~old/ui-chat" to 99, "~zod" to 1),
            groupsKnown = false,
        )
        assertEquals(listOf("conv:~zod"), rows.map { it.key })
    }

    // ─── FolderItemOrder.Recent ──────────────────────────────────

    @Test
    fun `Recent mode reorders groups in home list by max activity timestamp`() {
        // Two groups: "alpha-old" (channels topped at sentMs=100) and
        // "zeta-new" (sentMs=500). Saved order puts alpha-old first.
        // Recent mode should put zeta-new on top despite its later
        // alphabetical position and later saved-order position.
        val convs = listOf(
            msg("chat/~host/a-old-chan", 100L) to 0,
            msg("chat/~host/z-new-chan", 500L) to 0,
        )
        val rows = buildHomeRows(
            allConvs = convs,
            contactMap = contactMapWith(
                groups = listOf(
                    GroupEntity("~host/alpha-old", title = "Alpha", image = null),
                    GroupEntity("~host/zeta-new", title = "Zeta", image = null),
                ),
                channelGroups = listOf(
                    ChannelGroupEntity(nest = "chat/~host/a-old-chan", groupFlag = "~host/alpha-old", ordinal = 0),
                    ChannelGroupEntity(nest = "chat/~host/z-new-chan", groupFlag = "~host/zeta-new", ordinal = 0),
                ),
            ),
            expandedGroups = emptySet(),
            allUnreads = emptyMap(),
            groupOrderFlags = listOf("~host/alpha-old", "~host/zeta-new"),
            folderItemOrder = io.nisfeb.talon.ui.FolderItemOrder.Recent,
        )
        val groups = rows.filterIsInstance<HomeRow.GroupHead>().map { it.flag }
        assertEquals(listOf("~host/zeta-new", "~host/alpha-old"), groups)
    }

    @Test
    fun `Recent mode floats unread groups in home list above more-recent read groups`() {
        // unread-quiet group (sentMs=100, unread=1) should outrank
        // read-loud group (sentMs=500, unread=0) — unread-first
        // mirrors the GroupChannelOrder.Recent cascade.
        val convs = listOf(
            msg("chat/~host/unread-chan", 100L) to 0,
            msg("chat/~host/loud-chan", 500L) to 0,
        )
        val rows = buildHomeRows(
            allConvs = convs,
            contactMap = contactMapWith(
                groups = listOf(
                    GroupEntity("~host/unread-quiet", title = "Quiet", image = null),
                    GroupEntity("~host/read-loud", title = "Loud", image = null),
                ),
                channelGroups = listOf(
                    ChannelGroupEntity(nest = "chat/~host/unread-chan", groupFlag = "~host/unread-quiet", ordinal = 0),
                    ChannelGroupEntity(nest = "chat/~host/loud-chan", groupFlag = "~host/read-loud", ordinal = 0),
                ),
            ),
            expandedGroups = emptySet(),
            allUnreads = mapOf("chat/~host/unread-chan" to 1),
            folderItemOrder = io.nisfeb.talon.ui.FolderItemOrder.Recent,
        )
        val groups = rows.filterIsInstance<HomeRow.GroupHead>().map { it.flag }
        assertEquals(listOf("~host/unread-quiet", "~host/read-loud"), groups)
    }

    @Test
    fun `Recent mode interleaves groups and DMs by recency inside a custom folder`() {
        // Folder contains a group (max sentMs=200) and two DMs
        // (sentMs=100, 300). Default Manual would respect ordinals
        // (group, dm-old, dm-new); Recent should interleave by
        // timestamp: dm-new(300), group(200), dm-old(100).
        val convs = listOf(
            msg("chat/~host/c", 200L) to 0,
            msg("~zod", 300L) to 0,
            msg("~bus", 100L) to 0,
        )
        val rows = buildFolderRows(
            members = listOf(
                FolderMemberEntity(
                    folderId = 1L, whom = "~host/g", ordinal = 0,
                    kind = FolderMemberEntity.KIND_GROUP,
                ),
                FolderMemberEntity(folderId = 1L, whom = "~bus", ordinal = 1),
                FolderMemberEntity(folderId = 1L, whom = "~zod", ordinal = 2),
            ),
            allConvs = convs,
            contactMap = contactMapWith(
                groups = listOf(GroupEntity("~host/g", title = "G", image = null)),
                channelGroups = listOf(
                    ChannelGroupEntity(nest = "chat/~host/c", groupFlag = "~host/g", ordinal = 0),
                ),
            ),
            expandedGroups = emptySet(),
            allUnreads = emptyMap(),
            folderItemOrder = io.nisfeb.talon.ui.FolderItemOrder.Recent,
        )
        val whoms = rows.mapNotNull {
            when (it) {
                is HomeRow.GroupHead -> it.flag
                is HomeRow.Flat -> it.m.whom
                else -> null
            }
        }
        assertEquals(listOf("~zod", "~host/g", "~bus"), whoms)
    }

    @Test
    fun `Manual mode default preserves saved ordinals in folder view`() {
        // Regression guard: omitting folderItemOrder should keep the
        // historical behavior (sorted by member.ordinal). The Recent
        // mode tests above flip ordinals deliberately; this confirms
        // the default doesn't sneak in recency sorting on existing
        // installs.
        val convs = listOf(
            msg("~zod", 300L) to 0,
            msg("~bus", 100L) to 0,
        )
        val rows = buildFolderRows(
            members = listOf(
                // ordinal 0=~bus (older), ordinal 1=~zod (newer).
                // Recent would put ~zod first; Manual must keep ~bus.
                FolderMemberEntity(folderId = 1L, whom = "~bus", ordinal = 0),
                FolderMemberEntity(folderId = 1L, whom = "~zod", ordinal = 1),
            ),
            allConvs = convs,
            contactMap = contactMapWith(),
            expandedGroups = emptySet(),
            allUnreads = emptyMap(),
        )
        val flats = rows.filterIsInstance<HomeRow.Flat>().map { it.m.whom }
        assertEquals(listOf("~bus", "~zod"), flats)
    }

    @Test
    fun `folder view renders a group flag even if stored with KIND_WHOM`() {
        val flag = "~darduc-mitfen/v12s6q7e"
        val rows = buildFolderRows(
            members = listOf(
                FolderMemberEntity(
                    folderId = 1L,
                    whom = flag,
                    ordinal = 0,
                    kind = FolderMemberEntity.KIND_WHOM,
                ),
            ),
            allConvs = emptyList(),
            contactMap = contactMapWith(
                groups = listOf(GroupEntity(flag, title = "Nisfeb Software", image = null)),
                channelGroups = listOf(
                    ChannelGroupEntity(nest = "chat/~darduc-mitfen/v3l8bgc0", groupFlag = flag, title = "general"),
                ),
            ),
            expandedGroups = emptySet(),
            allUnreads = emptyMap(),
            groupsKnown = true,
        )
        val head = rows.filterIsInstance<HomeRow.GroupHead>().single()
        assertEquals(flag, head.flag)
        assertEquals("Nisfeb Software", head.title)
        assertEquals(1, head.childCount)
    }
}
