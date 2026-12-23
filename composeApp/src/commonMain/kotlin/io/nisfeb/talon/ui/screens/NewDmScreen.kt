package io.nisfeb.talon.ui.screens

import io.nisfeb.talon.ui.OutlinedTextField
import io.nisfeb.talon.ui.submitOnEnter
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import io.nisfeb.talon.ui.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import io.nisfeb.talon.data.AppDatabase
import io.nisfeb.talon.ui.Avatar
import androidx.compose.material.icons.Icons
import androidx.compose.material3.Icon
import io.nisfeb.talon.ui.icons.TalonIcons

@Composable
fun NewDmScreen(
    db: AppDatabase,
    onPickPeer: (patp: String) -> Unit,
    onBack: () -> Unit,
    /** Add the entered ~patp to %contacts (with an optional nickname),
     *  returning once the ship has it and throwing when it does not.
     *  Default no-op for call sites that haven't wired it. */
    onAddContact: suspend (patp: String, nickname: String?) -> Unit = { _, _ -> },
    /** Ships already in the curated contact book — drives whether the
     *  "Add contact" affordance shows. NOT the broad /v1/all table
     *  (which includes every known peer). */
    bookContacts: Set<String> = emptySet(),
    /** A scanned group code, confirmed with the user first: join the
     *  group. Either this or [onInviteShip] puts a camera on this
     *  screen where the platform has a scanner. */
    onJoinGroup: ((flag: String) -> Unit)? = null,
    /** A scanned invite-me code: invite that ship to one of our groups. */
    onInviteShip: ((ship: String) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val fieldFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { fieldFocus.requestFocus() } }
    var query by remember { mutableStateOf("") }
    var newContactName by remember { mutableStateOf("") }
    val addScope = androidx.compose.runtime.rememberCoroutineScope()
    var adding by remember { mutableStateOf(false) }
    var addProblem by remember { mutableStateOf<io.nisfeb.talon.util.Problem?>(null) }
    val contacts by remember { db.contacts().stream() }.collectAsState(initial = emptyList())

    val q = query.trim().lowercase().removePrefix("~")
    val filtered = remember(q, contacts) {
        if (q.isEmpty()) contacts
        else contacts.filter { c ->
            c.ship.lowercase().removePrefix("~").contains(q) ||
                (c.nickname?.lowercase()?.contains(q) == true) ||
                // The name a comet actually goes by on every other
                // screen. Leaving it out meant the list could not find
                // somebody by the only name the reader had seen.
                io.nisfeb.talon.ui.shipHandle(c.ship).lowercase().contains(q) ||
                io.nisfeb.talon.ui.shipHandleLong(c.ship)?.lowercase()?.contains(q) == true
        }
    }

    val trimmedInput = query.trim()
    // A comet answers to its @p, its twelve-word name and the two-word
    // one every screen shows. Only the first used to be accepted, so
    // the name people were actually given was the one this box refused.
    val namesGen by io.nisfeb.talon.ui.AzimuthNames.generation.collectAsState()
    val byShip = remember(contacts) { contacts.associateBy { it.ship } }
    val resolved = remember(trimmedInput, byShip, namesGen) {
        io.nisfeb.talon.ui.NameToShip.resolve(
            typed = trimmedInput,
            known = byShip.keys,
            nicknameOf = { ship -> byShip[ship]?.nickname },
        )
    }
    val asPatp = (resolved as? io.nisfeb.talon.ui.NameToShip.Result.One)?.ship
        ?: if (trimmedInput.startsWith("~")) trimmedInput else "~$trimmedInput"
    val isValidPatp = resolved is io.nisfeb.talon.ui.NameToShip.Result.One
    // A group reference or ~host/name, pasted to join: Tlon's join box takes the same.
    val typedGroup = remember(trimmedInput) { io.nisfeb.talon.urbit.TalonLink.groupFlag(trimmedInput) }?.takeIf { onJoinGroup != null }
    val resolveHint = if (typedGroup != null) null else io.nisfeb.talon.ui.NameToShip.hint(resolved, trimmedInput)
    val alreadyContact = remember(asPatp, bookContacts) { asPatp in bookContacts }
    var scanProblem by remember { mutableStateOf<String?>(null) }
    // A scanned group code parks here before any poke: joining is a
    // ship-side action with no undo on this screen, so it confirms
    // first — the same courtesy the invite path gets from its dialog.
    var pendingJoinFlag by remember { mutableStateOf<String?>(null) }
    // Either handler alone is enough to offer the scanner; a code whose
    // handler isn't wired gets a plain explanation instead of a poke.
    val scan = if (io.nisfeb.talon.ui.isQrScanSupported && (onJoinGroup != null || onInviteShip != null)) {
        io.nisfeb.talon.ui.rememberQrScanLauncher("Point the camera at a group or invite code") { raw ->
            when (val link = raw?.let { io.nisfeb.talon.urbit.TalonLink.parse(it) }) {
                is io.nisfeb.talon.urbit.TalonLink.Group ->
                    if (onJoinGroup != null) pendingJoinFlag = link.flag
                    else scanProblem = "That is a group code, and joining groups isn't available here."
                is io.nisfeb.talon.urbit.TalonLink.InviteMe ->
                    if (onInviteShip != null) onInviteShip(link.ship)
                    else scanProblem = "That is an invite code, and invites aren't available here."
                else -> if (raw != null) scanProblem = "That is not a Groundwire group or invite code."
            }
        }
    } else null

    pendingJoinFlag?.let { flag ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { pendingJoinFlag = null },
            title = { Text("Join group?") },
            text = { Text(flag) },
            confirmButton = {
                TextButton(onClick = {
                    pendingJoinFlag = null
                    onJoinGroup?.invoke(flag)
                }) { Text("Join") }
            },
            dismissButton = {
                TextButton(onClick = { pendingJoinFlag = null }) { Text("Cancel") }
            },
        )
    }

    Column(modifier = modifier.windowInsetsPadding(WindowInsets.safeDrawing)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            io.nisfeb.talon.ui.NavIcon(onBack = onBack)
            Text(
                "New message",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                modifier = Modifier.padding(start = 4.dp).weight(1f),
            )
            if (scan != null) {
                io.nisfeb.talon.ui.IconButton(tip = "Scan a group or invite code", onClick = { scanProblem = null; scan() }) {
                    Icon(TalonIcons.QrCodeScanner, contentDescription = "Scan a group or invite code")
                }
            }
        }
        scanProblem?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
        }
        HorizontalDivider()
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("Name, address or group code", maxLines = 1) },
                prefix = { Text("To: ", color = MaterialTheme.colorScheme.onSurfaceVariant) },
                shape = androidx.compose.foundation.shape.RoundedCornerShape(20.dp),
                textStyle = MaterialTheme.typography.bodyMedium,
                // Not single-line: a comet's @p is fifty-six characters
                // and its full name is twelve words, and either one
                // scrolled off the end of a single line with no way to
                // see what you had typed. Room for all twelve words, so
                // nothing has to scroll inside the box: on a phone that
                // drag belongs to the screen, and the text never moved.
                singleLine = false,
                maxLines = 6,
                keyboardOptions = io.nisfeb.talon.ui.GoKeyboard,
                // Enter takes a group code to its confirm, as a tap on its row does.
                keyboardActions = io.nisfeb.talon.ui.goActions { if (typedGroup != null) pendingJoinFlag = typedGroup else if (isValidPatp) onPickPeer(asPatp) },
                modifier = Modifier.weight(1f).focusRequester(fieldFocus).submitOnEnter(isValidPatp || typedGroup != null) {
                    if (typedGroup != null) pendingJoinFlag = typedGroup else onPickPeer(asPatp)
                },
            )
            // Only there once what is typed names someone: a greyed Start
            // sat beside every empty box.
            if (isValidPatp) io.nisfeb.talon.ui.Button(onClick = { onPickPeer(asPatp) }) { Text("Start") }
        }
        resolveHint?.let {
            Text(
                it,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 6.dp),
            )
        }
        typedGroup?.let { flag ->
            Row(
                modifier = Modifier.fillMaxWidth().clickable { pendingJoinFlag = flag }.padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(TalonIcons.People, contentDescription = null)
                Text("Join group $flag", modifier = Modifier.weight(1f))
            }
        }
        // Add-to-contacts row — only when a valid ~patp that isn't
        // already a contact is entered. Optional nickname; tracks the
        // peer via %contacts so they show up in the contact list.
        if (isValidPatp && !alreadyContact) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // The name stays until the ship has it, and a refusal says
                // so, as on Contacts.
                val addContact: () -> Unit = {
                    val patp = asPatp
                    adding = true
                    addProblem = null
                    addScope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                        try {
                            onAddContact(patp, newContactName.trim().takeIf { it.isNotBlank() })
                            newContactName = ""
                            // Keep `query`: the natural flow is add-then-Start,
                            // and clearing it would disable the Start button.
                        } catch (c: kotlinx.coroutines.CancellationException) {
                            throw c
                        } catch (t: Throwable) {
                            addProblem = io.nisfeb.talon.util.problemOf("Couldn't add ${io.nisfeb.talon.ui.shipHandle(patp)}", t)
                        } finally {
                            adding = false
                        }
                    }
                }
                OutlinedTextField(
                    value = newContactName,
                    onValueChange = { newContactName = it },
                    placeholder = { Text("nickname (optional)") },
                    singleLine = true,
                    keyboardOptions = io.nisfeb.talon.ui.GoKeyboard,
                    keyboardActions = io.nisfeb.talon.ui.goActions { if (!adding) addContact() },
                    modifier = Modifier.weight(1f).submitOnEnter(!adding, addContact),
                )
                TextButton(onClick = addContact, enabled = !adding) { Text(if (adding) "Adding…" else "Add contact") }
            }
        }
        addProblem?.let { io.nisfeb.talon.ui.ProblemLine(it) }
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(vertical = 4.dp),
        ) {
            if (filtered.isNotEmpty()) item(key = "__head") {
                Text(
                    if (query.isBlank()) "Suggested" else "People",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 4.dp),
                )
            }
            // Every row the same shape: a name in the first line, its
            // handle under it only where the name is a nickname. Rows
            // without one were half the height of rows with one.
            items(items = filtered, key = { it.ship }) { c ->
                val handle = io.nisfeb.talon.ui.shipHandle(c.ship)
                val name = c.nickname?.takeIf { it.isNotBlank() }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 60.dp)
                        .clickable { onPickPeer(c.ship) }
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Avatar(
                        label = name ?: c.ship,
                        url = c.avatarUrl,
                        colorHex = c.color,
                        size = 40.dp,
                    )
                    Column(Modifier.weight(1f)) {
                        Text(
                            name ?: handle,
                            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                            maxLines = 1,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        )
                        if (name != null) {
                            Text(
                                handle,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
            item { Spacer(Modifier.height(16.dp)) }
        }
    }
}
