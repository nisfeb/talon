package io.nisfeb.talon.ui

import androidx.compose.foundation.ContextMenuState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.LocalTextContextMenu
import androidx.compose.foundation.text.TextContextMenu
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.NativeClipboard
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import io.nisfeb.talon.urbit.StoryPart
import java.awt.datatransfer.Clipboard
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import java.awt.event.MouseEvent
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(
    ExperimentalTestApi::class,
    ExperimentalFoundationApi::class,
    androidx.compose.ui.ExperimentalComposeUiApi::class,
)
class LinuxPrimarySelectionTest {

    // -------------------------------------------------------------------------
    // 1. Platform gating & Main.kt wiring
    // -------------------------------------------------------------------------

    @Test
    fun `isLinuxDesktop is true only on Linux`() {
        assertTrue(isLinuxDesktop("Linux"))
        assertTrue(isLinuxDesktop("linux"))
        assertTrue(isLinuxDesktop("GNU/Linux"))
        assertFalse(isLinuxDesktop("Mac OS X"))
        assertFalse(isLinuxDesktop("Windows 11"))
        assertFalse(isLinuxDesktop(""))
    }

    @Test
    fun `Main wires rememberLinuxPrimarySelectionLocal inside CompositionLocalProvider`() {
        val mainKt = listOf(
            File("src/desktopMain/kotlin/io/nisfeb/talon/compose/Main.kt"),
            File("composeApp/src/desktopMain/kotlin/io/nisfeb/talon/compose/Main.kt"),
        ).first { it.exists() }.readText()
        assertTrue(
            "io.nisfeb.talon.ui.rememberLinuxPrimarySelectionLocal(window)" in mainKt,
            "Main.kt must provide rememberLinuxPrimarySelectionLocal(window)",
        )
    }

    @Test
    fun `updatePrimaryButtonState tracks BUTTON1 press, release, and window focus loss only for own window`() {
        val updates = mutableListOf<Boolean>()
        val source = javax.swing.JPanel()
        val own: (java.awt.Component?) -> Boolean = { it === source }
        val other: (java.awt.Component?) -> Boolean = { false }

        // Primary press & release on own window.
        updatePrimaryButtonState(
            MouseEvent(source, MouseEvent.MOUSE_PRESSED, 0L, 0, 10, 10, 1, false, MouseEvent.BUTTON1),
            own,
            updates::add,
        )
        updatePrimaryButtonState(
            MouseEvent(source, MouseEvent.MOUSE_RELEASED, 0L, 0, 20, 10, 1, false, MouseEvent.BUTTON1),
            own,
            updates::add,
        )
        // Middle / right click ignored.
        updatePrimaryButtonState(
            MouseEvent(source, MouseEvent.MOUSE_PRESSED, 0L, 0, 10, 10, 1, false, MouseEvent.BUTTON2),
            own,
            updates::add,
        )
        updatePrimaryButtonState(
            MouseEvent(source, MouseEvent.MOUSE_PRESSED, 0L, 0, 10, 10, 1, false, MouseEvent.BUTTON3),
            own,
            updates::add,
        )
        // Unrelated window ignored.
        updatePrimaryButtonState(
            MouseEvent(source, MouseEvent.MOUSE_PRESSED, 0L, 0, 10, 10, 1, false, MouseEvent.BUTTON1),
            other,
            updates::add,
        )
        assertEquals(listOf(true, false), updates)
    }

    // -------------------------------------------------------------------------
    // 2. Native PRIMARY writer & CLIPBOARD isolation
    // -------------------------------------------------------------------------

