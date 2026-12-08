package io.nisfeb.talon.relay

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.slf4j.LoggerFactory
import java.io.File
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

@Serializable
data class TelegramStickerDto(
    val fileId: String,
    val fileUniqueId: String,
    val thumbFileId: String? = null,
    val emoji: String = "",
    val width: Int = 512,
    val height: Int = 512,
    val kind: String = "static",
)

@Serializable
data class TelegramStickerSetDto(
    val name: String,
    val title: String,
    val stickers: List<TelegramStickerDto>,
)

sealed interface ProxyResult<out T> {
    data class Ok<T>(val value: T, val contentType: String = "application/json") : ProxyResult<T>
    data class Error(val status: Int, val message: String) : ProxyResult<Nothing>
}

/**
 * Sliding-window rate limiter protecting the relay's Telegram Bot API token
 * against both per-IP bursts and global abuse.
 */
internal class SlidingWindowLimiter(
    private val maxRequests: Int,
    private val windowMs: Long,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
) {
    private val buckets = HashMap<String, ArrayDeque<Long>>()

    @Synchronized
    fun hasCapacity(key: String): Boolean {
        val now = nowMs()
        val cutoff = now - windowMs
        val q = buckets[key] ?: return maxRequests > 0
        while (q.isNotEmpty() && q.first() <= cutoff) q.removeFirst()
        return q.size < maxRequests
    }

    @Synchronized
    fun record(key: String) {
        val now = nowMs()
        val cutoff = now - windowMs
        val q = buckets.getOrPut(key) { ArrayDeque() }
        while (q.isNotEmpty() && q.first() <= cutoff) q.removeFirst()
        q.addLast(now)
        // Opportunistic prune so long-running processes never leak IP keys.
        if (buckets.size > 4_096) {
            buckets.entries.removeIf { (_, deque) -> deque.isEmpty() || deque.last() <= cutoff }
        }
    }

    @Synchronized
    fun allow(key: String): Boolean {
        if (!hasCapacity(key)) return false
        record(key)
        return true
    }
}

/**
 * Optional read-only, rate-limited, aggressively cached Telegram Bot API proxy
 * for one-time sticker pack imports.
 *
 * Activated only when `TELEGRAM_BOT_TOKEN` is set in the environment. The bot
 * token never leaves this process and is never included in responses or errors.
 */
