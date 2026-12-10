package io.nisfeb.talon.ai

import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.Parameters
import io.ktor.http.URLBuilder
import io.ktor.http.Url
import io.ktor.http.contentType
import io.ktor.http.formUrlEncode
import io.ktor.http.isSuccess
import io.nisfeb.talon.util.Log
import io.nisfeb.talon.util.ioDispatcher
import io.nisfeb.talon.util.nowMs
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okio.ByteString.Companion.encodeUtf8
import okio.ByteString.Companion.toByteString

/** RFC 9728 OAuth 2.0 Protected Resource Metadata (`/.well-known/oauth-protected-resource`). */
@Serializable
data class OAuthProtectedResourceMetadata(
    val resource: String? = null,
    val authorizationServers: List<String> = emptyList(),
    val scopesSupported: List<String> = emptyList(),
)

/** RFC 8414 OAuth 2.0 Authorization Server Metadata (`/.well-known/oauth-authorization-server`). */
@Serializable
data class OAuthAuthorizationServerMetadata(
    val issuer: String = "",
    val authorizationEndpoint: String,
    val tokenEndpoint: String,
    val registrationEndpoint: String? = null,
    val codeChallengeMethodsSupported: List<String> = emptyList(),
    val scopesSupported: List<String> = emptyList(),
)

/** Combined MCP OAuth 2.1 discovery result. */
data class OAuthDiscoveryResult(
    val resourceMetadata: OAuthProtectedResourceMetadata? = null,
    val authServer: OAuthAuthorizationServerMetadata,
)

/** Result of RFC 7591 Dynamic Client Registration. */
data class OAuthDynamicClientRegistration(
    val clientId: String,
    val clientSecret: String? = null,
)

/** RFC 7636 PKCE S256 verifier + challenge pair. */
data class PkceChallenge(
    val codeVerifier: String,
    val codeChallenge: String,
    val method: String = "S256",
)

/** OAuth 2.1 token endpoint response. */
data class OAuthTokenResponse(
    val accessToken: String,
    val tokenType: String = "Bearer",
    val expiresInSeconds: Long? = null,
    val refreshToken: String? = null,
    val scope: String? = null,
)

/** Parsed query parameters from an OAuth redirect callback URL. */
data class OAuthCallbackResult(
    val code: String? = null,
    val state: String? = null,
    val error: String? = null,
    val errorDescription: String? = null,
)

/**
 * Spec-compliant MCP OAuth 2.1 + PKCE S256 + RFC 9728/8414 discovery +
 * RFC 7591 Dynamic Client Registration + proactive token refresh.
 */
object McpOAuth {
    private const val TAG = "McpOAuth"
    private const val REFRESH_LEEWAY_MS = 60_000L

    private val mutexMapLock = SynchronizedObject()
    private val refreshLocks = HashMap<String, Mutex>()

    private fun refreshMutex(serverId: String): Mutex =
        synchronized(mutexMapLock) { refreshLocks.getOrPut(serverId) { Mutex() } }

    /**
     * Pure KMP RFC 7636 PKCE S256 challenge: `BASE64URL-NOPAD(SHA256(ASCII(verifier)))`.
     */
    fun computePkceChallenge(codeVerifier: String): String =
        codeVerifier.encodeUtf8().sha256().base64Url().trimEnd('=')

    /** Generate a 256-bit cryptographically random PKCE S256 verifier + challenge pair. */
    fun generatePkceChallenge(): PkceChallenge {
        val verifier = secureRandomBytes(32).toByteString().base64Url().trimEnd('=')
        return PkceChallenge(
            codeVerifier = verifier,
            codeChallenge = computePkceChallenge(verifier),
            method = "S256",
        )
    }

    /** Generate a 192-bit cryptographically random OAuth CSRF `state` token. */
    fun generateState(): String =
        secureRandomBytes(24).toByteString().base64Url().trimEnd('=')

