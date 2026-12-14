package io.nisfeb.talon.urbit

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.nisfeb.talon.data.AppDatabase
import io.nisfeb.talon.data.RailItemPrefEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import kotlin.test.assertEquals

class SettingsSyncRailItemsTest {

    private lateinit var tmpDir: File
    private lateinit var db: AppDatabase
    private lateinit var sync: SettingsSyncImpl

    @Before
    fun setUp() {
        tmpDir = Files.createTempDirectory("settings-sync-rail-items-test-").toFile()
        val dbFile = File(tmpDir, "ui.db")
        db = Room.databaseBuilder<AppDatabase>(name = dbFile.absolutePath)
            .setDriver(BundledSQLiteDriver())
            .fallbackToDestructiveMigration(dropAllTables = true)
            .build()
        // Mirror SettingsSyncApplyBucketTest.setUp — same fakes + ctor.
        sync = SettingsSyncImpl(
            db = db,
            aiSettings = FakeAiSettings(),
        )
    }

    @After
    fun tearDown() {
        runCatching { io.nisfeb.talon.urbit.closeAfter(db) }
        tmpDir.deleteRecursively()
    }

    @Test
    fun `applyBucket skips 'visible true' entries (absence is the default)`() = runBlocking {
        val incoming: JsonObject = buildJsonObject {
            put("Settings", buildJsonObject { put("visible", true) })
        }
        sync.applyBucket(SettingsSyncImpl.BUCKET_RAIL_ITEMS, incoming)
        val rows = db.railItemPrefs().streamAll().first()
        assertEquals(emptyList(), rows)
    }

    @Test
    fun `applyBucket replace semantics — old rows that are absent get cleared`() = runBlocking {
        // Pre-seed an explicit hide
        db.railItemPrefs().upsert(RailItemPrefEntity("Invites", false))
        // New bucket with only Settings hidden
        val incoming: JsonObject = buildJsonObject {
            put("Settings", buildJsonObject { put("visible", false) })
        }
        sync.applyBucket(SettingsSyncImpl.BUCKET_RAIL_ITEMS, incoming)
        val rows = db.railItemPrefs().streamAll().first().sortedBy { it.itemName }
        assertEquals(listOf(RailItemPrefEntity("Settings", false)), rows)
    }

    @Test
    fun `applyBucket ignores unknown enum names (forward-compat)`() = runBlocking {
        val incoming: JsonObject = buildJsonObject {
            put("Settings", buildJsonObject { put("visible", false) })
            put("UnknownFutureItem", buildJsonObject { put("visible", false) })
        }
        sync.applyBucket(SettingsSyncImpl.BUCKET_RAIL_ITEMS, incoming)
        val rows = db.railItemPrefs().streamAll().first()
        assertEquals(listOf(RailItemPrefEntity("Settings", false)), rows)
    }

    @Test
    fun `applyEntry put visible=false adds a row`() = runBlocking {
        sync.applyEntry(
            SettingsSyncImpl.BUCKET_RAIL_ITEMS,
            "Settings",
            buildJsonObject { put("visible", false) },
        )
        val rows = db.railItemPrefs().streamAll().first()
        assertEquals(listOf(RailItemPrefEntity("Settings", false)), rows)
    }

    @Test
    fun `applyEntry put visible=true deletes the row`() = runBlocking {
        db.railItemPrefs().upsert(RailItemPrefEntity("Settings", false))
        sync.applyEntry(
            SettingsSyncImpl.BUCKET_RAIL_ITEMS,
            "Settings",
            buildJsonObject { put("visible", true) },
        )
        val rows = db.railItemPrefs().streamAll().first()
        assertEquals(emptyList(), rows)
    }

    @Test
    fun `clearBucketLocally wipes all rows`() = runBlocking {
        db.railItemPrefs().upsert(RailItemPrefEntity("Settings", false))
        db.railItemPrefs().upsert(RailItemPrefEntity("Profile", false))
        sync.clearBucketLocally(SettingsSyncImpl.BUCKET_RAIL_ITEMS)
        val rows = db.railItemPrefs().streamAll().first()
        assertEquals(emptyList(), rows)
    }

    @Test
    fun `applyBucket keeps visible=true override for default-off items and drops matching defaults`() = runBlocking {
        val incoming: JsonObject = buildJsonObject {
            put("Mail", buildJsonObject { put("visible", true) })
            put("Home", buildJsonObject { put("visible", false) })
            put("Calendar", buildJsonObject { put("visible", false) })
            put("Invites", buildJsonObject { put("visible", true) })
        }
        sync.applyBucket(SettingsSyncImpl.BUCKET_RAIL_ITEMS, incoming)
        val rows = db.railItemPrefs().streamAll().first().sortedBy { it.itemName }
        assertEquals(
            listOf(
                RailItemPrefEntity("Calendar", false),
                RailItemPrefEntity("Mail", true),
            ),
            rows,
        )
    }

    @Test
    fun `applyEntry toggles default-off item on and back off`() = runBlocking {
        sync.applyEntry(
            SettingsSyncImpl.BUCKET_RAIL_ITEMS,
            "Mail",
            buildJsonObject { put("visible", true) },
        )
        assertEquals(listOf(RailItemPrefEntity("Mail", true)), db.railItemPrefs().streamAll().first())

        sync.applyEntry(
            SettingsSyncImpl.BUCKET_RAIL_ITEMS,
            "Mail",
            buildJsonObject { put("visible", false) },
        )
        assertEquals(emptyList(), db.railItemPrefs().streamAll().first())
    }

    @Test
    fun `setRailItemVisibility writes explicit overrides for both default-off and default-on items and protects Chats`() = runBlocking {
        val ship = FakeShip("~zod")
        sync.attach(ship.channel)

        // Default-off item turned ON -> writes visible=true override.
        sync.setRailItemVisibility(io.nisfeb.talon.ui.RailItem.Mail, true)
        assertEquals(listOf(RailItemPrefEntity("Mail", true)), db.railItemPrefs().streamAll().first())

        // Default-on item turned OFF -> writes visible=false override.
        sync.setRailItemVisibility(io.nisfeb.talon.ui.RailItem.Calendar, false)
        assertEquals(
            listOf(RailItemPrefEntity("Calendar", false), RailItemPrefEntity("Mail", true)),
            db.railItemPrefs().streamAll().first().sortedBy { it.itemName },
        )

        // Chats cannot be hidden.
        sync.setRailItemVisibility(io.nisfeb.talon.ui.RailItem.Chats, false)
        assertEquals(
            listOf(RailItemPrefEntity("Calendar", false), RailItemPrefEntity("Mail", true)),
            db.railItemPrefs().streamAll().first().sortedBy { it.itemName },
        )

        // Restoring both to defaults empties the table.
        sync.setRailItemVisibility(io.nisfeb.talon.ui.RailItem.Mail, false)
        sync.setRailItemVisibility(io.nisfeb.talon.ui.RailItem.Calendar, true)
        assertEquals(emptyList(), db.railItemPrefs().streamAll().first())
    }
}