    @Test
    fun `write publishes to PRIMARY without modifying CLIPBOARD and ignores empty`() {
        val primary = Clipboard("test-primary")
        val standardClipboard = Clipboard("test-clipboard")
        standardClipboard.setContents(StringSelection("ctrl-c-value"), null)

        val sel = LinuxPrimarySelection(
            systemSelection = { primary },
            writer = { it.run() },
        )

        sel.write("highlighted phrase")
        assertEquals(
            "highlighted phrase",
            primary.getContents(null).getTransferData(DataFlavor.stringFlavor),
        )
        assertEquals(
            "ctrl-c-value",
            standardClipboard.getContents(null).getTransferData(DataFlavor.stringFlavor),
        )

        // Empty write must NOT clear PRIMARY.
        sel.write("")
        assertEquals(
            "highlighted phrase",
            primary.getContents(null).getTransferData(DataFlavor.stringFlavor),
        )
    }

    @Test
    fun `rapid writes never block caller and coalesce to the latest text`() {
        val firstStarted = CountDownLatch(1)
        val releaseFirst = CountDownLatch(1)
        val writes = CopyOnWriteArrayList<String>()
        val board = object : Clipboard("slow-primary") {
            override fun setContents(
                contents: java.awt.datatransfer.Transferable,
                owner: java.awt.datatransfer.ClipboardOwner?,
            ) {
                val text = contents.getTransferData(DataFlavor.stringFlavor) as String
                writes.add(text)
                if (writes.size == 1) {
                    firstStarted.countDown()
                    releaseFirst.await(10, TimeUnit.SECONDS)
                }
                super.setContents(contents, owner)
            }
        }
        val sel = LinuxPrimarySelection(systemSelection = { board })
        try {
            val started = System.nanoTime()
            sel.write("first")
            assertTrue(firstStarted.await(5, TimeUnit.SECONDS))
            for (i in 1..200) {
                sel.write("drag-$i")
            }
            val elapsedMs = (System.nanoTime() - started) / 1_000_000
            assertTrue(elapsedMs < 1_000, "200 rapid writes blocked caller for $elapsedMs ms")

            releaseFirst.countDown()
            val deadline = System.currentTimeMillis() + 5_000
            while (writes.lastOrNull() != "drag-200" && System.currentTimeMillis() < deadline) {
                Thread.sleep(10)
            }
            assertEquals("drag-200", writes.lastOrNull())
            assertTrue(writes.size <= 3, "expected writes to coalesce, saw ${writes.size}: $writes")
        } finally {
            sel.close()
        }
    }

    @Test
    fun `fallback uses wl-copy on Wayland, xclip on X11, and skips when headless`() {
        val waylandCommands = mutableListOf<List<String>>()
        val waylandStdin = ByteArrayOutputStream()
        val waylandSel = LinuxPrimarySelection(
            systemSelection = { null },
            waylandDisplay = { "wayland-0" },
            x11Display = { null },
            startProcess = { cmd ->
                waylandCommands.add(cmd)
                FakeProcess(stdin = waylandStdin)
            },
            writer = { it.run() },
        )
        waylandSel.write("hello wayland")
        assertEquals(listOf(listOf("wl-copy", "--primary")), waylandCommands)
        assertEquals("hello wayland", waylandStdin.toString(StandardCharsets.UTF_8))

        val x11Commands = mutableListOf<List<String>>()
        val x11Stdin = ByteArrayOutputStream()
        val x11Sel = LinuxPrimarySelection(
            systemSelection = { null },
            waylandDisplay = { null },
            x11Display = { ":0" },
            startProcess = { cmd ->
                x11Commands.add(cmd)
                FakeProcess(stdin = x11Stdin)
            },
            writer = { it.run() },
        )
        x11Sel.write("hello x11")
        assertEquals(listOf(listOf("xclip", "-selection", "primary")), x11Commands)
        assertEquals("hello x11", x11Stdin.toString(StandardCharsets.UTF_8))

        val headlessSel = LinuxPrimarySelection(
            systemSelection = { null },
            waylandDisplay = { null },
            x11Display = { null },
            startProcess = { error("must not spawn without display") },
            writer = { it.run() },
        )
        headlessSel.write("ignored")

        // Non-zero exit from fallback command never crashes.
        val failingSel = LinuxPrimarySelection(
            systemSelection = { null },
            waylandDisplay = { "wayland-0" },
            x11Display = { null },
            startProcess = { FakeProcess(ByteArrayOutputStream(), code = 1) },
            writer = { it.run() },
        )
        failingSel.write("safe")
    }