    /**
     * Discover MCP OAuth 2.1 metadata for [serverUrl]:
     *  1. Probe RFC 9728 `/.well-known/oauth-protected-resource` (path-scoped first, then root).
     *  2. Follow advertised `authorization_servers` (falling back to the MCP server's origin).
     *  3. Probe RFC 8414 `/.well-known/oauth-authorization-server` (with OpenID Connect
     *     `/.well-known/openid-configuration` fallback).
     */
    suspend fun discoverOAuthMetadata(
        http: HttpClient,
        serverUrl: String,
    ): OAuthDiscoveryResult = withContext(ioDispatcher) {
        val trimmed = serverUrl.trim()
        val parsed = Url(trimmed)
        val serverOrigin = originOf(parsed)
        val serverPath = parsed.encodedPath.trimEnd('/')

        val prmCandidates = buildList {
            if (serverPath.isNotEmpty() && serverPath != "/") {
                add("$serverOrigin/.well-known/oauth-protected-resource$serverPath")
            }
            add("$serverOrigin/.well-known/oauth-protected-resource")
        }

        var resourceMeta: OAuthProtectedResourceMetadata? = null
        for (url in prmCandidates) {
            val obj = fetchJsonObjectOrNull(http, url) ?: continue
            val parsedMeta = parseProtectedResourceMetadata(obj)
            if (parsedMeta != null) {
                resourceMeta = parsedMeta
                break
            }
        }

        val issuerCandidates = buildList {
            resourceMeta?.authorizationServers.orEmpty()
                .map { it.trim().trimEnd('/') }
                .filter { it.isNotEmpty() }
                .forEach { if (it !in this) add(it) }
            if (serverOrigin !in this) add(serverOrigin)
        }

        for (issuer in issuerCandidates) {
            val issuerUrl = runCatching { Url(issuer) }.getOrNull() ?: continue
            val issuerOrigin = originOf(issuerUrl)
            val issuerPath = issuerUrl.encodedPath.trimEnd('/')
            val asCandidates = buildList {
                if (issuerPath.isNotEmpty() && issuerPath != "/") {
                    add("$issuerOrigin/.well-known/oauth-authorization-server$issuerPath")
                }
                add("$issuerOrigin/.well-known/oauth-authorization-server")
                if (issuerPath.isNotEmpty() && issuerPath != "/") {
                    add("$issuerOrigin/.well-known/openid-configuration$issuerPath")
                }
                add("$issuerOrigin/.well-known/openid-configuration")
            }.distinct()

            for (url in asCandidates) {
                val obj = fetchJsonObjectOrNull(http, url) ?: continue
                val meta = parseAuthServerMetadata(obj) ?: continue
                validateEndpointUrl("authorization_endpoint", meta.authorizationEndpoint)
                validateEndpointUrl("token_endpoint", meta.tokenEndpoint)
                return@withContext OAuthDiscoveryResult(
                    resourceMetadata = resourceMeta,
                    authServer = meta,
                )
            }
        }

        error("OAuth metadata not found for $trimmed")
    }

