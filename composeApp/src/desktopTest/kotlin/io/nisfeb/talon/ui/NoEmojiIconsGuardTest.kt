package io.nisfeb.talon.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Notes and the group info pane draw flat icons, not emoji. Emoji that go into
 * a message the person sends, or that a chat renders (polls, locations,
 * reactions, slash commands), are content and stay: this guards the interface
 * files named here only.
 */
class NoEmojiIconsGuardTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }
        .first { File(it, "settings.gradle.kts").exists() }

    private val files = listOf("NotesChannelScreen.kt", "GroupInfoPane.kt", "MediaListScreen.kt")

    // The plain check marks U+2713 and U+2714 are text ("✓ Selected"), not pictures.
    private fun isEmoji(cp: Int) = (cp in 0x1F300..0x1FAFF || cp in 0x2600..0x27BF) && cp != 0x2713 && cp != 0x2714

    @Test
    fun `no string literal in these screens holds an emoji`() {
        val bad = mutableListOf<String>()
        for (name in files) {
            val file = File(root, "composeApp/src/commonMain").walkTopDown().firstOrNull { it.name == name } ?: continue
            file.readLines().forEachIndexed { i, line ->
                val code = line.trimStart()
                if (code.startsWith("//") || code.startsWith("*") || code.startsWith("/*")) return@forEachIndexed
                if (line.codePoints().anyMatch { isEmoji(it) }) bad += "$name:${i + 1}"
            }
        }
        assertTrue(bad.isEmpty(), "emoji in an interface screen: $bad")
    }
}
