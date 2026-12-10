package io.nisfeb.talon.urbit

import androidx.compose.runtime.staticCompositionLocalOf
import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.client.statement.readRawBytes
import io.ktor.client.statement.request
import io.ktor.http.HttpHeaders
import io.ktor.http.encodeURLPathPart
import io.ktor.http.isSuccess
import io.nisfeb.talon.data.AppDatabase
import io.nisfeb.talon.data.StickerEntity
import io.nisfeb.talon.data.StickerPackEntity
import io.nisfeb.talon.data.StickerUsageEntity
import io.nisfeb.talon.notify.RelaySettings
import io.nisfeb.talon.util.Log
import io.nisfeb.talon.util.extractZipEntries
import io.nisfeb.talon.util.ioDispatcher
import io.nisfeb.talon.util.nowMs
import io.nisfeb.talon.util.prepareStickerBytes
import io.nisfeb.talon.util.runSuspendCatching
import io.nisfeb.talon.util.sniffStickerMime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull

/**
 * Draft sticker item used by the custom pack creator, editor, archive
 * importer, and Telegram importer. Either [hostedUrl] is already populated
 * (editing an existing pack / retrying a partial upload) or [rawBytes] is
 * provided for preprocessing + upload.
 */
data class CustomStickerDraft(
    val id: String,
    val fileName: String,
    val mimeType: String,
    val rawBytes: ByteArray? = null,
    val hostedUrl: String? = null,
    val width: Int = MAX_STICKER_DIM,
    val height: Int = MAX_STICKER_DIM,
    val animated: Boolean = false,
    val sha256: String? = null,
    val emojis: List<String> = emptyList(),
) {
    override fun equals(other: Any?): Boolean =
        other is CustomStickerDraft &&
            id == other.id &&
            fileName == other.fileName &&
            mimeType == other.mimeType &&
            hostedUrl == other.hostedUrl &&
            width == other.width &&
            height == other.height &&
            animated == other.animated &&
            sha256 == other.sha256 &&
            emojis == other.emojis &&
            (rawBytes === other.rawBytes || (rawBytes != null && other.rawBytes != null && rawBytes.contentEquals(other.rawBytes)))

    override fun hashCode(): Int = id.hashCode()
}

/** One sticker returned by Telegram `getStickerSet` (either via relay or direct Bot API). */
@Serializable
data class TelegramStickerItem(
    val fileId: String,
    val fileUniqueId: String,
    val thumbFileId: String? = null,
    val emoji: String = "",
    val width: Int = 512,
    val height: Int = 512,
    /** `"static"` (.webp), `"animated"` (.tgs), or `"video"` (.webm). */
    val kind: String = "static",
)

/** Preview payload for a Telegram sticker set before eager upload to the user's storage. */
@Serializable
data class TelegramPackPreview(
    val name: String,
    val title: String,
    val stickers: List<TelegramStickerItem>,
    /** True when fetched directly via the user's own Bot Token; false when fetched via relay. */
    val viaDirectBot: Boolean = false,
) {
    val hasAnimatedOrVideo: Boolean get() = stickers.any { it.kind != "static" }
}

/** Progress / completion state for background pack publish and import jobs. */
sealed interface StickerJobState {
    data object Idle : StickerJobState
    data class Running(val label: String, val done: Int, val total: Int) : StickerJobState
    data class Done(val packTitle: String, val note: String? = null) : StickerJobState
    data class Failed(val message: String, val details: String? = null) : StickerJobState
}

/**
 * Owns sticker pack persistence, `%settings` sync, remote manifest loading,
 * custom pack publishing, archive extraction, and Telegram pack importing.
 *
 * All publish/import writes run on [scope] (the repo's scope, never a screen's
 * `rememberCoroutineScope`) so leaving the dialog mid-upload finishes cleanly.
 */
