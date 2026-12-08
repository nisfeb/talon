package io.nisfeb.talon.ui

import androidx.compose.runtime.mutableIntStateOf
import coil3.ImageLoader
import coil3.asImage
import coil3.decode.DecodeResult
import coil3.decode.Decoder
import coil3.decode.ImageSource
import coil3.fetch.SourceFetchResult
import coil3.request.Options
import io.nisfeb.talon.util.nowMs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okio.ByteString.Companion.encodeUtf8
import okio.use
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.Codec
import org.jetbrains.skia.Data
import org.jetbrains.skia.Image
import org.jetbrains.skia.Rect
import org.jetbrains.skia.SamplingMode
import kotlin.math.sqrt

actual fun animatedImageDecoder(): Decoder.Factory? = SkiaGifDecoder.Factory()

/**
 * Compute output frame dimensions that keep all [frameCount] decoded RGBA
 * frames within [budgetBytes] instead of collapsing long/large animations
 * (e.g. 512×512 Telegram stickers at 30–60 fps) to a static frame 0.
 */
internal fun fitAnimatedDimensions(
    width: Int,
    height: Int,
    frameCount: Int,
    budgetBytes: Long = FRAME_BUDGET_BYTES,
): Pair<Int, Int> {
    if (width <= 0 || height <= 0 || frameCount <= 1) return width to height
    val total = frameCount.toLong() * width * height * 4L
    if (total <= budgetBytes) return width to height
    val scale = sqrt(budgetBytes.toDouble() / total.toDouble())
    val outW = (width * scale).toInt().coerceIn(1, width)
    val outH = (height * scale).toInt().coerceIn(1, height)
    return outW to outH
}

/**
 * A GIF or animated WebP through Skia's codec, every frame decoded once.
 * One frame is a still; animations whose full-resolution frames exceed
 * [budgetBytes] are scaled down proportionally so they still animate smoothly
 * within memory bounds. Composites delta/blended frames against [requiredFrame]
 * at native resolution before scaling so transparent animated WebP stickers
 * draw without flicker.
 */
