package io.nisfeb.talon.ui

import kotlin.test.Test
import kotlin.test.assertEquals

class ComposerSendStateTest {
    private val bools = listOf(false, true)

    @Test
    fun `all sixteen combinations`() {
        for (busy in bools) for (text in bools) for (images in bools) for (ready in bools) {
            val want = when {
                busy -> SendState.Stop
                ready && (text || images) -> SendState.Send
                else -> SendState.SendDisabled
            }
            assertEquals(want, composerSendState(busy, text, images, ready), "busy=$busy text=$text images=$images ready=$ready")
        }
    }

    @Test
    fun `a run can always be stopped, even when nothing is typed or the node is not ready`() {
        assertEquals(SendState.Stop, composerSendState(busy = true, hasText = false, hasImages = false, ready = false))
    }

    @Test
    fun `a picture alone is enough to send`() {
        assertEquals(SendState.Send, composerSendState(busy = false, hasText = false, hasImages = true, ready = true))
    }

    @Test
    fun `nothing to send is disabled`() {
        assertEquals(SendState.SendDisabled, composerSendState(busy = false, hasText = false, hasImages = false, ready = true))
        assertEquals(SendState.SendDisabled, composerSendState(busy = false, hasText = true, hasImages = false, ready = false))
    }
}
