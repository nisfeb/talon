package io.nisfeb.talon.ui

/**
 * Pure decision function for the chat-list auto-scroll heuristic
 * extracted from `DmChatScreen` so it has tests instead of an
 * "I think this works" UI smoke. Three scroll paths:
 *
 *  - **Inbound**: a peer sent us a message; we scroll to the bottom
 *    only if the reader could see the newest message before it came.
 *    Scrolled up at all, they stay where they are and read at their
 *    own pace. "Near the bottom" (12 items) yanked a reader a few
 *    messages up (sneagan, 2026-10-09).
 *  - **Self-send catch-up**: the user hit send; their optimistic
 *    upsert lands and `rows.size` grows past the baseline. We scroll
 *    unconditionally — their message belongs in view regardless of
 *    where they were scrolled.
 *  - **Self-send swap**: the server echoes the message a beat later.
 *    The optimistic row gets reaped and a verified row is inserted
 *    in its place. Net `rows.size` is the same as right after the
 *    catch-up scroll, but `newestId` flips from the optimistic id to
 *    the verified id. LazyColumn doesn't preserve the user's logical
 *    position across that swap, so without a second scroll the
 *    just-verified message ends up below the fold.
 */
data class ScrollDecision(
    val scrollToBottom: Boolean,
    val nextBaseline: Int?,
    /** When the self-send catch-up fired, this is the id of the
     *  optimistic row we're now waiting to swap. The decision
     *  function clears it as soon as the swap is observed. Null
     *  outside that window. */
    val nextPendingSelfSendNewestId: String?,
)

/**
 * @param rowsSize current `rows.size` after the latest emission.
 * @param newestId id of the newest message in `rows`, or null when
 *   the list is empty. Pulled via the existing `newestMessageId`
 *   walker.
 * @param lastNewestId same id from the previous emission. Used to
 *   detect "a new head landed" vs "pagination prepended older rows".
 * @param lastSize `rows.size` from the previous emission.
 * @param sawLastNewest the message that was newest before this
 *   emission ([lastNewestId]) is on screen: the reader is at the
 *   bottom. False for a chat that had none: its first load is the
 *   screen's to place, not an arrival.
 * @param pendingSendBaselineSize size captured at the moment doSend
 *   fired forceBottomTick. Null when no self-send is pending.
 * @param pendingSelfSendNewestId id of the optimistic row from the
 *   most recent catch-up scroll, or null. Set by the catch-up
 *   branch; the decision function clears it on the swap.
 */
fun decideAutoScroll(
    rowsSize: Int,
    newestId: String?,
    lastNewestId: String?,
    lastSize: Int,
    sawLastNewest: Boolean,
    pendingSendBaselineSize: Int?,
    pendingSelfSendNewestId: String?,
    /** The screen is still placing the reader (at the "New" divider, or
     *  at the bottom): newer rows are the first load, not an arrival, and
     *  do not take them to the bottom. A send still does. */
    holdInbound: Boolean = false,
): ScrollDecision {
    // Self-send catch-up: when our optimistic upsert has landed (rows
    // grew past the baseline), scroll regardless of position — the
    // user explicitly hit send. Snapshot the newest id so the swap
    // branch below can detect when the server-echoed verified row
    // takes its place.
    if (pendingSendBaselineSize != null && rowsSize > pendingSendBaselineSize) {
        return ScrollDecision(
            scrollToBottom = true,
            nextBaseline = null,
            nextPendingSelfSendNewestId = newestId,
        )
    }
    // Self-send swap: the verified row replaced the optimistic. Same
    // visible content, but LazyColumn's reverseLayout doesn't pin the
    // logical "newest" across an id change, so the just-confirmed row
    // ends up below the fold. Snap to bottom and clear the marker.
    if (pendingSelfSendNewestId != null &&
        newestId != null &&
        newestId != pendingSelfSendNewestId
    ) {
        return ScrollDecision(
            scrollToBottom = true,
            nextBaseline = null,
            nextPendingSelfSendNewestId = null,
        )
    }
    // Inbound: only when a NEW newest landed AND the reader was at
    // the bottom. The size guard catches pagination prepends (newer
    // existing message at the same position with more rows behind it).
    val gotNewerHead = newestId != null &&
        newestId != lastNewestId &&
        rowsSize > lastSize
    val shouldScroll = gotNewerHead && sawLastNewest && !holdInbound
    return ScrollDecision(
        scrollToBottom = shouldScroll,
        nextBaseline = pendingSendBaselineSize,
        nextPendingSelfSendNewestId = pendingSelfSendNewestId,
    )
}

/**
 * Whether the reader could see [lastNewestId], the newest message before
 * [inserted] rows came, so a new one may follow it into view. Anywhere
 * further up, it does not move them (sneagan, 2026-10-09).
 *
 * No previous newest is the chat's first load, never an arrival:
 * counted as "at the bottom", it pulled a reader a jump had just placed
 * at an old post back down (1.8.13). After that both readings must agree:
 * the scroll position, which a jump moves at once (no further up than
 * the rows that just came), and [visibleKeys], the last frame's layout.
 */
fun readerAtNewest(lastNewestId: String?, firstVisibleItemIndex: Int, inserted: Int, visibleKeys: List<Any>): Boolean =
    lastNewestId != null && firstVisibleItemIndex <= inserted && lastNewestId in visibleKeys

/**
 * Scroll delta for `LazyListState.scrollBy` that places the "New" divider's
 * top edge at the top of the list's content area (below [afterContentPadding])
 * under `reverseLayout = true`.
 *
 * Under `reverseLayout = true`, item offsets grow upward from the bottom edge
 * toward [viewportEndOffset] (the clipped top edge of the list). An item's top
 * edge sits at `dividerOffset + dividerSize`, and the top of the padded content
 * area sits at `viewportEndOffset - afterContentPadding`.
 *
 * Returns a negative delta (scroll toward index 0, moving the divider up) when
 * the divider is below the target, a positive delta (scroll toward older rows,
 * moving the divider down) when it has been pushed past the top, and `0f` when
 * it is already aligned.
 */
fun dividerScrollDelta(
    dividerOffset: Int,
    dividerSize: Int,
    viewportEndOffset: Int,
    afterContentPadding: Int,
): Float {
    val targetTop = viewportEndOffset - afterContentPadding
    val currentTop = dividerOffset + dividerSize
    return (currentTop - targetTop).toFloat()
}

/**
 * Whether the "New" divider has been pushed past the top of the list's content
 * area (partially clipped or scrolled completely off the top) while the reader
 * has not moved the list.
 */
fun dividerPushedAboveTop(
    dividerOffset: Int?,
    dividerSize: Int,
    dividerReverseIndex: Int,
    topVisibleIndex: Int,
    viewportEndOffset: Int,
    afterContentPadding: Int,
): Boolean {
    if (dividerOffset != null) {
        return dividerScrollDelta(dividerOffset, dividerSize, viewportEndOffset, afterContentPadding) > 0f
    }
    return topVisibleIndex >= 0 && dividerReverseIndex > topVisibleIndex
}
