package io.nisfeb.talon.ui

import android.os.Build
import coil3.ImageLoader
import coil3.decode.Decoder
import coil3.fetch.SourceFetchResult
import coil3.gif.AnimatedImageDecoder
import coil3.gif.GifDecoder
import coil3.request.Options

/** The platform's own animated decoder from Android 9, Coil's GIF decoder before. */
actual fun animatedImageDecoder(): Decoder.Factory? {
    val delegate: Decoder.Factory =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) AnimatedImageDecoder.Factory() else GifDecoder.Factory()
    return Decoder.Factory { result: SourceFetchResult, options: Options, imageLoader: ImageLoader ->
        if (options.extras[ANIMATE_IMAGE_EXTRA] == false) null
        else delegate.create(result, options, imageLoader)
    }
}
