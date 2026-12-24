package io.nisfeb.talon.ui.screens

import io.nisfeb.talon.ui.OutlinedTextField
import io.nisfeb.talon.ui.theme.accentInk
import io.nisfeb.talon.ui.selectedLook
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import io.nisfeb.talon.ui.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.nisfeb.talon.data.AppDatabase
import io.nisfeb.talon.ui.Avatar
import io.nisfeb.talon.urbit.TlonChatRepo
import io.nisfeb.talon.util.decodeImageDimensions
import io.nisfeb.talon.util.rememberImagePicker
import kotlinx.coroutines.launch
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll

@Composable
fun ProfileEditScreen(
    db: AppDatabase,
    repo: TlonChatRepo,
    ourPatp: String,
    onBack: () -> Unit,
    /** Reads this ship's public keys out of Azimuth, for showing and copying.
     *  Comets have no Azimuth point; the section says so rather than asking. */
    keys: io.nisfeb.talon.ui.AzimuthRpc = io.nisfeb.talon.ui.AzimuthRpc.None,
    /** Signs and checks through this ship's Lattice. Null where there is none. */
    signer: io.nisfeb.talon.urbit.LatticeSign? = null,
    /** The shell's sections, whose every way out asks here first while edits are unsaved. */
    sections: io.nisfeb.talon.ui.Sections? = null,
    modifier: Modifier = Modifier,
    /** Picks the photo, for a test. Null opens the platform's picker. */
    pick: (suspend () -> io.nisfeb.talon.util.PickedImage?)? = null,
) {
    val scope = rememberCoroutineScope()

    var nickname by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("") }
    var bio by remember { mutableStateOf("") }
    var avatarUrl by remember { mutableStateOf<String?>(null) }
    var color by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var uploading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<io.nisfeb.talon.util.Problem?>(null) }
    /** The profile as last read, to tell an edit from none. */
    var loaded by remember { mutableStateOf<List<String?>>(listOf("", "", "", null, null)) }
    var shipKeys by remember(ourPatp) { mutableStateOf<io.nisfeb.talon.ui.AzimuthRpc.Keys?>(null) }
    var keysProblem by remember(ourPatp) { mutableStateOf<String?>(null) }
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    var copied by remember(ourPatp) { mutableStateOf(false) }
    var signing by remember(ourPatp) { mutableStateOf(false) }

    LaunchedEffect(ourPatp, keys) {
        if (ourPatp.isBlank()) return@LaunchedEffect
        // A host with no %azimuth-rpc wires None; asking can only fail.
        if (keys === io.nisfeb.talon.ui.AzimuthRpc.None) return@LaunchedEffect
        // A comet is not in Azimuth at all, so asking can only fail.
        if (io.nisfeb.talon.ui.isComet(ourPatp)) {
            keysProblem = "This is a comet: its address is the fingerprint of its own keys, so " +
                "Azimuth holds no point for it. A Groundwire comet is attested on Bitcoin instead. " +
                "Signing and checking still work; they use the key your node publishes."
            return@LaunchedEffect
        }
        keys.keys(ourPatp).fold(
            onSuccess = { k ->
                shipKeys = k
                keysProblem = if (k == null) "Azimuth holds no keys for this node." else null
            },
            onFailure = { keysProblem = "Could not read your keys from your node's Azimuth mirror." },
        )
    }

    LaunchedEffect(ourPatp) {
        // What is kept here at once: the form sat empty while the ship was
        // asked, seconds on a busy one.
        db.contacts().get(ourPatp)?.let { c ->
            nickname = c.nickname.orEmpty()
            status = c.status.orEmpty()
            bio = c.bio.orEmpty()
            avatarUrl = c.avatarUrl
            color = c.color
            loaded = listOf(nickname, status, bio, avatarUrl, color)
        }
        // Then the ship's own copy: an edit made in another client of the
        // same ship would otherwise be saved over with what Talon last saw.
        // It fills each field nobody has typed in since; one typed in keeps
        // what was typed.
        runCatching { repo.refreshSelf() }
        val c = db.contacts().get(ourPatp) ?: return@LaunchedEffect
        val was = loaded
        if (nickname == was[0]) nickname = c.nickname.orEmpty()
        if (status == was[1]) status = c.status.orEmpty()
        if (bio == was[2]) bio = c.bio.orEmpty()
        if (avatarUrl == was[3]) avatarUrl = c.avatarUrl
        if (color == was[4]) color = c.color
        loaded = listOf(c.nickname.orEmpty(), c.status.orEmpty(), c.bio.orEmpty(), c.avatarUrl, c.color)
    }
    // Back left with whatever was typed and said nothing; it asks now.
    val dirty = listOf(nickname, status, bio, avatarUrl, color) != loaded
    var confirmDiscard by remember { mutableStateOf(false) }
    // What Discard does: back, or the leave the shell asked for (Escape,
    // the rail, the drawer), which goes where the owner was going.
    var pendingLeave by remember { mutableStateOf<(() -> Unit)?>(null) }
    fun askDiscard(leave: (() -> Unit)?) { pendingLeave = leave; confirmDiscard = true }
    // The profile opens as a page to read; Edit opens the form.
    var editing by remember { mutableStateOf(false) }
    // Which edit is open. A photo still uploading when its edit ended is
    // dropped: it would show on the page as if it had been saved.
    var edit by remember { mutableStateOf(0) }
    fun backToView() {
        edit++
        uploading = false
        nickname = loaded[0].orEmpty(); status = loaded[1].orEmpty(); bio = loaded[2].orEmpty()
        avatarUrl = loaded[3]; color = loaded[4]
        error = null
        editing = false
    }
    // Back in the form with nothing changed returns to the page; with an
    // edit it asks, and Discard leaves as before.
    // While a save is out there is no way off the screen: a refusal that came
    // after it was left was said to nobody, and the edit is not lost by waiting.
    // The arrow and the system's back are one step, so a test of the arrow
    // covers the system's, which a desktop test cannot press.
    fun back() {
        if (saving) return
        if (dirty) askDiscard(null) else if (editing) backToView() else onBack()
    }
    io.nisfeb.talon.ui.PlatformBackHandler(enabled = editing) { back() }
    DisposableEffect(sections, dirty, saving) {
        val s = sections
        if (s == null || !(dirty || saving)) return@DisposableEffect onDispose { }
        val guard: (() -> Unit) -> Unit = { leave -> if (!saving) askDiscard(leave) }
        s.guard = guard
        onDispose { if (s.guard === guard) s.guard = null }
    }
    if (confirmDiscard) io.nisfeb.talon.ui.ConfirmDestructive(
        title = "Discard your changes?",
        text = "What you changed here is not saved.",
        confirm = "Discard",
        onConfirm = { confirmDiscard = false; (pendingLeave ?: onBack)() },
        onDismiss = { confirmDiscard = false },
    )

    val platformPick = rememberImagePicker()
    val pickImage = pick ?: platformPick
    val onPickAvatar: () -> Unit = {
        scope.launch {
            // Guard-AND-SET before the picker suspension: checking
            // alone left the window open — two taps both saw
            // uploading == false while the first sat inside
            // pickImage(), and both uploads then raced for avatarUrl.
            if (uploading) return@launch
            uploading = true
            error = null
            val mine = edit
            val picked = runCatching { pickImage() }
                .onFailure { if (mine == edit) error = io.nisfeb.talon.util.problemOf("Couldn't read the image", it) }
                .getOrNull()
            if (picked == null) {
                if (mine == edit) uploading = false
                return@launch
            }
            runCatching {
                // Bounds-only decode validates the bytes are a real
                // image without allocating the full bitmap. Null means
                // the picker handed us something we can't decode —
                // bail before uploading.
                if (decodeImageDimensions(picked.bytes) == null) {
                    error("not a valid image")
                }
                repo.uploadImage(picked.bytes, picked.mimeType, picked.displayName)
            }.also { if (mine != edit) return@launch }
                .onSuccess { avatarUrl = it }
                .onFailure { e -> error = io.nisfeb.talon.util.problemOf("Couldn't upload the avatar", e) }
            uploading = false
        }
    }

    val hasKeys = keys !== io.nisfeb.talon.ui.AzimuthRpc.None || signer != null
    val profileSections = remember(hasKeys) {
        ProfileSection.entries.filter { it != ProfileSection.Keys || hasKeys }
    }
    var section by remember { mutableStateOf(ProfileSection.Profile) }

    Column(modifier = modifier.windowInsetsPadding(WindowInsets.safeDrawing)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            io.nisfeb.talon.ui.NavIcon(onBack = { back() })
            Text(
                if (editing) "Edit profile" else "My profile",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                modifier = Modifier.padding(start = 4.dp),
            )
        }
        HorizontalDivider()

        // Each kind of thing in its own section, picked from a side menu
        // (a row of tabs on a narrow screen): the profile people see, the
        // ship's names, its keys, and the invite code.
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val wide = maxWidth >= 600.dp
            val body: @Composable () -> Unit = {
                io.nisfeb.talon.ui.FormColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    when (section) {
                        ProfileSection.Profile -> if (!editing) {
                            // A column, so Edit sits by what it edits on a wide pane.
                            io.nisfeb.talon.ui.CappedColumn(560.dp) {
                                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    ProfileView(
                                        ourPatp = ourPatp, nickname = nickname, status = status, bio = bio,
                                        avatarUrl = avatarUrl, color = color, onEdit = { editing = true },
                                    )
                                }
                            }
                        } else {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Avatar(
                                        label = nickname.ifBlank { ourPatp },
                                        url = avatarUrl,
                                        colorHex = color,
                                        size = 56.dp,
                                        onClick = onPickAvatar,
                                    )
                                    if (uploading) CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(28.dp))
                                }
                                TextButton(onClick = onPickAvatar, enabled = !uploading) { Text("Change photo") }
                            }
                            OutlinedTextField(
                                value = nickname,
                                onValueChange = { nickname = it },
                                label = { Text("Nickname") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            OutlinedTextField(
                                value = status,
                                onValueChange = { status = it },
                                label = { Text("Status") },
                                placeholder = { Text("What are you up to?") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            OutlinedTextField(
                                value = bio,
                                onValueChange = { bio = it },
                                label = { Text("Bio") },
                                minLines = 2,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    "Color",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(end = 12.dp),
                                )
                                ColorSwatchRow(selected = color, onPick = { color = it })
                            }
                            error?.let { io.nisfeb.talon.ui.ProblemLine(it) }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                            ) {
                                TextButton(
                                    onClick = { if (dirty) askDiscard { backToView() } else backToView() },
                                    enabled = !saving,
                                ) { Text("Cancel") }
                                Button(
                                    onClick = {
                                        saving = true
                                        error = null
                                        scope.launch {
                                            runCatching {
                                                repo.updateProfile(
                                                    nickname = nickname,
                                                    bio = bio,
                                                    avatarUrl = avatarUrl,
                                                    status = status,
                                                    // "—" is no colour: sent as a clear, not left as it was.
                                                    color = color.orEmpty(),
                                                )
                                            }.onFailure { e ->
                                                error = io.nisfeb.talon.util.problemOf("Couldn't save your profile", e)
                                            }.onSuccess { onBack() }
                                            saving = false
                                        }
                                    },
                                    enabled = !saving && !uploading,
                                ) { Text(if (saving) "Saving…" else "Save") }
                            }
                        }
                        ProfileSection.Identity -> {
                            // A comet is its word name everywhere else, so it is
                            // here too, whole, above the @p it stands for.
                            val namesGen by io.nisfeb.talon.ui.AzimuthNames.generation.collectAsState()
                            remember(ourPatp, namesGen) { io.nisfeb.talon.ui.Mnemonym.forShip(ourPatp) }?.let { nym ->
                                LabelledLine("Name", nym)
                            }
                            io.nisfeb.talon.ui.GroundwireLine(ourPatp)
                            // Tap to copy: a comet's @p is fifty-six characters
                            // nobody types, and some places still want it.
                            var patpCopied by remember(ourPatp) { mutableStateOf(false) }
                            Column(modifier = Modifier.clickable {
                                clipboard.setText(androidx.compose.ui.text.AnnotatedString(ourPatp))
                                patpCopied = true
                            }) {
                                Text("Address", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(
                                    if (patpCopied) "Copied $ourPatp" else ourPatp,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (patpCopied) MaterialTheme.accentInk else MaterialTheme.colorScheme.onSurface,
                                )
                            }
                        }
                        ProfileSection.Keys -> {
                            // The ship's own networking keys, which are public:
                            // whatever registry attests the ship already
                            // publishes them, so anyone can read them.
                            if (keys !== io.nisfeb.talon.ui.AzimuthRpc.None) {
                                val k = shipKeys
                                if (k == null) {
                                    Text(
                                        keysProblem ?: "Reading your keys…",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                } else {
                                    Text(
                                        "Your node's networking keys, as Azimuth holds them.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    KeyLine("Signing", k.auth)
                                    KeyLine("Encryption", k.crypt)
                                    TextButton(onClick = {
                                        clipboard.setText(androidx.compose.ui.text.AnnotatedString(io.nisfeb.talon.ui.shipKeyBlock(ourPatp, k)))
                                        copied = true
                                    }) { Text(if (copied) "Copied" else "Copy keys") }
                                }
                            }
                            if (signer != null) {
                                Text(
                                    "Sign something with this node's key, or check what someone else signed.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                TextButton(onClick = { signing = true }) { Text("Sign or check") }
                            }
                        }
                        ProfileSection.Invite -> {
                            // A code to post where people will see it. Someone
                            // who runs a group scans it from the + screen.
                            io.nisfeb.talon.ui.ShareQr(
                                link = io.nisfeb.talon.urbit.TalonLink.forInviteMe(ourPatp),
                                title = "Invite me",
                                caption = "Post this anywhere. Someone who scans it in Groundwire can message you or invite you to their groups.",
                                fileName = "invite-" + ourPatp.removePrefix("~"),
                            )
                        }
                    }
                }
            }
            if (wide) {
                Row(Modifier.fillMaxSize()) {
                    Column(
                        modifier = Modifier.width(176.dp).fillMaxHeight().padding(8.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        for (s in profileSections) SectionNavItem(s.label, s == section) { section = s }
                    }
                    androidx.compose.material3.VerticalDivider()
                    Box(Modifier.weight(1f)) { body() }
                }
            } else {
                Column(Modifier.fillMaxSize()) {
                    Row(
                        modifier = Modifier.fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        for (s in profileSections) SectionNavItem(s.label, s == section) { section = s }
                    }
                    HorizontalDivider()
                    body()
                }
            }
        }
    }

    if (signing && signer != null) {
        io.nisfeb.talon.ui.SignVerifyDialog(signer = signer, ourShip = ourPatp, onDismiss = { signing = false })
    }
}

