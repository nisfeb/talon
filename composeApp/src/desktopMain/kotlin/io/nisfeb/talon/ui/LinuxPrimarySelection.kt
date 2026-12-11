package io.nisfeb.talon.ui

import androidx.compose.foundation.ContextMenuState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.text.LocalTextContextMenu
import androidx.compose.foundation.text.TextContextMenu
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.ProvidedValue
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.awt.ComposeWindow
import io.nisfeb.talon.util.Log
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import java.awt.AWTEvent
import java.awt.Component
import java.awt.Toolkit
import java.awt.Window
import java.awt.datatransfer.Clipboard
import java.awt.datatransfer.StringSelection
import java.awt.event.AWTEventListener
import java.awt.event.MouseEvent
import java.awt.event.WindowEvent
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.swing.SwingUtilities

private const val TAG = "PrimarySelection"

internal const val PRIMARY_SELECTION_DEBOUNCE_MS = 100L
internal const val PRIMARY_FALLBACK_TIMEOUT_MS = 2_000L

/** True on Linux desktop hosts where the X11/Wayland PRIMARY selection exists. */
internal fun isLinuxDesktop(osName: String = System.getProperty("os.name", "")): Boolean =
    "linux" in osName.lowercase()

/**
 * Publishes highlighted text to the Linux `PRIMARY` selection buffer, never
 * touching the standard `CLIPBOARD` (`Ctrl+C`) buffer.
 *
 * Uses AWT's [Toolkit.getSystemSelection] (`XA_PRIMARY` on X11/XWayland, which
 * Wayland compositors such as KWin bridge to `zwp_primary_selection_v1` /
 * `ext-data-control-v1`). When [getSystemSelection] returns `null` on Linux
 * (e.g. a native Wayland toolkit without AWT primary selection wired), falls
 * back to `wl-copy --primary` (or `xclip -selection primary` on X11).
 *
 * Writes coalesce on a single daemon thread so highlighting never blocks the
 * Compose/AWT UI thread.
 */
internal class LinuxPrimarySelection(
    private val systemSelection: () -> Clipboard? = {
        runCatching { Toolkit.getDefaultToolkit().systemSelection }.getOrNull()
    },
    private val waylandDisplay: () -> String? = { System.getenv("WAYLAND_DISPLAY") },
    private val x11Display: () -> String? = { System.getenv("DISPLAY") },
    private val startProcess: (List<String>) -> Process = { cmd ->
        ProcessBuilder(cmd)
            .redirectError(ProcessBuilder.Redirect.DISCARD)
            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
            .start()
    },
    writer: Executor? = null,
    private val fallbackTimeoutMs: Long = PRIMARY_FALLBACK_TIMEOUT_MS,
) {
    private val ownedWriter: ExecutorService? = if (writer == null) {
        Executors.newSingleThreadExecutor { r ->
            Thread(r, "talon-primary-write").apply { isDaemon = true }
        }
    } else null
    private val writerExecutor: Executor = writer ?: ownedWriter!!

    private val pendingWrite = AtomicReference<String?>(null)
    private val drainScheduled = AtomicBoolean(false)
    private val fallbackWarned = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)

    /**
     * Shuts down any internally created worker thread and ignores further
     * writes. Caller-supplied [Executor]s are not shut down.
     */
    fun close() {
        if (!closed.compareAndSet(false, true)) return
        pendingWrite.set(null)
        ownedWriter?.shutdownNow()
    }

    /**
     * Queue [text] to be written to `PRIMARY`. Empty strings are ignored so
     * clearing focus or deselecting never wipes another app's `PRIMARY`.
     * Rapid bursts coalesce to the latest value.
     */
    fun write(text: String) {
        if (text.isEmpty() || closed.get()) return
        pendingWrite.set(text)
        scheduleDrain()
    }

    private fun scheduleDrain() {
        if (closed.get() || !drainScheduled.compareAndSet(false, true)) return
        runCatching {
            writerExecutor.execute {
                try {
                    while (!closed.get()) {
                        val next = pendingWrite.getAndSet(null) ?: break
                        writeNow(next)
                    }
                } finally {
                    drainScheduled.set(false)
                    if (!closed.get() && pendingWrite.get() != null) scheduleDrain()
                }
            }
        }.onFailure {
            drainScheduled.set(false)
        }
    }

    internal fun writeNow(text: String) {
        if (text.isEmpty()) return
        val board = systemSelection()
        if (board != null) {
            runCatching { board.setContents(StringSelection(text), null) }
                .onFailure { Log.w(TAG, "systemSelection.setContents failed: ${it.message}") }
            return
        }
        writeViaFallbackCommand(text)
    }

    private fun writeViaFallbackCommand(text: String) {
        val cmd = when {
            !waylandDisplay().isNullOrBlank() -> listOf("wl-copy", "--primary")
            !x11Display().isNullOrBlank() -> listOf("xclip", "-selection", "primary")
            else -> return
        }
        runCatching {
            val proc = startProcess(cmd)
            val payload = text.toByteArray(StandardCharsets.UTF_8)
            val feed = Thread({
                runCatching { proc.outputStream.use { it.write(payload) } }
            }, "talon-primary-write-feed").apply {
                isDaemon = true
                start()
            }
            val finished = proc.waitFor(fallbackTimeoutMs, TimeUnit.MILLISECONDS)
            if (!finished) {
                proc.destroyForcibly()
                runCatching { proc.outputStream.close() }
                feed.join(200)
                if (feed.isAlive) feed.interrupt()
                if (fallbackWarned.compareAndSet(false, true)) {
                    Log.w(TAG, "${cmd.first()} primary fallback timed out after ${fallbackTimeoutMs}ms")
                }
            } else {
                feed.join(500)
                if (feed.isAlive) feed.interrupt()
            }
        }.onFailure {
            if (fallbackWarned.compareAndSet(false, true)) {
                Log.w(TAG, "${cmd.first()} primary fallback failed: ${it.message}")
            }
        }
    }
}

