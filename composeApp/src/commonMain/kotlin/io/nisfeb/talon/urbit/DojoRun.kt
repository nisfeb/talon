package io.nisfeb.talon.urbit

import io.nisfeb.talon.util.failureLine
import io.nisfeb.talon.util.runSuspendCatching
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlin.random.Random

/** Commands run in dojo so far: what they printed and, once over, how it ended. */
data class DojoRun(val output: String = "", val running: Boolean = true, val failed: Boolean = false, val note: String? = null)

/** What dojo prints when a command it took came to nothing. */
private val FAILED = Regex("""^(dojo: .*failed|thread failed: .*|%generator-build-fail)\s*$""", RegexOption.MULTILINE)

/** The failures after which dojo gives no prompt back: its thread is over and it says no more. */
private val THREAD_FAILED = Regex("""^(dojo: thread (poke|watch) failed|thread failed: .*)\s*$""", RegexOption.MULTILINE)

/** The most output kept: past it a phone draws nothing else. */
private const val OUTPUT_MAX = 20_000

/** Output that trails the prompt, a poke's answer above all, is waited for this long. */
private const val TRAILING_MS = 500L

/** A run that is over, for the reason in [note]. */
private class RunOver(val note: String) : RuntimeException(note)

/**
 * Run [commands] one after another in a dojo session of their own on
 * [ch], stopping at the first that fails, and tell [now] as it goes. The
 * session ends with the channel, which is the caller's to delete.
 *
 * The protocol is %sole's: a line is typed as an edit and entered with
 * `ret`; the prompt coming back means it is done. An edit names the clock
 * it was made on, [edits of dojo's seen, edits sent]: a wrong one is
 * refused. Nothing is ever sent twice, since a lost answer does not mean
 * the command did not run.
 */
suspend fun runInDojo(
    ch: UrbitChannel,
    ship: String,
    commands: List<String>,
    now: MutableStateFlow<DojoRun>,
    waitMs: Long = 120_000,
) = coroutineScope {
    val facts = Channel<JsonObject>(Channel.UNLIMITED)
    val ses = "talon-${Random.nextLong().toULong().toString(16)}"
    var watch = -1L
    var seen = 0
    var entered = false

    fun print(text: String) = now.update {
        if (it.output.length > OUTPUT_MAX) it
        else (it.output + text.trimEnd() + "\n").let { o ->
            it.copy(output = if (o.length > OUTPUT_MAX) o.take(OUTPUT_MAX) + "\n[The rest is not shown.]" else o)
        }
    }

    /** Dojo's facts until it prompts again. */
    suspend fun untilPrompt(command: String?) {
        while (true) {
            val body = facts.receive()
            if (body.str("id")?.toLongOrNull() != watch) continue
            when (body.str("response")) {
                "subscribe" -> if (body["err"] != null) throw RunOver("Your node would not open a dojo session.")
                "quit" -> throw RunOver("Your node closed the session before it finished." + if (entered) " The command may still have run." else "")
            }
            val json = body["json"] ?: continue
            val effects = (json as? JsonArray ?: listOf(json)).mapNotNull { it as? JsonObject }
            // The line it was given, said back: only worth showing between several.
            val echo = effects.any { it.str("act") == "nex" }
            seen += effects.count { "det" in it }
            var prompted = false
            for (e in effects) {
                e.str("hop")?.toIntOrNull()?.let { at -> throw RunOver(unreadable(command.orEmpty(), at)) }
                e.str("txt")?.let { if (if (echo) commands.size > 1 else it != ">=") print(it) }
                e.str("tan")?.let {
                    print(it)
                    if (THREAD_FAILED.containsMatchIn(it) || FAILED.containsMatchIn(it)) throw RunOver("It failed on your node.")
                }
                (e["pro"] as? JsonObject)?.let { p ->
                    val cad = p.str("cad").orEmpty()
                    if (!p.str("tag").isNullOrEmpty()) {
                        print(cad.removePrefix(": "))
                        throw RunOver("It asks a question, which Groundwire can't answer. Run it in your node's dojo.")
                    }
                    if (cad.trimEnd().endsWith("<")) throw RunOver("Your node is waiting for the rest of the command.")
                    prompted = true
                }
            }
            if (prompted) return
        }
    }

    suspend fun send(dat: JsonElement) = ch.poke("dojo", "sole-action", buildJsonObject {
        put("id", buildJsonObject { put("who", ship); put("ses", ses) })
        put("dat", dat)
    })

    val listener = launch(start = kotlinx.coroutines.CoroutineStart.LAZY) { listen(ch, facts) }
    try {
        val inTime = withTimeoutOrNull(waitMs) {
            // The subscription makes the channel; the stream is asked for after.
            ch.subscribe("dojo", "/sole/$ship/$ses") { watch = it }
            listener.start()
            untilPrompt(null)
            commands.forEachIndexed { sent, command ->
                entered = false
                send(buildJsonObject {
                    put("det", buildJsonObject {
                        put("ler", buildJsonArray { add(seen); add(sent) })
                        put("ted", buildJsonObject { put("set", command) })
                    })
                })
                entered = true
                try {
                    send(JsonPrimitive("ret"))
                } catch (e: PokeNacked) {
                    throw e
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Slow to compute, a ship answers after the request gave
                    // up: what it prints says whether the command ran.
                }
                untilPrompt(command)
                withTimeoutOrNull(TRAILING_MS) { while (true) untilPrompt(command) }
            }
        }
        val installs = commands.mapNotNull(::installOf)
        now.update {
            when {
                inTime == null && !entered -> it.copy(running = false, failed = true, note = "Your node did not answer. Nothing was run.")
                inTime == null -> it.copy(running = false, failed = true, note = "No end to it after ${waitMs / 1000} seconds, so Groundwire stopped waiting. It may still be running, and until it ends your node may answer nothing else.")
                installs.isNotEmpty() -> it.copy(running = false, note = "Your node took the install. ${installs.joinToString { (_, desk) -> "%$desk" }} downloads in the background, and Groundwire can't see whether that works.")
                else -> it.copy(running = false, note = if (it.output.isBlank()) "Done. It printed nothing." else null)
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: RunOver) {
        now.update { it.copy(running = false, failed = true, note = e.note) }
    } catch (e: PokeNacked) {
        now.update { it.copy(running = false, failed = true, note = "Your node refused it.") }
    } catch (e: Exception) {
        val line = failureLine("run it", e)
        now.update { it.copy(running = false, failed = true, note = if (entered) "$line It may still have run." else line) }
    } finally {
        listener.cancel()
    }
}

/** Every event on [ch], a dropped stream resumed; [facts] closes when the ship has let the channel go. */
private suspend fun listen(ch: UrbitChannel, facts: Channel<JsonObject>) {
    var unacked = 0
    while (true) {
        try {
            ch.events().collect { e ->
                (e.body as? JsonObject)?.let { facts.send(it) }
                val id = e.id ?: return@collect
                ch.applied(id)
                // Unacked for long, eyre drops the subscription as clogged.
                if (++unacked >= ACK_EVERY) { unacked = 0; runSuspendCatching { ch.ack(id) } }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: ChannelGone) {
            facts.close(e)
            return
        } catch (_: Exception) {
            // The network went: ask again until the wait is over.
        }
        delay(1_000)
    }
}

/** Dojo stopped reading [command] at character [at]. */
private fun unreadable(command: String, at: Int): String {
    val line = command.take(at).count { it == '\n' } + 1
    val where = if ('\n' in command) " at line $line" else ""
    return "Your node can't read this as a command or as Hoon. It stopped$where: ${command.lines()[line - 1]}"
}

private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
