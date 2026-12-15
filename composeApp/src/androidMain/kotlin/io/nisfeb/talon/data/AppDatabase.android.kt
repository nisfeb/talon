package io.nisfeb.talon.data

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Android-side actual for the KMP AppDatabase. Empty class body —
 * Room's compiler synthesises everything from the expect declaration's
 * `@Database` metadata. The factory function below is what the rest of
 * the Android module (composeApp) calls to obtain an instance.
 */
actual abstract class AppDatabase : RoomDatabase() {
    actual abstract fun messages(): MessageDao
    actual abstract fun reactions(): ReactionDao
    actual abstract fun unreads(): UnreadDao
    actual abstract fun threadUnreads(): ThreadUnreadDao
    actual abstract fun contacts(): ContactDao
    actual abstract fun clubs(): ClubDao
    actual abstract fun groups(): GroupDao
    actual abstract fun folders(): FolderDao
    actual abstract fun bookmarks(): BookmarkDao
    actual abstract fun notifyPrefs(): NotifyPreferenceDao
    actual abstract fun groupOrders(): GroupOrderDao
    actual abstract fun reactionUsage(): ReactionUsageDao
    actual abstract fun embeddings(): EmbeddingDao
    actual abstract fun bookmarkFolders(): BookmarkFolderDao
    actual abstract fun messageMedia(): MessageMediaDao
    actual abstract fun railItemPrefs(): RailItemPrefDao
    actual abstract fun dmInvites(): DmInviteDao
    actual abstract fun assistantHistory(): AssistantHistoryDao
    actual abstract fun assistantConversations(): AssistantConversationDao
    actual abstract fun loops(): LoopDao
    actual abstract fun loopRuns(): LoopRunDao
    actual abstract fun loopHolds(): LoopHoldDao
    actual abstract fun notes(): NotesDao
    actual abstract fun mailRows(): MailRowDao
    actual abstract fun calendarCache(): CalendarCacheDao
    actual abstract fun orreryAccounts(): OrreryAccountDao
    actual abstract fun orreryNoticed(): OrreryNoticedDao
    actual abstract fun orrerySent(): OrrerySentDao
    actual abstract fun cometDomes(): CometDomeDao
    actual abstract fun urbUnfurls(): UrbUnfurlDao
    actual abstract fun followedThreads(): FollowedThreadDao
    actual abstract fun orreryCache(): OrreryCacheDao
    actual abstract fun notices(): NoticeDao
    actual abstract fun settingsOutbox(): SettingsOutboxDao
    actual abstract fun marks(): MarkDao
    actual abstract fun latticeKeys(): LatticeKeyDao
    actual abstract fun uploadCache(): UploadCacheDao
    actual abstract fun stickers(): StickerDao
}

/**
 * Mirror of the production `AppDatabase.build` so the composeApp Android
 * APK opens an equivalent database. The migrations are copied verbatim
 * from app/AppDatabase.kt so a user migrating between the two APKs sees
 * the same schema evolution. The DB file name is owned by the caller —
 * production passes per-ship names; composeApp will eventually do the
 * same once the ship-switching plumbing lands here.
 */
fun createAppDatabase(context: Context, name: String): AppDatabase {
    return Room.databaseBuilder(
        context.applicationContext,
        AppDatabase::class.java,
        name,
    )
        .addMigrations(
            MIGRATION_17_18, MIGRATION_18_19, MIGRATION_19_20,
            MIGRATION_20_21, MIGRATION_21_22, MIGRATION_22_23,
            MIGRATION_23_24, MIGRATION_24_25, MIGRATION_25_26,
            MIGRATION_26_27, MIGRATION_27_28, MIGRATION_28_29,
            MIGRATION_29_30, MIGRATION_30_31, MIGRATION_34_35, MIGRATION_35_36,
            MIGRATION_36_37, MIGRATION_37_38, MIGRATION_38_39,
            MIGRATION_40_41, MIGRATION_41_42, MIGRATION_42_43, MIGRATION_43_44, MIGRATION_44_45,
            MIGRATION_45_46, MIGRATION_46_47, MIGRATION_47_48, MIGRATION_48_49, MIGRATION_49_50,
            MIGRATION_50_51, MIGRATION_51_52, MIGRATION_52_53, MIGRATION_53_54, MIGRATION_54_55,
            MIGRATION_55_56, MIGRATION_56_57, MIGRATION_57_58,
            MIGRATION_58_59, MIGRATION_59_60, MIGRATION_60_61, MIGRATION_61_62,
        )
        // dropAllTables = true preserves the pre-2.7 behaviour: when
        // Room can't find a migration path, drop everything and rebuild.
        // Last-resort safety net for users on versions older than 17.
        .fallbackToDestructiveMigration(dropAllTables = true)
        .build()
}

