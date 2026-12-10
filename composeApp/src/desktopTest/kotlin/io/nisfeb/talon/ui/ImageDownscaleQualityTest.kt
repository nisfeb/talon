package io.nisfeb.talon.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import coil3.BitmapImage
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.SourceFetchResult
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.Options
import coil3.request.SuccessResult
import coil3.size.Precision
import coil3.size.Scale
import coil3.size.Size
import io.nisfeb.talon.ui.screens.ImageViewerScreen
import io.nisfeb.talon.ui.screens.ReactionChip
import io.nisfeb.talon.ui.theme.TalonTheme
import io.nisfeb.talon.urbit.StoryPart
import io.nisfeb.talon.urbit.encodeStickerReaction
import io.nisfeb.talon.util.resizeStaticStickerImage
import kotlinx.coroutines.runBlocking
import okio.Buffer
import okio.FileSystem
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect
import java.io.ByteArrayOutputStream
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Verifies smooth anti-aliased image downscaling end to end:
 * - Static images through [talonImageLoader] ([SmoothSkiaImageDecoder]) use
 *   trilinear mipmaps instead of Coil 3.5's nearest-neighbor `SamplingMode.DEFAULT`.
 * - Animated GIFs through [SkiaGifDecoder] use trilinear mipmaps on both frame 0
 *   and streamed frames.
 * - Static sticker prep ([resizeStaticStickerImage]) uses mipmaps when shrinking >2x.
 * - Group icons ([Avatar]), posted images ([StoryRenderer]), and tiny sticker
 *   reaction chips ([ReactionChip]) render smoothly even after the same URL was
 *   cached at `Size.ORIGINAL` in [ImageViewerScreen] or at 168dp in chat.
 */
@OptIn(ExperimentalTestApi::class, coil3.annotation.DelicateCoilApi::class)
class ImageDownscaleQualityTest {

    @AfterTest
    fun reset() = SingletonImageLoader.reset()

    private fun checkerPng(dim: Int, tile: Int = 2): ByteArray {
        val bmp = Bitmap().apply { allocN32Pixels(dim, dim) }
        val c = Canvas(bmp)
        val white = Paint().apply { color = 0xFFFFFFFF.toInt() }
        val black = Paint().apply { color = 0xFF000000.toInt() }
        for (y in 0 until dim) {
            for (x in 0 until dim) {
                val isWhite = ((x / tile) + (y / tile)) % 2 == 0
                c.drawRect(Rect.makeXYWH(x.toFloat(), y.toFloat(), 1f, 1f), if (isWhite) white else black)
            }
        }
        c.close(); white.close(); black.close()
        bmp.setImmutable()
        val img = Image.makeFromBitmap(bmp)
        return try {
            img.encodeToData(EncodedImageFormat.PNG, 100)!!.bytes
        } finally {
            img.close()
            bmp.close()
        }
    }

    private fun diagonalEdgePng(dim: Int): ByteArray {
        val bmp = Bitmap().apply { allocN32Pixels(dim, dim) }
        val c = Canvas(bmp)
        val black = Paint().apply { color = 0xFF000000.toInt() }
        val white = Paint().apply { color = 0xFFFFFFFF.toInt() }
        c.drawRect(Rect.makeWH(dim.toFloat(), dim.toFloat()), black)
        for (y in 0 until dim) {
            c.drawRect(Rect.makeXYWH(y.toFloat(), y.toFloat(), (dim - y).toFloat(), 1f), white)
        }
        c.close(); black.close(); white.close()
        bmp.setImmutable()
        val img = Image.makeFromBitmap(bmp)
        return try {
            img.encodeToData(EncodedImageFormat.PNG, 100)!!.bytes
        } finally {
            img.close()
            bmp.close()
        }
    }

