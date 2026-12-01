package io.nisfeb.talon.urbit

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class OpenTalonLinkRequestsTest {

    @AfterTest
    fun reset() {
        OpenTalonLinkRequests.clear()
    }

    @Test
    fun `cold start links wait in order until drained, and the same link can fire again`() {
        val group = "talon://group/~bus/crew"
        val post = "talon://chat/chat%2F~bus%2Fgeneral?id=170141"
        assertTrue(OpenTalonLinkRequests.enqueue("  $group  "))
        assertTrue(OpenTalonLinkRequests.enqueue(post))
        assertEquals(listOf(group, post), OpenTalonLinkRequests.pending.value)

        assertEquals(listOf(group, post), OpenTalonLinkRequests.takeAll())
        assertEquals(emptyList(), OpenTalonLinkRequests.pending.value)
        assertEquals(emptyList(), OpenTalonLinkRequests.takeAll())

        assertTrue(OpenTalonLinkRequests.enqueue(group))
        assertEquals(listOf(group), OpenTalonLinkRequests.takeAll())
    }

    @Test
    fun `CLI argument extraction keeps only valid talon links`() {
        val args = listOf(
            "--verbose",
            "https://example.com",
            "talon://what/ever",
            "talon://group/~bus/crew",
            "talon://chat/chat%2F~bus%2Fgeneral",
            "talon://chat/~zod?id=",
        )
        assertEquals(
            listOf("talon://group/~bus/crew", "talon://chat/chat%2F~bus%2Fgeneral"),
            OpenTalonLinkRequests.extractTalonUris(args),
        )
        assertFalse(OpenTalonLinkRequests.enqueue("https://example.com"))
        assertFalse(OpenTalonLinkRequests.enqueue("talon://unknown/x"))
        assertEquals(emptyList(), OpenTalonLinkRequests.pending.value)
    }
}
