package labs.dx.readr.ui.reader

import android.graphics.Bitmap
import android.graphics.RectF
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.hypot
import kotlin.math.max
import kotlinx.coroutines.delay
import labs.dx.core.domain.model.HighlightMode
import labs.dx.core.domain.model.PdfPageInfo
import labs.dx.core.domain.model.PdfPageLayoutDebugInfo
import labs.dx.core.domain.model.PdfPageReadingMode
import labs.dx.core.domain.model.PdfWord
import labs.dx.core.ui.theme.readrGlassFinish

private val MaxDisplayedPageHeight = 4096.dp
private val SelectionColor = Color(0x553D7BFF)
private val HandleColor = Color(0xFF3D7BFF)

/**
 * One document page: the rendered image with the theme applied, the narration highlight,
 * saved highlights and the current text selection.
 *
 * Gestures: tap toggles the reader controls (or opens a highlight), double-tap starts
 * narration at a word, touch and hold on text selects it (drag to extend, then drag the
 * handles), and touch and hold away from text hides the controls while held.
 */
@Composable
internal fun ReaderPage(
    pageIndex: Int,
    currentWord: PdfWord?,
    currentMode: HighlightMode?,
    showResearchDebugOverlay: Boolean,
    enableNarration: Boolean,
    theme: PageTheme,
    sizing: PageSizing,
    annotations: List<ReaderAnnotation>,
    /** Search matches on this page, in page points; [activeSearchRects] is the current match. */
    searchRects: List<RectF> = emptyList(),
    activeSearchRects: List<RectF> = emptyList(),
    selectionActive: Boolean,
    /** Incremented to select all text on this page (from the selection toolbar). */
    selectAllRequest: Int,
    onTap: () -> Unit,
    onPeekChange: (Boolean) -> Unit,
    onSelectionChange: (PageSelection?, settled: Boolean) -> Unit,
    onAnnotationTap: (ReaderAnnotation) -> Unit,
    onWordDoubleTapped: (pageIndex: Int, normalizedTapX: Float, normalizedTapY: Float) -> Unit,
    onListenFromPage: () -> Unit,
    onImageSizeChanged: (IntSize) -> Unit,
    loadPageInfo: suspend () -> PdfPageInfo?,
    loadPageLayoutDebugInfo: suspend () -> PdfPageLayoutDebugInfo?,
    loadBitmap: suspend (Int) -> Bitmap?,
    loadWords: suspend () -> List<PdfWord>,
) {
    var bitmap by remember(pageIndex) { mutableStateOf<Bitmap?>(null) }
    var renderFailed by remember(pageIndex) { mutableStateOf(false) }
    var renderAttempt by remember(pageIndex) { mutableIntStateOf(0) }
    var pageInfo by remember(pageIndex) { mutableStateOf<PdfPageInfo?>(null) }
    var layoutDebugInfo by remember(pageIndex, showResearchDebugOverlay) { mutableStateOf<PdfPageLayoutDebugInfo?>(null) }
    var words by remember(pageIndex) { mutableStateOf<List<PdfWord>>(emptyList()) }
    // Selection as indices into [words]; -1 when nothing is selected.
    var anchor by remember(pageIndex) { mutableIntStateOf(-1) }
    var focus by remember(pageIndex) { mutableIntStateOf(-1) }
    var pageCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }

    LaunchedEffect(pageIndex) { pageInfo = loadPageInfo() }
    LaunchedEffect(pageIndex, showResearchDebugOverlay) {
        layoutDebugInfo = if (showResearchDebugOverlay) loadPageLayoutDebugInfo() else null
    }
    // Words for selection and hit-testing; loaded once the page has stayed on screen briefly.
    LaunchedEffect(pageIndex) {
        delay(300)
        words = runCatching { loadWords() }.getOrDefault(emptyList())
    }
    LaunchedEffect(selectionActive) {
        if (!selectionActive) {
            anchor = -1
            focus = -1
        }
    }

    val onWordTap by rememberUpdatedState(onWordDoubleTapped)
    val onSingleTap by rememberUpdatedState(onTap)
    val onPeek by rememberUpdatedState(onPeekChange)
    val selectionChanged by rememberUpdatedState(onSelectionChange)
    val annotationTapped by rememberUpdatedState(onAnnotationTap)
    val currentAnnotations by rememberUpdatedState(annotations)
    val handleRadius = with(LocalDensity.current) { 9.dp.toPx() }
    val handleTouchRadius = with(LocalDensity.current) { 28.dp.toPx() }

    Column(
        modifier = Modifier
            .then(if (sizing.fillHeight) Modifier.fillMaxSize() else Modifier.fillMaxWidth())
            .padding(horizontal = sizing.horizontalPadding),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        if (sizing.showLabel) Text(
            text = "Page ${pageIndex + 1}",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = 3.dp)
                .readrGlassFinish(MaterialTheme.shapes.small, MaterialTheme.colorScheme.surfaceContainerLow)
                .padding(horizontal = 8.dp, vertical = 1.dp)
        )
        BoxWithConstraints(
            if (sizing.fillHeight) Modifier.fillMaxWidth().weight(1f) else Modifier.fillMaxWidth(),
            contentAlignment = if (sizing.fillHeight) Alignment.Center else Alignment.TopCenter
        ) {
            val info = pageInfo?.takeIf { it.widthPoints > 0 && it.heightPoints > 0 }
            val rendered = bitmap
            val aspectRatio = info?.let { it.widthPoints.toFloat() / it.heightPoints.toFloat() }
                ?: rendered?.let { it.width.toFloat() / it.height.toFloat() }
            val maxPageHeight: Dp = when {
                sizing.fillHeight && maxHeight != Dp.Infinity -> maxHeight
                sizing.maxPageHeight != null -> sizing.maxPageHeight
                else -> MaxDisplayedPageHeight
            }
            val pageWidth = aspectRatio?.let {
                (maxPageHeight * it).coerceIn(minOf(1.dp, maxWidth), maxWidth)
            } ?: maxWidth
            val pageHeight = aspectRatio?.let {
                (pageWidth / it).coerceIn(1.dp, maxPageHeight)
            } ?: 220.dp
            val renderWidth = with(LocalDensity.current) { pageWidth.roundToPx() }
            LaunchedEffect(pageIndex, renderWidth, renderAttempt) {
                if (renderWidth > 0) {
                    renderFailed = false
                    val result = loadBitmap(renderWidth)
                    if (result != null) bitmap = result
                    renderFailed = result == null
                }
            }

            // Page points <-> pixels of this page box.
            fun toPoints(offset: Offset, size: IntSize): Offset? {
                val pageSize = info ?: return null
                if (size.width == 0 || size.height == 0) return null
                return Offset(offset.x / size.width * pageSize.widthPoints, offset.y / size.height * pageSize.heightPoints)
            }
            fun wordAt(point: Offset, exact: Boolean): Int? {
                if (words.isEmpty()) return null
                var best = -1
                var bestDistance = Float.MAX_VALUE
                words.forEachIndexed { index, word ->
                    val box = word.boundingBox
                    val dx = max(0f, max(box.left - point.x, point.x - box.right))
                    // Vertical distance counts more, so dragging along a line stays on it.
                    val dy = max(0f, max(box.top - point.y, point.y - box.bottom)) * 2f
                    val distance = hypot(dx, dy)
                    if (distance < bestDistance) {
                        bestDistance = distance
                        best = index
                    }
                }
                return best.takeIf { it >= 0 && (!exact || bestDistance <= 8f) }
            }
            fun selectedWords(): List<PdfWord> {
                if (anchor < 0 || focus < 0 || words.isEmpty()) return emptyList()
                val from = minOf(anchor, focus).coerceIn(0, words.lastIndex)
                val to = maxOf(anchor, focus).coerceIn(0, words.lastIndex)
                return words.subList(from, to + 1)
            }
            fun reportSelection(settled: Boolean) {
                val selected = selectedWords()
                if (selected.isEmpty()) return
                val pageSize = info ?: return
                selectionChanged(
                    PageSelection(pageIndex, selected) {
                        val coordinates = pageCoordinates?.takeIf { it.isAttached } ?: return@PageSelection null
                        val bounds = RectF(selected.first().boundingBox)
                        selected.forEach { bounds.union(it.boundingBox) }
                        val sx = coordinates.size.width / pageSize.widthPoints.toFloat()
                        val sy = coordinates.size.height / pageSize.heightPoints.toFloat()
                        val topLeft = coordinates.localToWindow(Offset(bounds.left * sx, bounds.top * sy))
                        val bottomRight = coordinates.localToWindow(Offset(bounds.right * sx, bounds.bottom * sy))
                        android.graphics.Rect(
                            topLeft.x.toInt(), topLeft.y.toInt(), bottomRight.x.toInt(), bottomRight.y.toInt()
                        )
                    },
                    settled
                )
            }
            /** Handle positions in page-box pixels: start at the first word's lower left, end at the last word's lower right. */
            fun handlePositions(size: IntSize): Pair<Offset, Offset>? {
                val selected = selectedWords().takeIf { it.isNotEmpty() } ?: return null
                val pageSize = info ?: return null
                val sx = size.width / pageSize.widthPoints.toFloat()
                val sy = size.height / pageSize.heightPoints.toFloat()
                val first = selected.first().boundingBox
                val last = selected.last().boundingBox
                return Offset(first.left * sx, first.bottom * sy) to Offset(last.right * sx, last.bottom * sy)
            }

            LaunchedEffect(selectAllRequest) {
                if (selectAllRequest > 0 && selectionActive && words.isNotEmpty()) {
                    anchor = 0
                    focus = words.lastIndex
                    reportSelection(settled = true)
                }
            }

            val showError = renderFailed && rendered == null
            val canSelect = info != null && rendered != null
            var longPressed by remember { mutableStateOf(false) }
            var selecting by remember { mutableStateOf(false) }
            var peeking by remember { mutableStateOf(false) }
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .width(if (showError) maxWidth else pageWidth)
                    .height(if (showError) 220.dp else pageHeight)
                    .clip(RoundedCornerShape(4.dp))
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(4.dp))
                    .background(if (rendered == null) MaterialTheme.colorScheme.surface else theme.pageColor)
                    .onGloballyPositioned { pageCoordinates = it }
                    // Selection handles: grab them before the list scrolls or a tap registers.
                    .pointerInput(canSelect) {
                        if (!canSelect) return@pointerInput
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                            val (start, end) = handlePositions(size) ?: return@awaitEachGesture
                            val dragStart = (down.position - start).getDistance() <= handleTouchRadius
                            val dragEnd = !dragStart && (down.position - end).getDistance() <= handleTouchRadius
                            if (!dragStart && !dragEnd) return@awaitEachGesture
                            down.consume()
                            // Make the dragged handle the moving end of the selection.
                            val low = minOf(anchor, focus)
                            val high = maxOf(anchor, focus)
                            anchor = if (dragStart) high else low
                            focus = if (dragStart) low else high
                            reportSelection(settled = false)
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (!change.pressed) {
                                    change.consume()
                                    break
                                }
                                // Aim a little above the finger so the text stays visible.
                                val target = change.position - Offset(0f, handleTouchRadius)
                                toPoints(target, size)?.let { point -> wordAt(point, exact = false)?.let { focus = it } }
                                change.consume()
                            }
                            reportSelection(settled = true)
                        }
                    }
                    .pointerInput(canSelect) {
                        detectDragGesturesAfterLongPress(
                            onDragStart = { offset ->
                                longPressed = true
                                val index = toPoints(offset, size)?.let { wordAt(it, exact = true) }
                                if (canSelect && index != null) {
                                    selecting = true
                                    anchor = index
                                    focus = index
                                    reportSelection(settled = false)
                                } else {
                                    peeking = true
                                    onPeek(true)
                                }
                            },
                            onDrag = { change, _ ->
                                if (selecting) {
                                    change.consume()
                                    toPoints(change.position, size)?.let { point ->
                                        wordAt(point, exact = false)?.let { focus = it }
                                    }
                                }
                            },
                            onDragEnd = {
                                if (selecting) reportSelection(settled = true)
                                if (peeking) onPeek(false)
                                selecting = false
                                peeking = false
                            },
                            onDragCancel = {
                                if (selecting) reportSelection(settled = true)
                                if (peeking) onPeek(false)
                                selecting = false
                                peeking = false
                            }
                        )
                    }
                    .pointerInput(info, enableNarration, rendered != null, selectionActive) {
                        val canNarrate = info != null && enableNarration && rendered != null
                        detectTapGestures(
                            onPress = { longPressed = false },
                            onTap = { offset ->
                                if (longPressed) return@detectTapGestures
                                if (selectionActive) {
                                    selectionChanged(null, true)
                                    return@detectTapGestures
                                }
                                val point = toPoints(offset, size)
                                val hit = point?.let { p ->
                                    currentAnnotations.lastOrNull { annotation ->
                                        annotation.rects.any { RectF(it).apply { inset(-2f, -2f) }.contains(p.x, p.y) }
                                    }
                                }
                                if (hit != null) annotationTapped(hit) else onSingleTap()
                            },
                            onDoubleTap = if (!canNarrate) null else { tapOffset ->
                                val normalizedX = tapOffset.x / size.width.toFloat()
                                val normalizedY = tapOffset.y / size.height.toFloat()
                                if (normalizedX in 0f..1f && normalizedY in 0f..1f) {
                                    onWordTap(pageIndex, normalizedX, normalizedY)
                                }
                            }
                        )
                    }
                    .onSizeChanged { onImageSizeChanged(it) }
            ) {
                if (rendered == null) {
                    if (showError) {
                        Column(
                            modifier = Modifier.padding(8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text("Couldn’t display this page")
                            TextButton(onClick = { renderAttempt++ }) { Text("Retry page") }
                        }
                    } else {
                        CircularProgressIndicator(modifier = Modifier.width(28.dp))
                    }
                } else {
                    Image(
                        bitmap = rendered.asImageBitmap(),
                        contentDescription = "Document page ${pageIndex + 1}",
                        modifier = Modifier.fillMaxSize().semantics {
                            if (enableNarration) {
                                customActions = listOf(CustomAccessibilityAction("Listen from this page") {
                                    onListenFromPage()
                                    true
                                })
                            }
                        },
                        contentScale = ContentScale.FillBounds,
                        colorFilter = theme.colorFilter
                    )
                    if (info != null) {
                        val selected = selectedWords()
                        val highlightWord = currentWord?.takeIf { it.pageIndex == pageIndex }
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            val sx = size.width / info.widthPoints.toFloat()
                            val sy = size.height / info.heightPoints.toFloat()
                            fun DrawScope.fill(rect: RectF, color: Color) = drawRect(
                                color = color,
                                topLeft = Offset(rect.left * sx, rect.top * sy),
                                size = Size(rect.width() * sx, rect.height() * sy)
                            )
                            annotations.forEach { annotation ->
                                val color = annotation.color.color.copy(alpha = if (theme.isDark) 0.35f else 0.42f)
                                annotation.rects.forEach { fill(it, color) }
                                if (annotation.note.isNotBlank()) {
                                    // Note marker at the end of the highlight.
                                    val last = annotation.rects.last()
                                    drawCircle(
                                        color = annotation.color.color,
                                        radius = 4.dp.toPx(),
                                        center = Offset(last.right * sx + 5.dp.toPx(), last.top * sy)
                                    )
                                }
                            }
                            if (searchRects.isNotEmpty()) {
                                val soft = if (theme.isDark) Color(0x40FFB74D) else Color(0x4DFF9800)
                                searchRects.forEach { fill(it, soft) }
                            }
                            if (activeSearchRects.isNotEmpty()) {
                                val strong = if (theme.isDark) Color(0x80FFB74D) else Color(0x80FF9800)
                                val outline = if (theme.isDark) Color(0xFFFFB74D) else Color(0xFFE65100)
                                val pad = 1.5.dp.toPx()
                                activeSearchRects.forEach { rect ->
                                    fill(rect, strong)
                                    drawRoundRect(
                                        color = outline,
                                        topLeft = Offset(rect.left * sx - pad, rect.top * sy - pad),
                                        size = Size(rect.width() * sx + pad * 2, rect.height() * sy + pad * 2),
                                        cornerRadius = androidx.compose.ui.geometry.CornerRadius(2.dp.toPx()),
                                        style = androidx.compose.ui.graphics.drawscope.Stroke(1.5.dp.toPx()),
                                    )
                                }
                            }
                            if (highlightWord != null) {
                                fill(
                                    highlightWord.boundingBox,
                                    when {
                                        currentMode != HighlightMode.WORD -> Color(0x617F9AFF)
                                        theme.isDark -> Color(0x66FFCF51)
                                        else -> Color(0x88FFCF51)
                                    }
                                )
                            }
                            if (selected.isNotEmpty()) {
                                selected.lineRects().forEach { fill(it, SelectionColor) }
                                val first = selected.first().boundingBox
                                val last = selected.last().boundingBox
                                drawSelectionHandle(Offset(first.left * sx, first.bottom * sy), handleRadius, left = true)
                                drawSelectionHandle(Offset(last.right * sx, last.bottom * sy), handleRadius, left = false)
                            }
                        }
                    }
                    val debugInfo = layoutDebugInfo
                    if (showResearchDebugOverlay && debugInfo != null) {
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            drawResearchDebugOverlay(debugInfo)
                        }
                    }
                    if (showResearchDebugOverlay) {
                        ResearchDebugBadge(
                            layoutDebugInfo = layoutDebugInfo,
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(12.dp)
                        )
                    }
                }
            }
        }
    }
}