    /** Minimal valid 2-frame GIF89a with a 2px black/white checkerboard (phase-flipped on frame 1). */
    private fun checkerGif(dim: Int, tile: Int = 2): ByteArray {
        val out = ByteArrayOutputStream()
        fun u16(v: Int) { out.write(v and 0xFF); out.write((v ushr 8) and 0xFF) }
        out.write("GIF89a".toByteArray())
        u16(dim); u16(dim)
        out.write(0x80) // GCT flag, 2 colors (black, white)
        out.write(0); out.write(0)
        out.write(byteArrayOf(0x00, 0x00, 0x00, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte()))
        // NETSCAPE2.0 loop
        out.write(byteArrayOf(0x21, 0xFF.toByte(), 0x0B))
        out.write("NETSCAPE2.0".toByteArray())
        out.write(byteArrayOf(0x03, 0x01, 0x00, 0x00, 0x00))

        fun addFrame(phase: Int) {
            out.write(byteArrayOf(0x21, 0xF9.toByte(), 0x04, 0x04))
            u16(5)
            out.write(byteArrayOf(0x00, 0x00))
            out.write(0x2C)
            u16(0); u16(0); u16(dim); u16(dim)
            out.write(0x00)
            // Uncompressed 8-bit LZW (minCodeSize=7, clear=128, eoi=129) in chunks of <= 120 pixels.
            out.write(7)
            val total = dim * dim
            var idx = 0
            while (idx < total) {
                val chunk = minOf(120, total - idx)
                val isLast = idx + chunk == total
                out.write(chunk + 1 + if (isLast) 1 else 0)
                out.write(128) // clear code resets code width to 8 bits
                for (k in 0 until chunk) {
                    val p = idx + k
                    val x = p % dim
                    val y = p / dim
                    val color = (((x / tile) + (y / tile) + phase) % 2)
                    out.write(color)
                }
                if (isLast) out.write(129) // EOI
                idx += chunk
            }
            out.write(0x00)
        }
        addFrame(0)
        addFrame(1)
        out.write(0x3B)
        return out.toByteArray()
    }

    private fun interiorRedStats(bmp: Bitmap, margin: Int = 3): Triple<Int, Int, Double> {
        var minR = 255
        var maxR = 0
        var sumR = 0L
        var n = 0
        for (y in margin until bmp.height - margin) {
            for (x in margin until bmp.width - margin) {
                val r = (bmp.getColor(x, y) ushr 16) and 0xFF
                if (r < minR) minR = r
                if (r > maxR) maxR = r
                sumR += r
                n++
            }
        }
        return Triple(minR, maxR, sumR.toDouble() / n)
    }

    @Test
    fun `SmoothSkiaImageDecoder downscales static images with trilinear mipmaps without aliasing`() {
        runBlocking {
            val loader = talonImageLoader(PlatformContext.INSTANCE)
            val png = checkerPng(300, tile = 2)
            val res = loader.execute(
                ImageRequest.Builder(PlatformContext.INSTANCE)
                    .data(png)
                    .size(Size(37, 37))
                    .scale(Scale.FIT)
                    .build(),
            )
            val success = assertIs<SuccessResult>(res)
            val bmp = assertIs<BitmapImage>(success.image).bitmap
            assertEquals(37, bmp.width)
            assertEquals(37, bmp.height)
            val (minR, maxR, avgR) = interiorRedStats(bmp)
            assertTrue(
                maxR - minR <= 8 && avgR in 115.0..140.0,
                "Expected smooth ~127 gray with no aliasing, got min=$minR max=$maxR avg=$avgR",
            )
        }
    }

    @Test
    fun `SmoothSkiaImageDecoder produces antialiased gray pixels along a downscaled diagonal edge`() {
        runBlocking {
            val loader = talonImageLoader(PlatformContext.INSTANCE)
            val png = diagonalEdgePng(300)
            val res = loader.execute(
                ImageRequest.Builder(PlatformContext.INSTANCE)
                    .data(png)
                    .size(Size(40, 40))
                    .scale(Scale.FIT)
                    .build(),
            )
            val bmp = assertIs<BitmapImage>(assertIs<SuccessResult>(res).image).bitmap
            var grayTransitions = 0
            for (y in 2 until bmp.height - 2) {
                for (x in 2 until bmp.width - 2) {
                    val r = (bmp.getColor(x, y) ushr 16) and 0xFF
                    if (r in 20..235) grayTransitions++
                }
            }
            assertTrue(
                grayTransitions >= 25,
                "Diagonal edge should have smooth antialiased gray pixels, found only $grayTransitions",
            )
        }
    }

