package io.nisfeb.talon.urbit

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.nisfeb.talon.data.AppDatabase
import io.nisfeb.talon.data.BookmarkEntity
import io.nisfeb.talon.data.BookmarkFolderEntity
import io.nisfeb.talon.data.BookmarkFolderMemberEntity
import io.nisfeb.talon.data.FolderEntity
import io.nisfeb.talon.data.FolderMemberEntity
import io.nisfeb.talon.data.GroupOrderEntity
import io.nisfeb.talon.data.NotifyLevel
import io.nisfeb.talon.data.notifyLevelOf
import io.nisfeb.talon.data.NotifyPreferenceEntity
import io.nisfeb.talon.data.RailItemPrefEntity
import io.nisfeb.talon.ui.InMemoryUiSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * %settings as a device meets it at startup and after: a ship with
 * nothing takes this device's settings; a ship with some gives them
 * here and is filled in where it lacks; live facts land; folder edits
 * go up; a preference from the ship is not sent back as if new.
 */
class SettingsSyncBootstrapTest {
    private fun newDb(): AppDatabase = createTempDirectory(prefix = "talon-sync-").toFile().let { dir ->
        Room.databaseBuilder<AppDatabase>(File(dir, "t.db").absolutePath)
            .setDriver(BundledSQLiteDriver()).fallbackToDestructiveMigration(dropAllTables = true).build()
    }
    private val db: AppDatabase = newDb()
    private val ship = FakeShip("~zod")
    private val sync = SettingsSyncImpl(db = db, aiSettings = FakeAiSettings()).apply { attach(ship.channel) }

    @AfterTest
    fun close() = io.nisfeb.talon.urbit.closeAfter(db)

    private fun live(body: suspend CoroutineScope.() -> Unit) = runBlocking<Unit> {
        val events = ship.channel.events().launchIn(this)
        try { body() } finally { events.cancel() }
    }

    private fun sent() = ship.pokesTo("settings").map { it.json.toString() }

    /** A settings event as the ship sends it, applied here. */
    private suspend fun fact(json: String) = sync.applySettingsEvent(Json.parseToJsonElement(json).jsonObject)

    private suspend fun folders() = db.folders().streamFolders().first().map { it.name }

    private suspend fun settled(what: suspend () -> Boolean) = withTimeout(10_000) { while (!what()) delay(50) }

    @Test
    fun `a ship with no settings yet is given this device's`() = live {
        db.folders().upsert(FolderEntity(id = 1, name = "Work", sortOrder = 0))
        db.notifyPrefs().upsert(NotifyPreferenceEntity("~bus", NotifyLevel.NONE))
        ship.scries["settings/desk/talon"] = """{"desk":{}}"""
        sync.bootstrap()
        assertTrue(sent().any { "put-bucket" in it && "\"bucket-key\":\"folders\"" in it && "Work" in it }, sent().toString())
        assertTrue(sent().any { "\"bucket-key\":\"notify-prefs\"" in it && "~bus" in it })
        assertEquals(listOf("Work"), folders(), "nothing taken away here")
    }

    @Test
    fun `a ship's settings land here, and a bucket it lacks is filled from here`() = live {
        db.folders().upsert(FolderEntity(id = 1, name = "Work", sortOrder = 0))
        db.notifyPrefs().upsert(NotifyPreferenceEntity("~bus", NotifyLevel.NONE))
        ship.scries["settings/desk/talon"] = """{"desk":{
            "folders":{"5":"{\"name\":\"From the ship\",\"sortOrder\":0}"},
            "group-orders":{"~bus/garden":"{\"ordinal\":3}"}}}"""
        sync.bootstrap()
        assertEquals(listOf("From the ship"), folders(), "the ship's folders replace these")
        assertEquals(listOf("~bus/garden"), db.groupOrders().stream().first().map { it.flag })
        // What the ship lacks is kept here and sent up: it used to be
        // applied as empty first, erasing it before the seed read it.
        assertEquals(NotifyLevel.NONE, db.notifyPrefs().levelFor("~bus"))
        assertTrue(sent().any { "\"bucket-key\":\"notify-prefs\"" in it && "~bus" in it }, "the ship had none: this device's go up")
        assertTrue(sent().none { "put-bucket" in it && "\"bucket-key\":\"folders\"" in it }, "the ship's folders are not overwritten")
    }

