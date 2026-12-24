package io.nisfeb.talon.ui.screens

import io.nisfeb.talon.ui.OutlinedTextField
import io.nisfeb.talon.ui.submitOnEnter
import io.nisfeb.talon.ui.shipHandle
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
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
import io.nisfeb.talon.data.ContactEntity
import io.nisfeb.talon.ui.Avatar
import io.nisfeb.talon.ui.formWidth
import io.nisfeb.talon.urbit.PATP_REGEX

/**
 * Curated contact book — the ships in our %contacts `/v1/book`, not
 * the broad `/v1/all` peer directory. Lists book members (searchable),
 * adds a ship by ~patp (+ optional nickname), opens a member's profile,
 * and removes a member.
 *
 * [bookContacts] is the set of `~ship` patps in the book (from
 * `TlonChatRepo.bookContacts`); contact display data is read from the
 * `contacts` table and filtered to that set.
 */
@Composable
fun ContactsScreen(
    db: AppDatabase,
    bookContacts: Set<String>,
    /** Adds the ship to the book, returning once the ship has it; throws when it does not. */
    onAddContact: suspend (patp: String, nickname: String?) -> Unit,
    /** Removes the ship from the book, returning once the ship agrees; throws when it does not. */
    onRemoveContact: suspend (patp: String) -> Unit,
    onOpenContact: (patp: String) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val allContacts by remember { db.contacts().stream() }.collectAsState(initial = emptyList())
    var query by remember { mutableStateOf("") }
    var newPatp by remember { mutableStateOf("") }
    var newName by remember { mutableStateOf("") }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var adding by remember { mutableStateOf(false) }
    var addProblem by remember { mutableStateOf<io.nisfeb.talon.util.Problem?>(null) }
    // A remove was fire and forget: no progress, and a refusal said
    // nothing (review B1-8). Said as an add is.
    var removing by remember { mutableStateOf(emptySet<String>()) }
    var removeProblem by remember { mutableStateOf<io.nisfeb.talon.util.Problem?>(null) }

    // Any name a comet answers to: its @p, its twelve-word name, or a
    // short name or nickname of somebody already in the book.
    val namesGen by io.nisfeb.talon.ui.AzimuthNames.generation.collectAsState()
    val landed = remember(newPatp, allContacts, namesGen) {
        io.nisfeb.talon.ui.NameToShip.one(
            typed = newPatp,
            known = allContacts.map { it.ship },
            nicknameOf = { ship -> allContacts.firstOrNull { it.ship == ship }?.nickname },
        )
    }
    val asPatp = landed ?: newPatp.trim().let { if (it.startsWith("~")) it else "~$it" }
    val isValidPatp = landed != null
    val alreadyInBook = asPatp in bookContacts

    // Book members, joined to their cached contact rows, filtered by search.
    val members = remember(allContacts, bookContacts, query) {
        val q = query.trim().lowercase().removePrefix("~")
        allContacts
            .filter { it.ship in bookContacts }
            .filter {
                q.isEmpty() ||
                    it.ship.lowercase().removePrefix("~").contains(q) ||
                    (it.nickname?.lowercase()?.contains(q) == true)
            }
            .sortedBy { (it.nickname ?: it.ship).lowercase() }
    }

    Column(modifier = modifier.windowInsetsPadding(WindowInsets.safeDrawing)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            io.nisfeb.talon.ui.NavIcon(onBack = onBack)
            Text(
                "Contacts",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                modifier = Modifier.padding(start = 4.dp),
            )
        }
        HorizontalDivider()

        // Add row.
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val canAdd = isValidPatp && !alreadyInBook && !adding
                // What was typed stays until the ship has it: cleared at
                // once, a refusal left nothing to try again with, and said
                // nothing. The shell runs the write on the repo's scope, so
                // leaving Contacts does not stop it.
                val add: () -> Unit = {
                    val patp = asPatp
                    val name = newName.trim().takeIf { it.isNotBlank() }
                    adding = true
                    addProblem = null
                    scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                        try {
                            onAddContact(patp, name)
                            newPatp = ""
                            newName = ""
                        } catch (c: kotlinx.coroutines.CancellationException) {
                            throw c
                        } catch (t: Throwable) {
                            addProblem = io.nisfeb.talon.util.problemOf("Couldn't add ${shipHandle(patp)}", t)
                        } finally {
                            adding = false
                        }
                    }
                }
                OutlinedTextField(
                    value = newPatp,
                    onValueChange = { newPatp = it },
                    placeholder = { Text("~address, or a word name") },
                    // A twelve-word name fits without scrolling inside the box.
                    singleLine = false,
                    maxLines = 6,
                    keyboardOptions = io.nisfeb.talon.ui.GoKeyboard,
                    keyboardActions = io.nisfeb.talon.ui.goActions { if (canAdd) add() },
                    modifier = Modifier.weight(1f).submitOnEnter(canAdd, add),
                )
                OutlinedTextField(
                    value = newName,
                    onValueChange = { newName = it },
                    placeholder = { Text("nickname") },
                    singleLine = true,
                    keyboardOptions = io.nisfeb.talon.ui.GoKeyboard,
                    keyboardActions = io.nisfeb.talon.ui.goActions { if (canAdd) add() },
                    modifier = Modifier.weight(1f).submitOnEnter(canAdd, add),
                )
                TextButton(
                    enabled = canAdd,
                    onClick = add,
                ) { Text(if (adding) "Adding…" else "Add") }
            }
            io.nisfeb.talon.ui.ShipSuggestions(newPatp, onPick = { newPatp = it }, Modifier.padding(top = 4.dp))
            if (isValidPatp && alreadyInBook) {
                Text(
                    "Already in your contacts.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
        addProblem?.let { io.nisfeb.talon.ui.ProblemLine(it) }
        removeProblem?.let { io.nisfeb.talon.ui.ProblemLine(it) }
        HorizontalDivider()

        if (bookContacts.isNotEmpty()) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("Search contacts") },
                singleLine = true,
                modifier = Modifier.formWidth().padding(horizontal = 16.dp, vertical = 6.dp),
            )
            HorizontalDivider()
        }

        when {
            bookContacts.isEmpty() -> Text(
                "No contacts yet. Add someone by address above, or ${io.nisfeb.talon.ui.tapWord.lowercase()} " +
                    "\"Add to contacts\" on a profile.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(24.dp),
            )
            members.isEmpty() -> Text(
                "No contacts match \"$query\".",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(24.dp),
            )
            else -> LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(vertical = 4.dp),
            ) {
                items(items = members, key = { it.ship }) { c ->
                    ContactRow(
                        c = c,
                        onClick = { onOpenContact(c.ship) },
                        removing = c.ship in removing,
                        onRemove = {
                            removing = removing + c.ship
                            removeProblem = null
                            scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                                try {
                                    onRemoveContact(c.ship)
                                } catch (e: kotlinx.coroutines.CancellationException) {
                                    throw e
                                } catch (t: Throwable) {
                                    removeProblem = io.nisfeb.talon.util.problemOf("Couldn't remove ${shipHandle(c.ship)}", t)
                                } finally {
                                    removing = removing - c.ship
                                }
                            }
                        },
                    )
                    HorizontalDivider()
                }
                item { Spacer(Modifier.height(16.dp)) }
            }
        }
    }
}

@Composable
private fun ContactRow(c: ContactEntity, removing: Boolean, onClick: () -> Unit, onRemove: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Avatar(label = c.nickname ?: c.ship, url = c.avatarUrl, colorHex = c.color, size = 36.dp)
        Column(Modifier.weight(1f)) {
            if (!c.nickname.isNullOrBlank()) {
                Text(
                    c.nickname,
                    style = MaterialTheme.typography.bodyMedium
                        .copy(fontWeight = FontWeight.SemiBold),
                )
            }
            Text(
                shipHandle(c.ship),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        var menuOpen by remember { mutableStateOf(false) }
        Box {
            io.nisfeb.talon.ui.IconButton(tip = "Contact actions", onClick = { menuOpen = true }) {
                Icon(Icons.Filled.MoreVert, contentDescription = "Contact actions for ${c.nickname ?: shipHandle(c.ship)}")
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                DropdownMenuItem(
                    text = {
                        Text(
                            if (removing) "Removing…" else "Remove from contacts",
                            color = MaterialTheme.colorScheme.error,
                        )
                    },
                    enabled = !removing,
                    onClick = { menuOpen = false; onRemove() },
                )
            }
        }
    }
}
