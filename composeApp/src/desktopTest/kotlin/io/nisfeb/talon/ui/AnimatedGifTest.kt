package io.nisfeb.talon.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import coil3.BitmapImage
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.SourceFetchResult
import coil3.request.Options
import io.nisfeb.talon.ui.screens.ImageViewerScreen
import kotlinx.coroutines.runBlocking
import okio.Buffer
import okio.FileSystem
import java.net.InetSocketAddress
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

/** GIFs move (a user's report, 2026-11-01: "GIFs don't play in lightbox preview", desktop). */
@OptIn(ExperimentalTestApi::class, coil3.annotation.DelicateCoilApi::class)
class AnimatedGifTest {
    private fun bytes(name: String) = javaClass.getResourceAsStream("/gif/$name")!!.readBytes()
    private val loader = talonImageLoader(PlatformContext.INSTANCE)

    private fun fetched(name: String) =
        SourceFetchResult(ImageSource(Buffer().write(bytes(name)), FileSystem.SYSTEM), null, DataSource.NETWORK)

    private fun decoded(name: String) = runBlocking {
        val r = fetched(name)
        animatedImageDecoder()!!.create(r, Options(PlatformContext.INSTANCE), loader)?.decode()?.image
    }

    @AfterTest
    fun reset() = SingletonImageLoader.reset()

    @Test
    fun `a GIF with frames decodes to its frames, at its size`() {
        val raw = bytes("two-frames.gif")
        val image = assertIs<AnimatedSkiaImage>(decoded("two-frames.gif"))
        assertEquals(40, image.width)
        assertEquals(30, image.height)
        assertEquals(raw.size.toLong() + 2L * 40 * 30 * 4, image.size)
    }

    @Test
    fun `a GIF of one frame is a still, and anything else is left to Coil`() {
        val still = assertIs<BitmapImage>(decoded("one-frame.gif"))
        kotlin.test.assertFalse(still.bitmap.isClosed)
        assertNull(decoded("still.png"), "not a GIF: Coil's own decoder takes it")
    }

    @Test
    fun `animations respect Scale FIT and FILL and report isSampled accurately`() {
        // 256x256 sticker rendered in a 24dp reaction chip at 3x density (72x72px).
        assertEquals(AnimatedTargetSize(72, 72, isSampled = true), targetAnimatedDimensions(256, 256, coil3.size.Size(72, 72), coil3.size.Scale.FIT))
        // Scale.FILL (ContentScale.Crop) covers a 100x100 square with 200x100, not 100x50.
        assertEquals(AnimatedTargetSize(200, 100, isSampled = true), targetAnimatedDimensions(400, 200, coil3.size.Size(100, 100), coil3.size.Scale.FILL))
        assertEquals(AnimatedTargetSize(100, 50, isSampled = true), targetAnimatedDimensions(400, 200, coil3.size.Size(100, 100), coil3.size.Scale.FIT))
        // Never upscales when target is larger than source.
        assertEquals(AnimatedTargetSize(256, 256, isSampled = false), targetAnimatedDimensions(256, 256, coil3.size.Size(512, 512), coil3.size.Scale.FIT))
        // Capping an oversize Size.ORIGINAL at MAX_ANIMATED_DIM reports isSampled = false so the viewer hits cache.
        assertEquals(AnimatedTargetSize(1024, 768, isSampled = false), targetAnimatedDimensions(2048, 1536, coil3.size.Size.ORIGINAL, coil3.size.Scale.FIT))

        // End-to-end SkiaGifDecoder decode under Scale.FILL covers a 20x20 box with 26x20 (from 40x30).
        val r = fetched("two-frames.gif")
        val fillOpts = Options(PlatformContext.INSTANCE, size = coil3.size.Size(20, 20), scale = coil3.size.Scale.FILL)
        val fillRes = runBlocking {
            SkiaGifDecoder.Factory()
                .create(r, fillOpts, loader)!!
                .decode()!!
        }
        val fillImg = assertIs<AnimatedSkiaImage>(fillRes.image)
        kotlin.test.assertTrue(fillRes.isSampled)
        assertEquals(26, fillImg.width)
        assertEquals(20, fillImg.height)
    }

