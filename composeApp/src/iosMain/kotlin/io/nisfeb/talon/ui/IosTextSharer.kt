package io.nisfeb.talon.ui

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import platform.CoreGraphics.CGRectMake
import platform.UIKit.UIActivityViewController
import platform.UIKit.UIApplication
import platform.UIKit.UISceneActivationStateForegroundActive
import platform.UIKit.UIViewController
import platform.UIKit.UIWindow
import platform.UIKit.UIWindowScene
import platform.UIKit.popoverPresentationController
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

/**
 * iOS system share sheet (`UIActivityViewController`) for `LocalTextSharer`.
 * Anchors `popoverPresentationController` on iPad so presentation never traps.
 */
@OptIn(ExperimentalForeignApi::class)
class IosTextSharer : TextSharer {

    override fun share(text: String, subject: String): Boolean {
        val root = topViewController() ?: return false
        dispatch_async(dispatch_get_main_queue()) {
            val presenter = topViewController() ?: root
            val controller = UIActivityViewController(
                activityItems = listOf(text),
                applicationActivities = null,
            )
            // Required on iPad: presenting UIActivityViewController without a popover
            // sourceView throws NSGenericException.
            controller.popoverPresentationController?.let { popover ->
                val view = presenter.view
                popover.sourceView = view
                val (cx, cy) = view.bounds.useContents {
                    (origin.x + size.width / 2.0) to (origin.y + size.height / 2.0)
                }
                popover.sourceRect = CGRectMake(cx, cy, 1.0, 1.0)
            }
            presenter.presentViewController(controller, animated = true, completion = null)
        }
        return true
    }

    private fun topViewController(): UIViewController? {
        val scenes = UIApplication.sharedApplication.connectedScenes
            .filterIsInstance<UIWindowScene>()
        val scene = scenes.firstOrNull { it.activationState == UISceneActivationStateForegroundActive }
            ?: scenes.firstOrNull()
        val windows = scene?.windows?.filterIsInstance<UIWindow>().orEmpty()
        val window = windows.firstOrNull { it.isKeyWindow() } ?: windows.firstOrNull()
        var vc = window?.rootViewController
        while (true) {
            val next = vc?.presentedViewController ?: break
            if (next.isBeingDismissed()) break
            vc = next
        }
        return vc
    }
}
