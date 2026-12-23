package io.nisfeb.talon.util

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class UserAgentTest {
    @Test
    fun `default user agent identifies app and is not a library default`() {
        assertTrue(DEFAULT_USER_AGENT.isNotBlank())
        assertFalse(DEFAULT_USER_AGENT.startsWith("okhttp/", ignoreCase = true))
        assertFalse(DEFAULT_USER_AGENT.startsWith("Java/", ignoreCase = true))
    }

    @Test
    fun `resolveUserAgent falls back to default when missing or blank`() {
        assertEquals(DEFAULT_USER_AGENT, resolveUserAgent(null))
        assertEquals(DEFAULT_USER_AGENT, resolveUserAgent(""))
        assertEquals(DEFAULT_USER_AGENT, resolveUserAgent("   \t  "))
    }

    @Test
    fun `resolveUserAgent preserves explicit caller user agent`() {
        assertEquals("Talon-UpdateChecker", resolveUserAgent("Talon-UpdateChecker"))
        assertEquals(
            "Mozilla/5.0 (Android; Talon) AppleWebKit/537.36",
            resolveUserAgent("Mozilla/5.0 (Android; Talon) AppleWebKit/537.36"),
        )
    }
}
