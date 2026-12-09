plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.kotlin.multiplatform) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.android.kmp.library) apply false
    alias(libs.plugins.compose.multiplatform) apply false
}

// On-device speech recognition for Android and Desktop dictation
// (sherpa-onnx and the Kroko English streaming model — same stack as reins):
// works offline on desktop and on Android phones without Google's speech
// services (GrapheneOS). Fetched once into third_party/speech, verified
// against SHA-256 checksums, and reused thereafter.
val speechDir: File = layout.projectDirectory.dir("third_party/speech").asFile
val sherpaVersion = "2.0.3"
val sherpaAar = File(speechDir, "sherpa-onnx-$sherpaVersion.aar")
val speechModel = "sherpa-onnx-streaming-zipformer-en-kroko-2025-08-06"

fun fetchChecked(url: String, sha256: String, dest: File) {
    fun sum(f: File) = java.security.MessageDigest.getInstance("SHA-256").let { md ->
        f.inputStream().use { s ->
            val b = ByteArray(1 shl 16)
            while (true) {
                val n = s.read(b)
                if (n < 0) break
                md.update(b, 0, n)
            }
        }
        md.digest().joinToString("") { "%02x".format(it) }
    }
    if (dest.exists() && sum(dest) == sha256) return
    dest.parentFile.mkdirs()
    logger.lifecycle("talon: fetching ${dest.name}")
    val part = File(dest.path + ".part")
    java.net.URI(url).toURL().openStream().use { i -> part.outputStream().use { i.copyTo(it) } }
    check(sum(part) == sha256) { "talon: ${dest.name} does not match its checksum; not using it" }
    part.renameTo(dest)
}

fetchChecked(
    "https://github.com/k2-fsa/sherpa-onnx/releases/download/v$sherpaVersion/sherpa-onnx-$sherpaVersion.aar",
    "4c766e2e74c9d33d595338c21fe3b305c73ba45d47e96a235675c33142a2ec50",
    sherpaAar,
)
// The Kotlin API classes for :composeApp's androidMain to compile against;
// :androidApp bundles the full AAR.
val sherpaClasses = File(speechDir, "sherpa-onnx-$sherpaVersion-classes.jar")
if (!sherpaClasses.exists()) {
    copy {
        from(zipTree(sherpaAar)) { include("classes.jar") }
        into(speechDir)
        rename { sherpaClasses.name }
    }
}

// sherpa-onnx for desktop: its Java API, plus the native library for the
// host OS/arch building the package.
val sherpaJvm = File(speechDir, "sherpa-onnx-jvm-$sherpaVersion.jar")
fetchChecked(
    "https://github.com/k2-fsa/sherpa-onnx/releases/download/v$sherpaVersion/sherpa-onnx-jvm-$sherpaVersion.jar",
    "ad69b6a54462ba3671782617b11d35975c8d6b7c84ae11765e3a06dd0c56c0e5",
    sherpaJvm,
)
val sherpaNativeSums = mapOf(
    "linux-x64" to "42330fbcfe4f771386545397ebf8a8dd2176ff913a254331226c01ad87982e17",
    "linux-aarch64" to "e81f84f92b3ecd724882f317c9a31893ce681b25d93a23bcc5c0a9c0c4a4df9d",
    "osx-x64" to "9279efce3fe715a88197f97806a527ed7765bae8940ceba6aa82825e5ea107ef",
    "osx-aarch64" to "9c85930bcf081eb285a324f0f97eec63054a2a6ba7baf47408b83683add2a675",
    "win-x64" to "26a9072f4a47be3a73bfbbba5f25e6e8b84b24734be651de2d480ae753ae6508",
    "win-arm64" to "8b3cb58bf3d31d9c6c80d3742455ecfea9df06ed0409d8bf90d12208063f1d30",
)
val sherpaHost = run {
    val os = System.getProperty("os.name").lowercase()
    val arm = System.getProperty("os.arch").lowercase().let { it == "aarch64" || it == "arm64" }
    when {
        "win" in os -> if (arm) "win-arm64" else "win-x64"
        "mac" in os || "darwin" in os -> if (arm) "osx-aarch64" else "osx-x64"
        else -> if (arm) "linux-aarch64" else "linux-x64"
    }
}
val sherpaNative = File(speechDir, "sherpa-onnx-native-lib-$sherpaHost-$sherpaVersion.jar")
fetchChecked(
    "https://github.com/k2-fsa/sherpa-onnx/releases/download/v$sherpaVersion/${sherpaNative.name}",
    sherpaNativeSums.getValue(sherpaHost),
    sherpaNative,
)

val speechModelTar = File(speechDir, "$speechModel.tar.bz2")
fetchChecked(
    "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/$speechModel.tar.bz2",
    "c8676e5ff9ac2a85296e53ee0fd4d5fb1db6770e7a7647166eeafe349ade6834",
    speechModelTar,
)
// Unpack the Kroko streaming model under stt/ for Android assets & desktop resources.
val speechAssets = File(speechDir, "assets")
if (!File(speechAssets, "stt/encoder.onnx").exists()) {
    copy {
        from(tarTree(resources.bzip2(speechModelTar))) {
            include(
                "$speechModel/encoder.onnx",
                "$speechModel/decoder.onnx",
                "$speechModel/joiner.onnx",
                "$speechModel/tokens.txt",
            )
            eachFile { path = "stt/$name" }
            includeEmptyDirs = false
        }
        into(speechAssets)
    }
}

extra["sherpaAar"] = sherpaAar
extra["sherpaClasses"] = sherpaClasses
extra["sherpaJvm"] = sherpaJvm
extra["sherpaNative"] = sherpaNative
extra["speechAssets"] = speechAssets