    @Test
    fun `hung fallback write command times out, destroys process, and allows subsequent writes`() {
        val destroyedWrites = AtomicInteger()
        val callCount = AtomicInteger()
        val recoveredStdin = ByteArrayOutputStream()

        val sel = LinuxPrimarySelection(
            systemSelection = { null },
            waylandDisplay = { "wayland-0" },
            x11Display = { null },
            startProcess = {
                if (callCount.getAndIncrement() == 0) {
                    HangingProcess(onDestroy = { destroyedWrites.incrementAndGet() })
                } else {
                    FakeProcess(recoveredStdin)
                }
            },
            writer = { it.run() },
            fallbackTimeoutMs = 80L,
        )

        val writeStart = System.nanoTime()
        sel.write("stuck")
        val writeMs = (System.nanoTime() - writeStart) / 1_000_000
        assertTrue(writeMs < 1_000, "hung fallback write blocked for $writeMs ms")
        assertTrue(destroyedWrites.get() >= 1, "expected hung write process to be destroyed")

        sel.write("recovered")
        assertEquals("recovered", recoveredStdin.toString(StandardCharsets.UTF_8))
    }

    @Test
    fun `close shuts down internal worker and ignores further writes safely`() {
        val primary = Clipboard("test-primary")
        primary.setContents(StringSelection("initial"), null)
        val sel = LinuxPrimarySelection(systemSelection = { primary })
        sel.close()
        // Idempotent close and post-close calls must not throw RejectedExecutionException.
        sel.close()
        sel.write("after-close")
        assertEquals(
            "initial",
            primary.getContents(null).getTransferData(DataFlavor.stringFlavor),
        )
    }

    // -------------------------------------------------------------------------
    // 3. Compose UI: SelectionContainer / StoryRenderer / TextFields
    // -------------------------------------------------------------------------

    @Test
    fun `selectedText is never read on UI thread while dragging, publishes once on release, and unrelated clicks never steal PRIMARY`() =
        runComposeUiTest {
            val pointerDown = mutableStateOf(false)
            val published = mutableListOf<String>()
            val selectedTextReads = AtomicInteger()
            var selection by mutableStateOf("")
            val fakeManager = object : TextContextMenu.TextManager {
                override val selectedText: AnnotatedString
                    get() {
                        selectedTextReads.incrementAndGet()
                        return AnnotatedString(selection)
                    }
                override val cut: TextContextMenu.Action? = null
                override val copy: TextContextMenu.Action = TextContextMenu.Action(enabled = true) {}
                override val paste: TextContextMenu.Action? = null
                override val selectAll: TextContextMenu.Action? = null
                override fun selectWordAtPositionIfNotAlreadySelected(offset: Offset) {}
            }
            val menu = PrimarySelectionTextContextMenu(
                primaryButtonDown = pointerDown,
                onPublish = { published.add(it) },
                debounceMs = 100L,
            )

            setContent {
                val state = remember { ContextMenuState() }
                menu.Area(textManager = fakeManager, state = state) {
                    Text("dummy")
                }
            }
            waitForIdle()
            val readsAfterMount = selectedTextReads.get()

            // Press mouse and drag through 50 selection deltas: selectedText must NOT be read!
            pointerDown.value = true
            waitForIdle()
            for (i in 1..50) {
                selection = "x".repeat(i)
                waitForIdle()
            }
            assertEquals(
                readsAfterMount,
                selectedTextReads.get(),
                "must not read selectedText on UI thread while dragging",
            )
            assertTrue(published.isEmpty(), "must not publish while dragging, got $published")

            // Release mouse -> single read & immediate single publish.
            pointerDown.value = false
            waitForIdle()
            assertEquals(listOf("x".repeat(50)), published)

            // Unrelated click while the same selection remains highlighted (e.g. after
            // another app took PRIMARY) must NOT re-publish or steal PRIMARY back.
            pointerDown.value = true
            waitForIdle()
            pointerDown.value = false
            waitForIdle()
            mainClock.advanceTimeBy(200)
            waitForIdle()
            assertEquals(1, published.size, "unrelated click must not steal PRIMARY back, got $published")

            // Keyboard edit right after unrelated click still debounces properly (not immediate).
            selection = "x".repeat(51)
            mainClock.advanceTimeBy(30)
            waitForIdle()
            assertEquals(1, published.size, "keyboard change after unrelated click must debounce")
            mainClock.advanceTimeBy(120)
            waitForIdle()
            assertEquals(listOf("x".repeat(50), "x".repeat(51)), published)
        }

