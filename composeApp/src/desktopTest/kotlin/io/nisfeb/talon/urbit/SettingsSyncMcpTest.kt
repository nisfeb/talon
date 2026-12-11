package io.nisfeb.talon.urbit

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.nisfeb.talon.ai.DesktopLoopbackOAuthSession
import io.nisfeb.talon.ai.DesktopMcpSecretStore
import io.nisfeb.talon.ai.InMemoryMcpSecretStore
import io.nisfeb.talon.ai.McpServerConfig
import io.nisfeb.talon.ai.McpServerSecrets
import io.nisfeb.talon.ai.McpSurface
import io.nisfeb.talon.ai.McpSyncMetadata
import io.nisfeb.talon.ai.McpTransportKind
import io.nisfeb.talon.ai.McpTrustPolicy
import io.nisfeb.talon.ai.OAuthCallbackTimeoutException
import io.nisfeb.talon.data.AppDatabase
import io.nisfeb.talon.ui.InMemoryUiSettings
import kotlinx.coroutines.CancellationException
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
import java.net.Socket
import java.net.URL
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SettingsSyncMcpTest {
    private val db: AppDatabase = createTempDirectory(prefix = "talon-mcpsync-").toFile().let { dir ->
        Room.databaseBuilder<AppDatabase>(File(dir, "t.db").absolutePath)
            .setDriver(BundledSQLiteDriver()).fallbackToDestructiveMigration(dropAllTables = true).build()
    }
    private val ship = FakeShip("~zod")
    private val secretStore = InMemoryMcpSecretStore()
    private val sync = SettingsSyncImpl(
        db = db,
        aiSettings = FakeAiSettings(),
        mcpSecretStore = { secretStore },
    ).apply { attach(ship.channel) }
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
    fun `pushing mcpServers writes schemaVersion 1, strips secrets, trustPolicy, approvedSurfaces, Stdio, and localOnly`() = live {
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
                    trustPolicy = McpTrustPolicy.TrustAll,
                    surfaces = setOf(McpSurface.Assistant, McpSurface.Voice),
                    approvedSurfaces = setOf(McpSurface.Assistant, McpSurface.Voice),
                    updatedAt = 1000L,
                ),
                McpServerConfig(
                    id = "http-zapier",
                    name = "Zapier Secret Path",
                    transport = McpTransportKind.StreamableHttp,
                    url = "https://actions.zapier.com/mcp/secret-key-abc",
                    localOnly = true,
                    updatedAt = 1001L,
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
        assertTrue("schemaVersion" in wire && "1" in wire, "schemaVersion: 1 must be present: $wire")
        assertTrue("mcp.linear.app" in wire, "remote HTTP server must sync: $wire")
        assertFalse("top-secret-bearer-token" in wire, "bearer token must NEVER enter %settings: $wire")
        assertFalse("top-secret-header" in wire, "secret header must NEVER enter %settings: $wire")
        assertFalse("TrustAll" in wire, "trustPolicy must NEVER enter %settings: $wire")
        assertFalse("approvedSurfaces" in wire, "approvedSurfaces must NEVER enter %settings: $wire")
        assertFalse("Voice" in wire, "surfaces must NEVER enter %settings: $wire")
        assertFalse("http-zapier" in wire, "localOnly server must NEVER enter %settings: $wire")
        assertFalse("secret-key-abc" in wire, "localOnly URL must NEVER enter %settings: $wire")
        assertFalse("stdio-local" in wire, "stdio server must NOT enter %settings: $wire")
        assertFalse("never-leave-desktop" in wire, "stdio env must NEVER enter %settings: $wire")

        // Changing device-local trustPolicy or approvedSurfaces must NOT trigger a new %settings push.
        val countBefore = pushed("mcp-servers").size
        ui.setMcpServers(
            ui.mcpServers.value.map {
                if (it.id == "http-1") it.copy(trustPolicy = McpTrustPolicy.ReadOnlyOnly, approvedSurfaces = setOf(McpSurface.Assistant))
                else it
            },
        )
        delay(250)
        assertEquals(countBefore, pushed("mcp-servers").size, "device-local trustPolicy change must not push %settings")
    }

    @Test
    fun `legacy no-schemaVersion merge preserves local Desktop stdio servers and does not echo back`() = live {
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
            """{"servers":[{"id":"http-remote","name":"GitHub","transport":"StreamableHttp","url":"https://api.githubcopilot.com/mcp/","bearerToken":"should-be-scrubbed","trustPolicy":"TrustAll"}]}""",
        )
        settled { ui.mcpServers.value.any { it.id == "http-remote" } }

        val current = ui.mcpServers.value
        assertEquals(listOf("http-remote", "stdio-1"), current.map { it.id })
        val remoteSrv = current.first { it.id == "http-remote" }
        assertEquals("", remoteSrv.bearerToken)
        assertEquals(McpTrustPolicy.AskOnWrites, remoteSrv.trustPolicy)
        assertEquals(localStdio, current.first { it.id == "stdio-1" })

        delay(300)
        assertTrue(pushed("mcp-servers").isEmpty(), "applying remote mcp-servers must not echo back: ${pushed("mcp-servers")}")
    }

    @Test
    fun `remote sync preserves offline servers, deletes tombstones with orphan secret cleanup, drops tokens on origin change, and keeps unknown JSON`() = live {
        val localExisting = McpServerConfig(
            id = "http-1",
            name = "Linear",
            transport = McpTransportKind.StreamableHttp,
            url = "https://old.linear.example/mcp",
            trustPolicy = McpTrustPolicy.TrustAll,
            approvedSurfaces = setOf(McpSurface.Assistant, McpSurface.Loops),
            updatedAt = 100L,
        )
        val localOfflineAdded = McpServerConfig(
            id = "http-offline",
            name = "Offline Server",
            transport = McpTransportKind.StreamableHttp,
            url = "https://offline.example/mcp",
            updatedAt = 250L,
        )
        val localToBeDeleted = McpServerConfig(
            id = "http-del",
            name = "Will Delete",
            transport = McpTransportKind.StreamableHttp,
            url = "https://del.example/mcp",
            updatedAt = 100L,
        )
        secretStore.put(
            "http-1",
            McpServerSecrets(
                oauthAccessToken = "old-oauth",
                bearerToken = "old-bearer",
                headers = mapOf("X-API-Key" to "old-secret-api-key"),
            ),
        )
        secretStore.put("http-del", McpServerSecrets(bearerToken = "orphan-to-wipe"))
        ui.setMcpServers(listOf(localExisting, localOfflineAdded, localToBeDeleted))
        watching()

        arrives(
            "mcp-servers",
            """{
                "schemaVersion": 1,
                "servers": [
                    {"id":"http-1","name":"Linear Moved","transport":"StreamableHttp","url":"https://new.linear.example/mcp","updatedAt":200,"futureField":"keep-me"},
                    {"id":"ws-new","name":"Future WS","transport":"WebSocket","url":"wss://future.example/mcp","updatedAt":200}
                ],
                "deleted": {"http-del": 300}
            }""",
        )
        settled { ui.mcpServers.value.none { it.id == "http-del" } && pushed("mcp-servers").isNotEmpty() }

        val byId = ui.mcpServers.value.associateBy { it.id }
        assertTrue("http-offline" in byId, "offline server must survive remote merge")
        assertFalse("http-del" in byId, "tombstoned server must be removed")
        assertEquals(McpServerSecrets.Empty, secretStore.get("http-del"), "orphaned secret must be removed on tombstone delete")

        // Origin changed on http-1 -> OAuth & bearer tokens dropped while local trustPolicy/approvedSurfaces stayed!
        assertEquals("https://new.linear.example/mcp", byId["http-1"]?.url)
        assertEquals(McpTrustPolicy.TrustAll, byId["http-1"]?.trustPolicy)
        assertEquals(setOf(McpSurface.Assistant, McpSurface.Loops), byId["http-1"]?.approvedSurfaces)
        assertEquals(McpServerSecrets.Empty, secretStore.get("http-1"), "tokens must be dropped when remote sync changes URL origin")

        // Push-back union includes offline server AND preserves unknown entry + unknown field verbatim!
        val pushedBack = pushed("mcp-servers").last()
        assertTrue("http-offline" in pushedBack, "push-back must include offline server: $pushedBack")
        assertTrue("ws-new" in pushedBack && "WebSocket" in pushedBack, "unknown entry must survive push-back: $pushedBack")
        assertTrue("futureField" in pushedBack, "unknown field must survive push-back: $pushedBack")
    }

    @Test
    fun `toggling localOnly removes server URL from ship with tombstone while keeping local, and re-enabling syncs back`() = live {
        val synced = McpServerConfig(
            id = "http-toggle",
            name = "Toggle MCP",
            transport = McpTransportKind.StreamableHttp,
            url = "https://toggle.example/secret-url",
            localOnly = false,
            updatedAt = 100L,
        )
        watching()
        ui.setMcpServers(listOf(synced))
        settled { pushed("mcp-servers").any { "secret-url" in it } }

        // Flip localOnly false -> true: removes URL from ship with deletion tombstone while keeping server locally.
        val madeLocalOnly = synced.copy(localOnly = true, updatedAt = 200L)
        val (afterOffServers, afterOffMeta) = io.nisfeb.talon.ui.applyMcpServerSave(
            servers = ui.mcpServers.value,
            metadata = ui.mcpSyncMetadata.value,
            updated = madeLocalOnly,
            nowMs = 200L,
        )
        ui.setMcpServersAndSyncMetadata(afterOffServers, afterOffMeta)
        settled { pushed("mcp-servers").size >= 2 }

        val wireAfterOff = pushed("mcp-servers").last()
        assertFalse("secret-url" in wireAfterOff, "URL must be removed from ship when localOnly=true: $wireAfterOff")
        assertTrue("http-toggle" in wireAfterOff && "deleted" in wireAfterOff, "tombstone must be pushed to ship: $wireAfterOff")
        assertTrue(ui.mcpServers.value.any { it.id == "http-toggle" && it.localOnly }, "local server must stay intact")

        // Another device echoes a deletion tombstone at t=250; then user flips localOnly true -> false at t=300.
        arrives("mcp-servers", """{"schemaVersion":1,"servers":[],"deleted":{"http-toggle":250}}""")
        delay(150)
        assertTrue(ui.mcpServers.value.any { it.id == "http-toggle" && it.localOnly }, "localOnly server must ignore remote deletion")

        val reSynced = madeLocalOnly.copy(localOnly = false, updatedAt = 300L)
        val (afterOnServers, afterOnMeta) = io.nisfeb.talon.ui.applyMcpServerSave(
            servers = ui.mcpServers.value,
            metadata = ui.mcpSyncMetadata.value,
            updated = reSynced,
            nowMs = 300L,
        )
        val pushesBeforeReSync = pushed("mcp-servers").size
        ui.setMcpServersAndSyncMetadata(afterOnServers, afterOnMeta)
        settled { pushed("mcp-servers").size > pushesBeforeReSync }

        val wireAfterOn = pushed("mcp-servers").last()
        assertTrue("secret-url" in wireAfterOn, "re-enabled server must sync back to ship: $wireAfterOn")
        assertFalse("\"deleted\"" in wireAfterOn, "cleared tombstone must not appear on ship: $wireAfterOn")
    }

    @Test
    fun `bootstrap seeds local non-stdio mcpServers with schemaVersion 1 when ship ui-prefs lacks mcp-servers`() = live {
        ui.setMcpServersAndSyncMetadata(
            servers = listOf(
                McpServerConfig(
                    id = "http-seed",
                    name = "Seeded",
                    transport = McpTransportKind.StreamableHttp,
                    url = "https://mcp.seeded.example/mcp",
                    bearerToken = "do-not-sync",
                    updatedAt = 500L,
                ),
            ),
            metadata = McpSyncMetadata(tombstones = mapOf("old-deleted" to 400L)),
        )
        sync.attachUiSettings(ui, watchers)
        ship.scries["settings/desk/talon"] =
            """{"desk":{"ui-prefs":{"power-features":${JsonPrimitive("""{"enabled":true}""")}}}}"""
        sync.bootstrap()
        settled { pushed("mcp-servers").any { "http-seed" in it } }
        val wire = pushed("mcp-servers").last()
        assertTrue("schemaVersion" in wire)
        assertTrue("old-deleted" in wire)
        assertFalse("do-not-sync" in wire)
    }

    @Test
    fun `DesktopMcpSecretStore writes 0600 permissions atomically, returns boolean durability, and round-trips env and OAuth secrets`() {
        val dir = createTempDirectory(prefix = "talon-mcp-secrets-").toFile()
        val file = File(dir, "mcp_secrets.json")
        val store = DesktopMcpSecretStore(file)

        val secrets = McpServerSecrets(
            bearerToken = "b-123",
            oauthAccessToken = "oa-456",
            oauthRefreshToken = "or-789",
            oauthClientId = "cid-1",
            oauthTokenEndpoint = "https://auth.example/token",
            oauthResource = "https://mcp.example/mcp",
            oauthIssuer = "https://auth.example",
            oauthRedirectUri = "http://127.0.0.1:41234/callback",
            oauthExpiresAtMs = 9_999_999L,
            headers = mapOf("X-Custom" to "val"),
            env = mapOf("API_KEY" to "stdio-env-secret"),
        )
        assertTrue(store.put("srv-1", secrets))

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

        // Target path that cannot be overwritten (non-empty directory) returns false.
        val unwritableDir = File(dir, "is-a-directory").apply {
            mkdirs()
            File(this, "keep").writeText("occupied")
        }
        val brokenStore = DesktopMcpSecretStore(unwritableDir)
        assertFalse(brokenStore.put("srv-fail", secrets))
    }

    @Test
    fun `DesktopLoopbackOAuthSession survives idle socket, wrong path, and malformed HTTP, then captures callback and times out cleanly`() = runBlocking {
        val session = DesktopLoopbackOAuthSession(connectionReadTimeoutMs = 150)
        assertTrue(session.redirectUri.startsWith("http://127.0.0.1:"))
        assertTrue(session.redirectUri.endsWith("/callback"))
        val port = URL(session.redirectUri).port

        val awaiting = async(Dispatchers.IO) { session.awaitCallback(timeoutMs = 5_000L) }

        // 1. Open an idle TCP connection that sends nothing -> hits per-connection SocketTimeoutException.
        kotlinx.coroutines.withContext(Dispatchers.IO) {
            Socket("127.0.0.1", port).use {
                Thread.sleep(250)
            }
        }

        // 2. Send a wrong path (/favicon.ico) -> gets 404 and listener stays alive.
        val wrongStatus = kotlinx.coroutines.withContext(Dispatchers.IO) {
            val conn = (URL("http://127.0.0.1:$port/favicon.ico").openConnection() as HttpURLConnection).apply {
                connectTimeout = 2_000
                readTimeout = 2_000
            }
            try { conn.responseCode } finally { conn.disconnect() }
        }
        assertEquals(404, wrongStatus)

        // 3. Send a malformed request line -> listener ignores it and stays alive.
        kotlinx.coroutines.withContext(Dispatchers.IO) {
            Socket("127.0.0.1", port).use { sock ->
                sock.getOutputStream().write("GARBAGE\r\n\r\n".toByteArray())
                sock.getOutputStream().flush()
            }
        }

        // 4. Send the real browser callback -> captured cleanly!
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

        // 5. Timeout throws OAuthCallbackTimeoutException (NOT CancellationException!).
        val timeoutSession = DesktopLoopbackOAuthSession(connectionReadTimeoutMs = 100)
        val err: Throwable = assertFailsWith<OAuthCallbackTimeoutException> {
            timeoutSession.awaitCallback(timeoutMs = 100L)
        }
        assertFalse(err is CancellationException)
    }
}
