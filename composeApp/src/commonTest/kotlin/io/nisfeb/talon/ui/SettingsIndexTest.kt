package io.nisfeb.talon.ui

import io.nisfeb.talon.ui.screens.SETTINGS_INDEX
import io.nisfeb.talon.ui.screens.SettingsEntry
import io.nisfeb.talon.ui.screens.SettingsPage
import io.nisfeb.talon.ui.screens.searchSettings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SettingsIndexTest {
    private val all = SettingsPage.entries.toSet()

    private fun labels(q: String, visible: Set<SettingsPage> = all) =
        searchSettings(q, visible = visible).map { it.label }

    @Test
    fun `every page has at least one entry`() {
        for (page in SettingsPage.entries) assertTrue(SETTINGS_INDEX.any { it.page == page }, "$page has no entry")
    }

    @Test
    fun `labels are unique within a page`() {
        for ((page, entries) in SETTINGS_INDEX.groupBy { it.page }) {
            val names = entries.map { it.label.lowercase() }
            assertEquals(names.toSet().size, names.size, "$page repeats a label: $names")
        }
    }

    @Test
    fun `dar finds Theme on Appearance`() {
        val hit = searchSettings("dar", visible = all).first()
        assertEquals("Theme", hit.label)
        assertEquals(SettingsPage.Appearance, hit.page)
    }

    @Test
    fun `quiet finds the quiet-hours row, and a phrase is matched word by word`() {
        assertEquals("Quiet hours", labels("quiet").first())
        assertEquals(listOf("Quiet hours"), labels("hours qui"))
        assertEquals("Login QR generator", labels("login qr").first())
    }

    @Test
    fun `case does not matter`() = assertEquals(labels("quiet"), labels("  QUIET "))

    @Test
    fun `label matches rank before keyword matches`() {
        val index = listOf(
            SettingsEntry("Zeta", SettingsPage.About, listOf("sound")),
            SettingsEntry("Sound", SettingsPage.Chats),
        )
        assertEquals(listOf("Sound", "Zeta"), searchSettings("sound", index, all).map { it.label })
    }

    @Test
    fun `blank gives nothing`() {
        assertEquals(emptyList(), labels(""))
        assertEquals(emptyList(), labels("   "))
    }

    @Test
    fun `a hidden page's entries are dropped`() {
        assertTrue("Call servers" in labels("call servers"))
        assertEquals(emptyList(), labels("call servers", all - SettingsPage.Calls))
    }

    @Test
    fun `no match returns empty`() = assertEquals(emptyList(), labels("xyzzy"))

    @Test
    fun `a word in the middle of a label does not match by its letters`() {
        assertEquals(emptyList(), labels("ghts"), "only the start of a word counts")
    }
}
