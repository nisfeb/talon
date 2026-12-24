package io.nisfeb.talon.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.nisfeb.talon.util.PickedImage
import io.nisfeb.talon.util.problemOf
import io.nisfeb.talon.util.rememberImagePicker
import kotlinx.coroutines.launch

/**
 * Why [text] cannot be a picture, in plain words, or null when it can:
 * blank (nothing set), a web address, or a six-digit colour. A group
 * keeps a colour in its picture field, so the sheet still takes one.
 */
fun pictureValueProblem(text: String): String? {
    val t = text.trim()
    if (t.isEmpty()) return null
    if (t.startsWith("http://", ignoreCase = true) || t.startsWith("https://", ignoreCase = true)) {
        return if (t.length > 8 && !t.contains(' ')) null else "That web address is not complete."
    }
    if (t.length == 7 && t[0] == '#' && t.drop(1).all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) return null
    return "Use a web address that starts with http:// or https://, or a six-digit colour like #1A2B3C."
}

/**
 * Picks a picture: Upload leads, a link or colour is the second way, and
 * Remove shows only while there is a picture. [upload] hands the picked
 * bytes to the ship's storage and returns the address. A failure is said
 * inside the sheet, which stays. [pick] is the platform picker; tests pass
 * their own.
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun PicturePickerSheet(
    title: String,
    current: String,
    upload: suspend (PickedImage) -> String,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit,
    pick: (suspend () -> PickedImage?)? = null,
) {
    val platformPick = rememberImagePicker()
    val chooser = pick ?: platformPick
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    var linking by remember { mutableStateOf(false) }
    var link by remember { mutableStateOf("") }
    val linkProblem = if (link.isBlank()) null else pictureValueProblem(link)
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Row(
                Modifier.fillMaxWidth().clickable(enabled = !busy, role = Role.Button) {
                    problem = null
                    scope.launch {
                        val picked = runCatching { chooser() }
                            .onFailure { problem = problemOf("Couldn't read the picture", it).line }
                            .getOrNull() ?: return@launch
                        busy = true
                        runCatching { upload(picked) }
                            .onSuccess { onPick(it) }
                            .onFailure { problem = problemOf("Couldn't upload the picture", it).line }
                        busy = false
                    }
                }.padding(vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("Upload a picture", style = MaterialTheme.typography.bodyLarge)
                if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            }
            Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { linking = !linking }.padding(vertical = 12.dp)) {
                Text("Use a link or #RRGGBB", style = MaterialTheme.typography.bodyLarge)
            }
            if (linking) {
                OutlinedTextField(
                    value = link,
                    onValueChange = { link = it },
                    label = { Text("Link or colour") },
                    singleLine = true,
                    isError = linkProblem != null,
                    supportingText = linkProblem?.let { p -> { Text(p) } },
                    modifier = Modifier.formWidth(),
                )
                Button(onClick = { onPick(link.trim()) }, enabled = link.isNotBlank() && linkProblem == null) { Text("Use") }
            }
            if (current.isNotBlank()) {
                Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { onPick("") }.padding(vertical = 12.dp)) {
                    Text("Remove", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.error)
                }
            }
            problem?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        }
    }
}
