package io.nisfeb.talon.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ImageDownscalingTest {

    private fun pngHeader(width: Int, height: Int, chunk: String = "IHDR"): ByteArray {
        val out = ByteArray(24)
        val sig = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        sig.copyInto(out, 0)
        out[11] = 13 // IHDR length
        for (i in 0 until 4) out[12 + i] = chunk[i].code.toByte()
        out[16] = (width ushr 24).toByte()
        out[17] = (width ushr 16).toByte()
        out[18] = (width ushr 8).toByte()
        out[19] = width.toByte()
        out[20] = (height ushr 24).toByte()
        out[21] = (height ushr 16).toByte()
        out[22] = (height ushr 8).toByte()
        out[23] = height.toByte()
        return out
    }

    @Test
    fun `parsePngDimensions reads big-endian width and height from valid IHDR`() {
        assertEquals(PngDimensions(512, 256), parsePngDimensions(pngHeader(512, 256)))
        assertEquals(PngDimensions(70_000, 123_456), parsePngDimensions(pngHeader(70_000, 123_456)))
        assertEquals(PngDimensions(1, 1), parsePngDimensions(pngHeader(1, 1) + byteArrayOf(9, 9, 9)))
    }

    @Test
    fun `parsePngDimensions rejects non-PNG, short, wrong-chunk, and non-positive headers`() {
        assertNull(parsePngDimensions(ByteArray(23)))
        assertNull(parsePngDimensions(pngHeader(100, 100).copyOf(23)))
        // Corrupt each signature byte.
        for (i in 0 until 8) {
            val bad = pngHeader(100, 100)
            bad[i] = (bad[i].toInt() xor 0xFF).toByte()
            assertNull(parsePngDimensions(bad), "mutated signature byte $i must fail")
        }
        assertNull(parsePngDimensions(pngHeader(100, 100, chunk = "IDAT")))
        assertNull(parsePngDimensions(pngHeader(100, 100, chunk = "IHDr")))
        assertNull(parsePngDimensions(pngHeader(100, 100, chunk = "iHDR")))
        assertNull(parsePngDimensions(pngHeader(100, 100, chunk = "IhDR")))
        assertNull(parsePngDimensions(pngHeader(100, 100, chunk = "IHdR")))
        assertNull(parsePngDimensions(pngHeader(0, 100)))
        assertNull(parsePngDimensions(pngHeader(100, 0)))
        assertNull(parsePngDimensions(pngHeader(-1, 100)))
        assertNull(parsePngDimensions(pngHeader(100, -1)))
    }

    @Test
    fun `shouldSmoothDownscalePng activates at 2x or greater downscale within pixel cap`() {
        // Exact 2x boundary on either axis activates.
        assertTrue(shouldSmoothDownscalePng(512, 512, 256, 256))
        assertTrue(shouldSmoothDownscalePng(512, 100, 256, 100))
        assertTrue(shouldSmoothDownscalePng(100, 512, 100, 256))
        // Less than 2x on both axes does not activate.
        assertFalse(shouldSmoothDownscalePng(512, 512, 257, 257))
        assertFalse(shouldSmoothDownscalePng(512, 512, 512, 512))
        assertFalse(shouldSmoothDownscalePng(128, 128, 256, 256))
        // Pixel cap boundary: exact cap allowed, cap + 1 rejected.
        assertTrue(shouldSmoothDownscalePng(2048, 2048, 100, 100, maxSourcePixels = 4_194_304L))
        assertFalse(shouldSmoothDownscalePng(2049, 2048, 100, 100, maxSourcePixels = 4_194_304L))
        // Non-positive dimensions rejected.
        assertFalse(shouldSmoothDownscalePng(0, 512, 64, 64))
        assertFalse(shouldSmoothDownscalePng(512, 0, 64, 64))
        assertFalse(shouldSmoothDownscalePng(512, 512, 0, 64))
        assertFalse(shouldSmoothDownscalePng(512, 512, 64, 0))
    }

    @Test
    fun `progressiveDownscaleSteps shrinks each axis by at most 2x per step`() {
        assertEquals(
            listOf(256 to 256, 128 to 128, 64 to 64, 48 to 48),
            progressiveDownscaleSteps(512, 512, 48, 48),
        )
        assertEquals(
            listOf(200 to 50, 100 to 50, 50 to 50),
            progressiveDownscaleSteps(400, 100, 50, 50),
        )
        assertEquals(
            listOf(48 to 48),
            progressiveDownscaleSteps(64, 64, 48, 48),
        )
        assertEquals(
            listOf(200 to 50, 100 to 50),
            progressiveDownscaleSteps(400, 50, 100, 100),
        )
        assertEquals(
            listOf(50 to 200, 50 to 100),
            progressiveDownscaleSteps(50, 400, 100, 100),
        )
        assertEquals(emptyList(), progressiveDownscaleSteps(48, 48, 48, 48))
        assertEquals(emptyList(), progressiveDownscaleSteps(32, 32, 64, 64))
        assertEquals(emptyList(), progressiveDownscaleSteps(0, 100, 50, 50))
        assertEquals(emptyList(), progressiveDownscaleSteps(100, 0, 50, 50))
        assertEquals(emptyList(), progressiveDownscaleSteps(100, 100, 0, 50))
        assertEquals(emptyList(), progressiveDownscaleSteps(100, 100, 50, 0))
        assertEquals(emptyList(), progressiveDownscaleSteps(-1, 100, 50, 50))

        // Odd dimensions: every step shrinks by at most 2x and terminates at exact target.
        val oddSteps = progressiveDownscaleSteps(301, 151, 37, 37)
        assertEquals(37 to 37, oddSteps.last())
        var prevW = 301
        var prevH = 151
        for ((w, h) in oddSteps) {
            assertTrue(w in 37..prevW && prevW <= w * 2, "width step $prevW -> $w exceeds 2x")
            assertTrue(h in 37..prevH && prevH <= h * 2, "height step $prevH -> $h exceeds 2x")
            prevW = w
            prevH = h
        }
    }

    @Test
    fun `sizeBucketTag groups within 2x power-of-2 buckets and isolates larger slots`() {
        assertNull(sizeBucketTag(null, null))
        assertNull(sizeBucketTag(0, 0))
        assertNull(sizeBucketTag(-1, null))
        assertEquals("32x32", sizeBucketTag(1, 24))
        assertEquals("32x32", sizeBucketTag(32, 32))
        assertEquals("64x64", sizeBucketTag(33, 40))
        assertEquals("64x64", sizeBucketTag(48, 64))
        assertEquals("128x128", sizeBucketTag(72, 96))
        assertEquals("256x256", sizeBucketTag(168, 168))
        assertEquals("512x512", sizeBucketTag(320, 360))
        assertEquals("4096x4096", sizeBucketTag(4096, 4096))
        assertEquals("4096x4096", sizeBucketTag(8000, 6000))
        assertEquals("64xu", sizeBucketTag(40, null))
        assertEquals("ux128", sizeBucketTag(0, 96))
        assertEquals("ux32", sizeBucketTag(-5, 32))
    }
}
