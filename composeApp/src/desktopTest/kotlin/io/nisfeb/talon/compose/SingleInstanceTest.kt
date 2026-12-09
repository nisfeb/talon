package io.nisfeb.talon.compose

import java.io.File
import java.io.IOException
import java.io.OutputStreamWriter
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.Socket
import java.nio.channels.OverlappingFileLockException
import java.nio.charset.StandardCharsets
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Lock failure handling and single-instance loopback URI handoff. */
class SingleInstanceTest {
    @Test fun `a lock held elsewhere is another talon`() {
        assertNull(SingleInstance.takeLock { null }.getOrThrow())
        assertNull(SingleInstance.takeLock { throw OverlappingFileLockException() }.getOrThrow())
    }

    @Test fun `a lock call that fails is not another talon`() {
        assertTrue(SingleInstance.takeLock { throw IOException("No locks available") }.isFailure)
    }

    @Test fun `a free lock is taken`() {
        val f = File.createTempFile("talon-lock", ".lock")
        RandomAccessFile(f, "rw").use { raf ->
            val lock = SingleInstance.takeLock { raf.channel.tryLock() }.getOrThrow()
            assertNotNull(lock)
            lock.release()
        }
        f.delete()
    }

    @Test fun `second launch forwards talon URIs over loopback IPC`() {
        val dir = createTempDirectory("talon-ipc-").toFile()
        try {
            val received = AtomicReference<List<String>?>(null)
            val latch = CountDownLatch(1)
            SingleInstance.startIpcServer(dir) { uris ->
                received.set(uris)
                latch.countDown()
            }.use {
                val links = listOf("talon://group/~bus/crew", "talon://chat/chat%2F~bus%2Fgeneral?id=42")
                assertTrue(SingleInstance.forwardToRunning(dir, links))
                assertTrue(latch.await(3, TimeUnit.SECONDS))
                assertEquals(links, received.get())
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun `focus-only handoff without URIs wakes the running instance`() {
        val dir = createTempDirectory("talon-ipc-focus-").toFile()
        try {
            val received = AtomicReference<List<String>?>(null)
            val latch = CountDownLatch(1)
            SingleInstance.startIpcServer(dir) { uris ->
                received.set(uris)
                latch.countDown()
            }.use {
                assertTrue(SingleInstance.forwardToRunning(dir, emptyList()))
                assertTrue(latch.await(3, TimeUnit.SECONDS))
                assertEquals(emptyList(), received.get())
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun `wrong IPC token is rejected without invoking activation`() {
        val dir = createTempDirectory("talon-ipc-bad-").toFile()
        try {
            val invoked = CountDownLatch(1)
            SingleInstance.startIpcServer(dir) { invoked.countDown() }.use { server ->
                Socket(InetAddress.getLoopbackAddress(), server.port).use { sock ->
                    sock.soTimeout = 1000
                    val writer = OutputStreamWriter(sock.getOutputStream(), StandardCharsets.UTF_8)
                    writer.write("wrong-token\ntalon://group/~bus/crew\n\n")
                    writer.flush()
                    assertNull(sock.getInputStream().bufferedReader().readLine())
                }
                assertFalse(invoked.await(200, TimeUnit.MILLISECONDS))
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun `missing or stale IPC descriptor reports false cleanly`() {
        val dir = createTempDirectory("talon-ipc-missing-").toFile()
        try {
            assertFalse(SingleInstance.forwardToRunning(dir, listOf("talon://group/~bus/crew")))
            File(dir, ".instance.ipc").writeText("not-a-port\ntoken\n")
            assertFalse(SingleInstance.forwardToRunning(dir, listOf("talon://group/~bus/crew")))
        } finally {
            dir.deleteRecursively()
        }
    }
}