class StickerRepo(
    private val db: AppDatabase,
    private val http: HttpClient,
    private val upload: suspend (
        bytes: ByteArray,
        contentType: String,
        fileName: String,
        keyPrefix: String,
        stripMetadata: Boolean,
        deduplicate: Boolean,
    ) -> String,
    private val ourPatp: () -> String,
    private val settingsSync: SettingsSync?,
    private val relayEndpoint: () -> String = { RelaySettings.DEFAULT_ENDPOINT },
    private val telegramBotToken: () -> String = { "" },
    private val scope: CoroutineScope,
    /** Set false only in unit tests pointing at a MockEngine with a synthetic host. */
    private val enforceHttpsForRemote: Boolean = true,
) {
    private val dao = db.stickers()

    val packs: StateFlow<List<StickerPackEntity>> = dao.streamPacks()
        .catch { /* DB closed during teardown */ }
        .stateIn(scope, kotlinx.coroutines.flow.SharingStarted.Lazily, emptyList())
    val allStickers: Flow<List<StickerEntity>> = dao.streamAllStickers()
    val usage: Flow<List<StickerUsageEntity>> = dao.streamUsage()

    /** True when this ship authored/published [pack]. */
    fun isOwnedByUs(pack: StickerPackEntity): Boolean =
        !pack.author.isNullOrBlank() && pack.author == ourPatp()

    val stickersByPack: Flow<Map<String, List<StickerEntity>>> =
        allStickers.map { list -> list.groupBy { it.packId } }

    private val _jobState = MutableStateFlow<StickerJobState>(StickerJobState.Idle)
    val jobState: StateFlow<StickerJobState> = _jobState.asStateFlow()

    /** Direct suspend lookup for editing an existing pack without waiting on Flow initial values. */
    suspend fun loadPackForEdit(packId: String): Pair<StickerPackEntity, List<StickerEntity>>? =
        withContext(ioDispatcher) {
            val pack = dao.getPack(packId) ?: return@withContext null
            pack to dao.stickersForPack(packId)
        }

    fun clearJobState() {
        val cur = _jobState.value
        if (cur !is StickerJobState.Running) {
            _jobState.compareAndSet(cur, StickerJobState.Idle)
        }
    }

    /**
     * Dismiss a finished [StickerJobState.Done] banner without touching an
     * in-flight [StickerJobState.Running] job or an unacknowledged
     * [StickerJobState.Failed] error. When [expected] is given, only clears if
     * that exact [StickerJobState.Done] instance is still current so a dialog
     * disposing right after launching a new job never clobbers the new result.
     */
    fun clearDoneJobState(expected: StickerJobState.Done? = null) {
        val cur = _jobState.value
        if (cur is StickerJobState.Done && (expected == null || cur === expected)) {
            _jobState.compareAndSet(cur, StickerJobState.Idle)
        }
    }

    /** Convenience constructor wired to [TlonChatRepo]. */
    constructor(
        db: AppDatabase,
        http: HttpClient,
        chatRepo: TlonChatRepo,
        settingsSync: SettingsSync?,
        relayEndpoint: () -> String = { RelaySettings.DEFAULT_ENDPOINT },
        telegramBotToken: () -> String = { "" },
        scope: CoroutineScope,
    ) : this(
        db = db,
        http = http,
        upload = { bytes, contentType, fileName, keyPrefix, stripMetadata, deduplicate ->
            chatRepo.uploadBytes(
                bytes = bytes,
                contentType = contentType,
                fileName = fileName,
                keyPrefix = keyPrefix,
                stripMetadata = stripMetadata,
                deduplicate = deduplicate,
            )
        },
        ourPatp = { chatRepo.ownShip },
        settingsSync = settingsSync,
        relayEndpoint = relayEndpoint,
        telegramBotToken = telegramBotToken,
        scope = scope,
    )

    // ───────── Remote Manifest Fetch & Peer Install ─────────

    /**
     * Fetch and strictly validate a remote `pack.json` manifest.
     * Never called automatically while scrolling — invoked only when the user
     * explicitly taps a sticker, opens a `talon://sticker` link, or syncs an
     * installed pack on another device.
     */
    suspend fun fetchManifest(manifestUrl: String): Result<StickerPackManifest> = withContext(ioDispatcher) {
        runSuspendCatching {
            val cleanUrl = manifestUrl.trim()
            if (enforceHttpsForRemote) {
                require(isSafeRemoteHttpsUrl(cleanUrl)) {
                    "Sticker pack address must be a public https:// URL."
                }
            }
            val resp = http.get(cleanUrl) {
                timeout { requestTimeoutMillis = MANIFEST_TIMEOUT_MS }
            }
            if (enforceHttpsForRemote) {
                val finalUrl = resp.request.url.toString()
                require(isSafeRemoteHttpsUrl(finalUrl)) {
                    "Sticker pack redirected to an unsafe address."
                }
            }
            require(resp.status.isSuccess()) {
                "Could not load sticker pack (HTTP ${resp.status.value})."
            }
            val declaredLen = resp.headers[HttpHeaders.ContentLength]?.toLongOrNull()
            require(declaredLen == null || declaredLen <= MAX_MANIFEST_BYTES) {
                "Sticker pack manifest is too large (${(declaredLen ?: 0L) / 1024} KB)."
            }
            val rawBytes = resp.readRawBytes()
            require(rawBytes.size <= MAX_MANIFEST_BYTES) {
                "Sticker pack manifest is too large (${rawBytes.size / 1024} KB)."
            }
            val rawText = rawBytes.decodeToString()
            StickerPackManifest.parseAndValidate(rawText).getOrThrow()
        }
    }

    /**
     * Install or update a sticker pack from an already-validated [manifest],
     * persisting it in Room and pushing its entry to `%settings` so every other
     * device picks it up automatically. Runs on [scope] so closing the sheet
     * mid-write cannot leave Room and `%settings` out of sync.
     */
    suspend fun installFromManifest(
        manifestUrl: String,
        manifest: StickerPackManifest,
        trustedLocalPublish: Boolean = false,
    ): Result<StickerPackEntity> = withContext(scope.coroutineContext + ioDispatcher) {
        runSuspendCatching {
            val cleanUrl = manifestUrl.trim()
            val existing = dao.getPack(manifest.id)
            if (!trustedLocalPublish && existing != null && existing.manifestUrl != cleanUrl) {
                val authorConflict = !existing.author.isNullOrBlank() && manifest.author != existing.author
                val hostConflict = enforceHttpsForRemote && run {
                    val existingHost = urlHost(existing.manifestUrl)
                    val incomingHost = urlHost(cleanUrl)
                    existingHost == null || existingHost != incomingHost
                }
                require(!authorConflict && !hostConflict) {
                    "A different sticker pack already uses this ID."
                }
            }
            val now = nowMs()
            val nextOrder = existing?.sortOrder ?: ((dao.allPacks().maxOfOrNull { it.sortOrder } ?: -1) + 1)
            val pack = StickerPackEntity(
                packId = manifest.id,
                title = manifest.title,
                author = manifest.author,
                source = manifest.source,
                manifestUrl = cleanUrl,
                version = manifest.version,
                sortOrder = nextOrder,
                coverUrl = manifest.coverSrc(),
                installedAtMs = existing?.installedAtMs ?: now,
                updatedAtMs = now,
                hydratedManifestUrl = cleanUrl,
            )
            val rows = manifest.stickers.mapIndexed { idx, s ->
                StickerEntity(
                    packId = manifest.id,
                    stickerId = s.id,
                    position = idx,
                    emojis = s.emojis.joinToString(" "),
                    width = s.width,
                    height = s.height,
                    mimeType = s.mime,
                    animated = s.animated,
                    sha256 = s.sha256,
                    hostedUrl = s.src,
                )
            }
            dao.replacePackAndStickers(pack, rows)
            settingsSync?.pushStickerPack(pack)
            pack
        }
    }

    /** Uninstall a pack locally and broadcast its removal via `%settings` on [scope]. */
    suspend fun uninstallPack(packId: String) = withContext(scope.coroutineContext + ioDispatcher) {
        dao.deletePackCascade(packId)
        settingsSync?.deleteStickerPack(packId)
    }

    /** Launch [uninstallPack] on [scope] so dismissing the UI never interrupts sync. */
    fun launchUninstallPack(packId: String) {
        scope.launch { runSuspendCatching { uninstallPack(packId) } }
    }

    /** Persist a new pack display order locally and sync via `%settings` on [scope]. */
    suspend fun reorderPacks(orderedPackIds: List<String>) = withContext(scope.coroutineContext + ioDispatcher) {
        val current = dao.allPacks().associateBy { it.packId }
        val updated = orderedPackIds.mapIndexedNotNull { idx, id ->
            current[id]?.copy(sortOrder = idx)
        }
        if (updated.isEmpty()) return@withContext
        dao.upsertPacks(updated)
        settingsSync?.pushStickerPackOrder(updated)
    }

    /** Launch [reorderPacks] on [scope] so dismissing the UI never interrupts sync. */
    fun launchReorderPacks(orderedPackIds: List<String>) {
        scope.launch { runSuspendCatching { reorderPacks(orderedPackIds) } }
    }

    /** Launch a repo-scoped action (e.g. sharing a pack to chat) that survives dialog dismissal. */
    fun launchAction(block: suspend () -> Unit) {
        scope.launch { runSuspendCatching { block() } }
    }

    suspend fun recordStickerSent(packId: String, stickerId: String) = withContext(scope.coroutineContext + ioDispatcher) {
        val prev = dao.getUsage(packId, stickerId)
        dao.upsertUsage(
            StickerUsageEntity(
                packId = packId,
                stickerId = stickerId,
                useCount = (prev?.useCount ?: 0) + 1,
                lastUsedMs = nowMs(),
                isFavorite = prev?.isFavorite ?: false,
            ),
        )
    }

    suspend fun toggleFavorite(packId: String, stickerId: String) = withContext(scope.coroutineContext + ioDispatcher) {
        val prev = dao.getUsage(packId, stickerId)
        dao.upsertUsage(
            StickerUsageEntity(
                packId = packId,
                stickerId = stickerId,
                useCount = prev?.useCount ?: 0,
                lastUsedMs = prev?.lastUsedMs ?: nowMs(),
                isFavorite = !(prev?.isFavorite ?: false),
            ),
        )
    }

    /**
     * Hydrate any synced pack rows whose `stickers` table is empty or whose
     * `manifestUrl` changed since the last hydration (e.g. a pack was edited
     * and republished on another device). Safe to call repeatedly.
     */
    suspend fun syncMissingManifests(): Int = withContext(ioDispatcher) {
        var hydrated = 0
        for (pack in dao.allPacks()) {
            val needsHydrate = dao.countForPack(pack.packId) == 0 || pack.hydratedManifestUrl != pack.manifestUrl
            if (!needsHydrate) continue
            fetchManifest(pack.manifestUrl).onSuccess { manifest ->
                val rows = manifest.stickers.mapIndexed { idx, s ->
                    StickerEntity(
                        packId = pack.packId,
                        stickerId = s.id,
                        position = idx,
                        emojis = s.emojis.joinToString(" "),
                        width = s.width,
                        height = s.height,
                        mimeType = s.mime,
                        animated = s.animated,
                        sha256 = s.sha256,
                        hostedUrl = s.src,
                    )
                }
                val applied = dao.hydratePackIfUnchanged(
                    packId = pack.packId,
                    expectedManifestUrl = pack.manifestUrl,
                    title = manifest.title,
                    version = manifest.version,
                    coverUrl = manifest.coverSrc(),
                    rows = rows,
                )
                if (applied) hydrated++
            }.onFailure { err ->
                Log.w(TAG, "could not hydrate synced sticker pack ${pack.packId}", err)
            }
        }
        hydrated
    }

    // ───────── Custom Pack Creation / Editing / Mirroring ─────────

    /**
     * Launch [publishCustomPack] on [scope] so leaving the UI screen midway
     * never cancels an in-flight pack upload (CLAUDE.md Testing Standard #5).
     */
    fun launchPublishCustomPack(
        title: String,
        items: List<CustomStickerDraft>,
        existingPackId: String? = null,
        source: String? = null,
        coverId: String? = null,
        note: String? = null,
        onComplete: (Result<StickerPackEntity>) -> Unit = {},
    ) {
        scope.launch {
            val res = publishCustomPack(title, items, existingPackId, source, coverId, note)
            onComplete(res)
        }
    }

    /**
     * Preprocess and upload every new sticker in [items] (deduped through
     * `upload_cache` + deterministic S3 keys), upload an immutable `pack.json`
     * manifest, persist to Room, and sync via `%settings`.
     */
    @OptIn(kotlin.uuid.ExperimentalUuidApi::class)
    suspend fun publishCustomPack(
        title: String,
        items: List<CustomStickerDraft>,
        existingPackId: String? = null,
        source: String? = null,
        coverId: String? = null,
        note: String? = null,
    ): Result<StickerPackEntity> = withContext(scope.coroutineContext + ioDispatcher) {
        runSuspendCatching {
            val cleanTitle = title.trim()
            require(cleanTitle.isNotEmpty() && cleanTitle.length <= 64) {
                "Give the pack a title (1–64 characters)."
            }
            require(items.isNotEmpty()) { "Add at least one sticker." }
            require(items.size <= MAX_STICKERS_PER_PACK) {
                "A pack can hold at most $MAX_STICKERS_PER_PACK stickers."
            }

            val existing = existingPackId?.let { dao.getPack(it) }
            val packId = existing?.packId ?: kotlin.uuid.Uuid.random().toHexString()
            val version = (existing?.version ?: 0) + 1
            val total = items.size
            val doneCount = kotlinx.atomicfu.atomic(0)
            _jobState.value = StickerJobState.Running("Uploading $cleanTitle…", 0, total)

            val sem = Semaphore(UPLOAD_CONCURRENCY)
            // Wrap fan-out in coroutineScope so a single failing async rethrows
            // into runSuspendCatching instead of cancelling the parent withContext
            // and leaving _jobState wedged in Running.
            val uploadedItems = coroutineScope {
                items.mapIndexed { idx, draft ->
                    async {
                        sem.withPermit {
                            val manifestItem = if (!draft.hostedUrl.isNullOrBlank()) {
                                StickerManifestItem(
                                    id = draft.id.ifBlank { "s${idx + 1}" },
                                    src = draft.hostedUrl,
                                    width = draft.width,
                                    height = draft.height,
                                    mime = draft.mimeType,
                                    animated = draft.animated,
                                    emojis = draft.emojis,
                                    sha256 = draft.sha256,
                                )
                            } else {
                                val raw = requireNotNull(draft.rawBytes) {
                                    "Sticker ${draft.fileName} has no image data."
                                }
                                val prep = prepareStickerBytes(raw, draft.mimeType, draft.fileName).getOrThrow()
                                val url = upload(
                                    prep.bytes,
                                    prep.mimeType,
                                    draft.fileName,
                                    "talon/stickers",
                                    false, // already stripped in prepareStickerBytes
                                    true,
                                )
                                StickerManifestItem(
                                    id = draft.id.ifBlank { "s${idx + 1}" },
                                    src = url,
                                    width = prep.width,
                                    height = prep.height,
                                    mime = prep.mimeType,
                                    animated = prep.animated,
                                    emojis = draft.emojis,
                                    sha256 = prep.sha256,
                                )
                            }
                            val done = doneCount.incrementAndGet()
                            _jobState.value = StickerJobState.Running("Uploading $cleanTitle…", done, total)
                            manifestItem
                        }
                    }
                }.awaitAll()
            }

            val now = nowMs()
            val manifest = StickerPackManifest(
                schema = STICKER_MANIFEST_SCHEMA,
                id = packId,
                version = version,
                title = cleanTitle,
                author = ourPatp().takeIf { it.isNotBlank() },
                source = source ?: existing?.source,
                coverId = coverId ?: uploadedItems.first().id,
                createdAt = existing?.installedAtMs ?: now,
                updatedAt = now,
                stickers = uploadedItems,
            )
            val manifestBytes = manifest.toJson().encodeToByteArray()
            val manifestUrl = upload(
                manifestBytes,
                "application/json",
                "$packId-v$version.json",
                "talon/stickers",
                false,
                true,
            )
            val installed = installFromManifest(manifestUrl, manifest, trustedLocalPublish = true).getOrThrow()
            _jobState.value = StickerJobState.Done(cleanTitle, note)
            installed
        }.onFailure { err ->
            Log.w(TAG, "publishCustomPack failed", err)
            _jobState.value = StickerJobState.Failed(
                message = err.message ?: "Sticker pack upload failed.",
                details = io.nisfeb.talon.util.errorDetailsOf(err),
            )
        }
    }

    /**
     * Download every sticker of an installed peer pack and re-host it on the
     * user's own storage so it remains available even if the original host goes away.
     */
    suspend fun mirrorPeerPack(packId: String): Result<StickerPackEntity> = withContext(scope.coroutineContext + ioDispatcher) {
        runSuspendCatching {
            val pack = dao.getPack(packId) ?: error("Sticker pack not found.")
            val stickers = dao.stickersForPack(packId)
            require(stickers.isNotEmpty()) { "Sticker pack has no stickers to mirror." }
            _jobState.value = StickerJobState.Running("Downloading ${pack.title}…", 0, stickers.size)
            val sem = Semaphore(UPLOAD_CONCURRENCY)
            val done = kotlinx.atomicfu.atomic(0)
            val drafts = coroutineScope {
                stickers.mapIndexed { idx, s ->
                    async {
                        sem.withPermit {
                            if (enforceHttpsForRemote) {
                                require(isSafeRemoteHttpsUrl(s.hostedUrl)) {
                                    "Sticker ${idx + 1} has an unsafe URL."
                                }
                            }
                            val bytes = fetchBytes(s.hostedUrl)
                            val mime = sniffStickerMime(bytes, s.mimeType, "${s.stickerId}.webp")
                            val ext = uploadExtension("", mime) ?: "webp"
                            val n = done.incrementAndGet()
                            _jobState.value = StickerJobState.Running("Downloading ${pack.title}…", n, stickers.size)
                            CustomStickerDraft(
                                id = s.stickerId,
                                fileName = "${s.stickerId}.$ext",
                                mimeType = mime,
                                rawBytes = bytes,
                                emojis = s.emojis.split(' ').filter { it.isNotBlank() },
                            )
                        }
                    }
                }.awaitAll()
            }
            publishCustomPack(
                title = pack.title,
                items = drafts,
                existingPackId = null,
                source = pack.source,
                note = "Mirrored to your storage.",
            ).getOrThrow()
        }.onFailure { err ->
            _jobState.value = StickerJobState.Failed(
                message = err.message ?: "Could not mirror sticker pack.",
                details = io.nisfeb.talon.util.errorDetailsOf(err),
            )
        }
    }

    /** Extract candidate sticker drafts from a `.zip` or `.wastickers` archive off the main thread. */
    @OptIn(kotlin.uuid.ExperimentalUuidApi::class)
    suspend fun extractArchiveDrafts(zipBytes: ByteArray): Result<Pair<String?, List<CustomStickerDraft>>> =
        withContext(ioDispatcher) {
            runSuspendCatching {
                val entries = extractZipEntries(
                    bytes = zipBytes,
                    maxEntries = MAX_STICKERS_PER_PACK + 16,
                    maxEntryBytes = 4 * 1024 * 1024,
                    maxTotalBytes = MAX_ARCHIVE_TOTAL_BYTES,
                )
                require(entries.isNotEmpty()) { "That archive contains no readable files." }
                var detectedTitle: String? = null
                val emojiMap = mutableMapOf<String, List<String>>()
                entries.firstOrNull { it.first.equals("title.txt", ignoreCase = true) }?.let { (_, b) ->
                    detectedTitle = b.decodeToString().trim().take(64).takeIf { it.isNotEmpty() }
                }
                entries.firstOrNull { it.first.equals("contents.json", ignoreCase = true) }?.let { (_, b) ->
                    runCatching {
                        val obj = LENIENT_JSON.parseToJsonElement(b.decodeToString()) as? JsonObject
                        val packsArr = obj?.get("sticker_packs") as? JsonArray
                        val first = packsArr?.firstOrNull() as? JsonObject
                        if (detectedTitle == null) detectedTitle = first?.get("name").asStr()?.trim()?.take(64)
                        val list = first?.get("stickers") as? JsonArray
                        list?.forEach { raw ->
                            val sObj = raw as? JsonObject ?: return@forEach
                            val file = sObj["image_file"].asStr() ?: return@forEach
                            val emojis = (sObj["emojis"] as? JsonArray)?.mapNotNull { it.asStr() }.orEmpty()
                            if (emojis.isNotEmpty()) emojiMap[file] = emojis
                        }
                    }
                }
                val imageEntries = entries.filter { (name, bytes) ->
                    !name.equals("tray.png", ignoreCase = true) &&
                        !name.equals("tray.webp", ignoreCase = true) &&
                        sniffStickerMime(bytes, "", name).startsWith("image/")
                }.take(MAX_STICKERS_PER_PACK)
                require(imageEntries.isNotEmpty()) { "No sticker images (.webp, .png, .gif, .jpg) were found in that archive." }
                val batchPrefix = kotlin.uuid.Uuid.random().toHexString().take(8)
                val drafts = imageEntries.mapIndexed { idx, (name, bytes) ->
                    CustomStickerDraft(
                        id = "a_${batchPrefix}_${idx + 1}",
                        fileName = name,
                        mimeType = sniffStickerMime(bytes, "", name),
                        rawBytes = bytes,
                        emojis = emojiMap[name].orEmpty(),
                    )
                }
                detectedTitle to drafts
            }
        }

    // ───────── Telegram Sticker Pack Preview & Eager Import ─────────

    /**
     * Fetch a Telegram sticker set's metadata for preview. Uses the user's BYO
     * Bot Token directly against `api.telegram.org` when configured; otherwise
     * uses the Talon relay's opt-in read-only proxy.
     */
    suspend fun previewTelegramPack(input: String): Result<TelegramPackPreview> = withContext(ioDispatcher) {
        runSuspendCatching {
            val setName = parseTelegramPackName(input)
                ?: error("Enter a Telegram sticker pack link (t.me/addstickers/<name>) or pack name.")
            val botToken = telegramBotToken().trim()
            if (botToken.isNotEmpty()) {
                fetchTelegramSetDirect(botToken, setName)
            } else {
                fetchTelegramSetViaRelay(setName)
            }
        }
    }

    /** Thumbnail URL for a Telegram preview sticker (only used in the preview sheet before eager import). */
    fun telegramPreviewThumbUrl(preview: TelegramPackPreview, item: TelegramStickerItem): String? {
        if (preview.viaDirectBot) return null // never embed a user's bot token into a Coil image URL
        val base = relayEndpoint().trimEnd('/')
        val fid = item.thumbFileId ?: item.fileId.takeIf { item.kind == "static" } ?: return null
        return "$base/stickers/telegram/file/${fid.encodeURLPathPart()}"
    }

    /**
     * Eagerly download every sticker in [preview], normalize & upload to the
     * user's own S3/Memex + `pack.json`, save to Room, and sync via `%settings`.
     * Once complete, neither Telegram nor the relay is ever touched again for this pack.
     */
    fun launchImportTelegramPack(
        preview: TelegramPackPreview,
        onComplete: (Result<StickerPackEntity>) -> Unit = {},
    ) {
        scope.launch {
            val res = importTelegramPack(preview)
            onComplete(res)
        }
    }

    suspend fun importTelegramPack(preview: TelegramPackPreview): Result<StickerPackEntity> =
        withContext(scope.coroutineContext + ioDispatcher) {
            runSuspendCatching {
                val stickers = preview.stickers.take(MAX_STICKERS_PER_PACK)
                require(stickers.isNotEmpty()) { "That Telegram sticker pack is empty." }
                val botToken = telegramBotToken().trim()
                val existing = dao.findPackBySource("telegram:${preview.name}")
                val total = stickers.size
                val done = kotlinx.atomicfu.atomic(0)
                val fellBackToStill = kotlinx.atomicfu.atomic(0)
                _jobState.value = StickerJobState.Running("Downloading ${preview.title}…", 0, total)

                val sem = Semaphore(if (preview.viaDirectBot) UPLOAD_CONCURRENCY else RELAY_DOWNLOAD_CONCURRENCY)
                val drafts = coroutineScope {
                    stickers.mapIndexed { idx, item ->
                        async {
                            sem.withPermit {
                                val (bytes, mime, usedFallback) = if (preview.viaDirectBot && botToken.isNotEmpty()) {
                                    downloadTelegramStickerDirect(botToken, item)
                                } else {
                                    downloadTelegramStickerViaRelay(item)
                                }
                                if (usedFallback) fellBackToStill.incrementAndGet()
                                val ext = uploadExtension("", mime) ?: "webp"
                                val n = done.incrementAndGet()
                                _jobState.value = StickerJobState.Running("Downloading ${preview.title}…", n, total)
                                CustomStickerDraft(
                                    id = item.fileUniqueId.ifBlank { "tg_${idx + 1}" },
                                    fileName = "${item.fileUniqueId.ifBlank { "tg_${idx + 1}" }}.$ext",
                                    mimeType = mime,
                                    rawBytes = bytes,
                                    emojis = listOfNotNull(item.emoji.takeIf { it.isNotBlank() }),
                                )
                            }
                        }
                    }.awaitAll()
                }

                val note = if (fellBackToStill.value > 0) {
                    "Animated stickers in this pack were imported as still images."
                } else null

                publishCustomPack(
                    title = preview.title,
                    items = drafts,
                    existingPackId = existing?.packId,
                    source = "telegram:${preview.name}",
                    note = note,
                ).getOrThrow()
            }.onFailure { err ->
                val token = telegramBotToken().trim()
                val safeMsg = scrubToken(err.message ?: "Could not import Telegram sticker pack.", token)
                val safeDetails = scrubToken(io.nisfeb.talon.util.errorDetailsOf(err), token)
                Log.w(TAG, "importTelegramPack failed: $safeMsg", null)
                _jobState.value = StickerJobState.Failed(
                    message = safeMsg,
                    details = safeDetails,
                )
            }
        }

    private suspend fun fetchTelegramSetViaRelay(setName: String): TelegramPackPreview {
        val base = relayEndpoint().trimEnd('/')
        val url = "$base/stickers/telegram/${setName.encodeURLPathPart()}"
        val resp = getWith429Retry(url, timeoutMs = 20_000L)
        when (resp.status.value) {
            503 -> error(
                "Telegram sticker import isn't enabled on this relay. " +
                    "Add a Telegram bot token in Settings → Stickers, or import a .zip pack.",
            )
            404 -> error("Telegram sticker pack \"$setName\" was not found.")
            429 -> error("Too many Telegram sticker imports right now — try again in a few minutes.")
        }
        require(resp.status.isSuccess()) {
            "Relay could not fetch Telegram pack (HTTP ${resp.status.value})."
        }
        val parsed = LENIENT_JSON.decodeFromString<TelegramPackPreview>(resp.bodyAsText())
        return parsed.copy(viaDirectBot = false)
    }

    private suspend fun fetchTelegramSetDirect(botToken: String, setName: String): TelegramPackPreview =
        withScrubbedToken(botToken, "Could not reach Telegram.") {
            val resp = http.get("https://api.telegram.org/bot$botToken/getStickerSet?name=${setName.encodeURLPathPart()}") {
                timeout { requestTimeoutMillis = 20_000 }
            }
            if (resp.status.value == 401) error("Telegram rejected that bot token. Check it in Settings → Stickers.")
            if (resp.status.value == 400 || resp.status.value == 404) error("Telegram sticker pack \"$setName\" was not found.")
            require(resp.status.isSuccess()) { "Telegram returned HTTP ${resp.status.value}." }
            val root = LENIENT_JSON.parseToJsonElement(resp.bodyAsText()) as? JsonObject
                ?: error("Unexpected response from Telegram.")
            if (root["ok"]?.let { (it as? JsonPrimitive)?.booleanOrNull } != true) {
                error(root["description"].asStr() ?: "Telegram could not load \"$setName\".")
            }
            val result = root["result"] as? JsonObject ?: error("Telegram returned no sticker set.")
            val name = result["name"].asStr() ?: setName
            val title = result["title"].asStr() ?: name
            val arr = result["stickers"] as? JsonArray ?: JsonArray(emptyList())
            val items = arr.mapNotNull { el ->
                val o = el as? JsonObject ?: return@mapNotNull null
                val fileId = o["file_id"].asStr() ?: return@mapNotNull null
                val uniqueId = o["file_unique_id"].asStr() ?: fileId
                val isAnim = (o["is_animated"] as? JsonPrimitive)?.booleanOrNull == true
                val isVideo = (o["is_video"] as? JsonPrimitive)?.booleanOrNull == true
                val thumb = (o["thumbnail"] as? JsonObject)?.get("file_id").asStr()
                    ?: (o["thumb"] as? JsonObject)?.get("file_id").asStr()
                TelegramStickerItem(
                    fileId = fileId,
                    fileUniqueId = uniqueId,
                    thumbFileId = thumb,
                    emoji = o["emoji"].asStr().orEmpty(),
                    width = (o["width"] as? JsonPrimitive)?.intOrNull ?: 512,
                    height = (o["height"] as? JsonPrimitive)?.intOrNull ?: 512,
                    kind = when {
                        isAnim -> "animated"
                        isVideo -> "video"
                        else -> "static"
                    },
                )
            }
            TelegramPackPreview(name = name, title = title, stickers = items, viaDirectBot = true)
        }

    /** Returns `(bytes, mimeType, fellBackToStill)`. */
    private suspend fun downloadTelegramStickerViaRelay(item: TelegramStickerItem): Triple<ByteArray, String, Boolean> {
        val base = relayEndpoint().trimEnd('/')
        if (item.kind == "static") {
            val bytes = fetchBytes("$base/stickers/telegram/file/${item.fileId.encodeURLPathPart()}")
            return Triple(bytes, sniffStickerMime(bytes, "image/webp", "sticker.webp"), false)
        }
        // Ask the relay to transcode .tgs / .webm -> animated .webp when possible.
        val transcoded = runSuspendCatching {
            val resp = getWith429Retry(
                "$base/stickers/telegram/file/${item.fileId.encodeURLPathPart()}?transcode=1&kind=${item.kind}",
                timeoutMs = 30_000L,
            )
            if (!resp.status.isSuccess()) return@runSuspendCatching null
            val bytes = resp.readRawBytes()
            if (bytes.size > MAX_DOWNLOAD_BYTES) return@runSuspendCatching null
            val mime = sniffStickerMime(bytes, "", "sticker.webp")
            if (mime == "image/webp" || mime == "image/gif" || mime == "image/png") bytes to mime else null
        }.getOrNull()
        if (transcoded != null) return Triple(transcoded.first, transcoded.second, false)

        // Clean fallback to Telegram's static .webp thumbnail.
        val thumbId = item.thumbFileId ?: error("Animated sticker has no static thumbnail fallback.")
        val thumbBytes = fetchBytes("$base/stickers/telegram/file/${thumbId.encodeURLPathPart()}")
        return Triple(thumbBytes, sniffStickerMime(thumbBytes, "image/webp", "thumb.webp"), true)
    }

    private suspend fun downloadTelegramStickerDirect(botToken: String, item: TelegramStickerItem): Triple<ByteArray, String, Boolean> =
        withScrubbedToken(botToken, "Could not download sticker from Telegram.") {
            val targetFileId = if (item.kind == "static") {
                item.fileId
            } else {
                item.thumbFileId ?: error("Animated Telegram stickers need a relay transcoder or thumbnail.")
            }
            val fileResp = http.get("https://api.telegram.org/bot$botToken/getFile?file_id=${targetFileId.encodeURLPathPart()}") {
                timeout { requestTimeoutMillis = 20_000 }
            }
            require(fileResp.status.isSuccess()) { "Telegram getFile failed (HTTP ${fileResp.status.value})." }
            val root = LENIENT_JSON.parseToJsonElement(fileResp.bodyAsText()) as? JsonObject
                ?: error("Unexpected Telegram getFile response.")
            val path = (root["result"] as? JsonObject)?.get("file_path").asStr()
                ?: error("Telegram did not return a file path.")
            val bytes = fetchBytes("https://api.telegram.org/file/bot$botToken/$path")
            Triple(bytes, sniffStickerMime(bytes, "image/webp", path), item.kind != "static")
        }

    private suspend fun fetchBytes(url: String): ByteArray {
        val resp = getWith429Retry(url, timeoutMs = 30_000L)
        require(resp.status.isSuccess()) { "Download failed (HTTP ${resp.status.value})." }
        val declaredLen = resp.headers[HttpHeaders.ContentLength]?.toLongOrNull()
        require(declaredLen == null || declaredLen <= MAX_DOWNLOAD_BYTES) {
            "Downloaded sticker is too large (${(declaredLen ?: 0L) / 1024} KB)."
        }
        val bytes = resp.readRawBytes()
        require(bytes.isNotEmpty()) { "Downloaded sticker was empty." }
        require(bytes.size <= MAX_DOWNLOAD_BYTES) { "Downloaded sticker is too large." }
        return bytes
    }

    private suspend fun getWith429Retry(url: String, timeoutMs: Long): io.ktor.client.statement.HttpResponse {
        var attempt = 0
        var backoffMs = 400L
        while (true) {
            val resp = http.get(url) { timeout { requestTimeoutMillis = timeoutMs } }
            if (resp.status.value != 429 || attempt >= MAX_429_RETRIES) return resp
            val retryAfterSec = resp.headers[HttpHeaders.RetryAfter]?.toLongOrNull()
            val waitMs = ((retryAfterSec?.times(1000L)) ?: backoffMs).coerceIn(250L, 5_000L)
            delay(waitMs)
            backoffMs = (backoffMs * 2).coerceAtMost(4_000L)
            attempt++
        }
    }

    private suspend fun <T> withScrubbedToken(
        botToken: String,
        fallbackMessage: String,
        block: suspend () -> T,
    ): T {
        try {
            return block()
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            val raw = t.message.orEmpty()
            val safe = scrubToken(raw, botToken).ifBlank { fallbackMessage }
            // Never retain the original Throwable as cause: Ktor timeout exceptions
            // embed the full `/bot<token>/...` URL in their message/stacktrace.
            throw IllegalStateException(safe)
        }
    }

    companion object {
        private const val TAG = "StickerRepo"
        private const val MANIFEST_TIMEOUT_MS = 10_000L
        private const val UPLOAD_CONCURRENCY = 4
        private const val RELAY_DOWNLOAD_CONCURRENCY = 2
        private const val MAX_429_RETRIES = 3
        private const val MAX_DOWNLOAD_BYTES = 2 * 1024 * 1024
        private const val MAX_ARCHIVE_TOTAL_BYTES = 32 * 1024 * 1024
        private val BOT_URL_TOKEN_RE = Regex("""/bot[^/\s?]+""")
        private val LENIENT_JSON = Json { ignoreUnknownKeys = true }

        internal fun scrubToken(text: String, botToken: String): String {
            var s = text.replace(BOT_URL_TOKEN_RE, "/bot<redacted>")
            if (botToken.isNotBlank()) s = s.replace(botToken, "<redacted>")
            return s
        }
    }
}

val LocalStickerRepo = staticCompositionLocalOf<StickerRepo?> { null }
