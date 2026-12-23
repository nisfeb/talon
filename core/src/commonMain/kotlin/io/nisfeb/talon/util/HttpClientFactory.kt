package io.nisfeb.talon.util

import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngineFactory
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.UserAgent
import io.ktor.client.plugins.websocket.WebSockets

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
 * The app's shared HttpClient — Ktor over the platform engine, replacing
 * the OkHttpClient that used to be threaded through commonMain.
 *
 * No request-timeout default: the SSE channel (UrbitChannel) must stay
 * open indefinitely, so scry/poke set their own per-request timeout the
 * way OkHttp's per-call timeout used to. Cookies aren't installed here;
 * UrbitSession derives its own cookie-scoped client via HttpClient.config.
 */
fun createAppHttpClient(): HttpClient = HttpClient(httpEngineFactory()) {
    expectSuccess = false
    followRedirects = true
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
