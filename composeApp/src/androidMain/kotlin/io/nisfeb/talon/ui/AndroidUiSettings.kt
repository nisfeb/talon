package io.nisfeb.talon.ui

import android.content.Context
import io.nisfeb.talon.data.AppDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/**
 * Android implementation of [UiSettings] — SharedPreferences-backed.
 * Mirrors the production `class UiSettings(context)` in app/ that
 * this replaces post-Stage-F. Desktop counterpart is the JSON-file
 * [DesktopUiSettings] in desktopMain.
 *
 * [railVisibility] is sourced from the per-ship Room database
 * (`rail_item_prefs` table) rather than SharedPreferences so it can
 * sync via %settings. Mutation goes through
 * `SettingsSyncImpl.setRailItemVisibility`.
 *
 * Per-ship retargetting: unlike desktop (which builds a fresh
 * UiSettings per ship inside the composable's `key` block via
 * `createUiSettings`), Android holds a single process-wide
 * [AndroidUiSettings] in [TalonApplication]. Ship-switch rebuilds the
 * underlying [AppDatabase], so [rebindDb] retargets the
 * `railVisibility` flow to the new ship's `rail_item_prefs` table.
 * The other fields are SharedPreferences-backed and per-DEVICE — they
 * don't need retargetting. Keeping the instance stable means
 * subscribers outside the `key(loggedInShip)` subtree (e.g.
 * MainActivity reading accentSettings for the system theme) don't get
 * orphaned on switch.
 */
