package io.nisfeb.talon.ui

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * UI-only preferences (composer toggles etc). Non-sensitive — desktop
 * persists to a JSON file, production Android backs with
 * SharedPreferences. Tests get the in-memory default.
 */
interface UiSettings {
    val hideComposerButtons: StateFlow<Boolean>
    fun setHideComposerButtons(hidden: Boolean)

    /**
     * A conversation's messages as bubbles (ours on the right, theirs on
     * the left), or as rows: each on the left under its author's name and
     * time. A taste rather than a screen size, so it syncs.
     */
    val chatBubbles: StateFlow<Boolean>
    fun setChatBubbles(on: Boolean)

    /**
     * The picture behind Home and behind a conversation's bubbles: a
     * file's path, kept by [ChatBackgroundFiles]; "" is none. This
     * device's alone: it never syncs. A colour behind them is the theme's.
     */
    val chatBackgroundImage: StateFlow<String>
    fun setChatBackgroundImage(path: String)

    /** Who can reach the owner, and when ([ReachSettings]). A choice of the owner's, so it syncs. */
    val reach: StateFlow<ReachSettings>
    fun setReach(settings: ReachSettings)

    /**
     * The last searches run on this device, newest first, at most five
     * (see [io.nisfeb.talon.ui.screens.withRecentSearch]). This device's
     * alone: they never sync (sneagan, 2026-11-05).
     */
    val recentSearches: StateFlow<List<String>>
    fun setRecentSearches(searches: List<String>)

    /**
     * Theme accent color preferences. The effective tint that drives
     * every primary-colored UI element (send icon, focus rings, ship
     * pip, FilterChip selected state, etc) is derived from this plus
     * the runtime ship-count signal — see [AccentSettings.effective].
     *
     * `null` for any nullable field means "unset, use auto default".
     * The auto default depends on whether the user is logged into
     * multiple ships: multi-ship users default to per-ship Profile
     * tinting (so existing users aren't impacted), single-ship users
     * default to the brand color.
     */
    val accentSettings: StateFlow<AccentSettings>
    fun setAccentSettings(settings: AccentSettings)

    /** User-made themes and the active one; synced with the other ui-prefs. */
    val themeSettings: StateFlow<io.nisfeb.talon.ui.theme.ThemeSettings>
    fun setThemeSettings(settings: io.nisfeb.talon.ui.theme.ThemeSettings)

    /** Installed fonts and the one text is set in; synced with the other ui-prefs. */
    val fontSettings: StateFlow<FontSettings>
    fun setFontSettings(settings: FontSettings)

    /**
     * Keyboard shortcuts the owner set over the defaults, by action id
     * ([BINDABLE]); a null unbinds a default. Per device: it is about
     * this keyboard. Kept nowhere by a host without shortcuts.
     */
    val keybinds: StateFlow<Map<String, KeyCombo?>> get() = NoKeybinds
    fun setKeybinds(binds: Map<String, KeyCombo?>) {}

    /**
     * Configured MCP servers (ship preset overrides, external Streamable HTTP,
     * and Desktop local stdio). Non-secret remote/ship definitions sync across
     * devices via `%settings`; credentials live exclusively in
     * [io.nisfeb.talon.ai.McpSecretStore], and local `stdio` servers stay
     * per-device on Desktop.
     */
    val mcpServers: StateFlow<List<io.nisfeb.talon.ai.McpServerConfig>> get() = NoMcpServers
    fun setMcpServers(servers: List<io.nisfeb.talon.ai.McpServerConfig>) {}

    /**
     * Device-local `%settings` sync metadata for MCP servers (deletion tombstones
     * and preserved unknown/future JSON entries & fields).
     */
    val mcpSyncMetadata: StateFlow<io.nisfeb.talon.ai.McpSyncMetadata> get() = EmptyMcpSyncMetadata
    fun setMcpSyncMetadata(metadata: io.nisfeb.talon.ai.McpSyncMetadata) {}

