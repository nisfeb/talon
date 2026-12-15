package io.nisfeb.talon.ui

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.nisfeb.talon.ai.InMemoryMcpSecretStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FriendInviteServiceTest {

    private val jsonHeaders = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())

    // --- Email parsing & mailto URI ---

    @Test
    fun `parseInviteEmail normalizes valid addresses and rejects malformed ones`() {
        assertEquals("Alice.Smith+tag@example.com", parseInviteEmail("  Alice.Smith+tag@EXAMPLE.COM  "))
        assertEquals("user@sub.domain.org", parseInviteEmail("user@sub.domain.org"))
        assertNull(parseInviteEmail(""))
        assertNull(parseInviteEmail("not-an-email"))
        assertNull(parseInviteEmail("a@b"))
        assertNull(parseInviteEmail("a@b.c"))
        assertNull(parseInviteEmail("a..b@example.com"))
        assertNull(parseInviteEmail(".a@example.com"))
        assertNull(parseInviteEmail("a@b@example.com"))
        assertNull(parseInviteEmail("a b@example.com"))
        assertNull(parseInviteEmail("a@example.com\nBcc:evil@x.com"))
    }

    @Test
    fun `inviteMailtoUri percent-encodes spaces as %20 and includes ship and name`() {
        val uri = inviteMailtoUri(
            email = "friend@example.com",
            ship = "~sampel-palnet",
            name = "Jackson",
            installUrl = "https://example.test/get",
        )
        assertTrue(uri.startsWith("mailto:friend@example.com?subject=Join%20me%20on%20Groundwire&body="), uri)
        assertFalse("+" in uri.substringAfter("subject="), "spaces must be %20, not +: $uri")
        assertTrue("It%27s%20Jackson." in uri, uri)
        assertTrue("~sampel-palnet" in uri, uri)
        assertTrue("https%3A%2F%2Fexample.test%2Fget" in uri, uri)
    }

    @Test
    fun `inviteSmsUri normalizes phone to E164 and percent-encodes body with %20`() {
        val uri = inviteSmsUri(
            phoneE164 = "(555) 234-5678",
            ship = "~sampel-palnet",
            name = "Jackson",
            installUrl = "https://example.test/get",
        )
        assertTrue(uri.startsWith("sms:+15552345678?body="), uri)
        assertFalse("+" in uri.substringAfter("body="), "spaces must be %20, not +: $uri")
        assertTrue("It%27s%20Jackson." in uri, uri)
        assertTrue("~sampel-palnet" in uri, uri)
        assertTrue("https%3A%2F%2Fexample.test%2Fget" in uri, uri)
    }

    // --- Infinitum portal auth parsing & secure session store ---

    @Test
    fun `extractInfinitumMagicToken accepts verify URL, token query, or raw token and rejects junk`() {
        assertEquals(
            "tok_abc123",
            extractInfinitumMagicToken("https://portal.infinitum.systems/auth/verify?token=tok_abc123"),
        )
        assertEquals(
            "tok+with/chars=",
            extractInfinitumMagicToken("https://portal.infinitum.systems/auth/verify?x=1&token=tok%2Bwith%2Fchars%3D#done"),
        )
        assertEquals("tok_query", extractInfinitumMagicToken("token=tok_query"))
        assertEquals("raw-token_99", extractInfinitumMagicToken("  raw-token_99  "))

        assertNull(extractInfinitumMagicToken(""))
        assertNull(extractInfinitumMagicToken("   "))
        assertNull(extractInfinitumMagicToken("https://portal.infinitum.systems/portal"))
        assertNull(extractInfinitumMagicToken("https://portal.infinitum.systems/auth/verify?token="))
        assertNull(extractInfinitumMagicToken("not a token with spaces"))
    }

    @Test
    fun `extractPortalCookieFromSetCookies enforces __Host- on HTTPS and ignores cleared cookies`() {
        val httpsHeaders = listOf(
            "__Host-infinitum_masquerade=; Path=/; Max-Age=0; Secure",
            "__Host-infinitum_portal=sess.val%3D1; Path=/; HttpOnly; SameSite=Lax; Max-Age=604800; Secure",
        )
        assertEquals("sess.val%3D1", extractPortalCookieFromSetCookies(httpsHeaders, isHttps = true))
        assertNull(extractPortalCookieFromSetCookies(httpsHeaders, isHttps = false))

        val httpHeaders = listOf("infinitum_portal=dev.sess; Path=/; HttpOnly; Max-Age=604800")
        assertEquals("dev.sess", extractPortalCookieFromSetCookies(httpHeaders, isHttps = false))
        assertNull(extractPortalCookieFromSetCookies(httpHeaders, isHttps = true))

        val cleared = listOf("__Host-infinitum_portal=gone; Path=/; Max-Age=0; Secure")
        assertNull(extractPortalCookieFromSetCookies(cleared, isHttps = true))
    }

    @Test
    fun `extractPortalRedirectError reads error query from absolute and relative locations`() {
        assertEquals(
            "That sign-in link has expired or was already used.",
            extractPortalRedirectError(
                "https://portal.infinitum.systems/portal/login?error=That%20sign-in%20link%20has%20expired%20or%20was%20already%20used.",
            ),
        )
        assertEquals("Rate limited", extractPortalRedirectError("/portal/login?error=Rate%20limited"))
        assertNull(extractPortalRedirectError("https://portal.infinitum.systems/portal/login?sent=1"))
        assertNull(extractPortalRedirectError(null))
    }

    @Test
    fun `SecureInfinitumPortalSessionStore round-trips, scopes cookies per ship, and clears on sign-out`() {
        val backing = InMemoryMcpSecretStore()
        val zod = SecureInfinitumPortalSessionStore(ship = "~zod") { backing }
        val zodAlias = SecureInfinitumPortalSessionStore(ship = "ZOD") { backing }
        val bus = SecureInfinitumPortalSessionStore(ship = "~bus") { backing }

        assertNull(zod.loadCookie())
        assertNull(bus.loadCookie())

        assertTrue(zod.saveCookie("  zod-cookie-123  "))
        assertEquals("zod-cookie-123", zod.loadCookie())
        assertEquals("zod-cookie-123", zodAlias.loadCookie())
        assertNull(bus.loadCookie(), "another ship must not inherit ~zod's Infinitum session")

        assertTrue(bus.saveCookie("bus-cookie-456"))
        SecureInfinitumPortalSessionStore.clearForShip("~zod", backing)
        assertNull(zod.loadCookie(), "clearForShip must wipe ~zod's cookie")
        assertEquals("bus-cookie-456", bus.loadCookie(), "clearForShip(~zod) must not touch ~bus")

        bus.clearCookie()
        assertNull(bus.loadCookie())
    }

    // --- Phone normalization & masking ---

    @Test
    fun `normalizePhoneToE164 accepts E164, US 10-digit, and iOS invisible bidi chars`() {
        assertEquals("+15552345678", normalizePhoneToE164("+1 555-234-5678"))
        assertEquals("+15552345678", normalizePhoneToE164("(555) 234-5678"))
        assertEquals("+15552345678", normalizePhoneToE164("1-555-234-5678"))
        assertEquals("+442079460958", normalizePhoneToE164("+44 20 7946 0958"))
        // iOS CNPhoneNumber.stringValue frequently contains NBSP and LRE/PDF bidi marks.
        assertEquals("+15552345678", normalizePhoneToE164("\u202A+1\u00A0(555)\u00A0234-5678\u202C"))
    }

    @Test
    fun `normalizePhoneToE164 rejects malformed numbers`() {
        assertNull(normalizePhoneToE164(""))
        assertNull(normalizePhoneToE164("555-1234"))
        assertNull(normalizePhoneToE164("+15551234")) // NANP must be 11 digits
        assertNull(normalizePhoneToE164("+0123456789")) // leading 0 after +
        assertNull(normalizePhoneToE164("+1234567")) // < 8 digits
        assertNull(normalizePhoneToE164("+1234567890123456")) // > 15 digits
        assertNull(normalizePhoneToE164("+1-555-CALL-NOW"))
        assertNull(normalizePhoneToE164("055-234-5678")) // area code cannot start with 0/1
    }

    @Test
    fun `maskPhoneNumber matches Infinitum masking format`() {
        assertEquals("+1••••••5678", maskPhoneNumber("+15552345678"))
        assertEquals("+••••••••0958", maskPhoneNumber("+442079460958"))
        assertEquals("+••••", maskPhoneNumber("+1234"))
    }

    @Test
    fun `classifyInviteRecipient distinguishes email, phone, empty, and invalid`() {
        assertEquals(InviteRecipient.Empty, classifyInviteRecipient("   "))
        assertEquals(
            InviteRecipient.Email("bob@example.org"),
            classifyInviteRecipient("bob@EXAMPLE.ORG"),
        )
        val phone = assertIs<InviteRecipient.Phone>(classifyInviteRecipient("(555) 234-5678"))
        assertEquals("+15552345678", phone.e164)
        assertEquals("(555) 234-5678", phone.display)

        assertIs<InviteRecipient.Invalid>(classifyInviteRecipient("bad@"))
        val missingCode = assertIs<InviteRecipient.Invalid>(classifyInviteRecipient("555-1234"))
        assertTrue("+" in missingCode.reason, missingCode.reason)
        assertIs<InviteRecipient.Invalid>(classifyInviteRecipient("hello world"))
    }

    // --- Device contacts helpers ---

    @Test
    fun `formatIosContactName combines given, family, and organization cleanly`() {
        assertEquals("Ada Lovelace", formatIosContactName("Ada", "Lovelace", "Analytical"))
        assertEquals("Ada", formatIosContactName(" Ada ", "", "Analytical"))
        assertEquals("Lovelace", formatIosContactName("", "Lovelace", ""))
        assertEquals("Infinitum Systems", formatIosContactName("", " ", " Infinitum Systems "))
        assertEquals("", formatIosContactName(" ", "", ""))
    }

    @Test
    fun `normalizeDeviceContacts deduplicates channels, drops empty contacts, prefers phone, and sorts`() {
        val raw = listOf(
            DeviceContact(
                id = "c2",
                displayName = "Zoe",
                phones = listOf("(555) 234-5678", "+15552345678", "bad-number"),
                emails = listOf("Zoe@Example.com", "zoe@example.com"),
            ),
            DeviceContact(
                id = "c3",
                displayName = "No Info",
                phones = listOf("123"),
                emails = listOf("nope"),
            ),
            DeviceContact(
                id = "c1",
                displayName = "   ",
                emails = listOf("alpha@example.com"),
            ),
        )
        val normalized = normalizeDeviceContacts(raw)
        assertEquals(2, normalized.size)
        assertEquals("alpha@example.com", normalized[0].displayName)
        assertEquals(InviteRecipient.Email("alpha@example.com"), normalized[0].primaryRecipient())

        assertEquals("Zoe", normalized[1].displayName)
        assertEquals(listOf("(555) 234-5678"), normalized[1].phones)
        assertEquals(listOf("Zoe@example.com"), normalized[1].emails)
        assertEquals(
            InviteRecipient.Phone("+15552345678", "(555) 234-5678"),
            normalized[1].primaryRecipient(),
        )
        assertEquals(2, normalized[1].allRecipients().size)
    }

    @Test
    fun `filterDeviceContacts matches name, email, formatted phone, and digits`() {
        val contacts = listOf(
            DeviceContact("1", "Ada Lovelace", phones = listOf("(555) 234-5678"), emails = listOf("ada@example.com")),
            DeviceContact("2", "Grace Hopper", phones = listOf("+44 20 7946 0958"), emails = listOf("grace@navy.mil")),
        )
        assertEquals(2, filterDeviceContacts(contacts, "").size)
        assertEquals(listOf("1"), filterDeviceContacts(contacts, "ada").map { it.id })
        assertEquals(listOf("2"), filterDeviceContacts(contacts, "navy.mil").map { it.id })
        assertEquals(listOf("1"), filterDeviceContacts(contacts, "555234").map { it.id })
        assertEquals(listOf("2"), filterDeviceContacts(contacts, "7946").map { it.id })
        assertTrue(filterDeviceContacts(contacts, "nobody").isEmpty())
    }

    // --- Infinitum SMS Invite wire protocol tests ---

    @Test
    fun `InfinitumSmsInviteClient sends exact privacy-safe JSON body and parses 201 response`() = runTest {
        var capturedUrl = ""
        var capturedMethod: HttpMethod? = null
        var capturedBody = ""
        var capturedCookie: String? = null
        var capturedAccept: String? = null

        val http = HttpClient(MockEngine { req ->
            capturedUrl = req.url.toString()
            capturedMethod = req.method
            capturedBody = req.body.toByteArray().decodeToString()
            capturedCookie = req.headers[HttpHeaders.Cookie]
            capturedAccept = req.headers[HttpHeaders.Accept]
            respond(
                content = """{
                    "ok": true,
                    "invite": {
                        "id": "inv_01",
                        "tokenPrefix": "abc123",
                        "phoneMasked": "+1••••••5678",
                        "billingMode": "self_pay",
                        "status": "SENT",
                        "smsProvider": "twilio",
                        "expiresAt": 1900000000
                    }
                }""",
                status = HttpStatusCode.Created,
                headers = jsonHeaders,
            )
        })

        val client = InfinitumSmsInviteClient(
            http = http,
            baseUrl = { "https://portal.infinitum.systems/" },
            sessionStore = InMemoryInfinitumPortalSessionStore("sess-token-xyz"),
            scope = backgroundScope,
        )

        val result = client.sendSmsInvite("(555) 234-5678")
        val sent = assertIs<SmsInviteResult.Sent>(result)
        assertEquals("inv_01", sent.id)
        assertEquals("+1••••••5678", sent.phoneMasked)
        assertEquals("self_pay", sent.billingMode)
        assertEquals("SENT", sent.status)
        assertEquals(1900000000L, sent.expiresAt)

        assertEquals(HttpMethod.Post, capturedMethod)
        assertEquals("https://portal.infinitum.systems/api/portal/sms-invites", capturedUrl)
        assertEquals("application/json", capturedAccept)
        assertEquals("__Host-infinitum_portal=sess-token-xyz", capturedCookie)

        // Pin the exact JSON schema expected by catholic-urbit-host/src/web/routes/sms-invites.ts
        val obj = Json.parseToJsonElement(capturedBody).jsonObject
        assertEquals(setOf("phone_number", "billing_mode", "expires_days"), obj.keys)
        assertEquals("+15552345678", obj["phone_number"]?.jsonPrimitive?.content)
        assertEquals("self_pay", obj["billing_mode"]?.jsonPrimitive?.content)
        assertEquals("7", obj["expires_days"]?.jsonPrimitive?.content)
    }

    @Test
    fun `InfinitumSmsInviteClient uses non-Host cookie name on http dev endpoint`() = runTest {
        var capturedCookie: String? = null
        val http = HttpClient(MockEngine { req ->
            capturedCookie = req.headers[HttpHeaders.Cookie]
            respond(
                content = """{"ok":true,"invite":{"id":"inv_02","phoneMasked":"+1••••••5678","billingMode":"host_sponsored","status":"SENT"}}""",
                status = HttpStatusCode.Created,
                headers = jsonHeaders,
            )
        })
        val client = InfinitumSmsInviteClient(
            http = http,
            baseUrl = { "http://127.0.0.1:3000" },
            sessionStore = InMemoryInfinitumPortalSessionStore("dev-cookie"),
            scope = backgroundScope,
        )

        val res = client.sendSmsInvite("+15552345678", billingMode = SmsInviteBillingMode.HostSponsored, expiresDays = 14)
        assertIs<SmsInviteResult.Sent>(res)
        assertEquals("infinitum_portal=dev-cookie", capturedCookie)
    }

    @Test
    fun `InfinitumSmsInviteClient maps 401, 409, 429, 503, and network errors cleanly`() = runTest {
        fun clientReturning(
            status: HttpStatusCode,
            body: String,
            store: InMemoryInfinitumPortalSessionStore = InMemoryInfinitumPortalSessionStore("active-sess"),
        ) = InfinitumSmsInviteClient(
            http = HttpClient(MockEngine { respond(body, status, jsonHeaders) }),
            baseUrl = { "https://portal.infinitum.systems" },
            sessionStore = store,
            scope = backgroundScope,
        )

        val unauthStore = InMemoryInfinitumPortalSessionStore("expired-sess")
        val unauthClient = clientReturning(HttpStatusCode.Unauthorized, """{"error":"Unauthorized"}""", unauthStore)
        assertTrue(unauthClient.isSignedIn.value)
        val unauth = assertIs<SmsInviteResult.NeedsPortalSignIn>(
            unauthClient.sendSmsInvite("+15552345678"),
        )
        assertEquals("https://portal.infinitum.systems/portal#sms-invites", unauth.portalUrl)
        assertNull(unauthStore.loadCookie(), "401 must clear expired session cookie")
        assertFalse(unauthClient.isSignedIn.value, "401 must flip isSignedIn to false")

        val optedOut = assertIs<SmsInviteResult.Refused>(
            clientReturning(
                HttpStatusCode.Conflict,
                """{"error":"This phone number has opted out of SMS notifications.","code":"phone_opted_out"}""",
            ).sendSmsInvite("+15552345678"),
        )
        assertEquals(409, optedOut.statusCode)
        assertEquals("phone_opted_out", optedOut.code)
        assertTrue("opted out" in optedOut.message)

        val limited = assertIs<SmsInviteResult.Refused>(
            clientReturning(
                HttpStatusCode.TooManyRequests,
                """{"error":"Daily limit reached","code":"user_daily_limit_reached"}""",
            ).sendSmsInvite("+15552345678"),
        )
        assertEquals(429, limited.statusCode)
        assertEquals("user_daily_limit_reached", limited.code)

        val unconfigured = assertIs<SmsInviteResult.Refused>(
            clientReturning(HttpStatusCode.ServiceUnavailable, "").sendSmsInvite("+15552345678"),
        )
        assertEquals(503, unconfigured.statusCode)
        assertTrue("not configured" in unconfigured.message)

        val offlineClient = InfinitumSmsInviteClient(
            http = HttpClient(MockEngine { throw IllegalStateException("network down") }),
            sessionStore = InMemoryInfinitumPortalSessionStore("active-sess"),
            scope = backgroundScope,
        )
        val netErr = assertIs<SmsInviteResult.NetworkError>(offlineClient.sendSmsInvite("+15552345678"))
        assertTrue("network down" in netErr.message)
    }

    @Test
    fun `InfinitumSmsInviteClient in-app magic-link sign-in stores cookie and authenticates SMS invites`() = runTest {
        val requests = mutableListOf<String>()
        var capturedVerifyBody = ""
        var capturedSmsCookie: String? = null

        val http = HttpClient(MockEngine { req ->
            val path = req.url.encodedPath
            requests += "${req.method.value} $path"
            when (path) {
                "/api/auth/request-link" -> {
                    val body = req.body.toByteArray().decodeToString()
                    assertTrue("email=member%40example.com" in body, body)
                    respond(
                        content = "",
                        status = HttpStatusCode.SeeOther,
                        headers = headersOf(HttpHeaders.Location, "https://portal.infinitum.systems/portal/login?sent=1"),
                    )
                }

                "/auth/verify" -> {
                    capturedVerifyBody = req.body.toByteArray().decodeToString()
                    if ("token=valid-magic-tok" in capturedVerifyBody) {
                        respond(
                            content = "",
                            status = HttpStatusCode.SeeOther,
                            headers = headersOf(
                                HttpHeaders.Location to listOf("/portal"),
                                HttpHeaders.SetCookie to listOf(
                                    "__Host-infinitum_portal=signed-cookie-42; Path=/; HttpOnly; SameSite=Lax; Max-Age=604800; Secure",
                                    "__Host-infinitum_masquerade=; Path=/; Max-Age=0; Secure",
                                ),
                            ),
                        )
                    } else {
                        respond(
                            content = "",
                            status = HttpStatusCode.SeeOther,
                            headers = headersOf(
                                HttpHeaders.Location,
                                "https://portal.infinitum.systems/portal/login?error=That%20sign-in%20link%20has%20expired.",
                            ),
                        )
                    }
                }

                "/api/portal/sms-invites" -> {
                    capturedSmsCookie = req.headers[HttpHeaders.Cookie]
                    respond(
                        content = """{"ok":true,"invite":{"id":"inv_auth","phoneMasked":"+1••••••5678","billingMode":"self_pay","status":"SENT"}}""",
                        status = HttpStatusCode.Created,
                        headers = jsonHeaders,
                    )
                }

                else -> respond("", HttpStatusCode.NotFound)
            }
        })

        val store = InMemoryInfinitumPortalSessionStore()
        val client = InfinitumSmsInviteClient(
            http = http,
            baseUrl = { "https://portal.infinitum.systems" },
            sessionStore = store,
            scope = backgroundScope,
        )

        // Signed out initially: sendSmsInvite short-circuits without hitting network.
        assertFalse(client.isSignedIn.value)
        assertIs<SmsInviteResult.NeedsPortalSignIn>(client.sendSmsInvite("+15552345678"))
        assertTrue(requests.isEmpty(), "must not send unauthenticated network request: $requests")

        // Request magic link.
        assertIs<PortalSignInLinkResult.Failed>(client.requestPortalSignInLink("not-an-email"))
        assertEquals(PortalSignInLinkResult.Sent, client.requestPortalSignInLink("Member@Example.com"))

        // Bad/expired token surfaces portal redirect error and stays signed out.
        val failed = assertIs<PortalVerifyResult.Failed>(client.verifyPortalSignIn("expired-tok"))
        assertEquals("That sign-in link has expired.", failed.message)
        assertFalse(client.isSignedIn.value)

        // Valid magic link extracts token, stores cookie, and authenticates SMS invites.
        assertEquals(
            PortalVerifyResult.SignedIn,
            client.verifyPortalSignIn("https://portal.infinitum.systems/auth/verify?token=valid-magic-tok"),
        )
        assertTrue(client.isSignedIn.value)
        assertEquals("signed-cookie-42", store.loadCookie())

        val sent = assertIs<SmsInviteResult.Sent>(client.sendSmsInvite("+15552345678"))
        assertEquals("inv_auth", sent.id)
        assertEquals("__Host-infinitum_portal=signed-cookie-42", capturedSmsCookie)

        // Sign out clears stored cookie and state.
        client.signOutPortal()
        assertFalse(client.isSignedIn.value)
        assertNull(store.loadCookie())
    }

    @Test
    fun `InfinitumSmsInviteClient rejects invalid phone without hitting network`() = runTest {
        var calls = 0
        val http = HttpClient(MockEngine {
            calls++
            respond("{}", HttpStatusCode.OK, jsonHeaders)
        })
        val client = InfinitumSmsInviteClient(
            http = http,
            sessionStore = InMemoryInfinitumPortalSessionStore("sess"),
            scope = backgroundScope,
        )
        val res = assertIs<SmsInviteResult.Refused>(client.sendSmsInvite("not-a-phone"))
        assertEquals("invalid_phone", res.code)
        assertEquals(0, calls)
    }

    @Test
    fun `leaving midway still completes an in-flight SMS invite request on the service scope`() = runTest {
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val completed = CompletableDeferred<Unit>()

        val http = HttpClient(MockEngine {
            started.complete(Unit)
            gate.await()
            completed.complete(Unit)
            respond(
                content = """{"ok":true,"invite":{"id":"inv_midway","phoneMasked":"+1••••••5678","billingMode":"self_pay","status":"SENT"}}""",
                status = HttpStatusCode.Created,
                headers = jsonHeaders,
            )
        })
        val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val client = InfinitumSmsInviteClient(
                http = http,
                sessionStore = InMemoryInfinitumPortalSessionStore("sess"),
                scope = serviceScope,
            )
            val screenScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            screenScope.launch {
                client.sendSmsInvite("+15552345678")
            }
            started.await()
            // Simulate navigating away from Invites while the HTTP call is in flight.
            screenScope.cancel()
            gate.complete(Unit)
            completed.await()
            assertTrue(completed.isCompleted)
        } finally {
            serviceScope.cancel()
        }
    }

    @Test
    fun `InfinitumSmsInviteClient close cancels its scope without closing caller HttpClient`() = runTest {
        var requests = 0
        val http = HttpClient(MockEngine {
            requests++
            respond(
                content = "",
                status = HttpStatusCode.SeeOther,
                headers = headersOf(HttpHeaders.Location, "/portal/login?sent=1"),
            )
        })
        val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val client = InfinitumSmsInviteClient(
            http = http,
            sessionStore = InMemoryInfinitumPortalSessionStore(),
            scope = serviceScope,
        )
        // Exercise the lazy no-redirect HTTP wrapper too, then close the client.
        assertTrue(client.requestPortalSignInLink("owner@example.com") is PortalSignInLinkResult.Sent)
        client.close()
        assertFalse(serviceScope.coroutineContext[kotlinx.coroutines.Job]!!.isActive, "close() must cancel client scope")
        // Caller's shared HttpClient remains usable after client.close().
        assertTrue(http.coroutineContext[kotlinx.coroutines.Job]!!.isActive, "close() must not close caller's shared HttpClient")
        http.close()
    }
}
