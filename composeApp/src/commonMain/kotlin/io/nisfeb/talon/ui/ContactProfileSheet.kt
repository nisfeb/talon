package io.nisfeb.talon.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MailOutline
import io.nisfeb.talon.ui.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import io.nisfeb.talon.ui.OutlinedButton
import io.nisfeb.talon.ui.TextButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import io.nisfeb.talon.ui.theme.accentInk
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.nisfeb.talon.data.ContactEntity

/**
 * Bottom sheet showing a peer's profile, or our own. For peers, offers
 * a "Message" action that routes into the 1:1 DM, and "Call" where our
 * ship has %trunk. For self, offers "Edit profile" — the caller decides
 * which screen to push.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ContactProfileSheet(
    ship: String,
    self: Boolean,
    contact: ContactEntity?,
    onMessage: () -> Unit,
    onEditSelf: () -> Unit,
    onDismiss: () -> Unit,
    /** Add this ship to %contacts. When non-null and the ship isn't
     *  already in the contact book, an "Add to contacts" button shows. */
    onAddContact: (() -> Unit)? = null,
    /** Remove this ship from the contact book. When non-null and the
     *  ship IS in the book, a "Remove" affordance shows next to the
     *  already-a-contact indicator. */
    onRemoveContact: (() -> Unit)? = null,
    /** Whether this ship is in our curated contact book. Drives the
     *  add button vs. the "✓ In your contacts" indicator — based on
     *  book membership, not mere presence in the /v1/all peer cache. */
    isInBook: Boolean = false,
) {
    // Where the viewer's ship has no mail app this is null and the
    // button is simply not drawn, rather than drawn and dead.
    val mailTo = io.nisfeb.talon.mail.LocalMailTo.current
    // The same for calls: null where our ship has no %trunk.
    val callTo = LocalCallTo.current
    // Opening someone's profile asks the ship for it, where it has none.
    val fetchProfile = LocalFetchProfile.current
    LaunchedEffect(ship, self) { if (!self) fetchProfile?.invoke(ship) }
    // Open all the way: half open left Message, Mail and Close below
    // the fold on a short window, behind a drag nobody knows to make.
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val label = remember(contact, ship) { contact?.nickname ?: ship }

    // The sheet is a window of its own, and a window is handed the
    // platform's link handler again: urb:// and talon:// in a status or a
    // bio went to the system instead of to Talon. The app's goes in with it.
    val links = androidx.compose.ui.platform.LocalUriHandler.current
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
      androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalUriHandler provides links) {
        // Scrolls: a long bio, or a phone on its side, pushed the actions
        // off the bottom with no way down to them.
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 16.dp)
                .windowInsetsPadding(WindowInsets.navigationBars),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Avatar(
                label = label,
                url = contact?.avatarUrl,
                colorHex = contact?.color,
                size = 96.dp,
            )
            if (!contact?.nickname.isNullOrBlank()) {
                Text(
                    contact!!.nickname!!,
                    style = MaterialTheme.typography.headlineSmall
                        .copy(fontWeight = FontWeight.SemiBold),
                )
            }
            // The name, tap-to-copy: this sheet is where you come to
            // read somebody's name in full and take it away with you.
            val clipboard = LocalClipboardManager.current
            var copied by remember { mutableStateOf<String?>(null) }
            fun copyRow(text: String, said: String = text): () -> Unit = {
                clipboard.setText(AnnotatedString(text))
                copied = said
            }
            // A comet is its word name and nothing else, here as
            // everywhere. This is the long form of it -- every word,
            // not the two-word short name the rest of the app shows --
            // because telling two alike-looking comets apart is what
            // somebody opened this sheet to do. Its @p is not shown at
            // unless asked for: it is the fifty-six characters the name
            // replaces, and some places still want exactly those.
            //
            // Every other ship shows its @p, which is its real name and
            // short enough to read. "Always show ~ship names" keeps a
            // comet's word name too: its @p is only its key.
            val namesGen by AzimuthNames.generation.collectAsState()
            val nym = remember(ship, namesGen) { Mnemonym.forShip(ship) }
            Text(
                nym ?: ship,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.clickable(onClick = copyRow(nym ?: ship)),
            )
            if (nym != null) {
                var showPatp by remember(ship) { mutableStateOf(false) }
                if (showPatp) {
                    Text(
                        ship,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        modifier = Modifier.clickable(onClick = copyRow(ship, "the address")),
                    )
                    TextButton(onClick = copyRow(ship, "the address")) { Text("Copy address") }
                } else {
                    TextButton(onClick = { showPatp = true }) { Text("Show address") }
                }
            }
            // Asked of the ship once per comet, ever: see [CometDomes].
            GroundwireLine(ship)
            // A bot's ship says whether its gateway is up (Tlon 12.3.0, bot-liveness).
            io.nisfeb.talon.urbit.BotLiveness.online.collectAsState().value[ship]?.let { up ->
                Text(
                    if (up) "Bot · Online" else "Bot · Offline",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (up) MaterialTheme.accentInk else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            copied?.let {
                Text(
                    "Copied $it",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.accentInk,
                )
            }
            // Status and bio are selectable, to copy out of, and a link
            // in either can be copied from the right-click menu.
            val link = rememberLinkUnder()
            val linkColor = io.nisfeb.talon.ui.theme.LocalLinkColor.current
            if (!contact?.status.isNullOrBlank()) {
                CopyLinkMenu(link) { androidx.compose.foundation.text.selection.SelectionContainer {
                    LinkedText(
                        linkifyStatus(contact!!.status!!, linkColor),
                        link,
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontWeight = FontWeight.Medium,
                        ),
                        color = MaterialTheme.accentInk,
                    )
                } }
            }
            if (!contact?.bio.isNullOrBlank()) {
                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                CopyLinkMenu(link) { androidx.compose.foundation.text.selection.SelectionContainer {
                    LinkedText(
                        linkifyStatus(contact!!.bio!!, linkColor),
                        link,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.fillMaxWidth(),
                    )
                } }
            }
            Spacer(Modifier.height(4.dp))
            // Contact-book state for a peer (never for self):
            //  - not in book → "Add to contacts" action
            //  - in book → "✓ In your contacts" indicator, with an
            //    optional "Remove" next to it.
            if (!self) {
                when {
                    isInBook -> Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            "✓ In your contacts",
                            style = MaterialTheme.typography.bodyMedium
                                .copy(fontWeight = FontWeight.Medium),
                            color = MaterialTheme.accentInk,
                            modifier = Modifier.weight(1f),
                        )
                        if (onRemoveContact != null) {
                            TextButton(onClick = onRemoveContact) { Text("Remove") }
                        }
                    }
                    onAddContact != null -> OutlinedButton(
                        onClick = onAddContact,
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Add to contacts") }
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    FavouriteButton(ship)
                    Spacer(Modifier.weight(1f))
                    BlockRow(ship, label)
                }
                LocalShipBlocking.current?.problem?.collectAsState()?.value?.let { ProblemLine(it) }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (self) {
                    Button(
                        onClick = onEditSelf,
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Filled.Edit, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        FitText("Edit profile")
                    }
                } else {
                    Button(
                        onClick = onMessage,
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.AutoMirrored.Filled.Send, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        // Shrinks rather than wrapping beside Mail and Close.
                        FitText("Message")
                    }
                    if (callTo != null) {
                        OutlinedButton(
                            onClick = { onDismiss(); callTo(ship) },
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Filled.Call, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            FitText("Call")
                        }
                    }
                    if (mailTo != null) {
                        OutlinedButton(
                            onClick = { onDismiss(); mailTo(ship) },
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Filled.MailOutline, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            FitText("Mail")
                        }
                    }
                    OutlinedButton(onClick = onDismiss) { FitText("Close") }
                }
            }
            if (!self) Column(Modifier.fillMaxWidth()) { LiveLocationProfileRows(ship, label) }
            Spacer(Modifier.height(12.dp))
        }
      }
    }
}

