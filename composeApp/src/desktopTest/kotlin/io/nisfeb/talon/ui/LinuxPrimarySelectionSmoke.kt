package io.nisfeb.talon.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.dp
import java.awt.Robot
import java.awt.event.InputEvent
import java.nio.charset.StandardCharsets
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.swing.SwingUtilities

/**
 * Live non-headless smoke check for Linux `PRIMARY` selection publishing.
 * Opens a real [ComposeWindow] wired with [rememberLinuxPrimarySelectionLocal],
 * drags across a [SelectionContainer] using [Robot] (without pressing Ctrl+C),
 * and checks external `PRIMARY` (`xsel -op`) and `CLIPBOARD` (`xsel -ob`).
 *
 * Run via:
 *     xvfb-run -a ./gradlew :composeApp:primarySelectionSmoke
 */
fun main() {
    check(isLinuxDesktop()) { "primarySelectionSmoke is Linux-only" }

    // Seed external CLIPBOARD sentinel via xsel.
    ProcessBuilder("xsel", "-ib").start().apply {
        outputStream.use { it.write("UNTOUCHED_CLIPBOARD_SENTINEL".toByteArray(StandardCharsets.UTF_8)) }
        check(waitFor() == 0) { "xsel -ib failed" }
    }
    // Clear external PRIMARY before dragging so we know Talon wrote it.
    ProcessBuilder("xsel", "-cp").start().waitFor(5, TimeUnit.SECONDS)

    val ready = CountDownLatch(1)
    lateinit var win: ComposeWindow
    var selBounds = Rect.Zero

    SwingUtilities.invokeAndWait {
        win = ComposeWindow().apply {
            title = "PrimarySelectionSmoke"
            setSize(700, 220)
            setLocation(50, 50)
            setContent {
                CompositionLocalProvider(rememberLinuxPrimarySelectionLocal(window)) {
                    Column(Modifier.padding(24.dp)) {
                        SelectionContainer(
                            Modifier.onGloballyPositioned { selBounds = it.boundsInWindow() },
                        ) {
                            Text("The quick brown fox jumps over the lazy dog")
                        }
                    }
                    LaunchedEffect(Unit) {
                        withFrameNanos { }
                        withFrameNanos { }
                        ready.countDown()
                    }
                }
            }
            isVisible = true
        }
    }

    try {
        check(ready.await(15, TimeUnit.SECONDS)) { "ComposeWindow did not render in time" }
        Thread.sleep(400)

        val origin = win.contentPane.locationOnScreen
        val tx = win.graphicsConfiguration?.defaultTransform
        val sx = tx?.scaleX ?: 1.0
        val sy = tx?.scaleY ?: 1.0
        fun screenPt(xPx: Float, yPx: Float): Pair<Int, Int> =
            (origin.x + (xPx / sx).toInt()) to (origin.y + (yPx / sy).toInt())

        val robot = Robot().apply { autoDelay = 15 }
        val (startX, startY) = screenPt(selBounds.left + 2f, selBounds.center.y)
        val (endX, endY) = screenPt(selBounds.right - 2f, selBounds.center.y)
        robot.mouseMove(startX, startY)
        robot.mousePress(InputEvent.BUTTON1_DOWN_MASK)
        val steps = 20
        for (i in 1..steps) {
            robot.mouseMove(startX + (endX - startX) * i / steps, startY + (endY - startY) * i / steps)
        }
        robot.mouseRelease(InputEvent.BUTTON1_DOWN_MASK)

        fun readXsel(flag: String): String {
            val p = ProcessBuilder("xsel", flag).start()
            val out = p.inputStream.use { it.readBytes() }.toString(StandardCharsets.UTF_8)
            p.waitFor(5, TimeUnit.SECONDS)
            return out
        }

        var primary = ""
        val deadline = System.currentTimeMillis() + 5_000
        while (primary.isEmpty() && System.currentTimeMillis() < deadline) {
            Thread.sleep(50)
            primary = readXsel("-op")
        }
        check("quick brown fox" in primary) {
            "expected external xsel -op to contain highlighted text, got: [$primary]"
        }
        val clipboard = readXsel("-ob")
        check(clipboard == "UNTOUCHED_CLIPBOARD_SENTINEL") {
            "external CLIPBOARD changed! expected UNTOUCHED_CLIPBOARD_SENTINEL, got: [$clipboard]"
        }
        println("primarySelectionSmoke OK: PRIMARY=[$primary], CLIPBOARD=[$clipboard]")
    } finally {
        SwingUtilities.invokeAndWait { win.dispose() }
    }
}