private val MIGRATION_17_18 = object : Migration(17, 18) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "ALTER TABLE folder_members ADD COLUMN kind TEXT NOT NULL DEFAULT 'whom'"
        )
    }
}

private val MIGRATION_18_19 = object : Migration(18, 19) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("DROP TABLE IF EXISTS pins")
    }
}

private val MIGRATION_19_20 = object : Migration(19, 20) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE messages ADD COLUMN title TEXT")
        db.execSQL("ALTER TABLE messages ADD COLUMN image TEXT")
    }
}

private val MIGRATION_20_21 = object : Migration(20, 21) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE channel_groups ADD COLUMN pinnedPostId TEXT")
    }
}

private val MIGRATION_21_22 = object : Migration(21, 22) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS message_embeddings (
                whom TEXT NOT NULL,
                id TEXT NOT NULL,
                vector BLOB NOT NULL,
                dim INTEGER NOT NULL,
                textHash INTEGER NOT NULL,
                PRIMARY KEY (whom, id)
            )
            """.trimIndent()
        )
    }
}

private val MIGRATION_22_23 = object : Migration(22, 23) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS bookmark_folders (
                id INTEGER NOT NULL PRIMARY KEY AUTOINCREMENT,
                name TEXT NOT NULL,
                sortOrder INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS bookmark_folder_members (
                folderId INTEGER NOT NULL,
                whom TEXT NOT NULL,
                postId TEXT NOT NULL,
                ordinal INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY (folderId, whom, postId)
            )
            """.trimIndent()
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS index_bookmark_folder_members_whom_postId " +
                "ON bookmark_folder_members (whom, postId)"
        )
    }
}

private val MIGRATION_23_24 = object : Migration(23, 24) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS index_messages_whom_parentId_sentMs " +
                "ON messages (whom, parentId, sentMs)"
        )
    }
}

private val MIGRATION_24_25 = object : Migration(24, 25) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS index_channel_groups_groupFlag " +
                "ON channel_groups (groupFlag)"
        )
    }
}

private val MIGRATION_25_26 = object : Migration(25, 26) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS watchwords (
                id INTEGER NOT NULL PRIMARY KEY AUTOINCREMENT,
                term TEXT NOT NULL,
                notify INTEGER NOT NULL,
                createdMs INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            "CREATE UNIQUE INDEX IF NOT EXISTS index_watchwords_term " +
                "ON watchwords (term)"
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS watchword_hits (
                term TEXT NOT NULL,
                whom TEXT NOT NULL,
                postId TEXT NOT NULL,
                sentMs INTEGER NOT NULL,
                snippet TEXT NOT NULL,
                PRIMARY KEY (term, whom, postId)
            )
            """.trimIndent()
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS index_watchword_hits_term_sentMs " +
                "ON watchword_hits (term, sentMs)"
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS index_watchword_hits_sentMs " +
                "ON watchword_hits (sentMs)"
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS watchword_chat_excludes (
                whom TEXT NOT NULL PRIMARY KEY
            )
            """.trimIndent()
        )
    }
}

