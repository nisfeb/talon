package io.nisfeb.talon.ui

import androidx.compose.runtime.staticCompositionLocalOf
import io.ktor.client.HttpClient
import io.ktor.client.request.forms.FormDataContent
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.http.Url
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.nisfeb.talon.ai.McpSecretStore
import io.nisfeb.talon.ai.McpSecretStores
import io.nisfeb.talon.ai.McpServerSecrets
import io.nisfeb.talon.util.backgroundExceptionHandler
import io.nisfeb.talon.util.ioDispatcher
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Direct friend-invite delivery: email/phone parsing, Infinitum's SMS
 * "message waiting on Groundwire" invite service, and device contact
 * import for 1-tap invites.
 */

/** Parsed destination for a direct friend invite. */
sealed class InviteRecipient {
    data object Empty : InviteRecipient()

    data class Email(val address: String) : InviteRecipient() {
        val dedupeKey: String get() = "email:${address.lowercase()}"
    }

    data class Phone(val e164: String, val display: String) : InviteRecipient() {
        val dedupeKey: String get() = "phone:$e164"
    }

    /** An address already on Groundwire: nothing to invite them to, so the card opens a chat. */
    data class Ship(val ship: String) : InviteRecipient() {
        val dedupeKey: String get() = "ship:$ship"
    }

    data class Invalid(val reason: String) : InviteRecipient()
}

private val EMAIL_LOCAL_REGEX = Regex("""^[A-Za-z0-9.!#$%&'*+/=?^_`{|}~-]{1,64}$""")
private val EMAIL_DOMAIN_LABEL_REGEX = Regex("""^[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?$""")
private val EMAIL_TLD_REGEX = Regex("""^[A-Za-z]{2,63}$""")
private val PHONE_ALLOWED_CHARS = Regex("""^[\d\s().-]+$""")

/**
 * Strips invisible bidi/format characters and non-breaking spaces that
 * iOS Contacts (`CNPhoneNumber.stringValue`) often embeds in phone strings.
 */
private fun cleanInvisibleContactChars(raw: String): String = buildString(raw.length) {
    for (ch in raw) {
        when {
            ch == '\u00A0' || ch == '\u2007' || ch == '\u202F' -> append(' ')
            ch in '\u200B'..'\u200F' || ch in '\u202A'..'\u202E' || ch in '\u2066'..'\u2069' || ch == '\uFEFF' -> Unit
            else -> append(ch)
        }
    }
}

/**
 * Validates and normalizes an email address (trimmed, domain lowercased),
 * or returns null when invalid.
 */
fun parseInviteEmail(raw: String): String? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty() || trimmed.length > 254) return null
    if (trimmed.any { it.isWhitespace() || it.code < 0x20 || it.code == 0x7F }) return null
    val at = trimmed.indexOf('@')
    if (at <= 0 || at != trimmed.lastIndexOf('@') || at == trimmed.lastIndex) return null
    val local = trimmed.substring(0, at)
    val domain = trimmed.substring(at + 1).lowercase()
    if (local.startsWith('.') || local.endsWith('.') || ".." in local) return null
    if (!EMAIL_LOCAL_REGEX.matches(local)) return null
    val labels = domain.split('.')
    if (labels.size < 2) return null
    if (labels.any { !EMAIL_DOMAIN_LABEL_REGEX.matches(it) }) return null
    if (!EMAIL_TLD_REGEX.matches(labels.last())) return null
    return "$local@$domain"
}

/**
 * Normalizes a phone number to E.164 (`+<country><subscriber>`), matching
 * the Infinitum SMS invite service's strict validator while also accepting
 * standard 10-digit and 1+10-digit North American numbers (common in iOS
 * Contacts and quick entry).
 *
 * Returns null when [raw] is not a valid phone number.
 */
fun normalizePhoneToE164(raw: String): String? {
    val cleaned = cleanInvisibleContactChars(raw).trim()
    if (cleaned.isEmpty()) return null

    if (cleaned.startsWith("+")) {
        val rest = cleaned.substring(1)
        if (rest.isEmpty() || !PHONE_ALLOWED_CHARS.matches(rest)) return null
        val digits = rest.filter(Char::isDigit)
        if (digits.length !in 8..15 || digits[0] == '0') return null
        // NANP (+1) numbers are always 1 + 10 digits.
        if (digits.startsWith("1") && digits.length != 11) return null
        return "+$digits"
    }

    if (!PHONE_ALLOWED_CHARS.matches(cleaned)) return null
    val digits = cleaned.filter(Char::isDigit)
    return when {
        digits.length == 10 && digits[0] in '2'..'9' -> "+1$digits"
        digits.length == 11 && digits[0] == '1' && digits[1] in '2'..'9' -> "+$digits"
        else -> null
    }
}

