package io.nisfeb.talon.urbit

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update

/**
 * External `talon://` links handed to the process from the OS (desktop CLI
 * args, single-instance IPC handoff, or macOS AppleEvent `OpenURIHandler`).
 *
 * Backed by a [StateFlow] queue rather than a replay-0 `SharedFlow` so links
 * that arrive before Compose mounts [io.nisfeb.talon.compose.App] — or while
 * the user is still on the login screen — wait until a signed-in ship host
 * drains them via [takeAll].
 */
object OpenTalonLinkRequests {
    private const val MAX_QUEUED = 32

    private val _pending = MutableStateFlow<List<String>>(emptyList())
    val pending: StateFlow<List<String>> = _pending.asStateFlow()

    /**
     * Queue a `talon://` URI if [TalonLink.parse] recognises it. Returns true
     * when queued, false when ignored as not a valid Talon link.
     */
    fun enqueue(uri: String): Boolean {
        val trimmed = uri.trim()
        if (TalonLink.parse(trimmed) == null) return false
        _pending.update { current ->
            (current + trimmed).takeLast(MAX_QUEUED)
        }
        return true
    }

    /** Extract and queue every valid `talon://` URI from a CLI argument list. */
    fun enqueueArgs(args: Iterable<String>): List<String> =
        extractTalonUris(args).onEach { enqueue(it) }

    /** Atomically take and clear all queued links. */
    fun takeAll(): List<String> = _pending.getAndUpdate { emptyList() }

    /** Discard any queued links (for test isolation). */
    fun clear() {
        _pending.value = emptyList()
    }

    /** Filter raw CLI arguments down to valid `talon://` URIs. */
    fun extractTalonUris(args: Iterable<String>): List<String> =
        args.mapNotNull { raw ->
            val trimmed = raw.trim()
            trimmed.takeIf { TalonLink.parse(it) != null }
        }
}
