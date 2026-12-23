package io.nisfeb.talon.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import coil3.ImageLoader
import coil3.asImage
import coil3.decode.DecodeResult
import coil3.decode.Decoder
import coil3.decode.ImageSource
import coil3.fetch.SourceFetchResult
import coil3.gif.AnimatedImageDecoder
import coil3.gif.GifDecoder
import coil3.request.Options
import okio.use

/** The platform's own animated decoder from Android 9, Coil's GIF decoder before. */
actual fun animatedImageDecoder(): Decoder.Factory? {
    val delegate: Decoder.Factory =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) AnimatedImageDecoder.Factory() else GifDecoder.Factory()
    return Decoder.Factory { result: SourceFetchResult, options: Options, imageLoader: ImageLoader ->
        if (options.extras[ANIMATE_IMAGE_EXTRA] == false) null
        else delegate.create(result, options, imageLoader)
    }
}

/**
 * Smooth PNG downscaling on Android. `ImageDecoder.setTargetSize` and
 * `BitmapFactory` `inSampleSize` delegate PNG shrinking (>= 2×) to Skia's
 * `SkSampledCodec`, which point-samples PNG rows/columns without averaging —
 * making PNG group icons, avatars, stickers, and screenshots look jagged.
 *
 * For PNGs up to [MAX_SMOOTH_PNG_PIXELS] that shrink by >= 2×, decode full-res
 * once and step down by <= 2× per bilinear pass via [progressiveDownscaleSteps].
 * All other formats (JPEG/WebP, which have native anti-aliased decoders),
 * non-downscaled PNGs, and oversized PNGs fall through to Coil's defaults.
 */
actual fun staticImageDecoder(): Decoder.Factory? = SmoothPngDecoder.Factory()

actual fun coil3.ComponentRegistry.Builder.addImageNetworkFetcher() {
    add(
        coil3.network.okhttp.OkHttpNetworkFetcherFactory(
            callFactory = { io.nisfeb.talon.util.newImageOkHttpClient() },
        ),
    )
}

internal class SmoothPngDecoder(
    private val source: ImageSource,
    private val outW: Int,
    private val outH: Int,
) : Decoder {
    override suspend fun decode(): DecodeResult {
        val raw = source.source().use { buffered ->
            BitmapFactory.decodeStream(
                buffered.inputStream(),
                null,
                BitmapFactory.Options().apply { inScaled = false },
            )
        } ?: throw IllegalStateException("BitmapFactory failed to decode PNG")
        var current = raw
        try {
            for ((stepW, stepH) in progressiveDownscaleSteps(current.width, current.height, outW, outH)) {
                val next = Bitmap.createScaledBitmap(current, stepW, stepH, true)
                if (next !== current) {
                    current.recycle()
                    current = next
                }
            }
            return DecodeResult(image = current.asImage(), isSampled = true)
        } catch (t: Throwable) {
            if (!current.isRecycled) current.recycle()
            throw t
        }
    }

    class Factory : Decoder.Factory {
        override fun create(result: SourceFetchResult, options: Options, imageLoader: ImageLoader): Decoder? {
            val head = result.source.source().peek()
            if (!head.request(24)) return null
            val headerBytes = head.readByteArray(24)
            val dims = parsePngDimensions(headerBytes) ?: return null
            val (outW, outH) = computeDecodedDimensions(dims.width, dims.height, options)
            if (!shouldSmoothDownscalePng(dims.width, dims.height, outW, outH)) return null
            return SmoothPngDecoder(result.source, outW, outH)
        }
    }
}