    @Test
    fun `what one device seeds, another takes back whole`() = live {
        db.groupOrders().insertAll(listOf(GroupOrderEntity("~bus/garden", 2)))
        db.folders().insertFolders(listOf(FolderEntity(id = 3, name = "Work", sortOrder = 1)))
        db.folders().insertMembers(listOf(FolderMemberEntity(3, "~bus/garden", ordinal = 4, kind = FolderMemberEntity.KIND_GROUP)))
        db.notifyPrefs().upsert(NotifyPreferenceEntity("~bus", NotifyLevel.NONE))
        db.railItemPrefs().insertAll(listOf(RailItemPrefEntity("Calendar", visible = false)))
        db.bookmarks().insertAll(listOf(BookmarkEntity("chat/~bus/garden", "170.1", 1_700_000_000_000)))
        db.bookmarkFolders().insertFolders(listOf(BookmarkFolderEntity(id = 9, name = "Recipes", sortOrder = 2)))
        db.bookmarkFolders().insertMembers(listOf(BookmarkFolderMemberEntity(9, "chat/~bus/garden", "170.1", ordinal = 1)))
        ship.scries["settings/desk/talon"] = """{"desk":{}}"""
        sync.bootstrap()
        // The ship keeps what it was sent; another device reads it back.
        val desk = buildJsonObject {
            ship.pokesTo("settings").mapNotNull { it.json.jsonObject["put-bucket"]?.jsonObject }
                .forEach { put(it["bucket-key"]!!.jsonPrimitive.content, it["bucket"]!!) }
        }
        val otherDb = newDb()
        val other = FakeShip("~zod").apply { scries["settings/desk/talon"] = """{"desk":$desk}""" }
        val events = other.channel.events().launchIn(this)
        try {
            SettingsSyncImpl(db = otherDb, aiSettings = FakeAiSettings()).apply { attach(other.channel) }.bootstrap()
            assertEquals(db.groupOrders().stream().first(), otherDb.groupOrders().stream().first())
            assertEquals(db.folders().streamFolders().first(), otherDb.folders().streamFolders().first())
            assertEquals(db.folders().streamMembers().first(), otherDb.folders().streamMembers().first())
            assertEquals(NotifyLevel.NONE, otherDb.notifyPrefs().levelFor("~bus"))
            assertEquals(db.railItemPrefs().streamAll().first(), otherDb.railItemPrefs().streamAll().first())
            assertEquals(db.bookmarks().streamAll().first(), otherDb.bookmarks().streamAll().first())
            assertEquals(db.bookmarkFolders().streamFolders().first(), otherDb.bookmarkFolders().streamFolders().first())
            assertEquals(db.bookmarkFolders().streamMembers().first(), otherDb.bookmarkFolders().streamMembers().first())
        } finally {
            events.cancel()
            otherDb.close()
        }
    }

    @Test
    fun `without the settings app nothing is sent or changed`() = live {
        db.folders().upsert(FolderEntity(id = 1, name = "Work", sortOrder = 0))
        sync.bootstrap()
        assertTrue(sent().isEmpty())
        assertEquals(listOf("Work"), folders())
    }

    @Test
    fun `live facts put, remove and replace, for this desk only`() = live {
        fact("""{"put-entry":{"desk":"talon","bucket-key":"notify-prefs","entry-key":"~nec","value":"{\"level\":\"all\"}"}}""")
        assertEquals(NotifyLevel.ALL, db.notifyPrefs().levelFor("~nec"))
        fact("""{"put-entry":{"desk":"landscape","bucket-key":"notify-prefs","entry-key":"~wes","value":"{\"level\":\"all\"}"}}""")
        assertEquals(null, db.notifyPrefs().levelFor("~wes"), "another desk's settings are not ours")
        fact("""{"del-entry":{"desk":"talon","bucket-key":"notify-prefs","entry-key":"~nec"}}""")
        assertEquals(null, db.notifyPrefs().levelFor("~nec"))
        fact("""{"put-bucket":{"desk":"talon","bucket-key":"folders","bucket":{"7":"{\"name\":\"Replaced\",\"sortOrder\":0}"}}}""")
        assertEquals(listOf("Replaced"), folders())
    }

