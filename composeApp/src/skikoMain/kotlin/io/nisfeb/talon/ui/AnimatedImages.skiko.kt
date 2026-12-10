package io.nisfeb.talon.ui

import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import coil3.ImageLoader
import coil3.asImage
import coil3.decode.DecodeResult
import coil3.decode.DecodeUtils
import coil3.decode.Decoder
import coil3.decode.ImageSource
import coil3.fetch.SourceFetchResult
import coil3.request.Options
import coil3.size.Scale
import coil3.size.Size
import coil3.size.pxOrElse
import io.nisfeb.talon.util.ioDispatcher
import io.nisfeb.talon.util.nowMs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okio.ByteString.Companion.encodeUtf8
import okio.use
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.Codec
import org.jetbrains.skia.Data
import org.jetbrains.skia.FilterMipmap
import org.jetbrains.skia.FilterMode
import org.jetbrains.skia.Image
import org.jetbrains.skia.MipmapMode
import org.jetbrains.skia.Rect
import org.jetbrains.skia.SamplingMode

/**
 * Trilinear mipmapped downscaling. Must be paired with `strict = false` in
 * `Canvas.drawImageRect` because Skia's `kStrict_SrcRectConstraint` disables
 * mipmap sampling and falls back to aliased 2×2 bilinear.
 */
internal val SMOOTH_DOWNSCALE_SAMPLING: SamplingMode =
    FilterMipmap(FilterMode.LINEAR, MipmapMode.LINEAR)

actual fun animatedImageDecoder(): Decoder.Factory? = SkiaGifDecoder.Factory()

actual fun staticImageDecoder(): Decoder.Factory? = SmoothSkiaImageDecoder.Factory()

/**
 * Static image decoder for Skiko (Desktop & iOS) that replaces Coil 3.5's
 * built-in `SkiaImageDecoder`. Coil's `Bitmap.makeFromImage` draws with
 * `SamplingMode.DEFAULT` (`FilterMode.NEAREST`, `MipmapMode.NONE`), which
 * nearest-neighbor point-samples every downscaled group icon, avatar, sticker,
 * and posted photo.
 *
 * Uses [SMOOTH_DOWNSCALE_SAMPLING] with `strict = false` for downscales (clean
 * trilinear mipmaps at any ratio) and [SamplingMode.MITCHELL] for upscales.
 */
class SmoothSkiaImageDecoder(
    private val source: ImageSource,
    private val options: Options,
) : Decoder {
    override suspend fun decode(): DecodeResult {
        val bytes = source.source().use { it.readByteArray() }
        val src = Image.makeFromEncoded(bytes)
        val bitmap: Bitmap
        val isSampled: Boolean
        try {
            val srcW = src.width
            val srcH = src.height
            require(srcW > 0 && srcH > 0) { "Decoded image has non-positive dimensions: ${srcW}x$srcH" }
            val (outW, outH) = computeDecodedDimensions(srcW, srcH, options)
            bitmap = Bitmap()
            try {
                require(bitmap.allocN32Pixels(outW, outH)) {
                    "Failed to allocate Skia bitmap (${outW}x$outH)"
                }
                val canvas = Canvas(bitmap)
                try {
                    when {
                        outW == srcW && outH == srcH -> canvas.drawImage(src, 0f, 0f)
                        outW < srcW || outH < srcH -> canvas.drawImageRect(
                            image = src,
                            src = Rect.makeWH(srcW.toFloat(), srcH.toFloat()),
                            dst = Rect.makeWH(outW.toFloat(), outH.toFloat()),
                            samplingMode = SMOOTH_DOWNSCALE_SAMPLING,
                            paint = null,
                            strict = false,
                        )
                        else -> canvas.drawImageRect(
                            image = src,
                            src = Rect.makeWH(srcW.toFloat(), srcH.toFloat()),
                            dst = Rect.makeWH(outW.toFloat(), outH.toFloat()),
                            samplingMode = SamplingMode.MITCHELL,
                            paint = null,
                            strict = true,
                        )
                    }
                } finally {
                    canvas.close()
                }
                bitmap.setImmutable()
            } catch (t: Throwable) {
                bitmap.close()
                throw t
            }
            isSampled = outW < srcW || outH < srcH
        } finally {
            src.close()
        }
        return DecodeResult(image = bitmap.asImage(), isSampled = isSampled)
    }

    class Factory : Decoder.Factory {
        override fun create(result: SourceFetchResult, options: Options, imageLoader: ImageLoader): Decoder =
            SmoothSkiaImageDecoder(result.source, options)
    }
}

