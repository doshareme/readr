package labs.dx.readr.ui.reader

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.animateTo
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.FlingBehavior
import androidx.compose.foundation.gestures.ScrollScope
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.snapping.SnapPosition
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex

/** How big one page may be drawn. */
internal data class PageSizing(
    /** Centre the page in the space it is given and fit it to that height (paged layout). */
    val fillHeight: Boolean,
    /** Largest page height; null means only the width limits the page. */
    val maxPageHeight: Dp?,
    val horizontalPadding: Dp,
    /** The small "Page N" label above the page; left out when pages fill the whole screen. */
    val showLabel: Boolean = true,
)

/**
 * Lays pages out for the reader's display settings. Every layout is a lazy list, so one
 * [LazyListState] drives scrolling, page jumps and following narration; each list item holds
 * [pagesPerItem] pages side by side.
 *
 * - Scroll: a vertical column. Zoom above 100% widens it and it scrolls sideways with
 *   [horizontalScroll]; pinching changes the zoom.
 * - Pages: a horizontal list that snaps one screen at a time, drawn with a page-turn effect.
 */
@Composable
internal fun ReaderPages(
    pageCount: Int,
    state: LazyListState,
    display: ReaderDisplaySettings,
    pagesPerItem: Int,
    horizontalScroll: ScrollState,
    onZoomChange: (Float) -> Unit,
    onBackgroundTap: () -> Unit,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    /**
     * Pages layout in landscape: pages use the whole screen with the controls over them, and a
     * fling turns exactly one spread (bigger jumps are for the page wheel).
     */
    fullBleed: Boolean = false,
    pageContent: @Composable (pageIndex: Int, sizing: PageSizing) -> Unit
) {
    val itemCount = (pageCount + pagesPerItem - 1) / pagesPerItem
    val zoom = display.zoom
    val horizontalPadding = display.margins.horizontal.dp
    var pinchScale by remember { mutableFloatStateOf(1f) }
    var pinchCentroid by remember { mutableStateOf(Offset.Unspecified) }
    val currentZoom by rememberUpdatedState(zoom)
    val zoomChanged by rememberUpdatedState(onZoomChange)
    val scrolling = display.layout == PageLayout.Continuous
    PageScrollHaptics(state)

    BoxWithConstraints(
        modifier
            .pointerInput(Unit) { detectTapGestures(onTap = { onBackgroundTap() }) }
            .then(
                if (scrolling) Modifier.pointerInput(Unit) {
                    detectPinch(
                        onPinch = { scale, centroid ->
                            pinchScale = (pinchScale * scale).coerceIn(
                                ReaderDisplaySettings.MinZoom / currentZoom,
                                ReaderDisplaySettings.MaxZoom / currentZoom
                            )
                            pinchCentroid = centroid
                        },
                        onEnd = {
                            if (pinchScale != 1f) zoomChanged(snapZoom(currentZoom * pinchScale))
                            pinchScale = 1f
                        }
                    )
                } else Modifier
            )
    ) {
        val viewportWidth = maxWidth
        val pageAreaHeight = (maxHeight - contentPadding.calculateTopPadding() -
            contentPadding.calculateBottomPadding() - PageLabelAllowance).coerceAtLeast(120.dp)
        if (scrolling) {
            val contentWidth = viewportWidth * zoom.coerceAtLeast(1f)
            val sizing = when (display.fit) {
                // Zoom scales the page; above 100% the column gets wider than the screen.
                PageFit.Width -> PageSizing(false, null, horizontalPadding)
                PageFit.Page -> PageSizing(false, pageAreaHeight * zoom, horizontalPadding)
            }
            val widthFraction = if (display.fit == PageFit.Width) zoom.coerceAtMost(1f) else 1f
            LazyColumn(
                flingBehavior = rememberQuickStopFling(),
                state = state,
                modifier = Modifier.fillMaxHeight()
                    .then(if (contentWidth > viewportWidth) Modifier.horizontalScroll(horizontalScroll) else Modifier)
                    .width(contentWidth)
                    .graphicsLayer {
                        scaleX = pinchScale
                        scaleY = pinchScale
                        transformOrigin = if (pinchCentroid.isSpecified && size.width > 0 && size.height > 0) {
                            TransformOrigin(pinchCentroid.x / size.width, pinchCentroid.y / size.height)
                        } else TransformOrigin.Center
                    },
                contentPadding = contentPadding,
                verticalArrangement = Arrangement.spacedBy(display.margins.gap.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                items(count = itemCount, key = { it }) { item ->
                    PageGroup(item, pagesPerItem, pageCount, Modifier.fillMaxWidth(widthFraction)) { page ->
                        pageContent(page, sizing)
                    }
                }
            }
        } else {
            LazyRow(
                state = state,
                modifier = Modifier.fillMaxSize(),
                flingBehavior = if (fullBleed) rememberOneSpreadFling(state)
                else rememberSnapFlingBehavior(state, SnapPosition.Start),
                verticalAlignment = Alignment.CenterVertically
            ) {
                items(count = itemCount, key = { it }) { item ->
                    val flipping = display.pageTurn == PageTurnEffect.Flip
                    val onTop by remember(item, flipping) {
                        derivedStateOf {
                            val layout = state.layoutInfo
                            val info = layout.visibleItemsInfo.firstOrNull { it.index == item }
                            val width = layout.viewportSize.width.toFloat()
                            if (info == null || width <= 0f) return@derivedStateOf false
                            val fraction = (info.offset - layout.viewportStartOffset) / width
                            // Flip: whichever spread holds the turning sheet is drawn above (the
                            // leaving one for the first half of the turn, the arriving one after).
                            // Cover: the leaving page always slides over the next.
                            if (flipping) fraction != 0f && fraction > -0.5f && fraction < 0.5f
                            else fraction < 0f
                        }
                    }
                    Box(
                        Modifier
                            .fillParentMaxSize()
                            .zIndex(if (onTop) 1f else 0f)
                            .pageTurn(state, item, display.pageTurn, dual = pagesPerItem == 2)
                            .padding(
                                top = contentPadding.calculateTopPadding(),
                                bottom = contentPadding.calculateBottomPadding()
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        when (display.fit) {
                            PageFit.Page -> PageGroup(item, pagesPerItem, pageCount, Modifier.fillMaxSize()) { page ->
                                pageContent(page, PageSizing(true, null, horizontalPadding, showLabel = !fullBleed))
                            }
                            // Fit width: the page fills the width and scrolls up and down.
                            PageFit.Width -> Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                                PageGroup(item, pagesPerItem, pageCount, Modifier.fillMaxWidth()) { page ->
                                    pageContent(page, PageSizing(false, null, horizontalPadding, showLabel = !fullBleed))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PageGroup(
    item: Int,
    pagesPerItem: Int,
    pageCount: Int,
    modifier: Modifier,
    content: @Composable (Int) -> Unit
) {
    if (pagesPerItem == 1) {
        Box(modifier, contentAlignment = Alignment.TopCenter) { content(item) }
        return
    }
    Row(modifier, horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        val first = item * 2
        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { content(first) }
        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { if (first + 1 < pageCount) content(first + 1) }
    }
}

/**
 * Page-turn effect for the paged layout, driven by each page's scroll position. Pages are
 * pinned in place and the effect does the moving:
 * - Flip: the page turns around its spine like a book page, revealing the next one beneath.
 *   Two pages side by side turn like an open book (see [spreadFlip]).
 * - Cover: the page slides off over the next one, which rises into place.
 * - Slide: plain sideways scrolling.
 */
@Composable
private fun Modifier.pageTurn(state: LazyListState, item: Int, effect: PageTurnEffect, dual: Boolean): Modifier {
    if (effect == PageTurnEffect.Slide) return this
    if (effect == PageTurnEffect.Flip && dual) return spreadFlip(state, item)
    fun progress(): Pair<Float, Float>? {
        val layout = state.layoutInfo
        val width = layout.viewportSize.width.toFloat().takeIf { it > 0f } ?: return null
        val info = layout.visibleItemsInfo.firstOrNull { it.index == item } ?: return null
        val offset = (info.offset - layout.viewportStartOffset).toFloat()
        return offset to (offset / width).coerceIn(-1f, 1f)
    }
    return graphicsLayer {
        val (offset, fraction) = progress() ?: return@graphicsLayer
        when (effect) {
            PageTurnEffect.Flip -> {
                translationX = -offset
                if (fraction < 0f) {
                    // A single page turns at its left edge; a spread turns at the centre spine.
                    transformOrigin = TransformOrigin(if (dual) 0.5f else 0f, 0.5f)
                    rotationY = fraction * 180f
                    cameraDistance = 14f * density
                    alpha = if (rotationY < -90f) 0f else 1f
                } else {
                    rotationY = 0f
                    alpha = 1f
                }
            }
            PageTurnEffect.Cover -> {
                if (fraction > 0f) {
                    translationX = -offset
                    val scale = 0.92f + 0.08f * (1f - fraction)
                    scaleX = scale
                    scaleY = scale
                } else {
                    translationX = 0f
                    scaleX = 1f
                    scaleY = 1f
                }
            }
            PageTurnEffect.Slide -> Unit
        }
    }.drawWithContent {
        drawContent()
        val (_, fraction) = progress() ?: return@drawWithContent
        // Shade the page underneath, and the turning page as it tilts away from the light.
        val shade = when {
            fraction > 0f -> 0.35f * fraction
            effect == PageTurnEffect.Flip && fraction < 0f -> 0.3f * (-fraction * 2f).coerceAtMost(1f)
            else -> 0f
        }
        if (shade > 0.01f) drawRect(Color.Black.copy(alpha = shade))
    }
}

/** Position of [item] relative to the viewport: pixels, and the fraction of a screen (-1..1). */
private fun pageProgress(state: LazyListState, item: Int): Pair<Float, Float>? {
    val layout = state.layoutInfo
    val width = layout.viewportSize.width.toFloat().takeIf { it > 0f } ?: return null
    val info = layout.visibleItemsInfo.firstOrNull { it.index == item } ?: return null
    val offset = (info.offset - layout.viewportStartOffset).toFloat()
    return offset to (offset / width).coerceIn(-1f, 1f)
}

/**
 * Book-style turn for two pages side by side. Going forward, the left page of the spread stays
 * where it is and the right page folds over the spine; past halfway the back of that sheet is the
 * next spread's left page, which settles onto the left. Going back is the mirror image.
 *
 * Both spreads are pinned in place. The leaving spread ([fraction] < 0) draws its left half and,
 * for the first half of the turn, its right half rotating about the spine. The arriving spread
 * draws its right half (uncovered as the sheet lifts) and, for the second half, its left half
 * rotating down. Each half is drawn from one recording of the spread, so nothing is composed twice.
 */
@Composable
private fun Modifier.spreadFlip(state: LazyListState, item: Int): Modifier {
    val sheet = rememberGraphicsLayer()
    return graphicsLayer {
        val (offset, _) = pageProgress(state, item) ?: return@graphicsLayer
        translationX = -offset
    }.drawWithContent {
        val (_, fraction) = pageProgress(state, item) ?: run { drawContent(); return@drawWithContent }
        if (fraction == 0f || abs(fraction) >= 0.999f) {
            drawContent()
            return@drawWithContent
        }
        val width = size.width
        val height = size.height
        val spine = width / 2f
        val leaving = fraction < 0f
        // The half that lies flat: the leaving spread's left page, the arriving spread's right page.
        val flatLeft = if (leaving) 0f else spine
        clipRect(left = flatLeft, top = 0f, right = flatLeft + spine, bottom = height) {
            this@drawWithContent.drawContent()
        }
        // Shadow cast on the flat page by the sheet above it.
        val flatShade = if (leaving) 0.28f * ((-fraction - 0.5f) * 2f).coerceIn(0f, 1f) else 0.3f * fraction
        if (flatShade > 0.01f) {
            drawRect(Color.Black.copy(alpha = flatShade), topLeft = Offset(flatLeft, 0f), size = Size(spine, height))
        }
        // The turning sheet: 0 to -90 degrees while it is the leaving right page, then 90 to 0 as
        // the arriving left page.
        val angle = fraction * 180f
        val sheetVisible = if (leaving) angle > -90f else angle < 90f
        if (!sheetVisible) return@drawWithContent
        val sheetLeft = if (leaving) spine else 0f
        sheet.record {
            clipRect(left = sheetLeft, top = 0f, right = sheetLeft + spine, bottom = height) {
                this@drawWithContent.drawContent()
            }
        }
        sheet.pivotOffset = Offset(spine, height / 2f)
        sheet.rotationY = angle
        // Farther away for wide spreads, so the near edge doesn't balloon toward the viewer.
        sheet.cameraDistance = 16f * density * (spine / (360.dp.toPx())).coerceAtLeast(1f)
        // Darker as it turns edge-on to the light.
        val tilt = abs(sin(Math.toRadians(angle.toDouble()))).toFloat()
        sheet.colorFilter = if (tilt > 0.02f) {
            ColorFilter.tint(Color.Black.copy(alpha = 0.32f * tilt), BlendMode.SrcAtop)
        } else null
        drawLayer(sheet)
    }
}

/**
 * Fling for the paged layout that moves at most one screen: a flick either way turns to the
 * neighbouring spread, however fast; a slow release settles on whichever spread is nearer.
 */
@Composable
private fun rememberOneSpreadFling(state: LazyListState): FlingBehavior {
    val flickVelocity = with(LocalDensity.current) { 400.dp.toPx() }
    return remember(state, flickVelocity) {
        object : FlingBehavior {
            override suspend fun ScrollScope.performFling(initialVelocity: Float): Float {
                val layout = state.layoutInfo
                val first = layout.visibleItemsInfo.firstOrNull() ?: return initialVelocity
                val width = first.size.takeIf { it > 0 } ?: return initialVelocity
                // How far the list has moved into the next spread, in pixels (0 = resting on `first`).
                val into = layout.viewportStartOffset - first.offset
                val forward = when {
                    initialVelocity > flickVelocity -> true
                    initialVelocity < -flickVelocity -> false
                    else -> into > width / 2
                }
                val last = layout.totalItemsCount - 1
                val target = if (forward) (first.index + 1).coerceAtMost(last) else first.index
                val distance = ((target - first.index) * width - into).toFloat()
                if (distance == 0f) return 0f
                var travelled = 0f
                // A critically damped spring overshoots when it starts faster than stiffness allows
                // for the distance left; cap the speed so the turn lands on the spread, not past it.
                val stiffness = Spring.StiffnessMediumLow
                val maxSpeed = sqrt(stiffness) * abs(distance)
                val velocity = if (initialVelocity * distance > 0f) {
                    initialVelocity.coerceIn(-maxSpeed, maxSpeed)
                } else 0f
                AnimationState(initialValue = 0f, initialVelocity = velocity).animateTo(
                    targetValue = distance,
                    animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = stiffness),
                    sequentialAnimation = false,
                ) {
                    val delta = value - travelled
                    val consumed = scrollBy(delta)
                    travelled += consumed
                    // The list can't move further (its start or end): stop instead of pushing.
                    if (abs(delta - consumed) > 0.5f) cancelAnimation()
                }
                return 0f
            }
        }
    }
}

/** Snaps to 100% when close, so it is easy to get back to the default. */
internal fun snapZoom(zoom: Float): Float {
    val clamped = zoom.coerceIn(ReaderDisplaySettings.MinZoom, ReaderDisplaySettings.MaxZoom)
    return if (kotlin.math.abs(clamped - 1f) < 0.06f) 1f else clamped
}

private val PageLabelAllowance = 24.dp

/** Two-finger pinch only; single-finger drags are left to scrolling. */
private suspend fun PointerInputScope.detectPinch(onPinch: (Float, Offset) -> Unit, onEnd: () -> Unit) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        var pinching = false
        do {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            if (event.changes.count { it.pressed } >= 2) {
                val zoom = event.calculateZoom()
                if (zoom != 1f) {
                    pinching = true
                    onPinch(zoom, event.calculateCentroid(useCurrent = true))
                }
                event.changes.forEach { it.consume() }
            }
        } while (event.changes.any { it.pressed })
        if (pinching) onEnd()
    }
}
