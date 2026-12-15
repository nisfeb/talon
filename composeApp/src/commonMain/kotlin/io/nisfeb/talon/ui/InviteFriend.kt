package io.nisfeb.talon.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/**
 * Inviting a friend to Groundwire:
 *  - Enter a friend's email address (opens a pre-filled email invite) or
 *    phone number (sends the Infinitum SMS "There's a message waiting for
 *    you on Groundwire" invite without leaking private message text).
 *  - Import device contacts on supported platforms (iOS `CNContactStore`)
 *    for 1-tap invites, keeping the address book local to the device.
 *  - Share via the system share sheet, copy the invite text, or show a QR
 *    code to scan in person.
 */

/** Where a friend gets Groundwire. One place to change when there is a landing page. */
const val GROUNDWIRE_INSTALL_URL = "https://github.com/nisfeb/talon/releases/latest"

/** The whole invitation, ready to paste or send. [name] is how the friend knows the owner, if set. */
fun groundwireInviteMessage(ship: String, name: String? = null, installUrl: String = GROUNDWIRE_INSTALL_URL): String {
    val who = name?.trim()?.takeIf { it.isNotEmpty() && it != ship }
    val hello = if (who != null) "It's $who. " else ""
    return buildString {
        append(hello)
        append("I'm on Groundwire, a private messenger where your messages live on a server you own. Come chat with me there.\n\n")
        append("1. Get Groundwire: ").append(installUrl).append(" (on iPhone, search Groundwire on the App Store)\n")
        // Only the ship: no system registers the app's talon:// links, so
        // tapped in the friend's messages app one opened nothing.
        append("2. Add me: ").append(ship)
    }
}

/**
 * Hands text to the platform's share sheet. Android and iOS wire the system
 * chooser; a host with no share sheet (desktop, or a platform not wired
 * yet) leaves [NoopTextSharer], which says it could not, and the caller
 * copies the text instead.
 */
fun interface TextSharer {
    /** True when a share sheet opened with [text]. */
    fun share(text: String, subject: String): Boolean
}

val NoopTextSharer = TextSharer { _, _ -> false }

/** The host's share sheet; Android and iOS provide their system chooser. */
val LocalTextSharer = staticCompositionLocalOf { NoopTextSharer }

/**
 * One tap to invite: the share sheet where there is one, else the
 * message is copied. Returns what to tell the owner, or null when the
 * share sheet took over.
 */
@Composable
fun rememberInviteFriend(ship: String?, name: String? = null): () -> String? {
    val sharer = LocalTextSharer.current
    val clipboard = LocalClipboardManager.current
    return remember(ship, name, sharer) {
        {
            if (ship == null) {
                "Sign in to a node first: the invite says who to add."
            } else {
                val text = groundwireInviteMessage(ship, name)
                if (sharer.share(text, "Join me on Groundwire")) null
                else {
                    clipboard.setText(AnnotatedString(text))
                    "Invite copied. Paste it to a friend in any app."
                }
            }
        }
    }
}

private const val CONTACTS_PAGE_SIZE = 25

