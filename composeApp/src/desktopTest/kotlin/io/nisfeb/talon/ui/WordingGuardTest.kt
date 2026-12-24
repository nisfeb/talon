package io.nisfeb.talon.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The app calls the person's own node "your node". "Groundwire node",
 * "your ship" and "Not signed in to a ship" were three names for it. This reads the source of what the person sees and fails
 * with `file:line: phrase` for each. A line that is a comment or a `Log`
 * call is not read, and nor is text that a model reads (`ai/` but for the
 * loop runner), text sent to other people (the invite message, the mail
 * and the bug report body) or the terminal. "Local node" names a different
 * thing, a comet run on this computer, and "host" stays where it is a role.
 */
class WordingGuardTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }
        .first { File(it, "settings.gradle.kts").exists() }
    private val main = File(root, "composeApp/src/commonMain/kotlin/io/nisfeb/talon")
    private val android = File(root, "composeApp/src/androidMain/kotlin/io/nisfeb/talon")

    /** The phrase a source line says for the person's own node in the old words, or null. */
    private fun offending(line: String): String? {
        val t = line.trimStart()
        if (t.startsWith("//") || t.startsWith("*") || t.startsWith("/*") || "Log." in line) return null
        return Regex("Groundwire node", RegexOption.IGNORE_CASE).find(line)?.value
            ?: Regex("""\byour ship\b""", RegexOption.IGNORE_CASE).find(line)?.value
            ?: Regex("Not signed in to a ship").find(line)?.value
    }

    /** What is allowed in a file, with why. Empty: nothing is. */
    private val allowed = mapOf<String, Map<String, String>>()

    private fun scanned(): List<File> {
        val dirs = listOf(File(main, "ui"), File(main, "compose"), File(main, "notify"), File(main, "orrery"), File(main, "armillary"), android)
        val extra = listOf(File(main, "ai/LoopRunner.kt"), File(main, "mail/MailRepo.kt"))
        return dirs.flatMap { d -> d.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList() } + extra
    }

    @Test
    fun `no text the person reads calls their own node anything but your node`() {
        val found = mutableListOf<String>()
        for (f in scanned()) {
            val lines = f.readLines()
            for ((i, l) in lines.withIndex()) {
                val hit = offending(l) ?: continue
                val name = f.relativeTo(root).path
                if (allowed[name]?.containsKey(hit.lowercase()) == true) continue
                found += "$name:${i + 1}: $hit"
            }
        }
        assertTrue(found.isEmpty(), "Say \"your node\":\n" + found.joinToString("\n"))
    }

    // The matcher itself: six lines it must flag, six it must not.
    @Test
    fun `the matcher flags the old names and leaves roles, logs and other nodes alone`() {
        val flagged = listOf(
            """Text("Check your Groundwire node")""" to "Groundwire node",
            """title = "Your Groundwire node did not answer"""" to "Groundwire node",
            """label = { Text("Sign in to a Groundwire node") }""" to "Groundwire node",
            """"Powers a poke on your ship with raw JSON"""" to "your ship",
            """error("Not signed in to a ship.")""" to "Not signed in to a ship",
            """Text("Restart the Groundwire node")""" to "Groundwire node",
        )
        for ((line, phrase) in flagged) assertEquals(phrase, offending(line), line)
        val fine = listOf(
            """Text("The group's host can change this")""",
            """Text("Local node (beta)")""",
            """Log.w(TAG, "your Groundwire node did not answer")""",
            """// your Groundwire node answers here""",
            """Text("A Groundwire comet runs on this computer")""",
            """Text("Hosted by ~bus, the party line's host")""",
        )
        for (line in fine) assertNull(offending(line), line)
    }
}
