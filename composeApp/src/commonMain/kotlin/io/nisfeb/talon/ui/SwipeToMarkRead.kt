package io.nisfeb.talon.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Done
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Whether list rows accept a leftward touch swipe to mark read. On by
 * default on touch platforms (Android, iOS) and off on desktop so mouse
 * clicks with drift are never eaten; tests can provide true on JVM.
 */
val LocalSwipeMarkReadEnabled = staticCompositionLocalOf { isTouchSwipeNavSupported }

/** Pure decision: whether a leftward drag [offsetPx] has crossed the mark-read threshold. */
internal fun swipeReadCommits(offsetPx: Float, thresholdPx: Float): Boolean =
    thresholdPx > 0f && offsetPx <= -thresholdPx

private val SWIPE_READ_THRESHOLD = 64.dp
private val SWIPE_READ_MAX = 112.dp

/**
 * Wraps a list row so swiping left past the threshold marks it read, then
 * snaps smoothly back to rest. Uses [leftwardDrag] so vertical list scrolls
 * and rightward drawer/back swipes stay untouched.
 */
@Composable
fun SwipeToMarkRead(
    key: Any?,
    enabled: Boolean,
    surfaceColor: Color,
    onMarkRead: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    if (!LocalSwipeMarkReadEnabled.current) {
        Box(modifier = modifier.fillMaxWidth()) { content() }
        return
    }
    val density = LocalDensity.current
    val thresholdPx = with(density) { SWIPE_READ_THRESHOLD.toPx() }
    val maxPx = with(density) { SWIPE_READ_MAX.toPx() }
    var dragging by remember(key) { mutableStateOf(false) }
    var dragX by remember(key) { mutableFloatStateOf(0f) }
    val snapX = remember(key) { Animatable(0f) }
    var snapJob by remember(key) { mutableStateOf<Job?>(null) }
    var armedHaptic by remember(key) { mutableStateOf(false) }
    val latestMarkRead by rememberUpdatedState(onMarkRead)
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current

    fun snapBackFrom(endX: Float) {
        snapJob?.cancel()
        // UNDISPATCHED runs snapTo(endX) synchronously before dragging flips
        // false, preventing a 1-frame jump to 0f before the return animation.
        snapJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            snapX.snapTo(endX)
            dragging = false
            dragX = 0f
            snapX.animateTo(0f, tween(180))
        }
    }

    LaunchedEffect(enabled) {
        if (!enabled && dragging) {
            armedHaptic = false
            snapBackFrom(dragX)
        }
    }

    // Keep the outer Box structure stable when `enabled` toggles (for instance
    // right after a swipe commits and drops unread to 0) so the return
    // animation finishes smoothly and `content()` is not torn down.
    val dragMod = if (enabled) {
        Modifier.leftwardDrag(
            key = key,
            onDrag = { dx ->
                if (!dragging) {
                    snapJob?.cancel()
                    snapJob = null
                    dragging = true
                    dragX = snapX.value
                }
                val next = (dragX + dx).coerceIn(-maxPx, 0f)
                dragX = next
                val crossed = swipeReadCommits(next, thresholdPx)
                if (crossed && !armedHaptic) {
                    armedHaptic = true
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                } else if (!crossed && armedHaptic) {
                    armedHaptic = false
                }
            },
            onEnd = {
                val endX = dragX
                armedHaptic = false
                val commit = swipeReadCommits(endX, thresholdPx)
                snapBackFrom(endX)
                if (commit) latestMarkRead()
            },
            onCancel = {
                val endX = dragX
                armedHaptic = false
                snapBackFrom(endX)
            },
        )
    } else {
        Modifier
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .clipToBounds()
            .then(dragMod),
    ) {
        val offset = if (dragging) dragX else snapX.value
        if (offset < -1f) {
            val armed = swipeReadCommits(offset, thresholdPx)
            val bg = if (armed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant
            val fg = if (armed) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .background(bg)
                    .padding(horizontal = 20.dp),
                contentAlignment = Alignment.CenterEnd,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Done,
                        contentDescription = null,
                        tint = fg,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = "Mark read",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = fg,
                    )
                }
            }
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .graphicsLayer { translationX = offset }
                .background(surfaceColor),
        ) {
            content()
        }
    }
}
