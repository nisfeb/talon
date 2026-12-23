package io.nisfeb.talon.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import io.nisfeb.talon.ui.contrast

// The accent as a fill (`colorScheme.primary`) is the main action on a
// screen. As text or an icon it has to read, and the brand's amber on
// white is 2.1:1, so words take the ink below. AccentTextGuardTest keeps
// app code on it.

private const val READS = 4.5f

/**
 * [accent] as text on [first] and [others]: itself where it is 4.5:1 or
 * better on all of them, else the nearest darker shade that is, else the
 * nearest lighter. Where nothing reads on them all (a theme with a dark
 * page and a light surface), [first] alone decides.
 */
fun accentInkOn(accent: Color, first: Color, others: List<Color> = emptyList()): Color {
    val shades = sequence {
        yield(accent)
        if (accent == BrandAmber) yield(BrandAmberInk)
        for (toward in listOf(Color.Black, Color.White)) {
            for (step in 1..50) yield(lerp(accent, toward, step / 50f))
        }
    }
    fun reads(ink: Color, on: Color) = contrast(ink, on) >= READS
    return shades.firstOrNull { ink -> reads(ink, first) && others.all { reads(ink, it) } }
        // Black or white reads on any one colour, so this always finds one.
        ?: shades.first { reads(it, first) }
}

/** What is selected is filled with this: a wash of the accent, opaque, with an outline in the ink. */
fun ColorScheme.selectedTint(): Color = primary.copy(alpha = 0.13f).compositeOver(surface)

/** The accent as text and icons, on the page, a surface or what is selected. */
fun ColorScheme.accentInk(): Color = accentInkOn(primary, surface, listOf(background, surfaceVariant, selectedTint()))

/** [ColorScheme.accentInk], worked out once by [TalonTheme]. */
internal val LocalAccentInk = staticCompositionLocalOf<Color?> { null }

val MaterialTheme.accentInk: Color
    @Composable get() = LocalAccentInk.current ?: colorScheme.accentInk()

/** The accent's ink on a [ground] that is not the page or a surface: a bubble, a raised card, a tinted band. */
@Composable
fun accentInkOnGround(ground: Color): Color {
    val scheme = MaterialTheme.colorScheme
    return remember(ground, scheme) {
        // A menu or dialog opened from here is a surface again.
        accentInkOn(scheme.primary, ground.compositeOver(scheme.surface), listOf(scheme.surface, scheme.selectedTint()))
    }
}

/** [content] drawn on [ground]: its accent words, its buttons' and its fields' take an ink that reads there. */
@Composable
fun AccentInkOn(ground: Color, content: @Composable () -> Unit) =
    CompositionLocalProvider(LocalAccentInk provides accentInkOnGround(ground), content = content)

/** A coloured band or card: a Surface whose accent words read on it. */
@Composable
fun InkedSurface(color: Color, modifier: Modifier = Modifier, shape: Shape = RectangleShape, content: @Composable () -> Unit) =
    Surface(modifier, shape, color) { AccentInkOn(color, content) }

val MaterialTheme.selectedTint: Color
    @Composable get() = colorScheme.selectedTint()
