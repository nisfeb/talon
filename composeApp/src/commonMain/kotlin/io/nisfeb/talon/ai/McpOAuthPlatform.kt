package io.nisfeb.talon.ai

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Thrown when waiting for an OAuth browser redirect exceeds the allowed timeout.
 * Intentionally NOT a [kotlinx.coroutines.CancellationException] so coroutine
 * scopes (such as Compose `LaunchedEffect`) surface a clear timeout error with
 * a Retry action rather than silently cancelling and wedging the dialog.
 */
class OAuthCallbackTimeoutException(message: String) : RuntimeException(message)

/** Cryptographically secure random bytes for PKCE verifiers and OAuth state tokens. */
expect fun secureRandomBytes(size: Int): ByteArray

/** Open [url] in the platform's default external browser for OAuth sign-in. */
expect fun openOAuthBrowser(url: String): Boolean

/**
 * Platform-specific OAuth 2.1 redirect receiver:
 *  - Desktop: ephemeral `http://127.0.0.1:<port>/callback` loopback HTTP server.
 *  - Android & iOS: `talon://mcp-oauth-callback` custom-scheme deep link routed
 *    through [McpOAuthCallbacks], plus manual callback-URL paste fallback in UI.
 */
interface McpOAuthRedirectSession {
    val redirectUri: String
    val supportsLoopback: Boolean
    suspend fun awaitCallback(timeoutMs: Long = 180_000L): OAuthCallbackResult
    fun cancel()
}

/** Create a new platform redirect receiver session for one OAuth sign-in attempt. */
expect fun createMcpOAuthRedirectSession(): McpOAuthRedirectSession

/**
 * Shared deep-link callback rendezvous for mobile OAuth redirects
 * (`talon://mcp-oauth-callback?code=...&state=...`).
 */
object McpOAuthCallbacks {
    const val MOBILE_REDIRECT_URI = "talon://mcp-oauth-callback"

    private val lock = SynchronizedObject()
    private var pending: CompletableDeferred<String>? = null

    fun prepare(): CompletableDeferred<String> = synchronized(lock) {
        pending?.cancel()
        CompletableDeferred<String>().also { pending = it }
    }

    /** Deliver an incoming deep-link URI. Returns true if it matched an active MCP OAuth callback. */
    fun deliver(url: String): Boolean {
        if (!url.startsWith(MOBILE_REDIRECT_URI, ignoreCase = true)) return false
        val target = synchronized(lock) { pending.also { pending = null } } ?: return false
        return target.complete(url)
    }

    fun cancel(deferred: CompletableDeferred<String>? = null) {
        synchronized(lock) {
            if (deferred == null) {
                pending?.cancel()
                pending = null
            } else {
                deferred.cancel()
                if (pending === deferred) {
                    pending = null
                }
            }
        }
    }
}

/** Shared mobile [McpOAuthRedirectSession] backed by [McpOAuthCallbacks]. */
internal class MobileDeepLinkOAuthSession : McpOAuthRedirectSession {
    private val deferred = McpOAuthCallbacks.prepare()

    override val redirectUri: String = McpOAuthCallbacks.MOBILE_REDIRECT_URI
    override val supportsLoopback: Boolean = false

    override suspend fun awaitCallback(timeoutMs: Long): OAuthCallbackResult {
        val url = withTimeoutOrNull(timeoutMs) { deferred.await() }
            ?: throw OAuthCallbackTimeoutException(
                "Timed out waiting for OAuth callback. Tap Retry or paste the callback URL below.",
            )
        return McpOAuth.parseCallbackUrl(url)
    }

    override fun cancel() {
        McpOAuthCallbacks.cancel(deferred)
    }
}
