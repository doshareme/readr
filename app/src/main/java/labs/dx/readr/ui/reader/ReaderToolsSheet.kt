package labs.dx.readr.ui.reader

import android.hardware.Sensor
import android.hardware.SensorManager
import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoStories
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Headphones
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.FilterChip
import androidx.compose.ui.draw.clip
import kotlin.math.roundToInt
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import labs.dx.core.domain.model.PhononTtsModelStatus
import labs.dx.core.domain.model.PlaybackState
import labs.dx.core.domain.model.PocketTtsModelStatus
import labs.dx.core.ui.theme.readrGlassFinish
import labs.dx.core.ui.theme.readrTextFieldColors
import labs.dx.readr.ui.components.ReadrAlertDialog
import labs.dx.readr.ui.components.keepSheetOverscrollInContent
import labs.dx.readr.ui.components.SelectionMenu
import labs.dx.readr.ui.components.SelectionOption
import labs.dx.readr.ui.home.CloudVoiceOptions
import labs.dx.tts.engine.PhononCpuSupport
import labs.dx.tts.engine.PhononTtsEngine
import labs.dx.tts.engine.PocketTtsEngine
import labs.dx.tts.engine.TtsFeatures
import labs.dx.readr.ai.AskModelStore

internal enum class ReaderPanel(val title: String, val icon: ImageVector) {
    Playback("Playback settings", Icons.Outlined.Headphones),
    Reading("Reading options", Icons.Outlined.AutoStories),
    Display("Display", Icons.Outlined.Palette),
    Notes("Notes and highlights", Icons.Outlined.EditNote),
    Summary("Document summary", Icons.Outlined.Description),
    Guide("Ask about this page", Icons.Outlined.ChatBubbleOutline)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReaderToolsSheet(
    panel: ReaderPanel,
    state: ReaderUiState,
    viewModel: ReaderViewModel,
    visiblePage: Int,
    pdfDocument: Boolean,
    onDismiss: () -> Unit,
    onListenFromPage: () -> Unit,
    onPreviousParagraph: () -> Unit,
    onNextParagraph: () -> Unit,
    onChoosePhononModel: () -> Unit,
    onOpenAnnotation: (ReaderAnnotation) -> Unit = {},
    onEditAnnotation: (ReaderAnnotation) -> Unit = {}
) {
    val shape = RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        sheetMaxWidth = 640.dp,
        shape = shape,
        containerColor = MaterialTheme.colorScheme.surface,
        tonalElevation = 0.dp,
        dragHandle = null
    ) {
        Column(
            Modifier.fillMaxWidth()
                .readrGlassFinish(shape, MaterialTheme.colorScheme.surfaceContainerLow)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    panel.title,
                    modifier = Modifier.weight(1f).semantics { heading() },
                    style = MaterialTheme.typography.headlineSmall
                )
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Outlined.Close, contentDescription = "Close ${panel.title.lowercase()}")
                }
            }
            Column(
                modifier = Modifier.fillMaxWidth().keepSheetOverscrollInContent().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                when (panel) {
                    ReaderPanel.Playback -> PlaybackSettings(state, viewModel, onPreviousParagraph, onNextParagraph, onChoosePhononModel)
                    ReaderPanel.Reading -> ReadingOptions(state, viewModel, visiblePage, pdfDocument, onListenFromPage)
                    ReaderPanel.Display -> DisplayOptions(
                        display = state.display,
                        onChange = viewModel::updateDisplay,
                        onSaveAsDefault = viewModel::saveSettingsAsDefault,
                        onResetToDefault = viewModel::resetSettingsToDefault
                    )
                    ReaderPanel.Notes -> NotesOptions(state.annotations, onOpenAnnotation, onEditAnnotation, viewModel::deleteAnnotation)
                    ReaderPanel.Summary -> SummaryOptions(state, viewModel, onDismiss)
                    ReaderPanel.Guide -> GuideOptions(state, visiblePage, viewModel, onDismiss)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PlaybackSettings(
    state: ReaderUiState,
    viewModel: ReaderViewModel,
    onPreviousParagraph: () -> Unit,
    onNextParagraph: () -> Unit,
    onChoosePhononModel: () -> Unit
) {
    val settings = state.settings
    val playback = state.playbackState
    val canSeek = playback != PlaybackState.Preparing && state.auxiliaryNarration == null
    val canStop = playback is PlaybackState.Playing || playback is PlaybackState.Paused || playback == PlaybackState.Preparing
    var speed by remember(settings.speechRate) { mutableStateOf(settings.speechRate) }

    SettingSlider(
        label = "Speed",
        summary = "${"%.2f".format(speed).trimEnd('0').trimEnd('.', ',')}×",
        value = speed,
        onValueChange = { speed = it },
        range = 0.5f..2f,
        onValueChangeFinished = { viewModel.updateSpeechRate(speed) }
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        OutlinedButton(onClick = onPreviousParagraph, enabled = canSeek) { Text("Previous paragraph") }
        OutlinedButton(onClick = onNextParagraph, enabled = canSeek) { Text("Next paragraph") }
        if (canStop) TextButton(onClick = viewModel::onStopTapped) { Text("Stop playback") }
    }
    HorizontalDivider()
    if (TtsFeatures.cloudVoice) {
        SettingSwitch(
            title = "Cloud voice",
            detail = "Streams narration with Rumik. Requires internet access.",
            checked = settings.useCloudTts,
            onChange = viewModel::updateCloudTts
        )
    }
    if (settings.useCloudTts && TtsFeatures.cloudVoice) {
        CloudVoiceOptions(settings.cloudVoice, viewModel::updateCloudVoice)
    } else {
        VoiceSelection(
            label = "Voice",
            value = settings.voiceName.orEmpty(),
            options = state.voices.map {
                SelectionOption(
                    it.voiceName,
                    it.displayName,
                    detail = if (it.requiresNetwork) "Requires internet" else null
                )
            },
            onSelect = viewModel::updateVoice
        )
        if (state.voices.isEmpty()) {
            ToolDetail(
                if (TtsFeatures.cloudVoice) "Check that a text-to-speech engine is installed, or try cloud voice."
                else "Voices are still loading. Close and reopen this panel in a moment."
            )
        }
        val pocketSelected = settings.voiceName == PocketTtsEngine.VoiceName
        val pocketStatus = state.pocketTtsModelStatus
        if (pocketSelected || pocketStatus !is PocketTtsModelStatus.NotInstalled && pocketStatus !is PocketTtsModelStatus.Ready) {
            PocketVoiceStatus(pocketStatus, viewModel::retryPocketTtsModelInstall)
        }
        if (pocketSelected) {
            PocketVoiceOptions(state, viewModel)
        }
        // Phonon runs on every arm64 phone; only 32-bit and pre-AVX2 x86 CPUs leave it out.
        val phononSupported = PhononCpuSupport.isSupported
        val phononSelected = phononSupported && settings.voiceName == PhononTtsEngine.VoiceName
        val phononStatus = state.phononTtsModelStatus
        if (phononSupported && phononSelected || phononStatus !is PhononTtsModelStatus.NotInstalled && phononStatus !is PhononTtsModelStatus.Ready) {
            PhononVoiceStatus(phononStatus, viewModel::retryPhononTtsModelInstall, onChoosePhononModel)
        }
        if (phononSelected) {
            PhononVoiceOptions(state, viewModel)
            if (PhononCpuSupport.usesBaselineBuild) ToolDetail(PhononSlowCpuNote)
        }
        if (!phononSupported) {
            ToolDetail(PhononUnavailableNote)
        }
    }
    if (TtsFeatures.storyMode) {
        SettingSwitch(
            title = "Story Mode",
            detail = "Uses cloud narration and adds ambient sounds when the text matches a sound cue.",
            checked = settings.storyMode,
            onChange = viewModel::updateStoryMode
        )
    }
}

@Composable
private fun PocketVoiceStatus(status: PocketTtsModelStatus, onRetry: () -> Unit) {
    when (status) {
        PocketTtsModelStatus.NotInstalled -> ToolDetail("Pocket-TTS downloads its model when selected.")
        PocketTtsModelStatus.Downloading -> ToolProgress("Downloading Pocket-TTS model")
        PocketTtsModelStatus.Extracting -> ToolProgress("Unpacking Pocket-TTS model")
        PocketTtsModelStatus.Ready -> ToolDetail("Pocket-TTS is ready. Speech runs on this device.")
        is PocketTtsModelStatus.DownloadingSpeaker -> ToolProgress("Downloading ${status.displayName}")
        is PocketTtsModelStatus.DownloadProgress -> {
            val context = LocalContext.current
            val received = Formatter.formatShortFileSize(context, status.downloadedBytes)
            val total = status.totalBytes?.takeIf { it > 0L }
            if (total == null) {
                ToolProgress("Downloading Pocket-TTS · $received received")
            } else {
                ToolProgress(
                    "Downloading Pocket-TTS · $received of ${Formatter.formatShortFileSize(context, total)}",
                    fraction = (status.downloadedBytes.toFloat() / total).coerceIn(0f, 1f)
                )
            }
        }
        is PocketTtsModelStatus.Failed -> {
            ToolError(status.message)
            OutlinedButton(onClick = onRetry) { Text("Retry voice download") }
        }
    }
}

@Composable
private fun PocketVoiceOptions(state: ReaderUiState, viewModel: ReaderViewModel) {
    VoiceSelection(
        label = "Pocket-TTS language",
        value = state.settings.pocketLanguage,
        options = PocketTtsEngine.Languages.map {
            SelectionOption(it.id, it.displayName, enabled = it.available, detail = if (it.available) null else "Unavailable in this build")
        },
        onSelect = viewModel::updatePocketLanguage
    )
    VoiceSelection(
        label = "Pocket-TTS speaker",
        value = state.settings.pocketSpeakerId,
        options = PocketTtsEngine.Speakers.map { speaker ->
            val downloading = (state.pocketTtsModelStatus as? PocketTtsModelStatus.DownloadingSpeaker)
                ?.displayName == speaker.displayName
            val detail = when {
                downloading -> "Downloading"
                speaker.id in state.pocketDownloadedSpeakerIds -> "On this device"
                speaker.attribution != null -> "Downloads when selected"
                else -> "Included"
            }
            SelectionOption(speaker.id, speaker.displayName, detail = detail)
        },
        onSelect = viewModel::updatePocketSpeaker
    )
    PocketTtsEngine.Speakers.firstOrNull { it.id == state.settings.pocketSpeakerId }?.attribution?.let {
        ToolDetail("Voice sample provided by $it.")
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PhononVoiceStatus(status: PhononTtsModelStatus, onRetry: () -> Unit, onChooseModel: () -> Unit) {
    when (status) {
        PhononTtsModelStatus.NotInstalled -> ToolDetail("Phonon downloads its 65 MB model when selected.")
        PhononTtsModelStatus.Downloading -> ToolProgress("Downloading Phonon model")
        PhononTtsModelStatus.Importing -> ToolProgress("Copying and checking model files")
        PhononTtsModelStatus.Ready -> ToolDetail("Phonon is ready. Speech runs on this device.")
        is PhononTtsModelStatus.DownloadProgress -> {
            val context = LocalContext.current
            val received = Formatter.formatShortFileSize(context, status.downloadedBytes)
            val total = status.totalBytes?.takeIf { it > 0L }
            if (total == null) {
                ToolProgress("Downloading Phonon · $received received")
            } else {
                ToolProgress(
                    "Downloading Phonon · $received of ${Formatter.formatShortFileSize(context, total)}",
                    fraction = (status.downloadedBytes.toFloat() / total).coerceIn(0f, 1f)
                )
            }
        }
        is PhononTtsModelStatus.Failed -> {
            ToolError(status.message)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onRetry) { Text("Retry model download") }
                TextButton(onClick = onChooseModel) { Text("Use a model folder") }
            }
        }
    }
}

@Composable
private fun PhononVoiceOptions(state: ReaderUiState, viewModel: ReaderViewModel) {
    if (state.phononTtsVoices.isNotEmpty()) {
        VoiceSelection(
            label = "Phonon speaker",
            value = state.settings.phononSpeaker,
            options = state.phononTtsVoices.map { speaker ->
                val detail = when {
                    speaker.isDownloading -> "Downloading"
                    speaker.isDownloaded -> "On this device"
                    else -> "Downloads when selected"
                }
                SelectionOption(speaker.id, speaker.displayName, detail = detail)
            },
            onSelect = viewModel::updatePhononSpeaker
        )
        state.phononTtsVoices.firstOrNull { it.id == state.settings.phononSpeaker }?.errorMessage?.let { ToolError(it) }
    }
}

@Composable
private fun ReadingOptions(
    state: ReaderUiState,
    viewModel: ReaderViewModel,
    visiblePage: Int,
    pdfDocument: Boolean,
    onListenFromPage: () -> Unit
) {
    Button(onClick = onListenFromPage, enabled = !state.narrationInitializing) {
        Text("Listen from page ${visiblePage + 1}")
    }
    ToolDetail("Double-tap a word on the page to start listening there. Tap the page to show or hide the controls, or touch and hold to hide them while you hold.")
    HorizontalDivider()
    SettingSwitch(
        title = "OCR mode",
        detail = OcrModeDetail,
        checked = state.settings.ocrMode,
        onChange = viewModel::updateOcrMode
    )
    state.ocrPage?.let { ToolProgress("Recognising text on page ${it + 1}") }
    if (pdfDocument) {
        HorizontalDivider()
        SettingSwitch(
            title = "Research Paper Mode",
            detail = "Detects two-column layouts on your device and reads across columns in order.",
            checked = state.settings.researchPaperMode,
            onChange = viewModel::updateResearchPaperMode
        )
        HorizontalDivider()
        SettingSwitch(
            title = "Skip headers and footers",
            detail = "Leaves out text near page edges, including most running headers and page numbers.",
            checked = state.settings.excludePageFurniture,
            onChange = viewModel::updateExcludePageFurniture
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DisplayOptions(
    display: ReaderDisplaySettings,
    onChange: ((ReaderDisplaySettings) -> ReaderDisplaySettings) -> Unit,
    onSaveAsDefault: () -> Unit,
    onResetToDefault: () -> Unit
) {
    var savedAsDefault by remember { mutableStateOf(false) }
    fun change(transform: (ReaderDisplaySettings) -> ReaderDisplaySettings) {
        savedAsDefault = false
        onChange(transform)
    }
    ToolDetail("These settings are saved for this book.")
    DisplaySettingsControls(display, ::change, showZoom = true, onZoomChange = { zoom -> onChange { it.copy(zoom = zoom) } })
    HorizontalDivider()
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        OutlinedButton(onClick = {
            onSaveAsDefault()
            savedAsDefault = true
        }) { Text(if (savedAsDefault) "Saved for new books" else "Use for new books") }
        TextButton(onClick = {
            onResetToDefault()
            savedAsDefault = false
        }) { Text("Reset to default") }
    }
    ToolDetail("New books open with your default settings, including voice and speed. Change the defaults any time from Settings in the library.")
}

/** Display controls shared by the reader's Display panel and the library's default settings. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DisplaySettingsControls(
    display: ReaderDisplaySettings,
    change: ((ReaderDisplaySettings) -> ReaderDisplaySettings) -> Unit,
    showZoom: Boolean = false,
    onZoomChange: (Float) -> Unit = {}
) {
    SectionLabel("Page colour")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        PageTheme.entries.forEach { theme ->
            ThemeSwatch(theme, selected = display.theme == theme) { change { it.copy(theme = theme) } }
        }
    }
    SettingSwitch(
        title = "Dark pages in dark mode",
        detail = "When the phone uses dark theme, light page colours switch to Dark.",
        checked = display.darkPagesInDarkMode,
        onChange = { checked -> change { it.copy(darkPagesInDarkMode = checked) } }
    )
    HorizontalDivider()
    SectionLabel("Layout")
    ChipRow(PageLayout.entries, display.layout, { it.label }) { layout -> change { it.copy(layout = layout) } }
    ToolDetail(display.layout.detail)
    SectionLabel("Pages side by side")
    ChipRow(PagesPerView.entries, display.pagesPerView, { it.label }) { value -> change { it.copy(pagesPerView = value) } }
    SectionLabel("Page size")
    ChipRow(PageFit.entries, display.fit, { it.label }) { fit -> change { it.copy(fit = fit) } }
    ToolDetail(display.fit.detail)
    if (display.layout == PageLayout.Paged) {
        SectionLabel("Page turn")
        ChipRow(PageTurnEffect.entries, display.pageTurn, { it.label }) { effect -> change { it.copy(pageTurn = effect) } }
    }
    // The Pages layout never shows glass edges, so the option only appears for scrolling.
    if (display.layout != PageLayout.Paged) {
        SettingSwitch(
            title = "Glass edges",
            detail = "Pages fade and bend like glass where they meet the toolbar and player, and ripple as you scroll.",
            checked = display.edgeEffect,
            onChange = { checked -> change { it.copy(edgeEffect = checked) } }
        )
    }
    SectionLabel("Margins")
    ChipRow(PageMargins.entries, display.margins, { it.label }) { margins -> change { it.copy(margins = margins) } }
    if (showZoom && display.layout == PageLayout.Continuous) {
        var zoom by remember(display.zoom) { mutableStateOf(display.zoom) }
        SettingSlider(
            label = "Zoom",
            summary = "${(zoom * 100).roundToInt()}%",
            value = zoom,
            onValueChange = { zoom = it },
            range = ReaderDisplaySettings.MinZoom..ReaderDisplaySettings.MaxZoom,
            onValueChangeFinished = { onZoomChange(zoom) }
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { ToolDetail("Pinch with two fingers to zoom. Books always open at 100%.") }
            TextButton(onClick = { onZoomChange(1f) }, enabled = display.zoom != 1f) { Text("100%") }
        }
    }
    HorizontalDivider()
    SectionLabel("Device")
    SettingSwitch(
        title = "Hide controls while reading",
        detail = "Scrolling hides the toolbar, player and system bars. Tap the page to bring them back.",
        checked = display.autoHideControls,
        onChange = { checked -> change { it.copy(autoHideControls = checked) } }
    )
    SettingSwitch(
        title = "Keep screen on",
        detail = "Stops the screen from turning off while this document is open.",
        checked = display.keepScreenOn,
        onChange = { checked -> change { it.copy(keepScreenOn = checked) } }
    )
    SettingSwitch(
        title = "Volume keys turn pages",
        detail = "Volume down goes forward and volume up goes back. Volume keys control volume while listening.",
        checked = display.volumeKeysTurnPages,
        onChange = { checked -> change { it.copy(volumeKeysTurnPages = checked) } }
    )
    HandsFreeControls(display, change)
    SectionLabel("Screen rotation")
    ChipRow(ReaderOrientation.entries, display.orientation, { it.label }) { value -> change { it.copy(orientation = value) } }
    SettingSwitch(
        title = "Use system brightness",
        detail = "Turn off to set a brightness just for reading.",
        checked = display.brightness == null,
        onChange = { checked -> change { it.copy(brightness = if (checked) null else 0.5f) } }
    )
    display.brightness?.let { current ->
        var brightness by remember(current) { mutableStateOf(current) }
        SettingSlider(
            label = "Brightness",
            summary = "${(brightness * 100).roundToInt()}%",
            value = brightness,
            onValueChange = {
                brightness = it
                change { settings -> settings.copy(brightness = it) }
            },
            range = 0.02f..1f,
            onValueChangeFinished = {}
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> ChipRow(options: List<T>, selected: T?, label: (T) -> String, onSelect: (T) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        options.forEach { option ->
            FilterChip(selected = option == selected, onClick = { onSelect(option) }, label = { Text(label(option)) })
        }
    }
}

@Composable
private fun NotesOptions(
    annotations: List<ReaderAnnotation>,
    onOpen: (ReaderAnnotation) -> Unit,
    onEdit: (ReaderAnnotation) -> Unit,
    onDelete: (String) -> Unit
) {
    if (annotations.isEmpty()) {
        ToolDetail("Press and hold a word, drag to select text, then choose Highlight or Add note.")
        return
    }
    annotations.forEach { annotation ->
        Surface(
            onClick = { onOpen(annotation) },
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.surfaceContainerHigh
        ) {
            Row(Modifier.fillMaxWidth().padding(start = 12.dp, top = 10.dp, bottom = 6.dp, end = 4.dp)) {
                Box(
                    Modifier.padding(top = 4.dp).size(width = 4.dp, height = 36.dp)
                        .clip(RoundedCornerShape(2.dp)).background(annotation.color.color)
                )
                Column(Modifier.weight(1f).padding(start = 10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("Page ${annotation.pageIndex + 1}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(annotation.text, style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    if (annotation.note.isNotBlank()) {
                        Text(annotation.note, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
                    }
                    Row {
                        TextButton(onClick = { onEdit(annotation) }) { Text("Edit") }
                        TextButton(onClick = { onDelete(annotation.id) }) { Text("Delete") }
                    }
                }
            }
        }
    }
}

@Composable
private fun ThemeSwatch(theme: PageTheme, selected: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier
            .clip(MaterialTheme.shapes.medium)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(4.dp)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .background(theme.swatch)
                .border(if (selected) 3.dp else 1.dp, if (selected) colors.primary else colors.outlineVariant, CircleShape)
        ) {
            Text("Aa", color = theme.ink, style = MaterialTheme.typography.titleMedium)
        }
        Text(theme.label, style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SummaryOptions(state: ReaderUiState, viewModel: ReaderViewModel, onDismiss: () -> Unit) {
    val summary = state.summaryText?.takeIf { it.isNotBlank() }
    val summaryPlaying = state.auxiliaryNarration == NarrationSource.SUMMARY

    LaunchedEffect(Unit) { viewModel.checkSummarySupport() }
    if (state.summarySupported == false && summary == null) {
        ToolDetail("On-device summaries need Gemini Nano, which this phone doesn’t support. It’s available on recent flagship phones such as Pixel 9 and later.")
        return
    }
    ToolDetail("Generate a brief of this document with Gemini Nano. It runs on this phone, so the text never leaves it. Summaries are in English; long documents are summarized part by part.")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (summary == null) {
            Button(onClick = viewModel::onSummarizeTapped, enabled = !state.isSummaryLoading) {
                Text(if (state.summaryError == null) "Generate summary" else "Retry summary")
            }
        } else {
            Button(
                onClick = {
                    if (summaryPlaying) viewModel.onStopTapped() else {
                        viewModel.onPlaySummaryTapped()
                        onDismiss()
                    }
                },
                enabled = !state.isSummaryLoading
            ) { Text(if (summaryPlaying) "Stop summary" else "Listen to summary") }
            OutlinedButton(onClick = viewModel::onSummarizeTapped, enabled = !state.isSummaryLoading) {
                Text("Regenerate")
            }
        }
    }
    if (state.isSummaryLoading) ToolProgress(state.summaryProgress ?: "Generating summary")
    state.summaryError?.let { ToolError(it) }
    if (summary != null) ReplyCard("Summary", summary)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GuideOptions(
    state: ReaderUiState,
    visiblePage: Int,
    viewModel: ReaderViewModel,
    onDismiss: () -> Unit
) {
    val uriHandler = LocalUriHandler.current
    val focusManager = LocalFocusManager.current
    var showSettings by rememberSaveable { mutableStateOf(false) }
    var confirmRemoval by rememberSaveable { mutableStateOf(false) }
    val canAsk = state.assistantReady && !state.assistantBusy && !state.assistantModelLoading && state.assistantQuestion.isNotBlank()

    fun ask() {
        if (canAsk) {
            focusManager.clearFocus()
            viewModel.askAssistant(visiblePageIndex = visiblePage)
        }
    }

    val context = LocalContext.current
    LaunchedEffect(state.assistantModelInstalled) { viewModel.prepareAssistant() }

    state.assistantUnsupportedReason?.let { reason ->
        ToolDetail(reason)
        return
    }
    ToolDetail("Ask a question about page ${visiblePage + 1}. ${AskModelStore.DisplayName} runs on this phone, so your questions and the book stay on it.")
    state.assistantError?.let { ToolError(it) }
    if (state.assistantDownloading) {
        ToolProgress(
            state.assistantProgressLabel ?: "Downloading ${AskModelStore.DisplayName}",
            fraction = state.assistantProgress.takeIf { it > 0f }?.coerceIn(0f, 1f)
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (state.assistantWaitingForWifi) {
                OutlinedButton(onClick = { context.findActivity()?.let(viewModel::allowAssistantDownloadOnMobileData) }) {
                    Text("Use mobile data")
                }
            }
            TextButton(onClick = viewModel::cancelAssistantDownload) { Text("Pause download") }
        }
    } else if (!state.assistantModelInstalled) {
        ToolDetail("Ask needs a one-time download of ${AskModelStore.DisplayName} (2.8 GB). Use Wi-Fi if you can. The download resumes if it stops.")
        Button(onClick = viewModel::downloadAssistantModel) { Text("Download ${AskModelStore.DisplayName}") }
        TextButton(onClick = { uriHandler.openUri("https://huggingface.co/litert-community/Qwen3.5-4B") }) {
            Text("About the model")
        }
    } else if (state.assistantModelLoading || !state.assistantReady) {
        if (state.assistantModelLoading) {
            ToolProgress("Loading ${AskModelStore.DisplayName}. This can take up to half a minute.")
        } else {
            OutlinedButton(onClick = viewModel::prepareAssistant) { Text("Load model") }
        }
    } else {
        OutlinedTextField(
            value = state.assistantQuestion,
            onValueChange = viewModel::updateAssistantQuestion,
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Your question", maxLines = 1, overflow = TextOverflow.Ellipsis) },
            enabled = !state.assistantBusy,
            shape = MaterialTheme.shapes.medium,
            maxLines = 3,
            colors = readrTextFieldColors(),
            supportingText = {
                if (state.assistantQuestion.length >= MaxGuideQuestionLength) {
                    Text("Maximum $MaxGuideQuestionLength characters")
                }
            },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { ask() })
        )
        Button(onClick = ::ask, enabled = canAsk) { Text("Ask") }
        if (state.assistantBusy) {
            ToolProgress("Writing an answer")
            TextButton(onClick = viewModel::stopAssistantAnswer) { Text("Stop") }
        }
        if (state.assistantReply.isNotBlank()) {
            ReplyCard(state.assistantLastQuestion, state.assistantReply)
            OutlinedButton(
                onClick = {
                    if (state.auxiliaryNarration == NarrationSource.GUIDE) {
                        viewModel.onStopTapped()
                    } else {
                        viewModel.onPlayAssistantReply()
                        onDismiss()
                    }
                },
                enabled = !state.assistantBusy
            ) {
                Text(if (state.auxiliaryNarration == NarrationSource.GUIDE) "Stop answer" else "Listen to answer")
            }
        }
        HorizontalDivider()
        TextButton(onClick = { showSettings = !showSettings }, enabled = !state.assistantBusy) {
            Text(if (showSettings) "Hide model options" else "Model options")
        }
        if (showSettings) {
            ReplyCard("Model", "${AskModelStore.DisplayName} · Mixed INT4 · on this phone")
            TextButton(onClick = { confirmRemoval = true }, enabled = !state.assistantBusy) {
                Text("Remove model", color = MaterialTheme.colorScheme.error)
            }
            GuideSettings(state, viewModel)
        }
    }

    if (confirmRemoval) {
        ReadrAlertDialog(
            onDismissRequest = { confirmRemoval = false },
            title = { Text("Remove ${AskModelStore.DisplayName}?") },
            text = { Text("This frees 2.8 GB. Ask needs the model downloaded again to work.") },
            dismissButton = { TextButton(onClick = { confirmRemoval = false }) { Text("Cancel") } },
            confirmButton = {
                TextButton(onClick = { confirmRemoval = false; viewModel.removeAssistantModel() }) { Text("Remove") }
            }
        )
    }
}

@Composable
private fun GuideSettings(state: ReaderUiState, viewModel: ReaderViewModel) {
    VoiceSelection(
        label = "Answer style",
        value = state.assistantStyle,
        options = listOf("Explain clearly", "Give a short summary", "Explore themes", "Define key terms")
            .map { SelectionOption(it, it) },
        onSelect = viewModel::updateAssistantStyle
    )
    SettingSlider("Creativity", "%.2f".format(state.assistantTemperature), state.assistantTemperature, viewModel::updateAssistantTemperature, 0f..1f)
    SettingSlider(
        "Answer length",
        "${state.assistantMaxTokens} tokens",
        state.assistantMaxTokens.toFloat(),
        { viewModel.updateAssistantMaxTokens(it.toInt()) },
        96f..512f,
        steps = 12
    )
    SettingSlider("Sampling breadth", state.assistantTopK.toString(), state.assistantTopK.toFloat(), { viewModel.updateAssistantTopK(it.toInt()) }, 8f..64f, steps = 6)
    ToolDetail("Changes apply to your next question.")
}

@Composable
private fun SettingSwitch(title: String, detail: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth()
            .readrGlassFinish(MaterialTheme.shapes.medium, MaterialTheme.colorScheme.surfaceContainerLow)
            .toggleable(value = checked, role = Role.Switch, onValueChange = onChange)
            .heightIn(min = 58.dp).padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            ToolDetail(detail)
        }
        Switch(checked = checked, onCheckedChange = null)
    }
}

@Composable
private fun SettingSlider(
    label: String,
    summary: String,
    value: Float,
    onValueChange: (Float) -> Unit,
    range: ClosedFloatingPointRange<Float>,
    steps: Int = 0,
    onValueChangeFinished: (() -> Unit)? = null
) {
    Column(
        Modifier.fillMaxWidth()
            .readrGlassFinish(MaterialTheme.shapes.medium, MaterialTheme.colorScheme.surfaceContainerLow)
            .padding(horizontal = 12.dp, vertical = 8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(label, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            Text(summary, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        }
        Slider(
            value = value.coerceIn(range),
            onValueChange = onValueChange,
            valueRange = range,
            steps = steps,
            onValueChangeFinished = onValueChangeFinished,
            modifier = Modifier.semantics { contentDescription = label }
        )
    }
}

@Composable
private fun VoiceSelection(label: String, value: String, options: List<SelectionOption>, onSelect: (String) -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    SelectionMenu(label, value, options.distinctBy { it.value }, expanded, { expanded = it }, onSelect)
}

/** Wave, tilt and flip; each shown only when the phone has the sensor for it. */
@Composable
private fun HandsFreeControls(
    display: ReaderDisplaySettings,
    change: ((ReaderDisplaySettings) -> ReaderDisplaySettings) -> Unit,
) {
    val context = LocalContext.current
    val sensors = remember(context) { context.getSystemService(SensorManager::class.java) }
    val hasProximity = remember(sensors) { sensors?.getDefaultSensor(Sensor.TYPE_PROXIMITY) != null }
    val hasAccelerometer = remember(sensors) { sensors?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) != null }

    if (hasProximity) {
        SettingSwitch(
            title = "Wave to turn the page",
            detail = "Wave a hand over the top of the phone, near the earpiece, for the next page.",
            checked = display.wavePageTurn,
            onChange = { checked -> change { it.copy(wavePageTurn = checked) } }
        )
    }
    if (hasAccelerometer) {
        SettingSwitch(
            title = "Tilt to turn pages",
            detail = "In the Pages layout, tip the phone to the right for the next page and to the left for the previous one.",
            checked = display.tiltPageTurn,
            onChange = { checked -> change { it.copy(tiltPageTurn = checked) } }
        )
        SettingSwitch(
            title = "Flip to pause listening",
            detail = "Lay the phone face down to pause narration. Pick it up again to carry on.",
            checked = display.flipToPause,
            onChange = { checked -> change { it.copy(flipToPause = checked) } }
        )
    }
}

@Composable
private fun ToolDetail(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun ToolError(message: String) {
    ReplyCard("Something went wrong", message, isError = true)
}

@Composable
private fun ToolProgress(label: String, fraction: Float? = null) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, style = MaterialTheme.typography.labelLarge)
        if (fraction == null) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        } else {
            LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
        }
    }
}

