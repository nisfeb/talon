package io.nisfeb.talon.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The menu marks where you are from a list of the open sections (`place`),
 * beside the `when` that draws them. A section missing from it draws under
 * a menu that says Chats, and one out of order marks a section hidden
 * beneath the one on screen. Android's shell runs in no test here, so both
 * are held to it by their source.
 */
class NavPlaceGuardTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }
        .first { File(it, "settings.gradle.kts").exists() }
    private val shells = listOf(
        "composeApp/src/androidMain/kotlin/io/nisfeb/talon/ui/TalonApp.kt",
        "composeApp/src/commonMain/kotlin/io/nisfeb/talon/compose/App.kt",
    )

    private class Shell(val path: String, src: String) {
        private val direct = Regex("""var (\w+) by remember \{\s*sections\.(?:flag|page)""").findAll(src).map { it.groupValues[1] }
        private val held = Regex("""var (\w+) by \w+Section\b""").findAll(src).map { it.groupValues[1] }
        val sections = (direct + held).toSet()
        private val after = src.substringAfter("val place = when {\n", "")
        private val block = after.substringBefore("\n        }\n").substringBefore("\n                    }\n")
        /** Each branch's condition, a line each. */
        val place = block.lines()
            .filter { "->" in it && "//" !in it }.map { it.substringBefore("->") }
        /** The conditions of everything drawn after it. */
        private val drawn = after.removePrefix(block).lines().filter { Regex("""^\s+[\w!=&|(). "]+ -> """).containsMatchIn(it) }
            .map { it.substringBefore("->") }
        fun firstDrawn(section: String) = drawn.indexOfFirst { Regex("""\b$section\b""").containsMatchIn(it) }
        fun named(line: String) = sections.filter { Regex("""\b$it\b""").containsMatchIn(line) }
    }

    private fun read() = shells.map { Shell(it, File(root, it).readText()) }

    @Test
    fun `every section has a place in the menu`() {
        for (shell in read()) {
            assertTrue(shell.sections.size > 15, "${shell.path}: the guard no longer finds the sections (${shell.sections})")
            val missing = shell.sections.filter { s -> shell.place.none { s in shell.named(it) } }
            assertTrue(missing.isEmpty(), "${shell.path}: `val place = when` has no line for $missing")
        }
    }

    @Test
    fun `the menu marks the section that is drawn, not one beneath it`() {
        for (shell in read()) {
            val order = shell.place.mapNotNull { line ->
                shell.named(line).map { it to shell.firstDrawn(it) }.filter { it.second >= 0 }.minByOrNull { it.second }
            }
            assertTrue(order.size > 12, "${shell.path}: the guard no longer finds what is drawn ($order)")
            assertEquals(order.sortedBy { it.second }, order, "${shell.path}: `val place = when` is not in the order of the `when` that draws")
        }
    }

    @Test
    fun `both shells frame their sections, and the drawer is gone`() {
        for (path in shells) {
            val src = File(root, path).readText()
            for (piece in listOf("AppFrame(", "PhoneMenu(", "LocalNavRoot provides", "place.bar && !io.nisfeb.talon.ui.keyboardUp()")) {
                assertTrue(piece in src, "$path does not use $piece")
            }
            assertTrue("SectionsDrawer(" !in src, "$path still has the drawer")
        }
    }
}