    // A group's level set on another device lands here, and a channel set
    // back to the group's there loses its own here: what this device then
    // applies to the channel is the group's (sneagan, 2026-10-07).
    @Test
    fun `a group level and a channel cleared to it arrive from another device`() = live {
        db.groups().upsertChannelGroups(listOf(io.nisfeb.talon.data.ChannelGroupEntity("chat/~bus/general", "~bus/crew")))
        fact("""{"put-entry":{"desk":"talon","bucket-key":"notify-prefs","entry-key":"chat/~bus/general","value":"{\"level\":\"all\"}"}}""")
        fact("""{"put-entry":{"desk":"talon","bucket-key":"notify-prefs","entry-key":"group/~bus/crew","value":"{\"level\":\"none\"}"}}""")
        assertEquals(NotifyLevel.ALL, db.notifyLevelOf("chat/~bus/general"), "its own wins")
        fact("""{"del-entry":{"desk":"talon","bucket-key":"notify-prefs","entry-key":"chat/~bus/general"}}""")
        assertEquals(NotifyLevel.NONE, db.notifyLevelOf("chat/~bus/general"), "then the group's")
    }

    @Test
    fun `folders made, renamed, filled and emptied here reach the ship`() = live {
        val id = sync.createFolder("Work", 0)
        sync.renameFolder(id, "Play")
        sync.addGroupToFolder(id, "~bus/garden")
        sync.removeFolderMember(id, "~bus/garden")
        assertEquals(listOf("Play"), folders())
        val folderPokes = sent()
        assertTrue(folderPokes.any { "put-entry" in it && "\"entry-key\":\"$id\"" in it && "Play" in it }, folderPokes.toString())
        assertTrue(folderPokes.any { "put-entry" in it && "\"entry-key\":\"$id:~bus/garden\"" in it })
        // Then the list it emptied is marked so (review M16), last.
        assertTrue(folderPokes.dropLast(1).last().let { "del-entry" in it && "$id:~bus/garden" in it }, folderPokes.toString())
        assertTrue(folderPokes.last().let { "\"bucket-key\":\"folder-members\"" in it && "\"entry-key\":\"emptied\"" in it })
    }

    @Test
    fun `a folder deleted here takes its members off the ship`() = live {
        val id = sync.createFolder("Work", 0)
        sync.addFolderMember(id, "~bus")
        sync.addGroupToFolder(id, "~nec/garden")
        val marks = sync.createBookmarkFolder("Recipes", 0)
        sync.addBookmarkToFolder(marks, "chat/~bus/garden", "170.1")
        sync.deleteFolder(id)
        sync.deleteBookmarkFolder(marks)
        val dels = sent().filter { "del-entry" in it }
        // Left there, the next folder a new device made under this id got them.
        for (key in listOf("$id:~bus", "$id:~nec/garden", "$marks|chat/~bus/garden|170.1")) {
            assertTrue(dels.any { "\"entry-key\":\"$key\"" in it }, "$key in $dels")
        }
    }

    @Test
    fun `members the ship holds for a folder it no longer has are dropped, here and there`() = live {
        ship.scries["settings/desk/talon"] = """{"desk":{
            "folders":{"1":"{\"name\":\"Work\",\"sortOrder\":0}"},
            "folder-members":{"1:~bus":"{\"ordinal\":0}","3:~nec":"{\"ordinal\":0}"},
            "bookmark-folders":{"9":"{\"name\":\"Recipes\",\"sortOrder\":0}"},
            "bookmark-folder-members":{"9|chat/x|1":"{\"ordinal\":0}","4|chat/x|2":"{\"ordinal\":0}"}}}"""
        sync.bootstrap()
        assertEquals(listOf(1L to "~bus"), db.folders().streamMembers().first().map { it.folderId to it.whom })
        assertEquals(listOf(9L), db.bookmarkFolders().streamMembers().first().map { it.folderId })
        val dels = sent().filter { "del-entry" in it }
        assertTrue(dels.any { "\"entry-key\":\"3:~nec\"" in it } && dels.any { "\"entry-key\":\"4|chat/x|2\"" in it }, dels.toString())
        assertTrue(dels.none { "1:~bus" in it || "9|chat/x|1" in it }, "a member of a folder that stands stays")
    }

