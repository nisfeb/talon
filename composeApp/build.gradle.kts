import java.io.File
import java.io.FileInputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Properties
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kmp.library)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

kotlin {
    // kotlinx-datetime 0.7 delegates Instant/Clock to kotlin.time, still
    // @ExperimentalTime in Kotlin 2.2.20. Opt in once for all targets
    // rather than annotating every date/time call site.
    compilerOptions { optIn.add("kotlin.time.ExperimentalTime") }
    androidLibrary {
        // Was `androidTarget` + a top-level android { } block. The
        // application half of that block — applicationId, signing, ABI
        // splits, R8 — moved to :androidApp, which is the only thing
        // that could not live beside the Kotlin Multiplatform plugin.
        namespace = "io.nisfeb.talon"
        compileSdk = 37
        // 29: Meta Wearables Device Access Toolkit (Ray-Ban Meta glasses) requires Android 10
        minSdk = 29
        // Off by default under this plugin, unlike com.android.library.
        // Without it no R class is generated and the launcher icon,
        // theme and shortcut resources stop resolving.
        androidResources {
            enable = true
        }
    }
    jvm("desktop") {
        compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
    }
    // iOS targets. The framework nomac's Xcode project links is named
    // ComposeApp; static linking avoids the embed-dynamic-framework
    // dance. Device (arm64) + the Apple-silicon simulator slice. Compose
    // Multiplatform 1.11 dropped the Intel-simulator target (iosX64), so
    // it's gone — every Mac worth building on is Apple silicon now. These
    // targets only compile on macOS — on this Linux dev box they configure
    // but their compile/link tasks can't run; nomac builds them remotely.
    listOf(iosArm64(), iosSimulatorArm64()).forEach { iosTarget ->
        iosTarget.binaries.framework {
            baseName = "ComposeApp"
            isStatic = true
            // Without this the Swift app cannot see anything that lives
            // in :core — TalonRtc.swift failed with "cannot find
            // 'IceCandidate' in scope" the moment the call package moved
            // there. `api(project(":core"))` makes the types visible to
            // Kotlin consumers; only `export` puts them in the framework's
            // generated Objective-C header, which is what Swift reads.
            // The dependency must be `api` (it is, in commonMain) or this
            // fails at configuration time.
            //
            // Nothing on a Linux dev box catches this: the iOS compile and
            // link tasks report success here while producing no framework
            // at all. The ios-compile job in test.yml, which runs a real
            // Xcode archive on macOS, is the only thing that does.
            export(project(":core"))
            // Kotlin/Native can't infer a bundle id from our package layout
            // (it warns and falls back to the framework name). Set it
            // explicitly so the release archive step doesn't print the warning.
            binaryOption("bundleId", "io.nisfeb.talon.ComposeApp")
        }
    }
    // Force the default source-set hierarchy now (it's applied at the end
    // of the kotlin{} block otherwise) so `iosMain` exists for the
    // `getByName` below.
    // skikoMain: desktop and iOS both draw with Skia, which the animated
    // GIF decoder needs (Coil's own animated decoders are Android's).
    applyDefaultHierarchyTemplate {
        common {
            group("skiko") {
                withJvm()
                group("ios")
            }
        }
    }

    sourceSets {
        commonMain {
            // Pull the generated TalonBuild constants into commonMain
            // so SettingsScreen.About can render the version on every
            // target without an expect/actual hop. The explicit task
            // wiring below makes every Kotlin compile task wait on
            // generation; the srcDir entry just tells KGP where to
            // find the sources.
            kotlin.srcDir(
                layout.buildDirectory.dir("generated/talon-build/commonMain/kotlin"),
            )
        }
        commonMain.dependencies {
            // The headless half: Urbit transport and the call stack,
            // shared with any process that needs to join a line
            // without a UI.
            api(project(":core"))
            implementation(compose.runtime)
            implementation(compose.foundation)
            implementation(compose.material3)
            // The core icon set, at the version the Compose plugin pins its
            // icon artifacts to (no accessor exists for core). The extended
            // set is a desktop TEST dependency only: the 46 extended icons
            // the app uses are owned in ui/icons/TalonIcons.kt, which keeps
            // 18 MB of Kotlin out of the iOS release link.
            implementation("org.jetbrains.compose.material:material-icons-core:1.7.3")
            implementation(compose.components.resources)
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.kotlinx.serialization.json)
            // Multiplatform clock/epoch-millis so commonMain doesn't
            // reach for JVM-only System.currentTimeMillis() — required
            // once the iOS target compiles this code.
            implementation(libs.kotlinx.datetime)
            // Multiplatform BigInteger for Urbit @da time math + mnemonym
            // encoding (java.math.BigInteger is JVM-only).
            implementation(libs.bignum)
            // Multiplatform hashing (SHA-256 / HMAC) for mnemonym
            // checksums + S3 request signing — replaces java.security.
            implementation(libs.okio)
            // Multiplatform locks + atomics (java.util.concurrent is
            // JVM-only): caches, monotonic ids, cookie jar.
            implementation(libs.atomicfu)
            // Ktor client — the multiplatform HTTP stack that replaces
            // OkHttp across commonMain. Engine is per-leaf (OkHttp on
            // JVM, Darwin on iOS); core carries the SSE + cookies plugins
            // the Urbit /~/channel transport needs.
            // The Urbit /~/channel transport (UrbitChannel + UrbitSession),
            // S3Uploader, AiClient, and LinkPreviewCache all speak HTTP
            // through this multiplatform client — no okhttp in commonMain.
            // Each leaf target binds the engine (OkHttp on JVM, Darwin on
            // iOS) via the httpEngineFactory expect/actual.
            implementation(libs.ktor.client.core)
            // Galène's SFU protocol is a WebSocket JSON stream (party lines).
            implementation(libs.ktor.client.websockets)
            // Room 2.7 ships KMP-aware artifacts so the entities,
            // DAOs, and the @Database-annotated expect class can all
            // live in commonMain. Each leaf target (androidMain /
            // desktopMain) provides its own actual + driver wiring.
            implementation(libs.androidx.room.runtime)
            // sqlite-bundled exposes the SQLiteDriver API surface to
            // commonMain. Only desktop loads the bundled native
            // binary at runtime — Android uses the platform's
            // built-in SQLite via the Room Android compiler.
            implementation(libs.androidx.sqlite.bundled)
            // Coil 3 ships a multiplatform compose artifact that
            // commonMain Avatar.kt consumes via AsyncImage. The
            // network fetcher is per-leaf (okhttp on JVM, ktor+Darwin
            // on iOS) since coil-network-okhttp is JVM-only.
            implementation(libs.coil.compose)
            // sh.calvin.reorderable supplies the
            // rememberReorderableLazyListState + ReorderableItem APIs
            // DmListScreen uses for drag-to-reorder folders/groups.
            // The library is multiplatform.
            implementation(libs.reorderable)
        }
        androidMain.dependencies {
            // Trunkline call engine: google libwebrtc via getstream's
            // maintained build.
            implementation(libs.webrtc.android)
            // GIFs that move (AnimatedImageDecoder, GifDecoder before 28).
            implementation(libs.coil.gif)
            // The live location map: MapLibre over OpenFreeMap's free,
            // keyless tiles (iOS draws MapKit, which needs nothing).
            implementation(libs.maplibre.android)
            // Ktor OkHttp engine — backs the shared HttpClient on Android.
            implementation(libs.ktor.client.okhttp)
            // Coil network fetcher (JVM/Android only).
            implementation(libs.coil.network.okhttp)
            implementation(libs.androidx.activity.compose)
            implementation(libs.androidx.core.ktx)
            // Android 16.1+ call log: the system only logs VoIP calls made
            // through TelecomManager.addCall, which this wraps; below 16.1
            // our own self-managed account (TalonConnectionService) logs.
            implementation(libs.androidx.core.telecom)
            implementation(libs.androidx.lifecycle.runtime.ktx)
            implementation(libs.androidx.lifecycle.process)
            implementation(libs.kotlinx.coroutines.android)
            implementation(libs.androidx.security.crypto)
            // Meta Wearables Device Access Toolkit (Ray-Ban Meta glasses camera capture).
            implementation(libs.mwdat.core)
            implementation(libs.mwdat.camera)
            // MediaPipe text tasks back the on-device Embedder used by
            // the SmartFeatures suite + EmbeddingIndexer.
            implementation(libs.mediapipe.tasks.text)
            // The orrery triage's Android rung: MediaPipe LLM Inference,
            // GPU where the phone has it (orrery/LocalModels.android.kt).
            implementation(libs.mediapipe.tasks.genai)
            // ZXing scanner Activity for the LoginScreen "Scan QR"
            // button. Pure FOSS; works on degoogled Android (GrapheneOS,
            // LineageOS without GApps) since it doesn't depend on Play
            // Services. Brings a captured-image preview Activity that
            // the LoginScreen launches via ScanContract.
            implementation(libs.zxing.android.embedded)
            // ZXing core for the QR *generator* (LoginQrShareScreen).
            // Shared logic with the desktop generator — both targets
            // run the same `QrCodeWriter` and render the boolean
            // matrix through a common Compose Canvas drawer.
            implementation(libs.zxing.core)
            // ExoPlayer powers MediaPlayerInline (inline audio/video
            // for chat attachments) and the voice preview row.
            implementation(libs.media3.exoplayer)
            implementation(libs.media3.ui)
            // Room KTX coroutine extensions used by the suspend DAOs.
            implementation(libs.androidx.room.ktx)
            // WorkManager periodic catch-up worker — survives force-
            // stop / app standby. The foreground service can't, so
            // this is the Layer 3 reconcile path for users who
            // killed Talon out of their recents.
            implementation(libs.androidx.work.runtime.ktx)
            implementation(libs.androidx.health.connect)
            // UnifiedPush connector — vendor-neutral push protocol.
            // Talks to whatever distributor app the user has
            // installed (ntfy / NextPush / Conversations / …) over
            // local IPC. Zero Google / Play Services dependency.
            //
            // Tink is excluded because the connector pulls it in for
            // RFC 8291 app-level webpush encryption — which we don't
            // use (our payloads are hint-only, the relay never carries
            // message content). Tink also drags in `protobuf-java`,
            // which collides with MediaPipe's `protobuf-javalite` at
            // packaging time. Dropping it here avoids the duplicate-
            // class explosion.
            implementation("org.unifiedpush.android:connector:${libs.versions.unifiedpush.get()}") {
                exclude(group = "com.google.crypto.tink")
            }
            // sherpa-onnx Kotlin API for on-device dictation; :androidApp bundles the AAR.
            compileOnly(files(rootProject.extra["sherpaClasses"] as File))
        }
        getByName("desktopMain").dependencies {
            implementation(compose.desktop.currentOs)
            // Video in a chat row. Binds to the system's libvlc: the jar
            // is small and carries no natives, and where VLC is not
            // installed the player reports itself absent and the row
            // falls back to the link (VoiceMessages.desktop.kt).
            implementation(libs.vlcj)
            // The orrery triage's floor: llama.cpp on the JVM, CPU natives
            // for Linux, macOS and Windows, loaded behind a child-process
            // probe (orrery/LocalModels.desktop.kt).
            implementation("de.kherud:llama:4.2.0")
            // Trunkline call engine: libwebrtc via JNI. The base jar is
            // pure API; the natives ship per-platform. Bundle only the
            // host's natives (matches the slimReleaseDistributable
            // philosophy — each platform build carries its own).
            implementation(libs.webrtc.java)
            val webrtcNatives = run {
                val os = System.getProperty("os.name").lowercase()
                val arch = System.getProperty("os.arch").lowercase()
                when {
                    os.contains("linux") -> "linux-x86_64"
                    os.contains("mac") && arch == "aarch64" -> "macos-aarch64"
                    os.contains("mac") -> "macos-x86_64"
                    else -> "windows-x86_64"
                }
            }
            runtimeOnly("dev.onvoid.webrtc:webrtc-java:" + libs.versions.webrtcJava.get() + ":" + webrtcNatives)
            implementation(libs.kotlinx.coroutines.swing)
            // The system's own file picker (util/DesktopFilePicker.kt): the
            // xdg-desktop-portal on Linux, NSOpenPanel on macOS, the Windows
            // dialog. Brings JNA and dbus-java.
            implementation(libs.filekit.dialogs)
            // Ktor OkHttp engine — backs the shared HttpClient on desktop.
            implementation(libs.ktor.client.okhttp)
            // Coil network fetcher (JVM only).
            implementation(libs.coil.network.okhttp)
            // On-device sentence embedder for smart search +
            // important-message highlights. DJL (Deep Java Library)
            // wraps ONNX Runtime + HuggingFace tokenizers and resolves
            // the all-MiniLM-L6-v2 sentence-transformer model from
            // its zoo on first use. The model + tokenizer get cached
            // under ~/.djl.ai/cache (~30 MB) after the initial fetch.
            implementation(libs.djl.api)
            implementation(libs.djl.onnxruntime.engine)
            implementation(libs.djl.huggingface.tokenizers)
            // ZXing core for the QR *generator* — same dep as on Android,
            // pure JVM, draws via Compose Canvas through the shared
            // QrCodeImage composable. No scanner on desktop (the user
            // is already at a keyboard; manual login is the fast path).
            implementation(libs.zxing.core)
            // On-device speech-to-text (sherpa-onnx + Kroko streaming model),
            // same engine and model as Android and reins.
            implementation(
                files(
                    rootProject.extra["sherpaJvm"] as File,
                    rootProject.extra["sherpaNative"] as File,
                ),
            )
        }
        // Kroko streaming speech model under stt/, copied out on first use (SpeechModels).
        getByName("desktopMain").resources.srcDir(rootProject.extra["speechAssets"] as File)
        // iOS leaf: Darwin (NSURLSession) HTTP engine + the ktor-based
        // Coil network fetcher (coil-network-okhttp is JVM-only). The
        // iosMain intermediate source set is created by the default
        // hierarchy template once apple targets are declared.
        getByName("iosMain") {
            dependencies {
                implementation(libs.ktor.client.darwin)
                implementation(libs.coil.network.ktor)
                // Back: Compose's own left-edge swipe delivers to these handlers.
                implementation(libs.navigationevent.compose)
            }
        }
        // commonTest carries shared kotlin.test assertions. Tests
        // here are picked up by both desktopTest and (when wired)
        // androidUnitTest source sets, so a parser test moved out of
        // app/src/test/ runs against the composeApp/commonMain copy
        // on every supported target.
        commonTest.dependencies {
            implementation(libs.kotlinx.coroutines.test)
            implementation(kotlin("test"))
            implementation(libs.ktor.client.mock)
        }
        // JUnit-on-JVM for the desktop target's unit tests; the
        // common kotlin.test surface delegates to JUnit on JVM
        // backends. Other target test source sets stay unconfigured
        // for now — Android composeApp tests land when that target
        // gets exercised end-to-end.
        getByName("desktopTest").dependencies {
            implementation(libs.junit)
            // Only the generator and its fidelity test see the extended
            // icon set now; the app owns the fifty it uses (TalonIcons).
            implementation(compose.materialIconsExtended)
            implementation(libs.kotlinx.coroutines.test)
            implementation(kotlin("test"))
            implementation(libs.ktor.client.mock)
            // Compose Multiplatform UI test runner — `runComposeUiTest`,
            // `onNodeWithText`, `onNodeWithTag`, `performMouseInput`,
            // etc. Used by the pointer-input regression guards
            // (right-click handler dispatch) and the layout breakpoint
            // tests (ChatPaneScaffoldTest).
            implementation(compose.desktop.uiTestJUnit4)
        }
    }
}

