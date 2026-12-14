package io.nisfeb.talon.orrery

import io.nisfeb.talon.ui.parseIsoUtc
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Pure logic and JSON parsers for Orrery v157 integrations:
 * pre-meeting prep dossiers, radar, server-side search results,
 * proactive pause state, and chained `waiting` actions.
 */
class OrreryV157Test {
    private fun at(iso: String) = parseIsoUtc(iso)!!
    private fun obj(json: String): JsonObject = Json.parseToJsonElement(json).jsonObject
    private val now = at("2026-12-14T14:00:00Z")

    @Test
    fun `isUpcomingSituation matches upcoming and active situations only`() {
        val state = obj(
            """{"bodies":[
            {"id":"situation/upcoming","kind":"situation","name":"Q4 review","attrs":{"starts":"2026-12-14T18:00:00Z","ends":"2026-12-14T19:00:00Z"}},
            {"id":"situation/active","kind":"situation","name":"Now","attrs":{"starts":"2026-12-14T13:30:00Z","ends":"2026-12-14T14:30:00Z"}},
            {"id":"situation/past","kind":"situation","name":"Yesterday","attrs":{"starts":"2026-12-13T10:00:00Z","ends":"2026-12-13T11:00:00Z"}},
            {"id":"situation/closed","kind":"situation","name":"Cancelled","attrs":{"starts":"2026-12-15T10:00:00Z","status":"closed"}},
            {"id":"situation/no-start","kind":"situation","name":"Ongoing","attrs":{"status":"open"}},
            {"id":"activity/fencing","kind":"activity","name":"Fencing","attrs":{"next":"2026-12-14T18:00:00Z"}},
            {"id":"person/alice","kind":"person","name":"Alice","attrs":{}}
            ]}""",
        )
        val byId = orreryItems(state).associateBy { it.id }
        assertTrue(isUpcomingSituation(byId.getValue("situation/upcoming"), now))
        assertTrue(isUpcomingSituation(byId.getValue("situation/active"), now))
        assertFalse(isUpcomingSituation(byId.getValue("situation/past"), now))
        assertFalse(isUpcomingSituation(byId.getValue("situation/closed"), now))
        assertFalse(isUpcomingSituation(byId.getValue("situation/no-start"), now))
        assertFalse(isUpcomingSituation(byId.getValue("activity/fencing"), now))
        assertFalse(isUpcomingSituation(byId.getValue("person/alice"), now))
    }

    @Test
    fun `chained waiting action helpers and notifications`() {
        val waiting = OrreryAction(
            id = "a2",
            kind = "task",
            title = "Schedule inspection",
            payload = obj("""{"depends_on":"a1","priority":"high"}"""),
            about = listOf("situation/roof"),
            due = "2026-12-14T12:00:00Z",
            status = "waiting",
            by = "template",
        )
        val waitingBare = waiting.copy(id = "a3", payload = obj("""{}"""))
        val proposed = waiting.copy(id = "a1", status = "proposed")

        assertTrue(waiting.isWaiting)
        assertEquals("a1", waiting.dependsOn)
        assertEquals("Waiting on a1", waitingBadgeText(waiting.dependsOn))
        assertEquals("Waiting", waitingBadgeText(waitingBare.dependsOn))
        assertEquals("Waiting", waitingBadgeText("   "))
        assertFalse(waiting.markable, "waiting actions cannot be marked high/snoozed")
        assertFalse(waiting.lateAt(now), "waiting actions are never late-nagged")

        // Notifications only raise for proposed actions, never waiting.
        val baseline = diffActionNotifications(emptyList(), null)
        val news = diffActionNotifications(listOf(waiting, proposed), baseline.seen)
        assertEquals(listOf("a1"), news.raise.map { it.id })

        // OPEN_STATUSES & answerShown treat waiting as open and before proposed/approved.
        assertTrue("waiting" in OrreryRepo.OPEN_STATUSES)
        assertFalse(answerShown(waiting, "dismissed"))
        assertTrue(answerShown(null, "dismissed"))
        assertTrue(answerShown(proposed, "waiting"))
        assertFalse(answerShown(waiting, "proposed"))
    }

