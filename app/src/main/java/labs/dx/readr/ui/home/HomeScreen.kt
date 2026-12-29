package labs.dx.readr.ui.home

import android.graphics.BitmapFactory
import labs.dx.readr.playback.NowPlaying
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.SkipNext
import androidx.compose.material.icons.outlined.SkipPrevious
import androidx.compose.foundation.clickable
import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AutoStories
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import labs.dx.core.domain.model.DocumentFormat
import labs.dx.core.domain.model.PdfHistoryEntry
import labs.dx.core.ui.theme.GlassSurface
import labs.dx.core.ui.theme.ReadrGlassBackdropHost
import labs.dx.core.ui.theme.readrGlassFinish
import labs.dx.core.ui.theme.readrTextFieldColors
import labs.dx.readr.ui.components.ReadrAlertDialog
import labs.dx.readr.ui.components.ReadrDropdownMenu

@Composable
fun HomeScreen(
    onOpenPdf: (String) -> Unit,
    viewModel: HomeViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val nowPlaying by viewModel.nowPlaying.collectAsStateWithLifecycle()
    val defaults by viewModel.defaults.collectAsStateWithLifecycle()
    var showSettings by rememberSaveable { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.toString()?.let { uriString ->
            viewModel.onDocumentSelected(uriString)
            onOpenPdf(uriString)
        }
    }

    fun openPicker() = launcher.launch(DocumentFormat.pickerMimeTypes)

    when {
        state.loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
        state.showOnboarding -> OnboardingScreen(
            onSkip = viewModel::completeOnboarding,
            onPrimaryAction = { preferences ->
                viewModel.completeOnboarding(preferences)
                openPicker()
            }
        )
        else -> HomeLibrary(
            state = state,
            onSelectDocument = ::openPicker,
            onOpenEntry = { entry ->
                viewModel.onHistoryOpened(entry)
                onOpenPdf(entry.document.uriString)
            },
            onRemoveEntry = { viewModel.onRemoveHistory(it.document.documentId) },
            onTogglePin = { viewModel.onPinnedChanged(it.document.documentId, !it.isPinned) },
            nowPlaying = nowPlaying,
            nowPlayingActions = NowPlayingActions(
                open = { onOpenPdf(it.document.uriString) },
                playPause = viewModel::onNowPlayingPlayPause,
                previous = viewModel::onNowPlayingPrevious,
                next = viewModel::onNowPlayingNext,
                stop = viewModel::onNowPlayingStop,
            ),
            onOpenSettings = {
                viewModel.refreshDefaults()
                showSettings = true
            }
        )
    }
    if (showSettings) {
        LibrarySettingsSheet(
            defaults = defaults,
            onDisplayChange = viewModel::updateDefaultDisplay,
            onNarrationChange = viewModel::updateDefaultNarration,
            onRestoreBuiltIn = viewModel::restoreBuiltInDefaults,
            onApplyToAllBooks = viewModel::applyDefaultsToAllBooks,
            onDismiss = { showSettings = false }
        )
    }
}

