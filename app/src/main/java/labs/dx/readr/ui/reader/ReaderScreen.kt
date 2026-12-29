package labs.dx.readr.ui.reader

import android.Manifest
import android.app.Activity
import android.os.Build
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.clickable
import kotlinx.coroutines.delay
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.layout.height
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.background
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Slider
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.gestures.animateScrollBy
import android.content.pm.ActivityInfo
import android.view.WindowManager
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.focusable
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.KeyEventType
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntSize
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.NavigateBefore
import androidx.compose.material.icons.automirrored.outlined.NavigateNext
import androidx.compose.material.icons.outlined.CenterFocusStrong
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import labs.dx.core.domain.model.DocumentFormat
import labs.dx.core.domain.model.PlaybackState
import labs.dx.core.domain.model.ReaderError
import labs.dx.core.ui.theme.GlassSurface
import labs.dx.core.ui.theme.ReadrGlassBackdropHost
import labs.dx.core.ui.theme.readrGlassFinish
import labs.dx.core.ui.theme.readrTextFieldColors
import labs.dx.readr.BuildConfig
import labs.dx.readr.ui.components.ReadrAlertDialog
import labs.dx.readr.ui.components.ReadrDropdownMenu

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReaderScreen(
    onNavigateBack: () -> Unit,
    /** Zero-based page to open at instead of the saved position (from a readr:// link). */
    startPage: Int? = null,
    viewModel: ReaderViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val snackbar = remember { SnackbarHostState() }
    val imageSizes = remember { mutableStateMapOf<Int, IntSize>() }
    val context = LocalContext.current
    val view = LocalView.current
    val horizontalScroll = rememberScrollState()
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    var askedForNotifications by rememberSaveable { mutableStateOf(false) }
    val phononModelPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) viewModel.importPhononModel(uri)
    }
    var panel by rememberSaveable { mutableStateOf<ReaderPanel?>(null) }
    var showPageJump by rememberSaveable { mutableStateOf(false) }
    val search by viewModel.search.collectAsStateWithLifecycle()
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var searchCurrent by rememberSaveable { mutableIntStateOf(-1) }
    var showSearchResults by remember { mutableStateOf(true) }
    var restoredPosition by rememberSaveable { mutableStateOf(false) }
    var followPlayback by rememberSaveable { mutableStateOf(true) }
    var requestedPage by rememberSaveable { mutableStateOf<Int?>(null) }
    var dockHeightPx by remember { mutableIntStateOf(0) }
    var headerHeightPx by remember { mutableIntStateOf(0) }
    val beingDragged by listState.interactionSource.collectIsDraggedAsState()
    val display = state.display
    // Controls (top bar, playback dock, system bars) hide while reading; a tap brings them back.
    var controlsVisible by rememberSaveable { mutableStateOf(true) }
    var peeking by remember { mutableStateOf(false) }
    val showControls = controlsVisible && !peeking
    val configuration = LocalConfiguration.current
    // Landscape phones, tablets and unfolded foldables can show two pages side by side.
    val wideScreen = configuration.screenWidthDp >= 600 && configuration.screenWidthDp > configuration.screenHeightDp
    val pagesPerItem = display.pagesPerItem(wideScreen)
    val theme = display.effectiveTheme(isSystemInDarkTheme())
    // The layout the list position refers to ("Paged:2"); it lags the setting by one scroll.
    val layoutKey = "${display.layout.name}:$pagesPerItem"
    var layoutShownKey by rememberSaveable { mutableStateOf(layoutKey) }
    val shownLayout = PageLayout.valueOf(layoutShownKey.substringBefore(':'))
    val shownPagesPerItem = layoutShownKey.substringAfter(':').toInt()
    var lastVisiblePage by rememberSaveable { mutableIntStateOf(0) }
    var selection by remember { mutableStateOf<PageSelection?>(null) }
    var selectionSettled by remember { mutableStateOf(false) }
    var selectAllRequest by remember { mutableIntStateOf(0) }
    var noteForSelection by remember { mutableStateOf<PageSelection?>(null) }
    var editingAnnotationId by rememberSaveable { mutableStateOf<String?>(null) }
    val keyFocus = remember { FocusRequester() }
    val info = state.documentInfo
    val pageCount = info?.pageCount ?: 0
    val visiblePage = (requestedPage ?: (listState.firstVisibleItemIndex * shownPagesPerItem))
        .coerceIn(0, (pageCount - 1).coerceAtLeast(0))
    val hasPages = pageCount > 0
    val canNarrate = hasPages && info?.hasExtractableText == true && state.totalWordCount != 0
    val pdfDocument = state.document?.let { DocumentFormat.from(it) } == DocumentFormat.PDF
    val dockHeight = if (canNarrate) with(density) { dockHeightPx.toDp() } else 0.dp
    val visibleDockHeight = if (showControls) dockHeight else 0.dp
    val headerHeight = if (headerHeightPx == 0) 88.dp else with(density) { headerHeightPx.toDp() }
    val playing = state.playbackState is PlaybackState.Playing
    val auxiliary = state.auxiliaryNarration
    val landscape = configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
    val fullBleed = landscape && shownLayout == PageLayout.Paged && hasPages && !state.isLoading

    fun exitReader() {
        viewModel.clearReaderMemory()
        onNavigateBack()
    }
    fun closeSearch() {
        searchOpen = false
        searchQuery = ""
        searchCurrent = -1
        viewModel.clearSearch()
    }
    BackHandler(enabled = panel == null && !showPageJump && !searchOpen, onBack = ::exitReader)
    BackHandler(enabled = panel == null && !showPageJump && searchOpen, onBack = ::closeSearch)
    LaunchedEffect(searchQuery, searchOpen) {
        if (searchOpen) viewModel.search(searchQuery)
    }
    LaunchedEffect(search.query) { searchCurrent = -1 }
    // Matches arrive page by page; start from the first one at or after the page being read.
    LaunchedEffect(search.hits.size, search.searching, search.query) {
        if (searchCurrent >= 0 || search.hits.isEmpty()) return@LaunchedEffect
        val ahead = search.hits.indexOfFirst { it.pageIndex >= visiblePage }
        if (ahead >= 0) searchCurrent = ahead else if (!search.searching) searchCurrent = 0
    }
    fun goToMatch(index: Int) {
        val hit = search.hits.getOrNull(index) ?: return
        searchCurrent = index
        showSearchResults = false
        restoredPosition = true
        followPlayback = false
        requestedPage = hit.pageIndex
        val item = hit.pageIndex / shownPagesPerItem
        scope.launch {
            if (shownLayout == PageLayout.Paged) {
                listState.animateScrollToItem(item)
                return@launch
            }
            // Continuous: bring the match itself into view, a little below the top bar.
            if (listState.layoutInfo.visibleItemsInfo.none { it.index == item }) listState.scrollToItem(item)
            val itemInfo = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == item }
            val pageInfo = viewModel.loadPageInfo(hit.pageIndex)?.takeIf { it.heightPoints > 0 }
            val imageSize = imageSizes[hit.pageIndex]
            val top = hit.rects.firstOrNull()
            if (itemInfo == null || pageInfo == null || imageSize == null || top == null) {
                listState.animateScrollToItem(item)
                return@launch
            }
            val matchY = (itemInfo.size - imageSize.height).coerceAtLeast(0) +
                top.top / pageInfo.heightPoints * imageSize.height
            val offset = (matchY - with(density) { 120.dp.toPx() }).toInt().coerceAtLeast(0)
            listState.animateScrollToItem(item, offset)
        }
    }
    LaunchedEffect(canNarrate, info) {
        if (info != null && !canNarrate && panel != ReaderPanel.Display && panel != ReaderPanel.Notes) panel = null
    }
    LaunchedEffect(panel, showPageJump) {
        if (panel != null || showPageJump) controlsVisible = true
    }
    LaunchedEffect(visiblePage, layoutShownKey == layoutKey) {
        if (layoutShownKey == layoutKey) lastVisiblePage = visiblePage
    }
    LaunchedEffect(layoutKey) {
        if (layoutKey != layoutShownKey) {
            requestedPage = lastVisiblePage
            selection = null
            listState.scrollToItem(lastVisiblePage / pagesPerItem)
            layoutShownKey = layoutKey
        }
    }
    LaunchedEffect(panel, showPageJump) {
        // Volume keys need focus on the reader; give it back when panels close.
        if (panel == null && !showPageJump) runCatching { keyFocus.requestFocus() }
    }
    // Device options: orientation lock and reader brightness, restored when leaving the reader.
    DisposableEffect(display.orientation, view) {
        val activity = view.context as? Activity
        activity?.requestedOrientation = when (display.orientation) {
            ReaderOrientation.Auto -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            ReaderOrientation.Portrait -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            ReaderOrientation.Landscape -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
        onDispose { activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
    }
    DisposableEffect(display.brightness, view) {
        val window = (view.context as? Activity)?.window
        window?.attributes = window?.attributes?.apply {
            screenBrightness = display.brightness ?: WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        }
        onDispose {
            window?.attributes = window?.attributes?.apply {
                screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            }
        }
    }
    // Immersive reading: hide the status and navigation bars together with the reader controls.
    DisposableEffect(showControls, view) {
        val window = (view.context as? Activity)?.window
        val controller = window?.let { WindowCompat.getInsetsController(it, view) }
        controller?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (showControls) controller?.show(WindowInsetsCompat.Type.systemBars())
        else controller?.hide(WindowInsetsCompat.Type.systemBars())
        onDispose { controller?.show(WindowInsetsCompat.Type.systemBars()) }
    }
    DisposableEffect(display.keepScreenOn, view) {
        view.keepScreenOn = display.keepScreenOn
        onDispose { view.keepScreenOn = false }
    }

    LaunchedEffect(state.savedPageIndex, pageCount) {
        val savedPage = startPage ?: state.savedPageIndex ?: return@LaunchedEffect
        if (restoredPosition || !hasPages) return@LaunchedEffect
        val page = savedPage.coerceIn(0, pageCount - 1)
        listState.scrollToItem(page / shownPagesPerItem)
        requestedPage = page
        restoredPosition = true
    }
    LaunchedEffect(beingDragged) {
        if (beingDragged) {
            restoredPosition = true
            followPlayback = false
            requestedPage = null
            if (display.autoHideControls && selection == null) controlsVisible = false
        }
    }
    val word = state.currentHighlight?.word
    LaunchedEffect(word?.globalWordIndex, playing, followPlayback, dockHeightPx) {
        if (word == null || !playing || !followPlayback || word.pageIndex !in 0 until pageCount) return@LaunchedEffect
        if (layoutShownKey != layoutKey) return@LaunchedEffect
        requestedPage = word.pageIndex
        val itemIndex = word.pageIndex / shownPagesPerItem
        val layout = listState.layoutInfo
        val page = layout.visibleItemsInfo.firstOrNull { it.index == itemIndex }
        if (shownLayout == PageLayout.Paged) {
            // One page per screen: turn the page when narration moves on.
            if (page == null || page.offset != 0) listState.animateScrollToItem(itemIndex)
            return@LaunchedEffect
        }
        if (page == null) {
            listState.scrollToItem(itemIndex)
            return@LaunchedEffect
        }
        val pageInfo = viewModel.loadPageInfo(word.pageIndex)
            ?.takeIf { it.heightPoints > 0 && it.widthPoints > 0 } ?: return@LaunchedEffect
        val imageSize = imageSizes[word.pageIndex] ?: return@LaunchedEffect
        val wordY = (page.size - imageSize.height).coerceAtLeast(0) +
            word.boundingBox.top / pageInfo.heightPoints * imageSize.height
        val y = page.offset + wordY
        val bottomInset = if (showControls) dockHeightPx else 0
        if (y < 0 || y >= layout.viewportEndOffset - bottomInset) {
            val offset = (wordY.toInt() - with(density) { 16.dp.roundToPx() }).coerceAtLeast(0)
            listState.scrollToItem(itemIndex, offset)
        }
        // Zoomed in: also scroll sideways to keep the word in view.
        if (shownLayout == PageLayout.Continuous && shownPagesPerItem == 1 && horizontalScroll.maxValue > 0) {
            val viewport = horizontalScroll.viewportSize
            val contentWidth = horizontalScroll.maxValue + viewport
            val left = (contentWidth - imageSize.width) / 2f +
                word.boundingBox.left / pageInfo.widthPoints * imageSize.width
            val right = (contentWidth - imageSize.width) / 2f +
                word.boundingBox.right / pageInfo.widthPoints * imageSize.width
            val margin = with(density) { 24.dp.toPx() }
            val visibleLeft = horizontalScroll.value
            if (left < visibleLeft + margin || right > visibleLeft + viewport - margin) {
                horizontalScroll.scrollTo((left - margin).toInt().coerceIn(0, horizontalScroll.maxValue))
            }
        }
    }

    val playbackError = (state.playbackState as? PlaybackState.Error)?.error ?: state.error
    LaunchedEffect(playbackError, canNarrate) {
        if (playbackError != null && canNarrate) snackbar.showSnackbar(playbackError.toMessage())
    }

    fun requestNotificationsOnce() {
        if (askedForNotifications) return
        askedForNotifications = true
        // The media notification lets narration be controlled from outside the app.
        // Before Android 13 notifications need no runtime permission.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    fun playPause() {
        if (!playing) requestNotificationsOnce()
        if (auxiliary == null) {
            val playFromVisiblePage = !followPlayback && !playing &&
                state.playbackState != PlaybackState.Preparing &&
                state.playbackState !is PlaybackState.Paused &&
                visiblePage != state.savedPageIndex
            if (!playing && state.playbackState != PlaybackState.Preparing) followPlayback = true
            if (playFromVisiblePage) viewModel.onListenFromPage(visiblePage) else viewModel.onPlayPauseTapped()
        } else {
            viewModel.onAuxiliaryPlayPauseTapped()
        }
    }

    fun turnPage(forward: Boolean) {
        val target = (listState.firstVisibleItemIndex + if (forward) 1 else -1)
            .coerceIn(0, ((pageCount - 1) / shownPagesPerItem).coerceAtLeast(0))
        followPlayback = false
        requestedPage = null
        scope.launch {
            if (shownLayout == PageLayout.Paged) {
                listState.animateScrollToItem(target)
            } else {
                // Scroll by most of a screen so a line of context stays visible.
                listState.animateScrollBy((if (forward) 1 else -1) * listState.layoutInfo.viewportSize.height * 0.85f)
            }
        }
    }

    // Hands-free turns; narration already turns the pages while it plays.
    HardwarePageTurns(
        wave = display.wavePageTurn,
        // Tilting suits page-at-a-time reading; in the continuous layout it would fight scrolling.
        tilt = display.tiltPageTurn && shownLayout == PageLayout.Paged,
        active = hasPages && !playing && panel == null && !searchOpen && selection == null && !showPageJump,
        onTurn = ::turnPage,
    )
    FlipToPause(
        enabled = display.flipToPause && canNarrate,
        playing = playing,
        paused = state.playbackState is PlaybackState.Paused,
        onPause = viewModel::onPlayPauseTapped,
        onResume = viewModel::onPlayPauseTapped,
    )

    ReadrGlassBackdropHost(
        modifier = Modifier.fillMaxSize()
            .focusRequester(keyFocus)
            .focusable()
            .onPreviewKeyEvent { event ->
                val turns = display.volumeKeysTurnPages && hasPages && !playing && panel == null
                val forward = when (event.key) {
                    Key.VolumeDown, Key.PageDown, Key.DirectionRight -> true
                    Key.VolumeUp, Key.PageUp, Key.DirectionLeft -> false
                    else -> return@onPreviewKeyEvent false
                }
                val volumeKey = event.key == Key.VolumeDown || event.key == Key.VolumeUp
                if (volumeKey && !turns) return@onPreviewKeyEvent false
                if (event.type == KeyEventType.KeyDown) turnPage(forward)
                true
            },
        sampledContent = {
            // Landscape pages use the whole screen, under the system bars and controls.
            Column(
                if (fullBleed) Modifier.fillMaxSize()
                else Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)
            ) {
                when {
                    state.isLoading -> ReaderMessage(
                        title = "Opening document", loading = true, modifier = Modifier.padding(top = headerHeight)
                    )
                    info == null -> ReaderMessage(
                        title = "Couldn’t open document",
                        detail = state.error?.toMessage(),
                        actionLabel = "Try again",
                        onAction = viewModel::initialize,
                        modifier = Modifier.padding(top = headerHeight)
                    )
                    !hasPages -> ReaderMessage(
                        "No pages to display", "Try opening a different file from the library.",
                        modifier = Modifier.padding(top = headerHeight)
                    )
                    else -> {
                        val matchesByPage = remember(search.hits, searchOpen) {
                            if (searchOpen) search.hits.groupBy { it.pageIndex } else emptyMap()
                        }
                        val activeMatch = search.hits.getOrNull(searchCurrent)?.takeIf { searchOpen }
                        ReaderPages(
                            pageCount = pageCount,
                            state = listState,
                            display = display,
                            pagesPerItem = pagesPerItem,
                            horizontalScroll = horizontalScroll,
                            onZoomChange = { zoom -> viewModel.updateDisplay { it.copy(zoom = zoom) } },
                            onBackgroundTap = {
                                if (selection != null) selection = null else controlsVisible = !controlsVisible
                            },
                            contentPadding = if (fullBleed) PaddingValues(0.dp)
                            else PaddingValues(top = headerHeight + 2.dp, bottom = dockHeight + 12.dp),
                            fullBleed = fullBleed,
                            // Shown while scrolling; a panel or a text selection keeps it out of the way.
                            // Never in the Pages layout: no shader is built and no layer is added.
                            modifier = Modifier.fillMaxSize().edgeGlass(
                                available = display.edgeEffect && shownLayout != PageLayout.Paged,
                                enabled = panel == null && selection == null,
                                top = 56.dp,
                                bottom = 56.dp,
                                scrolling = listState.isScrollInProgress
                            )
                        ) { pageIndex, sizing ->
                            ReaderPage(
                                pageIndex = pageIndex,
                                currentWord = word?.takeIf { it.pageIndex == pageIndex },
                                currentMode = state.currentHighlight?.mode,
                                showResearchDebugOverlay = BuildConfig.DEBUG && pdfDocument && state.settings.researchPaperMode,
                                enableNarration = canNarrate,
                                theme = theme,
                                sizing = sizing,
                                annotations = state.annotations.filter { it.pageIndex == pageIndex },
                                searchRects = matchesByPage[pageIndex]?.flatMap { it.rects }.orEmpty(),
                                activeSearchRects = activeMatch?.takeIf { it.pageIndex == pageIndex }?.rects.orEmpty(),
                                selectionActive = selection?.pageIndex == pageIndex,
                                selectAllRequest = if (selection?.pageIndex == pageIndex) selectAllRequest else 0,
                                onTap = { controlsVisible = !controlsVisible },
                                onPeekChange = { peeking = it },
                                onSelectionChange = { newSelection, settled ->
                                    selection = newSelection
                                    selectionSettled = settled
                                },
                                onAnnotationTap = { editingAnnotationId = it.id },
                                loadWords = { viewModel.loadWords(pageIndex) },
                                onWordDoubleTapped = { page, x, y ->
                                    restoredPosition = true
                                    followPlayback = true
                                    requestNotificationsOnce()
                                    viewModel.onWordDoubleTapped(page, x, y)
                                },
                                onListenFromPage = {
                                    restoredPosition = true
                                    followPlayback = true
                                    viewModel.onListenFromPage(pageIndex)
                                },
                                onImageSizeChanged = { imageSizes[pageIndex] = it },
                                loadPageInfo = { viewModel.loadPageInfo(pageIndex) },
                                loadPageLayoutDebugInfo = { viewModel.loadPageLayoutDebugInfo(pageIndex) },
                                loadBitmap = { width -> viewModel.loadPageBitmap(pageIndex, width) }
                            )
                        }
                    }
                }
            }
        },
        overlayContent = {
            Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                AnimatedVisibility(
                    visible = showControls && !searchOpen,
                    enter = fadeIn() + slideInVertically { -it },
                    exit = fadeOut() + slideOutVertically { -it },
                    modifier = Modifier.align(Alignment.TopCenter)
                ) {
                ReaderTopBar(
                    title = state.document?.displayName,
                    pageLabel = if (hasPages) "Page ${visiblePage + 1} of $pageCount" else null,
                    previewOnly = hasPages && !canNarrate,
                    onBack = ::exitReader,
                    onPageJump = if (pageCount > 1) { { showPageJump = true } } else null,
                    onSearch = if (hasPages) { { showSearchResults = true; searchOpen = true } } else null,
                    panels = if (canNarrate) {
                        listOf(ReaderPanel.Reading, ReaderPanel.Display, ReaderPanel.Notes, ReaderPanel.Summary, ReaderPanel.Guide)
                    } else {
                        listOf(ReaderPanel.Display, ReaderPanel.Notes)
                    },
                    onOpenPanel = { target -> panel = target },
                    modifier = Modifier.widthIn(max = 800.dp).fillMaxWidth()
                        .onSizeChanged { headerHeightPx = it.height }
                        .padding(start = 8.dp, end = 8.dp, top = 4.dp, bottom = 2.dp)
                )
                }
                AnimatedVisibility(
                    visible = searchOpen,
                    enter = fadeIn() + slideInVertically { -it / 2 },
                    exit = fadeOut() + slideOutVertically { -it / 2 },
                    modifier = Modifier.align(Alignment.TopCenter)
                ) {
                    DocumentSearchBar(
                        search = search,
                        query = searchQuery,
                        onQueryChange = { searchQuery = it },
                        current = searchCurrent,
                        showResults = showSearchResults,
                        onShowResults = { showSearchResults = it },
                        ocrPage = state.ocrPage,
                        onUseOcr = if (!state.settings.ocrMode) { { viewModel.updateOcrMode(true) } } else null,
                        onPrevious = {
                            val count = search.hits.size
                            if (count > 0) goToMatch((searchCurrent - 1 + count) % count)
                        },
                        onNext = {
                            val count = search.hits.size
                            if (count > 0) goToMatch((searchCurrent + 1) % count)
                        },
                        onSelect = ::goToMatch,
                        onSubmit = { if (search.hits.isNotEmpty()) goToMatch(searchCurrent.coerceAtLeast(0)) },
                        onClose = ::closeSearch,
                        modifier = Modifier.widthIn(max = 800.dp).fillMaxWidth()
                            .padding(start = 8.dp, end = 8.dp, top = 4.dp, bottom = 2.dp)
                    )
                }
                // The search bar and keyboard need the room; the player returns when search closes.
                if (canNarrate) AnimatedVisibility(
                    visible = showControls && !searchOpen,
                    enter = fadeIn() + slideInVertically { it },
                    exit = fadeOut() + slideOutVertically { it },
                    modifier = Modifier.align(Alignment.BottomCenter)
                ) {
                    ReaderPlaybackDock(
                        state = state,
                        onPlayPause = ::playPause,
                        onPrevious = { followPlayback = true; viewModel.onSeekSentence(-1) },
                        onNext = { followPlayback = true; viewModel.onSeekSentence(1) },
                        onSettings = { panel = ReaderPanel.Playback },
                        onFollow = if (!followPlayback && word != null && playing) { { followPlayback = true } } else null,
                        onSeek = { fraction ->
                            followPlayback = true
                            viewModel.seekToFraction(fraction) { page ->
                                scope.launch {
                                    requestedPage = page
                                    listState.scrollToItem(page / shownPagesPerItem)
                                }
                            }
                        },
                        modifier = Modifier
                            .widthIn(max = 460.dp)
                            .fillMaxWidth()
                            .padding(start = 12.dp, end = 12.dp, bottom = 8.dp)
                            .onSizeChanged { dockHeightPx = it.height }
                    )
                }
                if (hasPages && pageCount > 1) PageLocator(
                    unitCount = (pageCount + shownPagesPerItem - 1) / shownPagesPerItem,
                    position = {
                        val first = listState.layoutInfo.visibleItemsInfo.firstOrNull()
                        val fraction = if (first != null && first.size > 0) {
                            listState.firstVisibleItemScrollOffset / first.size.toFloat()
                        } else 0f
                        listState.firstVisibleItemIndex + fraction
                    },
                    label = { unit ->
                        val start = unit * shownPagesPerItem + 1
                        val end = minOf(start + shownPagesPerItem - 1, pageCount)
                        if (end > start) "$start–$end" else "$start"
                    },
                    listInteractions = listState.interactionSource,
                    documentMoving = listState.isScrollInProgress,
                    darkPage = theme.isDark,
                    onScrollToUnit = { unit, animate ->
                        followPlayback = false
                        requestedPage = unit * shownPagesPerItem
                        scope.launch {
                            if (animate) listState.animateScrollToItem(unit) else listState.scrollToItem(unit)
                        }
                    },
                    modifier = Modifier.align(Alignment.CenterEnd)
                )
                if (hasPages && state.totalWordCount == 0 && !state.settings.ocrMode) AnimatedVisibility(
                    visible = showControls,
                    enter = fadeIn() + slideInVertically { it },
                    exit = fadeOut() + slideOutVertically { it },
                    modifier = Modifier.align(Alignment.BottomCenter)
                ) {
                    GlassSurface(
                        modifier = Modifier.widthIn(max = 460.dp).fillMaxWidth()
                            .padding(start = 12.dp, end = 12.dp, bottom = 8.dp),
                        textHeavy = true
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(start = 18.dp, end = 10.dp, top = 10.dp, bottom = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                "No text found. Recognise the pages to listen.",
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f)
                            )
                            Button(onClick = { viewModel.updateOcrMode(true) }) { Text("Use OCR") }
                        }
                    }
                }
                SnackbarHost(
                    hostState = snackbar,
                    modifier = Modifier.align(Alignment.BottomCenter).widthIn(max = 540.dp)
                        .padding(start = 12.dp, end = 12.dp, bottom = visibleDockHeight + 10.dp)
                )
            }
        }
    )

    SelectionToolbar(
        selection = selection,
        visible = selectionSettled && !listState.isScrollInProgress && panel == null && noteForSelection == null,
        canListen = canNarrate,
        onAction = { action, selected ->
            when (action) {
                SelectionAction.Highlight -> {
                    viewModel.addAnnotation(selected)
                    selection = null
                }
                SelectionAction.Note -> noteForSelection = selected
                SelectionAction.Copy -> {
                    copyToClipboard(context, selected.text)
                    selection = null
                }
                SelectionAction.Share -> {
                    shareText(context, selected.text, state.document?.displayName)
                    selection = null
                }
                SelectionAction.Listen -> {
                    followPlayback = true
                    requestNotificationsOnce()
                    selected.words.firstOrNull()?.let { viewModel.onListenFromWord(it.globalWordIndex) }
                    selection = null
                }
                SelectionAction.SelectPage -> selectAllRequest++
            }
        },
        onDismiss = { selection = null }
    )
    noteForSelection?.let { selected ->
        AnnotationDialog(
            title = "Add note",
            quote = selected.text,
            initialNote = "",
            initialColor = state.highlightColor,
            onSave = { color, note ->
                viewModel.addAnnotation(selected, note, color)
                noteForSelection = null
                selection = null
            },
            onDismiss = { noteForSelection = null }
        )
    }
    state.annotations.firstOrNull { it.id == editingAnnotationId }?.let { annotation ->
        AnnotationDialog(
            title = if (annotation.note.isBlank()) "Highlight" else "Note",
            quote = annotation.text,
            initialNote = annotation.note,
            initialColor = annotation.color,
            onSave = { color, note ->
                viewModel.updateAnnotation(annotation.id, color, note)
                editingAnnotationId = null
            },
            onDelete = {
                viewModel.deleteAnnotation(annotation.id)
                editingAnnotationId = null
            },
            onDismiss = { editingAnnotationId = null }
        )
    }

    if (showPageJump && hasPages) {
        PageJumpDialog(
            currentPage = visiblePage + 1,
            pageCount = pageCount,
            onDismiss = { showPageJump = false },
            onJump = { page ->
                restoredPosition = true
                followPlayback = false
                requestedPage = page - 1
                showPageJump = false
                scope.launch { listState.scrollToItem((page - 1) / shownPagesPerItem) }
            }
        )
    }

    panel?.takeIf { canNarrate || it == ReaderPanel.Display || it == ReaderPanel.Notes }?.let { target ->
        ReaderToolsSheet(
            panel = target,
            state = state,
            viewModel = viewModel,
            visiblePage = visiblePage,
            pdfDocument = pdfDocument,
            onDismiss = { panel = null },
            onListenFromPage = {
                followPlayback = true
                viewModel.onListenFromPage(visiblePage)
                panel = null
            },
            onPreviousParagraph = { followPlayback = true; viewModel.onSeekParagraph(-1); panel = null },
            onNextParagraph = { followPlayback = true; viewModel.onSeekParagraph(1); panel = null },
            onOpenAnnotation = { annotation ->
                panel = null
                restoredPosition = true
                followPlayback = false
                requestedPage = annotation.pageIndex
                scope.launch { listState.scrollToItem(annotation.pageIndex / shownPagesPerItem) }
            },
            onEditAnnotation = { editingAnnotationId = it.id },
            onChoosePhononModel = { phononModelPicker.launch(null) }
        )
    }
}

