package io.nisfeb.talon.ai

import kotlin.math.sqrt

/** Pack a FloatArray into a little-endian byte blob for SQLite. */
fun packEmbedding(vector: FloatArray): ByteArray {
    val out = ByteArray(vector.size * 4)
    for (i in vector.indices) {
        val bits = vector[i].toRawBits()
        val o = i * 4
        out[o] = (bits and 0xFF).toByte()
        out[o + 1] = ((bits ushr 8) and 0xFF).toByte()
        out[o + 2] = ((bits ushr 16) and 0xFF).toByte()
        out[o + 3] = ((bits ushr 24) and 0xFF).toByte()
    }
    return out
}

/** Inverse of [packEmbedding] — read a little-endian Float blob. Returns an
 *  empty array if [dim] is non-positive or [bytes] is shorter than `dim * 4`,
 *  so a truncated or corrupt row can never crash a scan. */
fun unpackEmbedding(bytes: ByteArray, dim: Int): FloatArray {
    if (dim <= 0 || bytes.size < dim * 4) return FloatArray(0)
    val out = FloatArray(dim)
    for (i in 0 until dim) {
        val o = i * 4
        val bits = (bytes[o].toInt() and 0xFF) or
            ((bytes[o + 1].toInt() and 0xFF) shl 8) or
            ((bytes[o + 2].toInt() and 0xFF) shl 16) or
            ((bytes[o + 3].toInt() and 0xFF) shl 24)
        out[i] = Float.fromBits(bits)
    }
    return out
}

/** Return a unit-length (L2-normalized) copy of [vector], or null when the
 *  vector is empty, all-zero, or contains non-finite values. Shared across
 *  Desktop (384-dim MiniLM) and iOS (512-dim Apple NLEmbedding) so cosine
 *  similarity always reduces to [dotNorm]. */
fun l2Normalize(vector: FloatArray): FloatArray? {
    if (vector.isEmpty()) return null
    var sumSq = 0.0
    for (x in vector) {
        if (!x.isFinite()) return null
        sumSq += x.toDouble() * x.toDouble()
    }
    val norm = sqrt(sumSq)
    if (norm <= 0.0 || !norm.isFinite()) return null
    val inv = (1.0 / norm).toFloat()
    return FloatArray(vector.size) { i -> vector[i] * inv }
}

/** Dot product. For L2-normalized inputs this equals cosine
 *  similarity — the embedder produces normalized vectors so callers
 *  can use this directly instead of the more expensive [cosine]
 *  helper that re-normalizes. Returns 0f on empty or mismatched dims
 *  so mixed-dim rows (e.g. 100 vs 384 vs 512) can never throw. */
internal fun dotNorm(a: FloatArray, b: FloatArray): Float {
    if (a.isEmpty() || a.size != b.size) return 0f
    var dot = 0f
    for (i in a.indices) dot += a[i] * b[i]
    return dot
}