internal data class AnimatedTargetSize(
    val width: Int,
    val height: Int,
    /** True only when shrunk for the caller's requested [Size] (not solely for [MAX_ANIMATED_DIM]). */
    val isSampled: Boolean,
)

/**
 * Compute output frame dimensions respecting Coil's [scale] (so `ContentScale.Crop`
 * / [Scale.FILL] covers its slot instead of shrinking and stretching) and capped
 * at [maxDim], never upscaling.
 */
internal fun targetAnimatedDimensions(
    width: Int,
    height: Int,
    requested: Size,
    scale: Scale = Scale.FIT,
    maxDim: Int = MAX_ANIMATED_DIM,
): AnimatedTargetSize {
    if (width <= 0 || height <= 0) return AnimatedTargetSize(width, height, isSampled = false)
    val dstW = requested.width.pxOrElse { width }
    val dstH = requested.height.pxOrElse { height }
    val reqMult = DecodeUtils.computeSizeMultiplier(width, height, dstW, dstH, scale).coerceAtMost(1.0)
    val capMult = minOf(1.0, maxDim.toDouble() / width.toDouble(), maxDim.toDouble() / height.toDouble())
    val mult = minOf(reqMult, capMult)
    if (mult >= 1.0) return AnimatedTargetSize(width, height, isSampled = false)
    val outW = (width * mult).toInt().coerceIn(1, width)
    val outH = (height * mult).toInt().coerceIn(1, height)
    val shrunkForRequest = reqMult < 1.0 && (outW < width || outH < height)
    return AnimatedTargetSize(outW, outH, isSampled = shrunkForRequest)
}

/**
 * A GIF or animated WebP through Skia's codec, decoded on demand one frame at
 * a time instead of pinning every frame in RAM up front. Frame 0 decodes
 * immediately for fast first paint; subsequent frames stream on [ioDispatcher]
 * while the image is actually being drawn, and working Skia buffers are closed
 * as soon as it scrolls off-screen.
 */
class SkiaGifDecoder(
    private val source: ImageSource,
    private val requestedSize: Size = Size.ORIGINAL,
    private val scale: Scale = Scale.FIT,
    private val maxDim: Int = MAX_ANIMATED_DIM,
) : Decoder {
    override suspend fun decode(): DecodeResult {
        val bytes = source.source().use { it.readByteArray() }
        val data = Data.makeFromBytes(bytes)
        val codec = Codec.makeFromData(data)
        try {
            val info = codec.imageInfo
            val count = codec.frameCount.coerceAtLeast(1)
            val target = targetAnimatedDimensions(info.width, info.height, requestedSize, scale, maxDim)
            val outW = target.width
            val outH = target.height
            val scaled = outW != info.width || outH != info.height
            val outInfo = if (scaled) info.withWidthHeight(outW, outH) else info

            val frame0Full = Bitmap().also { it.allocPixels(info) }
            var closeFrame0 = true
            try {
                codec.readPixels(frame0Full, 0)
                frame0Full.setImmutable()
                if (count == 1) {
                    val bmp = if (scaled) {
                        scaleBitmap(frame0Full, info.width, info.height, outInfo, outW, outH).also { it.setImmutable() }
                    } else {
                        closeFrame0 = false
                        frame0Full
                    }
                    return DecodeResult(bmp.asImage(), isSampled = target.isSampled)
                }
                val frame0Image = if (scaled) {
                    scaleBitmapToImage(frame0Full, info.width, info.height, outInfo, outW, outH)
                } else {
                    Image.makeFromBitmap(frame0Full)
                }
                val framesInfo = codec.framesInfo
                val delays = IntArray(count) { i -> framesInfo[i].duration.let { if (it <= 10) 100 else it } }
                val requiredFrames = IntArray(count) { i -> framesInfo.getOrNull(i)?.requiredFrame ?: -1 }
                return DecodeResult(
                    AnimatedSkiaImage(
                        encodedBytes = bytes,
                        frame0 = frame0Image,
                        delaysMs = delays,
                        requiredFrames = requiredFrames,
                        outWidth = outW,
                        outHeight = outH,
                    ),
                    isSampled = target.isSampled,
                )
            } finally {
                if (closeFrame0) frame0Full.close()
            }
        } finally {
            codec.close()
            data.close()
        }
    }

    /** GIFs and animated WebPs, by header; every other picture goes to Coil's own decoder. */
    class Factory(private val maxDim: Int = MAX_ANIMATED_DIM) : Decoder.Factory {
        override fun create(result: SourceFetchResult, options: Options, imageLoader: ImageLoader): Decoder? {
            if (options.extras[ANIMATE_IMAGE_EXTRA] == false) return null
            val head = result.source.source().peek()
            val isGif = head.rangeEquals(0, GIF87) || head.rangeEquals(0, GIF89)
            val isAnimWebp = head.rangeEquals(0, RIFF) && head.rangeEquals(8, WEBP) &&
                head.rangeEquals(12, VP8X) && head.request(21) &&
                (head.buffer[20].toInt() and 0x02) != 0
            return if (isGif || isAnimWebp) SkiaGifDecoder(result.source, options.size, options.scale, maxDim) else null
        }
    }
}

