package com.ikunbridge.app.navigation

import androidx.compose.runtime.Composable
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.ikunbridge.app.ui.connection.ConnectionScreen
import com.ikunbridge.app.ui.gallery.GalleryScreen
import com.ikunbridge.app.ui.detail.PhotoDetailScreen
import com.ikunbridge.app.ui.settings.SettingsScreen

object Routes {
    const val CONNECTION = "connection"
    const val GALLERY = "gallery"
    const val SETTINGS = "settings"
    const val DETAIL = "detail/{handle}"
    fun detail(handle: Int) = "detail/$handle"
}

@Composable
fun AppNavigation(navController: NavHostController = rememberNavController()) {
    NavHost(navController = navController, startDestination = Routes.CONNECTION) {
        composable(Routes.CONNECTION) {
            ConnectionScreen(
                onConnected = {
                    navController.navigate(Routes.GALLERY) {
                        popUpTo(Routes.CONNECTION) { inclusive = true }
                    }
                }
            )
        }
        composable(Routes.GALLERY) {
            GalleryScreen(
                onPhotoClick = { handle ->
                    navController.navigate(Routes.detail(handle))
                },
                onSettingsClick = {
                    navController.navigate(Routes.SETTINGS)
                },
                onDisconnected = {
                    navController.navigate(Routes.CONNECTION) {
                        popUpTo(0) { inclusive = true }
                    }
                }
            )
        }
        composable(Routes.SETTINGS) {
            SettingsScreen(onBack = { navController.popBackStack() })
        }
        composable(
            Routes.DETAIL,
            arguments = listOf(navArgument("handle") { type = NavType.IntType })
        ) { backStackEntry ->
            val handle = backStackEntry.arguments?.getInt("handle") ?: return@composable
            PhotoDetailScreen(
                handle = handle,
                onBack = { navController.popBackStack() }
            )
        }
    }
}