@Composable
internal fun HomeLibrary(
    state: HomeUiState,
    onSelectDocument: () -> Unit,
    onOpenEntry: (PdfHistoryEntry) -> Unit,
    onRemoveEntry: (PdfHistoryEntry) -> Unit,
    onTogglePin: (PdfHistoryEntry) -> Unit,
    nowPlaying: NowPlaying? = null,
    nowPlayingActions: NowPlayingActions? = null,
    onOpenSettings: (() -> Unit)? = null
) {
    var query by rememberSaveable { mutableStateOf("") }
    var pinnedOnly by rememberSaveable { mutableStateOf(false) }
    var removalId by rememberSaveable { mutableStateOf<String?>(null) }
    var dockHeightPx by remember { mutableStateOf(0) }
    val allEntries = state.history
    val density = LocalDensity.current
    val dockVisible = (allEntries.isNotEmpty() || nowPlaying != null) && WindowInsets.ime.getBottom(density) == 0
    val dockHeight = if (dockVisible) with(density) { dockHeightPx.toDp() } else 0.dp
    val filter = query.trim()
    val recent = state.continueEntry?.takeIf { filter.isEmpty() && !pinnedOnly }
    val visibleEntries = remember(allEntries, recent, pinnedOnly, filter) {
        allEntries.filter { entry ->
            entry.document.documentId != recent?.document?.documentId &&
                (!pinnedOnly || entry.isPinned) &&
                entry.document.displayName.contains(filter, ignoreCase = true)
        }
    }
    val entryToRemove = allEntries.firstOrNull { it.document.documentId == removalId }

    ReadrGlassBackdropHost(
        modifier = Modifier.fillMaxSize(),
        sampledContent = {
            LazyColumn(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .widthIn(max = 760.dp)
                    .fillMaxHeight()
                    .fillMaxWidth(),
                contentPadding = PaddingValues(start = 20.dp, top = 24.dp, end = 20.dp, bottom = dockHeight + 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item {
                    Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "Library",
                            style = MaterialTheme.typography.displaySmall,
                            modifier = Modifier.weight(1f).semantics { heading() }
                        )
                        if (onOpenSettings != null) {
                            IconButton(onClick = onOpenSettings) {
                                Icon(Icons.Outlined.Settings, contentDescription = "Settings")
                            }
                        }
                    }
                }
                if (allEntries.isNotEmpty()) {
                    item {
                        OutlinedTextField(
                            value = query,
                            onValueChange = { query = it.take(512).substringBefore('\n').substringBefore('\r') },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("Search documents", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                            trailingIcon = if (query.isEmpty()) null else {
                                {
                                    IconButton(onClick = { query = "" }) {
                                        Icon(Icons.Outlined.Close, contentDescription = "Clear search")
                                    }
                                }
                            },
                            shape = MaterialTheme.shapes.medium,
                            singleLine = true,
                            colors = readrTextFieldColors()
                        )
                    }
                }
                recent?.let { entry ->
                    item(key = "continue") {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                "Continue reading",
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.padding(top = 10.dp).semantics { heading() }
                            )
                            LibraryEntry(
                                entry = entry,
                                featured = true,
                                onOpen = { onOpenEntry(entry) },
                                onTogglePin = { onTogglePin(entry) },
                                onRemove = { removalId = entry.document.documentId }
                            )
                        }
                    }
                }
                if (allEntries.isNotEmpty()) {
                    item {
                        val pinnedCount = allEntries.count { it.isPinned }
                        SingleChoiceSegmentedButtonRow(Modifier.padding(top = 4.dp).widthIn(max = 320.dp).fillMaxWidth()) {
                            listOf("All" to allEntries.size, "Pinned" to pinnedCount).forEachIndexed { index, (label, count) ->
                                SegmentedButton(
                                    selected = pinnedOnly == (index == 1),
                                    onClick = { pinnedOnly = index == 1 },
                                    shape = SegmentedButtonDefaults.itemShape(index, 2),
                                    label = { Text("$label · $count", maxLines = 1) }
                                )
                            }
                        }
                    }
                }
                when {
                    allEntries.isEmpty() -> item {
                        LibraryEmpty(
                            title = "Your first document",
                            detail = "Add a PDF, ebook, or text file. Read on screen or listen and pick up where you left off.",
                            onAddDocument = onSelectDocument
                        )
                    }
                    visibleEntries.isEmpty() && recent == null -> item {
                        if (filter.isNotEmpty()) {
                            LibraryEmpty("No matching documents", "Try a different search or change the library filter.")
                        } else {
                            LibraryEmpty("No pinned documents", "Pin a document from its menu to find it here.")
                        }
                    }
                    else -> items(visibleEntries, key = { it.document.documentId }) { entry ->
                        LibraryEntry(
                            entry = entry,
                            onOpen = { onOpenEntry(entry) },
                            onTogglePin = { onTogglePin(entry) },
                            onRemove = { removalId = entry.document.documentId }
                        )
                    }
                }
            }
        },
        overlayContent = {
            if (dockVisible) {
                Box(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .windowInsetsPadding(WindowInsets.safeDrawing)
                        .widthIn(max = 760.dp)
                        .fillMaxWidth()
                ) {
                    Column(
                        Modifier.align(Alignment.BottomEnd).onSizeChanged { dockHeightPx = it.height },
                        horizontalAlignment = Alignment.End
                    ) {
                    if (nowPlaying != null && nowPlayingActions != null) {
                        NowPlayingBar(
                            nowPlaying,
                            nowPlayingActions,
                            Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 6.dp)
                        )
                    }
                    if (allEntries.isNotEmpty()) GlassSurface(
                        modifier = Modifier
                            .padding(horizontal = 20.dp, vertical = 10.dp)
                    ) {
                        TextButton(
                            onClick = onSelectDocument,
                            modifier = Modifier.heightIn(min = 52.dp).padding(horizontal = 4.dp),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(Icons.Outlined.Add, contentDescription = null)
                                Text("Add document")
                            }
                        }
                    }
                    }
                }
            }
        }
    )

    if (entryToRemove != null) {
        ReadrAlertDialog(
            onDismissRequest = { removalId = null },
            title = { Text("Remove from library?") },
            text = { Text("The original file will stay on your device.") },
            dismissButton = { TextButton(onClick = { removalId = null }) { Text("Cancel") } },
            confirmButton = {
                TextButton(onClick = {
                    onRemoveEntry(entryToRemove)
                    removalId = null
                }) { Text("Remove") }
            }
        )
    }
}

