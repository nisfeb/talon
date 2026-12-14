package io.nisfeb.talon.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import io.nisfeb.talon.ui.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import io.nisfeb.talon.ui.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import io.nisfeb.talon.ui.Switch
import androidx.compose.material3.Text
import io.nisfeb.talon.ui.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.nisfeb.talon.ai.AiFeature
import io.nisfeb.talon.ai.AiProfile
import io.nisfeb.talon.ai.AiProvider
import io.nisfeb.talon.ai.ARMILLARY_PROVIDER
import io.nisfeb.talon.ai.REINS_PROVIDER
import io.nisfeb.talon.ai.ModelInfo
import io.nisfeb.talon.ai.ModelRef
import io.nisfeb.talon.ai.AiSettings
import io.nisfeb.talon.ai.AiSettingsRepository
import io.nisfeb.talon.ai.AiSpend
import io.nisfeb.talon.ai.profile
import io.nisfeb.talon.ai.FeatureSetting
import io.nisfeb.talon.util.runSuspendCatching
import io.nisfeb.talon.ai.ProviderKind
import io.nisfeb.talon.ai.without
import io.nisfeb.talon.armillary.Account
import io.nisfeb.talon.armillary.ArmillaryAvailability
import io.nisfeb.talon.armillary.ArmillaryRepo
import io.nisfeb.talon.armillary.Checkout
import io.nisfeb.talon.armillary.DeleteAnswer
import io.nisfeb.talon.armillary.Deletion
import io.nisfeb.talon.armillary.Inference
import io.nisfeb.talon.armillary.LEO_KEY_NOTE
import io.nisfeb.talon.armillary.LEO_STEPS
import io.nisfeb.talon.armillary.LeoSetup
import io.nisfeb.talon.armillary.leoSetup
import io.nisfeb.talon.armillary.LedgerRow
import io.nisfeb.talon.armillary.Payment
import io.nisfeb.talon.armillary.Plan
import io.nisfeb.talon.armillary.money
import io.nisfeb.talon.armillary.keyProblemLine
import io.nisfeb.talon.reins.ReinsAiRepo
import io.nisfeb.talon.reins.ReinsAvailability
import io.nisfeb.talon.orrery.DecideSettings
import io.nisfeb.talon.orrery.OrreryAvailability
import io.nisfeb.talon.orrery.OrreryRepo
import io.nisfeb.talon.orrery.RungStatus
import kotlinx.serialization.json.put
import io.nisfeb.talon.ui.icons.TalonIcons
import io.nisfeb.talon.ui.isAssistantSupported
import io.nisfeb.talon.ui.isCallRecordingSupported
import io.nisfeb.talon.ui.isQuickDictationSupported
import io.nisfeb.talon.ui.isOnDeviceAiFeatureSupported
import io.nisfeb.talon.ui.isOnDeviceAiSupported
import io.nisfeb.talon.ui.isTouchPrimary
import io.nisfeb.talon.urbit.isValidPatp
import io.nisfeb.talon.util.nowMs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/**
 * Settings > AI: Armillary-only (docs/superpowers/specs/2026-10-16-armillary-only-design.md).
 * The Armillary card, a link to Armillary's own page for anyone who
 * wants to pick models or bring a key, and one switch per feature. A
 * payment turns them all on; until there is credit and a key, each says
 * so. sneagan, 2026-10-16: "the easiest case needs to be paying a few
 * bucks which should just turn everything on and call it a day."
 */
