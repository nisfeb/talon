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
): Pair<ByteArray, String>? = runCatching {
    val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
    val w = bmp.width
    val h = bmp.height
    if (w <= 0 || h <= 0 || (w <= maxDim && h <= maxDim)) return null
    val scale = maxDim.toFloat() / maxOf(w, h).toFloat()
    val nw = (w * scale).toInt().coerceAtLeast(1)
    val nh = (h * scale).toInt().coerceAtLeast(1)
    val scaled = Bitmap.createScaledBitmap(bmp, nw, nh, true)
    val out = ByteArrayOutputStream()
    val fmt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        Bitmap.CompressFormat.WEBP_LOSSY
    } else {
        @Suppress("DEPRECATION")
        Bitmap.CompressFormat.WEBP
    }
    if (!scaled.compress(fmt, 88, out)) return null
    out.toByteArray() to "image/webp"
}.getOrNull()

actual fun extractZipEntries(
    bytes: ByteArray,
    maxEntries: Int,
    maxEntryBytes: Int,
): List<Pair<String, ByteArray>> {
    val out = mutableListOf<Pair<String, ByteArray>>()
    ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
        var entry = zis.nextEntry
        while (entry != null && out.size < maxEntries) {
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
                        if (total > maxEntryBytes) {
                            oversized = true
                            break
                        }
                        buf.write(chunk, 0, n)
                    }
                    if (!oversized && total > 0) out += name to buf.toByteArray()
                }
            }
            zis.closeEntry()
            entry = zis.nextEntry
        }
    }
    return out
}
