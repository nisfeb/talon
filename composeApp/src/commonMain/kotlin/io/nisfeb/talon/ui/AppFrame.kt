package io.nisfeb.talon.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp

/**
 * True for a screen the menu around it leaves: a section beside the
 * sidebar, or one of the bottom bar's tabs. [NavIcon] draws no arrow there.
 */
val LocalNavRoot = staticCompositionLocalOf { false }

/** The narrowest window whose sidebar says its places' names beside their icons. */
val LABELLED_FROM = 1100.dp

/**
 * What the app is showing, as its menu sees it: the menu's [item] for it,
 * null where the menu has none (a search, the contacts).
 */
data class NavPlace(
    val item: RailItem?,
    /** False for a page opened inside a section, which keeps its way back to it. */
    val root: Boolean = item != null,
    /** False inside a chat, which has the whole phone. */
    val bar: Boolean = true,
    /** Signing in, or an image: no menu at all. */
    val fullWindow: Boolean = false,
) {
    companion object {
        val FullWindow = NavPlace(null, bar = false, fullWindow = true)
        val Chat = NavPlace(null, bar = false)
    }
}

/** Whether the on-screen keyboard is up. Read alone, so its slide does not redraw the app at every step. */
@Composable
fun keyboardUp(): Boolean {
    val ime = WindowInsets.ime
    val density = LocalDensity.current
    val up by remember(ime, density) { derivedStateOf { ime.getBottom(density) > 0 } }
    return up
}

/**
 * The menu around every section: [sidebar] beside it where the window is
 * [wide], [bottomBar] under it where [bar] says to. [content] stays one
 * composition through every change, so a section keeps what it holds as
 * the window is resized.
 *
 * The safe areas the menu sits in are taken here, once: [content] pads
 * for what is left.
 */
@Composable
fun AppFrame(
    wide: Boolean,
    bar: Boolean,
    sidebar: @Composable () -> Unit,
    bottomBar: @Composable () -> Unit,
    /** A test hands in its own. */
    safeArea: WindowInsets = WindowInsets.safeDrawing,
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(LocalRailShown provides wide) {
        Row(
            Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
                .then(if (wide) Modifier.windowInsetsPadding(safeArea.only(WindowInsetsSides.Horizontal)) else Modifier),
        ) {
            if (wide) Box(Modifier.windowInsetsPadding(safeArea.only(WindowInsetsSides.Vertical))) { sidebar() }
            Column(Modifier.weight(1f).fillMaxHeight()) {
                Box(
                    Modifier.weight(1f).fillMaxWidth()
                        .then(if (bar) Modifier.consumeWindowInsets(safeArea.only(WindowInsetsSides.Bottom)) else Modifier),
                ) { content() }
                if (bar) Box(Modifier.windowInsetsPadding(safeArea.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))) { bottomBar() }
            }
        }
    }
}

/**
 * A screen's way back. No arrow where the sidebar or the bottom bar is
 * the way out ([LocalNavRoot]). One place, so changing the rule does not
 * mean visiting every screen in the app again.
 */
@Composable
fun NavIcon(
    onBack: (() -> Unit)?,
    /** What the arrow says. */
    backLabel: String = "Back",
) {
    if (LocalNavRoot.current || onBack == null) return
    IconButton(tip = backLabel, onClick = onBack) {
        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = backLabel)
    }
}
