package io.nisfeb.talon.ui

import okio.Path.Companion.toPath
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ProvidedValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Three density modes for the message-list surfaces. The user picks
 * one in Settings and the chat list / message rows / thread rows
 * retune their padding + inter-row spacing accordingly. "Comfortable"
 * matches the current values — existing users see no change unless
 * they opt into Compact (denser, more rows on screen) or Cozy
 * (looser, easier to scan).
 *
 * Stored per-device (not synced) — matches accentSettings /
 * hideComposerButtons. A future rc could add a %settings bucket if
 * users ask for cross-device parity.
 */
enum class Density { Compact, Comfortable, Cozy }

/**
 * Resolved spacing and sizing tokens for the active density preset.
 * Lives in a CompositionLocal so every chat-list, message, bubble, and
 * thread composable can opt in via `LocalChatDensity.current` without
 * plumbing the enum through every call site.
 *
 * The three presets are tuned to feel unmistakably different across
 * both Bubbles (Telegram-style) and Rows (Slack-style) layouts as well
 * as the conversation list:
 * - [Compact]: tight spacing, small avatars, thin bubble chrome, single-line
 *   chat-list previews, and 0.90x text scale.
 * - [Comfortable]: balanced default matching the classic Talon rhythm.
 * - [Cozy]: generous breathing room, larger avatars, pillowy bubbles,
 *   and 1.12x text scale.
 */
data class ChatDensity(
    val mode: Density,
    /** Vertical padding above + below a chat-list row (DM / channel / group card). */
    val listRowVertical: Dp,
    /** Inter-row spacing between adjacent messages in a chat or thread list. */
    val messageSpacing: Dp,
    /** Vertical padding inside a message bubble (around its text content). */
    val bubblePadding: Dp,
    /** Avatar size in chat-list rows. */
    val listAvatarSize: Dp,
    /** Multiplier applied to the app's `LocalDensity.fontScale` so
     *  text + icons sized in `sp` scale across the whole app. 1.0 =
     *  current size; <1.0 shrinks; >1.0 grows. The Comfortable value
     *  is exactly 1.0 so existing users see no change unless they
     *  pick a different mode. */
    val fontScaleMultiplier: Float,
    /** Horizontal padding inside a message bubble. */
    val bubbleHorizontalPadding: Dp = 12.dp,
    /** Corner radius of a message bubble (the sender tail scales proportionally). */
    val bubbleCornerRadius: Dp = 18.dp,
    /** Top padding on the first message of a sender's run (bubbles and rows). */
    val messageHeaderTopPadding: Dp = 10.dp,
    /** Top padding on a continuation message from the same sender. */
    val messageGroupedTopPadding: Dp = 2.dp,
    /** Horizontal gap between a message avatar and the message body/bubble. */
    val messageRowHorizontalGap: Dp = 10.dp,
    /** Avatar diameter beside messages in chats and threads. */
    val messageAvatarSize: Dp = 36.dp,
    /** Horizontal content padding on the chat and thread message lists. */
    val chatHorizontalPadding: Dp = 16.dp,
    /** Vertical content padding on the chat and thread message lists. */
    val chatVerticalPadding: Dp = 8.dp,
    /** Max preview lines shown under a conversation row in the chat list. */
    val listPreviewMaxLines: Int = 2,
    /** Horizontal gap between the avatar and text column in chat-list rows. */
    val listRowSpacing: Dp = 12.dp,
    /** Avatar size on a group card in the chat list. */
    val groupCardAvatarSize: Dp = 50.dp,
    /** Vertical padding on an expanded group's channel rows. */
    val groupChannelRowVertical: Dp = 8.dp,
) {
    /** Short human-readable descriptor shown under the preset title in Settings. */
    val subtitle: String
        get() = when (mode) {
            Density.Compact -> "Dense"
            Density.Comfortable -> "Default"
            Density.Cozy -> "Roomy"
        }

    companion object {
        val Compact = ChatDensity(
            mode = Density.Compact,
            listRowVertical = 4.dp,
            messageSpacing = 1.dp,
            bubblePadding = 4.dp,
            listAvatarSize = 32.dp,
            fontScaleMultiplier = 0.90f,
            bubbleHorizontalPadding = 9.dp,
            bubbleCornerRadius = 14.dp,
            messageHeaderTopPadding = 4.dp,
            messageGroupedTopPadding = 0.dp,
            messageRowHorizontalGap = 6.dp,
            messageAvatarSize = 26.dp,
            chatHorizontalPadding = 10.dp,
            chatVerticalPadding = 4.dp,
            listPreviewMaxLines = 1,
            listRowSpacing = 10.dp,
            groupCardAvatarSize = 38.dp,
            groupChannelRowVertical = 4.dp,
        )
        val Comfortable = ChatDensity(
            mode = Density.Comfortable,
            listRowVertical = 10.dp,
            messageSpacing = 6.dp,
            bubblePadding = 7.dp,
            listAvatarSize = 44.dp,
            fontScaleMultiplier = 1.0f,
            bubbleHorizontalPadding = 12.dp,
            bubbleCornerRadius = 18.dp,
            messageHeaderTopPadding = 10.dp,
            messageGroupedTopPadding = 2.dp,
            messageRowHorizontalGap = 10.dp,
            messageAvatarSize = 36.dp,
            chatHorizontalPadding = 16.dp,
            chatVerticalPadding = 8.dp,
            listPreviewMaxLines = 2,
            listRowSpacing = 12.dp,
            groupCardAvatarSize = 50.dp,
            groupChannelRowVertical = 8.dp,
        )
        val Cozy = ChatDensity(
            mode = Density.Cozy,
            listRowVertical = 16.dp,
            messageSpacing = 14.dp,
            bubblePadding = 11.dp,
            listAvatarSize = 54.dp,
            fontScaleMultiplier = 1.12f,
            bubbleHorizontalPadding = 16.dp,
            bubbleCornerRadius = 22.dp,
            messageHeaderTopPadding = 18.dp,
            messageGroupedTopPadding = 5.dp,
            messageRowHorizontalGap = 14.dp,
            messageAvatarSize = 44.dp,
            chatHorizontalPadding = 20.dp,
            chatVerticalPadding = 12.dp,
            listPreviewMaxLines = 2,
            listRowSpacing = 14.dp,
            groupCardAvatarSize = 58.dp,
            groupChannelRowVertical = 12.dp,
        )

        fun forMode(mode: Density): ChatDensity = when (mode) {
            Density.Compact -> Compact
            Density.Comfortable -> Comfortable
            Density.Cozy -> Cozy
        }
    }
}

