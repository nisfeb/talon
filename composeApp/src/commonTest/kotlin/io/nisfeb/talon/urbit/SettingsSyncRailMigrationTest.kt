package io.nisfeb.talon.urbit

import io.nisfeb.talon.data.RailItemPrefEntity
import io.nisfeb.talon.ui.RailItem
import io.nisfeb.talon.ui.isVisible
import io.nisfeb.talon.ui.railVisibilityFromRows
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Pure-logic tests for converting legacy v1 rail-items (absence = visible)
 * into sparse v2 rows (absence = [RailItem.defaultVisible]).
 */
class SettingsSyncRailMigrationTest {

    @Test
    fun `legacy bucket converts absent default-off items to visible=true and preserves hides`() {
        val legacy = mapOf(
            "Invites" to buildJsonObject { put("visible", false) },
            "Mail" to buildJsonObject { put("visible", false) },
            "Chats" to buildJsonObject { put("visible", false) }, // Chats cannot be hidden
            "emptied" to buildJsonObject { put("emptied", 123L) },
            "UnknownFutureItem" to buildJsonObject { put("visible", false) },
        )
        val rows = SettingsSyncImpl.migratedRailRowsFromLegacyBucket(legacy)
        val vis = railVisibilityFromRows(rows)

        assertTrue(vis.isVisible(RailItem.Chats), "Chats stays visible")
        assertFalse(vis.isVisible(RailItem.Invites), "hidden default-on item preserved")
        assertFalse(vis.isVisible(RailItem.Mail), "hidden default-off item preserved")
        assertTrue(rows.none { it.itemName == RailItem.Mail.name }, "default-off hidden item needs no sparse row")
        assertTrue(rows.none { it.itemName == RailItem.Chats.name }, "Chats never stored")
        for (item in RailItem.entries.filter { !it.defaultVisible && it != RailItem.Mail }) {
            assertTrue(vis.isVisible(item), "absent legacy item $item stays visible")
            assertTrue(rows.any { it.itemName == item.name && it.visible }, "explicit visible=true row for $item")
        }
    }

    @Test
    fun `legacy emptied-only bucket keeps every item visible`() {
        val legacy = mapOf("emptied" to buildJsonObject { put("emptied", 123L) })
        val rows = SettingsSyncImpl.migratedRailRowsFromLegacyBucket(legacy)
        val vis = railVisibilityFromRows(rows)
        for (item in RailItem.entries) {
            assertTrue(vis.isVisible(item), "$item stays visible")
        }
        assertEquals(
            RailItem.entries.filter { !it.defaultVisible }.map { it.name }.sorted(),
            rows.map { it.itemName }.sorted(),
        )
    }

    @Test
    fun `local migration keeps explicit hides and backfills visible=true for untouched default-off items`() {
        val local = listOf(
            RailItemPrefEntity(RailItem.Calendar.name, visible = false),
            RailItemPrefEntity(RailItem.Home.name, visible = false),
        )
        val rows = SettingsSyncImpl.migratedRailRowsFromLocal(local)
        val vis = railVisibilityFromRows(rows)
        assertFalse(vis.isVisible(RailItem.Calendar))
        assertFalse(vis.isVisible(RailItem.Home))
        assertTrue(rows.none { it.itemName == RailItem.Home.name })
        for (item in RailItem.entries.filter { !it.defaultVisible && it != RailItem.Home }) {
            assertTrue(vis.isVisible(item), "$item stays visible")
        }
    }
}