    /** Atomically update [mcpSyncMetadata] before [mcpServers] so sync watchers see one consistent snapshot. */
    fun setMcpServersAndSyncMetadata(
        servers: List<io.nisfeb.talon.ai.McpServerConfig>,
        metadata: io.nisfeb.talon.ai.McpSyncMetadata,
    ) {
        setMcpSyncMetadata(metadata)
        setMcpServers(servers)
    }

    /** Whether Lattice memory writes (`memory_save`/`verify`/`supersede`/`tag`) run without per-call confirmation. */
    val assistantAutoSaveMemory: StateFlow<Boolean> get() = DefaultTrueFlow
    fun setAssistantAutoSaveMemory(on: Boolean) {}

    /** Whether hands-free Voice mode reads back dictated turns and waits for "send" or "cancel". */
    val voiceConfirmBeforeSend: StateFlow<Boolean> get() = DefaultFalseFlow
    fun setVoiceConfirmBeforeSend(on: Boolean) {}

    /** Microphone processing for calls. Per device: it depends on the mic, not the person. */
    val micProcessing: StateFlow<io.nisfeb.talon.call.MicProcessing>
    fun setMicProcessing(value: io.nisfeb.talon.call.MicProcessing)

    /**
     * How channels nested under a group head sort in the home list.
     * Default [GroupChannelOrder.Recent] keeps the historical
     * "unread first, then most-recently-active" behavior. Switching
     * to [GroupChannelOrder.HostOrder] sorts by the host-defined
     * ordinal captured at bootstrap (ChannelGroupEntity.ordinal).
     * Unread channels still float to the top in either mode.
     */
    val groupChannelOrder: StateFlow<GroupChannelOrder>
    fun setGroupChannelOrder(order: GroupChannelOrder)

    /**
     * How top-level items in the home list (groups in the Groups
     * section) and inside a custom folder sort. Default
     * [FolderItemOrder.Manual] preserves the saved order — for the
     * home list that's the user's group-order (via %settings sync);
     * for folders it's the user-set ordinal of each member.
     * [FolderItemOrder.Recent] reorders by most-recent activity, with
     * unread items still floating to the top (mirrors the
     * unread-first cascade in [GroupChannelOrder.Recent]).
     */
    val folderItemOrder: StateFlow<FolderItemOrder>
    fun setFolderItemOrder(order: FolderItemOrder)

    /**
     * Ratio of total width given to the chat-list pane on wide
     * windows (≥840dp). Clamped to 0.20–0.50 at the setter; corrupt
     * values from disk get normalised on next write. See
     * [io.nisfeb.talon.ui.ChatPaneScaffold] / `DEFAULT_LIST_FRACTION`.
     */
    val chatPaneListFraction: StateFlow<Float>
    fun setChatPaneListFraction(value: Float)

    /** Width, in dp, of the thread / info pane on wide windows. */
    val rightPaneWidthDp: StateFlow<Float>
    fun setRightPaneWidthDp(value: Float)

    /**
     * The wide window's sidebar as icons alone. This device's own, never
     * synced. The defaults are for Android, which has no sidebar.
     */
    val sidebarCollapsed: StateFlow<Boolean> get() = MutableStateFlow(false)
    fun setSidebarCollapsed(value: Boolean) {}

    /**
     * Which surface the desktop / tablet-landscape rail has selected for
     * the left pane. Default [RailTab.Chats]. Persists per ship across
     * launches alongside the other UI prefs. Mobile (<840dp) ignores
     * this value — the kebab menu drives mobile nav directly via the
     * existing `showStatusFeed` / `showBookmarks` / `showActivity`
     * flags. See `DesktopShell` for the wide-pane consumer.
     */
    val activeRailTab: StateFlow<RailTab>
    fun setActiveRailTab(tab: RailTab)

    /**
     * Visibility overrides for [RailItem]s. Sparse Map — only contains
     * rows for items whose visibility differs from [RailItem.defaultVisible].
     * Read sites should use [Map.isVisible] (in `RailItem.kt`) which falls
     * back to [RailItem.defaultVisible] for absent items.
     *
     * Mutation goes through [io.nisfeb.talon.urbit.SettingsSync]'s
     * `setRailItemVisibility` (which writes the underlying Room table
     * + pokes %settings for cross-device sync). UiSettings exposes the
     * read-side flow only.
     */
    val railVisibility: StateFlow<Map<RailItem, Boolean>>

