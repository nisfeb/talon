package io.nisfeb.talon.ui.screens

import io.nisfeb.talon.ui.TalonDialog
import io.nisfeb.talon.ui.DialogAction
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import coil3.compose.AsyncImage
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import io.nisfeb.talon.ui.OutlinedButton
import io.nisfeb.talon.ui.OutlinedTextField
import io.nisfeb.talon.ui.submitOnCmdEnter
import androidx.compose.material3.Text
import io.nisfeb.talon.ui.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.nisfeb.talon.urbit.TlonChatRepo
import io.nisfeb.talon.util.decodeImageDimensions
import io.nisfeb.talon.util.rememberImagePicker
import kotlinx.coroutines.launch

/**
 * Compose a new notebook (%diary) post. Plain markdown body: paragraphs,
 * `# heading` / `## subhead` / `### sub-sub`, fenced code (```), and
 * `> blockquote`. Anything else passes through as plain text.
 */
@Composable
fun NotebookComposeScreen(
    repo: TlonChatRepo,
    whom: String,
    onBack: () -> Unit,
    onPosted: () -> Unit,
    modifier: Modifier = Modifier,
    /** When non-null, edit that post instead of creating a new one. */
    editPostId: String? = null,
    initialTitle: String = "",
    initialImage: String = "",
    initialBody: String = "",
    originalSentMs: Long = 0L,
    /** The platform picker; tests pass their own. */
    pick: (suspend () -> io.nisfeb.talon.util.PickedImage?)? = null,
) {
    val fieldFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { fieldFocus.requestFocus() } }
    val scope = rememberCoroutineScope()

    // Keep this channel "focused" while composing — the notebook list is
    // unmounted underneath (mutually-exclusive App.kt branches), so without
    // this openWhom goes null and the channel's unread can re-bump / not
    // clear on navigate-away. See GalleryPostScreen for the full rationale.
    DisposableEffect(whom) {
        repo.setOpenChat(whom)
        onDispose { repo.setOpenChat(null) }
    }

    val isEdit = editPostId != null

    var title by remember { mutableStateOf(initialTitle) }
    var imageUrl by remember { mutableStateOf(initialImage) }
    var body by remember { mutableStateOf(initialBody) }
    var sending by remember { mutableStateOf(false) }
    var uploading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<io.nisfeb.talon.util.Problem?>(null) }
    var confirmDiscard by remember { mutableStateOf(false) }
    val dirty = title != initialTitle || imageUrl != initialImage || body != initialBody
    // System back must ask the same question the toolbar arrow does —
    // App.kt's own back handler would otherwise silently discard the
    // draft. Composed deeper than App.kt's handler, so it wins while
    // dirty and falls through once clean or confirmed.
    io.nisfeb.talon.ui.PlatformBackHandler(enabled = dirty) { confirmDiscard = true }

    val platformPick = rememberImagePicker()
    val pickImage = pick ?: platformPick
    // A cover is uploaded; a link is the second way, shown on request.
    var linking by remember { mutableStateOf(false) }
    val onPickCover: () -> Unit = {
        scope.launch {
            val picked = runCatching { pickImage() }
                .onFailure { error = io.nisfeb.talon.util.problemOf("Couldn't read the image", it) }
                .getOrNull() ?: return@launch
            uploading = true
            error = null
            runCatching {
                // Bounds-only decode validates the bytes are a real image
                // without allocating the full bitmap. Null means the
                // picker handed us something we can't decode — bail
                // before uploading. Mirrors ProfileEditScreen.
                if (decodeImageDimensions(picked.bytes) == null) {
                    error("not a valid image")
                }
                repo.uploadImage(picked.bytes, picked.mimeType, picked.displayName)
            }.onSuccess { imageUrl = it }
                .onFailure { error = io.nisfeb.talon.util.problemOf("Couldn't upload the image", it) }
            uploading = false
        }
    }

    val canPost = title.trim().isNotEmpty() && !sending && !uploading
    val sendPost: () -> Unit = {
        sending = true
        error = null
        scope.launch {
            runCatching {
                if (isEdit) {
                    repo.editNotebookPost(
                        nest = whom,
                        postId = editPostId!!,
                        title = title.trim(),
                        image = imageUrl.trim(),
                        bodyMarkdown = body,
                        originalSentMs = originalSentMs,
                    )
                } else {
                    repo.sendNotebookPost(
                        nest = whom,
                        title = title.trim(),
                        image = imageUrl.trim(),
                        bodyMarkdown = body,
                    )
                }
            }.onSuccess {
                sending = false
                onPosted()
            }.onFailure {
                error = io.nisfeb.talon.util.problemOf("Couldn't post", it)
                sending = false
            }
        }
    }

    Column(modifier = modifier.windowInsetsPadding(WindowInsets.safeDrawing).submitOnCmdEnter(canPost, sendPost)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // A long-form draft lives only in memory — confirm before an
            // accidental back-tap destroys it.
            io.nisfeb.talon.ui.IconButton(tip = "Back", onClick = { if (dirty) confirmDiscard = true else onBack() }) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
            }
            Text(
                if (isEdit) "Edit notebook post" else "New notebook post",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                modifier = Modifier.padding(start = 4.dp).weight(1f),
            )
            TextButton(
                enabled = canPost,
                onClick = sendPost,
            ) {
                Text(
                    when {
                        sending && isEdit -> "Saving…"
                        sending -> "Posting…"
                        isEdit -> "Save"
                        else -> "Post"
                    },
                )
            }
        }
        HorizontalDivider()

        io.nisfeb.talon.ui.FormColumn(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .imePadding()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedTextField(
                value = title,
                onValueChange = { title = it },
                label = { Text("Title") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().focusRequester(fieldFocus),
            )
            if (imageUrl.isNotBlank()) {
                AsyncImage(
                    model = imageUrl,
                    contentDescription = "Cover image",
                    filterQuality = androidx.compose.ui.graphics.FilterQuality.Medium,
                    modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(12.dp)),
                )
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(
                    enabled = !uploading,
                    onClick = onPickCover,
                ) { Text(if (imageUrl.isBlank()) "Upload cover image" else "Replace") }
                if (imageUrl.isNotBlank()) {
                    TextButton(enabled = !uploading, onClick = { imageUrl = "" }) { Text("Remove") }
                }
                if (!linking) {
                    TextButton(onClick = { linking = true }) { Text("Use a link instead") }
                }
            }
            if (linking) {
                OutlinedTextField(
                    value = imageUrl,
                    onValueChange = { imageUrl = it },
                    label = { Text("Cover image URL (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (uploading) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.padding(end = 4.dp),
                        strokeWidth = 2.dp,
                    )
                    Text(
                        "Uploading…",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            OutlinedTextField(
                value = body,
                onValueChange = { body = it },
                label = { Text("Body (markdown)") },
                placeholder = {
                    Text(
                        "Write your post.\n\n" +
                            "Use # / ## / ### for headings,\n" +
                            "``` fences for code, > for quotes.",
                    )
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(400.dp),
            )
            error?.let { io.nisfeb.talon.ui.ProblemLine(it) }
            Spacer(Modifier.height(24.dp))
        }
    }

    if (confirmDiscard) {
        TalonDialog(
            onDismissRequest = { confirmDiscard = false },
            title = "Discard this draft?",
            confirm = null,
            danger = DialogAction("Discard") {
                    confirmDiscard = false
                    onBack()
                },
            cancel = DialogAction("Keep writing") { confirmDiscard = false },
            text = { Text("Your changes will be lost.") },
        )
    }
}
