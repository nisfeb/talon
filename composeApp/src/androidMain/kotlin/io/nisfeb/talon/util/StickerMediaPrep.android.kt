package io.nisfeb.talon.util

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream

actual fun resizeStaticStickerImage(
    bytes: ByteArray,
    mimeType: String,
    maxDim: Int,
    forceReencode: Boolean,
): Pair<ByteArray, String>? = runCatching {
    // Pass 1: inspect dimensions without allocating full 12MP+ pixel buffers.
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    val srcW = bounds.outWidth
    val srcH = bounds.outHeight
    if (srcW <= 0 || srcH <= 0) return null
    if (!forceReencode && srcW <= maxDim && srcH <= maxDim) return null

    val isPng = mimeType.equals("image/png", ignoreCase = true) ||
        io.nisfeb.talon.ui.parsePngDimensions(bytes) != null
    val smoothPng = isPng &&
        io.nisfeb.talon.ui.shouldSmoothDownscalePng(srcW, srcH, maxDim, maxDim)
    var sample = 1
    if (!smoothPng) {
        while (maxOf(srcW / (sample * 2), srcH / (sample * 2)) >= maxDim) {
            sample *= 2
        }
    }
    val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
    val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts) ?: return null
    var scaled = bmp
    try {
        val w = bmp.width
        val h = bmp.height
        if (w <= 0 || h <= 0) return null
        if (w > maxDim || h > maxDim) {
            val scale = maxDim.toFloat() / maxOf(w, h).toFloat()
            val nw = (w * scale).toInt().coerceAtLeast(1)
            val nh = (h * scale).toInt().coerceAtLeast(1)
            for ((stepW, stepH) in io.nisfeb.talon.ui.progressiveDownscaleSteps(scaled.width, scaled.height, nw, nh)) {
                val next = Bitmap.createScaledBitmap(scaled, stepW, stepH, true)
                if (next !== scaled) {
                    scaled.recycle()
                    scaled = next
                }
            }
        }
        val out = ByteArrayOutputStream()
        val fmt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Bitmap.CompressFormat.WEBP_LOSSY
        } else {
            @Suppress("DEPRECATION")
            Bitmap.CompressFormat.WEBP
        }
        val ok = scaled.compress(fmt, 85, out)
        if (!ok) return null
        out.toByteArray() to "image/webp"
    } finally {
        if (!scaled.isRecycled) scaled.recycle()
    }
}.getOrNull()

actual fun extractZipEntries(
    bytes: ByteArray,
    maxEntries: Int,
    maxEntryBytes: Int,
    maxTotalBytes: Int,
): List<Pair<String, ByteArray>> {
    val out = mutableListOf<Pair<String, ByteArray>>()
    var examined = 0
    var cumulative = 0
    ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
        var entry = zis.nextEntry
        while (entry != null && examined < maxEntries && cumulative < maxTotalBytes) {
            examined++
            if (!entry.isDirectory) {
                val name = entry.name.substringAfterLast('/')
                if (name.isNotBlank() && !name.startsWith("._") && !entry.name.startsWith("__MACOSX/")) {
                    val buf = ByteArrayOutputStream()
                    val chunk = ByteArray(8192)
                    var total = 0
                    var oversized = false
                    while (true) {
                        val n = zis.read(chunk)
                        if (n <= 0) break
                        total += n
                        if (total > maxEntryBytes || cumulative + total > maxTotalBytes) {
                            oversized = true
                            break
                        }
                        buf.write(chunk, 0, n)
                    }
                    if (!oversized && total > 0) {
                        cumulative += total
                        out += name to buf.toByteArray()
                    }
                }
            }
            zis.closeEntry()
            entry = zis.nextEntry
        }
    }
    return out
}
