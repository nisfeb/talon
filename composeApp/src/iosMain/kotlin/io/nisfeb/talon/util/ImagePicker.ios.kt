package io.nisfeb.talon.util

import io.nisfeb.talon.ui.theme.followAppTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import kotlinx.coroutines.suspendCancellableCoroutine
import platform.Foundation.NSData
import platform.Foundation.NSURL
import platform.Foundation.dataWithContentsOfURL
import platform.UIKit.UIApplication
import platform.UIKit.UIDocumentPickerDelegateProtocol
import platform.UIKit.UIDocumentPickerViewController
import platform.UIKit.UIImage
import platform.UIKit.UIGraphicsBeginImageContextWithOptions
import platform.UIKit.UIGraphicsEndImageContext
import platform.UIKit.UIGraphicsGetImageFromCurrentImageContext
import platform.UIKit.UIImageJPEGRepresentation
import platform.UIKit.UIImagePickerController
import platform.UIKit.UIImagePickerControllerDelegateProtocol
import platform.UIKit.UIImagePickerControllerOriginalImage
import platform.UIKit.UIImagePickerControllerSourceType
import platform.UIKit.UINavigationControllerDelegateProtocol
import platform.UIKit.UISceneActivationStateForegroundActive
import platform.UIKit.UIViewController
import platform.UIKit.UIWindow
import platform.UIKit.UIWindowScene
import platform.UIKit.endEditing
import platform.UniformTypeIdentifiers.UTTypeItem
import platform.darwin.NSObject
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.CGSizeMake
import platform.darwin.DISPATCH_TIME_NOW
import platform.darwin.dispatch_after
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_global_queue
import platform.darwin.dispatch_get_main_queue
import platform.darwin.dispatch_time

// Delegates are retained here for the lifetime of the presentation —
// UIKit holds picker.delegate weakly, so without a strong reference the
// delegate would be collected before the callback fires.
private val activeDelegates = mutableSetOf<NSObject>()

@Composable
actual fun rememberImagePicker(): suspend () -> PickedImage? = remember {
    { pickPhoto() }
}

@Composable
actual fun rememberAnyFilePicker(): suspend () -> PickedImage? = remember {
    { pickDocument() }
}

@Composable
actual fun rememberMultiImagePicker(): suspend () -> List<PickedImage> = remember {
    { pickMultipleDocuments() }
}

@OptIn(ExperimentalForeignApi::class)
actual fun decodeImageDimensions(bytes: ByteArray): Pair<Int, Int>? {
    val image = UIImage(data = bytes.toNSData()) ?: return null
    return image.size.useContents {
        val w = width.toInt()
        val h = height.toInt()
        if (w > 0 && h > 0) w to h else null
    }
}

/** The foreground scene's key window, walking scenes — the app's
 *  keyWindow is deprecated (same walk as QrLoginScanner). */
private fun activeWindow(): UIWindow? {
    val scenes = UIApplication.sharedApplication.connectedScenes
        .filterIsInstance<UIWindowScene>()
    val scene = scenes.firstOrNull { it.activationState == UISceneActivationStateForegroundActive }
        ?: scenes.firstOrNull()
    val windows = scene?.windows?.filterIsInstance<UIWindow>().orEmpty()
    return windows.firstOrNull { it.isKeyWindow() } ?: windows.firstOrNull()
}

private fun topViewController(): UIViewController? {
    var vc = activeWindow()?.rootViewController
    while (true) {
        // A controller on its way out cannot present anything: UIKit
        // drops the presentation without a word, and the picker never
        // opens. Stop at the last one that is actually staying.
        val next = vc?.presentedViewController ?: break
        if (next.isBeingDismissed()) break
        vc = next
    }
    return vc
}

/**
 * Show a picker, or say it never opened.
 *
 * Each of these was a tap somebody lost. The keyboard is a first
 * responder and presenting while it dismisses is a race, so editing
 * ends first. UIKit drops a presentation asked for mid transition, so
 * a busy screen is tried again a little later ([presentStep]) rather
 * than given up on at once: the gallery "didn't consistently open".
 * And a presentation is counted as dropped only once it has had time
 * to show ([watch]); counted too soon, a picker that opened a moment
 * later took the photo picked in it nowhere: "selecting an image doesn't
 * attach it". One that opens after all the same is closed at once
 * ([closeOnArrival]). A caller that stopped waiting ([wanted] false) is
 * neither retried for nor shown one.
 */