// Force the desktopTest worker JVM to headless mode. CI runners and
// some local Linux dev installs ship a headless JDK with no
// `libawt_xawt.so`; runComposeUiTest still initialises AWT and would
// otherwise blow up with `Could not initialize class java.awt.Toolkit`.
// Skiko's software renderer drives the test composition either way —
// headless satisfies AWT's thread checks without requiring X11.
tasks.withType<Test>().configureEach {
    jvmArgs("-Djava.awt.headless=true")
    // The app keeps its data under ~/.config/talon (AppDirs). A test run
    // must never write, or erase, the developer's real copy: the ship
    // eraser test deletes files there, and every run logged into it.
    val home = layout.buildDirectory.dir("test-home").get().asFile.absolutePath
    systemProperty("user.home", home)
    environment("XDG_CONFIG_HOME", "$home/.config")
    // The tests' temp dirs (Room databases, files) go under the build and
    // are emptied each run. In /tmp none was ever deleted: thousands of
    // runs filled the 16 GB tmpfs on 2026-10-18 and broke builds and PIT.
    val tmp = layout.buildDirectory.dir("test-tmp").get().asFile
    systemProperty("java.io.tmpdir", tmp.absolutePath)
    doFirst { tmp.deleteRecursively(); tmp.mkdirs() }
    // RuntimeClassVersionTest reads the release's JDK from here: a change
    // to it runs the tests again rather than reusing a cached pass.
    inputs.file(rootDir.resolve(".github/workflows/release.yml"))
    // Silero VAD ONNX model path for JVM-hosted VAD unit tests (Android-only asset, not bundled in desktopMain).
    val vadFile = rootProject.extra["vadModel"] as File
    systemProperty("talon.vadModel", vadFile.absolutePath)
    inputs.file(vadFile)
}

