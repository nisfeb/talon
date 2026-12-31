package io.nisfeb.talon.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import io.nisfeb.talon.urbit.DojoRun
import io.nisfeb.talon.urbit.UrbitSession
import io.nisfeb.talon.urbit.installOf
import io.nisfeb.talon.urbit.runInDojo
import io.nisfeb.talon.util.Problem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** Code from a message, asked about but not run: who posted it, and the commands it comes to. */
data class PostedCode(val author: String, val commands: List<String>)

/**
 * Posted code run in this ship's dojo. A tap on Run only sets [asked];
 * [RunCodeDialog] shows the code and is the one place that calls [run].
 * Runs live on [scope], the repo's, so closing the window ends nothing.
 */
@Stable
class CodeRunner(private val session: UrbitSession, val ship: String, private val scope: CoroutineScope) {
    var asked: PostedCode? by mutableStateOf(null)

    fun run(commands: List<String>): StateFlow<DojoRun> {
        val now = MutableStateFlow(DojoRun())
        scope.launch {
            // The window named one ship: a session that has moved on runs nothing.
            val ch = if (session.shipName == ship) runCatching { session.openChannel() }.getOrNull() else null
            if (ch == null) {
                now.value = DojoRun(running = false, failed = true, note = "Groundwire is not connected to $ship. Nothing was run.")
                return@launch
            }
            try { runInDojo(ch, ship, commands, now) } finally { ch.deleteSoon(scope) }
        }
        return now
    }
}

/** Runs posted code; null where nothing can, and then no Run is offered. Provided at the app root. */
val LocalCodeRunner = staticCompositionLocalOf<CodeRunner?> { null }

/** Run, under code [author] posted. Not in a stranger's request ([LocalGuardedContent]). */
@Composable
internal fun RunCodeButton(author: String, commands: List<String>) {
    val runner = LocalCodeRunner.current
    if (runner == null || commands.isEmpty() || LocalGuardedContent.current) return
    // Out of the message's selection: copied code should not end in "Run".
    DisableSelection {
        TextButton(onClick = { runner.asked = PostedCode(author, commands) }) { Text(if (commands.all { installOf(it) != null }) "Install…" else "Run…") }
    }
}

/** A second tap of a double tap must not land on the button that runs it. */
private const val ARMED_AFTER_MS = 700L

/** The window a Run opens: the code to confirm, then what it printed. */
@Composable
fun RunCodeDialog(runner: CodeRunner) {
    val code = runner.asked ?: return
    var started by remember(code) { mutableStateOf<StateFlow<DojoRun>?>(null) }
    var armed by remember(code) { mutableStateOf(false) }
    LaunchedEffect(code) { kotlinx.coroutines.delay(ARMED_AFTER_MS); armed = true }
    val close = { runner.asked = null }
    val run = started?.collectAsState()?.value
    TalonDialog(
        onDismissRequest = close,
        title = when {
            run == null -> "Run this on ${runner.ship}?"
            run.running -> "Running on ${runner.ship}"
            run.failed -> "It did not finish"
            else -> "Ran on ${runner.ship}"
        },
        confirm = null,
        cancel = DialogAction(if (run == null) "Cancel" else "Close", onClick = close),
        danger = if (run == null) DialogAction("Run", enabled = armed) { if (started == null) started = runner.run(code.commands) } else null,
    ) {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (run == null) Asking(code, runner.ship) else Running(run)
        }
    }
}

@Composable
private fun Asking(code: PostedCode, ship: String) {
    if (code.author == ship) {
        Text("You posted this. It runs with full control of your node.")
    } else {
        val name = LocalDisplayName.current(code.author)
        Text("Posted by ${code.author}" + if (name == code.author) "." else " ($name).")
        ErrorCard(Problem("Somebody else's code gets full control of your node. It can read your messages, post as you, delete your data and freeze your node. Run it only if you trust them and know what it does."))
    }
    code.commands.mapNotNull(::installOf).forEach { (publisher, desk) ->
        Text("This installs %$desk from $publisher. Your node then takes every update $publisher makes to it.")
    }
    val text = code.commands.joinToString("\n")
    val lines = text.lines().size
    if (lines > 10) Text("$lines lines. Scroll to read them all.")
    CodePanel(text)
}

@Composable
private fun Running(run: DojoRun) {
    if (run.output.isNotBlank()) CodePanel(run.output.trimEnd())
    if (run.running) Text("Waiting for your node. You can close this, and it keeps going.")
    run.note?.let { if (run.failed) ErrorCard(Problem(it)) else Text(it) }
}

/** Code in full: its lines wrap, so nothing is hidden off the side. */
@Composable
private fun CodePanel(text: String) = Surface(
    color = MaterialTheme.colorScheme.surfaceVariant,
    shape = RoundedCornerShape(8.dp),
    modifier = Modifier.fillMaxWidth(),
) {
    SelectionContainer {
        Text(text, style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace), modifier = Modifier.padding(10.dp))
    }
}