/**
 * Masks an E.164 phone number for logs and UI confirmation, matching
 * Infinitum's server format (`+15551234567` -> `+1••••••4567`).
 */
fun maskPhoneNumber(e164: String): String {
    val digits = e164.filter(Char::isDigit)
    if (digits.length <= 4) return "+••••"
    val prefix = if (digits.startsWith("1") && digits.length == 11) "1" else ""
    val hiddenCount = (digits.length - prefix.length - 4).coerceAtLeast(4)
    return "+$prefix${"•".repeat(hiddenCount)}${digits.takeLast(4)}"
}

/**
 * Classifies free-form recipient input as an email address, a normalized
 * E.164 phone number, empty, or invalid with an actionable hint.
 */
fun classifyInviteRecipient(raw: String): InviteRecipient {
    val cleaned = cleanInvisibleContactChars(raw).trim()
    if (cleaned.isEmpty()) return InviteRecipient.Empty

    if ('@' in cleaned) {
        val email = parseInviteEmail(cleaned)
        return if (email != null) InviteRecipient.Email(email)
        else InviteRecipient.Invalid("Enter a valid email address (e.g. friend@example.com).")
    }

    // A ship's name, with its tilde or without it. A lone word such as
    // "zod" is a word, not a ship, so a bare one needs a hyphen.
    if (cleaned.startsWith("~")) {
        return if (io.nisfeb.talon.urbit.isValidPatp(cleaned)) InviteRecipient.Ship(cleaned)
        else InviteRecipient.Invalid("That isn't a ship's name. Enter an email address, phone number or ~address.")
    }
    if ('-' in cleaned && cleaned.all { it.isLetter() || it == '-' } && io.nisfeb.talon.urbit.isValidPatp("~$cleaned")) {
        return InviteRecipient.Ship("~$cleaned")
    }

    val e164 = normalizePhoneToE164(cleaned)
    if (e164 != null) {
        return InviteRecipient.Phone(e164 = e164, display = cleaned)
    }

    val hasDigits = cleaned.any(Char::isDigit)
    return InviteRecipient.Invalid(
        if (hasDigits && !cleaned.startsWith("+")) {
            "Enter a 10-digit US/Canada number, or include '+' and country code (e.g. +1 555-234-5678)."
        } else {
            "Enter an email address or phone number (e.g. friend@example.com or +1 555-234-5678)."
        },
    )
}

/**
 * The one line under the invite field: what the button will do for the
 * value typed, or why it will not. Null for nothing typed.
 */
fun inviteHelper(recipient: InviteRecipient, portalSignedIn: Boolean): String? = when (recipient) {
    InviteRecipient.Empty -> null
    is InviteRecipient.Email -> "Opens an email to ${recipient.address}"
    is InviteRecipient.Phone ->
        if (portalSignedIn) "Sends \"${InfinitumSmsInviteClient.MESSAGE_WAITING_TEXT}\" via Infinitum SMS to ${recipient.e164}"
        else "Opens a text to ${recipient.e164}"
    is InviteRecipient.Ship -> "Opens a chat with ${recipient.ship}"
    is InviteRecipient.Invalid -> recipient.reason
}

/**
 * RFC 6068 percent-encoding for `mailto:` query values (`%20` for space,
 * never `+`, since many mail apps show `+` literally in subject/body).
 */
internal fun encodeMailtoComponent(value: String): String {
    val bytes = value.encodeToByteArray()
    val hex = "0123456789ABCDEF"
    return buildString(bytes.size * 2) {
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            val c = v.toChar()
            val unreserved = (c in 'A'..'Z') || (c in 'a'..'z') || (c in '0'..'9') ||
                c == '-' || c == '_' || c == '.' || c == '~'
            if (unreserved) {
                append(c)
            } else {
                append('%')
                append(hex[(v ushr 4) and 0x0F])
                append(hex[v and 0x0F])
            }
        }
    }
}