// Single source of truth for the app version. `derivePackageVersion`
// reads this same value, which keeps desktop installer filenames in
// lockstep with the Android side. Earlier revisions hard-coded the
// version inside derivePackageVersion and silently drifted — every
// release between 0.7.14 and 0.7.23 shipped with stale .dmg/.msi/.deb
// filenames because nobody updated both literals.
// Declared in gradle.properties so :androidApp and CI read the same
// value. The names are unchanged, so every use below still works.
// Build-time config: the env var CI sets, falling back to a Gradle
// property of the same shape.
//
// The env form is what release.yml uses, injecting from GitHub
// secrets. It cannot reach every builder, though: nomac builds iOS on
// a remote Mac from a snapshot of the working tree, with no
// environment of ours and — by design — without anything .gitignore
// excludes. Without a second channel, every iOS build ships with no
// TURN server and no sidecar, which is why calls off the local
// network have never worked there.
//
// So a property is read too. Put it in a file Gradle loads but git
// does not track, and never in gradle.properties, which is committed.
fun buildConfig(env: String, prop: String, fallback: String = ""): String =
    System.getenv(env)?.takeIf { it.isNotBlank() }
        ?: (project.findProperty(prop) as String?)?.takeIf { it.isNotBlank() }
        ?: fallback

val talonVersionCode = (property("talon.versionCode") as String).trim().toInt()
val talonVersionName = (property("talon.versionName") as String).trim()

