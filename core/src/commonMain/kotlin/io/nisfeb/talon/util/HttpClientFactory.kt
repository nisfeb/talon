package io.nisfeb.talon.util

import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.HttpClientEngineFactory
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.UserAgent
import io.ktor.client.plugins.api.SendingRequest
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.http.HttpHeaders
import io.ktor.http.Url
import io.ktor.http.isSecure
import io.ktor.util.AttributeKey

/**
 * Default HTTP `User-Agent` sent when a request does not specify one.
 * Library defaults (`okhttp/x.y.z`, `ktor-client`) can be rejected with
 * `403 Forbidden` by anti-bot rules on some S3/media hosts (e.g. `s3.xox.st`).
 */
const val DEFAULT_USER_AGENT: String = "Groundwire/1.0"

/**
 * Returns [existing] when a caller explicitly set a non-blank `User-Agent`,
 * or [DEFAULT_USER_AGENT] otherwise.
 */
fun resolveUserAgent(existing: String?): String =
    existing?.takeIf { it.isNotBlank() } ?: DEFAULT_USER_AGENT

/** Platform HTTP engine: OkHttp on JVM (Android + desktop), Darwin on iOS. */
expect fun httpEngineFactory(): HttpClientEngineFactory<*>

/**
 * Builds a Ktor [HttpClient] configured with [DEFAULT_USER_AGENT] for
 * non-SSE image fetches (used by iOS Coil's `KtorNetworkFetcherFactory`).
 */
fun createImageKtorHttpClient(engine: HttpClientEngineFactory<*>): HttpClient = HttpClient(engine) {
    install(UserAgent) {
        agent = DEFAULT_USER_AGENT
    }
}

/**
 * Whether [url] is on the server at [home], so what is secret to one may go
 * to the other. The port counts: a storage server can share the ship's
 * host. A ship saved as http:// whose proxy redirects to https:// is still
 * the ship; the other way round would put the cookie in the clear.
 */
internal fun sameServer(home: Url, url: Url): Boolean {
    if (!url.host.equals(home.host, ignoreCase = true)) return false
    val sameOrigin = url.port == home.port && url.protocol.isSecure() == home.protocol.isSecure()
    val upgraded = !home.protocol.isSecure() && home.port == 80 && url.protocol.isSecure() && url.port == 443
    return sameOrigin || upgraded
}

private val CookieHome = AttributeKey<Url>("CookieHome")

/**
 * A Cookie header set by hand goes only to the server it was set for. On a
 * redirect to another, Ktor drops Authorization but keeps Cookie.
 */
private val CookieStaysHome = createClientPlugin("CookieStaysHome") {
    onRequest { request, _ ->
        if (HttpHeaders.Cookie in request.headers) request.attributes.put(CookieHome, request.url.build())
    }
    // Once for each hop.
    on(SendingRequest) { request, _ ->
        val home = request.attributes.getOrNull(CookieHome)
        if (home != null && !sameServer(home, request.url.build())) request.headers.remove(HttpHeaders.Cookie)
    }
}

/**
 * The app's shared HttpClient — Ktor over the platform engine, replacing
 * the OkHttpClient that used to be threaded through commonMain.
 *
 * No request-timeout default: the SSE channel (UrbitChannel) must stay
 * open indefinitely, so scry/poke set their own per-request timeout the
 * way OkHttp's per-call timeout used to. Cookies aren't installed here;
 * UrbitSession derives its own cookie-scoped client via HttpClient.config.
 */
fun createAppHttpClient(): HttpClient = HttpClient(httpEngineFactory()) { appDefaults() }

internal fun HttpClientConfig<*>.appDefaults() {
    expectSuccess = false
    followRedirects = true
    install(CookieStaysHome)
    install(UserAgent) {
        agent = DEFAULT_USER_AGENT
    }
    // Party lines speak Galène's WebSocket protocol over this client.
    install(WebSockets)
    install(HttpTimeout) {
        // No socket (read) timeout here: the platform engine is configured
        // with an infinite read timeout (see httpEngineFactory) so the SSE
        // channel stays open forever and pokes/scries are bounded only by
        // their own per-call requestTimeoutMillis — the pre-Ktor behaviour.
        // Leaving OkHttp's 10s default in place is what made slow-ship pokes
        // die with "socket timeout has expired".
        connectTimeoutMillis = 15_000
    }
}