/** Your profile as others see it, with Edit. */
@Composable
private fun ProfileView(
    ourPatp: String,
    nickname: String,
    status: String,
    bio: String,
    avatarUrl: String?,
    color: String?,
    onEdit: () -> Unit,
) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Avatar(label = nickname.ifBlank { ourPatp }, url = avatarUrl, colorHex = color, size = 96.dp)
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                nickname.ifBlank { ourPatp },
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
            )
            if (nickname.isNotBlank()) Text(ourPatp, style = MaterialTheme.typography.bodySmall, color = muted)
            if (status.isNotBlank()) Text(status, style = MaterialTheme.typography.bodyMedium)
        }
    }
    Text(
        bio.ifBlank { "Nothing here yet" },
        style = MaterialTheme.typography.bodyMedium,
        color = if (bio.isBlank()) muted else MaterialTheme.colorScheme.onSurface,
    )
    // A colour that does not parse is left out, not a crash.
    val swatch = color?.takeIf { it.isNotBlank() }?.let { runCatching { parseSwatch(it) }.getOrNull() }
    if (swatch != null) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Color", style = MaterialTheme.typography.labelMedium, color = muted)
            Box(
                Modifier.size(20.dp).clip(CircleShape).background(swatch)
                    .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape),
            )
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        Button(onClick = onEdit) { Text("Edit") }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ColorSwatchRow(
    selected: String?,
    onPick: (String?) -> Unit,
) {
    val palette = remember {
        listOf(
            "#F44336", "#E91E63", "#9C27B0", "#673AB7", "#3F51B5",
            "#2196F3", "#00BCD4", "#009688", "#4CAF50", "#8BC34A",
            "#CDDC39", "#FFC107", "#FF9800", "#FF5722", "#795548",
            "#607D8B", "#222222", "#666666",
        )
    }
    // Compact where a pointer picks; a finger needs the old 32dp.
    val swatch = if (io.nisfeb.talon.ui.isTouchPrimary) 32.dp else 20.dp
    FlowRow(
        modifier = Modifier,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(
            modifier = Modifier
                .size(swatch)
                .clip(CircleShape)
                .border(
                    width = if (selected.isNullOrBlank()) 2.dp else 1.dp,
                    color = if (selected.isNullOrBlank()) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.outline,
                    shape = CircleShape,
                )
                .clickable { onPick(null) },
            contentAlignment = Alignment.Center,
        ) {
            Text(
                "—",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        for (hex in palette) {
            val isSel = selected?.equals(hex, ignoreCase = true) == true
            Box(
                modifier = Modifier
                    .size(swatch)
                    .clip(CircleShape)
                    .background(parseSwatch(hex))
                    .border(
                        width = if (isSel) 2.dp else 0.dp,
                        color = if (isSel) MaterialTheme.colorScheme.primary else Color.Transparent,
                        shape = CircleShape,
                    )
                    .clickable { onPick(hex) },
            )
        }
    }
}

private fun parseSwatch(hex: String): Color {
    val h = hex.removePrefix("#")
    val r = h.substring(0, 2).toInt(16)
    val g = h.substring(2, 4).toInt(16)
    val b = h.substring(4, 6).toInt(16)
    return Color(r, g, b)
}


/** One key, labelled, wrapping rather than trailing off the screen. */
@Composable
private fun KeyLine(label: String, key: String) {
    Column(modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(key, style = MaterialTheme.typography.bodySmall)
    }
}


/** The profile screen's sections, one kind of thing each. */
private enum class ProfileSection(val label: String) {
    Profile("Profile"),
    Identity("Identity"),
    Keys("Public keys"),
    Invite("Invite me"),
}

/** One section in a side menu or tab row: highlighted while it is open. */
@Composable
internal fun SectionNavItem(label: String, selected: Boolean, onClick: () -> Unit) {
    Text(
        label,
        style = MaterialTheme.typography.labelLarge.copy(
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
        ),
        color = if (selected) MaterialTheme.accentInk else MaterialTheme.colorScheme.onSurface,
        modifier = Modifier
            .selectedLook(selected)
            .selectable(selected = selected, role = androidx.compose.ui.semantics.Role.Tab, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
    )
}

/** A small label over its value. */
@Composable
private fun LabelledLine(label: String, value: String) {
    Column {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}
