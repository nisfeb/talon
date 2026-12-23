package io.nisfeb.talon.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Every dialog has one button order (TalonDialogs.kt). A dialog opened
 * with Material's `AlertDialog(` picks its own. Part E redesigns the
 * invites, moderation, orrery, assistant and call screens, so their files
 * are listed below until it moves them over. Move a file off the list
 * when it is migrated: the second test fails for one that no longer
 * needs its place.
 */
class DialogOrderGuardTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }
        .first { File(it, "settings.gradle.kts").exists() }

    private val direct = Regex("""AlertDialog\(""")

    /** Files that still open a dialog on their own, and why. */
    private val allowed = setOf<String>(
        "InviteToGroupDialog.kt", "GroupAdminListScreen.kt",
        "OrreryActionDialog.kt", "AssistantScreen.kt", "AssistantUi.kt",
        "CallOverlay.kt", "CallMenu.kt", "CallRecordingDialogs.kt",
    )

    private val using: Map<String, Int> = listOf("commonMain", "androidMain", "desktopMain", "iosMain")
        .map { File(root, "composeApp/src/$it") }
        .filter { it.exists() }
        .flatMap { dir -> dir.walkTopDown().filter { it.isFile && it.extension == "kt" && it.name != "TalonDialogs.kt" }.toList() }
        .associate { it.name to direct.findAll(it.readText()).count() }
        .filterValues { it > 0 }

    @Test
    fun `app code opens dialogs through TalonDialog`() {
        val bad = using.keys - allowed
        assertTrue(bad.isEmpty(), "AlertDialog( in $bad. Use TalonDialog (TalonDialogs.kt): text Cancel, one filled main button, red actions apart.")
    }

    @Test
    fun `a file on the list still needs its place`() {
        val stale = allowed - using.keys
        assertTrue(stale.isEmpty(), "No direct AlertDialog( left in $stale: take it off the list in DialogOrderGuardTest.")
    }
}
