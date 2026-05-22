package com.ikunbridge.app.navigation

import androidx.compose.animation.AnimatedContentScope
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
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

/**
 * 共享元素动画用的 SharedTransitionScope。包在 NavHost 外层提供。
 * Gallery 和 Detail 屏通过 LocalSharedTransitionScope.current 拿到 scope，
 * 用相同 key 给缩略图和大图打共享元素标记，导航切换时即可"放大过渡"。
 */
@OptIn(ExperimentalSharedTransitionApi::class)
val LocalSharedTransitionScope = compositionLocalOf<SharedTransitionScope?> { null }

/**
 * 每个 composable 块的 AnimatedContentScope，sharedElement modifier 需要它。
 */
val LocalNavAnimatedContentScope = compositionLocalOf<AnimatedContentScope?> { null }

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun AppNavigation(navController: NavHostController = rememberNavController()) {
    SharedTransitionLayout {
        CompositionLocalProvider(LocalSharedTransitionScope provides this) {
            NavHost(
                navController = navController,
                startDestination = Routes.CONNECTION,
                enterTransition = { defaultEnter() },
                exitTransition = { defaultExit() },
                popEnterTransition = { defaultPopEnter() },
                popExitTransition = { defaultPopExit() }
            ) {
                composable(Routes.CONNECTION) {
                    CompositionLocalProvider(LocalNavAnimatedContentScope provides this) {
                        ConnectionScreen(
                            onConnected = {
                                navController.navigate(Routes.GALLERY) {
                                    popUpTo(Routes.CONNECTION) { inclusive = true }
                                }
                            }
                        )
                    }
                }
                composable(
                    Routes.GALLERY,
                    // 当目标/来源是 Detail 时,Gallery 用 fade 让共享元素主导(不要整页左滑)
                    exitTransition = {
                        if (targetState.destination.route?.startsWith("detail/") == true) {
                            fadeOut(tween(Motion.Slow))
                        } else defaultExit()
                    },
                    popEnterTransition = {
                        if (initialState.destination.route?.startsWith("detail/") == true) {
                            fadeIn(tween(Motion.Slow))
                        } else defaultPopEnter()
                    }
                ) {
                    CompositionLocalProvider(LocalNavAnimatedContentScope provides this) {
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
                }
                composable(Routes.SETTINGS) {
                    CompositionLocalProvider(LocalNavAnimatedContentScope provides this) {
                        SettingsScreen(onBack = { navController.popBackStack() })
                    }
                }
                composable(
                    Routes.DETAIL,
                    arguments = listOf(navArgument("handle") { type = NavType.IntType }),
                    // 让共享元素(缩略图→大图)主导转场:进/出全部 fade,不要 slide
                    enterTransition = { fadeIn(tween(Motion.Slow, easing = Motion.EmphasizedDecelerate)) },
                    exitTransition = { fadeOut(tween(Motion.Fast)) },
                    popEnterTransition = { fadeIn(tween(Motion.Standard)) },
                    popExitTransition = { fadeOut(tween(Motion.Slow, easing = Motion.EmphasizedAccelerate)) }
                ) { backStackEntry ->
                    val handle = backStackEntry.arguments?.getInt("handle") ?: return@composable
                    CompositionLocalProvider(LocalNavAnimatedContentScope provides this) {
                        PhotoDetailScreen(
                            handle = handle,
                            navController = navController,
                            onBack = { navController.popBackStack() }
                        )
                    }
                }
            }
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