// Surface the gradle-side version constants to commonMain code via a
// generated Kotlin source file. Without this, the About section in
// SettingsScreen would have no portable way to read the version —
// Android can ask PackageManager but desktop has no equivalent.
// Single source of truth: the two `talonVersion*` literals above.
val generateTalonBuild = tasks.register("generateTalonBuild") {
    val outputDir = layout.buildDirectory.dir("generated/talon-build/commonMain/kotlin")
    val capturedVersionName = talonVersionName
    val capturedVersionCode = talonVersionCode
    // Default party-line sidecar, injected at build time — never
    // committed. A ship with no SFU of its own is pointed here on
    // first connect so party lines work out of the box; group admins
    // can point their group somewhere else.
    //
    // The key is a shared secret: anyone who extracts it from a build
    // can mint a Galène token for any room on that server. It buys
    // "works immediately" at the cost of the host-gated membership
    // model on THAT server only — a group that sets its own sidecar
    // is unaffected. Replace with per-ship provisioning before this
    // is load-bearing.
    val sfuBase = buildConfig("TALON_DEFAULT_SFU_BASE", "talon.default.sfu.base")
    val sfuGroup = buildConfig("TALON_DEFAULT_SFU_GROUP", "talon.default.sfu.group", "talon")
    val sfuKey = buildConfig("TALON_DEFAULT_SFU_KEY", "talon.default.sfu.key")
    // Fallback STUN/TURN for 1:1 calls, adopted by a ship that has
    // none. Party lines don't need this — Galène hands out its own on
    // join — but a 1:1 has no server in the middle to ask, so an
    // unconfigured ship gathers host candidates and every call off the
    // local network fails with nothing to explain it.
    //
    // Format: url|user|cred, entries separated by ';'. Leave user and
    // cred empty for STUN. Example:
    //   stun:sfu.example:3478||;turn:sfu.example:3478|talon|s3cret
    //
    // Same trade as the SFU key above: the TURN credential ships in
    // the binary, so anyone can relay through that server. It buys
    // "calls work out of the box" and nothing else — TURN carries
    // SRTP it cannot read.
    val defaultIce = buildConfig("TALON_DEFAULT_ICE", "talon.default.ice")
    // A default sidecar since replaced: ships an earlier build pointed
    // there are moved to the one above (CallDefaults.retiredSfuBase).
    val retiredSfuBase = buildConfig("TALON_RETIRED_SFU_BASE", "talon.retired.sfu.base")
    inputs.property("versionName", capturedVersionName)
    inputs.property("versionCode", capturedVersionCode)
    inputs.property("sfuBase", sfuBase)
    inputs.property("sfuGroup", sfuGroup)
    inputs.property("sfuKey", sfuKey)
    inputs.property("defaultIce", defaultIce)
    inputs.property("retiredSfuBase", retiredSfuBase)
    outputs.dir(outputDir)
    doLast {
        val pkgDir = outputDir.get().asFile.resolve("io/nisfeb/talon")
        pkgDir.mkdirs()
        pkgDir.resolve("TalonBuild.kt").writeText(
            """
            package io.nisfeb.talon

            /** Build-time constants generated by composeApp/build.gradle.kts. */
            object TalonBuild {
                const val versionName: String = "$capturedVersionName"
                const val versionCode: Int = $capturedVersionCode

                /** Fallback party-line sidecar; empty base = none. */
                const val defaultSfuBase: String = "$sfuBase"
                const val defaultSfuGroup: String = "$sfuGroup"
                const val defaultSfuKey: String = "$sfuKey"

                /** Fallback ICE servers for 1:1, as url|user|cred
                 *  entries separated by ';'. Empty = none. */
                const val defaultIce: String = "$defaultIce"

                /** A replaced default sidecar; ships on it are moved. Empty = none. */
                const val retiredSfuBase: String = "$retiredSfuBase"
            }

            """.trimIndent(),
        )
        // Surface build constants that resolved empty. Empty is legitimate
        // (a dev build, or a feature not currently active), but a mistyped or
        // missing secret in the release env resolves empty too and would make
        // the feature a silent no-op in the shipped binary — the retired-SFU
        // migration pokes nobody, the default sidecar is unset. Logging it
        // makes that visible in the build log instead of undetectable.
        listOf(
            "defaultSfuBase" to sfuBase,
            "defaultSfuKey" to sfuKey,
            "defaultIce" to defaultIce,
            "retiredSfuBase" to retiredSfuBase,
        ).filter { it.second.isBlank() }.map { it.first }.takeIf { it.isNotEmpty() }?.let {
            logger.lifecycle("TalonBuild: empty build constants (inactive if unintended): ${it.joinToString()}")
        }
    }
}

