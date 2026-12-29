package labs.dx.readr

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dagger.hilt.android.AndroidEntryPoint
import labs.dx.core.ui.theme.ReadrTheme
import labs.dx.readr.intake.DocumentIntake
import labs.dx.readr.navigation.ReadrNavGraph
import labs.dx.readr.update.AppUpdateChecker
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    @Inject lateinit var intake: DocumentIntake
    private lateinit var updateChecker: AppUpdateChecker

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        updateChecker = AppUpdateChecker(this)
        // A recreated activity (rotation, process restore) has already handled its intent.
        if (savedInstanceState == null) intake.handle(intent)
        setContent {
            ReadrTheme {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Box(Modifier.fillMaxSize()) {
                        ReadrNavGraph(intake)
                        UpdateReadySnackbar(updateChecker)
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        intake.handle(intent)
    }
}

/** Offers a restart once a background (flexible) Play update has downloaded. */
@androidx.compose.runtime.Composable
private fun androidx.compose.foundation.layout.BoxScope.UpdateReadySnackbar(checker: AppUpdateChecker) {
    val ready by checker.updateReady.collectAsStateWithLifecycle()
    val hostState = remember { SnackbarHostState() }
    LaunchedEffect(ready) {
        if (!ready) return@LaunchedEffect
        val result = hostState.showSnackbar(
            message = "An update to Readr is ready.",
            actionLabel = "Restart",
            duration = SnackbarDuration.Indefinite,
            withDismissAction = true
        )
        if (result == SnackbarResult.ActionPerformed) checker.completeUpdate()
    }
    SnackbarHost(
        hostState,
        modifier = Modifier.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.safeDrawing)
    )
}