class TelegramStickerProxy(
    private val botToken: String,
    private val httpClient: OkHttpClient,
    private val apiBase: String = "https://api.telegram.org",
    private val cacheDir: File? = null,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
    private val transcoder: (ByteArray, String) -> ByteArray? = ::defaultTranscodeToAnimatedWebp,
    globalPerSecond: Int = 20,
    globalPerHour: Int = 1_200,
    perIpSetsPerHour: Int = 15,
    perIpFilesPerHour: Int = 400,
) {
    private val log = LoggerFactory.getLogger("TelegramStickerProxy")
    private val rateLock = Any()
    private val globalSec = SlidingWindowLimiter(globalPerSecond, 1_000L, nowMs)
    private val globalHour = SlidingWindowLimiter(globalPerHour, 3_600_000L, nowMs)
    private val ipSetsHour = SlidingWindowLimiter(perIpSetsPerHour, 3_600_000L, nowMs)
    private val ipFilesHour = SlidingWindowLimiter(perIpFilesPerHour, 3_600_000L, nowMs)

    private fun checkAndConsume(perIp: SlidingWindowLimiter, clientIp: String): Boolean = synchronized(rateLock) {
        if (!globalSec.hasCapacity("g") || !globalHour.hasCapacity("g") || !perIp.hasCapacity(clientIp)) {
            return false
        }
        globalSec.record("g")
        globalHour.record("g")
        perIp.record(clientIp)
        true
    }

    private data class CachedSet(val dto: TelegramStickerSetDto, val storedAtMs: Long)
    private val setCache = object : LinkedHashMap<String, CachedSet>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedSet>): Boolean = size > MAX_CACHED_SETS
    }
    private val memFileCache = LinkedHashMap<String, Pair<ByteArray, String>>(64, 0.75f, true)
    private var memCacheBytes = 0L

    private fun putMemCache(key: String, bytes: ByteArray, mime: String) {
        synchronized(memFileCache) {
            memFileCache.remove(key)?.let { memCacheBytes -= it.first.size }
            memFileCache[key] = bytes to mime
            memCacheBytes += bytes.size
            val it = memFileCache.entries.iterator()
            while ((memFileCache.size > MAX_MEM_FILES || memCacheBytes > MAX_MEM_CACHE_BYTES) && it.hasNext()) {
                val eldest = it.next()
                memCacheBytes -= eldest.value.first.size
                it.remove()
            }
        }
    }

    fun getStickerSet(setName: String, clientIp: String): ProxyResult<TelegramStickerSetDto> {
        if (!SET_NAME_RE.matches(setName)) {
            return ProxyResult.Error(400, "invalid sticker set name")
        }
        val cacheKey = setName.lowercase()
        synchronized(setCache) {
            setCache[cacheKey]?.takeIf { nowMs() - it.storedAtMs < SET_CACHE_TTL_MS }?.let {
                return ProxyResult.Ok(it.dto)
            }
        }
        if (!checkAndConsume(ipSetsHour, clientIp)) {
            return ProxyResult.Error(429, "rate limit exceeded")
        }

        val url = "${apiBase.trimEnd('/')}/bot$botToken/getStickerSet?name=${URLEncoder.encode(setName, Charsets.UTF_8)}"
        val req = Request.Builder().url(url).get().build()
        val (code, body) = runCatching {
            httpClient.newCall(req).execute().use { resp ->
                resp.code to resp.body.string()
            }
        }.getOrElse { err ->
            log.warn("getStickerSet($setName) network error: ${scrub(err.message)}")
            return ProxyResult.Error(502, "telegram upstream unreachable")
        }

        if (code == 400 || code == 404) return ProxyResult.Error(404, "sticker set not found")
        if (code == 429) return ProxyResult.Error(429, "telegram upstream rate limited")
        if (code !in 200..299) {
            log.warn("getStickerSet($setName) upstream HTTP $code")
            return ProxyResult.Error(502, "telegram upstream error")
        }

        val parsed = runCatching { parseStickerSet(body, setName) }.getOrElse { err ->
            log.warn("getStickerSet($setName) parse error: ${scrub(err.message)}")
            return ProxyResult.Error(502, "invalid telegram response")
        }
        if (parsed == null) return ProxyResult.Error(404, "sticker set not found")

        synchronized(setCache) { setCache[cacheKey] = CachedSet(parsed, nowMs()) }
        return ProxyResult.Ok(parsed)
    }

    fun getStickerFile(
        fileId: String,
        transcode: Boolean,
        kind: String?,
        clientIp: String,
    ): ProxyResult<ByteArray> {
        if (!FILE_ID_RE.matches(fileId)) {
            return ProxyResult.Error(400, "invalid file id")
        }
        val cacheKey = if (transcode) "${fileId}_webp" else fileId
        readCachedFile(cacheKey)?.let { (bytes, mime) ->
            return ProxyResult.Ok(bytes, contentType = mime)
        }
        if (!checkAndConsume(ipFilesHour, clientIp)) {
            return ProxyResult.Error(429, "rate limit exceeded")
        }

        val getFileUrl = "${apiBase.trimEnd('/')}/bot$botToken/getFile?file_id=${URLEncoder.encode(fileId, Charsets.UTF_8)}"
        val filePath = runCatching {
            httpClient.newCall(Request.Builder().url(getFileUrl).get().build()).execute().use { resp ->
                if (resp.code == 400 || resp.code == 404) return ProxyResult.Error(404, "sticker file not found")
                if (!resp.isSuccessful) return ProxyResult.Error(502, "telegram upstream error")
                val obj = RelayJson.parseToJsonElement(resp.body.string()) as? JsonObject
                val ok = (obj?.get("ok") as? JsonPrimitive)?.booleanOrNull == true
                if (!ok) return ProxyResult.Error(404, "sticker file not found")
                ((obj.get("result") as? JsonObject)?.get("file_path") as? JsonPrimitive)?.content
            }
        }.getOrElse { err ->
            log.warn("getFile network error: ${scrub(err.message)}")
            return ProxyResult.Error(502, "telegram upstream unreachable")
        } ?: return ProxyResult.Error(404, "sticker file not found")

        val downloadUrl = "${apiBase.trimEnd('/')}/file/bot$botToken/$filePath"
        val rawBytes = runCatching {
            httpClient.newCall(Request.Builder().url(downloadUrl).get().build()).execute().use { resp ->
                if (!resp.isSuccessful) return ProxyResult.Error(502, "telegram file download failed")
                val stream = resp.body.byteStream()
                val buf = java.io.ByteArrayOutputStream()
                val chunk = ByteArray(8192)
                var total = 0
                while (true) {
                    val n = stream.read(chunk)
                    if (n <= 0) break
                    total += n
                    if (total > MAX_DOWNLOAD_BYTES) return ProxyResult.Error(413, "sticker file too large")
                    buf.write(chunk, 0, n)
                }
                buf.toByteArray()
            }
        }.getOrElse { err ->
            log.warn("file download network error: ${scrub(err.message)}")
            return ProxyResult.Error(502, "telegram upstream unreachable")
        }

        val ext = filePath.substringAfterLast('.', "").lowercase()
        val effectiveKind = kind ?: when (ext) {
            "tgs" -> "animated"
            "webm" -> "video"
            else -> "static"
        }

        if (transcode && (effectiveKind == "animated" || effectiveKind == "video" || ext == "tgs" || ext == "webm")) {
            val converted = runCatching { transcoder(rawBytes, effectiveKind) }.getOrNull()
                ?: return ProxyResult.Error(422, "transcoding unavailable")
            writeCachedFile(cacheKey, converted, "image/webp")
            return ProxyResult.Ok(converted, contentType = "image/webp")
        }

        val mime = when (ext) {
            "webp" -> "image/webp"
            "png" -> "image/png"
            "gif" -> "image/gif"
            "jpg", "jpeg" -> "image/jpeg"
            "webm" -> "video/webm"
            "tgs" -> "application/x-tgsticker"
            else -> "application/octet-stream"
        }
        writeCachedFile(cacheKey, rawBytes, mime)
        return ProxyResult.Ok(rawBytes, contentType = mime)
    }

    private fun parseStickerSet(body: String, fallbackName: String): TelegramStickerSetDto? {
        val root = RelayJson.parseToJsonElement(body) as? JsonObject ?: return null
        if ((root["ok"] as? JsonPrimitive)?.booleanOrNull != true) return null
        val result = root["result"] as? JsonObject ?: return null
        val name = (result["name"] as? JsonPrimitive)?.content ?: fallbackName
        val title = (result["title"] as? JsonPrimitive)?.content ?: name
        val arr = result["stickers"] as? JsonArray ?: JsonArray(emptyList())
        val items = arr.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            val fid = (o["file_id"] as? JsonPrimitive)?.content ?: return@mapNotNull null
            val uid = (o["file_unique_id"] as? JsonPrimitive)?.content ?: fid
            val isAnim = (o["is_animated"] as? JsonPrimitive)?.booleanOrNull == true
            val isVideo = (o["is_video"] as? JsonPrimitive)?.booleanOrNull == true
            val thumb = ((o["thumbnail"] as? JsonObject)?.get("file_id") as? JsonPrimitive)?.content
                ?: ((o["thumb"] as? JsonObject)?.get("file_id") as? JsonPrimitive)?.content
            TelegramStickerDto(
                fileId = fid,
                fileUniqueId = uid,
                thumbFileId = thumb,
                emoji = (o["emoji"] as? JsonPrimitive)?.content.orEmpty(),
                width = (o["width"] as? JsonPrimitive)?.intOrNull ?: 512,
                height = (o["height"] as? JsonPrimitive)?.intOrNull ?: 512,
                kind = when {
                    isAnim -> "animated"
                    isVideo -> "video"
                    else -> "static"
                },
            )
        }
        return TelegramStickerSetDto(name = name, title = title, stickers = items)
    }

    private fun readCachedFile(key: String): Pair<ByteArray, String>? {
        synchronized(memFileCache) { memFileCache[key]?.let { return it } }
        val dir = cacheDir ?: return null
        val safe = safeCacheName(key)
        val data = File(dir, "$safe.bin")
        val meta = File(dir, "$safe.mime")
        if (!data.isFile || !meta.isFile) return null
        return runCatching {
            data.setLastModified(nowMs())
            val bytes = data.readBytes()
            val mime = meta.readText().trim().ifBlank { "image/webp" }
            putMemCache(key, bytes, mime)
            bytes to mime
        }.getOrNull()
    }

    private fun writeCachedFile(key: String, bytes: ByteArray, mime: String) {
        putMemCache(key, bytes, mime)
        val dir = cacheDir ?: return
        runCatching {
            dir.mkdirs()
            val safe = safeCacheName(key)
            val tmp = File(dir, "$safe.part")
            tmp.writeBytes(bytes)
            tmp.renameTo(File(dir, "$safe.bin"))
            File(dir, "$safe.mime").writeText(mime)
            pruneDiskCache(dir)
        }
    }

    private fun pruneDiskCache(dir: File) {
        val bins = dir.listFiles { f -> f.isFile && f.name.endsWith(".bin") } ?: return
        var total = bins.sumOf { it.length() }
        if (total <= MAX_DISK_CACHE_BYTES) return
        for (f in bins.sortedBy { it.lastModified() }) {
            if (total <= MAX_DISK_CACHE_BYTES * 3 / 4) break
            total -= f.length()
            val base = f.name.removeSuffix(".bin")
            f.delete()
            File(dir, "$base.mime").delete()
        }
    }

    private fun safeCacheName(key: String): String =
        java.security.MessageDigest.getInstance("SHA-256")
            .digest(key.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    private fun scrub(msg: String?): String =
        msg.orEmpty().replace(botToken, "<redacted>")

    companion object {
        private val SET_NAME_RE = Regex("""^[A-Za-z][A-Za-z0-9_]{0,63}$""")
        private val FILE_ID_RE = Regex("""^[A-Za-z0-9_-]{8,128}$""")
        private const val SET_CACHE_TTL_MS = 24L * 60 * 60 * 1000
        private const val MAX_CACHED_SETS = 500
        private const val MAX_MEM_FILES = 128
        private const val MAX_MEM_CACHE_BYTES = 32L * 1024 * 1024
        private const val MAX_DOWNLOAD_BYTES = 2 * 1024 * 1024
        private const val MAX_DISK_CACHE_BYTES = 256L * 1024 * 1024
    }
}