/** Builds a `mailto:` URI pre-filled with the full Groundwire invitation. */
fun inviteMailtoUri(
    email: String,
    ship: String,
    name: String? = null,
    installUrl: String = GROUNDWIRE_INSTALL_URL,
): String {
    val subject = encodeMailtoComponent("Join me on Groundwire")
    val body = encodeMailtoComponent(groundwireInviteMessage(ship, name, installUrl))
    return "mailto:$email?subject=$subject&body=$body"
}

/** Builds an `sms:` URI pre-addressed to [phoneE164] with the full Groundwire invitation. */
fun inviteSmsUri(
    phoneE164: String,
    ship: String,
    name: String? = null,
    installUrl: String = GROUNDWIRE_INSTALL_URL,
): String {
    val normalized = normalizePhoneToE164(phoneE164) ?: phoneE164.trim()
    val body = encodeMailtoComponent(groundwireInviteMessage(ship, name, installUrl))
    return "sms:$normalized?body=$body"
}

/**
 * Extracts the one-time magic token from either a full Infinitum sign-in URL
 * (`https://portal.infinitum.systems/auth/verify?token=...`), a `token=...`
 * query snippet, or a raw pasted token. Returns null when invalid.
 */
fun extractInfinitumMagicToken(rawInput: String): String? {
    val trimmed = rawInput.trim()
    if (trimmed.isEmpty()) return null
    if ("://" in trimmed) {
        val token = runCatching { Url(trimmed).parameters["token"] }.getOrNull()?.trim()
        return token?.takeIf { it.isNotEmpty() && it.none(Char::isWhitespace) }
    }
    if (trimmed.startsWith("token=", ignoreCase = true) || "&token=" in trimmed.lowercase() || "?token=" in trimmed.lowercase()) {
        val synthetic = "https://portal.invalid/auth/verify?${trimmed.trimStart('?', '&')}"
        val token = runCatching { Url(synthetic).parameters["token"] }.getOrNull()?.trim()
        return token?.takeIf { it.isNotEmpty() && it.none(Char::isWhitespace) }
    }
    if (trimmed.any { it.isWhitespace() || it.code < 0x20 || it.code == 0x7F }) return null
    return trimmed
}

/**
 * Extracts the raw `infinitum_portal` (or `__Host-infinitum_portal` on HTTPS)
 * cookie value from HTTP `Set-Cookie` response headers, ignoring cleared
 * (`Max-Age=0` or blank) cookies.
 */
internal fun extractPortalCookieFromSetCookies(setCookieHeaders: List<String>, isHttps: Boolean): String? {
    val expectedName = if (isHttps) {
        "__Host-${InfinitumSmsInviteClient.PORTAL_COOKIE_NAME}"
    } else {
        InfinitumSmsInviteClient.PORTAL_COOKIE_NAME
    }
    for (header in setCookieHeaders) {
        val segments = header.split(';')
        val nameValue = segments.firstOrNull()?.trim().orEmpty()
        val eq = nameValue.indexOf('=')
        if (eq <= 0) continue
        val name = nameValue.substring(0, eq).trim()
        if (name != expectedName) continue
        val value = nameValue.substring(eq + 1).trim()
        if (value.isEmpty()) continue
        val cleared = segments.drop(1).any { attr ->
            val a = attr.trim()
            a.startsWith("max-age=", ignoreCase = true) && a.substringAfter('=').trim() == "0"
        }
        if (!cleared) return value
    }
    return null
}

/** Extracts an `?error=...` message from a portal redirect `Location` header, if present. */
internal fun extractPortalRedirectError(locationHeader: String?): String? {
    val raw = locationHeader?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val normalized = if ("://" in raw) raw else "https://portal.invalid/${raw.trimStart('/')}"
    return runCatching { Url(normalized).parameters["error"] }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }
}

/** Result of requesting a magic sign-in email from the Infinitum portal. */
sealed class PortalSignInLinkResult {
    data object Sent : PortalSignInLinkResult()
    data class Failed(val message: String) : PortalSignInLinkResult()
}

/** Result of verifying a magic sign-in link/token with the Infinitum portal. */
sealed class PortalVerifyResult {
    data object SignedIn : PortalVerifyResult()
    data class Failed(val message: String) : PortalVerifyResult()
}

