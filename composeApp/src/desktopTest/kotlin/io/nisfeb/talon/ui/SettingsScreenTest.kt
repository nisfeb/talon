package io.nisfeb.talon.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.ClipboardManager
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onChildren
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.dp
import io.nisfeb.talon.ui.screens.SettingsPage
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import io.ktor.client.engine.mock.respond
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.text.AnnotatedString
import io.nisfeb.talon.call.CallController
import io.nisfeb.talon.call.CallEngineProvider
import io.nisfeb.talon.notify.NotificationHealth
import io.nisfeb.talon.notify.NoopSystemNotificationProbe
import io.nisfeb.talon.notify.SystemNotificationProbe
import io.nisfeb.talon.notify.SystemNotificationState
import io.nisfeb.talon.ui.screens.SettingsScreen
import io.nisfeb.talon.ui.theme.InMemoryThemePreference
import io.nisfeb.talon.ui.theme.TalonTheme
import io.nisfeb.talon.ui.theme.ThemePreference
import io.nisfeb.talon.urbit.FakeAiSettings
import io.nisfeb.talon.urbit.FakeShip
import io.nisfeb.talon.urbit.UrbitSession
import kotlin.test.Test
import kotlinx.coroutines.cancel
import kotlinx.datetime.toInstant
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Settings, as the screen writes them: each control changes the stored
 * setting the rest of the app reads, and shows what is stored.
 */
@OptIn(ExperimentalTestApi::class)
class SettingsScreenTest {
    private val ui = InMemoryUiSettings()
    private val theme = InMemoryThemePreference()
    private val patpChanges = mutableListOf<Boolean>()
    private val did = java.util.concurrent.CopyOnWriteArrayList<String>()
    private val pictures = okio.FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "talon-settings-pictures-${System.nanoTime()}"

    @kotlin.test.AfterTest
    fun cleanPictures() = okio.FileSystem.SYSTEM.deleteRecursively(pictures)

    /** One switch for the whole process: left on, later tests saw addresses for names. */
    @kotlin.test.AfterTest
    fun showNamesAgain() = ShipNames.setAlwaysPatp(false)

    private fun settings(
        health: NotificationHealth? = null,
        probe: SystemNotificationProbe = NoopSystemNotificationProbe,
        calls: CallController? = null,
        updateState: io.nisfeb.talon.update.UpdateState? = null,
        pinCandidates: List<Pair<String, String>> = emptyList(),
        ai: FakeAiSettings = FakeAiSettings(),
        dictation: Dictation? = null,
        micPicker: DesktopMicPicker = DesktopMicPicker.Noop,
        fontRepo: FontRepo? = null,
        stickerRepo: io.nisfeb.talon.urbit.StickerRepo? = null,
        allGroups: (suspend (String) -> Int)? = null,
        startOn: io.nisfeb.talon.ui.screens.SettingsPage? = null,
        // Never the app's own data dir: Remove empties this one.
        files: io.nisfeb.talon.ui.ChatBackgroundFiles = io.nisfeb.talon.ui.ChatBackgroundFiles(pictures),
        block: ComposeUiTest.() -> Unit,
    ) = runComposeUiTest {
        setContent {
            CompositionLocalProvider(
                LocalDictation provides dictation,
                LocalDesktopMicPicker provides micPicker,
                LocalFontRepo provides fontRepo,
                io.nisfeb.talon.urbit.LocalStickerRepo provides stickerRepo,
                LocalClipboardManager provides object : ClipboardManager {
                    override fun getText(): AnnotatedString? = null
                    override fun setText(annotatedString: AnnotatedString) { did += "copied ${annotatedString.text}" }
                },
            ) {
                TalonTheme(darkTheme = false) {
                    SettingsScreen(
                        aiSettings = ai, themePreference = theme, uiSettings = ui, onBack = {},
                        onOpenShareLoginQr = { did += "login qr" },
                        onAlwaysPatpChanged = { patpChanges += it },
                        notificationHealth = health, systemNotificationProbe = probe, callController = calls,
                        updateState = updateState,
                        homePinCandidates = pinCandidates,
                        onSetAllGroupsNotify = allGroups,
                        startOn = startOn,
                        chatBackgroundFiles = files,
                    )
                }
            }
        }
        waitForIdle()
        block()
    }

    // sneagan, 2026-11-06: a picture behind the bubbles, not a colour;
    // colours are the theme's.
    @Test
    fun `a background picture shows small, and Remove takes it off this device`() {
        val files = io.nisfeb.talon.ui.ChatBackgroundFiles(pictures)
        ui.setChatBackgroundImage(files.write(byteArrayOf(1, 2, 3)))
        settings(files = files) {
            tap("Chats")
            waitUntil(timeoutMillis = 5_000) {
                onAllNodes(androidx.compose.ui.test.hasContentDescription("Your background picture")).fetchSemanticsNodes().isNotEmpty()
            }
            assertTrue(shows("Change"))
            tap("Remove")
            waitForIdle()
            assertEquals("", ui.chatBackgroundImage.value)
            assertEquals(emptyList(), okio.FileSystem.SYSTEM.list(pictures), "the file goes with it")
            assertTrue(shows("Choose a picture"))
        }
    }

    private fun ComposeUiTest.tap(text: String) {
        val node = onAllNodesWithText(text)[0]
        runCatching { node.performScrollTo() }
        node.performClick()
        waitForIdle()
    }

