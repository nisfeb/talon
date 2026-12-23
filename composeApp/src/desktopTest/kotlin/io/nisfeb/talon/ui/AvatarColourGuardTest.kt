package io.nisfeb.talon.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * A person's tile is one colour on every screen. An `Avatar(` that is given a
 * picture but no `colorHex` draws the tint its name hashes to, so Theo was red
 * in a DM and teal in the status feed. A call with `url = null` is a plain
 * monogram of a name and has no colour to pass.
 *
 * Calls listed in [exceptions] are named with the file and why they are left.
 */
class AvatarColourGuardTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }
        .first { File(it, "settings.gradle.kts").exists() }

    /** File name to why its colourless calls stay. */
    private val exceptions = mapOf(
        "DmListScreen.kt" to "the chat list's search and suggestion rows belong to part C",
        "GroupInfoPane.kt" to "the group's header belongs to the channel and group info row, 13.13",
    )

    @Test
    fun `every Avatar that shows a picture is given the person's colour`() {
        val bad = mutableListOf<String>()
        for (set in listOf("commonMain", "androidMain")) {
            val dir = File(root, "composeApp/src/$set")
            for (file in dir.walkTopDown().filter { it.isFile && it.extension == "kt" }) {
                if (file.name in exceptions) continue
                val text = file.readText()
                for (m in Regex("""(?<![\w.]fun )(?<!\w)Avatar\s*\(""").findAll(text)) {
                    val before = text.substring(maxOf(0, m.range.first - 4), m.range.first)
                    if (before.endsWith("fun ")) continue
                    val call = balanced(text, m.range.last)
                    val noPicture = Regex("""url\s*=\s*null\b""").containsMatchIn(call)
                    if ("colorHex" !in call && !noPicture) {
                        bad += "${file.relativeTo(root).path}:${text.substring(0, m.range.first).count { it == '\n' } + 1}"
                    }
                }
            }
        }
        assertTrue(bad.isEmpty(), "Avatar(...) with a picture and no colorHex: $bad")
    }

    private fun balanced(text: String, open: Int): String {
        var depth = 0
        var i = open
        while (i < text.length) {
            when (text[i]) {
                '(' -> depth++
                ')' -> { depth--; if (depth == 0) return text.substring(open, i + 1) }
            }
            i++
        }
        return text.substring(open)
    }
}
