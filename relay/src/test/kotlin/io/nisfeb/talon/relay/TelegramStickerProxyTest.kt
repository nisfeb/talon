package io.nisfeb.talon.relay

import com.sun.net.httpserver.HttpServer
import okhttp3.OkHttpClient
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class TelegramStickerProxyTest {
    private val secretToken = "999888:SUPER_SECRET_BOT_TOKEN_XYZ"
    private val tmpDirs = mutableListOf<File>()
    private val servers = mutableListOf<HttpServer>()

    @AfterTest
    fun tearDown() {
        servers.forEach { runCatching { it.stop(0) } }
        tmpDirs.forEach { runCatching { it.deleteRecursively() } }
    }

    private fun startUpstream(handler: (path: String, query: String?) -> Pair<Int, ByteArray>): String {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            val (code, body) = handler(ex.requestURI.path, ex.requestURI.query)
            ex.sendResponseHeaders(code, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.start()
        servers += server
        return "http://127.0.0.1:${server.address.port}"
    }

    private fun tempCacheDir(): File = createTempDirectory("tg-proxy-test-").toFile().also { tmpDirs += it }

    @Test
    fun `getStickerSet parses static, animated, and video stickers and caches for 24h`() {
        val calls = AtomicInteger(0)
        val clock = AtomicLong(1_000_000L)
        val base = startUpstream { path, query ->
            calls.incrementAndGet()
            assertEquals("/bot$secretToken/getStickerSet", path)
            assertEquals("name=CatsPack", query)
            200 to """
                {
                  "ok": true,
                  "result": {
                    "name": "CatsPack",
                    "title": "Cool Cats",
                    "stickers": [
                      {"file_id":"f_static","file_unique_id":"u1","emoji":"🐱","width":512,"height":400,"is_animated":false,"is_video":false},
                      {"file_id":"f_anim","file_unique_id":"u2","emoji":"🎉","width":512,"height":512,"is_animated":true,"is_video":false,"thumbnail":{"file_id":"f_anim_thumb"}},
                      {"file_id":"f_vid","file_unique_id":"u3","emoji":"🔥","width":512,"height":512,"is_animated":false,"is_video":true,"thumb":{"file_id":"f_vid_thumb"}}
                    ]
                  }
                }
            """.trimIndent().encodeToByteArray()
        }
        val proxy = TelegramStickerProxy(
            botToken = secretToken,
            httpClient = OkHttpClient(),
            apiBase = base,
            cacheDir = tempCacheDir(),
            nowMs = { clock.get() },
        )

        val first = assertIs<ProxyResult.Ok<TelegramStickerSetDto>>(proxy.getStickerSet("CatsPack", "10.0.0.1"))
        assertEquals("Cool Cats", first.value.title)
        assertEquals(3, first.value.stickers.size)
        assertEquals("static", first.value.stickers[0].kind)
        assertEquals("animated", first.value.stickers[1].kind)
        assertEquals("f_anim_thumb", first.value.stickers[1].thumbFileId)
        assertEquals("video", first.value.stickers[2].kind)
        assertEquals("f_vid_thumb", first.value.stickers[2].thumbFileId)
        assertEquals(1, calls.get())

        // Second call (case-insensitive) within 24h hits cache with 0 upstream calls.
        val second = assertIs<ProxyResult.Ok<TelegramStickerSetDto>>(proxy.getStickerSet("catspack", "10.0.0.2"))
        assertEquals("Cool Cats", second.value.title)
        assertEquals(1, calls.get())

        // After 24h TTL expires, refetches from upstream.
        clock.addAndGet(25L * 60 * 60 * 1000)
        assertIs<ProxyResult.Ok<TelegramStickerSetDto>>(proxy.getStickerSet("CatsPack", "10.0.0.2"))
        assertEquals(2, calls.get())
    }

    @Test
    fun `invalid set name and file id are rejected with 400 without hitting upstream`() {
        val calls = AtomicInteger(0)
        val base = startUpstream { _, _ ->
            calls.incrementAndGet()
            200 to ByteArray(0)
        }
        val proxy = TelegramStickerProxy(botToken = secretToken, httpClient = OkHttpClient(), apiBase = base)

        val badSet = assertIs<ProxyResult.Error>(proxy.getStickerSet("../evil?x=1", "10.0.0.1"))
        assertEquals(400, badSet.status)
        val badFile = assertIs<ProxyResult.Error>(proxy.getStickerFile("bad/id", transcode = false, kind = null, clientIp = "10.0.0.1"))
        assertEquals(400, badFile.status)
        assertEquals(0, calls.get())
    }

    @Test
    fun `bot token never leaks in error responses`() {
        val proxy = TelegramStickerProxy(
            botToken = secretToken,
            httpClient = OkHttpClient(),
            apiBase = "http://127.0.0.1:1",
        )
        val err = assertIs<ProxyResult.Error>(proxy.getStickerSet("CatsPack", "10.0.0.1"))
        assertEquals(502, err.status)
        assertTrue(secretToken !in err.message, "bot token leaked: ${err.message}")
    }

    @Test
    fun `getStickerFile downloads, caches on disk, and transcodes with 422 fallback`() {
        val calls = AtomicInteger(0)
        val webpBytes = "RIFF\u0000\u0000\u0000\u0000WEBP".encodeToByteArray()
        val webmBytes = byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte(), 1, 2, 3)
        val transcodedWebp = "RIFF\u0008\u0000\u0000\u0000WEBPVP8X".encodeToByteArray()
        val base = startUpstream { path, query ->
            calls.incrementAndGet()
            when {
                path == "/bot$secretToken/getFile" && query == "file_id=f_static" ->
                    200 to """{"ok":true,"result":{"file_path":"stickers/s1.webp"}}""".encodeToByteArray()
                path == "/file/bot$secretToken/stickers/s1.webp" -> 200 to webpBytes
                path == "/bot$secretToken/getFile" && query == "file_id=f_video_1" ->
                    200 to """{"ok":true,"result":{"file_path":"stickers/v1.webm"}}""".encodeToByteArray()
                path == "/file/bot$secretToken/stickers/v1.webm" -> 200 to webmBytes
                else -> 404 to """{"ok":false}""".encodeToByteArray()
            }
        }
        val cache = tempCacheDir()
        var allowTranscode = true
        val proxy = TelegramStickerProxy(
            botToken = secretToken,
            httpClient = OkHttpClient(),
            apiBase = base,
            cacheDir = cache,
            transcoder = { _, kind -> if (allowTranscode && kind == "video") transcodedWebp else null },
        )

        val static1 = assertIs<ProxyResult.Ok<ByteArray>>(proxy.getStickerFile("f_static", transcode = false, kind = "static", clientIp = "1.2.3.4"))
        assertEquals("image/webp", static1.contentType)
        assertContentEquals(webpBytes, static1.value)
        assertEquals(2, calls.get()) // getFile + file download

        // Second fetch served from cache (0 extra upstream calls).
        val static2 = assertIs<ProxyResult.Ok<ByteArray>>(proxy.getStickerFile("f_static", transcode = false, kind = "static", clientIp = "5.6.7.8"))
        assertContentEquals(webpBytes, static2.value)
        assertEquals(2, calls.get())

        // Video transcode succeeds when transcoder produces animated WebP.
        val vidOk = assertIs<ProxyResult.Ok<ByteArray>>(proxy.getStickerFile("f_video_1", transcode = true, kind = "video", clientIp = "1.2.3.4"))
        assertEquals("image/webp", vidOk.contentType)
        assertContentEquals(transcodedWebp, vidOk.value)

        // When transcoder is unavailable on a fresh cache, returns 422 so client falls back to thumbnail.
        allowTranscode = false
        val proxyNoTranscode = TelegramStickerProxy(
            botToken = secretToken,
            httpClient = OkHttpClient(),
            apiBase = base,
            cacheDir = tempCacheDir(),
            transcoder = { _, _ -> null },
        )
        val vidFallback = assertIs<ProxyResult.Error>(proxyNoTranscode.getStickerFile("f_video_1", transcode = true, kind = "video", clientIp = "1.2.3.4"))
        assertEquals(422, vidFallback.status)
    }

    @Test
    fun `rate limiter rejects excess uncached requests with 429`() {
        val base = startUpstream { _, _ ->
            200 to """{"ok":true,"result":{"name":"A","title":"A","stickers":[]}}""".encodeToByteArray()
        }
        val proxy = TelegramStickerProxy(
            botToken = secretToken,
            httpClient = OkHttpClient(),
            apiBase = base,
            perIpSetsPerHour = 2,
            globalPerSecond = 10,
            globalPerHour = 100,
        )
        assertIs<ProxyResult.Ok<*>>(proxy.getStickerSet("Pack1", "9.9.9.9"))
        assertIs<ProxyResult.Ok<*>>(proxy.getStickerSet("Pack2", "9.9.9.9"))
        val limited = assertIs<ProxyResult.Error>(proxy.getStickerSet("Pack3", "9.9.9.9"))
        assertEquals(429, limited.status)
        // Different IP is still allowed.
        assertIs<ProxyResult.Ok<*>>(proxy.getStickerSet("Pack3", "8.8.8.8"))
    }

    @Test
    fun `global rate limit rejection does not consume the caller per-IP quota`() {
        val clock = AtomicLong(10_000L)
        val base = startUpstream { _, _ ->
            200 to """{"ok":true,"result":{"name":"A","title":"A","stickers":[]}}""".encodeToByteArray()
        }
        val proxy = TelegramStickerProxy(
            botToken = secretToken,
            httpClient = OkHttpClient(),
            apiBase = base,
            nowMs = { clock.get() },
            globalPerSecond = 1,
            globalPerHour = 100,
            perIpSetsPerHour = 1,
        )
        // IP A consumes the 1/sec global slot.
        assertIs<ProxyResult.Ok<*>>(proxy.getStickerSet("PackA", "1.1.1.1"))
        // IP B hits the global 1/sec cap, so its own per-IP quota must remain intact.
        val limited = assertIs<ProxyResult.Error>(proxy.getStickerSet("PackB", "2.2.2.2"))
        assertEquals(429, limited.status)
        // 2 seconds later, IP B succeeds on its still-unused per-IP slot.
        clock.addAndGet(2_000L)
        assertIs<ProxyResult.Ok<*>>(proxy.getStickerSet("PackB", "2.2.2.2"))
    }

    @Test
    fun `transcode command targets 256px 20fps animated webp for both video and lottie`() {
        val videoCmd = stickerTranscodeCommand("video", "/tmp/in.webm", "/tmp/out.webp")!!
        assertEquals("ffmpeg", videoCmd.first())
        assertTrue("libvpx-vp9" in videoCmd)
        assertTrue("libwebp_anim" in videoCmd)
        assertTrue(videoCmd.any { "fps=20" in it && "scale=256:256" in it })

        val animCmd = stickerTranscodeCommand("animated", "/tmp/in.tgs", "/tmp/out.webp")!!
        assertEquals("lottie_convert.py", animCmd.first())
        assertTrue("--width" in animCmd && "256" in animCmd)
        assertTrue("--fps" in animCmd && "20" in animCmd)

        assertEquals(null, stickerTranscodeCommand("static", "/tmp/in.webp", "/tmp/out.webp"))
    }
}
