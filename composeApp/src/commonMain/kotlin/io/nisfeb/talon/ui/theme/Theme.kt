package io.nisfeb.talon.ui.theme


import androidx.compose.ui.unit.dp
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance

// Brand palette — see DESIGN.md for the full rationale. Do not hardcode
// these hexes in composables; always go through MaterialTheme.colorScheme.
internal val BrandAmber = Color(0xFFF59E0B)

/** [BrandAmber] as text on a light page, where the amber itself is 2.1:1. */
internal val BrandAmberInk = Color(0xFFB45309)

/** The thin edge of a card that is waiting for you, on a light page. See [waitingEdge]. */
internal val WaitingAmber = Color(0xFFD97706)

/** [WaitingAmber] on a dark page. */
internal val WaitingAmberDark = Color(0xFFFBBF24)

private val LightColors = lightColorScheme(
    primary              = BrandAmber,
    onPrimary            = Color(0xFF1C1917),
    primaryContainer     = Color(0xFFFEF3C7),
    onPrimaryContainer   = Color(0xFF78350F),

    secondary            = Color(0xFF4338CA),
    onSecondary          = Color(0xFFFFFFFF),
    secondaryContainer   = Color(0xFFE0E7FF),
    onSecondaryContainer = Color(0xFF1E1B4B),

    tertiary             = Color(0xFF059669),
    onTertiary           = Color(0xFFFFFFFF),
    tertiaryContainer    = Color(0xFFD1FAE5),
    onTertiaryContainer  = Color(0xFF064E3B),

    background           = Color(0xFFFAFAF9),
    onBackground         = Color(0xFF1C1917),
    surface              = Color(0xFFFFFFFF),
    onSurface            = Color(0xFF1C1917),
    surfaceVariant       = Color(0xFFF5F5F4),
    onSurfaceVariant     = Color(0xFF57534E),

    outline              = Color(0xFFA8A29E),
    outlineVariant       = Color(0xFFE7E5E4),
    error                = Color(0xFFDC2626),
    onError              = Color(0xFFFFFFFF),
    errorContainer       = Color(0xFFFEE2E2),
    onErrorContainer     = Color(0xFF7F1D1D),
    // Material 3's newer surface roles. Unset, they fall back to the
    // baseline lavender-tinted greys and an amber surfaceTint, which
    // put purple top bars, cards, menus and dialogs, and amber-washed
    // elevated surfaces, on top of this warm stone palette in light mode.
    surfaceTint          = Color(0xFF57534E),
    surfaceDim           = Color(0xFFE7E5E4),
    surfaceBright        = Color(0xFFFFFFFF),
    surfaceContainerLowest  = Color(0xFFFFFFFF),
    // Every popup is drawn in the surface colour, as Talon's own are and
    // as its cards are: Material gives sheets, menus and dialogs a shade
    // each (Low, the default, High), so each kind was a different grey
    // from the others and from the screen under it.
    surfaceContainerLow     = Color(0xFFFFFFFF),
    surfaceContainer        = Color(0xFFFFFFFF),
    surfaceContainerHigh    = Color(0xFFFFFFFF),
    surfaceContainerHighest = Color(0xFFE7E5E4),
    inverseSurface       = Color(0xFF1C1917),
    inverseOnSurface     = Color(0xFFFAFAF9),
    inversePrimary       = Color(0xFFFBBF24),
    scrim                = Color(0xFF000000),
)

private val DarkColors = darkColorScheme(
    primary              = Color(0xFFFBBF24),
    onPrimary            = Color(0xFF1C1917),
    // selectedTint() over the surface. It was a burnt brown that belonged
    // to nothing else on the screen.
    primaryContainer     = Color(0xFF372C25),
    onPrimaryContainer   = Color(0xFFFEF3C7),

    secondary            = Color(0xFFA5B4FC),
    onSecondary          = Color(0xFF1E1B4B),
    secondaryContainer   = Color(0xFF3730A3),
    onSecondaryContainer = Color(0xFFE0E7FF),

    tertiary             = Color(0xFF34D399),
    onTertiary           = Color(0xFF064E3B),
    tertiaryContainer    = Color(0xFF065F46),
    onTertiaryContainer  = Color(0xFFD1FAE5),

    background           = Color(0xFF0F0D1A),
    onBackground         = Color(0xFFFAFAF9),
    surface              = Color(0xFF1A1625),
    onSurface            = Color(0xFFF5F5F4),
    surfaceVariant       = Color(0xFF27232F),
    onSurfaceVariant     = Color(0xFFA8A29E),

    outline              = Color(0xFF44403C),
    outlineVariant       = Color(0xFF292524),
    error                = Color(0xFFF87171),
    onError              = Color(0xFF7F1D1D),
    errorContainer       = Color(0xFF7F1D1D),
    onErrorContainer     = Color(0xFFFECACA),
    surfaceTint          = Color(0xFFA8A29E),
    surfaceDim           = Color(0xFF0F0D1A),
    surfaceBright        = Color(0xFF352F42),
    surfaceContainerLowest  = Color(0xFF0A0812),
    // The surface colour, for every popup: see the light palette.
    surfaceContainerLow     = Color(0xFF1A1625),
    surfaceContainer        = Color(0xFF1A1625),
    surfaceContainerHigh    = Color(0xFF1A1625),
    surfaceContainerHighest = Color(0xFF302A3B),
    inverseSurface       = Color(0xFFF5F5F4),
    inverseOnSurface     = Color(0xFF1C1917),
    inversePrimary       = Color(0xFFB45309),
    scrim                = Color(0xFF000000),
)

