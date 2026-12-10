package io.nisfeb.talon.ai

import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class EmbeddingMathTest {

    @Test
    fun roundTripsFloats() {
        val v = floatArrayOf(0f, 1f, -1f, 3.14159f, 1e-8f, 1e8f, Float.MIN_VALUE)
        val restored = unpackEmbedding(packEmbedding(v), v.size)
        assertContentEquals(v, restored)
    }

    @Test
    fun littleEndianByteLayoutMatchesLegacyByteBuffer() {
        // 1.0f == 0x3F800000; little-endian on-disk order is 00 00 80 3F.
        // This blob is stored in SQLite, so the byte order must not drift
        // from the old ByteBuffer(LITTLE_ENDIAN) representation.
        val bytes = packEmbedding(floatArrayOf(1.0f))
        assertContentEquals(
            byteArrayOf(0x00, 0x00, 0x80.toByte(), 0x3F),
            bytes,
        )
    }

    @Test
    fun roundTrips512DimIosEmbeddingsAndNormalizesToUnitLength() {
        val raw = FloatArray(512) { i -> ((i % 17) - 8) * 0.25f }
        val norm = assertNotNull(l2Normalize(raw))
        assertEquals(512, norm.size)
        val length = sqrt(norm.fold(0.0) { acc, x -> acc + x.toDouble() * x.toDouble() })
        assertEquals(1.0, length, 1e-5)

        val restored = unpackEmbedding(packEmbedding(norm), 512)
        assertContentEquals(norm, restored)
        assertEquals(1f, dotNorm(norm, restored), 1e-5f)
        assertEquals(1f, cosine(norm, restored), 1e-5f)
    }

    @Test
    fun l2NormalizeRejectsEmptyZeroAndNonFiniteVectors() {
        assertNull(l2Normalize(FloatArray(0)))
        assertNull(l2Normalize(FloatArray(512)))
        assertNull(l2Normalize(floatArrayOf(1f, Float.NaN, 2f)))
        assertNull(l2Normalize(floatArrayOf(1f, Float.POSITIVE_INFINITY)))
    }

    @Test
    fun dotNormAndCosineReturnZeroOnDimensionMismatchOrEmpty() {
        val ios512 = assertNotNull(l2Normalize(FloatArray(512) { 1f }))
        val desktop384 = assertNotNull(l2Normalize(FloatArray(384) { 1f }))
        val android100 = assertNotNull(l2Normalize(FloatArray(100) { 1f }))

        assertEquals(0f, dotNorm(ios512, desktop384))
        assertEquals(0f, dotNorm(desktop384, ios512))
        assertEquals(0f, dotNorm(ios512, android100))
        assertEquals(0f, dotNorm(FloatArray(0), FloatArray(0)))

        assertEquals(0f, cosine(ios512, desktop384))
        assertEquals(0f, cosine(desktop384, ios512))
        assertEquals(0f, cosine(FloatArray(0), FloatArray(0)))
        assertEquals(0f, cosine(FloatArray(512), ios512))
    }

    @Test
    fun unpackEmbeddingHandlesTruncatedOrInvalidInputSafely() {
        val shortBytes = packEmbedding(floatArrayOf(1f, 2f))
        assertEquals(0, unpackEmbedding(shortBytes, 512).size)
        assertEquals(0, unpackEmbedding(shortBytes, 0).size)
        assertEquals(0, unpackEmbedding(shortBytes, -4).size)
        assertEquals(2, unpackEmbedding(shortBytes, 2).size)
        assertEquals(0f, abs(unpackEmbedding(shortBytes, 2)[0] - 1f))
    }
}