    @Test
    fun `dragging text in SelectionContainer publishes once on pointer-up with AWT event order and never touches CLIPBOARD`() =
        runComposeUiTest {
            val pointerDown = mutableStateOf(false)
            val published = mutableListOf<String>()
            val fakeClipboard = FakeComposeClipboard("existing-clipboard")
            val menu = PrimarySelectionTextContextMenu(
                primaryButtonDown = pointerDown,
                onPublish = { published.add(it) },
                debounceMs = 100L,
            )

            setContent {
                CompositionLocalProvider(
                    LocalClipboard provides fakeClipboard,
                    LocalTextContextMenu provides menu,
                ) {
                    Column(Modifier.padding(16.dp)) {
                        SelectionContainer(Modifier.testTag("sel")) {
                            Text("The quick brown fox jumps over the lazy dog")
                        }
                        Button(onClick = {}, Modifier.testTag("other-btn")) {
                            Text("Other button")
                        }
                    }
                }
            }

            // Simulate left-button mouse drag across the text (AWT listener sets button down before Compose).
            pointerDown.value = true
            onNodeWithTag("sel").performMouseInput {
                moveTo(Offset(2f, centerY))
                press()
                moveTo(Offset(width * 0.25f, centerY))
                moveTo(Offset(width * 0.50f, centerY))
                moveTo(Offset(width * 0.85f, centerY))
            }
            mainClock.advanceTimeBy(300)
            waitForIdle()

            // Zero writes while mouse button is still held down (even after 300ms).
            assertTrue(published.isEmpty(), "must not spam PRIMARY while dragging, got $published")

            // Match real AWT order: AWT listener clears pointerDown BEFORE Compose handles release.
            pointerDown.value = false
            onNodeWithTag("sel").performMouseInput { release() }
            waitForIdle()

            assertEquals(1, published.size, "expected exactly 1 publish on mouse-up, got $published")
            assertTrue(published.single().isNotEmpty(), "published text must be non-empty")
            assertEquals("existing-clipboard", fakeClipboard.text, "CLIPBOARD must remain untouched")

            // Clicking elsewhere clears selection -> must NOT clear or overwrite PRIMARY.
            pointerDown.value = true
            onNodeWithTag("other-btn").performClick()
            pointerDown.value = false
            mainClock.advanceTimeBy(200)
            waitForIdle()
            assertEquals(1, published.size, "clearing selection must not overwrite PRIMARY")

            // Re-selecting text after clearing MUST re-publish to PRIMARY.
            pointerDown.value = true
            onNodeWithTag("sel").performMouseInput {
                moveTo(Offset(2f, centerY))
                press()
                moveTo(Offset(width * 0.85f, centerY))
            }
            pointerDown.value = false
            onNodeWithTag("sel").performMouseInput { release() }
            waitForIdle()
            assertEquals(2, published.size, "re-selecting after clearing should publish again, got $published")
            assertEquals(published[0], published[1])
        }

