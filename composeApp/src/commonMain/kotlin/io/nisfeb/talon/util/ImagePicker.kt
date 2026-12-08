package io.nisfeb.talon.util

import androidx.compose.runtime.Composable

/**
 * Compose-bound image picker. The Android impl uses
 * rememberLauncherForActivityResult(PickVisualMedia) under the hood,
 * which requires being inside a Composable scope. The desktop impl
 * delegates to DesktopFilePicker (the system's own picker, via FileKit).
 *
 * Returns a suspend lambda that opens the platform's image picker and
 * resolves to a PickedImage, or null when the user CANCELS. A read/decode
 * failure THROWS (rather than resolving null) so the caller can surface a
 * real error instead of a silent no-op — callers wrap the call in
 * runCatching and route the message to their error UI. On Android, HEIC/
 * HEIF (Samsung/iPhone default) is transcoded to JPEG before returning.
 */
@Composable
expect fun rememberImagePicker(): suspend () -> PickedImage?

/**
 * Compose-bound generic file picker — same return shape as
 * [rememberImagePicker] but accepts any file type. Used by the chat
 * composer to attach PDFs, archives, etc. The Android impl uses
 * rememberLauncherForActivityResult(GetContent) with an any-mime
 * filter; the desktop impl uses JFileChooser with no extension filter.
 */
@Composable
expect fun rememberAnyFilePicker(): suspend () -> PickedImage?

/**
 * Multi-image picker for custom sticker pack creation. Returns an empty
 * list when the user cancels; throws on read failure.
 */
@Composable
expect fun rememberMultiImagePicker(): suspend () -> List<PickedImage>

/**
 * Decode width + height from image bytes. Returns null on unsupported
 * format or decode error. Android uses BitmapFactory's bounds-only
 * decode (cheap, doesn't allocate the bitmap); desktop uses ImageIO.
 */
expect fun decodeImageDimensions(bytes: ByteArray): Pair<Int, Int>?