private val MIGRATION_27_28 = object : Migration(27, 28) {
    override fun migrate(db: SupportSQLiteDatabase) {
        // Per-row send state for our own outgoing channel posts. Old
        // rows get NULL, which is the "not tracked / sent" path the UI
        // already treats as the default. See MessageEntity.status
        // KDoc for the value contract.
        db.execSQL("ALTER TABLE messages ADD COLUMN status TEXT")
    }
}

private val MIGRATION_28_29 = object : Migration(28, 29) {
    override fun migrate(db: SupportSQLiteDatabase) {
        // Host-defined channel order within each group. Pre-existing
        // rows get 0 (the default), which keeps the alpha-by-nest
        // tiebreaker the home list already uses; the next bootstrap
        // populates real values from the %groups scry's iteration
        // order. See ChannelGroupEntity.ordinal KDoc.
        db.execSQL(
            "ALTER TABLE channel_groups ADD COLUMN ordinal INTEGER NOT NULL DEFAULT 0",
        )
    }
}

private val MIGRATION_29_30 = object : Migration(29, 30) {
    override fun migrate(db: SupportSQLiteDatabase) {
        // Derived media index table. Empty after migration — the
        // first launch on the new version runs a one-shot backfill
        // that walks existing messages and re-derives rows. See
        // MessageMediaEntity KDoc.
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS message_media (
                whom TEXT NOT NULL,
                messageId TEXT NOT NULL,
                url TEXT NOT NULL,
                category TEXT NOT NULL,
                displayText TEXT,
                sentMs INTEGER NOT NULL,
                author TEXT NOT NULL,
                PRIMARY KEY (whom, messageId, url)
            )
            """.trimIndent()
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS index_message_media_whom_category_sentMs " +
                "ON message_media (whom, category, sentMs)"
        )
    }
}

private val MIGRATION_30_31 = object : Migration(30, 31) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS rail_item_prefs (
                itemName TEXT NOT NULL PRIMARY KEY,
                visible INTEGER NOT NULL
            )
            """.trimIndent()
        )
    }
}

// New table only — everyone on the current release sits at 34, so this
// one hop spares their (expensive) on-device embeddings from a
// destructive rebuild. Older installs still fall back to drop+rebuild.
private val MIGRATION_34_35 = object : Migration(34, 35) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS assistant_history (
                id INTEGER NOT NULL PRIMARY KEY AUTOINCREMENT,
                mode TEXT NOT NULL,
                question TEXT NOT NULL,
                answer TEXT NOT NULL,
                createdAt INTEGER NOT NULL
            )
            """.trimIndent()
        )
    }
}

// Conversation grouping: a conversations table + a conversationId on
// each turn (default 0 = legacy ungrouped). Additive, non-destructive.
private val MIGRATION_35_36 = object : Migration(35, 36) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE assistant_history ADD COLUMN conversationId INTEGER NOT NULL DEFAULT 0")
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS assistant_conversation (
                id INTEGER NOT NULL PRIMARY KEY AUTOINCREMENT,
                title TEXT NOT NULL,
                createdAt INTEGER NOT NULL,
                updatedAt INTEGER NOT NULL,
                centroid BLOB NOT NULL,
                dim INTEGER NOT NULL,
                turnCount INTEGER NOT NULL
            )
            """.trimIndent()
        )
    }
}

// Cross-device sync for assistant history: a global id (gid) on each
// conversation + turn, plus convGid on a turn to re-link it to its
// conversation on a peer device. Backfill existing rows with random
// 128-bit ids (matching data.newGid()'s format) so pre-sync history is
// addressable too. Additive, non-destructive.
private val MIGRATION_36_37 = object : Migration(36, 37) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE assistant_conversation ADD COLUMN gid TEXT NOT NULL DEFAULT ''")
        db.execSQL("UPDATE assistant_conversation SET gid = lower(hex(randomblob(16))) WHERE gid = ''")
        db.execSQL("ALTER TABLE assistant_history ADD COLUMN gid TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE assistant_history ADD COLUMN convGid TEXT NOT NULL DEFAULT ''")
        db.execSQL("UPDATE assistant_history SET gid = lower(hex(randomblob(16))) WHERE gid = ''")
        // COALESCE to '' so a turn whose conversation row is missing
        // (orphaned conversationId) backfills to '' rather than NULL —
        // convGid is NOT NULL, and a NULL here would fail the migration
        // and brick app startup.
        db.execSQL(
            "UPDATE assistant_history SET convGid = COALESCE(" +
                "(SELECT c.gid FROM assistant_conversation c WHERE c.id = assistant_history.conversationId), '') " +
                "WHERE convGid = '' AND conversationId != 0",
        )
    }
}