@Composable
fun AiSettingsSection(
    aiSettings: AiSettingsRepository,
    orrery: OrreryRepo?,
    armillary: ArmillaryRepo? = null,
    /** Ship pages open in the app, signed in; a test's own. */
    inApp: Boolean = io.nisfeb.talon.ui.isUrbWebViewSupported,
    /** Reins on the ship, for using `%reins` harnesses instead of Armillary when installed. */
    reins: ReinsAiRepo? = null,
) {
    val uri = LocalUriHandler.current
    val shipUrl = io.nisfeb.talon.ui.LocalShipUrl.current
    val scope = rememberCoroutineScope()
    val cfg by aiSettings.state.collectAsState()
    val profile = cfg.profile()
    val spend by AiSpend.month.collectAsState()
    LaunchedEffect(Unit) { AiSpend.load() }
    val noAccount = remember { MutableStateFlow<Account?>(null) }
    val account by (armillary?.account ?: noAccount).collectAsState()
    val noDeletion = remember { MutableStateFlow<Deletion?>(null) }
    val deletion by (armillary?.deletion ?: noDeletion).collectAsState()
    val noInference = remember { MutableStateFlow<Inference?>(null) }
    val inference by (armillary?.inference ?: noInference).collectAsState()
    val noReinsAvail = remember { MutableStateFlow(ReinsAvailability.UNKNOWN) }
    val reinsAvailability by (reins?.availability ?: noReinsAvail).collectAsState()
    val noReinsModels = remember { MutableStateFlow<List<ModelInfo>>(emptyList()) }
    val liveReinsModels by (reins?.models ?: noReinsModels).collectAsState()
    val noReinsBusy = remember { MutableStateFlow(false) }
    val reinsRefreshing by (reins?.refreshing ?: noReinsBusy).collectAsState()
    val noReinsErr = remember { MutableStateFlow<String?>(null) }
    val reinsError by (reins?.error ?: noReinsErr).collectAsState()
    // Always from the settings as they are now, not as this screen last drew them.
    fun edit(change: (AiProfile) -> AiProfile) = aiSettings.setProfile(change(aiSettings.state.value.profile()))
    fun setOn(f: AiFeature, on: Boolean) =
        edit { p -> p.copy(features = p.features + (f to (p.features[f] ?: FeatureSetting()).copy(on = on))) }
    val row = profile.armillary()
    val reinsRow = profile.reins()
    val usingReins = profile.usingReins()
    val offeredReinsModels = if (reinsAvailability == ReinsAvailability.ABSENT) emptyList() else liveReinsModels.ifEmpty { reinsRow?.models.orEmpty() }
    val showReins = reinsAvailability == ReinsAvailability.PRESENT || reinsRow != null

    Heading("Armillary")
    Quiet(armillaryIntro(io.nisfeb.talon.ui.isArmillaryPurchaseSupported))
    if (profile.ownKeysDropped) Row(verticalAlignment = Alignment.CenterVertically) {
        Quiet("Your own AI keys are no longer used. To use your own provider, manage models in Armillary.", error = true)
        TextButton(onClick = { edit { it.copy(ownKeysDropped = false) } }) { Text("OK") }
    }
    deletion?.let { Quiet(deletionLine(it)) }
    if (row == null) {
        // Nothing reaches the vendor before this press: the ship meets it
        // when the owner asks to buy, not when they look.
        val connect = {
            edit { it.copy(providers = it.providers + AiProvider(ARMILLARY_PROVIDER, ProviderKind.Armillary, ProviderKind.Armillary.label)) }
            armillary?.setUpDevice(io.nisfeb.talon.ui.platformLabel)
            Unit
        }
        if (io.nisfeb.talon.ui.isArmillaryPurchaseSupported) StartWithArmillary(onStart = connect)
        else {
            // No buying here, and no pointing anywhere to buy (the store's
            // rule): a ship that already has Armillary connects this device.
            Quiet("AI in Groundwire runs through Armillary on your Groundwire node. Connect this device to use what your node already has.")
            OutlinedButton(enabled = armillary != null, onClick = connect) { Text("Connect this device") }
        }
    } else {
        OutlinedCard(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    io.nisfeb.talon.ui.ArmillaryLogo()
                    Text(row.label, style = MaterialTheme.typography.bodyLarge)
                }
                ArmillaryLines(row, armillary)
            }
        }
    }
    armillary?.pageUrl?.let { page ->
        // In the app, signed in: the browser asked for the access key.
        val openModels = if (shipUrl != null) io.nisfeb.talon.ui.rememberShipPage(shipUrl, page, "Armillary", inApp) else ({ uri.openUri(page) })
        TextButton(onClick = openModels) { Text("Manage models in Armillary") }
        Quiet("Pick your own models, or use your own provider key, on Armillary's page on your Groundwire node.")
    }

    // ── Reins (optional ship AI backend when %reins is installed) ──
    if (showReins) {
        Spacer(Modifier.height(12.dp))
        HorizontalDivider()
        Heading("Reins")
        OutlinedCard(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        when {
                            reinsAvailability == ReinsAvailability.ABSENT -> "Reins · Not installed on this node"
                            usingReins -> "Reins · Active backend"
                            else -> "Reins · Available on your node"
                        },
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Medium,
                    )
                    if (reins != null) {
                        TextButton(
                            enabled = !reinsRefreshing,
                            onClick = { scope.launch { reins.refresh() } },
                        ) { Text(if (reinsRefreshing) "Checking…" else "Refresh") }
                    }
                }
                val summary = when {
                    reinsAvailability == ReinsAvailability.ABSENT -> "%reins is not installed on this Groundwire node. Switch back to Armillary here, or switch to a node with %reins."
                    reinsAvailability == ReinsAvailability.SIGNED_OUT -> "Sign in to your Groundwire node to reach %reins harnesses."
                    reinsRefreshing && offeredReinsModels.isEmpty() -> "Checking %reins harnesses on your fleet…"
                    offeredReinsModels.isEmpty() -> "%reins is installed on your node, but no active harness is currently online."
                    else -> {
                        val hosts = reins?.onlineHostCount() ?: 0
                        val hostSuffix = if (hosts > 0) " across $hosts active online host" + (if (hosts == 1) "" else "s") else ""
                        "${offeredReinsModels.size} models available$hostSuffix."
                    }
                }
                Quiet(summary)
                reinsError?.let { Quiet(it, error = true) }

                if (usingReins) {
                    val selectedId = profile.defaultModel?.model?.takeIf { it.isNotBlank() }
                        ?: offeredReinsModels.firstOrNull()?.id.orEmpty()
                    val selectedLabel = offeredReinsModels.firstOrNull { it.id == selectedId }?.name
                        ?: selectedId.ifBlank { "Choose model" }
                    var modelMenuOpen by remember { mutableStateOf(false) }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        androidx.compose.foundation.layout.Box {
                            OutlinedButton(
                                enabled = offeredReinsModels.isNotEmpty(),
                                onClick = { modelMenuOpen = true },
                            ) {
                                Text(selectedLabel, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            DropdownMenu(expanded = modelMenuOpen, onDismissRequest = { modelMenuOpen = false }) {
                                offeredReinsModels.forEach { m ->
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                m.name.ifBlank { m.id },
                                                fontWeight = if (m.id == selectedId) FontWeight.SemiBold else FontWeight.Normal,
                                            )
                                        },
                                        onClick = {
                                            modelMenuOpen = false
                                            edit { p ->
                                                val updatedRow = (p.reins() ?: AiProvider(REINS_PROVIDER, ProviderKind.Reins, ProviderKind.Reins.label))
                                                    .copy(baseUrl = shipUrl, models = offeredReinsModels)
                                                val nextProviders = p.providers.filterNot { it.id == REINS_PROVIDER } + updatedRow
                                                p.copy(providers = nextProviders, defaultModel = ModelRef(REINS_PROVIDER, m.id))
                                            }
                                        },
                                    )
                                }
                            }
                        }
                        TextButton(onClick = { edit { it.copy(defaultModel = null) } }) {
                            Text("Use Armillary")
                        }
                    }
                } else {
                    Button(
                        enabled = offeredReinsModels.isNotEmpty(),
                        onClick = {
                            val firstModel = offeredReinsModels.firstOrNull()?.id.orEmpty()
                            edit { p ->
                                val nextRow = (p.reins() ?: AiProvider(REINS_PROVIDER, ProviderKind.Reins, ProviderKind.Reins.label))
                                    .copy(baseUrl = shipUrl, models = offeredReinsModels)
                                val nextProviders = p.providers.filterNot { it.id == REINS_PROVIDER } + nextRow
                                p.copy(providers = nextProviders, defaultModel = ModelRef(REINS_PROVIDER, firstModel))
                            }
                        },
                    ) { Text("Use Reins models") }
                }
                Quiet("Runs Assistant text chat and Catch-up through %reins harnesses on your fleet instead of Armillary. Groundwire's in-app tools are not available on Reins, and call transcripts still use Armillary.")
            }
        }
    }

    // ── Features ───────────────────────────────────────────────
    Spacer(Modifier.height(12.dp))
    HorizontalDivider()
    Heading("Features")
    // Why a feature that is on does nothing yet, in one line, or null.
    val waiting: String? = when {
        row == null -> if (io.nisfeb.talon.ui.isArmillaryPurchaseSupported) "Top up to turn on." else "Connect this device to turn on."
        // A ship that is its own vendor on its own key pays nothing, and its zero balance is no reason.
        inference?.free != true && account?.hasView == true && account!!.balanceMicro <= 0 -> if (io.nisfeb.talon.ui.isArmillaryPurchaseSupported) "Top up to turn on." else "No credit on your Armillary account."
        row.apiKey.isBlank() -> "Waiting on this device's key from your Groundwire node."
        else -> null
    }
    val chatWaiting: String? = if (usingReins) {
        when {
            reinsAvailability == ReinsAvailability.ABSENT -> "%reins is not installed on this Groundwire node."
            reinsAvailability == ReinsAvailability.SIGNED_OUT -> "Sign in to your Groundwire node to reach %reins."
            offeredReinsModels.isEmpty() -> "No Reins harness is currently online."
            else -> null
        }
    } else {
        waiting
    }
    @Composable
    fun Paid(f: AiFeature, title: String, line: String, reason: String? = waiting) = FeatureRow(
        title, line, on = profile.isOn(f), spent = spend[f.name], onSwitch = { setOn(f, it) },
    ) { reason?.let { Quiet(it) } }
    Paid(AiFeature.CatchUp, "Catch-up", "Offers a summary when you open a chat with unread messages. Those messages go to the model when you tap it.", reason = chatWaiting)
    if (isAssistantSupported) Paid(
        AiFeature.Assistant, "Assistant",
        assistantLine(isQuickDictationSupported),
        reason = chatWaiting,
    )
    // Where a party line can be recorded: there is nothing to transcribe elsewhere.
    if (isCallRecordingSupported) Paid(AiFeature.Transcription, "Call transcripts", "Writes recorded calls and party lines up as text, through Armillary's speech model.", reason = waiting)
    // The on-device index: search by meaning, topics and highlights. No credit needed.
    if (isOnDeviceAiSupported) AiSettings.Feature.values()
        .filter { !it.requiresCloudKey && isOnDeviceAiFeatureSupported(it) }
        .forEach { feature ->
            FeatureRow(feature.label, feature.description, on = aiFeatureEnabled(cfg, feature), spent = null, onSwitch = { aiSettings.setFeature(feature, it) })
        }
}

/**
 * Settings > Orrery: what Orrery is, in words for anyone, and one switch
 * for every device, off until the owner turns it on. On, every device
 * reads its own calls and status lines for Orrery, each under a key it
 * makes for itself ([settleOrreryGate]); the rest is the ship's, set on
 * Orrery's own page, which one row opens. Off, nothing of Orrery runs in
 * Talon, and turning it off stops the ship's own reading and writing too
 * ([OrreryRepo.switchOff]).
 */