/**
 * Persistent storage for the user's Infinitum Member Portal session cookie.
 * Production builds back this with [SecureInfinitumPortalSessionStore]
 * (Android Keystore EncryptedSharedPreferences, iOS Keychain, Desktop 0600 file).
 */
interface InfinitumPortalSessionStore {
    fun loadCookie(): String?
    fun saveCookie(cookie: String): Boolean
    fun clearCookie()
}

/** Thread-safe in-memory [InfinitumPortalSessionStore] for tests. */
class InMemoryInfinitumPortalSessionStore(initial: String? = null) : InfinitumPortalSessionStore {
    private val lock = SynchronizedObject()
    private var cookie: String? = initial?.trim()?.takeIf { it.isNotEmpty() }

    override fun loadCookie(): String? = synchronized(lock) { cookie }

    override fun saveCookie(cookie: String): Boolean {
        val clean = cookie.trim().takeIf { it.isNotEmpty() }
        synchronized(lock) { this.cookie = clean }
        return true
    }

    override fun clearCookie() {
        synchronized(lock) { cookie = null }
    }
}

/**
 * Platform-secure [InfinitumPortalSessionStore] backed by [McpSecretStores]:
 *  - Android: Keystore-backed `EncryptedSharedPreferences`
 *  - iOS: Apple Keychain (`Security.SecItem*`)
 *  - Desktop: `0600` chmod-protected secrets file
 */
/**
 * [InfinitumPortalSessionStore] backed by [McpSecretStore], scoped per Urbit
 * ship so switching ships never shares or bills another ship's Infinitum
 * portal account, and cleared when that ship is signed out.
 */
class SecureInfinitumPortalSessionStore(
    ship: String? = null,
    private val secretStore: () -> McpSecretStore = { McpSecretStores.default },
) : InfinitumPortalSessionStore {
    private val key: String = secretKeyFor(ship)

    override fun loadCookie(): String? =
        secretStore().get(key).bearerToken.trim().takeIf { it.isNotEmpty() }

    override fun saveCookie(cookie: String): Boolean {
        val clean = cookie.trim()
        if (clean.isEmpty()) {
            clearCookie()
            return true
        }
        return secretStore().put(key, McpServerSecrets(bearerToken = clean))
    }

    override fun clearCookie() {
        secretStore().remove(key)
    }

    companion object {
        internal const val SECRET_KEY_PREFIX = "__infinitum_portal_session__"
        internal const val SECRET_KEY = SECRET_KEY_PREFIX

        /**
         * Stable secret-store key for [ship] (normalized lowercase without
         * leading `~`), or [SECRET_KEY] when unscoped.
         */
        fun secretKeyFor(ship: String?): String {
            val norm = ship?.trim()?.lowercase()?.trimStart('~')?.takeIf { it.isNotEmpty() }
            return if (norm != null) "$SECRET_KEY_PREFIX:$norm" else SECRET_KEY
        }

        /** Removes the persisted Infinitum portal session cookie for [ship]. */
        fun clearForShip(
            ship: String,
            secretStore: McpSecretStore = McpSecretStores.default,
        ) {
            secretStore.remove(secretKeyFor(ship))
        }
    }
}

/** Billing mode accepted by Infinitum's `/api/portal/sms-invites` API. */
enum class SmsInviteBillingMode(val wireValue: String) {
    SelfPay("self_pay"),
    HostSponsored("host_sponsored"),
}

/** Result of sending a "message waiting on Groundwire" SMS invite via Infinitum. */
sealed class SmsInviteResult {
    data class Sent(
        val id: String,
        val phoneMasked: String,
        val billingMode: String,
        val status: String,
        val expiresAt: Long? = null,
    ) : SmsInviteResult()

    /** HTTP 401 — the user needs to sign in to the Infinitum portal first. */
    data class NeedsPortalSignIn(val portalUrl: String) : SmsInviteResult()

    /** HTTP 4xx/5xx refusal from the Infinitum SMS invite service. */
    data class Refused(
        val statusCode: Int,
        val code: String?,
        val message: String,
    ) : SmsInviteResult()

    /** Could not reach the service (offline, DNS, TLS, timeout). */
    data class NetworkError(val message: String) : SmsInviteResult()
}

