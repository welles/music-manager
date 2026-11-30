package dev.welles.musicmanager.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import dev.welles.musicmanager.AppContainer
import kotlinx.coroutines.flow.first

private object Routes {
    const val HOME = "home"
    const val SETUP = "setup"
}

/** The start screen; before a server is set up, the setup. */
@Composable
fun AppNavigation(container: AppContainer) {
    val navController = rememberNavController()

    NavHost(navController, startDestination = Routes.HOME) {
        composable(Routes.HOME) {
            LaunchedEffect(Unit) {
                // The saved configuration as loaded from storage (the state flow starts empty).
                if (container.configStore.config.first()?.isComplete != true) {
                    navController.navigate(Routes.SETUP) { popUpTo(Routes.HOME) { inclusive = true } }
                }
            }
            HomeScreen(container, onOpenSetup = { navController.navigate(Routes.SETUP) })
        }
        composable(Routes.SETUP) {
            SetupScreen(container, onDone = {
                if (!navController.popBackStack(Routes.HOME, inclusive = false)) {
                    navController.navigate(Routes.HOME) { popUpTo(Routes.SETUP) { inclusive = true } }
                }
            })
        }
    }
}
