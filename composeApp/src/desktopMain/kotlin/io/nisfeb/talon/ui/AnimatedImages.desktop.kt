package io.nisfeb.talon.ui

actual fun coil3.ComponentRegistry.Builder.addImageNetworkFetcher() {
    add(
        coil3.network.okhttp.OkHttpNetworkFetcherFactory(
            callFactory = { io.nisfeb.talon.util.newImageOkHttpClient() },
        ),
    )
}
