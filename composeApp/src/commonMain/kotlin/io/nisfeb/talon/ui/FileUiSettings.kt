package io.nisfeb.talon.ui

import io.nisfeb.talon.data.AppDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Where a [FileUiSettings] keeps its JSON. Platforms differ only in
 * how they touch the disk — desktop writes through java.nio with an
 * atomic move, iOS through okio under Documents — so that is the only
 * thing they supply.
 */
interface UiSettingsStore {
    fun read(): String?
    fun write(text: String)

    /** Keep [text], a file that would not parse, before it is written over. */
    fun keepBad(text: String) {}
}

/**
 * JSON-backed UI settings, shared by every platform that has a disk.
 * Writes go through [UiSettingsStore] so a crash mid-write can't
 * truncate the file to an unparseable state.
 *
 * [railVisibility] is the exception — its rows live in the per-ship
 * Room database (sparse `rail_item_prefs` table) so they can sync via
 * %settings. The flow here is a read-only projection of that table.
 * Mutation goes through `SettingsSyncImpl.setRailItemVisibility`.
 */
class FileUiSettings(
    private val store: UiSettingsStore,
    private val db: AppDatabase,
    private val scope: CoroutineScope,
) : UiSettings {
    @Serializable
    private data class Persisted(
        val hideComposerButtons: Boolean = false,
        val chatBubbles: Boolean = true,
        val chatBackgroundImage: String = "",
        val reach: ReachSettings = ReachSettings(),
        val recentSearches: List<String> = emptyList(),
        // Accent settings — `enabled` is nullable so we can tell
        // "user never opted in" apart from "user explicitly off",
        // matching the contract in [AccentSettings].
        val accentEnabled: Boolean? = null,
        val accentMode: String = AccentMode.Profile.name,
        val accentCustomHex: String? = null,
        // Channel ordering inside group dropdowns on the home list.
        val groupChannelOrder: String = GroupChannelOrder.Recent.name,
        // Top-level item ordering inside custom folders and the
        // home list's Groups section. Default Manual keeps the
        // pre-existing saved-order behavior so the setting is opt-in.
        val folderItemOrder: String = FolderItemOrder.Manual.name,
        // Fraction of total width given to the chat-list pane on wide windows.
        val chatPaneListFraction: Float = 0.30f,
        val rightPaneWidthDp: Float = 360f,
        val sidebarCollapsed: Boolean = false,
        val activeRailTab: String = RailTab.Chats.name,
        val smartSearchPreferred: Boolean = false,
        val homePlace: String = "",
        val hiddenCalendars: List<String> = emptyList(),
        val calendarOrder: List<String> = emptyList(),
        val defaultCalendar: String = "",
        val calendarWeekView: Boolean = false,
        val orreryDecide: io.nisfeb.talon.orrery.DecideSettings = io.nisfeb.talon.orrery.DecideSettings(),
        val orreryServerUrl: String = "",
        val orreryServerModel: String = "",
        val homeFahrenheit: Boolean = true,
        val homeTwentyFourHour: Boolean = false,
        val homeLayout: String = "",
        val railItemOrder: List<String> = emptyList(),
        val barTabs: List<String>? = null,
        val powerFeaturesEnabled: Boolean = false,
        val swipeQuotes: Boolean = true,
        val density: String = Density.Comfortable.name,
        val fontScale: Float = 1.0f,
        val favouritesSizeDp: Float = FAVOURITES_SIZE_DEFAULT_DP,
        val alwaysPatp: Boolean = false,
        val nonCometNames: Boolean = false,
        /** [io.nisfeb.talon.ui.theme.ThemeSettings] as JSON text. */
        val customThemes: String = "",
        /** [FontSettings] as JSON text. */
        val fonts: String = "",
        val micNoiseSuppression: Boolean = true,
        val micEchoCancellation: Boolean = true,
        val micAutoGainControl: Boolean = true,
        /** [UiSettings.keybinds]. */
        val keybinds: Map<String, KeyCombo?> = emptyMap(),
        val telegramBotToken: String = "",
        val animateStickers: Boolean = true,
        val mcpServers: List<io.nisfeb.talon.ai.McpServerConfig> = emptyList(),
        val mcpSyncMetadata: io.nisfeb.talon.ai.McpSyncMetadata = io.nisfeb.talon.ai.McpSyncMetadata.Empty,
        val assistantAutoSaveMemory: Boolean = true,
        val voiceConfirmBeforeSend: Boolean = false,
        val desktopMicDevice: String = "",
    )

    private val writeLock = kotlinx.atomicfu.locks.SynchronizedObject()
    private val initial = loadInitial()

    init {
        ShipNames.alwaysPatp.value = initial.alwaysPatp
        ShipNames.persist = { persistCurrent() }
        AzimuthNames.enabled.value = initial.nonCometNames
        AzimuthNames.persist = { persistCurrent() }
    }
    private val _hideComposerButtons = MutableStateFlow(initial.hideComposerButtons)
    override val hideComposerButtons: StateFlow<Boolean> =
        _hideComposerButtons.asStateFlow()

    private val _chatBubbles = MutableStateFlow(initial.chatBubbles)
    override val chatBubbles: StateFlow<Boolean> = _chatBubbles.asStateFlow()

    private val _chatBackgroundImage = MutableStateFlow(initial.chatBackgroundImage)
    override val chatBackgroundImage: StateFlow<String> = _chatBackgroundImage.asStateFlow()

    private val _reach = MutableStateFlow(initial.reach)
    override val reach: StateFlow<ReachSettings> = _reach.asStateFlow()

    private val _recentSearches = MutableStateFlow(initial.recentSearches)
    override val recentSearches: StateFlow<List<String>> = _recentSearches.asStateFlow()

    private val _accentSettings = MutableStateFlow(
        AccentSettings(
            enabled = initial.accentEnabled,
            mode = runCatching { AccentMode.valueOf(initial.accentMode) }
                .getOrDefault(AccentMode.Profile),
            customHex = initial.accentCustomHex,
        ),
    )
    override val accentSettings: StateFlow<AccentSettings> =
        _accentSettings.asStateFlow()
    private val _themeSettings = MutableStateFlow(
        io.nisfeb.talon.ui.theme.ThemeSettings.fromJson(initial.customThemes)
            ?: io.nisfeb.talon.ui.theme.ThemeSettings(),
    )
    override val themeSettings: StateFlow<io.nisfeb.talon.ui.theme.ThemeSettings> =
        _themeSettings.asStateFlow()
    override fun setThemeSettings(settings: io.nisfeb.talon.ui.theme.ThemeSettings) {
        if (_themeSettings.value == settings) return
        _themeSettings.value = settings
        persistCurrent()
    }
    private val _fontSettings = MutableStateFlow(FontSettings.fromJson(initial.fonts) ?: FontSettings())
    override val fontSettings: StateFlow<FontSettings> = _fontSettings.asStateFlow()
    override fun setFontSettings(settings: FontSettings) {
        if (_fontSettings.value == settings) return
        _fontSettings.value = settings
        persistCurrent()
    }
    private val _keybinds = MutableStateFlow(initial.keybinds)
    override val keybinds: StateFlow<Map<String, KeyCombo?>> = _keybinds.asStateFlow()
    override fun setKeybinds(binds: Map<String, KeyCombo?>) {
        if (_keybinds.value == binds) return
        _keybinds.value = binds
        persistCurrent()
    }
    private val _mcpServers = MutableStateFlow(initial.mcpServers)
    override val mcpServers: StateFlow<List<io.nisfeb.talon.ai.McpServerConfig>> = _mcpServers.asStateFlow()
    override fun setMcpServers(servers: List<io.nisfeb.talon.ai.McpServerConfig>) {
        val (scrubbed, _) = io.nisfeb.talon.ai.migrateLegacyMcpSecrets(
            servers,
            io.nisfeb.talon.ai.McpSecretStores.default,
        )
        if (_mcpServers.value == scrubbed) return
        _mcpServers.value = scrubbed
        persistCurrent()
    }
    private val _mcpSyncMetadata = MutableStateFlow(initial.mcpSyncMetadata)
    override val mcpSyncMetadata: StateFlow<io.nisfeb.talon.ai.McpSyncMetadata> = _mcpSyncMetadata.asStateFlow()
    override fun setMcpSyncMetadata(metadata: io.nisfeb.talon.ai.McpSyncMetadata) {
        if (_mcpSyncMetadata.value == metadata) return
        _mcpSyncMetadata.value = metadata
        persistCurrent()
    }
    override fun setMcpServersAndSyncMetadata(
        servers: List<io.nisfeb.talon.ai.McpServerConfig>,
        metadata: io.nisfeb.talon.ai.McpSyncMetadata,
    ) {
        val (scrubbed, _) = io.nisfeb.talon.ai.migrateLegacyMcpSecrets(
            servers,
            io.nisfeb.talon.ai.McpSecretStores.default,
        )
        val metaChanged = _mcpSyncMetadata.value != metadata
        val serversChanged = _mcpServers.value != scrubbed
        if (!metaChanged && !serversChanged) return
        _mcpSyncMetadata.value = metadata
        _mcpServers.value = scrubbed
        persistCurrent()
    }
    private val _assistantAutoSaveMemory = MutableStateFlow(initial.assistantAutoSaveMemory)
    override val assistantAutoSaveMemory: StateFlow<Boolean> = _assistantAutoSaveMemory.asStateFlow()
    override fun setAssistantAutoSaveMemory(on: Boolean) {
        if (_assistantAutoSaveMemory.value == on) return
        _assistantAutoSaveMemory.value = on
        persistCurrent()
    }
    private val _voiceConfirmBeforeSend = MutableStateFlow(initial.voiceConfirmBeforeSend)
    override val voiceConfirmBeforeSend: StateFlow<Boolean> = _voiceConfirmBeforeSend.asStateFlow()
    override fun setVoiceConfirmBeforeSend(on: Boolean) {
        if (_voiceConfirmBeforeSend.value == on) return
        _voiceConfirmBeforeSend.value = on
        persistCurrent()
    }
    private val _micProcessing = MutableStateFlow(
        io.nisfeb.talon.call.MicProcessing(
            noiseSuppression = initial.micNoiseSuppression,
            echoCancellation = initial.micEchoCancellation,
            autoGainControl = initial.micAutoGainControl,
        ),
    )
    override val micProcessing: StateFlow<io.nisfeb.talon.call.MicProcessing> = _micProcessing.asStateFlow()
    override fun setMicProcessing(value: io.nisfeb.talon.call.MicProcessing) {
        if (_micProcessing.value == value) return
        _micProcessing.value = value
        persistCurrent()
    }

    private val _groupChannelOrder = MutableStateFlow(
        runCatching { GroupChannelOrder.valueOf(initial.groupChannelOrder) }
            .getOrDefault(GroupChannelOrder.Recent),
    )
    override val groupChannelOrder: StateFlow<GroupChannelOrder> =
        _groupChannelOrder.asStateFlow()

    private val _folderItemOrder = MutableStateFlow(
        runCatching { FolderItemOrder.valueOf(initial.folderItemOrder) }
            .getOrDefault(FolderItemOrder.Manual),
    )
    override val folderItemOrder: StateFlow<FolderItemOrder> =
        _folderItemOrder.asStateFlow()

    private val _chatPaneListFraction = MutableStateFlow(
        initial.chatPaneListFraction.coerceIn(0.20f, 0.50f),
    )
    override val chatPaneListFraction: StateFlow<Float> =
        _chatPaneListFraction.asStateFlow()

    private val _rightPaneWidthDp = MutableStateFlow(initial.rightPaneWidthDp.coerceIn(280f, 900f))
    override val rightPaneWidthDp: StateFlow<Float> = _rightPaneWidthDp.asStateFlow()

    private val _sidebarCollapsed = MutableStateFlow(initial.sidebarCollapsed)
    override val sidebarCollapsed: StateFlow<Boolean> = _sidebarCollapsed.asStateFlow()

    private val _activeRailTab = MutableStateFlow(
        railTabOrDefault(initial.activeRailTab),
    )
    override val activeRailTab: StateFlow<RailTab> =
        _activeRailTab.asStateFlow()

    private val _homePlace = MutableStateFlow(initial.homePlace)
    override val homePlace: StateFlow<String> = _homePlace.asStateFlow()
    override fun setHomePlace(encoded: String) {
        if (_homePlace.value == encoded) return
        _homePlace.value = encoded
        persistCurrent()
    }

    private val _hiddenCalendars = MutableStateFlow(initial.hiddenCalendars.toSet())
    override val hiddenCalendars: StateFlow<Set<String>> = _hiddenCalendars.asStateFlow()
    override fun setHiddenCalendars(ids: Set<String>) {
        if (_hiddenCalendars.value == ids) return
        _hiddenCalendars.value = ids
        persistCurrent()
    }

    private val _calendarOrder = MutableStateFlow(initial.calendarOrder)
    override val calendarOrder: StateFlow<List<String>> = _calendarOrder.asStateFlow()
    override fun setCalendarOrder(ids: List<String>) {
        if (_calendarOrder.value == ids) return
        _calendarOrder.value = ids
        persistCurrent()
    }

    private val _defaultCalendar = MutableStateFlow(initial.defaultCalendar)
    override val defaultCalendar: StateFlow<String> = _defaultCalendar.asStateFlow()
    override fun setDefaultCalendar(id: String) {
        if (_defaultCalendar.value == id) return
        _defaultCalendar.value = id
        persistCurrent()
    }

    private val _calendarWeekView = MutableStateFlow(initial.calendarWeekView)
    override val calendarWeekView: StateFlow<Boolean> = _calendarWeekView.asStateFlow()
    override fun setCalendarWeekView(on: Boolean) {
        if (_calendarWeekView.value == on) return
        _calendarWeekView.value = on
        persistCurrent()
    }

    private val _orreryDecide = MutableStateFlow(initial.orreryDecide)
    override val orreryDecide: StateFlow<io.nisfeb.talon.orrery.DecideSettings> = _orreryDecide.asStateFlow()
    override fun setOrreryDecide(d: io.nisfeb.talon.orrery.DecideSettings) {
        if (_orreryDecide.value == d) return
        _orreryDecide.value = d
        persistCurrent()
    }

    private val _orreryServerUrl = MutableStateFlow(initial.orreryServerUrl)
    override val orreryServerUrl: StateFlow<String> = _orreryServerUrl.asStateFlow()
    private val _orreryServerModel = MutableStateFlow(initial.orreryServerModel)
    override val orreryServerModel: StateFlow<String> = _orreryServerModel.asStateFlow()

    private val _homeFahrenheit = MutableStateFlow(initial.homeFahrenheit)
    override val homeFahrenheit: StateFlow<Boolean> = _homeFahrenheit.asStateFlow()
    override fun setHomeFahrenheit(on: Boolean) {
        if (_homeFahrenheit.value == on) return
        _homeFahrenheit.value = on
        persistCurrent()
    }

    private val _homeTwentyFourHour = MutableStateFlow(initial.homeTwentyFourHour)
        .also { io.nisfeb.talon.util.ClockStyle.twentyFourHour.value = it.value }
    override val homeTwentyFourHour: StateFlow<Boolean> = _homeTwentyFourHour.asStateFlow()
    override fun setHomeTwentyFourHour(on: Boolean) {
        if (_homeTwentyFourHour.value == on) return
        _homeTwentyFourHour.value = on
        io.nisfeb.talon.util.ClockStyle.twentyFourHour.value = on
        persistCurrent()
    }

    private val _homeLayout = MutableStateFlow(initial.homeLayout)
    override val homeLayout: StateFlow<String> = _homeLayout.asStateFlow()
    override fun setHomeLayout(encoded: String) {
        if (_homeLayout.value == encoded) return
        _homeLayout.value = encoded
        persistCurrent()
    }

    private val _smartSearchPreferred = MutableStateFlow(initial.smartSearchPreferred)
    override val smartSearchPreferred: StateFlow<Boolean> =
        _smartSearchPreferred.asStateFlow()

    private val _powerFeaturesEnabled = MutableStateFlow(initial.powerFeaturesEnabled)
    override val powerFeaturesEnabled: StateFlow<Boolean> =
        _powerFeaturesEnabled.asStateFlow()

    private val _swipeQuotes = MutableStateFlow(initial.swipeQuotes)
    override val swipeQuotes: StateFlow<Boolean> = _swipeQuotes.asStateFlow()

    private val _density = MutableStateFlow(
        runCatching { Density.valueOf(initial.density) }
            .getOrDefault(Density.Comfortable),
    )
    override val density: StateFlow<Density> = _density.asStateFlow()

    private val _fontScale = MutableStateFlow(normalizeFontScale(initial.fontScale))
    override val fontScale: StateFlow<Float> = _fontScale.asStateFlow()

    private val _favouritesSizeDp = MutableStateFlow(normalizeFavouritesSizeDp(initial.favouritesSizeDp))
    override val favouritesSizeDp: StateFlow<Float> = _favouritesSizeDp.asStateFlow()

    private val _telegramBotToken = MutableStateFlow(initial.telegramBotToken)
    override val telegramBotToken: StateFlow<String> = _telegramBotToken.asStateFlow()

    private val _animateStickers = MutableStateFlow(initial.animateStickers)
    override val animateStickers: StateFlow<Boolean> = _animateStickers.asStateFlow()

    private val _desktopMicDevice = MutableStateFlow(initial.desktopMicDevice.trim())
    override val desktopMicDevice: StateFlow<String> = _desktopMicDevice.asStateFlow()

    private val _railItemOrder = MutableStateFlow(
        sanitizeRailItemOrder(
            initial.railItemOrder.mapNotNull { railItemOrNull(it) },
        ),
    )
    override val railItemOrder: StateFlow<List<RailItem>> = _railItemOrder.asStateFlow()

    private val _barTabs = MutableStateFlow(initial.barTabs?.let(::barTabsOf))
    override val barTabs: StateFlow<Set<RailItem>?> = _barTabs.asStateFlow()

    // Read-only projection of the per-ship rail_item_prefs table.
    // Sparse — only rows the user has explicitly hidden. Eager so the
    // flow stays subscribed for the lifetime of [scope] and the first
    // composition collect doesn't pay a fresh DAO subscribe.
    override val railVisibility: StateFlow<Map<RailItem, Boolean>> =
        db.railItemPrefs().streamAll()
            .map(::railVisibilityFromRows)
            .stateIn(scope, SharingStarted.Eagerly, emptyMap())

    override fun setHideComposerButtons(hidden: Boolean) {
        if (_hideComposerButtons.value == hidden) return
        _hideComposerButtons.value = hidden
        persistCurrent()
    }

    override fun setChatBubbles(on: Boolean) {
        if (_chatBubbles.value == on) return
        _chatBubbles.value = on
        persistCurrent()
    }

    override fun setChatBackgroundImage(path: String) {
        if (_chatBackgroundImage.value == path) return
        _chatBackgroundImage.value = path
        persistCurrent()
    }

    override fun setReach(settings: ReachSettings) {
        if (_reach.value == settings) return
        _reach.value = settings
        persistCurrent()
    }

    override fun setRecentSearches(searches: List<String>) {
        if (_recentSearches.value == searches) return
        _recentSearches.value = searches
        persistCurrent()
    }

    override fun setAccentSettings(settings: AccentSettings) {
        if (_accentSettings.value == settings) return
        _accentSettings.value = settings
        persistCurrent()
    }

    override fun setGroupChannelOrder(order: GroupChannelOrder) {
        if (_groupChannelOrder.value == order) return
        _groupChannelOrder.value = order
        persistCurrent()
    }

    override fun setFolderItemOrder(order: FolderItemOrder) {
        if (_folderItemOrder.value == order) return
        _folderItemOrder.value = order
        persistCurrent()
    }

    override fun setChatPaneListFraction(value: Float) {
        val clamped = value.coerceIn(0.20f, 0.50f)
        if (_chatPaneListFraction.value == clamped) return
        _chatPaneListFraction.value = clamped
        persistCurrent()
    }

    override fun setRightPaneWidthDp(value: Float) {
        val clamped = value.coerceIn(280f, 900f)
        if (_rightPaneWidthDp.value == clamped) return
        _rightPaneWidthDp.value = clamped
        persistCurrent()
    }

    override fun setSidebarCollapsed(value: Boolean) {
        if (_sidebarCollapsed.value == value) return
        _sidebarCollapsed.value = value
        persistCurrent()
    }

    override fun setActiveRailTab(tab: RailTab) {
        if (_activeRailTab.value == tab) return
        _activeRailTab.value = tab
        persistCurrent()
    }

    override fun setSmartSearchPreferred(preferred: Boolean) {
        if (_smartSearchPreferred.value == preferred) return
        _smartSearchPreferred.value = preferred
        persistCurrent()
    }

    override fun setPowerFeaturesEnabled(enabled: Boolean) {
        if (_powerFeaturesEnabled.value == enabled) return
        _powerFeaturesEnabled.value = enabled
        persistCurrent()
    }

    override fun setSwipeQuotes(quotes: Boolean) {
        if (_swipeQuotes.value == quotes) return
        _swipeQuotes.value = quotes
        persistCurrent()
    }

    override fun setDensity(mode: Density) {
        if (_density.value == mode) return
        _density.value = mode
        persistCurrent()
    }

    override fun setFontScale(scale: Float) {
        val v = normalizeFontScale(scale)
        if (_fontScale.value == v) return
        _fontScale.value = v
        persistCurrent()
    }

    override fun setFavouritesSizeDp(dp: Float) {
        val v = normalizeFavouritesSizeDp(dp)
        if (_favouritesSizeDp.value == v) return
        _favouritesSizeDp.value = v
        persistCurrent()
    }

    override fun setTelegramBotToken(token: String) {
        val t = token.trim()
        if (_telegramBotToken.value == t) return
        _telegramBotToken.value = t
        persistCurrent()
    }

    override fun setAnimateStickers(animate: Boolean) {
        if (_animateStickers.value == animate) return
        _animateStickers.value = animate
        persistCurrent()
    }

    override fun setDesktopMicDevice(name: String) {
        val cleaned = name.trim()
        if (_desktopMicDevice.value == cleaned) return
        _desktopMicDevice.value = cleaned
        persistCurrent()
    }

    override fun setRailItemOrder(items: List<RailItem>) {
        val sanitized = sanitizeRailItemOrder(items)
        if (_railItemOrder.value == sanitized) return
        _railItemOrder.value = sanitized
        persistCurrent()
    }

    override fun setBarTabs(tabs: Set<RailItem>) {
        if (_barTabs.value == tabs) return
        _barTabs.value = tabs
        persistCurrent()
    }

    // The copy is taken and written as one: two at once on different
    // threads could write the older copy last.
    private fun persistCurrent() = kotlinx.atomicfu.locks.synchronized(writeLock) {
        val accent = _accentSettings.value
        persist(
            Persisted(
                hideComposerButtons = _hideComposerButtons.value,
                chatBubbles = _chatBubbles.value,
                chatBackgroundImage = _chatBackgroundImage.value,
                reach = _reach.value,
                recentSearches = _recentSearches.value,
                accentEnabled = accent.enabled,
                accentMode = accent.mode.name,
                accentCustomHex = accent.customHex,
                groupChannelOrder = _groupChannelOrder.value.name,
                folderItemOrder = _folderItemOrder.value.name,
                chatPaneListFraction = _chatPaneListFraction.value,
                rightPaneWidthDp = _rightPaneWidthDp.value,
                sidebarCollapsed = _sidebarCollapsed.value,
                activeRailTab = _activeRailTab.value.name,
                smartSearchPreferred = _smartSearchPreferred.value,
                homePlace = _homePlace.value,
                hiddenCalendars = _hiddenCalendars.value.toList(),
                calendarOrder = _calendarOrder.value,
                defaultCalendar = _defaultCalendar.value,
                calendarWeekView = _calendarWeekView.value,
                orreryDecide = _orreryDecide.value,
                orreryServerUrl = _orreryServerUrl.value,
                orreryServerModel = _orreryServerModel.value,
                homeFahrenheit = _homeFahrenheit.value,
                homeTwentyFourHour = _homeTwentyFourHour.value,
                homeLayout = _homeLayout.value,
                railItemOrder = _railItemOrder.value.map { it.name },
                barTabs = _barTabs.value?.map { it.name },
                powerFeaturesEnabled = _powerFeaturesEnabled.value,
                swipeQuotes = _swipeQuotes.value,
                density = _density.value.name,
                fontScale = _fontScale.value,
                favouritesSizeDp = _favouritesSizeDp.value,
                alwaysPatp = ShipNames.alwaysPatp.value,
                nonCometNames = AzimuthNames.enabled.value,
                customThemes = _themeSettings.value.toJson(),
                fonts = _fontSettings.value.toJson(),
                micNoiseSuppression = _micProcessing.value.noiseSuppression,
                micEchoCancellation = _micProcessing.value.echoCancellation,
                micAutoGainControl = _micProcessing.value.autoGainControl,
                keybinds = _keybinds.value,
                telegramBotToken = _telegramBotToken.value,
                animateStickers = _animateStickers.value,
                mcpServers = _mcpServers.value,
                mcpSyncMetadata = _mcpSyncMetadata.value,
                assistantAutoSaveMemory = _assistantAutoSaveMemory.value,
                voiceConfirmBeforeSend = _voiceConfirmBeforeSend.value,
                desktopMicDevice = _desktopMicDevice.value,
            ),
        )
    }

    private fun loadInitial(): Persisted {
        val text = runCatching { store.read() }.getOrNull() ?: return Persisted()
        val parsed = runCatching { JSON.decodeFromString<Persisted>(text) }
            .getOrElse {
                // The next change writes over it, so the unreadable one is kept beside it.
                runCatching { store.keepBad(text) }
                Persisted()
            }
        val (scrubbed, migrated) = io.nisfeb.talon.ai.migrateLegacyMcpSecrets(
            parsed.mcpServers,
            io.nisfeb.talon.ai.McpSecretStores.default,
        )
        if (!migrated) return parsed
        val cleaned = parsed.copy(mcpServers = scrubbed)
        persist(cleaned)
        return cleaned
    }

    private fun persist(value: Persisted) {
        runCatching { store.write(JSON.encodeToString(value)) }
    }

    private companion object {
        private val JSON = Json { ignoreUnknownKeys = true; prettyPrint = false }
    }
}