class SkiaGifDecoder(
    private val source: ImageSource,
    private val budgetBytes: Long = FRAME_BUDGET_BYTES,
) : Decoder {
    override suspend fun decode(): DecodeResult {
        val bytes = source.source().use { it.readByteArray() }
        val codec = Codec.makeFromData(Data.makeFromBytes(bytes))
        val info = codec.imageInfo
        val count = codec.frameCount.coerceAtLeast(1)
        val (outW, outH) = fitAnimatedDimensions(info.width, info.height, count, budgetBytes)
        val scaled = outW != info.width || outH != info.height
        val outInfo = if (scaled) info.withWidthHeight(outW, outH) else info
        val framesInfo = codec.framesInfo
        val lastNeededBy = IntArray(count) { -1 }
        for (i in 0 until count) {
            val req = framesInfo.getOrNull(i)?.requiredFrame ?: -1
            if (req in 0 until i && i > lastNeededBy[req]) lastNeededBy[req] = i
        }

        val fullCache = HashMap<Int, Bitmap>()
        val frames = ArrayList<Image>(count)
        var singleBitmap: Bitmap? = null
        try {
            for (i in 0 until count) {
                val full = Bitmap().also { it.allocPixels(info) }
                val req = framesInfo.getOrNull(i)?.requiredFrame ?: -1
                if (req in 0 until i) {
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
                    codec.readPixels(full, i, req)
                } else {
                    codec.readPixels(full, i)
                }

                if (count == 1) {
                    singleBitmap = full
                } else {
                    val frameImg = if (scaled) {
                        val small = Bitmap().also { it.allocPixels(outInfo) }
                        val fullImg = Image.makeFromBitmap(full)
                        val c = Canvas(small)
                        try {
                            c.drawImageRect(
                                image = fullImg,
                                src = Rect.makeWH(info.width.toFloat(), info.height.toFloat()),
                                dst = Rect.makeWH(outW.toFloat(), outH.toFloat()),
                                samplingMode = SamplingMode.LINEAR,
                                paint = null,
                                strict = true,
                            )
                        } finally {
                            c.close()
                            fullImg.close()
                        }
                        Image.makeFromBitmap(small).also { small.close() }
                    } else {
                        Image.makeFromBitmap(full)
                    }
                    frames += frameImg
                    if (lastNeededBy[i] > i) {
                        fullCache[i] = full
                    } else {
                        full.close()
                    }
                    val iter = fullCache.entries.iterator()
                    while (iter.hasNext()) {
                        val entry = iter.next()
                        if (lastNeededBy[entry.key] <= i) {
                            entry.value.close()
                            iter.remove()
                        }
                    }
                }
            }
        } finally {
            fullCache.values.forEach { it.close() }
            fullCache.clear()
            codec.close()
        }

        if (count == 1) return DecodeResult(singleBitmap!!.asImage(), isSampled = false)
        val outFrameBytes = outW.toLong() * outH * 4L
        val delays = IntArray(count) { i -> framesInfo[i].duration.let { if (it <= 10) 100 else it } }
        return DecodeResult(AnimatedSkiaImage(frames, delays, outFrameBytes * count), isSampled = scaled)
    }

    /** GIFs and animated WebPs, by header; every other picture goes to Coil's own decoder. */
    class Factory(private val budgetBytes: Long = FRAME_BUDGET_BYTES) : Decoder.Factory {
        override fun create(result: SourceFetchResult, options: Options, imageLoader: ImageLoader): Decoder? {
            if (options.extras[ANIMATE_IMAGE_EXTRA] == false) return null
            val head = result.source.source().peek()
            val isGif = head.rangeEquals(0, GIF87) || head.rangeEquals(0, GIF89)
            val isAnimWebp = head.rangeEquals(0, RIFF) && head.rangeEquals(8, WEBP) &&
                head.rangeEquals(12, VP8X) && head.request(21) &&
                (head.buffer[20].toInt() and 0x02) != 0
            return if (isGif || isAnimWebp) SkiaGifDecoder(result.source, budgetBytes) else null
        }
    }
}

/**
 * A GIF's frames, drawn by Coil's painter: the frame is Compose state read
 * while drawing, so each step redraws the picture where it is shown. The
 * clock runs only while something draws it, and stops a second after the
 * last draw (scrolled off, the viewer closed).
 */
class AnimatedSkiaImage(
    private val frames: List<Image>,
    private val delaysMs: IntArray,
    override val size: Long,
) : coil3.Image {
    override val width: Int get() = frames[0].width
    override val height: Int get() = frames[0].height
    override val shareable: Boolean get() = true

    private val frame = mutableIntStateOf(0)

    /** Which frame is drawn: read by a test. */
    val frameIndex: Int get() = frame.intValue
    private var lastDrawMs = 0L
    private var ticking = false

    override fun draw(canvas: Canvas) {
        lastDrawMs = nowMs()
        if (!ticking) tick()
        canvas.drawImage(frames[frame.intValue], 0f, 0f)
    }

    // On the main thread, as drawing is: the flags need no lock.
    private fun tick() {
        ticking = true
        clock.launch {
            while (nowMs() - lastDrawMs < IDLE_STOP_MS) {
                delay(delaysMs[frame.intValue].toLong())
                frame.intValue = (frame.intValue + 1) % frames.size
            }
            ticking = false
        }
    }

    private companion object {
        val clock = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        const val IDLE_STOP_MS = 1_000L
    }
}

/** At most this much decoded frames per GIF: 64 MB, about 200 frames of 300 by 300. */
const val FRAME_BUDGET_BYTES = 64L * 1024 * 1024

private val GIF87 = "GIF87a".encodeUtf8()
private val GIF89 = "GIF89a".encodeUtf8()
private val RIFF = "RIFF".encodeUtf8()
private val WEBP = "WEBP".encodeUtf8()
private val VP8X = "VP8X".encodeUtf8()
