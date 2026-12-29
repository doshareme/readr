package labs.dx.readr.intake

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/** Progress, confirmation and errors for documents arriving from other apps or links. */
@Composable
internal fun IntakeDialogs(intake: DocumentIntake) {
    val state by intake.state.collectAsStateWithLifecycle()
    when (val current = state) {
        DocumentIntake.State.Idle -> Unit
        is DocumentIntake.State.Working -> AlertDialog(
            onDismissRequest = {},
            confirmButton = {},
            dismissButton = { TextButton(onClick = intake::cancel) { Text("Cancel") } },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        current.message,
                        style = MaterialTheme.typography.bodyLarge,
                        maxLines = 2,
                        overflow = TextOverflow.MiddleEllipsis,
                    )
                    val progress = current.progress
                    if (progress != null) {
                        LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                }
            },
        )
        is DocumentIntake.State.ConfirmDownload -> AlertDialog(
            onDismissRequest = intake::dismiss,
            title = { Text("Download document?") },
            text = {
                Text(
                    "A link wants to open a document from ${current.host.ifBlank { "the web" }}. " +
                        "Readr will download it and add it to your library.\n\n${current.url}",
                    maxLines = 8,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            confirmButton = { TextButton(onClick = intake::confirmDownload) { Text("Download") } },
            dismissButton = { TextButton(onClick = intake::dismiss) { Text("Cancel") } },
        )
        is DocumentIntake.State.Failed -> AlertDialog(
            onDismissRequest = intake::dismiss,
            title = { Text("Couldn’t open") },
            text = { Text(current.message) },
            confirmButton = { TextButton(onClick = intake::dismiss) { Text("OK") } },
        )
    }
}