    @Test
    fun `focus loss mid-drag releases button state cleanly and does not wedge subsequent drags`() =
        runComposeUiTest {
            val pointerDown = mutableStateOf(false)
            val published = mutableListOf<String>()
            val menu = PrimarySelectionTextContextMenu(
                primaryButtonDown = pointerDown,
                onPublish = { published.add(it) },
                debounceMs = 100L,
            )

            setContent {
                CompositionLocalProvider(LocalTextContextMenu provides menu) {
                    Column(Modifier.padding(16.dp)) {
                        SelectionContainer(Modifier.testTag("sel")) {
                            Text("The quick brown fox jumps over the lazy dog")
                        }
                    }
                }
            }

            // Start dragging, then simulate WINDOW_LOST_FOCUS clearing pointerDown mid-drag.
            pointerDown.value = true
            onNodeWithTag("sel").performMouseInput {
                moveTo(Offset(2f, centerY))
                press()
                moveTo(Offset(width * 0.40f, centerY))
            }
            waitForIdle()
            assertTrue(published.isEmpty())

            // Focus lost -> AWT listener clears pointerDown -> partial selection publishes cleanly.
            pointerDown.value = false
            waitForIdle()
            assertEquals(1, published.size)

            // Release and start a fresh drag -> still publishes normally (not wedged).
            onNodeWithTag("sel").performMouseInput { release() }
            waitForIdle()

            pointerDown.value = true
            onNodeWithTag("sel").performMouseInput {
                moveTo(Offset(2f, centerY))
                press()
                moveTo(Offset(width * 0.85f, centerY))
            }
            pointerDown.value = false
            onNodeWithTag("sel").performMouseInput { release() }
            waitForIdle()
            assertEquals(2, published.size)
            assertTrue(published[1].length > published[0].length)
        }

