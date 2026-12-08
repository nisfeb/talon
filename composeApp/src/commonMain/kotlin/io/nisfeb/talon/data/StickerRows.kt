package io.nisfeb.talon.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert
import androidx.room.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL
import kotlinx.coroutines.flow.Flow

/**
 * Content-addressed upload cache keyed by `(sha256, storageFingerprint)`.
 * Prevents re-uploading the same sticker, image, or file to S3/Memex when
 * shared across multiple groups, DMs, threads, or sticker packs. Keying
 * on [storageFingerprint] automatically invalidates old-bucket URLs if
 * the user switches `%storage` buckets or providers.
 */
@Entity(
    tableName = "upload_cache",
    primaryKeys = ["sha256", "storageFingerprint"],
)
data class UploadCacheEntity(
    val sha256: String,
    val storageFingerprint: String,
    val hostedUrl: String,
    val mimeType: String,
    val width: Int,
    val height: Int,
    val sizeBytes: Long,
    val uploadedAtMs: Long,
)

/**
 * Per-ship 128-bit random salt used to compute deterministic, unguessable
 * S3 object keys (`hmacSha256(salt, sha256).ext`) so two devices on the
 * same ship converge on a single S3 object per content hash. Synced via
 * `%settings` `ui-prefs` (`ENTRY_UPLOAD_SALT`).
 */
@Entity(tableName = "upload_salt")
data class UploadSaltEntity(
    @PrimaryKey val id: Int = 0,
    val salt: String,
)

/**
 * One installed sticker pack — whether hand-created, imported from
 * Telegram or an archive, or installed from another Talon user. Every
 * pack shares the same unified hosted `pack.json` representation so all
 * devices and peers read directly from [manifestUrl] without touching
 * Telegram or any relay.
 */
@Entity(tableName = "sticker_packs")
data class StickerPackEntity(
    @PrimaryKey val packId: String,
    val title: String,
    val author: String?,
    val source: String?,
    val manifestUrl: String,
    val version: Int,
    val sortOrder: Int,
    val coverUrl: String?,
    val installedAtMs: Long,
    val updatedAtMs: Long,
    /** Manifest URL last hydrated into the local `stickers` table; `""` until fetched. */
    val hydratedManifestUrl: String = "",
)

/**
 * One sticker belonging to an installed [StickerPackEntity]. Populated
 * from the pack's `pack.json` manifest.
 */
@Entity(
    tableName = "stickers",
    primaryKeys = ["packId", "stickerId"],
    indices = [Index(value = ["packId"])],
)
data class StickerEntity(
    val packId: String,
    val stickerId: String,
    val position: Int,
    val emojis: String,
    val width: Int,
    val height: Int,
    val mimeType: String,
    val animated: Boolean,
    val sha256: String?,
    val hostedUrl: String,
)

/**
 * Device-local sticker usage + favorites, mirroring [ReactionUsageEntity].
 */
@Entity(
    tableName = "sticker_usage",
    primaryKeys = ["packId", "stickerId"],
)
data class StickerUsageEntity(
    val packId: String,
    val stickerId: String,
    val useCount: Int,
    val lastUsedMs: Long,
    val isFavorite: Boolean,
)

@Dao
interface UploadCacheDao {
    @Query("SELECT * FROM upload_cache WHERE sha256 = :sha256 AND storageFingerprint = :storageFingerprint")
    suspend fun get(sha256: String, storageFingerprint: String): UploadCacheEntity?

    @Upsert
    suspend fun upsert(row: UploadCacheEntity)

    @Query("DELETE FROM upload_cache WHERE hostedUrl = :hostedUrl")
    suspend fun deleteByUrl(hostedUrl: String)

    @Query("DELETE FROM upload_cache WHERE sha256 = :sha256 AND storageFingerprint = :storageFingerprint")
    suspend fun delete(sha256: String, storageFingerprint: String)

    @Query("SELECT salt FROM upload_salt WHERE id = 0")
    suspend fun getSalt(): String?

    @Upsert
    suspend fun upsertSalt(row: UploadSaltEntity)
}

@Dao
interface StickerDao {
    @Query("SELECT * FROM sticker_packs ORDER BY sortOrder ASC, installedAtMs ASC")
    fun streamPacks(): Flow<List<StickerPackEntity>>

    @Query("SELECT * FROM sticker_packs ORDER BY sortOrder ASC, installedAtMs ASC")
    suspend fun allPacks(): List<StickerPackEntity>

    @Query("SELECT * FROM sticker_packs WHERE packId = :packId")
    suspend fun getPack(packId: String): StickerPackEntity?

    @Query("SELECT * FROM sticker_packs WHERE source = :source LIMIT 1")
    suspend fun findPackBySource(source: String): StickerPackEntity?

    @Upsert
    suspend fun upsertPack(pack: StickerPackEntity)

    @Upsert
    suspend fun upsertPacks(packs: List<StickerPackEntity>)

    @Query("DELETE FROM sticker_packs WHERE packId = :packId")
    suspend fun deletePack(packId: String)

    @Query("DELETE FROM sticker_packs")
    suspend fun deleteAllPacks()

    @Query("SELECT * FROM stickers WHERE packId = :packId ORDER BY position ASC")
    fun streamStickers(packId: String): Flow<List<StickerEntity>>

