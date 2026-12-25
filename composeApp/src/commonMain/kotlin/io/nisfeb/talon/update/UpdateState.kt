package io.nisfeb.talon.update
import io.nisfeb.talon.util.ioDispatcher

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.concurrent.Volatile

/**
 * Pluggable installer hook so commonMain can drive both the Android
 * PackageInstaller-backed download/install path and the desktop
 * self-update installer.
 */
interface UpdateInstallerHook {
    suspend fun download(
        manifest: UpdateManifest,
        onProgress: (Int) -> Unit,
        onReady: (String) -> Unit,
        onFailure: (String) -> Unit,
    )

    fun install(apkPath: String)

    /** What tapping Ready will do, in a sentence for the banner. */
    val readyHint: String
}

/** Runtime info commonMain UpdateState needs without touching Android Context. */
interface UpdateRuntime {
    /** Currently-installed app versionCode. */
    fun installedVersionCode(): Int

    /**
     * SDK level the host can satisfy. On Android this is
     * `Build.VERSION.SDK_INT`. On desktop, anything we accept (the
     * APK is meaningless there anyway) — return Int.MAX_VALUE so
     * minSdk gating never blocks a desktop banner test.
     */
    fun supportedSdk(): Int
}

/**
 * Process-wide source of truth for the "is there an update?" banner and
 * the manual update controls in Settings → About.
 */
class UpdateState(
    private val scope: CoroutineScope,
    private val runtime: UpdateRuntime,
    private val installer: UpdateInstallerHook,
    private val checker: UpdateChecker? = null,
) {
    /** True on builds wired with an [UpdateChecker] (desktop + Android sideload; false on iOS). */
    val canCheck: Boolean get() = checker != null

    private val _status = MutableStateFlow<UpdateStatus>(UpdateStatus.Idle)
    val status: StateFlow<UpdateStatus> = _status.asStateFlow()

    /**
     * Newest eligible manifest seen in this process. Survives [dismiss]
     * so Settings → About can still offer the update even after the user
     * closes the top banner.
     */
    private val _latestManifest = MutableStateFlow<UpdateManifest?>(null)
    val latestManifest: StateFlow<UpdateManifest?> = _latestManifest.asStateFlow()

    private val _checkResult = MutableStateFlow<UpdateCheckResult>(UpdateCheckResult.Idle)
    val checkResult: StateFlow<UpdateCheckResult> = _checkResult.asStateFlow()

    @Volatile
    private var dismissedVersionCode: Int? = null

    fun onManifest(manifest: UpdateManifest) {
        applyManifest(manifest, forceBanner = false)
    }

    private fun applyManifest(manifest: UpdateManifest, forceBanner: Boolean) {
        val installed = runtime.installedVersionCode()
        if (manifest.versionCode <= installed) return
        if (manifest.minSdk > runtime.supportedSdk()) return
        val prev = _latestManifest.value
        if (prev == null || manifest.versionCode >= prev.versionCode) {
            _latestManifest.value = manifest
        }
        if (forceBanner) {
            dismissedVersionCode = null
        } else if (dismissedVersionCode == manifest.versionCode) {
            return
        }
        when (val cur = _status.value) {
            is UpdateStatus.Downloading,
            is UpdateStatus.Ready -> return
            else -> {
                if (cur is UpdateStatus.Available && cur.manifest.versionCode == manifest.versionCode) {
                    return
                }
                _status.value = UpdateStatus.Available(manifest)
            }
        }
    }

    /**
     * Explicit user-initiated check from Settings → About. Bypasses the
     * periodic check throttle and re-surfaces an eligible update even if
     * the banner was previously dismissed.
     */
    fun checkNow() {
        val c = checker ?: return
        if (_checkResult.value is UpdateCheckResult.Checking) return
        _checkResult.value = UpdateCheckResult.Checking
        scope.launch(ioDispatcher) {
            val manifest = try {
                c.checkNow()
            } catch (e: kotlinx.coroutines.CancellationException) {
                _checkResult.value = UpdateCheckResult.Idle
                throw e
            } catch (_: Throwable) {
                null
            }
            if (manifest == null) {
                _checkResult.value = UpdateCheckResult.Failed
                return@launch
            }
            val installed = runtime.installedVersionCode()
            if (manifest.versionCode > installed && manifest.minSdk <= runtime.supportedSdk()) {
                applyManifest(manifest, forceBanner = true)
                _checkResult.value = UpdateCheckResult.Available(manifest)
            } else {
                _latestManifest.value = null
                _checkResult.value = UpdateCheckResult.UpToDate
            }
        }
    }

    fun startDownload(manifest: UpdateManifest) {
        if (_status.value is UpdateStatus.Downloading) return
        dismissedVersionCode = null
        _status.value = UpdateStatus.Downloading(manifest, 0)
        scope.launch(ioDispatcher) {
            // Thrown out of (a phone with its download manager disabled), the
            // banner stayed at "Downloading 0%" with no way to try again.
            io.nisfeb.talon.util.runSuspendCatching {
                installer.download(
                    manifest = manifest,
                    onProgress = { pct ->
                        _status.value = UpdateStatus.Downloading(manifest, pct)
                    },
                    onReady = { apkPath ->
                        _status.value = UpdateStatus.Ready(manifest, apkPath, installer.readyHint)
                    },
                    onFailure = { message ->
                        _status.value = UpdateStatus.Failed(manifest, message)
                    },
                )
            }.onFailure { _status.value = UpdateStatus.Failed(manifest, "Couldn't download the update: ${it.message ?: it::class.simpleName}") }
        }
    }

    fun launchInstaller(apkPath: String) {
        installer.install(apkPath)
    }

    fun dismiss() {
        when (val cur = _status.value) {
            is UpdateStatus.Available -> {
                dismissedVersionCode = cur.manifest.versionCode
                _status.value = UpdateStatus.Idle
            }
            is UpdateStatus.Failed -> {
                cur.manifest?.let { dismissedVersionCode = it.versionCode }
                _status.value = UpdateStatus.Idle
            }
            else -> Unit
        }
    }
}

/**
 * No-op fallback for targets with no self-update path (iOS, tests).
 * Desktop self-update exists — see DesktopUpdateInstaller in
 * desktopMain — so this hook is only for platforms where installing
 * from a manifest isn't wired at all.
 */
class NoopUpdateInstallerHook : UpdateInstallerHook {
    override suspend fun download(
        manifest: UpdateManifest,
        onProgress: (Int) -> Unit,
        onReady: (String) -> Unit,
        onFailure: (String) -> Unit,
    ) {
        onFailure("This build cannot self-update.")
    }

    override val readyHint = ""

    override fun install(apkPath: String) {
        // No-op.
    }
}

/**
 * Default runtime for targets without a real version source —
 * pretends version 0 is installed so any manifest looks newer. Pair
 * with a real installer hook (Android's UpdateInstaller, desktop's
 * DesktopUpdateInstaller); with NoopUpdateInstallerHook the banner
 * renders but install is a no-op.
 */
class StaticUpdateRuntime(
    private val versionCode: Int = 0,
    private val sdk: Int = Int.MAX_VALUE,
) : UpdateRuntime {
    override fun installedVersionCode(): Int = versionCode
    override fun supportedSdk(): Int = sdk
}
