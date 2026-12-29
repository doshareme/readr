package labs.dx.readr.ui.home

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AutoStories
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.Headphones
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import labs.dx.core.domain.model.CloudVoicePreferences
import labs.dx.core.domain.model.CloudVoiceRegion
import labs.dx.core.ui.theme.readrGlassFinish
import labs.dx.readr.ui.components.SelectionMenu
import labs.dx.tts.engine.TtsFeatures
import labs.dx.readr.ui.components.SelectionOption

@Composable
fun OnboardingScreen(
    onSkip: (CloudVoicePreferences) -> Unit,
    onPrimaryAction: (CloudVoicePreferences) -> Unit
) {
    var configureVoice by rememberSaveable { mutableStateOf(false) }
    var gender by rememberSaveable { mutableStateOf("male") }
    var age by rememberSaveable { mutableStateOf("30s") }
    var region by rememberSaveable { mutableStateOf(CloudVoiceRegion.African) }
    val voice = CloudVoicePreferences(gender, age, region)
    val scrollState = rememberScrollState()

    BackHandler(enabled = configureVoice) { configureVoice = false }
    LaunchedEffect(configureVoice) { scrollState.scrollTo(0) }

    BoxWithConstraints(
        modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
            .windowInsetsPadding(WindowInsets.safeDrawing),
        contentAlignment = Alignment.TopCenter
    ) {
        val viewportHeight = maxHeight
        Column(
            modifier = Modifier.widthIn(max = 560.dp).fillMaxWidth().verticalScroll(scrollState)
                .heightIn(min = viewportHeight)
                .padding(horizontal = 24.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(18.dp), modifier = Modifier.padding(bottom = 24.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (configureVoice) {
                        IconButton(onClick = { configureVoice = false }) {
                            Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back to welcome")
                        }
                    } else {
                        Text("Readr", style = MaterialTheme.typography.titleLarge)
                    }
                    TextButton(onClick = { onSkip(voice) }) { Text("Go to library") }
                }
                if (configureVoice) {
                    Text("Make it your voice", style = MaterialTheme.typography.headlineLarge, modifier = Modifier.semantics { heading() })
                    Text(
                        "Choose how cloud narration sounds. Cloud voices need an internet connection.",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    CloudVoiceOptions(
                        voice = voice,
                        onVoiceChange = {
                            gender = it.gender
                            age = it.age
                            region = it.region
                        }
                    )
                } else {
                    WelcomeOverview()
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(
                    onClick = { onPrimaryAction(voice) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).readrGlassFinish(CircleShape)
                ) {
                    Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.padding(end = 8.dp))
                    Text("Add document")
                }
                if (!configureVoice && TtsFeatures.cloudVoice) {
                    OutlinedButton(
                        onClick = { configureVoice = true },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).readrGlassFinish(CircleShape)
                    ) { Text("Set up cloud voice") }
                }
            }
        }
    }
}

@Composable
private fun WelcomeOverview() {
    Box(
        modifier = Modifier.padding(top = 22.dp).size(76.dp)
            .readrGlassFinish(MaterialTheme.shapes.large, MaterialTheme.colorScheme.primaryContainer),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            Icons.Outlined.AutoStories,
            contentDescription = null,
            modifier = Modifier.size(34.dp),
            tint = MaterialTheme.colorScheme.onPrimaryContainer
        )
    }
    Text("Read it. Hear it.", style = MaterialTheme.typography.displaySmall, modifier = Modifier.semantics { heading() })
    Text(
        "Open a PDF, ebook, or text file and listen as Readr follows along.",
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    Column(
        modifier = Modifier.padding(top = 4.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        IntroDetail(
            Icons.Outlined.Headphones,
            if (TtsFeatures.cloudVoice) "Listen with on-device or cloud voices" else "Listen with natural voices that run on your phone"
        )
        IntroDetail(Icons.Outlined.BookmarkBorder, "Pick up where you left off")
    }
}

@Composable
private fun IntroDetail(icon: ImageVector, text: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
internal fun CloudVoiceOptions(voice: CloudVoicePreferences, onVoiceChange: (CloudVoicePreferences) -> Unit) {
    var expandedField by rememberSaveable { mutableStateOf<String?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SelectionMenu(
            label = "Voice profile",
            selectedValue = voice.gender,
            options = listOf(SelectionOption("male", "Male"), SelectionOption("female", "Female")),
            expanded = expandedField == "gender",
            onExpandedChange = { expandedField = if (it) "gender" else null },
            onSelected = { onVoiceChange(voice.copy(gender = it)) }
        )
        SelectionMenu(
            label = "Voice age",
            selectedValue = voice.age,
            options = listOf("20s", "30s", "40s").map { SelectionOption(it, it) },
            expanded = expandedField == "age",
            onExpandedChange = { expandedField = if (it) "age" else null },
            onSelected = { onVoiceChange(voice.copy(age = it)) }
        )
        SelectionMenu(
            label = "Accent",
            selectedValue = voice.region.name,
            options = CloudVoiceRegion.entries.map { SelectionOption(it.name, it.displayName) },
            expanded = expandedField == "accent",
            onExpandedChange = { expandedField = if (it) "accent" else null },
            onSelected = { onVoiceChange(voice.copy(region = CloudVoiceRegion.valueOf(it))) }
        )
    }
}
