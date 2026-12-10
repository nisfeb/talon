package io.nisfeb.talon.ai

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.serialization.Serializable
import okio.ByteString.Companion.encodeUtf8
import kotlin.concurrent.Volatile

/**
 * Per-server MCP credentials stored exclusively in the platform secure store
 * ([McpSecretStore]):
 *  - Android: Keystore-backed `EncryptedSharedPreferences`
 *  - iOS: Apple Keychain (`Security.SecItem*`)
 *  - Desktop: `0600` chmod-protected secrets file in the app data dir
 *
 * Never serialized into `%settings` sync payloads or plaintext `ui.json` /
 * `SharedPreferences` files.
 */
@Serializable
data class McpServerSecrets(
    val bearerToken: String = "",
    val oauthAccessToken: String = "",
    val oauthRefreshToken: String = "",
    val oauthClientId: String = "",
    val oauthClientSecret: String = "",
    val oauthTokenEndpoint: String = "",
    val oauthExpiresAtMs: Long = 0L,
    val oauthResource: String = "",
    val oauthIssuer: String = "",
    val oauthRedirectUri: String? = null,
    val headers: Map<String, String> = emptyMap(),
    val env: Map<String, String> = emptyMap(),
) {
    /** True when the server has an active OAuth access or refresh token. */
    val hasOAuth: Boolean
        get() = oauthAccessToken.isNotBlank() || oauthRefreshToken.isNotBlank()

    /** True when any secret field is populated. */
    val hasAnySecret: Boolean
        get() = bearerToken.isNotBlank() ||
            oauthAccessToken.isNotBlank() ||
            oauthRefreshToken.isNotBlank() ||
            oauthClientId.isNotBlank() ||
            oauthClientSecret.isNotBlank() ||
            oauthTokenEndpoint.isNotBlank() ||
            oauthExpiresAtMs > 0L ||
            oauthResource.isNotBlank() ||
            oauthIssuer.isNotBlank() ||
            !oauthRedirectUri.isNullOrBlank() ||
            headers.isNotEmpty() ||
            env.isNotEmpty()

    /**
     * Whether the stored OAuth access token is expired or within [leewayMs] of
     * expiring (defaults to 60s so calls refresh proactively before 401).
     */
    fun isOAuthExpired(nowMs: Long, leewayMs: Long = 60_000L): Boolean =
        oauthExpiresAtMs > 0L && nowMs + leewayMs >= oauthExpiresAtMs

    /** Clear all OAuth tokens and metadata while keeping static bearer, custom headers, and stdio env. */
    fun clearedOAuth(): McpServerSecrets = copy(
        oauthAccessToken = "",
        oauthRefreshToken = "",
        oauthClientId = "",
        oauthClientSecret = "",
        oauthTokenEndpoint = "",
        oauthExpiresAtMs = 0L,
        oauthResource = "",
        oauthIssuer = "",
        oauthRedirectUri = null,
    )

    /**
     * Clear active OAuth access/refresh tokens (e.g. on sign-out or `invalid_grant`)
     * while retaining DCR `oauthClientId`/`oauthIssuer`/`oauthTokenEndpoint` so
     * re-signing into the same server can reuse the registered client.
     */
    fun clearedOAuthTokens(): McpServerSecrets = copy(
        oauthAccessToken = "",
        oauthRefreshToken = "",
        oauthExpiresAtMs = 0L,
    )

    /**
     * Drop all auth credentials and custom secret headers bound to a server's URL
     * origin (all OAuth state, static bearer token, and all custom headers such as
     * `Authorization` or `X-API-Key`) when the server's URL origin changes.
     */
    fun clearedAuthTokens(): McpServerSecrets = clearedOAuth().copy(
        bearerToken = "",
        headers = emptyMap(),
    )

    /** Non-secret SHA-256 digest of stdio `env` for [McpHub] subprocess cache invalidation. */
    internal fun envDigest(extraEnv: Map<String, String> = emptyMap()): String {
        val merged = extraEnv + env
        if (merged.isEmpty()) return ""
        val canonical = merged.entries.sortedBy { it.key }.joinToString("\u0000") { "${it.key}=${it.value}" }
        return canonical.encodeUtf8().sha256().hex()
    }

    /** Non-secret SHA-256 digest of static headers for non-dynamic transports (e.g. ShipEyre). */
    internal fun headersDigest(resolved: Map<String, String>): String {
        if (resolved.isEmpty()) return ""
        val canonical = resolved.entries.sortedBy { it.key.lowercase() }
            .joinToString("\u0000") { "${it.key}=${it.value}" }
        return canonical.encodeUtf8().sha256().hex()
    }

    companion object {
        val Empty = McpServerSecrets()
    }
}

