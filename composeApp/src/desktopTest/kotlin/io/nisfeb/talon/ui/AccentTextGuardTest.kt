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
        ("ChatLayoutPreviews.kt" to "scheme.primary else scheme.outlineVariant") to "the chosen layout's border",
        ("ChatLayoutPreviews.kt" to "val ringColor") to "a drawn radio's ring",
        ("ChatLayoutPreviews.kt" to "val fillColor") to "a drawn radio's dot",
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
    fun `text fields and date pickers are Talon's, whose accent words read`() {
        val material = Regex("""import androidx\.compose\.material3\.(OutlinedTextField|DatePicker|\*)$|androidx\.compose\.material3\.(OutlinedTextField|DatePicker)\(""", RegexOption.MULTILINE)
        val bad = sources.filter { it.name != "TalonTextField.kt" && material.containsMatchIn(it.readText()) }.map { it.relativeTo(root).path }
        assertTrue(bad.isEmpty(), "Material's own in: $bad. Use io.nisfeb.talon.ui.OutlinedTextField and DatePicker (TalonTextField.kt).")
    }
}
