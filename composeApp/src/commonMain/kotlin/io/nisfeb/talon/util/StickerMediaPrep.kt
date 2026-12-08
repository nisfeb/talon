package io.nisfeb.talon.util

import io.nisfeb.talon.urbit.MAX_ANIMATED_STICKER_BYTES
import io.nisfeb.talon.urbit.MAX_STATIC_STICKER_BYTES
import io.nisfeb.talon.urbit.MAX_STICKER_DIM
import io.nisfeb.talon.urbit.contentSha256Hex

/** Result of normalizing a single candidate sticker image before upload. */
data class PreparedSticker(
    val bytes: ByteArray,
    val mimeType: String,
    val width: Int,
    val height: Int,
    val animated: Boolean,
    val sha256: String,
) {
    override fun equals(other: Any?): Boolean = this === other
    override fun hashCode(): Int = super.hashCode()
}

/**
 * Resize a static image down to fit inside [maxDim]×[maxDim] while preserving
 * aspect ratio and alpha transparency. Returns `(resizedBytes, mimeType)` or
 * null if the image already fits (unless [forceReencode] is true) or cannot
 * be decoded/resized on this platform.
 */
expect fun resizeStaticStickerImage(
    bytes: ByteArray,
    mimeType: String,
    maxDim: Int = MAX_STICKER_DIM,
    forceReencode: Boolean = false,
): Pair<ByteArray, String>?

/**
 * Extract all regular file entries from a ZIP (`.zip` / `.wastickers`) byte
 * array, returning `(entryName, bytes)` pairs. Enforces total examined entry
 * count, per-entry size, and cumulative total-bytes caps to guard against zip bombs.
 */
expect fun extractZipEntries(
    bytes: ByteArray,
    maxEntries: Int = 200,
    maxEntryBytes: Int = 4 * 1024 * 1024,
    maxTotalBytes: Int = 32 * 1024 * 1024,
): List<Pair<String, ByteArray>>

/**
 * Header-only WebP dimension parser (RFC 9649): supports `VP8X` extended,
 * `VP8L` lossless, and `VP8 ` lossy bitstreams so WebP dimensions resolve
 * identically on desktop (where ImageIO lacks a WebP reader), Android, and iOS.
 */
fun decodeWebpDimensions(bytes: ByteArray): Pair<Int, Int>? {
    if (bytes.size < 26) return null
    fun has(at: Int, ascii: String) =
        at + ascii.length <= bytes.size && ascii.indices.all { bytes[at + it] == ascii[it].code.toByte() }
    fun u8(i: Int) = bytes[i].toInt() and 0xff
    fun le16(i: Int) = u8(i) or (u8(i + 1) shl 8)
    fun le24(i: Int) = u8(i) or (u8(i + 1) shl 8) or (u8(i + 2) shl 16)
    if (!has(0, "RIFF") || !has(8, "WEBP")) return null
    return when {
        has(12, "VP8X") && bytes.size >= 30 -> {
            val w = le24(24) + 1
            val h = le24(27) + 1
            if (w > 0 && h > 0) w to h else null
        }
        has(12, "VP8L") && bytes.size >= 25 && u8(20) == 0x2F -> {
            val bits = u8(21) or (u8(22) shl 8) or (u8(23) shl 16) or (u8(24) shl 24)
            val w = (bits and 0x3FFF) + 1
            val h = ((bits ushr 14) and 0x3FFF) + 1
            if (w > 0 && h > 0) w to h else null
        }
        has(12, "VP8 ") && bytes.size >= 30 &&
            u8(23) == 0x9D && u8(24) == 0x01 && u8(25) == 0x2A -> {
            val w = le16(26) and 0x3FFF
            val h = le16(28) and 0x3FFF
            if (w > 0 && h > 0) w to h else null
        }
        else -> null
    }
}

/** Width + height for any sticker image format, including WebP on desktop. */
fun decodeStickerDimensions(bytes: ByteArray): Pair<Int, Int>? =
    decodeWebpDimensions(bytes) ?: decodeImageDimensions(bytes)

/** Infer canonical image MIME type from magic bytes, falling back to [fallbackMime] / [fileName]. */
fun sniffStickerMime(bytes: ByteArray, fallbackMime: String, fileName: String): String {
    fun has(at: Int, ascii: String) =
        at + ascii.length <= bytes.size && ascii.indices.all { bytes[at + it] == ascii[it].code.toByte() }
    return when {
        bytes.size >= 12 && has(0, "RIFF") && has(8, "WEBP") -> "image/webp"
        bytes.size >= 8 && bytes[0] == 0x89.toByte() && has(1, "PNG") -> "image/png"
        bytes.size >= 6 && (has(0, "GIF87a") || has(0, "GIF89a")) -> "image/gif"
        bytes.size >= 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() -> "image/jpeg"
        fallbackMime.startsWith("image/", ignoreCase = true) -> fallbackMime.lowercase()
        else -> io.nisfeb.talon.ui.mimeForName(fileName)
    }
}

/**
 * Normalize a single sticker image before upload:
 * - Preserves animated GIF / animated WebP frames (strips metadata only).
 * - Scales oversized static images down to fit `512×512` preserving alpha.
 * - Strips EXIF/XMP/GPS metadata via [stripImageMetadata].
 * - Rejects empty or oversized files with a human-readable error.
 */
fun prepareStickerBytes(
    rawBytes: ByteArray,
    mimeType: String,
    fileName: String,
): Result<PreparedSticker> = runCatching {
    require(rawBytes.isNotEmpty()) { "$fileName is empty." }
    val detectedMime = sniffStickerMime(rawBytes, mimeType, fileName)
    require(detectedMime.startsWith("image/")) {
        "$fileName is not a supported image (use WebP, PNG, GIF, or JPEG)."
    }
    val animated = isAnimatedImage(rawBytes)
    val (workingBytes, workingMime) = if (animated) {
        stripImageMetadata(rawBytes) to detectedMime
    } else {
        val resized = resizeStaticStickerImage(rawBytes, detectedMime, MAX_STICKER_DIM, forceReencode = false)
        var candidate = resized?.first ?: rawBytes
        var candidateMime = resized?.second ?: detectedMime
        // An ordinary <=512px PNG screenshot can exceed 512 KB; re-encode to
        // compact WebP (preserving alpha) before rejecting on file size.
        if (candidate.size > MAX_STATIC_STICKER_BYTES) {
            val reencoded = resizeStaticStickerImage(candidate, candidateMime, MAX_STICKER_DIM, forceReencode = true)
            if (reencoded != null && reencoded.first.size < candidate.size) {
                candidate = reencoded.first
                candidateMime = reencoded.second
            }
        }
        stripImageMetadata(candidate) to sniffStickerMime(candidate, candidateMime, fileName)
    }
    val maxBytes = if (animated) MAX_ANIMATED_STICKER_BYTES else MAX_STATIC_STICKER_BYTES
    require(workingBytes.size <= maxBytes) {
        "$fileName is too large (${workingBytes.size / 1024} KB; max ${maxBytes / 1024} KB)."
    }
    val dims = decodeStickerDimensions(workingBytes) ?: (MAX_STICKER_DIM to MAX_STICKER_DIM)
    PreparedSticker(
        bytes = workingBytes,
        mimeType = workingMime,
        width = dims.first.coerceAtLeast(1),
        height = dims.second.coerceAtLeast(1),
        animated = animated,
        sha256 = contentSha256Hex(workingBytes),
    )
}
