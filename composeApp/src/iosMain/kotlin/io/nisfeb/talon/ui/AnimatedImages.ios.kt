package io.nisfeb.talon.ui

actual fun coil3.ComponentRegistry.Builder.addImageNetworkFetcher() {
    // iOS uses coil-network-ktor3 over Darwin (NSURLSession) via ServiceLoader,
    // which sends the app's native CFNetwork/Darwin User-Agent rather than okhttp/*.
}
