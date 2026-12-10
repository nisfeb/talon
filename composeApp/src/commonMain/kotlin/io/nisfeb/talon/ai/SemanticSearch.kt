package io.nisfeb.talon.ai

import io.nisfeb.talon.data.EmbeddingDao
import io.nisfeb.talon.data.MessageEmbeddingEntity
import io.nisfeb.talon.data.MessageEntity
import kotlin.math.sqrt

/**
 * Brute-force cosine-similarity scan across every stored embedding,
 * returning the top-K closest hits. Fine up to ~50K rows on a phone
 * (<50ms typically); past that we'd want sqlite-vec or HNSW.
 */
internal data class SemanticHit(
    val whom: String,
    val id: String,
    val score: Float,
)

internal suspend fun semanticSearch(
    queryVector: FloatArray,
    embeddings: EmbeddingDao,
    k: Int = 30,
    minScore: Float = 0.25f,
    pageSize: Int = 1000,
): List<SemanticHit> {
    if (queryVector.isEmpty()) return emptyList()

    // Heap-style top-K via sorted insertion. K is small (≤30) so a
    // sorted ArrayList is faster than overhead of a real PriorityQueue.
    val top = ArrayList<SemanticHit>(k + 1)
    var after = "" to ""
    while (true) {
        val page = embeddings.pageAfter(after.first, after.second, pageSize)
        if (page.isEmpty()) break
        after = page.last().whom to page.last().id
        for (row in page) {
            if (row.dim != queryVector.size || row.vector.size < row.dim * 4) continue
            val v = unpackEmbedding(row.vector, row.dim)
            if (v.size != queryVector.size) continue
            // Embedder L2-normalizes its output, so cosine reduces to
            // a plain dot product — saves 2 sqrt + 1 div per pair, ~5-10%
            // speedup on a 50K-row × 384/512-dim sweep.
            val score = dotNorm(queryVector, v)
            if (score < minScore) continue
            insertTopK(top, SemanticHit(row.whom, row.id, score), k)
        }
        if (page.size < pageSize) break
    }
    return top
}

/** The messages behind [hits], in their order, without any [lookup] no
 *  longer has or that is deleted: a deleted message keeps its old text
 *  on the row, and search must not bring it back. */
internal suspend fun hydrateHits(
    hits: List<SemanticHit>,
    lookup: suspend (whom: String, id: String) -> MessageEntity?,
): List<MessageEntity> = hits.mapNotNull { lookup(it.whom, it.id) }.filterNot { it.isDeleted }

/** Cosine similarity. Assumes both vectors are L2-normalized to length
 *  1 (we set L2Normalize=true on the embedder), in which case cosine
 *  reduces to a plain dot product — saves two sqrt() per pair. The
 *  helper still works for un-normalized inputs, just slower. */
internal fun cosine(a: FloatArray, b: FloatArray): Float {
    if (a.isEmpty() || a.size != b.size) return 0f
    var dot = 0f
    var na = 0f
    var nb = 0f
    for (i in a.indices) {
        val x = a[i]
        val y = b[i]
        dot += x * y
        na += x * x
        nb += y * y
    }
    val denom = sqrt(na) * sqrt(nb)
    return if (denom == 0f || !denom.isFinite()) 0f else dot / denom
}

private fun insertTopK(top: ArrayList<SemanticHit>, hit: SemanticHit, k: Int) {
    // Reject if list is full and this hit is worse than the worst.
    if (top.size >= k && hit.score <= top.last().score) return
    // Insert at the right spot (sorted descending by score).
    var i = 0
    while (i < top.size && top[i].score > hit.score) i++
    top.add(i, hit)
    while (top.size > k) top.removeAt(top.size - 1)
}