    /**
     * Per-device "use smart search by default" preference. Drives the
     * Search screen's smart-mode chip selection so it persists across
     * navigation. Independent of [io.nisfeb.talon.ai.AiSettings.Feature.SmartFeatures]
     * — that flag controls whether the feature is *available* (and
     * runs the indexer); this one tracks whether the user wants it
     * *active for their searches*. Only meaningful when the AI flag is
     * on; the chip is hidden otherwise.
     */
    val smartSearchPreferred: StateFlow<Boolean>

    /**
     * Where the home page's dial thinks you are, as one encoded line,
     * or empty when nobody has said. Per install rather than per ship:
     * it is a fact about the device, not about the identity.
     */
    val homePlace: StateFlow<String>
    fun setHomePlace(encoded: String)

    /** Calendars switched off on this device, by id. */
    val hiddenCalendars: StateFlow<Set<String>>
    fun setHiddenCalendars(ids: Set<String>)

    /** The calendars in the owner's order, by id; empty for the ship's own. */
    val calendarOrder: StateFlow<List<String>>
    fun setCalendarOrder(ids: List<String>)

    /** The calendar a new event goes to unless another is picked; "" for the first one. */
    val defaultCalendar: StateFlow<String>
    fun setDefaultCalendar(id: String)

    /** Whether the calendar opens on the week rather than the month. Per device. */
    val calendarWeekView: StateFlow<Boolean>
    fun setCalendarWeekView(on: Boolean)

    /**
     * The decision model in front of the orrery reader and behind it:
     * the gate and the status check. Per device, off by default, since
     * every message it reads goes to OpenRouter.
     */
    val orreryDecide: StateFlow<io.nisfeb.talon.orrery.DecideSettings>
    fun setOrreryDecide(d: io.nisfeb.talon.orrery.DecideSettings)

    /**
     * The local model server the orrery triage once read with, before
     * it moved into the AI profile. Read only by that move, so an older
     * install's choice is carried over; nothing sets it any more.
     */
    val orreryServerUrl: StateFlow<String>
    val orreryServerModel: StateFlow<String>

    /**
     * How the home dial reads out temperature and the hour.
     *
     * Per install, like the place: which units somebody reads is a fact
     * about them and their device, not about the ship they are logged
     * into. Defaults match where the app has most of its users rather
     * than where most of the world is, so the setting exists precisely
     * so everyone else can put it right once.
     */
    val homeFahrenheit: StateFlow<Boolean>
    fun setHomeFahrenheit(on: Boolean)
    val homeTwentyFourHour: StateFlow<Boolean>
    fun setHomeTwentyFourHour(on: Boolean)

    /**
     * Which widgets the home page carries, in what order and at what
     * size, as one encoded line. Empty means nobody has arranged it and
     * the default stands.
     */
    val homeLayout: StateFlow<String>
    fun setHomeLayout(encoded: String)
    fun setSmartSearchPreferred(preferred: Boolean)

    /**
     * Per-device preferred order of rail items. Drives both the
     * desktop rail rendering and the kebab overflow ordering. Stored
     * locally rather than via %settings — putting it in `rail_item_prefs`
     * would bump the DB version and risk wiping desktop data through
     * `fallbackToDestructiveMigration`. The trade-off: each device
     * configures its own rail order. Visibility still syncs.
     *
     * Default = [RailItem.entries] in declaration order. Returns a
     * sanitized list — exactly the set of [RailItem] values, no
     * duplicates, in the user's preferred sequence. New enum values
     * added in future versions get appended at their declaration
     * position so they show up without forcing the user to reset.
     */
    val railItemOrder: StateFlow<List<RailItem>>
    fun setRailItemOrder(items: List<RailItem>)

    /**
     * The sections the owner put on the phone's bottom bar. Null until they
     * choose, which is the first four of [railItemOrder]. Travels with the ship.
     */
    val barTabs: StateFlow<Set<RailItem>?>
    fun setBarTabs(tabs: Set<RailItem>)