    @Test
    fun `a drag reorders here at once, and goes up when it ends`() = live {
        db.groupOrders().insertAll(listOf(GroupOrderEntity("~bus/a", 0), GroupOrderEntity("~bus/b", 1)))
        sync.reorderGroupOrdersLocal(listOf("~bus/b", "~bus/a"))
        val id = sync.createFolder("Work", 0)
        sync.addFolderMember(id, "~bus")
        sync.addGroupToFolder(id, "~nec/garden")
        sync.reorderFolderMembersLocal(id, listOf("~nec/garden", "~bus"))
        val before = sent().size
        assertEquals(listOf("~bus/b", "~bus/a"), db.groupOrders().stream().first().sortedBy { it.ordinal }.map { it.flag })
        sync.pushGroupOrders()
        sync.pushFolderMembersOrder(id)
        val up = sent().drop(before)
        assertTrue(up.any { "\"bucket-key\":\"group-orders\"" in it && "~bus/b\":\"{\\\"ordinal\\\":0}" in it }, up.toString())
        assertTrue(up.any { "\"entry-key\":\"$id:~nec/garden\"" in it && "\\\"ordinal\\\":0" in it && "group" in it }, up.toString())
    }

    @Test
    fun `a preference from the ship applies here and is not sent back, a change here goes up`() = live {
        val ui = InMemoryUiSettings()
        // Its watchers run for as long as the scope does: one of their own.
        val watchers = CoroutineScope(SupervisorJob())
        try {
        sync.attachUiSettings(ui, watchers)
        fact("""{"put-entry":{"desk":"talon","bucket-key":"ui-prefs","entry-key":"power-features","value":"{\"enabled\":true}"}}""")
        settled { ui.powerFeaturesEnabled.value }
        delay(300)
        assertTrue(sent().none { "power-features" in it }, "the ship's own value is not echoed")
        ui.setSmartSearchPreferred(!ui.smartSearchPreferred.value)
        settled { sent().any { "smart-search-preferred" in it } }
        } finally {
            watchers.cancel()
        }
    }

    @Test
    fun `addGroupToFolder upgrades an existing KIND_WHOM row and live put-entry updates ordinal`() = live {
        val id = sync.createFolder("Talon", 0)
        val flag = "~darduc-mitfen/v12s6q7e"
        // Simulate a stale local row with wrong kind.
        db.folders().addMemberRaw(id, flag, 0, io.nisfeb.talon.data.FolderMemberEntity.KIND_WHOM)
        sync.addGroupToFolder(id, flag)
        val upgraded = db.folders().streamMembers().first().single { it.folderId == id && it.whom == flag }
        assertEquals(io.nisfeb.talon.data.FolderMemberEntity.KIND_GROUP, upgraded.kind)

        // Live put-entry from another device updates ordinal rather than being ignored.
        fact("""{"put-entry":{"desk":"talon","bucket-key":"folder-members","entry-key":"$id:$flag","value":"{\"ordinal\":5,\"kind\":\"group\"}"}}""")
        val reordered = db.folders().streamMembers().first().single { it.folderId == id && it.whom == flag }
        assertEquals(5, reordered.ordinal)
        assertEquals(io.nisfeb.talon.data.FolderMemberEntity.KIND_GROUP, reordered.kind)
    }