/**
 * Extracts currently selected plain text from a Compose [TextContextMenu.TextManager],
 * returning `""` when nothing is selected or when copying is disallowed (e.g.
 * masked password fields).
 */
@OptIn(ExperimentalFoundationApi::class)
internal fun readCopyableSelection(textManager: TextContextMenu.TextManager): String {
    if (textManager.copy?.enabled != true) return ""
    return runCatching { textManager.selectedText.text }.getOrDefault("")
}

/**
 * Wraps Compose Desktop's [TextContextMenu] so every `SelectionContainer`,
 * `BasicTextField`, `OutlinedTextField`, and `TextField` publishes non-empty
 * selections to Linux `PRIMARY`:
 *
 * - While the primary mouse button is held down (`primaryButtonDown.value == true`),
 *   `snapshotFlow` returns `null` without reading `selectedText`, so dragging
 *   across long messages or notes does zero text slicing on the UI thread and
 *   publishes once on pointer-up.
 * - For keyboard selection (`Shift+Arrow`, `Ctrl+A`) while the mouse button is
 *   up, debounces by [debounceMs] (~100 ms).
 * - Never writes empty text, and ignores clicks that leave an existing selection
 *   unchanged so Talon does not steal `PRIMARY` back from another app.
 */
@OptIn(ExperimentalFoundationApi::class)
internal class PrimarySelectionTextContextMenu(
    private val primaryButtonDown: State<Boolean>,
    private val onPublish: (String) -> Unit,
    private val debounceMs: Long = PRIMARY_SELECTION_DEBOUNCE_MS,
    private val delegate: TextContextMenu = TextContextMenu.Default,
) : TextContextMenu {

    @Composable
    override fun Area(
        textManager: TextContextMenu.TextManager,
        state: ContextMenuState,
        content: @Composable () -> Unit,
    ) {
        val currentManager by rememberUpdatedState(textManager)
        val currentOnPublish by rememberUpdatedState(onPublish)
        LaunchedEffect(state) {
            var sawInitial = false
            var lastText = ""
            var pendingRelease = false
            snapshotFlow {
                if (primaryButtonDown.value) null else readCopyableSelection(currentManager)
            }.collectLatest { text ->
                if (text == null) {
                    pendingRelease = true
                    return@collectLatest
                }
                val fromMouseRelease = pendingRelease
                pendingRelease = false
                if (!sawInitial) {
                    sawInitial = true
                    lastText = text
                    return@collectLatest
                }
                if (text.isEmpty()) {
                    lastText = ""
                    return@collectLatest
                }
                if (text == lastText) return@collectLatest
                if (!fromMouseRelease && debounceMs > 0L) {
                    delay(debounceMs)
                }
                lastText = text
                currentOnPublish(text)
            }
        }
        delegate.Area(textManager, state, content)
    }
}