/**
 * Client for Infinitum's SMS "message waiting on Groundwire" invite service.
 *
 * Same-shape interface in common with a no-op default (CLAUDE.md §2) so tests
 * and hosts without an HTTP client remain clean and deterministic.
 */
interface FriendInviteService {
    /** Portal URL users can open to sign in or manage SMS invites. */
    val portalUrl: String

    /**
     * Reactive sign-in state for Infinitum SMS invites. When false, the UI
     * sends phone invites through `sms:` on the device and lets the user
     * connect Infinitum in-app instead of firing unauthenticated requests.
     */
    val isSignedIn: StateFlow<Boolean>

    /** True when this service supports in-app Infinitum portal magic-link sign-in. */
    val supportsPortalSignIn: Boolean get() = false

    /** Requests a magic sign-in link email from Infinitum (`POST /api/auth/request-link`). */
    suspend fun requestPortalSignInLink(email: String): PortalSignInLinkResult =
        PortalSignInLinkResult.Failed("Infinitum portal sign-in is not configured on this device.")

    /** Exchanges a pasted magic sign-in link/token for a stored portal session (`POST /auth/verify`). */
    suspend fun verifyPortalSignIn(linkOrToken: String): PortalVerifyResult =
        PortalVerifyResult.Failed("Infinitum portal sign-in is not configured on this device.")

    /** Clears any stored Infinitum portal session cookie. */
    fun signOutPortal() {}

    /**
     * Sends a privacy-preserving SMS invite ("There's a message waiting for
     * you on Groundwire: <claim-url>") to [phoneE164]. Never transmits private
     * message text, DM previews, or sender PII.
     */
    suspend fun sendSmsInvite(
        phoneE164: String,
        billingMode: SmsInviteBillingMode = SmsInviteBillingMode.SelfPay,
        expiresDays: Int = 7,
    ): SmsInviteResult
}

object NoopFriendInviteService : FriendInviteService {
    override val portalUrl: String =
        "${InfinitumSmsInviteClient.DEFAULT_PORTAL_BASE_URL}${InfinitumSmsInviteClient.PORTAL_SMS_FRAGMENT}"
    override val isSignedIn: StateFlow<Boolean> = MutableStateFlow(false)
    override val supportsPortalSignIn: Boolean = false

    override suspend fun sendSmsInvite(
        phoneE164: String,
        billingMode: SmsInviteBillingMode,
        expiresDays: Int,
    ): SmsInviteResult = SmsInviteResult.Refused(
        statusCode = 503,
        code = "not_configured",
        message = "SMS invite service is not configured on this device.",
    )
}

/** Active Infinitum SMS invite service, provided by App() and MainActivity. */
val LocalFriendInviteService = staticCompositionLocalOf<FriendInviteService> { NoopFriendInviteService }

/**
 * HTTP client for Infinitum's `/api/portal/sms-invites` endpoint and in-app
 * magic-link portal sign-in (`/api/auth/request-link`, `/auth/verify`),
 * matching `catholic-urbit-host/src/web/routes/sms-invites.ts` and `portal.ts`.
 *
 * Dispatches requests on [scope] via `async { ... }.await()` so leaving the
 * Invites screen mid-request does not abort an in-flight SMS send.
 */
