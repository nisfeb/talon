package io.nisfeb.talon.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import io.nisfeb.talon.ui.contrast
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Accent text reads on what it sits on, and "selected" is one tint of the theme's own accent. */
class AccentTest {
    private val light = talonColors(false)
    private val dark = talonColors(true)

    private fun assertReads(ink: Color, on: Color, what: String) =
        assertTrue(contrast(ink, on) >= 4.5f, "$what: ${contrast(ink, on)}")

    @Test
    fun brandInkIsTheDarkAmberInLight() = assertEquals(Color(0xFFB45309), light.accentInk())

    @Test
    fun brandInkIsTheAccentItselfInDark() = assertEquals(dark.primary, dark.accentInk())

    @Test
    fun fillsKeepTheirAmber() {
        assertEquals(Color(0xFFF59E0B), light.primary)
        assertEquals(Color(0xFFFBBF24), dark.primary)
    }

    @Test
    fun inkReadsOnEverythingItSitsOn() {
        val accents = listOf(0xFFFEF9C3, 0xFFFFFFFF, 0xFF000000, 0xFF2563EB, 0xFF808080, 0xFFEF4444).map { Color(it) }
        for (base in listOf(light, dark)) for (accent in accents) {
            val s = base.copy(primary = accent)
            for (under in listOf(s.surface, s.background, s.surfaceVariant, s.selectedTint())) {
                assertReads(s.accentInk(), under, "$accent on $under")
            }
        }
    }

    // A profile's yellow is darkened only until it reads, and is not swapped for the brand's amber.
    @Test
    fun anotherAccentTakesItsOwnNearestShade() {
        val yellow = Color(0xFFFACC15)
        val ink = accentInkOn(yellow, Color.White)
        assertReads(ink, Color.White, "yellow")
        assertTrue(contrast(ink, Color.White) < 5f, "no darker than it need be: ${ink.hex()}")
        assertTrue(ink != accentInkOn(light.primary, Color.White), "its own shade")
    }

    @Test
    fun aRaisedCardGetsADarkerInk() {
        val ink = accentInkOn(light.primary, light.surfaceContainerHighest)
        assertReads(ink, light.surfaceContainerHighest, "raised")
        assertTrue(ink.luminance() < Color(0xFFB45309).luminance(), "darker than the ink on the page")
    }

    // No ink reads on both a dark page and a light surface: the surface wins.
    @Test
    fun aThemeAtOddsWithItselfStillReadsOnItsSurface() {
        val s = light.copy(background = Color(0xFF111111), surface = Color(0xFFFFFFFF))
        assertReads(s.accentInk(), s.surface, "surface")
    }

    @Test
    fun theTintIsOpaqueAndTheThemesOwn() {
        assertEquals(1f, light.selectedTint().alpha)
        val blue = light.copy(primary = Color(0xFF2563EB)).selectedTint()
        assertTrue(blue.blue > blue.red, "a blue accent tints blue")
    }

    @Test
    fun darkContainersAreATintNotBrown() {
        assertEquals(dark.selectedTint().hex(), dark.primaryContainer.hex())
        assertReads(dark.onPrimaryContainer, dark.primaryContainer, "container text")
    }
}