// User-defined loops: a definition table + a local run-history table.
// Two new tables only, so installs on the current version keep their
// (expensive) embeddings rather than hitting destructive fallback.
// No DEFAULT clauses — matches the entity-derived schema (Kotlin
// constructor defaults are not SQL defaults), mirroring MIGRATION_35_36.
private val MIGRATION_37_38 = object : Migration(37, 38) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS loop (
                id INTEGER NOT NULL PRIMARY KEY AUTOINCREMENT,
                gid TEXT NOT NULL,
                name TEXT NOT NULL,
                prompt TEXT NOT NULL,
                intervalMinutes INTEGER NOT NULL,
                enabled INTEGER NOT NULL,
                writesAuthorized INTEGER NOT NULL,
                createdAt INTEGER NOT NULL,
                updatedAt INTEGER NOT NULL,
                lastRunAt INTEGER NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS loop_run (
                id INTEGER NOT NULL PRIMARY KEY AUTOINCREMENT,
                loopId INTEGER NOT NULL,
                ranAt INTEGER NOT NULL,
                ok INTEGER NOT NULL,
                output TEXT NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS index_loop_run_loopId_ranAt ON loop_run (loopId, ranAt)",
        )
    }
}

// Weekly (time-of-day + weekday) scheduling for loops. Three columns
// added to the existing loop table; DEFAULTs keep every pre-existing
// loop on its current interval behavior. Additive, so installs keep
// their data instead of hitting destructive fallback.
private val MIGRATION_38_39 = object : Migration(38, 39) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE loop ADD COLUMN scheduleKind TEXT NOT NULL DEFAULT 'interval'")
        db.execSQL("ALTER TABLE loop ADD COLUMN atMinuteOfDay INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE loop ADD COLUMN daysMask INTEGER NOT NULL DEFAULT 0")
    }
}

/**
 * The daily digest is gone, and so is the table it wrote to.
 *
 * Dropped rather than left behind: it held generated summaries of
 * days that have passed, nothing else ever read it, and a table kept
 * "just in case" is one the next reader has to work out the status of.
 */
private val MIGRATION_40_41 = object : Migration(40, 41) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("DROP TABLE IF EXISTS daily_digests")
    }
}

/** Mail folders kept for a cold start. The statement is shared with desktop and iOS. */
private val MIGRATION_41_42 = object : Migration(41, 42) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(MAIL_ROWS_SQL)
    }
}

/** The calendar's last answer, kept for a cold start. Shared statement. */
private val MIGRATION_42_43 = object : Migration(42, 43) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(CALENDAR_ROWS_SQL)
    }
}

/** Talon's chat and calendar records gone, the key kept. Shared statements. */
private val MIGRATION_46_47 = object : Migration(46, 47) {
    override fun migrate(db: SupportSQLiteDatabase) {
        ORRERY_HANDOFF_SQL.forEach { db.execSQL(it) }
    }
}

/** Talon's mail, brief and sending records gone, the key kept. Shared statements. */
private val MIGRATION_47_48 = object : Migration(47, 48) {
    override fun migrate(db: SupportSQLiteDatabase) {
        ORRERY_SHIP_WORK_SQL.forEach { db.execSQL(it) }
    }
}

/** The words search matches. Shared statement. */
private val MIGRATION_48_49 = object : Migration(48, 49) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(MESSAGE_SEARCH_TEXT_SQL)
    }
}

/** urb:// previews kept across starts. Shared statement. */
private val MIGRATION_49_50 = object : Migration(49, 50) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(URB_UNFURLS_SQL)
    }
}

