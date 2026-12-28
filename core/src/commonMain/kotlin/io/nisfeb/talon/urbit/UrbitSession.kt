package io.nisfeb.talon.urbit
import kotlin.concurrent.Volatile

import io.ktor.client.HttpClient
import io.ktor.client.plugins.cookies.HttpCookies
import io.ktor.client.request.forms.submitForm
import io.ktor.client.statement.bodyAsText
import io.ktor.http.Cookie
import io.ktor.http.CookieEncoding
import io.ktor.http.Url
import io.ktor.http.isSecure
import io.ktor.http.isSuccess
import io.ktor.http.parameters
import io.ktor.http.setCookie
import io.nisfeb.talon.util.ioDispatcher
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.withContext

/**
 * Coerce a user-typed ship URL to a well-formed absolute URL string.
 * If no scheme is present, prepend `https://` — matches the
 * security-preferred posture and means users only have to type
 * `http://` when they explicitly want cleartext (e.g. a LAN ship).
 * Only the origin is kept, so the saved-session entry is stable: a page
 * of the ship pasted from a browser (`…/apps/groups/`) kept its path,
 * and every request went under it.
 */
internal fun normalizeShipUrl(input: String): String {
    val trimmed = input.trim()
    val lower = trimmed.lowercase()
    val url = if (lower.startsWith("http://") || lower.startsWith("https://")) trimmed else "https://$trimmed"
    // ponytail: a ship served under a path (a proxy at /urbit) would need it kept; none is known.
    val host = url.indexOf("://") + 3
    val end = url.indexOfAny(charArrayOf('/', '?', '#'), host)
    return if (end < 0) url else url.substring(0, end)
}

/**
 * Holds the session cookie for one authenticated Urbit ship and owns the
 * HttpClient used for channel traffic. Call login() once; afterwards
 * openChannel() returns an UrbitChannel configured with this session's
 * base URL and cookie storage.
 *
 * Not thread-safe across login/logout, but concurrent channel use is fine.
 */
class UrbitSession(
    private val parentClient: HttpClient,
    private val store: SessionStore,
) {

    private val cookieStorage = SessionCookieStorage { shipName }

    /**
     * A cookie-scoped derivative of the shared client, sharing its
     * engine. HttpCookies captures the urbauth-~ cookie on login and
     * replays it on every channel/scry/poke; SSE backs the channel
     * event stream.
     */
    val http: HttpClient = parentClient.config {
        install(HttpCookies) { storage = cookieStorage }
    }

    @Volatile var baseUrl: String? = null
        private set
    @Volatile var shipName: String? = null
        private set

    /**
     * Authenticates against shipUrl (e.g. "https://mything.arvo.network" or
     * "http://localhost:8080") using +code. Strips dashes from the code
     * before POSTing. Returns Result.success(ship) on success.
     *
     * If `shipUrl` has no scheme, `https://` is assumed — users only have
     * to type `http://` when they explicitly want cleartext.
     */
    suspend fun login(shipUrl: String, code: String): Result<String> =
        withContext(ioDispatcher) {
            runCatching {
                val url = normalizeShipUrl(shipUrl)
                // Asked without this session's cookie jar, and the cookie read
                // off this one answer. Through the jar, a sign-in to another
                // ship from a live session wiped that session's cookie first,
                // and eyre puts its cookie back on every answer, so the live
                // ship's traffic refilled the jar meanwhile: a sign-in that
                // got no cookie of its own was taken as the live ship's, and
                // the owner landed back on it, with nothing said.
                // Urbit's /~/login takes `password=<code>` with dashes intact.
                // Accept a leading `+` from users who paste verbatim from +code.
                val resp = parentClient.submitForm(
                    url = "$url/~/login",
                    formParameters = parameters {
                        append("password", code.trim().removePrefix("+"))
                    },
                )
                if (!resp.status.isSuccess()) {
                    // Drain the body so the engine can recycle the connection.
                    resp.bodyAsText()
                    error("login HTTP ${resp.status.value}")
                }
                val cookie = pickUrbauthCookie(resp.setCookie())
                    ?: error("no urbauth cookie returned")
                // Store with the leading ~ intact, canonicalized, so post IDs,
                // author checks, and DmAction.ship match Tlon's wire format.
                val ship = shipFromUrbauthCookieName(cookie.name)
                    ?: error("no urbauth cookie returned")
                // Only now, signed in, is this session changed.
                cookieStorage.open(url, Cookie(cookie.name, cookie.value, CookieEncoding.RAW, domain = Url(url).host, path = "/"))
                baseUrl = url
                shipName = ship
                store.save(
                    SavedSession(
                        shipUrl = url,
                        ship = ship,
                        cookieName = cookie.name,
                        cookieValue = cookie.value,
                        cookieDomain = Url(url).host,
                    ),
                    makeActive = true,
                )
                ship
            }
        }

    /**
     * Sign out the currently active ship. Removes just its entry from
     * the session list — other saved ships stay.
     */
    fun logout() {
        val s = shipName
        baseUrl = null
        shipName = null
        cookieStorage.clear()
        if (s != null) store.remove(s) else store.clearAll()
    }

    /**
     * Restore the currently-active saved session, if any. Returns the
     * ship patp on success. Doesn't verify the cookie with the server —
     * call a cheap scry after if you need that.
     */
    fun tryRestore(ship: String? = null): String? {
        val saved = if (ship != null) {
            store.all().firstOrNull { it.ship == ship }
        } else store.active()
        if (saved == null) return null
        // Fresh cookie context so no stale cookies from a prior ship's
        // session bleed into the new host's requests.
        cookieStorage.open(
            saved.shipUrl,
            Cookie(
                name = saved.cookieName,
                value = saved.cookieValue,
                domain = saved.cookieDomain,
                path = "/",
                encoding = CookieEncoding.RAW,
            ),
        )
        val restoredShip = saved.ship.trim().lowercase()
        baseUrl = saved.shipUrl.trimEnd('/')
        shipName = restoredShip
        store.setActive(saved.ship)
        return restoredShip
    }

    /** Open a new channel connection. Caller owns the returned instance. */
    fun openChannel(): UrbitChannel {
        val base = baseUrl ?: error("not logged in")
        // Eyre's action JSON wants the bare patp (no leading ~); strip it here
        // so the channel instance has a wire-ready value for subscribe/poke.
        val bareShip = (shipName ?: error("no ship")).removePrefix("~")
        return UrbitChannel(http, base, bareShip)
    }

    /** Our patp as Tlon wire form, e.g. "~mister-botter-dozzod-nisfeb". */
    val ourPatp: String get() = shipName ?: error("not logged in")
}

