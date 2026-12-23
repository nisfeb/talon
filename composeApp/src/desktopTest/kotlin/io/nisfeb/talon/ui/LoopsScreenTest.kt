package io.nisfeb.talon.ui

import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.nisfeb.talon.ai.LoopScheduler
import io.nisfeb.talon.data.AppDatabase
import io.nisfeb.talon.data.LoopEntity
import io.nisfeb.talon.ui.screens.LoopsScreen
import io.nisfeb.talon.ui.theme.TalonTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Loops, as their screen keeps them: made with a name, a prompt and a
 * schedule, switched on and off, run on demand and deleted, and every
 * change handed to the scheduler.
 */
@OptIn(ExperimentalTestApi::class)
class LoopsScreenTest {
    private var rescheduled = 0
    private val ran = mutableListOf<Long>()
    private val allowed = mutableListOf<Long>()
    private val scheduler = object : LoopScheduler {
        override fun reschedule() { rescheduled++ }
    }

    private fun loops(
        seed: suspend AppDatabase.() -> Unit = {},
        settingsSync: io.nisfeb.talon.urbit.SettingsSync? = null,
        block: ComposeUiTest.(AppDatabase) -> Unit,
    ) {
        val tmp = createTempDirectory(prefix = "talon-loops-").toFile()
        val db = Room.databaseBuilder<AppDatabase>(File(tmp, "t.db").absolutePath)
            .setDriver(BundledSQLiteDriver()).fallbackToDestructiveMigration(dropAllTables = true).build()
        runBlocking { db.seed() }
        try {
            runComposeUiTest {
                setContent {
                    TalonTheme(darkTheme = false) {
                        LoopsScreen(db = db, scheduler = scheduler, onRunNow = { ran += it }, onBack = {}, onAllowHeld = { allowed += it }, settingsSync = settingsSync)
                    }
                }
                waitForIdle()
                block(db)
            }
        } finally {
            io.nisfeb.talon.urbit.closeAfter(db)
            tmp.deleteRecursively()
        }
    }