compose.desktop {
    application {
        mainClass = "io.nisfeb.talon.compose.MainKt"

        // ProGuard chokes on OkHttp's optional Android / Conscrypt /
        // BouncyCastle integrations (classes referenced from platform-
        // detection branches that never run on desktop). Disabling
        // shrinking is the cleanest fix — desktop executables aren't
        // download-size constrained the way an APK is, so the savings
        // wouldn't justify maintaining `-dontwarn` rules. Stage F can
        // revisit if startup matters more.
        buildTypes.release.proguard {
            isEnabled.set(false)
        }

        // Since JDK 24 the JVM warns whenever a library loads native code
        // without leave, and a later JDK refuses: Skia, SQLite, ONNX,
        // llama.cpp, WebRTC and JNA (VLC, FileKit) all do here.
        jvmArgs += listOf("--enable-native-access=ALL-UNNAMED")
        // Compact object headers (JEP 519, JDK 25): 8 bytes off every
        // object's header. Live heap after start fell 13 to 12 MB on the
        // login screen; object-heavy heaps save more. The AOT cache below
        // is trained with it, and a cache only maps under the same flag.
        jvmArgs += listOf("-XX:+UseCompactObjectHeaders")
        // Main.kt sets the X11 window class to "Talon" so panels match the
        // window to its desktop entry; the field is in a package Java keeps
        // closed. Linux only: each OS packages on its own runner, and
        // elsewhere the JVM would warn the package doesn't exist.
        if (System.getProperty("os.name").startsWith("Linux")) {
            jvmArgs += listOf("--add-opens=java.desktop/sun.awt.X11=ALL-UNNAMED")
        }

        nativeDistributions {
            targetFormats(TargetFormat.Dmg, TargetFormat.Msi, TargetFormat.Deb)
            packageName = "Talon"
            // jpackage requires MAJOR > 0, but the Android-side
            // versionName still starts with "0." today (pre-1.0).
            // To keep installer filenames in lockstep with the
            // release tag, map "0.MINOR.PATCH" → "1.MINOR.PATCH"
            // until the project crosses 1.0 for real. After that
            // the read-through is straight identity. Source of
            // truth is composeApp/build.gradle.kts:versionName
            // (also what the release workflow's tag check reads).
            packageVersion = derivePackageVersion()
            description = "Native chat client for Urbit"
            copyright = "© 2026 ~nisfeb"
            vendor = "nisfeb"

            // java.naming = JNDI for OkHttp DNS, java.sql = JDBC stubs
            // pulled in by androidx.sqlite-bundled. Without these the
            // jpackage runtime image can't open a connection at all.
            // jdk.security.auth and jdk.net = dbus-java (FileKit's portal
            // file picker on Linux): the UID for the session bus's
            // EXTERNAL auth, and its unix-socket transport. Without them
            // the packaged app cannot reach the portal.
            modules("java.naming", "java.sql", "jdk.security.auth", "jdk.net")

            linux {
                iconFile.set(project.file("src/desktopMain/resources/icon.png"))
            }
            windows {
                iconFile.set(project.file("src/desktopMain/resources/icon.ico"))
                // Without these jpackage installs the app but leaves no
                // way to launch it: no Start Menu entry, no desktop
                // shortcut, just Talon.exe sitting in Program Files.
                menu = true
                menuGroup = "Groundwire"
                shortcut = true
                // Stable identity across versions. MSI uses it to
                // recognise an existing install and upgrade in place;
                // without it every release is a separate product and
                // they stack up in Add/Remove Programs.
                upgradeUuid = "caa028d1-1682-453f-a017-30b7dd8e8419"
                // No folder to pick. With one, every reinstall over the
                // last asked whether to install into a folder that already
                // exists (a user's report, 2026-11-01), which an upgrade
                // never needs. The in-app update passes the folder Talon
                // is in (windowsUpdateCommand), so it stays where it was.
                dirChooser = false
            }
            macOS {
                // .icns is generated on the macOS CI runner from icon-macos.png
                // (see .github/workflows/release.yml's "Generate macOS
                // icon" step) since iconutil is macOS-only. The file
                // doesn't live in the repo because it's a build artifact.
                // When absent (any non-mac local build, or a CI run that
                // didn't go through the icns step), the macOS bundle
                // falls back to jpackage's default icon — but local
                // packageReleaseDmg from a Mac will still work if you
                // run scripts/build-macos-icns.sh first.
                val icnsFile = project.file("src/desktopMain/resources/icon.icns")
                if (icnsFile.exists()) {
                    iconFile.set(icnsFile)
                }
                // The app's name to macOS: what a signature, and with it a
                // Screen Recording or microphone permission, belongs to. The
                // name every release so far has had (read from 1.8.48's
                // Info.plist), which the plugin took from the main class's
                // package: pinned, so moving that class cannot change it.
                bundleID = "io.nisfeb.talon.compose"
                // Signed with the owner's Developer ID where the release
                // workflow imports it (APPLE_SIGNING_IDENTITY, the name
                // after "Developer ID Application: ", and APPLE_KEYCHAIN);
                // ad-hoc everywhere else. Unsigned, macOS ties a permission
                // such as Screen Recording to one exact build, so an update
                // can leave Talon shown as allowed and refused; suspected,
                // not confirmed, in a Mac user's empty screen share
                // (2026-11-25). The plugin signs the .dylib and .jnilib files
                // inside the jars too, which notarization requires.
                System.getenv("APPLE_SIGNING_IDENTITY")?.takeIf { it.isNotBlank() }?.let { who ->
                    signing {
                        sign.set(true)
                        identity.set(who)
                        System.getenv("APPLE_KEYCHAIN")?.takeIf { it.isNotBlank() }?.let { keychain.set(it) }
                    }
                }
                // The usage string alone is NOT enough: jpackage signs
                // the bundle ad-hoc WITH the hardened-runtime flag, and
                // hardened runtime additionally requires the
                // audio-input ENTITLEMENT or the mic is denied silently
                // (no prompt, no TCC listing). Both files below carry
                // jpackage's three JVM defaults plus audio-input;
                // replacing the default file replaces, never merges.
                entitlementsFile.set(project.file("macos-entitlements.plist"))
                runtimeEntitlementsFile.set(project.file("macos-entitlements.plist"))
                // Without this key macOS TCC never shows the microphone
                // prompt, so webrtc-java's CoreAudio capture silently
                // records nothing — calls connect and playback works,
                // but the outgoing track is silence. Dev runs never hit
                // it because the mic permission belongs to the terminal.
                infoPlist {
                    extraKeysRawXml = """
                        <key>CFBundleDisplayName</key>
                        <string>Groundwire</string>
                        <key>NSMicrophoneUsageDescription</key>
                        <string>Groundwire uses the microphone for voice calls and speech-to-text dictation.</string>
                        <key>NSCameraUsageDescription</key>
                        <string>Groundwire uses the camera for video calls.</string>
                        <key>CFBundleURLTypes</key>
                        <array>
                            <dict>
                                <key>CFBundleURLName</key>
                                <string>io.nisfeb.talon.scheme</string>
                                <key>CFBundleURLSchemes</key>
                                <array>
                                    <string>talon</string>
                                </array>
                            </dict>
                        </array>
                    """
                }
            }
        }
    }
}

