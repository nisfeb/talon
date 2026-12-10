package io.nisfeb.talon.ai

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.Foundation.NSURL
import platform.UIKit.UIApplication
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
import platform.posix.arc4random_buf

@OptIn(ExperimentalForeignApi::class)
actual fun secureRandomBytes(size: Int): ByteArray {
    if (size <= 0) return ByteArray(0)
    val bytes = ByteArray(size)
    bytes.usePinned { pinned ->
        arc4random_buf(pinned.addressOf(0), size.toULong())
    }
    return bytes
}

actual fun openOAuthBrowser(url: String): Boolean {
    val nsUrl = NSURL.URLWithString(url) ?: return false
    dispatch_async(dispatch_get_main_queue()) {
        UIApplication.sharedApplication.openURL(
            nsUrl,
            options = emptyMap<Any?, Any?>(),
            completionHandler = null,
        )
    }
    return true
}

actual fun createMcpOAuthRedirectSession(): McpOAuthRedirectSession = MobileDeepLinkOAuthSession()

/** Entry point for Swift `.onOpenURL` to deliver `talon://mcp-oauth-callback` URLs. */
fun handleMcpOAuthCallbackUrl(url: String): Boolean = McpOAuthCallbacks.deliver(url)