/**
 * Opens a ship's profile sheet over whatever is showing, where the host
 * has one: a recipient in the mail composer, say. Null where there is
 * none, and the tap does nothing.
 */
val LocalOpenProfile = androidx.compose.runtime.staticCompositionLocalOf<((String) -> Unit)?> { null }

/**
 * Rings a ship, where our ship has %trunk: the profile sheet's Call.
 * Null without it, and the button is not drawn. Whether the other ship
 * has %trunk nobody can ask; a ship without it is a call nobody answers.
 */
val LocalCallTo = androidx.compose.runtime.staticCompositionLocalOf<((String) -> Unit)?> { null }

/**
 * Who is blocked from reaching us, chats and calls, and the switch for a
 * ship ([io.nisfeb.talon.urbit.TlonChatRepo.blockShip]); the write runs on
 * the repo's scope. Null in a tree with no ship.
 */
class ShipBlocking(
    val blocked: kotlinx.coroutines.flow.StateFlow<Set<String>?>,
    /** The last block or unblock the ship did not take, until the next one is asked. */
    val problem: kotlinx.coroutines.flow.StateFlow<io.nisfeb.talon.util.Problem?> = kotlinx.coroutines.flow.MutableStateFlow(null),
    val set: (ship: String, blocked: Boolean) -> Unit,
)

