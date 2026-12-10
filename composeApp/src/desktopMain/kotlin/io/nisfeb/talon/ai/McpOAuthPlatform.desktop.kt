package io.nisfeb.talon.ai

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.awt.Desktop
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URI
import java.security.SecureRandom

private val desktopSecureRandom = SecureRandom()

actual fun secureRandomBytes(size: Int): ByteArray =
    ByteArray(size).also { desktopSecureRandom.nextBytes(it) }

actual fun openOAuthBrowser(url: String): Boolean {
    val openedViaDesktop = runCatching {
        if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
            Desktop.getDesktop().browse(URI(url))
            true
        } else {
            false
        }
    }.getOrDefault(false)
    if (openedViaDesktop) return true

    val os = System.getProperty("os.name").orEmpty().lowercase()
    val cmd = when {
        "mac" in os -> listOf("open", url)
        "win" in os -> listOf("rundll32", "url.dll,FileProtocolHandler", url)
        else -> listOf("xdg-open", url)
    }
    return runCatching {
        ProcessBuilder(cmd).start()
        true
    }.getOrDefault(false)
}

/**
 * Ephemeral local loopback HTTP server (`http://127.0.0.1:<port>/callback`) for
 * Desktop MCP OAuth 2.1 redirects (RFC 8252 §7.3).
 */
class DesktopLoopbackOAuthSession : McpOAuthRedirectSession {
    private val server: ServerSocket = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))

    override val redirectUri: String = "http://127.0.0.1:${server.localPort}/callback"
    override val supportsLoopback: Boolean = true

    override suspend fun awaitCallback(timeoutMs: Long): OAuthCallbackResult = withContext(Dispatchers.IO) {
        val deadline = System.currentTimeMillis() + timeoutMs
        try {
            while (true) {
                val remaining = (deadline - System.currentTimeMillis()).coerceAtLeast(1L)
                server.soTimeout = remaining.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                val socket = server.accept()
                val result = socket.use { client ->
                    client.soTimeout = 5_000
                    val reader = BufferedReader(InputStreamReader(client.getInputStream()))
                    val requestLine = reader.readLine().orEmpty()
                    // Drain HTTP headers until blank line.
                    while (true) {
                        val line = reader.readLine()
                        if (line.isNullOrEmpty()) break
                    }
                    val target = requestLine.split(' ').getOrNull(1).orEmpty()
                    if (!target.startsWith("/callback")) {
                        val notFound = "HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                        client.getOutputStream().write(notFound.toByteArray(Charsets.UTF_8))
                        client.getOutputStream().flush()
                        return@use null
                    }
                    val parsed = McpOAuth.parseCallbackUrl(target)
                    val html = if (parsed.error != null) {
                        "<!doctype html><html><body><h2>Sign-in failed</h2><p>You can close this tab and return to Groundwire.</p></body></html>"
                    } else {
                        "<!doctype html><html><body><h2>Sign-in complete</h2><p>You can close this tab and return to Groundwire.</p></body></html>"
                    }
                    val bodyBytes = html.toByteArray(Charsets.UTF_8)
                    val response = buildString {
                        append("HTTP/1.1 200 OK\r\n")
                        append("Content-Type: text/html; charset=utf-8\r\n")
                        append("Content-Length: ${bodyBytes.size}\r\n")
                        append("Connection: close\r\n\r\n")
                    }
                    client.getOutputStream().write(response.toByteArray(Charsets.UTF_8))
                    client.getOutputStream().write(bodyBytes)
                    client.getOutputStream().flush()
                    parsed
                }
                if (result != null) return@withContext result
            }
            @Suppress("UNREACHABLE_CODE")
            error("OAuth loopback callback closed")
        } finally {
            cancel()
        }
    }

    override fun cancel() {
        runCatching { server.close() }
    }
}

actual fun createMcpOAuthRedirectSession(): McpOAuthRedirectSession = DesktopLoopbackOAuthSession()
