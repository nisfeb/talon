package io.nisfeb.talon.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material.icons.filled.Share
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import io.nisfeb.talon.data.ContactEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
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
import androidx.compose.ui.unit.dp
import io.nisfeb.talon.orrery.GROUP_SHARE_MAX
import io.nisfeb.talon.orrery.InShare
import io.nisfeb.talon.orrery.LocalLiveLocation
import io.nisfeb.talon.orrery.OrreryError
import io.nisfeb.talon.orrery.OutShare
import io.nisfeb.talon.orrery.ShareLength
import io.nisfeb.talon.util.formatClock
import io.nisfeb.talon.util.nowMs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * A 1:1 chat's live location, under its header: where [ship] is, while
 * they share it with us, and our own share with them, with Stop. Nothing
 * when neither runs, or where the ship has no orrery.
 */
@Composable
fun LiveLocationStrip(ship: String, who: String) {
    val live = LocalLiveLocation.current ?: return
    val shares by live.shares.collectAsState()
    WatchShares(ship)
    val inbound = shares?.from(ship)
    val out = shares?.outTo(ship)
    val asking = shares?.asking(ship) == true
    if (inbound == null && out == null && !asking) return
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (asking) AskRow(ship, who)
        inbound?.let { InboundRow(it, who) }
        out?.let { OutboundRow(it) }
    }
}

/** The profile sheet's: the same two rows, and Share my location where this device can send one. */
@Composable
fun LiveLocationProfileRows(ship: String, who: String) {
    val live = LocalLiveLocation.current ?: return
    val shares by live.shares.collectAsState()
    WatchShares(ship)
    var asking by remember(ship) { mutableStateOf(false) }
    if (shares?.asking(ship) == true) AskRow(ship, who)
    shares?.from(ship)?.let { InboundRow(it, who) }
    val out = shares?.outTo(ship)
    // Change, where this device can send: stopping first was the only way to a new length or precision.
    if (out != null) OutboundRow(out, onChange = { asking = true }.takeIf { live.canShare })
    else if (live.canShare) TextButton(onClick = { asking = true }) { Text("Share my location") }
    ShareProblem(live.shareProblems.collectAsState().value[ship])
    if (asking) ShareLocationDialog(listOf(ship), "Share where you are with $who", exactFirst = true, onDone = { asking = false })
}

/**
 * A group's Info: share where we are with its members, each their own
 * grant, the area by default; and the members we share with, with Stop.
 * Only for a group of up to [GROUP_SHARE_MAX] members.
 */
@Composable
fun GroupLiveLocationRows(members: List<String>, us: String) {
    val live = LocalLiveLocation.current ?: return
    val shares by live.shares.collectAsState()
    LaunchedEffect(Unit) { live.refresh() }
    val others = members.filter { it != us }
    val view = io.nisfeb.talon.orrery.groupShareView(others, shares?.out.orEmpty())
    val sharedWith = view.group
    val scope = rememberCoroutineScope()
    var asking by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    if (sharedWith.isNotEmpty()) Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("You're sharing where you are with ${sharedWith.size} of its members", style = MaterialTheme.typography.bodyMedium)
            problem?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        }
        TextButton(enabled = shares?.out.orEmpty().none { it.sending && it.ship in others }, onClick = {
            problem = null
            scope.launch { live.stop(sharedWith).onFailure { problem = shareProblem("stop", it) } }
        }) { Text("Stop") }
    }
    // A share of their own is theirs: the group's share and its Stop leave it as it is.
    if (view.own.isNotEmpty()) Text(
        view.own.joinToString { shipHandle(it) } + (if (view.own.size == 1) " has" else " have") + " a share of their own, kept as it is.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (live.canShare && view.offer && others.size <= GROUP_SHARE_MAX) {
        TextButton(onClick = { asking = true }) { Text("Share my location with the group") }
    }
    val problems by live.shareProblems.collectAsState()
    ShareProblem(others.firstNotNullOfOrNull { problems[it] })
    if (asking) ShareLocationDialog(view.toShare, "Share where you are with the group's ${view.toShare.size} ${if (view.toShare.size == 1) "other member" else "members"}", exactFirst = false, group = true, onDone = { asking = false })
}

