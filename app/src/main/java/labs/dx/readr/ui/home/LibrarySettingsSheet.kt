package labs.dx.readr.ui.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import labs.dx.core.domain.model.NarrationSettings
import labs.dx.core.ui.theme.readrGlassFinish
import labs.dx.readr.ui.components.ReadrAlertDialog
import labs.dx.readr.ui.components.keepSheetOverscrollInContent
import labs.dx.readr.ui.reader.BookSettings
import labs.dx.readr.ui.reader.DisplaySettingsControls
import labs.dx.readr.ui.reader.NarrationDefaultsControls
import labs.dx.readr.ui.reader.ReaderDisplaySettings

private enum class SettingsSection(val label: String) { Reading("Reading"), Listening("Listening") }

/** App settings: the defaults every new book opens with. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun LibrarySettingsSheet(
    defaults: BookSettings,
    onDisplayChange: ((ReaderDisplaySettings) -> ReaderDisplaySettings) -> Unit,
    onNarrationChange: ((NarrationSettings) -> NarrationSettings) -> Unit,
    onRestoreBuiltIn: () -> Unit,
    onApplyToAllBooks: () -> Unit,
    onDismiss: () -> Unit
) {
    val shape = RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp)
    var section by rememberSaveable { mutableStateOf(SettingsSection.Reading) }
    var confirmApplyAll by rememberSaveable { mutableStateOf(false) }
    var appliedToAll by rememberSaveable { mutableStateOf(false) }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        sheetMaxWidth = 640.dp,
        shape = shape,
        containerColor = MaterialTheme.colorScheme.surface,
        tonalElevation = 0.dp,
        dragHandle = null
    ) {
        Column(Modifier.fillMaxWidth().readrGlassFinish(shape, MaterialTheme.colorScheme.surfaceContainerLow)) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Settings", modifier = Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
                IconButton(onClick = onDismiss) { Icon(Icons.Outlined.Close, contentDescription = "Close settings") }
            }
            Column(
                modifier = Modifier.fillMaxWidth().keepSheetOverscrollInContent().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text(
                    "Defaults for new books. A book keeps its own changes once you adjust it in the reader.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    SettingsSection.entries.forEachIndexed { index, entry ->
                        SegmentedButton(
                            selected = section == entry,
                            onClick = { section = entry },
                            shape = SegmentedButtonDefaults.itemShape(index, SettingsSection.entries.size)
                        ) { Text(entry.label) }
                    }
                }
                when (section) {
                    SettingsSection.Reading -> DisplaySettingsControls(defaults.display, onDisplayChange)
                    SettingsSection.Listening -> NarrationDefaultsControls(defaults.narration ?: NarrationSettings(), onNarrationChange)
                }
                HorizontalDivider()
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    OutlinedButton(onClick = { confirmApplyAll = true }) {
                        Text(if (appliedToAll) "Applied to all books" else "Apply to all books")
                    }
                    TextButton(onClick = onRestoreBuiltIn) { Text("Restore Readr display defaults") }
                }
            }
        }
    }
    if (confirmApplyAll) {
        ReadrAlertDialog(
            onDismissRequest = { confirmApplyAll = false },
            title = { Text("Apply to all books?") },
            text = { Text("Every book in your library will use these defaults. Changes you made to individual books are cleared. Highlights, notes and reading positions are kept.") },
            confirmButton = {
                TextButton(onClick = {
                    onApplyToAllBooks()
                    appliedToAll = true
                    confirmApplyAll = false
                }) { Text("Apply") }
            },
            dismissButton = { TextButton(onClick = { confirmApplyAll = false }) { Text("Cancel") } }
        )
    }
}