class InfinitumSmsInviteClient(
    private val http: HttpClient,
    private val baseUrl: () -> String = { DEFAULT_PORTAL_BASE_URL },
    private val sessionStore: InfinitumPortalSessionStore = SecureInfinitumPortalSessionStore(),
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + ioDispatcher + backgroundExceptionHandler),
) : FriendInviteService {

    private val noRedirectHttpLazy = lazy {
        http.config { followRedirects = false }
    }
    private val noRedirectHttp: HttpClient by noRedirectHttpLazy

    /**
     * Cancels this client's background scope (and closes its derived
     * no-redirect HTTP wrapper if created, without closing the caller's [http]).
     */
    fun close() {
        scope.cancel()
        if (noRedirectHttpLazy.isInitialized()) {
            noRedirectHttpLazy.value.close()
        }
    }

    private val _isSignedIn = MutableStateFlow(sessionStore.loadCookie() != null)
    override val isSignedIn: StateFlow<Boolean> = _isSignedIn.asStateFlow()
    override val supportsPortalSignIn: Boolean = true

    override val portalUrl: String
        get() = "${baseUrl().trimEnd('/')}$PORTAL_SMS_FRAGMENT"

    override suspend fun requestPortalSignInLink(email: String): PortalSignInLinkResult {
        val normalized = parseInviteEmail(email)?.lowercase()
            ?: return PortalSignInLinkResult.Failed("Enter a valid email address.")
        return scope.async {
            val root = baseUrl().trimEnd('/')
            val url = "$root$AUTH_REQUEST_LINK_PATH"
            try {
                val resp = noRedirectHttp.post(url) {
                    setBody(FormDataContent(Parameters.build { append("email", normalized) }))
                }
                val redirectErr = extractPortalRedirectError(resp.headers[HttpHeaders.Location])
                if (redirectErr != null) {
                    return@async PortalSignInLinkResult.Failed(redirectErr)
                }
                if (resp.status.value in 200..399) {
                    PortalSignInLinkResult.Sent
                } else {
                    PortalSignInLinkResult.Failed("Could not request a sign-in link (HTTP ${resp.status.value}).")
                }
            } catch (t: CancellationException) {
                throw t
            } catch (t: Throwable) {
                PortalSignInLinkResult.Failed(
                    t.message?.takeIf { it.isNotBlank() } ?: "Could not reach the Infinitum portal.",
                )
            }
        }.await()
    }

    override suspend fun verifyPortalSignIn(linkOrToken: String): PortalVerifyResult {
        val token = extractInfinitumMagicToken(linkOrToken)
            ?: return PortalVerifyResult.Failed("Paste the full sign-in link or token from your Infinitum email.")
        return scope.async {
            val root = baseUrl().trimEnd('/')
            val url = "$root$AUTH_VERIFY_PATH"
            val isHttps = root.startsWith("https://", ignoreCase = true)
            try {
                val resp = noRedirectHttp.post(url) {
                    setBody(FormDataContent(Parameters.build { append("token", token) }))
                }
                val cookie = extractPortalCookieFromSetCookies(
                    resp.headers.getAll(HttpHeaders.SetCookie).orEmpty(),
                    isHttps = isHttps,
                )
                if (cookie != null) {
                    val saved = sessionStore.saveCookie(cookie)
                    if (saved || sessionStore.loadCookie() != null) {
                        _isSignedIn.value = true
                        PortalVerifyResult.SignedIn
                    } else {
                        PortalVerifyResult.Failed(
                            "Signed in, but could not save the Infinitum session on this device.",
                        )
                    }
                } else {
                    val redirectErr = extractPortalRedirectError(resp.headers[HttpHeaders.Location])
                    PortalVerifyResult.Failed(
                        redirectErr ?: "That sign-in link has expired or was already used.",
                    )
                }
            } catch (t: CancellationException) {
                throw t
            } catch (t: Throwable) {
                PortalVerifyResult.Failed(
                    t.message?.takeIf { it.isNotBlank() } ?: "Could not reach the Infinitum portal.",
                )
            }
        }.await()
    }

    override fun signOutPortal() {
        sessionStore.clearCookie()
        _isSignedIn.value = false
    }

    @Serializable
    internal data class RequestBody(
        @SerialName("phone_number") val phoneNumber: String,
        @SerialName("billing_mode") val billingMode: String,
        @SerialName("expires_days") val expiresDays: Int,
    )

    @Serializable
    private data class SuccessEnvelope(
        val ok: Boolean = false,
        val invite: InvitePayload? = null,
        val error: String? = null,
        val code: String? = null,
    )

    @Serializable
    private data class InvitePayload(
        val id: String = "",
        val phoneMasked: String = "",
        val billingMode: String = "self_pay",
        val status: String = "SENT",
        val expiresAt: Long? = null,
    )

    @Serializable
    private data class ErrorEnvelope(
        val error: String? = null,
        val code: String? = null,
    )

    override suspend fun sendSmsInvite(
        phoneE164: String,
        billingMode: SmsInviteBillingMode,
        expiresDays: Int,
    ): SmsInviteResult {
        val normalized = normalizePhoneToE164(phoneE164)
            ?: return SmsInviteResult.Refused(
                statusCode = 400,
                code = "invalid_phone",
                message = "Enter a valid phone number in E.164 format (e.g. +15551234567).",
            )
        val clampedDays = expiresDays.coerceIn(1, 30)
        // Run on the service scope so leaving the screen mid-flight does not cancel the send.
        return scope.async {
            val root = baseUrl().trimEnd('/')
            val url = "$root$SMS_INVITES_PATH"
            val cookie = sessionStore.loadCookie()?.trim()?.takeIf { it.isNotEmpty() }
            if (cookie == null) {
                _isSignedIn.value = false
                return@async SmsInviteResult.NeedsPortalSignIn("$root$PORTAL_SMS_FRAGMENT")
            }
            val payload = JSON.encodeToString(
                RequestBody(
                    phoneNumber = normalized,
                    billingMode = billingMode.wireValue,
                    expiresDays = clampedDays,
                ),
            )
            try {
                val resp = http.post(url) {
                    contentType(ContentType.Application.Json)
                    header(HttpHeaders.Accept, "application/json")
                    val cookieName = if (root.startsWith("https://", ignoreCase = true)) {
                        "__Host-$PORTAL_COOKIE_NAME"
                    } else {
                        PORTAL_COOKIE_NAME
                    }
                    header(HttpHeaders.Cookie, "$cookieName=$cookie")
                    setBody(payload)
                }
                val text = runCatching { resp.bodyAsText() }.getOrDefault("")
                if (resp.status == HttpStatusCode.Unauthorized) {
                    sessionStore.clearCookie()
                    _isSignedIn.value = false
                    return@async SmsInviteResult.NeedsPortalSignIn("$root$PORTAL_SMS_FRAGMENT")
                }
                if (resp.status.isSuccess()) {
                    val parsed = runCatching { JSON.decodeFromString<SuccessEnvelope>(text) }.getOrNull()
                    val inv = parsed?.invite
                    if (parsed?.ok == true && inv != null) {
                        return@async SmsInviteResult.Sent(
                            id = inv.id,
                            phoneMasked = inv.phoneMasked.ifBlank { maskPhoneNumber(normalized) },
                            billingMode = inv.billingMode,
                            status = inv.status,
                            expiresAt = inv.expiresAt,
                        )
                    }
                    return@async SmsInviteResult.Refused(
                        statusCode = resp.status.value,
                        code = parsed?.code ?: "unexpected_response",
                        message = parsed?.error ?: "Infinitum returned an unexpected response.",
                    )
                }
                val err = runCatching { JSON.decodeFromString<ErrorEnvelope>(text) }.getOrNull()
                val msg = err?.error?.takeIf { it.isNotBlank() } ?: defaultHttpError(resp.status.value)
                SmsInviteResult.Refused(
                    statusCode = resp.status.value,
                    code = err?.code,
                    message = msg,
                )
            } catch (t: CancellationException) {
                throw t
            } catch (t: Throwable) {
                SmsInviteResult.NetworkError(
                    t.message?.takeIf { it.isNotBlank() } ?: "Could not reach the Infinitum SMS invite service.",
                )
            }
        }.await()
    }

    private fun defaultHttpError(status: Int): String = when (status) {
        403 -> "SMS invites are not permitted for this session."
        409 -> "This phone number cannot receive SMS invites."
        429 -> "Too many SMS invites sent recently. Try again later."
        503 -> "SMS invites are not configured on this Infinitum server."
        else -> "Infinitum could not send the SMS invite (HTTP $status)."
    }

    companion object {
        const val DEFAULT_PORTAL_BASE_URL = "https://portal.infinitum.systems"
        const val AUTH_REQUEST_LINK_PATH = "/api/auth/request-link"
        const val AUTH_VERIFY_PATH = "/auth/verify"
        const val SMS_INVITES_PATH = "/api/portal/sms-invites"
        const val PORTAL_SMS_FRAGMENT = "/portal#sms-invites"
        const val PORTAL_COOKIE_NAME = "infinitum_portal"
        const val MESSAGE_WAITING_TEXT = "There's a message waiting for you on Groundwire"

        private val JSON = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
    }
}