@Composable
fun OrrerySettingsSection(
    aiSettings: AiSettingsRepository,
    orrery: OrreryRepo?,
    /** Orrery's page opens in the app, signed in; a test's own. */
    inApp: Boolean = io.nisfeb.talon.ui.isUrbWebViewSupported,
    /** The owner's clock, from the 12 or 24 hour setting. */
    twentyFourHour: Boolean = false,
) {
    val scope = rememberCoroutineScope()
    val cfg by aiSettings.state.collectAsState()
    val noDecide = remember { MutableStateFlow(DecideSettings()) }
    val noShip = remember { MutableStateFlow(OrreryAvailability.UNKNOWN) }
    val decide by (orrery?.decide?.settings ?: noDecide).collectAsState()
    val availability by (orrery?.availability ?: noShip).collectAsState()
    val spend by AiSpend.month.collectAsState()
    LaunchedEffect(Unit) { AiSpend.load() }
    val profile = cfg.profile()
    fun edit(change: (AiProfile) -> AiProfile) = aiSettings.setProfile(change(aiSettings.state.value.profile()))
    val on = profile.orrery == true
    val orreryHere = orrery != null && availability == OrreryAvailability.PRESENT
    // A ship without Orrery has nothing to turn on: turned on, the page
    // was a row of greyed-out switches.
    val missing = !on && orrery != null && availability == OrreryAvailability.MISSING
    var busy by remember { mutableStateOf(false) }
    var confirmOff by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }

    // Off: what it reads, then one obvious button that allows it; consent
    // comes before the button, not folded under it. On: a switch to turn
    // it off again, which asks first, with the account folded away.
    if (!on) {
        if (!missing) OrreryAbout(folded = false)
        io.nisfeb.talon.ui.Button(
            enabled = !busy && !missing,
            onClick = { note = null; edit { it.copy(orrery = true) } },
        ) { Text("Enable Groundwire Assistant") }
        Quiet(
            if (missing) "The assistant (Orrery) is not on your Groundwire node. Install it from the Apps page."
            else "A private notebook about your life, kept on your own Groundwire node. Off, for all your devices.",
        )
    } else {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Groundwire Assistant", style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold))
                Quiet(if (busy) "Turning it off." else "On, for all your devices.")
            }
            Switch(
                checked = true,
                enabled = !busy,
                onCheckedChange = { want -> note = null; if (!want) confirmOff = true },
            )
        }
        OrreryAbout(folded = true)
    }
    note?.let { Quiet(it, error = true) }
    if (confirmOff) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { confirmOff = false },
            title = { Text("Turn the assistant off?") },
            text = {
                Text(
                    "On all your devices, Groundwire stops reading and sending, and your Groundwire node stops reading your chats " +
                        "and email and writing your brief. Each device's key to Orrery is taken back. What Orrery " +
                        "already wrote down stays on your node until you delete it there.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmOff = false
                    busy = true
                    scope.launch {
                        val off = { edit { it.copy(orrery = false) }; Unit }
                        val missed = orrery?.switchOff(after = off) ?: run { off(); emptyList() }
                        note = missed.takeIf { it.isNotEmpty() }?.let {
                            "Orrery is off, but your Groundwire node did not confirm it stopped ${it.joinToString(" and ")}. Check Orrery's own settings on your node."
                        }
                        busy = false
                    }
                }) { Text("Turn off") }
            },
            dismissButton = { TextButton(onClick = { confirmOff = false }) { Text("Keep it on") } },
        )
    }
    if (!on) return

    Spacer(Modifier.height(12.dp))
    HorizontalDivider()
    if (orrery == null) Quiet("Sign in to a Groundwire node to set Orrery up.")
    if (orrery != null) ReadingRow(orrery, orreryHere, spend[AiFeature.OrreryTriage.name])
    if (orrery != null && orreryHere) EveningReminderRow(orrery)
    if (orrery != null && orreryHere) PauseProactiveRow(orrery, twentyFourHour)
    Spacer(Modifier.height(12.dp))
    HorizontalDivider()
    // Until the owner flips it here, the decision model is what this device had.
    DecisionRow(profile, profile.jev ?: decide.on, spend[AiSpend.JEV]) { v -> edit { it.copy(jev = v) } }
    if (orrery != null && orreryHere) MoreOrreryRow(orrery, inApp)
}

/**
 * When the ship reminds the owner to do the evening review (orrery 130's
 * rhythm review_at): a time, or never. It is the ship's, so every phone
 * follows it; the desktop gets no reminder of its own ([isShipNoticeSupported]).
 */
@Composable
private fun EveningReminderRow(orrery: OrreryRepo) {
    val version by orrery.version.collectAsState()
    if ((version ?: 0) < io.nisfeb.talon.orrery.EVENING_VERSION) return
    val scope = rememberCoroutineScope()
    var at by remember { mutableStateOf<String?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    var menu by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { orrery.reviewAt().onSuccess { at = it }.onFailure { problem = "Your Groundwire node did not say when it reminds you." } }
    Spacer(Modifier.height(12.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Evening review reminder", style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold))
            Quiet(
                when {
                    at == null && problem != null -> ""
                    at == null -> "Asking your Groundwire node…"
                    at == "" -> "Off. You can still open the review from Home or Orrery."
                    io.nisfeb.talon.ui.isShipNoticeSupported -> "Each evening at $at, when there is something to organize."
                    else -> "Your phone is reminded each evening at $at, when there is something to organize."
                },
            )
            problem?.let { Quiet(it, error = true) }
        }
        androidx.compose.foundation.layout.Box {
            TextButton(enabled = at != null, onClick = { menu = true }) { Text(if (at.isNullOrEmpty()) "Set" else "Change") }
            androidx.compose.material3.DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                for (choice in REMINDER_TIMES + "") {
                    androidx.compose.material3.DropdownMenuItem(
                        text = { Text(if (choice == "") "Off" else choice) },
                        onClick = {
                            menu = false
                            problem = null
                            val was = at
                            at = choice
                            scope.launch { orrery.setReviewAt(choice).onFailure { at = was; problem = "Your Groundwire node did not take the new time." } }
                        },
                    )
                }
            }
        }
    }
}

/** The times offered for the evening reminder; orrery's own default is 20:00. */
private val REMINDER_TIMES = listOf("18:00", "19:00", "19:30", "20:00", "20:30", "21:00", "21:30", "22:00")

/**
 * Quick pause for proactive Orrery work (orrery 157, POST /api/pause):
 * suppresses briefs, nudges, evening review, and generator passes for 2 h or 8 h
 * (resuming automatically) while keeping passive readers active. Reads and writes
 * through [OrreryRepo.pause] so Settings and the Orrery section stay in sync.
 */
@Composable
private fun PauseProactiveRow(orrery: OrreryRepo, twentyFourHour: Boolean) {
    val version by orrery.version.collectAsState()
    if ((version ?: 0) < io.nisfeb.talon.orrery.PROACTIVE_VERSION) return
    val scope = rememberCoroutineScope()
    val pause by orrery.pause.collectAsState()
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    val clock by androidx.compose.runtime.produceState(io.nisfeb.talon.util.nowMs()) {
        while (true) { kotlinx.coroutines.delay(60_000L); value = io.nisfeb.talon.util.nowMs() }
    }
    LaunchedEffect(Unit) {
        orrery.refreshPause().onFailure { problem = "Your Groundwire node did not say whether Orrery is paused." }
    }
    val pauseLine = remember(pause, clock, twentyFourHour) {
        io.nisfeb.talon.orrery.pauseStatusLine(pause, clock, kotlinx.datetime.TimeZone.currentSystemDefault(), twentyFourHour = twentyFourHour)
    }
    Spacer(Modifier.height(12.dp))
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Pause Orrery", style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold))
        val statusText = when {
            pauseLine != null -> "$pauseLine. Briefs, nudges, evening review and generator passes are held; passive readers stay on."
            pause != null -> "Active. Pause for 2 or 8 hours to hold briefs, nudges, evening review and generator passes; resumes automatically."
            problem != null -> ""
            else -> "Asking your Groundwire node…"
        }
        if (statusText.isNotEmpty()) Quiet(statusText)
        problem?.let { Quiet(it, error = true) }
        @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (hours in listOf(2, 8)) {
                TextButton(
                    enabled = !busy,
                    onClick = {
                        busy = true
                        problem = null
                        scope.launch {
                            orrery.pauseFor(hours).onFailure { problem = io.nisfeb.talon.orrery.readProblemSentence(it) }
                            busy = false
                        }
                    },
                ) { Text("Pause $hours h") }
            }
            if (pauseLine != null) {
                TextButton(
                    enabled = !busy,
                    onClick = {
                        busy = true
                        problem = null
                        scope.launch {
                            orrery.resumeProactive().onFailure { problem = io.nisfeb.talon.orrery.readProblemSentence(it) }
                            busy = false
                        }
                    },
                ) { Text("Resume") }
            }
        }
    }
}

