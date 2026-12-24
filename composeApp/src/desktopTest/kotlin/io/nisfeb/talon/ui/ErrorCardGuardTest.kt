package io.nisfeb.talon.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A failure is shown by [ErrorCard] and nothing else. A `Text` in the
 * error colour is the old thin red line. The files that still have one are
 * pinned by count, so the list can only shrink: a new one fails the build,
 * and a file whose last one went must leave the list.
 */
class ErrorCardGuardTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }
        .first { File(it, "settings.gradle.kts").exists() }
    private val src = File(root, "composeApp/src")

    /** Where an error-coloured Text is the point: the card itself, and destructive buttons. */
    private val allowed = setOf("ErrorCard.kt", "TalonButtons.kt")

    private val pinned: Map<String, Int> = mapOf(
        "commonMain/kotlin/io/nisfeb/talon/ui/AnswerCards.kt" to 1,
        "commonMain/kotlin/io/nisfeb/talon/ui/CallOverlay.kt" to 1,
        "commonMain/kotlin/io/nisfeb/talon/ui/CallRecordingDialogs.kt" to 1,
        "commonMain/kotlin/io/nisfeb/talon/ui/FolderAssignmentSheet.kt" to 1,
        "commonMain/kotlin/io/nisfeb/talon/ui/InviteFriend.kt" to 1,
        "commonMain/kotlin/io/nisfeb/talon/ui/LiveLocationUi.kt" to 8,
        "commonMain/kotlin/io/nisfeb/talon/ui/McpUi.kt" to 6,
        "commonMain/kotlin/io/nisfeb/talon/ui/NotificationSetupDialog.kt" to 1,
        "commonMain/kotlin/io/nisfeb/talon/ui/PartyLineBar.kt" to 4,
        "commonMain/kotlin/io/nisfeb/talon/ui/PartyLineFullScreen.kt" to 3,
        // "Remove", which is meant to be red.
        "commonMain/kotlin/io/nisfeb/talon/ui/PicturePickerSheet.kt" to 1,
        "commonMain/kotlin/io/nisfeb/talon/ui/StickersUi.kt" to 5,
        "commonMain/kotlin/io/nisfeb/talon/ui/StoryRenderer.kt" to 1,
        "commonMain/kotlin/io/nisfeb/talon/ui/screens/AiSettingsSection.kt" to 3,
        "commonMain/kotlin/io/nisfeb/talon/ui/screens/AppsSettingsScreen.kt" to 2,
        "commonMain/kotlin/io/nisfeb/talon/ui/screens/AssistantUi.kt" to 1,
        "commonMain/kotlin/io/nisfeb/talon/ui/screens/CalendarScreen.kt" to 14,
        // "Remove from contacts", which is meant to be red.
        "commonMain/kotlin/io/nisfeb/talon/ui/screens/ContactsScreen.kt" to 1,
        "commonMain/kotlin/io/nisfeb/talon/ui/screens/DmChatScreen.kt" to 1,
        "commonMain/kotlin/io/nisfeb/talon/ui/screens/DmListScreen.kt" to 1,
        "commonMain/kotlin/io/nisfeb/talon/ui/screens/EveningReviewScreen.kt" to 1,
        "commonMain/kotlin/io/nisfeb/talon/ui/screens/GalleryGridScreen.kt" to 1,
        "commonMain/kotlin/io/nisfeb/talon/ui/screens/GalleryPostScreen.kt" to 1,
        "commonMain/kotlin/io/nisfeb/talon/ui/screens/GroupAdminScreen.kt" to 9,
        "commonMain/kotlin/io/nisfeb/talon/ui/screens/GroupInvitesScreen.kt" to 1,
        "commonMain/kotlin/io/nisfeb/talon/ui/screens/HomeScreen.kt" to 2,
        "commonMain/kotlin/io/nisfeb/talon/ui/screens/LocalShipSetupScreen.kt" to 1,
        "commonMain/kotlin/io/nisfeb/talon/ui/screens/LocationPicker.kt" to 1,
        "commonMain/kotlin/io/nisfeb/talon/ui/screens/LoopsScreen.kt" to 3,
        "commonMain/kotlin/io/nisfeb/talon/ui/screens/MailAttachment.kt" to 1,
        "commonMain/kotlin/io/nisfeb/talon/ui/screens/MailComposer.kt" to 4,
        "commonMain/kotlin/io/nisfeb/talon/ui/screens/MailOrganise.kt" to 2,
        "commonMain/kotlin/io/nisfeb/talon/ui/screens/MailThreadPane.kt" to 1,
        "commonMain/kotlin/io/nisfeb/talon/ui/screens/MailThreadTree.kt" to 1,
        "commonMain/kotlin/io/nisfeb/talon/ui/screens/NewDmScreen.kt" to 1,
        "commonMain/kotlin/io/nisfeb/talon/ui/screens/NoteScreen.kt" to 1,
        "commonMain/kotlin/io/nisfeb/talon/ui/screens/NotebookPostScreen.kt" to 1,
        "commonMain/kotlin/io/nisfeb/talon/ui/screens/NotesChannelScreen.kt" to 1,
        "commonMain/kotlin/io/nisfeb/talon/ui/screens/OrreryActionsScreen.kt" to 2,
        "commonMain/kotlin/io/nisfeb/talon/ui/screens/SettingsScreen.kt" to 6,
        "commonMain/kotlin/io/nisfeb/talon/ui/screens/SidebarSettingsScreen.kt" to 1,
        "commonMain/kotlin/io/nisfeb/talon/ui/screens/TouchMenu.kt" to 1,
    )

    private fun counts(): Map<String, Int> = listOf("commonMain", "androidMain").flatMap { set ->
        File(src, set).walkTopDown().filter { it.isFile && it.extension == "kt" && it.name !in allowed }.toList()
    }.associate { it.relativeTo(src).invariantSeparatorsPath to inlineErrorCount(it.readText()) }.filterValues { it > 0 }

    @Test
    fun `no file has more red lines than it is pinned for, and none is pinned for none`() {
        val now = counts()
        for ((file, n) in now) {
            val allowedN = pinned[file] ?: 0
            assertTrue(n <= allowedN, "$file has $n Text in the error colour, allowed $allowedN. Use ErrorCard.")
        }
        for ((file, n) in pinned) {
            val actual = now[file] ?: 0
            assertTrue(actual > 0, "$file is pinned for $n but has none: remove it from the list.")
            assertTrue(actual >= n, "$file has $actual, pinned for $n: lower the pin.")
        }
    }

    @Test
    fun `a Text in the error colour is counted, others are not`() {
        assertEquals(1, inlineErrorCount("Text(it, color = MaterialTheme.colorScheme.error)"))
        assertEquals(1, inlineErrorCount("Text(\n  \"a (b) c\",\n  style = x(),\n  color = if (e) MaterialTheme.colorScheme.error else y,\n)"))
        assertEquals(0, inlineErrorCount("Text(it, color = MaterialTheme.colorScheme.errorContainer)"))
        assertEquals(0, inlineErrorCount("Text(it, color = MaterialTheme.colorScheme.onSurface)"))
        assertEquals(0, inlineErrorCount("Icon(x, tint = MaterialTheme.colorScheme.error)"))
        assertEquals(0, inlineErrorCount("BasicText(it, color = MaterialTheme.colorScheme.error)"))
        assertEquals(2, inlineErrorCount("Text(a, color = colorScheme.error) Text(b, color = colorScheme.error)"))
        assertEquals(0, inlineErrorCount("Text(\"colorScheme.error\")".replace("colorScheme.error", "ok")))
    }
}

private val ERROR_COLOUR = Regex("""colorScheme\.error\b(?!Container)""")
private val TEXT_CALL = Regex("""(?<![A-Za-z0-9_.])Text\(""")

/** How many `Text(...)` calls in [source] have the error colour among their arguments. */
internal fun inlineErrorCount(source: String): Int = TEXT_CALL.findAll(source).count { m ->
    var i = m.range.last + 1
    var depth = 1
    var inString = false
    while (i < source.length && depth > 0) {
        val c = source[i]
        if (inString) {
            if (c == '\\') i++ else if (c == '"') inString = false
        } else when (c) {
            '"' -> inString = true
            '(' -> depth++
            ')' -> depth--
        }
        i++
    }
    ERROR_COLOUR.containsMatchIn(source.substring(m.range.last + 1, minOf(i, source.length)))
}
