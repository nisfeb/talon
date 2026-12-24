package io.nisfeb.talon.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * The chat's composer and the Assistant's share one pill and one send disc.
 * They used to drift (a different shape, a text Send button). Change the
 * look in ComposerPill.kt, not in either screen.
 */
class ComposerPillGuardTest {
    private val base = File("src/commonMain/kotlin/io/nisfeb/talon/ui")
    private val composers = listOf("ChatComposer.kt", "screens/AssistantScreen.kt")

    @Test
    fun `both composers draw the shared pill, field and disc`() {
        for (name in composers) {
            val src = File(base, name).readText()
            for (piece in listOf("ComposerPill(", "ComposerSendDisc(", "ComposerField(")) {
                assertTrue(piece in src, "$name no longer calls $piece: change the shared piece in ComposerPill.kt, do not copy it")
            }
        }
    }

    @Test
    fun `neither composer carries its own copy of the pill's look`() {
        for (name in composers) {
            val src = File(base, name).readText()
            assertTrue("RoundedCornerShape(26.dp)" !in src, "$name draws its own pill: change ComposerPill.kt instead")
            // The chat's own mic discs (dictate, voice) use the touch size; the send disc is shared.
            if (name.startsWith("screens/")) {
                assertTrue("PILL_ACTION_TOUCH" !in src, "$name sizes its own send disc: change ComposerPill.kt instead")
            }
        }
    }
}
