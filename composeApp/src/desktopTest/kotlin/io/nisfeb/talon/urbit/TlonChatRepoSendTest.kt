package io.nisfeb.talon.urbit

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.nisfeb.talon.data.AppDatabase
import io.nisfeb.talon.data.ChannelGroupEntity
import io.nisfeb.talon.data.GroupEntity
import io.nisfeb.talon.data.MessageEntity
import io.nisfeb.talon.data.ReactionEntity
import io.nisfeb.talon.data.ThreadUnreadEntity
import io.nisfeb.talon.data.UnreadEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What each action sends to the ship and what it shows before the ship
 * answers. Every poke here is acked by a [FakeShip] unless the test has
 * it refuse, which is how a refusal is shown to leave the right rows.
 */
class TlonChatRepoSendTest {
    private val db: AppDatabase = createTempDirectory(prefix = "talon-send-").toFile().let { dir ->
        Room.databaseBuilder<AppDatabase>(File(dir, "t.db").absolutePath)
            .setDriver(BundledSQLiteDriver()).fallbackToDestructiveMigration(dropAllTables = true).build()
    }
    private val ship = FakeShip("~zod")
    private val repo = TlonChatRepo(db).apply { attachForTest(ship.channel, "~zod") }

    private val nest = "chat/~bus/general"
    private val flag = "~bus/general"

    @AfterTest
    fun close() = closeAfter(db, repo)

    /** Runs [body] with the event stream open, so pokes get their acks. */
    private fun live(body: suspend CoroutineScope.() -> Unit) = runBlocking<Unit> {
        val events = ship.channel.events().launchIn(this)
        try { body() } finally { events.cancel() }
    }

    private fun JsonElement.at(vararg keys: String): JsonElement =
        keys.fold(this) { e, k -> e.jsonObject[k] ?: error("no $k in $e") }

    private fun refuse(app: String) { ship.refuse = { if (it.app == app) "nope" else null } }

    private suspend fun seedChannel() {
        db.groups().upsertGroups(listOf(GroupEntity(flag, "Bus", null)))
        db.groups().upsertChannelGroups(listOf(ChannelGroupEntity(nest, flag, title = "general")))
    }

    // ─── sending ──────────────────────────────────────────────────

    @Test
    fun `a channel post shows at once as sending and goes to the channel`() = live {
        val id = repo.send(nest, "hello channel")
        assertTrue(id.startsWith("local_"), "the ship mints the real id; ours is a stand-in")
        assertEquals("pending", db.messages().getOne(nest, id)?.status)
        val poke = ship.pokesTo("channels").single()
        assertEquals("channel-action-2", poke.mark)
        assertEquals(nest, poke.json.at("channel", "nest").jsonPrimitive.content)
        val essay = poke.json.at("channel", "action", "post", "add")
        assertEquals("~zod", essay.at("author").jsonPrimitive.content)
        assertTrue("hello channel" in essay.at("content").toString())
    }

    @Test
    fun `a DM goes to chat under our own id with no sending state`() = live {
        val id = repo.send("~bus", "hi")
        assertTrue(id.startsWith("~zod/"), id)
        assertNull(db.messages().getOne("~bus", id)?.status)
        val poke = ship.pokesTo("chat").single()
        assertEquals("chat-dm-action-2", poke.mark)
        assertEquals("~bus", poke.json.at("ship").jsonPrimitive.content)
        assertTrue("hi" in poke.json.at("diff", "delta", "add", "essay", "content").toString())
    }

    @Test
    fun `a message to a group DM goes to the club`() = live {
        repo.send("0v4.abcde", "all of you")
        val poke = ship.pokesTo("chat").single()
        assertEquals("chat-club-action-2", poke.mark)
        assertEquals("0v4.abcde", poke.json.at("id").jsonPrimitive.content)
    }

    @Test
    fun `a refused channel post is marked failed rather than left sending`() = live {
        refuse("channels")
        assertFailsWith<PokeNacked> { repo.send(nest, "no") }
        val row = db.messages().latestAnyFor(nest, 10).single()
        assertEquals("failed", row.status)
    }

    @Test
    fun `a refused DM is marked failed rather than looking sent`() = live {
        refuse("chat")
        assertFailsWith<PokeNacked> { repo.send("~bus", "no") }
        assertEquals("failed", db.messages().latestAnyFor("~bus", 10).single().status)
    }

    @Test
    fun `a refused channel reply is marked failed`() = live {
        refuse("channels")
        assertFailsWith<PokeNacked> { repo.reply(nest, "170141184506", "no") }
        val reply = db.messages().latestAnyFor(nest, 10).single()
        assertEquals("170141184506", reply.parentId)
        assertEquals("failed", reply.status)
    }

    @Test
    fun `a refused DM reply is marked failed, though its id is dotted on the wire`() = live {
        refuse("chat")
        assertFailsWith<PokeNacked> { repo.reply("~bus", "~bus/170141184506", "no") }
        assertEquals("failed", db.messages().latestAnyFor("~bus", 10).single().status)
    }

    // ─── groups ───────────────────────────────────────────────────

    @Test
    fun `leaving a group the ship confirms drops it and its channel unreads at once`() = live {
        seedChannel()
        db.unreads().upsert(UnreadEntity(nest, count = 4, notifyCount = 1, recencyMs = 100))
        db.threadUnreads().upsert(ThreadUnreadEntity(nest, "170141184506", count = 2, notifyCount = 1, recencyMs = 100))
        repo.leaveGroup(flag)
        assertEquals("group-leave", ship.pokesTo("groups").single().mark)
        assertNull(db.groups().getGroup(flag), "the leaver gets no delete fact, so it goes here")
        assertNull(db.groups().channelGroupFor(nest))
        assertNull(db.unreads().getOne(nest), "channel unread clears with the group")
        assertNull(db.threadUnreads().getOne(nest, "170141184506"), "thread unreads clear with the group")
    }

    @Test
    fun `leaving a group already absent on the ship cleans stale local rows`() = live {
        seedChannel()
        db.unreads().upsert(UnreadEntity(nest, count = 3, notifyCount = 0, recencyMs = 100))
        ship.refuse = { if (it.mark == "group-leave") "%go-abed-group-not-found" else null }
        repo.leaveGroup(flag)
        assertNull(db.groups().getGroup(flag))
        assertNull(db.groups().channelGroupFor(nest))
        assertNull(db.unreads().getOne(nest))
    }

    @Test
    fun `live group and channel delete events clear local channel unreads`() = live {
        seedChannel()
        db.groups().upsertChannelGroups(listOf(ChannelGroupEntity("diary/~bus/screeds", flag)))
        db.unreads().upsert(UnreadEntity(nest, count = 5, notifyCount = 1, recencyMs = 100))
        db.unreads().upsert(UnreadEntity("diary/~bus/screeds", count = 1, notifyCount = 0, recencyMs = 100))
        db.threadUnreads().upsert(ThreadUnreadEntity(nest, "170141184506", count = 1, notifyCount = 0, recencyMs = 100))

        repo.applyGroupEvent(Json.parseToJsonElement(
            """{"flag":"$flag","r-group":{"channel":{"nest":"diary/~bus/screeds","r-channel":{"del":null}}}}""",
        ).jsonObject)
        assertNull(db.groups().channelGroupFor("diary/~bus/screeds"))
        assertNull(db.unreads().getOne("diary/~bus/screeds"))
        assertNotNull(db.unreads().getOne(nest))

        repo.applyGroupEvent(Json.parseToJsonElement(
            """{"flag":"$flag","r-group":{"delete":null}}""",
        ).jsonObject)
        assertNull(db.groups().getGroup(flag))
        assertNull(db.unreads().getOne(nest))
        assertNull(db.threadUnreads().getOne(nest, "170141184506"))
    }

    @Test
    fun `groups bootstrap reconcile clears unreads of vanished channels and marks groups known`() = live {
        seedChannel()
        db.unreads().upsert(UnreadEntity(nest, count = 9, notifyCount = 1, recencyMs = 100))
        db.threadUnreads().upsert(ThreadUnreadEntity(nest, "170141184506", count = 1, notifyCount = 0, recencyMs = 100))
        assertEquals(false, repo.groupsKnown.value)
        ship.scries["groups/v3/groups"] = "{}"
        repo.bootstrapGroupsForTest()
        assertEquals(true, repo.groupsKnown.value)
        assertNull(db.groups().getGroup(flag))
        assertNull(db.unreads().getOne(nest))
        assertNull(db.threadUnreads().getOne(nest, "170141184506"))
    }