private fun present(picker: UIViewController, wanted: () -> Boolean, attempt: Int = 0, onDropped: () -> Unit) {
    if (attempt == 0) activeWindow()?.endEditing(true)
    dispatch_async(dispatch_get_main_queue()) {
        if (!wanted()) return@dispatch_async
        val root = topViewController()
        // A controller whose child is still leaving cannot present either:
        // a tap right after a pick or a cancel was dropped without a word.
        val busy = root == null || root.isBeingDismissed() || root.isBeingPresented() ||
            root.presentedViewController != null
        when (presentStep(busy, attempt)) {
            PresentStep.RETRY -> after(PRESENT_RETRY_MS) { if (wanted()) present(picker, wanted, attempt + 1, onDropped) }
            PresentStep.GIVE_UP -> onDropped()
            PresentStep.PRESENT -> {
                var shown = false
                var droppedAlready = false
                // In the app's light or dark, not the phone's (IosAppearance).
                picker.followAppTheme()
                root!!.presentViewController(picker, animated = true, completion = {
                    shown = true
                    if (closeOnArrival(droppedAlready, wanted())) picker.dismissViewControllerAnimated(false, completion = null)
                })
                watch(picker, { shown }, wanted, 0L) { droppedAlready = true; onDropped() }
            }
        }
    }
}

/**
 * Looks every [PRESENT_WATCH_MS] until [picker] is up, or [PRESENT_CONFIRM_MS]
 * have passed ([presentWatch]). One look at 1.5 s called a slow photo
 * library dropped (about four seconds to come up on iOS 26.6): the user
 * was told it did not open, and then it did, with nothing waiting for
 * the photo picked in it.
 */
private fun watch(picker: UIViewController, shown: () -> Boolean, wanted: () -> Boolean, waitedMs: Long, onDropped: () -> Unit) {
    after(PRESENT_WATCH_MS) {
        if (!wanted()) return@after
        val waited = waitedMs + PRESENT_WATCH_MS
        when (presentWatch(up = shown() || picker.presentingViewController != null, waitedMs = waited)) {
            PresentWatch.UP -> Unit
            PresentWatch.WAIT -> watch(picker, shown, wanted, waited, onDropped)
            PresentWatch.DROPPED -> onDropped()
        }
    }
}

/** [block] on the main queue after [ms]. */
private fun after(ms: Long, block: () -> Unit) {
    dispatch_after(dispatch_time(DISPATCH_TIME_NOW, ms * 1_000_000L), dispatch_get_main_queue(), block)
}

/** A picker that never opened: said in the composer, where a null read as a cancel and said nothing. */
private fun notOpened() = Result.failure<PickedImage?>(IllegalStateException("The picker did not open. Try again."))

private suspend fun pickPhoto(): PickedImage? = suspendCancellableCoroutine { cont ->
    val picker = UIImagePickerController()
    var done = false
    var cancelled = false
    val delegate = PhotoPickerDelegate { result ->
        if (!done) { done = true; cont.resumeWith(result) }
    }
    activeDelegates.add(delegate)
    picker.sourceType =
        UIImagePickerControllerSourceType.UIImagePickerControllerSourceTypePhotoLibrary
    picker.delegate = delegate
    fullScreen(picker)
    cont.invokeOnCancellation { cancelled = true; gone(picker, delegate) }
    present(picker, wanted = { !cancelled }) {
        activeDelegates.remove(delegate)
        if (!done) { done = true; cont.resumeWith(notOpened()) }
    }
}

/**
 * Full screen, not a sheet. A sheet swiped away tells its delegate
 * nothing, so the pick never ended and both attach buttons stayed dead
 * until the chat was left. And the screen under a sheet never "appears"
 * again when it goes, so Compose never re-read the keyboard's height,
 * and kept the space for a keyboard already gone: the white band.
 */