/**
 * Map "0.M.P → 1.M.P" so jpackage's MAJOR > 0 constraint is satisfied
 * while the project is still pre-1.0. Reads `talonVersionName` (the
 * same constant `android.defaultConfig.versionName` reads) so the
 * Android APKs and desktop installers always agree. After the project
 * crosses 1.0 the map is straight identity.
 *
 * jpackage also requires strict NUM.NUM.NUM in the version string, so
 * any pre-release suffix on the patch component (e.g. "0-rc1") gets
 * stripped before joining. Android `versionName` keeps the full string
 * — only the desktop installer sees the truncated form.
 */
fun derivePackageVersion(): String {
    val parts = talonVersionName.split(".")
    if (parts.size < 3) return "1.0.0"
    val major = parts[0].toIntOrNull() ?: return "1.0.0"
    val patch = parts[2].substringBefore('-')
    return if (major == 0) "1.${parts[1]}.$patch" else "${parts[0]}.${parts[1]}.$patch"
}

// Make every Kotlin compile task wait on the version-file generator.
// Without this, a clean build can fail because compileKotlinDesktop
// runs before TalonBuild.kt has been written. Using `withType` covers
// every target's Kotlin compile (Android variants + desktop) without
// having to enumerate them by name.
tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompilationTask<*>>().configureEach {
    dependsOn(generateTalonBuild)
}
// KSP2 runs symbol processing in a standalone KspAATask, not a
// KotlinCompilationTask, so the withType() above misses it. Those tasks
// read the same generated commonMain source dir, so without this Gradle's
// validation fails: "kspDebugKotlinAndroid uses output of generateTalonBuild
// without declaring a dependency." Match by name to cover every target's
// ksp task (kspKotlinDesktop, kspDebugKotlinAndroid, kspKotlinIosArm64, …).
tasks.matching { it.name.startsWith("ksp") }.configureEach {
    dependsOn(generateTalonBuild)
}

// Manual smoke task for the desktop notifier — emits a real native
// notification so the path can be verified against the user's DE.
// Not part of any default lifecycle; run explicitly:
//     ./gradlew :composeApp:notifierSmoke
tasks.register<JavaExec>("notifierSmoke") {
    description = "Fire a single native notification via SystemNotifier (manual UX check)."
    group = "verification"
    val desktopMain = kotlin.targets.getByName("desktop")
        .compilations.getByName("main")
    classpath = files(
        desktopMain.output.allOutputs,
        desktopMain.runtimeDependencyFiles,
    )
    mainClass.set("io.nisfeb.talon.notify.SystemNotifierSmokeKt")
}

// Manual smoke for the desktop on-device embedder — verifies whether
// DJL's ONNX + HuggingFace tokenizer runs on this host or SIGSEGVs
// (the reason isOnDeviceAiSupported is off on desktop). Run explicitly:
//     ./gradlew :composeApp:embedderSmoke
tasks.register<JavaExec>("embedderSmoke") {
    description = "Run DesktopEmbedder against a couple of strings (verify ONNX/tokenizer works on this host)."
    group = "verification"
    val desktopMain = kotlin.targets.getByName("desktop")
        .compilations.getByName("main")
    classpath = files(
        desktopMain.output.allOutputs,
        desktopMain.runtimeDependencyFiles,
    )
    mainClass.set("io.nisfeb.talon.ai.DesktopEmbedderSmokeKt")
}

// Live X11/Wayland smoke check for Linux PRIMARY selection publishing.
// Unlike `desktopTest`, this JavaExec task is NOT forced headless so it
// opens a real ComposeWindow, drags across a SelectionContainer with
// AWT Robot, and verifies external PRIMARY vs CLIPBOARD via xsel.
// Run under a display or virtual X11:
//     xvfb-run -a ./gradlew :composeApp:primarySelectionSmoke
tasks.register<JavaExec>("primarySelectionSmoke") {
    description = "Verify Linux PRIMARY selection publishing in a live ComposeWindow via AWT Robot + xsel."
    group = "verification"
    val desktopTest = kotlin.targets.getByName("desktop")
        .compilations.getByName("test")
    classpath = files(
        desktopTest.output.allOutputs,
        desktopTest.runtimeDependencyFiles,
    )
    mainClass.set("io.nisfeb.talon.ui.LinuxPrimarySelectionSmokeKt")
}

// Room 2.7 KMP generates per-target. We attach the room-compiler
// KSP processor to each leaf target individually so the generated
// DAO impls + AppDatabase_Impl land in the right source set. The
// kotlin.sourceSets DSL doesn't expose ksp(...) helpers in this
// shape (yet), so the per-target configurations are referenced by
// name via the top-level dependencies block.
dependencies {
    add("kspAndroid", libs.androidx.room.compiler)
    add("kspDesktop", libs.androidx.room.compiler)
    // Room's KSP processor runs per iOS target too, generating the
    // native DAO impls + AppDatabase_Impl + AppDatabaseConstructor
    // actual into each iOS source set.
    add("kspIosArm64", libs.androidx.room.compiler)
    add("kspIosSimulatorArm64", libs.androidx.room.compiler)
}

