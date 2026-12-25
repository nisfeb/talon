package io.nisfeb.talon.urbit

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.nisfeb.talon.data.AppDatabase
import io.nisfeb.talon.ui.AccentMode
import io.nisfeb.talon.ui.GroupChannelOrder
import io.nisfeb.talon.ui.InMemoryUiSettings
import io.nisfeb.talon.ui.RailItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Display preferences kept on the ship: one arriving is applied here and
 * not sent back; one changed here goes up once; one that arrives before
 * there is anywhere to put it waits; nonsense is ignored.
 */
class SettingsSyncUiPrefsTest {
    private val db: AppDatabase = createTempDirectory(prefix = "talon-uiprefs-").toFile().let { dir ->
        Room.databaseBuilder<AppDatabase>(File(dir, "t.db").absolutePath)
            .setDriver(BundledSQLiteDriver()).fallbackToDestructiveMigration(dropAllTables = true).build()
    }
    private val ship = FakeShip("~zod")
    private val sync = SettingsSyncImpl(db = db, aiSettings = FakeAiSettings()).apply { attach(ship.channel) }
    private val ui = InMemoryUiSettings()
    // Not runBlocking's own: the watchers never end, so they get a scope of their own.
    private val watchers = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @AfterTest
    fun close() {
        runBlocking { watchers.coroutineContext.job.cancelAndJoin() }
        io.nisfeb.talon.urbit.closeAfter(db)
    }

    private fun live(body: suspend CoroutineScope.() -> Unit) = runBlocking<Unit> {
        val events = ship.channel.events().launchIn(this)
        try { body() } finally { events.cancel() }
    }

    /** A ui-prefs entry as the ship announces it. */
    private suspend fun arrives(entry: String, value: String) = sync.applySettingsEvent(
        Json.parseToJsonElement(
            """{"settings-event":{"put-entry":{"desk":"talon","bucket-key":"ui-prefs","entry-key":"$entry","value":${JsonPrimitive(value)}}}}""",
        ).jsonObject,
    )

    private fun pushed(entry: String) = ship.pokesTo("settings").map { it.json.toString() }.filter { "\"entry-key\":\"$entry\"" in it }

    private suspend fun settled(what: suspend () -> Boolean) = withTimeout(5_000) { while (!what()) delay(20) }

    /** Attached, and the watchers listening: they subscribe on their own
     *  thread, so a preference unrelated to the test is changed until one
     *  is heard going up. Without this a "not sent back" could pass only
     *  because nothing was listening yet. */
    private suspend fun watching() {
        sync.attachUiSettings(ui, watchers)
        settled {
            ui.setHideComposerButtons(!ui.hideComposerButtons.value)
            delay(100)
            pushed("hide-composer-buttons").isNotEmpty()
        }
    }

    @Test
    fun `a preference from the ship is applied here and not sent back, even one this build completes`() = live {
        watching()
        arrives("group-channel-order", """{"value":"HostOrder"}""")
        settled { ui.groupChannelOrder.value == GroupChannelOrder.HostOrder }
        arrives("rail-item-order", """{"order":["Mail","Chats","NotAThing"]}""")
        settled { ui.railItemOrder.value.take(2) == listOf(RailItem.Mail, RailItem.Chats) }
        delay(300)
        assertTrue(pushed("group-channel-order").isEmpty() && pushed("rail-item-order").isEmpty(), "applying is not an edit: ${ship.pokesTo("settings")}")
    }

    @Test
    fun `a preference changed here goes up once`() = live {
        sync.attachUiSettings(ui, watchers)
        // The watchers subscribe on their own thread, and a change made
        // before they do is the value they start from: change it until
        // one is heard going up.
        settled {
            ui.setPowerFeaturesEnabled(!ui.powerFeaturesEnabled.value)
            delay(100)
            pushed("power-features").isNotEmpty()
        }
        assertTrue("enabled" in pushed("power-features").last())
        val sent = pushed("power-features").size
        ui.setPowerFeaturesEnabled(ui.powerFeaturesEnabled.value)
        delay(300)
        assertEquals(sent, pushed("power-features").size, "the same value again is not a change")
    }

    // Bubbles or rows is a taste, not a screen size, so it travels. The
    // body is %settings' own: the value a cord of JSON, as Tlon writes it.
    @Test
    fun `rows chosen here go up as the ship's own body`() = live {
        watching()
        ui.setChatBubbles(false)
        settled { pushed("chat-bubbles").isNotEmpty() }
        assertEquals(
            """{"put-entry":{"desk":"talon","bucket-key":"ui-prefs","entry-key":"chat-bubbles","value":"{\"enabled\":false}"}}""",
            pushed("chat-bubbles").single(),
        )
    }

