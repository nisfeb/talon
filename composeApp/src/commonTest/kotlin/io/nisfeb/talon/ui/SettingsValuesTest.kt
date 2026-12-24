package io.nisfeb.talon.ui

import io.nisfeb.talon.ui.screens.SettingsPage
import io.nisfeb.talon.ui.screens.SettingsValues
import io.nisfeb.talon.ui.screens.quietHoursText
import io.nisfeb.talon.ui.screens.settingsValue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class SettingsValuesTest {
    private val base = SettingsValues(
        themeMode = "Dark", density = "comfortable", font = "system font", homeWidgets = 6, bubbles = true,
        quietHours = null, aiOn = false, orreryOn = false, callPolicy = null, twentyFourHour = false,
        ship = "~zod", experimentalOn = 0, version = "1.8.68",
    )

    private fun v(page: SettingsPage, values: SettingsValues = base) = settingsValue(page, values)

    @Test
    fun `Appearance says the theme, density and font`() =
        assertEquals("Dark, comfortable, system font", v(SettingsPage.Appearance))

    @Test
    fun `Home counts widgets, one and none included`() {
        assertEquals("6 widgets", v(SettingsPage.Home))
        assertEquals("1 widget", v(SettingsPage.Home, base.copy(homeWidgets = 1)))
        assertEquals("No widgets", v(SettingsPage.Home, base.copy(homeWidgets = 0)))
    }

    @Test
    fun `Chats says Bubbles or Rows`() {
        assertEquals("Bubbles", v(SettingsPage.Chats))
        assertEquals("Rows", v(SettingsPage.Chats, base.copy(bubbles = false)))
    }

    @Test
    fun `Notifications says quiet hours, or always on`() {
        assertEquals("Always on", v(SettingsPage.Notifications))
        assertEquals("Quiet 10 PM to 7 AM", v(SettingsPage.Notifications, base.copy(quietHours = quietHoursText(22 * 60, 7 * 60, false))))
    }

    @Test
    fun `quiet hours read across midnight, on the half hour, and on a 24-hour clock`() {
        assertEquals("10 PM to 7 AM", quietHoursText(22 * 60, 7 * 60, false))
        assertEquals("12 AM to 12 PM", quietHoursText(0, 12 * 60, false))
        assertEquals("11:30 PM to 6:05 AM", quietHoursText(23 * 60 + 30, 6 * 60 + 5, false))
        assertEquals("22:00 to 07:00", quietHoursText(22 * 60, 7 * 60, true))
    }

    @Test
    fun `AI says Off with no key, else the provider`() {
        assertEquals("Off", v(SettingsPage.Ai))
        assertEquals("Anthropic", v(SettingsPage.Ai, base.copy(aiOn = true, aiProvider = "Anthropic")))
        assertEquals("On", v(SettingsPage.Ai, base.copy(aiOn = true)))
    }

    @Test
    fun `Assistant says Orrery on, or Off`() {
        assertEquals("Off", v(SettingsPage.Orrery))
        assertEquals("Orrery on", v(SettingsPage.Orrery, base.copy(orreryOn = true)))
    }

    @Test
    fun `an unknown state says nothing rather than a guess`() {
        assertEquals("", v(SettingsPage.Calls), "no call policy read")
        assertEquals("Anyone can call", v(SettingsPage.Calls, base.copy(callPolicy = "Anyone can call")))
        assertEquals("Not signed in", v(SettingsPage.Node, base.copy(ship = null)))
    }

    @Test
    fun `General says the clock`() {
        assertEquals("12-hour time", v(SettingsPage.General))
        assertEquals("24-hour time", v(SettingsPage.General, base.copy(twentyFourHour = true)))
    }

    @Test
    fun `Your node says the ship`() = assertEquals("~zod", v(SettingsPage.Node))

    @Test
    fun `Experimental says Off or how many are on`() {
        assertEquals("Off", v(SettingsPage.Experimental))
        assertEquals("2 on", v(SettingsPage.Experimental, base.copy(experimentalOn = 2)))
    }

    @Test
    fun `About says the version and Shortcuts says where they are`() {
        assertEquals("1.8.68", v(SettingsPage.About))
        assertEquals("Desktop shortcuts", v(SettingsPage.Shortcuts))
    }

    @Test
    fun `a value never repeats the label`() {
        val all = listOf(
            base, base.copy(orreryOn = true, aiOn = true, aiProvider = "Anthropic", callPolicy = "Anyone can call", quietHours = "10 PM to 7 AM", experimentalOn = 3),
        )
        for (values in all) for (page in SettingsPage.entries) {
            assertNotEquals(page.label, v(page, values), "$page")
            assertTrue(page.label !in v(page, values) || page == SettingsPage.Appearance && false, "$page repeats itself")
        }
    }
}
