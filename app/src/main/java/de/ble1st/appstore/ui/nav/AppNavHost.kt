package de.ble1st.appstore.ui.nav

import androidx.compose.runtime.Composable
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import de.ble1st.appstore.ui.catalog.CatalogScreen
import de.ble1st.appstore.ui.catalog.CatalogViewModel
import de.ble1st.appstore.ui.settings.LizenzScreen
import de.ble1st.appstore.ui.settings.SettingsScreen
import de.ble1st.appstore.ui.settings.SettingsViewModel

private object Routes {
    const val CATALOG = "catalog"
    const val SETTINGS = "settings"
    const val LIZENZEN = "lizenzen"
}

@Composable
fun AppNavHost() {
    val navController = rememberNavController()

    NavHost(navController = navController, startDestination = Routes.CATALOG) {
        composable(Routes.CATALOG) {
            val viewModel: CatalogViewModel = viewModel()
            CatalogScreen(viewModel = viewModel, onOpenSettings = { navController.navigate(Routes.SETTINGS) })
        }
        composable(Routes.SETTINGS) {
            val viewModel: SettingsViewModel = viewModel()
            SettingsScreen(
                viewModel = viewModel,
                onBack = { navController.popBackStack() },
                onOpenLizenzen = { navController.navigate(Routes.LIZENZEN) },
            )
        }
        composable(Routes.LIZENZEN) {
            LizenzScreen(onBack = { navController.popBackStack() })
        }
    }
}