    /**
     * RFC 7591 Dynamic Client Registration for a public PKCE client (`token_endpoint_auth_method: "none"`).
     */
    suspend fun registerDynamicClient(
        http: HttpClient,
        registrationEndpoint: String,
        redirectUri: String,
        clientName: String = "Talon",
    ): OAuthDynamicClientRegistration = withContext(ioDispatcher) {
        validateEndpointUrl("registration_endpoint", registrationEndpoint)
        val payload = buildJsonObject {
            put("client_name", clientName)
            put("redirect_uris", buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive(redirectUri)) })
            put(
                "grant_types",
                buildJsonArray {
                    add(kotlinx.serialization.json.JsonPrimitive("authorization_code"))
                    add(kotlinx.serialization.json.JsonPrimitive("refresh_token"))
                },
            )
            put("response_types", buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive("code")) })
            put("token_endpoint_auth_method", "none")
        }
        val resp = http.post(registrationEndpoint) {
            header("Accept", "application/json")
            contentType(ContentType.Application.Json)
            setBody(payload.toString())
            timeout { requestTimeoutMillis = 20_000 }
        }
        val body = resp.bodyAsText()
        if (!resp.status.isSuccess()) {
            error("Dynamic client registration failed (HTTP ${resp.status.value}): ${body.trim().take(200)}")
        }
        val obj = runCatching { Json.parseToJsonElement(body).jsonObject }.getOrNull()
            ?: error("Dynamic client registration returned invalid JSON")
        val clientId = obj["client_id"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: error("Dynamic client registration response missing client_id")
        val clientSecret = obj["client_secret"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        OAuthDynamicClientRegistration(clientId = clientId, clientSecret = clientSecret)
    }

    /** Build the OAuth 2.1 + PKCE authorization URL to launch in the user's browser. */
    fun buildAuthorizeUrl(
        authorizationEndpoint: String,
        clientId: String,
        redirectUri: String,
        pkce: PkceChallenge,
        state: String,
        scope: String? = null,
        resource: String? = null,
    ): String {
        val builder = URLBuilder(authorizationEndpoint)
        builder.parameters.append("response_type", "code")
        builder.parameters.append("client_id", clientId)
        builder.parameters.append("redirect_uri", redirectUri)
        builder.parameters.append("code_challenge", pkce.codeChallenge)
        builder.parameters.append("code_challenge_method", pkce.method)
        builder.parameters.append("state", state)
        if (!scope.isNullOrBlank()) builder.parameters.append("scope", scope.trim())
        if (!resource.isNullOrBlank()) builder.parameters.append("resource", resource.trim())
        return builder.buildString()
    }

    /** Parse `code`, `state`, `error`, and `error_description` from an OAuth redirect URI or path. */
    fun parseCallbackUrl(callbackUrl: String): OAuthCallbackResult {
        val trimmed = callbackUrl.trim()
        val normalized = when {
            trimmed.startsWith("/") -> "http://127.0.0.1$trimmed"
            trimmed.startsWith("?") -> "http://127.0.0.1/callback$trimmed"
            else -> trimmed
        }
        val parsed = Url(normalized)
        val params = parsed.parameters
        return OAuthCallbackResult(
            code = params["code"]?.takeIf { it.isNotBlank() },
            state = params["state"]?.takeIf { it.isNotBlank() },
            error = params["error"]?.takeIf { it.isNotBlank() },
            errorDescription = params["error_description"]?.takeIf { it.isNotBlank() },
        )
    }

    /** Exchange an authorization code + PKCE `code_verifier` for access/refresh tokens. */
    suspend fun exchangeCodeForTokens(
        http: HttpClient,
        tokenEndpoint: String,
        code: String,
        redirectUri: String,
        clientId: String,
        codeVerifier: String,
        clientSecret: String? = null,
        resource: String? = null,
    ): OAuthTokenResponse = withContext(ioDispatcher) {
        validateEndpointUrl("token_endpoint", tokenEndpoint)
        val form = Parameters.build {
            append("grant_type", "authorization_code")
            append("code", code)
            append("redirect_uri", redirectUri)
            append("client_id", clientId)
            append("code_verifier", codeVerifier)
            if (!clientSecret.isNullOrBlank()) append("client_secret", clientSecret)
            if (!resource.isNullOrBlank()) append("resource", resource)
        }.formUrlEncode()
        postTokenRequest(http, tokenEndpoint, form)
    }

    /** Refresh an expired or near-expiry OAuth access token using a stored `refresh_token`. */
    suspend fun refreshAccessToken(
        http: HttpClient,
        tokenEndpoint: String,
        refreshToken: String,
        clientId: String,
        clientSecret: String? = null,
        resource: String? = null,
    ): OAuthTokenResponse = withContext(ioDispatcher) {
        validateEndpointUrl("token_endpoint", tokenEndpoint)
        val form = Parameters.build {
            append("grant_type", "refresh_token")
            append("refresh_token", refreshToken)
            if (clientId.isNotBlank()) append("client_id", clientId)
            if (!clientSecret.isNullOrBlank()) append("client_secret", clientSecret)
            if (!resource.isNullOrBlank()) append("resource", resource)
        }.formUrlEncode()
        postTokenRequest(http, tokenEndpoint, form)
    }

    /**
     * Check whether [config]'s OAuth access token in [secretStore] is expired or
     * near-expiry, and if a refresh token is available, proactively refresh and
     * persist the new tokens before returning the latest [McpServerSecrets].
     */
    suspend fun refreshIfNeeded(
        http: HttpClient,
        config: McpServerConfig,
        secretStore: McpSecretStore,
        nowMsProvider: () -> Long = ::nowMs,
    ): McpServerSecrets {
        val current = secretStore.get(config.id)
        if (current.oauthRefreshToken.isBlank()) return current
        val now = nowMsProvider()
        val needsRefresh = current.oauthAccessToken.isBlank() || current.isOAuthExpired(now, REFRESH_LEEWAY_MS)
        if (!needsRefresh) return current

        return refreshMutex(config.id).withLock {
            val rechecked = secretStore.get(config.id)
            if (rechecked.oauthRefreshToken.isBlank()) return@withLock rechecked
            val lockedNow = nowMsProvider()
            val stillNeeds = rechecked.oauthAccessToken.isBlank() ||
                rechecked.isOAuthExpired(lockedNow, REFRESH_LEEWAY_MS)
            if (!stillNeeds) return@withLock rechecked

            try {
                val tokenEndpoint = rechecked.oauthTokenEndpoint.ifBlank {
                    if (config.url.isBlank()) return@withLock rechecked
                    discoverOAuthMetadata(http, config.url).authServer.tokenEndpoint
                }
                val refreshed = refreshAccessToken(
                    http = http,
                    tokenEndpoint = tokenEndpoint,
                    refreshToken = rechecked.oauthRefreshToken,
                    clientId = rechecked.oauthClientId,
                    clientSecret = rechecked.oauthClientSecret.ifBlank { null },
                    resource = config.url.takeIf { it.isNotBlank() },
                )
                val expiresAt = refreshed.expiresInSeconds
                    ?.takeIf { it > 0L }
                    ?.let { lockedNow + it * 1_000L }
                    ?: 0L
                val updated = rechecked.copy(
                    oauthAccessToken = refreshed.accessToken,
                    oauthRefreshToken = refreshed.refreshToken?.takeIf { it.isNotBlank() }
                        ?: rechecked.oauthRefreshToken,
                    oauthTokenEndpoint = tokenEndpoint,
                    oauthExpiresAtMs = expiresAt,
                )
                secretStore.put(config.id, updated)
                updated
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.w(TAG, "OAuth token refresh failed for MCP server '${config.name}'", e)
                rechecked
            }
        }
    }

    /** Convert an [OAuthTokenResponse] into updated [McpServerSecrets] preserving existing static secrets. */
    fun applyTokenResponse(
        existing: McpServerSecrets,
        response: OAuthTokenResponse,
        clientId: String,
        clientSecret: String?,
        tokenEndpoint: String,
        nowMs: Long = nowMs(),
    ): McpServerSecrets = existing.copy(
        oauthAccessToken = response.accessToken,
        oauthRefreshToken = response.refreshToken?.takeIf { it.isNotBlank() } ?: existing.oauthRefreshToken,
        oauthClientId = clientId,
        oauthClientSecret = clientSecret.orEmpty(),
        oauthTokenEndpoint = tokenEndpoint,
        oauthExpiresAtMs = response.expiresInSeconds
            ?.takeIf { it > 0L }
            ?.let { nowMs + it * 1_000L }
            ?: 0L,
    )

    private suspend fun postTokenRequest(
        http: HttpClient,
        tokenEndpoint: String,
        formBody: String,
    ): OAuthTokenResponse {
        val resp = http.post(tokenEndpoint) {
            header("Accept", "application/json")
            contentType(ContentType.Application.FormUrlEncoded)
            setBody(formBody)
            timeout { requestTimeoutMillis = 20_000 }
        }
        val body = resp.bodyAsText()
        val obj = runCatching { Json.parseToJsonElement(body).jsonObject }.getOrNull()
        if (!resp.status.isSuccess()) {
            val err = obj?.get("error")?.jsonPrimitive?.contentOrNull
            val desc = obj?.get("error_description")?.jsonPrimitive?.contentOrNull
            val detail = listOfNotNull(err, desc).joinToString(": ").ifBlank { body.trim().take(200) }
            error("OAuth token request failed (HTTP ${resp.status.value}): $detail")
        }
        if (obj == null) error("OAuth token endpoint returned invalid JSON")
        val accessToken = obj["access_token"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: error("OAuth token response missing access_token")
        return OAuthTokenResponse(
            accessToken = accessToken,
            tokenType = obj["token_type"]?.jsonPrimitive?.contentOrNull ?: "Bearer",
            expiresInSeconds = obj["expires_in"]?.jsonPrimitive?.longOrNull,
            refreshToken = obj["refresh_token"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() },
            scope = obj["scope"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() },
        )
    }

    private suspend fun fetchJsonObjectOrNull(http: HttpClient, url: String): JsonObject? {
        val resp = runCatching {
            http.get(url) {
                header("Accept", "application/json")
                timeout { requestTimeoutMillis = 15_000 }
            }
        }.getOrNull() ?: return null
        if (!resp.status.isSuccess()) return null
        val body = runCatching { resp.bodyAsText() }.getOrNull() ?: return null
        return runCatching { Json.parseToJsonElement(body).jsonObject }.getOrNull()
    }

    private fun parseProtectedResourceMetadata(obj: JsonObject): OAuthProtectedResourceMetadata? {
        val resource = obj["resource"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        val authServers = (obj["authorization_servers"] as? JsonArray).orEmpty()
            .mapNotNull { it.jsonPrimitive.contentOrNull?.takeIf { s -> s.isNotBlank() } }
        val scopes = (obj["scopes_supported"] as? JsonArray).orEmpty()
            .mapNotNull { it.jsonPrimitive.contentOrNull?.takeIf { s -> s.isNotBlank() } }
        if (resource == null && authServers.isEmpty()) return null
        return OAuthProtectedResourceMetadata(
            resource = resource,
            authorizationServers = authServers,
            scopesSupported = scopes,
        )
    }

    private fun parseAuthServerMetadata(obj: JsonObject): OAuthAuthorizationServerMetadata? {
        val authEndpoint = obj["authorization_endpoint"]?.jsonPrimitive?.contentOrNull
            ?.takeIf { it.isNotBlank() } ?: return null
        val tokenEndpoint = obj["token_endpoint"]?.jsonPrimitive?.contentOrNull
            ?.takeIf { it.isNotBlank() } ?: return null
        val issuer = obj["issuer"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val regEndpoint = obj["registration_endpoint"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        val methods = (obj["code_challenge_methods_supported"] as? JsonArray).orEmpty()
            .mapNotNull { it.jsonPrimitive.contentOrNull?.takeIf { s -> s.isNotBlank() } }
        val scopes = (obj["scopes_supported"] as? JsonArray).orEmpty()
            .mapNotNull { it.jsonPrimitive.contentOrNull?.takeIf { s -> s.isNotBlank() } }
        return OAuthAuthorizationServerMetadata(
            issuer = issuer,
            authorizationEndpoint = authEndpoint,
            tokenEndpoint = tokenEndpoint,
            registrationEndpoint = regEndpoint,
            codeChallengeMethodsSupported = methods,
            scopesSupported = scopes,
        )
    }

    private fun originOf(url: Url): String {
        val port = if (url.specifiedPort != 0 && url.specifiedPort != url.protocol.defaultPort) {
            ":${url.specifiedPort}"
        } else {
            ""
        }
        return "${url.protocol.name}://${url.host}$port"
    }

    private fun validateEndpointUrl(label: String, raw: String) {
        val parsed = Url(raw)
        val ok = parsed.protocol.name == "https" ||
            (parsed.protocol.name == "http" && McpClient.isLoopbackHost(parsed.host))
        require(ok) { "OAuth $label must use https:// (or http:// on loopback): $raw" }
    }
}