/** Composition-local for the active density. Default is Comfortable so
 *  a screen rendered without an explicit provider (tests, isolated
 *  previews) gets the existing layout. App.kt provides the real value
 *  via `CompositionLocalProvider`. */
val LocalChatDensity = staticCompositionLocalOf { ChatDensity.Comfortable }

/**
 * What the density setting provides, for a shell's root provider: the
 * spacing rows read ([LocalChatDensity]), and [LocalDensity] scaled by
 * [scaledDensity]. One function for both shells; the Android one
 * provided neither, and the setting did nothing there.
 */
@Composable
fun chatDensityLocals(uiSettings: UiSettings): Array<ProvidedValue<*>> {
    val mode by uiSettings.density.collectAsState()
    val userFontScale by uiSettings.fontScale.collectAsState()
    val chat = ChatDensity.forMode(mode)
    val base = LocalDensity.current
    val scaled = remember(base, chat, userFontScale) { scaledDensity(base, chat, userFontScale, isWholeWindowZoom) }
    // How conversations draw their messages, for the screens that have no
    // settings of their own to read it from (a thread).
    val bubbles by uiSettings.chatBubbles.collectAsState()
    val image by uiSettings.chatBackgroundImage.collectAsState()
    val look = remember(bubbles, image) { chatLookOf(bubbles, image) }
    return arrayOf(LocalChatDensity provides chat, LocalDensity provides scaled, LocalChatLook provides look)
}

/** The look the two settings make: a picture only behind bubbles. Rows draw on the page. */
fun chatLookOf(bubbles: Boolean, image: String): ChatLook =
    ChatLook(bubbles, image.takeIf { bubbles && it.isNotEmpty() }?.toPath())

/**
 * [base] with the preset's text scale and the user's own [userScale].
 * Where [wholeWindow], the user's scale zooms everything: icons, gaps
 * and boxes grow with the text, so nothing outgrows its icon or wraps
 * in a box that stayed put. Elsewhere it scales text alone. The preset
 * is chat spacing, never zoom, so it only ever touches text.
 */
internal fun scaledDensity(
    base: androidx.compose.ui.unit.Density,
    chat: ChatDensity,
    userScale: Float,
    wholeWindow: Boolean,
): androidx.compose.ui.unit.Density = androidx.compose.ui.unit.Density(
    density = base.density * (if (wholeWindow) userScale else 1f),
    fontScale = base.fontScale * chat.fontScaleMultiplier * (if (wholeWindow) 1f else userScale),
)
