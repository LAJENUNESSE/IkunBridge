package com.ikunbridge.app.navigation

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.runtime.Composable
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.ikunbridge.app.ui.connection.ConnectionScreen
import com.ikunbridge.app.ui.detail.PhotoDetailScreen
import com.ikunbridge.app.ui.gallery.GalleryScreen
import com.ikunbridge.app.ui.settings.SettingsScreen
import com.ikunbridge.app.ui.theme.Motion

object Routes {
    const val CONNECTION = "connection"
    const val GALLERY = "gallery"
    const val SETTINGS = "settings"
    const val DETAIL = "detail/{handle}"
    fun detail(handle: Int) = "detail/$handle"
}

@Composable
fun AppNavigation(navController: NavHostController = rememberNavController()) {
    NavHost(
        navController = navController,
        startDestination = Routes.CONNECTION,
        enterTransition = { defaultEnter() },
        exitTransition = { defaultExit() },
        popEnterTransition = { defaultPopEnter() },
        popExitTransition = { defaultPopExit() }
    ) {
        composable(Routes.CONNECTION) {
            ConnectionScreen(
                onConnected = {
                    navController.navigate(Routes.GALLERY) {
                        popUpTo(Routes.CONNECTION) { inclusive = true }
                    }
                }
            )
        }
        composable(
            Routes.GALLERY,
            // 相册与详情同步淡入淡出
            exitTransition = {
                if (targetState.destination.route?.startsWith("detail/") == true) {
                    fadeOut(tween(165))
                } else defaultExit()
            },
            popEnterTransition = {
                if (initialState.destination.route?.startsWith("detail/") == true) {
                    fadeIn(tween(165))
                } else defaultPopEnter()
            }
        ) {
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
            arguments = listOf(navArgument("handle") { type = NavType.IntType }),
            // 避免正方形缩略图伸展为横幅
            enterTransition = { fadeIn(tween(165)) },
            exitTransition = { fadeOut(tween(Motion.Fast)) },
            popEnterTransition = { fadeIn(tween(Motion.Standard)) },
            popExitTransition = { fadeOut(tween(165)) }
        ) { backStackEntry ->
            val handle = backStackEntry.arguments?.getInt("handle") ?: return@composable
            PhotoDetailScreen(
                handle = handle,
                navController = navController,
                onBack = { navController.popBackStack() }
            )
        }
    }
}

private fun AnimatedContentTransitionScope<*>.defaultEnter() =
    slideIntoContainer(
        towards = AnimatedContentTransitionScope.SlideDirection.Start,
        animationSpec = tween(durationMillis = Motion.Standard, easing = Motion.Emphasized)
    ) + fadeIn(tween(Motion.Standard))

private fun AnimatedContentTransitionScope<*>.defaultExit() =
    slideOutOfContainer(
        towards = AnimatedContentTransitionScope.SlideDirection.Start,
        animationSpec = tween(durationMillis = Motion.Standard, easing = Motion.Emphasized)
    ) + fadeOut(tween(Motion.Standard))

private fun AnimatedContentTransitionScope<*>.defaultPopEnter() =
    slideIntoContainer(
        towards = AnimatedContentTransitionScope.SlideDirection.End,
        animationSpec = tween(durationMillis = Motion.Standard, easing = Motion.Emphasized)
    ) + fadeIn(tween(Motion.Standard))

private fun AnimatedContentTransitionScope<*>.defaultPopExit() =
    slideOutOfContainer(
        towards = AnimatedContentTransitionScope.SlideDirection.End,
        animationSpec = tween(durationMillis = Motion.Standard, easing = Motion.Emphasized)
    ) + fadeOut(tween(Motion.Standard))