/**
 * Installs an AWT event listener scoped to [window] (and any child dialogs
 * owned by it) that tracks primary mouse button press/release into
 * [primaryButtonDown] so [PrimarySelectionTextContextMenu] skips per-pixel
 * selection work while dragging and publishes cleanly on pointer-up.
 *
 * Returns an uninstall callback to be invoked on dispose.
 */
internal fun installPrimaryButtonListener(
    window: Window,
    primaryButtonDown: MutableState<Boolean>,
): () -> Unit {
    val listener = AWTEventListener { event ->
        updatePrimaryButtonState(
            event = event,
            belongsToWindow = { belongsToWindow(it, window) },
            setButtonDown = { down ->
                if (primaryButtonDown.value != down) {
                    primaryButtonDown.value = down
                    Snapshot.sendApplyNotifications()
                }
            },
        )
    }
    val mask = AWTEvent.MOUSE_EVENT_MASK or AWTEvent.WINDOW_FOCUS_EVENT_MASK
    runCatching { Toolkit.getDefaultToolkit().addAWTEventListener(listener, mask) }
    return {
        primaryButtonDown.value = false
        runCatching { Toolkit.getDefaultToolkit().removeAWTEventListener(listener) }
    }
}

internal fun updatePrimaryButtonState(
    event: AWTEvent,
    belongsToWindow: (Component?) -> Boolean,
    setButtonDown: (Boolean) -> Unit,
) {
    when (event) {
        is MouseEvent -> {
            if (event.button != MouseEvent.BUTTON1) return
            if (!belongsToWindow(event.component)) return
            when (event.id) {
                MouseEvent.MOUSE_PRESSED -> setButtonDown(true)
                MouseEvent.MOUSE_RELEASED -> setButtonDown(false)
            }
        }
        is WindowEvent -> {
            if (event.id == WindowEvent.WINDOW_LOST_FOCUS && belongsToWindow(event.window)) {
                setButtonDown(false)
            }
        }
    }
}

/**
 * Returns a [ProvidedValue] for [LocalTextContextMenu] that publishes
 * highlighted text to Linux `PRIMARY` (no-op pass-through on macOS/Windows).
 * Pass directly into the window's existing `CompositionLocalProvider`.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun rememberLinuxPrimarySelectionLocal(
    window: ComposeWindow,
): ProvidedValue<*> {
    val current = LocalTextContextMenu.current
    if (!isLinuxDesktop()) {
        return LocalTextContextMenu provides current
    }
    val primaryButtonDown = remember(window) { mutableStateOf(false) }
    val primarySelection = remember(window) { LinuxPrimarySelection() }
    val contextMenu = remember(primaryButtonDown, primarySelection, current) {
        PrimarySelectionTextContextMenu(
            primaryButtonDown = primaryButtonDown,
            onPublish = primarySelection::write,
            delegate = current,
        )
    }
    DisposableEffect(primarySelection) {
        onDispose { primarySelection.close() }
    }
    DisposableEffect(window, primaryButtonDown) {
        val uninstall = installPrimaryButtonListener(window, primaryButtonDown)
        onDispose { uninstall() }
    }
    return LocalTextContextMenu provides contextMenu
}

private fun belongsToWindow(component: Component?, root: Window): Boolean {
    if (component == null) return false
    var w: Window? = component as? Window ?: SwingUtilities.getWindowAncestor(component)
    while (w != null) {
        if (w === root) return true
        w = w.owner
    }
    return false
}