    @Test
    fun `prepDossierOf parses participants, owe_them, waiting_on_them, and open_actions`() {
        val raw = obj(
            """{
            "id":"situation/q4-review",
            "name":"Q4 review",
            "kind":"situation",
            "starts":"2026-12-14T18:00:00Z",
            "ends":"2026-12-14T19:00:00Z",
            "location":{"ref":"place/hq"},
            "participants":[
                {"id":"person/alice","name":"Alice","kind":"person","relationship":"colleague","status":"travelling","employer":"Acme","recent":[]}
            ],
            "owe_them":[
                {"kind":"needs","title":"Bring Q4 numbers"},
                {"id":"a1","kind":"task","title":"Send slides","status":"approved","due":"2026-12-14T17:00:00Z"}
            ],
            "waiting_on_them":[
                {"subject":"situation/q4-review","value":{"ref":"person/alice"},"since":"2026-12-10T12:00:00Z"},
                {"subject":"situation/q4-review","value":"budget sign-off","since":"2026-12-11T12:00:00Z"}
            ],
            "open_actions":[
                {"id":"a1","kind":"task","title":"Send slides","status":"approved","due":"2026-12-14T17:00:00Z"},
                {"id":"a2","kind":"task","title":"Send notes after","status":"waiting","due":null}
            ]
            }""",
        )
        val prep = assertNotNull(prepDossierOf(raw))
        assertEquals("situation/q4-review", prep.id)
        assertEquals("Q4 review", prep.name)
        assertEquals("place/hq", prep.location)
        assertEquals(1, prep.participants.size)
        assertEquals(PrepParticipant("person/alice", "Alice", "person", "colleague", "travelling", "Acme"), prep.participants.single())
        assertEquals(2, prep.oweThem.size)
        assertNull(prep.oweThem[0].id)
        assertEquals("Bring Q4 numbers", prep.oweThem[0].title)
        assertEquals(2, prep.waitingOnThem.size)
        assertEquals("person/alice", prep.waitingOnThem[0].ref)
        assertNull(prep.waitingOnThem[1].ref)
        assertEquals("budget sign-off", prep.waitingOnThem[1].value)
        assertEquals(listOf("a1", "a2"), prep.openActions.map { it.id })
        assertEquals("waiting", prep.openActions[1].status)
        assertFalse(prep.isEmpty)

        assertNull(prepDossierOf(obj("""{}""")))
        assertTrue(prepDossierOf(obj("""{"id":"situation/empty","name":"Empty"}"""))!!.isEmpty)
    }

    @Test
    fun `radarOf parses all four sections and counts them`() {
        val raw = obj(
            """{
            "stale_waiting":[{"id":"situation/hoa","name":"HOA violation","waiting_on":"person/greg","since":"2026-12-01T12:00:00Z","days_threshold":7}],
            "stale_situations":[{"id":"situation/roof","name":"Roof repair","last_activity":"2026-11-20T12:00:00Z"}],
            "stale_tasks":[{"id":"a1","title":"Call plumber","last_change":"2026-12-02T12:00:00Z","due":null}],
            "upcoming_renewals":[{"id":"thing/infinitum-systems","name":"Infinitum Systems","kind":"thing","renews_on":"2026-12-20","amount":"$49.74","cadence":"yearly"}]
            }""",
        )
        val r = radarOf(raw)
        assertEquals(4, r.totalCount)
        assertFalse(r.isEmpty)
        assertEquals(RadarWaiting("situation/hoa", "HOA violation", "person/greg", "2026-12-01T12:00:00Z", 7), r.staleWaiting.single())
        assertEquals(RadarSituation("situation/roof", "Roof repair", "2026-11-20T12:00:00Z"), r.staleSituations.single())
        assertEquals(RadarTask("a1", "Call plumber", "2026-12-02T12:00:00Z", null), r.staleTasks.single())
        assertEquals(RadarRenewal("thing/infinitum-systems", "Infinitum Systems", "thing", "2026-12-20", "$49.74", "yearly"), r.upcomingRenewals.single())

        assertTrue(radarOf(obj("""{}""")).isEmpty)
    }

