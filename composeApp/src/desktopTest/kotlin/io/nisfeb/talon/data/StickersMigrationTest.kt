package io.nisfeb.talon.data

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * 60 adds upload_cache, upload_salt, sticker_packs, stickers, and sticker_usage.
 * Verify that upgrading a real version-59 DB (none of the 5 tables present)
 * keeps existing rows such as orrery_sent and orrery_accounts without falling
 * back to a destructive wipe.
 */
class StickersMigrationTest {
    @Test
    fun `an upgrade from 59 to 60 creates sticker tables and keeps orrery state`() = runBlocking {
        val dir = createTempDirectory(prefix = "talon-stickers-mig-").toFile()
        try {
            val path = File(dir, "talon.db").absolutePath
            fun open() = Room.databaseBuilder<AppDatabase>(name = path)
                .setDriver(BundledSQLiteDriver())
                .addMigrations(*SHARED_MIGRATIONS)
                .build()
            open().apply {
                orreryAccounts().upsert(OrreryAccountEntity("~zod", "c1", "k1.secret"))
                orrerySent().put(OrrerySentEntity("~zod", "status:~nec", "abc", 1_000L))
                close()
            }
            // Simulate a real v59 DB: none of the v60 tables exist yet.
            BundledSQLiteDriver().open(path).apply {
                execSQL("DROP TABLE sticker_usage")
                execSQL("DROP TABLE stickers")
                execSQL("DROP TABLE sticker_packs")
                execSQL("DROP TABLE upload_salt")
                execSQL("DROP TABLE upload_cache")
                execSQL("PRAGMA user_version = 59")
                close()
            }
            open().apply {
                assertEquals("k1.secret", orreryAccounts().get("~zod")?.token, "orrery key kept")
                assertEquals("abc", orrerySent().get("~zod", "status:~nec")?.value, "orrery_sent kept")
                stickers().upsertPack(
                    StickerPackEntity(
                        packId = "p1", title = "Pack", author = null, source = null,
                        manifestUrl = "https://example.com/pack.json", version = 1, sortOrder = 0,
                        coverUrl = null, installedAtMs = 1L, updatedAtMs = 1L,
                    ),
                )
                assertEquals("Pack", stickers().getPack("p1")?.title)
                close()
            }
            Unit
        } finally {
            dir.deleteRecursively()
        }
    }
}