/**
 * Extract the canonical ship `@p` from an `urbauth-~...` cookie name, or null
 * when the cookie is not an Urbit auth cookie.
 */
internal fun shipFromUrbauthCookieName(cookieName: String): String? {
    val trimmed = cookieName.trim()
    if (!trimmed.startsWith("urbauth-~", ignoreCase = true)) return null
    val ship = trimmed.substring("urbauth-".length).trim().lowercase()
    return ship.takeIf { it.length > 1 && it.startsWith("~") }
}

/**
 * Pick the active `urbauth-~` cookie from a `/~/login` response's `Set-Cookie`
 * list. Skips expired (`Max-Age=0`) or cleared (blank-value) cookies and takes
 * the last active one so a proxy or ship clearing an older session cookie
 * before setting the new one never wins attribution.
 */
internal fun pickUrbauthCookie(cookies: List<Cookie>): Cookie? =
    cookies.lastOrNull { c ->
        shipFromUrbauthCookieName(c.name) != null &&
            c.value.isNotBlank() &&
            c.maxAge != 0
    }

/**
 * Minimal in-memory Ktor cookie storage — no persistence, wiped on
 * logout. The cookie is the owner's key to the ship, so it goes to the
 * ship's own address and nowhere else, and no other host may set one:
 * this session's client also uploads to storage hosts and asks for the
 * weather, and each of them was sent it. Guarded because
 * concurrent HTTP calls (parallel scries, uploads, pokes) hit it at
 * once and a bare list would corrupt under concurrent structural
 * modification.
 */
internal class SessionCookieStorage(
    private val expectedShip: () -> String? = { null },
) : io.ktor.client.plugins.cookies.CookiesStorage {
    private val lock = SynchronizedObject()
    private val cookies = mutableListOf<Cookie>()
    /** The ship's address, set and cleared with its cookie. */
    private var ship: Url? = null

    /** Start over with [cookie], for the ship at [shipUrl] only. */
    fun open(shipUrl: String, cookie: Cookie) {
        val url = Url(shipUrl)
        synchronized(lock) {
            ship = url
            cookies.clear()
            cookies.add(cookie)
        }
    }

    override suspend fun get(requestUrl: Url): List<Cookie> =
        synchronized(lock) { if (isShip(requestUrl)) cookies.toList() else emptyList() }

    /**
     * The port counts: a storage server can share the ship's host. A ship
     * saved as http:// whose proxy redirects to https:// is still the ship;
     * the other way round would put the cookie in the clear.
     */
    private fun isShip(url: Url): Boolean {
        val s = ship ?: return false
        if (!url.host.equals(s.host, ignoreCase = true)) return false
        val sameOrigin = url.port == s.port && url.protocol.isSecure() == s.protocol.isSecure()
        val upgraded = !s.protocol.isSecure() && s.port == 80 && url.protocol.isSecure() && url.port == 443
        return sameOrigin || upgraded
    }

    override suspend fun addCookie(requestUrl: Url, cookie: Cookie) {
        val authShip = shipFromUrbauthCookieName(cookie.name)
        if (authShip != null) {
            if (cookie.value.isBlank() || cookie.maxAge == 0) return
            val expected = expectedShip()
            if (expected != null && authShip != expected) return
        }
        synchronized(lock) {
            if (!isShip(requestUrl)) return
            cookies.removeAll { it.name == cookie.name }
            cookies.add(cookie)
        }
    }

    override fun close() {}

    fun snapshot(): List<Cookie> = synchronized(lock) { cookies.toList() }

    fun clear() = synchronized(lock) {
        ship = null
        cookies.clear()
    }
}
