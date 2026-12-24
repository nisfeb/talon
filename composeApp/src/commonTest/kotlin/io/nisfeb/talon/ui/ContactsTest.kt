package io.nisfeb.talon.ui

import io.nisfeb.talon.data.ContactEntity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Pin the `sameContactDisplay` predicate that suppresses status-only
 * re-emissions on the contacts flow. The whole point of the rc13
 * change: status pings (every minute or so on busy networks) must
 * NOT trigger ContactMap rebuilds that recompose every chat row.
 *
 * Display fields (the ones the chat list actually reads): ship,
 * nickname, avatarUrl, color. Everything else (status, statusUpdatedMs,
 * bio) is irrelevant to ContactMap and shouldn't tick the flow.
 */
class ContactsTest {

    private fun base(
        ship: String = "~zod",
        nickname: String? = "zod",
        avatarUrl: String? = "https://example.test/avatar.png",
        color: String? = "#abcdef",
        status: String? = null,
        statusUpdatedMs: Long? = null,
        bio: String? = null,
    ) = ContactEntity(
        ship = ship,
        nickname = nickname,
        bio = bio,
        avatarUrl = avatarUrl,
        status = status,
        statusUpdatedMs = statusUpdatedMs,
        color = color,
    )

    @Test
    fun `different sizes are not equal`() {
        assertFalse(sameContactDisplay(listOf(base()), emptyList()))
        assertFalse(sameContactDisplay(emptyList(), listOf(base())))
        assertFalse(sameContactDisplay(
            listOf(base("~zod"), base("~bus")),
            listOf(base("~zod")),
        ))
    }

    @Test
    fun `status-only diff is suppressed`() {
        // The crucial case: the contacts table re-emits when ANY field
        // changes, but ContactMap doesn't read status. We treat these
        // emissions as no-ops to avoid recomposing the chat list.
        val a = listOf(base(status = "old", statusUpdatedMs = 1L))
        val b = listOf(base(status = "new", statusUpdatedMs = 2L))
        assertTrue(
            sameContactDisplay(a, b),
            "status-only changes must not propagate as ContactMap rebuilds",
        )
    }

    @Test
    fun `avatar change is propagated`() {
        val a = listOf(base(avatarUrl = "a.png"))
        val b = listOf(base(avatarUrl = "b.png"))
        assertFalse(sameContactDisplay(a, b))
    }

    @Test
    fun `color change is propagated`() {
        val a = listOf(base(color = "#aabbcc"))
        val b = listOf(base(color = "#ddeeff"))
        assertFalse(sameContactDisplay(a, b))
    }

    @Test
    fun `ship swap at the same index is propagated`() {
        // Comparison is positional. If the DAO returns rows in a
        // different order (e.g., new contact added), we want to
        // re-emit so the new row is added to ContactMap.
        val a = listOf(base("~zod"), base("~bus"))
        val b = listOf(base("~bus"), base("~zod"))
        assertFalse(
            sameContactDisplay(a, b),
            "reordering counts as a change — ContactMap reflects positions",
        )
    }

    @Test
    fun `nickname change in just one row is propagated`() {
        val a = listOf(base("~zod", nickname = "zod"), base("~bus", nickname = "bus"))
        val b = listOf(base("~zod", nickname = "zod"), base("~bus", nickname = "Bussy"))
        assertFalse(sameContactDisplay(a, b))
    }

    // ---- conversationLabel surface — channel whom prefixing -----

    @Test
    fun `conversationLabel for channel with non-blank group title prefixes the group name`() {
        // The mutation tester surfaced that the `if (!groupTitle.isNullOrBlank())`
        // branch was flipping unobserved. Pin the happy path: a channel
        // whom resolves to "Group · #channel-slug".
        val nest = "chat/~zod/test-channel"
        val groupFlag = "~zod/group-flag"
        val map = io.nisfeb.talon.ui.ContactMap(
            contacts = emptyList(),
            clubs = emptyList(),
            groups = listOf(
                io.nisfeb.talon.data.GroupEntity(
                    flag = groupFlag,
                    title = "My Group",
                    image = null,
                ),
            ),
            channelGroups = listOf(
                io.nisfeb.talon.data.ChannelGroupEntity(
                    nest = nest,
                    groupFlag = groupFlag,
                    title = null,
                    pinnedPostId = null,
                    ordinal = 0,
                ),
            ),
        )
        assertTrue(map.conversationLabel(nest).contains("My Group"))
        assertTrue(map.conversationLabel(nest).contains("#test-channel"))
    }

    @Test
    fun `conversationLabel for channel without group title falls back to channel only`() {
        // The other side of the !isNullOrBlank branch: when the group
        // title is missing, only the channel name renders. Pinning
        // both sides of the if/else.
        val nest = "chat/~zod/orphan-channel"
        val map = io.nisfeb.talon.ui.ContactMap(
            contacts = emptyList(),
            clubs = emptyList(),
            groups = emptyList(),
            channelGroups = listOf(
                io.nisfeb.talon.data.ChannelGroupEntity(
                    nest = nest,
                    groupFlag = "~zod/missing",
                    title = null,
                    pinnedPostId = null,
                    ordinal = 0,
                ),
            ),
        )
        // No "·" separator means the group prefix wasn't injected.
        val label = map.conversationLabel(nest)
        assertEquals("#orphan-channel", label)
    }

    @Test
    fun `conversationLabel for channel with blank group title falls back to channel only`() {
        // Edge case: groupTitle is the empty string. Should be
        // treated the same as null — no prefix.
        val nest = "chat/~zod/some-channel"
        val groupFlag = "~zod/blank-titled-group"
        val map = io.nisfeb.talon.ui.ContactMap(
            contacts = emptyList(),
            clubs = emptyList(),
            groups = listOf(
                io.nisfeb.talon.data.GroupEntity(
                    flag = groupFlag,
                    title = "",
                    image = null,
                ),
            ),
            channelGroups = listOf(
                io.nisfeb.talon.data.ChannelGroupEntity(
                    nest = nest,
                    groupFlag = groupFlag,
                    title = null,
                    pinnedPostId = null,
                    ordinal = 0,
                ),
            ),
        )
        val label = map.conversationLabel(nest)
        assertEquals("#some-channel", label)
    }

    /** The colour and initials come from the name, so "Crew · general" drew the group in another colour than its own card. */
    @Test
    fun `a channel's picture is drawn from its group's name`() {
        val m = ContactMap(
            contacts = emptyList(),
            groups = listOf(io.nisfeb.talon.data.GroupEntity("~bus/crew", "Riverside Garden", null)),
            channelGroups = listOf(io.nisfeb.talon.data.ChannelGroupEntity("chat/~bus/general", "~bus/crew", title = "general")),
        )
        assertEquals("Riverside Garden", m.avatarLabel("chat/~bus/general"))
        assertEquals("#lost", m.avatarLabel("chat/~bus/lost"), "a channel of no known group")
        assertEquals(m.displayName("~nec"), m.avatarLabel("~nec"))
    }
}