/** Settings' list of the shares this ship runs, each with Stop. */
@Composable
fun SharingWithList() {
    val live = LocalLiveLocation.current ?: return
    val shares by live.shares.collectAsState()
    LaunchedEffect(Unit) { live.refresh() }
    val out = shares?.out.orEmpty()
    // Asks first: a group's member who shared lands here, with no chat to show it in.
    shares?.asks.orEmpty().forEach { AskRow(it, shipHandle(it)) }
    if (out.isEmpty()) return
    Text("Sharing where you are with", style = MaterialTheme.typography.labelLarge)
    out.forEach { s -> OutboundRow(s, label = shipHandle(s.ship)) }
}

/** Why a share the dialog handed over did not start: it closed on the tap, so the reason shows where Share is. */
@Composable
private fun ShareProblem(e: Throwable?) {
    if (e != null) Text(shareProblem("share", e), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
}

/** A ship this orrery does not know wants to share where they are: nothing of theirs shows until accepted. */
@Composable
private fun AskRow(ship: String, who: String) {
    val live = LocalLiveLocation.current ?: return
    val scope = rememberCoroutineScope()
    var problem by remember(ship) { mutableStateOf<String?>(null) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("$who wants to share where they are", style = MaterialTheme.typography.bodyMedium)
            problem?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        }
        TextButton(onClick = {
            problem = null
            scope.launch { live.decline(ship).onFailure { problem = shareProblem("decline", it) } }
        }) { Text("Decline") }
        TextButton(onClick = {
            problem = null
            scope.launch { live.accept(ship).onFailure { problem = shareProblem("accept", it) } }
        }) { Text("Accept") }
    }
}

/** Read on open, then each minute while a share with [ship] runs either way. Real time: a test's virtual clock would spin it. */
@Composable
private fun WatchShares(ship: String) {
    val live = LocalLiveLocation.current ?: return
    LaunchedEffect(ship) {
        live.refresh()
        withContext(Dispatchers.Default) {
            while (true) {
                delay(LIVE_REREAD_MS)
                val s = live.shares.value
                if (s?.from(ship) != null || s?.outTo(ship) != null) live.refresh()
            }
        }
    }
}

