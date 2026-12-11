package io.nisfeb.talon.ai

import io.nisfeb.talon.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import java.awt.Desktop
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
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
class DesktopLoopbackOAuthSession(
    private val connectionReadTimeoutMs: Int = 5_000,
) : McpOAuthRedirectSession {
    private val server: ServerSocket = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))

    override val redirectUri: String = "http://127.0.0.1:${server.localPort}/callback"
    override val supportsLoopback: Boolean = true

    override suspend fun awaitCallback(timeoutMs: Long): OAuthCallbackResult = withContext(Dispatchers.IO) {
        val deadline = System.currentTimeMillis() + timeoutMs
        val cancelHook = coroutineContext.job.invokeOnCompletion { cancel() }
        try {
            while (true) {
                val remaining = deadline - System.currentTimeMillis()
                if (remaining <= 0L) {
                    throw OAuthCallbackTimeoutException(
                        "Timed out waiting for browser OAuth callback. Click Retry to try again.",
                    )
                }
                server.soTimeout = remaining.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                val socket = try {
                    server.accept()
                } catch (e: SocketTimeoutException) {
                    if (System.currentTimeMillis() >= deadline) {
                        throw OAuthCallbackTimeoutException(
                            "Timed out waiting for browser OAuth callback. Click Retry to try again.",
                        )
                    }
                    continue
                }
                val result = handleConnection(socket)
                if (result != null) return@withContext result
            }
            @Suppress("UNREACHABLE_CODE")
            error("OAuth loopback callback closed")
        } finally {
            cancelHook.dispose()
            cancel()
        }
    }

    private fun handleConnection(socket: Socket): OAuthCallbackResult? = try {
        socket.use { client ->
            client.soTimeout = connectionReadTimeoutMs
            val reader = BufferedReader(InputStreamReader(client.getInputStream()))
            val requestLine = reader.readLine().orEmpty()
            if (requestLine.isBlank()) return@use null
            // Drain HTTP headers until blank line (bounded to avoid stalled header floods).
            var headerLines = 0
            while (headerLines < 100) {
                val line = reader.readLine()
                if (line.isNullOrEmpty()) break
                headerLines++
            }
            val target = requestLine.split(' ').getOrNull(1).orEmpty()
            val isCallbackPath = target == "/callback" || target.startsWith("/callback?")
            if (!isCallbackPath) {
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
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        // Isolate per-connection failures (idle probes, SocketTimeoutException, malformed HTTP,
        // broken pipes) so they never kill the loopback accept loop.
        Log.w(TAG, "Ignoring failed/idle loopback OAuth connection: ${e.message ?: e::class.simpleName}")
        null
    }

    override fun cancel() {
        runCatching { server.close() }
    }

    private companion object {
        const val TAG = "DesktopLoopbackOAuth"
    }
}

actual fun createMcpOAuthRedirectSession(): McpOAuthRedirectSession = DesktopLoopbackOAuthSession()
