package io.nisfeb.talon.ai

import android.content.Intent
import android.net.Uri
import io.nisfeb.talon.talonAppContext
import java.security.SecureRandom

private val androidSecureRandom = SecureRandom()

actual fun secureRandomBytes(size: Int): ByteArray =
    ByteArray(size).also { androidSecureRandom.nextBytes(it) }

actual fun openOAuthBrowser(url: String): Boolean {
    val ctx = talonAppContext ?: return false
    return runCatching {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        ctx.startActivity(intent)
        true
    }.getOrDefault(false)
}

actual fun createMcpOAuthRedirectSession(): McpOAuthRedirectSession = MobileDeepLinkOAuthSession()