ksp {
    // Export schemas so we can audit migrations. Desktop and
    // Android both write here; Room namespaces the JSON output by
    // database name + version, so the two targets coexist.
    arg("room.schemaLocation", "$projectDir/schemas")
}

// The one Mac executable the Compose plugin leaves unsigned in a jar: see the
// script. Only where the release is signed, and before the .dmg is made.
if (!System.getenv("APPLE_SIGNING_IDENTITY").isNullOrBlank()) {
    tasks.matching { it.name == "createReleaseDistributable" }.configureEach {
        val script = rootProject.file("scripts/sign-macos-helpers.sh").path
        val entitlements = project.file("macos-entitlements.plist").path
        val app = layout.buildDirectory.dir("compose/binaries/main-release/app/Talon.app")
        doLast {
            val exit = ProcessBuilder("bash", script, app.get().asFile.path, entitlements)
                .inheritIO().start().waitFor()
            check(exit == 0) { "sign-macos-helpers.sh failed with $exit" }
        }
    }
}

// ─── Native-lib slimming for the desktop release distributable ───
//
// DJL's onnxruntime-engine + huggingface tokenizers ship single fat
// JARs containing native libraries for every supported platform
// (linux-x64, linux-aarch64, osx-x64, osx-aarch64, win-x64). A
// jpackage installer for one host platform doesn't need the others —
// each platform's CI matrix entry produces a single .deb / .dmg /
// .msi from the same source distributable, and we want each artifact
// to ship only its host's natives.
//
// The slim step rewrites the bundled JARs in place, post-
// createReleaseDistributable but pre-package*. ONNX Runtime detects
// host platform and loads from a single subdir; absent subdirs are
// never enumerated, so removing them is invisible to the runtime.
//
// Pure JVM impl (no `zip` binary dep) so this works the same on
// every CI runner.