/** The palette for a mode, before any accent override. */
internal fun talonColors(darkTheme: Boolean) = if (darkTheme) DarkColors else LightColors

@Composable
fun TalonTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    /** When non-null, overrides `colorScheme.primary` (and its
     *  `onPrimary` contrast pair) with the user's chosen accent.
     *  null = use the brand palette unchanged.
     *
     *  Container variants (`primaryContainer` / `onPrimaryContainer`)
     *  are intentionally left as the brand to avoid a fully-recomputed
     *  tonal palette per accent — the FilterChip/IconButton surfaces
     *  that lean on `primary` get the override; chip backgrounds and
     *  larger primaryContainer fills stay brand-stable. */
    accentOverride: Color? = null,
    /** A user-made theme; it brings its own light or dark mode. */
    customTheme: CustomTheme? = null,
    /** The font the owner chose for the app; null for the system's. Code keeps its own monospace. */
    fontFamily: androidx.compose.ui.text.font.FontFamily? = null,
    /** False leaves the window and its bars alone: for a card drawn over
     *  another app, whose window painted would hide what is behind it. */
    paintWindow: Boolean = true,
    content: @Composable () -> Unit,
) {
    val dark = customTheme?.dark ?: darkTheme
    val base = customTheme?.let(::customScheme) ?: talonColors(dark)
    if (paintWindow) SystemBarsAppearance(dark, base.background)
    val effective = if (accentOverride == null) base else base.copy(
        primary = accentOverride,
        onPrimary = if (accentOverride.luminance() > 0.5f) Color(0xFF1C1917)
        else Color(0xFFFFFFFF),
    )
    MaterialTheme(
        colorScheme = effective,
        typography = if (fontFamily == null) TalonTypography else TalonTypography.inFamily(fontFamily),
        shapes = TalonShapes,
    ) {
        // The extras a theme may set that Material has no role for.
        val selection = customTheme?.selectionColor()
        val provided = listOfNotNull(
            LocalAccentInk provides androidx.compose.runtime.remember(effective) { effective.accentInk() },
            LocalLinkColor provides customTheme?.linkColor(),
            io.nisfeb.talon.ui.LocalBubbleColors provides (customTheme?.bubbleColors() ?: io.nisfeb.talon.ui.BubbleColors()),
            io.nisfeb.talon.ui.LocalBadgeColor provides customTheme?.badgeColor(),
            selection?.let {
                androidx.compose.foundation.text.selection.LocalTextSelectionColors provides
                    androidx.compose.foundation.text.selection.TextSelectionColors(handleColor = it, backgroundColor = it.copy(alpha = 0.4f))
            },
        )
        androidx.compose.runtime.CompositionLocalProvider(*provided.toTypedArray(), content = content)
    }
}

/**
 * The link colour the theme sets, for links and mentions in messages,
 * statuses and markdown; null keeps the standard link blue they are
 * drawn in, whatever the theme. See [CustomTheme.link].
 */
val LocalLinkColor = androidx.compose.runtime.staticCompositionLocalOf<Color?> { null }

/**
 * The app's own corners.
 *
 * Material's defaults round a dialog by 28dp and a sheet by 16, which
 * is nothing like the 8 to 12 every surface in Talon is drawn with, so
 * a dialog opened over the app read as another app's window sitting on
 * top of it. Here rather than at each call site: every Material
 * component takes its shape from this, so the calendar's popup, the
 * orrery action, the menus and the sheets all move together and a new
 * one is right without being told.
 *
 * Buttons are the exception Material makes: it draws them as pills
 * whatever the theme says, so Talon's [io.nisfeb.talon.ui.Button],
 * [io.nisfeb.talon.ui.OutlinedButton] and [io.nisfeb.talon.ui.TextButton]
 * give them [small] like the chips beside them.
 */
private val TalonShapes = androidx.compose.material3.Shapes(
    extraSmall = androidx.compose.foundation.shape.RoundedCornerShape(6.dp),
    small = androidx.compose.foundation.shape.RoundedCornerShape(8.dp),
    medium = androidx.compose.foundation.shape.RoundedCornerShape(10.dp),
    large = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
    extraLarge = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
)