/**
 * The invite card at the top of Invites: direct email or phone-number
 * entry (SMS via Infinitum's "message waiting on Groundwire" service),
 * 1-tap iOS Contacts import where supported, share sheet, copy, and QR.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun InviteFriendCard(ship: String?, name: String? = null, modifier: Modifier = Modifier) {
    val invite = rememberInviteFriend(ship, name)
    val clipboard = LocalClipboardManager.current
    val uriHandler = LocalUriHandler.current
    val inviteService = LocalFriendInviteService.current
    val portalSignedIn by inviteService.isSignedIn.collectAsState()
    val contactsImporter = LocalDeviceContactsImporter.current
    val canImportContacts = isDeviceContactsImportSupported || contactsImporter !== NoopDeviceContactsImporter
    val scope = rememberCoroutineScope()

    var recipientInput by remember(ship) { mutableStateOf("") }
    var inputError by remember(ship) { mutableStateOf<String?>(null) }
    var sendingKey by remember(ship) { mutableStateOf<String?>(null) }
    var note by remember(ship) { mutableStateOf<String?>(null) }
    var errorNote by remember(ship) { mutableStateOf<String?>(null) }
    var fallbackPhone by remember(ship) { mutableStateOf<InviteRecipient.Phone?>(null) }
    var fallbackClearInput by remember(ship) { mutableStateOf(false) }
    var showQr by remember(ship) { mutableStateOf(false) }

    var portalSignInOpen by remember(ship) { mutableStateOf(false) }
    var portalEmail by remember(ship) { mutableStateOf("") }
    var portalTokenInput by remember(ship) { mutableStateOf("") }
    var portalLinkSent by remember(ship) { mutableStateOf(false) }
    var portalAuthBusy by remember(ship) { mutableStateOf<String?>(null) }
    var portalAuthError by remember(ship) { mutableStateOf<String?>(null) }

    var contactsOpen by remember(ship) { mutableStateOf(false) }
    var contactsLoading by remember(ship) { mutableStateOf(false) }
    var importedContacts by remember(ship) { mutableStateOf<List<DeviceContact>?>(null) }
    var contactsError by remember(ship) { mutableStateOf<String?>(null) }
    var contactQuery by remember(ship) { mutableStateOf("") }
    var visibleContactsLimit by remember(ship) { mutableStateOf(CONTACTS_PAGE_SIZE) }
    var invitedRecipients by remember(ship) { mutableStateOf<Set<String>>(emptySet()) }
    var selectedContactTargets by remember(ship) { mutableStateOf<Map<String, String>>(emptyMap()) }

    val parsedInput = remember(recipientInput) { classifyInviteRecipient(recipientInput) }

    fun sendPhoneViaDevice(phone: InviteRecipient.Phone, clearInputOnSuccess: Boolean) {
        if (ship == null) {
            note = "Sign in to a node first: the invite says who to add."
            return
        }
        val uri = inviteSmsUri(phone.e164, ship, name)
        val opened = runCatching { uriHandler.openUri(uri) }.isSuccess
        if (opened) {
            invitedRecipients = invitedRecipients + phone.dedupeKey
            note = "SMS invite opened for ${phone.display}."
            if (clearInputOnSuccess) recipientInput = ""
        } else {
            note = invite()
        }
    }

    fun sendToRecipient(recipient: InviteRecipient, key: String, clearInputOnSuccess: Boolean) {
        note = null
        errorNote = null
        fallbackPhone = null
        fallbackClearInput = false
        inputError = null

        if (ship == null) {
            note = "Sign in to a node first: the invite says who to add."
            return
        }

        when (recipient) {
            InviteRecipient.Empty -> {
                inputError = "Enter an email address or phone number."
            }

            is InviteRecipient.Invalid -> {
                inputError = recipient.reason
            }

            is InviteRecipient.Email -> {
                val uri = inviteMailtoUri(recipient.address, ship, name)
                val opened = runCatching { uriHandler.openUri(uri) }.isSuccess
                if (opened) {
                    invitedRecipients = invitedRecipients + recipient.dedupeKey
                    note = "Email invite opened for ${recipient.address}."
                    if (clearInputOnSuccess) recipientInput = ""
                } else {
                    clipboard.setText(AnnotatedString(groundwireInviteMessage(ship, name)))
                    note = "Couldn't open a mail app — invite copied for ${recipient.address}."
                }
            }

            is InviteRecipient.Phone -> {
                if (!portalSignedIn) {
                    sendPhoneViaDevice(recipient, clearInputOnSuccess = clearInputOnSuccess)
                    return
                }
                if (sendingKey != null) return
                sendingKey = key
                scope.launch {
                    val result = inviteService.sendSmsInvite(recipient.e164)
                    sendingKey = null
                    when (result) {
                        is SmsInviteResult.Sent -> {
                            invitedRecipients = invitedRecipients + recipient.dedupeKey
                            note = "SMS invite sent to ${result.phoneMasked} (\"${InfinitumSmsInviteClient.MESSAGE_WAITING_TEXT}\")."
                            if (clearInputOnSuccess) recipientInput = ""
                        }

                        is SmsInviteResult.NeedsPortalSignIn -> {
                            errorNote = "Sign in to Infinitum to send the \"message waiting on Groundwire\" SMS, or send from this device."
                            fallbackPhone = recipient
                            fallbackClearInput = clearInputOnSuccess
                            if (inviteService.supportsPortalSignIn) portalSignInOpen = true
                        }

                        is SmsInviteResult.Refused -> {
                            errorNote = result.message
                            fallbackPhone = recipient
                            fallbackClearInput = clearInputOnSuccess
                        }

                        is SmsInviteResult.NetworkError -> {
                            errorNote = "Couldn't reach Infinitum SMS invites: ${result.message}"
                            fallbackPhone = recipient
                            fallbackClearInput = clearInputOnSuccess
                        }
                    }
                }
            }
        }
    }

    fun loadContacts() {
        if (contactsLoading) return
        contactsOpen = true
        contactsLoading = true
        contactsError = null
        scope.launch {
            val result = contactsImporter.importContacts()
            contactsLoading = false
            when (result) {
                is DeviceContactsResult.Loaded -> {
                    importedContacts = result.contacts
                    visibleContactsLimit = CONTACTS_PAGE_SIZE
                }

                DeviceContactsResult.PermissionDenied -> {
                    contactsError = "Contacts access was not granted. Allow Contacts for Groundwire in Settings to invite in one tap, or enter an email or phone number above."
                }

                DeviceContactsResult.Unavailable -> {
                    contactsError = "Importing contacts isn't available on this device. Enter an email or phone number above."
                }

                is DeviceContactsResult.Failed -> {
                    contactsError = result.message
                }
            }
        }
    }

    val submitManual = {
        sendToRecipient(parsedInput, key = "manual", clearInputOnSuccess = true)
    }

    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = MaterialTheme.shapes.medium,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                "Invite a friend to Groundwire",
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
            )
            Text(
                "Enter an email or phone number, share a link, or scan a QR code.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (ship != null) {
                OutlinedTextField(
                    value = recipientInput,
                    onValueChange = {
                        recipientInput = it
                        inputError = null
                    },
                    label = { Text("Email or phone number") },
                    placeholder = { Text("friend@example.com or +1 555-234-5678") },
                    singleLine = true,
                    isError = inputError != null,
                    supportingText = {
                        when {
                            inputError != null -> Text(inputError!!, color = MaterialTheme.colorScheme.error)
                            parsedInput is InviteRecipient.Phone && portalSignedIn -> Text(
                                "Sends \"${InfinitumSmsInviteClient.MESSAGE_WAITING_TEXT}\" via Infinitum SMS to ${parsedInput.e164}",
                            )
                            parsedInput is InviteRecipient.Phone -> Text(
                                "Opens an SMS invite to ${parsedInput.e164}",
                            )
                            parsedInput is InviteRecipient.Email -> Text(
                                "Opens an email invite to ${parsedInput.address}",
                            )
                        }
                    },
                    trailingIcon = if (recipientInput.isNotEmpty()) {
                        {
                            IconButton(tip = "Clear", onClick = {
                                recipientInput = ""
                                inputError = null
                            }) {
                                Icon(Icons.Filled.Close, contentDescription = "Clear recipient")
                            }
                        }
                    } else null,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { submitManual() }),
                    modifier = Modifier
                        .fillMaxWidth()
                        .submitOnEnter(enabled = recipientInput.isNotBlank() && sendingKey == null, onSubmit = submitManual),
                )

                val sendLabel = when (parsedInput) {
                    is InviteRecipient.Phone -> "Send SMS invite"
                    is InviteRecipient.Email -> "Send email invite"
                    else -> "Send invite"
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Button(
                        enabled = recipientInput.isNotBlank() && sendingKey == null,
                        onClick = submitManual,
                    ) {
                        if (sendingKey == "manual") {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp).padding(end = 6.dp),
                                strokeWidth = 2.dp,
                            )
                            Text("Sending…")
                        } else {
                            Text(sendLabel)
                        }
                    }
                    if (canImportContacts) {
                        OutlinedButton(
                            enabled = !contactsLoading,
                            onClick = {
                                if (contactsOpen && importedContacts != null) {
                                    contactsOpen = false
                                } else {
                                    loadContacts()
                                }
                            },
                        ) {
                            Text(if (contactsOpen && importedContacts != null) "Hide contacts" else "Import contacts")
                        }
                    }
                }
            }

            // Wraps: buttons in one row on a phone squeezed the last
            // to a column of single letters.
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Button(enabled = ship != null, onClick = {
                    errorNote = null
                    fallbackPhone = null
                    fallbackClearInput = false
                    note = invite()
                }) { Text("Invite a friend") }
                if (ship != null) {
                    OutlinedButton(onClick = {
                        errorNote = null
                        fallbackPhone = null
                        fallbackClearInput = false
                        clipboard.setText(AnnotatedString(groundwireInviteMessage(ship, name)))
                        note = "Invite copied."
                    }) { Text("Copy invite") }
                    TextButton(onClick = { showQr = !showQr }) { Text(if (showQr) "Hide QR" else "Show QR") }
                }
            }

            if (ship != null && inviteService.supportsPortalSignIn) {
                if (portalSignedIn) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Text(
                            "Infinitum SMS connected",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.align(Alignment.CenterVertically),
                        )
                        TextButton(onClick = {
                            inviteService.signOutPortal()
                            portalSignInOpen = false
                            portalLinkSent = false
                            portalAuthError = null
                            note = "Signed out of Infinitum SMS."
                        }) { Text("Sign out") }
                    }
                } else {
                    TextButton(onClick = {
                        portalSignInOpen = !portalSignInOpen
                        portalAuthError = null
                    }) {
                        Text(if (portalSignInOpen) "Hide Infinitum sign-in" else "Connect Infinitum SMS")
                    }
                }
            }

            note?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            }

            errorNote?.let { err ->
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(err, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    fallbackPhone?.let { target ->
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            TextButton(onClick = {
                                val clearOnSuccess = fallbackClearInput
                                errorNote = null
                                fallbackPhone = null
                                fallbackClearInput = false
                                sendPhoneViaDevice(target, clearInputOnSuccess = clearOnSuccess)
                            }) { Text("Send via device") }
                        }
                    }
                }
            }

            if (ship != null && inviteService.supportsPortalSignIn && portalSignInOpen && !portalSignedIn) {
                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Sign in to Infinitum for private \"message waiting\" SMS invites.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = portalEmail,
                        onValueChange = {
                            portalEmail = it
                            portalAuthError = null
                        },
                        label = { Text("Infinitum email") },
                        placeholder = { Text("you@example.com") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        OutlinedButton(
                            enabled = portalEmail.isNotBlank() && portalAuthBusy == null,
                            onClick = {
                                portalAuthError = null
                                portalAuthBusy = "request"
                                scope.launch {
                                    val res = inviteService.requestPortalSignInLink(portalEmail)
                                    portalAuthBusy = null
                                    when (res) {
                                        PortalSignInLinkResult.Sent -> {
                                            portalLinkSent = true
                                        }
                                        is PortalSignInLinkResult.Failed -> {
                                            portalAuthError = res.message
                                        }
                                    }
                                }
                            },
                        ) {
                            Text(if (portalAuthBusy == "request") "Sending…" else "Send sign-in link")
                        }
                    }
                    if (portalLinkSent) {
                        Text(
                            "Sign-in link sent. Paste the link or token from your email below.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    OutlinedTextField(
                        value = portalTokenInput,
                        onValueChange = {
                            portalTokenInput = it
                            portalAuthError = null
                        },
                        label = { Text("Sign-in link or token") },
                        placeholder = { Text("https://portal.infinitum.systems/auth/verify?token=…") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Button(
                        enabled = portalTokenInput.isNotBlank() && portalAuthBusy == null,
                        onClick = {
                            portalAuthError = null
                            portalAuthBusy = "verify"
                            scope.launch {
                                val res = inviteService.verifyPortalSignIn(portalTokenInput)
                                portalAuthBusy = null
                                when (res) {
                                    PortalVerifyResult.SignedIn -> {
                                        portalSignInOpen = false
                                        portalTokenInput = ""
                                        portalLinkSent = false
                                        portalAuthError = null
                                        errorNote = null
                                        fallbackPhone = null
                                        fallbackClearInput = false
                                        note = "Connected to Infinitum SMS."
                                    }
                                    is PortalVerifyResult.Failed -> {
                                        portalAuthError = res.message
                                    }
                                }
                            }
                        },
                    ) {
                        Text(if (portalAuthBusy == "verify") "Signing in…" else "Sign in")
                    }
                    portalAuthError?.let { authErr ->
                        Text(authErr, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                }
            }

            if (contactsOpen && ship != null) {
                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                Text(
                    "Contacts",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                )
                Text(
                    "Contacts stay on this device. Tap Invite to send one invite.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                when {
                    contactsLoading -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(vertical = 8.dp),
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                            Text("Loading contacts…", style = MaterialTheme.typography.bodySmall)
                        }
                    }

                    contactsError != null -> {
                        Text(
                            contactsError!!,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                        TextButton(onClick = { loadContacts() }) { Text("Try again") }
                    }

                    importedContacts != null -> {
                        val all = importedContacts!!
                        if (all.isEmpty()) {
                            Text(
                                "No contacts with a phone number or email address.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            OutlinedTextField(
                                value = contactQuery,
                                onValueChange = {
                                    contactQuery = it
                                    visibleContactsLimit = CONTACTS_PAGE_SIZE
                                },
                                placeholder = { Text("Search contacts") },
                                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                                trailingIcon = if (contactQuery.isNotEmpty()) {
                                    {
                                        IconButton(tip = "Clear search", onClick = { contactQuery = "" }) {
                                            Icon(Icons.Filled.Close, contentDescription = "Clear search")
                                        }
                                    }
                                } else null,
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            val filtered = remember(all, contactQuery) {
                                filterDeviceContacts(all, contactQuery)
                            }
                            if (filtered.isEmpty()) {
                                Text(
                                    "No contacts match \"$contactQuery\".",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            } else {
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    filtered.take(visibleContactsLimit).forEach { contact ->
                                        val recipients = remember(contact) { contact.allRecipients() }
                                        if (recipients.isNotEmpty()) {
                                            val chosenKey = selectedContactTargets[contact.id]
                                            val active = recipients.firstOrNull {
                                                recipientDedupeKey(it) == chosenKey
                                            } ?: recipients.first()
                                            val activeKey = recipientDedupeKey(active)
                                            val isInvited = activeKey in invitedRecipients
                                            val isSending = sendingKey == contact.id

                                            DeviceContactInviteRow(
                                                contact = contact,
                                                recipients = recipients,
                                                active = active,
                                                isInvited = isInvited,
                                                isSending = isSending,
                                                busy = sendingKey != null,
                                                onSelectRecipient = { picked ->
                                                    selectedContactTargets = selectedContactTargets +
                                                        (contact.id to recipientDedupeKey(picked))
                                                },
                                                onInvite = {
                                                    sendToRecipient(active, key = contact.id, clearInputOnSuccess = false)
                                                },
                                            )
                                        }
                                    }
                                    if (filtered.size > visibleContactsLimit) {
                                        TextButton(
                                            onClick = { visibleContactsLimit += CONTACTS_PAGE_SIZE },
                                        ) {
                                            Text("Show more (${filtered.size - visibleContactsLimit} remaining)")
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (showQr && ship != null) {
                // In person: their camera opens the download page.
                ShareQr(
                    link = GROUNDWIRE_INSTALL_URL,
                    title = "Get Groundwire",
                    caption = "Scan to download, then add $ship.",
                    fileName = "groundwire-invite",
                )
            }
        }
    }
}

private fun recipientDedupeKey(r: InviteRecipient): String = when (r) {
    is InviteRecipient.Phone -> r.dedupeKey
    is InviteRecipient.Email -> r.dedupeKey
    else -> ""
}

private fun recipientSummaryLabel(r: InviteRecipient): String = when (r) {
    is InviteRecipient.Phone -> "${r.display} · SMS"
    is InviteRecipient.Email -> "${r.address} · Email"
    else -> ""
}

private fun recipientChipLabel(r: InviteRecipient): String = when (r) {
    is InviteRecipient.Phone -> r.display
    is InviteRecipient.Email -> r.address
    else -> ""
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DeviceContactInviteRow(
    contact: DeviceContact,
    recipients: List<InviteRecipient>,
    active: InviteRecipient,
    isInvited: Boolean,
    isSending: Boolean,
    busy: Boolean,
    onSelectRecipient: (InviteRecipient) -> Unit,
    onInvite: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                contact.displayName,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                recipientSummaryLabel(active),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (recipients.size > 1) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    recipients.forEach { option ->
                        val selected = recipientDedupeKey(option) == recipientDedupeKey(active)
                        FilterChip(
                            selected = selected,
                            onClick = { onSelectRecipient(option) },
                            label = {
                                Text(
                                    recipientChipLabel(option),
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                        )
                    }
                }
            }
        }
        if (isInvited) {
            OutlinedButton(enabled = false, onClick = {}) { Text("Invited") }
        } else {
            Button(enabled = !busy, onClick = onInvite) {
                Text(if (isSending) "Sending…" else "Invite")
            }
        }
    }
}