    /**
     * Per-device power-user opt-in. Off by default; flipping on
     * surfaces advanced surfaces that can poke arbitrary agents on
     * the user's ship — currently the `/poke <app> <mark> <noun>`
     * slash command. Per-device (not synced) so a toggle on phone
     * doesn't grant the same surface on desktop without explicit
     * consent on each device.
     */
    val powerFeaturesEnabled: StateFlow<Boolean>
    fun setPowerFeaturesEnabled(enabled: Boolean)

    /**
     * What a swipe on a message does: quote it in the composer (the
     * default) or open its thread. A touch gesture, so a per-device
     * preference. Where a quote cannot be sent -- a DM, a reply -- the
     * swipe opens the thread whatever this says.
     */
    val swipeQuotes: StateFlow<Boolean>
    fun setSwipeQuotes(quotes: Boolean)

    /**
     * Per-device density preference for chat-list and message-row
     * surfaces. Drives [ChatDensity] via [LocalChatDensity]. Stored
     * locally; not synced via %settings (matches the accent /
     * composer-buttons pattern — cosmetic prefs stay where the user
     * set them).
     */
    val density: StateFlow<Density>
    fun setDensity(mode: Density)

    /**
     * Per-device font-scale multiplier, layered on top of the
     * density preset's own font multiplier. Driven by the
     * Ctrl/Cmd +/-/0 desktop shortcuts (see [ShortcutAction]). 1.0 =
     * no extra scaling. Clamped to [FONT_SCALE_MIN]..[FONT_SCALE_MAX]
     * at the setter. Stored locally, not synced — a cosmetic
     * per-device preference like density / accent.
     */
    val fontScale: StateFlow<Float>
    fun setFontScale(scale: Float)

    /**
     * Diameter in dp of the circular avatars in the chat list's
     * favourites strip, which also governs the strip's height.
     * Clamped to [FAVOURITES_SIZE_MIN_DP]..[FAVOURITES_SIZE_MAX_DP].
     * Per device: phones and desktop panes favour different sizes.
     */
    val favouritesSizeDp: StateFlow<Float>
    fun setFavouritesSizeDp(dp: Float)

    /**
     * Optional user-supplied Telegram Bot API token (from @BotFather) for
     * importing Telegram sticker packs directly without touching the relay.
     * Device-local secret — never synced via `%settings`.
     */
    val telegramBotToken: StateFlow<String> get() = EmptyStringFlow
    fun setTelegramBotToken(token: String) {}

    /** Whether animated stickers play in chat (off draws frame 0). Per-device. */
    val animateStickers: StateFlow<Boolean> get() = DefaultTrueFlow
    fun setAnimateStickers(animate: Boolean) {}

    /**
     * Preferred desktop microphone mixer name for built-in dictation; "" uses
     * the system default. Per-device and desktop-only (never synced).
     */
    val desktopMicDevice: StateFlow<String> get() = EmptyStringFlow
    fun setDesktopMicDevice(name: String) {}
}

const val FONT_SCALE_MIN = 0.7f
const val FONT_SCALE_MAX = 2.0f
const val FONT_SCALE_STEP = 0.1f

const val FAVOURITES_SIZE_DEFAULT_DP = 52f
const val FAVOURITES_SIZE_MIN_DP = 28f
const val FAVOURITES_SIZE_MAX_DP = 96f
const val FAVOURITES_SIZE_STEP_DP = 8f

/** Clamp to the allowed favourites-circle diameter range; non-finite falls back to default. */
fun clampFavouritesSizeDp(raw: Float): Float =
    if (raw.isFinite()) raw.coerceIn(FAVOURITES_SIZE_MIN_DP, FAVOURITES_SIZE_MAX_DP)
    else FAVOURITES_SIZE_DEFAULT_DP

/** Clamp and round to a whole dp for persistence so non-integer densities don't drift into float noise. */
fun normalizeFavouritesSizeDp(raw: Float): Float =
    kotlin.math.round(clampFavouritesSizeDp(raw))