private fun scaleBitmap(
    src: Bitmap,
    srcW: Int,
    srcH: Int,
    dstInfo: org.jetbrains.skia.ImageInfo,
    dstW: Int,
    dstH: Int,
): Bitmap {
    val small = Bitmap().also { it.allocPixels(dstInfo) }
    val srcImg = Image.makeFromBitmap(src)
    val c = Canvas(small)
    try {
        c.drawImageRect(
            image = srcImg,
            src = Rect.makeWH(srcW.toFloat(), srcH.toFloat()),
            dst = Rect.makeWH(dstW.toFloat(), dstH.toFloat()),
            samplingMode = SMOOTH_DOWNSCALE_SAMPLING,
            paint = null,
            strict = false,
        )
    } finally {
        c.close()
        srcImg.close()
    }
    return small
}

private fun scaleBitmapToImage(
    src: Bitmap,
    srcW: Int,
    srcH: Int,
    dstInfo: org.jetbrains.skia.ImageInfo,
    dstW: Int,
    dstH: Int,
): Image {
    val small = scaleBitmap(src, srcW, srcH, dstInfo, dstW, dstH)
    small.setImmutable()
    return try {
        Image.makeFromBitmap(small)
    } finally {
        small.close()
    }
}

/**
 * Streaming GIF / animated WebP drawn by Coil's painter: keeps only the
 * compressed bytes and the currently displayed frame (plus 1-2 scratch bitmaps
 * while actively ticking), so animated stickers use ~1 MB instead of 24-64 MB
 * and never evict avatars/photos from Coil's memory cache.
 *
 * The frame state is read on the main thread during [draw]; frame decoding
 * runs off the main thread on [ioDispatcher], and working Skia resources close
 * shortly after the last draw (scrolled off-screen or closed).
 */
