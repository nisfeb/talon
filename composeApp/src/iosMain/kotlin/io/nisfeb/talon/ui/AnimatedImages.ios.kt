package io.nisfeb.talon.ui

import coil3.ComponentRegistry
import coil3.network.ktor3.KtorNetworkFetcherFactory
import io.ktor.client.engine.darwin.Darwin
import io.nisfeb.talon.util.createImageKtorHttpClient

actual fun ComponentRegistry.Builder.addImageNetworkFetcher() {
    add(
        KtorNetworkFetcherFactory(
            httpClient = { createImageKtorHttpClient(Darwin) },
        ),
    )
}