    /** The switch drawn nearest [label]: the rows share one parent, so nearness is what ties them. */
    private fun ComposeUiTest.switchBeside(label: String): androidx.compose.ui.test.SemanticsNodeInteraction {
        runCatching { onAllNodesWithText(label)[0].performScrollTo() }
        val y = onAllNodesWithText(label)[0].fetchSemanticsNode().boundsInRoot.center.y
        val switches = onAllNodes(isToggleable())
        val nearest = switches.fetchSemanticsNodes().indices
            .minBy { kotlin.math.abs(switches[it].fetchSemanticsNode().boundsInRoot.center.y - y) }
        return switches[nearest]
    }

    // 2026-11-08: who can reach you, in one place under Notifications.
    @Test
    fun `who can message you, quiet hours and favourites are set under Notifications`() = settings {
        tap("Notifications")
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Who can reach you").fetchSemanticsNodes().isNotEmpty() }
        tap("People I've added")
        assertEquals(io.nisfeb.talon.ui.WhoCanMessage.Added, ui.reach.value.whoCanMessage)
        assertTrue(onAllNodesWithText("waits under Requests", substring = true).fetchSemanticsNodes().isNotEmpty(), "said what it means")
        switchBeside("Quiet hours").performClick()
        waitForIdle()
        assertTrue(ui.reach.value.quiet.on)
        assertTrue(ui.reach.value.quiet.zone.isNotEmpty(), "the zone goes with it, for the relay")
        assertTrue(onAllNodesWithText("From 10:00 PM").fetchSemanticsNodes().isNotEmpty() && onAllNodesWithText("to 7:00 AM").fetchSemanticsNodes().isNotEmpty())
        tap("Anyone")
        assertEquals(io.nisfeb.talon.ui.WhoCanMessage.Anyone, ui.reach.value.whoCanMessage)
    }

    @Test
    fun `the theme is stored as chosen`() = settings {
        tap("Dark")
        assertEquals(ThemePreference.Mode.Dark, theme.mode.value)
        tap("Light")
        assertEquals(ThemePreference.Mode.Light, theme.mode.value)
        tap("System")
        assertEquals(ThemePreference.Mode.System, theme.mode.value)
    }