class AndroidUiSettings(
    context: Context,
    initialDb: AppDatabase,
    scope: CoroutineScope,
) : UiSettings {
    private val prefs = context.getSharedPreferences(HomePrefs.FILE, Context.MODE_PRIVATE)
    private val appContext = context.applicationContext

    /**
     * The home-screen widget reads these same preferences from another
     * process, and has no way of knowing they changed. Without this it
     * would go on showing the old place until its half-hourly update
     * came round, which looks like the setting not having taken.
     */
    private fun nudgeWidget() {
        runCatching { io.nisfeb.talon.widget.ClockWidgetProvider.nudge(appContext) }
    }

    init {
        ShipNames.alwaysPatp.value = prefs.getBoolean(KEY_ALWAYS_PATP, false)
        ShipNames.persist = { v ->
            prefs.edit().putBoolean(KEY_ALWAYS_PATP, v).apply()
        }
        AzimuthNames.enabled.value = prefs.getBoolean(KEY_NON_COMET_NAMES, false)
        AzimuthNames.persist = { v ->
            prefs.edit().putBoolean(KEY_NON_COMET_NAMES, v).apply()
        }
    }

    private val _hideComposerButtons = MutableStateFlow(
        prefs.getBoolean(KEY_HIDE_COMPOSER_BUTTONS, false),
    )
    override val hideComposerButtons: StateFlow<Boolean> =
        _hideComposerButtons.asStateFlow()

    private val _chatBubbles = MutableStateFlow(prefs.getBoolean(KEY_CHAT_BUBBLES, true))
    override val chatBubbles: StateFlow<Boolean> = _chatBubbles.asStateFlow()

    private val _chatBackgroundImage = MutableStateFlow(prefs.getString(KEY_CHAT_BACKGROUND_IMAGE, "") ?: "")
    override val chatBackgroundImage: StateFlow<String> = _chatBackgroundImage.asStateFlow()

    private val _reach = MutableStateFlow(reachFromJson(prefs.getString(KEY_REACH, null)) ?: ReachSettings())
    override val reach: StateFlow<ReachSettings> = _reach.asStateFlow()

    // One search a line: the search field is a single line, so a line
    // break is never in one.
    private val _recentSearches = MutableStateFlow(
        prefs.getString(KEY_RECENT_SEARCHES, "").orEmpty().split('\n').filter { it.isNotBlank() },
    )
    override val recentSearches: StateFlow<List<String>> = _recentSearches.asStateFlow()

    private val _accentSettings = MutableStateFlow(loadAccent())
    override val accentSettings: StateFlow<AccentSettings> =
        _accentSettings.asStateFlow()
    private val _themeSettings = MutableStateFlow(
        io.nisfeb.talon.ui.theme.ThemeSettings.fromJson(prefs.getString(KEY_THEMES, null))
            ?: io.nisfeb.talon.ui.theme.ThemeSettings(),
    )
    override val themeSettings: StateFlow<io.nisfeb.talon.ui.theme.ThemeSettings> =
        _themeSettings.asStateFlow()
    override fun setThemeSettings(settings: io.nisfeb.talon.ui.theme.ThemeSettings) {
        if (_themeSettings.value == settings) return
        prefs.edit().putString(KEY_THEMES, settings.toJson()).apply()
        _themeSettings.value = settings
    }
    private val _fontSettings = MutableStateFlow(FontSettings.fromJson(prefs.getString(KEY_FONTS, null)) ?: FontSettings())
    override val fontSettings: StateFlow<FontSettings> = _fontSettings.asStateFlow()
    override fun setFontSettings(settings: FontSettings) {
        if (_fontSettings.value == settings) return
        prefs.edit().putString(KEY_FONTS, settings.toJson()).apply()
        _fontSettings.value = settings
    }
    private val _micProcessing = MutableStateFlow(
        io.nisfeb.talon.call.MicProcessing(
            noiseSuppression = prefs.getBoolean(KEY_MIC_NS, true),
            echoCancellation = prefs.getBoolean(KEY_MIC_AEC, true),
            autoGainControl = prefs.getBoolean(KEY_MIC_AGC, true),
        ),
    )
    override val micProcessing: StateFlow<io.nisfeb.talon.call.MicProcessing> = _micProcessing.asStateFlow()
    override fun setMicProcessing(value: io.nisfeb.talon.call.MicProcessing) {
        if (_micProcessing.value == value) return
        prefs.edit()
            .putBoolean(KEY_MIC_NS, value.noiseSuppression)
            .putBoolean(KEY_MIC_AEC, value.echoCancellation)
            .putBoolean(KEY_MIC_AGC, value.autoGainControl)
            .apply()
        _micProcessing.value = value
    }
    private val mcpSecretStore: io.nisfeb.talon.ai.McpSecretStore =
        io.nisfeb.talon.ai.AndroidMcpSecretStore(context.applicationContext)
            .also { io.nisfeb.talon.ai.McpSecretStores.install(it) }
    private val _mcpServers = MutableStateFlow(loadMcpServers())
    override val mcpServers: StateFlow<List<io.nisfeb.talon.ai.McpServerConfig>> = _mcpServers.asStateFlow()
    override fun setMcpServers(servers: List<io.nisfeb.talon.ai.McpServerConfig>) {
        val (scrubbed, _) = io.nisfeb.talon.ai.migrateLegacyMcpSecrets(servers, mcpSecretStore)
        if (_mcpServers.value == scrubbed) return
        val encoded = runCatching { MCP_JSON.encodeToString(scrubbed) }.getOrNull() ?: return
        prefs.edit().putString(KEY_MCP_SERVERS, encoded).apply()
        _mcpServers.value = scrubbed
    }
    private val _mcpSyncMetadata = MutableStateFlow(loadMcpSyncMetadata())
    override val mcpSyncMetadata: StateFlow<io.nisfeb.talon.ai.McpSyncMetadata> = _mcpSyncMetadata.asStateFlow()
    override fun setMcpSyncMetadata(metadata: io.nisfeb.talon.ai.McpSyncMetadata) {
        if (_mcpSyncMetadata.value == metadata) return
        val encoded = runCatching { MCP_JSON.encodeToString(metadata) }.getOrNull() ?: return
        prefs.edit().putString(KEY_MCP_SYNC_METADATA, encoded).apply()
        _mcpSyncMetadata.value = metadata
    }
    override fun setMcpServersAndSyncMetadata(
        servers: List<io.nisfeb.talon.ai.McpServerConfig>,
        metadata: io.nisfeb.talon.ai.McpSyncMetadata,
    ) {
        val (scrubbed, _) = io.nisfeb.talon.ai.migrateLegacyMcpSecrets(servers, mcpSecretStore)
        val metaChanged = _mcpSyncMetadata.value != metadata
        val serversChanged = _mcpServers.value != scrubbed
        if (!metaChanged && !serversChanged) return
        val encodedServers = runCatching { MCP_JSON.encodeToString(scrubbed) }.getOrNull() ?: return
        val encodedMeta = runCatching { MCP_JSON.encodeToString(metadata) }.getOrNull() ?: return
        prefs.edit()
            .putString(KEY_MCP_SERVERS, encodedServers)
            .putString(KEY_MCP_SYNC_METADATA, encodedMeta)
            .apply()
        _mcpSyncMetadata.value = metadata
        _mcpServers.value = scrubbed
    }
    private fun loadMcpSyncMetadata(): io.nisfeb.talon.ai.McpSyncMetadata {
        val raw = prefs.getString(KEY_MCP_SYNC_METADATA, null) ?: return io.nisfeb.talon.ai.McpSyncMetadata.Empty
        return runCatching { MCP_JSON.decodeFromString<io.nisfeb.talon.ai.McpSyncMetadata>(raw) }
            .getOrDefault(io.nisfeb.talon.ai.McpSyncMetadata.Empty)
    }
    private fun loadMcpServers(): List<io.nisfeb.talon.ai.McpServerConfig> {
        val raw = prefs.getString(KEY_MCP_SERVERS, null) ?: return emptyList()
        val parsed = runCatching { MCP_JSON.decodeFromString<List<io.nisfeb.talon.ai.McpServerConfig>>(raw) }
            .getOrDefault(emptyList())
        val (scrubbed, migrated) = io.nisfeb.talon.ai.migrateLegacyMcpSecrets(parsed, mcpSecretStore)
        if (migrated) {
            runCatching { MCP_JSON.encodeToString(scrubbed) }.getOrNull()?.let { encoded ->
                prefs.edit().putString(KEY_MCP_SERVERS, encoded).apply()
            }
        }
        return scrubbed
    }
    private val _assistantAutoSaveMemory = MutableStateFlow(prefs.getBoolean(KEY_ASSISTANT_AUTO_SAVE_MEMORY, true))
    override val assistantAutoSaveMemory: StateFlow<Boolean> = _assistantAutoSaveMemory.asStateFlow()
    override fun setAssistantAutoSaveMemory(on: Boolean) {
        if (_assistantAutoSaveMemory.value == on) return
        prefs.edit().putBoolean(KEY_ASSISTANT_AUTO_SAVE_MEMORY, on).apply()
        _assistantAutoSaveMemory.value = on
    }
    private val _voiceConfirmBeforeSend = MutableStateFlow(prefs.getBoolean(KEY_VOICE_CONFIRM_BEFORE_SEND, false))
    override val voiceConfirmBeforeSend: StateFlow<Boolean> = _voiceConfirmBeforeSend.asStateFlow()
    override fun setVoiceConfirmBeforeSend(on: Boolean) {
        if (_voiceConfirmBeforeSend.value == on) return
        prefs.edit().putBoolean(KEY_VOICE_CONFIRM_BEFORE_SEND, on).apply()
        _voiceConfirmBeforeSend.value = on
    }

    private val _groupChannelOrder = MutableStateFlow(loadGroupOrder())
    override val groupChannelOrder: StateFlow<GroupChannelOrder> =
        _groupChannelOrder.asStateFlow()

    private val _folderItemOrder = MutableStateFlow(loadFolderItemOrder())
    override val folderItemOrder: StateFlow<FolderItemOrder> =
        _folderItemOrder.asStateFlow()

    private val _chatPaneListFraction = MutableStateFlow(
        prefs.getFloat(KEY_CHAT_PANE_LIST_FRACTION, 0.30f).coerceIn(0.20f, 0.50f),
    )
    override val chatPaneListFraction: StateFlow<Float> =
        _chatPaneListFraction.asStateFlow()

    private val _rightPaneWidthDp = MutableStateFlow(
        prefs.getFloat(KEY_RIGHT_PANE_WIDTH_DP, 360f).coerceIn(280f, 900f),
    )
    override val rightPaneWidthDp: StateFlow<Float> = _rightPaneWidthDp.asStateFlow()

    private val _activeRailTab = MutableStateFlow(
        railTabOrDefault(prefs.getString(KEY_ACTIVE_RAIL_TAB, null)),
    )
    override val activeRailTab: StateFlow<RailTab> =
        _activeRailTab.asStateFlow()

    private val _homePlace = MutableStateFlow(prefs.getString(KEY_HOME_PLACE, "") ?: "")
    override val homePlace: StateFlow<String> = _homePlace.asStateFlow()
    private val _hiddenCalendars = MutableStateFlow<Set<String>>(prefs.getStringSet(KEY_HIDDEN_CALENDARS, emptySet()).orEmpty().toSet())
    override val hiddenCalendars: StateFlow<Set<String>> = _hiddenCalendars.asStateFlow()
    override fun setHiddenCalendars(ids: Set<String>) {
        if (_hiddenCalendars.value == ids) return
        prefs.edit().putStringSet(KEY_HIDDEN_CALENDARS, ids).apply()
        _hiddenCalendars.value = ids
    }

    private val _calendarWeekView = MutableStateFlow(prefs.getBoolean(KEY_CALENDAR_WEEK_VIEW, false))
    override val calendarWeekView: StateFlow<Boolean> = _calendarWeekView.asStateFlow()
    override fun setCalendarWeekView(on: Boolean) {
        if (_calendarWeekView.value == on) return
        prefs.edit().putBoolean(KEY_CALENDAR_WEEK_VIEW, on).apply()
        _calendarWeekView.value = on
    }

    private val _orreryDecide = MutableStateFlow(
        prefs.getString(KEY_ORRERY_DECIDE, null)
            ?.let { runCatching { kotlinx.serialization.json.Json { ignoreUnknownKeys = true }.decodeFromString(io.nisfeb.talon.orrery.DecideSettings.serializer(), it) }.getOrNull() }
            ?: io.nisfeb.talon.orrery.DecideSettings(),
    )
    override val orreryDecide: StateFlow<io.nisfeb.talon.orrery.DecideSettings> = _orreryDecide.asStateFlow()
    override fun setOrreryDecide(d: io.nisfeb.talon.orrery.DecideSettings) {
        if (_orreryDecide.value == d) return
        prefs.edit().putString(KEY_ORRERY_DECIDE, kotlinx.serialization.json.Json.encodeToString(io.nisfeb.talon.orrery.DecideSettings.serializer(), d)).apply()
        _orreryDecide.value = d
    }

    override val orreryServerUrl: StateFlow<String> = MutableStateFlow(prefs.getString(KEY_ORRERY_SERVER_URL, "") ?: "")
    override val orreryServerModel: StateFlow<String> = MutableStateFlow(prefs.getString(KEY_ORRERY_SERVER_MODEL, "") ?: "")

    // One id a line: an id is a slug, and holds no line break.
    private val _calendarOrder = MutableStateFlow(prefs.getString(KEY_CALENDAR_ORDER, "").orEmpty().split('\n').filter { it.isNotEmpty() })
    override val calendarOrder: StateFlow<List<String>> = _calendarOrder.asStateFlow()
    override fun setCalendarOrder(ids: List<String>) {
        if (_calendarOrder.value == ids) return
        prefs.edit().putString(KEY_CALENDAR_ORDER, ids.joinToString("\n")).apply()
        _calendarOrder.value = ids
    }

    private val _defaultCalendar = MutableStateFlow(prefs.getString(KEY_DEFAULT_CALENDAR, "") ?: "")
    override val defaultCalendar: StateFlow<String> = _defaultCalendar.asStateFlow()
    override fun setDefaultCalendar(id: String) {
        if (_defaultCalendar.value == id) return
        prefs.edit().putString(KEY_DEFAULT_CALENDAR, id).apply()
        _defaultCalendar.value = id
    }

    override fun setHomePlace(encoded: String) {
        if (_homePlace.value == encoded) return
        _homePlace.value = encoded
        prefs.edit().putString(KEY_HOME_PLACE, encoded).apply()
        nudgeWidget()
    }

    private val _homeFahrenheit = MutableStateFlow(prefs.getBoolean(KEY_HOME_FAHRENHEIT, true))
    override val homeFahrenheit: StateFlow<Boolean> = _homeFahrenheit.asStateFlow()
    override fun setHomeFahrenheit(on: Boolean) {
        if (_homeFahrenheit.value == on) return
        _homeFahrenheit.value = on
        prefs.edit().putBoolean(KEY_HOME_FAHRENHEIT, on).apply()
        nudgeWidget()
    }

    private val _homeLayout = MutableStateFlow(prefs.getString(KEY_HOME_LAYOUT, "") ?: "")
    override val homeLayout: StateFlow<String> = _homeLayout.asStateFlow()
    override fun setHomeLayout(encoded: String) {
        if (_homeLayout.value == encoded) return
        _homeLayout.value = encoded
        prefs.edit().putString(KEY_HOME_LAYOUT, encoded).apply()
    }

    private val _homeTwentyFourHour = MutableStateFlow(prefs.getBoolean(KEY_HOME_24H, false))
        .also { io.nisfeb.talon.util.ClockStyle.twentyFourHour.value = it.value }
    override val homeTwentyFourHour: StateFlow<Boolean> = _homeTwentyFourHour.asStateFlow()
    override fun setHomeTwentyFourHour(on: Boolean) {
        if (_homeTwentyFourHour.value == on) return
        _homeTwentyFourHour.value = on
        io.nisfeb.talon.util.ClockStyle.twentyFourHour.value = on
        prefs.edit().putBoolean(KEY_HOME_24H, on).apply()
        nudgeWidget()
    }

    private val _smartSearchPreferred = MutableStateFlow(
        prefs.getBoolean(KEY_SMART_SEARCH_PREFERRED, false),
    )
    override val smartSearchPreferred: StateFlow<Boolean> =
        _smartSearchPreferred.asStateFlow()

    private val _powerFeaturesEnabled = MutableStateFlow(
        prefs.getBoolean(KEY_POWER_FEATURES, false),
    )
    override val powerFeaturesEnabled: StateFlow<Boolean> =
        _powerFeaturesEnabled.asStateFlow()

    private val _swipeQuotes = MutableStateFlow(prefs.getBoolean(KEY_SWIPE_QUOTES, true))
    override val swipeQuotes: StateFlow<Boolean> = _swipeQuotes.asStateFlow()

    private val _density = MutableStateFlow(loadDensity())
    override val density: StateFlow<Density> = _density.asStateFlow()

    private val _railItemOrder = MutableStateFlow(
        sanitizeRailItemOrder(loadRailItemOrder(prefs)),
    )
    override val railItemOrder: StateFlow<List<RailItem>> = _railItemOrder.asStateFlow()

    private val _barTabs = MutableStateFlow(
        prefs.getString(KEY_BAR_TABS, null)?.let { saved -> barTabsOf(saved.split(",").filter { it.isNotBlank() }) },
    )
    override val barTabs: StateFlow<Set<RailItem>?> = _barTabs.asStateFlow()

    // Store the optional BYO Telegram Bot Token in Android Keystore-backed
    // EncryptedSharedPreferences (never plaintext prefs), matching AndroidAiSettings.
    private val secretPrefs: android.content.SharedPreferences? = runCatching {
        val masterKey = androidx.security.crypto.MasterKey.Builder(context)
            .setKeyScheme(androidx.security.crypto.MasterKey.KeyScheme.AES256_GCM)
            .build()
        androidx.security.crypto.EncryptedSharedPreferences.create(
            context,
            "talon_sticker_secrets",
            masterKey,
            androidx.security.crypto.EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            androidx.security.crypto.EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }.getOrNull()

    private val _telegramBotToken = MutableStateFlow(
        run {
            val fromEncrypted = secretPrefs?.getString(KEY_TELEGRAM_BOT_TOKEN, null)
            if (!fromEncrypted.isNullOrBlank()) {
                fromEncrypted
            } else {
                // One-time migration off plaintext prefs if an earlier dev build wrote it there.
                val legacy = prefs.getString(KEY_TELEGRAM_BOT_TOKEN, "") ?: ""
                if (legacy.isNotBlank()) {
                    secretPrefs?.edit()?.putString(KEY_TELEGRAM_BOT_TOKEN, legacy)?.apply()
                    prefs.edit().remove(KEY_TELEGRAM_BOT_TOKEN).apply()
                }
                legacy
            }
        },
    )
    override val telegramBotToken: StateFlow<String> = _telegramBotToken.asStateFlow()
    override fun setTelegramBotToken(token: String) {
        val t = token.trim()
        if (_telegramBotToken.value == t) return
        if (t.isEmpty()) {
            secretPrefs?.edit()?.remove(KEY_TELEGRAM_BOT_TOKEN)?.apply()
            prefs.edit().remove(KEY_TELEGRAM_BOT_TOKEN).apply()
        } else {
            secretPrefs?.edit()?.putString(KEY_TELEGRAM_BOT_TOKEN, t)?.apply()
        }
        _telegramBotToken.value = t
    }

    private val _animateStickers = MutableStateFlow(prefs.getBoolean(KEY_ANIMATE_STICKERS, true))
    override val animateStickers: StateFlow<Boolean> = _animateStickers.asStateFlow()
    override fun setAnimateStickers(animate: Boolean) {
        if (_animateStickers.value == animate) return
        prefs.edit().putBoolean(KEY_ANIMATE_STICKERS, animate).apply()
        _animateStickers.value = animate
    }

    // Tracks the active ship's [AppDatabase]. Updated by [rebindDb]
    // from TalonApplication.buildShipScoped on every ship switch so
    // [railVisibility] re-subscribes to the new ship's table.
    private val dbFlow = MutableStateFlow(initialDb)

    /**
     * Retarget [railVisibility] at [db]. Called by
     * `TalonApplication.buildShipScoped` after a ship switch rebuilds
     * the per-ship [AppDatabase]. Cheap — `flatMapLatest` cancels the
     * old DAO subscription and starts the new one on the same scope.
     */
    fun rebindDb(db: AppDatabase) {
        dbFlow.value = db
    }

    // Read-only projection of the per-ship rail_item_prefs table.
    // Sparse — only rows the user has explicitly hidden. Eager so the
    // flow stays subscribed for the lifetime of [scope] and the first
    // composition collect doesn't pay a fresh DAO subscribe.
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    override val railVisibility: StateFlow<Map<RailItem, Boolean>> =
        dbFlow
            .flatMapLatest { db -> db.railItemPrefs().streamAll() }
            .map(::railVisibilityFromRows)
            .stateIn(scope, SharingStarted.Eagerly, emptyMap())

    override fun setHideComposerButtons(hidden: Boolean) {
        if (_hideComposerButtons.value == hidden) return
        prefs.edit().putBoolean(KEY_HIDE_COMPOSER_BUTTONS, hidden).apply()
        _hideComposerButtons.value = hidden
    }

    override fun setChatBubbles(on: Boolean) {
        if (_chatBubbles.value == on) return
        prefs.edit().putBoolean(KEY_CHAT_BUBBLES, on).apply()
        _chatBubbles.value = on
    }

    override fun setChatBackgroundImage(path: String) {
        if (_chatBackgroundImage.value == path) return
        prefs.edit().putString(KEY_CHAT_BACKGROUND_IMAGE, path).apply()
        _chatBackgroundImage.value = path
    }

    override fun setReach(settings: ReachSettings) {
        if (_reach.value == settings) return
        prefs.edit().putString(KEY_REACH, settings.toJson()).apply()
        _reach.value = settings
    }

    override fun setRecentSearches(searches: List<String>) {
        if (_recentSearches.value == searches) return
        prefs.edit().putString(KEY_RECENT_SEARCHES, searches.joinToString("\n")).apply()
        _recentSearches.value = searches
    }

    override fun setAccentSettings(settings: AccentSettings) {
        if (_accentSettings.value == settings) return
        prefs.edit().apply {
            // SharedPreferences has no nullable Boolean — we encode it
            // as Int: -1 for null (never opted in), 0 for false, 1 for
            // true. Matches the contract on AccentSettings.enabled.
            putInt(
                KEY_ACCENT_ENABLED,
                when (settings.enabled) {
                    null -> -1
                    false -> 0
                    true -> 1
                },
            )
            putString(KEY_ACCENT_MODE, settings.mode.name)
            if (settings.customHex == null) remove(KEY_ACCENT_HEX)
            else putString(KEY_ACCENT_HEX, settings.customHex)
        }.apply()
        _accentSettings.value = settings
    }

    override fun setGroupChannelOrder(order: GroupChannelOrder) {
        if (_groupChannelOrder.value == order) return
        prefs.edit().putString(KEY_GROUP_CHANNEL_ORDER, order.name).apply()
        _groupChannelOrder.value = order
    }

    override fun setFolderItemOrder(order: FolderItemOrder) {
        if (_folderItemOrder.value == order) return
        prefs.edit().putString(KEY_FOLDER_ITEM_ORDER, order.name).apply()
        _folderItemOrder.value = order
    }

    override fun setChatPaneListFraction(value: Float) {
        val clamped = value.coerceIn(0.20f, 0.50f)
        if (_chatPaneListFraction.value == clamped) return
        prefs.edit().putFloat(KEY_CHAT_PANE_LIST_FRACTION, clamped).apply()
        _chatPaneListFraction.value = clamped
    }

    override fun setRightPaneWidthDp(value: Float) {
        val clamped = value.coerceIn(280f, 900f)
        if (_rightPaneWidthDp.value == clamped) return
        prefs.edit().putFloat(KEY_RIGHT_PANE_WIDTH_DP, clamped).apply()
        _rightPaneWidthDp.value = clamped
    }

    override fun setActiveRailTab(tab: RailTab) {
        if (_activeRailTab.value == tab) return
        prefs.edit().putString(KEY_ACTIVE_RAIL_TAB, tab.name).apply()
        _activeRailTab.value = tab
    }

    override fun setPowerFeaturesEnabled(enabled: Boolean) {
        if (_powerFeaturesEnabled.value == enabled) return
        prefs.edit().putBoolean(KEY_POWER_FEATURES, enabled).apply()
        _powerFeaturesEnabled.value = enabled
    }

    override fun setSwipeQuotes(quotes: Boolean) {
        if (_swipeQuotes.value == quotes) return
        prefs.edit().putBoolean(KEY_SWIPE_QUOTES, quotes).apply()
        _swipeQuotes.value = quotes
    }

    override fun setDensity(mode: Density) {
        if (_density.value == mode) return
        prefs.edit().putString(KEY_DENSITY, mode.name).apply()
        _density.value = mode
    }

    private val _fontScale = MutableStateFlow(
        normalizeFontScale(prefs.getFloat(KEY_FONT_SCALE, 1.0f)),
    )
    override val fontScale: StateFlow<Float> = _fontScale.asStateFlow()
    override fun setFontScale(scale: Float) {
        val v = normalizeFontScale(scale)
        if (_fontScale.value == v) return
        prefs.edit().putFloat(KEY_FONT_SCALE, v).apply()
        _fontScale.value = v
    }

    private val _favouritesSizeDp = MutableStateFlow(
        normalizeFavouritesSizeDp(prefs.getFloat(KEY_FAVOURITES_SIZE_DP, FAVOURITES_SIZE_DEFAULT_DP)),
    )
    override val favouritesSizeDp: StateFlow<Float> = _favouritesSizeDp.asStateFlow()
    override fun setFavouritesSizeDp(dp: Float) {
        val v = normalizeFavouritesSizeDp(dp)
        if (_favouritesSizeDp.value == v) return
        prefs.edit().putFloat(KEY_FAVOURITES_SIZE_DP, v).apply()
        _favouritesSizeDp.value = v
    }

    private fun loadDensity(): Density {
        val raw = prefs.getString(KEY_DENSITY, null) ?: return Density.Comfortable
        return runCatching { Density.valueOf(raw) }.getOrDefault(Density.Comfortable)
    }

    override fun setSmartSearchPreferred(preferred: Boolean) {
        if (_smartSearchPreferred.value == preferred) return
        prefs.edit().putBoolean(KEY_SMART_SEARCH_PREFERRED, preferred).apply()
        _smartSearchPreferred.value = preferred
    }

    override fun setRailItemOrder(items: List<RailItem>) {
        val sanitized = sanitizeRailItemOrder(items)
        if (_railItemOrder.value == sanitized) return
        prefs.edit()
            .putString(KEY_RAIL_ITEM_ORDER, sanitized.joinToString(",") { it.name })
            .apply()
        _railItemOrder.value = sanitized
    }

    override fun setBarTabs(tabs: Set<RailItem>) {
        if (_barTabs.value == tabs) return
        prefs.edit().putString(KEY_BAR_TABS, tabs.joinToString(",") { it.name }).apply()
        _barTabs.value = tabs
    }

    private fun loadGroupOrder(): GroupChannelOrder {
        val name = prefs.getString(KEY_GROUP_CHANNEL_ORDER, null) ?: return GroupChannelOrder.Recent
        return runCatching { GroupChannelOrder.valueOf(name) }
            .getOrDefault(GroupChannelOrder.Recent)
    }

    private fun loadFolderItemOrder(): FolderItemOrder {
        val name = prefs.getString(KEY_FOLDER_ITEM_ORDER, null) ?: return FolderItemOrder.Manual
        return runCatching { FolderItemOrder.valueOf(name) }
            .getOrDefault(FolderItemOrder.Manual)
    }

    private fun loadRailItemOrder(prefs: android.content.SharedPreferences): List<RailItem> {
        val raw = prefs.getString(KEY_RAIL_ITEM_ORDER, null) ?: return RailItem.entries
        return raw.split(",").mapNotNull { railItemOrNull(it.trim()) }
    }

    private fun loadAccent(): AccentSettings {
        val rawEnabled = prefs.getInt(KEY_ACCENT_ENABLED, -1)
        val enabled = when (rawEnabled) {
            0 -> false
            1 -> true
            else -> null
        }
        val mode = runCatching {
            AccentMode.valueOf(prefs.getString(KEY_ACCENT_MODE, null) ?: AccentMode.Profile.name)
        }.getOrDefault(AccentMode.Profile)
        return AccentSettings(
            enabled = enabled,
            mode = mode,
            customHex = prefs.getString(KEY_ACCENT_HEX, null),
        )
    }

    private companion object {
        private const val KEY_HIDE_COMPOSER_BUTTONS = "hide_composer_buttons"
        private const val KEY_CHAT_BUBBLES = "chat_bubbles"
        private const val KEY_CHAT_BACKGROUND_IMAGE = "chat_background_image"
        private const val KEY_RECENT_SEARCHES = "recent_searches"
        private const val KEY_HOME_PLACE = HomePrefs.PLACE
        private const val KEY_HIDDEN_CALENDARS = "hidden_calendars"
        private const val KEY_DEFAULT_CALENDAR = "default_calendar"
        private const val KEY_CALENDAR_ORDER = "calendar_order"
        private const val KEY_CALENDAR_WEEK_VIEW = "calendar_week_view"
        private const val KEY_ORRERY_DECIDE = "orrery_decide"
        private const val KEY_ORRERY_SERVER_URL = "orrery_server_url"
        private const val KEY_ORRERY_SERVER_MODEL = "orrery_server_model"
        private const val KEY_HOME_FAHRENHEIT = HomePrefs.FAHRENHEIT
        private const val KEY_HOME_24H = HomePrefs.TWENTY_FOUR_HOUR
        private const val KEY_HOME_LAYOUT = "home_layout"
        private const val KEY_ACCENT_ENABLED = "accent_enabled"
        private const val KEY_ACCENT_MODE = "accent_mode"
        private const val KEY_ACCENT_HEX = "accent_hex"
        private const val KEY_THEMES = "custom_themes"
        private const val KEY_REACH = "reach"
        private const val KEY_FONTS = "fonts"
private const val KEY_MIC_NS = "mic_noise_suppression"
private const val KEY_MIC_AEC = "mic_echo_cancellation"
private const val KEY_MIC_AGC = "mic_auto_gain"
        private const val KEY_GROUP_CHANNEL_ORDER = "group_channel_order"
        private const val KEY_FOLDER_ITEM_ORDER = "folder_item_order"
        private const val KEY_CHAT_PANE_LIST_FRACTION = "chat_pane_list_fraction"
        private const val KEY_RIGHT_PANE_WIDTH_DP = "right_pane_width_dp"
        private const val KEY_ACTIVE_RAIL_TAB = "active_rail_tab"
        private const val KEY_SMART_SEARCH_PREFERRED = "smart_search_preferred"
        private const val KEY_POWER_FEATURES = "power_features_enabled"
        private const val KEY_SWIPE_QUOTES = "swipe_quotes"
        private const val KEY_DENSITY = "density"
        private const val KEY_FONT_SCALE = "font_scale"
        private const val KEY_FAVOURITES_SIZE_DP = "favourites_size_dp"
        private const val KEY_RAIL_ITEM_ORDER = "rail_item_order"
        private const val KEY_BAR_TABS = "bar_tabs"
        private const val KEY_NON_COMET_NAMES = "non_comet_names"
private const val KEY_ALWAYS_PATP = "always_patp"
        private const val KEY_TELEGRAM_BOT_TOKEN = "telegram_bot_token"
        private const val KEY_ANIMATE_STICKERS = "animate_stickers"
        private const val KEY_MCP_SERVERS = "mcp_servers"
        private const val KEY_MCP_SYNC_METADATA = "mcp_sync_metadata"
        private const val KEY_ASSISTANT_AUTO_SAVE_MEMORY = "assistant_auto_save_memory"
        private const val KEY_VOICE_CONFIRM_BEFORE_SEND = "voice_confirm_before_send"
        private val MCP_JSON = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
    }
}

/**
 * The names the home-page settings are stored under.
 *
 * Shared rather than repeated, because the home-screen widget is a
 * second reader of the same preferences and it reads them from a
 * different process. A widget with its own spelling of the file name
 * finds nothing and says so by showing no location at all, for ever,
 * with nothing to suggest why.
 */
internal object HomePrefs {
    const val FILE = "talon.ui"
    const val PLACE = "home_place"
    const val FAHRENHEIT = "home_fahrenheit"
    const val TWENTY_FOUR_HOUR = "home_24h"
}