/** What Orrery is and what turning it on allows: shown whole before it is on, folded until asked for after. */
@Composable
private fun OrreryAbout(folded: Boolean) {
    var open by remember { mutableStateOf(false) }
    if (folded) {
        TextButton(onClick = { open = !open }) {
            Text(if (open) "What it reads and keeps \u25B4" else "What it reads and keeps \u25BE")
        }
        if (!open) return
    }
    Text(
        "Orrery is a private notebook about your life, kept on your own Groundwire node. When it is on, Groundwire and your node " +
            "notice things that matter in your conversations, like where someone is, a plan you made, or something " +
            "a friend is going through, and write them down in Orrery. Orrery then helps you keep track: it can " +
            "remind you, write you a daily brief, and suggest things to do.",
        style = MaterialTheme.typography.bodyMedium,
    )
    Text("Turning it on lets:", style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold))
    listOf(
        // Orrery 58 turned every reader on from the start, and its chat
        // reader reads every DM until some are picked: "the chats you
        // choose" undersold what the switch allows.
        "Your node read your chats and email: every direct message unless you pick which ones, the group " +
            "channels you pick, and your mail. You can turn each of these off in Orrery's own settings on your node.",
        "Groundwire read your calls and your contacts' status lines on each of your devices, and share your contacts " +
            "and, if you allow it, where you are.",
        "An AI model do the reading. Groundwire reads on this device. Your node reads with the models your Armillary " +
            "vendor picks, which keep nothing, unless you choose others in Orrery's own settings.",
        "Orrery keep what it finds on your node. It is not sent to the makers of Groundwire or anyone else.",
        "Orrery suggest things like a calendar entry or a message. Nothing is done until you approve it " +
            "under Actions.",
    ).forEach { Text("\u2022 $it", style = MaterialTheme.typography.bodyMedium) }
    Quiet(
        "Turning it off stops all of it, on every device: Groundwire stops reading and sending, your node stops " +
            "reading your chats and email and writing your brief, and Orrery disappears from Groundwire. What Orrery " +
            "already wrote down stays on your node until you delete it there.",
    )
}


@Composable
private fun Heading(text: String) {
    Text(text, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold), modifier = Modifier.padding(top = 4.dp))
}

