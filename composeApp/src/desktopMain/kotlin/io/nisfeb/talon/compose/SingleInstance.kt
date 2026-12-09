package io.nisfeb.talon.compose

import io.nisfeb.talon.util.AppDirs
import io.nisfeb.talon.util.Log
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest
import java.security.SecureRandom
import kotlin.concurrent.thread

/**
 * Process-wide single-instance enforcement and deep-link handoff for desktop.
 *
 * Why we need single-instance: each AppImage launch mounts at its own
 * `/tmp/.mount_Talon-XXXXXX/` and starts a fresh JVM with its own
 * DJL ONNX runtime, its own Room session, and its own SSE channel.
 * Two+ instances racing on the same `~/.djl.ai/` extracted natives
 * have produced silent embedder failures
 * (`Could not initialize class ai.djl.onnxruntime.engine.OrtNDManager`)
 * and a 2-minute reconnect storm where each instance's watchdog
 * keeps the others' SSE channels in churn.
 *
 * Mechanism:
 *  1. An OS-level advisory lock on `<userData>/.instance.lock` via
 *     `FileChannel.tryLock`. The OS releases the lock when the holding
 *     process exits, even on crash or `kill -9`.
 *  2. A loopback TCP listener on an ephemeral port whose port and random
 *     128-bit auth token are written (mode 0600 on POSIX) to
 *     `<userData>/.instance.ipc`.
 *
 * When a second instance sees the lock is already held, it forwards any
 * incoming `talon://` URIs (plus a bring-to-front signal) over loopback to
 * the running instance and exits silently with code 0. Only if forwarding
 * fails (e.g. an older binary without IPC is running) does it fall back to
 * the "already running" dialog.
 */
object SingleInstance {

    private const val TAG = "SingleInstance"
    private const val IPC_FILE = ".instance.ipc"
    private const val MAX_URIS_PER_HANDOFF = 32
    private const val MAX_LINE_CHARS = 4096
    private const val CONNECT_TIMEOUT_MS = 500
    private const val IO_TIMEOUT_MS = 1000

    private var heldLock: FileLock? = null
    private var heldChannel: FileChannel? = null
    @Volatile private var ipcServer: IpcServer? = null

    /**
     * Acquire the lock or hand off [incomingUris] to the running instance
     * and exit the JVM. Call this first thing in `main()` — before any heavy
     * initialization that would race with the other instance.
     */
    fun acquireOrExit(
        incomingUris: List<String> = emptyList(),
        onActivate: (List<String>) -> Unit = {},
    ) {
        val dir = runCatching { AppDirs.userData }.getOrNull() ?: return
        val lockFile = runCatching {
            File(dir, ".instance.lock").also { f ->
                if (!f.exists()) f.createNewFile()
            }
        }.getOrNull() ?: return // user-data dir unwritable; let launch proceed

        val raf = runCatching { RandomAccessFile(lockFile, "rw") }.getOrNull() ?: return
        val channel = raf.channel
        val lock: FileLock? = takeLock { channel.tryLock() }.getOrElse {
            // Don't lock the user out over a lock-system quirk (a
            // filesystem without locks, an I/O error): it used to say
            // "already running" and exit.
            Log.w(TAG, "could not take the instance lock; starting anyway", it)
            runCatching { channel.close() }
            runCatching { raf.close() }
            return
        }
        if (lock == null) {
            // Another instance holds the lock. Forward any deep links (and a
            // focus request) to it; only show the fallback dialog if the
            // running instance didn't acknowledge.
            runCatching { channel.close() }
            runCatching { raf.close() }
            if (!forwardToRunning(dir, incomingUris)) {
                showAlreadyRunningDialog()
            }
            kotlin.system.exitProcess(0)
        }
        // Hold the references so neither the channel nor the lock
        // gets garbage-collected (which would release the lock
        // prematurely). The OS releases on process exit.
        heldLock = lock
        heldChannel = channel
        ipcServer = runCatching { startIpcServer(dir, onActivate) }
            .onFailure { Log.w(TAG, "could not start single-instance IPC listener: ${it.message}") }
            .getOrNull()
    }

    /** Close the loopback IPC listener and remove its descriptor file on clean shutdown. */
    fun stopIpc() {
        val server = ipcServer
        ipcServer = null
        server?.close()
    }

    /**
     * The lock ([tryLock]'s), null when another Talon holds it, or a
     * failure that says nothing about another Talon.
     */
    internal fun takeLock(tryLock: () -> FileLock?): Result<FileLock?> = try {
        Result.success(tryLock())
    } catch (_: OverlappingFileLockException) {
        // This process holds it already.
        Result.success(null)
    } catch (e: Throwable) {
        Result.failure(e)
    }

    internal class IpcServer(
        private val socket: ServerSocket,
        private val ipcFile: File,
    ) : AutoCloseable {
        val port: Int get() = socket.localPort

        override fun close() {
            runCatching { socket.close() }
            runCatching { ipcFile.delete() }
        }
    }