// ---------------------------------------------------------------------------
// Device contacts import (iOS CNContactStore; Noop default elsewhere)
// ---------------------------------------------------------------------------

/** A contact read locally from the device's address book for 1-tap invites. */
data class DeviceContact(
    val id: String,
    val displayName: String,
    val phones: List<String> = emptyList(),
    val emails: List<String> = emptyList(),
) {
    /**
     * All valid, deduplicated invite destinations for this contact.
     * Phone numbers come first so 1-tap invites prefer the Infinitum SMS
     * "message waiting on Groundwire" flow when a phone number is present.
     */
    fun allRecipients(): List<InviteRecipient> {
        val seen = HashSet<String>()
        val out = mutableListOf<InviteRecipient>()
        for (raw in phones) {
            val cleaned = cleanInvisibleContactChars(raw).trim()
            val e164 = normalizePhoneToE164(cleaned) ?: continue
            val r = InviteRecipient.Phone(e164 = e164, display = cleaned)
            if (seen.add(r.dedupeKey)) out += r
        }
        for (raw in emails) {
            val email = parseInviteEmail(raw) ?: continue
            val r = InviteRecipient.Email(address = email)
            if (seen.add(r.dedupeKey)) out += r
        }
        return out
    }

    /** Primary 1-tap invite destination (first valid phone, else first valid email). */
    fun primaryRecipient(): InviteRecipient? = allRecipients().firstOrNull()
}

