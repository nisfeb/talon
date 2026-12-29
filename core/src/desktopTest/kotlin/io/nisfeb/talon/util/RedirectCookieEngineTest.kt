package io.nisfeb.talon.util

import com.sun.net.httpserver.HttpServer
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.request.get
import io.ktor.client.request.header
import kotlinx.coroutines.runBlocking
import okhttp3.Dispatcher
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals

/** [RedirectCookieTest] over the real engine, which could follow redirects itself. */
class RedirectCookieEngineTest {
    private val got = CopyOnWriteArrayList<String>()

    private fun server(name: String, redirect: String? = null) =
        HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
            createContext("/") { ex ->
                got += "$name ${ex.requestHeaders.getFirst("Cookie")}"
                redirect?.let { ex.responseHeaders.add("Location", it) }
                ex.sendResponseHeaders(if (redirect == null) 200 else 302, -1)
                ex.close()
            }
            start()
        }

    @Test
    fun `the cookie stays with the ship`() = runBlocking {
        val other = server("other")
        val ship = server("ship", "http://127.0.0.1:${other.address.port}/")
        // The app's own OkHttp with threads of its own: the shared ones stop
        // for good once any test closes a client.
        val http = HttpClient(OkHttp) {
            engine { preconfigured = sharedOkHttp.newBuilder().dispatcher(Dispatcher()).build() }
            appDefaults()
        }
        try {
            http.get("http://127.0.0.1:${ship.address.port}/") { header("Cookie", "k=v") }
            assertEquals(listOf("ship k=v", "other null"), got.toList())
        } finally {
            http.close()
            ship.stop(0)
            other.stop(0)
        }
    }
}
