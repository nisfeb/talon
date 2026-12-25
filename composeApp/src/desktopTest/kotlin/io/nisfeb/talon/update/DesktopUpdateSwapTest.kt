package io.nisfeb.talon.update

import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The AppImage's update put in its place. The download is under home and
 * the AppImage may be on another disk, where an atomic move fails: the
 * update downloaded and never went in.
 */
class DesktopUpdateSwapTest {
    private val dir = createTempDirectory(prefix = "talon-swap-").toFile()
    // Another filesystem, where the machine has one: /dev/shm is memory.
    private val other = File("/dev/shm").takeIf { it.canWrite() }
        ?.let { kotlin.io.path.createTempDirectory(it.toPath(), "talon-swap-").toFile() } ?: File(dir, "other").apply { mkdirs() }

    @AfterTest
    fun clean() { dir.deleteRecursively(); other.deleteRecursively() }

    @Test
    fun `an update downloaded to another disk goes in, still runnable`() {
        val fresh = File(other, "fresh.AppImage").apply { writeText("new"); setExecutable(true, false) }
        val current = File(dir, "Talon.AppImage").apply { writeText("old") }
        DesktopUpdateInstaller.swapIn(fresh, current)
        assertEquals("new", current.readText())
        assertTrue(current.canExecute())
        assertFalse(fresh.exists(), "the download is not left behind")
        assertEquals(listOf("Talon.AppImage"), dir.list()!!.filter { it.startsWith("Talon") })
    }

    @Test
    fun `an update that cannot be read leaves the old one as it was`() {
        val current = File(dir, "Talon.AppImage").apply { writeText("old") }
        assertTrue(runCatching { DesktopUpdateInstaller.swapIn(File(other, "gone"), current) }.isFailure)
        assertEquals("old", current.readText())
        assertEquals(listOf("Talon.AppImage"), dir.list()!!.filter { it.startsWith("Talon") })
    }
}