    // Who can reach the owner travels (2026-11-08): the same favourites and
    // quiet hours on every device, and the relay reads it for an iPhone.
    @Test
    fun `who can reach you goes up whole, and from another device is taken, not sent back`() = live {
        watching()
        ui.setReach(io.nisfeb.talon.ui.ReachSettings(
            whoCanMessage = io.nisfeb.talon.ui.WhoCanMessage.Added,
            favourites = setOf("~nec"),
            quiet = io.nisfeb.talon.ui.QuietHours(on = true, fromMin = 1320, toMin = 420, zone = "America/New_York", offsetMin = -300),
        ))
        settled { pushed("reach").isNotEmpty() }
        assertEquals(
            """{"put-entry":{"desk":"talon","bucket-key":"ui-prefs","entry-key":"reach","value":"{\"whoCanMessage\":\"Added\",\"favourites\":[\"~nec\"],\"quiet\":{\"on\":true,\"fromMin\":1320,\"toMin\":420,\"zone\":\"America/New_York\",\"offsetMin\":-300}}"}}""",
            pushed("reach").single(),
        )
        arrives("reach", """{"whoCanMessage":"Anyone","favourites":["~wes"],"quiet":{"on":false,"fromMin":1320,"toMin":420,"zone":""}}""")
        settled { ui.reach.value.favourites == setOf("~wes") }
        assertEquals(io.nisfeb.talon.ui.WhoCanMessage.Anyone, ui.reach.value.whoCanMessage)
        arrives("reach", """{"whoCanMessage":"Nobody"}""")
        delay(300)
        assertEquals(setOf("~wes"), ui.reach.value.favourites, "what this build cannot read changes nothing")
        assertEquals(1, pushed("reach").size, "applying is not an edit")
    }

    // Groups had a List or Cards choice that travelled, until 2026-11-08.
    // An older device still sends it: it is let be, and never sent.
    @Test
    fun `an older device's List or Cards choice for groups changes nothing and is not sent back`() = live {
        watching()
        arrives("group-cards", """{"enabled":false}""")
        delay(300)
        assertTrue(pushed("group-cards").isEmpty(), "${ship.pokesTo("settings")}")
    }

    @Test
    fun `rows chosen on another device are taken here and not sent back`() = live {
        watching()
        arrives("chat-bubbles", """{"enabled":false}""")
        settled { !ui.chatBubbles.value }
        arrives("chat-bubbles", """{"enabled":"yes"}""")
        delay(300)
        assertFalse(ui.chatBubbles.value, "nonsense changes nothing")
        assertTrue(pushed("chat-bubbles").isEmpty(), "applying is not an edit: ${pushed("chat-bubbles")}")
    }

    // Recent searches are this device's alone (sneagan, 2026-11-05).
    @Test
    fun `recent searches never go to the ship`() = live {
        watching()
        ui.setRecentSearches(listOf("from:~nec lunch"))
        // A change made after is heard going up, so the searches had their chance.
        ui.setChatBubbles(false)
        settled { pushed("chat-bubbles").isNotEmpty() }
        val sent = ship.pokesTo("settings").map { it.json.toString() } + ship.requests
        assertTrue(sent.none { "lunch" in it }, "$sent")
    }

    // The picture behind the bubbles is this device's: it never goes up,
    // and the colour 1.8.40-rc2 sent up is no setting any more.
    @Test
    fun `the background picture never goes to the ship, and an old background colour changes nothing`() = live {
        watching()
        ui.setChatBackgroundImage("/kept/a.img")
        // A change made after is heard going up, so the picture had its chance.
        ui.setChatBubbles(false)
        settled { pushed("chat-bubbles").isNotEmpty() }
        val sent = ship.pokesTo("settings").map { it.json.toString() } + ship.requests
        assertTrue(sent.none { "kept/a.img" in it || "chat-background" in it }, "$sent")
        arrives("chat-background", """{"value":"#123456"}""")
        delay(300)
        assertEquals("/kept/a.img", ui.chatBackgroundImage.value)
    }

    // ─── fonts ────────────────────────────────────────────────────

    private fun fontJson(vararg ids: String, family: String? = null, removed: List<String> = emptyList()) =
        io.nisfeb.talon.ui.FontSettings(ids.map { io.nisfeb.talon.ui.InstalledFont(it, "F-$it") }, family, removed).toJson()