/** Platform-backed secure key-value store for MCP server credentials, keyed by [McpServerConfig.id]. */
interface McpSecretStore {
    fun get(serverId: String): McpServerSecrets

    /**
     * Persist [secrets] for [serverId]. Returns `true` only when the write was
     * durably saved to secure storage; returns `false` if storage failed or fell
     * back to ephemeral memory so callers never discard legacy plaintext credentials.
     */
    fun put(serverId: String, secrets: McpServerSecrets): Boolean

    fun remove(serverId: String)
    fun all(): Map<String, McpServerSecrets> = emptyMap()
    fun clear() {}
}

/** Thread-safe in-memory [McpSecretStore] for unit tests and non-durable secure-store fallbacks. */
class InMemoryMcpSecretStore(
    initial: Map<String, McpServerSecrets> = emptyMap(),
    val durable: Boolean = true,
) : McpSecretStore {
    private val lock = SynchronizedObject()
    private val map = LinkedHashMap(initial)

    override fun get(serverId: String): McpServerSecrets =
        synchronized(lock) { map[serverId] ?: McpServerSecrets.Empty }

    override fun put(serverId: String, secrets: McpServerSecrets): Boolean {
        synchronized(lock) {
            if (secrets.hasAnySecret) map[serverId] = secrets else map.remove(serverId)
        }
        return durable
    }

    override fun remove(serverId: String) {
        synchronized(lock) { map.remove(serverId) }
    }

    override fun all(): Map<String, McpServerSecrets> =
        synchronized(lock) { map.toMap() }

    override fun clear() {
        synchronized(lock) { map.clear() }
    }
}

/** Create the platform-native encrypted/secure [McpSecretStore]. */
expect fun createMcpSecretStore(): McpSecretStore

/** Process-wide default [McpSecretStore] holder (injectable for tests). */
object McpSecretStores {
    @Volatile
    private var instance: McpSecretStore? = null
    private val lock = SynchronizedObject()

    val default: McpSecretStore
        get() = instance ?: synchronized(lock) {
            instance ?: createMcpSecretStore().also { instance = it }
        }

    fun install(store: McpSecretStore) {
        synchronized(lock) { instance = store }
    }

    fun reset() {
        synchronized(lock) { instance = null }
    }
}

/**
 * Migrate any legacy plaintext `bearerToken`, `headers`, or stdio `env` found
 * inline on [McpServerConfig] entries into [secretStore], returning scrubbed
 * configs together with whether any migration occurred.
 *
 * Legacy plaintext fields are ONLY stripped when [McpSecretStore.put] reports
 * durable persistence (`true`), preventing credential loss when Keystore/Keychain
 * is unavailable.
 */
fun migrateLegacyMcpSecrets(
    configs: List<McpServerConfig>,
    secretStore: McpSecretStore,
): Pair<List<McpServerConfig>, Boolean> {
    var migrated = false
    val scrubbed = configs.map { cfg ->
        if (cfg.bearerToken.isNotBlank() || cfg.headers.isNotEmpty() || cfg.env.isNotEmpty()) {
            val existing = secretStore.get(cfg.id)
            val merged = existing.copy(
                bearerToken = existing.bearerToken.ifBlank { cfg.bearerToken.trim() },
                headers = cfg.headers + existing.headers,
                env = cfg.env + existing.env,
            )
            val stored = if (merged.hasAnySecret) secretStore.put(cfg.id, merged) else true
            if (stored) {
                migrated = true
                cfg.strippedForSync()
            } else {
                cfg
            }
        } else {
            cfg
        }
    }
    return scrubbed to migrated
}