    @Test
    fun `SmoothSkiaImageDecoder preserves 1 to 1 original, upscales cleanly under EXACT, and rejects corrupt bytes`() {
        runBlocking {
            val loader = talonImageLoader(PlatformContext.INSTANCE)
            val png = checkerPng(32, tile = 2)

            // 1:1 original
            val orig = assertIs<SuccessResult>(
                loader.execute(
                    ImageRequest.Builder(PlatformContext.INSTANCE)
                        .data(png)
                        .size(Size.ORIGINAL)
                        .build(),
                ),
            )
            assertFalse(orig.isSampled)
            val origBmp = assertIs<BitmapImage>(orig.image).bitmap
            assertEquals(32, origBmp.width)
            assertEquals(32, origBmp.height)
            assertEquals(0xFF, (origBmp.getColor(0, 0) ushr 16) and 0xFF)
            assertEquals(0x00, (origBmp.getColor(2, 0) ushr 16) and 0xFF)

            // Exact upscale
            val up = assertIs<SuccessResult>(
                loader.execute(
                    ImageRequest.Builder(PlatformContext.INSTANCE)
                        .data(png)
                        .size(Size(64, 64))
                        .precision(Precision.EXACT)
                        .build(),
                ),
            )
            assertFalse(up.isSampled)
            val upBmp = assertIs<BitmapImage>(up.image).bitmap
            assertEquals(64, upBmp.width)
            assertEquals(64, upBmp.height)

            // Corrupt bytes -> ErrorResult (no crash)
        val bad = loader.execute(
            ImageRequest.Builder(PlatformContext.INSTANCE)
                .data("not an image".toByteArray())
                .size(Size(32, 32))
                .build(),
        )
        assertIs<ErrorResult>(bad)
        }
    }

    @Test
    fun `computeDecodedDimensions respects Scale, Precision, Size ORIGINAL, and clamps extreme aspect ratios`() {
        assertEquals(
            100 to 50,
            computeDecodedDimensions(400, 200, Options(PlatformContext.INSTANCE, size = Size(100, 100), scale = Scale.FIT)),
        )
        assertEquals(
            200 to 100,
            computeDecodedDimensions(400, 200, Options(PlatformContext.INSTANCE, size = Size(100, 100), scale = Scale.FILL)),
        )
        assertEquals(
            64 to 64,
            computeDecodedDimensions(64, 64, Options(PlatformContext.INSTANCE, size = Size(128, 128), precision = Precision.INEXACT)),
        )
        assertEquals(
            128 to 128,
            computeDecodedDimensions(64, 64, Options(PlatformContext.INSTANCE, size = Size(128, 128), precision = Precision.EXACT)),
        )
        assertEquals(
            512 to 256,
            computeDecodedDimensions(512, 256, Options(PlatformContext.INSTANCE, size = Size.ORIGINAL)),
        )
        // Extreme aspect ratio (4000x2 -> 40x40) clamps height to >= 1 instead of 0.
        assertEquals(
            40 to 1,
            computeDecodedDimensions(4000, 2, Options(PlatformContext.INSTANCE, size = Size(40, 40), scale = Scale.FIT)),
        )
    }