val slimReleaseDistributable = tasks.register("slimReleaseDistributable") {
    description = "Strip non-host-platform native libs from bundled DJL/ONNX/tokenizers JARs in the release distributable."
    dependsOn("createReleaseDistributable")
    val distDirProvider = layout.buildDirectory.dir("compose/binaries/main-release/app/Talon")
    outputs.dir(distDirProvider)
    doLast {
        // All helpers inlined inside doLast so the configuration
        // cache doesn't have to serialize a reference back to the
        // build script's class for top-level helper functions
        // (which the cache rejects as "Gradle script object
        // references are not supported").
        val distDir = distDirProvider.get().asFile
        val libApp = File(distDir, "lib/app")
        if (!libApp.isDirectory) {
            println("slimReleaseDistributable: $libApp not found, skipping")
            return@doLast
        }
        val osName = System.getProperty("os.name").lowercase()
        val osArch = System.getProperty("os.arch").lowercase()
        val isArm = "aarch64" in osArch || "arm64" in osArch
        val (onnxKeep, tokKeep) = when {
            "linux" in osName && isArm -> "linux-aarch64" to "linux-aarch64"
            "linux" in osName -> "linux-x64" to "linux-x86_64"
            "mac" in osName && isArm -> "osx-aarch64" to "osx-aarch64"
            "mac" in osName -> "osx-x64" to "osx-x86_64"
            "windows" in osName -> "win-x64" to "win-x86_64"
            else -> error(
                "slimReleaseDistributable: unsupported host OS/arch: $osName/$osArch — " +
                    "add a mapping for it in build.gradle.kts"
            )
        }
        println("==> slimReleaseDistributable: keep onnx=$onnxKeep, tokenizers=$tokKeep")

        fun humanBytes(b: Long): String = when {
            b >= 1_000_000_000 -> "%.1f GB".format(b / 1_000_000_000.0)
            b >= 1_000_000 -> "%.1f MB".format(b / 1_000_000.0)
            b >= 1_000 -> "%.1f kB".format(b / 1_000.0)
            else -> "$b B"
        }

        fun slimJarInPlace(jar: File, keep: (String) -> Boolean) {
            val before = jar.length()
            val tmp = File(jar.parentFile, jar.name + ".slim.tmp")
            var droppedBytes = 0L
            var droppedCount = 0
            ZipFile(jar).use { input ->
                ZipOutputStream(tmp.outputStream().buffered()).use { output ->
                    val entries = input.entries()
                    while (entries.hasMoreElements()) {
                        val entry = entries.nextElement()
                        if (!keep(entry.name)) {
                            droppedBytes += entry.size.coerceAtLeast(0)
                            droppedCount += 1
                            continue
                        }
                        val newEntry = ZipEntry(entry.name)
                        newEntry.time = entry.time
                        output.putNextEntry(newEntry)
                        input.getInputStream(entry).use { it.copyTo(output) }
                        output.closeEntry()
                    }
                }
            }
            if (droppedCount == 0) {
                tmp.delete()
                return
            }
            Files.move(
                tmp.toPath(), jar.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
            val after = jar.length()
            println(
                "  slim ${jar.name.padEnd(55)} ${humanBytes(before)} → ${humanBytes(after)} " +
                    "(-$droppedCount entries, ${humanBytes(droppedBytes)} uncompressed)"
            )
        }

        libApp.listFiles { _, n -> n.startsWith("onnxruntime-") && n.endsWith(".jar") }
            ?.forEach { jar ->
                slimJarInPlace(jar) { entry ->
                    !entry.startsWith("ai/onnxruntime/native/") ||
                        entry.startsWith("ai/onnxruntime/native/$onnxKeep/")
                }
            }
        libApp.listFiles { _, n -> n.startsWith("tokenizers-") && n.endsWith(".jar") }
            ?.forEach { jar ->
                slimJarInPlace(jar) { entry ->
                    // Top-level files in native/lib/ (no platform
                    // subdir) are NOT platform natives — they include
                    // `native/lib/tokenizers.properties` which the
                    // Rust engine reads at static-init time. Stripping
                    // it makes OrtNDManager init fail with
                    // "AssertionError: No tokenizers version found in
                    // property file" → "Could not initialize class
                    // ai.djl.onnxruntime.engine.OrtNDManager" → every
                    // embed call returns null and the indexer never
                    // produces an embedding. Keep top-level files;
                    // only strip platform subdirs that don't match
                    // the host.
                    if (!entry.startsWith("native/lib/")) return@slimJarInPlace true
                    val rel = entry.removePrefix("native/lib/")
                    if (!rel.contains("/")) return@slimJarInPlace true
                    entry.startsWith("native/lib/$tokKeep/")
                }
            }
    }
}

// The JDK's AOT cache (JEPs 483, 514, 515), for the AppImage: a training
// launch records the classes startup loads and links, and later launches
// map them in instead of doing that work again. First frame went from
// 2.9-3.6 s to 1.7-1.9 s. Trained through the app's own launcher, so the
// runtime, classpath and flags are exactly what users run. The JVM refuses
// a cache whose jars changed size or mtime (and then starts as before), so
// only a copy that keeps mtimes can carry one: build-appimage.sh does
// (cp -a); jpackage's deb, DMG and MSI rebuild or copy the app without
// them, so they get no cache. The task proves the trained app starts and
// maps the cache, and on any failure puts the untrained config back:
// training never fails a release. It needs a display (CI: xvfb-run).
val trainReleaseAotCache = tasks.register("trainReleaseAotCache") {
    description = "Train a JDK AOT cache into the Linux release app image, or leave it without one."
    dependsOn(slimReleaseDistributable)
    val appRoot = layout.buildDirectory.dir("compose/binaries/main-release/app/Talon")
    val scratch = layout.buildDirectory.dir("tmp/aot")
    onlyIf("the cache only reaches users through the Linux AppImage") { "linux" in System.getProperty("os.name").lowercase() }
    doLast {
        val tmp = scratch.get().asFile.apply { deleteRecursively(); mkdirs() }
        val bundle = appRoot.get().asFile
        val launcher = File(bundle, "bin/Talon")
        val appDir = File(bundle, "lib/app")
        val cfg = File(appDir, "Talon.cfg")
        val cache = File(appDir, "talon.aot")
        val conf = File(appDir, "talon.aotconf")
        // Without any cache option, so a rerun on a trained image starts clean.
        val original = cfg.readText().lines().filterNot { it.startsWith("java-options=-XX:AOT") }.joinToString("\n")

        fun withOptions(vararg opts: String) = cfg.writeText(
            original.replaceFirst("[JavaOptions]\n", "[JavaOptions]\n" + opts.joinToString("") { "java-options=$it\n" }),
        )
        fun launch(name: String, seconds: Long, vararg env: Pair<String, String>): String {
            val out = File(tmp, "$name.log")
            val pb = ProcessBuilder(launcher.absolutePath).redirectErrorStream(true).redirectOutput(out)
            // A throwaway profile: its own data dir and lock, the login screen.
            pb.environment().putAll(mapOf("TALON_PROFILE" to "aot-training", "XDG_CONFIG_HOME" to File(tmp, "profile").absolutePath) + env)
            val p = pb.start()
            if (!p.waitFor(seconds, TimeUnit.SECONDS)) {
                p.destroyForcibly()
                error("$name did not finish in $seconds s")
            }
            val text = out.readText()
            check(p.exitValue() == 0) { "$name exited ${p.exitValue()}: ${text.takeLast(2000)}" }
            return text
        }
        cfg.writeText(original)
        if (System.getenv("DISPLAY").isNullOrEmpty() && System.getenv("WAYLAND_DISPLAY").isNullOrEmpty()) {
            // Without one the app waits for a window, it does not fail.
            logger.warn("AOT cache not trained, no display: the AppImage goes without it")
            return@doLast
        }
        try {
            withOptions("-XX:AOTMode=record", "-XX:AOTConfiguration=\$APPDIR/talon.aotconf")
            launch("record", 180, "TALON_EXIT_AFTER_FIRST_FRAME_MS" to "3000")
            // Class data only, no machine code: the cache is trained on the
            // build machine, and JDK 25 keeps its adapters and stubs as that
            // CPU's code. A runner's AVX-512 adapter crashed the AppImage on
            // a Ryzen 3950X with SIGILL (2026-10-06). Class data is the same
            // on every x86-64.
            withOptions(
                "-XX:AOTMode=create", "-XX:AOTConfiguration=\$APPDIR/talon.aotconf", "-XX:AOTCache=\$APPDIR/talon.aot",
                "-XX:+UnlockDiagnosticVMOptions", "-XX:-AOTAdapterCaching", "-XX:-AOTStubCaching",
            )
            launch("create", 300)
            conf.delete()
            withOptions("-XX:AOTCache=\$APPDIR/talon.aot")
            val proof = launch("verify", 120, "TALON_EXIT_AFTER_FIRST_FRAME_MS" to "0", "JAVA_TOOL_OPTIONS" to "-Xlog:aot=info,class+path=info,aot+codecache+init=info")
            check("talon-first-frame-ms" in proof && "Archived app classpath validation: passed" in proof && "[error][aot" !in proof.replace(" ", "")) {
                "the trained app did not map its cache: ${proof.lines().filter { "aot" in it || "class,path" in it }.takeLast(10)}"
            }
            check("AOT Code Cache is empty" in proof) {
                "the cache carries machine code for the build machine's CPU: ${proof.lines().filter { "codecache" in it }.take(5)}"
            }
            logger.lifecycle("AOT cache trained: ${cache.length() / (1024 * 1024)} MB, ${proof.lines().firstOrNull { "talon-first-frame-ms" in it }}")
        } catch (e: Exception) {
            logger.warn("AOT cache not trained, the AppImage goes without it: ${e.message}")
            cfg.writeText(original)
            cache.delete()
            conf.delete()
        }
    }
}

afterEvaluate {
    listOf(
        "packageReleaseDeb", "packageReleaseDmg", "packageReleaseMsi",
        "packageReleaseAppImage", "packageReleaseDistributableForCurrentOS",
    ).forEach { name ->
        tasks.matching { it.name == name }.configureEach {
            dependsOn(slimReleaseDistributable)
        }
    }
}

