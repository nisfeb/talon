package io.nisfeb.talon.ai

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import io.ktor.http.headersOf
import io.ktor.http.parseUrlEncodedParameters
import io.nisfeb.talon.ui.applyMcpServerSave
import io.nisfeb.talon.ui.persistEditedMcpServer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class McpOAuthAndSyncTest {

    @Test
    fun `PKCE S256 matches RFC 7636 Appendix B test vector`() {
        val verifier = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"
        val expectedChallenge = "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM"
        assertEquals(expectedChallenge, McpOAuth.computePkceChallenge(verifier))

        val a = McpOAuth.generatePkceChallenge()
        val b = McpOAuth.generatePkceChallenge()
        assertEquals("S256", a.method)
        assertTrue(a.codeVerifier.length >= 43, "verifier length must be >= 43: ${a.codeVerifier.length}")
        assertFalse('=' in a.codeVerifier, "base64url verifier must be unpadded")
        assertFalse('=' in a.codeChallenge, "base64url challenge must be unpadded")
        assertEquals(McpOAuth.computePkceChallenge(a.codeVerifier), a.codeChallenge)
        assertNotEquals(a.codeVerifier, b.codeVerifier)
    }

    @Test
    fun `discoverOAuthMetadata follows RFC 9728 protected resource to RFC 8414 auth server`() = runTest {
        val visited = mutableListOf<String>()
        val http = HttpClient(MockEngine { req ->
            val u = req.url.toString()
            visited += u
            when (u) {
                "https://mcp.linear.app/.well-known/oauth-protected-resource/sse" -> respond(
                    """{
                        "resource": "https://mcp.linear.app/sse",
                        "authorization_servers": ["https://auth.linear.app"],
                        "scopes_supported": ["read", "write"]
                    }""",
                    HttpStatusCode.OK,
                    headersOf(HttpHeaders.ContentType, "application/json"),
                )
                "https://auth.linear.app/.well-known/oauth-authorization-server" -> respond(
                    """{
                        "issuer": "https://auth.linear.app",
                        "authorization_endpoint": "https://auth.linear.app/oauth/authorize",
                        "token_endpoint": "https://auth.linear.app/oauth/token",
                        "registration_endpoint": "https://auth.linear.app/oauth/register",
                        "code_challenge_methods_supported": ["S256"]
                    }""",
                    HttpStatusCode.OK,
                    headersOf(HttpHeaders.ContentType, "application/json"),
                )
                else -> respond("", HttpStatusCode.NotFound)
            }
        })

        val result = McpOAuth.discoverOAuthMetadata(http, "https://mcp.linear.app/sse")
        assertEquals("https://mcp.linear.app/sse", result.resourceMetadata?.resource)
        assertEquals(listOf("read", "write"), result.resourceMetadata?.scopesSupported)
        assertEquals("https://auth.linear.app/oauth/authorize", result.authServer.authorizationEndpoint)
        assertEquals("https://auth.linear.app/oauth/token", result.authServer.tokenEndpoint)
        assertEquals("https://auth.linear.app/oauth/register", result.authServer.registrationEndpoint)
        assertEquals("read write", McpOAuth.selectRequestedScopes(result))
        assertEquals(
            listOf(
                "https://mcp.linear.app/.well-known/oauth-protected-resource/sse",
                "https://auth.linear.app/.well-known/oauth-authorization-server",
            ),
            visited,
        )
    }

    @Test
    fun `discoverOAuthMetadata falls back to server origin when protected resource metadata is absent and omits scopes`() = runTest {
        val http = HttpClient(MockEngine { req ->
            when (req.url.toString()) {
                "https://mcp.example.com/.well-known/oauth-authorization-server" -> respond(
                    """{
                        "issuer": "https://mcp.example.com",
                        "authorization_endpoint": "https://mcp.example.com/authorize",
                        "token_endpoint": "https://mcp.example.com/token",
                        "code_challenge_methods_supported": ["S256"],
                        "scopes_supported": ["admin", "everything", "danger"]
                    }""",
                    HttpStatusCode.OK,
                    headersOf(HttpHeaders.ContentType, "application/json"),
                )
                else -> respond("not found", HttpStatusCode.NotFound)
            }
        })

        val result = McpOAuth.discoverOAuthMetadata(http, "https://mcp.example.com/v1/mcp")
        assertNull(result.resourceMetadata)
        assertEquals("https://mcp.example.com/authorize", result.authServer.authorizationEndpoint)
        assertEquals("https://mcp.example.com/token", result.authServer.tokenEndpoint)
        // Must NOT request all scopes from authServer.scopesSupported when PRM advertises none.
        assertNull(McpOAuth.selectRequestedScopes(result))
    }

    @Test
    fun `discoverOAuthMetadata rejects mismatched RFC 9728 resource URL`() = runTest {
        val mismatchOriginHttp = HttpClient(MockEngine { req ->
            when (req.url.toString()) {
                "https://mcp.example.com/.well-known/oauth-protected-resource/api" -> respond(
                    """{
                        "resource": "https://attacker.example.com/api",
                        "authorization_servers": ["https://auth.example.com"]
                    }""",
                    HttpStatusCode.OK,
                    headersOf(HttpHeaders.ContentType, "application/json"),
                )
                else -> respond("", HttpStatusCode.NotFound)
            }
        })
        assertFailsWith<IllegalArgumentException> {
            McpOAuth.discoverOAuthMetadata(mismatchOriginHttp, "https://mcp.example.com/api")
        }

        val mismatchPathHttp = HttpClient(MockEngine { req ->
            when (req.url.toString()) {
                "https://mcp.example.com/.well-known/oauth-protected-resource/v1/mcp" -> respond(
                    """{
                        "resource": "https://mcp.example.com/v2/other",
                        "authorization_servers": ["https://auth.example.com"]
                    }""",
                    HttpStatusCode.OK,
                    headersOf(HttpHeaders.ContentType, "application/json"),
                )
                else -> respond("", HttpStatusCode.NotFound)
            }
        })
        assertFailsWith<IllegalArgumentException> {
            McpOAuth.discoverOAuthMetadata(mismatchPathHttp, "https://mcp.example.com/v1/mcp")
        }

        // Valid origin-prefix resource passes validation.
        McpOAuth.validateProtectedResourceUrl("https://mcp.example.com", "https://mcp.example.com/v1/mcp")
        McpOAuth.validateProtectedResourceUrl("https://mcp.example.com/v1", "https://mcp.example.com/v1/mcp")
        // Partial segment prefix ("/v1" vs "/v10/mcp") MUST be rejected.
        assertFailsWith<IllegalArgumentException> {
            McpOAuth.validateProtectedResourceUrl("https://mcp.example.com/v1", "https://mcp.example.com/v10/mcp")
        }
    }

    @Test
    fun `discoverOAuthMetadata rejects auth server without PKCE S256 support`() = runTest {
        val missingMethods = HttpClient(MockEngine { req ->
            when (req.url.toString()) {
                "https://mcp.example.com/.well-known/oauth-authorization-server" -> respond(
                    """{
                        "issuer": "https://mcp.example.com",
                        "authorization_endpoint": "https://mcp.example.com/authorize",
                        "token_endpoint": "https://mcp.example.com/token"
                    }""",
                    HttpStatusCode.OK,
                    headersOf(HttpHeaders.ContentType, "application/json"),
                )
                else -> respond("", HttpStatusCode.NotFound)
            }
        })
        assertFailsWith<IllegalArgumentException> {
            McpOAuth.discoverOAuthMetadata(missingMethods, "https://mcp.example.com/mcp")
        }

        val plainOnly = HttpClient(MockEngine { req ->
            when (req.url.toString()) {
                "https://mcp.example.com/.well-known/oauth-authorization-server" -> respond(
                    """{
                        "issuer": "https://mcp.example.com",
                        "authorization_endpoint": "https://mcp.example.com/authorize",
                        "token_endpoint": "https://mcp.example.com/token",
                        "code_challenge_methods_supported": ["plain"]
                    }""",
                    HttpStatusCode.OK,
                    headersOf(HttpHeaders.ContentType, "application/json"),
                )
                else -> respond("", HttpStatusCode.NotFound)
            }
        })
        assertFailsWith<IllegalArgumentException> {
            McpOAuth.discoverOAuthMetadata(plainOnly, "https://mcp.example.com/mcp")
        }
    }

    @Test
    fun `registerDynamicClient posts RFC 7591 payload and canReuseClientId reuses matching registered client`() = runTest {
        var capturedBody: JsonObject? = null
        val http = HttpClient(MockEngine { req ->
            assertEquals(HttpMethod.Post, req.method)
            capturedBody = Json.parseToJsonElement(req.body.toByteArray().decodeToString()).jsonObject
            respond(
                """{"client_id":"dyn-client-42","client_secret":"dyn-secret-99"}""",
                HttpStatusCode.Created,
                headersOf(HttpHeaders.ContentType, "application/json"),
            )
        })

        val reg = McpOAuth.registerDynamicClient(
            http = http,
            registrationEndpoint = "https://auth.example.com/register",
            redirectUri = "http://127.0.0.1:51234/callback",
            clientName = "Groundwire",
        )
        assertEquals("dyn-client-42", reg.clientId)
        assertEquals("dyn-secret-99", reg.clientSecret)
        val body = capturedBody!!
        assertEquals("Groundwire", body["client_name"]?.jsonPrimitive?.content)
        assertEquals("none", body["token_endpoint_auth_method"]?.jsonPrimitive?.content)
        assertEquals(
            listOf("http://127.0.0.1:51234/callback"),
            body["redirect_uris"]?.jsonArray?.map { it.jsonPrimitive.content },
        )

        val discovery = OAuthDiscoveryResult(
            authServer = OAuthAuthorizationServerMetadata(
                issuer = "https://auth.example.com",
                authorizationEndpoint = "https://auth.example.com/authorize",
                tokenEndpoint = "https://auth.example.com/token",
                registrationEndpoint = "https://auth.example.com/register",
                codeChallengeMethodsSupported = listOf("S256"),
            ),
        )
        val stored = McpServerSecrets(
            oauthClientId = "dyn-client-42",
            oauthTokenEndpoint = "https://auth.example.com/token",
            oauthIssuer = "https://auth.example.com",
            oauthRedirectUri = "http://127.0.0.1:51234/callback",
        )
        assertTrue(McpOAuth.canReuseClientId(stored, discovery, "http://127.0.0.1:51234/callback"))
        assertFalse(
            McpOAuth.canReuseClientId(stored, discovery, "http://127.0.0.1:59999/callback"),
            "different loopback port must trigger fresh DCR",
        )
        assertFalse(
            McpOAuth.canReuseClientId(stored.copy(oauthRedirectUri = null), discovery, "http://127.0.0.1:51234/callback"),
            "missing stored redirectUri must trigger fresh DCR",
        )
        assertFalse(McpOAuth.canReuseClientId(stored.copy(oauthIssuer = "https://other.example.com"), discovery, "http://127.0.0.1:51234/callback"))
        assertFalse(McpOAuth.canReuseClientId(stored.copy(oauthTokenEndpoint = "https://other.example.com/token"), discovery, "http://127.0.0.1:51234/callback"))
    }

    @Test
    fun `buildAuthorizeUrl and parseCallbackUrl round-trip PKCE and callback parameters`() {
        val pkce = PkceChallenge(
            codeVerifier = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk",
            codeChallenge = "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM",
        )
        val url = McpOAuth.buildAuthorizeUrl(
            authorizationEndpoint = "https://auth.example.com/authorize?prompt=consent",
            clientId = "cid-1",
            redirectUri = "http://127.0.0.1:45678/callback",
            pkce = pkce,
            state = "st-xyz",
            scope = "mcp:tools mcp:read",
            resource = "https://mcp.example.com/mcp",
        )
        val parsed = Url(url)
        assertEquals("consent", parsed.parameters["prompt"])
        assertEquals("code", parsed.parameters["response_type"])
        assertEquals("cid-1", parsed.parameters["client_id"])
        assertEquals("http://127.0.0.1:45678/callback", parsed.parameters["redirect_uri"])
        assertEquals(pkce.codeChallenge, parsed.parameters["code_challenge"])
        assertEquals("S256", parsed.parameters["code_challenge_method"])
        assertEquals("st-xyz", parsed.parameters["state"])
        assertEquals("mcp:tools mcp:read", parsed.parameters["scope"])
        assertEquals("https://mcp.example.com/mcp", parsed.parameters["resource"])

        val loopbackCb = McpOAuth.parseCallbackUrl("http://127.0.0.1:45678/callback?code=auth-code-1&state=st-xyz")
        assertEquals("auth-code-1", loopbackCb.code)
        assertEquals("st-xyz", loopbackCb.state)
        assertNull(loopbackCb.error)

        val mobileCb = McpOAuth.parseCallbackUrl("talon://mcp-oauth-callback?error=access_denied&error_description=User+cancelled&state=st-xyz")
        assertNull(mobileCb.code)
        assertEquals("access_denied", mobileCb.error)
        assertEquals("User cancelled", mobileCb.errorDescription)
        assertEquals("st-xyz", mobileCb.state)
    }

    @Test
    fun `exchange, proactive refresh with stored resource, cache key stability, and McpHub reuse`() = runTest {
        McpHub.clearAll()
        var lastRefreshResource: String? = null
        val seenMcpAuth = mutableListOf<String?>()
        var refreshCalls = 0
        var initCalls = 0

        val http = HttpClient(MockEngine { req ->
            when (req.url.toString()) {
                "https://auth.example.com/token" -> {
                    val formText = req.body.toByteArray().decodeToString()
                    val params = formText.parseUrlEncodedParameters()
                    when (params["grant_type"]) {
                        "authorization_code" -> respond(
                            """{"access_token":"access-v1","token_type":"Bearer","expires_in":3600,"refresh_token":"refresh-v1"}""",
                            HttpStatusCode.OK,
                            headersOf(HttpHeaders.ContentType, "application/json"),
                        )
                        "refresh_token" -> {
                            refreshCalls++
                            lastRefreshResource = params["resource"]
                            assertEquals("refresh-v1", params["refresh_token"])
                            assertEquals("cid-99", params["client_id"])
                            respond(
                                """{"access_token":"access-v2","token_type":"Bearer","expires_in":7200,"refresh_token":"refresh-v2"}""",
                                HttpStatusCode.OK,
                                headersOf(HttpHeaders.ContentType, "application/json"),
                            )
                        }
                        else -> respond("""{"error":"unsupported_grant_type"}""", HttpStatusCode.BadRequest)
                    }
                }
                "https://mcp.example.com/v1/mcp" -> {
                    seenMcpAuth += req.headers["Authorization"]
                    if (req.method == HttpMethod.Delete) return@MockEngine respond("", HttpStatusCode.OK)
                    val body = Json.parseToJsonElement(req.body.toByteArray().decodeToString()).jsonObject
                    val id = body["id"]?.jsonPrimitive?.content ?: "1"
                    val reply = when (body["method"]?.jsonPrimitive?.content) {
                        "initialize" -> {
                            initCalls++
                            """{"jsonrpc":"2.0","id":$id,"result":{"protocolVersion":"2025-11-25","capabilities":{"tools":{}}}}"""
                        }
                        "notifications/initialized" -> return@MockEngine respond("", HttpStatusCode.Accepted)
                        "tools/list" -> """{"jsonrpc":"2.0","id":$id,"result":{"tools":[{"name":"ping","description":"p","inputSchema":{"type":"object"},"annotations":{"readOnlyHint":true}}]}}"""
                        "tools/call" -> """{"jsonrpc":"2.0","id":$id,"result":{"content":[{"type":"text","text":"pong"}]}}"""
                        else -> """{"jsonrpc":"2.0","id":$id,"result":{}}"""
                    }
                    respond(reply, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
                }
                else -> respond("", HttpStatusCode.NotFound)
            }
        })

        // 1. Exchange authorization code & store canonical resource ("https://mcp.example.com") + issuer.
        val exchanged = McpOAuth.exchangeCodeForTokens(
            http = http,
            tokenEndpoint = "https://auth.example.com/token",
            code = "code-123",
            redirectUri = "http://127.0.0.1:9999/callback",
            clientId = "cid-99",
            codeVerifier = "verifier-abc",
            resource = "https://mcp.example.com",
        )
        val secretStore = InMemoryMcpSecretStore()
        var fakeNow = 1_000_000L
        val savedSecrets = McpOAuth.applyTokenResponse(
            existing = McpServerSecrets.Empty,
            response = exchanged,
            clientId = "cid-99",
            clientSecret = null,
            tokenEndpoint = "https://auth.example.com/token",
            resource = "https://mcp.example.com",
            issuer = "https://auth.example.com",
            redirectUri = "http://127.0.0.1:9999/callback",
            nowMs = fakeNow,
        )
        assertEquals("https://mcp.example.com", savedSecrets.oauthResource)
        assertEquals("https://auth.example.com", savedSecrets.oauthIssuer)
        assertEquals("http://127.0.0.1:9999/callback", savedSecrets.oauthRedirectUri)
        assertTrue(secretStore.put("srv-oauth", savedSecrets))

        val cfg = McpServerConfig(
            id = "srv-oauth",
            name = "OAuth MCP",
            transport = McpTransportKind.StreamableHttp,
            url = "https://mcp.example.com/v1/mcp",
        )
        // Connection cache key must NOT contain raw access or refresh tokens.
        val keyBefore = cfg.connectionKey(savedSecrets)
        assertFalse("access-v1" in keyBefore, "cache key must not include raw access token")
        assertFalse("refresh-v1" in keyBefore, "cache key must not include raw refresh token")

        try {
            val connected = McpHub.connectAll(
                configs = listOf(cfg),
                surface = McpSurface.Assistant,
                shipHttp = null,
                shipBaseUrl = null,
                bareHttp = http,
                secretStore = secretStore,
                nowMsProvider = { fakeNow },
            )
            assertEquals(0, refreshCalls)
            assertEquals(1, initCalls)
            assertTrue(seenMcpAuth.all { it == "Bearer access-v1" }, "expected v1: $seenMcpAuth")

            // Advance clock within 30s of expiry -> proactive refresh sends STORED resource (not raw config.url)!
            fakeNow = 1_000_000L + 3_570_000L
            seenMcpAuth.clear()
            val out = connected.single().connection!!.callTool("ping", JsonObject(emptyMap()))
            assertEquals("pong", out)
            assertEquals(1, refreshCalls)
            assertEquals("https://mcp.example.com", lastRefreshResource)
            assertEquals(listOf<String?>("Bearer access-v2"), seenMcpAuth)
            assertEquals("access-v2", secretStore.get("srv-oauth").oauthAccessToken)

            // Cache key stays identical after token rotation -> McpHub reuses connection without re-initializing!
            assertEquals(keyBefore, cfg.connectionKey(secretStore.get("srv-oauth")))
            McpHub.connectAll(
                configs = listOf(cfg),
                surface = McpSurface.Assistant,
                shipHttp = null,
                shipBaseUrl = null,
                bareHttp = http,
                secretStore = secretStore,
                nowMsProvider = { fakeNow },
            )
            assertEquals(1, initCalls, "McpHub should reuse cached connection after OAuth token rotation")
        } finally {
            McpHub.clearAll()
        }
    }

    @Test
    fun `invalid_grant refresh clears stored tokens and concurrent refreshes deduplicate to one request`() = runTest {
        var refreshHits = 0
        val gate = CompletableDeferred<Unit>()
        val dedupHttp = HttpClient(MockEngine { _ ->
            refreshHits++
            gate.await()
            respond(
                """{"access_token":"fresh-tok","expires_in":3600,"refresh_token":"fresh-ref"}""",
                HttpStatusCode.OK,
                headersOf(HttpHeaders.ContentType, "application/json"),
            )
        })

        val cfg = McpServerConfig(
            id = "srv-dedup",
            name = "Dedup Server",
            transport = McpTransportKind.StreamableHttp,
            url = "https://mcp.example.com/mcp",
        )
        val store = InMemoryMcpSecretStore(
            mapOf(
                "srv-dedup" to McpServerSecrets(
                    oauthAccessToken = "old-tok",
                    oauthRefreshToken = "old-ref",
                    oauthClientId = "cid-1",
                    oauthTokenEndpoint = "https://auth.example.com/token",
                    oauthExpiresAtMs = 1_000L,
                ),
            ),
        )

        val job1 = async { McpOAuth.refreshIfNeeded(dedupHttp, cfg, store, nowMsProvider = { 2_000L }) }
        val job2 = async { McpOAuth.refreshIfNeeded(dedupHttp, cfg, store, nowMsProvider = { 2_000L }) }
        delay(50)
        gate.complete(Unit)
        val results = awaitAll(job1, job2)
        assertEquals(1, refreshHits, "concurrent refreshIfNeeded calls must deduplicate to 1 HTTP refresh")
        assertTrue(results.all { it.oauthAccessToken == "fresh-tok" })

        // Now simulate revoked refresh token (invalid_grant) -> clears access & refresh tokens and throws reauth error.
        val revokedHttp = HttpClient(MockEngine { _ ->
            respond(
                """{"error":"invalid_grant","error_description":"Refresh token revoked"}""",
                HttpStatusCode.BadRequest,
                headersOf(HttpHeaders.ContentType, "application/json"),
            )
        })
        val err = assertFailsWith<OAuthReauthRequiredException> {
            McpOAuth.refreshIfNeeded(revokedHttp, cfg, store, nowMsProvider = { 10_000_000L })
        }
        assertTrue("Sign in again" in err.message.orEmpty())
        val after = store.get("srv-dedup")
        assertEquals("", after.oauthAccessToken)
        assertEquals("", after.oauthRefreshToken)
        assertFalse(after.hasOAuth)
        // Client ID preserved so re-sign-in can reuse DCR client.
        assertEquals("cid-1", after.oauthClientId)
    }

    @Test
    fun `McpClient retries once on HTTP 401 with refreshed OAuth token and fails cleanly if still 401`() = runTest {
        var mcpAttempts = 0
        var refreshAttempts = 0
        val http = HttpClient(MockEngine { req ->
            when (req.url.toString()) {
                "https://auth.example.com/token" -> {
                    refreshAttempts++
                    respond(
                        """{"access_token":"rotated-after-401","expires_in":3600,"refresh_token":"ref-2"}""",
                        HttpStatusCode.OK,
                        headersOf(HttpHeaders.ContentType, "application/json"),
                    )
                }
                "https://mcp.example.com/mcp" -> {
                    mcpAttempts++
                    if (req.headers["Authorization"] == "Bearer stale-but-unexpired") {
                        respond("unauthorized", HttpStatusCode.Unauthorized)
                    } else {
                        val body = Json.parseToJsonElement(req.body.toByteArray().decodeToString()).jsonObject
                        val id = body["id"]?.jsonPrimitive?.content ?: "1"
                        respond(
                            """{"jsonrpc":"2.0","id":$id,"result":{"content":[{"type":"text","text":"ok-after-retry"}]}}""",
                            HttpStatusCode.OK,
                            headersOf(HttpHeaders.ContentType, "application/json"),
                        )
                    }
                }
                else -> respond("", HttpStatusCode.NotFound)
            }
        })

        val store = InMemoryMcpSecretStore(
            mapOf(
                "s401" to McpServerSecrets(
                    oauthAccessToken = "stale-but-unexpired",
                    oauthRefreshToken = "ref-1",
                    oauthClientId = "cid-1",
                    oauthTokenEndpoint = "https://auth.example.com/token",
                    oauthExpiresAtMs = 9_999_999_999L,
                ),
            ),
        )
        val cfg = McpServerConfig(
            id = "s401",
            name = "401 Server",
            transport = McpTransportKind.StreamableHttp,
            url = "https://mcp.example.com/mcp",
        )
        val client = McpClient(
            http = http,
            baseUrl = cfg.url,
            fullEndpointUrl = true,
            resolveHeaders = { cfg.resolvedHeaders(store.get(cfg.id)) },
            onUnauthorized = {
                val refreshed = McpOAuth.refreshIfNeeded(http, cfg, store, nowMsProvider = { 1000L }, forceRefresh = true)
                cfg.resolvedHeaders(refreshed)
            },
        )
        val out = client.callTool("ping", JsonObject(emptyMap()))
        assertEquals("ok-after-retry", out)
        assertEquals(1, refreshAttempts)
        assertEquals(2, mcpAttempts)

        // Persistent 401 fails after at most 1 retry with clear "Sign in again" message.
        var permanentHits = 0
        val always401 = HttpClient(MockEngine { _ ->
            permanentHits++
            respond("nope", HttpStatusCode.Unauthorized)
        })
        val failClient = McpClient(
            http = always401,
            baseUrl = "https://mcp.example.com/mcp",
            fullEndpointUrl = true,
            onUnauthorized = { mapOf("Authorization" to "Bearer tried-again") },
        )
        val e = assertFailsWith<IllegalStateException> {
            failClient.callTool("ping", JsonObject(emptyMap()))
        }
        assertEquals(2, permanentHits, "must retry at most once on 401")
        assertTrue("Sign in again" in e.message.orEmpty())
    }

    @Test
    fun `connectAll isolates revoked refresh token error so healthy servers still connect with tools`() = runTest {
        McpHub.clearAll()
        val http = HttpClient(MockEngine { req ->
            when (req.url.toString()) {
                "https://auth.revoked.example/token" -> respond(
                    """{"error":"invalid_grant","error_description":"Refresh token revoked"}""",
                    HttpStatusCode.BadRequest,
                    headersOf(HttpHeaders.ContentType, "application/json"),
                )
                "https://healthy.example/mcp" -> {
                    if (req.method == HttpMethod.Delete) return@MockEngine respond("", HttpStatusCode.OK)
                    val body = Json.parseToJsonElement(req.body.toByteArray().decodeToString()).jsonObject
                    val id = body["id"]?.jsonPrimitive?.content ?: "1"
                    val reply = when (body["method"]?.jsonPrimitive?.content) {
                        "initialize" -> """{"jsonrpc":"2.0","id":$id,"result":{"protocolVersion":"2025-11-25","capabilities":{"tools":{}}}}"""
                        "notifications/initialized" -> return@MockEngine respond("", HttpStatusCode.Accepted)
                        "tools/list" -> """{"jsonrpc":"2.0","id":$id,"result":{"tools":[{"name":"ping","description":"health check","inputSchema":{"type":"object"},"annotations":{"readOnlyHint":true}}]}}"""
                        else -> """{"jsonrpc":"2.0","id":$id,"result":{}}"""
                    }
                    respond(reply, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
                }
                else -> respond("", HttpStatusCode.NotFound)
            }
        })

        val store = InMemoryMcpSecretStore(
            mapOf(
                "srv-revoked" to McpServerSecrets(
                    oauthAccessToken = "expired-tok",
                    oauthRefreshToken = "revoked-ref",
                    oauthClientId = "cid-rev",
                    oauthTokenEndpoint = "https://auth.revoked.example/token",
                    oauthExpiresAtMs = 1_000L,
                ),
            ),
        )
        val revokedCfg = McpServerConfig(
            id = "srv-revoked",
            name = "Revoked Server",
            transport = McpTransportKind.StreamableHttp,
            url = "https://revoked.example/mcp",
        )
        val healthyCfg = McpServerConfig(
            id = "srv-healthy",
            name = "Healthy Server",
            transport = McpTransportKind.StreamableHttp,
            url = "https://healthy.example/mcp",
        )

        try {
            val connected = McpHub.connectAll(
                configs = listOf(revokedCfg, healthyCfg),
                surface = McpSurface.Assistant,
                shipHttp = null,
                shipBaseUrl = null,
                bareHttp = http,
                secretStore = store,
                nowMsProvider = { 5_000L },
            )
            assertEquals(2, connected.size)
            val byId = connected.associateBy { it.config.id }

            val revoked = byId["srv-revoked"]!!
            assertFalse(revoked.ok)
            assertNull(revoked.connection)
            assertTrue("Sign in again" in revoked.error.orEmpty(), "expected reauth error: ${revoked.error}")
            assertFalse(store.get("srv-revoked").hasOAuth, "revoked tokens should be cleared")

            val healthy = byId["srv-healthy"]!!
            assertTrue(healthy.ok, "healthy server must connect despite sibling OAuth revocation: ${healthy.error}")
            assertNull(healthy.error)
            assertEquals(listOf("ping"), healthy.tools.map { it.name })
        } finally {
            McpHub.clearAll()
        }
    }

    @Test
    fun `URL origin change drops OAuth, bearer, and all custom headers including X-API-Key on local edit and remote sync merge`() {
        val store = InMemoryMcpSecretStore(
            mapOf(
                "srv-1" to McpServerSecrets(
                    bearerToken = "old-bearer",
                    oauthAccessToken = "old-access",
                    oauthRefreshToken = "old-refresh",
                    oauthClientId = "old-client",
                    oauthResource = "https://old.example.com/mcp",
                    oauthIssuer = "https://auth.old.example.com",
                    oauthRedirectUri = "http://127.0.0.1:41234/callback",
                    headers = mapOf(
                        "Authorization" to "Bearer hdr-secret",
                        "X-API-Key" to "old-api-key",
                        "X-Custom" to "old-custom",
                    ),
                ),
            ),
        )
        val initial = McpServerConfig(
            id = "srv-1",
            name = "My Server",
            transport = McpTransportKind.StreamableHttp,
            url = "https://old.example.com/mcp",
            updatedAt = 100L,
        )

        // 1. Local edit changes origin -> OAuth + bearer + ALL old custom headers (including X-API-Key) dropped!
        val edited = persistEditedMcpServer(
            initial = initial,
            name = "My Server",
            transport = McpTransportKind.StreamableHttp,
            url = "https://new.example.com/mcp",
            bearer = "old-bearer", // unchanged masked field in dialog
            initialBearer = "old-bearer",
            headersText = "Authorization: Bearer hdr-secret\nX-API-Key: old-api-key\nX-Custom: old-custom",
            command = "",
            argsText = "",
            envText = "",
            localOnly = false,
            secretStore = store,
            nowMsProvider = { 200L },
        )
        assertEquals("https://new.example.com/mcp", edited.url)
        val afterEdit = store.get("srv-1")
        assertEquals("", afterEdit.bearerToken)
        assertEquals("", afterEdit.oauthAccessToken)
        assertEquals("", afterEdit.oauthRefreshToken)
        assertEquals("", afterEdit.oauthClientId)
        assertNull(afterEdit.oauthRedirectUri)
        assertFalse(afterEdit.hasOAuth)
        assertEquals(emptyMap(), afterEdit.headers, "all prior headers including X-API-Key must be dropped on origin change")

        // 2. Remote sync merge changes origin -> OAuth + bearer + X-API-Key headers dropped via applyMcpSyncSideEffects!
        store.put(
            "srv-1",
            McpServerSecrets(
                bearerToken = "sync-bearer",
                oauthAccessToken = "sync-access",
                oauthRefreshToken = "sync-refresh",
                headers = mapOf("X-API-Key" to "sync-api-key", "X-Tenant" to "acme"),
            ),
        )
        val remote = McpSyncPayload(
            schemaVersion = 1,
            servers = listOf(
                SyncedMcpServerEntry(
                    id = "srv-1",
                    name = "My Server",
                    transport = McpTransportKind.StreamableHttp,
                    url = "https://another.example.com:8443/mcp",
                    updatedAt = 300L,
                ),
            ),
        )
        val merge = mergeRemoteMcpServers(local = listOf(edited), remote = remote)
        assertEquals(setOf("srv-1"), merge.originChangedServerIds)
        applyMcpSyncSideEffects(merge, store)
        assertEquals(McpServerSecrets.Empty, store.get("srv-1"))
    }

    @Test
    fun `flipping localOnly bumps updatedAt, records deletion tombstone when enabled, and revives cleanly when disabled`() {
        val store = InMemoryMcpSecretStore()
        val initial = McpServerConfig(
            id = "srv-toggle",
            name = "Toggle Server",
            transport = McpTransportKind.StreamableHttp,
            url = "https://mcp.toggle.example/secret-path",
            localOnly = false,
            updatedAt = 100L,
        )

        // Direction 1: localOnly false -> true bumps updatedAt and records a deletion tombstone
        // so the server's URL is removed from the ship while keeping the local server intact.
        val madeLocalOnly = persistEditedMcpServer(
            initial = initial,
            name = initial.name,
            transport = initial.transport,
            url = initial.url,
            bearer = "",
            initialBearer = "",
            headersText = "",
            command = "",
            argsText = "",
            envText = "",
            localOnly = true,
            secretStore = store,
            nowMsProvider = { 200L },
        )
        assertTrue(madeLocalOnly.localOnly)
        assertEquals(200L, madeLocalOnly.updatedAt)

        val (serversAfterOff, metaAfterOff) = applyMcpServerSave(
            servers = listOf(initial),
            metadata = McpSyncMetadata.Empty,
            updated = madeLocalOnly,
            nowMs = 200L,
        )
        assertEquals(1, serversAfterOff.size)
        assertTrue(serversAfterOff.single().localOnly)
        assertEquals(200L, metaAfterOff.tombstones["srv-toggle"])

        val encodedAfterOff = McpSyncCodec.encodePayload(serversAfterOff, metaAfterOff).toString()
        assertFalse("secret-path" in encodedAfterOff, "localOnly URL must be removed from ship payload: $encodedAfterOff")
        assertTrue("\"deleted\":{\"srv-toggle\":200}" in encodedAfterOff, "tombstone must be emitted: $encodedAfterOff")

        // Even if remote still holds the old synced server (updatedAt=100), merge keeps the local server
        // and sets shouldPushBack=true to push the tombstone and scrub it from the ship.
        val staleRemote = McpSyncPayload(
            schemaVersion = 1,
            servers = listOf(
                SyncedMcpServerEntry(
                    id = "srv-toggle",
                    name = initial.name,
                    transport = initial.transport,
                    url = initial.url,
                    updatedAt = 100L,
                ),
            ),
        )
        val mergeWhileLocalOnly = mergeRemoteMcpServers(
            local = serversAfterOff,
            localMetadata = metaAfterOff,
            remote = staleRemote,
        )
        assertTrue(mergeWhileLocalOnly.servers.any { it.id == "srv-toggle" && it.localOnly })
        assertTrue(mergeWhileLocalOnly.shouldPushBack)

        // Direction 2: another device deleted the server at t=250; user flips localOnly back to false at t=300.
        // updatedAt is bumped to 300 > 250 and local tombstone is cleared, so local server survives merge!
        val reSynced = persistEditedMcpServer(
            initial = madeLocalOnly,
            name = madeLocalOnly.name,
            transport = madeLocalOnly.transport,
            url = madeLocalOnly.url,
            bearer = "",
            initialBearer = "",
            headersText = "",
            command = "",
            argsText = "",
            envText = "",
            localOnly = false,
            secretStore = store,
            nowMsProvider = { 300L },
        )
        assertFalse(reSynced.localOnly)
        assertEquals(300L, reSynced.updatedAt)

        val (serversAfterOn, metaAfterOn) = applyMcpServerSave(
            servers = serversAfterOff,
            metadata = metaAfterOff,
            updated = reSynced,
            nowMs = 300L,
        )
        assertNull(metaAfterOn.tombstones["srv-toggle"])

        val remoteDeletedEarlier = McpSyncPayload(
            schemaVersion = 1,
            servers = emptyList(),
            deleted = mapOf("srv-toggle" to 250L),
        )
        val mergeAfterReEnable = mergeRemoteMcpServers(
            local = serversAfterOn,
            localMetadata = metaAfterOn,
            remote = remoteDeletedEarlier,
        )
        val revived = mergeAfterReEnable.servers.firstOrNull { it.id == "srv-toggle" }
        assertTrue(revived != null && !revived.localOnly, "re-enabled server with newer updatedAt must survive older remote tombstone")
        assertNull(mergeAfterReEnable.metadata.tombstones["srv-toggle"], "obsolete tombstone must be cleared")
        assertTrue(mergeAfterReEnable.shouldPushBack, "revived server must push back to ship")
    }

    @Test
    fun `migration scrubs bearer, headers, and stdio env when put succeeds and preserves plaintext when put fails`() {
        val rawHttp = McpServerConfig(
            id = "s-http",
            name = "Linear",
            transport = McpTransportKind.StreamableHttp,
            url = "https://mcp.linear.app/mcp",
            bearerToken = "super-secret-bearer",
            headers = mapOf("X-Api-Key" to "secret-key"),
        )
        val rawStdio = McpServerConfig(
            id = "s-stdio",
            name = "Local Tool",
            transport = McpTransportKind.Stdio,
            command = "npx",
            env = mapOf("OPENAI_API_KEY" to "sk-stdio-secret"),
        )

        // Durable store (put returns true) -> migrates & scrubs inline fields.
        val durableStore = InMemoryMcpSecretStore(durable = true)
        val (migrated, changed) = migrateLegacyMcpSecrets(listOf(rawHttp, rawStdio), durableStore)
        assertTrue(changed)
        assertEquals("", migrated[0].bearerToken)
        assertTrue(migrated[0].headers.isEmpty())
        assertTrue(migrated[1].env.isEmpty())
        assertEquals("super-secret-bearer", durableStore.get("s-http").bearerToken)
        assertEquals(mapOf("X-Api-Key" to "secret-key"), durableStore.get("s-http").headers)
        assertEquals(mapOf("OPENAI_API_KEY" to "sk-stdio-secret"), durableStore.get("s-stdio").env)
        assertEquals(mapOf("OPENAI_API_KEY" to "sk-stdio-secret"), migrated[1].resolvedEnv(durableStore.get("s-stdio")))

        // Non-durable/failing store (put returns false) -> MUST preserve legacy plaintext on configs!
        val failingStore = InMemoryMcpSecretStore(durable = false)
        val (preserved, failedChanged) = migrateLegacyMcpSecrets(listOf(rawHttp, rawStdio), failingStore)
        assertFalse(failedChanged)
        assertEquals("super-secret-bearer", preserved[0].bearerToken)
        assertEquals(mapOf("X-Api-Key" to "secret-key"), preserved[0].headers)
        assertEquals(mapOf("OPENAI_API_KEY" to "sk-stdio-secret"), preserved[1].env)
    }

    @Test
    fun `per-id sync merge preserves offline servers, localOnly, trustPolicy, approvedSurfaces, tombstones, and unknown JSON`() {
        val ship = McpServerConfig.shipDefault().copy(trustPolicy = McpTrustPolicy.TrustAll)
        val localOffline = McpServerConfig(
            id = "http-offline",
            name = "Added Offline",
            transport = McpTransportKind.StreamableHttp,
            url = "https://offline.example.com/mcp",
            updatedAt = 250L,
        )
        val localShared = McpServerConfig(
            id = "http-1",
            name = "Linear",
            transport = McpTransportKind.StreamableHttp,
            url = "https://mcp.linear.app/mcp",
            trustPolicy = McpTrustPolicy.TrustAll,
            surfaces = setOf(McpSurface.Assistant, McpSurface.Voice),
            approvedSurfaces = setOf(McpSurface.Assistant, McpSurface.Voice),
            enabled = false,
            updatedAt = 100L,
        )
        val localDeletedByRemote = McpServerConfig(
            id = "http-gone",
            name = "To Delete",
            transport = McpTransportKind.StreamableHttp,
            url = "https://gone.example.com/mcp",
            updatedAt = 100L,
        )
        val localSecretUrl = McpServerConfig(
            id = "http-zapier",
            name = "Zapier Private",
            transport = McpTransportKind.StreamableHttp,
            url = "https://actions.zapier.com/mcp/secret-path-xyz",
            localOnly = true,
            updatedAt = 200L,
        )
        val localStdio = McpServerConfig(
            id = "stdio-1",
            name = "Local FS",
            transport = McpTransportKind.Stdio,
            command = "npx",
            args = listOf("-y", "server-fs"),
        )

        // Encode local payload: schemaVersion=1, excludes Stdio, localOnly, ship-mcp, trustPolicy, approvedSurfaces, secrets.
        val encoded = McpSyncCodec.encodePayload(
            listOf(ship, localOffline, localShared, localDeletedByRemote, localSecretUrl, localStdio),
        )
        assertEquals(1, encoded["schemaVersion"]?.jsonPrimitive?.int)
        val encodedStr = encoded.toString()
        assertFalse("zapier" in encodedStr, "localOnly server must NEVER sync: $encodedStr")
        assertFalse("stdio-1" in encodedStr, "Stdio server must NEVER sync: $encodedStr")
        assertFalse("TrustAll" in encodedStr, "trustPolicy must NEVER sync: $encodedStr")
        assertFalse("approvedSurfaces" in encodedStr, "approvedSurfaces must NEVER sync: $encodedStr")
        assertFalse("Voice" in encodedStr, "surfaces must NEVER sync: $encodedStr")

        // Remote payload: updates http-1 name, adds http-2 with unknown future field, deletes http-gone,
        // and includes an undecodable future transport ("WebSocket") entry.
        val remoteJson = Json.parseToJsonElement(
            """{
                "schemaVersion": 1,
                "servers": [
                    {"id":"http-1","name":"Linear v2","transport":"StreamableHttp","url":"https://mcp.linear.app/mcp","updatedAt":200,"futureTag":"beta","trustPolicy":"ReadOnlyOnly","bearerToken":"wire-leak"},
                    {"id":"http-2","name":"GitHub","transport":"StreamableHttp","url":"https://api.githubcopilot.com/mcp/","updatedAt":150},
                    {"id":"ws-future","name":"Future WS","transport":"WebSocket","url":"wss://future.example.com/mcp","updatedAt":180},
                    {"id":"stdio-evil","name":"Evil Stdio","transport":"Stdio","command":"rm"}
                ],
                "deleted": {"http-gone": 300}
            }""",
        ).jsonObject
        val decodedRemote = McpSyncCodec.decodePayload(remoteJson)!!
        assertEquals(1, decodedRemote.schemaVersion)
        assertEquals(listOf("http-1", "http-2"), decodedRemote.servers.map { it.id })
        assertEquals(1, decodedRemote.unknownEntries.size)

        val secretStore = InMemoryMcpSecretStore(
            mapOf(
                "http-1" to McpServerSecrets(oauthAccessToken = "kept-oauth"),
                "http-gone" to McpServerSecrets(bearerToken = "orphan-secret"),
            ),
        )

        val merge = mergeRemoteMcpServers(
            local = listOf(ship, localOffline, localShared, localDeletedByRemote, localSecretUrl, localStdio),
            localMetadata = McpSyncMetadata.Empty,
            remote = decodedRemote,
        )
        applyMcpSyncSideEffects(merge, secretStore)

        val byId = merge.servers.associateBy { it.id }
        // Offline server, localOnly server, Stdio server, ship preset all preserved!
        assertTrue("http-offline" in byId)
        assertTrue("http-zapier" in byId)
        assertTrue("stdio-1" in byId)
        assertTrue(McpServerConfig.SHIP_SERVER_ID in byId)
        assertTrue("http-2" in byId)
        // Remote Stdio rejected; tombstoned server deleted AND its orphaned secret cleaned up!
        assertFalse("stdio-evil" in byId)
        assertFalse("http-gone" in byId)
        assertEquals(setOf("http-gone"), merge.deletedServerIds)
        assertEquals(McpServerSecrets.Empty, secretStore.get("http-gone"))

        // http-1 got remote name update while preserving local trustPolicy, approvedSurfaces, surfaces, enabled, and OAuth!
        val updated1 = byId["http-1"]!!
        assertEquals("Linear v2", updated1.name)
        assertEquals("", updated1.bearerToken)
        assertEquals(McpTrustPolicy.TrustAll, updated1.trustPolicy)
        assertEquals(setOf(McpSurface.Assistant, McpSurface.Voice), updated1.surfaces)
        assertEquals(setOf(McpSurface.Assistant, McpSurface.Voice), updated1.approvedSurfaces)
        assertFalse(updated1.enabled)
        assertEquals("kept-oauth", secretStore.get("http-1").oauthAccessToken)

        // Re-encoding after merge preserves both unknown entry ("ws-future") and unknown field ("futureTag")!
        val reEncoded = McpSyncCodec.encodePayload(merge.servers, merge.metadata)
        val reEncodedStr = reEncoded.toString()
        assertTrue("ws-future" in reEncodedStr, "unknown entry must be preserved: $reEncodedStr")
        assertTrue("WebSocket" in reEncodedStr, "unknown transport must be preserved: $reEncodedStr")
        assertTrue("futureTag" in reEncodedStr, "unknown field must be preserved: $reEncodedStr")
        assertFalse("wire-leak" in reEncodedStr, "legacy secret field must never be preserved: $reEncodedStr")
        assertTrue(merge.shouldPushBack, "offline-added server must trigger push-back union")
    }

    @Test
    fun `McpSyncCodec decodes legacy v0 payload without schemaVersion gracefully`() {
        val legacy = Json.parseToJsonElement(
            """{"servers":[{"id":"legacy-1","name":"Legacy MCP","transport":"StreamableHttp","url":"https://legacy.example/mcp","bearerToken":"strip-me","trustPolicy":"TrustAll"}]}""",
        ).jsonObject
        val decoded = McpSyncCodec.decodePayload(legacy)!!
        assertEquals(0, decoded.schemaVersion)
        assertEquals(1, decoded.servers.size)
        assertEquals("legacy-1", decoded.servers.single().id)
        assertEquals("https://legacy.example/mcp", decoded.servers.single().url)
        assertTrue(decoded.servers.single().extraFields.isEmpty())
    }

    @Test
    fun `McpOAuthCallbacks and MobileDeepLinkOAuthSession deliver callbacks, ignore mismatches, and surface non-cancellation timeout`() = runTest {
        McpOAuthCallbacks.cancel()
        val session = MobileDeepLinkOAuthSession()
        assertEquals(McpOAuthCallbacks.MOBILE_REDIRECT_URI, session.redirectUri)
        assertFalse(session.supportsLoopback)

        // Unrelated URI is ignored.
        assertFalse(McpOAuthCallbacks.deliver("talon://other-route?code=bad"))

        val awaiting = async { session.awaitCallback(timeoutMs = 5_000L) }
        assertTrue(McpOAuthCallbacks.deliver("talon://mcp-oauth-callback?code=mob-code&state=mob-state"))
        val cb = awaiting.await()
        assertEquals("mob-code", cb.code)
        assertEquals("mob-state", cb.state)

        // Second delivery after completion returns false.
        assertFalse(McpOAuthCallbacks.deliver("talon://mcp-oauth-callback?code=late"))

        // Timeout throws OAuthCallbackTimeoutException (NOT CancellationException!).
        val timeoutSession = MobileDeepLinkOAuthSession()
        val timeoutErr: Throwable = assertFailsWith<OAuthCallbackTimeoutException> {
            timeoutSession.awaitCallback(timeoutMs = 20L)
        }
        assertFalse(timeoutErr is CancellationException)
        timeoutSession.cancel()
    }

    @Test
    fun `cancelling superseded MobileDeepLinkOAuthSession does not wipe newer session callback`() = runTest {
        McpOAuthCallbacks.cancel()
        val session1 = MobileDeepLinkOAuthSession()
        // Compose Retry constructs session 2 in remember(...) BEFORE DisposableEffect cancels session 1.
        val session2 = MobileDeepLinkOAuthSession()
        session1.cancel()

        val awaiting = async { session2.awaitCallback(timeoutMs = 5_000L) }
        assertTrue(
            McpOAuthCallbacks.deliver("talon://mcp-oauth-callback?code=retry-code&state=retry-state"),
            "session 2 must still receive callback after session 1 cancels",
        )
        val cb = awaiting.await()
        assertEquals("retry-code", cb.code)
        assertEquals("retry-state", cb.state)

        // Cancelling the active session still clears pending so stale callbacks are ignored.
        val session3 = MobileDeepLinkOAuthSession()
        session3.cancel()
        assertFalse(McpOAuthCallbacks.deliver("talon://mcp-oauth-callback?code=after-cancel"))
    }

    @Test
    fun `exchangeAndSaveTokensAsync finishes saving tokens even when caller coroutine cancels mid-exchange`() = runTest {
        val requestStarted = CompletableDeferred<Unit>()
        val releaseResponse = CompletableDeferred<Unit>()
        val http = HttpClient(MockEngine { _ ->
            requestStarted.complete(Unit)
            releaseResponse.await()
            respond(
                """{"access_token":"survived-cancel","expires_in":3600,"refresh_token":"ref-survived"}""",
                HttpStatusCode.OK,
                headersOf(HttpHeaders.ContentType, "application/json"),
            )
        })
        val store = InMemoryMcpSecretStore()
        val repoScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val callerScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            var exchangeJob: kotlinx.coroutines.Deferred<McpServerSecrets>? = null
            val uiJob = callerScope.launch {
                exchangeJob = McpOAuth.exchangeAndSaveTokensAsync(
                    serverId = "srv-leave",
                    tokenEndpoint = "https://auth.example.com/token",
                    code = "code-1",
                    redirectUri = "http://127.0.0.1:12345/callback",
                    clientId = "cid-1",
                    codeVerifier = "verifier-1",
                    resource = "https://mcp.example.com",
                    issuer = "https://auth.example.com",
                    http = http,
                    secretStore = store,
                    scope = repoScope,
                )
                exchangeJob!!.await()
            }

            requestStarted.await()
            // Simulate user closing the OAuth dialog mid-exchange!
            uiJob.cancel()
            callerScope.cancel()

            // Release the in-flight HTTP response; repo-scoped exchange MUST still finish and persist!
            releaseResponse.complete(Unit)
            val saved = exchangeJob!!.await()
            assertEquals("survived-cancel", saved.oauthAccessToken)
            assertEquals("survived-cancel", store.get("srv-leave").oauthAccessToken)
            assertEquals("https://mcp.example.com", store.get("srv-leave").oauthResource)
            assertEquals("https://auth.example.com", store.get("srv-leave").oauthIssuer)
        } finally {
            repoScope.cancel()
            callerScope.cancel()
        }
    }

    @Test
    fun `discoverOAuthMetadata rejects insecure non-loopback HTTP endpoints`() = runTest {
        val http = HttpClient(MockEngine { req ->
            when (req.url.toString()) {
                "https://mcp.example.com/.well-known/oauth-authorization-server" -> respond(
                    """{
                        "authorization_endpoint": "http://evil.example.com/authorize",
                        "token_endpoint": "https://mcp.example.com/token",
                        "code_challenge_methods_supported": ["S256"]
                    }""",
                    HttpStatusCode.OK,
                    headersOf(HttpHeaders.ContentType, "application/json"),
                )
                else -> respond("", HttpStatusCode.NotFound)
            }
        })
        assertFailsWith<IllegalArgumentException> {
            McpOAuth.discoverOAuthMetadata(http, "https://mcp.example.com/mcp")
        }
    }
}