    internal fun startIpcServer(dir: File, onActivate: (List<String>) -> Unit): IpcServer {
        val token = randomToken()
        val server = ServerSocket(0, 16, InetAddress.getLoopbackAddress())
        val ipcFile = File(dir, IPC_FILE)
        writeIpcDescriptor(ipcFile, server.localPort, token)
        val expectedBytes = token.toByteArray(StandardCharsets.UTF_8)
        thread(name = "talon-instance-ipc", isDaemon = true) {
            while (!server.isClosed) {
                val client = try {
                    server.accept()
                } catch (_: Throwable) {
                    break
                }
                handleClient(client, expectedBytes, onActivate)
            }
        }
        return IpcServer(server, ipcFile)
    }

    private fun handleClient(
        client: Socket,
        expectedToken: ByteArray,
        onActivate: (List<String>) -> Unit,
    ) {
        runCatching {
            client.use { sock ->
                sock.soTimeout = IO_TIMEOUT_MS
                val reader = BufferedReader(InputStreamReader(sock.getInputStream(), StandardCharsets.UTF_8))
                val provided = readBoundedLine(reader) ?: return
                if (!MessageDigest.isEqual(provided.toByteArray(StandardCharsets.UTF_8), expectedToken)) {
                    return
                }
                val uris = mutableListOf<String>()
                while (uris.size < MAX_URIS_PER_HANDOFF) {
                    val line = readBoundedLine(reader) ?: break
                    if (line.isEmpty()) break
                    uris += line
                }
                val writer = OutputStreamWriter(sock.getOutputStream(), StandardCharsets.UTF_8)
                writer.write("OK\n")
                writer.flush()
                runCatching { onActivate(uris) }
                    .onFailure { Log.w(TAG, "IPC activation handler failed: ${it.message}") }
            }
        }
    }

    internal fun forwardToRunning(dir: File, uris: List<String>): Boolean {
        val ipcFile = File(dir, IPC_FILE)
        val (port, token) = readIpcDescriptor(ipcFile) ?: return false
        return runCatching {
            Socket().use { sock ->
                sock.connect(InetSocketAddress(InetAddress.getLoopbackAddress(), port), CONNECT_TIMEOUT_MS)
                sock.soTimeout = IO_TIMEOUT_MS
                val writer = OutputStreamWriter(sock.getOutputStream(), StandardCharsets.UTF_8)
                writer.write(token)
                writer.write('\n'.code)
                for (uri in uris.take(MAX_URIS_PER_HANDOFF)) {
                    val clean = uri.replace("\r", "").replace("\n", "").trim()
                    if (clean.isNotEmpty() && clean.length <= MAX_LINE_CHARS) {
                        writer.write(clean)
                        writer.write('\n'.code)
                    }
                }
                writer.write('\n'.code)
                writer.flush()
                val reader = BufferedReader(InputStreamReader(sock.getInputStream(), StandardCharsets.UTF_8))
                reader.readLine() == "OK"
            }
        }.getOrElse { false }
    }

    private fun readBoundedLine(reader: BufferedReader): String? {
        val sb = StringBuilder()
        while (true) {
            val ch = reader.read()
            if (ch == -1) return if (sb.isEmpty()) null else sb.toString()
            if (ch == '\n'.code) return sb.toString()
            if (ch == '\r'.code) continue
            if (sb.length >= MAX_LINE_CHARS) return null
            sb.append(ch.toChar())
        }
    }

    private fun randomToken(): String {
        val bytes = ByteArray(16)
        SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    private fun writeIpcDescriptor(ipcFile: File, port: Int, token: String) {
        val tmp = File(ipcFile.parentFile, "$IPC_FILE.tmp.${ProcessHandle.current().pid()}")
        tmp.writeText("$port\n$token\n", StandardCharsets.UTF_8)
        runCatching {
            Files.setPosixFilePermissions(tmp.toPath(), PosixFilePermissions.fromString("rw-------"))
        }
        try {
            Files.move(tmp.toPath(), ipcFile.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: Throwable) {
            Files.move(tmp.toPath(), ipcFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun readIpcDescriptor(ipcFile: File): Pair<Int, String>? = runCatching {
        if (!ipcFile.isFile) return null
        val lines = ipcFile.readLines(StandardCharsets.UTF_8)
        if (lines.size < 2) return null
        val port = lines[0].trim().toIntOrNull() ?: return null
        val token = lines[1].trim()
        if (port !in 1..65535 || token.isEmpty()) null else port to token
    }.getOrNull()

    private fun showAlreadyRunningDialog() {
        runCatching {
            javax.swing.JOptionPane.showMessageDialog(
                null,
                "Groundwire is already running. Look for the open window or check " +
                    "your taskbar / dock.",
                "Groundwire",
                javax.swing.JOptionPane.INFORMATION_MESSAGE,
            )
        }
    }
}