/** Clamp + round to a clean step so repeated nudges don't drift into
 *  float noise (e.g. 1.0000001). */
fun normalizeFontScale(raw: Float): Float {
    val clamped = raw.coerceIn(FONT_SCALE_MIN, FONT_SCALE_MAX)
    return kotlin.math.round(clamped * 10f) / 10f
}

enum class GroupChannelOrder { Recent, HostOrder }

/**
 * How the home list's Groups section and any custom folder's
 * contents are ordered at the top level. See [UiSettings.folderItemOrder].
 */
enum class FolderItemOrder { Manual, Recent }

/**
 * How the active ship's accent gets resolved to a single color.
 *
 * - [Brand] — always use the Talon brand primary. The off state.
 * - [Profile] — use the active ship's `%contacts` color (the per-ship
 *   visual cue users have leaned on for multi-ship sessions).
 * - [Custom] — use [AccentSettings.customHex] verbatim.
 */
enum class AccentMode { Brand, Profile, Custom }

/**
 * Stored shape; [enabled] starts null so we can distinguish "user
 * never touched this setting" from "user explicitly chose off". The
 * latter must survive a single-ship → multi-ship transition without
 * silently flipping back on.
 */
data class AccentSettings(
    val enabled: Boolean? = null,
    val mode: AccentMode = AccentMode.Profile,
    val customHex: String? = null,
) {
    companion object {
        /**
         * Effective on/off: stored value when set, otherwise true
         * for multi-ship users (preserves the v0.7.x per-ship pip /
         * send tint they're used to) and false for single-ship.
         */
        fun isEnabled(stored: AccentSettings, multiShip: Boolean): Boolean =
            stored.enabled ?: multiShip
    }
}