    // "the ability for the user to change the font and font size".
    @Test
    fun `the font is chosen for every device, and the text size for this one`() = settings {
        tap("Serif")
        assertEquals(FontSettings.SERIF, ui.fontSettings.value.family)
        // The font's System, not the theme's, which comes first.
        onAllNodesWithText("System").let { it[it.fetchSemanticsNodes().size - 1] }.performScrollTo().performClick()
        assertEquals(null, ui.fontSettings.value.family)
        onNode(androidx.compose.ui.test.SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsActions.SetProgress))
            .performScrollTo()
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetProgress) { it(1.5f) }
        assertEquals(1.5f, ui.fontScale.value, 0.001f)
        // Desktop zooms the whole window (isWholeWindowZoom).
        assertTrue(shows("Zoom · 150%"))
    }

    @Test
    fun `an installed font is listed, chosen, and removed from all devices after asking`() {
        ui.setFontSettings(FontSettings(listOf(InstalledFont("f1", "Testa"), InstalledFont("f2", "Testa", 700)), family = null))
        val tmp = kotlin.io.path.createTempDirectory(prefix = "talon-fonts-ui-").toFile()
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob())
        val http = io.ktor.client.HttpClient(io.ktor.client.engine.mock.MockEngine { req ->
            did += "${req.method.value} ${req.url.encodedPath}"
            respond("", io.ktor.http.HttpStatusCode.OK)
        })
        val repo = FontRepo(ui, FontShip(http, { "https://ship.test" }, { null }), scope, FontFiles(okio.Path.Companion.run { tmp.absolutePath.toPath() }))
        try {
            settings(fontRepo = repo) {
                assertTrue(shows("Testa · 2 files"))
                tap("Testa")
                assertEquals("Testa", ui.fontSettings.value.family)
                tap("Remove")
                assertTrue(shows("Remove Testa?"))
                onAllNodesWithText("Remove").let { it[it.fetchSemanticsNodes().size - 1] }.performClick()
                waitForIdle()
                assertTrue(ui.fontSettings.value.fonts.isEmpty())
                assertEquals(listOf("f1", "f2"), ui.fontSettings.value.removed)
                assertEquals(null, ui.fontSettings.value.family)
                waitUntil(timeoutMillis = 5_000) { did.count { it.startsWith("DELETE") } == 2 }
                assertTrue("DELETE /grubbery/api/file/talon/fonts/f1.font" in did, did.toString())
            }
        } finally {
            scope.coroutineContext[kotlinx.coroutines.Job]!!.cancel()
            tmp.deleteRecursively()
        }
    }

    @Test
    fun `density and the home list's order are stored as chosen`() = settings {
        tap("Appearance")
        assertTrue(shows("Dense") && shows("Default") && shows("Roomy"), "density preset subtitles show")
        assertTrue(
            onAllNodes(androidx.compose.ui.test.hasContentDescription("Compact density preview")).fetchSemanticsNodes().isNotEmpty() &&
                onAllNodes(androidx.compose.ui.test.hasContentDescription("Comfortable density preview")).fetchSemanticsNodes().isNotEmpty() &&
                onAllNodes(androidx.compose.ui.test.hasContentDescription("Cozy density preview")).fetchSemanticsNodes().isNotEmpty(),
            "Gmail-style visual density thumbnails show under Appearance",
        )
        tap("Compact")
        assertEquals(Density.Compact, ui.density.value)
        tap("Cozy")
        assertEquals(Density.Cozy, ui.density.value)
        tap("Chats")
        tap("Host order")
        assertEquals(GroupChannelOrder.HostOrder, ui.groupChannelOrder.value)
        tap("Saved order")
        assertEquals(FolderItemOrder.Manual, ui.folderItemOrder.value)
    }

    @Test
    fun `showing raw ship names is switched and reported`() = settings {
        tap("General")
        switchBeside("Always show addresses").performClick()
        waitForIdle()
        assertEquals(listOf(true), patpChanges)
        switchBeside("Always show addresses").assertIsOn()
    }

    // The local comet's Terminal link opened the Urbit tab once the comet
    // moved to Experimental, and that tab holds only the Login QR row.
    @Test
    fun `the way in to the local ship opens the tab it lives on`() = settings(startOn = io.nisfeb.talon.ui.screens.SettingsPage.Experimental) {
        assertTrue(shows("Power features"), "Experimental is open")
    }

    @Test
    fun `startOn Ai opens AI`() = settings(startOn = io.nisfeb.talon.ui.screens.SettingsPage.Ai) {
        assertTrue(onAllNodes(androidx.compose.ui.test.hasText("AI") and androidx.compose.ui.test.isSelected()).fetchSemanticsNodes().isNotEmpty(), "the AI row is the chosen one")
        assertFalse(shows("Power features"))
        assertFalse(shows("Density"))
    }

    // ─── One rhythm: heading, gap and width ────────────────────────

    /** Opens each page of the rail in turn, with its name. */
    private fun ComposeUiTest.eachPage(block: (SettingsPage) -> Unit) {
        for (page in SettingsPage.entries) {
            val rail = onAllNodesWithText(page.label).fetchSemanticsNodes()
            if (rail.isEmpty()) continue
            onAllNodesWithText(page.label).onFirst().performClick()
            waitForIdle()
            block(page)
        }
    }

    @Test
    fun `every page's content is at most 640dp wide at 1280dp`() = settings {
        eachPage { page ->
            val b = onNodeWithTag("SettingsBody").getBoundsInRoot()
            val w = b.right - b.left
            assertTrue(w <= 640.dp, "$page is $w wide")
        }
    }

    @Test
    fun `every heading on every page is one weight and one size`() = settings {
        val seen = mutableSetOf<Pair<Any?, Any?>>()
        var headings = 0
        eachPage { page ->
            val nodes = onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)).fetchSemanticsNodes()
            for (n in nodes) {
                val results = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
                n.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(results)
                val style = results.firstOrNull()?.layoutInput?.style ?: continue
                seen += style.fontWeight to style.fontSize
                headings++
            }
        }
        assertTrue(headings >= 8, "the pages have headings, found $headings")
        assertEquals(1, seen.size, "one heading style, got $seen")
    }

    @Test
    fun `Font and Zoom on Appearance are headings like Theme and Density`() = settings {
        tap("Appearance")
        waitForIdle()
        val headings = onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)).fetchSemanticsNodes()
            .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty().map { t -> t.text } }
        for (name in listOf("Theme", "Density", "Font")) assertTrue(name in headings, "$name is a heading, got $headings")
        assertTrue(headings.any { it.startsWith("Zoom") || it.startsWith("Text size") }, "the zoom title is a heading, got $headings")
    }

    @Test
    fun `the page is called Your node, and Urbit is not a page name`() = settings {
        assertTrue(shows("Your node"))
        assertTrue(onAllNodesWithText("Urbit").fetchSemanticsNodes().isEmpty())
        tap("Your node")
        assertFalse(shows("Your Groundwire is an instance of"))
        assertTrue(shows("From here you sign in on your other devices"))
    }

    @Test
    fun `startOn Node opens Your node`() = settings(startOn = io.nisfeb.talon.ui.screens.SettingsPage.Node) {
        assertTrue(shows("Login QR generator"), "the node page is open")
    }

    @Test
    fun `the Chats tab's switches store what they show`() = settings {
        tap("Chats")
        assertFalse(ui.hideComposerButtons.value)
        switchBeside("Hide composer buttons").performClick()
        waitForIdle()
        assertTrue(ui.hideComposerButtons.value)
        switchBeside("Hide composer buttons").assertIsOn()

        tap("Experimental")
        switchBeside("Power features").performClick()
        waitForIdle()
        assertTrue(ui.powerFeaturesEnabled.value)

        tap("Chats")
        val before = ui.swipeQuotes.value
        tap(if (before) "Replies in its thread" else "Quotes it")
        assertEquals(!before, ui.swipeQuotes.value)

        assertTrue(ui.chatBubbles.value)
        assertTrue(shows("Telegram-style") && shows("Slack-style"), "layout style subtitles show")
        assertTrue(
            onAllNodes(androidx.compose.ui.test.hasContentDescription("Telegram-style bubbles layout preview")).fetchSemanticsNodes().isNotEmpty() &&
                onAllNodes(androidx.compose.ui.test.hasContentDescription("Slack-style rows layout preview")).fetchSemanticsNodes().isNotEmpty(),
            "Gmail-style layout thumbnails show under Chats",
        )
        assertTrue(shows("Background") && shows("Choose a picture"), "a background picture is offered with bubbles")
        assertTrue(shows("take their colours from your theme"))
        tap("Rows")
        assertFalse(ui.chatBubbles.value)
        // Home has no bubbles, so its picture is offered in rows too.
        assertTrue(shows("Choose a picture"), "offered in rows, for Home")
        assertFalse(shows("take their colours from your theme"), "the bubbles' note goes with them")
        tap("Bubbles")
        assertTrue(ui.chatBubbles.value)

        // sneagan, 2026-11-08: groups are cards only, with no choice.
        assertTrue(onAllNodesWithText("Cards").fetchSemanticsNodes().isEmpty(), "no List or Cards choice")
    }

    private fun ComposeUiTest.shows(text: String) = onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    // ─── Appearance: own themes and accent ─────────────────────────

    private fun withDusk(active: Boolean) = ui.setThemeSettings(
        io.nisfeb.talon.ui.theme.ThemeSettings(
            listOf(io.nisfeb.talon.ui.theme.CustomTheme.blank(dark = true, id = "a1").copy(name = "Dusk")),
            activeId = "a1".takeIf { active },
        ),
    )

    /** Whether the theme row's chip of that name is the chosen one (the first, above the font's own System). */
    private fun ComposeUiTest.chosen(label: String) =
        onAllNodesWithText(label).onFirst().fetchSemanticsNode().config
            .getOrNull(androidx.compose.ui.semantics.SemanticsProperties.Selected) == true

    @Test
    fun `the theme row holds System, Light, Dark and every custom theme together`() {
        withDusk(active = false)
        settings {
            val tops = listOf("System", "Light", "Dark", "Dusk", "New theme").map {
                onAllNodesWithText(it).onFirst().getBoundsInRoot().top
            }
            assertEquals(1, tops.toSet().size, "one row: $tops")
            assertFalse(shows("Built-in"))
            assertTrue(chosen("System"), "the mode is the chosen one while no custom theme is")
        }
    }

    @Test
    fun `choosing Dark while a custom theme is active turns the custom theme off`() {
        withDusk(active = true)
        settings {
            assertTrue(chosen("Dusk"), "Dusk is chosen")
            assertFalse(chosen("System"), "and System is not")
            tap("Dark")
            assertEquals(null, ui.themeSettings.value.activeId)
            assertEquals(ThemePreference.Mode.Dark, theme.mode.value)
            assertTrue(chosen("Dark"), "Dark is chosen")
            assertFalse(chosen("Dusk"), "Dusk is not")
            assertEquals(listOf("Dusk"), ui.themeSettings.value.themes.map { it.name }, "the theme is kept")
        }
    }

    @Test
    fun `choosing a custom theme sets it and leaves the mode`() {
        withDusk(active = false)
        theme.setMode(ThemePreference.Mode.Light)
        settings {
            tap("Dusk")
            assertEquals("a1", ui.themeSettings.value.activeId)
            assertEquals(ThemePreference.Mode.Light, theme.mode.value)
            assertTrue(chosen("Dusk") && !chosen("Light"))
        }
    }

    @Test
    fun `Edit and Delete show only for a custom theme`() {
        withDusk(active = false)
        settings {
            assertFalse(onAllNodesWithText("Delete").fetchSemanticsNodes().isNotEmpty())
            tap("Dusk")
            assertTrue(shows("Edit") && shows("Delete"))
            tap("Light")
            assertFalse(onAllNodesWithText("Delete").fetchSemanticsNodes().isNotEmpty())
        }
    }

    @Test
    fun `deleting the active theme still asks first and keeps the others`() {
        withDusk(active = true)
        settings {
            tap("Delete")
            assertEquals(1, ui.themeSettings.value.themes.size, "asked first")
            onAllNodesWithText("Delete").onLast().performClick()
            waitForIdle()
            assertTrue(ui.themeSettings.value.themes.isEmpty() && ui.themeSettings.value.activeId == null)
        }
    }

    @Test
    fun `a new theme saves only when named with good colours, is used, and is deleted`() = settings {
        tap("Appearance")
        tap("New theme")
        onNodeWithText("Save and use").performScrollTo().assertIsNotEnabled()
        onNode(hasSetTextAction() and hasText("Theme name")).performTextInput("Dusk")
        onNodeWithText("Save and use").assertIsEnabled()
        // The first colour field after the search box and the name is Primary.
        val primary = onAllNodes(hasSetTextAction())[2]
        primary.performTextReplacement("#33669")
        onNodeWithText("Save and use").assertIsNotEnabled()
        primary.performTextReplacement("#336699")
        tap("Save and use")
        val saved = ui.themeSettings.value.active!!
        assertEquals("Dusk" to "#336699", saved.name to saved.primary)
        assertTrue(!shows("Save and use"), "the editor closes")

        tap("Delete")
        assertTrue(ui.themeSettings.value.themes.isNotEmpty(), "asked first")
        onAllNodesWithText("Delete").onLast().performClick()
        waitForIdle()
        assertTrue(ui.themeSettings.value.themes.isEmpty() && ui.themeSettings.value.activeId == null)
    }

    @Test
    fun `more colours start Auto, set from what was drawn, go back to Auto, and save whole`() = settings {
        tap("Appearance")
        tap("New theme")
        onNode(hasSetTextAction() and hasText("Theme name")).performTextInput("Dusk")
        tap("More colours")
        assertEquals(10, onAllNodesWithText("Auto").fetchSemanticsNodes().size, "all ten derived")
        // Set Links: it starts from the standard blue.
        val autoRows = onAllNodesWithText("Set")
        autoRows[5].performScrollTo().performClick()
        waitForIdle()
        onNodeWithText("#2962FF").assertExists()
        tap("Save and use")
        val saved = ui.themeSettings.value.active!!
        assertEquals("#2962FF" to "", saved.link to saved.text, "set, and the others written as Auto")

        tap("Edit")
        tap("More colours (1 set)")
        onAllNodesWithText("Auto")[5].performScrollTo().performClick()
        waitForIdle()
        tap("Save and use")
        assertEquals("", ui.themeSettings.value.active!!.link, "back to Auto")
    }

    // sneagan, 2026-11-05: the theme tooling sets the owner's bubbles, their
    // contacts' and everyone else's.
    @Test
    fun `a theme sets its bubbles' colours, a contact's among them, from what Auto drew`() = settings {
        tap("Appearance")
        tap("New theme")
        onNode(hasSetTextAction() and hasText("Theme name")).performTextInput("Dusk")
        tap("More colours")
        assertTrue(shows("My bubbles") && shows("Contacts' bubbles") && shows("Others' bubbles") && shows("Unread badges"))
        // The eighth extra is the contacts' bubbles.
        onAllNodesWithText("Set")[7].performScrollTo().performClick()
        waitForIdle()
        tap("Save and use")
        val saved = ui.themeSettings.value.active!!
        assertTrue(parseHexColor(saved.bubbleContact.orEmpty()) != null, "set: ${saved.bubbleContact}")
        assertEquals("" to "", saved.bubbleMine to saved.bubbleTheirs, "the others written as Auto")
    }

    @Test
    fun `a custom accent is applied only as a real colour`() = settings {
        switchBeside("Custom accent color").performClick()
        tap("Custom hex")
        val hex = onAllNodes(hasSetTextAction())[1] // [0] is the search box
        hex.performTextInput("#12")
        onNodeWithText("Apply").assertIsNotEnabled()
        hex.performTextReplacement("#123456")
        tap("Apply")
        assertEquals("#123456", ui.accentSettings.value.customHex)
        assertEquals(AccentMode.Custom, ui.accentSettings.value.mode)
    }

    // ─── Home ──────────────────────────────────────────────────────

    private fun homeWith(vararg widgets: HomeWidget) = ui.setHomeLayout(HomeLayoutCodec.encode(HomeLayout(widgets.toList())))

    private fun widget(kind: HomeWidgetKind) = HomeLayoutCodec.decode(ui.homeLayout.value).widgets.first { it.kind == kind }

    @Test
    fun `the Home tab stores the dial's units and each widget's own settings`() {
        homeWith(HomeWidget(HomeWidgetKind.MESSAGES), HomeWidget(HomeWidgetKind.CALENDAR), HomeWidget(HomeWidgetKind.STATUS))
        settings(pinCandidates = listOf("~bus" to "Bus", "~nec" to "Nec")) {
            tap("Home")
            tap("Celsius")
            assertTrue(!ui.homeFahrenheit.value)

            tap("8")
            assertEquals(8, widget(HomeWidgetKind.MESSAGES).count)
            tap("Next 6 hours")
            assertEquals(CalendarRange.NEXT_6_HOURS, widget(HomeWidgetKind.CALENDAR).calendarRange)
            tap("Nec")
            assertEquals(listOf("~nec"), widget(HomeWidgetKind.STATUS).pinned)

            switchBeside("Chat").performClick()
            waitForIdle()
            assertTrue(!widget(HomeWidgetKind.MESSAGES).visible)
        }
    }

    @Test
    fun `the Home list in Settings names the widget Needs you`() {
        homeWith(HomeWidget(HomeWidgetKind.NEEDS), HomeWidget(HomeWidgetKind.MESSAGES))
        settings {
            tap("Home")
            assertTrue(shows("Needs you"), "the row is named as Home names it")
        }
    }

    // The hour sat under Home's dial, while chats, search and the calendar
    // each kept a clock of their own.
    @Test
    fun `the clock is chosen once, under General, and every time shown follows it`() {
        settings {
            tap("General")
            tap("24-hour")
            assertTrue(ui.homeTwentyFourHour.value)
            val oneTwentySixPm = kotlinx.datetime.LocalDateTime(2026, 7, 10, 13, 26)
                .toInstant(kotlinx.datetime.TimeZone.currentSystemDefault()).toEpochMilliseconds()
            io.nisfeb.talon.util.ClockStyle.twentyFourHour.value = ui.homeTwentyFourHour.value
            assertEquals("13:26", io.nisfeb.talon.util.formatClock(oneTwentySixPm))
            tap("12-hour")
            io.nisfeb.talon.util.ClockStyle.twentyFourHour.value = ui.homeTwentyFourHour.value
            assertEquals("1:26 PM", io.nisfeb.talon.util.formatClock(oneTwentySixPm))
        }
    }

    @Test
    fun `no more can be pinned once the statuses widget is full`() {
        val people = (1..HOME_PINNED_MAX + 1).map { "~p$it" to "Person $it" }
        homeWith(HomeWidget(HomeWidgetKind.STATUS, pinned = people.take(HOME_PINNED_MAX).map { it.first }))
        settings(pinCandidates = people) {
            tap("Home")
            onNodeWithText("Person ${HOME_PINNED_MAX + 1}").performScrollTo().assertIsNotEnabled()
            tap("Person 1")
            assertEquals(HOME_PINNED_MAX - 1, widget(HomeWidgetKind.STATUS).pinned.size)
            onNodeWithText("Person ${HOME_PINNED_MAX + 1}").assertIsEnabled()
        }
    }

    // ─── Notifications ─────────────────────────────────────────────

    private fun probe(state: SystemNotificationState) = object : SystemNotificationProbe {
        override fun snapshot() = state
        override fun openBatteryOptimizationSettings() = did.add("battery")
        override fun openAppDetailsSettings() = did.add("app")
        override fun openFullScreenIntentSettings() = did.add("ring")
        override fun openCallLogIntegrationSettings() = did.add("call log")
    }

    @Test
    fun `the health panel names what would drop notifications, and each fix opens its settings`() = settings(
        health = NotificationHealth().apply {
            markSseEvent(System.currentTimeMillis() - 90_000)
            repeat(3) { incrementForceReconnects() }
            addRecoveredEvents(2)
        },
        probe = probe(
            SystemNotificationState(
                notificationsAllowed = false, batteryOptimizationsExempt = false, backgroundRestricted = true,
                fullScreenIntentAllowed = false, callAccountRegistered = true, callLogIsVoip = true,
                telecomEvents = listOf("first thing", "second thing"),
            ),
        ),
    ) {
        tap("Notifications")
        for (text in listOf(
            "reconnecting…", "1m ago", "never", "Force-reconnects (this session)", "Events recovered by sync",
            "blocked — fix in Settings", "throttled — fix in Settings", "RESTRICTED — fix in Settings",
            "logged as VoIP calls", "second thing\nfirst thing",
        )) assertTrue(shows(text), text)
        for (fix in listOf("Fix ring", "Call log", "Fix battery", "App settings")) tap(fix)
        assertEquals(listOf("ring", "call log", "battery", "app"), did.toList())
    }

    @Test
    fun `a healthy device offers nothing to fix`() = settings(
        health = NotificationHealth().apply { markSseConnected(true); markReconcileSuccess(System.currentTimeMillis() - 2 * 3_600_000L) },
        probe = probe(SystemNotificationState(notificationsAllowed = true, batteryOptimizationsExempt = true, backgroundRestricted = false, callAccountRegistered = true)),
    ) {
        tap("Notifications")
        assertTrue(shows("connected") && shows("2h ago") && shows("exempt") && shows("account registered"))
        for (fix in listOf("Fix ring", "Call log", "Fix battery", "App settings", "Force-reconnects")) assertTrue(!shows(fix), fix)
    }

    @Test
    fun `Stickers section lists installed packs and deletes one after confirmation`() {
        val dir = kotlin.io.path.createTempDirectory("talon-settings-stickers-").toFile()
        val db = androidx.room.Room.databaseBuilder<io.nisfeb.talon.data.AppDatabase>(java.io.File(dir, "t.db").absolutePath)
            .setDriver(androidx.sqlite.driver.bundled.BundledSQLiteDriver())
            .fallbackToDestructiveMigration(dropAllTables = true)
            .build()
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
        val http = io.ktor.client.HttpClient(io.ktor.client.engine.mock.MockEngine { respond("", io.ktor.http.HttpStatusCode.NotFound) })
        val repo = io.nisfeb.talon.urbit.StickerRepo(db, http, { _, _, _, _, _, _ -> "" }, { "~zod" }, null, scope = scope)
        val pack = io.nisfeb.talon.data.StickerPackEntity(
            packId = "cats", title = "Cool Cats", author = "~zod", source = "custom",
            manifestUrl = "https://cdn.example.com/cats/pack.json", version = 1, sortOrder = 0,
            coverUrl = "https://cdn.example.com/cats/s1.webp", installedAtMs = 1L, updatedAtMs = 1L,
        )
        kotlinx.coroutines.runBlocking {
            db.stickers().replacePackAndStickers(
                pack,
                listOf(io.nisfeb.talon.data.StickerEntity("cats", "s1", 0, "🐱", 512, 512, "image/webp", false, "h1", "https://cdn.example.com/cats/s1.webp")),
            )
        }
        try {
            settings(stickerRepo = repo) {
                waitUntil(timeoutMillis = 5_000) { shows("Cool Cats") }
                onNodeWithText("Delete").performScrollTo().performClick()
                onNodeWithText("Delete \"Cool Cats\"?").assertExists()
                onNodeWithText("Cancel").performClick()
                assertEquals(1, kotlinx.coroutines.runBlocking { db.stickers().allPacks().size })

                onNodeWithText("Delete").performScrollTo().performClick()
                onAllNodesWithText("Delete").onLast().performClick()
                waitUntil(timeoutMillis = 5_000) { shows("No sticker packs installed yet.") }
                assertEquals(0, kotlinx.coroutines.runBlocking { db.stickers().allPacks().size })
            }
        } finally {
            scope.cancel()
            io.nisfeb.talon.urbit.closeAfter(db)
            dir.deleteRecursively()
        }
    }

    // ─── About ─────────────────────────────────────────────────────

    @Test
    fun `About says when the ship's calling desk is behind, and copies it with the version`() {
        val ship = FakeShip("~zod").apply { scries["trunk/version"] = """{"wire":8}""" }
        val controller = CallController(UrbitSession(ship.http, ship.session).apply { tryRestore("~zod") }, CallEngineProvider { error("no media") })
        controller.start()
        try {
            settings(calls = controller) {
                waitUntil(timeoutMillis = 10_000) { controller.wire.value == 8 }
                tap("About")
                waitUntil(timeoutMillis = 5_000) { shows("so your node's copy is behind") }
                assertTrue(shows(io.nisfeb.talon.TalonBuild.versionName))
                tap("Copy version info")
                val copied = did.single()
                assertTrue(io.nisfeb.talon.TalonBuild.versionName in copied && "%trunk wire 8 (app speaks ${io.nisfeb.talon.call.TrunkWire.WIRE_VERSION})" in copied, copied)
            }
        } finally {
            controller.stop()
        }
    }

    // Report a bug (2026-10-11): from About, to the developer's ship.
    @Test
    fun `About offers to report a bug`() = settings {
        tap("About")
        tap("Report a bug")
        waitUntil(timeoutMillis = 5_000) { shows("What went wrong?") }
        assertTrue(shows(io.nisfeb.talon.ui.BUG_REPORT_TO), "it says where the report goes")
        tap("Cancel")
        waitUntil(timeoutMillis = 5_000) { !shows("What went wrong?") }
    }

    @Test
    fun `without calling, About leaves the desk out`() = settings {
        tap("About")
        assertTrue(shows("github.com/nisfeb/talon") && !shows("Your node's calling app"))
        tap("Copy version info")
        assertTrue("%trunk" !in did.single())
    }

    @Test
    fun `About offers a dismissed update and a manual check for updates`() {
        val manifest = io.nisfeb.talon.update.UpdateManifest(
            versionCode = 999,
            versionName = "9.9.9",
            url = "https://example.test/t.apk",
            sha256 = "a".repeat(64),
            minSdk = 26,
            changelog = "Bug fixes.",
            mandatory = false,
        )
        var served: io.nisfeb.talon.update.UpdateManifest? = null
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default)
        val updateState = io.nisfeb.talon.update.UpdateState(
            scope = scope,
            runtime = io.nisfeb.talon.update.StaticUpdateRuntime(versionCode = 500),
            installer = object : io.nisfeb.talon.update.UpdateInstallerHook {
                override suspend fun download(
                    manifest: io.nisfeb.talon.update.UpdateManifest,
                    onProgress: (Int) -> Unit,
                    onReady: (String) -> Unit,
                    onFailure: (String) -> Unit,
                ) {
                    did += "download ${manifest.versionName}"
                    onReady("/tmp/t.apk")
                }

                override fun install(apkPath: String) {
                    did += "install $apkPath"
                }

                override val readyHint = "Verified — ready."
            },
            checker = object : io.nisfeb.talon.update.UpdateChecker {
                override suspend fun check() = served
                override suspend fun checkNow() = served
            },
        )
        try {
            // Even after dismissing the banner, About still shows the update
            // (without a close button) and lets the user download + install it.
            updateState.onManifest(manifest)
            updateState.dismiss()
            settings(updateState = updateState) {
                tap("About")
                assertTrue(shows("Groundwire 9.9.9 available"), "dismissed update still offered in About")
                assertTrue(shows("Check for updates"))
                tap("Groundwire 9.9.9 available")
                waitUntil(timeoutMillis = 5_000) { shows("Click to install 9.9.9") }
                tap("Click to install 9.9.9")
                assertEquals(listOf("download 9.9.9", "install /tmp/t.apk"), did.toList())
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `About check for updates reports when already up to date and hides check when unsupported`() {
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default)
        val upToDate = io.nisfeb.talon.update.UpdateManifest(
            versionCode = 500,
            versionName = "1.8.54",
            url = "https://example.test/t.apk",
            sha256 = "a".repeat(64),
            minSdk = 26,
            changelog = "",
            mandatory = false,
        )
        val checkable = io.nisfeb.talon.update.UpdateState(
            scope = scope,
            runtime = io.nisfeb.talon.update.StaticUpdateRuntime(versionCode = 500),
            installer = io.nisfeb.talon.update.NoopUpdateInstallerHook(),
            checker = object : io.nisfeb.talon.update.UpdateChecker {
                override suspend fun check() = upToDate
                override suspend fun checkNow() = upToDate
            },
        )
        val iosLike = io.nisfeb.talon.update.UpdateState(
            scope = scope,
            runtime = io.nisfeb.talon.update.StaticUpdateRuntime(versionCode = 500),
            installer = io.nisfeb.talon.update.NoopUpdateInstallerHook(),
        )
        try {
            settings(updateState = checkable) {
                tap("About")
                tap("Check for updates")
                waitUntil(timeoutMillis = 5_000) { shows("You're on the latest version.") }
            }
            settings(updateState = iosLike) {
                tap("About")
                assertFalse(shows("Check for updates"), "iOS-like build without checker hides Check for updates")
            }
        } finally {
            scope.cancel()
        }
    }

    // ─── the AI tab's assistant extras, and Account ────────────────

    private fun assistantOn() = FakeAiSettings(io.nisfeb.talon.ai.paidSettings())

    @Test
    fun `a system prompt is edited under advanced, saved as changed, and reset to the default saves nothing`() {
        val ai = assistantOn()
        settings(ai = ai) {
            tap("AI")
            assertTrue(onAllNodesWithText("Edit Assistant instructions").fetchSemanticsNodes().isEmpty(), "under Advanced, out of the way")
            tap("Advanced")
            tap("Edit Assistant instructions")
            // The dialog's box, which comes last: the screen has key fields of its own.
            onAllNodes(hasSetTextAction()).onLast().performTextReplacement("Be brief.")
            // The dialog's, which comes last: a provider with no list yet has a Save of its own.
            onAllNodesWithText("Save").onLast().performClick()
            waitForIdle()
            assertEquals("Be brief.", ai.state.value.prompt(io.nisfeb.talon.ai.AiSettings.PromptKind.Assistant))
            tap("Edit Assistant instructions (changed)")
            onNodeWithText("Reset to default").performClick()
            onAllNodesWithText("Save").onLast().performClick()
            waitForIdle()
            assertEquals("", ai.state.value.prompt(io.nisfeb.talon.ai.AiSettings.PromptKind.Assistant), "the default is kept as no override, so improvements reach it")
        }
    }

    // The assistant row says loops run on it: they show, and run, only while it is on.
    @Test
    fun `loops show only while the assistant is on`() {
        settings(ai = assistantOn()) {
            tap("AI")
            assertTrue(onAllNodesWithText("Loops").fetchSemanticsNodes().isNotEmpty())
        }
        settings(ai = FakeAiSettings(io.nisfeb.talon.ai.AiSettings.Config(provider = io.nisfeb.talon.ai.AiSettings.Provider.Anthropic, apiKey = "sk-ant", model = null))) {
            tap("AI")
            assertTrue(onAllNodesWithText("Loops").fetchSemanticsNodes().isEmpty(), "a key alone does not run them")
        }
    }

    @Test
    fun `the login QR generator opens from Your node`() = settings {
        tap("Your node")
        tap("Login QR generator")
        assertEquals(listOf("login qr"), did.toList())
    }

    // Shortcuts are set here: click one, press its keys. A combo another
    // action had moves, and says so; a key alone is refused.
    @Test
    fun `a shortcut is set by pressing its keys, and moves from the action that had it`() {
        val mac = io.nisfeb.talon.util.isMacOsHost
        settings {
            tap("Keyboard shortcuts")
            val search = defaultKeybinds(mac).getValue("search").label(mac)
            onAllNodesWithText(search)[0].performScrollTo()
            // Mail: a key on its own is typing, and is refused.
            onAllNodesWithText("None")[2].performScrollTo().performClick()
            waitForIdle()
            onAllNodesWithText("Press keys…")[0].performKeyInput { pressKey(Key.M) }
            waitForIdle()
            assertTrue(onAllNodesWithText("a key on its own is typing", substring = true).fetchSemanticsNodes().isNotEmpty())
            // Search's own keys: Mail takes them, Search has none.
            onAllNodesWithText("Press keys…")[0].performKeyInput {
                withKeyDown(if (mac) Key.MetaLeft else Key.CtrlLeft) { pressKey(Key.K) }
            }
            waitForIdle()
            assertEquals(defaultKeybinds(mac)["search"], ui.keybinds.value["open:Mail"])
            assertTrue("search" in ui.keybinds.value && ui.keybinds.value["search"] == null)
            assertTrue(onAllNodesWithText("was for Search", substring = true).fetchSemanticsNodes().isNotEmpty())
            tap("Restore the defaults")
            assertTrue(ui.keybinds.value.isEmpty())
        }
    }

    @Test
    fun `experimental switches sit apart from everyday ones`() = settings {
        assertTrue(!shows("Power features"))
        tap("Chats")
        assertTrue(shows("Hide composer buttons") && !shows("Power features"))
        tap("Experimental")
        waitUntil(timeoutMillis = 5_000) { shows("Power features") }
        assertTrue(!shows("Hide composer buttons"))
    }

    @Test
    fun `Notifications says what notifies you, and sets every group's level at once`() {
        val set = mutableListOf<String>()
        settings(allGroups = { level -> set += level; 3 }) {
            tap("Notifications")
            waitUntil(timeoutMillis = 5_000) { shows("What notifies you") }
            assertTrue(shows("Direct messages") && shows("When you are mentioned"))
            tap("Off")
            waitUntil(timeoutMillis = 5_000) { shows("Set for 3 groups.") }
            assertEquals(listOf("none"), set)
        }
    }

    @Test
    fun `AI tab hides desktop microphone picker when local dictation is unavailable and shows it when available`() {
        val fakePicker = object : DesktopMicPicker {
            override suspend fun listDevices(): List<String> = listOf("Built-in Mic", "USB Condenser")
            override fun selectDevice(name: String) {}
        }
        // Unavailable dictation -> microphone picker is hidden.
        settings(dictation = Dictation.Noop, micPicker = fakePicker) {
            tap("AI")
            assertFalse(shows("Input device used for built-in voice dictation"))
        }
        // Available local dictation -> microphone picker is shown and updates desktopMicDevice.
        val availableDictation = object : Dictation {
            override val available = true
            override val state = kotlinx.coroutines.flow.MutableStateFlow<DictationState>(DictationState.Idle)
            override fun start(onPartial: (String) -> Unit, onFinal: (String) -> Unit, handsFree: Boolean) {}
            override fun stop() {}
            override fun cancel() {}
        }
        settings(dictation = availableDictation, micPicker = fakePicker) {
            tap("AI")
            waitUntil(timeoutMillis = 5_000) { shows("Input device used for built-in voice dictation") }
            tap("System default")
            waitUntil(timeoutMillis = 5_000) { shows("USB Condenser") }
            tap("USB Condenser")
            assertEquals("USB Condenser", ui.desktopMicDevice.value)
        }
    }
}
