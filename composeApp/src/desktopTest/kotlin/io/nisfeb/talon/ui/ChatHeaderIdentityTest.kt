package io.nisfeb.talon.ui

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import io.nisfeb.talon.data.ContactEntity
import io.nisfeb.talon.ui.theme.TalonTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class ChatHeaderIdentityTest {
    private val contacts = ContactMap(contacts = listOf(ContactEntity(ship = "~bus", nickname = "Bus", bio = null, avatarUrl = null)))

    private fun header(status: String?, guarded: Boolean, opened: MutableList<String>, block: androidx.compose.ui.test.ComposeUiTest.() -> Unit) = runComposeUiTest {
        setContent {
            TalonTheme(darkTheme = false) {
                ChatHeaderIdentity("~bus", contacts, guarded, status, { opened += "profile" })
            }
        }
        waitForIdle()
        block()
    }

    @Test
    fun `a blank status leaves just the address, with no separator`() {
        header("   ", false, mutableListOf()) {
            onNodeWithText("~bus").assertExistsExact()
        }
    }

    @Test
    fun `a status follows the address after a dot`() {
        header("out walking", false, mutableListOf()) {
            onNodeWithText("~bus \u00B7 out walking").assertExistsExact()
        }
    }

    @Test
    fun `a guarded header opens nothing, and an open one opens the profile`() {
        val opened = mutableListOf<String>()
        header("hi", true, opened) {
            assertTrue(onAllNodesWithClick().isEmpty(), "a request's header is not a button")
        }
        assertEquals(emptyList(), opened)
        header("hi", false, opened) {
            onNodeWithText("Bus").performClick()
        }
        assertEquals(listOf("profile"), opened)
    }

    private fun androidx.compose.ui.test.SemanticsNodeInteraction.assertExistsExact() = assertExists()
    private fun androidx.compose.ui.test.ComposeUiTest.onAllNodesWithClick() =
        onAllNodes(hasClickAction()).fetchSemanticsNodes()
}
