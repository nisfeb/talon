package io.nisfeb.talon.ui

import coil3.decode.DecodeUtils
import coil3.request.Options
import coil3.request.maxBitmapSize
import coil3.size.Precision

/**
 * Pure sizing and format helpers shared between platform image decoders so
 * downscaled images never suffer from nearest-neighbor / point-sampling
 * aliasing on Skia (Desktop/iOS) or Android PNG subsampling.
 */

/** Computes Coil's exact decoded output bitmap dimensions `(outW, outH)` for [options]. */
internal fun computeDecodedDimensions(srcWidth: Int, srcHeight: Int, options: Options): Pair<Int, Int> {
    val dst = DecodeUtils.computeDstSize(
        srcWidth = srcWidth,
        srcHeight = srcHeight,
        targetSize = options.size,
        scale = options.scale,
        maxSize = options.maxBitmapSize,
    )
    var mult = DecodeUtils.computeSizeMultiplier(
        srcWidth = srcWidth,
        srcHeight = srcHeight,
        dstWidth = dst.first,
        dstHeight = dst.second,
        scale = options.scale,
        maxSize = options.maxBitmapSize,
    )
    if (options.precision == Precision.INEXACT) {
        mult = mult.coerceAtMost(1.0)
    }
    val outW = (mult * srcWidth).toInt().coerceAtLeast(1)
    val outH = (mult * srcHeight).toInt().coerceAtLeast(1)
    return outW to outH
}

/** Maximum source pixel count for full-decode smooth PNG downscaling on Android (~16 MB transient ARGB_8888). */
internal const val MAX_SMOOTH_PNG_PIXELS: Long = 4_194_304L

private val PNG_SIGNATURE = byteArrayOf(
    0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
)

internal data class PngDimensions(val width: Int, val height: Int)

/**
 * Parses the width and height from the first 24 bytes of a PNG stream
 * (8-byte PNG signature + 4-byte IHDR length + 4-byte `"IHDR"` + 8-byte W/H).
 * Returns `null` if [header] is too short, not a PNG, or has non-positive dims.
 */
internal fun parsePngDimensions(header: ByteArray): PngDimensions? {
    if (header.size < 24) return null
    for (i in PNG_SIGNATURE.indices) {
        if (header[i] != PNG_SIGNATURE[i]) return null
    }
    if (header[12] != 'I'.code.toByte() ||
        header[13] != 'H'.code.toByte() ||
        header[14] != 'D'.code.toByte() ||
        header[15] != 'R'.code.toByte()
    ) {
        return null
    }
    val w = readIntBE(header, 16)
    val h = readIntBE(header, 20)
    if (w <= 0 || h <= 0) return null
    return PngDimensions(w, h)
}

private fun readIntBE(bytes: ByteArray, offset: Int): Int =
    ((bytes[offset].toInt() and 0xFF) shl 24) or
        ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
        ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
        (bytes[offset + 3].toInt() and 0xFF)

/**
 * Whether an Android PNG decode from ([srcWidth]×[srcHeight]) to
 * ([dstWidth]×[dstHeight]) should bypass `SkSampledCodec` point-sampling
 * (which triggers at >= 2× downscale on PNGs) and instead decode full-res
 * followed by progressive bilinear downscaling.
 */
internal fun shouldSmoothDownscalePng(
    srcWidth: Int,
    srcHeight: Int,
    dstWidth: Int,
    dstHeight: Int,
    maxSourcePixels: Long = MAX_SMOOTH_PNG_PIXELS,
): Boolean {
    if (srcWidth <= 0 || srcHeight <= 0 || dstWidth <= 0 || dstHeight <= 0) return false
    val pixels = srcWidth.toLong() * srcHeight.toLong()
    if (pixels > maxSourcePixels) return false
    return dstWidth.toLong() * 2L <= srcWidth.toLong() ||
        dstHeight.toLong() * 2L <= srcHeight.toLong()
}

/**
 * Computes progressive downscale target dimensions from ([srcWidth]×[srcHeight])
 * to ([dstWidth]×[dstHeight]) such that each step shrinks each axis by at most
 * 2×, ensuring bilinear filtering averages every source pixel without aliasing.
 *
 * Returns an empty list if no shrinking is needed or any dimension is invalid.
 */
internal fun progressiveDownscaleSteps(
    srcWidth: Int,
    srcHeight: Int,
    dstWidth: Int,
    dstHeight: Int,
): List<Pair<Int, Int>> {
    if (srcWidth <= 0 || srcHeight <= 0 || dstWidth <= 0 || dstHeight <= 0) return emptyList()
    if (dstWidth >= srcWidth && dstHeight >= srcHeight) return emptyList()
    val targetW = minOf(srcWidth, dstWidth)
    val targetH = minOf(srcHeight, dstHeight)
    val steps = mutableListOf<Pair<Int, Int>>()
    var curW = srcWidth
    var curH = srcHeight
    while (curW > targetW || curH > targetH) {
        val nextW = if (curW > targetW * 2) (curW + 1) / 2 else targetW
        val nextH = if (curH > targetH * 2) (curH + 1) / 2 else targetH
        steps += nextW to nextH
        curW = nextW
        curH = nextH
    }
    return steps
}

/**
 * Rounds concrete target pixel dimensions up to a power-of-2 cache bucket
 * (`32, 64, 128, …, 4096`). Slots within 2× of each other share one memory
 * cache entry, while a slot more than 2× smaller never inherits an oversized
 * bitmap that Compose's `SkiaBackedCanvas` (`strict = true`, no mipmaps) would
 * alias at draw time. Returns `null` when both dimensions are unbounded.
 */
internal fun sizeBucketTag(widthPx: Int?, heightPx: Int?): String? {
    val hasWidth = widthPx != null && widthPx > 0
    val hasHeight = heightPx != null && heightPx > 0
    if (!hasWidth && !hasHeight) return null
    fun bucket(px: Int?): String {
        if (px == null || px <= 0) return "u"
        var b = 32
        while (b < px && b < 4096) b = b shl 1
        return b.toString()
    }
    return "${bucket(widthPx)}x${bucket(heightPx)}"
}