private val transcodePermits = java.util.concurrent.Semaphore(2)
private val transcodeLog = LoggerFactory.getLogger("TelegramStickerTranscode")

internal fun stickerTranscodeCommand(kind: String, inPath: String, outPath: String): List<String>? =
    when (kind) {
        "video" -> listOf(
            "ffmpeg", "-y", "-v", "error",
            "-c:v", "libvpx-vp9", "-i", inPath,
            "-an",
            "-vf", "fps=20,scale=256:256:force_original_aspect_ratio=decrease",
            "-c:v", "libwebp_anim", "-lossless", "0", "-q:v", "75", "-loop", "0",
            outPath,
        )
        "animated" -> listOf(
            "lottie_convert.py",
            "--width", "256",
            "--height", "256",
            "--fps", "20",
            inPath,
            outPath,
        )
        else -> null
    }

/**
 * Best-effort server-side transcoder turning `.webm` (VP9+alpha) or `.tgs`
 * (gzipped Lottie) into animated `.webp` using system `ffmpeg` / `lottie_convert.py`
 * when installed on the relay host. Drains child output to avoid pipe deadlocks
 * and bounds concurrency to 2 processes. Returns null if unavailable or on
 * timeout so the client falls back cleanly to Telegram's static `.webp` thumbnail.
 */