    @Test
    fun `createFolderWithMember persists the group member and both outbox rows before the folder poke completes`() = live {
        val flag = "~darduc-mitfen/v12s6q7e"
        ship.holdPoke = 600L
        val job = launch(Dispatchers.IO) {
            sync.createFolderWithMember("Talon", 0, flag, FolderMemberEntity.KIND_GROUP)
        }
        try {
            // Both Room rows AND both outbox rows must land right away while the first poke is still held.
            settled {
                val fs = db.folders().streamFolders().first()
                val ms = db.folders().streamMembers().first()
                val outbox = db.settingsOutbox().all()
                fs.any { it.name == "Talon" } &&
                    ms.any { it.whom == flag && it.kind == FolderMemberEntity.KIND_GROUP } &&
                    outbox.any { it.slot.startsWith("folders/") } &&
                    outbox.any { it.slot.startsWith("folder-members/") && flag in it.slot }
            }
            assertTrue(job.isActive, "both rows and outbox entries landed before the held folder poke finished")
            job.join()
            val pokes = sent()
            assertTrue(pokes.any { "\"bucket-key\":\"folders\"" in it && "Talon" in it }, pokes.toString())
            assertTrue(pokes.any { "\"bucket-key\":\"folder-members\"" in it && flag in it && "group" in it }, pokes.toString())
        } finally {
            job.cancel()
        }
    }

    @Test
    fun `killing during createFolderWithMember preserves the group across bootstrap against a populated ship`() = live {
        val flag = "~darduc-mitfen/v12s6q7e"
        ship.holdPoke = 2_000L
        val job = launch(Dispatchers.IO) {
            sync.createFolderWithMember("Talon", 0, flag, FolderMemberEntity.KIND_GROUP)
        }
        settled {
            db.settingsOutbox().all().let { rows ->
                rows.any { it.slot.startsWith("folders/") } &&
                    rows.any { it.slot.startsWith("folder-members/") && flag in it.slot }
            }
        }
        // Simulate process death / ship switch while the folder poke is still held.
        job.cancel()
        val restartShip = FakeShip("~zod").apply {
            // Ship already holds another folder + member (so ship-wins bootstrap replaces local tables).
            scries["settings/desk/talon"] = """{"desk":{
                "folders":{"1":"{\"name\":\"Existing\",\"sortOrder\":0}"},
                "folder-members":{"1:~bus":"{\"ordinal\":0,\"kind\":\"whom\"}"}}}"""
        }
        val restartEvents = restartShip.channel.events().launchIn(this)
        try {
            val restarted = SettingsSyncImpl(db = db, aiSettings = FakeAiSettings()).apply { attach(restartShip.channel) }
            restarted.bootstrap()
            assertTrue(db.folders().streamFolders().first().any { it.name == "Talon" })
            assertTrue(db.folders().streamMembers().first().any { it.whom == flag && it.kind == FolderMemberEntity.KIND_GROUP })
            val flushed = restartShip.pokesTo("settings").map { it.json.toString() }
            assertTrue(flushed.any { "\"bucket-key\":\"folders\"" in it && "Talon" in it }, flushed.toString())
            assertTrue(flushed.any { "\"bucket-key\":\"folder-members\"" in it && flag in it }, flushed.toString())
        } finally {
            restartEvents.cancel()
        }
    }

    @Test
    fun `unticking a group during createFolderWithMember's held poke does not re-add it`() = live {
        val flag = "~darduc-mitfen/v12s6q7e"
        ship.holdPoke = 500L
        val createJob = launch(Dispatchers.IO) {
            sync.createFolderWithMember("Talon", 0, flag, FolderMemberEntity.KIND_GROUP)
        }
        settled {
            db.folders().streamMembers().first().any { it.whom == flag }
        }
        val folderId = db.folders().streamFolders().first().single { it.name == "Talon" }.id
        val removeJob = launch(Dispatchers.IO) {
            sync.removeGroupFromFolder(folderId, flag)
        }
        createJob.join()
        removeJob.join()
        assertTrue(db.folders().streamMembers().first().none { it.folderId == folderId && it.whom == flag })
        val memberPokes = sent().filter { "\"entry-key\":\"$folderId:$flag\"" in it }
        // Either the superseded put was skipped and only del went, or del went strictly after put.
        assertTrue(memberPokes.isNotEmpty() && "del-entry" in memberPokes.last(), memberPokes.toString())
    }

