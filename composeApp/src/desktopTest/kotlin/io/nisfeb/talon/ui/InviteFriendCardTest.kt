package io.nisfeb.talon.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipboardManager
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import io.nisfeb.talon.ui.theme.TalonTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class InviteFriendCardTest {

    // sneagan, 2026-11-05: "the show qr button in invitations is a single
    // column of letters". On a phone's width every button keeps its words
    // on one line: the row wraps instead of squeezing the last.
    @Test
    fun `on a phone's width every button reads on one line`() = runComposeUiTest {
        val importer = DeviceContactsImporter { DeviceContactsResult.Loaded(emptyList()) }
        setContent {
            CompositionLocalProvider(LocalDeviceContactsImporter provides importer) {
                TalonTheme(darkTheme = false) {
                    Box(Modifier.width(320.dp)) { InviteFriendCard(ship = "~sampel-palnet") }
                }
            }
        }
        waitForIdle()
        for (label in listOf("Send invite", "Import contacts", "Invite a friend", "Copy invite", "Show QR")) {
            val b = onNodeWithText(label).fetchSemanticsNode().boundsInRoot
            assertTrue(b.width > b.height * 2, "$label is ${b.width} wide and ${b.height} tall")
        }
    }

    @Test
    fun `contacts import button is hidden when unsupported and no importer is wired`() = runComposeUiTest {
        setContent {
            TalonTheme(darkTheme = false) {
                InviteFriendCard(ship = "~sampel-palnet")
            }
        }
        waitForIdle()
        assertTrue(
            onAllNodesWithText("Import contacts").fetchSemanticsNodes().isEmpty(),
            "desktop/unsupported platforms must gate Import contacts instead of faking it",
        )
    }

    @Test
    fun `entering an email opens pre-filled mailto invite and clears the input`() = runComposeUiTest {
        val opened = mutableListOf<String>()
        val uriHandler = object : UriHandler {
            override fun openUri(uri: String) {
                opened += uri
            }
        }
        setContent {
            CompositionLocalProvider(LocalUriHandler provides uriHandler) {
                TalonTheme(darkTheme = false) {
                    InviteFriendCard(ship = "~sampel-palnet", name = "Jackson")
                }
            }
        }
        onNodeWithText("Email or phone number").performTextInput("alice@example.com")
        waitForIdle()
        assertTrue(onAllNodesWithText("Send email invite").fetchSemanticsNodes().isNotEmpty())
        onNodeWithText("Send email invite").performClick()
        waitForIdle()

        assertEquals(1, opened.size)
        assertTrue(opened.single().startsWith("mailto:alice@example.com?subject=Join%20me%20on%20Groundwire&body="))
        assertTrue("~sampel-palnet" in opened.single())
        assertTrue(onAllNodesWithText("Email invite opened for alice@example.com.").fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun `email invite copies to clipboard when no mail app can open mailto`() = runComposeUiTest {
        val copied = mutableListOf<String>()
        val clipboard = object : ClipboardManager {
            override fun getText(): AnnotatedString? = null
            override fun setText(annotatedString: AnnotatedString) {
                copied += annotatedString.text
            }
        }
        val failingUriHandler = object : UriHandler {
            override fun openUri(uri: String) {
                error("no mail client")
            }
        }
        setContent {
            CompositionLocalProvider(
                LocalUriHandler provides failingUriHandler,
                LocalClipboardManager provides clipboard,
            ) {
                TalonTheme(darkTheme = false) {
                    InviteFriendCard(ship = "~zod", name = "Zod")
                }
            }
        }
        onNodeWithText("Email or phone number").performTextInput("alice@example.com")
        onNodeWithText("Send email invite").performClick()
        waitForIdle()

        assertEquals(1, copied.size)
        assertTrue("Add me: ~zod" in copied.single())
        assertTrue(
            onAllNodesWithText("Couldn't open a mail app — invite copied for alice@example.com.")
                .fetchSemanticsNodes()
                .isNotEmpty(),
        )
    }

    @Test
    fun `entering a phone number sends Infinitum SMS message-waiting invite`() = runComposeUiTest {
        val sentPhones = mutableListOf<String>()
        val service = object : FriendInviteService {
            override val portalUrl = "https://portal.infinitum.systems/portal#sms-invites"
            override suspend fun sendSmsInvite(
                phoneE164: String,
                billingMode: SmsInviteBillingMode,
                expiresDays: Int,
            ): SmsInviteResult {
                sentPhones += phoneE164
                return SmsInviteResult.Sent(
                    id = "inv_1",
                    phoneMasked = maskPhoneNumber(phoneE164),
                    billingMode = billingMode.wireValue,
                    status = "SENT",
                )
            }
        }
        setContent {
            CompositionLocalProvider(LocalFriendInviteService provides service) {
                TalonTheme(darkTheme = false) {
                    InviteFriendCard(ship = "~sampel-palnet")
                }
            }
        }
        onNodeWithText("Email or phone number").performTextInput("(555) 234-5678")
        waitForIdle()
        assertTrue(onAllNodesWithText("Send SMS invite").fetchSemanticsNodes().isNotEmpty())
        onNodeWithText("Send SMS invite").performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithText("SMS invite sent to +1••••••5678", substring = true)
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        assertEquals(listOf("+15552345678"), sentPhones)
    }

    @Test
    fun `401 from Infinitum offers Open Infinitum portal and Send via device fallback without clearing input`() = runComposeUiTest {
        val opened = mutableListOf<String>()
        val shared = mutableListOf<String>()
        val service = object : FriendInviteService {
            override val portalUrl = "https://portal.infinitum.systems/portal#sms-invites"
            override suspend fun sendSmsInvite(
                phoneE164: String,
                billingMode: SmsInviteBillingMode,
                expiresDays: Int,
            ): SmsInviteResult = SmsInviteResult.NeedsPortalSignIn(portalUrl)
        }
        setContent {
            CompositionLocalProvider(
                LocalFriendInviteService provides service,
                LocalUriHandler provides object : UriHandler {
                    override fun openUri(uri: String) {
                        opened += uri
                    }
                },
                LocalTextSharer provides TextSharer { text, _ ->
                    shared += text
                    true
                },
            ) {
                TalonTheme(darkTheme = false) {
                    InviteFriendCard(ship = "~sampel-palnet")
                }
            }
        }
        onNodeWithText("Email or phone number").performTextInput("+15552345678")
        onNodeWithText("Send SMS invite").performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithText("Open Infinitum portal").fetchSemanticsNodes().isNotEmpty()
        }
        // Input stays so user can retry after signing in.
        assertTrue(onAllNodesWithText("+15552345678").fetchSemanticsNodes().isNotEmpty())

        onNodeWithText("Open Infinitum portal").performClick()
        assertEquals(listOf("https://portal.infinitum.systems/portal#sms-invites"), opened)

        onNodeWithText("Send via device").performClick()
        assertEquals(1, shared.size)
        assertTrue("Add me: ~sampel-palnet" in shared.single())
    }

    @Test
    fun `invalid recipient shows inline error and does not call SMS or mail`() = runComposeUiTest {
        var smsCalls = 0
        var uriCalls = 0
        val service = object : FriendInviteService {
            override val portalUrl = "https://portal.infinitum.systems/portal#sms-invites"
            override suspend fun sendSmsInvite(
                phoneE164: String,
                billingMode: SmsInviteBillingMode,
                expiresDays: Int,
            ): SmsInviteResult {
                smsCalls++
                return SmsInviteResult.Sent("id", "+1••••••0000", "self_pay", "SENT")
            }
        }
        setContent {
            CompositionLocalProvider(
                LocalFriendInviteService provides service,
                LocalUriHandler provides object : UriHandler {
                    override fun openUri(uri: String) {
                        uriCalls++
                    }
                },
            ) {
                TalonTheme(darkTheme = false) {
                    InviteFriendCard(ship = "~sampel-palnet")
                }
            }
        }
        onNodeWithText("Email or phone number").performTextInput("not-valid")
        onNodeWithText("Send invite").performClick()
        waitForIdle()

        assertEquals(0, smsCalls)
        assertEquals(0, uriCalls)
        assertTrue(
            onAllNodesWithText("Enter an email address or phone number", substring = true)
                .fetchSemanticsNodes()
                .isNotEmpty(),
        )
    }

    @Test
    fun `importing contacts supports search, 1-tap SMS invite, channel switching to email, and Invited state`() = runComposeUiTest {
        val sentPhones = mutableListOf<String>()
        val openedUris = mutableListOf<String>()
        val contacts = listOf(
            DeviceContact(
                id = "c1",
                displayName = "Ada Lovelace",
                phones = listOf("(555) 234-5678"),
                emails = listOf("ada@example.com"),
            ),
            DeviceContact(
                id = "c2",
                displayName = "Grace Hopper",
                emails = listOf("grace@navy.mil"),
            ),
        )
        val importer = DeviceContactsImporter { DeviceContactsResult.Loaded(contacts) }
        val service = object : FriendInviteService {
            override val portalUrl = "https://portal.infinitum.systems/portal#sms-invites"
            override suspend fun sendSmsInvite(
                phoneE164: String,
                billingMode: SmsInviteBillingMode,
                expiresDays: Int,
            ): SmsInviteResult {
                sentPhones += phoneE164
                return SmsInviteResult.Sent("inv_ada", maskPhoneNumber(phoneE164), "self_pay", "SENT")
            }
        }

        setContent {
            CompositionLocalProvider(
                LocalDeviceContactsImporter provides importer,
                LocalFriendInviteService provides service,
                LocalUriHandler provides object : UriHandler {
                    override fun openUri(uri: String) {
                        openedUris += uri
                    }
                },
            ) {
                TalonTheme(darkTheme = false) {
                    InviteFriendCard(ship = "~zod", name = "Zod")
                }
            }
        }

        onNodeWithText("Import contacts").performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithText("Ada Lovelace").fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(onAllNodesWithText("Grace Hopper").fetchSemanticsNodes().isNotEmpty())
        assertTrue(onAllNodesWithText("Contacts stay on this device", substring = true).fetchSemanticsNodes().isNotEmpty())

        // Filter to Ada and 1-tap invite via SMS (default primary channel).
        onNodeWithText("Search contacts").performTextInput("Ada")
        waitForIdle()
        assertTrue(onAllNodesWithText("Grace Hopper").fetchSemanticsNodes().isEmpty())

        onNodeWithText("Invite").performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithText("Invited").fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(listOf("+15552345678"), sentPhones)

        // Switch Ada's channel chip to email and invite via mailto.
        onNodeWithText("ada@example.com").performClick()
        waitForIdle()
        onNodeWithText("Invite").performClick()
        waitForIdle()
        assertEquals(1, openedUris.size)
        assertTrue(openedUris.single().startsWith("mailto:ada@example.com?"))
    }

    @Test
    fun `contacts permission denied explains recovery and retries on Try again`() = runComposeUiTest {
        var attempts = 0
        val importer = DeviceContactsImporter {
            attempts++
            if (attempts == 1) DeviceContactsResult.PermissionDenied
            else DeviceContactsResult.Loaded(
                listOf(DeviceContact("c1", "Jane Doe", phones = listOf("+15559876543"))),
            )
        }
        setContent {
            CompositionLocalProvider(LocalDeviceContactsImporter provides importer) {
                TalonTheme(darkTheme = false) {
                    InviteFriendCard(ship = "~zod")
                }
            }
        }

        onNodeWithText("Import contacts").performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithText("Contacts access was not granted", substring = true)
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        onNodeWithText("Try again").performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithText("Jane Doe").fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(2, attempts)
    }
}
