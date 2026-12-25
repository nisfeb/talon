package io.nisfeb.talon.update

import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.contentLength
import io.ktor.http.isSuccess
import io.ktor.utils.io.readAvailable
import io.nisfeb.talon.ui.DesktopUriHandler
import io.nisfeb.talon.util.Log
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/**
 * Which installer a desktop Talon can take. An AppImage swaps itself
 * for the new one and restarts; the packaged installs hand the file
 * to the system, which knows how to install a deb, mount a dmg, or
 * run an msi.
 */
enum class DesktopUpdateFlavor(val manifestKey: String) {
    AppImage("appimage"), Deb("deb"), Dmg("dmg"), Msi("msi");
}

/** How this Talon was installed, from the process's own environment. */
fun desktopUpdateFlavor(appImagePath: String?, osName: String): DesktopUpdateFlavor? {
    if (!appImagePath.isNullOrBlank()) return DesktopUpdateFlavor.AppImage
    val os = osName.lowercase()
    return when {
        "linux" in os -> DesktopUpdateFlavor.Deb
        "mac" in os || "darwin" in os -> DesktopUpdateFlavor.Dmg
        "windows" in os -> DesktopUpdateFlavor.Msi
        else -> null
    }
}

/**
 * The detached waiter that upgrades a Windows install after Talon has
 * exited: wait for [pid] to be gone, run the MSI with no reboot (the
 * files are free by then, so none is needed), then start the upgraded
 * launcher at [appPath]. PowerShell single-quotes each path, so a space
 * in one (Program Files) survives; a literal single quote in a path is
 * doubled, which is its PowerShell escape. Start-Process joins its
 * -ArgumentList with spaces and quotes nothing, so msiexec would split
 * an MSI path with a space in it (C:\Users\Jo Smith\...): the path goes
 * in double quotes, made with [char]34 so no literal " has to survive
 * the command line Java builds for powershell.exe.
 *
 * /passive shows the progress and asks nothing: an update walked the
 * whole installer, and its folder page asked whether to install into
 * the folder Talon was already in (a user's report, 2026-11-01).
 * INSTALLDIR, jpackage's folder property, is the folder of [appPath],
 * so the upgrade lands where Talon is and the relaunch finds it.
 *
 * Pure so a test can pin the flags without spawning anything. msiexec
 * self-elevates for a per-machine product, so no RunAs is forced on a
 * per-user install.
 */
internal fun windowsUpdateCommand(pid: Long, msiPath: String, appPath: String): List<String> {
    fun q(s: String) = s.replace("'", "''")
    val dir = appPath.substringBeforeLast('\\', missingDelimiterValue = "")
    val into = if (dir.isEmpty()) "" else " + ' INSTALLDIR=' + [char]34 + '${q(dir)}' + [char]34"
    return listOf(
        "powershell", "-NoProfile", "-NonInteractive", "-WindowStyle", "Hidden", "-Command",
        "Wait-Process -Id $pid -ErrorAction SilentlyContinue; " +
            "Start-Process msiexec -Wait -ArgumentList ('/i ' + [char]34 + '${q(msiPath)}' + [char]34 + ' /passive /norestart'$into); " +
            "Start-Process -FilePath '${q(appPath)}'",
    )
}

/**
 * Desktop [UpdateInstallerHook]: fetches the installer for the way
 * this Talon was installed, checks its hash, and applies it.
 *
 * A manifest from before desktop installers were listed, or an
 * install kind the manifest lacks, falls back to the releases page in
 * a browser, which is all desktop ever had until now.
 */