/** A teardrop handle hanging below the selection edge, like the system's text handles. */
private fun DrawScope.drawSelectionHandle(edge: Offset, radius: Float, left: Boolean) {
    val center = Offset(edge.x + if (left) -radius * 0.7f else radius * 0.7f, edge.y + radius)
    drawCircle(HandleColor, radius = radius, center = center)
    drawRect(
        HandleColor,
        topLeft = Offset(if (left) center.x else edge.x, edge.y),
        size = Size(radius * 0.7f, radius)
    )
}

@Composable
private fun ResearchDebugBadge(
    layoutDebugInfo: PdfPageLayoutDebugInfo?,
    modifier: Modifier = Modifier
) {
    val (label, color) = when (layoutDebugInfo?.mode) {
        PdfPageReadingMode.SINGLE_COLUMN -> "Single column" to Color(0xFF394150)
        PdfPageReadingMode.TWO_COLUMNS -> "Two columns" to Color(0xFF234984)
        PdfPageReadingMode.HEADER_THEN_TWO_COLUMNS -> "Header and columns" to Color(0xFF503655)
        null -> "Analyzing page" to Color(0xFF394150)
    }
    Surface(
        modifier = modifier.readrGlassFinish(RoundedCornerShape(8.dp)),
        color = color,
        shape = RoundedCornerShape(8.dp)
    ) {
        Text(
            text = label,
            color = Color.White,
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
        )
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawResearchDebugOverlay(
    info: PdfPageLayoutDebugInfo
) {
    val splitRatio = info.splitRatio
    if (splitRatio != null) {
        val splitX = size.width * splitRatio
        drawLine(
            color = Color(0xFF00BCD4),
            start = Offset(splitX, 0f),
            end = Offset(splitX, size.height),
            strokeWidth = 5.dp.toPx()
        )
        drawRect(
            color = Color(0x2A00BCD4),
            topLeft = Offset(splitX - 18.dp.toPx(), 0f),
            size = Size(36.dp.toPx(), size.height)
        )
    }

    val columnTopRatio = info.columnTopRatio
    if (info.mode == PdfPageReadingMode.HEADER_THEN_TWO_COLUMNS && columnTopRatio != null) {
        val columnTop = size.height * columnTopRatio
        drawLine(
            color = Color(0xFFFF6D00),
            start = Offset(0f, columnTop),
            end = Offset(size.width, columnTop),
            strokeWidth = 5.dp.toPx()
        )
        drawRect(
            color = Color(0x24FF6D00),
            topLeft = Offset(0f, 0f),
            size = Size(size.width, columnTop)
        )
    }
}