    @Test
    fun `unticking a group added during a held poke ends with its del on the ship`() = live {
        val flag = "~darduc-mitfen/v12s6q7e"
        val id = sync.createFolder("Talon", 0)
        ship.holdPoke = 500L
        val addJob = launch(Dispatchers.IO) { sync.addGroupToFolder(id, flag) }
        settled { db.folders().streamMembers().first().any { it.whom == flag } }
        val removeJob = launch(Dispatchers.IO) { sync.removeGroupFromFolder(id, flag) }
        addJob.join()
        removeJob.join()
        assertTrue(db.folders().streamMembers().first().none { it.folderId == id })
        val pokes = sent().filter { "\"entry-key\":\"$id:$flag\"" in it }
        assertTrue(pokes.isNotEmpty() && "del-entry" in pokes.last(), pokes.toString())
    }

    @Test
    fun `our own echoed folder-member pokes do not overwrite a second local drag, while peer reorders apply`() = live {
        val id = sync.createFolder("Talon", 0)
        val a = "~darduc-mitfen/v12s6q7e"
        val b = "~bus/garden"
        sync.addGroupToFolder(id, a)
        sync.addGroupToFolder(id, b)
        // Drag 1: move b ahead of a, push to ship.
        sync.reorderFolderMembersLocal(id, listOf(b, a))
        val beforeDrag1 = sent().size
        sync.pushFolderMembersOrder(id)
        val drag1Pokes = ship.pokesTo("settings").drop(beforeDrag1).map { it.json.jsonObject }
        assertEquals(2, drag1Pokes.size)

        // Drag 2 starts locally BEFORE drag 1's echoes arrive back from the ship.
        sync.reorderFolderMembersLocal(id, listOf(a, b))
        // Now the ship echoes drag 1's pokes back as live facts.
        drag1Pokes.forEach { sync.applySettingsEvent(it) }
        val afterEcho = db.folders().streamMembers().first()
            .filter { it.folderId == id }
            .sortedBy { it.ordinal }
            .map { it.whom }
        assertEquals(listOf(a, b), afterEcho, "late echoes of drag 1 must not clobber drag 2")

        // A peer device's reorder (not echoed from us) still applies live.
        fact("""{"put-entry":{"desk":"talon","bucket-key":"folder-members","entry-key":"$id:$a","value":"{\"ordinal\":9,\"kind\":\"group\"}"}}""")
        val peerUpdated = db.folders().streamMembers().first().single { it.folderId == id && it.whom == a }
        assertEquals(9, peerUpdated.ordinal)
    }

    @Test
    fun `a refused folder-member poke clears the outbox without hanging`() = live {
        val flag = "~darduc-mitfen/v12s6q7e"
        ship.refuse = { "nacked" }
        val id = sync.createFolderWithMember("Talon", 0, flag, FolderMemberEntity.KIND_GROUP)
        assertTrue(db.folders().streamFolders().first().any { it.id == id })
        assertTrue(db.folders().streamMembers().first().any { it.folderId == id && it.whom == flag })
        assertEquals(emptyList(), db.settingsOutbox().all(), "nacked pokes are not retried forever")
    }

    @Test
    fun `createBookmarkFolderWithMember persists both rows and outbox entries before poke finishes`() = live {
        ship.holdPoke = 500L
        val job = launch(Dispatchers.IO) {
            sync.createBookmarkFolderWithMember("Saved", "chat/~bus/general", "170.1")
        }
        try {
            settled {
                val fs = db.bookmarkFolders().streamFolders().first()
                val ms = db.bookmarkFolders().streamMembers().first()
                val outbox = db.settingsOutbox().all()
                fs.any { it.name == "Saved" } &&
                    ms.any { it.whom == "chat/~bus/general" && it.postId == "170.1" } &&
                    outbox.any { it.slot.startsWith("bookmark-folders/") } &&
                    outbox.any { it.slot.startsWith("bookmark-folder-members/") }
            }
            assertTrue(job.isActive)
            job.join()
        } finally {
            job.cancel()
        }
        val id = db.bookmarkFolders().streamFolders().first().single { it.name == "Saved" }.id
        fact("""{"put-entry":{"desk":"talon","bucket-key":"bookmark-folder-members","entry-key":"$id|chat/~bus/general|170.1","value":"{\"ordinal\":4}"}}""")
        val updated = db.bookmarkFolders().streamMembers().first().single { it.folderId == id }
        assertEquals(4, updated.ordinal)
    }
}
