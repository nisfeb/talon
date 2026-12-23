package io.nisfeb.talon.ui.screens

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Every page of Settings, in the order the rail and the phone list show
 * them. This is the one place a page is named: the shells, the list, the
 * rail and the search all hold a `SettingsPage`, so a deep link cannot
 * land on a page that does not exist.
 */
enum class SettingsPage(val label: String) {
    Appearance("Appearance"),
    General("General"),
    Home("Home"),
    Chats("Chats"),
    Notifications("Notifications"),
    Ai("AI"),
    Orrery("Assistant"),
    Calls("Calls"),
    Shortcuts("Keyboard shortcuts"),
    Node("Your node"),
    Experimental("Experimental"),
    About("About"),
}

/**
 * Which page Settings shows. [page] is null on a phone's list. A [start]
 * that is not [visible] (Calls with no calling, Shortcuts on a phone)
 * falls back to the list on a phone and to the first page on a wide
 * window.
 */
class SettingsNav(
    visible: List<SettingsPage>,
    start: SettingsPage?,
    wide: Boolean,
) {
    var visible by mutableStateOf(visible)
    var wide by mutableStateOf(wide)
    var page by mutableStateOf(start?.takeIf { it in visible })
        private set

    fun open(p: SettingsPage) {
        if (p in visible) page = p
    }

    /** True when it went from a page to the list, false when there was nothing to leave. */
    fun back(): Boolean {
        if (wide || page == null) return false
        page = null
        return true
    }

    /** The page a wide window shows: the chosen one, else the first. */
    fun resolve(): SettingsPage = page?.takeIf { it in visible } ?: visible.first()
}