    @Test
    fun `a refused leave keeps the group, which is still ours`() = live {
        seedChannel()
        refuse("groups")
        assertFailsWith<PokeNacked> { repo.leaveGroup(flag) }
        assertNotNull(db.groups().getGroup(flag))
        assertNotNull(db.groups().channelGroupFor(nest))
    }

    // Silence was taken for a leave: the screen closed and the group stayed
    // in the list. It is said now, calmly, as the ship being slow (review
    // A5-19). A made channel is confirmed the same way. Real time: the
    // ack's 15 s wait, the two at once.
    @Test
    fun `a leave or a new channel the ship never confirms is not taken as done`() = live {
        seedChannel()
        ship.silent = { it.app == "groups" || it.app == "channels" }
        val leave = async { runCatching { repo.leaveGroup(flag) }.exceptionOrNull() }
        val made = async { runCatching { repo.createChannel(flag, "chat", "News") }.exceptionOrNull() }
        assertTrue(leave.await() is PokeUnacked, "${leave.await()}")
        assertTrue(made.await() is PokeUnacked, "${made.await()}")
        assertNotNull(db.groups().getGroup(flag), "still ours, as far as anyone knows")
        assertTrue(io.nisfeb.talon.util.problemOf("Couldn't leave the group", leave.await()!!).calm)
    }

    // Wire: a %channels create, as the ship took it before this change;
    // confirmed, and the group's channels read again after.
    @Test
    fun `a new channel is created on the ship and the groups are read again`() = live {
        ship.scries["groups/v3/groups"] = """{"$flag":{"meta":{"title":"Bus"},"channels":{}}}"""
        val made = repo.createChannel(flag, "chat", "News", "what is new")
        val create = ship.pokesTo("channels").single()
        assertEquals("channel-action-2", create.mark)
        val slug = made.substringAfterLast('/')
        assertEquals("chat/~zod/$slug", made)
        assertEquals(
            """{"create":{"kind":"chat","group":"$flag","name":"$slug","title":"News","description":"what is new","meta":null,"readers":[],"writers":[]}}""",
            create.json.toString(),
        )
        kotlinx.coroutines.withTimeout(5_000) { while ("groups/v3/groups" !in ship.scried) delay(20) }
    }

    // A short name chosen when it is made ends the channel's id (sneagan,
    // 2026-11-01). One this ship already hosts for that kind, or one that
    // is not a term, sends nothing: %channels would refuse it.
    @Test
    fun `a channel made with a short name is named by it, and one taken or not a term sends nothing`() = live {
        // The group as the ship has it, news among its channels: the new
        // channel's re-read of the groups rewrites this group's channels
        // from it, and on a slow runner landed after the row below was
        // written, which it took away.
        ship.scries["groups/v3/groups"] = """{"$flag":{"meta":{"title":"Bus"},"channels":{"chat/~zod/news":{"meta":{"title":"news"}}}}}"""
        // As a slow runner had it: the re-read lands after the row below.
        ship.holdScry = { if (it == "groups/v3/groups") 300 else 0 }
        assertEquals("chat/~zod/town-hall", repo.createChannel(flag, "chat", "Town hall", shortName = "town-hall"))
        assertEquals(
            """{"create":{"kind":"chat","group":"$flag","name":"town-hall","title":"Town hall","description":"","meta":null,"readers":[],"writers":[]}}""",
            ship.pokesTo("channels").single().json.toString(),
        )
        db.groups().upsertChannelGroups(listOf(ChannelGroupEntity("chat/~zod/news", flag, title = "news")))
        kotlinx.coroutines.delay(600)
        assertEquals("chat/~zod/news", repo.shortNameTaken("news", "chat"))
        assertEquals(null, repo.shortNameTaken("news", "heap"), "a gallery of the same name is another channel")
        assertEquals(null, repo.shortNameTaken("", "chat"))
        assertFailsWith<IllegalArgumentException> { repo.createChannel(flag, "chat", "Bad", shortName = "9lives") }
        assertEquals(1, ship.pokesTo("channels").size, "nothing sent for a name that is not one")
    }

    // Join, accept, decline, stop joining, leave and a new channel ran on
    // the screen's scope: leaving the screen mid-poke cancelled them
    // (review A5-19). Real time via holdPoke.
    @Test
    fun `group writes whose screen is left mid-poke still reach the ship`() = live {
        seedChannel()
        ship.holdPoke = 500
        val writes: List<Pair<String, suspend () -> Unit>> = listOf(
            "group-join" to suspend { repo.joinGroup("~nec/club") },
            "group-join" to suspend { repo.acceptInvite("~nec/hall") },
            "invite-decline" to suspend { repo.rejectInvite("~nec/den") },
            "group-cancel" to suspend { repo.cancelJoin("~nec/yard") },
            "channel-action-2" to suspend { repo.createChannel(flag, "chat", "News"); Unit },
            "group-leave" to suspend { repo.leaveGroup(flag) },
        )
        for ((mark, write) in writes) {
            val before = ship.pokes.size
            val screen = CoroutineScope(kotlinx.coroutines.Dispatchers.IO)
            screen.launch { write() }
            delay(150)
            screen.coroutineContext[kotlinx.coroutines.Job]!!.cancel()
            kotlinx.coroutines.withTimeout(5_000) { while (ship.pokes.drop(before).none { it.mark == mark }) delay(20) }
        }
        kotlinx.coroutines.withTimeout(5_000) { while (db.groups().getGroup(flag) != null) delay(20) }
        assertNull(db.groups().channelGroupFor(nest), "the leave finished here too")
    }

    // The screens hide these on a post the ship has not got; the repo
    // refuses them too, so no poke names a stand-in id the ship never
    // gave (coordinator, 2026-10-18: "local ids refused").
    @Test
    fun `an action on a post the ship has not got is refused before any poke`() = live {
        seedChannel()
        val local = "local_170141184506"
        val refused = listOf<Pair<String, suspend () -> Unit>>(
            "react" to suspend { repo.react(nest, local, "👍") },
            "react on its reply" to suspend { repo.react(nest, "170141184507", "👍", parentId = local) },
            "unreact" to suspend { repo.unreact(nest, local) },
            "reply" to suspend { repo.reply(nest, local, "hi"); Unit },
            "edit" to suspend { repo.edit(nest, local, "new", originalSentMs = 1); Unit },
            "pin" to suspend { repo.pinPost(nest, local) },
            "follow" to suspend { repo.setFollow(nest, local, true); Unit },
            "quote" to suspend { repo.sendQuote(nest, "look", nest, local); Unit },
            "quote with an image" to suspend { repo.sendImage(nest, "https://x.test/a.png", 1, 1, "a", quotedNest = nest, quotedPostId = local); Unit },
        )
        for ((what, act) in refused) {
            val e = assertFailsWith<IllegalArgumentException>(what) { act() }
            assertEquals("this message has not reached your node yet.", e.message, what)
        }
        assertTrue(ship.attempted.isEmpty(), "${ship.attempted}")
        assertTrue(db.messages().latestAnyFor(nest, 10).isEmpty(), "no reply or quote stored")
        assertNull(db.reactions().get(nest, local, "~zod"))
        assertNull(db.groups().pinnedPostIdFor(nest))
        assertNull(db.followedThreads().get(nest, local))
    }

    // ─── reactions, deletes, pins ─────────────────────────────────

    @Test
    fun `taking a reaction back is shown at once, and a refusal puts it back`() = live {
        val mine = ReactionEntity("~bus", "~bus/170141184506", "~zod", "👍")
        db.reactions().upsert(mine)
        repo.unreact("~bus", "~bus/170141184506")
        assertNull(db.reactions().get("~bus", "~bus/170141184506", "~zod"))
        assertEquals("~zod", ship.pokesTo("chat").single().json.at("diff", "delta", "del-react").jsonPrimitive.content)

        db.reactions().upsert(mine)
        refuse("chat")
        assertFailsWith<PokeNacked> { repo.unreact("~bus", "~bus/170141184506") }
        assertNotNull(db.reactions().get("~bus", "~bus/170141184506", "~zod"))
    }