private fun fullScreen(picker: UIViewController) {
    picker.modalPresentationStyle = platform.UIKit.UIModalPresentationFullScreen
}

/** A pick its caller stopped waiting for: close the picker, let go of it. */
private fun gone(picker: UIViewController, delegate: NSObject) {
    dispatch_async(dispatch_get_main_queue()) {
        activeDelegates.remove(delegate)
        if (picker.presentingViewController != null) picker.dismissViewControllerAnimated(true, completion = null)
    }
}

private suspend fun pickDocument(): PickedImage? = suspendCancellableCoroutine { cont ->
    var done = false
    var cancelled = false
    val delegate = DocumentPickerDelegate { result ->
        if (!done) { done = true; cont.resumeWith(result) }
    }
    activeDelegates.add(delegate)
    // As a copy: iOS fetches the file first (one in iCloud Drive that was
    // not downloaded read as nothing, and a font picked so "did nothing"),
    // and hands over a file of the app's own, no scoped access to keep.
    val picker = UIDocumentPickerViewController(forOpeningContentTypes = listOf(UTTypeItem), asCopy = true)
    picker.delegate = delegate
    fullScreen(picker)
    cont.invokeOnCancellation { cancelled = true; gone(picker, delegate) }
    present(picker, wanted = { !cancelled }) {
        activeDelegates.remove(delegate)
        if (!done) { done = true; cont.resumeWith(notOpened()) }
    }
}

private suspend fun pickMultipleDocuments(): List<PickedImage> = suspendCancellableCoroutine { cont ->
    var done = false
    var cancelled = false
    val delegate = MultiDocumentPickerDelegate { result ->
        if (!done) { done = true; cont.resumeWith(result) }
    }
    activeDelegates.add(delegate)
    val picker = UIDocumentPickerViewController(forOpeningContentTypes = listOf(UTTypeItem), asCopy = true)
    picker.allowsMultipleSelection = true
    picker.delegate = delegate
    fullScreen(picker)
    cont.invokeOnCancellation { cancelled = true; gone(picker, delegate) }
    present(picker, wanted = { !cancelled }) {
        activeDelegates.remove(delegate)
        if (!done) { done = true; cont.resumeWith(Result.failure(IllegalStateException("The picker did not open. Try again."))) }
    }
}

private class PhotoPickerDelegate(
    /** The photo, null when cancelled, or why it could not be read: said in the composer, not dropped. */
    private val onResult: (Result<PickedImage?>) -> Unit,
) : NSObject(), UIImagePickerControllerDelegateProtocol, UINavigationControllerDelegateProtocol {

    override fun imagePickerController(
        picker: UIImagePickerController,
        didFinishPickingMediaWithInfo: Map<Any?, *>,
    ) {
        val image = didFinishPickingMediaWithInfo[UIImagePickerControllerOriginalImage] as? UIImage
        picker.dismissViewControllerAnimated(true, completion = null)
        activeDelegates.remove(this)
        if (image == null) {
            onResult(Result.failure(IllegalStateException("That photo could not be read.")))
            return
        }
        // Off the main queue: a full photo was turned into a PNG here,
        // seconds of work and hundreds of MB for a 48 MP one, and nothing
        // was attached when it failed. A JPEG of it, no larger than
        // MAX_IMAGE_SIDE, as the paste path makes.
        dispatch_async(dispatch_get_global_queue(0, 0u)) {
            val result = runCatching { jpegOf(image) ?: error("That photo could not be read.") }
            dispatch_async(dispatch_get_main_queue()) { onResult(result) }
        }
    }

    override fun imagePickerControllerDidCancel(picker: UIImagePickerController) {
        picker.dismissViewControllerAnimated(true, completion = null)
        activeDelegates.remove(this)
        onResult(Result.success(null))
    }
}

/**
 * [image] as a JPEG, scaled to fit [io.nisfeb.talon.ui.MAX_IMAGE_SIDE]
 * pixels on its longest side. Drawn through UIImage, not its CGImage,
 * so a photo keeps its orientation.
 */
