package io.nisfeb.talon.urbit

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.get
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.nisfeb.talon.ui.HomePlace
import io.nisfeb.talon.ui.OpenMeteoWeather
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The login cookie is the owner's key to the ship. The session's client
 * sent it to every host it asked: the weather service, a storage bucket,
 * Tlon's hosting (found 2026-12-28).
 */
class ShipCookieScopeTest {
    /** Eyre's session cookie for a (fake) ship. */
    private fun auth(ship: String, value: String = "0v$ship") = "urbauth-~$ship=$value"
    private val auth = auth("zod")

    private class Store(vararg ships: SavedSession) : SessionStore {
        private val saved = ships.associateBy { it.ship }.toMutableMap()
        private var current: String? = ships.first().ship
        override fun all() = saved.values.toList()
        override fun active() = saved[current]
        override fun activeShip() = current
        override fun save(entry: SavedSession, makeActive: Boolean) { saved[entry.ship] = entry; if (makeActive) current = entry.ship }
        override fun setActive(ship: String) { current = ship }
        override fun remove(ship: String) { saved.remove(ship) }
        override fun clearAll() { saved.clear() }
    }

    /** Address asked to the Cookie header it carried. */
    private val sent = mutableListOf<Pair<String, String?>>()
    private var redirectTo: String? = null
    private var setCookie: String? = null

    private fun saved(url: String, ship: String = "~zod", value: String = "0vzod") =
        SavedSession(url, ship, "urbauth-$ship", value, "unused")

    private fun session(vararg ships: SavedSession) = UrbitSession(
        HttpClient(MockEngine { req ->
            sent += req.url.toString() to req.headers[HttpHeaders.Cookie]
            val to = redirectTo.also { redirectTo = null }
            when {
                to != null -> respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, to))
                setCookie != null -> respond("{}", HttpStatusCode.OK, headersOf(HttpHeaders.SetCookie, setCookie!!))
                else -> respond("{}")
            }
        }),
        Store(*ships),
    ).apply { tryRestore(ships.first().ship) }

    private suspend fun cookieFor(ship: String, asked: String): String? {
        session(saved(ship)).http.get(asked)
        return sent.last().second
    }

    @Test
    fun `the ship gets its cookie`() = runTest {
        assertEquals(auth, cookieFor("https://zod.test", "https://zod.test/~/scry/x.json"))
        assertEquals(auth, cookieFor("https://zod.test", "https://zod.test:443/x"))
        assertEquals(auth, cookieFor("https://Zod.Test", "https://zod.test/x"))
        assertEquals(auth, cookieFor("http://192.168.1.5:8080", "http://192.168.1.5:8080/x"))
        assertEquals(auth, cookieFor("http://zod.test", "https://zod.test/x"), "a proxy that moves http to https")
    }

    @Test
    fun `no other host gets it`() = runTest {
        assertEquals(null, cookieFor("https://zod.test", "https://s3.test/pics/cat.png"))
        assertEquals(null, cookieFor("https://zod.test", "https://evil.zod.test/x"), "a subdomain")
        assertEquals(null, cookieFor("https://zod.test", "https://zod.test.evil.test/x"), "a lookalike")
        assertEquals(null, cookieFor("http://192.168.1.5:8080", "http://192.168.1.5:9000/pics"), "storage on the ship's machine")
        assertEquals(null, cookieFor("http://192.168.1.5:8080", "https://192.168.1.5/x"), "another server on that machine")
        assertEquals(null, cookieFor("https://zod.test", "http://zod.test/x"), "in the clear")
        assertEquals(null, cookieFor("https://zod.test:8443", "http://zod.test:8443/x"), "in the clear, same port")
        assertEquals(null, cookieFor("http://zod.test", "http://zod.test:443/x"), "in the clear, on https's port")
        assertEquals(null, cookieFor("http://zod.test", "https://zod.test:8443/x"), "another https server on that host")
    }

    @Test
    fun `the weather is asked without it`() = runTest {
        OpenMeteoWeather(session(saved("https://zod.test")).http).fetch(HomePlace(1.0, 2.0, "Here"))
        assertEquals(null, sent.single().second)
    }

    @Test
    fun `a redirect off the ship drops it`() = runTest {
        val s = session(saved("https://zod.test"))
        redirectTo = "https://evil.test/take"
        s.http.get("https://zod.test/x")
        assertEquals(listOf("https://zod.test/x" to auth, "https://evil.test/take" to null), sent)
    }

    @Test
    fun `another host cannot replace the ship's cookie or add one`() = runTest {
        val s = session(saved("https://zod.test"))
        for (c in listOf(auth("zod", "0vevil") + "; Path=/", "track=1; Path=/")) {
            setCookie = c
            s.http.get("https://evil.test/x")
            setCookie = null
            s.http.get("https://zod.test/x")
            assertEquals(auth, sent.last().second)
        }
    }

    @Test
    fun `the ship's own refreshed cookie is kept`() = runTest {
        val s = session(saved("https://zod.test"))
        setCookie = auth("zod", "0vnew") + "; Path=/; Max-Age=604800"
        s.http.get("https://zod.test/x")
        s.http.get("https://zod.test/y")
        assertEquals(auth("zod", "0vnew"), sent.last().second)
    }

    @Test
    fun `switching ships moves it and signing out ends it`() = runTest {
        val s = session(saved("https://zod.test"), saved("https://bus.test", "~bus", "0vbus"))
        s.tryRestore("~bus")
        s.http.get("https://zod.test/x")
        assertEquals(null, sent.last().second, "nothing to the ship left")
        s.http.get("https://bus.test/x")
        assertEquals(auth("bus"), sent.last().second)
        s.logout()
        s.http.get("https://bus.test/x")
        assertEquals(null, sent.last().second)
    }
}
