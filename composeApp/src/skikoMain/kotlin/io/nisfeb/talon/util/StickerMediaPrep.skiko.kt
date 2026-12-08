package io.nisfeb.talon.util

import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.jetbrains.skia.Rect
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.Surface

actual fun resizeStaticStickerImage(
    bytes: ByteArray,
    mimeType: String,
    maxDim: Int,
): Pair<ByteArray, String>? = runCatching {
    val src = Image.makeFromEncoded(bytes)
    val w = src.width
    val h = src.height
    if (w <= 0 || h <= 0 || (w <= maxDim && h <= maxDim)) return null
    val scale = maxDim.toFloat() / maxOf(w, h).toFloat()
    val nw = (w * scale).toInt().coerceAtLeast(1)
    val nh = (h * scale).toInt().coerceAtLeast(1)
    val surface = Surface.makeRasterN32Premul(nw, nh)
    surface.canvas.drawImageRect(
        image = src,
        src = Rect.makeWH(w.toFloat(), h.toFloat()),
        dst = Rect.makeWH(nw.toFloat(), nh.toFloat()),
        samplingMode = SamplingMode.MITCHELL,
        paint = null,
        strict = true,
    )
    val encoded = surface.makeImageSnapshot().encodeToData(EncodedImageFormat.WEBP, 88)?.bytes
        ?: surface.makeImageSnapshot().encodeToData(EncodedImageFormat.PNG, 100)?.bytes
        ?: return null
    val outMime = if (encoded.size >= 12 && encoded[0] == 'R'.code.toByte()) "image/webp" else "image/png"
    encoded to outMime
}.getOrNull()
