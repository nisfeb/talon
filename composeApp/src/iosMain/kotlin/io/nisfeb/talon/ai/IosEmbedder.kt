package io.nisfeb.talon.ai

import io.nisfeb.talon.data.AppDatabase
import io.nisfeb.talon.data.MessageEntity
import io.nisfeb.talon.util.Log
import io.nisfeb.talon.util.backgroundExceptionHandler
import io.nisfeb.talon.util.ioDispatcher
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import platform.NaturalLanguage.NLEmbedding
import platform.NaturalLanguage.NLLanguageEnglish

/**
 * On-device sentence embedder for iOS backed by Apple's built-in
 * `NaturalLanguage` framework (`NLEmbedding.sentenceEmbeddingForLanguage`).
 *
 * Zero binary size cost, completely offline, hardware-accelerated on Apple
 * Neural Engine / CPU, and returns 512-dim float vectors (L2-normalized here
 * so cosine similarity reduces to [dotNorm], matching Android's 100-dim
 * MediaPipe USE-Lite and Desktop's 384-dim MiniLM). The `message_embeddings`
 * table stores `dim` per row and [semanticSearch] skips mismatched dims.
 *
 * Language scope: intentionally loads [NLLanguageEnglish] only. Apple's
 * `NLEmbedding` sentence models are monolingual per language and their vector
 * spaces are not cross-lingually aligned, so mixing per-message language
 * models in one table would make cosine scores incomparable across messages.
 * Non-English messages will have degraded semantic similarity on iOS and rely
 * on lexical keyword search in hybrid recall.
 *
 * Lazy-loaded on first [embed] call and serialized via a [Mutex] so
 * background indexing and interactive search queries never contend on the
 * underlying Objective-C instance.
 */
@OptIn(ExperimentalForeignApi::class)
class IosEmbedder {

    private val mutex = Mutex()
    private var loaded = false
    private var model: NLEmbedding? = null

    private fun ensureModelLocked(): NLEmbedding? {
        if (loaded) return model
        loaded = true
        val loadedModel = runCatching {
            NLEmbedding.sentenceEmbeddingForLanguage(NLLanguageEnglish)
        }.onFailure { err ->
            Log.w(TAG, "failed to load NLEmbedding: ${err.message}")
        }.getOrNull()
        if (loadedModel == null) {
            Log.w(TAG, "NLEmbedding sentence model unavailable for English on this device")
        } else {
            val d = loadedModel.dimension.toInt()
            Log.i(TAG, "loaded Apple NLEmbedding sentence model (dim=$d)")
        }
        model = loadedModel
        return loadedModel
    }

    /**
     * Compute the L2-normalized sentence embedding for [text]. Returns null
     * when the system model is unavailable, [text] is blank, or Apple's
     * embedder cannot encode the input.
     */
    suspend fun embed(text: String): FloatArray? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null
        return withContext(Dispatchers.Default) {
            mutex.withLock {
                val emb = ensureModelLocked() ?: return@withLock null
                val dim = emb.dimension.toInt()
                if (dim <= 0) return@withLock null
                val raw = FloatArray(dim)
                val ok = runCatching {
                    raw.usePinned { pinned ->
                        emb.getVector(pinned.addressOf(0), forString = trimmed)
                    }
                }.onFailure { err ->
                    Log.w(TAG, "NLEmbedding getVector failed: ${err.message}")
                }.getOrDefault(false)
                if (!ok) return@withLock null
                l2Normalize(raw)
            }
        }
    }

    companion object {
        private const val TAG = "IosEmbedder"
    }
}

/** iOS [MessageIndexer] over Apple's on-device [IosEmbedder]. */
class IosEmbeddingIndexer(
    db: AppDatabase,
    embedder: IosEmbedder,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + ioDispatcher + backgroundExceptionHandler),
) : MessageIndexer(db, embedder::embed, scope)

/**
 * iOS wiring for [SearchEmbedderClient], mirroring [DesktopSearchEmbedderClient]
 * and [AndroidSearchEmbedderClient]. Powers semantic search, assistant
 * `search_history` hybrid recall, topic grouping, and bookmark highlights.
 */
class IosSearchEmbedderClient(
    private val db: AppDatabase,
    private val embedder: IosEmbedder,
    private val indexer: IosEmbeddingIndexer,
) : SearchEmbedderClient {

    override val progress: StateFlow<IndexProgress> = indexer.progress

    override suspend fun start() = indexer.start()

    override suspend fun stop() = indexer.stopAndJoin()

    override suspend fun semanticSearch(query: String): List<MessageEntity> {
        if (query.length < 2) return emptyList()
        val vec = embedder.embed(query) ?: return emptyList()
        return hydrateHits(io.nisfeb.talon.ai.semanticSearch(vec, db.embeddings()), db.messages()::getOne)
    }

    override suspend fun keywordSearch(terms: List<String>): List<MessageEntity> =
        io.nisfeb.talon.ai.keywordSearch(db, terms)

    override suspend fun embed(text: String): FloatArray? = embedder.embed(text)

    override suspend fun computeHighlights(): List<MessageEntity> =
        io.nisfeb.talon.ai.computeHighlights(db)
}
