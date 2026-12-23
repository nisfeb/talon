package io.nisfeb.talon.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Talon's filter chip, not Material's, whose chosen chip is filled with
 * the secondary container: indigo beside amber tabs and a blue profile
 * colour, so "selected" was four colours (see TalonChips.kt).
 */
class MaterialChipsGuardTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }
        .first { File(it, "settings.gradle.kts").exists() }

    private val material = Regex("""import androidx\.compose\.material3\.(FilterChip|\*)$|androidx\.compose\.material3\.FilterChip\(""", RegexOption.MULTILINE)

    @Test
    fun `app code draws its chips with the one selected look`() {
        val bad = listOf("commonMain", "androidMain", "desktopMain", "iosMain")
            .map { File(root, "composeApp/src/$it") }
            .filter { it.exists() }
            .flatMap { dir -> dir.walkTopDown().filter { it.isFile && it.extension == "kt" && it.name != "TalonChips.kt" }.toList() }
            .filter { material.containsMatchIn(it.readText()) }
            .map { it.relativeTo(root).path }
        assertTrue(bad.isEmpty(), "Material's filter chip in: $bad. Use io.nisfeb.talon.ui.FilterChip (TalonChips.kt).")
    }
}
