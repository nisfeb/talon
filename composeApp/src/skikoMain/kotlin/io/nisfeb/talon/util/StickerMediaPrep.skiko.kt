package io.nisfeb.talon.util

import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.FilterMipmap
import org.jetbrains.skia.FilterMode
import org.jetbrains.skia.Image
import org.jetbrains.skia.MipmapMode
import org.jetbrains.skia.Rect
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.Surface

actual fun resizeStaticStickerImage(
    bytes: ByteArray,
    mimeType: String,
    maxDim: Int,
    forceReencode: Boolean,
): Pair<ByteArray, String>? = runCatching {
    val src = Image.makeFromEncoded(bytes)
    try {
        val w = src.width
        val h = src.height
        if (w <= 0 || h <= 0) return null
        if (!forceReencode && w <= maxDim && h <= maxDim) return null
        val scale = if (w > maxDim || h > maxDim) maxDim.toFloat() / maxOf(w, h).toFloat() else 1f
        val nw = (w * scale).toInt().coerceAtLeast(1)
        val nh = (h * scale).toInt().coerceAtLeast(1)
        val surface = Surface.makeRasterN32Premul(nw, nh)
        try {
            val downscaling = nw < w || nh < h
            surface.canvas.drawImageRect(
                image = src,
                src = Rect.makeWH(w.toFloat(), h.toFloat()),
                dst = Rect.makeWH(nw.toFloat(), nh.toFloat()),
                // Trilinear mipmaps with strict=false avoid >2x downscale aliasing;
                // Mitchell cubic has no mipmaps in Skia.
                samplingMode = if (downscaling) FilterMipmap(FilterMode.LINEAR, MipmapMode.LINEAR) else SamplingMode.MITCHELL,
                paint = null,
                strict = !downscaling,
            )
            val snapshot = surface.makeImageSnapshot()
            try {
                val encoded = snapshot.encodeToData(EncodedImageFormat.WEBP, 85)?.bytes
                    ?: snapshot.encodeToData(EncodedImageFormat.PNG, 100)?.bytes
                    ?: return null
                val outMime = if (encoded.size >= 12 && encoded[0] == 'R'.code.toByte()) "image/webp" else "image/png"
                encoded to outMime
            } finally {
                snapshot.close()
            }
        } finally {
            surface.close()
        }
    } finally {
        src.close()
    }
}.getOrNull()
