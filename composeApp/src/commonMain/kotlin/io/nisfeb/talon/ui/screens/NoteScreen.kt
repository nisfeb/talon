package io.nisfeb.talon.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import io.nisfeb.talon.ui.OutlinedTextField
import io.nisfeb.talon.ui.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import io.nisfeb.talon.ui.theme.accentInk
import io.nisfeb.talon.urbit.NotesFlag
import io.nisfeb.talon.urbit.TlonChatRepo
import kotlinx.coroutines.launch
import io.nisfeb.talon.ui.icons.TalonIcons

/**
 * A single Markdown note: rendered for reading, raw for editing.
 *
 * Saving sends the revision the editor opened. If someone else edited
 * the note meanwhile the host rejects the write, and we surface that
 * rather than silently overwriting their work — the user keeps their
 * draft and can reconcile.
 */
@Composable
fun NoteScreen(
    repo: TlonChatRepo,
    whom: String,
    noteId: Long,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val flag = remember(whom) { NotesFlag.parse(whom) }
    if (flag == null) {
        Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("Not a notebook: $whom")
        }
        return
    }

    // A note is read in its notebook: see [NotesChannelScreen].
    DisposableEffect(whom) {
        homeSnapshotZeroUnread(whom)
        repo.setOpenChat(whom)
        onDispose { repo.setOpenChat(null) }
    }

    val scope = rememberCoroutineScope()
    val note by remember(flag, noteId) { repo.notes.streamNote(flag, noteId) }
        .collectAsState(initial = null)

    var editing by remember(noteId) { mutableStateOf(false) }
    var draft by remember(noteId) { mutableStateOf("") }
    /** Revision the draft was opened against, for conflict detection. */
    var baseRevision by remember(noteId) { mutableStateOf(0L) }
    var conflict by remember(noteId) { mutableStateOf(false) }
    /** Why the last save did not go, where it was not the note moving on. */
    var saveProblem by remember(noteId) { mutableStateOf<String?>(null) }
    var confirmDelete by remember(noteId) { mutableStateOf(false) }
    /** False only while we're still waiting for the row to show up. */
    var settled by remember(noteId) { mutableStateOf(false) }
    /** Null until the host has said: the publish button waits for it. */
    var published by remember(noteId) { mutableStateOf<Boolean?>(null) }
    var confirmPublish by remember(noteId) { mutableStateOf(false) }
    var publicPath by remember(noteId) { mutableStateOf<String?>(null) }
    /** In-flight save; disables the check button so a double-tap can't
     *  send a stale baseRevision and trigger a false conflict. */
    var saving by remember(noteId) { mutableStateOf(false) }
    /** Publish / unpublish / delete failures — these otherwise fail
     *  with no visible change at all. */
    var actionError by remember(noteId) { mutableStateOf<String?>(null) }

    // Ask the host what's published rather than tracking it locally —
    // someone else with edit rights may have published or pulled this.
    LaunchedEffect(noteId, flag) {
        // Matches NotesParser.publishedKeys: "<host>/<name>#<id>".
        val key = "${flag.flagString}#$noteId"
        published = repo.notes.publishedKeys()?.contains(key)
        if (published == true) publicPath = io.nisfeb.talon.urbit.NotesPaths.publicPath(flag, noteId)
    }

    LaunchedEffect(noteId, note) {
        if (note != null) {
            settled = true
        } else {
            // Long enough to cover a join + scry on a slow ship, short
            // enough that a missing note doesn't read as a hang.
            kotlinx.coroutines.delay(6_000)
            settled = true
        }
    }

    // Seed the draft when entering edit mode, not on every emission —
    // a stream update mid-edit must not wipe what's being typed.
    LaunchedEffect(editing) {
        if (editing) {
            note?.let {
                draft = it.bodyMd
                baseRevision = it.revision
            }
        }
    }

    Column(
        modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .imePadding(),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            io.nisfeb.talon.ui.IconButton(tip = "Back", onClick = { if (editing) editing = false else onBack() }) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
            }
            Column(Modifier.weight(1f)) {
                Text(
                    note?.title?.ifBlank { "Untitled" } ?: "Note",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                note?.let {
                    Text(
                        if (it.pending) "saving…" else "rev ${it.revision}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (editing) {
                io.nisfeb.talon.ui.IconButton(tip = "Save", enabled = !saving,
                    onClick = {
                        val body = draft
                        saving = true
                        saveProblem = null
                        actionError = null
                        scope.launch {
                            val said = repo.notes.updateNote(flag, noteId, body, baseRevision)
                            saving = false
                            // Each failure as what it is: it was always "changed
                            // on the ship", a ship down and a reader's save too.
                            when (said) {
                                null -> editing = false
                                io.nisfeb.talon.urbit.NotesRepo.NOTE_CHANGED -> conflict = true
                                // Gone to a host still to answer: taken, and said calmly.
                                io.nisfeb.talon.urbit.NotesRepo.SAVE_SENT -> { editing = false; actionError = said }
                                else -> saveProblem = said
                            }
                        }
                    },
                ) {
                    if (saving) {
                        CircularProgressIndicator(Modifier.padding(12.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Filled.Check, contentDescription = "Save")
                    }
                }
            } else {
                io.nisfeb.talon.ui.IconButton(tip = "Edit", onClick = { editing = true }) {
                    Icon(Icons.Filled.Edit, contentDescription = "Edit")
                }
                if (published != null) io.nisfeb.talon.ui.IconButton(tip = if (published == true) "Unpublish" else "Publish to web", onClick = {
                    if (published == true) {
                        actionError = null
                        scope.launch {
                            if (repo.notes.unpublishNote(flag, noteId)) {
                                published = false
                                publicPath = null
                            } else {
                                actionError =
                                    "Couldn't unpublish — check your connection and try again."
                            }
                        }
                    } else {
                        confirmPublish = true
                    }
                }) {
                    Icon(
                        TalonIcons.Public,
                        contentDescription = if (published == true) "Unpublish" else "Publish to web",
                        tint = if (published == true) {
                            MaterialTheme.accentInk
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
                io.nisfeb.talon.ui.IconButton(tip = "Delete", onClick = { confirmDelete = true }) {
                    Icon(Icons.Filled.Delete, contentDescription = "Delete")
                }
            }
        }

        publicPath?.let { path ->
            // Show the whole link, not a path — the point of publishing
            // is handing someone a URL.
            val full = (repo.shipBaseUrl?.trimEnd('/') ?: "") + path
            Column(
                Modifier.fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
            ) {
                Text(
                    "Published — anyone with this link can read it",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.accentInk,
                )
                SelectionContainer {
                    Text(
                        full,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        (saveProblem.takeIf { editing } ?: actionError)?.let {
            Text(
                it,
                color = if (it == io.nisfeb.talon.urbit.NotesRepo.SAVE_SENT) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }

        when {
            // A null row means "not synced yet" at first and "no such
            // note" forever after, and spinning on the second case leaves
            // the user stuck. Give the sync a bounded window, then say so.
            note == null && !settled -> Box(
                Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) { CircularProgressIndicator() }
            note == null -> Box(
                Modifier.fillMaxSize().padding(24.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    "This note isn't here — it may have been deleted, or it " +
                        "belongs to a different notebook.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            editing -> OutlinedTextField(
                value = draft,
                onValueChange = { draft = it },
                modifier = Modifier.fillMaxSize().padding(12.dp),
                label = { Text("Markdown") },
            )
            else -> Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val body = note?.bodyMd.orEmpty()
                if (body.isBlank()) {
                    Text(
                        "This note is empty.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    // Drawn as chat draws a message: the same blocks (nested
                    // lists, quotes, tables, images) and the same inline styles.
                    // It had its own small renderer, which drew no sub-list.
                    val parts = remember(body) {
                        io.nisfeb.talon.urbit.Story.parse(io.nisfeb.talon.urbit.MarkdownBlocks.toStory(body), expandMarkdown = false)
                    }
                    io.nisfeb.talon.ui.StoryRenderer(parts = parts, modifier = Modifier.fillMaxWidth())
                }
            }
        }
    }

    if (conflict) {
        AlertDialog(
            onDismissRequest = { conflict = false },
            title = { Text("Couldn't save") },
            text = { Text(io.nisfeb.talon.urbit.NotesRepo.NOTE_CHANGED) },
            confirmButton = { TextButton(onClick = { conflict = false }) { Text("OK") } },
        )
    }

    if (confirmPublish) {
        AlertDialog(
            onDismissRequest = { confirmPublish = false },
            title = { Text("Publish to the web?") },
            text = {
                Text(
                    "This puts a copy of the note on the public internet, " +
                        "served from your Groundwire node. Anyone with the link can read " +
                        "it — no Urbit account needed, and search engines may " +
                        "index it. You can unpublish at any time.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmPublish = false
                    actionError = null
                    scope.launch {
                        publicPath = repo.notes.publishNote(flag, noteId)
                        published = publicPath != null
                        if (publicPath == null) {
                            actionError =
                                "Couldn't publish — check your connection and try again."
                        }
                    }
                }) { Text("Publish") }
            },
            dismissButton = {
                TextButton(onClick = { confirmPublish = false }) { Text("Cancel") }
            },
        )
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete note?") },
            text = { Text("This removes it for everyone in the notebook.") },
            confirmButton = {
                io.nisfeb.talon.ui.DestructiveTextButton(onClick = {
                    confirmDelete = false
                    actionError = null
                    scope.launch {
                        if (repo.notes.deleteNote(flag, noteId)) {
                            onBack()
                        } else {
                            actionError = "Couldn't delete — check your connection."
                        }
                    }
                }) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text("Cancel") }
            },
        )
    }
}