    @Query("SELECT * FROM stickers ORDER BY packId ASC, position ASC")
    fun streamAllStickers(): Flow<List<StickerEntity>>

    @Query("SELECT * FROM stickers WHERE packId = :packId ORDER BY position ASC")
    suspend fun stickersForPack(packId: String): List<StickerEntity>

    @Query("SELECT COUNT(*) FROM stickers WHERE packId = :packId")
    suspend fun countForPack(packId: String): Int

    @Upsert
    suspend fun upsertStickers(rows: List<StickerEntity>)

    @Query("DELETE FROM stickers WHERE packId = :packId")
    suspend fun deleteStickersForPack(packId: String)

    @Query("DELETE FROM stickers")
    suspend fun deleteAllStickers()

    @Query("SELECT * FROM sticker_usage ORDER BY lastUsedMs DESC")
    fun streamUsage(): Flow<List<StickerUsageEntity>>

    @Query("SELECT * FROM sticker_usage WHERE packId = :packId AND stickerId = :stickerId")
    suspend fun getUsage(packId: String, stickerId: String): StickerUsageEntity?

    @Upsert
    suspend fun upsertUsage(row: StickerUsageEntity)

    @Query("DELETE FROM sticker_usage WHERE packId = :packId")
    suspend fun deleteUsageForPack(packId: String)

    @androidx.room.Transaction
    suspend fun replacePackAndStickers(pack: StickerPackEntity, rows: List<StickerEntity>) {
        upsertPack(pack)
        deleteStickersForPack(pack.packId)
        upsertStickers(rows)
    }

    @androidx.room.Transaction
    suspend fun hydratePackIfUnchanged(
        packId: String,
        expectedManifestUrl: String,
        title: String,
        version: Int,
        coverUrl: String?,
        rows: List<StickerEntity>,
    ): Boolean {
        val latest = getPack(packId) ?: return false
        if (latest.manifestUrl != expectedManifestUrl) return false
        upsertPack(
            latest.copy(
                title = title,
                version = maxOf(latest.version, version),
                coverUrl = coverUrl ?: latest.coverUrl,
                hydratedManifestUrl = expectedManifestUrl,
            ),
        )
        deleteStickersForPack(packId)
        upsertStickers(rows)
        return true
    }

    @androidx.room.Transaction
    suspend fun deletePackCascade(packId: String) {
        deleteStickersForPack(packId)
        deleteUsageForPack(packId)
        deletePack(packId)
    }
}

internal val STICKERS_AND_UPLOAD_CACHE_SQL = listOf(
    "CREATE TABLE IF NOT EXISTS `upload_cache` (`sha256` TEXT NOT NULL, `storageFingerprint` TEXT NOT NULL, " +
        "`hostedUrl` TEXT NOT NULL, `mimeType` TEXT NOT NULL, `width` INTEGER NOT NULL, `height` INTEGER NOT NULL, " +
        "`sizeBytes` INTEGER NOT NULL, `uploadedAtMs` INTEGER NOT NULL, PRIMARY KEY(`sha256`, `storageFingerprint`))",
    "CREATE TABLE IF NOT EXISTS `upload_salt` (`id` INTEGER NOT NULL, `salt` TEXT NOT NULL, PRIMARY KEY(`id`))",
    "CREATE TABLE IF NOT EXISTS `sticker_packs` (`packId` TEXT NOT NULL, `title` TEXT NOT NULL, `author` TEXT, " +
        "`source` TEXT, `manifestUrl` TEXT NOT NULL, `version` INTEGER NOT NULL, `sortOrder` INTEGER NOT NULL, " +
        "`coverUrl` TEXT, `installedAtMs` INTEGER NOT NULL, `updatedAtMs` INTEGER NOT NULL, " +
        "`hydratedManifestUrl` TEXT NOT NULL DEFAULT '', PRIMARY KEY(`packId`))",
    "CREATE TABLE IF NOT EXISTS `stickers` (`packId` TEXT NOT NULL, `stickerId` TEXT NOT NULL, " +
        "`position` INTEGER NOT NULL, `emojis` TEXT NOT NULL, `width` INTEGER NOT NULL, `height` INTEGER NOT NULL, " +
        "`mimeType` TEXT NOT NULL, `animated` INTEGER NOT NULL, `sha256` TEXT, `hostedUrl` TEXT NOT NULL, " +
        "PRIMARY KEY(`packId`, `stickerId`))",
    "CREATE INDEX IF NOT EXISTS `index_stickers_packId` ON `stickers` (`packId`)",
    "CREATE TABLE IF NOT EXISTS `sticker_usage` (`packId` TEXT NOT NULL, `stickerId` TEXT NOT NULL, " +
        "`useCount` INTEGER NOT NULL, `lastUsedMs` INTEGER NOT NULL, `isFavorite` INTEGER NOT NULL, " +
        "PRIMARY KEY(`packId`, `stickerId`))",
)

/** 59 to 60: upload dedup cache, per-ship upload salt, and sticker packs. Android runs the same statements. */
val STICKERS_MIGRATION = object : Migration(59, 60) {
    override fun migrate(connection: SQLiteConnection) {
        STICKERS_AND_UPLOAD_CACHE_SQL.forEach { connection.execSQL(it) }
    }
}
