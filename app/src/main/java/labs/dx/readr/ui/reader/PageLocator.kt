package labs.dx.readr.ui.reader

import android.os.Build
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.view.accessibility.AccessibilityManager
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterIsInstance

/**
 * A page wheel on the right edge: a short column of horizontal marks, one per page (or per
 * two-page spread), the current one in the centre at full strength and up to two either side in
 * equal steps fainter. It turns continuously with the document and follows the finger 1:1 when
 * dragged, ticking once per page. It appears when you scroll with your finger (not when narration
 * moves the page) and slips away shortly after; while hidden it takes no touches and leaves the
 * back gesture alone.
 *
 * [position] is the fractional unit at the top of the view, read only while drawing, so scrolling
 * redraws the wheel without recomposing anything.
 */
@Composable
internal fun PageLocator(
    unitCount: Int,
    position: () -> Float,
    label: (Int) -> String,
    listInteractions: InteractionSource,
    documentMoving: Boolean,
    darkPage: Boolean,
    onScrollToUnit: (unit: Int, animate: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (unitCount < 2) return
    val view = LocalView.current
    val context = LocalContext.current
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val currentPosition by rememberUpdatedState(position)
    val scrollTo by rememberUpdatedState(onScrollToUnit)
    val labelFor by rememberUpdatedState(label)
    val ink = if (darkPage) Color(0xFFE8E4DE) else Color(0xFF1C1B1F)
    val accent = MaterialTheme.colorScheme.primary
    val pill = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.92f)
    val pillText = MaterialTheme.colorScheme.onSurface
    val labelStyle = remember(pillText) {
        TextStyle(color = pillText, fontSize = 12.sp, fontWeight = FontWeight.Medium, fontFeatureSettings = "tnum")
    }
    val animationsOn = remember(context) {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
    }
    val talkBack = remember(context) {
        (context.getSystemService(AccessibilityManager::class.java))?.isTouchExplorationEnabled == true
    }

    var dragging by remember { mutableStateOf(false) }
    // While dragging, the wheel shows the finger's position, not the list's.
    var dragPosition by remember { mutableFloatStateOf(0f) }
    var fingerScroll by remember { mutableStateOf(false) }
    var shown by remember { mutableStateOf(talkBack) }

    // Only scrolls started by a finger on the page count; narration's own scrolling does not.
    LaunchedEffect(listInteractions) {
        listInteractions.interactions.filterIsInstance<DragInteraction.Start>().collect { fingerScroll = true }
    }
    LaunchedEffect(documentMoving) { if (!documentMoving) fingerScroll = false }

    // A brief appearance when the document opens, so the wheel can be found.
    LaunchedEffect(Unit) {
        shown = true
        delay(1200)
        if (!dragging && !fingerScroll) shown = talkBack
    }
    var releasedAt by remember { mutableStateOf(0L) }
    LaunchedEffect(fingerScroll && documentMoving, dragging) {
        when {
            dragging -> shown = true
            fingerScroll && documentMoving -> {
                delay(100) // a nudge or tap does not flash it
                shown = true
            }
            shown && !talkBack -> {
                delay(if (System.currentTimeMillis() - releasedAt < 500) 2500 else 1500)
                shown = false
            }
        }
    }

    val visibility = remember { Animatable(if (talkBack) 1f else 0f) }
    LaunchedEffect(shown) {
        if (shown) visibility.animateTo(1f, tween(150, easing = LinearOutSlowInEasing))
        else visibility.animateTo(0f, tween(260, easing = FastOutLinearInEasing))
    }
    val grip = remember { Animatable(0f) }
    LaunchedEffect(dragging) {
        grip.animateTo(
            if (dragging) 1f else 0f,
            spring(Spring.DampingRatioNoBouncy, if (dragging) Spring.StiffnessMedium else Spring.StiffnessMediumLow)
        )
    }
    val interactive = visibility.value > 0.5f

    val rowHeight = with(density) { RowHeight.toPx() }
    val labels = remember(measurer, labelStyle) { HashMap<Int, TextLayoutResult>() }
    // Draw-phase memory for spotting fling speed; not state, so it never recomposes.
    val motion = remember { FlingMeter() }

    val lastTick = remember { longArrayOf(0L) }
    fun tick(unit: Int, fast: Boolean) {
        val now = System.currentTimeMillis()
        val atEnd = unit == 0 || unit == unitCount - 1
        if (!atEnd && now - lastTick[0] < 35) return
        if (fast && !atEnd && unit % 10 != 0) return
        lastTick[0] = now
        val effect = when {
            atEnd && Build.VERSION.SDK_INT >= 30 -> HapticFeedbackConstants.GESTURE_END
            atEnd -> HapticFeedbackConstants.CONTEXT_CLICK
            Build.VERSION.SDK_INT >= 34 -> HapticFeedbackConstants.SEGMENT_FREQUENT_TICK
            else -> HapticFeedbackConstants.CLOCK_TICK
        }
        view.performHapticFeedback(effect)
    }

    Canvas(
        modifier = modifier
            .size(width = 48.dp, height = 180.dp)
            .then(if (interactive) Modifier.systemGestureExclusion() else Modifier)
            .graphicsLayer {
                alpha = visibility.value
                translationX = if (animationsOn) (1f - visibility.value) * 6.dp.toPx() else 0f
            }
            .semantics {
                val unit = currentPosition().roundToInt().coerceIn(0, unitCount - 1)
                contentDescription = "Page ${labelFor(unit)}"
                progressBarRangeInfo = ProgressBarRangeInfo(unit.toFloat(), 0f..(unitCount - 1).toFloat(), unitCount - 2)
                setProgress { target ->
                    scrollTo(target.roundToInt().coerceIn(0, unitCount - 1), false); true
                }
            }
            .then(
                if (!interactive) Modifier else Modifier
                    .pointerInput(unitCount) {
                        var lastUnit = 0
                        var lastTime = 0L
                        var speed = 0f // dp per second, smoothed
                        detectVerticalDragGestures(
                            onDragStart = {
                                dragging = true
                                dragPosition = currentPosition().roundToInt().toFloat()
                                lastUnit = dragPosition.toInt()
                                lastTime = System.currentTimeMillis()
                                speed = 0f
                            },
                            onDragEnd = {
                                dragging = false
                                releasedAt = System.currentTimeMillis()
                            },
                            onDragCancel = { dragging = false },
                        ) { change, amount ->
                            change.consume()
                            val now = System.currentTimeMillis()
                            val amountDp = amount / density.density
                            val seconds = ((now - lastTime).coerceAtLeast(1)) / 1000f
                            speed = speed * 0.7f + abs(amountDp) / seconds * 0.3f
                            lastTime = now
                            // 12 dp per page when careful, down to 1 dp per page when flicking.
                            val dpPerUnit = when {
                                speed <= 300f -> 12f
                                speed >= 1500f -> 1f
                                else -> 12f - (speed - 300f) / 1200f * 11f
                            }
                            // Pushing the wheel up brings later pages to the centre, like scrolling.
                            dragPosition = (dragPosition - amountDp / dpPerUnit).coerceIn(0f, (unitCount - 1).toFloat())
                            val unit = dragPosition.roundToInt()
                            if (unit != lastUnit) {
                                lastUnit = unit
                                tick(unit, fast = speed > 600f)
                                scrollTo(unit, false)
                            }
                        }
                    }
                    .pointerInput(unitCount) {
                        // Rows are too small to aim at; above the centre goes back, below goes on.
                        detectTapGestures { tap ->
                            val step = if (tap.y < size.height / 2f) -1 else 1
                            val target = (currentPosition().roundToInt() + step).coerceIn(0, unitCount - 1)
                            tick(target, fast = false)
                            scrollTo(target, true)
                        }
                    }
            )
    ) {
        if (visibility.value <= 0f) return@Canvas
        val g = grip.value
        val listPos = currentPosition().coerceIn(0f, (unitCount - 1).toFloat())
        var pos = if (dragging) dragPosition else listPos
        // In a fast fling, moving marks strobe; hold them still until it slows (blended back).
        val calm = motion.calmness(pos)
        val restingOffset = pos - pos.roundToInt()
        pos -= restingOffset * (1f - calm)

        val centerY = size.height / 2f
        val right = size.width - 8.dp.toPx()
        val stroke = 2.dp.toPx()
        val first = floor(pos).toInt() - 3
        for (unit in first..first + 6) {
            if (unit !in 0 until unitCount) continue
            val distance = unit - pos
            val d = abs(distance)
            if (d >= FadeOut) continue
            // Equal steps: 1.0, 0.6, 0.3 — then gone by 2.6.
            val alpha = if (d <= 2f) 1f - d * 0.35f else 0.3f * (FadeOut - d) / (FadeOut - 2f)
            val smooth = smoothstep((0.5f - d).coerceIn(0f, 0.5f) / 0.5f)
            val length = (18f - 4f * d.coerceAtMost(2f)).dp.toPx() + smooth * g * 4.dp.toPx()
            val y = centerY + distance * rowHeight
            drawLine(
                color = lerp(ink, accent, smooth * g),
                start = Offset(right - length, y),
                end = Offset(right, y),
                strokeWidth = stroke,
                cap = StrokeCap.Round,
                alpha = alpha * 0.9f,
            )
        }

        // One label, only while dragging, in a pill at a fixed place beside the centre.
        if (g > 0.01f) {
            val unit = pos.roundToInt().coerceIn(0, unitCount - 1)
            val text = labels.getOrPut(unit) { measurer.measure(labelFor(unit), labelStyle) }
            val padX = 8.dp.toPx()
            val pillHeight = 20.dp.toPx()
            val pillWidth = text.size.width + padX * 2
            val pillLeft = right - 26.dp.toPx() - pillWidth
            drawRoundRect(
                color = pill,
                topLeft = Offset(pillLeft, centerY - pillHeight / 2f),
                size = Size(pillWidth, pillHeight),
                cornerRadius = CornerRadius(pillHeight / 2f),
                alpha = g,
            )
            drawText(text, topLeft = Offset(pillLeft + padX, centerY - text.size.height / 2f), alpha = g)
        }
    }
}

/** Measures how fast the wheel turns between frames; 1 = calm, 0 = flinging. */
private class FlingMeter {
    private var lastPos = Float.NaN
    private var lastTime = 0L
    private var calm = 1f

    fun calmness(pos: Float): Float {
        val now = System.nanoTime()
        if (!lastPos.isNaN() && now > lastTime) {
            val frames = (now - lastTime) / 16_666_667f
            val perFrame = abs(pos - lastPos) / frames.coerceAtLeast(1f)
            val target = if (perFrame > 0.4f) 0f else 1f
            // About 120 ms to settle back to continuous motion.
            val step = (frames * 16.7f / 120f).coerceIn(0f, 1f)
            calm += (target - calm) * step
        }
        lastPos = pos
        lastTime = now
        return calm
    }
}

private fun smoothstep(x: Float) = x * x * (3f - 2f * x)

private val RowHeight = 14.dp
/** Units this far from the centre have faded out: two equal steps either side, then gone. */
private const val FadeOut = 2.6f