@Composable
private fun LibraryEmpty(title: String, detail: String, onAddDocument: (() -> Unit)? = null) {
    Column(
        modifier = Modifier.padding(top = 28.dp, bottom = 16.dp).widthIn(max = 380.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier.size(60.dp).background(MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(18.dp)),
            contentAlignment = Alignment.Center
        ) {
            Icon(Icons.Outlined.AutoStories, contentDescription = null, tint = MaterialTheme.colorScheme.onPrimaryContainer)
        }
        Text(title, style = MaterialTheme.typography.headlineMedium, modifier = Modifier.semantics { heading() })
        Text(detail, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (onAddDocument != null) {
            Button(
                onClick = onAddDocument,
                modifier = Modifier.padding(top = 4.dp).heightIn(min = 48.dp).readrGlassFinish(CircleShape)
            ) {
                Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.padding(end = 8.dp))
                Text("Add document")
            }
        }
    }
}

@Composable
private fun LibraryEntry(
    entry: PdfHistoryEntry,
    onOpen: () -> Unit,
    onTogglePin: () -> Unit,
    onRemove: () -> Unit,
    featured: Boolean = false
) {
    val colors = MaterialTheme.colorScheme
    var menuOpen by rememberSaveable { mutableStateOf(false) }
    val ink = if (featured) colors.onPrimaryContainer else colors.onSurface
    val shape = if (featured) MaterialTheme.shapes.large else MaterialTheme.shapes.medium
    Surface(
        modifier = Modifier.readrGlassFinish(shape, if (featured) colors.primaryContainer else colors.surface),
        shape = shape,
        color = Color.Transparent,
        contentColor = ink
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Surface(onClick = onOpen, modifier = Modifier.weight(1f), color = colors.surface.copy(alpha = 0f), contentColor = ink) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = if (featured) 18.dp else 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CoverThumbnail(entry.coverImagePath, featured && LocalDensity.current.fontScale < 1.6f)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            entry.document.displayName,
                            style = if (featured) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleMedium,
                            maxLines = if (featured) 3 else 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            documentMetadata(entry),
                            style = MaterialTheme.typography.bodySmall,
                            color = if (featured) ink else colors.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (featured) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("Open document", style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f, fill = false))
                                Icon(Icons.AutoMirrored.Outlined.ArrowForward, contentDescription = null, modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                }
            }
            Box(Modifier.padding(end = 4.dp)) {
                IconButton(onClick = { menuOpen = true }) {
                    Icon(
                        if (entry.isPinned) Icons.Outlined.PushPin else Icons.Outlined.MoreHoriz,
                        contentDescription = "Options for ${entry.document.displayName}"
                    )
                }
                ReadrDropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text(if (entry.isPinned) "Unpin document" else "Pin document") },
                        onClick = { menuOpen = false; onTogglePin() }
                    )
                    DropdownMenuItem(
                        text = { Text("Remove from library", color = colors.error) },
                        onClick = { menuOpen = false; onRemove() }
                    )
                }
            }
        }
    }
}

