package io.nisfeb.talon.call

/**
 * Save a recorded party line's mixed WAV to the user's device for the
 * "keep the full recording" option. Returns a human-readable location
 * (a path or folder name) on success, or null where the platform has
 * no backend yet. Desktop writes to ~/Downloads/Groundwire; Android's
 * MediaStore backend writes to Downloads/Groundwire (recording is gated
 * off there).
 */
expect suspend fun saveWavFile(bytes: ByteArray, name: String): String?

/**
 * Saves any file next to the recordings (Downloads/Groundwire on desktop
 * and Android; Documents/Groundwire on iOS, shown in the Files app) with the
 * given extension and MIME type. Returns where it went, or null when the
 * write failed.
 */
expect suspend fun saveFile(bytes: ByteArray, name: String, extension: String, mime: String): String?

internal const val IOS_SAVE_SUBFOLDER = "Groundwire"
internal const val IOS_SAVE_LOCATION_LABEL = "the Files app, Groundwire, Groundwire folder"

/**
 * Resolves the iOS save path inside `Documents/Groundwire` (never top-level
 * `Documents`, where legacy migrations in `IosFiles`, `createAppDatabase`,
 * and `IosShipDataEraser` look for settings and ship databases). Sanitizes
 * both [name] and [extension] so untrusted attachment names cannot traverse
 * out of the subfolder.
 */
internal fun iosSaveTargetPath(docsDir: String, name: String, extension: String): String {
    val base = docsDir.trimEnd('/')
    val safeName = name.trim().map { if (it.isLetterOrDigit() || it == '-' || it == '_') it else '-' }
        .joinToString("").ifBlank { "file" }
    val safeExt = extension.trim().map { if (it.isLetterOrDigit() || it == '-' || it == '_') it else '-' }
        .joinToString("").ifBlank { "bin" }
    return "$base/$IOS_SAVE_SUBFOLDER/$safeName.$safeExt"
}