    // Another device's list is merged in, never taken whole: what this one
    // has and the other does not goes back up, so the ship holds both.
    @Test
    fun `fonts from another device join this one's, and this one's go back up`() = live {
        watching()
        ui.setFontSettings(io.nisfeb.talon.ui.FontSettings.fromJson(fontJson("aaaa1111", family = "F-aaaa1111"))!!)
        // And taken: until the ship says so, this device's own write outranks what arrives.
        settled { pushed("fonts").isNotEmpty() && db.settingsOutbox().all().isEmpty() }
        arrives("fonts", fontJson("bbbb2222", family = "F-bbbb2222"))
        settled { ui.fontSettings.value.fonts.map { it.id }.sorted() == listOf("aaaa1111", "bbbb2222") }
        assertEquals("F-bbbb2222", ui.fontSettings.value.family, "the choice is the latest word")
        settled { pushed("fonts").any { "aaaa1111" in it && "bbbb2222" in it } }
    }

    // "an empty list should not win" (settings-sync rule): only a removal said is one.
    @Test
    fun `an empty font list from the ship takes nothing off, and a removal does`() = live {
        watching()
        ui.setFontSettings(io.nisfeb.talon.ui.FontSettings.fromJson(fontJson("a", family = "F-a"))!!)
        arrives("fonts", fontJson())
        delay(200)
        assertEquals(listOf("a"), ui.fontSettings.value.fonts.map { it.id })
        arrives("fonts", fontJson(removed = listOf("a")))
        settled { ui.fontSettings.value.fonts.isEmpty() }
    }

    // Fonts installed through Talon were on the ship, offered nowhere
    // else: the list's one push had gone, and a ship whose ui-prefs held
    // other entries was never sent it again.
    @Test
    fun `a font list the ship never got goes up when the device connects`() = live {
        // Installed before anything listened: its push never went.
        ui.setFontSettings(io.nisfeb.talon.ui.FontSettings.fromJson(fontJson("aaaa1111", family = "F-aaaa1111"))!!)
        sync.attachUiSettings(ui, watchers)
        delay(300)
        assertTrue(pushed("fonts").isEmpty())
        ship.scries["settings/desk/talon"] = """{"desk":{"ui-prefs":{"power-features":${JsonPrimitive("""{"enabled":true}""")}}}}"""
        sync.bootstrap()
        settled { pushed("fonts").any { "aaaa1111" in it } }
    }

    @Test
    fun `a device with no fonts sends no list`() = live {
        sync.attachUiSettings(ui, watchers)
        ship.scries["settings/desk/talon"] = """{"desk":{"ui-prefs":{"power-features":${JsonPrimitive("""{"enabled":true}""")}}}}"""
        sync.bootstrap()
        delay(300)
        assertTrue(pushed("fonts").isEmpty(), "${ship.pokesTo("settings")}")
    }

    @Test
    fun `a font list that changes nothing here is not sent back`() = live {
        watching()
        ui.setFontSettings(io.nisfeb.talon.ui.FontSettings.fromJson(fontJson("a", family = "F-a"))!!)
        settled { pushed("fonts").isNotEmpty() }
        val sent = pushed("fonts").size
        arrives("fonts", fontJson("a", family = "F-a"))
        delay(300)
        assertEquals(sent, pushed("fonts").size)
    }

    @Test
    fun `a preference that arrives before the store waits for it`() = live {
        arrives("power-features", """{"enabled":true}""")
        assertEquals(false, ui.powerFeaturesEnabled.value)
        sync.attachUiSettings(ui, watchers)
        settled { ui.powerFeaturesEnabled.value }
    }

    // An older Talon, or the Omarchy plugin, writes a theme with the five
    // alone. Absent is not a choice: the colours set here stay.
    @Test
    fun `a theme from a writer that knows only the five keeps this device's extras`() = live {
        val mine = io.nisfeb.talon.ui.theme.CustomTheme("a1", "Ocean", true, "#38BDF8", "#A78BFA", "#34D399", "#0B1120", "#111827")
            .explicit().copy(link = "#FF0000", text = "#EEEEEE")
        ui.setThemeSettings(io.nisfeb.talon.ui.theme.ThemeSettings(listOf(mine), activeId = "a1"))
        watching()
        arrives("themes", """{"themes":[{"id":"a1","name":"Ocean","dark":true,"primary":"#123456","secondary":"#A78BFA",
            "tertiary":"#34D399","background":"#0B1120","surface":"#111827"}],"activeId":"a1"}""")
        settled { ui.themeSettings.value.active?.primary == "#123456" }
        assertEquals("#FF0000" to "#EEEEEE", ui.themeSettings.value.active!!.let { it.link to it.text })
        arrives("themes", """{"themes":[{"id":"a1","name":"Ocean","dark":true,"primary":"#123456","secondary":"#A78BFA",
            "tertiary":"#34D399","background":"#0B1120","surface":"#111827","text":"","muted":"","raised":"","error":"",
            "selection":"","link":""}],"activeId":"a1"}""")
        settled { ui.themeSettings.value.active?.link == "" }
        delay(300)
        assertTrue(pushed("themes").isEmpty(), "what arrived, as it was kept, is not sent back: ${pushed("themes")}")

        // Changed here, it goes up with every extra written.
        ui.setThemeSettings(ui.themeSettings.value.copy(themes = listOf(ui.themeSettings.value.active!!.copy(link = "#00FF00"))))
        settled { pushed("themes").isNotEmpty() }
        val up = pushed("themes").last()
        assertTrue("#00FF00" in up && "selection" in up, up)
    }