@Composable
private fun CoverThumbnail(path: String?, featured: Boolean) {
    val bitmap by produceState<ImageBitmap?>(null, path) {
        value = withContext(Dispatchers.IO) { path?.let { BitmapFactory.decodeFile(it)?.asImageBitmap() } }
    }
    val shape = RoundedCornerShape(6.dp)
    Box(
        modifier = Modifier
            .width(if (featured) 72.dp else 42.dp)
            .height(if (featured) 100.dp else 56.dp)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh),
        contentAlignment = Alignment.Center
    ) {
        val cover = bitmap
        if (cover != null) {
            Image(cover, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        } else {
            Icon(Icons.Outlined.AutoStories, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun documentMetadata(entry: PdfHistoryEntry): String {
    val document = entry.document
    val type = DocumentFormat.from(document).displayName
    val size = document.sizeBytes?.takeIf { it > 0 }?.let { Formatter.formatShortFileSize(LocalContext.current, it) }
    val now = System.currentTimeMillis()
    val lastOpened = entry.lastOpenedAtEpochMillis.takeIf { it > 0 }?.let {
        if (now - it < DateUtils.MINUTE_IN_MILLIS) "Just opened"
        else DateUtils.getRelativeTimeSpanString(it, now, DateUtils.MINUTE_IN_MILLIS, DateUtils.FORMAT_ABBREV_RELATIVE).toString()
    }
    return listOfNotNull(type, size, lastOpened).joinToString(" · ")
}

internal class NowPlayingActions(
    val open: (NowPlaying) -> Unit,
    val playPause: () -> Unit,
    val previous: () -> Unit,
    val next: () -> Unit,
    val stop: () -> Unit,
)

/** Narration that keeps going after the reader closed: cover, title, page and controls. */
@Composable
private fun NowPlayingBar(nowPlaying: NowPlaying, actions: NowPlayingActions, modifier: Modifier = Modifier) {
    GlassSurface(modifier = modifier, textHeavy = true) {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable(onClickLabel = "Open book") { actions.open(nowPlaying) }
                .padding(start = 10.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            CoverThumbnail(nowPlaying.coverPath, featured = false)
            Column(Modifier.weight(1f)) {
                Text(
                    nowPlaying.document.displayName,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    if (nowPlaying.preparing) "Preparing voice" else nowPlaying.pageLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1
                )
            }
            val document = nowPlaying.source == labs.dx.readr.ui.reader.NarrationSource.DOCUMENT
            if (document) IconButton(onClick = actions.previous) {
                Icon(Icons.Outlined.SkipPrevious, contentDescription = "Previous paragraph")
            }
            IconButton(onClick = actions.playPause) {
                Icon(
                    if (nowPlaying.playing || nowPlaying.preparing) Icons.Outlined.Pause else Icons.Outlined.PlayArrow,
                    contentDescription = if (nowPlaying.playing) "Pause narration" else "Resume narration"
                )
            }
            if (document) IconButton(onClick = actions.next) {
                Icon(Icons.Outlined.SkipNext, contentDescription = "Next paragraph")
            }
            IconButton(onClick = actions.stop) {
                Icon(Icons.Outlined.Close, contentDescription = "Stop narration")
            }
        }
    }
}
