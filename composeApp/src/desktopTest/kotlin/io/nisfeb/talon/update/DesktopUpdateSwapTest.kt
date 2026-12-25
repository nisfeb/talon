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

    private fun installer(current: File, quit: () -> Unit, restart: (File) -> Unit) = DesktopUpdateInstaller(
        http = io.ktor.client.HttpClient(io.ktor.client.engine.mock.MockEngine { error("no network") }),
        updatesDir = other, quit = quit, appImagePath = current.path, osName = "Linux", appPath = null, restart = restart,
    )

    // The copy ran where the tap did, and the window froze until it was done.
    @Test
    fun `an update is put in away from the thread that asked, once`() {
        val current = File(dir, "Talon.AppImage").apply { writeText("old") }
        val fresh = File(other, "fresh.AppImage").apply { writeText("new") }
        val go = java.util.concurrent.CountDownLatch(1)
        val done = java.util.concurrent.CountDownLatch(1)
        val restarts = java.util.concurrent.atomic.AtomicInteger()
        val it = installer(current, quit = done::countDown) { restarts.incrementAndGet(); go.await(5, java.util.concurrent.TimeUnit.SECONDS) }
        it.install(fresh.path)
        it.install(fresh.path)
        assertEquals(1L, done.count, "still at it, and the asker is free")
        go.countDown()
        assertTrue(done.await(5, java.util.concurrent.TimeUnit.SECONDS))
        assertEquals(1, restarts.get(), "a second tap while it runs is nothing")
        assertEquals("new", current.readText())
    }

    // Said to have failed, it showed a folder the download was gone from.
    @Test
    fun `an update that went in is done though the restart will not start`() {
        val current = File(dir, "Talon.AppImage").apply { writeText("old") }
        val fresh = File(other, "fresh.AppImage").apply { writeText("new") }
        val done = java.util.concurrent.CountDownLatch(1)
        installer(current, quit = done::countDown) { throw java.io.IOException("no sh") }.install(fresh.path)
        assertTrue(done.await(5, java.util.concurrent.TimeUnit.SECONDS))
        assertEquals("new", current.readText())
    }
}