    // The Appearance row picks a mode or a custom theme. Either way the
    // same %settings entry goes up, with no key it did not have.
    @Test
    fun `choosing a theme pushes the same theme setting as before, with no new key`() = live {
        val dusk = io.nisfeb.talon.ui.theme.CustomTheme.blank(dark = true, id = "a1").copy(name = "Dusk").explicit()
        ui.setThemeSettings(io.nisfeb.talon.ui.theme.ThemeSettings(listOf(dusk), activeId = null))
        watching()
        ui.setThemeSettings(ui.themeSettings.value.copy(activeId = "a1"))
        settled { pushed("themes").isNotEmpty() }
        fun find(e: kotlinx.serialization.json.JsonElement): String? = when (e) {
            is kotlinx.serialization.json.JsonObject -> e["value"]?.let { (it as? JsonPrimitive)?.content } ?: e.values.firstNotNullOfOrNull(::find)
            else -> null
        }
        fun keysOf(p: String) = Json.parseToJsonElement(find(Json.parseToJsonElement(p))!!).jsonObject.keys
        assertEquals(setOf("themes", "activeId"), keysOf(pushed("themes").last()))
        ui.setThemeSettings(ui.themeSettings.value.copy(activeId = null))
        settled { pushed("themes").size >= 2 }
        // A null activeId is left out, as it always was.
        assertEquals(setOf("themes"), keysOf(pushed("themes").last()), "turning it off writes no new key")
    }

    @Test
    fun `the ship's echo of a theme choice does not undo it or go back up`() = live {
        val dusk = io.nisfeb.talon.ui.theme.CustomTheme.blank(dark = true, id = "a1").copy(name = "Dusk").explicit()
        ui.setThemeSettings(io.nisfeb.talon.ui.theme.ThemeSettings(listOf(dusk), activeId = null))
        watching()
        ui.setThemeSettings(ui.themeSettings.value.copy(activeId = "a1"))
        settled { pushed("themes").isNotEmpty() }
        val sent = pushed("themes").size
        val entry = ui.themeSettings.value.toJson()
        arrives("themes", entry)
        delay(300)
        assertEquals("a1", ui.themeSettings.value.activeId)
        assertEquals(sent, pushed("themes").size, "the echo is not sent again")
    }

    @Test
    fun `an accent arrives whole, and an unknown mode falls back to the profile's`() = live {
        watching()
        arrives("accent", """{"enabled":true,"mode":"Custom","customHex":"#336699"}""")
        settled { ui.accentSettings.value.customHex == "#336699" }
        assertEquals(AccentMode.Custom, ui.accentSettings.value.mode)
        arrives("accent", """{"enabled":true,"mode":"Sparkly"}""")
        settled { ui.accentSettings.value.mode == AccentMode.Profile }
        delay(300)
        assertTrue(pushed("accent").isEmpty(), "what arrived, as it was kept, is not sent back")
    }

    @Test
    fun `nonsense from the ship changes nothing`() = live {
        sync.attachUiSettings(ui, watchers)
        val before = ui.groupChannelOrder.value
        arrives("group-channel-order", """{"value":"Sideways"}""")
        arrives("rail-item-order", """{"order":["Nope"]}""")
        delay(200)
        assertEquals(before, ui.groupChannelOrder.value)
        assertTrue(ui.railItemOrder.value.isNotEmpty())
    }

