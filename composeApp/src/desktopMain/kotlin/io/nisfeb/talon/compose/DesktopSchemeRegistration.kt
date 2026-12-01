package io.nisfeb.talon.compose

import io.nisfeb.talon.util.AppDirs
import io.nisfeb.talon.util.Log
import java.io.File
import java.nio.charset.StandardCharsets

/**
 * Registers the `talon://` URL scheme with the desktop OS when running from a
 * packaged Talon binary (AppImage, `.deb` launcher, or Windows `Talon.exe`).
 *
 * - **Linux**: writes `~/.local/share/applications/talon-handler.desktop`
 *   with `NoDisplay=true` (so it never duplicates the menu icon) and sets it
 *   as the default `x-scheme-handler/talon` via `xdg-mime`.
 * - **Windows**: writes `HKCU\Software\Classes\talon` (per-user, no UAC).
 * - **macOS**: handled statically by `CFBundleURLTypes` in `Info.plist`.
 *
 * Dev runs (`./gradlew desktopRun`, running under `java` / `javaw`), profile
 * builds (`TALON_PROFILE`), and AOT training runs skip registration so they
 * never hijack the user's installed handler.
 */
object DesktopSchemeRegistration {
    private const val TAG = "SchemeRegistration"
    internal const val LINUX_DESKTOP_FILE = "talon-handler.desktop"
    internal const val MIME_TYPE = "x-scheme-handler/talon"

    /**
     * Best-effort registration. Intended to run on a background daemon thread
     * so startup latency is unaffected.
     */
    fun registerIfPackaged() {
        if (AppDirs.profile != null) return
        if (System.getenv("TALON_EXIT_AFTER_FIRST_FRAME_MS") != null) return
        val osName = System.getProperty("os.name", "")
        val execPath = resolveExecutablePath(
            appImageEnv = System.getenv("APPIMAGE"),
            currentCommand = ProcessHandle.current().info().command().orElse(null),
            osName = osName,
        ) ?: return

        val lower = osName.lowercase()
        when {
            "linux" in lower -> registerLinux(execPath)
            "windows" in lower -> registerWindows(execPath)
        }
    }

    /**
     * Returns the path to register for `talon://`, or null if this process is
     * not a packaged desktop binary (e.g. dev JVM run or macOS).
     */
    internal fun resolveExecutablePath(
        appImageEnv: String?,
        currentCommand: String?,
        osName: String,
    ): String? {
        val lower = osName.lowercase()
        return when {
            "linux" in lower -> {
                val appImage = appImageEnv?.trim().orEmpty()
                if (appImage.isNotEmpty()) return appImage
                val cmd = currentCommand?.trim().orEmpty()
                if (cmd.isEmpty()) return null
                val name = File(cmd).name.lowercase()
                if (name == "java" || name.startsWith("java.")) null else cmd
            }
            "windows" in lower -> {
                val cmd = currentCommand?.trim().orEmpty()
                if (cmd.isEmpty()) return null
                val name = cmd.substringAfterLast('\\').substringAfterLast('/').lowercase()
                if (name == "java.exe" || name == "javaw.exe" || name == "java") null else cmd
            }
            else -> null
        }
    }

    /** Builds the XDG `.desktop` entry for `x-scheme-handler/talon`. */
    internal fun desktopEntryContent(execPath: String): String {
        val escaped = escapeDesktopExecArg(execPath)
        // Skip AppImageLauncher's interactive "Integrate?" prompt when xdg-open
        // launches an AppImage to forward a talon:// click.
        val execLine = if (execPath.endsWith(".appimage", ignoreCase = true)) {
            "Exec=env APPIMAGELAUNCHER_DISABLE=1 \"$escaped\" %u"
        } else {
            "Exec=\"$escaped\" %u"
        }
        return buildString {
            appendLine("[Desktop Entry]")
            appendLine("Type=Application")
            appendLine("Name=Groundwire")
            appendLine(execLine)
            appendLine("Terminal=false")
            appendLine("NoDisplay=true")
            appendLine("MimeType=$MIME_TYPE;")
        }
    }

    internal fun escapeDesktopExecArg(arg: String): String = buildString(arg.length + 8) {
        for (ch in arg) {
            when (ch) {
                '\\', '"', '$', '`' -> {
                    append('\\')
                    append(ch)
                }
                '%' -> append("%%")
                else -> append(ch)
            }
        }
    }

    /** Builds the Windows registry `shell\open\command` value. */
    internal fun windowsCommandValue(exePath: String): String =
        "\"${exePath.replace("\"", "\\\"")}\" \"%1\""

    internal fun registerLinux(
        execPath: String,
        appsDir: File = linuxApplicationsDir(),
        queryDefault: () -> String? = ::queryLinuxDefaultHandler,
        runCommand: (List<String>) -> Boolean = ::execQuietly,
    ): Boolean = runCatching {
        if (!appsDir.exists() && !appsDir.mkdirs()) return false
        val file = File(appsDir, LINUX_DESKTOP_FILE)
        val desired = desktopEntryContent(execPath)
        val existing = if (file.isFile) runCatching { file.readText(StandardCharsets.UTF_8) }.getOrNull() else null
        val wrote = existing != desired
        if (wrote) {
            file.writeText(desired, StandardCharsets.UTF_8)
        }
        if (wrote || queryDefault()?.trim() != LINUX_DESKTOP_FILE) {
            runCommand(listOf("xdg-mime", "default", LINUX_DESKTOP_FILE, MIME_TYPE))
            runCommand(listOf("update-desktop-database", appsDir.absolutePath))
        }
        true
    }.onFailure {
        Log.w(TAG, "could not register Linux talon:// handler: ${it.message}")
    }.getOrElse { false }

    private fun registerWindows(
        exePath: String,
        runCommand: (List<String>) -> Boolean = ::execQuietly,
    ): Boolean = runCatching {
        val root = "HKCU\\Software\\Classes\\talon"
        val cmdKey = "$root\\shell\\open\\command"
        val cmdVal = windowsCommandValue(exePath)
        runCommand(listOf("reg", "add", root, "/ve", "/t", "REG_SZ", "/d", "URL:Groundwire Protocol", "/f")) &&
            runCommand(listOf("reg", "add", root, "/v", "URL Protocol", "/t", "REG_SZ", "/d", "", "/f")) &&
            runCommand(listOf("reg", "add", cmdKey, "/ve", "/t", "REG_SZ", "/d", cmdVal, "/f"))
    }.onFailure {
        Log.w(TAG, "could not register Windows talon:// handler: ${it.message}")
    }.getOrElse { false }

    private fun linuxApplicationsDir(): File {
        val xdgData = System.getenv("XDG_DATA_HOME")?.takeIf { it.isNotBlank() }
        val base = if (xdgData != null) File(xdgData) else File(System.getProperty("user.home"), ".local/share")
        return File(base, "applications")
    }

    private fun queryLinuxDefaultHandler(): String? = runCatching {
        val proc = ProcessBuilder("xdg-mime", "query", "default", MIME_TYPE)
            .redirectErrorStream(true)
            .start()
        val out = proc.inputStream.bufferedReader(StandardCharsets.UTF_8).readText().trim()
        proc.waitFor()
        out.takeIf { it.isNotEmpty() }
    }.getOrNull()

    private fun execQuietly(cmd: List<String>): Boolean = runCatching {
        val proc = ProcessBuilder(cmd)
            .redirectError(ProcessBuilder.Redirect.DISCARD)
            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
            .start()
        proc.waitFor() == 0
    }.getOrElse { false }
}
