package io.nisfeb.talon.urbit

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.nisfeb.talon.data.AppDatabase
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Signing in, for real: the repo starts its session against a
 * [FakeShip], subscribes, and fills the database from the ship's scries.
 * Each scry feeds its own tables, and a ship that lacks one still has to
 * load the rest.
 */
class TlonChatRepoStartupTest {
    private val db: AppDatabase = createTempDirectory(prefix = "talon-start-").toFile().let { dir ->
        Room.databaseBuilder<AppDatabase>(File(dir, "t.db").absolutePath)
            .setDriver(BundledSQLiteDriver()).fallbackToDestructiveMigration(dropAllTables = true).build()
    }
    private val ship = FakeShip("~zod")

    @AfterTest
    fun close() = io.nisfeb.talon.urbit.closeAfter(db)

    private fun started(prepare: FakeShip.() -> Unit, block: suspend (TlonChatRepo) -> Unit) = runBlocking<Unit> {
        ship.prepare()
        val repo = TlonChatRepo(db)
        repo.start(UrbitSession(ship.http, ship.session).apply { tryRestore("~zod") })
        try {
            withTimeout(60_000) { block(repo) }
        } finally {
            repo.stopAndJoinForTest()
        }
    }

    private suspend fun until(what: String, check: suspend () -> Boolean) {
        runCatching { withTimeout(30_000) { while (!check()) delay(50) } }
            // What the ship was asked, last first: a CI run that gave up here
            // (the second stream, once in five) left nothing else to go on.
            .onFailure { error("never saw: $what. Last requests: ${ship.requests.takeLast(40).reversed()}") }
    }

    private fun essay(author: String, text: String, sent: Long) =
        """{"content":[{"inline":["$text"]}],"author":"$author","sent":$sent,"kind":"/chat","blob":null,"meta":null}"""

    private fun post(id: String, author: String, text: String, sent: Long) =
        """"$id":{"seal":{"id":"$id","reacts":{},"replies":{},"meta":{"replyCount":0,"lastReply":null,"lastRepliers":[]}},"essay":${essay(author, text, sent)}}"""

    private val changes = """{"activity":{},"groups":{},"contacts":{},"chat":{},
        "channels":{"chat/~bus/general":{${post("170141184511", "~nec", "while away", 3_000)}}}}"""

    private val initPosts = """{
        "chat":{"~bus":{${post("~bus/170141184506", "~bus", "a DM", 1_000)}}},
        "channels":{"chat/~bus/general":{${post("170141184507", "~nec", "a channel post", 2_000)}}}}"""

    @Test
    fun `signing in fills history, groups, unreads, contacts and requests`() = started(prepare = {
        scries["groups-ui/v6/init-posts/10/10"] = initPosts
        scries["groups/v2/groups"] = """{"~bus/garden":{"meta":{"title":"The Garden"},
            "channels":{"chat/~bus/general":{"meta":{"title":"general"}}}}}"""
        scries["activity/v4/activity/full"] = """{"ship/~bus":{"count":7,"notify-count":1,"recency":1000,"notify":true,
            "unread":{"id":"~bus/170.141.184.506","time":"170.141.184.506","count":7,"notify":true}}}"""
        scries["contacts/v1/directory"] = """{"~bus":{"isContact":true,"contact":{"nickname":{"type":"text","value":"Bus"}},"mod":{}}}"""
        scries["chat/dm/invited"] = """["~nec"]"""
    }) { repo ->
        until("history") { db.messages().getOne("chat/~bus/general", "170141184507") != null }
        assertNotNull(db.messages().getOne("~bus", "~bus/170141184506"))
        // The group and its channel go in as two writes: the group row alone
        // is not "groups read".
        until("groups") { db.groups().getGroup("~bus/garden") != null && db.groups().channelGroupFor("chat/~bus/general") != null }
        assertEquals("~bus/garden", db.groups().channelGroupFor("chat/~bus/general")?.groupFlag)
        until("unreads") { db.unreads().getOne("~bus") != null }
        assertEquals(7, db.unreads().getOne("~bus")?.count)
        until("contacts") { db.contacts().get("~bus") != null }
        assertEquals("Bus", db.contacts().get("~bus")?.nickname)
        until("requests") { db.dmInvites().allShips().isNotEmpty() }
        assertEquals(listOf("~nec"), db.dmInvites().allShips())
        until("the progress bar clears") { !repo.bootstrapping.value }
        until("subscriptions") { ship.subscribed.isNotEmpty() }
    }