@OptIn(ExperimentalForeignApi::class)
private fun jpegOf(image: UIImage): PickedImage? {
    val (pw, ph) = image.size.useContents { (width * image.scale).toInt() to (height * image.scale).toInt() }
    if (pw <= 0 || ph <= 0) return null
    val (w, h) = io.nisfeb.talon.ui.fitWithin(pw, ph)
    // Drawn whenever it is turned too, not only when too big: a photo
    // that fit kept its turn as an EXIF tag, which Compose's decoder
    // does not apply, so it showed sideways.
    val upright = image.imageOrientation == platform.UIKit.UIImageOrientation.UIImageOrientationUp
    val drawn = if (w == pw && h == ph && upright) image else {
        UIGraphicsBeginImageContextWithOptions(CGSizeMake(w.toDouble(), h.toDouble()), false, 1.0)
        try {
            image.drawInRect(CGRectMake(0.0, 0.0, w.toDouble(), h.toDouble()))
            UIGraphicsGetImageFromCurrentImageContext()
        } finally {
            UIGraphicsEndImageContext()
        }
    } ?: return null
    val jpeg = UIImageJPEGRepresentation(drawn, 0.9) ?: return null
    return PickedImage(bytes = jpeg.toByteArray(), mimeType = "image/jpeg", displayName = "photo.jpg")
}

private class DocumentPickerDelegate(
    /** The file, null when cancelled, or why it could not be read: said where it was picked, not dropped. */
    private val onResult: (Result<PickedImage?>) -> Unit,
) : NSObject(), UIDocumentPickerDelegateProtocol {

    @OptIn(ExperimentalForeignApi::class)
    override fun documentPicker(
        controller: UIDocumentPickerViewController,
        didPickDocumentsAtURLs: List<*>,
    ) {
        val url = didPickDocumentsAtURLs.firstOrNull() as? NSURL
        val result = url?.let { u ->
            val scoped = u.startAccessingSecurityScopedResource()
            val data = NSData.dataWithContentsOfURL(u)
            if (scoped) u.stopAccessingSecurityScopedResource()
            data?.let {
                PickedImage(
                    bytes = it.toByteArray(),
                    mimeType = io.nisfeb.talon.ui.mimeForName(u.lastPathComponent ?: ""),
                    displayName = u.lastPathComponent ?: "file",
                )
            }
        }
        controller.dismissViewControllerAnimated(true, completion = null)
        activeDelegates.remove(this)
        onResult(result?.let { Result.success(it) } ?: Result.failure(IllegalStateException("That file could not be read.")))
    }

    override fun documentPickerWasCancelled(controller: UIDocumentPickerViewController) {
        controller.dismissViewControllerAnimated(true, completion = null)
        activeDelegates.remove(this)
        onResult(Result.success(null))
    }
}

private class MultiDocumentPickerDelegate(
    private val onResult: (Result<List<PickedImage>>) -> Unit,
) : NSObject(), UIDocumentPickerDelegateProtocol {

    @OptIn(ExperimentalForeignApi::class)
    override fun documentPicker(
        controller: UIDocumentPickerViewController,
        didPickDocumentsAtURLs: List<*>,
    ) {
        val picked = didPickDocumentsAtURLs.mapNotNull { raw ->
            val u = raw as? NSURL ?: return@mapNotNull null
            val scoped = u.startAccessingSecurityScopedResource()
            val data = NSData.dataWithContentsOfURL(u)
            if (scoped) u.stopAccessingSecurityScopedResource()
            data?.let {
                PickedImage(
                    bytes = it.toByteArray(),
                    mimeType = io.nisfeb.talon.ui.mimeForName(u.lastPathComponent ?: ""),
                    displayName = u.lastPathComponent ?: "sticker",
                )
            }
        }
        controller.dismissViewControllerAnimated(true, completion = null)
        activeDelegates.remove(this)
        onResult(Result.success(picked))
    }

    override fun documentPickerWasCancelled(controller: UIDocumentPickerViewController) {
        controller.dismissViewControllerAnimated(true, completion = null)
        activeDelegates.remove(this)
        onResult(Result.success(emptyList()))
    }
}