@Composable
private fun InboundRow(s: InShare, who: String) {
    val open = rememberOpenInMaps()
    var mapOpen by remember(s.ship) { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("$who is sharing where they are", style = MaterialTheme.typography.bodyMedium)
            Text(inboundDetail(s, nowMs()), style = MaterialTheme.typography.bodySmall, color = if (s.lateByMs != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
        }
        // A map in Talon follows each fix; elsewhere the point goes to the maps app.
        if (isLiveMapSupported) TextButton(onClick = { mapOpen = true }) { Text("Map") }
        else TextButton(onClick = { open(s.lat, s.lon) }) { Text("Open map") }
    }
    if (mapOpen) LiveMapDialog(s.ship, who, onDone = { mapOpen = false })
}

/** The point to the platform's maps app, or OpenStreetMap's site in the browser. */
@Composable
private fun rememberOpenInMaps(): (Double, Double) -> Unit {
    val maps = LocalMapsLauncher.current
    val uri = androidx.compose.ui.platform.LocalUriHandler.current
    return { lat, lon -> runCatching { if (maps != null) maps.launch(lat, lon) else uri.openUri(osmViewerUrl(lat, lon)) } }
}

/** Their share on a map, following each fix as the shares are read again; gone when the share is. */
@Composable
private fun LiveMapDialog(ship: String, who: String, onDone: () -> Unit) {
    val live = LocalLiveLocation.current ?: return
    val shares by live.shares.collectAsState()
    val s = shares?.from(ship)
    LaunchedEffect(s == null) { if (s == null) onDone() }
    if (s == null) return
    val open = rememberOpenInMaps()
    TalonDialog(
        onDismissRequest = onDone,
        title = "Where $who is",
        confirm = DialogAction("Close") { onDone() },
        cancel = DialogAction("Open in Maps") { open(s.lat, s.lon) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                LiveMapView(s.lat, s.lon, s.accuracyM, Modifier.fillMaxWidth().height(360.dp))
                Text(inboundDetail(s, nowMs()), style = MaterialTheme.typography.bodySmall, color = if (s.lateByMs != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
    )
}

@Composable
private fun OutboundRow(s: OutShare, label: String? = null, onChange: (() -> Unit)? = null) {
    val live = LocalLiveLocation.current ?: return
    val scope = rememberCoroutineScope()
    var problem by remember(s.ship) { mutableStateOf<String?>(null) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label ?: "You're sharing where you are", style = MaterialTheme.typography.bodyMedium)
            Text(outboundDetail(s), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            problem?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        }
        if (onChange != null) TextButton(enabled = !s.sending, onClick = onChange) { Text("Change") }
        // Not while the ship has yet to take it: a stop could land first, and the share after.
        TextButton(enabled = !s.sending, onClick = {
            problem = null
            scope.launch { live.stop(listOf(s.ship)).onFailure { problem = shareProblem("stop", it) } }
        }) { Text("Stop") }
    }
}

@Composable
internal fun ShareLocationDialog(ships: List<String>, title: String, exactFirst: Boolean, group: Boolean = false, first: ShareLength = ShareLength.Hour, onDone: () -> Unit) {
    val live = LocalLiveLocation.current ?: return
    val sending = rememberLocationSharing()
    val scope = rememberCoroutineScope()
    var length by remember { mutableStateOf(first) }
    // Gated, not faked: an older orrery would end a share with no end at once.
    var canAlways by remember { mutableStateOf(live.canAlways) }
    var exact by remember { mutableStateOf(exactFirst) }
    // A check-in (orrery 142): home by a time, or they are told, by the ship.
    var checkIn by remember { mutableStateOf(false) }
    var byMin by remember { mutableStateOf(((localMinuteOfDay() / 15 + 1) * 15 + 60) % (24 * 60)) }
    // With a Mapbox token the ship works the time out from the drive home (orrery 143): the default there.
    // Read again as the dialog opens: asked for before the ship's version
    // was read, or with a token added since sign-in, it offered no check-in
    // and never learned better.
    var canCheckIn by remember { mutableStateOf(live.canCheckIn) }
    var canAutoCheckIn by remember { mutableStateOf(live.canAutoCheckIn) }
    var autoBy by remember { mutableStateOf(canAutoCheckIn) }
    var autoChosen by remember { mutableStateOf(false) }
    LaunchedEffect(live) {
        live.refreshCheckIn()
        canCheckIn = live.canCheckIn
        canAlways = live.canAlways
        canAutoCheckIn = live.canAutoCheckIn
        if (!autoChosen) autoBy = canAutoCheckIn
    }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    TalonDialog(
        onDismissRequest = onDone,
        title = title,
        confirm = DialogAction("Share", enabled = !busy) {
                busy = true
                problem = null
                scope.launch {
                    // The phone sends only while "Send where I am" is on: turned on here, its prompts with it.
                    if (!readyToShare(sending)) {
                        problem = "Groundwire needs location access all the time to send where you are."
                        busy = false
                        return@launch
                    }
                    // The ship's answer lands where the share shows: no waiting on it here.
                    val checking = checkIn && length == ShareLength.Home && canCheckIn
                    val auto = checking && canAutoCheckIn && autoBy
                    live.share(ships, length, exact, byMs = if (checking && !auto) io.nisfeb.talon.orrery.nextAtMinute(byMin, nowMs()) else null, autoBy = auto, group = group)
                    onDone()
                }
            },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                ShareLength.entries.filter { it != ShareLength.Always || canAlways }.forEach { l ->
                    Row(
                        Modifier.fillMaxWidth().selectable(selected = length == l, onClick = { length = l }),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = length == l, onClick = null)
                        Text(l.label, Modifier.padding(start = 8.dp))
                    }
                }
                // Gated, not faked: an older orrery would take the time and tell no one.
                if (length == ShareLength.Home && canCheckIn) {
                    Row(Modifier.fillMaxWidth().clickable { checkIn = !checkIn }, verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Check in")
                            Text(
                                if (checkIn) "If you're not home by then, ${if (ships.size == 1) "they're" else "each is"} told, even if your phone is off."
                                else "Tell them if you're not home by a time.",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(checked = checkIn, onCheckedChange = { checkIn = it })
                    }
                    if (checkIn && canAutoCheckIn) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = autoBy, onClick = { autoBy = true; autoChosen = true }, label = { Text("Automatic") })
                        FilterChip(selected = !autoBy, onClick = { autoBy = false; autoChosen = true }, label = { Text("Set a time") })
                    }
                    if (checkIn && canAutoCheckIn && autoBy) Text(
                        "Your node works it out from the drive home, with traffic, plus your travel buffer.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    else if (checkIn) ClockTimeButton(byMin, { byMin = it }, label = "Home by")
                }
                Row(Modifier.fillMaxWidth().clickable { exact = !exact }, verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Exact")
                        Text(
                            if (exact) "Where you are, to the metre." else "The area only, to about a kilometre.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(checked = exact, onCheckedChange = { exact = it })
                }
                Text(
                    if (length == ShareLength.Always) "Your node sends where you are when you move a few hundred metres, not each minute. Stop it any time."
                    else "Your node sends where you are each minute while this runs. Stop it any time.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (busy) Text("Waiting for location access…", style = MaterialTheme.typography.bodySmall)
                problem?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            }
        },
    )
}

/** "Updated 3m ago · until 2:30 PM", and "area only" for a share cut to a kilometre. */
internal fun inboundDetail(s: InShare, nowMs: Long): String = listOfNotNull(
    s.lateByMs?.let { "Not home yet, meant to be by ${formatClock(it)}" },
    s.atMs?.let { "Updated ${shortRelativeTime(it, nowMs)}" },
    s.untilMs?.let { "until ${formatClock(it)}" } ?: if (s.always) "always" else if (s.home) "until they're home" else null,
    if ((s.accuracyM ?: 0.0) >= 1000.0) "area only" else null,
).joinToString(" · ")

internal fun outboundDetail(s: OutShare): String = listOfNotNull(
    if (s.sending) "Sending to your node" else null,
    s.untilMs?.let { "until ${formatClock(it)}" } ?: if (s.always) "always, until you stop" else "until you're home",
    s.byMs?.let { "check in by ${formatClock(it)}" },
    if (s.exact) "exact" else "area only",
).joinToString(" · ")

/** What a failed share or stop says: the ship's reason when it gave one, never an exception's text. */
internal fun shareProblem(what: String, e: Throwable): String = when (e) {
    is OrreryError.Refused -> "Couldn't $what: ${e.reason.ifBlank { "the node said no (${e.status})" }}"
    is OrreryError.Unreachable -> "Couldn't $what: your node didn't answer. Try again."
    else -> "Couldn't $what. Try again."
}

/** How often a shown share is read again: the phone sends a fix a minute. */
const val LIVE_REREAD_MS = 60_000L

/**
 * Everyone sharing where they are with this ship, in one place, with
 * the asks waiting on the owner and the shares the owner runs (sneagan,
 * 2026-11-10: "like find my friends", "everyone on one full screen
 * map"). Where there is a map it fills the page, a named pin each, with
 * the list a tap away; elsewhere the list is the page. Read on opening
 * and each minute while it shows, a share showing or not: one that
 * starts while the page is open appears on it.
 */
@Composable
fun LocationsScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    /** The contacts whose name or ship holds the text, as [io.nisfeb.talon.data.ContactDao.search] has them: for Share my location. */
    searchContacts: (String) -> Flow<List<ContactEntity>> = { flowOf(emptyList()) },
    /** The signed-in ship, never offered as someone to share with. */
    us: String? = null,
) {
    val live = LocalLiveLocation.current
    val shares = live?.shares?.collectAsState()?.value
    // Share my location from here (sneagan, 2026-12-26): who first, then the profile's choices.
    var picking by remember { mutableStateOf(false) }
    var picked by remember { mutableStateOf<List<SharePick>?>(null) }
    val inbound = shares?.inbound.orEmpty()
    // The map first where there is one and someone to show on it.
    var listChosen by remember { mutableStateOf<Boolean?>(null) }
    val canMap = isLiveMapSupported && inbound.isNotEmpty()
    val list = !canMap || (listChosen ?: false)
    var focus by remember { mutableStateOf<String?>(null) }
    Column(modifier = modifier.windowInsetsPadding(androidx.compose.foundation.layout.WindowInsets.safeDrawing)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            NavIcon(onBack = onBack)
            Text(
                "Locations",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold),
                modifier = Modifier.padding(start = 4.dp).weight(1f),
            )
            if (canMap) TextButton(onClick = { listChosen = !list }) {
                Text(if (list) "Map" else locationsListLabel(shares?.asks.orEmpty().size))
            }
            // An icon: beside Map or List (3 waiting) a label left the title no room on a phone.
            if (live?.canShare == true) IconButton(tip = "Share my location", onClick = { picking = true }) {
                androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Filled.Share, contentDescription = "Share my location")
            }
        }
        if (picking) SharePicker(searchContacts, us, onPicked = { picking = false; picked = it }, onDismiss = { picking = false })
        picked?.let { who ->
            ShareLocationDialog(
                who.map { it.ship },
                if (who.size == 1) "Share where you are with ${who.single().name}" else "Share where you are with ${who.size} people",
                // To the metre only for one contact, as a profile's share; the area for a crowd or a stranger, as a group's.
                exactFirst = who.size == 1 && who.single().contact, onDone = { picked = null },
            )
        }
        androidx.compose.material3.HorizontalDivider()
        if (live == null) return@Column
        // Real time, as [WatchShares]: a test's virtual clock would spin it.
        LaunchedEffect(live) {
            live.refresh()
            withContext(Dispatchers.Default) {
                while (true) {
                    delay(LIVE_REREAD_MS)
                    live.refresh()
                }
            }
        }
        if (!list) {
            PeopleMapView(
                inbound.map { MapPin(it.ship, locationName(it), it.lat, it.lon, it.accuracyM) }, focus,
                Modifier.fillMaxWidth().weight(1f),
            )
            // Who is on it: a tap looks at one of them, Everyone at them all.
            if (inbound.size > 1) Row(
                Modifier.fillMaxWidth().horizontalScroll(androidx.compose.foundation.rememberScrollState()).padding(horizontal = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                TextButton(onClick = { focus = null }) { Text("Everyone") }
                inbound.forEach { p -> TextButton(onClick = { focus = p.ship }) { Text(locationName(p)) } }
            }
            return@Column
        }
        Column(
            Modifier.fillMaxWidth().verticalScroll(androidx.compose.foundation.rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val s = shares
            if (s == null) {
                Text("Asking your node…", style = MaterialTheme.typography.bodyMedium)
                return@Column
            }
            s.asks.forEach { AskRow(it, shipHandle(it)) }
            if (s.inbound.isEmpty()) Text("Nobody is sharing where they are with you.", style = MaterialTheme.typography.bodyMedium)
            val open = rememberOpenInMaps()
            s.inbound.forEach { p ->
                // On a phone a tap shows them on the map; elsewhere Open map hands the point on.
                Row(
                    Modifier.fillMaxWidth().then(if (isLiveMapSupported) Modifier.clickable { focus = p.ship; listChosen = false } else Modifier),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(locationName(p), style = MaterialTheme.typography.bodyLarge)
                        Text(inboundDetail(p, nowMs()), style = MaterialTheme.typography.bodySmall, color = if (p.lateByMs != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    TextButton(onClick = { open(p.lat, p.lon) }) { Text("Open map") }
                }
            }
            if (s.out.isNotEmpty()) {
                androidx.compose.material3.HorizontalDivider()
                Text("Sharing where you are with", style = MaterialTheme.typography.labelLarge)
                var changing by remember { mutableStateOf<String?>(null) }
                s.out.forEach { o -> OutboundRow(o, label = shipHandle(o.ship), onChange = { changing = o.ship }.takeIf { live.canShare }) }
                changing?.let { ship -> ShareLocationDialog(listOf(ship), "Share where you are with ${shipHandle(ship)}", exactFirst = true, onDone = { changing = null }) }
            }
        }
    }
}

/**
 * Who to share where you are with, from Locations: contacts whose name
 * or ship holds what is typed, and a ship typed in full though it is no
 * contact. Up to [GROUP_SHARE_MAX], one grant each.
 */
@Composable
internal fun SharePicker(
    search: (String) -> Flow<List<ContactEntity>>,
    us: String?,
    onPicked: (List<SharePick>) -> Unit,
    onDismiss: () -> Unit,
) {
    var q by remember { mutableStateOf("") }
    val needle = q.trim()
    val found by remember(needle) {
        if (needle.isEmpty()) flowOf(emptyList()) else search(io.nisfeb.talon.data.escapeLikeNeedle(needle))
    }.collectAsState(emptyList())
    var picked by remember { mutableStateOf(listOf<SharePick>()) }
    val typed = needle.lowercase().let { if (it.startsWith("~")) it else "~$it" }
        .takeIf { needle.isNotEmpty() && io.nisfeb.talon.urbit.isValidPatp(it) && it != us && found.none { c -> c.ship == it } }
    // The picked stay in sight while the search moves on.
    val shown = picked +
        found.filter { it.ship != us && picked.none { p -> p.ship == it.ship } }
            .map { SharePick(it.ship, it.nickname?.takeIf(String::isNotBlank) ?: shipHandle(it.ship), contact = true) } +
        listOfNotNull(typed?.takeIf { t -> picked.none { it.ship == t } }?.let { SharePick(it, shipHandle(it), contact = false) })
    TalonDialog(
        onDismissRequest = onDismiss,
        title = "Share where you are with",
        confirm = DialogAction("Next", enabled = picked.isNotEmpty()) { onPicked(picked) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                OutlinedTextField(
                    q, { q = it }, label = { Text("Name or ship") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                )
                if (shown.isEmpty()) Text(
                    if (needle.isEmpty()) "Type a name or a ship." else "No contact or ship by that name.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Column(Modifier.heightIn(max = 320.dp).verticalScroll(androidx.compose.foundation.rememberScrollState())) {
                    shown.forEach { pick ->
                        val (ship, name, contact) = pick
                        val on = picked.any { it.ship == ship }
                        Row(
                            Modifier.fillMaxWidth().toggleable(
                                value = on, enabled = on || picked.size < GROUP_SHARE_MAX, role = Role.Checkbox,
                                onValueChange = { picked = if (it) picked + pick else picked.filter { p -> p.ship != ship } },
                            ).padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            androidx.compose.material3.Checkbox(checked = on, onCheckedChange = null)
                            Column(Modifier.padding(start = 8.dp)) {
                                Text(name, style = MaterialTheme.typography.bodyLarge)
                                val detail = if (!contact) "Not in your contacts" else shipHandle(ship).takeIf { it != name }
                                detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                            }
                        }
                    }
                }
                if (picked.size >= GROUP_SHARE_MAX) Text(
                    "$GROUP_SHARE_MAX at most at once.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
    )
}

/** Someone picked to share with, by the name they are shown by, and whether they are in the contacts. */
internal data class SharePick(val ship: String, val name: String, val contact: Boolean)

/**
 * Send where I am: the phone tells orrery where the owner is when they
 * move. One switch per device, in Settings and on the Orrery page; the
 * whole row turns it. [compact] leaves out the long account of what is
 * sent, for a page where it sits above other things.
 */
@Composable
fun SendWhereIAmRow(sharing: LocationSharing, compact: Boolean = false, modifier: Modifier = Modifier) {
    val scope = rememberCoroutineScope()
    val on by sharing.on.collectAsState()
    var note by remember { mutableStateOf<String?>(null) }
    val quiet = MaterialTheme.typography.bodySmall
    val grey = MaterialTheme.colorScheme.onSurfaceVariant
    val bad = MaterialTheme.colorScheme.error
    Column(modifier) {
        Row(
            Modifier.fillMaxWidth().toggleable(value = on, role = Role.Switch, onValueChange = { want ->
                note = null
                scope.launch {
                    if (!want) sharing.stop()
                    else if (!sharing.start()) note = "Groundwire needs location access all the time to hear a move with the app closed."
                }
            }),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("Send where I am", style = MaterialTheme.typography.bodyMedium)
                // It said "Never the coordinates", but since orrery 69 each fix also
                // goes up to the metre, for the leave alert (2026-11-01).
                if (!compact) Text(SEND_WHERE_I_AM_DETAIL, style = quiet, color = grey)
                else Text(if (on) "Orrery hears where you are when you move, for leave alerts." else "Off: leave alerts are worked out from home.", style = quiet, color = grey)
                if (on && !sharing.allowed()) Text("Location access for Groundwire is off, or not all the time, so nothing is sent.", style = quiet, color = bad)
                if (on && !sharing.names && !compact) Text("This phone cannot look place names up, so only places Orrery knows are sent.", style = quiet, color = grey)
            }
            Switch(checked = on, onCheckedChange = null)
        }
        note?.let { Text(it, style = quiet, color = bad) }
    }
}

/** What Settings says under Send where I am. */
internal const val SEND_WHERE_I_AM_DETAIL =
    "When this phone moves a few hundred metres, it tells Orrery on your node where you are, to the metre, for leave alerts and the shares you start. What Orrery learns about you keeps only the place, or the neighbourhood or town."

/** The map's way to the list, saying when someone waits there for an answer. */
internal fun locationsListLabel(asks: Int): String = if (asks > 0) "List ($asks waiting)" else "List"

/** Who a share is from: the name orrery keeps for them, else their ship's. */
internal fun locationName(s: InShare): String = s.name.takeIf { it.isNotBlank() && it != s.ship } ?: shipHandle(s.ship)

/**
 * Someone's share with no end was just accepted: offer to share back,
 * with the same choices, Always first. Offered, not required: Cancel
 * leaves theirs accepted. Shown once, by the shell, over whatever page
 * the accept was on (the row it came from goes as the ask does).
 */
@Composable
fun ShareBackOffer() {
    val live = LocalLiveLocation.current ?: return
    val ship = live.shareBack.collectAsState().value ?: return
    ShareLocationDialog(
        listOf(ship), "${shipHandle(ship)} always shares with you. Share where you are with them too?",
        exactFirst = false, first = ShareLength.Always, onDone = { live.shareBackDone() },
    )
}