    /**
     * Minimal valid 3-frame delta GIF89a (12x4):
     *  - Frame 0 (0..12, DISPOSE_NONE): all Red
     *  - Frame 1 (4..8,  DISPOSE_NONE): middle strip Blue  (requiredFrame = 0)
     *  - Frame 2 (8..12, DISPOSE_NONE): right strip  Green (requiredFrame = 1)
     */
    private fun deltaThreeFrameGif(delayCs: Int = 4): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        fun u16(v: Int) { out.write(v and 0xFF); out.write((v ushr 8) and 0xFF) }
        // Header + Logical Screen Descriptor (12x4, 4-color GCT)
        out.write("GIF89a".toByteArray())
        u16(12); u16(4)
        out.write(0x91) // GCT flag, color res=1, size=1 (4 colors)
        out.write(0); out.write(0)
        // Global Color Table: 0=Red, 1=Blue, 2=Green, 3=Black
        out.write(byteArrayOf(
            0xFF.toByte(), 0x00, 0x00,
            0x00, 0x00, 0xFF.toByte(),
            0x00, 0xFF.toByte(), 0x00,
            0x00, 0x00, 0x00,
        ))
        // NETSCAPE2.0 infinite loop
        out.write(byteArrayOf(0x21, 0xFF.toByte(), 0x0B))
        out.write("NETSCAPE2.0".toByteArray())
        out.write(byteArrayOf(0x03, 0x01, 0x00, 0x00, 0x00))

        fun addFrame(left: Int, top: Int, w: Int, h: Int, colorIdx: Int) {
            // Graphics Control Extension: disposal=1 (do not dispose), delay=delayCs
            out.write(byteArrayOf(0x21, 0xF9.toByte(), 0x04, 0x04))
            u16(delayCs)
            out.write(byteArrayOf(0x00, 0x00))
            // Image Descriptor
            out.write(0x2C)
            u16(left); u16(top); u16(w); u16(h)
            out.write(0x00)
            // Uncompressed LZW (min code size = 2 => clear=4, eoi=5, 3-bit codes with clear every pixel)
            // Using min code size = 7 (clear=128, eoi=129) lets every pixel emit as a clean 8-bit byte
            // when cleared every 100 pixels (a 48-pixel frame fits in one block without growing to 9 bits).
            out.write(7)
            val pixels = w * h
            val block = java.io.ByteArrayOutputStream()
            block.write(128) // clear code
            repeat(pixels) { block.write(colorIdx) }
            block.write(129) // EOI
            val data = block.toByteArray()
            out.write(data.size)
            out.write(data)
            out.write(0x00) // block terminator
        }