    @Test
    fun `signing in reads the orphaned channels on the ship and no others`() = started(prepare = {
        scries["groups/v2/groups"] = """{"~bus/garden":{"meta":{"title":"The Garden"},
            "channels":{"chat/~bus/general":{"meta":{"title":"general"}}}}}"""
        scries["activity/v4/activity/unreads"] = """[
            {"source":{"channel":{"nest":"chat/~bus/general","group":"~bus/garden"}},"activity":{"count":2}},
            {"source":{"channel":{"nest":"chat/~old/ui-chat","group":"~old/crew"}},"activity":{"count":99}}]"""
    }) { _ ->
        fun reads() = ship.pokesTo("activity").map { it.json.toString() }.filter { it.startsWith("""{"read"""") }
        until("the orphan read") { reads().isNotEmpty() }
        delay(500)
        assertTrue(reads().all { "chat/~old/ui-chat" in it }, "${reads()}")
    }

    @Test
    fun `a ship missing most scries still loads what it has`() = started(prepare = {
        scries["groups-ui/v6/init-posts/10/10"] = initPosts
    }) { repo ->
        until("history") { db.messages().getOne("~bus", "~bus/170141184506") != null }
        until("the progress bar clears") { !repo.bootstrapping.value }
        assertNull(db.groups().getGroup("~bus/garden"))
    }

    /** One post as a value, not a map entry: a head's `latest`. */
    private fun postObj(id: String, author: String, text: String, sent: Long) = post(id, author, text, sent).substringAfter("\":")

    /**
     * groups-ui's /v4/heads as the ship's mark writes it (channel-json v10,
     * chat-json v7): the general channel init-posts has too, a quiet one
     * and a quiet DM it does not, and a club with nothing in it.
     */
    private val heads = """{
        "channels":[
          {"nest":"chat/~bus/general","recency":2000,"latest":${postObj("170141184507", "~nec", "a channel post", 2_000)}},
          {"nest":"chat/~bus/quiet","recency":500,"latest":${postObj("170141184400", "~bus", "from last year", 500)}}],
        "dms":[
          {"whom":"~nec","recency":300,"latest":${postObj("~nec/170141184300", "~nec", "an old DM", 300)}},
          {"whom":"0v4.00000.3bbbb.qsltp.qpqp3.07u9r","recency":100,"latest":null}]}"""

    private fun quietOnes() = runBlocking {
        db.messages().getOne("chat/~bus/quiet", "170141184400") != null && db.messages().getOne("~nec", "~nec/170141184300") != null
    }

    // init-posts has the ten chats busy most lately and nothing of the
    // rest: a group busy for years said "Nothing said yet" on a first
    // launch, out of its place in the list (sneagan, 2026-11-30).
    @Test
    fun `a first launch has the newest post of every chat, not only the ten busiest`() = started(prepare = {
        scries[init] = initPosts
        scries["groups-ui/v4/heads"] = heads
    }) { repo ->
        connected(repo)
        until("the quiet chats' newest") { quietOnes() }
        assertEquals(2_000, db.messages().getOne("chat/~bus/general", "170141184507")?.sentMs, "the one both had")
        assertEquals(listOf("groups-ui/v4/heads"), ship.scried.filter { "heads" in it }, "all of them, once")
    }

    // A device signed in before /heads was read has its quiet chats empty,
    // and /changes brings only what moved since: heads, once.
    @Test
    fun `a device signed in before reads the newest of every chat once`() = runBlocking<Unit> {
        db.marks().put(io.nisfeb.talon.data.MarkEntity(io.nisfeb.talon.data.MarkDao.POSTS_READ, System.currentTimeMillis() - 60 * 60_000L))
        val changed: (String) -> String? = { p -> if (p.startsWith("groups-ui/v11/changes/")) changes else null }
        started(prepare = { answerScry = changed; scries["groups-ui/v4/heads"] = heads }) { _ ->
            until("the quiet chats' newest") { quietOnes() }
        }
        started(prepare = {}) { repo ->
            until("changes read again") { ship.scried.count { it.startsWith("groups-ui/v11/changes/") } >= 2 }
            until("the read done") { !repo.bootstrapping.value }
            kotlinx.coroutines.delay(500)
        }
        assertEquals(listOf("groups-ui/v4/heads"), ship.scried.filter { "heads" in it }, "once, of all of them")
    }

    // Three days away, init-posts again: heads of what moved since.
    @Test
    fun `back after days the heads read is of what moved since`() = runBlocking<Unit> {
        val last = System.currentTimeMillis() - 4 * 24 * 60 * 60_000L
        db.marks().put(io.nisfeb.talon.data.MarkEntity(io.nisfeb.talon.data.MarkDao.POSTS_READ, last))
        db.marks().put(io.nisfeb.talon.data.MarkEntity(io.nisfeb.talon.data.MarkDao.HEADS_READ, last))
        started(prepare = {
            scries[init] = initPosts
            answerScry = { p -> if (p.startsWith("groups-ui/v4/heads/")) heads else null }
        }) { _ ->
            until("the quiet chats' newest") { quietOnes() }
            val asked = ship.scried.single { "heads" in it }.removePrefix("groups-ui/v4/heads/")
            assertEquals(UrbitTime.unixMsToDaText(last - CHANGES_OVERLAP_MS), asked)
        }
    }

    // The same away, but heads never read: what moved since is not enough,
    // the quiet chats it would leave out are the ones heads are for.
    @Test
    fun `back after days on a device that never read heads it reads every one`() = runBlocking<Unit> {
        db.marks().put(io.nisfeb.talon.data.MarkEntity(io.nisfeb.talon.data.MarkDao.POSTS_READ, System.currentTimeMillis() - 4 * 24 * 60 * 60_000L))
        started(prepare = {
            scries[init] = initPosts
            scries["groups-ui/v4/heads"] = heads
        }) { _ ->
            until("the quiet chats' newest") { quietOnes() }
            assertEquals(listOf("groups-ui/v4/heads"), ship.scried.filter { "heads" in it })
        }
    }

    // Stopped while heads were read: the read of init-posts before them
    // stands, or every launch after reads init-posts again, never
    // /changes, and catches up alerting nothing.
    @Test
    fun `stopped during the heads read, the read before it stands`() = started(prepare = {
        scries[init] = initPosts
        scries["groups-ui/v4/heads"] = heads
        holdScry = { if ("v4/heads" in it) 30_000 else 0 }
    }) { repo ->
        until("heads asked") { ship.scried.any { "heads" in it } }
        repo.stopAndJoinForTest()
        assertNotNull(db.marks().get(io.nisfeb.talon.data.MarkDao.POSTS_READ), "the read before heads")
        assertNull(db.marks().get(io.nisfeb.talon.data.MarkDao.HEADS_READ), "heads were not read")
    }

    // A ship that fails heads (busy, or a shape this cannot read) still
    // has its read done, and is asked again later.
    @Test
    fun `a heads read that fails leaves the rest of the read done`() = started(prepare = {
        scries[init] = initPosts
        loseScry = { p -> if ("v4/heads" in p) java.io.IOException("timed out") else null }
    }) { repo ->
        connected(repo)
        until("history") { db.messages().getOne("chat/~bus/general", "170141184507") != null }
        until("the read marked") { db.marks().get(io.nisfeb.talon.data.MarkDao.POSTS_READ) != null }
        assertNull(db.marks().get(io.nisfeb.talon.data.MarkDao.HEADS_READ))
    }

    // The first catch-up after updating reads every head, on a busy ship
    // slowly: what is said meanwhile still comes in on the stream.
    @Test
    fun `a slow heads read holds back no live message`() = runBlocking<Unit> {
        db.marks().put(io.nisfeb.talon.data.MarkEntity(io.nisfeb.talon.data.MarkDao.POSTS_READ, System.currentTimeMillis() - 60_000L))
        started(prepare = {
            answerScry = { p -> if (p.startsWith("groups-ui/v11/changes/")) changes else null }
            scries["groups-ui/v4/heads"] = heads
            holdScry = { if ("v4/heads" in it) 30_000 else 0 }
        }) { _ ->
            until("heads asked") { ship.scried.any { "heads" in it } }
            until("the stream") { streams() >= 1 }
            ship.emit(dmFact("~bus/170141184520", "said meanwhile", System.currentTimeMillis()))
            until("the live DM") { db.messages().getOne("~bus", "~bus/170141184520") != null }
            assertNull(db.marks().get(io.nisfeb.talon.data.MarkDao.HEADS_READ), "heads still being read")
        }
    }

    private val init = "groups-ui/v6/init-posts/10/10"
    private fun streams() = ship.requests.count { it.startsWith("GET /~/channel/") }

    /** Signed in: the first read done and the stream open. The progress bar is clear before the session starts, too. */
    private suspend fun connected(repo: TlonChatRepo) {
        until("the first read") { ship.scried.any { "init-posts/10" in it } }
        until("the progress bar clears") { !repo.bootstrapping.value }
        until("the stream") { streams() >= 1 }
    }
    private fun channelsStreamed() = ship.streamsOpened.map { it.first }.distinct()
    private fun channelsPut() = ship.requests.filter { it.startsWith("PUT /~/channel/") }.map { it.removePrefix("PUT /~/channel/") }.distinct()
    private val RECIPES = "notes/v0/notes/~bus/recipes/stream"
    private val NOTEBOOKS = """[{"flagName":"recipes","host":"~bus","notebook":{"title":"Recipes","id":7,"rootFolderId":8,
            "createdBy":"~bus","createdAt":1784592399,"updatedAt":1784592399,"updatedBy":"~bus"},"visibility":"private"}]"""

    private fun dmFact(id: String, text: String, sent: Long) =
        """{"id":1,"response":"diff","json":{"whom":"~bus","id":"$id","response":{"add":{"essay":${essay("~bus", text, sent)},"time":null}}}}"""

    // "the time to load new messages when they open the app is very long.
    // over 5 seconds" (iOS). Coming back, the old channel's delete hung on
    // a dead socket and the reconnect waited out its 5s. The channel is
    // resumed now: nothing to delete, and what came while away is the
    // ship's replay on it.
    @Test
    fun `back in the app, what came while away loads at once`() = started(prepare = {
        scries[init] = initPosts
    }) { repo ->
        until("history") { db.messages().getOne("~bus", "~bus/170141184506") != null }
        until("the stream") { streams() >= 1 }
        // The app was open and idle before it went away: the notebooks are
        // the first pass's last read. A reconnect asked for during the pass
        // on a stream still heard from is taken as answered by it.
        until("the first pass's last read") { ship.scried.any { it == "notes/v0/notebooks" } }
        delay(300)
        ship.holdDelete = 10_000
        val before = streams()
        val t0 = System.currentTimeMillis()
        repo.forceReconnect()
        until("the stream again") { streams() > before }
        ship.emit(dmFact("~bus/170141184508", "while you were away", 3_000))
        until("the message that came while away") { db.messages().getOne("~bus", "~bus/170141184508") != null }
        val took = System.currentTimeMillis() - t0
        assertTrue(took < 2_000, "took ${took}ms")
        assertEquals(1, channelsStreamed().size, "the same channel, resumed")
    }

    // The network changed while the first pass was still reading: the stream
    // it had opened was dead, the reconnect was taken as answered by the
    // pass, and nothing came until the watchdog, a minute and a half on.
    @Test
    fun `a reconnect asked for on a stream gone quiet during the pass is kept for its end`() = started(prepare = {
        scries[init] = initPosts
        holdScry = { if (it == "notes/v0/notebooks") 2_000 else 0 }
    }) { repo ->
        until("the pass's last read") { ship.scried.any { it == "notes/v0/notebooks" } }
        until("the stream") { streams() == 1 }
        delay(200)
        repo.forceReconnect()
        until("the stream again") { streams() == 2 }
        delay(1_000)
        assertEquals(2, streams(), "once")
        assertEquals(1, channelsStreamed().size, "the same channel, resumed")
        assertEquals(1, ship.scried.count { it == init }, "nothing read again")
    }

    @Test
    fun `a reconnect asked for during the pass is answered by a stream heard from since`() = started(prepare = {
        scries[init] = initPosts
        holdScry = { if (it == "notes/v0/notebooks") 2_000 else 0 }
    }) { repo ->
        until("the pass's last read") { ship.scried.any { it == "notes/v0/notebooks" } }
        until("the stream") { streams() == 1 }
        delay(200)
        repo.forceReconnect()
        delay(100)
        ship.emit(dmFact("~bus/170141184508", "still here", 3_000))
        until("the pass over") { db.messages().getOne("~bus", "~bus/170141184508") != null }
        delay(1_000)
        assertEquals(1, streams())
    }

    // The stream often died while the app was suspended, and the loop sat
    // in a backoff the return could not cut short.
    @Test
    fun `back in the app, a backoff does not keep the stream waiting`() = started(prepare = {
        scries[init] = initPosts
    }) { repo ->
        until("the stream") { streams() >= 1 }
        ship.refuseStream = true
        ship.endStreams()
        until("a refused reconnect") { streams() >= 2 }
        ship.refuseStream = false
        val before = streams()
        val t0 = System.currentTimeMillis()
        repo.forceReconnect()
        until("the stream again") { streams() > before }
        val took = System.currentTimeMillis() - t0
        assertTrue(took < 1_500, "took ${took}ms")
    }

    // On every connect the directory is read whole. A nickname a peer
    // removed went from the ship but stayed here for good: the merge
    // kept it, and an empty book row written after the directory's
    // could stand over the directory's own.
    @Test
    fun `a nickname removed while away is gone after the connect, and a book name still wins`() = runBlocking<Unit> {
        db.contacts().upsertAll(listOf(
            io.nisfeb.talon.data.ContactEntity("~bus", nickname = "Bus", bio = "old", avatarUrl = null),
            io.nisfeb.talon.data.ContactEntity("~nec", nickname = "Nec", bio = null, avatarUrl = null),
            io.nisfeb.talon.data.ContactEntity("~wex", nickname = "Wex", bio = null, avatarUrl = null),
        ))
        started(prepare = {
            scries["groups-ui/v6/init-posts/10/10"] = initPosts
            scries["contacts/v1/directory"] = """{"~bus":{"status":{"type":"text","value":"here"}},"~nec":{}}"""
            // ~bus in the book with an empty page; ~nec with our own name for
            // them; ~wex only in the book, with nothing known of them.
            scries["contacts/v1/book"] = """{"~bus":[{},{}],"~nec":[{},{"nickname":{"type":"text","value":"Necky"}}],"~wex":[{},{}]}"""
        }) { _ ->
            until("the directory read") { db.contacts().get("~bus")?.status == "here" }
            val bus = db.contacts().get("~bus")!!
            assertNull(bus.nickname, "removed by them")
            assertNull(bus.bio)
            assertEquals("Necky", db.contacts().get("~nec")?.nickname, "our own name for them")
            assertEquals("Wex", db.contacts().get("~wex")?.nickname, "nothing known of them, so nothing changes")
        }
    }

    // ─── Tlon 12.3.0's N-1 policy: newer paths first, older ones behind ───

    // Each refusal reaches the stream before its PUT returns, as eyre's can:
    // the fallback was registered only once the PUT returned, so the walk
    // stopped at /v5 now and then (the startup flake).
    @Test
    fun `an older ship's activity and groups subscriptions walk back to what it has`() = started(prepare = {
        refuseWatch = { w -> if (w == "activity/v6" || w == "activity/v5" || w == "groups/v3/groups" || w == "groups/v1/foreigns") "no such path" else null }
        holdWatchAnswer = 300
    }) {
        until("activity on /v4") { "activity/v4" in ship.subscribed }
        until("groups on /v1") { "groups/v1/groups" in ship.subscribed }
        until("invites on /gangs/updates") { "groups/gangs/updates" in ship.subscribed }
        val activity = ship.subscribed.filter { it.startsWith("activity/") }
        assertEquals(listOf("activity/v6", "activity/v5", "activity/v4"), activity, "in turn")
    }

    @Test
    fun `a current ship is watched on the paths Tlon's client uses`() = started(prepare = {}) {
        until("subscriptions") { "groups/v3/groups" in ship.subscribed && "activity/v6" in ship.subscribed && "groups/v1/foreigns" in ship.subscribed }
        assertTrue(ship.subscribed.none { it == "activity/v5" || it == "groups/v1/groups" || it == "groups/gangs/updates" })
    }

    // "Notebook unread indicators": activity /v6 (12.1.0) has notebook
    // sources, whose unread is always ~ and whose count is their notes'.
    @Test
    fun `a notebook's unread notes are counted from activity v6`() = started(prepare = {
        scries["activity/v6/activity/full"] = """{"notebook/~bus/recipes":{"count":3,"notify-count":0,"recency":1000,"notify":false,"unread":null},
            "note/~bus/recipes/12":{"count":3,"notify-count":0,"recency":1000,"notify":false,"unread":null}}"""
    }) { repo ->
        until("the notebook's unread") { db.unreads().getOne("notes/~bus/recipes")?.count == 3 }
    }

    // A current ship is read where Tlon's client reads it (12.2.0's /v3
    // groups, /v10 init, the directory for our own card); the older paths,
    // which its N-1 policy lets it drop, are not asked. The tests above
    // give only the older ones, and pass: an older ship still loads.
    @Test
    fun `a current ship is read on the paths Tlon's client uses`() = started(prepare = {
        scries["groups-ui/v6/init-posts/10/10"] = initPosts
        scries["groups/v3/groups"] = """{"~bus/garden":{"meta":{"title":"The Garden"},"blob":null,
            "channels":{"chat/~bus/general":{"meta":{"title":"general"}}}}}"""
        scries["groups-ui/v10/init"] = """{"groups":{},"foreigns":{}}"""
        scries["contacts/v1/directory"] = """{"~zod":{"isContact":true,"contact":{"nickname":{"type":"text","value":"Zed"}},"mod":{}}}"""
    }) {
        until("the group") { db.groups().allGroups().any { it.flag == "~bus/garden" } }
        until("our own card") { db.contacts().get("~zod")?.nickname == "Zed" }
        assertTrue("groups/v2/groups" !in ship.scried, "${ship.scried}")
        assertTrue("contacts/v1/self" !in ship.scried, "ours came with the directory: ${ship.scried}")
    }

    // A foreigns-1 fact (desk/app/groups.hoon gives one on /v1/foreigns
    // where it gives the gang on /gangs/updates): someone invited us.
    @Test
    fun `an invite heard on v1 foreigns is shown and announced`() = started(prepare = {
        scries["groups-ui/v10/init"] = """{"groups":{},"foreigns":{}}"""
    }) { repo ->
        val announced = java.util.concurrent.CopyOnWriteArrayList<String>()
        repo.groupInviteListener = { announced += it.flag }
        until("a first read of invites") { repo.invitesFlow.value != null }
        val foreign = """{"invites":[{"flag":"~bus/garden","time":1,"from":"~bus","token":null,"note":null,"preview":null,"valid":true}],
            "lookup":null,"preview":{"meta":{"title":"The Garden","description":"","image":"","cover":""},"member-count":3,"privacy":"secret"},
            "progress":null,"token":null}"""
        ship.scries["groups-ui/v10/init"] = """{"groups":{},"foreigns":{"~bus/garden":$foreign}}"""
        repo.applyEvent(kotlinx.serialization.json.Json.parseToJsonElement("""{"id":9,"response":"diff","json":{"~bus/garden":$foreign}}"""))
        until("the invite") { repo.invitesFlow.value?.any { it.flag == "~bus/garden" && it.title == "The Garden" } == true }
        until("its announcement") { "~bus/garden" in announced }
    }

    // ─── what the newer paths may cost (rc9 felt slower) ─────────────

    @Test
    fun `a newer path that times out is not followed by the older one`() = started(prepare = {
        loseScry = { p -> if (p == "groups/v3/groups") kotlinx.io.IOException("Request timeout has expired") else null }
        scries["groups/v2/groups"] = """{"~bus/garden":{"meta":{"title":"The Garden"},"channels":{}}}"""
    }) {
        until("the groups read was tried") { "groups/v3/groups" in ship.scried }
        delay(500)
        assertTrue("groups/v2/groups" !in ship.scried, "a busy ship asked twice: ${ship.scried}")
    }

    @Test
    fun `an older ship's missing path is asked once a session, not every time`() = started(prepare = {
        scries["groups/v2/groups"] = """{"~bus/garden":{"meta":{"title":"The Garden"},"channels":{}}}"""
        scries["groups/v2/groups/~bus/garden"] = """{"meta":{"title":"The Garden"},"channels":{},"seats":{},"roles":{},"admins":[],
            "admissions":{"privacy":"public","banned":{"ships":[],"ranks":[]},"pending":{},"requests":{},"tokens":{},"referrals":{},"invited":{}}}"""
    }) { repo ->
        until("the groups") { db.groups().allGroups().any { it.flag == "~bus/garden" } }
        runCatching { repo.fetchAdminGroupsLive() }
        runCatching { repo.fetchAdminGroupsLive() }
        val newer = ship.scried.count { it.startsWith("groups/v3/groups") }
        assertEquals(1, newer, "the family asked once, the per-group reads included: ${ship.scried}")
    }

    // groups /v1/foreigns: the invites alone. The groups-ui init it was read
    // from is the ship's largest scry, read whole at each start for them.
    @Test
    fun `invites are read from the foreigns alone, not the whole init`() = started(prepare = {
        scries["groups/v1/foreigns"] = """{"~bus/garden":{"invites":[{"flag":"~bus/garden","time":1,"from":"~bus","token":null,"note":null,"preview":null,"valid":true}],
            "lookup":null,"preview":{"meta":{"title":"The Garden","description":"","image":"","cover":""},"member-count":3,"privacy":"secret"},
            "progress":null,"token":null}}"""
    }) { repo ->
        until("the invite") { repo.invitesFlow.value?.any { it.flag == "~bus/garden" } == true }
        assertTrue(ship.scried.none { it.startsWith("groups-ui/") && it.endsWith("/init") }, "${ship.scried}")
    }

    // One PUT per event made each fact cost the ship a second event.
    @Test
    fun `a run of facts is acked in one request, not one each`() = started(prepare = {}) {
        until("subscriptions") { ship.subscribed.isNotEmpty() }
        delay(300)
        val before = ship.acked.size
        repeat(30) { ship.emit("""{"nothing":$it}""") }
        until("the run acked") { ship.acked.size > before }
        delay(500)
        assertTrue(ship.acked.size - before <= 2, "${ship.acked.size - before} acks for 30 facts")
    }

    // One PUT per subscription was an event on the ship for each, on
    // every connect.
    @Test
    fun `a connect's subscriptions go to the ship in one request`() = started(prepare = {}) {
        // chat, channels, activity, contacts, groups, presence, DM requests, group invites
        until("subscriptions") { ship.subscribed.size >= 8 }
        assertEquals(8, ship.subscribePuts.first(), "the first carried them all: ${ship.subscribePuts}")
    }

    // Fifty posts from every channel, on every launch, a full store or not.
    @Test
    fun `a launch with recent history kept reads ten a channel, not fifty`() = runBlocking<Unit> {
        db.messages().upsertWithMedia(db.messageMedia(), io.nisfeb.talon.data.MessageEntity("~bus", "~bus/170.141.184", "~bus", io.nisfeb.talon.util.nowMs() - 60_000, "hi", "/chat"))
        ship.scries[init] = initPosts
        started(prepare = {}) { repo ->
            until("the progress bar clears") { !repo.bootstrapping.value }
            delay(500)
            assertTrue(ship.scried.none { "init-posts/50" in it }, "${ship.scried}")
        }
    }

    @Test
    fun `a first launch reads fifty a channel`() = started(prepare = { scries[init] = initPosts }) { repo ->
        until("the deep pass") { ship.scried.any { "init-posts/50" in it } }
    }

    // A dropped stream read the notebook list again, and each loop of a
    // reconnect storm with it; then every reconnect was a new channel that
    // watched each notebook again. Eyre keeps the channel and its watches.
    @Test
    fun `a dropped stream resumes its channel, watching and reading nothing again`() = started(prepare = {
        scries[init] = initPosts
        scries["notes/v0/notebooks"] = """[{"flagName":"recipes","host":"~bus","notebook":{"title":"Recipes","id":7,"rootFolderId":8,
            "createdBy":"~bus","createdAt":1784592399,"updatedAt":1784592399,"updatedBy":"~bus"},"visibility":"private"}]"""
    }) { repo ->
        until("the notebook watched") { "notes/v0/notes/~bus/recipes/stream" in ship.subscribed }
        until("the progress bar clears") { !repo.bootstrapping.value }
        val lists = ship.scried.count { it == "notes/v0/notebooks" }
        val subs = ship.subscribed.size
        val before = streams()
        ship.endStreams()
        until("the stream again") { streams() > before }
        kotlinx.coroutines.delay(500)
        assertEquals(subs, ship.subscribed.size, "nothing watched again")
        assertEquals(lists, ship.scried.count { it == "notes/v0/notebooks" }, "the list not read again")
        assertEquals(1, channelsStreamed().size, "the same channel")
    }

    // ~ricsul, too busy to send its keepalives, cut every stream at 45 s.
    // Each reconnect was a new channel, and on a ship that slow the outage
    // always looked long, so the whole pass ran too: forty requests, the
    // unread scry among them, until the ship could do nothing else.
    @Test
    fun `a stream broken minutes after the last pass resumes without the whole pass`() = started(prepare = {
        scries[init] = initPosts
    }) { repo ->
        until("the progress bar clears") { !repo.bootstrapping.value }
        until("the unread scry") { ship.scried.any { "activity/full" in it } }
        val unreadReads = ship.scried.count { "activity/full" in it }
        val before = streams()
        repo.ageForTest(byMs = 5 * 60_000L, heardMs = 10 * 60_000L)
        ship.endStreams()
        until("the stream again") { streams() > before }
        kotlinx.coroutines.delay(500)
        assertEquals(unreadReads, ship.scried.count { "activity/full" in it }, "the unread scry not run again")
        assertEquals(1, channelsStreamed().size, "the same channel")
    }

    // The resumed stream asks eyre to start after the last event applied:
    // eyre acks everything up to it and replays the rest.
    @Test
    fun `a resumed stream starts after the last event applied`() = started(prepare = {
        scries[init] = initPosts
    }) { repo ->
        until("the progress bar clears") { !repo.bootstrapping.value }
        until("the stream") { streams() >= 1 }
        ship.emit(dmFact("~bus/170141184509", "the last one heard", 4_000))
        until("it applied") { db.messages().getOne("~bus", "~bus/170141184509") != null }
        val last = ship.lastEventId
        val before = streams()
        ship.endStreams()
        until("the stream again") { streams() > before }
        assertEquals(last.toString(), ship.streamsOpened.last().second)
    }

    // Eyre reaps a channel twelve hours after its stream: a stream asked
    // for on it is a 404. That is a long outage, read whole.
    @Test
    fun `a channel the ship reaped is replaced, every watch and the whole read`() = started(prepare = {
        scries[init] = initPosts
    }) { repo ->
        until("the progress bar clears") { !repo.bootstrapping.value }
        until("the unread scry") { ship.scried.any { "activity/full" in it } }
        val unreadReads = ship.scried.count { "activity/full" in it }
        val subs = ship.subscribed.size
        repo.ageForTest(byMs = 5 * 60_000L, heardMs = 10 * 60_000L)
        ship.reap()
        until("the unread scry again") { ship.scried.count { "activity/full" in it } > unreadReads }
        until("watched again") { ship.subscribed.size >= 2 * subs }
        until("a new channel") { channelsStreamed().size == 2 }
    }

    // A clog while the stream was down, or an agent's upgrade, drops a
    // subscription. Resumed, the channel would go on without it for good;
    // a new channel for it watched everything again and read everything.
    // Tlon's client watches that one path again, on the same channel.
    @Test
    fun `a subscription the ship drops is watched again on the same channel, and what it carried is read`() = started(prepare = {
        scries[init] = initPosts
        answerScry = { p -> if (p.startsWith("groups-ui/v11/changes/")) changes else null }
    }) { repo ->
        until("the progress bar clears") { !repo.bootstrapping.value }
        until("the stream") { streams() >= 1 }
        val subs = ship.subscribed.size
        ship.quit("channels/v4")
        until("watched again") { ship.subscribed.count { it == "channels/v4" } == 2 }
        until("what it carried read") { ship.scried.any { it.startsWith("groups-ui/v11/changes/") } }
        until("its post") { db.messages().getOne("chat/~bus/general", "170141184511") != null }
        kotlinx.coroutines.delay(500)
        assertEquals(subs + 1, ship.subscribed.size, "that watch alone")
        assertEquals(1, channelsStreamed().size, "the same channel")
        assertEquals(1, ship.scried.count { "init-posts/10" in it }, "not the whole read")
    }

    // Dropped again the moment it is watched again: a loop, not an upgrade.
    @Test
    fun `a subscription dropped again at once brings a new channel and the whole read`() = started(prepare = {
        scries[init] = initPosts
    }) { repo ->
        until("the progress bar clears") { !repo.bootstrapping.value }
        until("the unread scry") { ship.scried.any { "activity/full" in it } }
        until("the stream") { streams() >= 1 }
        val unreadReads = ship.scried.count { "activity/full" in it }
        val first = ship.subIds.getValue("activity/v6")
        ship.quit("activity/v6")
        until("watched again") { ship.subIds.getValue("activity/v6") != first }
        until("its unreads read") { ship.scried.count { "activity/full" in it } > unreadReads }
        ship.quit("activity/v6")
        until("a new channel") { channelsStreamed().size == 2 }
    }

    // A watch lost on the way, not refused: a resumed channel watches
    // nothing again, so kept, it went without that watch (live posts,
    // unreads) on every later resume until the app restarted.
    @Test
    fun `a dropped subscription whose watch again is lost brings a new channel that has it`() = started(prepare = {
        scries[init] = initPosts
    }) { repo ->
        until("the progress bar clears") { !repo.bootstrapping.value }
        until("the stream") { streams() >= 1 }
        val once = java.util.concurrent.atomic.AtomicBoolean(true)
        ship.loseWatch = { w -> if (w == "channels/v4" && once.getAndSet(false)) java.io.IOException("lost") else null }
        ship.quit("channels/v4")
        until("a new channel") { channelsStreamed().size == 2 }
        until("watched on it") { ship.subscribed.count { it == "channels/v4" } == 2 }
        assertTrue(!once.get(), "the watch again was tried, and lost")
    }

    @Test
    fun `a notebook watch lost on a new channel gives that channel up for one with it`() = started(prepare = {
        scries[init] = initPosts
        scries["notes/v0/notebooks"] = NOTEBOOKS
        val once = java.util.concurrent.atomic.AtomicBoolean(true)
        loseWatch = { w -> if (w == RECIPES && once.getAndSet(false)) java.io.IOException("lost") else null }
    }) { _ ->
        until("the notebook watched") { RECIPES in ship.subscribed }
        until("a stream on the new channel") { channelsPut().size == 2 && channelsStreamed().lastOrNull() == channelsPut().last() }
        assertEquals(2, channelsPut().size, "a second channel: ${channelsPut()}")
        // The stream opens with the subscribe PUT, so the poke answers of
        // the pass reach it (review H8): the channel given up had one too,
        // dropped with it. The one that stays is on the channel with
        // every watch.
        assertEquals(channelsPut().last(), channelsStreamed().last(), "the stream is the one with every watch")
    }

    // The drain a reconnect launched on the side, failing, dropped drainJob
    // while the sleeping retry lived on: each reconnect on a slow ship added
    // a retry chain, every one of them asking the ship again.
    @Test
    fun `reconnects on a slow ship keep one retry going, not one each`() = started(prepare = {
        scries[init] = initPosts
    }) { repo ->
        until("the progress bar clears") { !repo.bootstrapping.value }
        until("the stream") { streams() >= 1 }
        // Nothing reaches the ship, so nothing it takes wakes the drain early.
        ship.lose = { java.io.IOException("Request timeout has expired") }
        fun tries() = ship.attempted.count { it.app == "chat" }
        repo.send("~bus", "are you there")
        until("the send tried") { tries() >= 1 }
        repeat(3) {
            val before = tries()
            val s = streams()
            ship.endStreams()
            until("the stream again") { streams() > s }
            until("the retry the reconnect woke") { tries() > before }
        }
        // The one that tried hands over to its next and ends; an orphan
        // sleeps a backoff of a second or more.
        kotlinx.coroutines.delay(300)
        assertEquals(1, repo.drainsAliveForTest, "retry chains")
    }

    // A watch lost on every channel (a ship timing every PUT out) gave
    // each up, and the next pass began 2 s later with a new channel and the
    // whole pass again, for as long as it lasted.
    @Test
    fun `a watch lost on every channel backs off`() = started(prepare = {
        scries[init] = initPosts
        scries["notes/v0/notebooks"] = NOTEBOOKS
        loseWatch = { w -> if (w == RECIPES) java.io.IOException("lost") else null }
    }) { _ ->
        until("the first channel given up") { channelsPut().size >= 2 }
        kotlinx.coroutines.delay(12_000)
        // 2 s, then 4, then 8, each jittered: two more at most in twelve
        // seconds, not one every one to three.
        assertTrue(channelsPut().size <= 4, "a new channel every few seconds: ${channelsPut().size}")
    }

    // The new channel's subscribe lost on the way: eyre never made it, so
    // its stream is a 404 and the channel is given up. The pass's later
    // watches (a notebook's here) made it on the ship after all, and it
    // was left there, watched and read by no one (review A1-5).
    @Test
    fun `a channel given up while the pass reads is ended on the ship`() = started(prepare = {
        scries[init] = initPosts
        scries["notes/v0/notebooks"] = NOTEBOOKS
        // The notebook's watch after the stream has asked.
        holdScry = { if (it == "notes/v0/notebooks") 500 else 0 }
        val once = java.util.concurrent.atomic.AtomicBoolean(true)
        loseWatch = { w -> if (w == "chat/v4" && once.getAndSet(false)) java.io.IOException("lost") else null }
    }) { _ ->
        until("a second channel") { channelsStreamed().size >= 2 }
        val first = channelsStreamed().first()
        assertTrue(RECIPES in ship.subscribed, "the pass watched the notebook on it")
        until("the first ended on the ship") { first in ship.deleted }
        assertEquals(1, ship.deleted.count { it == first }, "once")
    }

    // Its watch goes out before the stream opens, so a channel given up
    // here is replaced at once, as the notebook's above.
    @Test
    fun `a settings watch lost gives the channel up`() = runBlocking {
        val sync = SettingsSyncImpl(db = db, aiSettings = FakeAiSettings()).apply { attach(ship.channel) }
        ship.loseWatch = { java.io.IOException("lost") }
        sync.resubscribe()
        assertTrue(ship.channel.gone, "resumed, this channel would never watch settings again")
    }

    // A watch that is not the session's own (settings) still brings a new channel.
    @Test
    fun `a dropped watch the session did not make brings a new channel`() = started(prepare = {
        scries[init] = initPosts
    }) { repo ->
        until("the progress bar clears") { !repo.bootstrapping.value }
        until("the stream") { streams() >= 1 }
        ship.emit("""{"id":9999,"response":"quit"}""")
        until("a new channel") { channelsStreamed().size == 2 }
    }

    // A reconnect read the newest ten of every chat again, all of them,
    // and a busy chat with more than ten while away kept a gap. /changes
    // has everything since the last read, and nothing else.
    @Test
    fun `a reconnect reads what changed since the last read, not ten of every chat`() = started(prepare = {
        scries[init] = initPosts
        answerScry = { p -> if (p.startsWith("groups-ui/v11/changes/")) changes else null }
    }) { repo ->
        val began = System.currentTimeMillis()
        connected(repo)
        repo.ageForTest(byMs = 5 * 60_000L, heardMs = 10 * 60_000L)
        ship.reap()
        until("changes read") { ship.scried.any { it.startsWith("groups-ui/v11/changes/") } }
        until("its post") { db.messages().getOne("chat/~bus/general", "170141184511") != null }
        assertEquals(1, ship.scried.count { "init-posts/10" in it }, "init-posts once, at sign-in")
        // Since the first read began, less the overlap for clocks that differ.
        val asked = ship.scried.first { it.startsWith("groups-ui/v11/changes/") }.removePrefix("groups-ui/v11/changes/")
        val m = Regex("""~(\d{4})\.(\d{1,2})\.(\d{1,2})\.\.(\d{2})\.(\d{2})\.(\d{2})""").matchEntire(asked)
        assertNotNull(m, asked)
        val (y, mo, d, h, mi, se) = m.destructured
        val sinceMs = java.time.ZonedDateTime.of(y.toInt(), mo.toInt(), d.toInt(), h.toInt(), mi.toInt(), se.toInt(), 0, java.time.ZoneOffset.UTC)
            .toInstant().toEpochMilli()
        assertTrue(sinceMs in (began - 5 * 60_000L - 2_000L)..(began - 5 * 60_000L + 30_000L), "since $asked against $began")
    }

    // Eyre makes a channel on any PUT to one it does not hold, empty. The
    // last acks, or a message sent while the stream was down, beat the
    // resume's GET to a channel the ship had reaped and made it again: the
    // resume found it, and nothing ever came down it (CI, 2026-11-07).
    @Test
    fun `a channel the ship reaped is not made again by what was sent before the resume asked`() = started(prepare = {
        scries[init] = initPosts
    }) { repo ->
        connected(repo)
        val old = channelsPut().single()
        val from = ship.requests.size
        ship.reap()
        repo.send("~bus", "while it was gone")
        until("a new channel") { channelsPut().size >= 2 }
        until("the message, on it") { ship.pokesTo("chat").any { "while it was gone" in it.json.toString() } }
        val after = ship.requests.drop(from)
        assertTrue(after.none { it == "PUT /~/channel/$old" }, "the reaped channel was made again: $after")
    }

    // An older ship has no /changes: init-posts, as before, and the newer
    // paths are not asked again on every reconnect.
    @Test
    fun `a ship without changes reads ten a chat, and is asked for changes once`() = started(prepare = {
        scries[init] = initPosts
    }) { repo ->
        connected(repo)
        repeat(2) { n ->
            repo.ageForTest(byMs = 5 * 60_000L, heardMs = 10 * 60_000L)
            ship.reap()
            until("init-posts again") { ship.scried.count { "init-posts/10" in it } == n + 2 }
        }
        assertEquals(1, ship.scried.count { it.startsWith("groups-ui/v11/changes/") }, "${ship.scried}")
        assertEquals(1, ship.scried.count { it.startsWith("groups-ui/v8/changes/") })
        // Nor /heads: what init-posts has still loads, and it is asked once.
        delay(500)
        assertEquals(1, ship.scried.count { "v4/heads" in it }, "${ship.scried}")
    }

    // A /changes read that does not come back is a busy ship: init-posts
    // on top of it would only add to the load.
    @Test
    fun `a changes read that times out is not followed by init-posts`() = started(prepare = {
        scries[init] = initPosts
        loseScry = { p -> if (p.startsWith("groups-ui/v11/changes/")) java.io.IOException("timed out") else null }
    }) { repo ->
        connected(repo)
        repo.ageForTest(byMs = 5 * 60_000L, heardMs = 10 * 60_000L)
        ship.reap()
        until("changes asked") { ship.scried.any { it.startsWith("groups-ui/v11/changes/") } }
        until("the unread scry again") { ship.scried.count { "activity/full" in it } >= 2 }
        kotlinx.coroutines.delay(500)
        assertEquals(1, ship.scried.count { "init-posts/10" in it }, "${ship.scried}")
        assertTrue(ship.scried.none { it.startsWith("groups-ui/v10/changes/") }, "nor an older path")
    }

    // Eyre ties a channel to the login that made it, and refuses it (403)
    // to any other: retried, it is refused for good. A new one, after the
    // backoff a lapsed login needs.
    @Test
    fun `a channel refused to this login is replaced`() = runBlocking<Unit> {
        ship.scries[init] = initPosts
        val repo = TlonChatRepo(db)
        repo.start(UrbitSession(ship.http, ship.session).apply { tryRestore("~zod") })
        try {
            withTimeout(25_000) {
                connected(repo)
                ship.forbid()
                runCatching { withTimeout(20_000) { while (channelsStreamed().size < 2) delay(50) } }
                    .onFailure { error("never saw a new channel: ${ship.streamsOpened}") }
                val refused = ship.streamsOpened.count { it.first == channelsStreamed().first() }
                kotlinx.coroutines.delay(1_000)
                assertEquals(refused, ship.streamsOpened.count { it.first == channelsStreamed().first() }, "not asked again")
            }
        } finally {
            repo.stopAndJoinForTest()
        }
    }

    // A lapsed login (eyre forgot its cookie, as on a restart) has every
    // channel refused, a new one too. Chat said nothing, and the refusal
    // came back as a plain "gone": a new channel and a whole pass every
    // two seconds, for good (review A5-18).
    @Test
    fun `a lapsed login says it is signed out and stops asking until told to`() = started(prepare = {
        scries[init] = initPosts
    }) { repo ->
        connected(repo)
        assertTrue(!repo.signedOut.value)
        ship.signedOut = true
        ship.endStreams()
        until("signed out") { repo.signedOut.value }
        val asked = ship.requests.size
        delay(3_500)
        assertEquals(emptyList(), ship.requests.drop(asked), "nothing asked of the ship meanwhile")
        repo.forceReconnect()
        until("asked once more") { ship.requests.size > asked }
        delay(1_000)
        assertEquals(listOf("PUT"), ship.requests.drop(asked).map { it.substringBefore(' ') }, "a new channel's subscribe, and no pass")
        // The ship takes the login again: one more try brings chat back,
        // at once. Signed out, the debounce dropped a sign-in made within
        // 3 s of the refused try, and chat slept (B6-5).
        ship.signedOut = false
        repo.forceReconnect()
        until("no longer signed out") { !repo.signedOut.value }
        until("a stream on the new channel") { ship.streamsOpened.lastOrNull()?.first == channelsPut().last() && ship.subscribed.isNotEmpty() }
    }

    // B3-4: the stream flag is the app's. An old repo stopped again after a
    // ship switch marked the new repo's stream down, and the catch-up
    // worker, seeing no stream, retried for good.
    @Test
    fun `an old repo stopped again leaves the new repo's stream marked up`() = runBlocking<Unit> {
        ship.scries[init] = initPosts
        val health = io.nisfeb.talon.notify.NotificationHealth()
        fun session() = UrbitSession(ship.http, ship.session).apply { tryRestore("~zod") }
        val old = TlonChatRepo(db, notificationHealth = health).apply { start(session()) }
        old.stop()
        val new = TlonChatRepo(db, notificationHealth = health).apply { start(session()) }
        try {
            withTimeout(60_000) { until("the new stream") { health.sseConnected.value } }
            old.stop()
            assertTrue(health.sseConnected.value, "the old repo marked the new stream down")
        } finally {
            new.stop()
        }
        assertTrue(!health.sseConnected.value, "a started repo stopped marks it down")
    }

    // B5-5: every launch scanned the whole messages table for rows with
    // no search text, though writes fill their own. Once filled, it is
    // marked and not looked for again.
    @Test
    fun `rows with no search text are filled once and later launches do not look`() = runBlocking<Unit> {
        ship.scries[init] = initPosts
        db.messages().upsert(io.nisfeb.talon.data.MessageEntity("~bus", "~bus/170141184501", "~bus", 1, """[{"inline":["hi ~zod"]}]""", "/chat"))
        db.marks().put(io.nisfeb.talon.data.MarkEntity(io.nisfeb.talon.data.SEARCH_TEXT_EXTRAS_MARK, 1))
        db.messages().forgetLinkSearchText()
        suspend fun text() = db.messages().getOne("~bus", "~bus/170141184501")!!.searchText
        fun session() = UrbitSession(ship.http, ship.session).apply { tryRestore("~zod") }
        val first = TlonChatRepo(db).apply { start(session()) }
        try {
            until("filled and marked") { text() != null && db.marks().get(io.nisfeb.talon.data.SEARCH_TEXT_FILLED_MARK) != null }
        } finally { first.stopAndJoinForTest() }
        db.messages().forgetLinkSearchText()
        // Counted from here: the first launch can fill, mark and be stopped
        // before it ever streams, and "two streams" then never came (CI's
        // request dump, 2026-11-07).
        val streamed = streams()
        val next = TlonChatRepo(db).apply { start(session()) }
        try {
            until("the next launch's stream") { streams() > streamed }
            delay(500)
            assertNull(text(), "a later launch scanned for rows to fill")
        } finally { next.stopAndJoinForTest() }
    }

    private fun foreigns(vararg flags: String) = flags.joinToString(",", "{", "}") { f ->
        """"$f":{"invites":[{"flag":"$f","time":1,"from":"~bus","token":null,"note":null,"preview":null,"valid":true}],"lookup":null,""" +
            """"preview":{"meta":{"title":"$f","description":"","image":"","cover":""},"member-count":3,"privacy":"secret"},"progress":null,"token":null}"""
    }

    // An invite that came while the stream was down was listed and never
    // announced: every read of invites but a live fact was quiet (review
    // A5-9). The first read of a session stays quiet, as DM requests do.
    @Test
    fun `an invite that came while the stream was down is announced when it is back`() = started(prepare = {
        scries[init] = initPosts
        scries["groups/v1/foreigns"] = foreigns("~bus/garden")
    }) { repo ->
        val announced = java.util.concurrent.CopyOnWriteArrayList<String>()
        repo.groupInviteListener = { announced += it.flag }
        connected(repo)
        until("the first read of invites") { repo.invitesFlow.value?.any { it.flag == "~bus/garden" } == true }
        // While away, a long outage: a new channel and the whole pass.
        ship.scries["groups/v1/foreigns"] = foreigns("~bus/garden", "~nec/club")
        repo.ageForTest(byMs = 5 * 60_000L, heardMs = 10 * 60_000L)
        ship.reap()
        until("announced") { "~nec/club" in announced }
        until("watched again") { ship.subscribed.count { it == "groups/v1/foreigns" } == 2 }
        // The ship drops the invites watch: what came meanwhile is read.
        ship.scries["groups/v1/foreigns"] = foreigns("~bus/garden", "~nec/club", "~wex/den")
        ship.quit("groups/v1/foreigns")
        until("announced too") { "~wex/den" in announced }
        assertEquals(listOf("~nec/club", "~wex/den"), announced.toList(), "the one pending at launch stays quiet")
    }

    // Each invite heard read the whole foreigns list again. The fact is
    // the one group that moved, in the shape the scry gives.
    @Test
    fun `an invite heard on v1 foreigns is applied as it came, not read again`() = started(prepare = {
        scries["groups/v1/foreigns"] = "{}"
    }) { repo ->
        val announced = java.util.concurrent.CopyOnWriteArrayList<String>()
        repo.groupInviteListener = { announced += it.flag }
        until("a first read of invites") { repo.invitesFlow.value != null }
        val reads = ship.scried.count { it == "groups/v1/foreigns" }
        val foreign = """{"invites":[{"flag":"~bus/garden","time":1,"from":"~bus","token":null,"note":null,"preview":null,"valid":true}],
            "lookup":null,"preview":{"meta":{"title":"The Garden","description":"","image":"","cover":""},"member-count":3,"privacy":"secret"},
            "progress":null,"token":null}"""
        repo.applyEvent(kotlinx.serialization.json.Json.parseToJsonElement("""{"id":9,"response":"diff","json":{"~bus/garden":$foreign}}"""))
        until("the invite") { repo.invitesFlow.value?.any { it.flag == "~bus/garden" && it.title == "The Garden" } == true }
        until("its announcement") { "~bus/garden" in announced }
        assertEquals(reads, ship.scried.count { it == "groups/v1/foreigns" }, "not read again")

        // Joined: the host's answer, then done, and the invite goes.
        val done = foreign.replace("\"progress\":null", "\"progress\":\"done\"")
        repo.applyEvent(kotlinx.serialization.json.Json.parseToJsonElement("""{"id":10,"response":"diff","json":{"~bus/garden":$done}}"""))
        until("the invite gone") { repo.invitesFlow.value?.none { it.flag == "~bus/garden" } == true }
        assertEquals(1, announced.size, "announced once")
    }

    // Eyre answers each poke down the event stream, and the stream opened
    // only after the whole first pass: every poke made while the pass read
    // waited out its 15 s ack, and a refused one was taken as sent (review
    // H8, 2026-10-17). The notebook list, the pass's last read, is held,
    // so the queue's drain runs while the pass still reads.
    @Test
    fun `a poke made while the first pass reads hears the ship's answer, a refusal included`() = runBlocking<Unit> {
        val refused = "~zod/170141184506"
        val taken = "~zod/170141184507"
        for ((id, text, sent) in listOf(Triple(refused, "refused here", 5_000L), Triple(taken, "taken", 6_000L))) {
            db.messages().upsert(io.nisfeb.talon.data.MessageEntity("~bus", id, "~zod", sent, """[{"inline":["$text"]}]""", "/chat", status = "queued"))
        }
        started(prepare = {
            scries[init] = initPosts
            holdScry = { if (it == "notes/v0/notebooks") 30_000 else 0 }
            refuse = { if (it.app == "chat" && "refused here" in it.json.toString()) "not allowed" else null }
        }) { repo ->
            val t0 = System.currentTimeMillis()
            withTimeout(10_000) {
                while (db.messages().getOne("~bus", refused)?.status != "failed" || db.messages().getOne("~bus", taken)?.status != null) delay(50)
            }
            assertTrue(System.currentTimeMillis() - t0 < 10_000)
            assertTrue("notes/v0/notebooks" in ship.scried, "the pass was still reading: ${ship.scried}")
            assertEquals(2, ship.pokesTo("chat").size, "each answered, neither waited out")
            // A confirmed poke, which fails on silence, is answered as well.
            withTimeout(5_000) { repo.addContact("~nec") }
            assertTrue("~nec" in repo.bookContacts.value)
        }
    }

    // A post in flight when the last run was killed stayed "pending" with
    // no send of it running, and the refresh's purge deleted it (review M1).
    @Test
    fun `a post left in flight by the last run goes with the queue`() = runBlocking<Unit> {
        db.messages().upsert(io.nisfeb.talon.data.MessageEntity("chat/~bus/general", "local_1", "~zod", 5_000, """[{"inline":["mid-send"]}]""", "/chat", status = "pending"))
        started(prepare = {
            scries[init] = initPosts
            scries["channels/v4/chat/~bus/general/posts/newest/30/post"] = """{"posts":{}}"""
        }) { _ ->
            until("asked whether it landed, then sent again") { ship.pokesTo("channels").any { "mid-send" in it.json.toString() } }
            until("in flight again, until its echo") { db.messages().getOne("chat/~bus/general", "local_1")?.status == "pending" }
        }
    }

    // A DM in flight was stored as sent, so the next run never sent it
    // (review A1-6). Its id is its own: sent again, the ship takes it once.
    @Test
    fun `a DM left in flight by the last run goes with the queue`() = runBlocking<Unit> {
        db.messages().upsert(io.nisfeb.talon.data.MessageEntity("~bus", "~zod/170141184506", "~zod", 5_000, """[{"inline":["cut off"]}]""", "/chat", status = "pending"))
        started(prepare = { scries[init] = initPosts }) { _ ->
            until("sent again") { ship.pokesTo("chat").any { "cut off" in it.json.toString() } }
            until("sent") { db.messages().getOne("~bus", "~zod/170141184506")?.status == null }
            assertEquals(1, ship.pokesTo("chat").count { "cut off" in it.json.toString() })
        }
    }

    // Requeued at launch, it read "Your ship is slow. 1 queued" for the
    // whole first pass, which on a busy ship is minutes (review A1-9).
    @Test
    fun `a post requeued at launch is not called slow while the first pass reads`() = runBlocking<Unit> {
        db.messages().upsert(io.nisfeb.talon.data.MessageEntity("chat/~bus/general", "local_1", "~zod", 5_000, """[{"inline":["mid-send"]}]""", "/chat", status = "pending"))
        started(prepare = { holdScry = { if (it == init) 3_000 else 0 } }) { repo ->
            until("requeued") { db.messages().getOne("chat/~bus/general", "local_1")?.status == "queued" }
            until("the first pass reading") { init in ship.scried }
            assertNull(repo.shipSlow.first(), "the ship has not been asked")
        }
    }

    // A settings change the node did not answer went only with a new
    // channel's settings bootstrap: a resumed channel never sent it, and
    // the next bootstrap's ship-wins apply then wiped it (review H7).
    @Test
    fun `a settings change kept for the ship goes when the channel resumes, and a bootstrap keeps it`() = runBlocking<Unit> {
        val sync = SettingsSyncImpl(db = db, aiSettings = FakeAiSettings())
        ship.scries[init] = initPosts
        // The desk as the ship holds it, each settings poke taken into it.
        ship.answerSettingsDesk("""{"desk":{"folders":{"5":"{\"name\":\"From the ship\",\"sortOrder\":1}"}}}""")
        // Made before the session: no channel to send it on.
        val early = sync.createFolder("Early", 0)
        val repo = TlonChatRepo(db, settingsSync = sync)
        repo.start(UrbitSession(ship.http, ship.session).apply { tryRestore("~zod") })
        try {
            withTimeout(60_000) {
                connected(repo)
                // The settings read starts after the stream is open, and its
                // watch is its last step: the ship's desk is applied, the kept
                // folder applied again over it and sent. Before that the
                // folders are one list or the other, and a stream ended now
                // takes the acks of the pokes the read is waiting on.
                until("the settings watched") { "settings/desk/talon" in ship.subscribed }
                until("the early folder sent") { ship.pokesTo("settings").any { "\"entry-key\":\"$early\"" in it.json.toString() } }
                assertEquals(setOf("From the ship", "Early"), db.folders().streamFolders().first().map { it.name }.toSet())
                ship.lose = { if (it.app == "settings") java.io.IOException("lost") else null }
                sync.setNotifyLevel("~bus", io.nisfeb.talon.data.NotifyLevel.NONE)
                ship.lose = { null }
                val before = streams()
                ship.endStreams()
                until("the stream again") { streams() > before }
                until("the kept change sent") { ship.pokesTo("settings").any { "~bus" in it.json.toString() } }
                assertEquals(1, channelsStreamed().size, "resumed, not a new channel")
                // Kept until the ship took it: its ack comes after the poke.
                until("the outbox empty") { db.settingsOutbox().all().isEmpty() }
            }
        } finally {
            repo.stopAndJoinForTest()
        }
    }

    // postsReadMs was in memory only: a launch read init-posts' ten a
    // chat, opening a chat its newest fifty, and paging only below the
    // oldest kept, so a busy chat kept a hole between them for good
    // (review M14). The next launch reads what changed since.
    @Test
    fun `a launch reads what changed since the last run's read, not ten of every chat`() = runBlocking<Unit> {
        val began = System.currentTimeMillis()
        started(prepare = { scries[init] = initPosts }) { repo -> connected(repo) }
        started(prepare = { answerScry = { p -> if (p.startsWith("groups-ui/v11/changes/")) changes else null } }) { _ ->
            until("its post") { db.messages().getOne("chat/~bus/general", "170141184511") != null }
            assertEquals(1, ship.scried.count { "init-posts/10" in it }, "init-posts once, at the first launch: ${ship.scried}")
            val asked = ship.scried.first { it.startsWith("groups-ui/v11/changes/") }.removePrefix("groups-ui/v11/changes/")
            val m = Regex("""~(\d{4})\.(\d{1,2})\.(\d{1,2})\.\.(\d{2})\.(\d{2})\.(\d{2})""").matchEntire(asked)
            assertNotNull(m, asked)
            val (y, mo, d, h, mi, se) = m.destructured
            val sinceMs = java.time.ZonedDateTime.of(y.toInt(), mo.toInt(), d.toInt(), h.toInt(), mi.toInt(), se.toInt(), 0, java.time.ZoneOffset.UTC)
                .toInstant().toEpochMilli()
            assertTrue(sinceMs in (began - CHANGES_OVERLAP_MS - 2_000L)..(began - CHANGES_OVERLAP_MS + 30_000L), "since $asked against $began")
        }
    }
}
