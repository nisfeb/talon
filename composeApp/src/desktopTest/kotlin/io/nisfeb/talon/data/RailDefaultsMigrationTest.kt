package io.nisfeb.talon.data

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import io.nisfeb.talon.ui.RailItem
import io.nisfeb.talon.ui.isVisible
import io.nisfeb.talon.ui.railVisibilityFromRows
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Verifies Room migration 61 → 62 preserves pre-upgrade sidebar visibility by
 * backfilling explicit `visible = true` rows for untouched default-off items,
 * while fresh installs start at v62 with minimal defaults.
 */
class RailDefaultsMigrationTest {

    @Test
    fun `upgrade from 61 to 62 keeps untouched default-off items visible and preserves existing hides`() = runBlocking {
        val dir = createTempDirectory(prefix = "talon-rail-61-62-").toFile()
        try {
            val path = File(dir, "talon.db").absolutePath
            fun open() = Room.databaseBuilder<AppDatabase>(name = path)
                .setDriver(BundledSQLiteDriver())
                .addMigrations(*SHARED_MIGRATIONS)
                .build()

            // Create schema, then downgrade version marker to v61 with pre-upgrade rows:
            // user hid Invites (default-on) and Mail (default-off), and left everything else visible.
            open().apply {
                railItemPrefs().replaceAll(
                    listOf(
                        RailItemPrefEntity(RailItem.Invites.name, visible = false),
                        RailItemPrefEntity(RailItem.Mail.name, visible = false),
                    ),
                )
                close()
            }
            BundledSQLiteDriver().open(path).apply {
                execSQL("DELETE FROM marks WHERE name = '${MarkDao.RAIL_DEFAULTS_MIGRATED}'")
                execSQL("PRAGMA user_version = 61")
                close()
            }

            open().apply {
                val rows = railItemPrefs().streamAll().first()
                val vis = railVisibilityFromRows(rows)
                assertNotNull(marks().get(MarkDao.RAIL_DEFAULTS_MIGRATED), "migration mark recorded")
                // Existing explicit hides stay hidden.
                assertFalse(vis.isVisible(RailItem.Invites), "previously hidden Invites stays hidden")
                assertFalse(vis.isVisible(RailItem.Mail), "previously hidden Mail stays hidden")
                // Every other default-off item had no row in v61 (= visible) and must stay visible.
                for (item in RailItem.entries.filter { !it.defaultVisible && it != RailItem.Mail }) {
                    assertTrue(vis.isVisible(item), "upgraded user must keep $item visible")
                }
                // Default-on items that weren't hidden stay visible.
                for (item in RailItem.entries.filter { it.defaultVisible && it != RailItem.Invites }) {
                    assertTrue(vis.isVisible(item), "$item stays visible")
                }
                close()
            }
            Unit
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `fresh database at v62 starts with minimal defaults and no backfilled rows`() = runBlocking {
        val dir = createTempDirectory(prefix = "talon-rail-fresh-").toFile()
        try {
            val path = File(dir, "talon.db").absolutePath
            val db = Room.databaseBuilder<AppDatabase>(name = path)
                .setDriver(BundledSQLiteDriver())
                .addMigrations(*SHARED_MIGRATIONS)
                .build()
            try {
                val rows = db.railItemPrefs().streamAll().first()
                assertEquals(emptyList(), rows)
                assertNull(db.marks().get(MarkDao.RAIL_DEFAULTS_MIGRATED))
                val vis = railVisibilityFromRows(rows)
                for (item in RailItem.entries) {
                    assertEquals(item.defaultVisible, vis.isVisible(item), "fresh install visibility for $item")
                }
            } finally {
                db.close()
            }
        } finally {
            dir.deleteRecursively()
        }
    }
}