/** Result of reading the device's local contacts for friend invites. */
sealed class DeviceContactsResult {
    data class Loaded(val contacts: List<DeviceContact>) : DeviceContactsResult()
    data object PermissionDenied : DeviceContactsResult()
    data object Unavailable : DeviceContactsResult()
    data class Failed(val message: String) : DeviceContactsResult()
}

/**
 * Platform contact importer. iOS wires `CNContactStore`; other platforms keep
 * [NoopDeviceContactsImporter] and gate the button via
 * [isDeviceContactsImportSupported].
 */
fun interface DeviceContactsImporter {
    suspend fun importContacts(): DeviceContactsResult
}

val NoopDeviceContactsImporter = DeviceContactsImporter { DeviceContactsResult.Unavailable }

val LocalDeviceContactsImporter = staticCompositionLocalOf { NoopDeviceContactsImporter }

/**
 * Common name formatter called by the iOS `CNContactStore` bridge so the
 * formatting logic is covered by `commonTest` (CLAUDE.md Testing Standard #7).
 */
fun formatIosContactName(givenName: String, familyName: String, organizationName: String): String {
    val full = listOf(givenName.trim(), familyName.trim())
        .filter { it.isNotEmpty() }
        .joinToString(" ")
    if (full.isNotEmpty()) return full
    return organizationName.trim()
}

/**
 * Normalizes a raw device contact list: deduplicates valid phones/emails per
 * contact, drops contacts with neither a valid phone nor email, fills blank
 * display names from their primary address, and sorts alphabetically.
 */
fun normalizeDeviceContacts(raw: List<DeviceContact>): List<DeviceContact> =
    raw.mapNotNull { c ->
        val recipients = c.allRecipients()
        if (recipients.isEmpty()) return@mapNotNull null
        val phones = recipients.filterIsInstance<InviteRecipient.Phone>().map { it.display }
        val emails = recipients.filterIsInstance<InviteRecipient.Email>().map { it.address }
        val fallbackName = when (val first = recipients.first()) {
            is InviteRecipient.Phone -> first.display
            is InviteRecipient.Email -> first.address
            else -> ""
        }
        val name = c.displayName.trim().ifEmpty { fallbackName }
        DeviceContact(
            id = c.id.ifBlank { "${name.lowercase()}:${phones.firstOrNull() ?: emails.firstOrNull().orEmpty()}" },
            displayName = name,
            phones = phones,
            emails = emails,
        )
    }.sortedBy { it.displayName.lowercase() }

/**
 * Filters imported device contacts by name, phone (formatted or digits-only),
 * or email substring.
 */
fun filterDeviceContacts(contacts: List<DeviceContact>, query: String): List<DeviceContact> {
    val q = query.trim().lowercase()
    if (q.isEmpty()) return contacts
    val qDigits = q.filter(Char::isDigit)
    return contacts.filter { c ->
        q in c.displayName.lowercase() ||
            c.emails.any { q in it.lowercase() } ||
            c.phones.any { p ->
                q in p.lowercase() ||
                    (qDigits.length >= 3 && qDigits in p.filter(Char::isDigit))
            }
    }
}