    // A user, 2026-11-21, on a new Android phone beside an iPhone:
    // "settings for theme and channel ordering and stuff aren't tracking
    // what is on my iphone". Android keeps one settings store and builds a
    // sync for every ship it moves to, the first signed in to among them.
    // Only the sync built when the app started was given the store.
    @Test
    fun `the sync built at sign-in takes the ship's settings, and the one before it lets go`() = live {
        // As the app starts on a new phone: a sync for no ship yet, with the store.
        // With a channel, as the sync of a ship just left has: left attached, it sent every change again.
        val before = SettingsSyncImpl(db = db, aiSettings = FakeAiSettings()).apply { attach(ship.channel) }
        before.attachUiSettings(ui, watchers)
        // Signed in: the ship holds what the other phone set.
        ship.scries["settings/desk/talon"] = """{"desk":{"ui-prefs":{
            "group-channel-order":"{\"value\":\"HostOrder\"}",
            "chat-bubbles":"{\"enabled\":true}",
            "themes":"{\"themes\":[{\"id\":\"a1\",\"name\":\"Ocean\",\"dark\":true,\"primary\":\"#123456\",\"secondary\":\"#A78BFA\",\"tertiary\":\"#F472B6\",\"background\":\"#0B1020\",\"surface\":\"#131A2E\"}],\"activeId\":\"a1\"}"
        }}}"""
        before.detachUiSettings()
        sync.attachUiSettings(ui, watchers)
        sync.bootstrap()
        settled { ui.themeSettings.value.active?.name == "Ocean" }
        assertEquals(GroupChannelOrder.HostOrder, ui.groupChannelOrder.value)
        assertTrue(ui.chatBubbles.value)
        delay(300)
        assertTrue(pushed("themes").isEmpty() && pushed("chat-bubbles").isEmpty(), "taking them is not an edit: ${ship.pokesTo("settings")}")
        // And what is changed here goes to this ship, once: the sync let go of hears nothing.
        ui.setChatBubbles(false)
        settled { pushed("chat-bubbles").isNotEmpty() }
        delay(300)
        assertEquals(1, pushed("chat-bubbles").size, "once, by the sync for this ship")
    }

    // What the phone did before the fix, kept as the reason for it: with
    // no store, the ship's settings wait and nothing here changes.
    @Test
    fun `a sync never given the store applies nothing`() = live {
        ship.scries["settings/desk/talon"] = """{"desk":{"ui-prefs":{"chat-bubbles":"{\"enabled\":true}"}}}"""
        val was = ui.chatBubbles.value
        sync.bootstrap()
        delay(300)
        assertEquals(was, ui.chatBubbles.value)
        sync.attachUiSettings(ui, watchers)
        settled { ui.chatBubbles.value }
    }

    // ─── the phone's bottom tabs ──────────────────────────────────

    @Test
    fun `the bottom tabs chosen here go up as one entry, whatever order they were picked in`() = live {
        watching()
        ui.setBarTabs(setOf(RailItem.Mail, RailItem.Chats))
        settled { pushed("bar-tabs").isNotEmpty() }
        assertTrue("""{"schemaVersion":1,"tabs":["Chats","Mail"]}""" in pushed("bar-tabs").single().replace("\\\"", "\""), "${pushed("bar-tabs")}")
    }

    @Test
    fun `the bottom tabs chosen on another device are taken here and not sent back`() = live {
        watching()
        arrives("bar-tabs", """{"schemaVersion":1,"tabs":["Mail","Chats","Someday"]}""")
        settled { ui.barTabs.value == setOf(RailItem.Chats, RailItem.Mail) }
        for (nonsense in listOf("""{"schemaVersion":1,"tabs":["Someday"]}""", """{"tabs":"Mail"}""", "{}")) arrives("bar-tabs", nonsense)
        delay(300)
        assertEquals(setOf(RailItem.Chats, RailItem.Mail), ui.barTabs.value, "nonsense changes nothing")
        arrives("bar-tabs", """{"schemaVersion":1,"tabs":[]}""")
        settled { ui.barTabs.value == emptySet<RailItem>() }
        delay(300)
        assertTrue(pushed("bar-tabs").isEmpty(), "applying is not an edit: ${pushed("bar-tabs")}")
    }

    @Test
    fun `bottom tabs chosen with the ship out of reach are not undone by its older entry`() = live {
        val offline = SettingsSyncImpl(db = db, aiSettings = FakeAiSettings())
        offline.attachUiSettings(ui, watchers)
        ui.setBarTabs(setOf(RailItem.Mail))
        settled { db.settingsOutbox().all().isNotEmpty() }
        offline.applySettingsEvent(
            Json.parseToJsonElement(
                """{"settings-event":{"put-entry":{"desk":"talon","bucket-key":"ui-prefs","entry-key":"bar-tabs","value":${JsonPrimitive("""{"schemaVersion":1,"tabs":["Chats"]}""")}}}}""",
            ).jsonObject,
        )
        delay(300)
        assertEquals(setOf(RailItem.Mail), ui.barTabs.value)
    }
}
