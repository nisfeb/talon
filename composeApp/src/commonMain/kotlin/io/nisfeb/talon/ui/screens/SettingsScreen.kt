package io.nisfeb.talon.ui.screens
import io.nisfeb.talon.ui.onThisClock
import androidx.compose.ui.graphics.compositeOver
import io.nisfeb.talon.ui.theme.LINK_BLUE
import io.nisfeb.talon.ui.theme.linkColor
import io.nisfeb.talon.util.nowMs

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import io.nisfeb.talon.ui.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import io.nisfeb.talon.ui.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.VerticalDivider
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.material3.OutlinedTextField
import io.nisfeb.talon.ui.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.AlertDialog
import io.nisfeb.talon.ui.TextButton
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import okio.Path.Companion.toPath
import androidx.compose.ui.graphics.luminance
import androidx.compose.foundation.horizontalScroll
import io.nisfeb.talon.ui.theme.hex
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import io.nisfeb.talon.ui.DestructiveTextButton
import androidx.compose.material3.FilterChip
import io.nisfeb.talon.ai.AgentPrompt
import io.nisfeb.talon.ai.AiSettings
import io.nisfeb.talon.ai.AiSettingsRepository
import io.nisfeb.talon.ai.LoopPrompt
import io.nisfeb.talon.ui.UiSettings
import io.nisfeb.talon.ui.isAssistantSupported
import io.nisfeb.talon.ui.isBackgroundCallRingSupported
import io.nisfeb.talon.ui.isCallsSupported
import io.nisfeb.talon.ui.isDesktopMicPickerSupported
import io.nisfeb.talon.ui.isLoopsSupported
import io.nisfeb.talon.ui.isQuickDictationSupported
import io.nisfeb.talon.ui.theme.ThemePreference
import io.nisfeb.talon.ui.icons.TalonIcons
import io.nisfeb.talon.ai.loopsCanRun
import io.nisfeb.talon.ai.orreryOn