@Composable
private fun ReaderTopBar(
    title: String?,
    pageLabel: String?,
    previewOnly: Boolean,
    onBack: () -> Unit,
    onPageJump: (() -> Unit)?,
    onSearch: (() -> Unit)?,
    panels: List<ReaderPanel>,
    onOpenPanel: (ReaderPanel) -> Unit,
    modifier: Modifier = Modifier
) {
    var menuOpen by rememberSaveable { mutableStateOf(false) }
    var showTitle by rememberSaveable { mutableStateOf(false) }
    GlassSurface(modifier, shape = RoundedCornerShape(20.dp), textHeavy = true) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back to library")
                }
                Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
                    if (title != null) {
                        Text(
                            title,
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.MiddleEllipsis,
                            modifier = Modifier
                                .clip(MaterialTheme.shapes.small)
                                .clickable(onClickLabel = "Show full title") { showTitle = true }
                                .padding(vertical = 1.dp)
                                .semantics { heading() }
                        )
                    } else {
                        Text(
                            "Reader",
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.semantics { heading() }
                        )
                    }
                    if (pageLabel != null && onPageJump != null) {
                        Row(
                            Modifier
                                .clip(MaterialTheme.shapes.small)
                                .clickable(onClickLabel = "Go to page", onClick = onPageJump)
                                .padding(vertical = 1.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (LocalDensity.current.fontScale < 1.5f) {
                                Icon(
                                    Icons.Outlined.Layers, contentDescription = null,
                                    modifier = Modifier.size(14.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Text(
                                pageLabel,
                                modifier = Modifier.padding(start = 4.dp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.labelMedium
                            )
                        }
                    } else if (pageLabel != null) {
                        Text(
                            pageLabel,
                            modifier = Modifier.padding(top = 1.dp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                }
                if (onSearch != null) {
                    IconButton(onClick = onSearch) {
                        Icon(Icons.Outlined.Search, contentDescription = "Search in document")
                    }
                }
                if (panels.isNotEmpty()) {
                    Box {
                        IconButton(onClick = { menuOpen = true }) {
                            Icon(Icons.Outlined.MoreHoriz, contentDescription = "Document tools")
                        }
                        ReadrDropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            panels.forEach { panel ->
                                DropdownMenuItem(
                                    text = { Text(panel.title) },
                                    leadingIcon = { Icon(panel.icon, contentDescription = null) },
                                    onClick = { menuOpen = false; onOpenPanel(panel) }
                                )
                            }
                        }
                    }
                }
            }
            if (previewOnly) {
                Text(
                    "Preview only. This file has no readable text for narration.",
                    style = MaterialTheme.typography.bodySmall,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 8.dp)
                )
            }
        }
    }
    if (showTitle && title != null) {
        ReadrAlertDialog(
            onDismissRequest = { showTitle = false },
            title = { Text("Document name") },
            text = { SelectionContainer { Text(title, modifier = Modifier.verticalScroll(rememberScrollState())) } },
            confirmButton = { TextButton(onClick = { showTitle = false }) { Text("Close") } }
        )
    }
}

/** A slim, draggable progress bar: drag to choose where listening continues or starts. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProgressScrubber(
    value: Float,
    enabled: Boolean,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
    modifier: Modifier = Modifier
) {
    val interaction = remember { MutableInteractionSource() }
    val dragging by interaction.collectIsDraggedAsState()
    val pressed by interaction.collectIsPressedAsState()
    val active = dragging || pressed
    // The handle only appears while the bar is in use, and fades 3 s after the last touch.
    var lastTouch by remember { mutableLongStateOf(0L) }
    var handleShown by remember { mutableStateOf(false) }
    LaunchedEffect(active, lastTouch) {
        if (active) {
            handleShown = true
        } else if (handleShown) {
            delay(3000)
            handleShown = false
        }
    }
    val handleSize by animateDpAsState(
        targetValue = when {
            active -> 18.dp
            handleShown -> 12.dp
            else -> 0.dp
        },
        animationSpec = tween(180),
        label = "scrubberHandle"
    )
    val trackHeight by animateDpAsState(if (active) 6.dp else 4.dp, tween(180), label = "scrubberTrack")
    val colors = SliderDefaults.colors()
    Slider(
        value = value,
        onValueChange = {
            handleShown = true
            lastTouch = System.nanoTime()
            onValueChange(it)
        },
        onValueChangeFinished = {
            lastTouch = System.nanoTime()
            onValueChangeFinished()
        },
        enabled = enabled,
        interactionSource = interaction,
        modifier = modifier.height(28.dp).semantics { contentDescription = "Listening position" },
        thumb = {
            Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) {
                if (handleSize > 0.dp) {
                    Box(Modifier.size(handleSize).clip(CircleShape).background(MaterialTheme.colorScheme.primary))
                }
            }
        },
        track = { sliderState ->
            SliderDefaults.Track(
                sliderState = sliderState,
                modifier = Modifier.height(trackHeight),
                colors = colors,
                enabled = enabled,
                thumbTrackGapSize = 0.dp,
                drawStopIndicator = null
            )
        }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReaderPlaybackDock(
    state: ReaderUiState,
    onPlayPause: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onSettings: () -> Unit,
    onFollow: (() -> Unit)?,
    onSeek: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    var scrubbing by remember { mutableStateOf<Float?>(null) }
    // Holds the released position until narration reports it, so the bar doesn't jump back.
    var settling by remember { mutableStateOf<Float?>(null) }
    val playback = state.playbackState
    val playing = playback is PlaybackState.Playing
    val preparing = playback is PlaybackState.Preparing
    val loadingVoice = state.narrationInitializing || state.savedPageIndex == null
    val auxiliary = state.auxiliaryNarration
    val wordCount = state.totalWordCount
    val ocrLabel = state.ocrPage?.let { "Recognising text · page ${it + 1}" }
    val label = if (loadingVoice) ocrLabel ?: "Setting up narration" else when (playback) {
        PlaybackState.Preparing -> ocrLabel ?: "Preparing voice"
        is PlaybackState.Playing -> auxiliary?.playingLabel ?: "Listening"
        is PlaybackState.Paused -> "Paused"
        PlaybackState.Completed -> "Finished listening"
        is PlaybackState.Error -> "Playback interrupted"
        else -> state.savedPageIndex?.takeIf { it > 0 }?.let { "Listen from page ${it + 1}" } ?: "Listen to document"
    }
    val progress = when {
        auxiliary != null || wordCount == null || wordCount <= 0 -> null
        playback == PlaybackState.Completed -> 1f
        else -> {
            val position = state.currentHighlight?.word?.globalWordIndex ?: state.savedWordIndex
            (position.toFloat() / wordCount).coerceIn(0f, 1f)
        }
    }
    LaunchedEffect(settling) {
        if (settling != null) {
            delay(2500)
            settling = null
        }
    }
    LaunchedEffect(progress) {
        val target = settling
        if (target != null && progress != null && kotlin.math.abs(progress - target) < 0.01f) settling = null
    }
    val shownProgress = scrubbing ?: settling ?: progress
    val density = LocalDensity.current
    val compactHeight = with(density) { LocalWindowInfo.current.containerSize.height.toDp() } < 380.dp
    GlassSurface(
        modifier = if (compactHeight) modifier.semantics { stateDescription = label } else modifier,
        textHeavy = true
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            if (!compactHeight) Row(
                Modifier.fillMaxWidth().padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val scrubLabel = scrubbing?.let { if (playing || preparing) "Release to jump here" else "Release to start here" }
                Text(
                    scrubLabel ?: label,
                    modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.labelLarge
                )
                if (progress != null) {
                    Text("${((shownProgress ?: progress) * 100).toInt()}%", style = MaterialTheme.typography.labelLarge)
                }
            }
            if (progress != null && !compactHeight) {
                ProgressScrubber(
                    value = shownProgress ?: progress,
                    enabled = !loadingVoice,
                    onValueChange = { scrubbing = it },
                    onValueChangeFinished = {
                        scrubbing?.let {
                            onSeek(it)
                            settling = it
                        }
                        scrubbing = null
                    },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp)
                )
            }
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                itemVerticalAlignment = Alignment.CenterVertically
            ) {
                Box(Modifier.size(48.dp)) {
                    if (onFollow != null) {
                        IconButton(onClick = onFollow) {
                            Icon(Icons.Outlined.CenterFocusStrong, contentDescription = "Follow narration")
                        }
                    }
                }
                IconButton(onClick = onPrevious, enabled = !loadingVoice && !preparing && auxiliary == null) {
                    Icon(Icons.AutoMirrored.Outlined.NavigateBefore, contentDescription = "Previous sentence")
                }
                FilledIconButton(
                    onClick = onPlayPause,
                    enabled = !loadingVoice,
                    modifier = Modifier.size(54.dp).readrGlassFinish(CircleShape)
                ) {
                    Icon(
                        when {
                            preparing -> Icons.Outlined.Stop
                            playing -> Icons.Outlined.Pause
                            else -> Icons.Outlined.PlayArrow
                        },
                        contentDescription = when {
                            preparing -> "Cancel playback"
                            playing -> "Pause narration"
                            playback is PlaybackState.Paused -> "Resume narration"
                            else -> "Play narration"
                        }
                    )
                }
                IconButton(onClick = onNext, enabled = !loadingVoice && !preparing && auxiliary == null) {
                    Icon(Icons.AutoMirrored.Outlined.NavigateNext, contentDescription = "Next sentence")
                }
                IconButton(onClick = onSettings, enabled = !state.narrationInitializing) {
                    Icon(Icons.Outlined.Tune, contentDescription = "Playback settings")
                }
            }
        }
    }
}

@Composable
private fun PageJumpDialog(currentPage: Int, pageCount: Int, onDismiss: () -> Unit, onJump: (Int) -> Unit) {
    val initial = currentPage.toString()
    var input by rememberSaveable(stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(initial, selection = TextRange(0, initial.length)))
    }
    var rejectedInput by rememberSaveable { mutableStateOf(false) }
    val focusRequester = remember { FocusRequester() }
    val page = input.text.toIntOrNull()?.takeIf { !rejectedInput && it in 1..pageCount }
    ReadrAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Go to page") },
        text = {
            OutlinedTextField(
                value = input,
                onValueChange = {
                    rejectedInput = it.text.length > 10 || it.text.any { digit -> !digit.isDigit() }
                    if (!rejectedInput) input = it
                },
                modifier = Modifier.fillMaxWidth().focusRequester(focusRequester),
                label = { Text("Page number", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                supportingText = { Text("Enter a page from 1 to $pageCount") },
                isError = rejectedInput || input.text.isNotEmpty() && page == null,
                singleLine = true,
                colors = readrTextFieldColors(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { page?.let(onJump) })
            )
            LaunchedEffect(focusRequester) { focusRequester.requestFocus() }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        confirmButton = { Button(onClick = { page?.let(onJump) }, enabled = page != null) { Text("Go") } }
    )
}

@Composable
private fun ReaderMessage(
    title: String,
    detail: String? = null,
    loading: Boolean = false,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    Box(modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Column(
            Modifier.widthIn(max = 390.dp).verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (loading) CircularProgressIndicator()
            Text(title, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
            detail?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (actionLabel != null && onAction != null) {
                Button(onClick = onAction, modifier = Modifier.heightIn(min = 48.dp)) { Text(actionLabel) }
            }
        }
    }
}

private fun ReaderError.toMessage(): String = when (this) {
    ReaderError.CorruptedPdf -> "The PDF is damaged or incomplete."
    ReaderError.DocumentNotFound -> "This file is no longer available. Add it again from the library if it was moved."
    ReaderError.EncryptedPdf -> "This PDF needs a password. Open an unlocked copy in Readr."
    ReaderError.ImageOnlyPdf -> "This looks like a scanned PDF without readable text."
    ReaderError.MissingTtsEngine -> "Install a text-to-speech engine or choose a different voice in playback settings."
    ReaderError.StoragePermissionDenied -> "Readr couldn’t access this file. Add it again from the library to grant access."
    ReaderError.UnsupportedDocumentFormat -> "Readr can’t display this file format on this device."
    ReaderError.UnsupportedLanguage -> "Choose a voice that supports this language in playback settings."
    is ReaderError.Unknown -> message
}
