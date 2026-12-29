package io.nisfeb.talon.ui

import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ComposeUiTest
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.engine.mock.respond
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.width
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.longClick
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.nisfeb.talon.data.AppDatabase
import io.nisfeb.talon.data.ContactEntity
import io.nisfeb.talon.data.MessageEntity
import io.nisfeb.talon.data.UnreadEntity
import io.nisfeb.talon.ui.screens.HomeScreen
import io.nisfeb.talon.ui.theme.TalonTheme
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The home page: its widgets fed from what is stored, each opening what
 * it shows, and the page's arrangement saved when it is changed.
 */
@OptIn(ExperimentalTestApi::class)
class HomeScreenTest {
    private val opened = mutableListOf<String>()
    private var layouts = mutableListOf<HomeLayout>()
    private var invitesOpened = 0
    private var chatsOpened = 0
    private var calendarOpened = 0
    private val calendarWrites = java.util.concurrent.CopyOnWriteArrayList<String>()

    private fun home(
        seed: suspend AppDatabase.() -> Unit = {},
        statuses: List<ContactEntity> = emptyList(),
        invites: List<String> = emptyList(),
        calendar: io.nisfeb.talon.calendar.CalendarRepo? = null,
        onInstallCalendar: (suspend () -> Result<Unit>)? = null,
        onTalk: (() -> Unit)? = null,
        backgroundImage: String = "",
        contacts: ContactMap = ContactMap.EMPTY,
        groupsKnown: Boolean = false,
        layout: HomeLayout = HomeLayout.DEFAULT,
        actions: List<NewAction> = emptyList(),
        onAnswerAction: ((String, Boolean) -> Unit)? = null,
        answerProblem: String? = null,
        /** A page's width, changeable under it, or null for the test window's own. */
        width: androidx.compose.runtime.MutableState<androidx.compose.ui.unit.Dp>? = null,
        /** The system's text size. */
        fontScale: Float = 1f,
        /** As in the app, where the sidebar or the bottom bar leads away and there is no arrow. */
        navRoot: Boolean = false,
        /** Handed the theme's colours, for a test that reads pixels. */
        scheme: (androidx.compose.material3.ColorScheme) -> Unit = {},
        block: ComposeUiTest.(AppDatabase) -> Unit,
    ) {
        val tmp = createTempDirectory(prefix = "talon-homepage-").toFile()
        val db = Room.databaseBuilder<AppDatabase>(File(tmp, "t.db").absolutePath)
            .setDriver(BundledSQLiteDriver()).fallbackToDestructiveMigration(dropAllTables = true).build()
        runBlocking { db.seed() }
        try {
            runComposeUiTest {
                setContent {
                    TalonTheme(darkTheme = false) {
                        scheme(androidx.compose.material3.MaterialTheme.colorScheme)
                        androidx.compose.runtime.CompositionLocalProvider(
                            androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(density.density, fontScale),
                            io.nisfeb.talon.ui.LocalNavRoot provides navRoot,
                        ) {
                        HomeScreen(
                            db = db, mail = null, contacts = contacts, ourShip = "~zod",
                            groupsKnown = groupsKnown,
                            calendar = calendar, onOpenCalendar = { calendarOpened++ }, onInstallCalendar = onInstallCalendar,
                            statuses = statuses, invites = invites,
                            onLayoutChanged = { layouts += it },
                            actions = actions, onOpenAction = { opened += "action:$it" },
                            onAnswerAction = onAnswerAction, answerProblem = answerProblem,
                            onOpenInvites = { invitesOpened++ },
                            onOpenConversation = { opened += it }, onOpenChats = { chatsOpened++ },
                            onOpenMailThread = {}, onOpenMail = {},
                            onTalk = onTalk,
                            backgroundImage = backgroundImage,
                            layout = layout,
                            modifier = if (width == null) androidx.compose.ui.Modifier else androidx.compose.ui.Modifier.width(width.value),
                        )
                        }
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

    private fun msg(whom: String, author: String, text: String, sent: Long) =
        MessageEntity(whom, "$author/$sent", author, sent, """[{"inline":["$text"]}]""", "/chat")

    private fun ComposeUiTest.shows(text: String) =
        onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    private val seeded: suspend AppDatabase.() -> Unit = {
        messages().upsert(msg("~bus", "~bus", "are you coming?", 1_000))
        messages().upsert(msg("~nec", "~nec", "old news", 500))
        unreads().upsert(UnreadEntity("~bus", count = 2, notifyCount = 1, recencyMs = 1_000))
    }

    /** A picture of one colour, kept where a chosen one would be. */
    private fun picture(rgb: Int): String {
        val f = File(createTempDirectory(prefix = "talon-picture-").toFile(), "p.png")
        val img = java.awt.image.BufferedImage(64, 64, java.awt.image.BufferedImage.TYPE_INT_RGB)
        img.createGraphics().apply { color = java.awt.Color(rgb); fillRect(0, 0, 64, 64); dispose() }
        javax.imageio.ImageIO.write(img, "png", f)
        return f.absolutePath
    }

    private fun assertNear(expected: androidx.compose.ui.graphics.Color, actual: androidx.compose.ui.graphics.Color, what: String) {
        val off = maxOf(kotlin.math.abs(expected.red - actual.red), kotlin.math.abs(expected.green - actual.green), kotlin.math.abs(expected.blue - actual.blue))
        assertTrue(off < 3f / 255f, "$what: expected $expected, was $actual")
    }

    // sneagan, 2026-11-06: the background picture is Home's too. In the
    // page's margin only the picture is; a widget and the greeting are
    // solid on it, so they read.
    @Test
    fun `the background picture is behind the page, with the widgets and greeting solid on it`() {
        var colors: androidx.compose.material3.ColorScheme? = null
        val red = androidx.compose.ui.graphics.Color(0xFFFF0000)
        home(backgroundImage = picture(0xFF0000), scheme = { colors = it }) {
            val root = onRoot().fetchSemanticsNode().boundsInRoot
            fun pixels() = onRoot().captureToImage().toPixelMap()
            fun margin() = pixels()[2, (root.height / 2).toInt()]
            waitUntil(timeoutMillis = 5_000) { margin() == red }
            val c = colors!!
            val px = pixels()
            val dp = density.density
            val mail = onNodeWithText("Mail").fetchSemanticsNode().boundsInRoot
            assertNear(
                c.surfaceVariant.copy(alpha = 0.30f).compositeOver(c.surface),
                px[(mail.left - 30 * dp).toInt(), mail.center.y.toInt()],
                "a widget, solid on the page",
            )
            val greeting = onNodeWithText("Good ", substring = true).fetchSemanticsNode().boundsInRoot
            assertNear(
                c.surface.copy(alpha = 0.9f).compositeOver(red),
                // In the pill's side padding, before the words.
                px[(greeting.left - 4 * dp).toInt(), greeting.center.y.toInt()],
                "the greeting's pill",
            )
        }
    }

    // 2026-12-24: on a phone the greeting takes two lines, and the
    // ends of a pill that tall curved in past the start of each line.
    @Test
    fun `a greeting of two lines starts on its backing, not on the picture beside it`() {
        var colors: androidx.compose.material3.ColorScheme? = null
        val red = androidx.compose.ui.graphics.Color(0xFFFF0000)
        home(
            backgroundImage = picture(0xFF0000), scheme = { colors = it }, onTalk = {},
            contacts = ContactMap(listOf(ContactEntity("~zod", nickname = "Jackson of the Long Name", bio = null, avatarUrl = null))),
            width = phone, navRoot = true,
        ) {
            waitUntil(timeoutMillis = 5_000) { onRoot().captureToImage().toPixelMap()[2, 200] == red }
            val px = onRoot().captureToImage().toPixelMap()
            val dp = density.density
            val greeting = onNodeWithText("Good ", substring = true).fetchSemanticsNode().boundsInRoot
            assertTrue(greeting.height > 50 * dp, "two lines: ${greeting.height}")
            val backing = colors!!.surface.copy(alpha = 0.9f).compositeOver(red)
            // Clear of the letters: at the words' left edge, above the first line and below the last.
            for (y in listOf(greeting.top + 2 * dp, greeting.bottom - 2 * dp)) {
                assertNear(backing, px[(greeting.left + 1 * dp).toInt(), y.toInt()], "behind the greeting's edge at $y")
            }
        }
    }

    @Test
    fun `with no picture the page is the theme's`() {
        home {
            waitForIdle()
            val root = onRoot().fetchSemanticsNode().boundsInRoot
            val margin = onRoot().captureToImage().toPixelMap()[2, (root.height / 2).toInt()]
            assertTrue(margin != androidx.compose.ui.graphics.Color(0xFFFF0000))
        }
    }

    // sneagan, 2026-10-17: "a button on the home screen next to good
    // morning that engages the voice assistant", with Archie's owl on it.
    @Test
    fun `Archie's owl beside the greeting starts a talk, where there is a card to talk on`() {
        var talks = 0
        home(onTalk = { talks++ }) {
            onNodeWithContentDescription("Talk to Archie").performClick()
            assertEquals(1, talks)
        }
        home {
            assertTrue(onAllNodesWithContentDescription("Talk to Archie").fetchSemanticsNodes().isEmpty(), "no card on this platform, no owl")
        }
    }

    @Test
    fun `the page greets the ship, and says what this ship does not have`() = home {
        assertTrue(shows("~zod") && shows("Good "), "a greeting by name")
        assertTrue(shows("This node has no mail app yet."))
        assertTrue(shows("Your node has no calendar."))
    }

    // ─── the default page: Today first ──────────────────────────────

    /** The page as it was stored before Today came first. */
    private val oldDefault = """{"widgets":[
        {"kind":"CLOCK","col":0,"row":0,"span":5,"rows":9},
        {"kind":"NEEDS","count":5,"col":0,"row":9,"span":5,"rows":6},
        {"kind":"MESSAGES","count":5,"col":5,"row":0,"span":7,"rows":5},
        {"kind":"MAIL","count":5,"col":5,"row":5,"span":7,"rows":4},
        {"kind":"CALENDAR","col":0,"row":15,"span":5,"rows":4},
        {"kind":"ASSISTANT","col":9,"row":9,"span":3,"rows":3},
        {"kind":"STATUS","visible":false,"count":5,"col":5,"row":9,"span":7,"rows":4}],
        "version":5}"""

    /** Where the first node reading [text] is, even where the page has scrolled it out of view. */
    private fun ComposeUiTest.top(text: String) = onAllNodesWithText(text)[0].fetchSemanticsNode().let {
        androidx.compose.ui.geometry.Rect(it.positionInRoot, androidx.compose.ui.geometry.Size(it.size.width.toFloat(), it.size.height.toFloat()))
    }

    @Test
    fun `a page with nothing stored opens on Today and Needs you`() = home {
        val today = top("Today")
        assertTrue(kotlin.math.abs(today.top - top("Needs you").top) < 2f, "Today and Needs you share the top row")
        assertTrue(top("Needs you").top < top("Chat").top, "Needs you above Chat")
        assertTrue(top("Chat").top < top("Mail").top, "Chat above Mail")
        assertTrue(top("Mail").top < top("Set a location").top, "Mail above the dial")
        assertTrue(today.left < top("Needs you").left, "Today at the left, the others at the right")
        // Page margin 16, panel padding 14, icon 16, gap 8: 54dp, with room.
        assertTrue(today.left < 70f * density.density, "Today starts at the page's left edge: ${today.left}")
    }

    // Seven chats wait on the owner. Chat is switched off so only the
    // Needs panel can show their names.
    private val seven = listOf("~bus", "~nec", "~wes", "~dev", "~tul", "~wel", "~ten")
    private val sevenWaiting: suspend AppDatabase.() -> Unit = {
        seven.forEachIndexed { i, w ->
            messages().upsert(msg(w, w, "hello", 1_000L + i))
            unreads().upsert(UnreadEntity(w, count = 1, notifyCount = 0, recencyMs = 1_000L + i))
        }
    }
    private fun needsCount(n: Int) = HomeLayout.DEFAULT.copy(
        widgets = HomeLayout.DEFAULT.widgets.map {
            when (it.kind) {
                HomeWidgetKind.NEEDS -> it.copy(count = n)
                HomeWidgetKind.MESSAGES -> it.copy(visible = false)
                else -> it
            }
        },
    )

    private fun ComposeUiTest.waiting() = seven.count { onAllNodesWithText(it).fetchSemanticsNodes().isNotEmpty() }

    @Test
    fun `the Needs panel shows as many rows as its count says and no more`() {
        for (n in listOf(3, 5)) {
            home(seed = sevenWaiting, layout = needsCount(n)) {
                waitUntil(timeoutMillis = 5_000) { waiting() > 0 }
                waitForIdle()
                assertEquals(n, waiting(), "a count of $n")
            }
        }
    }

    @Test
    fun `a page arranged before this change opens as it was`() = home(layout = HomeLayoutCodec.decode(oldDefault)) {
        val dial = top("Set a location")
        assertTrue(dial.top < top("Today").top, "the dial is above Today, as before")
        assertTrue(top("Chat").top < top("Mail").top)
        assertTrue(top("Chat").left > top("Today").left, "Chat sits right of Today, as before")
    }

    /** Whether the first node reading [text] is drawn whole, not clipped by its card. */
    private fun ComposeUiTest.whole(text: String): Boolean {
        // Taller lines above push the card down the page, which is not the card cutting it.
        onAllNodesWithText(text, substring = true)[0].performScrollTo()
        val n = onAllNodesWithText(text, substring = true)[0].fetchSemanticsNode()
        // Text squeezed by a short card is laid out shorter than its lines, which
        // the layout says itself. A line's height is the font's, so none is assumed.
        val laid = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        n.config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult].action?.invoke(laid)
        if (laid.single().didOverflowHeight) return false
        return n.boundsInRoot.height >= n.size.height - 1f && n.boundsInRoot.width >= n.size.width - 1f
    }

    @Test
    fun `the default Clock card shows the whole location hint at phone width`() = home(width = phone) {
        assertTrue(whole("Set a location"), "the location line")
        assertTrue(whole("Without one the dial shows"), "the hint under it")
    }

    @Test
    fun `the default Clock card shows the whole location hint on a desktop`() = home {
        assertTrue(whole("Set a location"), "the location line")
        assertTrue(whole("Without one the dial shows"), "the hint under it")
    }

    // Taller lines come out of the dial, not off the bottom of the hint.
    @Test
    fun `the hint is whole with larger text, on a phone and on a desktop`() {
        for (w in listOf(phone, null)) home(width = w, fontScale = 1.5f) {
            assertTrue(whole("Set a location"), "the location line, phone ${w != null}")
            assertTrue(whole("Without one the dial shows"), "the hint under it, phone ${w != null}")
        }
    }

    // ─── phones stack every widget ──────────────────────────────────

    private val phone get() = androidx.compose.runtime.mutableStateOf(390.dp)

    @Test
    fun `at phone width every widget is as wide as the page, in order`() = home(width = phone) {
        val chat = top("Chat")
        val needs = top("Needs you")
        val today = top("Today")
        assertTrue(today.top < needs.top && needs.top < chat.top && chat.top < top("Mail").top, "Today, Needs you, Chat, Mail down the page")
        assertEquals(today.left, needs.left, 0.5f)
        assertEquals(today.left, chat.left, 0.5f)
        assertEquals(today.left, top("Mail").left, 0.5f)
        // Page margin 16, panel end padding 6: the button's right edge.
        val right = top("All chats").right
        assertEquals(390f * density.density - 22f * density.density, right, 2f * density.density, "the Chat panel runs to the page's right edge")
    }

    @Test
    fun `at phone width a widget is as tall as what it holds, with no empty rows between`() = home(width = phone, calendar = calendar()) {
        waitUntil(timeoutMillis = 5_000) { shows("Buy milk") }
        // Today is 14 rows tall on a desktop, to leave room for the dial. Stacked, it must not keep that height.
        val gap = top("Needs you").top - top("Buy milk").bottom
        assertTrue(gap < 80f * density.density, "Needs you follows Today closely, gap was $gap px")
    }

    @Test
    fun `at phone width the heading Today is on one line`() = home(width = phone) {
        assertEquals(top("Chat").height, top("Today").height, 0.5f, "as tall as another one-line heading")
    }

    @Test
    fun `a phone reads the arrangement a desktop made, and writes nothing else`() = home(width = phone) {
        onAllNodesWithText("Today")[0].performTouchInput { longClick() }
        waitUntil(timeoutMillis = 5_000) { shows("Done") }
        onNodeWithContentDescription("Take Today off the home page").performClick()
        waitUntil(timeoutMillis = 5_000) { layouts.isNotEmpty() }
        assertEquals(1, layouts.size)
        val saved = layouts.last()
        val was = HomeLayout.DEFAULT
        assertEquals(was.widgets.filter { it.kind != HomeWidgetKind.CALENDAR }, saved.widgets.filter { it.kind != HomeWidgetKind.CALENDAR }, "nothing flattened")
        assertEquals(was[HomeWidgetKind.CALENDAR].copy(visible = false), saved[HomeWidgetKind.CALENDAR], "only the removal")
    }

    @Test
    fun `arranging on a phone offers remove and no grips`() = home(width = phone) {
        onAllNodesWithText("Today")[0].performTouchInput { longClick() }
        waitUntil(timeoutMillis = 5_000) { shows("Done") }
        onNodeWithContentDescription("Take Today off the home page").assertExists()
        for (grip in listOf("Height of Today", "Width of Today", "Size of Today")) {
            assertTrue(onAllNodesWithContentDescription(grip).fetchSemanticsNodes().isEmpty(), "$grip is not offered")
        }
    }

    @Test
    fun `a drag cut off by the page going to phone width writes nothing`() {
        val w = androidx.compose.runtime.mutableStateOf(1000.dp)
        home(width = w) {
            arranging()
            onAllNodesWithText("Mail")[0].performTouchInput { down(center); moveBy(Offset(0f, 150f)) }
            waitForIdle()
            val before = layouts.size
            w.value = 390.dp
            waitForIdle()
            assertEquals(before, layouts.size, "the width change writes nothing")
            assertTrue(onAllNodesWithContentDescription("Height of Mail").fetchSemanticsNodes().isEmpty(), "and the grips go")
        }
    }

    private val two = listOf(
        NewAction("a1", "message", "Tell Theo the fleece arrived", "generator", null),
        NewAction("a2", "event", "Work day", "claude-code", "Thu 24 Sep"),
    )

    @Test
    fun `each suggestion on Home has Approve and Reject, and a tap on the words still opens it`() =
        home(actions = two, onAnswerAction = { _, _ -> }) {
            waitUntil(timeoutMillis = 5_000) { shows("Tell Theo the fleece arrived") }
            assertEquals(2, onAllNodesWithText("Approve").fetchSemanticsNodes().size)
            assertEquals(2, onAllNodesWithText("Reject").fetchSemanticsNodes().size)
            for (n in onAllNodesWithText("Approve").fetchSemanticsNodes() + onAllNodesWithText("Reject").fetchSemanticsNodes()) {
                assertTrue(n.size.height >= 48 * density.density - 0.5f, "a target of at least 48dp, got ${n.size.height}")
            }
            onNodeWithContentDescription("Approve Tell Theo the fleece arrived").assertExists()
            onNodeWithContentDescription("Reject Work day").assertExists()
            assertTrue(shows("Message, suggested by Orrery"))
            onNodeWithText("Tell Theo the fleece arrived").performClick()
            assertEquals(listOf("action:a1"), opened.filter { it.startsWith("action:") })
        }

    @Test
    fun `Approve and Reject report which one, and only that one`() {
        val said = mutableListOf<Pair<String, Boolean>>()
        home(actions = two, onAnswerAction = { id, ok -> said += id to ok }) {
            waitUntil(timeoutMillis = 5_000) { shows("Work day") }
            onNodeWithContentDescription("Approve Tell Theo the fleece arrived").performClick()
            onNodeWithContentDescription("Reject Work day").performClick()
            assertEquals(listOf("a1" to true, "a2" to false), said)
            assertTrue(opened.none { it.startsWith("action:") }, "a button is not a tap on the row")
        }
    }

    @Test
    fun `no answer handler means no buttons`() = home(actions = two) {
        waitUntil(timeoutMillis = 5_000) { shows("Work day") }
        assertTrue(onAllNodesWithText("Approve").fetchSemanticsNodes().isEmpty())
        assertTrue(onAllNodesWithText("Reject").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun `an answer the ship refused is said on Home, in the error colour`() {
        var error = androidx.compose.ui.graphics.Color.Unspecified
        home(
            actions = two, onAnswerAction = { _, _ -> },
            answerProblem = "Orrery did not take that answer: already answered",
            scheme = { error = it.error },
        ) {
            waitUntil(timeoutMillis = 5_000) { shows("Orrery did not take that answer: already answered") }
            onNodeWithText("Orrery did not take that answer: already answered").assertExists()
            // The card's icon and edge carry the colour, left of the words.
            val words = onNodeWithText("Orrery did not take that answer: already answered").fetchSemanticsNode().boundsInRoot
            val shot = onRoot().captureToImage().toPixelMap()
            var hit = false
            for (x in (words.left.toInt() - 48).coerceAtLeast(0) until words.left.toInt()) for (y in words.top.toInt() until words.bottom.toInt()) {
                val c = shot[x, y]
                if (kotlin.math.abs(c.red - error.red) + kotlin.math.abs(c.green - error.green) + kotlin.math.abs(c.blue - error.blue) < 0.3f) hit = true
            }
            assertTrue(hit, "the line is marked in the error colour")
            onNodeWithContentDescription("Approve Work day").assertExists()
            assertTrue(onAllNodesWithText("Approve")[0].fetchSemanticsNode().config.contains(androidx.compose.ui.semantics.SemanticsProperties.Disabled).not())
        }
    }

    private val dueTwo = listOf(
        NewAction("a1", "task", "Tell Theo the fleece arrived", "x", "Thursday 24 September at 6:30 PM"),
        NewAction("a2", "task", "Order the long wool from the barn", "x", "Friday 25 September at 6:30 PM"),
    )

    private fun ComposeUiTest.overflows(text: String): Boolean {
        val out = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        onNodeWithText(text, substring = true).fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult].action!!.invoke(out)
        return out.first().hasVisualOverflow
    }

    @Test
    fun `at phone width a suggestion's caption is read whole and its buttons are spaced apart`() = home(
        width = phone, actions = dueTwo, onAnswerAction = { _, _ -> },
    ) {
        waitUntil(timeoutMillis = 5_000) { shows("Approve") }
        val dp = density.density
        assertTrue(!overflows("Task, suggested by Orrery, due Thursday 24"), "the caption is cut short")
        val page = 390f * dp
        val approve = onAllNodesWithText("Approve").fetchSemanticsNodes().map { it.boundsInRoot }
        val reject = onAllNodesWithText("Reject").fetchSemanticsNodes().map { it.boundsInRoot }
        assertTrue(reject[0].right <= page - 16f * dp + 1f, "Reject inside the page margin")
        assertTrue(reject[0].left - approve[0].right >= 8f * dp - 1f, "Approve and Reject are 8dp apart")
        assertTrue(approve[1].top - reject[0].bottom >= 8f * dp - 1f, "one item's buttons are 8dp clear of the next's")
    }

    /** [node], a button, is drawn whole: no card's edge cuts it, or squeezes it to nothing. */
    private fun ComposeUiTest.assertWhole(node: androidx.compose.ui.test.SemanticsNodeInteraction, what: String) {
        node.performScrollTo()
        waitForIdle()
        // A row past the card's end is measured and never placed, with bounds all the same.
        node.assertIsDisplayed()
        val n = node.fetchSemanticsNode()
        assertTrue(n.boundsInRoot.height >= 48f * density.density - 1f, "$what is ${n.boundsInRoot.height}px tall")
        assertEquals(n.size.width.toFloat(), n.boundsInRoot.width, 1f, "$what is cut off sideways")
    }

    // The default card is seven rows tall, and a phone puts each pair of
    // buttons under its words, so the second pair was past the card's end.
    @Test
    fun `at phone width every suggestion's buttons are whole, on a card as tall as its rows`() = home(
        // An unread chat is a row of the card too, above the suggestions.
        seed = seeded, width = phone, actions = dueTwo, onAnswerAction = { _, _ -> },
    ) {
        waitUntil(timeoutMillis = 5_000) { shows("Approve") }
        for (a in dueTwo) for (verb in listOf("Approve", "Reject")) assertWhole(onNodeWithContentDescription("$verb ${a.title}"), "$verb ${a.title}")
        val first = onNodeWithContentDescription("Approve ${dueTwo[0].title}").fetchSemanticsNode().boundsInRoot
        assertTrue(first.height >= 48f * density.density - 1f, "both pairs show at once, with no scrolling inside the card")
    }

    @Test
    fun `on a desktop a suggestion past the card's end is scrolled to`() {
        val five = (1..5).map { NewAction("a$it", "task", "Suggestion $it", "x", "Friday 25 September at 6:30 PM") }
        home(actions = five, onAnswerAction = { _, _ -> }) {
            waitUntil(timeoutMillis = 5_000) { shows("Approve") }
            for (a in five) assertWhole(onNodeWithContentDescription("Approve ${a.title}"), a.title)
        }
    }

    @Test
    fun `a chat row on Home has a picture and says how many are unread`() = home(seed = seeded) {
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag("homeAvatar", useUnmergedTree = true).fetchSemanticsNodes().size == 2 }
        // One of the two has two unread. The read one has no count.
        onNodeWithContentDescription("2 unread", useUnmergedTree = true).assertExists()
        assertEquals(1, onAllNodesWithContentDescription("unread", substring = true, useUnmergedTree = true).fetchSemanticsNodes().size)
    }

    @Test
    fun `on a desktop a suggestion's buttons sit beside its words`() = home(actions = dueTwo, onAnswerAction = { _, _ -> }) {
        waitUntil(timeoutMillis = 5_000) { shows("Approve") }
        val title = onNodeWithText("Tell Theo the fleece arrived").fetchSemanticsNode().boundsInRoot
        val approve = onAllNodesWithText("Approve")[0].fetchSemanticsNode().boundsInRoot
        assertTrue(title.right <= approve.left + 1f, "the words are left of the buttons")
        assertTrue(!overflows("Task, suggested by Orrery, due Thursday 24"))
    }

    @Test
    fun `every card's header is as tall, with a link button or without`() = home(
        layout = HomeLayout.DEFAULT.copy(
            widgets = HomeLayout.DEFAULT.widgets.map {
                it.copy(visible = it.kind == HomeWidgetKind.NEEDS || it.kind == HomeWidgetKind.STATUS)
            },
        ),
    ) {
        waitUntil(timeoutMillis = 5_000) { shows("Nothing needs you.") }
        // Needs you has no link; Statuses has "All". The gap from a title
        // to the first thing under it is the header's height.
        val needs = top("Nothing needs you.").top - top("Needs you").top
        val statuses = top("No statuses yet.").top - top("Statuses").top
        assertEquals(needs, statuses, 1f)
    }

    @Test
    fun `the widget is called Needs you, and says when nothing does`() = home {
        waitUntil(timeoutMillis = 5_000) { shows("Nothing needs you.") }
        assertTrue(onAllNodesWithText("New").fetchSemanticsNodes().isEmpty(), "the old heading is gone")
        assertTrue(!shows("Nothing new."))
    }

    @Test
    fun `the chat widget lists conversations newest first and opens them`() = home(seed = seeded) {
        waitUntil(timeoutMillis = 5_000) { shows("old news") }
        val rows = onAllNodes(hasText("are you coming?", substring = true) or hasText("old news", substring = true))
            .fetchSemanticsNodes().map { it.boundsInRoot.top }
        assertTrue(rows.size >= 2 && rows.first() < rows.last(), "newest on top: $rows")
        onAllNodes(hasText("old news", substring = true))[0].performClick()
        waitForIdle()
        assertEquals(listOf("~nec"), opened)
        onNodeWithText("All chats").performClick()
        waitForIdle()
        assertEquals(1, chatsOpened)
    }

    @Test
    fun `what is new holds the unread and the invitations, not what was read`() = home(seed = seeded, invites = listOf("~bus/garden")) {
        waitUntil(timeoutMillis = 5_000) { shows("Group invitation") }
        // "old news" is read: it is in the chat list, and only there.
        assertEquals(1, onAllNodes(hasText("old news", substring = true)).fetchSemanticsNodes().size)
        assertEquals(2, onAllNodes(hasText("are you coming?", substring = true)).fetchSemanticsNodes().size, "in chats and in new")
        onAllNodes(hasText("Group invitation", substring = true))[0].performClick()
        waitForIdle()
        assertEquals(1, invitesOpened)
    }

    @Test
    fun `orphaned channels stay off Home chats and New once groups are known`() = home(
        seed = {
            messages().upsert(msg("~bus", "~bus", "real dm", 1_000))
            messages().upsert(msg("chat/~old/ui-chat", "~old", "ghost channel msg", 2_000))
            unreads().upsert(UnreadEntity("~bus", count = 1, notifyCount = 0, recencyMs = 1_000))
            unreads().upsert(UnreadEntity("chat/~old/ui-chat", count = 99, notifyCount = 1, recencyMs = 2_000))
        },
        contacts = ContactMap(
            groups = listOf(io.nisfeb.talon.data.GroupEntity("~bus/live", "Live", null)),
            channelGroups = listOf(io.nisfeb.talon.data.ChannelGroupEntity("chat/~bus/general", "~bus/live")),
        ),
        groupsKnown = true,
    ) {
        waitUntil(timeoutMillis = 5_000) { shows("real dm") }
        assertTrue(!shows("ghost channel msg"), "orphaned channel must not appear on Home")
    }

    @Test
    fun `orphaned channels stay off Home chats and New before this session has read the groups`() = home(
        seed = {
            messages().upsert(msg("~bus", "~bus", "real dm", 1_000))
            messages().upsert(msg("chat/~old/ui-chat", "~old", "ghost channel msg", 2_000))
            unreads().upsert(UnreadEntity("~bus", count = 1, notifyCount = 0, recencyMs = 1_000))
            unreads().upsert(UnreadEntity("chat/~old/ui-chat", count = 99, notifyCount = 1, recencyMs = 2_000))
        },
        contacts = ContactMap(
            groups = listOf(io.nisfeb.talon.data.GroupEntity("~bus/live", "Live", null)),
            channelGroups = listOf(io.nisfeb.talon.data.ChannelGroupEntity("chat/~bus/general", "~bus/live")),
        ),
        groupsKnown = false,
    ) {
        waitUntil(timeoutMillis = 5_000) { shows("real dm") }
        assertTrue(!shows("ghost channel msg"), "orphaned channel must not appear on Home")
    }

    @Test
    fun `a long press arranges the page, and a widget taken off is saved gone`() = home {
        onAllNodesWithText("Mail")[0].performTouchInput { longClick() }
        waitUntil(timeoutMillis = 5_000) { shows("Done") }
        onNodeWithContentDescription("Take Mail off the home page").performClick()
        waitUntil(timeoutMillis = 5_000) { layouts.isNotEmpty() }
        val saved = layouts.last()
        assertTrue(saved.shown.none { it.kind == HomeWidgetKind.MAIL }, "mail is off the page")
        assertTrue(saved.shown.any { it.kind == HomeWidgetKind.MESSAGES }, "and the rest stays")
        onNodeWithText("Done").performClick()
        waitForIdle()
        assertTrue(!shows("Done"))
    }

    // On desktop the remove button sat top left: its tip's own box took
    // the corner it was aligned to.
    @Test
    fun `a widget's remove button sits in its top right corner`() = home {
        arranging()
        val remove = onNodeWithContentDescription("Take Mail off the home page").fetchSemanticsNode().boundsInRoot
        val height = onNodeWithContentDescription("Height of Mail").fetchSemanticsNode().boundsInRoot
        val width = onNodeWithContentDescription("Width of Mail").fetchSemanticsNode().boundsInRoot
        assertTrue(remove.left > height.right, "right of the middle: $remove, height grip $height")
        assertTrue(remove.bottom <= width.top, "above the width grip: $remove, width grip $width")
    }

    // ─── arranging by hand ─────────────────────────────────────────

    private fun ComposeUiTest.arranging() {
        onAllNodesWithText("Mail")[0].performTouchInput { longClick() }
        waitUntil(timeoutMillis = 5_000) { shows("Done") }
    }

    /** A press on [description]'s grip, pulled by [by] in two steps, and let go. */
    private fun ComposeUiTest.pull(description: String, by: Offset) {
        runCatching { onNodeWithContentDescription(description).performScrollTo() }
        onNodeWithContentDescription(description).performTouchInput { down(center); moveBy(by / 2f); moveBy(by / 2f); up() }
        waitForIdle()
    }

    private fun saved(kind: HomeWidgetKind) = layouts.last().shown.single { it.kind == kind }

    @Test
    fun `a grip makes a widget taller or narrower, and the page keeps it`() = home {
        arranging()
        pull("Height of Mail", Offset(0f, 200f))
        waitUntil(timeoutMillis = 5_000) { layouts.isNotEmpty() && saved(HomeWidgetKind.MAIL).rows > 5 }
        pull("Width of Mail", Offset(-200f, 0f))
        waitUntil(timeoutMillis = 5_000) { saved(HomeWidgetKind.MAIL).span < 6 }
    }

    @Test
    fun `the assistant stays square whichever way its corner is pulled`() = home {
        arranging()
        assertTrue(onAllNodesWithContentDescription("Width of Assistant").fetchSemanticsNodes().isEmpty(), "a square has no width of its own")
        pull("Size of Assistant", Offset(0f, 200f))
        waitUntil(timeoutMillis = 5_000) { layouts.isNotEmpty() && saved(HomeWidgetKind.ASSISTANT).rows > 3 }
        assertTrue(saved(HomeWidgetKind.ASSISTANT).span > 3, "taller is wider too: ${saved(HomeWidgetKind.ASSISTANT)}")
    }

    @Test
    fun `a widget dragged across the page is saved where it was dropped`() = home {
        arranging()
        onAllNodesWithText("Mail")[0].performTouchInput { down(center); moveBy(Offset(0f, 150f)); moveBy(Offset(0f, 150f)); up() }
        waitUntil(timeoutMillis = 5_000) { layouts.isNotEmpty() }
        val mail = saved(HomeWidgetKind.MAIL)
        assertTrue(mail.row > 13, "moved down from row 13: $mail")
    }

    // ─── the Today widget ──────────────────────────────────────────

    private val now = System.currentTimeMillis()
    private val todayUtc = java.time.LocalDate.now(java.time.ZoneOffset.UTC).atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli()

    /** The ship is down: the web server in front of it answers with its 502 page. */
    @Volatile private var calendarDown = false
    /** The ship refuses every calendar write. */
    @Volatile private var calendarRefuses = false
    /** How long the ship takes over a read of the window: a busy one. */
    @Volatile private var calendarReadMs = 0L

    /** A calendar app on the ship, or none where [present] is false. */
    private fun calendar(
        present: Boolean = true, offers: String = "{}", writeTakesMs: Long = 0, taskPriority: Int? = null, taskName: String = "Buy milk",
        zone: String = "UTC", taskDueMs: Long = todayUtc,
        /** The window's rows; the task's own row is the ship's to add where it wants one. */
        rows: String = """{"id":"e1","cal":"default","meta":{"name":"Dentist"},"l":${now - 600_000},"r":${now + 600_000}}""",
    ): io.nisfeb.talon.calendar.CalendarRepo {
        val http = io.ktor.client.HttpClient(io.ktor.client.engine.mock.MockEngine { req ->
            val path = req.url.encodedPath
            val json = { body: String -> respond(body, io.ktor.http.HttpStatusCode.OK, io.ktor.http.headersOf("Content-Type", "application/json")) }
            when {
                !present -> respond("", io.ktor.http.HttpStatusCode.NotFound)
                calendarDown -> respond(io.nisfeb.talon.mail.NGINX_502, io.ktor.http.HttpStatusCode.BadGateway, io.ktor.http.headersOf("Content-Type", "text/html"))
                path.startsWith("/grubbery/api/poke/") -> {
                    kotlinx.coroutines.delay(writeTakesMs)
                    if (calendarRefuses) return@MockEngine respond("", io.ktor.http.HttpStatusCode.BadRequest)
                    calendarWrites += String(req.body.toByteArray()); json("")
                }
                path.endsWith("/window.json") -> { kotlinx.coroutines.delay(calendarReadMs); json("""{"rows":[$rows]}""") }
                // Done once written: the ship's own word after the tick.
                path.endsWith("/events.json") ->
                    json("""[{"id":"t1","cal":"default","cat":"todo","meta":{"name":"$taskName"},"due_ms":$taskDueMs${if (calendarWrites.any { "done-event" in it && "t1" in it }) ""","done":true""" else ""}${taskPriority?.let { ",\"priority\":$it" } ?: ""}}]""")
                path.endsWith("/calendars.json") -> json("""[{"id":"default","name":"Personal","kind":"local"}]""")
                path.endsWith("/config.json") -> json("""{"title":"Calendar","zone":"$zone","ball":"abc123"}""")
                path.endsWith("/share/shares.json") -> json("""{"shares":{},"offers":$offers,"accepted":{}}""")
                else -> json("[]")
            }
        })
        return io.nisfeb.talon.calendar.CalendarRepo(http, kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob()), pollIntervalMs = 60 * 60_000L)
            .apply { attach("https://ship.test"); runBlocking { refresh(); refreshAll() } }
    }

    @Test
    fun `today's events and tasks show, a task is ticked, and a tap opens the calendar`() = home(calendar = calendar()) {
        waitUntil(timeoutMillis = 5_000) { shows("Dentist") && shows("Buy milk") }
        onAllNodes(androidx.compose.ui.test.isToggleable())[0].performClick()
        waitUntil(timeoutMillis = 5_000) { calendarWrites.any { "t1" in it } }
        onNodeWithText("Dentist").performClick()
        assertEquals(1, calendarOpened)
    }

    // A past event above the line, one to come below it, a task due on a
    // day under both. Read in a zone where it is now past noon on the same
    // date as UTC's, so neither event leaves today at any hour of the day.
    private val noonZone = java.time.ZoneOffset.ofHours(12 - ((now - todayUtc) / 3_600_000L).toInt()).id
    private val mixedRows = """{"id":"e1","cal":"default","meta":{"name":"Standup"},"l":${now - 30 * 60_000},"r":${now - 20 * 60_000}},
        {"id":"e2","cal":"default","meta":{"name":"Seed swap"},"l":${now + 20 * 60_000},"r":${now + 40 * 60_000}}"""

    @Test
    fun `Today shows events and tasks in one list with the time line between`() = home(calendar = calendar(zone = noonZone, rows = mixedRows)) {
        waitUntil(timeoutMillis = 5_000) { shows("Standup") && shows("Seed swap") && shows("Buy milk") }
        val nowLine = onNode(androidx.compose.ui.test.hasContentDescription("Now, ", substring = true)).fetchSemanticsNode().boundsInRoot.top
        val standup = onNodeWithText("Standup").fetchSemanticsNode().boundsInRoot.top
        val swap = onNodeWithText("Seed swap").fetchSemanticsNode().boundsInRoot.top
        val milk = onNodeWithText("Buy milk").fetchSemanticsNode().boundsInRoot.top
        assertTrue(standup < nowLine && nowLine < swap, "the line sits between: $standup $nowLine $swap")
        assertTrue(swap < milk, "a task due on a day is below the events: $swap $milk")
    }

    @Test
    fun `a task due at a time shows once on Today`() = home(
        calendar = calendar(taskDueMs = minOf(now + 30 * 60_000L, todayUtc + 86_400_000L - 31 * 60_000L)),
    ) {
        waitUntil(timeoutMillis = 5_000) { shows("Buy milk") }
        waitForIdle()
        assertEquals(1, onAllNodesWithText("Buy milk").fetchSemanticsNodes().size, "one line, not one timed and one undated")
    }

    @Test
    fun `an event that is over reads its hours, and only one under way reads Now`() = home(calendar = calendar(zone = noonZone, rows = mixedRows)) {
        waitUntil(timeoutMillis = 5_000) { shows("Standup") }
        assertTrue(!shows("Now · until"), "Standup ended 20 minutes ago")
        assertTrue(shows("–"), "it reads its own hours")
    }

    @Test
    fun `a past event is still there, and a tap on it opens the calendar`() = home(calendar = calendar(zone = noonZone, rows = mixedRows)) {
        waitUntil(timeoutMillis = 5_000) { shows("Standup") }
        onNodeWithText("Standup").performClick()
        assertEquals(1, calendarOpened)
    }

    // The calendar's tasks carry a priority (version 25); the home page's
    // today says it as the Tasks view does.
    // A long title ran into its day: "Get Linus ready for Pi…tomorrow".
    @Test
    fun `a long task title stops short of its day`() = home(
        calendar = calendar(taskName = "Get Linus ready for Pirates picture day and the bake sale after it"),
    ) {
        waitUntil(timeoutMillis = 5_000) { shows("today") }
        // Unmerged: the row is clickable, and merged its texts into one node.
        val title = onNodeWithText("Get Linus", substring = true, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val day = onNodeWithText("today", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val gap = day.left - title.right
        assertTrue(gap >= with(density) { 8.dp.toPx() } - 0.5f, "title ends ${gap}px before its day")
    }

    @Test
    fun `a task's priority shows on the home page too`() = home(calendar = calendar(taskPriority = 1)) {
        waitUntil(timeoutMillis = 5_000) { shows("Buy milk") && shows("High") }
    }

    // Ticked, then off to the chats and back while the ship was still at
    // it: the box stood unticked for seconds, then the task went.
    @Test
    fun `a tick outlasts going to another section and back, and the task goes once the ship has it`() {
        val cal = calendar(writeTakesMs = 2_000)
        val tmp = createTempDirectory(prefix = "talon-homepage-").toFile()
        val db = Room.databaseBuilder<AppDatabase>(File(tmp, "t.db").absolutePath)
            .setDriver(BundledSQLiteDriver()).fallbackToDestructiveMigration(dropAllTables = true).build()
        try {
            runComposeUiTest {
                var here by androidx.compose.runtime.mutableStateOf(true)
                setContent {
                    TalonTheme(darkTheme = false) {
                        if (here) {
                            HomeScreen(
                                db = db, mail = null, contacts = ContactMap.EMPTY, ourShip = "~zod",
                                calendar = cal, onOpenCalendar = {}, onInstallCalendar = null,
                                statuses = emptyList(), invites = emptyList(), onLayoutChanged = {},
                                onOpenInvites = {}, onOpenConversation = {}, onOpenChats = {},
                                onOpenMailThread = {}, onOpenMail = {},
                            )
                        } else {
                            Text("The chats")
                        }
                    }
                }
                waitUntil(timeoutMillis = 5_000) { shows("Buy milk") }
                onAllNodes(androidx.compose.ui.test.isToggleable())[0].performClick()
                here = false
                waitForIdle()
                here = true
                waitUntil(timeoutMillis = 5_000) { shows("Buy milk") }
                onAllNodes(androidx.compose.ui.test.isToggleable())[0].assertIsOn()
                // Real time: the write is held on the ship, not on this clock.
                val until = System.currentTimeMillis() + 15_000
                while (shows("Buy milk") && System.currentTimeMillis() < until) { Thread.sleep(50); waitForIdle() }
                assertTrue(!shows("Buy milk"), "the task goes once the ship has it done")
            }
        } finally {
            io.nisfeb.talon.urbit.closeAfter(db)
            tmp.deleteRecursively()
        }
    }

    @Test
    fun `a calendar shared with you is mentioned, and opens the calendar`() = home(
        calendar = calendar(offers = """{"~nec/work":{"host":"~nec","cal":"work","name":"Work","mode":"read"}}"""),
    ) {
        waitUntil(timeoutMillis = 5_000) { shows("A calendar was shared with you.") }
        onNodeWithText("A calendar was shared with you.").performClick()
        assertEquals(1, calendarOpened)
    }

    @Test
    fun `a ship without the calendar is offered it, and a failed install says why`() = home(
        calendar = calendar(present = false),
        onInstallCalendar = { Result.failure(IllegalStateException("The ship would not install it.")) },
    ) {
        waitUntil(timeoutMillis = 5_000) { shows("Install the calendar") }
        onNodeWithText("Install the calendar").performClick()
        waitUntil(timeoutMillis = 5_000) { shows("The ship would not install it.") }
    }

    // A widget's menu came only from a held press; a mouse right-clicks.
    @Test
    fun `a right-click arranges the page, as a long press does`() = home {
        onAllNodesWithText("Mail")[0].performMouseInput { rightClick() }
        waitForIdle()
        assertTrue(onAllNodesWithText("Done").fetchSemanticsNodes().isNotEmpty(), "arranging")
    }

    // ─── the Today widget, when things go wrong ─────────────────────

    // A first read that failed with nothing kept said "Looking…" for good.
    @Test
    fun `a calendar that did not answer the first time says so, and Try again reads it`() {
        calendarDown = true
        home(calendar = calendar()) {
            waitUntil(timeoutMillis = 5_000) { shows("isn't answering") }
            assertTrue(!shows("Looking") && !shows("<html"), "said, in words")
            calendarDown = false
            calendarReadMs = 1_500
            onNodeWithText("Try again").performClick()
            // One read at a time: each tap stacked another full read.
            onNodeWithText("Try again").assertIsNotEnabled()
            waitUntil(timeoutMillis = 5_000) { shows("Dentist") }
        }
    }

    @Test
    fun `a tick the ship refuses says so on the home page`() {
        calendarRefuses = true
        home(calendar = calendar()) {
            waitUntil(timeoutMillis = 5_000) { shows("Buy milk") }
            onAllNodes(androidx.compose.ui.test.isToggleable())[0].performClick()
            waitUntil(timeoutMillis = 5_000) { shows("was not ticked") }
        }
    }

    @Test
    fun `an install that fails on the wire says so in words`() = home(
        calendar = calendar(present = false),
        onInstallCalendar = { Result.failure(java.io.IOException("Connection refused")) },
    ) {
        waitUntil(timeoutMillis = 5_000) { shows("Install the calendar") }
        onNodeWithText("Install the calendar").performClick()
        waitUntil(timeoutMillis = 5_000) { shows("Your node did not answer") }
        assertTrue(!shows("Connection refused"))
    }

    // ─── what was saved elsewhere, here at once ─────────────────────

    // Saved on the calendar screen, the event stayed as it was here until
    // the ship's own copy came back, a minute and more on a busy ship.
    @Test
    fun `an event edited elsewhere shows its new words here before the ship answers, and its old ones if refused`() {
        val cal = calendar(writeTakesMs = 2_000)
        home(calendar = cal) {
            waitUntil(timeoutMillis = 5_000) { shows("Dentist") }
            // Still under way, so the widget shows it wherever it moved to.
            val wall = java.time.Instant.ofEpochMilli(now).atZone(java.time.ZoneOffset.UTC)
            fun named(name: String) = io.nisfeb.talon.calendar.eventBody(
                io.nisfeb.talon.calendar.EventDraft(
                    name = name, date = kotlinx.datetime.LocalDate(wall.year, wall.monthValue, wall.dayOfMonth),
                    minuteOfDay = wall.hour * 60 + wall.minute, durMin = 30, cal = "default",
                ),
                "e1",
            )
            val edit = named("Dentist, moved")
            val saving = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob()).launch { cal.writeEvent(edit, readBack = false) }
            waitUntil(timeoutMillis = 1_500) { shows("Dentist, moved") }
            assertTrue(calendarWrites.isEmpty(), "before the ship has it")
            runBlocking { saving.join() }
            calendarRefuses = true
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob()).launch {
                cal.writeEvent(named("Dentist, again"), readBack = false)
            }
            waitUntil(timeoutMillis = 1_500) { shows("Dentist, again") }
            // Refused: back to what the ship has.
            waitUntil(timeoutMillis = 5_000) { !shows("Dentist, again") && shows("Dentist, moved") }
        }
    }

    // Added on the calendar screen or from a chat, a new event reached the
    // home page's today only on the reading back, a minute and more on a
    // busy ship. Here once the ship has taken it, before any reading.
    @Test
    fun `a new event added elsewhere is on today here once the ship takes it`() {
        val cal = calendar(writeTakesMs = 1_000)
        home(calendar = cal) {
            waitUntil(timeoutMillis = 5_000) { shows("Dentist") }
            // Inside today's UTC day, or after 23:30 UTC it lands tomorrow.
            val at = minOf(now + 30 * 60_000L, todayUtc + 86_400_000L - 31 * 60_000L)
            val tea = io.nisfeb.talon.calendar.eventBody(
                io.nisfeb.talon.calendar.sharedDraft("Tea with Ana", at, at + 30 * 60_000L, "default", kotlinx.datetime.TimeZone.UTC, "UTC"),
            )
            val adding = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob()).launch { cal.writeEvent(tea, readBack = false) }
            waitForIdle()
            assertTrue(!shows("Tea with Ana"), "not before the ship has it")
            runBlocking { adding.join() }
            // The window the ship answers never has it: what shows is the repo's own.
            waitUntil(timeoutMillis = 2_000) { shows("Tea with Ana") }
        }
    }

    // A task due today in a calendar in New York, renamed on the calendar
    // screen, was written as due the day before, and the home page called
    // it overdue.
    @Test
    fun `a task renamed elsewhere in a calendar west of UTC stays due today here`() {
        val nyToday = java.time.LocalDate.now(java.time.ZoneId.of("America/New_York"))
        val due = nyToday.atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli()
        val cal = calendar(
            zone = "America/New_York", taskDueMs = due,
            rows = """{"id":"t1","cal":"default","cat":"todo","kind":"todo","all":true,"meta":{"name":"Buy milk"},"l":$due,"r":$due}""",
        )
        home(calendar = cal) {
            waitUntil(timeoutMillis = 5_000) { shows("Buy milk") && shows("today") }
            // What the calendar screen's editor does with the row it opens.
            val row = cal.rows.value!!.single { it.id == "t1" }
            val draft = io.nisfeb.talon.calendar.taskDraft(row, kotlinx.datetime.LocalDate(nyToday.year, nyToday.monthValue, nyToday.dayOfMonth))!!
            runBlocking { cal.writeEvent(io.nisfeb.talon.calendar.eventBody(draft.copy(name = "Buy oat milk"), "t1"), readBack = false) }
            waitUntil(timeoutMillis = 5_000) { shows("Buy oat milk") }
            assertTrue(shows("today") && !shows("overdue"), "still due today")
            assertTrue("\"due_ms\":$due" in calendarWrites.single(), calendarWrites.single())
        }
    }
}