    @Test
    fun `a reaction is shown at once and goes to each kind of chat in its own shape`() = live {
        repo.react("~bus", "~bus/170141184506", ":+1:")
        repo.react("0v4.club", "~nec/170141184507", "👍")
        repo.react(nest, "170141184508", "👍")
        assertEquals("👍", db.reactions().get("~bus", "~bus/170141184506", "~zod")?.emoji?.let(io.nisfeb.talon.ui.ReactionPalette::normalize))
        val dm = ship.pokesTo("chat").first { it.mark == "chat-dm-action-2" }.json
        assertEquals("~zod", dm.at("diff", "delta", "add-react", "author").jsonPrimitive.content)
        assertTrue(ship.pokesTo("chat").any { it.mark == "chat-club-action-2" })
        // %channels wants `ship`, not `author`, and the id dotted.
        val chan = ship.pokesTo("channels").single().json.at("channel", "action", "post", "add-react")
        assertEquals("~zod" to "170.141.184.508", chan.at("ship").jsonPrimitive.content to chan.at("id").jsonPrimitive.content)
    }

    @Test
    fun `a reaction on a reply goes through its parent, and so does taking it back`() = live {
        repo.react("~bus", "~zod/170141184507", "👍", parentId = "~bus/170141184506")
        repo.react(nest, "170141184507", "👍", parentId = "170141184506")
        val dm = ship.pokesTo("chat").single().json.at("diff")
        assertEquals("~bus/170.141.184.506", dm.at("id").jsonPrimitive.content)
        val reply = dm.at("delta", "reply")
        assertEquals("~zod/170.141.184.507", reply.at("id").jsonPrimitive.content)
        assertTrue(reply.jsonObject.containsKey("meta"))
        assertEquals("~zod", reply.at("delta", "add-react", "author").jsonPrimitive.content)
        val chan = ship.pokesTo("channels").single().json.at("channel", "action", "post", "reply")
        assertEquals("170.141.184.506", chan.at("id").jsonPrimitive.content)
        val add = chan.at("action", "add-react")
        assertEquals("170.141.184.507" to "~zod", add.at("id").jsonPrimitive.content to add.at("ship").jsonPrimitive.content)
        assertEquals("👍", db.reactions().get("~bus", "~zod/170141184507", "~zod")?.emoji?.let(io.nisfeb.talon.ui.ReactionPalette::normalize))

        repo.unreact(nest, "170141184507", parentId = "170141184506")
        val back = ship.pokesTo("channels").last().json.at("channel", "action", "post", "reply", "action", "del-react")
        assertEquals("170.141.184.507", back.at("id").jsonPrimitive.content)
    }

    @Test
    fun `a changed reaction the ship refuses goes back to the one before`() = live {
        db.reactions().upsert(ReactionEntity("~bus", "~bus/170141184506", "~zod", "❤"))
        refuse("chat")
        assertFailsWith<PokeNacked> { repo.react("~bus", "~bus/170141184506", "👍") }
        assertEquals("❤", db.reactions().get("~bus", "~bus/170141184506", "~zod")?.emoji)
        db.reactions().delete("~bus", "~bus/170141184506", "~zod")
        assertFailsWith<PokeNacked> { repo.react("~bus", "~bus/170141184506", "👍") }
        assertNull(db.reactions().get("~bus", "~bus/170141184506", "~zod"), "a first reaction refused leaves none")
    }

    @Test
    fun `a reply is deleted through its parent, in a DM, a group DM and a channel`() = live {
        repo.delete("~bus", "~zod/170141184507", parentId = "~bus/170141184506")
        repo.delete("0v4.club", "~zod/170141184507", parentId = "~nec/170141184506")
        repo.delete(nest, "170141184507", parentId = "170141184506")
        val dm = ship.pokesTo("chat").first { it.mark == "chat-dm-action-2" }.json.at("diff", "delta", "reply")
        assertEquals("~zod/170.141.184.507", dm.at("id").jsonPrimitive.content)
        assertTrue(dm.jsonObject.containsKey("meta"), "%chat's parser requires a reply's meta; without it the delete was refused")
        assertTrue(ship.pokesTo("chat").any { it.mark == "chat-club-action-2" && "\"reply\"" in it.json.toString() })
        val chan = ship.pokesTo("channels").single().json.at("channel", "action", "post", "reply")
        assertEquals("170.141.184.506" to "170.141.184.507", chan.at("id").jsonPrimitive.content to chan.at("action", "del").jsonPrimitive.content)
    }

    @Test
    fun `deleting a DM hides it at once, a channel post waits for the ship`() = live {
        db.messages().upsert(MessageEntity("~bus", "~zod/170141184506", "~zod", 1, "[]", "/chat"))
        db.messages().upsert(MessageEntity(nest, "170141184507", "~zod", 2, "[]", "/chat"))
        repo.delete("~bus", "~zod/170141184506")
        repo.delete(nest, "170141184507")
        assertTrue(db.messages().getOne("~bus", "~zod/170141184506")!!.isDeleted)
        assertTrue(!db.messages().getOne(nest, "170141184507")!!.isDeleted, "the channel's own echo deletes it")
        assertEquals(JsonNull, ship.pokesTo("chat").single().json.at("diff", "delta", "del"))
        assertEquals(
            "170.141.184.507",
            ship.pokesTo("channels").single().json.at("channel", "action", "post", "del").jsonPrimitive.content,
        )
    }

    // A DM goes at once, and its words with it: a refused delete left it gone
    // here and still there for the other person.
    @Test
    fun `a DM the ship will not delete comes back whole`() = live {
        val content = """[{"block":{"image":{"src":"https://x.test/a.png","width":4,"height":3,"alt":"a"}}},{"inline":["the plan"]}]"""
        val post = MessageEntity("~bus", "~zod/170141184506", "~zod", 1, content, "/chat")
        val reply = MessageEntity("~bus", "~bus/170141184507", "~bus", 2, """[{"inline":["agreed"]}]""", "/chat", parentId = post.id)
        db.messages().upsertWithMedia(db.messageMedia(), post)
        db.messages().upsertWithMedia(db.messageMedia(), reply)
        val liked = ReactionEntity("~bus", post.id, "~bus", "👍")
        db.reactions().upsert(liked)
        val media = db.messageMedia().streamCounts("~bus").first()
        assertTrue(media.isNotEmpty(), "the picture is indexed")

        val before = listOf(post, reply).map { db.messages().getOne("~bus", it.id) }

        refuse("chat")
        assertFailsWith<PokeNacked> { repo.delete("~bus", post.id) }
        assertEquals(before, listOf(post, reply).map { db.messages().getOne("~bus", it.id) })
        assertEquals(liked, db.reactions().get("~bus", post.id, "~bus"))
        assertEquals(media, db.messageMedia().streamCounts("~bus").first())
    }

    // Two sent in one millisecond had one id, and the second took the first's place.
    @Test
    fun `messages sent at once are each kept`() = live {
        val ids = (1..40).map { async(kotlinx.coroutines.Dispatchers.Default) { repo.send("~bus", "m$it") } }.map { it.await() }
        assertEquals(40, ids.toSet().size)
        assertEquals(40, db.messages().latestAnyFor("~bus", 100).size)
    }

    @Test
    fun `a contact added, named or removed as the screen is left still reaches the ship`() = live {
        ship.holdPoke = 400
        val writes = listOf<Pair<String, suspend () -> Unit>>(
            "add" to suspend { repo.addContact("~bus", "Bus") },
            "name" to suspend { repo.setPetName("~bus", "Omni") },
            "remove" to suspend { repo.removeContact("~bus") },
        )
        for ((what, write) in writes) {
            val before = ship.pokesTo("contacts").size
            val screen = CoroutineScope(kotlinx.coroutines.Dispatchers.IO)
            screen.launch { write() }
            delay(150)
            screen.coroutineContext[kotlinx.coroutines.Job]!!.cancel()
            kotlinx.coroutines.withTimeoutOrNull(5_000) { while (ship.pokesTo("contacts").size == before) delay(20) }
            assertTrue(ship.pokesTo("contacts").size > before, what)
        }
    }