class DesktopUpdateInstaller(
    private val http: HttpClient,
    private val updatesDir: File,
    /** Shut the app down cleanly and exit; a detached waiter starts
     *  the new AppImage as soon as this process is gone. */
    private val quit: () -> Unit,
    private val appImagePath: String? = System.getenv("APPIMAGE"),
    private val osName: String = System.getProperty("os.name", ""),
    /** The packaged launcher's own path, which jpackage sets. Lets the
     *  Windows updater reopen Talon after the MSI runs; null off a
     *  packaged build, which falls back to just opening the installer. */
    private val appPath: String? = System.getProperty("jpackage.app-path"),
    private val releasesPageUrl: String = "https://github.com/nisfeb/talon/releases/latest",
    /** Starts the new AppImage once this process is gone; a test's own. */
    private val restart: (File) -> Unit = ::spawnRestartAfterExit,
) : UpdateInstallerHook {

    private val flavor = desktopUpdateFlavor(appImagePath, osName)

    override val readyHint: String = when {
        flavor == DesktopUpdateFlavor.AppImage -> "Verified — Groundwire will restart into it."
        flavor == DesktopUpdateFlavor.Msi && appPath != null ->
            "Verified — Groundwire will close, update, and reopen."
        flavor == DesktopUpdateFlavor.Deb || flavor == DesktopUpdateFlavor.Dmg ||
            flavor == DesktopUpdateFlavor.Msi -> "Verified — opens the installer."
        // Never reaches Ready: with no flavor, download() falls back
        // to the releases page and reports onFailure instead.
        else -> ""
    }

    override suspend fun download(
        manifest: UpdateManifest,
        onProgress: (Int) -> Unit,
        onReady: (String) -> Unit,
        onFailure: (String) -> Unit,
    ) {
        val asset = flavor?.let { manifest.desktop[it.manifestKey] }
        if (asset == null) {
            if (!DesktopUriHandler.tryOpenUri(releasesPageUrl)) {
                onFailure("Couldn't open browser. Visit $releasesPageUrl manually.")
                return
            }
            onFailure("Opened the releases page in your browser — download and replace your install.")
            return
        }
        updatesDir.mkdirs()
        val name = io.nisfeb.talon.update.sanitizedUpdateFileName(
            asset.url,
            "talon-update-${flavor?.manifestKey ?: "installer"}",
        )
        val target = File(updatesDir, name)
        val part = File(updatesDir, target.name + ".part")
        runCatching {
            http.prepareGet(asset.url) {
                header("User-Agent", "Talon-UpdateInstaller")
                timeout { requestTimeoutMillis = 30L * 60 * 1000 }
            }.execute { resp ->
                if (!resp.status.isSuccess()) error("HTTP ${resp.status.value}")
                val total = resp.contentLength() ?: -1L
                val channel = resp.bodyAsChannel()
                val md = MessageDigest.getInstance("SHA-256")
                var done = 0L
                part.outputStream().use { out ->
                    val buf = ByteArray(256 * 1024)
                    while (true) {
                        val n = channel.readAvailable(buf, 0, buf.size)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        md.update(buf, 0, n)
                        done += n
                        if (total > 0) onProgress(((done * 100) / total).toInt().coerceIn(0, 99))
                    }
                }
                val got = md.digest().joinToString("") { "%02x".format(it) }
                // Corruption guard only — the hash and the payload
                // come from the same origin (see RELEASE.md, "Update
                // payload trust model"), so this is not a signature.
                // Pinned-key minisign/cosign is the planned hardening.
                if (got != asset.sha256) error("downloaded file failed SHA-256 check")
                Files.move(part.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        }.onFailure {
            part.delete()
            if (it is kotlinx.coroutines.CancellationException) throw it
            Log.w(TAG, "download failed: ${it.message}")
            onFailure("Couldn't download the update: ${it.message ?: it::class.simpleName}")
            return
        }
        // Prune older installers so the updates dir doesn't accumulate
        // one download per past update.
        updatesDir.listFiles()?.forEach { old ->
            if (old.name != target.name) old.delete()
        }
        onReady(target.absolutePath)
    }

    override fun install(apkPath: String) {
        val file = File(apkPath)
        if (flavor == DesktopUpdateFlavor.AppImage && appImagePath != null) {
            // Off the caller's thread, the window's: copying a few hundred
            // megabytes to another disk froze it. One at a time.
            if (replacing.compareAndSet(false, true)) {
                kotlin.concurrent.thread(name = "update-swap") {
                    try { replaceAppImage(file, File(appImagePath)) } finally { replacing.set(false) }
                }
            }
        } else if (flavor == DesktopUpdateFlavor.Msi && appPath != null) {
            applyMsiAndRestart(file, appPath)
        } else {
            // Hand the file to the system by path (a deb opens in the package
            // installer, a dmg mounts, an msi runs), and check it was taken.
            // If no opener accepted it, reveal the containing folder so the
            // downloaded installer isn't a dead end the user can't find.
            if (!DesktopUriHandler.openFile(file)) {
                Log.w(TAG, "no opener took ${file.name}; revealing its folder")
                DesktopUriHandler.openFile(file.parentFile)
            }
        }
    }

    private val replacing = java.util.concurrent.atomic.AtomicBoolean(false)

    /**
     * Apply a Windows MSI without the reboot a running app forces.
     * Opening the .msi while Talon still holds its bundled runtime open
     * makes Windows schedule the file swap for the next boot, and that
     * reboot-time upgrade can leave the jpackage launcher with no
     * working runtime — the "Failed to launch JVM" a user hit. Instead
     * a detached waiter sits until this process exits, runs the
     * installer with the files now free (so no reboot is needed), and
     * starts the upgraded Talon. Same shape as [replaceAppImage]:
     * spawn, then quit. If the waiter cannot start, fall back to
     * opening the installer the old way and stay running.
     */
    private fun applyMsiAndRestart(msi: File, launcher: String) {
        val ok = runCatching {
            ProcessBuilder(windowsUpdateCommand(ProcessHandle.current().pid(), msi.absolutePath, launcher))
                .redirectInput(ProcessBuilder.Redirect.from(File("NUL")))
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start()
        }.onFailure { Log.w(TAG, "could not start the MSI update waiter: ${it.message}") }.isSuccess
        if (ok) quit()
        else if (!DesktopUriHandler.openFile(msi)) {
            DesktopUriHandler.openFile(msi.parentFile)
        }
    }

    /**
     * Swap the running AppImage for [fresh] and restart into it.
     * Linux keeps the running file's inode alive, so the move is safe
     * under our own feet; a location we cannot write to (a system
     * dir) leaves the download where it is and shows it.
     *
     * The new binary is NOT started directly: the old process still
     * holds the pier lock at this point and vere refuses to boot a
     * locked pier, so a detached waiter shell execs the new AppImage
     * only after this process has exited.
     */
    private fun replaceAppImage(fresh: File, current: File) {
        val ok = runCatching {
            fresh.setExecutable(true, false)
            swapIn(fresh, current)
        }.onFailure { Log.w(TAG, "could not replace ${current.path}: ${it.message}") }.isSuccess
        if (!ok) {
            DesktopUriHandler.openFile(fresh.parentFile)
            return
        }
        // The new one is in place and the download used up, so a restart
        // that would not start is not a failed update: the next start is it.
        runCatching { restart(current) }.onFailure { Log.w(TAG, "could not start the restart waiter: ${it.message}") }
        quit()
    }

    internal companion object {
        /** [fresh] in [current]'s place, whole or not at all. */
        fun swapIn(fresh: File, current: File) {
            // Beside it first: an atomic move cannot cross filesystems, and
            // the download is under home while the AppImage may not be.
            val beside = File(current.absoluteFile.parentFile, current.name + ".new")
            try {
                Files.copy(fresh.toPath(), beside.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES)
                Files.move(beside.toPath(), current.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } finally {
                Files.deleteIfExists(beside.toPath())
            }
            fresh.delete()
        }

        /**
         * Detached waiter that execs [current] once this process is gone.
         * A tiny `sh` polls for our pid to vanish, then execs the new
         * AppImage; when we exit the shell is reparented to init, so it
         * outlives us without holding the JVM open. stdio is cut loose so
         * the child can't inherit a pipe that keeps a parent reader
         * blocked.
         */
        private fun spawnRestartAfterExit(current: File) {
            val pid = ProcessHandle.current().pid()
            ProcessBuilder(
                "sh", "-c",
                "while kill -0 \"$1\" 2>/dev/null; do sleep 0.2; done; exec \"$2\"",
                "talon-update-waiter", pid.toString(), current.absolutePath,
            )
                .redirectInput(ProcessBuilder.Redirect.from(File("/dev/null")))
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start()
        }

        private const val TAG = "DesktopUpdateInstaller"
    }
}
