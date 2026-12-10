package io.nisfeb.talon.ai

import io.nisfeb.talon.util.AppDirs
import io.nisfeb.talon.util.Log
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions

/**
 * Desktop [McpSecretStore]: stores MCP server credentials in a dedicated
 * `0600` (`rw-------`) chmod-protected JSON file in [AppDirs.userData],
 * separate from plaintext `ui.json` (matching [io.nisfeb.talon.urbit.DesktopSessionStore]).
 */
class DesktopMcpSecretStore(
    private val file: File = File(AppDirs.userData, "mcp_secrets.json"),
) : McpSecretStore {

    private val lock = Any()

    init {
        if (file.exists()) {
            enforceOwnerOnlyPermissions(file)
        }
    }

    override fun get(serverId: String): McpServerSecrets = synchronized(lock) {
        load()[serverId] ?: McpServerSecrets.Empty
    }

    override fun put(serverId: String, secrets: McpServerSecrets): Boolean = synchronized(lock) {
        val current = load().toMutableMap()
        if (secrets.hasAnySecret) current[serverId] = secrets else current.remove(serverId)
        persist(current)
    }

    override fun remove(serverId: String) = synchronized(lock) {
        val current = load().toMutableMap()
        if (current.remove(serverId) != null) persist(current)
    }

    override fun all(): Map<String, McpServerSecrets> = synchronized(lock) {
        load()
    }

    override fun clear() {
        synchronized(lock) { persist(emptyMap()) }
    }

    private fun load(): Map<String, McpServerSecrets> {
        if (!file.exists()) return emptyMap()
        return runCatching { JSON.decodeFromString<Map<String, McpServerSecrets>>(file.readText()) }
            .onFailure { Log.w(TAG, "mcp_secrets.json unreadable; treating as empty", it) }
            .getOrDefault(emptyMap())
    }

    private fun persist(map: Map<String, McpServerSecrets>): Boolean {
        var tmpPath: java.nio.file.Path? = null
        return try {
            val targetPath = file.toPath().toAbsolutePath()
            val dir = targetPath.parent
            if (dir != null) Files.createDirectories(dir)
            // Create temp file atomically with 0600 permissions from birth on POSIX filesystems
            // so secrets are never written to a world/group-readable file.
            tmpPath = runCatching {
                Files.createTempFile(
                    dir,
                    ".${file.name}.",
                    ".tmp",
                    PosixFilePermissions.asFileAttribute(OWNER_READ_WRITE),
                )
            }.getOrElse {
                // Non-POSIX filesystem (e.g. Windows): fall back to default creation attributes.
                Files.createTempFile(dir, ".${file.name}.", ".tmp")
            }
            Files.writeString(tmpPath, JSON.encodeToString(map), Charsets.UTF_8)
            enforceOwnerOnlyPermissions(tmpPath.toFile())
            runCatching {
                Files.move(
                    tmpPath,
                    targetPath,
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
            }.getOrElse {
                Files.move(tmpPath, targetPath, StandardCopyOption.REPLACE_EXISTING)
            }
            tmpPath = null
            enforceOwnerOnlyPermissions(file)
            true
        } catch (e: Throwable) {
            Log.w(TAG, "Failed to persist mcp_secrets.json", e)
            tmpPath?.let { runCatching { Files.deleteIfExists(it) } }
            false
        }
    }

    private fun enforceOwnerOnlyPermissions(target: File) {
        // POSIX 0600 on macOS/Linux; silently skipped on Windows where POSIX modes don't apply.
        runCatching {
            Files.setPosixFilePermissions(target.toPath(), OWNER_READ_WRITE)
        }
    }

    private companion object {
        private const val TAG = "DesktopMcpSecretStore"
        private val OWNER_READ_WRITE = PosixFilePermissions.fromString("rw-------")
        private val JSON = Json { ignoreUnknownKeys = true; encodeDefaults = false }
    }
}

actual fun createMcpSecretStore(): McpSecretStore = DesktopMcpSecretStore()
