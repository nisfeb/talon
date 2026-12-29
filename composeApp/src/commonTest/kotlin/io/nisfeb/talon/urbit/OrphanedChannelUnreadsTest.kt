package io.nisfeb.talon.urbit

import io.nisfeb.talon.data.ChannelGroupEntity
import io.nisfeb.talon.data.GroupEntity
import io.nisfeb.talon.ui.ContactMap
import io.nisfeb.talon.ui.screens.isOrphanedChannel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class OrphanedChannelUnreadsTest {

    @Test
    fun `channelGroupFlagsFromUnreads extracts channel and thread nest-to-group pairs`() {
        val raw = """
            [
              {
                "source": {"channel": {"nest": "chat/~hastuc-dibtux/ui-chat", "group": "~hastuc-dibtux/shrubbery"}},
                "activity": {"count": 100, "notify-count": 0, "recency": 1}
              },
              {
                "source": {"thread": {"channel": "diary/~hastuc-dibtux/screeds", "group": "~hastuc-dibtux/shrubbery", "key": {"id": "~tiller-tolbus/1", "time": "1"}}},
                "activity": {"count": 1, "notify-count": 1, "recency": 2}
              },
              {
                "source": {"dm": {"ship": "~bus"}},
                "activity": {"count": 3, "notify-count": 3, "recency": 3}
              },
              {
                "source": {"channel": {"nest": "", "group": "~bus/g"}},
                "activity": {}
              },
              "not-an-object"
            ]
        """.trimIndent()
        val parsed = channelGroupFlagsFromUnreads(Json.parseToJsonElement(raw).jsonArray)
        assertEquals(
            mapOf(
                "chat/~hastuc-dibtux/ui-chat" to "~hastuc-dibtux/shrubbery",
                "diary/~hastuc-dibtux/screeds" to "~hastuc-dibtux/shrubbery",
            ),
            parsed,
        )
    }

    @Test
    fun `channelGroupFlagsFromUnreads prefers channel entry over thread entry for same nest`() {
        val raw = """
            [
              {"source": {"thread": {"channel": "chat/~bus/a", "group": "~bus/old", "key": {"id": "~bus/1", "time": "1"}}}, "activity": {}},
              {"source": {"channel": {"nest": "chat/~bus/a", "group": "~bus/current"}}, "activity": {}},
              {"source": {"thread": {"channel": "chat/~bus/a", "group": "~bus/other", "key": {"id": "~bus/2", "time": "2"}}}, "activity": {}}
            ]
        """.trimIndent()
        val parsed = channelGroupFlagsFromUnreads(Json.parseToJsonElement(raw).jsonArray)
        assertEquals(mapOf("chat/~bus/a" to "~bus/current"), parsed)
    }

    @Test
    fun `isGroupHost matches our own ship with or without leading sig`() {
        assertTrue(isGroupHost("~zod/crew", "~zod"))
        assertTrue(isGroupHost("~zod/crew", "zod"))
        assertFalse(isGroupHost("~bus/crew", "~zod"))
        assertFalse(isGroupHost("~zod-sub/crew", "~zod"))
        assertFalse(isGroupHost("~zod/crew", null))
        assertFalse(isGroupHost("~zod/crew", ""))
    }

    @Test
    fun `isOrphanedChannel flags unmapped channel nests only once groups are known`() {
        val map = ContactMap(
            groups = listOf(GroupEntity("~bus/crew", "Crew", null)),
            channelGroups = listOf(ChannelGroupEntity("chat/~bus/general", "~bus/crew")),
        )
        assertFalse(isOrphanedChannel("chat/~old/ui-chat", ContactMap.EMPTY, groupsKnown = false))
        // The channels kept from the last session say it before this one's read lands.
        assertTrue(isOrphanedChannel("chat/~old/ui-chat", map, groupsKnown = false))
        assertFalse(isOrphanedChannel("chat/~bus/general", map, groupsKnown = false))
        assertTrue(isOrphanedChannel("chat/~old/ui-chat", map, groupsKnown = true))
        assertTrue(isOrphanedChannel("diary/~old/screeds", map, groupsKnown = true))
        assertTrue(isOrphanedChannel("heap/~old/gallery", map, groupsKnown = true))
        assertFalse(isOrphanedChannel("chat/~bus/general", map, groupsKnown = true))
        assertFalse(isOrphanedChannel("~bus", map, groupsKnown = true))
        assertFalse(isOrphanedChannel("0v1.club", map, groupsKnown = true))
        assertFalse(isOrphanedChannel("notes/~old/book", map, groupsKnown = true))
    }
}