    @Test
    fun `SkiaGifDecoder downscales animated GIF frames with trilinear mipmaps`() {
        runBlocking {
            val gif = checkerGif(300, tile = 2)
            val loader = talonImageLoader(PlatformContext.INSTANCE)
            val fetched = SourceFetchResult(ImageSource(Buffer().write(gif), FileSystem.SYSTEM), null, DataSource.NETWORK)
            val res = assertNotNull(
                SkiaGifDecoder.Factory()
                    .create(fetched, Options(PlatformContext.INSTANCE, size = Size(37, 37), scale = Scale.FIT), loader)!!
                    .decode(),
            )
            val anim = assertIs<AnimatedSkiaImage>(res.image)
            assertTrue(res.isSampled)
            assertEquals(37, anim.width)
            assertEquals(37, anim.height)

            // Check frame 0 via AnimatedSkiaImage.draw
            val f0Bmp = Bitmap().apply { allocN32Pixels(37, 37) }
            Canvas(f0Bmp).use { anim.draw(it) }
            val (min0, max0, avg0) = interiorRedStats(f0Bmp)
            f0Bmp.close()
            assertTrue(
                max0 - min0 <= 8 && avg0 in 115.0..140.0,
                "Animated frame 0 must be mipmapped ~127 gray, got min=$min0 max=$max0 avg=$avg0",
            )

            // Check streamed frame 1 via FrameStreamSession
            val session = FrameStreamSession(gif, 37, 37, intArrayOf(-1, -1), intArrayOf(-1, -1))
            try {
                val f1Img = session.decodeFrame(1)
                val f1Bmp = Bitmap().apply { allocN32Pixels(37, 37) }
                try {
                    Canvas(f1Bmp).use { it.drawImage(f1Img, 0f, 0f) }
                    val (min1, max1, avg1) = interiorRedStats(f1Bmp)
                    assertTrue(
                        max1 - min1 <= 8 && avg1 in 115.0..140.0,
                        "Animated frame 1 must be mipmapped ~127 gray, got min=$min1 max=$max1 avg=$avg1",
                    )
                } finally {
                    f1Bmp.close()
                    f1Img.close()
                }
            } finally {
                session.close()
            }
        }
    }

    @Test
    fun `resizeStaticStickerImage downscales large images without aliasing`() {
        val png = checkerPng(600, tile = 2)
        val resized = assertNotNull(resizeStaticStickerImage(png, "image/png", maxDim = 74))
        val img = Image.makeFromEncoded(resized.first)
        val bmp = Bitmap().apply { allocN32Pixels(img.width, img.height) }
        try {
            Canvas(bmp).use { it.drawImage(img, 0f, 0f) }
            val (minR, maxR, avgR) = interiorRedStats(bmp)
            assertTrue(
                maxR - minR <= 16 && avgR in 110.0..145.0,
                "Resized sticker must be smoothly anti-aliased ~127 gray, got min=$minR max=$maxR avg=$avgR",
            )
        } finally {
            bmp.close()
            img.close()
        }
    }