        addFrame(0, 0, 12, 4, 0) // Red everywhere
        addFrame(4, 0, 4, 4, 1)  // Blue middle
        addFrame(8, 0, 4, 4, 2)  // Green right
        out.write(0x3B) // Trailer
        return out.toByteArray()
    }

    private fun pixelRgb(img: org.jetbrains.skia.Image, x: Int, y: Int): Triple<Int, Int, Int> {
        val bmp = org.jetbrains.skia.Bitmap().also { it.allocN32Pixels(img.width, img.height) }
        val c = org.jetbrains.skia.Canvas(bmp)
        try {
            c.drawImage(img, 0f, 0f)
            val argb = bmp.getColor(x, y)
            return Triple((argb ushr 16) and 0xFF, (argb ushr 8) and 0xFF, argb and 0xFF)
        } finally {
            c.close()
            bmp.close()
        }
    }

    @Test
    fun `delta frames composite across requiredFrame chain, loop wraparound, and idle resume`() {
        val gif = deltaThreeFrameGif(delayCs = 4)
        val data = org.jetbrains.skia.Data.makeFromBytes(gif)
        val codec = org.jetbrains.skia.Codec.makeFromData(data)
        val reqs = try {
            assertEquals(3, codec.frameCount)
            IntArray(3) { i -> codec.framesInfo[i].requiredFrame }
        } finally {
            codec.close()
            data.close()
        }
        assertEquals(listOf(-1, 0, 1), reqs.toList(), "fixture must require prior frames 0 and 1")

        // 1. Direct FrameStreamSession check: loop 1 + resetLoop + loop 2 composited pixels.
        val lastNeededBy = intArrayOf(1, 2, -1)
        val session = FrameStreamSession(gif, 12, 4, reqs, lastNeededBy)
        try {
            repeat(2) { pass ->
                session.resetLoop()
                session.seedFrame0()
                val f1 = session.decodeFrame(1)
                val f2 = session.decodeFrame(2)
                try {
                    assertEquals(Triple(255, 0, 0), pixelRgb(f1, 1, 1), "pass $pass f1 left keeps frame 0 red")
                    assertEquals(Triple(0, 0, 255), pixelRgb(f1, 5, 1), "pass $pass f1 middle is blue")
                    assertEquals(Triple(255, 0, 0), pixelRgb(f1, 9, 1), "pass $pass f1 right keeps frame 0 red")

                    assertEquals(Triple(255, 0, 0), pixelRgb(f2, 1, 1), "pass $pass f2 left keeps frame 0 red")
                    assertEquals(Triple(0, 0, 255), pixelRgb(f2, 5, 1), "pass $pass f2 middle keeps frame 1 blue")
                    assertEquals(Triple(0, 255, 0), pixelRgb(f2, 9, 1), "pass $pass f2 right is green")
                } finally {
                    f1.close()
                    f2.close()
                }
            }
        } finally {
            session.close()
        }

        // 2. End-to-end AnimatedSkiaImage playback: reach frame 2, idle-stop, resume, reach frame 2 again.
        val server = com.sun.net.httpserver.HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/delta.gif") { ex ->
                ex.responseHeaders.add("Content-Type", "image/gif")
                ex.sendResponseHeaders(200, gif.size.toLong())
                ex.responseBody.use { it.write(gif) }
            }
            start()
        }
        try {
            SingletonImageLoader.setUnsafe(talonImageLoader(PlatformContext.INSTANCE))
            val visible = androidx.compose.runtime.mutableStateOf(true)
            runComposeUiTest {
                setContent {
                    if (visible.value) {
                        ImageViewerScreen(listOf("http://127.0.0.1:${server.address.port}/delta.gif"), onClose = {})
                    }
                }
                fun sampleAt(xFrac: Float): Color {
                    val pm = onNodeWithTag("viewer-image", useUnmergedTree = true).captureToImage().toPixelMap()
                    return pm[(pm.width * xFrac).toInt().coerceIn(0, pm.width - 1), pm.height / 2]
                }
                fun isRed(c: Color) = c.red > 0.7f && c.green < 0.2f && c.blue < 0.2f
                fun isBlue(c: Color) = c.blue > 0.7f && c.red < 0.2f && c.green < 0.2f
                fun isGreen(c: Color) = c.green > 0.7f && c.red < 0.2f && c.blue < 0.2f

                // First loop reaches composited frame 2: left=Red, mid=Blue, right=Green.
                waitUntil(timeoutMillis = 10_000) { isRed(sampleAt(0.15f)) && isBlue(sampleAt(0.5f)) && isGreen(sampleAt(0.85f)) }

                // Hide long enough for IDLE_STOP_MS (200ms) to tear down the stream session.
                visible.value = false
                waitForIdle()
                Thread.sleep(450)

                // Show again: resumes cleanly and reaches composited frame 2 again.
                visible.value = true
                waitUntil(timeoutMillis = 10_000) { isRed(sampleAt(0.15f)) && isBlue(sampleAt(0.5f)) && isGreen(sampleAt(0.85f)) }
            }
        } finally {
            server.stop(0)
        }
    }

    // The whole way: Coil fetches the GIF over HTTP and the viewer shows it
    // moving, red, then blue, then red again, as the frames come round.
    @Test
    fun `a GIF in the picture viewer moves`() {
        val server = com.sun.net.httpserver.HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/a.gif") { ex ->
                val body = bytes("two-frames.gif")
                ex.responseHeaders.add("Content-Type", "image/gif")
                ex.sendResponseHeaders(200, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
            start()
        }
        try {
            SingletonImageLoader.setUnsafe(talonImageLoader(PlatformContext.INSTANCE))
            runComposeUiTest {
                setContent { ImageViewerScreen(listOf("http://127.0.0.1:${server.address.port}/a.gif"), onClose = {}) }
                fun middle(): Color = onNodeWithTag("viewer-image", useUnmergedTree = true).captureToImage().toPixelMap().let { it[it.width / 2, it.height / 2] }
                fun near(c: Color, want: Color) = kotlin.math.abs(c.red - want.red) < 0.2f && kotlin.math.abs(c.blue - want.blue) < 0.2f
                waitUntil(timeoutMillis = 10_000) { near(middle(), Color.Red) }
                waitUntil(timeoutMillis = 5_000) { near(middle(), Color.Blue) }
                // came round to the first frame again: it loops
                waitUntil(timeoutMillis = 5_000) { near(middle(), Color.Red) }
            }
        } finally {
            server.stop(0)
        }
    }
}
