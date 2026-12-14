package io.nisfeb.talon.urbit

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.nisfeb.talon.data.AppDatabase
import io.nisfeb.talon.data.MarkDao
import io.nisfeb.talon.data.RailItemPrefEntity
import io.nisfeb.talon.ui.RailItem
import io.nisfeb.talon.ui.isVisible
import io.nisfeb.talon.ui.railVisibilityFromRows
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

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

        // Outbound puts target the versioned v2 bucket and stamp schemaVersion = 2.
        val puts = ship.pokesTo("settings").mapNotNull { it.json.jsonObject["put-entry"]?.jsonObject }
        val mailPut = puts.first { it["entry-key"]!!.jsonPrimitive.content == "Mail" }
        assertEquals(SettingsSyncImpl.BUCKET_RAIL_ITEMS, mailPut["bucket-key"]!!.jsonPrimitive.content)
        val mailVal = Json.parseToJsonElement(mailPut["value"]!!.jsonPrimitive.content).jsonObject
        assertEquals(SettingsSyncImpl.RAIL_ITEMS_SCHEMA, mailVal["schemaVersion"]!!.jsonPrimitive.intOrNull)
        assertEquals("true", mailVal["visible"]!!.jsonPrimitive.content)
    }

    private fun live(ship: FakeShip, body: suspend CoroutineScope.() -> Unit) = runBlocking<Unit> {
        val events = ship.channel.events().launchIn(this)
        try { body() } finally { events.cancel() }
    }

    @Test
    fun `upgraded user on already-synced ship with legacy rail-items keeps their sidebar and pushes v2 once`() {
        val ship = FakeShip("~zod")
        // Legacy ship: user hid Invites and Mail, left all other items visible (by absence).
        ship.scries["settings/desk/talon"] = buildJsonObject {
            put("desk", buildJsonObject {
                put(SettingsSyncImpl.BUCKET_RAIL_ITEMS_LEGACY, buildJsonObject {
                    put("Invites", JsonPrimitive("""{"visible":false}"""))
                    put("Mail", JsonPrimitive("""{"visible":false}"""))
                })
            })
        }.toString()

        live(ship) {
            sync.attach(ship.channel)
            sync.bootstrap()

            val rows = db.railItemPrefs().streamAll().first()
            val vis = railVisibilityFromRows(rows)
            assertNotNull(db.marks().get(MarkDao.RAIL_DEFAULTS_MIGRATED))
            assertFalse(vis.isVisible(RailItem.Invites), "legacy hidden Invites stays hidden")
            assertFalse(vis.isVisible(RailItem.Mail), "legacy hidden Mail stays hidden")
            for (item in RailItem.entries.filter { !it.defaultVisible && it != RailItem.Mail }) {
                assertTrue(vis.isVisible(item), "upgraded user keeps $item visible")
            }

            // Pushed schemaVersion=2 marker and explicit visible=true entries atomically to rail-items-v2.
            val v2Put = ship.pokesTo("settings")
                .mapNotNull { it.json.jsonObject["put-bucket"]?.jsonObject }
                .single { it["bucket-key"]?.jsonPrimitive?.content == SettingsSyncImpl.BUCKET_RAIL_ITEMS }
            val v2Bucket = v2Put["bucket"]!!.jsonObject
            val pushedKeys = v2Bucket.keys
            assertTrue(SettingsSyncImpl.RAIL_ITEMS_SCHEMA_ENTRY in pushedKeys, pushedKeys.toString())
            assertTrue("Invites" in pushedKeys && "Home" in pushedKeys && "Tasks" in pushedKeys, pushedKeys.toString())
            assertFalse("Mail" in pushedKeys, "hidden default-off item needs no row in v2")

            // Once ship holds rail-items-v2, a subsequent bootstrap does not push again.
            ship.scries["settings/desk/talon"] = buildJsonObject {
                put("desk", buildJsonObject {
                    put(SettingsSyncImpl.BUCKET_RAIL_ITEMS_LEGACY, buildJsonObject {
                        put("Invites", JsonPrimitive("""{"visible":false}"""))
                        put("Mail", JsonPrimitive("""{"visible":false}"""))
                    })
                    put(SettingsSyncImpl.BUCKET_RAIL_ITEMS, v2Bucket)
                })
            }.toString()
            val before = ship.pokesTo("settings").size
            sync.bootstrap()
            val afterRailPokes = ship.pokesTo("settings").drop(before)
                .filter { SettingsSyncImpl.BUCKET_RAIL_ITEMS in it.json.toString() }
            assertEquals(emptyList(), afterRailPokes, "one-time migration must not re-push")
        }
    }

    @Test
    fun `already-synced user with other buckets and no legacy rail-items keeps all items visible`() {
        val ship = FakeShip("~zod")
        ship.scries["settings/desk/talon"] = buildJsonObject {
            put("desk", buildJsonObject {
                put(SettingsSyncImpl.BUCKET_FOLDERS, buildJsonObject {
                    put("1", JsonPrimitive("""{"name":"Work","sortOrder":0}"""))
                })
            })
        }.toString()

        live(ship) {
            sync.attach(ship.channel)
            sync.bootstrap()

            val vis = railVisibilityFromRows(db.railItemPrefs().streamAll().first())
            for (item in RailItem.entries) {
                assertTrue(vis.isVisible(item), "already-synced user with no legacy hides keeps $item visible")
            }
            assertNotNull(db.marks().get(MarkDao.RAIL_DEFAULTS_MIGRATED))
            val v2Bucket = ship.pokesTo("settings")
                .mapNotNull { it.json.jsonObject["put-bucket"]?.jsonObject }
                .single { it["bucket-key"]?.jsonPrimitive?.content == SettingsSyncImpl.BUCKET_RAIL_ITEMS }
                .get("bucket")!!.jsonObject
            assertTrue("Home" in v2Bucket && "Mail" in v2Bucket && SettingsSyncImpl.RAIL_ITEMS_SCHEMA_ENTRY in v2Bucket, v2Bucket.toString())
        }
    }

    @Test
    fun `fresh user on a fresh ship gets minimal defaults and a second device keeps them`() {
        val ship = FakeShip("~zod")
        ship.scries["settings/desk/talon"] = """{"desk":{}}"""

        live(ship) {
            sync.attach(ship.channel)
            sync.bootstrap()

            val rows1 = db.railItemPrefs().streamAll().first()
            assertEquals(emptyList(), rows1, "fresh user has no backfilled overrides")
            val vis1 = railVisibilityFromRows(rows1)
            for (item in RailItem.entries) {
                assertEquals(item.defaultVisible, vis1.isVisible(item), "fresh user visibility for $item")
            }
            assertNotNull(db.marks().get(MarkDao.RAIL_DEFAULTS_MIGRATED))

            // Second fresh device connects to the same ship (which now holds the v2 schema marker).
            val secondDir = Files.createTempDirectory("settings-sync-rail-second-").toFile()
            val secondDb = Room.databaseBuilder<AppDatabase>(name = File(secondDir, "ui2.db").absolutePath)
                .setDriver(BundledSQLiteDriver())
                .fallbackToDestructiveMigration(dropAllTables = true)
                .build()
            val ship2 = FakeShip("~zod").apply { scries["settings/desk/talon"] = ship.settingsDesk() }
            val events2 = ship2.channel.events().launchIn(this)
            try {
                SettingsSyncImpl(db = secondDb, aiSettings = FakeAiSettings())
                    .apply { attach(ship2.channel) }
                    .bootstrap()
                val rows2 = secondDb.railItemPrefs().streamAll().first()
                assertEquals(emptyList(), rows2, "second fresh device also keeps minimal defaults")
                val vis2 = railVisibilityFromRows(rows2)
                for (item in RailItem.entries) {
                    assertEquals(item.defaultVisible, vis2.isVisible(item), "second device visibility for $item")
                }
            } finally {
                events2.cancel()
                io.nisfeb.talon.urbit.closeAfter(secondDb)
                secondDir.deleteRecursively()
            }
        }
    }

    @Test
    fun `legacy client delete on rail-items does not hide items on a new client`() = runBlocking {
        // New client explicitly shows Mail and Home (e.g. upgraded user or user toggled them on).
        db.railItemPrefs().upsert(RailItemPrefEntity(RailItem.Mail.name, visible = true))
        db.railItemPrefs().upsert(RailItemPrefEntity(RailItem.Home.name, visible = true))

        // Legacy v1 client pokes del-entry on the legacy `rail-items` bucket ("show this").
        sync.applySettingsEvent(
            buildJsonObject {
                put("del-entry", buildJsonObject {
                    put("desk", SettingsSyncImpl.DESK)
                    put("bucket-key", SettingsSyncImpl.BUCKET_RAIL_ITEMS_LEGACY)
                    put("entry-key", RailItem.Mail.name)
                })
            },
        )
        sync.applySettingsEvent(
            buildJsonObject {
                put("del-bucket", buildJsonObject {
                    put("desk", SettingsSyncImpl.DESK)
                    put("bucket-key", SettingsSyncImpl.BUCKET_RAIL_ITEMS_LEGACY)
                })
            },
        )

        val vis = railVisibilityFromRows(db.railItemPrefs().streamAll().first())
        assertTrue(vis.isVisible(RailItem.Mail), "legacy del-entry must not hide Mail on a v2 client")
        assertTrue(vis.isVisible(RailItem.Home), "legacy del-bucket must not hide Home on a v2 client")
    }

    @Test
    fun `offline hide made before legacy-ship bootstrap survives migration`() {
        val ship = FakeShip("~zod")
        ship.scries["settings/desk/talon"] = buildJsonObject {
            put("desk", buildJsonObject {
                put(SettingsSyncImpl.BUCKET_RAIL_ITEMS_LEGACY, buildJsonObject {
                    put("Invites", JsonPrimitive("""{"visible":false}"""))
                })
            })
        }.toString()

        live(ship) {
            // User hides Home while offline (before channel attach).
            sync.setRailItemVisibility(RailItem.Home, false)
            sync.attach(ship.channel)
            sync.bootstrap()

            val vis = railVisibilityFromRows(db.railItemPrefs().streamAll().first())
            assertFalse(vis.isVisible(RailItem.Home), "offline hide of Home must survive legacy migration")
            assertFalse(vis.isVisible(RailItem.Invites), "legacy hide of Invites preserved")
            assertTrue(vis.isVisible(RailItem.Mail), "untouched Mail stays visible")
        }
    }
}
