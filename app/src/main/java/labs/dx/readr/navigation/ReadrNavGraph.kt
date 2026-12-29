package labs.dx.readr.navigation

import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import labs.dx.readr.intake.DocumentIntake
import labs.dx.readr.intake.IntakeDialogs
import labs.dx.readr.ui.home.HomeScreen
import labs.dx.readr.ui.reader.ReaderScreen

private object Routes {
    const val HOME = "home"
    const val READER = "reader/{uri}?page={page}"

    fun reader(uri: String, page: Int? = null): String =
        "reader/${Uri.encode(uri)}" + if (page != null) "?page=$page" else ""
}

@Composable
fun ReadrNavGraph(intake: DocumentIntake) {
    val navController = rememberNavController()
    val openRequest by intake.openRequests.collectAsStateWithLifecycle()

    // Documents from other apps and readr:// links open over the library, so Back lands there.
    LaunchedEffect(openRequest) {
        val request = openRequest ?: return@LaunchedEffect
        navController.navigate(Routes.reader(request.uriString, request.page)) {
            // Replaces an open reader, if any.
            popUpTo(Routes.HOME)
        }
        intake.consume(request)
    }

    NavHost(
        navController = navController,
        startDestination = Routes.HOME
    ) {
        composable(Routes.HOME) {
            HomeScreen(
                onOpenPdf = { uri -> navController.navigate(Routes.reader(uri)) }
            )
        }

        composable(
            route = Routes.READER,
            arguments = listOf(
                navArgument("uri") { type = NavType.StringType },
                navArgument("page") { type = NavType.IntType; defaultValue = -1 },
            )
        ) { entry ->
            val page = entry.arguments?.getInt("page")?.takeIf { it >= 0 }
            ReaderScreen(startPage = page, onNavigateBack = { navController.popBackStack() })
        }
    }

    IntakeDialogs(intake)
}