val LocalShipBlocking = androidx.compose.runtime.staticCompositionLocalOf<ShipBlocking?> { null }

/** [ShipBlocking] for [repo], as both shells provide it. */
fun shipBlocking(repo: io.nisfeb.talon.urbit.TlonChatRepo): ShipBlocking {
    val problem = kotlinx.coroutines.flow.MutableStateFlow<io.nisfeb.talon.util.Problem?>(null)
    return ShipBlocking(repo.blockedShips, problem) { ship, block ->
        problem.value = null
        repo.pushScope.launch {
            runCatching { if (block) repo.blockShip(ship) else repo.unblockShip(ship) }.onFailure {
                io.nisfeb.talon.util.Log.w("Blocking", "block $ship=$block failed: ${it.message}")
                problem.value = io.nisfeb.talon.util.problemOf(if (block) "Couldn't block ${shipHandle(ship)}" else "Couldn't unblock ${shipHandle(ship)}", it)
            }
        }
    }
}

/** Asks our ship for a ship's profile when it holds none ([io.nisfeb.talon.urbit.TlonChatRepo.meetIfUnknown]). */
val LocalFetchProfile = androidx.compose.runtime.staticCompositionLocalOf<((String) -> Unit)?> { null }

/** A favourite reaches the owner in quiet hours ([ReachSettings.favourites]). */
@Composable
private fun FavouriteButton(ship: String) {
    val ui = LocalUiSettings.current ?: return
    val reach by ui.reach.collectAsState()
    val fav = ship in reach.favourites
    TextButton(onClick = { ui.setReach(reach.copy(favourites = if (fav) reach.favourites - ship else reach.favourites + ship)) }) {
        Text(if (fav) "★ Favorite" else "☆ Add to favorites")
    }
}

/** Block or unblock [ship] from the profile: chats and calls, with what Tlon tells their ship. */
@Composable
private fun BlockRow(ship: String, who: String) {
    val blocking = LocalShipBlocking.current ?: return
    val blocked = blocking.blocked.collectAsState().value?.contains(ship) == true
    var confirm by remember(ship) { mutableStateOf(false) }
    if (blocked) TextButton(onClick = { blocking.set(ship, false) }) { Text("Unblock") }
    else DestructiveTextButton(onClick = { confirm = true }) { Text("Block") }
    if (confirm) ConfirmDestructive(
        title = "Block $who?",
        text = "They won't be able to message or call you, and their messages in channels and groups will be hidden. Their node is told that you blocked them.",
        confirm = "Block",
        onConfirm = { blocking.set(ship, true) },
        onDismiss = { confirm = false },
    )
}