    @Test
    fun `selecting text in StoryRenderer chat message publishes to PRIMARY`() = runComposeUiTest {
        val pointerDown = mutableStateOf(false)
        val published = mutableListOf<String>()
        val menu = PrimarySelectionTextContextMenu(
            primaryButtonDown = pointerDown,
            onPublish = { published.add(it) },
            debounceMs = 100L,
        )

        setContent {
            CompositionLocalProvider(LocalTextContextMenu provides menu) {
                Column(Modifier.padding(16.dp).testTag("story-wrap")) {
                    StoryRenderer(
                        parts = listOf(StoryPart.Text(AnnotatedString("Hello from a chat message bubble"))),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        pointerDown.value = true
        onNodeWithText("Hello from a chat message bubble").performMouseInput {
            moveTo(Offset(2f, centerY))
            press()
            moveTo(Offset(width * 0.9f, centerY))
        }
        pointerDown.value = false
        onNodeWithText("Hello from a chat message bubble").performMouseInput { release() }
        waitForIdle()

        assertEquals(1, published.size, "expected StoryRenderer selection publish, got $published")
        assertTrue(published.single().contains("Hello"), "got: ${published.single()}")
    }

    @Test
    fun `keyboard Shift+Arrow selection in OutlinedTextField debounces and publishes to PRIMARY`() =
        runComposeUiTest {
            val pointerDown = mutableStateOf(false)
            val published = mutableListOf<String>()
            val fakeClipboard = FakeComposeClipboard("keep-me")
            val menu = PrimarySelectionTextContextMenu(
                primaryButtonDown = pointerDown,
                onPublish = { published.add(it) },
                debounceMs = 100L,
            )
            var value by mutableStateOf(TextFieldValue("alpha beta gamma", TextRange(0)))

            setContent {
                CompositionLocalProvider(
                    LocalClipboard provides fakeClipboard,
                    LocalTextContextMenu provides menu,
                ) {
                    OutlinedTextField(
                        value = value,
                        onValueChange = { value = it },
                        modifier = Modifier.testTag("input"),
                    )
                }
            }

            // Focus field at start (0), then Shift+Right 5 times to select "alpha".
            onNodeWithTag("input").performClick()
            value = value.copy(selection = TextRange(0))
            waitForIdle()

            repeat(5) {
                onNodeWithTag("input").performKeyInput {
                    withKeyDown(Key.ShiftLeft) { pressKey(Key.DirectionRight) }
                }
                mainClock.advanceTimeBy(30)
                waitForIdle()
            }

            // Still within debounce window after the last keystroke -> no writes yet.
            assertTrue(published.isEmpty(), "must debounce rapid keyboard selection, got $published")

            mainClock.advanceTimeBy(120)
            waitForIdle()

            assertEquals(listOf("alpha"), published)
            assertEquals("keep-me", fakeClipboard.text, "CLIPBOARD must remain untouched")
        }

    @Test
    fun `selecting text in a masked password field never publishes to PRIMARY`() = runComposeUiTest {
        val pointerDown = mutableStateOf(false)
        val published = mutableListOf<String>()
        val menu = PrimarySelectionTextContextMenu(
            primaryButtonDown = pointerDown,
            onPublish = { published.add(it) },
            debounceMs = 100L,
        )
        var value by mutableStateOf(TextFieldValue("super-secret", TextRange(0)))

        setContent {
            CompositionLocalProvider(LocalTextContextMenu provides menu) {
                OutlinedTextField(
                    value = value,
                    onValueChange = { value = it },
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.testTag("pw"),
                )
            }
        }

        onNodeWithTag("pw").performClick()
        value = value.copy(selection = TextRange(0, 12))
        mainClock.advanceTimeBy(250)
        waitForIdle()

        assertTrue(published.isEmpty(), "password text must never be published to PRIMARY, got $published")
    }

    // -------------------------------------------------------------------------
    // Test doubles
    // -------------------------------------------------------------------------

    private class FakeComposeClipboard(initial: String) : androidx.compose.ui.platform.Clipboard {
        private val backing = Clipboard("fake-clipboard").apply {
            setContents(StringSelection(initial), null)
        }
        val text: String?
            get() = backing.getContents(null)
                ?.takeIf { it.isDataFlavorSupported(DataFlavor.stringFlavor) }
                ?.getTransferData(DataFlavor.stringFlavor) as? String

        override suspend fun getClipEntry(): ClipEntry? = backing.getContents(null)?.let(::ClipEntry)
        override suspend fun setClipEntry(clipEntry: ClipEntry?) {
            val t = clipEntry?.nativeClipEntry as? java.awt.datatransfer.Transferable ?: return
            backing.setContents(t, null)
        }

        override val nativeClipboard: NativeClipboard get() = backing
    }

    private class FakeProcess(
        private val stdin: ByteArrayOutputStream,
        private val code: Int = 0,
    ) : Process() {
        override fun getOutputStream(): OutputStream = stdin
        override fun getInputStream(): InputStream = ByteArrayInputStream(ByteArray(0))
        override fun getErrorStream(): InputStream = ByteArrayInputStream(ByteArray(0))
        override fun waitFor(): Int = code
        override fun waitFor(timeout: Long, unit: TimeUnit): Boolean = true
        override fun exitValue(): Int = code
        override fun destroy() {}
    }

    private class HangingProcess(
        private val onDestroy: () -> Unit,
    ) : Process() {
        private val release = CountDownLatch(1)
        override fun getOutputStream(): OutputStream = object : OutputStream() {
            override fun write(b: Int) {
                release.await(10, TimeUnit.SECONDS)
            }
        }
        override fun getInputStream(): InputStream = ByteArrayInputStream(ByteArray(0))
        override fun getErrorStream(): InputStream = ByteArrayInputStream(ByteArray(0))
        override fun waitFor(): Int {
            release.await(10, TimeUnit.SECONDS)
            return 137
        }
        override fun waitFor(timeout: Long, unit: TimeUnit): Boolean = release.await(timeout, unit)
        override fun exitValue(): Int = 137
        override fun destroy() {
            onDestroy()
            release.countDown()
        }
        override fun destroyForcibly(): Process {
            destroy()
            return this
        }
    }
}