    @Test
    fun `queryResultOf parses bodies with match_in and waiting actions`() {
        val raw = obj(
            """{
            "query":"roof",
            "total_bodies":1,
            "total_actions":1,
            "bodies":[{"id":"situation/roof","kind":"situation","name":"Roof repair","aliases":["shingles"],"match_in":["name","needs"],"attrs":{"needs":"get quotes"}}],
            "actions":[{"id":"a2","kind":"task","title":"Book roofer","payload":{"depends_on":"a1"},"about":["situation/roof"],"due":null,"status":"waiting","by":"template","note":"","history":[]}]
            }""",
        )
        val q = queryResultOf(raw)
        assertEquals("roof", q.query)
        assertEquals(1, q.totalBodies)
        assertEquals(1, q.totalActions)
        assertEquals("situation/roof", q.bodies.single().item.id)
        assertEquals(listOf("name", "needs"), q.bodies.single().matchIn)
        assertEquals("get quotes", q.bodies.single().item.text("needs"))
        assertTrue(q.actions.single().isWaiting)
        assertEquals("a1", q.actions.single().dependsOn)
    }

    @Test
    fun `pauseStateOf and pauseStatusLine match orrery is-paused semantics`() {
        val timed = pauseStateOf(obj("""{"paused":false,"paused_until":"2026-12-14T16:00:00Z","ok":true}"""))
        assertFalse(timed.paused)
        assertTrue(timed.isActiveAt(now))
        assertFalse(timed.isActiveAt(at("2026-12-14T16:00:00Z")), "at exact boundary, +is-paused (gth u.pu now) is false")
        assertFalse(timed.isActiveAt(at("2026-12-14T16:01:00Z")))
        assertEquals("Paused until Mon 14 Dec 16:00", pauseStatusLine(timed, now, TimeZone.UTC, twentyFourHour = true))
        assertNull(pauseStatusLine(timed, at("2026-12-14T16:01:00Z"), TimeZone.UTC, twentyFourHour = true))

        val indefinite = pauseStateOf(obj("""{"paused":true,"paused_until":null,"ok":true}"""))
        assertTrue(indefinite.isActiveAt(now))
        assertEquals("Paused", pauseStatusLine(indefinite, now, TimeZone.UTC, twentyFourHour = true))

        val active = pauseStateOf(obj("""{"paused":false,"paused_until":null,"ok":true}"""))
        assertFalse(active.isActiveAt(now))
        assertNull(pauseStatusLine(active, now, TimeZone.UTC, twentyFourHour = true))
    }

    @Test
    fun `waitingBadgeText resolves prerequisite title, displayRef formats refs, and matchesSphere defaults to home`() {
        assertEquals("Waiting on Book plumber", waitingBadgeText("a1", "Book plumber"))
        assertEquals("Waiting on a1", waitingBadgeText("a1", ""))
        assertEquals("Waiting", waitingBadgeText(null, null))

        val alice = OrreryItem("person/alice-baker", "person", "Alice Baker", emptyList(), emptyMap())
        val byId = mapOf(alice.id to alice)
        assertEquals("Alice Baker", displayRef("person/alice-baker", byId, "person/me"))
        assertEquals("You", displayRef("person/me", byId, "person/me"))
        assertEquals("Greg Smith", displayRef("person/greg-smith", byId, "person/me"))
        assertEquals("budget sign-off", displayRef("budget sign-off", byId, "person/me"))

        val untagged = OrreryItem("thing/mower", "thing", "Mower", emptyList(), emptyMap())
        val workItem = OrreryItem(
            "situation/q4", "situation", "Q4", emptyList(),
            mapOf("sphere" to listOf(obj("""{"ref":"sphere/work"}"""))),
        )
        assertTrue(matchesSphere(untagged, "sphere/home"), "untagged items belong to sphere/home per lib/orrery.hoon")
        assertFalse(matchesSphere(untagged, "sphere/work"))
        assertTrue(matchesSphere(workItem, "sphere/work"))
        assertFalse(matchesSphere(workItem, "sphere/home"))
        assertTrue(matchesSphere(untagged, null))
    }
}
