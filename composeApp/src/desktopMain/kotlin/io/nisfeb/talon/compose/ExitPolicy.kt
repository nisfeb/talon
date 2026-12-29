package io.nisfeb.talon.compose

import io.ktor.client.HttpClient
import io.nisfeb.talon.call.CallController
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking

/**
 * How Talon leaves, whatever state it is in. A process left behind
 * holds the single-instance lock ([SingleInstance]), and every launch
 * after it says Talon is already running: a user could not start Talon
 * again after pasting an image ran it out of memory.
 */
internal object ExitPolicy {
    /** How long shutting down may take before the process is halted anyway. */
    const val SHUTDOWN_GRACE_MS = 13_000L

    /**
     * Run [shutdown], then exit with [code]. If either hangs (a socket
     * that will not close, a ship that will not stop, a JVM out of
     * memory), halt after [graceMs]: halting skips what is left, and the
     * OS releases the lock.
     */
    fun exitAfterShutdown(
        code: Int = 0,
        graceMs: Long = SHUTDOWN_GRACE_MS,
        exit: (Int) -> Unit = { kotlin.system.exitProcess(it) },
        halt: (Int) -> Unit = { Runtime.getRuntime().halt(it) },
        shutdown: () -> Unit,
    ) {
        daemon("Talon-exit-deadline") {
            Thread.sleep(graceMs)
            halt(code)
        }
        daemon("Talon-shutdown") {
            runCatching(shutdown)
            exit(code)
        }
    }

    /**
     * Hang up a call in progress, then cancel every request on [app]'s
     * engine and refuse new ones. Cancelled first, the hangup was lost
     * and the other person sat on a dead call. The
     * ship session is built on the same engine and holds it open, so
     * closing [app] alone would leave the event stream running.
     */
    fun stopRequests(app: HttpClient) {
        runCatching { runBlocking { CallController.stopAll() } }
        app.engine.cancel()
    }

    /**
     * For what nothing caught. Out of memory leaves nothing in the
     * process to trust, a window closed on it among them, so it halts at
     * once after a line in the log, and the next launch starts clean.
     * Anything else goes to [previous], as before, or to the log: a stack
     * overflow has unwound by the time it is here, and is one thread's bug,
     * not the app's end.
     */
    fun fatalHandler(
        previous: Thread.UncaughtExceptionHandler?,
        log: (String, Throwable) -> Unit,
        halt: (Int) -> Unit = { Runtime.getRuntime().halt(it) },
    ): Thread.UncaughtExceptionHandler = Thread.UncaughtExceptionHandler { thread, e ->
        if (e is OutOfMemoryError) {
            runCatching { log("fatal on ${thread.name}; halting so the next launch can start", e) }
            halt(1)
        } else if (previous != null) {
            previous.uncaughtException(thread, e)
        } else {
            runCatching { log("uncaught on ${thread.name}", e) }
        }
    }

    private fun daemon(name: String, body: () -> Unit) {
        kotlin.concurrent.thread(isDaemon = true, name = name) { runCatching(body) }
    }
}
