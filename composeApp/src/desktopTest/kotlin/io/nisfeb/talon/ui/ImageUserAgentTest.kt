package io.nisfeb.talon.ui

import coil3.PlatformContext
import coil3.request.CachePolicy
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import com.sun.net.httpserver.HttpServer
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.http.HttpHeaders
import io.nisfeb.talon.util.DEFAULT_USER_AGENT
import io.nisfeb.talon.util.createAppHttpClient
import io.nisfeb.talon.util.createImageKtorHttpClient
import io.nisfeb.talon.util.httpEngineFactory
import io.nisfeb.talon.util.newImageOkHttpClient
import io.nisfeb.talon.util.sharedOkHttp
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Surface
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Verifies that image loads (Coil) and image downloads ([DesktopImageDownloader]
 * / [sharedOkHttp]) send [DEFAULT_USER_AGENT] rather than OkHttp's built-in
 * `okhttp/x.y.z` header, which some S3/media hosts (e.g. s3.xox.st) reject
 * with 403 Forbidden.
 */
class ImageUserAgentTest {

    private fun solidPngBytes(): ByteArray {
        val surface = Surface.makeRasterN32Premul(8, 8)
        surface.canvas.clear(0xFF336699.toInt())
        val image = surface.makeImageSnapshot()
        try {
            return image.encodeToData(EncodedImageFormat.PNG)!!.bytes
        } finally {
            image.close()
            surface.close()
        }
    }

    private fun withAntiOkHttpImageServer(
        png: ByteArray = solidPngBytes(),
        block: suspend (baseUrl: String, receivedAgents: List<String?>) -> Unit,
    ) {
        val received = CopyOnWriteArrayList<String?>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/ok.png") { ex ->
                val ua = ex.requestHeaders.getFirst("User-Agent")
                received += ua
                val blocked = ua.isNullOrBlank() ||
                    ua.startsWith("okhttp/", ignoreCase = true) ||
                    ua.startsWith("Java/", ignoreCase = true)
                if (blocked) {
                    val body = "403 Forbidden".toByteArray()
                    ex.responseHeaders.add("Content-Type", "text/html")
                    ex.sendResponseHeaders(403, body.size.toLong())
                    ex.responseBody.use { it.write(body) }
                } else {
                    ex.responseHeaders.add("Content-Type", "image/png")
                    ex.sendResponseHeaders(200, png.size.toLong())
                    ex.responseBody.use { it.write(png) }
                }
            }
            createContext("/forbidden.png") { ex ->
                received += ex.requestHeaders.getFirst("User-Agent")
                val body = "403 Forbidden".toByteArray()
                ex.responseHeaders.add("Content-Type", "text/html")
                ex.sendResponseHeaders(403, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
            start()
        }
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            runBlocking { block(base, received) }
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `talonImageLoader sends Groundwire User-Agent and loads image from host blocking okhttp`() =
        withAntiOkHttpImageServer { base, received ->
            val loader = talonImageLoader(PlatformContext.INSTANCE)
            try {
                val result = loader.execute(
                    ImageRequest.Builder(PlatformContext.INSTANCE)
                        .data("$base/ok.png")
                        .memoryCachePolicy(CachePolicy.DISABLED)
                        .diskCachePolicy(CachePolicy.DISABLED)
                        .build(),
                )
                assertIs<SuccessResult>(result, "Expected image load to succeed, got: $result")
                assertEquals(listOf(DEFAULT_USER_AGENT), received)
            } finally {
                loader.shutdown()
            }
        }

    @Test
    fun `talonImageLoader returns ErrorResult when image host refuses with 403`() =
        withAntiOkHttpImageServer { base, received ->
            val loader = talonImageLoader(PlatformContext.INSTANCE)
            try {
                val result = loader.execute(
                    ImageRequest.Builder(PlatformContext.INSTANCE)
                        .data("$base/forbidden.png")
                        .memoryCachePolicy(CachePolicy.DISABLED)
                        .diskCachePolicy(CachePolicy.DISABLED)
                        .build(),
                )
                assertIs<ErrorResult>(result)
                assertEquals(listOf(DEFAULT_USER_AGENT), received)
            } finally {
                loader.shutdown()
            }
        }

    @Test
    fun `DesktopImageDownloader sends Groundwire User-Agent and saves image`() =
        withAntiOkHttpImageServer { base, received ->
            val downloader = DesktopImageDownloader(sharedOkHttp)
            val result = downloader.saveImage("$base/ok.png")
            val saved = assertIs<SaveResult.Saved>(result, "Expected save to succeed, got: $result")
            try {
                assertTrue(File(saved.location).length() > 0L)
                assertEquals(listOf(DEFAULT_USER_AGENT), received)
            } finally {
                File(saved.location).delete()
            }
        }

    @Test
    fun `sharedOkHttp preserves explicit User-Agent and replaces blank or missing`() =
        withAntiOkHttpImageServer { base, received ->
            val customReq = Request.Builder()
                .url("$base/ok.png")
                .header("User-Agent", "CustomCaller/2.0")
                .build()
            sharedOkHttp.newCall(customReq).execute().use { resp ->
                assertEquals(200, resp.code)
            }

            val blankReq = Request.Builder()
                .url("$base/ok.png")
                .header("User-Agent", "   ")
                .build()
            sharedOkHttp.newCall(blankReq).execute().use { resp ->
                assertEquals(200, resp.code)
            }

            val bareReq = Request.Builder()
                .url("$base/ok.png")
                .build()
            sharedOkHttp.newCall(bareReq).execute().use { resp ->
                assertEquals(200, resp.code)
            }

            assertEquals(listOf("CustomCaller/2.0", DEFAULT_USER_AGENT, DEFAULT_USER_AGENT), received)
        }

    @Test
    fun `createAppHttpClient and createImageKtorHttpClient send Groundwire User-Agent and preserve explicit UA`() =
        withAntiOkHttpImageServer { base, received ->
            // Do not close clients backed by sharedOkHttp (closing shuts down the shared dispatcher).
            val appClient = createAppHttpClient()
            assertEquals(200, appClient.get("$base/ok.png").status.value)
            assertEquals(
                200,
                appClient.get("$base/ok.png") {
                    header(HttpHeaders.UserAgent, "Talon-UpdateChecker")
                }.status.value,
            )

            val imageKtorClient = createImageKtorHttpClient(httpEngineFactory())
            assertEquals(200, imageKtorClient.get("$base/ok.png").status.value)

            assertEquals(
                listOf(DEFAULT_USER_AGENT, "Talon-UpdateChecker", DEFAULT_USER_AGENT),
                received,
            )
        }

    @Test
    fun `newImageOkHttpClient uses bounded read timeout while sharedOkHttp stays unbounded for SSE`() {
        assertEquals(0, sharedOkHttp.readTimeoutMillis)
        val imageClient = newImageOkHttpClient()
        assertEquals(15_000, imageClient.readTimeoutMillis)
        assertEquals(sharedOkHttp.connectionPool, imageClient.connectionPool)
        assertEquals(sharedOkHttp.dispatcher, imageClient.dispatcher)
    }
}