@Composable
fun SettingsScreen(
    aiSettings: AiSettingsRepository,
    /** Sets every group's notification level at once; returns how many. Null hides the control. */
    onSetAllGroupsNotify: (suspend (level: String) -> Int)? = null,
    themePreference: ThemePreference,
    uiSettings: UiSettings,
    /** The orrery pipe, for its section under AI; null where no ship is known. */
    orrery: io.nisfeb.talon.orrery.OrreryRepo? = null,
    /** Armillary on the ship, for its provider card under AI; null where no ship is known. */
    armillary: io.nisfeb.talon.armillary.ArmillaryRepo? = null,
    /** Reins on the ship, for switching chat AI to `%reins` harnesses when installed. */
    reins: io.nisfeb.talon.reins.ReinsAiRepo? = null,
    /** The ship's Auspex mail, which About's Report a bug sends through; null where no ship is known. */
    mailRepo: io.nisfeb.talon.mail.MailRepo? = null,
    /** Authenticated ship HTTP client & base URL, used by Settings → AI → MCP Servers to test "This node (/mcp)". */
    shipHttp: io.ktor.client.HttpClient? = null,
    shipBaseUrl: String? = null,
    /** Process-wide update state so About can check for updates and install even after the banner was dismissed. */
    updateState: io.nisfeb.talon.update.UpdateState? = null,
    /** Whether the user is logged into 2+ ships. Drives the
     *  accent-color section's auto-default — multi-ship users land
     *  with the toggle on so they don't lose the per-ship pip / send
     *  tint they're used to. */
    multiShip: Boolean = false,
    /** Active ship's contact color (already parsed). Surfaced in the
     *  Accent panel as a preview swatch for the Profile mode. Null
     *  when the user hasn't set a color on their own contact. */
    profileAccentPreview: androidx.compose.ui.graphics.Color? = null,
    /** Process-wide notification health diagnostics. Optional —
     *  call sites that pre-date the panel pass null and the section
     *  doesn't render. */
    notificationHealth: io.nisfeb.talon.notify.NotificationHealth? = null,
    /** OS-level signals the panel surfaces alongside the relay /
     *  SSE diagnostics. Defaults to NoopSystemNotificationProbe so
     *  desktop / tests get a "n/a" rendering rather than missing
     *  rows. */
    systemNotificationProbe: io.nisfeb.talon.notify.SystemNotificationProbe =
        io.nisfeb.talon.notify.NoopSystemNotificationProbe,
    /** No push reaches this device for the active ship (keepAliveNeeded,
     *  mail aside). Where a ring needs one ([needsPushForBackgroundRing]),
     *  the Notifications tab says calls ring only while Talon is open. */
    noPush: Boolean = false,
    /** Optional relay-registration controls. When non-null, the
     *  Notification Health panel grows a Push relay sub-panel that
     *  lets the user register / unregister their device with a
     *  notification relay. null hides the sub-panel — used by tests
     *  and any host that hasn't wired RelayClient + RelaySettings
     *  + PushTokenProvider. */
    relayConfig: RelayPanelConfig? = null,
    /**
     * People the status widget can be told to pin, as ship to display
     * name. Empty where the host has no contacts wired, which hides
     * the pinning control rather than showing an empty picker.
     */
    homePinCandidates: List<Pair<String, String>> = emptyList(),
    onBack: () -> Unit,
    /** Optional call controller. When non-null (and the platform does
     *  calls at all) Settings grows a "Who can call you" section that
     *  edits the ship-level policy %trunk enforces. null hides it —
     *  tests and hosts that haven't wired calls. */
    callController: io.nisfeb.talon.call.CallController? = null,
    /** Opens the dedicated Sidebar visibility screen — lets the user
     *  toggle which rail items show. Defaults to no-op for callers
     *  that haven't wired the sub-screen yet. */
    onOpenSidebarSettings: () -> Unit = {},
    /** Opens the Apps page: what this ship's Grubbery apps are doing. */
    onOpenApps: () -> Unit = {},
    /** Opens the login-handoff QR generator. Defaults to no-op so
     *  hosts that haven't wired the share screen yet (tests, older
     *  call sites) don't render the row. */
    onOpenShareLoginQr: () -> Unit = {},
    /** Opens the Loops screen (scheduled agent prompts). Defaults to
     *  no-op; the row only renders where isLoopsSupported + a key. */
    onOpenLoops: () -> Unit = {},
    /** The comet Talon runs on this computer; Noop where unsupported. */
    localShip: io.nisfeb.talon.comet.LocalShip = io.nisfeb.talon.comet.LocalShip.Noop,
    /** Open on the Experimental tab, where the local ship and its dojo live. */
    startOnLocalShip: Boolean = false,
    /** Open on the AI tab: the way in from a failure the balance caused. */
    startOnAi: Boolean = false,
    /** Open on the Assistant (Orrery) tab: the way in from Orrery's setup prompt. */
    startOnOrrery: Boolean = false,
    /** Where the picture behind the bubbles is kept. */
    chatBackgroundFiles: io.nisfeb.talon.ui.ChatBackgroundFiles = io.nisfeb.talon.ui.ChatBackgroundFiles.default,
    onAlwaysPatpChanged: (Boolean) -> Unit = {},
    /** Fired after the word-names toggle flips; hosts push the new
     *  value to %settings so the choice follows the user. Local apply
     *  and persist happen regardless. */
    onNonCometNamesChanged: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val aiState by aiSettings.state.collectAsState()
    val themeMode by themePreference.mode.collectAsState()
    val hideComposerButtons by uiSettings.hideComposerButtons.collectAsState()
    val powerFeaturesEnabled by uiSettings.powerFeaturesEnabled.collectAsState()
    val swipeQuotes by uiSettings.swipeQuotes.collectAsState()
    val chatBubbles by uiSettings.chatBubbles.collectAsState()
    val density by uiSettings.density.collectAsState()
    val homeFahrenheit by uiSettings.homeFahrenheit.collectAsState()
    val homeTwentyFourHour by uiSettings.homeTwentyFourHour.collectAsState()
    val homeLayoutRaw by uiSettings.homeLayout.collectAsState()
    val homeLayout = remember(homeLayoutRaw) {
        io.nisfeb.talon.ui.HomeLayoutCodec.decode(homeLayoutRaw)
    }
    fun saveHomeLayout(next: io.nisfeb.talon.ui.HomeLayout) {
        uiSettings.setHomeLayout(io.nisfeb.talon.ui.HomeLayoutCodec.encode(next))
    }
    val accentSettings by uiSettings.accentSettings.collectAsState()
    val groupChannelOrder by uiSettings.groupChannelOrder.collectAsState()
    val folderItemOrder by uiSettings.folderItemOrder.collectAsState()
    val accentEnabled = io.nisfeb.talon.ui.AccentSettings
        .isEnabled(accentSettings, multiShip)
    var customHexInput by remember(accentSettings.customHex) {
        mutableStateOf(accentSettings.customHex.orEmpty())
    }

    // Keyed to the fields these mirror — NOT the whole aiState — so a
    // repo write refreshes the editor (a remote %settings sync landing,
    // or a local Save) without a same-screen toggle or prompt edit
    // wiping in-progress credential edits: Config also carries every
    // feature switch, and keying on all of it re-bunted these fields
    // whenever any switch flipped. Accepted edge: an unsaved edit is
    // replaced when a remote sync changes that same field mid-edit.
    var promptEditorKind by remember { mutableStateOf<AiSettings.PromptKind?>(null) }

    Column(modifier = modifier.windowInsetsPadding(WindowInsets.safeDrawing)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            io.nisfeb.talon.ui.NavIcon(onBack = onBack)
            Text(
                "Settings",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                modifier = Modifier.padding(start = 4.dp),
            )
        }
        HorizontalDivider()

        val visibleTabs = buildList {
            // General holds the pages that open from Settings (apps, the
            // sidebar); Appearance only how things look.
            add(SettingsTab.Appearance)
            add(SettingsTab.General)
            add(SettingsTab.Home)
            add(SettingsTab.Chats)
            // Always: what notifies the owner is said here on every device.
            add(SettingsTab.Notifications)
            add(SettingsTab.Ai)
            // Under AI, and its own page: many will want it off, which is
            // how it starts.
            add(SettingsTab.Orrery)
            if (isCallsSupported && callController != null) add(SettingsTab.Calls)
            // Where there is a keyboard to press them on.
            if (!io.nisfeb.talon.ui.isTouchPrimary) add(SettingsTab.Shortcuts)
            add(SettingsTab.Account)
            // Beta and power-user switches, kept apart from everyday ones.
            add(SettingsTab.Experimental)
            add(SettingsTab.About)
        }
        var tab by remember {
            mutableStateOf(
                when {
                    startOnLocalShip -> SettingsTab.Experimental
                    startOnAi -> SettingsTab.Ai
                    startOnOrrery -> SettingsTab.Orrery
                    else -> SettingsTab.Appearance
                },
            )
        }
        val safeTab = if (tab in visibleTabs) tab else visibleTabs.first()

        @Composable
        fun Body(bodyModifier: Modifier) {
            Column(
                modifier = bodyModifier
                    .widthIn(max = 760.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
            if (safeTab == SettingsTab.General) {
            // ── Which sections show, and in what order ─────────────
            //
            // Drills into SidebarSettingsScreen. First thing on the
            // first tab: it lived under Chats, where nobody looking for
            // the menu's contents thought to look. Shown at every
            // width: it used to hide in a desktop window too narrow
            // for the rail, though the same preference decides what
            // the kebab holds there, and a setting that vanishes with
            // the window is one nobody finds.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onOpenApps)
                    .padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Apps", style = MaterialTheme.typography.bodyLarge)
                    Text(
                        "Mail, the calendar and Lattice: whether they answer, and their permissions.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                // It opens a page, as Menu below does: without the arrow
                // it read as a heading.
                Icon(
                    Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            val drawerNav = io.nisfeb.talon.ui.isDrawerNavigation
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onOpenSidebarSettings)
                    .padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        if (drawerNav) "Menu" else "Sidebar",
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    Text(
                        // Named for the thing in front of them rather
                        // than for the one this setting was built for.
                        if (drawerNav) "Choose what shows in the menu, and in what order."
                        else "Choose what shows in the sidebar and its menu, and in what order.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Icon(
                    Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            }
            if (safeTab == SettingsTab.Appearance) {
            Text(
                "Theme",
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ThemePreference.Mode.values().forEach { mode ->
                    FilterChip(
                        selected = themeMode == mode,
                        onClick = { themePreference.setMode(mode) },
                        label = { Text(mode.label()) },
                    )
                }
            }
            Spacer(Modifier.height(8.dp))

            // ── Density ─────────────────────────────────────────────
            // ── Custom themes ───────────────────────────────────────
            Spacer(Modifier.height(8.dp))
            val themeSettings by uiSettings.themeSettings.collectAsState()
            var themeDraft by remember {
                mutableStateOf<io.nisfeb.talon.ui.theme.CustomTheme?>(null)
            }
            val darkNow = MaterialTheme.colorScheme.background.luminance() < 0.5f
            Text("Custom themes", style = MaterialTheme.typography.bodyMedium)
            Text(
                "Pick your own colors. Saved themes sync to your Groundwire node with " +
                    "your other settings, so they follow you to every device.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.horizontalScroll(rememberScrollState()),
            ) {
                FilterChip(
                    selected = themeSettings.activeId == null,
                    onClick = { uiSettings.setThemeSettings(themeSettings.copy(activeId = null)) },
                    label = { Text("Built-in") },
                )
                themeSettings.themes.forEach { t ->
                    FilterChip(
                        selected = themeSettings.activeId == t.id,
                        onClick = { uiSettings.setThemeSettings(themeSettings.copy(activeId = t.id)) },
                        label = { Text(t.name) },
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                io.nisfeb.talon.ui.OutlinedButton(onClick = {
                    themeDraft = io.nisfeb.talon.ui.theme.CustomTheme.blank(
                        dark = darkNow,
                        id = kotlin.random.Random.nextLong().toString(36).trimStart('-'),
                    )
                }) { Text("New theme") }
                themeSettings.active?.let { t ->
                    io.nisfeb.talon.ui.OutlinedButton(onClick = { themeDraft = t }) { Text("Edit") }
                    var deletingTheme by remember { mutableStateOf(false) }
                    TextButton(onClick = { deletingTheme = true }) { Text("Delete") }
                    // A theme is a few minutes of picking colors, and gone here
                    // and on every device it travelled to with one tap.
                    if (deletingTheme) io.nisfeb.talon.ui.ConfirmDestructive(
                        title = "Delete ${t.name}?",
                        text = "It goes from this device and every device your settings reach.",
                        onConfirm = {
                            uiSettings.setThemeSettings(
                                themeSettings.copy(
                                    themes = themeSettings.themes.filter { it.id != t.id },
                                    activeId = null,
                                ),
                            )
                        },
                        onDismiss = { deletingTheme = false },
                    )
                }
            }
            themeDraft?.let { d ->
                CustomThemeEditor(
                    draft = d,
                    onDraft = { themeDraft = it },
                    onCancel = { themeDraft = null },
                    onSave = {
                        val others = themeSettings.themes.filter { it.id != d.id }
                        // All six extras written, "" for Auto: a key left out
                        // reads as a writer that did not know it.
                        uiSettings.setThemeSettings(themeSettings.copy(themes = others + d.explicit(), activeId = d.id))
                        themeDraft = null
                    },
                )
            }
            Text("Density", style = MaterialTheme.typography.bodyMedium)
            Text(
                "Tightens or loosens chat-list rows, message spacing, and " +
                    "bubble padding. Per-device.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                io.nisfeb.talon.ui.Density.entries.forEach { mode ->
                    FilterChip(
                        selected = density == mode,
                        onClick = { uiSettings.setDensity(mode) },
                        label = { Text(mode.name) },
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            FontSection(uiSettings)
            Spacer(Modifier.height(8.dp))
            StickersSection(uiSettings)
            Spacer(Modifier.height(8.dp))

            }
            if (safeTab == SettingsTab.General) {
            // ── Ship naming ─────────────────────────────────────────
            val alwaysPatp by io.nisfeb.talon.ui.ShipNames.alwaysPatp.collectAsState()
            FeatureToggleRow(
                label = "Always show addresses",
                description = "Ignore nicknames and planets' word names " +
                    "everywhere: rows, mentions and quoted posts show the " +
                    "address. A comet keeps its word name, since its " +
                    "address is its key.",
                enabled = alwaysPatp,
                onChange = { on ->
                    io.nisfeb.talon.ui.ShipNames.setAlwaysPatp(on)
                    onAlwaysPatpChanged(on)
                },
            )
            val nonCometNames by io.nisfeb.talon.ui.AzimuthNames.enabled.collectAsState()
            FeatureToggleRow(
                label = "Word names for planets and moons",
                description = if (alwaysPatp) {
                    "Turned off while \"Always show addresses\" is on."
                } else {
                    "Off by default. Comets always show word names -- " +
                        "their address is their key. A planet's is " +
                        "not, so turning this on has Groundwire look each " +
                        "one up from your own Groundwire node, which only works " +
                        "where that node can answer."
                },
                enabled = nonCometNames && !alwaysPatp,
                onChange = { on ->
                    io.nisfeb.talon.ui.AzimuthNames.setEnabled(on)
                    onNonCometNamesChanged(on)
                },
                switchEnabled = !alwaysPatp,
            )
            }
            if (safeTab == SettingsTab.Appearance) {
            // ── Accent color ────────────────────────────────────────
            FeatureToggleRow(
                label = "Custom accent color",
                description = if (multiShip) {
                    "Tints the send icon, focused text fields, and per-" +
                        "node pip. On for multi-node users by default."
                } else {
                    "Tints the send icon, focused text fields, and " +
                        "other primary-colored UI. Off keeps the brand " +
                        "amber everywhere."
                },
                enabled = accentEnabled,
                onChange = { on ->
                    uiSettings.setAccentSettings(accentSettings.copy(enabled = on))
                },
            )
            if (accentEnabled) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = accentSettings.mode == io.nisfeb.talon.ui.AccentMode.Profile,
                        onClick = {
                            uiSettings.setAccentSettings(
                                accentSettings.copy(mode = io.nisfeb.talon.ui.AccentMode.Profile),
                            )
                        },
                        label = { Text("Profile color") },
                    )
                    FilterChip(
                        selected = accentSettings.mode == io.nisfeb.talon.ui.AccentMode.Custom,
                        onClick = {
                            uiSettings.setAccentSettings(
                                accentSettings.copy(mode = io.nisfeb.talon.ui.AccentMode.Custom),
                            )
                        },
                        label = { Text("Custom hex") },
                    )
                }
                when (accentSettings.mode) {
                    io.nisfeb.talon.ui.AccentMode.Profile -> {
                        AccentSwatchRow(
                            label = "Pulled from your %contacts profile",
                            color = profileAccentPreview,
                            fallbackHint = "Set a color on your profile to customize.",
                        )
                    }
                    io.nisfeb.talon.ui.AccentMode.Custom -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedTextField(
                                value = customHexInput,
                                onValueChange = { customHexInput = it },
                                placeholder = { Text("#RRGGBB") },
                                singleLine = true,
                                modifier = Modifier.weight(1f),
                            )
                            val previewColor = remember(customHexInput) {
                                io.nisfeb.talon.ui.parseHexColor(customHexInput)
                            }
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(
                                        previewColor
                                            ?: MaterialTheme.colorScheme.surfaceVariant,
                                    ),
                            )
                            TextButton(
                                enabled = previewColor != null &&
                                    customHexInput != accentSettings.customHex,
                                onClick = {
                                    uiSettings.setAccentSettings(
                                        accentSettings.copy(customHex = customHexInput),
                                    )
                                },
                            ) { Text("Apply") }
                        }
                    }
                    io.nisfeb.talon.ui.AccentMode.Brand -> Unit
                }
            }
            Spacer(Modifier.height(4.dp))

            }
            if (safeTab == SettingsTab.Chats) {
            Text(
                "Chat list order",
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
            )
            Text(
                "How channels sort under each group on the home list.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = groupChannelOrder == io.nisfeb.talon.ui.GroupChannelOrder.Recent,
                    onClick = {
                        uiSettings.setGroupChannelOrder(
                            io.nisfeb.talon.ui.GroupChannelOrder.Recent,
                        )
                    },
                    label = { Text("Most recent") },
                )
                FilterChip(
                    selected = groupChannelOrder == io.nisfeb.talon.ui.GroupChannelOrder.HostOrder,
                    onClick = {
                        uiSettings.setGroupChannelOrder(
                            io.nisfeb.talon.ui.GroupChannelOrder.HostOrder,
                        )
                    },
                    label = { Text("Host order") },
                )
            }
            Spacer(Modifier.height(8.dp))

            Text(
                "How groups and folder contents sort at the top level. " +
                    "Unread items still float to the top in either mode.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = folderItemOrder == io.nisfeb.talon.ui.FolderItemOrder.Manual,
                    onClick = {
                        uiSettings.setFolderItemOrder(
                            io.nisfeb.talon.ui.FolderItemOrder.Manual,
                        )
                    },
                    label = { Text("Saved order") },
                )
                FilterChip(
                    selected = folderItemOrder == io.nisfeb.talon.ui.FolderItemOrder.Recent,
                    onClick = {
                        uiSettings.setFolderItemOrder(
                            io.nisfeb.talon.ui.FolderItemOrder.Recent,
                        )
                    },
                    label = { Text("Most recent") },
                )
            }
            Spacer(Modifier.height(8.dp))

            }
            if (safeTab == SettingsTab.General) {
            // Every time shown, not only the dial's: it sat under Home's
            // clock while the chats, search and calendar went their own way.
            Text(
                "Time",
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                modifier = Modifier.padding(top = 4.dp),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = !homeTwentyFourHour,
                    onClick = { uiSettings.setHomeTwentyFourHour(false) },
                    label = { Text("12-hour") },
                )
                FilterChip(
                    selected = homeTwentyFourHour,
                    onClick = { uiSettings.setHomeTwentyFourHour(true) },
                    label = { Text("24-hour") },
                )
            }
            Spacer(Modifier.height(8.dp))

            }
            // A tab only where there is a keyboard to press them on.
            if (safeTab == SettingsTab.Shortcuts) {
                KeybindsSection(uiSettings)
                Spacer(Modifier.height(8.dp))
            }
            if (safeTab == SettingsTab.Home) {
            Text(
                "Home",
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
            )
            // One group so far. The home page has four panels and only
            // the dial has anything to set yet, so this is laid out as a
            // list of groups rather than a flat run of controls — the
            // next thing added should be another heading, not a chip
            // dropped in beside these.
            Text(
                "Clock and weather",
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                modifier = Modifier.padding(top = 4.dp),
            )
            Text(
                "How the dial reads out temperature. Kept on this " +
                    "device rather than on your Groundwire node: which units somebody reads " +
                    "is a fact about them, not about their identity.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = homeFahrenheit,
                    onClick = { uiSettings.setHomeFahrenheit(true) },
                    label = { Text("Fahrenheit") },
                )
                FilterChip(
                    selected = !homeFahrenheit,
                    onClick = { uiSettings.setHomeFahrenheit(false) },
                    label = { Text("Celsius") },
                )
            }
            Text(
                "The hour reads as set under General, Time. The place the dial uses is set on the dial itself.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )

            Text(
                "Widgets",
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                modifier = Modifier.padding(top = 16.dp),
            )
            Text(
                "What the home page carries. Order and size are set on the " +
                    "page itself, under Arrange.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            homeLayout.widgets.forEach { widget ->
                HomeWidgetRow(
                    widget = widget,
                    pinCandidates = homePinCandidates,
                    onChange = { saveHomeLayout(homeLayout.with(it)) },
                )
            }
            }
            if (safeTab == SettingsTab.Account) {
            Text(
                "Your Groundwire is an instance of the Urbit operating system: a personal " +
                    "server you own, which keeps your messages, contacts and apps. Groundwire " +
                    "is how you reach it.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Spacer(Modifier.height(8.dp))
            // ── Login QR generator ─────────────────────────────────
            // Lets the user build a `talon://login?...` QR for someone
            // else (assisted onboarding flow). Generation works on
            // every platform; scanning lives on Android via ZXing.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onOpenShareLoginQr)
                    .padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Login QR generator", style = MaterialTheme.typography.bodyLarge)
                    Text(
                        "A QR of your login, for signing in quickly on your other devices.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Icon(
                    Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(4.dp))

            }
            if (safeTab == SettingsTab.Experimental &&
                io.nisfeb.talon.ui.isLocalCometSupported && localShip.pierExists()
            ) {
                LocalShipSection(localShip)
                Spacer(Modifier.height(8.dp))
            }
            if (safeTab == SettingsTab.Notifications) {
            ReachSection(uiSettings)
            NotifyRulesSection(onSetAllGroupsNotify)
            Spacer(Modifier.height(12.dp))
            // Said plainly, so a missed call is not how the owner learns it (B3-3).
            if (io.nisfeb.talon.ui.needsPushForBackgroundRing && noPush) {
                Text(
                    "Without push, calls ring only while Groundwire is open.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
            }
            if (relayConfig != null) ShipNotificationsRow(relayConfig)
            if (relayConfig != null && io.nisfeb.talon.ui.isRelayNotificationSetupNeeded) {
                PhoneNotificationsRow(relayConfig)
                Spacer(Modifier.height(8.dp))
            }
            if (relayConfig != null && io.nisfeb.talon.ui.isAppIconBadgeSupported) {
                AppIconBadgeRow(relayConfig.settings)
                Spacer(Modifier.height(8.dp))
            }
            if (notificationHealth != null) {
                NotificationHealthPanel(
                    health = notificationHealth,
                    probe = systemNotificationProbe,
                )
                Spacer(Modifier.height(8.dp))
            }

            if (relayConfig != null) {
                RelayRegistrationPanel(relayConfig)
                Spacer(Modifier.height(8.dp))
            }

            }
            if (safeTab == SettingsTab.Chats) {
            Text(
                "Messages",
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
            )
            Text(
                "Bubbles put yours on the right and theirs on the left. Rows put every message " +
                    "on the left under its author's name and time.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = chatBubbles,
                    onClick = { uiSettings.setChatBubbles(true) },
                    label = { Text("Bubbles") },
                )
                FilterChip(
                    selected = !chatBubbles,
                    onClick = { uiSettings.setChatBubbles(false) },
                    label = { Text("Rows") },
                )
            }
            // A picture of the owner's, behind Home and behind bubbles;
            // rows draw on the page. Offered either way, since Home has no
            // bubbles. Colours, the page's and the bubbles', are a theme's.
            ChatBackgroundImageRow(uiSettings, chatBackgroundFiles)
            Text(
                "The picture goes behind Home, and behind chats shown as bubbles.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (chatBubbles) {
                Text(
                    "Your bubbles, your contacts' and everyone else's take their colours from your theme, under Appearance.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(8.dp))

            Text(
                "Composer",
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
            )
            FeatureToggleRow(
                label = "Hide composer buttons",
                description = "Hide the image / file / mic buttons next to the message field. " +
                    "Useful when you mostly send plain text and want a tighter input row.",
                enabled = hideComposerButtons,
                onChange = { uiSettings.setHideComposerButtons(it) },
            )
            Spacer(Modifier.height(4.dp))

            Text(
                "Swiping a message",
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
            )
            Text(
                "In a direct message, or on a reply, a swipe always opens the thread.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = swipeQuotes,
                    onClick = { uiSettings.setSwipeQuotes(true) },
                    label = { Text("Quotes it") },
                )
                FilterChip(
                    selected = !swipeQuotes,
                    onClick = { uiSettings.setSwipeQuotes(false) },
                    label = { Text("Replies in its thread") },
                )
            }
            Spacer(Modifier.height(8.dp))

            }
            if (safeTab == SettingsTab.Experimental) {
            FeatureToggleRow(
                label = "Power features",
                description = "Unlocks `/poke <app> <mark> <json>` from any composer — " +
                    "send arbitrary pokes to agents on your ship. Per-device opt-in; " +
                    "leaving this on multiple devices grants the same surface on each.",
                enabled = powerFeaturesEnabled,
                onChange = { uiSettings.setPowerFeaturesEnabled(it) },
            )
            Spacer(Modifier.height(4.dp))

            }
            if (safeTab == SettingsTab.Orrery) {
                OrrerySettingsSection(aiSettings, orrery, twentyFourHour = uiSettings.homeTwentyFourHour.collectAsState().value)
            }
            if (safeTab == SettingsTab.Ai) {
            // Armillary (and Reins when %reins is present) and a row per feature.
            AiSettingsSection(aiSettings, orrery, armillary, reins = reins)

            // What most people never need: what the assistant is told.
            val showPrompts = isAssistantSupported && aiFeatureEnabled(aiState, AiSettings.Feature.Agent)
            if (showPrompts) {
                Spacer(Modifier.height(8.dp))
                HorizontalDivider()
                var advanced by remember { mutableStateOf(false) }
                TextButton(onClick = { advanced = !advanced }) { Text(if (advanced) "Hide advanced" else "Advanced") }
                if (advanced) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Instructions",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    )
                    Text(
                        "What the assistant and your loops are told to do. Changes apply on all your devices.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    PROMPT_PARTS.forEach { part ->
                        OutlinedButton(onClick = { promptEditorKind = part.kind }) {
                            Text(
                                if (aiState.prompt(part.kind).isBlank()) "Edit ${part.label}"
                                else "Edit ${part.label} (changed)",
                            )
                        }
                    }
                }
                promptEditorKind?.let { kind ->
                    val part = PROMPT_PARTS.first { it.kind == kind }
                    SystemPromptEditorDialog(
                        title = part.label,
                        current = aiState.prompt(kind),
                        default = part.default,
                        onSave = {
                            aiSettings.setPrompt(kind, it)
                            promptEditorKind = null
                        },
                        onDismiss = { promptEditorKind = null },
                    )
                }
            }

            }
            if (safeTab == SettingsTab.Notifications) {
            }
            if (safeTab == SettingsTab.Calls) {
            // Who may ring this ship. The policy lives in %trunk, not
            // here — this is only its editor, and any other app on the
            // ship sees the same lists.
            if (isCallsSupported && callController != null) {
                CallPolicySection(callController)
                CallServersSection(callController)
                Spacer(Modifier.height(16.dp))
                HorizontalDivider()
                Spacer(Modifier.height(8.dp))
                Text(
                    "Microphone processing",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                )
                Text(
                    "Cleanup applied to your mic on this device. Changes apply from your next call.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val mic by uiSettings.micProcessing.collectAsState()
                FeatureToggleRow(
                    label = "Noise suppression",
                    description = "Filters out background noise. Turn off if you sound muffled.",
                    enabled = mic.noiseSuppression,
                    onChange = { uiSettings.setMicProcessing(mic.copy(noiseSuppression = it)) },
                )
                FeatureToggleRow(
                    label = "Echo cancellation",
                    description = "Prevents echo when using speakers. Not needed with headphones.",
                    enabled = mic.echoCancellation,
                    onChange = { uiSettings.setMicProcessing(mic.copy(echoCancellation = it)) },
                )
                FeatureToggleRow(
                    label = "Auto gain",
                    description = "Keeps your volume steady. Turn off for a tuned mic or music.",
                    enabled = mic.autoGainControl,
                    onChange = { uiSettings.setMicProcessing(mic.copy(autoGainControl = it)) },
                )
                // No background ring on this platform — say so plainly
                // rather than letting a missed call be the discovery.
                if (!isBackgroundCallRingSupported) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Incoming calls ring only while Groundwire is open.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            }
            if (safeTab == SettingsTab.Ai) {
            if (isAssistantSupported && aiState.loopsCanRun()) {
                val autoSaveMemory by uiSettings.assistantAutoSaveMemory.collectAsState()
                val voiceConfirmSend by uiSettings.voiceConfirmBeforeSend.collectAsState()
                Spacer(Modifier.height(16.dp))
                HorizontalDivider()
                Spacer(Modifier.height(8.dp))
                Text("Assistant behavior", style = MaterialTheme.typography.bodyLarge)
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Auto-save memories", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "Let the assistant save and update Lattice memories without asking each time.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = autoSaveMemory,
                        onCheckedChange = { uiSettings.setAssistantAutoSaveMemory(it) },
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Read back before sending in Voice mode", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "In hands-free Voice mode, read back what you said and wait for \"send\" or \"cancel\".",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = voiceConfirmSend,
                        onCheckedChange = { uiSettings.setVoiceConfirmBeforeSend(it) },
                    )
                }
                io.nisfeb.talon.ui.McpServersSettingsSection(
                    uiSettings = uiSettings,
                    shipHttp = shipHttp,
                    shipBaseUrl = shipBaseUrl,
                )
            }
            // Loops — scheduled agent prompts. Needs a cloud key (it runs
            // the agent) and a platform that can fire it, so it's gated on
            // isLoopsSupported (Android via AlarmManager; desktop via the
            // while-open ticker — both true).
            if (isLoopsSupported && aiState.loopsCanRun()) {
                Spacer(Modifier.height(16.dp))
                HorizontalDivider()
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(onClick = onOpenLoops)
                        .padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Loops", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            "Run a saved prompt over your chats on a schedule.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Icon(
                        Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            // Quick dictation runs the same agent as a loop, unattended.
            if (isQuickDictationSupported && (aiState.loopsCanRun() || aiState.orreryOn())) {
                Spacer(Modifier.height(16.dp))
                HorizontalDivider()
                Spacer(Modifier.height(8.dp))
                Text("Quick dictation", style = MaterialTheme.typography.bodyLarge)
                Text(
                    "Speak, and Groundwire hands it to orrery: a note, a todo, a message to send. A question " +
                        "is answered. What orrery's policy holds for you shows on the card: say \"send\" or tap, " +
                        "and on a locked phone, your fingerprint. Start one from the tile, the widget, or the " +
                        "assist gesture with Groundwire as your assistant.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val hasLocalSpeech = io.nisfeb.talon.ui.LocalDictation.current?.available == true
                io.nisfeb.talon.ai.DictationRun.blocker(aiState, hasShip = true, hasLocalSpeech = hasLocalSpeech)?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
                // Bought speech to text: where the owner has no key of their own and the vendor offers it.
                val hearing = io.nisfeb.talon.ai.DictationRun.hearing(aiState)
                if (hearing != null) {
                    Text(
                        "Speech to text comes from Armillary, on ${hearing.model}.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else if (hasLocalSpeech) {
                    Text(
                        "Speech to text runs on-device.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                io.nisfeb.talon.ui.QuickDictationButtons()
            }
            if (isDesktopMicPickerSupported && io.nisfeb.talon.ui.LocalDictation.current?.available == true) {
                Spacer(Modifier.height(16.dp))
                HorizontalDivider()
                Spacer(Modifier.height(8.dp))
                DesktopMicrophoneSection(uiSettings = uiSettings)
            }

            }
            if (safeTab == SettingsTab.About) {
            // First section of its tab: no leading divider.
            Spacer(Modifier.height(8.dp))
            AboutSection(callController, mailRepo, updateState)
            }
            }
        }

        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            if (maxWidth >= 720.dp) {
                Row(modifier = Modifier.fillMaxSize()) {
                    SettingsRail(visibleTabs, safeTab) { tab = it }
                    VerticalDivider()
                    Body(Modifier.weight(1f).fillMaxHeight())
                }
            } else {
                Column(modifier = Modifier.fillMaxSize()) {
                    SettingsTabRow(visibleTabs, safeTab) { tab = it }
                    Body(Modifier.weight(1f).fillMaxWidth())
                }
            }
        }
    }
}

@Composable
private fun AboutSection(
    callController: io.nisfeb.talon.call.CallController? = null,
    mailRepo: io.nisfeb.talon.mail.MailRepo? = null,
    updateState: io.nisfeb.talon.update.UpdateState? = null,
) {
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    Text(
        "About",
        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
    )
    Text(
        "Groundwire — Compose Multiplatform Urbit chat client.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(Modifier.height(8.dp))

    AboutRow(
        label = "Version",
        value = "${io.nisfeb.talon.TalonBuild.versionName} " +
            "(build ${io.nisfeb.talon.TalonBuild.versionCode})",
    )
    AboutRow(
        label = "Platform",
        value = io.nisfeb.talon.ui.platformLabel,
    )
    AboutRow(
        label = "Source",
        value = "github.com/nisfeb/talon",
    )
    // The desk's wire version, beside the app's own. These two have to
    // agree for calls to work and they update by different routes —
    // the app from a release, the desk over ames from its publisher —
    // so "which one is behind" is a question people actually have to
    // answer, and the alternative was a dojo scry.
    val shipWire by (
        callController?.wire
            ?: kotlinx.coroutines.flow.MutableStateFlow(-1)
        ).collectAsState()
    if (callController != null) {
        AboutRow(
            label = "Your Groundwire node's calling app",
            value = when {
                shipWire <= 0 -> "not installed on your node"
                shipWire < io.nisfeb.talon.call.TrunkWire.WIRE_VERSION ->
                    "wire $shipWire · this app speaks " +
                        "${io.nisfeb.talon.call.TrunkWire.WIRE_VERSION}, so your " +
                        "node's copy is behind"
                shipWire > io.nisfeb.talon.call.TrunkWire.WIRE_VERSION ->
                    "wire $shipWire · newer than this app, which speaks " +
                        "${io.nisfeb.talon.call.TrunkWire.WIRE_VERSION}"
                else -> "wire $shipWire"
            },
        )
    }

    Spacer(Modifier.height(8.dp))
    if (updateState != null) {
        val updateStatus by updateState.status.collectAsState()
        val latestManifest by updateState.latestManifest.collectAsState()
        val checkResult by updateState.checkResult.collectAsState()
        val effectiveStatus = when {
            updateStatus !is io.nisfeb.talon.update.UpdateStatus.Idle -> updateStatus
            latestManifest != null -> io.nisfeb.talon.update.UpdateStatus.Available(latestManifest!!)
            else -> io.nisfeb.talon.update.UpdateStatus.Idle
        }
        if (effectiveStatus !is io.nisfeb.talon.update.UpdateStatus.Idle) {
            io.nisfeb.talon.ui.UpdateBanner(
                status = effectiveStatus,
                onTap = {
                    when (effectiveStatus) {
                        is io.nisfeb.talon.update.UpdateStatus.Available ->
                            updateState.startDownload(effectiveStatus.manifest)
                        is io.nisfeb.talon.update.UpdateStatus.Ready ->
                            updateState.launchInstaller(effectiveStatus.apkPath)
                        is io.nisfeb.talon.update.UpdateStatus.Failed -> {
                            val m = effectiveStatus.manifest ?: return@UpdateBanner
                            updateState.startDownload(m)
                        }
                        else -> Unit
                    }
                },
                onDismiss = {},
                dismissible = false,
                horizontalPadding = 0.dp,
            )
            Spacer(Modifier.height(4.dp))
        }
        if (updateState.canCheck &&
            effectiveStatus !is io.nisfeb.talon.update.UpdateStatus.Downloading &&
            effectiveStatus !is io.nisfeb.talon.update.UpdateStatus.Ready
        ) {
            val checking = checkResult is io.nisfeb.talon.update.UpdateCheckResult.Checking
            OutlinedButton(
                onClick = { updateState.checkNow() },
                enabled = !checking,
            ) {
                Text(if (checking) "Checking for updates…" else "Check for updates")
            }
            val note = when (checkResult) {
                is io.nisfeb.talon.update.UpdateCheckResult.UpToDate ->
                    "You're on the latest version."
                is io.nisfeb.talon.update.UpdateCheckResult.Failed ->
                    "Couldn't check for updates — try again."
                else -> null
            }
            if (note != null) {
                Text(
                    note,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
    OutlinedButton(
        onClick = {
            clipboard.setText(
                androidx.compose.ui.text.AnnotatedString(
                    // Includes the desk's wire: half the call reports
                    // so far have come down to a ship running an older
                    // %trunk than the app, and this is what someone
                    // pastes into a support thread.
                    "Groundwire ${io.nisfeb.talon.TalonBuild.versionName} " +
                        "(build ${io.nisfeb.talon.TalonBuild.versionCode}) " +
                        "· ${io.nisfeb.talon.ui.platformLabel}" +
                        if (callController != null) {
                            " · %trunk wire $shipWire " +
                                "(app speaks ${io.nisfeb.talon.call.TrunkWire.WIRE_VERSION})"
                        } else {
                            ""
                        },
                ),
            )
        },
    ) { Text("Copy version info") }

    var reporting by remember { mutableStateOf(false) }
    OutlinedButton(onClick = { reporting = true }) { Text("Report a bug") }
    if (reporting) {
        io.nisfeb.talon.ui.ReportBugDialog(
            mail = mailRepo,
            about = listOfNotNull(
                "Version" to "${io.nisfeb.talon.TalonBuild.versionName} (build ${io.nisfeb.talon.TalonBuild.versionCode})",
                "Platform" to io.nisfeb.talon.ui.platformLabel,
                callController?.let { "Calling" to "%trunk wire $shipWire (app speaks ${io.nisfeb.talon.call.TrunkWire.WIRE_VERSION})" },
            ),
            onDismiss = { reporting = false },
        )
    }
}

@Composable
private fun AboutRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(96.dp),
        )
        Text(
            value,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)


/**
 * [SettingsScreen]'s homePinCandidates, as both shells build them:
 * anyone who has ever posted a status, plus whoever is [pinned] already
 * so a pin can be taken off again when they go quiet, never [me]. Android
 * passed none, so it could not pin anybody.
 */
fun homePinCandidates(
    statuses: List<io.nisfeb.talon.data.ContactEntity>,
    pinned: List<String>,
    me: String?,
    nameFor: (String) -> String,
): List<Pair<String, String>> =
    (statuses.map { it.ship } + pinned).distinct().filter { it != me }.map { it to nameFor(it) }

/** Single source of truth for "is this feature toggle on?" — keeps the
 *  Settings UI's toggle state in lockstep with the gates wired across
 *  the rest of the app. */
internal fun aiFeatureEnabled(state: AiSettings.Config, feature: AiSettings.Feature): Boolean =
    when (feature) {
        AiSettings.Feature.CatchMeUp -> state.catchMeUpEnabled
        AiSettings.Feature.SmartFeatures -> state.smartFeaturesEnabled
        // Unified assistant: either legacy flag counts as enabled.
        AiSettings.Feature.Agent -> state.assistantOn()
    }

/**
 * Who can reach you, in one place (2026-11-08): who can message you, quiet
 * hours and the favourites who get through them, and who is blocked. The
 * ship lets anyone open a DM as a request; these decide what alerts.
 */
@Composable
private fun ReachSection(uiSettings: io.nisfeb.talon.ui.UiSettings) {
    val reach by uiSettings.reach.collectAsState()
    fun set(r: io.nisfeb.talon.ui.ReachSettings) = uiSettings.setReach(r)
    Text("Who can reach you", style = MaterialTheme.typography.titleMedium)
    Spacer(Modifier.height(8.dp))
    Text("Who can message you", style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold))
    Text(
        if (reach.whoCanMessage == io.nisfeb.talon.ui.WhoCanMessage.Anyone) "Anyone can send you a request. You're told, and you choose whether to answer."
        else "Only people you've added notify you. Anyone else's message waits under Requests, without a notification, and they aren't told.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(
            selected = reach.whoCanMessage == io.nisfeb.talon.ui.WhoCanMessage.Anyone,
            onClick = { set(reach.copy(whoCanMessage = io.nisfeb.talon.ui.WhoCanMessage.Anyone)) },
            label = { Text("Anyone") },
        )
        FilterChip(
            selected = reach.whoCanMessage == io.nisfeb.talon.ui.WhoCanMessage.Added,
            onClick = { set(reach.copy(whoCanMessage = io.nisfeb.talon.ui.WhoCanMessage.Added)) },
            label = { Text("People I've added") },
        )
    }
    Spacer(Modifier.height(8.dp))
    // Set here, the zone and its offset go with it, for the relay and the ship, which have no clock of yours.
    fun quiet(q: io.nisfeb.talon.ui.QuietHours) = set(reach.copy(quiet = q.onThisClock()))
    FeatureToggleRow(
        label = "Quiet hours",
        description = if (reach.quiet.on) "Messages don't notify you between these times, except your favorites'. They're still there when you look."
        else "A time each day when messages don't notify you, except your favorites'.",
        enabled = reach.quiet.on,
        onChange = { quiet(reach.quiet.copy(on = it)) },
    )
    if (reach.quiet.on) Row(verticalAlignment = Alignment.CenterVertically) {
        io.nisfeb.talon.ui.ClockTimeButton(reach.quiet.fromMin, { quiet(reach.quiet.copy(fromMin = it)) }, label = "From")
        io.nisfeb.talon.ui.ClockTimeButton(reach.quiet.toMin, { quiet(reach.quiet.copy(toMin = it)) }, label = "to")
    }
    ShipListEditor(
        title = "Favorites",
        empty = "Nobody yet. Add someone here, or with the star on their profile.",
        ships = reach.favourites,
        onAdd = { set(reach.copy(favourites = reach.favourites + it)) },
        onRemove = { set(reach.copy(favourites = reach.favourites - it)) },
    )
    Text(
        "Favorites notify you even in quiet hours, and still do when only people you've added can message you.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(Modifier.height(8.dp))
    BlockedPeopleSection()
    HorizontalDivider()
    Spacer(Modifier.height(8.dp))
}

/** Who is blocked from reaching you, chats and calls both ([io.nisfeb.talon.ui.ShipBlocking]). */
@Composable
private fun BlockedPeopleSection() {
    val blocking = io.nisfeb.talon.ui.LocalShipBlocking.current ?: return
    val blocked by blocking.blocked.collectAsState()
    ShipListEditor(
        title = "Blocked people",
        empty = "Nobody blocked. Block someone from their profile or their request.",
        ships = blocked.orEmpty(),
        onAdd = { blocking.set(it, true) },
        onRemove = { blocking.set(it, false) },
    )
    blocking.problem.collectAsState().value?.let { io.nisfeb.talon.ui.ProblemLine(it) }
    Text(
        "They can't message or call you. Their node is told that you blocked them.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(Modifier.height(16.dp))
}

@Composable
private fun CallPolicySection(controller: io.nisfeb.talon.call.CallController) {
    // Null means we couldn't read the policy — no %trunk installed, or
    // a desk that predates it. Render nothing rather than an editor
    // whose every poke would be nacked.
    val policy by controller.policy.collectAsState()
    val current = policy ?: return
    val scope = rememberCoroutineScope()
    val allowOnly = current.mode == io.nisfeb.talon.call.CallPolicy.Mode.Allow

    // First section of the Calls tab: no leading divider.
    Spacer(Modifier.height(8.dp))
    Column {
        Text("Who can call you", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(4.dp))
        Text(
            "Your Groundwire node decides this, so it applies to every device you're " +
                "signed in on — and to any other app sharing your call setup.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(8.dp))
        FeatureToggleRow(
            label = "Only people on my list",
            description = if (allowOnly) {
                "Everyone else's calls are ignored."
            } else {
                "Anyone can ring you, except people you've blocked."
            },
            enabled = allowOnly,
            onChange = { on ->
                scope.launch {
                    controller.setCallMode(
                        if (on) {
                            io.nisfeb.talon.call.CallPolicy.Mode.Allow
                        } else {
                            io.nisfeb.talon.call.CallPolicy.Mode.Open
                        },
                    )
                }
            },
        )
        if (allowOnly) {
            ShipListEditor(
                title = "Allowed",
                empty = "Nobody yet — with this on, no one can reach you.",
                ships = current.allow,
                onAdd = { scope.launch { controller.setAllowed(it, true) } },
                onRemove = { scope.launch { controller.setAllowed(it, false) } },
            )
        }
        ShipListEditor(
            title = "Blocked",
            empty = "Nobody blocked.",
            ships = current.block,
            onAdd = { scope.launch { controller.setBlocked(it, true) } },
            onRemove = { scope.launch { controller.setBlocked(it, false) } },
        )
    }
}

/**
 * One editable set of ships. Validation is deliberately loose — the
 * agent's own parser is the real gate, and it rejects a malformed @p
 * long before it reaches the policy.
 */
/**
 * The STUN/TURN servers 1:1 calls use.
 *
 * Party lines never appear here — Galène hands out its own on join.
 * A 1:1 has no server in the middle to ask, so this list is the only
 * thing standing between a call and "connection failed" whenever the
 * two people aren't on the same network.
 */
@Composable
private fun CallServersSection(controller: io.nisfeb.talon.call.CallController) {
    // Same reasoning as CallPolicySection: no readable policy means no
    // %trunk to poke, so an editor here would only nack.
    val policy by controller.policy.collectAsState()
    if (policy == null) return
    val servers by controller.ice.collectAsState()
    val scope = rememberCoroutineScope()
    var url by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    var cred by remember { mutableStateOf("") }
    val candidate = url.trim()
    val valid = candidate.startsWith("stun:") || candidate.startsWith("turn:")

    Spacer(Modifier.height(16.dp))
    HorizontalDivider()
    Spacer(Modifier.height(8.dp))
    Column {
        Text("Call servers", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(4.dp))
        Text(
            "How a one-to-one call finds a path between you when you're " +
                "on different networks. Stored on your Groundwire node, so it's the " +
                "same on every device. Party lines don't use these — they " +
                "get their own from the group's server.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(8.dp))
        if (servers.isEmpty()) {
            // Not a cosmetic state: with no servers, every call off the
            // local network fails, and it used to do so silently.
            Text(
                "None set — calls will only work with people on your own " +
                    "network. Add a server below.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        } else {
            servers.forEach { s ->
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(s.url, style = MaterialTheme.typography.bodyMedium)
                        if (s.user.isNotEmpty()) {
                            Text(
                                "as ${s.user}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    TextButton(
                        onClick = { scope.launch { controller.setIce(servers - s) } },
                    ) { Text("Remove") }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = url,
            onValueChange = { url = it },
            singleLine = true,
            label = { Text("stun:… or turn:…") },
            modifier = Modifier.fillMaxWidth(),
        )
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = user,
                onValueChange = { user = it },
                singleLine = true,
                label = { Text("User") },
                modifier = Modifier.weight(1f),
            )
            OutlinedTextField(
                value = cred,
                onValueChange = { cred = it },
                singleLine = true,
                label = { Text("Password") },
                modifier = Modifier.weight(1f),
            )
            Button(
                enabled = valid && servers.none { it.url == candidate },
                onClick = {
                    // Taken now: the coroutine runs after this handler, which
                    // clears the fields, and a TURN server went with no login.
                    val next = servers + io.nisfeb.talon.call.IceServer(candidate, user.trim(), cred.trim())
                    scope.launch { controller.setIce(next) }
                    url = ""; user = ""; cred = ""
                },
            ) { Text("Add") }
        }
        Text(
            "A STUN server needs no user or password. Leave the list " +
                "empty to go back to the one this build ships with.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}

@Composable
private fun ShipListEditor(
    title: String,
    empty: String,
    ships: Set<String>,
    onAdd: (String) -> Unit,
    onRemove: (String) -> Unit,
) {
    var draft by remember { mutableStateOf("") }
    // A @p, a comet's word name, or the name of somebody known; and,
    // since Add acts on it unseen, which ship that is. "rex" is the
    // galaxy ~rex even with a contact called Rex, who is in the list
    // under the box: a nickname is the peer's own, and any peer's
    // could otherwise stand in for a @p typed here.
    val (landed, hint) = remember(draft) {
        val map = io.nisfeb.talon.ui.LastContactMap.value
        val ship = io.nisfeb.talon.ui.NameToShip.one(draft, map.contacts.map { it.ship }, map::nickname)
        val bare = draft.trim().removePrefix("~")
        val alsoNamed = ship?.let { s -> map.contacts.firstOrNull { it.ship != s && it.nickname?.equals(bare, ignoreCase = true) == true } }
        ship to when {
            ship == null -> null
            alsoNamed != null -> "Adds ${io.nisfeb.talon.ui.shipHandle(ship)}, not ${alsoNamed.nickname}. For them, pick from the list."
            bare != ship.removePrefix("~") -> "Adds ${io.nisfeb.talon.ui.shipHandle(ship)}."
            else -> null
        }
    }
    val candidate = landed ?: draft.trim().let { if (it.startsWith("~")) it else "~$it" }
    val valid = landed != null

    Spacer(Modifier.height(12.dp))
    Text(title, style = MaterialTheme.typography.labelLarge)
    Spacer(Modifier.height(4.dp))
    if (ships.isEmpty()) {
        Text(
            empty,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    } else {
        ships.sorted().forEach { who ->
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(who, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                TextButton(onClick = { onRemove(who) }) { Text("Remove") }
            }
        }
    }
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        OutlinedTextField(
            value = draft,
            onValueChange = { draft = it },
            singleLine = false,
            maxLines = 6,
            label = { Text("~sampel-palnet, or a word name") },
            modifier = Modifier.weight(1f),
        )
        Button(
            enabled = valid && candidate !in ships,
            onClick = { onAdd(candidate); draft = "" },
        ) { Text("Add") }
    }
    hint?.let {
        Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp))
    }
    io.nisfeb.talon.ui.ShipSuggestions(draft, onPick = { draft = it }, Modifier.padding(top = 4.dp))
}

@Composable
private fun FeatureToggleRow(
    label: String,
    description: String,
    enabled: Boolean,
    onChange: (Boolean) -> Unit,
    // Whether the Switch is interactive ("enabled" is taken: it's the
    // checked state). false greys the switch out instead of letting a
    // flip bounce back — and write to the ship — while another setting
    // overrides this one.
    switchEnabled: Boolean = true,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            Text(
                description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = enabled, onCheckedChange = onChange, enabled = switchEnabled)
    }
}

@Composable
private fun AccentSwatchRow(
    label: String,
    color: androidx.compose.ui.graphics.Color?,
    fallbackHint: String,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Box(
            modifier = Modifier
                .size(32.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(color ?: MaterialTheme.colorScheme.surfaceVariant),
        )
        Text(
            text = if (color != null) label else fallbackHint,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun NotificationHealthPanel(
    health: io.nisfeb.talon.notify.NotificationHealth,
    probe: io.nisfeb.talon.notify.SystemNotificationProbe,
) {
    val sseConnected by health.sseConnected.collectAsState()
    val lastSseEvent by health.lastSseEventMs.collectAsState()
    val lastReconcile by health.lastReconcileMs.collectAsState()
    val forceReconnects by health.forceReconnects.collectAsState()
    val recoveredEvents by health.recoveredEvents.collectAsState()
    // Re-snapshot the OS state on every recomposition. Cheap (three
    // syscalls); the user opening Settings is a deliberate "tell me
    // what's wrong" moment, so a stale read here would defeat the
    // panel's purpose.
    val systemState = probe.snapshot()

    Text(
        "Delivery check",
        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
    )
    Text(
        "If something below looks wrong, real-time delivery may be " +
            "degraded — restart Groundwire, check your network, or look " +
            "at battery / background-app permissions.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Column(Modifier.padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        HealthRow(
            label = "Live channel",
            value = if (sseConnected) "connected" else "reconnecting…",
            highlight = !sseConnected,
        )
        HealthRow(
            label = "Last event",
            value = formatHealthAge(lastSseEvent),
        )
        HealthRow(
            label = "Last sync",
            value = formatHealthAge(lastReconcile),
        )
        if (forceReconnects > 0) {
            HealthRow(
                label = "Force-reconnects (this session)",
                value = forceReconnects.toString(),
                highlight = forceReconnects >= 3,
            )
        }
        if (recoveredEvents > 0) {
            HealthRow(
                label = "Events recovered by sync",
                value = recoveredEvents.toString(),
            )
        }
        // OS-level signals — only render rows we actually got a
        // value for. Each highlights when the value would silently
        // drop notifications.
        systemState.notificationsAllowed?.let { allowed ->
            HealthRow(
                label = "OS notifications",
                value = if (allowed) "allowed" else "blocked — fix in Settings",
                highlight = !allowed,
            )
        }
        systemState.batteryOptimizationsExempt?.let { exempt ->
            HealthRow(
                label = "Battery optimization",
                value = if (exempt) "exempt" else "throttled — fix in Settings",
                highlight = !exempt,
            )
        }
        systemState.backgroundRestricted?.let { restricted ->
            HealthRow(
                label = "Background activity",
                value = if (restricted) "RESTRICTED — fix in Settings"
                    else "allowed",
                highlight = restricted,
            )
        }
        systemState.fullScreenIntentAllowed?.let { allowed ->
            HealthRow(
                label = "Ring over lock screen",
                value = if (allowed) "allowed" else "blocked — fix in Settings",
                highlight = !allowed,
            )
        }
        systemState.callAccountRegistered?.let { registered ->
            HealthRow(
                label = "Phone-app call log",
                value = when {
                    !registered -> "no account — calls aren't logged"
                    systemState.callLogIsVoip -> "logged as VoIP calls — turn Groundwire on under Calling accounts › Integrated call logs"
                    else -> "account registered"
                },
                highlight = !registered,
            )
        }
        if (systemState.telecomEvents.isNotEmpty()) {
            Text(
                "Telecom, latest first:",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(top = 4.dp),
            )
            Text(
                systemState.telecomEvents.asReversed().joinToString("\n"),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    val needsFullScreenFix = systemState.fullScreenIntentAllowed == false
    // Fix-it buttons. Render only when there's something to fix
    // AND the probe knows how to deeplink there.
    val needsBatteryFix = systemState.batteryOptimizationsExempt == false
    val needsAppDetails = systemState.notificationsAllowed == false ||
        systemState.backgroundRestricted == true
    if (needsBatteryFix || needsAppDetails || needsFullScreenFix || systemState.callLogIsVoip) {
        // Up to four fixes: on a phone they go on to a second line
        // whole, not squeezed into labels that wrap.
        @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
        androidx.compose.foundation.layout.FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(top = 4.dp),
        ) {
            if (needsFullScreenFix) {
                TextButton(onClick = { probe.openFullScreenIntentSettings() }) {
                    Text("Fix ring")
                }
            }
            if (systemState.callLogIsVoip) {
                TextButton(onClick = { probe.openCallLogIntegrationSettings() }) {
                    Text("Call log")
                }
            }
            if (needsBatteryFix) {
                TextButton(onClick = { probe.openBatteryOptimizationSettings() }) {
                    Text("Fix battery")
                }
            }
            if (needsAppDetails) {
                TextButton(onClick = { probe.openAppDetailsSettings() }) {
                    Text("App settings")
                }
            }
        }
    }
}

@Composable
private fun HealthRow(
    label: String,
    value: String,
    highlight: Boolean = false,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        // Weighted too: an unweighted value measures first and a
        // long one squeezed the label to one letter per line.
        Text(
            value,
            style = MaterialTheme.typography.bodySmall,
            color = if (highlight) MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.onSurface,
            textAlign = androidx.compose.ui.text.style.TextAlign.End,
            modifier = Modifier.weight(1f),
        )
    }
}

private fun formatHealthAge(ms: Long): String {
    if (ms <= 0L) return "never"
    val now = nowMs()
    val ageMs = (now - ms).coerceAtLeast(0L)
    return when {
        ageMs < 60_000L -> "${ageMs / 1000}s ago"
        ageMs < 3_600_000L -> "${ageMs / 60_000L}m ago"
        ageMs < 24L * 3_600_000L -> "${ageMs / 3_600_000L}h ago"
        else -> "${ageMs / (24L * 3_600_000L)}d ago"
    }
}

/**
 * Plumbing the SettingsScreen needs to render the relay sub-panel.
 * Hosts construct one of these from their app-graph singletons; the
 * settings UI never reaches into the singletons directly so the
 * panel stays testable from a fixture.
 *
 * `activePatp` + `activeShipUrl` come from the host's ship state —
 * the relay registers `(device, ship)` pairs, so the panel needs
 * to know which ship "this device" is registering on right now.
 */
data class RelayPanelConfig(
    val client: io.nisfeb.talon.notify.RelayClient,
    val settings: io.nisfeb.talon.notify.RelaySettings,
    val pushTokens: io.nisfeb.talon.notify.PushTokenProvider,
    val activePatp: String?,
    val activeShipUrl: String?,
    /** A trunk-action poke to the signed-in ship, where this device can take
     *  pushes from it (Android); null hides the choice between ship and relay. */
    val shipPoke: (suspend (kotlinx.serialization.json.JsonElement) -> Unit)? = null,
    /** The ship's %trunk status (wire 12), for how its pushes are going. */
    val shipPushStatus: (suspend () -> kotlinx.serialization.json.JsonElement?)? = null,
)

@Composable
private fun RelayRegistrationPanel(config: RelayPanelConfig) {
    val scope = rememberCoroutineScope()
    val endpoint by config.settings.endpoint.collectAsState()
    var endpointDraft by remember(endpoint) { mutableStateOf(endpoint) }

    val deviceId = config.activePatp?.let { config.settings.deviceIdFor(it) }.orEmpty()
    var working by remember(config.activePatp) { mutableStateOf(false) }
    var status by remember(config.activePatp, deviceId) {
        mutableStateOf(
            if (deviceId.isNotBlank()) "Registered (deviceId=${deviceId.take(8)}…)"
            else "Not registered with the relay yet.",
        )
    }
    var codePrompt by remember(config.activePatp) { mutableStateOf(false) }
    var code by remember { mutableStateOf("") }

    Text(
        "Background delivery",
        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
    )
    Text(
        if (io.nisfeb.talon.ui.isRelayNotificationSetupNeeded) {
            "With the app closed, this ${io.nisfeb.talon.ui.iosDeviceName} hears from your Groundwire node only " +
                "through a relay. The default endpoint is the Groundwire-operated host."
        } else {
            "Optional: register this device with a notification relay so " +
                "pushes still arrive when Groundwire is killed by Android or " +
                "force-stopped. The default endpoint is the Groundwire-operated " +
                "host; self-host by pointing at your own."
        },
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )

    OutlinedTextField(
        value = endpointDraft,
        onValueChange = { endpointDraft = it },
        label = { Text("Endpoint") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextButton(
            enabled = endpointDraft.isNotBlank() && endpointDraft != endpoint,
            onClick = { config.settings.setEndpoint(endpointDraft.trim()) },
        ) { Text("Save endpoint") }
    }

    Text(
        status,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )

    var diagnoseReport by remember {
        mutableStateOf<io.nisfeb.talon.notify.DistributorReport?>(null)
    }
    TextButton(
        enabled = !working,
        onClick = {
            scope.launch {
                diagnoseReport = config.pushTokens.diagnose()
            }
        },
    ) { Text("Check notification delivery") }

    diagnoseReport?.let { report ->
        Column(
            verticalArrangement = Arrangement.spacedBy(2.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                "PackageManager.queryBroadcastReceivers (${report.byPackageManager.size}):",
                style = MaterialTheme.typography.labelSmall.copy(
                    fontWeight = FontWeight.SemiBold,
                ),
            )
            if (report.byPackageManager.isEmpty()) {
                Text(
                    "  (none — visibility / queries mismatch)",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                report.byPackageManager.forEach {
                    Text(
                        "  $it",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Text(
                "UnifiedPush.getDistributors (${report.byConnector.size}):",
                style = MaterialTheme.typography.labelSmall.copy(
                    fontWeight = FontWeight.SemiBold,
                ),
            )
            if (report.byConnector.isEmpty()) {
                Text(
                    "  (none)",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                report.byConnector.forEach {
                    Text(
                        "  $it",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Text(
                "Cached endpoint: ${report.cachedEndpoint ?: "(none)"}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (report.note.isNotBlank()) {
                Text(
                    report.note,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }

    val ship = config.activePatp
    val shipUrl = config.activeShipUrl
    if (ship == null || shipUrl == null) {
        Text(
            "Sign in to a Groundwire node to register with the relay.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        return
    }

    @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (deviceId.isBlank()) {
            TextButton(
                enabled = !working,
                onClick = { codePrompt = true; code = "" },
            ) { Text("Register this device") }
        } else {
            TextButton(
                enabled = !working,
                onClick = { codePrompt = true; code = "" },
            ) { Text("Register again") }
            TextButton(
                enabled = !working,
                onClick = {
                    working = true
                    status = "Unregistering…"
                    scope.launch {
                        val ok = config.client.unregister(deviceId, io.nisfeb.talon.notify.RelayClient.REASON_OFF)
                        if (ok) {
                            config.settings.clearDeviceIdFor(ship)
                            status = "Unregistered."
                        } else {
                            status = "Unregister failed; check your endpoint."
                        }
                        working = false
                    }
                },
            ) {
                Text(
                    "Unregister",
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }

    if (codePrompt) {
        AlertDialog(
            onDismissRequest = { if (!working) codePrompt = false },
            title = { Text("Register with relay") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Paste this Groundwire node's access code (+code). The relay logs in once " +
                            "to derive a session cookie, then forgets the " +
                            "access code. See the design doc for full security " +
                            "details.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    OutlinedTextField(
                        value = code,
                        onValueChange = { code = it },
                        label = { Text("Access code") },
                        singleLine = true,
                        visualTransformation =
                            androidx.compose.ui.text.input.PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !working && code.isNotBlank(),
                    onClick = {
                        working = true
                        status = "Registering…"
                        val codeSnapshot = code
                        codePrompt = false
                        code = ""
                        scope.launch {
                            status = when (
                                val r = io.nisfeb.talon.notify.enrollDevice(
                                    config.client, config.settings, config.pushTokens, ship, shipUrl, codeSnapshot,
                                )
                            ) {
                                is io.nisfeb.talon.notify.Enrollment.On ->
                                    "Registered (deviceId=${r.deviceId.take(8)}…)" +
                                        if (r.alerts) "" else ". Messages won't alert until notifications are allowed for Groundwire."
                                is io.nisfeb.talon.notify.Enrollment.NoToken -> r.why
                                is io.nisfeb.talon.notify.Enrollment.Refused -> r.why
                            }
                            working = false
                        }
                    },
                ) { Text("Register") }
            },
            dismissButton = {
                TextButton(
                    enabled = !working,
                    onClick = { codePrompt = false; code = "" },
                ) { Text("Cancel") }
            },
        )
    }
}

private fun ThemePreference.Mode.label(): String = when (this) {
    ThemePreference.Mode.System -> "System"
    ThemePreference.Mode.Light -> "Light"
    ThemePreference.Mode.Dark -> "Dark"
}

/** The three editable prompt parts, with the built-in default each falls
 *  back to when blank. Drives both the Settings buttons and the editor. */
private class PromptPart(
    val kind: AiSettings.PromptKind,
    val label: String,
    val default: String,
)

private val PROMPT_PARTS = listOf(
    PromptPart(AiSettings.PromptKind.UrbitKnowledge, "Background on Urbit", AgentPrompt.urbitKnowledge),
    PromptPart(AiSettings.PromptKind.Assistant, "Assistant instructions", AgentPrompt.assistant),
    PromptPart(AiSettings.PromptKind.Loop, "Loop instructions", LoopPrompt.loop),
)

/**
 * Full-height editor for the assistant's system prompt. Pre-fills with the
 * current override, or the built-in [default] when none is set so the user
 * edits from a real starting point. Saving text identical to the default
 * stores "" — that keeps the user tracking the maintained default instead
 * of freezing a copy. [onSave] receives the value to persist (sync handles
 * propagation).
 */
@Composable
private fun SystemPromptEditorDialog(
    title: String,
    current: String,
    default: String,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var text by remember { mutableStateOf(current.ifBlank { default }) }
    Dialog(
        onDismissRequest = onDismiss,
        // Default-width dialogs cap at ~280dp — too narrow to edit a
        // multi-paragraph prompt. Let the Surface size itself instead.
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        // The corners and colour every popup has (TalonShapes, and the
        // surface colour): a tonal elevation tinted this one grey.
        Surface(
            shape = MaterialTheme.shapes.extraLarge,
            modifier = Modifier.fillMaxWidth(0.95f).fillMaxHeight(0.9f),
        ) {
            Column(
                Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    "What the AI is told to do. Change it to change how it behaves, " +
                        "or reset to the built-in default. Changes apply on all your devices.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    textStyle = MaterialTheme.typography.bodySmall,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        // Unchanged default → store "" so future default
                        // improvements still reach this user.
                        onSave(if (text.trim() == default.trim()) "" else text)
                    }) { io.nisfeb.talon.ui.FitText("Save") }
                    OutlinedButton(onClick = { text = default }) { io.nisfeb.talon.ui.FitText("Reset to default") }
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = onDismiss) { io.nisfeb.talon.ui.FitText("Cancel") }
                }
            }
        }
    }
}

/** Settings groups. Order here is the rail / tab-row order. */
private enum class SettingsTab(val label: String) {
    Appearance("Appearance"),
    General("General"),
    Home("Home"),
    Chats("Chats"),
    Notifications("Notifications"),
    Ai("AI"),
    Orrery("Assistant"),
    Calls("Calls"),
    Shortcuts("Keyboard shortcuts"),
    Account("Urbit"),
    Experimental("Experimental"),
    About("About"),
}

/** Vertical tab rail — wide layouts (desktop, tablet, landscape). */
@Composable
private fun SettingsRail(
    tabs: List<SettingsTab>,
    selected: SettingsTab,
    onSelect: (SettingsTab) -> Unit,
) {
    Column(
        modifier = Modifier
            .width(172.dp)
            .fillMaxHeight()
            .verticalScroll(rememberScrollState())
            .padding(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        tabs.forEach { t ->
            val on = t == selected
            Surface(
                onClick = { onSelect(t) },
                shape = RoundedCornerShape(10.dp),
                color = if (on) MaterialTheme.colorScheme.secondaryContainer
                else androidx.compose.ui.graphics.Color.Transparent,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp),
            ) {
                Text(
                    t.label,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                    ),
                    color = if (on) MaterialTheme.colorScheme.onSecondaryContainer
                    else MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                )
            }
        }
    }
}

/** Horizontal tabs for narrow layouts (phone portrait): they scroll
 *  while two fit side by side, and are a dropdown below that. */
@Composable
private fun SettingsTabRow(
    tabs: List<SettingsTab>,
    selected: SettingsTab,
    onSelect: (SettingsTab) -> Unit,
) {
    io.nisfeb.talon.ui.AdaptiveTabRow(
        labels = tabs.map { it.label },
        selected = tabs.indexOf(selected).coerceAtLeast(0),
        onSelect = { onSelect(tabs[it]) },
        scrollable = true,
    )
}

/** A hex field with a swatch; tapping the swatch opens a colour wheel under the row. */
@Composable
internal fun ColorRow(label: String, value: String, onValue: (String) -> Unit) {
    val parsed = io.nisfeb.talon.ui.parseHexColor(value)
    var wheelOpen by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(label, Modifier.width(88.dp), style = MaterialTheme.typography.bodyMedium)
            OutlinedTextField(
                value = value,
                onValueChange = onValue,
                placeholder = { Text("#RRGGBB") },
                singleLine = true,
                isError = parsed == null,
                modifier = Modifier.weight(1f),
            )
            Box(
                Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(parsed ?: MaterialTheme.colorScheme.surfaceVariant)
                    .clickable { wheelOpen = !wheelOpen },
            )
        }
        if (wheelOpen) {
            io.nisfeb.talon.ui.ColorWheel(
                color = parsed ?: MaterialTheme.colorScheme.primary,
                onColor = { onValue(it.hex()) },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/**
 * The ten colours a theme may set beyond its five, closed until asked
 * for: each reads Auto (derived) until set, and goes back to Auto.
 */
@Composable
private fun MoreColors(
    draft: io.nisfeb.talon.ui.theme.CustomTheme,
    onDraft: (io.nisfeb.talon.ui.theme.CustomTheme) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val set = listOf(
        draft.text, draft.muted, draft.raised, draft.error, draft.selection, draft.link,
        draft.bubbleMine, draft.bubbleContact, draft.bubbleTheirs, draft.badge,
    ).count { !it.isNullOrEmpty() }
    TextButton(onClick = { open = !open }) {
        Text(if (open) "Fewer colours" else if (set > 0) "More colours ($set set)" else "More colours")
    }
    if (!open) return
    // Set starts from what Auto was drawing.
    val now = io.nisfeb.talon.ui.theme.customScheme(draft)
    OptionalColorRow("Text", draft.text, now.onSurface) { onDraft(draft.copy(text = it)) }
    OptionalColorRow("Muted text", draft.muted, now.onSurfaceVariant) { onDraft(draft.copy(muted = it)) }
    OptionalColorRow("Raised", draft.raised, now.surfaceVariant) { onDraft(draft.copy(raised = it)) }
    OptionalColorRow("Error", draft.error, now.error) { onDraft(draft.copy(error = it)) }
    OptionalColorRow("Selection", draft.selection, now.primary) { onDraft(draft.copy(selection = it)) }
    OptionalColorRow("Links", draft.link, LINK_BLUE) { onDraft(draft.copy(link = it)) }
    // Message bubbles: Auto starts from what a bubble draws on this theme's page.
    OptionalColorRow("My bubbles", draft.bubbleMine, now.primary.copy(alpha = 0.22f).compositeOver(now.surface)) { onDraft(draft.copy(bubbleMine = it)) }
    OptionalColorRow("Contacts' bubbles", draft.bubbleContact, now.tertiary.copy(alpha = 0.22f).compositeOver(now.surface)) { onDraft(draft.copy(bubbleContact = it)) }
    OptionalColorRow("Others' bubbles", draft.bubbleTheirs, now.surfaceContainerHighest) { onDraft(draft.copy(bubbleTheirs = it)) }
    OptionalColorRow("Unread badges", draft.badge, now.primary) { onDraft(draft.copy(badge = it)) }
}

/** A colour that is Auto (derived) until set, with the way back to Auto. */
@Composable
private fun OptionalColorRow(label: String, value: String?, auto: androidx.compose.ui.graphics.Color, onValue: (String) -> Unit) {
    if (value.isNullOrEmpty()) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(label, Modifier.width(88.dp), style = MaterialTheme.typography.bodyMedium)
            Text("Auto", Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
            TextButton(onClick = { onValue(auto.hex()) }) { Text("Set") }
        }
    } else {
        Row(verticalAlignment = Alignment.Top) {
            Box(Modifier.weight(1f)) { ColorRow(label, value, onValue) }
            TextButton(onClick = { onValue("") }) { Text("Auto") }
        }
    }
}

/** The picture behind the bubbles: chosen from this device's, kept on it, and never synced. */
@Composable
private fun ChatBackgroundImageRow(uiSettings: UiSettings, files: io.nisfeb.talon.ui.ChatBackgroundFiles) {
    val image by uiSettings.chatBackgroundImage.collectAsState()
    val pick = io.nisfeb.talon.util.rememberImagePicker()
    val scope = rememberCoroutineScope()
    var picking by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<io.nisfeb.talon.util.Problem?>(null) }
    val choose: () -> Unit = {
        scope.launch {
            // Set before the picker suspends: two taps would both get in.
            if (picking) return@launch
            picking = true
            problem = null
            runCatching {
                // Kept and set with no wait between, so leaving the
                // screen can lose the pick but never half of it.
                pick()?.let { picked ->
                    val path = files.write(picked.bytes)
                    uiSettings.setChatBackgroundImage(path)
                    files.keepOnly(path)
                }
            }.onFailure { problem = io.nisfeb.talon.util.problemOf("Couldn't use that picture", it) }
            picking = false
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Background", Modifier.width(88.dp), style = MaterialTheme.typography.bodyMedium)
        if (image.isEmpty()) {
            Text("None", Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
            TextButton(onClick = choose, enabled = !picking) { Text("Choose a picture") }
        } else {
            coil3.compose.AsyncImage(
                model = image.toPath(),
                contentDescription = "Your background picture",
                contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                filterQuality = androidx.compose.ui.graphics.FilterQuality.High,
                modifier = Modifier.size(56.dp).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceVariant),
            )
            Spacer(Modifier.weight(1f))
            TextButton(onClick = choose, enabled = !picking) { Text("Change") }
            TextButton(onClick = {
                uiSettings.setChatBackgroundImage("")
                files.keepOnly("")
            }) { Text("Remove") }
        }
    }
    problem?.let { io.nisfeb.talon.ui.ProblemLine(it) }
}

/** Name, light or dark, five colors, six optional ones, and a live preview of the derived scheme. */
@Composable
private fun CustomThemeEditor(
    draft: io.nisfeb.talon.ui.theme.CustomTheme,
    onDraft: (io.nisfeb.talon.ui.theme.CustomTheme) -> Unit,
    onCancel: () -> Unit,
    onSave: () -> Unit,
) {
    androidx.compose.material3.Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = draft.name,
                onValueChange = { onDraft(draft.copy(name = it)) },
                label = { Text("Theme name") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(!draft.dark, { onDraft(draft.copy(dark = false)) }, { Text("Light") })
                FilterChip(draft.dark, { onDraft(draft.copy(dark = true)) }, { Text("Dark") })
            }
            ColorRow("Primary", draft.primary) { onDraft(draft.copy(primary = it)) }
            ColorRow("Secondary", draft.secondary) { onDraft(draft.copy(secondary = it)) }
            ColorRow("Tertiary", draft.tertiary) { onDraft(draft.copy(tertiary = it)) }
            ColorRow("Background", draft.background) { onDraft(draft.copy(background = it)) }
            ColorRow("Surface", draft.surface) { onDraft(draft.copy(surface = it)) }
            MoreColors(draft, onDraft)
            MaterialTheme(colorScheme = io.nisfeb.talon.ui.theme.customScheme(draft)) {
                androidx.compose.material3.Surface(
                    color = MaterialTheme.colorScheme.background,
                    contentColor = MaterialTheme.colorScheme.onBackground,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Preview", style = MaterialTheme.typography.titleSmall)
                        androidx.compose.material3.Surface(
                            color = MaterialTheme.colorScheme.surface,
                            contentColor = MaterialTheme.colorScheme.onSurface,
                            shape = RoundedCornerShape(8.dp),
                        ) {
                            Column(Modifier.padding(8.dp)) {
                                Text("A message on a surface.")
                                Text(
                                    "a link, and a ~mention",
                                    color = draft.linkColor() ?: LINK_BLUE,
                                    textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline,
                                )
                                Text("Sent 2m ago", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            io.nisfeb.talon.ui.Button(onClick = {}) { Text("Primary") }
                            FilterChip(true, {}, { Text("Selected") })
                            Text("Tertiary", color = MaterialTheme.colorScheme.tertiary)
                        }
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                io.nisfeb.talon.ui.Button(onClick = onSave, enabled = draft.valid) { Text("Save and use") }
                TextButton(onClick = onCancel) { Text("Cancel") }
            }
        }
    }
}

/**
 * One widget's settings: whether it shows, how much it shows, and the
 * handful of things only it cares about.
 *
 * Order and size are not here. Those are spatial decisions and belong
 * on the page being arranged, where somebody can see what they are
 * doing; a pair of number fields in a settings list would be a worse
 * way to say the same thing.
 */
@Composable
private fun HomeWidgetRow(
    widget: io.nisfeb.talon.ui.HomeWidget,
    pinCandidates: List<Pair<String, String>>,
    onChange: (io.nisfeb.talon.ui.HomeWidget) -> Unit,
) {
    val kind = widget.kind
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    io.nisfeb.talon.ui.screens.title(kind),
                    style = MaterialTheme.typography.bodyMedium
                        .copy(fontWeight = FontWeight.Medium),
                    modifier = Modifier.weight(1f),
                )
                Switch(
                    checked = widget.visible,
                    onCheckedChange = { onChange(widget.copy(visible = it)) },
                )
            }

            if (widget.visible) {
                // The clock shows one thing, the calendar counts in
                // time rather than in rows, and the assistant reads no
                // count, so none of the three has a count.
                if (kind != io.nisfeb.talon.ui.HomeWidgetKind.CLOCK &&
                    kind != io.nisfeb.talon.ui.HomeWidgetKind.CALENDAR &&
                    kind != io.nisfeb.talon.ui.HomeWidgetKind.ASSISTANT
                ) {
                    Text(
                        "How many to show",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        io.nisfeb.talon.ui.HOME_COUNTS.forEach { n ->
                            FilterChip(
                                selected = widget.count == n,
                                onClick = { onChange(widget.copy(count = n)) },
                                label = { Text("$n") },
                            )
                        }
                    }
                }

                if (kind == io.nisfeb.talon.ui.HomeWidgetKind.CALENDAR) {
                    Text(
                        "How far ahead to look",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    androidx.compose.foundation.layout.FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        io.nisfeb.talon.ui.CalendarRange.entries.forEach { r ->
                            FilterChip(
                                selected = widget.calendarRange == r,
                                onClick = { onChange(widget.copy(calendarRange = r)) },
                                label = { Text(r.label) },
                            )
                        }
                    }
                }

                if (kind == io.nisfeb.talon.ui.HomeWidgetKind.STATUS && pinCandidates.isNotEmpty()) {
                    Text(
                        "Keep at the top",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        "Pinned people show whether or not they have said anything " +
                            "lately. That is usually the point of pinning them.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    androidx.compose.foundation.layout.FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        pinCandidates.forEach { (shipId, name) ->
                            val on = shipId in widget.pinned
                            FilterChip(
                                selected = on,
                                onClick = {
                                    val next = if (on) widget.pinned - shipId
                                    else widget.pinned + shipId
                                    onChange(widget.copy(pinned = next))
                                },
                                label = { Text(name) },
                                enabled = on || widget.pinned.size < io.nisfeb.talon.ui.HOME_PINNED_MAX,
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * The font text is set in, and its size. The font travels to the
 * owner's other devices (one they install is kept on their ship); the
 * size stays with this device, whose screen it is for.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun FontSection(uiSettings: io.nisfeb.talon.ui.UiSettings) {
    val fonts by uiSettings.fontSettings.collectAsState()
    val scale by uiSettings.fontScale.collectAsState()
    val repo = io.nisfeb.talon.ui.LocalFontRepo.current
    val status = repo?.status?.collectAsState()?.value
    val pick = io.nisfeb.talon.util.rememberAnyFilePicker()
    val scope = rememberCoroutineScope()
    var removing by remember { mutableStateOf<String?>(null) }
    // Why a picked file never reached the installer: it said nothing.
    var pickProblem by remember { mutableStateOf<String?>(null) }
    val files = repo?.files ?: io.nisfeb.talon.ui.FontFiles.default
    Text("Font", style = MaterialTheme.typography.bodyMedium)
    Text(
        "Set on all your devices. A font you add is kept on your Groundwire node, private to you, and your other devices fetch it. A .ttf or .otf put in talon/fonts on your node's grubbery is offered too.",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val choices = listOf<Pair<String?, String>>(
            null to "System",
            io.nisfeb.talon.ui.FontSettings.SERIF to "Serif",
            io.nisfeb.talon.ui.FontSettings.MONOSPACE to "Monospace",
        ) + fonts.families.map { it to it }
        choices.forEach { (family, label) ->
            // Each named in its own face, so the choice can be seen.
            val face = remember(fonts, family) { io.nisfeb.talon.ui.appFontFamily(fonts.copy(family = family), files) }
            FilterChip(
                selected = fonts.family == family,
                onClick = { uiSettings.setFontSettings(fonts.copy(family = family)) },
                label = { Text(label, fontFamily = face) },
            )
        }
    }
    if (repo != null) {
        TextButton(onClick = {
            scope.launch {
                pickProblem = null
                val f = runCatching { pick() }
                    .getOrElse { pickProblem = it.message ?: "The file could not be read."; null } ?: return@launch
                repo.install(f.bytes, f.displayName)
            }
        }) { Text("Add a font (.ttf or .otf)…") }
        fonts.families.forEach { family ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                val n = fonts.fonts.count { it.family == family }
                Text(
                    "$family · $n file${if (n == 1) "" else "s"}",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { removing = family }) { Text("Remove") }
            }
        }
        pickProblem?.let {
            Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
        } ?: status?.let {
            Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    removing?.let { family ->
        io.nisfeb.talon.ui.ConfirmDestructive(
            title = "Remove $family?",
            text = "It goes from all your devices and from your Groundwire node. To use it again, add the file again.",
            confirm = "Remove",
            dismiss = "Keep",
            onConfirm = { repo?.remove(family) },
            onDismiss = { removing = null },
        )
    }
    Spacer(Modifier.height(8.dp))
    Text("${if (io.nisfeb.talon.ui.isWholeWindowZoom) "Zoom" else "Text size"} · ${(scale * 100).toInt()}%", style = MaterialTheme.typography.bodyMedium)
    Text(
        "On this device only.",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    androidx.compose.material3.Slider(
        value = scale,
        onValueChange = { uiSettings.setFontScale(it) },
        valueRange = io.nisfeb.talon.ui.FONT_SCALE_MIN..io.nisfeb.talon.ui.FONT_SCALE_MAX,
        // One stop per step of the keyboard's Ctrl +/-.
        steps = kotlin.math.round((io.nisfeb.talon.ui.FONT_SCALE_MAX - io.nisfeb.talon.ui.FONT_SCALE_MIN) / io.nisfeb.talon.ui.FONT_SCALE_STEP).toInt() - 1,
        modifier = Modifier.fillMaxWidth(),
    )
}

/**
 * On a device whose notifications come only through the relay (iOS):
 * whether this one is on it, and the way on when it is not. The prompt
 * after signing in asks once; this is where the owner says yes later.
 */
@Composable
private fun PhoneNotificationsRow(config: RelayPanelConfig) {
    val ship = config.activePatp ?: return
    val shipUrl = config.activeShipUrl ?: return
    var from by remember(ship) { mutableStateOf(io.nisfeb.talon.notify.phoneNotifications(config.settings, ship)) }
    // Said, with the ship's name, by ShipNotificationsRow above.
    if (from == io.nisfeb.talon.notify.PhoneNotifications.Ship) return
    var asking by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Notifications on this ${io.nisfeb.talon.ui.iosDeviceName}", style = MaterialTheme.typography.bodyMedium)
            Text(
                when (from) {
                    io.nisfeb.talon.notify.PhoneNotifications.Ship -> "On: your Groundwire node tells this ${io.nisfeb.talon.ui.iosDeviceName} when something arrives."
                    io.nisfeb.talon.notify.PhoneNotifications.Relay -> "On: the relay tells this ${io.nisfeb.talon.ui.iosDeviceName} when something arrives."
                    io.nisfeb.talon.notify.PhoneNotifications.Off -> "Off: with the app closed, this ${io.nisfeb.talon.ui.iosDeviceName} hears nothing from your Groundwire node."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (from != io.nisfeb.talon.notify.PhoneNotifications.Ship) {
            TextButton(onClick = { asking = true }) { Text(if (from == io.nisfeb.talon.notify.PhoneNotifications.Off) "Turn on" else "Set up again") }
        }
    }
    if (asking) {
        io.nisfeb.talon.ui.NotificationSetupDialog(
            code = null,
            enroll = { c -> io.nisfeb.talon.notify.enrollDevice(config.client, config.settings, config.pushTokens, ship, shipUrl, c) },
            onDone = { asking = false; from = io.nisfeb.talon.notify.phoneNotifications(config.settings, ship) },
            onNotNow = { asking = false },
        )
    }
}

/** The unread count on the app icon (iOS), off until the owner turns it on. */
@Composable
internal fun AppIconBadgeRow(settings: io.nisfeb.talon.notify.RelaySettings) {
    val on by settings.badges.collectAsState()
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Unread count on the app icon", style = MaterialTheme.typography.bodyMedium)
            Text(
                "Messages that notified you: direct messages, mentions and replies. " +
                    "If no number shows, turn on Badges for Groundwire in the ${io.nisfeb.talon.ui.iosDeviceName}'s Settings, Notifications.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = on, onCheckedChange = { settings.setBadges(it) })
    }
}

/**
 * Where this device's notifications come from, first in Notifications and
 * naming the ship (sneagan: "make it more obvious and also name the ship";
 * the line sat inside the relay panel and said only "your own ship"), and
 * the owner's way to change it (manual only). Moved to the ship, it can go
 * back to the relay; back on the relay by choice, it can go to the ship
 * again, which Talon does the next time it connects. Nothing while the
 * device has never been on its ship's notifications.
 */
@Composable
internal fun ShipNotificationsRow(config: RelayPanelConfig) {
    val ship = config.activePatp ?: return
    val poke = config.shipPoke ?: return
    val scope = rememberCoroutineScope()
    var via by remember(ship) { mutableStateOf(config.settings.viaShipPush(ship)) }
    var declined by remember(ship) { mutableStateOf(config.settings.shipPushDeclined(ship)) }
    var backToShip by remember(ship) { mutableStateOf(false) }
    val device = if (io.nisfeb.talon.ui.isRelayNotificationSetupNeeded) "this ${io.nisfeb.talon.ui.iosDeviceName}" else "this device"
    val name = io.nisfeb.talon.ui.shipHandle(ship)
    val (title, body) = when {
        via -> "Notifications come from $name" to (
            if (io.nisfeb.talon.ui.isRelayNotificationSetupNeeded) {
                "Your Groundwire node sends them to $device itself, through its calling app. The Groundwire relay only hands them to Apple."
            } else {
                "Your Groundwire node sends them to $device itself, through its calling app. The Groundwire relay is not used."
            }
            )
        declined -> "Notifications come from the Groundwire relay" to
            "You chose the relay over $name's own notifications. Register $device with the relay below to get them from it."
        backToShip -> "Moving to $name's notifications" to
            "Groundwire moves $device the next time it starts, once a test notification from $name arrives."
        else -> return
    }
    val status by produceState<String?>(null, ship, via) {
        if (via) value = config.shipPushStatus?.invoke()?.let {
            io.nisfeb.talon.notify.shipPushStatusLine(it, config.settings.trunkDeviceIdFor(ship))
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 8.dp)) {
        Icon(
            Icons.Filled.Notifications,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(end = 12.dp),
        )
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold))
            Text(body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            status?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        when {
            via -> TextButton(onClick = {
                scope.launch {
                    io.nisfeb.talon.notify.leaveShipPush(ship, config.settings, poke)
                    via = false
                    declined = true
                }
            }) { Text("Use the relay") }
            declined -> TextButton(onClick = {
                config.settings.setShipPushDeclined(ship, false)
                declined = false
                backToShip = true
            }) { Text("Use my node") }
        }
    }
}

/**
 * Stickers settings: manage installed packs, import from Telegram, create a
 * custom pack, toggle sticker animation, and optionally set a device-local
 * Telegram Bot Token (used directly against api.telegram.org instead of the relay).
 */
@Composable
private fun StickersSection(uiSettings: UiSettings) {
    val stickerRepo = io.nisfeb.talon.urbit.LocalStickerRepo.current
    val openSheet = io.nisfeb.talon.ui.LocalStickerSheetOpener.current
    val animateStickers by uiSettings.animateStickers.collectAsState()
    val savedToken by uiSettings.telegramBotToken.collectAsState()
    var tokenInput by remember(savedToken) { mutableStateOf(savedToken) }
    var showToken by remember { mutableStateOf(false) }
    var showTokenField by remember(savedToken) { mutableStateOf(savedToken.isNotBlank()) }
    val packs = if (stickerRepo != null) {
        stickerRepo.packs.collectAsState(initial = emptyList()).value
    } else emptyList()
    val stickersByPack = if (stickerRepo != null) {
        stickerRepo.stickersByPack.collectAsState(initial = emptyMap()).value
    } else emptyMap()
    var pendingDeletePack by remember { mutableStateOf<io.nisfeb.talon.data.StickerPackEntity?>(null) }

    pendingDeletePack?.let { pack ->
        io.nisfeb.talon.ui.ConfirmDeleteStickerPackDialog(
            packTitle = pack.title,
            isOwned = stickerRepo?.isOwnedByUs(pack) == true,
            onConfirm = {
                stickerRepo?.launchUninstallPack(pack.packId)
            },
            onDismiss = { pendingDeletePack = null },
        )
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            "Stickers",
            style = MaterialTheme.typography.titleSmall,
        )
        Text(
            if (packs.isEmpty()) "No sticker packs installed yet."
            else "${packs.size} ${if (packs.size == 1) "pack" else "packs"} installed (synced across your devices).",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (stickerRepo != null) {
            val job by stickerRepo.jobState.collectAsState()
            io.nisfeb.talon.ui.StickerJobBanner(
                state = job,
                onDismiss = { stickerRepo.clearJobState() },
                onDismissDone = { stickerRepo.clearDoneJobState(it) },
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.horizontalScroll(rememberScrollState()),
            ) {
                Button(onClick = { openSheet(io.nisfeb.talon.ui.StickerSheetTarget.Manager) }) {
                    Text("Manage packs")
                }
                OutlinedButton(onClick = { openSheet(io.nisfeb.talon.ui.StickerSheetTarget.FromTelegramInput()) }) {
                    Text("Import from Telegram")
                }
                OutlinedButton(onClick = { openSheet(io.nisfeb.talon.ui.StickerSheetTarget.Creator()) }) {
                    Text("Create pack")
                }
            }
            if (packs.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    packs.forEach { pack ->
                        val count = stickersByPack[pack.packId]?.size ?: 0
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { openSheet(io.nisfeb.talon.ui.StickerSheetTarget.FromManifestUrl(pack.manifestUrl)) }
                                .padding(horizontal = 6.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            AsyncImage(
                                model = pack.coverUrl,
                                contentDescription = pack.title,
                                contentScale = ContentScale.Fit,
                                filterQuality = androidx.compose.ui.graphics.FilterQuality.Medium,
                                error = rememberVectorPainter(TalonIcons.BrokenImage),
                                modifier = Modifier.size(32.dp),
                            )
                            Column(Modifier.weight(1f)) {
                                Text(
                                    pack.title,
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    "$count sticker${if (count == 1) "" else "s"}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            DestructiveTextButton(onClick = { pendingDeletePack = pack }) {
                                Text("Delete")
                            }
                        }
                    }
                }
            }
        }
        FeatureToggleRow(
            label = "Animate stickers in chat",
            description = "Play animated GIF and WebP stickers automatically. Turn off to show the first frame only.",
            enabled = animateStickers,
            onChange = { uiSettings.setAnimateStickers(it) },
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                if (savedToken.isBlank()) "Telegram Bot Token (optional)" else "Telegram Bot Token (configured)",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = { showTokenField = !showTokenField }) {
                Text(if (showTokenField) "Hide" else if (savedToken.isBlank()) "Use own token" else "Edit")
            }
        }
        if (showTokenField) {
            Text(
                "Optional. Create a bot with @BotFather and paste its token here to import Telegram sticker packs directly without using the Groundwire relay. Kept only on this device and never synced.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                value = tokenInput,
                onValueChange = { tokenInput = it },
                label = { Text("Bot token") },
                placeholder = { Text("123456:ABC-DEF...") },
                singleLine = true,
                visualTransformation = if (showToken) VisualTransformation.None else PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { uiSettings.setTelegramBotToken(tokenInput.trim()) },
                    enabled = tokenInput.trim() != savedToken,
                ) {
                    Text("Save token")
                }
                OutlinedButton(onClick = { showToken = !showToken }) {
                    Text(if (showToken) "Hide" else "Reveal")
                }
                if (savedToken.isNotBlank()) {
                    TextButton(onClick = {
                        tokenInput = ""
                        uiSettings.setTelegramBotToken("")
                    }) {
                        Text("Clear")
                    }
                }
            }
        }
    }
}

@Composable
internal fun DesktopMicrophoneSection(
    uiSettings: UiSettings,
    micPicker: io.nisfeb.talon.ui.DesktopMicPicker = io.nisfeb.talon.ui.LocalDesktopMicPicker.current,
) {
    val selected by uiSettings.desktopMicDevice.collectAsState()
    val scope = rememberCoroutineScope()
    var devices by remember { mutableStateOf<List<String>>(emptyList()) }
    var loaded by remember { mutableStateOf(false) }
    var expanded by remember { mutableStateOf(false) }

    androidx.compose.runtime.LaunchedEffect(micPicker) {
        devices = runCatching { micPicker.listDevices() }.getOrDefault(emptyList())
        loaded = true
    }

    val label = when {
        selected.isBlank() -> "System default"
        !loaded || selected in devices -> selected
        else -> "$selected (unavailable — using system default)"
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            "Microphone",
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
        )
        Text(
            "Input device used for built-in voice dictation on this computer. Falls back to the system default if unplugged.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Box {
            OutlinedButton(
                onClick = {
                    expanded = true
                    scope.launch {
                        devices = runCatching { micPicker.listDevices() }.getOrDefault(emptyList())
                        loaded = true
                    }
                },
            ) {
                Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            DropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false },
            ) {
                DropdownMenuItem(
                    text = {
                        Text(
                            if (selected.isBlank()) "System default (selected)" else "System default",
                        )
                    },
                    onClick = {
                        uiSettings.setDesktopMicDevice("")
                        expanded = false
                    },
                )
                devices.forEach { name ->
                    DropdownMenuItem(
                        text = {
                            Text(if (selected == name) "$name (selected)" else name)
                        },
                        onClick = {
                            uiSettings.setDesktopMicDevice(name)
                            expanded = false
                        },
                    )
                }
            }
        }
    }
}
