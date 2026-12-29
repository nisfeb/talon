package io.nisfeb.talon.util

import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.HttpClientEngineFactory
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.engine.okhttp.OkHttpConfig
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * The pre-Ktor build ran every request — pokes, acks, scries and the
 * SSE — through one hand-tuned OkHttpClient with no read timeout. The
 * bare Ktor `OkHttp` engine instead inherits OkHttp's default 10s read
 * timeout and builds its own client, which undercut per-call timeouts
 * (slow-ship pokes failed) and diverged from that shared-connection
 * transport (posts felt slower). Hand Ktor the same client as
 * `preconfigured` so desktop/android networking matches master exactly:
 * readTimeout=0, 15s connect/write, one shared connection pool.
 */
val sharedOkHttp: OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(15, TimeUnit.SECONDS)
    .readTimeout(0, TimeUnit.SECONDS)
    .writeTimeout(15, TimeUnit.SECONDS)
    .addInterceptor { chain ->
        val req = chain.request()
        val resolved = resolveUserAgent(req.header("User-Agent"))
        chain.proceed(req.newBuilder().header("User-Agent", resolved).build())
    }
    .build()

/**
 * OkHttp client for Coil image fetches: shares [sharedOkHttp]'s connection
 * pool, dispatcher, and [DEFAULT_USER_AGENT] interceptor, with a bounded
 * read timeout so a stalled image host cannot hang a load slot forever.
 */
fun newImageOkHttpClient(): OkHttpClient = sharedOkHttp.newBuilder()
    .readTimeout(15, TimeUnit.SECONDS)
    .build()

/**
 * Each engine gets its own dispatcher and shares [sharedOkHttp]'s
 * connection pool and settings. Ktor shuts down an engine's dispatcher
 * when the last client on that engine closes. When all engines shared
 * one, that made every later request in the app fail with "executor
 * rejected" until a restart. Closing still drops the shared pool's idle
 * connections, so the next request may have to reconnect.
 */
actual fun httpEngineFactory(): HttpClientEngineFactory<*> =
    object : HttpClientEngineFactory<OkHttpConfig> {
        override fun create(block: OkHttpConfig.() -> Unit): HttpClientEngine =
            OkHttp.create {
                preconfigured = sharedOkHttp.newBuilder().dispatcher(Dispatcher()).build()
                block()
            }
    }