@Composable
internal fun Quiet(text: String, error: Boolean = false) {
    if (text.isBlank()) return
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

// ── Armillary ──────────────────────────────────────────────────────

/** What this device reads with, and its download where it needs one. */
@Composable
private fun DeviceModelLine(orrery: OrreryRepo?) {
    val scope = rememberCoroutineScope()
    val noModel = remember { MutableStateFlow<Pair<String, RungStatus>?>(null) }
    val noProgress = remember { MutableStateFlow<Float?>(null) }
    val model by (orrery?.model ?: noModel).collectAsState()
    val download by (orrery?.download ?: noProgress).collectAsState()
    var note by remember { mutableStateOf<String?>(null) }
    Quiet("Runs on this device. Nothing it reads leaves it.")
    if (orrery != null) Quiet(
        when {
            model == null -> "Checking this device."
            model!!.second == RungStatus.Ready -> "Reads with ${model!!.first}."
            model!!.second is RungStatus.NeedsDownload ->
                "${model!!.first} can read here after a download of about ${(model!!.second as RungStatus.NeedsDownload).bytes / 1_000_000} MB."
            else -> (model!!.second as RungStatus.Unavailable).reason
        },
    )
    if (orrery != null && model?.second is RungStatus.NeedsDownload) {
        if (download != null) LinearProgressIndicator(progress = { download!! }, modifier = Modifier.fillMaxWidth())
        else TextButton(onClick = { scope.launch { orrery.prepareModel().onFailure { note = it.message ?: "The download did not finish." } } }) { Text("Download the model") }
    }
    note?.let { Quiet(it, error = true) }
    if (orrery != null) LaunchedEffect(orrery) { orrery.refreshModel() }
}

/**
 * Armillary's card: no address, no key, because the ship holds both.
 * What it has instead is a balance, what the plans cost, and the two
 * buttons that turn money into credit on the vendor's ledger.
 */
@Composable
private fun ArmillaryLines(p: AiProvider, repo: ArmillaryRepo?) {
    val scope = rememberCoroutineScope()
    val uri = LocalUriHandler.current
    val noWhere = remember { MutableStateFlow(ArmillaryAvailability.UNKNOWN) }
    val noAccount = remember { MutableStateFlow<Account?>(null) }
    val noPlans = remember { MutableStateFlow<List<Plan>>(emptyList()) }
    val noInference = remember { MutableStateFlow<Inference?>(null) }
    val noBusy = remember { MutableStateFlow(false) }
    val where by (repo?.availability ?: noWhere).collectAsState()
    val account by (repo?.account ?: noAccount).collectAsState()
    val plans by (repo?.plans ?: noPlans).collectAsState()
    val inference by (repo?.inference ?: noInference).collectAsState()
    val refreshing by (repo?.refreshing ?: noBusy).collectAsState()
    val noPayment = remember { MutableStateFlow<Payment?>(null) }
    val payment by (repo?.payment ?: noPayment).collectAsState()
    val noAsking = remember { MutableStateFlow<Long?>(null) }
    val asking by (repo?.asking ?: noAsking).collectAsState()
    val noProblem = remember { MutableStateFlow<String?>(null) }
    val settingUp by (repo?.settingUp ?: noBusy).collectAsState()
    val keyProblem by (repo?.keyProblem ?: noProblem).collectAsState()
    val noLocal = remember { MutableStateFlow(false) }
    val noPublicUrl by (repo?.noPublicUrl ?: noLocal).collectAsState()
    val checkProblem by (repo?.error ?: noProblem).collectAsState()
    // The ship is its own vendor on its own key (armillary 34): it pays
    // nothing, so its zero balance is no reason, and there is nothing to buy.
    val free = inference?.free == true
    var more by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    var buying by remember { mutableStateOf(false) }
    var subscribing by remember { mutableStateOf<Plan?>(null) }
    var confirmCancel by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var changingVendor by remember { mutableStateOf(false) }
    var history by remember { mutableStateOf(false) }
    var leo by remember { mutableStateOf(false) }
    var vendorTyped by remember { mutableStateOf("") }
    val here = repo != null && where == ArmillaryAvailability.PRESENT
    // An error surface sent the person here to top up: open the sheet
    // for them, once, and forget the ask. Whenever it is asked, not only
    // on arriving: the Top up under orrery's status asks from this screen.
    val topUpAsked by AiSettings.pendingTopUp.collectAsState()
    LaunchedEffect(topUpAsked) {
        if (topUpAsked) {
            AiSettings.pendingTopUp.value = false
            buying = true
        }
    }

    /** Open a checkout and send the person to it. */
    fun buy(rail: String, plan: String?, amountMicro: Long?) {
        val r = repo ?: return
        note = null
        // The repo carries the checkout, says it is being asked for
        // ([ArmillaryRepo.asking]) and watches it; this only opens the
        // page. With none yet, the payment line says so. A browser that
        // would not open it is said, with the page's button below.
        scope.launch {
            r.topUp(rail, plan, amountMicro)
                .onSuccess { url ->
                    url?.let {
                        runCatching { uri.openUri(it) }
                            .onSuccess { io.nisfeb.talon.util.Log.i("Armillary", "checkout: page handed to the browser") }
                            .onFailure { e -> io.nisfeb.talon.util.Log.w("Armillary", "checkout: the browser refused the page: ${e.message}"); note = BROWSER_DID_NOT_OPEN to true }
                    }
                }
                .onFailure { note = keyProblemLine(it) to true }
        }
    }
    val row = account?.checkouts?.firstOrNull { payment?.nonce?.isNotBlank() == true && it.nonce == payment?.nonce }
    val ordering = orderingShut(asking, payment, row)

    // Said only when something is wrong: an app that answers needs no line.
    when (where) {
        ArmillaryAvailability.PRESENT -> Unit
        ArmillaryAvailability.MISSING -> Quiet("Armillary is not on your Groundwire node. Install it from the Apps page.")
        ArmillaryAvailability.SIGNED_OUT -> Quiet("Signed out of your Groundwire node.")
        ArmillaryAvailability.UNKNOWN -> {
            Quiet("Checking your Groundwire node.")
            // Why it is still checking, where a check failed.
            checkProblem?.let { Quiet(it, error = true) }
        }
    }
    if (where == ArmillaryAvailability.MISSING) Quiet("Armillary is published by ~ricsul-bilwyt, the same as Orrery and the Calendar.")
    account?.let { a ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            val vendor = a.vendor.ifBlank { "no vendor yet" }
            Text(
                when {
                    free -> "Your own inference on $vendor. Nothing is charged."
                    !a.hasView -> "Account with $vendor"
                    a.balanceMicro <= 0 -> "No credit with $vendor"
                    else -> money(a.balanceMicro) + " credit with " + vendor
                },
                style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f, fill = false),
            )
            TextButton(enabled = here, onClick = { changingVendor = !changingVendor; vendorTyped = "" }) { Text("Change vendor") }
        }
        if (changingVendor) {
            OutlinedTextField(
                value = vendorTyped, onValueChange = { vendorTyped = it },
                label = { Text("Another vendor") }, placeholder = { Text(ArmillaryRepo.DEFAULT_VENDOR) },
                singleLine = true, modifier = Modifier.fillMaxWidth(),
            )
            Quiet("Any node running Armillary can be your vendor, your own included.")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val typed = vendorTyped.trim()
                TextButton(enabled = here && isValidPatp(typed) && typed != a.vendor, onClick = {
                    changingVendor = false
                    note = null
                    scope.launch {
                        repo?.setVendor(typed, io.nisfeb.talon.ui.platformLabel)
                            ?.onSuccess { note = "Your account is with $typed now." to false }
                            ?.onFailure { note = keyProblemLine(it) to true }
                    }
                }) { Text("Use this vendor") }
                TextButton(onClick = { changingVendor = false }) { Text("Keep it") }
            }
        }
        if (a.hasView && !free) {
            balanceWarning(a, io.nisfeb.talon.ui.isArmillaryPurchaseSupported)?.let { Quiet(it, error = true) }
            Quiet(planLine(a))
        } else if (a.vendor.isNotBlank()) {
            IntroducingLine()
        }
    }
    // What this session's checkout is doing, in words the eye finds: it
    // was a small grey line, gone when the answer came, and on an account
    // whose view was not read yet the payment line and its page were not
    // drawn at all, so a Continue looked like it did nothing.
    if (!free) {
        asking?.let { since ->
            var now by remember { mutableStateOf(io.nisfeb.talon.util.nowMs()) }
            LaunchedEffect(since) {
                while (true) {
                    now = io.nisfeb.talon.util.nowMs()
                    kotlinx.coroutines.delay(1_000)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                Text(askingLine(account?.vendor, now - since), style = MaterialTheme.typography.bodyMedium)
            }
        }
        if (asking == null) paymentLine(payment, row)?.let { line ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (payment?.phase == Payment.Phase.WAITING) CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                Text(
                    line,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (payment?.phase == Payment.Phase.ENDED) MaterialTheme.colorScheme.error else androidx.compose.ui.graphics.Color.Unspecified,
                )
            }
        }
        // The page again: the browser closed or would not open it, the
        // screen left before it opened, or a page the vendor sent late.
        checkoutPage(payment, row)?.let { page ->
            TextButton(onClick = { runCatching { uri.openUri(page) }.onFailure { note = BROWSER_DID_NOT_OPEN to true } }) { Text("Open the checkout") }
        }
    }
    // Whether this device can use it: a key from the ship, or why not.
    if (here) inference.let { inf ->
        if (inf != null) Quiet(connectionLine(inf.mode, account, inf.models.size, io.nisfeb.talon.ui.isArmillaryPurchaseSupported))
        else if (settingUp || !refreshing) {
            Text("This device isn't connected yet.", style = MaterialTheme.typography.bodyMedium)
            keyProblem?.let { Quiet(it, error = true) }
            if (settingUp) Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                Quiet("Asking your Groundwire node for a key. This can take half a minute.")
            } else Button(onClick = { repo?.setUpDevice(io.nisfeb.talon.ui.platformLabel) }) { Text("Set up this device") }
        }
    }
    if (noPublicUrl) Quiet(
        "Your Groundwire node has no public URL, so Groundwire reaches Armillary through the address you signed in with. " +
            "Set Public URL in Armillary's Payments view so your other apps can reach it too.",
        error = true,
    )
    note?.let { (text, bad) -> Quiet(text, error = bad) }

    val subscription = plans.firstOrNull { it.kind == "subscription" }
    // As many as five: on a phone the rest go on to a second line whole.
    @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        // Buying is the one part of this card that a store may refuse to
        // carry. The balance, the warning, the history and the vendor
        // stand without it; see isArmillaryPurchaseSupported.
        if (io.nisfeb.talon.ui.isArmillaryPurchaseSupported && !free) {
            OutlinedButton(enabled = here && !ordering, onClick = { buying = true }) { Text("Top up") }
            if (subscription != null && account?.subscriptionActive != true) {
                TextButton(enabled = here && !ordering, onClick = { subscribing = subscription; buying = true }) { Text(subscribeLabel(subscription)) }
            }
        }
        if (refreshing) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
        else TextButton(enabled = repo != null, onClick = {
            note = null
            scope.launch {
                val r = repo ?: return@launch
                r.refresh(fresh = true).onFailure { note = keyProblemLine(it) to true }
                // A device with no key asks again: nothing else on the card did.
                if (r.inference.value == null && r.availability.value == ArmillaryAvailability.PRESENT) {
                    r.setUpDevice(io.nisfeb.talon.ui.platformLabel)
                }
            }
        }) { Text("Refresh") }
        // The rarely used ones, behind one button.
        val showHistory = account?.hasView == true
        val showLeo = io.nisfeb.talon.ui.isBraveLeoSupported && here
        val showCancel = account?.subscriptionActive == true
        // Not gated on buying: the account is deletable wherever it is
        // held (App Review guideline 5.1.1(v)).
        val showDelete = here && account?.vendor?.isNotBlank() == true
        if (showHistory || showLeo || showCancel || showDelete) androidx.compose.foundation.layout.Box {
            TextButton(onClick = { more = true }) { Text("More") }
            DropdownMenu(expanded = more, onDismissRequest = { more = false }) {
                if (showHistory) DropdownMenuItem(text = { Text(if (history) "Hide history" else "History") }, onClick = { history = !history; more = false })
                if (showLeo) DropdownMenuItem(text = { Text("Use in Brave Leo") }, onClick = { leo = !leo; more = false })
                if (showCancel) DropdownMenuItem(text = { Text("Cancel subscription") }, onClick = { confirmCancel = true; more = false })
                if (showDelete) DropdownMenuItem(
                    text = { Text("Delete account", color = MaterialTheme.colorScheme.error) },
                    onClick = { confirmDelete = true; more = false },
                )
            }
        }
    }
    // The only receipt inside the app: Stripe and BTCPay send their
    // own by email.
    if (history) account?.let { a ->
        if (a.ledger.isEmpty()) Quiet("Nothing yet.")
        a.ledger.take(HISTORY_ROWS).forEach { row ->
            val (first, second) = historyLines(row)
            Column {
                Quiet(first)
                second?.let { Quiet(it) }
            }
        }
    }
    if (leo && repo != null) BraveLeoLines(p, repo, account?.leaseDisabled == true)

    if (buying && io.nisfeb.talon.ui.isArmillaryPurchaseSupported && !free) TopUpSheet(
        plans = plans,
        subscribing = subscribing,
        onDismiss = { buying = false; subscribing = null },
        onBuy = { rail, plan, amountMicro -> buying = false; subscribing = null; buy(rail, plan, amountMicro) },
    )
    if (confirmCancel) AlertDialog(
        onDismissRequest = { confirmCancel = false },
        title = { Text("Cancel the subscription?") },
        text = { Text("It keeps running until the end of the period you have paid for. Your balance stays as it is.") },
        confirmButton = {
            TextButton(onClick = {
                confirmCancel = false
                note = null
                scope.launch {
                    repo?.cancelSubscription()
                        ?.onSuccess { note = "Asked your Groundwire node to stop it renewing. The account says so once the vendor confirms." to false }
                        ?.onFailure { note = keyProblemLine(it) to true }
                }
            }) { Text("Cancel it") }
        },
        dismissButton = { TextButton(onClick = { confirmCancel = false }) { Text("Keep it") } },
    )
    if (confirmDelete) account?.let { a ->
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete your Armillary account?") },
            text = { Text(deleteAccountWarning(a)) },
            confirmButton = {
                io.nisfeb.talon.ui.DestructiveTextButton(onClick = {
                    confirmDelete = false
                    note = null
                    // A deletion the ship took takes this card with it; the
                    // Providers heading says how it went from the repo.
                    scope.launch {
                        repo?.deleteAccount()
                            ?.onSuccess { answer -> deleteRefusedLine(answer, a.vendor)?.let { note = it to true } }
                            ?.onFailure { note = keyProblemLine(it) to true }
                    }
                }) { Text("Delete account") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Keep it") } },
        )
    }
}

/**
 * What Brave Leo's "Bring your own model" form asks for, each with a
 * copy button, read fresh from the ship on opening: the mode may have
 * moved since the card last read it, and a failed read says so.
 */
