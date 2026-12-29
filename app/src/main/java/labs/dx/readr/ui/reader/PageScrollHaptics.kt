package labs.dx.readr.ui.reader

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * A single light tick each time a new page reaches the edge while you scroll. During a fast
 * fling it stays quiet, and the ticks only start once the scroll has slowed down, so it marks the
 * pages you can actually see rather than buzzing through them. Scrolls the app makes itself
 * (following narration, jumping to a page) stay silent. System haptic settings apply.
 */
@Composable
internal fun PageScrollHaptics(state: LazyListState) {
    val view = LocalView.current
    // Pages per second is a poor speed measure for very tall or short pages; px/s against the
    // screen is what you feel. Above this the scroll counts as fast.
    val fastPxPerSecond = with(LocalDensity.current) { 1400.dp.toPx() }
    var userScroll by remember { mutableStateOf(false) }
    var speed by remember { mutableStateOf(0f) }

    // Only scrolls that start with a finger on the page count; the fling that follows does too.
    LaunchedEffect(state) {
        launch {
            state.interactionSource.interactions.collect { interaction ->
                if (interaction is DragInteraction.Start) userScroll = true
            }
        }
        snapshotFlow { state.isScrollInProgress }.collect { scrolling ->
            if (!scrolling) {
                userScroll = false
                speed = 0f
            }
        }
    }

    // Smoothed scroll speed, sampled every frame while scrolling.
    LaunchedEffect(state) {
        snapshotFlow { state.isScrollInProgress }.collectLatest { scrolling ->
            if (!scrolling) return@collectLatest
            var lastPosition = position(state)
            var lastTime = withFrameNanos { it }
            while (true) {
                withFrameNanos { now ->
                    val current = position(state)
                    val seconds = (now - lastTime) / 1_000_000_000f
                    if (seconds > 0f) {
                        val instant = abs(current - lastPosition) / seconds
                        speed = speed * 0.6f + instant * 0.4f
                    }
                    lastPosition = current
                    lastTime = now
                }
            }
        }
    }

    LaunchedEffect(state) {
        var lastTicked = state.firstVisibleItemIndex
        snapshotFlow { state.firstVisibleItemIndex }
            .distinctUntilChanged()
            .collect { index ->
                if (index == lastTicked) return@collect
                lastTicked = index
                if (userScroll && speed < fastPxPerSecond) {
                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                }
            }
    }
}

/** Approximate scroll position in px: whole items above, using the visible items' average size. */
private fun position(state: LazyListState): Float {
    val visible = state.layoutInfo.visibleItemsInfo
    val itemSize = if (visible.isEmpty()) 1f else visible.sumOf { it.size }.toFloat() / visible.size
    return state.firstVisibleItemIndex * itemSize + state.firstVisibleItemScrollOffset
}
