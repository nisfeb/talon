package io.nisfeb.talon.util

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.DefaultRequest
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Link previews, fonts and the like set the ship's cookie by hand. Ktor
 * follows a redirect with it, wherever that leads (found 2026-12-28).
 */
class RedirectCookieTest {
    /** Follows [hops] in order, and gives the Cookie each address got. */
    private suspend fun cookies(vararg hops: String, byDefault: Boolean = false): List<String?> {
        val sent = mutableListOf<String?>()
        val base = HttpClient(MockEngine { req ->
            sent += req.headers[HttpHeaders.Cookie]
            val next = hops.getOrNull(sent.size)
            if (next == null) respond("ok") else respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, next))
        }) { appDefaults() }
        // How ShipPushes signs its requests.
        val http = if (byDefault) base.config { install(DefaultRequest) { headers.append("Cookie", "k=v") } } else base
        http.get(hops.first()) { if (!byDefault) header("Cookie", "k=v") }
        assertEquals(hops.size, sent.size, "every hop was followed")
        return sent
    }

    @Test
    fun `a redirect to another host does not get the cookie`() = runTest {
        assertEquals(listOf("k=v", null), cookies("https://zod.test/a", "https://evil.test/b"))
        assertEquals(listOf("k=v", null), cookies("https://zod.test/a", "https://evil.zod.test/b"), "a subdomain")
        assertEquals(listOf("k=v", null), cookies("http://10.0.0.5:8080/a", "http://10.0.0.5:9000/b"), "another server there")
        assertEquals(listOf("k=v", null), cookies("https://zod.test/a", "https://evil.test/b", byDefault = true), "set by DefaultRequest")
    }

    @Test
    fun `a longer chain does not get it either`() = runTest {
        assertEquals(
            listOf("k=v", "k=v", null, null),
            cookies("https://zod.test/a", "https://zod.test/b", "https://evil.test/c", "https://evil.test/d"),
        )
    }

    @Test
    fun `a redirect on the same ship keeps it`() = runTest {
        assertEquals(listOf("k=v", "k=v"), cookies("https://zod.test/a", "https://Zod.Test/b"))
        assertEquals(listOf("k=v", "k=v"), cookies("http://zod.test/a", "https://zod.test/a"), "a proxy that moves http to https")
    }
}
