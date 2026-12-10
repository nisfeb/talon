package io.nisfeb.talon.data

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import io.nisfeb.talon.ai.CardDay
import io.nisfeb.talon.ai.CardEvent
import io.nisfeb.talon.ai.DictationCard
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Verifies Room migration 60 → 61 adds `cardJson` to `assistant_history` and
 * `modelId` to `assistant_conversation` while preserving existing data, and
 * exercises the new rename / setModel / delete / deleteFrom DAO methods.
 */
class AssistantCardsAndModelMigrationTest {
    @Test
    fun `upgrade from 60 to 61 adds cardJson and modelId and keeps rows`() = runBlocking {
        val dir = createTempDirectory(prefix = "talon-assistant-60-61-").toFile()
        try {
            val path = File(dir, "talon.db").absolutePath
            fun open() = Room.databaseBuilder<AppDatabase>(name = path)
                .setDriver(BundledSQLiteDriver())
                .addMigrations(*SHARED_MIGRATIONS)
                .build()

            val convId = open().run {
                val cid = assistantConversations().insert(
                    AssistantConversationEntity(
                        gid = "c1", title = "Original", createdAt = 1_000, updatedAt = 1_000,
                        centroid = ByteArray(0), dim = 0, turnCount = 1, modelId = "anthropic/claude-opus-4",
                    ),
                )
                assistantHistory().insert(
                    AssistantHistoryEntity(
                        gid = "h1", mode = "Assistant", question = "what is on?", answer = "Standup.",
                        createdAt = 1_000, conversationId = cid, convGid = "c1",
                    ),
                )
                close()
                cid
            }

            // Simulate a v60 install before cardJson and modelId existed.
            BundledSQLiteDriver().open(path).apply {
                execSQL("ALTER TABLE assistant_history DROP COLUMN cardJson")
                execSQL("ALTER TABLE assistant_conversation DROP COLUMN modelId")
                execSQL("PRAGMA user_version = 60")
                close()
            }

            open().apply {
                val conv = assistantConversations().get(convId)!!
                assertEquals("Original", conv.title)
                assertEquals("", conv.modelId)

                val turn = assistantHistory().getByGid("h1")!!
                assertEquals("", turn.cardJson)

                // Exercise new DAO methods & cardJson persistence.
                assistantConversations().rename(convId, "Renamed topic", 2_000)
                assistantConversations().setModel(convId, "anthropic/claude-sonnet-4-5")
                val updated = assistantConversations().get(convId)!!
                assertEquals("Renamed topic", updated.title)
                assertEquals("anthropic/claude-sonnet-4-5", updated.modelId)

                val card = DictationCard(days = listOf(CardDay("Today", listOf(CardEvent("10:00", "Sync", "", null, false, false)))))
                assistantHistory().insert(
                    AssistantHistoryEntity(
                        gid = "h2", mode = "Assistant", question = "next?", answer = "Sync.",
                        createdAt = 2_000, conversationId = convId, convGid = "c1", cardJson = card.toJson(),
                    ),
                )
                assertEquals(card, DictationCard.fromJson(assistantHistory().getByGid("h2")!!.cardJson))

                assistantHistory().deleteFrom(convId, 2_000)
                assertNull(assistantHistory().getByGid("h2"))
                assertEquals(1, assistantHistory().countForConversation(convId))

                assistantConversations().delete(convId)
                assertNull(assistantConversations().get(convId))
                close()
            }
            Unit
        } finally {
            dir.deleteRecursively()
        }
    }
}