@Composable
private fun BraveLeoLines(p: AiProvider, repo: ArmillaryRepo, leaseDisabled: Boolean) {
    var read by remember { mutableStateOf<Result<Inference>?>(null) }
    var model by remember { mutableStateOf<String?>(null) }
    var picking by remember { mutableStateOf(false) }
    LaunchedEffect(repo) { read = repo.readInference() }
    Heading("Brave Leo")
    val got = read
    if (got == null) {
        Quiet("Asking your Groundwire node for the key.")
        return
    }
    val inf = got.getOrElse {
        Quiet(keyProblemLine(it), error = true)
        return
    }
    when (val s = leoSetup(inf, leaseDisabled, model, p.models)) {
        is LeoSetup.Cannot -> Quiet(s.why)
        is LeoSetup.Ready -> {
            Quiet(LEO_STEPS)
            LeoField("Label", s.label)
            LeoField("Model request name", s.model) {
                if (inf.models.size > 1) androidx.compose.foundation.layout.Box {
                    TextButton(onClick = { picking = true }) { Text("Another model") }
                    DropdownMenu(expanded = picking, onDismissRequest = { picking = false }) {
                        inf.models.forEach { m -> DropdownMenuItem(text = { Text(m) }, onClick = { model = m; picking = false }) }
                    }
                }
            }
            LeoField("Server endpoint", s.endpoint)
            s.contextSize?.let { LeoField("Context size", it.toString()) }
            LeoField("API Key", s.apiKey, shown = "\u2022".repeat(8) + s.apiKey.takeLast(4))
            Quiet(LEO_KEY_NOTE)
        }
    }
}

/** One of Leo's fields: its name as Leo's form has it, the value, and a copy button. */
@Composable
private fun LeoField(name: String, value: String, shown: String = value, extra: @Composable () -> Unit = {}) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Quiet(name)
            Text(shown, style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace))
        }
        extra()
        io.nisfeb.talon.ui.CopyButton(text = { value })
    }
}

/** What deleting the account at its vendor costs, said before it is done. */
internal fun deleteAccountWarning(a: Account): String = buildString {
    append("${a.vendor} deletes everything it holds for your Groundwire node: the account, its ledger, its checkouts and its keys.")
    if (a.subscriptionActive) append(" Your subscription stops now.")
    if (a.balanceMicro > 0) append(" The ${money(a.balanceMicro)} left on it is lost.")
    append(" Stripe and BTCPay Server keep their own records of your payments. This cannot be undone.")
}

/** A deletion the ship did not take, said on the card that is still there; null when it took it. */
internal fun deleteRefusedLine(answer: DeleteAnswer, vendor: String): String? = when (answer) {
    DeleteAnswer.Unsupported ->
        "Armillary on your Groundwire node cannot delete accounts yet. Update it from the Grubbery shell on your node, or message $vendor to ask."
    is DeleteAnswer.Refused -> "$vendor did not delete it: ${answer.reason}"
    else -> null
}

/** What a deletion the ship took did, under Providers once the card is gone. */
internal fun deletionLine(d: Deletion): String {
    val vendor = d.vendor.ifBlank { "the vendor" }
    return when (d.answer) {
        DeleteAnswer.Queued -> "Your Groundwire node has asked $vendor to delete your Armillary account, and keeps asking until it answers."
        DeleteAnswer.NothingHeld -> "Your Groundwire node bought from no vendor, so there was no Armillary account to delete."
        else -> "Your Armillary account at $vendor is deleted. It holds nothing for your Groundwire node now."
    }
}


/**
 * A vendor named and no view read yet: the hello is on its way over
 * ames. The line waits a minute before saying so, since most hellos
 * land inside it and a line that flashed would only worry people.
 */
@Composable
private fun IntroducingLine() {
    var waited by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(INTRODUCING_MS)
        waited = true
    }
    if (waited) Quiet("Connecting to your vendor. This can take a minute.")
}

/** How long a card with a vendor and no view stays quiet before it explains itself. */
private const val INTRODUCING_MS = 60_000L

/**
 * The top-up sheet: the vendor's sizes as buttons, any other amount in
 * dollars, and the rail. Bitcoin is the vendor's BTCPay Server, card is
 * their Stripe account; neither is ours. A subscription comes through
 * the same sheet with its plan fixed and the card rail alone, since
 * subscriptions are card only.
 */
/** What a payment turns on, said on the top-up sheet. */
internal const val CONSENT_LINE =
    "Paying turns on every AI feature. They send what you ask about, and the messages in a chat you summarise, " +
        "to the models your vendor picks, which keep nothing."

@Composable
private fun TopUpSheet(
    plans: List<Plan>,
    subscribing: Plan?,
    onDismiss: () -> Unit,
    onBuy: (rail: String, plan: String?, amountMicro: Long?) -> Unit,
) {
    val sizes = topUpSizes(plans)
    val minMicro = minTopUp(plans)
    var rail by remember { mutableStateOf("stripe") }
    var size by remember { mutableStateOf<Plan?>(null) }
    var amount by remember { mutableStateOf("") }
    val custom = dollarsToMicro(amount)
    val chosen = subscribing != null || size != null || (custom != null && custom >= minMicro)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (subscribing != null) "Subscribe" else "Top up") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (subscribing != null) {
                    Text(subscriptionLine(subscribing), style = MaterialTheme.typography.bodyMedium)
                } else {
                    if (sizes.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        sizes.forEach { plan ->
                            val label = @Composable { Text(money(plan.priceMicro)) }
                            if (size?.id == plan.id) Button(onClick = { size = null }, modifier = Modifier.weight(1f), content = { label() })
                            else OutlinedButton(onClick = { size = plan; amount = "" }, modifier = Modifier.weight(1f), content = { label() })
                        }
                    }
                    OutlinedTextField(
                        value = amount, onValueChange = { amount = it; if (it.isNotBlank()) size = null },
                        label = { Text("Another amount") },
                        placeholder = { Text(money(minMicro).removePrefix("$")) },
                        singleLine = true, modifier = Modifier.fillMaxWidth(),
                    )
                    Quiet("In dollars. The smallest the vendor takes is " + money(minMicro) + ".")
                }
                // The payment is the opt-in for cloud reading (sneagan, 2026-10-16), so it says what it turns on.
                Quiet(CONSENT_LINE)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val rails = if (subscribing != null) listOf("stripe" to "Card") else listOf("stripe" to "Card", "btcpay" to "Bitcoin")
                    rails.forEach { (id, label) ->
                        if (rail == id) Button(onClick = { rail = id }) { Text(label) }
                        else OutlinedButton(onClick = { rail = id }) { Text(label) }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = chosen, onClick = {
                when {
                    subscribing != null -> onBuy("stripe", subscribing.id, null)
                    size != null -> onBuy(rail, size!!.id, null)
                    else -> onBuy(rail, null, custom)
                }
            }) { Text("Continue") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Not now") } },
    )
}

/** The vendor's top-up plans as sizes, cheapest first. */
internal fun topUpSizes(plans: List<Plan>): List<Plan> =
    plans.filter { it.kind == "topup" }.sortedBy { it.priceMicro }

/** The smallest amount the vendor takes: its cheapest size, else five dollars. */
internal fun minTopUp(plans: List<Plan>): Long =
    topUpSizes(plans).firstOrNull()?.priceMicro?.takeIf { it > 0 } ?: DEFAULT_MIN_TOPUP

/** "Talon Pro, $10.00 a month for $12.00 of credit". */
internal fun subscriptionLine(plan: Plan): String {
    val every = when (plan.interval) {
        "year" -> " a year"
        "month" -> " a month"
        else -> ""
    }
    return plan.name + ", " + money(plan.priceMicro) + every + " for " + money(plan.creditMicro) + " of credit"
}

/** What the card's Subscribe button says. */
internal fun subscribeLabel(plan: Plan): String = "Subscribe: " + subscriptionLine(plan)

/** Five dollars, which is armillary's own default smallest top-up. */
private const val DEFAULT_MIN_TOPUP = 5_000_000L

/** Dollars as typed to microdollars, or null when that is not a number. */
internal fun dollarsToMicro(typed: String): Long? {
    val t = typed.trim().removePrefix("$").trim()
    if (t.isEmpty()) return null
    val d = t.toDoubleOrNull() ?: return null
    if (d <= 0.0) return null
    return kotlin.math.round(d * 1_000_000.0).toLong()
}

/** What the account's plan line says, subscribed or not. */
internal fun planLine(a: Account): String = when {
    a.subscriptionActive -> a.plan.ifBlank { "Subscribed" } + (a.renews?.let { ", renews $it" } ?: "") + "."
    a.plan.isNotBlank() -> a.plan + "."
    else -> "Pay as you go."
}