class InMemoryUiSettings(
    initialHide: Boolean = false,
    initialAccent: AccentSettings = AccentSettings(),
    initialGroupOrder: GroupChannelOrder = GroupChannelOrder.Recent,
    initialFolderItemOrder: FolderItemOrder = FolderItemOrder.Manual,
    initialChatPaneListFraction: Float = 0.30f,
    initialActiveRailTab: RailTab = RailTab.Chats,
    initialRailVisibility: Map<RailItem, Boolean> = emptyMap(),
    initialSmartSearchPreferred: Boolean = false,
    initialRailItemOrder: List<RailItem> = RailItem.entries,
) : UiSettings {
    private val _hideComposerButtons = MutableStateFlow(initialHide)
    override val hideComposerButtons: StateFlow<Boolean> =
        _hideComposerButtons.asStateFlow()
    override fun setHideComposerButtons(hidden: Boolean) {
        _hideComposerButtons.value = hidden
    }

    private val _chatBubbles = MutableStateFlow(true)
    override val chatBubbles: StateFlow<Boolean> = _chatBubbles.asStateFlow()
    override fun setChatBubbles(on: Boolean) {
        _chatBubbles.value = on
    }

    private val _chatBackgroundImage = MutableStateFlow("")
    override val chatBackgroundImage: StateFlow<String> = _chatBackgroundImage.asStateFlow()
    override fun setChatBackgroundImage(path: String) {
        _chatBackgroundImage.value = path
    }

    private val _reach = MutableStateFlow(ReachSettings())
    override val reach: StateFlow<ReachSettings> = _reach.asStateFlow()
    override fun setReach(settings: ReachSettings) {
        _reach.value = settings
    }

    private val _recentSearches = MutableStateFlow<List<String>>(emptyList())
    override val recentSearches: StateFlow<List<String>> = _recentSearches.asStateFlow()
    override fun setRecentSearches(searches: List<String>) {
        _recentSearches.value = searches
    }

    private val _accentSettings = MutableStateFlow(initialAccent)
    override val accentSettings: StateFlow<AccentSettings> =
        _accentSettings.asStateFlow()
    override fun setAccentSettings(settings: AccentSettings) {
        _accentSettings.value = settings
    }
    private val _themeSettings = MutableStateFlow(io.nisfeb.talon.ui.theme.ThemeSettings())
    override val themeSettings: StateFlow<io.nisfeb.talon.ui.theme.ThemeSettings> = _themeSettings.asStateFlow()
    private val _fontSettings = MutableStateFlow(FontSettings())
    override val fontSettings: StateFlow<FontSettings> = _fontSettings.asStateFlow()
    override fun setFontSettings(settings: FontSettings) {
        _fontSettings.value = settings
    }
    private val _keybinds = MutableStateFlow<Map<String, KeyCombo?>>(emptyMap())
    override val keybinds: StateFlow<Map<String, KeyCombo?>> = _keybinds.asStateFlow()
    override fun setKeybinds(binds: Map<String, KeyCombo?>) {
        _keybinds.value = binds
    }
    private val _mcpServers = MutableStateFlow<List<io.nisfeb.talon.ai.McpServerConfig>>(emptyList())
    override val mcpServers: StateFlow<List<io.nisfeb.talon.ai.McpServerConfig>> = _mcpServers.asStateFlow()
    override fun setMcpServers(servers: List<io.nisfeb.talon.ai.McpServerConfig>) {
        _mcpServers.value = servers
    }
    private val _mcpSyncMetadata = MutableStateFlow(io.nisfeb.talon.ai.McpSyncMetadata.Empty)
    override val mcpSyncMetadata: StateFlow<io.nisfeb.talon.ai.McpSyncMetadata> = _mcpSyncMetadata.asStateFlow()
    override fun setMcpSyncMetadata(metadata: io.nisfeb.talon.ai.McpSyncMetadata) {
        _mcpSyncMetadata.value = metadata
    }
    override fun setThemeSettings(settings: io.nisfeb.talon.ui.theme.ThemeSettings) {
        _themeSettings.value = settings
    }
    private val _micProcessing = MutableStateFlow(io.nisfeb.talon.call.MicProcessing())
    override val micProcessing: StateFlow<io.nisfeb.talon.call.MicProcessing> = _micProcessing.asStateFlow()
    override fun setMicProcessing(value: io.nisfeb.talon.call.MicProcessing) {
        _micProcessing.value = value
    }

    private val _groupChannelOrder = MutableStateFlow(initialGroupOrder)
    override val groupChannelOrder: StateFlow<GroupChannelOrder> =
        _groupChannelOrder.asStateFlow()
    override fun setGroupChannelOrder(order: GroupChannelOrder) {
        _groupChannelOrder.value = order
    }

    private val _folderItemOrder = MutableStateFlow(initialFolderItemOrder)
    override val folderItemOrder: StateFlow<FolderItemOrder> =
        _folderItemOrder.asStateFlow()
    override fun setFolderItemOrder(order: FolderItemOrder) {
        _folderItemOrder.value = order
    }

    private val _chatPaneListFraction = MutableStateFlow(
        initialChatPaneListFraction.coerceIn(0.20f, 0.50f),
    )
    override val chatPaneListFraction: StateFlow<Float> =
        _chatPaneListFraction.asStateFlow()
    override fun setChatPaneListFraction(value: Float) {
        _chatPaneListFraction.value = value.coerceIn(0.20f, 0.50f)
    }
    private val _rightPaneWidthDp = MutableStateFlow(360f)
    override val rightPaneWidthDp: StateFlow<Float> = _rightPaneWidthDp.asStateFlow()
    override fun setRightPaneWidthDp(value: Float) { _rightPaneWidthDp.value = value.coerceIn(280f, 900f) }

    private val _sidebarCollapsed = MutableStateFlow(false)
    override val sidebarCollapsed: StateFlow<Boolean> = _sidebarCollapsed.asStateFlow()
    override fun setSidebarCollapsed(value: Boolean) { _sidebarCollapsed.value = value }

    private val _activeRailTab = MutableStateFlow(initialActiveRailTab)
    override val activeRailTab: StateFlow<RailTab> =
        _activeRailTab.asStateFlow()
    override fun setActiveRailTab(tab: RailTab) {
        _activeRailTab.value = tab
    }

    // Test-only mutator. The interface intentionally has no setter for
    // [railVisibility] — production mutation goes through
    // SettingsSyncImpl.setRailItemVisibility which writes the Room
    // table directly. This non-override helper lets unit tests exercise
    // the read-flow without standing up a full DAO.
    private val _railVisibility = MutableStateFlow(initialRailVisibility)
    override val railVisibility: StateFlow<Map<RailItem, Boolean>> =
        _railVisibility.asStateFlow()
    fun setRailVisibility(item: RailItem, visible: Boolean) {
        _railVisibility.value = _railVisibility.value.toMutableMap().apply {
            if (visible == item.defaultVisible) remove(item) else this[item] = visible
        }
    }

    private val _homePlace = MutableStateFlow("")
    override val homePlace: StateFlow<String> = _homePlace.asStateFlow()
    override fun setHomePlace(encoded: String) { _homePlace.value = encoded }
    private val _hiddenCalendars = MutableStateFlow<Set<String>>(emptySet())
    override val hiddenCalendars: StateFlow<Set<String>> = _hiddenCalendars.asStateFlow()
    override fun setHiddenCalendars(ids: Set<String>) { _hiddenCalendars.value = ids }
    private val _calendarOrder = MutableStateFlow<List<String>>(emptyList())
    override val calendarOrder: StateFlow<List<String>> = _calendarOrder.asStateFlow()
    override fun setCalendarOrder(ids: List<String>) { _calendarOrder.value = ids }
    private val _defaultCalendar = MutableStateFlow("")
    override val defaultCalendar: StateFlow<String> = _defaultCalendar.asStateFlow()
    override fun setDefaultCalendar(id: String) { _defaultCalendar.value = id }
    private val _calendarWeekView = MutableStateFlow(false)
    override val calendarWeekView: StateFlow<Boolean> = _calendarWeekView.asStateFlow()
    override fun setCalendarWeekView(on: Boolean) { _calendarWeekView.value = on }
    private val _orreryDecide = MutableStateFlow(io.nisfeb.talon.orrery.DecideSettings())
    override val orreryDecide: StateFlow<io.nisfeb.talon.orrery.DecideSettings> = _orreryDecide.asStateFlow()
    override fun setOrreryDecide(d: io.nisfeb.talon.orrery.DecideSettings) { _orreryDecide.value = d }
    override val orreryServerUrl: StateFlow<String> = MutableStateFlow("")
    override val orreryServerModel: StateFlow<String> = MutableStateFlow("")

    private val _homeFahrenheit = MutableStateFlow(true)
    override val homeFahrenheit: StateFlow<Boolean> = _homeFahrenheit.asStateFlow()
    override fun setHomeFahrenheit(on: Boolean) { _homeFahrenheit.value = on }

    private val _homeTwentyFourHour = MutableStateFlow(false)
    override val homeTwentyFourHour: StateFlow<Boolean> = _homeTwentyFourHour.asStateFlow()
    override fun setHomeTwentyFourHour(on: Boolean) { _homeTwentyFourHour.value = on }

    private val _homeLayout = MutableStateFlow("")
    override val homeLayout: StateFlow<String> = _homeLayout.asStateFlow()
    override fun setHomeLayout(encoded: String) { _homeLayout.value = encoded }

    private val _smartSearchPreferred = MutableStateFlow(initialSmartSearchPreferred)
    override val smartSearchPreferred: StateFlow<Boolean> =
        _smartSearchPreferred.asStateFlow()
    override fun setSmartSearchPreferred(preferred: Boolean) {
        _smartSearchPreferred.value = preferred
    }

    private val _railItemOrder = MutableStateFlow(sanitizeRailItemOrder(initialRailItemOrder))
    override val railItemOrder: StateFlow<List<RailItem>> = _railItemOrder.asStateFlow()
    override fun setRailItemOrder(items: List<RailItem>) {
        _railItemOrder.value = sanitizeRailItemOrder(items)
    }

    private val _barTabs = MutableStateFlow<Set<RailItem>?>(null)
    override val barTabs: StateFlow<Set<RailItem>?> = _barTabs.asStateFlow()
    override fun setBarTabs(tabs: Set<RailItem>) {
        _barTabs.value = tabs
    }

    private val _powerFeaturesEnabled = MutableStateFlow(false)
    override val powerFeaturesEnabled: StateFlow<Boolean> = _powerFeaturesEnabled.asStateFlow()
    override fun setPowerFeaturesEnabled(enabled: Boolean) {
        _powerFeaturesEnabled.value = enabled
    }

    private val _swipeQuotes = MutableStateFlow(true)
    override val swipeQuotes: StateFlow<Boolean> = _swipeQuotes.asStateFlow()
    override fun setSwipeQuotes(quotes: Boolean) {
        _swipeQuotes.value = quotes
    }

    private val _density = MutableStateFlow(Density.Comfortable)
    override val density: StateFlow<Density> = _density.asStateFlow()
    override fun setDensity(mode: Density) {
        _density.value = mode
    }

    private val _fontScale = MutableStateFlow(1.0f)
    override val fontScale: StateFlow<Float> = _fontScale.asStateFlow()
    override fun setFontScale(scale: Float) {
        _fontScale.value = normalizeFontScale(scale)
    }

    private val _favouritesSizeDp = MutableStateFlow(FAVOURITES_SIZE_DEFAULT_DP)
    override val favouritesSizeDp: StateFlow<Float> = _favouritesSizeDp.asStateFlow()
    override fun setFavouritesSizeDp(dp: Float) {
        _favouritesSizeDp.value = normalizeFavouritesSizeDp(dp)
    }

    private val _telegramBotToken = MutableStateFlow("")
    override val telegramBotToken: StateFlow<String> = _telegramBotToken.asStateFlow()
    override fun setTelegramBotToken(token: String) {
        _telegramBotToken.value = token.trim()
    }

    private val _animateStickers = MutableStateFlow(true)
    override val animateStickers: StateFlow<Boolean> = _animateStickers.asStateFlow()
    override fun setAnimateStickers(animate: Boolean) {
        _animateStickers.value = animate
    }

    private val _assistantAutoSaveMemory = MutableStateFlow(true)
    override val assistantAutoSaveMemory: StateFlow<Boolean> = _assistantAutoSaveMemory.asStateFlow()
    override fun setAssistantAutoSaveMemory(on: Boolean) {
        _assistantAutoSaveMemory.value = on
    }

    private val _voiceConfirmBeforeSend = MutableStateFlow(false)
    override val voiceConfirmBeforeSend: StateFlow<Boolean> = _voiceConfirmBeforeSend.asStateFlow()
    override fun setVoiceConfirmBeforeSend(on: Boolean) {
        _voiceConfirmBeforeSend.value = on
    }

    private val _desktopMicDevice = MutableStateFlow("")
    override val desktopMicDevice: StateFlow<String> = _desktopMicDevice.asStateFlow()
    override fun setDesktopMicDevice(name: String) {
        _desktopMicDevice.value = name.trim()
    }
}

private val EmptyStringFlow: StateFlow<String> = MutableStateFlow("").asStateFlow()
private val DefaultTrueFlow: StateFlow<Boolean> = MutableStateFlow(true).asStateFlow()
private val DefaultFalseFlow: StateFlow<Boolean> = MutableStateFlow(false).asStateFlow()

/** [UiSettings.keybinds] where a host keeps none: the defaults alone. */
private val NoKeybinds: StateFlow<Map<String, KeyCombo?>> = MutableStateFlow<Map<String, KeyCombo?>>(emptyMap()).asStateFlow()
private val NoMcpServers: StateFlow<List<io.nisfeb.talon.ai.McpServerConfig>> = MutableStateFlow<List<io.nisfeb.talon.ai.McpServerConfig>>(emptyList()).asStateFlow()
private val EmptyMcpSyncMetadata: StateFlow<io.nisfeb.talon.ai.McpSyncMetadata> = MutableStateFlow(io.nisfeb.talon.ai.McpSyncMetadata.Empty).asStateFlow()

/** The shell's [UiSettings], for a sheet with no path to them otherwise: a profile's favourite star. Null in a tree with none. */
val LocalUiSettings = androidx.compose.runtime.staticCompositionLocalOf<UiSettings?> { null }
