package io.nisfeb.talon.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * A deep link into Settings names a [io.nisfeb.talon.ui.screens.SettingsPage],
 * not a boolean per page. Each page used to be a `settingsStartOnX` flag in
 * both shells and a parameter of the screen, and one of them missed a
 * reset. The shells hold one `settingsStart` now.
 */
class SettingsDeepLinkGuardTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }
        .first { File(it, "settings.gradle.kts").exists() }

    private val shells = listOf(
        "composeApp/src/androidMain/kotlin/io/nisfeb/talon/ui/TalonApp.kt",
        "composeApp/src/commonMain/kotlin/io/nisfeb/talon/compose/App.kt",
    )

    @Test
    fun `no shell keeps a start flag per Settings page`() {
        for (path in shells) {
            val text = File(root, path).readText()
            assertTrue("settingsStartOn" !in text, "$path still declares settingsStartOn")
            assertTrue("var settingsStart by remember" in text, "$path holds one settingsStart")
        }
    }

    @Test
    fun `the screen takes a page, not a flag per page`() {
        val screen = File(root, "composeApp/src/commonMain/kotlin/io/nisfeb/talon/ui/screens/SettingsScreen.kt").readText()
        assertTrue(Regex("""startOn\w+: Boolean""").find(screen) == null, "a startOnX flag is back")
        assertTrue("startOn: SettingsPage? = null" in screen)
    }
}
