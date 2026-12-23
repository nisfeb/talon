package io.nisfeb.talon.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.nisfeb.talon.calendar.CalendarRepo
import io.nisfeb.talon.mail.MailRepo
import io.nisfeb.talon.ui.AppRow
import io.nisfeb.talon.ui.AppState
import io.nisfeb.talon.ui.calendarRow
import io.nisfeb.talon.ui.groupsRow
import io.nisfeb.talon.ui.latticeRow
import io.nisfeb.talon.ui.mailRow
import io.nisfeb.talon.ui.theme.accentInk
import kotlinx.coroutines.launch
import io.nisfeb.talon.util.runSuspendCatching

/**
 * What this ship's Grubbery apps are doing: whether each answers, what
 * it last said when it did not, and the install where installing is the
 * fix.
 *
 * Read-only about permissions. Each app asks the ship for what it needs
 * and the ship's own permits page is where those are answered, so this
 * links there rather than pretending to grant anything.
 */
@Composable
fun AppsSettingsScreen(
    mail: MailRepo?,
    calendar: CalendarRepo?,
    /** The pipe into orrery on the ship; null where no ship is known, or the assistant is off. */
    orrery: io.nisfeb.talon.orrery.OrreryRepo? = null,
    /** The assistant's switch is off: Orrery is listed as off, with where to turn it on. */
    assistantOff: Boolean = false,
    /** Armillary on the ship, where the AI features buy their inference; null where no ship is known. */
    armillary: io.nisfeb.talon.armillary.ArmillaryRepo? = null,
    /** Probes whether Grubbery is on the ship; null where no ship is known. */
    latticeInstalled: (suspend () -> Boolean)?,
    /** Probes whether %groups is on the ship, which chat itself runs on. */
    groupsInstalled: (suspend () -> Boolean)? = null,
    /** Apps on this ship's Grubbery waiting for permissions approval (`/apps/grubbery/asks.json`). */
    pendingPermits: (suspend () -> List<String>?)? = null,
    /** Installs %groups from its own publisher. Null hides the offer. */
    onInstallGroups: (suspend () -> Result<Unit>)? = null,
    /** Adds orrery to the ship's Grubbery shell. Null hides the offer. */
    onAddOrrery: (suspend () -> Result<Unit>)? = null,
    /** Adds armillary the same way. Null hides the offer. */
    onAddArmillary: (suspend () -> Result<Unit>)? = null,
    /** This ship's base URL, for the permits page. Null when signed out. */
    shipUrl: String?,
    /** The assistants' own key in this ship's Lattice ([io.nisfeb.talon.ai.LatticeKeys]); null where no ship is known. */
    latticeKey: kotlinx.coroutines.flow.Flow<io.nisfeb.talon.data.LatticeKeyEntity?>? = null,
    /** A new key in place of one the owner revoked. Null hides the offer. */
    onNewLatticeKey: (suspend () -> Result<Unit>)? = null,
    /** Asks lattice whether the key reads skills ([io.nisfeb.talon.ai.LatticeKeys.skillsReadable]); a refusal is shown beside the key. */
    latticeSkillsReadable: (suspend () -> Boolean?)? = null,
    /** Whether the permits page opens in an in-app webview rather than the system browser. */
    inApp: Boolean = io.nisfeb.talon.ui.isUrbWebViewSupported,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val installGrubbery = io.nisfeb.talon.mail.LocalGrubberyInstall.current

    // One remembered stand-in for a null repo's error flow, rather
    // than a fresh MutableStateFlow on every recomposition.
    val noError = remember { kotlinx.coroutines.flow.MutableStateFlow<String?>(null) }
    val mailAvailability = mail?.availability?.collectAsState()?.value
    val mailError by (mail?.error ?: noError).collectAsState()
    val calendarAvailability = calendar?.availability?.collectAsState()?.value
    val calendarError by (calendar?.error ?: noError).collectAsState()
    val orreryAvailability = orrery?.availability?.collectAsState()?.value
    val orreryError by (orrery?.error ?: noError).collectAsState()
    val orreryOn = orrery?.enabled?.collectAsState()?.value ?: false
    val armillaryAvailability = armillary?.availability?.collectAsState()?.value
    val armillaryError by (armillary?.error ?: noError).collectAsState()

    var lattice by remember { mutableStateOf<Boolean?>(null) }
    var latticeError by remember { mutableStateOf<String?>(null) }
    val memoryKey = latticeKey?.collectAsState(initial = null)?.value
    val skillsRefused by io.nisfeb.talon.ai.LatticeKeys.SKILLS_REFUSED.collectAsState()
    LaunchedEffect(memoryKey?.token, memoryKey?.revoked, latticeSkillsReadable) {
        if (memoryKey != null && !memoryKey.revoked) latticeSkillsReadable?.let { runSuspendCatching { it() } }
    }
    var groups by remember { mutableStateOf<Boolean?>(null) }
    var groupsError by remember { mutableStateOf<String?>(null) }
    var pending by remember { mutableStateOf<List<String>?>(null) }
    var initialChecking by remember { mutableStateOf(latticeInstalled != null || groupsInstalled != null) }
    var busy by remember { mutableStateOf<String?>(null) }
    var note by remember { mutableStateOf<String?>(null) }

    suspend fun probeLattice() {
        val fn = latticeInstalled ?: return
        runSuspendCatching { fn() }.fold(
            onSuccess = { lattice = it; latticeError = null },
            onFailure = {
                lattice = null
                latticeError = io.nisfeb.talon.util.failureLine("Could not check Lattice", it)
            },
        )
    }
    suspend fun probeGroups() {
        val fn = groupsInstalled ?: return
        runSuspendCatching { fn() }.fold(
            onSuccess = { groups = it; groupsError = null },
            onFailure = {
                groups = null
                groupsError = io.nisfeb.talon.util.failureLine("Could not check Groups", it)
            },
        )
    }
    suspend fun probePermits() {
        pending = pendingPermits?.let { runSuspendCatching { it() }.getOrNull() }
    }
    suspend fun recheckAll() {
        probeLattice()
        probeGroups()
        probePermits()
        runSuspendCatching { mail?.refresh() }
        runSuspendCatching { calendar?.refreshAll() }
        runSuspendCatching { orrery?.probe() }
        runSuspendCatching { armillary?.refresh() }
    }
    val openPermits: (() -> Unit)? = shipUrl?.let { url ->
        io.nisfeb.talon.ui.rememberPermitsPage(url, inApp) {
            scope.launch { recheckAll() }
        }
    }
    LaunchedEffect(latticeInstalled, groupsInstalled, pendingPermits) {
        initialChecking = latticeInstalled != null || groupsInstalled != null
        try {
            probeLattice()
            probeGroups()
            probePermits()
        } finally {
            initialChecking = false
        }
    }
    // Re-check any attached repo that is not currently working so apps installed
    // or approved since login don't linger as stale "not installed" / "unknown".
    LaunchedEffect(mail, calendar, orrery, armillary) {
        if (mail != null && mail.availability.value != io.nisfeb.talon.mail.MailAvailability.PRESENT) {
            launch { runSuspendCatching { mail.refresh() } }
        }
        if (calendar != null && calendar.availability.value != io.nisfeb.talon.calendar.CalendarAvailability.PRESENT) {
            launch { runSuspendCatching { calendar.refreshAll() } }
        }
        if (orrery != null && orrery.availability.value != io.nisfeb.talon.orrery.OrreryAvailability.PRESENT) {
            launch { runSuspendCatching { orrery.probe() } }
        }
        if (armillary != null && armillary.availability.value != io.nisfeb.talon.armillary.ArmillaryAvailability.PRESENT) {
            launch { runSuspendCatching { armillary.refresh() } }
        }
    }

    val rows = buildList {
        if (mailAvailability != null) add(
            mailRow(
                mailAvailability,
                mailError,
                pendingApproval = io.nisfeb.talon.ui.isAppPendingApproval("auspex", pending),
            ),
        )
        if (calendarAvailability != null) add(
            calendarRow(
                calendarAvailability,
                calendarError,
                pendingApproval = io.nisfeb.talon.ui.isAppPendingApproval("calendar", pending),
            ),
        )
        add(
            latticeRow(
                lattice,
                error = latticeError,
                pendingApproval = io.nisfeb.talon.ui.isAppPendingApproval("lattice", pending),
                checking = initialChecking && lattice == null,
            ),
        )
        add(
            groupsRow(
                groups,
                error = groupsError,
                checking = initialChecking && groups == null,
            ),
        )
        if (orreryAvailability != null) add(
            io.nisfeb.talon.ui.orreryRow(
                orreryAvailability,
                orreryError,
                pendingApproval = io.nisfeb.talon.ui.isAppPendingApproval("orrery", pending),
            ),
        )
        // Off, nothing asks the ship, and the row was left out: the one
        // place people looked for it said nothing (2026-11-10).
        else if (assistantOff) add(io.nisfeb.talon.ui.orreryOffRow())
        if (armillaryAvailability != null) add(
            io.nisfeb.talon.ui.armillaryRow(
                armillaryAvailability,
                armillaryError,
                pendingApproval = io.nisfeb.talon.ui.isAppPendingApproval("armillary", pending),
            ),
        )
    }

    /**
     * Install, then re-ask every app whether it is there now. One action:
     * mail, the calendar and lattice are all the Grubbery shell's stock
     * desks, which the one install fetches together.
     */
    fun installFor(row: AppRow): (suspend () -> Result<Unit>)? = when (row.install) {
        io.nisfeb.talon.ui.AppInstall.GROUPS -> onInstallGroups
        io.nisfeb.talon.ui.AppInstall.GRUBBERY -> installGrubbery
        io.nisfeb.talon.ui.AppInstall.ORRERY -> onAddOrrery
        io.nisfeb.talon.ui.AppInstall.ARMILLARY -> onAddArmillary
        null -> null
    }
    fun install(row: AppRow) {
        val action = installFor(row) ?: return
        busy = row.name
        note = null
        scope.launch {
            action().fold(
                onSuccess = {
                    note = when (row.install) {
                        io.nisfeb.talon.ui.AppInstall.GROUPS -> "Installed Groups."
                        io.nisfeb.talon.ui.AppInstall.GRUBBERY -> "Grubbery and its apps are here."
                        // The desk is on the ship; what it may reach is
                        // the owner's to allow, on the ship's own page.
                        else -> "Added ${row.name} to your Grubbery shell. Open it on your Groundwire node to approve what it reaches."
                    }
                },
                onFailure = { note = io.nisfeb.talon.util.failureLine("The install did not finish", it) },
            )
            recheckAll()
            busy = null
        }
    }

    Column(modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            io.nisfeb.talon.ui.NavIcon(onBack = onBack)
            Text(
                "Apps",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                modifier = Modifier.padding(start = 4.dp).weight(1f),
            )
            TextButton(
                enabled = busy == null,
                onClick = {
                    note = null
                    scope.launch {
                        busy = "all"
                        recheckAll()
                        busy = null
                    }
                },
            ) { Text("Check again") }
        }
        HorizontalDivider()

        Column(
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                "Mail, the calendar and Lattice run on your Groundwire node, inside Grubbery.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(4.dp))

            rows.forEach { row ->
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(row.name, style = MaterialTheme.typography.bodyLarge)
                            Text(
                                stateWord(row),
                                style = MaterialTheme.typography.labelSmall,
                                color = if (row.state == AppState.WORKING) MaterialTheme.accentInk
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Text(
                            row.detail,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        // The ship's own words, kept even when the app works:
                        // a refusal it reported is the thing somebody came here for.
                        row.error?.let {
                            Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                        }
                    }
                    if (busy == row.name) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    } else if (row.state == AppState.NEEDS_APPROVAL && openPermits != null) {
                        TextButton(enabled = busy == null, onClick = openPermits) { Text("Review permissions") }
                    } else if (installFor(row) != null) {
                        // Offered only where the tap has something to run.
                        TextButton(enabled = busy == null, onClick = { install(row) }) { Text("Install") }
                    }
                }
                HorizontalDivider()
            }

            // The assistants' memory: this install's key in Lattice, made on
            // first use. Revoked, it is made again only at the owner's word.
            memoryKey?.let { key ->
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Assistant memory", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            if (key.revoked) "Lattice refused this app's key: it was revoked. The assistants have no memory until there is a new one."
                            else "The assistants remember in Lattice with this install's own key.",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (key.revoked) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        // A key minted before lattice had skills reads none until the owner grants it.
                        if (!key.revoked && key.token in skillsRefused) {
                            Text(
                                "This key can't read skills. Grant it skills read in Lattice, Settings, Agent keys, and the assistants get your skills.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    val renew = onNewLatticeKey
                    if (busy == "memory") {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    } else if (key.revoked && renew != null) {
                        TextButton(enabled = busy == null, onClick = {
                            busy = "memory"
                            note = null
                            scope.launch {
                                renew().fold(
                                    onSuccess = { note = "Made a new key. The assistants remember again." },
                                    onFailure = {
                                        note = (it as? io.nisfeb.talon.ai.LatticeError.Refused)?.let { e -> "The key was not made: ${e.reason}." }
                                            ?: io.nisfeb.talon.util.failureLine("The key was not made", it)
                                    },
                                )
                                busy = null
                            }
                        }) { Text("Make a new key") }
                    }
                }
                HorizontalDivider()
            }

            note?.let {
                Spacer(Modifier.height(8.dp))
                Text(it, style = MaterialTheme.typography.bodySmall)
            }

            // Feeding orrery, and which model reads for it, live under
            // Settings > AI, beside the rest of the AI configuration.
            if (orrery != null && orreryAvailability == io.nisfeb.talon.orrery.OrreryAvailability.PRESENT) {
                Spacer(Modifier.height(8.dp))
                Text(
                    if (orreryOn) "Groundwire is feeding Orrery. Its settings are under Assistant." else "Feed Orrery from Settings, under Assistant.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            // Buying inference is an AI setting, not an app setting, so
            // this says where it lives rather than putting it here.
            if (armillaryAvailability == io.nisfeb.talon.armillary.ArmillaryAvailability.PRESENT) {
                Spacer(Modifier.height(8.dp))
                Text(
                    "Armillary is a provider under AI.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Spacer(Modifier.height(16.dp))
            Text("Permissions", style = MaterialTheme.typography.bodyLarge)
            Text(
                "Each app asks your Groundwire node for what it needs. Your node's permits page is where those are answered.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (openPermits != null) {
                Row(
                    modifier = Modifier.fillMaxWidth().clickable { openPermits() }.padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Open permits on your node", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                }
            } else {
                Text(
                    "Sign in to a node to reach its permits page.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

private fun stateWord(row: AppRow): String = when (row.state) {
    AppState.WORKING -> "working"
    AppState.MISSING -> "not installed"
    AppState.NEEDS_APPROVAL -> "needs approval"
    AppState.SIGNED_OUT -> "signed out"
    AppState.UNKNOWN -> when {
        row.detail.startsWith("Checking") -> "checking"
        row.error != null -> "unavailable"
        else -> "unknown"
    }
    AppState.OFF -> "off"
}