    // An edit (and a delete) pokes on the repo's own scope, not the screen's:
    // launched on a screen's rememberCoroutineScope, leaving the chat while the
    // poke was in flight cancelled it and the edit never reached the ship.
    // Real time: holdPoke delays the ship's ack so there is a window to leave.
    @Test
    fun `an edit whose screen is left mid-poke still reaches the ship`() = live {
        ship.holdPoke = 600
        val screen = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO)
        screen.launch { repo.edit(nest, "170141184506", "edited", originalSentMs = 1) }
        // Let the poke reach the held PUT, then leave the chat.
        kotlinx.coroutines.delay(200)
        screen.coroutineContext[kotlinx.coroutines.Job]!!.cancel()
        val until = System.currentTimeMillis() + 5_000
        while (ship.pokesTo("channels").isEmpty() && System.currentTimeMillis() < until) kotlinx.coroutines.delay(50)
        val edit = ship.pokesTo("channels").single().json.at("channel", "action", "post", "edit")
        assertEquals("170.141.184.506", edit.at("id").jsonPrimitive.content)
    }

    // A profile edit optimistically updates the local contact then pokes; it
    // must poke on the repo scope, or leaving the edit screen (which navigates
    // back on success) cancels the poke and strands the local edit as a
    // permanent divergence from the ship. Real time via holdPoke.
    @Test
    fun `a profile edit whose screen is left mid-save still reaches the ship`() = live {
        ship.holdPoke = 600
        val screen = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO)
        screen.launch { repo.updateProfile(nickname = "Zod the Great") }
        kotlinx.coroutines.delay(200)
        screen.coroutineContext[kotlinx.coroutines.Job]!!.cancel()
        val until = System.currentTimeMillis() + 5_000
        while (ship.pokesTo("contacts").isEmpty() && System.currentTimeMillis() < until) kotlinx.coroutines.delay(50)
        val self = ship.pokesTo("contacts").first { it.mark == "contact-action-1" }.json.at("self", "nickname", "value")
        assertEquals("Zod the Great", self.jsonPrimitive.content)
    }

    @Test
    fun `pinning writes the order the ship reads, and a refusal restores the old pin`() = live {
        seedChannel()
        repo.pinPost(nest, "170141184506")
        assertEquals("170141184506", db.groups().pinnedPostIdFor(nest))
        val order = ship.pokesTo("channels").single().json.at("channel", "action", "order").jsonArray
        assertEquals(listOf("170.141.184.506"), order.map { it.jsonPrimitive.content })

        refuse("channels")
        assertFailsWith<PokeNacked> { repo.pinPost(nest, "170141184507") }
        assertEquals("170141184506", db.groups().pinnedPostIdFor(nest), "the refused pin is undone")
        assertFailsWith<PokeNacked> { repo.unpinPost(nest) }
        assertEquals("170141184506", db.groups().pinnedPostIdFor(nest), "and so is a refused unpin")
    }

    // Pin ran on the chat's scope: leaving the chat mid-poke put the old
    // pin back here and never told the ship (review A4-7). Real time.
    @Test
    fun `a pin or an unpin whose chat is left mid-poke still reaches the ship`() = live {
        seedChannel()
        ship.holdPoke = 600
        for ((write, pinned) in listOf<Pair<suspend () -> Unit, String?>>(suspend { repo.pinPost(nest, "170141184506") } to "170141184506", suspend { repo.unpinPost(nest) } to null)) {
            val before = ship.pokesTo("channels").size
            val chat = CoroutineScope(kotlinx.coroutines.Dispatchers.IO)
            chat.launch { write() }
            delay(200)
            chat.coroutineContext[kotlinx.coroutines.Job]!!.cancel()
            kotlinx.coroutines.withTimeout(5_000) { while (ship.pokesTo("channels").size == before) delay(20) }
            delay(100)
            assertEquals(pinned, db.groups().pinnedPostIdFor(nest), "kept, not put back")
        }
        val orders = ship.pokesTo("channels").map { it.json.at("channel", "action", "order").jsonArray.map { e -> e.jsonPrimitive.content } }
        assertEquals(listOf(listOf("170.141.184.506"), emptyList()), orders)
    }

    @Test
    fun `pinning what is already pinned sends nothing`() = live {
        seedChannel()
        db.groups().setPinnedPostId(nest, "170141184506")
        repo.pinPost(nest, "170141184506")
        assertTrue(ship.pokes.isEmpty())
    }

    // ─── reading ──────────────────────────────────────────────────

    @Test
    fun `opening a conversation clears its badge at once and tells activity`() = live {
        db.unreads().upsert(UnreadEntity("~bus", count = 3, notifyCount = 1, recencyMs = 1))
        repo.markRead("~bus")
        val row = db.unreads().getOne("~bus")!!
        assertEquals(0 to 0, row.count to row.notifyCount)
        // The mark Tlon's client sends (12.1.0); see the next for older ships.
        assertEquals("activity-action-2", ship.pokesTo("activity").single().mark)
    }

    // Mark all read ran on the home list's scope: opening a chat midway
    // cancelled the reads still on the wire, and none was kept as owed
    // (review M15, 2026-10-17). Real time: the ship's hold is real.
    @Test
    fun `mark all read still reaches the ship when the list is left midway`() = live {
        for (w in listOf("~bus", "~nec")) db.unreads().upsert(UnreadEntity(w, count = 2, notifyCount = 1, recencyMs = 1))
        ship.holdPoke = 400
        val list = CoroutineScope(kotlinx.coroutines.Dispatchers.Default)
        list.launch { repo.markAllRead(listOf("~bus", "~nec")) }
        delay(100)
        list.coroutineContext[kotlinx.coroutines.Job]!!.cancel()
        kotlinx.coroutines.withTimeout(10_000) { while (ship.pokesTo("activity").size < 2) delay(50) }
        assertEquals(setOf("~bus", "~nec"), ship.pokesTo("activity").map { it.json.toString().substringAfter("\"ship\":\"").substringBefore("\"") }.toSet())
        assertEquals(listOf(0, 0), listOf("~bus", "~nec").map { db.unreads().getOne(it)!!.count })
    }

    // The iPhone's icon badge took the ship's total over the counts here,
    // so a chat read while the ship was out of reach kept its alerts on
    // the icon (review Low, App.kt 855-862). Real time: the read's own
    // retries wait out about seven seconds before it is owed.
    @Test
    fun `the ship's badge total stands aside while a read made here is owed`() = live {
        repo.applyActivityUpdate(Json.parseToJsonElement("""{"activity":{"base":{"count":4,"notify-count":4,"recency":1,"notify":true,"unread":null}}}""").jsonObject)
        assertEquals(4, repo.notifiedTotal.first())
        ship.lose = { if (it.app == "activity") java.io.IOException("The network connection was lost.") else null }
        repo.markRead("~bus")
        assertNull(repo.notifiedTotal.first(), "the badge counts what is here")
        ship.lose = { null }
        repo.drainQueue()
        assertEquals(4, repo.notifiedTotal.first(), "heard: the ship's number again")
    }

    @Test
    fun `a ship too old for activity-action-2 is told under the mark it has`() = live {
        ship.refuse = { p -> if (p.mark == "activity-action-2") "no mark activity-action-2" else null }
        db.unreads().upsert(UnreadEntity("~bus", count = 1, notifyCount = 0, recencyMs = 1))
        db.unreads().upsert(UnreadEntity("~nec", count = 1, notifyCount = 0, recencyMs = 1))
        repo.markRead("~bus")
        val marks = ship.pokesTo("activity").map { it.mark }
        assertEquals(listOf("activity-action-2", "activity-action"), marks)
        assertEquals(ship.pokesTo("activity")[0].json, ship.pokesTo("activity")[1].json, "the same read")
        // Remembered: the next read is not refused first.
        repo.markRead("~nec")
        assertEquals(listOf("activity-action-2", "activity-action", "activity-action"), ship.pokesTo("activity").map { it.mark })
    }

    // Wire pinned against desk/lib/activity-json.hoon's read decoder (ot
    // asks for `group`, null allowed) and Tlon's activityApi.ts, which
    // sends the same for a notebook.
    @Test
    fun `opening a notebook reads it and its notes, under activity-action-2`() = live {
        db.groups().upsertChannelGroupsKeepingPin(listOf(io.nisfeb.talon.data.ChannelGroupEntity(nest = "notes/~bus/recipes", groupFlag = "~bus/garden")))
        db.unreads().upsert(UnreadEntity("notes/~bus/recipes", count = 3, notifyCount = 0, recencyMs = 1))
        repo.markRead("notes/~bus/recipes")
        assertEquals(0, db.unreads().getOne("notes/~bus/recipes")!!.count)
        val read = ship.pokesTo("activity").single()
        assertEquals("activity-action-2", read.mark)
        assertEquals(
            """{"read":{"source":{"notebook":{"flag":"~bus/recipes","group":"~bus/garden"}},"action":{"all":{"time":null,"deep":true}}}}""",
            read.json.toString(),
        )
    }

    @Test
    fun `a notebook in no group is read with a null group, and not under the old mark`() = live {
        ship.refuse = { p -> if (p.mark == "activity-action-2") "no mark activity-action-2" else null }
        db.unreads().upsert(UnreadEntity("notes/~bus/loose", count = 1, notifyCount = 0, recencyMs = 1))
        repo.markRead("notes/~bus/loose")
        val sent = ship.pokesTo("activity")
        assertEquals(1, sent.size, "the old mark cannot name a notebook: not sent again under it")
        assertTrue(""""group":null""" in sent.single().json.toString(), sent.single().json.toString())
    }

    @Test
    fun `a channel with no known group is cleared here but not poked`() = live {
        db.unreads().upsert(UnreadEntity(nest, count = 2, notifyCount = 0, recencyMs = 1))
        repo.markRead(nest)
        assertEquals(0, db.unreads().getOne(nest)!!.count)
        assertTrue(ship.pokesTo("activity").isEmpty(), "a read with no group would be refused")
    }

    // User report (2026-12-15): orphaned channels absent from %groups cleared
    // locally on tap but popped back up on the next activity scry because
    // markRead skipped the poke. %activity /v4/activity/unreads still carries
    // the structured source with the enclosing group flag.
    @Test
    fun `an orphaned channel resolves its group from activity unreads and clears on the ship`() = live {
        val orphanChat = "chat/~hastuc-dibtux/ui-chat"
        val orphanDiary = "diary/~hastuc-dibtux/screeds"
        val orphanGroup = "~hastuc-dibtux/shrubbery"
        ship.scries["activity/v4/activity/unreads"] = """[
            {"source":{"channel":{"nest":"$orphanChat","group":"$orphanGroup"}},"activity":{"count":99,"notify-count":0,"recency":100}},
            {"source":{"channel":{"nest":"$orphanDiary","group":"$orphanGroup"}},"activity":{"count":1,"notify-count":0,"recency":200}}
        ]"""
        db.unreads().upsert(UnreadEntity(orphanChat, count = 99, notifyCount = 0, recencyMs = 100))
        db.unreads().upsert(UnreadEntity(orphanDiary, count = 1, notifyCount = 0, recencyMs = 200))

        repo.markRead(orphanChat)
        repo.markRead(orphanDiary)

        val pokes = ship.pokesTo("activity")
        assertEquals(2, pokes.size)
        assertEquals(
            """{"read":{"source":{"channel":{"nest":"$orphanChat","group":"$orphanGroup"}},"action":{"all":{"time":null,"deep":false}}}}""",
            pokes[0].json.toString(),
        )
        assertEquals(
            """{"read":{"source":{"channel":{"nest":"$orphanDiary","group":"$orphanGroup"}},"action":{"all":{"time":null,"deep":false}}}}""",
            pokes[1].json.toString(),
        )
    }

    @Test
    fun `an orphaned channel thread resolves its group from activity unreads`() = live {
        val orphanChat = "chat/~hastuc-dibtux/ui-chat"
        val orphanGroup = "~hastuc-dibtux/shrubbery"
        val parentDa = "170141184506"
        ship.scries["activity/v4/activity/unreads"] = """[
            {"source":{"thread":{"channel":"$orphanChat","group":"$orphanGroup","key":{"id":"~bus/170.141.184.506","time":"170.141.184.506"}}},"activity":{"count":2,"notify-count":1,"recency":100}}
        ]"""
        db.messages().upsert(MessageEntity(orphanChat, parentDa, "~bus", 100L, """[{"inline":["hi"]}]""", "/chat"))
        db.threadUnreads().upsert(ThreadUnreadEntity(orphanChat, parentDa, count = 2, notifyCount = 1, recencyMs = 100))

        repo.markThreadRead(orphanChat, parentDa)

        val poke = ship.pokesTo("activity").single()
        assertEquals(
            """{"read":{"source":{"thread":{"key":{"id":"~bus/170.141.184.506","time":"170.141.184.506"},"channel":"$orphanChat","group":"$orphanGroup"}},"action":{"all":{"time":null,"deep":false}}}}""",
            poke.json.toString(),
        )
    }

    private val orphan = "chat/~old/ui-chat"
    private val ourGroups = """{"$flag":{"meta":{"title":"Bus"},"channels":{"$nest":{"meta":{"title":"general"}}}}}"""
    private fun unreadOn(vararg nests: Pair<String, String>) {
        ship.scries["activity/v4/activity/unreads"] = nests.joinToString(",", "[", "]") { (n, g) ->
            """{"source":{"channel":{"nest":"$n","group":"$g"}},"activity":{"count":3,"notify-count":1,"recency":100}}"""
        }
    }
    private fun readPoke(n: String, g: String) =
        """{"read":{"source":{"channel":{"nest":"$n","group":"$g"}},"action":{"all":{"time":null,"deep":true}}}}"""

    // Wire: activity-json's `read` with all-read's `deep`, which reads the
    // channel's threads too (app/activity.hoon +read).
    @Test
    fun `orphaned channels are read on the ship, threads too, and ours are left alone`() = live {
        ship.scries["groups/v3/groups"] = ourGroups
        unreadOn(nest to flag, orphan to "~old/crew", "diary/~bus/removed" to flag)
        db.unreads().upsert(UnreadEntity(nest, count = 3, notifyCount = 1, recencyMs = 100))
        db.unreads().upsert(UnreadEntity(orphan, count = 3, notifyCount = 1, recencyMs = 100))
        db.threadUnreads().upsert(ThreadUnreadEntity(orphan, "170141184506", count = 1, notifyCount = 1, recencyMs = 100))

        repo.readOrphansForTest()

        assertEquals(
            setOf(readPoke(orphan, "~old/crew"), readPoke("diary/~bus/removed", flag)),
            ship.pokesTo("activity").map { it.json.toString() }.toSet(),
        )
        assertEquals(2, ship.pokesTo("activity").size)
        assertEquals(3, db.unreads().getOne(nest)?.count)
        assertNull(db.unreads().getOne(orphan))
        assertNull(db.threadUnreads().getOne(orphan, "170141184506"))
    }

    // Any answer that does not name our channels would make every one of
    // them look orphaned.
    @Test
    fun `nothing is marked read when the ship does not say which channels are ours`() = live {
        unreadOn(nest to flag, orphan to "~old/crew")
        for (answer in listOf("{}", "null", """{"$flag":{"meta":{"title":"Bus"},"channels":{}}}""")) {
            ship.scries["groups/v3/groups"] = answer
            repo.readOrphansForTest()
        }
        ship.scries.remove("groups/v3/groups")
        assertTrue(runCatching { repo.readOrphansForTest() }.isFailure, "no answer is not empty")
        assertTrue(ship.pokesTo("activity").isEmpty())
    }

    @Test
    fun `a group joined since the last read, or still loading its channels, is not an orphan`() = live {
        ship.scries["groups/v3/groups"] = """{"$flag":{"meta":{},"channels":{"$nest":{}}},
            "~new/joined":{"meta":{},"channels":{"chat/~new/hall":{}}},"~new/loading":{"meta":{},"channels":{}}}"""
        unreadOn("chat/~new/hall" to "~new/joined", "chat/~new/lobby" to "~new/loading")
        repo.readOrphansForTest()
        assertTrue(ship.pokesTo("activity").isEmpty())
    }

    @Test
    fun `an orphan the ship refuses to read keeps its count, and the rest are still read`() = live {
        ship.scries["groups/v3/groups"] = ourGroups
        unreadOn(orphan to "~old/crew", "heap/~old/pics" to "~old/crew")
        db.unreads().upsert(UnreadEntity(orphan, count = 3, notifyCount = 1, recencyMs = 100))
        db.unreads().upsert(UnreadEntity("heap/~old/pics", count = 3, notifyCount = 1, recencyMs = 100))
        ship.refuse = { if (orphan in it.json.toString()) "nope" else null }
        repo.readOrphansForTest()
        assertEquals(3, db.unreads().getOne(orphan)?.count)
        assertNull(db.unreads().getOne("heap/~old/pics"))
    }

    @Test
    fun `activity bootstrap prunes unread rows that vanished from the ship`() = live {
        db.unreads().upsert(UnreadEntity("chat/~old/gone", count = 5, notifyCount = 1, recencyMs = 100))
        db.threadUnreads().upsert(ThreadUnreadEntity("chat/~old/gone", "170141184506", count = 1, notifyCount = 0, recencyMs = 100))
        ship.scries["activity/v6/activity/full"] = """{"ship/~bus":{"count":1,"notify-count":0,"recency":200,"notify":false,"unread":{"id":"~bus/1","time":"1","count":1,"notify":false}}}"""

        repo.bootstrapActivityForTest()

        assertNull(db.unreads().getOne("chat/~old/gone"))
        assertNull(db.threadUnreads().getOne("chat/~old/gone", "170141184506"))
        assertEquals(1, db.unreads().getOne("~bus")?.count)
    }

    @Test
    fun `opening a thread clears its own unread and tells activity`() = live {
        db.threadUnreads().upsert(ThreadUnreadEntity("~bus", "~bus/170141184506", 2, 0, 1))
        repo.markThreadRead("~bus", "~bus/170141184506")
        assertNull(db.threadUnreads().getOne("~bus", "~bus/170141184506"))
        assertEquals(1, ship.pokesTo("activity").size)
    }

    // group-action-5 (12.2.0): the mark Tlon's client sends, the body the
    // same as -4's (a-groups:v11 is v8's plus a blob variant).
    @Test
    fun `a group action goes under group-action-5, and again under -4 where a ship lacks it`() = live {
        repo.kickFromGroup("~bus/garden", "~nec")
        assertEquals("group-action-5", ship.pokesTo("groups").single().mark)
        ship.refuse = { p -> if (p.mark == "group-action-5") "no mark group-action-5" else null }
        repo.kickFromGroup("~bus/garden", "~dev")
        val last = ship.pokesTo("groups").takeLast(2)
        assertEquals(listOf("group-action-5", "group-action-4"), last.map { it.mark })
        assertEquals(last[0].json, last[1].json, "the same action")
        repo.kickFromGroup("~bus/garden", "~wex")
        assertEquals("group-action-4", ship.pokesTo("groups").last().mark, "remembered")
        assertEquals(4, ship.pokesTo("groups").size)
    }

    // Group-admin actions (kick/ban/approve/invite) poke on the repo scope;
    // the admin screen navigates back after the action, so leaving mid-poke
    // on the caller's scope would cancel it and the membership change would
    // not land. Real time via holdPoke.
    @Test
    fun `a group kick whose screen is left mid-poke still reaches the ship`() = live {
        ship.holdPoke = 600
        val screen = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO)
        screen.launch { repo.kickFromGroup("~bus/garden", "~nec") }
        kotlinx.coroutines.delay(200)
        screen.coroutineContext[kotlinx.coroutines.Job]!!.cancel()
        val until = System.currentTimeMillis() + 5_000
        while (ship.pokesTo("groups").isEmpty() && System.currentTimeMillis() < until) kotlinx.coroutines.delay(50)
        assertEquals("group-action-5", ship.pokesTo("groups").first().mark)
    }

    // /v1/self is our own card alone; the directory is every contact.
    @Test
    fun `our own card is re-read alone, not with the whole directory`() = live {
        ship.scries["contacts/v1/self"] = """{"nickname":{"type":"text","value":"Zed"}}"""
        repo.refreshSelf()
        assertEquals("Zed", db.contacts().get("~zod")?.nickname)
        assertTrue("contacts/v1/directory" !in ship.scried, "${ship.scried}")
    }

    // Our own card's change on /v1/news, applied as it comes: it was read
    // back from /v1/self, a path Tlon's client no longer calls.
    @Test
    fun `our own profile's change is applied off the fact`() = live {
        repo.applyEvent(kotlinx.serialization.json.Json.parseToJsonElement(
            """{"id":1,"response":"diff","json":{"self":{"contact":{"nickname":{"type":"text","value":"Zed"}}}}}""",
        ))
        assertEquals("Zed", db.contacts().get("~zod")?.nickname)
        assertTrue(ship.scried.none { it.startsWith("contacts/") }, "${ship.scried}")
    }

    // ─── reads the ship is told of (each a poke and two events) ──────

    @Test
    fun `opening a chat with nothing unread tells the ship nothing`() = live {
        // Once the ship's word on what is unread has been read this connect.
        ship.scries["activity/v6/activity/full"] = "{}"
        repo.bootstrapActivityForTest()
        repo.setOpenChat("~bus")
        delay(300)
        repo.setOpenChat(null)
        delay(300)
        assertTrue(ship.pokesTo("activity").isEmpty(), "opened and left with nothing new: ${ship.pokesTo("activity")}")
    }

    // A user's report, 2026-10-19: the iPhone's icon kept 4 with every
    // chat read here. Two reactions in a channel and one in each of two
    // DMs: they notify and are never unread (Tlon's default volumes), so
    // no row here counted them and opening the chat told the ship nothing.
    private val reacted = """{"base":{"count":0,"notify-count":1,"recency":2,"notify":true,"unread":null},""" +
        """"ship/~bus":{"count":0,"notify-count":1,"recency":2,"notify":true,"unread":null}}"""

    @Test
    fun `a chat whose only news is a reaction is read on opening, once`() = live {
        ship.scries["activity/v6/activity/full"] = reacted
        repo.bootstrapActivityForTest()
        assertEquals(0 to 0, db.unreads().getOne("~bus")!!.let { it.count to it.notifyCount }, "no dot: a reaction is not unread")
        assertEquals(1, repo.notifiedTotal.first(), "but it is on the icon")
        repo.setOpenChat("~bus")
        kotlinx.coroutines.withTimeout(5_000) { while (ship.pokesTo("activity").isEmpty()) delay(20) }
        // desk/lib/activity-json.hoon's read decoder: a source, and all with time and deep.
        assertEquals(
            """{"read":{"source":{"dm":{"ship":"~bus"}},"action":{"all":{"time":null,"deep":false}}}}""",
            ship.pokesTo("activity").single().json.toString(),
        )
        repo.setOpenChat(null)
        repo.setOpenChat("~bus")
        delay(300)
        assertEquals(1, ship.pokesTo("activity").size, "told once, not again before the ship answers")
        // %activity's answer to the read: the chat and the total caught up.
        repo.applyActivityUpdate(Json.parseToJsonElement(
            """{"activity":{"base":{"count":0,"notify-count":0,"recency":3,"notify":false,"unread":null},"ship/~bus":{"count":0,"notify-count":0,"recency":3,"notify":false,"unread":null}}}""",
        ).jsonObject)
        assertEquals(0, repo.notifiedTotal.first(), "off the icon")
        repo.setOpenChat(null)
        repo.setOpenChat("~bus")
        delay(300)
        assertEquals(1, ship.pokesTo("activity").size, "caught up: nothing more to tell")
    }

    @Test
    fun `a channel's reactions are read with its group, and its threads' count is not its own`() = live {
        seedChannel()
        db.groups().upsertChannelGroups(listOf(ChannelGroupEntity("chat/~bus/busy", flag, title = "busy")))
        ship.scries["activity/v6/activity/full"] = """{"channel/$nest":{"count":0,"notify-count":2,"recency":2,"notify":true,"unread":null},""" +
            """"channel/chat/~bus/busy":{"count":1,"notify-count":1,"recency":2,"notify":true,"unread":null},""" +
            """"thread/chat/~bus/busy/170.141.184.506":{"count":1,"notify-count":1,"recency":2,"notify":true,"unread":null}}"""
        repo.bootstrapActivityForTest()
        // A shallow read clears a thread's count nowhere: read on every open, it never ends.
        repo.setOpenChat("chat/~bus/busy")
        delay(300)
        repo.setOpenChat(null)
        delay(300)
        assertTrue(ship.pokesTo("activity").isEmpty(), "${ship.pokesTo("activity")}")
        repo.setOpenChat(nest)
        kotlinx.coroutines.withTimeout(5_000) { while (ship.pokesTo("activity").isEmpty()) delay(20) }
        assertEquals(
            """{"read":{"source":{"channel":{"nest":"$nest","group":"$flag"}},"action":{"all":{"time":null,"deep":false}}}}""",
            ship.pokesTo("activity").single().json.toString(),
        )
    }

    @Test
    fun `a reaction that lands in the chat in view is read`() = live {
        ship.scries["activity/v6/activity/full"] = "{}"
        repo.bootstrapActivityForTest()
        repo.setForeground(true)
        repo.setOpenChat("~bus")
        delay(300)
        assertTrue(ship.pokesTo("activity").isEmpty())
        repo.applyActivityUpdate(Json.parseToJsonElement("""{"activity":$reacted}""").jsonObject)
        kotlinx.coroutines.withTimeout(TlonChatRepo.FOCUSED_READ_EVERY_MS + 2_000) { while (ship.pokesTo("activity").isEmpty()) delay(50) }
        assertTrue("\"dm\":{\"ship\":\"~bus\"}" in ship.pokesTo("activity").single().json.toString())
    }

    // Real time: the read's own retries wait out about seven seconds before it is owed.
    @Test
    fun `a reaction's read the ship does not hear is owed and sent when it answers`() = live {
        ship.scries["activity/v6/activity/full"] = reacted
        repo.bootstrapActivityForTest()
        ship.lose = { if (it.app == "activity") java.io.IOException("The network connection was lost.") else null }
        repo.markRead("~bus")
        assertTrue(ship.pokesTo("activity").isEmpty(), "none heard")
        assertNull(repo.notifiedTotal.first(), "owed: the icon counts what is here")
        ship.lose = { null }
        repo.drainQueue()
        assertEquals(1, ship.pokesTo("activity").size, "sent once the ship answers")
    }

    @Test
    fun `a ship's read of the chat elsewhere takes its reaction off here too`() = live {
        ship.scries["activity/v6/activity/full"] = reacted
        repo.bootstrapActivityForTest()
        // Read in Tlon's own app: %activity's read fact, with the summary after it.
        repo.applyActivityUpdate(Json.parseToJsonElement(
            """{"read":{"source":{"dm":{"ship":"~bus"}},"activity":{"count":0,"notify-count":0,"recency":3,"notify":false,"unread":null}}}""",
        ).jsonObject)
        repo.setOpenChat("~bus")
        delay(300)
        assertTrue(ship.pokesTo("activity").isEmpty(), "already read there: ${ship.pokesTo("activity")}")
    }

    @Test
    fun `messages arriving in the chat in view are read once, not once each`() = live {
        ship.scries["activity/v6/activity/full"] = "{}"
        repo.bootstrapActivityForTest()
        repo.setForeground(true)
        repo.setOpenChat("~bus")
        repeat(5) { n ->
            repo.applyActivityUpdate(kotlinx.serialization.json.Json.parseToJsonElement(
                """{"activity":{"ship/~bus":{"recency":${1_000 + n},"count":${n + 1},"notify-count":0,"notify":false,"unread":{"id":"~bus/170.141.184.50$n","time":"1","count":${n + 1},"notify":false}}}}""",
            ) as kotlinx.serialization.json.JsonObject)
        }
        delay(300)
        assertTrue(ship.pokesTo("activity").isEmpty(), "paced, not sent at once")
        kotlinx.coroutines.withTimeout(TlonChatRepo.FOCUSED_READ_EVERY_MS + 2_000) { while (ship.pokesTo("activity").isEmpty()) delay(50) }
        delay(300)
        assertEquals(1, ship.pokesTo("activity").size, "one read for five messages")
    }

    @Test
    fun `leaving sends the read that was waiting, at once`() = live {
        ship.scries["activity/v6/activity/full"] = "{}"
        repo.bootstrapActivityForTest()
        repo.setForeground(true)
        repo.setOpenChat("~bus")
        repo.applyActivityUpdate(kotlinx.serialization.json.Json.parseToJsonElement(
            """{"activity":{"ship/~bus":{"recency":1000,"count":1,"notify-count":0,"notify":false,"unread":{"id":"~bus/170.141.184.501","time":"1","count":1,"notify":false}}}}""",
        ) as kotlinx.serialization.json.JsonObject)
        repo.setOpenChat(null)
        kotlinx.coroutines.withTimeout(1_000) { while (ship.pokesTo("activity").isEmpty()) delay(20) }
        delay(TlonChatRepo.FOCUSED_READ_EVERY_MS + 300)
        assertEquals(1, ship.pokesTo("activity").size, "sent on leaving, and not again when its time came")
    }

    // Every open read 500 posts, a reopen seconds later included.
    @Test
    fun `a chat is read as it opens once a connect, its newest fifty`() = live {
        ship.scries["chat/v4/dm/~bus/writs/newest/50/heavy"] = """{"writs":{}}"""
        repo.refreshOnOpen("~bus")
        repo.refreshOnOpen("~bus")
        assertEquals(1, ship.scried.count { it.startsWith("chat/") && "/writs/newest/" in it }, "${ship.scried}")
        assertTrue(ship.scried.any { it.endsWith("/newest/50/heavy") })
    }

    // A screen-on and the 15-minute worker re-read every chat's recent
    // slice and the whole activity, a healthy socket or not.
    @Test
    fun `a live stream is not caught up again`() = live {
        ship.emit("""{"nothing":1}""")
        kotlinx.coroutines.withTimeout(2_000) { while (ship.channel.streamIdleMs > 1_000) delay(20) }
        repo.catchUp()
        delay(500)
        assertTrue(ship.scried.none { "init-posts" in it || it.startsWith("activity/") }, "${ship.scried}")
    }

    // Worked out from two reads of the clock, it crept on when the clock
    // ticked between them: a ship still silent seemed to have spoken, and
    // the notice that it was out of reach was taken back and posted again.
    @Test
    fun `when the ship was last heard does not move while it is silent`() = live {
        ship.emit("""{"nothing":1}""")
        kotlinx.coroutines.withTimeout(2_000) { while (ship.channel.streamIdleMs > 1_000) delay(20) }
        delay(200)
        val heard = repo.lastHeardMs()
        kotlin.test.assertNotNull(heard)
        val until = System.nanoTime() + 2_000_000_000L
        while (System.nanoTime() < until) assertEquals(heard, repo.lastHeardMs())
    }

    @Test
    fun `a stream gone quiet is caught up`() = live {
        repo.catchUp()
        kotlinx.coroutines.withTimeout(3_000) { while (ship.scried.none { it.startsWith("activity/") }) delay(20) }
    }

    // A ship serving only an older version was walked through every newer
    // one, both marks each, on every chat opened. Remembered per login.
    @Test
    fun `the version a ship answers a conversation on is asked first after`() = live {
        ship.scries["chat/v3/dm/~bus/writs/newest/50/heavy"] = """{"writs":{}}"""
        ship.scries["chat/v3/dm/~nec/writs/newest/50/heavy"] = """{"writs":{}}"""
        repo.refreshOnOpen("~bus")
        val before = ship.scried.size
        repo.refreshOnOpen("~nec")
        assertEquals(listOf("chat/v3/dm/~nec/writs/newest/50/heavy"), ship.scried.drop(before))
    }

    // Each group row ran two queries of its own on every write; it reads
    // the newest of its channels' newest posts from the shared list now.
    @Test
    fun `a group was last active when its newest channel post was sent`() = live {
        db.groups().upsertChannelGroups(listOf(
            io.nisfeb.talon.data.ChannelGroupEntity("chat/~bus/a", "~bus/garden"),
            io.nisfeb.talon.data.ChannelGroupEntity("chat/~bus/b", "~bus/garden"),
            io.nisfeb.talon.data.ChannelGroupEntity("chat/~nec/c", "~nec/shed"),
        ))
        db.messages().upsertAll(listOf(
            MessageEntity("chat/~bus/a", "1", "~bus", 1_000, "[]", "/chat"),
            MessageEntity("chat/~bus/b", "2", "~bus", 5_000, "[]", "/chat"),
            MessageEntity("chat/~bus/b", "3", "~bus", 9_000, "[]", "/chat", parentId = "2"), // a reply
            MessageEntity("chat/~nec/c", "4", "~nec", 7_000, "[]", "/chat"),
        ))
        assertEquals(5_000L, repo.groupLastActive("~bus/garden").filterNotNull().first())
        assertEquals(7_000L, repo.groupLastActive("~nec/shed").filterNotNull().first())
    }

    // ─── a read the ship did not hear ─────────────────────────────
    // The same messages came back unread, again and again: a read that
    // timed out was lost (the badge here was cleared first, so the next
    // open sent nothing) and the ship's next word brought them back.

    private suspend fun shipSays(whom: String, recency: Long, count: Int) = repo.applyActivityUpdate(
        kotlinx.serialization.json.Json.parseToJsonElement(
            """{"activity":{"ship/$whom":{"recency":$recency,"count":$count,"notify-count":0,"notify":false,"unread":{"id":"$whom/170.141.184.506","time":"1","count":$count,"notify":false}}}}""",
        ) as kotlinx.serialization.json.JsonObject,
    )

    @Test
    fun `a read the ship did not hear is owed, kept read here, and sent up to when it was read`() = live {
        db.unreads().upsert(UnreadEntity("~bus", count = 2, notifyCount = 0, recencyMs = 1))
        ship.lose = { if (it.app == "activity") kotlinx.io.IOException("The network connection was lost.") else null }
        val before = io.nisfeb.talon.util.nowMs()
        repo.markRead("~bus")
        val after = io.nisfeb.talon.util.nowMs()
        assertTrue(ship.pokesTo("activity").isEmpty(), "never reached the ship")
        // The ship, not having heard, says the same messages are unread.
        shipSays("~bus", recency = before - 1_000, count = 2)
        assertEquals(0, db.unreads().getOne("~bus")!!.count, "read here, and kept read")
        // The ship back: the owed read goes, up to when it was read.
        ship.lose = { null }
        repo.drainQueue()
        val read = ship.pokesTo("activity").single().json
        val time = read.at("read", "action", "all", "time").jsonPrimitive.content
        assertTrue(Regex("\\d{1,3}(\\.\\d{3})+").matches(time), "a dotted @ud, as all-read decodes it: $time")
        val ms = UrbitTime.daToUnixMs(com.ionspin.kotlin.bignum.integer.BigInteger.parseString(time.replace(".", "")))!!
        assertTrue(ms in before..after, "up to the read, not to now: $ms not in $before..$after")
        // Paid: a message after the read is unread again, as it should be.
        shipSays("~bus", recency = after + 60_000, count = 1)
        assertEquals(1, db.unreads().getOne("~bus")!!.count)
        repo.drainQueue()
        assertEquals(1, ship.pokesTo("activity").size, "nothing owed any more")
    }

    @Test
    fun `a message newer than an owed read still shows unread`() = live {
        db.unreads().upsert(UnreadEntity("~bus", count = 1, notifyCount = 0, recencyMs = 1))
        ship.lose = { if (it.app == "activity") kotlinx.io.IOException("The network connection was lost.") else null }
        repo.markRead("~bus")
        shipSays("~bus", recency = io.nisfeb.talon.util.nowMs() + 60_000, count = 3)
        assertEquals(3, db.unreads().getOne("~bus")!!.count)
    }

    // The ship's counts had not been read yet (that read took minutes on a
    // busy ship): a chat with none here was opened and nothing was sent, and
    // when the counts landed its messages came back unread.
    @Test
    fun `before the ship's counts are read, opening a chat reads it there anyway`() = live {
        repo.markRead("~bus")
        assertEquals(1, ship.pokesTo("activity").size)
    }

    @Test
    fun `a repo seeded with initialPatp attributes sends made before start and reaps their echo`() = runBlocking<Unit> {
        val comet = "~hadmyn-foprup-lagmur-togned--ranfep-lodryd-ponnym-daplyd"
        val freshDb = createTempDirectory(prefix = "talon-comet-attr-").toFile().let { dir ->
            Room.databaseBuilder<AppDatabase>(File(dir, "t.db").absolutePath)
                .setDriver(BundledSQLiteDriver()).fallbackToDestructiveMigration(dropAllTables = true).build()
        }
        val cometRepo = TlonChatRepo(freshDb, initialPatp = comet)
        try {
            val localId = cometRepo.send(nest, "first mobile post")
            val optimistic = freshDb.messages().getOne(nest, localId)
            assertNotNull(optimistic)
            assertEquals(comet, optimistic.author, "optimistic row carries our comet patp before start()")
            assertEquals("queued", optimistic.status)

            // Echo arrives from the server with the real id (and even mixed case author).
            cometRepo.applyEvent(
                Json.parseToJsonElement(
                    """{
                        "id": 1,
                        "response": "diff",
                        "json": {
                            "nest": "$nest",
                            "response": {
                                "post": {
                                    "id": "170.141.184.500.001",
                                    "r-post": {
                                        "set": {
                                            "seal": {"id": "170.141.184.500.001", "reacts": {}, "replies": {}},
                                            "essay": {
                                                "author": "${comet.uppercase()}",
                                                "sent": ${optimistic.sentMs},
                                                "kind": "/chat",
                                                "content": [{"inline": ["first mobile post"]}],
                                                "blob": null,
                                                "meta": null
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }""",
                ),
            )
            val rows = freshDb.messages().latestAnyFor(nest, 10)
            assertEquals(1, rows.size, "local twin reaped when echo landed: $rows")
            assertEquals("170141184500001", rows.single().id)
            assertEquals(comet, rows.single().author)
        } finally {
            closeAfter(freshDb, cometRepo)
        }
    }

    @Test
    fun `an orphaned blank-author local twin is reaped when our server echo lands`() = runBlocking<Unit> {
        val comet = "~hadmyn-foprup-lagmur-togned--ranfep-lodryd-ponnym-daplyd"
        val freshDb = createTempDirectory(prefix = "talon-blank-twin-").toFile().let { dir ->
            Room.databaseBuilder<AppDatabase>(File(dir, "t.db").absolutePath)
                .setDriver(BundledSQLiteDriver()).fallbackToDestructiveMigration(dropAllTables = true).build()
        }
        val cometRepo = TlonChatRepo(freshDb, initialPatp = comet)
        try {
            val sentMs = 1_700_000_000_123L
            freshDb.messages().upsert(
                MessageEntity(
                    whom = nest,
                    id = "local_170141184500001",
                    author = "",
                    sentMs = sentMs,
                    contentJson = """[{"inline":["queued before start"]}]""",
                    kind = "/chat",
                    status = "queued",
                ),
            )
            cometRepo.applyEvent(
                Json.parseToJsonElement(
                    """{
                        "id": 1,
                        "response": "diff",
                        "json": {
                            "nest": "$nest",
                            "response": {
                                "post": {
                                    "id": "170.141.184.500.002",
                                    "r-post": {
                                        "set": {
                                            "seal": {"id": "170.141.184.500.002", "reacts": {}, "replies": {}},
                                            "essay": {
                                                "author": "$comet",
                                                "sent": $sentMs,
                                                "kind": "/chat",
                                                "content": [{"inline": ["queued before start"]}],
                                                "blob": null,
                                                "meta": null
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }""",
                ),
            )
            val rows = freshDb.messages().latestAnyFor(nest, 10)
            assertEquals(1, rows.size, "blank-author local twin must be reaped: $rows")
            assertEquals(comet, rows.single().author)
        } finally {
            closeAfter(freshDb, cometRepo)
        }
    }
}

