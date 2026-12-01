package io.nisfeb.talon.compose

import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DesktopSchemeRegistrationTest {

    @Test
    fun `resolveExecutablePath selects packaged binaries and skips dev JVMs`() {
        assertEquals(
            "/home/user/Applications/Talon.AppImage",
            DesktopSchemeRegistration.resolveExecutablePath(
                appImageEnv = "/home/user/Applications/Talon.AppImage",
                currentCommand = "/tmp/.mount_Talon/bin/Talon",
                osName = "Linux",
            ),
        )
        assertEquals(
            "/opt/talon/bin/Talon",
            DesktopSchemeRegistration.resolveExecutablePath(
                appImageEnv = null,
                currentCommand = "/opt/talon/bin/Talon",
                osName = "Linux",
            ),
        )
        assertNull(
            DesktopSchemeRegistration.resolveExecutablePath(
                appImageEnv = null,
                currentCommand = "/usr/lib/jvm/temurin-25/bin/java",
                osName = "Linux",
            ),
        )
        assertEquals(
            "C:\\Program Files\\Talon\\Talon.exe",
            DesktopSchemeRegistration.resolveExecutablePath(
                appImageEnv = null,
                currentCommand = "C:\\Program Files\\Talon\\Talon.exe",
                osName = "Windows 11",
            ),
        )
        assertNull(
            DesktopSchemeRegistration.resolveExecutablePath(
                appImageEnv = null,
                currentCommand = "C:\\Program Files\\Java\\jdk-25\\bin\\javaw.exe",
                osName = "Windows 11",
            ),
        )
        assertNull(
            DesktopSchemeRegistration.resolveExecutablePath(
                appImageEnv = null,
                currentCommand = "/Applications/Talon.app/Contents/MacOS/Talon",
                osName = "Mac OS X",
            ),
        )
    }

    @Test
    fun `desktop entry escapes special characters and hides from app menus`() {
        val entry = DesktopSchemeRegistration.desktopEntryContent("/home/user/My Apps/Talon\$100%.AppImage")
        assertTrue("Exec=env APPIMAGELAUNCHER_DISABLE=1 \"/home/user/My Apps/Talon\\\$100%%.AppImage\" %u" in entry, entry)
        assertTrue("NoDisplay=true" in entry, entry)
        assertTrue("MimeType=x-scheme-handler/talon;" in entry, entry)

        val debEntry = DesktopSchemeRegistration.desktopEntryContent("/opt/talon/bin/Talon")
        assertTrue("Exec=\"/opt/talon/bin/Talon\" %u" in debEntry, debEntry)
    }

    @Test
    fun `registerLinux writes desktop file once and is idempotent when already default`() {
        val dir = createTempDirectory("talon-apps-").toFile()
        try {
            val commands = mutableListOf<List<String>>()
            var currentDefault: String? = null
            val ok1 = DesktopSchemeRegistration.registerLinux(
                execPath = "/home/user/Applications/Talon.AppImage",
                appsDir = dir,
                queryDefault = { currentDefault },
                runCommand = { cmd ->
                    commands += cmd
                    if (cmd.firstOrNull() == "xdg-mime") currentDefault = DesktopSchemeRegistration.LINUX_DESKTOP_FILE
                    true
                },
            )
            assertTrue(ok1)
            val written = File(dir, DesktopSchemeRegistration.LINUX_DESKTOP_FILE)
            assertTrue(written.isFile)
            assertEquals(
                listOf(
                    listOf("xdg-mime", "default", "talon-handler.desktop", "x-scheme-handler/talon"),
                    listOf("update-desktop-database", dir.absolutePath),
                ),
                commands,
            )

            // Second launch with same path and default set does not shell out again.
            commands.clear()
            val ok2 = DesktopSchemeRegistration.registerLinux(
                execPath = "/home/user/Applications/Talon.AppImage",
                appsDir = dir,
                queryDefault = { currentDefault },
                runCommand = { cmd -> commands += cmd; true },
            )
            assertTrue(ok2)
            assertEquals(emptyList(), commands)
        } finally {
            dir.deleteRecursively()
        }
    }
}