internal fun defaultTranscodeToAnimatedWebp(bytes: ByteArray, kind: String): ByteArray? {
    if (!transcodePermits.tryAcquire(5, TimeUnit.SECONDS)) {
        transcodeLog.warn("sticker transcode ($kind) skipped: concurrency permits exhausted")
        return null
    }
    var tmpDir: File? = null
    return try {
        val dir = java.nio.file.Files.createTempDirectory("talon-sticker-").toFile().also { tmpDir = it }
        val inExt = when (kind) {
            "video" -> "webm"
            "animated" -> "tgs"
            else -> return null
        }
        val inFile = File(dir, "in.$inExt").apply { writeBytes(bytes) }
        val outFile = File(dir, "out.webp")
        val cmd = stickerTranscodeCommand(kind, inFile.absolutePath, outFile.absolutePath) ?: return null
        val proc = runCatching {
            ProcessBuilder(cmd).redirectErrorStream(true).start()
        }.onFailure { err ->
            transcodeLog.warn("sticker transcode ($kind) could not start ${cmd.first()}: ${err.message}")
        }.getOrNull() ?: return null
        val outputBuf = java.io.ByteArrayOutputStream()
        val drainer = Thread({
            runCatching {
                proc.inputStream.use { input ->
                    val chunk = ByteArray(4096)
                    while (true) {
                        val n = input.read(chunk)
                        if (n <= 0) break
                        if (outputBuf.size() < 4096) {
                            outputBuf.write(chunk, 0, n.coerceAtMost(4096 - outputBuf.size()))
                        }
                    }
                }
            }
        }, "sticker-transcode-drain").apply {
            isDaemon = true
            start()
        }
        val finished = proc.waitFor(25, TimeUnit.SECONDS)
        if (!finished) {
            proc.destroyForcibly()
            drainer.join(500)
            transcodeLog.warn("sticker transcode ($kind) timed out after 25s")
            return null
        }
        drainer.join(1_000)
        if (proc.exitValue() != 0 || !outFile.isFile) {
            val detail = outputBuf.toString(Charsets.UTF_8).trim().replace('\n', ' ').take(300)
            transcodeLog.warn("sticker transcode ($kind) failed (exit=${proc.exitValue()}): $detail")
            return null
        }
        val outBytes = outFile.readBytes()
        if (outBytes.isEmpty() || outBytes.size > 1024 * 1024) {
            transcodeLog.warn("sticker transcode ($kind) output rejected (size=${outBytes.size})")
            null
        } else {
            outBytes
        }
    } finally {
        tmpDir?.deleteRecursively()
        transcodePermits.release()
    }
}
