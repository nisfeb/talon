package io.nisfeb.talon.urbit

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.nisfeb.talon.ai.DesktopLoopbackOAuthSession
import io.nisfeb.talon.ai.DesktopMcpSecretStore
import io.nisfeb.talon.ai.McpServerConfig
import io.nisfeb.talon.ai.McpServerSecrets
import io.nisfeb.talon.ai.McpTransportKind
import io.nisfeb.talon.data.AppDatabase
import io.nisfeb.talon.ui.InMemoryUiSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SettingsSyncMcpTest {
    private val db: AppDatabase = createTempDirectory(prefix = "talon-mcpsync-").toFile().let { dir ->
        Room.databaseBuilder<AppDatabase>(File(dir, "t.db").absolutePath)
            .setDriver(BundledSQLiteDriver()).fallbackToDestructiveMigration(dropAllTables = true).build()
    }
    private val ship = FakeShip("~zod")
    private val sync = SettingsSyncImpl(db = db, aiSettings = FakeAiSettings()).apply { attach(ship.channel) }
    private val ui = InMemoryUiSettings()
    private val watchers = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @AfterTest
    fun close() {
        runBlocking { watchers.coroutineContext.job.cancelAndJoin() }
        closeAfter(db)
    }

    private fun live(body: suspend CoroutineScope.() -> Unit) = runBlocking<Unit> {
        val events = ship.channel.events().launchIn(this)
        try { body() } finally { events.cancel() }
    }

    private suspend fun arrives(entry: String, value: String) = sync.applySettingsEvent(
        Json.parseToJsonElement(
            """{"settings-event":{"put-entry":{"desk":"talon","bucket-key":"ui-prefs","entry-key":"$entry","value":${JsonPrimitive(value)}}}}""",
        ).jsonObject,
    )

    private fun pushed(entry: String) =
        ship.pokesTo("settings").map { it.json.toString() }.filter { "\"entry-key\":\"$entry\"" in it }

    private suspend fun settled(what: suspend () -> Boolean) = withTimeout(5_000) { while (!what()) delay(20) }

    private suspend fun watching() {
        sync.attachUiSettings(ui, watchers)
        settled {
            ui.setHideComposerButtons(!ui.hideComposerButtons.value)
            delay(100)
            pushed("hide-composer-buttons").isNotEmpty()
        }
    }

    @Test
    fun `pushing mcpServers strips secrets and excludes Desktop stdio servers`() = live {
        watching()
        ui.setMcpServers(
            listOf(
                McpServerConfig(
                    id = "http-1",
                    name = "Linear",
                    transport = McpTransportKind.StreamableHttp,
                    url = "https://mcp.linear.app/mcp",
                    bearerToken = "top-secret-bearer-token",
                    headers = mapOf("X-Api-Key" to "top-secret-header"),
                ),
                McpServerConfig(
                    id = "stdio-local",
                    name = "Local Tools",
                    transport = McpTransportKind.Stdio,
                    command = "/usr/local/bin/my-mcp",
                    args = listOf("--secret-flag"),
                    env = mapOf("LOCAL_SECRET" to "never-leave-desktop"),
                ),
            ),
        )
        settled { pushed("mcp-servers").isNotEmpty() }
        val wire = pushed("mcp-servers").single()
        assertTrue("mcp.linear.app" in wire, "remote HTTP server must sync: $wire")
        assertFalse("top-secret-bearer-token" in wire, "bearer token must NEVER enter %settings: $wire")
        assertFalse("top-secret-header" in wire, "secret header must NEVER enter %settings: $wire")
        assertFalse("stdio-local" in wire, "stdio server must NOT enter %settings: $wire")
        assertFalse("never-leave-desktop" in wire, "stdio env must NEVER enter %settings: $wire")
    }

    @Test
    fun `remote mcp-servers merge preserves local Desktop stdio servers and does not echo back`() = live {
        val localStdio = McpServerConfig(
            id = "stdio-1",
            name = "Local FS",
            transport = McpTransportKind.Stdio,
            command = "npx",
            args = listOf("-y", "server-fs"),
        )
        ui.setMcpServers(listOf(localStdio))
        watching()

        arrives(
            "mcp-servers",
            """{"servers":[{"id":"http-remote","name":"GitHub","transport":"StreamableHttp","url":"https://api.githubcopilot.com/mcp/","bearerToken":"should-be-scrubbed"}]}""",
        )
        settled { ui.mcpServers.value.any { it.id == "http-remote" } }

        val current = ui.mcpServers.value
        assertEquals(listOf("http-remote", "stdio-1"), current.map { it.id })
        assertEquals("", current.first { it.id == "http-remote" }.bearerToken)
        assertEquals(localStdio, current.first { it.id == "stdio-1" })

        delay(300)
        assertTrue(pushed("mcp-servers").isEmpty(), "applying remote mcp-servers must not echo back: ${pushed("mcp-servers")}")
    }

    @Test
    fun `bootstrap seeds local non-stdio mcpServers when ship ui-prefs lacks mcp-servers`() = live {
        ui.setMcpServers(
            listOf(
                McpServerConfig(
                    id = "http-seed",
                    name = "Seeded",
                    transport = McpTransportKind.StreamableHttp,
                    url = "https://mcp.seeded.example/mcp",
                    bearerToken = "do-not-sync",
                ),
            ),
        )
        sync.attachUiSettings(ui, watchers)
        ship.scries["settings/desk/talon"] =
            """{"desk":{"ui-prefs":{"power-features":${JsonPrimitive("""{"enabled":true}""")}}}}"""
        sync.bootstrap()
        settled { pushed("mcp-servers").any { "http-seed" in it } }
        assertFalse("do-not-sync" in pushed("mcp-servers").last())
    }

    @Test
    fun `DesktopMcpSecretStore writes 0600 permissions and round-trips OAuth and bearer secrets`() {
        val dir = createTempDirectory(prefix = "talon-mcp-secrets-").toFile()
        val file = File(dir, "mcp_secrets.json")
        val store = DesktopMcpSecretStore(file)

        val secrets = McpServerSecrets(
            bearerToken = "b-123",
            oauthAccessToken = "oa-456",
            oauthRefreshToken = "or-789",
            oauthClientId = "cid-1",
            oauthTokenEndpoint = "https://auth.example/token",
            oauthExpiresAtMs = 9_999_999L,
            headers = mapOf("X-Custom" to "val"),
        )
        store.put("srv-1", secrets)

        assertTrue(file.exists())
        val perms = runCatching { Files.getPosixFilePermissions(file.toPath()) }.getOrNull()
        if (perms != null) {
            assertEquals(PosixFilePermissions.fromString("rw-------"), perms)
        }

        // Re-open fresh store instance from disk.
        val reloaded = DesktopMcpSecretStore(file)
        assertEquals(secrets, reloaded.get("srv-1"))

        reloaded.remove("srv-1")
        assertEquals(McpServerSecrets.Empty, reloaded.get("srv-1"))
    }

    @Test
    fun `DesktopLoopbackOAuthSession captures redirect callback on ephemeral 127_0_0_1 port`() = runBlocking {
        val session = DesktopLoopbackOAuthSession()
        assertTrue(session.redirectUri.startsWith("http://127.0.0.1:"))
        assertTrue(session.redirectUri.endsWith("/callback"))

        val awaiting = async(Dispatchers.IO) { session.awaitCallback(timeoutMs = 5_000L) }
        val (status, body) = kotlinx.coroutines.withContext(Dispatchers.IO) {
            val conn = (URL("${session.redirectUri}?code=test-code-42&state=test-state-99").openConnection() as HttpURLConnection).apply {
                connectTimeout = 5_000
                readTimeout = 5_000
            }
            try {
                conn.responseCode to conn.inputStream.bufferedReader().readText()
            } finally {
                conn.disconnect()
            }
        }
        assertEquals(200, status)
        assertTrue("Sign-in complete" in body)

        val callback = awaiting.await()
        assertEquals("test-code-42", callback.code)
        assertEquals("test-state-99", callback.state)
    }
}