@Composable
internal fun ReplyCard(title: String, body: String, isError: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.medium
    var expanded by rememberSaveable { mutableStateOf(false) }
    var overflows by remember(body) { mutableStateOf(false) }
    var titleOverflows by remember(title) { mutableStateOf(false) }
    val preview = remember(body) { body.take(900).trimEnd() }
    val clipped = body.length > 900
    Surface(
        modifier = Modifier.fillMaxWidth()
            .readrGlassFinish(shape, if (isError) colors.errorContainer else colors.surfaceContainer),
        color = Color.Transparent,
        contentColor = if (isError) colors.onErrorContainer else colors.onSurface,
        shape = shape
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                onTextLayout = { titleOverflows = it.hasVisualOverflow }
            )
            SelectionContainer {
                Text(
                    if (clipped) "$preview…" else preview,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 8,
                    overflow = TextOverflow.Ellipsis,
                    onTextLayout = { overflows = it.hasVisualOverflow }
                )
            }
            if (clipped || overflows || titleOverflows) {
                TextButton(onClick = { expanded = true }) {
                    Text(if (isError) "View details" else "Read full text")
                }
            }
        }
    }
    if (expanded) {
        val sections = remember(title, body) { splitDisplayText("$title\n\n$body") }
        ReadrAlertDialog(
            onDismissRequest = { expanded = false },
            title = { Text(if (isError) "Error details" else "Full text") },
            text = {
                SelectionContainer {
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(sections) { section ->
                            Text(section, modifier = Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { expanded = false }) { Text("Close") } }
        )
    }
}

private fun splitDisplayText(text: String): List<String> = buildList {
    var start = 0
    while (start < text.length) {
        var end = minOf(start + 1600, text.length)
        if (end < text.length) {
            val space = text.lastIndexOfAny(charArrayOf('\n', ' '), end - 1)
            if (space >= start + 800) end = space + 1
            if (text[end - 1].isHighSurrogate()) end--
        }
        add(text.substring(start, end))
        start = end
    }
}

/** Default narration choices for new books, shown in the library's settings. */
@Composable
internal fun NarrationDefaultsControls(
    settings: labs.dx.core.domain.model.NarrationSettings,
    change: ((labs.dx.core.domain.model.NarrationSettings) -> labs.dx.core.domain.model.NarrationSettings) -> Unit
) {
    var speed by remember(settings.speechRate) { mutableStateOf(settings.speechRate) }
    SettingSlider(
        label = "Speed",
        summary = "${"%.2f".format(speed).trimEnd('0').trimEnd('.', ',')}×",
        value = speed,
        onValueChange = { speed = it },
        range = 0.5f..2f,
        onValueChangeFinished = { change { it.copy(speechRate = speed) } }
    )
    SectionLabel("Voice")
    val selected = when {
        settings.useCloudTts && TtsFeatures.cloudVoice -> DefaultVoice.Cloud
        settings.voiceName == PocketTtsEngine.VoiceName -> DefaultVoice.Pocket
        settings.voiceName == PhononTtsEngine.VoiceName && PhononCpuSupport.isSupported -> DefaultVoice.Phonon
        else -> null
    }
    val defaultVoices = DefaultVoice.entries.filter {
        (it != DefaultVoice.Phonon || PhononCpuSupport.isSupported) && (it != DefaultVoice.Cloud || TtsFeatures.cloudVoice)
    }
    ChipRow(defaultVoices, selected, { it.label }) { voice ->
        change {
            when (voice) {
                DefaultVoice.Pocket -> it.copy(useCloudTts = false, voiceName = PocketTtsEngine.VoiceName, localeTag = "en")
                DefaultVoice.Phonon -> it.copy(useCloudTts = false, voiceName = PhononTtsEngine.VoiceName, localeTag = "en")
                DefaultVoice.Cloud -> it.copy(useCloudTts = true)
            }
        }
    }
    ToolDetail(selected?.detail ?: "Uses the phone voice chosen in a book (${settings.voiceName ?: "first available"}). Pick one here to change it.")
    if (!PhononCpuSupport.isSupported) {
        ToolDetail(PhononUnavailableNote)
    }
    if (settings.useCloudTts && TtsFeatures.cloudVoice) {
        CloudVoiceOptions(settings.cloudVoice) { voice -> change { it.copy(cloudVoice = voice) } }
    }
    HorizontalDivider()
    SettingSwitch(
        title = "Skip headers and footers",
        detail = "Leaves out text near page edges, including most running headers and page numbers.",
        checked = settings.excludePageFurniture,
        onChange = { checked -> change { it.copy(excludePageFurniture = checked) } }
    )
    SettingSwitch(
        title = "OCR mode",
        detail = OcrModeDetail,
        checked = settings.ocrMode,
        onChange = { checked -> change { it.copy(ocrMode = checked) } }
    )
    SettingSwitch(
        title = "Research paper mode",
        detail = "Detects two-column layouts and reads across columns in order.",
        checked = settings.researchPaperMode,
        onChange = { checked -> change { it.copy(researchPaperMode = checked) } }
    )
}

/** Shown instead of the Phonon voice on phones whose processor can't run it. */
private const val PhononUnavailableNote =
    "Phonon isn’t available on this phone’s processor. The Readr voice works here."

/** Shown with Phonon's options on ARMv8.0 phones, which run the slower baseline build. */
private const val PhononSlowCpuNote =
    "This phone’s processor lacks Phonon’s fast math instructions, so it uses a compatible build. If speech stutters, the Readr voice may keep up better."

private enum class DefaultVoice(val label: String, val detail: String) {
    Pocket("Readr voice", "A natural voice that runs on this device."),
    Phonon("Phonon", "A compact on-device voice. It needs its model installed."),
    Cloud("Cloud voice", "Streams narration with Rumik. Requires internet access."),
}

private const val OcrModeDetail =
    "Scanned pages, photos and comics are read with text recognition on this device, then narrated. Pages with real text are read as usual."

private tailrec fun android.content.Context.findActivity(): android.app.Activity? = when (this) {
    is android.app.Activity -> this
    is android.content.ContextWrapper -> baseContext.findActivity()
    else -> null
}