    private fun ComposeUiTest.shows(text: String) =
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }

    private fun ComposeUiTest.tap(text: String) {
        shows(text)
        val node = onAllNodesWithText(text)[0]
        runCatching { node.performScrollTo() }
        node.performClick()
        waitForIdle()
    }

    private val digest = LoopEntity(name = "Morning digest", prompt = "summarise overnight", intervalMinutes = 60,
        createdAt = 1, updatedAt = 1)

    @Test
    fun `a loop is made from its name, prompt and schedule, and handed to the scheduler`() = loops { db ->
        tap("Add a loop")
        shows("New loop")
        onNode(hasSetTextAction() and hasText("Name")).performTextInput("Evening check")
        onNode(hasSetTextAction() and hasText("Prompt", substring = true)).performTextInput("any mentions today?")
        tap("Save")
        waitUntil(timeoutMillis = 5_000) { runBlocking { db.loops().enabled() }.isNotEmpty() }
        val loop = runBlocking { db.loops().enabled() }.single()
        assertEquals("Evening check" to "any mentions today?", loop.name to loop.prompt)
        assertTrue(!loop.writesAuthorized, "a new loop only reads until trusted")
        waitUntil(timeoutMillis = 5_000) { rescheduled > 0 }
    }

    /** A ship slow to take a loop's push, until [takes] completes. */
    private class SlowSync(val takes: kotlinx.coroutines.CompletableDeferred<Unit>) : io.nisfeb.talon.urbit.SettingsSync {
        val pushed = java.util.concurrent.CopyOnWriteArrayList<String>()
        override fun attach(channel: io.nisfeb.talon.urbit.UrbitChannel) = Unit
        override suspend fun bootstrap() = Unit
        override suspend fun applySettingsEvent(payload: kotlinx.serialization.json.JsonObject) = Unit
        override suspend fun pushLoop(loop: LoopEntity) { pushed += loop.gid; takes.await() }
    }

    // The loop had its id only once the ship took the push: Save tapped
    // again on a slow ship made a second loop, synced to every device.
    @Test
    fun `a loop saved twice on a slow ship is made once`() {
        val sync = SlowSync(kotlinx.coroutines.CompletableDeferred())
        loops(settingsSync = sync) { db ->
            tap("Add a loop")
            shows("New loop")
            onNode(hasSetTextAction() and hasText("Name")).performTextInput("Evening check")
            onNode(hasSetTextAction() and hasText("Prompt", substring = true)).performTextInput("any mentions today?")
            tap("Save")
            waitUntil(timeoutMillis = 5_000) { sync.pushed.isNotEmpty() }
            // Still on its way: a second tap.
            onAllNodesWithText("Save")[0].performClick()
            waitForIdle()
            sync.takes.complete(Unit)
            // The save, and any second one, done.
            waitUntil(timeoutMillis = 5_000) { rescheduled > 0 }
            Thread.sleep(500)
            waitForIdle()
            assertEquals(1, runBlocking { db.loops().enabled() }.size, "two loops for one Save")
            assertEquals(1, sync.pushed.size)
        }
    }

    @Test
    fun `a loop is switched off from the list`() = loops(seed = { loops().upsert(digest) }) { db ->
        shows("Morning digest")
        onAllNodes(isToggleable())[0].performClick()
        waitUntil(timeoutMillis = 5_000) { runBlocking { db.loops().enabled() }.isEmpty() }
        waitUntil(timeoutMillis = 5_000) { rescheduled > 0 } // the scheduler hears of it after the write
    }

    @Test
    fun `a loop runs on demand and is deleted only once confirmed`() = loops(seed = { loops().upsert(digest) }) { db ->
        tap("Morning digest")
        tap("Run now")
        assertEquals(1, ran.size)
        tap("Delete")
        shows("Delete 'Morning digest'?")
        tap("Cancel")
        assertEquals(1, runBlocking { db.loops().enabled() }.size, "cancelled")
        tap("Delete")
        onAllNodesWithText("Delete")[1].performClick() // the dialog's own Delete
        waitUntil(timeoutMillis = 5_000) { runBlocking { db.loops().enabled() }.isEmpty() }
    }

    // ─── asking before sharing calendars (B2-6) ───────────────────

    private fun ComposeUiTest.gone(text: String) = onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isEmpty()

    @Test
    fun `the ask switch shows only while the loop may write and is off by default`() = loops { db ->
        tap("Add a loop")
        onNode(hasSetTextAction() and hasText("Name")).performTextInput("Shares")
        onNode(hasSetTextAction() and hasText("Prompt", substring = true)).performTextInput("share the garden")
        assertTrue(gone("Ask before sharing calendars"), "a read-only loop has nothing to ask")
        onAllNodes(isToggleable())[0].performClick() // let it act on the ship
        shows("Ask before sharing calendars")
        tap("Save")
        waitUntil(timeoutMillis = 5_000) { runBlocking { db.loops().enabled() }.isNotEmpty() }
        val loop = runBlocking { db.loops().enabled() }.single()
        assertEquals(true to false, loop.writesAuthorized to loop.askBeforeSharing)
    }

    @Test
    fun `the ask switch turned on is kept and said on the loop`() = loops(seed = { loops().upsert(digest.copy(writesAuthorized = true)) }) { db ->
        tap("Morning digest")
        assertTrue(gone("Asks before sharing calendars"))
        tap("Edit")
        shows("Ask before sharing calendars")
        onAllNodes(isToggleable())[1].performClick()
        tap("Save")
        waitUntil(timeoutMillis = 5_000) { runBlocking { db.loops().enabled() }.single().askBeforeSharing }
        shows("Asks before sharing calendars")
        // Writes off again: the switch goes with them, and is kept for when they return.
        tap("Edit")
        onAllNodes(isToggleable())[0].performClick()
        waitUntil(timeoutMillis = 5_000) { gone("Ask before sharing calendars") }
    }

    @Test
    fun `a read-only loop says two short lines and offers How this works`() = loops(seed = { loops().upsert(digest) }) { _ ->
        tap("Morning digest")
        shows("Read-only on this device")
        shows("It can read your chats but cannot send or change anything.")
        shows("How this works")
        shows("Authorize writes on this device")
        assertTrue(gone("The write grant is per-device"), "the long sentence is behind the link")
    }

    @Test
    fun `How this works shows the full explanation, and closing it leaves the loop alone`() = loops(seed = { loops().upsert(digest) }) { db ->
        tap("Morning digest")
        tap("How this works")
        shows("The write grant is per-device and doesn't sync")
        shows("acts unattended, with no confirmation")
        tap("Close")
        waitUntil(timeoutMillis = 5_000) { gone("The write grant is per-device") }
        assertTrue(!runBlocking { db.loops().enabled() }.single().writesAuthorized)
        assertEquals(0, rescheduled)
    }

    @Test
    fun `Authorize writes on this device turns writes on once and keeps a run stamped meanwhile`() = loops(seed = { loops().upsert(digest) }) { db ->
        tap("Morning digest")
        shows("Authorize writes on this device")
        // A run stamped between opening the loop and the tap must survive it.
        val id = runBlocking { db.loops().enabled() }.single().id
        runBlocking { db.loops().markRan(id, 777) }
        tap("Authorize writes on this device")
        waitUntil(timeoutMillis = 5_000) { runBlocking { db.loops().get(id) }?.writesAuthorized == true }
        assertEquals(777L, runBlocking { db.loops().get(id) }!!.lastRunAt, "a partial update, not a whole-row upsert")
        assertEquals(1, rescheduled)
        shows("Authorized to act on your Groundwire node")
        assertTrue(gone("How this works"))
    }

    @Test
    fun `a held call is offered with Allow and Don't and an expired one is not`() {
        val now = io.nisfeb.talon.util.nowMs()
        fun hold(loopId: Long, what: String, at: Long = now) = io.nisfeb.talon.data.LoopHoldEntity(loopId = loopId, tool = "share_calendar", args = "{}", what = what, heldAt = at)
        loops(seed = {
            val id = loops().upsert(digest)
            loopHolds().insert(hold(id, "Morning digest wants to share Garden with ~nec, edit on."))
            loopHolds().insert(hold(id, "Morning digest wants to share Old with ~nec, edit off.", at = now - io.nisfeb.talon.ai.LoopRunner.HOLD_MS - 1))
            loopHolds().insert(hold(id + 99, "Gone wants to share Work with ~bus, edit off."))
            loopHolds().insert(hold(id, "Morning digest wants to accept the calendar offer ~nec/work."))
        }) { db ->
            shows("wants to share Garden")
            assertTrue(gone("Old with ~nec"), "expired: it does nothing, so it is not offered")
            assertTrue(gone("Gone wants"), "its loop is gone")
            // Allow hands that one call to the host, and only that one.
            onAllNodesWithText("Allow")[0].performClick()
            waitForIdle()
            assertEquals(listOf(1L), allowed)
            // Don't drops the other and does nothing else.
            onAllNodesWithText("Don't")[1].performClick()
            waitUntil(timeoutMillis = 5_000) { gone("accept the calendar offer") }
            assertEquals(listOf(1L), allowed)
            assertEquals(listOf(1L, 2L, 3L), runBlocking { db.loopHolds().stream(0).first() }.map { it.id }.sorted(), "Allow left to the host; only the one refused is gone")
        }
    }
}
