package io.nisfeb.talon.ai

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.serialization.Serializable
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
    val headers: Map<String, String> = emptyMap(),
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
            headers.isNotEmpty()

    /**
     * Whether the stored OAuth access token is expired or within [leewayMs] of
     * expiring (defaults to 60s so calls refresh proactively before 401).
     */
    fun isOAuthExpired(nowMs: Long, leewayMs: Long = 60_000L): Boolean =
        oauthExpiresAtMs > 0L && nowMs + leewayMs >= oauthExpiresAtMs

    /** Clear all OAuth tokens/metadata while keeping any static bearer token or custom headers. */
    fun clearedOAuth(): McpServerSecrets = copy(
        oauthAccessToken = "",
        oauthRefreshToken = "",
        oauthClientId = "",
        oauthClientSecret = "",
        oauthTokenEndpoint = "",
        oauthExpiresAtMs = 0L,
    )

    /** Stable fingerprint for [McpHub] cache invalidation when credentials rotate. */
    internal fun fingerprint(): String = listOf(
        bearerToken,
        oauthAccessToken,
        oauthRefreshToken,
        oauthClientId,
        oauthClientSecret,
        oauthTokenEndpoint,
        oauthExpiresAtMs.toString(),
        headers.entries.sortedBy { it.key }.joinToString(",") { "${it.key}=${it.value}" },
    ).joinToString("|")

    companion object {
        val Empty = McpServerSecrets()
    }
}

/** Platform-backed secure key-value store for MCP server credentials, keyed by [McpServerConfig.id]. */
interface McpSecretStore {
    fun get(serverId: String): McpServerSecrets
    fun put(serverId: String, secrets: McpServerSecrets)
    fun remove(serverId: String)
    fun all(): Map<String, McpServerSecrets> = emptyMap()
    fun clear() {}
}

/** Thread-safe in-memory [McpSecretStore] for unit tests and secure-store fallbacks. */
class InMemoryMcpSecretStore(
    initial: Map<String, McpServerSecrets> = emptyMap(),
) : McpSecretStore {
    private val lock = SynchronizedObject()
    private val map = LinkedHashMap(initial)

    override fun get(serverId: String): McpServerSecrets =
        synchronized(lock) { map[serverId] ?: McpServerSecrets.Empty }

    override fun put(serverId: String, secrets: McpServerSecrets) {
        synchronized(lock) {
            if (secrets.hasAnySecret) map[serverId] = secrets else map.remove(serverId)
        }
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
 * Migrate any legacy plaintext `bearerToken` or `headers` found inline on
 * [McpServerConfig] entries into [secretStore], returning scrubbed configs
 * together with whether any migration occurred.
 */
fun migrateLegacyMcpSecrets(
    configs: List<McpServerConfig>,
    secretStore: McpSecretStore,
): Pair<List<McpServerConfig>, Boolean> {
    var migrated = false
    val scrubbed = configs.map { cfg ->
        if (cfg.bearerToken.isNotBlank() || cfg.headers.isNotEmpty()) {
            migrated = true
            val existing = secretStore.get(cfg.id)
            val merged = existing.copy(
                bearerToken = existing.bearerToken.ifBlank { cfg.bearerToken.trim() },
                headers = cfg.headers + existing.headers,
            )
            if (merged.hasAnySecret) secretStore.put(cfg.id, merged)
            cfg.strippedForSync()
        } else {
            cfg
        }
    }
    return scrubbed to migrated
}