    @Test
    fun `Avatar, StoryRenderer, and ReactionChip render smoothly without aliasing even after viewer or chat cache`() {
        val png = checkerPng(800, tile = 1)
        val url = "https://cdn.example.test/icon.png"
        val loader = talonImageLoader(
            context = PlatformContext.INSTANCE,
            extraComponents = {
                add(
                    coil3.fetch.Fetcher.Factory<coil3.Uri> { data, _, _ ->
                        if (data.toString() == url) {
                            coil3.fetch.Fetcher {
                                SourceFetchResult(
                                    source = ImageSource(Buffer().write(png), FileSystem.SYSTEM),
                                    mimeType = "image/png",
                                    dataSource = DataSource.NETWORK,
                                )
                            }
                        } else null
                    },
                )
            },
        )
        SingletonImageLoader.setUnsafe(loader)
        val showViewer = mutableStateOf(true)
        runComposeUiTest {
            setContent {
                CompositionLocalProvider(LocalDensity provides Density(1f)) {
                    TalonTheme(darkTheme = false) {
                        if (showViewer.value) {
                            // First load the URL at Size.ORIGINAL in ImageViewerScreen.
                            ImageViewerScreen(listOf(url), onClose = {})
                        } else {
                            Column {
                                Avatar(
                                    label = "Group",
                                    url = url,
                                    size = 40.dp,
                                    modifier = Modifier.testTag("group-avatar"),
                                )
                                androidx.compose.foundation.layout.Box(Modifier.testTag("posted-image")) {
                                    StoryRenderer(
                                        parts = listOf(StoryPart.Image(src = url, width = 800, height = 800, alt = "photo")),
                                        onLinkTap = {},
                                        onImageTap = {},
                                    )
                                }
                                StoryRenderer(
                                    parts = listOf(
                                        StoryPart.Sticker(
                                            src = url,
                                            width = 800,
                                            height = 800,
                                            emoji = "😀",
                                            packRef = null,
                                            packTitle = "Test",
                                            stickerId = "s1",
                                        ),
                                    ),
                                    onLinkTap = {},
                                    onImageTap = {},
                                )
                                androidx.compose.foundation.layout.Box(Modifier.testTag("sticker-chip")) {
                                    ReactionChip(
                                        emoji = encodeStickerReaction("😀", url, "", "Test", "s1"),
                                        count = 1,
                                        mine = false,
                                        reactors = "You",
                                        onClick = {},
                                        onLongClick = {},
                                    )
                                }
                            }
                        }
                    }
                }
            }
            // Wait for ImageViewerScreen to finish loading & caching url#original.
            waitUntil(timeoutMillis = 10_000) {
                val pm = onNodeWithTag("viewer-image", useUnmergedTree = true).captureToImage().toPixelMap()
                var anyLit = false
                for (dx in -4..4) {
                    val c = pm[(pm.width / 2 + dx).coerceIn(0, pm.width - 1), pm.height / 2]
                    if (c.red > 0.05f || c.green > 0.05f || c.blue > 0.05f) {
                        anyLit = true
                        break
                    }
                }
                anyLit
            }

            // Switch to Avatar + posted image + 168dp chat sticker + 24dp reaction chip using the same URL.
            showViewer.value = false
            waitForIdle()

            // Group icon Avatar (40dp) must settle to smooth mid-gray (~127) in its interior.
            var lastAvatarDebug = ""
            try {
                waitUntil(timeoutMillis = 5_000) {
                    val pm = onNodeWithTag("group-avatar", useUnmergedTree = true).captureToImage().toPixelMap()
                    var minR = 255
                    var maxR = 0
                    var sumR = 0L
                    var n = 0
                    val inset = pm.width / 4
                    for (y in inset until pm.height - inset) {
                        for (x in inset until pm.width - inset) {
                            val r = (pm[x, y].red * 255f).toInt()
                            if (r < minR) minR = r
                            if (r > maxR) maxR = r
                            sumR += r
                            n++
                        }
                    }
                    val center = pm[pm.width / 2, pm.height / 2]
                    lastAvatarDebug = "size=${pm.width}x${pm.height} minR=$minR maxR=$maxR avgR=${if (n > 0) sumR.toDouble() / n else -1.0} center=$center"
                    n > 0 && (maxR - minR) <= 12 && (sumR.toDouble() / n) in 110.0..145.0
                }
            } catch (e: Throwable) {
                throw AssertionError("group-avatar failed: $lastAvatarDebug", e)
            }

            // Posted image (320dp from 600px) must also settle to smooth mid-gray (not poisoned by viewer's Size.ORIGINAL).
            waitUntil(timeoutMillis = 10_000) {
                val pm = onNodeWithTag("posted-image", useUnmergedTree = true).captureToImage().toPixelMap()
                var minR = 255
                var maxR = 0
                var sumR = 0L
                var n = 0
                val inset = pm.width / 4
                for (y in inset until pm.height - inset) {
                    for (x in inset until pm.width - inset) {
                        val r = (pm[x, y].red * 255f).toInt()
                        if (r < minR) minR = r
                        if (r > maxR) maxR = r
                        sumR += r
                        n++
                    }
                }
                n > 0 && (maxR - minR) <= 12 && (sumR.toDouble() / n) in 110.0..145.0
            }

            // ReactionChip (24dp) must also settle to smooth mid-gray (not 7x-aliased from the 168dp sticker).
            waitUntil(timeoutMillis = 10_000) {
                val pm = onNodeWithTag("sticker-chip", useUnmergedTree = true).captureToImage().toPixelMap()
                var smoothMidGray = 0
                var aliasedExtremes = 0
                val cy = pm.height / 2
                for (x in 10 until minOf(30, pm.width - 6)) {
                    val c = pm[x, cy]
                    val r = (c.red * 255f).toInt()
                    val g = (c.green * 255f).toInt()
                    val b = (c.blue * 255f).toInt()
                    val isNeutral = kotlin.math.abs(r - g) <= 6 && kotlin.math.abs(g - b) <= 6
                    if (isNeutral && r in 110..145) smoothMidGray++
                    if (isNeutral && (r <= 10 || r >= 245)) aliasedExtremes++
                }
                smoothMidGray >= 12 && aliasedExtremes == 0
            }
        }
    }
}
