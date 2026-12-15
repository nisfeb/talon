package io.nisfeb.talon.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ChatDensityPresetTest {

    @Test
    fun `density presets are strictly distinct and monotonic from Compact through Comfortable to Cozy`() {
        val compact = ChatDensity.forMode(Density.Compact)
        val comfortable = ChatDensity.forMode(Density.Comfortable)
        val cozy = ChatDensity.forMode(Density.Cozy)

        assertEquals(Density.Compact, compact.mode)
        assertEquals(Density.Comfortable, comfortable.mode)
        assertEquals(Density.Cozy, cozy.mode)

        // Chat list tokens
        assertTrue(compact.listRowVertical < comfortable.listRowVertical && comfortable.listRowVertical < cozy.listRowVertical)
        assertTrue(compact.listAvatarSize < comfortable.listAvatarSize && comfortable.listAvatarSize < cozy.listAvatarSize)
        assertTrue(compact.listRowSpacing < comfortable.listRowSpacing && comfortable.listRowSpacing < cozy.listRowSpacing)
        assertTrue(compact.groupCardAvatarSize < comfortable.groupCardAvatarSize && comfortable.groupCardAvatarSize < cozy.groupCardAvatarSize)
        assertTrue(compact.groupChannelRowVertical < comfortable.groupChannelRowVertical && comfortable.groupChannelRowVertical < cozy.groupChannelRowVertical)
        assertEquals(1, compact.listPreviewMaxLines)
        assertEquals(2, comfortable.listPreviewMaxLines)
        assertEquals(2, cozy.listPreviewMaxLines)

        // Message & bubble tokens
        assertTrue(compact.messageSpacing < comfortable.messageSpacing && comfortable.messageSpacing < cozy.messageSpacing)
        assertTrue(compact.messageHeaderTopPadding < comfortable.messageHeaderTopPadding && comfortable.messageHeaderTopPadding < cozy.messageHeaderTopPadding)
        assertTrue(compact.messageGroupedTopPadding < comfortable.messageGroupedTopPadding && comfortable.messageGroupedTopPadding < cozy.messageGroupedTopPadding)
        assertTrue(compact.messageRowHorizontalGap < comfortable.messageRowHorizontalGap && comfortable.messageRowHorizontalGap < cozy.messageRowHorizontalGap)
        assertTrue(compact.messageAvatarSize < comfortable.messageAvatarSize && comfortable.messageAvatarSize < cozy.messageAvatarSize)
        assertTrue(compact.bubblePadding < comfortable.bubblePadding && comfortable.bubblePadding < cozy.bubblePadding)
        assertTrue(compact.bubbleHorizontalPadding < comfortable.bubbleHorizontalPadding && comfortable.bubbleHorizontalPadding < cozy.bubbleHorizontalPadding)
        assertTrue(compact.bubbleCornerRadius < comfortable.bubbleCornerRadius && comfortable.bubbleCornerRadius < cozy.bubbleCornerRadius)
        assertTrue(compact.chatHorizontalPadding < comfortable.chatHorizontalPadding && comfortable.chatHorizontalPadding < cozy.chatHorizontalPadding)
        assertTrue(compact.chatVerticalPadding < comfortable.chatVerticalPadding && comfortable.chatVerticalPadding < cozy.chatVerticalPadding)
        assertTrue(compact.fontScaleMultiplier < comfortable.fontScaleMultiplier && comfortable.fontScaleMultiplier < cozy.fontScaleMultiplier)

        assertEquals("Dense", compact.subtitle)
        assertEquals("Default", comfortable.subtitle)
        assertEquals("Roomy", cozy.subtitle)
    }

    @Test
    fun `density thumbnail specs visually distinguish message count and geometry`() {
        val compact = densityPreviewSpec(Density.Compact)
        val comfortable = densityPreviewSpec(Density.Comfortable)
        val cozy = densityPreviewSpec(Density.Cozy)

        // Compact fits more miniature messages; Cozy fits fewer with larger chrome.
        assertTrue(compact.visibleItems > comfortable.visibleItems && comfortable.visibleItems > cozy.visibleItems)
        assertTrue(compact.avatarDiameterDp < comfortable.avatarDiameterDp && comfortable.avatarDiameterDp < cozy.avatarDiameterDp)
        assertTrue(compact.rowGapDp < comfortable.rowGapDp && comfortable.rowGapDp < cozy.rowGapDp)
        assertTrue(compact.bubblePadVerticalDp < comfortable.bubblePadVerticalDp && comfortable.bubblePadVerticalDp < cozy.bubblePadVerticalDp)
        assertTrue(compact.bubblePadHorizontalDp < comfortable.bubblePadHorizontalDp && comfortable.bubblePadHorizontalDp < cozy.bubblePadHorizontalDp)
        assertTrue(compact.bubbleCornerDp < comfortable.bubbleCornerDp && comfortable.bubbleCornerDp < cozy.bubbleCornerDp)
        assertTrue(compact.lineHeightDp < comfortable.lineHeightDp && comfortable.lineHeightDp < cozy.lineHeightDp)
        assertTrue(compact.framePaddingDp < comfortable.framePaddingDp && comfortable.framePaddingDp < cozy.framePaddingDp)
    }

    @Test
    fun `preview message templates distinguish Telegram-style bubbles from Slack-style rows`() {
        val bubbles = previewMessagesFor(bubbles = true, count = 3)
        assertEquals(3, bubbles.size)
        assertTrue(bubbles.any { it.mine } && bubbles.any { !it.mine })
        assertTrue(bubbles.filter { it.mine }.none { it.showAvatar }, "outgoing bubbles have no left avatar")

        val rows = previewMessagesFor(bubbles = false, count = 3)
        assertEquals(3, rows.size)
        assertTrue(rows.any { it.mine && it.showAvatar }, "Slack-style rows show avatars for our own turns too")
        assertTrue(rows.any { !it.showAvatar }, "Slack-style rows illustrate grouped continuations")

        assertEquals(1, previewMessagesFor(bubbles = true, count = 0).size, "zero count clamps to at least one item")
    }

    @Test
    fun `chat style options advertise both Telegram-style bubbles and Slack-style rows`() {
        assertEquals(2, CHAT_STYLE_OPTIONS.size)
        val bubbles = CHAT_STYLE_OPTIONS.single { it.bubbles }
        val rows = CHAT_STYLE_OPTIONS.single { !it.bubbles }
        assertEquals("Bubbles", bubbles.title)
        assertEquals("Telegram-style", bubbles.subtitle)
        assertEquals("Rows", rows.title)
        assertEquals("Slack-style", rows.subtitle)
        assertFalse(bubbles.testTag == rows.testTag)
        assertFalse(bubbles.thumbnailTag == rows.thumbnailTag)
    }
}
