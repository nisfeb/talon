package io.nisfeb.talon.ui

import coil3.Extras
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.decode.Decoder
import coil3.intercept.Interceptor
import coil3.size.Dimension

/**
 * Request extra controlling whether [animatedImageDecoder] animates GIF/WebP
 * images (`true`, default) or falls through to Coil's static frame-0 decoder (`false`).
 */
val ANIMATE_IMAGE_EXTRA: Extras.Key<Boolean> = Extras.Key(default = true)

/**
 * The decoder that makes a GIF move, where the platform has one: Coil's
 * own decoders on Android (coil-gif), Skia's codec on desktop and iOS.
 * Without it Coil decodes a GIF to its first frame, and a GIF in the
 * chat or the picture viewer stood still (a user's report, 2026-11-01).
 */
expect fun animatedImageDecoder(): Decoder.Factory?

/**
 * Platform decoder for smooth, anti-aliased static image downscaling:
 * - On Skiko (Desktop & iOS), replaces Coil's built-in `SkiaImageDecoder`,
 *   which downscales with `SamplingMode.DEFAULT` (nearest-neighbor).
 * - On Android, intercepts >= 2x PNG downscales (up to [MAX_SMOOTH_PNG_PIXELS])
 *   to avoid `SkSampledCodec` point-sampling of PNG rows/columns.
 */
expect fun staticImageDecoder(): Decoder.Factory?

private const val SIZE_BUCKET_EXTRA = "talon#bucket"

/**
 * Tags default memory-cache keys with a power-of-2 [sizeBucketTag] so a small
 * slot (e.g. a 40dp group icon or 24dp reaction chip) never inherits a >2×
 * oversized cached bitmap from a larger slot (which would alias when drawn).
 */
private val SizeBucketCacheKeyInterceptor = Interceptor { chain ->
    val req = chain.request
    val tag = if (req.memoryCacheKey == null && SIZE_BUCKET_EXTRA !in req.memoryCacheKeyExtras) {
        sizeBucketTag(
            widthPx = (chain.size.width as? Dimension.Pixels)?.px,
            heightPx = (chain.size.height as? Dimension.Pixels)?.px,
        )
    } else null
    val next = if (tag != null) {
        req.newBuilder().memoryCacheKeyExtra(SIZE_BUCKET_EXTRA, tag).build()
    } else req
    chain.withRequest(next).proceed()
}

/**
 * Registers the platform's network fetcher for Coil so image loads send
 * [io.nisfeb.talon.util.DEFAULT_USER_AGENT] instead of library defaults
 * (`okhttp/x.y.z` on JVM or `ktor-client` on iOS), which some S3/media
 * hosts reject with 403. On Android 17+, this also carries ECH DNS via
 * [io.nisfeb.talon.util.newImageOkHttpClient].
 */
expect fun coil3.ComponentRegistry.Builder.addImageNetworkFetcher()

/**
 * The app's image loader: Coil's defaults, with [SizeBucketCacheKeyInterceptor],
 * [animatedImageDecoder], [addImageNetworkFetcher], and [staticImageDecoder].
 * Pass additional components via [extraComponents] — calling `components { ... }`
 * inside [more] replaces Coil's component registry and would drop these decoders.
 */
fun talonImageLoader(
    context: PlatformContext,
    extraComponents: coil3.ComponentRegistry.Builder.() -> Unit = {},
    more: ImageLoader.Builder.() -> Unit = {},
): ImageLoader =
    ImageLoader.Builder(context)
        .components {
            add(SizeBucketCacheKeyInterceptor)
            animatedImageDecoder()?.let { add(it) }
            extraComponents()
            addImageNetworkFetcher()
            staticImageDecoder()?.let { add(it) }
        }
        .apply(more)
        .build()
