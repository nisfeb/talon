package io.nisfeb.talon.ui.screens

/**
 * One thing the owner can set, and the page it lives on. [words] are the
 * other names people use for it ("dark" for Theme), so a search finds it.
 */
data class SettingsEntry(val label: String, val page: SettingsPage, val words: List<String> = emptyList())

/**
 * Every row, switch and section the owner can set, written by hand. A test
 * walks each page and fails when a switch drawn there is missing from here,
 * and another fails when an entry names a page that has no entry at all.
 */
val SETTINGS_INDEX: List<SettingsEntry> = listOf(
    SettingsEntry("Theme", SettingsPage.Appearance, listOf("dark", "light", "system", "colors", "custom theme", "new theme")),
    SettingsEntry("Density", SettingsPage.Appearance, listOf("compact", "comfortable", "cozy", "spacing", "row height", "text size")),
    SettingsEntry("Font", SettingsPage.Appearance, listOf("serif", "monospace", "typeface", "text")),
    SettingsEntry("Custom accent color", SettingsPage.Appearance, listOf("colour", "hex", "profile color", "highlight")),
    SettingsEntry("Apps", SettingsPage.General, listOf("calendar", "mail", "tasks", "orrery", "lattice")),
    SettingsEntry("Edit menu", SettingsPage.General, listOf("sidebar", "bar", "sections", "hide", "reorder")),
    SettingsEntry("Always show addresses", SettingsPage.General, listOf("ship names", "patp", "nicknames")),
    SettingsEntry("Word names for planets and moons", SettingsPage.General, listOf("sigil", "names", "pronounce")),
    SettingsEntry("Time format", SettingsPage.General, listOf("12-hour", "24-hour", "clock")),
    SettingsEntry("Home", SettingsPage.Home, listOf("widgets", "needs you", "clock and weather", "new", "chat", "mail", "today", "statuses", "clock", "weather", "fahrenheit", "celsius", "layout")),
    SettingsEntry("Chat list order", SettingsPage.Chats, listOf("sort", "most recent", "saved order", "host order")),
    SettingsEntry("Messages", SettingsPage.Chats, listOf("bubbles", "rows")),
    SettingsEntry("Hide composer buttons", SettingsPage.Chats, listOf("composer", "attach", "send")),
    SettingsEntry("Swiping a message", SettingsPage.Chats, listOf("swipe", "quote", "reply", "thread")),
    SettingsEntry("Stickers", SettingsPage.Chats, listOf("animate", "gif")),
    SettingsEntry("Quiet hours", SettingsPage.Notifications, listOf("mute", "sleep", "night", "do not disturb")),
    SettingsEntry("Who can message you", SettingsPage.Notifications, listOf("reach", "dm", "anyone", "people I've added")),
    SettingsEntry("Delivery check", SettingsPage.Notifications, listOf("sync", "channel", "battery", "background")),
    SettingsEntry("Background delivery", SettingsPage.Notifications, listOf("battery optimization", "push")),
    SettingsEntry("Turn on AI", SettingsPage.Ai, listOf("armillary", "models", "top up", "api key", "provider")),
    SettingsEntry("AI features", SettingsPage.Ai, listOf("assistant", "catch-up", "summary", "transcripts", "call transcripts")),
    SettingsEntry("Assistant behavior", SettingsPage.Ai, listOf("instructions", "prompt", "memories", "voice mode", "read back", "loops")),
    SettingsEntry("Quick dictation", SettingsPage.Ai, listOf("voice", "microphone", "speech")),
    SettingsEntry("Enable Groundwire Assistant", SettingsPage.Orrery, listOf("orrery", "turn on", "off")),
    SettingsEntry("Pause Orrery", SettingsPage.Orrery, listOf("stop", "resume")),
    SettingsEntry("Evening review reminder", SettingsPage.Orrery, listOf("daily", "notification")),
    SettingsEntry("Who can call you", SettingsPage.Calls, listOf("ring", "only people on my list", "anyone")),
    SettingsEntry("Call servers", SettingsPage.Calls, listOf("turn", "stun", "relay")),
    SettingsEntry("Microphone processing", SettingsPage.Calls, listOf("noise suppression", "echo cancellation", "auto gain")),
    SettingsEntry("Keyboard shortcuts", SettingsPage.Shortcuts, listOf("keys", "hotkeys")),
    SettingsEntry("Login QR generator", SettingsPage.Node, listOf("login qr", "qr code", "sign in", "other device")),
    SettingsEntry("Your node", SettingsPage.Node, listOf("ship", "account", "urbit", "sign out", "nodes")),
    SettingsEntry("Power features", SettingsPage.Experimental, listOf("poke", "advanced", "developer")),
    SettingsEntry("Version", SettingsPage.About, listOf("build", "update", "source", "platform")),
)

private fun tokens(s: String): List<String> =
    s.lowercase().split(Regex("[^\\p{L}\\p{N}']+")).filter { it.isNotEmpty() }

/**
 * What matches [query]: every word typed starts a word of the label (a
 * label match, ranked first) or of the label or its other words (a keyword
 * match). Entries on a page that is not [visible] are dropped. A blank
 * query gives nothing.
 */
fun searchSettings(
    query: String,
    index: List<SettingsEntry> = SETTINGS_INDEX,
    visible: Set<SettingsPage>,
): List<SettingsEntry> {
    val q = tokens(query)
    if (q.isEmpty()) return emptyList()
    fun hits(entry: SettingsEntry, pool: List<String>) = q.all { w -> pool.any { it.startsWith(w) } }
    val ranked = index.filter { it.page in visible }.mapNotNull { e ->
        val label = tokens(e.label)
        when {
            hits(e, label) -> 0 to e
            hits(e, label + e.words.flatMap(::tokens)) -> 1 to e
            else -> null
        }
    }
    return ranked.sortedBy { it.first }.map { it.second }
}