class AnimatedSkiaImage(
    private val encodedBytes: ByteArray,
    private val frame0: Image,
    private val delaysMs: IntArray,
    private val requiredFrames: IntArray,
    private val outWidth: Int,
    private val outHeight: Int,
) : coil3.Image {
    override val width: Int get() = outWidth
    override val height: Int get() = outHeight
    override val shareable: Boolean get() = true

    /** Compressed payload + at most 2 active decoded output frames. */
    override val size: Long = encodedBytes.size.toLong() + outWidth.toLong() * outHeight * 4L * 2L

    private val drawRect = Rect.makeWH(outWidth.toFloat(), outHeight.toFloat())
    private val currentImage = mutableStateOf(frame0)
    private val frame = mutableIntStateOf(0)

    /** Which frame is drawn: read by a test. */
    val frameIndex: Int get() = frame.intValue
    private var lastDrawMs = 0L
    private var ticking = false
    private var broken = false

    override fun draw(canvas: Canvas) {
        lastDrawMs = nowMs()
        if (!ticking && !broken) tick()
        canvas.drawImageRect(
            image = currentImage.value,
            src = drawRect,
            dst = drawRect,
            samplingMode = SMOOTH_DOWNSCALE_SAMPLING,
            paint = null,
            strict = false,
        )
    }

    // On the main thread, as drawing is: the flags need no lock.
    private fun tick() {
        ticking = true
        clock.launch {
            val count = delaysMs.size
            val lastNeededBy = IntArray(count) { -1 }
            for (i in 0 until count) {
                val req = requiredFrames[i]
                if (req in 0 until i && i > lastNeededBy[req]) lastNeededBy[req] = i
            }
            var prevDisplayed: Image? = null
            var session: FrameStreamSession? = null
            try {
                session = withContext(ioDispatcher) {
                    FrameStreamSession(encodedBytes, outWidth, outHeight, requiredFrames, lastNeededBy)
                }
                var next = if (frame.intValue == 0) 1 % count else 0
                if (next == 1 && lastNeededBy[0] > 0) {
                    withContext(ioDispatcher) { session.seedFrame0() }
                }
                while (true) {
                    val waitMs = delaysMs[frame.intValue].toLong()
                    delay(waitMs)
                    val idleBudget = maxOf(IDLE_STOP_MS, waitMs + IDLE_STOP_MS)
                    if (nowMs() - lastDrawMs >= idleBudget) break

                    val nextImg = if (next == 0) {
                        withContext(ioDispatcher) {
                            session.resetLoop()
                            if (lastNeededBy[0] > 0) session.seedFrame0()
                        }
                        frame0
                    } else {
                        withContext(ioDispatcher) { session.decodeFrame(next) }
                    }

                    val outgoing = prevDisplayed
                    prevDisplayed = currentImage.value.takeIf { it !== frame0 }
                    currentImage.value = nextImg
                    frame.intValue = next
                    outgoing?.close()

                    next = (next + 1) % count
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // Latch so a corrupt stream doesn't respawn Codec on every redraw.
                broken = true
            } finally {
                prevDisplayed?.close()
                session?.close()
                ticking = false
            }
        }
    }

    private companion object {
        val clock = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        const val IDLE_STOP_MS = 200L
    }
}

/**
 * Single-playback Skia Codec + minimal native-resolution dependency cache.
 * All methods are invoked sequentially on [ioDispatcher] from one [AnimatedSkiaImage.tick]
 * coroutine, then closed immediately when playback pauses.
 */
internal class FrameStreamSession(
    encodedBytes: ByteArray,
    private val outW: Int,
    private val outH: Int,
    private val requiredFrames: IntArray,
    private val lastNeededBy: IntArray,
) {
    private val data = Data.makeFromBytes(encodedBytes)
    private val codec = Codec.makeFromData(data)
    private val info = codec.imageInfo
    private val scaled = outW != info.width || outH != info.height
    private val outInfo = if (scaled) info.withWidthHeight(outW, outH) else info
    private val fullCache = HashMap<Int, Bitmap>()

    fun seedFrame0() {
        if (0 in fullCache) return
        val full = Bitmap().also { it.allocPixels(info) }
        codec.readPixels(full, 0)
        full.setImmutable()
        fullCache[0] = full
    }

    fun resetLoop() {
        fullCache.values.forEach { it.close() }
        fullCache.clear()
    }

    fun decodeFrame(index: Int): Image {
        val full = Bitmap().also { it.allocPixels(info) }
        val req = requiredFrames[index]
        if (req in 0 until index) {
            val prev = fullCache[req]
            if (prev != null) {
                val prevImg = Image.makeFromBitmap(prev)
                val c = Canvas(full)
                try {
                    c.drawImage(prevImg, 0f, 0f)
                } finally {
                    c.close()
                    prevImg.close()
                }
            }
            codec.readPixels(full, index, req)
        } else {
            codec.readPixels(full, index)
        }
        full.setImmutable()

        val outImg = if (scaled) {
            scaleBitmapToImage(full, info.width, info.height, outInfo, outW, outH)
        } else {
            Image.makeFromBitmap(full)
        }

        if (lastNeededBy[index] > index) {
            fullCache[index] = full
        } else {
            full.close()
        }
        val iter = fullCache.entries.iterator()
        while (iter.hasNext()) {
            val entry = iter.next()
            if (lastNeededBy[entry.key] <= index) {
                entry.value.close()
                iter.remove()
            }
        }
        return outImg
    }

    fun close() {
        resetLoop()
        codec.close()
        data.close()
    }
}

/** Max width/height for a single streamed animated frame when Size.ORIGINAL is requested. */
const val MAX_ANIMATED_DIM = 1024

private val GIF87 = "GIF87a".encodeUtf8()
private val GIF89 = "GIF89a".encodeUtf8()
private val RIFF = "RIFF".encodeUtf8()
private val WEBP = "WEBP".encodeUtf8()
private val VP8X = "VP8X".encodeUtf8()
