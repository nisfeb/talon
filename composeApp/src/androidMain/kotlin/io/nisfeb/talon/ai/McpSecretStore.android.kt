package io.nisfeb.talon.ai

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import io.nisfeb.talon.talonAppContext
import io.nisfeb.talon.util.Log
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Android [McpSecretStore] backed by [EncryptedSharedPreferences] with a
 * Keystore-protected AES-256-GCM master key (matching [AndroidAiSettings]).
 * Never falls back to plaintext SharedPreferences.
 */
class AndroidMcpSecretStore(context: Context) : McpSecretStore {
    private val prefs: SharedPreferences = openStore(context.applicationContext)

    override fun get(serverId: String): McpServerSecrets {
        val raw = prefs.getString(keyFor(serverId), null) ?: return McpServerSecrets.Empty
        return runCatching { JSON.decodeFromString<McpServerSecrets>(raw) }
            .getOrDefault(McpServerSecrets.Empty)
    }

    override fun put(serverId: String, secrets: McpServerSecrets) {
        if (!secrets.hasAnySecret) {
            remove(serverId)
            return
        }
        val encoded = runCatching { JSON.encodeToString(secrets) }.getOrNull() ?: return
        prefs.edit().putString(keyFor(serverId), encoded).apply()
    }

    override fun remove(serverId: String) {
        prefs.edit().remove(keyFor(serverId)).apply()
    }

    override fun all(): Map<String, McpServerSecrets> = buildMap {
        for ((k, v) in prefs.all) {
            if (!k.startsWith(KEY_PREFIX)) continue
            val raw = v as? String ?: continue
            val parsed = runCatching { JSON.decodeFromString<McpServerSecrets>(raw) }.getOrNull() ?: continue
            if (parsed.hasAnySecret) put(k.removePrefix(KEY_PREFIX), parsed)
        }
    }

    override fun clear() {
        prefs.edit().clear().apply()
    }

    companion object {
        private const val TAG = "AndroidMcpSecretStore"
        private const val STORE = "talon_mcp_secrets"
        private const val KEY_PREFIX = "srv_"
        private val JSON = Json { ignoreUnknownKeys = true; encodeDefaults = false }

        private fun keyFor(serverId: String): String = "$KEY_PREFIX$serverId"

        private fun encrypted(context: Context): SharedPreferences {
            val key = MasterKey.Builder(context)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            return EncryptedSharedPreferences.create(
                context,
                STORE,
                key,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
            )
        }

        internal fun openStore(context: Context): SharedPreferences =
            runCatching { encrypted(context) }.getOrElse { first ->
                Log.w(TAG, "MCP secret store would not open; recreating", first)
                runCatching { context.deleteSharedPreferences(STORE) }
                runCatching { encrypted(context) }.getOrElse { second ->
                    Log.e(TAG, "MCP secret store unusable on this device; keeping secrets in memory", second)
                    MemoryPrefs()
                }
            }
    }
}

actual fun createMcpSecretStore(): McpSecretStore =
    talonAppContext?.let { AndroidMcpSecretStore(it) } ?: InMemoryMcpSecretStore()
