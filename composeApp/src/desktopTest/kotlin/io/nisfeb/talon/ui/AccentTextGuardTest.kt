package io.nisfeb.talon.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The accent as words or an icon is `MaterialTheme.accentInk`, never the
 * accent itself, which is 2.1:1 on a light page (see theme/Accent.kt).
 * A line is caught, not a meaning: a colour kept in a local or passed on
 * its own line is the reviewer's to see.
 */
class AccentTextGuardTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }
        .first { File(it, "settings.gradle.kts").exists() }

    private val sources = listOf("commonMain", "androidMain", "desktopMain", "iosMain")
        .map { File(root, "composeApp/src/$it") }
        .filter { it.exists() }
        .flatMap { dir -> dir.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList() }

    private val rawAccent = Regex("""\b(color|tint|[a-z]+Color|link)\s*=.*\b(colorScheme|scheme|cs)\.primary\b(?!\.copy\()""")

    /** Shapes, not words: these are the solid accent on purpose. The text after the file is on the line. */
    private val fills = mapOf(
        ("TalonButtons.kt" to "containerColor") to "the main action's fill",
        ("UnreadDivider.kt" to "val tint") to "the divider's lines; its word is the ink",
        ("CalendarScreen.kt" to "calendarHexColor(d.color)") to "where the colour wheel starts",
        ("DmListScreen.kt" to "val barColor") to "the bar being dragged",
        ("HomeScreen.kt" to "if (onOpen != null)") to "the assistant panel's fill",
        ("ProfileEditScreen.kt" to "selected.isNullOrBlank()") to "the chosen swatch's ring",
        ("ProfileEditScreen.kt" to "if (isSel)") to "the chosen swatch's ring",
        ("SettingsScreen.kt" to "color = parsed ?:") to "where the colour wheel starts",
    )

    private fun hits() = sources.flatMap { f ->
        f.readLines().mapIndexedNotNull { i, line -> if (rawAccent.containsMatchIn(line)) Triple(f, i + 1, line) else null }
    }

    private fun Triple<File, Int, String>.isFill(key: Pair<String, String>) = first.name == key.first && key.second in third

    @Test
    fun `accent text and icons are drawn in the ink`() {
        val bad = hits().filter { hit -> fills.keys.none { hit.isFill(it) } }
            .map { (f, line, text) -> "${f.relativeTo(root).path}:$line ${text.trim()}" }
        assertTrue(bad.isEmpty(), "${bad.size} drawn in the raw accent. Use MaterialTheme.accentInk (theme/Accent.kt):\n" + bad.joinToString("\n"))
    }

    @Test
    fun `every fill on the list is still there`() {
        val gone = fills.keys.filter { key -> hits().none { it.isFill(key) } }
        assertEquals(emptyList(), gone, "Not in the code any more: take them off the list.")
    }

    @Test
    fun `text fields and date and time pickers are Talon's, whose accent reads`() {
        val material = Regex("""import androidx\.compose\.material3\.(OutlinedTextField|DatePicker|TimePicker|TimeInput|\*)$|androidx\.compose\.material3\.(OutlinedTextField|DatePicker|TimePicker|TimeInput)\(""", RegexOption.MULTILINE)
        val bad = sources.filter { it.name != "TalonTextField.kt" && material.containsMatchIn(it.readText()) }.map { it.relativeTo(root).path }
        assertTrue(bad.isEmpty(), "Material's own in: $bad. Use io.nisfeb.talon.ui.OutlinedTextField, DatePicker, TimePicker and TimeInput (TalonTextField.kt).")
    }

    /** From the bracket at [open], to past the one that closes it. */
    private fun String.closing(open: Int): Int {
        var depth = 0
        for (i in open until length) when (this[i]) {
            '(', '{' -> depth++
            ')', '}' -> if (--depth == 0) return i + 1
        }
        return length
    }

    /** A band drawn with a plain background, or whose button is in a helper, is the reviewer's to see. */
    @Test
    fun `accent words on a coloured surface take its ink`() {
        val colour = Regex("""\bcolor = .*(primary|secondary|tertiary|error)Container\b""")
        val words = Regex("""\b(TextButton|OutlinedButton)\(|\baccentInk\b""")
        val bad = sources.flatMap { f ->
            val text = f.readText()
            Regex("""(?<![A-Za-z])Surface\(""").findAll(text).mapNotNull { m ->
                val args = text.closing(m.range.last)
                val body = Regex("""\s*\{""").matchAt(text, args)?.let { text.substring(args, text.closing(it.range.last)) } ?: return@mapNotNull null
                if (colour.containsMatchIn(text.substring(m.range.last, args)) && words.containsMatchIn(body)) "${f.relativeTo(root).path}:${text.substring(0, m.range.first).count { it == '\n' } + 1}" else null
            }
        }
        assertTrue(bad.isEmpty(), "Use InkedSurface (theme/Accent.kt), whose accent words read on it:\n" + bad.joinToString("\n"))
    }

    /** The red of Leave and of an admin's mute on a tile reads, in light and dark. */
    @Test
    @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
    fun `the call's red reads as an icon on its button and on a tile`() {
        fun lum(c: androidx.compose.ui.graphics.Color): Double {
            fun ch(v: Float) = v.toDouble().let { if (it <= 0.03928) it / 12.92 else Math.pow((it + 0.055) / 1.055, 2.4) }
            return 0.2126 * ch(c.red) + 0.7152 * ch(c.green) + 0.0722 * ch(c.blue)
        }
        fun ratio(a: androidx.compose.ui.graphics.Color, b: androidx.compose.ui.graphics.Color) =
            (maxOf(lum(a), lum(b)) + 0.05) / (minOf(lum(a), lum(b)) + 0.05)
        for (dark in listOf(false, true)) androidx.compose.ui.test.v2.runComposeUiTest {
            var scheme: androidx.compose.material3.ColorScheme? = null
            setContent { io.nisfeb.talon.ui.theme.TalonTheme(darkTheme = dark) { scheme = androidx.compose.material3.MaterialTheme.colorScheme } }
            val c = scheme!!
            assertTrue(ratio(c.error, c.onError) >= 3.0, "dark=$dark Leave's icon (its word is on the page, not on the red) on its red: ${ratio(c.error, c.onError)}")
            assertTrue(ratio(c.error, c.surface) >= 3.0, "dark=$dark the admin mute's icon on its disc: ${ratio(c.error, c.surface)}")
        }
    }
}
