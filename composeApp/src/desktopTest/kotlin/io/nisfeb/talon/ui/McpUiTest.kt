package io.nisfeb.talon.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import io.ktor.http.headersOf
import io.nisfeb.talon.ai.InMemoryMcpSecretStore
import io.nisfeb.talon.ai.McpOAuthRedirectSession
import io.nisfeb.talon.ai.McpServerConfig
import io.nisfeb.talon.ai.McpServerSecrets
import io.nisfeb.talon.ai.McpTransportKind
import io.nisfeb.talon.ai.OAuthCallbackResult
import io.nisfeb.talon.ai.OAuthCallbackTimeoutException
import kotlinx.coroutines.CompletableDeferred
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class McpUiTest {

    @Test
    fun `McpServerEditDialog hydrates and preserves custom headers and stdio env via McpSecretStore`() = runComposeUiTest {
        val store = InMemoryMcpSecretStore(
            mapOf(
                "http-1" to McpServerSecrets(
                    bearerToken = "tok-1",
                    headers = mapOf("X-Tenant" to "acme", "X-Region" to "us-east"),
                ),
                "stdio-1" to McpServerSecrets(
                    env = mapOf("API_KEY" to "sk-local-123", "MODE" to "fast"),
                ),
            ),
        )
        val httpCfg = McpServerConfig(
            id = "http-1",
            name = "Linear",
            transport = McpTransportKind.StreamableHttp,
            url = "https://mcp.linear.app/mcp",
        )
        val stdioCfg = McpServerConfig(
            id = "stdio-1",
            name = "Local FS",
            transport = McpTransportKind.Stdio,
            command = "npx",
            args = listOf("-y", "server-fs"),
        )

        var currentEdit by mutableStateOf<McpServerConfig?>(httpCfg)
        var savedCfg: McpServerConfig? = null

        setContent {
            MaterialTheme {
                currentEdit?.let { editing ->
                    McpServerEditDialog(
                        initial = editing,
                        secretStore = store,
                        onSave = {
                            savedCfg = it
                            currentEdit = null
                        },
                        onStartOAuth = {},
                        onSignOutOAuth = {},
                        onDismiss = { currentEdit = null },
                    )
                }
            }
        }

        // HTTP edit dialog hydrates custom headers from secretStore and shows "Don't sync" toggle.
        onNodeWithText("X-Tenant: acme\nX-Region: us-east").assertIsDisplayed()
        onNodeWithText("Don't sync").assertIsDisplayed()
        onNodeWithText("Save").performClick()
        waitForIdle()

        assertEquals(emptyMap(), savedCfg!!.headers, "headers must be scrubbed from config")
        assertEquals(mapOf("X-Tenant" to "acme", "X-Region" to "us-east"), store.get("http-1").headers)

        // Now open edit on Stdio server -> hydrates envText from secretStore and preserves it on Save!
        savedCfg = null
        currentEdit = stdioCfg
        waitForIdle()

        onNodeWithText("API_KEY=sk-local-123\nMODE=fast").assertIsDisplayed()
        onNodeWithText("Save").performClick()
        waitForIdle()

        assertEquals(emptyMap(), savedCfg!!.env, "stdio env must be scrubbed from config")
        assertEquals(mapOf("API_KEY" to "sk-local-123", "MODE" to "fast"), store.get("stdio-1").env)
    }

    @Test
    fun `McpOAuthFlowDialog surfaces timeout error with Retry button, reuses DCR client, omits auth-server scopes, and completes on Retry`() = runComposeUiTest {
        var registerCalls = 0
        var lastOpenedAuthorizeUrl: String? = null
        val http = HttpClient(MockEngine { req ->
            when (req.url.toString()) {
                "https://mcp.example.com/.well-known/oauth-authorization-server" -> respond(
                    """{
                        "issuer": "https://auth.example.com",
                        "authorization_endpoint": "https://auth.example.com/authorize",
                        "token_endpoint": "https://auth.example.com/token",
                        "registration_endpoint": "https://auth.example.com/register",
                        "code_challenge_methods_supported": ["S256"],
                        "scopes_supported": ["admin", "super_dangerous"]
                    }""",
                    HttpStatusCode.OK,
                    headersOf(HttpHeaders.ContentType, "application/json"),
                )
                "https://auth.example.com/register" -> {
                    registerCalls++
                    respond(
                        """{"client_id":"should-not-reregister"}""",
                        HttpStatusCode.Created,
                        headersOf(HttpHeaders.ContentType, "application/json"),
                    )
                }
                "https://auth.example.com/token" -> respond(
                    """{"access_token":"tok-retried","expires_in":3600,"refresh_token":"ref-retried"}""",
                    HttpStatusCode.OK,
                    headersOf(HttpHeaders.ContentType, "application/json"),
                )
                else -> respond("", HttpStatusCode.NotFound)
            }
        })

        // Pre-seed an existing registered client_id for the same issuer/tokenEndpoint/redirectUri so DCR is reused.
        val store = InMemoryMcpSecretStore(
            mapOf(
                "srv-retry" to McpServerSecrets(
                    oauthClientId = "reused-cid-77",
                    oauthTokenEndpoint = "https://auth.example.com/token",
                    oauthIssuer = "https://auth.example.com",
                    oauthRedirectUri = "http://127.0.0.1:44444/callback",
                ),
            ),
        )
        val server = McpServerConfig(
            id = "srv-retry",
            name = "Retry MCP",
            transport = McpTransportKind.StreamableHttp,
            url = "https://mcp.example.com/mcp",
        )

        var sessionAttempts = 0
        var signedInMessage: String? = null

        setContent {
            MaterialTheme {
                McpOAuthFlowDialog(
                    server = server,
                    http = http,
                    secretStore = store,
                    sessionFactory = {
                        val attemptNum = ++sessionAttempts
                        object : McpOAuthRedirectSession {
                            override val redirectUri = "http://127.0.0.1:44444/callback"
                            override val supportsLoopback = true
                            override suspend fun awaitCallback(timeoutMs: Long): OAuthCallbackResult {
                                if (attemptNum == 1) {
                                    throw OAuthCallbackTimeoutException("Timed out waiting for browser OAuth callback.")
                                }
                                val st = Url(lastOpenedAuthorizeUrl!!).parameters["state"]!!
                                return OAuthCallbackResult(code = "good-code-2", state = st)
                            }
                            override fun cancel() {}
                        }
                    },
                    openBrowser = { url ->
                        lastOpenedAuthorizeUrl = url
                        true
                    },
                    onSignedIn = { signedInMessage = it },
                    onDismiss = {},
                )
            }
        }

        // First attempt times out -> dialog MUST surface error message + Retry button (not wedged!).
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithText("Retry").fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithText("Timed out waiting for browser OAuth callback.").assertIsDisplayed()
        onNodeWithText("Retry").assertIsDisplayed()

        // Verify conservative scopes: auth server had scopes_supported, PRM was absent -> scope param omitted!
        assertNull(Url(lastOpenedAuthorizeUrl!!).parameters["scope"], "must omit scope when PRM advertises none")
        assertEquals("reused-cid-77", Url(lastOpenedAuthorizeUrl!!).parameters["client_id"])
        assertEquals(0, registerCalls, "must reuse existing client_id instead of re-running DCR")

        // Click Retry -> second attempt succeeds and stores tokens!
        onNodeWithText("Retry").performClick()
        waitUntil(timeoutMillis = 5_000) { signedInMessage != null }

        assertEquals("Signed in with OAuth", signedInMessage)
        assertEquals("tok-retried", store.get("srv-retry").oauthAccessToken)
        assertEquals("ref-retried", store.get("srv-retry").oauthRefreshToken)
        assertEquals("https://mcp.example.com/mcp", store.get("srv-retry").oauthResource)
        assertEquals("https://auth.example.com", store.get("srv-retry").oauthIssuer)
        assertEquals(0, registerCalls)
    }

    @Test
    fun `McpOAuthFlowDialog dismissed mid-token-exchange still finishes persisting token on repo scope`() = runComposeUiTest {
        val tokenPostStarted = CompletableDeferred<Unit>()
        val releaseTokenPost = CompletableDeferred<Unit>()
        var openedUrl: String? = null

        val http = HttpClient(MockEngine { req ->
            when (req.url.toString()) {
                "https://mcp.example.com/.well-known/oauth-authorization-server" -> respond(
                    """{
                        "issuer": "https://auth.example.com",
                        "authorization_endpoint": "https://auth.example.com/authorize",
                        "token_endpoint": "https://auth.example.com/token",
                        "registration_endpoint": "https://auth.example.com/register",
                        "code_challenge_methods_supported": ["S256"]
                    }""",
                    HttpStatusCode.OK,
                    headersOf(HttpHeaders.ContentType, "application/json"),
                )
                "https://auth.example.com/register" -> respond(
                    """{"client_id":"cid-leave"}""",
                    HttpStatusCode.Created,
                    headersOf(HttpHeaders.ContentType, "application/json"),
                )
                "https://auth.example.com/token" -> {
                    tokenPostStarted.complete(Unit)
                    releaseTokenPost.await()
                    respond(
                        """{"access_token":"saved-after-dismiss","expires_in":3600,"refresh_token":"ref-after-dismiss"}""",
                        HttpStatusCode.OK,
                        headersOf(HttpHeaders.ContentType, "application/json"),
                    )
                }
                else -> respond("", HttpStatusCode.NotFound)
            }
        })

        val store = InMemoryMcpSecretStore()
        val server = McpServerConfig(
            id = "srv-dismiss",
            name = "Dismiss Mid Exchange",
            transport = McpTransportKind.StreamableHttp,
            url = "https://mcp.example.com/mcp",
        )
        var showDialog by mutableStateOf(true)

        setContent {
            MaterialTheme {
                if (showDialog) {
                    McpOAuthFlowDialog(
                        server = server,
                        http = http,
                        secretStore = store,
                        sessionFactory = {
                            object : McpOAuthRedirectSession {
                                override val redirectUri = "http://127.0.0.1:45555/callback"
                                override val supportsLoopback = true
                                override suspend fun awaitCallback(timeoutMs: Long): OAuthCallbackResult {
                                    val st = Url(openedUrl!!).parameters["state"]!!
                                    return OAuthCallbackResult(code = "leave-code", state = st)
                                }
                                override fun cancel() {}
                            }
                        },
                        openBrowser = { url ->
                            openedUrl = url
                            true
                        },
                        onSignedIn = { showDialog = false },
                        onDismiss = { showDialog = false },
                    )
                }
            }
        }

        // Wait until token exchange POST is actively in flight (real-time wait).
        val deadline = System.currentTimeMillis() + 5_000L
        while (!tokenPostStarted.isCompleted && System.currentTimeMillis() < deadline) {
            Thread.sleep(20)
        }
        assertTrue(tokenPostStarted.isCompleted, "token exchange should have started")

        // Close/dismiss the dialog mid-exchange!
        showDialog = false
        waitForIdle()

        // Release the HTTP response; repo-scoped exchange MUST finish saving tokens to secretStore!
        releaseTokenPost.complete(Unit)
        val saveDeadline = System.currentTimeMillis() + 5_000L
        while (store.get("srv-dismiss").oauthAccessToken.isBlank() && System.currentTimeMillis() < saveDeadline) {
            Thread.sleep(20)
        }
        assertEquals("saved-after-dismiss", store.get("srv-dismiss").oauthAccessToken)
        assertEquals("ref-after-dismiss", store.get("srv-dismiss").oauthRefreshToken)
        assertEquals("http://127.0.0.1:45555/callback", store.get("srv-dismiss").oauthRedirectUri)
    }

    @Test
    fun `McpOAuthFlowDialog triggers fresh DCR when redirectUri port changes`() = runComposeUiTest {
        val registeredRedirects = mutableListOf<String>()
        var openedUrl: String? = null
        val http = HttpClient(MockEngine { req ->
            when (req.url.toString()) {
                "https://mcp.example.com/.well-known/oauth-authorization-server" -> respond(
                    """{
                        "issuer": "https://auth.example.com",
                        "authorization_endpoint": "https://auth.example.com/authorize",
                        "token_endpoint": "https://auth.example.com/token",
                        "registration_endpoint": "https://auth.example.com/register",
                        "code_challenge_methods_supported": ["S256"]
                    }""",
                    HttpStatusCode.OK,
                    headersOf(HttpHeaders.ContentType, "application/json"),
                )
                "https://auth.example.com/register" -> {
                    val body = String(req.body.toByteArray())
                    registeredRedirects += body
                    respond(
                        """{"client_id":"fresh-cid-${registeredRedirects.size}"}""",
                        HttpStatusCode.Created,
                        headersOf(HttpHeaders.ContentType, "application/json"),
                    )
                }
                "https://auth.example.com/token" -> respond(
                    """{"access_token":"tok-fresh","expires_in":3600}""",
                    HttpStatusCode.OK,
                    headersOf(HttpHeaders.ContentType, "application/json"),
                )
                else -> respond("", HttpStatusCode.NotFound)
            }
        })

        // Pre-seed a client registered for port 44444, while the new loopback session binds port 49999.
        val store = InMemoryMcpSecretStore(
            mapOf(
                "srv-port" to McpServerSecrets(
                    oauthClientId = "stale-port-cid",
                    oauthTokenEndpoint = "https://auth.example.com/token",
                    oauthIssuer = "https://auth.example.com",
                    oauthRedirectUri = "http://127.0.0.1:44444/callback",
                ),
            ),
        )
        val server = McpServerConfig(
            id = "srv-port",
            name = "Port Change MCP",
            transport = McpTransportKind.StreamableHttp,
            url = "https://mcp.example.com/mcp",
        )
        var signedInMessage: String? = null

        setContent {
            MaterialTheme {
                McpOAuthFlowDialog(
                    server = server,
                    http = http,
                    secretStore = store,
                    sessionFactory = {
                        object : McpOAuthRedirectSession {
                            override val redirectUri = "http://127.0.0.1:49999/callback"
                            override val supportsLoopback = true
                            override suspend fun awaitCallback(timeoutMs: Long): OAuthCallbackResult {
                                val st = Url(openedUrl!!).parameters["state"]!!
                                return OAuthCallbackResult(code = "fresh-code", state = st)
                            }
                            override fun cancel() {}
                        }
                    },
                    openBrowser = { url ->
                        openedUrl = url
                        true
                    },
                    onSignedIn = { signedInMessage = it },
                    onDismiss = {},
                )
            }
        }

        waitUntil(timeoutMillis = 5_000) { signedInMessage != null }
        assertEquals(1, registeredRedirects.size, "different redirectUri port must trigger fresh DCR")
        assertTrue("http://127.0.0.1:49999/callback" in registeredRedirects.single())
        assertEquals("fresh-cid-1", store.get("srv-port").oauthClientId)
        assertEquals("http://127.0.0.1:49999/callback", store.get("srv-port").oauthRedirectUri)
    }
}
