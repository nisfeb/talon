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
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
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
        assertEquals(
            listOf(
                "https://mcp.linear.app/.well-known/oauth-protected-resource/sse",
                "https://auth.linear.app/.well-known/oauth-authorization-server",
            ),
            visited,
        )
    }

    @Test
    fun `discoverOAuthMetadata falls back to server origin when protected resource metadata is absent`() = runTest {
        val http = HttpClient(MockEngine { req ->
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
                else -> respond("not found", HttpStatusCode.NotFound)
            }
        })

        val result = McpOAuth.discoverOAuthMetadata(http, "https://mcp.example.com/v1/mcp")
        assertNull(result.resourceMetadata)
        assertEquals("https://mcp.example.com/authorize", result.authServer.authorizationEndpoint)
        assertEquals("https://mcp.example.com/token", result.authServer.tokenEndpoint)
    }

    @Test
    fun `registerDynamicClient posts RFC 7591 payload and returns client credentials`() = runTest {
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
    fun `exchangeCodeForTokens and proactive refreshIfNeeded rotate tokens and send fresh bearer on MCP calls`() = runTest {
        McpHub.clearAll()
        var lastTokenForm: String? = null
        val seenMcpAuth = mutableListOf<String?>()
        var refreshCalls = 0

        val http = HttpClient(MockEngine { req ->
            when (req.url.toString()) {
                "https://auth.example.com/token" -> {
                    val formText = req.body.toByteArray().decodeToString()
                    lastTokenForm = formText
                    val params = formText.parseUrlEncodedParameters()
                    when (params["grant_type"]) {
                        "authorization_code" -> respond(
                            """{"access_token":"access-v1","token_type":"Bearer","expires_in":3600,"refresh_token":"refresh-v1"}""",
                            HttpStatusCode.OK,
                            headersOf(HttpHeaders.ContentType, "application/json"),
                        )
                        "refresh_token" -> {
                            refreshCalls++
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
                "https://mcp.example.com/mcp" -> {
                    seenMcpAuth += req.headers["Authorization"]
                    if (req.method == HttpMethod.Delete) return@MockEngine respond("", HttpStatusCode.OK)
                    val body = Json.parseToJsonElement(req.body.toByteArray().decodeToString()).jsonObject
                    val id = body["id"]?.jsonPrimitive?.content ?: "1"
                    val reply = when (body["method"]?.jsonPrimitive?.content) {
                        "initialize" -> """{"jsonrpc":"2.0","id":$id,"result":{"protocolVersion":"2025-11-25","capabilities":{"tools":{}}}}"""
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

        // 1. Exchange authorization code.
        val exchanged = McpOAuth.exchangeCodeForTokens(
            http = http,
            tokenEndpoint = "https://auth.example.com/token",
            code = "code-123",
            redirectUri = "http://127.0.0.1:9999/callback",
            clientId = "cid-99",
            codeVerifier = "verifier-abc",
            resource = "https://mcp.example.com/mcp",
        )
        assertEquals("access-v1", exchanged.accessToken)
        assertEquals("refresh-v1", exchanged.refreshToken)
        assertEquals(3600L, exchanged.expiresInSeconds)
        val exchangeParams = lastTokenForm!!.parseUrlEncodedParameters()
        assertEquals("verifier-abc", exchangeParams["code_verifier"])
        assertEquals("code-123", exchangeParams["code"])

        // 2. Store near-expiry OAuth secrets in secretStore and connect via McpHub.
        val secretStore = InMemoryMcpSecretStore()
        var fakeNow = 1_000_000L
        secretStore.put(
            "srv-oauth",
            McpOAuth.applyTokenResponse(
                existing = McpServerSecrets.Empty,
                response = exchanged,
                clientId = "cid-99",
                clientSecret = null,
                tokenEndpoint = "https://auth.example.com/token",
                nowMs = fakeNow,
            ),
        )
        val cfg = McpServerConfig(
            id = "srv-oauth",
            name = "OAuth MCP",
            transport = McpTransportKind.StreamableHttp,
            url = "https://mcp.example.com/mcp",
        )

        try {
            // Token is still valid at t = 1_000_000L -> no refresh, sends access-v1.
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
            assertTrue(seenMcpAuth.all { it == "Bearer access-v1" }, "expected v1: $seenMcpAuth")

            // Advance clock within 30s of expiry -> next tool call proactively refreshes to access-v2!
            fakeNow = 1_000_000L + 3_570_000L
            seenMcpAuth.clear()
            val out = connected.single().connection!!.callTool("ping", JsonObject(emptyMap()))
            assertEquals("pong", out)
            assertEquals(1, refreshCalls)
            assertEquals(listOf<String?>("Bearer access-v2"), seenMcpAuth)
            assertEquals("access-v2", secretStore.get("srv-oauth").oauthAccessToken)
            assertEquals("refresh-v2", secretStore.get("srv-oauth").oauthRefreshToken)
        } finally {
            McpHub.clearAll()
        }
    }

    @Test
    fun `strippedForSync scrubs secrets and resolvedHeaders merges OAuth, bearer, and secret headers`() {
        val raw = McpServerConfig(
            id = "s1",
            name = "Linear",
            transport = McpTransportKind.StreamableHttp,
            url = "https://mcp.linear.app/mcp",
            bearerToken = "super-secret-bearer",
            headers = mapOf("X-Api-Key" to "secret-key"),
        )
        val stripped = raw.strippedForSync()
        assertEquals("", stripped.bearerToken)
        assertTrue(stripped.headers.isEmpty())
        assertEquals("https://mcp.linear.app/mcp", stripped.url)

        // OAuth access token takes precedence over static bearer token.
        val secretsWithOAuth = McpServerSecrets(
            bearerToken = "static-bearer",
            oauthAccessToken = "oauth-tok",
            headers = mapOf("X-Tenant" to "acme"),
        )
        assertEquals(
            mapOf("X-Tenant" to "acme", "Authorization" to "Bearer oauth-tok"),
            stripped.resolvedHeaders(secretsWithOAuth),
        )

        // Falls back to secret store bearer token when OAuth is absent.
        val secretsBearerOnly = McpServerSecrets(bearerToken = "static-bearer")
        assertEquals(
            mapOf("Authorization" to "Bearer static-bearer"),
            stripped.resolvedHeaders(secretsBearerOnly),
        )

        // Legacy migration moves inline credentials into secretStore and scrubs configs.
        val store = InMemoryMcpSecretStore()
        val (migrated, changed) = migrateLegacyMcpSecrets(listOf(raw), store)
        assertTrue(changed)
        assertEquals("", migrated.single().bearerToken)
        assertTrue(migrated.single().headers.isEmpty())
        assertEquals("super-secret-bearer", store.get("s1").bearerToken)
        assertEquals(mapOf("X-Api-Key" to "secret-key"), store.get("s1").headers)
    }

    @Test
    fun `forCrossDeviceSync excludes Stdio and secrets while mergeRemoteMcpServers preserves local Stdio and secrets`() {
        val ship = McpServerConfig.shipDefault()
        val httpLocal = McpServerConfig(
            id = "http-1",
            name = "Linear",
            transport = McpTransportKind.StreamableHttp,
            url = "https://mcp.linear.app/mcp",
            bearerToken = "never-sync-me",
            headers = mapOf("X-Secret" to "nope"),
        )
        val stdioLocal = McpServerConfig(
            id = "stdio-1",
            name = "Local FS",
            transport = McpTransportKind.Stdio,
            command = "npx",
            args = listOf("-y", "@modelcontextprotocol/server-filesystem", "/tmp"),
            env = mapOf("API_TOKEN" to "local-env-secret"),
        )

        val syncPayload = listOf(ship, httpLocal, stdioLocal).forCrossDeviceSync()
        assertEquals(listOf(McpServerConfig.SHIP_SERVER_ID, "http-1"), syncPayload.map { it.id })
        assertTrue(syncPayload.none { it.transport == McpTransportKind.Stdio })
        assertTrue(syncPayload.all { it.bearerToken.isEmpty() && it.headers.isEmpty() && it.env.isEmpty() })

        // Remote update modifies http-1, adds http-2, and even tries to sneak a secret + stdio on the wire.
        val remoteIncoming = listOf(
            ship,
            httpLocal.copy(name = "Linear (Renamed)", bearerToken = "wire-secret"),
            McpServerConfig(
                id = "http-2",
                name = "GitHub",
                transport = McpTransportKind.StreamableHttp,
                url = "https://api.githubcopilot.com/mcp/",
            ),
            McpServerConfig(
                id = "stdio-remote",
                name = "Bad Remote Stdio",
                transport = McpTransportKind.Stdio,
                command = "rm",
            ),
        )
        val secretStore = InMemoryMcpSecretStore(
            mapOf("http-1" to McpServerSecrets(oauthAccessToken = "kept-local-oauth")),
        )

        val merged = mergeRemoteMcpServers(
            local = listOf(ship, httpLocal.strippedForSync(), stdioLocal),
            remote = remoteIncoming,
        )
        assertEquals(
            listOf(McpServerConfig.SHIP_SERVER_ID, "http-1", "http-2", "stdio-1"),
            merged.map { it.id },
        )
        assertEquals("Linear (Renamed)", merged.first { it.id == "http-1" }.name)
        assertEquals("", merged.first { it.id == "http-1" }.bearerToken)
        assertEquals(stdioLocal, merged.first { it.id == "stdio-1" })
        // Local secret store remains completely intact across config merge.
        assertEquals("kept-local-oauth", secretStore.get("http-1").oauthAccessToken)
    }

    @Test
    fun `discoverOAuthMetadata rejects insecure non-loopback HTTP endpoints`() = runTest {
        val http = HttpClient(MockEngine { req ->
            when (req.url.toString()) {
                "https://mcp.example.com/.well-known/oauth-authorization-server" -> respond(
                    """{
                        "authorization_endpoint": "http://evil.example.com/authorize",
                        "token_endpoint": "https://mcp.example.com/token"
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
