package io.nisfeb.talon.ui

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.runComposeUiTest
import io.nisfeb.talon.ui.theme.TalonTheme
import io.nisfeb.talon.util.PickedImage
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A picture is uploaded first, or a link or colour is used, from one sheet. */
@OptIn(ExperimentalTestApi::class)
class PicturePickerSheetTest {
    private val picked = CopyOnWriteArrayList<String>()
    private val image = PickedImage(byteArrayOf(1, 2, 3), "image/png", "a.png")

    private fun sheet(
        current: String = "",
        upload: suspend (PickedImage) -> String = { "https://x.test/a.png" },
        block: ComposeUiTest.() -> Unit,
    ) = runComposeUiTest {
        picked.clear()
        setContent {
            TalonTheme {
                PicturePickerSheet("Group picture", current, upload, { picked += it }, {}, pick = { image })
            }
        }
        waitForIdle()
        block()
    }

    private fun ComposeUiTest.shows(text: String) = onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun `Upload leads and the link field starts closed`() = sheet {
        assertTrue(shows("Upload a picture"))
        assertTrue(shows("Use a link or #RRGGBB"))
        assertTrue(onAllNodesWithText("Link or colour").fetchSemanticsNodes().isEmpty())
        onNodeWithText("Use a link or #RRGGBB").performClick()
        waitForIdle()
        assertTrue(shows("Link or colour"))
    }

    @Test
    fun `a link is used only when it is a web address or a six-digit colour`() = sheet {
        onNodeWithText("Use a link or #RRGGBB").performClick()
        onNode(hasSetTextAction()).performTextInput("kitten")
        waitForIdle()
        assertTrue(shows("Use a web address that starts with http:// or https://, or a six-digit colour like #1A2B3C."))
        onNodeWithText("Use").assertIsNotEnabled()
        onNode(hasSetTextAction()).performTextReplacement("#1A2B3C")
        waitForIdle()
        onNodeWithText("Use").assertIsEnabled()
        onNodeWithText("Use").performClick()
        assertEquals(listOf("#1A2B3C"), picked.toList())
    }

    @Test
    fun `an upload that fails is said in the sheet and nothing is picked`() = sheet(upload = { error("storage is full") }) {
        onNodeWithText("Upload a picture").performClick()
        waitUntil(timeoutMillis = 5_000) { shows("Couldn't upload the picture", ) || onAllNodesWithText("Couldn't upload the picture", substring = true).fetchSemanticsNodes().isNotEmpty() }
        assertTrue(picked.isEmpty())
        assertTrue(shows("Upload a picture"), "the sheet stays")
    }

    @Test
    fun `a successful upload hands back the url once`() = sheet {
        onNodeWithText("Upload a picture").performClick()
        waitUntil(timeoutMillis = 5_000) { picked.isNotEmpty() }
        waitForIdle()
        assertEquals(listOf("https://x.test/a.png"), picked.toList())
    }

    @Test
    fun `Remove shows only when there is a picture`() {
        sheet(current = "") { assertTrue(!shows("Remove")) }
        sheet(current = "https://x.test/a.png") {
            assertTrue(shows("Remove"))
            onNodeWithText("Remove").performClick()
            assertEquals(listOf(""), picked.toList())
        }
    }

    @Test
    fun `each row is spoken as a button`() = sheet(current = "#112233") {
        for (row in listOf("Upload a picture", "Use a link or #RRGGBB", "Remove")) {
            onNodeWithText(row).assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        }
    }
}
