package io.nisfeb.talon.util

import com.sun.net.httpserver.HttpServer
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttpConfig
import io.ktor.client.request.get
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Request
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * All clients used to share one set of threads. Closing any one of them
 * stopped every request in the app until a restart. Found 2026-12-28.
 */
class ClosingOneClientTest {
    private fun threadsOf(client: HttpClient) =
        (client.engine.config as OkHttpConfig).preconfigured!!.dispatcher.executorService

    @Test
    fun `the others still work`() = runBlocking {
        val threads = Executors.newCachedThreadPool()
        val arrived = CountDownLatch(2)
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
            executor = threads
            createContext("/slow") { arrived.countDown(); Thread.sleep(1000); it.sendResponseHeaders(204, -1); it.close() }
            createContext("/") { it.sendResponseHeaders(204, -1); it.close() }
            start()
        }
        val url = "http://127.0.0.1:${server.address.port}/"
        val app = createAppHttpClient()
        val download = createAppHttpClient()
        try {
            assertEquals(204, app.get(url).status.value)
            assertEquals(204, download.get(url).status.value)
            val midway = async(Dispatchers.IO) { app.get("${url}slow").status.value }
            val itsOwn = async(Dispatchers.IO) { download.get("${url}slow").status.value }
            assertTrue(arrived.await(10, TimeUnit.SECONDS))
            download.close()
            assertEquals(204, itsOwn.await(), "the closed client's own request, midway")
            withTimeout(10_000) { while (!threadsOf(download).isShutdown) delay(10) }
            assertEquals(204, app.get(url).status.value, "a client already open")
            assertEquals(204, midway.await(), "a request midway")
            assertEquals(204, createAppHttpClient().get(url).status.value, "a new one")
            val image = newImageOkHttpClient().newCall(Request.Builder().url(url).build())
            assertEquals(204, image.execute().use { it.code }, "pictures")
        } finally {
            server.stop(0)
            threads.shutdownNow()
        }
    }
}