/** The browser would not open the checkout's page. */
internal const val BROWSER_DID_NOT_OPEN = "The checkout page did not open in your browser. Use Open the checkout."

/** While a checkout is asked for: who is asked, how long it has been. */
internal fun askingLine(vendor: String?, elapsedMs: Long): String =
    "Asking ${vendor?.ifBlank { null } ?: "the vendor"} for a checkout, ${(elapsedMs / 1000).coerceAtLeast(0)} s. " +
        "From some nodes this takes a minute or two."

/**
 * Whether Top up and Subscribe stay shut: while a checkout is asked for,
 * and while the one made has no page yet. The card says "Do not order
 * again" then, and a second order is a real checkout nobody is sent to
 * (A2-11). Open again once the page comes, or once the watch gave up.
 */
internal fun orderingShut(asking: Long?, p: Payment?, row: Checkout?): Boolean =
    asking != null ||
        (p?.phase == Payment.Phase.WAITING && checkoutPage(p, row) == null && (row == null || row.status == "pending"))

/**
 * What the card says about the checkout this session opened, or null
 * when there is nothing to say and the plain balance stands. The row's
 * own status wins once the balance has not moved: the vendor knows
 * more about a failed or expired checkout than a watch does.
 */
internal fun paymentLine(p: Payment?, row: Checkout?): String? {
    if (p == null) return null
    if (p.phase == Payment.Phase.PAID) return "Paid: " + money(p.addedMicro) + " added"
    when (row?.status) {
        "processing" -> return "Payment seen, waiting for confirmation"
        "failed" -> return "The payment did not go through"
        "expired" -> return "The checkout expired before it was paid"
        "refused" -> return row.note.ifBlank { "The vendor refused the checkout" }
    }
    // No page yet: the vendor made the checkout and its answer is still on
    // the way. Ordering again only makes a second one nobody is sent to.
    val noPage = p.url.isBlank() && row?.url.isNullOrBlank()
    return when (p.phase) {
        Payment.Phase.WAITING -> when {
            noPage -> "Your Groundwire node is waiting for the vendor's checkout. Do not order again: it opens from here when it comes"
            p.rail == ArmillaryRepo.BTC_RAIL -> "Waiting for your bitcoin payment to confirm, usually ten to twenty minutes"
            else -> "Waiting for your payment"
        }
        Payment.Phase.UNSEEN ->
            if (noPage) "The vendor has not sent the checkout yet. Do not order again: Refresh to look for it."
            else "No payment seen yet. If you paid, it arrives within a few minutes; Refresh to check."
        else -> null
    }
}

/**
 * The page of the checkout this session opened, while paying it is
 * still to do: its own URL, or the vendor's row's once that comes.
 * Null once paid, seen, or over.
 */
internal fun checkoutPage(p: Payment?, row: Checkout?): String? {
    if (p == null || (p.phase != Payment.Phase.WAITING && p.phase != Payment.Phase.UNSEEN)) return null
    if (row != null && row.status != "pending") return null
    return p.url.ifBlank { row?.url.orEmpty() }.ifBlank { null }
}

/** The AI section's first line. [canBuy] false names no top up (isArmillaryPurchaseSupported). */
internal fun armillaryIntro(canBuy: Boolean): String =
    "Groundwire's AI comes through Armillary on your Groundwire node: " + (if (canBuy) "you top up, your node pays for what you use, " else "your node pays for what you use, ") +
        "and every feature below runs on the models your vendor picks. They keep nothing they read."

/** The assistant's row, naming quick dictation only where there is any (isQuickDictationSupported). */
internal fun assistantLine(quickDictation: Boolean): String =
    "Ask about your chats, or have it send and reply for you. It asks before changing anything. " +
        (if (quickDictation) "Loops and quick dictation run on it, and only while it is on." else "Loops run on it, and only while it is on.")

/** What the pitch says Armillary pays for: the features this platform has. */
internal fun pitchFeatures(assistant: Boolean, dictation: Boolean, transcripts: Boolean): String {
    val all = listOfNotNull("Catch-up", "the assistant".takeIf { assistant }, "dictation".takeIf { dictation }, "call transcripts".takeIf { transcripts })
    return if (all.size == 1) all.single() else all.dropLast(1).joinToString(", ") + " and " + all.last()
}

/** How many ledger rows the history shows, which is as many as the view carries. */
internal const val HISTORY_ROWS = 50

/**
 * A ledger row as the history shows it: the date, the kind, the
 * amount, and on a credit its rail; a charge names the model and the
 * token counts on a second line where the row has them.
 */
internal fun historyLines(r: LedgerRow): Pair<String, String?> {
    val kind = when (r.kind) {
        "credit" -> "Credit"
        "debit" -> "Charge"
        "refund" -> "Refund"
        else -> r.kind.replaceFirstChar { it.uppercase() }
    }
    val rail = when (r.rail) {
        "stripe" -> "card"
        "btcpay" -> "bitcoin"
        else -> r.rail
    }
    val stamp = r.at.take(16).replace('T', ' ')
    val first = listOf(stamp, kind, money(r.amountMicro)).filter { it.isNotBlank() }.joinToString("  ") +
        (if (r.kind == "credit" && rail.isNotBlank()) ", by $rail" else "")
    val second = if (r.kind == "debit" && r.model.isNotBlank()) {
        r.model + ", " + r.tokensIn + " in, " + r.tokensOut + " out"
    } else {
        null
    }
    return first to second
}

/** Below this much credit the card says so in red, before a request fails. */
internal const val LOW_BALANCE_MICRO = 1_000_000L

/**
 * A warning under the balance, or null when there is enough. Empty means
 * the next request fails with a 402; low means it soon will.
 *
 * [canBuy] false is an app that cannot take a payment, so the line names
 * no button that is not on the screen, and no other place to pay.
 */
internal fun balanceWarning(a: Account, canBuy: Boolean = true): String? = when {
    a.balanceMicro <= 0 ->
        if (canBuy) "Empty: requests fail until you top up." else "Empty: requests fail until there is credit on the account."
    a.balanceMicro < LOW_BALANCE_MICRO ->
        if (canBuy) "Almost out: top up before your next request fails." else "Almost out: requests fail once it runs out."
    else -> null
}

/**
 * This device's connection, once it has a key: how Talon reaches the
 * model, and how many it may use. [canBuy] false is a storefront that
 * may not be told to pay outside the App Store (isArmillaryPurchaseSupported),
 * so the line names no top up there, as [balanceWarning] does.
 */
internal fun connectionLine(mode: String?, account: Account?, models: Int, canBuy: Boolean = true): String {
    // How a request travels is the vendor's business; what the owner
    // needs is whether it works. Where credit cannot be bought here, the
    // line points nowhere to buy it.
    val how = when {
        account?.leaseDisabled == true -> if (canBuy) "Out of credit. Top up to keep using AI." else "Out of credit."
        mode == "proxy" -> "Connected through your vendor."
        else -> "Connected."
    }
    return "$how ${plural(models, "model")}."
}

private fun plural(n: Int, one: String) = "$n $one" + if (n == 1) "" else "s"

/**
 * What to do when there is no provider at all.
 *
 * Every other provider starts with going somewhere else, making an
 * account and coming back with a key. This one is the owner's own ship
 * buying the inference for them, so the pitch is the thing itself:
 * somebody else deals with the AI, you get the AI.
 */
@Composable
private fun StartWithArmillary(onStart: () -> Unit) {
    androidx.compose.material3.Card(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Turn on AI", style = MaterialTheme.typography.titleSmall)
            Text(
                pitchFeatures(isAssistantSupported, isQuickDictationSupported, isCallRecordingSupported) + ", paid as you go from a few dollars. " +
                    "Armillary buys the models for you through your own Groundwire node: no accounts to make and no keys " +
                    "to copy in. You top up, your node spends it, and the balance is on this screen.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(onClick = onStart, modifier = Modifier.align(Alignment.End)) { Text("Set up Armillary") }
        }
    }
}

// ── Rows ───────────────────────────────────────────────────────────

@Composable
private fun FeatureRow(
    title: String,
    line: String,
    on: Boolean,
    spent: Double?,
    onSwitch: (Boolean) -> Unit,
    switchEnabled: Boolean = true,
    busy: Boolean = false,
    /** False for a row with no switch of its own. */
    switch: Boolean = true,
    content: @Composable ColumnScope.() -> Unit = {},
) {
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyLarge)
                Quiet(line)
                spent?.let { Quiet(money(kotlin.math.round(it * 1_000_000).toLong()) + " this month.") }
            }
            if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            else if (switch) Switch(checked = on, onCheckedChange = onSwitch, enabled = switchEnabled)
        }
        if (on) content()
    }
}