/** An index on messages.status. Shared statement. */
private val MIGRATION_50_51 = object : Migration(50, 51) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(MESSAGE_STATUS_INDEX_SQL)
    }
}

/** Watchwords' tables dropped. Shared statements. */
private val MIGRATION_51_52 = object : Migration(51, 52) {
    override fun migrate(db: SupportSQLiteDatabase) {
        WATCHWORDS_DROP_SQL.forEach(db::execSQL)
    }
}

private val MIGRATION_52_53 = object : Migration(52, 53) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(ASSISTANT_LOG_SQL)
    }
}

/** Followed threads. Shared statement. */
private val MIGRATION_53_54 = object : Migration(53, 54) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(FOLLOWED_THREADS_SQL)
    }
}

/** Orrery's last answer kept. Shared statement. */
private val MIGRATION_54_55 = object : Migration(54, 55) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(ORRERY_CACHE_SQL)
    }
}

private val MIGRATION_55_56 = object : Migration(55, 56) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(NOTICE_SQL)
    }
}

/** The settings outbox and the marks. Shared statements. */
private val MIGRATION_56_57 = object : Migration(56, 57) {
    override fun migrate(db: SupportSQLiteDatabase) {
        SYNC_STATE_SQL.forEach { db.execSQL(it) }
    }
}

/** A loop's ask-before-sharing switch, and the calls it holds. Shared statements. */
private val MIGRATION_57_58 = object : Migration(57, 58) {
    override fun migrate(db: SupportSQLiteDatabase) {
        LOOP_HOLD_SQL.forEach { db.execSQL(it) }
    }
}

private val MIGRATION_58_59 = object : Migration(58, 59) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(LATTICE_KEYS_SQL)
    }
}

private val MIGRATION_59_60 = object : Migration(59, 60) {
    override fun migrate(db: SupportSQLiteDatabase) {
        STICKERS_AND_UPLOAD_CACHE_SQL.forEach { db.execSQL(it) }
    }
}

private val MIGRATION_60_61 = object : Migration(60, 61) {
    private fun SupportSQLiteDatabase.hasColumn(table: String, column: String): Boolean =
        query("PRAGMA table_info(`$table`)").use { c ->
            while (c.moveToNext()) {
                if (c.getString(1) == column) return true
            }
            false
        }

    override fun migrate(db: SupportSQLiteDatabase) {
        if (!db.hasColumn("assistant_history", "cardJson")) db.execSQL(ASSISTANT_CARDS_AND_MODEL_SQL[0])
        if (!db.hasColumn("assistant_conversation", "modelId")) db.execSQL(ASSISTANT_CARDS_AND_MODEL_SQL[1])
    }
}

private val MIGRATION_61_62 = object : Migration(61, 62) {
    override fun migrate(db: SupportSQLiteDatabase) {
        RAIL_DEFAULTS_MIGRATION_SQL.forEach { db.execSQL(it) }
    }
}

/** What the ship's Jael said about each comet. Shared statement. */
private val MIGRATION_45_46 = object : Migration(45, 46) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(COMET_DOMES_SQL)
    }
}

/** What this install has already told the ship. Shared statement. */
private val MIGRATION_44_45 = object : Migration(44, 45) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(ORRERY_SENT_SQL)
    }
}

private val MIGRATION_43_44 = object : Migration(43, 44) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(ORRERY_ACCOUNTS_SQL)
        db.execSQL(ORRERY_NOTICED_SQL)
        db.execSQL(ORRERY_CHANNELS_SQL)
    }
}

private val MIGRATION_26_27 = object : Migration(26, 27) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS daily_digests (
                ship TEXT NOT NULL,
                dateLocal TEXT NOT NULL,
                generatedAtMs INTEGER NOT NULL,
                summaryText TEXT,
                itemsJson TEXT NOT NULL,
                weatherJson TEXT,
                PRIMARY KEY (ship, dateLocal)
            )
            """.trimIndent()
        )
    }
}
