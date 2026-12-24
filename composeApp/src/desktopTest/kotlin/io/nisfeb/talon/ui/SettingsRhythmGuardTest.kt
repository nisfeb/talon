package io.nisfeb.talon.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Settings has one heading style and one gap. Headings used to be bold on
 * one page and regular on the next, and blocks were spaced by 55 hand-set
 * spacers. This fails the build for a heading or a spacer that comes back.
 */
class SettingsRhythmGuardTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }
        .first { File(it, "settings.gradle.kts").exists() }

    private val dir = "composeApp/src/commonMain/kotlin/io/nisfeb/talon/ui/screens"
    private val files = listOf("SettingsScreen.kt", "AiSettingsSection.kt")
    private fun read(name: String) = File(root, "$dir/$name").readText()

    @Test
    fun `Settings code names a heading only through SettingsHeading`() {
        for (f in files) {
            val text = read(f)
            assertTrue("titleSmall.copy(fontWeight" !in text, "$f styles a heading by hand")
            assertTrue("titleMedium" !in text, "$f has a titleMedium heading")
        }
    }

    // Allow-list: none. The About block's spacers went with the rest.
    @Test
    fun `no Spacer of a literal height in a Settings body`() {
        for (f in files) {
            val found = Regex("""Spacer\(Modifier\.height\(\d+\.dp\)\)""").findAll(read(f)).map { it.value }.toList()
            assertEquals(emptyList(), found, "$f spaces by hand, use the body's gap")
        }
    }

    @Test
    fun `the body spaces its blocks by the one gap and is no wider than 640dp`() {
        val screen = read("SettingsScreen.kt")
        assertTrue("verticalArrangement = Arrangement.spacedBy(SettingsGap)" in screen)
        assertTrue(".widthIn(max = SettingsMaxWidth)" in screen)
        val parts = read("SettingsParts.kt")
        assertTrue("val SettingsGap = 16.dp" in parts)
        assertTrue("val SettingsMaxWidth = 640.dp" in parts)
    }
}
