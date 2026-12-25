package io.nisfeb.talon.ui

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.nisfeb.talon.data.AppDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DesktopUiSettingsTest {
    private lateinit var tmpDir: File
    private lateinit var file: File
    private lateinit var db: AppDatabase
    private lateinit var scope: CoroutineScope

    @Before
    fun setUp() {
        tmpDir = createTempDirectory(prefix = "talon-ui-test-").toFile()
        file = File(tmpDir, "ui.json")
        val dbFile = File(tmpDir, "ui.db")
        db = Room.databaseBuilder<AppDatabase>(name = dbFile.absolutePath)
            .setDriver(BundledSQLiteDriver())
            .fallbackToDestructiveMigration(dropAllTables = true)
            .build()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    }

    @After
    fun tearDown() {
        // Joined, not only cancelled: the rail-visibility reader starts a
        // query at construction, and closing the db under it is a native
        // SQLite crash that takes the whole test JVM down.
        runBlocking { scope.coroutineContext.job.cancelAndJoin() }
        runCatching { io.nisfeb.talon.urbit.closeAfter(db) }
        tmpDir.deleteRecursively()
    }

    private fun newStore(targetFile: File = file): UiSettings =
        DesktopUiSettings(file = targetFile, db = db, scope = scope)

    @Test
    fun `setHideComposerButtons true persists and survives reload`() {
        newStore().setHideComposerButtons(true)
        assertTrue(file.exists())

        val reloaded = newStore()
        assertTrue(reloaded.hideComposerButtons.value)
    }

    @Test
    fun `setHideComposerButtons with same value is a no-op and does not touch disk`() {
        newStore().setHideComposerButtons(false)  // already default
        assertFalse(file.exists())
    }

    @Test
    fun `rows instead of bubbles persist and survive reload, and bubbles are the default`() {
        assertTrue(newStore().chatBubbles.value)
        newStore().setChatBubbles(true)
        assertFalse(file.exists(), "the default again touches nothing")
        newStore().setChatBubbles(false)
        assertFalse(newStore().chatBubbles.value)
    }

    @Test
    fun `who can reach you persists and survives reload, and anyone with no quiet hours is the default`() {
        assertEquals(ReachSettings(), newStore().reach.value)
        val r = ReachSettings(whoCanMessage = WhoCanMessage.Added, favourites = setOf("~nec"), quiet = QuietHours(on = true))
        newStore().setReach(r)
        assertEquals(r, newStore().reach.value)
    }

    @Test
    fun `a file saved while groups had a List or Cards choice still loads`() {
        file.writeText("""{"chatBubbles":false,"groupCards":true}""")
        assertFalse(newStore().chatBubbles.value)
    }

    @Test
    fun `a chat background picture persists and survives reload, and there is none at first`() {
        assertEquals("", newStore().chatBackgroundImage.value)
        newStore().setChatBackgroundImage("/kept/a.img")
        assertEquals("/kept/a.img", newStore().chatBackgroundImage.value)
    }

    // 1.8.40-rc2 kept a background colour; its file must still load whole.
    @Test
    fun `a file from when the background was a colour keeps its other settings`() {
        file.writeText("""{"chatBubbles":false,"chatBackground":"#0B1120"}""")
        val store = newStore()
        assertFalse(store.chatBubbles.value)
        assertEquals("", store.chatBackgroundImage.value)
    }

    @Test
    fun `recent searches persist and survive reload, and there are none at first`() {
        assertEquals(emptyList(), newStore().recentSearches.value)
        newStore().setRecentSearches(listOf("from:~nec lunch", "dinner"))
        assertEquals(listOf("from:~nec lunch", "dinner"), newStore().recentSearches.value)
    }

    @Test
    fun `corrupt JSON falls back to default`() {
        file.writeText("not json")
        val store = newStore()
        assertFalse(store.hideComposerButtons.value)
    }

    // ── accent settings ──────────────────────────────────────────

    @Test
    fun `default accentSettings has enabled=null mode=Profile no hex`() {
        val accent = newStore().accentSettings.value
        kotlin.test.assertEquals(null, accent.enabled)
        kotlin.test.assertEquals(AccentMode.Profile, accent.mode)
        kotlin.test.assertEquals(null, accent.customHex)
    }

    @Test
    fun `setAccentSettings persists across reload`() {
        newStore().setAccentSettings(
            AccentSettings(enabled = true, mode = AccentMode.Custom, customHex = "#FF00AA"),
        )
        val reloaded = newStore().accentSettings.value
        kotlin.test.assertEquals(true, reloaded.enabled)
        kotlin.test.assertEquals(AccentMode.Custom, reloaded.mode)
        kotlin.test.assertEquals("#FF00AA", reloaded.customHex)
    }

    @Test
    fun `setAccentSettings explicit-off survives the null-vs-false distinction`() {
        // The user opting OUT must persist as Boolean false, not
        // collapse back to null — otherwise a single-ship → multi-
        // ship transition would silently flip the accent back on.
        newStore().setAccentSettings(AccentSettings(enabled = false))
        val reloaded = newStore().accentSettings.value
        kotlin.test.assertEquals(false, reloaded.enabled)
    }

    @Test
    fun `AccentSettings isEnabled defaults to multiShip when stored value unset`() {
        kotlin.test.assertEquals(
            true,
            AccentSettings.isEnabled(AccentSettings(enabled = null), multiShip = true),
        )
        kotlin.test.assertEquals(
            false,
            AccentSettings.isEnabled(AccentSettings(enabled = null), multiShip = false),
        )
    }

    @Test
    fun `AccentSettings isEnabled honors explicit stored value over multiShip default`() {
        // Multi-ship user who explicitly turned the accent off stays off.
        kotlin.test.assertEquals(
            false,
            AccentSettings.isEnabled(AccentSettings(enabled = false), multiShip = true),
        )
        // Single-ship user who opted in stays on even though they're alone.
        kotlin.test.assertEquals(
            true,
            AccentSettings.isEnabled(AccentSettings(enabled = true), multiShip = false),
        )
    }

    // ── group channel order ──────────────────────────────────────

    @Test
    fun `setGroupChannelOrder persists across reload`() {
        newStore().setGroupChannelOrder(GroupChannelOrder.HostOrder)
        kotlin.test.assertEquals(
            GroupChannelOrder.HostOrder,
            newStore().groupChannelOrder.value,
        )
    }

    @Test
    fun `setGroupChannelOrder same-value is a no-op`() {
        newStore().setGroupChannelOrder(GroupChannelOrder.Recent)
        // Default is Recent; setting Recent again on a fresh file
        // should not create the file (no persist needed).
        assertFalse(file.exists())
    }

    // ── rail tab ─────────────────────────────────────────────────

    @Test
    fun `activeRailTab persists across instances`() {
        newStore().setActiveRailTab(RailTab.Bookmarks)
        kotlin.test.assertEquals(
            RailTab.Bookmarks,
            newStore().activeRailTab.value,
        )
    }

    @Test
    fun `the calendar's week view survives a reload`() {
        assertFalse(newStore().calendarWeekView.value)
        newStore().setCalendarWeekView(true)
        assertTrue(newStore().calendarWeekView.value)
    }

    @Test
    fun `every other setting survives a reload`() {
        val theme = io.nisfeb.talon.ui.theme.ThemeSettings(
            themes = listOf(io.nisfeb.talon.ui.theme.CustomTheme.blank(dark = true, id = "t1").copy(name = "Dusk")), activeId = "t1",
        )
        val decide = io.nisfeb.talon.orrery.DecideSettings(on = true, threshold = 0.25)
        newStore().apply {
            setThemeSettings(theme)
            setMicProcessing(io.nisfeb.talon.call.MicProcessing(noiseSuppression = false))
            setHomePlace("51.5,-0.1,London")
            setHiddenCalendars(setOf("work"))
            setDefaultCalendar("home")
            setCalendarOrder(listOf("work", "home", "birthday"))
            setOrreryDecide(decide)
            setHomeFahrenheit(false)
            setHomeTwentyFourHour(true)
            setHomeLayout("{\"widgets\":[]}")
            setFolderItemOrder(FolderItemOrder.Recent)
            setSmartSearchPreferred(true)
            setPowerFeaturesEnabled(true)
            setSwipeQuotes(false)
            setDensity(Density.Compact)
            setRailItemOrder(listOf(RailItem.Mail, RailItem.Chats))
        }
        newStore().apply {
            kotlin.test.assertEquals("Dusk", themeSettings.value.active?.name)
            assertFalse(micProcessing.value.noiseSuppression)
            kotlin.test.assertEquals("51.5,-0.1,London", homePlace.value)
            kotlin.test.assertEquals(setOf("work"), hiddenCalendars.value)
            kotlin.test.assertEquals("home", defaultCalendar.value)
            kotlin.test.assertEquals(listOf("work", "home", "birthday"), calendarOrder.value)
            kotlin.test.assertEquals(decide, orreryDecide.value)
            assertFalse(homeFahrenheit.value)
            assertTrue(homeTwentyFourHour.value)
            kotlin.test.assertEquals("{\"widgets\":[]}", homeLayout.value)
            kotlin.test.assertEquals(FolderItemOrder.Recent, folderItemOrder.value)
            assertTrue(smartSearchPreferred.value && powerFeaturesEnabled.value && !swipeQuotes.value)
            kotlin.test.assertEquals(Density.Compact, density.value)
            kotlin.test.assertEquals(listOf(RailItem.Mail, RailItem.Chats), railItemOrder.value.take(2))
            kotlin.test.assertEquals(RailItem.entries.toSet(), railItemOrder.value.toSet(), "completed with the rest")
        }
    }

    @Test
    fun `a collapsed sidebar stays collapsed after a restart, and opens again`() {
        kotlin.test.assertFalse(newStore().sidebarCollapsed.value, "labels to begin with")
        newStore().setSidebarCollapsed(true)
        assertTrue(newStore().sidebarCollapsed.value)
        newStore().setSidebarCollapsed(false)
        kotlin.test.assertFalse(newStore().sidebarCollapsed.value)
    }

    @Test
    fun `pane sizes and the font scale are kept within bounds`() {
        newStore().apply {
            setChatPaneListFraction(0.9f)
            setRightPaneWidthDp(10f)
            setFontScale(1.234f)
            setFavouritesSizeDp(200f)
        }
        newStore().apply {
            kotlin.test.assertEquals(0.50f, chatPaneListFraction.value)
            kotlin.test.assertEquals(280f, rightPaneWidthDp.value)
            kotlin.test.assertEquals(normalizeFontScale(1.234f), fontScale.value)
            kotlin.test.assertEquals(FAVOURITES_SIZE_MAX_DP, favouritesSizeDp.value)
        }
    }

    @Test
    fun `favourites size persists and survives reload, defaulting without touching disk`() {
        assertEquals(FAVOURITES_SIZE_DEFAULT_DP, newStore().favouritesSizeDp.value)
        newStore().setFavouritesSizeDp(FAVOURITES_SIZE_DEFAULT_DP)
        assertFalse(file.exists(), "setting default touches nothing")
        newStore().setFavouritesSizeDp(74.4f)
        assertEquals(74f, newStore().favouritesSizeDp.value)
        newStore().setFavouritesSizeDp(5f)
        assertEquals(FAVOURITES_SIZE_MIN_DP, newStore().favouritesSizeDp.value)
    }

    @Test
    fun `legacy and out-of-range favouritesSizeDp on disk load safely`() {
        file.writeText("""{"chatBubbles":false}""")
        assertEquals(FAVOURITES_SIZE_DEFAULT_DP, newStore().favouritesSizeDp.value)

        file.writeText("""{"favouritesSizeDp":999.7}""")
        assertEquals(FAVOURITES_SIZE_MAX_DP, newStore().favouritesSizeDp.value)

        file.writeText("""{"favouritesSizeDp":63.4}""")
        assertEquals(63f, newStore().favouritesSizeDp.value)
    }

    // Every time shown reads its clock from ClockStyle; the store is
    // what keeps it, so it sets it at start and on every change.
    @Test
    fun `the clock chosen is the one every time is shown in, from the start`() {
        try {
            newStore().setHomeTwentyFourHour(true)
            io.nisfeb.talon.util.ClockStyle.twentyFourHour.value = false
            newStore()
            assertTrue(io.nisfeb.talon.util.ClockStyle.twentyFourHour.value, "read back at start")
            newStore().setHomeTwentyFourHour(false)
            assertFalse(io.nisfeb.talon.util.ClockStyle.twentyFourHour.value)
        } finally {
            io.nisfeb.talon.util.ClockStyle.twentyFourHour.value = false
        }
    }

    @Test
    fun `desktopMicDevice persists across reload and defaults to empty without touching disk`() {
        assertEquals("", newStore().desktopMicDevice.value)
        newStore().setDesktopMicDevice("")
        assertFalse(file.exists(), "setting default empty mic touches nothing")

        newStore().setDesktopMicDevice("  USB Condenser Mic  ")
        assertTrue(file.exists())
        assertEquals("USB Condenser Mic", newStore().desktopMicDevice.value)

        newStore().setDesktopMicDevice("")
        assertEquals("", newStore().desktopMicDevice.value)
    }

    // One bad byte, and the next change to any setting wrote the defaults over all of them.
    @Test
    fun `a settings file that will not parse is kept beside the new one`() {
        file.writeText("""{"chatBubbles":false,"groupChan""")
        val store = newStore()
        store.setHideComposerButtons(true)
        assertEquals("""{"chatBubbles":false,"groupChan""", File(tmpDir, "ui.json.bad").readText())
        assertTrue(newStore().hideComposerButtons.value, "the new file is a good one")
    }

    // Two changes at once on different threads could write the older copy last.
    @Test
    fun `settings changed at once from many threads are all on disk after`() {
        val store = newStore()
        repeat(25) { round ->
            val on = round % 2 == 0
            val jobs = listOf<() -> Unit>(
                { store.setHideComposerButtons(on) }, { store.setChatBubbles(!on) },
                { store.setDesktopMicDevice("mic$round") },
            ).map { Thread(it) }
            jobs.forEach { it.start() }; jobs.forEach { it.join() }
            val back = newStore()
            assertEquals(listOf(on, !on, "mic$round"), listOf(back.hideComposerButtons.value, back.chatBubbles.value, back.desktopMicDevice.value), "round $round")
        }
    }

    @Test
    fun `the phone's bottom tabs are kept, an empty bar among them, and unchosen until chosen`() {
        kotlin.test.assertEquals(null, newStore().barTabs.value)
        newStore().setBarTabs(setOf(RailItem.Mail, RailItem.Chats))
        kotlin.test.assertEquals(setOf(RailItem.Mail, RailItem.Chats), newStore().barTabs.value)
        newStore().setBarTabs(emptySet())
        kotlin.test.assertEquals(emptySet(), newStore().barTabs.value)
    }

    // One temp file between them: two writes at once took it from under each
    // other, and one threw or left the other's half.
    @Test
    fun `settings written at once are each written whole`() {
        val store = JvmUiSettingsStore(file)
        val texts = (0 until 4).map { "$it".repeat(20_000) }
        val failed = java.util.concurrent.ConcurrentLinkedQueue<Throwable>()
        texts.map { t -> kotlin.concurrent.thread { repeat(100) { runCatching { store.write(t) }.onFailure(failed::add) } } }.forEach { it.join() }
        assertEquals(emptyList(), failed.map { it.toString() }.distinct())
        assertTrue(file.readText() in texts)
        assertEquals(listOf("ui.json"), tmpDir.list()!!.filter { it.startsWith("ui.json") || it.endsWith(".tmp") })
    }
}