/**
 * What this device reads for Orrery: its calls and its contacts' status
 * lines, with triage's model. No switch of its own: Use Orrery turns it
 * on for every device, and each device makes its key by itself
 * ([settleOrreryGate]). This device's own model is here, the one place
 * it can be picked.
 */
@Composable
private fun ReadingRow(orrery: OrreryRepo, here: Boolean, spent: Double?) {
    val scope = rememberCoroutineScope()
    val availability by orrery.availability.collectAsState()
    val fed by orrery.enabled.collectAsState()
    val lastMs by orrery.lastPushMs.collectAsState()
    val pushing by orrery.pushing.collectAsState()
    val yielding by orrery.yielding.collectAsState()
    val error by orrery.error.collectAsState()
    var busy by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Read calls and status lines on this device", style = MaterialTheme.typography.bodyLarge)
        Quiet("Notes facts from your calls and your contacts' status lines and sends them to Orrery. Your Groundwire node reads your chats, calendar and mail itself.")
        spent?.let { Quiet(money(kotlin.math.round(it * 1_000_000).toLong()) + " this month.") }
        if (!here) {
            Quiet(
                when (availability) {
                    OrreryAvailability.MISSING -> "Orrery is not on your Groundwire node. Install it from the Apps page."
                    OrreryAvailability.SIGNED_OUT -> "Signed out of your Groundwire node."
                    else -> "Checking your Groundwire node for Orrery."
                },
            )
            // Why it is still checking, where a check failed.
            if (availability == OrreryAvailability.UNKNOWN) error?.let { Quiet(it, error = true) }
            return@Column
        }
        // Always this device's own: it reads every call and status line unasked.
        DeviceModelLine(orrery)
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (fed) {
                Quiet(if (lastMs != null) "Last sent ${agoLabel(lastMs!!)}." else "Not sent yet.")
                Spacer(Modifier.weight(1f))
                TextButton(enabled = !pushing, onClick = { scope.launch { orrery.push() } }) { Text(if (pushing) "Sending" else "Send now") }
            } else {
                // Made by itself when Orrery is on; this is for when it was not.
                Quiet(if (busy) "Setting this device up." else "This device is not set up for Orrery yet.")
                Spacer(Modifier.weight(1f))
                TextButton(enabled = !busy, onClick = { scope.launch { busy = true; orrery.ensureEnabled(); busy = false } }) { Text("Try again") }
            }
        }
        // A phone leaves the reading to a computer that has been on it lately.
        if (isTouchPrimary && fed && yielding) {
            Quiet("A computer running Groundwire has been reading in the last two hours, so this phone leaves the reading to it. Facts still go up from here.")
        }
        if (io.nisfeb.talon.ui.isLocationSharingSupported) LocationRow()
        // Every device lists the shares and stops them; only a phone starts one.
        io.nisfeb.talon.ui.SharingWithList()
        if (io.nisfeb.talon.ui.isHealthSharingSupported) HealthRow()
        error?.let { Quiet(it, error = true) }
        // An empty balance holds every message the pipe would read, so it
        // says how to fix that, as a chat's failed summary does.
        if (io.nisfeb.talon.ui.isArmillaryPurchaseSupported && io.nisfeb.talon.ai.isOutOfCredit(error)) {
            TextButton(onClick = { AiSettings.pendingTopUp.value = true }) { Text("Top up") }
        }
    }
}

/** Where the owner is, from this phone, when they move. See [io.nisfeb.talon.ui.LocationSharing]. */
@Composable
private fun LocationRow() {
    val sharing = io.nisfeb.talon.ui.rememberLocationSharing() ?: return
    val scope = rememberCoroutineScope()
    val on by sharing.on.collectAsState()
    var note by remember { mutableStateOf<String?>(null) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Send where I am", style = MaterialTheme.typography.bodyMedium)
            // It said "Never the coordinates", but since orrery 69 each fix also
            // goes up to the metre, for the leave alert (2026-11-01).
            Quiet("When this phone moves a few hundred metres, it tells Orrery on your Groundwire node where you are, to the metre, for leave alerts and the shares you start. What Orrery learns about you keeps only the place, or the neighbourhood or town.")
            if (on && !sharing.allowed()) Quiet("Location access for Groundwire is off, or not all the time, so nothing is sent.", error = true)
            if (on && !sharing.names) Quiet("This phone cannot look place names up, so only places Orrery knows are sent.")
        }
        Switch(checked = on, onCheckedChange = { want ->
            note = null
            scope.launch {
                if (!want) sharing.stop()
                else if (!sharing.start()) note = "Groundwire needs location access all the time to hear a move with the app closed."
            }
        })
    }
    note?.let { Quiet(it, error = true) }
}

@Composable
private fun HealthRow() {
    val sharing = io.nisfeb.talon.ui.rememberHealthSharing() ?: return
    val scope = rememberCoroutineScope()
    val on by sharing.on.collectAsState()
    var note by remember { mutableStateOf<String?>(null) }
    var background by remember { mutableStateOf(true) }
    LaunchedEffect(on) { if (on) background = sharing.background() }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Send my health", style = MaterialTheme.typography.bodyMedium)
            Quiet("Each day's steps, workouts and sleep from Health Connect: totals and times, never heart rate or where. Your Groundwire node keeps them to itself.")
            if (on && !background) Quiet("Health Connect lets Groundwire read only while it is open, so today goes up when you open Groundwire.")
        }
        Switch(checked = on, onCheckedChange = { want ->
            note = null
            scope.launch {
                when {
                    !want -> sharing.stop()
                    !sharing.available() -> note = "Health Connect is not on this phone, or needs an update."
                    !sharing.start() -> note = "Groundwire needs to read steps, exercise and sleep in Health Connect."
                }
            }
        })
    }
    note?.let { Quiet(it, error = true) }
}

/**
 * The decision model, one switch: before the reading model sees a call or
 * a status line it screens it, keeps feelings off status lines, picks
 * whom it is about and flags what needs help soon ([Decider]), at the
 * thresholds [DecideSettings] keeps. Greyed, not hidden, when nothing
 * offers one. Off, or with none to be had, everything still runs: the
 * reading model reads it all, and the ship's own pass comes on the hour.
 */
@Composable
private fun DecisionRow(profile: AiProfile, on: Boolean, spent: Double?, onSwitch: (Boolean) -> Unit) {
    // Where the decisions call can go: the Armillary lease's key, where the vendor names a decision model.
    val offered = profile.vendorDecision() != null
    FeatureRow(
        "Decision model",
        "A small, fast model that screens each call and status line before the reading model sees it. " +
            "It skips the ones with nothing to note, keeps feelings off status lines, and flags what needs help soon. " +
            "It runs on OpenRouter with nothing kept, for cents a day. Off, the reading model reads everything itself.",
        // On is on, whoever offers it: a switch that reads off because
        // the provider went could only ever send "on", so it did nothing.
        on = on, spent = spent, switchEnabled = offered || on,
        onSwitch = onSwitch,
    ) {}
    if (!offered) {
        Quiet(
            if (on) "Your Armillary vendor offers no decision model now, so nothing is screened."
            else "Your Armillary vendor offers no decision model.",
            error = on,
        )
    }
}

/**
 * The rest of Orrery is the ship's, the same for every device, and set on
 * Orrery's own page there: its model, which chats and mail it reads, the
 * owner's preferences, where approved things go.
 */
@Composable
private fun MoreOrreryRow(orrery: OrreryRepo, inApp: Boolean) {
    val uri = LocalUriHandler.current
    val page = orrery.settingsPage() ?: return
    val shipUrl = io.nisfeb.talon.ui.LocalShipUrl.current
    // In the app, signed in: the browser asked for the access key.
    val open = if (shipUrl != null) io.nisfeb.talon.ui.rememberShipPage(shipUrl, page, "Orrery", inApp) else ({ runCatching { uri.openUri(page) }; Unit })
    Spacer(Modifier.height(12.dp))
    HorizontalDivider()
    Row(Modifier.fillMaxWidth().clickable { open() }, verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Heading("More Orrery settings")
            Quiet("Orrery's model, which chats and mail your Groundwire node reads, your preferences and where approved things go are set on Orrery's own page on your node.")
        }
        TextButton(onClick = open) { Text("Open") }
    }
}
